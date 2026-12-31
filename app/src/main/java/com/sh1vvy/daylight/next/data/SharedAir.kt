// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import com.sh1vvy.daylight.core.Playout
import com.sh1vvy.daylight.core.Slot
import com.sh1vvy.daylight.core.Talk
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.youtube.CatalogJson
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Daylight FM's shared stations on its server (fm.streamdaylight.tech): one log per station and
 * music region that every phone there plays in step, and the host's links in it, voiced once.
 * A phone reads it ([read]); the first to need the next hour writes it ([write]), through the
 * [Gate], so only the real app on a real phone can.
 */
internal class SharedAir(private val context: Context, private val gate: Gate) {
  /** A link on the air between two songs: who says it, what, where, and its voiced clip. */
  data class Link(val id: String, val talk: Talk, val host: String?, val text: String, val url: String)

  /** A link a phone is posting: the change it's for, its words, and its host's voice. */
  data class Posted(val from: String, val to: String, val text: String, val voice: String, val delivery: String, val talk: Talk, val host: String?)

  data class Air(val log: Playout, val links: Map<String, Link>)

  suspend fun read(stationId: String, region: String, from: Long): Air? =
    get("$BASE/v1/air/$stationId/$region?from=$from")?.let { decode(stationId, it) }

  /** Adds [tracks] after [after], with [links] for their changes; the log as the server has it after. */
  suspend fun write(stationId: String, region: String, after: Long, zone: java.time.ZoneId, tracks: List<Track>, links: List<Posted>): Air? {
    val body =
      JSONObject()
        .put("after", after)
        .put("overlapMs", com.sh1vvy.daylight.core.DaylightFm.SHARED_OVERLAP_MS)
        .put("zone", zone.id)
        .put("slots", JSONArray(tracks.map { JSONObject().put("key", it.key).put("t", CatalogJson.encodeTracks(listOf(it))).put("lengthMs", length(it)) }))
        .put(
          "links",
          JSONArray(links.map {
            JSONObject().put("from", it.from).put("to", it.to).put("text", it.text).put("voice", it.voice).put("delivery", it.delivery).put("talk", it.talk.name).put("host", it.host)
          }),
        )
    return gate.call("/v1/air/$stationId/$region", "POST", "application/json", body.toString().toByteArray()) { c ->
      if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().use { it.readText() }) else null.also { android.util.Log.w(TAG, "write answered ${c.responseCode}") }
    }?.let { decode(stationId, it) }
  }

  /** Puts [clip] (a host line for a Jam) on the server for a few hours; its address for both phones. */
  suspend fun drop(clip: File): String? =
    withContext(Dispatchers.IO) {
      val type = if (clip.name.endsWith(".mp3")) "audio/mpeg" else "audio/wav"
      val bytes = runCatching { clip.readBytes() }.getOrNull()?.takeIf { it.size in 1..2_000_000 } ?: return@withContext null
      runCatching {
          gate.call("/v1/drop", "POST", type, bytes) { c ->
            if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("url").ifBlank { null } else null
          }
        }
        .onFailure { android.util.Log.w(TAG, "drop failed: $it") }
        .getOrNull()
    }

  /** A clip at [url] (another phone's host line in a Jam), fetched once. */
  suspend fun fetch(url: String): File? =
    clip(Link(url.substringAfterLast('/').substringBefore('.'), Talk.OUTRO, null, "", url))

  /** [link]'s clip on the phone, fetched once. */
  suspend fun clip(link: Link): File? =
    withContext(Dispatchers.IO) {
      val out = File(context.cacheDir, "fm-shared-v2-${link.id}.wav")
      if (out.length() > 0) return@withContext out
      runCatching {
          val connection = (URL(link.url).openConnection() as HttpURLConnection).apply { connectTimeout = 5_000; readTimeout = 20_000 }
          try {
            if (connection.responseCode != 200) return@runCatching null
            val part = File(out.parentFile, out.name + ".part")
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            part.takeIf { it.length() > 44 && it.renameTo(out) }?.let { out }
          } finally {
            connection.disconnect()
          }
        }
        .onFailure { android.util.Log.w(TAG, "clip failed: $it") }
        .getOrNull()
    }

  /** Reading the air is open to anyone: it's what's on the radio. */
  private suspend fun get(url: String): JSONObject? =
    withContext(Dispatchers.IO) {
      runCatching {
          val connection =
            (URL(url).openConnection() as HttpURLConnection).apply {
              connectTimeout = 5_000
              readTimeout = 15_000
              setRequestProperty("Accept", "application/json")
            }
          try {
            if (connection.responseCode != 200) {
              android.util.Log.w(TAG, "read answered ${connection.responseCode}")
              return@runCatching null
            }
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
          } finally {
            connection.disconnect()
          }
        }
        .onFailure { android.util.Log.w(TAG, "read failed: $it") }
        .getOrNull()
    }

  private fun decode(stationId: String, o: JSONObject): Air {
    val slots = o.getJSONArray("slots").let { a ->
      (0 until a.length()).mapNotNull { i ->
        val s = a.getJSONObject(i)
        val track = runCatching { CatalogJson.decodeTracks(s.getString("t")).firstOrNull() }.getOrNull() ?: return@mapNotNull null
        Slot(track, s.getLong("startsAt"), s.getLong("endsAt"))
      }
    }
    val links = o.getJSONObject("links").let { l ->
      l.keys().asSequence().associateWith { k ->
        val j = l.getJSONObject(k)
        Link(j.getString("id"), runCatching { Talk.valueOf(j.getString("talk")) }.getOrDefault(Talk.OUTRO), j.optString("host").ifBlank { null }, j.getString("text"), j.getString("url"))
      }
    }
    return Air(Playout(stationId, slots, o.optLong("overlapMs")), links)
  }

  companion object {
    private const val TAG = "SharedAir"
    private const val BASE = "https://fm.streamdaylight.tech"

    /** A song's length on the shared log, within what the server takes. */
    fun length(track: Track): Long = Playout.length(track).coerceIn(20_000L, 20 * 60_000L)

    fun pair(from: String, to: String) = "$from>$to"
  }
}
