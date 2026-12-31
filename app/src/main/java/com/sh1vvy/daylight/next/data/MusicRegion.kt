// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.MUSIC_REGIONS
import com.sh1vvy.daylight.core.Track
import java.text.Normalizer
import java.util.Locale

/** A chosen country's current music: its most played artists and a few of their top songs. */
data class RegionPool(
  val code: String,
  val artists: List<CatalogCard>,
  val songs: List<Track>,
  val checkedAt: Long,
)

/** The country's name in English ("United States"), or null for an unknown code. */
fun regionName(code: String?): String? =
  code?.takeIf { it in MUSIC_REGIONS }?.let { Locale("", it).getDisplayCountry(Locale.ENGLISH) }

private val creditSplit = Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•| with )\s*""", RegexOption.IGNORE_CASE)

private val marks = Regex("\\p{M}+")
private val nonWord = Regex("[^\\p{L}\\p{N}]+")

// Thousands of songs share a few hundred credits, so each credit is worked out once.
private val namesByCredit = android.util.LruCache<String, Set<String>>(4096)

/** Credited artists as comparable names: accents, case and spacing removed. */
internal fun artistNames(artist: String): Set<String> =
  namesByCredit.get(artist)
    ?: artist
      .split(creditSplit)
      .map { Normalizer.normalize(it, Normalizer.Form.NFKD).replace(marks, "").lowercase(Locale.ROOT).replace(nonWord, "") }
      .filter { it.isNotEmpty() }
      .toSet()
      .also { namesByCredit.put(artist, it) }

/**
 * Keeps recommendations to the music you chose. With a region set, a recommended song gets in only
 * when one of its artists is someone you already play or like, or is among the region's most played
 * artists. Songs you start yourself (a playlist, an album, a radio) are never checked. With no
 * region ("Automatic") everything passes, as before.
 */
class MusicGuard(private val known: Set<String>, val active: Boolean) {
  fun allows(track: Track): Boolean = !active || artistNames(track.artist).any { it in known }

  fun allows(card: CatalogCard): Boolean = card.track?.let(::allows) ?: true

  companion object {
    val Open = MusicGuard(emptySet(), active = false)

    fun of(region: RegionPool?, familiar: List<Track>): MusicGuard =
      if (region == null) Open
      else
        MusicGuard(
          familiar.flatMapTo(HashSet()) { artistNames(it.artist) } +
            region.artists.flatMap { artistNames(it.title) } +
            region.songs.flatMap { artistNames(it.artist) },
          active = true,
        )
  }
}

/** The guard for this listener: everything they play or like, plus their region's artists. */
fun ExperienceState.musicGuard(): MusicGuard =
  MusicGuard.of(regionPool?.takeIf { it.code == region }, likes + history + recentSongs(home.sections).mapNotNull { it.track })

/** The region's songs as cards, for Quick picks and My Mix. Empty without a region. */
fun ExperienceState.regionSongs(): List<Track> =
  regionPool?.takeIf { it.code == region }?.songs.orEmpty()
