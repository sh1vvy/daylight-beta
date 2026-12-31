// Copyright (C) 2026 sh1vvy. Original Daylight implementation.

package com.sh1vvy.daylight.player

import androidx.compose.runtime.Immutable

@Immutable
data class PlayerTrack(val id: String, val title: String, val artist: String, val artwork: String?, val key: String = id,
    val lane: PlayerQueueLane = PlayerQueueLane.COLLECTION)

enum class PlayerQueueLane { ADDED, COLLECTION, RADIO }

@Immutable
data class PlayerSession(
    val playing: Boolean,
    val busy: Boolean,
    val durationMs: Long,
    val previous: Boolean,
    val next: Boolean,
    val controlsLocked: Boolean,
    val liked: Boolean,
    val canLike: Boolean,
    val shuffle: Boolean,
    val repeat: Int,
    val autoplay: Boolean,
    val lyricsMissing: Boolean,
    val queueModesAvailable: Boolean = true,
    /** On a Daylight FM station: radio rules (no skipping or scrubbing) and its on-air look. */
    val onAir: OnAir? = null,
    /** Where the queue came from, for its "From …" line; null leaves the line out. */
    val source: QueueHeader? = null,
    /** On air, what the station has played since you tuned in (the queue panel shows it instead). */
    val airLog: OnAirLog? = null,
)

/** A station's songs since you tuned in, newest first; the first is on air now. Times are epoch ms. */
data class OnAirLog(val tunedAt: Long, val songs: List<AiredSong>)

data class AiredSong(val key: String, val title: String, val artist: String, val artwork: String?, val at: Long)

/** The queue's source: its name and cover ([cover] is a URL or a drawable), shaped by what it is. */
data class QueueHeader(val title: String, val cover: Any?, val shape: SourceShape)

/** Shape says what it is: a Pane for albums and playlists, a Sun for artists, a Window for mixes and stations. */
enum class SourceShape { PANE, SUN, WINDOW }

/** A station on air: whether it has a host, and the part of the day it's in ("afternoon"). */
data class OnAir(
    val voiced: Boolean,
    val segment: String,
    val sign: String = "FM",
    /** Who's hosting now (the voice you hear), null for just the music. */
    val host: String? = null,
    /** The stations either side on the dial, by name; the side tiles tune to them. */
    val previousStation: String? = null,
    val nextStation: String? = null,
)

/** A dated audio reading. The presentation never invents an audio or queue owner. */
data class PlayheadSample(val positionMs: Long, val atNanos: Long, val advancing: Boolean, val seek: Int)

fun projectedPosition(sample: PlayheadSample, nowNanos: Long, playing: Boolean, durationMs: Long): Long {
    val elapsed = if (playing && sample.advancing && sample.atNanos > 0) {
        ((nowNanos - sample.atNanos).coerceAtLeast(0) / 1_000_000).coerceAtMost(1_000)
    } else 0
    val position = sample.positionMs.coerceAtLeast(0).let { if (Long.MAX_VALUE - it < elapsed) Long.MAX_VALUE else it + elapsed }
    return if (durationMs > 0) position.coerceAtMost(durationMs) else position
}

data class PlayerActions(
    val playPause: () -> Unit,
    val previous: () -> Unit,
    val next: () -> Unit,
    val seekFraction: (Float) -> Unit,
    val seekMs: (Long) -> Unit,
    val like: () -> Unit,
    val menu: () -> Unit,
    val dismiss: () -> Unit,
    val artwork: () -> Unit,
    val output: () -> Unit,
    val shuffle: () -> Unit,
    val repeat: () -> Unit,
    val autoplay: () -> Unit,
    val jump: (Int) -> Unit,
    val remove: (Int) -> Unit,
    val clear: () -> Unit,
    val blocked: () -> Unit,
    val move: (Int, Int) -> Unit,
    val queueDragActive: (Boolean) -> Unit,
    /** The song before this one, never a restart: what a swipe back shows is what plays. */
    val previousTrack: () -> Unit = previous,
    /** On air: never play this song on the radio again (and move on from it now). */
    val dislike: () -> Unit = {},
    /** On air: tune to the station before or after this one on the dial. */
    val tunePrevious: () -> Unit = {},
    val tuneNext: () -> Unit = {},
)

@Immutable
data class PlayerLabels(
    val play: String, val pause: String, val previous: String, val next: String,
    val lyrics: String, val queue: String, val output: String, val close: String,
    val like: String, val menu: String, val shuffle: String, val repeat: String,
    val autoplay: String, val remove: String, val clear: String,
    val shuffleOn: String, val shuffleOff: String,
    val repeatOne: String, val repeatAll: String, val repeatOff: String,
    val autoplayOn: String, val autoplayOff: String,
    val returnToPlayer: String,
    val continuePlaying: String, val from: String, val queueEmpty: String,
    val reorder: String, val moveEarlier: String, val moveLater: String,
)
