// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.LyricsTiming
import kotlin.test.*

class YouTubeLyricsTest {
  @Test
  fun timedRowsBecomeLineLyricsWithoutInstrumentalMarkers() {
    val browse = CatalogJson.parse(
      """{"contents":{"x":{"timedLyricsData":[
        {"lyricLine":"First","cueRange":{"startTimeMilliseconds":"400","endTimeMilliseconds":"3670"}},
        {"lyricLine":"♪","cueRange":{"startTimeMilliseconds":"3670","endTimeMilliseconds":"5000"}},
        {"lyricLine":"Second","cueRange":{"startTimeMilliseconds":"5000","endTimeMilliseconds":"8000"}}]}}}""")
    val lyrics = assertNotNull(YouTubeLyrics.parse(browse))
    assertEquals(LyricsTiming.LINE, lyrics.timing)
    assertEquals(listOf("First", "Second"), lyrics.lines.map { it.text })
    assertEquals(400L to 3670L, lyrics.lines[0].startMs to lyrics.lines[0].endMs)
  }

  @Test
  fun plainDescriptionIsAnUntimedFallback() {
    val browse = CatalogJson.parse(
      """{"a":{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"One\n\nTwo\n"}]}}}}""")
    val lyrics = assertNotNull(YouTubeLyrics.parse(browse))
    assertEquals(LyricsTiming.NONE, lyrics.timing)
    assertEquals(listOf("One", "Two"), lyrics.lines.map { it.text })
  }

  @Test
  fun lyricsTabIsFoundInTheNextResponse() {
    val next = CatalogJson.parse("""{"tabs":[{"browseEndpoint":{"browseId":"MPTRt_x"}},{"browseEndpoint":{"browseId":"MPLYt_abc"}}]}""")
    assertEquals("MPLYt_abc", YouTubeLyrics.lyricsBrowseId(next))
  }
}
