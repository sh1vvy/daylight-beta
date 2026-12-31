// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.data.musicGuard
import com.sh1vvy.daylight.next.data.regionSongs
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.core.automix.sung
import com.sh1vvy.daylight.next.playback.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ListeningService : MediaSessionService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  /** The opening of the next song kept ready: about 25 s at the stream's ~160 kbps. */
  private val WARM_BYTES = 512L * 1024
  /** The phone's own player. */
  private lateinit var local: ExoPlayer
  // Daylight FM's host speaks over song endings on the phone's own output.
  private lateinit var voiceLane: VoiceLane
  // Crossfade and Automix: songs overlap at the change, on the phone's own output.
  private lateinit var crossfader: Crossfader
  private lateinit var automix: Automix
  private var automixSink: AutomixSink? = null
  private val sessionCommands =
    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
      .add(SessionCommand(CHECKPOINT, Bundle.EMPTY))
      .add(SessionCommand(RADIO, Bundle.EMPTY))
      .add(SessionCommand(TUNE, Bundle.EMPTY))
      .add(SessionCommand(SLEEP, Bundle.EMPTY))
      .add(SessionCommand(SAY, Bundle.EMPTY))
      .add(SessionCommand(TAIL, Bundle.EMPTY))
      .add(SessionCommand(DISLIKE, Bundle.EMPTY))
      .add(SessionCommand(LIKE, Bundle.EMPTY))
      .add(SessionCommand(CROSSFADE, Bundle.EMPTY))
      .add(SessionCommand(AUTOMIX, Bundle.EMPTY))
      .add(SessionCommand(SHUFFLE, Bundle.EMPTY))
      .build()
  // Daylight FM's dislikes: never played on the radio again. And the song a dislike moved on to
  // (disliking that one too is "two in a row": the station rewrites what's coming).
  private val disliked = HashSet<String>()
  private var afterDislike: String? = null
  // When the music was last paused (elapsedRealtime), 0 while playing.
  private var pausedAt = 0L
  // A station brought back from before the service stopped: the next play joins it where it is now.
  private var rejoinLive = false
  // When the song playing began, as the station's clock counts it (epoch ms, its position taken off).
  private var airedAt = 0L
  // The host's next link being written and voiced; songs since the last link, how many to wait for
  // a plain turn (from the host's range, picked after each link), the part of the day it last spoke
  // in; songs since the host last said anything (a link or an ident) and how many before an ident.
  private var hostJob: Job? = null
  private var hostSongs = 0
  private var hostEvery = 2
  // Changes since the host last said anything (a link, a filler, an ID), and the filler said last.
  private var hostSilent = 0
  private var lastFiller: String? = null
  // The gaps to the next links, picked ahead so their links can be written in the same call.
  private val everyAhead = ArrayDeque<Int>()
  // Links written ahead for changes to come, by "<from key>><to key>" (see [writeLinks]).
  private val linksAhead = LinkedHashMap<String, Written>()
  // When the news was last read, and whether the top of the hour just went by (the news follows it).
  private var lastNewsAt = 0L
  private var newsAfterHour = false
  // When the weather/time was last passed to the host, so it's only mentioned every ~45 minutes or when the day turns.
  private var lastWeatherAt = 0L
  // The top of the hour the station last gave its ID for.
  private var lastHourMark: Long? = null
  private var hostPart: DayPart? = null
  private var hostStarting = false
  @Volatile private var greetingMediaId: String? = null
  // Songs played since the last full host link so the host can back-announce a two-fer or three-in-a-row set.
  private val setHistory = ArrayList<Track>()
  // What the last link carried beyond the back-announce, and songs' Last.fm backgrounds (null: none).
  private var lastExtra = "plain"
  private val stories = HashMap<String, String?>()
  /** Whichever player is playing: the phone's, or a Cast device's while casting. */
  private lateinit var engine: Player
  private var castItems: com.sh1vvy.daylight.next.playback.CastItems? = null
  private lateinit var session: MediaSession
  private val musicSources = MusicSourceRegistry()
  private var applyingRestoration = false
  private var applyingInternalQueueChange = false
  private var queueGeneration = 0L
  private var pendingRestoration: ListeningSession? = null
  private var expectedResumption: Pair<Long, List<String>>? = null
  private val restorationLock = Mutex()
  private var restored = false
  private var timelineTouched = false
  private var radioEnabled = false
  // Shuffle belongs to the queue, so it lives here with it and outlives the app's screens. Songs
  // are mixed in the queue itself (it always shows what really plays next); [unshuffled] is the
  // queue's order from when shuffle went on, to put it back. Saved, so a restart keeps both.
  private var unshuffled: List<String>? = null
  // A "Shuffle" that arrived before its list did: the entry that list starts with.
  private var shuffleFor: String? = null
  // A song that failed and was asked for again, and how many have been skipped since music last played.
  private var failedEntry: String? = null
  private var skippedInARow = 0
  private var mixEnabled = false
  // Daylight FM: the station playing, if any. It seeds the radio from its segment instead of the
  // current song; [stationPlayed] keeps a song from coming round twice in one sitting.
  private var stationId: String? = null
  private val stationPlayed = HashSet<String>()
  // What the station has played since you tuned in; null off air.
  private var airLog: com.sh1vvy.daylight.next.playback.AirLog? = null
  private var radioJob: Job? = null
  private var sleepJob: Job? = null
  // What the app is told about playback beyond the player itself (quality, the sleep timer).
  private val extras = Bundle()
  private var radioGeneration = 0
  private var heardEntry: String? = null
  // The listen being measured: its logged row (once written), the time heard before the current
  // stretch, and when that stretch began (elapsedRealtime; -1 while not playing).
  private var heardPlay: Deferred<Long?>? = null
  private var heardMs = 0L
  // The listen as Last.fm sees it: what, when it began, and whether it has been scrobbled.
  private var heardTrack: com.sh1vvy.daylight.core.Track? = null
  private var heardStartedAt = 0L
  private var heardScrobbled = false
  // Whether this listen has gone into the account's YouTube Music history yet.
  private var heardReported = false
  private var heardDuration = 0L
  private var heardSince = -1L
  private var heardTick: Job? = null
  private var radioRetryAfter = 0L
  private val restoration = CompletableDeferred<Unit>()
  // While in a Jam, the room decides what plays; see JamFollower.
  private var jamFollower: com.sh1vvy.daylight.next.jam.JamFollower? = null
  private val app
    get() = application as DaylightApp

  override fun onCreate() {
    super.onCreate()
    com.sh1vvy.daylight.next.widget.Widgets.serviceAlive = true
    val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(12_000).setReadTimeoutMs(20_000)
    // The quality label follows the stream a song's buffer really holds (Premium or free).
    bufferStreams =
      com.sh1vvy.daylight.next.playback.BufferStreams({ app.audioBuffer.get() }, app.audioBuffer::noteStream) { track ->
        scope.launch { if (engine.currentMediaItem?.queueEntry()?.track?.key == track.key) shareQuality() }
      }
    val upstream =
      DataSource.Factory {
        ProviderDataSource(
          DefaultDataSource(this, http.createDataSource()),
          app.provider,
          musicSources,
          bufferStreams,
        )
      }
    warmSource = CacheDataSource.Factory().setUpstreamDataSourceFactory(upstream)
    // Media3 creates its data source off the UI thread. The process owns one
    // buffer cache, initialized there on first playback, not on screen open.
    val cached =
      DataSource.Factory {
        MusicSourceGuard(
          // A downloaded song is read from the phone; the rest stream through the buffer.
          OfflineFirstDataSource(
            { app.downloads },
            // A song with a checked lossless copy streams it from its add-on; the rest from YouTube.
            LosslessRouter(
              app.sound,
              musicSources,
              DefaultHttpDataSource.Factory().setConnectTimeoutMs(12_000).setReadTimeoutMs(20_000).createDataSource(),
              CacheDataSource.Factory()
                .setCache(app.audioBuffer.get())
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource(),
              offline = { !app.connection.online.value },
            ),
          ),
          musicSources,
        )
      }
    // The audio output can be moved to an AirPlay receiver; see AirPlaySink.
    val sink = arrayOfNulls<AirPlaySink>(1)
    val renderers =
      object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
        // Opus is decoded in-process by libopus (:decoder-opus); everything else by the platform.
        init {
          setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER)
        }

        // The equalizer sits inside the phone's sink, ahead of the output.
        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
          equalizedSink(context, app.equalizer.live, enableFloatOutput, enableAudioTrackPlaybackParams)
            // Automix plays its rendered changes inside the phone's own output, after the equalizer
            // and beneath AirPlay's switch.
            .let { AutomixSink(it).also { s -> automixSink = s } }
            .let { AirPlaySink(it, app.equalizer.live).also { s -> sink[0] = s } }
      }
    local =
      ExoPlayer.Builder(this, renderers)
        // Wakes the playback thread only when the audio needs feeding, instead of every 10 ms.
        .experimentalSetDynamicSchedulingEnabled(true)
        .setMediaSourceFactory(
          DefaultMediaSourceFactory(cached)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
        )
        .build()
    local.setAudioAttributes(
      AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build(),
      true,
    )
    local.setHandleAudioBecomingNoisy(true)
    // Streaming with the screen off: keeps the CPU and Wi-Fi awake while (and only while) music
    // plays, so a long listen never stalls when the phone dozes.
    local.setWakeMode(C.WAKE_MODE_NETWORK)
    // An end-of-song sleep timer has done its job once the song's end has paused playback.
    local.addListener(
      object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
          if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && local.pauseAtEndOfMediaItems) sleep(0)
        }
      }
    )
    sink[0]?.let { AirPlay.bind(this, local, it) }
    voiceLane =
      VoiceLane(this, local, scope, blend = { crossfader.overlapNow() }, mixing = { crossfader.fading }) { speaking ->
        if (speaking == extras.containsKey(HOST_SPEAKING)) return@VoiceLane
        if (speaking) extras.putBoolean(HOST_SPEAKING, true) else extras.remove(HOST_SPEAKING)
        session.setSessionExtras(Bundle(extras))
      }
    automix =
      Automix(
        AutomixListener(cached, java.io.File(cacheDir, "automix")).also {
          if (BuildConfig.DEBUG) AutomixListener.journal = java.io.File(cacheDir, "automix.log")
        },
        scope,
        keyOf = { it.localConfiguration?.customCacheKey },
        durationOf = { runCatching { it.queueEntry().track.durationMs }.getOrNull()?.takeIf { it > 0 } },
        vocalsOf = { item ->
          val track = item.queueEntry().track
          (app.lyrics.find(LyricsQuery(track.key, track.sourceId, track.title, track.artist, track.albumTitle, track.durationMs)) as? LyricsLookup.Found)
            ?.lyrics?.sung()
        },
      )
    crossfader =
      Crossfader(
        this,
        DefaultMediaSourceFactory(cached),
        app.equalizer.live,
        local,
        scope,
        albumOf = { runCatching { it.queueEntry().track.albumId }.getOrNull() },
        ceiling = { voiceLane.musicCeiling },
        // On air the songs always blend, as radio segues do, with crossfade off too.
        least = { if (stationId != null) STATION_BLEND_SECONDS else 0 },
        // A shared station blends exactly as its log does, so every phone stays in step.
        exact = { if (currentStation()?.shared == true) (DaylightFm.SHARED_OVERLAP_MS / 1_000).toInt() else null },
        automix = automix,
        sink = automixSink,
        // The player draws the coming Automix change on its timeline.
        onWindow = { mediaId, window ->
          if (window == null) {
            extras.remove(AUTOMIX_FOR)
            extras.remove(AUTOMIX_FROM)
            extras.remove(AUTOMIX_TO)
          } else {
            extras.putString(AUTOMIX_FOR, mediaId)
            extras.putLong(AUTOMIX_FROM, window.first)
            extras.putLong(AUTOMIX_TO, window.last)
          }
          if (::session.isInitialized) session.setSessionExtras(Bundle(extras))
        },
        // Casting, AirPlay and Jams keep clean changes, and so does a link that talks after the song's end.
        allowed = {
          engine.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL &&
            AirPlay.state.value == AirPlayState.Off &&
            jamFollower?.active != true &&
            sleepJob == null &&
            voiceLane.allowsBlend
        },
      )
    automixSink?.onEvent = { AutomixListener.log(it) }
    crossfader.start()
    // Chromecast: Media3's Cast player wraps the phone's player and moves the queue to a Cast
    // device and back when one is chosen in the output switcher. Without Google Play services it
    // simply isn't there, and the phone's player is used directly.
    engine =
      runCatching {
          com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
          val items = com.sh1vvy.daylight.next.playback.CastItems(app.provider, scope)
          castItems = items
          androidx.mediarouter.media.MediaRouter.getInstance(this)
            .setRouterParams(androidx.mediarouter.media.MediaRouterParams.Builder().setOutputSwitcherEnabled(true).setTransferToLocalEnabled(true).build())
          androidx.media3.cast.CastPlayer.Builder(this)
            .setLocalPlayer(local)
            .setRemotePlayer(androidx.media3.cast.RemoteCastPlayer.Builder(this).setMediaItemConverter(items).build())
            .build()
        }
        .onFailure { android.util.Log.w("ListeningService", "Cast unavailable", it) }
        .getOrDefault(local)
    // As a cast starts, the queue's streams are resolved so the device can start at once.
    runCatching {
      com.google.android.gms.cast.framework.CastContext.getSharedInstance(this).sessionManager.addSessionManagerListener(
        object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
          override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {
            val from = (local.currentMediaItemIndex - 1).coerceAtLeast(0)
            castItems?.prepare((from until local.mediaItemCount).take(30).map(local::getMediaItemAt))
          }
          override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, id: String) {}
          override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
          override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
          override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
          override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, id: String) {}
          override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {}
          override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
          override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {}
        },
        com.google.android.gms.cast.framework.CastSession::class.java,
      )
    }
    val player =
      object : ForwardingPlayer(engine) {
        override fun play() {
          // Radio carries on without you: stopped for more than a moment, a station comes back where it is now.
          val station = stationId
          if (station != null && (rejoinLive || (pausedAt > 0 && android.os.SystemClock.elapsedRealtime() - pausedAt > REJOIN_AFTER_MS))) {
            pausedAt = 0L
            tune(station)
            return
          }
          if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
          // A queue that has run out plays again from its first song.
          if (engine.playbackState == Player.STATE_ENDED) engine.seekToDefaultPosition(0)
          engine.play()
        }

        // A new list starts in its own order; "Shuffle" on a page turns shuffle on after it.
        override fun setMediaItems(mediaItems: List<MediaItem>) { newQueue(mediaItems); super.setMediaItems(mediaItems); queued(mediaItems) }
        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) { newQueue(mediaItems); super.setMediaItems(mediaItems, resetPosition); queued(mediaItems) }
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) { newQueue(mediaItems); super.setMediaItems(mediaItems, startIndex, startPositionMs); queued(mediaItems) }
        override fun setMediaItem(mediaItem: MediaItem) { newQueue(listOf(mediaItem)); super.setMediaItem(mediaItem) }
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) { newQueue(listOf(mediaItem)); super.setMediaItem(mediaItem, resetPosition) }
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) { newQueue(listOf(mediaItem)); super.setMediaItem(mediaItem, startPositionMs) }
        override fun clearMediaItems() { endShuffle(); super.clearMediaItems() }

        // Headphones, the watch or the car asking for shuffle get Daylight's (the queue mixed in
        // place), never the engine's own hidden order, which the queue on screen wouldn't show.
        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) = shuffle(shuffleModeEnabled)

        override fun setRepeatMode(repeatMode: Int) {
          super.setRepeatMode(repeatMode)
          repeatChanged(repeatMode)
        }
      }
    val activity =
      PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
          putExtra(MainActivity.OPEN_PLAYER, true)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    val notificationProvider = DaylightNotificationProvider(this, this)
    setMediaNotificationProvider(notificationProvider)
    session =
      MediaSession.Builder(this, player)
        .setSessionActivity(activity)
        .setBitmapLoader(CoilBitmapLoader(this))
        .setCallback(
          object : MediaSession.Callback {
            override fun onConnect(
              session: MediaSession,
              controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
              if (controller.packageName != packageName && !controller.isTrusted)
                return MediaSession.ConnectionResult.reject()
              return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(playerCommands())
                .setCustomLayout(currentCustomLayout())
                .build()
            }

            override fun onCustomCommand(
              session: MediaSession,
              controller: MediaSession.ControllerInfo,
              command: SessionCommand,
              args: Bundle,
            ): ListenableFuture<SessionResult> = future {
              if (command.customAction == RADIO && controller.packageName == packageName) {
                // Autoplay on or off (and My Mix). Anything played this way is off air.
                radioGeneration++
                radioJob?.cancel()
                onAir(null, args.getBoolean("enabled"), args.getBoolean("mix"), midSong = false)
                if (radioEnabled) extendRadio()
                planLink()
                updateNotificationLayout()
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == TUNE && controller.packageName == packageName) {
                // Answered once the station is on, so the app knows when tuning is done.
                args.getString(TUNE_STATION)?.let(::tune)?.join()
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == LIKE && (controller.packageName == packageName || controller.isTrusted)) {
                val currentTrack = engine.currentMediaItem?.queueEntry()?.track
                if (currentTrack != null) {
                  app.experience.toggleLike(currentTrack)
                }
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == DISLIKE && (controller.packageName == packageName || controller.isTrusted)) {
                dislikeOnAir()
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == TAIL && controller.packageName == packageName && BuildConfig.DEBUG) {
                // Seeks on the service's own player: an activity's controller can hold a stale item.
                val ms = args.getLong(TAIL_MS)
                if (engine.duration != C.TIME_UNSET && engine.duration > ms) engine.seekTo(engine.duration - ms)
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == SAY && controller.packageName == packageName && BuildConfig.DEBUG) {
                say(args.getString(SAY_TEXT).orEmpty())
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == CROSSFADE && controller.packageName == packageName) {
                // Settings: takes effect from the next change of song.
                crossfader.seconds = args.getInt(CROSSFADE_SECONDS).coerceIn(0, 12)
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == AUTOMIX && controller.packageName == packageName) {
                // Settings: takes effect from the next change of song.
                automix.enabled = args.getBoolean(AUTOMIX_ON)
                automix.style = styleOf(args.getString(AUTOMIX_STYLE))
                automix.avoidVocals = args.getBoolean(AUTOMIX_VOCALS, true)
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == SHUFFLE && controller.packageName == packageName) {
                // "Shuffle" on a page names the list it's for: Media3 can run this command before
                // that list has been set, and then it waits for it rather than mixing the old one.
                val forEntry = args.getString(SHUFFLE_FOR)
                if (forEntry != null && (0 until engine.mediaItemCount).none { engine.getMediaItemAt(it).mediaId == forEntry }) shuffleFor = forEntry
                else shuffle(args.getBoolean(SHUFFLE_ON))
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction == SLEEP && controller.packageName == packageName) {
                sleep(args.getInt(SLEEP_MINUTES))
                SessionResult(SessionResult.RESULT_SUCCESS)
              } else if (command.customAction != CHECKPOINT)
                SessionResult(SessionError.ERROR_NOT_SUPPORTED)
              else {
                restoration.await()
                if (restored || timelineTouched) {
                  app.journal.checkpoint(checkpointSession())
                  SessionResult(SessionResult.RESULT_SUCCESS)
                } else SessionResult(SessionError.ERROR_IO)
              }
            }

            override fun onAddMediaItems(
              session: MediaSession,
              controller: MediaSession.ControllerInfo,
              mediaItems: List<MediaItem>,
            ): ListenableFuture<List<MediaItem>> {
              // System media controls can transport playback, but only our app supplies catalog
              // entries.
              if (controller.packageName != packageName)
                return Futures.immediateFailedFuture(
                  SecurityException("Catalog changes require Daylight")
                )
              return try {
                mediaItems.forEach { item ->
                  val entry = item.queueEntry()
                  val uri = item.localConfiguration?.uri ?: error("Missing catalog URI")
                  require(entry.id.isNotBlank())
                  if (BuildConfig.DEBUG && entry.track.provider == "fixture") {
                    require(
                      uri.scheme == "file" &&
                        java.io
                          .File(uri.path.orEmpty())
                          .canonicalPath
                          .startsWith(filesDir.canonicalPath + "/")
                    )
                  } else {
                    require(
                      entry.track.isPlayableMusic &&
                        entry.track.provider == app.provider.id &&
                        Regex("[A-Za-z0-9_-]{11}").matches(entry.track.sourceId)
                    )
                    require(
                      uri.scheme == "daylight" &&
                        uri.host == entry.track.provider &&
                        uri.lastPathSegment == entry.track.sourceId
                    )
                  }
                }
                supersedePendingQueue()
                activateMusicSources(mediaItems.map { it.queueEntry().track })
                Futures.immediateFuture(mediaItems)
              } catch (error: Exception) {
                Futures.immediateFailedFuture(error)
              }
            }

            override fun onPlaybackResumption(
              session: MediaSession,
              controller: MediaSession.ControllerInfo,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
              restoration.await()
              restorationLock.withLock {
                val epoch = queueGeneration
                app.journal.flush()
                val original = app.library.loadSession()
                val saved =
                  if (engine.mediaItemCount > 0) snapshot() else restoreMusicSession(original)
                check(epoch == queueGeneration) { "Playback changed during resumption" }
                check(saved.entries.isNotEmpty()) { "No saved session" }
                if (engine.mediaItemCount == 0) {
                  pendingRestoration = pendingMusicSession(original, saved, BuildConfig.DEBUG)
                }
                expectedResumption = epoch to saved.entries.map(QueueEntry::id)
                activateMusicSources(saved.entries.map { it.track })
                MediaSession.MediaItemsWithStartPosition(
                  saved.entries.map { it.mediaItem() },
                  saved.currentIndex,
                  saved.positionMs,
                )
              }
            }
          }
        )
        .build()
    engine.addListener(
      object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
          activateMusicSources()
          if (
            reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED &&
              !applyingRestoration &&
              !applyingInternalQueueChange
          ) {
            val expected = expectedResumption
            val actual = (0 until engine.mediaItemCount).map { engine.getMediaItemAt(it).mediaId }
            if (
              expected != null && expected.first == queueGeneration && expected.second == actual
            ) {
              expectedResumption = null
              restored = true
            } else supersedePendingQueue()
          }
        }

        override fun onPlayerError(error: PlaybackException) {
          val entry = engine.currentMediaItem ?: return
          if (!app.connection.online.value && !onPhone(entry)) return keepToThePhone()
          when (PlaybackRecovery.next(error.errorCode, failedEntry == entry.mediaId, skippedInARow, engine.hasNextMediaItem())) {
            Recovery.RETRY -> {
              failedEntry = entry.mediaId
              engine.prepare()
            }
            Recovery.SKIP -> {
              skippedInARow++
              app.notify("Couldn’t play “${entry.mediaMetadata.title}”, so it was skipped.")
              failedEntry = null
              engine.seekToNextMediaItem()
              engine.prepare()
              engine.play()
            }
            Recovery.STOP -> Unit
          }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
          // The list has ended (no repeat, no autoplay): it goes back to its first song, paused,
          // ready to play again, as Spotify and Apple Music do, rather than sitting at the end.
          if (
            playbackState == Player.STATE_ENDED &&
              stationId == null &&
              !radioEnabled &&
              jamFollower?.active != true &&
              engine.mediaItemCount > 0
          ) {
            engine.pause()
            engine.seekToDefaultPosition(0)
          }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
          if (isPlaying) {
            failedEntry = null
            skippedInARow = 0
          }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
          // Repeat-one starts the same item again: that's another listen.
          if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) heardEntry = null
          keepToThePhone()
        }

        override fun onEvents(player: Player, events: Player.Events) {
          val now = android.os.SystemClock.elapsedRealtime()
          if (player.isPlaying && heardEntry != player.currentMediaItem?.mediaId) {
            saveHeard()
            val entry = player.currentMediaItem?.queueEntry()
            heardEntry = entry?.id
            heardMs = 0
            heardSince = now
            heardTrack = entry?.track
            heardStartedAt = System.currentTimeMillis()
            entry?.let { aired(it, heardStartedAt) }
            airedAt = heardStartedAt - player.currentPosition.coerceAtLeast(0L)
            stationId?.let { id -> entry?.track?.key?.let { key -> scope.launch { app.broadcast.aired(id, key, airedAt, null) } } }
            heardScrobbled = false
            heardReported = false
            heardDuration = entry?.track?.durationMs ?: 0L
            entry?.track?.let { app.lastFmScrobbler.nowPlaying(it, heardDuration) }
            heardPlay =
              if (entry == null) null
              else
                scope.async {
                  try {
                    app.experience.heard(entry.track)
                  } catch (cancelled: CancellationException) {
                    throw cancelled
                  } catch (_: Exception) {
                    app.notify("This listen could not be saved.")
                    null
                  }
                }
            heardTick?.cancel()
            heardTick = heardTicking()
          } else if (player.isPlaying && heardSince < 0) {
            pausedAt = 0L
            heardSince = now
            heardTick?.cancel()
            heardTick = heardTicking()
          } else if (!player.isPlaying && heardSince >= 0) {
            pausedAt = if (player.playWhenReady) 0L else android.os.SystemClock.elapsedRealtime()
            heardMs += now - heardSince
            heardSince = -1
            heardTick?.cancel()
            saveHeard()
          }
          // The player learns a song's real length once it's loaded (and the station's clock with it).
          if (player.currentMediaItem?.mediaId == heardEntry)
            player.duration.takeIf { it != C.TIME_UNSET && it > 0 && it != heardDuration }?.let { length ->
              heardDuration = length
              stationId?.let { id -> heardTrack?.key?.let { key -> scope.launch { app.broadcast.aired(id, key, airedAt, length) } } }
            }
          if (radioEnabled && player.isPlaying) extendRadio()
          if (
            events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
              events.contains(Player.EVENT_TIMELINE_CHANGED)
          ) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && !voiceLane.busy) {
              voiceLane.resetCeiling()
            }
            preferMusicOnly()
            prepareNeighbours()
            if ((events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && greetingMediaId != player.currentMediaItem?.mediaId) || hostStarting) planLink()
            shareQuality()
            updateNotificationLayout()
          }
          if (
            (restored || timelineTouched) &&
              events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
              )
          )
            publishWidgets()
          if (
            (restored || timelineTouched) &&
              (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED))
          )
            checkpoint()
        }
      }
    )
    jamFollower =
      com.sh1vvy.daylight.next.jam.JamFollower(
        engine,
        app.jam,
        scope,
        admit = { tracks ->
          supersedePendingQueue()
          activateMusicSources(tracks)
        },
        playable = { it.isPlayableMusic && it.provider == app.provider.id && Regex("[A-Za-z0-9_-]{11}").matches(it.sourceId) },
      )
    // The other phone's host lines in a Jam.
    scope.launch { app.jam.says.collect { runCatching { hearRelayed(it) } } }
    // Joining or leaving a Jam changes whether the service must stay in the foreground.
    scope.launch {
      app.jam.state.map { jamFollower?.active == true }.distinctUntilChanged().collect { triggerNotificationUpdate() }
    }
    // The Jam takes over only once the saved session is back: restoring it after the room's queue
    // went in would look like your own edit and replace the room's queue with yesterday's.
    scope.launch {
      restoration.await()
      jamFollower?.start()
      app.jam.resume()
    }
    scope.launch {
      try {
        restorationLock.withLock {
          val epoch = queueGeneration
          app.journal.flush()
          val original = app.library.loadSession()
          val saved = restoreMusicSession(original)
          if (radioGeneration == 0) {
            radioEnabled = app.library.setting("radio-enabled") == "true"
            mixEnabled = app.library.setting("mix-enabled") == "true"
            stationId = app.library.setting("station")?.takeIf { radioEnabled && DaylightFm.station(it) != null }
            rejoinLive = stationId != null
            if (stationId != null) hostEvery = 1
            airLog = com.sh1vvy.daylight.next.playback.AirLog.decode(app.library.setting(AIR_LOG))?.takeIf { it.station == stationId }
            publishAirLog(save = false)
            announceCommands()
            app.library.setting(STATION_DISLIKED)?.lines()?.filterTo(disliked, String::isNotBlank)
          }
          app.library.setting(CROSSFADE_SECONDS)?.toIntOrNull()?.let { crossfader.seconds = it.coerceIn(0, 12) }
          automix.enabled = app.library.setting(AUTOMIX_ON) == "true"
          automix.style = styleOf(app.library.setting(AUTOMIX_STYLE))
          automix.avoidVocals = app.library.setting(AUTOMIX_VOCALS) != "false"
          if (!timelineTouched && epoch == queueGeneration) {
            pendingRestoration = pendingMusicSession(original, saved, BuildConfig.DEBUG)
            if (saved.entries.isNotEmpty()) {
              activateMusicSources(saved.entries.map { it.track })
              applyingRestoration = true
              try {
                engine.setMediaItems(
                  saved.entries.map { it.mediaItem() },
                  saved.currentIndex,
                  saved.positionMs,
                )
              } finally {
                applyingRestoration = false
              }
            }
            restored = original.entries.isEmpty() || saved.entries.isNotEmpty()
            // Shuffle and repeat as you left them (never on a station).
            if (stationId == null && saved.entries.isNotEmpty()) {
              val ids = saved.entries.mapTo(HashSet()) { it.id }
              unshuffled = app.library.setting(SHUFFLE_ORDER)?.lines()?.filter(String::isNotBlank)?.takeIf { order -> order.any(ids::contains) }
              publishShuffle(save = false)
              app.library.setting(REPEAT_KEY)?.toIntOrNull()
                ?.takeIf { it == Player.REPEAT_MODE_ONE || it == Player.REPEAT_MODE_ALL }
                ?.let { engine.repeatMode = it }
            }
          }
          if (restored || timelineTouched) checkpoint()
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        app.notify("The saved session could not be opened. Your library has not been reset.")
      } finally {
        restoration.complete(Unit)
      }
    }
    // A like from the app (or the widget) shows on the widgets' heart and notification panel.
    scope.launch {
      app.experience.state
        .map { state -> state.likes.mapTo(HashSet()) { it.key } }
        .distinctUntilChanged()
        .collect {
          if (restored || timelineTouched) publishWidgets()
          updateNotificationLayout()
        }
    }
    scope.launch {
      var ticks = 0
      while (isActive) {
        delay(2_000)
        if ((restored || timelineTouched) && engine.isPlaying) checkpoint()
        // Every ten seconds, where the song is, for widgets drawn after a sudden kill.
        if ((restored || timelineTouched) && engine.isPlaying && ++ticks % 5 == 0)
          com.sh1vvy.daylight.next.widget.Widgets.note(this@ListeningService, widgetSnapshot(true))
        if (radioEnabled && engine.playWhenReady) extendRadio()
      }
    }
    // Back online, a song stopped for want of a signal carries on. (Going offline, the song playing
    // finishes what it has buffered; the queue keeps to the phone from the next change, see keepToThePhone.)
    scope.launch {
      app.connection.online.collect { online ->
        if (online && engine.playerError != null && engine.playWhenReady) engine.prepare()
      }
    }
  }

  private suspend fun restoreMusicSession(original: ListeningSession): ListeningSession {
    val unknown =
      original.entries
        .map { it.track }
        .filter { it.provider == "youtube" && !it.isPlayableMusic }
        .distinctBy(Track::key)
    val confirmed = java.util.concurrent.ConcurrentHashMap<String, Track>()
    if (unknown.isNotEmpty()) {
      // Retain the original occurrence IDs/position even when the visible queue is quarantined.
      if (app.library.cache("local", "pre-music-session-v1") == null) {
        val archive =
          org.json
            .JSONObject()
            .put("currentId", original.currentId)
            .put("positionMs", original.positionMs)
            .put("occurrenceIds", org.json.JSONArray(original.entries.map { it.id }))
            .put(
              "tracks",
              org.json
                .JSONObject(
                  com.sh1vvy.daylight.youtube.CatalogJson.encodeTracks(
                    original.entries.map { it.track }
                  )
                )
                .getJSONArray("tracks"),
            )
        app.library.cache("local", "pre-music-session-v1", archive.toString())
      }
      val checked =
        app.library.cache("local", "music-restore-attempts-v1")?.let {
          runCatching { org.json.JSONObject(it) }.getOrNull()
        } ?: org.json.JSONObject()
      val now = System.currentTimeMillis()
      val attempts = java.util.concurrent.ConcurrentHashMap<String, Long>()
      checked.keys().forEach { key ->
        checked.optLong(key).takeIf { now - it < 30 * 60_000 }?.let { attempts[key] = it }
      }
      val candidates =
        unknown
          .filter { now - (attempts[it.key] ?: 0L) >= 30 * 60_000 }
          .sortedBy { if (it.key == original.current?.track?.key) 0 else 1 }
          .take(12)
      val gate = kotlinx.coroutines.sync.Semaphore(3)
      withTimeoutOrNull(3_500) {
        coroutineScope {
          candidates
            .map { old ->
              async {
                gate.acquire()
                try {
                  attempts[old.key] = now
                  app.provider.catalogTrack(old)?.let { confirmed[old.key] = it }
                } catch (cancelled: CancellationException) {
                  attempts.remove(old.key)
                  throw cancelled
                } catch (_: Exception) {
                  attempts.remove(old.key)
                } finally {
                  gate.release()
                }
              }
            }
            .awaitAll()
        }
      }
      val recentAttempts = org.json.JSONObject()
      attempts.entries
        .sortedByDescending { it.value }
        .take(256)
        .forEach { recentAttempts.put(it.key, it.value) }
      app.library.cache("local", "music-restore-attempts-v1", recentAttempts.toString())
    }
    val safe = verifiedMusicSession(original, confirmed, BuildConfig.DEBUG)
    return safe
  }

  private fun snapshot(): ListeningSession {
    val rows = (0 until engine.mediaItemCount).map { engine.getMediaItemAt(it).queueEntry() }
    return ListeningSession(
      rows,
      rows.getOrNull(engine.currentMediaItemIndex)?.id ?: rows.firstOrNull()?.id,
      if (rows.isEmpty()) 0 else engine.currentPosition.coerceAtLeast(0),
    )
  }

  private var preferJob: Job? = null
  private val preferTried = HashSet<String>()

  /**
   * With "Prefer music only" on, the current song (if it has only just begun) and the next one are
   * checked: a music video is swapped, in place, for its strictly matched official audio. Each
   * queue entry is tried once; one without a match plays as the video.
   */
  private fun preferMusicOnly() {
    // In a Jam both phones must play the same recording.
    if (!app.experience.state.value.preferMusicOnly || preferJob?.isActive == true || jamFollower?.active == true) return
    val count = engine.mediaItemCount
    if (count == 0) return
    val start = engine.currentMediaItemIndex.coerceIn(0, count - 1)
    val index =
      (start..minOf(start + 1, count - 1)).firstOrNull { i ->
        val entry = engine.getMediaItemAt(i).queueEntry()
        entry.track.isMusicVideo && entry.id !in preferTried && (i != start || engine.currentPosition < 3_000)
      } ?: return
    val entry = engine.getMediaItemAt(index).queueEntry()
    preferTried += entry.id
    if (preferTried.size > 500) preferTried.clear()
    preferJob =
      scope.launch {
        val audio =
          try {
            app.experience.otherVersion(entry.track)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          } ?: return@launch
        val at = (0 until engine.mediaItemCount).firstOrNull { engine.getMediaItemAt(it).queueEntry().id == entry.id }
        if (at != null && audio.isCatalogAudio) {
          activateMusicSources(listOf(audio))
          applyingInternalQueueChange = true
          try {
            engine.replaceMediaItem(at, QueueEntry(entry.id, audio).mediaItem(engine.getMediaItemAt(at).lane()))
          } finally {
            applyingInternalQueueChange = false
          }
        }
        preferMusicOnly()
      }
  }

  private var warmSource: CacheDataSource.Factory? = null
  private var bufferStreams: com.sh1vvy.daylight.next.playback.BufferStreams? = null

  /** Whether [item] can play with no network: downloaded, or buffered whole. */
  private fun onPhone(item: MediaItem): Boolean {
    val key = runCatching { item.queueEntry().track.key }.getOrNull() ?: return false
    return app.audioBuffer.complete(key) || (app.downloadsReady.isCompleted && app.downloads.has(key))
  }

  /**
   * Offline, a song that isn't on the phone would only fail: playback moves on to the next one that
   * is, in the order the queue plays; with none left, it pauses on the last one that is. The queue itself is untouched,
   * so it's all there again once the phone is back online.
   */
  private fun keepToThePhone() {
    if (app.connection.online.value || engine.mediaItemCount == 0) return
    val current = engine.currentMediaItem ?: return
    if (onPhone(current)) return
    val timeline = engine.currentTimeline
    val mode = if (engine.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else engine.repeatMode
    val start = engine.currentMediaItemIndex
    var index = timeline.getNextWindowIndex(start, mode, engine.shuffleModeEnabled)
    while (index != C.INDEX_UNSET && index != start) {
      if (onPhone(engine.getMediaItemAt(index))) {
        engine.seekTo(index, 0)
        if (engine.playerError != null) engine.prepare()
        return
      }
      index = timeline.getNextWindowIndex(index, mode, engine.shuffleModeEnabled)
    }
    // Nothing further on is here: back to the nearest song before that is, paused, rather than
    // sitting on one that can't load.
    engine.pause()
    index = timeline.getPreviousWindowIndex(start, Player.REPEAT_MODE_OFF, engine.shuffleModeEnabled)
    while (index != C.INDEX_UNSET && !onPhone(engine.getMediaItemAt(index))) index = timeline.getPreviousWindowIndex(index, Player.REPEAT_MODE_OFF, engine.shuffleModeEnabled)
    if (index != C.INDEX_UNSET) {
      engine.seekTo(index, 0)
      engine.prepare()
    }
    app.notify("Nothing further in the queue is on your phone.")
  }
  private var warming: Job? = null
  private var warmedFor: String? = null

  /**
   * Gets the songs around the current one ready so skipping either way starts at once: the next
   * two and the previous one have their stream addresses looked up, and the opening of the next
   * song is buffered into the audio cache (the same cache, keyed by song, that playback reads).
   * Waits a moment first so the current song's own start never competes with it.
   */
  private fun prepareNeighbours() {
    if (!app.connection.online.value) return
    val index = engine.currentMediaItemIndex
    val around =
      listOf(index + 1, index + 2, index - 1)
        .filter { it in 0 until engine.mediaItemCount }
        .map { engine.getMediaItemAt(it) }
    val key = around.joinToString { it.mediaId }
    if (key == warmedFor) return
    warmedFor = key
    warming?.cancel()
    val source = warmSource ?: return
    warming =
      scope.launch(Dispatchers.IO) {
        delay(1_500)
        around.forEachIndexed { position, item ->
          val track = item.queueEntry().track
          val uri = item.localConfiguration?.uri ?: return@forEachIndexed
          if (track.provider != app.provider.id || !track.isPlayableMusic || app.downloads.has(track.key)) return@forEachIndexed
          try {
            if (app.sound.state.value.lossless && app.sound.choose(track, com.sh1vvy.daylight.next.playback.Sound.Purpose.STREAM) != null) return@forEachIndexed
            app.provider.resolve(track, false)
            if (position == 0) {
              val spec = DataSpec.Builder().setUri(uri).setKey(track.key).setPosition(0).setLength(WARM_BYTES).build()
              val writer = CacheWriter(source.setCache(app.audioBuffer.get()).createDataSource(), spec, null, null)
              val job = coroutineContext[Job]
              val stop = job?.invokeOnCompletion { writer.cancel() }
              try {
                writer.cache()
              } finally {
                stop?.dispose()
              }
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            /* Warming is best-effort; playback resolves on its own. */
          }
        }
      }
  }

  /**
   * Tells the app the current stream's bitrate, which the container doesn't carry (YouTube's Opus
   * is WebM), so the player's quality label can say what's really playing: the stream the song's
   * buffer holds, or before it holds any, the one the provider has resolved for it.
   */
  private fun shareQuality() {
    val item = engine.currentMediaItem ?: return
    val track = item.queueEntry().track
    if (track.provider != app.provider.id || !track.isPlayableMusic) return
    if (app.sound.pinnedChoice(track) != null || app.downloads.has(track.key)) return
    scope.launch {
      val bitrate =
        withContext(Dispatchers.IO) { runCatching { bufferStreams?.bitrate(track.key) }.getOrNull() }?.takeIf { it > 0 }
          ?: runCatching { app.provider.resolve(track, false).bitrate }.getOrDefault(0)
      if (engine.currentMediaItem?.mediaId != item.mediaId) return@launch
      extras.putString(QUALITY_FOR, item.mediaId)
      extras.putInt(QUALITY_BITRATE, bitrate)
      session.setSessionExtras(Bundle(extras))
    }
  }

  /**
   * Sleep timer: [minutes] from now the music fades out over [SLEEP_FADE_MS] and pauses; -1 pauses
   * at the end of the current song; 0 turns it off. The app sees when through [SLEEP_AT].
   */
  private fun sleep(minutes: Int) {
    voiceLane.cancel()
    sleepJob?.cancel()
    sleepJob = null
    local.pauseAtEndOfMediaItems = false
    when {
      minutes > 0 -> {
        val at = System.currentTimeMillis() + minutes * 60_000L
        extras.putLong(SLEEP_AT, at)
        sleepJob =
          scope.launch {
            delay((at - System.currentTimeMillis() - SLEEP_FADE_MS).coerceAtLeast(0))
            val volume = engine.volume
            try {
              val steps = 40
              repeat(steps) { step ->
                engine.volume = volume * (1f - (step + 1f) / steps)
                delay(SLEEP_FADE_MS / steps)
              }
              engine.pause()
            } finally {
              engine.volume = volume
              extras.remove(SLEEP_AT)
              session.setSessionExtras(Bundle(extras))
            }
          }
      }
      minutes < 0 -> {
        // The phone's own player stops at the song's end; Cast receivers keep their queue.
        local.pauseAtEndOfMediaItems = true
        extras.putLong(SLEEP_AT, -1L)
      }
      else -> extras.remove(SLEEP_AT)
    }
    session.setSessionExtras(Bundle(extras))
  }

  private fun activateMusicSources(incoming: List<Track> = emptyList()) {
    val current =
      (0 until engine.mediaItemCount).map { engine.getMediaItemAt(it).queueEntry().track }
    musicSources.activate((current + incoming).filter(Track::isPlayableMusic))
  }

  private fun supersedePendingQueue() {
    queueGeneration++
    timelineTouched = true
    pendingRestoration = null
    expectedResumption = null
  }

  private fun checkpointSession(): ListeningSession {
    val visible = snapshot()
    val pending = pendingRestoration ?: return visible
    val retained = retainingPendingMusicSession(pending, visible, BuildConfig.DEBUG)
    pendingRestoration = pendingMusicSession(retained, visible, BuildConfig.DEBUG)
    return retained
  }

  private fun checkpoint() {
    app.journal.offer(checkpointSession())
  }

  /** Shuffle on or off for the queue playing: see [shuffledQueue] and [unshuffledQueue]. */
  private fun shuffle(on: Boolean) {
    if (stationId != null || on == (unshuffled != null)) return publishShuffle(save = false)
    val current = engine.currentMediaItemIndex
    val items = (0 until engine.mediaItemCount).map(engine::getMediaItemAt)
    val original = unshuffled
    val (next, at) =
      if (on) shuffledQueue(items, current, MediaItem::lane)
      else unshuffledQueue(items, current, original.orEmpty(), MediaItem::mediaId, MediaItem::lane)
    unshuffled = if (on) items.map { it.mediaId } else null
    // What's to come first, then what's behind: the song playing never stops or moves.
    val ahead = next.drop(at + 1)
    if (ahead != items.drop(current + 1)) engine.replaceMediaItems(current + 1, items.size, ahead)
    val behind = next.take(at)
    if (behind != items.take(current)) engine.replaceMediaItems(0, current, behind)
    publishShuffle()
  }

  /**
   * A different list starts unshuffled. Playback resumption (headphones, the system's controls)
   * hands the same queue back: that keeps its shuffle.
   */
  private fun newQueue(items: List<MediaItem>) {
    val same = items.size == engine.mediaItemCount && items.indices.all { items[it].mediaId == engine.getMediaItemAt(it).mediaId }
    if (!same) endShuffle()
  }

  /** A list a page asked to have shuffled has arrived: shuffle it now. */
  private fun queued(items: List<MediaItem>) {
    val id = shuffleFor ?: return
    shuffleFor = null
    if (items.any { it.mediaId == id }) shuffle(true)
  }

  /** A new list (or a station) starts unshuffled. */
  private fun endShuffle() {
    if (unshuffled == null) return
    unshuffled = null
    publishShuffle()
  }

  private fun publishShuffle(save: Boolean = true) {
    if (unshuffled != null) extras.putBoolean(SHUFFLE_ON, true) else extras.remove(SHUFFLE_ON)
    if (::session.isInitialized) session.setSessionExtras(Bundle(extras))
    if (save) {
      val order = unshuffled?.joinToString("\n").orEmpty()
      scope.launch { runCatching { app.library.setting(SHUFFLE_ORDER, order) } }
    }
  }

  /**
   * Repeat repeats what you're playing, as on Spotify: autoplay waits while Repeat all is on, and
   * the songs it had already lined up after a list leave the loop (they're found again once it's
   * off). A song's radio, with no list of its own, loops as it is.
   */
  private fun repeatChanged(mode: Int) {
    scope.launch { runCatching { app.library.setting(REPEAT_KEY, mode.toString()) } }
    if (stationId != null) return
    if (mode != Player.REPEAT_MODE_ALL) {
      if (radioEnabled && engine.playWhenReady) extendRadio()
      return
    }
    val current = engine.currentMediaItemIndex
    val lanes = (0 until engine.mediaItemCount).map { engine.getMediaItemAt(it).lane() }
    if (lanes.getOrNull(current) == com.sh1vvy.daylight.player.PlayerQueueLane.RADIO || lanes.count { it == com.sh1vvy.daylight.player.PlayerQueueLane.COLLECTION } < 2) return
    radioJob?.cancel()
    // Removed a run at a time from the end, so the indices ahead stay valid.
    var end = lanes.size
    while (end > current + 1) {
      var start = end
      while (start > current + 1 && lanes[start - 1] == com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) start--
      if (start < end) engine.removeMediaItems(start, end)
      end = start - 1
    }
  }

  private fun extendRadio() {
    if (
      !radioEnabled ||
        // Offline there's nothing to find more songs with.
        !app.connection.online.value ||
        // Two phones each extending the shared queue would double it.
        jamFollower?.active == true ||
        radioJob?.isActive == true ||
        android.os.SystemClock.elapsedRealtime() < radioRetryAfter ||
        engine.mediaItemCount - engine.currentMediaItemIndex > 5 ||
        // Repeat repeats what you're playing; autoplay waits until it's off.
        (stationId == null && engine.repeatMode == Player.REPEAT_MODE_ALL)
    )
      return
    // On air the queue only ever follows the station's log.
    stationId?.let { id ->
      radioJob =
        scope.launch {
          try {
            followLog(id, replaceAhead = false)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (e: Exception) {
            android.util.Log.w("Station", "$id: couldn't follow the log: $e")
            radioRetryAfter = android.os.SystemClock.elapsedRealtime() + 30_000
          }
        }
      return
    }
    val seed = engine.currentMediaItem?.queueEntry() ?: return
    if (seed.track.provider != "youtube") return
    val epoch = radioGeneration
    val tail = engine.getMediaItemAt(engine.mediaItemCount - 1).mediaId
    radioJob =
      scope.launch {
        try {
          val recommendations = app.experience.radio(seed.track)
          if (
            !radioEnabled ||
              epoch != radioGeneration ||
              engine.mediaItemCount == 0 ||
              engine.getMediaItemAt(engine.mediaItemCount - 1).mediaId != tail
          )
            return@launch
          val keys =
            (0 until engine.mediaItemCount)
              .map { engine.getMediaItemAt(it).queueEntry().track.key }
              .toSet()
          // A radio you started plays as YouTube offers it; My Mix stays within your region.
          val candidates =
            if (mixEnabled) {
              val state = app.experience.state.value
              val guard = state.musicGuard()
              mixQueue(
                state.likes.filter(Track::isCatalogAudio).shuffled().filter { it.key !in keys },
                (recommendations.filter(guard::allows) + state.regionSongs().shuffled()).filter { it.key !in keys },
              )
            } else recommendations
          val next =
            candidates
              .filter { it.isCatalogAudio && it.key !in keys }
              .distinctBy(Track::key)
              .take(25)
          if (next.isNotEmpty()) {
            val ended = engine.playbackState == Player.STATE_ENDED && engine.playWhenReady
            activateMusicSources(next)
            applyingInternalQueueChange = true
            try {
              engine.addMediaItems(next.map { QueueEntry.of(it).mediaItem(com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) })
            } finally {
              applyingInternalQueueChange = false
            }
            if (ended) {
              engine.seekToNextMediaItem()
              engine.prepare()
              engine.play()
            }
            // Bound an ongoing radio session while preserving the current item and recent history.
            if (engine.mediaItemCount > 100 && engine.currentMediaItemIndex > 20) {
              applyingInternalQueueChange = true
              try {
                engine.removeMediaItems(0, engine.currentMediaItemIndex - 20)
              } finally {
                applyingInternalQueueChange = false
              }
            }
          } else radioRetryAfter = android.os.SystemClock.elapsedRealtime() + 30_000
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          radioRetryAfter = android.os.SystemClock.elapsedRealtime() + 30_000
          app.notify("Couldn’t extend your mix. The existing queue is still available.")
        }
      }
  }

  /**
   * "Not this one" on a station: the song never plays on the radio again (saved), leaves the
   * station's log and the queue, and the station moves on from it now. Turning down the song it
   * moved on to as well means what's coming is off: the station rewrites the rest of its hour.
   */
  private fun dislikeOnAir() {
    val id = stationId ?: return
    val key = engine.currentMediaItem?.queueEntry()?.track?.key ?: return
    disliked += key
    scope.launch { app.library.setting(STATION_DISLIKED, disliked.joinToString("\n")) }
    val twice = afterDislike == key
    voiceLane.cancel()
    hostJob?.cancel()
    radioJob?.cancel()
    radioJob =
      scope.launch {
        if (twice) android.util.Log.d("Station", "two dislikes running: rewriting $id's hour")
        if (twice) app.broadcast.rewrite(id) else app.broadcast.turnedDown(id, setOf(key))
        followLog(id, replaceAhead = true)
        if (engine.hasNextMediaItem()) {
          engine.seekToNextMediaItem()
          afterDislike = if (twice) null else engine.currentMediaItem?.queueEntry()?.track?.key
        }
      }
  }

  /**
   * Tunes into [id] where it is on the air now: its log's song at this moment, from this moment
   * in it, and what follows. The station has been playing all along; you just join it.
   */
  private fun tune(id: String): Job? {
    val station = DaylightFm.station(id) ?: return null
    radioGeneration++
    radioJob?.cancel()
    return scope.launch {
        val now = System.currentTimeMillis()
        val log = app.broadcast.ensureStation(id, now)
        val (index, rawPosition) = log?.at(now) ?: return@launch app.notify("${station.name} has nothing to play yet.")
        val slot = log.slots[index]
        val slotDuration = (slot.endsAt - slot.startsAt).coerceAtLeast(1L)
        val left = (slot.endsAt - now).coerceAtLeast(0L)
        // Ensure at least 65 seconds remain on the opening song when tuning in so the host's greeting always has room to air.
        val position = if (left < 65_000L) (slotDuration - 65_000L).coerceAtLeast(0L) else rawPosition
        // A shared station plays as it is for everyone: what you've turned down still airs there.
        val songs = log.slots.drop(index).map { it.track }.filterIndexed { i, t -> i == 0 || station.shared || t.key !in disliked }.take(QUEUED_ON_AIR)
        onAir(id, enabled = true, mix = false, midSong = false)
        // A station plays in its own order, once.
        endShuffle()
        if (engine.repeatMode != Player.REPEAT_MODE_OFF) engine.repeatMode = Player.REPEAT_MODE_OFF
        activateMusicSources(songs)
        // The first song is what's on now, from where it is now; the host's opening comes with it.
        applyingInternalQueueChange = true
        try {
          engine.setMediaItems(songs.map { QueueEntry.of(it).mediaItem(com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) }, 0, position)
        } finally {
          applyingInternalQueueChange = false
        }
        engine.prepare()
        engine.play()
        if (hostStarting) planLink()
        updateNotificationLayout()
        scope.launch { app.broadcast.keepAhead() }
      }.also { radioJob = it }
  }

  /**
   * Puts the service on or off a station (or plain autoplay / My Mix with [station] null). [midSong]:
   * joined near the end of a song, so there's no opening over its tail; the host's first word is
   * a link at its end.
   */
  private suspend fun onAir(station: String?, enabled: Boolean, mix: Boolean, midSong: Boolean) {
    hostJob?.cancel()
    voiceLane.cancel()
    radioEnabled = enabled
    mixEnabled = mix
    stationId = station?.takeIf { enabled && DaylightFm.station(it) != null }
    rejoinLive = false
    afterDislike = null
    tunedTo(stationId)
    announceCommands()
    stationPlayed.clear()
    setHistory.clear()
    radioRetryAfter = 0L
    app.library.setting("radio-enabled", radioEnabled.toString())
    app.library.setting("mix-enabled", mixEnabled.toString())
    app.library.setting("station", stationId.orEmpty())
    if (stationId != null && localOutput()) voiceLane.playTuneSweep()
    hostStarting = !midSong
    greetingMediaId = null
    hostSongs = if (midSong) 99 else 0
    hostEvery = 1
    hostPart = null
    hostSilent = 0
    everyAhead.clear()
    linksAhead.clear()
    lastNewsAt = System.currentTimeMillis()
    newsAfterHour = false
  }

  /**
   * What's queued after the song playing follows [id]'s log: the songs that come after it there,
   * up to [QUEUED_ON_AIR] ahead. [replaceAhead]: what was queued ahead goes first (the log changed).
   */
  private suspend fun followLog(id: String, replaceAhead: Boolean) {
    val now = System.currentTimeMillis()
    val log = app.broadcast.ensureStation(id, now) ?: return
    if (log.needsMore(now)) scope.launch { app.broadcast.keepAhead(now) }
    if (stationId != id || engine.mediaItemCount == 0) return
    val current = engine.currentMediaItemIndex
    val anchor = if (replaceAhead) current else engine.mediaItemCount - 1
    val anchorKey = engine.getMediaItemAt(anchor).queueEntry().track.key
    val from = log.slots.indexOfLast { it.track.key == anchorKey }.takeIf { it >= 0 }?.plus(1) ?: log.at(System.currentTimeMillis())?.first?.plus(1) ?: return
    val queued = (0..anchor).mapTo(HashSet()) { engine.getMediaItemAt(it).queueEntry().track.key }
    val shared = DaylightFm.station(id)?.shared == true
    val next = log.slots.drop(from).map { it.track }.filter { it.isCatalogAudio && (shared || it.key !in disliked) && it.key !in queued }.take(QUEUED_ON_AIR)
    val ended = engine.playbackState == Player.STATE_ENDED && engine.playWhenReady
    applyingInternalQueueChange = true
    try {
      if (replaceAhead && engine.mediaItemCount > current + 1) engine.removeMediaItems(current + 1, engine.mediaItemCount)
      if (next.isNotEmpty()) {
        activateMusicSources(next)
        engine.addMediaItems(next.map { QueueEntry.of(it).mediaItem(com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) })
      }
      // What aired an hour ago needn't stay queued.
      if (engine.currentMediaItemIndex > 20) engine.removeMediaItems(0, engine.currentMediaItemIndex - 20)
    } finally {
      applyingInternalQueueChange = false
    }
    if (next.isEmpty()) radioRetryAfter = android.os.SystemClock.elapsedRealtime() + 30_000
    else if (ended) {
      engine.seekToNextMediaItem()
      engine.prepare()
      engine.play()
    }
  }

  /**
   * What every controller may ask of the player: everything, except that on air nothing outside
   * the service skips or scrubs (the app, the notification, the lock screen, a headset's buttons).
   */
  private fun playerCommands(): Player.Commands {
    val all = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
    return if (stationId == null) all else all.buildUpon().removeAll(*OFF_AIR_ONLY.toIntArray()).build()
  }

  /** Hands every connected controller the commands for now, as a station goes on or off air. */
  private fun announceCommands() {
    if (!::session.isInitialized) return
    val commands = playerCommands()
    session.connectedControllers.forEach { session.setAvailableCommands(it, sessionCommands, commands) }
  }

  private fun localOutput() =
    engine.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL && AirPlay.state.value == AirPlayState.Off && sleepJob == null

  /** A link written for a change, and what it carried beyond the back-announce ([enrich]). */
  private class Written(val line: String, val extra: String)

  /**
   * Daylight FM's host: on a voiced station, decides as each song starts what its end gets. The
   * change nearest the top of the hour gets the time and the show ([hourMark]); on a station with
   * news, the next link after it is the day's news ([com.sh1vvy.daylight.next.data.NewsDesk]).
   * Otherwise a link when there's a reason ([linkReason]: a new part of the day, a turn to new music
   * or back, else every few songs, [Host.every] or the show's), written ahead a few at a time
   * ([writeLinks]) and checked ([acceptLink]); between links, now and then, a quick filler
   * ([fillerDue]) that's voiced once and kept. A link that can't be made becomes a filler.
   */
  private fun planLink() {
    hostJob?.cancel()
    val station = stationId?.let(DaylightFm::station)?.takeIf(Station::voiced) ?: return
    val host = station.host ?: return
    // In a Jam the phone playing the station hosts it, and the room passes each line on ([relay]).
    if (!localOutput()) return
    val outgoing = engine.currentMediaItem ?: return
    val starting = hostStarting
    hostStarting = false
    if (starting) return greet(station, outgoing)
    if (!engine.hasNextMediaItem()) return
    var incoming = engine.getMediaItemAt(engine.nextMediaItemIndex)
    val songs = ++hostSongs
    val silent = ++hostSilent
    hostJob =
      scope.launch {
        val zone = java.time.ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val part = DayPart.of(hourOf(now, zone))
        val show = host.show(now, zone)
        val talk = talkLevel(station)
        val from = outgoing.queueEntry().track
        var to = incoming.queueEntry().track
        val persona = com.sh1vvy.daylight.next.data.HostWords.persona(station, show)
        // The next song is still the one the words name: before the change, it's still coming; over
        // its intro, it's the one playing.
        fun stillTrue() =
          localOutput() &&
            (engine.currentMediaItem?.mediaId == incoming.mediaId ||
              engine.currentMediaItem?.mediaId == outgoing.mediaId &&
                engine.hasNextMediaItem() &&
                engine.getMediaItemAt(engine.nextMediaItemIndex).mediaId == incoming.mediaId)
        // Voiced as late as it can be, so a skip or a dislike before then costs nothing; once a voice
        // has started, it finishes (it's paid for) and a link that doesn't air waits for the same change again.
        suspend fun air(line: String, where: Talk, keep: Boolean = false, written: Written? = null): Boolean {
          untilVoicing(from, ::stillTrue)
          val spoken = withContext(NonCancellable) { voice(line, persona, keep) } ?: return false
          if (!stillTrue()) {
            if (written != null) linksAhead[from.key + ">" + to.key] = written
            if (!keep) app.fmUsage.aired(false)
            return false
          }
          val vocals = withTimeoutOrNull(4_000) { vocals(from) to vocals(to) } ?: (null to null)
          voiceLane.sayAtChange(
            android.net.Uri.fromFile(spoken.file),
            where,
            vocals,
            sting = keep,
            heard = { if (!keep) app.fmUsage.aired(it) },
            onSpeak = {
              publishHostSpoken(line, spoken.name, station.name)
              relay(from, to, null, spoken.file, where, line, spoken.name)
            },
          ) { stillTrue() }
          hostSilent = 0
          return true
        }
        suspend fun filler() {
          val line = com.sh1vvy.daylight.next.data.HostWords.filler(station, show, lastFiller)
          lastFiller = line
          air(line, Talk.FILLER, keep = true)
        }
        // The top of the hour: the time, the show and the station, on the change nearest it.
        val left = (engine.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: com.sh1vvy.daylight.core.Playout.length(from)) - engine.currentPosition
        val mark = hourMark(now + left.coerceAtLeast(0L), zone)
        if (mark != null && mark != lastHourMark) {
          lastHourMark = mark
          newsAfterHour = true
          android.util.Log.d("Host", "${station.id} top of the hour")
          air(com.sh1vvy.daylight.next.data.HostWords.topOfHour(station, host.show(mark, zone), mark, zone), Talk.OUTRO, keep = true)
          return@launch
        }
        // A shared station: what everyone in the region hears at this change when voiced on the server;
        // if no shared clip is ready yet, falls through to write and voice a link on this phone.
        if (station.shared && airShared(station, show, talk, from, to, ::stillTrue)) return@launch
        val fillerRoll = kotlin.random.Random.nextFloat() * (if (talk == TALK_USUAL) 1f else 2f)
        // Music first: the station's IDs and the odd filler, no links.
        if (talk == TALK_MUSIC) {
          if (fillerDue(silent, host, fillerRoll)) filler()
          return@launch
        }
        val listens = app.experience.listens()
        val likes = app.experience.state.value.likes
        val every = hostEvery + if (talk == TALK_LESS) 2 else 0
        val reason =
          withContext(Dispatchers.Default) {
            linkReason(songs, every, false, hostPart != null && hostPart != part, knownTo(from, listens, likes), knownTo(to, listens, likes), least = host.least)
          }
        if (reason == null) {
          if (fillerDue(silent, host, fillerRoll)) filler()
          return@launch
        }
        fun landed() {
          setHistory.clear()
          hostSongs = 0
          hostEvery = everyAhead.removeFirstOrNull() ?: (show?.every ?: host.every).random()
          hostPart = part
        }
        // The news after the top of the hour, or once 30 minutes have gone by without it (on all stations except Chill and Goat).
        if (station.id != "chill" && station.id != "goat" && (newsAfterHour || now - lastNewsAt > 30 * 60_000L)) {
          val read = app.newsDesk.next(station, now, zone)
          newsAfterHour = false
          lastNewsAt = now
          if (read != null) {
            var lineToAir = read.text
            if (read.query.isNotBlank() && engine.currentMediaItem?.mediaId == outgoing.mediaId && engine.hasNextMediaItem()) {
              val inQueue = (0 until engine.mediaItemCount).mapTo(HashSet()) { engine.getMediaItemAt(it).queueEntry().track.key }
              val avoid = inQueue + disliked + stationPlayed
              val spinTracks = app.experience.resolveNewsTracks(read.query, read.kind, station.mood(now, zone), avoid)
              if (spinTracks.isNotEmpty() && engine.currentMediaItem?.mediaId == outgoing.mediaId && engine.hasNextMediaItem()) {
                activateMusicSources(spinTracks)
                val items = spinTracks.map { QueueEntry.of(it).mediaItem(com.sh1vvy.daylight.player.PlayerQueueLane.RADIO) }
                val insertAt = engine.nextMediaItemIndex
                applyingInternalQueueChange = true
                try {
                  engine.addMediaItems(insertAt, items)
                } finally {
                  applyingInternalQueueChange = false
                }
                incoming = engine.getMediaItemAt(engine.nextMediaItemIndex)
                to = incoming.queueEntry().track
                lineToAir = app.newsDesk.spinLine(station, show, read, to)
                android.util.Log.d("Host", "${station.id} news spin queued ${spinTracks.map { "${it.artist} - ${it.title}" }}")
              }
            }
            if (air(lineToAir, Talk.OUTRO)) {
              app.newsDesk.said(station, read)
              android.util.Log.d("Host", "${station.id} news: $lineToAir")
              lastExtra = "news"
              return@launch landed()
            }
          }
        }
        if (setHistory.lastOrNull()?.key != from.key) {
          if (setHistory.size >= 2) setHistory.removeAt(0)
          setHistory.add(from)
        }
        // Written ahead with an earlier link, unless the day has turned (that link gives the time).
        val written =
          linksAhead.remove(from.key + ">" + to.key)?.takeIf { reason != LinkReason.DAY_PART }
            ?: writeLinks(station, show, reason, part, from, to, listens, likes, now, zone)
        android.util.Log.d("Host", "${station.id} $reason+${written?.extra} after $songs: ${written?.line ?: "refused"}")
        // A link that couldn't be made, or didn't pass, is a filler instead.
        if (written == null) return@launch filler()
        // Most links talk the ramp; some come in over the next song's intro, a few after the song has
        // ended. Where the singing leaves no room, the voice lane moves it ([fitTalk]).
        val where =
          kotlin.random.Random.nextInt(10).let {
            when {
              it < 5 -> Talk.OUTRO
              it < 8 -> Talk.INTRO
              else -> Talk.END
            }
          }
        if (!air(written.line, where, written = written)) return@launch
        lastExtra = written.extra
        if (written.extra.startsWith("tip:")) app.library.setting(HOST_TIP, "${System.currentTimeMillis()} ${written.extra.removePrefix("tip:")}")
        landed()
      }
  }

  /**
   * A shared station's change: its link when the server has one voiced for it (the same words and
   * voice on every phone). Returns true when a shared clip (or music-only filler) was scheduled,
   * or false so the phone can fall back to voicing a link locally.
   */
  private suspend fun airShared(station: Station, show: com.sh1vvy.daylight.core.Show?, talk: String, from: Track, to: Track, stillTrue: () -> Boolean): Boolean {
    val host = station.host ?: return false
    untilVoicing(from, stillTrue)
    if (!stillTrue()) return true
    app.broadcast.refreshShared(station.id)
    val link = app.broadcast.sharedLink(station.id, from.key, to.key)?.takeIf { talk == TALK_USUAL || talk == TALK_LESS && it.id.hashCode() % 2 == 0 }
    val clip = link?.let { app.sharedAir.clip(it) }
    val vocals = withTimeoutOrNull(4_000) { vocals(from) to vocals(to) } ?: (null to null)
    if (link != null && clip != null && stillTrue()) {
      android.util.Log.d("Host", "${station.id} shared ${link.talk}: ${link.text}")
      val hostName = link.host ?: com.sh1vvy.daylight.next.data.HostWords.persona(station, show).let { it.name ?: it.elevenName }
      voiceLane.sayAtChange(
        android.net.Uri.fromFile(clip),
        link.talk,
        vocals,
        onSpeak = {
          publishHostSpoken(link.text, hostName, station.name)
          relay(from, to, link.url, null, link.talk, link.text, hostName)
        },
      ) { stillTrue() }
      hostSilent = 0
      hostSongs = 0
      return true
    }
    if (talk != TALK_MUSIC) return false
    val fillers = com.sh1vvy.daylight.next.data.HostWords.fillers(station, show)
    val pick = sharedFiller(from.key, to.key, host, fillers.size) ?: return true
    val persona = com.sh1vvy.daylight.next.data.HostWords.persona(station, show)
    val spoken = voice(fillers[pick], persona, keep = true) ?: return true
    if (!stillTrue()) return true
    voiceLane.sayAtChange(
      android.net.Uri.fromFile(spoken.file),
      Talk.FILLER,
      vocals,
      sting = true,
      onSpeak = {
        publishHostSpoken(fillers[pick], spoken.name, station.name)
        relay(from, to, null, spoken.file, Talk.FILLER, fillers[pick], spoken.name)
      },
    ) { stillTrue() }
    hostSilent = 0
    return true
  }

  /**
   * In a Jam, the host line this phone is about to say goes to the other phone too: a shared
   * station's clip by its address, any other put on Daylight FM's server for a few hours ([url] or
   * [clip]). The room passes it on; [hearRelayed] plays it there at the same change.
   */
  private fun relay(from: Track, to: Track, url: String?, clip: java.io.File?, talk: Talk, text: String, host: String?) {
    if (jamFollower?.active != true) return
    scope.launch {
      val address = url ?: clip?.let { app.sharedAir.drop(it) } ?: return@launch
      app.jam.say(from.key, to.key, address, talk.name, text, host)
    }
  }

  /** The other phone's host line in a Jam: said here at the same change, if this phone is there. */
  private suspend fun hearRelayed(say: com.sh1vvy.daylight.next.jam.JamFrame.Say) {
    if (say.by == app.jam.state.value?.you || !localOutput()) return
    val clip = app.sharedAir.fetch(say.url) ?: return
    fun key(i: Int) = engine.getMediaItemAt(i).queueEntry().track.key
    fun stillTrue() =
      engine.currentMediaItem?.queueEntry()?.track?.key == say.to ||
        engine.currentMediaItem?.queueEntry()?.track?.key == say.from && engine.hasNextMediaItem() && key(engine.nextMediaItemIndex) == say.to
    if (!stillTrue()) return
    val talk = runCatching { Talk.valueOf(say.talk) }.getOrDefault(Talk.OUTRO)
    val from = engine.currentMediaItem?.queueEntry()?.track
    val to = if (engine.hasNextMediaItem()) key(engine.nextMediaItemIndex) else null
    val vocals = if (from != null && to == say.to) withTimeoutOrNull(4_000) { vocals(from) to vocals(engine.getMediaItemAt(engine.nextMediaItemIndex).queueEntry().track) } ?: (null to null) else null to null
    voiceLane.sayAtChange(
      android.net.Uri.fromFile(clip),
      talk,
      vocals,
      sting = talk == Talk.FILLER,
      onSpeak = { publishHostSpoken(say.text, say.host.orEmpty(), currentStation()?.name ?: "daylight fm") },
    ) { stillTrue() }
  }

  /** Waits until about [VOICE_AHEAD_MS] before this song hands over (and after any ongoing link finishes): the latest a link can be voiced in time. */
  private suspend fun untilVoicing(from: Track, stillTrue: () -> Boolean) {
    while (stillTrue()) {
      if (voiceLane.busy) {
        delay(250)
        continue
      }
      val duration = engine.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: com.sh1vvy.daylight.core.Playout.length(from)
      val left = duration - engine.currentPosition - crossfader.overlapNow() - VOICE_AHEAD_MS
      if (left <= 0) return
      delay(minOf(left, 3_000L))
    }
  }

  /** Who you're listening with, in a Jam on this phone's station (their first name); null alone. */
  private fun together(): String? =
    app.jam.state.value?.takeIf { jamFollower?.active == true }?.partner?.name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }

  /** When [track]'s singing starts and ends, from its timed lyrics (cached with the player's). */
  private suspend fun vocals(track: Track): Vocals? =
    (runCatching { app.lyrics.find(LyricsQuery(track.key, track.sourceId, track.title, track.artist, track.albumTitle, track.durationMs)) }.getOrNull() as? LyricsLookup.Found)?.lyrics?.vocals()

  /** How much the host of [station] talks, by the listener's choice ([FM_TALK] or [talkKey]). */
  private suspend fun talkLevel(station: Station): String =
    app.library.setting(FM_TALK)?.takeIf(String::isNotBlank)
      ?: app.library.setting(talkKey(station.id))?.takeIf(String::isNotBlank)
      ?: TALK_USUAL

  /**
   * The link for the change from [from] to [to], written in one call with the links for the next
   * changes that will get one (where [everyAhead] puts them in the queue), which wait in
   * [linksAhead]: a model call for a few links, not one each. Each is checked on its own facts.
   * Null when this change's link couldn't be written or didn't pass.
   */
  private suspend fun writeLinks(
    station: Station,
    show: com.sh1vvy.daylight.core.Show?,
    reason: LinkReason,
    part: DayPart,
    from: Track,
    to: Track,
    listens: List<Listen>,
    likes: List<Track>,
    now: Long,
    zone: java.time.ZoneId,
  ): Written? {
    val host = station.host ?: return null
    val persona = com.sh1vvy.daylight.next.data.HostWords.persona(station, show)
    while (everyAhead.size < LINKS_AHEAD - 1) everyAhead.addLast((show?.every ?: host.every).random())
    fun track(index: Int) = engine.getMediaItemAt(index).queueEntry().track
    val count = engine.mediaItemCount
    val here = engine.currentMediaItemIndex
    // This change, then each later one a link is planned for: its song out, what came since the
    // link before it, and what's a few songs after it.
    class Change(val out: Track, val into: Track, val earlier: List<Track>, val comingUp: Track?)
    val changes =
      buildList {
        val after = (engine.nextMediaItemIndex + 1 until minOf(count, engine.nextMediaItemIndex + 4)).map(::track)
        add(Change(from, to, setHistory.filter { it.key != from.key && it.key != to.key }.takeLast(2), after.firstOrNull { it.key != from.key && it.key != to.key }))
        var previous = here + 1
        var at = here
        for (gap in everyAhead) {
          at += gap
          if (at + 1 >= count) break
          val out = track(at)
          val into = track(at + 1)
          val earlier = (previous until at).map(::track).filter { it.key != out.key && it.key != into.key }.takeLast(2)
          add(Change(out, into, earlier, (at + 2 until minOf(count, at + 5)).map(::track).firstOrNull { it.key != out.key && it.key != into.key }))
          previous = at + 1
        }
      }
    val weather =
      runCatching { com.sh1vvy.daylight.next.data.Weather.decode(app.library.setting("weather-v1")) }
        .getOrNull()
        ?.takeIf { now - it.fetchedAt in 0..(3 * 3_600_000L) }
    val segment = stationSegment(station, fast = true)
    var previousExtra = lastExtra
    val written =
      changes.mapIndexed { i, change ->
        val base =
          withContext(Dispatchers.Default) {
            val extra =
              buildList {
                if (i == 0) reasonFact(reason, part)?.let(::add)
                together()?.let { add("Listening together right now, on a Jam: you and $it") }
                // The time and the sky when the day turns or once every ~45 minutes, as a presenter would mention them.
                if (i == 0 && (reason == LinkReason.DAY_PART || now - lastWeatherAt >= 45 * 60_000L)) {
                  lastWeatherAt = now
                  add("The time: ${clockPhrase(now, zone)}")
                  weather?.let { add("The weather where you are: ${it.conditions.label.lowercase()}, ${it.temperature}°") }
                }
              }
            linkFacts(change.out, change.into, listens, likes, now, zone, extra = extra, earlier = change.earlier, comingUp = change.comingUp)
          }
        val (extra, rich) =
          news(station, change.into, previousExtra)?.let { "news" to base.withSource(it.first, it.second) }
            ?: enrich(base, change.out, change.into, listens, now, zone, host.storyteller, previousExtra, tips = i == 0)
        previousExtra = extra
        extra to
          app.stationOpenings.facts(
            rich,
            station,
            names = releaseNames(change.into) + listOfNotNull(together(), together()?.let { "Jam" }),
            more = listOfNotNull(app.stationOpenings.newRelease(change.into, segment), "Name the station in these words, as its own short sentence at the start or the end of the link, never in the middle of one: \"${com.sh1vvy.daylight.next.data.HostWords.ident(station)}\""),
            show = show,
          )
      }
    val words = com.sh1vvy.daylight.next.data.HostWords
    app.fmUsage.wordCall()
    val lines: List<String?> =
      if (written.size == 1) listOf(com.sh1vvy.daylight.next.data.HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, words.prompt(written[0].second), words.system(station, persona, show)))
      else {
        val raw = com.sh1vvy.daylight.next.data.HomeWords.write(app.hostWordsKey, BuildConfig.GEMINI_MODEL, words.batchPrompt(written.map { it.second }), words.batch(station, persona, show), maxTokens = 200 * written.size, json = true)
        runCatching { org.json.JSONArray(raw.orEmpty().trim().removePrefix("```json").removeSuffix("```").trim()).let { a -> List(a.length()) { a.optString(it) } } }.getOrNull()
          ?: listOf(raw)
      }
    for (i in 1 until written.size) {
      val line = acceptLink(lines.getOrNull(i), written[i].second, persona.excited) ?: continue
      linksAhead[changes[i].out.key + ">" + changes[i].into.key] = Written(line, written[i].first)
    }
    while (linksAhead.size > 6) linksAhead.remove(linksAhead.keys.first())
    android.util.Log.d("Host", "${station.id} wrote ${written.size} links in one call, ${linksAhead.size} waiting")
    return acceptLink(lines.firstOrNull(), written[0].second, persona.excited)?.let { Written(it, written[0].first) }
  }

  /** The day and month a new release came out, as words a link may use. */
  private fun releaseNames(track: Track): List<String> =
    app.experience.releaseDate(track)?.let { listOf(it.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH), it.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)) }.orEmpty()

  /**
   * News, only when it's real: on a station with news, a current headline (Pitchfork, Billboard)
   * that names the next song's artist, whole, in its title. Never two news links running. The
   * headline is the fact; the host may only say what it says.
   */
  private suspend fun news(station: Station, to: Track, previous: String): Pair<String, String>? {
    if (previous == "news" || station.id == "chill" || station.id == "goat") return null
    val artist = leadArtist(to.artist).takeIf { it.length >= 3 } ?: return null
    val named = Regex("(^|\\W)${Regex.escape(artist)}(\\W|$)", RegexOption.IGNORE_CASE)
    val headline = runCatching { app.experience.musicHeadlines() }.getOrDefault(emptyList()).firstOrNull { named.containsMatchIn(it.title) } ?: return null
    return "A headline from ${headline.source} today" to "${headline.title}. ${headline.summary.take(200)}".trim()
  }

  /**
   * At most one thing beyond the back-announce, so the talk stays light: a moment from their own
   * listening when there is one; otherwise a song's background from Last.fm (never two breaks
   * running, unless the host is a storyteller); otherwise, now and then, one Daylight feature (at most once a day, never the same one
   * twice running). [previous]: what the link before carried. Returns what it added ("moment",
   * "story", "tip:<id>" or "plain") and the facts.
   */
  private suspend fun enrich(facts: LinkFacts, from: Track, to: Track, listens: List<Listen>, now: Long, zone: java.time.ZoneId, storyteller: Boolean, previous: String, tips: Boolean): Pair<String, LinkFacts> {
    withContext(Dispatchers.Default) { listeningMoments(from, to, listens, now, zone) }.firstOrNull()?.let {
      return "moment" to facts.with("A moment from your listening: $it")
    }
    if ((storyteller || previous != "story") && app.lastFm.api.configured) {
      for (song in listOf(to, from)) {
        val text = stories.getOrPut(song.key) { runCatching { app.lastFm.api.story(leadArtist(song.artist), song.title) }.getOrNull()?.let(::firstSentences) }
        if (text != null) return "story" to facts.withSource("Background on \"${song.title}\" (from Last.fm)", text)
      }
    }
    val (at, lastTip) = app.library.setting(HOST_TIP)?.split(' ')?.let { (it.getOrNull(0)?.toLongOrNull() ?: 0L) to it.getOrNull(1) } ?: (0L to null)
    if (tips && now - at > 20 * 60 * 60 * 1000L && kotlin.random.Random.nextInt(3) == 0) {
      val (id, tip) = com.sh1vvy.daylight.next.data.HostWords.TIPS.filter { it.first != lastTip }.random()
      return "tip:$id" to facts.withSource("A Daylight feature to mention in passing", tip)
    }
    return "plain" to facts
  }

  /** A background cut to its first few sentences: enough for one detail, short enough to stay on topic. */
  private fun firstSentences(text: String, max: Int = 520): String {
    if (text.length <= max) return text
    val cut = text.take(max)
    return cut.substring(0, (cut.lastIndexOf(". ") + 1).takeIf { it > 80 } ?: cut.length).trim()
  }

  /**
   * The station opening: a hello for the time of day, which station this is and what it starts
   * with, spoken over the first song's opening as soon as it's ready. It takes the place of a link
   * at that song's end; if it can't be made in time, the host just starts at the next link.
   */
  private fun greet(station: Station, first: MediaItem) {
    // The host's on-device fallback voice comes down once, only if explicitly enabled in settings.
    if (app.phonon.enabled) app.phonon.fetch()
    greetingMediaId = first.mediaId
    hostJob =
      scope.launch {
        try {
          val listens = app.experience.listens()
          val likes = app.experience.state.value.likes
          val zone = java.time.ZoneId.systemDefault()
          val now = System.currentTimeMillis()
          if (talkLevel(station) == TALK_MUSIC) return@launch
          val track = first.queueEntry().track
          val persona = com.sh1vvy.daylight.next.data.HostWords.persona(station, station.host?.show(now, zone))
          val line =
            app.stationOpenings.take(station.id, track)?.line
              ?: app.stationOpenings.greeting(station, stationSegment(station, fast = true), track, StationListening(listens, likes, zone), now)
          val spoken = voice(line, persona) ?: run {
            greetingMediaId = null
            planLink()
            return@launch
          }
          hostSongs = 0
          hostSilent = 0
          lastWeatherAt = now
          hostEvery = station.host?.let { (it.show(now, zone)?.every ?: it.every).random() } ?: hostEvery
          hostPart = DayPart.of(hourOf(now, zone))
          voiceLane.sayNow(
            android.net.Uri.fromFile(spoken.file),
            onSpeak = { publishHostSpoken(line, spoken.name, station.name) },
          ) { engine.currentMediaItem?.mediaId == first.mediaId && localOutput() }
        } finally {
          if (greetingMediaId == first.mediaId) greetingMediaId = null
        }
      }
  }

  /** A new station starts a new log; staying on one keeps it; tuning out ends it. */
  private fun tunedTo(station: String?) {
    if (station == null) airLog = null
    // Only songs that begin from here on count. The station's own songs always arrive after it's
    // named (the service resolves a new list asynchronously), so whatever is playing at this moment
    // is still the last station's, or whatever you played before.
    else if (airLog?.station != station) airLog = com.sh1vvy.daylight.next.playback.AirLog(station, System.currentTimeMillis())
    publishAirLog()
  }

  /** A song has begun on air (and only then): it goes in the log with the time it started. */
  private fun aired(entry: QueueEntry, at: Long) {
    val log = airLog ?: return
    if (stationId == null || at < log.tunedAt) return
    val next = log.aired(com.sh1vvy.daylight.next.playback.AirSong(entry.id, entry.track.key, entry.track.title, entry.track.artist, entry.track.artwork, at))
    if (next === log) return
    airLog = next
    publishAirLog()
  }

  private fun publishAirLog(save: Boolean = true) {
    val json = airLog?.encode()
    if (json == null) extras.remove(AIR_LOG) else extras.putString(AIR_LOG, json)
    session.setSessionExtras(Bundle(extras))
    if (save) scope.launch { runCatching { app.library.setting(AIR_LOG, json.orEmpty()) } }
  }

  private fun publishHostSpoken(line: String, hostName: String, stationName: String) {
    extras.putString(HOST_LAST_LINE, line)
    extras.putString(HOST_LAST_HOST, hostName)
    extras.putString(HOST_LAST_STATION, stationName)
    extras.putLong(HOST_LAST_TIME, System.currentTimeMillis())
    session.setSessionExtras(Bundle(extras))
  }

  /** A host's line as audio, and whose voice it is (the host is whoever's voice you hear). */
  private class Spoken(val file: java.io.File, val name: String)

  /**
   * The host's line as audio. In the studio (the "eleven" setting, the default): a fixed line
   * ([keep]) from the clips that ship with the app; then ElevenLabs on the listener's own key; then
   * the show's host in their Gemini voice (on the listener's key, or the app's for
   * [com.sh1vvy.daylight.next.data.FmUsage.STUDIO_LINKS_PER_DAY] links a day); then ElevenLabs on
   * the app's key while its credits last. Phonon on the phone always catches what's left. The
   * host is whoever's voice you hear.
   */
  private suspend fun voice(line: String, persona: com.sh1vvy.daylight.next.data.HostPersona, keep: Boolean = false): Spoken? {
    val studio = (app.library.setting(HOST_VOICE)?.takeIf(String::isNotBlank) ?: DEFAULT_HOST_VOICE) == "eleven"
    val usage = app.fmUsage
    val started = System.currentTimeMillis()
    fun counted(file: java.io.File, engine: String) = file.also { if (!keep && it.lastModified() >= started - 1_000) usage.voiced(engine, line.length) }
    if (studio) {
      val hostName = persona.name ?: persona.elevenName
      if (keep) {
        app.eleven.speak(line, persona.eleven, keep = true)?.let { return Spoken(it, hostName) }
        val ownGemini = app.ownKeys.keys.value.gemini
        if (persona.gemini != null && (ownGemini.isNotBlank() || usage.studioLeft > 0)) {
          app.geminiSpeech.speak(line, ownGemini, persona.gemini, persona.delivery, keep = true)?.let { return Spoken(counted(it, "gemini"), hostName) }
        }
      }
      app.ownEleven()?.speak(line, persona.eleven)?.let { return Spoken(counted(it, "eleven"), hostName) }
      val ownGemini = app.ownKeys.keys.value.gemini
      if (persona.gemini != null && (ownGemini.isNotBlank() || usage.studioLeft > 0)) {
        app.geminiSpeech.speak(line, ownGemini, persona.gemini, persona.delivery)?.let { return Spoken(counted(it, "gemini"), hostName) }
      }
      app.eleven.speak(line, persona.eleven)?.let { return Spoken(counted(it, "eleven"), hostName) }
    }
    if (app.phonon.enabled) {
      return app.phonon.speak(line, persona.phonon, sweeper = keep)?.let { Spoken(counted(it, "phonon"), persona.name ?: persona.phononName) }
    }
    return null
  }

  /** Debug builds: the station's host (Daylight FM's when none is on) says [text] over the end of this song. */
  private fun say(text: String) {
    if (text.isBlank() || !localOutput() || crossfader.fading) return
    scope.launch {
      val station = currentStation() ?: DaylightFm.stations.first(Station::voiced)
      val spoken = voice(text, com.sh1vvy.daylight.next.data.HostWords.persona(station)) ?: return@launch
      voiceLane.sayOverTail(android.net.Uri.fromFile(spoken.file))
    }
  }

  /** The station's segment for now: what the host may say about what it's playing. */
  private suspend fun stationSegment(station: Station, fast: Boolean = false): Segment? {
    val listens = app.experience.listens()
    val likes = app.experience.state.value.likes
    val pool = app.experience.stationPool(station.source, fast = fast)
    val fresh = app.experience.stationFresh(station.source, fast = fast)
    return withContext(Dispatchers.Default) {
      station.segment(System.currentTimeMillis(), StationListening(listens, likes, java.time.ZoneId.systemDefault(), disliked.toSet(), pool, fresh))
    }
  }

  /** Tells the home-screen widgets what's playing, where it is, and whether it's liked. */
  private fun publishWidgets(playing: Boolean = widgetPlaying()) =
    com.sh1vvy.daylight.next.widget.Widgets.publish(this, widgetSnapshot(playing))

  private fun widgetPlaying() =
    engine.playWhenReady && engine.playbackState.let { it == Player.STATE_READY || it == Player.STATE_BUFFERING }

  private fun widgetSnapshot(playing: Boolean): com.sh1vvy.daylight.next.widget.WidgetSnapshot {
    val track = engine.currentMediaItem?.queueEntry()?.track
    val duration = engine.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: track?.durationMs ?: 0L
    val liked = track != null && app.experience.state.value.likes.any { it.key == track.key }
    return com.sh1vvy.daylight.next.widget.WidgetSnapshot(track, engine.currentPosition, duration, android.os.SystemClock.elapsedRealtime(), playing, liked)
  }

  fun currentStation(): Station? = stationId?.let(DaylightFm::station)

  private fun currentCustomLayout(): List<CommandButton> {
    val track = engine.currentMediaItem?.queueEntry()?.track
    val liked = track != null && app.experience.state.value.likes.any { it.key == track.key }
    return buildNotificationButtons(
      track,
      liked,
      stationId,
      getString(if (liked) R.string.unlike else R.string.like),
      getString(R.string.media_notification_dislike),
    )
  }

  fun updateNotificationLayout() {
    if (!::session.isInitialized) return
    val buttons = currentCustomLayout()
    session.setCustomLayout(buttons)
  }

  // The first save comes once a song has played long enough for YouTube's history, then every 30 s.
  private fun heardTicking() =
    scope.launch {
      if (!heardReported) {
        val ms = heardMs + if (heardSince >= 0) android.os.SystemClock.elapsedRealtime() - heardSince else 0
        delay((YOUTUBE_HISTORY_MS - ms).coerceAtLeast(0))
        saveHeard()
      }
      while (true) { delay(30_000); saveHeard() }
    }

  /** Writes how long the current listen has played. It outlives the service, like the checkpoint. */
  private fun saveHeard() {
    val play = heardPlay ?: return
    val ms = heardMs + if (heardSince >= 0) android.os.SystemClock.elapsedRealtime() - heardSince else 0
    val track = heardTrack
    // Once it counts, Last.fm hears of it after the time heard is saved (the play log is its outbox).
    val counted = track != null && !heardScrobbled && com.sh1vvy.daylight.next.data.LastFmScrobbler.counts(ms, heardDuration)
    if (counted) heardScrobbled = true
    if (track != null && !heardReported && ms >= YOUTUBE_HISTORY_MS) {
      heardReported = true
      // Into the account's YouTube Music history, as the Music website would. Not retried: a listen
      // missing there is better than one counted twice.
      app.applicationScope.launch { app.provider.reportPlayback(track) }
    }
    app.applicationScope.launch {
      runCatching { play.await()?.let { app.experience.heardFor(it, ms) } }
      if (counted) app.lastFmScrobbler.counted()
    }
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

  // In a Jam the other phone can start the music at any moment, and Android 15 only grants audio
  // focus to an app in the foreground, so the service stays there, paused or not, until you leave.
  override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
    super.onUpdateNotification(session, startInForegroundRequired || jamFollower?.active == true)
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (restored || timelineTouched) checkpoint()
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    saveHeard()
    com.sh1vvy.daylight.next.widget.Widgets.serviceAlive = false
    if (restored || timelineTouched) publishWidgets(playing = false)
    val last = checkpointSession()
    // An application-owned IO checkpoint can finish after the service's own job is cancelled.
    if (restored || timelineTouched) app.journal.offer(last)
    AirPlay.unbind()
    voiceLane.close()
    crossfader.close()
    automix.close()
    session.release()
    engine.release()
    if (engine !== local) local.release()
    scope.cancel()
    super.onDestroy()
  }

  private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
    val result = SettableFuture.create<T>()
    val job =
      scope.launch {
        try {
          result.set(block())
        } catch (e: Exception) {
          result.setException(e)
        }
      }
    result.addListener({ if (result.isCancelled) job.cancel() }, Runnable::run)
    return result
  }

  companion object {
    const val CHECKPOINT = "daylight.checkpoint"
    const val RADIO = "daylight.radio"
    /** Session extras: which queue entry [QUALITY_BITRATE] describes, and its bitrate in bps. */
    const val QUALITY_FOR = "daylight.quality.for"
    const val SLEEP = "daylight.sleep"
    /** Sets the crossfade length ([CROSSFADE_SECONDS]: seconds, 0 = off). */
    const val CROSSFADE = "daylight.crossfade"
    const val SLEEP_MINUTES = "minutes"
    /** Debug builds: speak [SAY_TEXT] over the current song's end (Daylight FM's host, on trial). */
    const val SAY = "daylight.say"
    const val SAY_TEXT = "text"
    /** Daylight FM: never play the current song on the radio again. */
    const val DISLIKE = "daylight.dislike"
    /** Setting: the songs turned down on the radio, one key per line. */
    const val STATION_DISLIKED = "station-disliked"
    /** Debug builds: jump to [TAIL_MS] before the current song's end. */
    const val TAIL = "daylight.tail"
    const val TAIL_MS = "ms"
    /** What a station on air doesn't allow: skipping and scrubbing. */
    private val OFF_AIR_ONLY =
      setOf(
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
      )
    /** Stopped longer than this, a station rejoins where it is on the air rather than where you left it. */
    private const val REJOIN_AFTER_MS = 5_000L
    /** Joined this far into a song or more: no opening over it; the host comes in at its end. */
    private const val MID_SONG_MS = 10_000L
    /** How long a song plays before it goes into the account's YouTube Music history. */
    private const val YOUTUBE_HISTORY_MS = 10_000L
    /** How far ahead of the song on air the queue holds the station's log. */
    private const val QUEUED_ON_AIR = 6
    /** Tunes into a Daylight FM station live ([TUNE_STATION]: its id). */
    const val SHUFFLE = "daylight.shuffle"
    /** In the session's extras while shuffle is on; the command's argument. */
    const val SHUFFLE_ON = "daylight.shuffle.on"
    /** With shuffle on from a page: the entry the new list starts with (the list it's for). */
    const val SHUFFLE_FOR = "daylight.shuffle.for"
    private const val SHUFFLE_ORDER = "shuffle-order"
    private const val REPEAT_KEY = "repeat-mode"
    const val TUNE = "daylight.tune"
    const val TUNE_STATION = "station"
    /** Session extras: present while Daylight FM's host is being heard. */
    const val HOST_SPEAKING = "daylight.host.speaking"
    const val HOST_LAST_LINE = "daylight.host.lastLine"
    const val HOST_LAST_HOST = "daylight.host.lastHost"
    const val HOST_LAST_STATION = "daylight.host.lastStation"
    const val HOST_LAST_TIME = "daylight.host.lastTime"
    /** Session extras and setting: the station's on-air log ([com.sh1vvy.daylight.next.playback.AirLog]). */
    const val AIR_LOG = "daylight.airLog"
    /** Setting: when the host last mentioned a Daylight feature, and which ("<epoch ms> <id>"). */
    private const val HOST_TIP = "host-tip"
    /** Setting: who reads the host's links: "eleven" (ElevenLabs, then the phone's) or "phonon" (the phone's only). */
    const val HOST_VOICE = "host-voice"
    /** Setting: whether on-device neural voice synthesis (Phonon) is permitted to run on CPU. Off by default to keep device cool. */
    const val PHONON_ENABLED = "phonon-enabled"
    private const val DEFAULT_HOST_VOICE = "eleven"
    /** Setting: how much Daylight FM's hosts talk across all voiced stations. */
    const val FM_TALK = "fm-talk"
    /** Setting, per station ("fm-talk:<id>"): how much its host talks. */
    fun talkKey(stationId: String) = "fm-talk:$stationId"
    const val TALK_USUAL = "usual"
    const val TALK_LESS = "less"
    const val TALK_MUSIC = "music"
    /** A link is voiced this long before its change: late enough that a skip costs nothing, early enough to be ready. */
    private const val VOICE_AHEAD_MS = 45_000L
    /** Links written in one model call: this change's and the next ones'. */
    private const val LINKS_AHEAD = 3
    /** How long a station's songs overlap at a change, with crossfade off. */
    private const val STATION_BLEND_SECONDS = 5
    /** Setting: crossfade overlap in seconds (0 = off, default 6). */
    const val CROSSFADE_SECONDS = "crossfade-seconds"
    /** Turns Automix on or off and sets its style ([AUTOMIX_ON], [AUTOMIX_STYLE], [AUTOMIX_VOCALS]). */
    const val AUTOMIX = "daylight.automix"
    /** Settings, and the same names in [AUTOMIX]'s arguments. */
    const val AUTOMIX_ON = "automix"
    const val AUTOMIX_STYLE = "automix-style"
    const val AUTOMIX_VOCALS = "automix-vocals"
    /** The coming Automix change on the song playing (session extras): which song, and from/to (ms). */
    const val AUTOMIX_FOR = "daylight.automix.for"
    const val AUTOMIX_FROM = "daylight.automix.from"
    const val AUTOMIX_TO = "daylight.automix.to"

    fun styleOf(name: String?): com.sh1vvy.daylight.core.automix.AutomixStyle =
      com.sh1vvy.daylight.core.automix.AutomixStyle.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: com.sh1vvy.daylight.core.automix.AutomixStyle.GENTLE
    /** Session extras: when the sleep timer pauses (epoch ms), -1 at the song's end; absent when off. */
    const val SLEEP_AT = "daylight.sleep.at"
    private const val SLEEP_FADE_MS = 8_000L
    const val QUALITY_BITRATE = "daylight.quality.bitrate"
  }
}
