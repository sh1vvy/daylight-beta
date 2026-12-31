// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.text.Normalizer
import java.util.Locale

/** Bounded Unicode-aware ranking. The caller runs it away from the UI dispatcher. */
object SearchMatcher {
  data class Ranked(val tracks: List<Track>, val bestMatch: Track? = null)

  private val words = Regex("[\\p{L}\\p{N}\\p{M}]+")
  private val variants = setOf("karaoke", "cover", "instrumental", "remix", "live")

  fun normalize(value: String): String {
    var latin = false
    val result = StringBuilder()
    Normalizer.normalize(value.take(256).lowercase(Locale.ROOT), Normalizer.Form.NFD)
      .codePoints()
      .forEach { cp ->
        val type = Character.getType(cp)
        val mark =
          type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
        if (!mark) latin = Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
        if (!mark || !latin) result.appendCodePoint(cp)
      }
    return words.findAll(Normalizer.normalize(result, Normalizer.Form.NFC)).joinToString(" ") {
      it.value
    }
  }

  private fun tokens(value: String) = value.split(' ').filter(String::isNotBlank).take(24)

  fun querySimilarity(first: String, second: String): Double {
    val a = normalize(first).replace(" ", "")
    val b = normalize(second).replace(" ", "")
    if (a == b) return 1.0
    if (a.isEmpty() || b.isEmpty() || a.length > 80 || b.length > 80) return 0.0
    return 1.0 - distance(a, b).toDouble() / maxOf(a.length, b.length)
  }

  fun rank(
    query: String,
    tracks: List<Track>,
    preferred: Set<String> = emptySet(),
    localOnly: Boolean = false,
  ): Ranked {
    val normalized = normalize(query)
    if (normalized.isBlank()) return Ranked(emptyList())
    val terms = tokens(normalized).take(12)
    val memo = HashMap<Pair<String, String>, Double>()
    fun similarity(a: String, b: String): Double =
      memo.getOrPut(a to b) {
        when {
          a == b -> 1.0
          b.startsWith(a) && a.length >= 2 -> .88 + .12 * a.length / b.length
          minOf(a.length, b.length) < 4 ||
            maxOf(a.length, b.length) > 48 ||
            kotlin.math.abs(a.length - b.length) > 2 -> 0.0
          else -> {
            val edits = distance(a, b)
            if (edits > if (maxOf(a.length, b.length) >= 8) 2 else 1) 0.0
            else 1.0 - edits.toDouble() / maxOf(a.length, b.length)
          }
        }
      }
    data class Hit(val track: Track, val score: Double, val order: Int)
    val hits =
      tracks
        .distinctBy(Track::key)
        .take(4_000)
        .mapIndexed { index, track ->
          val title = normalize(track.title)
          val artist = normalize(track.artist)
          val available = (tokens(title) + tokens(artist)).distinct()
          val scores = terms.map { term -> available.maxOfOrNull { similarity(term, it) } ?: 0.0 }
          val coverage = scores.count { it >= .7 }.toDouble() / terms.size
          val average = scores.average()
          val compact = normalized.replace(" ", "")
          var score =
            when {
              normalized == title -> 1.0
              compact == title.replace(" ", "") || compact == artist.replace(" ", "") -> .99
              else -> average * (.55 + .45 * coverage)
            }
          if (variants.any { it in tokens(title) && it !in terms }) score -= .14
          if (track.key in preferred && score >= .7) score += .015
          Hit(track, score, index)
        }
        .filter { !localOnly || it.score >= .70 }
        .sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.order })
    val best = hits.firstOrNull()?.takeIf { normalized.length >= 3 && it.score >= .76 }?.track
    return Ranked(hits.map { it.track }.take(50), best)
  }

  /** Optimal string alignment includes adjacent transpositions: swfit → swift is one edit. */
  private fun distance(a: String, b: String): Int {
    var previousPrevious = IntArray(b.length + 1)
    var previous = IntArray(b.length + 1) { it }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
      current[0] = i
      for (j in 1..b.length) {
        current[j] =
          minOf(
            previous[j] + 1,
            current[j - 1] + 1,
            previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1,
          )
        if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1])
          current[j] = minOf(current[j], previousPrevious[j - 2] + 1)
      }
      val reuse = previousPrevious
      previousPrevious = previous
      previous = current
      current = reuse
    }
    return previous[b.length]
  }
}
