// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Is this candidate the same recording as the one we have? Strict on purpose: the same core
 * title, the same version (live, remix, sped up… must agree), and at least one shared artist.
 * Runtime then ranks: within 3 s is the same master, beyond 30 s is a different recording. When
 * switching an explicitly chosen music video to its official audio, runtime only ranks, because a
 * video carries its own intro and outro. A cover, remix or karaoke version never passes.
 */
object TrackMatch {
  const val SAME_MASTER_SECONDS = 3
  const val DIFFERENT_RECORDING_SECONDS = 30

  /** A title split into what identifies the song and the version markers that change it. */
  data class TitleParts(val core: String, val versions: Set<String>)

  private val versionWords =
    listOf(
      "live", "remix", "acoustic", "unplugged", "sped up", "slowed", "reverb", "instrumental",
      "karaoke", "cover", "extended", "radio edit", "demo", "mashup", "lofi", "lo-fi", "8d",
    )
  private val versionPattern =
    Regex("""\b(${versionWords.joinToString("|") { Regex.escape(it) }})\b""", RegexOption.IGNORE_CASE)

  // Packaging that says how a recording is presented, not which recording it is.
  private val packaging =
    Regex(
      """\s*[(\[]\s*(?:official\s+)?(?:music\s+|lyric(?:al)?\s+|audio\s+|full\s+)?(?:video|audio|visuali[sz]er|lyrics?)(?:\s+video)?\s*[)\]]""",
      RegexOption.IGNORE_CASE,
    )
  private val featuring = Regex("""\s*[(\[]?\s*(?:feat\.?|ft\.?|featuring|with)\s+[^)\]]*[)\]]?""", RegexOption.IGNORE_CASE)
  // "(From "WAR 2")" on Spotify is "(Movie: WAR 2)" on YouTube Music: where it's from, not which recording.
  private val decorations = Regex("""\s*[(\[](?:from|movie|film|prod\.?|remaster(?:ed)?|\d{4} remaster(?:ed)?)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
  // Spotify writes the same decorations after a dash: "Song - From the film", "Song - Remastered 2011".
  private val dashDecorations = Regex("""\s+-\s+(?:from\b.*|(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?(?:\s+version)?)$""", RegexOption.IGNORE_CASE)
  private val creditSplit = Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•| with )\s*""", RegexOption.IGNORE_CASE)

  private fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD)
      .replace(Regex("\\p{M}+"), "")
      .lowercase(Locale.ROOT)
      .replace('’', '\'')
      .replace(Regex("[^\\p{L}\\p{N}']+"), " ")
      .trim()

  /** The names in a credit line as written, main artist first. */
  fun credits(artist: String): List<String> =
    artist.split(creditSplit).map(String::trim).filter(String::isNotEmpty).distinct()

  fun artists(artist: String): Set<String> =
    artist.split(creditSplit).map { fold(it).replace(" ", "") }.filter(String::isNotEmpty).toSet()

  /** Music-video titles often read "Artist - Song (Official Video)"; keep only the song. */
  fun parse(title: String, artist: String): TitleParts {
    var t = title
    val dash = t.indexOf(" - ")
    if (dash > 0) {
      val left = artists(t.substring(0, dash))
      if (left.isNotEmpty() && left.any { it in artists(artist) }) t = t.substring(dash + 3)
    }
    val versions = versionPattern.findAll(t).map { it.value.lowercase(Locale.ROOT).replace("lo-fi", "lofi") }.toSet()
    t = t.replace(packaging, "").replace(featuring, "").replace(decorations, "").replace(dashDecorations, "")
    val core = fold(t.replace(versionPattern, "").replace(Regex("""[(\[]\s*[)\]]"""), ""))
    return TitleParts(core, versions)
  }

  /** How strongly the credits agree, or null when no artist is shared. */
  private fun artistScore(wanted: String, got: String): Int? {
    val a = artists(wanted)
    val b = artists(got)
    if (a.isEmpty() || b.isEmpty()) return null
    return when {
      a == b -> 25
      a.any { it in b } -> 10
      else -> null
    }
  }

  /**
   * The best candidate that is [target]'s recording, or null. [videoDrift] is for the explicit
   * video → audio switch: runtime ranks but never rejects.
   */
  fun best(target: Track, candidates: List<Track>, videoDrift: Boolean = false): Track? {
    val wanted = parse(target.title, target.artist)
    if (wanted.core.isEmpty()) return null
    return candidates
      .asSequence()
      .filter { it.key != target.key }
      .mapNotNull { candidate ->
        val got = parse(candidate.title, candidate.artist)
        if (got.core != wanted.core || got.versions != wanted.versions) return@mapNotNull null
        val artist = artistScore(target.artist, candidate.artist) ?: return@mapNotNull null
        val drift =
          if (target.durationMs > 0 && candidate.durationMs > 0)
            abs(target.durationMs - candidate.durationMs) / 1000
          else null
        val duration =
          when {
            drift == null -> 0
            videoDrift -> -drift.toInt().coerceAtMost(600)
            drift <= SAME_MASTER_SECONDS -> 40
            drift <= DIFFERENT_RECORDING_SECONDS -> 15
            else -> return@mapNotNull null
          }
        val album =
          if (!target.albumTitle.isNullOrBlank() && fold(target.albumTitle) == fold(candidate.albumTitle.orEmpty())) 35 else 0
        candidate to (100 + artist + duration + album)
      }
      .maxByOrNull { it.second }
      ?.first
  }

  /** Queries to try, most specific first. */
  fun queries(target: Track): List<String> {
    val parts = parse(target.title, target.artist)
    val lead = target.artist.split(creditSplit).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    return listOf("$lead ${parts.core}".trim(), parts.core).filter(String::isNotBlank).distinct()
  }
}
