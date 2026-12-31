// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.sh1vvy.daylight.core.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads public playlists from Spotify and Apple Music, as their own public pages show them: one
 * JSON data script per page, never executed, and no credentials taken from it. Spotify's embed
 * page carries at most the first 100 songs; Apple's page says how many there are in all.
 */
class PlaylistImports(
  private val client: OkHttpClient =
    OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
) {
  suspend fun read(link: ImportLink): ImportedPlaylist {
    val full = if (link.short) resolve(link) else link
    return when (full.service) {
      ImportService.SPOTIFY -> spotifyEmbed(get("https://open.spotify.com/embed/playlist/${full.id}"))
      ImportService.APPLE -> applePage(get(full.url))
    }
  }

  /** A short Spotify link, followed to the playlist it stands for. */
  private suspend fun resolve(link: ImportLink): ImportLink =
    runInterruptible(Dispatchers.IO) {
      val request = Request.Builder().url(link.url).header("User-Agent", YouTubeCatalog.USER_AGENT).build()
      client.newCall(request).execute().use { response ->
        // The redirect chain ends at the playlist; its page also names it if a redirect is skipped.
        val landed = response.request.url.toString()
        ImportLinks.find(landed)?.takeIf { !it.short }
          ?: ImportLinks.find(response.body?.string()?.take(400_000).orEmpty())?.takeIf { !it.short }
          ?: throw IOException("That link doesn't lead to a playlist")
      }
    }

  private suspend fun get(url: String): String =
    runInterruptible(Dispatchers.IO) {
      val request = Request.Builder().url(url).header("User-Agent", YouTubeCatalog.USER_AGENT).header("Accept-Language", "en").build()
      client.newCall(request).execute().use {
        if (it.code == 404) throw IOException("That playlist is private or gone")
        if (!it.isSuccessful) throw IOException("Playlist page HTTP ${it.code}")
        val body = it.body?.string() ?: throw IOException("Playlist page was empty")
        if (body.length > 8_000_000) throw IOException("Playlist page is too large")
        body
      }
    }

  companion object {
    private fun script(html: String, id: String): JsonObject {
      val match =
        Regex("""<script[^>]*id="${Regex.escape(id)}"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)
          ?: throw IOException("The playlist page has changed")
      return CatalogJson.parse(match.groupValues[1])
    }

    internal fun spotifyEmbed(html: String): ImportedPlaylist {
      val entity =
        script(html, "__NEXT_DATA__").getObject("props")?.getObject("pageProps")?.getObject("state")?.getObject("data")?.getObject("entity")
          ?: throw IOException("The playlist page has changed")
      // A missing key reads as empty here; no track list at all means the page changed shape.
      if (entity["trackList"] !is JsonArray) throw IOException("The playlist page has changed")
      val tracks =
        entity.getArray("trackList").orEmpty().mapNotNull { row ->
          val title = row.getString("title")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
          ImportedTrack(title, row.getString("subtitle", "").replace(' ', ' '), durationMs = row.getLong("duration", 0))
        }
      val cover = entity.getObject("coverArt")?.getArray("sources").orEmpty().lastOrNull()?.getString("url")
      // The embed carries at most 100 songs and doesn't say how many the playlist has.
      return ImportedPlaylist(ImportService.SPOTIFY, entity.getString("name") ?: entity.getString("title", "Playlist"), cover, tracks, capped = tracks.size >= 100)
    }

    internal fun applePage(html: String): ImportedPlaylist {
      val sections =
        script(html, "serialized-server-data").getArray("data")?.filterIsInstance<JsonObject>()?.firstOrNull()?.getObject("data")?.getArray("sections").orEmpty()
      val header = sections.firstOrNull { it.getString("itemKind") == "containerDetailHeaderLockup" }?.getArray("items").orEmpty().firstOrNull()
        ?: throw IOException("The playlist page has changed")
      val tracks =
        sections.filter { it.getString("itemKind") == "trackLockup" }.flatMap { it.getArray("items").orEmpty() }.mapNotNull { row ->
          val title = row.getString("title")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
          val album = row.getArray("tertiaryLinks").orEmpty().firstOrNull()?.getString("title")
          ImportedTrack(title, row.getString("artistName", ""), album?.removeSuffix(" - Single")?.removeSuffix(" - EP"), row.getLong("duration", 0))
        }
      val art =
        header.getObject("artwork")?.getObject("dictionary")?.getString("url")
          ?.replace("{w}", "1200")?.replace("{h}", "1200")?.replace("{c}", "")?.replace("{f}", "jpg")
      return ImportedPlaylist(ImportService.APPLE, header.getString("title", "Playlist"), art, tracks, total = header.getInt("trackCount", tracks.size).coerceAtLeast(tracks.size))
    }

    private fun JsonArray?.orEmpty(): List<JsonObject> = this?.filterIsInstance<JsonObject>().orEmpty()
  }
}
