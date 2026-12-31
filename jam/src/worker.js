// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// The Jam Worker: routes requests to one Room Durable Object per code. Rooms hibernate between
// messages and keep no timers except the alarm that ends them.

import { DurableObject } from 'cloudflare:workers';
import { Nope, apply, authenticate, createRoom, expired, expiresAt, join, leave, newCode, normalizeCode,
  peopleWire, person, playWire, preview, queueWire, refreshEmpty, sayFrame, validCode } from './jam.js';
import { TOGETHER, invitePage } from './pages.js';

const MAX_BODY = 4096;
const MAX_MESSAGE = 1024 * 1024;
const MESSAGES_PER_SECOND = 20;
const CREATES = { count: 6, windowMs: 10 * 60_000 };

const json = (body, status = 200) => new Response(JSON.stringify(body), {
  status, headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' } });
function failure(e) {
  if (e instanceof Nope) return json({ why: e.why, message: e.message }, e.status);
  console.error('Jam failed', e?.stack ?? String(e));
  return json({ why: 'server_error', message: 'Jam is having trouble. Try again.' }, 503);
}
async function readBody(request) {
  const text = await request.text();
  if (text.length > MAX_BODY) throw new Nope('too_large', 'Request is too large.', 413);
  try { return JSON.parse(text); } catch { throw new Nope('invalid', 'Expected JSON.'); }
}
function bearer(request) {
  const secret = /^Bearer\s+(\S+)$/i.exec(request.headers.get('Authorization') ?? '')?.[1];
  if (!secret) throw new Nope('unauthorized', 'Missing secret.', 401);
  return secret;
}
const room = (env, code) => env.ROOMS.get(env.ROOMS.idFromName(code));

// Lets Android open shared /j/ links straight in Daylight. The fingerprint is the public signing
// certificate of the debug and preview builds made on sh1vvy's Mac; add a release key's when there is one.
const ASSET_LINKS = [{
  relation: ['delegate_permission/common.handle_all_urls'],
  target: { namespace: 'android_app', package_name: 'com.sh1vvy.daylight.next',
    sha256_cert_fingerprints: ['AB:18:E0:22:AA:23:63:CC:8E:DB:DE:74:06:B9:E2:AC:88:48:D6:A5:61:A4:B8:C9:A2:25:3F:C1:95:02:FD:14', '6E:67:3E:E0:DF:E3:5A:4D:C2:79:C5:0B:45:48:F1:55:0D:4F:DB:91:5E:7B:23:29:EF:34:75:33:9A:D5:1B:37'] },
}];

// The website's own Listen together page (streamdaylight.tech/together) looks a code up from there.
const LOOKUP_FROM = /^(https:\/\/(www\.)?streamdaylight\.tech|http:\/\/localhost:\d+)$/;
function lookupCors(request, response) {
  const origin = request.headers.get('Origin') ?? '';
  if (request.method !== 'GET' || !LOOKUP_FROM.test(origin) || !/^\/v1\/jams\/[^/]+$/.test(new URL(request.url).pathname)) return response;
  const out = new Response(response.body, response);
  out.headers.set('Access-Control-Allow-Origin', origin);
  out.headers.append('Vary', 'Origin');
  return out;
}

export default {
  async fetch(request, env) {
    return lookupCors(request, await handle(request, env));
  },
};

async function handle(request, env) {
    try {
      const url = new URL(request.url), path = url.pathname, method = request.method;
      // Codes are typed on the site's own Listen together page; its old address still lands there.
      if (method === 'GET' && path === '/') return Response.redirect(TOGETHER + url.search, 302);
      if (method === 'GET' && path === '/healthz') return json({ ok: true });
      if (method === 'GET' && path === '/v1/time') return json({ now: Date.now() });
      if (method === 'GET' && path === '/.well-known/assetlinks.json')
        return new Response(JSON.stringify(ASSET_LINKS), { headers: { 'Content-Type': 'application/json', 'Cache-Control': 'public, max-age=3600' } });
      if (method === 'POST' && path === '/v1/jams') {
        const who = person(await readBody(request));
        const ip = request.headers.get('CF-Connecting-IP') ?? 'local';
        const gate = await env.GATES.get(env.GATES.idFromName(ip)).fetch('https://gate/');
        if (!gate.ok) return gate;
        for (let attempt = 0; attempt < 4; attempt++) {
          const code = newCode();
          const made = await room(env, code).fetch(`https://room/v1/jams/${code}/create`, { method: 'POST', body: JSON.stringify(who) });
          if (made.status !== 409) return made;
        }
        throw new Nope('busy', 'Could not find a free code. Try again.', 503);
      }
      const invite = /^\/j\/([^/]+)$/.exec(path);
      if (invite && method === 'GET') {
        const code = normalizeCode(invite[1]);
        if (!validCode(code)) return invitePage(null);
        const seen = await room(env, code).fetch(`https://room/v1/jams/${code}`);
        return invitePage(seen.ok ? await seen.json() : null);
      }
      const match = /^\/v1\/jams\/([^/]+)(\/.*)?$/.exec(path);
      if (match) {
        const code = normalizeCode(match[1]);
        if (!validCode(code)) throw new Nope('no_jam', 'No Jam with that code.', 404);
        return room(env, code).fetch(request);
      }
      throw new Nope('not_found', 'Nothing here.', 404);
    } catch (e) { return failure(e); }
}

/** One Jam. State lives in two keys: `room` (small, written often) and `entries` (only when the queue changes). */
export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    ctx.blockConcurrencyWhile(async () => {
      const header = await ctx.storage.get('room');
      if (!header) return;
      header.queue.entries = (await ctx.storage.get('entries')) ?? [];
      this.room = header;
      // Sockets outlive an eviction; whoever still has one is still here.
      for (const p of this.room.people) p.here = this.sockets(p.id).length > 0;
      refreshEmpty(this.room, Date.now());
    });
  }

  sockets(tag) { return this.ctx.getWebSockets(tag); }
  send(ws, frame) { try { ws.send(JSON.stringify(frame)); } catch { /* closing; webSocketClose tidies up */ } }
  broadcast(frame) { const text = JSON.stringify(frame); for (const ws of this.sockets()) try { ws.send(text); } catch {} }
  peopleFrame() { return { t: 'people', people: peopleWire(this.room) }; }
  queueFrame(op) { return { t: 'queue', ...queueWire(this.room), op }; }
  playFrame(op) { return { t: 'play', ...playWire(this.room), op, now: Date.now() }; }

  async save(queueChanged = false) {
    const { entries, ...queue } = this.room.queue;
    const writes = { room: { ...this.room, queue } };
    if (queueChanged) writes.entries = entries;
    await this.ctx.storage.put(writes);
    await this.ctx.storage.setAlarm(expiresAt(this.room));
  }
  async end(reason) {
    for (const ws of this.sockets()) { this.send(ws, { t: 'bye', why: reason }); try { ws.close(1000, reason); } catch {} }
    this.room = null;
    await this.ctx.storage.deleteAll();
    await this.ctx.storage.deleteAlarm();
  }
  async live() {
    if (this.room && expired(this.room, Date.now())) await this.end('ended');
    if (!this.room) throw new Nope('no_jam', 'This Jam has ended.', 404);
  }

  async fetch(request) {
    try {
      const now = Date.now(), method = request.method;
      const rest = new URL(request.url).pathname.replace(/^\/v1\/jams\/[^/]+/, '');
      if (rest === '/create' && method === 'POST') {
        if (this.room && !expired(this.room, now)) throw new Nope('taken', 'Code in use.', 409);
        const who = person(await readBody(request));
        this.room = createRoom(normalizeCode(new URL(request.url).pathname.split('/')[3]), now);
        const { person: you } = join(this.room, who, now);
        await this.save(true);
        return json({ code: this.room.code, you: you.id, secret: you.secret }, 201);
      }
      await this.live();
      if (rest === '' && method === 'GET') return json(preview(this.room));
      if (rest === '/people' && method === 'POST') {
        const who = person(await readBody(request));
        await this.live(); // reading the body can yield
        const { person: you, rejoined } = join(this.room, who, now);
        if (rejoined) for (const ws of this.sockets(you.id)) { this.send(ws, { t: 'bye', why: 'replaced' }); ws.close(1000, 'replaced'); }
        await this.save();
        this.broadcast(this.peopleFrame());
        return json({ code: this.room.code, you: you.id, secret: you.secret });
      }
      const you = authenticate(this.room, bearer(request));
      if (rest === '/people/me' && method === 'DELETE') {
        for (const ws of this.sockets(you.id)) { this.send(ws, { t: 'bye', why: 'left' }); ws.close(1000, 'left'); }
        leave(this.room, you.id, now);
        if (this.room.people.length === 0) await this.end('ended');
        else { await this.save(); this.broadcast(this.peopleFrame()); }
        return json({ ok: true });
      }
      if (rest === '/live' && method === 'GET') {
        if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket') throw new Nope('upgrade', 'Expected a WebSocket.', 426);
        for (const ws of this.sockets(you.id)) { this.send(ws, { t: 'bye', why: 'replaced' }); ws.close(1000, 'replaced'); }
        const [client, server] = Object.values(new WebSocketPair());
        this.ctx.acceptWebSocket(server, [you.id]);
        server.serializeAttachment({ person: you.id, window: 0, count: 0 });
        you.here = true; refreshEmpty(this.room, now);
        await this.save();
        this.send(server, { t: 'welcome', you: you.id, code: this.room.code, people: peopleWire(this.room),
          queue: queueWire(this.room), play: playWire(this.room), now: Date.now() });
        this.broadcast(this.peopleFrame());
        return new Response(null, { status: 101, webSocket: client });
      }
      throw new Nope('not_found', 'Nothing here.', 404);
    } catch (e) { return failure(e); }
  }

  async webSocketMessage(ws, message) {
    let op;
    try {
      await this.live();
      const a = ws.deserializeAttachment(), now = Date.now();
      const you = this.room.people.find(p => p.id === a?.person);
      if (!you) { ws.close(4001, 'not_a_member'); return; }
      if (typeof message !== 'string' || message.length > MAX_MESSAGE) { ws.close(1009, 'too_large'); return; }
      if (now - a.window >= 1000) { a.window = now; a.count = 0; }
      a.count++; ws.serializeAttachment(a);
      if (a.count > MESSAGES_PER_SECOND) throw new Nope('slow_down', 'Too many messages.', 429);
      let f;
      try { f = JSON.parse(message); } catch { throw new Nope('invalid', 'Expected JSON.'); }
      if (f?.t === 'ping') { this.send(ws, { t: 'pong', c: f.c ?? null, now }); return; }
      if (f?.t === 'say') { this.broadcast(sayFrame(f, you.id)); return; }
      if (f?.t !== 'do') throw new Nope('invalid', 'Unknown message.');
      op = typeof f.op === 'string' ? f.op.slice(0, 64) : undefined;
      const changed = apply(this.room, you.id, f, now);
      if (!changed.queue && !changed.play) { this.send(ws, this.playFrame(op)); return; } // nothing to do; confirm where we are
      await this.save(changed.queue);
      if (changed.queue) this.broadcast(this.queueFrame(op));
      if (changed.play) this.broadcast(this.playFrame(op));
    } catch (e) {
      if (e instanceof Nope) {
        this.send(ws, { t: 'nope', op, why: e.why, message: e.message });
        if (e.why === 'no_jam') try { ws.close(1000, 'ended'); } catch {}
      } else {
        console.error('Jam message failed', e?.stack ?? String(e));
        this.send(ws, { t: 'nope', op, why: 'server_error', message: 'Jam is having trouble.' });
      }
    }
  }
  async gone(ws) {
    if (!this.room) return;
    const id = ws.deserializeAttachment()?.person, p = this.room.people.find(p => p.id === id);
    if (!p || this.sockets(id).some(other => other !== ws && other.readyState === WebSocket.OPEN)) return;
    p.here = false; refreshEmpty(this.room, Date.now());
    await this.save();
    this.broadcast(this.peopleFrame());
  }
  async webSocketClose(ws) { await this.gone(ws); }
  async webSocketError(ws) { await this.gone(ws); }
  async alarm() {
    if (!this.room) return;
    if (expired(this.room, Date.now())) await this.end('ended');
    else await this.ctx.storage.setAlarm(expiresAt(this.room));
  }
}

/** Per-IP budget for creating Jams. */
export class Gate extends DurableObject {
  async fetch() {
    const now = Date.now();
    const times = ((await this.ctx.storage.get('times')) ?? []).filter(t => now - t < CREATES.windowMs);
    if (times.length >= CREATES.count) return failure(new Nope('slow_down', 'Too many new Jams. Try again in a few minutes.', 429));
    times.push(now);
    await this.ctx.storage.put('times', times);
    await this.ctx.storage.setAlarm(now + CREATES.windowMs);
    return json({ ok: true });
  }
  async alarm() { await this.ctx.storage.deleteAll(); }
}
