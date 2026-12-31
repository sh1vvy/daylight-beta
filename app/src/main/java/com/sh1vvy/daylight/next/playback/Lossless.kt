// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.sh1vvy.daylight.addons.AddonFailure
import com.sh1vvy.daylight.addons.AddonManifest
import com.sh1vvy.daylight.addons.HttpAddon
import com.sh1vvy.daylight.core.FlacHeader
import com.sh1vvy.daylight.core.LosslessMatcher
import com.sh1vvy.daylight.core.LosslessQuality
import com.sh1vvy.daylight.core.LosslessQuery
import com.sh1vvy.daylight.core.LosslessStream
import com.sh1vvy.daylight.core.MusicProvider
import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.StreamDelivery
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackMatch
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** How far up playback and downloads reach. Anything above Standard needs an add-on. */
enum class SoundTier(val title: String, val quality: LosslessQuality?) {
  STANDARD("Standard", null),
  LOSSLESS("Lossless", LosslessQuality.CD),
  HI_RES("Hi-Res", LosslessQuality.MAX),
}

data class SoundState(val tier: SoundTier = SoundTier.STANDARD, val addons: List<AddonManifest> = emptyList()) {
  /** Lossless is asked for and there's somewhere to get it. */
  val lossless: Boolean
    get() = tier.quality != null && addons.isNotEmpty()
}

/** A song an add-on has, checked: Daylight's match test passed and the file's header was read. */
data class LosslessChoice(
  val source: String,
  val matchId: String,
  val quality: LosslessQuality,
  val stream: LosslessStream,
  val header: FlacHeader,
) {
  /** The recording and its audio, so a refreshed link to the same file is the same download. */
  val identity: String
    get() = "addon:$source:$matchId:${header.md5}"

  fun playable() =
    PlayableStream(stream.url, stream.headers, stream.expiresAtMs, "audio/flac", 0, identity, header.label)
}

/**
 * Lossless from the add-ons the listener installed (none come with Daylight). For each song it asks
 * each add-on in turn, holds the answer to [LosslessMatcher] and the file to its FLAC header, and
 * otherwise leaves the song to YouTube. Streaming waits only on unmetered networks and for a few
 * seconds; downloads take longer and use any network.
 *
 * Playback holds each song to one source for as long as the app runs ([pin]): Media3 keeps a song's
 * decoder across seeks, so a song that started as FLAC never continues as Opus, or the reverse.
 */
class Sound internal constructor(
  private val client: OkHttpClient,
  initial: SoundState,
  private val save: (SoundState) -> Unit,
  private val metered: () -> Boolean,
) {
  constructor(context: Context, client: OkHttpClient) : this(
    client = client,
    initial = load(context.applicationContext.getSharedPreferences("sound", Context.MODE_PRIVATE)),
    save = { state ->
      context.applicationContext.getSharedPreferences("sound", Context.MODE_PRIVATE)
        .edit()
        .putString(TIER, state.tier.name)
        .putString(ADDONS, encode(state.addons))
        .apply()
    },
    metered = {
      context.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
    },
  )

  private val _state = MutableStateFlow(initial)
  val state: StateFlow<SoundState> = _state
  private var sources: List<HttpAddon> = _state.value.addons.map { HttpAddon(it, client) }
  private val probes = client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()

  private data class Memo(val choice: LosslessChoice?, val until: Long)
  private val memos = object : LinkedHashMap<String, Memo>(64, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Memo>?) = size > 256
  }
  private val lookups = HashMap<String, Mutex>()

  /** A playing song's source: a checked lossless file, or YouTube (null). */
  private class Pin(@Volatile var choice: LosslessChoice?)
  private val pins = object : LinkedHashMap<String, Pin>(64, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pin>?) = size > 512
  }

  enum class Purpose(val budgetMs: Long) { STREAM(6_000), DOWNLOAD(25_000) }

  fun setTier(tier: SoundTier) {
    changed { it.copy(tier = tier) }
  }

  /** Installs the add-on at [pasted]; returns why not, in words, or null once it's in. */
  suspend fun install(pasted: String): String? =
    try {
      val manifest = HttpAddon.install(pasted, client)
      changed { state ->
        val next = state.addons.filterNot { it.id == manifest.id } + manifest
        val tier = if (state.addons.isEmpty() && state.tier == SoundTier.STANDARD) SoundTier.LOSSLESS else state.tier
        state.copy(tier = tier, addons = next)
      }
      null
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: AddonFailure) {
      failure.message ?: "That add-on couldn't be added"
    }

  fun remove(id: String) =
    changed { state ->
      val next = state.addons.filterNot { it.id == id }
      state.copy(tier = if (next.isEmpty()) SoundTier.STANDARD else state.tier, addons = next)
    }

  private fun changed(change: (SoundState) -> SoundState) {
    _state.update(change)
    val now = _state.value
    sources = now.addons.map { HttpAddon(it, client) }
    save(now)
    // A new tier or source decides songs afresh from their next start.
    synchronized(memos) { memos.clear() }
    synchronized(pins) { pins.clear() }
  }

  /** The checked lossless copy of [track] for [purpose], or null to use YouTube. */
  suspend fun choose(track: Track, purpose: Purpose): LosslessChoice? {
    val now = _state.value
    val quality = now.tier.quality ?: return null
    if (sources.isEmpty() || !track.isCatalogAudio) return null
    if (purpose == Purpose.STREAM && metered()) return null
    val key = "${track.key}|${now.tier}"
    synchronized(memos) { memos[key] }?.takeIf { it.until > System.currentTimeMillis() }?.let { return it.choice }
    val gate = synchronized(lookups) { lookups.getOrPut(key) { Mutex() } }
    return gate.withLock {
      synchronized(memos) { memos[key] }?.takeIf { it.until > System.currentTimeMillis() }?.let { return@withLock it.choice }
      var failed = false
      var finished = false
      val found =
        withTimeoutOrNull(purpose.budgetMs) {
          sources.firstNotNullOfOrNull { source ->
            try {
              find(source, track, quality)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              failed = true
              null
            }
          }.also { finished = true }
        }
      // A miss is remembered for a while; a failure (a timeout, a source down) isn't.
      val now = System.currentTimeMillis()
      val until =
        when {
          found != null -> found.stream.expiresAtMs.takeIf { it > 0 }?.minus(60_000) ?: (now + 10 * 60_000)
          failed || !finished -> 0
          else -> now + MISS_MS
        }
      if (until > now) synchronized(memos) { memos[key] = Memo(found, until) }
      found
    }
  }

  /** Forgets [track]'s lossless answer, after its link was refused. */
  fun forget(track: Track) = synchronized(memos) { memos.keys.removeAll { it.startsWith(track.key + "|") } }

  private suspend fun find(source: HttpAddon, track: Track, quality: LosslessQuality): LosslessChoice? {
    val query = LosslessQuery.of(track, quality).copy(maxSampleRateHz = quality.maxRate, maxBitDepth = quality.maxDepth)
    val candidates = source.matches(query).filter { LosslessMatcher.accepts(query, it) }.take(2)
    if (candidates.isEmpty()) return null
    var lastError: Exception? = null
    for (match in candidates) {
      try {
        val stream = source.stream(match.id, quality) ?: continue
        if (stream.delivery != StreamDelivery.FILE || stream.codec != "flac") continue
        val header = probe(stream) ?: continue
        val enforcesCeiling = source.protocol == AddonManifest.Protocol.DAYLIGHT || quality != LosslessQuality.CD
        if (enforcesCeiling && (header.bitDepth > quality.maxDepth || header.sampleRateHz > quality.maxRate)) continue
        if (header.bitDepth > 32 || header.sampleRateHz > 192_000) continue
        if (track.durationMs > 0 && abs(header.durationMs - track.durationMs) > TrackMatch.SAME_MASTER_SECONDS * 1000) continue
        return LosslessChoice(source.id, match.id, quality, stream, header)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        lastError = error
      }
    }
    if (lastError != null) throw lastError
    return null
  }

  /** The file's own FLAC header, read from its first bytes; null when it isn't FLAC. */
  private suspend fun probe(stream: LosslessStream): FlacHeader? {
    suspend fun range(from: Long, length: Int): ByteArray =
      runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url(stream.url).header("Range", "bytes=$from-${from + length - 1}")
        stream.headers.forEach { (name, value) -> request.header(name, value) }
        probes.newCall(request.build()).execute().use { response ->
          if (response.code != 206 && response.code != 200) throw IOException("The stream answered HTTP ${response.code}")
          if (response.code == 200 && from > 0) throw IOException("The stream doesn't serve ranges")
          val source = response.body?.source() ?: throw IOException("The stream was empty")
          source.request(length.toLong())
          source.buffer.readByteArray(minOf(length.toLong(), source.buffer.size))
        }
      }
    val head = range(0, PROBE_BYTES)
    val start = FlacHeader.start(head) ?: return null
    val bytes = if (start + FlacHeader.MIN_BYTES <= head.size) head.copyOfRange(start.toInt(), head.size) else range(start, FlacHeader.MIN_BYTES)
    return FlacHeader.read(bytes)
  }

  /**
   * The source [track] plays from, decided the first time it's opened and kept: a lossless choice,
   * or null for YouTube. [decide] runs only for a song not yet pinned.
   */
  fun pinned(track: Track, decide: () -> LosslessChoice?): LosslessChoice? {
    synchronized(pins) { pins[track.key] }?.let { return it.choice }
    val choice = decide()
    return synchronized(pins) { pins.getOrPut(track.key) { Pin(choice) } }.choice
  }

  /** The lossless choice already pinned for [track] in this playback session, or null. */
  fun pinnedChoice(track: Track): LosslessChoice? = synchronized(pins) { pins[track.key]?.choice }

  /** From now on [track] plays from YouTube (its lossless file failed before playing a byte). */
  fun pinYouTube(track: Track) = synchronized(pins) { pins[track.key] = Pin(null) }

  /** [choice] with a live link: the same file asked for again once its link is near expiry. */
  suspend fun fresh(track: Track, choice: LosslessChoice): LosslessChoice {
    if (choice.stream.expiresAtMs == 0L || choice.stream.expiresAtMs > System.currentTimeMillis() + 30_000) return choice
    val source = sources.firstOrNull { it.id == choice.source } ?: throw IOException("The add-on was removed")
    val stream = source.stream(choice.matchId, choice.quality) ?: throw IOException("The add-on no longer has this song")
    val header = probe(stream) ?: throw IOException("The add-on's file changed")
    if (header.md5 != choice.header.md5) throw IOException("The add-on's file changed")
    return choice.copy(stream = stream).also { renewed -> synchronized(pins) { pins[track.key]?.choice = renewed } }
  }

  companion object {
    private const val TIER = "tier"
    private const val ADDONS = "addons"
    private const val MISS_MS = 30_000L
    private const val PROBE_BYTES = 16 * 1024

    private fun load(prefs: android.content.SharedPreferences): SoundState {
      val addons = runCatching { decode(prefs.getString(ADDONS, null) ?: "[]") }.getOrDefault(emptyList())
      val savedTier = runCatching { SoundTier.valueOf(prefs.getString(TIER, null).orEmpty()) }.getOrDefault(SoundTier.STANDARD)
      val tier = if (addons.isEmpty()) SoundTier.STANDARD else savedTier
      return SoundState(tier, addons)
    }

    private val LosslessQuality.maxRate
      get() = when (this) { LosslessQuality.CD -> 48_000; LosslessQuality.HI_RES -> 96_000; LosslessQuality.MAX -> 192_000 }

    private val LosslessQuality.maxDepth
      get() = when (this) { LosslessQuality.CD -> 16; else -> 24 }

    internal fun encode(addons: List<AddonManifest>): String =
      JSONArray(
        addons.map {
          JSONObject()
            .put("id", it.id)
            .put("name", it.name)
            .put("version", it.version)
            .put("description", it.description)
            .put("base", it.base)
            .put("protocol", it.protocol.name)
        }
      ).toString()

    internal fun decode(json: String): List<AddonManifest> {
      val list = JSONArray(json)
      return (0 until list.length()).map { i ->
        val o = list.getJSONObject(i)
        val protocol = runCatching { AddonManifest.Protocol.valueOf(o.optString("protocol")) }.getOrDefault(AddonManifest.Protocol.DAYLIGHT)
        AddonManifest(o.getString("id"), o.getString("name"), o.optString("version"), o.optString("description"), o.getString("base"), protocol)
      }
    }
  }
}

/**
 * Downloads' provider: a song's checked lossless copy when the tier asks for one, YouTube's best
 * stream otherwise. A song whose download began lossless doesn't quietly finish from YouTube when
 * its add-on stops answering; it fails, to be tried again.
 */
class ChoosingProvider(
  private val inner: MusicProvider,
  private val sound: Sound,
  private val startedLossless: (Track) -> Boolean,
) : MusicProvider by inner {
  override suspend fun resolve(track: Track, refresh: Boolean): PlayableStream {
    if (refresh) sound.forget(track)
    sound.choose(track, Sound.Purpose.DOWNLOAD)?.let { return it.playable() }
    if (startedLossless(track)) throw IOException("The lossless source isn't answering")
    return inner.resolve(track, refresh)
  }
}

/**
 * Playback's fork between a song's lossless file and YouTube. It sits in front of the buffer cache,
 * so the two never share cached bytes: lossless files stream straight from their source.
 */
class LosslessRouter(
  private val sound: Sound,
  private val registry: MusicSourceRegistry,
  private val direct: DataSource,
  private val youtube: DataSource,
  /** Offline, add-ons can't be reached: songs play from the phone through [youtube]. */
  private val offline: () -> Boolean = { false },
) : DataSource {
  private var current: DataSource? = null

  override fun addTransferListener(listener: TransferListener) {
    direct.addTransferListener(listener)
    youtube.addTransferListener(listener)
  }

  private fun <T> blocking(block: suspend () -> T): T =
    try {
      runBlocking { block() }
    } catch (interrupted: InterruptedException) {
      Thread.currentThread().interrupt()
      throw java.io.InterruptedIOException().apply { initCause(interrupted) }
    }

  override fun open(dataSpec: DataSpec): Long {
    val uri = dataSpec.uri
    val track = if (uri.scheme == "daylight") uri.pathSegments.singleOrNull()?.let { registry.find(uri.host.orEmpty(), it) } else null
    if (track == null || !sound.state.value.lossless || offline()) return youtube.also { current = it }.open(dataSpec)
    val pinned = sound.pinned(track) { blocking { sound.choose(track, Sound.Purpose.STREAM) } }
      ?: return youtube.also { current = it }.open(dataSpec)
    return try {
      val choice = blocking { sound.fresh(track, pinned) }
      current = direct
      direct.open(
        dataSpec.buildUpon()
          .setUri(Uri.parse(choice.stream.url))
          .setHttpRequestHeaders(dataSpec.httpRequestHeaders + choice.stream.headers)
          .build()
      )
    } catch (error: IOException) {
      if (error is java.io.InterruptedIOException || Thread.currentThread().isInterrupted) throw error
      // Before the first byte, the song can still start from YouTube; after it, it can't.
      if (dataSpec.position != 0L) throw error
      direct.close()
      sound.pinYouTube(track)
      youtube.also { current = it }.open(dataSpec)
    }
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)

  override fun getUri(): Uri? = current?.uri

  override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()

  override fun close() {
    try {
      current?.close()
    } finally {
      current = null
    }
  }
}
