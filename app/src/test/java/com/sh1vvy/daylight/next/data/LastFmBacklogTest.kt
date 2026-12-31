// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.json.JSONObject

class LastFmBacklogTest {
  private fun play(artist: String, title: String, at: Long) = LastFmPlay(artist, title, null, at, 200_000)

  private fun scrobble(artist: String, title: String, at: Long) = LastFmScrobble(artist, title, null, at, null, null)

  @Test
  fun aBacklogGoesInBatchesOfFifty() {
    val rows = (1L..123L).map { it to play("A", "t$it", it * 1000) }
    val batches = rows.chunked(LastFmBacklog.BATCH)
    assertEquals(listOf(50, 50, 23), batches.map { it.size })
    // Every play exactly once, oldest first.
    assertEquals(rows, batches.flatten())
  }

  @Test
  fun takenAndIgnoredPlaysAreMarkedAndTheDailyLimitWaits() {
    val o = LastFmBacklog.outcome(listOf(1, 2, 3, 4, 5), listOf(0, 3, 5, 1, -1))
    assertEquals(mapOf(1L to LastFmSent.TAKEN, 2L to LastFmSent.TOO_OLD, 4L to 11, 5L to LastFmSent.TAKEN), o.sent)
    assertEquals(2, o.taken)
    assertEquals(mapOf(3 to 1, 1 to 1), o.ignored)
    // Over the daily limit: left unmarked, to go again later.
    assertTrue(o.dailyLimit)
    assertFalse(3L in o.sent)
  }

  @Test
  fun playsAlreadyOnLastFmAreNotSentAgain() {
    val t = 1_700_000_000_000L
    val plays =
      listOf(
        1L to play("Björk", "Hyperballad", t),
        2L to play("Olivia Dean", "Nice To Each Other", t + 600_000),
        // Played twice in a row, scrobbled once: the second still goes.
        3L to play("Olivia Dean", "Nice To Each Other", t + 800_000),
        4L to play("Arijit Singh", "Tum Hi Ho", t + 1_200_000),
      )
    val onLastFm =
      listOf(
        // Last.fm's correction and case don't hide a match; a few seconds apart is the same listen.
        scrobble("Bjork", "HYPERBALLAD", t + 2_000),
        scrobble("Olivia Dean", "Nice to Each Other", t + 601_000),
        // Same song a day later is another listen.
        scrobble("Arijit Singh", "Tum Hi Ho", t + 86_400_000),
      )
    assertEquals(setOf(1L, 2L), LastFmBacklog.alreadyThere(plays, onLastFm))
  }

  @Test
  fun playsOlderThanTwoWeeksAreNotSent() {
    val now = 1_800_000_000_000L
    val from = LastFmBacklog.sendableFrom(now)
    assertEquals(now - 14L * 24 * 60 * 60 * 1000, from)
    assertTrue(now - 13L * 24 * 60 * 60 * 1000 >= from)
    assertFalse(now - 15L * 24 * 60 * 60 * 1000 >= from)
  }

  @Test
  fun theHistoryReadCoversThePlaysWithRoom() {
    val (from, to) = LastFmBacklog.window(listOf(1L to play("A", "a", 10_000_000), 2L to play("A", "b", 20_000_000)))
    assertEquals(10_000_000 - LastFmBacklog.SAME_LISTEN_MS, from)
    assertEquals(20_000_000 + LastFmBacklog.SAME_LISTEN_MS, to)
  }

  @Test
  fun onlyMusicIsSent() {
    val song = Track("youtube", "abcdefghijk", "Song", "Artist", durationMs = 200_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val other = song.copy(sourceId = "bcdefghijkl", provenance = TrackProvenance.LISTENED)
    val (plays, never) = LastFmBacklog.prepare(listOf(UnsentPlay(1, song, 5_000), UnsentPlay(2, other, 6_000)))
    assertEquals(listOf(1L), plays.map { it.first })
    assertEquals(5_000, plays.single().second.at)
    assertEquals(mapOf(2L to LastFmSent.NEVER), never)
  }

  @Test
  fun readsEachScrobblesIgnoredCode() {
    val two =
      JSONObject(
        """{"scrobbles":{"scrobble":[
          {"artist":{"corrected":"0","#text":"A"},"track":{"corrected":"0","#text":"a"},"timestamp":"1","ignoredMessage":{"code":"0","#text":""}},
          {"artist":{"corrected":"0","#text":"B"},"track":{"corrected":"0","#text":"b"},"timestamp":"2","ignoredMessage":{"code":"3","#text":"Timestamp too far in the past"}}
        ],"@attr":{"ignored":1,"accepted":1}}}"""
      )
    assertEquals(listOf(0, 3), LastFmParse.scrobbled(two, 2))
    // One scrobble comes back as an object, not an array.
    val one = JSONObject("""{"scrobbles":{"scrobble":{"ignoredMessage":{"code":"5","#text":""}},"@attr":{"ignored":1,"accepted":0}}}""")
    assertEquals(listOf(5), LastFmParse.scrobbled(one, 1))
    // No rows: all taken only when nothing was ignored.
    assertEquals(listOf(0, 0), LastFmParse.scrobbled(JSONObject("""{"scrobbles":{"@attr":{"ignored":0,"accepted":2}}}"""), 2))
    assertEquals(listOf(-1, -1), LastFmParse.scrobbled(JSONObject("""{"scrobbles":{"@attr":{"ignored":1,"accepted":1}}}"""), 2))
  }
}
