// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.math.abs

/** How far up a lossless source may go: CD is 16-bit/44.1 kHz, Hi-Res up to 24/96, Max up to 24/192. */
enum class LosslessQuality {
  CD,
  HI_RES,
  MAX,
}

/**
 * What a lossless source is asked: the song as Daylight knows it, and what the output can play.
 * Nothing else about the listener goes with it. Zero means unknown (or no limit known).
 */
data class LosslessQuery(
  val title: String,
  /** Credited artists, main artist first. */
  val artists: List<String>,
  val album: String? = null,
  val durationMs: Long = 0,
  val isrc: String? = null,
  val explicit: Boolean? = null,
  val quality: LosslessQuality = LosslessQuality.HI_RES,
  val maxSampleRateHz: Int = 0,
  val maxBitDepth: Int = 0,
) {
  companion object {
    fun of(track: Track, quality: LosslessQuality, isrc: String? = null) =
      LosslessQuery(
        title = track.title,
        artists = TrackMatch.credits(track.artist),
        album = track.albumTitle,
        durationMs = track.durationMs,
        isrc = isrc,
        quality = quality,
      )
  }
}

/** A song a source found: its own [id], and what the source says it is, so Daylight can check. */
data class LosslessMatch(
  val id: String,
  val title: String,
  val artists: List<String>,
  val album: String? = null,
  val durationMs: Long = 0,
  val isrc: String? = null,
  val qualities: Set<LosslessQuality> = emptySet(),
)

enum class StreamDelivery {
  /** One file, fetched by byte range. */
  FILE,
  DASH,
  HLS,
}

/**
 * A stream to play, always unencrypted. The format fields are the source's claim; the quality
 * label comes from what the player actually decodes. Zero means unknown.
 */
data class LosslessStream(
  val url: String,
  /** Sent only to [url]'s host. */
  val headers: Map<String, String> = emptyMap(),
  val expiresAtMs: Long = 0,
  val delivery: StreamDelivery = StreamDelivery.FILE,
  val mimeType: String,
  /** "flac" or "alac". */
  val codec: String,
  val bitDepth: Int = 0,
  val sampleRateHz: Int = 0,
  val channels: Int = 0,
  val contentLength: Long = 0,
)

/** Somewhere lossless copies come from: an installed add-on. */
interface LosslessSource {
  val id: String

  /** The song [query] describes, or null when this source doesn't have it. */
  suspend fun match(query: LosslessQuery): LosslessMatch?

  /** A fresh stream for the source's song [matchId], up to [quality]; null when none. */
  suspend fun stream(matchId: String, quality: LosslessQuality): LosslessStream?
}

/**
 * Daylight's own check that a source's match is the recording being replaced; a source's word is
 * never enough. The same ISRC is the same recording. Without one, it has to pass [TrackMatch] (same
 * song, same version, a shared artist) and run within [TrackMatch.SAME_MASTER_SECONDS], so a live
 * cut, an edit or a re-recording keeps playing from YouTube instead.
 */
object LosslessMatcher {
  fun accepts(query: LosslessQuery, match: LosslessMatch): Boolean {
    val drift =
      if (query.durationMs > 0 && match.durationMs > 0) abs(query.durationMs - match.durationMs) / 1000
      else null
    val isrc = query.isrc?.trim().orEmpty()
    if (isrc.isNotEmpty() && isrc.equals(match.isrc?.trim(), ignoreCase = true))
      return drift == null || drift <= TrackMatch.DIFFERENT_RECORDING_SECONDS
    if (match.durationMs <= 0 || (drift != null && drift > TrackMatch.SAME_MASTER_SECONDS)) return false
    val wanted = Track("lossless-query", "query", query.title, query.artists.joinToString(", "), durationMs = query.durationMs)
    val found = Track("lossless-match", match.id, match.title, match.artists.joinToString(", "), durationMs = match.durationMs)
    return TrackMatch.best(wanted, listOf(found)) != null
  }
}
