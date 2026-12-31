// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CollectionItem
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.isActive

/** A row's identity while editing: its provider row id, so the same song twice stays two rows. */
internal fun editKey(item: CollectionItem, index: Int) =
  "edit:" + (item.setVideoId ?: item.itemId ?: "$index:${item.track.key}")

/**
 * Dragging a row of the editor by its handle: the row follows the finger in viewport space and
 * the draft list reorders as its centre crosses a neighbour, scrolling when held near an edge.
 * Nothing is sent until Done; the draft is the whole state.
 */
internal class PlaylistReorder(private val list: LazyListState) {
  var held by mutableStateOf<String?>(null)
    private set
  var top by mutableFloatStateOf(0f)
    private set
  var keys: List<String> = emptyList()
  var edge = 0f
  var speed = 0f
  private var draft: SnapshotStateList<CollectionItem>? = null
  private var height = 0

  fun start(key: String, rows: SnapshotStateList<CollectionItem>) {
    val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    draft = rows
    height = item.size
    top = item.offset.toFloat()
    held = key
  }

  fun shift(delta: Float) {
    val key = held ?: return
    val rows = draft ?: return
    val info = list.layoutInfo
    top = (top + delta).coerceIn(info.viewportStartOffset.toFloat(), (info.viewportEndOffset - height).toFloat().coerceAtLeast(info.viewportStartOffset.toFloat()))
    val center = top + height / 2f
    val target =
      info.visibleItemsInfo.firstOrNull { it.key != key && (it.key as? String)?.startsWith("edit:") == true && center > it.offset && center < it.offset + it.size }
        ?: return
    val from = keys.indexOf(key)
    val to = keys.indexOf(target.key)
    if (from < 0 || to < 0 || from == to) return
    // Keep the viewport where it is when the first visible row is the one that moves.
    list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    rows.add(to, rows.removeAt(from))
    keys = keys.toMutableList().apply { add(to, removeAt(from)) }
  }

  fun scrollSpeed(): Float {
    if (held == null || edge <= 0f) return 0f
    val info = list.layoutInfo
    val intoTop = (info.viewportStartOffset + edge - top).coerceAtLeast(0f)
    val intoBottom = (top + height - info.viewportEndOffset + edge).coerceAtLeast(0f)
    return when {
      intoTop > 0 && list.canScrollBackward -> -speed * (intoTop / edge).coerceAtMost(1f)
      intoBottom > 0 && list.canScrollForward -> speed * (intoBottom / edge).coerceAtMost(1f)
      else -> 0f
    }
  }

  fun end() {
    held = null
    draft = null
  }
}

@Composable
internal fun rememberPlaylistReorder(list: LazyListState): PlaylistReorder {
  val reorder = remember(list) { PlaylistReorder(list) }
  val density = LocalDensity.current
  SideEffect {
    reorder.edge = with(density) { 56.dp.toPx() }
    reorder.speed = with(density) { 320.dp.toPx() }
  }
  LaunchedEffect(reorder.held) {
    if (reorder.held == null) return@LaunchedEffect
    var previous = withFrameNanos { it }
    while (isActive && reorder.held != null) {
      val now = withFrameNanos { it }
      val seconds = ((now - previous) / 1_000_000_000f).coerceAtMost(1f / 30)
      previous = now
      val scroll = reorder.scrollSpeed()
      if (scroll != 0f && list.scrollBy(scroll * seconds) != 0f) reorder.shift(0f)
    }
  }
  return reorder
}

/**
 * A song in the editor: the handle on the left to drag it, the remove button on the right. A held
 * row lifts on the page's raised surface (no shadow: it would draw a rim).
 */
@Composable
internal fun EditablePlaylistRow(
  item: CollectionItem,
  key: String,
  reorder: PlaylistReorder,
  list: LazyListState,
  ready: Boolean,
  onDragStart: () -> Unit,
  onMove: (Int) -> Boolean,
  onRemove: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val c = LocalDaylightColors.current
  val held = reorder.held == key
  val track = item.track
  val actions =
    listOf(
      CustomAccessibilityAction("Remove") { onRemove(); true },
      CustomAccessibilityAction("Move up") { onMove(-1) },
      CustomAccessibilityAction("Move down") { onMove(1) },
    )
  Row(
    modifier
      .zIndex(if (held) 1f else 0f)
      .graphicsLayer {
        if (held) {
          translationY = reorder.top - (list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset ?: 0)
          scaleX = 1.02f
          scaleY = 1.02f
        }
        alpha = if (ready) 1f else .5f
      }
      .background(if (held) c.surfaceHigh else c.background, DaylightShape.pane(56.dp))
      .semantics { customActions = actions }
      .padding(end = 4.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(48.dp)
        .semantics { contentDescription = "Reorder ${track.title}" }
        .pointerInput(key, ready) {
          if (!ready) return@pointerInput
          detectVerticalDragGestures(
            onDragStart = { onDragStart() },
            onDragEnd = { reorder.end() },
            onDragCancel = { reorder.end() },
          ) { change, amount ->
            if (reorder.held == key) {
              change.consume()
              reorder.shift(amount)
            }
          }
        },
      contentAlignment = Alignment.Center,
    ) {
      Icon(Icons.Rounded.Menu, null, Modifier.size(22.dp), tint = c.muted)
    }
    Box(Modifier.padding(end = 14.dp).size(48.dp)) {
      val px = artworkRequestPx(with(LocalDensity.current) { 48.dp.roundToPx() })
      AsyncImage(track.artwork?.let { rememberArtwork(artworkAt(it, px)!!, px) }, null, Modifier.fillMaxSize().clip(DaylightShape.pane(48.dp)).background(c.surface), contentScale = ContentScale.Crop)
    }
    Column(Modifier.weight(1f)) {
      Text(track.title, style = tileTitle.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(if (track.isMusicVideo) "Video · ${track.artist}" else track.artist, style = tileSubtitle.copy(fontSize = 13.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Box(Modifier.size(48.dp).pressable(enabled = ready, onClickLabel = "Remove ${track.title}", onClick = onRemove), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.RemoveCircleOutline, "Remove", tint = c.muted)
    }
  }
}

/** The title, typed in place at its own size, with the Sun caret. */
@Composable
internal fun PlaylistTitleField(value: String, onValue: (String) -> Unit, style: TextStyle, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  val focus = remember { FocusRequester() }
  Box(modifier) {
    if (value.isEmpty()) Text("Name", style = style.copy(color = c.muted))
    BasicTextField(
      value,
      { onValue(it.take(150)) },
      Modifier.fillMaxWidth().focusRequester(focus).testTag("playlist-title-field"),
      textStyle = style.copy(color = c.text),
      cursorBrush = SolidColor(Sun),
      maxLines = 3,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { focus.freeFocus() }),
    )
  }
}

/**
 * Library's "New playlist": a quiet row under Liked songs. Tapped, its words become the name field
 * (Sun caret); Done on the keyboard makes the playlist and [onCreate] opens it.
 */
@Composable
internal fun NewPlaylistRow(
  onCreate: (String) -> Unit,
  onImport: (String) -> Unit = {},
  spotify: List<com.sh1vvy.daylight.youtube.SpotifyPlaylist> = emptyList(),
  onSpotify: (com.sh1vvy.daylight.youtube.SpotifyPlaylist) -> Unit = {},
) {
  val c = LocalDaylightColors.current
  var naming by remember { mutableStateOf(false) }
  var name by remember { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  LaunchedEffect(naming) { if (naming) focus.requestFocus() }
  androidx.activity.compose.BackHandler(naming) {
    naming = false
    name = ""
  }
  // A Spotify or Apple Music playlist link pasted here imports it instead.
  val link = remember(name) { com.sh1vvy.daylight.core.ImportLinks.find(name) }
  val create = {
    if (name.isNotBlank()) {
      if (link != null) onImport(name.trim()) else onCreate(name.trim())
      name = ""
      naming = false
    }
  }
  Column {
  Row(
    Modifier.fillMaxWidth().pressable(enabled = !naming, onClickLabel = "New playlist") { naming = true }.padding(horizontal = Space.page, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(64.dp).clip(DaylightShape.pane(64.dp)).background(c.surface), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.Add, null, Modifier.size(28.dp), tint = c.muted)
    }
    val style = tileTitle.copy(fontSize = 16.sp, color = c.text)
    Box(Modifier.weight(1f).padding(start = 14.dp)) {
      if (!naming) Text("New playlist", style = style)
      else {
        if (name.isEmpty()) Text("Name, or paste a link", style = style.copy(color = c.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        // A pasted link reads as what it is, not as the address.
        if (link != null) Text("${link.service.title} playlist", style = style, maxLines = 1)
        BasicTextField(
          name,
          { name = it.take(500) },
          Modifier.fillMaxWidth().focusRequester(focus),
          textStyle = if (link != null) style.copy(color = androidx.compose.ui.graphics.Color.Transparent) else style,
          cursorBrush = SolidColor(if (link != null) androidx.compose.ui.graphics.Color.Transparent else c.sunText),
          singleLine = true,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { create() }),
        )
      }
    }
    if (naming)
      Box(Modifier.heightIn(min = 48.dp).pressable(enabled = name.isNotBlank(), onClickLabel = if (link != null) "Import from ${link.service.title}" else "Create playlist", onClick = create).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(if (link != null) "Import" else "Create", style = tileTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = if (name.isNotBlank()) c.sunText else c.muted)
      }
  }
  // Connected to Spotify: your playlists there, ready to bring in whole, while you're naming one.
  androidx.compose.animation.AnimatedVisibility(naming && name.isBlank() && spotify.isNotEmpty()) {
    Column(Modifier.padding(top = 4.dp, bottom = 10.dp)) {
      Text("From Spotify", Modifier.padding(horizontal = Space.page).padding(bottom = 8.dp), style = tileTitle.copy(fontSize = 14.sp), color = c.muted)
      androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(spotify.size, key = { spotify[it].id }) { i ->
          val playlist = spotify[i]
          StripPane(playlist.name, playlist.artwork, null) {
            naming = false
            onSpotify(playlist)
          }
        }
      }
    }
  }
  }
}
