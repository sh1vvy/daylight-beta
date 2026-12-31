// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Taken
import com.sh1vvy.daylight.core.suggestionKind

/**
 * The order of Home's suggestions, chosen by the language model from the real candidates. It sees
 * each one's reason, title and who's in it, the facts of their listening, and how often each kind
 * of suggestion has been played when shown, and answers with numbers only. Nothing it says is
 * shown; an answer that isn't a list of the given numbers is dropped and Home keeps its own order.
 */
internal object HomeOrder {
  const val SYSTEM =
    "You arrange the suggestions on the home screen of someone's music app, best first, for this moment. " +
      "Weigh what they actually play at this hour and lately, what they tend to skip, and which kinds of " +
      "suggestion they take. Lead with the one they are most likely to play now; put something fresh second " +
      "when it fits their taste. Answer with the suggestion numbers only, comma separated, every number once."

  /** The candidate's line for the model. */
  data class Candidate(val id: String, val reason: String, val title: String, val detail: String)

  fun prompt(moment: List<String>, listening: List<String>, candidates: List<Candidate>, taken: Map<String, Taken>): String =
    buildString {
      appendLine("The moment:")
      moment.forEach { appendLine("- $it") }
      if (listening.isNotEmpty()) {
        appendLine("Their listening:")
        listening.forEach { appendLine("- $it") }
      }
      val kinds = taken.filterValues { it.shown >= 3 }
      if (kinds.isNotEmpty()) {
        appendLine("How often each kind of suggestion was played when shown:")
        kinds.forEach { (kind, t) -> appendLine("- $kind: ${t.played.toInt()} of ${t.shown.toInt()}") }
      }
      appendLine("Suggestions:")
      candidates.forEachIndexed { i, c -> appendLine("${i + 1}. [${suggestionKind(c.id)}] ${c.reason}: ${c.title} (${c.detail})") }
    }

  /** The ids in the order given, or null if the answer isn't one. */
  fun parse(raw: String?, candidates: List<Candidate>): List<String>? {
    val numbers = Regex("""\d+""").findAll(raw ?: return null).map { it.value.toInt() }.toList()
    if (numbers.isEmpty() || numbers.any { it !in 1..candidates.size }) return null
    return numbers.distinct().map { candidates[it - 1].id }
  }
}
