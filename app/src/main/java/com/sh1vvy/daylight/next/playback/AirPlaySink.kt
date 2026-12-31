// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.sh1vvy.daylight.airplay.AirPlaySession
import com.sh1vvy.daylight.airplay.PcmRing
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** A live AirPlay session and the audio waiting for it. */
internal class AirPlayLink(val session: AirPlaySession, val ring: PcmRing)

/**
 * The player's audio output. Normally it is the phone's own sink; while AirPlay is on, decoded
 * audio goes to the receiver instead, converted to 16-bit stereo at 44.1 kHz, and the position the
 * player sees is what the receiver has actually played, so the timeline and lyrics follow the
 * speaker, and pausing or seeking takes effect there at once.
 *
 * Switching happens between buffers: the phone's buffered audio is dropped, and the hub then
 * seeks back to what was heard so nothing is skipped.
 */
@UnstableApi
internal class AirPlaySink(delegate: AudioSink, equalizer: EqLive) : ForwardingAudioSink(delegate) {
  /** Where audio should go: a link, or null for the phone. Taken up at the next buffer or flush. */
  @Volatile var requested: AirPlayLink? = null
  /** Told (on the playback thread) when a switch happened mid-stream, so the player can line up. */
  @Volatile var onSwitched: (() -> Unit)? = null
  private var link: AirPlayLink? = null
  @Volatile private var playing = false
  // The network side (pausing, flushing) runs here so the playback thread never waits on Wi-Fi.
  private val worker = Executors.newSingleThreadExecutor { Thread(it, "airplay-sink").apply { isDaemon = true } }
  @Volatile private var ready = false
  @Volatile private var basePlayed = 0L
  private var baseUs = C.TIME_UNSET
  private var inputEnded = false

  private val toInt16 = ToInt16PcmAudioProcessor()
  // The phone's sink has its own equalizer; audio leaving for AirPlay never reaches it, so it gets one here.
  private val eq = EqualizerProcessor(equalizer)
  private val resampler = SonicAudioProcessor().apply { setOutputSampleRateHz(AirPlaySession.RATE) }
  private var channels = 2
  private var converted = ByteArray(16_384)
  private var convertedStart = 0
  private var convertedEnd = 0

  override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
    super.configure(inputFormat, specifiedBufferSize, outputChannels)
    val format = AudioProcessor.AudioFormat(inputFormat.sampleRate, inputFormat.channelCount, inputFormat.pcmEncoding)
    runCatching {
      val sixteen = toInt16.configure(format).takeIf { toInt16.isActive } ?: format
      eq.configure(sixteen)
      resampler.configure(sixteen)
      channels = sixteen.channelCount
      toInt16.flush(AudioProcessor.StreamMetadata.DEFAULT)
      eq.flush(AudioProcessor.StreamMetadata.DEFAULT)
      resampler.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }
  }

  override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
    if (requested !== link) {
      super.flush()
      if (playing) super.play()
      switch()
      onSwitched?.invoke()
    }
    val current = link ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    if (!ready) return false
    if (!drain(current)) return false
    // Keep about half a second queued: enough to ride out a busy moment, little enough that the
    // player stays close to what's audible.
    if (current.ring.unread > AHEAD_BYTES) return false
    if (baseUs == C.TIME_UNSET) baseUs = presentationTimeUs
    convert(buffer)
    drain(current)
    return true
  }

  override fun playToEndOfStream() {
    val current = link ?: return super.playToEndOfStream()
    if (!inputEnded) {
      inputEnded = true
      if (resampler.isActive) {
        resampler.queueEndOfStream()
        append(resampler.output)
      }
    }
    drain(current)
  }

  override fun isEnded(): Boolean {
    val current = link ?: return super.isEnded()
    return inputEnded && convertedEnd == convertedStart && current.ring.unread == 0 && current.session.unplayedFrames == 0L
  }

  override fun hasPendingData(): Boolean {
    val current = link ?: return super.hasPendingData()
    return convertedEnd > convertedStart || current.ring.unread > 0 || current.session.unplayedFrames > 0
  }

  override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
    val current = link ?: return super.getCurrentPositionUs(sourceEnded)
    if (baseUs == C.TIME_UNSET || !ready) return AudioSink.CURRENT_POSITION_NOT_SET
    val played = (current.session.playedFrames - basePlayed).coerceAtLeast(0)
    return baseUs + played * 1_000_000L / AirPlaySession.RATE
  }

  override fun play() {
    playing = true
    super.play()
    link?.let { l -> worker.execute { if (ready) l.session.play() } }
  }

  override fun pause() {
    playing = false
    super.pause()
    // The receiver drops what it buffered; those frames go back in the queue for the resume.
    link?.let { l -> worker.execute { l.ring.rewind(l.session.pause()) } }
  }

  override fun flush() {
    super.flush()
    switch()
  }

  /** Takes up [requested] and starts the AirPlay side clean. */
  private fun switch() {
    val target = requested
    val previous = link
    if (target !== previous) {
      link = target
      previous?.let { old -> worker.execute { old.session.pause() } }
    }
    convertedStart = 0
    convertedEnd = 0
    inputEnded = false
    baseUs = C.TIME_UNSET
    runCatching {
      toInt16.flush(AudioProcessor.StreamMetadata.DEFAULT)
      eq.flush(AudioProcessor.StreamMetadata.DEFAULT)
      resampler.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }
    val current = link ?: return
    ready = false
    worker.execute {
      current.session.pause()
      current.ring.clear()
      basePlayed = current.session.playedFrames
      ready = true
      if (playing) current.session.play()
    }
  }

  override fun reset() {
    super.reset()
    toInt16.reset()
    eq.reset()
    resampler.reset()
    resampler.setOutputSampleRateHz(AirPlaySession.RATE)
  }

  /** Decoded PCM to 16-bit big-endian stereo at 44.1 kHz, into [converted]. */
  private fun convert(buffer: ByteBuffer) {
    var data = buffer
    if (toInt16.isActive) {
      toInt16.queueInput(data)
      data = toInt16.output
    }
    if (eq.isActive) {
      eq.queueInput(data)
      data = eq.output
    }
    if (resampler.isActive) {
      resampler.queueInput(data)
      data = resampler.output
    }
    append(data)
    buffer.position(buffer.limit())
  }

  private fun append(data: ByteBuffer) {
    val frameBytes = channels * 2
    val frames = data.remaining() / frameBytes
    if (frames == 0) return
    if (convertedStart > 0) {
      System.arraycopy(converted, convertedStart, converted, 0, convertedEnd - convertedStart)
      convertedEnd -= convertedStart
      convertedStart = 0
    }
    val needed = convertedEnd + frames * 4
    if (needed > converted.size) converted = converted.copyOf(maxOf(needed, converted.size * 2))
    val base = data.position()
    var out = convertedEnd
    for (f in 0 until frames) {
      val at = base + f * frameBytes
      val leftLo = data.get(at)
      val leftHi = data.get(at + 1)
      val rightLo = if (channels > 1) data.get(at + 2) else leftLo
      val rightHi = if (channels > 1) data.get(at + 3) else leftHi
      converted[out] = leftHi
      converted[out + 1] = leftLo
      converted[out + 2] = rightHi
      converted[out + 3] = rightLo
      out += 4
    }
    convertedEnd = out
    data.position(data.limit())
  }

  /** Moves converted audio into the ring; true once nothing is left over. */
  private fun drain(current: AirPlayLink): Boolean {
    if (convertedEnd > convertedStart) {
      convertedStart += current.ring.write(converted, convertedStart, convertedEnd - convertedStart)
    }
    return convertedEnd == convertedStart
  }

  private companion object {
    const val AHEAD_BYTES = AirPlaySession.RATE * 4 / 2
  }
}
