// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// What Daylight pays for, and how little of it: a taste of the talking radio each day for every
// phone, and a ceiling over everyone together. A listener's own keys never come through here, so
// they aren't counted. Enforced unless ENFORCE_LIMITS is 'false' (local development only).

/** One install's use a day. `hello` is counted by address, which many phones on a mobile network share; `home` is Home's sentence and order, once for each part of the day. */
export const LIMITS = { hello: 300, home: 4, words: 12, speech: 4, eleven: 0, lastfm: 2_000, writes: 60, shares: 40 };

/** The same for builds signed with one of FAMILY_SIGNERS: Daylight's own test and private builds. */
export const FAMILY = { ...LIMITS, home: 40, words: 400, speech: 60, eleven: 12, shares: 100 };

/** Everyone's use together, a day: the most Daylight's accounts can be asked for. `air` is the shared stations' voicing. */
export const BUDGET = { home: 1_000, words: 1_000, speech: 250, eleven: 60, air: 300 };

/** The most one shared station in one region voices a day, so a single place can't use up `air`. */
export const STATION_AIR = 60;

export const enforced = (env) => env.ENFORCE_LIMITS !== 'false';

/** How many of [kind] an install may use today. */
export const allowance = (kind, family) => (family ? FAMILY : LIMITS)[kind] ?? 0;

/** Answers that are the model's trouble, not the asker's: what was counted for them is given back. */
export const unanswered = (status) => status === 404 || status === 429 || status >= 500;
