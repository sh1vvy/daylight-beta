// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Daylight FM's hosts in Gemini's speech voices: a show's host reads their link in their own
 * voice ([voice], one of Gemini's prebuilt ones) and manner ([delivery]). Cheap enough to be the
 * studio voice for everyday links; a line said before comes back from the cache. Null when the key
 * is missing or the call fails, and the caller falls back to the next voice.
 */
internal class GeminiSpeech(private val context: Context) {
  suspend fun speak(text: String, key: String, voice: String, delivery: String, keep: Boolean = false): File? =
    withContext(Dispatchers.IO) {
      val clean = com.sh1vvy.daylight.core.RadioPronunciation.spoken(text.trim())
      if (clean.isEmpty()) return@withContext null
      val dir = if (keep) File(context.filesDir, "voice-keep").apply { mkdirs() } else context.cacheDir
      val out = File(dir, "voice-gemini-v2-${(MODEL + voice + delivery + clean).hashCode()}.wav")
      out.takeIf { it.length() > 0 }?.let { return@withContext it }
      runCatching {
          val body =
            JSONObject()
              .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", script(delivery, clean))))))
              .put(
                "generationConfig",
                JSONObject()
                  .put("responseModalities", JSONArray().put("AUDIO"))
                  .put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))),
              )
          val payload = body.toString()
          val first = com.sh1vvy.daylight.next.data.HomeWords.ask(key, MODEL, payload)
          val (code, answer) =
            if (first != null && (first.first == 200 || first.first == 429 && key.isBlank())) first
            else com.sh1vvy.daylight.next.data.HomeWords.ask(key, FALLBACK_MODEL, payload) ?: first ?: return@runCatching null
          if (code != 200) {
            android.util.Log.w(TAG, "speech answered $code")
            return@runCatching null
          }
          val reply = JSONObject(answer.orEmpty())
          val data = reply.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optJSONObject("inlineData") ?: return@runCatching null
          val bytes = android.util.Base64.decode(data.optString("data"), android.util.Base64.DEFAULT)
          val mime = data.optString("mimeType")
          val part = File(out.parentFile, out.name + ".part")
          part.writeBytes(if ("wav" in mime) bytes else wav(bytes, Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24_000))
          part.takeIf { it.length() > 44 && it.renameTo(out) }?.let { out }
        }
        .onFailure { android.util.Log.w(TAG, "speech failed: $it") }
        .getOrNull()
    }

  /**
   * The words with how to read them kept apart: given as "Style: words", the model reads the style
   * out loud too. Under director's notes and a transcript it speaks only the transcript.
   */
  private fun script(delivery: String, words: String) = "### DIRECTOR'S NOTES\nStyle: $delivery.\n\n### TRANSCRIPT\n$words"

  /** Raw 16-bit mono PCM wrapped as a WAV file. */
  private fun wav(pcm: ByteArray, rate: Int): ByteArray {
    val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
    header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    header.put("data".toByteArray()).putInt(pcm.size)
    return header.array() + pcm
  }

  companion object {
    private const val TAG = "GeminiSpeech"
    /** The fastest of Gemini's speech models (4–5 s for a link), natural enough for a host. */
    const val MODEL = "gemini-3.8-flash-lite-tts"
    private const val FALLBACK_MODEL = "gemini-2.5-flash-preview-tts"
  }
}
