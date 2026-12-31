// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.Sky
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.keepSkyMinute
import com.sh1vvy.daylight.next.design.pressable
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun YouTubeMark() {
  Box(
    Modifier.size(26.dp, 19.dp).background(Color(0xFFFF0033), RoundedCornerShape(5.dp)),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = Color.White)
  }
}

/**
 * The first open. The launch's butterfly flies to its place at the top left, where Home keeps it,
 * and the black opens onto the real sky a whole day back. The day then plays through in a few
 * seconds (night, sunrise, the blue of the day, the sun going down) and stops at the sky as it is
 * now, the hour ticking by above as it goes, while the line sings itself in. Then Home's own
 * greeting for the hour, and the way in. A tap skips to now. Played once: coming back to it (or
 * to the app) finds the sky already here.
 */
@Composable
internal fun Welcome(onSignIn: () -> Unit, onGuest: () -> Unit, reduced: Boolean) {
  val context = LocalContext.current
  val now = remember { Sky.minuteOf(LocalTime.now()) }
  var played by rememberSaveable { mutableStateOf(reduced) }
  var skipped by remember { mutableStateOf(false) }
  // The minute the sky shows, unwrapped: a day back to now.
  val day = remember { Animatable(if (played) now else now - 1440f) }
  val line = remember { sungLine("Music, in a better light.") }
  // The line's own clock (ms), started partway through the day.
  var sung by remember { mutableLongStateOf(if (played) line.endMs + 600 else -1L) }
  val arrive = remember { Animatable(if (played) 1f else 0f) }
  val wordTap = com.sh1vvy.daylight.next.design.rememberStrongTap()

  // This install began here, so the app's gestures are taught as they come up.
  LaunchedEffect(Unit) { com.sh1vvy.daylight.next.design.Tips.begin(context) }
  LaunchedEffect(Unit) { snapshotFlow { day.value }.collect { DaylightSky.shown = ((it % 1440f) + 1440f) % 1440f } }
  LaunchedEffect(Unit) {
    if (!played) {
      // Not before the launch's butterfly has landed on ours.
      snapshotFlow { Dawn.landed }.first { it }
      coroutineScope {
        val glide = launch { day.animateTo(now, tween(DayMs, easing = CubicBezierEasing(.42f, 0f, .3f, 1f))) }
        val skip = launch { snapshotFlow { skipped }.first { it }; glide.cancel() }
        glide.join()
        skip.cancel()
      }
      if (day.value < now) day.animateTo(now, tween(700, easing = CubicBezierEasing(.25f, 0f, .15f, 1f)))
      played = true
    }
    // Home picks the sky up from here rather than gliding from wherever it last was.
    keepSkyMinute(context, now)
    arrive.animateTo(1f, tween(if (reduced) 0 else 760, easing = CubicBezierEasing(.2f, 0f, 0f, 1f)))
    // While it waits here, the sky keeps to the clock like everywhere else.
    while (true) {
      delay(30_000)
      day.snapTo(Sky.minuteOf(LocalTime.now()))
    }
  }
  LaunchedEffect(Unit) {
    if (sung >= 0) return@LaunchedEffect
    // The line begins as the day passes its middle and has finished as it arrives.
    snapshotFlow { skipped || day.value >= now - 1440f * .52f }.first { it }
    val start = withFrameMillis { it }
    var tapped = 0
    while (sung < line.endMs + 600) {
      withFrameMillis {
        sung = if (skipped) line.endMs + 600 else it - start
        val begun = line.words.count { w -> w.startMs <= sung }
        if (begun > tapped && !skipped) wordTap()
        tapped = begun
      }
    }
  }

  val minute = ((day.value % 1440f) + 1440f) % 1440f
  val sky = Sky.at(minute)
  val ink by animateColorAsState(sky.text, tween(if (reduced) 0 else 900), label = "welcome-ink")
  val muted by animateColorAsState(sky.muted, tween(if (reduced) 0 else 900), label = "welcome-muted")
  SideEffect { DaylightSky.light = !sky.dark }
  val compact =
    androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 700 ||
      androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f

  Box(
    Modifier.fillMaxSize()
      .background(Color.Black)
      .testTag("welcome")
      .then(if (played) Modifier else Modifier.pointerInput(Unit) { detectTapGestures { skipped = true } })
  ) {
    SkyBackdrop(Modifier.fillMaxSize())
    // On a tablet the mark keeps Home's place at the top left, and the words and the way in sit
    // centred as one block, with buttons sized for a bigger screen. A phone is unchanged: margin
    // Space.page, words on the left, buttons the full width.
    val room = com.sh1vvy.daylight.next.design.room
    val roomy = room.roomy
    val align = if (roomy) Alignment.CenterHorizontally else Alignment.Start
    val hold = if (roomy) Modifier.widthIn(max = com.sh1vvy.daylight.next.design.Held.reading) else Modifier
    val centred = if (roomy) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start
    // Tablet buttons: one comfortable width, not the screen's or the column's.
    val buttons = if (roomy) Modifier.width(420.dp) else Modifier.fillMaxWidth()
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = room.margin), horizontalAlignment = align) {
      // Home's own mark, in Home's own place: the launch lands on it and Home finds it there.
      Box(Modifier.align(Alignment.Start).height(44.dp).padding(top = 8.dp), contentAlignment = Alignment.CenterStart) {
        Icon(
          painterResource(R.drawable.daylight_mark),
          "Daylight",
          Modifier.size(32.dp, 23.dp)
            .onGloballyPositioned {
              Dawn.target = it.boundsInRoot()
              Dawn.targetTint = ink
            }
            .graphicsLayer { alpha = if (Dawn.landed) 1f else 0f },
          tint = ink,
        )
      }
      Spacer(Modifier.weight(1f))
      // The hour going by, then (once it's now) the hour's greeting, as Home says it.
      val said =
        if (played || skipped) homeGreeting(LocalDateTime.now(), null)
        else LocalTime.of((minute / 60).toInt() % 24, 0).let { "${if (it.hour % 12 == 0) 12 else it.hour % 12} ${if (it.hour < 12) "am" else "pm"}" }
      Text(said, hold, style = Voice.copy(fontSize = if (roomy) 17.sp else 15.sp, fontWeight = FontWeight.Medium, textAlign = centred), color = muted)
      Spacer(Modifier.height(10.dp))
      val lineSize = when {
        compact -> 34.sp
        roomy -> 52.sp
        else -> 40.sp
      }
      com.sh1vvy.daylight.next.lyrics.LyricText(
        line,
        Voice.copy(fontSize = lineSize, lineHeight = when { compact -> 40.sp; roomy -> 58.sp; else -> 46.sp }, letterSpacing = (-.8).sp, fontWeight = FontWeight.Bold, textAlign = centred),
        ink,
        fill = true,
        position = { sung },
        modifier = hold.graphicsLayer { alpha = if (sung < 0) 0f else 1f }.testTag("welcome-line"),
      )
      Spacer(Modifier.height(if (compact) 28.dp else 56.dp))
      Column(
        hold.graphicsLayer {
          alpha = arrive.value
          translationY = (1f - arrive.value) * 18.dp.toPx()
        },
        horizontalAlignment = align,
      ) {
        Text(
          "Sign in to search YouTube Music and bring your playlists.",
          style = Voice.copy(fontSize = if (roomy) 17.sp else 15.sp, lineHeight = if (roomy) 24.sp else 21.sp, textAlign = centred),
          color = muted,
        )
        Spacer(Modifier.height(if (roomy) 22.dp else 16.dp))
        val enabled = arrive.value > .5f
        Row(
          buttons
            .heightIn(min = if (roomy) 64.dp else 58.dp)
            .background(ink, CircleShape)
            .pressable(enabled = enabled, onClick = onSignIn)
            .testTag("welcome-sign-in"),
          horizontalArrangement = Arrangement.Center,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          YouTubeMark()
          Spacer(Modifier.width(12.dp))
          Text(
            "Sign in with YouTube",
            style = MaterialTheme.typography.titleMedium.let { if (roomy) it.copy(fontSize = 18.sp) else it },
            color = sky.background,
          )
        }
        Spacer(Modifier.height(if (roomy) 8.dp else 4.dp))
        Box(
          buttons.heightIn(min = if (roomy) 56.dp else 52.dp).pressable(enabled = enabled, onClick = onGuest).testTag("welcome-guest"),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            "Look around first",
            style = MaterialTheme.typography.titleSmall.let { if (roomy) it.copy(fontSize = 16.sp) else it },
            color = ink,
          )
        }
        Spacer(Modifier.height(if (roomy) 28.dp else 12.dp))
      }
    }
  }
}

/** One whole day, played through. */
private const val DayMs = 7200
