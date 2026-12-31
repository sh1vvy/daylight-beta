// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/** How Automix moves between songs. */
enum class AutomixStyle {
  /** Longer, softer blends at a quiet moment; a song's tempo is only nudged when the beats nearly agree. */
  GENTLE,
  /** A DJ's change: beat-matched on the bar, the outgoing song's tempo glided to the next one's, bass swapped. */
  CLUB,
}

/** Where a song is sung, ms: from its timed lyrics (sure) or from the sound (a guess). */
class VocalTrack(val intervals: List<LongRange>, val fromLyrics: Boolean) {
  fun at(ms: Long): Boolean = intervals.any { ms in it }

  companion object {
    /** Singing guessed from the sound of [analysis] (slots that sound like a voice). */
    fun guessed(analysis: SongAnalysis): VocalTrack {
      val runs = ArrayList<LongRange>()
      var from = -1
      for (i in 0..analysis.slots) {
        val sung = i < analysis.slots && analysis.voice[i] >= 0.5f
        if (sung && from < 0) from = i
        if (!sung && from >= 0) {
          if (i - from >= 3) runs += analysis.startMs + from * SongAnalysis.SLOT_MS until analysis.startMs + i * SongAnalysis.SLOT_MS
          from = -1
        }
      }
      return VocalTrack(runs, fromLyrics = false)
    }
  }
}

/**
 * Where these lyrics are sung: each timed word (joined across breaths under [JOIN_MS]), or each
 * timed line when only lines are timed, backing vocals included. Null for untimed lyrics.
 */
fun com.sh1vvy.daylight.core.Lyrics.sung(): VocalTrack? {
  if (timing == com.sh1vvy.daylight.core.LyricsTiming.NONE) return null
  val spans = ArrayList<LongRange>()
  fun add(line: com.sh1vvy.daylight.core.LyricLine) {
    if (line.text.isBlank()) return
    if (line.words.isNotEmpty()) line.words.filter { it.endMs > it.startMs && it.text.isNotBlank() }.forEach { spans += it.startMs until it.endMs }
    else if (line.endMs > line.startMs) spans += line.startMs until line.endMs
    line.background?.let(::add)
  }
  lines.forEach(::add)
  if (spans.isEmpty()) return null
  spans.sortBy { it.first }
  val merged = ArrayList<LongRange>()
  for (span in spans) {
    val last = merged.lastOrNull()
    if (last != null && span.first <= last.last + JOIN_MS) merged[merged.size - 1] = last.first..maxOf(last.last, span.last)
    else merged += span
  }
  return VocalTrack(merged, fromLyrics = true)
}

private const val JOIN_MS = 350L

/** The song going out: its length, what was heard of its ending, and where it's sung. */
class Outgoing(val durationMs: Long, val tail: SongAnalysis?, val vocals: VocalTrack?)

/** The song coming in. */
class Incoming(val durationMs: Long, val head: SongAnalysis?, val vocals: VocalTrack?)

/** The gain shape across a blend. */
enum class Curve {
  /** Equal power on an eased clock: neither song dips in the middle. */
  SMOOTH,
  /** The next song comes up over the first 60%, the last one leaves over the last 60% (with the bass swapped). */
  CLUB,
}

/**
 * One change of song. At [exitMs] in the outgoing song the incoming one is at [entryMs]; over
 * [blendMs] (real time, the incoming song's) the two cross by [curve]. The outgoing song plays at
 * [tempo] through the blend (and glides there before it), so its beats land on the incoming's.
 */
data class TransitionPlan(
  val exitMs: Long,
  val entryMs: Long,
  val blendMs: Long,
  val tempo: Float = 1f,
  val curve: Curve = Curve.SMOOTH,
  /** Whether the outgoing song's bass is filtered away as the incoming's arrives. */
  val bassSwap: Boolean = false,
  /** Loudness make-up (never a boost): the incoming song's level, then the outgoing's, during the blend. */
  val inGainDb: Float = 0f,
  val outGainDb: Float = 0f,
  /** True when the two songs' beats are lined up (and must be kept lined up while they play together). */
  val beatMatched: Boolean = false,
  /** False when the songs couldn't be heard well enough and this is a plain blend. */
  val confident: Boolean = false,
  /** How long (real time) the outgoing song glides to [tempo] before the blend; 0 without a stretch. */
  val glideMs: Long = 0L,
  /** Whether the outgoing song's last phrase is let go into a beat-timed echo. */
  val echo: Boolean = false,
  /** An outgoing bar (or two) looped under the incoming when the outgoing runs out first, ms; null for none. */
  val loopFromMs: Long? = null,
  val loopMs: Long = 0L,
  val reason: String = "",
) {
  /** Where the outgoing song falls silent. */
  val outEndMs: Long
    get() = exitMs + (blendMs * tempo).roundToLong()

  /** The outgoing song's gain at [u] (0..1 through the blend). */
  fun outGain(u: Float): Float {
    val x = u.coerceIn(0f, 1f)
    val base =
      when (curve) {
        Curve.SMOOTH -> cos(ease(x) * PI / 2).toFloat()
        Curve.CLUB -> cos(((x - 0.4f) / 0.6f).coerceIn(0f, 1f) * PI / 2).toFloat()
      }
    return base * gain(outGainDb * min(1f, x / 0.3f))
  }

  /** The incoming song's gain at [u]. */
  fun inGain(u: Float): Float {
    val x = u.coerceIn(0f, 1f)
    val base =
      when (curve) {
        Curve.SMOOTH -> sin(ease(x) * PI / 2).toFloat()
        Curve.CLUB -> sin((x / 0.6f).coerceIn(0f, 1f) * PI / 2).toFloat()
      }
    // The make-up lets go across the blend, so the incoming ends at its own level.
    return base * gain(inGainDb * (1f - ease(x)))
  }

  /**
   * The share of the outgoing song's lows still in at [u] (the incoming's is the rest): the bass
   * swap. A club change swaps on the middle of the blend in a beat or so; a gentle one hands over slowly.
   */
  fun outLows(u: Float): Float {
    if (!bassSwap) return 1f
    val (at, width) = if (curve == Curve.CLUB) 0.5f to 0.08f else 0.5f to 0.4f
    return 1f - ease(((u - (at - width / 2)) / width).coerceIn(0f, 1f))
  }

  /** The high-pass on the outgoing song at [u], Hz (0 = none): the bass swap. */
  fun highPassHz(u: Float): Float {
    if (!bassSwap) return 0f
    val (from, to) = if (curve == Curve.CLUB) 0.35f to 0.6f else 0.3f to 0.8f
    val x = ((u - from) / (to - from)).coerceIn(0f, 1f)
    if (x <= 0f) return 0f
    // Logarithmic: equal steps in pitch.
    return (HP_FROM_HZ * (HP_TO_HZ / HP_FROM_HZ).pow(ease(x)))
  }

  /** One line for the logs. */
  fun describe(): String =
    "exit=${exitMs}ms entry=${entryMs}ms blend=${blendMs}ms tempo=${"%.3f".format(tempo)} glide=${glideMs}ms curve=$curve " +
      "${if (echo) "echo " else ""}${loopFromMs?.let { "loop=$it+${loopMs}ms " } ?: ""}" +
      "bassSwap=$bassSwap in=${"%.1f".format(inGainDb)}dB out=${"%.1f".format(outGainDb)}dB beat=$beatMatched sure=$confident · $reason"

  private companion object {
    const val HP_FROM_HZ = 30f
    const val HP_TO_HZ = 320f
  }
}

/**
 * Plans the change from [outgoing] to [incoming], the way a careful DJ would: leave on a phrase
 * where the beat is clear, come in on the next song's bar, never across someone singing, and keep
 * as much of both songs as the blend allows. Every candidate (exit, entry, length) is played
 * through in 100 ms steps and scored; the cheapest wins. Without enough to go on it's a plain
 * blend of [fallbackMs] with the silences trimmed.
 */
fun planTransition(
  outgoing: Outgoing,
  incoming: Incoming,
  style: AutomixStyle,
  avoidVocals: Boolean = true,
  fallbackMs: Long = 6_000L,
  /** The most the outgoing song's tempo may be changed, as a fraction; null for the style's own limit. */
  maxStretch: Float? = null,
  /** Sees every candidate and its cost (for tuning). */
  trace: ((TransitionPlan, Float) -> Unit)? = null,
): TransitionPlan {
  val tail = outgoing.tail
  val head = incoming.head
  val outVocals = outgoing.vocals ?: tail?.let(VocalTrack::guessed)
  val inVocals = incoming.vocals ?: head?.let(VocalTrack::guessed)
  val outEnd = min(outgoing.durationMs, tail?.soundEndMs ?: outgoing.durationMs)
  // A "spoken" opening with lyrics in it is sung: it's part of the song, not a skit to pass over.
  val spoken = head?.spokenUntilMs?.takeIf { until -> incoming.vocals?.fromLyrics != true || incoming.vocals.intervals.none { it.first < until } }
  val inBase = max(head?.soundStartMs ?: 0L, spoken ?: 0L)
  if (tail == null && head == null) return plain(outEnd, 0L, fallbackMs, "not analysed")

  val match = tempoMatch(tail, head, style, maxStretch)
  val makeup = makeup(tail, head)
  val bassy = bassHeavy(tail) && bassHeavy(head)
  val weights = Weights(style, avoidVocals)
  val scorer = Scorer(tail, head, outVocals, inVocals, outEnd, inBase, weights)

  var best: Scored? = null
  fun consider(
    exit: Long, entry: Long, blend: Long, tempo: Float, beat: Boolean, curve: Curve, swap: Boolean, bonus: Float, why: String,
    glide: Long = 0L, loop: Pair<Long, Long>? = null, echo: Boolean = false,
  ) {
    if (blend < MIN_BLEND_MS) return
    val earliest = tail?.startMs ?: (outgoing.durationMs - 30_000L)
    if (exit < earliest || exit - glide * (1 + tempo) / 2 < earliest + 100) return
    if (loop == null && exit + blend * tempo > outgoing.durationMs) return
    if (entry < 0 || entry + blend > incoming.durationMs) return
    val plan =
      TransitionPlan(exit, entry, blend, tempo, curve, swap, makeup.first, makeup.second, beat, true, glide, echo, loop?.first, loop?.second ?: 0L, why)
    val cost = scorer.cost(plan) - bonus
    trace?.invoke(plan, cost)
    if (best == null || cost < best!!.cost) best = Scored(plan, cost)
  }

  if (match != null && tail != null && head != null) {
    // Beat-matched: out on a bar, in on a bar, a whole number of bars long.
    val outBars = tail.bars()
    val inBars = head.bars()
    val barMs = head.beatMs * 4
    val lengths = if (style == AutomixStyle.CLUB) listOf(4, 8, 16) else listOf(4, 8)
    // The outgoing glides to the new tempo over the bars before the exit (a DJ's pitch fader).
    val glideFor = if (match == 1f) 0L else (tail.beatMs * if (style == AutomixStyle.CLUB) 8 else 16).toLong()
    val loops = loops(tail, outVocals, outEnd)
    for ((oi, exit) in outBars.withIndex()) {
      val phrase = novelty(tail, exit, tail.beatMs * 4)
      for ((ii, entry) in inBars.withIndex()) {
        if (entry < inBase - 250 || entry > inBase + MAX_INTRO_SKIP_MS) continue
        val inPhrase = if (ii == 0 || ii % 8 == 0) 1f else if (ii % 4 == 0) 0.5f else 0f
        val clarity = tail.clarityAt(exit) + head.clarityAt(entry)
        for (bars in lengths) {
          val blend = (bars * barMs).toLong()
          if (blend !in MIN_BLEND_MS..MAX_BLEND_MS) continue
          val bonus = weights.phrase * phrase + weights.inPhrase * inPhrase + weights.clarity * clarity + weights.beatMatched
          // Room for the glide before the exit, else a shorter one (or none: the tempo steps).
          val glide = glideFor.coerceAtMost(((exit - tail.startMs - 200) * 2 / (1 + match)).toLong()).let { if (it < 1_000) 0L else it }
          // The outgoing runs out before the blend ends: its last clean bars go round under the incoming.
          val loop = if (exit + blend * match > outEnd - 100) loops.lastOrNull { it.first + it.second <= outEnd && it.first > exit - 1 } ?: continue else null
          val why = "beat ${"%.1f".format(tail.bpm)}→${"%.1f".format(head.bpm)} bar $oi→$ii, $bars bars"
          consider(exit, entry, blend, match, true, if (style == AutomixStyle.CLUB) Curve.CLUB else Curve.SMOOTH,
            swap = true, bonus = bonus, why = if (loop != null) "$why, looped" else why, glide = glide, loop = loop)
        }
      }
    }
  }
  // Free (not on the beat): the moment and the length, on a 250 ms grid.
  val lengths = if (style == AutomixStyle.CLUB) listOf(4_000L, 6_000L, 8_000L) else listOf(5_000L, 7_000L, 9_000L, 12_000L)
  // Club, tempos that won't meet: the outgoing is echoed out on its own beat and the next comes in clean.
  val echoOut = style == AutomixStyle.CLUB && tail != null && tail.bpm > 0f && tail.beatConfidence >= MIN_BEAT_CONFIDENCE
  val exitFrom = tail?.startMs ?: (outEnd - fallbackMs)
  val entries = linkedSetOf(inBase, head?.soundStartMs ?: 0L).filter { it >= 0 }
  var exit = exitFrom
  while (exit <= outEnd) {
    for (entry in entries) for (blend in lengths) {
      consider(exit, entry, blend, 1f, false, if (echoOut) Curve.CLUB else Curve.SMOOTH, swap = true, bonus = 0f,
        why = if (echoOut) "echo out, ${blend / 1_000}s" else "free, ${blend / 1_000}s", echo = echoOut)
    }
    exit += 250
  }
  val chosen = best ?: return plain(outEnd, inBase, fallbackMs, "nothing fitted")
  // A beat-matched club change that cuts a still-busy outgoing lets it go into an echo.
  val busyCut = style == AutomixStyle.CLUB && chosen.plan.beatMatched && chosen.plan.loopFromMs == null && scorer.busyAt(chosen.plan.outEndMs)
  return chosen.plan.copy(confident = tail != null && head != null, echo = chosen.plan.echo || busyCut)
}

/**
 * Stretches of the outgoing's last bars that could loop under the incoming: one or two whole bars,
 * nobody singing, at the song's full level. Latest last.
 */
private fun loops(tail: SongAnalysis, vocals: VocalTrack?, outEnd: Long): List<Pair<Long, Long>> {
  val bars = tail.bars()
  val barMs = tail.beatMs * 4
  val body = tail.energyDb.sorted().let { it[it.size * 3 / 4] }
  val found = ArrayList<Pair<Long, Long>>()
  for (start in bars) for (count in listOf(2, 1)) {
    val len = (barMs * count).toLong()
    if (start + len > outEnd) continue
    var t = start
    var clean = true
    while (t < start + len) {
      if (vocals?.at(t) == true || tail.energyAt(t) < body - 6f) {
        clean = false
        break
      }
      t += SongAnalysis.SLOT_MS
    }
    if (clean) {
      found += start to len
      break
    }
  }
  return found.sortedBy { it.first }
}

private class Scored(val plan: TransitionPlan, val cost: Float)

/** A plain blend ending where the outgoing song falls silent, the incoming coming in at its first sound. */
private fun plain(outEnd: Long, entry: Long, blend: Long, why: String): TransitionPlan =
  TransitionPlan(exitMs = (outEnd - blend).coerceAtLeast(0), entryMs = entry, blendMs = blend, confident = false, reason = "plain: $why")

/**
 * The speed the outgoing song plays at so its beat meets the incoming's: its tempo times the speed
 * equals the incoming's, or twice or half it (a half-time song meets a full-time one). Null unless
 * both beats are clear and the change is small enough for the style to hide.
 */
private fun tempoMatch(tail: SongAnalysis?, head: SongAnalysis?, style: AutomixStyle, maxStretch: Float?): Float? {
  if (tail == null || head == null || tail.bpm <= 0f || head.bpm <= 0f) return null
  if (tail.beatConfidence < MIN_BEAT_CONFIDENCE || head.beatConfidence < MIN_BEAT_CONFIDENCE) return null
  val most = maxStretch ?: if (style == AutomixStyle.CLUB) CLUB_STRETCH else GENTLE_STRETCH
  return listOf(1f, 2f, 0.5f).map { k -> head.bpm * k / tail.bpm }.filter { abs(it - 1f) <= most }.minByOrNull { abs(it - 1f) }
}

/** Never a boost: the louder side comes down to the quieter during the blend, by up to 6 dB. */
private fun makeup(tail: SongAnalysis?, head: SongAnalysis?): Pair<Float, Float> {
  if (tail == null || head == null || tail.loudnessDb <= SongAnalysis.SILENT_DB || head.loudnessDb <= SongAnalysis.SILENT_DB) return 0f to 0f
  val delta = head.loudnessDb - tail.loudnessDb
  if (abs(delta) < 1f) return 0f to 0f
  return if (delta > 0) -min(delta, 6f) to 0f else 0f to -min(-delta, 6f)
}

private fun bassHeavy(a: SongAnalysis?): Boolean {
  if (a == null) return false
  val body = a.energyDb.filter { it > SongAnalysis.SILENT_DB + 1 }.sorted().let { if (it.isEmpty()) return false else it[it.size * 3 / 4] }
  val bass = a.lowDb.sorted()[a.lowDb.size * 3 / 4]
  return bass > body - 8f
}

/** How much the music changes at [ms] (the level and bass two bars before against two after), 0..1. */
private fun novelty(a: SongAnalysis, ms: Long, barMs: Float): Float {
  val span = (barMs * 2).toLong()
  fun mean(from: Long, to: Long, f: (Long) -> Float): Float {
    var s = 0f
    var c = 0
    var t = from
    while (t < to) {
      s += f(t)
      c++
      t += SongAnalysis.SLOT_MS
    }
    return if (c == 0) 0f else s / c
  }
  if (ms - span < a.startMs || ms + span > a.endMs) return 0.3f
  val level = abs(mean(ms, ms + span, a::energyAt) - mean(ms - span, ms, a::energyAt))
  val bass = abs(mean(ms, ms + span, a::lowAt) - mean(ms - span, ms, a::lowAt))
  return ((level + bass) / 12f).coerceIn(0f, 1f)
}

private class Weights(style: AutomixStyle, avoidVocals: Boolean) {
  val skipOut = if (style == AutomixStyle.CLUB) 0.35f else 1.0f
  val skipIn = if (style == AutomixStyle.CLUB) 0.5f else 1.2f
  val clash = if (avoidVocals) 6f else 0.8f
  val fadeVoice = if (avoidVocals) 4f else 0.6f
  val quietVoice = if (avoidVocals) 2f else 0.3f
  val guessed = 0.4f
  val mud = if (style == AutomixStyle.CLUB) 0.4f else 1.0f
  val dead = 3f
  val dip = 3f
  val preferred = if (style == AutomixStyle.CLUB) 8_000L else 8_000L
  val length = 0.15f
  val phrase = if (style == AutomixStyle.CLUB) 2.5f else 1.2f
  val inPhrase = if (style == AutomixStyle.CLUB) 1.0f else 0.5f
  val clarity = if (style == AutomixStyle.CLUB) 1.5f else 0.6f
  val beatMatched = if (style == AutomixStyle.CLUB) 2.5f else 0.8f
}

/** Plays a plan through, 100 ms at a time, and adds up what a listener would mind. */
private class Scorer(
  val tail: SongAnalysis?,
  val head: SongAnalysis?,
  val outVocals: VocalTrack?,
  val inVocals: VocalTrack?,
  val outEnd: Long,
  val inBase: Long,
  val w: Weights,
) {
  private val outBody = body(tail)
  private val inBody = body(head)
  private val outLow = lowBody(tail)
  private val inLow = lowBody(head)

  fun cost(plan: TransitionPlan): Float {
    var cost = 0f
    val steps = max(1, (plan.blendMs / STEP_MS).toInt())
    val dt = STEP_MS / 1_000f
    for (s in 0..steps) {
      val u = s.toFloat() / steps
      val tIn = plan.entryMs + (u * plan.blendMs).toLong()
      val tOut = looped(plan, plan.exitMs + (u * plan.blendMs * plan.tempo).toLong())
      val gOut = plan.outGain(u)
      val gIn = plan.inGain(u)
      val vOut = sung(outVocals, tail, tOut)
      val vIn = sung(inVocals, head, tIn)
      cost += w.clash * vOut * vIn * gOut * gIn * dt
      // A line still being sung while it's faded away.
      if (gOut in 0.05f..0.7f) cost += w.fadeVoice * vOut * dt
      // A line starting in the next song before it's really heard.
      if (gIn < 0.5f) cost += w.quietVoice * vIn * (1f - gIn) * dt
      val lowOut = level(tail, tOut, outLow, low = true)
      val lowIn = level(head, tIn, inLow, low = true)
      val swap = if (plan.bassSwap) (1f - plan.highPassHz(u) / 320f).coerceIn(0f, 1f) else 1f
      cost += w.mud * lowOut * lowIn * gOut * gIn * swap * dt
      val heardOut = level(tail, tOut, outBody, low = false) * gOut
      val heardIn = level(head, tIn, inBody, low = false) * gIn
      if (heardOut + heardIn < 0.15f) cost += w.dead * dt
      // A dip: together, less than one song at full (the outgoing gone quiet while the next is still low).
      val together = kotlin.math.sqrt(heardOut * heardOut + heardIn * heardIn)
      if (together < 0.75f) cost += w.dip * (0.75f - together) * dt
    }
    // A sung line cut by the end of the blend.
    if (outVocals != null && plan.loopFromMs == null && outVocals.at(plan.outEndMs)) cost += (if (outVocals.fromLyrics) 3f else 1f) * w.fadeVoice
    // What's never heard: the outgoing song after the blend, the incoming before its entry.
    cost += w.skipOut * content(tail, plan.outEndMs, outEnd, outBody)
    cost += w.skipIn * content(head, inBase, plan.entryMs, inBody)
    cost += w.length * abs(plan.blendMs - w.preferred) / 1_000f
    return cost
  }

  /** Where [ms] really is in the outgoing song once its loop is going round. */
  private fun looped(plan: TransitionPlan, ms: Long): Long {
    val from = plan.loopFromMs ?: return ms
    val end = from + plan.loopMs
    return if (ms < end || plan.loopMs <= 0) ms else from + (ms - end) % plan.loopMs
  }

  /** Whether the outgoing song is still going full at [ms] (cutting it there wants an echo). */
  fun busyAt(ms: Long): Boolean = level(tail, ms, outBody, low = false) > 0.7f

  private fun sung(vocals: VocalTrack?, a: SongAnalysis?, ms: Long): Float {
    if (vocals == null) return 0f
    if (!vocals.at(ms)) return 0f
    return if (vocals.fromLyrics) 1f else w.guessed * (a?.voiceAt(ms) ?: 1f).coerceAtLeast(0.5f)
  }

  /** The level at [ms] against the song's body, 0 (30 dB under) to 1 (at it). Unknown: as loud as the body. */
  private fun level(a: SongAnalysis?, ms: Long, body: Float, low: Boolean): Float {
    if (a == null || ms < a.startMs || ms >= a.endMs) return 1f
    val db = if (low) a.lowAt(ms) else a.energyAt(ms)
    return ((db - (body - 30f)) / 30f).coerceIn(0f, 1f)
  }

  /** Seconds of music, weighted by how loud, between [from] and [to]. */
  private fun content(a: SongAnalysis?, from: Long, to: Long, body: Float): Float {
    if (to <= from) return 0f
    if (a == null) return (to - from) / 1_000f
    var sum = 0f
    var t = from
    while (t < to) {
      sum += level(a, t, body, low = false)
      t += SongAnalysis.SLOT_MS
    }
    return sum * SongAnalysis.SLOT_MS / 1_000f
  }

  private fun body(a: SongAnalysis?): Float = a?.energyDb?.sorted()?.let { it[it.size * 3 / 4] } ?: 0f

  private fun lowBody(a: SongAnalysis?): Float = a?.lowDb?.sorted()?.let { it[it.size * 3 / 4] } ?: 0f

  private companion object {
    const val STEP_MS = 100L
  }
}

private fun ease(x: Float): Float = x * x * (3f - 2f * x)

private fun gain(db: Float): Float = exp(db / 20f * ln(10f))

private const val MIN_BLEND_MS = 2_500L
private const val MAX_BLEND_MS = 24_000L
/** At most this much of the incoming song's opening is passed over to land on its bar. */
private const val MAX_INTRO_SKIP_MS = 12_000L
private const val MIN_BEAT_CONFIDENCE = 0.3f
private const val CLUB_STRETCH = 0.08f
private const val GENTLE_STRETCH = 0.03f
