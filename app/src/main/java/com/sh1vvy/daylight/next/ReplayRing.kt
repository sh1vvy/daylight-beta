// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import com.sh1vvy.daylight.next.design.LocalPageShown
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Replay's mark: a ring of soft blobs melting into each other and pulling apart, looping about once
 * a second, in a single colour ([tint]: the page's ink) beside the word "Replay". It plays from
 * res/raw/replay_ring.webp (an animated WebP with a clear background) and pauses when out of sight,
 * with reduced motion, or with [animate] off. Android 8 shows its first frame, still.
 *
 * Every ring on screen draws the same loop (decoded once, off the main thread, and kept), so the one
 * that flies into Replay is the same frame as the one it left, and a page that shows it never waits.
 *
 * The loop is drawn by tools/replay_ring.py.
 */
@Composable
internal fun ReplayRing(modifier: Modifier, tint: Color, animate: Boolean = true) {
  val context = LocalContext.current
  val reduced = LocalReducedMotion.current
  val shown = LocalPageShown.current
  val loop by produceState(RingLoop.drawable) { value = RingLoop.load(context) }
  val playing = animate && !reduced && shown
  DisposableEffect(loop, playing) {
    if (playing) RingLoop.play() else Unit
    onDispose { if (playing) RingLoop.pause() }
  }
  // The loop is shared and drawn on the render thread with its own bounds, so each ring scales its
  // canvas to it rather than resizing it, and tints in a layer of its own.
  Canvas(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
    RingLoop.frame.intValue
    val d = loop ?: return@Canvas
    val w = d.intrinsicWidth.takeIf { it > 0 } ?: 288
    val h = d.intrinsicHeight.takeIf { it > 0 } ?: 288
    drawIntoCanvas {
      val c = it.nativeCanvas
      c.save()
      c.scale(size.width / w, size.height / h)
      d.draw(c)
      c.restore()
    }
    drawRect(tint, blendMode = BlendMode.SrcIn)
  }
}

/** The one decoded loop, playing while any ring that wants it to is on screen. */
private object RingLoop {
  var drawable: Drawable? = null
    private set
  /** Bumped on every new frame, so each ring's canvas redraws. */
  val frame = mutableIntStateOf(0)
  private var players = 0

  suspend fun load(context: android.content.Context): Drawable? {
    drawable?.let { return it }
    val decoded =
      withContext(Dispatchers.IO) {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28)
              android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(context.applicationContext.resources, R.raw.replay_ring))
            else android.graphics.drawable.BitmapDrawable(context.resources, android.graphics.BitmapFactory.decodeResource(context.resources, R.raw.replay_ring))
          }
          .getOrNull()
      }
    if (drawable == null && decoded != null) {
      decoded.callback =
        object : Drawable.Callback {
          override fun invalidateDrawable(who: Drawable) {
            frame.intValue++
          }

          override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {}

          override fun unscheduleDrawable(who: Drawable, what: Runnable) {}
        }
      decoded.setBounds(0, 0, decoded.intrinsicWidth.coerceAtLeast(1), decoded.intrinsicHeight.coerceAtLeast(1))
      drawable = decoded
      if (players > 0) start(true)
    }
    return drawable
  }

  fun play() {
    if (players++ == 0) start(true)
  }

  fun pause() {
    if (--players <= 0) {
      players = 0
      start(false)
    }
  }

  private fun start(on: Boolean) {
    if (android.os.Build.VERSION.SDK_INT >= 28) (drawable as? android.graphics.drawable.AnimatedImageDrawable)?.let { if (on) it.start() else it.stop() }
  }
}
