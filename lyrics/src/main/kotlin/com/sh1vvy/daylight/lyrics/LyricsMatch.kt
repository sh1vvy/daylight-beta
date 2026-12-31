// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.lyrics

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Deciding whether another catalogue's song is the one playing. */
object LyricsMatch {
  /** A different master (live, remix, sped up) is rarely within this of the original. */
  const val DURATION_TOLERANCE_MS = 3_000L

  private val decorations =
    Regex(
      """\s*[(\[](?:from|feat\.?|ft\.?|featuring|with|remaster(?:ed)?|\d{4} remaster(?:ed)?|original motion picture soundtrack)\b[^)\]]*[)\]]""",
      RegexOption.IGNORE_CASE,
    )
  private val dashSuffix =
    Regex("""\s+-\s+(?:remaster(?:ed)?|\d{4} remaster(?:ed)?|from .+|radio edit|single version)$""", RegexOption.IGNORE_CASE)
  private val versions =
    Regex("""\b(live|remix|acoustic|sped up|slowed|reverb|instrumental|karaoke|mixed|demo|piano)\b""", RegexOption.IGNORE_CASE)

  fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD)
      .replace(Regex("\\p{M}+"), "")
      .lowercase(Locale.ROOT)
      .replace('’', '\'')
      .replace(Regex("[^\\p{L}\\p{N}']+"), " ")
      .trim()

  /** Title without soundtrack/feature/remaster decorations that catalogues add differently. */
  fun coreTitle(title: String): String = fold(title.replace(decorations, "").replace(dashSuffix, ""))

  /** The title as written, minus decorations: for querying services (some match case-sensitively). */
  fun queryTitle(title: String): String =
    title.replace(decorations, "").replace(dashSuffix, "").trim().ifBlank { title }

  /** The first credited artist, for querying services that match on one name. */
  fun primaryArtist(artist: String): String =
    artist.split(Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•)\s*""", RegexOption.IGNORE_CASE))
      .firstOrNull { it.isNotBlank() }?.trim() ?: artist

  private fun artistNames(artist: String): Set<String> =
    artist.split(Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•)\s*""", RegexOption.IGNORE_CASE))
      .map(::fold).filter(String::isNotEmpty).toSet()

  /** Some credited artist is shared (catalogues list composers and features differently). */
  fun sameArtist(a: String, b: String): Boolean {
    val left = artistNames(a)
    val right = artistNames(b)
    return left.any { it in right } || fold(a).replace(" ", "") == fold(b).replace(" ", "")
  }

  /** A version word one title has and the other doesn't means a different recording. */
  private fun versionOf(title: String) = versions.findAll(title).map { it.value.lowercase(Locale.ROOT) }.toSet()

  fun sameSong(
    playingTitle: String,
    playingArtist: String,
    playingMs: Long,
    title: String,
    artist: String,
    durationMs: Long?,
  ): Boolean {
    if (coreTitle(playingTitle) != coreTitle(title)) return false
    if (versionOf(playingTitle) != versionOf(title)) return false
    if (!sameArtist(playingArtist, artist)) return false
    if (playingMs > 0 && durationMs != null && durationMs > 0)
      return abs(playingMs - durationMs) <= DURATION_TOLERANCE_MS
    return true
  }
}
