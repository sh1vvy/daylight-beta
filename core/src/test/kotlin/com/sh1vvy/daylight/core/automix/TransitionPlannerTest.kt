// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransitionPlannerTest {
  private val rate = 22_050

  /** A beat: a kick (accented on each bar's first beat) and a hat between, over a quiet pad. */
  private fun beat(seconds: Float, bpm: Float, offsetMs: Long = 0, accent: Boolean = true, seed: Int = 1): FloatArray {
    val n = (seconds * rate).toInt()
    val out = FloatArray(n) { 0.02f * sin(2 * PI * 220 * it / rate).toFloat() }
    val random = Random(seed)
    val period = 60f / bpm
    var k = 0
    var t = offsetMs / 1_000f
    while (t < seconds) {
      val start = (t * rate).toInt()
      val loud = if (accent && k % 4 == 0) 1f else 0.6f
      for (i in 0 until (0.15f * rate).toInt()) {
        val at = start + i
        if (at >= n) break
        val x = i.toFloat() / rate
        out[at] += loud * (0.8f * sin(2 * PI * 55 * x).toFloat() * exp(-x * 25) + (if (i < rate / 200) 0.3f * (random.nextFloat() * 2 - 1) else 0f))
      }
      val hat = ((t + period / 2) * rate).toInt()
      for (i in 0 until rate / 50) if (hat + i < n) out[hat + i] += 0.04f * (random.nextFloat() * 2 - 1) * exp(-i.toFloat() / (rate / 300))
      k++
      t += period
    }
    return out
  }

  private fun silence(seconds: Float) = FloatArray((seconds * rate).toInt())

  /** Speech-like: noise in the voice band, opening and closing four times a second, no bass. */
  private fun talk(seconds: Float, seed: Int = 7): FloatArray {
    val random = Random(seed)
    var a = 0f
    var b = 0f
    var c = 0f
    return FloatArray((seconds * rate).toInt()) {
      val x = random.nextFloat() * 2 - 1
      // One-pole filters: a crude band-pass around 300 Hz–3 kHz.
      a += 0.6f * (x - a)
      b += 0.08f * (a - b)
      val high = a - b
      c += 0.08f * (high - c)
      val voice = high - c
      val syllable = 0.5f + 0.5f * sin(2 * PI * 4 * it / rate).toFloat()
      0.5f * voice * syllable * syllable
    }
  }

  private fun join(vararg parts: FloatArray): FloatArray {
    val out = FloatArray(parts.sumOf { it.size })
    var at = 0
    for (p in parts) {
      p.copyInto(out, at)
      at += p.size
    }
    return out
  }

  @Test
  fun findsTheTempoOfClicksAtKnownBpm() {
    for (bpm in listOf(90f, 120f, 128f, 140f)) {
      val a = analyse(beat(30f, bpm), rate, 0, SongPart.HEAD)
      assertEquals(bpm, a.bpm, bpm * 0.02f, "bpm for $bpm")
      assertTrue(a.beatConfidence > 0.4f, "confidence for $bpm: ${a.beatConfidence}")
    }
  }

  @Test
  fun beatsLandOnTheClicksAndTheBarOnTheAccent() {
    val offset = 230L
    val a = analyse(beat(30f, 120f, offset), rate, 0, SongPart.HEAD)
    // Every beat within 25 ms of a click.
    for (b in a.beats) {
      val off = (b - offset).mod(500L)
      assertTrue(off <= 25 || off >= 475, "beat at $b is ${off}ms off the grid")
    }
    // The bar's first beat is an accented click (every 2 s from the offset).
    val first = a.bars().first()
    val intoBar = (first - offset).mod(2_000L)
    assertTrue(intoBar <= 25 || intoBar >= 1_975, "bar starts at $first")
  }

  @Test
  fun silenceHasNoBeatAndIsTrimmed() {
    val quiet = analyse(silence(20f), rate, 0, SongPart.TAIL)
    assertEquals(0f, quiet.bpm)
    val a = analyse(join(silence(3f), beat(20f, 120f)), rate, 10_000, SongPart.HEAD)
    assertEquals(13_000.0, a.soundStartMs.toDouble(), 200.0)
    val b = analyse(join(beat(20f, 120f), silence(5f)), rate, 100_000, SongPart.TAIL)
    assertEquals(120_000.0, b.soundEndMs.toDouble(), 300.0)
  }

  @Test
  fun noiseHasNoClearBeat() {
    val random = Random(3)
    val noise = FloatArray(25 * rate) { 0.3f * (random.nextFloat() * 2 - 1) }
    val a = analyse(noise, rate, 0, SongPart.HEAD)
    assertTrue(a.bpm == 0f || a.beatConfidence < 0.3f, "noise read as ${a.bpm} bpm at ${a.beatConfidence}")
  }

  @Test
  fun aSpokenOpeningIsPassedOver() {
    val a = analyse(join(talk(8f), beat(27f, 120f)), rate, 0, SongPart.HEAD)
    val spoken = assertNotNull(a.spokenUntilMs, "skit not found")
    assertEquals(8_000.0, spoken.toDouble(), 600.0)
    // Music straight away is not a skit.
    assertNull(analyse(beat(35f, 120f), rate, 0, SongPart.HEAD).spokenUntilMs)
  }

  private val songMs = 200_000L

  private fun tail(bpm: Float, end: FloatArray = FloatArray(0)): SongAnalysis {
    val music = beat(30f - end.size.toFloat() / rate, bpm, seed = 2)
    return analyse(join(music, end), rate, songMs - 30_000, SongPart.TAIL)
  }

  private fun head(bpm: Float, start: FloatArray = FloatArray(0)): SongAnalysis =
    analyse(join(start, beat(35f - start.size.toFloat() / rate, bpm, seed = 4)), rate, 0, SongPart.HEAD)

  @Test
  fun clubMatchesBeatsOnBarsAndGlidesTheTempo() {
    val out = tail(120f)
    val into = head(124f)
    val plan = planTransition(Outgoing(songMs, out, null), Incoming(180_000, into, null), AutomixStyle.CLUB)
    assertTrue(plan.beatMatched, plan.describe())
    assertTrue(plan.confident)
    assertEquals(into.bpm / out.bpm, plan.tempo, 0.002f)
    assertTrue(plan.exitMs in out.bars(), "exit ${plan.exitMs} not on a bar")
    assertTrue(plan.entryMs in into.bars(), "entry ${plan.entryMs} not on a bar")
    assertTrue(plan.bassSwap)
    // Whole bars long.
    val bars = plan.blendMs / (into.beatMs * 4)
    assertEquals(Math.round(bars).toDouble(), bars.toDouble(), 0.01)
  }

  @Test
  fun gentleDoesNotStretchAnAudibleTempoChange() {
    val plan = planTransition(Outgoing(songMs, tail(120f), null), Incoming(180_000, head(128f), null), AutomixStyle.GENTLE)
    assertEquals(1f, plan.tempo)
    assertFalse(plan.beatMatched)
  }

  @Test
  fun halfTimeMeetsFullTime() {
    val plan = planTransition(Outgoing(songMs, tail(140f), null), Incoming(180_000, head(71f), null), AutomixStyle.CLUB)
    assertTrue(plan.beatMatched, plan.describe())
    assertEquals(142f / 140f, plan.tempo, 0.01f)
  }

  @Test
  fun neverBlendsAcrossSinging() {
    // The outgoing song sings until 12 s before its end, the incoming from 10 s in.
    val outSung = VocalTrack(listOf(songMs - 30_000 until songMs - 12_000), fromLyrics = true)
    val inSung = VocalTrack(listOf(10_000L until 30_000L), fromLyrics = true)
    for (style in AutomixStyle.entries) {
      val plan = planTransition(Outgoing(songMs, tail(120f), outSung), Incoming(180_000, head(120f), inSung), style)
      var u = 0f
      while (u <= 1f) {
        val tOut = plan.exitMs + (u * plan.blendMs * plan.tempo).toLong()
        val tIn = plan.entryMs + (u * plan.blendMs).toLong()
        val outHeard = plan.outGain(u) > 0.1f && outSung.at(tOut)
        val inHeard = plan.inGain(u) > 0.1f && inSung.at(tIn)
        assertFalse(outHeard && inHeard, "$style: both sing at u=$u · ${plan.describe()}")
        // No line of the outgoing song is being faded out.
        assertFalse(outSung.at(tOut) && plan.outGain(u) < 0.7f, "$style: fades a sung line at u=$u · ${plan.describe()}")
        u += 0.01f
      }
    }
  }

  @Test
  fun aSungOpeningIsNotASkit() {
    val into = analyse(join(talk(8f), beat(27f, 120f)), rate, 0, SongPart.HEAD)
    assertNotNull(into.spokenUntilMs)
    val skipped = planTransition(Outgoing(songMs, tail(120f), null), Incoming(180_000, into, null), AutomixStyle.GENTLE)
    assertTrue(skipped.entryMs >= 7_000, skipped.describe())
    // The lyrics say it's sung from 1 s: it's the song's opening, so it plays.
    val sung = VocalTrack(listOf(1_000L until 7_500L), fromLyrics = true)
    val kept = planTransition(Outgoing(songMs, tail(120f), null), Incoming(180_000, into, sung), AutomixStyle.GENTLE)
    assertTrue(kept.entryMs < 1_000, kept.describe())
  }

  @Test
  fun trailingSilenceIsNotWaitedThrough() {
    val out = tail(120f, end = silence(6f))
    val plan = planTransition(Outgoing(songMs, out, null), Incoming(180_000, head(120f), null), AutomixStyle.GENTLE)
    assertTrue(plan.outEndMs <= out.soundEndMs + 500, "plays ${plan.outEndMs - out.soundEndMs}ms of silence · ${plan.describe()}")
  }

  @Test
  fun leadingSilenceIsSkipped() {
    val into = head(120f, start = silence(4f))
    val plan = planTransition(Outgoing(songMs, tail(120f), null), Incoming(180_000, into, null), AutomixStyle.GENTLE)
    assertTrue(plan.entryMs >= 3_500, plan.describe())
  }

  @Test
  fun withoutAnalysisItIsAPlainBlend() {
    val plan = planTransition(Outgoing(songMs, null, null), Incoming(180_000, null, null), AutomixStyle.CLUB, fallbackMs = 6_000)
    assertFalse(plan.confident)
    assertEquals(songMs - 6_000, plan.exitMs)
    assertEquals(0L, plan.entryMs)
    assertEquals(1f, plan.tempo)
  }

  @Test
  fun aLouderNextSongIsBroughtDown() {
    val out = tail(120f)
    val loud = analyse(beat(35f, 120f, seed = 4).map { it * 3f }.toFloatArray(), rate, 0, SongPart.HEAD)
    val plan = planTransition(Outgoing(songMs, out, null), Incoming(180_000, loud, null), AutomixStyle.GENTLE)
    assertTrue(plan.inGainDb in -6f..-5f, plan.describe())
    assertEquals(0f, plan.outGainDb)
  }

  @Test
  fun analysisSurvivesTheDiskCache() {
    val a = analyse(join(talk(8f), beat(27f, 120f)), rate, 4_000, SongPart.HEAD)
    val b = assertNotNull(SongAnalysis.decode(a.encode()))
    assertEquals(a.part, b.part)
    assertEquals(a.bpm, b.bpm)
    assertEquals(a.beats.toList(), b.beats.toList())
    assertEquals(a.energyDb.toList(), b.energyDb.toList())
    assertEquals(a.spokenUntilMs, b.spokenUntilMs)
    assertEquals(a.shapeMs, b.shapeMs)
    assertNull(SongAnalysis.decode(byteArrayOf(1, 2, 3)))
  }

  @Test
  fun curvesStartAndEndWhereTheyShould() {
    for (curve in Curve.entries) {
      val plan = TransitionPlan(0, 0, 8_000, curve = curve)
      assertEquals(1f, plan.outGain(0f), 1e-4f)
      assertEquals(0f, plan.inGain(0f), 1e-4f)
      assertEquals(0f, plan.outGain(1f), 1e-4f)
      assertEquals(1f, plan.inGain(1f), 1e-4f)
      var last = 2f
      for (i in 0..100) {
        val g = plan.outGain(i / 100f)
        assertTrue(g <= last + 1e-6f)
        last = g
      }
      // Equal power keeps the middle up: no dip.
      if (curve == Curve.SMOOTH) assertTrue(abs(plan.outGain(0.5f) * plan.outGain(0.5f) + plan.inGain(0.5f) * plan.inGain(0.5f) - 1f) < 0.01f)
    }
  }
}
