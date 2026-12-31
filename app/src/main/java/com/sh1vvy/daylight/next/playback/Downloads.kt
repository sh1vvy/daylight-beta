// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import android.app.Notification
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import com.sh1vvy.daylight.core.MusicProvider
import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One song's download as the app shows it. [progress] is 0..1, or -1 while its size is unknown. */
data class SongDownload(
  val track: Track,
  val state: State,
  val progress: Float = 0f,
  /** What was saved ("Opus · 160 kbps"), once the stream is known. */
  val format: String? = null,
  val bytes: Long = 0,
) {
  enum class State { QUEUED, DOWNLOADING, DONE, FAILED }
}

/**
 * Songs kept on the phone: the best stream YouTube gives each one, saved exactly as served (never
 * converted), in a cache of its own that nothing evicts. Media3's DownloadManager does the fetching
 * through the same [ProviderDataSource] playback uses, so a signed link is looked up when a
 * download starts and refreshed once if YouTube refuses it partway.
 *
 * A download keeps one stream from start to finish: the first stream it opens is locked to it, and
 * a resume that's handed a different one (Premium falling back to the free stream, say) starts
 * the song over rather than append one file's bytes to another's.
 *
 * Touch it off the main thread: the cache and the download index read the disk as they open.
 */
class Downloads(
  context: Context,
  database: DatabaseProvider,
  private val provider: MusicProvider,
  sound: Sound,
  private val scope: CoroutineScope,
) {
  private val app = context.applicationContext
  val cache = SimpleCache(app.filesDir.resolve("downloads"), NoOpCacheEvictor(), database)
  private val formats = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)
  private val sources = MusicSourceRegistry(4096)
  private val completed = ConcurrentHashMap.newKeySet<String>()
  private val retried = ConcurrentHashMap.newKeySet<String>()
  private val restarts = ConcurrentHashMap<String, Track>()
  // The index is read on one background lane, so snapshots land in order and never on the UI thread.
  private val lane = Dispatchers.IO.limitedParallelism(1)
  private val _songs = MutableStateFlow<Map<String, SongDownload>>(emptyMap())
  /** Every download by track key, newest first. */
  val songs: StateFlow<Map<String, SongDownload>> = _songs

  val manager: DownloadManager =
    DownloadManager(
        app,
        database,
        cache,
        DataSource.Factory {
          ProviderDataSource(
            ChunkedDataSource(DefaultDataSource(app, DefaultHttpDataSource.Factory().setConnectTimeoutMs(12_000).setReadTimeoutMs(20_000).createDataSource())),
            LockedProvider(ChoosingProvider(provider, sound, ::startedLossless)),
            sources,
          )
        },
        Executors.newFixedThreadPool(PARALLEL),
      )
      .apply {
        maxParallelDownloads = PARALLEL
        minRetryCount = 3
        requirements = Requirements(Requirements.NETWORK)
        addListener(
          object : DownloadManager.Listener {
            override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
              if (download.state == Download.STATE_COMPLETED) completed += download.request.id else completed -= download.request.id
              if (download.state == Download.STATE_FAILED && finalException.isStreamChange() && retried.add(download.request.id)) {
                // Started over from nothing on the stream it was handed this time.
                val track = trackOf(download.request) ?: return
                restarts[track.key] = track
                manager.removeDownload(download.request.id)
              }
              publish()
            }

            override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
              completed -= download.request.id
              formats.edit().remove(download.request.id).apply()
              restarts.remove(download.request.id)?.let(::enqueue)
              publish()
            }

            override fun onIdle(manager: DownloadManager) = publish()
          }
        )
      }

  private var ticking: Job? = null

  /** Loads what's already on the phone. Call off the main thread. */
  fun start() {
    var unfinished = false
    manager.downloadIndex.getDownloads().use { cursor ->
      while (cursor.moveToNext()) {
        val download = cursor.download
        trackOf(download.request)?.let(sources::register)
        if (download.state == Download.STATE_COMPLETED) completed += download.request.id
        if (download.state == Download.STATE_QUEUED || download.state == Download.STATE_DOWNLOADING || download.state == Download.STATE_RESTARTING) unfinished = true
      }
    }
    snapshot()
    // The manager waits, paused, for its service; songs left halfway carry on as the app opens.
    if (unfinished) DownloadService.sendResumeDownloads(app, DownloadsService::class.java, false)
  }

  /** A download that began from an add-on's lossless file, and has bytes of it already. */
  private fun startedLossless(track: Track): Boolean =
    formats.getString(track.key, null)?.startsWith("addon:") == true && cache.getCachedBytes(track.key, 0, Long.MAX_VALUE) > 0

  /** Whether [key]'s whole song is on the phone, so playback can read it without the network. */
  fun has(key: String): Boolean = key in completed

  /** Queues [tracks] for download; songs already kept or on their way are left as they are, failed ones try again. */
  fun add(tracks: List<Track>) {
    tracks
      .filter { it.isPlayableMusic && it.provider == provider.id }
      .filter { _songs.value[it.key]?.state.let { state -> state == null || state == SongDownload.State.FAILED } }
      .forEach { track ->
        retried -= track.key
        enqueue(track)
      }
  }

  private fun enqueue(track: Track) {
    sources.register(track)
    val request =
      DownloadRequest.Builder(track.key, Uri.Builder().scheme("daylight").authority(track.provider).appendPath(track.sourceId).build())
        .setCustomCacheKey(track.key)
        .setData(encode(track).toByteArray())
        .build()
    DownloadService.sendAddDownload(app, DownloadsService::class.java, request, false)
  }

  fun remove(track: Track) = DownloadService.sendRemoveDownload(app, DownloadsService::class.java, track.key, false)

  /** Bytes the kept songs take up. */
  val bytes: Long
    get() = cache.cacheSpace

  private fun publish() {
    scope.launch(lane) { snapshot() }
  }

  private fun snapshot() {
    val now = mutableListOf<Download>()
    manager.downloadIndex.getDownloads().use { while (it.moveToNext()) now += it.download }
    manager.currentDownloads.forEach { live -> now.replaceAll { if (it.request.id == live.request.id) live else it } }
    _songs.value =
      now
        .filter { it.state != Download.STATE_REMOVING }
        .sortedByDescending { it.startTimeMs }
        .mapNotNull { download ->
          val track = trackOf(download.request) ?: return@mapNotNull null
          val state =
            when (download.state) {
              Download.STATE_COMPLETED -> SongDownload.State.DONE
              Download.STATE_FAILED -> SongDownload.State.FAILED
              Download.STATE_DOWNLOADING -> SongDownload.State.DOWNLOADING
              else -> SongDownload.State.QUEUED
            }
          val percent = download.percentDownloaded
          track.key to
            SongDownload(
              track,
              state,
              if (percent < 0) -1f else percent / 100f,
              // Saved before WebM was named for its codec.
              formats.getString(track.key, null)?.substringAfter('\n')?.replace("webm ·", "Opus ·")?.let(com.sh1vvy.daylight.core.AudioQuality::modernised),
              download.bytesDownloaded,
            )
        }
        .toMap(LinkedHashMap())
    // Progress isn't announced as bytes land, so it's read twice a second while anything moves.
    if (manager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING }) {
      if (ticking?.isActive != true)
        ticking =
          scope.launch(lane) {
            while (isActive && manager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING }) {
              delay(500)
              snapshot()
            }
          }
    }
  }

  /** The provider, holding each download to the first stream it was given. */
  private inner class LockedProvider(private val inner: MusicProvider) : MusicProvider by inner {
    override suspend fun resolve(track: Track, refresh: Boolean): PlayableStream {
      val stream = inner.resolve(track, refresh)
      val identity = identity(stream)
      val locked = formats.getString(track.key, null)?.substringBefore('\n')
      if (locked != null && locked != identity && cache.getCachedBytes(track.key, 0, Long.MAX_VALUE) > 0)
        throw StreamChanged()
      if (locked != identity) formats.edit().putString(track.key, "$identity\n${label(stream)}").apply()
      return stream
    }
  }

  private class StreamChanged : IOException("The stream changed partway through the download")

  private fun Throwable?.isStreamChange(): Boolean {
    var cause = this
    while (cause != null) {
      if (cause is StreamChanged) return true
      cause = cause.cause
    }
    return false
  }

  private fun trackOf(request: DownloadRequest): Track? = runCatching { decode(String(request.data)) }.getOrNull()

  companion object {
    /** Songs fetched side by side. Lookups, not bandwidth, are what a song waits on. */
    private const val PARALLEL = 3

    /** Which stream this is: YouTube's format number when the link names one. */
    internal fun identity(stream: PlayableStream): String =
      stream.identity ?: stream.url.substringAfter('?', "").substringBefore('#').split('&')
        .firstOrNull { it.startsWith("itag=") }?.substringAfter('=')?.takeIf(String::isNotEmpty)
        ?.let { "itag:$it" } ?: "${stream.mimeType}|${stream.bitrate}"

    /** "Opus · 160 kbps", from what the stream says it is. */
    internal fun label(stream: PlayableStream): String {
      stream.label?.let { return it }
      val mime = stream.mimeType.orEmpty().lowercase()
      val codec =
        when {
          // YouTube's WebM audio is Opus even when the type doesn't name the codec.
          "opus" in mime || mime.startsWith("audio/webm") -> "Opus"
          "mp4a" in mime || mime.startsWith("audio/mp4") -> "AAC"
          "vorbis" in mime -> "Vorbis"
          else -> mime.substringAfter('/').substringBefore(';').ifBlank { "Audio" }
        }
      return com.sh1vvy.daylight.core.AudioQuality.lossy(codec, stream.bitrate, 0)
    }

    internal fun encode(track: Track): String =
      JSONObject()
        .put("provider", track.provider)
        .put("source", track.sourceId)
        .put("title", track.title)
        .put("artist", track.artist)
        .put("artwork", track.artwork)
        .put("duration", track.durationMs)
        .put("provenance", track.provenance.name)
        .put("album_id", track.albumId)
        .put("album", track.albumTitle)
        .toString()

    internal fun decode(json: String): Track {
      val o = JSONObject(json)
      fun text(key: String) = o.optString(key).takeIf { o.has(key) && !o.isNull(key) && it.isNotEmpty() }
      return Track(
        o.getString("provider"),
        o.getString("source"),
        o.optString("title"),
        o.optString("artist"),
        text("artwork"),
        o.optLong("duration"),
        TrackProvenance.valueOf(o.getString("provenance")),
        text("album_id"),
        text("album"),
      )
    }
  }
}

/**
 * Playback's first stop: a song whose download has finished is read from the phone; anything else
 * goes the usual way. A download still under way is never mixed into playback, since the stream
 * playing may not be the one being saved.
 */
class OfflineFirstDataSource(
  private val downloads: () -> Downloads,
  private val online: DataSource,
) : DataSource {
  private var current: DataSource? = null
  private val listeners = mutableListOf<TransferListener>()

  override fun addTransferListener(listener: TransferListener) {
    listeners += listener
    online.addTransferListener(listener)
  }

  override fun open(dataSpec: DataSpec): Long {
    val key = dataSpec.key
    val source =
      if (key != null && downloads().has(key))
        CacheDataSource.Factory()
          .setCache(downloads().cache)
          .setCacheWriteDataSinkFactory(null)
          .setUpstreamDataSourceFactory { online }
          .createDataSource()
          .also { kept -> listeners.forEach(kept::addTransferListener) }
      else online
    current = source
    return source.open(dataSpec)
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

/**
 * Reads a long request as a run of short ranges. YouTube serves a request for the rest of a file
 * at little more than playback speed, and a few megabytes at a time at line rate, so a download
 * asks for [CHUNK] bytes, then the next, until the file's end.
 */
class ChunkedDataSource(private val upstream: DataSource) : DataSource {
  private var spec: DataSpec? = null
  private var position = 0L
  private var end = C_UNSET
  private var left = 0L

  override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)

  override fun open(dataSpec: DataSpec): Long {
    if (dataSpec.length != C_UNSET || dataSpec.uri.scheme?.startsWith("http") != true) {
      spec = null
      return upstream.open(dataSpec)
    }
    spec = dataSpec
    position = dataSpec.position
    end = C_UNSET
    openChunk()
    return if (end == C_UNSET) C_UNSET else end - dataSpec.position
  }

  private fun openChunk() {
    val base = spec!!
    val asked = upstream.open(base.buildUpon().setPosition(position).setLength(CHUNK).build())
    if (end == C_UNSET) end = totalOf(upstream.responseHeaders) ?: C_UNSET
    left = if (asked == C_UNSET) Long.MAX_VALUE else asked
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    if (spec == null) return upstream.read(buffer, offset, length)
    if (left == 0L) {
      upstream.close()
      if (end != C_UNSET && position >= end) return C.RESULT_END_OF_INPUT
      openChunk()
    }
    val read = upstream.read(buffer, offset, minOf(length.toLong(), left).toInt())
    if (read == C.RESULT_END_OF_INPUT) {
      // A short range before the known end means the server stopped early; past it, we're done.
      if (end == C_UNSET || position >= end) return read
      left = 0
      return read(buffer, offset, length)
    }
    position += read
    left -= read
    return read
  }

  override fun getUri(): Uri? = upstream.uri

  override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

  override fun close() {
    spec = null
    upstream.close()
  }

  companion object {
    const val CHUNK = 2L * 1024 * 1024
    private const val C_UNSET = C.LENGTH_UNSET.toLong()

    /** The whole file's size, from "Content-Range: bytes 0-2097151/5234123". */
    internal fun totalOf(headers: Map<String, List<String>>): Long? =
      headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
        ?.value?.firstOrNull()?.substringAfterLast('/')?.trim()?.toLongOrNull()
  }
}

/** Runs downloads in the background, with their progress in the shade. */
class DownloadsService :
  DownloadService(NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL, com.sh1vvy.daylight.next.R.string.downloads_channel, 0) {
  private val downloads
    get() = (application as com.sh1vvy.daylight.next.DaylightApp).downloads

  private val notifications by lazy { DownloadNotificationHelper(this, CHANNEL) }

  override fun getDownloadManager(): DownloadManager = downloads.manager

  override fun getScheduler() = PlatformScheduler(this, JOB_ID)

  override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
    notifications.buildProgressNotification(
      this,
      android.R.drawable.stat_sys_download,
      packageManager.getLaunchIntentForPackage(packageName)?.let {
        android.app.PendingIntent.getActivity(this, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
      },
      downloads.size.let { if (it == 1) "1 song" else "$it songs" },
      downloads,
      notMetRequirements,
    )

  companion object {
    private const val NOTIFICATION_ID = 7_301
    private const val JOB_ID = 7_302
    private const val CHANNEL = "downloads"
  }
}
