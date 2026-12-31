// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.core.DayPart
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.data.Conditions
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.sunText
import java.time.LocalDateTime
import kotlin.random.Random

/**
 * Home's suggestions offline: the same Stage, dealt only from songs on the phone. Your songs for
 * this hour lead, as online (without the host, who needs the network); then everything on the
 * phone, your downloads, and what you've played lately that's still here.
 */
internal fun offlineStageCards(part: DayPart, hourSongs: List<Track>, repeat: Pair<Track, Int>?, phone: List<DaylightModel.PhoneSong>, seed: Long): List<StageCard> {
  if (phone.isEmpty()) return emptyList()
  val random = Random(seed)
  val all = phone.map { it.track }
  val cards = stageCards(StageInputs(part, hourSongs = hourSongs, seed = seed, artist = habitArtist(hourSongs))).filterNot { it.action is StageAction.Station }.toMutableList()
  repeat?.let { (track, plays) ->
    cards += StageCard("repeat:${track.key}", "On repeat · $plays plays this week", stageTitle(track.title), track.artist, listOfNotNull(track.artwork), StageAction.Songs(listOf(track)))
  }
  val shuffled = all.shuffled(random)
  cards += StageCard("phone", if (all.size == 1) "The one song on your phone" else "All ${all.size} songs on your phone, shuffled", "On your phone", whoIsIn(shuffled), covers(shuffled), StageAction.Songs(shuffled))
  val kept = phone.filter { it.downloaded }.map { it.track }
  if (kept.size >= 3 && kept.size < all.size) cards += StageCard("downloads", "What you saved to play anywhere", "Your downloads", whoIsIn(kept), covers(kept), StageAction.Songs(kept))
  val lately = phone.filterNot { it.downloaded }.map { it.track }
  if (lately.size >= 3) cards += StageCard("lately", "Played lately, and still on the phone", "Played lately", whoIsIn(lately), covers(lately), StageAction.Songs(lately))
  return cards.distinctBy { it.id }.take(6)
}

/** "Wednesday evening. You're offline, with 48 songs on the phone." */
internal fun offlineStatement(now: LocalDateTime, conditions: Conditions?, temperature: Int?, songs: Int): String {
  val music =
    when (songs) {
      0 -> "You're offline, and nothing's on the phone yet."
      1 -> "You're offline, with one song on the phone."
      else -> "You're offline, with $songs songs on the phone."
    }
  return "${homeMoment(now, conditions, temperature)} $music"
}

/**
 * The Library offline: every song on the phone in one list, downloads and songs buffered whole
 * together. A download carries a small mark, since it's kept for good while a buffered song can
 * go when the buffer needs the room.
 */
@Composable
internal fun OfflineLibrary(phone: List<DaylightModel.PhoneSong>, onPlay: (List<Track>, Int) -> Unit, onShuffle: (List<Track>) -> Unit = { onPlay(it.shuffled(), 0) }, header: @Composable () -> Unit) {
  val c = LocalDaylightColors.current
  val tracks = phone.map { it.track }
  LazyColumn(
    Modifier.fillMaxSize().testTag("offline-library"),
    flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(),
    contentPadding = PaddingValues(bottom = dockPadding()),
  ) {
    item("header") { header() }
    item("summary") {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
          when (phone.size) {
            0 -> "Nothing on this phone yet"
            1 -> "1 song on this phone"
            else -> "${phone.size} songs on this phone"
          },
          Modifier.weight(1f),
          style = Voice.copy(fontSize = 15.sp),
          color = c.muted,
        )
        if (tracks.isNotEmpty())
          Row(
            Modifier.pressable(onClickLabel = "Shuffle") { onShuffle(tracks) }.padding(vertical = 10.dp).testTag("offline-shuffle"),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp), tint = c.sunText)
            Text("Shuffle", Modifier.padding(start = 6.dp), style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = c.sunText)
          }
      }
    }
    itemsIndexed(phone, key = { _, song -> song.track.key }, contentType = { _, _ -> "song" }) { index, song ->
      SongLine(song.track, { onPlay(tracks, index) }, kept = true) {
        if (song.downloaded) Icon(Icons.Rounded.DownloadDone, "Downloaded", Modifier.padding(start = 12.dp).size(18.dp), tint = c.muted)
      }
    }
  }
}

/**
 * A cover with no network to fetch it: the sizes the rest of the app asks for are tried in turn
 * (rows' shared 256 px, then the player's large one), since one of them is usually saved already.
 */
@Composable
internal fun KeptCover(artwork: String?, modifier: Modifier) {
  val sizes = remember(artwork) { listOfNotNull(artworkAt(artwork, 256), artworkAt(artwork, LARGE_ARTWORK_PX), artwork).distinct() }
  var at by remember(artwork) { mutableIntStateOf(0) }
  coil3.compose.AsyncImage(
    sizes.getOrNull(at),
    null,
    modifier,
    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
    onError = { if (at < sizes.size - 1) at++ },
  )
}
