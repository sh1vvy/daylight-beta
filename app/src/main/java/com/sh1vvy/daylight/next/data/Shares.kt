// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What a Daylight link points at: a song by its YouTube Music id, or a shared playlist. */
internal sealed interface SharedLink {
  data class Song(val id: String) : SharedLink

  data class Playlist(val id: String) : SharedLink
}

/** A playlist someone shared, as its snapshot holds it. */
internal data class SharedPlaylist(val id: String, val title: String, val by: String, val artwork: String?, val tracks: List<Track>)

/**
 * Daylight's own share links (fm/src/shares.js keeps playlists, site/share.js shows both).
 *
 * A song's link is its id: streamdaylight.tech/s/{videoId}, nothing stored. A playlist's is a
 * snapshot of its songs, written through the gate under a short id the server picks, kept until
 * this install stops sharing it; sharing it again updates the same link.
 */
internal class Shares(context: Context, private val gate: Gate) {
  private val prefs = context.getSharedPreferences("shares", Context.MODE_PRIVATE)

  /** The link for [playlistId] as it is now: written (or updated) on the server first. Null when that failed. */
  suspend fun sharePlaylist(playlistId: String, title: String, by: String, artwork: String?, tracks: List<Track>): String? {
    val body = snapshotJson(title, by, artwork, tracks).toString().toByteArray()
    prefs.getString(playlistId, null)?.let { known ->
      when (write("/v1/shares/$known", "PUT", body)) {
        200 -> return playlistLink(known)
        403, 404 -> prefs.edit().remove(playlistId).apply()
        else -> return null
      }
    }
    val made =
      gate.call("/v1/shares", "POST", "application/json", body) { c ->
        if (c.responseCode == 201) JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("id").takeIf(::validShareId) else null
      } ?: return null
    prefs.edit().putString(playlistId, made).apply()
    return playlistLink(made)
  }

  /** Stops sharing [playlistId], if it was shared from here: its link then shows that it's gone. */
  suspend fun stopSharing(playlistId: String) {
    val known = prefs.getString(playlistId, null) ?: return
    when (write("/v1/shares/$known", "DELETE", null)) {
      200, 403, 404 -> prefs.edit().remove(playlistId).apply()
    }
  }

  /** A shared playlist, read from the server (no pass needed). Null when it's gone or unreachable. */
  suspend fun playlist(id: String, provider: String): SharedPlaylist? =
    withContext(Dispatchers.IO) {
      if (!validShareId(id)) return@withContext null
      val c = (URL(gate.url("/v1/shares/$id")).openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        readTimeout = 15_000
      }
      try {
        if (c.responseCode != 200) return@withContext null
        parsePlaylist(JSONObject(c.inputStream.bufferedReader().use { it.readText() }), provider)
      } catch (_: Exception) {
        null
      } finally {
        c.disconnect()
      }
    }

  private suspend fun write(path: String, method: String, body: ByteArray?): Int? =
    gate.call(path, method, if (body != null) "application/json" else null, body) { it.responseCode }

  companion object {
    const val SITE = "https://streamdaylight.tech"
    private const val HOST = "streamdaylight.tech"
    /** Prefix of a shared playlist's id inside the app, so its page knows where its songs come from. */
    const val PLAYLIST_PREFIX = "DLS"
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private val SHARE_ID = Regex("[A-HJ-NP-Za-km-z2-9]{10}")

    fun validShareId(id: String) = SHARE_ID.matches(id)

    fun playlistLink(id: String) = "$SITE/p/$id"

    /** The link for [track]: Daylight's own for YouTube Music songs, song.link's otherwise. */
    fun songLink(track: Track): String =
      if (track.provider == "youtube" && VIDEO_ID.matches(track.sourceId)) "$SITE/s/${track.sourceId}" else "https://song.link/y/${track.sourceId}"

    /** A Daylight link in [scheme]://[host]/[path], or null when it's something else. */
    fun parse(scheme: String?, host: String?, path: String?): SharedLink? {
      if (scheme != "https" || (host != HOST && host != "www.$HOST")) return null
      val parts = path.orEmpty().trim('/').split('/')
      if (parts.size != 2) return null
      return when (parts[0]) {
        "s" -> parts[1].takeIf(VIDEO_ID::matches)?.let(SharedLink::Song)
        "p" -> parts[1].takeIf(SHARE_ID::matches)?.let(SharedLink::Playlist)
        else -> null
      }
    }

    // Only what the shared page needs; covers only when they're on the web (a cover you picked
    // from your phone stays on it, and the page builds a mosaic from the songs instead).
    internal fun snapshotJson(title: String, by: String, artwork: String?, tracks: List<Track>): JSONObject =
      JSONObject()
        .put("title", title)
        .put("by", by)
        .put("art", artwork?.takeIf { it.startsWith("https://") } ?: JSONObject.NULL)
        .put(
          "tracks",
          JSONArray().apply {
            tracks.filter { it.provider == "youtube" && VIDEO_ID.matches(it.sourceId) }.take(1_000).forEach { t ->
              put(
                JSONObject()
                  .put("id", t.sourceId)
                  .put("title", t.title)
                  .put("artist", t.artist)
                  .put("art", t.artwork?.takeIf { it.startsWith("https://") } ?: JSONObject.NULL)
                  .put("ms", t.durationMs)
                  .put("video", t.isMusicVideo)
              )
            }
          },
        )

    internal fun parsePlaylist(o: JSONObject, provider: String): SharedPlaylist {
      val list = o.getJSONArray("tracks")
      val tracks =
        (0 until list.length()).mapNotNull { i ->
          val t = list.getJSONObject(i)
          val id = t.optString("id").takeIf(VIDEO_ID::matches) ?: return@mapNotNull null
          Track(
            provider = provider,
            sourceId = id,
            title = t.optString("title"),
            artist = t.optString("artist"),
            artwork = t.optString("art").takeIf { it.startsWith("https://") },
            durationMs = t.optLong("ms"),
            provenance = if (t.optBoolean("video")) TrackProvenance.MUSIC_VIDEO else TrackProvenance.MUSIC_CATALOG_AUDIO,
          )
        }
      return SharedPlaylist(o.getString("id"), o.optString("title"), o.optString("by"), o.optString("art").takeIf { it.startsWith("https://") }, tracks)
    }
  }
}
