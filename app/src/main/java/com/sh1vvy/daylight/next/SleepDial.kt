// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.rememberFirmTap
import com.sh1vvy.daylight.player.PlayerColors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val MAX_MINUTES = 120
private const val STEP = 5

/**
 * The sleep timer: a horizontal dial in the timeline's language (the strip moves, the marker
 * stays), 0 to 2 hours in 5-minute steps, a tick felt at each step and a firmer one every quarter
 * hour. A fling carries it on and it settles on a step. Above it, how long and the time it pauses;
 * below, "End of song" and Start (or Turn off once it's back at zero).
 */
@Composable
internal fun SleepTimerPage(sleepAt: Long?, now: Long, colors: PlayerColors, onSet: (Int) -> Unit) {
  val context = LocalContext.current
  val initial = remember {
    if (sleepAt != null && sleepAt > 0) (((sleepAt - now) / 60_000f) / STEP).roundToInt().times(STEP).coerceIn(0, MAX_MINUTES).toFloat()
    else 30f
  }
  val minutes = remember { Animatable(initial) }
  val chosen = (minutes.value / STEP).roundToInt() * STEP
  val scope = rememberCoroutineScope()
  val tick = rememberFirmTap(.45f)
  val quarter = rememberFirmTap(1f)
  var lastStep by remember { mutableIntStateOf((initial / STEP).toInt()) }
  LaunchedEffect(minutes) {
    snapshotFlow { floor(minutes.value / STEP + .5f).toInt() }.collect { step ->
      if (step != lastStep) {
        lastStep = step
        if ((step * STEP) % 15 == 0) quarter() else tick()
      }
    }
  }
  val density = androidx.compose.ui.platform.LocalDensity.current
  val pxPerMinute = with(density) { 3.dp.toPx() }
  val measurer = rememberTextMeasurer()
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.muted)

  Column(Modifier.fillMaxWidth().padding(horizontal = MenuInset)) {
    Row(verticalAlignment = Alignment.Bottom) {
      Text(sleepLength(chosen), color = colors.ink, fontSize = 30.sp, lineHeight = 34.sp)
      Spacer(Modifier.weight(1f))
      if (chosen > 0)
        Text(
          "Pauses at " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now + chosen * 60_000L)),
          color = colors.muted,
          style = MaterialTheme.typography.bodyMedium,
        )
    }
    Spacer(Modifier.height(10.dp))
    Canvas(
      Modifier.fillMaxWidth()
        .height(64.dp)
        .semantics {
          contentDescription = "Sleep timer length"
          progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(chosen.toFloat(), 0f..MAX_MINUTES.toFloat(), MAX_MINUTES / STEP - 1)
          setProgress { target ->
            scope.launch { minutes.snapTo(((target / STEP).roundToInt() * STEP).toFloat().coerceIn(0f, MAX_MINUTES.toFloat())) }
            true
          }
        }
        .draggable(
          rememberDraggableState { delta ->
            scope.launch { minutes.snapTo((minutes.value - delta / pxPerMinute).coerceIn(0f, MAX_MINUTES.toFloat())) }
          },
          Orientation.Horizontal,
          onDragStarted = { minutes.stop() },
          onDragStopped = { velocity ->
            // A fling carries on a little, then settles on the nearest step with no bounce.
            val carried = minutes.value - velocity / pxPerMinute * .18f
            val target = ((carried / STEP).roundToInt() * STEP).toFloat().coerceIn(0f, MAX_MINUTES.toFloat())
            minutes.animateTo(target, spring(1f, 200f), -velocity / pxPerMinute)
          },
        )
    ) {
      val center = size.width / 2
      val mid = size.height * .38f
      for (m in 0..MAX_MINUTES step STEP) {
        val x = center + (m - minutes.value) * pxPerMinute
        if (x < -40f || x > size.width + 40f) continue
        // Ticks fade toward the edges, so the strip has no hard ends.
        val edge = (1f - abs(x - center) / center).coerceIn(0f, 1f)
        val major = m % 15 == 0
        val h = (if (major) 22.dp else 12.dp).toPx()
        drawRoundRect(
          colors.ink.copy(alpha = (if (major) .7f else .35f) * edge),
          Offset(x - 1.dp.toPx(), mid - h / 2),
          Size(2.dp.toPx(), h),
          CornerRadius(1.dp.toPx()),
        )
        if (m % 30 == 0) {
          val text = measurer.measure(dialLabel(m), labelStyle)
          drawText(text, topLeft = Offset(x - text.size.width / 2f, mid + 16.dp.toPx()), alpha = edge)
        }
      }
      // The marker stays put; the strip moves under it (as on the player's timeline).
      val markH = 30.dp.toPx()
      drawRoundRect(colors.accent, Offset(center - 1.5.dp.toPx(), mid - markH / 2), Size(3.dp.toPx(), markH), CornerRadius(1.5.dp.toPx()))
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      MenuChip("End of song", colors, selected = sleepAt == -1L) { onSet(-1) }
      // Running: one tap stops it, wherever the dial is.
      if (sleepAt != null) MenuChip("Turn off", colors) { onSet(0) }
      Spacer(Modifier.weight(1f))
      val label = if (chosen == 0) "Turn off" else if (sleepAt != null) "Update" else "Start"
      val enabled = chosen > 0 || sleepAt != null
      Box(
        Modifier.heightIn(min = 48.dp)
          .graphicsLayer { alpha = if (enabled) 1f else .4f }
          .background(colors.accent, DaylightShape.Capsule)
          .pressable(enabled = enabled, onClickLabel = label) { onSet(chosen) }
          .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(label, color = colors.onAccent, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}

/** "Off", "45 min", "1 h", "1 h 20 min". */
internal fun sleepLength(minutes: Int): String =
  when {
    minutes <= 0 -> "Off"
    minutes < 60 -> "$minutes min"
    minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "${minutes / 60} h ${minutes % 60} min"
  }

private fun dialLabel(minutes: Int): String =
  when {
    minutes == 0 -> "Off"
    minutes < 60 -> "${minutes}m"
    minutes % 60 == 0 -> "${minutes / 60}h"
    else -> "${minutes / 60}h${minutes % 60}"
  }
