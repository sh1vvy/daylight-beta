# Jam protocol (v1)

Two phones, one session. Each phone streams its own audio; the room holds the queue, what's
playing, and a clock anchor both phones play against. Nothing about audio passes through it.

## HTTP

| | | |
|---|---|---|
| `GET /v1/time` | | `{now}` server ms |
| `POST /v1/jams` | `Person` | `201 {code, you, secret}` — you're in, the room is yours |
| `GET /v1/jams/{code}` | | `{code, people:[{name, avatar}], full}` — preview, no ids |
| `POST /v1/jams/{code}/people` | `Person` | `{code, you, secret}` — same `device` again = rejoin, new secret |
| `DELETE /v1/jams/{code}/people/me` | Bearer | `{ok}` — the last one out ends the Jam |
| `GET /v1/jams/{code}/live` | Bearer, WebSocket | the live channel |
| `GET /j/{code}` | | invite page → `daylight://jam/{code}` |

`Person = {name, device, avatar?}`. The secret goes only in `Authorization: Bearer`, never a URL.
Errors are `{why, message}` with a matching status.

## Live channel

Server → phone:
- `welcome {you, code, people, queue, play, now}` on connect
- `people {people:[{id, name, avatar, here}]}`
- `queue {rev, entries, by, op?}` — only when the queue changes
- `play {rev, current, playing, positionMs, at, by, op?, now}`
- `pong {c, now}`
- `nope {op?, why, message}` — your op was refused; state is unchanged
- `say {by, from, to, url, talk, text, host}` — a Daylight FM host line for the change from track
  key `from` to `to`: play the clip at `url` there (`talk`: FILLER, OUTRO, INTRO or END). Passed on
  as sent, never kept.

Phone → server:
- `ping {c}` — `c` is the phone's clock; offset = `now - (c + rtt/2)`
- `do {op: id, ...}` — one of the ops below; `op` comes back on the resulting frame
- `say {from, to, url, talk, text, host?}` — the station's host line for both phones; `url` must be
  a clip on `https://fm.streamdaylight.tech/v1/`

**Where to be**: at server time `t`, the song `current` is at
`playing ? positionMs + max(0, t - at) : positionMs`. `at` is set a little ahead (400 ms) when
playback starts so both phones can buffer and start together.

## Ops (`do`)

`Entry = {id, track:{provider, sourceId, title, artist, artwork?, durationMs?, provenance?}}`;
`id` is the phone's `QueueEntry.id` and stays the entry's identity.

| `kind` | fields | |
|---|---|---|
| `play` | `positionMs?` | |
| `pause` | `positionMs?` | |
| `seek` | `positionMs` | |
| `select` | `entry, positionMs?, playing?` | jump to an entry |
| `advance` | `from` | next after `from`; ignored if `current` already moved on |
| `back` | `from` | previous, same guard |
| `add` | `entries, after?` | after an entry id (play next = after current), else the end |
| `remove` | `entry` | removing the current one moves to the next |
| `move` | `entry, to` | index in the whole list |
| `clear` | | drops everything after current |
| `replace` | `entries, current?, positionMs?, playing?` | a whole new queue (starting a Jam, playing an album) |

Limits: 2 people, 1,000 entries, 1 MiB messages, 20 messages a second. A room ends 10 minutes
after nobody is connected, or after 24 hours.
