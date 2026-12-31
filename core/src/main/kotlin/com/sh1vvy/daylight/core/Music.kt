// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.util.UUID

/**
 * A provider must positively identify catalog audio; a YouTube category or thumbnail is not proof.
 */
enum class TrackProvenance {
  UNVERIFIED,
  MUSIC_CATALOG_AUDIO,
  /** A music video (official or uploaded) from the music catalog; it plays its own audio. */
  MUSIC_VIDEO,
  /**
   * Known only from listening history kept elsewhere (Last.fm): an artist and a title, no source.
   * Counts as listening; never plays.
   */
  LISTENED,
}

/** Stable catalog identity, never an expiring playback URL. */
data class Track(
  val provider: String,
  val sourceId: String,
  val title: String,
  val artist: String,
  val artwork: String? = null,
  val durationMs: Long = 0,
  val provenance: TrackProvenance = TrackProvenance.UNVERIFIED,
  val albumId: String? = null,
  val albumTitle: String? = null,
) {
  init {
    require(provider.isNotBlank() && sourceId.isNotBlank())
  }

  val isCatalogAudio: Boolean
    get() = provenance == TrackProvenance.MUSIC_CATALOG_AUDIO

  val isMusicVideo: Boolean
    get() = provenance == TrackProvenance.MUSIC_VIDEO

  /**
   * Verified catalog music, audio or video. Playback, collections and likes accept both; Home,
   * radio and recommendations stay audio-only, as the canary did.
   */
  val isPlayableMusic: Boolean
    get() = isCatalogAudio || isMusicVideo

  /** Counts as listening for stats: playable music, or a song from history kept elsewhere. */
  val isListening: Boolean
    get() = isPlayableMusic || provenance == TrackProvenance.LISTENED

  val key: String
    get() = "$provider:$sourceId"

  // Worked out once per Track: Replay groups tens of thousands of listens by these.
  /** One song whichever upload or version of it: core title by the same lead artist. */
  internal val songKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { songIdentity(title, artist) }

  /** The first credited artist, as written. */
  internal val leadArtist: String by lazy(LazyThreadSafetyMode.PUBLICATION) { leadArtistOf(artist) }
}

/** [lane] is how the song got into the queue ("ADDED", "RADIO"); null for the list being played. */
data class QueueEntry(val id: String, val track: Track, val lane: String? = null) {
  companion object {
    fun of(track: Track) = QueueEntry(UUID.randomUUID().toString(), track)
  }
}

data class ListeningSession(
  val entries: List<QueueEntry> = emptyList(),
  val currentId: String? = null,
  val positionMs: Long = 0,
) {
  init {
    require(entries.map { it.id }.distinct().size == entries.size)
    require(positionMs >= 0)
    require(if (entries.isEmpty()) currentId == null else entries.any { it.id == currentId })
  }

  val currentIndex: Int
    get() = entries.indexOfFirst { it.id == currentId }

  val current: QueueEntry?
    get() = entries.getOrNull(currentIndex)

  fun enqueue(track: Track): ListeningSession {
    val entry = QueueEntry.of(track)
    return copy(entries = entries + entry, currentId = currentId ?: entry.id)
  }

  fun select(entryId: String): ListeningSession =
    if (entries.any { it.id == entryId }) copy(currentId = entryId, positionMs = 0) else this

  fun remove(entryId: String): ListeningSession {
    val index = entries.indexOfFirst { it.id == entryId }
    if (index < 0) return this
    val remaining = entries.filterNot { it.id == entryId }
    if (remaining.isEmpty()) return ListeningSession()
    return if (currentId == entryId)
      copy(
        entries = remaining,
        currentId = remaining[index.coerceAtMost(remaining.lastIndex)].id,
        positionMs = 0,
      )
    else copy(entries = remaining)
  }

  fun move(entryId: String, targetIndex: Int): ListeningSession {
    val from = entries.indexOfFirst { it.id == entryId }
    if (from < 0 || entries.isEmpty()) return this
    val next = entries.toMutableList()
    val item = next.removeAt(from)
    next.add(targetIndex.coerceIn(0, next.size), item)
    return copy(entries = next)
  }
}

data class PlayableStream(
  val url: String,
  val headers: Map<String, String> = emptyMap(),
  val expiresAtMs: Long = 0,
  /** The stream's content type ("audio/webm", "audio/mp4"), when known; a Cast receiver needs it. */
  val mimeType: String? = null,
  /** The stream's average bitrate in bits per second, when the source states it; 0 otherwise. */
  val bitrate: Int = 0,
  /** Which file this is, when the URL alone doesn't say (a lossless source's recording). */
  val identity: String? = null,
  /** What it is, in words ("FLAC · 24-bit/96 kHz"), when the source has checked. */
  val label: String? = null,
)

interface MusicProvider {
  val id: String

  suspend fun search(query: String): List<Track>

  suspend fun searchDetailed(query: String): SearchResponse = SearchResponse(search(query))

  /** Revalidate an exact catalog identity. Never guess an audio recording from a video title. */
  suspend fun catalogTrack(track: Track): Track? = track.takeIf { it.isCatalogAudio }

  suspend fun resolve(track: Track, refresh: Boolean = false): PlayableStream
}

data class SearchResponse(val tracks: List<Track>, val correctedQuery: String? = null)

interface SearchCache {
  suspend fun readSearch(query: String): List<Track>?

  suspend fun writeSearch(query: String, tracks: List<Track>)

  suspend fun knownTracks(): List<Track> = emptyList()
}
