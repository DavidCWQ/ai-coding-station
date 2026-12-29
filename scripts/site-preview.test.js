'use strict';

// Trusted fixture only. Run in the same networkless, sandboxed image as the worker.
const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { once } = require('node:events');
const { chromium } = require('playwright');
const { staticServer } = require('./site-worker');
const { inventory } = require('./site-files');

async function listen(t, server) {
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    t.after(() => {
        server.close();
        server.closeAllConnections();
    });
    return `http://127.0.0.1:${server.address().port}`;
}

test('isolated preview selects across origins and missing resources return 404', async t => {
    const dist = fs.mkdtempSync(path.join(os.tmpdir(), 'preview-'));
    t.after(() => fs.rmSync(dist, { recursive: true, force: true }));
    const html = '<html><body><button id="coffee">Coffee</button></body></html>';
    fs.writeFileSync(path.join(dist, 'index.html'), html);
    const prefix = '/api/site/preview/fixture/';
    const assets = await listen(t, staticServer(inventory(dist), prefix).server);
    const bridge = fs.readFileSync(path.resolve(__dirname, '../ai-coding-station-frontend/public/site-editor.js'));
    const editor = await listen(t, http.createServer((req, res) => {
        if (req.url === '/site-editor.js') {
            return res.writeHead(200, { 'Content-Type': 'text/javascript', 'Access-Control-Allow-Origin': '*' }).end(bridge);
        }
        res.writeHead(200, { 'Content-Type': 'text/html' }).end(
            `<iframe sandbox="allow-scripts allow-same-origin" src="${site}${prefix}index.html"></iframe>`);
    }));
    // Use real loopback responses, including the preview CSP and the production editor bridge.
    const site = await listen(t, http.createServer((req, res) => {
        if (req.url !== prefix + 'index.html') return res.writeHead(404).end();
        const script = `<script defer crossorigin="anonymous" data-parent-origin="${editor}" src="${editor}/site-editor.js"></script>`;
        res.writeHead(200, {
            'Content-Type': 'text/html',
            'Content-Security-Policy': `default-src 'none'; script-src 'self' 'unsafe-inline' ${editor}/site-editor.js; style-src 'unsafe-inline'; frame-ancestors ${editor}`
        }).end(html.replace('</body>', script + '</body>'));
    }));
    const browser = await chromium.launch({ chromiumSandbox: true, timeout: 60000 });
    t.after(() => browser.close());
    const page = await browser.newPage();
    page.on('pageerror', error => t.diagnostic(error.message));
    page.on('console', message => {
        if (message.type() === 'error') t.diagnostic(message.text());
    });
    page.on('requestfailed', request => t.diagnostic(`${request.url()}: ${request.failure()?.errorText}`));
    assert.equal(await (await page.request.get(assets + prefix + 'index.html')).text(), html);
    assert.equal((await page.request.get(assets + prefix + 'missing.png')).status(), 404);
    assert.equal((await page.request.get(assets + '/index.html')).status(), 404);
    const bridgeLoaded = page.waitForResponse(editor + '/site-editor.js');
    await page.goto(editor);
    assert.equal((await bridgeLoaded).status(), 200);
    await page.evaluate(origin => {
        const frame = document.querySelector('iframe');
        if (frame.contentDocument) throw Error('Expected cross-origin isolation');
        window.addEventListener('message', event => {
            if (event.source === frame.contentWindow && event.origin === origin) window.selectionResult = event.data;
        });
        frame.contentWindow.postMessage({ type: 'visual-editor-command', active: true }, origin);
    }, site);
    const button = page.frameLocator('iframe').locator('#coffee');
    await button.hover();
    assert.equal(await button.evaluate(el => el.style.outlineStyle), 'dashed');
    await button.click();
    await page.waitForFunction(() => window.selectionResult !== undefined);
    const selected = await page.evaluate(() => window.selectionResult);
    assert.equal(selected.type, 'element-selected');
    assert.equal(selected.payload.id, 'coffee');
    assert.equal(selected.payload.text, 'Coffee');
});
