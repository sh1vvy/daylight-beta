// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.Instant
import java.time.ZoneId

/**
 * One listen: what played, when (epoch millis), and how long of it was heard in ms (null for
 * listens logged before that was measured, and for a song still on its first seconds). [outside]:
 * brought in from history kept elsewhere (Last.fm, YouTube Music), not played in Daylight.
 * [precision]: how much of [at] is real. History that only says "this week" gets a time spread
 * inside that stretch, and must not feed anything that reads the hour or the day.
 */
data class Listen(
  val track: Track,
  val at: Long,
  val heardMs: Long? = null,
  val outside: Boolean = false,
  val precision: TimePrecision = TimePrecision.EXACT,
) {
  /** The hour and minute are real (played here, or a scrobble). */
  val hourKnown: Boolean
    get() = precision == TimePrecision.EXACT

  /** The calendar day is real. */
  val dayKnown: Boolean
    get() = precision <= TimePrecision.DAY

  /** Heard for under 30 s and under half the song. Unmeasured listens count as plays. */
  val skipped: Boolean
    get() = heardMs != null && heardMs < SKIP_UNDER_MS && (track.durationMs <= 0 || heardMs * 2 < track.durationMs)

  /** Time listened: what was heard, or the whole song where that wasn't measured. */
  val minutesMs: Long
    get() = heardMs ?: track.durationMs.takeIf { it > 0 } ?: 200_000L

  companion object {
    const val SKIP_UNDER_MS = 30_000L
  }
}

/** How much of a listen's time is known: to the minute, or only its day, week or month. */
enum class TimePrecision { EXACT, DAY, WEEK, MONTH }

/** The four parts of a day Home thinks in. */
enum class DayPart(val hours: IntRange) {
  MORNING(5..11),
  AFTERNOON(12..17),
  EVENING(18..23),
  LATE(0..4);

  companion object {
    fun of(hour: Int): DayPart = entries.first { hour in it.hours }
  }
}

fun hourOf(at: Long, zone: ZoneId): Int = Instant.ofEpochMilli(at).atZone(zone).hour

/**
 * What you reach for at this part of the day: songs you've played during [part], the ones you
 * come back to most often first, then the most recent. Only catalogue songs count.
 */
fun songsFor(part: DayPart, listens: List<Listen>, zone: ZoneId, limit: Int = 40): List<Track> {
  val clock = LocalClock(zone)
  return listens
    .filter { it.hourKnown && it.track.isPlayableMusic && !it.skipped && DayPart.of(clock.minuteOfDay(it.at) / 60) == part }
    .groupBy { it.track.key }
    .values
    .sortedWith(compareByDescending<List<Listen>> { it.size }.thenByDescending { group -> group.maxOf { it.at } })
    .map { it.first().track }
    .take(limit)
}

/** The song you've played most in the last [days] days, with its count, if you've played it at least [minimum] times. */
fun onRepeat(listens: List<Listen>, now: Long, days: Int = 7, minimum: Int = 3): Pair<Track, Int>? {
  val since = now - days * 24L * 60 * 60 * 1000
  return listens
    .filter { it.at >= since && it.track.isPlayableMusic && !it.skipped }
    .groupBy { it.track.key }
    .values
    .maxByOrNull { it.size }
    ?.takeIf { it.size >= minimum }
    ?.let { it.first().track to it.size }
}

/**
 * Plain facts about someone's listening, each with its exact numbers, for Home's words to draw
 * on: what they've played most this week, what's on repeat, what they play at this hour, artists
 * new to them, how many days in a row they've listened, and how this week compares to last.
 * Only what the log actually shows; a fact with too little behind it is left out.
 */
fun listeningFacts(listens: List<Listen>, now: Long, zone: ZoneId): List<String> {
  val day = 24L * 60 * 60 * 1000
  val music = listens.filter { it.track.isListening && !it.skipped }
  if (music.isEmpty()) return emptyList()
  fun lead(t: Track) = t.leadArtist
  val week = music.filter { it.at in (now - 7 * day)..now }
  val lastWeek = music.filter { it.at in (now - 14 * day) until (now - 7 * day) }
  val facts = mutableListOf<String>()
  if (week.isNotEmpty()) {
    facts += "Songs played in the last 7 days: ${week.size}" + if (lastWeek.isNotEmpty()) " (the 7 days before: ${lastWeek.size})" else ""
    week.groupingBy { lead(it.track) }.eachCount().filterKeys(String::isNotBlank).entries.sortedByDescending { it.value }.take(3).forEachIndexed { i, (artist, n) ->
      if (n >= 2) facts += (if (i == 0) "Most played artist this week" else "Also played a lot this week") + ": $artist, $n plays"
    }
    onRepeat(music, now)?.let { (t, n) -> facts += "On repeat this week: \"${t.title}\" by ${t.artist}, $n plays" }
    val minutes = (week.sumOf { it.minutesMs } / 60_000).toInt()
    if (minutes >= 30) facts += "Minutes listened in the last 7 days: $minutes"
    val byDay = week.filter { it.dayKnown }.groupingBy { java.time.Instant.ofEpochMilli(it.at).atZone(zone).dayOfWeek }.eachCount()
    byDay.maxByOrNull { it.value }?.takeIf { it.value >= 5 && byDay.size >= 3 }?.let { (d, n) ->
      facts += "Busiest day this week: ${d.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)}, $n songs"
    }
    val byHour = week.filter { it.hourKnown }.groupingBy { java.time.Instant.ofEpochMilli(it.at).atZone(zone).hour }.eachCount()
    byHour.maxByOrNull { it.value }?.takeIf { it.value >= 4 }?.let { (h, _) ->
      val label = when (h) { 0 -> "midnight"; 12 -> "noon"; else -> "${(h + 11) % 12 + 1} ${if (h < 12) "am" else "pm"}" }
      facts += "The hour they play the most music this week: around $label"
    }
    val before = music.filter { it.at < now - 7 * day }.mapTo(HashSet()) { lead(it.track) }
    if (before.isNotEmpty()) {
      val fresh = week.map { lead(it.track) }.distinct().filter { it.isNotBlank() && it !in before }
      if (fresh.isNotEmpty()) facts += "Artists new to them this week: ${fresh.size} (for example ${fresh.take(2).joinToString(" and ")})"
    }
  }
  val part = DayPart.of(hourOf(now, zone))
  val hour = songsFor(part, music, zone)
  hour.groupingBy { lead(it) }.eachCount().filterKeys(String::isNotBlank).maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.let { (artist, _) ->
    facts += "What they usually play in the ${part.name.lowercase().replace("late", "late night")}: $artist"
  }
  val days = music.map { java.time.Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.toSet()
  var streak = 0
  var d = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  if (d !in days) d = d.minusDays(1)
  while (d in days) {
    streak++
    d = d.minusDays(1)
  }
  if (streak >= 3) facts += "Days in a row they've listened: $streak"
  music.maxByOrNull { it.at }?.let { facts += "Last song they played: \"${it.track.title}\" by ${it.track.artist}" }
  return facts
}

/** A week of listening, in numbers, for Home's "Your week". */
data class WeekStats(
  val plays: Int,
  val playsBefore: Int,
  val minutes: Int,
  val streak: Int,
  val topArtist: Pair<String, Int>?,
  val topArtistSongs: List<Track>,
  val onRepeat: Pair<Track, Int>?,
  val newArtists: List<String>,
  /** Plays per day, oldest first, for the last 7 days (today last). */
  val perDay: List<Int>,
)

fun weekStats(listens: List<Listen>, now: Long, zone: ZoneId): WeekStats? {
  val day = 24L * 60 * 60 * 1000
  val music = listens.filter { it.track.isPlayableMusic && !it.skipped }
  val week = music.filter { it.at in (now - 7 * day)..now }
  if (week.size < 3) return null
  fun lead(t: Track) = t.leadArtist
  val top = week.groupingBy { lead(it.track) }.eachCount().filterKeys(String::isNotBlank).maxByOrNull { it.value }?.toPair()
  val before = music.filter { it.at < now - 7 * day }.mapTo(HashSet()) { lead(it.track) }
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val days = music.map { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
  val dayCounts = days.groupingBy { it }.eachCount()
  var streak = 0
  var d = if (today in dayCounts) today else today.minusDays(1)
  while (d in dayCounts) {
    streak++
    d = d.minusDays(1)
  }
  return WeekStats(
    plays = week.size,
    playsBefore = music.count { it.at in (now - 14 * day) until (now - 7 * day) },
    minutes = (week.sumOf { it.minutesMs } / 60_000).toInt(),
    streak = streak,
    topArtist = top,
    topArtistSongs = top?.let { (name, _) -> week.filter { lead(it.track) == name }.map { it.track }.distinctBy { it.key } }.orEmpty(),
    onRepeat = onRepeat(music, now),
    newArtists = if (before.isEmpty()) emptyList() else week.map { lead(it.track) }.distinct().filter { it.isNotBlank() && it !in before },
    perDay = (6 downTo 0).map { dayCounts[today.minusDays(it.toLong())] ?: 0 },
  )
}

/**
 * A calendar week of listening (Monday to Sunday) for Home's "Rediscover your week". On Monday and
 * Tuesday it's last week, closed (if it has enough in it); the rest of the week, this week so far.
 */
data class WeekRecap(
  /** The Monday the week starts on. */
  val start: java.time.LocalDate,
  /** True once the week is over (last week's recap). */
  val closed: Boolean,
  val plays: Int,
  /** The week's most played artists, most first, with their plays. */
  val topArtists: List<Pair<String, Int>>,
  /** Each top artist's songs from the week, keyed by name. */
  val artistSongs: Map<String, List<Track>>,
  /** The week's songs by plays, most first; the first few are its "on repeat". */
  val songs: List<Pair<Track, Int>>,
)

private fun leadArtist(t: Track) = leadArtistOf(t)

fun weekRecap(listens: List<Listen>, now: Long, zone: ZoneId): WeekRecap? {
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val thisMonday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
  val early = today.dayOfWeek == java.time.DayOfWeek.MONDAY || today.dayOfWeek == java.time.DayOfWeek.TUESDAY
  // Too little last week (or no log yet): this week so far instead.
  return (if (early) recapOf(listens, now, zone, thisMonday.minusWeeks(1), closed = true) else null)
    ?: recapOf(listens, now, zone, thisMonday, closed = false)
}

private fun recapOf(listens: List<Listen>, now: Long, zone: ZoneId, start: java.time.LocalDate, closed: Boolean): WeekRecap? {
  val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
  val until = start.plusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
  val week = listens.filter { it.track.isPlayableMusic && !it.skipped && it.at in from until minOf(until, now + 1) }
  if (week.size < 3) return null
  val byArtist = week.groupBy { leadArtist(it.track) }.filterKeys(String::isNotBlank)
  val top = byArtist.mapValues { it.value.size }.entries.sortedByDescending { it.value }.take(3).map { it.toPair() }
  return WeekRecap(
    start = start,
    closed = closed,
    plays = week.size,
    topArtists = top,
    artistSongs = top.associate { (name, _) -> name to byArtist.getValue(name).map { it.track }.distinctBy { it.key } },
    songs = week.groupBy { it.track.key }.values.map { it.first().track to it.size }.sortedByDescending { it.second },
  )
}
