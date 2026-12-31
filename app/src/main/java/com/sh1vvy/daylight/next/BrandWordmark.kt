// Copyright (C) 2026 sh1vvy. Owner-supplied Daylight wordmark.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun BrandWordmark(modifier: Modifier = Modifier) {
  BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
    Image(
      painterResource(R.drawable.daylight_wordmark),
      contentDescription = "Daylight",
      modifier =
        Modifier.width(minOf((maxWidth - 12.dp).coerceAtLeast(0.dp), 168.dp))
          .aspectRatio(2111f / 354f),
      contentScale = ContentScale.Fit,
      colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
    )
  }
}
