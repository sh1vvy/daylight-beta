// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.searchGlyph
import kotlin.math.roundToInt

/**
 * Where search's button sits on each tab. Each tab marks its spot with [SearchSlot]; one button
 * ([FloatingSearch]) travels between the spots as you change tabs, so it's the same object on
 * Home, Discover and Library rather than three copies.
 */
internal class SearchSlots {
  val spots = mutableStateMapOf<Destination, Offset>()

  /** True while the single button is showing; the spots then draw nothing themselves. */
  var floating by mutableStateOf(true)

  /** True while search has stepped aside (offline); the spots stay empty too. */
  var away by mutableStateOf(false)
}

internal val LocalSearchSlots = staticCompositionLocalOf<SearchSlots?> { null }

private val ButtonSize = 44.dp

/**
 * A tab's spot for the search button. It holds the space, reports where it is (following the
 * page as it scrolls), and its glyph is what flies to the search field and back: while search
 * moves the glyph is drawn here, and it hands back to the travelling button once search has landed.
 */
@Composable
internal fun SearchSlot(destination: Destination, modifier: Modifier = Modifier) {
  val slots = LocalSearchSlots.current
  val c = LocalDaylightColors.current
  Box(
    modifier
      .size(ButtonSize)
      .onGloballyPositioned { slots?.spots?.set(destination, it.positionInRoot()) }
      .searchGlyph()
      .graphicsLayer { alpha = if (slots?.floating == true || slots?.away == true) 0f else 1f }
      .clip(DaylightShape.Sun),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.Search, null, Modifier.size(25.dp), tint = c.text)
  }
}

/**
 * The one search button. It springs from spot to spot when the tab changes (glide), and follows
 * a spot exactly while its page scrolls.
 */
@Composable
internal fun FloatingSearch(destination: Destination, visible: Boolean, origin: Offset, reduced: Boolean, onSearch: () -> Unit, away: Boolean = false) {
  val slots = LocalSearchSlots.current ?: return
  val c = LocalDaylightColors.current
  // Offline there's nothing to search: the button shrinks away where it is, and grows back.
  val here by androidx.compose.animation.core.animateFloatAsState(if (away) 0f else 1f, if (reduced) androidx.compose.animation.core.snap() else spring(.8f, 380f), label = "search-away")
  SideEffect { slots.away = away }
  // A tab opened for the first time hasn't placed its spot yet: hold where we are until it has.
  val spot = slots.spots[destination]
  var last by remember { mutableStateOf<Offset?>(null) }
  val target = spot?.minus(origin) ?: last
  SideEffect { slots.floating = visible && target != null }
  if (target == null) return
  SideEffect { last = target }
  val position = remember { Animatable(target, Offset.VectorConverter) }
  // The tab whose spot the button last settled on: a new tab's spot (once it's placed) is glided
  // to; the same tab's spot moving (its page scrolling) is followed exactly.
  var settledFor by remember { mutableStateOf(destination) }
  val known = spot != null
  LaunchedEffect(target, destination, known) {
    if (known && destination != settledFor) {
      settledFor = destination
      if (reduced) position.snapTo(target) else position.animateTo(target, spring(1f, 260f))
    } else if (position.isRunning) position.animateTo(target, spring(1f, 260f))
    else position.snapTo(target)
  }
  if (!visible || (away && here == 0f)) return
  Box(
    Modifier.offset { IntOffset(position.value.x.roundToInt(), position.value.y.roundToInt()) }
      .size(ButtonSize)
      .graphicsLayer {
        alpha = here.coerceIn(0f, 1f)
        scaleX = .6f + .4f * here
        scaleY = .6f + .4f * here
      }
      .clip(DaylightShape.Sun)
      .then(if (away) Modifier else Modifier.pressable(onClickLabel = "Search", onClick = onSearch))
      .testTag("open-search"),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.Search, null, Modifier.size(25.dp), tint = c.text)
  }
}
