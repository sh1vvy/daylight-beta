// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.cardOrigin
import com.sh1vvy.daylight.next.design.cardReveal
import com.sh1vvy.daylight.next.design.rememberCardReveal
import com.sh1vvy.daylight.next.design.LocalCardReveal
import com.sh1vvy.daylight.next.design.moodName
import com.sh1vvy.daylight.next.design.fadeUnder
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import com.sh1vvy.daylight.next.design.morphKeyOf
import com.sh1vvy.daylight.next.design.glow
import androidx.compose.foundation.lazy.itemsIndexed
import com.sh1vvy.daylight.next.design.sunText
import com.sh1vvy.daylight.next.design.DaylightChip
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.data.regionSongs
import com.sh1vvy.daylight.next.design.Shape
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.room
import com.sh1vvy.daylight.next.design.Held

/**
 * A mood or genre's page, grown out of its tile: the cover of its first playlist full-width at the
 * top, fading into a page colour taken from it, the name large on the fade with a play button that
 * starts the mood in one tap, then each of its shelves as a row.
 */
@Composable
internal fun CategoryPage(
  card: CatalogCard,
  feed: com.sh1vvy.daylight.core.HomeFeed,
  loading: Boolean,
  onBack: () -> Unit,
  onCard: (CatalogCard) -> Unit,
  onPlay: (CatalogCard) -> Unit,
  onRetry: () -> Unit = {},
) {
  val base = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val sections = remember(feed) { feed.sections.map { it.copy(cards = it.cards.distinctBy(CatalogCard::id).take(30)) }.filter { it.cards.isNotEmpty() } }
  // What one tap plays: the first playlist in the mood.
  val lead = remember(sections) { sections.flatMap { it.cards }.firstOrNull { it.track == null && it.kind == "playlist" } ?: sections.flatMap { it.cards }.firstOrNull() }
  val cover = lead?.artwork
  // The page keeps the mood's own colour (the band it grew from), so nothing shifts as the cover
  // arrives; the cover only lights the top.
  val tint = remember(card.title) { moodTint(card.title) }
  val ground = tint.deep(dark = true)
  val ink = Color(0xFFFFF4EA)
  val page =
    base.copy(
      mode = com.sh1vvy.daylight.next.design.DaylightMode.NIGHT,
      background = ground,
      surface = androidx.compose.ui.graphics.lerp(ground, ink, .08f),
      surfaceHigh = androidx.compose.ui.graphics.lerp(ground, ink, .16f),
      text = ink,
      muted = androidx.compose.ui.graphics.lerp(ground, ink, .68f),
    )
  // The play button takes the mood's own light.
  val playColour = tint.glow
  LendPageLight("collection:${card.id}", page)
  val reveal = rememberCardReveal("mood:${card.id}")
  androidx.compose.runtime.CompositionLocalProvider(
    com.sh1vvy.daylight.next.design.LocalDaylightColors provides page,
    LocalCardReveal provides reveal,
  ) {
    Box(Modifier.fillMaxSize().cardReveal(reveal).background(ground)) {
      // A tablet's mood page is sized like its artist and album pages: a larger name, play and tiles.
      val roomy = room.roomy
      val tile = if (roomy) 184.dp else 148.dp
      androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().testTag("category-page"), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(bottom = dockPadding())) {
        item("hero") {
          BoxWithConstraints(Modifier.fillMaxWidth()) {
            Box(
              // Square-ish on a phone; on a tablet capped, so the shelves still start on the first screen.
              Modifier.fillMaxWidth().height(if (room.roomy) (maxWidth * .95f).coerceAtMost(maxOf(420.dp, room.height * .42f)) else maxWidth * .95f)
                .background(Brush.linearGradient(listOf(tint.tone(dark = true), ground)))
            ) {
              // The cover as light over the mood's colour, coming up as it arrives (the light token)
              // and fading off the band as the page folds back into its pill.
              val soft = com.sh1vvy.daylight.next.design.rememberSoftCover(cover)
              val shown by androidx.compose.animation.core.animateFloatAsState(if (soft != null) .6f else 0f, androidx.compose.animation.core.tween(450, easing = androidx.compose.animation.core.LinearOutSlowInEasing), label = "mood-cover")
              val revealFade = reveal?.let { ((it.progress.value - .15f) / .6f).coerceIn(0f, 1f) } ?: 1f
              soft?.let {
                androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = shown * revealFade, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
              }
              Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .25f * revealFade), .2f to Color.Transparent, .5f to ground.copy(alpha = 0f), .85f to ground.copy(alpha = .85f), 1f to ground)))
              Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = room.margin).padding(bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) {
                Text(
                  card.title,
                  Modifier.moodName(),
                  style = androidx.compose.ui.text.TextStyle(fontFamily = com.sh1vvy.daylight.next.design.AccentFont, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = if (roomy) 72.sp else 46.sp, lineHeight = if (roomy) 72.sp else 48.sp, letterSpacing = if (roomy) (-1.6).sp else (-1).sp),
                  color = ink,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
                }
                if (lead != null)
                  Box(
                    Modifier.padding(start = 12.dp).size(if (roomy) 76.dp else 60.dp)
                      .graphicsLayer { alpha = reveal?.let { ((it.progress.value - .35f) / .45f).coerceIn(0f, 1f) } ?: 1f }
                      .glow(playColour, alpha = .4f, spread = .85f)
                      .background(playColour, CircleShape)
                      .pressable(onClickLabel = "Play ${card.title}") { onPlay(lead) }
                      .testTag("category-play"),
                    contentAlignment = Alignment.Center,
                  ) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(if (roomy) 38.dp else 30.dp), tint = if (playColour.luminance() > .45f) Color(0xFF14110F) else Color.White)
                  }
              }
            }
          }
        }
        if (sections.isEmpty() && loading)
          items(3) {
            Column(Modifier.padding(top = 28.dp), verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
              Box(Modifier.padding(horizontal = room.margin).size(160.dp, 22.dp).background(page.surface, com.sh1vvy.daylight.next.design.DaylightShape.Capsule))
              Row(Modifier.padding(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) { Box(Modifier.size(tile).background(page.surface, com.sh1vvy.daylight.next.design.DaylightShape.pane(tile))) }
              }
            }
          }
        else if (sections.isEmpty())
          item("empty") {
            Column(Modifier.padding(horizontal = room.margin).padding(top = 24.dp)) {
              Text("Nothing here right now.", color = page.muted)
              Text("Try again", Modifier.pressable(onClickLabel = "Try again", onClick = onRetry).padding(vertical = 12.dp), color = page.text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
          }
        sections.forEach { section ->
          item(section.id) {
            Box(Modifier.padding(top = 28.dp)) {
              Shelf(section.title) {
                items(section.cards, key = CatalogCard::id) { item ->
                  val kind = item.contentKind()
                  ShapedTile(item.title, item.subtitle, item.artwork, com.sh1vvy.daylight.next.design.DaylightShape.of(kind, tile), tile, centred = kind == com.sh1vvy.daylight.next.design.ContentKind.ARTIST, morphKey = morphKeyOf(item)) { onCard(item) }
                }
              }
            }
          }
        }
      }
      Box(
        Modifier.statusBarsPadding().padding(start = 8.dp, top = 4.dp).size(48.dp)
          .graphicsLayer { alpha = reveal?.let { ((it.progress.value - .35f) / .45f).coerceIn(0f, 1f) } ?: 1f }
          .pressable(onClickLabel = "Back", onClick = onBack),
        contentAlignment = Alignment.Center,
      ) {
        Box(Modifier.size(40.dp).background(Color.Black.copy(alpha = .28f), CircleShape))
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
      }
    }
  }
}

/**
 * What Discover's chips switch between; the content swaps in place, nothing navigates. Three, so
 * they all fit across a phone without scrolling: what's picked for you, the radio, and everything
 * to browse (new releases, the charts, moods and genres) on one page.
 */
internal enum class DiscoverView(val label: String) {
  FOR_YOU("For you"),
  RADIO("daylight [FM]"),
  BROWSE("Browse"),
}

/** Discover's explore feed, sorted by what each shelf holds. */
internal data class DiscoverContent(
  val moods: List<CatalogCard> = emptyList(),
  val genres: List<CatalogCard> = emptyList(),
  val chartSongs: List<CatalogCard> = emptyList(),
  val chartArtists: List<CatalogCard> = emptyList(),
  val releases: List<CatalogCard> = emptyList(),
  val regionCharted: Boolean = false,
  val forYou: Boolean = false,
  val stations: Boolean = false,
) {
  /** Moods, then the genres that aren't moods too. */
  val moodsAndGenres: List<CatalogCard>
    get() = (moods + genres).distinctBy { it.id }

  val browsable: Boolean
    get() = moods.isNotEmpty() || genres.isNotEmpty() || chartSongs.isNotEmpty() || chartArtists.isNotEmpty() || regionCharted || releases.isNotEmpty()

  val views: List<DiscoverView>
    get() =
      listOfNotNull(
        DiscoverView.FOR_YOU.takeIf { forYou },
        DiscoverView.RADIO.takeIf { stations },
        DiscoverView.BROWSE.takeIf { browsable },
      )
}

internal fun discoverContent(sections: List<com.sh1vvy.daylight.core.HomeSection>): DiscoverContent {
  val categories = sections.filter { s -> s.cards.isNotEmpty() && s.cards.all { it.kind == "category" } }
  val moodShelf = categories.firstOrNull { it.title.contains("mood", true) } ?: categories.firstOrNull()
  val genreShelf = categories.firstOrNull { it.title.contains("genre", true) } ?: categories.getOrNull(1)?.takeIf { it != moodShelf }
  val charts = sections.filter { it.id == "charts" || it.title.contains("chart", true) || it.title.contains("trending", true) }
  val chartCards = charts.flatMap { it.cards }.distinctBy { it.id }
  val releases =
    sections
      .filter { it.title.contains("new", true) && !it.title.contains("video", true) && it !in categories }
      .flatMap { it.cards }
      .filter { it.kind == "album" || it.kind == "playlist" }
      .distinctBy { it.id }
  return DiscoverContent(
    moods = moodShelf?.cards.orEmpty(),
    genres = genreShelf?.cards.orEmpty(),
    chartSongs = chartCards.filter { it.track != null },
    chartArtists = chartCards.filter { it.kind == "artist" },
    releases = releases,
  )
}

/**
 * Discover: three chips across the top (For you, daylight FM, Browse) that swap what's below with
 * a short cross-fade. Browse is one page: new releases, the week's chart, moods and genres.
 */
@Composable
internal fun DiscoverPage(
  state: ExperienceState,
  onCard: (CatalogCard) -> Unit,
  onPlayTrack: (com.sh1vvy.daylight.core.Track) -> Unit,
  forYou: (@Composable () -> Unit)? = null,
  charts: com.sh1vvy.daylight.core.WeeklyCharts? = null,
  onCharts: () -> Unit = {},
  onPlayTracks: (List<com.sh1vvy.daylight.core.Track>, Int) -> Unit = { t, i -> t.getOrNull(i)?.let(onPlayTrack) },
  onRetry: () -> Unit = {},
  stations: List<DaylightModel.StationTile> = emptyList(),
  /**
   * Whether daylight.fm has a chip. Its line-up is fixed, so the chip is there from the first frame
   * (it never arrives late and pushes the others along); the page says it's tuning in until the
   * stations' programmes are ready.
   */
  radio: Boolean = true,
  onStation: (String) -> Unit = {},
  /** Keeps the stations' programmes written ahead while daylight.fm is open. */
  onStationsAhead: () -> Unit = {},
  /** Whether daylight.fm is lighting the page (the shell then drops its own edges and lends the chrome the station's light). */
  onLit: (Boolean) -> Unit = {},
  /** What daylight.fm's page shows beneath a station: news, what you know, the host's last words. */
  fmExtras: FmExtras = FmExtras(),
  playback: DaylightModel.Playback = DaylightModel.Playback(),
  header: @Composable () -> Unit,
) {
  val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val content =
    remember(state.discover, state.regionPool, radio) {
      discoverContent(state.discover.sections).copy(regionCharted = state.regionSongs().isNotEmpty(), forYou = forYou != null, stations = radio)
    }
  var picked by rememberSaveable { mutableStateOf(DiscoverView.FOR_YOU) }
  val view = picked.takeIf { it in content.views } ?: content.views.firstOrNull()
  val reduced = com.sh1vvy.daylight.next.design.LocalReducedMotion.current

  // daylight.fm lights the whole page from the station on the dial, as an album page does from its
  // cover: the page, the title and chips over it, and (lent) the dock and mini player.
  val context = androidx.compose.ui.platform.LocalContext.current
  var dialStation by rememberSaveable { mutableStateOf<String?>(null) }
  val dialArt = (dialStation ?: stations.firstOrNull { it.active }?.id ?: stations.firstOrNull()?.id)?.let { STATION_ART[it] }
  val fmPalette = com.sh1vvy.daylight.next.design.rememberArtworkPalette(dialArt?.let { "android.resource://${context.packageName}/${it.drawable}" })
  val fmLit = view == DiscoverView.RADIO
  LaunchedEffect(fmLit) { onLit(fmLit) }
  DisposableEffect(Unit) { onDispose { onLit(false) } }
  val fade = androidx.compose.animation.core.tween<Color>(if (reduced) 150 else 260)
  val pageBackground by androidx.compose.animation.animateColorAsState(if (fmLit) fmPalette.deep else c.background, fade, label = "fm-bg")
  val pageText by androidx.compose.animation.animateColorAsState(if (fmLit) fmPalette.ink else c.text, fade, label = "fm-text")
  val pageMuted by androidx.compose.animation.animateColorAsState(if (fmLit) fmPalette.muted else c.muted, fade, label = "fm-muted")
  val fmPage =
    c.copy(
      mode = if (fmPalette.deep.luminance() < .45f) com.sh1vvy.daylight.next.design.DaylightMode.NIGHT else com.sh1vvy.daylight.next.design.DaylightMode.DAY,
      background = fmPalette.deep,
      surface = androidx.compose.ui.graphics.lerp(fmPalette.deep, fmPalette.ink, .08f),
      surfaceHigh = androidx.compose.ui.graphics.lerp(fmPalette.deep, fmPalette.ink, .16f),
      text = fmPalette.ink,
      muted = fmPalette.muted,
    )
  if (fmLit) LendPageLight("fm", fmPage)
  androidx.compose.runtime.CompositionLocalProvider(
    com.sh1vvy.daylight.next.design.LocalDaylightColors provides if (fmLit || pageText != c.text) c.copy(background = pageBackground, text = pageText, muted = pageMuted) else c
  ) {

  // The title and chips stay put and every view runs up under them, fading to nothing as it
  // reaches the chips (as Library does). Saved, so a Discover rebuilt on the way back from a page
  // has its header space on the first frame.
  var headerHeight by rememberSaveable { mutableIntStateOf(0) }
  val headerSpace = with(androidx.compose.ui.platform.LocalDensity.current) { headerHeight.toDp() }
  Box(
    Modifier
      .fillMaxSize()
  ) {
  // daylight.fm isn't a shelf in the feed: it takes the whole page, lit by the station on the dial.
  val onAir by androidx.compose.animation.core.animateFloatAsState(if (view == DiscoverView.RADIO) 1f else 0f, androidx.compose.animation.core.tween(if (reduced) 150 else 260), label = "fm-page")
  val parentActive = com.sh1vvy.daylight.next.design.LocalPageActive.current
  val fmActive = remember { mutableStateOf(true) }
  fmActive.value = parentActive.value && view == DiscoverView.RADIO
  // Both the radio and the feed are built once and kept, the one not shown left unplaced (not
  // drawn, no touches): building either in the frame a chip is tapped held the pill still for a
  // second or more. The radio is built a moment after Discover first shows, not on the tap.
  val hasRadio = DiscoverView.RADIO in content.views
  val pageShown = com.sh1vvy.daylight.next.design.LocalPageShown.current
  var fmBuilt by remember { mutableStateOf(false) }
  if (view == DiscoverView.RADIO) fmBuilt = true
  LaunchedEffect(hasRadio, pageShown) {
    if (!hasRadio || !pageShown || fmBuilt) return@LaunchedEffect
    delay(700)
    fmBuilt = true
  }
  if (fmBuilt)
    CompositionLocalProvider(com.sh1vvy.daylight.next.design.LocalPageActive provides fmActive) {
      DaylightFmPage(
        stations, onStation, onStationsAhead, headerSpace, playback.playing, fmPage, { dialStation = it }, fmExtras,
        Modifier.fillMaxSize().placedWhile { onAir > 0f }.graphicsLayer { alpha = onAir },
        shown = pageShown && view == DiscoverView.RADIO,
      )
    }
  androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid(
    androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells.Fixed(2),
    Modifier
      .fillMaxSize()
      .placedWhile { onAir < 1f }
      .graphicsLayer { alpha = 1f - onAir }
      .fadeUnder { headerHeight }
      .testTag("discover-grid"),
    // Edge to edge, so rows like the charts' artists can scroll to the screen's edge; everything
    // else keeps the page margin itself.
    flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(top = headerSpace, bottom = dockPadding()),
    verticalItemSpacing = 12.dp,
  ) {
    val full = androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan.FullLine
    if (view == null)
      item("empty", span = full) {
        Column(Modifier.fillMaxWidth().padding(horizontal = room.margin).padding(top = 40.dp)) {
          Text(if (state.loading) "Finding music…" else "Nothing here yet.", color = c.muted, style = MaterialTheme.typography.bodyLarge)
          if (!state.loading)
            Text("Try again", Modifier.pressable(onClickLabel = "Try again", onClick = onRetry).padding(vertical = 12.dp), color = c.text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
      }
    else
      // Chips never navigate: the content below moves over in place, the way the pill went.
      item("content", span = full) {
        // Each view is built once and kept, so going back to one is only the swap (chipSwap's
        // motion, drawn by KeptPages).
        com.sh1vvy.daylight.next.design.KeptPages(
          view,
          enter = if (reduced) androidx.compose.animation.core.tween(150) else androidx.compose.animation.core.tween(220, delayMillis = 60),
          exit = androidx.compose.animation.core.tween(if (reduced) 150 else 140),
          order = { content.views.indexOf(it) },
          slide = if (reduced) 0f else 1f / 6,
          resize = if (reduced) null else androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 300f),
          label = "discover-view",
        ) { shown ->
          when (shown) {
            DiscoverView.FOR_YOU -> forYou?.invoke()
            DiscoverView.BROWSE -> {
              LaunchedEffect(com.sh1vvy.daylight.next.design.LocalPageVisit.current) { onCharts() }
              BrowseView(content, charts, state, onCard, onPlayTracks)
            }
            DiscoverView.RADIO -> Unit
          }
        }
      }
  }
  Column(
    Modifier
      .fillMaxWidth()
      .onSizeChanged { headerHeight = it.height }
      // The grid scrolls under this header, faded out by fadeUnder; unhandled touches here must
      // not fall through into invisible bands or tiles scrolled beneath the title and chips.
      .pointerInput(Unit) {
        awaitPointerEventScope {
          while (true) awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
        }
      }
  ) {
    header()
    if (content.views.size > 1)
      Row(
        // Three chips fit across any phone; the scroll is only for very large text.
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling()).padding(horizontal = room.margin).padding(bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        com.sh1vvy.daylight.next.design.DaylightChipRow(
          content.views.map { it.label },
          content.views.indexOf(view),
          tag = { "discover-chip-${content.views[it].name.lowercase()}" },
          // daylight.fm's chip is set as the wordmark, and chosen it's the one Sun pill in the row;
          // while a station plays, a Sun dot beside it breathes, the station's "on air".
          pillOf = { i -> if (content.views.getOrNull(i) == DiscoverView.RADIO) com.sh1vvy.daylight.next.design.Sun to OnSun else null },
          contentOf = { index, ink ->
            if (content.views[index] == DiscoverView.RADIO) FmChip(ink, onAir = playback.playing && stations.any { it.active }, chosen = content.views[index] == view)
            else Text(content.views[index].label, color = ink, style = MaterialTheme.typography.labelLarge)
          },
        ) { index -> content.views.getOrNull(index)?.let { picked = it } }
      }
  }
  }
  }
}

/**
 * Browse: everything to look through, one page, each part under its own heading. New releases
 * first, as a row of covers; then this week's chart, its top ten with the rest a tap away; then
 * moods and genres as Capsules two to a row; then what's rising and the artists on top.
 */
@Composable
private fun BrowseView(
  content: DiscoverContent,
  charts: com.sh1vvy.daylight.core.WeeklyCharts?,
  state: ExperienceState,
  onCard: (CatalogCard) -> Unit,
  onPlayTracks: (List<com.sh1vvy.daylight.core.Track>, Int) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(36.dp)) {
    if (content.releases.isNotEmpty())
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BrowseHeading("New releases")
        // Covers a size up on a tablet, as the mood page's tiles are.
        val tile = if (room.roomy) 184.dp else 148.dp
        androidx.compose.foundation.lazy.LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          items(content.releases, key = { it.id }) { card ->
            ShapedTile(card.title, card.subtitle, card.artwork, com.sh1vvy.daylight.next.design.DaylightShape.pane(tile), tile, morphKey = morphKeyOf(card)) { onCard(card) }
          }
        }
      }
    ChartsView(charts, state, onCard, onPlayTracks, moods = content.moodsAndGenres)
  }
}

@Composable
private fun BrowseHeading(title: String, modifier: Modifier = Modifier) {
  val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  Text(title, modifier.padding(horizontal = room.margin), style = tileTitle.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = c.text)
}

/**
 * Moods and genres as Capsules, the shape that means a mood: two to a row, each lit in its own
 * colour (`moodTint`), steady from the first frame: nothing changes as it loads.
 */
@Composable
private fun MoodCapsules(cards: List<CatalogCard>, onCard: (CatalogCard) -> Unit) {
  // Two to a row on a phone; three upright on a tablet, four sideways, five on the widest.
  val across = room.let { if (!it.roomy) 2 else if (it.width >= 1600.dp) 5 else if (it.width >= 1200.dp) 4 else 3 }
  Column(Modifier.fillMaxWidth().padding(horizontal = room.margin), verticalArrangement = Arrangement.spacedBy(if (across > 2) 12.dp else 10.dp)) {
    cards.chunked(across).forEach { pair ->
      Row(horizontalArrangement = Arrangement.spacedBy(if (across > 2) 12.dp else 10.dp)) {
        pair.forEach { card -> MoodBand(card, Modifier.weight(1f)) { onCard(card) } }
        repeat(across - pair.size) { Spacer(Modifier.weight(1f)) }
      }
    }
  }
}

/**
 * One mood or genre: its name large on a band of its colour, the colour glowing up from the far
 * end and feathering into the band. Tapping it opens the mood's page out of this very band.
 */
@Composable
private fun MoodBand(card: CatalogCard, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val tint = remember(card.title) { moodTint(card.title) }
  // A capsule at the band's height, but by a fixed radius, so while the band grows into its page
  // the corners don't swell with it.
  val shape = RoundedCornerShape(32.dp)
  val deep = tint.deep(c.dark)
  val light = if (c.dark) tint.glow else tint.tone(dark = false)
  Box(
    modifier
      .height(64.dp)
      .cardOrigin("mood:${card.id}", shape)
      .background(deep)
      .drawBehind {
        drawRect(
          Brush.radialGradient(
            0f to light.copy(alpha = if (c.dark) .55f else .75f),
            1f to light.copy(alpha = 0f),
            center = androidx.compose.ui.geometry.Offset(size.width * .92f, size.height * .5f),
            radius = size.width * .62f,
          )
        )
      }
      .pressable(onClickLabel = card.title, onClick = onClick)
      .padding(horizontal = 20.dp)
      .testTag("discover-${card.id}"),
    contentAlignment = Alignment.CenterStart,
  ) {
    // A long name ("Reggae & caribbean") steps down in size to fit rather than being cut.
    androidx.compose.foundation.text.BasicText(
      card.title,
      style = androidx.compose.ui.text.TextStyle(fontFamily = com.sh1vvy.daylight.next.design.AccentFont, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 19.sp, lineHeight = 1.2.em, letterSpacing = (-.015).em, color = if (c.dark) Color(0xFFFFF4EA) else Color(0xFF1A1614)),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 13.sp, maxFontSize = 19.sp, stepSize = 1.sp),
    )
  }
}

/**
 * Charts: this week's Top 20 in order (tap a song and the chart plays from there; the top ten show,
 * the rest a tap away), then moods and genres, then what's rising, then the artists on top. Until
 * the weekly chart arrives, your region's popular songs hold its place.
 */
@Composable
private fun ChartsView(
  charts: com.sh1vvy.daylight.core.WeeklyCharts?,
  state: ExperienceState,
  onCard: (CatalogCard) -> Unit,
  onPlayTracks: (List<com.sh1vvy.daylight.core.Track>, Int) -> Unit,
  moods: List<CatalogCard> = emptyList(),
) {
  val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val top = charts?.top?.takeIf { it.isNotEmpty() } ?: state.regionSongs().take(20)
  var allTop by rememberSaveable { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(36.dp)) {
    if (top.isNotEmpty())
      Column(Modifier.animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 300f))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = room.margin), verticalAlignment = Alignment.Bottom) {
          Column(Modifier.weight(1f)) {
            Text("Weekly Top 20", style = tileTitle.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = c.text)
          }
          Text(
            "Play all",
            Modifier.pressable(onClickLabel = "Play the Top 20") { onPlayTracks(top, 0) }.padding(vertical = 8.dp),
            style = tileTitle.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = c.sunText,
          )
        }
        Spacer(Modifier.height(8.dp))
        val shownTop = if (allTop) top else top.take(10)
        if (room.roomy) {
          // On a tablet, two columns read down: 1–5 beside 6–10 (1–10 beside 11–20 when shown whole).
          val half = (shownTop.size + 1) / 2
          Row(Modifier.fillMaxWidth().padding(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            listOf(0 until half, half until shownTop.size).forEach { range ->
              Column(Modifier.weight(1f)) {
                range.forEach { i -> ChartRow(i + 1, shownTop[i], inset = 0.dp) { onPlayTracks(top, i) } }
              }
            }
          }
        } else shownTop.forEachIndexed { i, track -> ChartRow(i + 1, track) { onPlayTracks(top, i) } }
        if (top.size > 10 && !allTop)
          Text(
            "Show all ${top.size}",
            Modifier.padding(horizontal = room.margin).pressable(onClickLabel = "Show all ${top.size}") { allTop = true }.padding(vertical = 12.dp),
            style = tileTitle.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = c.text,
          )
      }
    if (moods.isNotEmpty())
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BrowseHeading("Moods & genres")
        MoodCapsules(moods, onCard)
      }
    val rising = charts?.rising.orEmpty().filter { r -> top.none { it.key == r.key } }.ifEmpty { charts?.rising.orEmpty() }
    if (rising.isNotEmpty())
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        BrowseHeading("Rising")
        val tile = if (room.roomy) 184.dp else 148.dp
        androidx.compose.foundation.lazy.LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = room.margin), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
          itemsIndexed(rising, key = { _, t -> t.key }) { i, track ->
            ShapedTile(stageTitle(track.title), track.artist, track.artwork, com.sh1vvy.daylight.next.design.DaylightShape.pane(tile), tile) { onPlayTracks(rising, i) }
          }
        }
      }
    val artists = charts?.artists.orEmpty()
    if (artists.isNotEmpty()) ArtistSuns(com.sh1vvy.daylight.core.HomeSection("chart-artists", "Top artists", artists), onCard)
    if (top.isEmpty() && rising.isEmpty() && artists.isEmpty() && moods.isEmpty())
      Text("Loading this week's charts…", Modifier.padding(horizontal = room.margin), color = c.muted)
  }
}

/** One place in the chart: the rank (No. 1 in the accent), the cover, the song. */
@Composable
private fun ChartRow(rank: Int, track: com.sh1vvy.daylight.core.Track, inset: androidx.compose.ui.unit.Dp = room.margin, onClick: () -> Unit) {
  val c = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val scale = room.rowScale
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Play ${track.title}", onClick = onClick).padding(horizontal = inset, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      "$rank",
      Modifier.width(36.dp * scale),
      style = tileTitle.copy(fontSize = 20.sp * scale, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontFeatureSettings = "tnum"),
      color = if (rank == 1) c.sunText else c.muted,
    )
    AsyncImage(artworkAt(track.artwork, 144), null, Modifier.size(48.dp * scale).clip(RoundedCornerShape(9.dp * scale)).background(c.surface), contentScale = ContentScale.Crop)
    Column(Modifier.weight(1f).padding(start = 14.dp * scale)) {
      Text(stageTitle(track.title), style = tileTitle.copy(fontSize = 16.sp * scale), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(track.artist, style = tileSubtitle.copy(fontSize = 14.sp * scale), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** Placed (drawn, touchable) only while [placed]; still measured and kept built otherwise. */
private fun Modifier.placedWhile(placed: () -> Boolean): Modifier =
  layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { if (placed()) placeable.place(0, 0) }
  }
