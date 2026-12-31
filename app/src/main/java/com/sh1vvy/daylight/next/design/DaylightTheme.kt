// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.animation.ValueAnimator
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

object Space {
  val page = 20.dp
  val small = 8.dp
  val gap = 12.dp
  val section = 28.dp
}

object Shape {
  val artwork = RoundedCornerShape(12.dp)
  val row = RoundedCornerShape(16.dp)
  val card = RoundedCornerShape(28.dp)
}

/** Themes are named for the day. Stored by [key]. */
enum class DaylightMode(val key: String, val title: String) {
  NIGHT("night", "Night"),
  DAY("day", "Day"),
  DAWN("dawn", "Dawn"),
  /** Follows the time of day (see Sky). */
  DAYLIGHT("daylight", "Daylight"),
  /**
   * A private build's own theme (see Keepsake). Only exists where that build carries one; a build
   * with several stores each under its own key ([KeepsakeTheme.key]), all of them this mode.
   */
  KEEPSAKE("keepsake", "Keepsake");

  companion object {
    /** Accepts the 0.0.x keys ("dark", "light", "pink") so saved settings carry over. */
    fun of(key: String?): DaylightMode =
      when (key) {
        "day",
        "light" -> DAY
        "dawn",
        "pink" -> DAWN
        "daylight" -> DAYLIGHT
        else ->
          when {
            keepsakeFor(key) != null -> KEEPSAKE
            key?.startsWith("keepsake") == true -> DAYLIGHT
            else -> NIGHT
          }
      }

    /** [key] as it should be stored: a keepsake keeps its own key, the rest go through [of]. */
    fun stored(key: String?): String = keepsakeFor(key)?.key ?: of(key).key
  }
}

/** The single brand colour: mark, focus, one primary action per screen. */
val Sun = Color(0xFFFFB45B)
val OnSun = Color(0xFF2A1708)

/** Sun as words on a light page: the same amber, deep enough to read (Sun itself is for marks and fills). */
val SunInk = Color(0xFFA9561A)

/** The Sun colour for small text on the current page. */
val DaylightColors.sunText: Color
  get() = if (accent != Sun) (if (dark) accent else lerpInk(accent)) else if (dark) Sun else SunInk

/** The accent deepened enough to read as small text on a light page. */
private fun lerpInk(accent: Color): Color = androidx.compose.ui.graphics.lerp(accent, Color(0xFF0B1220), .25f)

@Immutable
data class DaylightColors(
  val mode: DaylightMode,
  val background: Color,
  val surface: Color,
  val surfaceHigh: Color,
  val text: Color,
  val muted: Color,
  /** The floating dock's own surface: lifted off the page in every theme. */
  val dock: Color,
  /**
   * The one accent for actions and progress: Sun in the fixed themes; under the Daylight theme,
   * a colour taken from the sky itself (sky blue by day, coral at the ends of the day, pale
   * moonlight at night), so it moves with the hour.
   */
  val accent: Color = Sun,
) {
  /** Ink on top of [accent]. */
  val onAccent: Color
    get() = if (accent.luminance() > .45f) Color(0xFF14110F) else Color.White

  val dark: Boolean
    // A keepsake may go dark with the hour: dark is then its ground, not its mode.
    get() = mode == DaylightMode.NIGHT || (mode == DaylightMode.KEEPSAKE && background.luminance() < .2f)

  companion object {
    val Night =
      DaylightColors(
        DaylightMode.NIGHT,
        background = Color(0xFF000000),
        surface = Color(0xFF161417),
        surfaceHigh = Color(0xFF26232A),
        text = Color(0xFFF4EFEA),
        muted = Color(0xFFA39C99),
        dock = Color(0xFF1C1A1E),
      )
    val Day =
      DaylightColors(
        DaylightMode.DAY,
        background = Color(0xFFF5F0E8),
        surface = Color(0xFFEAE3D8),
        surfaceHigh = Color(0xFFDCD3C6),
        text = Color(0xFF1A1614),
        muted = Color(0xFF5E5650),
        dock = Color(0xFFFFFFFF),
      )
    val Dawn =
      DaylightColors(
        DaylightMode.DAWN,
        background = Color(0xFFF8E6EB),
        surface = Color(0xFFF0D3DC),
        surfaceHigh = Color(0xFFE6BCC9),
        text = Color(0xFF2A1720),
        muted = Color(0xFF6E4A58),
        dock = Color(0xFFFFF5F7),
      )

    fun of(mode: DaylightMode) =
      when (mode) {
        DaylightMode.NIGHT -> Night
        DaylightMode.DAY -> Day
        DaylightMode.DAWN -> Dawn
        DaylightMode.DAYLIGHT -> Day
        DaylightMode.KEEPSAKE -> keepsakeThemes.firstOrNull()?.colors ?: Day
      }
  }
}

val LocalDaylightColors = staticCompositionLocalOf { DaylightColors.Night }

/**
 * True under the Daylight theme, where the living sky is the backdrop and pages leave it showing
 * (and under a keepsake, whose own backdrop takes the sky's place).
 */
val LocalUnderSky = staticCompositionLocalOf { false }

private fun DaylightColors.material(): ColorScheme {
  val base = if (dark) darkColorScheme() else lightColorScheme()
  return base.copy(
    primary = Sun,
    onPrimary = OnSun,
    primaryContainer = surfaceHigh,
    onPrimaryContainer = text,
    secondary = muted,
    onSecondary = background,
    secondaryContainer = surfaceHigh,
    onSecondaryContainer = text,
    background = background,
    onBackground = text,
    surface = background,
    onSurface = text,
    surfaceVariant = surface,
    onSurfaceVariant = muted,
    surfaceContainerLowest = background,
    surfaceContainerLow = surface,
    surfaceContainer = surface,
    surfaceContainerHigh = surfaceHigh,
    surfaceContainerHighest = surfaceHigh,
    outline = muted,
    outlineVariant = surfaceHigh,
  )
}

@Composable
fun DaylightTheme(mode: String, content: @Composable () -> Unit) {
  val reduced = remember { !ValueAnimator.areAnimatorsEnabled() }
  val chosen = DaylightMode.of(mode)
  val keepsake = if (chosen == DaylightMode.KEEPSAKE) keepsakeFor(mode) else null
  val colors = if (chosen == DaylightMode.DAYLIGHT) rememberSkyColors(reduced) else keepsake?.colorsNow() ?: DaylightColors.of(chosen)
  // The bar icons follow a keepsake that goes dark with the hour, as they follow the sky.
  if (keepsake != null) androidx.compose.runtime.SideEffect { DaylightSky.light = !colors.dark }
  val scheme = remember(colors) { colors.material() }
  val density = androidx.compose.ui.platform.LocalDensity.current
  // A keepsake with its own lettering sets the whole app in it: set before anything below is
  // composed, so the first frame already reads in it.
  val lettering = keepsake?.font?.takeIf { Keepsake.ownType.value }
  if (keepsakeLettering.value !== lettering) keepsakeLettering.value = lettering
  // A keepsake's face sets wider than Figtree (HYWenHei by ~15%): its text is scaled to match.
  val outer = androidx.compose.ui.platform.LocalDensity.current
  val lettered = remember(outer, lettering) {
    if (lettering == null) outer else androidx.compose.ui.unit.Density(outer.density, outer.fontScale * (keepsake?.fontScale ?: 1f))
  }
  MaterialTheme(colorScheme = scheme, typography = DaylightTypography) {
    @OptIn(ExperimentalMaterial3Api::class)
    CompositionLocalProvider(
      LocalDaylightColors provides colors,
      LocalUnderSky provides (chosen == DaylightMode.DAYLIGHT || chosen == DaylightMode.KEEPSAKE),
      LocalKeepsake provides keepsake,
      androidx.compose.ui.platform.LocalDensity provides lettered,
      LocalReducedMotion provides reduced,
      LocalContentColor provides colors.text,
      LocalIndication provides QuietPress,
      LocalRippleConfiguration provides null,
      // Apple-style rubber-band bounce at scroll edges (the platform stretch with reduced motion).
      androidx.compose.foundation.LocalOverscrollFactory provides
        if (reduced) androidx.compose.foundation.LocalOverscrollFactory.current
        else remember(density) { BounceOverscrollFactory(density) },
      content = content,
    )
  }
}

@Composable
fun Modifier.atmosphere(): Modifier {
  val c = LocalDaylightColors.current
  if (c.dark) return background(c.background)
  return background(Brush.verticalGradient(listOf(c.background, c.surface, c.background)))
}
