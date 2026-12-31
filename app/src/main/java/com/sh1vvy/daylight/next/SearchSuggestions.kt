// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import com.sh1vvy.daylight.next.design.rowGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.DayPart
import com.sh1vvy.daylight.core.LibraryArtist
import com.sh1vvy.daylight.core.Listen
import com.sh1vvy.daylight.core.SearchMatcher
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.hourOf
import com.sh1vvy.daylight.next.design.AppFont
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.sunText
import java.time.ZoneId

/** Search's own voice: Home's plain Figtree. */
internal val SearchVoice get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)

/** An artist search might be heading for, and why it's offered. */
internal data class ArtistHint(val name: String, val why: String, val artwork: String?)

/**
 * Who you're likely to search for now: whoever is playing, then the artists you play at this part
 * of the day (two plays or more), each with the real reason. Nothing is offered without one.
 */
internal fun artistHints(
  usual: List<Pair<String, Int>>,
  playing: Track?,
  library: List<LibraryArtist>,
  hour: Int,
  limit: Int = 5,
): List<ArtistHint> {
  val part = DayPart.of(hour)
  val portraits = library.associate { SearchMatcher.normalize(it.name) to it.artwork }
  val portrait = { name: String -> portraits[SearchMatcher.normalize(name)] }
  val partName =
    when (part) {
      DayPart.MORNING -> "this morning"
      DayPart.AFTERNOON -> "this afternoon"
      DayPart.EVENING -> "this evening"
      DayPart.LATE -> "late at night"
    }
  val now = playing?.artist?.let(::leadArtist)?.takeIf(String::isNotBlank)
  val others =
    usual
      .filter { (name, _) -> SearchMatcher.normalize(name) != now?.let(SearchMatcher::normalize) }
      .map { (name, plays) -> ArtistHint(name, "$plays plays $partName", portrait(name)) }
  return (listOfNotNull(now?.let { ArtistHint(it, "Playing now", portrait(it)) }) + others).take(limit)
}

/**
 * The artists you play at this part of the day (two plays or more), most played first. It reads the
 * whole listening log, Last.fm history included, so it runs off the main thread before search opens.
 */
internal fun usualArtists(listens: List<Listen>, zone: ZoneId, hour: Int, limit: Int = 6): List<Pair<String, Int>> {
  val part = DayPart.of(hour)
  return listens
    .filter { it.hourKnown && it.track.isPlayableMusic && DayPart.of(hourOf(it.at, zone)) == part }
    .groupingBy { leadArtist(it.track.artist) }
    .eachCount()
    .filter { (name, plays) -> name.isNotBlank() && plays >= 2 }
    .entries
    .sortedByDescending { it.value }
    .take(limit)
    .map { it.key to it.value }
}

/**
 * Everything search can finish a word into, most likely first: your recent searches, who you
 * play at this hour, your artists, then anyone you've played or liked.
 */
internal fun completionPool(recent: List<String>, hints: List<ArtistHint>, library: List<LibraryArtist>, played: List<Track>): List<String> =
  (recent + hints.map(ArtistHint::name) + library.map(LibraryArtist::name) + played.map { leadArtist(it.artist) })
    .filter(String::isNotBlank)
    .distinctBy(SearchMatcher::normalize)

/** The first candidate that starts with what's typed (two letters at least), or null. */
internal fun completion(typed: String, pool: List<String>): String? {
  if (typed.trim().length < 2 || typed.endsWith("  ")) return null
  return pool.firstOrNull { it.length > typed.length && it.startsWith(typed, ignoreCase = true) }
}

/** Draws the completion after the text, dim, without it being part of what's typed. */
internal class GhostCompletion(private val rest: String, private val color: Color) : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText {
    val shown = buildAnnotatedString {
      append(text)
      pushStyle(SpanStyle(color = color))
      append(rest)
      pop()
    }
    val length = text.length
    return TransformedText(
      shown,
      object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = offset
        override fun transformedToOriginal(offset: Int) = offset.coerceAtMost(length)
      },
    )
  }

  override fun equals(other: Any?) = other is GhostCompletion && other.rest == rest && other.color == color

  override fun hashCode() = rest.hashCode() * 31 + color.hashCode()
}

/** Rows arrive softly, and settle into place when others come or go. */
internal fun androidx.compose.foundation.lazy.LazyItemScope.arrive(): Modifier =
  Modifier.animateItem(
    fadeInSpec = androidx.compose.animation.core.tween(220, delayMillis = 40),
    placementSpec = androidx.compose.animation.core.spring(1f, 380f, androidx.compose.ui.unit.IntOffset.VisibilityThreshold),
    // Rows that leave go at once: with results changing on every letter, fading them out left
    // stale rows drawn over the new ones.
    fadeOutSpec = null,
  )

/** A section heading in Home's voice, with an optional quiet action at the right. */
@Composable
internal fun SearchHeading(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
  val c = LocalDaylightColors.current
  Row(modifier.fillMaxWidth().padding(horizontal = Space.page), verticalAlignment = Alignment.Bottom) {
    Text(title, Modifier.weight(1f), style = SearchVoice.copy(fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-.4).sp, fontWeight = FontWeight.Bold), color = c.text)
    if (action != null)
      Text(
        action,
        Modifier.pressable(onClickLabel = action, onClick = onAction).padding(vertical = 8.dp, horizontal = 4.dp),
        style = SearchVoice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        color = c.sunText,
      )
  }
}

/**
 * Search before you type: what you looked for lately, who you're likely after at this hour,
 * your artists, and what you opened. Each part shows only when there's something real in it.
 */
internal fun LazyListScope.searchSuggestions(
  recent: List<String>,
  hints: List<ArtistHint>,
  artists: List<LibraryArtist>,
  opened: List<CatalogCard>,
  onQuery: (String) -> Unit,
  onForget: (String) -> Unit,
  onClear: () -> Unit,
  onLibraryArtist: (LibraryArtist) -> Unit,
  loadArtist: suspend (LibraryArtist) -> Unit,
  onCard: (CatalogCard) -> Unit,
  loadPortrait: (String) -> Unit = {},
  columns: Int = 1,
) {
  if (recent.isNotEmpty()) {
    item("recent-heading", contentType = "heading") { SearchHeading("Recent", arrive().padding(bottom = 4.dp), action = "Clear", onAction = onClear) }
    run { rowGrid(recent.take(if (columns > 1) 6 else 5), columns, { _, it -> "recent:$it" }, "recent", line = { arrive() }) { _, query -> RecentLine(query, if (columns > 1) Modifier else arrive(), { onQuery(query) }) { onForget(query) } } }
  }
  if (hints.isNotEmpty()) {
    item("hints-heading", contentType = "heading") {
      SearchHeading("Right now", arrive().padding(top = if (recent.isEmpty()) 0.dp else 28.dp, bottom = 6.dp))
    }
    run {
      rowGrid(hints, columns, { _, it -> "hint:${it.name}" }, "hint", line = { arrive() }) { _, hint ->
        if (hint.artwork == null) LaunchedEffect(hint.name) { loadPortrait(hint.name) }
        HintLine(hint, if (columns > 1) Modifier else arrive()) { onQuery(hint.name) }
      }
    }
  }
  if (artists.isNotEmpty())
    item("your-artists", contentType = "artists") {
      Column(arrive().padding(top = if (recent.isEmpty() && hints.isEmpty()) 0.dp else 28.dp)) {
        SearchHeading("Your artists", Modifier.padding(bottom = 14.dp))
        LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          items(artists.take(12), key = LibraryArtist::id) { artist ->
            LaunchedEffect(artist.id) { loadArtist(artist) }
            ArtistSun(artist.name, artist.artwork) { onLibraryArtist(artist) }
          }
        }
      }
    }
  if (opened.isNotEmpty()) {
    item("opened-heading", contentType = "heading") { SearchHeading("Opened lately", arrive().padding(top = 28.dp, bottom = 6.dp)) }
    run { rowGrid(opened.take(if (columns > 1) columns * 2 else 4), columns, { _, it -> "opened:${it.id}" }, "opened", line = { arrive() }) { _, card -> OpenedLine(card, if (columns > 1) Modifier else arrive()) { onCard(card) } } }
  }
}

@Composable
private fun RecentLine(query: String, modifier: Modifier, onClick: () -> Unit, onForget: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    modifier.fillMaxWidth().pressable(onClickLabel = "Search for $query", onClick = onClick).padding(start = Space.page, end = 8.dp).heightIn(min = 48.dp).testTag("recent-search"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Rounded.History, null, Modifier.size(20.dp), tint = c.muted)
    Text(query, Modifier.weight(1f).padding(start = 14.dp), style = SearchVoice.copy(fontSize = 17.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Box(Modifier.size(48.dp).pressable(onClickLabel = "Remove $query from recent searches", onClick = onForget), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.Close, "Remove", Modifier.size(18.dp), tint = c.muted)
    }
  }
}

@Composable
private fun HintLine(hint: ArtistHint, modifier: Modifier, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    modifier.fillMaxWidth().pressable(onClickLabel = "Search for ${hint.name}", onClick = onClick).padding(horizontal = Space.page, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    SunPortrait(hint.name, hint.artwork, 46.dp)
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(hint.name, style = SearchVoice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(hint.why, style = SearchVoice.copy(fontSize = 14.sp), color = c.muted, maxLines = 1)
    }
  }
}

@Composable
private fun OpenedLine(card: CatalogCard, modifier: Modifier, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    modifier.fillMaxWidth().pressable(onClickLabel = "Open ${card.title}", onClick = onClick).padding(horizontal = Space.page, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val shape = if (card.kind == "artist") DaylightShape.Sun else RoundedCornerShape(9.dp)
    AsyncImage(card.artwork?.let { artworkAt(it, 144) }, null, Modifier.size(46.dp).clip(shape).background(c.surface), contentScale = ContentScale.Crop)
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(card.title, style = SearchVoice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      val what =
        when (card.kind) {
          "artist" -> "Artist"
          "album" -> "Album"
          else -> if (card.id == LIKED_ID) "Your likes" else "Playlist"
        }
      Text(what, style = SearchVoice.copy(fontSize = 14.sp), color = c.muted)
    }
  }
}

/** An artist as a Sun: their portrait, or their initial while there isn't one. */
@Composable
internal fun SunPortrait(name: String, artwork: String?, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  Box(modifier.size(size).clip(DaylightShape.Sun).background(c.surface), contentAlignment = Alignment.Center) {
    Text(
      name.take(1).uppercase(),
      Modifier.clearAndSetSemantics {},
      style = SearchVoice.copy(fontSize = (size.value * .4f).sp, fontWeight = FontWeight.Medium),
      color = c.muted,
    )
    if (artwork != null)
      AsyncImage(
        coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(artworkAt(artwork, 240)).crossfade(250).build(),
        null,
        Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
      )
  }
}

@Composable
private fun ArtistSun(name: String, artwork: String?, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val sun = if (com.sh1vvy.daylight.next.design.room.roomy) 112.dp else 84.dp
  Column(Modifier.width(sun).pressable(onClickLabel = "Open $name", onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
    SunPortrait(name, artwork, sun)
    Text(
      name,
      Modifier.padding(top = 8.dp),
      style = SearchVoice.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
      color = c.text,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
    )
  }
}
