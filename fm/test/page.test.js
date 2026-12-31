import assert from 'node:assert/strict';
import test from 'node:test';
import { parseSlots, renderFmPage, showFor } from '../src/page.js';

test('showFor returns correct daytime and night shows', () => {
  const night = new Date('2026-10-30T02:00:00');
  const popNight = showFor('pop', night);
  assert.equal(popNight.name, 'Pop After Hours');
  assert.equal(popNight.host, 'Sol');

  const morning = new Date('2026-10-30T08:00:00');
  const hiphopMorning = showFor('hiphop', morning);
  assert.equal(hiphopMorning.name, 'Early Bars');
  assert.equal(hiphopMorning.host, 'Marcus');
});

test('parseSlots handles empty and populated air slots', () => {
  const now = 1000000;
  const empty = parseSlots([], now);
  assert.equal(empty.current, null);
  assert.equal(empty.upcoming.length, 0);

  const rawSlot = {
    key: 'youtube:test1',
    startsAt: now - 30000,
    endsAt: now + 90000,
    t: JSON.stringify({ tracks: [{ title: 'Starboy', artist: 'The Weeknd', artwork: 'https://img.test/art.jpg', duration: 120000 }] }),
  };
  const nextSlot = {
    key: 'youtube:test2',
    startsAt: now + 90000,
    endsAt: now + 210000,
    t: JSON.stringify({ tracks: [{ title: 'Blinding Lights', artist: 'The Weeknd', artwork: 'https://img.test/art2.jpg', duration: 120000 }] }),
  };

  const parsed = parseSlots([rawSlot, nextSlot], now);
  assert.ok(parsed.current);
  assert.equal(parsed.current.title, 'Starboy');
  assert.equal(parsed.current.artist, 'The Weeknd');
  assert.equal(parsed.upcoming.length, 1);
  assert.equal(parsed.upcoming[0].title, 'Blinding Lights');
});

test('renderFmPage generates full HTML with Daylight styling', async () => {
  const mockEnv = {
    AIR: {
      idFromName: (name) => name,
      get: () => ({
        read: async () => ({ slots: [] }),
      }),
    },
  };
  const req = new Request('https://fm.streamdaylight.tech/');
  const res = await renderFmPage(req, mockEnv);

  assert.equal(res.status, 200);
  assert.equal(res.headers.get('Content-Type'), 'text/html; charset=utf-8');
  const text = await res.text();
  assert.ok(text.includes('<!doctype html>'));
  assert.ok(text.includes('Daylight FM'));
  assert.ok(text.includes('Pop Radio') || text.includes('POP'));
  assert.ok(text.includes('HIP HOP'));
  assert.ok(text.includes('Pop and Hip Hop on the air right now'));
});
