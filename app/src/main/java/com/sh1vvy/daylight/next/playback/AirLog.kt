// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import org.json.JSONArray
import org.json.JSONObject

/** A song that aired on a station while you listened: what it was and when it began (epoch ms). */
data class AirSong(val entry: String, val key: String, val title: String, val artist: String, val artwork: String?, val at: Long)

/**
 * What a Daylight FM station has played since you tuned in, oldest first. Written by the listening
 * service as each song actually starts, so it holds real plays only, and kept until you tune out.
 */
data class AirLog(val station: String, val tunedAt: Long, val songs: List<AirSong> = emptyList()) {
  /** Adds the song that just began, once; the log keeps the latest [MAX_SONGS]. */
  fun aired(song: AirSong): AirLog =
    if (songs.lastOrNull()?.entry == song.entry) this else copy(songs = (songs + song).takeLast(MAX_SONGS))

  fun encode(): String =
    JSONObject()
      .put("station", station)
      .put("tuned", tunedAt)
      .put(
        "songs",
        JSONArray().apply {
          songs.forEach {
            put(JSONObject().put("entry", it.entry).put("key", it.key).put("title", it.title).put("artist", it.artist).put("artwork", it.artwork).put("at", it.at))
          }
        },
      )
      .toString()

  companion object {
    const val MAX_SONGS = 100

    fun decode(json: String?): AirLog? =
      json?.takeIf { it.isNotBlank() }?.let {
        runCatching {
          val o = JSONObject(it)
          val songs = o.getJSONArray("songs")
          AirLog(
            o.getString("station"),
            o.getLong("tuned"),
            (0 until songs.length()).map { i ->
              val s = songs.getJSONObject(i)
              AirSong(s.getString("entry"), s.getString("key"), s.getString("title"), s.getString("artist"), s.optString("artwork").takeIf(String::isNotEmpty), s.getLong("at"))
            }.filter { it.at >= o.getLong("tuned") }, // Nothing from before you tuned in.
          )
        }.getOrNull()
      }
  }
}
