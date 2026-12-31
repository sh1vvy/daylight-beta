// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
// What a person sees on jam.streamdaylight.tech: `/j/{code}`, the invite a shared link opens when
// Daylight doesn't catch it first (`/` itself goes to streamdaylight.tech/together, where codes are
// typed). Dressed as Listen together on the site: sunrise, the site's bar, type and corners.

export const escape = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
export const spacedCode = code => `${code.slice(0, 3)} ${code.slice(3)}`;
const PACKAGE = 'com.sh1vvy.daylight.next';

// The Daylight butterfly, one wing drawn twice.
const WING = '<path d="M48.7,38.4 C39.1,24.7 22.5,5.4 8.5,1.8 C3.7,0.3 2,1.7 2.5,7.3 C3.6,16.8 7,24.4 10.8,32.8 C12.2,36.7 15.4,37.9 20.2,38.3 L46.8,41.4 Z M38,32 C31,24 23,22 16,24 C14.7,24.4 14.7,25.9 15.7,26.7 C22,31.1 28.4,32.2 38,33.8 Z M29,20 C26.5,14.9 20.1,10.8 17.1,11.3 C15.7,11.5 15.9,13.1 16.6,14.1 C20.2,17.7 23.7,19.4 29,21.2 Z M24.5,22.3 C20.8,19.2 16.3,17.9 13.4,19 C12,19.5 12.1,21 13.1,21.5 C16.5,23.3 19.7,23.5 24.5,23.7 Z" fill-rule="evenodd"/><path d="M47.7,41.9 C38,39.6 26.7,38.6 20.1,39.5 C13.1,40.2 10.9,45.8 14.1,52.6 C17.4,60.2 24.7,67.3 30,69.5 C35.6,71.9 40,68.3 42.7,62.6 C45.2,57.3 48.9,49.3 49.4,44.2 Z M44,43 C37,41.7 25.1,41.8 20.3,43.2 C18.4,43.8 18.8,45.3 20.4,45.4 C29,46.4 34.4,46.6 44,43.9 Z M44.9,44.7 C37.8,46.9 29.1,48.5 22.9,52.5 C21.5,53.5 22.2,55.3 23.7,55.2 C31.3,53.2 37.4,50.5 45.3,45.6 Z M45.5,46.8 C41.2,51.4 35.5,58.8 31.4,63.4 C30.2,64.8 31.1,66.7 32.7,66.4 C37.6,63.1 43.6,54.1 46.4,47.3 Z" fill-rule="evenodd"/>';
const BUTTERFLY = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 72"><g fill="currentColor">${WING}<g transform="translate(100 0) scale(-1 1)">${WING}</g><path d="M50,27.8 C48.3,27.8 47.8,29.4 48.2,31.1 C47.3,33.1 46.9,35.8 47.4,40.4 C47.8,45.2 48.2,51.4 48.6,59.8 C48.7,63.4 49.2,65.5 50,65.5 C50.8,65.5 51.3,63.4 51.4,59.8 C51.8,51.4 52.2,45.2 52.6,40.4 C53.1,35.8 52.7,33.1 51.8,31.1 C52.2,29.4 51.7,27.8 50,27.8 Z"/></g><path d="M49.1,29 L47.1,25.5 M50.9,29 L52.9,25.5" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"/></svg>`;
const ICON = `data:image/svg+xml,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="-14 -28 128 128"><rect x="-14" y="-28" width="128" height="128" rx="28"/>${BUTTERFLY.replace(/^<svg[^>]*>|<\/svg>$/g, '').replaceAll('currentColor', '#fff')}</svg>`)}`;

const STYLE = `
:root{--ink:#2A1720;--muted:#4E2E3B;--line:rgba(201,154,166,.6);--cell:rgba(42,23,32,.06);--cell-line:rgba(42,23,32,.2);--accent:#E8705A;
--spring:cubic-bezier(.34,1.5,.64,1);--soft:cubic-bezier(.22,1,.36,1)}
*{box-sizing:border-box}html{background:#7F98D6}
body{margin:0;min-height:100vh;min-height:100dvh;color:var(--ink);font:400 17px/1.45 Figtree,system-ui,sans-serif;
background:linear-gradient(180deg,#7F98D6 0%,#B9A9DA 30%,#F2B9BF 56%,#FFC9B5 74%,#FFE6D8 100%);background-attachment:fixed;
display:flex;flex-direction:column;-webkit-font-smoothing:antialiased;-webkit-tap-highlight-color:transparent;overflow-x:clip}
::selection{background:rgba(255,180,91,.45)}
a:focus-visible,button:focus-visible,summary:focus-visible{outline:2px solid #FFB45B;outline-offset:4px;border-radius:8px}
.sky{position:fixed;inset:0;pointer-events:none;overflow:hidden}
.sky::before{content:"";position:absolute;inset:auto -20% -30% -20%;height:70%;background:radial-gradient(50% 60% at 50% 100%,rgba(255,214,170,.85),transparent 70%)}
.clouds{position:absolute;left:-20%;right:-20%;bottom:-8vh;height:44vh;filter:blur(26px);opacity:.9;
background:radial-gradient(38% 60% at 12% 78%,#FFF1E8,transparent 70%),radial-gradient(30% 55% at 38% 88%,#FFF4EC,transparent 70%),
radial-gradient(34% 62% at 64% 80%,#FFF1E8,transparent 70%),radial-gradient(30% 50% at 88% 86%,#FFF4EC,transparent 70%),
radial-gradient(60% 40% at 50% 100%,#FFF6F0,transparent 75%);animation:drift 60s ease-in-out infinite alternate}
.grain{position:fixed;inset:0;pointer-events:none;opacity:.07;mix-blend-mode:overlay;z-index:9;
background-image:url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='160' height='160'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='.9' numOctaves='2' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)'/%3E%3C/svg%3E")}
nav.top{position:relative;z-index:2;display:flex;align-items:center;justify-content:space-between;width:100%;
padding:max(16px,env(safe-area-inset-top)) 20px 16px}
.mark{display:flex;align-items:center;gap:10px;color:var(--ink);text-decoration:none}.mark svg{width:31px;height:22px}
.mark span{display:none;font-size:21px;line-height:1;font-weight:480;letter-spacing:-.05em}
.links{display:flex;gap:16px;font-size:14px;font-weight:500;letter-spacing:-.01em}
.links a{color:var(--ink);opacity:.85;text-decoration:none;position:relative;transition:opacity .3s}
.links a::after{content:"";position:absolute;left:0;right:0;bottom:-4px;height:1.5px;border-radius:2px;background:currentColor;transform:scaleX(0);transform-origin:right;transition:transform .5s var(--soft)}
.links a:hover{opacity:1}.links a:hover::after,.links a[aria-current]::after{transform:scaleX(1);transform-origin:left}
main{position:relative;z-index:1;flex:1;width:100%;max-width:1240px;margin:0 auto;padding:0 20px;display:flex;flex-direction:column}
.stage{flex:1;display:flex;flex-direction:column;justify-content:center;padding:48px 0 72px;max-width:560px}
h1{font:620 clamp(40px,min(10.4vw,12vh),112px)/1.04 Figtree,sans-serif;letter-spacing:-.045em;margin:0 0 16px}
.lede{color:var(--muted);margin:0 0 36px;max-width:34ch;font-size:clamp(17px,1.5vw,20px)}
.go{appearance:none;border:0;display:flex;align-items:center;justify-content:center;gap:10px;width:100%;max-width:460px;min-height:56px;
padding:0 24px;border-radius:999px;background:linear-gradient(180deg,#4A2C39,#2A1720 62%);color:#FFF1E8;font:600 17px/1 Figtree,sans-serif;
text-decoration:none;cursor:pointer;box-shadow:inset 0 1px 0 rgba(255,255,255,.22),inset 0 -2px 6px rgba(0,0,0,.25),0 2px 4px -1px rgba(42,23,32,.35),0 20px 40px -16px rgba(90,40,50,.6);transition:transform .45s var(--spring)}
.go:active{transform:scale(.94);transition-duration:.12s}
.go svg{width:20px;height:20px}
.quiet{align-self:flex-start;margin-top:18px;color:var(--muted);text-decoration:none;font-size:15px;padding:12px 0}
.quiet:active{transform:scale(.94)}
.code{font:500 clamp(34px,5vw,48px)/1 'Bricolage Grotesque',Figtree,sans-serif;letter-spacing:.06em;margin:0 0 30px}
.who{display:flex;align-items:center;gap:12px;margin:0 0 26px;color:var(--muted)}
.who img{width:44px;height:44px;border-radius:50%;object-fit:cover;background:var(--cell)}
footer{position:relative;z-index:2;display:flex;align-items:center;justify-content:space-between;width:100%;
padding:12px 20px max(12px,env(safe-area-inset-bottom));font:500 13px/1 Figtree,sans-serif;color:var(--muted)}
.credits{position:relative}
.credits summary{list-style:none;cursor:pointer;padding:6px 0}.credits summary::-webkit-details-marker{display:none}
.credits .card{position:absolute;right:0;bottom:calc(100% + 10px);width:280px;padding:16px 20px;border-radius:24px;background:#fff;color:#14213F;
font:400 14px/1.5 Figtree,sans-serif;box-shadow:0 24px 60px -20px rgba(0,30,90,.45);transform-origin:bottom right;animation:grow .35s var(--spring)}
.credits .card p{display:flex;justify-content:space-between;gap:16px;margin:6px 0}.credits .card span{color:#5A6788}
.credits .card a{color:inherit;font-weight:500;text-decoration-color:rgba(20,33,63,.25);text-underline-offset:2px}
.rise>*{animation:rise .9s var(--soft) both}
.rise>*:nth-child(2){animation-delay:.07s}.rise>*:nth-child(3){animation-delay:.14s}
.rise>*:nth-child(4){animation-delay:.21s}.rise>*:nth-child(5){animation-delay:.28s}.rise>*:nth-child(6){animation-delay:.35s}
@keyframes rise{from{opacity:0;transform:translateY(22px);filter:blur(8px)}}
@keyframes grow{from{opacity:0;transform:scale(.6) translateY(8px)}}
@keyframes drift{from{transform:translateX(-4%)}to{transform:translateX(4%)}}
@media (min-width:640px){.mark span{display:inline}}
@media (pointer:fine){html{cursor:url(https://streamdaylight.tech/cursor/arrow.png) 9 9,auto;cursor:image-set(url(https://streamdaylight.tech/cursor/arrow.png) 1x,url(https://streamdaylight.tech/cursor/arrow-2x.png) 2x) 9 9,auto}
a,button,summary{cursor:url(https://streamdaylight.tech/cursor/pointer.png) 12 3,pointer;cursor:image-set(url(https://streamdaylight.tech/cursor/pointer.png) 1x,url(https://streamdaylight.tech/cursor/pointer-2x.png) 2x) 12 3,pointer}}
@media (min-width:768px){nav.top{padding:max(20px,env(safe-area-inset-top)) 40px 20px}.links{gap:28px;font-size:15px}main{padding:0 40px}footer{padding:12px 40px max(12px,env(safe-area-inset-bottom))}}
@media (prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;transition-duration:.15s!important}
.go:active,.quiet:active{transform:none}}
`;

const SITE = 'https://streamdaylight.tech';
// Typing a code lives on the site itself; these pages are only what a shared invite opens.
export const TOGETHER = `${SITE}/together`;

function page({ title, description, body, script = '', status = 200, cache = 'no-store' }) {
  return new Response(`<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="robots" content="noindex"><meta name="theme-color" content="#7F98D6">
<title>${escape(title)}</title><meta name="description" content="${escape(description)}">
<meta property="og:title" content="${escape(title)}"><meta property="og:description" content="${escape(description)}">
<meta property="og:site_name" content="Daylight"><link rel="icon" href="${ICON}">
<link rel="preconnect" href="https://fonts.googleapis.com"><link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Bricolage+Grotesque:opsz,wght@12..96,500&family=Figtree:wght@400;500;600;700&display=swap">
<style>${STYLE}</style></head><body>
<div class="sky" aria-hidden="true"><div class="clouds"></div></div>
<div class="grain" aria-hidden="true"></div>
<nav class="top"><a class="mark" href="${SITE}" aria-label="Daylight">${BUTTERFLY}<span>daylight</span></a>
<div class="links"><a href="${SITE}/#home">About</a><a href="${TOGETHER}" aria-current="page">Listen together</a><a href="${SITE}/#download">Download</a></div></nav>
<main>${body}</main>
<footer><span>© 2026 Daylight</span><details class="credits"><summary>Credits</summary>
<div class="card"><p><span>Cursors</span><a href="https://123d.one/">Universal Cursors</a></p></div></details></footer>
${script ? `<script>${script}</script>` : ''}</body></html>`, {
    status, headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': cache } });
}

// Android opens Daylight from an intent link, and comes back to the code page if it isn't installed.
const OPEN = `
const isAndroid=/Android/i.test(navigator.userAgent);
function openUrl(code){return isAndroid
?'intent://jam/'+code+'#Intent;scheme=daylight;package=${PACKAGE};S.browser_fallback_url='+encodeURIComponent('${TOGETHER}?code='+code+'&missing=1')+';end'
:'daylight://jam/'+code}`;

const ARROW = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6"/></svg>';

export function invitePage(jam) {
  if (!jam) return page({
    title: 'This Jam has ended · Daylight',
    description: 'This Jam has ended.',
    status: 404,
    body: `<section class="stage rise"><h1>This Jam<br>has ended.</h1>
<p class="lede">Ask for a fresh invite, or type the code you were given.</p>
<a class="go" href="${TOGETHER}"><span>Enter a code</span>${ARROW}</a></section>`,
  });
  const host = jam.people[0]?.name ?? 'Someone';
  const avatar = jam.people[0]?.avatar;
  const face = avatar ? `<img src="${escape(avatar)}" alt="" referrerpolicy="no-referrer">` : '';
  if (jam.full) return page({
    title: `${host}'s Jam is full · Daylight`,
    description: 'This Jam already has two people.',
    body: `<section class="stage rise"><h1>${escape(host)}’s Jam<br>is full.</h1>
<p class="lede">A Jam is for two, and two are already listening.</p>
<a class="go" href="${TOGETHER}"><span>Enter another code</span>${ARROW}</a></section>`,
  });
  const code = escape(jam.code);
  return page({
    title: `Join ${host}'s Jam · Daylight`,
    description: `Listen together with ${host} on Daylight.`,
    body: `<section class="stage rise"><h1>Join ${escape(host)}’s<br>Jam.</h1>
<p class="lede">Listen together, in step, on Daylight.</p>
${face ? `<p class="who">${face}<span>${escape(host)} is waiting</span></p>` : ''}
<p class="code" aria-label="Code ${[...jam.code].join(' ')}">${escape(spacedCode(jam.code))}</p>
<a class="go" id="go" href="daylight://jam/${code}"><span>Open in Daylight</span>${ARROW}</a>
<a class="quiet" href="${TOGETHER}">Enter a different code</a></section>`,
    script: `${OPEN}document.getElementById('go').href=openUrl(${JSON.stringify(jam.code)});`,
  });
}
