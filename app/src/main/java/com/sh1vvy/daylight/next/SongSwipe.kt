// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.*
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.launch

/**
 * A song row you can swipe. From the left (towards the right) takes it out of the list
 * ([onRemove]; null where you can't); from the right (towards the left) adds it to the queue.
 * The row follows the finger; what the swipe will do shows underneath, lighting up with a tick
 * once it's far enough (35% of the width, or a fast fling). Released, a removal carries on off the
 * edge, a queue add springs home with a check; anything short of it settles back. A direction
 * that does nothing gives a little and no more.
 */
@Composable
internal fun SwipeSongRow(
  onRemove: (() -> Unit)?,
  onQueue: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val haptics = LocalHapticFeedback.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val offset = remember { Animatable(0f) }
  var width by remember { mutableIntStateOf(1) }
  var armed by remember { mutableStateOf(0) }
  var queued by remember { mutableStateOf(false) }
  val currentRemove by rememberUpdatedState(onRemove)
  val currentQueue by rememberUpdatedState(onQueue)
  val fling = with(density) { 1100.dp.toPx() }
  val give = with(density) { 28.dp.toPx() }
  Box(modifier.fillMaxWidth().onSizeChanged { width = it.width.coerceAtLeast(1) }) {
    // Underneath: the action on the side the row has moved away from.
    val x = offset.value
    if (x != 0f) {
      val towardsRemove = x > 0
      val progress = (abs(x) / (width * .35f)).coerceIn(0f, 1f)
      val lit by animateFloatAsState(if (armed != 0) 1f else 0f, spring(.6f, 500f), label = "lit")
      Box(
        Modifier.matchParentSize()
          .padding(horizontal = 8.dp, vertical = 2.dp)
          .graphicsLayer { alpha = progress }
          .background(lerp(c.surface, c.surfaceHigh, lit), RoundedCornerShape(18.dp))
          .padding(horizontal = 20.dp),
        contentAlignment = if (towardsRemove) Alignment.CenterStart else Alignment.CenterEnd,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          val tint = lerp(c.muted, if (towardsRemove) c.text else Sun, lit)
          val glyph = if (towardsRemove) Icons.Rounded.RemoveCircleOutline else if (queued) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.QueueMusic
          val label = if (towardsRemove) "Remove" else if (queued) "Queued" else "Queue"
          if (!towardsRemove) Text(label, style = tileTitle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = tint)
          Icon(glyph, null, Modifier.size(24.dp).graphicsLayer { val k = .85f + .25f * lit; scaleX = k; scaleY = k }, tint = tint)
          if (towardsRemove) Text(label, style = tileTitle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = tint)
        }
      }
    }
    Box(
      Modifier.graphicsLayer {
          translationX = offset.value
          // Corners round in as the row lifts off its place.
          val lift = (abs(offset.value) / (width * .1f)).coerceIn(0f, 1f)
          shape = RoundedCornerShape(18.dp * lift)
          clip = lift > 0f
        }
        .background(if (offset.value != 0f) c.background else androidx.compose.ui.graphics.Color.Transparent)
        .pointerInput(Unit) {
          val tracker = VelocityTracker()
          detectHorizontalDragGestures(
            onDragStart = {
              tracker.resetTracking()
              queued = false
            },
            onDragCancel = { scope.launch { offset.animateTo(0f, spring(.92f, 240f)) }; armed = 0 },
            onDragEnd = {
              val velocity = tracker.calculateVelocity().x
              val x = offset.value
              val far = abs(x) > width * .35f || (abs(velocity) > fling && sign(velocity) == sign(x))
              armed = 0
              scope.launch {
                when {
                  far && x > 0 && currentRemove != null -> {
                    // Carries on off the edge with the finger's speed, then the list closes over it.
                    if (reduced) offset.snapTo(width.toFloat()) else offset.animateTo(width.toFloat(), spring(1f, 400f), velocity.coerceAtLeast(0f))
                    currentRemove?.invoke()
                    offset.snapTo(0f)
                  }
                  far && x < 0 -> {
                    currentQueue()
                    queued = true
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    // Home with a little bounce, the check showing as it goes.
                    offset.animateTo(0f, if (reduced) tween(150) else spring(.62f, 380f), velocity)
                    queued = false
                  }
                  else -> offset.animateTo(0f, spring(.92f, 240f), velocity)
                }
              }
            },
          ) { change, dx ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            val next = offset.value + dx
            val allowed = if (next > 0) currentRemove != null else true
            // Where nothing would happen, the row gives a little and stops.
            val target = if (allowed) next else (next.sign * minOf(abs(next) * .2f, give))
            val now = when {
              !allowed -> 0
              abs(target) > width * .35f -> target.sign.toInt()
              else -> 0
            }
            if (now != armed) {
              if (now != 0) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
              armed = now
            }
            scope.launch { offset.snapTo(target) }
          }
        }
    ) { content() }
  }
}

/**
 * A row on its way out: the song's place closes to a slim line that says so, with Undo, until the
 * removal is sent. [removed] swaps between the two with the row's height easing between them.
 */
@Composable
internal fun RemovableRow(removed: Boolean, title: String, onUndo: () -> Unit, row: @Composable () -> Unit) {
  // Most rows are never removed: they're just the row, and the swap is set up (from the row as it
  // is) only once one is, so a list of rows doesn't pay for a transition each as it's built.
  val swap = remember { arrayOfNulls<androidx.compose.animation.core.MutableTransitionState<Boolean>>(1) }
  if (removed && swap[0] == null) swap[0] = androidx.compose.animation.core.MutableTransitionState(false)
  val state = swap[0]
  if (state == null) {
    row()
    return
  }
  state.targetState = removed
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  androidx.compose.animation.core.rememberTransition(state, label = "removed-row").AnimatedContent(
    transitionSpec = {
      (fadeIn(tween(if (reduced) 0 else 180, if (reduced) 0 else 120)) togetherWith fadeOut(tween(if (reduced) 0 else 90)))
        .using(SizeTransform(clip = true) { _, _ -> if (reduced) tween(0) else spring(.92f, 240f) })
    },
  ) { gone ->
    if (!gone) row()
    else
      Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = Space.page, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Removed “$title”", Modifier.weight(1f), style = tileSubtitle.copy(fontSize = 14.sp), color = c.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Box(Modifier.heightIn(min = 48.dp).pressable(onClickLabel = "Undo", onClick = onUndo).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
          Text("Undo", style = tileTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = c.sunText)
        }
      }
  }
}
