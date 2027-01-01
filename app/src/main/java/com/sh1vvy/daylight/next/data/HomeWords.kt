// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.next.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Words from a language model (Gemini), written from plain facts: what's asked for Home
 * ([HomeOrder]) and by the radio's hosts. Only those facts are sent: no account, no full history.
 * Home's line is checked before it's shown ([accept]): one short line, no emoji or exclamation
 * marks, every number one of the facts' numbers, every name one the facts give, and no comparison
 * the facts don't make. Anything else, no network or a slow answer, and Home keeps its own words.
 */
internal object HomeWords {
  /** The facts as the model sees them, one per line. */
  fun prompt(moment: List<String>, listening: List<String>): String =
    buildString {
      appendLine("The moment:")
      moment.forEach { appendLine("- $it") }
      if (listening.isNotEmpty()) {
        appendLine("Their listening:")
        listening.forEach { appendLine("- $it") }
      }
    }

  private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]")
  private val numbers = Regex("""\d+(?:[.,:]\d+)?""")
  private val word = Regex("""[\p{L}\p{N}'’.&$-]+""")
  // Words a line may capitalise mid-sentence that aren't names from the facts.
  private val ordinary =
    setOf(
      "I", "I'm", "I’m", "Daylight",
      "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday",
      "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
      "Morning", "Mornings", "Afternoon", "Afternoons", "Evening", "Evenings", "Night", "Nights", "Late", "Today", "Tonight",
    )
  // Comparisons that turn a fact into a claim; a line may only make one the facts already make.
  private val claims =
    listOf("than anyone", "than anything", "than any ", "than ever", "more than", "favourite", "favorite", "of all time", "always", "every time", "number one")

  /** The line, tidied, if it keeps every rule; null otherwise. */
  fun accept(raw: String?, facts: String, maxWords: Int = 34): String? {
    val line =
      raw?.trim()?.lines()?.filter(String::isNotBlank)?.joinToString(" ")?.trim()?.trim('"', '“', '”', '\'')?.trim() ?: return null
    if (line.length !in 12..210) return null
    if ('!' in line || '#' in line || emoji.containsMatchIn(line)) return null
    if (line.split(Regex("\\s+")).size > maxWords) return null
    val known = numbers.findAll(facts).map { it.value }.toSet()
    if (numbers.findAll(line).any { it.value !in known }) return null
    val lower = line.lowercase()
    val factsLower = facts.lowercase()
    if (claims.any { it in lower && it !in factsLower }) return null
    // Every capitalised word inside a sentence must be part of a name the facts give, so the line
    // can't bring in an artist or song that isn't there.
    val factWords = word.findAll(facts).map { it.value.trimEnd('.').lowercase() }.toSet()
    var sentenceStart = true
    for (token in line.split(Regex("\\s+"))) {
      // Trailing stops belong to the sentence and a possessive to the name ("Swift's." is "Swift").
      val w = word.find(token)?.value?.trimEnd('.')?.removeSuffix("'s")?.removeSuffix("’s")?.takeIf(String::isNotEmpty)
      if (w != null && w.first().isUpperCase() && !sentenceStart && w !in ordinary && w.lowercase() !in factWords) return null
      if (w != null) sentenceStart = false
      if (token in setOf("—", "–", "-") || token.trimEnd('"', '”', '’', ')').lastOrNull() in setOf('.', '?', '…', ':', ';')) sentenceStart = true
    }
    return if (line.last() in ".?…") line else "$line."
  }

  private val BUSY = setOf(404, 429, 500, 503)

  /** Daylight's way to Gemini when there's no key of the listener's own (the app carries none). */
  @Volatile var gate: Gate? = null

  /** Whether Daylight pays for one more request today; asked only when there's no key of the listener's own. */
  @Volatile var allowed: () -> Boolean = { true }

  /**
   * One request to [model]: straight to Google with the listener's own [key], else through
   * Daylight's server ([gate]). The answer's status and body; null when it couldn't be asked.
   */
  fun ask(key: String, model: String, body: String): Pair<Int, String?>? {
    if (key.isBlank()) {
      val via = gate ?: return null
      return kotlinx.coroutines.runBlocking {
        via.call("/v1/gemini/$model:generateContent", "POST", "application/json", body.toByteArray()) { c ->
          c.responseCode.let { code -> code to (if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else null) }
        }
      }
    }
    val connection =
      (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 5_000
        readTimeout = 20_000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("x-goog-api-key", key)
      }
    try {
      connection.outputStream.use { it.write(body.toByteArray()) }
      val code = connection.responseCode
      return code to (if (code == 200) connection.inputStream.bufferedReader().use { it.readText() } else null)
    } finally {
      connection.disconnect()
    }
  }
  private val FALLBACK_MODELS = listOf("gemini-3.6-flash", "gemini-3.5-flash", "gemini-3.1-flash-lite")
  private val restingUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
  /**
   * Home's request: on the listener's own [key] as any other, else Daylight's server, which gives
   * each phone one for every part of the day and picks the model itself. Null on failure.
   */
  suspend fun home(key: String, model: String, prompt: String, system: String): String? =
    if (key.isNotBlank()) writeGemini(key, model, prompt, system, maxTokens = 200, json = true)
    else
      withContext(Dispatchers.IO) {
        runCatching {
            gate?.call("/v1/home", "POST", "application/json", request(prompt, system, maxTokens = 200, json = true).toByteArray()) { c ->
              if (c.responseCode == 200) words(c.inputStream.bufferedReader().use { it.readText() })
              else null.also { android.util.Log.w("HomeWords", "Home's words answered ${c.responseCode}") }
            }
          }
          .onFailure { android.util.Log.w("HomeWords", "Home's words failed: $it") }
          .getOrNull()
      }

  private fun request(prompt: String, system: String, maxTokens: Int, json: Boolean): String =
    JSONObject()
      .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
      .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
      .put(
        "generationConfig",
        JSONObject()
          .put("temperature", 0.9)
          .put("maxOutputTokens", maxTokens)
          // One sentence needs no reasoning, and thinking triples the wait.
          .put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
          .apply { if (json) put("responseMimeType", "application/json") },
      )
      .toString()

  /** The words in Gemini's answer, its thoughts left out; null when there are none. */
  private fun words(answer: String?): String? {
    val parts = JSONObject(answer.orEmpty()).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return null
    return (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.takeIf { p -> !p.optBoolean("thought") }?.optString("text") }.joinToString("").trim().ifEmpty { null }
  }

  /** The line from Gemini, rotating across the flash models when one is resting; null on failure. */
  suspend fun write(key: String, model: String, prompt: String, system: String, maxTokens: Int = 260, json: Boolean = false): String? =
    writeGemini(key, model, prompt, system, maxTokens, json)

  /** Asks Gemini for the line; rotates across free-tier flash models when one hits quota; null on failure. */
  suspend fun writeGemini(key: String, model: String, prompt: String, system: String, maxTokens: Int = 260, json: Boolean = false): String? =
    withContext(Dispatchers.IO) {
      if (key.isBlank() && (gate == null || !allowed())) return@withContext null
      runCatching {
          val body = request(prompt, system, maxTokens, json)
          val now = System.currentTimeMillis()
          val all = (listOf(model) + FALLBACK_MODELS).filter(String::isNotBlank).distinct()
          val candidates = all.filter { (restingUntil[it] ?: 0L) <= now }.ifEmpty { all }
          for (candidate in candidates) {
            val (code, text) = ask(key, candidate, body) ?: return@runCatching null
            if (code != 200) {
              android.util.Log.w("HomeWords", "Gemini ($candidate) answered $code")
              if (code == 429 || code == 404) {
                restingUntil[candidate] = System.currentTimeMillis() + 10 * 60_000L
              }
              if (code in BUSY) continue else return@runCatching null
            } else {
              words(text)?.let { return@runCatching it }
            }
          }
          null
        }
        .onFailure { android.util.Log.w("HomeWords", "Gemini failed: $it") }
        .getOrNull()
    }
}
