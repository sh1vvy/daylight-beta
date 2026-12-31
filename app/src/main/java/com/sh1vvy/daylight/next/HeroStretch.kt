// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sh1vvy.daylight.next.design.Held
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.room
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * How far a page with a hero (artist, album, playlist) is pulled down past its top, and the spring
 * that takes it home. The hero grows by this much and its art scales up from its lower edge.
 */
@Stable
internal class HeroStretch {
  var value by mutableFloatStateOf(0f)
    private set

  private var settling: kotlinx.coroutines.Job? = null

  fun connection(scope: kotlinx.coroutines.CoroutineScope, reach: Float) =
    object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
      override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
        // Pushing back up while stretched first takes back the stretch.
        if (value <= 0f || available.y >= 0f) return androidx.compose.ui.geometry.Offset.Zero
        settling?.cancel()
        val used = maxOf(available.y, -value)
        value += used
        return androidx.compose.ui.geometry.Offset(0f, used)
      }

      override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
        if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
        settling?.cancel()
        val room = (1f - value / reach).coerceIn(0f, 1f)
        value += available.y * .55f * room * room
        return androidx.compose.ui.geometry.Offset(0f, available.y)
      }

      override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
        if (value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
        settling?.cancel()
        settling = scope.launch {
          androidx.compose.animation.core.animate(value, 0f, available.y * .3f, spring(.82f, 260f)) { v, _ -> value = v.coerceAtLeast(0f) }
        }
        return available
      }

      // A fling that reaches the top hands its leftover speed to the hero rather than the edge
      // bounce: the art zooms out with it and springs home, and no gap ever opens above it.
      override suspend fun onPostFling(consumed: androidx.compose.ui.unit.Velocity, available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
        if (available.y <= 0f) return androidx.compose.ui.unit.Velocity.Zero
        settling?.cancel()
        val kick = (available.y * .35f).coerceAtMost(reach * 12f)
        settling = scope.launch {
          androidx.compose.animation.core.animate(value, 0f, kick, spring(.82f, 260f)) { v, _ -> value = v.coerceIn(0f, reach) }
        }
        return available
      }
    }
}

/** A [HeroStretch] with its nested-scroll connection, for a page's list. */
@Composable
internal fun rememberHeroStretch(): Pair<HeroStretch, androidx.compose.ui.input.nestedscroll.NestedScrollConnection> {
  val stretch = remember { HeroStretch() }
  val scope = rememberCoroutineScope()
  val reach = with(LocalDensity.current) { 220.dp.toPx() }
  val connection = remember(stretch, scope, reach) { stretch.connection(scope, reach) }
  return stretch to connection
}

/** Grows the hero by the pull: the room opens above it and everything in it stays pinned to its bottom edge. */
internal fun Modifier.stretchedBy(stretch: () -> Float) =
  layout { measurable, constraints ->
    val extra = stretch().roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height + extra) { placeable.place(0, extra) }
  }

/**
 * How a hero page (artist, album, playlist) uses the window. A phone is the design as it's always
 * been: one column, the hero the screen's width. Upright on a tablet it stays one column, the hero
 * no taller than ~55% of the screen and the details and rows held to a column. Sideways it becomes
 * two panes: the whole cover and its details fixed on the left, the rows scrolling on the right.
 */
@androidx.compose.runtime.Immutable
internal class HeroLayout(
  /** Sideways on a tablet: cover and details in a fixed left pane, rows in the right. */
  val twoPane: Boolean,
  /** The width the hero is laid out at: the screen's, or the left pane's (also its cover's side). */
  val width: Dp,
  /** The list's side padding beyond the rows' own [Space.page], holding them to a column. 0 on phones. */
  val inset: Dp,
  /** How far the hero's details (and its play button) sit in from its sides. */
  val edge: Dp,
  /** The tallest the hero may be; unbounded on phones. */
  val heroMax: Dp,
) {
  val roomy: Boolean
    get() = inset > 0.dp || twoPane
}

/** The [HeroLayout] for the window now; follows rotation. */
@Composable
internal fun rememberHeroLayout(): HeroLayout {
  val r = room
  val dock = dockPadding()
  return remember(r, dock) {
    when {
      !r.roomy -> HeroLayout(false, r.width, 0.dp, Space.page, Dp.Infinity)
      // ~40% of the width, but never so large that the details under the cover reach the dock. A
      // window too short for a cover worth the name (a phone on its side) stays one column.
      r.twoPane && r.height - PANE_DETAILS - dock >= 280.dp -> {
        val pane = minOf(r.width * .4f, r.height - PANE_DETAILS - dock)
        HeroLayout(true, pane, r.margin - Space.page, r.margin, Dp.Infinity)
      }
      else -> {
        val inset = r.margin - Space.page
        HeroLayout(false, r.width, inset, Space.page + inset, maxOf(r.height * .55f, 320.dp))
      }
    }
  }
}

/** The room kept under a two-pane page's cover for its label, title, byline and caption. */
internal val PANE_DETAILS = 260.dp

/**
 * Lets one item of a list inset by [inset] each side span the list's full width again (a hero, a
 * shelf that scrolls to the screen's edges). Nothing changes with no inset.
 */
internal fun Modifier.spanList(inset: Dp): Modifier =
  if (inset <= 0.dp) this
  else
    layout { measurable, constraints ->
      val px = inset.roundToPx()
      if (!constraints.hasBoundedWidth) return@layout measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
      val wide = constraints.maxWidth + px * 2
      val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
      layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
    }

/**
 * A page's art that isn't the page's full width (a tablet's centred cover, a sideways left pane),
 * drawn from the tile's rect into the window as the page opens, as [cardHero] does for a full-width
 * hero. The art fills the window's width while it's the tile's size and comes to rest at its own
 * size and place as the window fills the screen, so nothing jumps on the last frame.
 */
@Composable
internal fun Modifier.paneHero(fade: Boolean = false): Modifier {
  val reveal = com.sh1vvy.daylight.next.design.LocalCardReveal.current ?: return this
  val coordinates = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
  return this
    .onPlaced { coordinates[0] = it }
    .graphicsLayer {
      val p = reveal.progress.value
      val page = reveal.page
      val me = coordinates[0]
      if (p >= 1f || page == null || me == null || !page.isAttached || !me.isAttached || size.width <= 0f || page.size.width <= 0) {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        alpha = 1f
        return@graphicsLayer
      }
      val at = page.localPositionOf(me, androidx.compose.ui.geometry.Offset.Zero)
      val pageSize = androidx.compose.ui.geometry.Size(page.size.width.toFloat(), page.size.height.toFloat())
      val window = reveal.window(p, pageSize)
      // The art's share of the window's width: all of it at the tile, its own share of the page at rest.
      val share = 1f + (size.width / pageSize.width - 1f) * p
      val s = window.width * share / size.width
      val taller = (size.height - size.width).coerceAtLeast(0f) * s
      transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
      scaleX = s
      scaleY = s
      translationX = -at.x * (1f - p)
      translationY = (-at.y - taller / 2f) * (1f - p)
      alpha =
        if (!fade) 1f
        else {
          val t = ((p - .2f) / .8f).coerceIn(0f, 1f)
          t * t * (3f - 2f * t)
        }
    }
}
