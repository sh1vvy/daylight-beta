// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonWriter
import com.sh1vvy.daylight.core.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * YouTube Music's own lyrics for the playing video. Only the Android Music client is sent line
 * timings; the web client gets plain text, which is kept as an untimed fallback.
 */
class YouTubeLyrics(
  private val client: OkHttpClient =
    OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
) : LyricsSource {
  override val name = "YouTube Music"

  override suspend fun find(query: LyricsQuery): LyricsLookup =
    try {
      if (!Regex("[A-Za-z0-9_-]{11}").matches(query.sourceId)) LyricsLookup.Missing
      else {
        val next = request("next", CatalogJson.obj("videoId" to query.sourceId))
        val browseId = lyricsBrowseId(next)
        if (browseId == null) LyricsLookup.Missing
        else parse(request("browse", CatalogJson.obj("browseId" to browseId)))?.let(LyricsLookup::Found)
          ?: LyricsLookup.Missing
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      LyricsLookup.Failed
    }

  private suspend fun request(endpoint: String, body: JsonObject): JsonObject =
    runInterruptible(Dispatchers.IO) {
      body["context"] =
        CatalogJson.obj(
          "client" to
            CatalogJson.obj(
              "clientName" to "ANDROID_MUSIC",
              "clientVersion" to CLIENT_VERSION,
              "androidSdkVersion" to 30,
              "hl" to "en",
              "gl" to "US",
            )
        )
      val request =
        Request.Builder()
          .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
          .header("User-Agent", "com.google.android.apps.youtube.music/$CLIENT_VERSION (Linux; U; Android 11) gzip")
          .header("X-Youtube-Client-Name", "21")
          .header("X-Youtube-Client-Version", CLIENT_VERSION)
          .post(JsonWriter.string(body).toRequestBody("application/json; charset=utf-8".toMediaType()))
          .build()
      client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("YouTube lyrics HTTP ${it.code}")
        CatalogJson.parse(it.body?.string() ?: throw IOException("Empty lyrics response"))
      }
    }

  companion object {
    private const val CLIENT_VERSION = "7.27.52"

    internal fun lyricsBrowseId(next: JsonObject): String? =
      CatalogJson.nodes(next, "browseEndpoint")
        .mapNotNull { it.getString("browseId") }
        .firstOrNull { it.startsWith("MPLYt") }

    internal fun parse(browse: JsonObject): Lyrics? {
      val timed = timedRows(browse)
      if (timed.isNotEmpty()) {
        val lines =
          timed.mapNotNull { row ->
            val text = row.getString("lyricLine")?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val cue = row.getObject("cueRange") ?: return@mapNotNull null
            val start = cue.getString("startTimeMilliseconds")?.toLongOrNull() ?: return@mapNotNull null
            val end = cue.getString("endTimeMilliseconds")?.toLongOrNull() ?: start
            // YouTube marks instrumental breaks with a music note line.
            if (text == "♪") null else LyricLine(text, start, end)
          }
        if (lines.isNotEmpty()) return Lyrics(lines, LyricsTiming.LINE, "YouTube Music")
      }
      val shelf = CatalogJson.nodes(browse, "musicDescriptionShelfRenderer").firstOrNull() ?: return null
      val text = CatalogJson.text(shelf.getObject("description"))
      val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).map { LyricLine(it, 0, 0) }.toList()
      return if (lines.isEmpty()) null else Lyrics(lines, LyricsTiming.NONE, "YouTube Music")
    }

    private fun timedRows(value: Any?): List<JsonObject> {
      fun find(node: Any?): JsonArray? =
        when (node) {
          is JsonObject -> (node["timedLyricsData"] as? JsonArray) ?: node.values.firstNotNullOfOrNull(::find)
          is JsonArray -> node.firstNotNullOfOrNull(::find)
          else -> null
        }
      return find(value)?.filterIsInstance<JsonObject>().orEmpty()
    }
  }
}
