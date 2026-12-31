// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.util.LruCache
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.media3.session.MediaButtonReceiver
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.sh1vvy.daylight.core.DayPart
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.songsForNow
import com.sh1vvy.daylight.next.DaylightApp
import com.sh1vvy.daylight.next.MainActivity
import com.sh1vvy.daylight.next.R
import com.sh1vvy.daylight.next.artworkAt
import com.sh1vvy.daylight.next.artworkRequestPx
import com.sh1vvy.daylight.next.data.WeatherSource
import com.sh1vvy.daylight.next.design.ArtworkPalette
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.Sky
import com.sh1vvy.daylight.next.design.loadArtworkPalette
import com.sh1vvy.daylight.next.habitArtist
import com.sh1vvy.daylight.next.habitLine
import com.sh1vvy.daylight.next.homeGreeting
import com.sh1vvy.daylight.next.leadArtist
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Draws every Daylight widget on the home screen. The listening service tells it what's playing
 * ([publish]); the widgets' own providers ask it to redraw after a resize, a reboot or the sky's
 * quarter-hour ([refresh]). While a song plays and the screen is on, the timeline moves on every
 * ten seconds; nothing runs with the screen off or the music stopped.
 */
internal object Widgets {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val drawing = Mutex()
  private var pending: Job? = null
  private var ticker: Job? = null
  private val covers = LruCache<String, Bitmap>(4)

  /** Whether the listening service is alive in this process: a saved "playing" means nothing without it. */
  @Volatile var serviceAlive = false

  /** The service's latest state: saved, then drawn shortly after (several changes at once draw once). */
  fun publish(context: Context, snapshot: WidgetSnapshot) {
    WidgetSnapshot.save(context, snapshot)
    schedule(context.applicationContext, 150)
  }

  /** Saves where playback is without redrawing: so a widget drawn after the app is killed shows the right moment. */
  fun note(context: Context, snapshot: WidgetSnapshot) = WidgetSnapshot.save(context, snapshot)

  /**
   * The saved state as it can be shown now. A "playing" saved by a service that has since died
   * (killed, updated) is paused where it was last seen, never moved on by the clock.
   */
  private fun current(context: Context): WidgetSnapshot =
    WidgetSnapshot.load(context).let { if (it.playing && !serviceAlive) it.copy(playing = false) else it }

  /** Redraws everything from the saved state; [result] (a receiver's goAsync) finishes when it's done. */
  fun refresh(context: Context, result: BroadcastReceiver.PendingResult? = null) {
    val app = context.applicationContext
    scope.launch {
      try {
        drawAll(app)
      } finally {
        result?.finish()
      }
    }
  }

  private fun schedule(context: Context, delayMs: Long) {
    pending?.cancel()
    pending =
      scope.launch {
        delay(delayMs)
        drawAll(context)
      }
  }

  private fun ids(context: Context, provider: Class<*>): IntArray =
    AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, provider))

  private suspend fun drawAll(context: Context) {
    val manager = AppWidgetManager.getInstance(context)
    val snapshot = current(context)
    drawing.withLock {
      for (id in ids(context, NowPlayingWidget::class.java)) runSafely { manager.updateAppWidget(id, nowPlaying(context, manager, id, snapshot)) }
      for (id in ids(context, SkyWidget::class.java)) runSafely { manager.updateAppWidget(id, sky(context, manager, id, snapshot)) }
    }
    keepTime(context, snapshot)
  }

  private inline fun runSafely(block: () -> Unit) {
    try {
      block()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // One widget failing to draw (a cover that won't decode, a launcher refusing the update)
      // leaves it as it was; the others still draw.
    }
  }

  /** Moves the timeline on while music plays and someone can see it. */
  private fun keepTime(context: Context, snapshot: WidgetSnapshot) {
    if (!(snapshot.playing && serviceAlive)) {
      ticker?.cancel()
      return
    }
    if (ticker?.isActive == true) return
    ticker =
      scope.launch {
        val power = context.getSystemService(PowerManager::class.java)
        while (true) {
          delay(10_000)
          val now = current(context)
          if (!now.playing) break
          if (power?.isInteractive != true) continue
          val manager = AppWidgetManager.getInstance(context)
          drawing.withLock {
            for (id in ids(context, NowPlayingWidget::class.java)) runSafely {
              val layout = layoutFor(context, manager, id)
              val views = RemoteViews(context.packageName, layout.res)
              views.setImageViewBitmap(R.id.timeline, timeline(context, layout, now, palette(context, now.track?.artwork)))
              manager.partiallyUpdateAppWidget(id, views)
            }
          }
        }
      }
  }

  // ——— Sizes ———

  private enum class Kind { SMALL, WIDE, TALL }

  private class Layout(val kind: Kind, val w: Float, val h: Float, val density: Float) {
    val res
      get() =
        when (kind) {
          Kind.SMALL -> R.layout.widget_small
          Kind.WIDE -> R.layout.widget_wide
          Kind.TALL -> R.layout.widget_tall
        }

    fun px(dp: Float) = (dp * density).toInt().coerceAtLeast(1)
  }

  /** The widget's size in dp as it's shown now (portrait: the narrow width and the tall height). */
  private fun sizeOf(context: Context, manager: AppWidgetManager, id: Int): Pair<Float, Float> {
    val o = manager.getAppWidgetOptions(id)
    val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val w = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
    val h = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
    return (if (w > 0) w.toFloat() else 170f) to (if (h > 0) h.toFloat() else 170f)
  }

  private fun layoutFor(context: Context, manager: AppWidgetManager, id: Int): Layout {
    val (w, h) = sizeOf(context, manager, id)
    val kind =
      when {
        h >= w * 1.35f -> Kind.TALL
        w >= h * 1.5f -> Kind.WIDE
        else -> Kind.SMALL
      }
    return Layout(kind, w, h, context.resources.displayMetrics.density)
  }

  private fun radius(context: Context, density: Float): Float =
    if (Build.VERSION.SDK_INT >= 31) context.resources.getDimension(android.R.dimen.system_app_widget_background_radius)
    else 22 * density

  // ——— Pictures ———

  private suspend fun cover(context: Context, url: String?, px: Int): Bitmap? {
    if (url == null) return null
    val size = artworkRequestPx(px)
    val key = "$url@$size"
    covers.get(key)?.let { return it }
    return try {
      SingletonImageLoader.get(context)
        .execute(ImageRequest.Builder(context).data(artworkAt(url, size)).size(size, size).allowHardware(false).build())
        .image
        ?.toBitmap()
        ?.also { covers.put(key, it) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }

  private suspend fun palette(context: Context, url: String?): WidgetInk =
    WidgetInk.of(url?.let { loadArtworkPalette(context, it) } ?: ArtworkPalette.Neutral)

  /** The wide widget's cover pane (dp): as tall as the widget allows, but never more than 40% of its width. */
  private fun coverSize(layout: Layout): Float = minOf(layout.h - 28, layout.w * .4f).coerceAtLeast(40f)

  /** How wide the title and artist can run (dp), per layout. */
  private fun wordsWidth(layout: Layout): Float =
    when (layout.kind) {
      Kind.SMALL -> layout.w - 14 - 10 - 40 - 8
      Kind.WIDE -> layout.w - coverSize(layout) - 28 - 10 - 34
      Kind.TALL -> layout.w - 24
    }.coerceAtLeast(24f)

  /** Sets [text] on an image slot in Daylight's type, and as what a screen reader says. */
  private fun RemoteViews.words(
    context: Context,
    id: Int,
    text: String,
    sp: Float,
    weight: Int,
    color: Int,
    widthDp: Float,
    maxLines: Int = 1,
    center: Boolean = false,
    face: WidgetFaces.Face = WidgetFaces.Face.UI,
  ) {
    val density = context.resources.displayMetrics.density
    setImageViewBitmap(id, WidgetFaces.words(context, text, sp, weight, color, (widthDp * density).toInt(), maxLines, center, face))
    setContentDescription(id, text)
  }

  private fun timelineWidth(layout: Layout): Float =
    when (layout.kind) {
      Kind.SMALL -> layout.w - 24 - 56
      Kind.WIDE -> layout.w - coverSize(layout) - 28 - 10 - 4
      Kind.TALL -> layout.w - 24
    }.coerceAtLeast(24f)

  private fun timeline(context: Context, layout: Layout, snapshot: WidgetSnapshot, ink: WidgetInk): Bitmap =
    WidgetFaces.timeline(layout.px(timelineWidth(layout)), layout.px(14f), layout.density, snapshot.fraction(), ink)

  // ——— Intents ———

  private fun media(context: Context, keyCode: Int): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      keyCode,
      Intent(Intent.ACTION_MEDIA_BUTTON)
        .setComponent(ComponentName(context, MediaButtonReceiver::class.java))
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode)),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  private fun action(context: Context, action: String): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      action.hashCode(),
      Intent(context, WidgetActions::class.java).setAction(action),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  private fun open(context: Context, player: Boolean): PendingIntent =
    PendingIntent.getActivity(
      context,
      if (player) 1 else 0,
      Intent(context, MainActivity::class.java)
        .putExtra(MainActivity.OPEN_PLAYER, player)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  // ——— Now playing ———

  private suspend fun nowPlaying(context: Context, manager: AppWidgetManager, id: Int, snapshot: WidgetSnapshot): RemoteViews {
    val layout = layoutFor(context, manager, id)
    val views = RemoteViews(context.packageName, layout.res)
    val track = snapshot.track
    val radius = radius(context, layout.density)
    val w = layout.px(layout.w)
    val h = layout.px(layout.h)
    views.setInt(R.id.root, "setBackgroundResource", 0)
    if (track == null) {
      // Nothing has played yet: the mark and a way in, nothing invented.
      val ink = WidgetInk.of(ArtworkPalette.Neutral)
      views.setImageViewBitmap(R.id.face, WidgetFaces.small(w, h, radius, layout.density, null, ink))
      views.words(context, R.id.title, context.getString(R.string.widget_open), 15f, 500, ink.ink, wordsWidth(layout))
      views.setViewVisibility(R.id.artist, View.GONE)
      views.setViewVisibility(R.id.play, View.GONE)
      views.setViewVisibility(R.id.deck, View.GONE)
      views.setViewVisibility(R.id.timeline, View.GONE)
      if (layout.kind != Kind.SMALL) views.setViewVisibility(R.id.heart, View.GONE)
      if (layout.kind == Kind.WIDE) views.setViewVisibility(R.id.cover, View.GONE)
      views.setOnClickPendingIntent(R.id.root, open(context, false))
      return views
    }
    // Launchers reapply an update onto the views already there, so whatever the empty state hid
    // has to be shown again explicitly.
    for (view in listOf(R.id.artist, R.id.play, R.id.deck, R.id.timeline)) views.setViewVisibility(view, View.VISIBLE)
    if (layout.kind != Kind.SMALL) views.setViewVisibility(R.id.heart, View.VISIBLE)
    if (layout.kind == Kind.WIDE) views.setViewVisibility(R.id.cover, View.VISIBLE)
    val playing = snapshot.playing
    val ink = palette(context, track.artwork)
    val art = cover(context, track.artwork, if (layout.kind == Kind.WIDE) layout.px(layout.h) else maxOf(w, h))
    val face =
      when (layout.kind) {
        Kind.SMALL -> WidgetFaces.small(w, h, radius, layout.density, art, ink)
        Kind.WIDE -> WidgetFaces.wide(w, h, radius, layout.density, art, ink)
        Kind.TALL -> WidgetFaces.tall(w, h, radius, layout.density, art, ink)
      }
    views.setImageViewBitmap(R.id.face, face)
    val width = wordsWidth(layout)
    when (layout.kind) {
      Kind.SMALL -> {
        views.words(context, R.id.title, track.title, 14f, 500, ink.ink, width)
        views.words(context, R.id.artist, track.artist, 12f, 400, ink.muted, width)
      }
      Kind.WIDE -> {
        views.words(context, R.id.title, track.title, 16f, 500, ink.ink, width, maxLines = 2)
        views.words(context, R.id.artist, track.artist, 13f, 400, ink.muted, width)
      }
      Kind.TALL -> {
        views.words(context, R.id.title, track.title, 16f, 600, ink.ink, width, maxLines = 2, center = true)
        views.words(context, R.id.artist, track.artist, 12f, 400, ink.muted, width, center = true)
      }
    }
    views.setInt(R.id.mark, "setColorFilter", ink.ink)
    views.setImageViewBitmap(R.id.timeline, timeline(context, layout, snapshot, ink))
    views.setContentDescription(R.id.play, context.getString(if (playing) R.string.pause else R.string.play))

    when (layout.kind) {
      Kind.SMALL, Kind.WIDE -> {
        val size = layout.px(if (layout.kind == Kind.SMALL) 40f else 44f).toFloat()
        views.setImageViewBitmap(R.id.play, WidgetFaces.play(size.toInt(), size.toInt(), if (playing) size * .3f else size / 2, playing, ink.glow, ink.onGlow))
        views.setInt(R.id.prev, "setColorFilter", ink.ink)
        views.setInt(R.id.next, "setColorFilter", ink.ink)
      }
      Kind.TALL -> {
        // The player's deck: prev and next weight 1, play 1.18, 6 dp between.
        val unit = (layout.w - 24 - 12) / 3.18f
        val tileW = layout.px(unit)
        val tileH = layout.px(48f)
        val tileRadius = 48 * .3f * layout.density
        views.setImageViewBitmap(R.id.prev, WidgetFaces.tile(tileW, tileH, tileRadius, ink.tone, ink.ink, WidgetFaces.Glyph.PREVIOUS))
        views.setImageViewBitmap(R.id.next, WidgetFaces.tile(tileW, tileH, tileRadius, ink.tone, ink.ink, WidgetFaces.Glyph.NEXT))
        val playH = layout.px(54f)
        views.setImageViewBitmap(R.id.play, WidgetFaces.play(layout.px(unit * 1.18f), playH, playH * if (playing) .32f else .42f, playing, ink.glow, ink.onGlow))
      }
    }

    if (layout.kind == Kind.WIDE) {
      val coverDp = coverSize(layout)
      views.setImageViewBitmap(R.id.cover, WidgetFaces.pane(layout.px(coverDp), 16 * layout.density, layout.density, art, ink))
      if (Build.VERSION.SDK_INT >= 31) {
        views.setViewLayoutWidth(R.id.cover, coverDp, TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutHeight(R.id.cover, coverDp, TypedValue.COMPLEX_UNIT_DIP)
      }
    }
    if (layout.kind != Kind.SMALL) {
      // Likes from Apple's catalogue need a recording first, which only the app can do.
      if (track.provider == com.sh1vvy.daylight.youtube.AppleCatalog.PROVIDER) views.setViewVisibility(R.id.heart, View.INVISIBLE)
      else {
        views.setImageViewResource(R.id.heart, if (snapshot.liked) R.drawable.widget_heart_filled else R.drawable.widget_heart)
        views.setInt(R.id.heart, "setColorFilter", ink.ink)
        views.setContentDescription(R.id.heart, context.getString(if (snapshot.liked) R.string.unlike else R.string.like))
        views.setOnClickPendingIntent(R.id.heart, action(context, WidgetActions.LIKE))
      }
    }

    views.setOnClickPendingIntent(R.id.root, open(context, true))
    views.setOnClickPendingIntent(R.id.play, media(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
    views.setOnClickPendingIntent(R.id.prev, action(context, WidgetActions.PREVIOUS))
    views.setOnClickPendingIntent(R.id.next, action(context, WidgetActions.NEXT))
    return views
  }

  // ——— Sky ———

  /** What you play at this hour, worked out at most once per hour (it reads the whole play log). */
  private var hour: Pair<Int, List<Track>>? = null

  /** Your songs by the artist you play most at this hour, the same pick as Home's first suggestion; empty if there isn't one. */
  suspend fun hourSongs(context: Context): Pair<String, List<Track>>? {
    val app = context.applicationContext as DaylightApp
    val stamp = LocalDateTime.now().let { it.dayOfYear * 24 + it.hour }
    val songs =
      hour?.takeIf { it.first == stamp }?.second
        ?: run {
          withTimeoutOrNull(5_000) { app.experience.state.first { it.ready } } ?: return null
          songsForNow(app.experience.listens(), System.currentTimeMillis(), ZoneId.systemDefault()).also { hour = stamp to it }
        }
    val artist = habitArtist(songs) ?: return null
    return artist to songs.filter { leadArtist(it.artist) == artist }
  }

  private suspend fun sky(context: Context, manager: AppWidgetManager, id: Int, snapshot: WidgetSnapshot): RemoteViews {
    val app = context.applicationContext as DaylightApp
    val (w, h) = sizeOf(context, manager, id)
    val density = context.resources.displayMetrics.density
    val d = minOf(w, h)
    val now = LocalDateTime.now()
    val minute = Sky.minuteOf(LocalTime.now())
    val weather = runCatching { WeatherSource(context, app.library).cached() }.getOrNull()
    val sunrise = weather?.sunrise ?: DaylightSky.sunrise
    val sunset = weather?.sunset ?: DaylightSky.sunset
    val colors = Sky.at(minute, sunrise, sunset)
    val accent = colors.accent.toArgb()
    val onAccent = if (colors.accent.luminance() > .4f) 0xFF10131A.toInt() else 0xFFF6F4F0.toInt()
    val views = RemoteViews(context.packageName, R.layout.widget_sky)
    views.setImageViewBitmap(R.id.face, WidgetFaces.sky((d * density).toInt(), density, minute, sunrise, sunset))
    if (Build.VERSION.SDK_INT >= 31) views.setViewLayoutWidth(R.id.words, d * .74f, TypedValue.COMPLEX_UNIT_DIP)
    val text = colors.text.toArgb()
    val muted = colors.muted.toArgb()
    val width = if (Build.VERSION.SDK_INT >= 31) d * .74f else 136f
    views.setOnClickPendingIntent(R.id.root, open(context, false))
    val playing = snapshot.playing && snapshot.track != null
    val playSize = (36 * density).toInt()
    if (playing) {
      val track = snapshot.track!!
      views.setViewVisibility(R.id.greeting, View.GONE)
      views.setViewVisibility(R.id.title, View.VISIBLE)
      views.setViewVisibility(R.id.line, View.VISIBLE)
      views.setViewVisibility(R.id.play, View.VISIBLE)
      views.words(context, R.id.title, track.title, 15f, 500, text, width, maxLines = 2, center = true)
      views.words(context, R.id.line, track.artist, 11.5f, 400, muted, width, center = true)
      views.setImageViewBitmap(R.id.play, WidgetFaces.play(playSize, playSize, playSize * .3f, true, accent, onAccent))
      views.setContentDescription(R.id.play, context.getString(R.string.pause))
      views.setOnClickPendingIntent(R.id.play, media(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
      views.setOnClickPendingIntent(R.id.root, open(context, true))
      return views
    }
    views.setViewVisibility(R.id.greeting, View.VISIBLE)
    views.setViewVisibility(R.id.title, View.GONE)
    views.setViewVisibility(R.id.line, View.VISIBLE)
    views.setViewVisibility(R.id.play, View.VISIBLE)
    views.words(context, R.id.greeting, homeGreeting(now, app.experience.state.value.profile?.name), 19f, 600, text, width, maxLines = 2, center = true, face = WidgetFaces.Face.ACCENT)
    val habit = hourSongs(context)
    val play = WidgetFaces.play(playSize, playSize, playSize / 2f, false, accent, onAccent)
    when {
      habit != null -> {
        views.words(context, R.id.line, habitLine(DayPart.of(now.hour), habit.first), 11.5f, 400, muted, width, maxLines = 3, center = true)
        views.setImageViewBitmap(R.id.play, play)
        views.setContentDescription(R.id.play, context.getString(R.string.play))
        views.setOnClickPendingIntent(R.id.play, action(context, WidgetActions.PLAY_HOUR))
      }
      snapshot.track != null -> {
        views.words(context, R.id.line, "Pick up where you left off: ${snapshot.track.title}.", 11.5f, 400, muted, width, maxLines = 3, center = true)
        views.setImageViewBitmap(R.id.play, play)
        views.setContentDescription(R.id.play, context.getString(R.string.play))
        views.setOnClickPendingIntent(R.id.play, media(context, KeyEvent.KEYCODE_MEDIA_PLAY))
      }
      else -> {
        views.setViewVisibility(R.id.line, View.GONE)
        views.setViewVisibility(R.id.play, View.GONE)
      }
    }
    return views
  }
}
