// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/**
 * One timed piece of a line: a word, or a syllable of one. [space] is true when a space follows
 * it, so syllables of the same word join without one.
 */
data class LyricWord(val text: String, val startMs: Long, val endMs: Long, val space: Boolean = true)

/**
 * A sung line. [words] is empty when the source only times whole lines. [background] holds
 * backing vocals sung over this line; [alternate] marks a second singer (drawn on the other side).
 */
data class LyricLine(
  val text: String,
  val startMs: Long,
  val endMs: Long,
  val words: List<LyricWord> = emptyList(),
  val background: LyricLine? = null,
  val alternate: Boolean = false,
)

enum class LyricsTiming {
  /** Word or syllable timing: the active line fills as it is sung. */
  WORD,
  /** Whole lines are timed. */
  LINE,
  /** Plain text only. */
  NONE,
}

data class Lyrics(
  val lines: List<LyricLine>,
  val timing: LyricsTiming,
  /** Who supplied them, for the credit line. */
  val source: String,
  val writers: List<String> = emptyList(),
)

data class LyricsQuery(
  val key: String,
  val sourceId: String,
  val title: String,
  val artist: String,
  val album: String?,
  val durationMs: Long,
)

/** A source either found lyrics, answered that it has none, or could not be reached. */
sealed interface LyricsLookup {
  data class Found(val lyrics: Lyrics) : LyricsLookup

  data object Missing : LyricsLookup

  data object Failed : LyricsLookup
}

interface LyricsSource {
  val name: String

  suspend fun find(query: LyricsQuery): LyricsLookup
}

/** Whether the lyric (or its backing vocal) has letters outside the Latin script. */
fun List<LyricLine>.needsRomanization(): Boolean = any { line ->
  line.text.hasNonLatinLetters() || line.background?.text?.hasNonLatinLetters() == true
}

private fun String.hasNonLatinLetters(): Boolean =
  codePoints().anyMatch { point ->
    Character.isLetter(point) && Character.UnicodeScript.of(point) != Character.UnicodeScript.LATIN
  }
