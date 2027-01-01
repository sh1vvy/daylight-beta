// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.ui.layout.positionInRoot

import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.design.fadeUnder
import com.sh1vvy.daylight.player.trackSwipe
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

private sealed interface SpaceRoute {
  data object Root : SpaceRoute

  data object Search : SpaceRoute

  /**
   * Replay; [lastWeek] opens it on the week before (Home's Rediscover shows that one on Mon/Tue).
   * [visit] tells one opening from the next, so each starts at the top.
   */
  data class Replay(val lastWeek: Boolean = false, val visit: Long = System.currentTimeMillis()) : SpaceRoute

  data class Collection(val card: CatalogCard) : SpaceRoute

  data class LibraryArtist(val id: String) : SpaceRoute

  /** [artwork] is the photo on what was tapped, so the page opens with it before the profile loads. */
  data class PublicArtist(val id: String, val name: String, val artwork: String? = null) : SpaceRoute

  /** Settings, or one of its inner pages; each grows out of the tile or row that opened it. */
  data class Settings(val section: SettingsSection = SettingsSection.MAIN) : SpaceRoute
}

/** The tile key a page opens out of (see CardReveal), for the pages that open from a tile. */
private fun cardKeyOf(route: SpaceRoute): String? =
  when (route) {
    is SpaceRoute.Collection -> morphKeyOf(route.card)
    is SpaceRoute.PublicArtist -> "cover:${route.id}"
    is SpaceRoute.Settings -> route.section.cardKey
    else -> null
  }

// Navigation stores only public catalog identity; credentials and playback URLs never enter UI
// state.
private val SpaceRoutesSaver =
  listSaver<List<SpaceRoute>, String>(
    save = { routes ->
      routes.map { route ->
        val parts =
          when (route) {
            SpaceRoute.Root -> listOf("root")
            SpaceRoute.Search -> listOf("search")
            is SpaceRoute.Replay -> listOf("replay", if (route.lastWeek) "last" else "", route.visit.toString())
            is SpaceRoute.LibraryArtist -> listOf("liked-artist", route.id)
            is SpaceRoute.PublicArtist -> listOf("artist", route.id, route.name, route.artwork.orEmpty())
            is SpaceRoute.Settings -> listOf("settings", route.section.key)
            is SpaceRoute.Collection ->
              route.card.let {
                listOf(
                  "collection",
                  it.id,
                  it.title,
                  it.subtitle,
                  it.artwork.orEmpty(),
                  it.browseId.orEmpty(),
                  it.kind,
                  it.params.orEmpty(),
                )
              }
          }
        parts.joinToString("|") { Uri.encode(it) }
      }
    },
    restore = { saved ->
      saved
        .mapNotNull { encoded ->
          val parts = encoded.split('|').map(Uri::decode)
          when (parts.firstOrNull()) {
            "root" -> SpaceRoute.Root
            "search" -> SpaceRoute.Search
            "replay" -> SpaceRoute.Replay(parts.getOrNull(1) == "last", parts.getOrNull(2)?.toLongOrNull() ?: 0L)
            "liked-artist" -> parts.getOrNull(1)?.let(SpaceRoute::LibraryArtist)
            "settings" -> SpaceRoute.Settings(SettingsSection.of(parts.getOrNull(1)))
            "artist" -> if (parts.size >= 3) SpaceRoute.PublicArtist(parts[1], parts[2], parts.getOrNull(3)?.ifBlank { null }) else null
            "collection" ->
              if (parts.size >= 7)
                SpaceRoute.Collection(
                  CatalogCard(
                    parts[1],
                    parts[2],
                    parts[3],
                    parts[4].ifBlank { null },
                    browseId = parts[5].ifBlank { null },
                    kind = parts[6],
                    params = parts.getOrNull(7)?.ifBlank { null },
                  )
                )
              else null
            else -> null
          }
        }
        .takeIf { it.firstOrNull() == SpaceRoute.Root } ?: listOf(SpaceRoute.Root)
    },
  )

@Composable
fun DaylightAppScene(model: DaylightModel) {
  val theme by model.theme.collectAsStateWithLifecycle()
  val experience by model.experience.collectAsStateWithLifecycle()
  val reduced = remember { !ValueAnimator.areAnimatorsEnabled() }
  val context = LocalContext.current
  val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
  val signIn = { login.launch(Intent(context, YouTubeSignInActivity::class.java)) }
  DaylightTheme(if (experience.welcome) DaylightMode.NIGHT.key else theme) {
    Box(Modifier.fillMaxSize()) {
      if (!experience.ready) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
      else if (experience.welcome) Welcome(signIn, { model.guest() }, reduced)
      else SpaceShell(model, theme, reduced, signIn)
      // A fresh launch opens in the splash's colour and dawns out of it (Dawn.kt).
      if (Dawn.pending) DawnOverlay(experience.ready, reduced) { Dawn.pending = false }
    }
  }
}

@Composable
private fun SpaceShell(
  model: DaylightModel,
  theme: String,
  reduced: Boolean,
  onSignIn: () -> Unit,
) {
  val experience by model.experience.collectAsStateWithLifecycle()
  val playback by model.playback.collectAsStateWithLifecycle()
  val liked by model.likes.collectAsStateWithLifecycle()
  val downloads by model.downloads.collectAsStateWithLifecycle()
  val search by model.search.collectAsStateWithLifecycle()
  val artistSearch by model.artistSearch.collectAsStateWithLifecycle()
  val catalogSearch by model.catalogSearch.collectAsStateWithLifecycle()
  val because by model.becauseYouPlay.collectAsStateWithLifecycle()
  val recents by model.recents.collectAsStateWithLifecycle()
  val homeSeed by model.homeSeed.collectAsStateWithLifecycle()
  val listens by model.listens.collectAsStateWithLifecycle()
  val spotifyPlaylists by model.spotifyPlaylists.collectAsStateWithLifecycle()
  // Search's "Right now" artists read the whole log (Last.fm history included): worked out in the
  // background whenever it changes, so opening search never waits on it.
  val usualArtists by androidx.compose.runtime.produceState(emptyList<Pair<String, Int>>(), listens) {
    val now = java.time.ZonedDateTime.now()
    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { usualArtists(listens, now.zone, now.hour) }
  }
  val weekMinutes by model.weekMinutes.collectAsStateWithLifecycle()
  val ownListens by model.ownListens.collectAsStateWithLifecycle()
  val replayBook by model.replayBook.collectAsStateWithLifecycle()
  val building by model.lastFmImport.collectAsStateWithLifecycle()
  val charts by model.charts.collectAsStateWithLifecycle()
  val stations by model.stations.collectAsStateWithLifecycle()
  val fmHeadlines by model.headlines.collectAsStateWithLifecycle()
  val fmKnown by model.knownKeys.collectAsStateWithLifecycle()
  val homeLine by model.homeLine.collectAsStateWithLifecycle()
  val collections by model.collections.collectAsStateWithLifecycle()
  val homeLinePending by model.homeLinePending.collectAsStateWithLifecycle()
  val weather by model.weather.collectAsStateWithLifecycle()
  val weatherAsked by model.weatherAsked.collectAsStateWithLifecycle()
  val artistScreen by model.artist.collectAsStateWithLifecycle()
  val recentSearches by model.recentSearches.collectAsStateWithLifecycle()
  val portraits by model.portraits.collectAsStateWithLifecycle()
  val stageTaste by model.stageTaste.collectAsStateWithLifecycle()
  val genres by model.genres.collectAsStateWithLifecycle()
  val stageOrder by model.stageOrder.collectAsStateWithLifecycle()
  // The page the app opens on (Settings → Open on); back from the other two returns to it.
  val startOnDiscover by model.startOnDiscover.collectAsStateWithLifecycle()
  // Offline, the app keeps to what's on the phone: Home and Library, with Discover and search away.
  val online by model.online.collectAsStateWithLifecycle()
  val phone by model.onPhone.collectAsStateWithLifecycle()
  val start = if (startOnDiscover && online) Destination.DISCOVER else Destination.HOME
  var destination by rememberSaveable { mutableStateOf(start) }
  var librarySection by rememberSaveable { mutableIntStateOf(0) }
  // On Library, every playlist not saved yet is fetched quietly, top first, after the page's own covers.
  LaunchedEffect(destination, experience.playlists) {
    if (destination != Destination.LIBRARY) return@LaunchedEffect
    kotlinx.coroutines.delay(1_500)
    model.warmCollections(experience.playlists.mapNotNull { it.browseId }.filterNot { it.startsWith("VLRDPN") })
  }
  var routes by
    rememberSaveable(stateSaver = SpaceRoutesSaver) {
      mutableStateOf(listOf<SpaceRoute>(SpaceRoute.Root))
    }
  val route = routes.last()
  val searching = route == SpaceRoute.Search
  var focusSearch by remember { mutableStateOf(false) }
  var routeAccount by rememberSaveable { mutableStateOf(experience.profile?.id) }
  val scope = rememberCoroutineScope()
  val host = remember { PlayerHost(scope) }
  val collapse = rememberMiniCollapse()
  val tipContext = LocalContext.current
  remember { true.also { com.sh1vvy.daylight.next.design.Tips.load(tipContext) } }
  // An artist page's play buttons (the hero's, the Latest tile's) sit low on the screen; the mini
  // player tucks into its orb beside the dock there so the two don't crowd each other.
  val artistPage = route is SpaceRoute.PublicArtist
  val toasts = remember { ToastState() }
  val keyboard = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val searchFocus = remember { FocusRequester() }
  val ime = WindowInsets.ime.getBottom(LocalDensity.current) > 0
  val states = rememberSaveableStateHolder()
  LaunchedEffect(route) {
    when (val current = route) {
      is SpaceRoute.PublicArtist -> model.openArtist(current.id, current.name)
      is SpaceRoute.Collection ->
        if (current.card.kind == "category") model.openCategory(current.card)
        else if (current.card.id != LIKED_ID && current.card.id != DOWNLOADS_ID) current.card.browseId?.let(model::openCollection)
      else -> Unit
    }
  }
  LaunchedEffect(model) { model.messages.collect { toasts.show(it) } }
  LaunchedEffect(experience.error) { experience.error?.let { toasts.show(it, "Retry") { model.refresh() } } }
  LaunchedEffect(playback.current?.id) {
    if (playback.current == null && host.visible) host.close(reduced)
  }
  // A widget's tap opens the player, once the restored song is there to show.
  val playerRequest by model.playerRequest.collectAsStateWithLifecycle()
  LaunchedEffect(playerRequest, playback.current != null) {
    if (playerRequest && playback.current != null) {
      host.open(reduced)
      model.playerRequest.value = false
    }
  }
  LaunchedEffect(experience.profile?.id) {
    if (routeAccount != experience.profile?.id) {
      routes = listOf(SpaceRoute.Root)
      routeAccount = experience.profile?.id
    }
  }
  fun hideKeyboard() {
    keyboard?.hide()
    focus.clearFocus()
  }
  fun back() {
    focusSearch = false
    hideKeyboard()
    // Back from Replay returns to where it was opened, so its ring and word can fly home.
    ReplayDoor.homeward = true
    if (routes.size > 1) routes = routes.dropLast(1) else destination = start
  }
  BackHandler(host.visible || (routes.size <= 1 && destination != start)) {
    if (host.visible) host.close(reduced) else back()
  }
  // Pages: the stack is one seekable transition, so the back gesture drives it. The page follows
  // the thumb and the one beneath (kept exactly as it was) rises behind it; letting go past the
  // system's threshold finishes the way back, otherwise it settles where it was.
  val screen = Triple(routes.size, route, destination)
  val stack = remember { SeekableTransitionState(screen) }
  LaunchedEffect(screen) { if (stack.targetState != screen || stack.currentState != screen) stack.animateTo(screen) }
  // A page taken off the stack forgets its saved state (scroll, a playlist's filter, search's chip)
  // once the way back has settled, so opening it again starts fresh; pages still in the stack keep
  // theirs for when you return to them.
  val savedPages = remember { mutableSetOf<String>() }
  // Watched rather than read here: the shell isn't built again each time the stack settles.
  LaunchedEffect(stack) {
    snapshotFlow { stack.currentState to stack.targetState }.collect { (current, target) ->
      if (current != target) return@collect
      val live = routes.mapNotNull(::stateKey).toSet()
      savedPages.filterNot { it in live }.forEach { states.removeState(it); savedPages -= it }
      savedPages += live
    }
  }
  // Whether search's button shows: only over the tabs, with no page coming or going.
  val searchVisible by remember(stack) {
    derivedStateOf { stack.currentState.second == SpaceRoute.Root && stack.targetState.second == SpaceRoute.Root }
  }
  // Whether the stack is going deeper right now (a page opening rather than closing), including
  // when a new page at the same depth is opened before the previous one finished closing to Root.
  val routeForward = remember(stack) {
    {
      stack.targetState.first > stack.currentState.first ||
        (stack.targetState.first == stack.currentState.first &&
          stack.targetState.second != stack.currentState.second &&
          stack.targetState.second != SpaceRoute.Root)
    }
  }
  val routeDepths = remember(stack) { { stack.currentState.first to stack.targetState.first } }
  // How far a back gesture has been drawn (-1 when none is held), for the floating chrome's colour.
  var backProgress by remember { mutableFloatStateOf(-1f) }
  // Discover on daylight.fm: the page is lit by the station on the dial, like an album page.
  var fmLit by remember { mutableStateOf(false) }
  fun fmKey(route: SpaceRoute) = "fm".takeIf { fmLit && route == SpaceRoute.Root && destination == Destination.DISCOVER }
  // daylight.fm's page has its own play button low on the screen too, and the station is the
  // picture: the mini player stays tucked there, as on an artist page.
  val fmPage = fmKey(route) != null
  LaunchedEffect(artistPage, fmPage) { collapse.hold(artistPage || fmPage) }
  PredictiveBackHandler(!host.visible && routes.size > 1) { progress ->
    val previous = Triple(routes.size - 1, routes[routes.size - 2], destination)
    try {
      progress.collect { event ->
        backProgress = event.progress
        stack.seekTo(event.progress, previous)
      }
      backProgress = -1f
      com.sh1vvy.daylight.next.design.Tips.learnt(com.sh1vvy.daylight.next.design.Tip.BACK)
      back()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      backProgress = -1f
      // The gesture's coroutine is already cancelled here, so the settle back runs outside it;
      // otherwise it stops at once and leaves the page beneath laid over this one, taking touches.
      kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { stack.animateTo(screen) }
      throw cancelled
    }
  }
  // The first page opened leans back a little, as the back gesture would draw it, and springs
  // home: that's how you leave it.
  LaunchedEffect(routes.size) {
    if (routes.size < 2 || reduced || !com.sh1vvy.daylight.next.design.Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.BACK)) return@LaunchedEffect
    snapshotFlow { stack.currentState == stack.targetState && stack.currentState.first > 1 }.first { it }
    kotlinx.coroutines.delay(1_100)
    if (host.visible || !com.sh1vvy.daylight.next.design.Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.BACK)) return@LaunchedEffect
    com.sh1vvy.daylight.next.design.Tips.show(com.sh1vvy.daylight.next.design.Tip.BACK)
    val here = stack.currentState
    val previous = Triple(routes.size - 1, routes[routes.size - 2], destination)
    val lean = androidx.compose.animation.core.Animatable(0f)
    kotlinx.coroutines.coroutineScope {
      val follow = launch { snapshotFlow { lean.value }.collect { stack.seekTo(it, previous) } }
      lean.animateTo(.03f, tween(600, easing = CubicBezierEasing(.3f, 0f, .2f, 1f)))
      kotlinx.coroutines.delay(260)
      lean.animateTo(0f, spring(.8f, 260f))
      follow.cancel()
    }
    stack.animateTo(here)
    // Said only on that page.
    try { kotlinx.coroutines.awaitCancellation() } finally { com.sh1vvy.daylight.next.design.Tips.quiet(com.sh1vvy.daylight.next.design.Tip.BACK) }
  }
  // A page already in the stack is gone back to, not opened again: two copies would share its
  // state key (Artist → album → the same artist from the player crashed on exactly that).
  fun push(next: SpaceRoute) {
    val key = stateKey(next)
    val at = if (key == null) -1 else routes.indexOfFirst { stateKey(it) == key }
    routes = if (at >= 0) routes.take(at + 1) else routes + next
  }
  fun openSearch() {
    focusSearch = true
    if (route != SpaceRoute.Search) push(SpaceRoute.Search)
    // Search opens fresh: the last visit's query and results don't come back with it.
    if (route != SpaceRoute.Search && search.query.isNotEmpty()) model.search("", true)
  }
  fun openCard(value: CatalogCard) {
    value.track?.let {
      model.playRadio(it)
      return
    }
    hideKeyboard()
    model.opened(value)
    if (value.kind == "artist") {
      value.browseId
        ?.takeIf { it.matches(Regex("UC[A-Za-z0-9_-]{22}")) }
        ?.let { push(SpaceRoute.PublicArtist(it, value.title, value.artwork)) }
      return
    }
    if (value.browseId != null) {
      if (value.kind == "category") model.openCategory(value)
      push(SpaceRoute.Collection(value))
    }
  }
  fun openLibraryArtist(value: LibraryArtist) {
    hideKeyboard()
    // A real artist (a channel) opens their page, where your liked songs lead as "Your favourites";
    // an artist known only from your likes opens the list of those songs.
    routes =
      routes +
        if (value.id.matches(Regex("UC[A-Za-z0-9_-]{22}"))) SpaceRoute.PublicArtist(value.id, value.name, value.artwork)
        else SpaceRoute.LibraryArtist(value.id)
  }
  // The dock answers the touch at once: its highlight moves on this frame, and the page swaps a
  // couple of frames later, so building a page (heaviest the first time) never holds the dock up.
  var dockSelection by remember { mutableStateOf(destination) }
  LaunchedEffect(destination) { dockSelection = destination }
  fun select(next: Destination) {
    hideKeyboard()
    focusSearch = false
    // Leaving Replay for another tab: its ring and word have nowhere to land there, so it goes quietly.
    ReplayDoor.homeward = next == destination
    dockSelection = next
    scope.launch {
      androidx.compose.runtime.withFrameNanos {}
      androidx.compose.runtime.withFrameNanos {}
      // Tapping the current destination again returns to its top.
      routes = listOf(SpaceRoute.Root)
      destination = next
    }
  }
  LaunchedEffect(online) { if (!online && destination == Destination.DISCOVER) select(Destination.HOME) }
  val playing = playback.current != null
  SideEffect { collapse.present = playing }
  // Once something is playing, the mini player shows its tuck by itself, once.
  LaunchedEffect(playing, host.visible) {
    if (!playing || host.visible || reduced || !com.sh1vvy.daylight.next.design.Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.TUCK)) return@LaunchedEffect
    kotlinx.coroutines.delay(2_500)
    if (collapse.value != 0f || !com.sh1vvy.daylight.next.design.Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.TUCK)) return@LaunchedEffect
    com.sh1vvy.daylight.next.design.Tips.show(com.sh1vvy.daylight.next.design.Tip.TUCK)
    collapse.demonstrate()
  }
  // Under the Daylight theme the whole app sits beneath the living sky (or a keepsake's backdrop).
  val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
  val underSky = (DaylightMode.of(theme) == DaylightMode.DAYLIGHT || keepsake != null) && !experience.welcome
  val searchSlots = remember { SearchSlots() }
  var shellOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
  val pageLight = remember { PageLight() }
  // What a page in the stack shows, whether it's in the transition or held covered below it.
  val pageBody: @Composable (SpaceRoute, Destination) -> Unit = { visibleRoute, visibleDestination ->
    // Home and collections draw under the status bar themselves; other pages start below it.
    val edgeToEdge =
      visibleRoute == SpaceRoute.Root || visibleRoute is SpaceRoute.Collection || visibleRoute is SpaceRoute.PublicArtist || visibleRoute is SpaceRoute.Replay ||
        visibleRoute is SpaceRoute.Settings
    Box(if (edgeToEdge) Modifier.fillMaxSize() else Modifier.fillMaxSize().statusBarsPadding()) {
    when (visibleRoute) {
      SpaceRoute.Root ->
        com.sh1vvy.daylight.next.design.KeptPages(
          visibleDestination,
          Modifier.fillMaxSize(),
          enter = tween(if (reduced) 0 else 200),
          exit = tween(if (reduced) 0 else 120),
          label = "destination",
        ) { page ->
        when (page) {
          Destination.HOME ->
            states.SaveableStateProvider("home") {
              HomeScreen(
                experience,
                theme,
                onSearch = ::openSearch,
                onCard = ::openCard,
                onPlayMix = model::playMix,
                onPlayStation = { model.playStation(it) },
                onPlayTrack = model::playRadio,
                onPlayTracks = model::play,
                onPlayCollection = { model.playCollection(it) },
                onPlayArtist = model::playArtist,
                onRefresh = model::refresh,
                onSettings = { push(SpaceRoute.Settings()) },
                because = because,
                recents = recents,
                listens = listens,
                seed = homeSeed,
                weather = weather,
                askWeather = !weatherAsked,
                onWeatherAnswer = model::weatherAnswered,
                onWeatherRefresh = { model.refreshWeather() },
                homeLine = homeLine,
                homeLinePending = homeLinePending,
                portraits = portraits,
                loadPortrait = model::loadPortrait,
                onReplay = { lastWeek -> push(SpaceRoute.Replay(lastWeek)) },
                stageTaste = stageTaste,
                stageOrder = stageOrder,
                onStageShown = model::stageShown,
                onStagePlayed = model::stagePlayed,
                onStageCandidates = model::arrangeHome,
                phone = phone.takeUnless { online },
              )
            }
          Destination.DISCOVER ->
            states.SaveableStateProvider("discover") {
              Box(Modifier.fillMaxSize()) {
                val feed = rememberHomeFeed(experience, recents, homeSeed)
                LaunchedEffect(Unit) { model.warmStations() }
                DiscoverPage(
                  experience,
                  ::openCard,
                  model::playRadio,
                  forYou = {
                    ForYouFeed(experience, feed, because, ::openCard, model::playMix, model::playRadio, model::play, model::refresh, model::coverArt, jumpBackIn = startOnDiscover)
                  },
                  charts = charts,
                  onCharts = { model.loadCharts() },
                  onPlayTracks = model::play,
                  onRetry = model::refresh,
                  stations = stations,
                  onStation = { model.playStation(it) },
                  onStationsAhead = { model.warmStations() },
                  onLit = { fmLit = it },
                  fmExtras = FmExtras(fmHeadlines, fmKnown, playback.hostLastLine, playback.hostLastHost, playback.hostLastStation),
                  playback = playback,
                ) {
                  // Search takes the place Home gives your avatar (same size, same corner), so it
                  // slides one step right as you leave Home and back as you return.
                  Box(Modifier.statusBarsPadding()) {
                    DestinationTitle("Discover", landing = startOnDiscover, spot = com.sh1vvy.daylight.next.design.KeepsakeSpot.DISCOVER)
                    SearchSlot(Destination.DISCOVER, Modifier.align(Alignment.TopEnd).padding(top = TitleButtonTop, end = TitleButtonEnd))
                  }
                }
              }
            }
          Destination.LIBRARY ->
            states.SaveableStateProvider("library") {
              // The title and chips stay put and the lists run up under them, fading to nothing
              // as they reach the chips, so there's never an edge where the list is cut off.
              // Saved, so a Library rebuilt on the way back from a page has its header space on the first frame.
              var libraryHeader by rememberSaveable { mutableIntStateOf(0) }
              // Never zero: a list whose first item has no height counts it as scrolled past and
              // anchors to the next row, so the rows under it would end up behind the header once
              // it's measured.
              val headerSpace = with(LocalDensity.current) { libraryHeader.coerceAtLeast(1).toDp() }
              Box(Modifier.fillMaxSize()) {
                // Each section is built once and kept: a chip tap is only the swap, never a rebuild.
                com.sh1vvy.daylight.next.design.KeptPages(
                  if (online) librarySection else -1,
                  Modifier.fillMaxSize().fadeUnder { libraryHeader },
                  enter = if (reduced) tween(150) else tween(220, delayMillis = 60),
                  exit = tween(if (reduced) 150 else 140),
                  order = { it },
                  slide = if (reduced) 0f else 1f / 6,
                  label = "library-section",
                ) { section ->
                  run {
                  states.SaveableStateProvider("library:$section") {
                    when (section) {
                      -1 -> OfflineLibrary(phone, { tracks, index -> model.play(tracks, index, source = DaylightModel.QueueSource("On this phone", tracks.getOrNull(index)?.artwork, "phone")) },
                        { tracks -> model.playShuffled(tracks, DaylightModel.QueueSource("On this phone", tracks.firstOrNull()?.artwork, "phone")) }) { Spacer(Modifier.height(headerSpace)) }
                      0 -> PlaylistsPage(experience, liked, onSignIn, ::openCard, onNewPlaylist = { name -> model.newPlaylist(name, ::openCard) }, onImportPlaylist = { text -> model.importPlaylist(text, ::openCard) }, spotify = spotifyPlaylists, onSpotify = { model.importSpotify(it, ::openCard) }, downloads = downloads.values.toList()) { Spacer(Modifier.height(headerSpace)) }
                      2 -> {
                        LaunchedEffect(com.sh1vvy.daylight.next.design.LocalPageVisit.current) { model.reloadListens() }
                        HistoryPage(ownListens, weekMinutes, building, { push(SpaceRoute.Replay()) }, model::play) { Spacer(Modifier.height(headerSpace)) }
                      }
                      else -> ArtistsPage(experience.artists, model, ::openLibraryArtist) { Spacer(Modifier.height(headerSpace)) }
                    }
                  }
                  }
                }
                Box(
                  Modifier.fillMaxWidth()
                    .onSizeChanged { libraryHeader = it.height }
                    .pointerInput(Unit) {
                      awaitPointerEventScope {
                        while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final).changes.forEach { it.consume() }
                      }
                    }
                ) {
                  Column(Modifier.statusBarsPadding().padding(bottom = 18.dp)) {
                    DestinationTitle("Library", spot = com.sh1vvy.daylight.next.design.KeepsakeSpot.LIBRARY)
                    AnimatedVisibility(
                      online,
                      enter = fadeIn(tween(if (reduced) 0 else 220)) + expandVertically(Motion.settle()),
                      exit = fadeOut(tween(if (reduced) 0 else 140)) + shrinkVertically(Motion.settle()),
                    ) {
                      LibraryChips(librarySection) { librarySection = it }
                    }
                  }
                  SearchSlot(Destination.LIBRARY, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = TitleButtonTop, end = TitleButtonEnd))
                }
              }
            }
        }
        }
      SpaceRoute.Search ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          SearchScene(
            search,
            experience,
            liked,
            playback,
            searchFocus,
            onQuery = { model.search(it) },
            onSubmit = { query ->
              model.search(query, true)
              model.searched(query)
              hideKeyboard()
            },
            onClose = ::back,
            onPlay = {
              model.playRadio(it)
              hideKeyboard()
            },
            onLibraryArtist = ::openLibraryArtist,
            onCard = ::openCard,
            artistResults = artistSearch.cards,
            artistsLoading = artistSearch.loading,
            artistsFailed = artistSearch.failed,
            needsAccount = search.needsAccount || catalogSearch.needsAccount || artistSearch.needsAccount,
            signedOut = experience.ready && (experience.profile == null || experience.needsSignIn),
            onSignIn = onSignIn,
            artistsEnabled = true,
            loadLibraryArtist = model::artistImage,
            catalog = catalogSearch,
            onKind = model::searchKind,
            onPlayArtist = model::playArtist,
            recentSearches = recentSearches,
            onSearched = model::searched,
            onForgetSearch = model::forgetSearch,
            onClearSearches = model::forgetSearches,
            usual = usualArtists,
            opened = recents,
            portraits = portraits,
            loadPortrait = model::loadPortrait,
            requestInitialFocus = focusSearch && route == SpaceRoute.Search,
            onInitialFocusHandled = { focusSearch = false },
          )
        }
      is SpaceRoute.Replay ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          LaunchedEffect(Unit) { model.reloadListens() }
          ReplayPage(replayBook, building, portraits, model::loadPortrait, genres, model::loadGenres, ::back, model::play, lastWeek = visibleRoute.lastWeek)
        }
      is SpaceRoute.Settings ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          SettingsPage(
            visibleRoute.section,
            experience,
            theme,
            model,
            onBack = ::back,
            onOpen = { push(SpaceRoute.Settings(it)) },
            onCard = ::openCard,
            onTheme = model::setTheme,
            onSignIn = onSignIn,
            onSignOut = model::signOut,
          )
        }
      is SpaceRoute.LibraryArtist ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          val artist = experience.artists.find { it.id == visibleRoute.id }
          val keys = remember(artist?.trackKeys) { artist?.trackKeys.orEmpty().toSet() }
          val songs = remember(liked, keys) { liked.filter { it.key in keys } }
          SongPage(artist?.name.orEmpty(), songs, liked, playback, model, ::back,
            source = artist?.let { DaylightModel.QueueSource(it.name, it.artwork, "artist") })
        }
      is SpaceRoute.Collection ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          if (visibleRoute.card.kind == "category") {
            val categories by model.categories.collectAsStateWithLifecycle()
            val category = categories[visibleRoute.card.id] ?: DaylightModel.Category(visibleRoute.card.id, loading = true)
            Box(Modifier.fillMaxSize()) {
              CategoryPage(visibleRoute.card, category.feed, category.loading, ::back, ::openCard, { model.playCollection(it, shuffle = true) }) { model.openCategory(visibleRoute.card, force = true) }
            }
          } else CollectionScreen(visibleRoute.card, model, liked, playback, ::back, ::openCard)
        }
      is SpaceRoute.PublicArtist ->
        states.SaveableStateProvider(stateKey(visibleRoute)!!) {
          val retained =
            remember(visibleRoute.id) {
              mutableStateOf(
                DaylightModel.ArtistScreen(
                  visibleRoute.id,
                  visibleRoute.name,
                  profile = model.artistSnapshot(visibleRoute.id),
                  loading = true,
                )
              )
            }
          val shown = if (artistScreen.id == visibleRoute.id) artistScreen else retained.value
          SideEffect { if (artistScreen.id == visibleRoute.id) retained.value = artistScreen }
          ArtistPage(
            shown.profile,
            visibleRoute.name,
            visibleRoute.artwork,
            shown.loading,
            shown.failed,
            liked,
            playback,
            ::back,
            model::playRadio,
            model::play,
            ::openCard,
            reduced,
            onRetry = { model.openArtist(visibleRoute.id, visibleRoute.name, force = true) },
            active = route == visibleRoute && !host.visible,
            history = experience.history,
            artistId = visibleRoute.id,
            onPlayCollection = { model.playCollection(it) },
            onShuffle = { songs -> model.playShuffled(songs, DaylightModel.QueueSource(visibleRoute.name, visibleRoute.artwork, "artist")) },
          )
        }
    }
    }
  }
  val currentPageBody by rememberUpdatedState(pageBody)
  // One movable page per place in the stack, so a page keeps everything it has built (its lists,
  // their rows, its images) as it moves between the transition and the holder below.
  // Where a page is (shown in the transition or held below) is read from inside it, through its
  // place, never provided around it: a page moved between surroundings that differ at all is built
  // over again from top to bottom, and with nothing around it changing the move is free.
  val movablePages = remember { HashMap<Pair<Int, Any>, MovablePage>() }
  fun pageAt(depth: Int, route: SpaceRoute): MovablePage =
    movablePages.getOrPut(depth to (if (route == SpaceRoute.Root) "root" else route)) {
      val place = PagePlace()
      MovablePage(place, movableContentOf { r: SpaceRoute, d: Destination ->
        CompositionLocalProvider(
          LocalRouteAnimation provides place.route,
          com.sh1vvy.daylight.next.design.LocalPageActive provides place.active,
          com.sh1vvy.daylight.next.design.LocalPageShown provides place.shown,
          com.sh1vvy.daylight.next.design.LocalPageDepth provides depth,
        ) {
          currentPageBody(r, d)
        }
      })
    }
  val heldPages = remember { mutableSetOf<Int>() }
  val rootPlace = remember { PagePlace() }
  val rootLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
  val rootHeld = remember { mutableStateOf(false) }
  LaunchedEffect(stack) {
    snapshotFlow { stack.currentState to stack.targetState }.collect { (current, target) ->
      if (current != target) return@collect
      val live = routes.mapIndexed { i, r -> (i + 1) to (if (r == SpaceRoute.Root) "root" else r) }.toSet()
      movablePages.keys.retainAll(live)
    }
  }
  // Song menus fold away whenever the page changes.
  val currentOpenCard by rememberUpdatedState<(CatalogCard) -> Unit>(::openCard)
  val songMenus = remember(model) { SongMenus(model) { currentOpenCard } }
  LaunchedEffect(destination, routes.size, routes.lastOrNull()) { songMenus.openRow = null }
  // A playlist imported from a share opens as soon as it's made.
  val shared by model.openRequest.collectAsStateWithLifecycle()
  LaunchedEffect(shared) {
    shared?.let {
      model.openRequest.value = null
      openCard(it)
    }
  }
  CompositionLocalProvider(LocalSearchSlots provides searchSlots, LocalPageLight provides pageLight, LocalSongMenus provides songMenus) {
  Box(
    Modifier.fillMaxSize().then(if (underSky) Modifier else Modifier.atmosphere()).testTag("space-shell").onGloballyPositioned {
      host.height = it.size.height.toFloat()
      shellOrigin = it.positionInRoot()
    }
  ) {
    // An album, playlist or mood page is opaque: once it has settled, nothing of the sky shows.
    val skyHidden = {
      host.fraction() >= 1f ||
        (stack.currentState == stack.targetState && stack.fraction == 0f &&
          stack.currentState.second.let { it is SpaceRoute.Collection || it is SpaceRoute.Replay || it is SpaceRoute.Settings })
    }
    if (underSky) {
      if (keepsake != null) keepsake.Backdrop(Modifier.fillMaxSize(), skyHidden)
      else SkyBackdrop(Modifier.fillMaxSize(), skyHidden)
    }
    CompositionLocalProvider(LocalDockClearance provides dockClearance(playing)) {
      Box(
        Modifier.fillMaxSize()
          .imePadding()
          .nestedScroll(collapse)
          .then(if (host.visible) Modifier.clearAndSetSemantics {} else Modifier)
      ) {
        @OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
        androidx.compose.animation.SharedTransitionLayout {
        CompositionLocalProvider(
          LocalSharedTransition provides this,
          com.sh1vvy.daylight.next.design.LocalRouteForward provides routeForward,
          com.sh1vvy.daylight.next.design.LocalRouteDepths provides routeDepths,
        ) {
        rememberTransition(stack, label = "space-route").AnimatedContent(
          modifier = Modifier.fillMaxSize(),
          transitionSpec = {
            val sameDepth = targetState.first == initialState.first
            val duration = if (reduced) 0 else 240
            val searchMove = targetState.second == SpaceRoute.Search || initialState.second == SpaceRoute.Search
            // A page opening out of a tile (or folding back into it) is drawn by CardReveal, from
            // whatever page the tile is on, search included: the route adds nothing, and the page
            // beneath stays exactly as it is. If a new page at the same depth is opened before the
            // previous one finished closing to Root, it also opens forward on top.
            val opening =
              targetState.first > initialState.first ||
                (sameDepth && targetState.second != initialState.second && targetState.second != SpaceRoute.Root)
            val cardOpen = !reduced && opening && com.sh1vvy.daylight.next.design.CardOrigins.canOpen(cardKeyOf(targetState.second))
            val cardClose = !reduced && !opening && targetState.third == initialState.third &&
              com.sh1vvy.daylight.next.design.CardOrigins.canClose(cardKeyOf(initialState.second))
            if (cardOpen)
              androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.KeepUntilTransitionsFinished
            else if (cardClose)
              (androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.KeepUntilTransitionsFinished).apply { targetContentZIndex = -1f }
            else if (searchMove && !reduced) {
              // Words rise: the search glyph flies between its spot and the field (a shared
              // element) while the page left drifts up and fades, as Home's words do on scroll,
              // and search's question rises into place under the same sky. Closing runs it back.
              // The keyboard rises during the open and shrinks this box; with no size transform the
              // page simply follows it instead of being sprung up and back.
              val opening = targetState.second == SpaceRoute.Search
              if (opening)
                ((fadeIn(tween(220, delayMillis = 60)) + slideInVertically(spring(.92f, 240f)) { it / 30 }) togetherWith
                  (fadeOut(tween(180)) + slideOutVertically(spring(.92f, 240f)) { -it / 20 })) using null
              else
                ((fadeIn(tween(220, delayMillis = 60)) + slideInVertically(spring(.92f, 240f)) { -it / 20 }) togetherWith
                  (fadeOut(tween(150)) + slideOutVertically(spring(.92f, 240f)) { it / 30 })) using null
            }
            else if (sameDepth && targetState.second == SpaceRoute.Root && initialState.second == SpaceRoute.Root)
              fadeIn(tween(if (reduced) 0 else 200)) togetherWith fadeOut(tween(if (reduced) 0 else 120))
            else if (reduced) fadeIn(tween(150)) togetherWith fadeOut(tween(150))
            else {
              // What you touched grows into the page (shared covers), so the pages themselves only
              // breathe: the new one fades up from a touch smaller, the one left settles back and
              // dims. Going back runs it the other way, the cover folding into where it came from.
              val deeper = targetState.first > initialState.first
              if (deeper && targetState.second is SpaceRoute.Replay)
                // Replay brings its own light: it spreads out from what you touched over this page,
                // which stays whole beneath (settling back a touch) until the light has covered it.
                androidx.compose.animation.EnterTransition.None togetherWith
                  (fadeOut(tween(200, delayMillis = 1500)) + scaleOut(tween(1100, easing = FastOutSlowInEasing), targetScale = .96f))
              else if (deeper)
                // Without a tile to grow from, the new page simply comes up over the page left,
                // which stays exactly as it is beneath until the new one has arrived.
                fadeIn(tween(170, easing = LinearOutSlowInEasing)) togetherWith androidx.compose.animation.ExitTransition.KeepUntilTransitionsFinished
              else if (targetState.third != initialState.third)
                // Leaving a page for another tab (from the dock): there's nowhere for it to fold home
                // to, so it settles back and fades over the tab you chose, as Replay always has.
                ((fadeIn(tween(220, delayMillis = 60)) + scaleIn(spring(.92f, 240f), initialScale = .97f)) togetherWith
                  (fadeOut(tween(260)) + scaleOut(spring(.92f, 240f), targetScale = .94f)))
              else if (initialState.second is SpaceRoute.Replay)
                // Leaving Replay: it folds its own light back into the mark and returns its word to
                // the row, so it stays on top until that's done while the page beneath is simply there.
                // No scale on the way back: the page beneath is simply there, its door where it was.
                (fadeIn(tween(1)) togetherWith fadeOut(tween(1, delayMillis = 1500))).apply { targetContentZIndex = -1f }
              else
                // Back with no tile to fold into: the page shrinks toward the edge it's leaving by,
                // as the gesture draws it, fading late so a back gesture held part way shows the
                // page itself following the thumb. The page beneath is simply there.
                (androidx.compose.animation.EnterTransition.None togetherWith
                  (fadeOut(tween(280, easing = CubicBezierEasing(.55f, 0f, 1f, 1f))) +
                    scaleOut(tween(320, easing = FastOutSlowInEasing), targetScale = .88f) +
                    slideOutHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 10 })).apply { targetContentZIndex = -1f }
            }
          },
          // Home, Discover and Library are one entry here: they swap among themselves in KeptPages
          // below, which keeps each page built once it has been shown.
          contentKey = { (_, r, _) -> if (r == SpaceRoute.Root) "root" else r },
        ) { (depth, visibleRoute, visibleDestination) ->
          val page = if (visibleRoute == SpaceRoute.Root) null else pageAt(depth, visibleRoute)
          val place = page?.place ?: rootPlace
          // While this page animates away its taps go nowhere (see LocalPageActive).
          place.active.value = transition.targetState != androidx.compose.animation.EnterExitState.PostExit
          place.shown = true
          // A page left for another tab shares nothing with the tab it goes to: no cover flies into
          // a tile there that you never came from. (Replay keeps the route: it reads its own leaving
          // from it. Tabs swapping among themselves are KeptPages' business, not this.)
          val toOtherTab =
            stack.currentState.third != stack.targetState.third && stack.currentState.second != stack.targetState.second
          place.route = if (toOtherTab && visibleRoute !is SpaceRoute.Replay) null else this
          // The tabs are drawn here, with this entry's motion, from where they stay (see below).
          if (page == null) Box(Modifier.fillMaxSize().drawBehind { drawLayer(rootLayer) })
          else page.content(visibleRoute, visibleDestination)
        }
        // Pages a deeper page covers stay built (see pageAt): composed here, never measured or drawn,
        // so going back to one only moves it into the transition instead of building it again.
        // A page is held only once it's wholly covered (or was held already), so it is never
        // composed both here and in the transition.
        // Only the tabs and the nearest pages stay built, so memory doesn't grow with depth: a
        // deeper page lets go and is built again from its saved state (scroll, entrance played)
        // while it's still covered, one back before it's uncovered.
        val settled = stack.currentState == stack.targetState && stack.fraction == 0f
        val covered = minOf(stack.currentState.first, stack.targetState.first)
        val keep =
          (1 until covered).filter { d ->
            d <= routes.size && (d == 1 || d >= covered - KeptCoveredPages) && (settled || d in heldPages)
          }
        heldPages.clear()
        heldPages += keep
        androidx.compose.ui.layout.Layout({
          keep.forEach { d ->
            if (d == 1) return@forEach
            val r = routes[d - 1]
            val page = pageAt(d, r)
            page.place.active.value = false
            page.place.shown = false
            page.place.route = null
            page.content(r, destination)
          }
        }) { _, _ -> layout(0, 0) {} }
        // The tabs (Home, Discover, Library) never move: moving them, even with nothing around
        // them changing, takes every node apart and puts it back, a long frame as each page settles
        // over them. They stay here beneath the transition, placed (so they take touches) only
        // while uncovered, and draw only into a layer, which the transition's entry for them
        // draws with its own motion.
        val rootCovered = 1 in keep
        rootHeld.value = rootCovered
        if (rootCovered) {
          rootPlace.active.value = false
          rootPlace.shown = false
          rootPlace.route = null
        }
        androidx.compose.ui.layout.Layout(
          {
            Box(Modifier.fillMaxSize().graphicsLayer().drawWithContent { rootLayer.record { this@drawWithContent.drawContent() } }) {
              CompositionLocalProvider(
                LocalRouteAnimation provides rootPlace.route,
                com.sh1vvy.daylight.next.design.LocalPageActive provides rootPlace.active,
                com.sh1vvy.daylight.next.design.LocalPageShown provides rootPlace.shown,
                com.sh1vvy.daylight.next.design.LocalPageDepth provides 1,
              ) {
                currentPageBody(SpaceRoute.Root, destination)
              }
            }
          },
          Modifier.fillMaxSize().zIndex(-1f),
        ) { measurables, constraints ->
          val placeable = measurables.first().measure(constraints)
          layout(placeable.width, placeable.height) { if (!rootHeld.value) placeable.place(0, 0) }
        }
        }
        }
      }
    }
    val c = LocalDaylightColors.current
    // Under the sky the edges fade into the sky's own top and horizon, not a flat page colour.
    val sky = if (underSky && keepsake == null) Sky.gradientAt(DaylightSky.shown) else null
    val edgeTop = sky?.top ?: c.background
    val edgeBottom = sky?.horizon ?: keepsake?.horizonNow() ?: c.background
    // Content scrolls under the status bar and the floating chrome; both edges fade into the page.
    // A collection page tints its own top edge with its cover's colour.
    // Under the sky, pages use the whole screen: content runs up under the status bar with no band.
    // The edge fades ease out as a page in its own colour opens (and back in on return), so the page
    // underneath never loses them mid-transition.
    val ownColour = route is SpaceRoute.Collection || route is SpaceRoute.PublicArtist || route is SpaceRoute.Replay || route is SpaceRoute.Settings || fmKey(route) != null
    // Out slowly while the page opens over them; back at once on return, while the page still covers.
    // Read only where it's drawn (and whether it shows at all), so its fade doesn't rebuild the
    // whole shell on every frame of a page opening.
    val edges = androidx.compose.animation.core.animateFloatAsState(if (ownColour) 0f else 1f, if (ownColour && !reduced) tween(360) else snap(), label = "edges")
    val edgesShown by remember { derivedStateOf { edges.value > 0f } }
    if (!underSky && edgesShown) Box(
      Modifier.align(Alignment.TopCenter)
        .graphicsLayer { alpha = edges.value }
        .fillMaxWidth()
        .windowInsetsTopHeight(WindowInsets.statusBars.add(WindowInsets(top = 12.dp)))
        .background(Brush.verticalGradient(listOf(edgeTop, edgeTop.copy(alpha = 0f))))
    )
    // (Artist, album, playlist and Settings pages are wholly in their own colour; a fade in the app's colour
    // there would read as a haze over the mini player.)
    if (edgesShown) Box(
      Modifier.align(Alignment.BottomCenter)
        .graphicsLayer { alpha = edges.value }
        .fillMaxWidth()
        .height(dockClearance(playing) + 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        .background(Brush.verticalGradient(0f to edgeBottom.copy(alpha = 0f), .45f to edgeBottom.copy(alpha = .92f), 1f to edgeBottom))
    )
    // Search's one button: it travels between the tabs' spots, and steps aside (to the spot itself)
    // while search grows out of it or folds back in.
    FloatingSearch(
      dockSelection,
      visible = searchVisible,
      away = !online,
      origin = shellOrigin,
      reduced = reduced,
      onSearch = ::openSearch,
    )
    // Floating chrome: the mini player rides above the dock; both step aside for the keyboard.
    // On a page lit by its artwork they take its light, moving with the page as it opens or goes.
    LitChrome({ stack.currentState.second.let { lightKey(it) ?: fmKey(it) } }, { stack.targetState.second.let { lightKey(it) ?: fmKey(it) } }, { backProgress }) {
    AnimatedVisibility(
      visible = !(searching && ime),
      modifier = Modifier.align(Alignment.BottomCenter),
      enter = fadeIn(tween(if (reduced) 0 else 180)) + slideInVertically(Motion.settle()) { it / 3 },
      exit = fadeOut(tween(if (reduced) 0 else 100)) + slideOutVertically(Motion.settle()) { it / 3 },
    ) {
      // On scroll the pill tucks into a cover orb beside the dock, and the dock steps left to
      // make room, so the pair stays centred.
      var dockWidth by remember { mutableIntStateOf(0) }
      val tucked = { if (playing) collapse.value else 0f }
      // Staged so the pill never crosses the dock: it draws in toward the right first, then
      // settles down beside it.
      val narrowed = { tuckStage(tucked(), 0f, .7f) }
      val lowered = { tuckStage(tucked(), .3f, 1f) }
      // The band the dock and mini player live in belongs to them: a near miss (the gutters, the
      // gap between pill and dock, beside the dock, just above the pill) lands nowhere instead of
      // on a row scrolling underneath. It shrinks to the dock's row as the pill tucks away.
      val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
      Box(Modifier.fillMaxWidth()) {
      Box(
        Modifier.align(Alignment.BottomCenter)
          .fillMaxWidth()
          .layout { measurable, constraints ->
            val pill = if (playing) lerp((MINI_HEIGHT + MINI_GAP).toPx(), 0f, lowered()) else 0f
            val h = ((navBottom + DOCK_BOTTOM + DOCK_HEIGHT + ChromeSlop).toPx() + pill).roundToInt()
            val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, h))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
          }
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
          }
      )
      BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = DOCK_BOTTOM)) {
        val full = maxWidth
        Box(Modifier.fillMaxWidth().height(if (playing) MINI_HEIGHT + MINI_GAP + DOCK_HEIGHT else DOCK_HEIGHT)) {
          DaylightDock(
            dockSelection,
            ::select,
            Modifier.align(Alignment.BottomCenter)
              .onSizeChanged { dockWidth = it.width }
              .onGloballyPositioned { com.sh1vvy.daylight.next.design.DaylightSky.ledges.set(1, it.boundsInWindow()) }
              .offset { IntOffset((-(MINI_ORB + MINI_GAP).toPx() / 2 * narrowed()).roundToInt(), 0) },
            hidden = if (online) emptySet() else setOf(Destination.DISCOVER),
          )
          playback.current?.let {
            MiniPlayer(it, playback, model, host, reduced, full, { dockWidth }, tucked, narrowed, lowered)
          }
        }
      }
      }
    }
    }
    val warm = remember { PlayerWarmth() }
    WarmPlayer(model, playback, warm, reduced)
    if (host.visible && playback.current != null)
      // Closing, the player eases into the pill's colour, so it borrows the same light.
      LitChrome({ stack.currentState.second.let { lightKey(it) ?: fmKey(it) } }, { stack.targetState.second.let { lightKey(it) ?: fmKey(it) } }, { backProgress }) {
        RetainedPlayer(model, playback, liked, host, warm, reduced) { destination ->
          // The player settles into the pill as the page opens beneath it.
          host.close(reduced)
          when (destination) {
            is PlayerDestination.Album -> openCard(destination.card)
            is PlayerDestination.Artist -> push(SpaceRoute.PublicArtist(destination.id, destination.name))
            PlayerDestination.Equalizer -> push(SpaceRoute.Settings(SettingsSection.EQUALIZER))
          }
        }
      }
    // What a tip says, where notes appear; the player's own tips are said inside it.
    if (!host.visible)
      com.sh1vvy.daylight.next.design.TipCaption(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = dockClearance(playing) + 4.dp),
        skip = setOf(com.sh1vvy.daylight.next.design.Tip.TIMELINE, com.sh1vvy.daylight.next.design.Tip.MENU),
      )
    // A letter, over everything, the first time the app opens with one (see letter/Letter.kt).
    com.sh1vvy.daylight.next.letter.Letter.content?.let { letter ->
      com.sh1vvy.daylight.next.letter.LetterOverlay(
        tracks = collections[letter.playlistId]?.takeIf { !it.loading || it.tracks.isNotEmpty() }?.tracks?.takeIf { it.isNotEmpty() },
        playingKey = playback.current?.track?.key,
        onLoad = { model.openCollection(it) },
        onPlay = { tracks, i -> model.play(tracks, i, startRadio = false) },
        onSave = model::saveLetterPlaylist,
      )
    }
    appUpdates?.Offer()
    // Above the player too, so what's said while it's open (joining a Jam, a listen not saved) is seen.
    DaylightToastHost(
      toasts,
      Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = dockClearance(playing) - 4.dp),
    )
  }
  }
}

/**
 * Condensed destination title with an optional serif accent line. With [landing] (Discover, when
 * the app opens on it), the launch's butterfly lands at the start of the title and dissolves into
 * it as the word grows out from there, the line beneath following a beat later.
 */
@Composable
private fun DestinationTitle(title: String, landing: Boolean = false, spot: com.sh1vvy.daylight.next.design.KeepsakeSpot? = null) {
  val c = LocalDaylightColors.current
  val arrive = remember { androidx.compose.animation.core.Animatable(if (landing && !Dawn.landed) 0f else 1f) }
  if (landing) {
    SideEffect { Dawn.targetTint = c.text }
    DisposableEffect(Unit) { onDispose { Dawn.target = null } }
    LaunchedEffect(Dawn.landed) {
      if (Dawn.landed) arrive.animateTo(1f, tween(620, easing = androidx.compose.animation.core.CubicBezierEasing(.25f, 0f, .15f, 1f)))
    }
  }
  // The same plain voice as Home: large regular type.
  Column(Modifier.fillMaxWidth().padding(horizontal = com.sh1vvy.daylight.next.design.room.margin).padding(top = 18.dp, bottom = 12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
      title,
      Modifier
        .then(
          if (landing)
            Modifier.onGloballyPositioned {
              // A square the height of the capitals at the word's start: where the butterfly settles.
              val box = it.boundsInRoot()
              val side = box.height * .62f
              Dawn.target = androidx.compose.ui.geometry.Rect(box.left, box.center.y - side / 2f, box.left + side, box.center.y + side / 2f)
            }
          else Modifier
        )
        .graphicsLayer {
          val a = arrive.value
          alpha = a
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, .5f)
          scaleX = .8f + .2f * a
          scaleY = .8f + .2f * a
        },
      style = androidx.compose.ui.text.TextStyle(fontFamily = AppFont, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-.8).sp),
      color = c.text,
    )
    if (spot != null)
      com.sh1vvy.daylight.next.design.LocalKeepsake.current?.Charm(spot, Modifier.padding(start = 10.dp).size(50.dp).graphicsLayer { alpha = arrive.value })
    }
  }
}

/** The key a page's saved state is kept under (Home, Discover and Library keep theirs always). */
/** How many covered pages under the top one stay built, besides the tabs at the bottom of the stack. */
private const val KeptCoveredPages = 2

/** Where a page in the stack is: in the transition (and leaving or not) or held covered below it. */
private class PagePlace {
  val active = mutableStateOf(true)
  var shown by mutableStateOf(true)
  var route by mutableStateOf<androidx.compose.animation.AnimatedVisibilityScope?>(null)
}

/** A page in the stack, movable between the transition and the holder below, with its place. */
private class MovablePage(val place: PagePlace, val content: @Composable (SpaceRoute, Destination) -> Unit)

private fun stateKey(route: SpaceRoute): String? =
  when (route) {
    SpaceRoute.Root -> null
    SpaceRoute.Search -> "search"
    is SpaceRoute.Replay -> "replay:${route.visit}"
    is SpaceRoute.LibraryArtist -> "liked-artist:${route.id}"
    is SpaceRoute.Collection -> "collection:${route.card.id}"
    is SpaceRoute.PublicArtist -> "artist:${route.id}"
    is SpaceRoute.Settings -> "settings:${route.section.key}"
  }

/**
 * The top of the top-right button row on every tab: centred on a tab title's line
 * (18dp + 40/2 − 44/2). Home's weather, search and avatar sit on it too, so search lands exactly
 * where the avatar was.
 */
internal val TitleButtonTop = 16.dp

/**
 * The search button's end inset on a titled tab: its 44dp box pushed out so the 25dp glyph's centre
 * sits where Home's avatar face does (a 26dp face, right edge on the page margin).
 */
private val TitleButtonEnd: androidx.compose.ui.unit.Dp
  @Composable get() = com.sh1vvy.daylight.next.design.room.margin + 13.dp - 22.dp

private val LibrarySections = listOf("Playlists", "Artists", "History")

@Composable
private fun LibraryChips(selected: Int, onSelect: (Int) -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.padding(horizontal = com.sh1vvy.daylight.next.design.room.margin).padding(bottom = 8.dp).selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    com.sh1vvy.daylight.next.design.DaylightChipRow(LibrarySections, selected, tag = { "library-$it" }, onSelect = onSelect)
  }
}

/**
 * The mini player's clock. The full player's timeline moves every frame; the rim here only steps as
 * often as its drawn length would move a pixel (at most 30 times a second, at least once a second),
 * so a playing song doesn't redraw the app at the full refresh rate. A new reading (a seek, a pause)
 * lands at once.
 */
@Composable
private fun rememberRimPlayhead(
  trackId: String,
  playing: Boolean,
  busy: Boolean,
  duration: Long,
  rimLength: FloatArray,
  sample: () -> com.sh1vvy.daylight.player.PlayheadSample,
): com.sh1vvy.daylight.player.PlayerPlayhead {
  val playhead = remember(trackId) { com.sh1vvy.daylight.player.PlayerPlayhead() }
  val currentSample by rememberUpdatedState(sample)
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(trackId, playing, busy, duration, lifecycle) {
    val advancing = playing && !busy
    // Only while the app is in front: with the screen off or another app up, nothing would see
    // the rim move, and each step asks for a frame.
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
      snapshotFlow { currentSample() }.collectLatest { reading ->
        playhead.millis = com.sh1vvy.daylight.player.projectedPosition(reading, System.nanoTime(), advancing, duration)
        while (advancing) {
          val px = rimLength[0]
          kotlinx.coroutines.delay(if (duration > 0 && px > 0f) (duration / px).toLong().coerceIn(33L, 1_000L) else 250L)
          playhead.millis = com.sh1vvy.daylight.player.projectedPosition(reading, System.nanoTime(), true, duration)
        }
      }
    }
  }
  return playhead
}

/**
 * The played part of a pill's rim, clockwise from the top centre, [done] of the way round, with
 * round ends. Returns the rim's whole length in pixels.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRimProgress(done: Float, stroke: Float, color: Color): Float {
  val h = stroke / 2
  val r = size.height / 2 - h
  val left = h
  val right = size.width - h
  val top = h
  val bottom = size.height - h
  val cy = size.height / 2
  val mid = size.width / 2
  val arc = kotlin.math.PI.toFloat() * r
  val straight = (right - left - 2 * r).coerceAtLeast(0f)
  val total = 2 * straight + 2 * arc
  var left2go = total * done
  if (left2go <= 0f) return total
  val butt = androidx.compose.ui.graphics.drawscope.Stroke(stroke)
  var end = Offset(mid, top)
  fun line(from: Offset, to: Offset, length: Float) {
    if (left2go <= 0f || length <= 0f) return
    val f = (left2go / length).coerceAtMost(1f)
    end = from + (to - from) * f
    drawLine(color, from, end, stroke)
    left2go -= length
  }
  fun arcAround(centreX: Float, startDeg: Float) {
    if (left2go <= 0f) return
    val f = (left2go / arc).coerceAtMost(1f)
    drawArc(color, startDeg, 180f * f, false, Offset(centreX - r, cy - r), Size(2 * r, 2 * r), style = butt)
    val a = Math.toRadians((startDeg + 180f * f).toDouble())
    end = Offset(centreX + r * kotlin.math.cos(a).toFloat(), cy + r * kotlin.math.sin(a).toFloat())
    left2go -= arc
  }
  val firstHalf = (right - r - mid).coerceAtLeast(0f)
  line(Offset(mid, top), Offset(right - r, top), firstHalf)
  arcAround(right - r, -90f)
  line(Offset(right - r, bottom), Offset(left + r, bottom), straight)
  arcAround(left + r, 90f)
  line(Offset(left + r, top), Offset(mid, top), straight - firstHalf)
  drawCircle(color, h, Offset(mid, top))
  drawCircle(color, h, end)
  return total
}

@Composable
private fun MiniPlayer(
  current: QueueEntry,
  playback: DaylightModel.Playback,
  model: DaylightModel,
  host: PlayerHost,
  reduced: Boolean,
  full: Dp,
  dockWidth: () -> Int,
  tucked: () -> Float,
  narrowed: () -> Float,
  lowered: () -> Float,
) {
  val density = LocalDensity.current
  // On a phone the pill spans the screen less 12dp a side; on a tablet, less the page's margin.
  val window = com.sh1vvy.daylight.next.design.room
  val pill = if (window.roomy) full - window.margin * 2 else full - 24.dp
  val pillRight = (full + pill) / 2
  // Rain and snow land on the pill while it's here.
  DisposableEffect(Unit) { onDispose { com.sh1vvy.daylight.next.design.DaylightSky.ledges.set(0, null) } }
  // The player's palette, for the moment it opens; at rest the pill wears the dock's colours.
  val palette = rememberArtworkPalette(current.track.artwork)
  // The chrome's colours, read as they're drawn (they move as pages open; see ChromeLight).
  val chrome = LocalChromeLight.current
  val miniInk = chrome.text
  val miniMuted = chrome.muted
  // The rim's drawn length, written by the draw below, so the clock knows how often it would move.
  val rimLength = remember { FloatArray(1) }
  val playhead = rememberRimPlayhead(current.id, playback.advancing, playback.busy, playback.duration, rimLength) { model.playheadSample }
  val perch = com.sh1vvy.daylight.next.design.LocalKeepsake.current?.perch()
  val perchWidth = com.sh1vvy.daylight.next.design.LocalKeepsake.current?.perchWidth ?: 64f
  // Swiping the pill moves between songs like the player's artwork: this song's cover and title
  // slide with the finger, the neighbour's slide in, play and next stay where they are.
  val swipe = com.sh1vvy.daylight.player.rememberTrackSwipe(current.id, reduced)
  val previousEntry = playback.entries.getOrNull(playback.index - 1)
  val nextEntry = playback.entries.getOrNull(playback.index + 1)
  val onAir by model.playingStation.collectAsStateWithLifecycle()
  val swipeable by remember { derivedStateOf { narrowed() < .05f } }
  val slide =
    Modifier.graphicsLayer {
      val offset = swipe.offset()
      translationX = offset
      alpha = 1f - (kotlin.math.abs(offset) / size.width.coerceAtLeast(1f) * 1.5f).coerceIn(0f, 1f)
    }
  Box(
    Modifier
      // Pill above the dock at 0; at 1, an orb the dock's height sitting just right of it.
      // The right edge leads: it travels to the orb's spot while the width draws in behind it.
      .offset {
        val n = narrowed()
        val orbX = (full.toPx() - (dockWidth() + (MINI_GAP + MINI_ORB).toPx())) / 2 + dockWidth() + MINI_GAP.toPx()
        val right = lerp(pillRight.toPx(), orbX + MINI_ORB.toPx(), n)
        val width = lerp((pill).toPx(), MINI_ORB.toPx(), n)
        IntOffset((right - width).roundToInt(), lerp(0f, (MINI_HEIGHT + MINI_GAP).toPx(), lowered()).roundToInt())
      }
      .layout { measurable, _ ->
        val n = narrowed()
        val w = lerp((pill).toPx(), MINI_ORB.toPx(), n).roundToInt()
        val h = lerp(MINI_HEIGHT.toPx(), MINI_ORB.toPx(), n).roundToInt()
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(w, h) { placeable.place(0, 0) }
      }
      .onGloballyPositioned {
        host.miniSurface = it.boundsInWindow()
        com.sh1vvy.daylight.next.design.DaylightSky.ledges.set(0, it.boundsInWindow())
      }
      .graphicsLayer {
        alpha = 1f - (host.fraction() * 4).coerceIn(0f, 1f)
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
      }
      // A keepsake's picture resting on the pill's top edge, near its right end, until it tucks in.
      .then(
        if (perch == null) Modifier
        else Modifier.drawWithContent {
          drawContent()
          val shown = (1f - narrowed() * 4f).coerceIn(0f, 1f)
          if (shown > 0f) {
            val w = perchWidth.dp.toPx()
            val h = w * perch.height / perch.width
            drawImage(
              perch,
              srcOffset = IntOffset.Zero,
              srcSize = androidx.compose.ui.unit.IntSize(perch.width, perch.height),
              dstOffset = IntOffset((size.width - w - 92.dp.toPx()).roundToInt(), (-h + 9.dp.toPx()).roundToInt()),
              dstSize = androidx.compose.ui.unit.IntSize(w.roundToInt(), h.roundToInt()),
              alpha = shown,
              filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
            )
          }
        }
      )
      // The dock's own colour, so the two read as one quiet set on the sky; the open player eases
      // into this same colour as it closes, so nothing swaps at the handoff.
      .then(Modifier.drawBehind {
        drawRoundRect(
          chrome.dock(),
          cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2),
        )
      })
      .clip(DaylightShape.Capsule)
      .drawWithContent {
        drawContent()
        val t = narrowed()
        val done = if (playback.duration > 0) (playhead.millis.toFloat() / playback.duration).coerceIn(0f, 1f) else 0f
        // Progress runs along the surface's own rim, clockwise from the top centre, so it is the
        // same line whether the surface is a pill, an orb or anything between.
        val stroke = lerp(2.dp.toPx(), 3.dp.toPx(), t)
        val h = stroke / 2
        val r = size.height / 2 - h
        // Drawn from a rounded rect, lines and arcs rather than a new Path each step: the GPU
        // draws these directly, where a fresh stroked path is rasterised on the CPU every frame.
        drawRoundRect(
          miniInk().copy(alpha = lerp(.08f, .16f, t)),
          Offset(h, h),
          Size(size.width - stroke, size.height - stroke),
          androidx.compose.ui.geometry.CornerRadius(r),
          style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
        )
        rimLength[0] = drawRimProgress(done, stroke, chrome.accent())
      }
      // On a Daylight FM station there's no skipping, here either.
      .trackSwipe(swipe, swipeable && onAir == null, reduced, previousEntry != null, nextEntry != null, model::previousTrack, model::next)
      .draggable(
        rememberDraggableState { host.drag(it) },
        Orientation.Vertical,
        onDragStopped = { host.release(it, reduced) },
      )
      // Tucked or not, a tap opens the player, which grows out of whatever shape this is now.
      .pressable(onClickLabel = stringResource(R.string.return_player)) {
        if (tucked() >= .99f) {
          // The cover's layer transform doesn't re-run layout, so hand the player the orb's
          // round cover as it is drawn: the orb inset by 6dp all round.
          host.miniSurface?.let { orb ->
            val inset = with(density) { 6.dp.toPx() }
            host.miniArtwork = Rect(orb.left + inset, orb.top + inset, orb.right - inset, orb.bottom - inset)
            host.miniArtworkCorner = (orb.width - 2 * inset) / 2
          }
        } else
          // The round cover is handed to the player as a circle, so the open grows out of it.
          host.miniArtwork?.let { art -> host.miniArtworkCorner = art.width / 2 }
        host.open(reduced)
      }
      .testTag("mini-player"),
  ) {
  Row(
    // Laid out at full pill width whatever the surface's width, so nothing reflows as it tucks
    // in; the surface's clip hides what no longer fits.
    Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
      .width(pill)
      .fillMaxHeight()
      // Matches the player's compact row (10dp after the cover, 8dp before the edge) so the
      // handoff at the end of the dock lands exactly.
      .padding(start = 8.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Artwork(
      current.track,
      Modifier.size(MINI_ARTWORK)
        .then(slide)
        .graphicsLayer {
          // The cover grows to fill the orb and rounds into a circle.
          val t = narrowed()
          val orbArt = MINI_ORB.toPx() - 12.dp.toPx()
          val s = lerp(1f, orbArt / MINI_ARTWORK.toPx(), t)
          scaleX = s
          scaleY = s
          translationX = lerp(0f, MINI_ORB.toPx() / 2 - 8.dp.toPx() - MINI_ARTWORK.toPx() / 2, t)
          // Round, like the pill it sits in (and the orb it becomes).
          shape = androidx.compose.foundation.shape.CircleShape
          clip = true
        }
        .onGloballyPositioned { host.miniArtwork = it.boundsInWindow() },
    )
    val fade = Modifier.graphicsLayer { alpha = (1f - narrowed() * 2.5f).coerceIn(0f, 1f) }
    // Once they've faded, play and next stop taking taps, so the tucking pill is one target.
    val buttons by remember { derivedStateOf { narrowed() < .3f } }
    // The title slides within its own space, so it never passes under play and next.
    Column(fade.weight(1f).clipToBounds().then(slide).padding(start = 10.dp, end = 8.dp)) {
      androidx.compose.foundation.text.BasicText(
        current.track.title,
        color = { miniInk() },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleSmall,
      )
      androidx.compose.foundation.text.BasicText(
        current.track.artist,
        color = { miniMuted() },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
      )
    }
    Box(
      fade.size(48.dp).pressable(enabled = buttons, onClickLabel = playLabel(playback.playing, onAir != null), onClick = model::playPause),
      contentAlignment = Alignment.Center,
    ) {
      ChromeIcon(
        com.sh1vvy.daylight.player.playGlyph(playback.playing, onAir != null),
        playLabel(playback.playing, onAir != null),
        Modifier.size(30.dp),
        miniInk,
      )
    }
    val hasNext = playback.hasNext
    if (onAir == null) Box(
      fade.size(48.dp).pressable(enabled = buttons && hasNext, onClickLabel = "Next track", onClick = model::next),
      contentAlignment = Alignment.Center,
    ) {
      ChromeIcon(
        Icons.Rounded.FastForward,
        "Next track",
        Modifier.size(28.dp),
        if (hasNext) miniInk else ({ miniMuted().copy(alpha = .5f) }),
      )
    }
  }
  // The neighbour being swiped in: its cover and title, coming from the side the finger left.
  val side by remember(swipe) { derivedStateOf { kotlin.math.sign(swipe.offset()) } }
  val neighbour = if (side > 0f) previousEntry else if (side < 0f) nextEntry else null
  val travel = with(density) { (pill).toPx() }
  if (neighbour != null)
    Row(
      // Clipped short of play and next, which stay put: the neighbour comes out from beside them.
      Modifier.width(pill - 96.dp - 8.dp)
        .fillMaxHeight()
        .clipToBounds()
        .clearAndSetSemantics {}
        .graphicsLayer {
          // Crosses its own (narrower) space in step with the swipe, landing as the swipe ends.
          val p = swipe.offset() / travel
          translationX = size.width * (p - kotlin.math.sign(p))
          alpha = (kotlin.math.abs(p) * 1.5f).coerceIn(0f, 1f)
        }
        .padding(start = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Artwork(neighbour.track, Modifier.size(MINI_ARTWORK).clip(androidx.compose.foundation.shape.CircleShape))
      Column(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
        androidx.compose.foundation.text.BasicText(neighbour.track.title, color = { miniInk() }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
        androidx.compose.foundation.text.BasicText(neighbour.track.artist, color = { miniMuted() }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
      }
    }
  }
}

/** [t]'s progress through the stage [from]..[to], eased in and out so stages hand over smoothly. */
/** The key a page lends its light under, for pages lit by their artwork or mood. */
private fun lightKey(route: SpaceRoute): String? =
  when (route) {
    is SpaceRoute.Collection -> "collection:${route.card.id}"
    is SpaceRoute.PublicArtist -> "artist:${route.id}"
    is SpaceRoute.Replay -> "replay"
    is SpaceRoute.Settings -> "settings"
    else -> null
  }

/** How far past the chrome's top edge a near miss is still kept off the page. */
private val ChromeSlop = 8.dp

private fun tuckStage(t: Float, from: Float, to: Float): Float {
  val x = ((t - from) / (to - from)).coerceIn(0f, 1f)
  return x * x * (3f - 2f * x)
}

private fun playLabel(playing: Boolean, onAir: Boolean) = if (!playing) "Play" else if (onAir) "Stop" else "Pause"
