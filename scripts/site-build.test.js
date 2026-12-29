'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { compileSite } = require('./build-site');
const { smoke } = require('./site-worker');

const page = body => `<!doctype html><html><head><meta charset="utf-8"></head><body>${body}</body></html>`;
const multi = '<link rel="stylesheet" href="./style.css"><button onclick="go()">Go</button><script src="./script.js"></script>';
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64');
async function build(t, html, more = {}) {
    const temp = fs.mkdtempSync(path.join(os.tmpdir(), 'site-test-'));
    t.after(() => fs.rmSync(temp, { recursive: true, force: true }));
    const src = path.join(temp, 'src'), dist = path.join(temp, 'dist');
    for (const [name, value] of Object.entries({ 'index.html': html, ...more })) {
        const file = path.join(src, name);
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(file, value);
    }
    await compileSite(src, dist);
    return dist;
}

test('multi-file compilation retains globals and bundles referenced images only', async t => {
    const dist = await build(t, page(multi + '<img src="./imgs/a.png"><img src="assets/logo.svg">'), {
        'style.css': 'body { background: url("./assets/cafe.jpg"); }',
        'script.js': 'function go(){ return 7 }',
        'imgs/a.png': png, 'assets/cafe.jpg': png, 'images/unused.png': png,
        'assets/logo.svg': '<svg xmlns="http://www.w3.org/2000/svg"><rect width="3" height="3"/></svg>'
    });
    assert.match(fs.readFileSync(path.join(dist, 'script.js'), 'utf8'), /^function go\(\) \{/);
    assert.ok(fs.existsSync(path.join(dist, 'assets/cafe.jpg')));
    assert.ok(!fs.existsSync(path.join(dist, 'images/unused.png')));
});

test('reject malformed, incomplete or non-local candidates before launching the browser', async t => {
    for (const [code, html, files] of [
        ['INCOMPLETE_HTML', '<html><body>truncated'],
        ['DUPLICATE_ID', page('<p id="a">x</p><b id="a">y</b>')],
        ['MISSING_TARGET', page('<a href="#absent">go</a>')],
        ['MISSING_FILE', page(multi), { 'script.js': 'alert(1)' }],
        ['JS_SYNTAX', page('A<script>let = ;</script>')],
        ['CSS_SYNTAX', page('<style>p{color:red</style>A')],
        ['INVALID_URL', page('<img src="https://example.org/photo.jpg">')],
        ['INVALID_URL', page('<img src="/images/test.png">')],
        ['INVALID_URL', page('<img src="imgs/../a.png">')],
        ['INVALID_URL', page('<style>@import "https://example.org/a";</style>A')],
        ['INVALID_URL', page('<p style="background:url(//a.com/x)">A</p>')],
        ['INVALID_URL', page('<style>b{background:image-set("https://example.org/a.jpg" 2x)}</style>A')],
        ['MISSING_IMAGE', page('<img srcset="images/a.png 1x">')],
        ['INVALID_IMAGE', page('<img src="assets/logo.svg">'), { 'assets/logo.svg': '<svg xmlns="http://www.w3.org/2000/svg" onload="alert(1)"/>' }],
        ['INVALID_FILE', page('content'), { 'package.json': '{}' }]
    ]) {
        await assert.rejects(build(t, html, files), { message: code }, html);
    }
});

test('sandboxed Chromium validates two viewports, PNG and failures', async t => {
    const dist = await build(t, page('<style>body{color: red}</style><img src="./images/a.png"><button onclick="go()">ok</button><script>function go(){return 1}</script>'), { 'images/a.png': png });
    await smoke(dist, false);
    assert.equal((await smoke(dist, true)).subarray(1, 4).toString(), 'PNG');
    for (const [code, body, files] of [
        ['PAGE_ERROR', 'test<script>if(screen.width<500) throw Error("private")</script>'],
        ['BLOCKED_REQUEST', 'test<script>fetch("missing.json")</script>'],
        ['EMPTY_BODY', '<main hidden>hidden</main>'],
        ['IMAGE_DECODE', '<img src="assets/b.png">', { 'assets/b.png': 'broken' }]
    ]) {
        await assert.rejects(smoke(await build(t, page(body), files), false), { message: code });
    }
});
