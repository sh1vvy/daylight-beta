package com.sh1vvy.daylight.next

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import com.sh1vvy.daylight.next.design.Motion
import kotlinx.coroutines.delay

/**
 * A shelf's entrance (featured artists, more by, similar records): the first time it comes on
 * screen its tiles rise in one after another, a touch smaller and from slightly to the right,
 * on the page's settle spring. Once per visit to the page; scrolling back to it shows it as is.
 */
internal class ShelfArrival(val seen: MutableState<Boolean>, val played: MutableState<Boolean>, val reduced: Boolean)

@Composable
internal fun rememberShelfArrival(key: String): ShelfArrival {
  val played = rememberSaveable(key) { mutableStateOf(false) }
  val seen = remember(key) { mutableStateOf(false) }
  return ShelfArrival(seen, played, LocalReducedMotion.current)
}

/** On the shelf itself: notices when its top first reaches the screen. */
@Composable
internal fun Modifier.watchArrival(arrival: ShelfArrival): Modifier {
  val height = LocalWindowInfo.current.containerSize.height
  return if (arrival.seen.value || arrival.played.value) this
  else onGloballyPositioned { if (it.boundsInWindow().top < height) arrival.seen.value = true }
}

/** On each tile, with its place in the row. */
@Composable
internal fun Modifier.arriving(arrival: ShelfArrival, index: Int): Modifier {
  val done = arrival.played.value || arrival.reduced
  val shown = remember { Animatable(if (done) 1f else 0f) }
  LaunchedEffect(arrival.seen.value) {
    if (arrival.seen.value && shown.value < 1f) {
      delay(index.coerceAtMost(ArrivalMaxTiles).toLong() * ArrivalStaggerMs)
      shown.animateTo(1f, Motion.settle())
      arrival.played.value = true
    }
  }
  return graphicsLayer {
    val p = shown.value
    alpha = p
    val s = .92f + .08f * p
    scaleX = s
    scaleY = s
    translationX = (1f - p) * 28.dp.toPx()
  }
}

private const val ArrivalStaggerMs = 45L
private const val ArrivalMaxTiles = 6
