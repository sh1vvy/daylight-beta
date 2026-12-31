// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.widget

import android.content.Context
import android.os.SystemClock
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import org.json.JSONObject

/**
 * What the widgets show: the current song, where it was and when, and whether it's playing. Kept
 * on disk so a widget can draw itself after the service has gone, or after a reboot.
 */
internal data class WidgetSnapshot(
  val track: Track?,
  val positionMs: Long = 0,
  val durationMs: Long = 0,
  /** elapsedRealtime when [positionMs] was read. */
  val at: Long = SystemClock.elapsedRealtime(),
  val playing: Boolean = false,
  val liked: Boolean = false,
) {
  /** Where the song is now: moved on by the time since [at] while it plays. */
  fun positionNow(): Long {
    val now = SystemClock.elapsedRealtime()
    // A reading from before a reboot (the clock restarted) no longer moves.
    val moved = if (playing && now >= at) now - at else 0
    return (positionMs + moved).coerceIn(0, durationMs.coerceAtLeast(positionMs))
  }

  fun fraction(): Float = if (durationMs <= 0) 0f else (positionNow().toFloat() / durationMs).coerceIn(0f, 1f)

  private fun encode(): String =
    JSONObject()
      .apply {
        track?.let { t ->
          put("provider", t.provider)
          put("source", t.sourceId)
          put("title", t.title)
          put("artist", t.artist)
          put("artwork", t.artwork)
          put("duration", t.durationMs)
          put("provenance", t.provenance.name)
          put("album_id", t.albumId)
          put("album", t.albumTitle)
        }
        put("position", positionMs)
        put("length", durationMs)
        put("at", at)
        put("playing", playing)
        put("liked", liked)
      }
      .toString()

  companion object {
    private const val PREFS = "daylight-widgets"
    private const val KEY = "now-playing"

    fun load(context: Context): WidgetSnapshot {
      val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return WidgetSnapshot(null)
      return runCatching {
          val o = JSONObject(json)
          val track =
            o.optString("provider").takeIf(String::isNotBlank)?.let {
              Track(
                it,
                o.getString("source"),
                o.optString("title"),
                o.optString("artist"),
                o.optString("artwork").takeIf { a -> a.isNotBlank() && a != "null" },
                o.optLong("duration"),
                runCatching { TrackProvenance.valueOf(o.optString("provenance")) }.getOrDefault(TrackProvenance.UNVERIFIED),
                o.optString("album_id").takeIf { a -> a.isNotBlank() && a != "null" },
                o.optString("album").takeIf { a -> a.isNotBlank() && a != "null" },
              )
            }
          WidgetSnapshot(track, o.optLong("position"), o.optLong("length"), o.optLong("at"), o.optBoolean("playing"), o.optBoolean("liked"))
        }
        .getOrDefault(WidgetSnapshot(null))
    }

    fun save(context: Context, snapshot: WidgetSnapshot) {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, snapshot.encode()).apply()
    }
  }
}
