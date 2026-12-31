// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.sh1vvy.daylight.core.ImportService
import com.sh1vvy.daylight.core.ImportedPlaylist
import com.sh1vvy.daylight.core.ImportedTrack
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Spotify tokens: [expiresAt] in epoch ms. */
data class SpotifyTokens(val access: String, val refresh: String, val expiresAt: Long)

/** One of your Spotify playlists, to choose from. [total] is null when Spotify doesn't say. */
data class SpotifyPlaylist(val id: String, val name: String, val artwork: String?, val total: Int?)

/**
 * Spotify's Web API with the PKCE sign-in (no client secret in the app). Since February 2026 a
 * Development Mode app reads the songs only of playlists the signed-in user owns or collaborates
 * on; for any other playlist [playlist] returns null and the public link's page is used instead.
 */
class SpotifyApi(
  private val clientId: String,
  private val redirect: String,
  private val client: OkHttpClient =
    OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build(),
  private val now: () -> Long = System::currentTimeMillis,
) {
  val configured: Boolean
    get() = clientId.isNotBlank()

  /** A PKCE verifier: 64 characters from the unreserved set. */
  fun verifier(): String {
    val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    val random = SecureRandom()
    return String(CharArray(64) { chars[random.nextInt(chars.length)] })
  }

  fun authUrl(verifier: String, state: String): String =
    "https://accounts.spotify.com/authorize".toHttpUrl().newBuilder()
      .addQueryParameter("client_id", clientId)
      .addQueryParameter("response_type", "code")
      .addQueryParameter("redirect_uri", redirect)
      .addQueryParameter("code_challenge_method", "S256")
      .addQueryParameter("code_challenge", challenge(verifier))
      .addQueryParameter("state", state)
      .addQueryParameter("scope", "playlist-read-private playlist-read-collaborative")
      .build().toString()

  suspend fun exchange(code: String, verifier: String): SpotifyTokens =
    tokens(FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", redirect).add("client_id", clientId).add("code_verifier", verifier).build(), null)

  suspend fun refresh(tokens: SpotifyTokens): SpotifyTokens =
    tokens(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", tokens.refresh).add("client_id", clientId).build(), tokens.refresh)

  private suspend fun tokens(form: FormBody, previousRefresh: String?): SpotifyTokens =
    runInterruptible(Dispatchers.IO) {
      val request = Request.Builder().url("https://accounts.spotify.com/api/token").post(form).build()
      client.newCall(request).execute().use { response ->
        val body = CatalogJson.parse(response.body?.string() ?: throw IOException("Spotify sign-in answered nothing"))
        if (!response.isSuccessful) throw SpotifySignedOut(body.getString("error_description") ?: "Spotify sign-in failed (${response.code})")
        SpotifyTokens(
          body.getString("access_token") ?: throw IOException("Spotify gave no token"),
          body.getString("refresh_token") ?: previousRefresh ?: throw IOException("Spotify gave no refresh token"),
          now() + body.getLong("expires_in", 3600) * 1000 - 60_000,
        )
      }
    }

  /** The signed-in name, for "Connected as …". */
  suspend fun name(access: String): String =
    get("https://api.spotify.com/v1/me", access).let { it.getString("display_name")?.takeIf(String::isNotBlank) ?: it.getString("id", "Spotify") }

  /** Your playlists (made or followed), newest first as Spotify keeps them. */
  suspend fun myPlaylists(access: String): List<SpotifyPlaylist> {
    val all = mutableListOf<SpotifyPlaylist>()
    var url: String? = "https://api.spotify.com/v1/me/playlists?limit=50"
    repeat(20) {
      val page = get(url ?: return all, access)
      page.getArray("items").objects().forEach { row ->
        val id = row.getString("id") ?: return@forEach
        val count = (row.objectAt("items") ?: row.objectAt("tracks"))?.getInt("total", -1)?.takeIf { it >= 0 }
        all += SpotifyPlaylist(id, row.getString("name", "Playlist"), row.getArray("images").objects().firstOrNull()?.getString("url"), count)
      }
      url = page.getString("next")
    }
    return all
  }

  /** A playlist's songs in full, or null when Spotify shares only its details (not yours). */
  suspend fun playlist(access: String, id: String): ImportedPlaylist? {
    val head = get("https://api.spotify.com/v1/playlists/$id?fields=name,images", access)
    val tracks = mutableListOf<ImportedTrack>()
    var url: String? = "https://api.spotify.com/v1/playlists/$id/items?limit=50&additional_types=track"
    repeat(400) {
      val page =
        try {
          get(url ?: return@repeat, access)
        } catch (forbidden: SpotifyForbidden) {
          if (tracks.isEmpty()) return null else throw forbidden
        }
      // No items field at all: Spotify shares only the playlist's details.
      val rows = page.arrayAt("items") ?: return if (tracks.isEmpty()) null else done(head, tracks)
      rows.objects().forEach { row ->
        val song = row.objectAt("item") ?: row.objectAt("track") ?: return@forEach
        if (song.getString("type", "track") != "track") return@forEach
        val title = song.getString("name")?.takeIf(String::isNotBlank) ?: return@forEach
        tracks += ImportedTrack(title, song.getArray("artists").objects().mapNotNull { it.getString("name") }.joinToString(", "), song.getObject("album")?.getString("name"), song.getLong("duration_ms", 0))
      }
      url = page.getString("next")
      if (url == null) return done(head, tracks)
    }
    return done(head, tracks)
  }

  private fun done(head: JsonObject, tracks: List<ImportedTrack>) =
    ImportedPlaylist(ImportService.SPOTIFY, head.getString("name", "Playlist"), head.getArray("images").objects().firstOrNull()?.getString("url"), tracks)

  private suspend fun get(url: String, access: String): JsonObject =
    runInterruptible(Dispatchers.IO) {
      val request = Request.Builder().url(url).header("Authorization", "Bearer $access").build()
      client.newCall(request).execute().use { response ->
        when (response.code) {
          401 -> throw SpotifySignedOut("Spotify needs you to sign in again")
          403, 404 -> throw SpotifyForbidden()
        }
        if (!response.isSuccessful) throw IOException("Spotify HTTP ${response.code}")
        CatalogJson.parse(response.body?.string() ?: throw IOException("Spotify answered nothing"))
      }
    }

  private fun JsonArray?.objects(): List<JsonObject> = this?.filterIsInstance<JsonObject>().orEmpty()

  // nanojson hands back an empty object or array for a missing key; these say "absent" instead.
  private fun JsonObject.objectAt(key: String): JsonObject? = get(key) as? JsonObject

  private fun JsonObject.arrayAt(key: String): JsonArray? = get(key) as? JsonArray

  companion object {
    fun challenge(verifier: String): String =
      Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
  }
}

/** The Spotify sign-in no longer holds; sign in again. */
class SpotifySignedOut(message: String) : IOException(message)

/** Spotify won't share this (not your playlist, or gone). */
class SpotifyForbidden : IOException("Spotify won't share that playlist")
