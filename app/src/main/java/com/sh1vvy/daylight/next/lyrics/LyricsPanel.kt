// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.lyrics

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sh1vvy.daylight.core.Lyrics
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.player.PlayerColors
import kotlinx.coroutines.delay

sealed interface LyricsUi {
  data object Loading : LyricsUi

  data class Ready(val lyrics: Lyrics) : LyricsUi

  data object Missing : LyricsUi

  data object Failed : LyricsUi
}

@Composable
internal fun LyricsPanel(
  ui: LyricsUi,
  position: () -> Long,
  colors: PlayerColors,
  visible: Boolean,
  reduced: Boolean,
  onSeek: (Long) -> Unit,
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Crossfade(ui, modifier, animationSpec = tween(if (reduced) 0 else 260), label = "lyrics-state") { state ->
    when (state) {
      is LyricsUi.Ready -> LyricsView(state.lyrics, position, colors, visible, reduced, onSeek, Modifier.fillMaxSize())
      LyricsUi.Loading -> {
        // Say nothing for a quick answer; only a slow one earns a message.
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
          delay(600)
          slow = true
        }
        if (slow) Message("Finding lyrics…", colors)
      }
      LyricsUi.Missing -> Message("No lyrics for this song", colors)
      LyricsUi.Failed ->
        Message("Couldn't load lyrics", colors) {
          Box(
            Modifier.padding(top = 16.dp)
              .heightIn(min = 48.dp)
              .pressable(onClickLabel = "Try loading lyrics again", onClick = onRetry),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              "Try again",
              Modifier.background(colors.ink.copy(alpha = .1f), DaylightShape.Capsule)
                .padding(horizontal = 18.dp, vertical = 9.dp),
              color = colors.ink,
              style = MaterialTheme.typography.labelLarge,
            )
          }
        }
    }
  }
}

@Composable
private fun Message(text: String, colors: PlayerColors, extra: @Composable () -> Unit = {}) {
  Column(
    Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(text, color = colors.muted, style = MaterialTheme.typography.titleMedium)
    extra()
  }
}
