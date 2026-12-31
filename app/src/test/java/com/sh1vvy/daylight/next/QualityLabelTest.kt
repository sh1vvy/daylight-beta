// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.media3.common.MimeTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QualityLabelTest {
  @Test
  fun bitrateWinsOverSampleRate() {
    assertEquals("Opus · 160 kbps", qualityLabel(MimeTypes.AUDIO_OPUS, 159_700, 48_000))
    // Premium's stream, labelled for what it is.
    assertEquals("Opus · 257 kbps", qualityLabel(MimeTypes.AUDIO_OPUS, 257_000, 48_000))
  }

  @Test
  fun sampleRateWhenTheContainerHasNoBitrate() {
    assertEquals("Opus · 48 kHz", qualityLabel(MimeTypes.AUDIO_OPUS, -1, 48_000))
    assertEquals("AAC · 44.1 kHz", qualityLabel(MimeTypes.AUDIO_AAC, -1, 44_100))
  }

  @Test
  fun unknownCodecsSayNothing() {
    assertNull(qualityLabel("audio/x-unknown", 128_000, 44_100))
    assertEquals("Lossless", qualityLabel(MimeTypes.AUDIO_FLAC, -1, -1))
  }

  @Test
  fun losslessSaysItsTierDepthAndRate() {
    assertEquals("Hi-Res Lossless · 24-bit/96 kHz", qualityLabel(MimeTypes.AUDIO_FLAC, 2_300_000, 96_000, 24))
    assertEquals("Lossless · 16-bit/44.1 kHz", qualityLabel(MimeTypes.AUDIO_FLAC, 0, 44_100, 16))
    // Above CD by depth alone, or by rate alone.
    assertEquals("Hi-Res Lossless · 24-bit/44.1 kHz", qualityLabel(MimeTypes.AUDIO_FLAC, 0, 44_100, 24))
    assertEquals("Hi-Res Lossless · 16-bit/96 kHz", qualityLabel(MimeTypes.AUDIO_ALAC, 0, 96_000, 16))
    assertEquals("Lossless · 48 kHz", qualityLabel(MimeTypes.AUDIO_ALAC, 0, 48_000))
  }

  @Test
  fun lossyKeepsItsCodecAndBitrate() {
    assertEquals("AAC · 128 kbps", qualityLabel(MimeTypes.AUDIO_AAC, 127_800, 44_100))
  }
}
