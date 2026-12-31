// Copyright (C) 2026 sh1vvy. Original Daylight OAuth account adapter.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.sh1vvy.daylight.core.*
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** Third-party OAuth is sent to the documented account API, not the Music website session API. */
internal class YouTubeAccountApi(
  private val client: OkHttpClient,
  private val music: suspend (List<String>) -> Map<String, Track>,
) {
  private suspend fun request(
    path: String,
    args: Map<String, String>,
    auth: CatalogAuth.OAuthBearer,
    post: Boolean = false,
    json: String? = null,
    method: String? = null,
  ): JsonObject =
    runInterruptible(Dispatchers.IO) {
      val url =
        "https://www.googleapis.com/youtube/v3/$path"
          .toHttpUrl()
          .newBuilder()
          .apply { args.forEach { (key, value) -> addQueryParameter(key, value) } }
          .build()
      val request =
        Request.Builder()
          .url(url)
          .header("Authorization", "Bearer ${auth.accessToken}")
          .apply {
            val body = json?.toRequestBody("application/json".toMediaType())
            if (method != null) method(method, body)
            else if (body != null) post(body)
            else if (post) post(ByteArray(0).toRequestBody())
          }
          .build()
      client.newCall(request).execute().use { response ->
        if (response.code == 401) throw AccountExpired()
        if (!response.isSuccessful)
          throw IOException("YouTube account request failed (${response.code})")
        if (response.code == 204) return@use JsonObject()
        val body = response.body ?: throw IOException("YouTube account response was empty")
        if (body.contentLength() > 4_000_000) throw IOException("Account response was too large")
        val source = body.source()
        source.request(4_000_001)
        if (source.buffer.size > 4_000_000) throw IOException("Account response was too large")
        val text = source.buffer.readUtf8()
        CatalogJson.parse(text)
      }
    }

  private suspend fun pages(
    path: String,
    args: Map<String, String>,
    auth: CatalogAuth.OAuthBearer,
  ): List<JsonObject> {
    val rows = mutableListOf<JsonObject>()
    var token: String? = null
    val seen = hashSetOf<String>()
    repeat(200) {
      val response =
        request(
          path,
          args +
            mapOf("maxResults" to "50") +
            (token?.let { mapOf("pageToken" to it) } ?: emptyMap()),
          auth,
        )
      val items =
        (response["items"] as? JsonArray)
          ?: throw IOException("YouTube account list was unavailable")
      rows.addAll(items.filterIsInstance<JsonObject>())
      token = response.getString("nextPageToken")
      if (token.isNullOrBlank()) return rows
      if (!seen.add(token)) throw IOException("YouTube repeated an account page")
    }
    throw IOException("Account sync did not finish; the saved library is preserved")
  }

  suspend fun profile(auth: CatalogAuth.OAuthBearer): AccountProfile {
    val result = request("channels", mapOf("part" to "snippet", "mine" to "true"), auth)
    val row =
      result.getArray("items")?.filterIsInstance<JsonObject>()?.firstOrNull()
        ?: throw IOException("No YouTube channel was returned; connect using the browser session")
    val snippet = row.getObject("snippet") ?: throw IOException("YouTube profile was unavailable")
    return AccountProfile(row.getString("id"), snippet.getString("title"), thumbnail(snippet))
  }

  suspend fun liked(auth: CatalogAuth.OAuthBearer): LikedCollection {
    val ids =
      pages("videos", mapOf("part" to "snippet,contentDetails", "myRating" to "like"), auth)
        .mapNotNull { it.getString("id") }
    // A category-10 video is not necessarily a song (covers, vlogs and shorts can use Music).
    // Discard Data API display metadata and validate every exact identity with Music instead.
    return LikedCollection(music(ids).values.filter(Track::isPlayableMusic).distinctBy(Track::key))
  }

  suspend fun playlists(auth: CatalogAuth.OAuthBearer): List<CatalogCard> =
    pages("playlists", mapOf("part" to "snippet,contentDetails", "mine" to "true"), auth)
      .mapNotNull { row ->
        val snippet = row.getObject("snippet") ?: return@mapNotNull null
        val id = row.getString("id") ?: return@mapNotNull null
        CatalogCard(
          "VL$id",
          snippet.getString("title", "Playlist"),
          snippet.getString("channelTitle", ""),
          thumbnail(snippet),
          browseId = "VL$id",
        )
      }

  suspend fun collection(id: String, auth: CatalogAuth.OAuthBearer): List<Track> {
    val ids =
      pages(
          "playlistItems",
          mapOf("part" to "snippet,contentDetails", "playlistId" to id.removePrefix("VL")),
          auth,
        )
        .mapNotNull { it.getObject("contentDetails")?.getString("videoId") }
    val tracks = music(ids).filterValues(Track::isPlayableMusic)
    return ids.mapNotNull(tracks::get)
  }

  /** A new private playlist; returns its id. */
  suspend fun createPlaylist(title: String, auth: CatalogAuth.OAuthBearer): String {
    val body =
      CatalogJson.obj(
        "snippet" to CatalogJson.obj("title" to title),
        "status" to CatalogJson.obj("privacyStatus" to "private"),
      )
    return request("playlists", mapOf("part" to "snippet,status"), auth, json = com.grack.nanojson.JsonWriter.string(body)).getString("id")
      ?: throw IOException("YouTube didn't make the playlist")
  }

  suspend fun addToPlaylist(playlistId: String, track: Track, auth: CatalogAuth.OAuthBearer) {
    val body =
      CatalogJson.obj(
        "snippet" to
          CatalogJson.obj(
            "playlistId" to playlistId,
            "resourceId" to CatalogJson.obj("kind" to "youtube#video", "videoId" to track.sourceId),
          )
      )
    request("playlistItems", mapOf("part" to "snippet"), auth, json = com.grack.nanojson.JsonWriter.string(body))
  }

  @Volatile private var channel: Pair<String, String>? = null

  /** Whether the signed-in channel made playlist [id] (bare id). */
  suspend fun owns(id: String, auth: CatalogAuth.OAuthBearer): Boolean {
    val mine =
      channel?.takeIf { it.first == auth.subject }?.second
        ?: profile(auth).id.also { channel = auth.subject to it }
    return playlist(id, auth)?.getString("channelId") == mine
  }

  private suspend fun playlist(id: String, auth: CatalogAuth.OAuthBearer): JsonObject? =
    request("playlists", mapOf("part" to "snippet", "id" to id), auth)
      .getArray("items")?.filterIsInstance<JsonObject>()?.firstOrNull()?.getObject("snippet")

  suspend fun editablePlaylist(id: String, auth: CatalogAuth.OAuthBearer): EditablePlaylist? {
    if (!owns(id, auth)) return null
    val title = playlist(id, auth)?.getString("title").orEmpty()
    val rows =
      pages("playlistItems", mapOf("part" to "contentDetails", "playlistId" to id), auth).mapNotNull { row ->
        val item = row.getString("id") ?: return@mapNotNull null
        val video = row.getObject("contentDetails")?.getString("videoId") ?: return@mapNotNull null
        item to video
      }
    val tracks = music(rows.map { it.second }.distinct()).filterValues(Track::isPlayableMusic)
    return EditablePlaylist(title, rows.mapNotNull { (item, video) -> tracks[video]?.let { CollectionItem(it, itemId = item, videoId = video) } })
  }

  /** The Data API takes one change per request; they're sent in order and stop at the first refusal. */
  suspend fun editPlaylist(id: String, edits: List<PlaylistEdit>, auth: CatalogAuth.OAuthBearer) {
    fun item(row: CollectionItem) = row.itemId ?: throw IOException("YouTube didn't name this row")
    edits.forEach { edit ->
      when (edit) {
        is PlaylistEdit.Rename -> {
          // An update replaces the whole snippet: the description is sent back as it was.
          val description = playlist(id, auth)?.getString("description").orEmpty()
          val body = CatalogJson.obj("id" to id, "snippet" to CatalogJson.obj("title" to edit.title, "description" to description))
          request("playlists", mapOf("part" to "snippet"), auth, json = com.grack.nanojson.JsonWriter.string(body), method = "PUT")
        }
        is PlaylistEdit.Remove -> request("playlistItems", mapOf("id" to item(edit.item)), auth, method = "DELETE")
        is PlaylistEdit.Move -> {
          val body =
            CatalogJson.obj(
              "id" to item(edit.item),
              "snippet" to
                CatalogJson.obj(
                  "playlistId" to id,
                  "resourceId" to CatalogJson.obj("kind" to "youtube#video", "videoId" to (edit.item.videoId ?: edit.item.track.sourceId)),
                  "position" to edit.position,
                ),
            )
          request("playlistItems", mapOf("part" to "snippet"), auth, json = com.grack.nanojson.JsonWriter.string(body), method = "PUT")
        }
      }
    }
  }

  suspend fun deletePlaylist(id: String, auth: CatalogAuth.OAuthBearer) {
    request("playlists", mapOf("id" to id), auth, method = "DELETE")
  }

  suspend fun like(track: Track, liked: Boolean, auth: CatalogAuth.OAuthBearer) {
    request(
      "videos/rate",
      mapOf("id" to track.sourceId, "rating" to if (liked) "like" else "none"),
      auth,
      true,
    )
  }

  companion object {
    private fun thumbnail(snippet: JsonObject): String? =
      snippet
        .getObject("thumbnails")
        ?.values
        ?.filterIsInstance<JsonObject>()
        ?.maxByOrNull { it.getInt("width", 0) }
        ?.getString("url")
  }
}
