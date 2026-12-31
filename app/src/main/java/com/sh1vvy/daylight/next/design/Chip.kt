// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.animation.togetherWith
import kotlinx.coroutines.launch
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A filter chip, the one way chips look in Daylight: the chosen one is a filled pill, the rest are
 * just words. No outlines and no grey pills behind every option, which on a black screen read as
 * borders and crowd the row.
 */
@Composable
fun DaylightChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val fill by animateColorAsState(if (selected) c.text else Color.Transparent, tween(150), label = "chip-fill")
  val ink by animateColorAsState(if (selected) c.background else c.muted, tween(150), label = "chip-ink")
  Box(
    modifier
      .height(38.dp)
      .background(fill, DaylightShape.Capsule)
      .semantics { this.selected = selected }
      .pressable(role = Role.Tab, onClickLabel = label, onClick = onClick)
      .padding(horizontal = 16.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, color = ink, style = MaterialTheme.typography.labelLarge)
  }
}

/**
 * A row of chips with one pill that travels to the chosen one. The edge heading for the new chip
 * leads and the other follows, so the pill stretches a little on its way and settles.
 */
@Composable
fun DaylightChipRow(
  labels: List<String>,
  selected: Int,
  modifier: Modifier = Modifier,
  tag: (Int) -> String = { "chip-$it" },
  /** A chip's own type, for the one that's set apart (Discover's daylight.fm); null = the row's. */
  styleOf: (Int) -> androidx.compose.ui.text.TextStyle? = { null },
  contentOf: (@Composable (Int, Color) -> Unit)? = null,
  /** A chip whose pill is its own colour when chosen (daylight.fm's Sun), and the ink on it; null = the row's. */
  pillOf: (Int) -> Pair<Color, Color>? = { null },
  onChipPlaced: (Int, androidx.compose.ui.geometry.Rect) -> Unit = { _, _ -> },
  onSelect: (Int) -> Unit,
) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val edges = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
  val left = remember { Animatable(0f) }
  val right = remember { Animatable(0f) }
  var placed by remember { mutableStateOf(false) }
  val target = edges[selected]
  val own = pillOf(selected)
  // The pill takes the chosen chip's own colour as it travels there.
  val pillColor by animateColorAsState(own?.first ?: c.text, tween(if (reduced) 0 else 220), label = "chip-pill")
  LaunchedEffect(selected, target) {
    val (l, r) = target ?: return@LaunchedEffect
    if (!placed || reduced) {
      left.snapTo(l)
      right.snapTo(r)
      placed = true
      return@LaunchedEffect
    }
    val rightward = l > left.value
    launch { left.animateTo(l, spring(dampingRatio = .82f, stiffness = if (rightward) 260f else 620f)) }
    launch { right.animateTo(r, spring(dampingRatio = .82f, stiffness = if (rightward) 620f else 260f)) }
  }
  Box(modifier.selectableGroup()) {
    if (placed) {
      Box(
        Modifier.layout { measurable, constraints ->
            val width = (right.value - left.value).roundToInt().coerceAtLeast(0)
            val placeable = measurable.measure(Constraints.fixed(width, 38.dp.roundToPx()))
            layout(constraints.minWidth, placeable.height) { placeable.place(left.value.roundToInt(), 0) }
          }
          .background(pillColor, DaylightShape.Capsule)
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      labels.forEachIndexed { index, label ->
        val chosen = index == selected
        val ink by animateColorAsState(if (chosen) pillOf(index)?.second ?: c.background else c.muted, tween(if (reduced) 0 else 180), label = "chip-ink")
        Box(
          Modifier.height(38.dp)
            .onPlaced {
              edges[index] = it.positionInParent().x to it.positionInParent().x + it.size.width
              onChipPlaced(index, it.boundsInRoot())
            }
            .semantics { this.selected = chosen }
            .pressable(role = Role.Tab, onClickLabel = label) { onSelect(index) }
            .padding(horizontal = 16.dp)
            .testTag(tag(index)),
          contentAlignment = Alignment.Center,
        ) {
          if (contentOf != null) {
            contentOf(index, ink)
          } else {
            Text(label, color = ink, style = styleOf(index) ?: MaterialTheme.typography.labelLarge)
          }
        }
      }
    }
  }
}

/**
 * What's under a row of chips changing: the new content drifts in from the side the pill moved
 * toward as the old drifts out the other way, both fading. Reduced motion is a plain cross-fade.
 */
fun chipSwap(forward: Boolean, reduced: Boolean): androidx.compose.animation.ContentTransform {
  if (reduced) return androidx.compose.animation.fadeIn(tween(150)) togetherWith androidx.compose.animation.fadeOut(tween(150))
  val glide = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 1f, stiffness = 300f)
  val sign = if (forward) 1 else -1
  return androidx.compose.animation.ContentTransform(
    androidx.compose.animation.slideInHorizontally(glide) { sign * it / 6 } + androidx.compose.animation.fadeIn(tween(220, delayMillis = 60)),
    androidx.compose.animation.slideOutHorizontally(glide) { -sign * it / 6 } + androidx.compose.animation.fadeOut(tween(140)),
    sizeTransform = androidx.compose.animation.SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 300f) },
  )
}
