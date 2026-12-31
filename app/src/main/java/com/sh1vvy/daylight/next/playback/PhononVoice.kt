// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Daylight FM's on-device fallback voice: Gradium's Phonon 31m (`gradium/phonon-31m-en`, Apache 2.0)
 * running through `xn-ptts` (`libptts_ffi.so`).
 *
 * When ElevenLabs' monthly credits are exhausted, Phonon takes over on the phone with each
 * station's matched English voice embedding from `gradium/phonon-voices` (~250 KB per voice) and
 * the quantized q8_0 model (~61.5 MB), downloaded once into [Context.getFilesDir] and kept across
 * runs.
 */
class PhononVoice(
  private val context: Context,
  private val scope: CoroutineScope,
) {
  private val dir = File(context.filesDir, DIR)
  private val lock = Mutex()
  private val fetchLock = Mutex()
  private var tts: PhononTTS? = null
  private var currentVoice: String? = null
  private var fetching: Job? = null

  private val prefs = context.getSharedPreferences("phonon", Context.MODE_PRIVATE)

  var enabled: Boolean
    get() = prefs.getBoolean("enabled", false)
    set(value) = prefs.edit().putBoolean("enabled", value).apply()

  private val http by lazy {
    OkHttpClient.Builder()
      .followRedirects(true)
      .build()
  }

  /** True once the checkpoint's config, tokenizer, quantized weights, and default voice are on disk. */
  val ready: Boolean
    get() = enabled && MODEL_FILES.all { File(dir, it).isFile }

  /** Starts downloading the checkpoint in the background if it isn't on the phone yet. */
  fun fetch() {
    if (!enabled) return
    if (ready || fetching?.isActive == true) return
    fetching = scope.launch(Dispatchers.IO) { ensureDownloaded() }
  }

  /** Releases native engine and cancels downloads when disabled. */
  fun disable() {
    enabled = false
    fetching?.cancel()
    fetching = null
    runCatching { tts?.close() }
    tts = null
    currentVoice = null
  }

  /**
   * Synthesizes [text] with [voice] into a cached 24 kHz mono 16-bit PCM WAV file for [VoiceLane]
   * with studio broadcast mic processing (and an optional station sweeper bed when [sweeper] is true),
   * or null if the model isn't ready yet and can't be fetched.
   */
  suspend fun speak(text: String, voice: String = DEFAULT, sweeper: Boolean = false): File? =
    withContext(Dispatchers.IO) {
      if (!enabled) return@withContext null
      val clean = com.sh1vvy.daylight.core.RadioPronunciation.spoken(text.trim())
      if (clean.isEmpty()) return@withContext null
      val tag = if (sweeper) "sweeper" else "mic"
      val out = File(context.cacheDir, "voice-phonon-v2-$tag-$voice-${clean.hashCode()}.wav")
      if (out.isFile && out.length() > WAV_HEADER_BYTES) return@withContext out
      if (!ready && !ensureDownloaded()) return@withContext null
      lock.withLock {
        if (out.isFile && out.length() > WAV_HEADER_BYTES) return@withContext out
        ensureVoiceFile(voice)
        val engine = engine() ?: return@withLock null
        val t0 = System.currentTimeMillis()
        runCatching {
          val available = engine.voices
          val chosen =
            when {
              voice in available -> voice
              DEFAULT in available -> DEFAULT
              available.isNotEmpty() -> available.first()
              else -> null
            }
          if (chosen != null && chosen != currentVoice) {
            engine.setVoice(chosen)
            currentVoice = chosen
          }
          val chunks = ArrayList<FloatArray>()
          var totalSamples = 0
          val stats =
            engine.speak(clean) { pcm ->
              if (pcm.isNotEmpty()) {
                chunks.add(pcm)
                totalSamples += pcm.size
              }
              true
            }
          if (totalSamples <= 0 || stats.samples <= 0L) return@runCatching null
          val raw = FloatArray(totalSamples)
          var offset = 0
          for (chunk in chunks) {
            System.arraycopy(chunk, 0, raw, offset, chunk.size)
            offset += chunk.size
          }
          val voiced = RadioAudio.processVoice(raw, SAMPLE_RATE)
          val finalPcm = if (sweeper) RadioAudio.withSweeperBed(voiced, clean.hashCode(), SAMPLE_RATE) else voiced
          RadioAudio.writePcmWav(out, finalPcm, SAMPLE_RATE)
          if (!out.isFile || out.length() <= WAV_HEADER_BYTES) return@runCatching null
          Log.d(
            "PhononVoice",
            "voiced ($chosen, $tag) in ${System.currentTimeMillis() - t0} ms " +
              "(ttfa=${stats.ttfaMs.toInt()} ms, gen=${stats.totalMs.toInt()} ms, " +
              "${"%.1f".format(finalPcm.size / SAMPLE_RATE.toDouble())} s audio): $clean",
          )
          trimCache()
          out
        }.onFailure { e ->
          Log.w("PhononVoice", "speak failed: $e")
        }.getOrNull()
      }
    }

  fun close() {
    tts?.close()
    tts = null
    currentVoice = null
  }

  private fun engine(): PhononTTS? {
    tts?.let { return it }
    if (!ready) return null
    return runCatching {
      PhononTTS(dir.absolutePath, "en").also {
        tts = it
        Log.d("PhononVoice", "loaded Phonon 31m with voices=${it.voices}")
      }
    }.onFailure { e ->
      Log.w("PhononVoice", "load failed: $e")
    }.getOrNull()
  }

  /**
   * Ensures the base checkpoint and all station voices are downloaded atomically into [dir].
   */
  private suspend fun ensureDownloaded(): Boolean =
    fetchLock.withLock {
      if (ready) {
        STATION_VOICES.forEach { ensureVoiceFile(it) }
        return@withLock true
      }
      runCatching {
        dir.mkdirs()
        val voicesDir = File(dir, "voices").apply { mkdirs() }
        for (name in MODEL_FILES) {
          val target = File(dir, name)
          if (!target.isFile) {
            Log.d("PhononVoice", "downloading $name")
            download("$MODEL_BASE/$name", target)
          }
        }
        for (voiceId in STATION_VOICES) {
          val target = File(voicesDir, "$voiceId.safetensors")
          if (!target.isFile) {
            download("$VOICES_BASE/voices/$voiceId.safetensors", target)
          }
        }
        Log.d("PhononVoice", "checkpoint ready at ${dir.absolutePath}")
        true
      }.onFailure { e ->
        Log.w("PhononVoice", "download failed: $e")
      }.getOrDefault(false)
    }

  /**
   * Downloads a single voice embedding into `<dir>/voices/<voice>.safetensors` if it isn't on disk
   * yet, and reloads [tts] if a new voice file was added after the model was already open.
   */
  private fun ensureVoiceFile(voice: String) {
    if (voice.isBlank() || voice == DEFAULT) return
    val voicesDir = File(dir, "voices").apply { mkdirs() }
    val target = File(voicesDir, "$voice.safetensors")
    if (target.isFile) return
    val added =
      runCatching {
        download("$VOICES_BASE/voices/$voice.safetensors", target)
        true
      }.onFailure { e ->
        Log.w("PhononVoice", "voice $voice download failed: $e")
      }.getOrDefault(false)
    if (added && tts != null) {
      // Phonon discovers voices/<name>.safetensors on ptts_new; reopen if a new voice arrived late.
      close()
    }
  }

  private fun download(url: String, target: File) {
    val part = File(target.parentFile, "${target.name}.part")
    try {
      http.newCall(Request.Builder().url(url).build()).execute().use { res ->
        check(res.isSuccessful) { "HTTP ${res.code} for $url" }
        val body = checkNotNull(res.body) { "Empty body for $url" }
        part.outputStream().buffered().use { out -> body.byteStream().copyTo(out) }
      }
      check(part.length() > 0L && part.renameTo(target)) { "Could not move ${part.name} to ${target.name}" }
    } finally {
      if (part.exists()) part.delete()
    }
  }

  private fun trimCache() {
    // Only the host's one-off lines are trimmed. The station idents (sweepers) are a fixed set voiced
    // ahead on every launch (warmStations): capped with the rest, each new one evicted an older one,
    // so the set never stayed whole and the phone re-voiced all of it, minutes of CPU, every launch.
    val files =
      context.cacheDir
        .listFiles { f -> f.name.startsWith("voice-phonon-") && !f.name.contains("-sweeper-") && f.name.endsWith(".wav") }
        ?.sortedByDescending(File::lastModified)
        ?: return
    files.drop(32).forEach(File::delete)
  }

  companion object {
    const val DEFAULT = "4SZHfMpw-p46Ywgs" // Harper (Adult Female, en-us)
    private const val DIR = "phonon-31m-en"
    private const val SAMPLE_RATE = 24_000
    private const val WAV_HEADER_BYTES = 44
    private const val MODEL_BASE = "https://huggingface.co/gradium/phonon-31m-en/resolve/main"
    private const val VOICES_BASE = "https://huggingface.co/gradium/phonon-voices/resolve/main"

    private val MODEL_FILES =
      listOf(
        "config.json",
        "tokenizer.json",
        "model.q8.gguf",
        "default-voice.safetensors",
      )

    /** The English voice embeddings from `gradium/phonon-voices` used by Daylight FM's stations. */
    val STATION_VOICES =
      listOf(
        "4SZHfMpw-p46Ywgs", // Harper — Daylight FM Live (live)
        "NIWIOv5vTi5eRMj8", // Juniper — The Local (local)
        "LMDIYE0Oa377Qh6Z", // Easton — Club Daylight (edm)
        "d9XCyhjo4JhkHF1d", // Miles — The Block (hiphop)
        "NbpkqMVS3CJeq2j8", // Zoey — Pop (pop)
        "0zLApsZfVLLNaEGl", // Trevor — New Music (new)
        "vjFyp2BcCyTlUmYb", // Everly — Backroads (country)
      )
  }
}
