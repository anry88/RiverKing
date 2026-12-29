#!/usr/bin/env node
/*
 * Minimal regression tests for the shared.js asset cache (RIV-52/RIV-53).
 *
 * Verifies (no browser / no Playwright needed):
 *  - in-flight deduplication: concurrent requests for the same asset share one fetch;
 *  - resolved cache: a later request for the same asset does not hit the network again;
 *  - the resolved URL is identical across callers;
 *  - a failed asset does not poison the cache (a later retry can fetch again);
 *  - the cache is bounded (LRU): an old resolved blob is evicted and revoked,
 *    while a recently used entry stays cached.
 *
 * Run: node test-preload-dedup.cjs   (from src/main/web-build)
 */
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const Babel = require('@babel/standalone');
const React = require('react');

const SHARED = path.resolve(__dirname, '../resources/webapp/scripts/shared.js');
const RealURL = URL;

function makeCacheUrl(createObjectURL, revokeObjectURL) {
  return class CacheURL extends RealURL {
    static createObjectURL(blob) { return createObjectURL(blob); }
    static revokeObjectURL(url) { revokeObjectURL(url); }
  };
}

function loadShared(fetchImpl, { cacheLimit = null, onRevoke = null } = {}) {
  let src = fs.readFileSync(SHARED, 'utf8');
  src = Babel.transform(src, { presets: ['react'], filename: 'shared.js' }).code;

  let blobSeq = 0;
  const sandbox = {
    window: {},
    React,
    console,
    Promise, Set, Map, JSON, Object, Array, String, Number, Boolean, Math, Date, RegExp, Error,
    encodeURIComponent, decodeURIComponent, setTimeout, clearTimeout, queueMicrotask,
    fetch: fetchImpl,
    Image: class {
      constructor() { this.naturalWidth = 1; }
      set src(v) { setTimeout(() => this.onload && this.onload(), 0); }
    },
    navigator: {},
    document: {
      hidden: false,
      documentElement: { style: { setProperty() {} } },
      addEventListener() {}, removeEventListener() {},
    },
    URL: makeCacheUrl(
      () => `blob:fake-${++blobSeq}`,
      url => { if (onRevoke) onRevoke(url); },
    ),
    addEventListener() {}, removeEventListener() {}, innerHeight: 800, innerWidth: 400,
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  if (cacheLimit != null) sandbox.RIV_ASSET_CACHE_LIMIT = cacheLimit;
  vm.createContext(sandbox);
  vm.runInContext(src, sandbox);
  return sandbox;
}

function assert(cond, msg) {
  if (!cond) { console.error('FAIL:', msg); process.exit(1); }
}

async function testInflightDedupAndCache() {
  let fetchCount = 0;
  const sandbox = loadShared(async () => {
    fetchCount++;
    return { ok: true, status: 200, blob: async () => ({}) };
  });
  const ensure = sandbox.ensureAssetSrc || sandbox.window.ensureAssetSrc;

  const [a, b] = await Promise.all([ensure('fish/pike.png'), ensure('fish/pike.png')]);
  const c = await ensure('fish/pike.png');

  assert(fetchCount === 1, `expected 1 network fetch, got ${fetchCount}`);
  assert(a === b && b === c, 'resolved URL must be identical for all callers');
  console.log('OK in-flight dedup + resolved cache');
}

async function testFailureDoesNotPoisonCache() {
  let fetchCount = 0;
  let fail = true;
  const sandbox = loadShared(async () => {
    fetchCount++;
    if (fail) return { ok: false, status: 500, blob: async () => ({}) };
    return { ok: true, status: 200, blob: async () => ({}) };
  });
  const ensure = sandbox.ensureAssetSrc || sandbox.window.ensureAssetSrc;

  let rejected = false;
  await ensure('fish/pike.png').catch(() => { rejected = true; });
  assert(rejected, 'first failing asset request must reject');
  const countAfterFailure = fetchCount;

  fail = false;
  const ok = await ensure('fish/pike.png');
  assert(fetchCount === countAfterFailure + 1, 'retry after failure must hit network again');
  assert(ok.startsWith('blob:'), 'retry after failure must resolve');
  console.log('OK failure does not poison cache');
}

async function testBoundedCacheEvictsAndRevokes() {
  let fetchCount = 0;
  const revoked = [];
  const sandbox = loadShared(async () => {
    fetchCount++;
    return { ok: true, status: 200, blob: async () => ({}) };
  }, { cacheLimit: 2, onRevoke: url => revoked.push(url) });
  const ensure = sandbox.ensureAssetSrc || sandbox.window.ensureAssetSrc;

  const aUrl = await ensure('fish/a.png');
  const bUrl = await ensure('fish/b.png');
  const aHit = await ensure('fish/a.png');
  assert(aHit === aUrl && fetchCount === 2, 'recently used asset must stay cached');

  const cUrl = await ensure('fish/c.png');
  assert(fetchCount === 3, 'third distinct asset must be fetched once');
  assert(cUrl.startsWith('blob:'), 'third asset must resolve');
  assert(revoked.includes(bUrl), 'least recently used blob must be revoked');
  assert(!revoked.includes(aUrl), 'recently used blob must not be revoked');

  const aAgain = await ensure('fish/a.png');
  assert(aAgain === aUrl && fetchCount === 3, 'touch must keep recent asset cached');

  const bAgain = await ensure('fish/b.png');
  assert(fetchCount === 4, 'evicted asset must be fetched again');
  assert(bAgain !== bUrl, 'refetched asset must get a fresh blob URL');
  console.log('OK bounded cache evicts and revokes');
}

async function testConcurrentBurstKeepsNewest() {
  let fetchCount = 0;
  const sandbox = loadShared(async () => {
    fetchCount++;
    return { ok: true, status: 200, blob: async () => ({}) };
  }, { cacheLimit: 2 });
  const ensure = sandbox.ensureAssetSrc || sandbox.window.ensureAssetSrc;

  const names = ['a', 'b', 'c', 'd', 'e'];
  await Promise.all(names.map(name => ensure(`fish/${name}.png`)));
  assert(fetchCount === 5, `burst must fetch every asset once, got ${fetchCount}`);

  // The two most recently resolved entries survive the burst.
  await ensure('fish/d.png');
  await ensure('fish/e.png');
  assert(fetchCount === 5, 'newest resolved entries must stay cached after a burst');

  await ensure('fish/a.png');
  assert(fetchCount === 6, 'oldest burst entry must be evicted and refetched');
  console.log('OK concurrent burst keeps newest entries');
}

function testInventoryIcons() {
  const ui = loadShared(() => { throw new Error('Unexpected network access'); });
  const catalog = require('../resources/bait-catalog-v1.json');
  const categories = new Set(catalog.species.map(fish => fish.category));
  for (const {code} of catalog.baits) {
    assert(ui.getLureIcon({code}, true) === `/app/assets/hook-baits/${code}.png`, code);
    assert(ui.getLureIcon({code}) === `/app/assets/baits/${code}.png`, code);
  }
  for (const category of categories) {
    assert(ui.getKeepnetIcon(category) === `/app/assets/keepnet/${category}.png`, category);
  }
  assert(ui.getLureIcon({name: 'Пресная мирная'}) === '/app/assets/baits/grain_crumble.png', 'legacy bait');
  assert(ui.getLureIcon({code: '../bad'}) === null && ui.getKeepnetIcon('../bad') === null, 'invalid code');
  console.log('OK bait and keepnet icon paths');
}

(async () => {
  testInventoryIcons();
  await testInflightDedupAndCache();
  await testFailureDoesNotPoisonCache();
  await testBoundedCacheEvictsAndRevokes();
  await testConcurrentBurstKeepsNewest();
  console.log('PASS test-preload-dedup');
})().catch(err => { console.error(err); process.exit(1); });
