// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesignTokensTest {
  @Test
  fun everyThemeKeepsTextReadableOnEverySurface() {
    DaylightMode.entries.map(DaylightColors::of).forEach { c ->
      listOf(c.background, c.surface).forEach { surface ->
        assertTrue(contrast(c.text, surface) >= 4.5f, "${c.mode} text")
        assertTrue(contrast(c.muted, surface) >= 4.5f, "${c.mode} muted")
      }
      assertTrue(contrast(c.text, c.surfaceHigh) >= 4.5f, "${c.mode} text on high surface")
    }
    assertTrue(contrast(OnSun, Sun) >= 4.5f)
  }

  @Test
  fun savedThemesFromEarlierBuildsMapToTheirNewNames() {
    assertEquals(DaylightMode.NIGHT, DaylightMode.of("dark"))
    assertEquals(DaylightMode.DAY, DaylightMode.of("light"))
    assertEquals(DaylightMode.DAWN, DaylightMode.of("pink"))
    assertEquals(DaylightMode.NIGHT, DaylightMode.of(null))
    DaylightMode.entries.filter { it != DaylightMode.KEEPSAKE }.forEach { assertEquals(it, DaylightMode.of(it.key)) }
    // A build without a keepsake reads its key as the Daylight theme.
    assertEquals(if (keepsakeThemes.isNotEmpty()) DaylightMode.KEEPSAKE else DaylightMode.DAYLIGHT, DaylightMode.of("keepsake"))
    // A keepsake this build doesn't carry falls back to the Daylight theme, never Night.
    assertEquals(DaylightMode.DAYLIGHT, DaylightMode.of("keepsake.someone-else"))
    keepsakeThemes.forEach { assertEquals(it.key, DaylightMode.stored(it.key)) }
  }

  @Test
  fun colourlessArtworkFallsBackToNeutralWithSunLight() {
    val greys = IntArray(1024) { i -> Color(i % 256 / 255f, i % 256 / 255f, i % 256 / 255f).toArgb() }
    assertEquals(ArtworkPalette.Neutral, artworkPalette(greys))
    assertEquals(ArtworkPalette.Neutral, artworkPalette(IntArray(0)))
  }

  @Test
  fun darkRedCoverWithOrangeHighlightGetsRedDepthAndOrangeLight() {
    // 85% deep crimson, 15% bright orange — an "ember" cover.
    val crimson = Color(0xFF6B1420).toArgb()
    val orange = Color(0xFFFF8A50).toArgb()
    val pixels = IntArray(1000) { if (it % 20 < 3) orange else crimson }
    val p = artworkPalette(pixels)
    assertTrue(hue(p.deep) !in 30f..330f, "deep should be red, was ${hue(p.deep)}")
    assertTrue(hue(p.glow) in 10f..40f, "glow should be orange, was ${hue(p.glow)}")
    assertPaletteReadable(p)
  }

  @Test
  fun anySaturatedCoverProducesAReadablePalette() {
    for (h in 0 until 360 step 15) for (l in listOf(.2f, .5f, .8f)) {
      val color = Color.hsl(h.toFloat(), .9f, l).toArgb()
      assertPaletteReadable(artworkPalette(IntArray(256) { color }))
    }
  }

  private fun assertPaletteReadable(p: ArtworkPalette) {
    assertTrue(contrast(p.ink, p.deep) >= 4.5f)
    assertTrue(contrast(p.ink, p.tone) >= 4.5f)
    assertTrue(contrast(p.muted, p.deep) >= 4.5f)
    assertTrue(contrast(p.muted, p.tone) >= 4.5f)
    assertTrue(contrast(p.onGlow, p.glow) >= 4.5f)
    assertTrue(contrast(p.glow, p.tone) >= 3f)
  }

  private fun hue(c: Color): Float {
    val hi = maxOf(c.red, c.green, c.blue)
    val lo = minOf(c.red, c.green, c.blue)
    val d = hi - lo
    if (d == 0f) return 0f
    val h =
      when (hi) {
        c.red -> 60 * (((c.green - c.blue) / d) % 6)
        c.green -> 60 * ((c.blue - c.red) / d + 2)
        else -> 60 * ((c.red - c.green) / d + 4)
      }
    return (h + 360) % 360
  }
}
