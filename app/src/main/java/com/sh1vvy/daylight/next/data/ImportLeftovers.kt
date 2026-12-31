// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.ImportedTrack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Songs an import couldn't find on YouTube Music, kept per playlist on this phone so its page can
 * list them until you've found them yourself or let them go.
 */
class ImportLeftovers(private val dir: File) {
  private val mutable = MutableStateFlow(load())
  val leftovers: StateFlow<Map<String, List<ImportedTrack>>> = mutable.asStateFlow()

  private fun load(): Map<String, List<ImportedTrack>> =
    dir.listFiles().orEmpty().filter { it.extension == "json" }.associate { file ->
      file.nameWithoutExtension to runCatching { decode(file.readText()) }.getOrDefault(emptyList())
    }.filterValues { it.isNotEmpty() }

  suspend fun set(playlistId: String, tracks: List<ImportedTrack>) =
    withContext(Dispatchers.IO) {
      val name = key(playlistId)
      val file = File(dir, "$name.json")
      if (tracks.isEmpty()) file.delete()
      else {
        dir.mkdirs()
        val partial = File(dir, "$name.json.part")
        partial.writeText(encode(tracks))
        if (!partial.renameTo(file)) throw java.io.IOException("Couldn't keep the list")
      }
      mutable.update { if (tracks.isEmpty()) it - name else it + (name to tracks) }
    }

  fun of(all: Map<String, List<ImportedTrack>>, playlistId: String?): List<ImportedTrack> = playlistId?.let { all[key(it)] }.orEmpty()

  suspend fun drop(playlistId: String, track: ImportedTrack) = set(playlistId, of(mutable.value, playlistId) - track)

  private fun key(playlistId: String) = playlistId.removePrefix("VL").replace(Regex("[^A-Za-z0-9_]"), "_")

  private fun encode(tracks: List<ImportedTrack>) =
    JSONArray(tracks.map { JSONObject().put("title", it.title).put("artist", it.artist).put("album", it.album).put("ms", it.durationMs) }).toString()

  private fun decode(text: String): List<ImportedTrack> {
    val array = JSONArray(text)
    return (0 until array.length()).map { i ->
      val o = array.getJSONObject(i)
      ImportedTrack(o.getString("title"), o.optString("artist"), o.optString("album").takeIf { it.isNotEmpty() && it != "null" }, o.optLong("ms"))
    }
  }
}
