// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.net.Uri
import androidx.media3.datasource.*
import com.sh1vvy.daylight.core.*
import java.io.IOException
import kotlinx.coroutines.runBlocking

/** Called only by Media3's loader. Stable queue/cache keys outlive signed URLs. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ProviderDataSource(
  private val upstream: DataSource,
  private val provider: MusicProvider,
  private val registry: MusicSourceRegistry,
  /** Keeps the playback buffer to one stream per song; null where something else does (downloads). */
  private val buffer: BufferStreams? = null,
) : DataSource {
  override fun addTransferListener(listener: TransferListener) =
    upstream.addTransferListener(listener)

  override fun getUri(): Uri? = upstream.uri

  override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

  override fun read(buffer: ByteArray, offset: Int, length: Int) =
    upstream.read(buffer, offset, length)

  override fun close() = upstream.close()

  override fun open(dataSpec: DataSpec): Long {
    if (dataSpec.uri.scheme != "daylight") return upstream.open(dataSpec)
    if (dataSpec.uri.host != provider.id) throw IOException("Unsupported music provider")
    val track = registry.requireTrack(dataSpec)
    fun spec(refresh: Boolean): DataSpec {
      val stream = runBlocking { provider.resolve(track, refresh) }
      buffer?.check(track, stream, dataSpec.position)
      return dataSpec
        .buildUpon()
        .setUri(stream.url)
        .setHttpRequestHeaders(dataSpec.httpRequestHeaders + stream.headers)
        .build()
    }
    try {
      return upstream.open(spec(false))
    } catch (error: HttpDataSource.InvalidResponseCodeException) {
      if (error.responseCode != 403 && error.responseCode != 410) throw error
      upstream.close()
      return upstream.open(spec(true)) // One refresh; offsets and Range are retained.
    }
  }
}

/**
 * A song's buffered bytes come from one stream. Premium and free audio are different files, so a
 * buffer filled from one can't be finished from the other: a song that changes stream is cleared
 * and read again from its start (the player's retry does that), never stitched together.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class BufferStreams(
  private val cache: () -> androidx.media3.datasource.cache.Cache,
  /** Told which stream a song's buffer now holds, so the buffer can list whole songs for offline. */
  private val noted: (Track, PlayableStream) -> Unit = { _, _ -> },
  /** Told when a song's buffer starts holding a stream, so the quality label can follow it. */
  private val changed: (Track) -> Unit,
) {
  /** Songs whose stream changed partway: only a read from the start may go on. */
  private val restarting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  /** Bits per second of the stream [key]'s buffer holds, or 0 when unknown. */
  fun bitrate(key: String): Int = cache().getContentMetadata(key).get(BITRATE, 0L).toInt()

  internal fun check(track: Track, stream: PlayableStream, position: Long) {
    val buffer = cache()
    val identity = Downloads.identity(stream)
    val held = buffer.getContentMetadata(track.key).get(STREAM, null as String?)
    if (held == identity && track.key !in restarting) return
    if (held != null && held != identity) {
      buffer.removeResource(track.key)
      restarting += track.key
    }
    if (position > 0 && track.key in restarting) throw StreamChanged()
    restarting -= track.key
    buffer.applyContentMetadataMutations(
      track.key,
      androidx.media3.datasource.cache.ContentMetadataMutations().set(STREAM, identity).set(BITRATE, stream.bitrate.toLong()),
    )
    noted(track, stream)
    android.util.Log.i("DaylightStream", "${track.title}: buffering $identity, ${stream.bitrate / 1000} kbps")
    changed(track)
  }

  // Not worth Media3's load retries, which would only meet the same answer: the player's own retry
  // prepares the song again, and that reads from the top.
  class StreamChanged : java.io.FileNotFoundException("The song's stream changed; it starts again from the top")

  private companion object {
    const val STREAM = "daylight-stream"
    const val BITRATE = "daylight-bitrate"
  }
}
