// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale

/**
 * Light from an object: a soft pool of [color] painted behind it, feathered to nothing, slightly
 * below centre as if lit from above. Used instead of coloured elevation shadows, which Android
 * draws with a thin hard rim that reads as a border around covers and buttons.
 */
fun Modifier.glow(color: Color, alpha: Float = .5f, spread: Float = .78f, drop: Float = .08f): Modifier =
  drawBehind {
    if (size.width <= 0f || size.height <= 0f) return@drawBehind
    val centre = Offset(size.width / 2f, size.height / 2f + size.height * drop)
    val radius = size.width * spread
    scale(1f, size.height / size.width, centre) {
      drawCircle(
        Brush.radialGradient(0f to color.copy(alpha = alpha), .55f to color.copy(alpha = alpha * .35f), 1f to Color.Transparent, center = centre, radius = radius),
        radius,
        centre,
      )
    }
  }
