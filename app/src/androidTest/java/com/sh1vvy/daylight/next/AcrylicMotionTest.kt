// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.next.design.DaylightTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AcrylicMotionTest {
  @get:Rule val scene = createComposeRule()

  @Test
  fun coverFieldVisiblyFlowsAndStopsWhenNotVisible() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val cover = File(context.cacheDir, "acrylic-motion-fixture.png")
    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    for (y in 0 until 64) for (x in 0 until 64) bitmap.setPixel(
      x,
      y,
      android.graphics.Color.rgb(x * 4, y * 4, (63 - x) * 4),
    )
    cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    var visible by mutableStateOf(true)
    try {
      scene.mainClock.autoAdvance = false
      scene.setContent {
        DaylightTheme("dark") {
          Box(Modifier.size(330.dp, 68.dp).testTag("acrylic-visible")) {
            ArtworkAcrylic(
              cover.toURI().toString(),
              playing = true,
              reduced = false,
              visible = visible,
            )
          }
        }
      }
      scene.waitUntil(10_000) {
        scene.mainClock.advanceTimeBy(32)
        scene.onAllNodesWithTag("acrylic-field-ready").fetchSemanticsNodes().isNotEmpty()
      }
      if (android.os.Build.VERSION.SDK_INT >= 33)
        scene.onNodeWithTag("acrylic-native-field").assertExists()
      scene.mainClock.advanceTimeBy(700)
      val first = scene.onNodeWithTag("acrylic-visible").captureToImage().asAndroidBitmap()
      scene.mainClock.advanceTimeBy(1_500)
      val second = scene.onNodeWithTag("acrylic-visible").captureToImage().asAndroidBitmap()
      var changed = 0
      for (y in 8 until first.height - 8 step 8) for (x in 8 until first.width - 8 step 12) {
        val a = first.getPixel(x, y)
        val b = second.getPixel(x, y)
        if (
          kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) > 5 ||
            kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)) > 5
        )
          changed++
      }
      assertTrue("Acrylic should visibly flow, changed $changed samples", changed > 40)
      scene.runOnUiThread { visible = false }
      scene.mainClock.advanceTimeBy(100)
      val stopped = scene.onNodeWithTag("acrylic-visible").captureToImage().asAndroidBitmap()
      scene.mainClock.advanceTimeBy(2_000)
      val later = scene.onNodeWithTag("acrylic-visible").captureToImage().asAndroidBitmap()
      assertTrue("Acrylic should stop its clock while hidden", stopped.sameAs(later))
    } finally {
      cover.delete()
    }
  }
}
