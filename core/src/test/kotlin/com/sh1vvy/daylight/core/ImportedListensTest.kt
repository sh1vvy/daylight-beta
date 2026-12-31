// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

/** History brought in without real times (YouTube Music's "This week") counts, but never says when. */
class ImportedListensTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String, artist: String = "A") = Track("youtube", id, "Song $id", artist, durationMs = 180_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun at(month: Int, day: Int, hour: Int) = LocalDateTime.of(2026, month, day, hour, 15).atZone(zone).toInstant().toEpochMilli()

  private fun imported(id: String, at: Long, precision: TimePrecision) = Listen(song(id), at, outside = true, precision = precision)

  @Test
  fun importedPlaysCountInReplayButNotOnItsClockOrDays() {
    val now = at(10, 23, 20) // Friday
    val listens = List(5) { imported("w$it", at(10, 20, 3), TimePrecision.WEEK) } + listOf(Listen(song("own"), at(10, 22, 9), 180_000))
    val week = assertNotNull(replay(listens, ReplaySpan.WEEK, now, zone))
    assertEquals(6, week.plays)
    // Only the play made here has an hour and a day.
    assertEquals(3, week.clock.sum())
    assertEquals(3, week.clock[9])
    assertEquals(1, week.activeDays)
    assertEquals(3, week.weekdays.sum())
    assertEquals(3f, week.ridges.flatten().sum(), 0.01f)
  }

  @Test
  fun aPlayKnownOnlyToItsMonthIsInTheMonthButNoWeek() {
    val now = at(10, 23, 20)
    val listens = List(5) { imported("m$it", at(10, 21, 12), TimePrecision.MONTH) }
    assertNull(replay(listens, ReplaySpan.WEEK, now, zone))
    assertEquals(5, assertNotNull(replay(listens, ReplaySpan.MONTH, now, zone)).plays)
    assertEquals(listOf(0), replayPeriods(listens, ReplaySpan.MONTH, now, zone))
    assertTrue(replayPeriods(listens, ReplaySpan.WEEK, now, zone).isEmpty())
  }

  @Test
  fun theHourSongsIgnorePlaysWithoutARealTime() {
    val now = at(10, 23, 21)
    // Imported at "9 pm" by spreading, on many days: none of it is a real 9 pm.
    val listens = (10..20).map { d -> imported("x", at(10, d, 21), TimePrecision.DAY) }
    assertTrue(songsFor(DayPart.EVENING, listens, zone).isEmpty())
    assertEquals(0, listeningDays(listens, zone))
    assertTrue(songsForNow(listens, now, zone).isEmpty())
  }
}
