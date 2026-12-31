// Copyright (C) 2026 sh1vvy. Original Daylight artist layout and visible-only artwork player.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.design.morphOrClip
import com.sh1vvy.daylight.next.design.cardHero
import com.sh1vvy.daylight.next.design.cardReveal
import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.allowHardware
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.launch
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.animation.core.spring
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp

/**
 * An artist, in daylight: a full-bleed hero (still, or Apple's silent motion when matched) that
 * dissolves into the artist's own colour at a horizon line. The name stands on the horizon, left
 * (Apple's name artwork when there is one, else our condensed type), and a Sun play button sits on
 * the horizon at the right. Below: Shuffle and Radio, your favourites by them first, then their
 * popular songs and shelves. Scrolling sets the name into a top bar with a small Sun play button.
 * Public profiles are deliberately separate from Library → Artists' liked-song collections.
 */
@Composable
internal fun ArtistPage(
  profile: ArtistProfile?,
  fallbackName: String,
  fallbackArtwork: String?,
  loading: Boolean,
  failed: Boolean,
  liked: List<Track>,
  playback: DaylightModel.Playback,
  onBack: () -> Unit,
  onPlayRadio: (Track) -> Unit,
  onPlay: (List<Track>, Int) -> Unit,
  onCard: (CatalogCard) -> Unit,
  reduced: Boolean,
  onRetry: () -> Unit = {},
  active: Boolean = true,
  history: List<Track> = emptyList(),
  /** The route's channel id: known before the profile is, so the tapped Sun can grow into the hero. */
  artistId: String? = null,
  onPlayCollection: (CatalogCard) -> Unit = {},
  /** "Shuffle": the songs, a random one first, with shuffle on. */
  onShuffle: (List<Track>) -> Unit = { onPlay(it.shuffled(), 0) },
) {
  val c = LocalDaylightColors.current
  val state = rememberLazyListState()
  FoldSongMenusOnScroll(state)
  // Rows arriving with the profile fade in and slide into place; nothing pops.
  val arrive = if (reduced) null else tween<Float>(320, delayMillis = 60)
  val settle = if (reduced) null else spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 1f, stiffness = 300f)
  val name = profile?.name ?: fallbackName
  val songs = profile?.tracks.orEmpty()
  // Until the profile's portrait arrives, the exact image the tapped tile showed (already in
  // memory), which the full portrait then cross-fades over.
  val tilePx = with(LocalDensity.current) { artworkRequestPx(112.dp.roundToPx()) }
  val visuals = profile?.visuals
  // The tapped tile's own image (already in memory) holds the hero until the large photo is in.
  val context = LocalContext.current
  val tileImage = remember(fallbackArtwork) { cachedArtworkKey(context, fallbackArtwork) ?: fallbackArtwork?.let { artworkAt(it, tilePx) } }
  val wide = room.roomy
  // A tablet's hero is several times a phone's width: Apple's picture is asked for to match
  // (YouTube's largest is LARGE_ARTWORK_PX either way).
  val heroPx = if (wide) TABLET_HERO_PX else 1000
  val portrait = artworkAt(profile?.artwork ?: fallbackArtwork, LARGE_ARTWORK_PX)
  // With Apple's motion, the hero goes from the photo you tapped straight to the video: Apple's
  // preview still is a different shot from the video's opening, so showing it in between made
  // three pictures in a row. It stands in only without YouTube's photo, or with motion off.
  val still =
    when {
      visuals?.videoUrl != null && !reduced -> portrait ?: appleAt(visuals.stillUrl, heroPx)
      visuals != null -> appleAt(visuals.stillUrl, heroPx)
      else -> portrait
    }
  val palette = rememberArtworkPalette(still)
  // The page wears the artist's colour as Apple Music sets it (its bgColor for the picture shown),
  // deepened, hue kept, until white type reads on it: a studio shot on white becomes a cool grey,
  // a warm room a brown. Without Apple, the bottom of the portrait, deepened the same way. The
  // page ignores the app theme.
  val edge = rememberEdgeColour(portrait.takeIf { visuals?.background == null })
  // Eases from the portrait's palette to the artist's colour once known (the light token).
  val artistColour by
    animateColorAsState(visuals?.background?.let { pageSafe(Color(it)) } ?: edge ?: pageSafe(palette.deep), Motion.light(), label = "artist-colour")
  val darkPage = artistColour.luminance() < .45f
  val ink = if (darkPage) Color(0xFFF7F4F1) else Color(0xFF15120F)
  val pageColours =
    c.copy(
      mode = if (darkPage) DaylightMode.NIGHT else DaylightMode.DAY,
      background = artistColour,
      text = ink,
      muted = ink.copy(alpha = .62f).compositeOver(artistColour),
      surface = lerp(artistColour, ink, .08f),
      surfaceHigh = lerp(artistColour, ink, .14f),
    )
  if (artistId != null) LendPageLight("artist:$artistId", pageColours)
  // The play button wears the name artwork's own colour, as on Apple Music.
  val logo = rememberWordmarkColour(visuals?.wordmarkUrl)
  val playColour by animateColorAsState(logo ?: Sun, Motion.light(), label = "artist-play-colour")
  val onPlayColour = if (playColour.luminance() > .5f) Color(0xFF15120F) else Color.White
  val haze = remember { dev.chrisbanes.haze.HazeState() }
  // Pulling down at the top stretches the hero instead of opening a gap: the portrait grows to
  // fill, with the same rubber band and spring home as the rest of the app's bounce.
  val stretch = remember { HeroStretch() }
  val stretchScope = rememberCoroutineScope()
  val stretchDensity = LocalDensity.current
  val stretchConnection = remember(stretch, stretchScope) { stretch.connection(stretchScope, with(stretchDensity) { 220.dp.toPx() }) }
  val likedKeys = remember(liked) { liked.map(Track::key).toSet() }
  // Your favourites by them: what you've liked and played, liked first, one entry per song.
  // Matching every like and play against the name takes tens of ms, so it's done off the main
  // thread (it used to be most of the opening frame) and kept per artist for the next visit.
  val favourites by
    produceState(Favourites[name].orEmpty(), name, liked, history) {
      value =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
          (liked + history).filter { creditedTo(it.artist, name) }.distinctBy(Track::key).take(5)
        }
      Favourites.put(name, value)
    }
  val latest = remember(profile?.sections) { profile?.let { latestRelease(it.sections, java.time.Year.now().value) } }
  val density = LocalDensity.current
  // A phone's page, or on a tablet either way up the same page grown: the portrait across the
  // whole width (a banner, most of the screen's height sideways), the rows on the page margin.
  val phoneLayout = rememberHeroLayout()
  val r = room
  val layout =
    remember(phoneLayout, r) {
      if (!r.roomy) phoneLayout
      else HeroLayout(false, r.width, r.margin - Space.page, r.margin, r.height * (if (r.width > r.height) .62f else .55f))
    }
  val sizes = if (wide) ArtistSizes.Tablet else ArtistSizes.Phone
  // Two songs side by side once there's room for two rows of a phone's width.
  val pairs = wide
  val twoPane = layout.twoPane
  var heroHeight by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(1) }
  // 0 while the hero is in view, 1 once the name has scrolled under the top bar. Sideways the hero
  // has its own pane and never scrolls away.
  val set by remember(twoPane) {
    derivedStateOf {
      if (twoPane) 0f
      else if (state.firstVisibleItemIndex > 0) 1f
      else (state.firstVisibleItemScrollOffset / (heroHeight * .62f)).coerceIn(0f, 1f)
    }
  }
  val visible by remember(twoPane) {
    derivedStateOf { twoPane || state.layoutInfo.visibleItemsInfo.any { it.key == "artist-hero" && it.offset + it.size > 96 } }
  }
  val frosted by remember(twoPane) { derivedStateOf { set > 0f } }
  val playMix = { songs.firstOrNull()?.let(onPlayRadio) ?: Unit }
  // At rest the name artwork belongs to the hero (and moves with it, bounce included); once the
  // page scrolls, the free copy above takes over and carries it into the top bar.
  val atRest by remember(twoPane) { derivedStateOf { set == 0f } }
  // Kept at the page, not in the hero: the hero row is rebuilt when the list scrolls back to it,
  // and starting over showed our type for a moment before the artwork faded in again.
  var wordmarkLoaded by remember(profile?.visuals?.wordmarkUrl) { mutableStateOf(false) }
  // The page shows as soon as YouTube's profile is in (portrait, songs). The name shows at once
  // in our type, and Apple's artwork fades in over it if there is any. A visited artist comes
  // from the cache, whole, at once.
  // With the photo from what was tapped, the page (hero, colour) shows at once; the rest of it
  // fades in where it belongs as the profile arrives.
  val ready = failed || profile != null || fallbackArtwork != null
  val reveal by animateFloatAsState(if (ready) 1f else 0f, tween(if (reduced) 0 else 420), label = "artist-reveal")
  // The page opens out of the tapped Sun and folds back into it (CardReveal).
  val opening = com.sh1vvy.daylight.next.design.rememberCardReveal((artistId ?: profile?.id)?.let { "cover:$it" })
  CompositionLocalProvider(com.sh1vvy.daylight.next.design.LocalCardReveal provides opening, LocalArtistSizes provides sizes) {
  Box(Modifier.fillMaxSize().cardReveal(opening).background(c.background)) {
    // Like Apple Music: the whole page in the artist's colour.
    Box(Modifier.fillMaxSize().background(lerp(Color(0xFF0E0D0F), artistColour, reveal)))

    CompositionLocalProvider(LocalDaylightColors provides pageColours, LocalContentColor provides ink) {
    MaterialTheme(
      colorScheme =
        (if (darkPage) darkColorScheme() else lightColorScheme()).copy(
          primary = playColour,
          onPrimary = onPlayColour,
          background = artistColour,
          surface = artistColour,
          onBackground = ink,
          onSurface = ink,
          onSurfaceVariant = pageColours.muted,
          surfaceContainer = pageColours.surface,
          surfaceContainerHigh = pageColours.surfaceHigh,
        ),
      typography = MaterialTheme.typography,
    ) {
    // The motion clip's player belongs to the page, not the hero row: scrolled away and back,
    // the hero returns on the frame it left (paused while it's off screen), never the still.
    // Its player (and the clip cache it opens) is built once the page has finished opening; the
    // still holds the hero until then and the clip fades in over it. A page held covered under
    // another lets its player go (decoder and buffers) and opens it again once it's uncovered.
    val settled = com.sh1vvy.daylight.next.design.rememberPageSettled()
    val pageShown = com.sh1vvy.daylight.next.design.LocalPageShown.current
    val heroVideo = profile?.visuals?.videoUrl?.takeIf { !reduced && settled && pageShown }?.let { url -> key(url) { rememberSilentVideo(url, play = visible && active) } }
    // The shelves below the songs are decoded before they're scrolled to.
    val shelfCards = remember(profile) { profile?.sections.orEmpty().flatMap { it.cards } }
    ArtworkWarmup(remember(shelfCards) { shelfCards.filter { it.contentKind() == ContentKind.ARTIST }.map { it.artwork } }, sizes.sun, limit = 24)
    ArtworkWarmup(remember(shelfCards) { shelfCards.filter { it.contentKind() != ContentKind.ARTIST }.map { it.artwork } }, sizes.tile, limit = 48, parallel = 3)
    // Everything under the hero: latest release, your favourites, popular songs, shelves.
    val rows: LazyListScope.() -> Unit = {
      if (failed && profile == null)
        item("error") {
          Column(Modifier.padding(Space.page)) {
            Text("This artist is unavailable right now.", style = MaterialTheme.typography.bodyLarge, color = c.text)
            val press = rememberPress()
            TextButton(onRetry, Modifier.pressGate(press), interactionSource = press) { Text("Try again") }
          }
        }
      latest?.let { release ->
        item("latest-release", contentType = "latest-release") {
          // On a tablet it takes one column of the two song columns below it, a size up, so it
          // lines up with them instead of stopping at a phone's width.
          Box(Modifier.animateItem(arrive, settle).then(if (pairs) Modifier.fillMaxWidth(.5f) else Modifier)) {
            LatestReleaseTile(release, name, playback.connected, big = wide, { onCard(release.card) }) { onPlayCollection(release.card) }
          }
        }
      }
      if (favourites.isNotEmpty()) {
        item("favourites-title") { Box(Modifier.animateItem(arrive, settle)) { ArtistSectionTitle("Your favourites") } }
        if (pairs)
          songPairs(favourites, "fav") { i, song -> ArtistSong(i + 1, song, song.key in likedKeys, playback, { onPlay(favourites, i) }, "artist-fav:$i:${song.key}") }
        else itemsIndexed(favourites, key = { i, t -> "fav:$i:${t.key}" }, contentType = { _, _ -> "song" }) { i, song ->
          Box(Modifier.animateItem(arrive, settle)) { ArtistSong(i + 1, song, song.key in likedKeys, playback, { onPlay(favourites, i) }, "artist-fav:$i:${song.key}") }
        }
      }
      if (songs.isNotEmpty()) {
        item("top-title") {
          Box(Modifier.animateItem(arrive, settle)) { ArtistSectionTitle("Popular", "Play all".takeIf { playback.connected }) { onPlay(songs, 0) } }
        }
        if (pairs)
          songPairs(songs.take(6), "popular") { i, song -> ArtistSong(i + 1, song, song.key in likedKeys, playback, { onPlay(songs, i) }, "artist-top:$i:${song.key}") }
        else itemsIndexed(songs.take(6), key = { i, t -> "popular:$i:${t.key}" }, contentType = { _, _ -> "song" }) { i, song ->
          Box(Modifier.animateItem(arrive, settle)) { ArtistSong(i + 1, song, song.key in likedKeys, playback, { onPlay(songs, i) }, "artist-top:$i:${song.key}") }
        }
      }
      profile?.sections.orEmpty().forEach { shelf ->
        val artists = shelf.cards.all { it.kind == "artist" }
        item("section:${shelf.id}", contentType = "shelf") {
          Column(Modifier.animateItem(arrive, settle).padding(top = 12.dp)) {
            ArtistSectionTitle(if (artists) "Sounds like" else shelf.title)
            // On a tablet the shelf still scrolls to the list's edges, its first tile level with the rows.
            LazyRow(Modifier.spanList(layout.inset), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), 
              contentPadding = PaddingValues(horizontal = Space.page + layout.inset),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              items(shelf.cards, key = CatalogCard::id) { card ->
                val kind = card.contentKind()
                val size = if (kind == ContentKind.ARTIST) sizes.sun else sizes.tile
                ShapedTile(
                  card.title,
                  if (kind == ContentKind.ARTIST) "" else card.subtitle,
                  card.artwork,
                  DaylightShape.of(kind, size),
                  size,
                  centred = kind == ContentKind.ARTIST,
                  // The Latest tile above owns this release's morph, so it opens from there and
                  // folds back into it, never into this copy.
                  morphKey = morphKeyOf(card).takeIf { card.id != latest?.card?.id },
                ) { onCard(card) }
              }
            }
          }
        }
      }
      profile?.visuals?.let { visuals ->
        item("artwork-source") {
          val uri = androidx.compose.ui.platform.LocalUriHandler.current
          val press = rememberPress()
          TextButton({ uri.openUri(visuals.sourceUrl) }, Modifier.padding(start = 8.dp, top = 20.dp).pressGate(press), interactionSource = press) {
            Text("Artist artwork from Apple Music", style = MaterialTheme.typography.labelSmall, color = c.muted)
            Icon(Icons.Rounded.OpenInNew, null, Modifier.padding(start = 6.dp).size(13.dp), tint = c.muted)
          }
        }
      }
    }
    if (twoPane)
      // Sideways: the portrait, square and whole, with the name, caption and play button under it,
      // fixed in the left pane; the rows scroll beside it, held to a column.
      Row(Modifier.fillMaxSize().graphicsLayer { alpha = reveal }.testTag("public-artist-page")) {
        ArtistHero(
            profile,
            name,
            still,
            artistColour,
            heroVideo,
            loading,
            playback.connected && songs.isNotEmpty(),
            { 1f - set },
            playColour,
            onPlayColour,
            playMix,
            { onShuffle(songs) },
            playMix,
            Modifier.width(layout.width),
            wordmarkInHero = true,
            wordmarkLoaded = wordmarkLoaded,
            onWordmarkLoaded = { wordmarkLoaded = true },
            playInHero = true,
            placeholder = tileImage,
            edge = layout.edge,
            heroWidth = layout.width,
            pane = true,
        )
        Box(Modifier.weight(1f).fillMaxHeight()) {
          val barTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
          LazyColumn(Modifier.fillMaxSize(), state, flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = layout.inset, end = layout.inset, top = barTop, bottom = dockPadding())) { rows() }
          // The rows fade out under the bar rather than meeting it at an edge.
          Box(Modifier.fillMaxWidth().height(barTop).background(Brush.verticalGradient(0f to artistColour, .55f to artistColour, 1f to artistColour.copy(alpha = 0f))))
        }
      }
    else
      LazyColumn(
        Modifier.fillMaxSize()
          .nestedScroll(stretchConnection)
          .graphicsLayer { alpha = reveal }
          // The list feeds the bar's frost only while there's frost to see: recording it for the
          // blur every frame costs the GPU dearly, most of all while the page opens or closes.
          .then(if (frosted) Modifier.hazeSource(haze) else Modifier)
          .testTag("public-artist-page"),
        state,
        flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = layout.inset, end = layout.inset, bottom = dockPadding()),
      ) {
        item("artist-hero", contentType = "artist-hero") {
          ArtistHero(
            profile,
            name,
            still,
            artistColour,
            heroVideo,
            loading,
            playback.connected && songs.isNotEmpty(),
            { 1f - set },
            playColour,
            onPlayColour,
            playMix,
            { onShuffle(songs) },
            playMix,
            Modifier.spanList(layout.inset).onSizeChanged { heroHeight = it.height.coerceAtLeast(1) },
            wordmarkInHero = atRest,
            wordmarkLoaded = wordmarkLoaded,
            onWordmarkLoaded = { wordmarkLoaded = true },
            playInHero = atRest,
            stretch = { stretch.value },
            placeholder = tileImage,
            edge = layout.edge,
            heroWidth = layout.width,
            heroMax = layout.heroMax,
          )
        }
        rows()
      }
    }
    }
    ArtistTopBar(name, artistColour, ink, haze.takeIf { frosted }, { set }, onBack, showName = false)
    // Apple's name artwork lives outside the list so it can travel: from its place on the hero
    // up into the top bar, shrinking as the page scrolls, and stay there.
    profile?.visuals?.wordmarkUrl?.let { url ->
      if (ready && !twoPane) FlowingWordmark(url, profile.visuals!!.wordmarkAspect, name, { set }, { heroHeight }, state, layout.edge)
    }
    if (ready && profile?.visuals?.wordmarkUrl == null && !atRest)
      FlowingName(name, ink, { set }, { heroHeight }, state, layout.edge)
    // The play button travels the same way: one button, from the hero into the top bar.
    if (ready && !atRest)
      FlowingPlayButton(name, playColour, onPlayColour, { set }, { heroHeight }, state, playback.connected && songs.isNotEmpty(), layout.edge, playMix)
  }
  }
}

/** An artist's newest release, with what it is ("Album", "Single", "EP") and its year. */
internal data class LatestRelease(val card: CatalogCard, val kind: String, val year: Int)

private val releaseYear = Regex("""\b(19|20)\d{2}\b""")

/**
 * The newest album, single or EP on an artist's page, if it came out this year or last; older, or
 * without a year to go by, there's nothing to call "latest". YouTube gives only the year (albums
 * read "2025", singles "Single • 2025"), so a tie goes to the singles shelf, which moves first.
 */
internal fun latestRelease(sections: List<HomeSection>, thisYear: Int): LatestRelease? {
  val releases =
    sections
      .filter { it.title.contains("album", true) || it.title.contains("single", true) }
      .sortedByDescending { it.title.contains("single", true) }
      .flatMap { shelf ->
        shelf.cards.filter { it.kind == "album" }.mapNotNull { card ->
          val year = releaseYear.findAll(card.subtitle).lastOrNull()?.value?.toInt() ?: return@mapNotNull null
          val kind =
            when (card.subtitle.split("•", "·").first().trim().lowercase()) {
              "single" -> "Single"
              "ep" -> "EP"
              else -> "Album"
            }
          LatestRelease(card, kind, year)
        }
      }
  val newest = releases.maxOfOrNull { it.year } ?: return null
  if (newest < thisYear - 1) return null
  return releases.first { it.year == newest }
}

/** Whether [credit] (a song's artist line) names [artist] as one of its artists. */
/** Each artist's favourites as last worked out, so a page opened again has them on its first frame. */
private val Favourites = android.util.LruCache<String, List<Track>>(32)

internal fun creditedTo(credit: String, artist: String): Boolean {
  val wanted = SearchMatcher.normalize(artist)
  if (wanted.isBlank()) return false
  return credit.split(creditParts)
    .any { SearchMatcher.normalize(it) == wanted }
}

/**
 * The bar the name sets into: back always, and once the hero has scrolled away, a frosted blur of
 * the page tinted with the artist's colour (no hard edge), the name and a small play button.
 */
@OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)
@Composable
private fun ArtistTopBar(
  name: String,
  colour: Color,
  ink: Color,
  haze: dev.chrisbanes.haze.HazeState?,
  set: () -> Float,
  onBack: () -> Unit,
  showName: Boolean = true,
) {
  Box(Modifier.fillMaxWidth()) {
    // The frosted backdrop fades in with the scroll. It reaches well below the bar and thins out to
    // nothing on the way, so the page slides under it with no edge to see.
    Box(
      Modifier.fillMaxWidth()
        .windowInsetsTopHeight(WindowInsets.statusBars.add(WindowInsets(top = 60.dp + 36.dp)))
        .graphicsLayer { alpha = set() }
        .then(if (haze == null) Modifier else Modifier.hazeEffect(haze) {
          blurRadius = 24.dp
          tints = listOf(dev.chrisbanes.haze.HazeTint(colour.copy(alpha = .6f)))
          noiseFactor = 0f
          // Full frost under the bar, thinning to nothing over the strip below it.
          mask = Brush.verticalGradient(0f to Color.Black, .62f to Color.Black, 1f to Color.Transparent)
        })
    )
    Row(
      Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.size(48.dp).pressable(onClickLabel = "Back", onClick = onBack), contentAlignment = Alignment.Center) {
        Box(
          Modifier.size(40.dp).drawBehind { drawCircle(Color.Black.copy(alpha = .28f * (1f - set()))) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
        }
      }
      if (!showName) Spacer(Modifier.weight(1f))
      else Text(
        name,
        Modifier.weight(1f).padding(start = 4.dp).graphicsLayer {
          val t = ((set() - .8f) / .2f).coerceIn(0f, 1f)
          alpha = t
          translationY = (1f - t) * 12.dp.toPx()
        },
        style = DaylightText.artistName.copy(fontSize = 24.sp, lineHeight = 24.sp, letterSpacing = (-.4).sp),
        color = ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      // Room for the play button, which travels here from the hero (FlowingPlayButton).
      Spacer(Modifier.size(48.dp))
    }
  }
}

/**
 * The name artwork's own colour, for the play button: the average of its visible pixels, read
 * from a small copy. Null until loaded, or without artwork. Remembered per artwork.
 */
@Composable
private fun rememberWordmarkColour(url: String?): Color? {
  val context = LocalContext.current
  return produceState(url?.let(WordmarkColours::get), url) {
    if (url == null || WordmarkColours.get(url) != null) return@produceState
    val bitmap =
      try {
        coil3.SingletonImageLoader.get(context)
          .execute(ImageRequest.Builder(context).data(url).size(96, 96).allowHardware(false).build())
          .image
          ?.let { (it as? coil3.BitmapImage)?.bitmap }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: return@produceState
    value =
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        // The logo's own colour is its most vivid, brightest ink: outlines and shadows (dark,
        // greyish pixels) count for little, so a yellow script with a black outline reads yellow.
        // A logo that's all one neutral (white type, silver glitter) still averages to itself.
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var weight = 0.0
        val hsv = FloatArray(3)
        for (x in 0 until bitmap.width) for (y in 0 until bitmap.height) {
          val p = bitmap.getPixel(x, y)
          val a = (p ushr 24) / 255.0
          if (a < .5) continue
          android.graphics.Color.colorToHSV(p, hsv)
          val w = a * (.15 + hsv[1] * 1.5) * (hsv[2] * hsv[2])
          r += ((p shr 16) and 0xff) * w
          g += ((p shr 8) and 0xff) * w
          b += (p and 0xff) * w
          weight += w
        }
        if (weight < .5) null else Color((r / weight).toInt().coerceIn(0, 255), (g / weight).toInt().coerceIn(0, 255), (b / weight).toInt().coerceIn(0, 255))
      }?.also { WordmarkColours.put(url, it) }
  }.value
}

private object WordmarkColours {
  private val colours = object : LinkedHashMap<String, Color>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?) = size > 64
  }

  @Synchronized fun get(url: String): Color? = colours[url]

  @Synchronized fun put(url: String, colour: Color) {
    colours[url] = colour
  }
}

/**
 * The page colour an artist's portrait leads into, for artists Apple doesn't know: the average of
 * the bottom fifth of the picture as the hero crops it (the middle 82% of its width), made a
 * [pageSafe] page. Null until read; remembered per picture.
 */
@Composable
private fun rememberEdgeColour(url: String?): Color? {
  val context = LocalContext.current
  return produceState(url?.let(EdgeColours::get), url) {
    if (url == null) return@produceState
    EdgeColours.get(url)?.let {
      value = it
      return@produceState
    }
    val bitmap =
      try {
        coil3.SingletonImageLoader.get(context)
          .execute(ImageRequest.Builder(context).data(url).size(48, 48).allowHardware(false).build())
          .image
          ?.let { (it as? coil3.BitmapImage)?.bitmap }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: return@produceState
    value =
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        val w = bitmap.width
        val h = bitmap.height
        if (w == 0 || h == 0) return@withContext null
        val inset = (w * .09f).toInt()
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0
        for (y in (h * .8f).toInt() until h) for (x in inset until w - inset) {
          val p = bitmap.getPixel(x, y)
          r += (p shr 16) and 0xff
          g += (p shr 8) and 0xff
          b += p and 0xff
          n++
        }
        if (n == 0) null else pageSafe(Color(r / n / 255f, g / n / 255f, b / n / 255f))
      }?.also { EdgeColours.put(url, it) }
  }.value
}

/** [colour] made a page: darkened, hue and saturation kept, until white reads on it at 4.5:1. */
internal fun pageSafe(colour: Color): Color {
  val hsv = FloatArray(3)
  android.graphics.Color.colorToHSV(colour.toArgb(), hsv)
  var page = Color(android.graphics.Color.HSVToColor(hsv))
  // White's contrast is 1.05 / (L + 0.05): at least 4.5 means L ≤ 0.183.
  while (page.luminance() > .183f && hsv[2] > 0f) {
    hsv[2] = (hsv[2] - .02f).coerceAtLeast(0f)
    page = Color(android.graphics.Color.HSVToColor(hsv))
  }
  return page
}

private object EdgeColours {
  private val colours = object : LinkedHashMap<String, Color>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?) = size > 64
  }

  @Synchronized fun get(url: String): Color? = colours[url]

  @Synchronized fun put(url: String, colour: Color) {
    colours[url] = colour
  }
}

@Composable
private fun ArtistSectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
  // The list already holds its rows in by the page's inset, so the heading takes only a row's margin.
  Box(Modifier.padding(top = 18.dp, bottom = 6.dp)) { ModuleHeader(text, action, margin = Space.page, onAction = onAction) }
}

/** A numbered song: the number in Home's accent type, the playing one in Sun. */
@Composable
private fun ArtistSong(
  number: Int,
  song: Track,
  liked: Boolean,
  playback: DaylightModel.Playback,
  onPlay: () -> Unit,
  menuId: String,
) {
  val c = LocalDaylightColors.current
  val current = playback.current?.track?.key == song.key
  val scale = room.rowScale
  Column {
  Row(
    Modifier.fillMaxWidth()
      .pressable(enabled = playback.connected, onClickLabel = "Play ${song.title}", onLongClickLabel = "More for ${song.title}", onLongClick = rememberSongMenuOpener(menuId), onClick = onPlay)
      .padding(start = Space.page, end = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      "$number",
      Modifier.width(30.dp * scale),
      style = homeAccent.copy(fontSize = 22.sp * scale, lineHeight = 22.sp * scale),
      color = if (current) Sun else c.muted,
    )
    Artwork(song, Modifier.size(48.dp * scale).clip(DaylightShape.pane(48.dp * scale)))
    Column(Modifier.weight(1f).padding(horizontal = 12.dp * scale)) {
      Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = tileTitle.copy(fontSize = 16.sp * scale), color = if (current) Sun else c.text)
      Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = tileSubtitle.copy(fontSize = 13.sp * scale), color = c.muted)
    }
    SongMenuButton(menuId, song.title)
  }
  SongMenu(menuId, song, liked, hideArtist = true)
  }
}

/**
 * "Latest from …": the newest release as one short row in the page's own colour, cover as a Pane
 * (it grows into the album page). Its play button stays quiet in the page's ink: the hero's is the
 * page's one bright action.
 */
@Composable
private fun LatestReleaseTile(
  latest: LatestRelease,
  artist: String,
  canPlay: Boolean,
  big: Boolean,
  onOpen: () -> Unit,
  onPlay: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val card = latest.card
  val art = if (big) 88.dp else 64.dp
  Row(
    Modifier.padding(start = Space.page, end = Space.page, top = 18.dp)
      .fillMaxWidth()
      .clip(DaylightShape.pane(art + 16.dp))
      .background(c.surface)
      .pressable(onClickLabel = "Open ${card.title}", onClick = onOpen)
      .padding(8.dp)
      .testTag("artist-latest"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val cover = DaylightShape.pane(art)
    val small = if (big) 14.sp else 12.sp
    AsyncImage(
      artworkAt(card.artwork, if (big) 384 else 256),
      null,
      Modifier.size(art).morphOrClip(morphKeyOf(card), cover).background(c.surfaceHigh),
      contentScale = ContentScale.Crop,
    )
    Column(Modifier.weight(1f).padding(horizontal = if (big) 18.dp else 14.dp)) {
      Text("Latest from $artist", style = tileSubtitle.copy(fontSize = small), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(card.title, Modifier.padding(top = 2.dp), style = tileTitle.copy(fontSize = if (big) 21.sp else 17.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text("${latest.kind} · ${latest.year}", style = tileSubtitle.copy(fontSize = small), color = c.muted, maxLines = 1)
    }
    if (canPlay)
      Box(
        Modifier.padding(end = 4.dp).size(if (big) 52.dp else 44.dp).background(c.surfaceHigh, DaylightShape.Sun).pressable(onClickLabel = "Play ${card.title}", onClick = onPlay),
        contentAlignment = Alignment.Center,
      ) {
        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(if (big) 28.dp else 24.dp), tint = c.text)
      }
  }
}

/** The play button's distance from the hero's bottom edge. */
private val PLAY_BOTTOM = 18.dp

/** Shuffle and Radio: a quiet caption line under the name. */
private val CAPTION_HEIGHT = 36.dp
private val CAPTION_BOTTOM = 20.dp

/** Below a sideways pane's portrait, the room for the name (it overlaps the portrait's fade) and the caption. */
private val PANE_NAME = 140.dp

/** The name stands this far above the hero's bottom, just over its caption line. */
private val NAME_BOTTOM = CAPTION_BOTTOM + CAPTION_HEIGHT + 4.dp

/** The area every name artwork fills in the top bar (dp²): a 112 × 28 dp mark. */
private const val BAR_MARK_AREA = 112f * 28f

/** An artist's name set in the top bar, one size for every name. */
private val BAR_NAME_SIZE = 24.sp

/** Apple's name artwork at rest on the hero: left, at most 250 × 116 dp, clear of the play button. */
private fun wordmarkSize(aspect: Float, screen: Dp, edge: Dp = Space.page, sizes: ArtistSizes = ArtistSizes.Phone): DpSize {
  val width = minOf(sizes.mark.width.value, sizes.mark.height.value * aspect, screen.value - edge.value * 2 - sizes.play.value - 16f)
  return DpSize(width.dp, (width / aspect).dp)
}

/**
 * Apple's name artwork, in its own colours, travelling from its place on the hero into the top
 * bar: it scrolls with the hero at first, then eases up and shrinks into the bar beside the back
 * button, and stays.
 */
@Composable
private fun FlowingWordmark(
  url: String,
  aspect: Float,
  name: String,
  set: () -> Float,
  heroHeight: () -> Int,
  state: LazyListState,
  edge: Dp = Space.page,
) {
  val density = LocalDensity.current
  val screen = LocalConfiguration.current.screenWidthDp.dp
  val sizes = LocalArtistSizes.current
  val size = wordmarkSize(aspect, screen, edge, sizes)
  // In the bar it fits both the bar's height and the room between back and play.
  val room = screen - 60.dp - 64.dp
  val statusTop = WindowInsets.statusBars.getTop(density)
  AsyncImage(
    url,
    name,
    Modifier.size(size)
      .graphicsLayer {
        val hero = heroHeight()
        if (hero <= 1 || set() == 0f) {
          alpha = 0f
          return@graphicsLayer
        }
        alpha = 1f
        val scrolled = if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else hero.toFloat()
        val raw = set()
        val p = raw * raw * (3f - 2f * raw)
        val restTop = hero - NAME_BOTTOM.toPx() - size.height.toPx()
        // Every name artwork takes the same room in the bar, whatever its shape: the area of a
        // 112 × 28 dp mark, no taller than 32 dp, no wider than the room between back and play.
        val barWidth = minOf(kotlin.math.sqrt(BAR_MARK_AREA * aspect), 32f * aspect, room.value).dp.toPx()
        val k = barWidth / size.width.toPx()
        val barTop = statusTop + (60.dp.toPx() - size.height.toPx() * k) / 2
        val restLeft = edge.toPx()
        translationX = restLeft + (60.dp.toPx() - restLeft) * p
        translationY = (restTop - scrolled) + (barTop - (restTop - scrolled)) * p
        val scale = 1f + (k - 1f) * p
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0f, 0f)
      },
    contentScale = ContentScale.Fit,
  )
}

/**
 * An artist's name in our own type (when Apple has no name artwork), travelling into the top bar
 * a line at a time: the lines it stacks in on the hero rise one after another and set side by
 * side, at the bar's one name size, the first leading. A name too long for the bar fades out
 * before the play button. Drawn from measured lines; only the drawing moves.
 */
@Composable
private fun FlowingName(
  name: String,
  ink: Color,
  set: () -> Float,
  heroHeight: () -> Int,
  state: LazyListState,
  edge: Dp = Space.page,
) {
  val density = LocalDensity.current
  val screen = LocalConfiguration.current.screenWidthDp.dp
  val statusTop = WindowInsets.statusBars.getTop(density)
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val sizes = LocalArtistSizes.current
  val restWidth = with(density) { (screen - edge * 2 - sizes.play - 16.dp).roundToPx() }
  // The hero's own size for this name (a single long word is set smaller rather than broken).
  val style = com.sh1vvy.daylight.next.design.rememberWordFit(name, sizes.name, restWidth).copy(color = ink)
  // The block as the hero sets it, then each of its lines on its own, placed on the block's baselines.
  val lines =
    remember(name, style, restWidth) {
      val block = measurer.measure(name, style, TextOverflow.Ellipsis, maxLines = 3, constraints = androidx.compose.ui.unit.Constraints(maxWidth = restWidth))
      val space = measurer.measure("a a", style).size.width - measurer.measure("aa", style).size.width
      var barX = 0f
      (0 until block.lineCount).map { i ->
        val text = name.substring(block.getLineStart(i), block.getLineEnd(i, visibleEnd = true)).trim() + if (block.isLineEllipsized(i)) "…" else ""
        val line = measurer.measure(text, style, maxLines = 1, softWrap = false)
        val placed = FlowingLine(line, block.getLineLeft(i), block.getLineBaseline(i) - line.firstBaseline, block.size.height.toFloat(), barX)
        barX += line.size.width + space
        placed
      }
    }
  val k = with(density) { BAR_NAME_SIZE.toPx() / style.fontSize.toPx() }
  Box(
    Modifier.fillMaxSize()
      .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
      .drawBehind {
        val hero = heroHeight()
        if (hero <= 1 || set() == 0f || lines.isEmpty()) return@drawBehind
        val scrolled = if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else hero.toFloat()
        val raw = set()
        // Each line starts a little after the one above it; all have landed by 80% of the way, so
        // a scroll that stops just short of the bar never leaves a line half way.
        val lag = .12f
        val span = .8f - lag * (lines.size - 1)
        val barLeft = 60.dp.toPx()
        lines.forEachIndexed { i, line ->
          val t = ((raw - i * lag) / span).coerceIn(0f, 1f)
          val p = t * t * (3f - 2f * t)
          val restX = edge.toPx() + line.left
          val restY = hero - NAME_BOTTOM.toPx() - line.blockHeight + line.top - scrolled
          val barX = barLeft + line.barX * k
          val barY = statusTop + (60.dp.toPx() - line.layout.size.height * k) / 2
          // A line shrinks ahead of its travel, so it never crowds the one already in the bar.
          val q = (t * 1.6f).coerceAtMost(1f)
          val scale = 1f + (k - 1f) * q * q * (3f - 2f * q)
          // Across a little ahead of up: a later line slides along under the one before it, then
          // lifts into its place beside it, never cutting through it.
          val a = (t * 1.35f).coerceAtMost(1f)
          val across = a * a * (3f - 2f * a)
          translate(restX + (barX - restX) * across, restY + (barY - restY) * p) {
            scale(scale, scale, pivot = androidx.compose.ui.geometry.Offset.Zero) { drawText(line.layout) }
          }
        }
        // Past the room before the play button, the name fades out rather than running under it.
        val end = size.width - 64.dp.toPx()
        drawRect(
          Brush.horizontalGradient(0f to Color.Black, (end - 28.dp.toPx()) / size.width to Color.Black, end / size.width to Color.Transparent),
          blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
      }
  )
}

/** One line of a [FlowingName]: where it sits in the hero's block, and where it starts in the bar (at full size). */
private class FlowingLine(val layout: androidx.compose.ui.text.TextLayoutResult, val left: Float, val top: Float, val blockHeight: Float, val barX: Float)

/**
 * How large the hero's name, name artwork and play button are, and the shelves' tiles: a phone's,
 * or a tablet's (its hero is a banner several times wider, and a phone's sizes were lost on it).
 */
internal class ArtistSizes(
  val name: androidx.compose.ui.text.TextStyle,
  /** The largest box Apple's name artwork may fill on the hero. */
  val mark: DpSize,
  val play: Dp,
  val glyph: Dp,
  /** A shelf's covers (Panes) and artists (Suns). */
  val tile: Dp,
  val sun: Dp,
) {
  companion object {
    val Phone = ArtistSizes(DaylightText.artistName.copy(fontSize = 58.sp, lineHeight = 52.sp, letterSpacing = (-1.2).sp), DpSize(250.dp, 116.dp), 64.dp, 34.dp, 140.dp, 112.dp)
    val Tablet = ArtistSizes(DaylightText.artistName.copy(fontSize = 100.sp, lineHeight = 88.sp, letterSpacing = (-2).sp), DpSize(440.dp, 190.dp), 80.dp, 42.dp, 184.dp, 148.dp)
  }
}

internal val LocalArtistSizes = staticCompositionLocalOf { ArtistSizes.Phone }

/** A tablet's banner hero keeps the portrait's upper part (ContentScale.Crop's vertical bias). */
private const val HERO_BIAS = -.45f

/** Apple's portrait asked for at a tablet hero's width. */
private const val TABLET_HERO_PX = 2400

/** Apple's image URL ("…/1000x1250bb.jpg") at [px] wide, the shape kept; other URLs unchanged. */
internal fun appleAt(url: String, px: Int): String {
  val m = appleSize.find(url) ?: return url
  val w = m.groupValues[1].toInt()
  val h = m.groupValues[2].toInt()
  if (w <= 0 || w == px) return url
  return url.replaceRange(m.groups[1]!!.range.first, m.groups[2]!!.range.last + 1, "${px}x${(px.toLong() * h / w)}")
}

private val appleSize = Regex("""/(\d+)x(\d+)bb\.(?:jpg|png|webp)""")

/**
 * [tracks] as rows of two that read downward, the first half on the left and the rest on the
 * right (1–3 beside 4–6), for a list wide enough for two songs side by side.
 */
private fun LazyListScope.songPairs(tracks: List<Track>, key: String, song: @Composable (Int, Track) -> Unit) {
  val half = (tracks.size + 1) / 2
  items(half, key = { "$key:pair:$it:${tracks[it].key}" }, contentType = { "song-pair" }) { row ->
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
      Box(Modifier.weight(1f)) { song(row, tracks[row]) }
      Box(Modifier.weight(1f)) { tracks.getOrNull(row + half)?.let { song(row + half, it) } }
    }
  }
}

/**
 * The play button, travelling as one from its place on the hero into the top bar: it scrolls
 * with the hero, then eases up and shrinks into the bar's corner, and stays there as the bar's play.
 */
@Composable
private fun FlowingPlayButton(
  name: String,
  colour: Color,
  onColour: Color,
  set: () -> Float,
  heroHeight: () -> Int,
  state: LazyListState,
  enabled: Boolean,
  edge: Dp,
  onPlay: () -> Unit,
) {
  val density = LocalDensity.current
  val screen = LocalConfiguration.current.screenWidthDp.dp
  val statusTop = WindowInsets.statusBars.getTop(density)
  val play = LocalArtistSizes.current.play
  val glyph = LocalArtistSizes.current.glyph
  Box(
    Modifier.graphicsLayer {
        val hero = heroHeight()
        val scrolled = if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else hero.toFloat()
        val raw = set()
        val p = raw * raw * (3f - 2f * raw)
        val size = play.toPx()
        val k = 38.dp.toPx() / size
        val restLeft = (screen - edge - play).toPx()
        val restTop = hero - (PLAY_BOTTOM + play).toPx() - scrolled
        // The bar's play sits centred in the last 48dp slot of the bar.
        val barCenterX = (screen - 8.dp - 24.dp).toPx()
        val barCenterY = statusTop + 30.dp.toPx()
        val barLeft = barCenterX - size * k / 2
        val barTop = barCenterY - size * k / 2
        translationX = restLeft + (barLeft - restLeft) * p
        translationY = restTop + (barTop - restTop) * p
        val scale = 1f + (k - 1f) * p
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0f, 0f)
      }
      .size(play)
      .glow(colour, alpha = .45f, spread = .9f)
      .background(colour, DaylightShape.Sun)
      .pressable(enabled = enabled, onClickLabel = "Play $name", onClick = onPlay),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.PlayArrow, "Play $name", Modifier.size(glyph), tint = onColour)
  }
}

@Composable
private fun ArtistHero(
  profile: ArtistProfile?,
  name: String,
  still: String?,
  colour: Color,
  video: SilentVideo?,
  loading: Boolean,
  canPlay: Boolean,
  shown: () -> Float,
  playColour: Color,
  onPlayColour: Color,
  onPlay: () -> Unit,
  onShuffle: () -> Unit,
  onRadio: () -> Unit,
  modifier: Modifier = Modifier,
  wordmarkInHero: Boolean = true,
  wordmarkLoaded: Boolean = false,
  onWordmarkLoaded: () -> Unit = {},
  playInHero: Boolean = true,
  stretch: () -> Float = { 0f },
  placeholder: String? = null,
  /** Where the name, caption and play button sit in from the hero's sides. */
  edge: Dp = Space.page,
  /** The width the name is fitted to: the screen's, or a sideways tablet's pane. */
  heroWidth: Dp = LocalConfiguration.current.screenWidthDp.dp,
  /** The tallest the hero may be (a tablet held upright). */
  heroMax: Dp = Dp.Infinity,
  /** A sideways tablet's left pane: the portrait square and whole, the name and actions under it. */
  pane: Boolean = false,
) {
  val visuals = profile?.visuals
  val context = LocalContext.current
  val ink = LocalDaylightColors.current.text
  val sizes = LocalArtistSizes.current
  // A better portrait replacing the first one cross-fades over it, never through a blank frame.
  var shownStill by remember { mutableStateOf<String?>(null) }
  val image =
    remember(still, context, heroMax) {
      ImageRequest.Builder(context).data(still).size(if (heroMax < Dp.Infinity) TABLET_HERO_PX else LARGE_ARTWORK_PX).placeholderMemoryCacheKey(shownStill ?: placeholder).crossfade(280).build().also { shownStill = still }
    }
  // While pulled, the hero itself grows by the pull (the list clips anything drawn above its
  // top, so moving the list down left a bare strip there). Everything in it stays pinned to its
  // bottom edge, and the portrait scales up from there into the new room.
  BoxWithConstraints(
    modifier.fillMaxWidth().layout { measurable, constraints ->
      val extra = stretch().roundToInt().coerceAtLeast(0)
      val placeable = measurable.measure(constraints)
      layout(placeable.width, placeable.height + extra) { placeable.place(0, extra) }
    }
  ) {
    val height =
      when {
        pane -> maxWidth + PANE_NAME
        heroMax < Dp.Infinity -> minOf(maxWidth * 1.22f, heroMax)
        else -> (maxWidth * 1.22f).coerceIn(400.dp, 600.dp)
      }
    val width = maxWidth
    Box(Modifier.fillMaxWidth().height(height).background(colour)) {
      // While pulled, the portrait (still or moving) scales up from its lower edge to fill the
      // space opened above it.
      Box(
        (if (pane) Modifier.fillMaxWidth().height(width).paneHero() else Modifier.fillMaxSize().cardHero())
          .graphicsLayer {
            val k = 1f + stretch() / size.height
            scaleX = k
            scaleY = k
            transformOrigin = TransformOrigin(.5f, 1f)
          }
      ) {
        // A banner (a tablet's hero, wider than tall) keeps the upper part of the portrait, where
        // the face usually is, rather than its middle.
        val bias = if (heroMax < Dp.Infinity && !pane) HERO_BIAS else 0f
        AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, bias))
        video?.let { SilentVideoSurface(it, Modifier.fillMaxSize(), bias) }
        // The portrait melts into the page colour over its lower part. (It grows with the
        // portrait, so its top shade never leaves an edge across a pulled hero.)
        Box(
          Modifier.fillMaxSize()
            .background(
              Brush.verticalGradient(
                0f to Color.Black.copy(alpha = .22f),
                .18f to Color.Transparent,
                .55f to colour.copy(alpha = 0f),
                .8f to colour.copy(alpha = .72f),
                1f to colour,
              )
            )
            // In a pane the portrait also feathers into the page at its right, where the rows begin.
            .then(if (pane) Modifier.background(Brush.horizontalGradient(.9f to colour.copy(alpha = 0f), 1f to colour)) else Modifier)
        )
      }
      // The name, left, over its caption line. (Once the page scrolls, Apple's name artwork is
      // carried by FlowingWordmark instead, and this copy only hides, so it's there on the frame
      // the page comes back to rest.) Our type shows at once; if Apple has name artwork, it fades
      // in over the text once it has loaded, once per page.
      run {
        val wordmarkIn by animateFloatAsState(if (wordmarkLoaded) 1f else 0f, tween(260), label = "artist-wordmark")
        Box(
          Modifier.align(Alignment.BottomStart)
            .padding(start = edge, end = edge + sizes.play + 16.dp, bottom = NAME_BOTTOM)
            .graphicsLayer {
              val t = shown()
              alpha = if (wordmarkInHero) t else 0f
              translationY = (1f - t) * -24.dp.toPx()
            },
          contentAlignment = Alignment.BottomStart,
        ) {
          if (wordmarkIn < 1f)
            Text(
              name,
              style =
                com.sh1vvy.daylight.next.design.rememberWordFit(
                  name,
                  sizes.name,
                  with(LocalDensity.current) { (heroWidth - edge * 2 - sizes.play - 16.dp).roundToPx() },
                ),
              color = ink,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.graphicsLayer { alpha = 1f - wordmarkIn }.semantics { contentDescription = "$name, artist" },
            )
          if (visuals?.wordmarkUrl != null)
            AsyncImage(
              visuals.wordmarkUrl,
              name,
              Modifier.size(wordmarkSize(visuals.wordmarkAspect, width, edge, sizes)).graphicsLayer { alpha = wordmarkIn },
              contentScale = ContentScale.Fit,
              alignment = Alignment.BottomStart,
              onSuccess = { onWordmarkLoaded() },
            )
        }
      }
      // Shuffle and Radio read as a caption under the name: a small icon and a word each, no
      // shapes around them, so the portrait and the name stay the picture.
      Row(
        Modifier.align(Alignment.BottomStart)
          .padding(start = edge - 8.dp, bottom = CAPTION_BOTTOM)
          .height(CAPTION_HEIGHT)
          .graphicsLayer { alpha = ((shown() - .3f) / .3f).coerceIn(0f, 1f) },
        verticalAlignment = Alignment.CenterVertically,
      ) {
        HeroCaptionAction(Icons.Rounded.Shuffle, "Shuffle", ink, canPlay, onShuffle)
        HeroCaptionAction(Icons.Rounded.Sensors, "Radio", ink, canPlay, onRadio)
      }
      // The play button, alone on the image at the right, in the name artwork's own colour. At
      // rest it's part of the hero (and bounces with it); once the page scrolls, FlowingPlayButton
      // carries the same button up into the top bar.
      if (playInHero) Box(
        Modifier.align(Alignment.BottomEnd)
          .padding(end = edge, bottom = PLAY_BOTTOM)
          .size(sizes.play)
          .glow(playColour, alpha = .5f, spread = .9f)
          .background(playColour, DaylightShape.Sun)
          .pressable(enabled = canPlay, onClickLabel = "Play $name", onClick = onPlay)
          .testTag("artist-play"),
        contentAlignment = Alignment.Center,
      ) {
        // Not ready to play yet: the glyph waits, dimmed, rather than a spinner.
        val glyph by animateFloatAsState(if (canPlay) 1f else .4f, tween(240), label = "play-ready")
        Icon(Icons.Rounded.PlayArrow, "Play $name", Modifier.size(sizes.glyph).graphicsLayer { alpha = glyph }, tint = onPlayColour)
      }
    }
  }
}

/** A caption-weight action on the hero: icon and word in the page's ink, a 48dp touch target. */
@Composable
internal fun HeroCaptionAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, ink: Color, enabled: Boolean, onClick: () -> Unit) {
  Row(
    Modifier.heightIn(min = 48.dp)
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .padding(horizontal = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(17.dp), tint = ink.copy(alpha = .8f))
    Text(label, Modifier.padding(start = 6.dp), style = tileTitle.copy(fontSize = 14.sp), color = ink.copy(alpha = .8f))
  }
}

/**
 * A silent HLS clip (artist motion, album motion covers) on its own player; releasing it can never
 * stop the audio media session. The player lives where it's remembered, apart from the surface
 * that shows it, so a page can keep it across its hero leaving and re-entering a list: the hero
 * comes back on the frame it left, never the still first.
 */
@androidx.compose.runtime.Stable
internal class SilentVideo(val player: ExoPlayer) {
  var ready by mutableStateOf(false)
  var failed by mutableStateOf(false)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberSilentVideo(url: String, maxSize: Int = 2160, play: Boolean = true, maxBitrate: Int = Int.MAX_VALUE): SilentVideo {
  val playing by rememberUpdatedState(play)
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val video =
    remember(url) {
      SilentVideo(
        ExoPlayer.Builder(context)
          // Played clips stay on disk, so coming back to a cover or an artist starts at once.
          .setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
              androidx.media3.datasource.DataSource.Factory {
                androidx.media3.datasource.cache.CacheDataSource.Factory()
                  .setCache(MotionCache.get(context))
                  .setUpstreamDataSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context))
                  .createDataSource()
              }
            )
          )
          .setLoadControl(
            DefaultLoadControl.Builder().setBufferDurationsMs(2_000, 8_000, 250, 700).build()
          )
          .build()
          .apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            trackSelectionParameters =
              trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                // The best rendition this phone can decode, up to [maxSize], from the first frame:
                // adaptive selection starts low and a short loop never earns its way up.
                .setMaxVideoSize(maxSize, maxSize)
                .setMaxVideoBitrate(maxBitrate)
                .setForceHighestSupportedBitrate(true)
                .build()
            setMediaItem(
              MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            )
            prepare()
          }
      )
    }
  val player = video.player
  DisposableEffect(video, lifecycle) {
    val listener =
      object : Player.Listener {
        override fun onRenderedFirstFrame() {
          video.ready = true
        }

        override fun onPlayerError(error: PlaybackException) {
          video.failed = true
        }
      }
    fun update() {
      player.playWhenReady = playing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }
    val observer = LifecycleEventObserver { _, _ -> update() }
    player.addListener(listener)
    lifecycle.addObserver(observer)
    update()
    onDispose {
      lifecycle.removeObserver(observer)
      player.removeListener(listener)
      player.clearVideoSurface()
      player.release()
    }
  }
  // Prepared while it waits (the player opening, say), playing once it's shown.
  LaunchedEffect(video, play) { player.playWhenReady = play && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
  return video
}

/** Shows [video]. Fades in on its first frame only; a surface coming back to a running clip is there at once. */
@Composable
internal fun SilentVideoSurface(video: SilentVideo, modifier: Modifier, bias: Float = 0f) {
  if (video.failed) return
  val opacity by animateFloatAsState(if (video.ready) 1f else 0f, tween(240), label = "artist-video-ready")
  AndroidView(
    factory = { ctx ->
      TextureView(ctx).apply {
        isOpaque = false
        addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
          val w = view.width.toFloat()
          val h = view.height.toFloat()
          if (w > 0 && h > 0)
            setTransform(
              Matrix().apply {
                val size = maxOf(w, h)
                // Cropped like ContentScale.Crop with a vertical [bias] (-1 keeps the top).
                setScale(size / w, size / h, w / 2, h * (1f + bias) / 2)
              }
            )
        }
        video.player.setVideoTextureView(this)
      }
    },
    onRelease = { video.player.clearVideoTextureView(it) },
    modifier =
      modifier
        // The crop scales the picture past the view's edges; a TextureView doesn't clip it there.
        .clipToBounds()
        .testTag("artist-motion")
        .semantics {
          stateDescription = if (video.ready) "Artist artwork ready" else "Artist artwork loading"
        }
        .graphicsLayer { alpha = opacity },
  )
}

/** One disk cache for silent motion clips (album covers, artist motion), made off the UI thread. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object MotionCache {
  private var cache: androidx.media3.datasource.cache.SimpleCache? = null

  @Synchronized
  fun get(context: android.content.Context): androidx.media3.datasource.cache.SimpleCache =
    cache
      ?: androidx.media3.datasource.cache.SimpleCache(
          java.io.File(context.applicationContext.cacheDir, "motion-v1"),
          androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(320L * 1024 * 1024),
          androidx.media3.database.StandaloneDatabaseProvider(context.applicationContext),
        )
        .also { cache = it }
}


private val creditParts = Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•| with )\s*""", RegexOption.IGNORE_CASE)
