// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.AccentFont
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.jam.JAM_SERVER
import com.sh1vvy.daylight.next.jam.JamLink
import com.sh1vvy.daylight.next.jam.JamState
import com.sh1vvy.daylight.player.PlayerColors
import kotlinx.coroutines.launch

// The player menu's Jam: rows on the main page, its own page with the code, Invite and Leave, and
// a page for typing someone else's code.

internal val JamState?.inOne: Boolean
  get() = this != null && link != JamLink.ENDED

/** Start a Jam, or step into the one you're in. */
@Composable
internal fun JamRow(jam: JamState?, colors: PlayerColors, onClick: () -> Unit) {
  val partner = jam?.partner
  val label =
    when {
      !jam.inOne -> "Start a Jam"
      partner != null -> "Jam with ${partner.name}"
      else -> "Jam"
    }
  val note =
    when {
      !jam.inOne -> null
      jam!!.link != JamLink.LIVE -> "Connecting"
      partner == null -> "Waiting"
      else -> null
    }
  MenuRow(label, Icons.Rounded.Groups, colors, note, onClick = onClick)
}

@Composable
internal fun JamPage(jam: JamState?, starting: Boolean, colors: PlayerColors, onInvite: () -> Unit, onLeave: () -> Unit) {
  MenuTitle("Jam", colors)
  if (!jam.inOne) {
    Text(
      if (starting) "Starting…" else "Not in a Jam",
      Modifier.padding(horizontal = MenuInset),
      color = colors.muted,
      style = MaterialTheme.typography.bodyLarge,
    )
    return
  }
  val partner = jam!!.partner
  // The code, large and spaced, so it can be read out across a room.
  Text(
    jam.code.chunked(3).joinToString(" "),
    Modifier.padding(horizontal = MenuInset),
    color = colors.ink,
    style = TextStyle(fontFamily = AccentFont, fontSize = 34.sp, letterSpacing = 3.sp),
  )
  Text(
    when {
      jam.link != JamLink.LIVE -> "Reconnecting…"
      partner == null -> "Waiting for someone to join"
      partner.here -> "Listening with ${partner.name}"
      else -> "${partner.name} is away for a moment"
    },
    Modifier.padding(horizontal = MenuInset),
    color = colors.muted,
    style = MaterialTheme.typography.bodyMedium,
  )
  Spacer(Modifier.height(8.dp))
  if (partner == null) MenuRow("Invite", Icons.Rounded.Share, colors, onClick = onInvite)
  MenuRow("Leave Jam", Icons.AutoMirrored.Rounded.Logout, colors, onClick = onLeave)
}

/** Join someone's Jam by its code, for when there's no invite link to tap. */
@Composable
internal fun JoinJamRow(colors: PlayerColors, onClick: () -> Unit) {
  MenuRow("Join a Jam", Icons.AutoMirrored.Rounded.Login, colors, onClick = onClick)
}

/**
 * The code, typed: large like the code on the Jam page, read as "648 W2H" with the slots still to
 * fill shown dim. Pasted codes keep only what a code can hold. [onJoin] returns why it failed, or
 * null once you're in.
 */
@Composable
internal fun JoinJamPage(colors: PlayerColors, onJoin: suspend (String) -> String?) {
  var code by remember { mutableStateOf("") }
  var joining by remember { mutableStateOf(false) }
  var why by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  // Focused once the page has faded in, so the keyboard rises with the field already in view.
  LaunchedEffect(Unit) {
    kotlinx.coroutines.delay(180)
    focus.requestFocus()
  }
  val ready = code.length == CODE_LENGTH && !joining
  val join = {
    if (ready) {
      joining = true
      why = null
      scope.launch {
        why = onJoin(code)
        joining = false
      }
    }
  }
  MenuTitle("Join a Jam", colors)
  Column(Modifier.fillMaxWidth().padding(horizontal = MenuInset)) {
    BasicTextField(
      code,
      { typed ->
        code = typed.uppercase().filter { it in CODE_ALPHABET }.take(CODE_LENGTH)
        why = null
      },
      Modifier.fillMaxWidth().heightIn(min = 52.dp).focusRequester(focus),
      enabled = !joining,
      textStyle = TextStyle(fontFamily = AccentFont, fontSize = 34.sp, letterSpacing = 3.sp, color = colors.ink),
      cursorBrush = SolidColor(colors.accent),
      singleLine = true,
      visualTransformation = CodeSlots(colors.muted.copy(alpha = .5f)),
      keyboardOptions =
        KeyboardOptions(
          capitalization = KeyboardCapitalization.Characters,
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Ascii,
          imeAction = ImeAction.Go,
        ),
      keyboardActions = KeyboardActions(onGo = { join() }),
    )
    if (joining || why != null) Text(
      if (joining) "Joining…" else why!!,
      color = if (why != null && !joining) colors.ink else colors.muted,
      style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(14.dp))
    Row {
      Spacer(Modifier.weight(1f))
      Box(
        Modifier.heightIn(min = 48.dp)
          .graphicsLayer { alpha = if (ready) 1f else .4f }
          .background(colors.accent, DaylightShape.Capsule)
          .pressable(enabled = ready, onClickLabel = "Join Jam", onClick = join)
          .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text("Join", color = colors.onAccent, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}

/** The code alphabet the Jam server hands out (no 0/O/1/I, so a code read aloud can't be misheard). */
private const val CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
private const val CODE_LENGTH = 6

/** "648W" shows as "648 W··": a gap after three, and a dim dot for each slot still to fill. */
private class CodeSlots(private val empty: androidx.compose.ui.graphics.Color) : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText {
    val typed = text.text
    val shown = buildAnnotatedString {
      for (i in 0 until CODE_LENGTH) {
        if (i == 3) append(' ')
        if (i < typed.length) append(typed[i]) else withStyle(SpanStyle(color = empty)) { append('·') }
      }
    }
    val mapping =
      object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = if (offset < 3) offset else offset + 1

        override fun transformedToOriginal(offset: Int) = (if (offset <= 3) offset else offset - 1).coerceAtMost(typed.length)
      }
    return TransformedText(shown, mapping)
  }
}

/** The invite: a link that opens the Jam's page, which hands over to Daylight. */
internal fun shareJam(context: android.content.Context, code: String) {
  val send =
    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(android.content.Intent.EXTRA_TEXT, "Listen with me on Daylight\n$JAM_SERVER/j/$code")
    }
  context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}
