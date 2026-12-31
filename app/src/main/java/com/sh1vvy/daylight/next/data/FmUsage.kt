// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * What Daylight FM's hosts used today on this phone: model calls for words, links voiced by each
 * voice and their characters, and links that aired or were voiced and never heard. Settings shows
 * it, so the cost of a talking radio is plain, and the studio budget reads it. Counts reset each day.
 */
class FmUsage(context: Context) {
  data class Day(
    val day: Long = 0,
    val wordCalls: Int = 0,
    val geminiLinks: Int = 0,
    val geminiChars: Int = 0,
    val elevenLinks: Int = 0,
    val elevenChars: Int = 0,
    val phononLinks: Int = 0,
    val aired: Int = 0,
    val wasted: Int = 0,
  )

  private val prefs = context.getSharedPreferences("fm-usage", Context.MODE_PRIVATE)
  private val mutable = MutableStateFlow(load())
  val today: StateFlow<Day> = mutable.asStateFlow()

  /** Links in the hosts' studio voices left today on Daylight; a listener's own key has no limit. */
  val studioLeft: Int
    get() = (STUDIO_LINKS_PER_DAY - current().geminiLinks).coerceAtLeast(0)

  /** Whether Daylight still pays for the hosts' words today ([wordCall] has already counted this one). */
  val wordsLeft: Boolean
    get() = current().wordCalls <= WORD_CALLS_PER_DAY

  fun wordCall() = edit { it.copy(wordCalls = it.wordCalls + 1) }

  fun voiced(engine: String, chars: Int) =
    edit {
      when (engine) {
        "gemini" -> it.copy(geminiLinks = it.geminiLinks + 1, geminiChars = it.geminiChars + chars)
        "eleven" -> it.copy(elevenLinks = it.elevenLinks + 1, elevenChars = it.elevenChars + chars)
        else -> it.copy(phononLinks = it.phononLinks + 1)
      }
    }

  fun aired(heard: Boolean) = edit { if (heard) it.copy(aired = it.aired + 1) else it.copy(wasted = it.wasted + 1) }

  private fun current(): Day = mutable.value.takeIf { it.day == epochDay() } ?: Day(epochDay())

  @Synchronized
  private fun edit(change: (Day) -> Day) {
    val next = change(current())
    mutable.value = next
    prefs.edit().putString(KEY, JSONObject()
      .put("day", next.day).put("wordCalls", next.wordCalls)
      .put("geminiLinks", next.geminiLinks).put("geminiChars", next.geminiChars)
      .put("elevenLinks", next.elevenLinks).put("elevenChars", next.elevenChars)
      .put("phononLinks", next.phononLinks).put("aired", next.aired).put("wasted", next.wasted)
      .toString()).apply()
  }

  private fun load(): Day =
    runCatching {
        val j = JSONObject(prefs.getString(KEY, null) ?: return Day(epochDay()))
        Day(j.getLong("day"), j.optInt("wordCalls"), j.optInt("geminiLinks"), j.optInt("geminiChars"), j.optInt("elevenLinks"), j.optInt("elevenChars"), j.optInt("phononLinks"), j.optInt("aired"), j.optInt("wasted"))
      }
      .getOrNull()
      ?.takeIf { it.day == epochDay() } ?: Day(epochDay())

  private fun epochDay() = java.time.LocalDate.now().toEpochDay()

  companion object {
    private const val KEY = "today"
    /** What a day on Daylight comes to, the same as the server allows (fm/src/limits.js). */
    val STUDIO_LINKS_PER_DAY = if (com.sh1vvy.daylight.next.BuildConfig.FAMILY_BUILD) 60 else 4
    val WORD_CALLS_PER_DAY = if (com.sh1vvy.daylight.next.BuildConfig.FAMILY_BUILD) 400 else 12
  }
}
