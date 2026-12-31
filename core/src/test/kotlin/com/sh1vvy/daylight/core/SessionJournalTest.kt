// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionJournalTest {
  @Test
  fun burstCoalescesAndFlushCannotAcknowledgeBeforeDurableWrite() = runTest {
    val saved = mutableListOf<ListeningSession>()
    val gate = CompletableDeferred<Unit>()
    val journal =
      SessionJournal(
        backgroundScope,
        {
          gate.await()
          saved.add(it)
        },
      )
    repeat(50) {
      journal.offer(ListeningSession().enqueue(Track("test", "$it", "Track", "Artist")))
    }
    val flushed = async { journal.flush() }
    runCurrent()
    assertFalse(flushed.isCompleted)
    gate.complete(Unit)
    runCurrent()
    flushed.await()
    assertEquals(1, saved.size)
    assertEquals("49", saved.last().current!!.track.sourceId)
  }

  @Test
  fun failureIsReportedAndLaterCheckpointCanRecover() = runTest {
    var shouldFail = true
    var errors = 0
    var saved: ListeningSession? = null
    val journal =
      SessionJournal(
        backgroundScope,
        {
          if (shouldFail) error("disk")
          saved = it
        },
        { errors++ },
      )
    val first = async { runCatching { journal.checkpoint(ListeningSession()) } }
    runCurrent()
    assertTrue(first.await().isFailure)
    assertEquals(1, errors)
    shouldFail = false
    val next = ListeningSession().enqueue(Track("test", "x", "Track", "Artist"))
    val second = async { journal.checkpoint(next) }
    runCurrent()
    second.await()
    assertEquals(next, saved)
  }

  @Test
  fun flushRetriesLastUnwrittenSnapshotInsteadOfAcknowledgingLostData() = runTest {
    var failing = true
    var saved: ListeningSession? = null
    val journal =
      SessionJournal(
        backgroundScope,
        {
          if (failing) error("disk")
          saved = it
        },
      )
    val snapshot = ListeningSession().enqueue(Track("test", "recovery", "Track", "Artist"))
    journal.offer(snapshot)
    runCurrent()
    val failedFlush = async { runCatching { journal.flush() } }
    runCurrent()
    assertTrue(failedFlush.await().isFailure)
    failing = false
    val retry = async { journal.flush() }
    runCurrent()
    retry.await()
    assertEquals(snapshot, saved)
  }
}
