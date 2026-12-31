// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.jam

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.playback.mediaItem
import com.sh1vvy.daylight.next.playback.queueEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the phone's player in a Jam, both ways: what the room says plays here, in step with the
 * other phone, and what you do here (play, pause, seek, skip, queue edits) goes to the room.
 *
 * Runs on the player's thread. Our own changes to the player are made inside [applying], whose
 * listener callbacks Media3 delivers synchronously, so they're never mistaken for yours.
 */
class JamFollower(
  private val player: Player,
  private val jam: JamClient,
  private val scope: CoroutineScope,
  /** Called before room entries go into the player: lets the service open their sources. */
  private val admit: (List<Track>) -> Unit,
  /** Only songs this phone may play are taken from the room. */
  private val playable: (Track) -> Boolean,
) : Player.Listener {
  /** In a Jam right now (connected or getting back to it). */
  val active: Boolean
    get() = jam.state.value?.link.let { it != null && it != JamLink.ENDED }

  private var applying = 0
  /** The queue as the room has it, as far as this phone has applied or told it. */
  private var known: List<QueueEntry> = emptyList()
  /** The Jam being followed: revisions only mean something within one Jam. */
  private var room: String? = null
  private var queueRev = -1L
  private var playRev = -1L
  /** Ops sent and not yet answered, with when they were sent. */
  private val pending = LinkedHashMap<String, Long>()
  /** Paused here by the phone itself (headphones out, a call), not by anyone in the Jam. */
  private var held = false
  private var startAt: Job? = null

  fun start() {
    player.addListener(this)
    scope.launch { jam.state.collect { follow(it) } }
    scope.launch {
      while (true) {
        delay(1_000)
        // Catches up on anything held back while our own op was in flight.
        follow(jam.state.value)
        keepInStep()
      }
    }
  }

  private inline fun applying(block: () -> Unit) {
    applying++
    try {
      block()
    } finally {
      applying--
    }
  }

  private fun live() = jam.state.value?.link == JamLink.LIVE

  private fun send(op: JamOp) {
    val id = jam.send(op)
    Log.d(TAG, "send ${op::class.simpleName} -> $id")
    if (id == null) return
    pending[id] = now()
  }

  private fun now() = System.nanoTime() / 1_000_000

  // Room → phone.

  private fun follow(state: JamState?) {
    if (state == null || state.link == JamLink.ENDED) {
      if (room != null) reset()
      return
    }
    // A different Jam (an invite opened while in another): its rev 1 is not the old one's rev 1.
    if (state.code != room) {
      reset()
      room = state.code
    }
    if (state.link != JamLink.LIVE) return
    state.answered.forEach { pending.remove(it) }
    pending.entries.removeAll { now() - it.value > 3_000 }
    // A frame from before our own op landed would undo it on screen for a moment; wait for the echo.
    if (pending.isNotEmpty()) return
    // Whoever opened the Jam brings the music; a phone that joins never sends its own over the room's.
    if (jam.createdHere && state.queueRev == 0L && state.queue.isEmpty() && player.mediaItemCount > 0) {
      val mine = items()
      known = mine
      queueRev = 0
      send(JamOp.Replace(mine, player.currentMediaItem?.mediaId, player.currentPosition.coerceAtLeast(0), player.playWhenReady))
      return
    }
    val queueChanged = state.queueRev != queueRev
    if (queueChanged) {
      queueRev = state.queueRev
      known = state.queue.filter { playable(it.track) }
      matchQueue(known, state)
    }
    val play = state.play ?: return
    // Playback needs the room's clock; the first pong is a few hundred ms away.
    if (!jam.clock.ready) return
    if (queueChanged || play.rev != playRev) {
      playRev = play.rev
      matchPlay(play)
    }
  }

  private fun matchQueue(target: List<QueueEntry>, state: JamState) {
    if (items().map { it.id } == target.map { it.id }) return
    if (target.isEmpty()) {
      applying { player.clearMediaItems() }
      return
    }
    admit(target.map { it.track })
    val here = player.currentMediaItem?.mediaId
    val at = target.indexOfFirst { it.id == here }
    applying {
      if (here != null && at >= 0) {
        // Rebuild around the song that's playing, so it never stops.
        val k = player.currentMediaItemIndex
        if (k + 1 < player.mediaItemCount) player.removeMediaItems(k + 1, player.mediaItemCount)
        if (k > 0) player.removeMediaItems(0, k)
        player.addMediaItems(0, target.take(at).map { it.mediaItem() })
        player.addMediaItems(target.drop(at + 1).map { it.mediaItem() })
      } else {
        val start = target.indexOfFirst { it.id == state.play?.current }.coerceAtLeast(0)
        player.setMediaItems(target.map { it.mediaItem() }, start, state.play?.positionAt(jam.serverNow()) ?: 0)
        player.prepare()
      }
    }
  }

  private fun matchPlay(play: JamPlay) {
    startAt?.cancel()
    Log.d(TAG, "match play rev=${play.rev} playing=${play.playing} held=$held in=${play.at - jam.serverNow()}ms")
    val index = items().indexOfFirst { it.id == play.current }
    if (index < 0) {
      if (play.current == null) applying { player.pause() }
      return
    }
    val serverNow = jam.serverNow()
    applying {
      if (player.currentMediaItemIndex != index) player.seekTo(index, play.positionAt(serverNow, lengthOf(play.current)))
      if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }
    when {
      !play.playing -> applying {
        player.pause()
        player.seekTo(play.positionMs)
      }
      held -> Unit
      serverNow < play.at -> {
        // Started a moment ahead so both phones can buffer: be ready at the mark, then go.
        applying {
          player.pause()
          player.seekTo(play.positionMs)
        }
        startAt = scope.launch {
          delay(play.at - serverNow)
          applying { player.play() }
        }
      }
      else -> {
        applying { player.play() }
        keepInStep()
      }
    }
  }

  /**
   * Closes any gap between this phone and the room, decided afresh each second from the gap as it
   * is now: a slight change of speed when small, a seek when not, normal speed once in step.
   */
  private fun keepInStep() {
    // Outside a Jam, playback speed is none of our business (reset() put it back on leaving).
    if (!active) return
    val play = jam.state.value?.play
    val following =
      play != null && live() && jam.clock.ready && play.playing && !held && pending.isEmpty() &&
        player.isPlaying && player.playbackState == Player.STATE_READY && player.currentMediaItem?.mediaId == play.current
    if (!following) {
      speed(1f)
      return
    }
    val expected = play!!.positionAt(jam.serverNow(), duration())
    val drift = player.currentPosition - expected
    val fix = correction(drift)
    Log.d(TAG, "step: drift=${drift}ms -> $fix")
    when (fix) {
      Correction.None -> speed(1f)
      is Correction.Nudge -> speed(fix.speed)
      Correction.Seek -> {
        speed(1f)
        applying { player.seekTo(expected) }
      }
    }
  }

  private fun speed(value: Float) {
    if (player.playbackParameters.speed != value) player.playbackParameters = PlaybackParameters(value)
  }

  private fun reset() {
    startAt?.cancel()
    speed(1f)
    known = emptyList()
    room = null
    queueRev = -1
    playRev = -1
    pending.clear()
    held = false
  }

  // Phone → room.

  override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
    if (applying > 0 || !live()) return
    if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
      held = false
      startAt?.cancel()
      val at = player.currentPosition.coerceAtLeast(0)
      send(if (playWhenReady) JamOp.Play(at) else JamOp.Pause(at))
    } else held = !playWhenReady
    Log.d(TAG, "playWhenReady=$playWhenReady reason=$reason held=$held")
  }

  override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
    if (applying > 0 || !live()) return
    when (reason) {
      Player.DISCONTINUITY_REASON_SEEK ->
        if (old.mediaItemIndex == new.mediaItemIndex) send(JamOp.Seek(new.positionMs))
        else idAt(new.mediaItemIndex)?.let { send(JamOp.Select(it, new.positionMs, playingHere())) }
      // The song the room had playing ended here: move on from it (once, whichever phone is first).
      Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> jam.state.value?.play?.current?.let { send(JamOp.Advance(it)) }
      // Removals arrive as timeline changes; the rest are the player's own adjustments.
      Player.DISCONTINUITY_REASON_REMOVE,
      Player.DISCONTINUITY_REASON_SKIP,
      Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
      Player.DISCONTINUITY_REASON_SILENCE_SKIP,
      Player.DISCONTINUITY_REASON_INTERNAL -> Unit
    }
  }

  override fun onPlaybackStateChanged(playbackState: Int) {
    if (applying > 0 || !live()) return
    // The last song finished: the room stops there too.
    if (playbackState == Player.STATE_ENDED) player.currentMediaItem?.mediaId?.let { send(JamOp.Advance(it)) }
  }

  override fun onTimelineChanged(timeline: Timeline, reason: Int) {
    if (applying > 0 || !live() || reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
    val mine = items()
    val ops = queueOps(known, mine, player.currentMediaItem?.mediaId, player.currentPosition.coerceAtLeast(0), player.playWhenReady)
    known = mine
    ops.forEach(::send)
  }

  /** Playing, or about to: held still for the room's start mark counts as playing. */
  private fun playingHere() = player.playWhenReady || startAt?.isActive == true

  private fun idAt(index: Int) = if (index in 0 until player.mediaItemCount) player.getMediaItemAt(index).mediaId else null

  private fun items() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).queueEntry() }

  private fun lengthOf(id: String?) = known.firstOrNull { it.id == id }?.track?.durationMs ?: 0L

  private companion object {
    const val TAG = "JamFollower"
  }

  private fun duration() = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
}
