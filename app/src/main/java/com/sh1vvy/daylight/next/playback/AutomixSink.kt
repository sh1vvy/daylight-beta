// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.sh1vvy.daylight.core.automix.Pcm
import com.sh1vvy.daylight.core.automix.Rendered
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Automix in the music player's own output, sample for sample (no second player).
 *
 * Armed with a [Rendered] change, it lets the outgoing song through until the render's start, then
 * plays the render in its place frame for frame while the outgoing is still the stream ([Phase.OUT]).
 * Once the outgoing has nothing more to be heard, the rest of it is let race through unheard
 * ([Phase.RACE]) while the render keeps the speaker fed; when the incoming song's own stream
 * arrives, it's dropped up to where the render has got to and taken over from there
 * ([Phase.CATCHUP]), lined up by matching the waveforms and crossfaded over 5 ms.
 *
 * Media time comes from the renderer: a buffer's time less the stream's offset
 * ([setOutputStreamOffsetUs]), which changes when the next song's stream begins.
 */
@UnstableApi
internal class AutomixSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {
  /** A change waiting to start: the render, and the outgoing's own decoded audio around the start (to line up with). */
  class Armed(val rendered: Rendered, val reference: Pcm, val label: String, val outgoingEndUs: Long)

  @Volatile private var armed: Armed? = null
  @Volatile private var armedOffsetUs = Long.MIN_VALUE
  /** Told what happened (debug log). Called on the playback thread. */
  @Volatile var onEvent: ((String) -> Unit)? = null
  /** True while a change is being played (the caller shouldn't start another way of changing). */
  @Volatile var busy = false
    private set

  @Volatile private var streamOffsetUs = 0L
  private enum class Phase { PASS, OUT, RACE, CATCHUP }
  private var phase = Phase.PASS
  private var active: Armed? = null
  private var playhead = 0
  private var incomingOffsetUs = 0L
  private var ownPtsUs = 0L
  private var raceFrom = 0L

  private var rate = 0
  private var channels = 0
  private var float = false
  private var frameBytes = 0
  private var pcm = false

  private var staged: ByteBuffer = ByteBuffer.allocateDirect(0)
  private var stagedPts = 0L
  private var hasStaged = false
  // The buffer the delegate is part-way through (it must be offered again until done).
  private var held: ByteBuffer? = null
  private var heldPts = 0L
  // Which input buffer we're on, and where it started, to know how much of it is used.
  private var current: ByteBuffer? = null
  private var currentPts = 0L
  private var currentStart = 0

  /** Readies a change; it starts when the outgoing song (the stream playing now) reaches the render's start. */
  fun arm(rendered: Rendered, reference: Pcm, label: String, outgoingEndMs: Long) {
    armedOffsetUs = streamOffsetUs
    armed = Armed(rendered, reference, label, outgoingEndMs * 1_000)
  }

  /** Drops a change that hasn't started (one under way finishes: stopping it would be heard). */
  fun disarm() {
    armed = null
  }

  val isArmed: Boolean
    get() = armed != null

  override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
    super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    streamOffsetUs = outputStreamOffsetUs
    if ((phase == Phase.OUT || phase == Phase.RACE) && outputStreamOffsetUs != armedOffsetUs) {
      incomingOffsetUs = outputStreamOffsetUs
      phase = Phase.CATCHUP
      ownPtsUs = incomingOffsetUs + active!!.rendered.incomingUsAt(playhead.toLong())
    }
  }

  override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
    super.configure(inputFormat, specifiedBufferSize, outputChannels)
    rate = inputFormat.sampleRate
    channels = inputFormat.channelCount
    pcm = inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT || inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT
    float = inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT
    frameBytes = channels * if (float) 4 else 2
    active?.let { if (!fits(it.rendered)) abort("the format changed") }
  }

  override fun flush() {
    super.flush()
    held = null
    hasStaged = false
    current = null
    if (phase != Phase.PASS) abort("flushed (seek or skip)")
  }

  override fun reset() {
    super.reset()
    held = null
    hasStaged = false
    current = null
    if (phase != Phase.PASS) abort("reset")
  }

  private fun fits(r: Rendered) = pcm && r.rate == rate && r.channels == channels

  private fun abort(why: String) {
    onEvent?.invoke("automix sink: stopped mid-change ($why)")
    phase = Phase.PASS
    active = null
    busy = false
  }

  override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
    if (buffer !== current || presentationTimeUs != currentPts) {
      current = buffer
      currentPts = presentationTimeUs
      currentStart = buffer.position()
    }
    // What the delegate already has must finish first, as it is.
    held?.let {
      if (it !== buffer) {
        // A buffer we handed over is always offered again until it's used up; anything else is a bug upstream.
        held = null
      } else {
        val done = super.handleBuffer(buffer, heldPts, encodedAccessUnitCount)
        if (done) held = null
        return done
      }
    }
    // Racing, unheard input is taken at once whatever the speaker's doing (pacing it by the render
    // would hold the race to below real time); otherwise what's staged goes first.
    if (hasStaged && !pushStaged() && !racing()) return false
    while (true) {
      when (phase) {
        Phase.PASS -> return pass(buffer, encodedAccessUnitCount)
        Phase.OUT -> {
          if (!buffer.hasRemaining()) return true
          if (!out(buffer)) return false
        }
        Phase.RACE -> return race(buffer)
        Phase.CATCHUP -> return catchUp(buffer, encodedAccessUnitCount)
      }
    }
  }

  /** Media time (µs, in the stream at [offsetUs]) of the next unused frame of [buffer]. */
  private fun nextUs(buffer: ByteBuffer, offsetUs: Long): Long =
    currentPts - offsetUs + ((buffer.position() - currentStart) / frameBytes) * 1_000_000L / rate

  private fun pass(buffer: ByteBuffer, count: Int): Boolean {
    val a = armed
    if (a != null && pcm && streamOffsetUs == armedOffsetUs && fits(a.rendered) && buffer.hasRemaining()) {
      val atUs = nextUs(buffer, streamOffsetUs)
      val frames = buffer.remaining() / frameBytes
      val startUs = a.rendered.startMs * 1_000
      val endUs = atUs + frames * 1_000_000L / rate
      when {
        atUs > startUs + LATE_US -> {
          armed = null
          onEvent?.invoke("automix sink: joined ${(atUs - startUs) / 1_000} ms past the change's start (a seek?): plain change")
        }
        endUs >= startUs - NEAR_US -> {
          // The render's first frame is in (or just after) this buffer: find exactly where, by the waveform.
          var j = ((startUs - atUs) * rate / 1_000_000L).toInt()
          val refAt = a.reference.frameAt(a.rendered.startMs.toDouble()).roundToInt()
          val lag = lineUp(buffer, frames, a.reference.samples, refAt - j)
          if (lag != null) j -= lag
          if (j < frames) return begin(a, buffer, j, lag)
        }
      }
    }
    return hand(buffer, count)
  }

  /** Hands what's left of [buffer] to the delegate as it is. */
  private fun hand(buffer: ByteBuffer, count: Int): Boolean {
    if (!buffer.hasRemaining()) return true
    val pts = currentPts + ((buffer.position() - currentStart) / frameBytes) * 1_000_000L / rate
    val done = super.handleBuffer(buffer, pts, count)
    if (!done) {
      held = buffer
      heldPts = pts
    }
    return done
  }

  private fun begin(a: Armed, buffer: ByteBuffer, before: Int, lag: Int?): Boolean {
    armed = null
    active = a
    busy = true
    phase = Phase.OUT
    playhead = 0
    if (before > 0) {
      // The outgoing's own frames up to the render's start go out as they are.
      stageRaw(buffer, before)
      if (!pushStaged()) return false
    } else if (before < 0) playhead = -before
    onEvent?.invoke("automix sink: started “${a.label}”${if (lag != null) ", lined up by $lag frames" else ", not lined up (quiet)"}")
    while (buffer.hasRemaining() && phase == Phase.OUT) if (!out(buffer)) return false
    return if (phase == Phase.OUT) true else handleBuffer(buffer, currentPts, 1)
  }

  /** The render in place of the outgoing, frame for frame. False when the delegate is full. */
  private fun out(buffer: ByteBuffer): Boolean {
    val r = active!!.rendered
    val take = minOf(buffer.remaining() / frameBytes, r.outgoingFrames - playhead, CHUNK)
    if (take > 0) {
      val pts = currentPts + ((buffer.position() - currentStart) / frameBytes) * 1_000_000L / rate
      buffer.position(buffer.position() + take * frameBytes)
      stageRender(take, pts)
      ownPtsUs = pts + take * 1_000_000L / rate
      if (!pushStaged()) return false
    }
    if (playhead >= r.outgoingFrames) {
      phase = Phase.RACE
      raceFrom = android.os.SystemClock.elapsedRealtime()
      // Stamped at the outgoing's end from here on: the player sees itself behind and hurries its
      // decoder through the rest (it only wakes as fast as the output's timestamps say it must).
      ownPtsUs = armedOffsetUs + active!!.outgoingEndUs
      onEvent?.invoke("automix sink: the outgoing has been let go; racing its rest")
    }
    return true
  }

  /** The rest of the outgoing goes unheard; the render keeps playing. */
  private fun race(buffer: ByteBuffer): Boolean {
    trace("race", buffer, armedOffsetUs)
    buffer.position(buffer.limit())
    feedOwn()
    return true
  }

  private var traced = 0

  /** Debug builds: every 25th buffer while racing, where the input is and when. */
  private fun trace(what: String, buffer: ByteBuffer, offsetUs: Long) {
    if (!com.sh1vvy.daylight.next.BuildConfig.DEBUG || traced++ % 25 != 0) return
    onEvent?.invoke("  $what: input at ${nextUs(buffer, offsetUs) / 1_000} ms, ${buffer.remaining() / frameBytes} frames, render ${playhead * 1_000L / rate} ms, +${android.os.SystemClock.elapsedRealtime() - raceFrom} ms")
  }

  private fun racing(): Boolean =
    phase == Phase.RACE || (phase == Phase.CATCHUP && current?.let { behind(it) } == true)

  /** Whether [buffer] (the incoming's own stream) is still short of where the render has got to. */
  private fun behind(buffer: ByteBuffer): Boolean {
    val r = active?.rendered ?: return false
    val frames = buffer.remaining() / frameBytes
    return nextUs(buffer, incomingOffsetUs) + frames * 1_000_000L / rate < r.incomingUsAt(playhead.toLong()) - NEAR_US
  }

  /** Plays on from the render while the delegate has room. */
  private fun feedOwn() {
    val r = active?.rendered ?: return
    if (hasStaged && !pushStaged()) return
    while (playhead < r.frames) {
      val take = minOf(CHUNK, r.frames - playhead)
      stageRender(take, ownPtsUs)
      ownPtsUs += take * 1_000_000L / rate
      if (!pushStaged()) return
    }
  }

  private fun catchUp(buffer: ByteBuffer, count: Int): Boolean {
    val r = active!!.rendered
    if (!buffer.hasRemaining()) return true
    val atUs = nextUs(buffer, incomingOffsetUs)
    val frames = buffer.remaining() / frameBytes
    val targetUs = r.incomingUsAt(playhead.toLong())
    trace("catch up (to ${targetUs / 1_000})", buffer, incomingOffsetUs)
    val endUs = atUs + frames * 1_000_000L / rate
    if (endUs < targetUs - NEAR_US) {
      // Still behind where the render is: drop it. Far behind, the render keeps going; close, it
      // holds (what's queued plays out) so the player, its clock nearing the stream, hurries the
      // last stretch instead of keeping a steady lead that would never close.
      buffer.position(buffer.limit())
      if (targetUs - endUs > HOLD_US) feedOwn()
      if (playhead >= r.frames) abort("the render ran out before the next song caught up")
      return true
    }
    var j = ((targetUs - atUs) * rate / 1_000_000L).toInt()
    val lag = lineUp(buffer, frames, r.samples, playhead - j)
    if (lag != null) j -= lag
    if (j >= frames) {
      // Just short of the render: drop it and hold (feeding on here would run away from the stream).
      buffer.position(buffer.limit())
      return true
    }
    if (j < 0) {
      // The real stream starts a little after the render's point: play the render up to it first.
      val gap = minOf(-j, r.frames - playhead)
      stageRender(gap, ownPtsUs)
      ownPtsUs += gap * 1_000_000L / rate
      if (!pushStaged()) return false
      j = 0
    }
    buffer.position(buffer.position() + j * frameBytes)
    // 5 ms from the render into the real stream.
    val fade = minOf(rate / 200, buffer.remaining() / frameBytes, r.frames - playhead)
    if (fade > 0) {
      ensure(fade * frameBytes)
      for (i in 0 until fade) {
        val t = (i + 1).toFloat() / (fade + 1)
        for (c in 0 until channels) {
          val real = read(buffer, buffer.position() + (i * channels + c) * (if (float) 4 else 2))
          val own = r.samples[(playhead + i) * channels + c]
          write(own * (1f - t) + real * t)
        }
      }
      buffer.position(buffer.position() + fade * frameBytes)
      stagedPts = incomingOffsetUs + r.incomingUsAt(playhead.toLong())
      finishStage()
      playhead += fade
    }
    onEvent?.invoke("automix sink: handed over to the next song${if (lag != null) " (lined up by $lag frames)" else ""} after racing ${android.os.SystemClock.elapsedRealtime() - raceFrom} ms, ${(r.frames - playhead) * 1_000L / rate} ms of render to spare")
    phase = Phase.PASS
    active = null
    busy = false
    if (hasStaged && !pushStaged()) return false
    return hand(buffer, count)
  }

  /**
   * Where [buffer]'s next frames sit in [samples] (interleaved, same channels): the offset (frames)
   * from [guess] that matches the waveform best, within ±[SEARCH_FRAMES]; null when the audio is too
   * quiet or too unlike to tell.
   */
  private fun lineUp(buffer: ByteBuffer, frames: Int, samples: FloatArray, guess: Int): Int? {
    val n = minOf(frames, MATCH_FRAMES)
    if (n < 64) return null
    val real = FloatArray(n) { i ->
      var s = 0f
      for (c in 0 until channels) s += read(buffer, buffer.position() + (i * channels + c) * (if (float) 4 else 2))
      s
    }
    val energy = real.fold(0.0) { acc, x -> acc + x * x }
    if (energy < n * 1e-6) return null
    val total = samples.size / channels
    fun own(f: Int): Float {
      if (f < 0 || f >= total) return 0f
      var s = 0f
      for (c in 0 until channels) s += samples[f * channels + c]
      return s
    }
    var best = -1.0
    var bestAt = 0
    for (d in -SEARCH_FRAMES..SEARCH_FRAMES) {
      var dot = 0.0
      var own2 = 0.0
      var i = 0
      while (i < n) {
        val o = own(guess + d + i)
        dot += real[i] * o
        own2 += o * o
        i += 2
      }
      val score = if (own2 <= 0) 0.0 else dot / sqrt(own2 * energy / 2)
      if (score > best) {
        best = score
        bestAt = d
      }
    }
    return if (best > 0.6) bestAt else null
  }

  private fun read(buffer: ByteBuffer, at: Int): Float =
    if (float) buffer.order(ByteOrder.nativeOrder()).getFloat(at) else buffer.order(ByteOrder.nativeOrder()).getShort(at) / 32_768f

  private fun ensure(bytes: Int) {
    if (staged.capacity() < bytes) staged = ByteBuffer.allocateDirect(bytes * 2).order(ByteOrder.nativeOrder())
    staged.clear()
  }

  private fun write(x: Float) {
    if (float) staged.putFloat(x) else staged.putShort((x.coerceIn(-1f, 1f) * 32_767f).roundToInt().toShort())
  }

  private fun finishStage() {
    staged.flip()
    hasStaged = true
  }

  /** The next [frames] of the render, as the stream's samples. */
  private fun stageRender(frames: Int, pts: Long) {
    val r = active!!.rendered
    ensure(frames * frameBytes)
    val from = playhead * channels
    for (i in 0 until frames * channels) write(r.samples[from + i])
    playhead += frames
    stagedPts = pts
    finishStage()
  }

  /** [frames] of [buffer] as they are, staged (so the delegate never sees a part of a buffer it didn't start). */
  private fun stageRaw(buffer: ByteBuffer, frames: Int) {
    ensure(frames * frameBytes)
    val pts = currentPts + ((buffer.position() - currentStart) / frameBytes) * 1_000_000L / rate
    val slice = buffer.duplicate()
    slice.limit(buffer.position() + frames * frameBytes)
    staged.put(slice)
    buffer.position(buffer.position() + frames * frameBytes)
    stagedPts = pts
    finishStage()
  }

  private fun pushStaged(): Boolean {
    val done = super.handleBuffer(staged, stagedPts, 1)
    if (done) hasStaged = false
    return done
  }

  private companion object {
    const val CHUNK = 2_048
    /** A buffer this close before the start is looked at (the decoders can differ by a few ms). */
    const val NEAR_US = 40_000L
    /** Arriving this far past the start (a seek into the change) gives up on it. */
    const val LATE_US = 60_000L
    /** Within this of the render, the render stops queueing more so the stream can catch it. */
    const val HOLD_US = 500_000L
    const val MATCH_FRAMES = 1_024
    const val SEARCH_FRAMES = 480

  }
}
