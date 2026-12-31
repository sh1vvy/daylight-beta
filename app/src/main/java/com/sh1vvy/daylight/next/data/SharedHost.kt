// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.LinkFacts
import com.sh1vvy.daylight.core.Show
import com.sh1vvy.daylight.core.Station
import com.sh1vvy.daylight.core.StationListening
import com.sh1vvy.daylight.core.Talk
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.acceptLink
import com.sh1vvy.daylight.core.hourMark
import com.sh1vvy.daylight.core.linkFacts
import com.sh1vvy.daylight.core.withSource
import com.sh1vvy.daylight.next.BuildConfig
import com.sh1vvy.daylight.next.DaylightApp
import java.time.ZoneId
import kotlin.random.Random

/**
 * The host of a shared station, written by the phone that writes its next hour: which changes get a
 * link (every few songs, the show's way, the news after the top of the hour), and the words, a few
 * links to a model call, each checked ([acceptLink]) like any link. Nothing from anyone's own
 * listening goes in: it's one broadcast for everyone. The server voices them.
 */
internal class SharedHost(private val app: DaylightApp) {
  /**
   * The links for the changes into and between [tracks], which start at [startsAt] after [before]
   * (the song on the log before them, if any).
   */
  suspend fun links(station: Station, before: Track?, tracks: List<Track>, startsAt: Long, zone: ZoneId, pool: List<Track>, fresh: List<Track>): List<SharedAir.Posted> {
    val host = station.host ?: return emptyList()
    val songs = listOfNotNull(before) + tracks
    val overlap = com.sh1vvy.daylight.core.DaylightFm.SHARED_OVERLAP_MS
    // When each change happens: as each of [tracks] starts.
    val changes = ArrayList<Long>()
    var at = startsAt
    for (t in tracks) {
      changes += at
      at += SharedAir.length(t) - overlap
    }
    val random = Random(station.id.hashCode() * 31L + startsAt)
    var since = 0
    var every = (host.show(startsAt, zone)?.every ?: host.every).random(random)
    var newsNext = false
    class Planned(val out: Track, val into: Track, val at: Long, val index: Int, val show: Show?, val talk: Talk)
    val planned = ArrayList<Planned>()
    val news = ArrayList<SharedAir.Posted>()
    for (k in 0 until songs.size - 1) {
      // The change from songs[k] is the start of the next of [tracks].
      val changeAt = changes[if (before != null) k else k + 1]
      since++
      // The top of the hour is every phone's own (the time and the show, kept on the phone); the news follows it.
      if (hourMark(changeAt, zone) != null) {
        newsNext = true
        continue
      }
      if (since < every) continue
      val show = host.show(changeAt, zone)
      since = 0
      every = (show?.every ?: host.every).random(random)
      val talk = random.nextInt(10).let { if (it < 5) Talk.OUTRO else if (it < 8) Talk.INTRO else Talk.END }
      if (newsNext && (station.source as? com.sh1vvy.daylight.core.StationSource.Genre)?.news == true) {
        newsNext = false
        val read = app.newsDesk.next(station, changeAt, zone)
        val persona = HostWords.persona(station, show)
        if (read != null && persona.gemini != null) {
          app.newsDesk.said(station, read)
          news += SharedAir.Posted(songs[k].key, songs[k + 1].key, read.text, persona.gemini, persona.delivery, Talk.OUTRO, persona.name)
          continue
        }
      }
      planned += Planned(songs[k], songs[k + 1], changeAt, k, show, talk)
    }
    val segment = station.segment(startsAt, StationListening(emptyList(), emptyList(), zone, pool = pool, fresh = fresh))
    val written = ArrayList<SharedAir.Posted>()
    // A few links to a call, each call one show (one host, one voice).
    for (group in planned.groupBy { it.show?.name }.values.flatMap { it.chunked(LINKS_A_CALL) }) {
      val show = group.first().show
      val persona = HostWords.persona(station, show)
      val voice = persona.gemini ?: continue
      val facts =
        group.map { p ->
          val base = linkFacts(p.out, p.into, emptyList(), emptyList(), p.at, zone, earlier = songs.subList(maxOf(0, p.index - 2), p.index), comingUp = songs.getOrNull(p.index + 3), personal = false)
          val story =
            if (app.lastFm.api.configured) runCatching { app.lastFm.api.story(com.sh1vvy.daylight.next.leadArtist(p.into.artist), p.into.title) }.getOrNull()?.let(::firstSentences) else null
          val rich = if (story != null) base.withSource("Background on \"${p.into.title}\" (from Last.fm)", story) else base
          app.stationOpenings.facts(
            rich,
            station,
            names = releaseNames(p.into),
            more = listOfNotNull(
              app.stationOpenings.newRelease(p.into, segment),
              "Name the station in these words, as its own short sentence at the start or the end of the link, never in the middle of one: \"${HostWords.ident(station)}\"",
            ),
            show = show,
          )
        }
      app.fmUsage.wordCall()
      val lines = write(station, persona, show, facts)
      group.forEachIndexed { i, p ->
        val line = acceptLink(lines.getOrNull(i), facts[i], persona.excited) ?: return@forEachIndexed
        written += SharedAir.Posted(p.out.key, p.into.key, line, voice, persona.delivery, p.talk, persona.name)
      }
    }
    android.util.Log.d("Host", "${station.id} shared hour: ${written.size} of ${planned.size} links written, ${news.size} news")
    return written + news
  }

  private suspend fun write(station: Station, persona: HostPersona, show: Show?, facts: List<LinkFacts>): List<String?> {
    if (facts.size == 1) return listOf(HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, HostWords.prompt(facts[0]), HostWords.system(station, persona, show)))
    val raw = HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, HostWords.batchPrompt(facts), HostWords.batch(station, persona, show), maxTokens = 200 * facts.size, json = true)
    return runCatching { org.json.JSONArray(raw.orEmpty().trim().removePrefix("```json").removeSuffix("```").trim()).let { a -> List(a.length()) { a.optString(it) } } }.getOrNull() ?: emptyList()
  }

  private fun releaseNames(track: Track): List<String> =
    app.experience.releaseDate(track)?.let {
      listOf(it.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH), it.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH))
    }.orEmpty()

  private fun firstSentences(text: String, max: Int = 420): String {
    if (text.length <= max) return text
    val cut = text.take(max)
    return cut.substring(0, (cut.lastIndexOf(". ") + 1).takeIf { it > 80 } ?: cut.length).trim()
  }

  private companion object {
    const val LINKS_A_CALL = 4
  }
}
