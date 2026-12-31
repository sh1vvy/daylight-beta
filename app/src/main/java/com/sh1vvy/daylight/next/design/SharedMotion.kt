// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect

/**
 * Shared-element motion between the space's pages ("everything comes from somewhere"): the page
 * switcher provides its shared transition scope and each page's animated scope, and an element
 * marked with the same key on two pages morphs from one into the other.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransition = staticCompositionLocalOf<SharedTransitionScope?> { null }

// Not static: kept pages (KeptPages) switch it on and off as they're shown, and only the covers
// reading it should recompose when they do.
val LocalRouteAnimation = androidx.compose.runtime.compositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Search's glyph: the magnifier on a tab and the one beside the search field are the same object.
 * Opening search it flies from its spot to the field (bounds on the settle spring) while the pages
 * around it drift; closing, it flies back. Plain where shared motion isn't available or is reduced.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.searchGlyph(): Modifier {
  val shared = LocalSharedTransition.current
  val route = LocalRouteAnimation.current
  if (shared == null || route == null || LocalReducedMotion.current) return this
  return with(shared) {
    this@searchGlyph.sharedElement(
      rememberSharedContentState("search-glyph"),
      route,
      boundsTransform = { _: Rect, _: Rect -> spring(.92f, 240f) },
    )
  }
}

/**
 * A tile that opens a page ([key] not null): it's where that page grows out of and folds back
 * into (see CardReveal). Otherwise just clipped to [shape].
 */
@Composable
fun Modifier.morphOrClip(key: String?, shape: androidx.compose.ui.graphics.Shape): Modifier =
  if (key != null) cardOrigin(key, shape) else clip(shape)

/** The morph key for wherever [card] leads: its album, playlist, mood or artist page. */
fun morphKeyOf(card: com.sh1vvy.daylight.core.CatalogCard): String? =
  when {
    card.track != null -> null
    card.kind == "category" -> "mood:${card.id}"
    else -> card.browseId?.let { "cover:$it" }
  }

/**
 * Whether the page this is in has finished arriving (true at once outside a route transition).
 * Costly things a page can do without for its first moments (a motion cover's player) wait for
 * it, so they don't land on the frames that carry the open.
 */
@Composable
fun rememberPageSettled(): Boolean {
  val transition = LocalRouteAnimation.current?.transition
  var settled by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(transition == null || transition.currentState == transition.targetState) }
  androidx.compose.runtime.LaunchedEffect(transition) {
    if (transition == null) settled = true
    else androidx.compose.runtime.snapshotFlow { transition.currentState == transition.targetState }.first { it }.also { settled = true }
  }
  return settled
}
