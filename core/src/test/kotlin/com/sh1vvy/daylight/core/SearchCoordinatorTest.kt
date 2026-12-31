// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchCoordinatorTest {
  private val song = Track("test", "1", "Saved song", "Artist")

  private class Cache(var rows: List<Track>? = null, val known: List<Track> = emptyList()) :
    SearchCache {
    override suspend fun knownTracks() = known

    override suspend fun readSearch(query: String) = rows

    override suspend fun writeSearch(query: String, tracks: List<Track>) {
      rows = tracks
    }
  }

  private fun provider(block: suspend (String) -> List<Track>) =
    object : MusicProvider {
      override val id = "test"

      override suspend fun search(query: String) = block(query)

      override suspend fun resolve(track: Track, refresh: Boolean) = error("Unused")
    }

  @Test
  fun offlineMixedCachesRejectUnknownAudioBeforeRankingOrDeduplicating() = runTest {
    val official =
      Track(
        "youtube",
        "same-id",
        "Bright Day",
        "Artist",
        provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
      )
    val known = official.copy(sourceId = "known-song", title = "Bright Day Session")
    val other = Track("another-provider", "local-song", "Bright Day Local", "Artist")
    val rejected =
      listOf(
        official.copy(provenance = TrackProvenance.UNVERIFIED),
        Track("youtube", "unverified-local", "Bright Day", "Artist"),
        Track("youtube", "unverified-known", "Bright Day", "Artist"),
      )
    val s =
      SearchCoordinator(
        provider { throw java.io.IOException("Offline") },
        Cache(listOf(rejected[0]), known = listOf(rejected[2], known)),
        backgroundScope,
        0,
        localCandidates = { listOf(rejected[1], official, other) },
        worker = UnconfinedTestDispatcher(testScheduler),
        acceptTrack = { it.provider != "youtube" || it.isCatalogAudio },
      )
    s.search("bright day", immediate = true)
    runCurrent()
    assertEquals(setOf(official, known, other), s.state.value.tracks.toSet())
    assertEquals(official, s.state.value.bestMatch)
    assertTrue(s.state.value.failed)
    assertTrue(s.state.value.cached)
    assertTrue(s.state.value.tracks.none { it in rejected })

    val onlyUnknown =
      SearchCoordinator(
        provider { throw java.io.IOException("Offline") },
        Cache(rejected, known = rejected),
        backgroundScope,
        0,
        localCandidates = { rejected },
        worker = UnconfinedTestDispatcher(testScheduler),
        acceptTrack = { it.isCatalogAudio },
      )
    onlyUnknown.search("bright day", immediate = true)
    runCurrent()
    assertTrue(onlyUnknown.state.value.tracks.isEmpty())
    assertNull(onlyUnknown.state.value.bestMatch)
  }

  @Test
  fun rejectedProviderRowsNeverBecomeBestMatchOrEnterTheDurableSearchCache() = runTest {
    val official =
      Track(
        "youtube",
        "official-song",
        "Bright Day",
        "Artist",
        provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
      )
    val video = official.copy(sourceId = "music-video", provenance = TrackProvenance.UNVERIFIED)
    val stale = official.copy(provenance = TrackProvenance.UNVERIFIED)
    val cache = Cache(listOf(stale))
    val s =
      SearchCoordinator(
        provider { listOf(video, stale, official) },
        cache,
        backgroundScope,
        0,
        worker = UnconfinedTestDispatcher(testScheduler),
        acceptTrack = { it.isCatalogAudio },
      )
    s.search("bright day", immediate = true)
    runCurrent()
    assertEquals(listOf(official), s.state.value.tracks)
    assertEquals(official, s.state.value.bestMatch)
    assertEquals(listOf(official), cache.rows)
    assertFalse(s.state.value.failed)
  }

  @Test
  fun typoFindsLocalMusicWhenOfflineWithoutAnExactQueryCache() = runTest {
    val local = Track("test", "swift", "Blank Space", "Taylor Swift")
    val s =
      SearchCoordinator(
        provider { throw java.io.IOException() },
        Cache(),
        backgroundScope,
        0,
        localCandidates = { listOf(local) },
        worker = UnconfinedTestDispatcher(testScheduler),
      )
    s.search("talyor swfit blnak spcae")
    runCurrent()
    assertEquals(local, s.state.value.bestMatch)
    assertEquals(listOf(local), s.state.value.tracks)
    assertTrue(s.state.value.failed)
  }

  @Test
  fun failedRefreshKeepsDurableResults() = runTest {
    val s =
      SearchCoordinator(
        provider { throw java.io.IOException() },
        Cache(listOf(song)),
        backgroundScope,
        0,
        worker = UnconfinedTestDispatcher(testScheduler),
      )
    s.search("saved")
    runCurrent()
    assertEquals(listOf(song), s.state.value.tracks)
    assertTrue(s.state.value.cached)
    assertTrue(s.state.value.failed)
  }

  @Test
  fun lateNonCooperativeResultsCannotReplaceNewQuery() = runTest {
    val s =
      SearchCoordinator(
        provider { q ->
          if (q == "old") withContext(NonCancellable) { delay(200) }
          listOf(song.copy(sourceId = q))
        },
        Cache(),
        backgroundScope,
        0,
        worker = UnconfinedTestDispatcher(testScheduler),
      )
    s.search("old")
    runCurrent()
    s.search("new")
    runCurrent()
    advanceTimeBy(300)
    runCurrent()
    assertEquals("new", s.state.value.tracks.single().sourceId)
  }

  @Test
  fun clearingAndDuplicateResultsDoNotResurrectOldRows() = runTest {
    val s =
      SearchCoordinator(
        provider { listOf(song, song) },
        Cache(),
        backgroundScope,
        0,
        worker = UnconfinedTestDispatcher(testScheduler),
      )
    s.search("  Song  ")
    runCurrent()
    assertEquals(1, s.state.value.tracks.size)
    s.search("")
    runCurrent()
    assertEquals(SearchCoordinator.State(), s.state.value)
  }

  @Test
  fun inputRetainsSpacesAndCacheFailuresDoNotBlockFreshResults() = runTest {
    val broken =
      object : SearchCache {
        override suspend fun readSearch(query: String): List<Track>? = throw java.io.IOException()

        override suspend fun writeSearch(query: String, tracks: List<Track>) {
          throw java.io.IOException()
        }
      }
    var searched = ""
    val s =
      SearchCoordinator(
        provider {
          searched = it
          listOf(song)
        },
        broken,
        backgroundScope,
        0,
        worker = UnconfinedTestDispatcher(testScheduler),
      )
    s.search("Daft ")
    runCurrent()
    assertEquals("Daft ", s.state.value.query)
    s.search(s.state.value.query + "Punk")
    runCurrent()
    assertEquals("Daft Punk", searched)
    assertEquals(listOf(song), s.state.value.tracks)
    assertFalse(s.state.value.failed)
  }
}
