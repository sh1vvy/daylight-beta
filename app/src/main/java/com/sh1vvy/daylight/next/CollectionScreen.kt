// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.design.cardHero
import com.sh1vvy.daylight.next.design.cardReveal
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.drawText
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.hazeEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "12 songs · 48 min" or "1 hr 5 min" for longer lists. */
internal fun collectionSummary(tracks: List<Track>): String {
  val minutes = tracks.sumOf { it.durationMs } / 60_000
  val length =
    when {
      minutes <= 0 -> null
      minutes >= 60 -> "${minutes / 60} hr ${minutes % 60} min"
      else -> "$minutes min"
    }
  val count = "${tracks.size} ${if (tracks.size == 1) "song" else "songs"}"
  return listOfNotNull(count, length).joinToString(" · ")
}

private val countOrLength = Regex("""^\d[\d,.]*[KMB]?\+?\s*(tracks?|songs?|views?|minutes?|mins?|hours?|hrs?)$|^\d+:\d+(:\d+)?$""", RegexOption.IGNORE_CASE)

/** YouTube's subtitle minus its own counts and lengths, which go stale; ours sit below it. */
internal fun collectionByline(subtitle: String): String =
  subtitle.split(bylineSplit).map(String::trim).filterNot { it.isEmpty() || countOrLength.matches(it) }.joinToString(" · ")

/** The Library's Liked songs, shown as a playlist page of its own. */
internal const val LIKED_ID = "daylight:liked"

internal fun likedCard(liked: List<Track>) =
  CatalogCard(LIKED_ID, "Liked songs", "Your likes", liked.firstOrNull()?.artwork, browseId = LIKED_ID, kind = "playlist")

/** Songs kept on the phone, shown as a playlist page beside Liked songs. */
internal const val DOWNLOADS_ID = "daylight:downloads"

internal fun downloadsCard(songs: List<Track>) =
  CatalogCard(DOWNLOADS_ID, "Downloads", "On this phone", songs.firstOrNull()?.artwork, browseId = DOWNLOADS_ID, kind = "playlist")

internal fun isAlbum(card: CatalogCard) = card.kind == "album" || card.browseId?.startsWith("MPRE") == true

/** "ALBUM · 2025", "SINGLE · 2024", "PLAYLIST": what it is, and its year when YouTube says. */
internal fun collectionLabel(card: CatalogCard): String {
  val parts = card.subtitle.split(bylineSplit).map(String::trim)
  val year = parts.firstOrNull { it.matches(yearOnly) }
  val type =
    parts.firstOrNull { it.equals("single", true) || it.equals("ep", true) || it.equals("album", true) }?.uppercase()
      ?: if (isAlbum(card)) "ALBUM" else if (card.contentKind() == ContentKind.MIX) "MIX" else "PLAYLIST"
  return listOfNotNull(type, year).joinToString(" · ")
}

/**
 * An album or playlist, on the shared hero: the whole artwork full-bleed at the top (square, never
 * cropped), fading into the page colour sampled from it, with the label, title and details on the
 * fade. Albums put a Sun play button on a horizon line; playlists, being yours, get a plain Play
 * pill. On scroll the art drifts at half speed and dims, and the title sets into the bar. Albums
 * with an Apple motion cover play it in place of the still.
 */
@Composable
internal fun CollectionScreen(
  card: CatalogCard,
  model: DaylightModel,
  liked: List<Track>,
  playback: DaylightModel.Playback,
  onBack: () -> Unit,
  onCard: (CatalogCard) -> Unit = {},
) {
  val collections by model.collections.collectAsStateWithLifecycle()
  val mores by model.collectionMores.collectAsStateWithLifecycle()
  val state = collections[card.browseId] ?: DaylightModel.Collection(card.browseId.orEmpty(), loading = true)
  val more = mores[card.browseId] ?: DaylightModel.CollectionMore(card.browseId.orEmpty())
  val haze = remember { dev.chrisbanes.haze.HazeState() }
  // Where the hero's title sits on screen, so its flying copy starts exactly there.
  // Kept with the page's saved state: coming back scrolled down, the hero isn't laid out to measure.
  var titleX by rememberSaveable { mutableFloatStateOf(0f) }
  var titleY by rememberSaveable { mutableFloatStateOf(0f) }
  var titleW by rememberSaveable { mutableIntStateOf(0) }
  var titleH by rememberSaveable { mutableIntStateOf(0) }
  val mine = card.id == LIKED_ID
  // Downloads, like Liked songs, is a page of Daylight's own rather than one fetched from YouTube.
  val kept = card.id == DOWNLOADS_ID
  val downloads by model.downloads.collectAsStateWithLifecycle()
  val tracks =
    when {
      mine -> liked
      kept -> remember(downloads) { downloads.values.map { it.track } }
      else -> state.tracks.takeIf { state.id == card.browseId }.orEmpty()
    }
  val loading = !mine && !kept && state.loading && tracks.isEmpty()
  val failed = !mine && !kept && state.failed && tracks.isEmpty()
  val album = isAlbum(card)
  // Your own playlists can be edited in place: ••• → Edit turns the page into its editor.
  val owned by model.ownedPlaylists.collectAsStateWithLifecycle()
  val editable = !album && !mine && !kept && owned[card.browseId] == true
  var shownTitle by rememberSaveable(card.id) { mutableStateOf(card.title) }
  var editing by rememberSaveable(card.id) { mutableStateOf(false) }
  var editor by remember(card.id) { mutableStateOf<com.sh1vvy.daylight.core.EditablePlaylist?>(null) }
  val draft = remember(card.id) { mutableStateListOf<com.sh1vvy.daylight.core.CollectionItem>() }
  var draftTitle by remember(card.id) { mutableStateOf(card.title) }
  // ••• hands the songs' space to the page's menu, as the player's ••• does with its controls.
  var pageMenu by remember { mutableStateOf(false) }
  // Making a share link outlives the menu that asked for it (the menu folds away at once).
  val shareScope = rememberCoroutineScope()
  var menuPage by remember { mutableStateOf(PageMenuPage.MAIN) }
  LaunchedEffect(pageMenu) { if (pageMenu) menuPage = PageMenuPage.MAIN }
  val songMenus = LocalSongMenus.current
  val removals by model.removals.collectAsStateWithLifecycle()
  val importsAll by model.imports.collectAsStateWithLifecycle()
  val importing = importsAll[card.browseId]
  val leftoversAll by model.importLeftovers.collectAsStateWithLifecycle()
  val leftovers = remember(leftoversAll, card.id) { model.leftoversOf(leftoversAll, card) }
  // A song from "Not found" being looked for: adding a result lets it go from that list.
  var lookingFor by remember { mutableStateOf<com.sh1vvy.daylight.core.ImportedTrack?>(null) }
  val suggestedAll by model.suggested.collectAsStateWithLifecycle()
  val suggested = suggestedAll[card.browseId]
  androidx.activity.compose.BackHandler(pageMenu) { if (menuPage != PageMenuPage.MAIN) menuPage = PageMenuPage.MAIN else pageMenu = false }
  LaunchedEffect(editing) {
    if (!editing) return@LaunchedEffect
    // The rows are fetched fresh with their edit ids; until then the page's own songs show, dimmed.
    val fresh = card.browseId?.let { model.playlistEditor(it) }
    if (fresh == null) editing = false
    else {
      editor = fresh
      draft.clear()
      draft.addAll(fresh.items)
    }
  }
  fun startEditing() {
    editor = null
    draft.clear()
    draftTitle = shownTitle
    editing = true
  }
  fun finishEditing() {
    editor?.let { before ->
      model.savePlaylist(card, before, draftTitle, draft.toList())
      draftTitle.trim().takeIf(String::isNotEmpty)?.let { shownTitle = it }
    }
    editing = false
    editor = null
  }
  androidx.activity.compose.BackHandler(editing) {
    editing = false
    editor = null
  }
  // The hero title's size: a single word too wide for the room beside the play button is set
  // smaller rather than broken. Shared with the copy that flies into the bar.
  // Phone, upright tablet (one held column) or sideways tablet (cover left, rows right).
  val layout = rememberHeroLayout()
  // Sideways the cover stands on its own in the left pane, below the bar and in from the page's
  // margin, as large as the height leaves room for with the details and the dock under it.
  val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val dock = dockPadding()
  val window = room
  val paneSide =
    if (!layout.twoPane) 0.dp
    else minOf(window.width * .42f, window.height - statusTop - PANE_COVER_TOP - PANE_COVER_DETAILS - dock).coerceAtLeast(240.dp)
  val titleStyle =
    rememberWordFit(
      shownTitle,
      // A tablet sets the title larger: sideways it heads a pane of its own.
      when {
        layout.twoPane -> collectionTitleStyle.copy(fontSize = 56.sp, lineHeight = 52.sp, letterSpacing = (-1.2).sp)
        layout.roomy -> collectionTitleStyle.copy(fontSize = 46.sp, lineHeight = 44.sp)
        else -> collectionTitleStyle
      },
      with(LocalDensity.current) { (if (layout.twoPane) paneSide - PANE_PLAY - 16.dp else layout.width - layout.edge * 2 - COLLECTION_PLAY - 16.dp).roundToPx() },
    )
  // Everything on the page is decoded ahead of the scroll: the songs top-down, then the shelves
  // and featured artists at the bottom as soon as they're known.
  if (!album) ArtworkWarmup(remember(tracks) { tracks.map { it.artwork } }, 48.dp, limit = 300, parallel = 4)
  if (more.id == card.browseId) {
    ArtworkWarmup(remember(more) { listOfNotNull(more.moreBy, more.similar).flatMap { it.cards }.map { it.artwork } }, 148.dp, limit = 24)
    ArtworkWarmup(remember(more) { more.featured.map { it.artwork } }, 112.dp, limit = 12)
  }
  val base = LocalDaylightColors.current
  // Liked songs has no cover of its own: four of its songs' covers make one.
  val mosaic = remember(mine, kept, tracks) { if (mine || kept) tracks.mapNotNull { it.artwork }.distinct().take(4) else emptyList() }
  // A cover you chose stands in for YouTube's.
  val covers by model.playlistCovers.collectAsStateWithLifecycle()
  val customCover = if (mine || kept || album) null else model.coverOf(covers, card)
  // A mix wears Daylight's own cover, the one its arch shows: its first song's album art.
  val mix = !mine && !kept && !album && card.contentKind() == ContentKind.MIX
  val mixCover by produceState<String?>(null, card.id, mix) { if (mix) value = runCatching { model.coverArt(card.id) }.getOrNull() }
  val art = customCover ?: mixCover ?: card.artwork ?: mosaic.firstOrNull()
  val pickCover =
    androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { picked ->
      picked?.let { model.setCover(card, it) }
    }
  val palette = rememberArtworkPalette(art)
  val darkPage = palette.deep.luminance() < .45f
  val page =
    base.copy(
      mode = if (darkPage) DaylightMode.NIGHT else DaylightMode.DAY,
      background = palette.deep,
      surface = lerp(palette.deep, palette.ink, .08f),
      surfaceHigh = lerp(palette.deep, palette.ink, .16f),
      text = palette.ink,
      muted = palette.muted,
    )
  val likedKeys = remember(liked) { liked.mapTo(HashSet(), Track::key) }
  val reduced = LocalReducedMotion.current
  val list = rememberLazyListState()
  val reorder = rememberPlaylistReorder(list)
  // Pulling down at the top grows the hero and zooms the art into the room, as on artist pages.
  val (stretch, stretchConnection) = rememberHeroStretch()
  var heroPx by rememberSaveable { mutableIntStateOf(1) }
  // 0 with the hero in full view, 1 once its title has gone under the bar.
  // Sideways the hero doesn't scroll (it has its own pane), so it never sets into the bar.
  val twoPane = layout.twoPane
  val set by remember(twoPane) {
    derivedStateOf {
      if (twoPane) 0f
      else if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / (heroPx * .7f)).coerceIn(0f, 1f)
    }
  }
  val heroInView by remember(twoPane) { derivedStateOf { twoPane || list.firstVisibleItemIndex == 0 } }
  // The list feeds the bar's frost only while there's frost to see: recording it for the blur
  // every frame costs the GPU dearly, most of all while the page opens or closes.
  // Keyed like [set]: after a rotation it must read the new one, not the sideways page's (always 0).
  val frosted by remember(twoPane) { derivedStateOf { set > 0f } }
  // Turned upright from sideways, the list keeps its first row in place, which leaves the hero
  // (upright only) above the screen: a page that was at its top comes back to its top.
  LaunchedEffect(twoPane) {
    if (!twoPane && list.firstVisibleItemIndex == 1 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
    // The hero composed in the rotation's first frames is placed once with the old window's
    // geometry (its details landed off the screen's lower right) and kept there until the list
    // next lays out: once the turn has settled, the list lays its items out again where they are.
    repeat(2) { withFrameNanos {} }
    list.dispatchRawDelta(1f)
    withFrameNanos {}
    list.dispatchRawDelta(-1f)
  }
  // An album's moving cover, when Apple has one; looked up from its first song.
  val first = tracks.firstOrNull()
  val motion by
    produceState<String?>(null, album, first?.key) {
      value = if (album && first != null) runCatching { model.motionArtwork(first.copy(albumTitle = first.albumTitle ?: card.title)) }.getOrNull() else null
    }
  // Its player belongs to the page, not the hero row, so scrolling the hero away and back keeps
  // the clip running where it was; it only pauses while the hero is off screen.
  // Built once the page has finished opening (see rememberPageSettled), never on the open's frames,
  // and let go while the page is held covered under another.
  val settled = com.sh1vvy.daylight.next.design.rememberPageSettled()
  val pageShown = com.sh1vvy.daylight.next.design.LocalPageShown.current
  val motionVideo = motion?.takeIf { settled && pageShown }?.let { url -> key(url) { rememberSilentVideo(url, play = heroInView && !reduced) } }
  var query by rememberSaveable(card.id) { mutableStateOf("") }
  // The first rows stagger in as the page opens, once: rows a scroll brings back are simply there.
  // Saved with the page, so coming back to it from a page it opened doesn't play the entrance again.
  val opened = rememberSaveable(card.id, saver = Opened.Saver) { Opened() }
  LaunchedEffect(card.id, tracks.isNotEmpty()) {
    if (tracks.isNotEmpty()) {
      delay(Motion.staggerDelay(Motion.StaggerMaxRows).toLong() + 100)
      opened.done = true
    }
  }
  // Opening, the first frames build only the hero (what grows out of the tile; the rows are below
  // the window then anyway); the rows are built one a frame after it, top first, into room kept for
  // them, in the same order their entrance runs. Two a frame cost ~25 ms frames; all on the first
  // frame held it up for ~40 ms.
  var built by remember { mutableIntStateOf(if (opened.done || reduced) Int.MAX_VALUE else 0) }
  LaunchedEffect(tracks.isNotEmpty()) {
    if (built == Int.MAX_VALUE || tracks.isEmpty()) return@LaunchedEffect
    repeat(3) { withFrameNanos {} }
    while (built < 16) {
      withFrameNanos {}
      built += 1
    }
    built = Int.MAX_VALUE
  }
  // Worked out once for the page, not in every row as it composes.
  // An album opened from an artist's shelf says only its year: its artist is then the one every
  // song shares.
  val sharedArtist = remember(album, tracks) { if (album && tracks.size > 1) tracks.first().artist.takeIf { a -> a.isNotBlank() && tracks.all { it.artist.equals(a, true) } } else null }
  val albumArtist = remember(album, card.subtitle, sharedArtist) { if (album) collectionByline(card.subtitle).split(" · ").firstOrNull { p -> p.isNotBlank() && !p.matches(kindOrYear) } ?: sharedArtist else null }
  // Suggestions arrive once the songs are in (so none of them is suggested back).
  LaunchedEffect(editable, loading, importing == null) { if (editable && !loading && importing == null) model.suggestFor(card, tracks) }
  // Typing on your own playlist also searches the catalogue (after a short pause).
  var finding by remember { mutableStateOf(false) }
  val found by produceState(emptyList<Track>(), query, editable) {
    if (!editable || query.isBlank()) { value = emptyList(); finding = false; return@produceState }
    finding = true
    delay(300)
    val have = tracks.mapTo(HashSet(), Track::key)
    value = model.findSongs(query.trim()).filter { it.key !in have }.take(20)
    finding = false
  }
  // Which copy of its song each row is (a playlist can hold a song twice): removals name rows by it.
  val occurrences = remember(tracks) { val seen = HashMap<String, Int>(); tracks.map { t -> seen.merge(t.key, 1, Int::plus)!! - 1 } }
  val shown = remember(tracks, query) { if (query.isBlank()) tracks else tracks.filter { it.title.contains(query, true) || it.artist.contains(query, true) } }
  LendPageLight("collection:${card.id}", page)
  // The page opens out of its tile and folds back into it (CardReveal).
  val reveal = com.sh1vvy.daylight.next.design.rememberCardReveal(card.browseId?.takeIf { card.kind != "category" }?.let { "cover:$it" })
  CompositionLocalProvider(LocalDaylightColors provides page, com.sh1vvy.daylight.next.design.LocalCardReveal provides reveal) {
    Box(
      Modifier.fillMaxSize()
        .cardReveal(reveal)
        .background(page.background)
    ) {
      FoldSongMenusOnScroll(list)
      // Starting a search on your playlist glides the field up under the bar, so what it finds
      // shows above the keyboard.
      val barRoom = with(LocalDensity.current) { (androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(this) + 64.dp.roundToPx()) }
      val searching = editable && query.isNotBlank()
      LaunchedEffect(searching) {
        if (!searching) return@LaunchedEffect
        val find = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "find" }
        // Sideways the rows have no hero above them and already start under the bar.
        if (find == null || find.offset > barRoom) { if (twoPane) list.animateScrollToItem(1) else list.animateScrollToItem(2, -barRoom) }
      }
      // The cover: Liked songs' four-cover mosaic, the still, or an album's motion over it.
      val cover: @Composable BoxScope.() -> Unit = {
        if (mosaic.size >= 4)
          Column(Modifier.fillMaxSize()) {
            mosaic.chunked(2).forEach { pair ->
              Row(Modifier.weight(1f)) {
                pair.forEach { one ->
                  AsyncImage(heroArtwork(one, 540), null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop)
                }
              }
            }
          }
        else
          AsyncImage(art?.let { heroArtwork(it, 1200) }, card.title, Modifier.fillMaxSize().background(palette.tone), contentScale = ContentScale.Crop)
        motionVideo?.let { SilentVideoSurface(it, Modifier.fillMaxSize()) }
      }
      // Label, title, byline, summary and the Shuffle caption: on the hero's lower left, or under the cover sideways.
      val details: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
          Text(
            collectionLabel(card),
            color = if (album) Sun else page.muted,
            fontFamily = AppFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            letterSpacing = 1.2.sp,
          )
          if (editing)
            PlaylistTitleField(draftTitle, { draftTitle = it }, titleStyle, Modifier.padding(top = 6.dp).fillMaxWidth())
          else Text(
            shownTitle,
            Modifier.padding(top = 6.dp)
              .onGloballyPositioned {
                it.positionInRoot().let { p -> titleX = p.x; titleY = p.y }
                titleW = it.size.width
                titleH = it.size.height
              }
              // At rest the hero shows the title; once the page moves, its flying copy takes over.
              .graphicsLayer { alpha = if (set == 0f) 1f else 0f },
            style = titleStyle,
            color = page.text,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
          )
          val byline = remember(card.subtitle, mine, kept, albumArtist) { if (mine || kept) "" else collectionByline(card.subtitle).split(" · ").filterNot { it.equals("album", true) || it.equals("single", true) || it.equals("ep", true) || it.equals("playlist", true) || it.matches(yearOnly) }.joinToString(" · ").ifBlank { albumArtist.orEmpty() } }
          if (byline.isNotBlank())
            Text(
              byline,
              Modifier.padding(top = 6.dp),
              style = tileTitle.copy(fontSize = if (album) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold),
              // An album's artist takes the cover's own light; a playlist's owner stays quiet.
              color = if (album) lerp(palette.glow, page.text, .25f) else page.text,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          Text(
            if (tracks.isNotEmpty()) collectionSummary(tracks) else " ",
            Modifier.padding(top = 2.dp),
            style = tileSubtitle.copy(fontSize = 13.sp),
            color = page.muted,
          )
          // Shuffle reads as a caption under the details, as on artist pages.
          // Its room is kept while editing, so the details don't jump.
          Box(Modifier.offset(x = (-8).dp).padding(top = 6.dp).height(COLLECTION_CAPTION).graphicsLayer { alpha = if (editing) 0f else 1f }) {
            HeroCaptionAction(Icons.Rounded.Shuffle, "Shuffle", page.text, tracks.isNotEmpty() && !editing) { model.playShuffled(tracks, card.queueSource()) }
          }
        }
      }
      // Everything under the hero: the songs, the record's details, shelves.
      val rows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item("gap") { Spacer(Modifier.height(12.dp)) }
        // Every playlist can be searched, whatever its length.
        // Every playlist can be searched; on yours the same field finds songs to add.
        if (!editing && ((!album && tracks.size >= 2) || editable))
          item("find") { FindInList(query, if (editable) "Find or add songs" else "Find in playlist") { query = it; if (it.isBlank()) lookingFor = null } }
        // An import under way: one line and a Sun track filling as songs are found, then saved.
        importing?.let { progress -> item("importing") { ImportStatus(progress) } }
        when {
          editing -> {
            // The fetched rows once in; the page's songs (not yet movable) until then.
            val ready = editor != null
            val rows = if (ready) draft.toList() else tracks.map { com.sh1vvy.daylight.core.CollectionItem(it) }
            val keys = rows.mapIndexed { i, item -> editKey(item, i) }
            reorder.keys = keys
            items(rows.size, key = { keys[it] }, contentType = { "edit" }) { i ->
              val item = rows[i]
              val key = keys[i]
              EditablePlaylistRow(
                item,
                key,
                reorder,
                list,
                ready,
                onDragStart = { reorder.start(key, draft) },
                onMove = { step ->
                  val from = draft.indexOf(item)
                  val to = from + step
                  if (from < 0 || to !in draft.indices) false else { draft.add(to, draft.removeAt(from)); true }
                },
                onRemove = { draft.remove(item) },
                modifier = Modifier.padding(horizontal = 8.dp).animateItem(fadeInSpec = null, placementSpec = if (reduced || reorder.held == key) null else androidx.compose.animation.core.spring(.9f, 420f)),
              )
            }
            if (ready && draft.isEmpty())
              item("edit-empty") { Text("No songs left. Done saves it empty.", Modifier.fillMaxWidth().padding(32.dp), color = page.muted, textAlign = TextAlign.Center) }
          }
          shown.isNotEmpty() -> {
            if (editable && query.isNotBlank()) item("in-head", contentType = "heading") { SearchHeading("In this playlist", arrive().padding(top = 4.dp, bottom = 6.dp)) }
            itemsIndexed(shown, key = { i, t -> "$i:${t.key}" }, contentType = { _, _ -> "song" }) { index, track ->
              // Each row hears only its own turn coming up, not every step of the count.
              val ready by remember(index) { derivedStateOf { index < built } }
              if (!ready) {
                Spacer(Modifier.fillMaxWidth().height(if (album) 56.dp else 64.dp))
                return@itemsIndexed
              }
              val at = if (query.isBlank()) index else tracks.indexOf(track)
              val occurrence = occurrences.getOrElse(at) { 0 }
              val removal = DaylightModel.Removal(card.browseId ?: card.id, track.key, occurrence)
              // Yours to take songs out of: playlists you made, Liked songs and Downloads.
              val remove: (() -> Unit)? = if (editable || mine || kept) ({ model.removeFromCollection(card, track, occurrence) }) else null
              RemovableRow(removal in removals, track.title, { model.undoRemoval(removal) }) {
              SwipeSongRow(remove, { model.add(track) }) {
              NumberedRow(
                index,
                track,
                current = playback.current?.track?.key == track.key,
                playing = playback.playing,
                liked = track.key in likedKeys,
                reduced = reduced,
                stagger = !opened.done,
                showArt = !album,
                albumArtist = albumArtist,
                onPlay = { model.play(tracks, at, source = card.queueSource()) },
                menuId = "collection:${card.id}:$index:${track.key}",
                hideAlbum = album,
                onRemove = remove,
                // On Downloads, each song says what was saved, or how far it's got.
                detail = if (kept) downloads[track.key]?.let(::downloadDetail) else null,
              )
              }
              }
            }
          }
          // On your playlist a search with nothing here just goes on to songs to add.
          query.isNotBlank() && editable -> Unit
          query.isNotBlank() && tracks.isNotEmpty() ->
            item("no-match") { Text("No songs match “$query”.", Modifier.fillMaxWidth().padding(32.dp), color = page.muted, textAlign = TextAlign.Center) }
          loading -> items(6) { RowSkeleton() }
          failed ->
            item("failed") {
              Row(Modifier.padding(horizontal = Space.page, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Couldn't load this. Check your connection.", Modifier.weight(1f), color = page.muted)
                val press = rememberPress()
                TextButton({ card.browseId?.let(model::openCollection) }, Modifier.pressGate(press), interactionSource = press) { Text("Retry", color = page.text) }
              }
            }
          // An import fills the page as it goes; its status line says what's happening.
          importing != null -> Unit
          else ->
            item("empty") {
              Text(
                if (mine) "Tap the heart on a song to keep it here." else if (kept) "Nothing downloaded yet." else if (editable) "Find songs above, or add a suggestion below." else "Nothing to play here yet.",
                Modifier.fillMaxWidth().padding(32.dp),
                color = page.muted,
                textAlign = TextAlign.Center,
              )
            }
        }
        if (album && tracks.isNotEmpty() && query.isBlank() && !editing)
          // The record's details close the page, quietly, the way a sleeve's back does.
          item("footer", contentType = "footer") {
            val year = Regex("(19|20)\\d\\d").find(card.subtitle)?.value
            Text(
              listOfNotNull(year, collectionSummary(tracks).replace(" · ", ", ")).joinToString(" · "),
              Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 18.dp),
              style = tileSubtitle.copy(fontSize = 13.sp),
              color = page.muted,
            )
          }
        // On your playlists, a search reaches the whole catalogue: songs to add, under what's already here.
        if (editable && !editing && query.isNotBlank()) {
          item("add-head", contentType = "heading") { SearchHeading("Add songs", arrive().padding(top = if (shown.isEmpty()) 4.dp else 24.dp, bottom = 6.dp)) }
          if (finding && found.isEmpty()) items(3, key = { "add-skeleton:$it" }) { RowSkeleton() }
          items(found, key = { "add:${it.key}" }, contentType = { "addable" }) { track ->
            AddableSongRow(track, track.key in likedKeys, "add:${card.id}:${track.key}", { model.play(listOf(track), 0) }, {
              model.addToShownPlaylist(card, track)
              lookingFor?.let { missing ->
                model.dropLeftover(card, missing)
                lookingFor = null
                query = ""
              }
            }, { model.add(track) }, arrive())
          }
        }
        // What an import couldn't find: each one starts a search for itself.
        if (editable && !editing && query.isBlank() && importing == null && leftovers.isNotEmpty()) {
          item("missing-head", contentType = "heading") {
            SearchHeading("Not found", Modifier.padding(top = 30.dp, bottom = 6.dp), action = "Clear", onAction = { model.clearLeftovers(card) })
          }
          items(leftovers, key = { "missing:${it.title}:${it.artist}" }, contentType = { "missing" }) { missing ->
            MissingSongRow(missing, Modifier.animateItem(), onLetGo = { model.dropLeftover(card, missing) }) {
              lookingFor = missing
              query = "${missing.title} ${com.sh1vvy.daylight.core.TrackMatch.credits(missing.artist).firstOrNull().orEmpty()}".trim()
            }
          }
        }
        // Then songs that would fit it: YouTube Music's suggestions, or a radio of one of its songs.
        if (editable && !editing && query.isBlank() && suggested != null && (suggested.tracks.isNotEmpty() || suggested.loading)) {
          item("suggest-head", contentType = "heading") {
            SearchHeading(
              "Suggested",
              Modifier.padding(top = 30.dp, bottom = 6.dp),
              action = if (suggested.refresh != null) "Refresh" else null,
              onAction = { if (!suggested.loading) model.suggestFor(card, tracks, next = true) },
            )
          }
          if (suggested.tracks.isEmpty()) items(4, key = { "suggest-skeleton:$it" }) { RowSkeleton() }
          items(suggested.tracks, key = { "suggest:${it.key}" }, contentType = { "addable" }) { track ->
            AddableSongRow(track, track.key in likedKeys, "suggest:${card.id}:${track.key}", { model.play(listOf(track), 0) }, { model.addToShownPlaylist(card, track) }, { model.add(track) }, arrive())
          }
        }
        // After the songs: more by the album's artist, records like it, and a playlist's featured artists.
        if (more.id == card.browseId && query.isBlank() && !editing) {
          more.moreBy?.let { section -> item("more-by") { CollectionShelf(section, onCard, layout.inset) } }
          more.similar?.let { section -> item("similar") { CollectionShelf(section, onCard, layout.inset) } }
          if (more.featured.isNotEmpty()) item("featured") { FeaturedArtists(more.featured, model, onCard, layout.inset) }
        }
        // A short list with nothing after it still scrolls just far enough for the title and play
        // button to settle in the bar.
        val extras = more.id == card.browseId && (more.moreBy != null || more.similar != null || more.featured.isNotEmpty())
        if (tracks.size in 1..9 && !extras) item("room") { Spacer(Modifier.fillParentMaxHeight(.22f)) }
      }
      val menu: @Composable () -> Unit = {
        CollectionPageMenu(
          pageMenu,
          menuPage,
          list,
          reduced,
          onClose = { pageMenu = false },
          widest = if (editable && menuPage == PageMenuPage.MAIN) 760.dp else MenuMax,
        ) {
          when (it) {
            PageMenuPage.MAIN -> {
              val context = androidx.compose.ui.platform.LocalContext.current
              // Shuffle isn't here: it's the hero's own caption. Lead with sharing and keeping the
              // list, then (your own playlists) its editing as quieter chips; on a tablet the two
              // groups sit side by side under their names.
              val lead: @Composable RowScope.() -> Unit = {
                // Your playlists and others' share as Daylight links (a snapshot of the songs);
                // albums as their YouTube Music link. Liked songs and Downloads aren't shared.
                if (!mine && !kept)
                  PageTile("Share", Icons.Rounded.Share, album || tracks.isNotEmpty(), Modifier.weight(1f)) {
                    pageMenu = false
                    val shown = card.copy(title = shownTitle)
                    if (album) shareCollection(context, shown)
                    else shareScope.launch { model.playlistLink(shown, tracks)?.let { sharePlaylistLink(context, shownTitle, it) } }
                  }
                if (!kept) {
                  val (label, icon, whole) = collectionDownloadTile(tracks, downloads)
                  PageTile(label, icon, tracks.isNotEmpty() && !whole, Modifier.weight(1f)) {
                    pageMenu = false
                    model.download(tracks)
                  }
                }
                PageTile("Queue all", Icons.AutoMirrored.Rounded.QueueMusic, tracks.isNotEmpty(), Modifier.weight(1f)) {
                  pageMenu = false
                  tracks.forEach(model::add)
                }
              }
              val owner: @Composable () -> Unit = {
                PageChip("Edit", Icons.Rounded.Edit) {
                  pageMenu = false
                  startEditing()
                }
                PageChip("Cover", Icons.Rounded.Image) { menuPage = PageMenuPage.COVER }
                PageChip("Delete", Icons.Rounded.DeleteOutline, quiet = true) { menuPage = PageMenuPage.DELETE }
              }
              if (room.roomy && editable)
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                  Column(Modifier.weight(1f)) {
                    MenuGroupName("Listen and share")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = lead)
                  }
                  Column(Modifier.weight(1f)) {
                    MenuGroupName("Your playlist")
                    PageChips { owner() }
                  }
                }
              else
                Column {
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = lead)
                  if (editable) PageChips(Modifier.padding(top = 8.dp)) { owner() }
                }
            }
            PageMenuPage.COVER ->
              Column {
                Text("Cover", style = tileTitle.copy(fontSize = 22.sp), color = page.text)
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  PageTile("Choose photo", Icons.Rounded.Image, modifier = Modifier.weight(1f)) {
                    pageMenu = false
                    pickCover.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                  }
                  PageTile("Original", Icons.Rounded.Restore, customCover != null, Modifier.weight(1f)) {
                    pageMenu = false
                    model.resetCover(card)
                  }
                }
              }
            PageMenuPage.DELETE ->
              Column {
                Text("Delete “$shownTitle”?", style = tileTitle.copy(fontSize = 22.sp), color = page.text)
                Text("Also deleted from YouTube Music. Can't be undone.", Modifier.padding(top = 6.dp, bottom = 16.dp), style = tileSubtitle.copy(fontSize = 14.sp), color = page.muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  PageTile("Keep", Icons.Rounded.Close, modifier = Modifier.weight(1f)) { menuPage = PageMenuPage.MAIN }
                  PageTile("Delete", Icons.Rounded.DeleteOutline, modifier = Modifier.weight(1f), strong = true) {
                    pageMenu = false
                    model.deletePlaylist(card, onBack)
                  }
                }
              }
          }
        }
      }
      if (twoPane)
        Row(Modifier.fillMaxSize()) {
          // Sideways: the whole cover, never cropped, and under it the details and the play button.
          // This pane stays put; only the rows beside it scroll.
          Column(Modifier.padding(start = layout.edge, top = statusTop + PANE_COVER_TOP).width(paneSide)) {
            // The cover whole, as an object on the page (its own light around it), growing from
            // the tile as the page opens.
            Box(
              Modifier.size(paneSide)
                .glow(palette.glow, alpha = .35f, spread = .7f)
                .paneHero()
                .clip(DaylightShape.pane(paneSide)),
              content = cover,
            )
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.Bottom) {
              details(Modifier.weight(1f).padding(end = 16.dp, bottom = 6.dp))
              if (!editing) CollectionPlayDisc(album, tracks.isNotEmpty(), PANE_PLAY) { model.play(tracks, 0, source = card.queueSource()) }
            }
          }
          // The rows start a gutter from the cover and run to the page's margin.
          Box(Modifier.weight(1f).fillMaxHeight().padding(start = PANE_GUTTER)) {
            val barTop = statusTop + 64.dp
            val end = (layout.edge - Space.page).coerceAtLeast(0.dp)
            LazyColumn(Modifier.fillMaxSize().testTag("collection-page"), list, userScrollEnabled = !pageMenu, flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(end = end, top = barTop, bottom = dockPadding())) {
              rows()
            }
            // The rows fade out under the bar rather than meeting it at an edge.
            Box(Modifier.fillMaxWidth().height(barTop).background(Brush.verticalGradient(0f to page.background, .55f to page.background, 1f to page.background.copy(alpha = 0f))))
            Box(Modifier.fillMaxSize().padding(end = end)) { menu() }
          }
        }
      else {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(stretchConnection).then(if (frosted) Modifier.hazeSource(haze) else Modifier).testTag("collection-page"), list, userScrollEnabled = !pageMenu, flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = layout.inset, end = layout.inset, bottom = dockPadding())) {
          item("hero") {
            BoxWithConstraints(Modifier.spanList(layout.inset).fillMaxWidth().onSizeChanged { heroPx = it.height.coerceAtLeast(1) }.stretchedBy { stretch.value }) {
              // Upright on a tablet the hero stays within ~55% of the screen: the square cover is
              // centred in a band of the page's colour rather than scaled past that.
              val side = minOf(maxWidth, layout.heroMax)
              val narrowed = side < maxWidth
              // Clipped below (the drifting art never spills onto the rows) but open above, where a
              // pull makes room for it to grow.
              Box((if (narrowed) Modifier.fillMaxWidth().height(side) else Modifier.size(side)).drawWithContent { clipRect(top = -size.height * 2) { this@drawWithContent.drawContent() } }) {
                val artBox = if (narrowed) Modifier.align(Alignment.TopCenter).size(side) else Modifier.fillMaxSize()
                // The art drifts at half the scroll speed and dims as the page moves up; pulled
                // down, it scales up from its lower edge to fill the room above.
                Box(
                  artBox
                    .then(if (narrowed) Modifier.paneHero() else Modifier.cardHero())
                    .graphicsLayer {
                      val k = 1f + stretch.value / size.height
                      scaleX = k
                      scaleY = k
                      transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 1f)
                    }
                    .graphicsLayer {
                      val scrolled = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else size.height
                      translationY = scrolled * .5f
                      alpha = 1f - .45f * (scrolled / size.height).coerceIn(0f, 1f)
                    },
                  content = cover,
                )
                // The art fades into the page over its lower part. The fade stays put while the art
                // drifts (so no edge shows where the hero ends) and grows with it when pulled.
                Box(
                  artBox
                    .then(if (narrowed) Modifier.paneHero(fade = true) else Modifier.cardHero(fade = true))
                    .graphicsLayer {
                      val k = 1f + stretch.value / size.height
                      scaleX = k
                      scaleY = k
                      transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 1f)
                    }
                    .background(
                      Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = .25f),
                        .16f to Color.Transparent,
                        .4f to page.background.copy(alpha = 0f),
                        .78f to page.background.copy(alpha = .78f),
                        1f to page.background,
                      )
                    )
                    // A centred cover feathers into the band at its sides too: no edge where it ends.
                    .then(if (narrowed) Modifier.background(Brush.horizontalGradient(0f to page.background, .08f to page.background.copy(alpha = 0f), .92f to page.background.copy(alpha = 0f), 1f to page.background)) else Modifier)
                )
                // The details on the left, clear of the play button that rests at the right.
                details(
                  Modifier.align(Alignment.BottomStart)
                    .padding(start = layout.edge, end = layout.edge + COLLECTION_PLAY + 16.dp, bottom = 6.dp)
                    .graphicsLayer { alpha = (1f - set * 1.8f).coerceIn(0f, 1f) }
                )
              }
            }
          }
          rows()
        }
        if (layout.inset > 0.dp) Box(Modifier.fillMaxSize().padding(horizontal = layout.inset)) { menu() } else menu()
      }
      CollectionBar(
        haze.takeIf { frosted },
        { set },
        onBack,
        menuGlyph = if (!pageMenu) 0 else if (menuPage != PageMenuPage.MAIN) 2 else 1,
        onMenu = {
          songMenus?.openRow = null
          if (pageMenu && menuPage != PageMenuPage.MAIN) menuPage = PageMenuPage.MAIN else pageMenu = !pageMenu
        },
        editing = editing,
        onDone = ::finishEditing,
      )
      // Read where they're used: the hero's title moves every scroll frame, and reading its place
      // here would recompose the whole page each frame.
      if (!twoPane) FlowingCollectionTitle(shownTitle, titleStyle, { androidx.compose.ui.geometry.Offset(titleX, titleY) }, { androidx.compose.ui.unit.IntSize(titleW, titleH) }, { set })
      if (!editing && !twoPane) FlowingCollectionPlay(album, tracks.isNotEmpty(), { heroPx }, list, { set }, layout.edge) { model.play(tracks, 0, source = card.queueSource()) }
    }
  }
}

private val collectionTitleStyle = DaylightText.artistName.copy(fontSize = 40.sp, lineHeight = 38.sp, letterSpacing = (-.8).sp)

/**
 * Back and ••• on translucent circles over the art; once scrolled, a frosted bar in the page's
 * colour (the same as artist pages), into which the title and the play button travel.
 */
@Composable
private fun CollectionBar(
  haze: dev.chrisbanes.haze.HazeState?,
  set: () -> Float,
  onBack: () -> Unit,
  menuGlyph: Int,
  onMenu: () -> Unit,
  editing: Boolean = false,
  onDone: () -> Unit = {},
) {
  val c = LocalDaylightColors.current
  Box(Modifier.fillMaxWidth()) {
    // Exactly the artist page's bar: the same frost, reaching below the bar and thinning to
    // nothing, fading in with the scroll.
    Box(
      Modifier.fillMaxWidth()
        .windowInsetsTopHeight(WindowInsets.statusBars.add(WindowInsets(top = 60.dp + 36.dp)))
        .graphicsLayer { alpha = set() }
        .then(if (haze == null) Modifier else Modifier.hazeEffect(haze) {
          blurRadius = 24.dp
          tints = listOf(dev.chrisbanes.haze.HazeTint(c.background.copy(alpha = .6f)))
          noiseFactor = 0f
          mask = Brush.verticalGradient(0f to Color.Black, .62f to Color.Black, 1f to Color.Transparent)
        })
    )
    Row(Modifier.statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      BarCircle(Icons.AutoMirrored.Rounded.ArrowBack, "Back", set, onBack)
      // The title flies into this space (see FlowingCollectionTitle), and the play button beside it.
      Spacer(Modifier.weight(1f))
      Spacer(Modifier.width(48.dp))
      if (editing)
        Box(
          Modifier.heightIn(min = 48.dp).background(c.text, DaylightShape.Capsule).pressable(onClickLabel = "Done editing", onClick = onDone).padding(horizontal = 20.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text("Done", color = c.background, style = tileTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
        }
      else
      // ••• becomes × while the menu has the page, and ← on one of its inner pages.
      BarCircle(
        when (menuGlyph) {
          2 -> Icons.AutoMirrored.Rounded.ArrowBack
          1 -> Icons.Rounded.Close
          else -> Icons.Rounded.MoreHoriz
        },
        if (menuGlyph == 0) "More" else "Close menu",
        set,
        onMenu,
      )
    }
  }
}

/**
 * The title, travelling from its place on the hero into the bar a line at a time, as artist names
 * do: the lines it stacks in on the hero rise one after another and set side by side at the bar's
 * size, the first leading. A title too long for the bar fades out before the play button. Drawn
 * from measured lines; only the drawing moves.
 */
@Composable
private fun FlowingCollectionTitle(title: String, titleStyle: androidx.compose.ui.text.TextStyle, at: () -> androidx.compose.ui.geometry.Offset, size: () -> androidx.compose.ui.unit.IntSize, set: () -> Float) {
  val c = LocalDaylightColors.current
  val density = LocalDensity.current
  val statusTop = WindowInsets.statusBars.getTop(density)
  val screen = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp
  val restWidth = size().width
  if (restWidth <= 0) return
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val style = titleStyle.copy(color = c.text)
  // The block as the hero sets it, then each of its lines on its own, placed on the block's baselines.
  val lines =
    remember(title, style, restWidth) {
      val block = measurer.measure(title, style, TextOverflow.Ellipsis, maxLines = 3, constraints = androidx.compose.ui.unit.Constraints(maxWidth = restWidth))
      val space = measurer.measure("a a", style).size.width - measurer.measure("aa", style).size.width
      var barX = 0f
      (0 until block.lineCount).map { i ->
        val text = title.substring(block.getLineStart(i), block.getLineEnd(i, visibleEnd = true)).trim() + if (block.isLineEllipsized(i)) "…" else ""
        val line = measurer.measure(text, style, maxLines = 1, softWrap = false)
        val placed = TitleLine(line, block.getLineLeft(i), block.getLineBaseline(i) - line.firstBaseline, barX)
        barX += line.size.width + space
        placed
      }
    }
  Box(
    Modifier.fillMaxSize()
      .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
      .drawBehind {
        val raw = set()
        if (raw == 0f || lines.isEmpty()) return@drawBehind
        val start = at()
        val k = minOf(22f / titleStyle.fontSize.value, 26.dp.toPx() / lines[0].layout.size.height)
        // Each line starts a little after the one above it; all have landed by 80% of the way.
        val lag = .12f
        val span = .8f - lag * (lines.size - 1)
        val barLeft = 60.dp.toPx()
        lines.forEachIndexed { i, line ->
          val t = ((raw - i * lag) / span).coerceIn(0f, 1f)
          val p = t * t * (3f - 2f * t)
          val restX = start.x + line.left
          val restY = start.y + line.top
          val barX = barLeft + line.barX * k
          val barY = statusTop + 4.dp.toPx() + (48.dp.toPx() - line.layout.size.height * k) / 2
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
        // Past the room before the play button, the title fades out rather than running under it.
        val end = (screen - 112.dp).toPx()
        val wide = this.size.width
        drawRect(
          Brush.horizontalGradient(0f to Color.Black, (end - 28.dp.toPx()) / wide to Color.Black, end / wide to Color.Transparent),
          blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
      }
  )
}

/** One line of the travelling title: where it sits in the hero's block, and where it starts in the bar (at full size). */
private class TitleLine(val layout: androidx.compose.ui.text.TextLayoutResult, val left: Float, val top: Float, val barX: Float)

/** A row of records after the songs: "More by …", "Similar albums for you". */
@Composable
private fun CollectionShelf(section: com.sh1vvy.daylight.core.HomeSection, onCard: (CatalogCard) -> Unit, inset: androidx.compose.ui.unit.Dp = 0.dp) {
  val c = LocalDaylightColors.current
  val arrival = rememberShelfArrival("shelf:${section.id}")
  // On a tablet the shelf still scrolls to the list's edges, its first record level with the rows.
  Column(Modifier.spanList(inset).padding(top = 40.dp).watchArrival(arrival), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Text(section.title, Modifier.padding(horizontal = Space.page + inset), style = tileTitle.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold), color = c.text)
    androidx.compose.foundation.lazy.LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = Space.page + inset), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      itemsIndexed(section.cards, key = { _, it -> it.id }) { index, item ->
        Box(Modifier.arriving(arrival, index)) {
          ShapedTile(item.title, collectionByline(item.subtitle), item.artwork, DaylightShape.pane(148.dp), 148.dp, morphKey = morphKeyOf(item)) { onCard(item) }
        }
      }
    }
  }
}

/** A playlist's featured artists, most featured first, as Suns. */
@Composable
private fun FeaturedArtists(artists: List<CatalogCard>, model: DaylightModel, onCard: (CatalogCard) -> Unit, inset: androidx.compose.ui.unit.Dp = 0.dp) {
  val c = LocalDaylightColors.current
  val arrival = rememberShelfArrival("featured")
  Column(Modifier.spanList(inset).padding(top = 40.dp).watchArrival(arrival), verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Text("Featured artists", Modifier.padding(horizontal = Space.page + inset), style = tileTitle.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold), color = c.text)
    androidx.compose.foundation.lazy.LazyRow(flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(horizontal = Space.page + inset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      itemsIndexed(artists, key = { _, it -> it.id }) { index, artist ->
        val portrait by produceState(artist.artwork, artist.id, artist.artwork) { if (value == null) value = artist.browseId?.let { model.artistPortrait(it) } }
        LaunchedEffect(artist.id) { model.warmArtist(artist.title) }
        Box(Modifier.arriving(arrival, index)) {
          ShapedTile(artist.title, artist.subtitle, portrait, DaylightShape.Sun, 112.dp, centred = true, morphKey = morphKeyOf(artist)) { onCard(artist.copy(artwork = portrait)) }
        }
      }
    }
  }
}

@Composable
private fun BarCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, set: () -> Float, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(Modifier.size(48.dp).pressable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
    // Over the art the circle keeps the glyph readable; it dissolves once the bar has colour.
    Box(Modifier.size(40.dp).drawBehind { drawCircle(Color.Black.copy(alpha = .3f * (1f - set()))) })
    SwapGlyph(icon, label, lerp(Color.White, c.text, set()))
  }
}

/** The round play button: at rest at the hero's lower right, level with the details; on scroll it travels into the bar. */
private val COLLECTION_PLAY = 64.dp

/** Sideways on a tablet: the cover's distance below the status bar (the bar's row), the room kept under it for the details, the play button there, and the gap to the rows. */
private val PANE_COVER_TOP = 64.dp
private val PANE_COVER_DETAILS = 240.dp
private val PANE_PLAY = 76.dp
private val PANE_GUTTER = 40.dp
private val COLLECTION_CAPTION = 40.dp

/**
 * The play button moves, it doesn't fade: from the hero's lower right it travels and shrinks into
 * its slot in the bar (beside •••) as the title sets, the same way the artist page's does. An
 * album's is Sun; a playlist's, being yours, is in the page's ink.
 */
@Composable
private fun FlowingCollectionPlay(
  album: Boolean,
  enabled: Boolean,
  heroPx: () -> Int,
  list: androidx.compose.foundation.lazy.LazyListState,
  set: () -> Float,
  /** How far in from the screen's side it rests: [Space.page] on a phone, the held column's edge on a tablet. */
  edge: androidx.compose.ui.unit.Dp,
  onPlay: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val density = androidx.compose.ui.platform.LocalDensity.current
  val statusTop = WindowInsets.statusBars.getTop(density)
  val fill = if (album) Sun else c.text
  val glyph = if (album) OnSun else c.background
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val screen = maxWidth
    Box(
      Modifier.graphicsLayer {
          val hero = heroPx()
          val scrolled = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else hero.toFloat()
          val raw = set()
          val p = raw * raw * (3f - 2f * raw)
          val size = COLLECTION_PLAY.toPx()
          val k = 38.dp.toPx() / size
          val restLeft = (screen - edge - COLLECTION_PLAY).toPx()
          // Level with the details: its bottom on the caption line's centre.
          val restTop = hero - (6.dp + COLLECTION_CAPTION / 2 + COLLECTION_PLAY / 2 + 6.dp).toPx() - scrolled
          // In the bar it takes the slot just left of •••.
          val barCenterX = (screen - 8.dp - 48.dp - 24.dp).toPx()
          val barCenterY = statusTop + 28.dp.toPx()
          translationX = restLeft + (barCenterX - size * k / 2 - restLeft) * p
          translationY = restTop + (barCenterY - size * k / 2 - restTop) * p
          val scale = 1f + (k - 1f) * p
          scaleX = scale
          scaleY = scale
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
        }
        .size(COLLECTION_PLAY)
        .glow(fill, alpha = if (album) .5f else 0f, spread = .9f)
        .background(fill, DaylightShape.Sun)
        .pressable(enabled = enabled, onClickLabel = "Play", onClick = onPlay)
        .testTag("collection-play"),
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Rounded.PlayArrow, null, Modifier.size(32.dp), tint = glyph)
    }
  }
}

/** The play button at rest beside the details, where the hero doesn't scroll (a tablet held sideways). */
@Composable
private fun CollectionPlayDisc(album: Boolean, enabled: Boolean, size: androidx.compose.ui.unit.Dp = COLLECTION_PLAY, onPlay: () -> Unit) {
  val c = LocalDaylightColors.current
  val fill = if (album) Sun else c.text
  Box(
    Modifier.size(size)
      .glow(fill, alpha = if (album) .5f else 0f, spread = .9f)
      .background(fill, DaylightShape.Sun)
      .pressable(enabled = enabled, onClickLabel = "Play", onClick = onPlay)
      .testTag("collection-play"),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(size / 2), tint = if (album) OnSun else c.background)
  }
}

@Composable
private fun OutlinedCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  Box(
    modifier.size(48.dp)
      .background(c.background, DaylightShape.Sun)
      .border(1.dp, c.text.copy(alpha = .3f), DaylightShape.Sun)
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(icon, label, Modifier.size(22.dp), tint = c.text)
  }
}

/**
 * "Find in playlist": no box, just a search glyph and the words on a hairline in the page's own
 * colours, filtering the rows in place; a small cross clears it.
 */
@Composable
private fun FindInList(query: String, hint: String, onQuery: (String) -> Unit) {
  val c = LocalDaylightColors.current
  Column(Modifier.padding(horizontal = Space.page).padding(top = 4.dp, bottom = 10.dp)) {
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = c.muted)
      Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
        val voice = SearchVoice.copy(fontSize = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = (-.2).sp)
        if (query.isEmpty()) Text(hint, style = voice, color = c.muted)
        // A text field is costly to build, so while the page is still opening only its hint shows.
        if (query.isNotEmpty() || com.sh1vvy.daylight.next.design.rememberPageSettled())
        androidx.compose.foundation.text.BasicTextField(
          query,
          onQuery,
          Modifier.fillMaxWidth().testTag("find-in-playlist"),
          singleLine = true,
          textStyle = voice.copy(color = c.text),
          // Search's Sun caret; names aren't words, so nothing autocorrects them.
          cursorBrush = androidx.compose.ui.graphics.SolidColor(c.sunText),
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        )
      }
      if (query.isNotEmpty())
        Box(Modifier.size(40.dp).pressable(onClickLabel = "Clear") { onQuery("") }, contentAlignment = Alignment.Center) {
          Icon(Icons.Rounded.Close, "Clear", Modifier.size(18.dp), tint = c.muted)
        }
    }
    // Search's hairline, feathered at both ends.
    Box(Modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(listOf(c.text.copy(alpha = 0f), c.text.copy(alpha = .16f), c.text.copy(alpha = 0f)))))
  }
}

/**
 * A hero's large copy of [url], held by whatever copy a tile already decoded until it's in, so the
 * cover that grows out of the tile is the tile's picture from the first frame, never an empty box.
 * Its size is fixed, so the copy in memory is drawn on the first frame rather than after layout.
 */
@Composable
internal fun heroArtwork(url: String, px: Int): coil3.request.ImageRequest {
  val context = androidx.compose.ui.platform.LocalContext.current
  return remember(url, px) {
    coil3.request.ImageRequest.Builder(context).data(artworkAt(url, px)).size(px, px).placeholderMemoryCacheKey(cachedArtworkKey(context, url)).build()
  }
}

/** Whether a page's opening stagger is over; plain, so flipping it recomposes nothing. */
private class Opened {
  var done = false

  companion object {
    val Saver = androidx.compose.runtime.saveable.Saver<Opened, Boolean>({ it.done }, { done -> Opened().also { it.done = done } })
  }
}

/** A numbered song row; the playing one shows moving bars in place of its number. */
@Composable
private fun NumberedRow(
  index: Int,
  track: Track,
  current: Boolean,
  playing: Boolean,
  liked: Boolean,
  reduced: Boolean,
  stagger: Boolean = true,
  showArt: Boolean = false,
  albumArtist: String? = null,
  onPlay: () -> Unit,
  menuId: String,
  hideAlbum: Boolean = false,
  onRemove: (() -> Unit)? = null,
  detail: String? = null,
) {
  val c = LocalDaylightColors.current
  // A tablet's rows are a size up (a track list stays one column, as albums read down).
  val scale = com.sh1vvy.daylight.next.design.room.rowScale
  val art = 48.dp * scale
  // The first rows arrive in a short stagger (24 ms apart, at most six); later rows don't wait.
  // Only those rows carry the animation: a fling composes many rows a frame, and each one's
  // Animatable and effect would cost it time for nothing.
  val staggers = remember { stagger && !reduced && index < Motion.StaggerMaxRows }
  val shown =
    if (staggers)
      remember { Animatable(if (reduced || index >= Motion.StaggerMaxRows) 1f else 0f) }.also { shown ->
        LaunchedEffect(Unit) {
          if (shown.value < 1f) {
            delay(Motion.staggerDelay(index).toLong())
            shown.animateTo(1f, Motion.settle())
          }
        }
      }
    else null
  val arrived by remember(shown) { derivedStateOf { shown == null || shown.value > .5f } }
  Column(
    Modifier.fillMaxWidth()
      // Each row keeps its own layer, so scrolling moves it rather than redrawing it.
      .graphicsLayer {
        if (shown != null) {
          alpha = shown.value
          translationY = (1f - shown.value) * 24.dp.toPx()
        }
      }
  ) {
  Row(
    Modifier.fillMaxWidth()
      // A row still arriving (under half way in) isn't there to tap yet.
      .pressable(enabled = arrived, onClickLabel = "Play ${track.title}", onLongClickLabel = "More for ${track.title}", onLongClick = rememberSongMenuOpener(menuId), onClick = onPlay)
      .padding(start = Space.page, end = 8.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (showArt)
      Box(Modifier.padding(end = 14.dp * scale).size(art), contentAlignment = Alignment.Center) {
        val px = artworkRequestPx(with(androidx.compose.ui.platform.LocalDensity.current) { art.roundToPx() })
        AsyncImage(track.artwork?.let { rememberArtwork(artworkAt(it, px)!!, px) }, null, Modifier.fillMaxSize().clip(DaylightShape.pane(art)).background(c.surface), contentScale = ContentScale.Crop)
        if (current) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f), DaylightShape.pane(art)), contentAlignment = Alignment.Center) { PlayingBars(playing && !reduced) }
      }
    else
      Box(Modifier.width(36.dp * scale), contentAlignment = Alignment.CenterStart) {
        if (current) PlayingBars(playing && !reduced)
        else Text("${index + 1}", style = rowNumber.scaled(scale), color = c.muted)
      }
    Column(Modifier.weight(1f)) {
      Text(
        track.title,
        style = rowTitle.scaled(scale),
        color = if (current) Sun else c.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      // On an album the artist is already above; a row names someone only when it differs
      // (a feature). Album rows never say "Video": they're the record's own songs.
      val credit =
        when {
          albumArtist != null -> track.artist.takeUnless { it.equals(albumArtist, true) }
          track.isMusicVideo -> "Video · ${track.artist}"
          else -> track.artist
        }
      val line = listOfNotNull(credit, detail).joinToString(" · ").ifEmpty { null }
      if (line != null)
        Text(line, style = rowSubtitle.scaled(scale), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (track.durationMs > 0)
      Text(
        trackLength(track.durationMs),
        Modifier.padding(start = 12.dp),
        style = rowLength.scaled(scale),
        color = c.muted,
      )
    // ••• unfolds the row's own menu under it; × folds it back.
    SongMenuButton(menuId, track.title)
  }
  SongMenu(menuId, track, liked, hideAlbum, onRemove)
  }
}

private val rowTitle get() = tileTitle.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium)
private val rowSubtitle get() = tileSubtitle.copy(fontSize = 13.sp)
private val rowLength get() = tileSubtitle.copy(fontSize = 13.sp, fontFeatureSettings = "tnum")
private val rowNumber get() = tileTitle.copy(fontSize = 15.sp)

/** A row's type at [scale] (1 on a phone: the same style back). */
private fun androidx.compose.ui.text.TextStyle.scaled(scale: Float) = if (scale == 1f) this else copy(fontSize = fontSize * scale)

/** "3:07": a song's length, without String.format (slow, and run for every row a fling brings in). */
internal fun trackLength(ms: Long): String {
  val seconds = (ms / 1000 % 60).toInt()
  return "${ms / 60_000}:${if (seconds < 10) "0" else ""}$seconds"
}

@Composable
private fun PlayingBars(moving: Boolean) {
  val transition = rememberInfiniteTransition(label = "playing-bars")
  Row(Modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
    listOf(0, 180, 90).forEach { offset ->
      val h =
        if (moving)
          transition.animateFloat(.3f, 1f, infiniteRepeatable(tween(520, delayMillis = offset, easing = LinearEasing), RepeatMode.Reverse), label = "bar")
        else remember { mutableFloatStateOf(.5f) }
      // The height is read while drawing, so the bars move without recomposing or re-laying out the row.
      Box(
        Modifier.width(3.dp).fillMaxHeight().drawBehind {
          val bar = size.height * h.value
          drawRoundRect(Sun, androidx.compose.ui.geometry.Offset(0f, size.height - bar), androidx.compose.ui.geometry.Size(size.width, bar), androidx.compose.ui.geometry.CornerRadius(size.width / 2))
        }
      )
    }
  }
}

@Composable
private fun RowSkeleton() {
  val c = LocalDaylightColors.current
  Row(Modifier.padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(18.dp, 14.dp).background(c.surface, DaylightShape.Capsule))
    Spacer(Modifier.width(18.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Box(Modifier.size(180.dp, 14.dp).background(c.surface, DaylightShape.Capsule))
      Box(Modifier.size(110.dp, 12.dp).background(c.surface, DaylightShape.Capsule))
    }
  }
}

private val bylineSplit = Regex("\\s*[•·]\\s*")
private val yearOnly = Regex("(19|20)\\d\\d")
private val kindOrYear = Regex("(?i)album|single|ep|(19|20)\\d\\d")

/**
 * The page's Download tile: "Download" until it starts, how far the page's songs have got while
 * they save, and "Saved" (with [Triple.third] true) once every one is on the phone.
 */
internal fun collectionDownloadTile(
  tracks: List<Track>,
  downloads: Map<String, com.sh1vvy.daylight.next.playback.SongDownload>,
): Triple<String, androidx.compose.ui.graphics.vector.ImageVector, Boolean> {
  val mine = tracks.mapNotNull { downloads[it.key] }
  val done = mine.count { it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.DONE }
  if (tracks.isNotEmpty() && done == tracks.size) return Triple("Saved", Icons.Rounded.DownloadDone, true)
  val moving = mine.filter { it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.QUEUED || it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.DOWNLOADING }
  if (moving.isEmpty()) return Triple("Download", Icons.Rounded.Download, false)
  val share = (done + moving.sumOf { it.progress.coerceAtLeast(0f).toDouble() }) / tracks.size
  return Triple("${(share * 100).toInt()}%", Icons.Rounded.Downloading, false)
}

/** A download in a few words: its format once saved ("FLAC · 24-bit/96 kHz"), or where it's got to. */
internal fun downloadDetail(download: com.sh1vvy.daylight.next.playback.SongDownload): String? =
  when (download.state) {
    com.sh1vvy.daylight.next.playback.SongDownload.State.DONE -> download.format
    com.sh1vvy.daylight.next.playback.SongDownload.State.DOWNLOADING ->
      if (download.progress < 0) "Saving" else "Saving ${(download.progress * 100).toInt()}%"
    com.sh1vvy.daylight.next.playback.SongDownload.State.QUEUED -> "Waiting"
    com.sh1vvy.daylight.next.playback.SongDownload.State.FAILED -> "Didn't download"
  }
