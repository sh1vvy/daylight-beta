// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LastFmScrobblerTest {
  @Test
  fun halfTheSongOrFourMinutesCounts() {
    assertFalse(LastFmScrobbler.counts(99_000, 200_000))
    assertTrue(LastFmScrobbler.counts(100_000, 200_000))
    // A long song: four minutes is enough.
    assertTrue(LastFmScrobbler.counts(240_000, 600_000))
    // 30 s or shorter never counts.
    assertFalse(LastFmScrobbler.counts(30_000, 30_000))
    // Length unknown: four minutes.
    assertFalse(LastFmScrobbler.counts(200_000, 0))
    assertTrue(LastFmScrobbler.counts(240_000, 0))
  }

  @Test
  fun lastFmIsToldTheLeadArtistAndTheSongsOwnName() {
    val video = Track("youtube", "abcdefghijk", "São Paulo (Official Music Video)", "The Weeknd, Anitta", durationMs = 300_000, provenance = TrackProvenance.MUSIC_VIDEO, albumTitle = "Hurry Up Tomorrow")
    val play = LastFmScrobbler.play(video, 1_000L, 0)!!
    assertEquals("The Weeknd", play.artist)
    assertEquals("São Paulo", play.title)
    assertNull(play.album) // a video's "album" isn't one
    assertEquals(300_000, play.durationMs)
    val song = video.copy(title = "São Paulo", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    assertEquals("Hurry Up Tomorrow", LastFmScrobbler.play(song, 1_000L, 298_000)!!.album)
    // Only what Daylight really played.
    assertNull(LastFmScrobbler.play(song.copy(provenance = TrackProvenance.LISTENED), 1_000L, 0))
  }
}
