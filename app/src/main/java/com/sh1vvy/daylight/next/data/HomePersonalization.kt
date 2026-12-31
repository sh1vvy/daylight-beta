// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*

/** Describes why music appears here; a public chart is never an account recommendation. */
enum class HomeSource {
  PERSONALIZED,
  LOCAL,
  DISCOVERY,
}

internal data class HomeListeningSnapshot(
  val source: HomeSource,
  val home: HomeFeed,
  val discover: HomeFeed,
  val likes: List<Track>,
  val history: List<Track>,
  val recommendations: List<Track>,
  val picks: List<Track>,
)

/** Old metadata is kept on disk, but cannot silently become a listening recommendation. */
internal fun catalogAudio(tracks: List<Track>): List<Track> =
  tracks.filter(Track::isCatalogAudio).distinctBy(Track::key)

/** Songs and music videos: what collections and likes keep. */
internal fun playableMusic(tracks: List<Track>): List<Track> =
  tracks.filter(Track::isPlayableMusic).distinctBy(Track::key)

internal fun catalogMusicFeed(feed: HomeFeed): HomeFeed =
  HomeFeed(
    feed.sections
      .mapNotNull { section ->
        val cards =
          section.cards
            .mapNotNull { card ->
              val track = card.track
              when {
                track != null && track.isCatalogAudio ->
                  card.copy(
                    title = track.title,
                    subtitle = track.artist,
                    artwork = track.artwork,
                    kind = "song",
                  )
                track != null -> null
                card.kind in setOf("album", "artist", "playlist", "category") -> card
                else -> null
              }
            }
            .distinctBy(CatalogCard::id)
        if (cards.isEmpty()) null else section.copy(cards = cards)
      }
      .distinctBy(HomeSection::id)
  )

/** Build the whole visible listening snapshot before publishing; scrolling does no work. */
internal fun homeListeningSnapshot(
  personalized: Boolean,
  likes: List<Track>,
  history: List<Track>,
  recommendations: List<Track>,
  home: HomeFeed,
  discover: HomeFeed,
): HomeListeningSnapshot {
  // Likes keep their music videos for the Liked page; picks and mixes use the songs.
  val safeLikes = playableMusic(likes)
  val safeHistory = catalogAudio(history)
  val safeRecommendations = catalogAudio(recommendations)
  val safeDiscover = catalogMusicFeed(discover)
  // Signed out, YouTube's Home is still a real music feed and is shown (as the canary did),
  // but it is never labelled or mixed as personal recommendations.
  val safeHome = catalogMusicFeed(home)
  val personalHome = if (personalized) safeHome else HomeFeed()
  val source =
    when {
      personalHome.sections.isNotEmpty() -> HomeSource.PERSONALIZED
      safeLikes.isNotEmpty() || safeHistory.isNotEmpty() || safeRecommendations.isNotEmpty() ->
        HomeSource.LOCAL
      else -> HomeSource.DISCOVERY
    }
  val suggestions =
    when (source) {
      HomeSource.PERSONALIZED ->
        HomeFeed(
          listOf(
            HomeSection("your-radio", "Similar to your music", safeRecommendations.map(::songCard))
          ) + personalHome.sections
        )
      HomeSource.LOCAL ->
        HomeFeed(
          listOf(
            HomeSection("your-radio", "Similar to your music", safeRecommendations.map(::songCard))
          )
        )
      HomeSource.DISCOVERY -> safeDiscover
    }
  return HomeListeningSnapshot(
    source,
    safeHome,
    safeDiscover,
    safeLikes,
    safeHistory,
    safeRecommendations,
    listeningPicks(catalogAudio(safeLikes), safeHistory, suggestions),
  )
}

private fun songCard(track: Track) =
  CatalogCard(track.key, track.title, track.artist, track.artwork, track = track, kind = "song")
