// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/** When a song's singing starts and ends, from its timed lyrics. */
data class Vocals(val firstMs: Long, val lastMs: Long)

/** The singing in timed lyrics; null for plain-text lyrics or none. */
fun Lyrics.vocals(): Vocals? {
  if (timing == LyricsTiming.NONE) return null
  val sung = lines.filter { it.text.isNotBlank() && it.endMs > it.startMs }
  if (sung.isEmpty()) return null
  return Vocals(sung.minOf { it.startMs }, sung.maxOf { it.endMs })
}

/** Where a host's clip sits around a change of song (see the app's VoiceLane). */
enum class Talk {
  FILLER,
  OUTRO,
  INTRO,
  END,
}

/**
 * Where a clip goes, and how much of it rides past the change ([rideMs]): for [Talk.INTRO], how far
 * into the next song it starts instead.
 */
data class TalkFit(val talk: Talk, val rideMs: Long)

/**
 * Fits a clip of [lengthMs] around the change from a song of [songMs] (overlapping the next by
 * [blendMs]) the way a presenter would: never over the singing when it can be helped. The outro's
 * room is from the last sung word ([outgoing]) to the change; the next song's room is its intro,
 * up to its first sung word ([incoming]). The [wanted] place is kept when the clip fits there, else
 * the next that fits (outro, then intro); when nothing fits, or the singing isn't known, the old
 * rule: talk the ramp, ducked under whatever's playing.
 */
fun fitTalk(wanted: Talk, lengthMs: Long, songMs: Long, blendMs: Long, outgoing: Vocals?, incoming: Vocals?): TalkFit {
  val change = songMs - blendMs
  // Room in the outro before the change, and in the next song's intro after it (unknown: none assumed for the
  // intro's end, everything for the outro's start, which is how it was before lyrics were known).
  val outroRoom = outgoing?.let { (change - it.lastMs - GAP_MS).coerceAtLeast(0) }
  val introRoom = incoming?.let { (it.firstMs - GAP_MS).coerceAtLeast(0) }
  fun ramp(): TalkFit {
    val ride = if (lengthMs >= 3_200L) (lengthMs * 35 / 100).coerceIn(1_200L, 4_200L) else 800L
    return TalkFit(Talk.OUTRO, ride)
  }
  // Over the outro, riding into the intro: the part before the change must fit the outro, the rest the intro.
  fun outro(): TalkFit? {
    if (outroRoom == null && introRoom == null) return ramp()
    val before = outroRoom ?: (lengthMs - ramp().rideMs)
    val after = introRoom ?: ramp().rideMs
    // A sung-out ending leaves no outro to talk over: that's the intro's job.
    if (before < OUTRO_MIN_MS || lengthMs > before + after) return null
    // Lean on the outro, keeping a little to ride over the change.
    val ride = (lengthMs - before).coerceAtLeast(minOf(after, RIDE_MS)).coerceAtMost(after)
    return TalkFit(Talk.OUTRO, ride)
  }
  fun intro(): TalkFit? {
    val room = introRoom ?: return null
    return if (lengthMs + INTRO_AT_MS <= room) TalkFit(Talk.INTRO, INTRO_AT_MS) else null
  }
  fun end(): TalkFit? {
    val room = introRoom ?: return TalkFit(Talk.END, lengthMs - 400L)
    return if (lengthMs <= room) TalkFit(Talk.END, (lengthMs - 400L).coerceAtLeast(0)) else null
  }
  fun filler(): TalkFit? {
    val ride = minOf(lengthMs / 2, 1_500L)
    if (outroRoom == null && introRoom == null) return TalkFit(Talk.FILLER, ride)
    val before = outroRoom ?: lengthMs
    val after = introRoom ?: ride
    if (lengthMs > before + after) return null
    return TalkFit(Talk.FILLER, (lengthMs - before).coerceAtLeast(minOf(ride, after)).coerceAtMost(after))
  }
  return when (wanted) {
    Talk.FILLER -> filler() ?: outro()?.copy(talk = Talk.FILLER)
    Talk.OUTRO -> outro() ?: intro()
    Talk.INTRO -> intro() ?: outro()
    Talk.END -> end() ?: outro() ?: intro()
  } ?: ramp().let { if (wanted == Talk.FILLER) it.copy(talk = Talk.FILLER, rideMs = minOf(lengthMs / 2, 1_500L)) else it }
}

private const val GAP_MS = 400L
private const val RIDE_MS = 1_200L
private const val OUTRO_MIN_MS = 2_000L
/** A link over the next song's intro starts this far in. */
private const val INTRO_AT_MS = 1_800L
