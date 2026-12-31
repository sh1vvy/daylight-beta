// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Automix's bass swap: a high-pass on the outgoing song (the crossfade's tail player) that sweeps
 * up as the next song's bass arrives, so the two basses never pile up. [cutoffHz] 0 passes
 * everything untouched. Set from any thread; it moves to a new cutoff over one buffer.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class BassSwap : BaseAudioProcessor() {
  @Volatile var cutoffHz = 0f

  private var rate = 0
  private var channels = 0
  private var float = false
  // Two cascaded biquads (24 dB/octave), state per channel: x1 x2 y1 y2 for each stage.
  private var state = FloatArray(0)
  private var applied = 0f

  override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(input)
    rate = input.sampleRate
    channels = input.channelCount
    float = input.encoding == C.ENCODING_PCM_FLOAT
    return input
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val bytes = inputBuffer.remaining()
    if (bytes == 0) return
    val out = replaceOutputBuffer(bytes)
    val target = cutoffHz
    if (target <= 0f && applied <= 0f) {
      out.put(inputBuffer).flip()
      return
    }
    if (state.size != channels * 8) state = FloatArray(channels * 8)
    if (applied <= 0f) state.fill(0f)
    val frames = bytes / (channels * if (float) 4 else 2)
    val from = if (applied <= 0f) target else applied
    val input = inputBuffer.order(ByteOrder.nativeOrder())
    out.order(ByteOrder.nativeOrder())
    // Coefficients move across the buffer in a few steps, so a sweep has no zipper.
    val steps = 4
    val per = (frames + steps - 1) / steps
    var frame = 0
    for (step in 0 until steps) {
      val hz = from + (target - from) * (step + 1) / steps
      val c = coefficients(maxOf(hz, 10f))
      val end = minOf(frames, frame + per)
      while (frame < end) {
        for (ch in 0 until channels) {
          var x = if (float) input.float else input.short / 32_768f
          val s = ch * 8
          for (stage in 0..1) {
            val o = s + stage * 4
            val y = c[0] * x + c[1] * state[o] + c[2] * state[o + 1] - c[3] * state[o + 2] - c[4] * state[o + 3]
            state[o + 1] = state[o]
            state[o] = x
            state[o + 3] = state[o + 2]
            state[o + 2] = y
            x = y
          }
          if (float) out.putFloat(x) else out.putShort((x * 32_767f).coerceIn(-32_768f, 32_767f).toInt().toShort())
        }
        frame++
      }
    }
    applied = target
    out.flip()
  }

  /** RBJ high-pass, Q = 1/√2: b0 b1 b2 a1 a2 (a0 normalised). */
  private fun coefficients(hz: Float): FloatArray {
    val w = 2 * PI * hz.coerceAtMost(rate * 0.45f) / rate
    val alpha = sin(w) / (2 * (1 / sqrt(2.0)))
    val cosw = cos(w)
    val a0 = 1 + alpha
    return floatArrayOf(
      ((1 + cosw) / 2 / a0).toFloat(),
      (-(1 + cosw) / a0).toFloat(),
      ((1 + cosw) / 2 / a0).toFloat(),
      (-2 * cosw / a0).toFloat(),
      ((1 - alpha) / a0).toFloat(),
    )
  }

  override fun onFlush() {
    state.fill(0f)
  }

  override fun onReset() {
    state = FloatArray(0)
    applied = 0f
    cutoffHz = 0f
  }
}
