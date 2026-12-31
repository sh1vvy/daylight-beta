// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.util.fastForEach
import kotlin.math.roundToInt

/** Whether the page this is in is the one being shown (false while it's kept hidden). */
val LocalPageShown = compositionLocalOf { true }

/**
 * Which showing of its page this is: a new value each time the page is shown again, so a page
 * kept alive can still do what it used to do every time it was built (an entrance, a refresh).
 */
val LocalPageVisit = compositionLocalOf<Any> { Unit }

private data class PageVisit(val outer: Any, val count: Int)

/**
 * Pages that swap in place (the dock's destinations, a row of chips), each built once and then
 * kept: the one shown fades in over the one left, and pages not shown stay composed but aren't
 * placed, so they cost nothing to draw and nothing to come back to. The motion is the cross-fade
 * a swap had before ([enter] / [exit] alphas; [slide] a fraction of the width the pages drift by,
 * toward the side the new page sits; [resize] the height following the shown page), and like
 * everything else it picks up from wherever it is when the target changes again.
 */
@Composable
fun <T : Any> KeptPages(
  target: T,
  modifier: Modifier = Modifier,
  enter: FiniteAnimationSpec<Float>,
  exit: FiniteAnimationSpec<Float>,
  order: (T) -> Int = { 0 },
  slide: Float = 0f,
  resize: FiniteAnimationSpec<Float>? = null,
  label: String = "kept-pages",
  content: @Composable (T) -> Unit,
) {
  val kept = remember { mutableListOf<T>() }
  if (target !in kept) kept += target
  val visits = remember { HashMap<T, Int>() }
  val last = remember { arrayOfNulls<Any>(1) }
  if (last[0] != target) {
    visits[target] = (visits[target] ?: 0) + 1
    last[0] = target
  }
  val outerVisit = LocalPageVisit.current
  val outerShown = LocalPageShown.current
  val route = LocalRouteAnimation.current
  val outerActive = LocalPageActive.current
  // Only the page shown answers taps: one fading out beneath it takes none (see LocalPageActive).
  val actives = remember { HashMap<T, androidx.compose.runtime.MutableState<Boolean>>() }
  val transition = updateTransition(target, label)
  // The page whose shared elements (search's glyph) take part in shared motion: the one last
  // settled on. Handing it over waits for the swap to settle: the page left lets go on one frame,
  // and the page shown takes it up on the next.
  var sharing by remember { mutableStateOf<T?>(target) }
  val settled = transition.currentState
  LaunchedEffect(settled) {
    if (sharing == settled) return@LaunchedEffect
    sharing = null
    withFrameNanos {}
    sharing = settled
  }
  val alphas = remember { HashMap<T, State<Float>>() }
  val shifts = remember { HashMap<T, State<Float>>() }
  val glide = remember { spring<Float>(dampingRatio = 1f, stiffness = 300f) }
  val height = remember { Animatable(-1f) }
  var goal by remember { mutableIntStateOf(-1) }
  if (resize != null)
    LaunchedEffect(goal) {
      if (goal < 0) return@LaunchedEffect
      if (height.value < 0f) height.snapTo(goal.toFloat()) else height.animateTo(goal.toFloat(), resize)
    }
  Layout(
    content = {
      kept.forEach { page ->
        key(page) {
          alphas[page] = transition.animateFloat({ if (targetState == page) enter else exit }, label = "$label-alpha") { if (it == page) 1f else 0f }
          if (slide != 0f)
            shifts[page] =
              transition.animateFloat({ glide }, label = "$label-shift") {
                when {
                  it == page -> 0f
                  order(page) < order(it) -> -slide
                  else -> slide
                }
              }
          val shown = page == target
          val active = actives.getOrPut(page) { mutableStateOf(true) }
          active.value = outerActive.value && shown
          androidx.compose.foundation.layout.Box(Modifier.layoutId(page)) {
            // Only the page shown takes part in shared motion: a kept page's search button would
            // otherwise answer for the same key from behind it.
            CompositionLocalProvider(
              LocalPageShown provides (outerShown && shown),
              LocalPageActive provides active,
              LocalPageVisit provides PageVisit(outerVisit, visits[page] ?: 0),
              LocalRouteAnimation provides if (page == sharing) route else null,
            ) {
              content(page)
            }
          }
        }
      }
    },
    modifier = modifier,
  ) { measurables, constraints ->
    val placeables = measurables.map { it.layoutId to it.measure(constraints) }
    val shown = placeables.firstOrNull { it.first == target }?.second
    val width = shown?.width ?: constraints.minWidth
    val natural = shown?.height ?: constraints.minHeight
    val reported =
      if (resize == null) natural
      else {
        goal = natural
        if (height.value < 0f) natural else height.value.roundToInt()
      }
    layout(width, reported.coerceIn(constraints.minHeight, constraints.maxHeight)) {
      // The page arriving draws over the one leaving; pages fully faded out aren't placed at all.
      val ordered = placeables.filter { it.first != target } + placeables.filter { it.first == target }
      ordered.fastForEach { (id, placeable) ->
        @Suppress("UNCHECKED_CAST") val page = id as T
        val alpha = alphas[page] ?: return@fastForEach
        if (page != target && alpha.value <= 0f) return@fastForEach
        val shift = shifts[page]
        placeable.placeWithLayer(0, 0) {
          this.alpha = alpha.value
          if (shift != null) translationX = shift.value * size.width
        }
      }
    }
  }
}
