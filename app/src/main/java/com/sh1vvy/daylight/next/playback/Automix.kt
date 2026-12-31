// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.os.Process
import androidx.media3.common.MediaItem
import com.sh1vvy.daylight.core.automix.AutomixStyle
import com.sh1vvy.daylight.core.automix.MARGIN_MS
import com.sh1vvy.daylight.core.automix.Pcm
import com.sh1vvy.daylight.core.automix.Rendered
import com.sh1vvy.daylight.core.automix.renderTransition
import com.sh1vvy.daylight.core.automix.Incoming
import com.sh1vvy.daylight.core.automix.Outgoing
import com.sh1vvy.daylight.core.automix.SongPart
import com.sh1vvy.daylight.core.automix.TransitionPlan
import com.sh1vvy.daylight.core.automix.VocalTrack
import com.sh1vvy.daylight.core.automix.planTransition
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Automix: each change of song planned from listening to both songs (see [planTransition]),
 * separate from the plain crossfade. While a song plays, the end of it and the opening of the next
 * are decoded and analysed on a low-priority thread, their singing taken from the lyrics where
 * there are timed ones, and the change planned; [Crossfader] plays the plan.
 */
internal class Automix(
  private val listener: AutomixListener,
  private val scope: CoroutineScope,
  /** The song's cache key (the same one playback reads its buffer by). */
  private val keyOf: (MediaItem) -> String?,
  /** Its length as the catalogue knows it, for the song coming in (not yet loaded by the player). */
  private val durationOf: (MediaItem) -> Long?,
  /** Where it's sung, from timed lyrics; null without them. */
  private val vocalsOf: suspend (MediaItem) -> VocalTrack?,
) {
  @Volatile var enabled = false
  @Volatile var style = AutomixStyle.GENTLE
  @Volatile var avoidVocals = true

  private val plans = object : LinkedHashMap<String, TransitionPlan>(8, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TransitionPlan>) = size > 12
  }
  private var job: Job? = null
  private var working: String? = null

  /** A change rendered and ready to play in the music player's own output ([AutomixSink]). */
  class Ready(val plan: TransitionPlan, val rendered: Rendered, val reference: Pcm, val label: String)

  private val rendered = object : LinkedHashMap<String, Ready>(4, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Ready>) = size > 2
  }

  /** The rendered change from [item] to [next], once [plan] has made it (null: none, or it couldn't be). */
  fun ready(item: MediaItem, next: MediaItem, durationMs: Long): Ready? = rendered[id(item, next, durationMs)]

  private fun id(item: MediaItem, next: MediaItem, durationMs: Long) = "${item.mediaId}>${next.mediaId}|$style|$avoidVocals|$durationMs"

  /**
   * The plan from [item] (playing, [durationMs] long) to [next], if it's ready; otherwise starts
   * listening (once) and returns null until it is.
   */
  fun plan(item: MediaItem, next: MediaItem, durationMs: Long): TransitionPlan? {
    val id = id(item, next, durationMs)
    plans[id]?.let { return it }
    if (working == id && job?.isActive == true) return null
    job?.cancel()
    working = id
    val style = style
    val avoid = avoidVocals
    job =
      scope.launch {
        val started = android.os.SystemClock.elapsedRealtime()
        val plan =
          withContext(thread) {
            AutomixListener.log("listening: ${item.mediaId} → ${next.mediaId}")
            val outKey = keyOf(item)
            val inKey = keyOf(next)
            val tail = outKey?.let { runCatching { listener.listen(item, it, durationMs, SongPart.TAIL) }.getOrNull() }
            AutomixListener.log("tail heard: ${tail != null} in ${android.os.SystemClock.elapsedRealtime() - started}ms")
            val nextMs = durationOf(next) ?: Long.MAX_VALUE / 4
            val head = inKey?.let { runCatching { listener.listen(next, it, nextMs, SongPart.HEAD) }.getOrNull() }
            AutomixListener.log("head heard: ${head != null} in ${android.os.SystemClock.elapsedRealtime() - started}ms")
            val outVocals = withTimeoutOrNull(6_000) { runCatching { vocalsOf(item) }.getOrNull() }
            val inVocals = withTimeoutOrNull(6_000) { runCatching { vocalsOf(next) }.getOrNull() }
            val plan = planTransition(Outgoing(durationMs, tail, outVocals), Incoming(nextMs, head, inVocals), style, avoid)
            AutomixListener.log("plan “${item.mediaMetadata.title}” → “${next.mediaMetadata.title}” [$style, vocals ${if (avoid) "kept apart" else "allowed"}] " +
                "out: ${tail?.let { "${"%.1f".format(it.bpm)}bpm@${"%.2f".format(it.beatConfidence)} ${"%.1f".format(it.loudnessDb)}dB end ${it.soundEndMs}" } ?: "unheard"}" +
                "${if (outVocals != null) " lyrics ${outVocals.intervals.size}" else ""} · " +
                "in: ${head?.let { "${"%.1f".format(it.bpm)}bpm@${"%.2f".format(it.beatConfidence)} ${"%.1f".format(it.loudnessDb)}dB start ${it.soundStartMs}${it.spokenUntilMs?.let { s -> " spoken→$s" } ?: ""}" } ?: "unheard"}" +
                "${if (inVocals != null) " lyrics ${inVocals.intervals.size}" else ""} · " +
                "${android.os.SystemClock.elapsedRealtime() - started}ms → ${plan.describe()}",
            )
            // Rendered sample for sample, to be played in the music player's own output.
            val ready =
              if (outKey == null || inKey == null) null
              else runCatching { render(plan, item, outKey, next, inKey, durationMs, inVocals, tail?.beatMs?.takeIf { it > 0f } ?: 500f) }
                .onFailure { AutomixListener.log("render failed: $it") }
                .getOrNull()
            plan to ready
          }
        plans[id] = plan.first
        plan.second?.let { rendered[id] = it }
      }
    return null
  }

  private fun render(plan: TransitionPlan, item: MediaItem, outKey: String, next: MediaItem, inKey: String, durationMs: Long, inSung: VocalTrack?, outBeatMs: Float): Ready? {
    val started = android.os.SystemClock.elapsedRealtime()
    val startMs = (plan.exitMs - plan.glideMs * (1 + plan.tempo) / 2).toLong()
    val out = listener.audio(item, outKey, startMs - 400, durationMs) ?: return null.also { AutomixListener.log("render: outgoing unreadable") }
    val into = listener.audio(next, inKey, 0, plan.entryMs + plan.blendMs + MARGIN_MS + 1_500) ?: return null.also { AutomixListener.log("render: incoming unreadable") }
    if (out.rate != into.rate || out.channels != into.channels) {
      AutomixListener.log("render: formats differ (${out.rate}/${out.channels} vs ${into.rate}/${into.channels}): two-player change")
      return null
    }
    val r = renderTransition(plan, out, into, inSung, outBeatMs)
    // Only the outgoing's audio right around the start is kept, to line the real stream up with.
    val at = out.frameAt(r.startMs.toDouble()).toInt()
    val from = (at - out.rate / 5).coerceAtLeast(0)
    val to = (at + out.rate / 5).coerceAtMost(out.frames)
    val reference = Pcm(out.samples.copyOfRange(from * out.channels, to * out.channels), out.channels, out.rate, (out.startUs + from * 1_000_000L / out.rate) / 1_000, out.startUs + from * 1_000_000L / out.rate)
    AutomixListener.log("rendered ${r.frames * 1_000L / r.rate}ms at ${r.rate}Hz×${r.channels} in ${android.os.SystemClock.elapsedRealtime() - started}ms")
    return Ready(plan, r, reference, "${item.mediaMetadata.title} → ${next.mediaMetadata.title}")
  }

  /** The plain blend Automix falls back on before (or without) a plan. */
  fun fallback(durationMs: Long): TransitionPlan = planTransition(Outgoing(durationMs, null, null), Incoming(Long.MAX_VALUE / 4, null, null), style, avoidVocals)

  fun close() {
    job?.cancel()
    thread.close()
  }

  private val thread =
    Executors.newSingleThreadExecutor { work ->
        Thread({
          Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
          work.run()
        }, "automix")
      }
      .asCoroutineDispatcher()
}
