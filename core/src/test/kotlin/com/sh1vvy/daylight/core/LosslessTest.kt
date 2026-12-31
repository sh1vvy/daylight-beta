// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*

class LosslessTest {
  private val query =
    LosslessQuery(title = "Tum Hi Ho", artists = listOf("Arijit Singh"), durationMs = 262_000)

  private fun match(title: String = "Tum Hi Ho", artist: String = "Arijit Singh", seconds: Int = 262, isrc: String? = null) =
    LosslessMatch("q1", title, listOf(artist), durationMs = seconds * 1000L, isrc = isrc)

  @Test
  fun theSameSongAndMasterPasses() {
    assertTrue(LosslessMatcher.accepts(query, match()))
    assertTrue(LosslessMatcher.accepts(query, match(seconds = 264)))
    assertTrue(LosslessMatcher.accepts(query, match(title = "Tum Hi Ho (From \"Aashiqui 2\")")))
  }

  @Test
  fun anotherCutVersionOrArtistStaysOnYouTube() {
    assertFalse(LosslessMatcher.accepts(query, match(seconds = 270)))
    assertFalse(LosslessMatcher.accepts(query, match(title = "Tum Hi Ho (Unplugged)")))
    assertFalse(LosslessMatcher.accepts(query, match(artist = "Some Cover Band")))
    assertFalse(LosslessMatcher.accepts(query, match(title = "Tum Hi Ho - Live")))
  }

  @Test
  fun withoutARuntimeOnlyTheIsrcCanVouch() {
    assertFalse(LosslessMatcher.accepts(query, match(seconds = 0)))
    val withIsrc = query.copy(isrc = "INS181300103")
    assertTrue(LosslessMatcher.accepts(withIsrc, match(seconds = 0, isrc = "ins181300103")))
    // A Home-shelf card without a printed runtime still matches when title, version, artist and match runtime are present.
    assertTrue(LosslessMatcher.accepts(query.copy(durationMs = 0), match(seconds = 262)))
  }

  @Test
  fun anIsrcStillHasToRunAboutAsLong() {
    val withIsrc = query.copy(isrc = "INS181300103")
    assertTrue(LosslessMatcher.accepts(withIsrc, match(title = "Tum Hi Ho (Remastered)", seconds = 280, isrc = "INS181300103")))
    assertFalse(LosslessMatcher.accepts(withIsrc, match(seconds = 400, isrc = "INS181300103")))
  }

  @Test
  fun aQueryCarriesTheCreditsAsSeparateArtists() {
    val track = Track("youtube", "v", "Kesariya", "Pritam, Arijit Singh & Amitabh Bhattacharya", durationMs = 268_000, albumTitle = "Brahmastra")
    val built = LosslessQuery.of(track, LosslessQuality.CD)
    assertEquals(listOf("Pritam", "Arijit Singh", "Amitabh Bhattacharya"), built.artists)
    assertEquals("Brahmastra", built.album)
    assertEquals(LosslessQuality.CD, built.quality)
  }
}
