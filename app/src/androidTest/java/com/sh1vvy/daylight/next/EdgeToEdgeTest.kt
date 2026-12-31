// Copyright (C) 2026 sh1vvy. Original Daylight window-insets regression check.
package com.sh1vvy.daylight.next

import android.graphics.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 30)
class EdgeToEdgeTest {
  @get:Rule val scene = createAndroidComposeRule<MainActivity>()

  @Test
  fun lightAndPinkExtendUnderTheStatusBarWhileControlsRespectItsInsets() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    lateinit var model: DaylightModel
    scene.runOnIdle { model = ViewModelProvider(scene.activity)[DaylightModel::class.java] }
    scene.waitUntil(10_000) { model.experience.value.ready }
    if (model.experience.value.welcome) scene.onNodeWithTag("welcome-guest").performClick()
    scene.onNodeWithTag("space-shell").assertExists()
    val previousTheme = model.theme.value
    try {
      for (mode in listOf("light", "pink")) {
        scene.runOnIdle { model.setTheme(mode) }
        scene.waitUntil(5_000) { model.theme.value == mode }
        scene.waitForIdle()
        instrumentation.waitForIdleSync()

        val shell = scene.onNodeWithTag("space-shell")
        val bounds = shell.fetchSemanticsNode().boundsInWindow
        lateinit var windowBounds: Rect
        lateinit var insets: WindowInsetsCompat
        val decorOnScreen = IntArray(2)
        scene.runOnIdle {
          val window = scene.activity.window
          windowBounds = window.windowManager.currentWindowMetrics.bounds
          insets = checkNotNull(ViewCompat.getRootWindowInsets(window.decorView))
          window.decorView.getLocationOnScreen(decorOnScreen)
          assertEquals(windowBounds.width(), window.decorView.width)
          assertEquals(windowBounds.height(), window.decorView.height)
        }
        assertEquals("$mode must draw from the window's left edge", 0f, bounds.left, 1f)
        assertEquals("$mode must draw behind the status bar", 0f, bounds.top, 1f)
        assertEquals(windowBounds.width().toFloat(), bounds.width, 1f)
        assertEquals(windowBounds.height().toFloat(), bounds.height, 1f)

        val safe =
          insets.getInsets(
            WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
          )
        for (tag in listOf("account-menu", "open-search")) {
          val control = scene.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
          assertTrue(
            "$tag must stay inside the system insets in $mode",
            control.top >= safe.top - 1f &&
              control.left >= safe.left - 1f &&
              control.right <= windowBounds.width() - safe.right + 1f,
          )
        }

        // Compose capture contains the app window; UiAutomation also includes the system bars.
        // Comparing the same background pixels catches an opaque system band without copying
        // theme hex values into the test. Sample above status icons and outside any cutout.
        val rendered = shell.captureToImage().toPixelMap()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
          val sampleY = (safe.top / 10).coerceIn(1, rendered.height - 1)
          val cutouts = insets.displayCutout?.boundingRects.orEmpty()
          val samples =
            (1..7)
              .map { rendered.width * it / 8 }
              .filter { x -> cutouts.none { it.contains(x, sampleY) } }
          assertTrue("A visible status-area background sample is required", samples.isNotEmpty())
          for (x in samples) {
            val expected = rendered[x, sampleY]
            assertTrue(
              "$mode app background must be light behind the status bar",
              expected.luminance() > .1f,
            )
            val actual =
              Color(screenshot.getPixel(decorOnScreen[0] + x, decorOnScreen[1] + sampleY))
            assertTrue(
              "An opaque or mismatched status band appeared in $mode at x=$x",
              abs(expected.red - actual.red) < .025f &&
                abs(expected.green - actual.green) < .025f &&
                abs(expected.blue - actual.blue) < .025f,
            )
          }
        } finally {
          screenshot.recycle()
        }
      }
    } finally {
      scene.runOnIdle { model.setTheme(previousTheme) }
      scene.waitUntil(5_000) { model.theme.value == previousTheme }
    }
  }
}
