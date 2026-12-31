// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TalkTimingTest {
  private val song = 200_000L
  private val blend = 5_000L

  @Test
  fun vocalsComeFromTimedLyricsOnly() {
    val lines = listOf(LyricLine("", 0, 0), LyricLine("hello", 12_000, 15_000), LyricLine("bye", 170_000, 176_000))
    assertEquals(Vocals(12_000, 176_000), Lyrics(lines, LyricsTiming.LINE, "test").vocals())
    assertNull(Lyrics(lines, LyricsTiming.NONE, "test").vocals())
  }

  @Test
  fun aLinkTalksOverTheInstrumentalOutroAndIntro() {
    // 19 s of outro after the last word, 10 s of intro before the first.
    val fit = fitTalk(Talk.OUTRO, 12_000, song, blend, Vocals(10_000, 176_000), Vocals(10_000, 150_000))
    assertEquals(Talk.OUTRO, fit.talk)
    // Speaks only after the last word: the part before the change fits the outro's room.
    assertTrue(12_000 - fit.rideMs <= (song - blend) - 176_000 - 400)
    assertTrue(fit.rideMs <= 10_000 - 400)
  }

  @Test
  fun noRoomInTheOutroMovesTheLinkToTheIntro() {
    // Sung to the very end; a long instrumental intro next.
    val fit = fitTalk(Talk.OUTRO, 9_000, song, blend, Vocals(10_000, 195_000), Vocals(20_000, 150_000))
    assertEquals(Talk.INTRO, fit.talk)
  }

  @Test
  fun aLinkThatFitsNowhereTalksTheRampAsBefore() {
    val fit = fitTalk(Talk.INTRO, 15_000, song, blend, Vocals(1_000, 195_000), Vocals(500, 150_000))
    assertEquals(Talk.OUTRO, fit.talk)
  }

  @Test
  fun withoutLyricsTheOldRampHolds() {
    assertEquals(TalkFit(Talk.OUTRO, 3_500), fitTalk(Talk.OUTRO, 10_000, song, blend, null, null))
    assertEquals(Talk.FILLER, fitTalk(Talk.FILLER, 3_000, song, blend, null, null).talk)
  }

  @Test
  fun afterTheEndOnlyWhenTheNextIntroHasRoom() {
    assertEquals(Talk.END, fitTalk(Talk.END, 6_000, song, blend, Vocals(1_000, 180_000), Vocals(9_000, 150_000)).talk)
    assertEquals(Talk.OUTRO, fitTalk(Talk.END, 6_000, song, blend, Vocals(1_000, 180_000), Vocals(2_000, 150_000)).talk)
  }
}
