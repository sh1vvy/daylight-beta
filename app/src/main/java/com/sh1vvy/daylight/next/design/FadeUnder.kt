// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * For a page whose title and chips stay put while its content scrolls up under them: the content
 * fades to nothing as it reaches the bottom of the [header] (its height in px), so there's never an
 * edge where it's cut off and whatever is behind the page shows clean above it.
 */
fun Modifier.fadeUnder(header: () -> Int): Modifier =
  graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
      drawContent()
      val span = 56.dp.toPx()
      // Gone by the header's bottom edge, fully back a little below it.
      val bottom = header().toFloat()
      val start = (bottom - span * .45f).coerceAtLeast(0f)
      drawRect(
        Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = start, endY = bottom + span * .55f),
        blendMode = BlendMode.DstIn,
      )
    }
