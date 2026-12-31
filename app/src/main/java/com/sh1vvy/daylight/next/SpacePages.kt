// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.design.morphOrClip
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.design.*

@Composable
private fun CardArtwork(card: CatalogCard, modifier: Modifier) {
  Box(
    modifier.background(MaterialTheme.colorScheme.surfaceContainer),
    contentAlignment = Alignment.Center,
  ) {
    if (card.track != null) Artwork(card.track!!, Modifier.fillMaxSize(), detail = true)
    else if (card.artwork != null)
      AsyncImage(card.artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    else
      Icon(
        if (card.kind == "artist") Icons.Rounded.Person else Icons.Rounded.LibraryMusic,
        null,
        Modifier.size(36.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
  }
}

/**
 * The Library's playlists: Liked songs pinned at the top as its own playlist (a mosaic of its
 * covers), then your playlists in the library's own order (see arrangePlaylists): opening one
 * never moves it.
 */
@Composable
internal fun PlaylistsPage(
  state: ExperienceState,
  liked: List<Track>,
  onSignIn: () -> Unit,
  onCard: (CatalogCard) -> Unit,
  onNewPlaylist: (String) -> Unit = {},
  onImportPlaylist: (String) -> Unit = {},
  spotify: List<com.sh1vvy.daylight.youtube.SpotifyPlaylist> = emptyList(),
  onSpotify: (com.sh1vvy.daylight.youtube.SpotifyPlaylist) -> Unit = {},
  downloads: List<com.sh1vvy.daylight.next.playback.SongDownload> = emptyList(),
  header: @Composable () -> Unit = {},
) {
  val c = LocalDaylightColors.current
  // Music only: podcasts and the "New Episodes" playlist stay out, including ones cached earlier.
  val podcast = Regex("""\b(podcasts?|episodes?)\b""", RegexOption.IGNORE_CASE)
  val ordered =
    remember(state.playlists) {
      state.playlists.filterNot { podcast.containsMatchIn(it.title) || podcast.containsMatchIn(it.subtitle) || it.id.startsWith("VLRDPN") }
    }
  // Every Library cover is requested at the app's shared 256-step size so rows, the collection
  // morph and other screens reuse one Coil entry; the first rows are warmed before they're seen.
  val density = androidx.compose.ui.platform.LocalDensity.current
  val rowPx = remember(density) { artworkRequestPx(with(density) { 64.dp.roundToPx() }) }
  val mosaicPx = remember(density) { artworkRequestPx(with(density) { 32.dp.roundToPx() }) }
  val likedCovers = remember(liked) { liked.mapNotNull { it.artwork }.distinct().take(4) }
  // A tablet sees the Library as covers: Liked songs, then your playlists, as a grid of Panes.
  if (room.roomy) {
    PlaylistGrid(state, ordered, liked, likedCovers, onSignIn, onCard, onNewPlaylist, onImportPlaylist, spotify, onSpotify, downloads, header)
    return
  }
  ArtworkWarmup(likedCovers, mosaicPx, limit = 4)
  ArtworkWarmup(remember(ordered) { ordered.map { it.artwork } }, rowPx, limit = 80, parallel = 3)
  LazyColumn(
    Modifier.fillMaxSize().testTag("playlist-grid"),
    flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(bottom = dockPadding()),
  ) {
    // The page's title and tabs scroll with it, so content can run up under the status bar.
    item("header") { header() }
    item("liked") {
      LibraryRow("Liked songs", if (liked.isEmpty()) "Tap the heart on a song" else "${liked.size} ${if (liked.size == 1) "song" else "songs"}", { onCard(likedCard(liked)) }, "cover:$LIKED_ID") {
        LikedCover(likedCovers, mosaicPx)
      }
    }
    // Downloads, once there are any: what's on the phone, and what's still on its way.
    if (downloads.isNotEmpty())
      item("downloads") {
        val saving = downloads.count { it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.QUEUED || it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.DOWNLOADING }
        val songs = "${downloads.size} ${if (downloads.size == 1) "song" else "songs"}"
        LibraryRow("Downloads", if (saving > 0) "$songs · $saving saving" else songs, { onCard(downloadsCard(downloads.map { it.track })) }, "cover:$DOWNLOADS_ID") {
          Box(Modifier.fillMaxSize().background(c.surfaceHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DownloadDone, null, Modifier.size(28.dp), tint = c.text)
          }
        }
      }
    // Making one needs the account it's saved to.
    if (state.profile != null) item("new") { NewPlaylistRow(onNewPlaylist, onImportPlaylist, spotify, onSpotify) }
    if (ordered.isEmpty()) item("empty") { PlaylistsEmpty(state, onSignIn) }
    items(ordered, key = CatalogCard::id, contentType = { "playlist" }) { card ->
      LibraryRow(card.title, collectionByline(card.subtitle), { onCard(card) }, morphKeyOf(card)) {
        if (card.artwork != null) AsyncImage(rememberArtwork(artworkAt(card.artwork, rowPx)!!, rowPx), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(c.surfaceHigh), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.LibraryMusic, null, tint = c.muted) }
      }
    }
  }
}

/** Liked songs' cover: a mosaic of four of its covers, or the heart until there are four. */
@Composable
private fun LikedCover(covers: List<String>, px: Int, heart: androidx.compose.ui.unit.Dp = 28.dp) {
  if (covers.size >= 4)
    Column(Modifier.fillMaxSize()) {
      covers.chunked(2).forEach { pair ->
        Row(Modifier.weight(1f)) { pair.forEach { AsyncImage(rememberArtwork(artworkAt(it, px)!!, px), null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) } }
      }
    }
  else
    Box(Modifier.fillMaxSize().background(Sun.copy(alpha = .22f)), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.Favorite, null, Modifier.size(heart), tint = Sun)
    }
}

@Composable
private fun PlaylistsEmpty(state: ExperienceState, onSignIn: () -> Unit) {
  Column(Modifier.fillMaxWidth()) {
    EmptyPage(
      Icons.Rounded.LibraryMusic,
      "Your playlists, together",
      if (state.profile == null) "Connect YouTube Music to bring your playlists into Daylight."
      else if (state.loading) "Syncing your playlists…"
      else "Playlists saved in YouTube Music will appear here.",
    )
    if (state.profile == null) {
      val press = rememberPress()
      Button(onSignIn, Modifier.align(Alignment.CenterHorizontally).pressGate(press), interactionSource = press) {
        YouTubeMark()
        Spacer(Modifier.width(10.dp))
        Text("Sign in")
      }
    }
  }
}

/** Space between covers in a Library grid, across and down. */
private val GridGap = 20.dp
private val GridRowGap = 26.dp

/**
 * How many columns of covers a Library grid gets: as many ~200dp covers as the width holds,
 * 3–4 upright on a tablet, 5–6 sideways.
 */
private fun libraryColumns(room: Room, target: androidx.compose.ui.unit.Dp = 200.dp): Int {
  val usable = room.width - room.margin * 2 + GridGap
  return kotlin.math.round(usable / (target + GridGap)).toInt().coerceIn(3, 7)
}

/** A grid's full-span item, given back the grid's side margins (for headers that bring their own). */
private fun Modifier.bleed(margin: androidx.compose.ui.unit.Dp): Modifier =
  layout { measurable, constraints ->
    val px = margin.roundToPx()
    val wide = constraints.maxWidth + px * 2
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-px, 0) }
  }

/**
 * Playlists on a tablet: a grid of Pane covers with the name and byline under each. Liked songs
 * first with its mosaic, Downloads once there are any, then "New playlist" as a quiet Pane, then
 * your playlists. Each cover is where its playlist page grows out of.
 */
@Composable
private fun PlaylistGrid(
  state: ExperienceState,
  ordered: List<CatalogCard>,
  liked: List<Track>,
  likedCovers: List<String>,
  onSignIn: () -> Unit,
  onCard: (CatalogCard) -> Unit,
  onNewPlaylist: (String) -> Unit,
  onImportPlaylist: (String) -> Unit,
  spotify: List<com.sh1vvy.daylight.youtube.SpotifyPlaylist>,
  onSpotify: (com.sh1vvy.daylight.youtube.SpotifyPlaylist) -> Unit,
  downloads: List<com.sh1vvy.daylight.next.playback.SongDownload>,
  header: @Composable () -> Unit,
) {
  val c = LocalDaylightColors.current
  val room = room
  val margin = room.margin
  val columns = libraryColumns(room)
  val density = androidx.compose.ui.platform.LocalDensity.current
  // One request size for every cover in the grid (a column is about 200dp wide).
  val coverPx = remember(density, room.width, columns) { artworkRequestPx(with(density) { ((room.width - margin * 2) / columns).roundToPx() }) }
  val mosaicPx = remember(coverPx) { artworkRequestPx(coverPx / 2) }
  ArtworkWarmup(likedCovers, mosaicPx, limit = 4)
  ArtworkWarmup(remember(ordered) { ordered.map { it.artwork } }, coverPx, limit = 48, parallel = 3)
  // Naming a new playlist: its tile's caption becomes the name field, and your Spotify
  // playlists (if connected) sit in a row under that line of the grid, ready to bring in.
  var naming by remember { mutableStateOf(false) }
  var name by remember { mutableStateOf("") }
  LazyVerticalGrid(
    GridCells.Fixed(columns),
    Modifier.fillMaxSize().testTag("playlist-grid"),
    flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(),
    contentPadding = PaddingValues(start = margin, end = margin, bottom = dockPadding()),
    horizontalArrangement = Arrangement.spacedBy(GridGap),
    verticalArrangement = Arrangement.spacedBy(GridRowGap),
  ) {
    item("header", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.bleed(margin)) { header() } }
    item("liked", contentType = "tile") {
      CoverTile("Liked songs", if (liked.isEmpty()) "Tap the heart on a song" else "${liked.size} ${if (liked.size == 1) "song" else "songs"}", "cover:$LIKED_ID", { onCard(likedCard(liked)) }) {
        LikedCover(likedCovers, mosaicPx, heart = 44.dp)
      }
    }
    if (downloads.isNotEmpty())
      item("downloads", contentType = "tile") {
        val saving = downloads.count { it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.QUEUED || it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.DOWNLOADING }
        val songs = "${downloads.size} ${if (downloads.size == 1) "song" else "songs"}"
        CoverTile("Downloads", if (saving > 0) "$songs · $saving saving" else songs, "cover:$DOWNLOADS_ID", { onCard(downloadsCard(downloads.map { it.track })) }) {
          Box(Modifier.fillMaxSize().background(c.surfaceHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DownloadDone, null, Modifier.size(44.dp), tint = c.text)
          }
        }
      }
    if (state.profile != null) {
      item("new", contentType = "tile") {
        NewPlaylistTile(naming, name, { naming = it; if (!it) name = "" }, { name = it.take(500) }) {
          if (name.isNotBlank()) {
            val text = name.trim()
            if (com.sh1vvy.daylight.core.ImportLinks.find(text) != null) onImportPlaylist(text) else onNewPlaylist(text)
            name = ""
            naming = false
          }
        }
      }
      if (naming && name.isBlank() && spotify.isNotEmpty())
        item("spotify", span = { GridItemSpan(maxLineSpan) }) {
          Column(Modifier.bleed(margin)) {
            Text("From Spotify", Modifier.padding(horizontal = margin).padding(bottom = 8.dp), style = tileTitle.copy(fontSize = 14.sp), color = c.muted)
            LazyRow(contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              items(spotify, key = { it.id }) { playlist ->
                StripPane(playlist.name, playlist.artwork, null) {
                  naming = false
                  onSpotify(playlist)
                }
              }
            }
          }
        }
    }
    if (ordered.isEmpty()) item("empty", span = { GridItemSpan(maxLineSpan) }) { PlaylistsEmpty(state, onSignIn) }
    items(ordered, key = CatalogCard::id, contentType = { "tile" }) { card ->
      CoverTile(card.title, collectionByline(card.subtitle), morphKeyOf(card), { onCard(card) }) {
        if (card.artwork != null) AsyncImage(rememberArtwork(artworkAt(card.artwork, coverPx)!!, coverPx), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(c.surfaceHigh), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(40.dp), tint = c.muted) }
      }
    }
  }
}

/** One cover in the Library grid: a square Pane (the page grows out of it), then its name and byline. */
@Composable
private fun CoverTile(title: String, subtitle: String, morphKey: String?, onClick: () -> Unit, cover: @Composable () -> Unit) {
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxWidth().pressable(onClickLabel = title, onClick = onClick)) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).morphOrClip(morphKey, DaylightShape.pane(200.dp)).background(c.surface)) { cover() }
    Text(title, Modifier.padding(top = 10.dp), style = tileTitle.copy(fontSize = 16.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(subtitle, style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted, minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/**
 * "New playlist" in the grid: a quiet Pane with a plus. Tapped, the caption under it becomes the
 * name field (Sun caret); Done or Create makes the playlist (or imports a pasted link) and opens it.
 */
@Composable
private fun NewPlaylistTile(naming: Boolean, name: String, onNaming: (Boolean) -> Unit, onName: (String) -> Unit, onCreate: () -> Unit) {
  val c = LocalDaylightColors.current
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  LaunchedEffect(naming) { if (naming) focus.requestFocus() }
  androidx.activity.compose.BackHandler(naming) { onNaming(false) }
  val link = remember(name) { com.sh1vvy.daylight.core.ImportLinks.find(name) }
  val style = tileTitle.copy(fontSize = 16.sp, color = c.text)
  Column(Modifier.fillMaxWidth()) {
    Box(
      Modifier.fillMaxWidth().aspectRatio(1f).clip(DaylightShape.pane(200.dp)).background(c.surface)
        .pressable(enabled = !naming, onClickLabel = "New playlist") { onNaming(true) },
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Rounded.Add, null, Modifier.size(40.dp), tint = c.muted)
    }
    Box(Modifier.padding(top = 10.dp).fillMaxWidth()) {
      if (!naming) Text("New playlist", style = style)
      else {
        if (name.isEmpty()) Text("Name, or paste a link", style = style.copy(color = c.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        // A pasted link reads as what it is, not as the address.
        if (link != null) Text("${link.service.title} playlist", style = style, maxLines = 1)
        BasicTextField(
          name,
          onName,
          Modifier.fillMaxWidth().focusRequester(focus),
          textStyle = if (link != null) style.copy(color = androidx.compose.ui.graphics.Color.Transparent) else style,
          cursorBrush = androidx.compose.ui.graphics.SolidColor(if (link != null) androidx.compose.ui.graphics.Color.Transparent else c.sunText),
          singleLine = true,
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
          keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onCreate() }),
        )
      }
    }
    if (naming)
      Box(Modifier.heightIn(min = 48.dp).pressable(enabled = name.isNotBlank(), onClickLabel = if (link != null) "Import from ${link.service.title}" else "Create playlist", onClick = onCreate), contentAlignment = Alignment.CenterStart) {
        Text(if (link != null) "Import" else "Create", style = tileTitle.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = if (name.isNotBlank()) c.sunText else c.muted)
      }
    else Text(" ", style = tileSubtitle.copy(fontSize = 13.sp))
  }
}

@Composable
private fun LibraryRow(title: String, subtitle: String, onClick: () -> Unit, morphKey: String? = null, cover: @Composable () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = title, onClick = onClick).padding(horizontal = Space.page, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(64.dp).morphOrClip(morphKey, DaylightShape.pane(64.dp)).background(c.surface)) { cover() }
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(title, style = tileTitle.copy(fontSize = 16.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (subtitle.isNotBlank()) Text(subtitle, style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

@Composable
internal fun SongPage(
  title: String,
  tracks: List<Track>,
  liked: List<Track>,
  playback: DaylightModel.Playback,
  model: DaylightModel,
  onBack: (() -> Unit)? = null,
  emptyTitle: String = "Keep the songs you love",
  emptyMessage: String = "Tap the heart on a song to add it here.",
  source: DaylightModel.QueueSource? = null,
) {
  // On a tablet the songs run the page from margin to margin.
  Column(if (room.roomy) Modifier.fillMaxSize().padding(horizontal = room.margin - Space.page) else Modifier.fillMaxSize()) {
    if (onBack != null)
      Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val press = rememberPress()
        IconButton(onBack, Modifier.pressGate(press), interactionSource = press) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to artists") }
        Text(title, style = MaterialTheme.typography.titleLarge)
      }
    if (tracks.isNotEmpty())
      Row(
        Modifier.padding(horizontal = Space.page, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        val playPress = rememberPress()
        FilledTonalButton(
          { model.play(tracks, 0, source = source) },
          Modifier.weight(1f).heightIn(min = 50.dp).pressGate(playPress),
          enabled = playback.connected,
          interactionSource = playPress,
        ) {
          Icon(Icons.Rounded.PlayArrow, null)
          Spacer(Modifier.width(8.dp))
          Text("Play")
        }
        val shufflePress = rememberPress()
        FilledTonalButton(
          { model.playShuffled(tracks, source) },
          Modifier.weight(1f).heightIn(min = 50.dp).pressGate(shufflePress),
          enabled = playback.connected,
          interactionSource = shufflePress,
        ) {
          Icon(Icons.Rounded.Shuffle, null)
          Spacer(Modifier.width(8.dp))
          Text("Shuffle")
        }
      }
    if (tracks.isEmpty()) EmptyPage(Icons.Rounded.FavoriteBorder, emptyTitle, emptyMessage)
    else TrackList(tracks, liked, playback, { model.play(tracks, it, source = source) })
  }
}

@Composable
internal fun ArtistsPage(
  artists: List<LibraryArtist>,
  model: DaylightModel,
  onSelect: (LibraryArtist) -> Unit,
  header: @Composable () -> Unit = {},
) {
  if (artists.isEmpty())
    Column {
      header()
      EmptyPage(
      Icons.Rounded.PersonOutline,
      "The artists you love",
      "Artists from your liked songs will appear here.",
      )
    }
  else
  {
    // A tablet gets bigger Suns with more room around them (5 across upright, 7 sideways); a
    // phone keeps its 104dp ones.
    val room = room
    val margin = if (room.roomy) room.margin else Space.page
    LazyVerticalGrid(
      if (room.roomy) GridCells.Fixed(libraryColumns(room, target = 150.dp).coerceAtLeast(4)) else GridCells.Adaptive(104.dp),
      Modifier.fillMaxSize().testTag("artist-grid"),
      flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = margin, end = margin, bottom = dockPadding()),
      horizontalArrangement = Arrangement.spacedBy(if (room.roomy) 28.dp else 18.dp),
      verticalArrangement = Arrangement.spacedBy(if (room.roomy) 30.dp else 24.dp),
    ) {
      // The header spans the full width: the grid's side margins are taken back for it.
      item("header", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.bleed(margin)) { header() } }
      items(artists, key = LibraryArtist::id, contentType = { "artist" }) { person ->
        // Portraits come with the saved artist list; only one found while you watch fades in.
        val arrived = remember(person.id) { person.artwork == null }
        Column(
          Modifier.pressable(onClickLabel = person.name) { onSelect(person) }.testTag("artist-${person.id}"),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          // An artist with a channel opens their real page, and this circle grows into its hero.
          val morph = if (person.id.startsWith("UC")) "cover:${person.id}" else null
          Box(
            Modifier.fillMaxWidth()
              .aspectRatio(1f)
              .morphOrClip(morph, CircleShape)
              .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
          ) {
            val context = androidx.compose.ui.platform.LocalContext.current
            if (person.artwork != null)
              AsyncImage(
                remember(person.artwork) {
                  coil3.request.ImageRequest.Builder(context).data(person.artwork).crossfade(if (arrived) 260 else 0).build()
                },
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
              )
            else
              Text(
                person.name.take(1).uppercase(),
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary,
              )
          }
          Text(
            person.name,
            Modifier.padding(top = 10.dp),
            style = tileTitle,
            color = LocalDaylightColors.current.text,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
          )
          Text(
            "${person.trackKeys.size} liked",
            style = tileSubtitle,
            color = LocalDaylightColors.current.muted,
          )
        }
      }
    }
  }
}

@Composable
internal fun EmptyPage(icon: ImageVector, title: String, message: String) {
  Column(
    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(icon, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
    Text(
      title,
      Modifier.padding(top = 20.dp),
      style = MaterialTheme.typography.titleLarge,
      textAlign = TextAlign.Center,
    )
    Text(
      message,
      Modifier.padding(top = 10.dp),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
  }
}
