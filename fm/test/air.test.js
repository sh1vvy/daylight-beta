// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { HOUR_MS, KEEP_MS, empty, extend, pair, until, view } from '../src/air.js';

const now = Date.UTC(2026, 9, 28, 12, 0);
const song = (key, lengthMs = 200_000) => ({ key, t: JSON.stringify({ key }), lengthMs });
const body = (after, keys, links = []) => ({ after, overlapMs: 5_000, zone: 'Asia/Kolkata', slots: keys.map((k) => song(k)), links });

test('a fresh log starts where the phone says and lays songs end to end with the overlap', () => {
  const { log } = extend(empty(), body(now, ['a', 'b']), now);
  assert.deepEqual(log.slots.map((s) => [s.key, s.startsAt, s.endsAt]), [['a', now, now + 200_000], ['b', now + 195_000, now + 395_000]]);
  assert.equal(log.zone, 'Asia/Kolkata');
});

test('a post continues the log only from where it ends; another phone that got there first wins', () => {
  const first = extend(empty(), body(now, ['a', 'b']), now).log;
  const late = extend(first, body(now, ['x']), now);
  assert.equal(late.log, first);
  const next = extend(first, body(until(first), ['c']), now).log;
  assert.equal(next.slots.at(-1).key, 'c');
  assert.equal(next.slots.at(-1).startsAt, until(first) - 5_000);
});

test('links are kept only with a known voice and talk, and are voiced before phones see them', () => {
  const links = [
    { from: 'a', to: 'b', text: 'That was a. Here is b. Pop Radio.', voice: 'Puck', delivery: 'Read this brightly', talk: 'OUTRO', host: 'Remi' },
    { from: 'b', to: 'c', text: 'Nope', voice: 'NotAVoice', delivery: 'x', talk: 'OUTRO' },
  ];
  const { log, added } = extend(empty(), body(now, ['a', 'b', 'c'], links), now);
  assert.equal(added.length, 1);
  assert.deepEqual(view(log, now, 'https://fm').links, {});
  log.links[pair('a', 'b')].ready = true;
  const shown = view(log, now, 'https://fm').links[pair('a', 'b')];
  assert.equal(shown.url, `https://fm/${shown.id}.wav`);
  assert.equal(shown.host, 'Remi');
});

test('a log never runs more than three hours ahead, and forgets what played long ago', () => {
  let log = extend(empty(), body(now, Array.from({ length: 40 }, (_, i) => `s${i}`)), now).log;
  assert.ok(until(log) > now + 2 * HOUR_MS);
  assert.equal(extend(log, body(until(log), ['more']), now).log, log);
  const later = now + until(log) - now + KEEP_MS + 1;
  log = extend(log, body(later, ['new']), later).log;
  assert.deepEqual(log.slots.map((s) => s.key), ['new']);
});

test('bad posts are refused', () => {
  assert.throws(() => extend(empty(), { after: now, overlapMs: 5_000, slots: [] }, now));
  assert.throws(() => extend(empty(), { after: now, overlapMs: 5_000, slots: [{ key: 'a', t: 'x', lengthMs: 'long' }] }, now));
});
