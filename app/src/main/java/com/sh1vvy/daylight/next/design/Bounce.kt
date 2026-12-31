// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Overscroll the way it feels on an iPhone: past an edge the content follows the finger with
 * rising resistance (a rubber band), and on release, or when a fling hits the edge, it springs
 * back with a little give, carrying the fling's speed. Both axes, so rows bounce too.
 */
class BounceOverscrollFactory(private val density: Density) : OverscrollFactory {
  override fun createOverscrollEffect(): OverscrollEffect = BounceOverscroll(density)

  override fun equals(other: Any?) = other is BounceOverscrollFactory && other.density == density

  override fun hashCode() = density.hashCode()
}

@Stable
private class BounceOverscroll(density: Density) : OverscrollEffect {
  /** How far the content can be pulled at most; resistance rises toward it. */
  private val reach = with(density) { 140.dp.toPx() }

  // The stretch is plain state, written as the finger moves, so every scroll event sees the
  // previous one's result. (Writing it through a launched coroutine let it lag a frame behind,
  // which left a sliver of stretch behind short scrolls and made the next fling get dropped.)
  private var x by mutableFloatStateOf(0f)
  private var y by mutableFloatStateOf(0f)
  private var settling: Job? = null
  private var springing by mutableStateOf(false)

  override val isInProgress: Boolean
    get() = springing || x != 0f || y != 0f

  override val node: DelegatableNode = BounceNode(this)

  internal fun offset() = Offset(x, y)

  override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset {
    if (source != NestedScrollSource.UserInput) return performScroll(delta)
    stopSettling()
    // First take back any stretch the finger is now undoing, then scroll, then stretch with what's left.
    val back = Offset(release(x, delta.x), release(y, delta.y))
    x = settle(x + back.x)
    y = settle(y + back.y)
    val rest = delta - back
    val scrolled = performScroll(rest)
    val left = rest - scrolled
    if (abs(left.x) > .5f) x = (x + rubber(x, left.x)).coerceIn(-reach, reach)
    if (abs(left.y) > .5f) y = (y + rubber(y, left.y)).coerceIn(-reach, reach)
    return back + scrolled + left
  }

  override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
    stopSettling()
    val stretched = x != 0f || y != 0f
    // Flung back toward the content while pulled past the edge: the stretch springs home and the
    // list takes the whole fling, so the scroll carries on instead of stopping dead.
    val opposing = opposes(x, velocity.x) || opposes(y, velocity.y)
    springing = stretched
    try {
      coroutineScope {
        settling = coroutineContext[Job]
        val kick =
          when {
            opposing -> {
              launch { animate(x, 0f, 0f, Spring) { v, _ -> x = v } }
              launch { animate(y, 0f, 0f, Spring) { v, _ -> y = v } }
              performFling(velocity)
              Velocity.Zero
            }
            // Released while pulled: it springs home with a little of the release speed.
            stretched -> velocity * .35f
            // Otherwise the list flings as normal; only speed it couldn't use at the edge bounces.
            else -> {
              val left = velocity - performFling(velocity)
              Velocity(edgeKick(velocity.x, left.x), edgeKick(velocity.y, left.y))
            }
          }
        if (!opposing && (x != 0f || y != 0f || kick != Velocity.Zero)) {
          springing = true
          launch { animate(x, 0f, kick.x, Spring) { v, _ -> x = v } }
          launch { animate(y, 0f, kick.y, Spring) { v, _ -> y = v } }
        }
      }
    } finally {
      springing = false
      settling = null
    }
  }

  private fun opposes(stretch: Float, velocity: Float) = stretch != 0f && velocity != 0f && sign(stretch) != sign(velocity)

  private fun stopSettling() {
    settling?.cancel()
    settling = null
    springing = false
  }

  /** The part of [delta] that moves an existing stretch back toward rest (never past it). */
  private fun release(stretch: Float, delta: Float): Float {
    if (stretch == 0f || delta == 0f || sign(stretch) == sign(delta)) return 0f
    return if (abs(delta) > abs(stretch)) -stretch else delta
  }

  /** A stretch too small to see counts as none, so it can't hold up the next fling. */
  private fun settle(value: Float) = if (abs(value) < .5f) 0f else value

  /** The finger's movement past the edge, damped more the further it's already pulled. */
  private fun rubber(stretch: Float, delta: Float): Float {
    val room = (1f - abs(stretch) / reach).coerceIn(0f, 1f)
    return delta * .55f * room * room
  }

  /** The speed a fling still had when it hit the edge, softened into a bounce. */
  private fun edgeKick(sent: Float, unused: Float) = if (abs(unused) > 1f && abs(unused) <= abs(sent)) unused * .35f else 0f

  private companion object {
    val Spring = spring<Float>(dampingRatio = .82f, stiffness = 260f)
  }
}

/** Moves the content by the current stretch, on its layer, so only drawing updates per frame. */
private class BounceNode(private val effect: BounceOverscroll) : Modifier.Node(), LayoutModifierNode {
  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) {
      placeable.placeWithLayer(0, 0) {
        val o = effect.offset()
        translationX = o.x
        translationY = o.y
      }
    }
  }
}

private val Int.dp
  get() = androidx.compose.ui.unit.Dp(this.toFloat())
