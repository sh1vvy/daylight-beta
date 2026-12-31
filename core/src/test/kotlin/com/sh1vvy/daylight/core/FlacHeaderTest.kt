// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*

class FlacHeaderTest {
  /** A STREAMINFO for [rate] Hz, [channels], [depth] bits and [samples], as an encoder writes it. */
  private fun flac(rate: Int, channels: Int, depth: Int, samples: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    out.write("fLaC".toByteArray())
    out.write(byteArrayOf(0x80.toByte(), 0, 0, 34)) // last block, STREAMINFO, 34 bytes
    out.write(byteArrayOf(0x10, 0, 0x10, 0, 0, 0, 0, 0, 0, 0)) // block and frame sizes
    val packed = (rate.toLong() shl 44) or ((channels - 1).toLong() shl 41) or ((depth - 1).toLong() shl 36) or samples
    for (shift in 56 downTo 0 step 8) out.write(((packed ushr shift) and 0xFF).toInt())
    out.write(ByteArray(16) { it.toByte() })
    return out.toByteArray()
  }

  @Test
  fun readsWhatTheFileSays() {
    val header = FlacHeader.read(flac(96_000, 2, 24, 96_000L * 221))!!
    assertEquals(96_000, header.sampleRateHz)
    assertEquals(24, header.bitDepth)
    assertEquals(2, header.channels)
    assertEquals(221_000, header.durationMs)
    assertTrue(header.hiRes)
    assertEquals("Hi-Res Lossless · 24-bit/96 kHz", header.label)
    assertEquals("000102030405060708090a0b0c0d0e0f", header.md5)
    val cd = FlacHeader.read(flac(44_100, 2, 16, 44_100L * 60))!!
    assertFalse(cd.hiRes)
    assertEquals("Lossless · 16-bit/44.1 kHz", cd.label)
  }

  @Test
  fun anythingElseIsNotFlac() {
    // An MP4 (AAC) served under a FLAC label.
    val mp4 = ByteArray(64).also { "\u0000\u0000\u0000 ftypM4A ".toByteArray().copyInto(it) }
    assertNull(FlacHeader.read(mp4))
    assertNull(FlacHeader.read(flac(44_100, 2, 16, 1).copyOf(30)))
  }

  @Test
  fun anId3TagIsSkipped() {
    val tag = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0, 0x01, 0x10)
    assertEquals(10L + 144, FlacHeader.start(tag + ByteArray(144)))
    assertEquals(0L, FlacHeader.start(flac(44_100, 2, 16, 1)))
  }
}
