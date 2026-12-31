// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.floor

/**
 * A number whose digits roll into place like a soft odometer. Each digit turns upward through
 * the numbers on its own wheel, the left ones going round more, and settles on a gentle spring
 * with a little give; they start one after another from the left. Digits fade as they pass the
 * top and bottom of their window, so nothing is cut off at an edge. When the number changes, each
 * wheel whose digit changed carries on upward to the new one; the others stay still. With a
 * [key] in [rolled], it has already rolled on this visit (a list built it again on the way back),
 * so it shows the number as it is. Reduced motion always does.
 */
// The wheels it makes are kept in a remembered list.
@android.annotation.SuppressLint("RememberInComposition")
@Composable
fun RollingNumber(
  value: Int,
  style: TextStyle,
  color: Color,
  modifier: Modifier = Modifier,
  delayMs: Long = 0,
  key: Any? = null,
  rolled: MutableSet<Any>? = null,
) {
  val reduced = LocalReducedMotion.current
  val measurer = rememberTextMeasurer()
  val text = remember(value) { String.format(Locale.getDefault(), "%,d", value) }
  val glyphs = remember(style, measurer) { (0..9).map { measurer.measure("$it", style) } }
  val marks = remember(style, measurer) { mutableMapOf<Char, TextLayoutResult>() }
  val digitHeight = glyphs.maxOf { it.size.height }
  // One wheel per digit place, counted from the right, so a number gaining a digit adds a wheel
  // on the left and the others keep turning.
  val wheels = remember { mutableStateListOf<Animatable<Float, *>>() }
  val digits = text.filter(Char::isDigit).map { it - '0' }
  val settled = reduced || (key != null && rolled != null && key in rolled)
  while (wheels.size < digits.size) wheels += Animatable(if (settled) digits[digits.size - 1 - wheels.size].toFloat() else 0f)
  LaunchedEffect(value, reduced) {
    if (key != null && value != 0) rolled?.add(key)
    digits.reversed().forEachIndexed { place, digit ->
      val wheel = wheels[place]
      if (reduced) {
        wheel.snapTo(digit.toFloat())
        return@forEachIndexed
      }
      // A wheel at rest on this digit stays where it is (a fresh wheel at 0 still rolls a turn).
      val resting = !wheel.isRunning && kotlin.math.abs(wheel.value - Math.round(wheel.value)) < .01f
      val showing = ((Math.round(wheel.value) % 10) + 10) % 10
      val fresh = wheel.value == 0f && !settled
      if (resting && showing == digit && !fresh) return@forEachIndexed
      // Up to the next turn that lands on the digit, plus a turn for each place further left.
      val from = wheel.value
      val turns = 1 + place / 2
      var target = floor(from / 10f) * 10f + digit + 10f * turns
      if (target - from < 10f) target += 10f
      val order = digits.size - 1 - place
      launch {
        delay(delayMs + order * 70L)
        wheel.animateTo(target, spring(dampingRatio = .74f, stiffness = 42f + place * 6f))
      }
    }
  }
  val density = LocalDensity.current
  val widths = glyphs.map { it.size.width }
  val settledWidth = text.sumOf { ch -> if (ch.isDigit()) widths[ch - '0'] else marks.getOrPut(ch) { measurer.measure("$ch", style) }.size.width }
  Canvas(
    modifier
      .width(with(density) { settledWidth.toDp() })
      .height(with(density) { (digitHeight * 1.0f).toDp() })
      .graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        clip = true
      }
  ) {
    var x = 0f
    var place = digits.size - 1
    text.forEach { ch ->
      if (!ch.isDigit()) {
        val mark = marks.getOrPut(ch) { measurer.measure("$ch", style) }
        drawText(mark, color, Offset(x, (digitHeight - mark.size.height) / 2f))
        x += mark.size.width
        return@forEach
      }
      val p = wheels.getOrNull(place)?.value ?: (ch - '0').toFloat()
      place--
      val base = floor(p)
      val frac = p - base
      val now = ((base.toInt() % 10) + 10) % 10
      val next = (now + 1) % 10
      // The wheel's width eases between the two digits it's showing, so spacing never jumps.
      val w = widths[now] + (widths[next] - widths[now]) * frac
      val h = digitHeight.toFloat()
      // Each digit fades faster than it moves, so mid-turn one of the two always leads.
      val leaving = (1f - frac).let { it * it }
      val coming = frac * frac
      drawText(glyphs[now], color.copy(alpha = color.alpha * leaving), Offset(x + (w - widths[now]) / 2f, -frac * h))
      if (frac > 0.001f) drawText(glyphs[next], color.copy(alpha = color.alpha * coming), Offset(x + (w - widths[next]) / 2f, (1f - frac) * h))
      x += w
    }
    // Feather the top and bottom of the window.
    drawRect(
      Brush.verticalGradient(0f to Color.Transparent, .2f to Color.Black, .8f to Color.Black, 1f to Color.Transparent),
      blendMode = BlendMode.DstIn,
    )
  }
}
