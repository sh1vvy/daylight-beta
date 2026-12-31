// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.util.Locale

/**
 * The words for what is playing, in one place so the player, downloads and a lossless source's
 * checked file all say the same thing: Opus and AAC by bitrate, lossless by its tier and format.
 */
object AudioQuality {
  /** Above CD: more than 16 bits or more than 48 kHz. Zero means unknown, which is not hi-res. */
  fun isHiRes(bitDepth: Int, sampleRateHz: Int) = bitDepth > 16 || sampleRateHz > 48_000

  /** "Lossless · 16-bit/44.1 kHz" or "Hi-Res Lossless · 24-bit/96 kHz"; unknown parts are left out. */
  fun lossless(bitDepth: Int, sampleRateHz: Int): String {
    val tier = if (isHiRes(bitDepth, sampleRateHz)) "Hi-Res Lossless" else "Lossless"
    val format =
      when {
        bitDepth > 0 && sampleRateHz > 0 -> "$bitDepth-bit/${khz(sampleRateHz)}"
        sampleRateHz > 0 -> khz(sampleRateHz)
        else -> null
      }
    return listOfNotNull(tier, format).joinToString(" · ")
  }

  /** "Opus · 160 kbps"; the rate alone when there is no bitrate. */
  fun lossy(codec: String, bitrate: Int, sampleRateHz: Int): String =
    listOfNotNull(
        codec,
        when {
          bitrate > 0 -> "${(bitrate + 500) / 1000} kbps"
          sampleRateHz > 0 -> khz(sampleRateHz)
          else -> null
        },
      )
      .joinToString(" · ")

  /** A label saved by an earlier version ("FLAC · 24-bit/96 kHz") in today's words. */
  fun modernised(label: String): String {
    val old = Regex("""^(?:FLAC|ALAC)(?: · (\d+)-bit/([\d.]+) kHz)?$""").matchEntire(label) ?: return label
    val depth = old.groupValues[1].toIntOrNull() ?: 0
    val rate = old.groupValues[2].toDoubleOrNull()?.let { (it * 1000).toInt() } ?: 0
    return lossless(depth, rate)
  }

  internal fun khz(rate: Int): String =
    if (rate % 1000 == 0) "${rate / 1000} kHz" else "%.1f kHz".format(Locale.ROOT, rate / 1000f)
}
