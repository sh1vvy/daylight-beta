// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.os.SystemClock
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.math.abs
import kotlin.math.sign

/**
 * Vertical flings that coast the way they do on an iPhone, for every list in the app.
 *
 * Android's fling follows a spline that brakes early and stops short. iOS lets go and coasts: the
 * speed falls by the same fraction every moment (0.2% per millisecond, its "normal" rate), so a
 * flick travels about half a second's worth of its speed and eases out over a long, soft tail.
 * Flicking again while it's still coasting the same way adds to the speed, so a few quick flicks
 * race down a long list. The edge bounce ([BounceOverscrollFactory]) gets whatever speed is left
 * when the list runs out.
 */
@Composable
fun rememberGlideFling(): FlingBehavior = remember { GlideFling() }

private class GlideFling : FlingBehavior {
  // exponentialDecay falls as e^(-4.2 · friction · seconds); iOS's 0.998 per ms is e^(-2.002 · s).
  private val decay = exponentialDecay<Float>(frictionMultiplier = 2.002f / 4.2f, absVelocityThreshold = 20f)

  /** The speed of the last fling when it was stopped, and when, for flicks that build on it. */
  private var carry = 0f
  private var carryAt = 0L

  override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
    var velocity = initialVelocity
    val now = SystemClock.uptimeMillis()
    if (carry != 0f && sign(carry) == sign(velocity) && abs(velocity) > Boost && now - carryAt < BoostWindow)
      velocity = (velocity + carry).coerceIn(-MaxSpeed, MaxSpeed)
    carry = 0f
    if (abs(velocity) < 1f) return velocity
    var last = 0f
    var left = velocity
    var hitEdge = false
    // Each frame keeps the speed in [carry]: if a finger stops the fling, a flick straight after builds on it.
    AnimationState(0f, velocity).animateDecay(decay) {
      val delta = value - last
      val used = scrollBy(delta)
      last = value
      left = this.velocity
      carry = left
      carryAt = SystemClock.uptimeMillis()
      if (abs(delta - used) > .5f) {
        hitEdge = true
        cancelAnimation()
      }
    }
    carry = 0f
    return if (hitEdge) left else 0f
  }

  private companion object {
    /** A flick needs at least this speed (px/s) to build on the last one. */
    const val Boost = 600f
    /** How soon after the last fling was stopped a flick still builds on it. */
    const val BoostWindow = 450L
    const val MaxSpeed = 40_000f
  }
}
