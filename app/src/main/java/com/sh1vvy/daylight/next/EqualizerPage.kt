// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.design.*
import com.sh1vvy.daylight.next.playback.BandShape
import com.sh1vvy.daylight.next.playback.Eq
import com.sh1vvy.daylight.next.playback.EqBand
import com.sh1vvy.daylight.next.playback.EqCurve
import com.sh1vvy.daylight.next.playback.EqProfile
import com.sh1vvy.daylight.next.playback.Equalizer
import com.sh1vvy.daylight.next.playback.Rbj
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/*
 * The equalizer: which sound, the curve it draws, a rail per band, and (in Advanced) the chosen
 * band's frequency and width as two scrubbers. The chosen band and the lift or cut are in Sun;
 * the rest is the theme's own ink. Everything you drag plays as you drag it.
 */

/** What the screen shows of one band, gliding when a sound changes and following the finger otherwise. */
private class ShownBand(band: EqBand) {
  val gain = Animatable(band.gainDb)
  val logHz = Animatable(ln(band.hz))
  val q = Animatable(band.q)
  var shape = band.shape
}

@Composable
internal fun EqualizerPage(scroll: ScrollState) {
  val c = LocalDaylightColors.current
  val eq = (LocalContext.current.applicationContext as DaylightApp).equalizer
  val state by eq.state.collectAsStateWithLifecycle()
  val curve = state.selected.curve
  val reduced = LocalReducedMotion.current
  var picked by rememberSaveable { mutableIntStateOf(3) }
  val shown = remember(curve.bands.size) { curve.bands.map(::ShownBand) }
  val chosen = picked.coerceIn(0, shown.lastIndex)
  // Held while a finger moves a band: the band follows it rather than gliding after it.
  var held by remember { mutableIntStateOf(-1) }
  curve.bands.forEachIndexed { i, band ->
    val s = shown[i]
    s.shape = band.shape
    LaunchedEffect(band, held == i) {
      if (held == i) return@LaunchedEffect
      launch { s.gain.animateTo(band.gainDb, Motion.orSnap(reduced, Motion.glide())) }
      launch { s.logHz.animateTo(ln(band.hz), Motion.orSnap(reduced, Motion.glide())) }
      launch { s.q.animateTo(band.q, Motion.orSnap(reduced, Motion.glide())) }
    }
  }
  val dim by animateFloatAsState(if (state.enabled) 1f else .45f, tween(if (reduced) 0 else 220), label = "eq-on")

  Column(
    Modifier.fillMaxSize()
      .verticalScroll(scroll)
      // A tablet holds the curve and its controls to a column in the middle; a phone's gutter is 0.
      .padding(horizontal = room.heldGutter())
      .statusBarsPadding()
      .padding(top = 64.dp, bottom = LocalDockClearance.current + 32.dp)
      .testTag("equalizer")
  ) {
    Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("Equalizer", Modifier.weight(1f), style = ReplayStyle(34.sp), color = c.text)
      Box(
        Modifier.size(64.dp, 48.dp).pressable(onClickLabel = if (state.enabled) "Turn the equalizer off" else "Turn the equalizer on") { eq.setEnabled(!state.enabled) }.testTag("eq-switch"),
        contentAlignment = Alignment.Center,
      ) { DaylightSwitch(state.enabled) }
    }
    ProfileBar(eq, state.profiles, state.selected)
    Column(Modifier.graphicsLayer { alpha = dim }) {
      ResponsePanel(shown, chosen, state.advanced, onChoose = { picked = it }, onHold = { held = it }, eq = eq)
      Rails(shown, chosen, onChoose = { picked = it }, onHold = { held = it }, eq = eq)
      AnimatedVisibility(
        state.advanced,
        enter = expandVertically(Motion.settle()) + fadeIn(tween(180)),
        exit = shrinkVertically(Motion.settle()) + fadeOut(tween(120)),
      ) {
        BandScrubbers(eq, chosen, shown, curve.bands[chosen].shape, curve.preampDb)
      }
    }
    Actions(eq, state.advanced, state.canUndo, state.canRedo, canReset = !state.selected.builtIn && curve != Eq.Flat)
    val turnedDown = -curve.headroomDb()
    if (state.enabled && turnedDown >= .05) Text(
      "Turned down ${"%.1f".format(turnedDown)} dB",
      Modifier.padding(horizontal = Space.page).padding(top = 6.dp),
      style = Voice.copy(fontSize = 13.sp, lineHeight = 18.sp),
      color = c.muted,
    )
  }
}

// ——— Profiles ———

@Composable
private fun ProfileBar(eq: Equalizer, profiles: List<EqProfile>, selected: EqProfile) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  var open by rememberSaveable { mutableStateOf(false) }
  val turn by animateFloatAsState(if (open) 180f else 0f, Motion.orSnap(reduced, Motion.settle()), label = "eq-profiles")
  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Row(
        Modifier.weight(1f).heightIn(min = 48.dp).pressable(onClickLabel = "Choose a sound") { open = !open }.padding(horizontal = 4.dp).testTag("eq-profiles"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Profiles", style = Voice.copy(fontSize = 16.sp), color = c.muted)
        Text("  ·  ", style = Voice.copy(fontSize = 16.sp), color = c.muted)
        Text(selected.name, Modifier.weight(1f, fill = false), style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.padding(start = 2.dp).size(22.dp).graphicsLayer { rotationZ = turn }, tint = c.muted)
      }
      Box(
        Modifier.size(48.dp).background(c.surface, DaylightShape.Sun).pressable(onClickLabel = "New sound from this one") {
          eq.create()
          open = true
        }.testTag("eq-new"),
        contentAlignment = Alignment.Center,
      ) { Icon(Icons.Rounded.Add, "New sound", Modifier.size(22.dp), tint = c.text) }
    }
    AnimatedVisibility(open, enter = expandVertically(Motion.settle()) + fadeIn(tween(160)), exit = shrinkVertically(Motion.settle()) + fadeOut(tween(110))) {
      Column(Modifier.fillMaxWidth().padding(top = 8.dp).background(c.surface, RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
        profiles.forEach { profile -> ProfileRow(eq, profile, profile.id == selected.id) { open = false } }
      }
    }
  }
}

@Composable
private fun ProfileRow(eq: Equalizer, profile: EqProfile, selected: Boolean, onPicked: () -> Unit) {
  val c = LocalDaylightColors.current
  var naming by remember(profile.id) { mutableStateOf(false) }
  var deleting by remember(profile.id) { mutableStateOf(false) }
  var name by remember(profile.id) { mutableStateOf(profile.name) }
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 52.dp)
      .pressable(enabled = !naming, onClickLabel = profile.name) {
        eq.select(profile.id)
        onPicked()
      }
      .padding(start = 18.dp, end = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (naming) {
      BasicTextField(
        name,
        { name = it.take(40) },
        Modifier.weight(1f).testTag("eq-name"),
        textStyle = Voice.copy(fontSize = 16.sp, color = c.text),
        singleLine = true,
        cursorBrush = SolidColor(Sun),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions =
          KeyboardActions(onDone = {
            eq.rename(profile.id, name)
            naming = false
          }),
      )
    } else {
      Text(profile.name, Modifier.weight(1f), style = Voice.copy(fontSize = 16.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when {
      deleting -> {
        QuietText("Keep") { deleting = false }
        QuietText("Delete", strong = true) { eq.delete(profile.id) }
      }
      naming -> QuietText("Done", strong = true) {
        eq.rename(profile.id, name)
        naming = false
      }
      else -> {
        if (selected) Icon(Icons.Rounded.Check, "Playing", Modifier.padding(end = 6.dp).size(20.dp), tint = c.sunText)
        if (!profile.builtIn) {
          SmallIcon(Icons.Rounded.Edit, "Rename") { naming = true }
          SmallIcon(Icons.Rounded.DeleteOutline, "Delete") { deleting = true }
        }
      }
    }
  }
}

@Composable
private fun QuietText(label: String, strong: Boolean = false, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(Modifier.heightIn(min = 48.dp).pressable(onClickLabel = label, onClick = onClick).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
    Text(label, style = tileTitle.copy(fontSize = 15.sp), color = if (strong) c.sunText else c.text)
  }
}

@Composable
private fun SmallIcon(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(Modifier.size(48.dp).pressable(enabled = enabled, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
    Icon(icon, label, Modifier.size(21.dp), tint = if (enabled) c.muted else c.muted.copy(alpha = .35f))
  }
}

// ——— The curve ———

private val AxisMarks = listOf(20f to "20", 50f to "50", 100f to "100", 500f to "500", 1_000f to "1K", 5_000f to "5K", 10_000f to "10K", 20_000f to "20K")
private const val CurveRangeDb = 14f

/** The curve the shown bands draw together, in dB at [hz]. */
private fun shownResponse(shown: List<ShownBand>, coefs: Array<DoubleArray>, hz: Double): Double {
  var sum = 0.0
  for (i in shown.indices) if (shown[i].gain.value != 0f) sum += Rbj.magnitudeDb(coefs[i], hz, Eq.REFERENCE_RATE)
  return sum
}

@Composable
private fun ResponsePanel(shown: List<ShownBand>, chosen: Int, advanced: Boolean, onChoose: (Int) -> Unit, onHold: (Int) -> Unit, eq: Equalizer) {
  val c = LocalDaylightColors.current
  val measurer = rememberTextMeasurer()
  val tick = rememberFirmTap(.45f)
  val scope = rememberCoroutineScope()
  val axisStyle = Voice.copy(fontSize = 11.sp, color = c.muted)
  val ink = c.text
  val coefs = remember(shown) { Array(shown.size) { DoubleArray(5) } }
  val sun = Sun
  val marks = remember(axisStyle) { AxisMarks.map { (hz, label) -> hz to measurer.measure(label, axisStyle) } }
  Box(
    Modifier.fillMaxWidth()
      .padding(horizontal = 16.dp)
      .padding(top = 12.dp)
      .height(196.dp)
      .background(c.surface, RoundedCornerShape(28.dp))
      .pointerInput(shown, advanced) {
        val inset = 18.dp.toPx()
        val width = size.width - inset * 2
        fun xOf(i: Int) = inset + width * Eq.logT(exp(shown[i].logHz.value.toDouble()))
        detectTapGestures { at -> onChoose(shown.indices.minBy { abs(xOf(it) - at.x) }) }
      }
      .pointerInput(shown, advanced) {
        // A dot can be dragged too: up and down for its gain, and in Advanced sideways for where it sits.
        val plotTop = 18.dp.toPx()
        val plotBottom = size.height - 34.dp.toPx()
        val inset = 18.dp.toPx()
        val width = size.width - inset * 2
        val dbPerPx = CurveRangeDb * 2 / (plotBottom - plotTop)
        val lnSpan = ln(Eq.MAX_HZ / Eq.MIN_HZ)
        var band = -1
        var gain = 0f
        var logHz = 0f
        detectDragGestures(
          onDragStart = { at ->
            band = shown.indices.minBy { abs(inset + width * Eq.logT(exp(shown[it].logHz.value.toDouble())) - at.x) }
            onChoose(band)
            onHold(band)
            val b = eq.state.value.selected.curve.bands[band]
            gain = b.gainDb
            logHz = ln(b.hz)
          },
          onDragEnd = {
            settle(eq, band, gain, tick)
            onHold(-1)
          },
          onDragCancel = {
            settle(eq, band, gain, tick)
            onHold(-1)
          },
        ) { change, drag ->
          change.consume()
          val before = gain
          gain = (gain - drag.y * dbPerPx).coerceIn(-Eq.MAX_GAIN_DB, Eq.MAX_GAIN_DB)
          if (advanced) logHz = (logHz + drag.x / width * lnSpan).coerceIn(ln(Eq.MIN_HZ), ln(Eq.MAX_HZ))
          if (crossesZero(before, gain)) tick()
          scope.launch {
            shown[band].gain.snapTo(gain)
            shown[band].logHz.snapTo(logHz)
          }
          eq.edit(changed(eq, band) { it.copy(gainDb = gain, hz = exp(logHz)) }, done = false)
        }
      }
      .testTag("eq-curve")
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val plotTop = 18.dp.toPx()
      val plotBottom = size.height - 34.dp.toPx()
      val inset = 18.dp.toPx()
      val width = size.width - inset * 2
      val mid = (plotTop + plotBottom) / 2
      val pxPerDb = (plotBottom - plotTop) / (CurveRangeDb * 2)
      fun x(hz: Double) = inset + width * Eq.logT(hz)
      fun y(db: Double) = (mid - db * pxPerDb).toFloat().coerceIn(plotTop - 6.dp.toPx(), plotBottom + 6.dp.toPx())
      // Faint guides at 0 and ±12 dB.
      drawLine(ink.copy(alpha = .14f), Offset(inset, mid), Offset(size.width - inset, mid), 1.dp.toPx())
      for (db in listOf(-12.0, 12.0)) drawLine(ink.copy(alpha = .06f), Offset(inset, y(db)), Offset(size.width - inset, y(db)), 1.dp.toPx())
      for (i in shown.indices) {
        val s = shown[i]
        Rbj.design(s.shape, exp(s.logHz.value.toDouble()), s.gain.value.toDouble(), s.q.value.toDouble(), Eq.REFERENCE_RATE, coefs[i])
      }
      val path = Path()
      val wash = Path()
      val steps = 120
      for (k in 0..steps) {
        val hz = Eq.logHz(k / steps.toFloat())
        val px = x(hz)
        val py = y(shownResponse(shown, coefs, hz))
        if (k == 0) {
          path.moveTo(px, py)
          wash.moveTo(px, mid)
          wash.lineTo(px, py)
        } else {
          path.lineTo(px, py)
          wash.lineTo(px, py)
        }
      }
      wash.lineTo(size.width - inset, mid)
      wash.close()
      drawPath(wash, Brush.verticalGradient(listOf(ink.copy(alpha = .09f), ink.copy(alpha = .02f), ink.copy(alpha = .09f)), plotTop, plotBottom))
      drawPath(path, ink.copy(alpha = .88f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
      for (i in shown.indices) {
        val hz = exp(shown[i].logHz.value.toDouble())
        val at = Offset(x(hz), y(shownResponse(shown, coefs, hz)))
        if (i == chosen) {
          drawCircle(Brush.radialGradient(listOf(sun.copy(alpha = .38f), sun.copy(alpha = 0f)), at, 22.dp.toPx()), 22.dp.toPx(), at)
          drawCircle(sun, 6.dp.toPx(), at)
        } else {
          drawCircle(c.surface, 5.dp.toPx(), at)
          drawCircle(ink.copy(alpha = .7f), 3.5.dp.toPx(), at)
        }
      }
      // The log-frequency axis.
      for ((hz, m) in marks) {
        val px = (x(hz.toDouble()) - m.size.width / 2f).coerceIn(inset - 6.dp.toPx(), size.width - inset + 6.dp.toPx() - m.size.width)
        drawText(m, topLeft = Offset(px, size.height - 24.dp.toPx()))
      }
    }
  }
}

private fun crossesZero(before: Float, after: Float) = (before < 0f && after >= 0f) || (before > 0f && after <= 0f)

/** The shown curve with band [i] changed. */
private inline fun changed(eq: Equalizer, i: Int, change: (EqBand) -> EqBand): EqCurve {
  val curve = eq.state.value.selected.curve
  return curve.copy(bands = curve.bands.mapIndexed { j, b -> if (j == i) change(b).clamped() else b })
}

/** A finger let go of a band's gain: it settles on the nearest half decibel, with a tick if that's 0. */
private fun settle(eq: Equalizer, band: Int, gain: Float, tick: () -> Unit) {
  if (band < 0) return
  val landed = (gain * 2).roundToInt() / 2f
  if (landed == 0f && gain != 0f) tick()
  eq.edit(changed(eq, band) { it.copy(gainDb = landed) }, done = true)
}

// ——— Rails ———

private const val RailStops = 13

@Composable
private fun Rails(shown: List<ShownBand>, chosen: Int, onChoose: (Int) -> Unit, onHold: (Int) -> Unit, eq: Equalizer) {
  val c = LocalDaylightColors.current
  val tick = rememberFirmTap(.45f)
  val scope = rememberCoroutineScope()
  val markStyle = Voice.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium)
  Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 18.dp), verticalAlignment = Alignment.Top) {
    RailMarks(markStyle, c.muted)
    shown.forEachIndexed { i, s ->
      val selected = i == chosen
      val grow by animateFloatAsState(if (selected) 1f else 0f, Motion.press(), label = "rail-$i")
      Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
          Modifier.fillMaxWidth()
            .height(RailHeight)
            .pointerInput(i) { detectTapGestures { onChoose(i) } }
            .pointerInput(i) {
              val travel = size.height - KnobInset.toPx() * 2
              val dbPerPx = Eq.MAX_GAIN_DB * 2 / travel
              var gain = 0f
              detectVerticalDragGestures(
                onDragStart = {
                  onChoose(i)
                  onHold(i)
                  gain = eq.state.value.selected.curve.bands[i].gainDb
                },
                onDragEnd = {
                  settle(eq, i, gain, tick)
                  onHold(-1)
                },
                onDragCancel = {
                  settle(eq, i, gain, tick)
                  onHold(-1)
                },
              ) { change, dy ->
                change.consume()
                val before = gain
                gain = (gain - dy * dbPerPx).coerceIn(-Eq.MAX_GAIN_DB, Eq.MAX_GAIN_DB)
                if (crossesZero(before, gain)) tick()
                scope.launch { s.gain.snapTo(gain) }
                eq.edit(changed(eq, i) { it.copy(gainDb = gain) }, done = false)
              }
            }
            .drawBehind {
              val inset = KnobInset.toPx()
              val travel = size.height - inset * 2
              val cx = size.width / 2
              fun y(db: Float) = inset + travel * (1f - (db + Eq.MAX_GAIN_DB) / (Eq.MAX_GAIN_DB * 2))
              // Dot stops every 2 dB.
              for (k in 0 until RailStops) {
                val db = -Eq.MAX_GAIN_DB + k * (Eq.MAX_GAIN_DB * 2 / (RailStops - 1))
                drawCircle(c.text.copy(alpha = if (db == 0f) .32f else .16f), (if (db == 0f) 2.6f else 2f).dp.toPx(), Offset(cx, y(db)))
              }
              val g = s.gain.value
              val knob = y(g)
              val zero = y(0f)
              // The lift or cut: a filled segment from 0 to the knob.
              if (abs(knob - zero) > .5f) {
                val w = 4.dp.toPx()
                drawRoundRect(
                  Sun.copy(alpha = if (selected) 1f else .55f),
                  Offset(cx - w / 2, minOf(knob, zero)),
                  Size(w, abs(knob - zero)),
                  CornerRadius(w / 2),
                )
              }
              val r = (9f + 2f * grow).dp.toPx()
              if (selected) {
                drawCircle(Brush.radialGradient(listOf(Sun.copy(alpha = .3f), Sun.copy(alpha = 0f)), Offset(cx, knob), r * 2.4f), r * 2.4f, Offset(cx, knob))
                drawCircle(Sun, r, Offset(cx, knob))
              } else {
                drawCircle(c.background, r, Offset(cx, knob))
                drawCircle(c.text.copy(alpha = .75f), r, Offset(cx, knob), style = Stroke(2.dp.toPx()))
              }
            }
            .testTag("eq-rail-$i")
        )
        Text(
          hzShort(exp(s.logHz.value)),
          Modifier.padding(top = 6.dp),
          style = Voice.copy(fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
          color = if (selected) c.sunText else c.muted,
          maxLines = 1,
        )
      }
    }
    RailMarks(markStyle, c.muted)
  }
}

private val RailHeight = 228.dp
private val KnobInset = 14.dp

/** "+", "0" and "−" beside the rails, level with +12, 0 and −12 dB. */
@Composable
private fun RailMarks(style: TextStyle, color: Color) {
  Box(Modifier.width(18.dp).height(RailHeight)) {
    Text("+", Modifier.align(Alignment.TopCenter).padding(top = KnobInset - 9.dp), style = style, color = color)
    Text("0", Modifier.align(Alignment.Center), style = style, color = color)
    Text("−", Modifier.align(Alignment.BottomCenter).padding(bottom = KnobInset - 9.dp), style = style, color = color)
  }
}

// ——— Frequency and width ———

@Composable
private fun BandScrubbers(eq: Equalizer, chosen: Int, shown: List<ShownBand>, shape: BandShape, preamp: Float) {
  val s = shown[chosen]
  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 18.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      // Sideways: about 1.3 octaves across a 100dp drag, the way the axis above runs.
      Scrubber("F", hzLong(exp(s.logHz.value)), s.logHz.value * 80f, Modifier.weight(1f).testTag("eq-f"),
        onScrub = { dx, density -> eq.edit(changed(eq, chosen) { it.copy(hz = it.hz * 2f.pow(dx / (75f * density))) }, done = false) },
        onDone = { eq.edit(eq.state.value.selected.curve, done = true) })
      Scrubber(if (shape == BandShape.PEAK) "Q" else "Slope", "%.1f".format(s.q.value), ln(s.q.value) * 120f, Modifier.weight(1f).testTag("eq-q"),
        onScrub = { dx, density -> eq.edit(changed(eq, chosen) { it.copy(q = it.q * 2f.pow(dx / (110f * density))) }, done = false) },
        onDone = { eq.edit(eq.state.value.selected.curve, done = true) })
    }
    Scrubber("Preamp", (if (preamp > 0) "+" else if (preamp < 0) "−" else "") + "%.1f dB".format(abs(preamp)), preamp * 16f, Modifier.padding(top = 10.dp).fillMaxWidth().testTag("eq-preamp"),
      onScrub = { dx, density ->
        val curve = eq.state.value.selected.curve
        eq.edit(curve.copy(preampDb = (curve.preampDb + dx / (16f * density)).coerceIn(-Eq.MAX_PREAMP_DB, Eq.MAX_PREAMP_DB)), done = false)
      },
      onDone = {
        val curve = eq.state.value.selected.curve
        eq.edit(curve.copy(preampDb = (curve.preampDb * 2).roundToInt() / 2f), done = true)
      })
  }
}

/**
 * A capsule you drag sideways to change its value. As in the player's timeline, the marker stays
 * and the track moves: faint ticks slide under a still Sun mark as the value changes.
 */
@Composable
private fun Scrubber(label: String, value: String, track: Float, modifier: Modifier, onScrub: (dx: Float, density: Float) -> Unit, onDone: () -> Unit) {
  val c = LocalDaylightColors.current
  var held by remember { mutableStateOf(false) }
  val press by animateFloatAsState(if (held) Motion.PressScale else 1f, Motion.press(), label = "scrub")
  Row(
    modifier
      .height(52.dp)
      .graphicsLayer {
        scaleX = press
        scaleY = press
      }
      .background(c.surface, DaylightShape.Capsule)
      .pointerInput(Unit) {
        detectHorizontalDragGestures(
          onDragStart = { held = true },
          onDragEnd = {
            held = false
            onDone()
          },
          onDragCancel = {
            held = false
            onDone()
          },
        ) { change, dx ->
          change.consume()
          onScrub(dx, density)
        }
      }
      .drawBehind {
        val gap = 7.dp.toPx()
        val h = 10.dp.toPx()
        val shift = ((track.dp.toPx() % gap) + gap) % gap
        val from = size.width * .62f
        var x = from - shift
        while (x < size.width - size.height / 2) {
          if (x > from - 1) {
            val fade = 1f - ((x - from) / (size.width - size.height / 2 - from)).coerceIn(0f, 1f)
            drawLine(c.text.copy(alpha = .18f * fade), Offset(x, size.height / 2 - h / 2), Offset(x, size.height / 2 + h / 2), 1.dp.toPx())
          }
          x += gap
        }
        drawRoundRect(Sun, Offset(from - 1.dp.toPx(), size.height / 2 - 7.dp.toPx()), Size(2.dp.toPx(), 14.dp.toPx()), CornerRadius(1.dp.toPx()))
      }
      .padding(horizontal = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(label, style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = c.muted)
    Text(" $value", style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1)
  }
}

// ——— Reset, undo, redo ———

@Composable
private fun Actions(eq: Equalizer, advanced: Boolean, canUndo: Boolean, canRedo: Boolean, canReset: Boolean) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.background(c.surface, DaylightShape.Capsule).padding(4.dp)) {
      listOf(false, true).forEach { option ->
        val on = option == advanced
        val fill by animateColorAsState(if (on) c.surfaceHigh else c.surface, tween(if (reduced) 0 else 180), label = "eq-mode")
        Box(
          Modifier.heightIn(min = 44.dp).background(fill, DaylightShape.Capsule).pressable(onClickLabel = if (option) "Advanced" else "Simple") { eq.setAdvanced(option) }.padding(horizontal = 16.dp).testTag(if (option) "eq-advanced" else "eq-simple"),
          contentAlignment = Alignment.Center,
        ) {
          Text(if (option) "Advanced" else "Simple", style = tileTitle.copy(fontSize = 14.sp), color = if (on) c.text else c.muted)
        }
      }
    }
    Spacer(Modifier.weight(1f))
    SmallIcon(Icons.Rounded.RestartAlt, "Reset", canReset) { eq.reset() }
    SmallIcon(Icons.AutoMirrored.Rounded.Undo, "Undo", canUndo) { eq.undo() }
    SmallIcon(Icons.AutoMirrored.Rounded.Redo, "Redo", canRedo) { eq.redo() }
  }
}

private fun hzShort(hz: Float): String =
  if (hz >= 1_000f) {
    val k = hz / 1_000f
    if (k >= 10f) "${k.roundToInt()}K" else "%.1fK".format(k).replace(".0K", "K")
  } else "${hz.roundToInt()}"

private fun hzLong(hz: Float): String =
  if (hz >= 1_000f) "%.1f kHz".format(hz / 1_000f).replace(".0 kHz", " kHz") else "${hz.roundToInt()} Hz"
