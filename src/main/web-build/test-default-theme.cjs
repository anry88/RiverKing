'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// The same early inline bootstrap is served to Mini App and browser.
for (const file of ['index.template.html', '../resources/webapp/index.html']) {
    const html = fs.readFileSync(path.join(__dirname, file), 'utf8');
    const script = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)]
        .find(match => match[1].includes("rk.theme"))[1];
    const theme = html.match(/<html[^>]*data-theme="([^"]+)"/)?.[1];
    assert.equal(theme, 'dark', file + ': dark before script or stylesheet');
    for (const [saved, expected] of [[null, 'dark'], ['light', 'light'], ['dark', 'dark'], ['invalid', 'dark']]) {
        const documentElement = { dataset: { theme } };
        vm.runInNewContext(script, { document: { documentElement }, localStorage: { getItem: () => saved } });
        assert.equal(documentElement.dataset.theme, expected, file + ': saved ' + saved);
    }
    const documentElement = { dataset: { theme } };
    vm.runInNewContext(script, { document: { documentElement }, localStorage: { getItem() { throw new Error('unavailable'); } } });
    assert.equal(documentElement.dataset.theme, 'dark', file + ': storage denied');
}
console.log('PASS test-default-theme');
