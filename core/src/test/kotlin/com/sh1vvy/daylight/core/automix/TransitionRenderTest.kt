// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TransitionRenderTest {
  private val rate = 48_000

  /** A stereo click track: a kick-like thump with a noise click on every beat, from [startMs] in its song. */
  private fun clicks(seconds: Float, bpm: Float, startMs: Long = 0, firstBeatMs: Long = startMs): Pcm {
    val n = (seconds * rate).toInt()
    val out = FloatArray(n * 2)
    val random = Random(5)
    val period = 60_000.0 / bpm
    var beat = firstBeatMs.toDouble()
    while (beat < startMs + seconds * 1_000) {
      val at = ((beat - startMs) * rate / 1_000).toInt()
      for (i in 0 until rate / 8) {
        val f = at + i
        if (f < 0 || f >= n) continue
        val x = i.toFloat() / rate
        val v = 0.6f * sin(2 * PI * 55 * x).toFloat() * exp(-x * 25) + if (i < rate / 200) 0.35f * (random.nextFloat() * 2 - 1) else 0f
        out[f * 2] += v
        out[f * 2 + 1] += v
      }
      beat += period
    }
    return Pcm(out, 2, rate, startMs)
  }

  private fun sine(seconds: Float, hz: Double): FloatArray = FloatArray((seconds * rate).toInt()) { 0.5f * sin(2 * PI * hz * it / rate).toFloat() }

  private fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Float = sqrt((from until to).sumOf { (x[it] * x[it]).toDouble() } / (to - from)).toFloat()

  /** Where the clicks start in [samples] (stereo), ms from frame 0: a jump out of quiet. */
  private fun onsets(samples: FloatArray, fromFrame: Int, toFrame: Int): List<Double> {
    val found = ArrayList<Double>()
    var quiet = 0
    for (f in fromFrame until toFrame) {
      val v = abs(samples[f * 2])
      if (v > 0.12f && quiet > rate / 10) {
        found += f * 1_000.0 / rate
        quiet = 0
      }
      quiet = if (v < 0.05f) quiet + 1 else 0
    }
    return found
  }

  @Test
  fun stretchKeepsPitchAndChangesTempo() {
    val tone = sine(4f, 440.0)
    val stretched = stretch(tone, 1, rate, 0.0, (tone.size / 1.05).toInt() - rate / 10, { 1.05f }).samples
    // Pitch: zero crossings per second, middle second.
    var crossings = 0
    for (i in rate until 2 * rate) if ((stretched[i - 1] < 0) != (stretched[i] < 0)) crossings++
    assertEquals(880.0, crossings.toDouble(), 12.0, "pitch moved")
    // Tempo: a 120 BPM track read at ×1.05 has its beats 5% closer.
    val track = clicks(20f, 120f)
    val mono = FloatArray(track.frames) { track.samples[it * 2] }
    val faster = stretch(mono, 1, rate, 0.0, (mono.size / 1.05).toInt() - rate, { 1.05f }).samples
    assertEquals(126f, analyse(faster, rate, 0, SongPart.HEAD).bpm, 1.5f)
  }

  @Test
  fun stretchAtOneIsTheSource() {
    val tone = sine(2f, 330.0)
    val same = stretch(tone, 1, rate, 0.0, rate, { 1f }).samples
    var worst = 0f
    for (i in 0 until rate) worst = maxOf(worst, abs(same[i] - tone[i]))
    assertTrue(worst < 0.02f, "differs by $worst")
  }

  @Test
  fun isolatorCutsTheBassAndKeepsTheRest() {
    fun through(x: FloatArray, low: Float): FloatArray {
      val iso = Isolator(rate)
      return FloatArray(x.size) { iso.process(x[it], low, 1f, 1f) }
    }
    val bass = sine(1f, 55.0)
    val voice = sine(1f, 1_000.0)
    val skip = rate / 4
    assertTrue(rms(through(bass, 0f), skip) < rms(bass, skip) * 0.1f, "bass not cut")
    assertEquals(rms(voice, skip), rms(through(voice, 0f), skip), rms(voice, skip) * 0.12f)
    assertEquals(rms(bass, skip), rms(through(bass, 1f), skip), rms(bass, skip) * 0.05f)
  }

  @Test
  fun limiterNeverClips() {
    for (x in listOf(-4f, -1.2f, -0.5f, 0f, 0.5f, 0.95f, 1.5f, 9f)) {
      val y = limit(x)
      assertTrue(abs(y) <= 1f)
      if (abs(x) < 0.89f) assertEquals(x, y)
    }
  }

  @Test
  fun beatsMeetThroughAGlide() {
    // 120 BPM out, 123.6 BPM in: the outgoing glides ×1.03 over 4 s, then every beat lands on the incoming's.
    val songMs = 200_000L
    val out = clicks(30f, 120f, startMs = songMs - 30_000)
    val inBpm = 123.6f
    val silentIn = Pcm(FloatArray(40 * rate * 2), 2, rate, 0)
    val plan = TransitionPlan(exitMs = 190_000, entryMs = 0, blendMs = 7_767, tempo = inBpm / 120f, curve = Curve.CLUB, bassSwap = true, beatMatched = true, glideMs = 4_000)
    val r = renderTransition(plan, out, silentIn, null, 500f)
    assertEquals(4_000L * rate / 1_000, r.incomingFrame.toLong())
    // The outgoing's clicks during the first part of the blend (still at full level).
    val heard = onsets(r.samples, r.incomingFrame - rate / 20, r.incomingFrame + (rate * 3.5).toInt())
    assertTrue(heard.size >= 3, "clicks: $heard")
    val beat = 60_000.0 / inBpm
    val blendMs = r.incomingFrame * 1_000.0 / rate
    for (t in heard) {
      val off = ((t - blendMs) % beat + beat) % beat
      val miss = minOf(off, beat - off)
      assertTrue(miss < 20.0, "click at ${t - blendMs} ms is $miss ms off the incoming's beat")
    }
  }

  @Test
  fun afterTheBlendItIsTheIncomingAsItIs() {
    val out = clicks(30f, 120f, startMs = 170_000)
    val into = clicks(40f, 120f)
    val plan = TransitionPlan(exitMs = 190_000, entryMs = 1_000, blendMs = 8_000, curve = Curve.SMOOTH, bassSwap = true)
    val r = renderTransition(plan, out, into, null, 500f)
    val from = r.blendEndFrame + rate / 10
    for (f in from until r.frames step 997) {
      val inFrame = into.frameAt(plan.entryMs.toDouble()).toInt() + (f - r.incomingFrame)
      assertEquals(into.samples[inFrame * 2], r.samples[f * 2], 1e-4f, "frame $f")
    }
    // And before the exit it starts as the outgoing itself.
    val startFrame = out.frameAt(r.startMs.toDouble()).toInt()
    assertEquals(out.samples[startFrame * 2], r.samples[0], 1e-4f)
  }

  @Test
  fun aLoopGoesRoundSeamlessly() {
    val out = clicks(10f, 120f, startMs = 0)
    val looped = loopOut(out, 6_000, 2_000, 14_000)
    assertEquals(14 * rate, looped.frames)
    // Beyond the song, the loop's bars repeat: frame at 9.3 s equals the one at 7.3 s.
    val a = (9.3 * rate).toInt()
    val b = (7.3 * rate).toInt()
    assertEquals(looped.samples[b * 2], looped.samples[a * 2], 1e-6f)
  }
}
