// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.design.morphOrClip
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Public
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape as ComposeShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.HomeSection
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.data.HomeSource
import com.sh1vvy.daylight.next.data.QUICK_PICKS
import com.sh1vvy.daylight.next.data.prepareHome
import com.sh1vvy.daylight.next.data.musicGuard
import com.sh1vvy.daylight.next.data.regionName
import com.sh1vvy.daylight.next.data.regionSongs
import com.sh1vvy.daylight.next.data.artistNames
import com.sh1vvy.daylight.next.design.*


/** A card's shape says what it is. */
internal fun CatalogCard.contentKind(): ContentKind =
  when (kind) {
    "artist" -> ContentKind.ARTIST
    "category" -> ContentKind.MOOD
    "album" -> ContentKind.ALBUM
    "song" -> ContentKind.SONG
    else -> if (title.contains("mix", ignoreCase = true) || title.contains("radio", ignoreCase = true)) ContentKind.MIX else ContentKind.PLAYLIST
  }

/** My Mix plus YouTube's own mixes for this account; nothing invented. */
internal data class MadeForYou(val mix: Boolean, val personal: Boolean, val cards: List<CatalogCard>)

private val mixName = Regex("""\b(mix|supermix|radio)\b""", RegexOption.IGNORE_CASE)

/** A personal mix or station, by what it is rather than which shelf YouTube put it on. */
internal fun isMixCard(card: CatalogCard) = card.kind == "playlist" && mixName.containsMatchIn(card.title)

internal fun isMixShelf(section: HomeSection) =
  section.title.contains("mixed for you", ignoreCase = true) ||
    section.title.contains("mixes for you", ignoreCase = true) ||
    (section.cards.size >= 2 && section.cards.count(::isMixCard) * 5 >= section.cards.size * 3)

/**
 * Home in Daylight's own order rather than YouTube's: where you left off, quick picks, your mixes,
 * what's new from the artists you play, forgotten favourites, your region's chart, then moods.
 * Each piece is optional; nothing is shown that isn't real. A song or record appears once on the
 * page: the earlier section keeps it.
 */
internal data class HomePlan(
  val jumpBackIn: List<CatalogCard> = emptyList(),
  val quick: HomeSection? = null,
  val fromYourArtists: HomeSection? = null,
  val forgotten: HomeSection? = null,
  val chart: HomeSection? = null,
  val moods: HomeSection? = null,
)

internal const val JUMP_BACK_IN = "Jump back in"
internal const val FROM_YOUR_ARTISTS = "New from your artists"

internal fun homePlan(
  page: List<HomeSection>,
  recents: List<CatalogCard>,
  yourArtists: Set<String>,
  regionChart: HomeSection? = null,
  /** YouTube's new releases page, for what's out from the artists you play (its own shelf is Discover's). */
  newReleases: List<HomeSection> = emptyList(),
): HomePlan {
  val shown = HashSet<String>()
  fun List<CatalogCard>.fresh(limit: Int) = filter { it.id !in shown }.distinctBy { it.id }.take(limit).also { cards -> cards.mapTo(shown) { it.id } }
  val byModule = page.groupBy(::moduleOf)

  // Where you left off: what you opened here first, then what YouTube remembers you playing.
  // Whole records, playlists, artists and mixes; single songs live in Quick picks.
  val played =
    page.filter { moduleOf(it) == HomeModule.LISTEN_AGAIN || it.isRecentsShelf() }.flatMap { it.cards }.filter { it.track == null }
  val jump = (recents + played).distinctBy { it.id }.take(6).takeIf { it.size >= 2 }.orEmpty()
  jump.mapTo(shown) { it.id }

  // A chart is a ranking, so it keeps every place; Quick picks steps around its songs instead,
  // and when that would leave too few picks, the chart is the one that goes.
  val ranked = (regionChart ?: byModule[HomeModule.CHART]?.firstOrNull())?.let { it.copy(cards = it.cards.distinctBy { c -> c.id }.take(10)) }?.takeIf { it.cards.size >= 3 }
  val picks = page.firstOrNull { it.title == QUICK_PICKS }?.cards.orEmpty().filter { it.id !in shown }
  val charted = ranked?.cards.orEmpty().mapTo(HashSet()) { it.id }
  val aroundChart = picks.filter { it.id !in charted }
  val keepChart = ranked != null && (aroundChart.size >= 8 || picks.isEmpty())
  val quick =
    page.firstOrNull { it.title == QUICK_PICKS }?.copy(cards = (if (keepChart) aroundChart else picks).fresh(16))?.takeIf { it.cards.isNotEmpty() }

  // Only releases by artists you actually play. A spotlight shelf ("'X' is here") is YouTube
  // telling you about one of yours, so its release leads.
  val news = byModule[HomeModule.NEW_RELEASES].orEmpty() + newReleases
  val spotlit =
    news.mapNotNull { shelf ->
      spotlightOf(shelf.title)?.let { name ->
        val folded = com.sh1vvy.daylight.core.SearchMatcher.normalize(name)
        shelf.cards.firstOrNull { com.sh1vvy.daylight.core.SearchMatcher.normalize(it.title).startsWith(folded) }
      }
    }
  val yours = news.filter { spotlightOf(it.title) == null }.flatMap { it.cards }.filter { card -> artistNames(card.subtitle).any { it in yourArtists } }
  val releases = (spotlit + yours).fresh(10)
  val fromYourArtists = releases.takeIf { it.isNotEmpty() }?.let { HomeSection("from-your-artists", FROM_YOUR_ARTISTS, it) }

  val forgotten =
    byModule[HomeModule.FORGOTTEN]?.firstOrNull()?.let { it.copy(cards = it.cards.fresh(12)) }?.takeIf { it.cards.count { c -> c.track != null } >= 3 }
  val chart = ranked.takeIf { keepChart }
  val moods = byModule[HomeModule.MOODS]?.firstOrNull()
  return HomePlan(jump, quick, fromYourArtists, forgotten, chart, moods)
}

private fun HomeSection.isRecentsShelf() =
  title.equals("Recents", true) || title.equals("Recently played", true) || title.equals(com.sh1vvy.daylight.next.data.BACK_IN_ROTATION, true)

internal fun madeForYou(state: ExperienceState, page: List<HomeSection>): MadeForYou =
  MadeForYou(
    mix = state.picks.isNotEmpty(),
    personal = state.homeSource != HomeSource.DISCOVERY,
    cards = page.filter(::isMixShelf).flatMap { it.cards }.distinctBy { it.id },
  )

internal fun songCard(track: Track) =
  CatalogCard(track.key, track.title, track.artist, track.artwork, track = track, kind = "song")

/** Everything Home's feed is made from, prepared once per published feed (scrolling never reshuffles it). */
internal data class HomeFeedState(val page: List<HomeSection>, val made: MadeForYou, val plan: HomePlan)

@Composable
internal fun rememberHomeFeed(state: ExperienceState, recents: List<CatalogCard>, seed: Long?): HomeFeedState {
  val page =
    remember(state.homeRevision, state.home, state.regionPool, state.region, state.profile == null, seed) {
      val guard = state.musicGuard()
      val regionSongs = state.regionSongs().map(::songCard)
      val country = regionName(state.region)
      // Signed out with a region, YouTube's shelves follow the network's location, not the chosen
      // country, so the region's own charts stand in for them.
      val source =
        if (state.profile == null && country != null && state.regionPool?.code == state.region)
          listOfNotNull(
            HomeSection("region-songs", "Popular in $country", regionSongs).takeIf { regionSongs.isNotEmpty() },
            state.regionPool?.artists?.takeIf { it.isNotEmpty() }?.let {
              HomeSection("region-artists", "Top artists in $country", it)
            },
          )
        else state.home.sections
      // Quick picks come from your own listening: songs you've played and liked, and suggestions
      // built on them. A region's chart fills in only when there's nothing of yours yet.
      val listened = (state.history.take(60) + state.likes.take(60)).filter(Track::isCatalogAudio).map(::songCard)
      val suggested = state.recommendations.filter(guard::allows).map(::songCard)
      prepareHome(source, guard, suggested.ifEmpty { regionSongs }, listened, seed)
    }
  val made = remember(page, state.picks.isEmpty(), state.homeSource) { madeForYou(state, page) }
  val yourArtists =
    remember(state.history, state.likes, state.artists) {
      (state.history.take(200) + state.likes).flatMapTo(HashSet()) { artistNames(it.artist) } +
        state.artists.flatMap { artistNames(it.name) }
    }
  val plan =
    remember(page, recents, yourArtists, state.regionPool, state.region, state.discover) {
      val country = regionName(state.region)
      val chart =
        country?.let { name ->
          state.regionSongs().take(10).map(::songCard).takeIf { it.size >= 3 }?.let { HomeSection("region-chart", "Top songs in $name", it) }
        }
      val newReleases = state.discover.sections.filter { moduleOf(it) == HomeModule.NEW_RELEASES }
      homePlan(page.filterNot(::isMixShelf), recents, yourArtists, chart, newReleases)
    }
  return remember(page, made, plan) { HomeFeedState(page, made, plan) }
}

/**
 * Discover's "For you": the shelves Home used to hold (Quick picks, your mixes, new releases from
 * your artists, Because you play, Forgotten favourites), for when you want to browse rather than
 * be handed one thing.
 */
@Composable
internal fun ForYouFeed(
  state: ExperienceState,
  feed: HomeFeedState,
  because: List<DaylightModel.BecauseYouPlay>,
  onCard: (CatalogCard) -> Unit,
  onPlayMix: () -> Unit,
  onPlayTrack: (Track) -> Unit,
  onPlayTracks: (List<Track>, Int) -> Unit,
  onRefresh: () -> Unit,
  coverArt: suspend (String) -> String?,
  /** Discover is the start page, so where you left off leads the page (Home has it otherwise). */
  jumpBackIn: Boolean = false,
) {
  val (page, made, plan) = feed
  // Each shelf's first covers are fetched before they're swiped to (memory or disk).
  ArtworkWarmup(remember(page) { page.flatMap { it.cards.take(8) }.map { it.artwork } }, 124.dp, limit = 64, parallel = 3)
  val more = remember(page, plan, made, jumpBackIn) { moreForYou(page, plan, made, jumpBackIn) }
  // Quick access first (songs for now, your mixes), then discovery, alternating
  // what's yours with what's new so the scroll keeps changing rhythm. Every shelf is optional.
  Column(verticalArrangement = Arrangement.spacedBy(SectionGap), modifier = Modifier.testTag("for-you")) {
    if (page.isEmpty() && (state.loading || !state.ready)) HomeSkeleton()
    if (jumpBackIn && plan.jumpBackIn.isNotEmpty()) JumpBackInStrip(plan.jumpBackIn, onCard)
    plan.quick?.let { QuickPicksPager(it, onPlayTrack, onPlayTracks) }
    if (made.mix || made.cards.isNotEmpty()) MadeForYouRow(coverArt, made, state.picks, onPlayMix, onCard, onRefresh)
    plan.fromYourArtists?.let { NewReleases(it, onCard) }
    because.getOrNull(0)?.let { BecauseYouPlayRow(it, onCard) }
    more.getOrNull(0)?.let { MoreShelf(it, onCard, onPlayTrack, onPlayTracks) }
    plan.chart?.let { ChartList(it, onCard, onPlayTrack) }
    more.getOrNull(1)?.let { MoreShelf(it, onCard, onPlayTrack, onPlayTracks) }
    plan.forgotten?.let { ForgottenFavourites(it, onPlayTracks) }
    because.getOrNull(1)?.let { BecauseYouPlayRow(it, onCard) }
    more.drop(2).forEach { MoreShelf(it, onCard, onPlayTrack, onPlayTracks) }
    plan.moods?.let { MoodCapsules(it, onCard) }
  }
}

/**
 * YouTube's other shelves for this account that the plan didn't already use, each holding only
 * what isn't elsewhere on the page: records first (new albums and singles, Albums for you), then
 * artists and playlists. At most four, so the page grows without turning into a wall of shelves.
 */
private fun moreForYou(page: List<HomeSection>, plan: HomePlan, made: MadeForYou, jumpBackIn: Boolean): List<HomeSection> {
  val shown = HashSet<String>()
  if (jumpBackIn) plan.jumpBackIn.mapTo(shown) { it.id }
  (made.cards + listOfNotNull(plan.quick, plan.fromYourArtists, plan.forgotten, plan.chart).flatMap { it.cards }).mapTo(shown) { it.id }
  val used = setOf(HomeModule.LISTEN_AGAIN, HomeModule.FORGOTTEN, HomeModule.CHART, HomeModule.MOODS, HomeModule.SONGS)
  return page
    .filter { !isMixShelf(it) && it.title != QUICK_PICKS && !it.isRecentsShelf() && spotlightOf(it.title) == null && moduleOf(it) !in used }
    .mapNotNull { section ->
      val fresh = section.cards.filter { it.id !in shown && it.track == null }.distinctBy { it.id }
      fresh.takeIf { it.size >= 3 }?.let { cards ->
        cards.mapTo(shown) { it.id }
        section.copy(cards = cards)
      }
    }
    .sortedByDescending { section -> section.cards.count { it.kind == "album" } * 2 >= section.cards.size }
    .take(4)
}

/**
 * Where you left off, when Discover is the start page: one slim row of small covers in their own
 * shapes (records and playlists as Panes, artists as Suns, mixes as Windows), each growing into
 * its page. Titles only, so it stays a strip rather than a shelf.
 */
@Composable
private fun JumpBackInStrip(cards: List<CatalogCard>, onCard: (CatalogCard) -> Unit) {
  Shelf(JUMP_BACK_IN) {
    items(cards, key = CatalogCard::id) { card ->
      ShapedTile(card.title, "", card.artwork, DaylightShape.of(card.contentKind(), 76.dp), 76.dp, centred = card.kind == "artist", morphKey = morphKeyOf(card)) { onCard(card) }
    }
  }
}

/** One of [moreForYou]'s shelves: new releases as Panes rather than a second lit feature. */
@Composable
private fun MoreShelf(section: HomeSection, onCard: (CatalogCard) -> Unit, onPlayTrack: (Track) -> Unit, onPlayTracks: (List<Track>, Int) -> Unit) {
  if (moduleOf(section) == HomeModule.NEW_RELEASES)
    Shelf(section.title) {
      items(section.cards, key = CatalogCard::id) { card ->
        ShapedTile(card.title, card.subtitle, card.artwork, DaylightShape.of(card.contentKind(), 132.dp), 132.dp, centred = card.kind == "artist", morphKey = morphKeyOf(card)) { onCard(card) }
      }
    }
  else HomeModuleView(section, onCard, onPlayTrack, onPlayTracks)
}

@Composable
internal fun SearchPill(onSearch: () -> Unit, onVoiceQuery: (String) -> Unit, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  val voice =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK)
        result.data
          ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
          ?.firstOrNull()
          ?.takeIf(String::isNotBlank)
          ?.let(onVoiceQuery)
    }
  val context = androidx.compose.ui.platform.LocalContext.current
  val canListen =
    remember(context) {
      Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
  Row(
    modifier
      .height(48.dp)
      .background(c.surface, DaylightShape.Capsule)
      .clip(DaylightShape.Capsule)
      .pressable(onClickLabel = "Search", onClick = onSearch)
      .padding(start = 18.dp, end = 6.dp)
      .testTag("open-search"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = c.muted)
    Text(
      "Songs, artists, lyrics",
      Modifier.weight(1f).padding(start = 10.dp),
      color = c.muted,
      fontFamily = AppFont,
      fontSize = 15.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    if (canListen)
      Box(
        Modifier.size(38.dp)
          .background(c.surfaceHigh, DaylightShape.Sun)
          .pressable(onClickLabel = "Search by voice") {
            voice.launch(
              Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a song, an artist or a lyric")
            )
          },
        contentAlignment = Alignment.Center,
      ) {
        Icon(Icons.Rounded.GraphicEq, "Search by voice", Modifier.size(18.dp), tint = c.text)
      }
  }
}

@Composable
internal fun MadeForYouRow(
  coverArt: suspend (String) -> String?,
  made: MadeForYou,
  picks: List<Track>,
  onPlayMix: () -> Unit,
  onCard: (CatalogCard) -> Unit,
  onRefresh: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val window = room
  val margin = window.margin
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    ModuleHeader("Made for you")
    if (made.cards.isEmpty()) {
      MyMixFeature(picks, made.personal, onPlayMix)
      return@Column
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      // Two and a half arches across a phone; a tablet keeps them arch-sized rather than poster-sized.
      val width = if (window.roomy) 176.dp else (maxWidth - margin * 2 - 24.dp) / 2.5f
      LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), 
        contentPadding = PaddingValues(horizontal = margin),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (made.mix)
          item("my-mix") {
            // My Mix isn't a list to open: it starts playing and keeps going, so it wears a play
            // button and says so, where the playlists beside it open their pages.
            MixArch("My Mix", if (made.personal) "Plays now and never runs out" else "Discovery mix, plays now", picks.firstOrNull()?.artwork, width, plays = true, onClick = onPlayMix)
          }
        items(made.cards, key = CatalogCard::id) { card -> MixTile(card, width, coverArt, onCard) }
      }
    }
  }
}

/**
 * A mix in a Window with Daylight's own cover: the album art of its first song, fading into its
 * own colour so our title reads cleanly (YouTube's covers carry text an arch would crop). Its page
 * grows out of the arch and wears the same art.
 */
@Composable
private fun MixTile(card: CatalogCard, width: Dp, coverArt: suspend (String) -> String?, onClick: (CatalogCard) -> Unit) {
  val art by produceState<String?>(null, card.id) { value = runCatching { coverArt(card.id) }.getOrNull() }
  MixArch(card.title, card.subtitle, art, width, morphKey = morphKeyOf(card)) { onClick(card.copy(artwork = art ?: card.artwork)) }
}

/** Every Made for you tile is this one shape: arch, title inside, two-line caption beneath. */
@Composable
internal fun MixArch(
  title: String,
  caption: String,
  art: String?,
  width: Dp,
  /** Where the arch leads, so that page grows out of it (see CardReveal). */
  morphKey: String? = null,
  /** Tapping plays rather than opens: a round play button sits in the arch. */
  plays: Boolean = false,
  onClick: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val palette = rememberArtworkPalette(art)
  Column(Modifier.width(width).pressable(onClickLabel = if (plays) "Play $title" else title, onClick = onClick), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.fillMaxWidth().aspectRatio(.78f).morphOrClip(morphKey, DaylightShape.Window).background(palette.deep), contentAlignment = Alignment.BottomStart) {
      art?.let {
        AsyncImage(
          coil3.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current).data(artworkAt(it, 512)).crossfade(300).build(),
          null,
          Modifier.fillMaxSize(),
          contentScale = ContentScale.Crop,
        )
      }
      Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to palette.deep.copy(alpha = 0f), .4f to palette.deep.copy(alpha = .15f), 1f to palette.deep.copy(alpha = .95f))))
      if (plays)
        Box(
          Modifier.align(Alignment.BottomEnd).padding(10.dp).size(40.dp).background(palette.glow, DaylightShape.Sun),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = palette.onGlow)
        }
      Text(
        title,
        Modifier.padding(start = 12.dp, end = if (plays) 54.dp else 12.dp, bottom = 14.dp),
        style = homeAccent.copy(fontSize = 22.sp, lineHeight = 22.sp),
        color = palette.ink,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Text(caption, style = tileSubtitle, color = c.muted, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}

/** Home's accent type: Bricolage Grotesque, bold and tight. */
internal val homeAccent get() =
  androidx.compose.ui.text.TextStyle(fontFamily = AccentFont, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp)

/** My Mix alone: a full-width feature, lit by the first pick, so the row has no empty space. */
@Composable
private fun MyMixFeature(picks: List<Track>, personal: Boolean, onPlay: () -> Unit) {
  val palette = rememberArtworkPalette(picks.firstOrNull()?.artwork)
  Row(
    Modifier.padding(horizontal = room.margin)
      .fillMaxWidth()
      .clip(DaylightShape.pane(320.dp))
      .background(Brush.linearGradient(listOf(palette.tone, palette.deep)))
      .pressable(onClickLabel = "Play My Mix", onClick = onPlay)
      .padding(14.dp)
      .testTag("my-mix"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(104.dp, 140.dp).clip(DaylightShape.Window).background(palette.deep)) {
      // A small mosaic of what's in the mix.
      Column {
        picks.take(4).chunked(2).forEach { row ->
          Row {
            row.forEach { t ->
              AsyncImage(t.artwork, null, Modifier.size(52.dp, 70.dp), contentScale = ContentScale.Crop)
            }
          }
        }
      }
    }
    Column(Modifier.weight(1f).padding(start = 16.dp)) {
      Text("My Mix", style = homeAccent.copy(fontSize = 34.sp, lineHeight = 34.sp), color = palette.ink)
      Text(
        if (personal) "Your rotation, extended" else "Discovery mix",
        Modifier.padding(top = 2.dp),
        style = tileSubtitle.copy(fontSize = 13.sp),
        color = palette.muted,
      )
      Text(
        picks.take(3).joinToString(" · ") { it.artist.substringBefore(",") },
        Modifier.padding(top = 8.dp),
        style = tileSubtitle,
        color = palette.muted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Box(Modifier.size(52.dp).background(palette.glow, DaylightShape.Sun), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.PlayArrow, null, Modifier.size(28.dp), tint = palette.onGlow)
    }
  }
}

@Composable
internal fun TrackPages(section: HomeSection, onPlay: (Track) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    ModuleHeader(section.title)
    SongColumns(section.cards.mapNotNull { it.track }, 3, section.id) { track, _ -> onPlay(track) }
  }
}

/**
 * Songs in columns of [rows], aligned to the page gutter, the next column peeking. A fling
 * settles on a column edge, so a column is never left half shown.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SongColumns(
  tracks: List<Track>,
  rows: Int,
  key: String,
  state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
  onPlay: (Track, Int) -> Unit,
) {
  val columns = remember(tracks, rows) { tracks.chunked(rows) }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val window = room
    val margin = window.margin
    // A phone shows one column and the edge of the next; a tablet holds each to a readable width.
    val width = (maxWidth - margin * 2 - 36.dp).let { if (window.roomy) it.coerceAtMost(Held.reading) else it }
    LazyRow(
      state = state,
      contentPadding = PaddingValues(horizontal = margin),
      horizontalArrangement = Arrangement.spacedBy(20.dp),
      flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(state),
      modifier = Modifier.testTag(if (key == "quick-picks") "home-quick-picks" else "home-track-pages"),
    ) {
      items(columns.size, key = { "$key:$it" }) { index ->
        Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          columns[index].forEach { track -> RecentRow(track, inset = 0.dp) { onPlay(track, tracks.indexOf(track)) } }
        }
      }
    }
  }
}

@Composable
internal fun Shelf(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
  val c = LocalDaylightColors.current
  val margin = room.margin
  Column(verticalArrangement = Arrangement.spacedBy(HeaderGap)) {
    Box(Modifier.heightIn(min = 40.dp).padding(horizontal = margin), contentAlignment = Alignment.CenterStart) {
      Text(title, style = sectionTitle, color = c.text)
    }
    LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), 
      contentPadding = PaddingValues(horizontal = margin),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
  }
}

@Composable
internal fun ShapedTile(
  title: String,
  subtitle: String,
  artwork: String?,
  shape: ComposeShape,
  width: Dp,
  height: Dp = width,
  centred: Boolean = false,
  /** Where this cover leads, so that page grows out of it (see CardReveal). */
  morphKey: String? = null,
  onClick: () -> Unit,
) {
  val c = LocalDaylightColors.current
  Column(
    Modifier.width(width).pressable(onClickLabel = title, onClick = onClick),
    horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Box(Modifier.size(width, height).morphOrClip(morphKey, shape).background(c.surface)) {
      if (artwork != null)
        AsyncImage(
          artworkRequestPx(with(androidx.compose.ui.platform.LocalDensity.current) { width.roundToPx() }).let { px -> rememberArtwork(artworkAt(artwork, px)!!, px) },
          null,
          Modifier.fillMaxSize(),
          contentScale = ContentScale.Crop,
        )
    }
    Text(title, style = tileTitle, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (subtitle.isNotBlank())
      Text(subtitle, Modifier.offset(y = (-6).dp), style = tileSubtitle, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
internal fun RecentRow(track: Track, inset: Dp = Space.page, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth()
      .pressable(onClickLabel = "Play ${track.title}", onClick = onClick)
      .padding(horizontal = inset, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // The cover casts a little of its own light, so a list of songs is a list of colours.
    val palette = rememberArtworkPaletteTarget(track.artwork)
    Box(
      Modifier.size(52.dp)
        .glow(palette.glow, alpha = .35f)
        .clip(DaylightShape.pane(52.dp))
        .background(c.surface)
    ) {
      track.artwork?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(track.title, style = MaterialTheme.typography.titleMedium, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(track.artist, style = MaterialTheme.typography.bodyMedium, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/**
 * Your picture, top right on Home: it opens Settings, which grows out of it (CardReveal) as the
 * picture itself flies up into the page's own large one, and folds back into it.
 */
@Composable
internal fun AccountButton(state: ExperienceState, onOpen: () -> Unit) {
  val c = LocalDaylightColors.current
  // A small avatar (26dp) inside a full 44dp touch target, the same height as the weather and
  // search beside it so the three sit on one line, its right edge on the page margin.
  Box(
    Modifier.size(44.dp)
      .pressable(onClickLabel = "Settings", onClick = onOpen)
      .testTag("account-menu"),
    contentAlignment = Alignment.CenterEnd,
  ) {
    Box(
      Modifier.size(26.dp)
        .cardOrigin(SettingsSection.MAIN.cardKey, DaylightShape.Sun)
        .background(Brush.radialGradient(listOf(Sun, Sun.copy(alpha = .55f), c.surfaceHigh))),
      contentAlignment = Alignment.Center,
    ) {
      val avatar = state.profile?.avatar
      val initial = state.profile?.name?.firstOrNull()?.uppercase()
      val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
      when {
        keepsake != null -> keepsake.Avatar(Modifier.fillMaxSize())
        avatar != null -> AsyncImage(avatar, "Account", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        initial != null -> Text(initial, color = OnSun, fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        else -> Icon(Icons.Rounded.Person, "Account", Modifier.size(16.dp), tint = OnSun)
      }
    }
  }
}

internal val sectionTitle get() =
  androidx.compose.ui.text.TextStyle(fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-.3).sp)
internal val tileTitle get() =
  androidx.compose.ui.text.TextStyle(fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
internal val tileSubtitle get() = androidx.compose.ui.text.TextStyle(fontFamily = AppFont, fontSize = 12.sp, lineHeight = 16.sp)
