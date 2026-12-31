// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Broadcast audio processing and synthesized radio acoustics for Daylight FM:
 * 1. Studio microphone DSP chain ([processVoice]): 75 Hz rumble high-pass, 175 Hz close-mic
 *    proximity warmth, 3.8 kHz broadcast articulation lift, and soft-knee broadcast compression
 *    so the host's voice sits with warm, even studio presence over a ducked song.
 * 2. Station ID sweeper bed ([withSweeperBed]): lays a subtle, warm FM synth chord stinger under
 *    short station idents ("daylight FM. Music in a new light.") with a short pre-roll and tail.
 * 3. Analog FM dial lock-in sweep ([tuningSweepFile]): a brief (~380 ms) band-passed FM tuner
 *    whisper that locks into the stereo carrier when tuning into a station.
 */
internal object RadioAudio {
  private const val SAMPLE_RATE = 24_000
  private const val WAV_HEADER_BYTES = 44

  /**
   * Runs a broadcast studio microphone chain over [samples] (in-place and returned):
   * - 2nd-order Butterworth high-pass at 75 Hz
   * - Peaking EQ +3.0 dB at 175 Hz (Q = 0.85) for studio proximity warmth
   * - Peaking EQ +2.4 dB at 3800 Hz (Q = 1.0) for broadcast clarity over music beds
   * - Envelope-following broadcast compressor + soft-saturation limiter targeting -1.5 dBFS peak
   */
  fun processVoice(samples: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
    if (samples.isEmpty()) return samples
    val hp = Biquad.highPass(sampleRate.toDouble(), 75.0, 0.707)
    val warm = Biquad.peaking(sampleRate.toDouble(), 175.0, 0.85, 3.0)
    val presence = Biquad.peaking(sampleRate.toDouble(), 3800.0, 1.0, 2.4)

    // Pass 1: EQ filtering and RMS measurement
    var sumSq = 0.0
    for (i in samples.indices) {
      val x = presence.step(warm.step(hp.step(samples[i].toDouble()))).toFloat()
      samples[i] = x
      sumSq += x * x
    }
    val rms = sqrt(sumSq / samples.size).toFloat().coerceAtLeast(1e-4f)
    // Bring input to a consistent pre-compressor drive level
    val preGain = (0.18f / rms).coerceIn(0.6f, 2.8f)

    // Pass 2: Broadcast envelope compressor (fast 4 ms attack, smooth 110 ms release, 3:1 ratio)
    val attackCoeff = exp(-1.0 / (sampleRate * 0.004)).toFloat()
    val releaseCoeff = exp(-1.0 / (sampleRate * 0.110)).toFloat()
    val threshold = 0.20f
    var env = 0f
    var peak = 1e-4f
    for (i in samples.indices) {
      val x = samples[i] * preGain
      val rect = abs(x)
      env = if (rect > env) attackCoeff * env + (1f - attackCoeff) * rect else releaseCoeff * env + (1f - releaseCoeff) * rect
      val gain =
        if (env > threshold) {
          // 3:1 compression above threshold in linear domain
          val compressed = threshold + (env - threshold) * 0.35f
          compressed / env
        } else 1f
      // Gentle broadcast tape-style saturation
      val y = tanh((x * gain * 1.35f).toDouble()).toFloat()
      samples[i] = y
      if (abs(y) > peak) peak = abs(y)
    }

    // Final normalize to -1.2 dBFS (0.87f) so every voice clip sits evenly over the ducked music
    val norm = (0.87f / peak).coerceIn(0.5f, 2.2f)
    for (i in samples.indices) {
      samples[i] = (samples[i] * norm).coerceIn(-0.98f, 0.98f)
    }
    return samples
  }

  /**
   * Wraps a processed short station ident [voice] in a warm, subtle FM synthesizer sweeper bed
   * (220 ms chord swell before the voice, soft pad underneath, 380 ms resonant tail after).
   */
  fun withSweeperBed(voice: FloatArray, seed: Int = 0, sampleRate: Int = SAMPLE_RATE): FloatArray {
    if (voice.isEmpty()) return voice
    val preSamples = (sampleRate * 0.22).toInt()
    val postSamples = (sampleRate * 0.38).toInt()
    val total = preSamples + voice.size + postSamples
    val out = FloatArray(total)

    // Warm major-9th / sus2 broadcast stinger chord frequencies (in Hz), shifted subtly by seed
    val transpose =
      when (abs(seed) % 4) {
        0 -> 1.0 // F major 9
        1 -> 1.12246 // G major 9
        2 -> 0.89089 // Eb major 9
        else -> 1.25992 // A major 9
      }
    val freqs = doubleArrayOf(174.61 * transpose, 261.63 * transpose, 329.63 * transpose, 392.00 * transpose, 523.25 * transpose)
    val amps = doubleArrayOf(0.32, 0.26, 0.20, 0.14, 0.08)

    for (i in 0 until total) {
      val t = i.toDouble() / sampleRate
      // Envelope: rises in pre-roll, ducks gently while the voice speaks, swells slightly into the tail fade-out
      val env =
        when {
          i < preSamples -> {
            val u = i.toDouble() / preSamples
            u * u * (3.0 - 2.0 * u) * 0.14
          }
          i < preSamples + voice.size -> 0.075
          else -> {
            val u = 1.0 - (i - preSamples - voice.size).toDouble() / postSamples
            u * u * 0.13
          }
        }
      var pad = 0.0
      for (k in freqs.indices) {
        val f = freqs[k]
        // Slight detuned chorus pair for warm analog width
        pad += amps[k] * (sin(2.0 * PI * f * t) + 0.5 * sin(2.0 * PI * (f * 1.003) * t + k))
      }
      // Subtle 2-note chime bell on the pre-roll & tail
      val chimeFreq = if (i < preSamples + voice.size / 2) freqs[3] * 2.0 else freqs[4] * 2.0
      val chimeEnv =
        if (i < preSamples) exp(-t * 9.0) * 0.06
        else if (i >= preSamples + voice.size) exp(-(t - (preSamples + voice.size).toDouble() / sampleRate) * 7.0) * 0.07
        else 0.0
      val bed = (pad * env + sin(2.0 * PI * chimeFreq * t) * chimeEnv).toFloat()
      val v = if (i in preSamples until (preSamples + voice.size)) voice[i - preSamples] else 0f
      out[i] = (v + bed).coerceIn(-0.98f, 0.98f)
    }
    return out
  }

  /**
   * Returns a cached 360 ms WAV file with a subtle analog FM tuner lock-in sound (warm band-passed
   * static whisper + soft carrier lock chime) played when tuning into a station.
   */
  fun tuningSweepFile(cacheDir: File): File? {
    val file = File(cacheDir, "radio-fm-tune-v1.wav")
    if (file.isFile && file.length() > WAV_HEADER_BYTES) return file
    return runCatching {
      val durationSec = 0.36
      val count = (SAMPLE_RATE * durationSec).toInt()
      val samples = FloatArray(count)
      val rng = Random(1024)
      val bp1 = Biquad.peaking(SAMPLE_RATE.toDouble(), 1100.0, 1.8, 8.0)
      val hp = Biquad.highPass(SAMPLE_RATE.toDouble(), 220.0, 0.707)
      for (i in 0 until count) {
        val t = i.toDouble() / SAMPLE_RATE
        val u = i.toDouble() / count
        // Quick analog static whisper that fades out as the carrier locks in
        val staticEnv = sin(u * PI).pow(1.6) * (1.0 - u * 0.65) * 0.085
        val noise = hp.step(bp1.step((rng.nextDouble() * 2.0 - 1.0))) * staticEnv
        // Soft FM carrier lock sweep (pitch glides from 680 Hz to 880 Hz and vanishes)
        val sweepFreq = 680.0 + 200.0 * u * u
        val sweepEnv = sin(u * PI).pow(2.0) * 0.045
        val lock = sin(2.0 * PI * sweepFreq * t) * sweepEnv
        samples[i] = (noise + lock).toFloat().coerceIn(-0.95f, 0.95f)
      }
      writePcmWav(file, samples, SAMPLE_RATE)
      file
    }.getOrNull()
  }

  fun writePcmWav(file: File, samples: FloatArray, sampleRate: Int = SAMPLE_RATE) {
    val tmp = File(file.parentFile, "${file.name}.tmp")
    RandomAccessFile(tmp, "rw").use { raf ->
      raf.setLength(0L)
      val dataBytes = samples.size * 2
      val header =
        ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
          put("RIFF".toByteArray(Charsets.US_ASCII))
          putInt(36 + dataBytes)
          put("WAVE".toByteArray(Charsets.US_ASCII))
          put("fmt ".toByteArray(Charsets.US_ASCII))
          putInt(16)
          putShort(1)
          putShort(1)
          putInt(sampleRate)
          putInt(sampleRate * 2)
          putShort(2)
          putShort(16)
          put("data".toByteArray(Charsets.US_ASCII))
          putInt(dataBytes)
        }
      raf.write(header.array())
      val buf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
      for (s in samples) {
        val pcm16 = (s.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        buf.putShort(pcm16)
      }
      raf.write(buf.array())
    }
    tmp.renameTo(file)
  }

  private class Biquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
  ) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun step(x: Double): Double {
      val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
      x2 = x1
      x1 = x
      y2 = y1
      y1 = y
      return y
    }

    companion object {
      fun highPass(fs: Double, f0: Double, q: Double): Biquad {
        val w0 = 2.0 * PI * f0 / fs
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        val b0 = ((1.0 + cosW) / 2.0) / a0
        val b1 = -(1.0 + cosW) / a0
        val b2 = ((1.0 + cosW) / 2.0) / a0
        val a1 = (-2.0 * cosW) / a0
        val a2 = (1.0 - alpha) / a0
        return Biquad(b0, b1, b2, a1, a2)
      }

      fun peaking(fs: Double, f0: Double, q: Double, dbGain: Double): Biquad {
        val a = 10.0.pow(dbGain / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        val b0 = (1.0 + alpha * a) / a0
        val b1 = (-2.0 * cosW) / a0
        val b2 = (1.0 - alpha * a) / a0
        val a1 = (-2.0 * cosW) / a0
        val a2 = (1.0 - alpha / a) / a0
        return Biquad(b0, b1, b2, a1, a2)
      }
    }
  }
}
