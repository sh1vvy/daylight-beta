// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Animatable
import androidx.compose.animation.core.snap
import com.sh1vvy.daylight.next.design.DaylightColors
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.DockIcons
import java.time.LocalTime
import kotlinx.coroutines.delay
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.AppFont
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.Motion
import com.sh1vvy.daylight.next.design.pressable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.drawBehind

enum class Destination(val title: String, val icon: ImageVector, val activeIcon: ImageVector) {
  HOME("Home", com.sh1vvy.daylight.next.design.DockIcons.Home, com.sh1vvy.daylight.next.design.DockIcons.HomeActive),
  DISCOVER("Discover", com.sh1vvy.daylight.next.design.DockIcons.Discover, com.sh1vvy.daylight.next.design.DockIcons.DiscoverActive),
  LIBRARY("Library", com.sh1vvy.daylight.next.design.DockIcons.Library, com.sh1vvy.daylight.next.design.DockIcons.LibraryActive),
}

internal val DOCK_HEIGHT = 56.dp
internal val DOCK_BOTTOM = 18.dp
internal val MINI_HEIGHT = 60.dp
internal val MINI_GAP = 12.dp

/**
 * Space a scrolling page leaves at its end so its last row clears the floating dock (and the
 * mini player when something is playing). Excludes the navigation bar inset, added by the page.
 */
val LocalDockClearance = compositionLocalOf { 0.dp }

internal fun dockClearance(playing: Boolean): Dp =
  DOCK_BOTTOM + DOCK_HEIGHT + 16.dp + if (playing) MINI_HEIGHT + MINI_GAP else 0.dp

/**
 * Floating dock: the active destination shows its name beside its icon, the others are quiet icons.
 * The label slides open with the settle spring; switching is interruptible mid-way.
 */
@Composable
internal fun DaylightDock(selected: Destination, onSelect: (Destination) -> Unit, modifier: Modifier = Modifier, hidden: Set<Destination> = emptySet()) {
  val chrome = LocalChromeLight.current
  val night = rememberNight()
  Row(
    modifier
      .height(DOCK_HEIGHT)
      .shadow(10.dp, DaylightShape.Capsule, ambientColor = Color.Black.copy(alpha = .12f), spotColor = Color.Black.copy(alpha = .16f))
      .drawBehind { drawRoundRect(chrome.dock(), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2)) }
      .padding(horizontal = 4.dp)
      .selectableGroup()
      .testTag("dock"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Destination.entries.forEach { destination ->
      // A destination that steps aside (Discover, offline) folds away and the dock closes up round it.
      AnimatedVisibility(
        destination !in hidden,
        enter = fadeIn(tween(Motion.GlyphMs)) + expandHorizontally(Motion.settle()),
        exit = fadeOut(tween(Motion.GlyphMs)) + shrinkHorizontally(Motion.settle()),
      ) {
      val active = destination == selected
      // No filled pill: the active tab is its icon and name in ink, the others quiet icons.
      val fill = Color.Transparent
      val inked = androidx.compose.animation.core.animateFloatAsState(if (active) 1f else 0f, tween(Motion.GlyphMs * 2), label = "dock-ink")
      val ink = remember(chrome) { { androidx.compose.ui.graphics.lerp(chrome.muted(), chrome.text(), inked.value) } }
      Row(
        // 48dp targets inside the 56dp dock (the canvas draws 44; 48 is the touch minimum).
        Modifier.height(48.dp)
          .widthIn(min = 48.dp)
          .background(fill, DaylightShape.Capsule)
          .semantics { this.selected = active }
          .pressable(onClickLabel = destination.title, role = Role.Tab) { onSelect(destination) }
          .padding(horizontal = 14.dp)
          .testTag("dock-${destination.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
      ) {
        // The chosen tab's glyph fills in (glyph token: a short fade with a slight scale).
        val filled by androidx.compose.animation.core.animateFloatAsState(if (active) 1f else 0f, tween(Motion.GlyphMs), label = "dock-glyph")
        // Home follows the sun: the sun on the horizon from sunrise to sunset, a crescent after.
        val moon = destination == Destination.HOME && night
        AnimatedContent(
          moon,
          Modifier.size(22.dp),
          transitionSpec = {
            (fadeIn(tween(Motion.GlyphMs)) + scaleIn(tween(Motion.GlyphMs), initialScale = .85f)) togetherWith
              (fadeOut(tween(Motion.GlyphMs)) + scaleOut(tween(Motion.GlyphMs), targetScale = .85f))
          },
          contentAlignment = Alignment.Center,
          label = "dock-home-glyph",
        ) { moonNow ->
          val icon = if (moonNow) DockIcons.HomeNight else destination.icon
          val activeIcon = if (moonNow) DockIcons.HomeNightActive else destination.activeIcon
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ChromeIcon(icon, if (active) null else destination.title, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - filled; val k = 1f - .15f * filled; scaleX = k; scaleY = k }, ink)
            ChromeIcon(activeIcon, null, Modifier.fillMaxSize().graphicsLayer { alpha = filled; val k = .85f + .15f * filled; scaleX = k; scaleY = k }, ink)
          }
        }
        AnimatedVisibility(
          active,
          enter = fadeIn(tween(Motion.GlyphMs)) + expandHorizontally(Motion.settle()),
          exit = fadeOut(tween(Motion.GlyphMs)) + shrinkHorizontally(Motion.settle()),
        ) {
          androidx.compose.foundation.text.BasicText(
            destination.title,
            Modifier.padding(start = 8.dp),
            style = androidx.compose.ui.text.TextStyle(fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
            maxLines = 1,
            color = { ink() },
          )
        }
      }
      }
    }
  }
}

/**
 * Whether the sun is down where you are: outside today's sunrise and sunset (from the weather,
 * a typical day's until then). Checked against the clock every half minute.
 */
@Composable
private fun rememberNight(): Boolean {
  var minute by remember { mutableIntStateOf(LocalTime.now().let { it.hour * 60 + it.minute }) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(30_000)
      minute = LocalTime.now().let { it.hour * 60 + it.minute }
    }
  }
  return minute < DaylightSky.sunrise || minute >= DaylightSky.sunset
}

/**
 * The colours a page lit by its artwork lends the dock and mini player: its own ground drawn a
 * little toward its ink, with its ink and muted text. They start as the page's, so the page
 * transition alone carries them in; a palette that arrives later eases over (the light token).
 */
internal class LentLight(dock: Color, text: Color, muted: Color) {
  val dock = Animatable(dock)
  val text = Animatable(text)
  val muted = Animatable(muted)
}

/** Lit pages by route key; the shell reads the ones it's moving between. */
internal class PageLight {
  val pages = mutableStateMapOf<String, LentLight>()
}

internal val LocalPageLight = staticCompositionLocalOf { PageLight() }

/** Lends [page]'s light to the floating chrome while this page is composed. */
@Composable
internal fun LendPageLight(key: String, page: DaylightColors) {
  val holder = LocalPageLight.current
  val reduced = com.sh1vvy.daylight.next.design.LocalReducedMotion.current
  val dock = androidx.compose.ui.graphics.lerp(page.background, page.text, .12f)
  val light = remember(key) { LentLight(dock, page.text, page.muted) }
  LaunchedEffect(light, dock, page.text, page.muted) {
    val spec = if (reduced) snap() else Motion.light<Color>()
    launch { light.dock.animateTo(dock, spec) }
    launch { light.text.animateTo(page.text, spec) }
    launch { light.muted.animateTo(page.muted, spec) }
  }
  DisposableEffect(holder, key, light) {
    holder.pages[key] = light
    onDispose { if (holder.pages[key] === light) holder.pages.remove(key) }
  }
}

/**
 * The floating chrome's colours as they are drawn now. Read them where they're drawn (a background,
 * a tint, a text's colour), never while composing: they move on every frame of a page opening, and
 * reading them there would rebuild the dock and mini player on each of those frames.
 */
@Stable
internal class ChromeLight(val dock: () -> Color, val text: () -> Color, val muted: () -> Color, val accent: () -> Color)

internal val LocalChromeLight = staticCompositionLocalOf { ChromeLight({ Color.Black }, { Color.White }, { Color.Gray }, { Color.White }) }

private class ChromeGoal(val dock: Color, val text: Color, val muted: Color, val lit: Boolean, val held: Boolean)

/**
 * Provides the dock and mini player's colours ([LocalChromeLight]): the app's, or the lit page's
 * you're on or going to. The surface eases there from wherever it is (interruptible, never
 * restarted) as soon as the route changes, in step with the page's own fade. While a back gesture is
 * held ([backProgress] ≥ 0) it follows the thumb toward the page beneath, and carries on from there
 * when you let go. Between a light and a dark page the inks can't simply mix (halfway, both are
 * grey), so the ink is the one that reads on the surface as it is now, crossing over quickly where
 * the surface does. None of it is read while composing, so [content] isn't rebuilt as it moves.
 */
@Composable
internal fun LitChrome(current: () -> String?, target: () -> String?, backProgress: () -> Float, content: @Composable () -> Unit) {
  val appNow by rememberUpdatedState(LocalDaylightColors.current)
  val holder = LocalPageLight.current
  val reduced = com.sh1vvy.daylight.next.design.LocalReducedMotion.current
  val currentKey by rememberUpdatedState(current)
  val targetKey by rememberUpdatedState(target)
  val back by rememberUpdatedState(backProgress)
  val goal = remember(holder) {
    derivedStateOf {
      val app = appNow
      fun lit(key: String?) = key?.let(holder.pages::get)
      val here = lit(currentKey())
      val there = lit(targetKey())
      val progress = back()
      val held = progress >= 0f && here !== there
      // Under the thumb the page has folded into its cover by about a quarter of the gesture
      // (measured on the S22), so the colour gets there over that same stretch.
      val pull = if (held) (progress / .25f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) } else 1f
      // Where the chrome is headed: the page beneath while a gesture is held past half way,
      // otherwise the page you're on or going to; no lit page means the app's own colours.
      val source = if (held && pull < .5f) here else there
      val dock =
        if (held) androidx.compose.ui.graphics.lerp(here?.dock?.value ?: app.dock, there?.dock?.value ?: app.dock, pull)
        else there?.dock?.value ?: app.dock
      ChromeGoal(dock, source?.text?.value ?: app.text, source?.muted?.value ?: app.muted, source != null, held)
    }
  }
  val dock = remember { Animatable(goal.value.dock) }
  // The ink reads on the surface as drawn now: the goal's ink when it's on the right side of
  // light and dark, otherwise the app's or a plain one, swapped quickly (never mixed through grey).
  val inks = remember(holder) {
    derivedStateOf {
      val g = goal.value
      val app = appNow
      // Dark when light ink has the better contrast there (WCAG ratio): the crossover sits near
      // 0.18 luminance, so mid-tone surfaces like the sky's blue keep dark ink.
      val surface = dock.value.luminance()
      val darkSurface = (0.93f + .05f) / (surface + .05f) > (surface + .05f) / (.01f + .05f)
      fun reads(ink: Color) = (ink.luminance() > .5f) == darkSurface
      when {
        reads(g.text) -> g.text to g.muted
        reads(app.text) -> app.text to app.muted
        else -> {
          val ink = if (darkSurface) Color(0xFFF4EFEA) else Color(0xFF1A1614)
          ink to ink.copy(alpha = .62f).compositeOver(dock.value)
        }
      }
    }
  }
  val ink = remember { Animatable(inks.value.first) }
  val muted = remember { Animatable(inks.value.second) }
  // The progress rim takes the page's ink on a lit page, the app's accent elsewhere.
  val accent = remember { Animatable(if (goal.value.lit) inks.value.first else appNow.accent) }
  LaunchedEffect(holder, reduced) {
    snapshotFlow { goal.value }.collectLatest { g ->
      dock.animateTo(g.dock, if (g.held || reduced) snap() else tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
  }
  LaunchedEffect(holder, reduced) {
    snapshotFlow { inks.value }.collectLatest { (i, m) ->
      val spec = if (reduced) snap<Color>() else tween(70)
      coroutineScope {
        launch { ink.animateTo(i, spec) }
        launch { muted.animateTo(m, spec) }
      }
    }
  }
  LaunchedEffect(holder, reduced) {
    snapshotFlow { (if (goal.value.lit) inks.value.first else appNow.accent) to goal.value.held }.collectLatest { (a, held) ->
      accent.animateTo(a, if (held || reduced) snap() else tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
  }
  val light = remember { ChromeLight({ dock.value }, { ink.value }, { muted.value }, { accent.value }) }
  CompositionLocalProvider(LocalChromeLight provides light, content = content)
}

/** [icon], tinted as it's drawn by [tint] (so a tint that moves every frame redraws, never recomposes). */
@Composable
internal fun ChromeIcon(icon: ImageVector, contentDescription: String?, modifier: Modifier, tint: () -> Color) {
  val painter = androidx.compose.ui.graphics.vector.rememberVectorPainter(icon)
  Box(
    modifier
      .then(
        if (contentDescription != null)
          Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
          }
        else Modifier
      )
      .drawBehind { with(painter) { draw(size, colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint())) } }
  )
}

/** Bottom padding for a scrolling page under the floating dock, navigation bar included. */
@Composable
internal fun dockPadding(): Dp =
  LocalDockClearance.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** The mini player's size once it has tucked in beside the dock: a cover the dock's height. */
internal val MINI_ORB = DOCK_HEIGHT

/**
 * How far the mini player has tucked into a cover orb beside the dock, 0 (pill) to 1 (orb).
 * Scrolling content down a little way tucks it in, scrolling up brings it back, and nothing else
 * does: switching tabs or pages leaves it as it is. The move itself is not tied to the finger: it
 * takes off and lands softly on its own curve, and reversing mid-way turns around from where it
 * is. It only listens, so nothing about the scroll itself changes.
 */
@Stable
internal class MiniCollapse(private val scope: CoroutineScope, private val threshold: Float) : NestedScrollConnection {
  var value by mutableFloatStateOf(0f)
    private set

  private var target = 0f
  private var travelled = 0f
  private var moving: Job? = null
  private var held = false

  override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
    // Any scroll in the space: the sky holds still for it.
    com.sh1vvy.daylight.next.design.DaylightSky.lastScroll = android.os.SystemClock.uptimeMillis()
    val dy = available.y
    if (dy == 0f || held) return Offset.Zero
    // Distance scrolled in the current direction; a change of direction starts over.
    travelled = if ((dy < 0f) == (travelled < 0f)) travelled + dy else dy
    if (travelled <= -threshold) {
      moveTo(1f)
      if (present) com.sh1vvy.daylight.next.design.Tips.learnt(com.sh1vvy.daylight.next.design.Tip.TUCK)
    } else if (travelled >= threshold) moveTo(0f)
    return Offset.Zero
  }

  fun expand() = moveTo(0f)

  /** Whether there's a mini player to tuck (something is playing): only then does a scroll teach it. */
  var present = false

  /** Shows the tuck by itself, for its tip: in, a moment, and out again (unless held or scrolled meanwhile). */
  suspend fun demonstrate() {
    if (held || target != 0f) return
    moveTo(1f)
    kotlinx.coroutines.delay(1_500)
    if (!held && target == 1f && travelled > -threshold) moveTo(0f)
  }

  /** Held tucked whatever the scroll does (an artist page, whose play button sits low), or let go back to the pill. */
  fun hold(tucked: Boolean) {
    if (held == tucked) return
    held = tucked
    travelled = 0f
    moveTo(if (tucked) 1f else 0f)
  }

  private fun moveTo(next: Float) {
    if (target == next) return
    target = next
    moving?.cancel()
    moving = scope.launch { animate(value, next, animationSpec = Motion.tuck()) { v, _ -> value = v } }
  }
}

@Composable
internal fun rememberMiniCollapse(): MiniCollapse {
  val scope = rememberCoroutineScope()
  val threshold = with(LocalDensity.current) { 28.dp.toPx() }
  return remember(scope, threshold) { MiniCollapse(scope, threshold) }
}
