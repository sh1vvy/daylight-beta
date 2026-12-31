// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.Util
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.LARGE_ARTWORK_PX
import com.sh1vvy.daylight.next.ListeningService
import com.sh1vvy.daylight.next.R
import com.sh1vvy.daylight.next.artworkAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Custom session command to toggle like status from the notification panel. */
const val LIKE = "daylight.like"

/**
 * Loads high-resolution software bitmaps for MediaSession and notifications through Coil's memory
 * and disk cache, ensuring instant display without duplicate network fetches and full offline support.
 */
class CoilBitmapLoader(private val context: Context) : BitmapLoader {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun supportsMimeType(mimeType: String): Boolean =
    Util.isBitmapFactorySupportedMimeType(mimeType)

  override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
    val future = SettableFuture.create<Bitmap>()
    scope.launch {
      try {
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
        if (bitmap != null) future.set(bitmap)
        else future.setException(IllegalArgumentException("Could not decode bitmap bytes"))
      } catch (e: Exception) {
        future.setException(e)
      }
    }
    return future
  }

  override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
    val future = SettableFuture.create<Bitmap>()
    scope.launch {
      try {
        val raw = uri.toString()
        val targetUrl = artworkAt(raw, LARGE_ARTWORK_PX) ?: raw
        val request =
          ImageRequest.Builder(context)
            .data(targetUrl)
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request)
        val bitmap = result.image?.toBitmap()
        if (bitmap != null) {
          future.set(bitmap)
        } else {
          future.setException(IllegalStateException("No bitmap returned for $uri"))
        }
      } catch (e: Exception) {
        future.setException(e)
      }
    }
    return future
  }

  override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
    val data = metadata.artworkData
    if (data != null) return decodeBitmap(data)
    val uri = metadata.artworkUri
    if (uri != null) return loadBitmap(uri)
    return null
  }
}

/**
 * Builds the notification buttons for MediaSession's custom layout.
 * Slot 0 (left): Heart button to Like / Unlike the current song.
 * Slot 4 (right): On air in Daylight FM, a block/dislike button to turn down the song on this station.
 */
fun buildNotificationButtons(
  track: Track?,
  liked: Boolean,
  stationId: String?,
  likeLabel: CharSequence = if (liked) "Unlike" else "Like",
  dislikeLabel: CharSequence = "Never play on this station",
): List<CommandButton> {
  if (track == null) return emptyList()
  val buttons = mutableListOf<CommandButton>()

  val likeButton =
    CommandButton.Builder(
      if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED
    )
      .setSessionCommand(SessionCommand(LIKE, Bundle()))
      .setDisplayName(likeLabel)
      .setSlots(CommandButton.SLOT_BACK_SECONDARY)
      .setEnabled(true)
      .build()
  buttons.add(likeButton)

  if (stationId != null) {
    val dislikeButton =
      CommandButton.Builder(CommandButton.ICON_BLOCK)
        .setSessionCommand(SessionCommand(ListeningService.DISLIKE, Bundle()))
        .setDisplayName(dislikeLabel)
        .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
        .setEnabled(true)
        .build()
    buttons.add(dislikeButton)
  }

  return buttons
}

/**
 * Media3 notification provider for Daylight.
 *
 * Configures the notification panel with:
 * - The white butterfly icon ([R.drawable.daylight_mark]) for the status bar and notification pill
 * - Station or album subtext in the notification header
 * - Public lock screen visibility and transport categorization
 */
class DaylightNotificationProvider(
  private val context: Context,
  private val service: ListeningService,
) : DefaultMediaNotificationProvider(
  context,
  NotificationIdProvider { NOTIFICATION_ID },
  CHANNEL_ID,
  R.string.playback_channel,
) {
  init {
    setSmallIcon(R.drawable.daylight_mark)
  }

  override fun getNotificationContentTitle(mediaMetadata: MediaMetadata): CharSequence =
    mediaMetadata.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)

  override fun getNotificationContentText(mediaMetadata: MediaMetadata): CharSequence =
    mediaMetadata.artist?.toString().orEmpty()

  override fun addNotificationActions(
    session: MediaSession,
    mediaButtons: ImmutableList<CommandButton>,
    builder: NotificationCompat.Builder,
    actionFactory: MediaNotification.ActionFactory,
  ): IntArray {
    val compactActions = super.addNotificationActions(session, mediaButtons, builder, actionFactory)
    val metadata = session.player.mediaMetadata
    val station = service.currentStation()
    if (station != null) {
      builder.setSubText("Daylight FM • ${station.name}")
    } else if (!metadata.albumTitle.isNullOrBlank() && metadata.albumTitle != metadata.title) {
      builder.setSubText(metadata.albumTitle)
    } else {
      builder.setSubText(context.getString(R.string.app_name))
    }
    builder.setSmallIcon(R.drawable.daylight_mark)
    builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
    builder.setCategory(NotificationCompat.CATEGORY_TRANSPORT)
    return compactActions
  }

  companion object {
    const val CHANNEL_ID = "daylight_playback"
    const val NOTIFICATION_ID = 1_001
  }
}
