// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * Each request owns a generation; even non-cooperative provider calls cannot publish stale data.
 */
class SearchCoordinator(
  private val provider: MusicProvider,
  private val cache: SearchCache,
  private val scope: CoroutineScope,
  private val debounceMs: Long = 280,
  private val localCandidates: suspend () -> List<Track> = { emptyList() },
  private val worker: CoroutineDispatcher = Dispatchers.Default,
  private val acceptTrack: (Track) -> Boolean = { true },
) {
  data class State(
    val query: String = "",
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val cached: Boolean = false,
    val failed: Boolean = false,
    /** It failed because the provider refuses searches without an account. */
    val needsAccount: Boolean = false,
    val bestMatch: Track? = null,
    val correctedQuery: String? = null,
  )

  private val mutable = MutableStateFlow(State())
  val state: StateFlow<State> = mutable.asStateFlow()
  private var job: Job? = null
  private var generation = 0L

  fun search(query: String, immediate: Boolean = false) {
    val text = query.trim().replace(Regex("\\s+"), " ")
    val request = ++generation
    job?.cancel()
    if (text.isEmpty()) {
      mutable.value = State(query = query)
      return
    }
    val same =
      mutable.value.query.trim().replace(Regex("\\s+"), " ").equals(text, ignoreCase = true)
    mutable.value =
      State(
        query,
        if (same) mutable.value.tracks.filter(acceptTrack) else emptyList(),
        loading = true,
      )
    job =
      scope.launch {
        val key = text.lowercase(Locale.ROOT)
        try {
          // A cache failure must not prevent an online search.
          val saved =
            try {
              cache.readSearch(key)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              null
            }
          val local =
            try {
              localCandidates() + cache.knownTracks()
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              emptyList()
            }
          val matches =
            withContext(worker) {
              SearchMatcher.rank(text, local.filter(acceptTrack), localOnly = true).tracks
            }
          val initial =
            withContext(worker) {
              SearchMatcher.rank(
                text,
                saved.orEmpty().filter(acceptTrack) + matches,
                matches.map(Track::key).toSet(),
              )
            }
          if (request != generation) return@launch
          if (saved != null || initial.tracks.isNotEmpty())
            mutable.value =
              mutable.value.copy(
                tracks = initial.tracks,
                bestMatch = initial.bestMatch,
                cached = true,
              )
          if (!immediate) delay(debounceMs)
          val response = provider.searchDetailed(text)
          val ranked =
            withContext(worker) {
              SearchMatcher.rank(
                response.correctedQuery ?: text,
                response.tracks.filter(acceptTrack) + matches,
                matches.map(Track::key).toSet(),
              )
            }
          val tracks = ranked.tracks
          ensureActive()
          if (request != generation) return@launch
          if (request == generation)
            mutable.value =
              State(
                query,
                tracks,
                bestMatch = ranked.bestMatch,
                correctedQuery = response.correctedQuery,
              )
          try {
            cache.writeSearch(key, tracks)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            /* Fresh results remain usable without disk caching. */
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          if (request == generation)
            mutable.value = mutable.value.copy(loading = false, failed = true, needsAccount = error is SearchNeedsAccount)
        }
      }
  }
}
