// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// One shared station's log: songs laid end to end on the wall clock (each starting `overlapMs`
// before the last one ends), and the host's links between them. Pure functions, so the rules can
// be tested without a Worker.

export class Nope extends Error {
  constructor(why, message, status = 400) {
    super(message);
    this.why = why;
    this.status = status;
  }
}

export const STATIONS = new Set(['pop', 'hiphop']);
export const TALKS = new Set(['OUTRO', 'INTRO', 'END']);
// Gemini's prebuilt voices a host may use.
export const VOICES = new Set(['Zephyr', 'Puck', 'Charon', 'Kore', 'Fenrir', 'Leda', 'Orus', 'Aoede', 'Callirrhoe', 'Autonoe',
  'Enceladus', 'Iapetus', 'Umbriel', 'Algieba', 'Despina', 'Erinome', 'Algenib', 'Rasalgethi', 'Laomedeia', 'Achernar', 'Alnilam',
  'Schedar', 'Gacrux', 'Pulcherrima', 'Achird', 'Zubenelgenubi', 'Vindemiatrix', 'Sadachbia', 'Sadaltager', 'Sulafat']);

export const HOUR_MS = 60 * 60_000;
// How far ahead a log may run, how long it keeps what has played, and how much one post may add.
export const AHEAD_MS = 3 * HOUR_MS;
export const KEEP_MS = 2 * HOUR_MS;
export const MAX_SLOTS = 40;
export const MAX_TRACK = 4096;
export const MAX_LINE = 600;
// A post continues the log only from where it ends (give or take this much).
export const SEAM_MS = 2_000;

export const validRegion = (region) => /^[A-Z]{2}$/.test(region);

export const empty = () => ({ overlapMs: 0, zone: null, slots: [], links: {} });

export const until = (log) => log.slots.at(-1)?.endsAt ?? 0;

/** The pair a link belongs to: the song ending and the one starting. */
export const pair = (from, to) => `${from}>${to}`;

/**
 * Adds a phone's next stretch to [log] if it continues it: from where the log ends, or, for a log
 * that has run out, from the time the phone gives. Anything else (another phone got there first)
 * leaves the log as it is, and the phone takes what's there. Returns the log and the links to voice.
 */
export function extend(log, body, now) {
  const slots = Array.isArray(body?.slots) ? body.slots : null;
  if (!slots || slots.length === 0 || slots.length > MAX_SLOTS) throw new Nope('invalid', 'Expected 1 to 40 songs.');
  const overlapMs = clampInt(body.overlapMs, 0, 12_000, 'overlapMs');
  const after = clampInt(body.after, now - HOUR_MS, now + AHEAD_MS, 'after');
  const end = until(log);
  const live = end > now;
  if (live && Math.abs(after - end) > SEAM_MS) return { log, added: [] };
  if (live && end > now + AHEAD_MS - HOUR_MS) return { log, added: [] };
  const fresh = live ? log : { ...empty(), zone: log.zone };
  const zone = typeof body.zone === 'string' && body.zone.length <= 64 ? body.zone : fresh.zone;
  const next = { overlapMs: live ? log.overlapMs : overlapMs, zone, slots: [...fresh.slots], links: { ...fresh.links } };
  let at = live ? end - next.overlapMs : after;
  for (const s of slots) {
    if (typeof s?.key !== 'string' || s.key.length > 200 || typeof s.t !== 'string' || s.t.length > MAX_TRACK) throw new Nope('invalid', 'Bad song.');
    const length = clampInt(s.lengthMs, 20_000, 20 * 60_000, 'lengthMs');
    next.slots.push({ key: s.key, t: s.t, startsAt: at, endsAt: at + length });
    at += length - next.overlapMs;
  }
  const added = [];
  for (const l of Array.isArray(body.links) ? body.links.slice(0, MAX_SLOTS) : []) {
    if (typeof l?.from !== 'string' || typeof l.to !== 'string' || typeof l.text !== 'string') continue;
    const text = l.text.trim();
    if (!text || text.length > MAX_LINE || !VOICES.has(l.voice) || !TALKS.has(l.talk)) continue;
    if (typeof l.delivery !== 'string' || l.delivery.length > 300) continue;
    const id = crypto.randomUUID();
    const link = { id, text, voice: l.voice, delivery: l.delivery, talk: l.talk, host: typeof l.host === 'string' ? l.host.slice(0, 40) : null, ready: false };
    next.links[pair(l.from, l.to)] = link;
    added.push(link);
  }
  return { log: pruned(next, now), added };
}

/** Drops what played long ago, and the links that went with it. */
export function pruned(log, now) {
  const slots = log.slots.filter((s) => s.endsAt > now - KEEP_MS);
  const keys = new Set(slots.map((s) => s.key));
  const links = Object.fromEntries(Object.entries(log.links).filter(([k]) => keys.has(k.split('>')[0])));
  return { ...log, slots, links };
}

/** What phones are sent: the log from a little before [from], and the links that are voiced. */
export function view(log, from, base) {
  const slots = log.slots.filter((s) => s.endsAt > from);
  const keys = new Set(slots.map((s) => s.key));
  const links = {};
  for (const [k, l] of Object.entries(log.links)) {
    if (l.ready && keys.has(k.split('>')[0])) links[k] = { id: l.id, talk: l.talk, host: l.host, text: l.text, url: `${base}/${l.id}.wav` };
  }
  return { overlapMs: log.overlapMs, zone: log.zone, until: until(log), slots, links };
}

function clampInt(v, lo, hi, name) {
  if (!Number.isFinite(v)) throw new Nope('invalid', `Bad ${name}.`);
  return Math.min(hi, Math.max(lo, Math.round(v)));
}
