// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sh1vvy.daylight.next.data.Conditions
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import com.sh1vvy.daylight.next.design.Sun
import java.time.LocalDateTime
import kotlin.math.sin
import kotlin.random.Random

/** Where the sun is: 0 at sunrise, 1 at sunset; null at night. */
internal fun sunProgress(minute: Float, sunrise: Int, sunset: Int): Float? =
  if (minute < sunrise || minute > sunset) null else (minute - sunrise) / (sunset - sunrise).coerceAtLeast(1)

/** Where the moon is through the night: 0 at sunset, 1 at the next sunrise; null by day. */
internal fun moonProgress(minute: Float, sunrise: Int, sunset: Int): Float? {
  if (minute in sunrise.toFloat()..sunset.toFloat()) return null
  val night = (1440 - sunset + sunrise).coerceAtLeast(1)
  val into = if (minute > sunset) minute - sunset else minute + 1440 - sunset
  return (into / night).coerceIn(0f, 1f)
}

/** The sky's own tint for the hour, under the page: blue by day, amber at the golden hour, plum at dusk, ink-blue at night. */
private fun skyTint(minute: Float, sunrise: Int, sunset: Int): Color {
  val day = Color(0xFF8DB6E6)
  val golden = Color(0xFFF2A65A)
  val dusk = Color(0xFF8A4B7A)
  val night = Color(0xFF1B2452)
  val dawn = Color(0xFFF2A7B8)
  fun blend(a: Color, b: Color, from: Float, to: Float) = lerp(a, b, ((minute - from) / (to - from)).coerceIn(0f, 1f))
  return when {
    minute < sunrise - 60 -> night
    minute < sunrise + 20 -> blend(night, dawn, sunrise - 60f, sunrise + 20f)
    minute < sunrise + 120 -> blend(dawn, day, sunrise + 20f, sunrise + 120f)
    minute < sunset - 90 -> day
    minute < sunset - 20 -> blend(day, golden, sunset - 90f, sunset - 20f)
    minute < sunset + 30 -> blend(golden, dusk, sunset - 20f, sunset + 30f)
    minute < sunset + 110 -> blend(dusk, night, sunset + 30f, sunset + 110f)
    else -> night
  }
}
