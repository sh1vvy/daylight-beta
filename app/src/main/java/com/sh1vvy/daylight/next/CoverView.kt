// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * The cover on its own. It grows out of the player's sleeve ([from], window coordinates) into a
 * full-width square on the artwork's own colour; pinch or double-tap to zoom, drag to look
 * around. Dragging down at rest pulls it back toward the sleeve and, past a point or with a
 * flick, it settles there; a tap or Back does the same.
 */
@Composable
internal fun CoverView(open: Boolean, artwork: String?, from: Rect, background: Color, reduced: Boolean, onClose: () -> Unit) {
  val progress = remember { Animatable(0f) }
  val pull = remember { Animatable(0f) }
  var scale by remember { mutableFloatStateOf(1f) }
  var pan by remember { mutableStateOf(Offset.Zero) }
  val scope = rememberCoroutineScope()
  val close by rememberUpdatedState(onClose)
  LaunchedEffect(open) {
    if (open) {
      scale = 1f
      pan = Offset.Zero
      pull.snapTo(0f)
    }
    progress.animateTo(if (open) 1f else 0f, if (reduced) tween(150) else spring(.92f, 240f))
  }
  if (!open && progress.value == 0f) return
  val context = LocalContext.current
  val request = remember(artwork) { artworkAt(artwork, LARGE_ARTWORK_PX)?.let { artworkRequest(context, it, LARGE_ARTWORK_PX) } }
  Popup(
    popupPositionProvider = WholeWindow,
    onDismissRequest = onClose,
    // Closing, the cover is only folding back into the sleeve: touches and focus go back to the app
    // at once rather than after the spring has settled.
    properties = if (open) PopupProperties(focusable = true, clippingEnabled = false) else ClosingPopup,
  ) {
    Layout(
      content = {
        AsyncImage(
          request ?: artwork,
          null,
          Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = pan.x
            translationY = pan.y
          },
          contentScale = ContentScale.Crop,
        )
      },
      modifier =
        Modifier.fillMaxSize()
          .semantics { onClick("Close artwork") { close(); true } }
          .drawBehind {
            // The colour comes in with the open and gives way as the cover is pulled home.
            val fade = progress.value * (1f - (abs(pull.value) / (size.height * .4f))).coerceIn(0f, 1f)
            drawRect(background.copy(alpha = fade))
          }
          .pointerInput(Unit) {
            detectTapGestures(
              onTap = { close() },
              onDoubleTap = { at ->
                // Zoom in on the spot tapped; a second double tap goes back.
                if (scale > 1.01f) {
                  scale = 1f
                  pan = Offset.Zero
                } else {
                  scale = 2.5f
                  pan = (Offset(size.width / 2f, size.height / 2f) - at) * 1.5f
                }
              },
            )
          }
          .pointerInput(Unit) {
            val tracker = VelocityTracker()
            awaitEachGesture {
              awaitFirstDown(requireUnconsumed = false)
              tracker.resetTracking()
              var pulling = false
              do {
                val event = awaitPointerEvent()
                val zoom = event.calculateZoom()
                val move = event.calculatePan()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.size > 1 || scale > 1.01f) {
                  // Pinch and look around; the cover never zooms out past its full width.
                  scale = (scale * zoom).coerceIn(1f, 4f)
                  val limit = Offset(size.width * (scale - 1) / 2, size.width * (scale - 1) / 2)
                  pan = Offset((pan.x + move.x).coerceIn(-limit.x, limit.x), (pan.y + move.y).coerceIn(-limit.y, limit.y))
                  if (scale <= 1.01f) pan = Offset.Zero
                  event.changes.forEach { if (it.positionChanged()) it.consume() }
                } else if (pressed.size == 1 && (pulling || abs(move.y) > abs(move.x))) {
                  pulling = true
                  val change = pressed.first()
                  tracker.addPosition(change.uptimeMillis, change.position)
                  scope.launch { pull.snapTo(pull.value + move.y) }
                  change.consume()
                }
              } while (event.changes.any { it.pressed })
              if (pulling) {
                val velocity = tracker.calculateVelocity().y
                if (abs(pull.value) > 120.dp.toPx() || abs(velocity) > 1200.dp.toPx()) close()
                else scope.launch { pull.animateTo(0f, spring(.92f, 240f), velocity) }
              }
            }
          },
    ) { measurables, constraints ->
      val width = constraints.maxWidth.toFloat()
      val height = constraints.maxHeight.toFloat()
      val side = min(width, height)
      val full = Rect(Offset((width - side) / 2, (height - side) / 2), androidx.compose.ui.geometry.Size(side, side))
      val p = progress.value
      // Pulled down, the cover shrinks a little as it heads home, following the finger.
      val shrink = 1f - (abs(pull.value) / height * .5f).coerceIn(0f, .4f)
      val target = Rect(
        full.center.x - side * shrink / 2,
        full.center.y - side * shrink / 2 + pull.value,
        full.center.x + side * shrink / 2,
        full.center.y + side * shrink / 2 + pull.value,
      )
      val rect = if (reduced) target else Rect(lerp(from.left, target.left, p), lerp(from.top, target.top, p), lerp(from.right, target.right, p), lerp(from.bottom, target.bottom, p))
      val image = measurables[0].measure(Constraints.fixed(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)))
      layout(constraints.maxWidth, constraints.maxHeight) { image.place(rect.left.roundToInt(), rect.top.roundToInt()) }
    }
  }
}

/** The popup while the cover folds home: drawn, but neither focusable nor touchable. */
private val ClosingPopup =
  PopupProperties(
    flags =
      android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    dismissOnBackPress = false,
    dismissOnClickOutside = false,
  )
