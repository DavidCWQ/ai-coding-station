'use strict';

const fs = require('node:fs');
const path = require('node:path');

const imagePath = /^(?:imgs?|images|assets)\/(?:[\p{L}\p{N}_-][\p{L}\p{N}_.-]*\/){0,4}[\p{L}\p{N}_-][\p{L}\p{N}_.-]*\.(?:[pP][nN][gG]|[jJ][pP][eE]?[gG]|[gG][iI][fF]|[wW][eE][bB][pP]|[sS][vV][gG])$/u;
const entries = ['index.html', 'style.css', 'script.js'];
const mime = {
    html: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8',
    jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', svg: 'image/svg+xml'
};

class Issue extends Error {
    constructor(code, file = 'index.html', line = 0) {
        super(code);
        this.issue = { code, file, line };
    }
}

// Neither the compiler nor the HTTP server resolves paths supplied by the page.
function inventory(root) {
    const files = new Map();
    let bytes = 0, count = 0;
    function scan(dir, prefix) {
        if (!fs.lstatSync(dir).isDirectory()) throw new Issue('INVALID_FILE');
        for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
            const name = prefix + entry.name;
            const full = path.join(dir, entry.name);
            if (++count > 512 || name.length > 240) throw new Issue('SITE_LIMIT');
            if (entry.isDirectory() && /^(imgs?|images|assets)(\/[\p{L}\p{N}_-][\p{L}\p{N}_.-]*){0,4}$/u.test(name)) {
                scan(full, name + '/');
                continue;
            }
            if (!entry.isFile() || !(entries.includes(name) || imagePath.test(name))) throw new Issue('INVALID_FILE');
            const stat = fs.lstatSync(full);
            if (stat.nlink !== 1 || !stat.isFile()) throw new Issue('INVALID_FILE');
            bytes += stat.size;
            if (stat.size > (entries.includes(name) ? 2 : 16) * 1024 ** 2 || bytes > 108 * 1024 ** 2) {
                throw new Issue('SITE_LIMIT');
            }
            files.set(name, full);
        }
    }
    scan(root, '');
    if (!files.has('index.html')) throw new Issue('MISSING_ENTRY');
    return files;
}

module.exports = { inventory, Issue, imagePath, mime };
