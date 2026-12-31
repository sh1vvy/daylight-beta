// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.LARGE_ARTWORK_PX
import com.sh1vvy.daylight.next.artworkAt
import com.sh1vvy.daylight.player.PlayerQueueLane

fun QueueEntry.mediaItem(
  lane: PlayerQueueLane = runCatching { PlayerQueueLane.valueOf(this.lane.orEmpty()) }.getOrDefault(PlayerQueueLane.COLLECTION),
): MediaItem =
  MediaItem.Builder()
    .setMediaId(id)
    .setUri(
      if (track.provider == "fixture") Uri.parse(track.sourceId)
      else
        Uri.Builder()
          .scheme("daylight")
          .authority(track.provider)
          .appendPath(track.sourceId)
          .build()
    )
    .setCustomCacheKey(track.key)
    .setMediaMetadata(
      MediaMetadata.Builder()
        .setTitle(track.title)
        .setArtist(track.artist)
        .setAlbumTitle(track.albumTitle)
        .setArtworkUri(artworkAt(track.artwork, LARGE_ARTWORK_PX)?.let(Uri::parse))
        .setExtras(
          Bundle().apply {
            putString("provider", track.provider)
            putString("source", track.sourceId)
            putLong("duration", track.durationMs)
            putString("provenance", track.provenance.name)
            putString("album_id", track.albumId)
            putString("raw_artwork", track.artwork)
            if (lane != PlayerQueueLane.COLLECTION) putString(LANE_EXTRA, lane.name)
          }
        )
        .build()
    )
    .build()

fun MediaItem.queueEntry(): QueueEntry {
  val extra = mediaMetadata.extras
  val track =
    Track(
      extra?.getString("provider") ?: "youtube",
      extra?.getString("source") ?: mediaId,
      mediaMetadata.title?.toString().orEmpty(),
      mediaMetadata.artist?.toString().orEmpty(),
      extra?.getString("raw_artwork") ?: mediaMetadata.artworkUri?.toString(),
      extra?.getLong("duration") ?: 0,
      runCatching { TrackProvenance.valueOf(extra?.getString("provenance").orEmpty()) }
        .getOrDefault(TrackProvenance.UNVERIFIED),
      extra?.getString("album_id"),
      mediaMetadata.albumTitle?.toString(),
    )
  return QueueEntry(mediaId, track, extra?.getString(LANE_EXTRA))
}
