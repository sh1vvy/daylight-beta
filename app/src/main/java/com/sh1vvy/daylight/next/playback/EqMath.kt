// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The equalizer's maths, kept free of Android so it can be tested on its own: second-order
 * filters from Robert Bristow-Johnson's "Audio EQ Cookbook" (the formulas are public; this is our
 * own code), the curve they draw together, and the headroom that keeps a boost from clipping.
 */

internal enum class BandShape { LOW_SHELF, PEAK, HIGH_SHELF }

/** One filter: where it sits, how far it lifts or cuts, and how wide it is (for a shelf, its slope). */
internal data class EqBand(val shape: BandShape, val hz: Float, val gainDb: Float, val q: Float) {
  fun clamped() = copy(hz = hz.coerceIn(Eq.MIN_HZ, Eq.MAX_HZ), gainDb = gainDb.coerceIn(-Eq.MAX_GAIN_DB, Eq.MAX_GAIN_DB), q = q.coerceIn(Eq.MIN_Q, Eq.MAX_Q))
}

/** A whole sound: the bands and the preamp in front of them. */
internal data class EqCurve(val bands: List<EqBand>, val preampDb: Float = 0f) {
  val flat: Boolean
    get() = preampDb == 0f && bands.all { it.gainDb == 0f }

  /** The bands' combined lift or cut at [hz], in dB, before the preamp. */
  fun responseDb(hz: Double, rate: Int = Eq.REFERENCE_RATE): Double {
    val c = DoubleArray(5)
    var sum = 0.0
    for (band in bands) {
      if (band.gainDb == 0f) continue
      Rbj.design(band.shape, band.hz.toDouble(), band.gainDb.toDouble(), band.q.toDouble(), rate, c)
      sum += Rbj.magnitudeDb(c, hz, rate)
    }
    return sum
  }

  /** The loudest point of the curve with the preamp, in dB (≥ 0 means it could clip). */
  fun peakDb(rate: Int = Eq.REFERENCE_RATE): Double {
    if (bands.none { it.gainDb > 0f }) return preampDb.toDouble()
    var peak = Double.NEGATIVE_INFINITY
    for (i in 0 until PEAK_POINTS) peak = max(peak, responseDb(Eq.logHz(i / (PEAK_POINTS - 1f)), rate))
    // The grid can step over a narrow peak; look at each boost's own centre too.
    for (band in bands) if (band.gainDb > 0f) peak = max(peak, responseDb(band.hz.toDouble(), rate))
    return peak + preampDb
  }

  /** What the output is turned down by so the curve's peak lands at 0 dB: never a boost. */
  fun headroomDb(rate: Int = Eq.REFERENCE_RATE): Double = -max(0.0, peakDb(rate))

  /** The level everything leaves at: the preamp plus the automatic headroom, in dB. */
  fun outputDb(rate: Int = Eq.REFERENCE_RATE): Double = preampDb + headroomDb(rate)

  private companion object {
    const val PEAK_POINTS = 160
  }
}

internal object Eq {
  const val MIN_HZ = 20f
  const val MAX_HZ = 20_000f
  const val MAX_GAIN_DB = 12f
  const val MIN_Q = .3f
  const val MAX_Q = 8f
  const val MAX_PREAMP_DB = 12f
  /** The rate the curve is drawn and its headroom judged at; playback designs for its own. */
  const val REFERENCE_RATE = 48_000
  /** The most bands one sound can have. */
  const val MAX_BANDS = 10

  /** The eight bands as they start: a low shelf, six peaks an octave or so apart, a high shelf. */
  val defaultBands =
    listOf(
      EqBand(BandShape.LOW_SHELF, 60f, 0f, .71f),
      EqBand(BandShape.PEAK, 150f, 0f, 1f),
      EqBand(BandShape.PEAK, 400f, 0f, 1f),
      EqBand(BandShape.PEAK, 1_000f, 0f, 1f),
      EqBand(BandShape.PEAK, 2_400f, 0f, 1f),
      EqBand(BandShape.PEAK, 5_000f, 0f, 1f),
      EqBand(BandShape.PEAK, 9_000f, 0f, 1f),
      EqBand(BandShape.HIGH_SHELF, 12_000f, 0f, .71f),
    )

  val Flat = EqCurve(defaultBands)

  /** A frequency for [t] in 0..1 along a log axis from 20 Hz to 20 kHz. */
  fun logHz(t: Float): Double = MIN_HZ * (MAX_HZ / MIN_HZ).toDouble().pow(t.toDouble())

  /** Where [hz] sits on that axis, 0..1. */
  fun logT(hz: Double): Float = (ln(hz / MIN_HZ) / ln((MAX_HZ / MIN_HZ).toDouble())).toFloat()
}

/** The cookbook's biquads, normalised so a0 = 1: [b0, b1, b2, a1, a2]. */
internal object Rbj {
  fun design(shape: BandShape, hz: Double, gainDb: Double, q: Double, rate: Int, out: DoubleArray) {
    // Keep clear of Nyquist, where the formulas fold over (a 20 kHz shelf at 44.1 kHz).
    val f = hz.coerceIn(10.0, rate * .45)
    val a = 10.0.pow(gainDb / 40.0)
    val w = 2.0 * PI * f / rate
    val cw = cos(w)
    val alpha = sin(w) / (2.0 * q)
    val b0: Double
    val b1: Double
    val b2: Double
    val a0: Double
    val a1: Double
    val a2: Double
    when (shape) {
      BandShape.PEAK -> {
        b0 = 1 + alpha * a
        b1 = -2 * cw
        b2 = 1 - alpha * a
        a0 = 1 + alpha / a
        a1 = -2 * cw
        a2 = 1 - alpha / a
      }
      BandShape.LOW_SHELF -> {
        val s = 2 * sqrt(a) * alpha
        b0 = a * ((a + 1) - (a - 1) * cw + s)
        b1 = 2 * a * ((a - 1) - (a + 1) * cw)
        b2 = a * ((a + 1) - (a - 1) * cw - s)
        a0 = (a + 1) + (a - 1) * cw + s
        a1 = -2 * ((a - 1) + (a + 1) * cw)
        a2 = (a + 1) + (a - 1) * cw - s
      }
      BandShape.HIGH_SHELF -> {
        val s = 2 * sqrt(a) * alpha
        b0 = a * ((a + 1) + (a - 1) * cw + s)
        b1 = -2 * a * ((a - 1) + (a + 1) * cw)
        b2 = a * ((a + 1) + (a - 1) * cw - s)
        a0 = (a + 1) - (a - 1) * cw + s
        a1 = 2 * ((a - 1) - (a + 1) * cw)
        a2 = (a + 1) - (a - 1) * cw - s
      }
    }
    out[0] = b0 / a0
    out[1] = b1 / a0
    out[2] = b2 / a0
    out[3] = a1 / a0
    out[4] = a2 / a0
  }

  /** |H(e^jw)| at [hz] for normalised coefficients, in dB. */
  fun magnitudeDb(c: DoubleArray, hz: Double, rate: Int): Double {
    val w = 2.0 * PI * hz / rate
    val c1 = cos(w)
    val c2 = cos(2 * w)
    val num = c[0] * c[0] + c[1] * c[1] + c[2] * c[2] + 2 * (c[0] * c[1] + c[1] * c[2]) * c1 + 2 * c[0] * c[2] * c2
    val den = 1 + c[3] * c[3] + c[4] * c[4] + 2 * (c[3] + c[3] * c[4]) * c1 + 2 * c[4] * c2
    return 10 * log10(max(num, 1e-30) / max(den, 1e-30))
  }
}
