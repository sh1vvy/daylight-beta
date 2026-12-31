// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** One short note, with an optional action (e.g. "Retry"). */
data class Toast(val message: String, val action: String? = null, val onAction: () -> Unit = {}, val id: Long = System.nanoTime())

/** The queue of notes to show; the newest replaces whatever is showing. */
@Stable
class ToastState {
  var current by mutableStateOf<Toast?>(null)
    internal set

  fun show(message: String, action: String? = null, onAction: () -> Unit = {}) {
    current = Toast(message, action, onAction)
  }

  fun dismiss() {
    current = null
  }
}

/**
 * Daylight's note: a small rounded capsule in the dock's own colour that rises softly above the
 * floating player, says one thing in a line or two, and leaves on its own after a few seconds
 * (a little longer when it offers an action). Swipe it down to send it away sooner.
 */
@Composable
fun DaylightToastHost(state: ToastState, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  val toast = state.current
  LaunchedEffect(toast?.id) {
    val shown = toast ?: return@LaunchedEffect
    delay(if (shown.action != null) 6_000 else 3_500)
    if (state.current?.id == shown.id) state.dismiss()
  }
  AnimatedContent(
    toast,
    modifier,
    transitionSpec = {
      (slideInVertically(spring(.82f, 320f)) { it / 2 } + fadeIn(tween(220))) togetherWith
        (slideOutVertically(tween(220)) { it / 3 } + fadeOut(tween(180)))
    },
    contentAlignment = Alignment.BottomCenter,
    label = "toast",
  ) { shown ->
    if (shown == null) return@AnimatedContent
    Row(
      Modifier.padding(horizontal = 24.dp)
        .widthIn(max = 420.dp)
        .heightIn(min = 48.dp)
        .glow(androidx.compose.ui.graphics.Color.Black, alpha = .12f, spread = .7f)
        .background(c.dock, DaylightShape.Capsule)
        .pointerInput(shown.id) { detectVerticalDragGestures { _, drag -> if (drag > 8f) state.dismiss() } }
        .semantics { liveRegion = LiveRegionMode.Polite }
        .padding(start = 20.dp, end = if (shown.action != null) 6.dp else 20.dp)
        .testTag("toast"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        shown.message,
        Modifier.padding(vertical = 12.dp).weight(1f, fill = false),
        style = TextStyle(fontFamily = AppFont, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
        color = c.text,
        maxLines = 2,
      )
      shown.action?.let { label ->
        Box(
          Modifier.padding(start = 8.dp)
            .heightIn(min = 40.dp)
            .pressable(onClickLabel = label) {
              state.dismiss()
              shown.onAction()
            }
            .padding(horizontal = 14.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(label, style = TextStyle(fontFamily = AppFont, fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = c.sunText)
        }
      }
    }
  }
}
