// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { attest, challenge, holder, token } from '../src/gate.js';

const now = Date.UTC(2026, 9, 28, 12, 0);
const install = 'a'.repeat(32);

test('a token names its install for a day, and nothing else passes', async () => {
  const { token: t } = await token('secret', install, now);
  assert.equal(await holder('secret', t, now + 1000), install);
  assert.equal(await holder('secret', t, now + 25 * 60 * 60_000), null);
  assert.equal(await holder('other', t, now), null);
  assert.equal(await holder('secret', t.replace(install, 'b'.repeat(32)), now), null);
  assert.equal(await holder('secret', 'junk', now), null);
});

test('an attestation is refused for a stale or forged challenge before anything else', async () => {
  const c = await challenge('secret', install, now);
  await assert.rejects(attest(['x', 'y'], c, { secret: 'secret', signers: [], now: now + 11 * 60_000 }), { why: 'stale_challenge' });
  await assert.rejects(attest(['x', 'y'], c.replace(install, 'c'.repeat(32)), { secret: 'secret', signers: [], now }), { why: 'stale_challenge' });
  await assert.rejects(attest(['x'], c, { secret: 'secret', signers: [], now }), { why: 'bad_chain' });
  await assert.rejects(challenge('secret', 'not-an-install', now), { why: 'bad_install' });
});

test('update passes and service tokens open different doors', async () => {
  const now = Date.now();
  const install = 'a'.repeat(32);
  const service = (await token('secret', install, now)).token;
  const updates = (await token('secret', install, now, 'u')).token;
  assert.equal(await holder('secret', updates, now, 'u'), install);
  assert.equal(await holder('secret', service, now, 'u'), null);
  assert.equal(await holder('secret', updates, now), null);
});
