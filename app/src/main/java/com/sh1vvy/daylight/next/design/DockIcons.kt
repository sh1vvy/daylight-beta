// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Daylight's own dock glyphs ("Horizon"): Home is the sun on the horizon (a crescent moon at night), Discover a spark,
 * Library two panes, one behind the other. Each has a quiet line version and, for the chosen
 * tab, a filled one. Drawn on a 24-unit grid; the tint comes from the Icon.
 */
object DockIcons {
  private const val LINE = 1.8f

  // All three share one optical box: centred on the grid, about 14 to 16 units tall, so they sit
  // level in the dock and none looks smaller than the others.
  private const val HORIZON = "M3 18h18"
  private const val SUN = "M5.5 18a6.5 6.5 0 0 1 13 0"
  private const val RAYS = "M12 6v2.2M6.6 8.9l1.4 1.4M17.4 8.9l-1.4 1.4M2.8 12.7l1.65 0.95M21.2 12.7l-1.65 0.95"

  val Home = icon("Home") {
    line(HORIZON)
    line(SUN)
    line(RAYS)
  }

  val HomeActive = icon("HomeActive") {
    fill("${SUN}z")
    line(HORIZON)
    line(RAYS)
  }

  // Between sunset and sunrise Home is a crescent moon, opening to the upper right, in the same box.
  private const val MOON = "M11.54 4.88A7.4 7.4 0 1 0 19.92 13.26A6 6 0 0 1 11.54 4.88z"

  val HomeNight = icon("HomeNight") {
    line(MOON)
  }

  val HomeNightActive = icon("HomeNightActive") {
    fill(MOON)
    line(MOON)
  }

  private const val SPARK = "M11 5c0.87 4.99 2.61 6.73 7.6 7.6c-4.99 0.87 -6.73 2.61 -7.6 7.6c-0.87 -4.99 -2.61 -6.73 -7.6 -7.6c4.99 -0.87 6.73 -2.61 7.6 -7.6z"
  private const val DOT = "M18 5.6a1.3 1.3 0 1 0 2.6 0a1.3 1.3 0 1 0-2.6 0z"

  val Discover = icon("Discover") {
    line(SPARK)
    line(DOT)
  }

  val DiscoverActive = icon("DiscoverActive") {
    fill(SPARK)
    line(SPARK)
    fill(DOT)
  }

  private const val FRONT = "M7.45 7.25h5.6a3.2 3.2 0 0 1 3.2 3.2v5.6a3.2 3.2 0 0 1-3.2 3.2h-5.6a3.2 3.2 0 0 1-3.2-3.2v-5.6a3.2 3.2 0 0 1 3.2-3.2z"
  private const val BACK = "M8.25 4.75h8.5a3 3 0 0 1 3 3v8.5"

  val Library = icon("Library") {
    line(FRONT)
    line(BACK)
  }

  val LibraryActive = icon("LibraryActive") {
    fill(FRONT)
    line(FRONT)
    line(BACK)
  }

  private class Drawing(val builder: ImageVector.Builder) {
    fun line(d: String) {
      builder.addPath(
        addPathNodes(d),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = LINE,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
      )
    }

    fun fill(d: String) {
      builder.addPath(addPathNodes(d), fill = SolidColor(Color.Black))
    }
  }

  private fun icon(name: String, draw: Drawing.() -> Unit): ImageVector {
    val builder = ImageVector.Builder("Daylight.$name", 24.dp, 24.dp, 24f, 24f)
    Drawing(builder).draw()
    return builder.build()
  }
}
