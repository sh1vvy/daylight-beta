// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.player.PlayerColors
import kotlin.math.roundToInt

/** Places a popup over the whole window, so its content positions itself in window coordinates. */
internal object WholeWindow : PopupPositionProvider {
  override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
    IntOffset.Zero
}

/** One row: icon, label and an optional quiet note at the end (a time left, a count). */
@Composable
internal fun MenuRow(label: String, icon: ImageVector?, colors: PlayerColors, trailing: String? = null, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(onClickLabel = label, onClick = onClick).padding(horizontal = MenuInset),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (leading != null) {
      leading()
      Spacer(Modifier.width(14.dp))
    } else if (icon != null) {
      Icon(icon, null, Modifier.size(22.dp), tint = colors.ink)
      Spacer(Modifier.width(14.dp))
    }
    Text(label, Modifier.weight(1f), color = colors.ink, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (trailing != null) Text(trailing, color = colors.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
  }
}

/**
 * Every row, title and readout in the menu starts on one edge: the controls' own left edge (the
 * timeline's and the tiles'), nudged in just enough to sit optically inside the tiles' corners.
 */
internal val MenuInset = 6.dp

/** The widest a menu, sheet or dialog grows on a tablet: a hand's reach, never the screen's width. */
internal val MenuMax = 560.dp

/** A menu page's name; the header's ← (where ••• was) leads back. */
@Composable
internal fun MenuTitle(title: String, colors: PlayerColors) {
  Text(title, Modifier.padding(horizontal = MenuInset).heightIn(min = 40.dp).wrapContentHeight(Alignment.CenterVertically),
    color = colors.muted, style = MaterialTheme.typography.titleSmall)
}

/** The menu's pages swap in place with a short fade (150 ms); a long page scrolls inside. */
@Composable
internal fun <T> MenuPages(page: T, reduced: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.(T) -> Unit) {
  AnimatedContent(
    page,
    modifier,
    transitionSpec = {
      fadeIn(tween(if (reduced) 0 else 150, delayMillis = if (reduced) 0 else 60)) togetherWith fadeOut(tween(if (reduced) 0 else 90))
    },
    label = "menu-page",
  ) { shown ->
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().scrollFade(scroll).verticalScroll(scroll).padding(vertical = 4.dp)) { content(shown) }
  }
}

/** One of the menu's main actions: a tile in the transport buttons' language. Dim while it has nowhere to go. */
@Composable
internal fun MenuTile(label: String, icon: ImageVector, colors: PlayerColors, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
  Column(
    modifier
      .height(72.dp)
      .background(colors.container, androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .graphicsLayer { alpha = if (enabled) 1f else .4f },
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Icon(icon, null, Modifier.size(24.dp), tint = colors.ink)
    Spacer(Modifier.height(6.dp))
    Text(label, color = colors.ink, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A choice in a row of choices (the sleep timer's times); the chosen one wears the accent. */
@Composable
internal fun MenuChip(label: String, colors: PlayerColors, selected: Boolean = false, onClick: () -> Unit) {
  Box(
    Modifier.heightIn(min = 48.dp)
      .background(if (selected) colors.accent else colors.container, com.sh1vvy.daylight.next.design.DaylightShape.Capsule)
      .pressable(onClickLabel = label, onClick = onClick)
      .padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, color = if (selected) colors.onAccent else colors.ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
  }
}

/**
 * A scrolling page feathers out at whichever edge has more beyond it, so rows never meet a hard
 * cut line; at rest at the top there's no fade there at all.
 */
private fun Modifier.scrollFade(scroll: androidx.compose.foundation.ScrollState): Modifier =
  graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
      drawContent()
      val span = 28.dp.toPx()
      // Each fade grows in over the first few px of scroll instead of switching on.
      val top = (scroll.value / span).coerceIn(0f, 1f)
      val bottom = ((scroll.maxValue - scroll.value) / span).coerceIn(0f, 1f)
      drawRect(
        androidx.compose.ui.graphics.Brush.verticalGradient(
          0f to androidx.compose.ui.graphics.Color.Black.copy(alpha = 1f - top),
          span / size.height to androidx.compose.ui.graphics.Color.Black,
          1f - span / size.height to androidx.compose.ui.graphics.Color.Black,
          1f to androidx.compose.ui.graphics.Color.Black.copy(alpha = 1f - bottom),
        ),
        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
      )
    }

/**
 * The menu arriving in the controls' place, part by part from the top ([order]): each rises a
 * little into place and fades in a beat after the one above, once the controls have mostly left.
 */
internal fun Modifier.arrive(progress: () -> Float, order: Int): Modifier = graphicsLayer {
  val shown = ((progress() - .42f - order * .07f) / .45f).coerceIn(0f, 1f)
  alpha = shown
  translationY = (1f - shown) * 18.dp.toPx()
}

/**
 * Naming a new playlist without leaving the player: the name is typed in place, large, with the
 * accent caret; Done on the keyboard or Create makes it (with the song in it).
 */
@Composable
internal fun NewPlaylistField(colors: PlayerColors, onCreate: (String) -> Unit) {
  var name by remember { mutableStateOf("") }
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  // Focused once the page has faded in, so the keyboard rises with the field already in view.
  LaunchedEffect(Unit) {
    kotlinx.coroutines.delay(180)
    focus.requestFocus()
  }
  val style = MaterialTheme.typography.headlineSmall.copy(color = colors.ink)
  val create = { if (name.isNotBlank()) onCreate(name) }
  Column(Modifier.fillMaxWidth().padding(horizontal = MenuInset)) {
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
      if (name.isEmpty()) Text("Name", style = style.copy(color = colors.muted))
      androidx.compose.foundation.text.BasicTextField(
        name,
        { name = it.take(150) },
        Modifier.fillMaxWidth().focusRequester(focus),
        textStyle = style,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
        singleLine = true,
        keyboardOptions =
          androidx.compose.foundation.text.KeyboardOptions(
            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
          ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { create() }),
      )
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.ink.copy(alpha = .18f)))
    Spacer(Modifier.height(14.dp))
    Row {
      Spacer(Modifier.weight(1f))
      Box(
        Modifier.heightIn(min = 48.dp)
          .graphicsLayer { alpha = if (name.isNotBlank()) 1f else .4f }
          .background(colors.accent, com.sh1vvy.daylight.next.design.DaylightShape.Capsule)
          .pressable(enabled = name.isNotBlank(), onClickLabel = "Create playlist", onClick = create)
          .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text("Create", color = colors.onAccent, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}
