// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// Shared playlists: a snapshot of a playlist someone chose to share, kept under a short random id
// for streamdaylight.tech/p/{id} to show and Daylight to open. Only what the phone sends is kept
// (title, who shared it, covers, songs); the install that wrote it is the only one that may change
// or delete it. Songs are YouTube Music video ids, so a snapshot holds no audio and no accounts.

import { Nope } from './air.js';

export const MAX_SHARE_BYTES = 400_000;
export const MAX_SHARE_TRACKS = 1_000;
const ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789';

export const validShareId = (id) => /^[A-HJ-NP-Za-km-z2-9]{10}$/.test(String(id));
export const validVideoId = (id) => /^[A-Za-z0-9_-]{11}$/.test(String(id));

/** A fresh id: ten characters from an alphabet with no look-alikes (~58 bits). */
export function newShareId() {
  const bytes = crypto.getRandomValues(new Uint8Array(10));
  return [...bytes].map((b) => ALPHABET[b % ALPHABET.length]).join('');
}

// Covers only from the catalogue's own image hosts, so a snapshot can't point pages anywhere else.
const ART_HOSTS = /^(i\.ytimg\.com|i[0-9]\.ytimg\.com|lh[0-9]\.googleusercontent\.com|yt[0-9]\.ggpht\.com|yt[0-9]\.googleusercontent\.com|is[0-9]-ssl\.mzstatic\.com)$/;
export function validArt(url) {
  if (url == null || url === '') return null;
  try {
    const u = new URL(String(url));
    return u.protocol === 'https:' && ART_HOSTS.test(u.hostname) && String(url).length <= 600 ? u.toString() : null;
  } catch {
    return null;
  }
}

const text = (value, max) => {
  const s = String(value ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').trim();
  return s.length > max ? s.slice(0, max) : s;
};

/** The snapshot a phone sent, checked and trimmed to what's kept; refused when it isn't one. */
export function cleanSnapshot(body) {
  if (!body || typeof body !== 'object') throw new Nope('invalid', 'Expected a playlist.');
  const title = text(body.title, 150);
  if (!title) throw new Nope('invalid', 'A playlist needs a title.');
  if (!Array.isArray(body.tracks) || body.tracks.length === 0) throw new Nope('invalid', 'A playlist needs songs.');
  if (body.tracks.length > MAX_SHARE_TRACKS) throw new Nope('too_large', `At most ${MAX_SHARE_TRACKS} songs.`, 413);
  const tracks = body.tracks.map((t) => {
    if (!t || !validVideoId(t.id)) throw new Nope('invalid', 'Bad song.');
    const ms = Number(t.ms);
    return {
      id: t.id,
      title: text(t.title, 200) || 'Untitled',
      artist: text(t.artist, 200),
      art: validArt(t.art),
      ms: Number.isFinite(ms) && ms > 0 && ms < 24 * 3_600_000 ? Math.round(ms) : 0,
      video: t.video === true,
    };
  });
  return {
    title,
    by: text(body.by, 80),
    art: validArt(body.art),
    tracks,
  };
}
