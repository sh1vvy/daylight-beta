// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.lyrics

import com.sh1vvy.daylight.core.LyricLine
import com.sh1vvy.daylight.core.LyricWord
import com.sh1vvy.daylight.core.Lyrics
import com.sh1vvy.daylight.core.LyricsTiming
import kotlin.test.*

class LyricsViewTest {
  private val lyrics =
    Lyrics(
      listOf(LyricLine("a", 4_000, 5_000), LyricLine("b", 6_000, 7_000), LyricLine("c", 14_000, 15_000)),
      LyricsTiming.LINE,
      "x",
    )

  @Test
  fun introAndLongBreaksGetCountdownRows() {
    val items = lyricItems(lyrics)
    assertEquals(
      listOf(LyricItem.Pause(0, 4_000), "a", "b", LyricItem.Pause(7_000, 14_000), "c"),
      items.map { if (it is LyricItem.Sung) it.line.text else it },
    )
    val quickStart = lyrics.copy(lines = listOf(LyricLine("a", 1_000, 2_000), LyricLine("b", 3_000, 4_000)))
    assertTrue(lyricItems(quickStart).none { it is LyricItem.Pause })
    assertTrue(lyricItems(lyrics.copy(timing = LyricsTiming.NONE)).none { it is LyricItem.Pause })
  }

  @Test
  fun focusFollowsLinesAndCountdowns() {
    val items = lyricItems(lyrics)
    assertEquals(-1, focusIndex(emptyList(), 5_000))
    assertEquals(0, focusIndex(items, 0))
    assertEquals(1, focusIndex(items, 4_000 - LEAD_MS))
    assertEquals(2, focusIndex(items, 6_500))
    assertEquals(3, focusIndex(items, 9_000))
    assertEquals(4, focusIndex(items, 60_000))
  }

  @Test
  fun wordsFillAcrossTheirOwnTimeOnly() {
    val word = LyricWord("la", 1_000, 2_000)
    assertEquals(0f, wordProgress(word, 900))
    assertEquals(.5f, wordProgress(word, 1_500))
    assertEquals(1f, wordProgress(word, 2_000))
  }

  @Test
  fun onlySustainedWordsGlowAndTheGlowFadesAfterwards() {
    assertEquals(0f, glowOf(LyricWord("quick", 0, 400), 200))
    val held = LyricWord("stay", 1_000, 2_200)
    assertEquals(0f, glowOf(held, 900))
    assertEquals(.5f, glowOf(held, 1_600), .01f)
    assertEquals(1f, glowOf(held, 2_200))
    assertEquals(0f, glowOf(held, 2_200 + 600))
  }

  @Test
  fun wordRangesFollowSyllablesAndSpaces() {
    val line =
      LyricLine(
        "Summer light",
        0,
        3,
        listOf(LyricWord("Sum", 0, 1, false), LyricWord("mer", 1, 2, true), LyricWord("light", 2, 3, false)),
      )
    assertEquals(listOf(0 until 3, 3 until 6, 7 until 12), wordRanges(line))
    assertNull(wordRanges(line.copy(text = "Other")))
  }

  @Test
  fun overlappingLinesAreSungTogetherUntilTheEarlierOneEnds() {
    val lines =
      listOf(
        com.sh1vvy.daylight.core.LyricLine("First voice", 1_000, 5_000),
        com.sh1vvy.daylight.core.LyricLine("Second voice", 3_000, 6_000, alternate = true),
        com.sh1vvy.daylight.core.LyricLine("Later", 8_000, 9_000),
      )
    val items = lines.map(LyricItem::Sung)
    assertEquals(0..0, activeRows(items, 2_000))
    // Both singers at once: the first line keeps filling while the second starts.
    assertEquals(0..1, activeRows(items, 4_000))
    assertEquals(1..1, activeRows(items, 5_500))
    assertEquals(null, activeRows(items, 500))
  }
}
