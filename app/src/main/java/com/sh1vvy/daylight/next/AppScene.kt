// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.launch

@Stable
class PlayerHost(private val scope: kotlinx.coroutines.CoroutineScope) {
  val expansion = Animatable(0f)
  var visible by mutableStateOf(false)
    private set

  /** Settling into the pill: still drawn, but the page beneath already takes touches around it. */
  var closing by mutableStateOf(false)
    private set

  var miniSurface: Rect? = null
  var miniArtwork: Rect? = null
  /** The mini cover's corner when it isn't the usual pane (round, tucked beside the dock). */
  var miniArtworkCorner: Float? = null
  var height = 1f
  private var drag by mutableFloatStateOf(0f)
  private var job: kotlinx.coroutines.Job? = null

  fun fraction() = (expansion.value - drag / height.coerceAtLeast(1f)).coerceIn(0f, 1f)

  fun open(reduced: Boolean) {
    settle(1f, 0f, reduced)
  }

  fun close(reduced: Boolean) {
    settle(0f, 0f, reduced)
  }

  /** Positive [delta] pulls the player down towards the pill, negative lifts the pill open. */
  fun drag(delta: Float) {
    job?.cancel()
    visible = true
    closing = false
    val h = height.coerceAtLeast(1f)
    drag = (drag + delta).coerceIn(-(1f - expansion.value) * h, expansion.value * h)
  }

  fun release(velocity: Float, reduced: Boolean) {
    settle(dockTarget(expansion.value, fraction(), velocity), -velocity / height.coerceAtLeast(1f), reduced)
  }

  private fun settle(target: Float, velocity: Float, reduced: Boolean) {
    job?.cancel()
    val start = fraction()
    visible = true
    closing = target == 0f
    job =
      scope.launch {
        expansion.snapTo(start)
        drag = 0f
        if (reduced) expansion.snapTo(target)
        else expansion.animateTo(target, spring(.9f, 300f), velocity)
        if (target == 0f) {
          visible = false
          closing = false
        }
      }
  }
}

/** Largest square YouTube's image server returns; asking for more still gives 1400. */
internal const val LARGE_ARTWORK_PX = 1400

/** Rewrites a Google image URL's w/h size parameters to [px]; other hosts are left alone. */
internal fun artworkAt(url: String?, px: Int): String? {
  if (url == null) return null
  // A plain look at the host rather than a URI parse: this runs for every cover a page composes.
  val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
  if (host != "lh3.googleusercontent.com" && host != "yt3.googleusercontent.com") return url
  return url.replace(sizeParam) { "${it.groupValues[1]}$px" }
}

/** Request size for a slot [widthPx] wide: rounded up to 256 px steps so caches stay shared. */
internal fun artworkRequestPx(widthPx: Int): Int =
  ((widthPx + 255) / 256 * 256).coerceIn(256, LARGE_ARTWORK_PX)

/**
 * Where the dock settles after a drag: a fling decides outright; otherwise the player opens once
 * lifted past 28% from the pill, and closes once pulled below 72% from open.
 */
internal fun dockTarget(startedAt: Float, fraction: Float, velocity: Float): Float =
  when {
    velocity > 1000f -> 0f
    velocity < -1000f -> 1f
    startedAt < .5f -> if (fraction > .28f) 1f else 0f
    else -> if (fraction < .72f) 0f else 1f
  }

@Composable
internal fun Artwork(track: Track, modifier: Modifier, detail: Boolean = false) {
  val original = track.artwork
  BoxWithConstraints(
    modifier.background(MaterialTheme.colorScheme.secondaryContainer),
    contentAlignment = Alignment.Center,
  ) {
    val px = if (constraints.hasBoundedWidth) artworkRequestPx(constraints.maxWidth) else LARGE_ARTWORK_PX
    val larger = remember(original, detail, px) { if (detail) artworkAt(original, px) else original }
    var failed by remember(larger) { mutableStateOf(false) }
    if (original != null) {
      // The small cover is usually cached already: it holds the space while the large one
      // loads, so the sleeve never pops from empty.
      AsyncImage(original, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      if (larger != original && !failed)
        AsyncImage(
          coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
            .data(larger)
            .size(px, px)
            .crossfade(250)
            .build(),
          null,
          Modifier.fillMaxSize(),
          contentScale = ContentScale.Crop,
          onError = { failed = true },
        )
    } else
      Icon(
        Icons.Rounded.MusicNote,
        null,
        Modifier.size(36.dp),
        tint = MaterialTheme.colorScheme.onSecondaryContainer,
      )
  }
}

@Composable
internal fun StateMessage(text: String) {
  Text(
    text,
    Modifier.padding(horizontal = Space.page, vertical = 24.dp),
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
internal fun TrackList(
  tracks: List<Track>,
  liked: List<Track>,
  playback: DaylightModel.Playback,
  onPlay: (Int) -> Unit,
  bestMatch: Track? = null,
) {
  val likedKeys = remember(liked) { liked.map(Track::key).toSet() }
  LazyColumn(
    Modifier.fillMaxSize().testTag("track-list"),
    flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = Space.page, end = Space.page, top = 8.dp, bottom = dockPadding()),
  ) {
    bestMatch?.let { best ->
      item("best-match", contentType = "best-match") {
        Column(Modifier.padding(bottom = 18.dp)) {
          Text(
            "Best match",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = 12.dp),
          )
          val press = rememberPress()
          Surface(
            onClick = { onPlay(tracks.indexOfFirst { it.key == best.key }.coerceAtLeast(0)) },
            enabled = playback.connected,
            shape = Shape.card,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().pressGate(press).testTag("best-match"),
            interactionSource = press,
          ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
              Artwork(best, Modifier.size(76.dp).clip(Shape.artwork))
              Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                  best.title,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                  style = MaterialTheme.typography.titleLarge,
                )
                Text(
                  best.artist,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Icon(Icons.Rounded.PlayArrow, "Play ${best.title}", Modifier.size(28.dp))
            }
          }
          if (tracks.size > 1)
            Text(
              "Songs",
              style = MaterialTheme.typography.titleLarge,
              modifier = Modifier.padding(top = 24.dp),
            )
        }
      }
    }
    itemsIndexed(
      tracks,
      key = { index, track -> "$index:${track.key}" },
      contentType = { _, _ -> "track" },
    ) { index, track ->
      if (track.key == bestMatch?.key) return@itemsIndexed
      MusicSongRow(track, track.key in likedKeys, playback, { onPlay(index) }, "songs:$index:${track.key}", inset = 0.dp)
    }
  }
}

private val sizeParam = Regex("(?<=[=-])([wh])[0-9]+")
