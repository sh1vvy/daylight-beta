// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.data.FmUsage
import com.sh1vvy.daylight.next.data.KeyCheck
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.sunText
import com.sh1vvy.daylight.next.design.pressable
import kotlinx.coroutines.launch

/**
 * Settings → Daylight FM → Your own keys: what the hosts cost and who pays, plainly; the keys a
 * listener can bring instead; and what the hosts used on this phone today.
 */
@Composable
internal fun ColumnScope.FmKeysSettings() {
  val c = LocalDaylightColors.current
  val app = LocalContext.current.applicationContext as DaylightApp
  val keys by app.ownKeys.keys.collectAsState()
  val today by app.fmUsage.today.collectAsState()
  val body = Voice.copy(fontSize = 14.sp, lineHeight = 21.sp)

  Text(
    "With your own Gemini key the hosts talk all day. Without one, Daylight covers ${FmUsage.STUDIO_LINKS_PER_DAY} studio links a day; after that it's mostly music.",
    Modifier.padding(horizontal = Space.page).padding(top = 10.dp),
    style = body,
    color = c.muted,
  )

  KeyField(
    "Gemini key",
    "Free from Google AI Studio. Google gets the songs around each change, play counts, likes, time and weather.",
    "https://aistudio.google.com/apikey",
    keys.gemini,
    check = KeyCheck::gemini,
  ) { app.ownKeys.set(keys.copy(gemini = it)) }

  KeyField(
    "ElevenLabs key",
    "Optional, for the most natural voices. ElevenLabs gets only the host's words.",
    "https://elevenlabs.io/app/settings/api-keys",
    keys.eleven,
    check = KeyCheck::eleven,
  ) { app.ownKeys.set(keys.copy(eleven = it)) }

  Text(
    "Kept encrypted on this phone, never backed up.",
    Modifier.padding(horizontal = Space.page).padding(top = 18.dp),
    style = body.copy(fontSize = 13.sp),
    color = c.muted,
  )

  Text("Today on this phone", Modifier.padding(horizontal = Space.page).padding(top = 28.dp, bottom = 8.dp), style = Voice.copy(fontSize = 14.sp), color = c.muted)
  Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().background(c.surface, DaylightShape.pane(200.dp)).padding(vertical = 8.dp)) {
    UsageRow("Links written", "${today.wordCalls} ${if (today.wordCalls == 1) "request" else "requests"}")
    UsageRow("Gemini voices", "${today.geminiLinks} links, ${today.geminiChars} characters" + if (keys.gemini.isBlank()) " (${FmUsage.STUDIO_LINKS_PER_DAY - today.geminiLinks.coerceAtMost(FmUsage.STUDIO_LINKS_PER_DAY)} left)" else "")
    UsageRow("ElevenLabs", "${today.elevenLinks} links, ${today.elevenChars} characters")
    UsageRow("On the phone", "${today.phononLinks} links")
    UsageRow("Heard", "${today.aired} aired, ${today.wasted} voiced and not heard")
  }
}

@Composable
private fun KeyField(title: String, detail: String, page: String, value: String, check: suspend (String) -> KeyCheck.Answer, onSave: (String) -> Unit) {
  val c = LocalDaylightColors.current
  val scope = rememberCoroutineScope()
  val links = LocalUriHandler.current
  val focus = LocalFocusManager.current
  var checking by remember { mutableStateOf(false) }
  var said by remember { mutableStateOf<String?>(null) }
  var typed by remember(value) { mutableStateOf(value) }
  var shown by remember { mutableStateOf(false) }

  fun save() {
    // The keyboard goes first: it would cover the answer.
    focus.clearFocus()
    val key = typed
    if (key == value || checking) return
    if (key.isEmpty()) return onSave(key)
    checking = true
    said = null
    scope.launch {
      val answer = check(key)
      checking = false
      // Offline is no reason to refuse a key; one the service turned down is.
      if (answer != KeyCheck.Answer.REFUSED) onSave(key)
      said =
        when (answer) {
          KeyCheck.Answer.WORKS -> "Works. The hosts use it from the next link on."
          KeyCheck.Answer.REFUSED -> "That key was turned down. Check it was copied whole."
          KeyCheck.Answer.UNKNOWN -> "Saved, but it couldn't be checked just now."
        }
    }
  }

  Column(Modifier.padding(horizontal = 16.dp).padding(top = 18.dp).fillMaxWidth().background(c.surface, DaylightShape.pane(200.dp)).padding(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(title, Modifier.weight(1f), style = Voice.copy(fontSize = 16.sp), color = c.text)
      if (typed.isNotEmpty()) Text(if (shown) "Hide" else "Show", Modifier.heightIn(min = 48.dp).pressable(onClickLabel = if (shown) "Hide key" else "Show key") { shown = !shown }.padding(horizontal = 8.dp, vertical = 14.dp), style = Voice.copy(fontSize = 14.sp), color = c.muted)
    }
    Text(detail, Modifier.padding(top = 4.dp), style = Voice.copy(fontSize = 13.sp, lineHeight = 19.sp), color = c.muted)
    BasicTextField(
      typed,
      {
        typed = it.trim()
        said = null
      },
      Modifier.padding(top = 12.dp).fillMaxWidth().background(c.background, DaylightShape.pane(120.dp)).padding(horizontal = 14.dp, vertical = 14.dp),
      textStyle = Voice.copy(fontSize = 15.sp, color = c.text),
      cursorBrush = SolidColor(c.sunText),
      singleLine = true,
      visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions { save() },
      decorationBox = { field -> if (typed.isEmpty()) Text("Paste your key", style = Voice.copy(fontSize = 15.sp), color = c.muted) else field() },
    )
    said?.let { Text(it, Modifier.padding(top = 10.dp), style = Voice.copy(fontSize = 13.sp, lineHeight = 19.sp), color = c.muted) }
    val action = Modifier.padding(top = 10.dp).heightIn(min = 48.dp)
    when {
      typed != value ->
        Text(
          if (checking) "Checking…" else if (typed.isEmpty()) "Remove key" else "Save key",
          action
            .pressable(enabled = !checking, onClickLabel = "Save $title", onClick = ::save)
            .padding(vertical = 14.dp),
          style = Voice.copy(fontSize = 15.sp),
          color = c.sunText,
        )
      value.isEmpty() ->
        Text(
          "Get a key",
          action.pressable(onClickLabel = "Get a $title") { runCatching { links.openUri(page) } }.padding(vertical = 14.dp),
          style = Voice.copy(fontSize = 15.sp),
          color = c.sunText,
        )
    }
  }
}

@Composable
private fun UsageRow(title: String, value: String) {
  val c = LocalDaylightColors.current
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = Voice.copy(fontSize = 15.sp), color = c.text)
    Text(value, style = Voice.copy(fontSize = 14.sp), color = c.muted)
  }
}
