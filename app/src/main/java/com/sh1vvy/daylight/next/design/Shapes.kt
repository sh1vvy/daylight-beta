// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** What a piece of content is decides its shape, everywhere. */
enum class ContentKind {
  MIX,
  STATION,
  ARTIST,
  PERSON,
  ALBUM,
  PLAYLIST,
  SONG,
  MOOD,
  GENRE,
}

/** Arch: fully rounded top, small bottom corners. */
class WindowShape(private val bottom: Dp = 16.dp) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
    val b = with(density) { bottom.toPx() }.coerceAtMost(size.minDimension / 2)
    val r = (size.width / 2).coerceAtMost(size.height - b).coerceAtLeast(0f)
    val path =
      Path().apply {
        moveTo(0f, r)
        arcTo(Rect(0f, 0f, size.width, 2 * r), 180f, 180f, false)
        lineTo(size.width, size.height - b)
        arcTo(Rect(size.width - 2 * b, size.height - 2 * b, size.width, size.height), 0f, 90f, false)
        lineTo(b, size.height)
        arcTo(Rect(0f, size.height - 2 * b, 2 * b, size.height), 90f, 90f, false)
        close()
      }
    return Outline.Generic(path)
  }

  override fun equals(other: Any?) = other is WindowShape && other.bottom == bottom

  override fun hashCode() = bottom.hashCode()
}

object DaylightShape {
  /** Mixes & stations. */
  // The arch is set aside for now (it fought the sky); mixes and stations take a soft, generous
  // rounded rectangle, a little rounder than a Pane.
  val Window: Shape = RoundedCornerShape(14)
  /** Artists & people. */
  val Sun: Shape = CircleShape
  /** Moods & genres. */
  val Capsule: Shape = RoundedCornerShape(50)

  /** Albums, playlists, songs: corner grows with size, 10–22dp. */
  fun pane(size: Dp): Shape = RoundedCornerShape(paneCorner(size))

  fun paneCorner(size: Dp): Dp = (size.value * .11f).coerceIn(10f, 22f).dp

  fun of(kind: ContentKind, size: Dp): Shape =
    when (kind) {
      ContentKind.MIX,
      ContentKind.STATION -> Window
      ContentKind.ARTIST,
      ContentKind.PERSON -> Sun
      ContentKind.MOOD,
      ContentKind.GENRE -> Capsule
      ContentKind.ALBUM,
      ContentKind.PLAYLIST,
      ContentKind.SONG -> pane(size)
    }
}
