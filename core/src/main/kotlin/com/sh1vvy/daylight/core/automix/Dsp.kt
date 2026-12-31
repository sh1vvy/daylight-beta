// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tan
import kotlin.math.tanh

/**
 * A state-variable filter (the trapezoidal "zero-delay" form), one per channel: low-, band- and
 * high-pass from the same state, so a cutoff can move every sample without zipper or blow-up.
 */
class Svf(private val rate: Int, q: Float = 0.7071f) {
  private val k = 1f / q
  private var ic1 = 0f
  private var ic2 = 0f
  private var a1 = 0f
  private var a2 = 0f
  private var a3 = 0f
  private var hz = -1f
  var low = 0f
    private set
  var band = 0f
    private set
  var high = 0f
    private set

  fun tune(cutoff: Float) {
    if (cutoff == hz) return
    hz = cutoff
    val g = tan(PI * cutoff.coerceIn(10f, rate * 0.45f) / rate).toFloat()
    a1 = 1f / (1f + g * (g + k))
    a2 = g * a1
    a3 = g * a2
  }

  /** Runs one sample through; read [low], [band], [high] after. */
  fun step(x: Float) {
    val v3 = x - ic2
    val v1 = a1 * ic1 + a2 * v3
    val v2 = ic2 + a2 * ic1 + a3 * v3
    ic1 = 2 * v1 - ic1
    ic2 = 2 * v2 - ic2
    low = v2
    band = v1
    high = x - k * v1 - v2
  }
}

/**
 * Splits a channel into lows, mids and highs with 24 dB/octave Linkwitz-Riley crossovers (two
 * Butterworth stages each side), the way a DJ mixer's isolator does, so each band can be faded on
 * its own: the bass of one song swapped for the other's while the rest crosses smoothly.
 */
class Isolator(rate: Int, lowHz: Float = LOW_HZ, highHz: Float = HIGH_HZ) {
  private val lowA = Svf(rate).apply { tune(lowHz) }
  private val lowB = Svf(rate).apply { tune(lowHz) }
  private val restA = Svf(rate).apply { tune(lowHz) }
  private val restB = Svf(rate).apply { tune(lowHz) }
  private val midA = Svf(rate).apply { tune(highHz) }
  private val midB = Svf(rate).apply { tune(highHz) }
  private val topA = Svf(rate).apply { tune(highHz) }
  private val topB = Svf(rate).apply { tune(highHz) }

  /** [x] with each band at its own gain. All gains 1 is an all-pass: the same level, a slightly turned phase. */
  fun process(x: Float, lowGain: Float, midGain: Float, highGain: Float): Float {
    lowA.step(x)
    lowB.step(lowA.low)
    restA.step(x)
    restB.step(restA.high)
    val rest = restB.high
    midA.step(rest)
    midB.step(midA.low)
    topA.step(rest)
    topB.step(topA.high)
    return lowB.low * lowGain + midB.low * midGain + topB.high * highGain
  }

  companion object {
    const val LOW_HZ = 160f
    const val HIGH_HZ = 2_600f
  }
}

/**
 * A bell (peaking) cut or boost at [hz], for ducking the outgoing song's voice band while the
 * incoming one sings. [gainDb] can change per sample.
 */
class Bell(rate: Int, hz: Float, private val q: Float = 1.2f) {
  private val svf = Svf(rate, q).apply { tune(hz) }

  fun process(x: Float, gainDb: Float): Float {
    svf.step(x)
    if (gainDb == 0f) return x
    val a = 10f.pow(gainDb / 20f)
    // The SVF's band output is unity at the centre scaled by 1/Q's k; add (a−1) of it.
    return x + (a - 1f) * svf.band / q
  }
}

/**
 * A tempo-synced echo for letting a song go: what's sent in repeats every [delayFrames], each
 * repeat [feedback] softer and thinner (a high-pass in the loop), so a cut-off phrase rings out
 * on the beat instead of stopping.
 */
class EchoOut(private val delayFrames: Int, private val feedback: Float, rate: Int) {
  private val line = FloatArray(max(1, delayFrames))
  private var at = 0
  private val thin = Svf(rate).apply { tune(350f) }

  fun process(send: Float): Float {
    val out = line[at]
    thin.step(out)
    line[at] = send + thin.high * feedback
    at = (at + 1) % line.size
    return out
  }
}

/** A soft knee above −1 dBFS so a loud moment of two songs together rounds off instead of clipping. */
fun limit(x: Float): Float {
  val t = 0.89f
  val m = abs(x)
  if (m <= t) return x
  return sign(x) * (t + (1f - t) * tanh((m - t) / (1f - t)))
}

/**
 * Time-stretch by WSOLA: windows of the source are overlap-added at a steady output hop while the
 * read position advances by `speed × hop`; each window is nudged (±[SEARCH_MS]) to where it best
 * continues the last one, so the waveform stays continuous and the pitch stays put.
 *
 * [source] is interleaved ([channels]); reading starts at frame [from] and [speed] gives the speed
 * at each output frame. Returns [frames] output frames and, for each output hop, where in the
 * source it was read (frames), so beats can be mapped through the stretch.
 */
fun stretch(source: FloatArray, channels: Int, rate: Int, from: Double, frames: Int, speed: (Int) -> Float): Stretched {
  val window = max(64, (rate * WINDOW_MS / 1_000).toInt() and 1.inv())
  val hop = window / 2
  val search = (rate * SEARCH_MS / 1_000).toInt()
  val hann = FloatArray(window) { (0.5 - 0.5 * cos(2 * PI * it / window)).toFloat() }
  val sourceFrames = source.size / channels
  val out = FloatArray(frames * channels)
  val readAt = DoubleArray(frames / hop + 2)
  fun mono(frame: Int): Float {
    if (frame < 0 || frame >= sourceFrames) return 0f
    var s = 0f
    for (c in 0 until channels) s += source[frame * channels + c]
    return s
  }
  var nominal = from
  var previous = -1
  var k = 0
  var index = 0
  while (k < frames) {
    var start = nominal.toInt()
    if (previous >= 0) {
      // Where the last window would naturally have gone on: match its next half-window.
      val natural = previous + hop
      var best = 0f
      var bestStart = start
      var d = -search
      while (d <= search) {
        val candidate = start + d
        var corr = 0f
        var i = 0
        while (i < hop) {
          corr += mono(candidate + i) * mono(natural + i)
          i += 4
        }
        if (corr > best || d == -search) {
          best = corr
          bestStart = candidate
        }
        d += 2
      }
      start = bestStart
    }
    if (index < readAt.size) readAt[index++] = start.toDouble()
    for (i in 0 until window) {
      val o = k + i
      if (o >= frames) break
      val s = start + i
      if (s < 0 || s >= sourceFrames) continue
      val w = hann[i]
      for (c in 0 until channels) out[o * channels + c] += source[s * channels + c] * w
    }
    previous = start
    nominal += speed(k) * hop
    k += hop
  }
  // The first half-window has only one window under it: make it whole.
  for (i in 0 until min(hop, frames)) {
    val s = from.toInt() + i
    if (s in 0 until sourceFrames) for (c in 0 until channels) out[i * channels + c] = source[s * channels + c]
  }
  return Stretched(out, hop, readAt.copyOf(index))
}

class Stretched(val samples: FloatArray, val hop: Int, val readAt: DoubleArray)

private const val WINDOW_MS = 40.0
private const val SEARCH_MS = 12.0
