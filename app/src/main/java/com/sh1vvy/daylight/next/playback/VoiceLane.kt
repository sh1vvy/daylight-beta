// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.sh1vvy.daylight.core.Talk
import com.sh1vvy.daylight.core.Vocals
import com.sh1vvy.daylight.core.fitTalk

/**
 * Daylight FM's host: a short spoken clip laid over a change of song, with the music dipped
 * under it, the way a presenter talks over a segue. Where it sits depends on what it is ([Talk])
 * and where the singing leaves room ([fitTalk]): a filler rides the blend between the two songs, a
 * link talks over the outro and into the next intro, or over the next song's intro, and now and
 * then after the song has ended.
 * Skipping the song, pausing, or a sleep fade calls the link off.
 *
 * Only on the phone's own output: on a Cast device or AirPlay the voice would come from the
 * wrong place, so the caller doesn't ask (see [ListeningService]).
 */
internal class VoiceLane(
  private val context: Context,
  private val music: ExoPlayer,
  private val scope: CoroutineScope,
  /** How long the current song will overlap the next ([Crossfader]); 0 for a plain change. */
  private val blend: () -> Long = { 0L },
  /** True while the songs are crossing: the crossfade sets the music's level, under [musicCeiling]. */
  private val mixing: () -> Boolean = { false },
  /** Told when the host starts and stops being heard (the player shows the station meanwhile). */
  private val onSpeaking: (Boolean) -> Unit = {},
) {
  // Never takes audio focus (that would pause the music it sits over); its own audio session, so the
  // voice can be lifted above the music ([lift]).
  private val session = (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).generateAudioSessionId()
  private val voice =
    ExoPlayer.Builder(context).build().apply {
      setAudioSessionId(session)
      setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
        false,
      )
      addListener(
        object : Player.Listener {
          override fun onPlayerError(error: androidx.media3.common.PlaybackException) { android.util.Log.w(TAG, "voice failed", error) }
        }
      )
    }
  // Studio voices come in quieter than mastered music: the voice is raised so every word clears the bed.
  private val lift =
    runCatching { android.media.audiofx.LoudnessEnhancer(session).apply { setTargetGain(VOICE_LIFT_MB); enabled = true } }
      .onFailure { android.util.Log.w(TAG, "no voice lift: $it") }
      .getOrNull()
  private val tuner =
    ExoPlayer.Builder(context).build().apply {
      setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SONIFICATION).build(),
        false,
      )
    }
  private var link: Job? = null
  // The link whose voice is (or was last) heard. It may no longer be [link]: a newer link can be
  // waiting behind it, and when it finishes it must still bring the music up and the logo down.
  private var speaker: Job? = null
  private var ramp: Job? = null
  private var ducked = false
  // How far the music dips for the clip speaking now.
  private var depth = DUCKED
  @Volatile private var activelySpeaking = false
  @Volatile private var waitingForIntro = false
  @Volatile private var sayingNow = false
  @Volatile private var placement: Talk? = null

  /** Current music volume ceiling (1.0f normally, [DUCKED] while the host speaks), respected by [Crossfader]. */
  @Volatile var musicCeiling: Float = 1f
    private set

  val busy: Boolean
    get() = activelySpeaking || waitingForIntro || sayingNow

  /** True if a voice link is scheduled, waiting for outro/intro, or actively speaking. */
  val hasScheduledLink: Boolean
    get() = link?.isActive == true || activelySpeaking || waitingForIntro || sayingNow

  /** False while a link that talks after the song's end is coming: that change stays plain. */
  val allowsBlend: Boolean
    get() = !(placement == Talk.END && hasScheduledLink)

  /** Ensures music volume and ceiling are restored to 1.0f when idle. */
  fun resetCeiling() {
    if (!activelySpeaking && !ducked) {
      ramp?.cancel()
      musicCeiling = 1f
      if (!mixing()) music.volume = 1f
    }
  }

  /** The station's sting (assets/[STING]), under a filler or an ID; nothing when the app has none. */
  private fun playSting() {
    val file = java.io.File(context.cacheDir, STING)
    if (file.length() == 0L) runCatching { context.assets.open(STING).use { input -> file.outputStream().use { input.copyTo(it) } } }.onFailure { return }
    tuner.stop()
    tuner.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
    tuner.volume = STING_LEVEL
    tuner.prepare()
    tuner.play()
    android.util.Log.d(TAG, "sting under ${music.currentMediaItem?.mediaMetadata?.title}")
  }

  /** Plays a brief (~360 ms) analog FM dial lock-in sweep when tuning into a station. */
  fun playTuneSweep() {
    scope.launch {
      val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RadioAudio.tuningSweepFile(context.cacheDir) } ?: return@launch
      tuner.stop()
      tuner.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
      tuner.volume = 0.65f
      tuner.prepare()
      tuner.play()
    }
  }

  /**
   * Says [clip] around the change from the song playing now to the next, where [where] asks and
   * the singing allows ([fitTalk] with [vocals]: the outgoing and incoming songs' sung stretches,
   * when their lyrics are timed). Returns at once; a newer link replaces a waiting one, while waiting
   * politely if an opening greeting is still finishing. [heard] says, once it's over, whether the
   * clip was heard.
   */
  fun sayAtChange(
    clip: Uri,
    where: Talk,
    vocals: Pair<Vocals?, Vocals?> = null to null,
    /** The station's sting under it (fillers and IDs). */
    sting: Boolean = false,
    heard: (Boolean) -> Unit = {},
    onSpeak: () -> Unit = {},
    stillTrue: () -> Boolean = { true },
  ) {
    val item = music.currentMediaItem?.mediaId ?: return
    val previous = link
    placement = where
    var spoke = false
    link =
      scope.launch {
        // If an opening greeting or previous ramp is still finishing its last words over this song's intro, let it finish.
        if (busy && previous?.isActive == true) {
          withTimeoutOrNull(60_000L) { previous.join() }
        } else {
          previous?.cancel()
        }
        while (busy) delay(50)
        placement = where
        val length = load(clip) ?: return@launch
        val song =
          withTimeoutOrNull(15_000L) {
            while (music.currentMediaItem?.mediaId == item) {
              music.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { return@withTimeoutOrNull it }
              delay(100)
            }
            null
          } ?: return@launch
        val fit = fitTalk(where, length, song, if (where == Talk.END) 0L else blend(), vocals.first, vocals.second)
        placement = fit.talk
        if (fit.talk == Talk.INTRO) {
          waitingForIntro = true
          try {
            spoke = overIntro(item, fit.rideMs, onSpeak, stillTrue)
          } finally {
            waitingForIntro = false
          }
          return@launch
        }
        val before = (length - fit.rideMs).coerceAtLeast(0L)
        while (isActive) {
          if (music.currentMediaItem?.mediaId != item) return@launch
          val duration = music.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: song
          // The change is where the next song takes over: earlier than the end when they blend.
          val change = duration - (if (fit.talk == Talk.END) 0L else blend())
          val early = change - music.currentPosition - before - DUCK_MS
          if (early <= 0) break
          delay(if (early > 2_000) 1_000 else if (early > 300) early - 150 else 35)
        }
        if (!music.isPlaying || music.currentMediaItem?.mediaId != item || !stillTrue()) return@launch
        // Too late to fit (a skip landed near the end): stay quiet rather than start late.
        if (music.duration != C.TIME_UNSET && music.duration > 0 && music.duration - music.currentPosition < 1_000L) return@launch
        spoke = true
        onSpeak()
        if (sting) playSting()
        speak(if (fit.talk == Talk.FILLER) FILLER_DUCKED else DUCKED)
      }.also {
        releaseWhenDone(it)
        it.invokeOnCompletion { heard(spoke) }
      }
  }

  /** The change goes by as it would; the voice comes in [at] into the next song's opening. */
  private suspend fun overIntro(from: String, at: Long, onSpeak: () -> Unit, stillTrue: () -> Boolean): Boolean {
    val moved = withTimeoutOrNull(10 * 60_000L) { while (music.currentMediaItem?.mediaId == from) delay(250) }
    if (moved == null) return false
    withTimeoutOrNull(START_WAIT_MS) { while (!music.isPlaying || music.currentPosition < at - DUCK_MS) delay(40) }
    if (!music.isPlaying || music.currentPosition > INTRO_LATEST_MS || !stillTrue()) return false
    onSpeak()
    speak(DUCKED)
    return true
  }

  /** Over the tail of the song playing now, riding into the next one (an hour's ID, a link). */
  fun sayOverTail(clip: Uri, stillTrue: () -> Boolean = { true }) = sayAtChange(clip, Talk.OUTRO, stillTrue = stillTrue)

  /**
   * Says [clip] now, over the song playing (the station's greeting when tuning in). Waits until the
   * song has played for a couple of seconds so the music establishes itself first, and skips only if
   * the song is already near its end.
   */
  fun sayNow(clip: Uri, onSpeak: () -> Unit = {}, stillTrue: () -> Boolean = { true }) {
    cancel()
    val item = music.currentMediaItem?.mediaId ?: return
    placement = null
    sayingNow = true
    link =
      scope.launch {
        try {
          val length = load(clip) ?: return@launch
          withTimeoutOrNull(START_WAIT_MS) { while (!music.isPlaying && music.currentMediaItem?.mediaId == item) delay(40) }
          val startPos = music.currentPosition.coerceAtLeast(0L)
          val triggerPos = startPos + (INTO_SONG_MS - DUCK_MS).coerceAtLeast(0L)
          withTimeoutOrNull(START_WAIT_MS) { while (music.currentMediaItem?.mediaId == item && (!music.isPlaying || music.currentPosition < triggerPos)) delay(40) }
          val duration = music.duration.takeIf { it != C.TIME_UNSET && it > 0 }
          val left = if (duration != null) duration - music.currentPosition else Long.MAX_VALUE
          if (!music.isPlaying || music.currentMediaItem?.mediaId != item || left < length + 4_000L || !stillTrue()) {
            android.util.Log.d(TAG, "sayNow skipped: playing=${music.isPlaying} pos=${music.currentPosition} left=$left sameItem=${music.currentMediaItem?.mediaId == item}")
            return@launch
          }
          onSpeak()
          speak(DUCKED)
        } finally {
          sayingNow = false
        }
      }.also(::releaseWhenDone)
  }

  /**
   * A link that ends lets the music back up if it's still the current one, or if it's the one that
   * spoke: a newer link waiting behind a voice that rides into the next song must not leave that
   * song ducked under the station's logo until its own turn comes.
   */
  private fun releaseWhenDone(job: Job) {
    job.invokeOnCompletion {
      if (speaker === job) {
        speaker = null
        release()
      } else if (link === job && speaker?.isActive != true && !activelySpeaking && !waitingForIntro) {
        release()
      }
    }
  }

  /** Loads [clip] paused (play() alone survives stop()); its length once ready, null if it can't be. */
  private suspend fun load(clip: Uri): Long? {
    voice.playWhenReady = false
    voice.setMediaItem(MediaItem.fromUri(clip))
    voice.prepare()
    while (voice.playbackState != Player.STATE_READY) {
      if (voice.playbackState == Player.STATE_IDLE || voice.playbackState == Player.STATE_ENDED) return null
      delay(20)
    }
    return voice.duration.takeIf { it != C.TIME_UNSET && it > 0 }
  }

  private suspend fun speak(dip: Float) {
    speaker = currentCoroutineContext()[Job]
    activelySpeaking = true
    depth = dip
    duck(true)
    delay(DUCK_MS)
    voice.play()
    android.util.Log.d(TAG, "speaking over ${music.currentMediaItem?.mediaMetadata?.title} at ${music.currentPosition / 1000} s")
    onSpeaking(true)
    // However the clip ends: played out, or failed (idle). Never longer than the clip itself, with room for a stall.
    val limit = android.os.SystemClock.uptimeMillis() + (voice.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 60_000L) + 5_000L
    while (currentCoroutineContext().isActive && voice.playbackState != Player.STATE_ENDED && voice.playbackState != Player.STATE_IDLE &&
      android.os.SystemClock.uptimeMillis() < limit) {
      // A pause or stop on the music ends the link; the next song arriving under it doesn't.
      if (!music.playWhenReady) {
        voice.stop()
        break
      }
      delay(50)
    }
  }

  /** Calls off a pending or playing link and brings the music back up. */
  fun cancel() {
    waitingForIntro = false
    sayingNow = false
    link?.cancel()
    link = null
    speaker?.cancel()
    speaker = null
    release()
  }

  fun close() {
    cancel()
    tuner.release()
    lift?.release()
    voice.release()
  }

  private fun release() {
    activelySpeaking = false
    waitingForIntro = false
    sayingNow = false
    placement = null
    voice.playWhenReady = false
    voice.stop()
    voice.clearMediaItems()
    onSpeaking(false)
    duck(false)
  }

  /**
   * Eases the music down under the voice, or back up (slower, so the song swells back in). While
   * the songs are crossing, the crossfade owns the players' levels and follows [musicCeiling].
   */
  private fun duck(down: Boolean) {
    if (!down && activelySpeaking) return
    if (ducked == down) return
    ducked = down
    ramp?.cancel()
    val from = musicCeiling.coerceIn(0f, 1f)
    val to = if (down) depth else 1f
    val span = if (down) DUCK_MS else RISE_MS
    ramp =
      scope.launch {
        val start = android.os.SystemClock.uptimeMillis()
        while (isActive) {
          val t = ((android.os.SystemClock.uptimeMillis() - start).toFloat() / span).coerceAtMost(1f)
          // Smoothstep: no click at either end of the ramp.
          val level = from + (to - from) * t * t * (3 - 2 * t)
          musicCeiling = level
          if (!mixing()) music.volume = level
          if (t >= 1f) break
          delay(16)
        }
        if (!down) {
          musicCeiling = 1f
          if (!mixing()) music.volume = 1f
        }
      }
  }

  private companion object {
    const val TAG = "VoiceLane"

    /** Music level under the voice. */
    // About −14 dB: the bed stays there, but every word of a link is clear over it (−9 dB buried the quieter voices).
    const val DUCKED = 0.2f
    /** A filler is a few words over the blend: a lighter dip (about −10 dB). */
    const val FILLER_DUCKED = 0.32f
    /** How much the voice is raised, in millibels (+6 dB). */
    const val VOICE_LIFT_MB = 600
    /** The sting that ships with the app, and how loud it sits under the voice. */
    const val STING = "fm-sting.mp3"
    const val STING_LEVEL = 0.45f
    const val DUCK_MS = 350L
    const val RISE_MS = 550L
    /** The voice ends this long before the song does, so the last note rings out. */
    const val LEAD_MS = 1_200L
    /** A greeting only lands over a song's opening. */
    const val OPENING_MS = 40_000L
    /** How far into the first song the greeting starts. */
    const val INTO_SONG_MS = 2_000L
    /** A link over the next song's intro starts no later than this (where [fitTalk] puts it, else not at all). */
    const val INTRO_LATEST_MS = 9_000L
    const val START_WAIT_MS = 25_000L
  }
}
