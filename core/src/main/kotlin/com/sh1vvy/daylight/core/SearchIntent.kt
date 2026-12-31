// Copyright (C) 2026 sh1vvy. Original Daylight search intent ranking.
package com.sh1vvy.daylight.core

/** A full artist-name query should open that artist, rather than an arbitrary top song. */
object SearchIntent {
  fun artist(query: String, candidates: List<CatalogCard>): CatalogCard? {
    val normalized = SearchMatcher.normalize(query)
    if (normalized.length < 3) return null
    return candidates
      .asSequence()
      .filter { it.kind == "artist" }
      .map { it to SearchMatcher.querySimilarity(normalized, it.title) }
      .filter { (_, score) -> score >= .80 }
      .maxByOrNull { it.second }
      ?.first
  }
}
