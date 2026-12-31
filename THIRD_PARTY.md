# What Daylight is built on

Daylight's own code is GPL-3.0 (see [LICENSE](LICENSE)). Everything below keeps its own licence. The app
lists the same under Settings › Credits, with the licence texts it carries in
[`app/src/main/assets/credits/`](app/src/main/assets/credits).

## Playing and finding music

- **[NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor)**, Team NewPipe, GPL-3.0. It's why the whole app is GPL-3.0.
- **nanojson**, the nanojson authors and Team NewPipe, Apache-2.0.
- **[yt-dlp EJS](https://github.com/yt-dlp/ejs)**, yt-dlp contributors, Unlicense; with **meriyah** (ISC) and **astring** (MIT).
- **Media3**, The Android Open Source Project, Apache-2.0. `decoder-opus/` is its Opus extension (1.9.3), with only CMake's libopus path changed.
- **libopus 1.5.2**, Xiph.Org Foundation and contributors, BSD-3-Clause. Downloaded and checked against its SHA-256 at build time.
- **Bouncy Castle**, Legion of the Bouncy Castle, MIT. AirPlay's encryption.
- **QuickJS KT**, dokar3, Apache-2.0, around **QuickJS**, Fabrice Bellard, MIT. Runs add-ons.

## Interface

- **Jetpack Compose and AndroidX**, Google and contributors, Apache-2.0.
- **Kotlin and coroutines**, JetBrains and contributors, Apache-2.0.
- **Coil** and **OkHttp**, Coil contributors and Square, Apache-2.0.
- **Haze**, Chris Banes, Apache-2.0.
- **Lottie**, Airbnb, Apache-2.0.
- **[Accompanist Lyrics UI](https://github.com/6xingyv/Accompanist-Lyrics-UI)**, 6xingyv, Apache-2.0. The lyric spring trail adapts its spring-chain equations ([licence](docs/licenses/Accompanist-Lyrics-UI-Apache-2.0.txt)).
- **Google Play services** (sign-in and Cast), Google, under [Google's terms](https://developers.google.com/terms). Proprietary; used through its public SDK.

## Voices

- **Phonon 31m** and **xn-ptts**, Gradium, Apache-2.0. The hosts' voice on the phone.
- **JNA**, JNA contributors, Apache-2.0. **Commons Compress**, The Apache Software Foundation, Apache-2.0.
- **ElevenLabs**: the station sting and the hosts' recorded lines in `app/src/main/assets/fm-voice/` were made with it, under its terms.
- **Gemini**, Google, under its terms. Writes and voices the hosts.

## Type, pictures and data

- **Figtree** (Erik Kennedy), **Bricolage Grotesque** (Mathieu Triay), **Instrument Sans** and **Instrument Serif** (Instrument), **Google Sans Flex** (Google): SIL OFL 1.1.
- **Meteocons**, Bas Milius, MIT. Weather icons.
- **The moon**, NASA's Scientific Visualization Studio, from LROC data, under NASA's media guidelines.
- **Open-Meteo**, CC BY 4.0. Weather, sunrise and sunset.
- **Lyrics** come from Apple Music TTML mirrors, LRCLIB and YouTube Music as songs play, and are credited in the lyrics view. None are bundled.
- Covers and artist pictures belong to their owners and load as you browse. Those in this repository's screenshots are there to show the app.
