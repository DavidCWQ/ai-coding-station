'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { parse, serialize } = require('parse5');
const { SaxesParser } = require('saxes');
const acorn = require('acorn');
const esbuild = require('esbuild');
const { inventory, imagePath, Issue } = require('./site-files');

// SVG uploads are served as standalone files too. Accept only static drawings.
function checkSvg(data) {
    const parser = new SaxesParser({ xmlns: true });
    const reject = () => { throw new Issue('INVALID_IMAGE'); };
    for (const event of ['doctype', 'processinginstruction', 'error']) parser.on(event, reject);
    parser.on('opentag', tag => {
        if (tag.uri !== 'http://www.w3.org/2000/svg' ||
            !/^(svg|g|title|desc|defs|path|rect|line|circle|ellipse|polygon|polyline|text|tspan|linearGradient|radialGradient|stop|clipPath|mask|pattern|use|symbol)$/.test(tag.local)) reject();
        for (const { local, value } of Object.values(tag.attributes)) {
            if (/^(on|style$|base$)/i.test(local) || (local === 'href' && !/^#[\w-]+$/.test(value)) ||
                /\\|\/\*|url\s*\((?!#[\w-]+\))/i.test(value)) reject();
        }
    });
    parser.write(data.toString('utf8')).close();
}

function structure(html) {
    const document = parse(html, { sourceCodeLocationInfo: true, onParseError: error => {
        if (error.code !== 'missing-doctype') throw new Issue('INVALID_HTML', 'index.html', error.startLine);
    } });
    const nodes = [], ids = new Set();
    function walk(node) {
        if (node.tagName) {
            const attrs = Object.fromEntries(node.attrs.map(a => [a.name, a.value]));
            const location = node.sourceCodeLocation;
            const line = location?.startLine || 0;
            if (['html', 'body', 'style', 'script'].includes(node.tagName) && !location?.endTag) {
                throw new Issue('INCOMPLETE_HTML', 'index.html', line);
            }
            if (attrs.id) {
                if (ids.has(attrs.id)) throw new Issue('DUPLICATE_ID', 'index.html', line);
                ids.add(attrs.id);
            }
            nodes.push({ node, tag: node.tagName, attrs, line });
        }
        for (const child of node.childNodes || []) walk(child);
        if (node.content) walk(node.content);
    }
    walk(document);
    const body = nodes.find(n => n.tag === 'body')?.node;
    if (!body?.childNodes.some(n => n.value?.trim() || (n.tagName && !['script', 'style', 'template'].includes(n.tagName)))) {
        throw new Issue('EMPTY_BODY');
    }
    return { document, nodes, ids };
}

async function compileSite(src, dist) {
    const files = inventory(src);
    const read = name => new TextDecoder('utf-8', { fatal: true }).decode(fs.readFileSync(files.get(name)));
    const { document, nodes, ids } = structure(read('index.html'));
    const output = new Map();
    const normalize = value => value.trim().replace(/^\.\//, '');
    const image = (value, file, line) => {
        const name = normalize(value);
        if (!imagePath.test(name)) throw new Issue('INVALID_URL', file, line);
        if (!files.has(name)) throw new Issue('MISSING_IMAGE', file, line);
        if (!output.has(name)) {
            const data = fs.readFileSync(files.get(name));
            if (/\.svg$/i.test(name)) checkSvg(data);
            output.set(name, data);
        }
        return name;
    };

    function js(source, file, line, handler = false) {
        try {
            // Parsing as a classic script rejects module-only syntax. Never wrap,
            // rename globals or resolve dependencies from the generated tree.
            acorn.parse(source, { ecmaVersion: 'latest', allowReturnOutsideFunction: handler, onToken(token) {
                if (token.type.keyword === 'import') throw new Issue('INVALID_URL', file, line);
                if (token.type.label === 'string' && /^(?:\.\/)?(?:imgs?|images|assets)\/.+\.\w+$/u.test(token.value)) {
                    image(token.value, file, line);
                }
            } });
            const result = esbuild.transformSync(source, {
                loader: 'js', target: 'es2020', legalComments: 'none', charset: 'utf8', logLevel: 'silent'
            });
            return result.code;
        } catch (error) {
            if (error instanceof Issue) throw error;
            const loc = error.loc || error.errors?.[0]?.location;
            if (!loc) throw error;
            throw new Issue('JS_SYNTAX', file, line + loc.line - 1);
        }
    }

    async function css(source, file, line) {
        let issue;
        try {
            const result = await esbuild.build({
                stdin: { contents: source, loader: 'css', sourcefile: file },
                bundle: true, write: false, logLevel: 'silent', target: 'es2020', charset: 'utf8',
                legalComments: 'none', minifyWhitespace: true,
                plugins: [{ name: 'local-images', setup(build) {
                    build.onResolve({ filter: /.*/ }, args => {
                        try {
                            if (args.kind !== 'url-token') throw new Issue('INVALID_URL', file, line);
                            const url = /^#[\w-]+$/.test(args.path) ? args.path : image(args.path, file, line);
                            return { path: url, external: true };
                        } catch (e) {
                            issue = e;
                            return { errors: [{ text: 'Rejected CSS resource' }] };
                        }
                    });
                } }]
            });
            const warning = result.warnings.find(w => w.id === 'css-syntax-error');
            if (warning) throw new Issue('CSS_SYNTAX', file, line + (warning.location?.line || 1) - 1);
            // image-set accepts bare strings, which esbuild does not expose as url-token dependencies.
            const compiled = result.outputFiles[0].text.trim();
            if (/image-set\s*\(/i.test(compiled)) throw new Issue('INVALID_URL', file, line);
            return compiled;
        } catch (error) {
            if (issue) throw issue;
            const loc = error.errors?.[0]?.location;
            if (!loc) throw error;
            throw new Issue('CSS_SYNTAX', file, line + loc.line - 1);
        }
    }

    const external = new Set();
    for (const { node, tag, attrs, line } of nodes) {
        const fail = (code = 'INVALID_URL') => { throw new Issue(code, 'index.html', line); };
        const asset = url => image(url, 'index.html', line);
        if (['iframe', 'frame', 'frameset', 'base', 'object', 'embed', 'applet', 'audio', 'video'].includes(tag) ||
            'http-equiv' in attrs || 'srcdoc' in attrs || 'ping' in attrs || 'formaction' in attrs ||
            attrs.action || attrs.background || attrs.poster) fail();
        if (tag === 'img' && !attrs.src && !attrs.srcset) fail('MISSING_IMAGE');
        if ('src' in attrs) {
            if (tag === 'script' && normalize(attrs.src) === 'script.js') external.add('script.js');
            else if (tag === 'img' || (tag === 'input' && attrs.type === 'image')) asset(attrs.src);
            else fail();
        }
        if ('srcset' in attrs) {
            if (!['source', 'img'].includes(tag)) fail();
            for (const item of attrs.srcset.split(',')) asset(item.trim().split(/\s+/)[0]);
        }
        if ('href' in attrs) {
            const url = attrs.href.trim();
            if (tag === 'link' && attrs.rel === 'stylesheet' && normalize(url) === 'style.css') external.add('style.css');
            else if ((tag === 'link' && attrs.rel === 'icon') || tag === 'image') asset(url);
            else if (url.startsWith('#')) {
                if (url !== '#' && !ids.has(url.slice(1))) fail('MISSING_TARGET');
            } else if (tag !== 'a' || !/^(?:https?:\/\/|mailto:|tel:|(?:\.\/)?index\.html$)/i.test(url)) fail();
        }
        for (const attr of node.attrs) {
            if (/^on/i.test(attr.name)) attr.value = js(attr.value, 'index.html', line, true);
            if (attr.name === 'style') {
                const result = await css(`x{${attr.value}}`, 'index.html', line);
                if (result && !/^x\{[^{}]*\}$/.test(result)) fail('CSS_SYNTAX');
                attr.value = result.slice(2, -1);
            }
        }
        if (tag !== 'style' && tag !== 'script') continue;
        if (tag === 'script' && attrs.type && !/^(text|application)\/javascript$/i.test(attrs.type)) fail('INVALID_SCRIPT');
        const text = node.childNodes[0];
        if (!text) continue;
        const start = node.sourceCodeLocation.startTag.endLine;
        text.value = tag === 'style' ? await css(text.value, 'index.html', start) : js(text.value, 'index.html', start);
    }
    if (external.size || files.has('script.js') || files.has('style.css')) {
        for (const file of ['style.css', 'script.js']) {
            if (!external.has(file) || !files.has(file) || !read(file).trim()) throw new Issue('MISSING_FILE', file);
        }
        output.set('style.css', await css(read('style.css'), 'style.css', 1));
        output.set('script.js', js(read('script.js'), 'script.js', 1));
    }
    output.set('index.html', serialize(document));
    fs.mkdirSync(dist);
    for (const [name, data] of output) {
        const target = path.join(dist, name);
        fs.mkdirSync(path.dirname(target), { recursive: true });
        fs.writeFileSync(target, data, { flag: 'wx' });
    }
}

if (require.main === module) {
    compileSite(process.argv[2], process.argv[3]).then(() => console.log('{"ok":true}')).catch(error => {
        console.log(JSON.stringify(error.issue || { code: 'BUILD_UNAVAILABLE' }));
        process.exitCode = 1;
    });
}
module.exports = { compileSite };
