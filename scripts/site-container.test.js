'use strict';

// Exercises the same unprivileged queue and browser image as production.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const {randomUUID} = require('node:crypto');
const {setTimeout: delay} = require('node:timers/promises');
const {compileSite} = require('./build-site');

async function submit(t, source, action) {
    const job = path.resolve(__dirname, '../tmp/site_worker', randomUUID());
    const src = path.join(job, 'src');
    const out = path.join(job, 'out');
    await fs.mkdir(src, {recursive: true});
    t.after(() => fs.rm(job, {recursive: true, force: true}));
    await fs.mkdir(out);
    await fs.chmod(out, 0o733);
    for (const [file, body] of Object.entries(source)) await fs.writeFile(path.join(src, file), body);
    await compileSite(src, path.join(job, 'dist'));
    await fs.rm(src, {recursive: true});
    const expires = Date.now() + 165000;
    await fs.writeFile(path.join(job, 'request.tmp'), JSON.stringify({action, expires}));
    await fs.rename(path.join(job, 'request.tmp'), path.join(job, 'request.json'));
    while (Date.now() < expires) {
        try {
            const result = JSON.parse(await fs.readFile(path.join(out, 'result.json'), 'utf8'));
            if (result.ok && action === 'screenshot') {
                const png = await fs.readFile(path.join(out, 'cover.png'));
                assert.equal(png.subarray(1, 4).toString(), 'PNG');
            }
            return result;
        } catch (error) {
            if (error.code !== 'ENOENT') throw error;
            await delay(200);
        }
    }
    assert.fail('Worker did not return a result');
}

test('compiled static sites: smoke, capture and reject an exception', async t => {
    const page = html => `<html><body>${html}</body></html>`;
    const one = {'index.html': page('<main>coffee</main>')};
    const multi = {
        'index.html': page('<link rel="stylesheet" href="style.css"><main>coffee</main><script src="script.js"></script>'),
        'style.css': 'main{color:green}',
        'script.js': 'document.querySelector("main").textContent = "ready"'
    };
    for (const files of [one, multi]) {
        assert.deepEqual(await submit(t, files, 'smoke'), {ok: true, action: 'smoke'});
    }
    assert.deepEqual(await submit(t, multi, 'screenshot'), {ok: true, action: 'screenshot'});
    multi['script.js'] = 'throw new Error("expected")';
    assert.equal((await submit(t, multi, 'smoke')).code, 'PAGE_ERROR');
});
