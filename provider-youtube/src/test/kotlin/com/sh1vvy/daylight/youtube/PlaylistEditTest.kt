// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Test

class PlaylistEditTest {
  private val auth = CatalogAuth.OAuthBearer("fixture-token", "fixture-subject")

  private fun row(videoId: String, setVideoId: String) =
    CatalogJson.obj(
      "musicResponsiveListItemRenderer" to
        CatalogJson.obj("playlistItemData" to CatalogJson.obj("videoId" to videoId, "playlistSetVideoId" to setVideoId))
    )

  @Test
  fun ownedPlaylistPageIsEditableAndNamesEveryRow() {
    val header = CatalogJson.obj("title" to CatalogJson.obj("runs" to JsonArray(listOf(CatalogJson.obj("text" to "Late night")))))
    val owned =
      CatalogJson.obj(
        "header" to CatalogJson.obj("musicEditablePlaylistDetailHeaderRenderer" to CatalogJson.obj("header" to CatalogJson.obj("musicResponsiveHeaderRenderer" to header))),
        "contents" to JsonArray(listOf(row("abcdefghijk", "set-1"), row("lmnopqrstuv", "set-2"))),
      )
    assertTrue(CatalogJson.editablePlaylist(owned))
    assertEquals("Late night", CatalogJson.playlistTitle(owned))
    assertEquals(listOf("abcdefghijk" to "set-1", "lmnopqrstuv" to "set-2"), CatalogJson.playlistRows(owned))
    val saved = CatalogJson.obj("header" to CatalogJson.obj("musicResponsiveHeaderRenderer" to header))
    assertFalse(CatalogJson.editablePlaylist(saved))
  }

  @Test
  fun oauthEditsGoOneByOneAsPutAndDelete() =
    runBlocking<Unit> {
      val sent = mutableListOf<Triple<String, String, String>>()
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val request = chain.request()
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            sent += Triple(request.method, request.url.encodedPath.substringAfterLast('/') + "?" + request.url.query, body)
            val reply =
              if (request.method == "GET") """{"items":[{"snippet":{"title":"Old","description":"Kept words","channelId":"UCme"}}]}"""
              else "{}"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (request.method == "DELETE") 204 else 200).message("OK")
              .body(reply.toResponseBody("application/json".toMediaType())).build()
          }
          .build()
      val api = YouTubeAccountApi(client) { emptyMap() }
      val song = Track("youtube", "abcdefghijk", "Song", "Artist", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
      val row = CollectionItem(song, itemId = "item-1", videoId = "videoInList")
      api.editPlaylist("PLx", listOf(PlaylistEdit.Rename("New"), PlaylistEdit.Remove(row), PlaylistEdit.Move(row, null, 2)), auth)
      val writes = sent.filter { it.first != "GET" }
      assertEquals(listOf("PUT", "DELETE", "PUT"), writes.map { it.first })
      assertTrue(writes[0].third.contains("\"title\":\"New\"") && writes[0].third.contains("Kept words"))
      assertEquals("playlistItems?id=item-1", writes[1].second)
      val move = CatalogJson.parse(writes[2].third)
      assertEquals(2, move.getObject("snippet").getInt("position"))
      assertEquals("videoInList", move.getObject("snippet").getObject("resourceId").getString("videoId"))
      api.deletePlaylist("PLx", auth)
      assertEquals(Triple("DELETE", "playlists?id=PLx", ""), sent.last())
    }
}
