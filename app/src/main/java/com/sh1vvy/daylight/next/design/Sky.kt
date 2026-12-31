// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalTime
import kotlinx.coroutines.delay

/** One moment of the sky: its colour at the top of the screen, in the middle, and at the horizon. */
@Immutable
data class SkyGradient(val top: Color, val middle: Color, val horizon: Color, val sun: Color, val night: Float)

/**
 * The Daylight theme: the whole app sits under the sky as it is now. Deep navy at night, a blue
 * hour before dawn, pink and peach at sunrise, a clear saturated blue through the day, amber at the
 * golden hour, red and orange at sunset, plum at dusk, and back to night. Each keyframe is a
 * three-stop gradient at a minute of the day, placed around the real sunrise and sunset when the
 * weather has told us them; between keyframes every colour is mixed continuously.
 */
internal object Sky {
  private fun frame(top: Long, middle: Long, horizon: Long, sun: Long, night: Float) =
    SkyGradient(Color(top), Color(middle), Color(horizon), Color(sun), night)

  // Graded from the reference: bright blue overhead fading to a white haze by day; the whole sky
  // coral at dawn and red-orange at sunset, pale toward the bottom; deep navy at night.
  private val Night = frame(0xFF060A16, 0xFF0D1427, 0xFF10141F, 0xFFEDEBE4, 1f)
  private val BlueHour = frame(0xFF1A2246, 0xFF5A4A70, 0xFFC08883, 0xFFFFC9A8, .7f)
  private val Sunrise = frame(0xFFC5545C, 0xFFE8875A, 0xFFF4D6CA, 0xFFFFD69A, .05f)
  private val Day = frame(0xFF3A84E6, 0xFF8DBDF2, 0xFFF4F8FC, 0xFFFFFBEA, 0f)
  private val Golden = frame(0xFF5D8FD8, 0xFFE6B27E, 0xFFF6E3D1, 0xFFFFDDA0, 0f)
  private val Sunset = frame(0xFFB4402E, 0xFFE8773F, 0xFFF2D4C8, 0xFFFFC27A, .1f)
  private val Dusk = frame(0xFF1D2142, 0xFF5B3E5E, 0xFF9C5F6E, 0xFFFFB79A, .6f)

  private fun keyframes(sunrise: Int, sunset: Int): List<Pair<Int, SkyGradient>> {
    val rise = sunrise.coerceIn(3 * 60, 9 * 60)
    val set = sunset.coerceIn(15 * 60, 22 * 60)
    return listOf(
      0 to Night,
      rise - 100 to Night,
      rise - 50 to BlueHour,
      rise + 25 to Sunrise,
      rise + 120 to Day,
      set - 110 to Day,
      set - 45 to Golden,
      set + 5 to Sunset,
      set + 50 to Dusk,
      set + 125 to Night,
      24 * 60 to Night,
    )
  }

  fun minuteOf(time: LocalTime): Float = time.hour * 60f + time.minute + time.second / 60f

  /** The sky's gradient at [minute] (any value; it wraps round the day). */
  fun gradientAt(minute: Float, sunrise: Int = DaylightSky.sunrise, sunset: Int = DaylightSky.sunset): SkyGradient {
    val keyframes = keyframes(sunrise, sunset)
    val m = ((minute % 1440f) + 1440f) % 1440f
    val i = keyframes.indexOfLast { it.first <= m }.coerceIn(0, keyframes.size - 2)
    val (fromMinute, from) = keyframes[i]
    val (toMinute, to) = keyframes[i + 1]
    val raw = ((m - fromMinute) / (toMinute - fromMinute).coerceAtLeast(1)).coerceIn(0f, 1f)
    // Each change eases in and out, like light, rather than moving at one rate.
    val t = raw * raw * (3f - 2f * raw)
    return SkyGradient(
      lerp(from.top, to.top, t),
      lerp(from.middle, to.middle, t),
      lerp(from.horizon, to.horizon, t),
      lerp(from.sun, to.sun, t),
      from.night + (to.night - from.night) * t,
    )
  }

  /**
   * The sky's own accent. By day, the deep blue overhead; toward sunrise and sunset, the warm
   * middle of the sky; at night, a pale moonlit tone that reads on the dark.
   */
  fun accentOf(sky: SkyGradient): Color {
    val day = lerp(sky.top, sky.middle, .2f)
    val warmth = (sky.middle.red - sky.middle.blue).coerceIn(0f, .5f) * 2f
    val lit = lerp(day, lerp(sky.middle, sky.top, .25f), warmth)
    val moonlight = lerp(sky.middle, Color(0xFFDDE6FF), .7f)
    return lerp(lit, moonlight, ((sky.night - .35f) / .4f).coerceIn(0f, 1f))
  }

  private val DarkInk = Color(0xFF10131A)
  private val LightInk = Color(0xFFF6F4F0)

  /**
   * The app's colours under the sky at [minute]. Words sit over the middle of the sky, so the ink
   * is whichever of dark and light reads better there.
   */
  fun at(minute: Float, sunrise: Int = DaylightSky.sunrise, sunset: Int = DaylightSky.sunset): DaylightColors {
    val sky = gradientAt(minute, sunrise, sunset)
    val ground = sky.middle
    // Dark and light ink read equally well on a background of luminance ~0.18; above it, dark.
    val light = ground.luminance() > .18f
    val ink = if (light) DarkInk else LightInk
    // Surfaces are solid, the sky's own colour drawn toward the ink (the way artist pages build
    // theirs), never frosted glass: that is someone else's look.
    return DaylightColors(
      if (light) DaylightMode.DAY else DaylightMode.NIGHT,
      background = ground,
      surface = lerp(ground, ink, if (light) .08f else .1f),
      surfaceHigh = lerp(ground, ink, if (light) .15f else .18f),
      text = ink,
      muted = lerp(ground, ink, .68f),
      dock = if (light) lerp(sky.horizon, Color.White, .55f) else lerp(sky.top, ink, .1f),
      accent = accentOf(sky),
    )
  }
}

private const val SKY_PREFS = "daylight-sky"
private const val SKY_MINUTE = "shown-minute"

/**
 * The sky as it should look now, arriving gently. The minute shown last is remembered; when the
 * app opens or comes back to the front, the sky travels forward from there to the real time,
 * taking longer the further it has to go (a few seconds across a whole afternoon), never jumping.
 * While the app is open it follows the clock minute by minute.
 */
/** The sky already shows [minute] (the first open's day ends there): the theme carries on from it rather than gliding again. */
internal fun keepSkyMinute(context: Context, minute: Float) =
  context.applicationContext.getSharedPreferences(SKY_PREFS, Context.MODE_PRIVATE).edit().putFloat(SKY_MINUTE, ((minute % 1440f) + 1440f) % 1440f).apply()

@Composable
internal fun rememberSkyColors(reduced: Boolean): DaylightColors {
  val context = LocalContext.current
  val prefs = remember(context) { context.applicationContext.getSharedPreferences(SKY_PREFS, Context.MODE_PRIVATE) }
  val shown = remember { Animatable(prefs.getFloat(SKY_MINUTE, Sky.minuteOf(LocalTime.now()))) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, reduced) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        val now = Sky.minuteOf(LocalTime.now())
        val from = ((shown.value % 1440f) + 1440f) % 1440f
        // Always forward through the day, the way time went while the app was closed.
        val ahead = ((now - from) % 1440f + 1440f) % 1440f
        if (ahead > .01f && ahead < 1439.5f) {
          shown.snapTo(from)
          // A step of the clock (half a minute) is too small to see, so it lands at once: gliding
          // it would recompose the whole themed app every frame for over a second, twice a minute.
          if (reduced || ahead < 2f) shown.snapTo(from + ahead)
          else {
            // About 1.6 s plus a little per hour crossed, up to 6 s: unhurried, never abrupt.
            val duration = (1600 + ahead / 60f * 600).toInt().coerceAtMost(6000)
            shown.animateTo(from + ahead, tween(duration, easing = CubicBezierEasing(.45f, 0f, .25f, 1f)))
          }
          shown.snapTo(shown.value % 1440f)
          prefs.edit().putFloat(SKY_MINUTE, shown.value).apply()
        }
        delay(30_000)
      }
    }
  }
  val minute = DaylightSky.pinnedMinute ?: shown.value
  SideEffect { DaylightSky.shown = minute }
  val sky = Sky.at(minute)
  // Where the page crosses between light and dark, the ink fades over rather than flipping.
  val text by animateColorAsState(sky.text, tween(if (reduced) 0 else 900), label = "sky-text")
  val muted by animateColorAsState(sky.muted, tween(if (reduced) 0 else 900), label = "sky-muted")
  val colors = sky.copy(text = text, muted = muted)
  val light = !colors.dark
  SideEffect { DaylightSky.light = light }
  return colors
}

/** Whether the Daylight theme is currently light, for the status and navigation bar icons. */
object DaylightSky {
  var light by mutableStateOf(true)

  /** Today's sunrise and sunset where you are (minutes of the day), from the weather; a typical day's until then. */
  var sunrise by mutableStateOf(6 * 60 + 15)
  var sunset by mutableStateOf(18 * 60 + 10)

  /** The minute of the day the theme is showing (it glides to the real time; see [rememberSkyColors]). */
  var shown by mutableFloatStateOf(Sky.minuteOf(LocalTime.now()))

  /**
   * The surfaces rain and snow land on, in window coordinates: the mini-player [0] and the dock
   * [1], each a capsule. Written as they're laid out, read by the sky's own thread.
   */
  val ledges = java.util.concurrent.atomic.AtomicReferenceArray<androidx.compose.ui.geometry.Rect?>(2)

  /** When anything last scrolled (uptime ms): the painted sky holds still while you scroll. */
  @Volatile var lastScroll = 0L

  /** The weather drawn in the sky, when you've allowed it. */
  var conditions by mutableStateOf<com.sh1vvy.daylight.next.data.Conditions?>(null)

  /** Debug and preview builds: the weather is held by hand, and fresh readings leave it alone. */
  var pinned = false

  /** Debug and preview builds: the minute held by hand, or null to follow the clock. */
  var pinnedMinute by mutableStateOf<Float?>(null)
}
