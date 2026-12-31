// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.addons

import com.sh1vvy.daylight.addons.AddonFailure.Kind
import com.sh1vvy.daylight.core.LosslessMatch
import com.sh1vvy.daylight.core.LosslessMatcher
import com.sh1vvy.daylight.core.LosslessQuality
import com.sh1vvy.daylight.core.LosslessQuery
import com.sh1vvy.daylight.core.LosslessSource
import com.sh1vvy.daylight.core.LosslessStream
import com.sh1vvy.daylight.core.StreamDelivery
import com.sh1vvy.daylight.core.TrackMatch
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * An installed add-on as a [LosslessSource]. Daylight's types go in as JSON and the answers come
 * back checked against [AddonJson]'s contract; an answer that breaks it fails as
 * [Kind.CONTRACT], so a sloppy add-on is treated like a broken one.
 */
class AddonSource(override val id: String, private val engine: AddonEngine) : LosslessSource {
  override suspend fun match(query: LosslessQuery): LosslessMatch? =
    AddonJson.match(engine.call("match", AddonJson.query(query), MATCH_MS))

  override suspend fun stream(matchId: String, quality: LosslessQuality): LosslessStream? =
    AddonJson.stream(engine.call("stream", AddonJson.streamRequest(matchId, quality), STREAM_MS))

  companion object {
    const val MATCH_MS = 3_000L
    const val STREAM_MS = 2_000L
  }
}

/**
 * The wire format add-ons read and answer. Qualities are "cd", "hi_res" and "max"; times are epoch
 * milliseconds; a missing number is unknown.
 *
 * - `match(query)` gets `{title, artists[], album, durationMs, isrc, explicit, quality,
 *   maxSampleRateHz, maxBitDepth}` and answers `{id, title, artists[], album, durationMs, isrc,
 *   qualities[]}` or null.
 * - `stream({id, quality})` answers `{url, headers{}, expiresAt, delivery: "file" | "dash" | "hls",
 *   mimeType, codec: "flac" | "alac", bitDepth, sampleRateHz, channels, contentLength}` or null.
 *   Only https, and never encrypted: a stream carrying DRM or licence fields is refused.
 */
internal object AddonJson {
  private val codecs = setOf("flac", "alac")
  private val encryption = listOf("drm", "license", "licenseUrl", "encryption", "keys", "widevine", "fairplay", "playready")
  private val mimeTypes =
    mapOf(
      StreamDelivery.FILE to setOf("audio/flac", "audio/x-flac", "audio/mp4"),
      StreamDelivery.DASH to setOf("application/dash+xml"),
      StreamDelivery.HLS to setOf("application/x-mpegurl", "application/vnd.apple.mpegurl"),
    )

  fun query(query: LosslessQuery): String =
    JSONObject()
      .put("title", query.title)
      .put("artists", JSONArray(query.artists))
      .put("album", query.album ?: JSONObject.NULL)
      .put("durationMs", query.durationMs)
      .put("isrc", query.isrc ?: JSONObject.NULL)
      .put("explicit", query.explicit ?: JSONObject.NULL)
      .put("quality", query.quality.wire)
      .put("maxSampleRateHz", query.maxSampleRateHz)
      .put("maxBitDepth", query.maxBitDepth)
      .toString()

  fun streamRequest(matchId: String, quality: LosslessQuality): String =
    JSONObject().put("id", matchId).put("quality", quality.wire).toString()

  fun match(json: String): LosslessMatch? {
    val answer = answer(json) ?: return null
    val artists =
      answer.optJSONArray("artists")
        ?.let { list -> (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.trim() } }
        .orEmpty()
        .filter(String::isNotEmpty)
    if (artists.isEmpty()) contract("A match needs its artists")
    return LosslessMatch(
      id = answer.text("id") ?: contract("A match needs an id"),
      title = answer.text("title") ?: contract("A match needs a title"),
      artists = artists,
      album = answer.text("album"),
      durationMs = answer.whole("durationMs"),
      isrc = answer.text("isrc"),
      qualities =
        answer.optJSONArray("qualities")
          ?.let { list -> (0 until list.length()).mapNotNull { quality(list.opt(it) as? String) } }
          .orEmpty()
          .toSet(),
    )
  }

  fun stream(json: String, nowMs: Long = System.currentTimeMillis()): LosslessStream? {
    val raw = answer(json) ?: return null
    val answer = raw.optJSONObject("stream") ?: raw.optJSONObject("data") ?: raw
    if (answer.optBoolean("encrypted", false)) contract("Daylight plays only unencrypted streams")
    if (encryption.any { answer.has(it) && !answer.isNull(it) && answer.opt(it) != false && answer.opt(it) != "" })
      contract("Daylight plays only unencrypted streams")
    val url = answer.text("url") ?: contract("A stream needs a url")
    if (!url.startsWith("https://") && !isLoopback(url)) contract("Streams are fetched over https only")
    val delivery =
      when (answer.text("delivery")?.lowercase() ?: "file") {
        "file" -> StreamDelivery.FILE
        "dash" -> StreamDelivery.DASH
        "hls" -> StreamDelivery.HLS
        else -> contract("delivery is file, dash or hls")
      }
    val codec = (answer.text("codec") ?: answer.text("format") ?: answer.text("container"))?.lowercase() ?: contract("A stream needs its codec")
    if (codec !in codecs) contract("Lossless means flac or alac, not $codec")
    val mimeType =
      answer.text("mimeType")?.lowercase()
        ?: when (delivery) {
          StreamDelivery.FILE -> if (codec == "flac") "audio/flac" else "audio/mp4"
          StreamDelivery.DASH -> "application/dash+xml"
          StreamDelivery.HLS -> "application/x-mpegurl"
        }
    if (mimeType !in mimeTypes.getValue(delivery)) contract("$mimeType isn't a ${delivery.name.lowercase()} stream")
    val expiresAtMs = answer.whole("expiresAt")
    if (expiresAtMs in 1 until nowMs) contract("The stream had already expired")
    val headers = answer.optJSONObject("headers")
    val rate = answer.whole("sampleRateHz").takeIf { it > 0 } ?: answer.whole("sampleRate")
    return LosslessStream(
      url = url,
      headers =
        headers?.keys()?.asSequence()?.associateWith { name ->
          headers.opt(name) as? String ?: contract("Header $name isn't text")
        }.orEmpty(),
      expiresAtMs = expiresAtMs,
      delivery = delivery,
      mimeType = mimeType,
      codec = codec,
      bitDepth = answer.whole("bitDepth").toInt(),
      sampleRateHz = rate.toInt(),
      channels = answer.whole("channels").toInt(),
      contentLength = answer.whole("contentLength"),
    )
  }

  private val depthRegex = Regex("""(\d+)\s*-?\s*bit""", RegexOption.IGNORE_CASE)
  private val khzRegex = Regex("""(\d+(?:\.\d+)?)\s*kHz""", RegexOption.IGNORE_CASE)

  /**
   * Picks the best matching track from a `GET /search?q=...` response (`{"tracks": [...]}`) and
   * checks every candidate with [LosslessMatcher] before considering it.
   */
  fun searchMatch(json: String, query: LosslessQuery): LosslessMatch? =
    searchMatches(json, query).firstOrNull()

  /** All accepted matches from a `GET /search?q=...` response, best first. */
  fun searchMatches(json: String, query: LosslessQuery): List<LosslessMatch> {
    val trimmed = json.trim()
    if (trimmed.isEmpty() || trimmed == "null") return emptyList()
    val list =
      try {
        if (trimmed.startsWith("[")) JSONArray(trimmed)
        else {
          val root = JSONObject(trimmed)
          root.optJSONArray("tracks")
            ?: root.optJSONArray("results")
            ?: root.optJSONObject("data")?.optJSONArray("tracks")
            ?: return emptyList()
        }
      } catch (error: JSONException) {
        contract("An add-on search answers with a tracks list")
      }
    data class Candidate(
      val match: LosslessMatch,
      val bitDepth: Int,
      val sampleRateHz: Int,
      val index: Int,
    )
    val candidates = buildList {
      for (i in 0 until list.length()) {
        val item = list.optJSONObject(i) ?: continue
        val id = item.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf(String::isNotEmpty) ?: continue
        val title = item.text("title") ?: item.text("name") ?: continue
        val artists =
          item.optJSONArray("artists")
            ?.let { arr ->
              (0 until arr.length()).mapNotNull { idx ->
                when (val a = arr.opt(idx)) {
                  is String -> a.trim()
                  is JSONObject -> a.text("name")
                  else -> null
                }
              }
            }
            ?.filter(String::isNotEmpty)
            ?.takeIf { it.isNotEmpty() }
            ?: item.text("artist")?.let { TrackMatch.credits(it).ifEmpty { listOf(it) } }
            ?: item.optJSONObject("artist")?.text("name")?.let(::listOf)
            ?: continue
        val album = item.text("album") ?: item.optJSONObject("album")?.let { it.text("title") ?: it.text("name") }
        val durationMs =
          item.whole("durationMs").takeIf { it > 0 }
            ?: item.whole("duration").let { if (it in 1..9_999) it * 1000 else it }
        val isrc = item.text("isrc")
        val qualityLabel = item.text("audioQuality").orEmpty()
        val depth =
          item.whole("bitDepth").toInt().takeIf { it > 0 }
            ?: depthRegex.find(qualityLabel)?.groupValues?.get(1)?.toIntOrNull()
            ?: 0
        val rate =
          (item.whole("sampleRateHz").takeIf { it > 0 } ?: item.whole("sampleRate")).toInt().takeIf { it > 0 }
            ?: khzRegex.find(qualityLabel)?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000).toInt() }
            ?: 0
        val qualities =
          when {
            depth > 16 || rate > 48_000 -> setOf(LosslessQuality.HI_RES, LosslessQuality.MAX)
            depth > 0 || rate > 0 -> setOf(LosslessQuality.CD)
            else -> emptySet()
          }
        val match = LosslessMatch(id, title, artists, album, durationMs, isrc, qualities)
        if (LosslessMatcher.accepts(query, match)) add(Candidate(match, depth, rate, i))
      }
    }
    if (candidates.isEmpty()) return emptyList()
    val wantAlbum = query.album?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    return candidates
      .sortedWith(
        Comparator { a, b ->
          val aFits =
            (query.maxBitDepth <= 0 || a.bitDepth == 0 || a.bitDepth <= query.maxBitDepth) &&
              (query.maxSampleRateHz <= 0 || a.sampleRateHz == 0 || a.sampleRateHz <= query.maxSampleRateHz)
          val bFits =
            (query.maxBitDepth <= 0 || b.bitDepth == 0 || b.bitDepth <= query.maxBitDepth) &&
              (query.maxSampleRateHz <= 0 || b.sampleRateHz == 0 || b.sampleRateHz <= query.maxSampleRateHz)
          if (aFits != bFits) return@Comparator if (aFits) -1 else 1
          if (wantAlbum != null) {
            val aAlbum = a.match.album?.trim()?.lowercase() == wantAlbum
            val bAlbum = b.match.album?.trim()?.lowercase() == wantAlbum
            if (aAlbum != bAlbum) return@Comparator if (aAlbum) -1 else 1
          }
          if (query.quality == LosslessQuality.CD) {
            val aCd = a.bitDepth in 1..16
            val bCd = b.bitDepth in 1..16
            if (aCd != bCd) return@Comparator if (aCd) -1 else 1
          } else {
            if (a.bitDepth != b.bitDepth) return@Comparator b.bitDepth.compareTo(a.bitDepth)
            if (a.sampleRateHz != b.sampleRateHz) return@Comparator b.sampleRateHz.compareTo(a.sampleRateHz)
          }
          if (query.durationMs > 0 && a.match.durationMs > 0 && b.match.durationMs > 0) {
            val aDrift = abs(a.match.durationMs - query.durationMs)
            val bDrift = abs(b.match.durationMs - query.durationMs)
            if (aDrift != bDrift) return@Comparator aDrift.compareTo(bDrift)
          }
          a.index.compareTo(b.index)
        }
      )
      .map { it.match }
      .distinctBy { it.id }
  }

  /** Plain http only to this phone itself: an add-on being tried out on a computer over adb. */
  fun isLoopback(url: String): Boolean {
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBeforeLast(':').removeSurrounding("[", "]")
    return url.startsWith("http://") && host in setOf("127.0.0.1", "localhost", "::1")
  }

  private val LosslessQuality.wire
    get() = name.lowercase()

  private fun quality(wire: String?) = LosslessQuality.entries.firstOrNull { it.wire == wire }

  private fun answer(json: String): JSONObject? {
    if (json == "null") return null
    return try {
      JSONObject(json)
    } catch (error: JSONException) {
      contract("An add-on answers with an object or null")
    }
  }

  private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim()?.takeIf(String::isNotEmpty)

  private fun JSONObject.whole(key: String): Long =
    when (val value = opt(key)) {
      null, JSONObject.NULL -> 0
      is Number -> value.toLong().also { if (it < 0) contract("$key can't be negative") }
      else -> contract("$key must be a number")
    }

  private fun contract(message: String): Nothing = throw AddonFailure(Kind.CONTRACT, message)
}
