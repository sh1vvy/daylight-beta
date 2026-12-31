// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class PersonalTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String) = Track("youtube", id, id, "Artist $id", durationMs = 200_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 10, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

  @Test
  fun aNewLogUsesThePartOfTheDay() {
    val listens = listOf(Listen(song("a"), at(20, 7)), Listen(song("b"), at(20, 11)))
    assertEquals(listOf("b", "a"), songsForNow(listens, at(20, 8), zone).map { it.sourceId }) // both morning songs, the more recent first
  }

  @Test
  fun withDaysBehindItTheHourItselfAndSkipsDecide() {
    val now = at(21, 8) // Wednesday
    val listens =
      listOf(
        // Three days of mornings: "near" at 8, "far" at 11, "skip" skipped twice and played once.
        Listen(song("near"), at(18, 8)), Listen(song("near"), at(19, 8, 20)),
        Listen(song("far"), at(19, 11)), Listen(song("far"), at(20, 10, 50)),
        Listen(song("skip"), at(20, 8), 4_000), Listen(song("skip"), at(19, 8), 4_000), Listen(song("skip"), at(18, 8), 120_000),
        Listen(song("night"), at(20, 22)),
      )
    assertEquals(3, listeningDays(listens, zone))
    val picks = songsForNow(listens, now, zone).map { it.sourceId }
    assertEquals("near", picks.first())
    assertTrue("night" !in picks)
    assertTrue("skip" !in picks)
  }

  @Test
  fun tasteMovesWhatYouPlayUpOnceThereIsEnoughToSay() {
    val ids = listOf("habit:X", "release:1", "mix:2", "forgotten")
    val taken = mapOf("release" to Taken(10.0, 0.0), "forgotten" to Taken(10.0, 6.0))
    assertEquals(listOf("habit:X", "forgotten", "mix:2", "release:1"), rankByTaste(ids, taken, pinned = setOf("habit:X")))
    assertEquals(ids, rankByTaste(ids, mapOf("release" to Taken(3.0, 0.0))))
  }

  @Test
  fun anOrderFromOutsideIsChecked() {
    assertEquals(listOf("b", "a", "c"), applyOrder(listOf("a", "b", "c"), listOf("b", "zzz", "b", "a")))
  }
}
