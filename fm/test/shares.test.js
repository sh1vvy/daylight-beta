// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cleanSnapshot, newShareId, validArt, validShareId } from '../src/shares.js';

const song = (id, more = {}) => ({ id, title: 'Slow Weather', artist: 'Nadia Ross', art: 'https://lh3.googleusercontent.com/abc=w120-h120-l90-rj', ms: 221_000, ...more });

test('a fresh id is valid and has no look-alikes', () => {
  for (let i = 0; i < 200; i++) {
    const id = newShareId();
    assert.ok(validShareId(id), id);
    assert.doesNotMatch(id, /[01IOl]/);
  }
});

test('covers only from the catalogue hosts', () => {
  assert.equal(validArt('https://i.ytimg.com/vi/x/hqdefault.jpg'), 'https://i.ytimg.com/vi/x/hqdefault.jpg');
  assert.equal(validArt('https://is3-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg'), 'https://is3-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg');
  assert.equal(validArt('http://i.ytimg.com/vi/x/hqdefault.jpg'), null);
  assert.equal(validArt('https://evil.example/x.jpg'), null);
  assert.equal(validArt('https://i.ytimg.com.evil.example/x.jpg'), null);
  assert.equal(validArt('javascript:alert(1)'), null);
});

test('a snapshot keeps only what it should', () => {
  const s = cleanSnapshot({ title: '  late train home ', by: 'sh1vvy', art: 'https://evil.example/x.jpg', owner: 'x', tracks: [song('dQw4w9WgXcQ', { extra: 1, video: true })] });
  assert.deepEqual(s, {
    title: 'late train home', by: 'sh1vvy', art: null,
    tracks: [{ id: 'dQw4w9WgXcQ', title: 'Slow Weather', artist: 'Nadia Ross', art: 'https://lh3.googleusercontent.com/abc=w120-h120-l90-rj', ms: 221_000, video: true }],
  });
});

test('a snapshot is refused when it is not one', () => {
  assert.throws(() => cleanSnapshot(null), { why: 'invalid' });
  assert.throws(() => cleanSnapshot({ title: '', tracks: [song('dQw4w9WgXcQ')] }), { why: 'invalid' });
  assert.throws(() => cleanSnapshot({ title: 'x', tracks: [] }), { why: 'invalid' });
  assert.throws(() => cleanSnapshot({ title: 'x', tracks: [song('bad id')] }), { why: 'invalid' });
  assert.throws(() => cleanSnapshot({ title: 'x', tracks: Array.from({ length: 1001 }, () => song('dQw4w9WgXcQ')) }), { why: 'too_large', status: 413 });
});

test('long and odd text is trimmed, lengths stay sane', () => {
  const s = cleanSnapshot({ title: 'a'.repeat(400), tracks: [song('dQw4w9WgXcQ', { title: 'x\u0000y', ms: -5 })] });
  assert.equal(s.title.length, 150);
  assert.equal(s.tracks[0].title, 'x y');
  assert.equal(s.tracks[0].ms, 0);
  assert.equal(s.tracks[0].video, false);
});
