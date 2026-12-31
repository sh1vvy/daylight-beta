// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Daylight's listening, sent to Last.fm: "now playing" as a song starts, and every play heard long
 * enough ([counts]) as a scrobble. The play log is the outbox: each play says whether Last.fm has
 * it ([LastFmSent]), so whatever was played before Last.fm was connected, while it was
 * disconnected or while offline goes the next time it can, in batches of 50, oldest first.
 * Plays from before Daylight kept track (or a backup's) are checked against Last.fm's history
 * first, so nothing goes twice (or, where Last.fm won't let Daylight read it, settled by when it
 * was connected: see [checkUnknown]). Last.fm ignores plays too far in the past (about two weeks), so
 * older ones aren't sent ([LastFmSent.SKIPPED_OLD]); they're never re-dated. Anything else Last.fm
 * ignores is kept with its reason and not sent again.
 */
class LastFmScrobbler(
  private val account: LastFmAccount,
  private val store: LibraryStore,
  private val scope: CoroutineScope,
  /** Asks the background job to send what's waiting once there's a network. */
  private val later: () -> Unit,
) {
  private val sending = Mutex()
  // Over Last.fm's daily limit: nothing more goes until then.
  @Volatile private var fullUntil = 0L

  private val waitingMutable = MutableStateFlow(0)
  /** Plays Last.fm hasn't had yet that count as scrobbles. */
  val waiting = waitingMutable.asStateFlow()

  private val lastMutable = MutableStateFlow<LastFmPlay?>(null)
  /** The last song Last.fm took from Daylight since it opened, for Settings to show it's working. */
  val last = lastMutable.asStateFlow()

  /** Sends the backlog whenever Last.fm is connected, the first time or again after a while. */
  fun start() {
    scope.launch {
      account.state.collectLatest { state ->
        recount()
        if (state is LastFmState.Connected && !send()) later()
      }
    }
  }

  /** Back on screen: send anything left waiting. */
  fun resumed() {
    if (account.session() == null || sending.isLocked || waitingMutable.value == 0) return
    scope.launch { if (!send()) later() }
  }

  private suspend fun recount() {
    runCatching { store.unsentPlayCount(LastFmBacklog.sendableFrom(System.currentTimeMillis())) }.onSuccess { waitingMutable.value = it }
  }

  /** A song has started: tell Last.fm, if connected. Fire and forget. */
  fun nowPlaying(track: Track, durationMs: Long) {
    val session = account.session() ?: return
    val play = play(track, System.currentTimeMillis(), durationMs) ?: return
    scope.launch {
      try {
        account.api.nowPlaying(session, play)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: LastFmException) {
        if (error.code == 9) account.revoked()
      } catch (_: Exception) {
        // Offline or in the background: "now playing" isn't worth keeping.
      }
    }
  }

  /** A play has now been heard long enough to count, and its time is saved: send it. */
  fun counted() {
    scope.launch {
      recount()
      if (account.session() != null && !send()) later()
    }
  }

  /** Sends everything waiting. True when nothing is left to send now (or Last.fm isn't connected). */
  suspend fun send(): Boolean =
    sending.withLock { sendWaiting().also { recount() } }

  private suspend fun sendWaiting(): Boolean {
    val session = account.session() ?: return true
    if (System.currentTimeMillis() < fullUntil) return false
    try {
      store.skipOldPlays(LastFmBacklog.sendableFrom(System.currentTimeMillis()))
      checkUnknown(session)
      while (true) {
        val unsent = store.unsentPlays(PAGE, unknown = false)
        if (unsent.isEmpty()) return true
        val (plays, never) = LastFmBacklog.prepare(unsent)
        store.lastFmSent(never)
        for (batch in plays.chunked(LastFmBacklog.BATCH)) if (!sendBatch(session, batch)) return false
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: LastFmException) {
      android.util.Log.w(TAG, "scrobble: $error")
      // Revoked: the plays stay as they are for when the user connects again.
      if (error.code == 9) account.revoked()
      return false
    } catch (error: Exception) {
      android.util.Log.w(TAG, "scrobble: $error")
      return false
    }
  }

  /**
   * Plays whose fate isn't known are looked for in Last.fm's history over their time: those found
   * are [LastFmSent.ALREADY], the rest [LastFmSent.UNSENT] and go like any other.
   */
  private suspend fun checkUnknown(session: LastFmSession) {
    while (true) {
      val unknown = store.unsentPlays(CHECK_PAGE, known = false)
      if (unknown.isEmpty()) return
      val (plays, never) = LastFmBacklog.prepare(unknown)
      store.lastFmSent(never)
      if (plays.isEmpty()) continue
      val (from, to) = LastFmBacklog.window(plays)
      val there =
        try {
          buildList<LastFmScrobble> {
            var page = 1
            do {
              val got = account.api.recent(session, page, from, to)
              addAll(got.scrobbles)
            } while (page++ < got.totalPages)
          }
        } catch (error: LastFmException) {
          if (error.code != PRO_REQUIRED) throw error
          // Last.fm lets only Pro accounts' API keys read history (code 33, since late 2026). Then
          // the time Last.fm was connected decides: the old outbox sent what was played after it.
          val since = account.connectedAt() ?: 0L
          store.settleUnknownPlays(since)
          android.util.Log.i(TAG, "can't read Last.fm history; earlier plays settled by the connection at $since")
          return
        }
      val found = LastFmBacklog.alreadyThere(plays, there)
      store.lastFmSent(plays.associate { (row, _) -> row to if (row in found) LastFmSent.ALREADY else LastFmSent.UNSENT })
      android.util.Log.i(TAG, "checked ${plays.size} earlier plays: ${found.size} already on Last.fm")
    }
  }

  /** One call of up to 50. False when sending should stop for now (Last.fm's daily limit). */
  private suspend fun sendBatch(session: LastFmSession, batch: List<Pair<Long, LastFmPlay>>): Boolean {
    val codes =
      try {
        account.api.scrobble(session, batch.map { it.second })
      } catch (error: LastFmException) {
        // A malformed request (6, 7) shouldn't hold up the rest: alone, the one at fault is refused.
        if (error.code != 6 && error.code != 7) throw error
        if (batch.size == 1) {
          store.lastFmSent(mapOf(batch[0].first to LastFmSent.REFUSED))
          android.util.Log.w(TAG, "scrobble refused: $error")
          return true
        }
        return batch.all { sendBatch(session, listOf(it)) }
      }
    val outcome = LastFmBacklog.outcome(batch.map { it.first }, codes)
    store.lastFmSent(outcome.sent)
    android.util.Log.i(TAG, "scrobbled ${batch.size}: ${outcome.taken} taken, ignored ${outcome.ignored}")
    if (outcome.taken > 0) lastMutable.value = batch.filterIndexed { i, _ -> codes[i] == 0 || codes[i] == -1 }.maxBy { it.second.at }.second
    if (outcome.dailyLimit) {
      fullUntil = System.currentTimeMillis() + DAILY_LIMIT_REST_MS
      return false
    }
    return true
  }

  companion object {
    private const val TAG = "LastFm"
    // Plays read at a time to send, and to check against Last.fm's history.
    private const val PAGE = 200
    private const val CHECK_PAGE = 500
    private const val DAILY_LIMIT_REST_MS = 60 * 60_000L
    private const val PRO_REQUIRED = 33

    /**
     * Last.fm's rule: a song over 30 s counts once half of it, or 4 minutes, has been heard.
     * Without a known length, 4 minutes.
     */
    fun counts(heardMs: Long, durationMs: Long): Boolean =
      if (durationMs <= 0) heardMs >= 240_000 else durationMs > 30_000 && heardMs >= minOf(durationMs / 2, 240_000)

    // A video's "(Official Video)" or "[Lyric Video]" isn't part of the song's name.
    private val videoNote = Regex("""\s*[(\[](?:official|music video|lyrics?|audio|visuali[sz]er|video)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

    /** What Last.fm is told: the lead artist (credits split Last.fm's artist pages), a clean title. */
    internal fun play(track: Track, at: Long, durationMs: Long): LastFmPlay? {
      if (!track.isPlayableMusic) return null
      val artist = com.sh1vvy.daylight.next.leadArtist(track.artist).removeSuffix(" - Topic").trim()
      val title = track.title.replace(videoNote, "").trim()
      if (artist.isBlank() || title.isBlank()) return null
      return LastFmPlay(artist, title, track.albumTitle?.takeIf { it.isNotBlank() && !track.isMusicVideo }, at, durationMs.takeIf { it > 0 } ?: track.durationMs)
    }
  }
}
