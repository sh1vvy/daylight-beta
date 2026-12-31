// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.LinkFacts
import com.sh1vvy.daylight.core.Station
import com.sh1vvy.daylight.core.acceptLink
import com.sh1vvy.daylight.core.withSource
import com.sh1vvy.daylight.next.BuildConfig
import com.sh1vvy.daylight.next.DaylightApp
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * The news on Daylight FM's stations with news: written once a day per station, in one model
 * call, from the day's music headlines (Pitchfork, Billboard). The host picks the few that belong
 * on the station and reads each in a sentence or two; every read is checked against its own
 * headline ([acceptLink]) and kept for the day, and the station reads them one an hour, each once.
 */
internal class NewsDesk(private val app: DaylightApp) {
  /** One read: what's said, the headline it's from, and an optional song/album search query to spin next. */
  data class Read(
    val text: String,
    val headline: String,
    val source: String = "",
    val summary: String = "",
    val query: String = "",
    val kind: String = "",
  )

  private class Day(val day: Long, val reads: List<Read>, val said: Set<String>)

  private val memory = ConcurrentHashMap<String, Day>()
  private val lock = Mutex()
  // A day whose desk couldn't be written (no network, the model busy) tries again after a while, not at every link.
  private val restingUntil = ConcurrentHashMap<String, Long>()

  /** The next of today's reads for [station] not yet said; null when there's none (or no news today). */
  suspend fun next(station: Station, now: Long, zone: ZoneId): Read? {
    val today = today(station, now, zone) ?: return null
    return today.reads.firstOrNull { it.headline !in today.said }
  }

  /** [read] has been on air: it isn't read again today. */
  suspend fun said(station: Station, read: Read) {
    val day = memory[station.id] ?: return
    val next = Day(day.day, day.reads, day.said + read.headline)
    memory[station.id] = next
    save(station, next)
  }

  private suspend fun today(station: Station, now: Long, zone: ZoneId): Day? =
    lock.withLock {
      val day = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
      (memory[station.id] ?: read(station))?.takeIf { it.day == day }?.let { return@withLock it.also { memory[station.id] = it } }
      if ((restingUntil[station.id] ?: 0L) > now) return@withLock null
      val written = write(station)
      if (written == null) {
        restingUntil[station.id] = now + 90 * 60_000L
        return@withLock null
      }
      Day(day, written, emptySet()).also {
        memory[station.id] = it
        save(station, it)
      }
    }

  /** Today's reads, from one call; null when it couldn't be asked, empty when nothing belongs. */
  private suspend fun write(station: Station): List<Read>? {
    val all = runCatching { app.experience.musicHeadlines() }.getOrNull() ?: return null
    val headlines =
      when (station.id) {
        "pop" -> (all.filter { it.category == "pop" } + all.filter { it.category == "general" }).distinctBy { it.title }
        "hiphop" -> (all.filter { it.category == "hiphop" } + all.filter { it.category == "general" }).distinctBy { it.title }
        "new" -> (all.filter { it.category == "new" } + all.filter { it.category == "general" }).distinctBy { it.title }
        else -> (all.filter { it.category == "general" } + all).distinctBy { it.title }
      }.take(MAX_HEADLINES)
    if (headlines.isEmpty()) return emptyList()
    val persona = HostWords.persona(station)
    val prompt = headlines.withIndex().joinToString("\n") { (i, h) -> "${i + 1}. ${h.title} (${h.source}): ${h.summary.take(280)}" }
    app.fmUsage.wordCall()
    val raw = HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, "Today's music headlines:\n$prompt", HostWords.newsDesk(station, persona), maxTokens = 600, json = true) ?: return null
    val picks = runCatching { JSONArray(raw.trim().removePrefix("```json").removeSuffix("```").trim()) }.getOrNull() ?: return null
    return (0 until picks.length())
      .mapNotNull { picks.optJSONObject(it) }
      .mapNotNull { pick ->
        val headline = headlines.getOrNull(pick.optInt("n") - 1) ?: return@mapNotNull null
        // The headline is the only fact: the read may say what it says, and name the station.
        val facts =
          LinkFacts(listOf("Broadcast date: today", "This station: ${HostWords.spokenName(station)}"), setOf(station.name, HostWords.BRAND))
            .withSource("A headline from ${headline.source} today", "${headline.title}. ${headline.summary.take(280)}")
        val query = pick.optString("query").trim()
        val kind = pick.optString("kind").trim()
        acceptLink(pick.optString("read"), facts)?.let {
          Read(
            text = it,
            headline = headline.title,
            source = headline.source,
            summary = headline.summary.take(280),
            query = query,
            kind = kind,
          )
        }
      }
      .distinctBy(Read::headline)
      .also { android.util.Log.d("Host", "${station.id} news desk: ${it.size} of ${headlines.size} headlines") }
  }

  /**
   * Writes a spoken news read that naturally introduces [track] as the song playing next right after
   * the story, verified against [acceptLink]. Falls back to [read.text] if generation fails.
   */
  suspend fun spinLine(
    station: Station,
    show: com.sh1vvy.daylight.core.Show?,
    read: Read,
    track: com.sh1vvy.daylight.core.Track,
  ): String {
    val persona = HostWords.persona(station, show)
    val artist = com.sh1vvy.daylight.next.leadArtist(track.artist)
    val facts =
      LinkFacts(
          listOf(
            "Broadcast date: today",
            "This station: ${HostWords.spokenName(station)}",
            "Playing next: \"${track.title}\" by $artist",
          ),
          setOf(station.name, HostWords.BRAND, track.title, artist, track.artist),
        )
        .withSource(
          "A headline from ${read.source.ifBlank { "the music press" }} today",
          "${read.headline}. ${read.summary}",
        )
    app.fmUsage.wordCall()
    val raw =
      HomeWords.write(
        app.hostWordsKey,
        BuildConfig.GEMINI_MODEL,
        HostWords.prompt(facts),
        HostWords.newsSpinLink(station, persona, show),
      )
    return acceptLink(raw, facts, persona.excited) ?: read.text
  }

  private suspend fun read(station: Station): Day? =
    runCatching {
        val json = JSONObject(app.library.setting(key(station))?.takeIf(String::isNotBlank) ?: return null)
        val reads =
          json.getJSONArray("reads").let { a ->
            List(a.length()) {
              a.getJSONObject(it).let { r ->
                Read(
                  text = r.getString("text"),
                  headline = r.getString("headline"),
                  source = r.optString("source"),
                  summary = r.optString("summary"),
                  query = r.optString("query"),
                  kind = r.optString("kind"),
                )
              }
            }
          }
        val said = json.getJSONArray("said").let { a -> List(a.length()) { a.getString(it) }.toSet() }
        Day(json.getLong("day"), reads, said)
      }
      .getOrNull()

  private suspend fun save(station: Station, day: Day) {
    val json =
      JSONObject()
        .put("day", day.day)
        .put(
          "reads",
          JSONArray(
            day.reads.map {
              JSONObject()
                .put("text", it.text)
                .put("headline", it.headline)
                .put("source", it.source)
                .put("summary", it.summary)
                .put("query", it.query)
                .put("kind", it.kind)
            }
          ),
        )
        .put("said", JSONArray(day.said.toList()))
    runCatching { app.library.setting(key(station), json.toString()) }
  }

  private fun key(station: Station) = "fm-news:v2:${station.id}"

  private companion object {
    const val MAX_HEADLINES = 24
  }
}
