// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// Minimal, quiet station monitor and landing for Daylight FM (fm.streamdaylight.tech).
// Faithful to Daylight's wabi-sabi design guidelines: unhurried, quiet typography, zero AI marketing slop.

export const BUTTERFLY_SVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 72" class="brand-butterfly" aria-hidden="true"><g fill="currentColor"><path d="M48.7,38.4 C39.1,24.7 22.5,5.4 8.5,1.8 C3.7,0.3 2,1.7 2.5,7.3 C3.6,16.8 7,24.4 10.8,32.8 C12.2,36.7 15.4,37.9 20.2,38.3 L46.8,41.4 Z M38,32 C31,24 23,22 16,24 C14.7,24.4 14.7,25.9 15.7,26.7 C22,31.1 28.4,32.2 38,33.8 Z M29,20 C26.5,14.9 20.1,10.8 17.1,11.3 C15.7,11.5 15.9,13.1 16.6,14.1 C20.2,17.7 23.7,19.4 29,21.2 Z M24.5,22.3 C20.8,19.2 16.3,17.9 13.4,19 C12,19.5 12.1,21 13.1,21.5 C16.5,23.3 19.7,23.5 24.5,23.7 Z" fill-rule="evenodd"/><path d="M47.7,41.9 C38,39.6 26.7,38.6 20.1,39.5 C13.1,40.2 10.9,45.8 14.1,52.6 C17.4,60.2 24.7,67.3 30,69.5 C35.6,71.9 40,68.3 42.7,62.6 C45.2,57.3 48.9,49.3 49.4,44.2 Z M44,43 C37,41.7 25.1,41.8 20.3,43.2 C18.4,43.8 18.8,45.3 20.4,45.4 C29,46.4 34.4,46.6 44,43.9 Z M44.9,44.7 C37.8,46.9 29.1,48.5 22.9,52.5 C21.5,53.5 22.2,55.3 23.7,55.2 C31.3,53.2 37.4,50.5 45.3,45.6 Z M45.5,46.8 C41.2,51.4 35.5,58.8 31.4,63.4 C30.2,64.8 31.1,66.7 32.7,66.4 C37.6,63.1 43.6,54.1 46.4,47.3 Z" fill-rule="evenodd"/><g transform="translate(100 0) scale(-1 1)"><path d="M48.7,38.4 C39.1,24.7 22.5,5.4 8.5,1.8 C3.7,0.3 2,1.7 2.5,7.3 C3.6,16.8 7,24.4 10.8,32.8 C12.2,36.7 15.4,37.9 20.2,38.3 L46.8,41.4 Z M38,32 C31,24 23,22 16,24 C14.7,24.4 14.7,25.9 15.7,26.7 C22,31.1 28.4,32.2 38,33.8 Z M29,20 C26.5,14.9 20.1,10.8 17.1,11.3 C15.7,11.5 15.9,13.1 16.6,14.1 C20.2,17.7 23.7,19.4 29,21.2 Z M24.5,22.3 C20.8,19.2 16.3,17.9 13.4,19 C12,19.5 12.1,21 13.1,21.5 C16.5,23.3 19.7,23.5 24.5,23.7 Z" fill-rule="evenodd"/><path d="M47.7,41.9 C38,39.6 26.7,38.6 20.1,39.5 C13.1,40.2 10.9,45.8 14.1,52.6 C17.4,60.2 24.7,67.3 30,69.5 C35.6,71.9 40,68.3 42.7,62.6 C45.2,57.3 48.9,49.3 49.4,44.2 Z M44,43 C37,41.7 25.1,41.8 20.3,43.2 C18.4,43.8 18.8,45.3 20.4,45.4 C29,46.4 34.4,46.6 44,43.9 Z M44.9,44.7 C37.8,46.9 29.1,48.5 22.9,52.5 C21.5,53.5 22.2,55.3 23.7,55.2 C31.3,53.2 37.4,50.5 45.3,45.6 Z M45.5,46.8 C41.2,51.4 35.5,58.8 31.4,63.4 C30.2,64.8 31.1,66.7 32.7,66.4 C37.6,63.1 43.6,54.1 46.4,47.3 Z" fill-rule="evenodd"/></g><path d="M50,27.8 C48.3,27.8 47.8,29.4 48.2,31.1 C47.3,33.1 46.9,35.8 47.4,40.4 C47.8,45.2 48.2,51.4 48.6,59.8 C48.7,63.4 49.2,65.5 50,65.5 C50.8,65.5 51.3,63.4 51.4,59.8 C51.8,51.4 52.2,45.2 52.6,40.4 C53.1,35.8 52.7,33.1 51.8,31.1 C52.2,29.4 51.7,27.8 50,27.8 Z"/></g><path d="M49.1,29 L47.1,25.5 M50.9,29 L52.9,25.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/></svg>`;

export const WORDMARK_SVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1210 359" class="brand-wordmark" aria-label="Daylight"><g transform="translate(0 359) scale(.1 -.1)" fill="currentColor"><path d="M1640 2893 c0 -598 0 -598 -31 -538 -102 197 -279 338 -478 380 -277 58 -528 -6 -723 -185 -199 -182 -301 -458 -301 -815 0 -350 90 -603 282 -795 152 -152 325 -220 557 -220 287 0 517 136 662 390 32 55 32 55 32 -147 l0 -203 125 0 125 0 0 1365 0 1365 -125 0 -125 0 0 -597z m-480 -359 c268 -79 441 -338 470 -699 46 -592 -310 -1015 -765 -906 -343 82 -533 404 -512 865 16 363 158 610 411 715 128 53 271 62 396 25z M5940 2125 l0 -1365 125 0 125 0 0 1365 0 1365 -125 0 -125 0 0 -1365z M9280 2125 l0 -1365 125 0 124 0 3 693 c3 692 3 692 40 771 115 238 414 372 699 312 166 -35 258 -129 305 -306 15 -58 18 -146 21 -767 l4 -703 120 0 120 0 -3 763 c-3 762 -3 762 -34 847 -57 161 -139 255 -280 321 -199 94 -472 86 -689 -20 -107 -53 -196 -131 -282 -246 -22 -30 -22 -30 -23 518 l0 547 -125 0 -125 0 0 -1365z M6641 3382 c-98 -54 -91 -196 12 -243 53 -24 91 -24 144 0 83 38 103 148 39 218 -31 34 -39 37 -97 41 -49 2 -72 -1 -98 -16z M11350 3025 l0 -305 -140 0 -140 0 0 -95 0 -95 140 0 140 0 0 -679 c0 -744 3 -792 58 -914 71 -156 233 -220 475 -188 126 17 117 8 117 121 0 97 0 97 -57 88 -116 -19 -226 6 -280 64 -60 64 -58 38 -61 806 l-3 702 201 0 200 0 0 95 0 95 -200 0 -200 0 0 305 0 305 -125 0 -125 0 0 -305z M2835 2744 c-255 -39 -431 -149 -525 -326 -37 -70 -70 -178 -70 -231 0 -38 0 -38 117 -35 118 3 118 3 125 55 23 161 146 290 323 338 33 8 112 18 175 21 230 12 386 -58 457 -205 41 -84 41 -224 0 -294 -58 -98 -155 -138 -457 -187 -548 -91 -751 -212 -816 -486 -20 -84 -14 -244 12 -319 52 -153 165 -258 348 -322 113 -40 363 -44 501 -9 174 45 308 127 405 248 l45 57 6 -67 c11 -117 62 -196 147 -229 51 -20 239 -23 297 -6 28 9 30 12 33 69 3 59 3 59 -72 59 -60 0 -80 4 -103 21 -59 44 -57 23 -64 704 -7 696 -9 714 -75 848 -47 96 -136 188 -224 230 -151 73 -375 99 -585 66z m633 -1229 c-3 -220 -3 -220 -41 -299 -95 -199 -296 -309 -567 -310 -280 -2 -429 102 -460 321 -31 223 90 370 364 442 42 11 156 32 253 46 245 37 408 88 440 138 11 17 15 -83 11 -338z M7859 2751 c-337 -47 -584 -277 -674 -626 -32 -124 -44 -352 -26 -490 65 -494 392 -785 857 -762 266 13 489 140 613 349 32 53 32 53 28 -212 -5 -291 -11 -334 -69 -443 -60 -112 -150 -184 -293 -233 -75 -26 -91 -28 -245 -28 -133 -1 -178 3 -230 18 -193 57 -309 156 -362 311 -17 50 -17 50 -137 53 -142 3 -136 10 -96 -116 101 -320 495 -511 955 -462 324 34 536 157 638 371 89 184 92 230 92 1342 l0 897 -125 0 -125 0 0 -192 c0 -193 0 -193 -36 -130 -44 78 -140 182 -214 232 -142 95 -371 146 -551 121z m289 -207 c371 -76 581 -482 486 -945 -74 -366 -367 -583 -709 -527 -227 37 -392 174 -474 393 -78 208 -74 519 9 717 114 274 395 422 688 362z M4003 2708 c2 -7 169 -432 370 -943 366 -931 366 -931 351 -1005 -22 -106 -60 -215 -99 -286 -73 -130 -150 -166 -312 -145 -145 18 -133 26 -133 -83 0 -108 -4 -104 130 -126 292 -46 456 48 592 336 21 46 214 557 427 1136 214 579 394 1066 400 1081 6 16 11 33 11 38 0 5 -54 9 -124 9 -109 0 -125 -2 -131 -17 -4 -10 -133 -367 -286 -793 -344 -953 -304 -852 -319 -815 -27 71 -496 1286 -557 1445 l-68 175 -129 3 c-101 2 -127 0 -123 -10z M6600 1740 l0 -980 125 0 125 0 0 980 0 980 -125 0 -125 0 0 -980z"/></g></svg>`;

export function showFor(stationId, now = new Date()) {
  const hour = now.getHours();
  const day = now.getDay();
  if (stationId === 'pop') {
    if (hour >= 0 && hour <= 5) return { name: 'Pop After Hours', host: 'Sol', brief: 'the overnight show: softer pop and easy late-night company' };
    if (hour >= 6 && hour <= 10) return { name: 'Pop Breakfast', host: 'Kiki', brief: 'the morning show: upbeat, chatty, the biggest pop songs to start the day' };
    if (hour >= 11 && hour <= 17) {
      if (day === 5) return { name: 'Release Day', host: 'Remi', brief: "the Friday afternoon show built around the week's new pop releases" };
      return { name: 'The Hook', host: 'Remi', brief: 'the afternoon show: the biggest hooks and newest singles' };
    }
    return { name: 'Pop Tonight', host: 'Lena', brief: "the evening show: the night's pop, new releases and stories first" };
  }
  if (stationId === 'hiphop') {
    if (hour >= 0 && hour <= 5) return { name: 'Late Bars', host: 'Cass', brief: 'the overnight show: laid back, deeper cuts and late-night stories' };
    if (hour >= 6 && hour <= 10) return { name: 'Early Bars', host: 'Marcus', brief: 'the morning show: steady, confident, records to get going to' };
    if (hour >= 11 && hour <= 17) {
      if (day === 0) return { name: 'Sunday Classics', host: 'Malik', brief: 'the Sunday afternoon show: the records that built hip hop' };
      return { name: 'Heavy Rotation', host: 'Malik', brief: "the afternoon show: what's big right now, new drops and stories" };
    }
    return { name: 'Prime Time', host: 'Nate', brief: "the evening show: the biggest records of the night, new drops first" };
  }
  return { name: 'Daylight FM', host: 'Host', brief: 'live radio tuned for this hour' };
}

export function parseSlots(slots, now) {
  const list = [];
  for (const s of slots || []) {
    let title = 'Song on Air';
    let artist = 'Various Artists';
    let artwork = '';
    let duration = (s.endsAt - s.startsAt) || 180000;
    try {
      const parsed = JSON.parse(s.t);
      if (parsed.tracks && parsed.tracks[0]) {
        const t = parsed.tracks[0];
        title = t.title || title;
        artist = t.artist || artist;
        artwork = t.artwork || artwork;
        duration = t.duration || duration;
      }
    } catch (_) {}
    list.push({
      key: s.key,
      startsAt: s.startsAt,
      endsAt: s.endsAt,
      title,
      artist,
      artwork,
      duration,
    });
  }
  const current = list.find((s) => now >= s.startsAt && now < s.endsAt) || list[0] || null;
  const upcoming = list.filter((s) => !current || s.startsAt > current.startsAt).slice(0, 6);
  return { current, upcoming };
}

export async function renderFmPage(request, env) {
  const now = Date.now();
  const url = new URL(request.url);
  const base = `${url.protocol}//${url.host}`;
  const region = 'US';

  let popData = { slots: [] };
  let hiphopData = { slots: [] };

  try {
    const popStub = env.AIR.get(env.AIR.idFromName(`pop:${region}`));
    popData = await popStub.read(now, `${base}/v1/clip/pop/${region}`);
  } catch (e) {
    console.warn('pop read failed', e);
  }

  try {
    const hiphopStub = env.AIR.get(env.AIR.idFromName(`hiphop:${region}`));
    hiphopData = await hiphopStub.read(now, `${base}/v1/clip/hiphop/${region}`);
  } catch (e) {
    console.warn('hiphop read failed', e);
  }

  const popParsed = parseSlots(popData.slots, now);
  const hiphopParsed = parseSlots(hiphopData.slots, now);
  const popShow = showFor('pop', new Date());
  const hiphopShow = showFor('hiphop', new Date());

  const initialPayload = JSON.stringify({
    timestamp: now,
    pop: { show: popShow, ...popParsed },
    hiphop: { show: hiphopShow, ...hiphopParsed },
  }).replace(/</g, '\\u003c');

  const html = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Daylight FM</title>
  <meta name="theme-color" content="#0a0713">
  <meta name="description" content="Daylight FM. Live shared radio on Android, tuned to the hour.">
  <link rel="icon" href="https://streamdaylight.tech/assets/favicon.svg" type="image/svg+xml">
  <style>
    :root {
      --bg: #0d0815;
      --fg: #f6eefb;
      --fg-2: rgba(246, 238, 251, 0.72);
      --fg-3: rgba(246, 238, 251, 0.44);
      --line: rgba(246, 238, 251, 0.12);
      --line-faint: rgba(246, 238, 251, 0.06);
      --panel: rgba(255, 255, 255, 0.035);
      --gold: #f7c948;
      --gold-bg: rgba(247, 201, 72, 0.12);
      --ease: cubic-bezier(0.16, 1, 0.3, 1);
    }

    * { box-sizing: border-box; margin: 0; padding: 0; }

    body {
      background-color: var(--bg);
      color: var(--fg);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
      line-height: 1.45;
      min-height: 100vh;
      display: flex;
      flex-direction: column;
      -webkit-font-smoothing: antialiased;
      background-image: radial-gradient(100% 70% at 50% -10%, rgba(122, 44, 158, 0.22), transparent 75%);
      background-attachment: fixed;
    }

    a { color: inherit; text-decoration: none; }

    .wrap {
      max-width: 980px;
      margin: 0 auto;
      padding: 0 24px;
      width: 100%;
    }

    /* Top bar */
    .header {
      padding: 32px 0 20px;
      display: flex;
      align-items: center;
      justify-content: space-between;
    }

    .brand-link {
      display: inline-flex;
      align-items: center;
      gap: 12px;
      color: var(--fg);
    }

    .brand-butterfly {
      width: 28px;
      height: 20px;
      color: #df7b64;
    }

    .brand-wordmark {
      width: 86px;
      height: 24px;
      color: var(--fg);
    }

    .fm-pill {
      font-size: 11px;
      font-weight: 700;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      padding: 2px 7px;
      border-radius: 99px;
      background: var(--gold-bg);
      color: var(--gold);
      border: 1px solid rgba(247, 201, 72, 0.3);
    }

    .header-links {
      display: flex;
      align-items: center;
      gap: 18px;
      font-size: 14px;
      color: var(--fg-2);
    }

    .header-links a:hover {
      color: var(--fg);
    }

    .btn-quiet {
      padding: 7px 15px;
      border-radius: 99px;
      border: 1px solid var(--line);
      background: rgba(255, 255, 255, 0.04);
      transition: background 0.15s, border-color 0.15s;
    }

    .btn-quiet:hover {
      background: rgba(255, 255, 255, 0.08);
      border-color: rgba(246, 238, 251, 0.25);
    }

    /* Hero / Statement */
    .statement {
      padding: 44px 0 36px;
      border-bottom: 1px solid var(--line-faint);
    }

    .statement h1 {
      font-size: clamp(26px, 4vw, 38px);
      font-weight: 550;
      letter-spacing: -0.03em;
      margin-bottom: 8px;
    }

    .statement p {
      font-size: clamp(15px, 1.8vw, 17px);
      color: var(--fg-2);
      max-width: 64ch;
      text-wrap: balance;
    }

    /* Stations Section */
    .stations-section {
      padding: 36px 0 60px;
      flex-grow: 1;
    }

    .stations-tabs {
      display: flex;
      gap: 8px;
      margin-bottom: 28px;
    }

    .tab-btn {
      appearance: none;
      border: 1px solid var(--line);
      background: transparent;
      color: var(--fg-2);
      font-family: inherit;
      font-size: 14px;
      font-weight: 500;
      padding: 8px 18px;
      border-radius: 99px;
      cursor: pointer;
      display: inline-flex;
      align-items: center;
      gap: 8px;
      transition: all 0.18s;
    }

    .tab-btn.is-active {
      background: rgba(246, 238, 251, 0.12);
      border-color: rgba(246, 238, 251, 0.3);
      color: var(--fg);
    }

    .dot {
      width: 6px;
      height: 6px;
      border-radius: 50%;
      background: var(--gold);
    }

    .station-view {
      display: none;
    }

    .station-view.is-visible {
      display: block;
    }

    /* Station Board */
    .station-board {
      background: var(--panel);
      border: 1px solid var(--line);
      border-radius: 20px;
      padding: 28px;
    }

    .listening-bar {
      display: inline-flex;
      align-items: center;
      gap: 7px;
      font-size: 11px;
      font-weight: 600;
      letter-spacing: 0.1em;
      text-transform: uppercase;
      color: var(--gold);
      margin-bottom: 12px;
    }

    .station-heading {
      display: flex;
      align-items: baseline;
      gap: 12px;
      margin-bottom: 6px;
    }

    .station-name {
      font-size: 28px;
      font-weight: 600;
      letter-spacing: -0.03em;
    }

    .genre-badge {
      font-size: 11px;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      padding: 2px 8px;
      border-radius: 99px;
      border: 1px solid var(--line);
      color: var(--fg-2);
    }

    .show-line {
      font-size: 14px;
      color: var(--fg-2);
      margin-bottom: 24px;
    }

    /* Track Lockup */
    .track-lockup {
      display: flex;
      gap: 20px;
      align-items: center;
      padding: 16px;
      background: rgba(0, 0, 0, 0.35);
      border: 1px solid var(--line-faint);
      border-radius: 14px;
      margin-bottom: 32px;
    }

    .art-img {
      width: 80px;
      height: 80px;
      border-radius: 12px;
      object-fit: cover;
      background: rgba(255, 255, 255, 0.04);
      flex-shrink: 0;
    }

    .track-details {
      flex-grow: 1;
      min-width: 0;
    }

    .track-title {
      font-size: 18px;
      font-weight: 600;
      letter-spacing: -0.015em;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
      margin-bottom: 2px;
    }

    .track-artist {
      font-size: 13px;
      color: var(--fg-2);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
      margin-bottom: 10px;
    }

    .bar-track {
      height: 3px;
      background: rgba(255, 255, 255, 0.08);
      border-radius: 99px;
      overflow: hidden;
      margin-bottom: 6px;
    }

    .bar-fill {
      height: 100%;
      background: var(--gold);
      border-radius: 99px;
      width: 0%;
      transition: width 0.9s linear;
    }

    .time-left {
      font-size: 12px;
      color: var(--fg-3);
      font-variant-numeric: tabular-nums;
      text-align: right;
    }

    /* Queue */
    .hour-label {
      font-size: 11px;
      font-weight: 600;
      letter-spacing: 0.12em;
      text-transform: uppercase;
      color: var(--fg-3);
      margin-bottom: 12px;
    }

    .queue-list {
      display: flex;
      flex-direction: column;
      gap: 6px;
    }

    .queue-item {
      display: flex;
      align-items: center;
      gap: 14px;
      padding: 8px 10px;
      border-radius: 10px;
      transition: background 0.15s;
    }

    .queue-item:hover {
      background: rgba(255, 255, 255, 0.03);
    }

    .queue-thumb {
      width: 34px;
      height: 34px;
      border-radius: 6px;
      object-fit: cover;
      background: rgba(255, 255, 255, 0.04);
      flex-shrink: 0;
    }

    .queue-meta {
      flex-grow: 1;
      min-width: 0;
    }

    .queue-name {
      font-size: 13px;
      font-weight: 500;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .queue-sub {
      font-size: 12px;
      color: var(--fg-3);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .queue-time {
      font-size: 12px;
      color: var(--fg-3);
      font-variant-numeric: tabular-nums;
      flex-shrink: 0;
    }

    /* Footer */
    .footer {
      border-top: 1px solid var(--line-faint);
      padding: 32px 0 48px;
      font-size: 13px;
      color: var(--fg-3);
    }

    .footer-inner {
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      align-items: center;
      gap: 16px;
    }

    .footer-links {
      display: flex;
      gap: 16px;
    }

    .footer-links a:hover {
      color: var(--fg);
    }

    @media (max-width: 640px) {
      .header { padding-top: 20px; }
      .statement { padding: 24px 0 20px; }
      .station-board { padding: 20px 16px; }
      .track-lockup { padding: 12px; gap: 14px; }
      .art-img { width: 68px; height: 68px; }
    }
  </style>
</head>
<body>
  <div class="wrap">
    <header class="header">
      <a class="brand-link" href="https://streamdaylight.tech/" aria-label="Daylight">
        ${BUTTERFLY_SVG}
        ${WORDMARK_SVG}
        <span class="fm-pill">fm</span>
      </a>
      <div class="header-links">
        <a href="https://streamdaylight.tech/">Daylight</a>
        <a href="https://github.com/sh1vvy/daylight">GitHub</a>
        <a class="btn-quiet" href="https://streamdaylight.tech/#download">Get App</a>
      </div>
    </header>

    <section class="statement">
      <h1>Daylight FM</h1>
      <p>
        Pop and Hip Hop on the air right now. Synchronized radio for Android, with presenters who speak over the intro and step out of the way before the singing begins.
      </p>
    </section>

    <main class="stations-section">
      <div class="stations-tabs">
        <button class="tab-btn is-active" id="tab-pop" onclick="switchStation('pop')">
          <span class="dot"></span>
          <span>Pop Radio</span>
        </button>
        <button class="tab-btn" id="tab-hiphop" onclick="switchStation('hiphop')">
          <span class="dot" style="opacity: 0.4"></span>
          <span>Hip Hop Radio</span>
        </button>
      </div>

      <!-- Pop Station Board -->
      <section class="station-view is-visible" id="view-pop">
        <div class="station-board">
          <div class="listening-bar">
            <span>●</span>
            <span id="pop-status-badge">LISTENING • ${escapeHtml(popShow.name.toUpperCase())}</span>
          </div>
          <div class="station-heading">
            <span class="station-name">daylight</span>
            <span class="genre-badge">POP</span>
          </div>
          <div class="show-line" id="pop-show-line">
            Hosted by ${escapeHtml(popShow.host)} • ${escapeHtml(popShow.brief)}
          </div>

          <div class="track-lockup">
            <img class="art-img" id="pop-art" src="${escapeHtml(popParsed.current?.artwork || '')}" alt="" onerror="this.style.opacity=0.2">
            <div class="track-details">
              <div class="track-title" id="pop-title">${escapeHtml(popParsed.current?.title || 'Tuned in')}</div>
              <div class="track-artist" id="pop-artist">${escapeHtml(popParsed.current?.artist || 'Pop Radio')}</div>
              <div class="bar-track">
                <div class="bar-fill" id="pop-fill"></div>
              </div>
              <div class="time-left" id="pop-time-left">0:00 left</div>
            </div>
          </div>

          <div class="hour-label">The Hour</div>
          <div class="queue-list" id="pop-queue">
            ${renderQueue(popParsed.upcoming)}
          </div>
        </div>
      </section>

      <!-- Hip Hop Station Board -->
      <section class="station-view" id="view-hiphop">
        <div class="station-board">
          <div class="listening-bar">
            <span>●</span>
            <span id="hiphop-status-badge">LISTENING • ${escapeHtml(hiphopShow.name.toUpperCase())}</span>
          </div>
          <div class="station-heading">
            <span class="station-name">daylight</span>
            <span class="genre-badge">HIP HOP</span>
          </div>
          <div class="show-line" id="hiphop-show-line">
            Hosted by ${escapeHtml(hiphopShow.host)} • ${escapeHtml(hiphopShow.brief)}
          </div>

          <div class="track-lockup">
            <img class="art-img" id="hiphop-art" src="${escapeHtml(hiphopParsed.current?.artwork || '')}" alt="" onerror="this.style.opacity=0.2">
            <div class="track-details">
              <div class="track-title" id="hiphop-title">${escapeHtml(hiphopParsed.current?.title || 'Tuned in')}</div>
              <div class="track-artist" id="hiphop-artist">${escapeHtml(hiphopParsed.current?.artist || 'Hip Hop Radio')}</div>
              <div class="bar-track">
                <div class="bar-fill" id="hiphop-fill"></div>
              </div>
              <div class="time-left" id="hiphop-time-left">0:00 left</div>
            </div>
          </div>

          <div class="hour-label">The Hour</div>
          <div class="queue-list" id="hiphop-queue">
            ${renderQueue(hiphopParsed.upcoming)}
          </div>
        </div>
      </section>
    </main>

    <footer class="footer">
      <div class="footer-inner">
        <div>Daylight FM is part of Daylight — music for Android.</div>
        <div class="footer-links">
          <a href="https://streamdaylight.tech/">streamdaylight.tech</a>
          <a href="https://github.com/sh1vvy/daylight">GitHub</a>
          <a href="https://jam.sh1vvy.com">Jam</a>
        </div>
      </div>
    </footer>
  </div>

  <script>
    const INITIAL_STATE = ${initialPayload};
    let popState = INITIAL_STATE.pop;
    let hiphopState = INITIAL_STATE.hiphop;
    let activeStation = 'pop';

    function switchStation(id) {
      activeStation = id;
      document.querySelectorAll('.tab-btn').forEach(b => b.classList.remove('is-active'));
      document.querySelectorAll('.tab-btn .dot').forEach(d => d.style.opacity = '0.4');
      document.querySelectorAll('.station-view').forEach(v => v.classList.remove('is-visible'));

      const activeBtn = document.getElementById('tab-' + id);
      const activeView = document.getElementById('view-' + id);
      if (activeBtn) {
        activeBtn.classList.add('is-active');
        const dot = activeBtn.querySelector('.dot');
        if (dot) dot.style.opacity = '1';
      }
      if (activeView) activeView.classList.add('is-visible');
    }

    function formatLeft(sec) {
      if (!sec || isNaN(sec) || sec <= 0) return '0:00 left';
      const m = Math.floor(sec / 60);
      const s = Math.floor(sec % 60);
      return m + ':' + (s < 10 ? '0' : '') + s + ' left';
    }

    function formatDuration(sec) {
      if (!sec || isNaN(sec) || sec <= 0) return '0:00';
      const m = Math.floor(sec / 60);
      const s = Math.floor(sec % 60);
      return m + ':' + (s < 10 ? '0' : '') + s;
    }

    function tickStation(id, state) {
      if (!state || !state.current) return;
      const cur = state.current;
      const now = Date.now();
      const totalSec = Math.max(1, (cur.endsAt - cur.startsAt) / 1000);
      const elapsedSec = Math.max(0, (now - cur.startsAt) / 1000);
      const leftSec = Math.max(0, (cur.endsAt - now) / 1000);
      const pct = Math.min(100, Math.max(0, (elapsedSec / totalSec) * 100));

      const fill = document.getElementById(id + '-fill');
      const leftEl = document.getElementById(id + '-time-left');

      if (fill) fill.style.width = pct + '%';
      if (leftEl) leftEl.textContent = formatLeft(leftSec);
    }

    function updateDOM(id, state) {
      if (!state) return;
      if (state.show) {
        const badge = document.getElementById(id + '-status-badge');
        const line = document.getElementById(id + '-show-line');
        if (badge) badge.textContent = 'LISTENING • ' + state.show.name.toUpperCase();
        if (line) line.textContent = 'Hosted by ' + state.show.host + ' • ' + state.show.brief;
      }
      if (state.current) {
        const cur = state.current;
        const art = document.getElementById(id + '-art');
        const title = document.getElementById(id + '-title');
        const artist = document.getElementById(id + '-artist');
        if (art && cur.artwork) art.src = cur.artwork;
        if (title) title.textContent = cur.title;
        if (artist) artist.textContent = cur.artist;
      }
      if (state.upcoming) {
        const queue = document.getElementById(id + '-queue');
        if (queue) {
          queue.innerHTML = state.upcoming.map(t => \`
            <div class="queue-item">
              <img class="queue-thumb" src="\${t.artwork || ''}" alt="" onerror="this.style.opacity=0.2">
              <div class="queue-meta">
                <div class="queue-name">\${escapeHtml(t.title)}</div>
                <div class="queue-sub">\${escapeHtml(t.artist)}</div>
              </div>
              <div class="queue-time">\${formatDuration((t.endsAt - t.startsAt) / 1000)}</div>
            </div>
          \`).join('');
        }
      }
    }

    function escapeHtml(str) {
      if (!str) return '';
      return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
    }

    setInterval(() => {
      tickStation('pop', popState);
      tickStation('hiphop', hiphopState);
    }, 1000);

    tickStation('pop', popState);
    tickStation('hiphop', hiphopState);

    async function sync(id) {
      try {
        const res = await fetch('/v1/air/' + id + '/US');
        if (!res.ok) return;
        const data = await res.json();
        const now = Date.now();
        const list = [];
        for (const s of (data.slots || [])) {
          let title = 'Song on Air', artist = 'Various Artists', artwork = '';
          try {
            const p = JSON.parse(s.t);
            if (p.tracks && p.tracks[0]) {
              title = p.tracks[0].title || title;
              artist = p.tracks[0].artist || artist;
              artwork = p.tracks[0].artwork || artwork;
            }
          } catch (_) {}
          list.push({ key: s.key, startsAt: s.startsAt, endsAt: s.endsAt, title, artist, artwork });
        }
        const current = list.find(s => now >= s.startsAt && now < s.endsAt) || list[0] || null;
        const upcoming = list.filter(s => !current || s.startsAt > current.startsAt).slice(0, 6);
        const next = { current, upcoming };
        if (id === 'pop') { popState = { ...popState, ...next }; updateDOM('pop', popState); }
        if (id === 'hiphop') { hiphopState = { ...hiphopState, ...next }; updateDOM('hiphop', hiphopState); }
      } catch (e) {}
    }

    setInterval(() => {
      sync('pop');
      sync('hiphop');
    }, 20000);
  </script>
</body>
</html>`;

  return new Response(html, {
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'public, max-age=15, stale-while-revalidate=60',
    },
  });
}

function renderQueue(upcoming) {
  if (!upcoming || !upcoming.length) {
    return `<div style="font-size:13px;color:rgba(246,238,251,0.4);padding:8px 10px;">Broadcasting live on air...</div>`;
  }
  return upcoming.map((t) => `
    <div class="queue-item">
      <img class="queue-thumb" src="${escapeHtml(t.artwork || '')}" alt="" onerror="this.style.opacity=0.2">
      <div class="queue-meta">
        <div class="queue-name">${escapeHtml(t.title)}</div>
        <div class="queue-sub">${escapeHtml(t.artist)}</div>
      </div>
      <div class="queue-time">${formatDuration(t.endsAt - t.startsAt)}</div>
    </div>
  `).join('');
}

function formatDuration(ms) {
  const sec = Math.max(0, Math.floor(ms / 1000));
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${s < 10 ? '0' : ''}${s}`;
}

function escapeHtml(str) {
  if (!str) return '';
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}
