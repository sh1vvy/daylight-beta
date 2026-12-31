// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class AirLogTest {
  private fun song(entry: String, at: Long) = AirSong(entry, "youtube:$entry", "Song $entry", "Artist", null, at)

  @Test
  fun aSongIsLoggedOnceWhenItBegins() {
    val log = AirLog("host", 1_000).aired(song("a", 1_000))
    assertSame(log, log.aired(song("a", 1_500)))
    assertEquals(listOf("a", "b"), log.aired(song("b", 2_000)).songs.map { it.entry })
  }

  @Test
  fun theLogKeepsOnlyTheLatestSongs() {
    val log = (0 until AirLog.MAX_SONGS + 5).fold(AirLog("host", 0)) { l, i -> l.aired(song("$i", i.toLong())) }
    assertEquals(AirLog.MAX_SONGS, log.songs.size)
    assertEquals("5", log.songs.first().entry)
  }

  @Test
  fun itComesBackAsItWasSaved() {
    val log = AirLog("pop", 42).aired(song("a", 50)).aired(song("b", 60).copy(artwork = "https://example.com/b.jpg"))
    assertEquals(log, AirLog.decode(log.encode()))
    assertNull(AirLog.decode(""))
    assertNull(AirLog.decode("not json"))
  }

  @Test
  fun nothingFromBeforeYouTunedInSurvives() {
    val saved = AirLog("pop", 100, listOf(song("old", 40), song("new", 120))).encode()
    assertEquals(listOf("new"), AirLog.decode(saved)?.songs?.map { it.entry })
  }
}
