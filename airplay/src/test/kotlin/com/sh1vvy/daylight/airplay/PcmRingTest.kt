// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class PcmRingTest {
  @Test
  fun readsWritesAndRewindsWholeFrames() {
    val ring = PcmRing(4)
    assertEquals(16, ring.write(ByteArray(20) { it.toByte() }, 0, 20))
    val out = ByteArray(10)
    assertEquals(8, ring.read(out, 0, 10))
    assertContentEquals(ByteArray(8) { it.toByte() }, out.copyOf(8))
    // Two frames free again; history of two frames read.
    assertEquals(8, ring.write(ByteArray(8) { (100 + it).toByte() }, 0, 8))
    assertEquals(0L, ring.rewind(2)) // overwritten by the write
    assertEquals(16, ring.read(ByteArray(16), 0, 16))
  }

  @Test
  fun rewindReturnsSentAudio() {
    val ring = PcmRing(8)
    ring.write(ByteArray(16) { it.toByte() }, 0, 16)
    val out = ByteArray(16)
    ring.read(out, 0, 16)
    assertEquals(2L, ring.rewind(2))
    assertEquals(8, ring.unread)
    ring.read(out, 0, 8)
    assertContentEquals(ByteArray(8) { (8 + it).toByte() }, out.copyOf(8))
    ring.clear()
    assertEquals(0L, ring.rewind(4))
  }
}
