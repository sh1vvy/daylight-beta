// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.playback.EqState
import com.sh1vvy.daylight.player.PlayerColors

/*
 * The player menu's way into the equalizer: the sound playing, switched in a tap, in the
 * player's own light. Shaping a sound happens on the full page in Settings.
 */

/** The menu's row: the sound playing by name, or plain "Sound" with the equalizer off. */
@Composable
internal fun SoundRow(colors: PlayerColors, onClick: () -> Unit) {
  val state by equalizerState()
  MenuRow(if (state.enabled) state.selected.name else "Sound", Icons.Rounded.GraphicEq, colors, onClick = onClick)
}

@Composable
internal fun SoundPage(colors: PlayerColors, onOpenEqualizer: () -> Unit) {
  val eq = (LocalContext.current.applicationContext as DaylightApp).equalizer
  val state by equalizerState()
  MenuTitle("Sound", colors)
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 52.dp)
      .pressable(onClickLabel = if (state.enabled) "Turn the equalizer off" else "Turn the equalizer on") { eq.setEnabled(!state.enabled) }
      .padding(horizontal = MenuInset)
      .testTag("sound-switch"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text("Equalizer", Modifier.weight(1f), color = colors.ink, style = MaterialTheme.typography.bodyLarge)
    MenuSwitch(state.enabled, colors)
  }
  // Every sound, Daylight's and yours; picking one turns the equalizer on.
  FlowRow(
    Modifier.fillMaxWidth().padding(horizontal = MenuInset).padding(top = 6.dp, bottom = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    state.profiles.forEach { profile ->
      MenuChip(profile.name, colors, selected = state.enabled && profile.id == state.selectedId) { eq.select(profile.id) }
    }
  }
  MenuRow("Shape the sound", Icons.Rounded.Tune, colors, onClick = onOpenEqualizer)
}

@Composable
private fun equalizerState() = (LocalContext.current.applicationContext as DaylightApp).equalizer.state.collectAsStateWithLifecycle<EqState>()

/** On/off in the player's light: Settings' switch, coloured from the artwork instead of the theme. */
@Composable
private fun MenuSwitch(on: Boolean, colors: PlayerColors) {
  val reduced = LocalReducedMotion.current
  val t by animateFloatAsState(if (on) 1f else 0f, if (reduced) tween(0) else spring(.7f, 500f), label = "menu-switch")
  val track by animateColorAsState(if (on) colors.accent else colors.container, tween(if (reduced) 0 else 180), label = "menu-switch-track")
  val knob by animateColorAsState(if (on) colors.onAccent else lerp(colors.container, colors.ink, .45f), tween(if (reduced) 0 else 180), label = "menu-switch-knob")
  Box(
    Modifier.size(52.dp, 32.dp).drawBehind {
      drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2f))
      val r = 12.dp.toPx()
      val inset = 4.dp.toPx() + r
      drawCircle(knob, r, Offset(inset + (size.width - inset * 2f) * t, size.height / 2f))
    }
  )
}
