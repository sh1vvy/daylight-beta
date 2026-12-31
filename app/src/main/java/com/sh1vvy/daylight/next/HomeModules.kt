// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.HomeSection
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.design.*

/*
 * Home, below the fold: each YouTube Music shelf is drawn by a module chosen from what it holds,
 * so the scroll keeps changing rhythm.
 */

/** Which module a shelf gets. Decided by its contents first, its title second. */
enum class HomeModule {
  NEW_RELEASES,
  LISTEN_AGAIN,
  FORGOTTEN,
  CHART,
  ARTISTS,
  MOODS,
  SONGS,
  COLLECTIONS,
}

internal fun moduleOf(section: HomeSection): HomeModule {
  val title = section.title.lowercase()
  val cards = section.cards
  return when {
    cards.all { it.kind == "category" } -> HomeModule.MOODS
    cards.all { it.kind == "artist" } -> HomeModule.ARTISTS
    "forgotten" in title && cards.count { it.track != null } >= 3 -> HomeModule.FORGOTTEN
    "new release" in title || "new albums" in title || "albums & singles" in title || " is here" in title || "out now" in title || "new music" in title ->
      HomeModule.NEW_RELEASES
    "listen again" in title || "play again" in title || title == BACK_IN_ROTATION_TITLE.lowercase() -> HomeModule.LISTEN_AGAIN
    "chart" in title || "trending" in title || title.startsWith("top ") -> HomeModule.CHART
    cards.all { it.track != null } -> HomeModule.SONGS
    else -> HomeModule.COLLECTIONS
  }
}

private const val BACK_IN_ROTATION_TITLE = "Back in rotation"

/** The release a shelf is about, from titles like "'expectations' is here"; null otherwise. */
internal fun spotlightOf(title: String): String? =
  spotlightPattern.find(title.trim())?.groupValues?.get(1)

private fun foldTitle(text: String): String = com.sh1vvy.daylight.core.SearchMatcher.normalize(text)

@Composable
internal fun HomeModuleView(
  section: HomeSection,
  onCard: (CatalogCard) -> Unit,
  onPlayTrack: (Track) -> Unit,
  onPlayTracks: (List<Track>, Int) -> Unit = { t, i -> t.getOrNull(i)?.let(onPlayTrack) },
) {
  when (moduleOf(section)) {
    HomeModule.NEW_RELEASES -> NewReleases(section, onCard)
    HomeModule.LISTEN_AGAIN -> ListenAgainGrid(section, onCard)
    HomeModule.FORGOTTEN -> ForgottenFavourites(section, onPlayTracks)
    HomeModule.CHART -> ChartList(section, onCard, onPlayTrack)
    HomeModule.ARTISTS -> ArtistSuns(section, onCard)
    HomeModule.MOODS -> MoodCapsules(section, onCard)
    HomeModule.SONGS -> TrackPages(section, onPlayTrack)
    HomeModule.COLLECTIONS ->
      Shelf(section.title) {
        items(section.cards, key = CatalogCard::id) { card ->
          val kind = card.contentKind()
          ShapedTile(card.title, card.subtitle, card.artwork, DaylightShape.of(kind, 124.dp), 124.dp, centred = kind == ContentKind.ARTIST, morphKey = morphKeyOf(card)) { onCard(card) }
        }
      }
  }
}

/** Section heading with an optional trailing action in Sun. */
@Composable
internal fun ModuleHeader(
  title: String,
  action: String? = null,
  /** Its side margin: the page's, or a row's own inside a list already held in. */
  margin: androidx.compose.ui.unit.Dp = room.margin,
  onAction: () -> Unit = {},
) {
  val c = LocalDaylightColors.current
  Row(
    // One height whether or not there's an action, so every section starts on the same rhythm.
    Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = margin),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(title, Modifier.weight(1f), style = sectionTitle, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (action != null)
      Box(
        Modifier.heightIn(min = 40.dp).background(c.surface, DaylightShape.Capsule).pressable(onClickLabel = action, onClick = onAction).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(action, style = tileTitle, color = c.text)
      }
  }
}

/** Space between a section's heading and what it holds; the same in every module. */
internal val HeaderGap = 12.dp

/** Space between Home's sections. */
internal val SectionGap = 32.dp

/**
 * "Because you play …": a small Sun of the artist you play most lately, the name condensed and
 * big, then the artists their fans also play. Built from your own history and the artist's page,
 * so it appears only when both are real.
 */
@Composable
internal fun BecauseYouPlayRow(row: DaylightModel.BecauseYouPlay, onCard: (CatalogCard) -> Unit) {
  val c = LocalDaylightColors.current
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap), modifier = Modifier.testTag("home-because")) {
    Row(
      Modifier.fillMaxWidth()
        .padding(horizontal = room.margin)
        .pressable(onClickLabel = "Open ${row.artist.title}") { onCard(row.artist) },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      AsyncImage(
        row.artist.artwork?.let { artworkAt(it, 256) },
        null,
        Modifier.size(48.dp).clip(DaylightShape.Sun).background(c.surface),
        contentScale = ContentScale.Crop,
      )
      Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text("Because you play", style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted)
        Text(
          row.artist.title,
          style = DaylightText.artistName.copy(fontSize = 30.sp, lineHeight = 30.sp, letterSpacing = (-.6).sp),
          color = c.text,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      items(row.related, key = CatalogCard::id) { card ->
        ShapedTile(card.title, card.subtitle, card.artwork?.let { artworkAt(it, 384) }, DaylightShape.Sun, 112.dp, centred = true, morphKey = morphKeyOf(card)) { onCard(card) }
      }
    }
  }
}

/** Quick picks: four rows per column on the page grid, the next column peeking, and Play all. */
@Composable
internal fun QuickPicksPager(section: HomeSection, onPlayTrack: (Track) -> Unit, onPlayAll: (List<Track>, Int) -> Unit) {
  val tracks = remember(section.cards) { section.cards.mapNotNull { it.track } }
  val pages = androidx.compose.foundation.lazy.rememberLazyListState()
  // Light from the page in view: its first cover's colour washes softly behind the section and
  // cross-fades (the light token) as the pages turn.
  val page by remember { derivedStateOf { pages.firstVisibleItemIndex } }
  val palette = rememberArtworkPalette(tracks.getOrNull(page * 4)?.artwork)
  // Under the Daylight sky the wash reads as a dark stain on the sky, so it's only for the themes
  // with a page of their own.
  val underSky = com.sh1vvy.daylight.next.design.LocalUnderSky.current
  Box {
    if (!underSky) Box(
      Modifier.matchParentSize().drawBehind {
        val radius = size.width * .75f
        scale(1f, size.height / size.width * 1.3f, androidx.compose.ui.geometry.Offset(size.width * .3f, size.height * .55f)) {
          drawCircle(
            Brush.radialGradient(
              listOf(palette.tone.copy(alpha = .55f), palette.tone.copy(alpha = .18f), palette.tone.copy(alpha = 0f)),
              androidx.compose.ui.geometry.Offset(size.width * .3f, size.height * .55f),
              radius,
            ),
            radius,
            androidx.compose.ui.geometry.Offset(size.width * .3f, size.height * .55f),
          )
        }
      }
    )
    Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
      ModuleHeader(section.title, "Play all") { onPlayAll(tracks, 0) }
      // Each pick is its own start: tapping one plays it with its own radio after it, not the
      // rest of this shelf. "Play all" is the way to play the shelf itself.
      if (room.roomy) QuickPicksPages(tracks, pages) { track -> onPlayTrack(track) }
      else SongColumns(tracks, 4, "quick-picks", pages) { track, _ -> onPlayTrack(track) }
    }
  }
}

/**
 * Quick picks on a tablet: pages of four rows side by side, two upright and three sideways, the
 * next page's edge just showing. A fling settles on a page edge.
 */
@Composable
private fun QuickPicksPages(tracks: List<Track>, state: androidx.compose.foundation.lazy.LazyListState, onPlay: (Track) -> Unit) {
  val columns = remember(tracks) { tracks.chunked(4) }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val window = room
    val margin = window.margin
    val gap = 24.dp
    val shown = if (window.width >= 1200.dp) 3 else 2
    val width = (maxWidth - margin * 2 - gap * (shown - 1) - 36.dp) / shown
    LazyRow(
      state = state,
      contentPadding = PaddingValues(horizontal = margin),
      horizontalArrangement = Arrangement.spacedBy(gap),
      flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(state),
      modifier = Modifier.testTag("home-quick-picks"),
    ) {
      items(columns.size, key = { "quick-picks:$it" }) { index ->
        Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          columns[index].forEach { track -> RecentRow(track, inset = 0.dp) { onPlay(track) } }
        }
      }
    }
  }
}


/** The newest release lit by its own cover, then the rest as smaller Panes. */
@Composable
internal fun NewReleases(section: HomeSection, onCard: (CatalogCard) -> Unit) {
  // The feature is the release itself (an album or single), not a playlist that mentions it. A
  // shelf that names its release leads with that one.
  val named = spotlightOf(section.title)?.let(::foldTitle)
  val lead =
    named?.let { name -> section.cards.firstOrNull { foldTitle(it.title).startsWith(name) } }
      ?: section.cards.firstOrNull { it.kind == "album" }
      ?: section.cards.firstOrNull { it.track != null }
      ?: section.cards.first()
  val palette = rememberArtworkPalette(lead.artwork)
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    ModuleHeader(section.title)
    Row(
      Modifier.padding(horizontal = room.margin)
        .fillMaxWidth()
        .glow(palette.glow, alpha = .3f, spread = .62f)
        .clip(DaylightShape.pane(320.dp))
        .background(Brush.linearGradient(listOf(palette.tone, palette.deep)))
        .pressable(onClickLabel = "Open ${lead.title}") { onCard(lead) }
        .padding(16.dp)
        .testTag("home-new-release"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      AsyncImage(
        lead.artwork?.let { artworkAt(it, 512) },
        null,
        Modifier.size(if (room.roomy) 200.dp else 124.dp).clip(DaylightShape.pane(if (room.roomy) 200.dp else 124.dp)),
        contentScale = ContentScale.Crop,
      )
      Column(Modifier.weight(1f).padding(start = if (room.roomy) 28.dp else 16.dp)) {
        Text(
          if (lead.kind == "album") "NEW ALBUM" else "NEW RELEASE",
          color = Sun,
          fontFamily = AppFont,
          fontWeight = FontWeight.SemiBold,
          fontSize = 12.sp,
          letterSpacing = 1.2.sp,
        )
        Text(
          lead.title,
          Modifier.padding(top = 6.dp),
          style = DaylightText.artistName.copy(fontSize = if (room.roomy) 44.sp else 28.sp, lineHeight = if (room.roomy) 44.sp else 28.sp, letterSpacing = (-.6).sp),
          color = palette.ink,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (lead.subtitle.isNotBlank())
          Text(lead.subtitle, Modifier.padding(top = 4.dp), style = tileSubtitle.copy(fontSize = 13.sp), color = palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(
          Modifier.padding(top = 12.dp).size(44.dp).background(palette.glow, DaylightShape.Sun),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Rounded.PlayArrow, null, Modifier.size(24.dp), tint = palette.onGlow)
        }
      }
    }
    val rest = section.cards.filterNot { it.id == lead.id }
    if (rest.isNotEmpty())
      LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(rest, key = CatalogCard::id) { card ->
          ShapedTile(card.title, card.subtitle, card.artwork, DaylightShape.pane(116.dp), 116.dp, morphKey = morphKeyOf(card)) { onCard(card) }
        }
      }
  }
}

@Composable
private fun tint(card: CatalogCard) = rememberArtworkPaletteTarget(card.artwork)

/** Listen again: a dense two-column grid of small tiles; each keeps its shape. */
@Composable
internal fun ListenAgainGrid(section: HomeSection, onCard: (CatalogCard) -> Unit) {
  val c = LocalDaylightColors.current
  // Two across on a phone; three upright on a tablet, four sideways (two rows either way).
  val across = room.let { if (!it.roomy) 2 else if (it.width >= 1200.dp) 4 else 3 }
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    ModuleHeader(section.title)
    Column(Modifier.padding(horizontal = room.margin), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      section.cards.take(if (across == 2) 8 else across * 2).chunked(across).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          pair.forEach { card ->
            Row(
              Modifier.weight(1f)
                .height(64.dp)
                .clip(DaylightShape.pane(64.dp))
                // Each tile is tinted by its own cover, so the grid reads as colours, not grey.
                .background(Brush.horizontalGradient(listOf(androidx.compose.ui.graphics.lerp(c.surface, tint(card).tone, .55f), c.surface)))
                .pressable(onClickLabel = card.title) { onCard(card) }
                .padding(4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              AsyncImage(
                card.artwork,
                null,
                Modifier.size(56.dp).clip(DaylightShape.of(card.contentKind(), 56.dp)).background(c.surfaceHigh),
                contentScale = ContentScale.Crop,
              )
              Text(
                card.title,
                Modifier.weight(1f).padding(horizontal = 10.dp),
                style = tileTitle,
                color = c.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          repeat(across - pair.size) { Spacer(Modifier.weight(1f)) }
        }
      }
    }
  }
}

/** Forgotten favourites: an editorial card with a fanned stack of three covers. */
@Composable
internal fun ForgottenFavourites(section: HomeSection, onPlayTracks: (List<Track>, Int) -> Unit) {
  val c = LocalDaylightColors.current
  // Its songs, played as a queue: that's what the card promises.
  val songs = remember(section.cards) { section.cards.mapNotNull { it.track } }
  val covers = section.cards.filter { it.track != null }.take(3)
  Row(
    Modifier.padding(horizontal = room.margin)
      .fillMaxWidth()
      .clip(DaylightShape.pane(320.dp))
      .background(c.surface)
      .pressable(onClickLabel = "Play ${section.title}") { onPlayTracks(songs, 0) }
      .padding(18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(section.title, style = homeAccent.copy(fontSize = 30.sp, lineHeight = 30.sp), color = c.text)
      Text("${songs.size} songs waiting", Modifier.padding(top = 6.dp), style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted)
      Box(Modifier.padding(top = 14.dp).size(44.dp).background(Sun, DaylightShape.Sun), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.PlayArrow, "Play ${section.title}", Modifier.size(24.dp), tint = OnSun)
      }
    }
    Box(Modifier.size(132.dp, 120.dp)) {
      covers.reversed().forEachIndexed { i, card ->
        val turn = (covers.size - 1 - i)
        AsyncImage(
          card.artwork,
          null,
          Modifier.align(Alignment.CenterEnd)
            .offset(x = (-turn * 18).dp)
            .graphicsLayer { rotationZ = -8f * turn }
            .size(96.dp)
            .clip(DaylightShape.pane(96.dp))
            .background(c.surfaceHigh),
          contentScale = ContentScale.Crop,
        )
      }
    }
  }
}

/** Charts and trending: big serif rank numbers, No. 1 in Sun. */
@Composable
internal fun ChartList(section: HomeSection, onCard: (CatalogCard) -> Unit, onPlayTrack: (Track) -> Unit, limit: Int = 5) {
  val c = LocalDaylightColors.current
  // On a tablet the ranks read down two columns (1–3 beside 4–5), so no row runs across the screen.
  val window = room
  val shown = section.cards.take(limit)
  val row = @Composable { i: Int, card: CatalogCard, inset: androidx.compose.ui.unit.Dp ->
    Row(
      Modifier.fillMaxWidth()
        .pressable(onClickLabel = card.title) { card.track?.let(onPlayTrack) ?: onCard(card) }
        .padding(horizontal = inset, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "${i + 1}",
        Modifier.width(40.dp),
        style = homeAccent.copy(fontSize = 30.sp, lineHeight = 32.sp),
        color = if (i == 0) Sun else c.muted,
      )
      AsyncImage(card.artwork, null, Modifier.size(52.dp).clip(DaylightShape.of(card.contentKind(), 52.dp)).background(c.surface), contentScale = ContentScale.Crop)
      Column(Modifier.weight(1f).padding(start = 14.dp)) {
        Text(card.title, style = tileTitle.copy(fontSize = 15.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (card.subtitle.isNotBlank()) Text(card.subtitle, style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
  Column {
    ModuleHeader(section.title)
    Spacer(Modifier.height(HeaderGap - 6.dp))
    if (window.roomy) {
      val half = (shown.size + 1) / 2
      Row(Modifier.fillMaxWidth().padding(horizontal = window.margin), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        listOf(0 until half, half until shown.size).forEach { range ->
          Column(Modifier.weight(1f)) { range.forEach { i -> row(i, shown[i], 0.dp) } }
        }
      }
    } else shown.forEachIndexed { i, card -> row(i, card, window.margin) }
  }
}

/** Artists: Suns with their names beneath. */
@Composable
internal fun ArtistSuns(section: HomeSection, onCard: (CatalogCard) -> Unit) {
  Shelf(section.title) {
    items(section.cards, key = CatalogCard::id) { card ->
      ShapedTile(card.title, card.subtitle, card.artwork?.let { artworkAt(it, 384) }, DaylightShape.Sun, 112.dp, centred = true, morphKey = morphKeyOf(card)) { onCard(card) }
    }
  }
}

/** Moods and genres: wrapping capsules. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoodCapsules(section: HomeSection, onCard: (CatalogCard) -> Unit) {
  val c = LocalDaylightColors.current
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    ModuleHeader(section.title)
    FlowRow(
      Modifier.padding(horizontal = room.margin),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      section.cards.take(16).forEach { card ->
        Box(
          Modifier.heightIn(min = 44.dp)
            .cardOrigin("mood:${card.id}", DaylightShape.Capsule)
            .border(1.dp, c.surfaceHigh, DaylightShape.Capsule)
            .background(c.surface, DaylightShape.Capsule)
            .pressable(onClickLabel = card.title) { onCard(card) }
            .padding(horizontal = 18.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(card.title, style = tileTitle, color = c.text)
        }
      }
    }
  }
}

/**
 * While Home first loads: the real layout in outline (Quick picks rows, then the Made for you
 * arches), never a spinner, so nothing jumps when the feed lands.
 */
@Composable
internal fun HomeSkeleton() {
  val c = LocalDaylightColors.current
  val fill = c.surface.copy(alpha = .7f)
  Column(verticalArrangement = Arrangement.spacedBy(SectionGap), modifier = Modifier.testTag("home-skeleton")) {
    Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
      Box(Modifier.heightIn(min = 40.dp).padding(horizontal = room.margin), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.size(132.dp, 22.dp).background(fill, DaylightShape.Capsule))
      }
      Column(Modifier.padding(horizontal = room.margin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(4) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).background(fill, DaylightShape.pane(56.dp)))
            Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Box(Modifier.size(170.dp, 14.dp).background(fill, DaylightShape.Capsule))
              Box(Modifier.size(110.dp, 12.dp).background(fill, DaylightShape.Capsule))
            }
          }
        }
      }
    }
    Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
      Box(Modifier.heightIn(min = 40.dp).padding(horizontal = room.margin), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.size(150.dp, 22.dp).background(fill, DaylightShape.Capsule))
      }
      Row(Modifier.padding(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(3) { Box(Modifier.size(132.dp, 170.dp).background(fill, DaylightShape.Window)) }
      }
    }
  }
}

private val spotlightPattern = Regex("""^['‘’"“](.+)['‘’"”]\s+is here$""", RegexOption.IGNORE_CASE)
