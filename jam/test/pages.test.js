import { test } from 'node:test';
import assert from 'node:assert/strict';
import { normalizeCode, validCode } from '../src/jam.js';
import { TOGETHER, invitePage, spacedCode } from '../src/pages.js';

test('codes are typed on the site, so the invite links back there', () => {
  assert.equal(TOGETHER, 'https://streamdaylight.tech/together');
});

test('codes as people paste them', () => {
  for (const typed of ['648 w2h', '648-W2H', ' 648W2H\n']) assert.equal(normalizeCode(typed), '648W2H');
  assert.ok(validCode(normalizeCode('648 w2h')));
  assert.equal(spacedCode('648W2H'), '648 W2H');
});

test('invite: ended, full, and open', async () => {
  const ended = invitePage(null);
  assert.equal(ended.status, 404);
  assert.match(await ended.text(), /href="https:\/\/streamdaylight\.tech\/together"/);
  const full = await invitePage({ code: 'ABCDEF', people: [{ name: 'A' }, { name: 'B' }], full: true }).text();
  assert.match(full, /is full/);
  assert.doesNotMatch(full, /daylight:\/\/jam/);
  const open = invitePage({ code: 'ABCDEF', people: [{ name: '<b>Sam</b>' }], full: false });
  assert.equal(open.headers.get('Cache-Control'), 'no-store');
  const html = await open.text();
  assert.match(html, /daylight:\/\/jam\/ABCDEF/);
  assert.match(html, /ABC DEF/);
  assert.doesNotMatch(html, /<b>Sam/);
});
