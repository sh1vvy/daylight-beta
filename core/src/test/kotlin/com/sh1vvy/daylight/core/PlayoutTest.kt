// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class PlayoutTest {
  private val zone = ZoneId.of("Asia/Kolkata")
  private val min = 60_000L

  private fun song(id: String, minutes: Long = 3) = Track("youtube", id, id, "Artist $id", durationMs = minutes * min, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private val nine = LocalDateTime.of(2026, 10, 27, 21, 0).atZone(zone).toInstant().toEpochMilli()

  @Test
  fun aNewStationIsAlreadyMidProgrammeWhenFirstTuned() {
    assertEquals(nine, Playout.topOfHour(nine + 42 * min + 5_000, zone))
    val log = Playout.of("pop", listOf(song("a"), song("b"), song("c")), nine)
    // 4 minutes past: a has ended, b is one minute in.
    assertEquals(1 to min, log.at(nine + 4 * min))
    assertEquals(listOf("b", "c"), log.upcoming(nine + 4 * min, 3).map { it.track.sourceId })
    assertNull(log.at(nine - 1))
    assertNull(log.at(nine + 9 * min))
  }

  @Test
  fun songsOverlapByTheCrossfade() {
    val log = Playout.of("pop", listOf(song("a"), song("b")), nine, overlapMs = 6_000)
    assertEquals(nine + 3 * min - 6_000, log.slots[1].startsAt)
    assertEquals(1 to 0L, log.at(nine + 3 * min - 6_000))
  }

  @Test
  fun unknownLengthsTakeATypicalSong() {
    val log = Playout.of("pop", listOf(Track("youtube", "x", "x", "X")), nine)
    assertEquals(nine + Playout.TYPICAL_MS, log.until)
  }

  @Test
  fun itAsksForMoreWithAnHourLeftAndCarriesOnFromItsEnd() {
    val log = Playout.of("pop", List(10) { song("s$it", 6) }, nine)
    assertFalse(log.needsMore(nine))
    assertTrue(log.needsMore(nine + 1))
    val more = log.extended(listOf(song("t")))
    assertEquals(log.until, more.slots.last().startsAt)
  }

  @Test
  fun theLogFollowsTheSongsAsTheyReallyStart() {
    val log = Playout.of("pop", listOf(song("a"), song("b"), song("c")), nine)
    // b really started 20 s late and runs 4 minutes: c moves too, a doesn't.
    val real = log.retimed(1, nine + 3 * min + 20_000, length = 4 * min)
    assertEquals(nine, real.slots[0].startsAt)
    assertEquals(nine + 7 * min + 20_000, real.slots[2].startsAt)
    assertEquals(3 * min, real.slots[2].endsAt - real.slots[2].startsAt)
  }

  @Test
  fun aTurnedDownSongLeavesWhatsComingAndTheRestClosesUp() {
    val log = Playout.of("pop", listOf(song("a"), song("b"), song("c"), song("d")), nine)
    val now = nine + min
    val out = log.without(setOf("youtube:b", "youtube:a"), now)
    // a is on air and stays; b goes; c takes b's place.
    assertEquals(listOf("a", "c", "d"), out.slots.map { it.track.sourceId })
    assertEquals(nine + 3 * min, out.slots[1].startsAt)
    assertSame(log, log.without(setOf("youtube:zz"), now))
  }

  @Test
  fun itKeepsOnlyTheHoursAroundNow() {
    val log = Playout.of("pop", List(40) { song("s$it") }, nine)
    val later = nine + 90 * min
    val kept = log.trimmed(later)
    assertTrue(kept.slots.first().endsAt >= later - Playout.HOUR_MS)
    assertEquals(log.at(later)!!.let { log.slots[it.first] }, kept.slots[kept.at(later)!!.first])
  }
}
