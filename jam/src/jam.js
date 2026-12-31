// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// Jam: two phones, one session. The room holds the queue, what's playing and a clock anchor;
// each phone streams its own audio. Pure logic: no Workers APIs, so node:test can run it.

export const CODE_ALPHABET = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'; // 32 symbols, no 0/O/1/I
export const LIMITS = { people: 2, entries: 1000, name: 60, text: 300, url: 1000, id: 128 };
/** Playback starts this far ahead of "now" so both phones can buffer and start together. */
export const LEAD_MS = 400;
export const EMPTY_MS = 10 * 60_000;
export const AGE_MS = 24 * 3_600_000;

export class Nope extends Error {
  constructor(why, message, status = 422) { super(message); this.why = why; this.status = status; }
}
const nope = (why, message, status) => { throw new Nope(why, message, status); };

export function newCode(random = n => crypto.getRandomValues(new Uint8Array(n))) {
  // 256 is a multiple of 32, so a plain mask has no bias.
  return [...random(6)].map(b => CODE_ALPHABET[b & 31]).join('');
}
export const normalizeCode = raw => String(raw ?? '').toUpperCase().replace(/[^A-Z0-9]/g, '');
export const validCode = code => code.length === 6 && [...code].every(c => CODE_ALPHABET.includes(c));
export function newSecret() {
  return [...crypto.getRandomValues(new Uint8Array(24))].map(b => b.toString(16).padStart(2, '0')).join('');
}
export function sameSecret(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function text(value, field, max, required = true) {
  if (value == null || value === '') { if (required) nope('invalid', `${field} is required.`); return null; }
  if (typeof value !== 'string') nope('invalid', `${field} must be text.`);
  const trimmed = value.trim();
  if (required && !trimmed) nope('invalid', `${field} is required.`);
  if (trimmed.length > max) nope('invalid', `${field} is too long.`);
  return trimmed || null;
}
const url = (value, field) => {
  const v = text(value, field, LIMITS.url, false);
  if (v && !/^https:\/\//i.test(v)) nope('invalid', `${field} must be an https URL.`);
  return v;
};

export function person(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) nope('invalid', 'Expected a person.');
  return { name: text(body.name, 'name', LIMITS.name), device: text(body.device, 'device', LIMITS.id),
    avatar: url(body.avatar, 'avatar') };
}

export function entry(raw) {
  if (!raw || typeof raw !== 'object') nope('invalid', 'Expected a queue entry.');
  const t = raw.track;
  if (!t || typeof t !== 'object') nope('invalid', 'An entry needs a track.');
  const duration = Number.isFinite(t.durationMs) && t.durationMs > 0 ? Math.trunc(t.durationMs) : 0;
  return { id: text(raw.id, 'id', LIMITS.id),
    track: { provider: text(t.provider, 'provider', 32), sourceId: text(t.sourceId, 'sourceId', LIMITS.id),
      title: text(t.title, 'title', LIMITS.text, false) ?? '', artist: text(t.artist, 'artist', LIMITS.text, false) ?? '',
      artwork: url(t.artwork, 'artwork'), durationMs: duration, provenance: text(t.provenance, 'provenance', 32, false) } };
}
function entries(raw, existing = []) {
  if (!Array.isArray(raw) || raw.length === 0) nope('invalid', 'Expected entries.');
  const list = raw.map(entry), seen = new Set(existing.map(e => e.id));
  for (const e of list) { if (seen.has(e.id)) nope('duplicate', 'An entry id is already in the queue.'); seen.add(e.id); }
  if (existing.length + list.length > LIMITS.entries) nope('queue_full', `A Jam holds up to ${LIMITS.entries} songs.`, 409);
  return list;
}

export function createRoom(code, now) {
  return { code, createdAt: now, emptySince: now, people: [],
    queue: { rev: 0, entries: [], by: null },
    play: { rev: 0, current: null, playing: false, positionMs: 0, at: now, by: null } };
}
export const expired = (room, now) =>
  !room || now - room.createdAt >= AGE_MS || (room.emptySince != null && now - room.emptySince >= EMPTY_MS);
export const expiresAt = room =>
  Math.min(room.createdAt + AGE_MS, room.emptySince == null ? Infinity : room.emptySince + EMPTY_MS);

/** Joins, or rejoins from the same device with a fresh secret. Returns the person and whether they were here before. */
export function join(room, who, now) {
  let p = room.people.find(p => p.device === who.device);
  const rejoined = !!p;
  if (p) Object.assign(p, { name: who.name, avatar: who.avatar, secret: newSecret() });
  else {
    if (room.people.length >= LIMITS.people) nope('full', 'This Jam is full.', 409);
    p = { id: newSecret().slice(0, 16), device: who.device, name: who.name, avatar: who.avatar,
      secret: newSecret(), here: false, joinedAt: now };
    room.people.push(p);
  }
  return { person: p, rejoined };
}
export const authenticate = (room, secret) =>
  room.people.find(p => sameSecret(p.secret, secret)) ?? nope('unauthorized', 'Not part of this Jam.', 401);
export function leave(room, id, now) {
  room.people = room.people.filter(p => p.id !== id);
  refreshEmpty(room, now);
}
export function refreshEmpty(room, now) {
  if (room.people.some(p => p.here)) room.emptySince = null;
  else room.emptySince ??= now;
}

export function positionAt(room, now) {
  const { play } = room;
  let pos = play.positionMs + (play.playing ? Math.max(0, now - play.at) : 0);
  const duration = room.queue.entries.find(e => e.id === play.current)?.track.durationMs;
  return duration ? Math.min(pos, duration) : pos;
}
function position(value, field = 'positionMs') {
  if (value == null) return null;
  if (!Number.isFinite(value) || value < 0) nope('invalid', `${field} must be a positive number.`);
  return Math.trunc(value);
}
function setPlay(room, now, { current = room.play.current, positionMs, playing }) {
  const on = !!playing && current != null;
  Object.assign(room.play, { current, positionMs, playing: on, at: on ? now + LEAD_MS : now });
}

/**
 * Applies one op from person [by]. Returns which parts changed; an op that changes nothing
 * (a second `advance` from the same song) returns both false and isn't an error.
 */
export function apply(room, by, op, now) {
  const q = room.queue, list = q.entries, play = room.play;
  const at = id => list.findIndex(e => e.id === id);
  const need = id => { const i = at(id); if (i < 0) nope('not_found', 'That song is no longer in the queue.', 404); return i; };
  let queue = false, playChanged = false;
  switch (op?.kind) {
    case 'play': case 'pause': {
      const pos = position(op.positionMs) ?? positionAt(room, now);
      setPlay(room, now, { positionMs: pos, playing: op.kind === 'play' && play.current != null });
      playChanged = true; break;
    }
    case 'seek': {
      const pos = position(op.positionMs) ?? nope('invalid', 'seek needs positionMs.');
      setPlay(room, now, { positionMs: pos, playing: play.playing }); playChanged = true; break;
    }
    case 'select': {
      need(op.entry);
      setPlay(room, now, { current: op.entry, positionMs: position(op.positionMs) ?? 0, playing: op.playing !== false });
      playChanged = true; break;
    }
    case 'advance': case 'back': {
      if (play.current !== op.from) break; // the other phone got there first
      const i = at(op.from), next = list[i + (op.kind === 'advance' ? 1 : -1)];
      if (next) setPlay(room, now, { current: next.id, positionMs: 0, playing: true });
      else if (op.kind === 'back') setPlay(room, now, { positionMs: 0, playing: play.playing });
      else setPlay(room, now, { positionMs: positionAt(room, now), playing: false }); // end of the queue
      playChanged = true; break;
    }
    case 'add': {
      const added = entries(op.entries, list);
      const i = op.after == null ? list.length : need(op.after) + 1;
      list.splice(i, 0, ...added); queue = true;
      if (play.current == null) { setPlay(room, now, { current: added[0].id, positionMs: 0, playing: false }); playChanged = true; }
      break;
    }
    case 'remove': {
      const i = need(op.entry);
      list.splice(i, 1); queue = true;
      if (play.current === op.entry) {
        const next = list[Math.min(i, list.length - 1)];
        setPlay(room, now, { current: next?.id ?? null, positionMs: 0, playing: play.playing && !!next });
        playChanged = true;
      }
      break;
    }
    case 'move': {
      const from = need(op.entry);
      if (!Number.isInteger(op.to)) nope('invalid', 'move needs an index.');
      const [moved] = list.splice(from, 1);
      list.splice(Math.max(0, Math.min(op.to, list.length)), 0, moved); queue = from !== op.to; break;
    }
    case 'clear': {
      const keep = play.current == null ? 0 : at(play.current) + 1;
      if (list.length > keep) { list.length = keep; queue = true; }
      if (keep === 0 && play.current != null) { setPlay(room, now, { current: null, positionMs: 0, playing: false }); playChanged = true; }
      break;
    }
    case 'replace': {
      const fresh = entries(op.entries);
      const current = op.current ?? fresh[0].id;
      if (!fresh.some(e => e.id === current)) nope('invalid', 'current must be one of the entries.');
      q.entries = fresh; queue = true;
      setPlay(room, now, { current, positionMs: position(op.positionMs) ?? 0, playing: op.playing !== false });
      playChanged = true; break;
    }
    default: nope('unknown_op', `Unknown op '${String(op?.kind).slice(0, 40)}'.`);
  }
  if (queue) { q.rev++; q.by = by; }
  if (playChanged) { play.rev++; play.by = by; }
  return { queue, play: playChanged };
}

// What goes on the wire. Secrets and device ids never leave the room.
export const peopleWire = room => room.people.map(({ id, name, avatar, here }) => ({ id, name, avatar, here }));
export const queueWire = room => ({ rev: room.queue.rev, entries: room.queue.entries, by: room.queue.by });
export const playWire = room => ({ ...room.play });
export const preview = room => ({ code: room.code, people: room.people.map(({ name, avatar }) => ({ name, avatar })),
  full: room.people.length >= LIMITS.people });

// The host of a Daylight FM station, said once for both phones: the phone playing the station
// writes and voices the line, and the room passes it on so both hear it at the same change.
// Only clips on Daylight FM's own server are passed on. Nothing is kept.
const SAY_CLIPS = /^https:\/\/fm\.streamdaylight\.tech\/v1\/(clip|drop)\/[A-Za-z0-9/._-]{1,200}$/;
const SAY_TALKS = new Set(['FILLER', 'OUTRO', 'INTRO', 'END']);
export function sayFrame(f, by) {
  const text = typeof f?.text === 'string' ? f.text.trim() : '';
  if (typeof f?.url !== 'string' || !SAY_CLIPS.test(f.url)) throw new Nope('invalid', 'Bad clip.');
  if (typeof f.from !== 'string' || typeof f.to !== 'string' || f.from.length > 200 || f.to.length > 200) throw new Nope('invalid', 'Bad change.');
  if (!SAY_TALKS.has(f.talk) || text.length > 600) throw new Nope('invalid', 'Bad line.');
  return { t: 'say', by, from: f.from, to: f.to, url: f.url, talk: f.talk, text, host: typeof f.host === 'string' ? f.host.slice(0, 40) : null };
}
