// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.SongLinks
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.design.*

/**
 * One of a page menu's actions, in the player menu's tile language but lit by the page: a solid
 * tile on the page's raised surface. Dim while it has nowhere to go.
 */
@Composable
internal fun PageTile(label: String, icon: ImageVector, enabled: Boolean = true, modifier: Modifier = Modifier, strong: Boolean = false, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Column(
    modifier
      .height(72.dp)
      .background(if (strong) Sun else c.surfaceHigh, RoundedCornerShape(20.dp))
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .graphicsLayer { alpha = if (enabled) 1f else .4f },
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    val ink = if (strong) Color(0xFF2A1708) else c.text
    Icon(icon, null, Modifier.size(24.dp), tint = ink)
    Spacer(Modifier.height(6.dp))
    Text(label, color = ink, style = tileTitle.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/**
 * A menu's quieter action, under its lead tiles: a capsule with glyph and word. [quiet] ones (Remove,
 * Delete) step back to a fainter fill and the muted ink, so they never read as the thing to press.
 */
@Composable
internal fun PageChip(label: String, icon: ImageVector, enabled: Boolean = true, quiet: Boolean = false, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.heightIn(min = 48.dp)
      .background(if (quiet) c.surface else c.surfaceHigh, DaylightShape.Capsule)
      .pressable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .graphicsLayer { alpha = if (enabled) 1f else .4f }
      .padding(start = 14.dp, end = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val ink = if (quiet) c.muted else c.text
    Icon(icon, null, Modifier.size(20.dp), tint = ink)
    Spacer(Modifier.width(8.dp))
    Text(label, color = ink, style = tileTitle.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A menu's quieter actions as chips that wrap onto a second line rather than squeeze. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PageChips(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** A group's quiet name over its actions, on a tablet where every group shows at once. */
@Composable
internal fun MenuGroupName(name: String) {
  Text(name, Modifier.padding(start = 4.dp, bottom = 8.dp), style = tileSubtitle.copy(fontSize = 13.sp), color = LocalDaylightColors.current.muted)
}

/** A glyph that swaps (••• ⇄ ✕ ⇄ ←) with the glyph token: 140 ms fade and a 0.85 scale. */
@Composable
internal fun SwapGlyph(icon: ImageVector, label: String, tint: Color, modifier: Modifier = Modifier) {
  // Just the glyph until it first changes (a row's ••• mostly never does), then the swap, starting
  // from the glyph it was.
  val swap = remember { arrayOfNulls<androidx.compose.animation.core.MutableTransitionState<ImageVector>>(1) }
  val first = remember { icon }
  if (icon != first && swap[0] == null) swap[0] = androidx.compose.animation.core.MutableTransitionState(first)
  val state = swap[0]
  if (state == null) {
    Box(modifier, contentAlignment = Alignment.Center) { Icon(icon, label, tint = tint) }
    return
  }
  state.targetState = icon
  androidx.compose.animation.core.rememberTransition(state, label = "glyph").AnimatedContent(
    modifier,
    transitionSpec = { (fadeIn(tween(140)) + scaleIn(tween(140), .85f)) togetherWith (fadeOut(tween(140)) + scaleOut(tween(140), .85f)) },
  ) { shown -> Icon(shown, label, tint = tint) }
}

internal enum class PageMenuPage { MAIN, COVER, DELETE }

/**
 * A song row's own menu, unfolded under it: Like, Queue, Playlist, Album, Artist as tiles. Playlist
 * and a song by several artists swap the strip for their choices in place.
 */
@Composable
internal fun SongRowMenu(
  open: Boolean,
  track: Track,
  liked: Boolean,
  links: SongLinks?,
  playlists: List<CatalogCard>,
  hideAlbum: Boolean,
  onLike: () -> Unit,
  onQueue: () -> Unit,
  onAddTo: (CatalogCard) -> Unit,
  onNewPlaylist: (String) -> Unit,
  onCard: (CatalogCard) -> Unit,
  onClose: () -> Unit,
  onRemove: (() -> Unit)? = null,
  hideArtist: Boolean = false,
  download: com.sh1vvy.daylight.next.playback.SongDownload? = null,
  onDownload: ((keep: Boolean) -> Unit)? = null,
  onShare: (() -> Unit)? = null,
) {
  val reduced = LocalReducedMotion.current
  var page by remember(open) { mutableStateOf(0) }
  // On a tablet the tiles keep to a hand's width, under the row's end where its ••• is.
  val roomy = room.roomy
  AnimatedVisibility(
    open,
    enter = if (reduced) fadeIn(tween(150)) else expandVertically(spring(.92f, 240f), expandFrom = Alignment.Top) + fadeIn(tween(220, 80)),
    exit = if (reduced) fadeOut(tween(150)) else shrinkVertically(spring(.92f, 240f), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
  ) {
    AnimatedContent(
      page,
      Modifier.fillMaxWidth()
        .then(if (roomy) Modifier.wrapContentWidth(Alignment.End).widthIn(max = MenuMax) else Modifier)
        .padding(start = Space.page, end = Space.page, bottom = 10.dp),
      transitionSpec = { fadeIn(tween(150, 60)) togetherWith fadeOut(tween(90)) },
      label = "row-menu",
    ) { shown ->
      when (shown) {
        0 -> Column {
          // The four things a song is mostly opened for, as tiles; the rest as chips under them
          // that wrap rather than squeeze (seven tiles in a row cut their own words off).
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PageTile(if (liked) "Liked" else "Like", if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, modifier = Modifier.weight(1f), onClick = onLike)
            PageTile("Queue", Icons.AutoMirrored.Rounded.QueueMusic, modifier = Modifier.weight(1f)) {
              onQueue()
              onClose()
            }
            PageTile("Playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, playlists.isNotEmpty() || links != null, Modifier.weight(1f)) { page = 1 }
            if (onShare != null)
              PageTile("Share", Icons.Rounded.Share, modifier = Modifier.weight(1f)) {
                onClose()
                onShare()
              }
          }
          val chips = !hideAlbum || !hideArtist || onDownload != null || onRemove != null
          if (chips) PageChips(Modifier.padding(top = 8.dp)) {
            // Album and artist wait (dim) until the catalogue has said where they lead. On an
            // artist's own page Artist would lead back to it, so it isn't there.
            if (!hideAlbum)
              PageChip("Album", Icons.Rounded.Album, links?.album != null) {
                links?.album?.let {
                  onClose()
                  onCard(it.copy(artwork = it.artwork ?: track.artwork))
                }
              }
            if (!hideArtist)
              PageChip(links?.artists?.singleOrNull()?.second ?: "Artist", Icons.Rounded.Person, !links?.artists.isNullOrEmpty()) {
                val artists = links?.artists.orEmpty()
                if (artists.size == 1) {
                  onClose()
                  artists.first().let { (id, name) -> onCard(CatalogCard(id, name, browseId = id, kind = "artist")) }
                } else if (artists.isNotEmpty()) page = 2
              }
            // Saved to the phone: tap to download, again to cancel or let it go.
            if (onDownload != null) {
              val (label, icon) = downloadTile(download)
              PageChip(label, icon) {
                onDownload(download == null || download.state == com.sh1vvy.daylight.next.playback.SongDownload.State.FAILED)
              }
            }
            // On your own playlists (and Liked songs): out of this list, with Undo in its place.
            if (onRemove != null)
              PageChip("Remove", Icons.Rounded.RemoveCircleOutline, quiet = true) {
                onClose()
                onRemove()
              }
          }
        }
        1 -> PlaylistStrip(playlists, { onAddTo(it); onClose() }, { onNewPlaylist(it); onClose() })
        else ->
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            links?.artists.orEmpty().take(4).forEach { (id, name) ->
              PageTile(name, Icons.Rounded.Person, modifier = Modifier.weight(1f)) {
                onClose()
                onCard(CatalogCard(id, name, browseId = id, kind = "artist"))
              }
            }
          }
      }
    }
  }
}

/** A download's tile: what it is now, in a word, and its glyph. */
internal fun downloadTile(download: com.sh1vvy.daylight.next.playback.SongDownload?): Pair<String, ImageVector> {
  val state = download?.state
  return when (state) {
    null -> "Save" to Icons.Rounded.Download
    com.sh1vvy.daylight.next.playback.SongDownload.State.QUEUED -> "Waiting" to Icons.Rounded.Downloading
    com.sh1vvy.daylight.next.playback.SongDownload.State.DOWNLOADING ->
      (if (download.progress < 0) "Saving" else "${(download.progress * 100).toInt()}%") to Icons.Rounded.Downloading
    com.sh1vvy.daylight.next.playback.SongDownload.State.DONE -> "Saved" to Icons.Rounded.DownloadDone
    com.sh1vvy.daylight.next.playback.SongDownload.State.FAILED -> "Retry" to Icons.Rounded.Refresh
  }
}

/** Your playlists as Panes in a strip, "New" first; New turns into the name field in place. */
@Composable
private fun PlaylistStrip(playlists: List<CatalogCard>, onPick: (CatalogCard) -> Unit, onNew: (String) -> Unit) {
  val c = LocalDaylightColors.current
  var naming by remember { mutableStateOf(false) }
  if (naming) {
    var name by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxWidth().height(72.dp).background(c.surfaceHigh, RoundedCornerShape(20.dp)).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.weight(1f)) {
        val style = tileTitle.copy(fontSize = 17.sp, color = c.text)
        if (name.isEmpty()) Text("Name your playlist", style = style.copy(color = c.muted))
        androidx.compose.foundation.text.BasicTextField(
          name,
          { name = it.take(150) },
          Modifier.fillMaxWidth().focusRequester(focus),
          textStyle = style,
          cursorBrush = SolidColor(Sun),
          singleLine = true,
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
          keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (name.isNotBlank()) onNew(name.trim()) }),
        )
      }
      Box(Modifier.heightIn(min = 48.dp).pressable(enabled = name.isNotBlank(), onClickLabel = "Create playlist") { onNew(name.trim()) }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text("Create", style = tileTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = if (name.isNotBlank()) c.sunText else c.muted)
      }
    }
    return
  }
  LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    item("new") {
      StripPane("New", null, Icons.Rounded.Add) { naming = true }
    }
    items(playlists, key = { it.id }) { card -> StripPane(card.title, card.artwork, null) { onPick(card) } }
  }
}

@Composable
internal fun StripPane(title: String, artwork: String?, icon: ImageVector?, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Column(Modifier.width(72.dp).pressable(onClickLabel = title, onClick = onClick)) {
    Box(Modifier.size(72.dp).clip(DaylightShape.pane(72.dp)).background(c.surfaceHigh), contentAlignment = Alignment.Center) {
      if (artwork != null) AsyncImage(artworkAt(artwork, 216), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      else Icon(icon ?: Icons.AutoMirrored.Rounded.PlaylistAdd, null, Modifier.size(26.dp), tint = c.muted)
    }
    Text(title, Modifier.fillMaxWidth().padding(top = 6.dp), style = tileSubtitle.copy(fontSize = 12.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
  }
}

/**
 * The page's menu, in the songs' place: below the hero the songs step back under the page's own
 * colour and the menu rises into their space part by part (the player menu's arrival). The hero
 * stays lit above; a tap on it, ×, or Back gives the songs back.
 */
@Composable
internal fun CollectionPageMenu(
  open: Boolean,
  page: PageMenuPage,
  list: androidx.compose.foundation.lazy.LazyListState,
  reduced: Boolean,
  onClose: () -> Unit,
  // On a tablet: how wide the menu may grow (wider when its groups sit side by side).
  widest: androidx.compose.ui.unit.Dp = MenuMax,
  content: @Composable (PageMenuPage) -> Unit,
) {
  val c = LocalDaylightColors.current
  val shown = remember { androidx.compose.animation.core.Animatable(0f) }
  LaunchedEffect(open) { shown.animateTo(if (open) 1f else 0f, if (reduced) tween(150) else spring(.92f, 240f)) }
  if (!open && shown.value == 0f) return
  val density = androidx.compose.ui.platform.LocalDensity.current
  val bar = with(density) { androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(this) + 64.dp.roundToPx() }
  // Where the songs begin on screen: under the hero, or under the bar once the hero has gone.
  val top by remember {
    derivedStateOf {
      val hero = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }
      maxOf(bar, hero?.let { it.offset + it.size } ?: bar)
    }
  }
  Box(Modifier.fillMaxSize()) {
    if (open)
      Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onClose() } })
    Box(
      Modifier.fillMaxSize()
        .offset { androidx.compose.ui.unit.IntOffset(0, top) }
        .graphicsLayer { alpha = shown.value }
        .background(c.background)
        .pointerInput(Unit) { detectTapGestures { } }
    )
    // On a tablet the menu takes the songs' column and keeps to a hand's width within it, starting
    // where the rows start (the page has already held its column in; sideways it's the rows' pane).
    val roomy = room.roomy
    Box(Modifier.fillMaxWidth().offset { androidx.compose.ui.unit.IntOffset(0, top) }.then(if (roomy) Modifier.wrapContentWidth(Alignment.Start).widthIn(max = Held.column) else Modifier).padding(horizontal = Space.page).padding(top = 12.dp)) {
      AnimatedContent(
        page,
        Modifier.fillMaxWidth().then(if (roomy) Modifier.widthIn(max = widest) else Modifier).arrive({ shown.value }, 0),
        transitionSpec = { fadeIn(tween(if (reduced) 0 else 150, if (reduced) 0 else 60)) togetherWith fadeOut(tween(if (reduced) 0 else 90)) },
        label = "page-menu",
      ) { content(it) }
    }
  }
}

/** Shares a playlist's Daylight link (made by [DaylightModel.playlistLink]). */
internal fun sharePlaylistLink(context: android.content.Context, title: String, link: String) {
  val send =
    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(android.content.Intent.EXTRA_TEXT, "$title\n$link")
    }
  context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Shares an album as its YouTube Music link. */
internal fun shareCollection(context: android.content.Context, card: CatalogCard) {
  val id = card.browseId ?: card.id
  val link = if (id.startsWith("VL")) "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}" else "https://music.youtube.com/browse/$id"
  val send =
    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(android.content.Intent.EXTRA_TEXT, "${card.title}\n$link")
    }
  context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * Song menus across the app: one open at a time (by row id), with what they act on. Provided once
 * by the shell; a row's ••• toggles its id and [SongMenu] unfolds under it.
 */
internal class SongMenus(val model: DaylightModel, private val open: () -> (CatalogCard) -> Unit) {
  var openRow by mutableStateOf<String?>(null)

  fun openCard(card: CatalogCard) = open()(card)
}

internal val LocalSongMenus = staticCompositionLocalOf<SongMenus?> { null }

/** A row's •••, which becomes × while its menu is unfolded. */
@Composable
internal fun SongMenuButton(id: String, title: String) {
  val c = LocalDaylightColors.current
  val menus = LocalSongMenus.current ?: return
  val open = menus.openRow == id
  Box(Modifier.size(48.dp).pressable(onClickLabel = if (open) "Close" else "More for $title") { menus.openRow = if (open) null else id }, contentAlignment = Alignment.Center) {
    SwapGlyph(if (open) Icons.Rounded.Close else Icons.Rounded.MoreHoriz, if (open) "Close" else "More", if (open) c.text else c.muted)
  }
}

/** What a long press on a song row does: unfolds its menu, with the long-press tick. */
@Composable
internal fun rememberSongMenuOpener(id: String): (() -> Unit)? {
  val menus = LocalSongMenus.current ?: return null
  val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
  return remember(menus, id) {
    {
      haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
      menus.openRow = id
    }
  }
}

/** The song's menu, unfolded under its row while [id] is the open one. */
@Composable
internal fun SongMenu(id: String, track: Track, liked: Boolean, hideAlbum: Boolean = false, onRemove: (() -> Unit)? = null, hideArtist: Boolean = false) {
  val menus = LocalSongMenus.current ?: return
  val open = menus.openRow == id
  // Built only once it has been opened: a list's rows each carrying a closed menu (and its
  // subscriptions) is most of what a row costs to build.
  val wanted = remember { booleanArrayOf(false) }
  if (open) wanted[0] = true
  if (!wanted[0]) return
  androidx.activity.compose.BackHandler(open) { menus.openRow = null }
  val context = androidx.compose.ui.platform.LocalContext.current
  val links by produceState<SongLinks?>(null, open, track.key) { if (open) value = menus.model.songLinks(track) }
  val experience by menus.model.experience.collectAsStateWithLifecycle()
  val downloads by menus.model.downloads.collectAsStateWithLifecycle()
  val playlists =
    remember(experience.playlists, experience.profile) {
      if (experience.profile == null) emptyList()
      else experience.playlists.filter { (it.browseId ?: it.id).removePrefix("VL") !in setOf("LM", "SE") }
    }
  SongRowMenu(
    open,
    track,
    liked,
    links,
    playlists,
    hideAlbum,
    onLike = { menus.model.like(track) },
    onQueue = { menus.model.add(track) },
    onAddTo = { menus.model.addToPlaylist(it, track) },
    onNewPlaylist = { menus.model.createPlaylist(it, track) },
    onCard = menus::openCard,
    onClose = { if (menus.openRow == id) menus.openRow = null },
    onRemove = onRemove,
    hideArtist = hideArtist,
    download = downloads[track.key],
    onDownload = { keep -> if (keep) menus.model.download(listOf(track)) else menus.model.removeDownload(track) },
    // Daylight's song link: catalogue songs only (a local file has nowhere to point).
    onShare = if (track.provider == menus.model.providerId) ({ shareSong(context, track) }) else null,
  )
}

/** Folds any open song menu as soon as [list] starts scrolling. */
@Composable
internal fun FoldSongMenusOnScroll(list: androidx.compose.foundation.lazy.LazyListState) {
  val menus = LocalSongMenus.current ?: return
  LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (it) menus.openRow = null } }
}
