// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sh1vvy.daylight.next.data.Conditions
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import com.sh1vvy.daylight.next.design.Sky
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private class Mote(val x: Float, val y: Float, val speed: Float, val size: Float)

/**
 * The Daylight theme's backdrop: the sky itself, behind every screen. The hour's gradient from
 * top to horizon; the sun as a large soft bloom crossing from sunrise to sunset (amber near the
 * horizon, pale at noon), the moon by night; stars on clear nights; and, with the weather allowed,
 * clouds that drift and change, rain, snow, fog or a storm's lightning. It follows the theme's own
 * minute, so it glides with it, and it moves only while the app is in front.
 *
 * It's drawn by [SkyRenderer] on its own thread into a surface behind the app; if the phone
 * can't give it one, it's painted here instead.
 */
@Composable
internal fun SkyBackdrop(modifier: Modifier = Modifier, hidden: () -> Boolean = { false }) {
  var painted by remember { mutableStateOf(false) }
  if (painted) return PaintedSky(modifier, hidden)
  val context = androidx.compose.ui.platform.LocalContext.current
  val reduced = LocalReducedMotion.current
  val renderer = remember { SkyRenderer(context) { painted = true } }
  DisposableEffect(renderer) { onDispose { renderer.release() } }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(renderer, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      renderer.resumed = true
      try {
        awaitCancellation()
      } finally {
        renderer.resumed = false
      }
    }
  }
  LaunchedEffect(renderer, reduced) {
    snapshotFlow { SkyInput(DaylightSky.shown, DaylightSky.sunrise, DaylightSky.sunset, DaylightSky.conditions, reduced, !hidden()) }
      .collect { renderer.input = it }
  }
  androidx.compose.ui.viewinterop.AndroidView(
    factory = {
      android.view.SurfaceView(it).apply {
        holder.addCallback(renderer)
        addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
          val at = IntArray(2)
          v.getLocationInWindow(at)
          renderer.origin = floatArrayOf(at[0].toFloat(), at[1].toFloat())
          if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
            holder.setFixedSize(((right - left) * SkyRenderer.BUFFER_SCALE).toInt().coerceAtLeast(1), ((bottom - top) * SkyRenderer.BUFFER_SCALE).toInt().coerceAtLeast(1))
        }
      }
    },
    modifier,
  )
}

/** The sky painted with Compose, for a phone that can't give the sky its own surface. */
@Composable
private fun PaintedSky(modifier: Modifier, hidden: () -> Boolean) {
  val reduced = LocalReducedMotion.current
  val time = remember { mutableFloatStateOf(0f) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, reduced) {
    if (reduced) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      val start = withFrameNanos { it }
      // Clouds drift a few pixels a second, so 12 steps a second is already smooth. While anything
      // scrolls (and for a moment after), the sky holds still so every frame goes to the scroll;
      // it picks up from where it was, so nothing jumps.
      var last = 0f
      var paused = 0f
      var pausedAt = -1f
      var lastNow = 0f
      while (true) {
        // Covered by an opaque page, the sky asks for no frames at all; it holds still meanwhile,
        // as it does for a scroll, and goes on from there once it shows again.
        if (hidden()) {
          if (pausedAt < 0f) pausedAt = lastNow
          snapshotFlow { hidden() }.first { !it }
        }
        var wasScrolling = false
        withFrameNanos {
          val now = (it - start) / 1_000_000_000f
          lastNow = now
          val scrolling = android.os.SystemClock.uptimeMillis() - DaylightSky.lastScroll < 350
          wasScrolling = scrolling
          if (scrolling) {
            if (pausedAt < 0f) pausedAt = now
          } else {
            if (pausedAt >= 0f) {
              paused += now - pausedAt
              pausedAt = -1f
            }
            val sky = now - paused
            if (sky - last >= 1f / 12f) {
              time.floatValue = sky
              last = sky
            }
          }
        }
        // Between steps, sleep instead of waking every vsync; wake just before the next one is due.
        if (!wasScrolling) delay(((1f / 12f - (lastNow - paused - last)) * 1000f).toLong().coerceIn(0L, 80L) - 4L)
      }
    }
  }
  val stars = remember { Random(7).let { r -> List(70) { Mote(r.nextFloat(), r.nextFloat() * .7f, .5f + r.nextFloat() * 1.4f, .5f + r.nextFloat() * 1.1f) } } }
  val clouds = remember { Random(5).let { r -> List(7) { Mote(r.nextFloat(), .05f + r.nextFloat() * .55f, .004f + r.nextFloat() * .007f, .8f + r.nextFloat() * .9f) } } }
  Canvas(modifier) {
    val t = time.floatValue
    val minute = DaylightSky.shown
    val sunrise = DaylightSky.sunrise
    val sunset = DaylightSky.sunset
    val conditions = DaylightSky.conditions
    val sky = Sky.gradientAt(minute, sunrise, sunset)
    val overcast = conditions != null && conditions != Conditions.CLEAR && conditions != Conditions.PARTLY
    // A grey day mutes the sky toward slate; the light is still the hour's.
    val grey = if (overcast) .45f else 0f
    val slate = lerp(Color(0xFF8C93A0), Color(0xFF2A2F3A), sky.night)
    val top = lerp(sky.top, slate, grey)
    val middle = lerp(sky.middle, slate, grey)
    val horizon = lerp(sky.horizon, slate, grey * .7f)
    val w = size.width
    val h = size.height
    val m = ((minute % 1440f) + 1440f) % 1440f
    run {
      drawRect(Brush.verticalGradient(0f to top, .5f to middle, 1f to horizon))

      // Stars, on clear nights, each breathing at its own pace.
      if (sky.night > .3f && !overcast)
        stars.forEach { s ->
          val twinkle = .3f + .5f * (.5f + .5f * sin(t * s.speed + s.x * 40f))
          drawCircle(Color.White.copy(alpha = twinkle * (sky.night - .3f) / .7f), s.size * density, Offset(s.x * w, s.y * h))
        }

      // The sun crosses the upper sky; near the horizon it is lower, larger and warmer.
        val dim = if (overcast) .45f else 1f
      sunProgress(m, sunrise, sunset)?.let { p ->
        val height = sin(PI.toFloat() * p)
        val at = Offset(w * (.1f + .8f * p), h * (.66f - .46f * height))
        val bloom = (190f - 40f * height) * density
        val core = (62f - 12f * height) * density
        drawCircle(Brush.radialGradient(0f to sky.sun.copy(alpha = .55f * dim), .5f to sky.sun.copy(alpha = .16f * dim), 1f to Color.Transparent, center = at, radius = bloom), bloom, at)
        drawCircle(Brush.radialGradient(0f to sky.sun.copy(alpha = .95f * dim), .55f to sky.sun.copy(alpha = .85f * dim), 1f to sky.sun.copy(alpha = 0f), center = at, radius = core), core, at)
      }
      moonProgress(m, sunrise, sunset)?.let { p ->
        val at = Offset(w * (.15f + .7f * p), h * (.42f - .26f * sin(PI.toFloat() * p)))
        val moon = Color(0xFFEDEBE4)
        drawCircle(Brush.radialGradient(0f to moon.copy(alpha = .22f * dim), 1f to Color.Transparent, center = at, radius = 110f * density), 110f * density, at)
        drawCircle(Brush.radialGradient(0f to moon.copy(alpha = .92f * dim), .7f to moon.copy(alpha = .85f * dim), 1f to moon.copy(alpha = 0f), center = at, radius = 26f * density), 26f * density, at)
      }

      // Clouds: soft, painterly masses that drift slowly across, more of them the greyer the day.
      val cloudCount =
        when (conditions) {
          null, Conditions.CLEAR -> 0
          Conditions.PARTLY -> 3
          Conditions.FOG -> 2
          else -> 7
        }
      val cloud = lerp(Color.White, Color(0xFFB9C2D0), sky.night * .6f).copy(alpha = if (sky.night > .5f) .07f else .3f)
      clouds.take(cloudCount).forEach { c ->
        val x = ((c.x + t * c.speed) % 1.4f - .2f) * w
        painterlyCloud(Offset(x, c.y * h), 110f * density * c.size, cloud)
      }

    }
    drawWeather(conditions, t, sky.night)
  }
}

/** One cloud: several soft, overlapping puffs, wider than tall, feathered to nothing. */
private fun DrawScope.painterlyCloud(at: Offset, r: Float, colour: Color) {
  listOf(
      Offset(0f, 0f) to 1f,
      Offset(-1.1f, .25f) to .75f,
      Offset(1.15f, .2f) to .8f,
      Offset(.45f, -.45f) to .85f,
      Offset(-.5f, -.3f) to .7f,
      Offset(2f, .35f) to .55f,
    )
    .forEach { (o, k) ->
      val centre = at + Offset(o.x * r, o.y * r * .7f)
      val radius = r * k
      drawCircle(
        Brush.radialGradient(0f to colour, .55f to colour.copy(alpha = colour.alpha * .55f), 1f to Color.Transparent, center = centre, radius = radius),
        radius,
        centre,
      )
    }
}

/** Tonight's moon: 0 new, 0.5 full, from the mean synodic month since a known new moon. */
internal fun moonPhase(now: Long = System.currentTimeMillis()): Float {
  val knownNew = 947_182_440_000L // 2000-01-06 18:14 UTC
  val days = (now - knownNew) / 86_400_000.0
  return ((days / 29.530588853) % 1.0).toFloat()
}

/** Rain, snow, fog and a storm's far flashes, over the sky, sharp. */
private fun DrawScope.drawWeather(conditions: Conditions?, t: Float, night: Float) {
  val w = size.width
  val h = size.height
  val drops = Drops
  when (conditions) {
    Conditions.DRIZZLE, Conditions.RAIN, Conditions.STORM -> {
      val count = if (conditions == Conditions.DRIZZLE) 55 else if (conditions == Conditions.RAIN) 110 else 160
      val length = (if (conditions == Conditions.DRIZZLE) 10f else 18f) * density
      val drop = lerp(Color.White, Color(0xFFDCE6F2), .5f).copy(alpha = if (night > .5f) .22f else .45f)
      drops.take(count).forEach { d ->
        val fall = (d.y + t * d.speed * .8f) % 1f
        val y = fall * (h + length) - length
        val x = d.x * w - fall * 30f * density
        drawLine(drop, Offset(x, y), Offset(x - 4f * density, y + length), 1.4f * density * d.size, StrokeCap.Round)
      }
      if (conditions == Conditions.STORM) {
        val cycle = t % 7.3f
        if (cycle < .12f || cycle in .22f..0.3f) drawRect(Color.White.copy(alpha = .14f))
      }
    }
    Conditions.SNOW ->
      drops.take(90).forEach { d ->
        val fall = (d.y + t * d.speed * .12f) % 1f
        val x = d.x * w + sin(t * d.speed + d.y * 6f) * 12f * density
        drawCircle(Color.White.copy(alpha = .8f), (1.6f + d.size * 1.6f) * density, Offset(x, fall * h))
      }
    Conditions.FOG ->
      repeat(4) { i ->
        val y = h * (.25f + i * .17f)
        val shift = sin(t * .12f + i) * w * .1f
        drawRect(
          Brush.horizontalGradient(0f to Color.Transparent, .5f to Color.White.copy(alpha = .14f), 1f to Color.Transparent, startX = -w * .2f + shift, endX = w * 1.2f + shift),
          topLeft = Offset(0f, y),
          size = Size(w, h * .14f),
        )
      }
    else -> Unit
  }
}

private val Drops = Random(11).let { r -> List(160) { Mote(r.nextFloat(), r.nextFloat(), .75f + r.nextFloat() * .6f, .7f + r.nextFloat() * .6f) } }

/** Where the sun and moon are, and how the moon is lit, in a canvas of [w] × [h] (px per dp: [dp]). */
internal class SkyPlace(
  val horizon: Float,
  val arc: Float,
  val sunX: Float,
  val sunY: Float,
  val sunAlt: Float,
  val sunRadius: Float,
  val moonX: Float,
  val moonY: Float,
  val moonRadius: Float,
  val moonStrength: Float,
  val phase: Float,
  val lightX: Float,
  val lightY: Float,
)

internal fun skyPlace(w: Float, h: Float, dp: Float, minute: Float, sunrise: Int, sunset: Int, sky: com.sh1vvy.daylight.next.design.SkyGradient, overcast: Boolean): SkyPlace {
  // Sun and moon rise out of the haze low on the screen and sink back into it.
  val horizon = h * .66f
  val arc = horizon - h * .12f
  // The sun's arc, sunrise to sunset, carrying on below the horizon at both ends so it truly sets.
  val day = (sunset - sunrise).coerceAtLeast(60).toFloat()
  val sunP = (minute - sunrise) / day
  val sunAlt = sin(PI.toFloat() * sunP.coerceIn(-.15f, 1.15f))
  val sunX = w * (.08f + .84f * sunP)
  val sunY = horizon - sunAlt * arc
  // The moon keeps its own hours: tonight's rise and set follow from its phase (new moon with the
  // sun, first quarter high at dusk, full moon all night). Only once the light has gone.
  val phase = moonPhase()
  val transit = (720f + phase * 1440f) % 1440f
  val moonP = (((minute - (transit - 360f)) % 1440f) + 1440f) % 1440f / 720f
  val moonAlt = if (moonP <= 1.15f) sin(PI.toFloat() * moonP.coerceIn(-.15f, 1.15f)) else -1f
  val moonX = w * (.08f + .84f * moonP)
  val moonY = horizon - moonAlt * arc * .9f
  val moonUp = ((moonAlt + .08f) / .14f).coerceIn(0f, 1f)
  val dark = ((sky.night - .3f) / .4f).coerceIn(0f, 1f)
  // Lit mostly from the side the sun is on (below the horizon it's far off to the side).
  val dx = sunX - moonX
  val dy = (sunY - moonY) * .3f
  val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
  return SkyPlace(
    horizon, arc, sunX, sunY, sunAlt, (30f + 14f * (1f - sunAlt.coerceIn(0f, 1f))) * dp,
    moonX, moonY, 30f * dp, moonUp * dark * (if (overcast) .4f else 1f) * (if (moonY > horizon) 0f else 1f),
    phase, dx / len, dy / len,
  )
}
