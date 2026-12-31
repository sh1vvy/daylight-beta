// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Daylight FM's host in an ElevenLabs voice, while the account's credits last.
 *
 * Checks the account's remaining credits once per app start ([checkOnce]). If credits are spent or
 * the API refuses, ElevenLabs is marked unavailable for the rest of the session so Daylight never
 * waits on it again and immediately uses the on-device fallback ([PhononVoice]).
 */
internal class ElevenLabsVoice(
  private val context: Context,
  val key: String,
  voice: String,
  /** Daylight's own account, through its server, when there's no [key] (the app carries none). */
  private val gate: com.sh1vvy.daylight.next.data.Gate? = null,
) {
  private val voice = voice.ifBlank { DEFAULT_VOICE }
  private val checkLock = Mutex()
  @Volatile private var checked = false
  @Volatile private var working = false

  val available: Boolean
    get() = (key.isNotBlank() || gate != null) && working

  /**
   * Checks once per app start whether the ElevenLabs API key is working and has enough remaining
   * character credits ([MIN_CREDITS]) to voice host links. Subsequent calls return the cached
   * result immediately without network round-trips.
   */
  suspend fun checkOnce(): Boolean {
    if (key.isBlank() && gate == null) {
      checked = true
      working = false
      return false
    }
    if (checked) return working
    return checkLock.withLock {
      if (checked) return@withLock working
      val ok =
        withContext(Dispatchers.IO) {
          runCatching {
            val body =
              request("/v1/user/subscription", "GET", null) { conn ->
                val code = conn.responseCode
                if (code != 200) {
                  val why = conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(200)
                  android.util.Log.w(TAG, "subscription check answered $code: $why")
                  null
                } else conn.inputStream.bufferedReader().use { it.readText() }
              } ?: return@runCatching false
            val json = JSONObject(body)
            val used = json.optInt("character_count", 0)
            val limit = json.optInt("character_limit", 0)
            val remaining = limit - used
            val enough = limit > 0 && remaining >= MIN_CREDITS
            android.util.Log.i(TAG, "credits check once per start: remaining=$remaining ($used/$limit), working=$enough")
            enough
          }.onFailure { e ->
            android.util.Log.w(TAG, "subscription check failed: $e")
          }.getOrDefault(false)
        }
      working = ok
      checked = true
      ok
    }
  }

  /**
   * [text] in [voice] (an ElevenLabs voice id; the default when null). A line said before comes
   * back without spending credits. With [keep] (the station's fillers and hour IDs: fixed words),
   * the clip is kept for good in the app's own storage, and one bundled with the app
   * ([BUNDLED], recorded ahead with [recordStock]) is used first, so it never reaches the API.
   */
  suspend fun speak(text: String, voice: String? = null, keep: Boolean = false): File? =
    withContext(Dispatchers.IO) {
      val clean = com.sh1vvy.daylight.core.RadioPronunciation.spoken(text.trim())
      if (clean.isEmpty()) return@withContext null
      val voice = voice ?: this@ElevenLabsVoice.voice
      val out =
        if (keep) File(File(context.filesDir, BUNDLED).apply { mkdirs() }, keptName(voice, clean))
        else File(context.cacheDir, "voice-eleven-${(MODEL + voice + clean).hashCode()}.mp3")
      out.takeIf { it.length() > 0 }?.let { return@withContext it }
      if (keep && bundled(out)) return@withContext out
      if (!checkOnce()) return@withContext null
      runCatching {
          // Kept clips are short and heard often: 64 kbps is plenty for a voice and keeps them small.
          val format = if (keep) "mp3_44100_64" else "mp3_44100_128"
          // v3 Conversational: expressive, made for natural dialogue, at half the credits of v3.
          val body = JSONObject().put("text", clean).put("model_id", MODEL).toString().toByteArray()
          request("/v1/text-to-speech/$voice?output_format=$format", "POST", body) { connection ->
            val code = connection.responseCode
            if (code != 200) {
              val why = connection.errorStream?.bufferedReader()?.use { it.readText() }?.take(200)
              android.util.Log.w(TAG, "speech answered $code: $why")
              working = false
              return@request null
            }
            // Written whole, then moved into place: a kept clip is never half a file.
            val part = File(out.parentFile, out.name + ".part")
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            part.takeIf { it.length() > 0 && it.renameTo(out) }?.let { out }
          }
        }
        .onFailure {
          android.util.Log.w(TAG, "speech failed: $it")
          working = false
        }
        .getOrNull()
    }

  /**
   * One ElevenLabs request: straight to ElevenLabs with [key], else through Daylight's server
   * ([gate]), which adds Daylight's own key and counts this install's use.
   */
  private suspend fun <T> request(path: String, method: String, body: ByteArray?, read: (HttpURLConnection) -> T?): T? {
    if (key.isBlank()) {
      val via = gate ?: return null
      val gated =
        when {
          path.startsWith("/v1/user/subscription") -> "/v1/eleven/subscription"
          else -> "/v1/eleven/tts/" + path.removePrefix("/v1/text-to-speech/")
        }
      val gatedBody = body?.let { JSONObject().put("text", JSONObject(String(it)).optString("text")).toString().toByteArray() }
      return via.call(gated, method, gatedBody?.let { "application/json" }, gatedBody, read)
    }
    val connection =
      (URL("https://api.elevenlabs.io$path").openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 5_000
        readTimeout = 25_000
        setRequestProperty("xi-api-key", key)
        setRequestProperty("Accept", if (body == null) "application/json" else "audio/mpeg")
        if (body != null) {
          doOutput = true
          setRequestProperty("Content-Type", "application/json")
        }
      }
    try {
      body?.let { b -> connection.outputStream.use { it.write(b) } }
      return read(connection)
    } finally {
      connection.disconnect()
    }
  }

  /** A clip that ships with the app, copied out once so the voice player can read it as a file. */
  private fun bundled(out: File): Boolean =
    runCatching {
        context.assets.open("$BUNDLED/${out.name}").use { input -> out.outputStream().use { input.copyTo(it) } }
        out.length() > 0
      }
      .getOrDefault(false)

  /**
   * Debug builds: voices every line in [lines] (voice id to text) that isn't bundled yet, kept, so
   * they can be pulled into the app's assets and never spent again. Returns how many it made.
   */
  suspend fun recordStock(lines: List<Pair<String, String>>): Int {
    var made = 0
    for ((voice, line) in lines) {
      val clean = com.sh1vvy.daylight.core.RadioPronunciation.spoken(line.trim())
      val name = keptName(voice, clean)
      if (runCatching { context.assets.open("$BUNDLED/$name").close() }.isSuccess) continue
      val existed = File(File(context.filesDir, BUNDLED), name).length() > 0
      if (speak(line, voice, keep = true) != null && !existed) made++
    }
    return made
  }

  private fun keptName(voice: String, clean: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-1").digest((MODEL + "\n" + clean).toByteArray())
    return "$voice-" + digest.take(8).joinToString("") { "%02x".format(it) } + ".mp3"
  }

  private companion object {
    const val TAG = "ElevenLabsVoice"
    /** Half price (0.5 credit a character), the most natural of the cheap models. */
    const val MODEL = "eleven_v3_conversational"
    /**
     * Sarah, one of ElevenLabs' default voices: the free tier can't use library voices over the API
     * (Rachel answers 402 paid_plan_required). Any voice id the account may use can replace it.
     */
    const val DEFAULT_VOICE = "EXAVITQu4vr4xnSDxMaL"
    /** Minimum remaining characters required to consider ElevenLabs active for this session. */
    const val MIN_CREDITS = 250
    /** Where kept clips live, in the app's files and (recorded ahead) in its assets. */
    const val BUNDLED = "fm-voice"
  }
}
