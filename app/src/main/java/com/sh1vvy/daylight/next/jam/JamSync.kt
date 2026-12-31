// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.jam

import com.sh1vvy.daylight.core.QueueEntry
import kotlin.math.abs

// The decisions behind following a Jam, kept free of the player so they can be tested.

/**
 * The fewest ops that turn the room's queue [before] into this phone's [after]: removals, one
 * move, or one inserted run. Anything else is sent whole, as a replace.
 */
fun queueOps(
  before: List<QueueEntry>,
  after: List<QueueEntry>,
  current: String?,
  positionMs: Long,
  playing: Boolean,
): List<JamOp> {
  val was = before.map { it.id }
  val now = after.map { it.id }
  if (was == now) return emptyList()
  val wasSet = was.toHashSet()
  val nowSet = now.toHashSet()
  val removed = was.filter { it !in nowSet }
  val added = after.filter { it.id !in wasSet }
  val keptBefore = was.filter { it in nowSet }
  val keptAfter = now.filter { it in wasSet }
  if (added.isEmpty() && keptBefore == keptAfter) return removed.map { JamOp.Remove(it) }
  if (added.isEmpty() && removed.isEmpty()) {
    now.firstOrNull { id -> was.minus(id) == now.minus(id) }?.let { return listOf(JamOp.Move(it, now.indexOf(it))) }
  }
  if (removed.isEmpty() && keptBefore == keptAfter && added.isNotEmpty()) {
    val first = now.indexOf(added.first().id)
    val contiguous = now.subList(first, first + added.size) == added.map { it.id }
    // The room appends, or inserts after an entry; a run at the very start can't be said that way.
    if (contiguous && (first > 0 || was.isEmpty())) {
      val atEnd = first + added.size == now.size
      return listOf(JamOp.Add(added, after = if (atEnd) null else now[first - 1]))
    }
  }
  if (after.isEmpty()) return was.map { JamOp.Remove(it) }
  return listOf(JamOp.Replace(after.take(MAX_ENTRIES), current?.takeIf { it in nowSet }, positionMs, playing))
}

sealed interface Correction {
  data object None : Correction
  /** Play at [speed] until the next check, closing the gap without a jump. */
  data class Nudge(val speed: Float) : Correction
  data object Seek : Correction
}

/** [driftMs] > 0: this phone is ahead of the room. Under 40 ms nobody can hear it. */
fun correction(driftMs: Long): Correction {
  val gap = abs(driftMs)
  return when {
    gap > 400 -> Correction.Seek
    gap > 40 -> Correction.Nudge(if (driftMs > 0) 1f - NUDGE else 1f + NUDGE)
    else -> Correction.None
  }
}

private const val NUDGE = 0.03f
