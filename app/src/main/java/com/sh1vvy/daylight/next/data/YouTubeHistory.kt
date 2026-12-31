// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.HistorySection
import com.sh1vvy.daylight.core.Track
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * YouTube Music's listening history, made into plays for the log. It has no times: only sections
 * ("Today", "Yesterday", "This week", "Last week", "November 2026") with each song once per section.
 * So each song is one play (a floor: it may have played more), placed evenly inside its section's
 * stretch in the order YouTube lists it, and marked with how much of that time is real
 * ([PlayOrigin]) so nothing reads an hour, or a day, the history never gave.
 *
 * The parts here have no network or database, so they can be tested; [ExperienceRepository] runs it.
 */
internal object YouTubeHistory {
  /** A section's stretch of time (epoch millis, [from] inclusive, [until] exclusive) and what's known of it. */
  data class Stretch(val from: Long, val until: Long, val origin: Int)

  /** The stretch [title] stands for at [now]; null for a heading this doesn't know (then it's left out). */
  fun stretch(title: String, now: ZonedDateTime): Stretch? {
    val zone = now.zone
    val today = now.toLocalDate()
    fun at(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    // YouTube's week may start on Sunday or Monday; "This week" is what's left of it before
    // yesterday. Early in the week that's nothing, so it falls back to the five days before.
    val thisWeek = if (monday.isBefore(today.minusDays(1))) monday else today.minusDays(6)
    val text = title.trim()
    when (text.lowercase(Locale.ROOT)) {
      "today" -> return Stretch(at(today), now.toInstant().toEpochMilli() + 1, PlayOrigin.YOUTUBE_DAY)
      "yesterday" -> return Stretch(at(today.minusDays(1)), at(today), PlayOrigin.YOUTUBE_DAY)
      "this week" -> return Stretch(at(thisWeek), at(today.minusDays(1)), PlayOrigin.YOUTUBE_WEEK)
      "last week" -> return Stretch(at(thisWeek.minusWeeks(1)), at(thisWeek), PlayOrigin.YOUTUBE_WEEK)
      "last month" -> today.withDayOfMonth(1).minusMonths(1).let { return Stretch(at(it), at(it.plusMonths(1)), PlayOrigin.YOUTUBE_MONTH) }
    }
    // A weekday name: the last such day before yesterday.
    DayOfWeek.entries.firstOrNull { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).equals(text, ignoreCase = true) }?.let { day ->
      val date = today.minusDays(2).with(TemporalAdjusters.previousOrSame(day))
      return Stretch(at(date), at(date.plusDays(1)), PlayOrigin.YOUTUBE_DAY)
    }
    // "November 2026", or "November" for this year (a month still to come this year is last year's).
    val parts = text.split(Regex("\\s+"))
    val month = Month.entries.firstOrNull { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).equals(parts[0], ignoreCase = true) } ?: return null
    val year =
      when (parts.size) {
        1 -> if (month.value <= today.monthValue) today.year else today.year - 1
        2 -> parts[1].toIntOrNull() ?: return null
        else -> return null
      }
    val first = LocalDate.of(year, month, 1)
    return Stretch(at(first), minOf(at(first.plusMonths(1)), now.toInstant().toEpochMilli() + 1), PlayOrigin.YOUTUBE_MONTH)
  }

  /** Pages' sections as one list: a section without a title carries on the one before, and a heading repeated straight after is the same section. */
  fun join(pages: List<List<HistorySection>>): List<HistorySection> {
    val out = mutableListOf<HistorySection>()
    for (section in pages.flatten()) {
      val last = out.lastOrNull()
      if (last != null && (section.title == null || section.title.equals(last.title, ignoreCase = true)))
        out[out.lastIndex] = last.copy(tracks = (last.tracks + section.tracks).distinctBy(Track::key))
      else if (section.title != null) out += section
    }
    return out
  }

  /**
   * The plays to bring in from [sections] (newest first) at [now]. Each section's stretch ends where
   * the newer one before it began, so they never overlap ("This week" and "December 2026" do), and a
   * section whose heading isn't known is left out. Sections wholly before [seenBefore] were brought
   * in by an earlier run and are skipped.
   */
  fun plays(sections: List<HistorySection>, now: ZonedDateTime, seenBefore: Long? = null): List<ImportedPlay> {
    val out = mutableListOf<ImportedPlay>()
    var newer = Long.MAX_VALUE
    for (section in sections) {
      val stretch = stretch(section.title ?: continue, now) ?: continue
      var until = minOf(stretch.until, newer)
      if (until <= stretch.from) until = stretch.until
      newer = minOf(newer, stretch.from)
      if (seenBefore != null && until <= seenBefore) break
      out += spread(section.tracks, Stretch(stretch.from, until, stretch.origin))
    }
    return out
  }

  /** [tracks] (newest first) placed evenly inside [stretch], newest latest, none on its edges. */
  fun spread(tracks: List<Track>, stretch: Stretch): List<ImportedPlay> {
    val step = (stretch.until - stretch.from) / (tracks.size + 1)
    return tracks.mapIndexed { i, t -> ImportedPlay(t, stretch.until - (i + 1) * step, stretch.origin, stretch.from, stretch.until) }
  }

  /**
   * Where a later run can stop paging: once a section lies wholly before the day the last complete
   * run happened, everything older was brought in then. Null before any run has finished.
   */
  fun seenBefore(lastComplete: Long?, zone: ZoneId): Long? =
    lastComplete?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() }

  /** Whether [sections] already reach back past [seenBefore], so no more pages are needed. */
  fun reachedSeen(sections: List<HistorySection>, now: ZonedDateTime, seenBefore: Long?): Boolean =
    seenBefore != null && sections.any { s -> s.title?.let { stretch(it, now) }?.let { it.until <= seenBefore } == true }
}
