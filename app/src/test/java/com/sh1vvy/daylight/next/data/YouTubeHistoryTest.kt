// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.HistorySection
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeHistoryTest {
  private val zone = ZoneId.of("Asia/Kolkata")
  // A Thursday evening.
  private val now = ZonedDateTime.of(2026, 12, 10, 21, 15, 0, 0, zone)

  private fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

  private fun song(id: String) = Track("youtube", id.padEnd(11, 'x'), "Song $id", "Artist", durationMs = 200_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  @Test
  fun headingsBecomeTheirStretchesOfTime() {
    val today = YouTubeHistory.stretch("Today", now)!!
    assertEquals(ms(LocalDate.of(2026, 12, 10)), today.from)
    assertEquals(PlayOrigin.YOUTUBE_DAY, today.origin)
    assertTrue(today.until > now.toInstant().toEpochMilli())
    assertEquals(ms(LocalDate.of(2026, 12, 9)) to ms(LocalDate.of(2026, 12, 10)), YouTubeHistory.stretch("Yesterday", now)!!.let { it.from to it.until })
    // Monday to the day before yesterday.
    val week = YouTubeHistory.stretch("This week", now)!!
    assertEquals(ms(LocalDate.of(2026, 12, 7)) to ms(LocalDate.of(2026, 12, 9)), week.from to week.until)
    assertEquals(PlayOrigin.YOUTUBE_WEEK, week.origin)
    assertEquals(ms(LocalDate.of(2026, 11, 30)) to ms(LocalDate.of(2026, 12, 7)), YouTubeHistory.stretch("Last week", now)!!.let { it.from to it.until })
    val november = YouTubeHistory.stretch("November 2026", now)!!
    assertEquals(ms(LocalDate.of(2026, 11, 1)) to ms(LocalDate.of(2026, 12, 1)), november.from to november.until)
    assertEquals(PlayOrigin.YOUTUBE_MONTH, november.origin)
    // A month without a year that's still to come this year is last year's.
    assertEquals(ms(LocalDate.of(2025, 12, 1)), YouTubeHistory.stretch("December", now.withMonth(6))!!.from)
    assertNull(YouTubeHistory.stretch("Recommended", now))
  }

  @Test
  fun earlyInTheWeekThisWeekIsTheDaysBeforeYesterday() {
    val tuesday = ZonedDateTime.of(2026, 12, 8, 10, 0, 0, 0, zone)
    val week = YouTubeHistory.stretch("This week", tuesday)!!
    assertTrue(week.from < week.until)
    assertEquals(ms(LocalDate.of(2026, 12, 7)), week.until)
  }

  @Test
  fun songsAreSpreadInsideTheirSectionNewestLatestAndNeverOnItsEdges() {
    val plays = YouTubeHistory.plays(listOf(HistorySection("Yesterday", listOf(song("a"), song("b"), song("c")))), now)
    val day = YouTubeHistory.stretch("Yesterday", now)!!
    assertEquals(listOf("a", "b", "c"), plays.map { it.track.title.removePrefix("Song ") })
    assertTrue(plays.zipWithNext().all { (newer, older) -> newer.at > older.at })
    assertTrue(plays.all { it.at > day.from && it.at < day.until && it.from == day.from && it.until == day.until })
  }

  @Test
  fun sectionsNeverOverlapAndUnknownHeadingsAreLeftOut() {
    val plays =
      YouTubeHistory.plays(
        listOf(
          HistorySection("This week", listOf(song("a"))),
          HistorySection("Podcasts", listOf(song("p"))),
          // This month reaches up to now; it's cut where "This week" begins.
          HistorySection("December 2026", listOf(song("b"))),
          HistorySection("November 2026", listOf(song("c"))),
        ),
        now,
      )
    assertEquals(listOf("a", "b", "c"), plays.map { it.track.title.removePrefix("Song ") })
    val december = plays[1]
    assertEquals(ms(LocalDate.of(2026, 12, 1)) to ms(LocalDate.of(2026, 12, 7)), december.from to december.until)
    assertEquals(PlayOrigin.YOUTUBE_MONTH, december.origin)
  }

  @Test
  fun pagesJoinIntoSectionsWhenOneCarriesOn() {
    val joined =
      YouTubeHistory.join(
        listOf(
          listOf(HistorySection("Today", listOf(song("a"))), HistorySection("November 2026", listOf(song("b")))),
          listOf(HistorySection(null, listOf(song("c"), song("b"))), HistorySection("October 2026", listOf(song("d")))),
        )
      )
    assertEquals(listOf("Today", "November 2026", "October 2026"), joined.map { it.title })
    assertEquals(2, joined[1].tracks.size)
  }

  @Test
  fun aLaterRunStopsAtWhatTheLastOneBroughtIn() {
    // The last run finished on Monday: what's in sections wholly before Monday was brought in then.
    val seen = YouTubeHistory.seenBefore(ZonedDateTime.of(2026, 12, 7, 23, 0, 0, 0, zone).toInstant().toEpochMilli(), zone)
    val sections =
      listOf(
        HistorySection("Today", listOf(song("a"))),
        HistorySection("This week", listOf(song("b"))),
        HistorySection("Last week", listOf(song("c"))),
        HistorySection("November 2026", listOf(song("d"))),
      )
    assertTrue(YouTubeHistory.reachedSeen(sections, now, seen))
    assertEquals(listOf("a", "b"), YouTubeHistory.plays(sections, now, seen).map { it.track.title.removePrefix("Song ") })
    // Before any run has finished, everything is read.
    assertEquals(4, YouTubeHistory.plays(sections, now, null).size)
  }

  @Test
  fun eachOriginSaysHowMuchOfItsTimeIsReal() {
    assertEquals(com.sh1vvy.daylight.core.TimePrecision.EXACT, PlayOrigin.precision(null))
    assertEquals(com.sh1vvy.daylight.core.TimePrecision.DAY, PlayOrigin.precision(PlayOrigin.YOUTUBE_DAY))
    assertEquals(com.sh1vvy.daylight.core.TimePrecision.WEEK, PlayOrigin.precision(PlayOrigin.YOUTUBE_WEEK))
    assertEquals(com.sh1vvy.daylight.core.TimePrecision.MONTH, PlayOrigin.precision(PlayOrigin.YOUTUBE_MONTH))
  }
}
