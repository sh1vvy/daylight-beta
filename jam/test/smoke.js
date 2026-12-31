// Two phones in one Jam, end to end. `npm run dev` first, or JAM_URL=https://… for a deployment.
// Creates one throwaway Jam and leaves it; never prints secrets.
import assert from 'node:assert/strict';

const base = process.env.JAM_URL ?? 'http://localhost:8787';
const post = async (path, body, secret) => {
  const r = await fetch(base + path, { method: 'POST', body: JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', ...(secret && { Authorization: `Bearer ${secret}` }) } });
  return { status: r.status, body: await r.json() };
};
function phone(code, secret) {
  const ws = new WebSocket(base.replace(/^http/, 'ws') + `/v1/jams/${code}/live`, { headers: { Authorization: `Bearer ${secret}` } });
  const frames = [], waiting = [];
  ws.addEventListener('message', e => {
    const f = JSON.parse(e.data); frames.push(f);
    for (const w of [...waiting]) if (w.match(f)) { waiting.splice(waiting.indexOf(w), 1); w.resolve(f); }
  });
  return {
    ws, frames,
    opened: new Promise((ok, no) => { ws.addEventListener('open', ok); ws.addEventListener('error', no); }),
    next: match => { const seen = frames.find(match); if (seen) { frames.splice(frames.indexOf(seen), 1); return Promise.resolve(seen); }
      return new Promise((resolve, reject) => { waiting.push({ match, resolve }); setTimeout(() => reject(new Error('timed out')), 5000); }); },
    send: f => ws.send(JSON.stringify(f)),
  };
}
const song = id => ({ id, track: { provider: 'youtube', sourceId: `v${id}`, title: `Song ${id}`, artist: 'Smoke', durationMs: 180000 } });

const made = await post('/v1/jams', { name: 'Smoke A', device: `smoke-a-${Date.now()}` });
assert.equal(made.status, 201, JSON.stringify(made.body));
const { code } = made.body;
const joined = await post(`/v1/jams/${code}/people`, { name: 'Smoke B', device: `smoke-b-${Date.now()}` });
assert.equal(joined.status, 200);
const full = await post(`/v1/jams/${code}/people`, { name: 'Smoke C', device: 'smoke-c' });
assert.equal(full.status, 409);
const seen = await (await fetch(`${base}/v1/jams/${code}`)).json();
assert.deepEqual(seen.people.map(p => p.name), ['Smoke A', 'Smoke B']);
assert.ok(!JSON.stringify(seen).includes(made.body.secret));

const a = phone(code, made.body.secret), b = phone(code, joined.body.secret);
await Promise.all([a.opened, b.opened]);
await a.next(f => f.t === 'welcome'); await b.next(f => f.t === 'welcome');

a.send({ t: 'ping', c: Date.now() });
assert.equal(typeof (await a.next(f => f.t === 'pong')).now, 'number');

a.send({ t: 'do', op: 'q1', kind: 'replace', entries: [song('a'), song('b')], playing: true });
const q = await b.next(f => f.t === 'queue' && f.op === 'q1');
assert.deepEqual(q.entries.map(e => e.id), ['a', 'b']);
const p = await b.next(f => f.t === 'play' && f.op === 'q1');
assert.ok(p.playing && p.current === 'a' && p.at > p.now - 1000);

// Both phones reach the end of song a together: one advance wins.
a.send({ t: 'do', op: 'na', kind: 'advance', from: 'a' });
b.send({ t: 'do', op: 'nb', kind: 'advance', from: 'a' });
const moved = await a.next(f => f.t === 'play' && f.current === 'b');
await new Promise(r => setTimeout(r, 300));
assert.equal(a.frames.filter(f => f.t === 'play' && f.rev > moved.rev).length, 0);

b.send({ t: 'do', op: 'bad', kind: 'select', entry: 'nope' });
assert.equal((await b.next(f => f.t === 'nope')).why, 'not_found');

const left = await fetch(`${base}/v1/jams/${code}/people/me`, { method: 'DELETE', headers: { Authorization: `Bearer ${joined.body.secret}` } });
assert.equal(left.status, 200);
const after = await a.next(f => f.t === 'people' && f.people.length === 1);
assert.equal(after.people[0].name, 'Smoke A');
await fetch(`${base}/v1/jams/${code}/people/me`, { method: 'DELETE', headers: { Authorization: `Bearer ${made.body.secret}` } });
assert.equal((await fetch(`${base}/v1/jams/${code}`)).status, 404);
a.ws.close(); b.ws.close();
console.log(`smoke ok (${base})`);
