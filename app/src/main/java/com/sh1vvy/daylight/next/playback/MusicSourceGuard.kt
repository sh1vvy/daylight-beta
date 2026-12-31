// Copyright (C) 2026 sh1vvy. Original Daylight verified music transport boundary.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.sh1vvy.daylight.core.Track
import java.io.IOException

/**
 * Process-memory proof from parsed catalog metadata, never inferred from a cache key or URI. The
 * queue owner registers validated entries before making them available to Media3.
 */
class MusicSourceRegistry(capacity: Int = 256) {
  private val limit = capacity.coerceIn(16, 4096)
  private var active: Map<String, Track> = emptyMap()
  private val tracks =
    object : LinkedHashMap<String, Track>(limit, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>?) = size > limit
    }

  @Synchronized
  fun register(track: Track) {
    require(track.isPlayableMusic) { "A music source requires catalog audio proof" }
    tracks[track.key] = track
  }

  @Synchronized
  fun registerAll(values: Iterable<Track>) {
    // Validate the entire batch before changing any existing registrations.
    val batch = values.toList()
    require(batch.all(Track::isPlayableMusic)) { "A music source requires catalog audio proof" }
    batch.forEach { tracks[it.key] = it }
  }

  /** Queue ownership pins its current proof independently of the bounded recent lookup cache. */
  @Synchronized
  fun activate(values: Iterable<Track>) {
    val batch = values.toList()
    require(batch.all(Track::isPlayableMusic)) { "An active queue requires catalog audio proof" }
    active = batch.associateBy(Track::key)
  }

  @Synchronized
  fun find(provider: String, sourceId: String): Track? =
    (active["$provider:$sourceId"] ?: tracks["$provider:$sourceId"])?.takeIf { it.isPlayableMusic }

  @Synchronized
  fun clear() {
    active = emptyMap()
    tracks.clear()
  }

  internal fun requireTrack(dataSpec: DataSpec): Track {
    val uri = dataSpec.uri
    val provider = uri.host
    val sourceId = uri.pathSegments.singleOrNull()
    if (
      uri.scheme != "daylight" ||
        provider.isNullOrBlank() ||
        sourceId.isNullOrBlank() ||
        uri.authority != provider ||
        uri.query != null ||
        uri.fragment != null
    )
      throw IOException("Invalid music catalog identity")
    val track = find(provider, sourceId) ?: throw IOException("This song needs catalog validation")
    if (track.provider != provider || track.sourceId != sourceId || dataSpec.key != track.key)
      throw IOException("Music catalog and buffer identities do not match")
    return track
  }
}

/** Validate before a cache can satisfy a request without ever calling the provider transport. */
class MusicSourceGuard(
  private val upstream: DataSource,
  private val registry: MusicSourceRegistry,
) : DataSource {
  override fun addTransferListener(listener: TransferListener) =
    upstream.addTransferListener(listener)

  override fun getUri(): Uri? = upstream.uri

  override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

  override fun read(buffer: ByteArray, offset: Int, length: Int) =
    upstream.read(buffer, offset, length)

  override fun close() = upstream.close()

  override fun open(dataSpec: DataSpec): Long {
    if (dataSpec.uri.scheme == "daylight") registry.requireTrack(dataSpec)
    return upstream.open(dataSpec)
  }
}
