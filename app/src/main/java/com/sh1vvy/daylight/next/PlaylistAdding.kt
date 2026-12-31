// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.design.*

/**
 * A song that could join the playlist: cover, title, artist and a round + that becomes a check
 * as it's added. Tapping the row plays it; a long press opens its menu; swiping from the right
 * queues it.
 */
@Composable
internal fun AddableSongRow(track: Track, liked: Boolean, menuId: String, onPlay: () -> Unit, onAdd: () -> Unit, onQueue: () -> Unit, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  var added by remember(track.key) { mutableStateOf(false) }
  Column(modifier) {
    SwipeSongRow(null, onQueue) {
      Row(
        Modifier.fillMaxWidth()
          .pressable(onClickLabel = "Play ${track.title}", onLongClickLabel = "More for ${track.title}", onLongClick = rememberSongMenuOpener(menuId), onClick = onPlay)
          .padding(start = Space.page, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // The page's own cover size and shape, so added songs line up with the songs above; the
        // words in Search's voice.
        Artwork(track, Modifier.size(48.dp).clip(DaylightShape.pane(48.dp)))
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
          Text(track.title, style = SearchVoice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(if (track.isMusicVideo) "Video · ${track.artist}" else track.artist, Modifier.padding(top = 2.dp), style = SearchVoice.copy(fontSize = 14.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
          Modifier.size(48.dp).pressable(enabled = !added, onClickLabel = "Add ${track.title}") {
            added = true
            onAdd()
          },
          contentAlignment = Alignment.Center,
        ) {
          Box(Modifier.size(36.dp).background(if (added) Sun else c.surfaceHigh, DaylightShape.Sun), contentAlignment = Alignment.Center) {
            SwapGlyph(if (added) Icons.Rounded.Check else Icons.Rounded.Add, if (added) "Added" else "Add", if (added) OnSun else c.text)
          }
        }
      }
    }
    SongMenu(menuId, track, liked)
  }
}

/**
 * An import's progress on its playlist's page: what's happening in one line, the count at the
 * right, and a Sun track under it that fills as songs are looked for (and runs on while saving).
 */
@Composable
internal fun ImportStatus(progress: DaylightModel.ImportProgress) {
  val c = LocalDaylightColors.current
  val words =
    when {
      progress.saving -> "Saving to YouTube Music"
      progress.upTo100 -> "Finding the first 100 songs from ${progress.service.title}"
      progress.partOf != null -> "Finding ${progress.total} of ${progress.partOf} songs from ${progress.service.title}"
      else -> "Finding ${progress.total} songs from ${progress.service.title}"
    }
  val fraction by androidx.compose.animation.core.animateFloatAsState(
    if (progress.saving) 1f else progress.looked / progress.total.coerceAtLeast(1).toFloat(),
    androidx.compose.animation.core.spring(1f, 200f),
    label = "import",
  )
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 6.dp, bottom = 14.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(words, Modifier.weight(1f), style = SearchVoice.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (!progress.saving) Text("${progress.found}", style = SearchVoice.copy(fontSize = 15.sp, fontFeatureSettings = "tnum"), color = c.muted)
    }
    Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(3.dp).background(c.text.copy(alpha = .1f), DaylightShape.Capsule)) {
      Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Sun, DaylightShape.Capsule))
    }
  }
}

/** A song an import couldn't find: dim, its name and artist; tapped, it's searched for. × lets it go. */
@Composable
internal fun MissingSongRow(song: com.sh1vvy.daylight.core.ImportedTrack, modifier: Modifier = Modifier, onLetGo: () -> Unit, onFind: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    modifier.fillMaxWidth().pressable(onClickLabel = "Find ${song.title}", onClick = onFind).padding(start = Space.page, end = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(48.dp).background(c.surface, DaylightShape.pane(48.dp)), contentAlignment = Alignment.Center) {
      Icon(androidx.compose.material.icons.Icons.Rounded.Search, null, Modifier.size(20.dp), tint = c.muted)
    }
    Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
      Text(song.title, style = SearchVoice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(song.artist, style = SearchVoice.copy(fontSize = 14.sp), color = c.muted.copy(alpha = .7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Box(Modifier.size(48.dp).pressable(onClickLabel = "Let ${song.title} go", onClick = onLetGo), contentAlignment = Alignment.Center) {
      Icon(androidx.compose.material.icons.Icons.Rounded.Close, "Let go", Modifier.size(18.dp), tint = c.muted)
    }
  }
}
