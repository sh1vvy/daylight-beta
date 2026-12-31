// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Asks a key's own service whether it's good, without spending anything on it. */
internal object KeyCheck {
  enum class Answer { WORKS, REFUSED, UNKNOWN }

  suspend fun gemini(key: String) = ask("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1", "x-goog-api-key", key)

  suspend fun eleven(key: String) = ask("https://api.elevenlabs.io/v1/user/subscription", "xi-api-key", key)

  private suspend fun ask(url: String, header: String, key: String): Answer =
    withContext(Dispatchers.IO) {
      runCatching {
          val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty(header, key)
          }
          try {
            val code = connection.responseCode
            answer(code, if (code >= 400) connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty() else "")
          } finally {
            connection.disconnect()
          }
        }
        .getOrDefault(Answer.UNKNOWN)
    }

  /** ElevenLabs keys can be limited to speech alone: those can't read the account but do work. */
  internal fun answer(code: Int, body: String): Answer =
    when {
      code in 200..299 || "missing_permissions" in body -> Answer.WORKS
      code == 400 || code == 401 || code == 403 -> Answer.REFUSED
      else -> Answer.UNKNOWN
    }
}
