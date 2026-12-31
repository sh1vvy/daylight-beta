// Copyright (C) 2026 sh1vvy. Original Daylight artist presentation contract.
package com.sh1vvy.daylight.core

/** Public artist metadata; never contains account credentials or audio stream URLs. */
data class ArtistProfile(
  val id: String,
  val name: String,
  val artwork: String? = null,
  val tracks: List<Track> = emptyList(),
  val sections: List<HomeSection> = emptyList(),
  val visuals: ArtistVisuals? = null,
) {
  /** How much of the page came through: a cut-down response has far less than a full one. */
  val richness: Int
    get() = tracks.size + sections.sumOf { it.cards.size }
}

/** Optional, remotely streamed promotional artwork, with a still for offline/error fallback. */
data class ArtistVisuals(
  val stillUrl: String,
  val videoUrl: String? = null,
  val wordmarkUrl: String? = null,
  val wordmarkAspect: Float = 1f,
  val sourceUrl: String,
  val background: Int? = null,
  /** Apple's text colours chosen for [background]: titles, and quieter secondary text. */
  val ink: Int? = null,
  val muted: Int? = null,
)

interface ArtistCatalog {
  suspend fun searchArtists(query: String): List<CatalogCard>

  suspend fun profile(id: String, name: String): ArtistProfile

  suspend fun visuals(name: String): ArtistVisuals?
}
