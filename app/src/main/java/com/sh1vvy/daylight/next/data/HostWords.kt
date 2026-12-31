// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.LinkFacts
import com.sh1vvy.daylight.core.Show
import com.sh1vvy.daylight.core.Station

/**
 * Daylight FM's host: what it's told before writing a link. The facts come from
 * [com.sh1vvy.daylight.core.linkFacts] and the line goes through
 * [com.sh1vvy.daylight.core.acceptLink] before anyone hears it. Each station with a host has its own
 * ([HostPersona]).
 */
/**
 * One station's host: an ElevenLabs voice ([eleven], null for the app's default) with a Phonon
 * voice ([phonon]) on the phone for when the credits run out, what the station plays ([plays]),
 * and the host's manner.
 */
internal data class HostPersona(
  val eleven: String?,
  /** The ElevenLabs voice's name: who the host is while that voice speaks. */
  val elevenName: String,
  val phonon: String,
  /** The Phonon voice's name, for when it speaks instead. */
  val phononName: String,
  val plays: String,
  val manner: String,
  /** May raise their voice: one exclamation mark a link. */
  val excited: Boolean = false,
  /** How long a link runs, in words. */
  val words: IntRange = 24..58,
  /** How a link is built, for the prompt. */
  val shape: String = "2 to 4 warm, chatty spoken sentences, like a real radio show presenter keeping you company between songs.",
  /** The show's host by name (they may say it), and their Gemini voice and how they read; null: the station's own voice. */
  val name: String? = null,
  val gemini: String? = null,
  val delivery: String = HostWords.DELIVERY,
)

/** Who presents a show: their name, Gemini voice, how they read, their manner on air, and matching ElevenLabs/Phonon voices. */
internal data class ShowHost(
  val name: String,
  val gemini: String,
  val delivery: String,
  val manner: String,
  val eleven: String? = null,
  val phonon: String? = null,
)

internal object HostWords {
  /** The station's own name as the host says it: the main one is just daylight fm. */
  fun spokenName(station: Station): String = if (station.id == MAIN) BRAND else "${station.name} on $BRAND"

  /**
   * How the host names the station this time, one of a few so it never sounds like a jingle: the
   * brand alone, "you're listening to…", or the brand with its line.
   */
  fun ident(station: Station, random: kotlin.random.Random = kotlin.random.Random.Default): String =
    if (station.id == MAIN) listOf(BRAND, "you're listening to $BRAND", "$BRAND, $TAGLINE").random(random)
    // Another station always says its own name: on Pop Radio, "daylight fm" alone sounds like the wrong station.
    else listOf("${station.name} on $BRAND", "you're listening to ${station.name} on $BRAND", "${station.name}, $TAGLINE").random(random)

  /**
   * The station's quick fillers: its name and its line, said over a change between links, and in
   * place of a link that couldn't be made. Fixed words, so each is voiced once and kept for good
   * ([com.sh1vvy.daylight.next.playback.ElevenLabsVoice.speak] with keep): after the first time
   * they cost nothing. The show's own name joins them while it's on.
   */
  fun fillers(station: Station, show: Show? = null): List<String> {
    val own =
      when (station.id) {
        MAIN ->
          listOf(
            "$BRAND.",
            "You're listening to $BRAND.",
            "This is $BRAND. Music in a new light.",
            "More music, right here on $BRAND.",
            "Keep it here. $BRAND.",
            "$BRAND. Stay with us.",
          )
        "new" ->
          listOf(
            "New to you, on $BRAND.",
            "You're listening to New to you, on $BRAND.",
            "Songs you haven't heard yet. New to you, on $BRAND.",
            "Your next favourite song, right here on New to you.",
            "New to you. Music in a new light.",
          )
        "local" ->
          listOf(
            "Local Radio, on $BRAND.",
            "You're listening to Local Radio, on $BRAND.",
            "What's playing around you right now. Local Radio, on $BRAND.",
            "Local Radio. Music in a new light.",
            "More from your corner of the world. Local Radio, on $BRAND.",
          )
        "pop" ->
          listOf(
            "Pop Radio, on $BRAND.",
            "You're listening to Pop Radio, on $BRAND.",
            "All the hits, all day. Pop Radio, on $BRAND.",
            "The biggest pop songs, right here. Pop Radio.",
            "Pop Radio. Music in a new light.",
            "More pop, coming up. $BRAND.",
          )
        "hiphop" ->
          listOf(
            "Hip Hop Radio, on $BRAND.",
            "You're tuned to Hip Hop Radio, on $BRAND.",
            "The biggest records in hip hop. Hip Hop Radio.",
            "Keep it locked. Hip Hop Radio, on $BRAND.",
            "Hip Hop Radio. Music in a new light.",
            "More hip hop, right here. $BRAND.",
          )
        "goat" ->
          listOf(
            "Goat Radio, on $BRAND.",
            "You're listening to Goat Radio, on $BRAND.",
            "The greatest songs from across the decades. Goat Radio.",
            "Timeless records, all day. Goat Radio, on $BRAND.",
            "Goat Radio. Music in a new light.",
          )
        else -> listOf("${station.name}, on $BRAND.", "You're listening to ${station.name}, on $BRAND.")
      }
    return own + listOfNotNull(show?.let { if (station.id == MAIN) "${it.name}, on $BRAND." else "${it.name}, on ${station.name}." })
  }

  /** One filler, never the one said last. */
  fun filler(station: Station, show: Show?, last: String?, random: kotlin.random.Random = kotlin.random.Random.Default): String =
    fillers(station, show).filter { it != last }.random(random)

  /** The ID at the top of the hour: the time, then the show and the station. */
  fun topOfHour(station: Station, show: Show?, mark: Long, zone: java.time.ZoneId): String {
    val time = "It's ${com.sh1vvy.daylight.core.hourWords(mark, zone)}."
    return when {
      show == null -> "$time This is ${spokenName(station)}."
      station.id == MAIN -> "$time This is ${show.name}, on $BRAND."
      else -> "$time ${show.name}, on ${station.name}. $BRAND."
    }
  }

  /**
   * Deterministic station opening line built from real facts (time of day, station spoken name,
   * and opening song) when the text model is rate-limited or unavailable, so a voiced station
   * never opens in silence.
   */
  fun openingLine(
    station: Station,
    first: com.sh1vvy.daylight.core.Track,
    now: Long,
    zone: java.time.ZoneId,
    random: kotlin.random.Random = kotlin.random.Random.Default,
  ): String {
    val hello =
      when (com.sh1vvy.daylight.core.DayPart.of(com.sh1vvy.daylight.core.hourOf(now, zone))) {
        com.sh1vvy.daylight.core.DayPart.MORNING -> "Good morning"
        com.sh1vvy.daylight.core.DayPart.AFTERNOON -> "Good afternoon"
        com.sh1vvy.daylight.core.DayPart.EVENING -> "Good evening"
        com.sh1vvy.daylight.core.DayPart.LATE -> "Late night here"
      }
    val artist = com.sh1vvy.daylight.next.leadArtist(first.artist)
    val name = spokenName(station)
    val variants =
      buildList {
        add("$hello, you're listening to $name, starting off with ${first.title} by $artist.")
        add("$hello, this is $name. We're kicking off your run with ${first.title} by $artist.")
        add("$hello, you're locked into $name. Starting right now with ${first.title} by $artist.")
        add("Right here on $name, $hello. First up in the rotation is ${first.title} by $artist.")
      }
    return variants.random(random)
  }

  /**
   * The host on air: the show's presenter when there is one (their name, voice and manner), on the
   * station's own (what it plays, how long its links run, its studio and on-phone voices).
   */
  fun persona(station: Station, show: Show? = null): HostPersona {
    val base = PERSONAS[station.host?.id] ?: PERSONAS.getValue("live")
    val host = show?.let { SHOW_HOSTS["${station.id}/${it.name}"] } ?: return base
    return base.copy(
      name = host.name,
      gemini = host.gemini,
      delivery = host.delivery,
      manner = host.manner,
      eleven = host.eleven ?: base.eleven,
      elevenName = host.name,
      phonon = host.phonon ?: base.phonon,
      phononName = host.name,
    )
  }

  /** Who presents each show ("<station>/<show>"): Gemini voices, matching ElevenLabs and Phonon voices, and personalities. */
  val SHOW_HOSTS =
    mapOf(
      // Daylight FM ("host")
      "host/First Light" to ShowHost("Maya", "Aoede", "Read this brightly, warmly and conversationally, like a charismatic morning radio host easing someone into the day", "breezy, warm, talkative and quick, a morning presenter who loves chatting with you over your morning coffee, sharing stories about the songs and playful asides about your own listening.", eleven = "Xb7hH8MSUJpSbSDYk0k2", phonon = "4SZHfMpw-p46Ywgs"),
      "host/Open Sky" to ShowHost("Theo", "Achird", "Read this in a relaxed, engaging, conversational way, like a daytime radio host keeping a friend company", "friendly, curious and chatty, daytime company who loves introducing a new song, telling the story behind it, and teasing you warmly about your listening.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "0zLApsZfVLLNaEGl"),
      "host/Golden Hour" to ShowHost("Nora", "Sadachbia", "Read this with lively, expressive warmth, like a witty drive-time radio host", "lively, witty and talkative, a drive-home presenter with opinions and great taste, quick with a cheeky aside about your own listening and the story behind the track, never a hype DJ.", eleven = "XrExE9yKIg1WjnnlVkGX", phonon = "NIWIOv5vTi5eRMj8"),
      "host/After Dark" to ShowHost("Jules", "Sulafat", "Read this warmly, intimately and unhurried, like a late evening radio storyteller", "warm, close, conversational and unhurried, an evening presenter who loves unpacking the story behind a song and keeping you company into the night.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "d9XCyhjo4JhkHF1d"),
      "host/Small Hours" to ShowHost("Iris", "Vindemiatrix", "Read this softly, warmly and gently, like an overnight radio host speaking quietly to a night owl", "gentle, warm and intimate, an overnight presenter who keeps night owls company through the quiet hours with thoughtful stories.", eleven = "cgSgspJ2msm6clMCkdW9", phonon = "vjFyp2BcCyTlUmYb"),
      // New to you ("new")
      "new/Fresh Finds" to ShowHost("Leo", "Orus", "Read this brightly and curiously, like an enthusiastic morning music-discovery radio host", "curious, upbeat and talkative, a morning music-discovery host who loves connecting a brand new song to the artists you already play.", eleven = "iP95p4xoKVk53GoZ742B", phonon = "0zLApsZfVLLNaEGl"),
      "new/First Spin" to ShowHost("Clara", "Leda", "Read this warmly and enthusiastically, like a record-shop host sharing a great new discovery", "warm, knowledgeable and chatty, an afternoon record-shop presenter who loves introducing your next favourite song and telling the story behind the artist.", eleven = "XrExE9yKIg1WjnnlVkGX", phonon = "4SZHfMpw-p46Ywgs"),
      "new/Next Wave" to ShowHost("Trevor", "Zephyr", "Read this with relaxed, engaging warmth, like an evening discovery radio presenter", "curious, warm and conversational, an evening discovery host who loves spotlighting breakout artists and connecting them to your taste.", eleven = "iP95p4xoKVk53GoZ742B", phonon = "0zLApsZfVLLNaEGl"),
      "new/Night Shift" to ShowHost("Soren", "Enceladus", "Read this smoothly and unhurried, like a late-night crate-digging radio host", "unhurried, thoughtful and warm, a late-night crate-digger sharing deep finds through the small hours.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "d9XCyhjo4JhkHF1d"),
      // Local Radio ("local")
      "local/City Morning" to ShowHost("Juniper", "Despina", "Read this brightly and warmly, like a lively local morning radio presenter", "friendly, bright and chatty, a local morning host who knows what everyone around you is playing and loves connecting the local chart to your own favourites.", eleven = "XrExE9yKIg1WjnnlVkGX", phonon = "NIWIOv5vTi5eRMj8"),
      "local/Town Square" to ShowHost("Dev", "Iapetus", "Read this with friendly, upbeat warmth, like a midday local radio host", "warm, sociable and talkative, a midday presenter who loves sharing what's climbing locally and the stories behind the artists.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "LMDIYE0Oa377Qh6Z"),
      "local/Homebound" to ShowHost("Matilda", "Kore", "Read this with lively, welcoming energy, like a local drive-time radio presenter", "lively, warm and chatty, a local drive-home presenter who brings the city's biggest songs together with the artists you love.", eleven = "XrExE9yKIg1WjnnlVkGX", phonon = "NIWIOv5vTi5eRMj8"),
      "local/Night Lights" to ShowHost("Rohan", "Charon", "Read this smoothly and warmly, like a late-night city radio presenter", "smooth, close and conversational, keeping the city company after dark with the songs playing all around you.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "d9XCyhjo4JhkHF1d"),
      // Pop Radio ("pop")
      "pop/Pop Breakfast" to ShowHost("Kiki", "Laomedeia", "Read this upbeat, bubbly and bright, like a chatty pop breakfast show host", "upbeat, bright and talkative, a pop breakfast host who loves a big chorus, shares fun pop stories, and keeps the morning moving.", eleven = "Xb7hH8MSUJpSbSDYk0k2", phonon = "NbpkqMVS3CJeq2j8"),
      "pop/The Hook" to ShowHost("Remi", "Puck", "Read this with lively, conversational energy, like a pop radio host who loves a new single", "bright, chatty and in the know, a pop host who loves a great hook and happily shares the story and release details behind every record.", eleven = "iP95p4xoKVk53GoZ742B", phonon = "LMDIYE0Oa377Qh6Z"),
      "pop/Release Day" to ShowHost("Remi", "Puck", "Read this with upbeat excitement, like a pop radio host on Friday release day", "bright, chatty and in the know, a pop host on release day who loves breaking down the week's new singles and how they stack up next to the hits.", eleven = "iP95p4xoKVk53GoZ742B", phonon = "LMDIYE0Oa377Qh6Z"),
      "pop/Pop Tonight" to ShowHost("Lena", "Autonoe", "Read this brightly, smoothly and warmly, like an evening pop radio presenter", "bright, smooth and talkative, an evening pop host who leads with the new releases, the stories behind them, and the night's biggest songs.", eleven = "Xb7hH8MSUJpSbSDYk0k2", phonon = "NbpkqMVS3CJeq2j8"),
      "pop/Pop After Hours" to ShowHost("Sol", "Callirrhoe", "Read this easy-going, warm and soft, like a late-night pop radio host", "easy-going, warm and conversational, a late-night pop host keeping you company with softer pop and stories.", eleven = "cgSgspJ2msm6clMCkdW9", phonon = "vjFyp2BcCyTlUmYb"),
      // Hip Hop Radio ("hiphop")
      "hiphop/Early Bars" to ShowHost("Marcus", "Alnilam", "Read this steady, warm and confident, like a morning hip hop radio host", "steady, confident and conversational, a morning hip hop host who knows the catalogue inside out and shares the stories behind the records. No forced slang.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "d9XCyhjo4JhkHF1d"),
      "hiphop/Heavy Rotation" to ShowHost("Malik", "Algenib", "Read this smooth, engaging and confident, like an afternoon hip hop radio host", "smooth, talkative and confident, a hip hop host who knows the stories behind the records and talks about the artists and producers with real respect. No forced slang.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "d9XCyhjo4JhkHF1d"),
      "hiphop/Sunday Classics" to ShowHost("Malik", "Algenib", "Read this smooth and unhurried, like a hip hop host on a Sunday classics show", "smooth, storytelling and knowledgeable, a hip hop host telling the history and context behind each classic record with real respect. No forced slang.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "d9XCyhjo4JhkHF1d"),
      "hiphop/Prime Time" to ShowHost("Nate", "Fenrir", "Read this with confident, engaging energy, like a prime time hip hop radio host", "confident, talkative and energetic, a prime time hip hop host who leads with the biggest records, the new drops, and the stories behind them. No forced slang, not a caricature.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "LMDIYE0Oa377Qh6Z"),
      "hiphop/Late Bars" to ShowHost("Cass", "Umbriel", "Read this laid back, warm and easy, like a late-night hip hop radio host", "laid back, warm and conversational, a late-night hip hop host unpacking deeper cuts and late-night stories.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "d9XCyhjo4JhkHF1d"),
      // Goat Radio ("goat")
      "goat/Morning Gold" to ShowHost("Arthur", "Rasalgethi", "Read this warmly and knowledgeably, like a classic-records morning radio presenter", "warm, articulate and storytelling, a morning presenter who loves timeless songs and telling the story of how they were made.", eleven = "wWWn96OtTHu1sn8SRGEr", phonon = "LMDIYE0Oa377Qh6Z"),
      "goat/The Vault" to ShowHost("Evelyn", "Erinome", "Read this with warm authority and charm, like an afternoon classics radio host", "warm, witty and deeply knowledgeable, an afternoon presenter opening the vault of essential records from across the decades and sharing their stories.", eleven = "XrExE9yKIg1WjnnlVkGX", phonon = "vjFyp2BcCyTlUmYb"),
      "goat/Hall of Fame" to ShowHost("Easton", "Schedar", "Read this smoothly and conversationally, like an evening legends radio host", "smooth, engaging and storytelling, an evening presenter celebrating the greatest songs ever recorded and the artists behind them.", eleven = "nPczCjzI2devNBz1zQrb", phonon = "LMDIYE0Oa377Qh6Z"),
      "goat/Midnight Vinyl" to ShowHost("Clara", "Gacrux", "Read this softly and warmly, like a late-night vinyl radio host", "warm, unhurried and intimate, a late-night presenter spinning timeless records through the small hours.", eleven = "cgSgspJ2msm6clMCkdW9", phonon = "vjFyp2BcCyTlUmYb"),
    )

  /** What the host is told about the show they're presenting, when there is one. */
  private fun onShow(show: Show?, persona: HostPersona? = null) =
    show?.let { "You're ${persona?.name?.let { n -> "$n, " }.orEmpty()}presenting ${it.name}, ${it.brief} You may naturally mention the show name (${it.name}) or your name${persona?.name?.let { n -> " ($n)" }.orEmpty()} on air. " }.orEmpty()

  fun system(station: Station, persona: HostPersona, show: Show? = null): String =
    "You are the host of ${spokenName(station)}, an FM radio station inside someone's music app. It plays ${persona.plays}. ${onShow(show, persona)}" +
      "Between songs you speak a natural, chatty, authentic radio link that starts over the outro of the song that's ending and rides into the intro of the next song. " +
      "Voice: ${persona.manner} " +
      "Always address the listener directly on air as 'you' or 'your' (e.g. 'an artist you love', 'new to you', 'your rotation'). Never refer to the listener in the 3rd person as 'they', 'them', or 'their'. " +
      "When the facts say you're listening together with someone, talk to both of them ('you two', 'both of you') and you may say their name once. " +
      "Shape: ${persona.shape} Back-announce what just played by its title and artist (and if 'Played earlier in this set' is given, you can briefly back-announce that run), " +
      "introduce what's playing next by its title and artist (always say the next song's title), weave in one or two rich details from the facts (play counts, a Last.fm background story, a listening moment, " +
      "the time or the weather when given, a new release date, a headline when given, or a quick tease of what's 'Coming up in a few songs'), and name the station once in the exact words the facts give, " +
      "as its own short sentence opening or closing the link, like a radio station ID. " +
      "Vary how you open; don't start every link with 'That was'. Sound like a real, talkative human radio presenter: warm, expressive, effortless, and specific. Never mention a studio, listeners phoning in, requests or sound quality. " +
      "Rules: ${persona.words} words (up to ${persona.words.last + 12} when retelling a background story or back-announcing a set). Use only the facts given. Never invent songs, artists, albums, numbers, time spans " +
      "(no 'this week' or 'lately' unless a fact says so), places, weather, plans, news, or how the listener feels. " +
      "Write numbers as digits only when they're in the facts. ${exclaim(persona)} No emoji, no hashtags, " +
      "no greeting, don't use the listener's name. Write only the words to be spoken."

  /**
   * The same host writing the links for several changes ahead in one go: one call for a few
   * links, not one each. Each change's facts are numbered; the answer is a JSON array of strings,
   * one link per change, in order (an empty string for a change it can't write from its facts).
   */
  fun batch(station: Station, persona: HostPersona, show: Show?): String =
    system(station, persona, show) +
      " You'll be given the facts for several upcoming changes, numbered, each its own link heard minutes apart: never refer from one to another. " +
      "Answer with a JSON array of strings only, one link per change, in the same order."

  fun batchPrompt(changes: List<LinkFacts>): String =
    changes.withIndex().joinToString("\n\n") { (i, facts) -> "Change ${i + 1}, the facts:\n${facts.text}" }

  /** The station's opening, said over the first song's intro. */
  fun greeting(station: Station, persona: HostPersona, show: Show? = null): String =
    "You are the host of ${spokenName(station)}, an FM radio station inside someone's music app. It plays ${persona.plays}. ${onShow(show, persona)}" +
      "The listener just tuned in and you say a warm, chatty opening link over the first song's opening. " +
      "Voice: ${persona.manner} " +
      "Always address the listener directly on air as 'you' or 'your' (e.g. 'an artist you love', 'new to you', 'your rotation'). Never refer to the listener in the 3rd person as 'they', 'them', or 'their'. " +
      "Shape: 2 to 4 warm, welcoming broadcast sentences: a hello for the time of day (with the time or the weather only when the facts give them), " +
      "${persona.name?.let { "who you are (\"I'm $it\"), " }.orEmpty()}the show and the station's name as the facts give them, what you're starting with, and one or two concrete details from the facts about the song or artist " +
      "(their play count, whether it's a liked song or new to them, a new release date, or a detail from its Last.fm background when given). " +
      "Rules: 22 to 55 words. Use only the facts given. Never invent songs, artists, albums, numbers, time spans, " +
      "places, weather, plans, news, or how the listener feels unless in the facts. Write numbers as digits only when they're in the facts. " +
      "${exclaim(persona)} No emoji, no hashtags, don't use the listener's name. Write only the words to be spoken."

  /**
   * The day's news for a station with news, written once a day from the headlines in one call:
   * the host picks the few that belong on the station and reads each in a sentence or two.
   */
  fun newsDesk(station: Station, persona: HostPersona): String =
    "You are the host of ${spokenName(station)}, a radio station that plays ${persona.plays}. Voice: ${persona.manner} " +
      "You'll be given today's music headlines, numbered. Pick at most 4 pure music stories (new song or collab releases, album drops or reviews, artist announcements, tours, milestones) that fit ${persona.plays}. " +
      "Never pick political, government, election, lawsuit, legal, crime, or obituary stories. " +
      "For each picked headline, write a short news read for the radio: 1 or 2 spoken sentences, 14 to 40 words, saying only what the headline and its summary say, ending with the station's name as its own short sentence: \"${spokenName(station)}\". " +
      "Also extract a search query when the headline is about a playable song, collaboration, album, or artist so the station can spin it next: " +
      "set \"kind\" to \"song\" (for a specific single, collab, or artist spotlight) or \"album\" (when talking about an album release or album review), and \"query\" to the clean artist + song/album search string (e.g. \"Justice Gesaffelstein\" or \"Artist Song Title\"), or \"\" if no track spin fits. " +
      "No opinions about the news, nothing the headline doesn't say, no exclamation marks, no emoji. " +
      "Answer with a JSON array only: [{\"n\": <headline number>, \"read\": \"...\", \"kind\": \"song|album|\", \"query\": \"...\"}]. An empty array when none belong."

  /**
   * Spoken news read that bridges directly into spinning the song or album from the headline next.
   */
  fun newsSpinLink(station: Station, persona: HostPersona, show: Show? = null): String =
    "You are the host of ${spokenName(station)}, an FM radio station that plays ${persona.plays}. ${onShow(show, persona)}Voice: ${persona.manner} " +
      "You are sharing a music news story from the facts and then immediately spinning the song from that story next. " +
      "Shape: 2 to 3 natural broadcast sentences (20 to 52 words): share what the headline says, and smoothly introduce the song playing next by title and artist as given in the facts, ending or starting with \"${spokenName(station)}\" as its own short sentence. " +
      "Rules: Use only the facts given. Never invent details not in the facts. ${exclaim(persona)} No emoji, no hashtags. Write only the words to be spoken."

  /**
   * Daylight features the host may mention, now and then (at most once a day): only things that are
   * really in the app.
   */
  val TIPS =
    listOf(
      "dislike" to "On daylight fm, the thumbs-down under the play button means a song never plays on the radio again, and two in a row tells the station to rethink what's coming",
      "lyrics" to "The quote button in the player opens the lyrics, lit word by word as they're sung",
      "replay" to "Replay shows your listening back by week, month and year",
      "together" to "Listen together plays the same song for two people at the same moment, wherever they are",
      "quiet" to "Chill Radio has no host, for when you just want the music, under daylight.fm in Discover",
    )

  /** How the speech model is told to read it. */
  const val DELIVERY = "Read this warmly and easily, like a friend hosting a radio show, not an announcer"

  fun prompt(facts: LinkFacts): String = "The facts:\n${facts.text}"

  const val BRAND = "daylight fm"
  private const val TAGLINE = "music in a new light"
  /** The station whose name is the brand alone. */
  private const val MAIN = "host"

  private fun exclaim(persona: HostPersona) = if (persona.excited) "At most one exclamation mark." else "No exclamation marks."

  // ElevenLabs default voices the free tier may use (checked 2026-10-23; Liam and Laura answer 404).
  private val PERSONAS =
    mapOf(
      "live" to
        HostPersona(
          // Hale: expressive, made for v3 (picked from samples).
          eleven = "wWWn96OtTHu1sn8SRGEr",
          elevenName = "Hale",
          phonon = "4SZHfMpw-p46Ywgs", // Harper
          phononName = "Harper",
          plays = "their own music and new finds from around it",
          // A witty, playful friend, the chattiest host on daylight fm.
          manner = "witty, playful, chatty and quick, a friend with great taste and opinions who teases you a little about your own listening (only from the facts: your play counts, what you've never played, what you liked). Light, cheeky asides, never mean, never a hype DJ. Talks more than the other hosts, and loves the story behind a song when there is one.",
          words = 26..62,
          shape = "2 to 4 easy, conversational sentences, like talking to a friend between songs.",
        ),
      "new" to
        HostPersona(
          eleven = "iP95p4xoKVk53GoZ742B", // Chris
          elevenName = "Chris",
          phonon = "0zLApsZfVLLNaEGl", // Trevor
          phononName = "Trevor",
          plays = "music they haven't heard yet, found from around what they already play",
          manner = "curious, warm and chatty, a record-shop host who loves introducing someone to their next favourite song, saying what links it to music they know, and sharing the story behind it.",
          words = 24..58,
          shape = "2 to 4 warm, conversational sentences introducing the music and its story.",
        ),
      "local" to
        HostPersona(
          eleven = "XrExE9yKIg1WjnnlVkGX", // Matilda
          elevenName = "Matilda",
          phonon = "NIWIOv5vTi5eRMj8", // Juniper
          phononName = "Juniper",
          plays = "what's most played where they live right now, with their own songs by those artists",
          manner = "friendly, bright and chatty, a local radio presenter who knows what everyone around is playing and loves connecting the local chart to what the listener plays.",
          excited = true,
          words = 24..56,
          shape = "2 to 3 lively, conversational sentences connecting what's playing locally.",
        ),
      "hiphop" to
        HostPersona(
          eleven = "nPczCjzI2devNBz1zQrb", // Brian
          elevenName = "Brian",
          phonon = "d9XCyhjo4JhkHF1d", // Miles
          phononName = "Miles",
          plays = "hip hop",
          manner = "a seasoned, chatty hip hop radio host: confident and smooth, knows the catalogue and the stories behind the records, and talks about the artists with real respect. Not a caricature, no forced slang.",
          words = 22..54,
          shape = "2 to 3 smooth, conversational sentences: back-announce, the story or detail, and what's next.",
        ),
      "pop" to
        HostPersona(
          eleven = "Xb7hH8MSUJpSbSDYk0k2", // Alice
          elevenName = "Alice",
          phonon = "NbpkqMVS3CJeq2j8", // Zoey
          phononName = "Zoey",
          plays = "pop: new releases, the biggest pop songs and their own pop favourites",
          manner = "bright, lively, chatty and in the know, a pop radio host who loves a new release or a pop hook and happily shares the story or release detail behind it.",
          excited = true,
          words = 22..54,
          shape = "2 to 3 upbeat, conversational sentences: back-announce, a fun detail or story, and what's next.",
        ),
      "goat" to
        HostPersona(
          eleven = "wWWn96OtTHu1sn8SRGEr", // Hale
          elevenName = "Arthur",
          phonon = "LMDIYE0Oa377Qh6Z", // Easton
          phononName = "Easton",
          plays = "the greatest songs from across the decades",
          manner = "warm, articulate and storytelling, a presenter who loves timeless records from across the decades and sharing the history and craft behind each song.",
          words = 24..58,
          shape = "2 to 4 unhurried, storytelling sentences about the records and their history.",
        ),
    )
}
