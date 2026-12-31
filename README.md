<div align="center">

<img src="docs/mark.svg" width="72" alt="">

# Daylight Beta

**Music, in a better light.**

An Android music app that offers one thing at a time, chosen for the moment,
and lets the artwork light the screen.

[Download](https://streamdaylight.tech/get) · [Website](https://streamdaylight.tech) · [Roadmap](https://streamdaylight.tech/roadmap) · [Discussions](../../discussions) · [Privacy](https://streamdaylight.tech/privacy)

<br>

<img src="docs/screens/home.webp" width="24%" alt="Home: a sentence about the evening over a cloudy sky, with one suggestion below"> <img src="docs/screens/player.webp" width="24%" alt="The player, coloured by the album cover"> <img src="docs/screens/radio.webp" width="24%" alt="Daylight FM, on air"> <img src="docs/screens/artist.webp" width="24%" alt="An artist page in the colours of the artist's photo">

</div>

## What it is

Most music apps are feeds: rows of square covers, and the choosing is left to you. Daylight's Home is
a sky. It knows the hour, the weather if you let it, and what you tend to play around now, and it
offers one thing to put on. Swipe for another. Browsing lives a tab away.

It's written from scratch in Kotlin and Jetpack Compose, and it's a beta: things will break. When they do,
[tell us](../../issues).

## What's in it

| | |
|---|---|
| **Player** | Lit by the cover. The track moves and the marker stays. Crossfade, Automix, equalizer, sleep timer. |
| **Lyrics** | Word by word, with duets on both sides, background vocals under their line and a countdown through the breaks. |
| **Daylight FM** | Radio made of your music, with AI hosts who talk about what's playing. |
| **Jam** | Two phones, one queue, in sync from anywhere. |
| **Replay** | Your week, month and year, counted from what you actually played. |
| **Library** | Playlists, liked songs, history, offline downloads, and importing playlists from a link. |
| **The sky** | The Daylight theme follows the real sun, moon and weather where you are. Night, Day and Dawn stay put. |
| **Everywhere else** | Home-screen widgets, AirPlay, Cast, Last.fm scrobbling, share links, backups to a file. |

<div align="center">
<img src="docs/screens/search.webp" width="24%" alt="Search with a large best match"> <img src="docs/screens/album.webp" width="24%" alt="An album page"> <img src="docs/screens/discover.webp" width="24%" alt="Discover: moods and genres"> <img src="docs/screens/replay.webp" width="24%" alt="Replay: the week in listening">
</div>

## Install

1. Get the APK from [streamdaylight.tech/get](https://streamdaylight.tech/get) or [Releases](../../releases/latest). It needs Android 8 or newer.
2. Open it, and allow your browser to install apps when Android asks.
3. From then on, Daylight tells you about new versions itself and installs them when you say so.

Every release is signed with the same key. Its certificate's SHA-256:

```
AB:18:E0:22:AA:23:63:CC:8E:DB:DE:74:06:B9:E2:AC:88:48:D6:A5:61:A4:B8:C9:A2:25:3F:C1:95:02:FD:14
```

## Good to know

**Search needs you signed in.** YouTube turns most signed-out searches away, so searching YouTube Music works once
you've signed in with your account. You can look around, play what's on Home and browse without one.

**The hosts are AI, and best with your own key.** A few of their links a day are on us. Add your own
[Gemini key](https://aistudio.google.com/apikey) in Settings › Your own keys (Google has a free tier)
and they talk all day. It's kept encrypted on your phone. ElevenLabs works too, if you have it.

**There's no analytics and no ads.** The [privacy page](https://streamdaylight.tech/privacy) lists every
service the app talks to and what each one gets.

**It isn't affiliated with YouTube or Google.** Daylight plays from YouTube Music through unofficial means, which can
stop working at any time and may go against YouTube's terms. That's yours to weigh before signing in.

## Build it

You need JDK 17, the Android SDK (API 36) with the NDK and CMake, and a network connection the first time.

```sh
git clone https://github.com/sh1vvy/daylight-beta.git
cd daylight-beta
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties   # wherever yours is
./gradlew :app:assembleDebug
```

Tests and checks:

```sh
./gradlew :core:test :provider-youtube:test :library-core:test :lyrics:test :addons:test :airplay:test
./gradlew :app:testDebugUnitTest :app:lintDebug
(cd fm && npm install && npm test)
(cd jam && npm install && npm test)
```

A build you sign yourself differs from ours in a few ways:

- Our servers only let in apps signed by us, so the hosts need your own Gemini key, and anything else behind
  [`fm/`](fm) is off unless you run your own.
- Last.fm, Google Drive backup and Spotify import stay hidden without their own client ids; each is described
  in [`app/build.gradle.kts`](app/build.gradle.kts).
- The hosts' on-phone voice needs a native library
  ([xn-ptts](https://github.com/gradium-ai/xn-ptts)) that isn't in this repository. Without it, that setting does nothing.

## Where things are

| | |
|---|---|
| [`app/`](app) | The app: Compose UI, the Media3 session, storage |
| [`core/`](core) | Models, queue and session logic, search |
| [`provider-youtube/`](provider-youtube) | YouTube Music: catalogue, streams, accounts |
| [`lyrics/`](lyrics) | Lyric parsing and timing |
| [`library-core/`](library-core) | The on-disk library cache |
| [`airplay/`](airplay), [`addons/`](addons), [`decoder-opus/`](decoder-opus) | AirPlay sender, add-on engine, Opus decoder |
| [`fm/`](fm), [`jam/`](jam) | The Cloudflare Workers behind Daylight FM and Jam |

## Taking part

- **Ideas and votes** go in [Discussions](../../discussions). The most wanted move up the [roadmap](https://streamdaylight.tech/roadmap).
- **Bugs** go in [Issues](../../issues). Your phone, Android version and what you were doing help most.
- **Code** is welcome. For anything bigger than a fix, open a discussion first so nobody's work is wasted.

## Licence

[GPL-3.0](LICENSE). Daylight stands on other people's work, all listed in [THIRD_PARTY.md](THIRD_PARTY.md)
and in the app under Settings › Credits. The name and the butterfly are Daylight's: please give a fork its own.
