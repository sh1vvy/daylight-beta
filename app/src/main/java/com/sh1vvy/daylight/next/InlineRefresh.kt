// Copyright (C) 2026 sh1vvy. Original Daylight in-layout pull refresh.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

/** Consumes only unhandled downward drag at the child's top. No floating refresh layer. */
@Composable
internal fun InlineRefresh(
  refreshing: Boolean,
  onRefresh: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable () -> Unit,
) {
  val density = LocalDensity.current
  val threshold = with(density) { 88.dp.toPx() }
  var distance by remember { mutableFloatStateOf(0f) }
  val scope = rememberCoroutineScope()
  var settling by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  // While refreshing, the gap holds open enough for its line to sit clear of the status bar.
  val hold = threshold * .82f
  val firmTap = com.sh1vvy.daylight.next.design.rememberFirmTap(.9f)
  val isRefreshing by rememberUpdatedState(refreshing)
  val armed by remember { derivedStateOf { distance >= threshold && !isRefreshing } }
  LaunchedEffect(Unit) { snapshotFlow { armed }.collect { if (it) firmTap() } }
  val currentRefresh by rememberUpdatedState(onRefresh)
  val active by rememberUpdatedState(enabled && !refreshing)
  val connection =
    remember(threshold) {
      object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
          if (source != NestedScrollSource.UserInput || distance <= 0f || available.y >= 0f)
            return Offset.Zero
          settling?.cancel()
          val consumed = available.y.coerceAtLeast(-distance / .55f)
          distance = (distance + consumed * .55f).coerceAtLeast(0f)
          return Offset(0f, consumed)
        }

        override fun onPostScroll(
          consumed: Offset,
          available: Offset,
          source: NestedScrollSource,
        ): Offset {
          if (!active || source != NestedScrollSource.UserInput || available.y <= 0f)
            return Offset.Zero
          settling?.cancel()
          // Rubber band: the further it's pulled, the more it resists.
          val room = (1f - distance / (threshold * 1.8f)).coerceIn(0f, 1f)
          distance += available.y * .6f * room
          return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
          if (distance <= 0f) return Velocity.Zero
          val refresh = active && distance >= threshold
          if (refresh) currentRefresh()
          // Released: it springs (carrying the release speed) to a resting gap while refreshing,
          // or home otherwise, with a little give, never snapping.
          val from = distance
          settling?.cancel()
          settling =
            scope.launch {
              Animatable(from).animateTo(
                if (refresh) hold else 0f,
                spring(.78f, 220f),
                initialVelocity = available.y * .4f,
              ) { distance = value.coerceAtLeast(0f) }
            }
          return Velocity(0f, available.y)
        }
      }
    }
  // A pull that never turns into a refresh (nothing to do) doesn't leave the gap held open.
  LaunchedEffect(distance > 0f && !refreshing && settling?.isActive != true) {
    if (distance > 0f && !refreshing) {
      kotlinx.coroutines.delay(1_200)
      if (!refreshing && distance > 0f) {
        settling?.cancel()
        Animatable(distance).animateTo(0f, spring(.85f, 200f)) { distance = value.coerceAtLeast(0f) }
      }
    }
  }
  // When the refresh finishes, the gap closes on the same spring.
  LaunchedEffect(refreshing) {
    if (!refreshing && distance > 0f) {
      settling?.cancel()
      Animatable(distance).animateTo(0f, spring(.85f, 200f)) { distance = value.coerceAtLeast(0f) }
    }
  }
  Column(
    modifier.nestedScroll(connection).semantics {
      if (enabled)
        customActions =
          listOf(
            CustomAccessibilityAction("Refresh") {
              if (active) currentRefresh()
              true
            }
          )
    }
  ) {
    Box(
      Modifier.fillMaxWidth()
        .height(with(density) { distance.toDp() })
        .clipToBounds()
        .testTag("inline-refresh"),
      contentAlignment = Alignment.BottomCenter,
    ) {
      // No icon: the page itself pulls down, and a quiet line in the page's own colours says what
      // letting go will do; past the point, it says so and you feel a firm tap. Closed, nothing is
      // composed here: an idle breathing animation would ask for every frame while the page shows.
      if (distance > 0f) {
        val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
        val pulled = (distance / threshold).coerceIn(0f, 1f)
        val breathe =
          if (refreshing)
            rememberInfiniteTransition(label = "refresh-breathe").animateFloat(
              .45f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), androidx.compose.animation.core.RepeatMode.Reverse), label = "refresh-alpha")
          else null
        val words = when {
          refreshing -> "Refreshing"
          armed -> "Release to refresh"
          else -> "Pull to refresh"
        }
        Text(
          words,
          Modifier.padding(bottom = 14.dp).graphicsLayer { alpha = breathe?.value ?: pulled },
          color = if (armed || refreshing) c.text else c.muted,
          fontFamily = com.sh1vvy.daylight.next.design.AppFont,
          fontSize = 14.sp,
          fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        )
      }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
  }
}
