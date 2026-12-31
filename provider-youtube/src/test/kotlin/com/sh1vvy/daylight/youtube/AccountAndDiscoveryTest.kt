// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test

class AccountAndDiscoveryTest {
  private val auth = CatalogAuth.OAuthBearer("fixture-token", "fixture-subject")

  private fun client(responder: (Request) -> String) =
    OkHttpClient.Builder()
      .addInterceptor { chain ->
        val request = chain.request()
        assertEquals("www.googleapis.com", request.url.host)
        assertEquals("Bearer fixture-token", request.header("Authorization"))
        assertNull(request.header("Cookie"))
        Response.Builder()
          .request(request)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(responder(request).toResponseBody("application/json".toMediaType()))
          .build()
      }
      .build()

  @Test
  fun oauthUsesAccountApiAndMusicLikesAcrossPagesWithoutWebsiteCookies() =
    runBlocking<Unit> {
      val requests = mutableListOf<Request>()
      val first =
        Track(
          "youtube",
          "abcdefghijk",
          "First",
          "Artist",
          durationMs = 200_000,
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      val second =
        Track(
          "youtube",
          "lmnopqrstuv",
          "Second",
          "Artist",
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      val api =
        YouTubeAccountApi(
          client { request ->
            requests += request
            when {
              request.url.encodedPath.endsWith("channels") ->
                """{"items":[{"id":"UCowner","snippet":{"title":"Owner"}}]}"""
              request.url.queryParameter("pageToken") == null ->
                """{"items":[{"id":"abcdefghijk","snippet":{"title":"User video title","channelTitle":"Uploader","categoryId":"10"}},{"id":"notmusic123","snippet":{"title":"A short using Music category","categoryId":"10"}}],"nextPageToken":"next"}"""
              else ->
                """{"items":[{"id":"lmnopqrstuv","snippet":{"title":"Different video title","categoryId":"10"}}]}"""
            }
          },
          { ids ->
            assertEquals(listOf("abcdefghijk", "notmusic123", "lmnopqrstuv"), ids)
            mapOf(first.sourceId to first, second.sourceId to second)
          },
        )
      assertEquals("Owner", api.profile(auth).name)
      val songs = api.liked(auth).tracks
      assertEquals(listOf("First", "Second"), songs.map(Track::title))
      assertEquals(200_000, songs.first().durationMs)
      assertEquals("Artist", songs.first().artist)
      assertEquals(3, requests.size)
    }

  @Test
  fun malformedAndRepeatingAccountPagesDoNotBecomeEmptyLibraries() =
    runBlocking<Unit> {
      assertFailsWith<IOException> { YouTubeAccountApi(client { "{}" }) { emptyMap() }.liked(auth) }
      assertFailsWith<IOException> {
        YouTubeAccountApi(client { """{"items":[],"nextPageToken":"same"}""" }) { emptyMap() }
          .liked(auth)
      }
    }

  @Test
  fun moodRoutesRetainDistinctParamsThroughTheMetadataCache() {
    val raw =
      """{"gridRenderer":{"header":{"gridHeaderRenderer":{"title":{"runs":[{"text":"Moods & moments"}]}}},"items":[{"musicNavigationButtonRenderer":{"buttonText":{"runs":[{"text":"Chill"}]},"clickCommand":{"browseEndpoint":{"browseId":"FEmusic_moods_and_genres_category","params":"first"}}}},{"musicNavigationButtonRenderer":{"buttonText":{"runs":[{"text":"Focus"}]},"clickCommand":{"browseEndpoint":{"browseId":"FEmusic_moods_and_genres_category","params":"second"}}}}]}}"""
    val feed = CatalogJson.categories(CatalogJson.parse(raw))
    assertEquals(2, feed.sections.single().cards.size)
    assertEquals(listOf("first", "second"), feed.sections.single().cards.map { it.params })
    assertEquals(feed, CatalogJson.decodeHome(CatalogJson.encodeHome(feed)))
  }

  @Test
  fun selectedBrowserAccountHeadersStayScoped() {
    val builder = Request.Builder().url("https://music.youtube.com/")
    YouTubeCatalog.applyAuthorization(
      builder,
      CatalogAuth.Cookie("SAPISID=fixture", "2", "channel"),
      100,
    )
    assertEquals("2", builder.build().header("X-Goog-AuthUser"))
    YouTubeCatalog.applyAuthorization(builder, null, 100)
    assertNull(builder.build().header("X-Goog-AuthUser"))
  }

  @Test
  fun liveDiscoverIncludesRealMoodsAndCategoryPlaylists() =
    runBlocking<Unit> {
      assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
      val catalog = YouTubeCatalog()
      val feed = catalog.home(null, true)
      val categories = feed.sections.flatMap { it.cards }.filter { it.kind == "category" }
      assertTrue(categories.size > 10)
      val category = categories.first()
      val detail = catalog.category(category.browseId!!, category.params, null)
      assertTrue(detail.sections.flatMap { it.cards }.any { it.kind == "playlist" })
      println(
        "Discover: ${categories.size} moods/genres; selected category ${detail.sections.sumOf { it.cards.size }} cards"
      )
    }
}
