// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.widget

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.next.DaylightApp
import com.sh1vvy.daylight.next.ListeningService
import com.sh1vvy.daylight.next.playback.mediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What a widget does beyond play, pause and skip (those go to the session as media buttons): the
 * heart, and the Sky widget's "play what you play at this hour".
 */
class WidgetActions : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext as DaylightApp
    val result = goAsync()
    app.applicationScope.launch {
      try {
        when (intent.action) {
          LIKE -> like(app)
          PLAY_HOUR -> playHour(app)
          // As the player's own buttons: back restarts a song that's underway, next moves on.
          PREVIOUS -> control(app) { it.seekToPrevious() }
          NEXT -> control(app) { it.seekToNextMediaItem() }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("That didn't go through. Try it in Daylight.")
      } finally {
        result.finish()
      }
    }
  }

  private suspend fun like(app: DaylightApp) {
    val snapshot = WidgetSnapshot.load(app)
    val track = snapshot.track ?: return
    withTimeoutOrNull(5_000) { app.experience.state.first { it.ready } } ?: return
    app.experience.toggleLike(track)
    val liked = app.experience.state.value.likes.any { it.key == track.key }
    // The saved state may have moved on to another song while the like was saved.
    val latest = WidgetSnapshot.load(app)
    if (latest.track?.key == track.key) Widgets.publish(app, latest.copy(liked = liked))
  }

  private suspend fun playHour(app: DaylightApp) {
    val (_, songs) = Widgets.hourSongs(app) ?: return
    val playable = songs.filter { it.provider != app.provider.id || it.isPlayableMusic }
    if (playable.isEmpty()) return
    control(app) { controller ->
      controller.setMediaItems(playable.map { QueueEntry.of(it).mediaItem() }, 0, 0)
      controller.prepare()
      controller.play()
    }
  }

  /**
   * Connects to the session for one command. Media buttons only carry play and pause from a
   * widget (Media3 ignores other keys there, so the service is never started for nothing).
   */
  private fun control(app: DaylightApp, command: (MediaController) -> Unit) {
    val token = SessionToken(app, ComponentName(app, ListeningService::class.java))
    val future = MediaController.Builder(app, token).buildAsync()
    future.addListener(
      {
        val controller = runCatching { future.get() }.getOrNull() ?: return@addListener
        command(controller)
        // Let the commands reach the session before letting go of it.
        Handler(Looper.getMainLooper()).postDelayed({ controller.release() }, 1_000)
      },
      { Handler(Looper.getMainLooper()).post(it) },
    )
  }

  companion object {
    const val LIKE = "com.sh1vvy.daylight.next.widget.LIKE"
    const val PLAY_HOUR = "com.sh1vvy.daylight.next.widget.PLAY_HOUR"
    const val PREVIOUS = "com.sh1vvy.daylight.next.widget.PREVIOUS"
    const val NEXT = "com.sh1vvy.daylight.next.widget.NEXT"
  }
}
