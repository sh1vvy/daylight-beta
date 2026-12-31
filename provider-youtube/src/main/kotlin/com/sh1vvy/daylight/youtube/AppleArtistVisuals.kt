// Copyright (C) 2026 sh1vvy. Original adapter for optional public Apple artist artwork.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.*
import com.sh1vvy.daylight.core.ArtistVisuals
import com.sh1vvy.daylight.core.SearchMatcher
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The documented iTunes artist search establishes identity; optional Apple web-page artwork is
 * best-effort. No developer token is extracted, no font file is downloaded, and no media is saved.
 */
internal class AppleArtistVisuals(private val client: OkHttpClient) {
  suspend fun find(name: String): ArtistVisuals? =
    runInterruptible(Dispatchers.IO) {
      val search =
        "https://itunes.apple.com/search"
          .toHttpUrl()
          .newBuilder()
          .addQueryParameter("term", name.take(200))
          .addQueryParameter("entity", "musicArtist")
          .addQueryParameter("limit", "5")
          .addQueryParameter("country", "us")
          .build()
      val results = CatalogJson.parse(get(search.toString())).getArray("results")
      val match =
        results.filterIsInstance<JsonObject>().firstOrNull {
          normalized(it.getString("artistName", "")) == normalized(name)
        } ?: return@runInterruptible null
      val id =
        (match["artistId"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return@runInterruptible null
      val page =
        match.getString("artistLinkUrl")?.substringBefore('?')?.takeIf {
          it.toHttpUrl().host == "music.apple.com"
        } ?: "https://music.apple.com/us/artist/$id"
      parse(get(page), id.toString(), page)
    }

  private fun get(url: String): String {
    val request = Request.Builder().url(url).header("User-Agent", YouTubeCatalog.USER_AGENT).build()
    return client.newCall(request).execute().use {
      if (!it.isSuccessful) throw IOException("Artist artwork HTTP ${it.code}")
      if ((it.body?.contentLength() ?: 0) > 6_000_000) throw IOException("Artist page is too large")
      it.body?.string()?.takeIf { body -> body.length <= 6_000_000 }
        ?: throw IOException("Artist artwork is unavailable")
    }
  }

  companion object {
    internal fun normalized(text: String): String = SearchMatcher.normalize(text).replace(" ", "")

    internal fun parse(html: String, expectedId: String, source: String): ArtistVisuals? {
      // Parse one JSON data script. Do not execute the page or inspect scripts for credentials.
      val tag =
        Regex(
            "<script\\b[^>]*\\bid=[\"']serialized-server-data[\"'][^>]*>(.*?)</script>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
          )
          .find(html)
          ?.groupValues
          ?.get(1) ?: return null
      val data = JsonParser.any().from(tag)
      fun find(value: Any?): JsonObject? =
        when (value) {
          is JsonObject ->
            if (value.getString("id") == expectedId && value.containsKey("artistLogo")) value
            else value.values.firstNotNullOfOrNull(::find)
          is JsonArray -> value.firstNotNullOfOrNull(::find)
          else -> null
        }
      val header = find(data) ?: return null
      val photo =
        ((header["artwork"] ?: header["colorBackdropArtwork"]) as? JsonObject)?.get("dictionary")
          as? JsonObject ?: return null
      val motion =
        ((header["videoArtwork"] as? JsonObject)?.get("dictionary") as? JsonObject)?.get(
          "motionArtistSquare1x1"
        ) as? JsonObject
      val video = motion?.getString("video")?.takeIf(::appleMedia)
      val still = if (video != null) motion["previewFrame"] as? JsonObject ?: photo else photo
      val image = imageUrl(still, 1000, "jpg") ?: imageUrl(photo, 1000, "jpg") ?: return null
      val logo = (header["artistLogo"] as? JsonObject)?.get("dictionary") as? JsonObject
      val logoUrl = logo?.let { imageUrl(it, 900, "png") }
      val aspect =
        logo?.let {
          val height = it.getInt("height")
          if (height > 0) it.getInt("width").toFloat() / height else 1f
        } ?: 1f
      fun colour(key: String) =
        // The colours of the image actually shown (the motion portrait's frame when there is one).
        (still.getString(key) ?: photo.getString(key))
          ?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
          ?.toIntOrNull(16)
          ?.let { 0xff000000.toInt() or it }
      // The page colour and the text colours Apple picked to read on it (the same ones its own
      // artist page uses: the name artwork is tinted with the first).
      return ArtistVisuals(
        image,
        video,
        logoUrl,
        aspect.coerceIn(.1f, 15f),
        source,
        colour("bgColor"),
        colour("textColor1"),
        colour("textColor4"),
      )
    }

    private fun appleMedia(url: String): Boolean =
      runCatching {
          val uri = url.toHttpUrl()
          uri.isHttps && (uri.host == "mvod.itunes.apple.com" || uri.host.endsWith(".mzstatic.com"))
        }
        .getOrDefault(false)

    private fun imageUrl(data: JsonObject, width: Int, format: String): String? {
      val w = data.getInt("width")
      val h = data.getInt("height")
      if (w <= 0 || h <= 0) return null
      val template = data.getString("url") ?: return null
      val url =
        template
          .replace("{w}", width.toString())
          .replace("{h}", (width.toLong() * h / w).coerceIn(1, 4000).toString())
          .replace("{c}", "bb")
          .replace("{f}", format)
      return url.takeIf(::appleMedia)
    }
  }
}
