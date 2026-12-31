// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.app.Application
import android.content.ComponentCallbacks2
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import okio.Path.Companion.toOkioPath
import com.sh1vvy.daylight.next.data.LibraryStore
import com.sh1vvy.daylight.youtube.YouTubeProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

class DaylightApp : Application(), SingletonImageLoader.Factory {
  /**
   * Artwork stays: a large decoded-image memory cache so pages coming back are already drawn, and
   * a 512 MB disk cache so covers seen once never download again.
   */
  override fun newImageLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
      .memoryCache { MemoryCache.Builder().maxSizePercent(context, .3).build() }
      .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("image_cache").toOkioPath()).maxSizeBytes(512L * 1024 * 1024).build() }
      .build()

  /**
   * Gives memory back when Android asks. Hidden or short on memory: half of Coil's decoded images go.
   * In the background or worse: all of them, and our blurred copies. The disk cache stays, so
   * everything comes back without downloading again.
   */
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    @Suppress("DEPRECATION")
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> releaseImages()
      level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ->
        SingletonImageLoader.get(this).memoryCache?.let { it.trimToSize(it.maxSize / 2) }
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onLowMemory() {
    @Suppress("DEPRECATION")
    super.onLowMemory()
    releaseImages()
  }

  private fun releaseImages() {
    SingletonImageLoader.get(this).memoryCache?.clear()
    com.sh1vvy.daylight.next.design.dropSoftCovers()
    dropAcrylicFields()
  }

  val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val notices = Channel<String>(Channel.BUFFERED)
  val messages = notices.receiveAsFlow()

  fun notify(message: String) {
    notices.trySend(message)
  }

  val library by lazy { LibraryStore(this) }
  /** Media3's own bookkeeping (cache and download indexes), one database for all of it. */
  val mediaDatabase by lazy { com.sh1vvy.daylight.next.playback.mediaDatabase(this) }
  val audioBuffer by lazy { com.sh1vvy.daylight.next.playback.AudioBuffer(this, mediaDatabase, applicationScope) }
  /** Whether the phone is online; offline, the app keeps to the songs on the phone. */
  val connection by lazy { com.sh1vvy.daylight.next.data.Connection(this, applicationScope) }
  /** Songs kept on the phone. Opens the disk, so first touch it off the main thread. */
  /** The quality tier and the add-ons the listener installed; none come with Daylight. */
  val sound by lazy { com.sh1vvy.daylight.next.playback.Sound(this, okhttp3.OkHttpClient()) }
  internal val equalizer by lazy { com.sh1vvy.daylight.next.playback.Equalizer(this) }
  val downloads by lazy { com.sh1vvy.daylight.next.playback.Downloads(this, mediaDatabase, provider, sound, applicationScope) }
  /** [downloads], once it has opened off the main thread. */
  val downloadsReady = CompletableDeferred<com.sh1vvy.daylight.next.playback.Downloads>()
  val journal by lazy {
    com.sh1vvy.daylight.core.SessionJournal(applicationScope, library::saveSession) {
      notify("Playback could not be saved. Check available storage.")
    }
  }
  val provider by lazy { YouTubeProvider() }
  val googleAuthorization by lazy { com.sh1vvy.daylight.next.auth.GoogleAuthorization(this) }
  val importLeftovers by lazy { com.sh1vvy.daylight.next.data.ImportLeftovers(filesDir.resolve("import-leftovers")) }
  val playlistCovers by lazy { com.sh1vvy.daylight.next.data.PlaylistCovers(filesDir.resolve("playlist-covers")) }
  /** Your data as one file, to a file you pick or to your Google Drive. */
  val backup by lazy { com.sh1vvy.daylight.next.data.Backup(this, library) }
  val driveBackup by lazy { com.sh1vvy.daylight.next.data.DriveBackup(this, backup, okhttp3.OkHttpClient()) }
  val spotify by lazy {
    com.sh1vvy.daylight.next.data.SpotifyAccount(
      com.sh1vvy.daylight.youtube.SpotifyApi(BuildConfig.SPOTIFY_CLIENT_ID, SPOTIFY_REDIRECT),
      com.sh1vvy.daylight.next.data.SpotifyVault(this),
      applicationScope,
      ::notify,
    )
  }
  val lastFm by lazy {
    com.sh1vvy.daylight.next.data.LastFmAccount(
      com.sh1vvy.daylight.next.data.LastFm(BuildConfig.LASTFM_KEY) { gate.lastFmSignature(it) },
      com.sh1vvy.daylight.next.data.LastFmVault(this),
      applicationScope,
      ::notify,
      // Back to Daylight once Last.fm approves; clears the sign-in tab that sits above it.
      bringBack = {
        startActivity(
          android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
      },
    )
  }
  // Last.fm's copy of the user's history lives in the cache: clearing it only means re-importing.
  val lastFmCache by lazy { com.sh1vvy.daylight.next.data.LastFmCache(this) }
  val lastFmHistory by lazy {
    com.sh1vvy.daylight.next.data.LastFmHistory(lastFm, lastFmCache, applicationScope) { com.sh1vvy.daylight.next.data.LastFmWork.schedule(this) }
  }
  val lastFmScrobbler by lazy {
    com.sh1vvy.daylight.next.data.LastFmScrobbler(lastFm, library, applicationScope) { com.sh1vvy.daylight.next.data.LastFmWork.schedule(this) }
  }
  /** Your line to a Jam. The listening service follows it; the app starts, joins and leaves. */
  val jamSeats by lazy { com.sh1vvy.daylight.next.jam.PrefsJamSeats(this) }
  val jam by lazy {
    com.sh1vvy.daylight.next.jam.JamClient(
      jamSeats,
      applicationScope,
      localNow = android.os.SystemClock::elapsedRealtime,
    )
  }
  internal val stationOpenings by lazy { com.sh1vvy.daylight.next.data.StationOpenings(this) }
  internal val newsDesk by lazy { com.sh1vvy.daylight.next.data.NewsDesk(this) }
  internal val sharedAir by lazy { com.sh1vvy.daylight.next.data.SharedAir(this, gate) }
  /** The way into Daylight's own accounts: no keys ship in the app (see [com.sh1vvy.daylight.next.data.Gate]). */
  internal val gate by lazy { com.sh1vvy.daylight.next.data.Gate(this) }
  /** Daylight's own share links: songs by id, playlists as snapshots on Daylight's server. */
  internal val shares by lazy { com.sh1vvy.daylight.next.data.Shares(this, gate) }
  internal val sharedHost by lazy { com.sh1vvy.daylight.next.data.SharedHost(this) }
  /** Daylight FM's stations on the air: each one's programme, an hour ahead. */
  internal val broadcast by lazy { com.sh1vvy.daylight.next.playback.Broadcast(this) }
  /** The clips that ship with the app and, in Daylight's own builds only, ElevenLabs on its account. */
  internal val eleven by lazy { com.sh1vvy.daylight.next.playback.ElevenLabsVoice(this, "", BuildConfig.ELEVENLABS_VOICE, gate.takeIf { BuildConfig.FAMILY_BUILD }) }
  /** Keys a listener brings for the hosts, and what the hosts used today. */
  internal val ownKeys by lazy { com.sh1vvy.daylight.next.data.OwnKeys(this) }
  internal val fmUsage by lazy { com.sh1vvy.daylight.next.data.FmUsage(this) }
  internal val geminiSpeech by lazy { com.sh1vvy.daylight.next.playback.GeminiSpeech(this) }
  private var ownEleven: com.sh1vvy.daylight.next.playback.ElevenLabsVoice? = null

  /** ElevenLabs on the listener's own key, when they've given one. */
  internal fun ownEleven(): com.sh1vvy.daylight.next.playback.ElevenLabsVoice? {
    val key = ownKeys.keys.value.eleven.takeIf(String::isNotBlank) ?: return null
    return synchronized(this) {
      ownEleven?.takeIf { it.key == key } ?: com.sh1vvy.daylight.next.playback.ElevenLabsVoice(this, key, BuildConfig.ELEVENLABS_VOICE).also { ownEleven = it }
    }
  }

  /** The key the hosts' words are written with: the listener's own; blank goes through the [gate]. */
  internal val hostWordsKey: String
    get() = ownKeys.keys.value.gemini

  /** Lyrics, shared by the player and the radio (which times its talk around the singing). */
  internal val lyrics by lazy {
    com.sh1vvy.daylight.lyrics.LyricsChain(
      listOf(
        com.sh1vvy.daylight.lyrics.AppleLyrics(),
        com.sh1vvy.daylight.lyrics.BetterLyrics(),
        com.sh1vvy.daylight.lyrics.KuGouLyrics(),
        com.sh1vvy.daylight.lyrics.LrcLibLyrics(),
        com.sh1vvy.daylight.youtube.YouTubeLyrics(),
      )
    )
  }
  internal val phonon by lazy { com.sh1vvy.daylight.next.playback.PhononVoice(this, applicationScope) }

  /**
   * Pre-warms a station's opening seed song: resolves its stream (or lossless add-on match) and
   * caches the first 512 KB into [audioBuffer] so playback starts immediately at 0 ms.
   */
  @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
  suspend fun warmSeedSong(track: com.sh1vvy.daylight.core.Track) {
    if (track.provider != provider.id || !track.isPlayableMusic || downloads.has(track.key)) return
    if (sound.state.value.lossless && sound.choose(track, com.sh1vvy.daylight.next.playback.Sound.Purpose.STREAM) != null) return
    val cacheKey = "daylight://${track.provider}/${track.sourceId}"
    val warmBytes = 512L * 1024
    val cache = audioBuffer.get()
    if (cache.isCached(cacheKey, 0L, warmBytes)) return
    // Not a refresh: to the provider that means the last stream was refused.
    val stream = provider.resolve(track, false)
    val http =
      androidx.media3.datasource.DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(12_000)
        .setDefaultRequestProperties(stream.headers)
    val source =
      androidx.media3.datasource.cache.CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(http)
        .createDataSource()
    val spec =
      androidx.media3.datasource.DataSpec.Builder()
        .setUri(android.net.Uri.parse(stream.url))
        .setKey(cacheKey)
        .setPosition(0L)
        .setLength(warmBytes)
        .build()
    androidx.media3.datasource.cache.CacheWriter(source, spec, null, null).cache()
    android.util.Log.d("Station", "warmed seed song: ${track.title} by ${track.artist}")
  }
  val catalog by lazy { com.sh1vvy.daylight.youtube.YouTubeCatalog() }
  private val artistCatalog by lazy { com.sh1vvy.daylight.youtube.YouTubeArtistCatalog() }
  val experience by lazy {
    com.sh1vvy.daylight.next.data.ExperienceRepository(
      library,
      com.sh1vvy.daylight.next.data.AccountVault(this),
      catalog,
      applicationScope,
      authorize = googleAuthorization::resolve,
      invalidateAuthorization = googleAuthorization::invalidate,
      clearAuthorization = googleAuthorization::forget,
      notice = ::notify,
      catalogTrack = provider::catalogTrack,
      artistSongs = { artist ->
        val id = artist.browseId ?: return@ExperienceRepository emptyList()
        artistCatalog.profile(id, artist.title).tracks
      },
    )
  }

  override fun onCreate() {
    super.onCreate()
    com.sh1vvy.daylight.next.data.HomeWords.gate = gate
    com.sh1vvy.daylight.next.data.HomeWords.allowed = { fmUsage.wordsLeft }
    runCatching { filesDir.resolve("models/llm").deleteRecursively() }
    // Premium accounts stream Premium audio; everyone else, and any failure, gets the free stream.
    provider.account = { experience.playbackAuth() }
    provider.solver = com.sh1vvy.daylight.next.playback.WebStreamSolver(this, applicationScope)
    lastFmHistory.start()
    applicationScope.launch(Dispatchers.IO) { downloadsReady.complete(downloads.also { it.start() }) }
    connection.start()
    appUpdates?.started(this)
    // Opened now rather than at the first song, so what it holds is listed for offline listening.
    applicationScope.launch(Dispatchers.IO) { audioBuffer.get() }
    // Every play Last.fm hasn't had (from before it was connected, while it wasn't, or offline)
    // goes whenever it's connected.
    lastFmScrobbler.start()
    applicationScope.launch {
      try {
        experience.initialize()
        provider.warm()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        notify("Your library could not be opened. It has not been reset.")
      }
    }
    getSystemService(android.net.ConnectivityManager::class.java)
      .registerDefaultNetworkCallback(
        object : android.net.ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: android.net.Network) {
            applicationScope.launch {
              delay(1_000)
              if (experience.state.value.ready && !experience.state.value.welcome)
                experience.refresh(automatic = true)
            }
          }
        }
      )
  }
}

/** Where Spotify sends the sign-in back; registered on the Spotify app and in the manifest. */
internal const val SPOTIFY_REDIRECT = "daylight://spotify-callback"
