// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import com.sh1vvy.daylight.core.Listen
import com.sh1vvy.daylight.core.Replay
import com.sh1vvy.daylight.core.ReplaySpan
import com.sh1vvy.daylight.core.replayPeriods
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Replay's numbers for one state of the listening log, kept by the model for the whole session:
 * each span and period is worked out off the main thread (a Last.fm history is ~100k listens) the
 * first time it's asked for, and then just read. Leaving Replay and coming back costs nothing; a
 * new listen makes a new book, and until its numbers are in, the [previous] book's stay on screen,
 * so nothing blanks or pops. Nothing is worked out until Replay (or History's week) asks.
 */
@Stable
internal class ReplayBook(
  val listens: List<Listen>,
  val now: Long,
  val zone: ZoneId,
  private val scope: CoroutineScope,
  private var previous: ReplayBook?,
) {
  private val periods = mutableStateMapOf<ReplaySpan, List<Int>>()
  private val replays = mutableStateMapOf<Pair<ReplaySpan, Int>, Replay?>()
  private val asked = HashSet<Any>()

  /** Becoming the fallback for a newer book: the one before this can go (only one stands behind). */
  fun retire(): ReplayBook = also { previous = null }

  /** Replay opening: every span's periods and newest Replay, plus [also]. */
  fun open(also: List<Pair<ReplaySpan, Int>>) {
    also.forEach { (span, back) -> replay(span, back) }
    ReplaySpan.entries.forEach { span ->
      if (!asked.add(span)) return@forEach
      scope.launch {
        val p = withContext(Dispatchers.Default) { replayPeriods(listens, span, now, zone) }
        periods[span] = p
        p.firstOrNull()?.let { replay(span, it) }
      }
    }
  }

  /** The span's periods with a Replay, newest first; null while being worked out. */
  fun periods(span: ReplaySpan): List<Int>? {
    periods[span]?.let { return it }
    if (asked.add(span)) scope.launch { periods[span] = withContext(Dispatchers.Default) { replayPeriods(listens, span, now, zone) } }
    return previous?.periods?.get(span)
  }

  /** Whether [replay] has its answer yet (here, or in the book before). */
  fun ready(span: ReplaySpan, back: Int): Boolean = (span to back) in replays || previous?.ready(span, back) == true

  /** The period's Replay; null while being worked out, and when it has too little in it. */
  fun replay(span: ReplaySpan, back: Int): Replay? {
    val key = span to back
    if (key in replays) return replays[key]
    if (asked.add(key)) scope.launch { replays[key] = withContext(Dispatchers.Default) { com.sh1vvy.daylight.core.replay(listens, span, now, zone, back) } }
    return previous?.replays?.get(key)
  }

  /** The period's Replay, waiting for it if needed. */
  suspend fun await(span: ReplaySpan, back: Int): Replay? {
    val key = span to back
    if (key in replays) return replays[key]
    return withContext(Dispatchers.Default) { com.sh1vvy.daylight.core.replay(listens, span, now, zone, back) }.also {
      replays[key] = it
      asked += key
    }
  }
}
