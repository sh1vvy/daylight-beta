// Copyright (C) 2026 sh1vvy. New adapter for the retained Daylight presentation.
package com.sh1vvy.daylight.next

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.first
import coil3.request.crossfade
import com.sh1vvy.daylight.core.LyricsLookup
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.lyrics.LyricsPanel
import com.sh1vvy.daylight.next.lyrics.LyricsUi
import com.sh1vvy.daylight.next.design.ArtworkPalette
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.loadArtworkPalette
import com.sh1vvy.daylight.next.design.rememberArtworkPalette
import com.sh1vvy.daylight.next.design.rememberArtworkPaletteTarget
import kotlinx.coroutines.launch
import com.sh1vvy.daylight.player.*

@Composable
internal fun RetainedPlayer(
  model: DaylightModel,
  p: DaylightModel.Playback,
  liked: List<Track>,
  host: PlayerHost,
  warm: PlayerWarmth,
  reduced: Boolean,
  openPage: (PlayerDestination) -> Unit,
) {
  val current = p.current ?: return
  val context = LocalContext.current
  val c = MaterialTheme.colorScheme
  // The artwork is the light source: every player colour comes from what's playing.
  val palette = rememberArtworkPalette(current.track.artwork)
  val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
  val colors = palette.playerColors().let { base -> keepsake?.tintPlayer(base) ?: base }
  // Its drift runs only while the player is open, never under the mini player.
  val keepsakeScenery = keepsake?.playerScenery { host.fraction() < .05f }
  // While a Daylight FM station plays, the queue says it's coming from the station.
  val station by model.playingStation.collectAsStateWithLifecycle()
  // The dial: the stations on the air, in Discover's order, so the side tiles can tune either way.
  val dial by model.stations.collectAsStateWithLifecycle()
  val dialAt = dial.indexOfFirst { it.id == station }
  fun neighbour(step: Int) = dial.takeIf { dialAt >= 0 && it.size > 1 }?.let { it[(dialAt + step + it.size) % it.size] }
  val labels = playerLabels()
  val queueSource by model.queueSource.collectAsStateWithLifecycle()
  val track =
    PlayerTrack(
      current.id,
      current.track.title,
      current.track.artist,
      current.track.artwork,
      current.id,
    )
  val queue =
    remember(p.entries, p.lanes) {
      p.entries.mapIndexed { i, it ->
        PlayerTrack(it.id, it.track.title, it.track.artist, it.track.artwork, it.id, p.lanes.getOrElse(i) { com.sh1vvy.daylight.player.PlayerQueueLane.COLLECTION })
      }
    }
  var panel by rememberSaveable { mutableStateOf(PlayerPanel.ARTWORK) }
  BackHandler(panel != PlayerPanel.ARTWORK) { panel = PlayerPanel.ARTWORK }
  // Sideways on a tablet the art keeps its half while lyrics or Up next are open beside it, so it
  // stays lit and its motion cover keeps playing. They open only from their buttons, as on a phone.
  val aside = com.sh1vvy.daylight.next.design.room.playerAside
  // The palette is always deep, so the status bar keeps light icons in every app theme.
  DisposableEffect(model) {
    model.playerStatusBarLight = false
    onDispose { model.playerStatusBarLight = null }
  }
  // Lyrics load with the song, not the panel, so the lyrics button knows if there are any.
  var lyricsAttempt by remember(current.id) { mutableIntStateOf(0) }
  val duration by rememberUpdatedState(p.duration)
  val lyrics by
    produceState<LyricsUi>(LyricsUi.Loading, current.id, lyricsAttempt) {
      value = LyricsUi.Loading
      // Matching other catalogues needs the length: the catalogue's own when it has one (the model
      // has usually fetched these lyrics already), else wait briefly for the player to know it.
      val length =
        current.track.durationMs.takeIf { it > 0 }
          ?: kotlinx.coroutines.withTimeoutOrNull(3_000) { snapshotFlow { duration }.first { it > 0 } }
          ?: duration
      value =
        when (val found = model.lyrics(current.track, length)) {
          is LyricsLookup.Found -> LyricsUi.Ready(found.lyrics)
          LyricsLookup.Missing -> LyricsUi.Missing
          LyricsLookup.Failed -> LyricsUi.Failed
        }
    }
  val open by remember(host) { derivedStateOf { host.fraction() >= 1f } }
  // The motion cover, prepared by [WarmPlayer], plays while the player is open on the artwork.
  val showMotion = open && (panel == PlayerPanel.ARTWORK || aside)
  SideEffect { warm.showMotion = showMotion }
  DisposableEffect(warm) { onDispose { warm.showMotion = false } }
  var menu by remember { mutableStateOf(false) }
  var menuPage by remember { mutableStateOf(MenuPage.MAIN) }
  val jam by model.jam.collectAsState()
  var startingJam by remember { mutableStateOf(false) }
  val jamScope = rememberCoroutineScope()
  LaunchedEffect(menu) { if (menu) menuPage = MenuPage.MAIN }
  // Back steps out of a menu page, then out of the menu; closing the player puts the controls back.
  BackHandler(menu) { if (menuPage != MenuPage.MAIN) menuPage = menuPage.parent() else menu = false }
  LaunchedEffect(open) { if (!open) menu = false }
  // The song's album and artists, looked up once per song while the player is open, so the
  // menu opens with its rows already in place.
  val links by
    produceState(com.sh1vvy.daylight.core.SongLinks(), current.track.key) { value = model.songLinks(current.track) }
  val experience by model.experience.collectAsState()
  // Your own playlists (not Liked music or Episodes for later), only when signed in.
  val playlists =
    remember(experience.playlists, experience.profile) {
      if (experience.profile == null) emptyList()
      else experience.playlists.filter { (it.browseId ?: it.id).removePrefix("VL") !in setOf("LM", "SE") }
    }
  // For the sleep timer's "time left", refreshed while the menu is open.
  val now by
    produceState(System.currentTimeMillis(), menu) {
      while (menu) {
        value = System.currentTimeMillis()
        kotlinx.coroutines.delay(15_000)
      }
    }
  // The other version of this song, when a strict match exists (looked up once per song).
  val otherVersion by
    // Keyed by the track: switching versions keeps the queue slot but changes the track.
    produceState<Track?>(null, current.track.key) { value = runCatching { model.otherVersion(current.track) }.getOrNull() }
  var artwork by remember { mutableStateOf(false) }
  val menuAnchor = remember { arrayOf(Rect.Zero) }
  // The player's two tips, once each, said in the line under the timeline. The timeline's: the
  // track slides ahead a few seconds under the marker and back. Then, on a later open, •••
  // glows once.
  var nudge by remember { mutableFloatStateOf(0f) }
  val latestPlayback by rememberUpdatedState(p)
  val menuGlow = remember { androidx.compose.animation.core.Animatable(0f) }
  LaunchedEffect(open) {
    if (!open || reduced || station != null) return@LaunchedEffect
    val Tips = com.sh1vvy.daylight.next.design.Tips
    kotlinx.coroutines.delay(1_200)
    if (panel != PlayerPanel.ARTWORK || menu) return@LaunchedEffect
    if (Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.TIMELINE)) {
      // Only on a song that has loaded: there's no track to slide until then.
      val duration = kotlinx.coroutines.withTimeoutOrNull(8_000) { snapshotFlow { latestPlayback.duration }.first { it > 0 } } ?: return@LaunchedEffect
      if (panel != PlayerPanel.ARTWORK || menu || !Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.TIMELINE)) return@LaunchedEffect
      Tips.show(com.sh1vvy.daylight.next.design.Tip.TIMELINE)
      val ahead = (30_000f / duration).coerceIn(.04f, .15f)
      val slide = androidx.compose.animation.core.Animatable(0f)
      repeat(2) {
        slide.animateTo(ahead, tween(700, easing = androidx.compose.animation.core.CubicBezierEasing(.3f, 0f, .2f, 1f))) { nudge = value }
        kotlinx.coroutines.delay(250)
        slide.animateTo(0f, androidx.compose.animation.core.spring(.8f, 220f)) { nudge = value }
        kotlinx.coroutines.delay(500)
      }
      kotlinx.coroutines.delay(5_000)
      Tips.quiet(com.sh1vvy.daylight.next.design.Tip.TIMELINE)
    } else if (Tips.mayShow(com.sh1vvy.daylight.next.design.Tip.MENU)) {
      Tips.show(com.sh1vvy.daylight.next.design.Tip.MENU)
      repeat(2) {
        menuGlow.animateTo(1f, tween(520))
        menuGlow.animateTo(0f, tween(900))
      }
      kotlinx.coroutines.delay(4_000)
      Tips.quiet(com.sh1vvy.daylight.next.design.Tip.MENU)
    }
  }
  // Where the sleeve is on screen, so the cover view grows out of it and folds back into it.
  val sleeveBounds = remember { arrayOf(Rect.Zero) }
  val density = LocalDensity.current
  val output: () -> Unit = { showOutputSwitcher(context) }
  val actions =
    PlayerActions(
      model::playPause,
      model::previous,
      model::next,
      { model.seek((it * p.duration).toLong()) },
      model::seek,
      { model.like(current.track) },
      // ••• opens the menu, ← (on a menu page) steps back, × closes it.
      {
        com.sh1vvy.daylight.next.design.Tips.learnt(com.sh1vvy.daylight.next.design.Tip.MENU)
        if (menu && menuPage != MenuPage.MAIN) menuPage = menuPage.parent() else menu = !menu
      },
      { host.close(reduced) },
      { if (menu) menu = false else artwork = true },
      output,
      model::toggleShuffle,
      model::cycleRepeat,
      model::toggleAutoplay,
      model::jump,
      model::remove,
      model::clear,
      {},
      model::move,
      {},
      previousTrack = model::previousTrack,
      dislike = model::dislikeOnAir,
      tunePrevious = { neighbour(-1)?.let { model.playStation(it.id) } },
      tuneNext = { neighbour(1)?.let { model.playStation(it.id) } },
    )
  val playhead =
    rememberPlayerPlayhead(current.id, p.advancing, p.busy, p.duration) { model.playheadSample }
  // Previous is always there, as on every player: past the first 3 s (or on the first song) it
  // starts the song again, otherwise it goes back one.
  val canGoBack = true
  // On a Daylight FM station the player keeps radio's rules and wears the station.
  val onAir =
    station?.let(com.sh1vvy.daylight.core.DaylightFm::station)?.let { s ->
      val nowMs = System.currentTimeMillis()
      val zone = java.time.ZoneId.systemDefault()
      val part = com.sh1vvy.daylight.core.DayPart.of(java.time.LocalTime.now().hour)
      val tile = dial.getOrNull(dialAt)
      val activeShow = s.host?.show(nowMs, zone)
      val showName = tile?.show ?: activeShow?.name
      val hostName = tile?.host ?: s.host?.let { com.sh1vvy.daylight.next.data.HostWords.persona(s, activeShow).let { p -> p.name ?: p.elevenName } }
      com.sh1vvy.daylight.player.OnAir(
        s.voiced,
        showName ?: if (part == com.sh1vvy.daylight.core.DayPart.LATE) "late night" else part.name.lowercase(),
        s.sign,
        host = hostName,
        previousStation = neighbour(-1)?.let(::dialName),
        nextStation = neighbour(1)?.let(::dialName),
      )
    }
  val session =
    PlayerSession(
      p.playing,
      p.busy,
      p.duration,
      canGoBack,
      p.hasNext,
      false,
      liked.any { it.key == current.track.key },
      true,
      p.shuffle,
      p.repeat,
      p.autoplay,
      lyrics == LyricsUi.Missing,
      onAir = onAir,
      source = queueHeader(station, queueSource),
      airLog = p.airLog?.takeIf { onAir != null && it.station == station }?.let { log ->
        com.sh1vvy.daylight.player.OnAirLog(log.tunedAt, log.songs.asReversed().map { com.sh1vvy.daylight.player.AiredSong(it.entry, it.title, it.artist, it.artwork, it.at) })
      },
    )
  // Closing, the player's surface eases into the mini player's own colour (the dock's), so the
  // pill that remains is the same colour the surface became, not a sudden swap.
  val page = com.sh1vvy.daylight.next.design.LocalDaylightColors.current
  val motion =
    remember(host, page.dock, page.text, reduced, density) {
      PlayerSurfaceMotion(
        host::fraction,
        { 0f },
        { host.miniSurface },
        { host.miniArtwork },
        page.dock,
        host::drag,
        { host.release(it, reduced) },
        { host.miniArtworkCorner ?: with(density) { DaylightShape.paneCorner(MINI_ARTWORK).toPx() } },
        miniInk = page.text,
        closing = { host.closing },
        reopen = { host.open(reduced) },
      )
    }
  DaylightPlayer(
    track,
    session,
    playhead,
    queue,
    p.index,
    colors,
    labels,
    actions,
    reduced,
    panel,
    { panel = it },
    { menuAnchor[0] = it },
    // The album's motion cover loops over the still while the player shows its artwork.
    // The album's motion cover loads as the player starts to open and plays once it's open on the
    // artwork, so it's usually moving by the time you look.
    artwork = { modifier ->
      // While the host speaks the cover gives way to the station. A link at a song's end holds the
      // station until the next song starts, so it's that song's cover the station turns into; the
      // opening greeting gives the same cover back.
      var heldFor by remember { mutableStateOf<String?>(null) }
      LaunchedEffect(p.hostSpeaking) {
        if (p.hostSpeaking) heldFor = current.id
        else if (p.duration - playhead.millis > 5_000) heldFor = null
      }
      val onStation = onAir != null && (p.hostSpeaking || heldFor == current.id)
      val sleeveLine =
        listOfNotNull(
            onAir?.segment?.takeIf { dial.getOrNull(dialAt)?.show != null },
            onAir?.host?.let { "Hosted by $it" },
          )
          .joinToString(" · ")
          .ifEmpty { station?.let { STATION_ART[it]?.line } }
      OnAirSleeve(onStation, onAir?.sign ?: "FM", sleeveLine, palette, reduced, modifier.onGloballyPositioned { sleeveBounds[0] = it.boundsInWindow() }) { m ->
        Sleeve(current.track.artwork, palette, m, warm.motion)
      }
    },
    progress = { modifier, clock, _ ->
      var scrub by remember(current.id) { mutableStateOf<Float?>(null) }
      var seekPending by remember(current.id) { mutableStateOf(false) }
      LaunchedEffect(seekPending, current.id) {
        if (!seekPending) return@LaunchedEffect
        // Hold the scrubbed position until the engine reports it, so the track never snaps back
        // to the old reading for a frame while the seek is in flight.
        kotlinx.coroutines.withTimeoutOrNull(700) {
          snapshotFlow { clock.millis }
            .collect { actual ->
              val target = scrub ?: return@collect
              if (kotlin.math.abs(actual - (target * p.duration).toLong()) < 1_000) {
                scrub = null
                seekPending = false
              }
            }
        }
        scrub = null
        seekPending = false
      }
      // On a tablet the times and the quality line read a size up, like the header over them.
      val timeStyle = com.sh1vvy.daylight.next.design.room.let { if (it.playerHeldIn || it.playerAside) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall }
      Column(modifier) {
        DaylightTimeline(
          position = { scrub ?: ((if (p.duration > 0) clock.millis.toFloat() / p.duration else 0f) + nudge) },
          enabled = p.duration > 0 && onAir == null,
          loading = p.busy,
          colors = colors,
          transitionWindow = p.automixWindow?.takeIf { p.duration > 0 }?.let { (it.first.toFloat() / p.duration)..(it.last.toFloat() / p.duration) },
          glow = { 0f },
          onScrub = {
            com.sh1vvy.daylight.next.design.Tips.learnt(com.sh1vvy.daylight.next.design.Tip.TIMELINE)
            seekPending = false
            scrub = it
          },
          onFinish = {
            scrub?.let { model.seek((it * p.duration).toLong()) }
            seekPending = true
          },
          onCancel = {
            scrub = null
            seekPending = false
          },
        )
        val seconds by
          remember(clock, p.duration) {
            derivedStateOf {
              (scrub?.let { (it * p.duration).toLong() } ?: clock.millis)
                .coerceIn(0, p.duration.coerceAtLeast(0)) / 1000
            }
          }
        if (onAir != null)
          // Radio has no times: just that it's live (a dot breathing beside it), which part of the
          // day it's playing, and who's hosting. The host's line is always there, empty on a station
          // without one, so the deck never moves.
          Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            val breath =
              if (reduced) null
              else
                androidx.compose.animation.core.rememberInfiniteTransition(label = "on-air")
                  .animateFloat(.35f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(1_600), androidx.compose.animation.core.RepeatMode.Reverse), label = "on-air-dot")
            Box(Modifier.size(6.dp).graphicsLayer { alpha = breath?.value ?: 1f }.background(colors.accent, androidx.compose.foundation.shape.CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(
              "ON AIR · ${onAir.segment.uppercase()}",
              color = colors.muted,
              style = MaterialTheme.typography.labelSmall.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(.16f, androidx.compose.ui.unit.TextUnitType.Em)),
            )
          }
          Text(
            onAir.host?.let {
              if (dial.getOrNull(dialAt)?.show != null) "Hosted by $it"
              else "${onAir.segment.replaceFirstChar(Char::uppercase)}s with $it"
            }.orEmpty(),
            Modifier.padding(top = 2.dp),
            color = colors.muted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
          )
          }
        else
        Box(Modifier.fillMaxWidth()) {
          // What's really decoding, centred between the times; it fades between songs in the
          // line the times already hold, so nothing shifts.
          // A tip for the player takes the line while it's said.
          val tip = com.sh1vvy.daylight.next.design.Tips.showing?.takeIf { it == com.sh1vvy.daylight.next.design.Tip.TIMELINE || it == com.sh1vvy.daylight.next.design.Tip.MENU }
          androidx.compose.animation.Crossfade(tip?.words ?: p.quality, Modifier.align(Alignment.Center), tween(if (reduced) 0 else 220), label = "quality") { quality ->
            if (quality != null) Text(quality, color = if (tip != null) colors.ink else colors.muted, style = timeStyle, maxLines = 1)
          }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(
            formatTime(seconds),
            color = colors.muted,
            style = timeStyle,
          )
          Text(
            "−" + formatTime((p.duration / 1000 - seconds).coerceAtLeast(0)),
            color = colors.muted,
            style = timeStyle,
          )
        }
        }
      }
    },
    output = { OutputChip(labels.output, colors) },
    onAirMark = { onAir?.let { StationLockup(it.sign, colors.ink, 17.sp) } },
    lyricsContent = { modifier ->
      LyricsPanel(
        lyrics,
        { playhead.millis },
        colors,
        visible = panel == PlayerPanel.LYRICS && open,
        reduced = reduced,
        onSeek = model::seek,
        onRetry = { lyricsAttempt++ },
        modifier = modifier,
      )
    },
    motion = motion,
    peek = { neighbour, modifier -> Peek(neighbour.artwork, modifier) },
    // ••• turns the controls into the menu, in exactly their space; × (or Back, or a tap on the
    // artwork) gives them back.
    menuOpen = menu,
    menuBack = menu && menuPage != MenuPage.MAIN,
    menuContent = { modifier, arrived ->
    // Every page leaves and arrives with the swap (not just the first), so closing from a
    // playlist or the timer flows back into the controls the same way.
    MenuPages(menuPage, reduced, modifier.arrive(arrived, 0)) { page ->
      when (page) {
        MenuPage.MAIN -> {
          // Album and artist wait (dim) until the catalogue has said where they lead.
          Row(Modifier.fillMaxWidth().arrive(arrived, 0), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuTile("Album", Icons.Rounded.Album, colors, links.album != null, Modifier.weight(1f)) {
              links.album?.let { album ->
                menu = false
                openPage(PlayerDestination.Album(album.copy(artwork = current.track.artwork)))
              }
            }
            MenuTile("Artist", Icons.Rounded.Person, colors, links.artists.isNotEmpty(), Modifier.weight(1f)) {
              val only = links.artists.singleOrNull()
              if (only != null) {
                menu = false
                openPage(PlayerDestination.Artist(only.first, only.second))
              } else if (links.artists.isNotEmpty()) menuPage = MenuPage.ARTISTS
            }
            MenuTile("Playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, colors, experience.profile != null, Modifier.weight(1f)) { menuPage = MenuPage.PLAYLISTS }
            MenuTile("Share", Icons.Rounded.Share, colors, current.track.provider == model.providerId, Modifier.weight(1f)) {
              menu = false
              shareSong(context, current.track)
            }
            // Shows the time left once it's set.
            MenuTile(sleepLeft(p.sleepAt, now) ?: "Sleep", Icons.Rounded.Bedtime, colors, true, Modifier.weight(1f)) { menuPage = MenuPage.SLEEP }
          }
          Spacer(Modifier.height(8.dp))
          // Queue and sound share a line, as starting and joining a Jam do below.
          Row(Modifier.arrive(arrived, 1)) {
            Box(Modifier.weight(1f)) {
              MenuRow(stringResource(R.string.add_queue), Icons.AutoMirrored.Rounded.QueueMusic, colors) {
                model.add(current.track)
                menu = false
              }
            }
            Box(Modifier.weight(1f)) { SoundRow(colors) { menuPage = MenuPage.SOUND } }
          }
          // Out of a Jam, starting one and joining one share the line: the menu has the controls'
          // height, and a row more would fall below it.
          Row(Modifier.arrive(arrived, 2)) {
            Box(Modifier.weight(1f)) {
              JamRow(jam, colors) {
                if (jam == null || jam?.link == com.sh1vvy.daylight.next.jam.JamLink.ENDED) {
                  startingJam = true
                  jamScope.launch {
                    val code = model.startJam()
                    startingJam = false
                    // Straight to the invite: the code is only useful once it's been sent.
                    if (code != null) shareJam(context, code)
                  }
                }
                menuPage = MenuPage.JAM
              }
            }
            if (!jam.inOne && !startingJam) Box(Modifier.weight(1f)) {
              JoinJamRow(colors) { menuPage = MenuPage.JOIN_JAM }
            }
          }
          if (otherVersion != null) Box(Modifier.arrive(arrived, 3)) {
            val other = otherVersion!!
            MenuRow(if (other.isCatalogAudio) "Play the official audio" else "Play the music video", Icons.Rounded.SwapHoriz, colors) {
              model.switchVersion(current, other)
              menu = false
            }
          }
        }
        MenuPage.ARTISTS -> {
          MenuTitle("Artists", colors)
          links.artists.forEach { (id, name) ->
            MenuRow(name, Icons.Rounded.Person, colors) {
              menu = false
              openPage(PlayerDestination.Artist(id, name))
            }
          }
        }
        MenuPage.PLAYLISTS -> {
          MenuTitle("Add to playlist", colors)
          MenuRow("New playlist", Icons.Rounded.Add, colors) { menuPage = MenuPage.NEW_PLAYLIST }
          playlists.forEach { playlist ->
            MenuRow(playlist.title, null, colors, leading = { PlaylistCover(playlist.artwork, colors) }) {
              model.addToPlaylist(playlist, current.track)
              menu = false
            }
          }
        }
        MenuPage.NEW_PLAYLIST -> {
          MenuTitle("New playlist", colors)
          NewPlaylistField(colors) { name ->
            model.createPlaylist(name, current.track)
            menu = false
          }
        }
        MenuPage.JAM ->
          JamPage(
            jam,
            startingJam,
            colors,
            onInvite = { jam?.code?.let { shareJam(context, it) } },
            onLeave = {
              model.leaveJam()
              menu = false
            },
          )
        MenuPage.JOIN_JAM ->
          JoinJamPage(colors) { code ->
            model.enterJam(code, typed = true).also { if (it == null) menu = false }
          }
        MenuPage.SOUND ->
          SoundPage(colors) {
            menu = false
            openPage(PlayerDestination.Equalizer)
          }
        MenuPage.SLEEP -> {
          MenuTitle("Sleep timer", colors)
          SleepTimerPage(p.sleepAt, now, colors) { minutes ->
            model.sleep(minutes)
            menu = false
          }
        }
      }
    }
    },
    scenery = keepsakeScenery,
  )
  // A failed song says so in the player's own light, easing down from the top, not a stock card.
  androidx.compose.animation.AnimatedVisibility(
    p.error,
    Modifier.statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
    enter = androidx.compose.animation.fadeIn(tween(if (reduced) 150 else 220)) +
      androidx.compose.animation.slideInVertically(spring(.92f, 240f)) { if (reduced) 0 else -it / 2 },
    exit = androidx.compose.animation.fadeOut(tween(150)),
  ) {
    Row(
      Modifier.background(colors.container, androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = colors.accent)
      Spacer(Modifier.width(10.dp))
      Text(stringResource(R.string.playback_failure), color = colors.ink, style = MaterialTheme.typography.bodyMedium)
    }
  }
  // ••• glowing for its tip: soft light behind the button, feathered to nothing.
  if (menuGlow.value > 0f)
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
      val at = menuAnchor[0]
      if (at == Rect.Zero) return@Canvas
      drawCircle(
        androidx.compose.ui.graphics.Brush.radialGradient(
          listOf(colors.ink.copy(alpha = .28f * menuGlow.value), androidx.compose.ui.graphics.Color.Transparent),
          center = at.center,
          radius = at.width,
        ),
        radius = at.width,
        center = at.center,
      )
    }
  CoverView(artwork, current.track.artwork, sleeveBounds[0], palette.deep, reduced) { artwork = false }
}

/**
 * Gets the player ready as a song starts, not when it's opened: the sleeve's large cover goes into
 * memory, the palette is computed and the album's motion cover is looked up, for the current song
 * and the next one. The current song's motion cover is also prepared, paused, so opening the
 * player only has to show it. [RetainedPlayer] exists only while open, so this lives beside it.
 */
@Composable
internal fun WarmPlayer(model: DaylightModel, p: DaylightModel.Playback, warm: PlayerWarmth, reduced: Boolean) {
  val context = LocalContext.current
  val tracks = listOfNotNull(p.current, p.entries.getOrNull(p.index + 1)).map { it.track }
  for (track in tracks)
    key(track.key) {
      LaunchedEffect(track.artwork) {
        val loader = coil3.SingletonImageLoader.get(context)
        launch { artworkAt(track.artwork, LARGE_ARTWORK_PX)?.let { loader.execute(sleeveRequest(context, it)) } }
        launch { track.artwork?.let { loadArtworkPalette(context, it) } }
        launch { runCatching { model.motionArtwork(track) } }
      }
    }
  val current = p.current?.track
  val motion by
    produceState<String?>(null, current?.key) { value = current?.let { runCatching { model.motionArtwork(it) }.getOrNull() } }
  // The sleeve is as wide as the screen: a larger rendition (Apple's go to 2160 px at 20 Mbps)
  // only makes the first frame slower to arrive.
  val width = LocalContext.current.resources.displayMetrics.widthPixels
  warm.motion =
    motion?.takeIf { !reduced }?.let { url ->
      key(url) { rememberSilentVideo(url, maxSize = width, play = warm.showMotion, maxBitrate = MOTION_MAX_BITRATE) }
    }
}

/** What [WarmPlayer] has ready for the player: the motion cover, and whether the player shows it now. */
@Stable
internal class PlayerWarmth {
  var motion: SilentVideo? by mutableStateOf(null)
  var showMotion by mutableStateOf(false)
}

/** 1080 px motion covers look the same above this on a phone; Apple's top rendition is ~10 Mbps. */
private const val MOTION_MAX_BITRATE = 6_000_000

/** The sleeve's large cover; [WarmPlayer] and [Sleeve] share it so both hit one cache entry. */
private fun sleeveRequest(context: android.content.Context, url: String) =
  artworkRequest(context, url, LARGE_ARTWORK_PX).newBuilder().crossfade(250).build()

/** A page the player's menu leads to. */
internal sealed interface PlayerDestination {
  data class Album(val card: com.sh1vvy.daylight.core.CatalogCard) : PlayerDestination

  data class Artist(val id: String, val name: String) : PlayerDestination

  data object Equalizer : PlayerDestination
}

private enum class MenuPage { MAIN, ARTISTS, PLAYLISTS, NEW_PLAYLIST, SLEEP, SOUND, JAM, JOIN_JAM }

/** Where ← leads from a menu page. */
private fun MenuPage.parent() = if (this == MenuPage.NEW_PLAYLIST) MenuPage.PLAYLISTS else MenuPage.MAIN

/** "23 min", "End of song", or null when the sleep timer is off. */
private fun sleepLeft(at: Long?, now: Long): String? =
  when {
    at == null -> null
    at < 0 -> "Song end"
    else -> "${((at - now + 59_999) / 60_000).coerceAtLeast(1)} min"
  }

internal fun shareSong(context: android.content.Context, track: Track) {
  val send =
    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      // Daylight's own page for the song: opens in Daylight where it's installed, and links on to
      // YouTube Music, Apple Music, Spotify and song.link for everyone else.
      putExtra(android.content.Intent.EXTRA_TEXT, "${track.title} · ${track.artist}\n${com.sh1vvy.daylight.next.data.Shares.songLink(track)}")
    }
  context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Mini-player cover size; the player folds its sleeve into exactly this. */
internal val MINI_ARTWORK = 44.dp

internal fun ArtworkPalette.playerColors() =
  PlayerColors(
    background = deep,
    ink = ink,
    muted = muted,
    accent = glow,
    container = tone,
    onAccent = onGlow,
  )

/**
 * The full-bleed sleeve. It opens from the 44dp mini cover and is resized every frame while
 * docking, so the decode size is fixed: letting Coil size from layout would decode the 1400 px
 * cover at the 116 px it measured first and stretch that across the screen.
 */
@Composable
private fun Sleeve(artwork: String?, palette: ArtworkPalette, modifier: Modifier, motion: SilentVideo? = null) {
  val context = LocalContext.current
  val large = remember(artwork) { artworkAt(artwork, LARGE_ARTWORK_PX) }
  // Warmed as the song started (see [WarmPlayer]), so it's usually in memory and shows on the
  // first frame; the crossfade only runs when it really had to load.
  val request = remember(large) { large?.let { sleeveRequest(context, it) } }
  Box(modifier.background(palette.tone)) {
    if (artwork != null) {
      // The mini cover's small image stands in if the large one still has to load.
      if (large != artwork) AsyncImage(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
      AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
    // Fades in over the still once its first frame is ready; released as soon as it's not shown.
    motion?.let { SilentVideoSurface(it, Modifier.fillMaxSize()) }
  }
}

/** A playlist's cover in the menu: a small pane (the shape for playlists). */
@Composable
private fun PlaylistCover(artwork: String?, colors: PlayerColors) {
  val px = with(LocalDensity.current) { artworkRequestPx(40.dp.roundToPx()) }
  val shape = androidx.compose.foundation.shape.RoundedCornerShape(DaylightShape.paneCorner(40.dp))
  Box(Modifier.size(40.dp).background(colors.container, shape).clip(shape)) {
    artworkAt(artwork, px)?.let { AsyncImage(rememberArtwork(it, px), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
  }
}

/** A neighbouring song's sleeve while the artwork is swiped: its large cover, usually warmed already. */
@Composable
private fun Peek(artwork: String?, modifier: Modifier) {
  val context = LocalContext.current
  val request = remember(artwork) { artworkAt(artwork, LARGE_ARTWORK_PX)?.let { sleeveRequest(context, it) } }
  val palette = rememberArtworkPaletteTarget(artwork)
  Box(modifier.background(palette.tone)) {
    if (request != null) AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
  }
}

/** How a station is named on the dial's tiles: its call sign, as the lockup says it ("Chill", "Hip Hop", "FM"). */
private fun dialName(tile: DaylightModel.StationTile): String =
  if (tile.sign == "FM") "Daylight" else tile.sign.lowercase().split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

/** A station names itself; otherwise the queue says what it was started from, if anything. */
private fun queueHeader(station: String?, source: DaylightModel.QueueSource?): com.sh1vvy.daylight.player.QueueHeader? {
  station?.let(com.sh1vvy.daylight.core.DaylightFm::station)?.let {
    return com.sh1vvy.daylight.player.QueueHeader(it.name, STATION_ART[it.id]?.drawable, com.sh1vvy.daylight.player.SourceShape.WINDOW)
  }
  source ?: return null
  val shape =
    when (source.kind) {
      "artist" -> com.sh1vvy.daylight.player.SourceShape.SUN
      "radio", "mix" -> com.sh1vvy.daylight.player.SourceShape.WINDOW
      else -> com.sh1vvy.daylight.player.SourceShape.PANE
    }
  return com.sh1vvy.daylight.player.QueueHeader(source.title, source.artwork, shape)
}

private fun formatTime(seconds: Long): String =
  "${seconds/60}:${(seconds%60).toString().padStart(2,'0')}"

@Composable
private fun playerLabels() =
  PlayerLabels(
    play = stringResource(R.string.play),
    pause = stringResource(R.string.pause),
    previous = stringResource(R.string.previous),
    next = stringResource(R.string.next),
    lyrics = stringResource(R.string.lyrics),
    queue = stringResource(R.string.queue),
    output = stringResource(R.string.output),
    close = stringResource(R.string.close),
    like = stringResource(R.string.like),
    menu = stringResource(R.string.more),
    shuffle = stringResource(R.string.shuffle),
    repeat = stringResource(R.string.repeat),
    autoplay = stringResource(R.string.autoplay),
    remove = stringResource(R.string.remove),
    clear = stringResource(R.string.clear_queue),
    shuffleOn = "Shuffle on",
    shuffleOff = "Shuffle off",
    repeatOne = "Repeat one",
    repeatAll = "Repeat all",
    repeatOff = "Repeat off",
    autoplayOn = "Autoplay on",
    autoplayOff = "Autoplay off",
    returnToPlayer = stringResource(R.string.return_player),
    continuePlaying = stringResource(R.string.continue_playing),
    from = "From %s",
    queueEmpty = stringResource(R.string.queue_empty),
    reorder = stringResource(R.string.reorder),
    moveEarlier = stringResource(R.string.earlier),
    moveLater = stringResource(R.string.later),
  )

/**
 * The cover and the station turning into each other: as the host starts the artwork recedes
 * (a little smaller, softening, fading into the player) while the station's lockup grows out of
 * it, with what the station is in a few words beneath; as the host finishes the lockup gives way
 * to whichever cover is there by then.
 */
@Composable
private fun OnAirSleeve(
  onStation: Boolean,
  sign: String,
  line: String?,
  palette: com.sh1vvy.daylight.next.design.ArtworkPalette,
  reduced: Boolean,
  modifier: Modifier,
  sleeve: @Composable (Modifier) -> Unit,
) {
  val shown by animateFloatAsState(if (onStation) 1f else 0f, tween(if (reduced) 150 else 650, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "on-air-morph")
  Box(modifier) {
    sleeve(
      Modifier.fillMaxSize().graphicsLayer {
        if (shown <= 0f) return@graphicsLayer
        val scale = 1f - .08f * shown
        scaleX = scale
        scaleY = scale
        alpha = 1f - shown
        // Softening a still cover through the change (not a scrolling surface), where the platform blurs.
        if (!reduced && android.os.Build.VERSION.SDK_INT >= 31 && shown > .02f)
          renderEffect = androidx.compose.ui.graphics.BlurEffect(36f * shown, 36f * shown)
      }
    )
    if (shown > 0f)
      Box(Modifier.fillMaxSize(), contentAlignment = BiasAlignment(0f, -.16f)) {
        Column(
          Modifier.graphicsLayer {
            alpha = shown
            val scale = .9f + .1f * shown
            scaleX = scale
            scaleY = scale
          },
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          StationLockup(sign, palette.ink, 40.sp)
          if (line != null)
            Text(
              line,
              Modifier.padding(top = 6.dp),
              style =
                androidx.compose.ui.text.TextStyle(
                  fontFamily = com.sh1vvy.daylight.next.design.AppFont,
                  fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                  fontSize = 12.5.sp,
                  lineHeight = 16.sp,
                ),
              color = palette.ink.copy(alpha = .72f),
              maxLines = 1,
            )
        }
      }
  }
}
