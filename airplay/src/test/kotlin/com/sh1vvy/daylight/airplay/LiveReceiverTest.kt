// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test

/**
 * Streams a short tone to a real receiver when AIRPLAY_HOST (and AIRPLAY_CREDENTIALS from a PIN
 * pairing, if it wants one) are set; otherwise does nothing.
 */
class LiveReceiverTest {
  @Test
  fun streamsToneToReceiver() {
    val host = System.getenv("AIRPLAY_HOST").orEmpty()
    if (host.isBlank()) return
    val credentials = System.getenv("AIRPLAY_CREDENTIALS").orEmpty().ifBlank { null }?.let(AirPlayCredentials::decode)
    var frame = 0L
    val source = PcmSource { into, offset, length ->
      var i = offset
      while (i + 3 < offset + length) {
        val t = frame++ / 44_100.0
        val note = if ((t * 2).toInt() % 2 == 0) 440.0 else 660.0
        val sample = (sin(2 * PI * note * t) * 6000).toInt()
        into[i] = (sample shr 8).toByte(); into[i + 1] = sample.toByte()
        into[i + 2] = (sample shr 8).toByte(); into[i + 3] = sample.toByte()
        i += 4
      }
      i - offset
    }
    val started = System.nanoTime()
    val session = AirPlaySession.open(host, 7000, credentials, SenderInfo("Daylight test", "JVM", osName = "JVM"), source) { println("[airplay] $it") }
    println("set up in ${(System.nanoTime() - started) / 1_000_000} ms")
    session.setVolume(0.6f)
    session.play()
    Thread.sleep(5_000)
    println("pause")
    session.pause()
    Thread.sleep(1_500)
    println("play again")
    session.play()
    Thread.sleep(4_000)
    session.close()
    println("closed")
  }
}
