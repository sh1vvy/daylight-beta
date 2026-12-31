// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.lyrics

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.sh1vvy.daylight.core.LyricsLookup
import com.sh1vvy.daylight.core.LyricsQuery
import com.sh1vvy.daylight.core.LyricsSource
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.Base64
import java.util.zip.Inflater
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val USER_AGENT = "Daylight/0.1 (https://github.com/sh1vvy)"

internal fun lyricsClient(): OkHttpClient =
  OkHttpClient.Builder()
    .connectTimeout(6, TimeUnit.SECONDS)
    // LRCLIB can take several seconds on a song nobody has asked for recently.
    .readTimeout(15, TimeUnit.SECONDS)
    .callTimeout(20, TimeUnit.SECONDS)
    .build()

/**
 * null body = the service answered "not found" (404/204); throws when it couldn't be reached.
 * Asynchronous so that cancelling the caller really aborts the request (the chain drops slower
 * sources as soon as a better answer arrives).
 */
internal suspend fun OkHttpClient.fetch(url: HttpUrl, limit: Int = 2_000_000): String? =
  suspendCancellableCoroutine { continuation ->
    val call = newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(
      object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
          val result =
            runCatching {
              response.use {
                when {
                  it.code == 404 || it.code == 204 -> null
                  !it.isSuccessful -> throw IOException("Lyrics HTTP ${it.code}")
                  else -> {
                    val body = it.body ?: return@use null
                    if (body.contentLength() > limit) throw IOException("Lyrics response too large")
                    body.string().also { text ->
                      if (text.length > limit) throw IOException("Lyrics response too large")
                    }
                  }
                }
              }
            }
          if (continuation.isActive) continuation.resumeWith(result)
        }
      }
    )
  }

/** Runs a lookup; network trouble and malformed answers are Failed, never a silent Missing. */
internal suspend fun guarded(block: suspend () -> LyricsLookup): LyricsLookup =
  try {
    block()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    LyricsLookup.Failed
  }

/**
 * Apple Music's timed lyrics (TTML, usually word-timed), found through binimum's public search and
 * served by its mirrors. These are unofficial mirrors: when they go away the next source takes over.
 */
class AppleLyrics(private val client: OkHttpClient = lyricsClient()) : LyricsSource {
  override val name = "Apple Music"
  private val hosts = setOf("lrc.red", "lyrics-storage.binimum.org")

  internal data class Hit(
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val url: String,
    val wordTimed: Boolean,
  )

  override suspend fun find(query: LyricsQuery): LyricsLookup = guarded {
    val search =
      // The service moved here; asking directly saves a redirect round trip.
      "https://lrc.red/api/v1".toHttpUrl().newBuilder()
        .addQueryParameter("track", LyricsMatch.queryTitle(query.title))
        .addQueryParameter("artist", LyricsMatch.primaryArtist(query.artist))
        .build()
    val hits = parseHits(client.fetch(search) ?: return@guarded LyricsLookup.Missing)
    val hit = best(hits, query) ?: return@guarded LyricsLookup.Missing
    val document = client.fetch(hit.url.toHttpUrl()) ?: return@guarded LyricsLookup.Missing
    TtmlLyrics.parse(document, name)?.let(LyricsLookup::Found) ?: LyricsLookup.Failed
  }

  internal fun parseHits(json: String): List<Hit> {
    val results = JsonParser.`object`().from(json).getArray("results") ?: return emptyList()
    return results.filterIsInstance<JsonObject>().mapNotNull { row ->
      val url = row.getString("lyricsUrl") ?: return@mapNotNull null
      val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return@mapNotNull null
      if (!parsed.isHttps || parsed.host !in hosts) return@mapNotNull null
      Hit(
        row.getString("track_name") ?: return@mapNotNull null,
        row.getString("artist_name") ?: return@mapNotNull null,
        (row["duration"] as? Number)?.toLong()?.times(1000),
        url,
        row.getString("timing_type") == "word",
      )
    }
  }

  /** Among hits for this recording, prefer word timing, then the closest duration. */
  internal fun best(hits: List<Hit>, query: LyricsQuery): Hit? =
    hits
      .filter { LyricsMatch.sameSong(query.title, query.artist, query.durationMs, it.title, it.artist, it.durationMs) }
      .sortedWith(
        compareBy<Hit>({ !it.wordTimed }, { abs((it.durationMs ?: query.durationMs) - query.durationMs) })
      )
      .firstOrNull()
}

/** LRCLIB: community line-timed lyrics with good coverage of Indian and independent music. */
class LrcLibLyrics(private val client: OkHttpClient = lyricsClient()) : LyricsSource {
  override val name = "LRCLIB"
  private val base = "https://lrclib.net/api/".toHttpUrl()

  override suspend fun find(query: LyricsQuery): LyricsLookup = guarded {
    val exact =
      base.newBuilder().addPathSegment("get")
        .addQueryParameter("track_name", query.title)
        .addQueryParameter("artist_name", LyricsMatch.primaryArtist(query.artist))
        .apply { query.album?.let { addQueryParameter("album_name", it) } }
        .apply { if (query.durationMs > 0) addQueryParameter("duration", (query.durationMs / 1000).toString()) }
        .build()
    client.fetch(exact)?.let { body ->
      lyricsFrom(JsonParser.`object`().from(body))?.let { return@guarded LyricsLookup.Found(it) }
    }
    val search =
      base.newBuilder().addPathSegment("search")
        .addQueryParameter("track_name", LyricsMatch.queryTitle(query.title))
        .addQueryParameter("artist_name", LyricsMatch.primaryArtist(query.artist))
        .build()
    val rows = JsonParser.array().from(client.fetch(search) ?: return@guarded LyricsLookup.Missing)
    best(rows, query)?.let(::lyricsFrom)?.let(LyricsLookup::Found) ?: LyricsLookup.Missing
  }

  internal fun best(rows: JsonArray, query: LyricsQuery): JsonObject? =
    rows.filterIsInstance<JsonObject>()
      .filter {
        !it.getBoolean("instrumental", false) &&
          LyricsMatch.sameSong(
            query.title, query.artist, query.durationMs,
            it.getString("trackName", ""), it.getString("artistName", ""),
            (it["duration"] as? Number)?.toDouble()?.times(1000)?.toLong(),
          )
      }
      .sortedWith(compareBy({ it.getString("syncedLyrics").isNullOrBlank() },
        { abs(((it["duration"] as? Number)?.toDouble() ?: 0.0) * 1000 - query.durationMs) }))
      .firstOrNull()

  internal fun lyricsFrom(row: JsonObject) =
    row.getString("syncedLyrics")?.takeIf(String::isNotBlank)?.let { LrcLyrics.parse(it, name) }
      ?: row.getString("plainLyrics")?.takeIf(String::isNotBlank)?.let { LrcLyrics.plain(it, name) }
}

/**
 * A second route to Apple's TTML (BetterLyrics). It only answers songs someone has already asked
 * for; anything else needs a key we don't have, which counts as "no lyrics here".
 */
class BetterLyrics(private val client: OkHttpClient = lyricsClient()) : LyricsSource {
  override val name = "Apple Music"

  override suspend fun find(query: LyricsQuery): LyricsLookup = guarded {
    val url =
      "https://lyrics-api.boidu.dev/getLyrics".toHttpUrl().newBuilder()
        .addQueryParameter("s", LyricsMatch.queryTitle(query.title))
        .addQueryParameter("a", LyricsMatch.primaryArtist(query.artist))
        .apply { if (query.durationMs > 0) addQueryParameter("d", (query.durationMs / 1000).toString()) }
        .build()
    val body =
      try {
        client.fetch(url)
      } catch (e: IOException) {
        if (e.message?.contains("HTTP 401") == true || e.message?.contains("HTTP 403") == true) null else throw e
      } ?: return@guarded LyricsLookup.Missing
    val ttml = JsonParser.`object`().from(body).getString("ttml")?.takeIf(String::isNotBlank)
      ?: return@guarded LyricsLookup.Missing
    TtmlLyrics.parse(ttml, name)?.let(LyricsLookup::Found) ?: LyricsLookup.Missing
  }
}

/** KuGou: word-timed KRC with good coverage of Asian and Indian releases. */
class KuGouLyrics(private val client: OkHttpClient = lyricsClient()) : LyricsSource {
  override val name = "KuGou"

  internal data class Candidate(val id: String, val key: String, val title: String, val artist: String, val durationMs: Long)

  override suspend fun find(query: LyricsQuery): LyricsLookup = guarded {
    val search =
      "https://lyrics.kugou.com/search".toHttpUrl().newBuilder()
        .addQueryParameter("ver", "1").addQueryParameter("man", "yes").addQueryParameter("client", "pc")
        .addQueryParameter("keyword", LyricsMatch.primaryArtist(query.artist) + " - " + LyricsMatch.queryTitle(query.title))
        .apply { if (query.durationMs > 0) addQueryParameter("duration", query.durationMs.toString()) }
        .build()
    val candidate = best(candidates(client.fetch(search) ?: return@guarded LyricsLookup.Missing), query)
      ?: return@guarded LyricsLookup.Missing
    val download =
      "https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
        .addQueryParameter("ver", "1").addQueryParameter("client", "pc")
        .addQueryParameter("id", candidate.id).addQueryParameter("accesskey", candidate.key)
        .addQueryParameter("fmt", "krc").addQueryParameter("charset", "utf8")
        .build()
    val content = JsonParser.`object`().from(client.fetch(download) ?: return@guarded LyricsLookup.Missing)
      .getString("content")?.takeIf(String::isNotBlank) ?: return@guarded LyricsLookup.Missing
    KrcLyrics.parse(decrypt(content), name, query.title, query.artist)?.let(LyricsLookup::Found)
      ?: LyricsLookup.Missing
  }

  internal fun candidates(json: String): List<Candidate> =
    (JsonParser.`object`().from(json).getArray("candidates") ?: JsonArray()).filterIsInstance<JsonObject>().mapNotNull {
      val raw = (it["duration"] as? Number)?.toLong() ?: 0
      Candidate(
        it.getString("id") ?: return@mapNotNull null,
        it.getString("accesskey") ?: return@mapNotNull null,
        it.getString("song") ?: return@mapNotNull null,
        it.getString("singer") ?: return@mapNotNull null,
        // Most durations are milliseconds, but some entries carry seconds.
        if (raw in 1 until 20_000) raw * 1000 else raw,
      )
    }

  internal fun best(candidates: List<Candidate>, query: LyricsQuery): Candidate? =
    candidates
      .filter { LyricsMatch.sameSong(query.title, query.artist, query.durationMs, it.title, it.artist, it.durationMs) }
      .minByOrNull { abs(it.durationMs - query.durationMs) }

  companion object {
    private val KEY = byteArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, -50, -46, 110, 105)

    /** KRC downloads are base64 of "krc1" + XOR-masked zlib. */
    internal fun decrypt(content: String): String {
      val raw = Base64.getDecoder().decode(content)
      require(raw.size > 4 && String(raw, 0, 4) == "krc1") { "Not a KRC document" }
      val masked = ByteArray(raw.size - 4) { (raw[it + 4].toInt() xor KEY[it % KEY.size].toInt()).toByte() }
      val inflater = Inflater()
      inflater.setInput(masked)
      val out = java.io.ByteArrayOutputStream()
      val buffer = ByteArray(8192)
      try {
        while (!inflater.finished()) {
          val n = inflater.inflate(buffer)
          if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
          out.write(buffer, 0, n)
          require(out.size() <= 2_000_000) { "KRC document too large" }
        }
      } finally {
        inflater.end()
      }
      return out.toString(Charsets.UTF_8)
    }
  }
}
