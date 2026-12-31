// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class SearchIntentTest {
  private val artists =
    listOf("Billie Eilish", "Taylor Swift", "Beyoncé", "Arijit Singh").map {
      CatalogCard(it, it, kind = "artist")
    }

  @Test
  fun fullAndMistypedArtistNamesResolveToTheArtist() {
    assertEquals("Billie Eilish", SearchIntent.artist("billie eilish", artists)?.title)
    assertEquals("Taylor Swift", SearchIntent.artist("talyor swfit", artists)?.title)
    assertEquals("Beyoncé", SearchIntent.artist("beyonce", artists)?.title)
  }

  @Test
  fun SongQueriesDoNotBecomeArtistMatches() {
    assertNull(SearchIntent.artist("Taylor Swift Blank Space", artists))
    assertNull(SearchIntent.artist("ocean eyes", artists))
    assertNull(SearchIntent.artist("B", artists))
    assertNull(SearchIntent.artist("unrelated artist", artists))
  }
}
