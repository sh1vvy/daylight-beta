// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** What the equalizer plays now, as one immutable value the audio threads pick up. */
internal class EqSound(val curve: EqCurve, /** Preamp plus automatic headroom, dB. */ val outputDb: Double)

/** The one live state every player's equalizer reads (the music player and Automix's tail). */
internal class EqLive {
  /** What plays; null with the equalizer off. */
  @Volatile var sound: EqSound? = null

  /**
   * Bit-perfect output: the processors step out of the chain entirely from the next stream they
   * are configured for, and touch nothing.
   */
  @Volatile var bypass = false
}

/**
 * Daylight's equalizer, inside Media3's audio chain, so it sounds the same on every phone, over
 * Bluetooth, and in both players. Up to [MAX_BANDS] biquads in series (transposed direct form II,
 * in double), then the output level.
 *
 * Changes never jump: each band's gain, frequency (on a log scale) and Q glide toward what was
 * asked with a ~35 ms time constant, the filters are redesigned every [BLOCK] frames while they
 * move, and the output level is interpolated sample by sample. A band at 0 dB is skipped (its
 * filter is then exactly transparent), and with everything flat and settled the audio is copied
 * straight through.
 *
 * Takes 16-bit or float PCM at any rate and channel count; anything else passes untouched.
 */
@UnstableApi
internal class EqualizerProcessor(private val live: EqLive) : BaseAudioProcessor() {
  private var rate = 48_000
  private var channels = 2
  private var float = false
  private var smoothing = 0.0
  /** The last [EqSound] taken up; a sentinel before the first. */
  private var seen: Any? = Unseen

  // Per band: the shape playing, the shape and values asked for, the values now (dB, ln Hz, ln Q).
  private val shape = Array(MAX_BANDS) { BandShape.PEAK }
  private val wantShape = Array(MAX_BANDS) { BandShape.PEAK }
  private val wantGain = DoubleArray(MAX_BANDS)
  private val wantF = DoubleArray(MAX_BANDS) { ln(1_000.0) }
  private val wantQ = DoubleArray(MAX_BANDS)
  private val gain = DoubleArray(MAX_BANDS)
  private val f = DoubleArray(MAX_BANDS) { ln(1_000.0) }
  private val q = DoubleArray(MAX_BANDS)
  private var wantOut = 0.0
  private var out = 0.0
  /** The output level now, and where the current block slides it to (linear). */
  private var outLinear = 1.0
  private var outNext = 1.0

  private val coef = DoubleArray(MAX_BANDS * 5)
  private var z = DoubleArray(MAX_BANDS * 2 * 2)
  private val active = IntArray(MAX_BANDS)
  private var activeCount = 0
  private var settled = true
  /** Frames into the current block. */
  private var phase = 0
  private val scratch = DoubleArray(5)
  private var work = DoubleArray(0)
  private var shorts = ShortArray(0)
  private var floats = FloatArray(0)

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    val encoding = inputAudioFormat.encoding
    if (live.bypass || (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT)) return AudioProcessor.AudioFormat.NOT_SET
    return inputAudioFormat
  }

  override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
    if (!isActive) return
    rate = inputAudioFormat.sampleRate
    channels = inputAudioFormat.channelCount
    float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
    smoothing = 1 - exp(-BLOCK / (TAU_S * rate))
    if (z.size < MAX_BANDS * channels * 2) z = DoubleArray(MAX_BANDS * channels * 2)
    // A flush is a seam anyway (a seek, a new stream): start right at what's asked, from silence.
    seen = Unseen
    take(snap = true)
    z.fill(0.0)
    phase = 0
  }

  override fun onReset() {
    seen = Unseen
    z.fill(0.0)
    phase = 0
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val bytes = inputBuffer.remaining()
    if (bytes == 0) return
    val output = replaceOutputBuffer(bytes)
    take(snap = false)
    if (settled && activeCount == 0 && outLinear == 1.0 && outNext == 1.0) {
      output.put(inputBuffer).flip()
      return
    }
    val frames = bytes / (channels * (if (float) 4 else 2))
    val count = frames * channels
    // Whole buffers in and out at once, and each band run over a block in locals: the costly
    // part is the per-sample call, not the arithmetic.
    if (work.size < count) work = DoubleArray(count)
    if (float) {
      if (floats.size < count) floats = FloatArray(count)
      inputBuffer.slice().order(ByteOrder.nativeOrder()).asFloatBuffer().get(floats, 0, count)
      for (i in 0 until count) work[i] = floats[i].toDouble()
    } else {
      if (shorts.size < count) shorts = ShortArray(count)
      inputBuffer.slice().order(ByteOrder.nativeOrder()).asShortBuffer().get(shorts, 0, count)
      for (i in 0 until count) work[i] = shorts[i] * (1 / 32_768.0)
    }
    inputBuffer.position(inputBuffer.position() + count * (if (float) 4 else 2))
    var done = 0
    while (done < frames) {
      if (phase == 0) step()
      val n = minOf(BLOCK - phase, frames - done)
      val from = done * channels
      val to = from + n * channels
      for (k in 0 until activeCount) {
        val ci = active[k] * 5
        val b0 = coef[ci]
        val b1 = coef[ci + 1]
        val b2 = coef[ci + 2]
        val a1 = coef[ci + 3]
        val a2 = coef[ci + 4]
        for (ch in 0 until channels) {
          val zi = (active[k] * channels + ch) * 2
          var z1 = z[zi]
          var z2 = z[zi + 1]
          var i = from + ch
          while (i < to) {
            val x = work[i]
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            work[i] = y
            i += channels
          }
          // Long silence would otherwise leave the filters ringing down into denormals.
          z[zi] = if (abs(z1) < 1e-20) 0.0 else z1
          z[zi + 1] = if (abs(z2) < 1e-20) 0.0 else z2
        }
      }
      // The output level slides linearly across the block toward where [step] put it.
      val slope = (outNext - outLinear) / (BLOCK - phase)
      var g = outLinear
      var i = from
      while (i < to) {
        g += slope
        for (ch in 0 until channels) work[i + ch] *= g
        i += channels
      }
      outLinear = g
      phase += n
      done += n
      if (phase >= BLOCK) {
        phase = 0
        outLinear = outNext
      }
    }
    if (float) {
      for (i in 0 until count) floats[i] = work[i].toFloat()
      output.asFloatBuffer().put(floats, 0, count)
    } else {
      for (i in 0 until count) {
        val v = (work[i] * 32_768.0).roundToInt()
        shorts[i] = (if (v > 32_767) 32_767 else if (v < -32_768) -32_768 else v).toShort()
      }
      output.asShortBuffer().put(shorts, 0, count)
    }
    output.position(count * (if (float) 4 else 2))
    // A partial frame can't happen in PCM, but never leave input unread.
    if (inputBuffer.hasRemaining()) output.put(inputBuffer)
    output.flip()
  }

  /** Picks up a new [EqSound] if there is one: new targets, or (on a flush) new values outright. */
  private fun take(snap: Boolean) {
    val sound = live.sound
    if (sound === seen && !snap) return
    seen = sound
    val bands = sound?.curve?.bands.orEmpty()
    for (b in 0 until MAX_BANDS) {
      val band = bands.getOrNull(b)
      if (band != null) {
        wantShape[b] = band.shape
        wantGain[b] = band.gainDb.toDouble()
        wantF[b] = ln(band.hz.toDouble())
        wantQ[b] = ln(band.q.toDouble())
      } else {
        wantGain[b] = 0.0
      }
    }
    wantOut = sound?.outputDb ?: 0.0
    settled = false
    if (snap) {
      for (b in 0 until MAX_BANDS) {
        shape[b] = wantShape[b]
        gain[b] = wantGain[b]
        f[b] = wantF[b]
        q[b] = wantQ[b]
      }
      out = wantOut
      outNext = 10.0.pow(out / 20)
      outLinear = outNext
      redesign()
      settled = true
    }
  }

  /** One block's glide toward the targets, and the filters redesigned for where it lands. */
  private fun step() {
    if (settled) return
    var moving = false
    for (b in 0 until MAX_BANDS) {
      // A band changing shape fades to 0 dB first, swaps there (where both shapes are
      // transparent), then rises into its new self.
      val target = if (shape[b] != wantShape[b]) 0.0 else wantGain[b]
      gain[b] = approach(gain[b], target, GAIN_EPS)
      f[b] = approach(f[b], wantF[b], LOG_EPS)
      q[b] = approach(q[b], wantQ[b], LOG_EPS)
      if (shape[b] != wantShape[b] && gain[b] == 0.0) shape[b] = wantShape[b]
      if (gain[b] != wantGain[b] || f[b] != wantF[b] || q[b] != wantQ[b] || shape[b] != wantShape[b]) moving = true
    }
    out = approach(out, wantOut, GAIN_EPS)
    if (out != wantOut) moving = true
    outNext = 10.0.pow(out / 20)
    redesign()
    if (!moving) settled = true
  }

  private fun approach(now: Double, target: Double, eps: Double): Double {
    val next = now + (target - now) * smoothing
    return if (abs(target - next) < eps) target else next
  }

  private fun redesign() {
    activeCount = 0
    for (b in 0 until MAX_BANDS) {
      if (gain[b] == 0.0) {
        // Transparent: skipped, and its memory cleared so it rejoins cleanly.
        for (ch in 0 until channels) {
          z[(b * channels + ch) * 2] = 0.0
          z[(b * channels + ch) * 2 + 1] = 0.0
        }
        continue
      }
      Rbj.design(shape[b], exp(f[b]), gain[b], exp(q[b]), rate, scratch)
      scratch.copyInto(coef, b * 5)
      active[activeCount++] = b
    }
  }

  companion object {
    const val MAX_BANDS = Eq.MAX_BANDS
    /** Frames between filter redesigns while values glide: 0.7 ms at 44.1 kHz. */
    const val BLOCK = 32
    const val TAU_S = .035
    const val GAIN_EPS = 5e-4
    const val LOG_EPS = 1e-4
    private val Unseen = Any()
  }
}

/** The phone's audio sink with the equalizer in its chain: Media3's default sink otherwise. */
@UnstableApi
internal fun equalizedSink(context: android.content.Context, live: EqLive, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
  androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
    .setEnableFloatOutput(enableFloatOutput)
    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
    .setAudioProcessors(arrayOf(EqualizerProcessor(live)))
    .build()
