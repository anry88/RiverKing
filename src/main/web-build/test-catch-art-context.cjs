#!/usr/bin/env node
/*
 * RIV-52 (single scenario): invalidate a pending speculative catch-art preload
 * after a CONFIRMED bait (lure) change.
 *
 * Reproduces first: the catch-art context key must change when the selected
 * bait changes, otherwise a cast hint scheduled before the change would still
 * match `catchArtContextRef.current === castContext` and download stale art.
 *
 * Uses the pure helper window.catchArtContextKey from shared.js.
 * Run: node test-catch-art-context.cjs   (from src/main/web-build)
 */
'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const Babel = require('@babel/standalone');
const React = require('react');

const SHARED = path.resolve(__dirname, '../resources/webapp/scripts/shared.js');
const RealURL = URL;

function loadShared() {
  let src = fs.readFileSync(SHARED, 'utf8');
  src = Babel.transform(src, { presets: ['react'], filename: 'shared.js' }).code;
  const sandbox = {
    window: {}, React, console, Promise, Set, Map, JSON, Object, Array, String, Number, Boolean, Math, Date, RegExp, Error,
    encodeURIComponent, decodeURIComponent, setTimeout, clearTimeout, queueMicrotask,
    fetch: async () => ({ ok: true, status: 200, blob: async () => ({}) }),
    Image: class { constructor() { this.naturalWidth = 1; } set src(v) { setTimeout(() => this.onload && this.onload(), 0); } },
    navigator: {},
    document: { hidden: false, documentElement: { style: { setProperty() {} } }, addEventListener() {}, removeEventListener() {} },
    URL: Object.assign(RealURL, { createObjectURL: () => 'blob:fake', revokeObjectURL: () => {} }),
    addEventListener() {}, removeEventListener() {}, innerHeight: 800, innerWidth: 400,
  };
  sandbox.window = sandbox; sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(src, sandbox);
  return sandbox;
}

function assert(cond, msg) { if (!cond) { console.error('FAIL:', msg); process.exit(1); } }

const sandbox = loadShared();
const key = sandbox.catchArtContextKey || sandbox.window.catchArtContextKey;

assert(typeof key === 'function', 'window.catchArtContextKey must exist');

const base = { id: 1, locationId: 2, currentLureId: 'worm' };

// stable: same inputs -> same key
assert(key('fish', base, false) === key('fish', { ...base }, false), 'same inputs must yield same key');

// not scheduling contexts -> empty key
assert(key('fish', base, true) === '', 'authRequired must yield empty key');
assert(key('shop', base, false) === '', 'non-fish tab must yield empty key');
assert(key('fish', null, false) === '', 'no profile must yield empty key');

// unchanged cast scenario: hint scheduled and no bait change -> not stale
const castContext = key('fish', base, false);
assert(castContext === key('fish', { ...base }, false), 'without bait change context must match (not stale)');

// REPRODUCTION + FIX: confirmed bait change before timer -> key changes -> stale skip
const afterBaitChange = key('fish', { ...base, currentLureId: 'squid' }, false);
assert(afterBaitChange !== castContext, 'confirmed bait change must invalidate pending catch-art context');
assert(!(castContext && key('fish', { ...base, currentLureId: 'squid' }, false) === castContext),
  'stale pending preload must NOT match current context after bait change');

// bait null/undefined handling stable
assert(key('fish', { id: 1, locationId: 2 }, false) === key('fish', { id: 1, locationId: 2, currentLureId: undefined }, false),
  'missing currentLureId must be stable');

console.log('PASS test-catch-art-context');
