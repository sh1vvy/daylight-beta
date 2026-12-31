// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

class SpotifyApiTest {
  private fun api(responder: (Request) -> Pair<Int, String>) =
    SpotifyApi(
      "client",
      "daylight://spotify-callback",
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val (code, body) = responder(chain.request())
          Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        }
        .build(),
      now = { 1_000L },
    )

  @Test
  fun pkceChallengeIsBase64UrlSha256WithoutPadding() {
    // Worked out separately (Python hashlib + urlsafe_b64encode, padding stripped).
    assertEquals("BpH2rIhSajJDeoZHYVUruumqcVYgIaa8JsaXI0NRT6A", SpotifyApi.challenge("dBjftJeZ4CVP-mJ92K9uLsEeKjEAlb6TQ8w8NDc2ExgR"))
    val verifier = SpotifyApi("c", "r").verifier()
    assertEquals(64, verifier.length)
    assertTrue(verifier.all { it.isLetterOrDigit() || it in "-._~" })
  }

  @Test
  fun fullPlaylistAcrossPagesInBothFieldShapes() = runBlocking {
    val seen = mutableListOf<String>()
    val spotify =
      api { request ->
        seen += request.url.encodedPath + "?" + request.url.query
        assertEquals("Bearer token", request.header("Authorization"))
        when {
          request.url.encodedPath.endsWith("/items") && request.url.queryParameter("page") == null ->
            200 to """{"items":[{"item":{"type":"track","name":"One","artists":[{"name":"A"},{"name":"B"}],"album":{"name":"Al"},"duration_ms":1000}},{"item":{"type":"episode","name":"Pod"}}],"next":"https://api.spotify.com/v1/playlists/p/items?page=2"}"""
          request.url.encodedPath.endsWith("/items") -> 200 to """{"items":[{"track":{"name":"Two","artists":[{"name":"C"}],"duration_ms":2000}}],"next":null}"""
          else -> 200 to """{"name":"Mine","images":[{"url":"https://i.scdn.co/x"}]}"""
        }
      }
    val playlist = assertNotNull(spotify.playlist("token", "p"))
    assertEquals("Mine", playlist.name)
    assertEquals(listOf(ImportedTrack("One", "A, B", "Al", 1000), ImportedTrack("Two", "C", null, 2000)), playlist.tracks)
  }

  @Test
  fun someoneElsesPlaylistGivesNoSongs() = runBlocking {
    val spotify = api { request -> if (request.url.encodedPath.endsWith("/items")) 403 to "{}" else 200 to """{"name":"Theirs"}""" }
    assertNull(spotify.playlist("token", "p"))
    // Metadata only (the items field absent) is the same answer.
    val metadataOnly = api { request -> if (request.url.encodedPath.endsWith("/items")) 200 to """{"href":"x"}""" else 200 to """{"name":"Theirs"}""" }
    assertNull(metadataOnly.playlist("token", "p"))
  }

  @Test
  fun tokensKeepTheOldRefreshWhenSpotifySendsNone() = runBlocking {
    val spotify = api { 200 to """{"access_token":"new","expires_in":3600}""" }
    val tokens = spotify.refresh(SpotifyTokens("old", "keep", 0))
    assertEquals(SpotifyTokens("new", "keep", 1_000L + 3_600_000 - 60_000), tokens)
  }
}
