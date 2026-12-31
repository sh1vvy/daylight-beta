// Copyright (C) 2026 sh1vvy. Daylight adapter; NewPipeExtractor retains its GPLv3 license.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory

class YouTubeProvider : MusicProvider {
  override val id = "youtube"
  private val resolveLane = Semaphore(4)
  private val resolveScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
  private val resolving = mutableMapOf<String, kotlinx.coroutines.Deferred<PlayableStream>>()
  private val searchLane = Semaphore(2)
  private val catalog by lazy { YouTubeCatalog() }
  private val streams =
    object : LinkedHashMap<String, PlayableStream>(24, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlayableStream>?) =
        size > 24
    }

  /**
   * The signed-in web session typed searches and Premium stream lookups use; null (signed out, or
   * no web session) searches signed out and plays the free streams.
   */
  @Volatile var account: (suspend () -> CatalogAuth.Cookie?)? = null

  /** Unscrambles Premium stream URLs; without one every song plays the free stream. */
  @Volatile var solver: StreamSolver? = null

  // History pings from player answers already fetched (the Premium lookup), so a song that played
  // Premium audio needs no second request to be reported.
  private val tracking =
    object : LinkedHashMap<String, String>(16, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 16
    }

  /**
   * Puts [track] in the signed-in account's YouTube Music history, as playing it on the Music
   * website would. False when there's no web session to report to (signed out, or signed in only
   * through Google's limited grant) or YouTube didn't take it.
   */
  suspend fun reportPlayback(track: Track): Boolean {
    if (track.provider != id) return false
    val auth = account?.invoke() ?: return false
    val videoId = track.sourceId
    return try {
      val url =
        synchronized(tracking) { tracking.remove(trackingKey(auth, videoId)) }
          ?: YouTubeCatalog.playbackUrl(catalog.player(videoId, null, auth))
          ?: return false
      catalog.reportPlayback(url, auth)
      true
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      false
    }
  }

  /** Pre-fetches the player script and prepares [solver] in the background on startup. */
  fun warm() {
    resolveScope.async {
      runCatching {
        val solver = solver ?: return@async
        val auth = account?.invoke() ?: return@async
        if ((notPremium[accountKey(auth)] ?: 0) > System.currentTimeMillis()) return@async
        val script = catalog.playerScript() ?: return@async
        solver.timestamp(script) { catalog.playerSource(script) }
        prepared(solver, script).await()
      }
    }
  }

  /** Songs cached with a Premium stream, and those whose Premium stream was refused. */
  private val premium = mutableSetOf<String>()
  private val premiumRefused = mutableSetOf<String>()
  @Volatile private var premiumPausedUntil = 0L
  private var preparing: Pair<String, kotlinx.coroutines.Deferred<Unit>>? = null
  /** Accounts found not to be Premium, until when. */
  private val notPremium = java.util.concurrent.ConcurrentHashMap<String, Long>()
  @Volatile private var preparingFailedUntil = 0L

  init {
    initialize()
  }

  override suspend fun search(query: String): List<Track> = searchDetailed(query).tracks

  override suspend fun searchDetailed(query: String): SearchResponse =
    searchLane.withPermit { catalog.searchMusic(query, account?.invoke()) }

  override suspend fun catalogTrack(track: Track): Track? = catalog.catalogTrack(track)

  /** A song or music video by the id a Daylight link carries (see [YouTubeCatalog.sharedTrack]). */
  suspend fun sharedTrack(id: String): Track? = catalog.sharedTrack(id)

  override suspend fun resolve(track: Track, refresh: Boolean): PlayableStream {
    require(track.provider == id && VIDEO_ID.matches(track.sourceId))
    if (!track.isPlayableMusic) throw java.io.IOException("This item is not verified YouTube Music catalog music")
    val now = System.currentTimeMillis()
    // Asked again after a refusal (403/410): a Premium stream that won't play is set aside for the
    // free one, and after a few refusals the signed-in path rests for a while.
    if (refresh && synchronized(premium) { premium.remove(track.key) }) {
      val refused = synchronized(premium) { premiumRefused.add(track.key); premiumRefused.size }
      if (refused % PREMIUM_REFUSALS == 0) premiumPausedUntil = now + PREMIUM_PAUSE_MS
    }
    synchronized(streams) { streams[track.key] }
      ?.takeIf { !refresh && it.expiresAtMs > now + 60_000 }
      ?.let { return it }
    // One lookup per song at a time, shared by everyone asking (playback and prefetch); different
    // songs resolve side by side, a few at once.
    val lookup =
      synchronized(resolving) {
        resolving[track.key]?.takeIf { !refresh }
          ?: resolveScope.async { resolveLane.withPermit { extract(track) } }.also { resolving[track.key] = it }
      }
    try {
      return lookup.await()
    } finally {
      synchronized(resolving) { if (resolving[track.key] === lookup && lookup.isCompleted) resolving.remove(track.key) }
    }
  }

  private suspend fun extract(track: Track): PlayableStream =
    premiumStream(track) ?: freeStream(track)

  /**
   * Premium audio through the account's own web session, or null to play the free stream: signed
   * out, not Premium (nothing above the free bitrate is offered), refused before, or any failure.
   */
  private suspend fun premiumStream(track: Track): PlayableStream? {
    if (System.currentTimeMillis() < premiumPausedUntil) return null
    if (synchronized(premium) { track.key in premiumRefused }) return null
    val solver = solver ?: return null
    val auth = account?.invoke() ?: return null
    val who = accountKey(auth)
    if ((notPremium[who] ?: 0) > System.currentTimeMillis()) return null
    return try {
      withTimeout(PREMIUM_LOOKUP_MS) {
        val id = track.sourceId
        val script = catalog.playerScript() ?: return@withTimeout null
        val timestamp = solver.timestamp(script) { catalog.playerSource(script) }
        val answer = catalog.player(id, timestamp, auth)
        YouTubeCatalog.playbackUrl(answer)?.let { url -> synchronized(tracking) { tracking[trackingKey(auth, id)] = url } }
        val format = PremiumAudio.best(answer)
        // A playable song offered nothing above the free stream: the account isn't Premium, so its
        // songs skip this lookup for a while (and never start the solver).
        if (format == null && answer.getObject("playabilityStatus")?.getString("status") == "OK") {
          notPremium[who] = System.currentTimeMillis() + NOT_PREMIUM_MS
        }
        format ?: return@withTimeout null
        prepared(solver, script).await()
        val cipher = if (format.url == null) PremiumAudio.cipher(format.cipher.orEmpty()) ?: return@withTimeout null else null
        val base = format.url ?: cipher!!.url
        val solved = solver.solve(script, cipher?.signature, PremiumAudio.n(base))
        val url = PremiumAudio.unscrambled(base, cipher, solved) ?: return@withTimeout null
        PlayableStream(
          url,
          mapOf("User-Agent" to YouTubeCatalog.USER_AGENT, "Origin" to MUSIC_ORIGIN, "Referer" to "$MUSIC_ORIGIN/"),
          expiry(url, System.currentTimeMillis()),
          format.mimeType,
          format.bitrate,
        ).also {
          synchronized(premium) { premium.add(track.key) }
          synchronized(streams) { streams[track.key] = it }
        }
      }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      if (cancelled is kotlinx.coroutines.TimeoutCancellationException) null else throw cancelled
    } catch (_: Exception) {
      null
    }
  }

  /**
   * The player script made ready once and shared. It carries on past a song's lookup timeout, so a
   * slow first preparation still serves the songs after; a failed one is tried again after a rest.
   */
  private fun prepared(solver: StreamSolver, script: String): kotlinx.coroutines.Deferred<Unit> =
    synchronized(premium) {
      val current = preparing
      val failed = current?.second?.takeIf { it.isCompleted }?.getCompletionExceptionOrNull() != null
      if (current != null && current.first == script && (!failed || System.currentTimeMillis() < preparingFailedUntil)) {
        return current.second
      }
      resolveScope
        .async { solver.prepare(script) }
        .also { job ->
          preparing = script to job
          job.invokeOnCompletion { if (it != null) preparingFailedUntil = System.currentTimeMillis() + PREMIUM_PAUSE_MS }
        }
    }

  private suspend fun freeStream(track: Track): PlayableStream =
    withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      // Only the audio formats are needed, not the full page info (related videos and the rest).
      val candidates = runInterruptible {
        val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=${track.sourceId}")
        extractor.fetchPage()
        extractor.audioStreams.filter { it.isUrl && it.content.startsWith("https://") }
      }
      // Opus first: at the same bitrate it holds more of the music than AAC, and YouTube's AAC 128
      // can edge past its Opus on average bitrate alone.
      val opus = { it: org.schabi.newpipe.extractor.stream.AudioStream -> it.format == org.schabi.newpipe.extractor.MediaFormat.WEBMA_OPUS }
      val audio =
        candidates.filter { it.averageBitrate in 1..160 }.maxWithOrNull(compareBy(opus, { it.averageBitrate }))
          ?: candidates.minByOrNull { it.averageBitrate }
          ?: throw java.io.IOException("No supported audio stream is available")
      PlayableStream(
        audio.content,
        mapOf("User-Agent" to USER_AGENT),
        expiry(audio.content, now),
        audio.format?.mimeType,
        audio.averageBitrate.coerceAtLeast(0) * 1000,
      ).also {
        synchronized(premium) { premium.remove(track.key) }
        synchronized(streams) { streams[track.key] = it }
      }
    }

  /** When a stream URL stops working, from its `expire=` parameter; ten minutes if it has none. */
  private fun expiry(url: String, now: Long): Long =
    URI(url)
      .rawQuery
      ?.split('&')
      ?.firstOrNull { it.startsWith("expire=") }
      ?.substringAfter('=')
      ?.toLongOrNull()
      ?.times(1000) ?: (now + 10 * 60_000)

  suspend fun artistImage(name: String): String? =
    searchLane.withPermit {
      runInterruptible(Dispatchers.IO) {
        val extractor =
          ServiceList.YouTube.getSearchExtractor(
            name,
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS),
            "",
          )
        extractor.fetchPage()
        val normalize: (String) -> String = {
          it.lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit)
        }
        extractor.initialPage.items
          .filterIsInstance<org.schabi.newpipe.extractor.channel.ChannelInfoItem>()
          .firstOrNull { normalize(it.name) == normalize(name) }
          ?.thumbnails
          ?.let(::bestArtwork)
      }
    }

  companion object {
    private const val MUSIC_ORIGIN = "https://music.youtube.com"
    /** Past this, the song plays the free stream rather than wait longer to start. */
    private const val PREMIUM_LOOKUP_MS = 4_000L
    private const val PREMIUM_REFUSALS = 3
    private const val PREMIUM_PAUSE_MS = 30 * 60_000L
    private const val NOT_PREMIUM_MS = 6 * 60 * 60_000L

    private fun trackingKey(auth: CatalogAuth.Cookie, videoId: String) = "${accountKey(auth)}|$videoId"

    /** One Google sign-in and profile; SAPISID stays put while the session's other cookies turn over. */
    private fun accountKey(auth: CatalogAuth.Cookie): String =
      "${auth.authUser}|${auth.channel}|" +
        Regex("(?:^|;\\s*)SAPISID=([^;]+)").find(auth.value)?.groupValues?.get(1)?.hashCode()

    // Music thumbnails can omit pixel dimensions; the SDK's resolution tier still
    // distinguishes a full cover from the tiny list thumbnail.
    internal fun bestArtwork(images: List<Image>): String? =
      images
        .asReversed()
        .maxWithOrNull(
          compareBy<Image> {
              when (it.estimatedResolutionLevel) {
                Image.ResolutionLevel.HIGH -> 3
                Image.ResolutionLevel.MEDIUM -> 2
                Image.ResolutionLevel.LOW -> 1
                else -> 0
              }
            }
            .thenBy { maxOf(it.height, it.width) }
        )
        ?.url

    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private const val USER_AGENT =
      "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
    @Volatile private var initialized = false

    @Synchronized
    private fun initialize() {
      if (initialized) return
      val client =
        OkHttpClient.Builder()
          .connectTimeout(12, TimeUnit.SECONDS)
          .readTimeout(25, TimeUnit.SECONDS)
          .callTimeout(35, TimeUnit.SECONDS)
          .build()
      NewPipe.init(
        object : Downloader() {
          override fun execute(request: Request): Response {
            val builder =
              okhttp3.Request.Builder().url(request.url()).header("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
              builder.removeHeader(name)
              values.forEach { builder.addHeader(name, it) }
            }
            val body = request.dataToSend()?.toRequestBody()
            builder.method(request.httpMethod(), body)
            return client.newCall(builder.build()).execute().use { response ->
              Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body?.string().orEmpty(),
                response.request.url.toString(),
              )
            }
          }
        },
        Localization("en", "US"),
        ContentCountry("US"),
      )
      initialized = true
    }

    internal fun sourceId(url: String): String? =
      runCatching {
          val uri = URI(url)
          val value =
            if (uri.host == "youtu.be") uri.path.trim('/')
            else uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.substringAfter('=')
          value?.takeIf(VIDEO_ID::matches)
        }
        .getOrNull()
  }
}
