// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// Daylight FM's shared stations. One Air Durable Object per station and region keeps its log and
// its clips (the host's links, voiced once with Gemini's speech model, kept as long as the log is).

import { DurableObject } from 'cloudflare:workers';
import { Nope, STATIONS, empty, extend, pruned, validRegion, view } from './air.js';
import { Refused, attest, challenge, holder, token, validInstall } from './gate.js';
import { BUDGET, STATION_AIR, allowance, enforced, unanswered } from './limits.js';
import { renderFmPage } from './page.js';
import { MAX_SHARE_BYTES, cleanSnapshot, newShareId, validShareId } from './shares.js';

const MAX_BODY = 200_000;
// A Jam host clip: one link, a couple of megabytes at most, kept three hours.
const MAX_DROP = 2_000_000;
const DROP_MS = 3 * 60 * 60_000;
const DROP_TYPES = { 'audio/wav': 'wav', 'audio/mpeg': 'mp3' };
// Models the app may ask for through the gate.
const WORD_MODELS = new Set(['gemini-3.5-flash-lite', 'gemini-3.5-flash', 'gemini-3.6-flash', 'gemini-3.1-flash-lite']);
const SPEECH_MODELS = new Set(['gemini-3.8-flash-lite-tts', 'gemini-2.5-flash-preview-tts']);
const SPEECH_MODEL = 'gemini-3.8-flash-lite-tts';
// Home's sentence and order: the cheapest models only, the next one when the first is busy.
const HOME_MODELS = ['gemini-3.5-flash-lite', 'gemini-3.1-flash-lite'];
// Bumped when the way links are voiced changes, so clips made the old way are voiced again.
const SPEECH_FORMAT = 2;
// Posts a phone may make an hour (a phone writes about one an hour per station it plays).
const POSTS_AN_HOUR = 30;

const json = (body, status = 200) => new Response(JSON.stringify(body), {
  status, headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' } });
function failure(e) {
  if (e instanceof Nope) return json({ why: e.why, message: e.message }, e.status);
  console.error('FM failed', e?.stack ?? String(e));
  return json({ why: 'server_error', message: 'Daylight FM is having trouble.' }, 503);
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      let base = `${url.protocol}//${url.host}`;
      if (request.method === 'GET' && (url.pathname === '/' || url.pathname === '/index.html' || url.pathname === '/fm')) {
        return await renderFmPage(request, env);
      }
      const clip = /^\/v1\/clip\/([a-z]+)\/([A-Z]{2})\/([0-9a-f-]{36})\.wav$/.exec(url.pathname);
      if (clip && request.method === 'GET' && STATIONS.has(clip[1]) && validRegion(clip[2])) {
        const bytes = await env.AIR.get(env.AIR.idFromName(`${clip[1]}:${clip[2]}`)).clip(clip[3]);
        if (!bytes) return json({ why: 'missing' }, 404);
        return new Response(bytes, { headers: { 'Content-Type': 'audio/wav', 'Cache-Control': 'public, max-age=86400, immutable' } });
      }
      if (url.pathname === '/v1/hello/challenge' && request.method === 'POST') {
        const { install } = await small(request);
        if (!validInstall(install)) throw new Nope('invalid', 'Bad install.');
        await use(env, `ip:${request.headers.get('CF-Connecting-IP') ?? 'unknown'}`, 'hello');
        return json({ challenge: await challenge(env.GATE_SECRET, install, Date.now()) });
      }
      if (url.pathname === '/v1/hello' && request.method === 'POST') {
        const body = await small(request, 40_000);
        const now = Date.now();
        try {
          const { install, signedBy } = await attest(body.chain, body.challenge, {
            secret: env.GATE_SECRET,
            signers: String(env.SIGNERS ?? '').toLowerCase().split(',').filter(Boolean),
            lockedOnly: env.LOCKED_ONLY !== 'false',
            now,
          });
          const pass = await token(env.GATE_SECRET, install, now);
          // The hardware vouched for who signed the build, so this can't be claimed by a request.
          const family = String(env.FAMILY_SIGNERS ?? '').toLowerCase().split(',').filter(Boolean);
          await env.GATE.get(env.GATE.idFromName(install)).family(signedBy.some((d) => family.includes(d)));
          // The keepsake build (its own signing key) also gets a pass to its updates.
          const updaters = String(env.UPDATE_SIGNERS ?? '').toLowerCase().split(',').filter(Boolean);
          if (signedBy.some((d) => updaters.includes(d))) pass.updates = (await token(env.GATE_SECRET, install, now, 'u')).token;
          return json(pass);
        } catch (e) {
          if (e instanceof Refused) {
            console.warn('hello refused', e.why);
            return json({ why: e.why, message: 'This copy of Daylight could not be verified.' }, 403);
          }
          throw e;
        }
      }
      const update = /^\/v1\/update\/(latest\.json|apk\/([0-9]{1,10})\.apk)$/.exec(url.pathname);
      if (update && request.method === 'GET') return await serveUpdate(request, env, update[2]);
      const gemini = /^\/v1\/gemini\/([a-z0-9.-]+):generateContent$/.exec(url.pathname);
      if (gemini && request.method === 'POST') {
        const install = await caller(request, env);
        const speech = SPEECH_MODELS.has(gemini[1]);
        if (!speech && !WORD_MODELS.has(gemini[1])) throw new Nope('invalid', 'Model not offered.');
        const body = plain(await small(request, 60_000), 2_000);
        return forward(await paid(env, install, speech ? 'speech' : 'words', () => generate(env, gemini[1], body)));
      }
      if (url.pathname === '/v1/home' && request.method === 'POST') {
        const install = await caller(request, env);
        const body = plain(await small(request, 20_000), 300);
        return forward(await paid(env, install, 'home', async () => {
          let answer;
          for (const model of HOME_MODELS) {
            answer = await generate(env, model, body);
            if (!unanswered(answer.status)) break;
          }
          return answer;
        }));
      }
      if (url.pathname === '/v1/eleven/subscription' && request.method === 'GET') {
        const install = await caller(request, env);
        if (!(await env.GATE.get(env.GATE.idFromName(install)).isFamily())) throw new Nope('own_key', 'ElevenLabs voices need your own key.', 403);
        return forward(await fetch('https://api.elevenlabs.io/v1/user/subscription', { headers: { 'xi-api-key': env.ELEVEN_KEY, Accept: 'application/json' } }));
      }
      const eleven = /^\/v1\/eleven\/tts\/([A-Za-z0-9]{10,40})$/.exec(url.pathname);
      if (eleven && request.method === 'POST') {
        const install = await caller(request, env);
        const body = await small(request, 4_000);
        if (typeof body.text !== 'string' || body.text.length > 700) throw new Nope('invalid', 'Bad line.');
        await use(env, install, 'eleven');
        const format = /^mp3_44100_(64|128)$/.test(url.searchParams.get('output_format') ?? '') ? url.searchParams.get('output_format') : 'mp3_44100_128';
        return forward(await fetch(`https://api.elevenlabs.io/v1/text-to-speech/${eleven[1]}?output_format=${format}`, {
          method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'audio/mpeg', 'xi-api-key': env.ELEVEN_KEY },
          body: JSON.stringify({ text: body.text, model_id: 'eleven_v3_conversational' }) }));
      }
      if (url.pathname === '/v1/lastfm/sign' && request.method === 'POST') {
        const install = await caller(request, env);
        const { params } = await small(request, 8_000);
        if (!params || typeof params !== 'object') throw new Nope('invalid', 'Bad params.');
        await use(env, install, 'lastfm');
        // Last.fm's api_sig: every parameter but format and callback, by name, name+value, the secret, MD5.
        const text = Object.keys(params).filter((k) => k !== 'format' && k !== 'callback').sort().map((k) => k + String(params[k])).join('') + env.LASTFM_SECRET;
        const digest = await crypto.subtle.digest('MD5', new TextEncoder().encode(text));
        return json({ sig: [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('') });
      }
      const drop = /^\/v1\/drop\/([0-9a-f-]{36})\.(wav|mp3)$/.exec(url.pathname);
      if (drop && request.method === 'GET') {
        const found = await env.DROP.get(env.DROP.idFromName('drop')).take(drop[1]);
        if (!found) return json({ why: 'missing' }, 404);
        return new Response(found.bytes, { headers: { 'Content-Type': found.type, 'Cache-Control': 'public, max-age=10800, immutable' } });
      }
      if (url.pathname === '/v1/drop' && request.method === 'POST') {
        const type = (request.headers.get('Content-Type') ?? '').split(';')[0].trim();
        if (!DROP_TYPES[type]) throw new Nope('invalid', 'Expected audio/wav or audio/mpeg.');
        const bytes = new Uint8Array(await request.arrayBuffer());
        if (bytes.length === 0 || bytes.length > MAX_DROP) throw new Nope('too_large', 'Clip is too large.', 413);
        await use(env, await caller(request, env), 'writes');
        const id = crypto.randomUUID();
        await env.DROP.get(env.DROP.idFromName('drop')).keep(id, bytes, type);
        return json({ url: `${base}/v1/drop/${id}.${DROP_TYPES[type]}` });
      }
      // Shared playlists: written by the phone that shares one, read by anyone with the link.
      if (url.pathname === '/v1/shares' && request.method === 'POST') {
        const install = await caller(request, env);
        const snapshot = cleanSnapshot(await small(request, MAX_SHARE_BYTES));
        await use(env, install, 'shares');
        for (let attempt = 0; attempt < 4; attempt++) {
          const id = newShareId();
          if (await shelf(env, id).keep(snapshot, install, false)) return json({ id }, 201);
        }
        throw new Nope('busy', 'Could not find a free link. Try again.', 503);
      }
      const share = /^\/v1\/shares\/([^/]+)$/.exec(url.pathname);
      if (share) {
        if (!validShareId(share[1])) return json({ why: 'missing' }, 404);
        const stub = shelf(env, share[1]);
        if (request.method === 'GET') {
          const found = await stub.read();
          if (!found) return json({ why: 'missing' }, 404);
          const res = json({ id: share[1], ...found });
          res.headers.set('Access-Control-Allow-Origin', '*');
          return res;
        }
        const install = await caller(request, env);
        if (request.method === 'PUT') {
          const snapshot = cleanSnapshot(await small(request, MAX_SHARE_BYTES));
          await use(env, install, 'shares');
          const done = await stub.keep(snapshot, install, true);
          return done ? json({ id: share[1] }) : done === null ? json({ why: 'missing' }, 404) : json({ why: 'not_yours' }, 403);
        }
        if (request.method === 'DELETE') {
          const done = await stub.drop(install);
          return done ? json({ ok: true }) : done === null ? json({ why: 'missing' }, 404) : json({ why: 'not_yours' }, 403);
        }
        return json({ why: 'method' }, 405);
      }
      const air = /^\/v1\/air\/([a-z]+)\/([A-Z]{2})$/.exec(url.pathname);
      if (!air || !STATIONS.has(air[1]) || !validRegion(air[2])) return json({ why: 'not_found' }, 404);
      const stub = env.AIR.get(env.AIR.idFromName(`${air[1]}:${air[2]}`));
      base = `${base}/v1/clip/${air[1]}/${air[2]}`;
      if (request.method === 'GET') {
        // The log is public (catalogue songs and the host's words), so web pages may read it too.
        const res = json(await stub.read(Number(url.searchParams.get('from')) || Date.now(), base));
        res.headers.set('Access-Control-Allow-Origin', '*');
        return res;
      }
      if (request.method === 'POST') {
        const text = await request.text();
        if (text.length > MAX_BODY) throw new Nope('too_large', 'Request is too large.', 413);
        await use(env, await caller(request, env), 'writes');
        let body;
        try { body = JSON.parse(text); } catch { throw new Nope('invalid', 'Expected JSON.'); }
        const ip = request.headers.get('CF-Connecting-IP') ?? 'unknown';
        return json(await stub.write(body, ip, base));
      }
      return json({ why: 'method' }, 405);
    } catch (e) {
      return failure(e);
    }
  },
};

/** The install a request comes from, by its gate token; refused without a good one. */
/**
 * The keepsake build's updates, from the private R2 bucket: latest.json, or the APK it names. Only
 * for an install holding an update pass (attested as the keepsake build, signed with its key); the
 * build carries third-party art and is never served to anyone else.
 */
async function serveUpdate(request, env, code) {
  const value = /^Bearer\s+(\S+)$/i.exec(request.headers.get('Authorization') ?? '')?.[1];
  if (!(await holder(env.GATE_SECRET, value, Date.now(), 'u'))) return json({ why: 'unauthorized' }, 401);
  if (!env.UPDATES) return json({ why: 'missing' }, 404);
  const key = code ? `keepsake/daylight-${code}.apk` : 'keepsake/latest.json';
  // A paused download picks up where it stopped: "Range: bytes=N-" gets the rest of the APK.
  const from = code ? Number(/^bytes=(\d+)-$/.exec(request.headers.get('Range') ?? '')?.[1] ?? 0) : 0;
  if (from > 0) {
    const head = await env.UPDATES.head(key);
    if (!head) return json({ why: 'missing' }, 404);
    if (from >= head.size) return new Response(null, { status: 416, headers: { 'Content-Range': `bytes */${head.size}` } });
    const part = await env.UPDATES.get(key, { range: { offset: from } });
    if (!part) return json({ why: 'missing' }, 404);
    return new Response(part.body, {
      status: 206,
      headers: {
        'Content-Type': 'application/vnd.android.package-archive',
        'Content-Length': String(head.size - from),
        'Content-Range': `bytes ${from}-${head.size - 1}/${head.size}`,
        'Cache-Control': 'private, no-store',
      },
    });
  }
  const object = await env.UPDATES.get(key);
  if (!object) return json({ why: 'missing' }, 404);
  return new Response(object.body, {
    headers: {
      'Content-Type': code ? 'application/vnd.android.package-archive' : 'application/json; charset=utf-8',
      'Content-Length': String(object.size),
      'Cache-Control': 'private, no-store',
    },
  });
}

/** The Durable Object that keeps one shared playlist. */
const shelf = (env, id) => env.SHELF.get(env.SHELF.idFromName(id));

async function caller(request, env) {
  const value = /^Bearer\s+(\S+)$/i.exec(request.headers.get('Authorization') ?? '')?.[1];
  const install = await holder(env.GATE_SECRET, value, Date.now());
  if (!install) throw new Nope('unauthorized', 'Sign in to Daylight again.', 401);
  return install;
}

/** Counts one [kind] of use for [who] today; refused past its daily limit, or everyone's together. */
async function use(env, who, kind) {
  if (!enforced(env)) return;
  const own = env.GATE.get(env.GATE.idFromName(who));
  if (!(await own.count(kind))) throw new Nope('slow_down', 'That is enough for today.', 429);
  if (BUDGET[kind] && !(await env.GATE.get(env.GATE.idFromName('everyone')).spend(kind, BUDGET[kind]))) {
    await own.giveBack(kind);
    throw new Nope('all_used', "Today's share is used up. Your own key has no limit.", 429);
  }
}

/** Counts one [kind] for [who] and makes the [request]; what never got an answer isn't held against them. */
async function paid(env, who, kind, request) {
  await use(env, who, kind);
  let answer;
  try {
    answer = await request();
    return answer;
  } finally {
    if (enforced(env) && (!answer || unanswered(answer.status))) {
      await env.GATE.get(env.GATE.idFromName(who)).giveBack(kind);
      if (BUDGET[kind]) await env.GATE.get(env.GATE.idFromName('everyone')).giveBack(kind);
    }
  }
}

/** A request for words or speech and nothing more, its answer no longer than [most] tokens. */
function plain(body, most) {
  if (body.tools || body.toolConfig || body.cachedContent) throw new Nope('invalid', 'Not offered.');
  body.generationConfig = { ...body.generationConfig, maxOutputTokens: Math.min(Number(body.generationConfig?.maxOutputTokens) || 600, most) };
  return body;
}

const generate = (env, model, body) => fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
  method: 'POST', headers: { 'Content-Type': 'application/json', 'x-goog-api-key': env.GEMINI_KEY }, body: JSON.stringify(body) });

async function small(request, max = 2_000) {
  const text = await request.text();
  if (text.length > max) throw new Nope('too_large', 'Request is too large.', 413);
  try { return JSON.parse(text); } catch { throw new Nope('invalid', 'Expected JSON.'); }
}

/** Passes an upstream answer back as it is, minus anything that names the account. */
function forward(response) {
  const headers = new Headers({ 'Content-Type': response.headers.get('Content-Type') ?? 'application/octet-stream', 'Cache-Control': 'no-store' });
  return new Response(response.body, { status: response.status, headers });
}

/** One install's (or address's) use today, counted where only it is. */
export class Gate extends DurableObject {
  /** Remembers whether this install is one of Daylight's own builds (settled by its attestation). */
  async family(yes) {
    if (yes) await this.ctx.storage.put('family', true);
    else await this.ctx.storage.delete('family');
  }

  async isFamily() {
    return (await this.ctx.storage.get('family')) === true;
  }

  async count(kind) {
    return this.spend(kind, allowance(kind, await this.isFamily()));
  }

  /** One more [kind] today, if that stays within [limit]. */
  async spend(kind, limit) {
    const day = Math.floor(Date.now() / 86_400_000);
    const key = `${day}:${kind}`;
    const used = (await this.ctx.storage.get(key)) ?? 0;
    if (used >= limit) return false;
    await this.ctx.storage.put(key, used + 1);
    if (!(await this.ctx.storage.getAlarm())) await this.ctx.storage.setAlarm((day + 2) * 86_400_000);
    return true;
  }

  /** One [kind] counted today that came to nothing. */
  async giveBack(kind) {
    const key = `${Math.floor(Date.now() / 86_400_000)}:${kind}`;
    const used = (await this.ctx.storage.get(key)) ?? 0;
    if (used > 0) await this.ctx.storage.put(key, used - 1);
  }

  async alarm() {
    const day = Math.floor(Date.now() / 86_400_000);
    const old = [...(await this.ctx.storage.list()).keys()].filter((k) => k !== 'family' && Number(k.split(':')[0]) < day);
    if (old.length) await this.ctx.storage.delete(old.slice(0, 128));
    if ([...(await this.ctx.storage.list()).keys()].some((k) => k !== 'family')) await this.ctx.storage.setAlarm((day + 2) * 86_400_000);
  }
}

/** Jam host clips: kept a few hours for both phones in a Jam to fetch, then gone. */
export class Drop extends DurableObject {
  async keep(id, bytes, type) {
    await this.ctx.storage.put(`clip:${id}`, { bytes, type, at: Date.now() });
    if (!(await this.ctx.storage.getAlarm())) await this.ctx.storage.setAlarm(Date.now() + DROP_MS);
  }

  async take(id) {
    return (await this.ctx.storage.get(`clip:${id}`)) ?? null;
  }

  async alarm() {
    const now = Date.now();
    const old = [...(await this.ctx.storage.list({ prefix: 'clip:' })).entries()].filter(([, v]) => now - v.at > DROP_MS).map(([k]) => k);
    for (let i = 0; i < old.length; i += 128) await this.ctx.storage.delete(old.slice(i, i + 128));
    if ((await this.ctx.storage.list({ prefix: 'clip:', limit: 1 })).size) await this.ctx.storage.setAlarm(now + 30 * 60_000);
  }
}

export class Air extends DurableObject {
  async read(from, base) {
    if ((await this.ctx.storage.get('format')) !== SPEECH_FORMAT) await this.ctx.storage.setAlarm(Date.now());
    return view(await this.log(), from - 10 * 60_000, base);
  }

  async clip(id) {
    return (await this.ctx.storage.get(`clip:${id}`)) ?? null;
  }

  async write(body, ip, base) {
    const now = Date.now();
    const window = Math.floor(now / 3_600_000);
    const seen = (await this.ctx.storage.get(`posts:${window}:${ip}`)) ?? 0;
    if (enforced(this.env) && seen >= POSTS_AN_HOUR) throw new Nope('slow_down', 'Too many writes.', 429);
    await this.ctx.storage.put(`posts:${window}:${ip}`, seen + 1);
    const { log, added } = extend(await this.log(), body, now);
    await this.ctx.storage.put('log', log);
    if (added.length) {
      await this.ctx.storage.put('voicing', [...((await this.ctx.storage.get('voicing')) ?? []), ...added.map((l) => l.id)]);
      await this.ctx.storage.setAlarm(Date.now());
    }
    return view(log, now - 10 * 60_000, base);
  }

  /** One more link voiced on this station today, if that stays within its share. */
  async spendOnAir() {
    const day = Math.floor(Date.now() / 86_400_000);
    const spent = (await this.ctx.storage.get('spent')) ?? { day, links: 0 };
    const links = spent.day === day ? spent.links : 0;
    if (links >= STATION_AIR) return false;
    await this.ctx.storage.put('spent', { day, links: links + 1 });
    return true;
  }

  /** Voices whatever links are waiting, one at a time, and marks each ready. */
  async alarm() {
    // Clips voiced before the style was kept apart from the words read the style out: voice them again, once.
    if ((await this.ctx.storage.get('format')) !== SPEECH_FORMAT) {
      const log = await this.log();
      for (const l of Object.values(log.links)) l.ready = false;
      await this.ctx.storage.put('log', log);
      await this.ctx.storage.put('voicing', Object.values(log.links).map((l) => l.id));
      await this.ctx.storage.put('format', SPEECH_FORMAT);
    }
    const waiting = (await this.ctx.storage.get('voicing')) ?? [];
    if (!waiting.length) return;
    const [id, ...rest] = waiting;
    const log = await this.log();
    const link = Object.values(log.links).find((l) => l.id === id);
    if (link && !link.ready) {
      // Past the day's ceiling a link goes unvoiced: the station plays on, song into song.
      const allowed = !enforced(this.env) || ((await this.spendOnAir()) && (await this.env.GATE.get(this.env.GATE.idFromName('everyone')).spend('air', BUDGET.air)));
      const audio = allowed ? await speak(this.env.GEMINI_KEY, link) : null;
      if (!allowed) {
        await this.ctx.storage.put('voicing', rest);
        if (rest.length) await this.ctx.storage.setAlarm(Date.now() + 500);
        return;
      }
      if (audio) {
        await this.ctx.storage.put(`clip:${id}`, audio);
        const fresh = await this.log();
        for (const l of Object.values(fresh.links)) if (l.id === id) l.ready = true;
        await this.ctx.storage.put('log', fresh);
      } else if ((link.tries = (link.tries ?? 0) + 1) < 3) {
        rest.push(id);
        await this.ctx.storage.put('log', log);
      }
    }
    await this.ctx.storage.put('voicing', rest);
    if (rest.length) await this.ctx.storage.setAlarm(Date.now() + 500);
  }

  /** The log without what played long ago; the clips that went with it are deleted. */
  async log() {
    const stored = (await this.ctx.storage.get('log')) ?? empty();
    const log = pruned(stored, Date.now());
    const kept = new Set(Object.values(log.links).map((l) => l.id));
    const gone = Object.values(stored.links).map((l) => l.id).filter((id) => !kept.has(id));
    if (gone.length) await this.ctx.storage.delete(gone.map((id) => `clip:${id}`));
    return log;
  }
}

/** The link in its host's Gemini voice, as a WAV file; null when the model refuses or fails. */
async function speak(key, link) {
  if (!key) return null;
  const payload = JSON.stringify({
    // How to read it is kept apart from the words: as "Style: words" the model reads the style out too.
    contents: [{ parts: [{ text: `### DIRECTOR'S NOTES\nStyle: ${link.delivery}.\n\n### TRANSCRIPT\n${link.text}` }] }],
    generationConfig: { responseModalities: ['AUDIO'], speechConfig: { voiceConfig: { prebuiltVoiceConfig: { voiceName: link.voice } } } },
  });
  let response = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${SPEECH_MODEL}:generateContent`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key },
    body: payload,
  });
  if (!response.ok) {
    response = await fetch('https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'x-goog-api-key': key },
      body: payload,
    });
  }
  if (!response.ok) {
    console.warn('speech answered', response.status);
    return null;
  }
  const data = (await response.json())?.candidates?.[0]?.content?.parts?.[0]?.inlineData;
  if (!data?.data) return null;
  const bytes = Uint8Array.from(atob(data.data), (c) => c.charCodeAt(0));
  if ((data.mimeType ?? '').includes('wav')) return bytes;
  const rate = Number(/rate=(\d+)/.exec(data.mimeType ?? '')?.[1]) || 24_000;
  return wav(bytes, rate);
}

/** Raw 16-bit mono PCM wrapped as a WAV file. */
function wav(pcm, rate) {
  const header = new DataView(new ArrayBuffer(44));
  const text = (at, s) => [...s].forEach((c, i) => header.setUint8(at + i, c.charCodeAt(0)));
  text(0, 'RIFF'); header.setUint32(4, 36 + pcm.length, true); text(8, 'WAVE');
  text(12, 'fmt '); header.setUint32(16, 16, true); header.setUint16(20, 1, true); header.setUint16(22, 1, true);
  header.setUint32(24, rate, true); header.setUint32(28, rate * 2, true); header.setUint16(32, 2, true); header.setUint16(34, 16, true);
  text(36, 'data'); header.setUint32(40, pcm.length, true);
  const out = new Uint8Array(44 + pcm.length);
  out.set(new Uint8Array(header.buffer), 0);
  out.set(pcm, 44);
  return out;
}

/**
 * One shared playlist: its snapshot and the install that shared it. [keep] makes it (refusing an id
 * already taken) or, with [replace], updates it for the install that made it; [drop] forgets it.
 * Both answer null when there's nothing here, false when it isn't the caller's.
 */
export class Shelf extends DurableObject {
  async keep(snapshot, install, replace) {
    const held = await this.ctx.storage.get('owner');
    if (replace ? held !== install : held !== undefined) return replace && held === undefined ? null : false;
    const now = Date.now();
    const made = replace ? ((await this.ctx.storage.get('made')) ?? now) : now;
    await this.ctx.storage.put({ owner: install, made, changed: now, snapshot: JSON.stringify(snapshot) });
    return true;
  }

  async read() {
    const raw = await this.ctx.storage.get('snapshot');
    if (!raw) return null;
    return { ...JSON.parse(raw), made: await this.ctx.storage.get('made'), changed: await this.ctx.storage.get('changed') };
  }

  async drop(install) {
    const held = await this.ctx.storage.get('owner');
    if (held === undefined) return null;
    if (held !== install) return false;
    await this.ctx.storage.deleteAll();
    return true;
  }
}
