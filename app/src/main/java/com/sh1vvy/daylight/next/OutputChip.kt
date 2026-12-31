// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Slider
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import com.sh1vvy.daylight.next.design.rememberFirmTap
import com.sh1vvy.daylight.player.PlayerColors
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.playback.AirPlay
import com.sh1vvy.daylight.next.playback.AirPlayDevice
import com.sh1vvy.daylight.next.playback.AirPlayState
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.DisposableEffect
import androidx.compose.animation.core.snap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.mediarouter.app.SystemOutputSwitcherDialogController
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.pressable

internal enum class OutputKind {
  PHONE,
  WIRED,
  BLUETOOTH,
}

internal data class AudioOutput(val name: String, val kind: OutputKind)

private val bluetooth =
  buildSet {
    add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
    if (Build.VERSION.SDK_INT >= 28) add(AudioDeviceInfo.TYPE_HEARING_AID)
    if (Build.VERSION.SDK_INT >= 31) {
      add(AudioDeviceInfo.TYPE_BLE_HEADSET)
      add(AudioDeviceInfo.TYPE_BLE_SPEAKER)
    }
  }

private val wired =
  setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET,
  )

/** Android routes media to the most recently connected personal device, phone speaker last. */
private fun currentOutput(context: Context, audio: AudioManager): AudioOutput {
  val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
  outputs.lastOrNull { it.type in bluetooth }?.let {
    return AudioOutput(it.productName?.toString()?.ifBlank { null } ?: "Bluetooth", OutputKind.BLUETOOTH)
  }
  outputs.lastOrNull { it.type in wired }?.let {
    return AudioOutput("Headphones", OutputKind.WIRED)
  }
  val phone =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
      ?.ifBlank { null } ?: Build.MODEL
  return AudioOutput(phone, OutputKind.PHONE)
}

@Composable
internal fun rememberAudioOutput(): AudioOutput {
  val context = LocalContext.current
  val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
  var output by remember { mutableStateOf(currentOutput(context, audio)) }
  DisposableEffect(audio) {
    val callback =
      object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
          output = currentOutput(context, audio)
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
          output = currentOutput(context, audio)
        }
      }
    audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    onDispose { audio.unregisterAudioDeviceCallback(callback) }
  }
  return output
}

/** Opens the system output switcher (falls back to Bluetooth settings where it doesn't exist). */
internal fun showOutputSwitcher(context: Context) {
  SystemOutputSwitcherDialogController.showDialog(context)
}

/**
 * While the player is open, look for Cast devices on the network, so the output switcher can
 * offer them beside the phone and Bluetooth.
 */
@Composable
private fun DiscoverCastDevices() {
  val context = LocalContext.current
  DisposableEffect(context) {
    val router = runCatching { androidx.mediarouter.media.MediaRouter.getInstance(context) }.getOrNull()
    val selector =
      androidx.mediarouter.media.MediaRouteSelector.Builder()
        .addControlCategory(com.google.android.gms.cast.CastMediaControlIntent.categoryForCast(com.google.android.gms.cast.CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()
    val callback = object : androidx.mediarouter.media.MediaRouter.Callback() {}
    router?.addCallback(selector, callback, androidx.mediarouter.media.MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
    onDispose { router?.removeCallback(callback) }
  }
}

@Composable
internal fun OutputChip(label: String, colors: PlayerColors, modifier: Modifier = Modifier) {
  val ink = colors.ink
  val muted = colors.muted
  DiscoverCastDevices()
  val output = rememberAudioOutput()
  val airplay by AirPlay.state.collectAsState()
  var picking by remember { mutableStateOf(false) }
  val (name, icon) =
    when (val state = airplay) {
      is AirPlayState.On -> state.device.name to state.device.icon()
      is AirPlayState.Connecting -> state.device.name to state.device.icon()
      else ->
        output.name to
          when (output.kind) {
            OutputKind.PHONE -> Icons.Rounded.PhoneAndroid
            OutputKind.WIRED -> Icons.Rounded.Headphones
            OutputKind.BLUETOOTH -> Icons.Rounded.Bluetooth
          }
    }
  Row(
    modifier
      .heightIn(min = 48.dp)
      .pressable(onClickLabel = label) { picking = true }
      .testTag("daylight-player-output"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
      Modifier.background(ink.copy(alpha = .08f), DaylightShape.Capsule)
        .padding(start = 12.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(icon, null, Modifier.size(16.dp), tint = if (airplay is AirPlayState.On) ink else muted)
      Spacer(Modifier.width(8.dp))
      Text(
        name,
        color = ink.copy(alpha = if (airplay is AirPlayState.Connecting) .6f else .86f),
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
  if (picking) OutputPicker(output, colors, onDismiss = { picking = false })
}

internal fun AirPlayDevice.icon(): ImageVector =
  when (kind) {
    AirPlayDevice.Kind.TV -> Icons.Rounded.Tv
    AirPlayDevice.Kind.COMPUTER -> Icons.Rounded.Computer
    AirPlayDevice.Kind.SPEAKER -> Icons.Rounded.Speaker
  }

/**
 * Where the music plays: this phone (or what's plugged into it), AirPlay receivers on the
 * network, and the system's own switcher for Bluetooth and Cast. Lit like the player it opens from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OutputPicker(output: AudioOutput, colors: PlayerColors, onDismiss: () -> Unit) {
  val context = LocalContext.current
  DisposableEffect(context) {
    AirPlay.startDiscovery(context)
    onDispose { AirPlay.stopDiscovery(context) }
  }
  val devices by AirPlay.devices.collectAsState()
  val state by AirPlay.state.collectAsState()
  val tap = rememberFirmTap()
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    containerColor = colors.background,
    contentColor = colors.ink,
    dragHandle = {
      Box(Modifier.padding(top = 12.dp, bottom = 8.dp).size(36.dp, 4.dp).background(colors.ink.copy(alpha = .22f), DaylightShape.Capsule))
    },
  ) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 20.dp)) {
      Text(
        "Play on",
        color = colors.ink,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 14.dp),
      )
      val onPhone = state is AirPlayState.Off || state is AirPlayState.Failed
      OutputRow(
        icon = output.icon(),
        name = output.name,
        detail = if (onPhone) "Playing here" else null,
        selected = onPhone,
        colors = colors,
      ) {
        tap()
        AirPlay.disconnect()
      }

      Text(
        "AirPlay",
        color = colors.muted,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 24.dp, top = 18.dp, bottom = 6.dp),
      )
      if (devices.isEmpty()) Searching(colors)
      devices.forEach { device ->
        val mine = state.deviceOrNull() == device
        val detail =
          when (val s = state) {
            is AirPlayState.Connecting -> "Connecting"
            is AirPlayState.On -> "Playing here"
            is AirPlayState.NeedsCode -> if (s.wrong) "That code didn't work. Try the new one" else "Type the code on ${device.name}"
            is AirPlayState.Failed -> s.reason
            AirPlayState.Off -> null
          }.takeIf { mine }
        OutputRow(
          icon = device.icon(),
          name = device.name,
          detail = detail,
          selected = mine && state is AirPlayState.On,
          busy = mine && state is AirPlayState.Connecting,
          colors = colors,
        ) {
          tap()
          AirPlay.connect(device)
        }
        AnimatedVisibility(
          visible = mine && state is AirPlayState.NeedsCode,
          enter = fadeIn(tween(150)) + expandVertically(spring(dampingRatio = .92f, stiffness = 240f)),
          exit = fadeOut(tween(150)) + shrinkVertically(spring(dampingRatio = .92f, stiffness = 240f)),
        ) {
          CodeBoxes(wrong = (state as? AirPlayState.NeedsCode)?.wrong == true, colors = colors)
        }
        AnimatedVisibility(
          visible = mine && state is AirPlayState.On,
          enter = fadeIn(tween(150)) + expandVertically(spring(dampingRatio = .92f, stiffness = 240f)),
          exit = fadeOut(tween(150)) + shrinkVertically(spring(dampingRatio = .92f, stiffness = 240f)),
        ) {
          VolumeRow(colors)
        }
      }

      Spacer(Modifier.height(10.dp))
      OutputRow(Icons.Rounded.Cast, "Bluetooth and Cast", null, selected = false, colors = colors, quiet = true) {
        onDismiss()
        showOutputSwitcher(context)
      }
    }
  }
}

private fun AirPlayState.deviceOrNull(): AirPlayDevice? =
  when (this) {
    is AirPlayState.Connecting -> device
    is AirPlayState.NeedsCode -> device
    is AirPlayState.On -> device
    is AirPlayState.Failed -> device
    AirPlayState.Off -> null
  }

private fun AudioOutput.icon(): ImageVector =
  when (kind) {
    OutputKind.PHONE -> Icons.Rounded.PhoneAndroid
    OutputKind.WIRED -> Icons.Rounded.Headphones
    OutputKind.BLUETOOTH -> Icons.Rounded.Bluetooth
  }

/**
 * One place to play. The chosen one sits on a filled surface with its tile in the accent;
 * one that's connecting breathes rather than spins.
 */
@Composable
private fun OutputRow(
  icon: ImageVector,
  name: String,
  detail: String?,
  selected: Boolean,
  colors: PlayerColors,
  busy: Boolean = false,
  quiet: Boolean = false,
  onClick: () -> Unit,
) {
  val surface by animateColorAsState(if (selected) colors.container else colors.container.copy(alpha = 0f), tween(450), label = "surface")
  val tile by animateColorAsState(if (selected) colors.accent else colors.ink.copy(alpha = .08f), tween(450), label = "tile")
  val glyph by animateColorAsState(if (selected) colors.onAccent else if (quiet) colors.muted else colors.ink, tween(450), label = "glyph")
  val breath =
    if (busy) {
      val pulse = rememberInfiniteTransition(label = "connecting")
      pulse.animateFloat(.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "breath").value
    } else 1f
  Row(
    Modifier.fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 2.dp)
      .pressable(onClick = onClick)
      .background(surface, RoundedCornerShape(22.dp))
      .heightIn(min = 64.dp)
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(44.dp).graphicsLayer { alpha = breath }.background(tile, DaylightShape.pane(44.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, null, Modifier.size(22.dp), tint = glyph)
    }
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
      Text(
        name,
        color = if (quiet) colors.ink.copy(alpha = .8f) else colors.ink,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      AnimatedContent(
        detail,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) using SizeTransform(clip = false) },
        label = "detail",
      ) { text ->
        if (text != null) Text(text, color = colors.muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
      }
    }
    AnimatedVisibility(
      selected,
      enter = fadeIn(tween(140)) + scaleIn(tween(140), initialScale = .85f),
      exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .85f),
    ) {
      Icon(Icons.Rounded.Check, null, Modifier.padding(start = 8.dp).size(20.dp), tint = colors.accent)
    }
  }
}

/** Nothing found yet: say so plainly, with the tile breathing while it looks. */
@Composable
private fun Searching(colors: PlayerColors) {
  val pulse = rememberInfiniteTransition(label = "searching")
  val breath by pulse.animateFloat(.3f, .9f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "breath")
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(44.dp).graphicsLayer { alpha = breath }.background(colors.ink.copy(alpha = .08f), DaylightShape.pane(44.dp)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Rounded.Speaker, null, Modifier.size(22.dp), tint = colors.muted)
    }
    Spacer(Modifier.width(14.dp))
    Text("Looking for speakers on this Wi-Fi", color = colors.muted, style = MaterialTheme.typography.bodyMedium)
  }
}

/** The receiver's code, one box per digit; a wrong code shakes the boxes and clears them. */
@Composable
private fun CodeBoxes(wrong: Boolean, colors: PlayerColors) {
  var code by remember { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  val shake = remember { Animatable(0f) }
  LaunchedEffect(Unit) { focus.requestFocus() }
  LaunchedEffect(wrong) {
    if (wrong) {
      code = ""
      for (x in listOf(14f, -12f, 9f, -6f, 3f, 0f)) shake.animateTo(x, tween(45))
    }
  }
  BasicTextField(
    value = code,
    onValueChange = { typed ->
      code = typed.filter(Char::isDigit).take(4)
      if (code.length == 4) AirPlay.submitCode(code)
    },
    singleLine = true,
    cursorBrush = SolidColor(Color.Transparent),
    textStyle = MaterialTheme.typography.headlineMedium.copy(color = Color.Transparent),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    modifier = Modifier.padding(start = 82.dp, end = 24.dp, top = 6.dp, bottom = 14.dp).focusRequester(focus),
    decorationBox = { field ->
      Box {
        Box(Modifier.size(1.dp).graphicsLayer { alpha = 0f }) { field() }
        Row(Modifier.graphicsLayer { translationX = shake.value * density }, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          repeat(4) { i ->
            val active = i == code.length.coerceAtMost(3)
            val edge by animateColorAsState(if (active) colors.accent else Color.Transparent, tween(150), label = "edge")
            Box(
              Modifier.size(48.dp, 58.dp)
                .background(colors.container, DaylightShape.pane(48.dp))
                .border(1.5.dp, edge, DaylightShape.pane(48.dp)),
              contentAlignment = Alignment.Center,
            ) {
              val digit = code.getOrNull(i)
              AnimatedContent(digit, transitionSpec = { (fadeIn(tween(140)) + scaleIn(tween(140), initialScale = .85f)) togetherWith fadeOut(tween(140)) }, label = "digit") { d ->
                Text(d?.toString() ?: "", color = colors.ink, style = MaterialTheme.typography.headlineMedium)
              }
            }
          }
        }
      }
    },
  )
}

/** The speaker's volume, which is the phone's media volume while AirPlay is on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VolumeRow(colors: PlayerColors) {
  val context = LocalContext.current
  val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
  val max = remember(audio) { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
  fun read() = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
  var level by remember { mutableFloatStateOf(read()) }
  var dragging by remember { mutableStateOf(false) }
  // The phone's volume buttons move it too.
  DisposableEffect(context) {
    val observer =
      object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
          if (!dragging) level = read()
        }
      }
    context.contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, observer)
    onDispose { context.contentResolver.unregisterContentObserver(observer) }
  }
  val shown by animateFloatAsState(level, if (dragging) snap() else spring(1f, 400f), label = "volume")
  val tick = rememberFirmTap(.5f)
  fun set(fraction: Float) {
    val steps = (fraction.coerceIn(0f, 1f) * max).roundToInt()
    if (steps != (level * max).roundToInt() && (steps == 0 || steps == max)) tick()
    level = steps.toFloat() / max
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, steps, 0)
  }
  // One soft capsule, flush with the device row above: the volume fills it in the song's accent.
  Box(
    Modifier.fillMaxWidth()
      .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp)
      .height(44.dp)
      .clip(DaylightShape.Capsule)
      .background(colors.ink.copy(alpha = .08f))
      .pointerInput(max) {
        detectTapGestures { set(it.x / size.width) }
      }
      .pointerInput(max) {
        detectHorizontalDragGestures(
          onDragStart = { dragging = true },
          onDragEnd = { dragging = false },
          onDragCancel = { dragging = false },
        ) { change, _ ->
          change.consume()
          set(change.position.x / size.width)
        }
      }
      .drawBehind {
        val minimum = size.height
        val width = minimum + (size.width - minimum) * shown
        if (shown > 0f) drawRoundRect(colors.accent, size = Size(width, size.height), cornerRadius = CornerRadius(size.height / 2))
      }
      .semantics {
        contentDescription = "Volume"
        stateDescription = "${(level * 100).roundToInt()}%"
        setProgress { set(it); true }
      },
    contentAlignment = Alignment.CenterStart,
  ) {
    Icon(
      when {
        level <= 0f -> Icons.AutoMirrored.Rounded.VolumeOff
        level < .5f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
      },
      null,
      Modifier.padding(start = 12.dp).size(20.dp),
      tint = if (shown > 0f) colors.onAccent else colors.muted,
    )
  }
}
