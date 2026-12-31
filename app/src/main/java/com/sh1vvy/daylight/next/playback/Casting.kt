// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.content.Context
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.sh1vvy.daylight.core.MusicProvider
import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.Track
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

/**
 * Google Cast setup: Google's default media receiver (no receiver app of our own is needed for
 * audio), and Cast devices offered in Android's own output switcher next to the phone and
 * Bluetooth, with the way back to the phone too.
 */
class DaylightCastOptions : OptionsProvider {
  override fun getCastOptions(context: Context): CastOptions =
    CastOptions.Builder()
      .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
      .setRemoteToLocalEnabled(true)
      .build()

  override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/**
 * Turns Daylight's queue entries into something a Cast device can play. Our items point at
 * `daylight://` links resolved only at play time; a Chromecast needs the real stream, so each is
 * resolved first (ahead of time when a cast starts, see [prepare]). The original item is kept, so
 * the queue comes back to the phone exactly as it was.
 */
class CastItems(private val provider: MusicProvider, private val scope: CoroutineScope) : MediaItemConverter {
  private val default = DefaultMediaItemConverter()
  private val streams = ConcurrentHashMap<String, PlayableStream>()
  private val originals = ConcurrentHashMap<String, MediaItem>()
  private val lane = Semaphore(3)

  /** Resolves [items]' streams in the background, so handing them to a Cast device is instant. */
  fun prepare(items: List<MediaItem>) {
    items.forEach { item ->
      val track = item.track() ?: return@forEach
      if (streams[track.key]?.let { it.expiresAtMs > System.currentTimeMillis() + 60_000 } == true) return@forEach
      scope.launch { lane.withPermit { runCatching { provider.resolve(track, false) }.getOrNull()?.let { streams[track.key] = it } } }
    }
  }

  override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
    originals[mediaItem.mediaId] = mediaItem
    val track = mediaItem.track() ?: return default.toMediaQueueItem(mediaItem)
    // Not resolved ahead (added mid-cast): resolve now, briefly. The stream cache usually has it.
    val stream =
      streams[track.key]?.takeIf { it.expiresAtMs > System.currentTimeMillis() + 30_000 }
        ?: runBlocking { withTimeoutOrNull(3_500) { runCatching { provider.resolve(track, false) }.getOrNull() } }?.also { streams[track.key] = it }
    val remote =
      mediaItem.buildUpon()
        .setUri(stream?.url ?: mediaItem.localConfiguration?.uri.toString())
        .setMimeType(stream?.mimeType ?: MimeTypes.AUDIO_WEBM)
        .build()
    return default.toMediaQueueItem(remote)
  }

  override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
    val converted = default.toMediaItem(mediaQueueItem)
    return originals[converted.mediaId] ?: converted
  }

  private fun MediaItem.track(): Track? {
    val extras = mediaMetadata.extras ?: return null
    val provider = extras.getString("provider") ?: return null
    val source = extras.getString("source") ?: return null
    if (provider == "fixture") return null
    return Track(
      provider,
      source,
      mediaMetadata.title?.toString().orEmpty(),
      mediaMetadata.artist?.toString().orEmpty(),
      durationMs = extras.getLong("duration"),
      provenance = runCatching { com.sh1vvy.daylight.core.TrackProvenance.valueOf(extras.getString("provenance") ?: "") }.getOrDefault(com.sh1vvy.daylight.core.TrackProvenance.UNVERIFIED),
    )
  }
}
