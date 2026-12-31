// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class ReplayTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String, artist: String, album: String? = null) =
    Track("youtube", id, "Song $id", artist, durationMs = 180_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO, albumId = album, albumTitle = album?.let { "Album $it" })

  private fun at(month: Int, day: Int, hour: Int) = LocalDateTime.of(2026, month, day, hour, 15).atZone(zone).toInstant().toEpochMilli()

  @Test
  fun skipsAreUnderThirtySecondsAndUnderHalfTheSong() {
    assertTrue(Listen(song("a", "A"), 0, 10_000).skipped)
    assertFalse(Listen(song("a", "A"), 0, 31_000).skipped)
    assertFalse(Listen(song("a", "A"), 0, null).skipped)
    // A 40-second interlude heard for 25 s is more than half of it: a play.
    assertFalse(Listen(song("a", "A").copy(durationMs = 40_000), 0, 25_000).skipped)
  }

  @Test
  fun aWeekCountsRealPlaysAndMinutesHeard() {
    val now = at(10, 21, 20) // Wednesday
    val listens =
      List(3) { Listen(song("t1", "Taylor Swift", "x"), at(10, 19, 9 + it), 180_000) } +
        listOf(
          Listen(song("t2", "Taylor Swift", "x"), at(10, 20, 22), 60_000),
          Listen(song("s1", "SZA"), at(10, 21, 9), 120_000),
          Listen(song("s1", "SZA"), at(10, 21, 10), 5_000),
          Listen(song("o1", "Olivia Dean"), at(10, 12, 9), 180_000),
        )
    val week = assertNotNull(replay(listens, ReplaySpan.WEEK, now, zone))
    assertEquals(LocalDate.of(2026, 10, 19), week.start)
    assertFalse(week.closed)
    assertEquals(5, week.plays)
    assertEquals(1, week.skips)
    assertEquals(12, week.minutes) // 9 + 1 + 2
    assertEquals(3, week.minutesBefore)
    assertEquals("Taylor Swift", week.artists.first().name)
    assertEquals("t1", week.songs.first().track.sourceId)
    assertEquals(listOf("x"), week.albums.map { it.id })
    assertEquals(3, week.days.size) // Monday to today
    assertEquals(3, week.longestStreak)
    assertEquals(listOf("Taylor Swift", "SZA"), week.newArtists)
    assertEquals(listOf(5, 3, 3), week.clock.subList(9, 12)) // 9 am: Taylor 3 min + SZA 2 min
    assertEquals(1, week.clock[22])
    assertEquals(listOf(9, 1, 2, 0, 0, 0, 0), week.weekdays)
    // Ridgeline: Monday to today, each 48 half hours. Taylor's 9:15 play (3 min) sits in the 9:00 slot.
    assertEquals(3, week.ridges.size)
    assertEquals(48, week.ridges[0].size)
    assertEquals(3f, week.ridges[0][18], .01f)
    assertEquals(9f, week.ridges[0].sum(), .01f)
  }

  @Test
  fun tooLittleIsNoReplayAndTheLogLimitsWhatCanBeCompared() {
    val now = at(10, 21, 20)
    assertNull(replay(List(4) { Listen(song("a", "A"), at(10, 20, it)) }, ReplaySpan.WEEK, now, zone))
    val five = List(5) { Listen(song("a", "A"), at(10, 20, it)) }
    val week = assertNotNull(replay(five, ReplaySpan.WEEK, now, zone))
    assertNull(week.minutesBefore)
    assertNull(week.newArtists)
    assertEquals(listOf(0), replayPeriods(five, ReplaySpan.WEEK, now, zone))
    assertEquals(listOf(0), replayPeriods(five, ReplaySpan.YEAR, now, zone))
  }

  @Test
  fun skipRatesNeedEnoughMeasuredListens() {
    val listens = List(3) { Listen(song("a", "A"), 0L, 5_000) } + Listen(song("a", "A"), 0L, 100_000) + Listen(song("b", "B"), 0L, 5_000)
    assertEquals(mapOf("A" to 0.75f), skipRates(listens))
  }

  @Test
  fun genresOnlyWhenMostPlaysAreKnown() {
    val now = at(10, 21, 20)
    val listens = List(4) { Listen(song("a$it", "A"), at(10, 20, it)) } + List(3) { Listen(song("b$it", "B"), at(10, 20, 6 + it)) } + Listen(song("c", "C"), at(10, 20, 12))
    val week = assertNotNull(replay(listens, ReplaySpan.WEEK, now, zone))
    val genres = topGenres(week, mapOf("A" to "Pop", "B" to "Hip-Hop/Rap")::get)
    assertEquals(listOf("Pop", "Hip-Hop/Rap"), genres.map { it.name })
    assertEquals(4f / 7, genres.first().share, .001f)
    assertTrue(topGenres(week, mapOf("C" to "Rock")::get).isEmpty())
  }

  @Test
  fun versionsOfOneSongCountAsOne() {
    val now = at(10, 21, 20)
    fun v(id: String, title: String) = Track("youtube", id, title, "The Weeknd", durationMs = 180_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val listens = listOf(v("a", "Hurry Up Tomorrow"), v("b", "Hurry Up Tomorrow"), v("b", "Hurry Up Tomorrow"), v("c", "Hurry Up Tomorrow (Official Audio)"), v("d", "Timeless")).mapIndexed { i, t -> Listen(t, at(10, 20, i)) }
    val week = assertNotNull(replay(listens, ReplaySpan.WEEK, now, zone))
    assertEquals(listOf(4, 1), week.songs.map { it.plays })
    assertEquals("b", week.songs.first().track.sourceId) // the version played most stands for it
  }
}
