// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.BuildConfig
import com.sh1vvy.daylight.next.DaylightApp
import com.sh1vvy.daylight.youtube.CatalogJson
import java.util.concurrent.ConcurrentHashMap

/**
 * A station's start, made ahead: the song it opens with and the host's first words for it, good
 * for one stretch of one day ([segment] and [day]). [line] is null for a station without a host.
 */
data class StationOpening(val stationId: String, val segment: String, val day: Long, val first: Track, val line: String?)

/**
 * Daylight FM's openings, prepared while you browse so a station starts on a song picked for you
 * with its host ready to speak, instead of a minute of model and voice round trips. Each is used
 * once; Discover makes the next. Also where the host's facts about a station are put together, so
 * the service and the openings say the same things.
 */
internal class StationOpenings(private val app: DaylightApp) {
  private val memory = ConcurrentHashMap<String, StationOpening>()

  /** The station's opening if it's still for this stretch of today. */
  suspend fun valid(station: Station, segment: Segment, now: Long, zone: java.time.ZoneId): StationOpening? {
    val opening = memory[station.id] ?: read(station.id)?.also { memory[station.id] = it } ?: return null
    return opening.takeIf { it.segment == segment.key && it.day == dayOf(now, zone) }
  }

  /** Hands over the station's opening if it starts with [first], and forgets it either way. */
  suspend fun take(stationId: String, first: Track): StationOpening? {
    val opening = memory.remove(stationId) ?: read(stationId)
    app.library.setting(key(stationId), "")
    return opening?.takeIf { it.first.key == first.key }
  }

  /**
   * Makes the station's opening for now if there isn't one: its first song, and for a station
   * with a host, the greeting (one model call). Returns it, or null when there's nothing to build.
   * [taken]: songs other stations open with, which this one doesn't. [findMore]: the radio from a
   * seed, asked only by a station that's mostly music you haven't heard.
   */
  suspend fun prepare(station: Station, listening: StationListening, now: Long, taken: Set<String>, findMore: suspend (Track) -> List<Track>): StationOpening? {
    val segment = station.segment(now, listening) ?: return null
    valid(station, segment, now, listening.zone)?.takeIf { it.first.key !in taken }?.let { return it }
    val first = firstSong(segment, listening, now, taken, findMore) ?: return null
    val line = if (station.voiced) greeting(station, segment, first, listening, now) else null
    val opening = StationOpening(station.id, segment.key, dayOf(now, listening.zone), first, line)
    memory[station.id] = opening
    app.library.setting(key(station.id), listOf(opening.segment, opening.day.toString(), line.orEmpty(), CatalogJson.encodeTracks(listOf(first))).joinToString("\n"))
    return opening
  }

  /**
   * What a station opens with, so it sounds like itself and like you from the first song: its new
   * release if it has one; on a station built on the catalogue, its own song by an artist you
   * play (else its first); on a station that's mostly new to you, something you haven't heard;
   * otherwise your own song for the hour.
   */
  private suspend fun firstSong(segment: Segment, listening: StationListening, now: Long, taken: Set<String>, findMore: suspend (Track) -> List<Track>): Track? {
    val heard = recentlyPlayed(listening.listens, now)
    fun open(t: Track) = t.key !in taken && t.key !in heard && t.key !in segment.avoid && t.isCatalogAudio
    segment.opener?.takeIf(::open)?.let { return it }
    if (segment.catalogue.isNotEmpty()) {
      val yours = (listening.listens.map { it.track } + listening.likes).mapTo(HashSet()) { com.sh1vvy.daylight.next.leadArtist(it.artist).lowercase() }
      val own = segment.catalogue.filter(::open)
      return own.firstOrNull { com.sh1vvy.daylight.next.leadArtist(it.artist).lowercase() in yours } ?: own.firstOrNull()
    }
    if (segment.discoveriesPerTurn > segment.familiarPerDiscovery) {
      val seed = segment.seeds.firstOrNull() ?: return null
      runCatching { findMore(seed) }.getOrNull()?.firstOrNull { open(it) && !knownTo(it, listening.listens, listening.likes) }?.let { return it }
    }
    return segment.next(emptyList(), heard + taken, limit = 6).firstOrNull()
  }

  /**
   * The station's greeting for [first], written and checked; falls back to [HostWords.openingLine]
   * when the text model is rate-limited so every voiced station always has its opening intro ready.
   */
  suspend fun greeting(station: Station, segment: Segment?, first: Track, listening: StationListening, now: Long): String {
    val show = station.host?.show(now, listening.zone)
    val persona = HostWords.persona(station, show)
    val weather = runCatching { Weather.decode(app.library.setting("weather-v1")) }.getOrNull()?.takeIf { now - it.fetchedAt in 0..(3 * 3_600_000L) }
    val momentExtras =
      listOfNotNull(
        "The time: ${clockPhrase(now, listening.zone)}",
        weather?.let { "The weather where you are: ${it.conditions.label.lowercase()}, ${it.temperature}°" },
        newRelease(first, segment),
      )
    val base =
      facts(
        greetingFacts(first, listening.listens, listening.likes, now, listening.zone, HostWords.spokenName(station)),
        station,
        momentExtras,
        show = show,
        names = listOfNotNull(app.experience.releaseDate(first)?.let { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) }, app.experience.releaseDate(first)?.month?.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)),
      )
    val story =
      if (station.host?.storyteller == true && app.lastFm.api.configured) {
        runCatching { app.lastFm.api.story(com.sh1vvy.daylight.next.leadArtist(first.artist), first.title) }.getOrNull()?.let(::firstSentences)
      } else null
    val facts = if (story != null) base.withSource("Background on \"${first.title}\" (from Last.fm)", story) else base
    app.fmUsage.wordCall()
    val raw = HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, HostWords.prompt(facts), HostWords.greeting(station, persona, show))
    val checked = acceptLink(raw, facts, persona.excited)
    return (checked ?: HostWords.openingLine(station, first, now, listening.zone)).also {
      android.util.Log.d("Host", "${station.id} greeting: $it (model=${checked != null})")
    }
  }

  private fun firstSentences(text: String, max: Int = 420): String {
    if (text.length <= max) return text
    val cut = text.take(max)
    return cut.substring(0, (cut.lastIndexOf(". ") + 1).takeIf { it > 80 } ?: cut.length).trim()
  }

  /**
   * [base] with what this station is, so the host can say it: its name and the brand as names the
   * line may use, Local Radio's country, [more] lines and [names] they bring in.
   */
  fun facts(base: LinkFacts, station: Station, more: List<String> = emptyList(), names: List<String> = emptyList(), show: Show? = null): LinkFacts {
    val region = app.experience.stationRegionName()?.takeIf { station.source == StationSource.Region }
    val host = HostWords.persona(station, show).name
    val lines = listOfNotNull(region?.let { "This station plays what's most played in $it right now" }, show?.let { "The show on air: ${it.name}" }, host?.let { "Your name on air: $it" }) + more
    return LinkFacts(base.lines + lines, base.names + names + listOfNotNull(station.name, HostWords.BRAND, region, show?.name, host))
  }

  private suspend fun read(stationId: String): StationOpening? =
    runCatching {
        val (segment, day, line, track) = app.library.setting(key(stationId))?.takeIf(String::isNotBlank)?.split('\n', limit = 4) ?: return null
        StationOpening(stationId, segment, day.toLong(), CatalogJson.decodeTracks(track).first(), line.ifBlank { null })
      }
      .getOrNull()

  private fun key(stationId: String) = "station-opening:v4:$stationId"

  companion object {
    fun dayOf(now: Long, zone: java.time.ZoneId) = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()

  }

  /**
   * A fact for the host when [track] is one of the station's new releases: when it came out, and
   * "this week" only when it did.
   */
  fun newRelease(track: Track, segment: Segment?): String? {
    if (segment == null || track.key !in segment.fresh) return null
    val date = app.experience.releaseDate(track) ?: return "\"${track.title}\" by ${track.artist} is a new release"
    val days = java.time.temporal.ChronoUnit.DAYS.between(date, java.time.LocalDate.now())
    val day = "${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)} ${date.dayOfMonth} ${date.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}"
    return "\"${track.title}\" by ${track.artist} is a new release, out on $day" + if (days in 0..6) ", this week" else ""
  }
}
