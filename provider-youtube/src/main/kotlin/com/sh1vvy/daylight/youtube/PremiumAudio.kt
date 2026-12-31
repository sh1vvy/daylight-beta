// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonObject
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Picks Premium audio out of a signed-in player answer. Premium accounts are offered Opus at about
 * 256 kbps (itag 774) beside the free ~160 kbps; only a format above [FREE_KBPS] is worth the
 * signed-in path, so anything else leaves playback on the free stream.
 */
internal object PremiumAudio {
  const val FREE_KBPS = 160

  data class Format(
    val itag: Int,
    /** Average bits per second, what the quality label shows. */
    val bitrate: Int,
    val mimeType: String,
    val url: String?,
    /** `s=…&sp=…&url=…` when the URL has to be unscrambled first. */
    val cipher: String?,
  )

  data class Cipher(val signature: String, val parameter: String, val url: String)

  fun best(player: JsonObject): Format? {
    if (player.getObject("playabilityStatus")?.getString("status") != "OK") return null
    return player
      .getObject("streamingData")
      ?.getArray("adaptiveFormats")
      .orEmpty()
      .filterIsInstance<JsonObject>()
      .mapNotNull { format ->
        val mime = format.getString("mimeType").orEmpty()
        if (!mime.startsWith("audio/webm") || "opus" !in mime) return@mapNotNull null
        // A dubbed or descriptive track isn't the song. (nanojson answers a missing object or flag
        // with an empty one or false, so presence is checked first.)
        val track = format.getObject("audioTrack")
        if (track != null && track.has("audioIsDefault") && !track.getBoolean("audioIsDefault")) return@mapNotNull null
        val bitrate = format.getInt("averageBitrate").takeIf { it > 0 } ?: format.getInt("bitrate")
        Format(
          format.getInt("itag"),
          bitrate,
          mime.substringBefore(';').trim(),
          format.getString("url")?.takeIf(String::isNotBlank),
          format.getString("signatureCipher")?.takeIf(String::isNotBlank),
        )
      }
      .filter { it.bitrate / 1000 > FREE_KBPS && (it.url != null || it.cipher != null) }
      .maxByOrNull { it.bitrate }
  }

  fun cipher(value: String): Cipher? {
    val parts =
      value.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
      }
    val signature = parts["s"]?.takeIf(String::isNotBlank) ?: return null
    val url = parts["url"]?.takeIf { it.startsWith("https://") } ?: return null
    return Cipher(signature, parts["sp"]?.takeIf(String::isNotBlank) ?: "signature", url)
  }

  /** The `n` value googlevideo wants unscrambled, if the URL carries one. */
  fun n(url: String): String? =
    url.substringAfter('?', "").split('&').firstOrNull { it.startsWith("n=") }?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }

  /** [url] with the solved `n` in place and the solved signature added; null if one is missing. */
  fun unscrambled(url: String, cipher: Cipher?, solved: StreamSolver.Solved): String? {
    val n = n(url)
    if (n != null && solved.n.isNullOrBlank()) return null
    if (cipher != null && solved.signature.isNullOrBlank()) return null
    val query =
      url.substringAfter('?', "").split('&').filter(String::isNotEmpty).map {
        if (n != null && it.startsWith("n=")) "n=${URLEncoder.encode(solved.n, "UTF-8")}" else it
      } + listOfNotNull(cipher?.let { "${it.parameter}=${URLEncoder.encode(solved.signature, "UTF-8")}" })
    return url.substringBefore('?') + "?" + query.joinToString("&")
  }
}
