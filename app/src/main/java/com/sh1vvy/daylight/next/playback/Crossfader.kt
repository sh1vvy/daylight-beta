// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.MediaSource
import com.sh1vvy.daylight.core.automix.TransitionPlan
import com.sh1vvy.daylight.next.BuildConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Crossfade, and Automix on top of it: songs overlap at the change instead of one stopping and the
 * next starting.
 *
 * The music player stays the one that owns the queue, the session, widgets and listens. A few
 * seconds before a song ends, a second "tail" player, already waiting at that point in the same
 * song, takes over its last seconds while the music player moves on to the next song, and the two
 * cross. To everything else it looks like an early move to the next song.
 *
 * Crossfade is a fixed overlap at the very end with an equal-power curve. With [automix] on, each
 * change follows its [TransitionPlan] instead: where to leave this song, where to enter the next,
 * how long and in what shape, the outgoing song's tempo glided to the next one's and its beat kept
 * on the incoming's, its bass swapped out ([BassSwap]). Stations keep their own overlaps either way.
 *
 * Not between two songs of the same album (those are written to run into each other), on repeat
 * one, before an end-of-song sleep, or whenever [allowed] says no (casting, AirPlay, a Jam, a
 * host link that talks after the song's end): the phone's own output only.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class Crossfader(
  context: Context,
  sources: MediaSource.Factory,
  /** The equalizer both players share, so the overlap sounds like the song before it. */
  equalizer: EqLive,
  private val music: ExoPlayer,
  private val scope: CoroutineScope,
  private val albumOf: (MediaItem) -> String?,
  private val ceiling: () -> Float = { 1f },
  /** The overlap that holds even with crossfade off: a station always blends its songs. */
  private val least: () -> Int = { 0 },
  /** An overlap that holds whatever crossfade says (a shared station's, the same on every phone). */
  private val exact: () -> Int? = { null },
  private val automix: Automix? = null,
  /** The music player's output, where a rendered Automix change plays sample for sample. */
  private val sink: AutomixSink? = null,
  /** Told the Automix window for the song playing ([TransitionPlan.exitMs] to its end), or null. */
  private val onWindow: (mediaId: String, window: LongRange?) -> Unit = { _, _ -> },
  private val allowed: () -> Boolean,
) {
  /** Crossfade length; 0 turns crossfade off. */
  var seconds = 6

  private val overlapSeconds: Int
    get() = exact() ?: maxOf(seconds, least())

  /** Automix plans this change (it's on, and no station is setting the overlap). */
  private val mixing: Boolean
    get() = automix?.enabled == true && exact() == null && least() == 0

  /** How long the song playing now will overlap the next, if it's going to; 0 for a plain change. */
  fun overlapNow(): Long {
    val item = music.currentMediaItem ?: return 0L
    val duration = music.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return 0L
    if (!eligible(item, duration)) return 0L
    return planFor(item, duration)?.let { duration - it.exitMs } ?: (overlapSeconds * 1_000L)
  }

  private val bassSwap = BassSwap()

  // Never takes audio focus: the music player holds it for both.
  private val tail =
    ExoPlayer.Builder(
      context,
      object : DefaultRenderersFactory(context) {
          // The tail sounds as the music player does: Automix's bass swap, then the same equalizer.
          override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
            DefaultAudioSink.Builder(context)
              .setEnableFloatOutput(enableFloatOutput)
              .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
              .setAudioProcessors(arrayOf(bassSwap, EqualizerProcessor(equalizer)))
              .build()
        }
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER),
    )
      // Dynamic scheduling lines the tail up with the music to a few ms (without it, measured on the
      // phone, it scattered by ±300 ms), but then only its first speed takes: so the speed is set
      // once, before it plays ([arm]), and never nudged.
      .experimentalSetDynamicSchedulingEnabled(true)
      .setMediaSourceFactory(sources)
      .build()
      .apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
      }
  private var armed: String? = null
  // The Automix plan the armed change follows, fixed once armed (a later plan waits for the next change).
  private var armedPlan: TransitionPlan? = null
  private var watch: Job? = null
  private var fade: Job? = null
  private var shownWindow: Pair<String, LongRange?>? = null
  private var traced: String? = null
  private var sinkArmed: Automix.Ready? = null
  private var failed: String? = null
  // How far ahead to aim the next song's start (a fresh start falls a little behind); learnt.
  private var startLead = START_LEAD_MS

  val fading: Boolean
    get() = fade?.isActive == true || sink?.busy == true

  fun start() {
    if (watch?.isActive == true) return
    watch =
      scope.launch {
        while (isActive) delay(step())
      }
  }

  /** One look at the music; returns how long until the next. */
  private fun step(): Long {
    if (fading) return 250
    val item = music.currentMediaItem
    val duration = music.duration.takeIf { it != C.TIME_UNSET && it > 0 }
    if (item != null && duration != null && music.isPlaying && BuildConfig.DEBUG && traced != item.mediaId) {
      traced = item.mediaId
      AutomixListener.log("change after ${item.mediaId}: automix=${automix?.enabled} mixing=$mixing allowed=${allowed()} eligible=${eligible(item, duration)} next=${music.hasNextMediaItem()}")
    }
    if (item == null || duration == null || !music.isPlaying || !eligible(item, duration)) {
      disarm()
      sink?.disarm()
      sinkArmed = null
      item?.let { show(it.mediaId, null) }
      return 500
    }
    val plan = planFor(item, duration)
    show(item.mediaId, plan?.takeIf { settled }?.let { it.exitMs..minOf(it.outEndMs, duration) })
    // Rendered: the change plays in the music player's own output, sample for sample; the tail stays out of it.
    val ready = if (mixing && sink != null) automix?.ready(item, music.getMediaItemAt(music.nextMediaItemIndex), duration) else null
    if (ready != null) {
      disarm()
      if (sinkArmed !== ready) {
        sink!!.arm(ready.rendered, ready.reference, ready.label, duration)
        sinkArmed = ready
        AutomixListener.log("armed in the output: ${ready.label} · ${ready.plan.describe()}")
      }
      return 500
    }
    if (sinkArmed != null) {
      sink?.disarm()
      sinkArmed = null
    }
    // Where the tail takes over (and, for a tempo glide, where the glide starts before it).
    val change = plan?.let(::swapAt) ?: (duration - overlapSeconds * 1_000L)
    val left = change - music.currentPosition
    if (left > PREPARE_AHEAD_MS) {
      if (armed != null && armed != item.mediaId) disarm()
      return ((left - PREPARE_AHEAD_MS) / 2).coerceIn(250, 2_000)
    }
    // One try per song: if a change couldn't be lined up, this one ends plainly.
    if (failed == item.mediaId) return 500
    if (armed != item.mediaId) arm(item, change - PREROLL_MS - 1_000, plan)
    if (left <= PREROLL_MS) {
      val armedAs = armedPlan
      if (armedAs != null) mix(item, armedAs) else cross(item, overlapSeconds * 1_000L)
      return 250
    }
    return (left - PREROLL_MS).coerceIn(80, 250)
  }

  private fun eligible(item: MediaItem, duration: Long): Boolean {
    if (!allowed()) return false
    if (!mixing && overlapSeconds <= 0) return false
    if (music.repeatMode == Player.REPEAT_MODE_ONE || music.pauseAtEndOfMediaItems || !music.hasNextMediaItem()) return false
    // Short songs (interludes, skits) play whole.
    if (duration < (if (mixing) MIN_AUTOMIX_SONG_MS else overlapSeconds * 4_000L)) return false
    val next = music.getMediaItemAt(music.nextMediaItemIndex)
    val album = albumOf(item)
    return album == null || album != albumOf(next)
  }

  /**
   * The Automix plan for this change: the armed one, else the analysed one (asking for it), else
   * the plain fallback. [settled] says whether it came from listening (only those are shown).
   */
  private fun planFor(item: MediaItem, duration: Long): TransitionPlan? {
    val automix = automix ?: return null
    if (!mixing) return null
    if (armed == item.mediaId) armedPlan?.let { return it.also { settled = armedSettled } }
    val next = music.getMediaItemAt(music.nextMediaItemIndex)
    val heard = if (duration - music.currentPosition > ANALYSE_AHEAD_MS) null else automix.plan(item, next, duration)
    settled = heard != null
    return heard ?: automix.fallback(duration)
  }

  private var settled = false
  private var armedSettled = false

  private fun show(mediaId: String, window: LongRange?) {
    if (shownWindow == mediaId to window) return
    shownWindow = mediaId to window
    onWindow(mediaId, window)
  }

  /** Where in the outgoing song the tail takes over: early enough that the next song can be lined up silently first. */
  private fun swapAt(plan: TransitionPlan): Long = plan.exitMs - ((preroll(plan) + SWAP_MARGIN_MS) * plan.tempo).toLong()

  /** How long the next song runs silent before its entry, to be lined up: longer when the beats must meet. */
  private fun preroll(plan: TransitionPlan): Long = minOf(plan.entryMs, if (plan.beatMatched) BEAT_PREROLL_MS else INCOMING_PREROLL_MS)

  /** Waits, paused and buffered, at the point the overlap will start. */
  private fun arm(item: MediaItem, at: Long, plan: TransitionPlan?) {
    armed = item.mediaId
    armedPlan = plan
    armedSettled = settled
    if (plan != null) AutomixListener.log("armed “${item.mediaMetadata.title}”: ${plan.describe()}")
    tail.playWhenReady = false
    // The plan's tempo from the start: the only speed the tail will take (see its builder).
    tail.playbackParameters = PlaybackParameters(plan?.tempo ?: 1f)
    bassSwap.cutoffHz = 0f
    tail.setMediaItem(item, at.coerceAtLeast(0))
    tail.prepare()
  }

  private fun disarm() {
    if (armed == null) return
    armed = null
    armedPlan = null
    tail.playWhenReady = false
    tail.stop()
    tail.clearMediaItems()
    bassSwap.cutoffHz = 0f
  }

  /**
   * The overlap, without a seam: the tail starts early and silent, is lined up with the music to
   * within [ALIGNED_MS], and takes the song over in [SWAP_MS] while both play the same moment.
   * Only then, silent, does the music player move on; its own restart can't be heard.
   */
  private fun cross(item: MediaItem, overlap: Long) {
    fade =
      scope.launch {
        try {
          if (tail.playbackState != Player.STATE_READY) {
            failed = item.mediaId
            return@launch
          }
          fun same() = music.currentMediaItem?.mediaId == item.mediaId && music.isPlaying
          if (!lineUp(::same)) {
            if (same()) failed = item.mediaId
            return@launch
          }
          val duration = music.duration
          while (same()) {
            val remaining = duration - music.currentPosition - overlap
            if (remaining <= 0) break
            delay(if (remaining > 200L) remaining - 100L else 25L)
          }
          if (!same()) return@launch
          handOver()
          if (!same()) return@launch
          music.seekToNextMediaItem()
          val next = music.currentMediaItem?.mediaId
          ramp(overlap - SWAP_MS, stop = { !music.playWhenReady || music.currentMediaItem?.mediaId != next }) { t ->
            // Equal power: two different songs, so their levels add as power, not amplitude.
            val cap = ceiling()
            tail.volume = cos(t * PI / 2).toFloat() * cap
            music.volume = sin(t * PI / 2).toFloat() * cap
          }
        } finally {
          music.volume = ceiling()
          disarm()
        }
      }
  }

  /**
   * An Automix change, by [plan]. The music player glides to the plan's tempo (if any) while it
   * still plays this song; the tail, at that tempo, is lined up with it and takes over; the music
   * player, silent, moves to the next song at the point that lands its entry on the plan's exit,
   * and is lined up there by silent seeks; then the two cross by the plan's curves, positions
   * read from the songs themselves, with the beat held together by nudging the tail's speed.
   */
  private fun mix(item: MediaItem, plan: TransitionPlan) {
    fade =
      scope.launch {
        val tempo = plan.tempo
        try {
          if (tail.playbackState != Player.STATE_READY) {
            AutomixListener.log("gave up: tail not ready (state ${tail.playbackState}, ${tail.playerError?.message})")
            failed = item.mediaId
            return@launch
          }
          fun same() = music.currentMediaItem?.mediaId == item.mediaId && music.isPlaying
          val swap = swapAt(plan)
          if (!same()) return@launch
          if (!lineUp(::same)) {
            AutomixListener.log("gave up: tail couldn't be lined up (${music.currentPosition - tail.currentPosition}ms)")
            failed = item.mediaId
            return@launch
          }
          // At a different speed the two drift apart while they wait, so a stretched change hands
          // over as soon as it's lined up (the tempo steps there); otherwise at the planned point.
          while (tempo == 1f && same()) {
            val remaining = swap - music.currentPosition
            if (remaining <= 0) break
            delay(if (remaining > 200L) remaining - 100L else 15L)
          }
          if (!same()) return@launch
          handOver()
          if (!same()) return@launch
          // Where the next song should be, read off the tail: its entry at the plan's exit.
          fun target() = plan.entryMs + ((tail.currentPosition - plan.exitMs) / tempo).toLong()
          val pre = preroll(plan)
          while (tail.isPlaying && target() < plan.entryMs - pre) delay(10)
          if (!tail.isPlaying || music.currentMediaItem?.mediaId != item.mediaId) return@launch
          music.seekTo(music.nextMediaItemIndex, (target() + startLead).coerceAtLeast(0))
          val next = music.currentMediaItem?.mediaId
          fun going() = music.playWhenReady && music.currentMediaItem?.mediaId == next && tail.isPlaying
          // Lined up by silent seeks while there's room before the entry; any drift left is the tail's to absorb.
          var lead = startLead
          var seeks = 0
          for (attempt in 0 until 8) {
            if (!flowing(music) || !going()) break
            val drift = steady { music.currentPosition - target() }
            // How far a fresh start falls behind on this phone, for next time.
            if (attempt == 0) startLead = (startLead - drift).coerceIn(0L, 600L)
            if (abs(drift) <= ALIGNED_MS || target() + LAST_SEEK_MS > plan.entryMs) break
            lead -= drift
            seeks++
            music.seekTo(target() + lead)
          }
          if (!going()) return@launch
          AutomixListener.log("entered “${music.currentMediaItem?.mediaMetadata?.title}”: drift ${music.currentPosition - target()}ms after $seeks silent seeks")
          var nudgedAt = 0L
          var lastNudge = 0L
          var lastTail = 0L
          var lastMusic = 0L
          val cap0 = ceiling()
          // The outgoing song may run out a moment early; the next one carries on.
          while (music.playWhenReady && music.currentMediaItem?.mediaId == next) {
            val u = ((music.currentPosition - plan.entryMs).toFloat() / plan.blendMs).coerceIn(0f, 1f)
            val cap = ceiling()
            tail.volume = plan.outGain(u) * cap
            music.volume = plan.inGain(u) * cap
            bassSwap.cutoffHz = plan.highPassHz(u)
            if (u >= 1f) break
            // Beat-matched: how well the beats stay together (debug builds log it; the tail's speed can't be nudged).
            val now = SystemClock.uptimeMillis()
            if (BuildConfig.DEBUG && plan.beatMatched && now - nudgedAt >= LOCK_EVERY_MS) {
              nudgedAt = now
              val drift = steady { music.currentPosition - target() }
              val tailAt = tail.currentPosition
              val musicAt = music.currentPosition
              val rates = if (lastNudge > 0) " (tail ${"%.4f".format((tailAt - lastTail).toFloat() / (now - lastNudge))}, music ${"%.4f".format((musicAt - lastMusic).toFloat() / (now - lastNudge))} per ms)" else ""
              AutomixListener.log("  beats: drift ${drift}ms$rates")
              lastNudge = now
              lastTail = tailAt
              lastMusic = musicAt
            }
            delay(16)
          }
          tail.volume = 0f
          AutomixListener.log("blend done: drift ${music.currentPosition - target()}ms, tail speed ${tail.playbackParameters.speed}")
          // The make-up gain lets go slowly once the next song is alone.
          if (plan.inGainDb < 0f && cap0 > 0f) {
            val from = plan.inGain(1f)
            ramp(MAKEUP_RELEASE_MS, stop = { !music.playWhenReady || music.currentMediaItem?.mediaId != next }) { t ->
              music.volume = (from + (1f - from) * t) * ceiling()
            }
          }
        } finally {
          music.volume = ceiling()
          disarm()
        }
      }
  }

  /** Starts the tail silent and lines it up with the music; false when it couldn't be (a plain change is better than a stutter). */
  private suspend fun lineUp(same: () -> Boolean): Boolean {
    tail.volume = 0f
    tail.play()
    // A seek takes the tail a moment to restart while the music moves on, so it aims ahead
    // by what it fell short last time.
    var lead = 0L
    var drift = Long.MAX_VALUE
    for (attempt in 0 until 8) {
      tail.seekTo(music.currentPosition + lead)
      if (!flowing(tail) || !same()) return false
      drift = steady { music.currentPosition - tail.currentPosition }
      if (BuildConfig.DEBUG) AutomixListener.log("  line up $attempt: drift ${drift}ms (lead $lead)")
      if (abs(drift) <= ALIGNED_MS) break
      lead += drift
    }
    return abs(drift) <= ALIGNED_MS
  }

  /**
   * [gap] read nine times over a quarter second, the median: one reading of a player's position can
   * be off by a few hundred ms (measured on the phone), which sent alignment chasing noise.
   */
  private suspend inline fun steady(gap: () -> Long): Long {
    val readings = LongArray(9)
    for (i in readings.indices) {
      readings[i] = gap()
      if (i < readings.lastIndex) delay(30)
    }
    readings.sort()
    return readings[readings.size / 2]
  }

  /** Same song on both players: a short linear swap (coherent signals add as amplitude). */
  private suspend fun handOver() =
    ramp(SWAP_MS) { t ->
      val cap = ceiling()
      tail.volume = t * cap
      music.volume = (1f - t) * cap
    }

  /** True once [player]'s position is moving, i.e. its audio is really reaching the output. */
  private suspend fun flowing(player: ExoPlayer, settle: Long = 250): Boolean =
    withTimeoutOrNull(1_000 + settle) {
      while (!player.isPlaying) delay(25)
      val from = player.currentPosition
      while (player.currentPosition <= from + 20) delay(25)
      // Let a fresh start settle (its clock switches to the output's timestamps) before trusting it.
      delay(settle)
      true
    } == true

  private suspend inline fun ramp(span: Long, stop: () -> Boolean = { false }, apply: (Float) -> Unit) {
    val start = SystemClock.uptimeMillis()
    while (!stop()) {
      val t = ((SystemClock.uptimeMillis() - start).toFloat() / span).coerceIn(0f, 1f)
      apply(t)
      if (t >= 1f) break
      delay(16)
    }
  }

  fun close() {
    watch?.cancel()
    fade?.cancel()
    tail.release()
  }

  private companion object {
    /** The tail loads this long before the overlap, so it's buffered when it's needed. */
    const val PREPARE_AHEAD_MS = 15_000L
    /** The tail starts this long before the overlap, silent, to be lined up. */
    const val PREROLL_MS = 4_000L
    const val ALIGNED_MS = 12L
    /**
   * [gap] read nine times over a quarter second, the median: one reading of a player's position can
   * be off by a few hundred ms (measured on the phone), which sent alignment chasing noise.
   */
  private suspend inline fun steady(gap: () -> Long): Long {
    val readings = LongArray(9)
    for (i in readings.indices) {
      readings[i] = gap()
      if (i < readings.lastIndex) delay(30)
    }
    readings.sort()
    return readings[readings.size / 2]
  }

  /** Same song on both players: a short linear swap (coherent signals add as amplitude). */
    const val SWAP_MS = 150L
    /** Automix: the next song starts this far ahead of its entry, silent, to be lined up. */
    const val INCOMING_PREROLL_MS = 1_500L
    const val BEAT_PREROLL_MS = 3_500L
    /** A silent seek of the next song is still worth it this long before its entry (a seek within a buffered song is quick). */
    const val LAST_SEEK_MS = 150L
    /** Room for the swap itself before the next song starts. */
    const val SWAP_MARGIN_MS = 400L
    /** A first guess at how far a fresh start falls behind. */
    const val START_LEAD_MS = 120L
    /** Debug builds log how the beats hold this often. */
    const val LOCK_EVERY_MS = 2_000L
    /** Automix starts listening when the song has this long left. */
    const val ANALYSE_AHEAD_MS = 150_000L
    const val MIN_AUTOMIX_SONG_MS = 45_000L
    const val MAKEUP_RELEASE_MS = 4_000L
  }
}
