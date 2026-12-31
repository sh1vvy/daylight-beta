// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import kotlin.test.Test
import kotlin.test.assertEquals

class CollectionScreenTest {
  @Test
  fun bylineDropsYouTubesOwnCountsAndLengths() {
    assertEquals("sh1vvy", collectionByline("sh1vvy • 26 tracks"))
    assertEquals("Album · Taylor Swift · 2017", collectionByline("Album • Taylor Swift • 2017"))
    assertEquals("Playlist · YouTube Music", collectionByline("Playlist • YouTube Music • 1.2M views • 100+ songs"))
  }
}
