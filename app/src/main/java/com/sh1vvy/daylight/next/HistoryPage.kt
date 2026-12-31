// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.Listen
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.design.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Words get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)

/**
 * Everything you've listened to, newest first, a day at a time: when each song started and, once
 * measured, how much of it you heard (a skip says so). Replay opens from the top. Only listens on
 * Daylight's log are here; before the log, just each song's last play.
 */
@Composable
internal fun HistoryPage(
  /** Listens played in Daylight, newest first. */
  listens: List<Listen>,
  /** This week's minutes for the Replay row, worked out by the model off the main thread. */
  weekMinutes: Int?,
  /** The Last.fm history still coming in, if it is. */
  building: com.sh1vvy.daylight.next.data.LastFmImport?,
  onReplay: () -> Unit,
  onPlay: (List<Track>, Int) -> Unit,
  header: @Composable () -> Unit = {},
) {
  val c = LocalDaylightColors.current
  val zone = remember { ZoneId.systemDefault() }
  val now = remember(listens) { System.currentTimeMillis() }
  val today = remember(now) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
  // Daylight's own listens (the model leaves Last.fm history out; it shows in Replay's numbers).
  val music = listens
  val days = remember(music) { music.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.toList() }
  val density = androidx.compose.ui.platform.LocalDensity.current
  val px = remember(density) { artworkRequestPx(with(density) { 48.dp.roundToPx() }) }
  // A tablet runs the rows under Library's title and tabs, on their margin, to the other margin.
  val r = room
  val start = if (r.roomy) r.margin - Space.page else 0.dp
  val end = start
  LazyColumn(Modifier.fillMaxSize().testTag("history"), flingBehavior = rememberGlideFling(), contentPadding = PaddingValues(start = start, end = end, bottom = dockPadding())) {
    item("header") { header() }
    item("replay") { ReplayEntry(weekMinutes, building, onReplay) }
    item("lastfm") { LastFmOffer() }
    if (days.isEmpty())
      item("empty") { EmptyPage(Icons.Rounded.History, "Your listening, day by day", "Songs you play will appear here.") }
    days.forEach { (day, of) ->
      item("day:$day") {
        val minutes = (of.filterNot { it.skipped }.sumOf { it.minutesMs } / 60_000).toInt()
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 26.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
          Text(dayName(day, today), Modifier.weight(1f), style = Words.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold), color = c.text)
          if (minutes > 0) Text("$minutes min", style = Words.copy(fontSize = 13.sp), color = c.muted)
        }
      }
      // A day's plays run two or three across on a tablet, in the order they were played.
      run {
        rowGrid(of, r.rowColumns, { _, it -> "play:${it.track.key}:${it.at}" }, "listen") { _, listen ->
          HistoryRow(listen, zone, px) { onPlay(of.map { it.track }.distinctBy { it.key }, of.map { it.track }.distinctBy { it.key }.indexOfFirst { it.key == listen.track.key }.coerceAtLeast(0)) }
        }
      }
    }
  }
}

/**
 * The way into Replay: a quiet row like the Library's others, led by Replay's ring (soft blobs
 * melting into each other, in the page's ink) and the word "Replay" in Replay's own face. Pressing it blooms the
 * mark and sends light along the word; then the ring and the word lift out of the row and
 * become Replay's title, while the page's light spreads from the mark (see ReplayDoor). It comes back here
 * when Replay closes.
 */
@Composable
private fun ReplayEntry(minutes: Int?, building: com.sh1vvy.daylight.next.data.LastFmImport?, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val scope = rememberCoroutineScope()
  val bloom = remember { Animatable(0f) }
  var markCentre by remember { mutableStateOf(Offset.Zero) }
  var wordBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
  var ringBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
  // When Replay asks where the door is, it answers at once (it may not move, so no new layout would).
  // Read here, not only in the effect, so the row answers as soon as it's asked even when it hasn't moved.
  val asked = ReplayDoor.landing
  SideEffect {
    if (asked && ReplayDoor.source == "history" && wordBounds != androidx.compose.ui.geometry.Rect.Zero) {
      ReplayDoor.liveWord = wordBounds
      ReplayDoor.liveRing = ringBounds
    }
  }
  Row(
    Modifier.fillMaxWidth()
      .pressable(onClickLabel = "Open Replay") {
        if (ReplayDoor.away) return@pressable
        ReplayDoor.origin = markCentre
        ReplayDoor.word = wordBounds
        ReplayDoor.ring = ringBounds
        ReplayDoor.wordSize = ReplayRowWord
        ReplayDoor.source = "history"
        ReplayDoor.ink = c.text
        scope.launch {
          if (!reduced) {
            launch {
              bloom.animateTo(1f, androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing))
              bloom.animateTo(0f, androidx.compose.animation.core.tween(700))
            }
            kotlinx.coroutines.delay(200)
          }
          onClick()
        }
      }
      .padding(horizontal = Space.page, vertical = 10.dp)
      .testTag("history-replay"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    ReplayRing(
      Modifier.size(40.dp).onGloballyPositioned {
        markCentre = it.boundsInRoot().center
        ringBounds = it.boundsInRoot()
        if (ReplayDoor.landing && ReplayDoor.source == "history") ReplayDoor.liveRing = ringBounds
      }.graphicsLayer {
        alpha = if (ReplayDoor.away) 0f else 1f
        val s = 1f + .12f * bloom.value
        scaleX = s
        scaleY = s
      },
      c.text,
    )
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      val b = bloom.value
      Text(
        "Replay",
        Modifier.onGloballyPositioned {
          wordBounds = it.boundsInRoot()
          if (ReplayDoor.landing && ReplayDoor.source == "history") ReplayDoor.liveWord = wordBounds
        }.graphicsLayer { alpha = if (ReplayDoor.away) 0f else 1f },
        style =
          ReplayStyle(ReplayRowWord).copy(
            // The press sends light along the word, left to right.
            brush =
              if (b > 0f) Brush.linearGradient(listOf(c.text, c.accent, Sun, c.text), start = Offset(-280f + 560f * b, 0f), end = Offset(-40f + 560f * b, 40f))
              else null,
          ),
        color = c.text,
      )
      Text(
        when {
          building != null && building.total > 0 -> "Building from Last.fm · ${building.kept * 100 / building.total}%"
          minutes != null -> "${String.format(Locale.getDefault(), "%,d", minutes)} minutes this week"
          else -> ""
        },
        Modifier.padding(top = 2.dp),
        style = Words.copy(fontSize = 13.sp),
        color = c.muted,
      )
    }
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.muted)
  }
}

@Composable
private fun HistoryRow(listen: Listen, zone: ZoneId, px: Int, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val time = remember(listen.at) { Instant.ofEpochMilli(listen.at).atZone(zone).toLocalTime().format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())).lowercase() }
  val heard = listen.heardMs
  val length = listen.track.durationMs
  // How much was heard, as a hairline under the title: full for a whole play, short for a skip.
  val fraction = if (heard != null && length > 0) (heard.toFloat() / length).coerceIn(0f, 1f) else null
  val scale = room.rowScale
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Play ${listen.track.title}", onClick = onClick).padding(horizontal = Space.page, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    AsyncImage(artworkAt(listen.track.artwork, px), null, Modifier.size(48.dp * scale).clip(DaylightShape.pane(48.dp * scale)).background(c.surface), contentScale = ContentScale.Crop)
    Column(Modifier.weight(1f).padding(start = 14.dp * scale)) {
      Text(listen.track.title, style = Words.copy(fontSize = 16.sp * scale, fontWeight = FontWeight.Medium), color = if (listen.skipped) c.muted else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(
        listen.track.artist + if (listen.skipped) " · skipped" else "",
        style = Words.copy(fontSize = 13.sp * scale),
        color = c.muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (fraction != null)
        Box(
          Modifier.padding(top = 6.dp).fillMaxWidth(.5f).height(2.dp).drawBehind {
            drawRoundRect(c.text.copy(alpha = .12f), cornerRadius = CornerRadius(size.height))
            drawRoundRect(if (listen.skipped) c.muted else c.accent, Offset.Zero, Size(size.width * fraction, size.height), CornerRadius(size.height))
          }
        )
    }
    Text(time, Modifier.padding(start = 10.dp), style = Words.copy(fontSize = 13.sp * scale), color = c.muted)
  }
}

private fun dayName(day: LocalDate, today: LocalDate): String =
  when (day) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else ->
      if (day.isAfter(today.minusDays(7))) day.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()))
      else day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE d MMMM" else "d MMMM yyyy", Locale.getDefault()))
  }
