// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.ZoneId
import kotlin.random.Random

/**
 * Daylight FM: stations that play without end and follow the hour. A station only decides what
 * its stretch of the day is built from and in what order songs come; the songs themselves are
 * your own listening plus what the catalogue finds around it. A station is one row of
 * [DaylightFm.stations]: what it plays is its [source], how it mixes is two numbers.
 */
data class Station(
  val id: String,
  val name: String,
  /** The call sign in the station's lockup, beside "daylight": "FM", "POP", "HIP HOP"… */
  val sign: String,
  /** Who speaks between songs; null for just the music. */
  val host: Host?,
  /** Where its music comes from beyond your own; the app fetches that into [StationListening.pool]. */
  val source: StationSource,
  /** Familiar songs played for each turn of [discoveriesPerTurn] new ones. */
  val familiarPerDiscovery: Int = 1,
  val discoveriesPerTurn: Int = 1,
  /**
   * One broadcast for everyone in a music region: the same songs at the same moment and the same
   * host, written by whichever phone needs the next hour first and kept on Daylight FM's server.
   * Nothing personal goes into it.
   */
  val shared: Boolean = false,
) {
  /** Speaks between songs. */
  val voiced: Boolean
    get() = host != null

  /** The energy and mood of the programme on air at [now]. */
  fun mood(now: Long, zone: ZoneId): ShowMood =
    when {
      id == "chill" -> ShowMood.GENTLE
      else -> host?.show(now, zone)?.mood ?: when (DayPart.of(hourOf(now, zone))) {
        DayPart.LATE -> ShowMood.GENTLE
        DayPart.EVENING -> ShowMood.WARM
        DayPart.MORNING -> ShowMood.UPBEAT
        DayPart.AFTERNOON -> ShowMood.BALANCED
      }
    }

  /** What the station plays at [now]; null when there's too little to build it from. */
  fun segment(now: Long, listening: StationListening): Segment? =
    if (source == StationSource.Yours) yours(now, listening) else catalogue(now, listening)

  // What you play at this hour, then your likes, shaped to fit the active show's mood.
  private fun yours(now: Long, listening: StationListening): Segment? {
    val mood = mood(now, listening.zone)
    fun allowed(t: Track) = t.isCatalogAudio && t.key !in listening.disliked && (id == "chill" || !isSleepy(t))
    val rawHour = songsForNow(listening.listens, now, listening.zone).filter(::allowed)
    val rawLiked = listening.likes.filter(::allowed)
    val calmHours =
      if (mood == ShowMood.GENTLE) {
        listening.listens
          .asSequence()
          .filter { it.hourKnown && !it.skipped && allowed(it.track) && DayPart.of(hourOf(it.at, listening.zone)) in setOf(DayPart.LATE, DayPart.EVENING) }
          .map { it.track }
          .distinctBy(Track::key)
          .toList()
      } else emptyList()
    val hour = orderByMood(rawHour.filter { fitsMood(it, mood) }.ifEmpty { rawHour }, mood)
    val liked = orderByMood((calmHours + rawLiked).distinctBy(Track::key).filter { fitsMood(it, mood) }.ifEmpty { rawLiked }, mood)
    val familiar = (hour + liked).distinctBy(Track::key)
    if (familiar.isEmpty()) return null
    val fresh = orderByMood(listening.fresh.filter { allowed(it) && fitsMood(it, mood) }.distinctBy(Track::key), mood)
    return Segment(
      stationId = id,
      part = DayPart.of(hourOf(now, listening.zone)),
      seeds = hour.ifEmpty { liked }.filter { mood != ShowMood.GENTLE || !isHighEnergy(it) }.ifEmpty { hour.ifEmpty { liked } }.take(SEEDS),
      familiar = familiar,
      familiarPerDiscovery = familiarPerDiscovery,
      avoid = listening.disliked,
      discoveriesPerTurn = discoveriesPerTurn,
      catalogue = fresh,
      // On gentle late-night shows, don't open with a high-energy chart banger.
      opener = fresh.firstOrNull { it.key !in recentlyPlayed(listening.listens, now) && (mood != ShowMood.GENTLE || !isHighEnergy(it)) },
      fresh = fresh.mapTo(HashSet(), Track::key),
      mood = mood,
    )
  }

  // The catalogue's songs for the source (a chart, a genre's playlists), with your own songs by the
  // same artists mixed back in: at this hour first, then likes, then what you play most. Its seeds
  // are the pool's songs, a different few each day.
  private fun catalogue(now: Long, listening: StationListening): Segment? {
    val mood = mood(now, listening.zone)
    fun allowed(t: Track) = t.isCatalogAudio && t.key !in listening.disliked && (id == "chill" || !isSleepy(t))
    val rawPool = listening.pool.filter(::allowed).distinctBy(Track::key)
    val rawFresh = listening.fresh.filter(::allowed).distinctBy(Track::key)
    if (rawPool.isEmpty() && rawFresh.isEmpty()) return null
    val pool = orderByMood(rawPool.filter { fitsMood(it, mood) }.ifEmpty { rawPool }, mood)
    val artists = (rawPool + rawFresh).mapTo(HashSet()) { it.leadArtist.lowercase() }
    val most =
      listening.listens.filter { !it.skipped }.groupBy { it.track.key }.values.sortedByDescending { it.size }.map { it.first().track }
    val rawFamiliar =
      (songsForNow(listening.listens, now, listening.zone) + listening.likes + most)
        .filter { allowed(it) && it.leadArtist.lowercase() in artists }
        .distinctBy(Track::key)
    val familiar = orderByMood(rawFamiliar.filter { fitsMood(it, mood) }.ifEmpty { rawFamiliar }, mood)
    // The same pool would open the station the same way every day; each day turns it differently.
    val day = java.time.Instant.ofEpochMilli(now).atZone(listening.zone).toLocalDate().toEpochDay()
    val fresh = orderByMood(rawFresh.filter { fitsMood(it, mood) }.ifEmpty { rawFresh }, mood)
    val freshKeys = rawFresh.mapTo(HashSet(), Track::key)
    // New releases come round about every other catalogue song while there are any left.
    val shuffledPool = orderByMood(pool.filter { it.key !in freshKeys }.shuffled(Random(day * 31 + id.hashCode())), mood)
    val turned = interleave(fresh.shuffled(Random(day * 17 + id.hashCode())), shuffledPool)
    return Segment(
      stationId = id,
      part = DayPart.of(hourOf(now, listening.zone)),
      seeds = turned.filter { mood != ShowMood.GENTLE || !isHighEnergy(it) }.ifEmpty { turned }.take(SEEDS),
      familiar = familiar,
      familiarPerDiscovery = familiarPerDiscovery,
      avoid = listening.disliked,
      discoveriesPerTurn = discoveriesPerTurn,
      catalogue = turned,
      // The newest release opens the station (during gentle shows, only if it isn't a high-energy banger).
      opener = fresh.firstOrNull { it.key !in recentlyPlayed(listening.listens, now) && (mood != ShowMood.GENTLE || !isHighEnergy(it)) },
      fresh = freshKeys,
      mood = mood,
    )
  }
}

/**
 * A station's host: who it is (the app gives each one a voice and a manner) and how they talk.
 * A full link comes after [every] songs (a new gap is picked after each link), never within
 * [least] of the last one. Between links, once [fillerAfter] changes have gone by in silence, a
 * change may get a quick filler instead (the station's name, its line), with [fillerChance]: those
 * are voiced once and kept, so they cost nothing after the first time. [shows] split the day.
 */
data class Host(
  val id: String,
  val every: IntRange = 3..4,
  val least: Int = 2,
  val fillerAfter: Int = 1,
  val fillerChance: Float = 0.5f,
  /** Tells a song's background at breaks running, rather than never twice in a row. */
  val storyteller: Boolean = false,
  val shows: List<Show> = emptyList(),
) {
  /** The show on air at [now]. */
  fun show(now: Long, zone: ZoneId): Show? {
    val at = java.time.Instant.ofEpochMilli(now).atZone(zone)
    return shows.firstOrNull { it.days?.contains(at.dayOfWeek) != false && at.hour in it.hours }
  }
}

/** The energy and pacing a programme calls for. */
enum class ShowMood {
  /** Morning and drive-time shows: bright, energetic, upbeat records. */
  UPBEAT,
  /** Daytime and afternoon shows: balanced mix of hits, discoveries, and mid-tempo favourites. */
  BALANCED,
  /** Evening shows: warm, unhurried, deeper cuts and smooth grooves, no harsh club/workout bangers. */
  WARM,
  /** Overnight / late-night shows and Chill Radio: slow, gentle, soft, acoustic, and laid-back songs only. */
  GENTLE,
}

/**
 * A programme on a station: its name and hours (a show on [days] only comes before the everyday
 * ones it replaces), what it's like to the host ([brief]), when it talks more or less than the
 * station usually does ([every]), and the musical mood it calls for ([mood]).
 */
data class Show(
  val name: String,
  val hours: IntRange,
  val brief: String,
  val days: Set<java.time.DayOfWeek>? = null,
  val every: IntRange? = null,
  val mood: ShowMood = ShowMood.BALANCED,
)

/** Where a station's music comes from besides your own listening. */
sealed interface StationSource {
  /** Only your plays and likes, and the radio from them. */
  data object Yours : StationSource

  /** What's most played in your music region now: its weekly chart and what's rising. */
  data object Region : StationSource

  /**
   * The catalogue's playlists for a genre or mood whose name starts with [name] (letters only, any
   * case). With [news], also its newest songs ([StationListening.fresh]), which the station opens
   * with and its host may talk about.
   */
  data class Genre(val name: String, val news: Boolean = false) : StationSource

  /** The biggest hits of each decade, with what's biggest worldwide now. */
  data object Classics : StationSource
}

/**
 * What a station is built from. [disliked]: track keys that never play. [pool]: the catalogue's
 * songs for the station's [Station.source], empty for [StationSource.Yours] or while unfetched.
 * [fresh]: new releases for a station with news, newest first.
 */
data class StationListening(
  val listens: List<Listen>,
  val likes: List<Track>,
  val zone: ZoneId,
  val disliked: Set<String> = emptySet(),
  val pool: List<Track> = emptyList(),
  val fresh: List<Track> = emptyList(),
)

/** A station's stretch of the day. A new [key] means the programme moved on: reseed. */
data class Segment(
  val stationId: String,
  val part: DayPart,
  /** Songs the radio is asked to find more like, most fitting first. */
  val seeds: List<Track>,
  /** Your own songs the station mixes back in, most fitting first. */
  val familiar: List<Track>,
  /** Familiar songs played for each turn of [discoveriesPerTurn] new ones. */
  val familiarPerDiscovery: Int,
  val avoid: Set<String> = emptySet(),
  val discoveriesPerTurn: Int = 1,
  /** The catalogue's own songs for the station, played as discoveries beside the radio's. */
  val catalogue: List<Track> = emptyList(),
  /** The song the station starts with, when it has one to lead with (a new release). */
  val opener: Track? = null,
  /** New releases among its songs, by key: the host may say so. */
  val fresh: Set<String> = emptySet(),
  /** The musical mood of the show on air for this segment. */
  val mood: ShowMood = ShowMood.BALANCED,
) {
  val key: String
    get() = "$stationId:${part.name}:${mood.name}"
}

/** The stations, in the order they're offered (Discover's dial, the player's neighbours). Adding a station is adding a row. */
object DaylightFm {
  private val friday = setOf(java.time.DayOfWeek.FRIDAY)
  private val sunday = setOf(java.time.DayOfWeek.SUNDAY)

  // Only three stations have a host: the
  // main one talks most, Pop and Hip Hop every 3–4 songs with a quick filler between.
  val stations: List<Station> =
    listOf(
      // Yours, with a host: it's there to introduce things, so it plays as much new as known, tells the
      // most stories, and talks often (a link every 1–2 songs, with a quick filler when it rests).
      Station(
        "host",
        "Daylight FM",
        "FM",
        Host(
          "live",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.85f,
          storyteller = true,
          shows =
            listOf(
              Show("First Light", 6..9, "the morning show: easing you into the day, bright and chatty, the songs you start your day with.", mood = ShowMood.UPBEAT),
              Show("Open Sky", 10..15, "the daytime show: warm, talkative company while you get on with your day, the most new music and stories of the day.", mood = ShowMood.BALANCED),
              Show("Golden Hour", 16..19, "the drive home: warmer, livelier and full of personality, the songs you play at this hour.", mood = ShowMood.UPBEAT),
              Show("After Dark", 20..23, "the evening show: unhurried, close and conversational, telling the stories behind the songs.", mood = ShowMood.WARM),
              Show("Small Hours", 0..5, "the overnight show: gentle, late-night company through the quiet hours.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Yours,
      ),
      // Mostly songs you haven't heard, found from around what you play at this hour.
      Station(
        "new",
        "New to you",
        "NEW",
        Host(
          "new",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.8f,
          storyteller = true,
          shows =
            listOf(
              Show("Fresh Finds", 6..11, "the morning discovery show: bright and curious, introducing the first new songs of the day and how they connect to what you play.", mood = ShowMood.UPBEAT),
              Show("First Spin", 12..17, "the afternoon discovery show: record-shop company, digging up new favourites and the stories behind them.", mood = ShowMood.BALANCED),
              Show("Next Wave", 18..23, "the evening discovery show: deeper cuts, breakout artists and late-day discoveries.", mood = ShowMood.WARM),
              Show("Night Shift", 0..5, "the overnight discovery show: unhurried late-night crate digging.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Yours,
        discoveriesPerTurn = 3,
      ),
      Station(
        "local",
        "Local Radio",
        "LOCAL",
        Host(
          "local",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.8f,
          storyteller = true,
          shows =
            listOf(
              Show("City Morning", 6..10, "the local morning show: bright and lively, what everyone around you is starting the day with.", mood = ShowMood.UPBEAT),
              Show("Town Square", 11..16, "the midday local show: the biggest songs where you live right now and the stories behind them.", mood = ShowMood.BALANCED),
              Show("Homebound", 17..21, "the local drive-time show: warm and chatty, connecting the local chart to your own favourites.", mood = ShowMood.UPBEAT),
              Show("Night Lights", 22..23, "the late-evening local show: smooth and close, what the city is playing tonight.", mood = ShowMood.WARM),
              Show("Night Lights", 0..5, "the overnight local show: easy company through the small hours.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Region,
        discoveriesPerTurn = 2,
      ),
      Station(
        "pop",
        "Pop Radio",
        "POP",
        Host(
          "pop",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.8f,
          storyteller = true,
          shows =
            listOf(
              Show("Release Day", 12..17, "the Friday afternoon show built around the week's new pop releases: what came out, and what it sounds like next to the hits.", days = friday, mood = ShowMood.UPBEAT),
              Show("Pop Breakfast", 6..10, "the morning show: upbeat, chatty, the biggest pop songs to start the day.", mood = ShowMood.UPBEAT),
              Show("The Hook", 11..17, "the afternoon show: the biggest hooks and the newest singles, the stories behind them.", mood = ShowMood.BALANCED),
              Show("Pop Tonight", 18..23, "the evening show: the night's pop, new releases and stories first.", mood = ShowMood.WARM),
              Show("Pop After Hours", 0..5, "the overnight show: softer pop and easy late-night company.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Genre("pop", news = true),
        discoveriesPerTurn = 2,
        shared = true,
      ),
      Station(
        "hiphop",
        "Hip Hop Radio",
        "HIP HOP",
        Host(
          "hiphop",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.8f,
          storyteller = true,
          shows =
            listOf(
              Show("Sunday Classics", 12..17, "the Sunday afternoon show: the records that built hip hop, with the story behind each one.", days = sunday, mood = ShowMood.BALANCED),
              Show("Early Bars", 6..10, "the morning show: steady, confident, the records to get going to.", mood = ShowMood.UPBEAT),
              Show("Heavy Rotation", 11..17, "the afternoon show: what's big right now, the new drops and the stories behind the records.", mood = ShowMood.BALANCED),
              Show("Prime Time", 18..23, "the evening show: the biggest records of the night, new releases first.", mood = ShowMood.WARM),
              Show("Late Bars", 0..5, "the overnight show: laid back, deeper cuts and late-night stories.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Genre("hiphop", news = true),
        discoveriesPerTurn = 2,
        shared = true,
      ),
      // Just the music.
      Station("chill", "Chill Radio", "CHILL", host = null, StationSource.Genre("chill"), discoveriesPerTurn = 2),
      Station(
        "goat",
        "Goat Radio",
        "GOAT",
        Host(
          "goat",
          every = 1..2,
          least = 1,
          fillerAfter = 1,
          fillerChance = 0.75f,
          storyteller = true,
          shows =
            listOf(
              Show("Morning Gold", 6..11, "the morning classics show: timeless records to start the day and the stories of how they were made.", mood = ShowMood.UPBEAT),
              Show("The Vault", 12..17, "the afternoon classics show: essential songs from across the decades, with the history behind each record.", mood = ShowMood.BALANCED),
              Show("Hall of Fame", 18..23, "the evening classics show: the greatest songs ever recorded, unhurried storytelling.", mood = ShowMood.WARM),
              Show("Midnight Vinyl", 0..5, "the overnight classics show: late-night legends and deep album cuts.", every = 2..3, mood = ShowMood.GENTLE),
            ),
        ),
        StationSource.Classics,
        discoveriesPerTurn = 2,
      ),
    )

  fun station(id: String): Station? = stations.firstOrNull { it.id == id }

  /** How long a shared station's songs overlap: the same on every phone, so they stay in step. */
  const val SHARED_OVERLAP_MS = 5_000L
}

private const val SEEDS = 6

/**
 * The station's next [limit] songs: familiar and [discoveries] in the segment's proportion,
 * catalogue audio only, nothing already [played] or disliked, and never the same artist twice
 * running when there's anyone else to play. The best-fitting familiar songs and the radio's
 * first finds are drawn first, in a different order each time (the radio answers a seed in the
 * same order every time, so its first find would otherwise open every station).
 */
fun Segment.next(discoveries: List<Track>, played: Set<String>, limit: Int = 25, random: Random = Random.Default): List<Track> {
  fun open(t: Track) = t.isCatalogAudio && t.key !in played && t.key !in avoid && fitsMood(t, mood) && (stationId == "chill" || !isSleepy(t))
  val known = familiar.filter(::open).let { it.take(limit * 2).shuffled(random) + it.drop(limit * 2) }.iterator()
  // The radio's finds and the station's own catalogue take turns.
  val found = discoveries.filter(::open).let { it.take(limit).shuffled(random) + it.drop(limit) }
  val fresh = interleave(found, catalogue.filter(::open)).iterator()
  val picked = LinkedHashMap<String, Track>()
  // One artist's neighbourhood can fill the radio's answer; a station plays at most a few of anyone.
  val perArtist = HashMap<String, Int>()
  val most = maxOf(2, limit / 6)
  // During gentle late-night shows, keep the set balanced and gentle while allowing at most 1–2 high-energy tracks per hour.
  val maxHighEnergy =
    when {
      stationId == "chill" -> 0
      mood == ShowMood.GENTLE -> (limit / 10).coerceIn(1, 2)
      else -> Int.MAX_VALUE
    }
  var highEnergyCount = 0
  fun take(from: Iterator<Track>): Boolean {
    while (from.hasNext()) {
      val t = from.next()
      if ((perArtist[t.leadArtist] ?: 0) >= most || t.key in picked) continue
      val high = isHighEnergy(t)
      if (high && highEnergyCount >= maxHighEnergy) continue
      picked[t.key] = t
      perArtist.merge(t.leadArtist, 1, Int::plus)
      if (high) highEnergyCount++
      return true
    }
    return false
  }
  while (picked.size < limit * 2 && (known.hasNext() || fresh.hasNext())) {
    repeat(familiarPerDiscovery) { take(known) }
    repeat(discoveriesPerTurn) { take(fresh) }
  }
  return spaced(picked.values.toList(), mood).take(limit)
}

/** Songs heard or skipped in the last [hours]: a station rests them, like a radio's rotation. */
fun recentlyPlayed(listens: List<Listen>, now: Long, hours: Int = 3): Set<String> {
  val since = now - hours * 60 * 60 * 1000L
  return listens.filter { it.at >= since }.mapTo(HashSet()) { it.track.key }
}

internal fun <T> interleave(a: List<T>, b: List<T>): List<T> =
  buildList(a.size + b.size) { for (i in 0 until maxOf(a.size, b.size)) { a.getOrNull(i)?.let(::add); b.getOrNull(i)?.let(::add) } }

/**
 * Keeps the order but moves a song back when its artist just played, if anyone else can go first.
 * During [ShowMood.GENTLE], also avoids opening with a high-energy song or playing two high-energy songs close together.
 */
private fun spaced(tracks: List<Track>, mood: ShowMood = ShowMood.BALANCED): List<Track> {
  val left = tracks.toMutableList()
  val out = ArrayList<Track>(tracks.size)
  while (left.isNotEmpty()) {
    val last = out.lastOrNull()?.leadArtist
    val avoidHighNow =
      mood == ShowMood.GENTLE &&
        (out.size < 2 || out.takeLast(4).any(::isHighEnergy))
    val i =
      left
        .indexOfFirst { it.leadArtist != last && (!avoidHighNow || !isHighEnergy(it)) }
        .takeIf { it >= 0 }
        ?: left.indexOfFirst { it.leadArtist != last }.coerceAtLeast(0)
    out += left.removeAt(i)
  }
  return out
}

private val EXTREME_ENERGY_HINTS =
  listOf(
    "workout", "hardstyle", "rave", "sped up", "nightcore", "bass boost",
    "krushfunk", "funk automotivo", "montagem", "gym", "mosh", "phonk",
    "club remix", "party rock", "turn down for what", "banger", "rage", "drill",
    "dubstep", "dnb", "drum & bass", "drum and bass",
  )

private val HIGH_ENERGY_HINTS =
  listOf(
    "remix", "club", "party", "edm", "festival", "hype", "turn up",
    "cypher", "freestyle", "break free", "bang bang", "titanium",
    "we found love", "don't you worry child", "levels", "wake me up",
    "clarity", "animals", "tremor", "tsunami", "reload", "starships",
    "timber", "give me everything", "time of our lives", "i gotta feeling",
    "where them girls at", "sexy and i know it", "shots", "get low",
  )

private val GENTLE_HINTS =
  listOf(
    "acoustic", "unplugged", "piano", "ballad", "slow", "soft", "gentle", "quiet",
    "midnight", "night", "moon", "dream", "chill", "lofi", "lo-fi",
    "intimate", "stripped", "warm", "mellow", "calm", "rain", "blue", "tender",
    "sunset", "after hours", "late", "coffee", "sunday", "easy", "smooth",
  )

private val SLEEPY_ONLY_HINTS =
  listOf("lullaby", "sleep", "slowed", "reverb", "ambient", "white noise", "rain sounds", "meditation", "binaural")

private val EXTREME_ENERGY_ARTISTS =
  setOf(
    "skrillex", "hardwell", "steve aoki", "dimitri vegas", "lil jon",
    "playboi carti", "yeat", "ken carson", "destroy lonely", "2unlimited", "scooter",
    "lmfao", "6ix9ine",
  )

private val HIGH_ENERGY_ARTISTS =
  setOf(
    "zedd", "calvin harris", "david guetta", "tiesto", "tiësto", "martin garrix",
    "avicii", "the chainsmokers", "chainsmokers", "marshmello", "alan walker",
    "afrojack", "alesso", "galantis", "diplo", "major lazer", "swedish house mafia",
    "clean bandit", "jax jones", "joel corry", "sigala", "robin schulz", "felix jaehn",
    "pitbull", "flo rida", "jason derulo", "travis scott", "future", "21 savage",
  )

private val GENTLE_ARTISTS =
  setOf(
    "cigars after sex", "cigarettes after sex", "bon iver", "sufjan stevens", "phoebe bridgers",
    "clairo", "men i trust", "laufey", "norah jones", "sade", "frank ocean", "daniel caesar",
    "sza", "lana del rey", "billie eilish", "faye webster", "beabadoobee", "joji", "keshi",
    "khruangbin", "novo amor", "iron & wine", "nick drake", "elliott smith", "mazzy star",
    "beach house", "floating points", "nils frahm", "olafur arnalds", "max richter",
    "arijit singh", "prateek kuhad", "anuv jain", "the local train", "when chai met toast",
    "olivia dean", "gracie abrams", "lorde", "lany", "lauv", "khalid", "troye sivan",
    "conan gray", "omar apollo", "brent faiyaz", "giveon", "snoh aalegra", "kali uchis",
    "mac miller", "j. cole", "isaiah rashad", "smino", "saba", "noname", "anderson .paak",
  )

/** True when [track] is an ambient/sleep/slowed track that would make a late-night listener fall asleep. */
fun isSleepy(track: Track): Boolean {
  val text = "${track.title} ${track.albumTitle.orEmpty()}".lowercase()
  return SLEEPY_ONLY_HINTS.any { it in text }
}

/** True when [track] is an extreme rave/workout/rage/club-remix track. */
fun isExtremeEnergy(track: Track): Boolean {
  val text = "${track.title} ${track.albumTitle.orEmpty()}".lowercase()
  val artist = track.artist.lowercase()
  val lead = track.leadArtist.lowercase()
  return EXTREME_ENERGY_HINTS.any { it in text } ||
    lead in EXTREME_ENERGY_ARTISTS ||
    EXTREME_ENERGY_ARTISTS.any { it in artist }
}

/** True when [track] is a high-energy EDM/dance/club/party track (capped to 1–2 per hour on gentle shows). */
fun isHighEnergy(track: Track): Boolean {
  if (isExtremeEnergy(track)) return true
  val text = "${track.title} ${track.albumTitle.orEmpty()}".lowercase()
  val artist = track.artist.lowercase()
  val lead = track.leadArtist.lowercase()
  return HIGH_ENERGY_HINTS.any { it in text } ||
    lead in HIGH_ENERGY_ARTISTS ||
    HIGH_ENERGY_ARTISTS.any { it in artist }
}

/** True when [track] fits the active programme's [mood]. */
fun fitsMood(track: Track, mood: ShowMood): Boolean {
  return when (mood) {
    ShowMood.GENTLE -> !isExtremeEnergy(track)
    ShowMood.WARM -> !isExtremeEnergy(track)
    ShowMood.UPBEAT -> !isSleepy(track)
    ShowMood.BALANCED -> true
  }
}

/**
 * Orders [tracks] to fit [mood] while keeping the relative order of neutral songs untouched.
 * During [ShowMood.GENTLE], interleaves gentle and balanced songs with a light sprinkle of
 * high-energy songs (which [Segment.next] caps to 1–2 per hour), so the set feels balanced and
 * easy without ever dragging or clumping all slow songs together.
 */
fun orderByMood(tracks: List<Track>, mood: ShowMood): List<Track> {
  if (tracks.size <= 1 || mood == ShowMood.BALANCED) return tracks
  if (mood == ShowMood.GENTLE) {
    val gentle = ArrayList<Track>()
    val balanced = ArrayList<Track>()
    val high = ArrayList<Track>()
    for (t in tracks) {
      val text = "${t.title} ${t.albumTitle.orEmpty()}".lowercase()
      val lead = t.leadArtist.lowercase()
      when {
        isExtremeEnergy(t) -> Unit
        isHighEnergy(t) -> high += t
        GENTLE_HINTS.any { it in text } || lead in GENTLE_ARTISTS -> gentle += t
        else -> balanced += t
      }
    }
    if (gentle.isEmpty() && high.isEmpty()) return balanced
    val body = interleave(gentle, balanced)
    if (high.isEmpty()) return body
    // Sprinkle at most a couple of high-energy tracks into the body (after the opening songs), rest at the tail.
    val out = ArrayList<Track>(body.size + high.size)
    var h = 0
    for (i in body.indices) {
      out += body[i]
      if ((i == 5 || i == 13) && h < high.size) {
        out += high[h++]
      }
    }
    while (h < high.size) out += high[h++]
    return out
  }
  fun score(track: Track): Int {
    val text = "${track.title} ${track.albumTitle.orEmpty()}".lowercase()
    val lead = track.leadArtist.lowercase()
    return when (mood) {
      ShowMood.WARM -> {
        var s = 0
        if (GENTLE_HINTS.any { it in text } || lead in GENTLE_ARTISTS) s += 1
        if (isHighEnergy(track)) s -= 2
        s
      }
      ShowMood.UPBEAT -> {
        var s = 0
        if (isSleepy(track)) s -= 2
        s
      }
      else -> 0
    }
  }
  return tracks.sortedByDescending(::score)
}
