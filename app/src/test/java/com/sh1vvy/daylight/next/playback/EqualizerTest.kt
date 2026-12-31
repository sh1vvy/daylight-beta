// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EqualizerTest {
  private val rates = listOf(44_100, 48_000, 96_000)

  @Test
  fun peakLiftsByItsGainAtItsCentre() {
    val c = DoubleArray(5)
    for (rate in rates) for (gain in listOf(-12.0, -3.0, 6.0, 12.0)) {
      Rbj.design(BandShape.PEAK, 1_000.0, gain, 1.0, rate, c)
      assertEquals(gain, Rbj.magnitudeDb(c, 1_000.0, rate), .01, "at $rate Hz")
      // Far away it leaves the sound alone.
      assertEquals(0.0, Rbj.magnitudeDb(c, 30.0, rate), .2)
    }
  }

  @Test
  fun shelvesReachTheirGainAtTheirEnd() {
    val c = DoubleArray(5)
    for (rate in rates) {
      Rbj.design(BandShape.LOW_SHELF, 100.0, 6.0, .71, rate, c)
      assertEquals(6.0, Rbj.magnitudeDb(c, 1.0, rate), .05)
      assertEquals(0.0, Rbj.magnitudeDb(c, 15_000.0, rate), .05)
      // Half the gain at the corner, as the cookbook's shelf defines it.
      assertEquals(3.0, Rbj.magnitudeDb(c, 100.0, rate), .05)
      Rbj.design(BandShape.HIGH_SHELF, 8_000.0, -6.0, .71, rate, c)
      assertEquals(-6.0, Rbj.magnitudeDb(c, rate * .499, rate), .3)
      assertEquals(0.0, Rbj.magnitudeDb(c, 50.0, rate), .05)
    }
  }

  @Test
  fun zeroGainIsExactlyTransparent() {
    val c = DoubleArray(5)
    for (shape in BandShape.entries) {
      Rbj.design(shape, 2_000.0, 0.0, 1.3, 48_000, c)
      // b = a, so the filter's output is its input sample for sample.
      assertEquals(c[1], c[3], 1e-12)
      assertEquals(c[2], c[4], 1e-12)
      assertEquals(1.0, c[0], 1e-12)
    }
  }

  @Test
  fun aBandAboveNyquistStaysStable() {
    val c = DoubleArray(5)
    Rbj.design(BandShape.HIGH_SHELF, 20_000.0, 12.0, 2.0, 44_100, c)
    // Poles inside the unit circle: |a2| < 1 and |a1| < 1 + a2.
    assertTrue(abs(c[4]) < 1 && abs(c[3]) < 1 + c[4])
  }

  @Test
  fun headroomCancelsTheLoudestBoost() {
    val boost = EqCurve(Eq.defaultBands.mapIndexed { i, b -> if (i == 3) b.copy(gainDb = 6f) else b })
    assertEquals(6.0, boost.peakDb(), .05)
    assertEquals(-6.0, boost.outputDb(), .05)
    // Cuts only: nothing to protect, so nothing is turned down.
    val cut = EqCurve(Eq.defaultBands.map { it.copy(gainDb = -4f) })
    assertEquals(0.0, cut.headroomDb(), 1e-9)
    // The preamp counts: a −8 dB preamp under a +6 dB boost already has room.
    assertEquals(0.0, boost.copy(preampDb = -8f).headroomDb(), 1e-9)
    assertEquals(-8.0, boost.copy(preampDb = -8f).outputDb(), 1e-9)
    // Two overlapping boosts add up, and the headroom follows the sum.
    val two = EqCurve(Eq.defaultBands.mapIndexed { i, b -> if (i == 3 || i == 4) b.copy(gainDb = 6f) else b })
    assertTrue(two.peakDb() > 7)
    assertEquals(-two.peakDb(), two.headroomDb(), 1e-9)
  }

  @Test
  fun builtInsAreHonestAndNeverClip() {
    for (p in EqProfiles.builtIn) {
      assertTrue(p.curve.bands.all { abs(it.gainDb) <= 5f }, p.name)
      assertTrue(p.curve.peakDb() + p.curve.headroomDb() <= 1e-9, p.name)
    }
  }

  @Test
  fun offAndFlatPassThroughBitForBit() {
    val live = EqLive()
    val eq = processor(live, 48_000, C.ENCODING_PCM_16BIT)
    val input = sine16(48_000, 440.0, .5, 4_800)
    assertTrue(input.contentEquals(run16(eq, input)))
  }

  @Test
  fun aBoostAtTheSineIsHeardAtItsGain() {
    for (rate in rates) {
      val live = EqLive()
      val curve = EqCurve(Eq.defaultBands.mapIndexed { i, b -> if (i == 3) b.copy(gainDb = 6f) else b })
      live.sound = EqSound(curve, 0.0)
      val eq = processor(live, rate, C.ENCODING_PCM_FLOAT)
      val input = sineFloat(rate, 1_000.0, .2, rate)
      val output = runFloat(eq, input)
      // Skip the first tenth while the filter rings in.
      val from = rate / 10
      val gain = 20 * log10(rms(output, from) / rms(input, from))
      assertEquals(6.0, gain, .05, "at $rate Hz")
    }
  }

  @Test
  fun headroomKeepsA16BitFullScaleSineFromClipping() {
    val live = EqLive()
    val curve = EqCurve(Eq.defaultBands.mapIndexed { i, b -> if (i == 0) b.copy(gainDb = 12f) else b })
    live.sound = EqSound(curve, curve.outputDb())
    val eq = processor(live, 44_100, C.ENCODING_PCM_16BIT)
    val output = run16(eq, sine16(44_100, 40.0, .99, 44_100))
    val peak = output.drop(4_410).maxOf { abs(it.toInt()) }
    assertTrue(peak < 32_767, "peak $peak")
  }

  @Test
  fun changesGlideWithoutAStep() {
    val rate = 48_000
    val live = EqLive()
    val eq = processor(live, rate, C.ENCODING_PCM_FLOAT)
    val input = sineFloat(rate, 100.0, .25, rate / 2)
    val half = input.size / 2
    val first = runFloat(eq, input.copyOfRange(0, half))
    // Mid-stream, the level drops by 12 dB and a big bass boost arrives at once.
    val curve = EqCurve(Eq.defaultBands.mapIndexed { i, b -> if (i == 1) b.copy(gainDb = 12f) else b })
    live.sound = EqSound(curve, -12.0)
    val second = runFloat(eq, input.copyOfRange(half, input.size))
    val all = first + second
    // A 100 Hz sine at 0.25 moves at most ~0.0033 per sample; an abrupt change would jump ~0.19.
    var worst = 0f
    for (i in 1 until all.size) worst = maxOf(worst, abs(all[i] - all[i - 1]))
    assertTrue(worst < .006f, "largest step $worst")
  }

  @Test
  fun bypassStepsOutOfTheChain() {
    val live = EqLive().apply { bypass = true }
    val eq = EqualizerProcessor(live)
    eq.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
    assertFalse(eq.isActive)
  }

  @Test
  fun unsupportedEncodingsPassUntouched() {
    val eq = EqualizerProcessor(EqLive())
    eq.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
    assertFalse(eq.isActive)
  }

  @Test
  fun profilesSurviveASaveAndLoad() {
    val mine = EqProfile("custom-1", "Car", EqCurve(Eq.defaultBands.map { it.copy(gainDb = 2f, q = 1.4f) }, preampDb = -3f))
    val state = EqState(enabled = true, profiles = EqProfiles.builtIn + mine, selectedId = "custom-1", advanced = true)
    val back = Equalizer.decode(org.json.JSONObject(Equalizer.encode(state).toString()))
    assertEquals(state.profiles, back.profiles)
    assertEquals("custom-1", back.selectedId)
    assertTrue(back.enabled && back.advanced)
    // A sound that no longer exists falls back to Flat.
    val lost = Equalizer.decode(org.json.JSONObject().put("selected", "gone"))
    assertEquals(EqProfiles.FLAT, lost.selectedId)
  }

  private fun processor(live: EqLive, rate: Int, encoding: Int) =
    EqualizerProcessor(live).apply {
      configure(AudioProcessor.AudioFormat(rate, 1, encoding))
      flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

  private fun sine16(rate: Int, hz: Double, amp: Double, n: Int) = ShortArray(n) { (sin(2 * PI * hz * it / rate) * amp * 32_767).toInt().toShort() }

  private fun sineFloat(rate: Int, hz: Double, amp: Double, n: Int) = FloatArray(n) { (sin(2 * PI * hz * it / rate) * amp).toFloat() }

  private fun rms(x: FloatArray, from: Int): Double {
    var sum = 0.0
    for (i in from until x.size) sum += x[i].toDouble() * x[i]
    return sqrt(sum / (x.size - from))
  }

  // Fed in uneven chunks, as a decoder would.
  private fun run16(eq: EqualizerProcessor, input: ShortArray): ShortArray {
    val out = ArrayList<Short>()
    var i = 0
    while (i < input.size) {
      val n = minOf(1_000 + i % 77, input.size - i)
      val buf = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
      for (k in 0 until n) buf.putShort(input[i + k])
      buf.flip()
      eq.queueInput(buf)
      val o = eq.output
      while (o.hasRemaining()) out += o.short
      i += n
    }
    return out.toShortArray()
  }

  private fun runFloat(eq: EqualizerProcessor, input: FloatArray): FloatArray {
    val out = ArrayList<Float>()
    var i = 0
    while (i < input.size) {
      val n = minOf(1_000 + i % 77, input.size - i)
      val buf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
      for (k in 0 until n) buf.putFloat(input[i + k])
      buf.flip()
      eq.queueInput(buf)
      val o = eq.output
      while (o.hasRemaining()) out += o.float
      i += n
    }
    return out.toFloatArray()
  }
}
