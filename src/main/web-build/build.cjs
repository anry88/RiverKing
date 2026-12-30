const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const zlib = require('node:zlib');
const babel = require('@babel/standalone');
const postcss = require('postcss');
const tailwind = require('tailwindcss');
const terser = require('terser');

const root = path.resolve(__dirname, '../../..');
const web = path.join(root, 'src/main/resources/webapp');
const generated = path.join(web, 'bundles');
const template = path.join(__dirname, 'index.template.html');
const manifest = path.join(__dirname, 'artifact-checksums.txt');
const fishLabels = path.join(root, 'shared/fish-catalog/fish-names-ru.json');
const checkOnly = process.argv.includes('--check');
const entries = [
    'browser.js', 'shared.js', 'fishing-audio.js', 'components.js', 'tabs/fishing.js',
    'tabs/tournaments.js', 'tabs/ratings.js', 'tabs/guide.js', 'tabs/book.js', 'tabs/shop.js',
    'analytics.js', 'app.jsx',
];
const sha = data => crypto.createHash('sha256').update(data).digest('hex');
const hashsum = file => sha(fs.readFileSync(file));

async function compileGame(sources) {
    // These are classic scripts, not ES modules. Match the old Babel presets and
    // keep top-level names shared across scripts (for example, Guide and AssetImage).
    const compiled = [];
    for (const file of sources) {
        const src = fs.readFileSync(file, 'utf8');
        const { code } = babel.transform(src, {
            filename: path.basename(file), sourceType: 'script',
            presets: ['env', 'react'],
        });
        const result = await terser.minify(code, {
            module: false, toplevel: false, mangle: { toplevel: false },
            format: { comments: false },
        });
        compiled.push(result.code);
    }
    return compiled.join(';\n');
}

async function main() {
    const files = entries.map(n => path.join(web, 'scripts', n));
    const labels = JSON.parse(fs.readFileSync(fishLabels, 'utf8'));
    const compiled = `const fishNamesRu = Object.freeze(${JSON.stringify(labels)});\n${await compileGame(files)}`;
    const vendor = ['react', 'react-dom'].map(name => {
        const dir = path.dirname(require.resolve(name + '/package.json'));
        return fs.readFileSync(path.join(dir, 'umd', name + '.production.min.js'), 'utf8');
    }).join(';\n');
    const css = await postcss([
        tailwind({ content: [template, ...files], theme: {}, plugins: [] }),
    ]).process('@tailwind base; @tailwind components; @tailwind utilities;', { from: undefined });
    const compactCss = css.css
        .split('\n').map(line => line.trim()).filter(Boolean).join('\n');
    const inputs = [template, __filename, path.join(__dirname, 'package.json'),
        path.join(__dirname, 'package-lock.json'), fishLabels, ...files];
    const sound = path.join(generated, 'fishing-e43811f4bdab20c1.mp3');
    if (fs.statSync(sound).size > 40 * 1024 || path.basename(sound) !== 'fishing-' + hashsum(sound).slice(0,16) + '.mp3')
        throw new Error('Fishing audio exceeds budget or needs a new content hash');
    const outputs = [sound];
    function outputFile(label, suffix, content) {
        const body = Buffer.from(content);
        const name = `${label}-${sha(body).slice(0,16)}.${suffix}`;
        const asset = path.join(generated, name);
        const gz = asset + '.gz', br = asset + '.br';
        if (checkOnly) {
            if (!fs.readFileSync(asset).equals(body) ||
                !zlib.gunzipSync(fs.readFileSync(gz)).equals(body) ||
                !zlib.brotliDecompressSync(fs.readFileSync(br)).equals(body)) {
                throw new Error(`Stale or invalid output: ${name}`);
            }
        } else {
            fs.mkdirSync(generated, { recursive: true });
            fs.writeFileSync(asset, body);
            fs.writeFileSync(gz, zlib.gzipSync(body, { level: 9 }));
            fs.writeFileSync(br, zlib.brotliCompressSync(body, {
                params: { [zlib.constants.BROTLI_PARAM_QUALITY]: 10 },
            }));
        }
        outputs.push(asset, gz, br);
        console.log(`${name}: ${body.length} B / gzip ${fs.statSync(gz).size} B / br ${fs.statSync(br).size} B`);
        return '/app/bundles/' + name;
    }

    const themeUrl = outputFile('theme', 'css', compactCss);
    const vendorUrl = outputFile('vendor', 'js', vendor);
    const gameUrl = outputFile('game', 'js', compiled);
    const scripts = [
        'https://telegram.org/js/telegram-web-app.js', vendorUrl, '/app/config.js', gameUrl,
    ].map(src => `<script defer src="${src}"></script>`).join('\n  ');
    const html = fs.readFileSync(template, 'utf8')
        .replace('<!-- BUILD_STYLES -->', `<link rel="stylesheet" href="${themeUrl}" />`)
        .replace('<!-- BUILD_SCRIPTS -->', scripts)
        .replace('<!-- FISHING_AUDIO -->', `<meta name="rk-fishing-audio" content="/app/bundles/${path.basename(sound)}" />`);
    const index = path.join(web, 'index.html');
    if (checkOnly) {
        if (fs.readFileSync(index, 'utf8') !== html) throw new Error('Stale web index');
    } else {
        fs.writeFileSync(index, html);
    }
    const lines = [...inputs, index, ...outputs].sort().map(file =>
        `${hashsum(file)}  ${path.relative(root, file).split(path.sep).join('/')}`);
    const payload = lines.join('\n') + '\n';
    if (checkOnly) {
        if (fs.readFileSync(manifest, 'utf8') !== payload) throw new Error('Web checksum manifest is stale');
    } else {
        fs.writeFileSync(manifest, payload);
    }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
