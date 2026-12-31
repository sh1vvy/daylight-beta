// Copyright (C) 2026 sh1vvy. Original Daylight public artist adapter.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonWriter
import com.sh1vvy.daylight.core.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory

/** Public artist browsing is separate from account sync and cannot carry another user's session. */
class YouTubeArtistCatalog : ArtistCatalog {
  private val lane = Semaphore(2)
  private val initialize by lazy { YouTubeProvider() }
  private val client =
    OkHttpClient.Builder()
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .callTimeout(30, TimeUnit.SECONDS)
      .build()
  private val art = AppleArtistVisuals(client)
  @Volatile private var version: String? = null

  override suspend fun searchArtists(query: String): List<CatalogCard> =
    lane.withPermit {
      if (query.trim().length < 2) return@withPermit emptyList()
      initialize
      runInterruptible(Dispatchers.IO) {
        val search =
          ServiceList.YouTube.getSearchExtractor(
            query.take(200),
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS),
            "",
          )
        search.fetchPage()
        search.initialPage.items
          .filterIsInstance<ChannelInfoItem>()
          .mapNotNull {
            val id = it.url.substringAfterLast('/').substringBefore('?')
            if (!id.matches(Regex("UC[A-Za-z0-9_-]{22}"))) null
            else
              CatalogCard(
                id,
                it.name,
                artwork = YouTubeProvider.bestArtwork(it.thumbnails),
                browseId = id,
                kind = "artist",
              )
          }
          .distinctBy(CatalogCard::id)
          .take(8)
      }
    }

  // About one artist request in seven, YouTube answers with a cut-down page: the header and one
  // shelf (often "Playlists by"), no songs, no albums. It looks valid, so it's asked again.
  override suspend fun profile(id: String, name: String): ArtistProfile {
    require(id.matches(Regex("UC[A-Za-z0-9_-]{22}")))
    var best = fetch(id, name)
    repeat(2) {
      if (best.tracks.isNotEmpty()) return best
      val again = fetch(id, name)
      if (again.richness > best.richness) best = again
    }
    return best
  }

  private suspend fun fetch(id: String, name: String): ArtistProfile =
    lane.withPermit {
      val data =
        runInterruptible(Dispatchers.IO) {
          val clientVersion =
            version
              ?: run {
                val request =
                  Request.Builder()
                    .url("https://music.youtube.com/?hl=en")
                    .header("User-Agent", YouTubeCatalog.USER_AGENT)
                    .build()
                client
                  .newCall(request)
                  .execute()
                  .use { response ->
                    Regex("\"INNERTUBE_CLIENT_VERSION\":\"([0-9.]+)\"")
                      .find(response.body?.string().orEmpty())
                      ?.groupValues
                      ?.get(1) ?: "1.20261013.15.00"
                  }
                  .also { version = it }
              }
          val body =
            CatalogJson.obj(
              "browseId" to id,
              "context" to
                CatalogJson.obj(
                  "client" to
                    CatalogJson.obj(
                      "clientName" to "WEB_REMIX",
                      "clientVersion" to clientVersion,
                      "hl" to "en",
                      "gl" to "US",
                    )
                ),
            )
          val request =
            Request.Builder()
              .url("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false")
              .header("Origin", "https://music.youtube.com")
              .header("User-Agent", YouTubeCatalog.USER_AGENT)
              .post(JsonWriter.string(body).toRequestBody("application/json".toMediaType()))
              .build()
          client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Artist HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Artist response was empty")
          }
        }
      withContext(Dispatchers.Default) { ArtistJson.profile(id, name, CatalogJson.parse(data)) }
    }

  override suspend fun visuals(name: String): ArtistVisuals? = lane.withPermit { art.find(name) }
}
