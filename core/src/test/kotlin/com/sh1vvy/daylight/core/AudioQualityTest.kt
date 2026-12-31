// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.Test
import kotlin.test.assertEquals

class AudioQualityTest {
  @Test
  fun losslessIsToldByTier() {
    assertEquals("Lossless · 16-bit/44.1 kHz", AudioQuality.lossless(16, 44_100))
    assertEquals("Lossless · 16-bit/48 kHz", AudioQuality.lossless(16, 48_000))
    assertEquals("Hi-Res Lossless · 24-bit/96 kHz", AudioQuality.lossless(24, 96_000))
    assertEquals("Hi-Res Lossless · 24-bit/192 kHz", AudioQuality.lossless(24, 192_000))
    assertEquals("Lossless", AudioQuality.lossless(0, 0))
  }

  @Test
  fun lossyShowsItsBitrate() {
    assertEquals("Opus · 160 kbps", AudioQuality.lossy("Opus", 159_700, 48_000))
    assertEquals("AAC · 44.1 kHz", AudioQuality.lossy("AAC", 0, 44_100))
    assertEquals("Opus", AudioQuality.lossy("Opus", 0, 0))
  }

  @Test
  fun labelsSavedByAnEarlierVersionAreSaidInTodaysWords() {
    assertEquals("Hi-Res Lossless · 24-bit/96 kHz", AudioQuality.modernised("FLAC · 24-bit/96 kHz"))
    assertEquals("Lossless · 16-bit/44.1 kHz", AudioQuality.modernised("FLAC · 16-bit/44.1 kHz"))
    assertEquals("Opus · 160 kbps", AudioQuality.modernised("Opus · 160 kbps"))
  }
}
