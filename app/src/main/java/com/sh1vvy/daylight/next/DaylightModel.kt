// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.*
import androidx.media3.session.*
import com.google.common.util.concurrent.MoreExecutors
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.ArtistRepository
import com.sh1vvy.daylight.next.data.RECENTS_KEY
import com.sh1vvy.daylight.next.data.decodeRecents
import com.sh1vvy.daylight.next.data.encodeRecents
import com.sh1vvy.daylight.next.data.musicGuard
import com.sh1vvy.daylight.next.data.regionSongs
import com.sh1vvy.daylight.next.playback.*
import com.sh1vvy.daylight.player.PlayheadSample
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.*

class DaylightModel(application: Application) : AndroidViewModel(application) {
  private val app = application as DaylightApp
  /** Covers you've chosen, by playlist. */
  val playlistCovers = app.playlistCovers.covers
  // Your own covers stand in for YouTube's wherever a playlist shows.
  val experience =
    combine(app.experience.state, playlistCovers) { state, covers ->
      if (covers.isEmpty()) state
      else state.copy(playlists = state.playlists.map { card -> app.playlistCovers.coverOf(covers, card.browseId ?: card.id)?.let { card.copy(artwork = it) } ?: card })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, app.experience.state.value)

  fun coverOf(covers: Map<String, String>, card: CatalogCard): String? = app.playlistCovers.coverOf(covers, card.browseId ?: card.id)

  /** Uses [image] as [card]'s cover on this phone. */
  fun setCover(card: CatalogCard, image: android.net.Uri) {
    viewModelScope.launch {
      runCatching { app.playlistCovers.set(card.browseId ?: card.id, image, app.contentResolver) }
        .onFailure { if (it is CancellationException) throw it; app.notify("Couldn't use that picture") }
    }
  }

  fun resetCover(card: CatalogCard) {
    viewModelScope.launch { app.playlistCovers.clear(card.browseId ?: card.id) }
  }
  val onboarding =
    experience.map { !it.ready || it.welcome }.stateIn(viewModelScope, SharingStarted.Eagerly, true)
  val likes =
    experience.map { it.likes }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
  val theme = app.library.theme
  // One window owns system-bar appearance, including focus changes after popup dismissal.
  var playerStatusBarLight by mutableStateOf<Boolean?>(null)
    internal set

  val messages = app.messages
  private val searcher =
    SearchCoordinator(
      app.provider,
      app.library,
      viewModelScope,
      localCandidates = {
        val state = app.experience.state.value
        state.likes + state.history + state.recommendations
      },
      // Search is songs-first: liked or played videos never surface outside the Videos filter.
      acceptTrack = { it.provider != app.provider.id || it.isCatalogAudio },
    )
  val search = searcher.state
  private val artistRepository by lazy { ArtistRepository(app) }

  data class ArtistSearch(
    val query: String = "",
    val cards: List<CatalogCard> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val needsAccount: Boolean = false,
  )

  private val artistSearchMutable = MutableStateFlow(ArtistSearch())
  val artistSearch = artistSearchMutable.asStateFlow()
  private var artistSearchJob: Job? = null
  private var artistWarmJob: Job? = null
  private var artistSearchGeneration = 0

  data class ArtistScreen(
    val id: String = "",
    val name: String = "",
    val profile: ArtistProfile? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
  )

  private val artistMutable = MutableStateFlow(ArtistScreen())
  val artist = artistMutable.asStateFlow()
  private val artistSnapshots =
    object : LinkedHashMap<String, ArtistProfile>(8, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArtistProfile>?) =
        size > 8
    }
  private var artistJob: Job? = null
  private var artistGeneration = 0

  internal fun artistSnapshot(id: String): ArtistProfile? =
    artistMutable.value.profile?.takeIf { it.id == id } ?: artistSnapshots[id]

  data class Playback(
    val connected: Boolean = false,
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val busy: Boolean = false,
    val duration: Long = 0,
    val error: Boolean = false,
    val advancing: Boolean = false,
    val shuffle: Boolean = false,
    /** 0 off, 1 repeat this song, 2 repeat the queue. */
    val repeat: Int = 0,
    val autoplay: Boolean = true,
    /** What the engine is actually decoding ("Opus · 160 kbps"), or null until it knows. */
    val quality: String? = null,
    /** When the sleep timer pauses (epoch ms), -1 at the end of this song, null when it's off. */
    val sleepAt: Long? = null,
    /** Daylight FM's host is speaking right now. */
    val hostSpeaking: Boolean = false,
    /** The latest line or trivia spoken by the host on air. */
    val hostLastLine: String? = null,
    val hostLastHost: String? = null,
    val hostLastStation: String? = null,
    /** Each queued song's lane: what you added, the list being played, or autoplay's. */
    val lanes: List<com.sh1vvy.daylight.player.PlayerQueueLane> = emptyList(),
    /** Whether Next goes anywhere: the queue's next song, or round to the start on repeat. */
    val hasNext: Boolean = false,
    /** On a Daylight FM station: what it has played since you tuned in. */
    val airLog: com.sh1vvy.daylight.next.playback.AirLog? = null,
    /** Where Automix will leave the song playing (ms, from..to), once it has planned the change. */
    val automixWindow: LongRange? = null,
  ) {
    val current
      get() = entries.getOrNull(index)
  }

  private val mutable = MutableStateFlow(Playback())
  val playback = mutable.asStateFlow()
  var playheadSample by mutableStateOf(PlayheadSample(0, System.nanoTime(), false, 0))
    private set

  private var controller: MediaController? = null
  private val future =
    MediaController.Builder(
        app,
        SessionToken(app, ComponentName(app, ListeningService::class.java)),
      )
      // The session's extras carry the stream's bitrate for the quality label.
      .setListener(object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: android.os.Bundle) = update()
      })
      .buildAsync()
  private val listener =
    object : Player.Listener {
      override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) seekRevision++
        update()
      }
    }
  private var seekRevision = 0

  init {
    future.addListener(
      {
        runCatching { future.get() }
          .onSuccess {
            controller = it
            it.addListener(listener)
            update()
          }
          .onFailure { app.notify("Playback could not connect. Reopen Daylight to retry.") }
      },
      MoreExecutors.directExecutor(),
    )
    viewModelScope.launch {
      while (isActive) {
        if (controller?.isPlaying == true) updateClock()
        delay(500)
      }
    }
  }

  private fun updateClock() {
    val player = controller ?: return
    playheadSample =
      PlayheadSample(
        player.currentPosition.coerceAtLeast(0),
        System.nanoTime(),
        player.playWhenReady &&
          player.playbackState != Player.STATE_ENDED &&
          player.playerError == null,
        seekRevision,
      )
  }

  private fun update() {
    val player = controller ?: return
    val entries = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).queueEntry() }
    mutable.value =
      Playback(
        true,
        entries,
        player.currentMediaItemIndex,
        player.playWhenReady &&
          player.playbackState != Player.STATE_ENDED &&
          player.playerError == null,
        player.playbackState == Player.STATE_BUFFERING,
        player.duration.takeIf { it > 0 }
          ?: entries.getOrNull(player.currentMediaItemIndex)?.track?.durationMs
          ?: 0,
        player.playerError != null,
        player.isPlaying,
        shuffleWanted ?: (controller?.sessionExtras?.containsKey(ListeningService.SHUFFLE_ON) == true),
        when (player.repeatMode) {
          Player.REPEAT_MODE_ONE -> 1
          Player.REPEAT_MODE_ALL -> 2
          else -> 0
        },
        autoplay,
        audioQuality(
          player.currentTracks,
          controller?.sessionExtras
            ?.takeIf { it.getString(ListeningService.QUALITY_FOR) == player.currentMediaItem?.mediaId }
            ?.getInt(ListeningService.QUALITY_BITRATE) ?: 0,
        ),
        controller?.sessionExtras?.takeIf { it.containsKey(ListeningService.SLEEP_AT) }?.getLong(ListeningService.SLEEP_AT),
        controller?.sessionExtras?.containsKey(ListeningService.HOST_SPEAKING) == true,
        controller?.sessionExtras?.getString(ListeningService.HOST_LAST_LINE),
        controller?.sessionExtras?.getString(ListeningService.HOST_LAST_HOST),
        controller?.sessionExtras?.getString(ListeningService.HOST_LAST_STATION),
        lanes = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).lane() },
        hasNext = player.hasNextMediaItem(),
        airLog = airLog(controller?.sessionExtras?.getString(ListeningService.AIR_LOG)),
        automixWindow =
          controller?.sessionExtras
            ?.takeIf { it.getString(ListeningService.AUTOMIX_FOR) == player.currentMediaItem?.mediaId }
            ?.let { it.getLong(ListeningService.AUTOMIX_FROM)..it.getLong(ListeningService.AUTOMIX_TO) },
      )
    updateClock()
  }

  // The log changes once a song; it's only decoded again when it has.
  private var airLogJson: String? = null
  private var airLogDecoded: com.sh1vvy.daylight.next.playback.AirLog? = null

  private fun airLog(json: String?): com.sh1vvy.daylight.next.playback.AirLog? {
    if (json != airLogJson) {
      airLogJson = json
      airLogDecoded = com.sh1vvy.daylight.next.playback.AirLog.decode(json)
    }
    return airLogDecoded
  }

  // Shuffle is the listening service's (it mixes the queue itself and keeps the order to put back).
  // A tap shows at once; the service's answer, in its extras, settles it.
  private var shuffleWanted: Boolean? = null
  // Autoplay (radio after a list ends) is your choice, kept, and every new list respects it.
  private var autoplay = true

  init {
    viewModelScope.launch { autoplay = runCatching { app.library.setting(AUTOPLAY_KEY) }.getOrNull() != "false" }
    // A station still playing from before the app was closed (the service keeps it going).
    viewModelScope.launch {
      val station = runCatching { app.library.setting("station")?.takeIf { it.isNotBlank() && app.library.setting("radio-enabled") == "true" } }.getOrNull()
      playingStationMutable.compareAndSet(null, station)
    }
  }

  fun toggleShuffle() = shuffle(!playback.value.shuffle)

  /** [forEntry]: the entry a new list starts with, when the shuffle is for that list (see the service). */
  private fun shuffle(on: Boolean, forEntry: String? = null) {
    val player = controller ?: return
    shuffleWanted = on
    update()
    player
      .sendCustomCommand(
        SessionCommand(ListeningService.SHUFFLE, android.os.Bundle.EMPTY),
        android.os.Bundle().apply {
          putBoolean(ListeningService.SHUFFLE_ON, on)
          forEntry?.let { putString(ListeningService.SHUFFLE_FOR, it) }
        },
      )
      .addListener({ shuffleWanted = null; update() }, androidx.core.content.ContextCompat.getMainExecutor(app))
  }

  fun cycleRepeat() {
    val player = controller ?: return
    player.repeatMode =
      when (player.repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
      }
  }

  fun toggleAutoplay() {
    autoplay = !autoplay
    radio(autoplay)
    // Off means off: what autoplay had queued goes too (the song playing now finishes).
    if (!autoplay) controller?.let { player ->
      // Removed a run at a time from the end, so indices ahead stay valid.
      var end = player.mediaItemCount
      while (end > player.currentMediaItemIndex + 1) {
        var start = end
        while (start > player.currentMediaItemIndex + 1 && player.getMediaItemAt(start - 1).lane() == com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) start--
        if (start < end) player.removeMediaItems(start, end)
        end = start - 1
      }
    }
    viewModelScope.launch { runCatching { app.library.setting(AUTOPLAY_KEY, autoplay.toString()) } }
    update()
  }

  /** Typed results for the Videos, Albums and Playlists filters and All's extra sections. */
  data class CatalogSearchUi(
    val query: String = "",
    val kind: SearchKind = SearchKind.ALL,
    val result: CatalogSearch = CatalogSearch(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val needsAccount: Boolean = false,
  )

  private val catalogSearchMutable = MutableStateFlow(CatalogSearchUi())
  val catalogSearch = catalogSearchMutable.asStateFlow()
  private var catalogKind = SearchKind.ALL
  private var catalogQuery = ""
  private var catalogJob: Job? = null
  private var catalogGeneration = 0L
  private val catalogPages =
    object : LinkedHashMap<Pair<String, SearchKind>, CatalogSearch>(16, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, SearchKind>, CatalogSearch>?) = size > 24
    }

  fun searchKind(kind: SearchKind) {
    catalogKind = kind
    runCatalogSearch(catalogQuery, immediate = true)
  }

  /** Songs and Artists have their own searches; every other filter (and All) asks the catalog. */
  private fun runCatalogSearch(query: String, immediate: Boolean) {
    catalogQuery = query
    val text = query.trim().replace(Regex("\\s+"), " ")
    val kind = catalogKind
    val generation = ++catalogGeneration
    catalogJob?.cancel()
    if (text.length < 2 || kind == SearchKind.SONGS || kind == SearchKind.ARTISTS) {
      catalogSearchMutable.value = CatalogSearchUi(query, kind)
      return
    }
    val key = text.lowercase() to kind
    synchronized(catalogPages) { catalogPages[key] }?.let {
      catalogSearchMutable.value = CatalogSearchUi(query, kind, it)
      return
    }
    val previous = catalogSearchMutable.value.takeIf { it.kind == kind }?.result ?: CatalogSearch()
    catalogSearchMutable.value = CatalogSearchUi(query, kind, previous, loading = true)
    catalogJob =
      viewModelScope.launch {
        try {
          if (!immediate) delay(300)
          val result = app.catalog.search(text, kind, app.experience.playbackAuth())
          ensureActive()
          synchronized(catalogPages) { catalogPages[key] = result }
          if (generation == catalogGeneration) catalogSearchMutable.value = CatalogSearchUi(query, kind, result)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          if (generation == catalogGeneration)
            catalogSearchMutable.update { it.copy(loading = false, failed = true, needsAccount = error is SearchNeedsAccount) }
        }
      }
  }

  /** "Because you play …": the artist you play most lately and the artists their fans also play. */
  data class BecauseYouPlay(val artist: CatalogCard, val related: List<CatalogCard>)

  private val becauseMutable = MutableStateFlow<List<BecauseYouPlay>>(emptyList())
  val becauseYouPlay = becauseMutable.asStateFlow()

  /** Bumped by each refresh, so "Because you play" moves on to other artists you play. */
  private val becauseTurn = MutableStateFlow(0)

  init {
    viewModelScope.launch {
      experience
        .map { favouriteArtists(it.history, count = 6, window = 200) }
        .distinctUntilChanged()
        .combine(becauseTurn) { names, turn ->
          // Two at a time, starting further along the list on each refresh.
          if (names.isEmpty()) emptyList() else List(minOf(2, names.size)) { names[(turn * 2 + it) % names.size] }.distinct()
        }
        .distinctUntilChanged()
        .collectLatest { names ->
          if (names.isEmpty()) {
            becauseMutable.value = emptyList()
            return@collectLatest
          }
          val rows =
            names.mapNotNull { name ->
              try {
                becauseYouPlay(name)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                null
              }
            }
          // The rows only appear with real data; a failed fetch keeps whatever was there.
          if (rows.isNotEmpty()) becauseMutable.value = rows
        }
    }
  }

  // The weather where you are, for Home's sky and the Daylight theme's real sunrise and sunset.
  // Optional: nothing happens until you allow approximate location.
  private val weatherSource = com.sh1vvy.daylight.next.data.WeatherSource(application, app.library)
  private val weatherMutable = MutableStateFlow<com.sh1vvy.daylight.next.data.Weather?>(null)
  val weather = weatherMutable.asStateFlow()
  private val weatherAskedMutable = MutableStateFlow(true)
  /** Whether Home has asked about the weather (and been answered either way). */
  val weatherAsked = weatherAskedMutable.asStateFlow()
  private val weatherLoaded = MutableStateFlow(false)
  private val listensLoaded = MutableStateFlow(false)

  init {
    viewModelScope.launch {
      weatherAskedMutable.value = app.library.setting("weather-asked") != null || weatherSource.permitted()
      // Cached weather only while location is still allowed; revoking it clears the sky's weather.
      if (weatherSource.permitted()) weatherSource.cached()?.let(::showWeather)
      weatherLoaded.value = true
      refreshWeather()
    }
  }

  init {
    // Once, when the Daylight theme arrived: move to it, since the app is meant to follow the
    // day. Picking another theme afterwards sticks.
    viewModelScope.launch {
      if (app.library.setting("daylight-default-v1") == null) {
        app.library.setting("daylight-default-v1", "1")
        runCatching { app.library.setTheme(com.sh1vvy.daylight.next.design.DaylightMode.DAYLIGHT.key) }
      }
    }
  }

  fun refreshWeather(force: Boolean = false) =
    viewModelScope.launch { runCatching { weatherSource.current(force) }.getOrNull()?.let(::showWeather) }

  /** Answered the weather question: [allowed] after the permission prompt, or false for "Not now". */
  fun weatherAnswered(allowed: Boolean) {
    weatherAskedMutable.value = true
    viewModelScope.launch {
      app.library.setting("weather-asked", if (allowed) "yes" else "no")
      if (allowed) refreshWeather(force = true)
    }
  }

  private fun showWeather(value: com.sh1vvy.daylight.next.data.Weather) {
    weatherMutable.value = value
    if (!com.sh1vvy.daylight.next.design.DaylightSky.pinned) com.sh1vvy.daylight.next.design.DaylightSky.conditions = value.conditions
    // Sun times only when they're plausible for a day here (a reading from elsewhere, or in the
    // wrong time zone, would put noon at night).
    value.sunrise?.takeIf { it in 3 * 60..10 * 60 }?.let { com.sh1vvy.daylight.next.design.DaylightSky.sunrise = it }
    value.sunset?.takeIf { it in 15 * 60..22 * 60 }?.let { com.sh1vvy.daylight.next.design.DaylightSky.sunset = it }
  }

  /** The language model's words on the suggestion Home leads with ([lead]), for the part of the day they were written in. */
  data class HomeLine(val part: DayPart, val text: String, val lead: String)

  // Home speaks at once in its own words (homeStatement) and never waits for these: they take the
  // second half of its sentence when they're already here, or the next time Home is opened.
  private val homeLineMutable = MutableStateFlow<HomeLine?>(null)
  val homeLine = homeLineMutable.asStateFlow()

  private val homeLinePendingMutable = MutableStateFlow(true)
  /**
   * True until your listening has loaded: Home's sentence names what you play at this hour, so it
   * waits for that (briefly) rather than saying something generic and locking it in.
   */
  val homeLinePending = homeLinePendingMutable.asStateFlow()

  // When you've listened to what: the Stage learns your mornings, evenings and late nights from it.
  private val listensMutable = MutableStateFlow<List<Listen>>(emptyList())
  val listens = listensMutable.asStateFlow()

  /** A Daylight FM station as Discover offers it: its programme on the air ([log]), and whether you're on it. */
  data class StationTile(
    val id: String,
    val name: String,
    val sign: String,
    val voiced: Boolean,
    /** Who hosts it: the name of the voice you'd hear now. Null for just the music. */
    val host: String?,
    val log: com.sh1vvy.daylight.core.Playout,
    val active: Boolean = false,
    val tuning: Boolean = false,
    /** The programme on the air right now, if the station has a schedule. */
    val show: String? = null,
    val showBrief: String? = null,
  )

  private var warmJob: Job? = null
  // Whether ElevenLabs is speaking for the hosts (else Phonon on the phone): who the host is follows the voice.
  private val elevenSpeaking = MutableStateFlow(true)

  /**
   * Writes every station's hour ahead (fetching the pools they're built on as needed). The hosts'
   * fillers and IDs aren't voiced here: each is made the first time it's needed, while a song
   * plays, and kept (or comes bundled with the app).
   */
  fun warmStations() {
    if (warmJob?.isActive == true) return
    warmJob =
      viewModelScope.launch {
        app.broadcast.loadSaved()
        launch {
          runCatching { app.experience.musicHeadlines() }.getOrNull()?.let { headlinesMutable.value = it }
        }
        val elevenWorking = app.eleven.checkOnce()
        elevenSpeaking.value = elevenWorking
        if (!elevenWorking) app.phonon.fetch()
        runCatching { app.broadcast.keepAhead() }.onFailure { android.util.Log.w("Station", "keeping the stations ahead: $it") }
      }
  }

  /**
   * Debug builds: voices every hosted station's fixed lines (fillers, show names, each hour's ID)
   * in its studio voice, kept under files/fm-voice, to be pulled into the app's assets so they ship
   * and never spend credits again. Spends ElevenLabs credits for whatever isn't bundled yet.
   */
  fun recordStationStock() {
    if (!com.sh1vvy.daylight.next.BuildConfig.DEBUG) return
    viewModelScope.launch(Dispatchers.IO) {
      val zone = java.time.ZoneId.systemDefault()
      val lines =
        com.sh1vvy.daylight.core.DaylightFm.stations.filter { it.voiced }.flatMap { station ->
          val host = station.host!!
          val voice = com.sh1vvy.daylight.next.data.HostWords.persona(station).eleven ?: return@flatMap emptyList()
          val week = java.time.LocalDate.now(zone).let { today -> (0 until 7).map { today.plusDays(it.toLong()) } }
          val marks = week.flatMap { day -> (0 until 24).map { day.atTime(it, 0).atZone(zone).toInstant().toEpochMilli() } }
          val words =
            host.shows.flatMap { com.sh1vvy.daylight.next.data.HostWords.fillers(station, it) }.distinct() +
              marks.map { com.sh1vvy.daylight.next.data.HostWords.topOfHour(station, host.show(it, zone), it, zone) }.distinct()
          words.map { voice to it }
        }
      android.util.Log.i("Host", "recording ${lines.size} stock lines, ${lines.sumOf { it.second.length }} characters")
      val made = app.eleven.recordStock(lines)
      android.util.Log.i("Host", "recorded $made new stock lines into files/fm-voice")
    }
  }

  // Music headlines (Pitchfork, Billboard) for daylight.fm's page, kept a couple of hours.
  private val headlinesMutable = MutableStateFlow<List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline>>(emptyList())
  val headlines = headlinesMutable.asStateFlow()

  /** Songs you know (played or liked), so a station's hour can say how much of it is new to you. */
  val knownKeys: StateFlow<Set<String>> =
    combine(listensMutable, app.experience.state.map { it.likes }.distinctUntilChanged()) { listens, likes ->
        listens.filter { !it.skipped }.mapTo(HashSet()) { it.track.key } + likes.map(Track::key)
      }
      .flowOn(Dispatchers.Default)
      .stateIn(viewModelScope, SharingStarted.Lazily, emptySet())

  /** The Daylight FM station playing, if any; null once anything else plays. */
  private val playingStationMutable = MutableStateFlow<String?>(null)
  val playingStation = playingStationMutable.asStateFlow()

  /** The Daylight FM station being tuned into, until its song is on. */
  private val tuningStationMutable = MutableStateFlow<String?>(null)
  val tuningStation = tuningStationMutable.asStateFlow()

  /** The stations that have something on the air, in the dial's order. */
  val stations: StateFlow<List<StationTile>> =
    combine(app.broadcast.logs, playingStationMutable, tuningStationMutable, elevenSpeaking) { logs, playing, tuning, eleven ->
        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        com.sh1vvy.daylight.core.DaylightFm.stations.mapNotNull { s ->
          val show = s.host?.show(now, zone)
          val host = s.host?.let { com.sh1vvy.daylight.next.data.HostWords.persona(s, show).let { p -> p.name ?: if (eleven) p.elevenName else p.phononName } }
          logs[s.id]?.let {
            StationTile(
              id = s.id,
              name = s.name,
              sign = s.sign,
              voiced = s.voiced,
              host = host,
              log = it,
              active = playing == s.id,
              tuning = tuning == s.id,
              show = show?.name,
              showBrief = show?.brief,
            )
          }
        }
      }
      .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  init {
    viewModelScope.launch { app.broadcast.loadSaved() }
    // Signed in (or switched account): bring the account's YouTube Music history into the log.
    viewModelScope.launch { experience.map { it.profile?.id }.distinctUntilChanged().collect { if (it != null) app.experience.importYouTubeHistory() } }
    viewModelScope.launch {
      combine(
          // Ready too, so a new account (no history to change) still settles Home's sentence.
          experience.map { Triple(it.history.firstOrNull()?.key, it.profile?.id, it.ready) }.distinctUntilChanged(),
          app.lastFm.state,
          app.lastFmHistory.revision,
          app.experience.importedPlays,
        ) { head, lastFm, revision, imported -> listOf(head, lastFm, revision, imported) }
        .collectLatest {
          listensMutable.value = runCatching { loadListens() }.getOrDefault(listensMutable.value)
          listensLoaded.value = true
          // The first reads can come before the account is known and find nothing: Home waits for
          // real listening, unless there's truly none yet (a new account, ready with no history).
          val state = app.experience.state.value
          if (listensMutable.value.isNotEmpty() || (state.ready && state.history.isEmpty())) homeLinePendingMutable.value = false
          warmStations()
        }
    }
  }

  // Worked out from the listens off the main thread whenever they change, for the pages that show
  // them: Replay's numbers (kept for the session, see ReplayBook), History's own listens and the
  // week's minutes on its Replay row.
  private val replayBookMutable = MutableStateFlow(ReplayBook(emptyList(), System.currentTimeMillis(), java.time.ZoneId.systemDefault(), viewModelScope, null))
  internal val replayBook = replayBookMutable.asStateFlow()
  private val ownListensMutable = MutableStateFlow<List<Listen>>(emptyList())
  /** Listens played in Daylight (Last.fm history left out), for History. */
  val ownListens = ownListensMutable.asStateFlow()
  /** The Last.fm history's import while it's still coming in (it can take hours in the background). */
  val lastFmImport = app.lastFmHistory.progress
  private val weekMinutesMutable = MutableStateFlow<Int?>(null)
  val weekMinutes = weekMinutesMutable.asStateFlow()

  init {
    viewModelScope.launch {
      listensMutable.drop(1).collectLatest { listens ->
        val book = ReplayBook(listens, System.currentTimeMillis(), java.time.ZoneId.systemDefault(), viewModelScope, replayBookMutable.value.retire())
        replayBookMutable.value = book
        ownListensMutable.value = withContext(Dispatchers.Default) { listens.filter { it.track.isPlayableMusic && !it.outside } }
        weekMinutesMutable.value = book.await(ReplaySpan.WEEK, 0)?.minutes
      }
    }
  }

  // The Last.fm history as last read, keyed by user and how much of it is kept: it can be ~100k
  // rows, so it's read again only when it has changed.
  private var outsideRead: Pair<String, List<OutsideListen>>? = null
  private val songNames = SongNames()
  private val merging = kotlinx.coroutines.sync.Mutex()

  /** Daylight's play log, with the connected Last.fm history merged in (see withOutsideListens). */
  private suspend fun loadListens(): List<Listen> {
    val own = app.experience.listens()
    val user = app.lastFm.session()?.name ?: return own
    val span = app.lastFmCache.span(user) ?: return own
    val key = "$user|$span"
    val outside = outsideRead?.takeIf { it.first == key }?.second ?: app.lastFmCache.listens(user).also { outsideRead = key to it }
    val known = app.library.playableTracks()
    val started = System.nanoTime()
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { merging.withLock { withOutsideListens(own, outside, known, songNames) } }.also {
      android.util.Log.i("LastFm", "listens: ${own.size} here + ${outside.size} from Last.fm → ${it.size} in ${(System.nanoTime() - started) / 1_000_000} ms")
    }
  }

  // Artists' genres for Replay, by normalized name ("" when Apple has none). Saved ones come at once;
  // new artists are asked of Apple at most once a day, one at a time, three seconds apart (its limit
  // is ~20 a minute).
  private val genresMutable = MutableStateFlow<Map<String, String>>(emptyMap())
  val genres = genresMutable.asStateFlow()
  private var genreJob: Job? = null

  fun loadGenres(names: List<String>) {
    genreJob?.cancel()
    genreJob =
      viewModelScope.launch {
        val missing = mutableListOf<String>()
        names.forEach { name ->
          val key = SearchMatcher.normalize(name)
          if (key in genresMutable.value) return@forEach
          val saved = runCatching { app.experience.savedGenre(name) }.getOrNull()
          if (saved != null) genresMutable.value = genresMutable.value + (key to saved) else missing += name
        }
        val today = java.time.LocalDate.now().toString()
        if (missing.isEmpty() || runCatching { app.library.setting(GENRES_DAY_KEY) }.getOrNull() == today) return@launch
        runCatching { app.library.setting(GENRES_DAY_KEY, today) }
        missing.forEachIndexed { i, name ->
          if (i > 0) delay(3_000)
          app.experience.fetchGenre(name)?.let { genresMutable.value = genresMutable.value + (SearchMatcher.normalize(name) to it) }
        }
      }
  }

  /** Reads the play log again, for pages that show how long each listen lasted (Replay, History). */
  fun reloadListens() {
    viewModelScope.launch { runCatching { loadListens() }.onSuccess { listensMutable.value = it } }
  }

  // What Home's suggestions have led to, per kind: how often each was in front of you and how often
  // you played it (see rankByTaste). Kept in settings; old habits fade as new ones are counted.
  private val stageTasteMutable = MutableStateFlow<Map<String, Taken>>(emptyMap())
  val stageTaste = stageTasteMutable.asStateFlow()
  private val stageSeen = HashSet<String>()

  init {
    viewModelScope.launch { stageTasteMutable.value = decodeTaste(runCatching { app.library.setting(STAGE_TASTE_KEY) }.getOrNull()) }
  }

  /** A suggestion was in front of you; counted once per suggestion per part of the day. */
  fun stageShown(id: String, part: DayPart) {
    if (stageSeen.add("${java.time.LocalDate.now()}|$part|$id")) countTaste(id, shown = 1.0, played = 0.0)
  }

  fun stagePlayed(id: String) = countTaste(id, shown = 0.0, played = 1.0)

  private fun countTaste(id: String, shown: Double, played: Double) {
    val kind = suggestionKind(id)
    val next = stageTasteMutable.value.toMutableMap()
    val was = next[kind] ?: Taken(0.0, 0.0)
    next[kind] = Taken(was.shown + shown, was.played + played)
    if (next.getValue(kind).shown > 60) next.replaceAll { _, t -> Taken(t.shown / 2, t.played / 2) }
    stageTasteMutable.value = next
    viewModelScope.launch { runCatching { app.library.setting(STAGE_TASTE_KEY, encodeTaste(next)) } }
  }

  /** The order the language model gave Home's suggestions for a part of the day (ids, best first). */
  data class StageOrder(val part: DayPart, val ids: List<String>)

  private val stageOrderMutable = MutableStateFlow<StageOrder?>(null)
  val stageOrder = stageOrderMutable.asStateFlow()
  private var arrangeJob: Job? = null
  // The day and part Home was last arranged for, and when that was last tried.
  private var arranged: String? = null
  private var arrangeTried = 0L
  private var lastCandidates: Pair<DayPart, List<com.sh1vvy.daylight.next.data.HomeOrder.Candidate>>? = null

  private val homeAiMutable = MutableStateFlow(true)
  /** Whether Gemini may arrange Home (on unless turned off in Settings). */
  val homeAi = homeAiMutable.asStateFlow()

  init {
    viewModelScope.launch { homeAiMutable.value = runCatching { app.library.setting(HOME_AI_KEY) }.getOrNull() != "0" }
  }

  fun setHomeAi(on: Boolean) {
    homeAiMutable.value = on
    if (!on) {
      arrangeJob?.cancel()
      arranged = null
      stageOrderMutable.value = null
      homeLineMutable.value = null
    }
    viewModelScope.launch {
      runCatching { app.library.setting(HOME_AI_KEY, if (on) "1" else "0") }
      if (on) lastCandidates?.let { (part, candidates) -> arrangeHome(part, candidates) }
    }
  }

  /**
   * Has Home's [candidates] put in order and a sentence written for what leads, once there are
   * three days of listening to go on: from the facts of the log, the weather and what you've taken
   * from Home before. Once for each part of a day, then kept; a failure is tried again after a while.
   */
  internal fun arrangeHome(part: DayPart, candidates: List<com.sh1vvy.daylight.next.data.HomeOrder.Candidate>) {
    if (candidates.size < 3) return
    lastCandidates = part to candidates
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.LocalDate.now()
    val key = "$today|$part"
    if (arranged == key) return
    arrangeJob?.cancel()
    arrangeJob =
      viewModelScope.launch {
        // The choice and the listening first; and the suggestions still arriving settle for a moment,
        // each change starting this again, so the one request is about all of them.
        if (runCatching { app.library.setting(HOME_AI_KEY) }.getOrNull() == "0") return@launch
        listensLoaded.first { it }
        val saved = runCatching { org.json.JSONObject(app.library.setting(HOME_ARRANGED_KEY) ?: "{}") }.getOrNull()
        if (saved?.optString("key") == key) {
          val ids = saved.optJSONArray("ids")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
          arranged = key
          showArranged(part, ids.ifEmpty { null }, saved.optString("line").ifBlank { null }, saved.optString("lead"))
          return@launch
        }
        delay(700)
        val listens = listensMutable.value
        if (withContext(Dispatchers.Default) { listeningDays(listens, zone) } < 3) return@launch
        if (System.currentTimeMillis() - arrangeTried < ARRANGE_AGAIN_MS) return@launch
        arrangeTried = System.currentTimeMillis()
        // Asked for: nothing that changes on Home from here on asks a second time.
        arranged = key
        val weather = weatherMutable.value
        val day = today.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
        val moment =
          listOfNotNull(
            "$day ${if (part == DayPart.LATE) "late at night" else part.name.lowercase()}, ${java.time.LocalTime.now().hour}:00",
            weather?.let { "Weather: ${it.conditions.label.lowercase()}, ${it.temperature}°" },
          )
        val (skips, listening) =
          withContext(Dispatchers.Default) {
            // The last song played is no longer that by the time the sentence is read again.
            skipRates(listens).filterValues { it >= .5f }.keys.take(3) to listeningFacts(listens, System.currentTimeMillis(), zone).mapNotNull { fact ->
              // Only the song's own fact carries a title; the others' brackets are theirs.
              if (fact.startsWith("Last song they played")) null else if (fact.startsWith("On repeat")) com.sh1vvy.daylight.next.data.HomeOrder.spoken(fact) else fact
            }
          }
        val said = candidates.map { it.copy(title = com.sh1vvy.daylight.next.data.HomeOrder.spoken(it.title)) }
        val prompt = com.sh1vvy.daylight.next.data.HomeOrder.prompt(moment, listening, skips, said, stageTasteMutable.value)
        val reply =
          withTimeoutOrNull(30_000) {
            com.sh1vvy.daylight.next.data.HomeWords.home(app.hostWordsKey, com.sh1vvy.daylight.next.BuildConfig.GEMINI_MODEL, prompt, com.sh1vvy.daylight.next.data.HomeOrder.SYSTEM)
          }
        if (reply == null) {
          arranged = null
          return@launch
        }
        val (ids, line, lead) = com.sh1vvy.daylight.next.data.HomeOrder.parse(reply, listening, said)
        if (line == null) android.util.Log.i("Home", "the written line didn't hold up")
        showArranged(part, ids, line, lead.orEmpty())
        runCatching {
          app.library.setting(HOME_ARRANGED_KEY, org.json.JSONObject().put("key", key).put("ids", org.json.JSONArray(ids.orEmpty())).put("line", line.orEmpty()).put("lead", lead.orEmpty()).toString())
        }
      }
  }

  private fun showArranged(part: DayPart, ids: List<String>?, line: String?, lead: String) {
    stageOrderMutable.value = ids?.let { StageOrder(part, it) }
    homeLineMutable.value = line?.let { HomeLine(part, it, lead) }
  }

  /**
   * Where the queue came from, for the queue's "From …" line: an album, playlist, artist, mix or a
   * song's radio. Null when the list has no honest name (then the line is left out). Kept across
   * restarts with the queue it belongs to.
   */
  data class QueueSource(val title: String, val artwork: String?, val kind: String)

  private val queueSourceMutable = MutableStateFlow<QueueSource?>(null)
  val queueSource = queueSourceMutable.asStateFlow()

  init {
    viewModelScope.launch {
      val saved = runCatching { app.library.setting(QUEUE_SOURCE_KEY) }.getOrNull()
      queueSourceMutable.compareAndSet(null, saved?.let { decodeQueueSource(it) })
    }
  }

  private fun setQueueSource(source: QueueSource?) {
    queueSourceMutable.value = source
    viewModelScope.launch { runCatching { app.library.setting(QUEUE_SOURCE_KEY, source?.let(::encodeQueueSource).orEmpty()) } }
  }

  /** Plays an album or playlist from the top without opening it, carrying on into autoplay after. */
  fun playCollection(card: CatalogCard, shuffle: Boolean = false) {
    // A card that is really one song plays it, with its radio after.
    card.track?.let { return playRadio(it) }
    val id = card.browseId ?: return app.notify("${card.title} can't be played right now.")
    viewModelScope.launch {
      val tracks =
        runCatching { app.experience.cachedCollection(id) ?: app.experience.collection(id) }.getOrNull().orEmpty()
      if (tracks.isEmpty()) app.notify("Couldn't load ${card.title}. Check your connection.")
      else if (shuffle) playShuffled(tracks, card.queueSource()) else play(tracks, 0, source = card.queueSource())
    }
  }

  /** An artist's station: their best-known song, then radio from it. */
  fun playArtist(card: CatalogCard) {
    val id = card.browseId ?: return app.notify("${card.title} can't be played right now.")
    viewModelScope.launch {
      val songs = runCatching { artistRepository.load(id, card.title) {}.tracks }.getOrNull().orEmpty()
      songs.firstOrNull()?.let { playRadio(it, QueueSource(card.title, card.artwork, "artist")) } ?: app.notify("Couldn't load ${card.title}. Check your connection.")
    }
  }

  // Jump back in: the records, playlists, artists and mixes you opened lately, newest first.
  private val recentsMutable = MutableStateFlow<List<CatalogCard>>(emptyList())
  val recents = recentsMutable.asStateFlow()

  init {
    viewModelScope.launch {
      recentsMutable.value = runCatching { decodeRecents(app.library.setting(RECENTS_KEY)) }.getOrDefault(emptyList())
    }
  }

  fun opened(card: CatalogCard) {
    if (card.track != null || card.browseId == null || card.kind == "category") return
    val next = (listOf(card) + recentsMutable.value.filterNot { it.id == card.id }).take(12)
    recentsMutable.value = next
    viewModelScope.launch { runCatching { app.library.setting(RECENTS_KEY, encodeRecents(next)) } }
  }

  // What you searched for and then acted on (played, opened or submitted), newest first.
  private val recentSearchesMutable = MutableStateFlow<List<String>>(emptyList())
  val recentSearches = recentSearchesMutable.asStateFlow()

  init {
    viewModelScope.launch {
      recentSearchesMutable.value =
        runCatching {
            val saved = org.json.JSONArray(app.library.setting(RECENT_SEARCHES_KEY) ?: "[]")
            List(saved.length()) { saved.getString(it) }
          }
          .getOrDefault(emptyList())
    }
  }

  fun searched(query: String) {
    val text = query.trim().replace(Regex("\\s+"), " ")
    if (text.length < 2) return
    val key = SearchMatcher.normalize(text)
    saveRecentSearches((listOf(text) + recentSearchesMutable.value.filterNot { SearchMatcher.normalize(it) == key }).take(8))
  }

  // Portraits for artists known only by name (search's "Right now"), found once and kept.
  private val portraitsMutable = MutableStateFlow<Map<String, String>>(emptyMap())
  val portraits = portraitsMutable.asStateFlow()
  private val portraitAsked = HashSet<String>()

  fun loadPortrait(name: String) {
    val key = SearchMatcher.normalize(name)
    if (!portraitAsked.add(key)) return
    viewModelScope.launch {
      val image = runCatching { app.experience.portraitByName(name) }.getOrNull()
      if (image != null) portraitsMutable.value = portraitsMutable.value + (key to image) else portraitAsked.remove(key)
    }
  }

  fun forgetSearch(query: String) = saveRecentSearches(recentSearchesMutable.value - query)

  fun forgetSearches() = saveRecentSearches(emptyList())

  private fun saveRecentSearches(next: List<String>) {
    recentSearchesMutable.value = next
    viewModelScope.launch { runCatching { app.library.setting(RECENT_SEARCHES_KEY, org.json.JSONArray(next).toString()) } }
  }

  private suspend fun becauseYouPlay(name: String): BecauseYouPlay? {
    val artist =
      artistRepository.searchArtists(name).firstOrNull {
        it.kind == "artist" && SearchMatcher.normalize(it.title) == SearchMatcher.normalize(name)
      } ?: return null
    val id = artist.browseId ?: return null
    val profile = artistRepository.load(id, artist.title) {}
    val related =
      profile.sections
        .firstOrNull { section -> section.cards.size >= 3 && section.cards.all { it.kind == "artist" } }
        ?.cards
        ?.filterNot { SearchMatcher.normalize(it.title) == SearchMatcher.normalize(name) }
        ?.take(10)
        .orEmpty()
    if (related.size < 3) return null
    return BecauseYouPlay(artist.copy(artwork = artist.artwork ?: profile.artwork), related)
  }

  // A song from somewhere else (Apple's charts, Last.fm history) that has to be found on YouTube
  // Music before it can play, be liked or be added anywhere.
  private val Track.elsewhere: Boolean
    get() = provider == com.sh1vvy.daylight.youtube.AppleCatalog.PROVIDER || provider == OUTSIDE_PROVIDER

  /** Runs [then] with the YouTube Music recording of [track] (itself, for a YouTube track). */
  private fun withRecording(track: Track, then: (Track) -> Unit) {
    if (!track.elsewhere) return then(track)
    viewModelScope.launch {
      val found =
        try {
          app.experience.recording(track)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
      if (found != null) then(found) else app.notify("“${track.title}” isn’t on YouTube Music.")
    }
  }

  fun search(query: String, immediate: Boolean = false) {
    searcher.search(query, immediate)
    runCatalogSearch(query, immediate)
    val text = query.trim().replace(Regex("\\s+"), " ")
    val generation = ++artistSearchGeneration
    artistSearchJob?.cancel()
    artistWarmJob?.cancel()
    if (text.length < 2) {
      artistSearchMutable.value = ArtistSearch(query)
      return
    }
    val same = artistSearchMutable.value.query.trim().equals(text, ignoreCase = true)
    artistSearchMutable.value =
      ArtistSearch(
        query,
        if (same) artistSearchMutable.value.cards else emptyList(),
        loading = true,
      )
    // Artist requests cannot delay a song search, and an older response cannot replace a newer
    // query.
    artistSearchJob =
      viewModelScope.launch {
        try {
          if (!immediate) delay(320)
          val cards = artistRepository.searchTyped(text) { app.catalog.search(it, SearchKind.ARTISTS, app.experience.playbackAuth()).cards }
          ensureActive()
          if (generation == artistSearchGeneration)
            artistSearchMutable.value = ArtistSearch(query, cards)
          SearchIntent.artist(text, cards)?.let { hit ->
            artistWarmJob =
              viewModelScope.launch {
                try {
                  artistRepository.prepareVisuals(hit.title)
                } catch (cancelled: CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  /* Optional artwork never blocks search. */
                }
              }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          if (generation == artistSearchGeneration)
            artistSearchMutable.update { it.copy(loading = false, failed = true, needsAccount = error is SearchNeedsAccount) }
        }
      }
  }

  private val artistFinished = java.util.concurrent.ConcurrentHashMap<String, Long>()

  fun openArtist(id: String, name: String, force: Boolean = false) {
    if (!id.matches(Regex("UC[A-Za-z0-9_-]{22}"))) return
    if (artistMutable.value.id == id && artistJob?.isActive == true) return
    // Back to an artist opened a moment ago: show it exactly as it was rather than rebuild it.
    val finished = artistFinished[id]
    if (!force && finished != null && android.os.SystemClock.elapsedRealtime() - finished < 15 * 60_000L) {
      artistSnapshot(id)?.let { profile ->
        artistJob?.cancel()
        ++artistGeneration
        artistMutable.value = ArtistScreen(id, profile.name, profile)
        return
      }
    }
    val generation = ++artistGeneration
    artistJob?.cancel()
    val previous = artistSnapshot(id)
    artistMutable.value = ArtistScreen(id, name, previous, loading = true)
    artistJob =
      viewModelScope.launch {
        try {
          val profile =
            artistRepository.load(id, name) { update ->
              if (generation == artistGeneration) {
                artistSnapshots[id] = update
                artistMutable.value = ArtistScreen(id, update.name, update, loading = true)
              }
            }
          ensureActive()
          if (generation == artistGeneration) {
            artistSnapshots[id] = profile
            artistFinished[id] = android.os.SystemClock.elapsedRealtime()
            artistMutable.value = ArtistScreen(id, profile.name, profile)
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          if (generation == artistGeneration)
            artistMutable.update { it.copy(loading = false, failed = true) }
        }
      }
  }

  /**
   * "Shuffle" on a page: a random song first, then the rest mixed, with shuffle on, so turning it
   * off carries on through the list in its own order.
   */
  fun playShuffled(tracks: List<Track>, source: QueueSource? = null) {
    if (tracks.isEmpty()) return
    // The first song is one that can start right away (playable, and on the phone when offline).
    val here = if (!online.value) onPhone.value.mapTo(HashSet()) { it.track.key } else null
    val ready = tracks.indices.filter { i ->
      val t = tracks[i]
      t.provenance != TrackProvenance.LISTENED && (t.provider != app.provider.id || t.isPlayableMusic) && (here == null || t.key in here)
    }
    play(tracks, ready.ifEmpty { tracks.indices.toList() }.random(), source = source, shuffle = true)
  }

  fun play(tracks: List<Track>, index: Int, startRadio: Boolean = true, startPositionMs: Long = 0L, source: QueueSource? = null, shuffle: Boolean = false) {
    if (tracks.isEmpty() || index !in tracks.indices) return
    val selected = tracks[index]
    // Offline, a list keeps to the songs on the phone, with nothing to go looking for after it.
    if (!online.value) {
      val here = onPhone.value.mapTo(HashSet()) { it.track.key }
      if (selected.key !in here) return app.notify("“${selected.title}” isn't on your phone.")
      val kept = tracks.filter { it.key in here }
      if (kept.size < tracks.size || startRadio) return play(kept, kept.indexOfFirst { it.key == selected.key }, false, startPositionMs, source, shuffle)
    }
    if (selected.provider == app.provider.id && !selected.isPlayableMusic) {
      app.notify("This saved item needs a verified YouTube Music audio version.")
      return
    }
    // A song known only from Last.fm: find it first, then the playable songs after it.
    if (selected.provenance == TrackProvenance.LISTENED)
      return withRecording(selected) { found -> play(listOf(found) + tracks.drop(index + 1), 0, startRadio, startPositionMs, source, shuffle) }
    fun playable(t: Track) = t.provenance != TrackProvenance.LISTENED && (t.provider != app.provider.id || t.isPlayableMusic)
    val playable = tracks.filter(::playable)
    val selectedIndex = tracks.take(index).count(::playable)
    if (startRadio) playingStationMutable.value = null
    controller?.run {
      val items = playable.map { QueueEntry.of(it).mediaItem() }
      setMediaItems(items, selectedIndex, startPositionMs.coerceAtLeast(0L))
      // The service starts every new list unshuffled; this turns it on for this list once it's there.
      if (shuffle && items.size > 1) this@DaylightModel.shuffle(true, items[selectedIndex].mediaId) else shuffleWanted = null
      // One song with autoplay after it is that song's radio; any other unnamed list says nothing.
      setQueueSource(
        source ?: playable.singleOrNull()?.takeIf { startRadio && autoplay }?.let { QueueSource("${it.title} radio", it.artwork, "radio") }
      )
      prepare()
      play()
      // A list never just stops: once its last few songs come up, autoplay carries on from there
      // (unless you've turned autoplay off).
      if (startRadio) radio(autoplay)
    }
  }

  /** The Jam you're in, if any. */
  val jam: StateFlow<com.sh1vvy.daylight.next.jam.JamState?>
    get() = app.jam.state

  /**
   * Starts a Jam from what's playing (the listening service sends the queue as the room opens) and
   * returns its code, or null with the reason already said.
   */
  suspend fun startJam(): String? =
    try {
      app.jam.start(jamIdentity()).code
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (refused: com.sh1vvy.daylight.next.jam.JamRefused) {
      app.notify(refused.message ?: "Couldn’t start a Jam.")
      null
    } catch (_: Exception) {
      app.notify("Couldn’t start a Jam. Check your connection.")
      null
    }

  /**
   * Joins the Jam behind an invite (moving out of any other one only once it has said yes) and
   * opens the player on it. Says who you're listening with; a full or ended Jam says so instead.
   */
  fun joinJam(code: String) {
    viewModelScope.launch { enterJam(code)?.let(app::notify) }
  }

  /**
   * Joins the Jam with [code] (an invite, or typed into the player's menu) and returns null, or
   * why it couldn't, for the caller to say where it was asked. A [typed] code that leads nowhere
   * was probably mistyped rather than ended.
   */
  suspend fun enterJam(code: String, typed: Boolean = false): String? {
    val now = app.jam.state.value
    val inOne = now != null && now.link != com.sh1vvy.daylight.next.jam.JamLink.ENDED
    if (inOne && now!!.code == code) {
      playerRequest.value = true
      return null
    }
    try {
      app.jam.join(code, jamIdentity())
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (refused: com.sh1vvy.daylight.next.jam.JamRefused) {
      if (typed && refused.why == "no_jam") return "No Jam with that code."
      return refused.message ?: "Couldn’t join that Jam."
    } catch (_: Exception) {
      return "Couldn’t join that Jam. Check your connection."
    }
    playerRequest.value = true
    viewModelScope.launch {
      val live = withTimeoutOrNull(8_000) { app.jam.state.first { it?.link == com.sh1vvy.daylight.next.jam.JamLink.LIVE } }
      live?.partner?.let { app.notify("Listening with ${it.name}") }
    }
    return null
  }

  fun leaveJam() {
    viewModelScope.launch { app.jam.leave() }
  }

  /** You, as the other phone sees you: your account's name, else this phone's own name. */
  private fun jamIdentity(): com.sh1vvy.daylight.next.jam.JamIdentity {
    val profile = experience.value.profile
    val phone =
      android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
        ?.ifBlank { null } ?: android.os.Build.MODEL
    return com.sh1vvy.daylight.next.jam.JamIdentity(
      name = profile?.name?.ifBlank { null } ?: phone,
      device = app.jamSeats.device(),
      avatar = profile?.avatar?.takeIf { it.startsWith("https://") },
    )
  }

  /** Pause in [minutes], at the end of this song (-1), or turn the sleep timer off (0). */
  fun sleep(minutes: Int) {
    controller?.sendCustomCommand(
      SessionCommand(ListeningService.SLEEP, android.os.Bundle.EMPTY),
      android.os.Bundle().apply { putInt(ListeningService.SLEEP_MINUTES, minutes) },
    )
  }

  /** Autoplay (and My Mix) on or off for what's playing; never a station (see [playStation]). */
  private fun radio(enabled: Boolean, mix: Boolean = false) {
    playingStationMutable.value = null
    controller?.sendCustomCommand(
      SessionCommand(ListeningService.RADIO, android.os.Bundle.EMPTY),
      android.os.Bundle().apply {
        putBoolean("enabled", enabled)
        putBoolean("mix", mix)
      },
    )
  }

  /** On a Daylight FM station: never play the current song on the radio again, and move on. */
  fun dislikeOnAir() {
    controller?.sendCustomCommand(SessionCommand(ListeningService.DISLIKE, android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
  }

  private val hostVoiceMutable = MutableStateFlow("eleven")
  /** Who reads Daylight FM's links: "eleven" (studio voices), "phonon" (the phone's only). */
  val hostVoice = hostVoiceMutable.asStateFlow()

  fun setHostVoice(voice: String) {
    hostVoiceMutable.value = voice
    viewModelScope.launch { runCatching { app.library.setting(ListeningService.HOST_VOICE, voice) } }
  }

  private val phononEnabledMutable = MutableStateFlow(app.phonon.enabled)
  /** Whether on-device CPU voice processing (Phonon) is enabled. Off by default to keep phone cool. */
  val phononEnabled = phononEnabledMutable.asStateFlow()

  fun setPhononEnabled(enabled: Boolean) {
    phononEnabledMutable.value = enabled
    app.phonon.enabled = enabled
    if (!enabled) app.phonon.disable()
    viewModelScope.launch { runCatching { app.library.setting(ListeningService.PHONON_ENABLED, enabled.toString()) } }
  }

  private val startPrefs = app.getSharedPreferences("start", android.content.Context.MODE_PRIVATE)
  private val startOnDiscoverMutable = MutableStateFlow(startPrefs.getBoolean(START_ON_DISCOVER, false))
  /** Whether the app opens on Discover instead of Home. Read at launch, so it's kept in preferences. */
  val startOnDiscover = startOnDiscoverMutable.asStateFlow()

  fun setStartOnDiscover(value: Boolean) {
    startOnDiscoverMutable.value = value
    startPrefs.edit().putBoolean(START_ON_DISCOVER, value).apply()
  }

  private val crossfadeMutable = MutableStateFlow(6)
  /** How long songs overlap at a change, in seconds (0 = off). */
  val crossfade = crossfadeMutable.asStateFlow()

  init {
    viewModelScope.launch {
      runCatching { app.library.setting(ListeningService.HOST_VOICE) }.getOrNull()?.takeIf(String::isNotBlank)?.let { hostVoiceMutable.value = it }
      runCatching { app.library.setting(ListeningService.PHONON_ENABLED) }.getOrNull()?.let {
        val on = it == "true"
        phononEnabledMutable.value = on
        app.phonon.enabled = on
      }
      runCatching { app.library.setting(ListeningService.CROSSFADE_SECONDS) }.getOrNull()?.toIntOrNull()?.let { crossfadeMutable.value = it.coerceIn(0, 12) }
    }
  }

  private val automixMutable = MutableStateFlow(AutomixChoice())
  /** Automix: on or off, its style, and whether it keeps two voices apart. */
  val automix = automixMutable.asStateFlow()

  data class AutomixChoice(val on: Boolean = false, val style: com.sh1vvy.daylight.core.automix.AutomixStyle = com.sh1vvy.daylight.core.automix.AutomixStyle.GENTLE, val avoidVocals: Boolean = true)

  init {
    viewModelScope.launch {
      runCatching {
          AutomixChoice(
            app.library.setting(ListeningService.AUTOMIX_ON) == "true",
            ListeningService.styleOf(app.library.setting(ListeningService.AUTOMIX_STYLE)),
            app.library.setting(ListeningService.AUTOMIX_VOCALS) != "false",
          )
        }
        .getOrNull()
        ?.let { automixMutable.value = it }
    }
  }

  fun setAutomix(choice: AutomixChoice) {
    automixMutable.value = choice
    viewModelScope.launch {
      runCatching {
        app.library.setting(ListeningService.AUTOMIX_ON, choice.on.toString())
        app.library.setting(ListeningService.AUTOMIX_STYLE, choice.style.name.lowercase())
        app.library.setting(ListeningService.AUTOMIX_VOCALS, choice.avoidVocals.toString())
      }
      controller?.sendCustomCommand(
        SessionCommand(ListeningService.AUTOMIX, android.os.Bundle.EMPTY),
        android.os.Bundle().apply {
          putBoolean(ListeningService.AUTOMIX_ON, choice.on)
          putString(ListeningService.AUTOMIX_STYLE, choice.style.name)
          putBoolean(ListeningService.AUTOMIX_VOCALS, choice.avoidVocals)
        },
      )
    }
  }

  fun setCrossfade(seconds: Int) {
    val value = seconds.coerceIn(0, 12)
    crossfadeMutable.value = value
    viewModelScope.launch {
      runCatching { app.library.setting(ListeningService.CROSSFADE_SECONDS, value.toString()) }
      controller?.sendCustomCommand(
        SessionCommand(ListeningService.CROSSFADE, android.os.Bundle.EMPTY),
        android.os.Bundle().apply { putInt(ListeningService.CROSSFADE_SECONDS, value) },
      )
    }
  }

  /** What saved artwork takes up on the phone, in bytes. */
  suspend fun imageCacheBytes(): Long =
    withContext(Dispatchers.IO) { coil3.SingletonImageLoader.get(getApplication<Application>()).diskCache?.size ?: 0L }

  /** Forgets saved artwork; it's fetched again as it's needed. */
  suspend fun clearImageCache() =
    withContext(Dispatchers.IO) {
      val loader = coil3.SingletonImageLoader.get(getApplication<Application>())
      loader.diskCache?.clear()
      withContext(Dispatchers.Main) { loader.memoryCache?.clear() }
    }

  /** Debug builds: [ms] before the current song's end. */
  fun seekToTail(ms: Long) {
    controller?.sendCustomCommand(
      SessionCommand(ListeningService.TAIL, android.os.Bundle.EMPTY),
      android.os.Bundle().apply { putLong(ListeningService.TAIL_MS, ms) },
    )
  }

  /** Debug builds: the host's voice over the current song's end. */
  fun say(text: String) {
    controller?.sendCustomCommand(
      SessionCommand(ListeningService.SAY, android.os.Bundle.EMPTY),
      android.os.Bundle().apply { putString(ListeningService.SAY_TEXT, text) },
    )
  }

  /**
   * Tunes into a Daylight FM station where it is on the air now (the song and moment the dial
   * shows). The service plays it from its log; playing anything else ends it.
   */
  fun playStation(id: String) {
    if (com.sh1vvy.daylight.core.DaylightFm.station(id) == null) return
    val player = controller ?: return
    tuningStationMutable.value = id
    playingStationMutable.value = id
    player
      .sendCustomCommand(SessionCommand(ListeningService.TUNE, android.os.Bundle.EMPTY), android.os.Bundle().apply { putString(ListeningService.TUNE_STATION, id) })
      .addListener({ tuningStationMutable.compareAndSet(id, null) }, androidx.core.content.ContextCompat.getMainExecutor(app))
  }

  fun playRadio(track: Track) = playRadio(track, null)

  private fun playRadio(track: Track, source: QueueSource?) {
    if (track.elsewhere) return withRecording(track) { playRadio(it, source) }
    if (track.provider == app.provider.id && !track.isPlayableMusic) return
    play(listOf(track), 0, source = source)
  }

  fun playMix() {
    val state = experience.value
    if (state.picks.isEmpty()) return
    // My Mix is music-first: liked music videos stay on the Liked page, not in the mix.
    val familiar = (state.likes + state.history).filter(Track::isCatalogAudio).distinctBy(Track::key).shuffled()
    // With a region chosen, recommendations stay with your artists and the region's.
    val guard = state.musicGuard()
    val discoveries =
      (state.regionSongs() +
          (state.recommendations + state.home.sections.flatMap { it.cards }.mapNotNull { it.track })
            .filter(guard::allows))
        .distinctBy(Track::key)
        .shuffled()
    val tracks = mixQueue(familiar, discoveries.ifEmpty { state.picks }, 20)
    if (tracks.isNotEmpty()) {
      play(tracks, 0, source = QueueSource("My Mix", tracks.first().artwork, "mix"))
      radio(autoplay, mix = true)
    }
  }

  fun guest() = viewModelScope.launch { app.experience.guest() }

  fun setRegion(code: String?) = viewModelScope.launch { app.experience.setRegion(code) }

  suspend fun coverArt(id: String): String? = app.experience.coverArt(id)

  fun setPreferMusicOnly(enabled: Boolean) = viewModelScope.launch { app.experience.setPreferMusicOnly(enabled) }

  /** The current song's other version (official audio ↔ music video), strictly matched, or null. */
  suspend fun otherVersion(track: Track): Track? = app.experience.otherVersion(track)

  /**
   * Play [other] in place of the current song, in the same queue slot. The position carries over
   * only when both versions run the same length; otherwise the new version starts from the top.
   */
  fun switchVersion(current: QueueEntry, other: Track) {
    val player = controller ?: return
    val index = player.currentMediaItemIndex
    if (index < 0 || player.currentMediaItem?.mediaId != current.id) return
    val sameLength =
      current.track.durationMs > 0 && other.durationMs > 0 &&
        kotlin.math.abs(current.track.durationMs - other.durationMs) <= TrackMatch.SAME_MASTER_SECONDS * 1000
    val position = if (sameLength) player.currentPosition else 0L
    player.replaceMediaItem(index, QueueEntry(current.id, other).mediaItem(player.getMediaItemAt(index).lane()))
    player.seekTo(index, position)
  }

  /** New every time the app opens and on each refresh, so Quick picks draw a fresh set. */
  private val homeSeedMutable = MutableStateFlow(System.nanoTime())
  val homeSeed = homeSeedMutable.asStateFlow()

  fun refresh() {
    becauseTurn.value++
    homeSeedMutable.value = System.nanoTime()
    app.experience.refresh()
  }

  fun signOut() =
    viewModelScope.launch {
      radio(false)
      controller?.clearMediaItems()
      app.experience.signOut()
    }

  suspend fun artistImage(artist: LibraryArtist) = app.experience.artistImage(artist)

  data class Collection(
    val id: String = "",
    val tracks: List<Track> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
  )

  // Every album or playlist opened lately, by id, so going back to one finds it exactly as it
  // was (same songs, same extras) on the first frame, and its scroll position can come back.
  private val collectionsMutable = MutableStateFlow<Map<String, Collection>>(emptyMap())
  val collections = collectionsMutable.asStateFlow()
  private val collectionJobs = HashMap<String, Job>()

  private fun putCollection(value: Collection) =
    collectionsMutable.update { (it - value.id + (value.id to value)).entries.toList().takeLast(16).associate { e -> e.key to e.value } }

  data class Category(
    val id: String = "",
    val feed: HomeFeed = HomeFeed(),
    val loading: Boolean = false,
    val failed: Boolean = false,
  )

  // One feed per mood or genre, as collections are kept: a page shows only its own, and coming back
  // to one shows it as it was rather than going blank while it loads again.
  private val categoriesMutable = MutableStateFlow<Map<String, Category>>(emptyMap())
  val categories = categoriesMutable.asStateFlow()
  private val categoryJobs = HashMap<String, Job>()
  private val categoryLoaded = HashMap<String, Long>()

  private fun putCategory(value: Category) =
    categoriesMutable.update { (it - value.id + (value.id to value)).entries.toList().takeLast(16).associate { e -> e.key to e.value } }

  /** Loads a mood or genre; one loaded in the last 15 minutes stays as it is unless [force]d. */
  fun openCategory(card: CatalogCard, force: Boolean = false) {
    val id = card.id
    if (categoryJobs[id]?.isActive == true) return
    val known = categoriesMutable.value[id]
    val loaded = categoryLoaded[id]
    if (!force && known != null && !known.failed && known.feed.sections.isNotEmpty() && loaded != null &&
      android.os.SystemClock.elapsedRealtime() - loaded < 15 * 60_000L) return
    putCategory(Category(id, known?.feed ?: HomeFeed(), loading = true))
    categoryJobs[id] =
      viewModelScope.launch {
        try {
          if (known == null || known.feed.sections.isEmpty())
            app.experience.cachedCategory(card)?.let { putCategory(Category(id, it, loading = true)) }
          putCategory(Category(id, app.experience.category(card)))
          categoryLoaded[id] = android.os.SystemClock.elapsedRealtime()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          val shown = categoriesMutable.value[id]?.feed ?: HomeFeed()
          putCategory(Category(id, shown, loading = false, failed = shown.sections.isEmpty()))
        }
      }
  }

  /** What an album or playlist page shows after its songs. */
  data class CollectionMore(
    val id: String = "",
    val moreBy: HomeSection? = null,
    val similar: HomeSection? = null,
    val featured: List<CatalogCard> = emptyList(),
  )

  private val moresMutable = MutableStateFlow<Map<String, CollectionMore>>(emptyMap())
  val collectionMores = moresMutable.asStateFlow()
  private val moreJobs = HashMap<String, Job>()
  private val EXTRAS_FRESH_MS = 24 * 60 * 60_000L

  private val moreSaves = kotlinx.coroutines.sync.Mutex()

  private fun putMore(value: CollectionMore) {
    moresMutable.update { (it - value.id + (value.id to value)).entries.toList().takeLast(16).associate { e -> e.key to e.value } }
    // Saved as shown, so the next visit (or launch) has the whole bottom of the page at once.
    viewModelScope.launch {
      moreSaves.withLock {
        val latest = moresMutable.value[value.id] ?: return@withLock
        runCatching { app.experience.saveExtras(latest.id, latest.moreBy, latest.similar, latest.featured) }
      }
    }
  }

  private fun loadMore(id: String) {
    if (id in moresMutable.value || moreJobs[id]?.isActive == true) return
    moreJobs[id] =
      viewModelScope.launch {
        // The saved bottom of the page first; it's fetched again only once a day old.
        val saved = runCatching { app.experience.savedExtras(id) }.getOrNull()
        if (saved != null) {
          moresMutable.update { (it - id + (id to CollectionMore(id, saved.moreBy, saved.similar, saved.featured))) }
          if (System.currentTimeMillis() - saved.checkedAt in 0 until EXTRAS_FRESH_MS) return@launch
        }
        val extras = runCatching { app.experience.collectionExtras(id) }.getOrNull() ?: return@launch
        val album = id.startsWith("MPRE")
        // YouTube's own related shelf ("Releases for you"); "Other versions" is the same record.
        val related =
          extras.shelves.firstOrNull { !it.title.contains("other version", true) }
            ?.let { shelf -> shelf.copy(id = "similar", title = if (album) "Similar albums for you" else shelf.title, cards = shelf.cards.filter { it.track == null }.take(12)) }
            ?.takeIf { it.cards.isNotEmpty() }
        // A playlist's featured artists: who's on the most of its songs.
        val featured =
          if (album) emptyList()
          else
            extras.credits.take(12).map { (card, count) ->
              // A portrait already known stays: the refresh never blanks a circle.
              card.copy(subtitle = if (count == 1) "1 song" else "$count songs", artwork = card.artwork ?: saved?.featured?.find { it.id == card.id }?.artwork)
            }
        putMore(CollectionMore(id, saved?.moreBy, related, featured.ifEmpty { saved?.featured.orEmpty() }))
        // Their portraits, all at once, so the row is whole by the time it scrolls into view.
        if (featured.any { it.artwork == null }) {
          val portraits = withPortraits(featured)
          moresMutable.value[id]?.let { putMore(it.copy(featured = portraits)) }
        }
        // Some playlists' rows carry no artist links: count who's on its songs instead, and find
        // each artist by name (only an exact match counts).
        if (!album && featured.isEmpty()) {
          val songs = runCatching { app.experience.cachedCollection(id) ?: app.experience.collection(id) }.getOrNull().orEmpty()
          val counts = songs.groupingBy { leadArtist(it.artist) }.eachCount().filterKeys(String::isNotBlank).entries.sortedByDescending { it.value }.take(10)
          val found =
            counts.mapNotNull { (name, n) ->
              runCatching {
                  artistRepository.searchArtists(name).firstOrNull { it.kind == "artist" && SearchMatcher.normalize(it.title) == SearchMatcher.normalize(name) }
                }
                .getOrNull()
                ?.copy(subtitle = if (n == 1) "1 song" else "$n songs")
            }
          if (found.isNotEmpty()) {
            moresMutable.value[id]?.let { putMore(it.copy(featured = found)) }
            val portraits = withPortraits(found)
            moresMutable.value[id]?.let { putMore(it.copy(featured = portraits)) }
          }
        }
        // More by the album's artist: their albums and singles, this one left out.
        val artist = extras.artist?.takeIf { album } ?: return@launch
        val profile = runCatching { artistRepository.load(artist.browseId ?: return@launch, artist.title) {} }.getOrNull() ?: return@launch
        val theirs =
          profile.sections
            .filter { s -> s.title.contains("album", true) || s.title.contains("single", true) || s.title.contains("ep", true) }
            .flatMap { it.cards }
            .filter { it.id != id && it.browseId != id && it.track == null }
            .distinctBy { it.id }
            .take(12)
        if (theirs.isNotEmpty())
          moresMutable.value[id]?.let { putMore(it.copy(moreBy = HomeSection("more-by", "More by ${artist.title}", theirs))) }
      }
  }

  suspend fun artistPortrait(id: String): String? = app.experience.artistPortrait(id)

  /** Saves playlists not opened yet in the background, so their first open is instant. */
  fun warmCollections(ids: List<String>) {
    val context = getApplication<Application>()
    val loader = coil3.SingletonImageLoader.get(context)
    // The size the page's 48 dp rows ask for, so these land in the same disk entry.
    val px = artworkRequestPx((48 * context.resources.displayMetrics.density).toInt())
    app.experience.warmCollections(ids) { tracks ->
      tracks.asSequence().mapNotNull { artworkAt(it.artwork, px) }.distinct().take(16).forEach { url ->
        // Disk only: these aren't on screen yet, so they don't push anything out of memory.
        loader.execute(artworkRequest(context, url, px).newBuilder().memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build())
      }
    }
  }

  private suspend fun withPortraits(cards: List<CatalogCard>): List<CatalogCard> =
    kotlinx.coroutines.coroutineScope {
      cards.map { card ->
        async {
          if (card.artwork != null) card
          else card.copy(artwork = card.browseId?.let { runCatching { artistPortrait(it) }.getOrNull() })
        }
      }.awaitAll()
    }

  /** Looks up an artist's Apple visuals ahead of a tap, so their page opens with its motion and colour known. Cached; never throws. */
  fun warmArtist(name: String) {
    viewModelScope.launch {
      try {
        artistRepository.prepareVisuals(name)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {}
    }
  }

  private val chartsMutable = MutableStateFlow<com.sh1vvy.daylight.core.WeeklyCharts?>(null)
  /** This week's charts, once Discover's Charts have been opened. */
  val charts = chartsMutable.asStateFlow()
  private var chartsJob: Job? = null

  fun loadCharts(force: Boolean = false) {
    if (chartsJob?.isActive == true) return
    chartsJob = viewModelScope.launch { runCatching { app.experience.weeklyCharts(force) }.getOrNull()?.let { chartsMutable.value = it } }
  }

  /** Loads a collection unless it's already here; one already shown stays exactly as it was. */
  /**
   * Shows an album or playlist from memory or its saved copy at once (the library-core collection
   * cache); it's fetched again only when that copy is 15 minutes old, or when [force]d. A refresh
   * keeps the saved list on screen until the complete new one is in.
   */
  fun openCollection(id: String, force: Boolean = false) {
    if (id.startsWith(com.sh1vvy.daylight.next.data.Shares.PLAYLIST_PREFIX)) return openSharedCollection(id, force)
    loadMore(id)
    checkOwnership(id)
    val records = app.experience.openCollection(id, force)
    if (collectionJobs[id]?.isActive == true) return
    collectionJobs[id] =
      viewModelScope.launch {
        // Mirrors the record until it settles; the next visit opens it again.
        records
          .transformWhile { emit(it); it.loading }
          .collect { load ->
            putCollection(Collection(id, load.listing?.rows.orEmpty(), loading = load.loading, failed = load.failure != null))
          }
      }
  }

  fun add(track: Track) {
    if (track.elsewhere) return withRecording(track, ::add)
    if (track.provider == app.provider.id && !track.isPlayableMusic) {
      app.notify("Only verified YouTube Music songs and videos can be added.")
      return
    }
    val player = controller ?: return
    // Nothing queued: adding the first song just plays it.
    if (player.mediaItemCount == 0) return play(listOf(track), 0, startRadio = false)
    val lanes = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).lane() }
    player.addMediaItem(addedSlot(lanes, player.currentMediaItemIndex), QueueEntry.of(track).mediaItem(com.sh1vvy.daylight.player.PlayerQueueLane.ADDED))
    // The queue had run out: the song you added is next, and plays.
    if (player.playbackState == Player.STATE_ENDED) {
      player.seekToNextMediaItem()
      player.play()
    }
  }

  fun playPause() {
    controller?.run {
      if (playWhenReady && playbackState != Player.STATE_ENDED && playerError == null) pause()
      else {
        if (playbackState == Player.STATE_IDLE) prepare()
        // A queue that has run out plays again from its first song (the service does the same).
        if (playbackState == Player.STATE_ENDED) seekToDefaultPosition(0)
        play()
      }
    }
  }

  fun next() {
    controller?.seekToNextMediaItem()
  }

  fun previous() {
    // Restarts the song when past 3 s, otherwise goes to the previous one.
    controller?.seekToPrevious()
  }

  val providerId: String
    get() = app.provider.id

  /** [track]'s album and artists, for the player's menu; empty when the catalogue doesn't link them. */
  suspend fun songLinks(track: Track): com.sh1vvy.daylight.core.SongLinks =
    if (track.provider == app.provider.id) runCatching { app.experience.songLinks(track) }.getOrDefault(com.sh1vvy.daylight.core.SongLinks())
    else com.sh1vvy.daylight.core.SongLinks()

  // Which of your library's playlists you made (only those can be edited), asked once a session.
  private val ownedMutable = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  val ownedPlaylists = ownedMutable.asStateFlow()

  private fun checkOwnership(id: String) {
    val state = app.experience.state.value
    if (!id.startsWith("VL") || id in ownedMutable.value || state.profile == null) return
    if (state.playlists.none { (it.browseId ?: it.id) == id }) return
    viewModelScope.launch {
      runCatching { app.experience.ownsPlaylist(id) }.getOrNull()?.let { owned -> ownedMutable.update { it + (id to owned) } }
    }
  }

  /** Makes an empty playlist called [title]; [onMade] gets it to open. */
  fun newPlaylist(title: String, onMade: (CatalogCard) -> Unit) {
    val name = title.trim().ifEmpty { return }
    viewModelScope.launch {
      try {
        val card = app.experience.createPlaylist(name, null)
        ownedMutable.update { it + ((card.browseId ?: card.id) to true) }
        putCollection(Collection(card.browseId ?: card.id))
        onMade(card)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("Couldn't make “$name”")
      }
    }
  }

  /** Your playlist [id] with what editing it needs; null (and a notice) when that can't be had. */
  suspend fun playlistEditor(id: String): com.sh1vvy.daylight.core.EditablePlaylist? =
    try {
      app.experience.editablePlaylist(id).also { if (it == null) app.notify("Only playlists you made can be edited") }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      app.notify("Couldn't open the playlist for editing")
      null
    }

  /** Saves an edit: the page shows [after] at once and goes back if YouTube refuses. */
  fun savePlaylist(
    card: CatalogCard,
    before: com.sh1vvy.daylight.core.EditablePlaylist,
    title: String,
    after: List<com.sh1vvy.daylight.core.CollectionItem>,
  ) {
    val id = card.browseId ?: card.id
    val shown = collectionsMutable.value[id]
    putCollection(Collection(id, after.map { it.track }))
    viewModelScope.launch {
      try {
        app.experience.savePlaylist(card, before, title, after)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        shown?.let(::putCollection)
        app.notify("Couldn't save “${card.title}”")
      }
    }
  }

  /** A song on its way out of a playlist: shown as "Removed · Undo" until it's sent. */
  data class Removal(val collection: String, val key: String, val occurrence: Int)

  private val removalsMutable = MutableStateFlow<Set<Removal>>(emptySet())
  val removals = removalsMutable.asStateFlow()
  private val removalJobs = HashMap<Removal, Job>()

  /**
   * Takes the [occurrence]th copy of [track] out of [card] after a few seconds, so it can be undone;
   * on Liked songs that's an unlike. It's sent even if the page is left meanwhile.
   */
  fun removeFromCollection(card: CatalogCard, track: Track, occurrence: Int) {
    val id = card.browseId ?: card.id
    val removal = Removal(id, track.key, occurrence)
    if (removal in removalsMutable.value) return
    removalsMutable.update { it + removal }
    removalJobs[removal] =
      viewModelScope.launch {
        delay(4_000)
        try {
          if (card.id == LIKED_ID) like(track)
          else if (card.id == DOWNLOADS_ID) removeDownload(track)
          else {
            app.experience.removeFromPlaylist(card, track, occurrence)
            collectionsMutable.value[id]?.let { shown ->
              var seen = -1
              val at = shown.tracks.indexOfFirst { it.key == track.key && ++seen == occurrence }
              if (at >= 0) putCollection(shown.copy(tracks = shown.tracks.filterIndexed { i, _ -> i != at }))
            }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          app.notify("Couldn't remove “${track.title}”")
        } finally {
          removalJobs.remove(removal)
          removalsMutable.update { it - removal }
        }
      }
  }

  fun undoRemoval(removal: Removal) {
    removalJobs.remove(removal)?.cancel()
    removalsMutable.update { it - removal }
  }

  /** A playlist's suggested songs as shown: the batch and the next batch's token. */
  data class Suggested(val id: String, val tracks: List<Track> = emptyList(), val refresh: String? = null, val loading: Boolean = false)

  private val suggestedMutable = MutableStateFlow<Map<String, Suggested>>(emptyMap())
  val suggested = suggestedMutable.asStateFlow()
  private val suggestJobs = HashMap<String, Job>()

  /** Loads suggestions for your playlist [card] once its songs are known; [next] fetches a new batch. */
  fun suggestFor(card: CatalogCard, songs: List<Track>, next: Boolean = false) {
    val id = card.browseId ?: card.id
    val shown = suggestedMutable.value[id]
    if (!next && shown != null) return
    if (suggestJobs[id]?.isActive == true) return
    suggestedMutable.update { it + (id to (shown ?: Suggested(id)).copy(loading = true)) }
    suggestJobs[id] =
      viewModelScope.launch {
        val found = runCatching { app.experience.playlistSuggestions(id, songs, if (next) shown?.refresh else null) }.getOrNull()
        suggestedMutable.update {
          it + (id to if (found == null) (shown ?: Suggested(id)).copy(loading = false) else Suggested(id, found.tracks, found.refresh))
        }
      }
  }

  /**
   * Adds [track] to your playlist [card] from its suggestions or a search: it joins the songs at
   * once and leaves the suggestions; both go back, with a notice, if YouTube refuses.
   */
  fun addToShownPlaylist(card: CatalogCard, track: Track) {
    val id = card.browseId ?: card.id
    val before = collectionsMutable.value[id]
    before?.let { putCollection(it.copy(tracks = it.tracks + track)) }
    val suggestedBefore = suggestedMutable.value[id]
    suggestedBefore?.let { s -> suggestedMutable.update { it + (id to s.copy(tracks = s.tracks.filterNot { t -> t.key == track.key })) } }
    viewModelScope.launch {
      try {
        app.experience.addToPlaylist(card, track)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        before?.let { b -> collectionsMutable.value[id]?.let { now -> putCollection(now.copy(tracks = now.tracks.filterIndexed { i, t -> i < b.tracks.size || t.key != track.key })) } }
        suggestedBefore?.let { s -> suggestedMutable.update { it + (id to s) } }
        app.notify("Couldn't add “${track.title}”")
      }
    }
  }

  /**
   * An import under way, shown on its new playlist's page: how many songs there are, how many have
   * been looked for and found, whether they're being saved, and whether the service shared only
   * part of the list ([partOf]: its full length, or null).
   */
  data class ImportProgress(
    val service: com.sh1vvy.daylight.core.ImportService,
    val total: Int,
    val looked: Int = 0,
    val found: Int = 0,
    val saving: Boolean = false,
    val partOf: Int? = null,
    val upTo100: Boolean = false,
  )

  private val importsMutable = MutableStateFlow<Map<String, ImportProgress>>(emptyMap())
  val imports = importsMutable.asStateFlow()
  val importLeftovers = app.importLeftovers.leftovers

  fun leftoversOf(all: Map<String, List<com.sh1vvy.daylight.core.ImportedTrack>>, card: CatalogCard) = app.importLeftovers.of(all, card.browseId ?: card.id)

  fun dropLeftover(card: CatalogCard, track: com.sh1vvy.daylight.core.ImportedTrack) {
    viewModelScope.launch { runCatching { app.importLeftovers.drop(card.browseId ?: card.id, track) } }
  }

  fun clearLeftovers(card: CatalogCard) {
    viewModelScope.launch { runCatching { app.importLeftovers.set(card.browseId ?: card.id, emptyList()) } }
  }

  /**
   * Imports the Spotify or Apple Music playlist linked in [text]: reads it, makes your playlist of
   * the same name (with its cover, on this phone) and opens it with [onMade], then finds each song
   * here, the page filling in as they're found, and saves them in one go. Songs with no match are
   * kept to be listed on the page. Carries on if the page is left.
   */
  fun importPlaylist(text: String, onMade: (CatalogCard) -> Unit) {
    val link = com.sh1vvy.daylight.core.ImportLinks.find(text) ?: return app.notify("That isn't a Spotify or Apple Music playlist link")
    // Your own Spotify playlists come in full through the Spotify connection; anything else (or
    // not connected) from its public page.
    importFrom(onMade) {
      (if (link.service == com.sh1vvy.daylight.core.ImportService.SPOTIFY && !link.short) app.spotify.playlist(link.id) else null)
        ?: app.experience.readImport(link)
    }
  }

  /** One of your Spotify playlists, chosen from the list, in full. */
  fun importSpotify(playlist: com.sh1vvy.daylight.youtube.SpotifyPlaylist, onMade: (CatalogCard) -> Unit) =
    importFrom(onMade) {
      app.spotify.playlist(playlist.id)
        ?: app.experience.readImport(com.sh1vvy.daylight.core.ImportLink(com.sh1vvy.daylight.core.ImportService.SPOTIFY, playlist.id, "https://open.spotify.com/playlist/${playlist.id}"))
    }

  val spotifyPlaylists = app.spotify.playlists

  private fun importFrom(onMade: (CatalogCard) -> Unit, read: suspend () -> com.sh1vvy.daylight.core.ImportedPlaylist) {
    viewModelScope.launch {
      val source =
        try {
          read()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          app.notify(error.message?.takeIf { it.startsWith("That") } ?: "Couldn't read that playlist")
          return@launch
        }
      if (source.tracks.isEmpty()) return@launch app.notify("“${source.name}” has no songs to bring in")
      val card =
        try {
          app.experience.createPlaylist(source.name, null)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          return@launch app.notify("Couldn't make “${source.name}”")
        }
      val id = card.browseId ?: card.id
      ownedMutable.update { it + (id to true) }
      importsMutable.update {
        it + (id to ImportProgress(source.service, source.tracks.size, partOf = source.total.takeIf { t -> t > source.tracks.size }, upTo100 = source.capped))
      }
      putCollection(Collection(id))
      source.artwork?.let { art -> launch { runCatching { app.playlistCovers.setFrom(id, art) } } }
      onMade(card)
      // Four songs looked for at a time; the page shows what's found in the playlist's own order.
      val found = arrayOfNulls<Track>(source.tracks.size)
      val lane = kotlinx.coroutines.sync.Semaphore(4)
      coroutineScope {
        source.tracks.forEachIndexed { i, song ->
          launch {
            lane.withPermit {
              found[i] = runCatching { app.experience.matchImported(song, i) }.getOrNull()
              importsMutable.update { all -> all[id]?.let { p -> all + (id to p.copy(looked = p.looked + 1, found = p.found + if (found[i] != null) 1 else 0)) } ?: all }
              putCollection(Collection(id, found.filterNotNull().distinctBy(Track::key)))
            }
          }
        }
      }
      val tracks = found.filterNotNull().distinctBy(Track::key)
      val missing = source.tracks.filterIndexed { i, _ -> found[i] == null }
      importsMutable.update { all -> all[id]?.let { p -> all + (id to p.copy(saving = true)) } ?: all }
      try {
        app.experience.addAllToPlaylist(card, tracks)
        runCatching { app.importLeftovers.set(id, missing) }
        importsMutable.update { it - id }
        app.notify(if (missing.isEmpty()) "All ${tracks.size} songs are in “${source.name}”" else "${tracks.size} of ${source.tracks.size} songs found")
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        importsMutable.update { it - id }
        app.notify("Couldn't save the songs to “${source.name}”")
      }
    }
  }

  /**
   * A page to open from outside the app (a playlist link shared to Daylight), held until the shell
   * is there to show it, so a share that launched the app isn't lost behind the launch.
   */
  val openRequest = MutableStateFlow<CatalogCard?>(null)

  /** A Spotify or Apple Music playlist link shared to Daylight: imported, its page opened when made. */
  fun importShared(text: String) = importPlaylist(text) { openRequest.value = it }

  /**
   * A Daylight link opened from outside the app (streamdaylight.tech/s/… or /p/…): a song plays
   * and the player opens on it; a shared playlist opens as its page.
   */
  internal fun openShared(link: com.sh1vvy.daylight.next.data.SharedLink) {
    viewModelScope.launch {
      when (link) {
        is com.sh1vvy.daylight.next.data.SharedLink.Song -> {
          val track =
            runCatching { app.provider.sharedTrack(link.id) }.getOrNull()
              ?: return@launch app.notify("Couldn’t find that song")
          play(listOf(track), 0)
          playerRequest.value = true
        }
        is com.sh1vvy.daylight.next.data.SharedLink.Playlist -> {
          val shared = app.shares.playlist(link.id, app.provider.id) ?: return@launch app.notify("That playlist isn’t shared anymore")
          val id = com.sh1vvy.daylight.next.data.Shares.PLAYLIST_PREFIX + shared.id
          putCollection(Collection(id, shared.tracks))
          openRequest.value = sharedCard(shared)
        }
      }
    }
  }

  private fun sharedCard(shared: com.sh1vvy.daylight.next.data.SharedPlaylist): CatalogCard {
    val id = com.sh1vvy.daylight.next.data.Shares.PLAYLIST_PREFIX + shared.id
    val songs = "${shared.tracks.size} song${if (shared.tracks.size == 1) "" else "s"}"
    return CatalogCard(id, shared.title, if (shared.by.isBlank()) songs else "${shared.by} · $songs", shared.artwork ?: shared.tracks.firstOrNull()?.artwork, browseId = id)
  }

  // A shared playlist's page: its snapshot from Daylight's server, not a YouTube collection.
  private fun openSharedCollection(id: String, force: Boolean) {
    val have = collectionsMutable.value[id]
    if (!force && have != null && have.tracks.isNotEmpty()) return
    if (collectionJobs[id]?.isActive == true) return
    putCollection(Collection(id, have?.tracks.orEmpty(), loading = true))
    collectionJobs[id] =
      viewModelScope.launch {
        val shared = app.shares.playlist(id.removePrefix(com.sh1vvy.daylight.next.data.Shares.PLAYLIST_PREFIX), app.provider.id)
        putCollection(Collection(id, shared?.tracks ?: have?.tracks.orEmpty(), failed = shared == null))
      }
  }

  /**
   * Daylight's link to playlist [card] holding [tracks] as they are now; a playlist shared to you
   * keeps the link it came with. Null (and said) when the server couldn't be reached.
   */
  suspend fun playlistLink(card: CatalogCard, tracks: List<Track>): String? {
    val id = card.browseId ?: card.id
    val prefix = com.sh1vvy.daylight.next.data.Shares.PLAYLIST_PREFIX
    if (id.startsWith(prefix)) return com.sh1vvy.daylight.next.data.Shares.playlistLink(id.removePrefix(prefix))
    if (tracks.isEmpty()) return null
    val by = app.experience.state.value.profile?.name.orEmpty()
    return app.shares.sharePlaylist(id, card.title, by, card.artwork, tracks).also { if (it == null) app.notify("Couldn’t make a link. Check your connection.") }
  }

  /** Catalogue songs for an in-playlist search; empty on failure. */
  suspend fun findSongs(query: String): List<Track> =
    runCatching { app.experience.findSongs(query) }.getOrDefault(emptyList())

  /** Deletes your playlist [card]; [onGone] runs once YouTube has. */
  fun deletePlaylist(card: CatalogCard, onGone: () -> Unit) {
    viewModelScope.launch {
      try {
        app.experience.deletePlaylist(card)
        collectionsMutable.update { it - (card.browseId ?: card.id) }
        launch { runCatching { app.shares.stopSharing(card.browseId ?: card.id) } }
        onGone()
        app.notify("Deleted “${card.title}”")
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("Couldn't delete “${card.title}”")
      }
    }
  }

  /** Makes a playlist of yours called [title] holding [tracks], in order; [onDone] says if it worked. */
  fun saveLetterPlaylist(title: String, tracks: List<Track>, onDone: (Boolean) -> Unit) {
    viewModelScope.launch {
      val ok =
        try {
          val card = app.experience.createPlaylist(title.trim(), tracks.firstOrNull())
          tracks.drop(1).forEach { app.experience.addToPlaylist(card, it) }
          ownedMutable.update { it + ((card.browseId ?: card.id) to true) }
          app.notify("Added “${title.trim()}” to your Library")
          true
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          app.notify("Couldn't add “${title.trim()}”")
          false
        }
      onDone(ok)
    }
  }

  /** Makes a playlist called [title] with [track] in it, and says so either way. */
  fun createPlaylist(title: String, track: Track) {
    if (track.elsewhere) return withRecording(track) { createPlaylist(title, it) }
    viewModelScope.launch {
      try {
        app.experience.createPlaylist(title.trim(), track)
        app.notify("Added to ${title.trim()}")
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("Couldn't make “${title.trim()}”")
      }
    }
  }

  /** Adds [track] to one of your playlists and says so either way. */
  fun addToPlaylist(playlist: CatalogCard, track: Track) {
    if (track.elsewhere) return withRecording(track) { addToPlaylist(playlist, it) }
    viewModelScope.launch {
      try {
        app.experience.addToPlaylist(playlist, track)
        app.notify("Added to ${playlist.title}")
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("Couldn't add to ${playlist.title}")
      }
    }
  }

  /** The song before this one, even past its first 3 s (a swipe back shows that song's cover). */
  fun previousTrack() {
    controller?.seekToPreviousMediaItem()
  }

  fun jump(index: Int) {
    controller?.run {
      if (index in 0 until mediaItemCount) {
        seekTo(index, 0)
        if (playbackState == Player.STATE_IDLE) prepare()
        play()
      }
    }
  }

  fun seek(ms: Long) {
    controller?.seekTo(ms.coerceAtLeast(0))
  }

  fun remove(index: Int) {
    controller?.run { if (index in 0 until mediaItemCount) removeMediaItem(index) }
  }

  fun move(from: Int, to: Int) {
    controller?.run {
      if (from in 0 until mediaItemCount && to in 0 until mediaItemCount) moveMediaItem(from, to)
    }
  }

  /** Clears what's up next (what you added and the rest of the list); the song playing plays on. */
  fun clear() {
    controller?.run {
      val start = currentMediaItemIndex + 1
      val upcoming = (start until mediaItemCount).map { it to getMediaItemAt(it).lane() }
      val keep = clearedUpcoming(upcoming) { it.second }.mapTo(HashSet()) { it.first }
      // Removed a run at a time from the end, so the indices ahead stay valid.
      var end = mediaItemCount
      while (end > start) {
        if (end - 1 in keep) { end--; continue }
        var from = end
        while (from > start && from - 1 !in keep) from--
        removeMediaItems(from, end)
        end = from
      }
    }
  }

  /** In order of trust; word-timed answers beat line-timed ones from any source. */
  private val lyricsChain get() = app.lyrics

  suspend fun lyrics(track: Track, durationMs: Long): LyricsLookup =
    lyricsChain.find(
      LyricsQuery(
        track.key,
        track.sourceId,
        track.title,
        track.artist,
        track.albumTitle,
        durationMs.takeIf { it > 0 } ?: track.durationMs,
      )
    )

  /** Apple Music's motion cover for the song's album, when it has one. */
  suspend fun motionArtwork(track: Track): String? = app.experience.motionArtwork(track)

  /** Keeps cached lyrics only for songs near the queue position. */
  fun retainLyrics(keys: Set<String>) = lyricsChain.retain(keys)

  init {
    // Lyrics follow playback, not the player screen: the playing song's lyrics are fetched as it
    // starts and the next song's right after, so opening the player or skipping lands on ready
    // lyrics. Only the queue window around the current song stays cached.
    viewModelScope.launch {
      playback
        .map { p -> p.entries.drop((p.index - 1).coerceAtLeast(0)).take(4).map { it.track } to p.current?.track }
        .distinctUntilChanged()
        .collectLatest { (window, current) ->
          current ?: return@collectLatest
          lyricsChain.retain(window.map(Track::key).toSet())
          val next = window.dropWhile { it.key != current.key }.drop(1).firstOrNull()
          // Motion covers are found the same way, alongside, so the player has its answer before
          // it opens. Both are dropped if the song changes again.
          coroutineScope {
          launch {
            for (track in listOfNotNull(current, next)) {
              try {
                motionArtwork(track)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                /* Looked up again when the player asks. */
              }
            }
          }
          for (track in listOfNotNull(current, next)) {
            if (track.durationMs <= 0) continue
            try {
              lyrics(track, track.durationMs)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              /* The player asks again when it opens. */
            }
          }
          }
        }
    }
  }

  /** The quality tier and the add-ons lossless comes from. */
  val sound: StateFlow<com.sh1vvy.daylight.next.playback.SoundState>
    get() = app.sound.state

  fun setSoundTier(tier: com.sh1vvy.daylight.next.playback.SoundTier) = app.sound.setTier(tier)

  /** Adds the add-on at [address]; returns what went wrong, in words, or null. */
  suspend fun installAddon(address: String): String? = app.sound.install(address)

  fun removeAddon(id: String) = app.sound.remove(id)

  /** Songs kept on the phone, by track key, newest first. */
  val downloads: StateFlow<Map<String, com.sh1vvy.daylight.next.playback.SongDownload>> =
    flow { emitAll(app.downloadsReady.await().songs) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

  /** Keeps [tracks] on the phone, at the best quality YouTube gives each. */
  fun download(tracks: List<Track>) {
    val wanted = tracks.filter { !it.elsewhere && it.isPlayableMusic }
    if (wanted.isEmpty()) return app.notify("These songs can't be downloaded yet.")
    viewModelScope.launch(Dispatchers.IO) { app.downloadsReady.await().add(wanted) }
  }

  fun removeDownload(track: Track) {
    viewModelScope.launch(Dispatchers.IO) { app.downloadsReady.await().remove(track) }
  }

  /** What the downloads take up on the phone, in bytes. */
  suspend fun downloadedBytes(): Long = withContext(Dispatchers.IO) { app.downloadsReady.await().bytes }

  /** Whether the phone is online. Offline, Home and Library keep to [onPhone]. */
  val online: StateFlow<Boolean>
    get() = app.connection.online

  /**
   * A song that plays with no network. [downloaded]: kept for good; otherwise it was buffered whole
   * as it played, and goes when the buffer needs the room.
   */
  data class PhoneSong(val track: Track, val downloaded: Boolean)

  /** Every song on the phone: downloads newest first, then songs buffered whole, last played first. */
  val onPhone: StateFlow<List<PhoneSong>> =
    combine(downloads, app.audioBuffer.songs) { kept, buffered ->
        val done = kept.values.filter { it.state == SongDownload.State.DONE }
        val keys = done.mapTo(HashSet()) { it.track.key }
        done.map { PhoneSong(it.track, true) } + buffered.values.filter { it.track.key !in keys }.map { PhoneSong(it.track, false) }
      }
      .flowOn(Dispatchers.Default)
      .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  /** The streaming buffer's ceiling in MB, and what it holds now in bytes. */
  val bufferLimitMb: StateFlow<Int>
    get() = app.audioBuffer.limitMb
  val bufferUsed: StateFlow<Long>
    get() = app.audioBuffer.used

  fun setBufferLimit(mb: Int) = app.audioBuffer.setLimit(mb)

  fun like(track: Track) {
    if (track.elsewhere) return withRecording(track, ::like)
    viewModelScope.launch {
      try {
        app.experience.toggleLike(track)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("This like could not be saved. Check available storage.")
      }
    }
  }

  fun setTheme(value: String) {
    viewModelScope.launch {
      try {
        app.library.setTheme(value)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("The theme could not be saved. Check available storage.")
      }
    }
  }

  /** Set when a widget asks for the player; the scene opens it once something is current, then clears it. */
  val playerRequest = MutableStateFlow(false)

  fun checkpoint() {
    controller?.sendCustomCommand(
      SessionCommand(ListeningService.CHECKPOINT, android.os.Bundle.EMPTY),
      android.os.Bundle.EMPTY,
    )
  }

  override fun onCleared() {
    controller?.removeListener(listener)
    MediaController.releaseFuture(future)
    super.onCleared()
  }
}

private const val STAGE_TASTE_KEY = "stage-taste-v1"
private const val GENRES_DAY_KEY = "genres-fetched-day"
private const val HOME_ARRANGED_KEY = "home-arranged"
private const val HOME_AI_KEY = "home-ai"
/** How long after a failed try Home is arranged again. */
private const val ARRANGE_AGAIN_MS = 10 * 60_000L

/** "kind:shown:played;…" */
private fun encodeTaste(taste: Map<String, Taken>) = taste.entries.joinToString(";") { (k, t) -> "$k:${t.shown}:${t.played}" }

private fun decodeTaste(raw: String?): Map<String, Taken> =
  raw.orEmpty().split(';').mapNotNull { part ->
    val f = part.split(':')
    if (f.size != 3) null else f[1].toDoubleOrNull()?.let { s -> f[2].toDoubleOrNull()?.let { p -> f[0] to Taken(s, p) } }
  }.toMap()
private const val AUTOPLAY_KEY = "autoplay"
private const val START_ON_DISCOVER = "discover"
private const val QUEUE_SOURCE_KEY = "queue-source"

internal fun CatalogCard.queueSource() =
  DaylightModel.QueueSource(title, artwork, if (isAlbum(this)) "album" else kind)

private fun encodeQueueSource(source: DaylightModel.QueueSource) =
  org.json.JSONObject().put("title", source.title).put("artwork", source.artwork).put("kind", source.kind).toString()

private fun decodeQueueSource(json: String): DaylightModel.QueueSource? =
  runCatching {
    val o = org.json.JSONObject(json)
    DaylightModel.QueueSource(o.getString("title"), o.optString("artwork").takeIf { it.isNotEmpty() }, o.getString("kind"))
  }.getOrNull()
private const val RECENT_SEARCHES_KEY = "recent-searches-v1"

/**
 * The selected audio track's codec and bitrate (or sample rate when the container doesn't say),
 * read from the engine, so the label only ever states what's really playing.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun audioQuality(tracks: Tracks, streamBitrate: Int = 0): String? {
  val format =
    tracks.groups
      .filter { it.type == C.TRACK_TYPE_AUDIO }
      .firstNotNullOfOrNull { group -> (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat) }
      ?: return null
  val bitrate = listOf(format.averageBitrate, format.bitrate, streamBitrate).firstOrNull { it > 0 } ?: 0
  val depth =
    when (format.pcmEncoding) {
      C.ENCODING_PCM_16BIT -> 16
      C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
      C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
      else -> 0
    }
  return qualityLabel(format.sampleMimeType, bitrate, format.sampleRate, depth)
}

internal fun qualityLabel(mime: String?, bitrate: Int, sampleRate: Int, bitDepth: Int = 0): String? =
  when (mime) {
    // Lossless is told by its tier, depth and rate; a bitrate says little there.
    MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC -> com.sh1vvy.daylight.core.AudioQuality.lossless(bitDepth, sampleRate)
    MimeTypes.AUDIO_OPUS -> com.sh1vvy.daylight.core.AudioQuality.lossy("Opus", bitrate, sampleRate)
    MimeTypes.AUDIO_AAC -> com.sh1vvy.daylight.core.AudioQuality.lossy("AAC", bitrate, sampleRate)
    MimeTypes.AUDIO_VORBIS -> com.sh1vvy.daylight.core.AudioQuality.lossy("Vorbis", bitrate, sampleRate)
    MimeTypes.AUDIO_MPEG -> com.sh1vvy.daylight.core.AudioQuality.lossy("MP3", bitrate, sampleRate)
    MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> com.sh1vvy.daylight.core.AudioQuality.lossy("Dolby Digital Plus", bitrate, sampleRate)
    else -> null
  }
