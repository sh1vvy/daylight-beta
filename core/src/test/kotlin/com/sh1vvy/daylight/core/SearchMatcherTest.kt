// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class SearchMatcherTest {
  private val song = Track("test", "original", "Blank Space", "Taylor Swift")

  @Test
  fun misspellingsAndTranspositionsFindTheOriginal() {
    val result =
      SearchMatcher.rank(
        "talyor swfit blnak spcae",
        listOf(song.copy(sourceId = "other", title = "Unrelated"), song),
        localOnly = true,
      )
    assertEquals(song, result.bestMatch)
    assertEquals(listOf(song), result.tracks)
  }

  @Test
  fun exactTitleArtistWinsOverKaraokeAndUnrelatedMusic() {
    val karaoke = song.copy(sourceId = "karaoke", title = "Blank Space Karaoke")
    val result =
      SearchMatcher.rank(
        "Taylor Swift Blank Space",
        listOf(karaoke, song.copy(sourceId = "other", artist = "Someone Else"), song),
      )
    assertEquals(song, result.tracks.first())
    assertEquals(song, result.bestMatch)
    assertNull(SearchMatcher.rank("zzzzzzzz", listOf(song)).bestMatch)
  }

  @Test
  fun accentsAndNonLatinMarksRemainSearchable() {
    assertEquals("beyonce", SearchMatcher.normalize("Beyoncé"))
    assertEquals("हिन्दी", SearchMatcher.normalize("हिन्दी"))
    val hindi = song.copy(title = "हिन्दी", artist = "कलाकार")
    assertEquals(hindi, SearchMatcher.rank("हिन्दी", listOf(hindi), localOnly = true).bestMatch)
    assertEquals(song, SearchMatcher.rank("blank spa", listOf(song), localOnly = true).bestMatch)
  }
}
