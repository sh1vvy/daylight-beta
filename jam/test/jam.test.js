import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AGE_MS, CODE_ALPHABET, EMPTY_MS, LEAD_MS, LIMITS, Nope, apply, authenticate, createRoom, expired,
  join, leave, newCode, normalizeCode, peopleWire, person, positionAt, refreshEmpty, validCode } from '../src/jam.js';

const song = (id, durationMs = 200_000) => ({ id, track: { provider: 'youtube', sourceId: `v${id}`, title: `Song ${id}`, artist: 'A', durationMs } });
const room = () => {
  const r = createRoom('ABCDEF', 0);
  join(r, person({ name: 'Sam', device: 'd1' }), 0);
  apply(r, 'p', { kind: 'replace', entries: [song('a'), song('b'), song('c')], playing: false }, 0);
  return r;
};
const refused = (fn, why) => assert.throws(fn, e => e instanceof Nope && e.why === why);

test('codes use the alphabet and normalise typed input', () => {
  for (let i = 0; i < 200; i++) assert.ok(validCode(newCode()));
  assert.equal(normalizeCode(' ab-c 23d '), 'ABC23D');
  assert.ok(!validCode('ABC10O'));
  assert.equal(CODE_ALPHABET.length, 32);
});

test('two people, then full; the same device rejoins with a new secret', () => {
  const r = createRoom('ABCDEF', 0);
  const a = join(r, person({ name: 'A', device: 'd1' }), 0).person;
  join(r, person({ name: 'B', device: 'd2' }), 0);
  refused(() => join(r, person({ name: 'C', device: 'd3' }), 0), 'full');
  const old = a.secret, again = join(r, person({ name: 'A2', device: 'd1' }), 0);
  assert.ok(again.rejoined);
  assert.notEqual(again.person.secret, old);
  refused(() => authenticate(r, old), 'unauthorized');
  assert.equal(r.people.length, LIMITS.people);
  assert.ok(!JSON.stringify(peopleWire(r)).includes(again.person.secret));
});

test('person rejects bad input', () => {
  refused(() => person({ name: '', device: 'd' }), 'invalid');
  refused(() => person({ name: 'x', device: 'd', avatar: 'http://insecure' }), 'invalid');
});

test('play anchors ahead; position follows the clock and stops at the song end', () => {
  const r = room();
  apply(r, 'p', { kind: 'play' }, 1000);
  assert.equal(r.play.at, 1000 + LEAD_MS);
  assert.equal(positionAt(r, 1000), 0);
  assert.equal(positionAt(r, 1000 + LEAD_MS + 5000), 5000);
  assert.equal(positionAt(r, 10_000_000), 200_000);
  apply(r, 'p', { kind: 'pause' }, 1000 + LEAD_MS + 5000);
  assert.equal(r.play.positionMs, 5000);
  assert.equal(r.play.playing, false);
});

test('both phones advancing from the same song moves once', () => {
  const r = room();
  assert.deepEqual(apply(r, 'p1', { kind: 'advance', from: 'a' }, 0), { queue: false, play: true });
  assert.deepEqual(apply(r, 'p2', { kind: 'advance', from: 'a' }, 5), { queue: false, play: false });
  assert.equal(r.play.current, 'b');
  assert.equal(r.play.rev, 2); // replace + one advance
});

test('advance at the end stops; back at the start rewinds', () => {
  const r = room();
  apply(r, 'p', { kind: 'select', entry: 'c' }, 0);
  apply(r, 'p', { kind: 'advance', from: 'c' }, 1000);
  assert.equal(r.play.current, 'c');
  assert.equal(r.play.playing, false);
  apply(r, 'p', { kind: 'select', entry: 'a', positionMs: 9000 }, 0);
  apply(r, 'p', { kind: 'back', from: 'a' }, 0);
  assert.equal(r.play.positionMs, 0);
});

test('add after current = play next; duplicates refused', () => {
  const r = room();
  apply(r, 'p', { kind: 'add', entries: [song('x')], after: 'a' }, 0);
  assert.deepEqual(r.queue.entries.map(e => e.id), ['a', 'x', 'b', 'c']);
  refused(() => apply(r, 'p', { kind: 'add', entries: [song('x')] }, 0), 'duplicate');
});

test('adding to an empty Jam makes the first song current, paused', () => {
  const r = createRoom('ABCDEF', 0);
  apply(r, 'p', { kind: 'add', entries: [song('a')] }, 0);
  assert.equal(r.play.current, 'a');
  assert.equal(r.play.playing, false);
});

test('removing the current song moves on; move and clear', () => {
  const r = room();
  apply(r, 'p', { kind: 'play' }, 0);
  apply(r, 'p', { kind: 'remove', entry: 'a' }, 0);
  assert.equal(r.play.current, 'b');
  assert.equal(r.play.playing, true);
  apply(r, 'p', { kind: 'move', entry: 'c', to: 0 }, 0);
  assert.deepEqual(r.queue.entries.map(e => e.id), ['c', 'b']);
  apply(r, 'p', { kind: 'clear' }, 0);
  assert.deepEqual(r.queue.entries.map(e => e.id), ['c', 'b']); // b is current, nothing after it
  refused(() => apply(r, 'p', { kind: 'select', entry: 'gone' }, 0), 'not_found');
  refused(() => apply(r, 'p', { kind: 'warp' }, 0), 'unknown_op');
});

test('queue is capped', () => {
  const r = createRoom('ABCDEF', 0);
  const many = Array.from({ length: LIMITS.entries + 1 }, (_, i) => song(`s${i}`));
  refused(() => apply(r, 'p', { kind: 'replace', entries: many }, 0), 'queue_full');
});

test('rooms end when empty for a while, or when old', () => {
  const r = room();
  r.people[0].here = true; refreshEmpty(r, 0);
  assert.ok(!expired(r, AGE_MS - 1));
  assert.ok(expired(r, AGE_MS));
  r.people[0].here = false; refreshEmpty(r, 100);
  assert.ok(expired(r, 100 + EMPTY_MS));
  leave(r, r.people[0].id, 200);
  assert.equal(r.people.length, 0);
});

test('a host line is passed on only with a clip from Daylight FM', async () => {
  const { sayFrame } = await import('../src/jam.js');
  const ok = sayFrame({ from: 'youtube:a', to: 'youtube:b', url: 'https://fm.streamdaylight.tech/v1/drop/abc.wav', talk: 'OUTRO', text: ' Hi. ', host: 'Jules' }, 'p1');
  assert.deepEqual(ok, { t: 'say', by: 'p1', from: 'youtube:a', to: 'youtube:b', url: 'https://fm.streamdaylight.tech/v1/drop/abc.wav', talk: 'OUTRO', text: 'Hi.', host: 'Jules' });
  assert.throws(() => sayFrame({ ...ok, url: 'https://evil.example/x.wav' }, 'p1'));
  assert.throws(() => sayFrame({ ...ok, talk: 'SHOUT' }, 'p1'));
});
