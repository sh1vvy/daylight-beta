// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** The stretch of time a Replay covers. */
enum class ReplaySpan { WEEK, MONTH, YEAR }

data class RankedSong(val track: Track, val plays: Int, val minutes: Int)

data class RankedArtist(val name: String, val plays: Int, val minutes: Int, val songs: List<Track>)

data class RankedAlbum(val id: String, val title: String, val artist: String, val artwork: String?, val plays: Int)

/**
 * A period of listening in numbers. Everything is counted from real plays (a skip, see
 * [Listen.skipped], isn't one); anything the log can't show is null or empty, never estimated.
 */
data class Replay(
  val span: ReplaySpan,
  /** First day of the period. */
  val start: LocalDate,
  /** The day after it ends. */
  val end: LocalDate,
  /** True once the period is over. */
  val closed: Boolean,
  val plays: Int,
  val skips: Int,
  val minutes: Int,
  /** The same span just before, when the log reaches back that far. */
  val minutesBefore: Int?,
  val songs: List<RankedSong>,
  val artists: List<RankedArtist>,
  val albums: List<RankedAlbum>,
  /** Minutes on each day of the period, up to today. */
  val days: List<Pair<LocalDate, Int>>,
  /** Minutes in each hour of the day, 0–23. */
  val clock: List<Int>,
  /**
   * The ridgeline: one row per day (per week, Monday first, for a year), oldest first, each the
   * minutes heard in every half hour of the day ([RIDGE_SLOTS] of them). A play counts from when it
   * started for as long as it was heard.
   */
  val ridges: List<List<Float>>,
  /** Minutes on each weekday, Monday first. */
  val weekdays: List<Int>,
  /** Days with at least one play, and the longest run of them in a row. */
  val activeDays: Int,
  val longestStreak: Int,
  /** Artists first heard in this period (only when the log reaches back before it). */
  val newArtists: List<String>?,
  /** Distinct songs and artists played. */
  val distinctSongs: Int,
  val distinctArtists: Int,
)

private val versionNote = Regex("""\s*[(\[](?:from|feat\.?|ft\.?|with|featuring|official|lyric|audio|visuali[sz]er)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

private val edition = Regex("""\s*[(\[][^)\]]*\b(?:deluxe|edition|expanded|remaster(?:ed)?|anniversary)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

internal fun songIdentity(t: Track) = t.songKey

internal fun songIdentity(title: String, artist: String) = SearchMatcher.normalize(title.replace(versionNote, "")) + "|" + SearchMatcher.normalize(leadArtistOf(artist))

internal fun leadArtistOf(t: Track) = t.leadArtist

internal fun leadArtistOf(artist: String) = artist.split(Regex("""\s*(?:,|&| x | feat\.? | ft\.? )\s*""")).first().trim()

/** The period [span] that contains [day], [back] periods earlier. */
fun replayPeriod(span: ReplaySpan, day: LocalDate, back: Int = 0): Pair<LocalDate, LocalDate> =
  when (span) {
    ReplaySpan.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(back.toLong()).let { it to it.plusWeeks(1) }
    ReplaySpan.MONTH -> day.withDayOfMonth(1).minusMonths(back.toLong()).let { it to it.plusMonths(1) }
    ReplaySpan.YEAR -> day.withDayOfYear(1).minusYears(back.toLong()).let { it to it.plusYears(1) }
  }

/**
 * Whether a listen can be placed in a period of [span]: one known only to its month is in a month
 * and a year, never in a particular week.
 */
private fun Listen.fits(span: ReplaySpan) =
  when (span) {
    ReplaySpan.WEEK -> precision <= TimePrecision.WEEK
    ReplaySpan.MONTH -> precision <= TimePrecision.MONTH
    ReplaySpan.YEAR -> true
  }

/** Half hours in a day: the ridgeline's resolution. */
const val RIDGE_SLOTS = 48

/** The fewest real plays a period needs before Replay says anything about it. */
const val REPLAY_MINIMUM_PLAYS = 5

fun replay(listens: List<Listen>, span: ReplaySpan, now: Long, zone: ZoneId, back: Int = 0): Replay? {
  fun dateOf(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
  fun millisOf(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
  val today = dateOf(now)
  val (start, end) = replayPeriod(span, today, back)
  val from = millisOf(start)
  val until = minOf(millisOf(end), now + 1)
  val music = listens.filter { it.track.isListening }
  val inPeriod = music.filter { it.at in from until until && it.fits(span) }
  val plays = inPeriod.filterNot { it.skipped }
  if (plays.size < REPLAY_MINIMUM_PLAYS) return null
  fun minutes(of: List<Listen>) = (of.sumOf { it.minutesMs } / 60_000).toInt()

  val earliest = music.minOfOrNull { it.at } ?: now
  val (beforeStart, _) = replayPeriod(span, today, back + 1)
  val minutesBefore =
    if (!dateOf(earliest).isAfter(beforeStart)) minutes(music.filter { !it.skipped && it.at in millisOf(beforeStart) until from }) else null

  // One song, whichever upload or version of it played: same title (notes like "(from …)" aside) by the same lead artist.
  val bySong = plays.groupBy { songIdentity(it.track) }.values
  val songs =
    bySong
      .map { of -> RankedSong(of.groupingBy { it.track.key }.eachCount().maxBy { it.value }.key.let { k -> of.first { it.track.key == k }.track }, of.size, minutes(of)) }
      .sortedWith(compareByDescending<RankedSong> { it.plays }.thenByDescending { it.minutes })
  val artists =
    plays
      .groupBy { leadArtistOf(it.track) }
      .filterKeys(String::isNotBlank)
      .map { (name, of) ->
        RankedArtist(name, of.size, minutes(of), of.groupBy { songIdentity(it.track) }.values.sortedByDescending { it.size }.map { it.first().track })
      }
      .sortedWith(compareByDescending<RankedArtist> { it.plays }.thenByDescending { it.minutes })
  val albums =
    plays
      .filter { it.track.albumId != null && !it.track.albumTitle.isNullOrBlank() }
      // One album, whichever edition played (standard, deluxe…): same title by the same lead artist.
      .groupBy { SearchMatcher.normalize(it.track.albumTitle!!.replace(versionNote, "").replace(edition, "")) + "|" + SearchMatcher.normalize(leadArtistOf(it.track)) }
      .map { (_, of) -> of.first().track.let { RankedAlbum(it.albumId!!, it.albumTitle!!.replace(versionNote, "").trim(), leadArtistOf(it), it.artwork, of.size) } }
      .filter { it.plays >= 2 }
      .sortedByDescending { it.plays }

  // Each play's local time, worked out once.
  val local = LocalClock(zone)
  // Days, weekdays and streaks only from plays whose day is known; the clock and the ridgeline only
  // from plays whose hour is (history that says "this week" has neither).
  val dated = plays.filter { it.dayKnown }
  val days = dated.map { local.day(it.at) }
  val perDay = dated.indices.groupBy { days[it] }.mapValues { (_, i) -> minutes(i.map(dated::get)).coerceAtLeast(1) }
  val last = minOf(end.minusDays(1), today)
  val daily = generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.map { it to (perDay[it] ?: 0) }.toList()
  var longest = 0
  var run = 0
  daily.forEach { (_, m) ->
    run = if (m > 0) run + 1 else 0
    longest = maxOf(longest, run)
  }
  val clock = MutableList(24) { 0 }
  val weekdays = MutableList(7) { 0 }
  dated.forEachIndexed { i, it -> weekdays[days[i].dayOfWeek.value - 1] += (it.minutesMs / 60_000).toInt() }
  val timed = plays.filter { it.hourKnown }
  val minuteOf = IntArray(timed.size) { local.minuteOfDay(timed[it].at) }
  timed.forEachIndexed { i, it -> clock[minuteOf[i] / 60] += (it.minutesMs / 60_000).toInt() }
  // The ridgeline: each play's minutes laid along the half hours it played through.
  val rowOf: (LocalDate) -> Int =
    if (span == ReplaySpan.YEAR) { d -> (java.time.temporal.ChronoUnit.DAYS.between(start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), d) / 7).toInt() }
    else { d -> java.time.temporal.ChronoUnit.DAYS.between(start, d).toInt() }
  val rowCount = if (span == ReplaySpan.YEAR) rowOf(last) + 1 else daily.size
  val ridges = List(rowCount) { FloatArray(RIDGE_SLOTS) }
  timed.forEachIndexed { i, it ->
    var row = rowOf(local.day(it.at))
    var slot = minuteOf[i] / 30
    var left = it.minutesMs / 60_000f
    var into = (minuteOf[i] % 30).toFloat()
    while (left > 0f && row in ridges.indices) {
      val here = minOf(left, 30f - into)
      ridges[row][slot] += here
      left -= here
      into = 0f
      if (++slot == RIDGE_SLOTS) {
        slot = 0
        row++
      }
    }
  }
  val heardBefore = music.filter { it.at < from && !it.skipped }.mapTo(HashSet()) { leadArtistOf(it.track) }
  val newArtists = if (heardBefore.isEmpty()) null else artists.map { it.name }.filter { it !in heardBefore }

  return Replay(
    span = span,
    start = start,
    end = end,
    closed = millisOf(end) <= now,
    plays = plays.size,
    skips = inPeriod.size - plays.size,
    minutes = minutes(plays),
    minutesBefore = minutesBefore,
    songs = songs,
    artists = artists,
    albums = albums,
    days = daily,
    clock = clock,
    ridges = ridges.map { it.toList() },
    weekdays = weekdays,
    activeDays = perDay.size,
    longestStreak = longest,
    newArtists = newArtists,
    distinctSongs = songs.size,
    distinctArtists = artists.size,
  )
}

/** The periods of [span] that have a Replay, newest first, as how many periods back each is. */
fun replayPeriods(listens: List<Listen>, span: ReplaySpan, now: Long, zone: ZoneId, limit: Int = 12): List<Int> {
  val earliest = listens.minOfOrNull { it.at } ?: return emptyList()
  val first = Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate()
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  // Just a count of real plays in each period: cheap enough to run on opening.
  fun millis(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
  return (0 until limit)
    .takeWhile { replayPeriod(span, today, it).second.isAfter(first) }
    .filter { back ->
      val (start, end) = replayPeriod(span, today, back)
      val from = millis(start)
      val until = minOf(millis(end), now + 1)
      listens.count { it.track.isListening && !it.skipped && it.at in from until until && it.fits(span) } >= REPLAY_MINIMUM_PLAYS
    }
}

/** How each artist's listens end: the share skipped, for artists with enough listens to say. */
fun skipRates(listens: List<Listen>, minimum: Int = 4): Map<String, Float> =
  listens
    .filter { it.track.isPlayableMusic && it.heardMs != null }
    .groupBy { leadArtistOf(it.track) }
    .filter { it.key.isNotBlank() && it.value.size >= minimum }
    .mapValues { (_, of) -> of.count { it.skipped }.toFloat() / of.size }

/** A genre's share of a period: plays by artists filed under it. */
data class RankedGenre(val name: String, val plays: Int, val share: Float)

/**
 * Top genres from each artist's genre ([genreOf] by artist name; null or blank when unknown). Only
 * when the known genres cover at least 40% of the plays and there are two or more; otherwise empty,
 * rather than a chart built on guesses. Shares are of the plays whose genre is known.
 */
fun topGenres(r: Replay, genreOf: (String) -> String?, limit: Int = 5): List<RankedGenre> {
  val known = r.artists.mapNotNull { a -> genreOf(a.name)?.takeIf(String::isNotBlank)?.let { it to a.plays } }
  val covered = known.sumOf { it.second }
  if (covered * 5 < r.plays * 2) return emptyList()
  val ranked = known.groupBy({ it.first }, { it.second }).map { (g, p) -> g to p.sum() }.sortedByDescending { it.second }
  if (ranked.size < 2) return emptyList()
  return ranked.take(limit).map { (g, p) -> RankedGenre(g, p, p.toFloat() / covered) }
}
