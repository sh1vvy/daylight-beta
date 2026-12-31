// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.sh1vvy.daylight.core.MusicProvider
import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.Track
import java.util.TreeSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * A song the streaming buffer holds from its first byte to its last, so it plays with no network.
 * [format] and [bitrate] are the stream it was buffered from (often the free 160 kbps Opus), not
 * whatever would stream today.
 */
data class BufferedSong(val track: Track, val format: String?, val bitrate: Int, val bytes: Long, val touched: Long)

/**
 * The streaming buffer: songs as they play, kept by least recent use up to the size chosen in
 * Settings. Songs buffered whole are listed in [songs] for offline listening; one missing any part
 * isn't, since it would stop partway.
 *
 * What each song is (its track and the stream's format) is written into the buffer's own metadata
 * as its stream is looked up, so it goes when the song's bytes do.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioBuffer(context: Context, private val database: DatabaseProvider, private val scope: CoroutineScope) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("audio-buffer", Context.MODE_PRIVATE)
  private var cache: SimpleCache? = null
  private val _limitMb = MutableStateFlow(prefs.getInt(LIMIT, DEFAULT_MB).takeIf { it in SIZES_MB } ?: DEFAULT_MB)
  /** The buffer's ceiling in MB, one of [SIZES_MB]. */
  val limitMb: StateFlow<Int> = _limitMb
  private val evictor = Evictor(_limitMb.value * MB) { changed() }
  private val _songs = MutableStateFlow<Map<String, BufferedSong>>(emptyMap())
  /** Songs buffered whole, by track key, most recently played first. */
  val songs: StateFlow<Map<String, BufferedSong>> = _songs
  private val _used = MutableStateFlow(0L)
  /** Bytes the buffer holds now. */
  val used: StateFlow<Long> = _used
  private var scan: Job? = null

  @Synchronized
  fun get(): SimpleCache {
    check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
      "Audio buffering must initialize off the UI thread"
    }
    if (cache == null) java.io.File(app.cacheDir, "audio-music-v2").takeIf { it.exists() }?.let { SimpleCache.delete(it, database) }
    return cache
      ?: SimpleCache(
          // v3: the free stream prefers Opus now, so bytes buffered from the old pick start over.
          java.io.File(app.cacheDir, "audio-music-v3"),
          evictor,
          database,
        )
        .also {
          cache = it
          changed()
        }
  }

  /**
   * Sets the ceiling. Shrinking it lets go of the least recently played bytes straight away; the
   * open buffer keeps serving, so nothing playing is interrupted beyond what's evicted.
   */
  fun setLimit(mb: Int) {
    if (mb !in SIZES_MB) return
    prefs.edit().putInt(LIMIT, mb).apply()
    _limitMb.value = mb
    evictor.limit = mb * MB
    scope.launch(Dispatchers.IO) {
      val cache = get()
      synchronized(cache) { evictor.trim(cache, 0) }
      changed()
    }
  }

  /** Whether [key]'s whole song is in the buffer, as of the last look. Safe on any thread. */
  fun complete(key: String): Boolean = key in _songs.value

  /**
   * Notes what [track]'s buffer holds, for the offline list. [BufferStreams] keeps each song to one
   * stream (a song whose stream changes is cleared first), so this only describes it.
   */
  fun noteStream(track: Track, stream: PlayableStream) {
    get().applyContentMetadataMutations(
      track.key,
      ContentMetadataMutations()
        .set(FORMAT, Downloads.label(stream))
        .set(BITRATE, stream.bitrate.toLong())
        .set(TRACK, Downloads.encode(track).toByteArray()),
    )
  }

  /** Looks again soon; spans come and go in bursts while a song loads, so one look follows a burst. */
  private fun changed() {
    if (scan?.isActive == true) return
    scan =
      scope.launch(Dispatchers.IO) {
        delay(1_500)
        scan = null
        look()
      }
  }

  private fun look() {
    val cache = get()
    val found = mutableListOf<BufferedSong>()
    for (key in cache.keys) {
      val meta = cache.getContentMetadata(key)
      val length = ContentMetadata.getContentLength(meta)
      if (length <= 0 || !cache.isCached(key, 0, length)) continue
      val track = meta.get(TRACK, null as ByteArray?)?.let { runCatching { Downloads.decode(String(it)) }.getOrNull() } ?: continue
      if (track.key != key) continue
      val touched = cache.getCachedSpans(key).maxOfOrNull { it.lastTouchTimestamp } ?: 0L
      val bitrate = meta.get(BITRATE, 0L).toInt()
      found += BufferedSong(track, meta.get(FORMAT, null as String?)?.let(com.sh1vvy.daylight.core.AudioQuality::modernised), bitrate, length, touched)
    }
    _songs.value = found.sortedByDescending { it.touched }.associateByTo(LinkedHashMap()) { it.track.key }
    _used.value = cache.cacheSpace
  }

  /**
   * Least-recently-used eviction with a ceiling that can move. Media3 calls it with the cache held;
   * anything else that trims holds the cache too, so the two never meet halfway.
   */
  private class Evictor(@Volatile var limit: Long, private val changed: () -> Unit) : CacheEvictor {
    private val spans = TreeSet(compareBy<CacheSpan>({ it.lastTouchTimestamp }, { it.key }, { it.position }))
    private var size = 0L

    override fun requiresCacheSpanTouches() = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
      if (length != androidx.media3.common.C.LENGTH_UNSET.toLong()) trim(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
      add(span)
      trim(cache, 0)
      changed()
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
      remove(span)
      changed()
    }

    // A read moves the span to the young end; nothing's gained or lost, so no new look.
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
      remove(oldSpan)
      add(newSpan)
    }

    private fun add(span: CacheSpan) {
      if (spans.add(span)) size += span.length
    }

    private fun remove(span: CacheSpan) {
      if (spans.remove(span)) size -= span.length
    }

    fun trim(cache: Cache, room: Long) {
      while (size + room > limit && spans.isNotEmpty()) {
        val oldest = spans.first()
        cache.removeSpan(oldest)
        // A span the cache no longer knows is let go of here, so the loop always moves on.
        remove(oldest)
      }
    }
  }

  companion object {
    private const val MB = 1024L * 1024
    /** The sizes Settings offers. */
    val SIZES_MB = listOf(256, 512, 1024, 2048, 4096)
    const val DEFAULT_MB = 512
    private const val LIMIT = "limit-mb"
    // The buffer's own per-song metadata.
    private const val TRACK = "daylight-track"
    private const val FORMAT = "daylight-format"
    private const val BITRATE = "daylight-bitrate"
  }
}

/** The database Media3 keeps its cache and download indexes in. One per process. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun mediaDatabase(context: Context): DatabaseProvider = StandaloneDatabaseProvider(context.applicationContext)
