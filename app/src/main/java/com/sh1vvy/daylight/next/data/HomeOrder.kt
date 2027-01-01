// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Taken
import com.sh1vvy.daylight.core.suggestionKind
import org.json.JSONObject

/**
 * Home, arranged by the language model once for each part of the day: the order of its suggestions,
 * chosen from the real candidates, and the sentence about what's first. It sees each candidate's
 * reason, title and who's in it, the facts of their listening, and how often each kind of
 * suggestion has been played when shown. The order is numbers only; the sentence is checked against
 * the facts ([HomeWords.accept]). Whatever fails is dropped and Home keeps its own.
 *
 * The sentence never mentions the weather or the time: Home says those itself, live, before it.
 */
internal object HomeOrder {
  const val SYSTEM =
    "You arrange the home screen of someone's music app for this part of their day and write one sentence for it. " +
      "Answer with JSON only: {\"order\": [numbers], \"line\": \"sentence\"}. " +
      "order: the suggestion numbers, best first, every number once. Weigh what they actually play at this hour " +
      "and lately, what they tend to skip, and which kinds of suggestion they take. Lead with the one they are " +
      "most likely to play now; put something fresh second when it fits their taste. If a suggestion is marked " +
      "FIRST, it leads. " +
      "line: one short plain sentence, 5 to 10 words and under 55 characters, speaking to them as \"you\", about " +
      "the first suggestion, from a fact that names its artist or song. One of these shapes: \"You've played NAME " +
      "N times this week.\" \"You usually play NAME in the PART OF DAY.\" \"You've had NAME on repeat this week.\" " +
      "\"NAME is new to you this week.\" \"There's something new from NAME.\" Use the name once. Say \"usually\", never \"every\", for when they play it, and \"this week\" with a count. Everyday words " +
      "and contractions (\"You've\"), the way a friend would say it out loud. Don't announce or offer the music (no " +
      "\"is ready\", \"here is\", \"queued up\", \"time for\") and don't explain with \"because\" or \"since\". " +
      "The screen already shows the day, the time and the weather just before your sentence, so mention none of them. " +
      "Use only the facts given, with names exactly as written and numbers in digits. Call the artist by name, " +
      "never he, she or they. Never say they always play something or that it is their favourite, never mention " +
      "what they skip, and never describe how the music sounds. " +
      "No emoji, exclamation marks, hashtags, dashes, quotation marks, greeting or name for them."

  /** The longest the sentence may be: about as long as Home's own, so the suggestion below keeps its room. */
  private const val LINE_WORDS = 12
  private const val LINE_CHARS = 60

  /** The candidate's line for the model. */
  data class Candidate(val id: String, val reason: String, val title: String, val detail: String)

  /** A song's title as you'd say it: "Enchanted (Taylor's Version)" is "Enchanted". */
  fun spoken(text: String): String = text.replace(BRACKETED, "").trim()

  private val BRACKETED = Regex("""(?<=\S)\s*[(\[][^()\[\]"]*[)\]](?=["\s]|$)""")

  /** What came back and held up: the order (ids, best first) and the sentence about [lead], each null if it didn't. */
  data class Arranged(val ids: List<String>?, val line: String?, val lead: String?)

  /** The suggestion Home always leads with (the artist you play at this hour), when there is one. */
  private fun pinned(candidates: List<Candidate>) = candidates.firstOrNull { suggestionKind(it.id) == "habit" }

  fun prompt(moment: List<String>, listening: List<String>, skips: List<String>, candidates: List<Candidate>, taken: Map<String, Taken>): String =
    buildString {
      val (named, general) = listening.partition(::naming)
      append(HomeWords.prompt(moment, named))
      if (general.isNotEmpty()) {
        appendLine("For the order only, never for the line:")
        general.forEach { appendLine("- $it") }
      }
      if (skips.isNotEmpty()) appendLine("For the order only, artists they often skip: ${skips.joinToString(", ")}")
      val kinds = taken.filterValues { it.shown >= 3 }
      if (kinds.isNotEmpty()) {
        appendLine("For the order only, how often each kind of suggestion was played when shown:")
        kinds.forEach { (kind, t) -> appendLine("- $kind: ${t.played.toInt()} of ${t.shown.toInt()}") }
      }
      val first = pinned(candidates)
      appendLine("Suggestions:")
      candidates.forEachIndexed { i, c -> appendLine("${i + 1}. ${if (c == first) "FIRST " else ""}[${suggestionKind(c.id)}] ${c.reason}: ${c.title} (${c.detail})") }
    }

  /** The answer, each half checked on its own: [listening] is what the sentence may draw on. */
  fun parse(raw: String?, listening: List<String>, candidates: List<Candidate>): Arranged {
    val answer = runCatching { JSONObject(raw.orEmpty().trim().removePrefix("```json").removeSuffix("```").trim()) }.getOrNull() ?: return Arranged(null, null, null)
    val numbers = answer.optJSONArray("order")?.let { a -> List(a.length()) { a.optInt(it, -1) } }.orEmpty()
    val ids = numbers.takeIf { n -> n.isNotEmpty() && n.all { it in 1..candidates.size } }?.distinct()?.map { candidates[it - 1].id }
    // The sentence is about what leads, so it may name that and what the listening facts name, no more.
    val first = pinned(candidates) ?: ids?.first()?.let { id -> candidates.first { it.id == id } }
    val about = listening.filter(::naming) + listOfNotNull(first?.let { "${it.reason}: ${it.title} (${it.detail})" })
    val facts = about.joinToString("\n")
    val line = first?.let { HomeWords.accept(answer.optString("line"), facts, LINE_WORDS) }?.takeUnless { it.length > LINE_CHARS || aboutNow(it, facts) || miscounts(it, about) || repeats(it) }?.replaceFirstChar(Char::uppercaseChar)
    return Arranged(ids, line, first?.id.takeIf { line != null })
  }

  // Home says the weather and the day itself, and a sentence kept for hours would get them wrong; and
  // "every afternoon" is more than the log shows. "Purple Rain" is fine.
  private fun aboutNow(line: String, facts: String) = ABOUT_NOW.findAll(line).any { !facts.contains(it.value.removeSuffix("s"), ignoreCase = true) }

  /** A fact about an artist or a song by name, which the sentence may use; the rest are only about the week. */
  private fun naming(fact: String) = NAMING.any(fact::startsWith)

  private val NAMING = listOf("Most played artist", "Also played a lot", "On repeat", "What they usually play")

  // Every count, in digits or written out, belongs to what the sentence names: one fact has to give
  // them both. (Seen: the week's 6 songs, said of one artist.) Larger counts written out are refused.
  private fun miscounts(line: String, about: List<String>): Boolean {
    val words = WORD.findAll(line).map { it.value.lowercase() }.toList()
    if (words.any { w -> w in LARGE && about.none { it.contains(w, ignoreCase = true) } }) return true
    val names = WORD.findAll(line).drop(1).map { it.value }.filter { it.length > 2 && it.first().isUpperCase() }.toSet() + listOfNotNull(words.firstOrNull()?.takeIf { it !in OPENERS })
    val counts = NUMBER.findAll(line).map { it.value }.toList() + words.mapNotNull { w -> COUNTS.indexOf(w).takeIf { it >= 0 && about.none { f -> f.contains(w, ignoreCase = true) } }?.let { "${it + 2}" } }
    return counts.any { n -> about.none { fact -> NUMBER.findAll(fact).any { it.value == n } && names.any { fact.contains(it, ignoreCase = true) } } }
  }

  private val NUMBER = Regex("""\d+""")
  private val OPENERS = setOf("you", "there")

  // "Taylor Swift is ready for you since you played Taylor Swift…"
  private fun repeats(line: String) = WORD.findAll(line).map { it.value }.filter { it.length > 3 && it.first().isUpperCase() }.toList().let { it.size != it.distinct().size }

  private val WORD = Regex("""\p{L}+""")
  private val COUNTS = listOf("two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
  private val LARGE = setOf("thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "dozen", "dozens", "twice")

  private val ABOUT_NOW = Regex("""°|\b(weather|rain\w*|sunny|sunshine|cloud\w*|storm\w*|snow\w*|fog\w*|drizzle|every|today|tonight|yesterday|tomorrow|mornings?|afternoons?|evenings?|nights?|(mon|tues|wednes|thurs|fri|satur|sun)days?)\b""", RegexOption.IGNORE_CASE)
}
