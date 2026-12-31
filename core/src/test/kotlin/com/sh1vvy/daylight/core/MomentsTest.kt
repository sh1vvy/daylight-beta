// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class MomentsTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String) = Track("youtube", id, id, "Artist $id", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 10, day, hour, 15).atZone(zone).toInstant().toEpochMilli()

  @Test
  fun partsOfTheDayCoverEveryHourOnce() {
    (0..23).forEach { h -> assertEquals(1, DayPart.entries.count { h in it.hours }, "hour $h") }
    assertEquals(DayPart.LATE, DayPart.of(2))
    assertEquals(DayPart.EVENING, DayPart.of(21))
  }

  @Test
  fun eveningSongsAreTheOnesYouPlayInTheEveningMostOftenFirst() {
    val listens =
      listOf(
        Listen(song("a"), at(10, 21)),
        Listen(song("b"), at(11, 22)),
        Listen(song("b"), at(12, 20)),
        Listen(song("c"), at(12, 9)),
        Listen(song("d"), at(13, 1)),
      )
    assertEquals(listOf("b", "a"), songsFor(DayPart.EVENING, listens, zone).map { it.sourceId })
    assertEquals(listOf("c"), songsFor(DayPart.MORNING, listens, zone).map { it.sourceId })
    assertEquals(listOf("d"), songsFor(DayPart.LATE, listens, zone).map { it.sourceId })
  }

  @Test
  fun onRepeatNeedsThreePlaysThisWeek() {
    val now = at(18, 12)
    val listens = listOf(Listen(song("x"), at(17, 9)), Listen(song("x"), at(16, 9)), Listen(song("y"), at(15, 9)), Listen(song("x"), at(3, 9)))
    assertNull(onRepeat(listens, now))
    val more = listens + Listen(song("x"), at(18, 8))
    assertEquals("x" to 3, onRepeat(more, now)?.let { it.first.sourceId to it.second })
  }

  @Test
  fun factsCarryTheirExactNumbersAndOnlyWhatTheLogShows() {
    fun by(id: String, artist: String) = Track("youtube", id, "Song $id", artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val now = at(18, 12)
    val listens =
      List(4) { Listen(by("t$it", "Taylor Swift"), at(17 - it % 2, 9)) } +
        listOf(Listen(by("s1", "SZA"), at(16, 9)), Listen(by("s2", "SZA"), at(15, 9)), Listen(by("o1", "Olivia Dean"), at(5, 9)))
    val facts = listeningFacts(listens, now, zone)
    assertTrue(facts.contains("Most played artist this week: Taylor Swift, 4 plays"), facts.toString())
    assertTrue(facts.any { it.startsWith("Songs played in the last 7 days: 6") })
    assertTrue(facts.any { it.startsWith("Artists new to them this week: 2") })
    assertTrue(facts.none { it.contains("Olivia Dean, ") })
    assertTrue(listeningFacts(emptyList(), now, zone).isEmpty())
  }

  @Test
  fun weekStatsCountWhatThisWeekHeld() {
    fun by(id: String, artist: String) = Track("youtube", id, "Song $id", artist, durationMs = 180_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val now = at(18, 20)
    val listens = List(4) { Listen(by("t$it", "Taylor Swift"), at(18 - it, 9)) } + Listen(by("s", "SZA"), at(16, 21)) + Listen(by("o", "Olivia Dean"), at(2, 9))
    val stats = weekStats(listens, now, zone)!!
    assertEquals(5, stats.plays)
    assertEquals(15, stats.minutes)
    assertEquals(4, stats.streak)
    assertEquals("Taylor Swift" to 4, stats.topArtist)
    assertEquals(listOf("Taylor Swift", "SZA"), stats.newArtists)
    assertEquals(7, stats.perDay.size)
    assertEquals(1, stats.perDay.last())
    assertNull(weekStats(listens.take(2), now, zone))
  }

  @Test
  fun theRecapIsLastWeekOnMondayAndTuesdayAndThisWeekOtherwise() {
    // October 2026: the 12th is a Monday, the 18th a Sunday.
    val listens = listOf(Listen(song("a"), at(12, 1)), Listen(song("a"), at(14, 21)), Listen(song("b"), at(18, 9)), Listen(song("c"), at(19, 8)))
    val tuesday = weekRecap(listens, at(20, 12), zone)!!
    assertEquals(java.time.LocalDate.of(2026, 10, 12), tuesday.start)
    assertTrue(tuesday.closed)
    assertEquals(3, tuesday.plays)
    assertEquals("Artist a" to 2, tuesday.topArtists.first())
    assertEquals("a", tuesday.songs.first().first.sourceId)
    assertFalse(weekRecap(listens, at(18, 15), zone)!!.closed)
    // Wednesday: this week has only one song so far, too little to recap.
    assertNull(weekRecap(listens, at(21, 12), zone))
    // A Tuesday with nothing last week falls back to this week so far.
    val fresh = listOf(Listen(song("a"), at(19, 8)), Listen(song("b"), at(19, 9)), Listen(song("c"), at(20, 9)))
    val fallback = weekRecap(fresh, at(20, 12), zone)!!
    assertEquals(java.time.LocalDate.of(2026, 10, 19), fallback.start)
    assertFalse(fallback.closed)
  }
}
