// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How much of a user's Last.fm history is kept: rows, and the oldest and newest (epoch millis). */
data class ScrobbleSpan(val count: Long, val oldest: Long, val newest: Long)

/** The history import as it runs: rows kept so far, of how many Last.fm has. */
data class LastFmImport(val kept: Long, val total: Long)

/**
 * Brings the signed-in user's Last.fm history into the cache: what's newer than the newest kept
 * row, then back through the rest, oldest kept row first, until Last.fm has nothing older. Every
 * step starts from what's already stored, so a run cut short carries on where it stopped.
 *
 * With Daylight on screen it runs straight through (~5 min for 100k scrobbles). Off screen, the
 * background job ([LastFmWork]) takes it [BACKGROUND_PAGES] at a time with rests between, which
 * finishes a long history within hours without the user noticing. Disconnecting forgets it.
 */
class LastFmHistory(
  private val account: LastFmAccount,
  private val store: LastFmCache,
  private val scope: CoroutineScope,
  /** Asks the background job to carry on later. */
  private val later: () -> Unit,
) {
  private val progressMutable = MutableStateFlow<LastFmImport?>(null)
  /** How far the import has got, while it isn't finished; null once it is (or not connected). */
  val progress = progressMutable.asStateFlow()

  private val revisionMutable = MutableStateFlow(0)
  /** Moves on whenever the kept history changes, for the listening log to read it again. */
  val revision = revisionMutable.asStateFlow()

  private var running: Job? = null
  private val importing = Mutex()

  fun start() {
    scope.launch {
      var last: String? = null
      account.state.collectLatest { state ->
        when (state) {
          is LastFmState.Connected -> {
            last = state.name
            showProgress(state.name)
            sync()
            // If Daylight leaves the screen before it's done, the background job carries on.
            if (!runCatching { store.complete(state.name) }.getOrDefault(false)) later()
          }
          LastFmState.Off -> last?.let { user ->
            last = null
            running?.cancel()
            runCatching { store.forget(user) }
            progressMutable.value = null
            revisionMutable.value++
          }
          else -> Unit
        }
      }
    }
  }

  /** Back on screen: carry on if the last run was cut short. */
  fun resumed() {
    if (account.state.value is LastFmState.Connected) sync()
  }

  private fun sync() {
    if (running?.isActive == true) return
    // Cut short (the network, Last.fm busy): the background job takes it from there.
    running = scope.launch { if (!run(maxPages = null)) later() }
  }

  /** The background job's turn: a share of the import. True when there's nothing left to do. */
  suspend fun runInBackground(): Boolean = run(maxPages = BACKGROUND_PAGES)

  // One run at a time, whoever asks (the app on screen, or the background job).
  private suspend fun run(maxPages: Int?): Boolean =
    importing.withLock {
      val session = account.session() ?: return@withLock true
      try {
        syncNewest(session)
        store.complete(session.name) || importOlder(session, maxPages)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: LastFmException) {
        android.util.Log.w(TAG, "history: $error")
        if (error.code == 9) account.revoked()
        // Last.fm reads only for Pro owners' API keys (code 33, since late 2026): no use asking again
        // every few minutes. The next connect or app start tries once more.
        error.code == PRO_REQUIRED
      } catch (error: Exception) {
        // Usually the network, cut while Daylight is in the background.
        android.util.Log.w(TAG, "history: $error")
        false
      } finally {
        showProgress(session.name)
        revisionMutable.value++
      }
    }

  private suspend fun showProgress(user: String) {
    progressMutable.value =
      runCatching {
          if (store.complete(user)) null
          else store.total(user)?.let { total -> LastFmImport(store.span(user)?.count ?: 0, total) }
        }
        .getOrNull()
  }

  private suspend fun syncNewest(session: LastFmSession) {
    val span = store.span(session.name)
    if (span == null) {
      val page = account.api.recent(session, 1)
      val added = store.save(session.name, page.scrobbles)
      store.total(session.name, page.total)
      android.util.Log.i(TAG, "${page.total} scrobbles in ${page.totalPages} pages; kept the newest $added")
      return
    }
    // Pages counted from a fixed `from` only grow at the top, so walking down never misses a row.
    var page = 1
    var added = 0
    do {
      val p = account.api.recent(session, page, from = span.newest + 1_000)
      added += store.save(session.name, p.scrobbles)
      page++
    } while (page <= p.totalPages && page <= NEWEST_PAGES)
    if (added > 0) android.util.Log.i(TAG, "kept $added new scrobbles (${span.count + added} in all)")
  }

  /**
   * Older than the oldest kept row, up to [maxPages] pages (all of it when null). With that
   * boundary fixed nothing can shift the pages, so they're fetched [PARALLEL] at a time (each answer
   * takes ~2 s; Last.fm's pace allows 4 a second) but saved strictly in order: a run cut short
   * leaves no gap. True once Last.fm has nothing older.
   */
  private suspend fun importOlder(session: LastFmSession, maxPages: Int?): Boolean {
    val start = store.span(session.name) ?: return true
    val first = account.api.recent(session, 1, to = start.oldest)
    var kept = start.count + store.save(session.name, first.scrobbles)
    val total = start.count + first.total
    store.total(session.name, total)
    progressMutable.value = LastFmImport(kept, total)
    var next = 2
    val last = if (maxPages == null) first.totalPages else minOf(first.totalPages, maxPages)
    // Last.fm sometimes can't take several deep-history reads at once (503 after 5 s, 21 Oct): a
    // page that fails is asked for again on its own, and the rest of the run goes one at a time.
    var width = PARALLEL
    suspend fun page(n: Int) = account.api.recent(session, n, to = start.oldest)
    while (first.scrobbles.isNotEmpty() && next <= last) {
      val batch = (next until minOf(next + width, last + 1)).toList()
      val tried = coroutineScope { batch.map { n -> async { runCatching { page(n) } } }.awaitAll() }
      val pages =
        batch.mapIndexed { i, n ->
          tried[i].getOrElse { error ->
            if (error is CancellationException) throw error
            width = 1
            page(n)
          }
        }
      pages.forEach { kept += store.save(session.name, it.scrobbles) }
      progressMutable.value = LastFmImport(kept, total)
      if (batch.any { it % 20 == 0 }) android.util.Log.i(TAG, "import: $kept of $total")
      // The listening log catches up now and then rather than after every page.
      if (batch.any { it % 100 == 0 }) revisionMutable.value++
      next += batch.size
    }
    if (first.scrobbles.isNotEmpty() && last < first.totalPages) return false
    store.markComplete(session.name)
    runCatching { store.compact() }
    val oldest = store.span(session.name)?.oldest
    android.util.Log.i(TAG, "import: done, $kept scrobbles back to ${oldest?.let(java.time.Instant::ofEpochMilli)}")
    return true
  }

  private companion object {
    const val TAG = "LastFm"
    const val PRO_REQUIRED = 33
    // 5,000 scrobbles: more than a few weeks away; older gaps are the import's job.
    const val NEWEST_PAGES = 25
    const val PARALLEL = 4
    // ~40 s of work for the background job each turn.
    const val BACKGROUND_PAGES = 60
  }
}
