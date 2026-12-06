#!/usr/bin/env node
/*
 * Minimal regression test for RIV-52 asset preloading in shared.js.
 *
 * Verifies (no browser / no Playwright needed):
 *  - in-flight deduplication: concurrent requests for the same asset share one fetch;
 *  - resolved cache: a later request for the same asset does not hit the network again;
 *  - the resolved URL is identical across callers;
 *  - a failed asset does not poison the cache (a later retry can fetch again).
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

function loadShared(fetchImpl) {
  let src = fs.readFileSync(SHARED, 'utf8');
  src = Babel.transform(src, { presets: ['react'], filename: 'shared.js' }).code;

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
    URL: Object.assign(RealURL, { createObjectURL: () => 'blob:fake', revokeObjectURL: () => {} }),
    addEventListener() {}, removeEventListener() {}, innerHeight: 800, innerWidth: 400,
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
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
  assert(ok === 'blob:fake', 'retry after failure must resolve');
  console.log('OK failure does not poison cache');
}

(async () => {
  await testInflightDedupAndCache();
  await testFailureDoesNotPoisonCache();
  console.log('PASS test-preload-dedup');
})().catch(err => { console.error(err); process.exit(1); });
