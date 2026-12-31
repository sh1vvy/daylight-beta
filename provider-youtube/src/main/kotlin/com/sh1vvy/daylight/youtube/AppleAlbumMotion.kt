// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.sh1vvy.daylight.core.SearchMatcher
import com.sh1vvy.daylight.core.TrackMatch
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * An album's motion cover from Apple Music, when it has one: the documented iTunes search finds
 * the album, and its public page's one JSON data script names the looping square video (HLS on
 * Apple's media host). Best-effort and read-only, the same way as the artist visuals: no developer
 * token, nothing executed, nothing saved.
 */
class AppleAlbumMotion(
  private val client: OkHttpClient =
    OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
) {
  /**
   * The motion cover for a song's album. With the album's name, the album is searched directly;
   * without it (YouTube often leaves it out), the song itself is found (same title, version, lead
   * artist and length within 3 s) and its album is used, preferring the earliest release over
   * compilations.
   */
  suspend fun find(title: String, artist: String, album: String?, durationMs: Long, country: String): String? =
    runInterruptible(Dispatchers.IO) {
      val lead = TrackMatch.artists(artist).firstOrNull() ?: return@runInterruptible null
      val page =
        if (!album.isNullOrBlank()) {
          val results = search("${artist.substringBefore(',')} $album", "album", country)
          val wanted = fold(album)
          results.firstOrNull {
            fold(AppleCatalog.albumTitle(it.getString("collectionName").orEmpty())) == wanted &&
              lead in TrackMatch.artists(it.getString("artistName").orEmpty())
          }
        } else {
          val wanted = TrackMatch.parse(title, artist)
          search("${artist.substringBefore(',')} $title", "song", country)
            .filter {
              val got = TrackMatch.parse(it.getString("trackName").orEmpty(), it.getString("artistName").orEmpty())
              got.core == wanted.core && got.versions == wanted.versions &&
                lead in TrackMatch.artists(it.getString("artistName").orEmpty()) &&
                (durationMs <= 0 || kotlin.math.abs(((it["trackTimeMillis"] as? Number)?.toLong() ?: 0) - durationMs) <= 3_000)
            }
            .minByOrNull { it.getString("releaseDate").orEmpty().ifBlank { "9999" } }
        }
          ?.getString("collectionViewUrl")
          ?.substringBefore('?')
          ?.takeIf { it.toHttpUrl().host == "music.apple.com" } ?: return@runInterruptible null
      motion(get(page))
    }

  private fun search(term: String, entity: String, country: String): List<JsonObject> {
    val url =
      "https://itunes.apple.com/search".toHttpUrl().newBuilder()
        .addQueryParameter("term", term.take(200))
        .addQueryParameter("media", "music")
        .addQueryParameter("entity", entity)
        .addQueryParameter("limit", "8")
        .addQueryParameter("country", country.lowercase(Locale.ROOT))
        .build()
    return CatalogJson.parse(get(url.toString())).getArray("results").filterIsInstance<JsonObject>()
  }

  private fun get(url: String): String {
    val request = Request.Builder().url(url).header("User-Agent", YouTubeCatalog.USER_AGENT).build()
    return client.newCall(request).execute().use {
      if (!it.isSuccessful) throw IOException("Album motion HTTP ${it.code}")
      it.body?.string()?.takeIf { body -> body.length <= 6_000_000 } ?: throw IOException("Album page is unavailable")
    }
  }

  companion object {
    /** Album titles compared without packaging: "(Deluxe)", "- Single", case and accents. */
    internal fun fold(title: String): String =
      SearchMatcher.normalize(TrackMatch.parse(AppleCatalog.albumTitle(title), "").core.ifBlank { title }).replace(" ", "")

    /** The square motion cover's HLS address from an album page, or null. */
    internal fun motion(html: String): String? {
      val data =
        Regex("<script\\b[^>]*\\bid=[\"']serialized-server-data[\"'][^>]*>(.*?)</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
          .find(html)?.groupValues?.get(1) ?: return null
      fun find(value: Any?): JsonObject? =
        when (value) {
          is JsonObject -> (value["videoArtwork"] as? JsonObject) ?: value.values.firstNotNullOfOrNull(::find)
          is JsonArray -> value.firstNotNullOfOrNull(::find)
          else -> null
        }
      val dictionary = find(JsonParser.any().from(data))?.get("dictionary") as? JsonObject ?: return null
      val square = (dictionary["motionDetailSquare"] ?: dictionary["motionSquareVideo1x1"]) as? JsonObject ?: return null
      return square.getString("video")?.takeIf { url ->
        runCatching { url.toHttpUrl().let { it.isHttps && it.host == "mvod.itunes.apple.com" } }.getOrDefault(false)
      }
    }
  }
}
