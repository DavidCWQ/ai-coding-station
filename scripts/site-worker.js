'use strict';

const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const os = require('node:os');
const { randomUUID } = require('node:crypto');
const { once } = require('node:events');
const { setTimeout: delay } = require('node:timers/promises');
const { chromium } = require('playwright');
const { inventory, imagePath, mime, Issue } = require('./site-files');

function staticServer(files, prefix) {
    const paths = new Map([...files.keys()].map(name => [prefix + encodeURI(name), name]));
    const server = http.createServer((req, res) => {
        const name = paths.get(req.url);
        if (req.method !== 'GET' || !name) return res.writeHead(404).end();
        res.writeHead(200, {
            'Content-Type': mime[path.extname(name).slice(1).toLowerCase()],
            'X-Content-Type-Options': 'nosniff',
            'Cache-Control': 'no-store',
            'Content-Security-Policy': "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self'; base-uri 'none'; form-action 'none'"
        });
        fs.createReadStream(files.get(name)).on('error', () => res.destroy()).pipe(res);
    });
    return { server, paths };
}

async function smoke(dist, screenshot, legacy = false) {
    const files = inventory(dist);
    const prefix = `/preview/${randomUUID()}/`;
    const entry = prefix + 'index.html';
    const { server, paths } = staticServer(files, prefix);
    let browser;
    try {
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        const origin = `http://127.0.0.1:${server.address().port}`;
        // On a cold, CPU-limited Docker Desktop VM launching Chromium alone can take 30s.
        browser = await chromium.launch({ chromiumSandbox: true, timeout: 60000 });
        for (const viewport of [{ width: 1280, height: 800 }, { width: 390, height: 844 }]) {
            const context = await browser.newContext({
                viewport, isMobile: viewport.width < 500, serviceWorkers: 'block', acceptDownloads: false
            });
            let failure;
            const fail = code => { failure ??= new Issue(code); };
            await context.route('**/*', async route => {
                const request = route.request();
                if (request.method() !== 'GET' || !request.url().startsWith(origin + prefix) ||
                    !paths.has(request.url().slice(origin.length))) {
                    fail('BLOCKED_REQUEST');
                    return route.abort();
                }
                return route.continue();
            });
            await context.routeWebSocket('**/*', socket => {
                fail('BLOCKED_REQUEST');
                return socket.close();
            });
            const page = await context.newPage();
            context.on('page', () => fail('BLOCKED_REQUEST'));
            page.on('pageerror', () => { if (!legacy) fail('PAGE_ERROR'); });
            page.on('requestfailed', () => fail('RESOURCE_ERROR'));
            page.on('response', response => { if (!response.ok()) fail('RESOURCE_ERROR'); });
            page.on('dialog', dialog => { if (!legacy) fail('PAGE_ERROR'); return dialog.dismiss(); });
            page.on('console', message => {
                if (message.type() === 'error' && /content security policy/i.test(message.text())) fail('BLOCKED_REQUEST');
            });
            const response = await page.goto(origin + entry, { waitUntil: 'load', timeout: 25000 });
            if (!response?.ok()) throw new Issue('RESOURCE_ERROR');
            await page.waitForTimeout(400);
            const images = [...files.keys()].filter(name => imagePath.test(name));
            const result = await page.evaluate(async names => {
                try {
                    // Include CSS backgrounds, off-screen lazy images and other srcset candidates.
                    for (const name of names) {
                        const img = new Image();
                        img.src = name;
                        await img.decode();
                    }
                    for (const img of document.images) {
                        img.loading = 'eager';
                        await img.decode();
                    }
                } catch {
                    return 'IMAGE_DECODE';
                }
                const visible = [document.body, ...document.body.querySelectorAll('*')].some(element => {
                    if (!element.checkVisibility({ opacityProperty: true, visibilityProperty: true })) return false;
                    const rect = element.getBoundingClientRect();
                    if (!rect.width || !rect.height || rect.right <= 0 || rect.left >= innerWidth || rect.bottom <= 0) return false;
                    return element.matches('img,svg,canvas,input,textarea') ||
                        getComputedStyle(element).backgroundImage.startsWith('url(') ||
                        [...element.childNodes].some(n => n.nodeType === Node.TEXT_NODE && n.textContent.trim());
                });
                return visible ? null : 'EMPTY_BODY';
            }, images);
            if (result) fail(result);
            if (page.url().split('#')[0] !== origin + entry) fail('BLOCKED_REQUEST');
            if (failure) throw failure;
            if (screenshot) return await page.screenshot({ type: 'png', timeout: 20000 });
            await context.close();
            if (failure) throw failure;
        }
    } finally {
        server.close();
        server.closeAllConnections();
        await browser?.close();
    }
}

async function processJob(dir) {
    const request = path.join(dir, 'request.json');
    const output = path.join(dir, 'out');
    const done = path.join(output, 'result.json');
    if (!fs.existsSync(request) || fs.existsSync(done)) return false;
    const { action, expires } = JSON.parse(fs.readFileSync(request, 'utf8'));
    if (!Number.isSafeInteger(expires) || expires < Date.now() || !['smoke', 'smoke-legacy', 'screenshot'].includes(action)) return false;
    // One browser per job. On a hard hang exit the container so its init reaps
    // the entire Chromium process tree; the backend never accepts a timeout.
    const timer = setTimeout(() => process.exit(1), Math.min(150000, expires - Date.now()));
    try {
        let result;
        try {
            const png = await smoke(path.join(dir, 'dist'), action === 'screenshot', action === 'smoke-legacy');
            if (png) fs.writeFileSync(path.join(output, 'cover.png'), png, { flag: 'wx' });
            result = { ok: true, action };
        } catch (error) {
            if (!error.issue) console.error('Browser task failed:', action, error.name);
            result = error.issue || { code: 'WORKER_UNAVAILABLE' };
        }
        fs.writeFileSync(done + '.tmp', JSON.stringify(result), { flag: 'wx' });
        fs.renameSync(done + '.tmp', done);
        return true;
    } finally {
        clearTimeout(timer);
    }
}

async function serve(root) {
    if (process.getuid?.() === 0) throw new Error('Worker must be non-root');
    if (root === '/jobs' && Object.values(os.networkInterfaces()).flat().some(addr => !addr.internal)) {
        throw new Error('Worker requires network_mode: none');
    }
    if (root !== '/jobs') fs.mkdirSync(root, { recursive: true });
    while (true) {
        for (const dir of fs.readdirSync(root, { withFileTypes: true })) {
            if (!dir.isDirectory() || !/^[a-f0-9-]{36}$/.test(dir.name)) continue;
            try {
                await processJob(path.join(root, dir.name));
            } catch (error) {
                // Cancellation can remove a job at any point.
                if (error.code !== 'ENOENT') console.error('Job handoff failed');
            }
        }
        await delay(150);
    }
}

if (require.main === module) serve(path.resolve(process.argv[2]));
module.exports = { smoke, processJob, staticServer };
