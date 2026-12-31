// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*

class TrackMatchTest {
  private fun song(id: String, title: String, artist: String, seconds: Int, album: String? = null) =
    Track("youtube", id, title, artist, durationMs = seconds * 1000L, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO, albumTitle = album)

  private fun video(id: String, title: String, artist: String, seconds: Int) =
    Track("youtube", id, title, artist, durationMs = seconds * 1000L, provenance = TrackProvenance.MUSIC_VIDEO)

  @Test
  fun videoPackagingAndTheArtistPrefixAreNotPartOfTheSong() {
    val parts = TrackMatch.parse("Billie Eilish - BIRDS OF A FEATHER (Official Music Video)", "Billie Eilish")
    assertEquals("birds of a feather", parts.core)
    assertTrue(parts.versions.isEmpty())
  }

  @Test
  fun spotifysDashDecorationsAreNotPartOfTheSong() {
    assertEquals("draw you out", TrackMatch.parse("Draw You Out - From The Hunger Games: Sunrise on the Reaping - The Album", "Noah Kahan").core)
    assertEquals("here comes the sun", TrackMatch.parse("Here Comes The Sun - Remastered 2009", "The Beatles").core)
    assertEquals("yesterday", TrackMatch.parse("Yesterday - 2009 Remaster", "The Beatles").core)
    // A soundtrack song is the same whichever way the film is named.
    assertEquals(TrackMatch.parse("Aavan Jaavan (From \"WAR 2\")", "Pritam").core, TrackMatch.parse("Aavan Jaavan (Movie: WAR 2)", "Pritam").core)
    // A live or acoustic take after a dash stays a different version.
    assertEquals(setOf("live"), TrackMatch.parse("Song - Live at Wembley", "Artist").versions)
  }

  @Test
  fun anExplicitVideoSwitchFindsTheOfficialAudioDespiteALongIntro() {
    val mv = video("v1", "Billie Eilish - BIRDS OF A FEATHER (Official Music Video)", "Billie Eilish", 260)
    val audio = song("a1", "BIRDS OF A FEATHER", "Billie Eilish", 210)
    assertEquals(audio, TrackMatch.best(mv, listOf(audio), videoDrift = true))
    // Without the explicit switch, 50 s apart is a different recording.
    assertNull(TrackMatch.best(mv, listOf(audio)))
  }

  @Test
  fun coversRemixesAndOtherArtistsNeverPass() {
    val target = song("t", "Tum Hi Ho", "Arijit Singh", 262)
    val candidates =
      listOf(
        song("r", "Tum Hi Ho (Remix)", "Arijit Singh", 262),
        song("c", "Tum Hi Ho", "Some Cover Band", 262),
        song("l", "Tum Hi Ho - Live", "Arijit Singh", 262),
      )
    assertNull(TrackMatch.best(target, candidates, videoDrift = true))
  }

  @Test
  fun runtimeAndAlbumBreakTiesBetweenRealCopies() {
    val target = video("v", "Kesariya (Official Video)", "Pritam, Arijit Singh", 268)
    val single = song("s", "Kesariya", "Arijit Singh", 300)
    val soundtrack = song("o", "Kesariya (From \"Brahmastra\")", "Pritam, Arijit Singh, Amitabh Bhattacharya", 268)
    assertEquals(soundtrack, TrackMatch.best(target, listOf(single, soundtrack), videoDrift = true))
  }

  @Test
  fun queriesLeadWithTheFirstCreditedArtist() {
    val mv = video("v", "Arijit Singh - Tum Hi Ho (Lyric Video)", "Arijit Singh & Mithoon", 260)
    assertEquals(listOf("Arijit Singh tum hi ho", "tum hi ho"), TrackMatch.queries(mv))
  }
}
