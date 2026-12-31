// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap

/**
 * A theme made for one person, compiled only into their own build (`-Pkeepsake`, which adds
 * app/keepsake). A build may carry several ([keepsakeThemes], in the order they're found); public
 * builds have none, nothing below shows, and a stored keepsake key falls back to the Daylight theme.
 *
 * It sits where the Daylight theme's sky would: its [Backdrop] behind every screen, pages left
 * showing it. The rest are small touches Home and Settings ask for when it's the theme in use.
 */
interface KeepsakeTheme {
  /** The theme setting's value while it's in use. The first keepsake keeps the original key. */
  val key: String
    get() = DaylightMode.KEEPSAKE.key

  /** Its name on the theme tile. */
  val title: String
  val colors: DaylightColors

  /** Its colours right now: [colors], unless it changes with the hour (a night version, say). */
  @Composable fun colorsNow(): DaylightColors = colors
  /** The colour at the foot of [Backdrop], where the page fades under the dock. */
  val horizon: Color

  /** [horizon] right now, for a keepsake that changes with the hour. */
  @Composable fun horizonNow(): Color = horizon
  /** The play glyph's colour on [PlayFace]. */
  val playGlyph: Color

  /**
   * Its own lettering, set in place of the app's type while it's in use (and [Keepsake.ownType] is
   * on), or null to keep the app's.
   */
  val font: androidx.compose.ui.text.font.FontFamily?
    get() = null

  /** How much [font]'s text is scaled so it sets about as wide as the app's own type. */
  val fontScale: Float
    get() = 1f

  /** Behind every screen, as the sky is under the Daylight theme. Still while [hidden]. */
  @Composable fun Backdrop(modifier: Modifier, hidden: () -> Boolean)

  /** The theme tile's painting in Settings. */
  @Composable fun Swatch(modifier: Modifier)

  /** Home's account picture. */
  @Composable fun Avatar(modifier: Modifier)

  /** A little picture after Home's greeting. */
  @Composable fun GreetingCharm(modifier: Modifier)

  /** Drawn behind Home's suggestion. */
  @Composable fun SuggestionLight(modifier: Modifier)

  /** A sticker after the [index]th suggestion's reason line. */
  @Composable fun ReasonCharm(index: Int, modifier: Modifier)

  /** The face of Home's round play button, under the glyph. */
  @Composable fun PlayFace(modifier: Modifier)

  /** Plays once, full screen, the moment it's found. */
  @Composable fun Found(onDone: () -> Unit)

  /** A small picture beside a heading at [spot]. */
  @Composable fun Charm(spot: KeepsakeSpot, modifier: Modifier) {}

  /** Keeps Home company in its open space; it may answer a tap. */
  @Composable fun Companion(modifier: Modifier) {}

  /** The player's colours under this theme; the cover still lights it, the theme leans it. */
  fun tintPlayer(colors: com.sh1vvy.daylight.player.PlayerColors): com.sh1vvy.daylight.player.PlayerColors = colors

  /** A picture resting on the mini player's top edge, or null. */
  @Composable fun perch(): ImageBitmap? = null

  /** Drawn on the open player's ground, under its art and controls (how open it is, 0..1), or null. */
  @Composable fun playerScenery(hidden: () -> Boolean): (androidx.compose.ui.graphics.drawscope.DrawScope.(Float) -> Unit)? = null

  /** How wide [perch] is drawn, in dp. */
  val perchWidth: Float
    get() = 64f
}

/** Where a keepsake's [KeepsakeTheme.Charm] can sit. */
enum class KeepsakeSpot { HOUR, PICK_UP, DISCOVER, LIBRARY, SEARCH, SETTINGS }

/** The keepsake under the theme in use, or null. */
val LocalKeepsake = staticCompositionLocalOf<KeepsakeTheme?> { null }

/** The keepsake stored as [key], if this build carries it. */
fun keepsakeFor(key: String?): KeepsakeTheme? = keepsakeThemes.firstOrNull { it.key == key }

/**
 * Which keepsakes have been found on this phone (each stays hidden until then). The butterfly in
 * Settings finds the first; once one is found, each later one arrives on its own the next time
 * Settings opens ([arriving]).
 */
object Keepsake {
  private const val PREFS = "keepsake"
  /** The first keepsake's flag, from before there could be more than one. */
  private const val FOUND = "found"
  /** Taps on the butterfly in Settings that find it. */
  const val TAPS = 7

  val available: Boolean
    get() = keepsakeThemes.isNotEmpty()

  /** Whether a keepsake with its own [KeepsakeTheme.font] sets the app in it (Settings › Look). */
  val ownType = mutableStateOf(false)

  /** The keys found so far. */
  val found = mutableStateOf(emptySet<String>())

  fun isFound(theme: KeepsakeTheme) = theme.key in found.value

  /** The found keepsakes, in the build's order. */
  val shown: List<KeepsakeTheme>
    get() = keepsakeThemes.filter(::isFound)

  /** The one the butterfly finds next, or null once all are found. */
  val next: KeepsakeTheme?
    get() = keepsakeThemes.firstOrNull { !isFound(it) }

  /** One that's new since the last visit and should arrive by itself: only once the first is found. */
  val arriving: KeepsakeTheme?
    get() = next?.takeIf { found.value.isNotEmpty() }

  private fun flag(theme: KeepsakeTheme) = if (theme.key == DaylightMode.KEEPSAKE.key) FOUND else "$FOUND.${theme.key}"

  fun load(context: Context) {
    if (!available) return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    found.value = keepsakeThemes.filter { prefs.getBoolean(flag(it), false) }.map { it.key }.toSet()
    ownType.value = prefs.getBoolean(OWN_TYPE, false)
  }

  private const val OWN_TYPE = "own-type"

  fun setOwnType(context: Context, on: Boolean) {
    ownType.value = on
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(OWN_TYPE, on).apply()
  }

  /**
   * The build's [keepsakeFirstTheme], found and made the theme the first time the app opens with
   * it (once: choosing another theme afterwards sticks).
   */
  fun adopt(context: Context, setTheme: (String) -> Unit) {
    val theme = keepsakeFirstTheme ?: return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val flag = "adopted.${theme.key}"
    if (prefs.getBoolean(flag, false)) return
    find(context, theme)
    setTheme(theme.key)
    prefs.edit().putBoolean(flag, true).apply()
  }

  fun find(context: Context, theme: KeepsakeTheme) {
    found.value = found.value + theme.key
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(flag(theme), true).apply()
  }
}

/** The lettering of the keepsake in use, when it has its own and it's on; else null (see Type.kt). */
internal val keepsakeLettering = mutableStateOf<androidx.compose.ui.text.font.FontFamily?>(null)
