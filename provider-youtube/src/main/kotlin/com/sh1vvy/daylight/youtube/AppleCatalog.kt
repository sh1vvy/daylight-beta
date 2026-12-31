// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonObject
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.CatalogSearch
import com.sh1vvy.daylight.core.SearchIntent
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackMatch
import com.sh1vvy.daylight.core.TrackProvenance
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Apple's catalogue through the documented, keyless iTunes Search API: one request per query
 * returns artists, albums and songs. Apple only describes the music here; playback is always a
 * matched YouTube Music recording. The API allows roughly 20 requests a minute, so callers cache
 * and debounce.
 */
class AppleCatalog(
  private val client: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .callTimeout(20, TimeUnit.SECONDS)
      .build()
) {
  /** [country] is an ISO 3166 code; Apple's storefronts differ by country. */
  suspend fun search(query: String, country: String): CatalogSearch =
    runInterruptible(Dispatchers.IO) {
      val url =
        "https://itunes.apple.com/search"
          .toHttpUrl()
          .newBuilder()
          .addQueryParameter("term", query.take(200))
          .addQueryParameter("media", "music")
          .addQueryParameter("entity", "musicArtist,album,song")
          .addQueryParameter("limit", "40")
          .addQueryParameter("country", country.lowercase(Locale.ROOT))
          .build()
      parse(query, get(url.toString()))
    }

  /**
   * The genre Apple files [name] under (its primaryGenreName), when an artist of that exact name
   * comes back; null when none does.
   */
  suspend fun artistGenre(name: String, country: String): String? =
    runInterruptible(Dispatchers.IO) {
      val url =
        "https://itunes.apple.com/search"
          .toHttpUrl()
          .newBuilder()
          .addQueryParameter("term", name.take(200))
          .addQueryParameter("media", "music")
          .addQueryParameter("entity", "musicArtist")
          .addQueryParameter("limit", "5")
          .addQueryParameter("country", country.lowercase(Locale.ROOT))
          .build()
      genreIn(name, get(url.toString()))
    }

  private fun get(url: String): String {
    val request = Request.Builder().url(url).header("User-Agent", YouTubeCatalog.USER_AGENT).build()
    return client.newCall(request).execute().use {
      if (it.code == 403 || it.code == 429) throw IOException("Apple search is rate limited")
      if (!it.isSuccessful) throw IOException("Apple search HTTP ${it.code}")
      it.body?.string() ?: throw IOException("Apple search returned nothing")
    }
  }

  /** A song as Apple lists it, with the fields ranking needs. */
  internal data class Song(val track: Track, val released: String)

  companion object {
    const val PROVIDER = "apple"

    /** mzstatic artwork comes as a 100px template; any square size can be asked for. */
    fun artworkAt(url: String?, px: Int): String? =
      url?.replace(Regex("""/\d+x\d+(bb|cc)?\.(jpg|png|webp)$"""), "/${px}x${px}bb.jpg")

    /** "Lover - Single" and "… - EP" are Apple's packaging, not the title. */
    fun albumTitle(name: String): String = name.replace(Regex("""\s+-\s+(Single|EP)$"""), "")

    internal fun genreIn(name: String, body: String): String? {
      val wanted = com.sh1vvy.daylight.core.SearchMatcher.normalize(name)
      return CatalogJson.parse(body).getArray("results").filterIsInstance<JsonObject>()
        .firstOrNull { com.sh1vvy.daylight.core.SearchMatcher.normalize(it.getString("artistName").orEmpty()) == wanted }
        ?.getString("primaryGenreName")
        ?.takeIf(String::isNotBlank)
    }

    internal fun parse(query: String, body: String): CatalogSearch {
      val results = CatalogJson.parse(body).getArray("results").filterIsInstance<JsonObject>()
      val artists =
        results
          .filter { it.getString("wrapperType") == "artist" }
          .mapNotNull { item ->
            val id = (item["artistId"] as? Number)?.toLong() ?: return@mapNotNull null
            val name = item.getString("artistName")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            CatalogCard("$PROVIDER:artist:$id", name, item.getString("primaryGenreName").orEmpty(), kind = "artist")
          }
      val albums =
        results
          .filter { it.getString("wrapperType") == "collection" }
          .mapNotNull { item ->
            val id = (item["collectionId"] as? Number)?.toLong() ?: return@mapNotNull null
            val title = item.getString("collectionName")?.let(::albumTitle) ?: return@mapNotNull null
            val year = item.getString("releaseDate")?.take(4).orEmpty()
            val kind = if (item.getString("collectionName").orEmpty().endsWith(" - Single")) "Single" else "Album"
            CatalogCard(
              "$PROVIDER:album:$id",
              title,
              listOf(kind, item.getString("artistName").orEmpty(), year).filter(String::isNotBlank).joinToString(" · "),
              artworkAt(item.getString("artworkUrl100"), 600),
              kind = "album",
            )
          }
          .distinctBy { it.title.lowercase(Locale.ROOT) to it.subtitle }
      val songs =
        results
          .filter { it.getString("wrapperType") == "track" && it.getString("kind") == "song" }
          .mapNotNull { item ->
            val id = (item["trackId"] as? Number)?.toLong() ?: return@mapNotNull null
            val title = item.getString("trackName")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            Song(
              Track(
                PROVIDER,
                id.toString(),
                title,
                item.getString("artistName").orEmpty(),
                artworkAt(item.getString("artworkUrl100"), 1200),
                (item["trackTimeMillis"] as? Number)?.toLong() ?: 0,
                TrackProvenance.MUSIC_CATALOG_AUDIO,
                item["collectionId"]?.toString()?.let { "$PROVIDER:album:$it" },
                item.getString("collectionName")?.let(::albumTitle),
              ),
              item.getString("releaseDate").orEmpty(),
            )
          }
      val ranked = rank(query, songs)
      // An artist leads when the query names them; otherwise the first song does.
      val top = SearchIntent.artist(query, artists)
      return CatalogSearch(top, ranked, artists + albums)
    }

    /**
     * Apple's order, cleaned up: one copy of each recording (compilations repeat them), versions
     * nobody asked for (karaoke, workout, instrumental…) dropped unless the query names them, and
     * when several artists share a title the original leads. The original is whoever Apple lists
     * most for that title, then the earliest release, which puts The Weeknd ahead of a cover band.
     */
    internal fun rank(query: String, songs: List<Song>): List<Track> {
      val asked = TrackMatch.parse(query, "").versions
      val unwanted = Regex("""\b(karaoke|tabata|workout|instrumental|8d|lullaby|made famous|tribute|originally performed)\b""", RegexOption.IGNORE_CASE)
      val kept =
        songs.filter { song ->
          val text = "${song.track.title} ${song.track.artist} ${song.track.albumTitle.orEmpty()}"
          val versions = TrackMatch.parse(song.track.title, song.track.artist).versions
          (unwanted.find(text)?.let { it.value.lowercase(Locale.ROOT) in query.lowercase(Locale.ROOT) } ?: true) &&
            versions.all { it in asked }
        }
      val unique =
        kept.distinctBy { song ->
          Triple(
            TrackMatch.parse(song.track.title, song.track.artist).core,
            TrackMatch.artists(song.track.artist).firstOrNull(),
            song.track.durationMs / 3000,
          )
        }
      val byTitle = unique.groupBy { TrackMatch.parse(it.track.title, it.track.artist).core }
      val counts = kept.groupingBy { TrackMatch.parse(it.track.title, it.track.artist).core to TrackMatch.artists(it.track.artist).firstOrNull() }.eachCount()
      // Titles keep Apple's order of first appearance and each is led by its original; other
      // artists' versions of a title wait until every title has had its turn.
      val sorted =
        byTitle.values.map { group ->
          group.sortedWith(
            compareByDescending<Song> { counts[TrackMatch.parse(it.track.title, it.track.artist).core to TrackMatch.artists(it.track.artist).firstOrNull()] ?: 0 }
              .thenBy { it.released.ifBlank { "9999" } }
          )
        }
      val lead = { group: List<Song> -> TrackMatch.artists(group.first().track.artist).firstOrNull() }
      val originals = sorted.flatMap { group -> group.filter { TrackMatch.artists(it.track.artist).firstOrNull() == lead(group) } }
      val others = sorted.flatMap { group -> group.filterNot { TrackMatch.artists(it.track.artist).firstOrNull() == lead(group) } }
      return (originals + others).map(Song::track)
    }
  }
}
