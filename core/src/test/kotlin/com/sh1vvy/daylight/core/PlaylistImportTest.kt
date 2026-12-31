// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class PlaylistImportTest {
  @Test
  fun findsSpotifyLinksInEveryShape() {
    val id = "37i9dQZF1DXcBWIGoYBM5M"
    listOf(
        "https://open.spotify.com/playlist/$id?si=abc123",
        "open.spotify.com/intl-de/playlist/$id",
        "https://open.spotify.com/embed/playlist/$id",
        "spotify:playlist:$id",
        "Listen to Today's Top Hits on Spotify: https://open.spotify.com/playlist/$id?si=x",
      )
      .forEach { text ->
        val link = assertNotNull(ImportLinks.find(text), text)
        assertEquals(ImportService.SPOTIFY, link.service)
        assertEquals(id, link.id)
        assertEquals("https://open.spotify.com/playlist/$id", link.url)
      }
    val short = assertNotNull(ImportLinks.find("Check this https://spotify.link/AbC123xyz"))
    assertTrue(short.short)
    assertEquals("https://spotify.link/AbC123xyz", short.url)
  }

  @Test
  fun findsApplePlaylistLinksWithOrWithoutTheirName() {
    val named = assertNotNull(ImportLinks.find("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"))
    assertEquals(ImportService.APPLE, named.service)
    assertEquals("pl.f4d106fed2bd41149aaacabb233eb5eb", named.id)
    assertEquals("https://music.apple.com/us/playlist/pl.f4d106fed2bd41149aaacabb233eb5eb", named.url)
    val mine = assertNotNull(ImportLinks.find("music.apple.com/in/playlist/pl.u-AbCdEf123"))
    assertEquals("pl.u-AbCdEf123", mine.id)
    assertEquals("https://music.apple.com/in/playlist/pl.u-AbCdEf123", mine.url)
  }

  @Test
  fun ignoresEverythingElse() {
    listOf("Late night drives", "https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy", "https://music.apple.com/us/album/x/123", "https://music.youtube.com/playlist?list=PL1")
      .forEach { assertNull(ImportLinks.find(it), it) }
  }
}
