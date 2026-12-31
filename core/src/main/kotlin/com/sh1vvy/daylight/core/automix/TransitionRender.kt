// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Decoded audio: interleaved floats in −1..1, [channels] wide, starting at [startMs] in its song. */
class Pcm(val samples: FloatArray, val channels: Int, val rate: Int, val startMs: Long, val startUs: Long = startMs * 1_000) {
  val frames: Int
    get() = samples.size / channels

  /** The frame (fractional) at [ms] in the song. */
  fun frameAt(ms: Double): Double = (ms * 1_000 - startUs) * rate / 1_000_000.0
}

/**
 * A change of song, ready to play: [samples] replace the outgoing song from [startMs] (its media
 * time) on, frame for frame while it's still the stream ([outgoingFrames]); from
 * [incomingFrame] on, the incoming song is heard from [entryMs], and past [blendEndFrame] it's
 * the incoming alone, as it really sounds, so the real stream can take over anywhere after.
 */
class Rendered(
  val samples: FloatArray,
  val channels: Int,
  val rate: Int,
  val startMs: Long,
  val outgoingFrames: Int,
  val incomingFrame: Int,
  val entryMs: Long,
  val blendEndFrame: Int,
) {
  val frames: Int
    get() = samples.size / channels

  /** The incoming song's media time at [frame] (≥ [incomingFrame]), µs. */
  fun incomingUsAt(frame: Long): Long = entryMs * 1_000 + (frame - incomingFrame) * 1_000_000 / rate
}

/**
 * Renders [plan]: the outgoing song ([out], which must cover from the glide's start to the end of
 * the blend) and the incoming ([into], from its start past the blend) mixed the way a DJ mixer
 * would, sample for sample:
 *
 * - The outgoing song glides to the plan's tempo over the bars before the exit (time-stretched,
 *   pitch kept) and holds it, so its beats meet the incoming's on the plan's bar.
 * - Each song runs through a three-band isolator: mids and highs cross by the plan's curves, the
 *   lows are swapped (one bass at a time).
 * - While the incoming song sings, the outgoing's voice band is ducked.
 * - With [TransitionPlan.echo], the outgoing's last phrase is sent into a beat-timed echo as it's cut.
 * - With a loop, the outgoing's last clean bar repeats under the incoming once its own audio runs out.
 * - A soft limiter keeps two loud songs together from clipping.
 *
 * [inSung] says where the incoming song is sung. [outBeatMs] is the outgoing's beat (for the echo).
 * Both songs must share a sample rate and channel count.
 */
fun renderTransition(plan: TransitionPlan, out: Pcm, into: Pcm, inSung: VocalTrack?, outBeatMs: Float, marginMs: Long = MARGIN_MS): Rendered {
  require(out.rate == into.rate && out.channels == into.channels) { "formats differ" }
  val rate = out.rate
  val ch = out.channels
  val glideFrames = (plan.glideMs * rate / 1_000).toInt()
  val blendFrames = max(1, (plan.blendMs * rate / 1_000).toInt())
  val marginFrames = (marginMs * rate / 1_000).toInt()
  val total = glideFrames + blendFrames + marginFrames
  // The glide eases 1 → tempo; on average it reads (1 + tempo)/2 of real time.
  val glideContentMs = plan.glideMs * (1.0 + plan.tempo) / 2.0
  val startMs = (plan.exitMs - glideContentMs).roundToLong()

  // The outgoing source, looped past its own audio if the plan says so.
  val source = plan.loopFromMs?.let { loopFrom -> loopOut(out, loopFrom, plan.loopMs, plan.outEndMs + 2_000) } ?: out
  val speed = { k: Int ->
    if (k < glideFrames) 1f + (plan.tempo - 1f) * ease(k.toFloat() / glideFrames) else plan.tempo
  }
  val outFrames = glideFrames + blendFrames
  val stretched = stretch(source.samples, ch, rate, source.frameAt(startMs.toDouble()), outFrames, speed).samples

  val samples = FloatArray(total * ch)
  val outIso = Array(ch) { Isolator(rate) }
  val inIso = Array(ch) { Isolator(rate) }
  val duck = Array(ch) { Bell(rate, DUCK_HZ) }
  val echoDelay = ((outBeatMs / plan.tempo) * 0.75f * rate / 1_000).roundToInt().coerceAtLeast(1)
  val echo = if (plan.echo) Array(ch) { EchoOut(echoDelay, 0.5f, rate) } else null
  val entryFrame = into.frameAt(plan.entryMs.toDouble()).roundToInt()
  val fade = (rate * 0.03).toInt()
  var duckDb = 0f
  val duckStep = 9f / (rate * 0.15f)
  for (k in 0 until total) {
    val u = ((k - glideFrames).toFloat() / blendFrames).coerceIn(0f, 1f)
    val inBlend = k >= glideFrames
    val tInMs = plan.entryMs + (k - glideFrames).toLong() * 1_000 / rate
    // Duck the outgoing's voice band while the incoming sings (eased in and out over 150 ms).
    val wantDuck = if (inBlend && u < 1f && inSung?.at(tInMs) == true) -DUCK_DB else 0f
    duckDb = if (duckDb > wantDuck) max(wantDuck, duckDb - duckStep) else min(wantDuck, duckDb + duckStep)
    val gOut = if (!inBlend) 1f else plan.outGain(u)
    val lowsOut = if (!inBlend) 1f else plan.outLows(u)
    val gIn = if (!inBlend) 0f else plan.inGain(u)
    val lowsIn = if (!inBlend) 0f else 1f - plan.outLows(u)
    val dry = if (plan.echo) 1f - ease(((u - 0.78f) / 0.07f).coerceIn(0f, 1f)) else 1f
    val send = if (plan.echo) ease(((u - 0.6f) / 0.15f).coerceIn(0f, 1f)) * (1f - ease(((u - 0.8f) / 0.05f).coerceIn(0f, 1f))) else 0f
    for (c in 0 until ch) {
      var mixed = 0f
      if (k < outFrames) {
        val raw = stretched[k * ch + c]
        var o = outIso[c].process(raw, gOut * lowsOut, gOut, gOut)
        o = duck[c].process(o, duckDb)
        // In from the real song without a seam: the isolator's phase turn fades in over 30 ms.
        if (k < fade) {
          val t = k.toFloat() / fade
          o = raw * (1f - t) + o * t
        }
        mixed += o * dry
        echo?.let { mixed += it[c].process(o * send) }
      } else {
        echo?.let { mixed += it[c].process(0f) }
      }
      if (inBlend) {
        val f = entryFrame + (k - glideFrames)
        val raw = if (f in 0 until into.frames) into.samples[f * ch + c] else 0f
        val processed = inIso[c].process(raw, gIn * lowsIn, gIn, gIn)
        // Past the blend, back to the song's own samples (fading the isolator's phase turn out), so
        // the real stream can take over anywhere after.
        val afterBlend = k - glideFrames - blendFrames
        mixed +=
          when {
            afterBlend < 0 -> processed
            afterBlend < fade -> processed + (raw - processed) * afterBlend / fade
            else -> raw
          }
      }
      samples[k * ch + c] = limit(mixed)
    }
  }
  return Rendered(samples, ch, rate, startMs, outFrames, glideFrames, plan.entryMs, glideFrames + blendFrames)
}

/**
 * [out] with the loop [loopFromMs]..+[loopMs] repeated after it until [untilMs], each seam
 * crossfaded over 8 ms so the repeat is heard as the groove going round, not a click.
 */
internal fun loopOut(out: Pcm, loopFromMs: Long, loopMs: Long, untilMs: Long): Pcm {
  val ch = out.channels
  val from = out.frameAt(loopFromMs.toDouble()).roundToInt().coerceIn(0, out.frames)
  val len = (loopMs * out.rate / 1_000).toInt()
  if (len <= 0 || from + len > out.frames) return out
  val loopEnd = from + len
  val wanted = out.frameAt(untilMs.toDouble()).roundToInt()
  if (wanted <= loopEnd) return out
  val seam = (out.rate * 0.008).toInt()
  val result = FloatArray(wanted * ch)
  System.arraycopy(out.samples, 0, result, 0, loopEnd * ch)
  var at = loopEnd
  while (at < wanted) {
    for (i in 0 until len) {
      val o = at + i
      if (o >= wanted) break
      for (c in 0 until ch) {
        var x = out.samples[(from + i) * ch + c]
        // Crossfade the loop's head with what would have followed its tail.
        if (i < seam && loopEnd + i < out.frames) {
          val t = i.toFloat() / seam
          x = out.samples[(loopEnd + i) * ch + c] * (1f - t) + x * t
        }
        result[o * ch + c] = x
      }
    }
    at += len
  }
  return Pcm(result, ch, out.rate, out.startMs, out.startUs)
}

private fun ease(x: Float): Float = x * x * (3f - 2f * x)

/** The incoming song alone, unprocessed, after the blend: room for the real stream to catch up. */
const val MARGIN_MS = 8_000L
private const val DUCK_HZ = 1_200f
private const val DUCK_DB = 9f
