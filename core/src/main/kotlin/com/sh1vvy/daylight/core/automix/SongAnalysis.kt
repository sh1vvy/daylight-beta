// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Which end of a song was listened to: its opening (it's coming in) or its ending (it's going out). */
enum class SongPart {
  HEAD,
  TAIL,
}

/**
 * What Automix knows about one end of a song, from listening to it (see [analyse]). Every time is
 * a position in the song, in ms. The envelopes are one value per [SLOT_MS] from [startMs].
 */
class SongAnalysis(
  val part: SongPart,
  val startMs: Long,
  val endMs: Long,
  /** Loudness of each slot, dB below full scale. */
  val energyDb: FloatArray,
  /** The kick and bass (below ~150 Hz), dB. */
  val lowDb: FloatArray,
  /** How likely a voice is in each slot, 0..1, from the sound alone (lyrics are better; see [VocalTrack]). */
  val voice: FloatArray,
  /** Beats per minute, 0 when no steady beat was found. */
  val bpm: Float,
  /** How sure the beat is, 0..1: how much stronger the onsets are on the grid than off it. */
  val beatConfidence: Float,
  /** Every beat in the clip, ms. */
  val beats: LongArray,
  /** Index into [beats] of the first bar's first beat; bars are four beats. */
  val downbeat: Int,
  /** How clearly each beat is heard, 0..1. */
  val beatStrength: FloatArray,
  /** Gated loudness of the music's body, dB (an RMS gated like BS.1770, without its K filter). */
  val loudnessDb: Float,
  /** First and last moment with sound (the clip's silence trimmed). */
  val soundStartMs: Long,
  val soundEndMs: Long,
  /** HEAD: where the song reaches its full level. TAIL: where it starts to fade for good, if it fades. */
  val shapeMs: Long?,
  /** HEAD: the end of a spoken opening (a skit, a dialogue) before the music starts; null when there's none. */
  val spokenUntilMs: Long?,
) {
  val slots: Int
    get() = energyDb.size

  fun slotAt(ms: Long): Int = ((ms - startMs) / SLOT_MS).toInt()

  fun energyAt(ms: Long): Float = energyDb.getOrElse(slotAt(ms)) { SILENT_DB }

  fun lowAt(ms: Long): Float = lowDb.getOrElse(slotAt(ms)) { SILENT_DB }

  fun voiceAt(ms: Long): Float = voice.getOrElse(slotAt(ms)) { 0f }

  /** The bar starts (every fourth beat from [downbeat]). */
  fun bars(): LongArray {
    if (bpm <= 0f || beats.isEmpty()) return LongArray(0)
    return (downbeat until beats.size step 4).map { beats[it] }.toLongArray()
  }

  /** The beat period, ms (0 without a beat). */
  val beatMs: Float
    get() = if (bpm > 0f) 60_000f / bpm else 0f

  /** How clear the beat is around [ms] (the strengths of the beats within a bar either side). */
  fun clarityAt(ms: Long): Float {
    if (bpm <= 0f || beats.isEmpty()) return 0f
    val reach = (beatMs * 4).toLong()
    var sum = 0f
    var n = 0
    for (i in beats.indices) if (abs(beats[i] - ms) <= reach) {
      sum += beatStrength[i]
      n++
    }
    return if (n == 0) 0f else beatConfidence * (sum / n)
  }

  /** For the disk cache; [decode] reads it back. */
  fun encode(): ByteArray {
    val bytes = java.io.ByteArrayOutputStream()
    java.io.DataOutputStream(bytes).use { out ->
      out.writeInt(FORMAT)
      out.writeInt(part.ordinal)
      out.writeLong(startMs)
      out.writeLong(endMs)
      fun floats(values: FloatArray) {
        out.writeInt(values.size)
        values.forEach(out::writeFloat)
      }
      floats(energyDb)
      floats(lowDb)
      floats(voice)
      out.writeFloat(bpm)
      out.writeFloat(beatConfidence)
      out.writeInt(beats.size)
      beats.forEach(out::writeLong)
      out.writeInt(downbeat)
      floats(beatStrength)
      out.writeFloat(loudnessDb)
      out.writeLong(soundStartMs)
      out.writeLong(soundEndMs)
      out.writeLong(shapeMs ?: -1)
      out.writeLong(spokenUntilMs ?: -1)
    }
    return bytes.toByteArray()
  }

  companion object {
    const val SLOT_MS = 100L
    const val SILENT_DB = -90f
    /** Bumped whenever the analysis changes, so old results are listened to again. */
    private const val FORMAT = 0x41580002

    fun decode(bytes: ByteArray): SongAnalysis? =
      runCatching {
          java.io.DataInputStream(bytes.inputStream()).use { input ->
            if (input.readInt() != FORMAT) return null
            fun floats() = FloatArray(input.readInt().also { require(it in 0..100_000) }) { input.readFloat() }
            val part = SongPart.entries[input.readInt()]
            val start = input.readLong()
            val end = input.readLong()
            val energy = floats()
            val low = floats()
            val voice = floats()
            val bpm = input.readFloat()
            val confidence = input.readFloat()
            val beats = LongArray(input.readInt().also { require(it in 0..10_000) }) { input.readLong() }
            val downbeat = input.readInt()
            val strength = floats()
            SongAnalysis(
              part, start, end, energy, low, voice, bpm, confidence, beats, downbeat, strength,
              loudnessDb = input.readFloat(),
              soundStartMs = input.readLong(),
              soundEndMs = input.readLong(),
              shapeMs = input.readLong().takeIf { it >= 0 },
              spokenUntilMs = input.readLong().takeIf { it >= 0 },
            )
          }
        }
        .getOrNull()
  }
}

/**
 * Listens to [samples] (mono, [rate] Hz) taken from [part] of a song at [startMs]: its beat and bars,
 * loudness, where a voice is likely, its silences and its shape. Pure arithmetic, no I/O; ~65 s of
 * audio takes well under a second.
 */
fun analyse(samples: FloatArray, rate: Int, startMs: Long, part: SongPart): SongAnalysis {
  val frames = Frames.of(samples, rate)
  val hopMs = frames.hopMs
  // A frame is heard at its middle.
  val centreMs = frames.centreMs
  val endMs = startMs + (samples.size * 1_000L / rate)
  val slots = max(1, ((endMs - startMs) / SongAnalysis.SLOT_MS).toInt())
  val energy = FloatArray(slots)
  val low = FloatArray(slots)
  val mid = FloatArray(slots)
  val counts = IntArray(slots)
  for (f in 0 until frames.count) {
    val s = ((f * hopMs + centreMs) / SongAnalysis.SLOT_MS).toInt().coerceAtMost(slots - 1)
    energy[s] += frames.power[f]
    low[s] += frames.low[f]
    mid[s] += frames.mid[f]
    counts[s]++
  }
  val energyDb = FloatArray(slots) { db(energy[it] / max(1, counts[it])) }
  val lowDb = FloatArray(slots) { db(low[it] / max(1, counts[it])) }
  val peak = energyDb.maxOrNull() ?: SongAnalysis.SILENT_DB
  val floor = peak - SOUND_FLOOR_DB
  val soundStart = energyDb.indexOfFirst { it > floor }.coerceAtLeast(0)
  val soundEnd = energyDb.indexOfLast { it > floor }.let { if (it < 0) slots - 1 else it }

  // A voice sits in 300 Hz–3.4 kHz over a quieter bass; the share of the slot's energy there, against
  // what's usual for this clip, is a rough guess at singing (the lyrics, when there are any, decide).
  val share = FloatArray(slots) { val total = energy[it]; if (total <= 0f) 0f else mid[it] / total }
  val usualShare = median(share.filterIndexed { i, _ -> energyDb[i] > floor })
  val voice =
    FloatArray(slots) {
      if (energyDb[it] <= floor) 0f
      else {
        val bassShare = if (energy[it] <= 0f) 0f else low[it] / energy[it]
        val lift = (share[it] - usualShare * 0.9f) / max(1e-3f, usualShare * 0.5f)
        (lift - bassShare).coerceIn(0f, 1f)
      }
    }
  smooth(voice, 3)

  val beat = Beat.find(frames.onset, frames.lowOnset, 1_000f / hopMs)
  val beats = LongArray(beat.positions.size) { startMs + (beat.positions[it] * hopMs + centreMs).roundToInt() }
  val loudness = gatedLoudness(frames.power, hopMs)

  val smoothed = energyDb.copyOf().also { smooth(it, 10) }
  val body = percentile(smoothed.filterIndexed { i, _ -> i in soundStart..soundEnd }, 0.75f)
  val shape: Long? =
    when (part) {
      // Where the opening reaches the level the song keeps.
      SongPart.HEAD -> smoothed.indexOfFirst { it >= body - 4f }.takeIf { it >= 0 }?.let { startMs + it * SongAnalysis.SLOT_MS }
      // Where a fade-out begins: the last slot at the body's level, if more than 10 dB is lost after it.
      SongPart.TAIL -> {
        val last = smoothed.indexOfLast { it >= body - 3f }
        if (last in 0 until soundEnd && smoothed[soundEnd] < body - 10f) startMs + last * SongAnalysis.SLOT_MS else null
      }
    }
  val spoken = if (part == SongPart.HEAD) spokenOpening(startMs, energyDb, lowDb, voice, floor, beat, beats) else null
  return SongAnalysis(
    part = part,
    startMs = startMs,
    endMs = endMs,
    energyDb = energyDb,
    lowDb = lowDb,
    voice = voice,
    bpm = beat.bpm,
    beatConfidence = beat.confidence,
    beats = beats,
    downbeat = beat.downbeat,
    beatStrength = beat.strength,
    loudnessDb = loudness,
    soundStartMs = startMs + soundStart * SongAnalysis.SLOT_MS,
    soundEndMs = startMs + (soundEnd + 1) * SongAnalysis.SLOT_MS,
    shapeMs = shape,
    spokenUntilMs = spoken,
  )
}

/**
 * A spoken opening: sound with a voice in it, little bass and no steady beat, until the beat starts.
 * Returns where the music starts, or null.
 */
private fun spokenOpening(startMs: Long, energyDb: FloatArray, lowDb: FloatArray, voice: FloatArray, floor: Float, beat: Beat, beats: LongArray): Long? {
  if (beat.bpm <= 0f || beat.confidence < 0.25f) return null
  // The first run of four clearly heard beats.
  var run = 0
  var from = -1
  for (i in beats.indices) {
    if (beat.strength[i] >= 0.45f) {
      run++
      if (run == 4) {
        from = i - 3
        break
      }
    } else run = 0
  }
  if (from < 0) return null
  val musicAt = beats[from]
  val until = ((musicAt - startMs) / SongAnalysis.SLOT_MS).toInt()
  if (musicAt - startMs < 4_000L || until > energyDb.size) return null
  val heard = (0 until until).filter { energyDb[it] > floor }
  if (heard.size * SongAnalysis.SLOT_MS < 2_500L) return null
  val voiced = heard.count { voice[it] > 0.4f }.toFloat() / heard.size
  // Talk has little bass for its loudness; music, once it starts, has plenty.
  fun bassShare(slots: List<Int>) = median(slots.map { lowDb[it] - energyDb[it] })
  val before = bassShare(heard)
  val after = bassShare((until until min(energyDb.size, until + 40)).filter { energyDb[it] > floor })
  return if (voiced > 0.5f && after - before > 6f) musicAt else null
}

/** Short-time spectra of the clip: per hop, the onset strength and the band energies. */
private class Frames(
  val count: Int,
  val hopMs: Float,
  val centreMs: Float,
  val power: FloatArray,
  val low: FloatArray,
  val mid: FloatArray,
  val onset: FloatArray,
  val lowOnset: FloatArray,
) {
  companion object {
    fun of(samples: FloatArray, rate: Int): Frames {
      val n = if (rate > 32_000) 2048 else 1024
      val hop = n / 4
      val count = max(0, (samples.size - n) / hop + 1)
      val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
      val bins = n / 2
      val hz = rate.toFloat() / n
      val lowTop = (150f / hz).toInt().coerceAtLeast(1)
      val midFrom = (300f / hz).toInt()
      val midTop = (3_400f / hz).toInt()
      val fluxTop = min(bins, (8_000f / hz).toInt())
      val re = FloatArray(n)
      val im = FloatArray(n)
      var previous = FloatArray(bins)
      var current = FloatArray(bins)
      val power = FloatArray(count)
      val low = FloatArray(count)
      val mid = FloatArray(count)
      val onset = FloatArray(count)
      val lowOnset = FloatArray(count)
      val norm = 4f / (n * n)
      for (f in 0 until count) {
        val at = f * hop
        var square = 0f
        for (i in 0 until n) {
          val x = samples[at + i]
          square += x * x
          re[i] = x * window[i]
          im[i] = 0f
        }
        power[f] = square / n
        fft(re, im)
        var allSum = 1e-12f
        var lowSum = 0f
        var midSum = 0f
        var flux = 0f
        var lowFlux = 0f
        for (k in 1 until bins) {
          val p = (re[k] * re[k] + im[k] * im[k]) * norm
          val mag = ln(1f + 1_000f * sqrt(p))
          current[k] = mag
          allSum += p
          if (k <= lowTop) lowSum += p
          if (k in midFrom..midTop) midSum += p
          if (k < fluxTop) {
            val rise = mag - previous[k]
            if (rise > 0f) {
              flux += rise
              if (k <= lowTop) lowFlux += rise
            }
          }
        }
        // Band energies as shares of the frame's power, so they add up with it.
        low[f] = power[f] * (lowSum / allSum).coerceIn(0f, 1f)
        mid[f] = power[f] * (midSum / allSum).coerceIn(0f, 1f)
        onset[f] = flux
        lowOnset[f] = lowFlux
        val swap = previous
        previous = current
        current = swap
      }
      return Frames(count, hop * 1_000f / rate, n * 500f / rate, power, low, mid, onset, lowOnset)
    }
  }
}

/** The beat: its tempo, every beat's place (in hops, fractional), how clear each is, and the bar. */
internal class Beat(val bpm: Float, val confidence: Float, val positions: FloatArray, val strength: FloatArray, val downbeat: Int) {
  companion object {
    private val NONE = Beat(0f, 0f, FloatArray(0), FloatArray(0), 0)

    /**
     * Finds the beat in an onset envelope sampled at [fps]: the tempo from its autocorrelation
     * (weighted toward ~120 BPM, as listeners hear tempo), then the grid (period and phase) the
     * onsets fall on most, then which beat of four the bass lands on hardest (the bar's first).
     */
    fun find(onsetRaw: FloatArray, lowRaw: FloatArray, fps: Float): Beat {
      val n = onsetRaw.size
      if (n < fps * 6) return NONE
      val onset = whiten(onsetRaw, (fps * 0.4f).toInt())
      val lowOnset = whiten(lowRaw, (fps * 0.4f).toInt())
      val minLag = floor(fps * 60f / MAX_BPM).toInt()
      val maxLag = min(n / 3, (fps * 60f / MIN_BPM).toInt() + 1)
      if (maxLag <= minLag + 2) return NONE
      // Autocorrelation of the onsets about their mean, as a share of their variance: a click
      // track's is near 1 at its period, noise's near 0.
      val centred = onset.average().toFloat().let { m -> FloatArray(n) { onset[it] - m } }
      val variance = centred.fold(0f) { a, x -> a + x * x } / n
      if (variance <= 0f) return NONE
      val acf = FloatArray(2 * maxLag + 3)
      for (lag in minLag - 1 until acf.size) {
        if (lag >= n) break
        var s = 0f
        for (i in 0 until n - lag) s += centred[i] * centred[i + lag]
        acf[lag] = s / (n - lag) / variance
      }
      var best = -1
      var bestScore = 0f
      fun score(lag: Int): Float {
        val bpm = 60f * fps / lag
        val octaves = ln(bpm / 120f) / ln(2f)
        val weight = exp(-0.5f * (octaves / 0.9f) * (octaves / 0.9f))
        // A lag's multiples back it up: the beat repeats, a fluke doesn't.
        return weight * (acf[lag] + 0.5f * acf.getOrElse(lag * 2) { 0f })
      }
      for (lag in minLag..maxLag) {
        val score = score(lag)
        // Only a peak counts: a slope running off the end of the range is no tempo.
        if (lag == minLag || lag == maxLag || score < score(lag - 1) || score < score(lag + 1)) continue
        if (score > bestScore) {
          bestScore = score
          best = lag
        }
      }
      if (best < 0 || bestScore <= 0f) return NONE
      // Refine period and phase together on the grid.
      var period = best.toFloat()
      var phase = 0f
      var gridScore = -1f
      var p = best * 0.97f
      while (p <= best * 1.03f) {
        var ph = 0f
        while (ph < p) {
          val s = gridMean(onset, p, ph)
          if (s > gridScore) {
            gridScore = s
            period = p
            phase = ph
          }
          ph += 0.5f
        }
        p += best * 0.0025f
      }
      val periodic = acf.getOrElse(best) { 0f }
      val confidence = ((periodic - 0.08f) / 0.35f).coerceIn(0f, 1f)
      if (confidence <= 0f) return NONE
      val positions = ArrayList<Float>()
      var at = phase
      while (at < n) {
        positions += snap(onset, at, period)
        at += period
      }
      val pos = positions.toFloatArray()
      val strength = FloatArray(pos.size) { (peakNear(onset, pos[it], 2) / (gridScore * 2f).coerceAtLeast(1e-6f)).coerceIn(0f, 1f) }
      val bars = FloatArray(4)
      for (i in pos.indices) bars[i % 4] += peakNear(lowOnset, pos[i], 2) + 0.35f * peakNear(onset, pos[i], 2)
      val downbeat = bars.indices.maxByOrNull { bars[it] } ?: 0
      return Beat(60f * fps / period, confidence, pos, strength, downbeat)
    }

    /** Onsets above their local mean, scaled to unit variance. */
    private fun whiten(raw: FloatArray, reach: Int): FloatArray {
      val out = FloatArray(raw.size)
      var sum = 0f
      val window = ArrayDeque<Float>()
      for (i in raw.indices) {
        window.addLast(raw[i])
        sum += raw[i]
        if (window.size > reach * 2 + 1) sum -= window.removeFirst()
        val center = i - reach
        if (center >= 0) out[center] = max(0f, raw[center] - sum / window.size)
      }
      for (i in max(0, raw.size - reach) until raw.size) out[i] = max(0f, raw[i] - sum / max(1, window.size))
      val m = out.average().toFloat()
      val sd = sqrt(out.fold(0f) { a, x -> a + (x - m) * (x - m) } / max(1, out.size)).coerceAtLeast(1e-9f)
      for (i in out.indices) out[i] /= sd
      return out
    }

    private fun gridMean(onset: FloatArray, period: Float, phase: Float): Float {
      var s = 0f
      var c = 0
      var at = phase
      while (at < onset.size - 1) {
        s += lerp(onset, at)
        c++
        at += period
      }
      return if (c == 0) 0f else s / c
    }

    /** Nudges a grid beat to the strongest onset within a tenth of a beat (music breathes). */
    private fun snap(onset: FloatArray, at: Float, period: Float): Float {
      val reach = max(1, (period * 0.1f).toInt())
      val center = at.roundToInt()
      var bestAt = at
      var best = lerp(onset, at) * 1.15f
      for (i in center - reach..center + reach) {
        if (i < 0 || i >= onset.size) continue
        if (onset[i] > best) {
          best = onset[i]
          bestAt = i.toFloat()
        }
      }
      return bestAt
    }

    private fun peakNear(values: FloatArray, at: Float, reach: Int): Float {
      val c = at.roundToInt()
      var m = 0f
      for (i in c - reach..c + reach) if (i in values.indices) m = max(m, values[i])
      return m
    }

    private fun lerp(values: FloatArray, at: Float): Float {
      val i = at.toInt()
      if (i < 0 || i >= values.size - 1) return values.getOrElse(i) { 0f }
      val t = at - i
      return values[i] * (1 - t) + values[i + 1] * t
    }

    private const val MIN_BPM = 60f
    private const val MAX_BPM = 200f
  }
}

/** Gated loudness: 400 ms blocks, gated at -70 dB, then at 10 dB under their mean. */
internal fun gatedLoudness(power: FloatArray, hopMs: Float): Float {
  val per = max(1, (400f / hopMs).roundToInt())
  val blocks = (0 until power.size / per).map { b -> (b * per until (b + 1) * per).sumOf { power[it].toDouble() } / per }
  val loud = blocks.filter { 10 * log10(it + 1e-12) > -70 }
  if (loud.isEmpty()) return SongAnalysis.SILENT_DB
  val gate = 10 * log10(loud.average() + 1e-12) - 10
  val kept = loud.filter { 10 * log10(it + 1e-12) > gate }
  return (10 * log10(kept.average() + 1e-12)).toFloat()
}

private fun db(power: Float): Float = if (power <= 1e-9f) SongAnalysis.SILENT_DB else max(SongAnalysis.SILENT_DB, 10f * log10(power))

private fun smooth(values: FloatArray, reach: Int) {
  if (values.isEmpty()) return
  val copy = values.copyOf()
  for (i in values.indices) {
    var s = 0f
    var c = 0
    for (j in i - reach..i + reach) if (j in copy.indices) {
      s += copy[j]
      c++
    }
    values[i] = s / c
  }
}

private fun median(values: List<Float>): Float = percentile(values, 0.5f)

private fun percentile(values: List<Float>, q: Float): Float {
  if (values.isEmpty()) return 0f
  val sorted = values.sorted()
  return sorted[((sorted.size - 1) * q).roundToInt()]
}

/** In-place radix-2 FFT; [re] and [im] have a power-of-two length. */
internal fun fft(re: FloatArray, im: FloatArray) {
  val n = re.size
  var j = 0
  for (i in 1 until n) {
    var bit = n shr 1
    while (j and bit != 0) {
      j = j xor bit
      bit = bit shr 1
    }
    j = j xor bit
    if (i < j) {
      var t = re[i]; re[i] = re[j]; re[j] = t
      t = im[i]; im[i] = im[j]; im[j] = t
    }
  }
  var len = 2
  while (len <= n) {
    val angle = -2 * PI / len
    val wr = cos(angle).toFloat()
    val wi = sin(angle).toFloat()
    var i = 0
    while (i < n) {
      var cr = 1f
      var ci = 0f
      for (k in 0 until len / 2) {
        val a = i + k
        val b = a + len / 2
        val xr = re[b] * cr - im[b] * ci
        val xi = re[b] * ci + im[b] * cr
        re[b] = re[a] - xr
        im[b] = im[a] - xi
        re[a] += xr
        im[a] += xi
        val nr = cr * wr - ci * wi
        ci = cr * wi + ci * wr
        cr = nr
      }
      i += len
    }
    len = len shl 1
  }
}

private const val SOUND_FLOOR_DB = 45f
