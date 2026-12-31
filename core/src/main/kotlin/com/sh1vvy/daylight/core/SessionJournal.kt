// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** One process-lifetime writer. Bursts coalesce; flush acknowledges a durable checkpoint. */
class SessionJournal(
  scope: CoroutineScope,
  private val save: suspend (ListeningSession) -> Unit,
  private val failed: (Exception) -> Unit = {},
) {
  private data class Request(
    val session: ListeningSession?,
    val acknowledgement: CompletableDeferred<Unit>? = null,
  )

  private val requests = Channel<Request>(Channel.UNLIMITED)

  init {
    scope.launch {
      var unsaved: ListeningSession? = null
      for (first in requests) {
        var latest = first.session ?: unsaved
        val waiting = mutableListOf<CompletableDeferred<Unit>>()
        first.acknowledgement?.let(waiting::add)
        while (true) {
          val next = requests.tryReceive().getOrNull() ?: break
          next.session?.let { latest = it }
          next.acknowledgement?.let(waiting::add)
        }
        try {
          latest?.let { save(it) }
          unsaved = null
          waiting.forEach { it.complete(Unit) }
        } catch (cancelled: CancellationException) {
          waiting.forEach { it.cancel(cancelled) }
          throw cancelled
        } catch (error: Exception) {
          unsaved = latest
          waiting.forEach { it.completeExceptionally(error) }
          failed(error)
        }
      }
    }
  }

  fun offer(session: ListeningSession) {
    requests.trySend(Request(session))
  }

  suspend fun checkpoint(session: ListeningSession) {
    val done = CompletableDeferred<Unit>()
    requests.send(Request(session, done))
    done.await()
  }

  suspend fun flush() {
    val done = CompletableDeferred<Unit>()
    requests.send(Request(null, done))
    done.await()
  }
}
