// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { BUDGET, LIMITS, STATION_AIR, allowance, enforced, unanswered } from '../src/limits.js';

test('limits hold unless someone turns them off by name', () => {
  assert.equal(enforced({}), true);
  assert.equal(enforced({ ENFORCE_LIMITS: 'true' }), true);
  assert.equal(enforced({ ENFORCE_LIMITS: 'false' }), false);
});

test('a public install gets a taste, never an ElevenLabs voice, and nothing unknown', () => {
  assert.equal(allowance('speech', false), 4);
  assert.equal(allowance('eleven', false), 0);
  assert.ok(allowance('eleven', true) > 0);
  assert.equal(allowance('nonsense', false), 0);
  assert.equal(allowance('nonsense', true), 0);
});

test('everyone together has a ceiling on every paid kind, and one station cannot take it all', () => {
  for (const kind of ['home', 'words', 'speech', 'eleven', 'air']) assert.ok(BUDGET[kind] > 0);
  assert.ok(BUDGET.speech > LIMITS.speech);
  assert.ok(STATION_AIR < BUDGET.air);
});

test('no request can talk its way past the limits', () => {
  const worker = readFileSync(new URL('../src/worker.js', import.meta.url), 'utf8');
  assert.ok(!/X-Daylight-Build/i.test(worker));
});

test('Home gets one request for each part of the day', () => {
  assert.equal(allowance('home', false), 4);
});

test('only the model\'s own trouble is given back', () => {
  for (const status of [404, 429, 500, 503]) assert.ok(unanswered(status));
  for (const status of [200, 400, 403]) assert.ok(!unanswered(status));
});
