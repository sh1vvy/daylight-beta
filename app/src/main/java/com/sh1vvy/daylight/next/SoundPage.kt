// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.design.*
import com.sh1vvy.daylight.next.playback.SoundTier
import kotlinx.coroutines.launch

/**
 * Sound: how far up playback and downloads reach, and the add-ons lossless comes from. Daylight
 * brings none of its own; Lossless and Hi-Res wait until one is added.
 */
@Composable
internal fun SoundSettings() {
  val c = LocalDaylightColors.current
  val model = LocalSongMenus.current?.model ?: return
  val sound by model.sound.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  var address by remember { mutableStateOf("") }
  var adding by remember { mutableStateOf(false) }
  var problem by remember { mutableStateOf<String?>(null) }
  fun add() {
    if (address.isBlank() || adding) return
    adding = true
    problem = null
    scope.launch {
      problem = model.installAddon(address.trim())
      if (problem == null) address = ""
      adding = false
    }
  }
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
    // Lossless stays shut without an add-on; the one line says why.
    if (sound.addons.isEmpty())
      Text("Lossless needs an add-on", Modifier.padding(top = 10.dp), style = Voice.copy(fontSize = 14.sp), color = c.muted)
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SoundTier.entries.forEach { tier ->
        val selected = sound.tier == tier
        val open = tier == SoundTier.STANDARD || sound.addons.isNotEmpty()
        Box(
          Modifier.weight(1f)
            .heightIn(min = 48.dp)
            .background(if (selected) c.accent else c.surfaceHigh, DaylightShape.Capsule)
            .pressable(enabled = open, onClickLabel = tier.title) { model.setSoundTier(tier) }
            .graphicsLayer { alpha = if (open) 1f else .4f },
          contentAlignment = Alignment.Center,
        ) {
          Text(tier.title, style = tileTitle.copy(fontSize = 14.sp), color = if (selected) c.onAccent else c.text, maxLines = 1)
        }
      }
    }
    Text("Add-ons", Modifier.padding(top = 26.dp, bottom = 6.dp), style = Voice.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.muted)
    sound.addons.forEach { addon ->
      Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(addon.name, style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
          val host = addon.base.substringAfter("://").substringBefore('/')
          Text(listOf(host, addon.version.takeIf(String::isNotEmpty)?.let { "v$it" }).filterNotNull().joinToString(" · "), style = Voice.copy(fontSize = 13.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(48.dp).pressable(onClickLabel = "Remove ${addon.name}") { model.removeAddon(addon.id) }, contentAlignment = Alignment.Center) {
          androidx.compose.material3.Icon(Icons.Rounded.Close, "Remove", tint = c.muted)
        }
      }
    }
    Row(
      Modifier.fillMaxWidth().padding(top = 8.dp).height(56.dp).background(c.surfaceHigh, androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).padding(start = 18.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.weight(1f)) {
        val style = tileTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal, color = c.text)
        if (address.isEmpty()) Text("Add-on address", style = style.copy(color = c.muted))
        BasicTextField(
          address,
          {
            address = it.take(500)
            problem = null
          },
          Modifier.fillMaxWidth(),
          textStyle = style,
          cursorBrush = SolidColor(Sun),
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done, autoCorrectEnabled = false),
          keyboardActions = KeyboardActions(onDone = { add() }),
        )
      }
      Box(Modifier.heightIn(min = 48.dp).pressable(enabled = address.isNotBlank() && !adding, onClickLabel = "Add add-on") { add() }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(if (adding) "Adding…" else "Add", style = tileTitle.copy(fontSize = 15.sp), color = if (address.isNotBlank() && !adding) c.sunText else c.muted)
      }
    }
    problem?.let { Text(it, Modifier.padding(top = 8.dp), style = Voice.copy(fontSize = 13.sp), color = c.text) }
  }
}
