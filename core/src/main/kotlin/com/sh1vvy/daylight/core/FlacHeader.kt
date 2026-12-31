// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/**
 * What a FLAC file says about itself in its STREAMINFO block: read from the file's first bytes,
 * so a source claiming lossless is checked against the file it actually serves (some serve AAC
 * under a FLAC label).
 */
data class FlacHeader(
  val sampleRateHz: Int,
  val bitDepth: Int,
  val channels: Int,
  val totalSamples: Long,
  /** The audio's MD5 from STREAMINFO, as hex; two files with the same audio share it. */
  val md5: String,
) {
  val durationMs: Long
    get() = if (sampleRateHz > 0 && totalSamples > 0) totalSamples * 1000 / sampleRateHz else 0

  /** Above CD: more than 16 bits or more than 48 kHz. */
  val hiRes: Boolean
    get() = AudioQuality.isHiRes(bitDepth, sampleRateHz)

  /** "Lossless · 16-bit/44.1 kHz", or "Hi-Res Lossless · 24-bit/96 kHz" above CD. */
  val label: String
    get() = AudioQuality.lossless(bitDepth, sampleRateHz)

  companion object {
    /** Bytes enough for the marker, the block header and STREAMINFO, with no ID3 tag in front. */
    const val MIN_BYTES = 42

    /**
     * Where the FLAC stream starts in [head]: 0, or past an ID3v2 tag. Null when [head] is too
     * short to say; the tag may be longer than [head].
     */
    fun start(head: ByteArray): Long? {
      if (head.size < 10) return null
      if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
        val size = (0 until 4).fold(0L) { acc, i -> (acc shl 7) or (head[6 + i].toLong() and 0x7F) }
        val footer = if (head[5].toInt() and 0x10 != 0) 10 else 0
        return 10 + size + footer
      }
      return 0
    }

    /** The header in [bytes] from the stream's start, or null when it isn't a FLAC stream. */
    fun read(bytes: ByteArray): FlacHeader? {
      if (bytes.size < MIN_BYTES) return null
      if (String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") return null
      // The first metadata block must be STREAMINFO (type 0), 34 bytes long.
      if (bytes[4].toInt() and 0x7F != 0) return null
      val length = ((bytes[5].toInt() and 0xFF) shl 16) or ((bytes[6].toInt() and 0xFF) shl 8) or (bytes[7].toInt() and 0xFF)
      if (length != 34) return null
      fun u(i: Int) = bytes[8 + i].toLong() and 0xFF
      // Bytes 10.. of STREAMINFO: 20 bits rate, 3 bits channels - 1, 5 bits depth - 1, 36 bits samples.
      val packed = (10 until 18).fold(0L) { acc, i -> (acc shl 8) or u(i) }
      val rate = (packed ushr 44).toInt()
      val channels = ((packed ushr 41) and 0x7).toInt() + 1
      val depth = ((packed ushr 36) and 0x1F).toInt() + 1
      val samples = packed and 0xFFFFFFFFFL
      if (rate == 0 || rate > 655_350) return null
      val md5 = (18 until 34).joinToString("") { "%02x".format(u(it)) }
      return FlacHeader(rate, depth, channels, samples, md5)
    }

  }
}
