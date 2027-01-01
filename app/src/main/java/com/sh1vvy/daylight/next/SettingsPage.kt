// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.data.LastFmState
import com.sh1vvy.daylight.next.data.SpotifyState
import com.sh1vvy.daylight.next.data.regionName
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Settings: everything Daylight lets you choose, on one page that grows out of your picture on Home
 * (CardReveal) and folds back into it. You lead it: that picture, flown up and lit softly from
 * behind, your name large. Below, quiet groups on solid surfaces; the look is picked from small
 * paintings of each theme, and the page takes the new light as you tap one. A row that leads
 * deeper (sound, region, credits) grows its own page out of itself the same way.
 */

/** Settings' pages: the main page and the ones its rows open. */
internal enum class SettingsSection(val key: String, val title: String) {
  MAIN("main", "Settings"),
  SOUND("sound", "Sound"),
  EQUALIZER("equalizer", "Equalizer"),
  REGION("region", "Music region"),
  FM_KEYS("fm-keys", "Your own keys"),
  BACKUP("backup", "Backup"),
  CREDITS("credits", "Credits");

  /** The tile this page grows out of (CardReveal). */
  val cardKey: String
    get() = "settings:$key"

  companion object {
    fun of(key: String?) = entries.firstOrNull { it.key == key } ?: MAIN
  }
}

@Composable
internal fun SettingsPage(
  section: SettingsSection,
  state: ExperienceState,
  theme: String,
  model: DaylightModel,
  onBack: () -> Unit,
  onOpen: (SettingsSection) -> Unit,
  onCard: (CatalogCard) -> Unit,
  onTheme: (String) -> Unit,
  onSignIn: () -> Unit,
  onSignOut: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val reveal = rememberCardReveal(section.cardKey)
  val scroll = rememberScrollState()
  // The mini player and dock take the page's colour, as on album, playlist and artist pages.
  LendPageLight("settings", c)
  CompositionLocalProvider(LocalCardReveal provides reveal) {
    Box(Modifier.fillMaxSize().cardReveal(reveal).background(c.background).testTag("settings-${section.key}")) {
      when (section) {
        SettingsSection.MAIN -> SettingsMain(scroll, state, theme, model, onOpen, onCard, onTheme, onSignIn, onSignOut)
        SettingsSection.SOUND -> SettingsSub(section, scroll) { SoundSettings() }
        SettingsSection.EQUALIZER -> EqualizerPage(scroll)
        SettingsSection.REGION -> RegionSettings(state.region) { code ->
          model.setRegion(code)
          onBack()
        }
        SettingsSection.FM_KEYS -> SettingsSub(section, scroll) { FmKeysSettings() }
        SettingsSection.BACKUP -> SettingsSub(section, scroll) { BackupSettings() }
        SettingsSection.CREDITS -> CreditsSettings()
      }
      SettingsBar(if (section == SettingsSection.MAIN) "Settings" else section.title, scroll, onBack)
    }
  }
}

/** Back, on the page's own colour; the title sets in the bar once the page's header has scrolled away. */
@Composable
private fun SettingsBar(title: String, scroll: ScrollState, onBack: () -> Unit) {
  val c = LocalDaylightColors.current
  val density = androidx.compose.ui.platform.LocalDensity.current
  val set = { (scroll.value / with(density) { 120.dp.toPx() }).coerceIn(0f, 1f) }
  Box(Modifier.fillMaxWidth()) {
    // Solid colour that thins to nothing below the bar, so the rows never meet an edge.
    Box(
      Modifier.fillMaxWidth()
        .windowInsetsTopHeight(WindowInsets.statusBars.add(WindowInsets(top = 56.dp + 28.dp)))
        .graphicsLayer { alpha = set() }
        .background(Brush.verticalGradient(0f to c.background, .66f to c.background, 1f to c.background.copy(alpha = 0f)))
    )
    Row(Modifier.statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(48.dp).pressable(onClickLabel = "Back", onClick = onBack).testTag("settings-back"), contentAlignment = Alignment.Center) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = c.text)
      }
      Text(
        title,
        Modifier.padding(start = 4.dp).graphicsLayer {
          val t = set()
          alpha = t
          translationY = (1f - t) * 8.dp.toPx()
        },
        style = Voice.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.2).sp),
        color = c.text,
      )
    }
  }
}

/** Content arrives in order: each group rises a step after the one above (24 ms apart, at most 6). */
@Composable
internal fun rememberArrivals(count: Int): List<Animatable<Float, *>> {
  val reduced = LocalReducedMotion.current
  val arrivals = remember { List(count) { Animatable(if (reduced) 1f else 0f) } }
  LaunchedEffect(arrivals) {
    arrivals.forEachIndexed { i, a ->
      if (a.value < 1f) launch {
        delay(30L + 24L * i.coerceAtMost(6))
        a.animateTo(1f, tween(420, easing = SettingsArrive))
      }
    }
  }
  return arrivals
}

private val SettingsArrive = CubicBezierEasing(.2f, .8f, .2f, 1f)

private fun Modifier.arriving(progress: Animatable<Float, *>) =
  graphicsLayer {
    val p = progress.value
    alpha = p
    translationY = (1f - p) * 22.dp.toPx()
    compositingStrategy = CompositingStrategy.ModulateAlpha
  }

@Composable
private fun SettingsMain(
  scroll: ScrollState,
  state: ExperienceState,
  theme: String,
  model: DaylightModel,
  onOpen: (SettingsSection) -> Unit,
  onCard: (CatalogCard) -> Unit,
  onTheme: (String) -> Unit,
  onSignIn: () -> Unit,
  onSignOut: () -> Unit,
) {
  val c = LocalDaylightColors.current
  val context = LocalContext.current
  val app = context.applicationContext as DaylightApp
  val fmScope = rememberCoroutineScope()
  val scope = rememberCoroutineScope()
  val playback by model.playback.collectAsStateWithLifecycle()
  val sound by model.sound.collectAsStateWithLifecycle()
  val crossfade by model.crossfade.collectAsStateWithLifecycle()
  val automix by model.automix.collectAsStateWithLifecycle()
  val startOnDiscover by model.startOnDiscover.collectAsStateWithLifecycle()
  val homeAi by model.homeAi.collectAsStateWithLifecycle()
  val hostVoice by model.hostVoice.collectAsStateWithLifecycle()
  val downloads by model.downloads.collectAsStateWithLifecycle()
  val searches by model.recentSearches.collectAsStateWithLifecycle()
  val bufferLimit by model.bufferLimitMb.collectAsStateWithLifecycle()
  val bufferUsed by model.bufferUsed.collectAsStateWithLifecycle()
  val phone by model.onPhone.collectAsStateWithLifecycle()
  val lastFm by app.lastFm.state.collectAsStateWithLifecycle()
  val lastFmImport by app.lastFmHistory.progress.collectAsStateWithLifecycle()
  val lastFmWaiting by app.lastFmScrobbler.waiting.collectAsStateWithLifecycle()
  val lastScrobble by app.lastFmScrobbler.last.collectAsStateWithLifecycle()
  val spotify by app.spotify.state.collectAsStateWithLifecycle()
  val drive by app.driveBackup.state.collectAsStateWithLifecycle()
  val arrivals = rememberArrivals(8)

  // Location is Android's to give and take back: read it again whenever the page comes back.
  fun located() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
  var weatherOn by remember { mutableStateOf(located()) }
  var lockSet by remember { mutableStateOf(LockArtworkSettings.isSet(context)) }
  var lockAnimate by remember { mutableStateOf(LockArtworkSettings.animate(LockArtworkSettings.prefs(context))) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          weatherOn = located()
          lockSet = LockArtworkSettings.isSet(context)
        }
      }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  fun appDetails() = context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    weatherOn = granted
    model.weatherAnswered(granted)
    // Asked before and refused for good: only Android's own page can allow it now.
    if (!granted) appDetails()
  }

  var artworkBytes by remember { mutableStateOf<Long?>(null) }
  var downloadBytes by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(Unit) { artworkBytes = model.imageCacheBytes() }
  LaunchedEffect(downloads.size) { downloadBytes = model.downloadedBytes() }

  KeepsakeArrival(onTheme)
  SettingsLayout(scroll, hero = { SettingsHero(state, arrivals[0], onSignIn, onSignOut) }) {
    SettingsGroup("Look", arrivals[1]) {
      ThemePicker(theme, onTheme)
      // A keepsake with its own lettering can be set in it or not.
      com.sh1vvy.daylight.next.design.LocalKeepsake.current?.takeIf { it.font != null }?.let { keepsake ->
        val own = com.sh1vvy.daylight.next.design.Keepsake.ownType.value
        Hairline()
        SettingRow(
          Icons.Rounded.TextFields,
          "${keepsake.title}'s lettering",
          if (own) "The whole app in its lettering" else "Daylight's own type",
          onClick = { com.sh1vvy.daylight.next.design.Keepsake.setOwnType(context, !own) },
        ) { DaylightSwitch(own) }
      }
      Hairline()
      SettingRow(
        Icons.Rounded.FilterDrama,
        "Weather in the sky",
        null,
        onClick = { if (weatherOn) appDetails() else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) },
      ) { DaylightSwitch(weatherOn) }
      Hairline()
      SettingRow(
        Icons.Rounded.AutoAwesome,
        "Home arranged by AI",
        "Gemini gets a summary of what you play",
        onClick = { model.setHomeAi(!homeAi) },
      ) { DaylightSwitch(homeAi) }
      Hairline()
      SettingRow(
        Icons.Rounded.Explore,
        "Open on",
        null,
      )
      ChoiceRow(listOf(false, true), startOnDiscover, { if (it) "Discover" else "Home" }) { model.setStartOnDiscover(it) }
      Hairline()
      SettingRow(
        Icons.Rounded.Wallpaper,
        "Lock screen",
        null,
        onClick = { runCatching { context.startActivity(LockArtworkSettings.picker(context)) } },
      ) { if (lockSet) DaylightSwitch(true) else Chevron() }
      if (lockSet) {
        Hairline()
        SettingRow(
          Icons.Rounded.Animation,
          "Move the cover",
          null,
          onClick = {
            lockAnimate = !lockAnimate
            LockArtworkSettings.setAnimate(context, lockAnimate)
          },
        ) { DaylightSwitch(lockAnimate) }
      }
    }

    SettingsGroup("Listening", arrivals[2]) {
      SettingRow(
        Icons.Rounded.GraphicEq,
        "Sound quality",
        sound.tier.title + " · " + sound.addons.size.let { if (it == 0) "no add-ons" else if (it == 1) "1 add-on" else "$it add-ons" },
        modifier = Modifier.cardOrigin(SettingsSection.SOUND.cardKey, RowShape),
        onClick = { onOpen(SettingsSection.SOUND) },
      ) { Chevron() }
      Hairline()
      val eq by app.equalizer.state.collectAsStateWithLifecycle()
      SettingRow(
        Icons.Rounded.Equalizer,
        "Equalizer",
        if (eq.enabled) eq.selected.name else "Off",
        modifier = Modifier.cardOrigin(SettingsSection.EQUALIZER.cardKey, RowShape),
        onClick = { onOpen(SettingsSection.EQUALIZER) },
      ) { Chevron() }
      Hairline()
      SettingRow(
        Icons.Rounded.Waves,
        "Automix",
        null,
        onClick = { model.setAutomix(automix.copy(on = !automix.on)) },
      ) { DaylightSwitch(automix.on) }
      if (automix.on) {
        ChoiceRow(com.sh1vvy.daylight.core.automix.AutomixStyle.entries, automix.style, { it.name.lowercase().replaceFirstChar(Char::uppercase) }) {
          model.setAutomix(automix.copy(style = it))
        }
        SettingRow(
          Icons.Rounded.Mic,
          "Avoid cutting vocals",
          null,
          onClick = { model.setAutomix(automix.copy(avoidVocals = !automix.avoidVocals)) },
        ) { DaylightSwitch(automix.avoidVocals) }
      }
      Hairline()
      SettingRow(
        Icons.Rounded.Tune,
        "Crossfade",
        if (automix.on) "Off while Automix is on" else null,
      )
      if (!automix.on) ChoiceRow(listOf(0, 3, 6, 9, 12), crossfade, { if (it == 0) "Off" else "${it}s" }) { model.setCrossfade(it) }
      Hairline()
      SettingRow(
        Icons.Rounded.AllInclusive,
        "Autoplay",
        null,
        onClick = model::toggleAutoplay,
      ) { DaylightSwitch(playback.autoplay) }
      Hairline()
      SettingRow(
        Icons.Rounded.MusicNote,
        "Prefer music only",
        null,
        onClick = { model.setPreferMusicOnly(!state.preferMusicOnly) },
      ) { DaylightSwitch(state.preferMusicOnly) }
    }

    SettingsGroup("For you", arrivals[3]) {
      SettingRow(
        Icons.Rounded.Public,
        "Music region",
        regionName(state.region) ?: "Automatic",
        modifier = Modifier.cardOrigin(SettingsSection.REGION.cardKey, RowShape),
        onClick = { onOpen(SettingsSection.REGION) },
      ) { Chevron() }
    }

    SettingsGroup("Daylight FM", arrivals[4]) {
      val phononEnabled by model.phononEnabled.collectAsStateWithLifecycle()
      SettingRow(
        Icons.Rounded.RecordVoiceOver,
        "Host voice",
        null,
      )
      ChoiceRow(listOf("eleven", "phonon"), if (hostVoice == "eleven") "eleven" else "phonon", { mapOf("eleven" to "Studio", "phonon" to "On phone")[it].orEmpty() }) {
        model.setHostVoice(it)
        if (it == "phonon") model.setPhononEnabled(true)
      }
      Hairline()
      SettingRow(
        Icons.Rounded.PhoneAndroid,
        "On-device voice processing",
        null,
        onClick = { model.setPhononEnabled(!phononEnabled) },
      ) { DaylightSwitch(phononEnabled) }
      Hairline()
      var talk by remember { mutableStateOf(ListeningService.TALK_USUAL) }
      LaunchedEffect(Unit) {
        talk =
          app.library.setting(ListeningService.FM_TALK)?.takeIf(String::isNotBlank)
            ?: app.library.setting(ListeningService.talkKey("host"))?.takeIf(String::isNotBlank)
            ?: ListeningService.TALK_USUAL
      }
      SettingRow(
        Icons.Rounded.Radio,
        "How much hosts talk",
        null,
      )
      ChoiceRow(
        listOf(ListeningService.TALK_USUAL, ListeningService.TALK_LESS, ListeningService.TALK_MUSIC),
        talk,
        { mapOf(ListeningService.TALK_USUAL to "Usual", ListeningService.TALK_LESS to "Less", ListeningService.TALK_MUSIC to "Music first")[it].orEmpty() },
      ) { choice ->
        talk = choice
        fmScope.launch {
          app.library.setting(ListeningService.FM_TALK, choice)
          for (station in com.sh1vvy.daylight.core.DaylightFm.stations.filter { it.voiced }) {
            app.library.setting(ListeningService.talkKey(station.id), choice)
          }
        }
      }
      Hairline()
      SettingRow(
        Icons.Rounded.Key,
        "Your own keys",
        null,
        modifier = Modifier.cardOrigin(SettingsSection.FM_KEYS.cardKey, RowShape),
        onClick = { onOpen(SettingsSection.FM_KEYS) },
      ) { Chevron() }
    }

    val lastFmShown = lastFm != LastFmState.Unavailable
    val spotifyShown = spotify != SpotifyState.Unavailable
    if (lastFmShown || spotifyShown)
      SettingsGroup("Connected", arrivals[5]) {
        if (lastFmShown) {
          val s = lastFm
          // Disconnecting forgets the imported history too, so it asks first, in the row itself.
          var leaving by remember(s) { mutableStateOf(false) }
          SettingRow(
            Icons.Rounded.Equalizer,
            "Last.fm",
            when (s) {
              is LastFmState.Connected ->
                when {
                  leaving -> "Your history leaves Replay"
                  lastFmImport != null && lastFmImport!!.total > 0 -> "Scrobbling as ${s.name} · bringing in your history, ${lastFmImport!!.kept * 100 / lastFmImport!!.total}%"
                  lastFmWaiting > 0 -> "Scrobbling as ${s.name} · ${if (lastFmWaiting == 1) "1 song" else "$lastFmWaiting songs"} waiting to send"
                  lastScrobble != null -> "Scrobbling as ${s.name} · last sent ${lastScrobble!!.title}"
                  else -> "Scrobbling as ${s.name}"
                }
              LastFmState.Waiting -> "Waiting for Last.fm…"
              else -> null
            },
          ) {
            when {
              leaving -> {
                TextAction("Keep", quiet = true) { leaving = false }
                TextAction("Disconnect") { app.lastFm.disconnect() }
              }
              s is LastFmState.Connected -> TextAction("Disconnect") { leaving = true }
              else -> TextAction("Connect", s != LastFmState.Waiting) { app.lastFm.connect { url -> openSignIn(context, url) } }
            }
          }
        }
        if (lastFmShown && spotifyShown) Hairline()
        if (spotifyShown) {
          val s = spotify
          SettingRow(
            Icons.Rounded.LibraryMusic,
            "Spotify",
            when (s) {
              is SpotifyState.Connected -> "Connected as ${s.name}"
              SpotifyState.Waiting -> "Waiting for Spotify…"
              else -> null
            },
          ) {
            TextAction(if (s is SpotifyState.Connected) "Disconnect" else "Connect", s != SpotifyState.Waiting) {
              if (s is SpotifyState.Connected) app.spotify.disconnect() else app.spotify.connect { url -> openSignIn(context, url) }
            }
          }
        }
      }

    SettingsGroup("On this phone", arrivals[6]) {
      SettingRow(
        Icons.Rounded.Backup,
        "Backup",
        drive.problem ?: drive.account?.let { account -> "Daily to $account's Drive" + (drive.lastAt?.let { " · ${backupWhen(it)}" } ?: "") },
        modifier = Modifier.cardOrigin(SettingsSection.BACKUP.cardKey, RowShape),
        onClick = { onOpen(SettingsSection.BACKUP) },
      ) { Chevron() }
      Hairline()
      val kept = downloads.values.filter { it.state == com.sh1vvy.daylight.next.playback.SongDownload.State.DONE }
      SettingRow(
        Icons.Rounded.DownloadDone,
        "Downloads",
        if (kept.isEmpty()) "None"
        else listOfNotNull(if (kept.size == 1) "1 song" else "${kept.size} songs", downloadBytes?.takeIf { it > 0 }?.let(::bytes)).joinToString(" · "),
        onClick = if (kept.isEmpty()) null else ({ onCard(downloadsCard(kept.map { it.track })) }),
      ) { if (kept.isNotEmpty()) Chevron() }
      Hairline()
      // The streaming buffer: songs played to the end stay whole in it, and play offline.
      val whole = phone.count { !it.downloaded }
      SettingRow(
        Icons.Rounded.Storage,
        "Songs as you play them",
        listOf(
            "${bytes(bufferUsed)} of ${bufferSize(bufferLimit)}",
            if (whole == 1) "1 song offline" else "$whole songs offline",
          )
          .joinToString(" · "),
      )
      ChoiceRow(com.sh1vvy.daylight.next.playback.AudioBuffer.SIZES_MB, bufferLimit, ::bufferSize) { model.setBufferLimit(it) }
      Hairline()
      SettingRow(
        Icons.Rounded.Image,
        "Saved artwork",
        artworkBytes?.let { if (it > 0) bytes(it) else "Nothing saved" } ?: " ",
      ) {
        TextAction("Clear", (artworkBytes ?: 0) > 0) {
          scope.launch {
            model.clearImageCache()
            artworkBytes = model.imageCacheBytes()
          }
        }
      }
      Hairline()
      SettingRow(
        Icons.Rounded.History,
        "Search history",
        when (searches.size) {
          0 -> "Nothing remembered"
          1 -> "1 recent search"
          else -> "${searches.size} recent searches"
        },
      ) { TextAction("Clear", searches.isNotEmpty()) { model.forgetSearches() } }
    }

    SettingsAbout(arrivals[7], onTheme) { onOpen(SettingsSection.CREDITS) }
  }
}

/**
 * The main page's frame. A phone (and a tablet upright) scrolls you and the groups as one column,
 * running margin to margin on a tablet. Sideways on a tablet you stay put on the left and the groups
 * scroll beside you, as an album's cover stays beside its songs.
 */
@Composable
private fun SettingsLayout(scroll: ScrollState, hero: @Composable () -> Unit, groups: @Composable ColumnScope.() -> Unit) {
  val room = room
  val bottom = LocalDockClearance.current + 40.dp
  if (room.twoPane)
    Row(Modifier.fillMaxSize().padding(horizontal = room.margin - Space.page)) {
      Box(Modifier.weight(.4f).fillMaxHeight()) { hero() }
      Column(
        Modifier.weight(.6f).fillMaxHeight().verticalScroll(scroll).statusBarsPadding().padding(top = 50.dp, bottom = bottom),
        content = groups,
      )
    }
  else
    Column(
      Modifier.fillMaxSize()
        .verticalScroll(scroll)
        // A tablet holds the groups to a column in the middle; the page still scrolls from anywhere.
        .padding(horizontal = room.heldGutter())
        .padding(bottom = bottom)
    ) {
      hero()
      groups()
    }
}

/**
 * You: your picture as a Sun (the one you tapped on Home, grown), lit softly from behind by its own
 * colour, and your name, large.
 */
@Composable
private fun SettingsHero(state: ExperienceState, arrival: Animatable<Float, *>, onSignIn: () -> Unit, onSignOut: () -> Unit) {
  val c = LocalDaylightColors.current
  val avatar = state.profile?.avatar
  val palette = rememberArtworkPalette(avatar)
  val light = if (avatar != null) palette.glow else c.accent
  Column(
    Modifier.fillMaxWidth()
      .drawBehind {
        // A wide bloom from the top-left, feathered to nothing: no edge where it meets the page.
        val centre = Offset(Space.page.toPx() + 44.dp.toPx(), size.height * .42f)
        drawCircle(
          Brush.radialGradient(
            0f to light.copy(alpha = .34f),
            .45f to light.copy(alpha = .12f),
            1f to light.copy(alpha = 0f),
            center = centre,
            radius = size.width * .9f,
          ),
          radius = size.width * .9f,
          center = centre,
        )
      }
      .statusBarsPadding()
      .padding(top = 76.dp, bottom = 8.dp)
      .padding(horizontal = Space.page)
  ) {
    // The picture you tapped on Home, flown up to here; the words and buttons rise in under it.
    Box(
      Modifier.size(88.dp).cardFlight().clip(DaylightShape.Sun).background(Brush.radialGradient(listOf(Sun, Sun.copy(alpha = .55f), c.surfaceHigh))),
      contentAlignment = Alignment.Center,
    ) {
      val initial = state.profile?.name?.firstOrNull()?.uppercase()
      val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
      when {
        // The same picture Home shows, so the one you tapped is the one that arrives.
        keepsake != null -> keepsake.Avatar(Modifier.fillMaxSize())
        avatar != null -> AsyncImage(avatar, "Your picture", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        initial != null -> Text(initial, color = OnSun, fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 34.sp)
        else -> Icon(Icons.Rounded.Person, null, Modifier.size(40.dp), tint = OnSun)
      }
    }
    Column(Modifier.arriving(arrival)) {
    Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(
      state.profile?.name ?: "Not signed in",
      Modifier.weight(1f, fill = false),
      style = Voice.copy(fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-.8).sp),
      color = c.text,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    com.sh1vvy.daylight.next.design.LocalKeepsake.current?.Charm(com.sh1vvy.daylight.next.design.KeepsakeSpot.SETTINGS, Modifier.padding(start = 10.dp).size(52.dp))
    }
    if (state.profile != null)
      Text(
        if (state.needsSignIn) "Signed out of YouTube Music" else "YouTube Music",
        Modifier.padding(top = 4.dp),
        style = Voice.copy(fontSize = 15.sp),
        color = c.muted,
      )
    Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Capsule(
        when {
          state.profile == null -> "Sign in"
          state.needsSignIn -> "Reconnect"
          else -> "Switch account"
        },
        strong = state.profile == null || state.needsSignIn,
        onClick = onSignIn,
      )
      if (state.profile != null) Capsule("Sign out", onClick = onSignOut)
    }
    }
  }
}

private fun Modifier.clip(shape: androidx.compose.ui.graphics.Shape) = graphicsLayer {
  this.shape = shape
  clip = true
}

@Composable
private fun Capsule(label: String, strong: Boolean = false, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    Modifier.heightIn(min = 44.dp)
      .background(if (strong) c.accent else c.surfaceHigh, DaylightShape.Capsule)
      .pressable(onClickLabel = label, onClick = onClick)
      .padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, style = tileTitle.copy(fontSize = 14.sp), color = if (strong) c.onAccent else c.text, maxLines = 1)
  }
}

private val GroupShape = RoundedCornerShape(26.dp)
private val RowShape = RoundedCornerShape(26.dp)

/** A quiet heading, and its rows on one solid surface. */
@Composable
internal fun SettingsGroup(title: String, arrival: Animatable<Float, *>, content: @Composable ColumnScope.() -> Unit) {
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 26.dp).arriving(arrival)) {
    Text(title, Modifier.padding(start = 6.dp, bottom = 10.dp), style = Voice.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.muted)
    Column(Modifier.fillMaxWidth().background(c.surface, GroupShape).padding(vertical = 6.dp), content = content)
  }
}

@Composable
internal fun Hairline() {
  val c = LocalDaylightColors.current
  Box(Modifier.padding(start = 58.dp, end = 18.dp).fillMaxWidth().height(1.dp).background(lerp(c.surface, c.text, .07f)))
}

@Composable
internal fun SettingRow(
  icon: ImageVector,
  title: String,
  detail: String?,
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  trailing: @Composable () -> Unit = {},
) {
  val c = LocalDaylightColors.current
  Row(
    modifier.fillMaxWidth()
      .heightIn(min = 64.dp)
      .then(if (onClick != null) Modifier.pressable(onClickLabel = title, onClick = onClick) else Modifier)
      .padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(22.dp), tint = c.muted)
    Column(Modifier.weight(1f).padding(start = 18.dp, end = 12.dp)) {
      Text(title, style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp), color = c.text)
      if (detail != null)
        Text(detail, Modifier.padding(top = 2.dp), style = Voice.copy(fontSize = 13.sp, lineHeight = 18.sp), color = c.muted)
    }
    trailing()
  }
}

@Composable
internal fun Chevron() {
  val c = LocalDaylightColors.current
  Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(24.dp), tint = c.muted)
}

@Composable
internal fun TextAction(label: String, enabled: Boolean = true, quiet: Boolean = false, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    Modifier.heightIn(min = 48.dp).pressable(enabled = enabled, onClickLabel = label, onClick = onClick).padding(horizontal = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, style = tileTitle.copy(fontSize = 15.sp), color = if (!enabled) c.muted.copy(alpha = .5f) else if (quiet) c.text else c.sunText)
  }
}

/** On/off: a capsule whose knob springs across; the accent when on. */
@Composable
internal fun DaylightSwitch(on: Boolean) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val t by animateFloatAsState(if (on) 1f else 0f, if (reduced) tween(0) else androidx.compose.animation.core.spring(.7f, 500f), label = "switch")
  val track by animateColorAsState(if (on) c.accent else c.surfaceHigh, tween(if (reduced) 0 else 180), label = "switch-track")
  val knob by animateColorAsState(if (on) c.onAccent else lerp(c.surfaceHigh, c.text, .38f), tween(if (reduced) 0 else 180), label = "switch-knob")
  Box(
    Modifier.size(52.dp, 32.dp).drawBehind {
      drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2f))
      val r = 12.dp.toPx()
      val inset = 4.dp.toPx() + r
      drawCircle(knob, r, Offset(inset + (size.width - inset * 2f) * t, size.height / 2f))
    }
  )
}

/** A row of capsules under a setting, one of them chosen. */
@Composable
internal fun <T> ChoiceRow(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  Row(Modifier.fillMaxWidth().padding(start = 58.dp, end = 18.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    options.forEach { option ->
      val chosen = option == selected
      val fill by animateColorAsState(if (chosen) c.accent else c.surfaceHigh, tween(if (reduced) 0 else 180), label = "choice")
      val ink by animateColorAsState(if (chosen) c.onAccent else c.text, tween(if (reduced) 0 else 180), label = "choice-ink")
      Box(
        Modifier.weight(1f).heightIn(min = 44.dp).background(fill, DaylightShape.Capsule).pressable(onClickLabel = label(option)) { onPick(option) },
        contentAlignment = Alignment.Center,
      ) {
        Text(label(option), style = tileTitle.copy(fontSize = 14.sp), color = ink, maxLines = 1)
      }
    }
  }
}

/**
 * The look, as small paintings of each theme: its page, a surface with two lines of type, and its
 * accent. Daylight's is the sky as it is right now. Tapping one re-lights the whole app at once.
 */
@Composable
private fun ThemePicker(theme: String, onTheme: (String) -> Unit) {
  val c = LocalDaylightColors.current
  val chosen = DaylightMode.of(theme)
  val sky = Sky.gradientAt(DaylightSky.shown)
  // On a tablet the tiles keep a phone's proportions instead of sharing out a wide column.
  val roomy = room.roomy
  // The day's four, then each keepsake found on this phone, under its own key.
  val stored = DaylightMode.stored(theme)
  val tiles = listOf(DaylightMode.DAYLIGHT, DaylightMode.NIGHT, DaylightMode.DAY, DaylightMode.DAWN).map { it.key } + com.sh1vvy.daylight.next.design.Keepsake.shown.map { it.key }
  // Six to a phone's width: a little closer together, the names a size smaller.
  val crowded = !roomy && tiles.size > 5
  Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 10.dp, bottom = 12.dp), horizontalArrangement = if (roomy) Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(if (crowded) 6.dp else 8.dp)) {
    tiles.forEach { key -> androidx.compose.runtime.key(key) {
      val mode = DaylightMode.of(key)
      val keepsake = com.sh1vvy.daylight.next.design.keepsakeFor(key)
      val selected = key == stored
      val title = keepsake?.title ?: mode.title
      val ring by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "theme-ring")
      Column(
        (if (roomy) Modifier.width(ThemeTileMax) else Modifier.weight(1f)).pressable(onClickLabel = title) { onTheme(key) },
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        val colours = DaylightColors.of(mode)
        Box(
          Modifier.fillMaxWidth().aspectRatio(.74f).drawBehind {
            val ringWidth = 2.dp.toPx()
            val gap = 3.dp.toPx()
            val inset = ringWidth + gap
            val corner = 18.dp.toPx()
            val paint = Size(size.width - inset * 2, size.height - inset * 2)
            val at = Offset(inset, inset)
            if (ring > 0f)
              drawRoundRect(c.text.copy(alpha = ring), Offset(ringWidth / 2, ringWidth / 2), Size(size.width - ringWidth, size.height - ringWidth), CornerRadius(corner + gap), style = Stroke(ringWidth))
            // A keepsake paints its own tile.
            if (mode == DaylightMode.KEEPSAKE) return@drawBehind
            // The page.
            if (mode == DaylightMode.DAYLIGHT)
              drawRoundRect(Brush.verticalGradient(listOf(sky.top, sky.middle, sky.horizon), at.y, at.y + paint.height), at, paint, CornerRadius(corner))
            else drawRoundRect(colours.background, at, paint, CornerRadius(corner))
            // The sun (or Sun accent) up in its sky.
            val sunColour = if (mode == DaylightMode.DAYLIGHT) sky.sun else Sun
            val sunAt = Offset(at.x + paint.width * .7f, at.y + paint.height * .26f)
            drawCircle(Brush.radialGradient(listOf(sunColour.copy(alpha = .55f), sunColour.copy(alpha = 0f)), sunAt, paint.width * .34f), paint.width * .34f, sunAt)
            drawCircle(sunColour, paint.width * .09f, sunAt)
            // A surface low down with two lines of type on it.
            val pad = paint.width * .12f
            val cardTop = at.y + paint.height * .58f
            val cardSize = Size(paint.width - pad * 2, paint.height * .3f)
            val surface = if (mode == DaylightMode.DAYLIGHT) lerp(sky.horizon, if (sky.night > .5f) Color.Black else Color.White, .35f) else colours.surface
            val ink = if (mode == DaylightMode.DAYLIGHT) (if (sky.night > .5f) Color(0xFFF4EFEA) else Color(0xFF1A1614)) else colours.text
            drawRoundRect(surface, Offset(at.x + pad, cardTop), cardSize, CornerRadius(corner * .5f))
            val line = cardSize.height * .14f
            drawRoundRect(ink, Offset(at.x + pad * 2, cardTop + cardSize.height * .28f), Size(cardSize.width * .62f, line), CornerRadius(line / 2))
            drawRoundRect(ink.copy(alpha = .45f), Offset(at.x + pad * 2, cardTop + cardSize.height * .58f), Size(cardSize.width * .4f, line), CornerRadius(line / 2))
          }
        ) {
          if (mode == DaylightMode.KEEPSAKE) keepsake?.Swatch(Modifier.matchParentSize().padding(5.dp).clip(RoundedCornerShape(18.dp)))
        }
        Text(
          title,
          Modifier.padding(top = 8.dp),
          style = tileTitle.copy(fontSize = if (crowded) 12.sp else 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
          color = if (selected) c.text else c.muted,
          maxLines = 1,
          // A wider face (a keepsake's lettering) steps down rather than clip the name.
          autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = if (crowded) 12.sp else 13.sp, stepSize = .5.sp),
        )
      }
    } }
  }
}

/** The end of the page: the butterfly, the name and version, and who made the pieces it's built from. */
@Composable
private fun SettingsAbout(arrival: Animatable<Float, *>, onTheme: (String) -> Unit, onCredits: () -> Unit) {
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxWidth().padding(top = 40.dp).arriving(arrival), horizontalAlignment = Alignment.CenterHorizontally) {
    KeepsakeMark(onTheme) { Icon(painterResource(R.drawable.daylight_mark), null, Modifier.size(36.dp, 26.dp), tint = c.text) }
    Text("Daylight Beta ${BuildConfig.VERSION_NAME.substringBefore('-')}", Modifier.padding(top = 12.dp), style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.text)
    Text("Music, in a better light.", Modifier.padding(top = 2.dp), style = ReplayStyle(15.sp, 500), color = c.muted)
    appUpdates?.SettingsLine()
    Box(
      Modifier.padding(top = 14.dp).heightIn(min = 48.dp).cardOrigin(SettingsSection.CREDITS.cardKey, DaylightShape.Capsule)
        .background(c.surface, DaylightShape.Capsule)
        .pressable(onClickLabel = "Credits", onClick = onCredits)
        .padding(horizontal = 20.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text("Credits", style = tileTitle.copy(fontSize = 14.sp), color = c.text)
    }
  }
}

/**
 * The butterfly, which hides a keepsake in a build that has one: tapped [Keepsake.TAPS] times in a
 * row (each within a second and a half of the last), the next keepsake not yet found plays its
 * arrival and becomes the theme (once all are found, the one in use plays again). Anywhere else
 * it's only the butterfly.
 */
@Composable
private fun KeepsakeMark(onTheme: (String) -> Unit, mark: @Composable () -> Unit) {
  if (!com.sh1vvy.daylight.next.design.Keepsake.available) return mark()
  val context = LocalContext.current
  val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
  val inUse = com.sh1vvy.daylight.next.design.LocalKeepsake.current
  var taps by remember { mutableIntStateOf(0) }
  var last by remember { mutableLongStateOf(0L) }
  var arriving by remember { mutableStateOf<com.sh1vvy.daylight.next.design.KeepsakeTheme?>(null) }
  // Each tap nudges it, a little more each time, so it's clear something is waking up.
  val nudge = remember { Animatable(0f) }
  LaunchedEffect(taps) {
    if (taps == 0) return@LaunchedEffect
    nudge.snapTo(0f)
    nudge.animateTo(1f, androidx.compose.animation.core.tween(260))
  }
  Box(
    Modifier.size(56.dp)
      .graphicsLayer {
        val swing = kotlin.math.sin(nudge.value * Math.PI.toFloat() * 3) * (1f - nudge.value) * taps * 3f
        rotationZ = swing
        scaleX = 1f + (1f - nudge.value) * taps * .015f
        scaleY = scaleX
      }
      .pointerInput(inUse) {
        // A long press opens the letter again, in a build that has one.
        detectTapGestures(onLongPress = { if (com.sh1vvy.daylight.next.letter.Letter.available) { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); com.sh1vvy.daylight.next.letter.Letter.reopen() } }) {
          val now = android.os.SystemClock.uptimeMillis()
          taps = if (now - last < 1_500) taps + 1 else 1
          last = now
          haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
          if (taps >= com.sh1vvy.daylight.next.design.Keepsake.TAPS) {
            taps = 0
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            val keepsake = com.sh1vvy.daylight.next.design.Keepsake.next ?: inUse ?: com.sh1vvy.daylight.next.design.keepsakeThemes.first()
            com.sh1vvy.daylight.next.design.Keepsake.find(context, keepsake)
            // The app re-lights underneath while the arrival plays over it.
            onTheme(keepsake.key)
            arriving = keepsake
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) { mark() }
  arriving?.let { keepsake -> WholeWindow { keepsake.Found { arriving = null } } }
}

/**
 * A keepsake added to the build after the first was found: the next time Settings opens, it plays
 * its own arrival and becomes the theme, with no butterfly to tap. Once only.
 */
@Composable
private fun KeepsakeArrival(onTheme: (String) -> Unit) {
  val next = com.sh1vvy.daylight.next.design.Keepsake.arriving ?: return
  val context = LocalContext.current
  val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
  var playing by remember { mutableStateOf<com.sh1vvy.daylight.next.design.KeepsakeTheme?>(null) }
  LaunchedEffect(next) {
    // Let the page arrive first, so it's clear where it happened.
    kotlinx.coroutines.delay(650)
    playing = next
    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
    com.sh1vvy.daylight.next.design.Keepsake.find(context, next)
    onTheme(next.key)
  }
  playing?.let { keepsake -> WholeWindow { keepsake.Found { playing = null } } }
}

/** [content] over the whole window, from its corner, wherever the caller sits on the page. */
@Composable
private fun WholeWindow(content: @Composable () -> Unit) {
  androidx.compose.ui.window.Popup(
    popupPositionProvider = remember {
      object : androidx.compose.ui.window.PopupPositionProvider {
        override fun calculatePosition(
          anchorBounds: androidx.compose.ui.unit.IntRect,
          windowSize: androidx.compose.ui.unit.IntSize,
          layoutDirection: androidx.compose.ui.unit.LayoutDirection,
          popupContentSize: androidx.compose.ui.unit.IntSize,
        ) = androidx.compose.ui.unit.IntOffset.Zero
      }
    },
    properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
    content = content,
  )
}

/** An inner page: its title large under the bar, then its own content. */
@Composable
private fun SettingsSub(section: SettingsSection, scroll: ScrollState, content: @Composable ColumnScope.() -> Unit) {
  val c = LocalDaylightColors.current
  // On a tablet the page starts on the margin and its controls (tiers, address fields, keys) stop
  // at a column's width: a text field 1400dp wide is a phone's form stretched, not a tablet's.
  val held = if (room.roomy) Modifier.wrapContentWidth(Alignment.Start).widthIn(max = Held.column + Space.page * 2) else Modifier
  Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = room.heldGutter()).then(held).statusBarsPadding().padding(top = 64.dp, bottom = LocalDockClearance.current + 32.dp)) {
    Text(section.title, Modifier.padding(horizontal = Space.page), style = SubTitle, color = c.text)
    content()
  }
}

/** A theme tile's width on a tablet: about a phone's, so the paintings don't balloon. */
private val ThemeTileMax = 112.dp

private val SubTitle get() = Voice.copy(fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-.7).sp)

@Composable
private fun RegionSettings(region: String?, onRegion: (String?) -> Unit) {
  val c = LocalDaylightColors.current
  val countries = remember { com.sh1vvy.daylight.core.MUSIC_REGIONS.map { it to (regionName(it) ?: it) }.sortedBy { it.second } }
  val gutter = room.heldGutter()
  val columns = room.rowColumns
  LazyColumn(
    Modifier.fillMaxSize().testTag("region-list"),
    flingBehavior = rememberGlideFling(),
    contentPadding = PaddingValues(start = gutter, end = gutter, bottom = LocalDockClearance.current + 32.dp),
  ) {
    item("title") {
      Text("Music region", Modifier.statusBarsPadding().padding(top = 64.dp, bottom = 10.dp).padding(horizontal = Space.page), style = SubTitle, color = c.text)
    }
    item("auto") { Box(if (columns > 1) Modifier.fillMaxWidth(1f / columns) else Modifier) { RegionRow("Automatic", region == null) { onRegion(null) } } }
    // Countries run two or three across on a tablet, in alphabetical order down each column.
    rowGrid(countries, columns, { _, it -> it.first }, "region", down = true) { _, (code, name) -> RegionRow(name, region == code) { onRegion(code) } }
  }
}

@Composable
private fun RegionRow(title: String, selected: Boolean, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(onClickLabel = title, onClick = onClick).padding(horizontal = Space.page),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(title, Modifier.weight(1f), style = Voice.copy(fontSize = 16.sp), color = c.text)
    if (selected) Icon(Icons.Rounded.Check, "Selected", tint = c.sunText)
  }
}

/** One piece Daylight is built from: who made it, its licence, and what it does here. */
private class Credit(
  val name: String,
  val by: String,
  val licence: String,
  val use: String,
  val folder: String? = null,
  val font: FontFamily? = null,
)

private class CreditGroup(val title: String, val credits: List<Credit>)

private val CreditGroups =
  listOf(
    CreditGroup(
      "Playing music",
      listOf(
        Credit("Media3", "The Android Open Source Project", "Apache 2.0", "Playback, the queue and casting"),
        Credit("NewPipe Extractor", "Team NewPipe", "GPL v3", "Finding and streaming music", "newpipe"),
        Credit("yt-dlp EJS, meriyah & astring", "yt-dlp and contributors", "Unlicense · ISC · MIT", "Premium audio", "yt-dlp-ejs"),
        Credit("libopus", "Xiph.Org Foundation", "BSD 3-Clause", "Decoding Opus audio"),
        Credit("Accompanist Lyrics", "6xingyv", "Apache 2.0", "How lyric lines follow the song", "accompanist-lyrics-ui"),
      ),
    ),
    CreditGroup(
      "Type",
      listOf(
        Credit("Figtree", "Erik Kennedy", "OFL 1.1", "Everything you read", "figtree", FigtreeFont),
        Credit("Bricolage Grotesque", "Mathieu Triay", "OFL 1.1", "Greetings and accents", "bricolage-grotesque", BricolageFont),
        Credit("Instrument Sans", "Instrument", "OFL 1.1", "Artist names", "instrument-sans", InstrumentFont),
        Credit("Instrument Serif", "Instrument", "OFL 1.1", "Bundled, set aside", "instrument-serif", EditorialFont),
        Credit("Google Sans Flex", "Google", "OFL 1.1", "Daylight FM", "google-sans-flex", FmTitleFont),
      ),
    ),
    CreditGroup(
      "The sky",
      listOf(
        Credit("Open-Meteo", "Open-Meteo", "CC BY 4.0", "Weather, sunrise and sunset"),
        Credit("Meteocons", "Bas Milius", "MIT", "Weather icons", "meteocons"),
        Credit("The moon", "NASA SVS · LROC", "NASA media guidelines", "Its surface, phase by phase", "nasa-moon"),
      ),
    ),
    CreditGroup(
      "Daylight FM",
      listOf(
        Credit("Phonon 31m", "Gradium", "Apache 2.0", "The host's voice on the phone"),
        Credit("xn-ptts", "Gradium", "Apache 2.0", "Runs Phonon on Android"),
        Credit("JNA", "JNA contributors", "Apache 2.0", "Running the phone's voice"),
        Credit("ElevenLabs", "ElevenLabs", "ElevenLabs terms", "Studio voices and the station sting"),
        Credit("Gemini", "Google", "Google's terms", "The hosts' words and show voices"),
      ),
    ),
    CreditGroup(
      "Underneath",
      listOf(
        Credit("Jetpack Compose", "Google", "Apache 2.0", "The interface"),
        Credit("QuickJS KT", "dokar3 · Fabrice Bellard", "Apache 2.0 · MIT", "Running add-ons"),
        Credit("Bouncy Castle", "Legion of the Bouncy Castle", "MIT", "AirPlay's encryption"),
        Credit("Coil & OkHttp", "Coil contributors · Square", "Apache 2.0", "Artwork and the network"),
        Credit("Haze", "Chris Banes", "Apache 2.0", "Soft edges"),
        Credit("Lottie", "Airbnb", "Apache 2.0", "Animations", "lottie"),
        Credit("nanojson", "nanojson authors · Team NewPipe", "Apache 2.0", "Reading JSON", "nanojson"),
        Credit("Google Play services", "Google", "Google's terms", "Signing in with Google", "google-play-services"),
      ),
    ),
  )

@Composable
private fun CreditsSettings() {
  val c = LocalDaylightColors.current
  val context = LocalContext.current
  // A licence opens only when its text really ships in the app.
  val bundled = remember {
    runCatching { context.assets.list("credits")?.filter { context.assets.list("credits/$it")?.isNotEmpty() == true }?.toSet() }.getOrNull().orEmpty()
  }
  var open by remember { mutableStateOf<String?>(null) }
  val gutter = room.heldGutter()
  // Credits are read (licences open in place): on a tablet a column of the margin's width, from the margin.
  val end = if (room.roomy) maxOf(gutter, room.width - gutter - Held.column - Space.page * 2) else gutter
  LazyColumn(
    Modifier.fillMaxSize(),
    flingBehavior = rememberGlideFling(),
    contentPadding = PaddingValues(start = gutter, end = end, bottom = LocalDockClearance.current + 32.dp),
  ) {
    item("title") {
      Column(Modifier.statusBarsPadding().padding(top = 64.dp).padding(horizontal = Space.page)) {
        Text("Credits", style = SubTitle, color = c.text)
        Column(
          Modifier.padding(top = 18.dp).fillMaxWidth().background(c.surface, RoundedCornerShape(24.dp)).padding(horizontal = 20.dp, vertical = 22.dp),
        ) {
          Icon(painterResource(R.drawable.daylight_mark), null, Modifier.size(33.dp, 24.dp), tint = c.text)
          Text("Made by sh1vvy", Modifier.padding(top = 14.dp), style = ReplayStyle(24.sp, 600), color = c.text)
          Text(
            "Designed and written from scratch, for listening together.",
            Modifier.padding(top = 4.dp),
            style = Voice.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = c.muted,
          )
        }
        Text(
          "And built on the work of these people and projects. Tap one to read its licence.",
          Modifier.padding(top = 22.dp),
          style = Voice.copy(fontSize = 14.sp, lineHeight = 20.sp),
          color = c.muted,
        )
      }
    }
    CreditGroups.forEach { group ->
      item("group-${group.title}") {
        Text(
          group.title,
          Modifier.padding(horizontal = Space.page).padding(top = 26.dp, bottom = 8.dp),
          style = Voice.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
          color = c.muted,
        )
      }
      items(group.credits, key = { it.name }) { credit ->
        val first = credit === group.credits.first()
        val last = credit === group.credits.last()
        val shape = RoundedCornerShape(
          topStart = if (first) 22.dp else 0.dp, topEnd = if (first) 22.dp else 0.dp,
          bottomStart = if (last) 22.dp else 0.dp, bottomEnd = if (last) 22.dp else 0.dp,
        )
        CreditRow(credit, credit.folder?.takeIf { it in bundled }, open == credit.name, shape) {
          open = if (open == credit.name) null else credit.name
        }
      }
    }
    item("thanks") {
      Text(
        "Thank you.",
        Modifier.fillMaxWidth().padding(top = 36.dp),
        style = ReplayStyle(18.sp, 500),
        color = c.muted,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
      )
    }
  }
}

@Composable
private fun CreditRow(credit: Credit, folder: String?, expanded: Boolean, shape: androidx.compose.ui.graphics.Shape, onToggle: () -> Unit) {
  val c = LocalDaylightColors.current
  val context = LocalContext.current
  val turn by animateFloatAsState(if (expanded) 180f else 0f, Motion.settle(), label = "credit-chevron")
  Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().background(c.surface, shape)) {
    Row(
      Modifier.fillMaxWidth()
        .heightIn(min = 64.dp)
        .then(if (folder != null) Modifier.pressable(onClickLabel = "${credit.name} licence", onClick = onToggle) else Modifier)
        .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text(
          credit.name,
          style = if (credit.font != null) TextStyle(fontFamily = credit.font, fontSize = 19.sp, lineHeight = 24.sp) else Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
          color = c.text,
        )
        Text(credit.use, style = Voice.copy(fontSize = 13.sp, lineHeight = 18.sp), color = c.text.copy(alpha = .78f))
        Text("${credit.by} · ${credit.licence}", style = Voice.copy(fontSize = 12.sp, lineHeight = 17.sp), color = c.muted)
      }
      if (folder != null) {
        Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.padding(start = 8.dp).size(22.dp).graphicsLayer { rotationZ = turn }, tint = c.muted)
      }
    }
    AnimatedVisibility(expanded && folder != null, enter = fadeIn(tween(180)) + expandVertically(Motion.settle()), exit = fadeOut(tween(120)) + shrinkVertically(Motion.settle())) {
      val text = remember(folder) {
        runCatching {
          val path = "credits/$folder"
          context.assets.list(path).orEmpty().sorted().joinToString("\n\n") { file -> context.assets.open("$path/$file").bufferedReader().use { it.readText() }.trim() }
        }.getOrDefault("")
      }
      Text(
        text,
        Modifier.padding(horizontal = 10.dp).padding(bottom = 10.dp).fillMaxWidth().background(c.surfaceHigh, RoundedCornerShape(16.dp)).padding(16.dp),
        style = Voice.copy(fontSize = 11.sp, lineHeight = 16.sp),
        color = c.muted,
      )
    }
  }
}

private fun bufferSize(mb: Int): String = if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"

internal fun bytes(value: Long): String =
  when {
    value >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", value / (1L shl 30).toDouble())
    value >= 1L shl 20 -> "${value / (1L shl 20)} MB"
    else -> "${(value / 1024).coerceAtLeast(1)} KB"
  }
