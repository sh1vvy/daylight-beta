// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.auth

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.AppFont
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.pressable

internal val SignInVoice get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)

/** Errors on the sign-in pages: warm, readable on Night, never Material's red. */
internal val SignInWarning = Color(0xFFFFB8A0)

/** A full-width pill: the one primary action in accent, others on the raised surface. */
@Composable
internal fun SignInPill(
  label: String,
  modifier: Modifier = Modifier,
  strong: Boolean = false,
  enabled: Boolean = true,
  /** Tablet size: a taller target and slightly larger words. */
  tall: Boolean = false,
  onClick: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val fade by animateFloatAsState(if (enabled) 1f else .45f, label = "pill")
  Box(
    modifier
      .fillMaxWidth()
      .heightIn(min = if (tall) 64.dp else 56.dp)
      .alpha(fade)
      .background(if (strong) c.accent else c.surfaceHigh, DaylightShape.Capsule)
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .padding(horizontal = 22.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      label,
      style = SignInVoice.copy(fontSize = if (tall) 18.sp else 16.sp, fontWeight = FontWeight.SemiBold),
      color = if (strong) c.onAccent else c.text,
      maxLines = 1,
    )
  }
}

/** Small words that act: a 48dp target around quiet text. */
@Composable
internal fun SignInLink(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    modifier
      .heightIn(min = 48.dp)
      .alpha(if (enabled) 1f else .45f)
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, style = SignInVoice.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1)
  }
}

@Composable
internal fun SignInBack(onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    Modifier.size(48.dp).background(c.surface, DaylightShape.Sun).pressable(onClickLabel = "Back", onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", Modifier.size(22.dp), tint = c.text)
  }
}

/** A hairline that fills with the page load, in the accent. No Material indicator. */
@Composable
internal fun SignInProgress(progress: Float?, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  val shown by animateFloatAsState(progress ?: 0f, label = "load")
  Box(modifier.fillMaxWidth().height(2.dp).background(c.surface)) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(shown.coerceIn(0f, 1f)).background(c.accent))
  }
}
