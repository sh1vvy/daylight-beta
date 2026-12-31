// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.design.morphOrClip
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import com.sh1vvy.daylight.next.design.rowGrid
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.Held
import com.sh1vvy.daylight.next.design.Room
import com.sh1vvy.daylight.next.design.glow
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.searchGlyph
import com.sh1vvy.daylight.next.design.morphKeyOf
import androidx.compose.animation.togetherWith
import com.sh1vvy.daylight.next.design.sunText
import kotlinx.coroutines.flow.first

/**
 * Search: one big question in the middle of the page. Before you type, it offers what you're
 * likely after (recent searches, who you play at this hour, your artists, what you opened); while
 * you type, it finishes the name you're heading for, dim, and the keyboard's search key takes it.
 * Results lead with one clear answer, then plain rows.
 */
@Composable
internal fun SearchScene(
  state: SearchCoordinator.State,
  experience: ExperienceState,
  liked: List<Track>,
  playback: DaylightModel.Playback,
  focusRequester: FocusRequester,
  onQuery: (String) -> Unit,
  onSubmit: (String) -> Unit,
  onClose: () -> Unit,
  onPlay: (Track) -> Unit,
  onLibraryArtist: (LibraryArtist) -> Unit,
  onCard: (CatalogCard) -> Unit,
  artistResults: List<CatalogCard> = emptyList(),
  artistsLoading: Boolean = false,
  artistsFailed: Boolean = false,
  needsAccount: Boolean = false,
  /** No YouTube Music account to search with: said before anything is typed, with the way in. */
  signedOut: Boolean = false,
  onSignIn: () -> Unit = {},
  artistsEnabled: Boolean = false,
  loadLibraryArtist: suspend (LibraryArtist) -> Unit = {},
  requestInitialFocus: Boolean = false,
  onInitialFocusHandled: () -> Unit = {},
  catalog: DaylightModel.CatalogSearchUi = DaylightModel.CatalogSearchUi(),
  onKind: (SearchKind) -> Unit = {},
  onPlayArtist: (CatalogCard) -> Unit = {},
  recentSearches: List<String> = emptyList(),
  onSearched: (String) -> Unit = {},
  onForgetSearch: (String) -> Unit = {},
  onClearSearches: () -> Unit = {},
  usual: List<Pair<String, Int>> = emptyList(),
  opened: List<CatalogCard> = emptyList(),
  portraits: Map<String, String> = emptyMap(),
  loadPortrait: (String) -> Unit = {},
) {
  val c = LocalDaylightColors.current
  val keyboard = LocalSoftwareKeyboardController.current
  // Focus as soon as the field is placed, so the keyboard rises while the words do. Not before:
  // focusing asks every scrolling parent to bring the field into view, and asking before they're
  // placed throws from inside Compose, where it can't be caught.
  var fieldPlaced by remember { mutableStateOf(false) }
  var fieldFocused by remember { mutableStateOf(false) }
  LaunchedEffect(requestInitialFocus, focusRequester) {
    if (requestInitialFocus) {
      androidx.compose.runtime.snapshotFlow { fieldPlaced }.first { it }
      androidx.compose.runtime.withFrameNanos {}
      runCatching { focusRequester.requestFocus() }
      onInitialFocusHandled()
    }
  }
  var filterName by rememberSaveable { mutableStateOf(SearchKind.ALL.name) }
  val filter = SearchKind.valueOf(filterName)
  // Keep the model's typed search on the visible filter, including after a configuration change.
  LaunchedEffect(filter) { onKind(filter) }
  val results = rememberLazyListState()
  FoldSongMenusOnScroll(results)
  // Results arrive in stages (songs, then the top result, then artists…) and a lazy list keeps its
  // place on the row that was first, which would leave a late top result scrolled out of view.
  // Until the listener scrolls this query themself, the list stays at its top.
  val queryKey = SearchMatcher.normalize(state.query)
  var touched by remember { mutableStateOf(false) }
  LaunchedEffect(queryKey, filter) {
    touched = false
    results.scrollToItem(0)
  }
  LaunchedEffect(results) {
    // Only a drag counts: the list's own jumps back to the top scroll too. Reaching into the
    // results also puts the keyboard away, so they have the whole page.
    results.interactionSource.interactions.collect {
      if (it is androidx.compose.foundation.interaction.DragInteraction.Start) {
        touched = true
        keyboard?.hide()
      }
    }
  }
  val likedKeys = remember(liked) { liked.map(Track::key).toSet() }
  val queryBlank = state.query.isBlank()
  // Searching and then acting on a result is what makes a search worth remembering.
  val remembering = { if (!queryBlank) onSearched(state.query) }
  val play = { track: Track -> remembering(); onPlay(track) }
  val open = { card: CatalogCard -> remembering(); onCard(card) }
  val playArtist = { card: CatalogCard -> remembering(); onPlayArtist(card) }
  // Predictions: who you're likely after now, and the names a few letters can finish into.
  val hour = remember { java.time.LocalTime.now().hour }
  val playing = playback.current?.track
  val hints =
    remember(usual, playing?.artist, experience.artists, portraits) {
      artistHints(usual, playing, experience.artists, hour).map { it.copy(artwork = it.artwork ?: portraits[SearchMatcher.normalize(it.name)]) }
    }
  val pool =
    remember(recentSearches, hints, experience.artists, experience.history, experience.likes) {
      completionPool(recentSearches, hints, experience.artists, experience.history + experience.likes)
    }
  // All follows YouTube's own ranking, which knows what is popular: its songs in its order, falling
  // back to our matched list only until that arrives. Songs is our ranked song search.
  val allSongs = catalog.result.songs.takeIf { it.isNotEmpty() && catalog.kind == SearchKind.ALL }
  val tracks = if (filter == SearchKind.ALL) allSongs ?: state.tracks else state.tracks
  val bestArtist =
    remember(state.query, artistResults, filter) {
      if (filter == SearchKind.ARTISTS) SearchIntent.artist(state.query, artistResults) else null
    }
  // YouTube's top result leads All (an artist, album or playlist); otherwise its first song does.
  val topCollection = catalog.result.top?.takeIf { filter == SearchKind.ALL && catalog.kind == SearchKind.ALL }
  // The top result can arrive after the songs; a list still at its start shows it rather than
  // keeping the earlier first row anchored and the top result scrolled just out of view.
  LaunchedEffect(results, queryKey) {
    snapshotFlow { results.layoutInfo.visibleItemsInfo.firstOrNull()?.key }.collect {
      if (!touched && (results.firstVisibleItemIndex != 0 || results.firstVisibleItemScrollOffset != 0)) results.scrollToItem(0)
    }
  }
  val best =
    (if (filter == SearchKind.ALL) allSongs?.firstOrNull() else state.bestMatch)?.takeIf { candidate ->
      // YouTube's top result already leads; a second "best match" song would compete with it.
      bestArtist == null && topCollection == null && tracks.any { it.key == candidate.key }
    }
  val busy = state.loading || artistsLoading || catalog.loading
  // On a tablet the results run from the page's margin to margin, the query 80% wide as on a
  // phone. A phone gets nothing extra (gutter 0).
  val room = com.sh1vvy.daylight.next.design.room
  val gutter = room.heldGutter()
  val queryWidth = Modifier.fillMaxWidth(.8f)
  // Results run two or three across on a tablet (one grid line per lazy item, which arrives as one).
  val cols = room.rowColumns
  fun androidx.compose.foundation.lazy.LazyItemScope.cell(): Modifier = if (cols > 1) Modifier else arrive()
  Column(Modifier.fillMaxSize().testTag("search-scene")) {
    // The header sits straight on the page, under the sky: no surface. The search glyph flies in
    // from the button that opened it and lands beside the question.
    Column(Modifier.fillMaxWidth()) {
      Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
          androidx.compose.animation.AnimatedVisibility(
            busy,
            enter = androidx.compose.animation.fadeIn(tween(180, delayMillis = 200)),
            exit = androidx.compose.animation.fadeOut(tween(140)),
          ) {
            CircularProgressIndicator(Modifier.size(18.dp), color = c.muted, strokeWidth = 2.dp)
          }
        }
        Box(Modifier.size(48.dp).pressable(onClickLabel = "Close search", onClick = onClose).testTag("search-close"), contentAlignment = Alignment.Center) {
          Icon(Icons.Rounded.Close, "Close search", Modifier.size(24.dp), tint = c.text)
        }
      }
      // The field keeps its own text so fast typing never loses characters waiting on the model's
      // round trip; it takes the model's query only when that changes from outside (a cleared
      // search, a tapped suggestion).
      var field by remember { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
      // Everything typed here is sent in order, so the model's query trails the field by a few
      // characters while typing; only a query the field never sent is an outside change.
      val sent = remember { mutableSetOf<String>() }
      LaunchedEffect(state.query) {
        if (state.query != field.text && state.query !in sent) field = TextFieldValue(state.query, TextRange(state.query.length))
        if (state.query == field.text) sent.clear()
      }
      // The name you're probably typing, finished in the field's dim ink. Only while the caret is
      // at the end, so it never sits in the middle of an edit. It isn't part of the text until the
      // search key takes it.
      val guess = remember(field.text, field.selection, pool) { if (field.selection.collapsed && field.selection.end == field.text.length) completion(field.text, pool) else null }
      val rest = guess?.substring(field.text.length)
      fun send(text: String) {
        field = TextFieldValue(text, TextRange(text.length))
        if (text != state.query) {
          sent += text
          onQuery(text)
        }
      }
      // A keepsake's thinker sits over the query while you search (the space is kept whatever you type).
      com.sh1vvy.daylight.next.design.LocalKeepsake.current?.Charm(com.sh1vvy.daylight.next.design.KeepsakeSpot.SEARCH, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp).size(68.dp))
      BasicTextField(
        value = field,
        onValueChange = {
          // Enter from a hardware keyboard arrives as a new line: it searches, like the search key.
          if ('\n' in it.text) {
            val text = guess ?: field.text
            send(text)
            onSubmit(text)
            return@BasicTextField
          }
          val clean = it
          field = clean
          if (clean.text != state.query) {
            sent += clean.text
            onQuery(clean.text)
          }
        },
        modifier =
          queryWidth
            .align(Alignment.CenterHorizontally)
            .heightIn(min = 92.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { fieldFocused = it.isFocused }
            .onGloballyPositioned { fieldPlaced = true }
            // The dim completion is drawn by a visual transformation, which would otherwise be read
            // out (and seen by tests) as if it had been typed.
            .semantics { editableText = AnnotatedString(field.text) }
            .testTag("search-field"),
        textStyle = com.sh1vvy.daylight.next.design.DaylightText.searchQuery.copy(textAlign = TextAlign.Center, color = c.text),
        // Empty, the field's own caret would sit in the middle of the centred "Search"; the
        // placeholder draws its own after the word instead.
        cursorBrush = SolidColor(if (field.text.isEmpty()) Color.Transparent else c.sunText),
        maxLines = 2,
        visualTransformation = rest?.let { GhostCompletion(it, c.muted.copy(alpha = .55f)) } ?: VisualTransformation.None,
        // Names aren't words: the keyboard mustn't correct "sza" into "saw" behind the listener.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions =
          KeyboardActions(
            onSearch = {
              // The search key takes the finished name when one is showing, in its own spelling.
              val text = guess ?: field.text
              send(text)
              onSubmit(text)
            }
          ),
        decorationBox = { inner ->
          Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
            SearchPrompt(empty = field.text.isEmpty(), focused = fieldFocused)
            inner()
          }
        },
      )
      // A hairline under the query, 80% wide, feathered at both ends.
      Box(
        queryWidth
          .align(Alignment.CenterHorizontally)
          .height(1.dp)
          .background(Brush.horizontalGradient(listOf(c.text.copy(alpha = 0f), c.text.copy(alpha = .16f), c.text.copy(alpha = 0f))))
      )
    }
    // Filters come in under the hairline once there's something to filter; space is kept either
    // way, so the list never jumps when the first letter lands.
    androidx.compose.animation.AnimatedContent(
      !queryBlank,
      transitionSpec = { androidx.compose.animation.fadeIn(tween(150)) togetherWith androidx.compose.animation.fadeOut(tween(150)) },
      label = "search-filters",
    ) { typing ->
      if (typing) {
        val filters = SearchKind.entries.filter { artistsEnabled || it != SearchKind.ARTISTS }
        com.sh1vvy.daylight.next.design.DaylightChipRow(
          filters.map { it.title },
          filters.indexOf(filter),
          Modifier.fillMaxWidth().padding(horizontal = gutter).horizontalScroll(rememberScrollState(), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling()).padding(horizontal = Space.page).padding(top = 12.dp, bottom = 4.dp),
          tag = { "search-filter-${filters[it].title}" },
        ) { filterName = filters[it].name }
      } else Spacer(Modifier.fillMaxWidth().height(20.dp))
    }
    LazyColumn(
      Modifier.weight(1f)
        .fillMaxWidth()
        // Results fade into the filter row instead of being cut off by a hard edge.
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
          drawContent()
          drawRect(
            Brush.verticalGradient(0f to Color.Transparent, (20.dp.toPx() / size.height).coerceIn(0f, .2f) to Color.Black),
            blendMode = BlendMode.DstIn,
          )
        }
        .testTag("search-results"),
      state = results,
      // The top fade is 20dp; content starts below it, so at rest nothing sits inside the fade.
      flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(start = gutter, end = gutter, top = 22.dp, bottom = dockPadding()),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      // Now and then YouTube lets one through anyway; then the results speak for themselves.
      if (signedOut && queryBlank) item("signed-out", contentType = "status") { SignInLine(arrive(), onSignIn) }
      if (queryBlank)
        searchSuggestions(
          recentSearches,
          hints,
          experience.artists,
          opened,
          onQuery = { onQuery(it) },
          onForget = onForgetSearch,
          onClear = onClearSearches,
          onLibraryArtist = onLibraryArtist,
          loadArtist = loadLibraryArtist,
          onCard = onCard,
          loadPortrait = loadPortrait,
          columns = room.rowColumns,
        )
      else {
        state.correctedQuery?.let { corrected ->
          item("correction", contentType = "status") {
            Text("Results for $corrected", arrive().padding(horizontal = Space.page).padding(bottom = 12.dp), color = c.muted, style = SearchVoice.copy(fontSize = 15.sp))
          }
        }
        if (state.failed)
          item("search-error", contentType = "status") {
            if (needsAccount) SignInLine(arrive(), onSignIn)
            else StatusLine(if (state.tracks.isNotEmpty()) "Showing saved matches" else "Couldn’t reach YouTube Music", arrive()) { onSubmit(state.query) }
          }
        if (filter == SearchKind.ARTISTS && artistsFailed && !(needsAccount && state.failed))
          item("artist-search-error", contentType = "status") { if (needsAccount) SignInLine(arrive(), onSignIn) else StatusLine("Couldn’t refresh artist matches.", arrive()) { onSubmit(state.query) } }
        topCollection?.let { card ->
          item("top-result", contentType = "best-match") {
            Column(arrive().padding(bottom = 18.dp)) {
              if (card.kind == "artist") TopArtist(card, { open(card) }) { playArtist(card) }
              else TopCollection(card) { open(card) }
            }
          }
        }
        bestArtist?.let { artist ->
          item("best-artist-match", contentType = "best-match") {
            Box(arrive().padding(bottom = 18.dp).testTag("best-artist-match")) { TopArtist(artist, { open(artist) }) { playArtist(artist) } }
          }
        }
        if (filter == SearchKind.ALL || filter == SearchKind.SONGS) {
          best?.let { track ->
            item("best-match", contentType = "best-match") { Box(arrive()) { SearchBestMatch(track, playback.connected) { play(track) } } }
          }
        }
        if (filter == SearchKind.ARTISTS) {
          val others = artistResults.filterNot { it.id == bestArtist?.id }.take(12)
          if (others.isNotEmpty()) item("artists-heading", contentType = "heading") { SearchHeading("Artists", arrive().padding(top = 8.dp, bottom = 6.dp)) }
          run { rowGrid(others, cols, { _, it -> "catalog-artists:${it.id}" }, "collection", line = { arrive() }) { _, card -> Box(cell()) { CollectionRow(card) { open(card) } } } }
        }
        if (filter == SearchKind.ALL || filter == SearchKind.SONGS) {
          val remaining = tracks.filterNot { it.key == best?.key }
          if (remaining.isNotEmpty() && filter == SearchKind.ALL)
            item("songs-heading", contentType = "heading") { SearchHeading("Songs", arrive().padding(top = 10.dp, bottom = 6.dp)) }
          run {
            rowGrid(remaining, cols, { index, track -> "$index:${track.key}" }, "song", line = { arrive() }) { index, track ->
              Box(cell()) { MusicSongRow(track, track.key in likedKeys, playback, play, "search:$index:${track.key}") }
            }
          }
        }
        // Videos: music videos only here, marked as such. They play their own audio.
        if (filter == SearchKind.VIDEOS)
          run {
            rowGrid(catalog.result.songs, cols, { i, t -> "video:$i:${t.key}" }, "song", line = { arrive() }) { index, track ->
              Box(cell()) { MusicSongRow(track, track.key in likedKeys, playback, play, "search-video:$index:${track.key}") }
            }
          }
        // Albums and playlists: the filter's full list, or a short section of each on All.
        val sections =
          when (filter) {
            SearchKind.ALBUMS -> listOf("Albums" to catalog.result.cards)
            SearchKind.PLAYLISTS -> listOf("Playlists" to catalog.result.cards)
            SearchKind.ALL ->
              listOf(
                "Artists" to catalog.result.cards.filter { it.kind == "artist" && it.id != topCollection?.id }.take(3),
                "Albums" to catalog.result.cards.filter { it.kind == "album" && it.id != topCollection?.id }.take(3),
                "Playlists" to catalog.result.cards.filter { it.kind == "playlist" && it.id != topCollection?.id }.take(3),
              )
            else -> emptyList()
          }
        sections.forEach { (title, cards) ->
          if (cards.isNotEmpty()) {
            if (filter == SearchKind.ALL)
              item("collections-heading:$title", contentType = "heading") { SearchHeading(title, arrive().padding(top = 22.dp, bottom = 6.dp)) }
            run { rowGrid(cards, cols, { _, it -> "collection:${it.id}" }, "collection", line = { arrive() }) { _, card -> Box(cell()) { CollectionRow(card) { open(card) } } } }
          }
        }
        val catalogEmpty = catalog.result.songs.isEmpty() && catalog.result.cards.isEmpty()
        val noVisible =
          when (filter) {
            SearchKind.ARTISTS -> artistResults.isEmpty()
            SearchKind.ALL -> tracks.isEmpty() && artistResults.isEmpty() && catalogEmpty && catalog.result.top == null
            SearchKind.SONGS -> tracks.isEmpty()
            else -> catalogEmpty
          }
        val stillLoading =
          when (filter) {
            SearchKind.SONGS -> state.loading
            SearchKind.ARTISTS -> artistsLoading
            SearchKind.ALL -> state.loading || artistsLoading || catalog.loading
            else -> catalog.loading
          }
        if (filter in setOf(SearchKind.VIDEOS, SearchKind.ALBUMS, SearchKind.PLAYLISTS) && catalog.failed && !(needsAccount && state.failed))
          item("catalog-error", contentType = "status") { if (needsAccount) SignInLine(arrive(), onSignIn) else StatusLine("Couldn’t load these results.", arrive()) { onSubmit(state.query) } }
        if (noVisible && !stillLoading && !state.failed && !catalog.failed && !(filter == SearchKind.ARTISTS && artistsFailed))
          item("no-results", contentType = "empty") { QuietLine("Nothing for “${state.query.trim()}” yet. Try a song or an artist’s name.", arrive()) }
      }
    }
  }
}

/** A centred, quiet sentence where results would be. */
/**
 * The empty field's prompt: the search glyph (the one that flew in from the button) beside a dim
 * "Search", centred as one, with a Sun caret after the word while the field has focus. The word is
 * sung once as search opens, like a lyric line's fill. Once a
 * letter is typed the word and glyph step back (glyph token) and the field's own caret takes over.
 * The glyph stays composed while hidden so it can fly home when search closes.
 */
@Composable
private fun SearchPrompt(empty: Boolean, focused: Boolean) {
  val c = LocalDaylightColors.current
  val shown by androidx.compose.animation.core.animateFloatAsState(if (empty) 1f else 0f, tween(140), label = "search-prompt")
  val blink = androidx.compose.animation.core.rememberInfiniteTransition(label = "search-caret")
  val caret by
    blink.animateFloat(
      1f,
      0f,
      androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.keyframes {
          durationMillis = 1000
          1f at 0
          1f at 499
          0f at 500
          0f at 999
        }
      ),
      label = "search-caret-blink",
    )
  Row(
    Modifier.graphicsLayer {
      alpha = shown
      val scale = .85f + .15f * shown
      scaleX = scale
      scaleY = scale
    },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(44.dp).searchGlyph(), contentAlignment = Alignment.Center) {
      Icon(Icons.Rounded.Search, null, Modifier.size(34.dp), tint = c.muted)
    }
    Spacer(Modifier.width(6.dp))
    SungWord("Search", c.muted.copy(alpha = .5f), c.muted.copy(alpha = .85f))
    Box(
      Modifier.padding(start = 3.dp)
        .size(2.dp, 48.dp)
        .graphicsLayer { alpha = if (focused && empty) caret else 0f }
        .background(c.sunText)
    )
  }
}

/**
 * A word filled once like an active lyric line: a feathered front sweeps across it from [dim] to
 * [lit] and it stays lit. Soft and slight, no haptics; shown lit at once with reduced motion.
 */
@Composable
private fun SungWord(word: String, dim: Color, lit: Color) {
  val reduced = com.sh1vvy.daylight.next.design.LocalReducedMotion.current
  val sweep = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    // Waits for the glyph to land beside it, then fills at an unhurried, sung pace.
    sweep.animateTo(1f, tween(900, delayMillis = 260, easing = androidx.compose.animation.core.FastOutSlowInEasing))
  }
  var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
  val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }
  Text(
    word,
    Modifier.drawWithContent {
      drawContent()
      val l = layout ?: return@drawWithContent
      val p = sweep.value
      if (p <= 0f) return@drawWithContent
      // The front runs past the end by the feather's width, so the last letter fills completely.
      val front = (size.width + edge) * p
      clipRect(right = front) {
        drawText(l, brush = Brush.horizontalGradient(listOf(lit, lit.copy(alpha = 0f)), front - edge, front))
      }
    },
    style = com.sh1vvy.daylight.next.design.DaylightText.searchQuery,
    color = dim,
    maxLines = 1,
    onTextLayout = { layout = it },
  )
}

@Composable
private fun QuietLine(text: String, modifier: Modifier) {
  Text(
    text,
    modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 30.dp),
    textAlign = TextAlign.Center,
    color = LocalDaylightColors.current.muted,
    style = SearchVoice.copy(fontSize = 17.sp, lineHeight = 24.sp),
  )
}

/** YouTube Music turns away searches without an account, so this says so and opens sign-in. */
@Composable
private fun SignInLine(modifier: Modifier, onSignIn: () -> Unit) =
  StatusLine("YouTube Music search works once you’re signed in.", modifier, "Sign in", onSignIn)

/** Something went wrong: say so plainly, with a way to try again. */
@Composable
private fun StatusLine(text: String, modifier: Modifier, action: String = "Try again", onRetry: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(modifier.fillMaxWidth().padding(start = Space.page, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f), style = SearchVoice.copy(fontSize = 15.sp), color = c.muted)
    Text(
      action,
      Modifier.pressable(onClickLabel = action, onClick = onRetry).padding(12.dp),
      style = SearchVoice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
      color = c.sunText,
    )
  }
}

/** An album, playlist or artist result: its shape says which. */
@Composable
private fun CollectionRow(card: CatalogCard, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val artist = card.kind == "artist"
  val shape = if (artist) DaylightShape.Sun else RoundedCornerShape(9.dp)
  Row(
    Modifier.fillMaxWidth()
      .pressable(onClickLabel = "Open ${card.title}", onClick = onClick)
      .padding(horizontal = Space.page, vertical = 6.dp)
      .testTag("search-collection"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val scale = com.sh1vvy.daylight.next.design.room.rowScale
    AsyncImage(
      card.artwork?.let { artworkAt(it, 160) },
      null,
      Modifier.size(52.dp * scale).morphOrClip(morphKeyOf(card), shape).background(c.surface),
      contentScale = ContentScale.Crop,
    )
    Column(Modifier.weight(1f).padding(start = 14.dp * scale)) {
      Text(card.title, style = SearchVoice.copy(fontSize = 16.sp * scale, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      val what =
        card.subtitle.ifBlank {
          when (card.kind) {
            "artist" -> "Artist"
            "album" -> "Album"
            else -> "Playlist"
          }
        }
      Text(what, style = SearchVoice.copy(fontSize = 14.sp * scale), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** An album or playlist as the top result: its cover large, its name beside it. */
@Composable
private fun TopCollection(card: CatalogCard, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val shape = DaylightShape.pane(112.dp)
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Open ${card.title}", onClick = onClick).padding(horizontal = Space.page).testTag("top-collection"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    AsyncImage(
      card.artwork?.let { artworkAt(it, 400) },
      null,
      Modifier.size(112.dp).morphOrClip(morphKeyOf(card), shape).background(c.surface),
      contentScale = ContentScale.Crop,
    )
    Column(Modifier.weight(1f).padding(start = 18.dp)) {
      Text(card.title, style = SearchVoice.copy(fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-.5).sp), color = c.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
      if (card.subtitle.isNotBlank())
        Text(card.subtitle, Modifier.padding(top = 4.dp), style = SearchVoice.copy(fontSize = 14.sp), color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** The song the query most likely means: its cover, its name, and a round play button. */
@Composable
private fun SearchBestMatch(track: Track, enabled: Boolean, onPlay: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth()
      .padding(bottom = 16.dp)
      .pressable(enabled = enabled, onClickLabel = "Play ${track.title}", onClick = onPlay)
      .padding(horizontal = Space.page)
      .testTag("best-match"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Artwork(track, Modifier.size(112.dp).clip(DaylightShape.pane(112.dp)), detail = true)
    Column(Modifier.weight(1f).padding(start = 18.dp, end = 10.dp)) {
      Text(stageTitle(track.title), style = SearchVoice.copy(fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-.5).sp), color = c.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
      Text(track.artist, Modifier.padding(top = 4.dp), style = SearchVoice.copy(fontSize = 15.sp), color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    PlayDot("Play ${track.title}", onPlay)
  }
}

/** One round play button in the page's accent, softly lit. */
@Composable
private fun PlayDot(label: String, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    Modifier.size(52.dp).glow(c.accent, alpha = .35f, spread = .8f).background(c.accent, DaylightShape.Sun).pressable(onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(28.dp), tint = if (c.accent.luminance() > .45f) Color(0xFF14110F) else Color.White)
  }
}

/** An artist as the top result: a large Sun portrait, the name condensed and big, and a play button. */
@Composable
private fun TopArtist(card: CatalogCard, onClick: () -> Unit, onPlay: (() -> Unit)?) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Open ${card.title}", onClick = onClick).padding(horizontal = Space.page).testTag("top-artist"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    AsyncImage(
      card.artwork?.let { artworkAt(it, 512) },
      null,
      Modifier.size(112.dp).morphOrClip(morphKeyOf(card), DaylightShape.Sun).background(c.surface),
      contentScale = ContentScale.Crop,
    )
    Column(Modifier.weight(1f).padding(start = 18.dp, end = 10.dp)) {
      Text(
        card.title,
        style = com.sh1vvy.daylight.next.design.DaylightText.artistName.copy(fontSize = 38.sp, lineHeight = 38.sp),
        color = c.text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text("Artist", Modifier.padding(top = 2.dp), style = SearchVoice.copy(fontSize = 14.sp), color = c.muted)
    }
    if (onPlay != null) PlayDot("Play ${card.title}", onPlay)
  }
}

@Composable
internal fun MusicSongRow(
  track: Track,
  liked: Boolean,
  playback: DaylightModel.Playback,
  onPlay: (Track) -> Unit,
  menuId: String,
  inset: androidx.compose.ui.unit.Dp = Space.page,
) {
  val c = LocalDaylightColors.current
  val current = playback.current?.track?.key == track.key
  Column {
  Row(
    Modifier.fillMaxWidth()
      .pressable(enabled = playback.connected, onClickLabel = "Play ${track.title}", onLongClickLabel = "More for ${track.title}", onLongClick = rememberSongMenuOpener(menuId)) { onPlay(track) }
      .padding(start = inset, end = (inset - 14.dp).coerceAtLeast(0.dp), top = 6.dp, bottom = 6.dp)
      .testTag("track-${track.key}"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // A size up on a tablet (rowScale), where rows sit two or three across.
    val scale = com.sh1vvy.daylight.next.design.room.rowScale
    Artwork(track, Modifier.size(52.dp * scale).clip(RoundedCornerShape(9.dp * scale)))
    Column(Modifier.weight(1f).padding(start = 14.dp * scale, end = 4.dp)) {
      Text(
        track.title,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = SearchVoice.copy(fontSize = 16.sp * scale, fontWeight = FontWeight.Medium),
        color = if (current) c.sunText else c.text,
      )
      Text(
        // Music videos are kept and play their own audio; say so, as the canary did.
        if (track.isMusicVideo) "Video · ${track.artist}" else track.artist,
        Modifier.padding(top = 2.dp),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = SearchVoice.copy(fontSize = 14.sp * scale),
        color = c.muted,
      )
    }
    SongMenuButton(menuId, track.title)
  }
  SongMenu(menuId, track, liked)
  }
}

/**
 * The side inset that brings a full-width list's rows in to the page's margin on a big screen (rows
 * keep their own phone padding inside it), or holds them to [max] in the middle when given one
 * (a reading column). Zero on a phone, so nothing there moves.
 */
internal fun Room.heldGutter(max: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Infinity): androidx.compose.ui.unit.Dp =
  if (!roomy) 0.dp else maxOf(margin - Space.page, (width - max) / 2)
