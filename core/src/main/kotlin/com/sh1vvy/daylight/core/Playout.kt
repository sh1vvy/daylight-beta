// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One song on a station's air and when it plays on the wall clock (epoch ms). */
data class Slot(val track: Track, val startsAt: Long, val endsAt: Long)

/**
 * A station's playout log: its songs laid end to end on the wall clock, written ahead and kept, so
 * a station is somewhere real at every moment. What the dial shows playing now is what you join,
 * mid-song, and the times it gives for what's next are when those songs start. The log moves on
 * whether anyone listens or not; while you do, it follows the songs as they really start.
 *
 * Each song after the first starts [overlapMs] before the one before it ends (the crossfade).
 */
data class Playout(val stationId: String, val slots: List<Slot>, val overlapMs: Long = 0L) {
  /** When the log runs out: past this the station needs more written. */
  val until: Long
    get() = slots.lastOrNull()?.endsAt ?: 0L

  /** The song on air at [now] (its index) and how far into it, or null outside the log. */
  fun at(now: Long): Pair<Int, Long>? {
    val i = slots.indexOfLast { it.startsAt <= now }
    if (i < 0 || now >= slots[i].endsAt) return null
    return i to now - slots[i].startsAt
  }

  /** The song on air at [now] and the next ones, [count] in all. */
  fun upcoming(now: Long, count: Int): List<Slot> {
    val (i, _) = at(now) ?: return emptyList()
    return slots.subList(i, minOf(slots.size, i + count))
  }

  /** Less than [ahead] of the log is left after [now]: time to write more. */
  fun needsMore(now: Long, ahead: Long = HOUR_MS): Boolean = until - now < ahead

  /** [tracks] added after the last song, each in its turn. */
  fun extended(tracks: List<Track>): Playout {
    var start = slots.lastOrNull()?.let { it.endsAt - overlapMs } ?: return this
    val more = tracks.map { t -> Slot(t, start, start + length(t)).also { start = it.endsAt - overlapMs } }
    return copy(slots = slots + more)
  }

  /**
   * The song at [index] really started at [startedAt] (or, with [length], really runs that long):
   * it and everything after move to follow, so the log keeps to what's on the air.
   */
  fun retimed(index: Int, startedAt: Long, length: Long? = null): Playout {
    if (index !in slots.indices) return this
    val first = slots[index].let { it.copy(startsAt = startedAt, endsAt = startedAt + (length ?: (it.endsAt - it.startsAt))) }
    var start = first.endsAt - overlapMs
    val after = slots.drop(index + 1).map { s -> val l = s.endsAt - s.startsAt; Slot(s.track, start, start + l).also { start = it.endsAt - overlapMs } }
    return copy(slots = slots.take(index) + first + after)
  }

  /** Songs in [keys] taken out of what's still to come after [now]; the rest close up behind the song on air. */
  fun without(keys: Set<String>, now: Long): Playout {
    val (i, _) = at(now) ?: return copy(slots = slots.filter { it.startsAt < now || it.track.key !in keys })
    val kept = slots.take(i + 1) + slots.drop(i + 1).filter { it.track.key !in keys }
    if (kept.size == slots.size) return this
    return copy(slots = kept).retimed(i, slots[i].startsAt)
  }

  /** Songs that ended more than [keepMs] before [now] dropped: the log stays the hours around now. */
  fun trimmed(now: Long, keepMs: Long = HOUR_MS): Playout = copy(slots = slots.filter { it.endsAt >= now - keepMs })

  companion object {
    const val HOUR_MS = 60 * 60 * 1000L

    /** What a song is taken to run when the catalogue doesn't say: a typical length. */
    const val TYPICAL_MS = 195_000L

    fun length(track: Track): Long = track.durationMs.takeIf { it > 0L } ?: TYPICAL_MS

    /**
     * A new log of [tracks] from [startsAt]. A station that has never been on starts at the top of
     * the hour ([topOfHour]), so when it's first tuned it's already mid-programme, like any station.
     */
    fun of(stationId: String, tracks: List<Track>, startsAt: Long, overlapMs: Long = 0L): Playout =
      Playout(stationId, emptyList(), overlapMs).let { empty ->
        val first = tracks.firstOrNull() ?: return empty
        Playout(stationId, listOf(Slot(first, startsAt, startsAt + length(first))), overlapMs).extended(tracks.drop(1))
      }

    fun topOfHour(now: Long, zone: ZoneId): Long =
      Instant.ofEpochMilli(now).atZone(zone).truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
  }
}
