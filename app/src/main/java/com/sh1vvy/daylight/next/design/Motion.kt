// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf

/** True when the system turned animations off; motion becomes cross-fades or snaps. */
val LocalReducedMotion = staticCompositionLocalOf { false }

object Motion {
  /** Sheets, panels, card → album. Same as the player panel spring. */
  fun <T> settle(): FiniteAnimationSpec<T> = spring(.92f, 240f)

  /** Carousels after fling, pagers, scroll-linked headers. */
  fun <T> glide(): FiniteAnimationSpec<T> = spring(1f, 200f)

  /** Mini player tucking into the dock and back: eases off the ground and eases into place. */
  fun <T> tuck(): FiniteAnimationSpec<T> = tween(TuckMs, easing = CubicBezierEasing(.65f, 0f, .35f, 1f))
  const val TuckMs = 640

  /** Everything tappable. */
  fun <T> press(): FiniteAnimationSpec<T> = spring(.7f, Spring.StiffnessMedium)
  const val PressScale = .94f

  /** Play button corner 28 ⇄ 36dp. */
  fun <T> shape(): FiniteAnimationSpec<T> = spring(.9f, Spring.StiffnessMedium)

  /** Icon swaps: fade + scale from 0.85. */
  const val GlyphMs = 140
  const val GlyphScale = .85f

  /** Artwork colour cross-fade on track change. */
  const val LightMs = 450
  val EaseOut = CubicBezierEasing(0f, 0f, .2f, 1f)

  fun <T> light(): AnimationSpec<T> = tween(LightMs, easing = EaseOut)

  /** List entrance stagger (album rows). */
  const val StaggerMs = 24
  const val StaggerMaxRows = 6

  fun staggerDelay(index: Int) = index.coerceIn(0, StaggerMaxRows) * StaggerMs

  /** Pick [spec] unless motion is reduced. */
  fun <T> orSnap(reduced: Boolean, spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
    if (reduced) snap() else spec
}
