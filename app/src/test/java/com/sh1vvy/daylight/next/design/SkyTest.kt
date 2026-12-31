// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.test.*

class SkyTest {
  private fun contrast(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Float {
    val (hi, lo) = listOf(a.luminance() + .05f, b.luminance() + .05f).sortedDescending()
    return hi / lo
  }

  @Test
  fun theSkyIsDarkAtNightAndLightAtNoon() {
    assertTrue(Sky.at(0f).dark)
    assertTrue(Sky.at(2 * 60f).dark)
    assertFalse(Sky.at(12 * 60f).dark)
    assertTrue(Sky.at(21 * 60f).dark)
  }

  @Test
  fun textStaysReadableThroughTheDay() {
    // Every minute clears WCAG's 3:1 for large text, and nearly all of the day clears 4.5:1; the
    // exceptions are the few minutes at dawn and dusk when the page crosses between dark and light.
    val ratios = (0 until 1440).map { m -> Sky.at(m.toFloat()).let { contrast(it.text, it.background) } }
    ratios.forEachIndexed { m, r -> assertTrue(r >= 3f, "minute $m: $r") }
    assertTrue(ratios.count { it >= 4.5f } >= 1440 * .95, "only ${ratios.count { it >= 4.5f }} minutes at 4.5:1")
  }

  @Test
  fun theLightMovesGentlyWithNoJumpsBetweenMinutes() {
    for (m in 0 until 1440) {
      val a = Sky.at(m.toFloat()).background
      val b = Sky.at(m + 1f).background
      assertTrue(abs(a.luminance() - b.luminance()) < .04f, "minute $m: ${abs(a.luminance() - b.luminance())}")
    }
  }

  @Test
  fun aLaterSunsetKeepsTheDayLightLonger() {
    assertTrue(Sky.at(19 * 60f, sunrise = 6 * 60, sunset = 18 * 60).dark)
    assertFalse(Sky.at(19 * 60f, sunrise = 6 * 60, sunset = 20 * 60 + 30).dark)
  }
}
