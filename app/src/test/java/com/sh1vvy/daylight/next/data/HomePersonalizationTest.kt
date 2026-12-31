// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import org.junit.Test

class HomePersonalizationTest {
  private fun audio(id: String) =
    Track(
      "youtube",
      id,
      "Song $id",
      "Artist",
      "https://music.invalid/$id",
      provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
    )

  private fun feed(vararg tracks: Track) =
    HomeFeed(
      listOf(
        HomeSection(
          "music",
          "For you",
          tracks.map {
            CatalogCard(
              it.key,
              it.title,
              "Stale uploader",
              "https://video.invalid/thumbnail",
              it,
              kind = "song",
            )
          },
        )
      )
    )

  @Test
  fun unverifiedVideosNeverBecomePicksOrHistoryAndInputRecordsRemainIntact() {
    val video = Track("youtube", "video", "Nothing can break the bond between a dog", "Uploader")
    val song = audio("studio")
    val likes = listOf(video, song)
    val state =
      homeListeningSnapshot(
        true,
        likes,
        listOf(video),
        listOf(video),
        feed(video, song),
        feed(video),
      )
    assertEquals(listOf(song), state.likes)
    assertTrue(state.history.isEmpty())
    assertTrue(state.recommendations.isEmpty())
    assertEquals(listOf(song), state.picks)
    assertEquals(listOf(video, song), likes)
    assertEquals(song.artwork, state.home.sections.single().cards.single().artwork)
    assertEquals(song.artist, state.home.sections.single().cards.single().subtitle)
  }

  @Test
  fun guestAndGoogleLibrariesDoNotPromoteAPublicFeedAsPersonalRecommendations() {
    val local = audio("liked")
    val generic = audio("chart")
    val radio = audio("radio")
    val state =
      homeListeningSnapshot(
        false,
        listOf(local),
        emptyList(),
        listOf(radio),
        feed(generic),
        feed(generic),
      )
    assertEquals(HomeSource.LOCAL, state.source)
    // The public feed is shown (as the canary did) but never counted as personal.
    assertEquals(listOf(local, radio), state.picks)
    assertEquals(generic, state.discover.sections.single().cards.single().track)
    assertFalse(state.picks.contains(generic))
  }

  @Test
  fun newListenersGetAnHonestMusicDiscoveryFallbackAndReturningListenersKeepRecentFirst() {
    val chart = audio("new")
    val empty =
      homeListeningSnapshot(false, emptyList(), emptyList(), emptyList(), feed(chart), feed(chart))
    assertEquals(HomeSource.DISCOVERY, empty.source)
    assertEquals(listOf(chart), empty.picks)
    val recent = audio("recent")
    val liked = audio("liked")
    val returning =
      homeListeningSnapshot(
        false,
        listOf(liked),
        listOf(recent),
        emptyList(),
        feed(chart),
        feed(chart),
      )
    assertEquals(HomeSource.LOCAL, returning.source)
    assertEquals(listOf(recent, liked), returning.picks)
  }

  @Test
  fun authenticatedMusicFeedKeepsTailoredAlbumsMixesAndSafeTracks() {
    val song = audio("tailored")
    val album = CatalogCard("MPRE1", "Personal album", kind = "album")
    val video = CatalogCard("video", "Video", kind = "video")
    val podcast = CatalogCard("podcast", "Podcast", kind = "podcast")
    val music =
      feed(song).let {
        it.copy(
          sections =
            it.sections.map { section ->
              section.copy(cards = section.cards + listOf(album, video, podcast))
            }
        )
      }
    val state =
      homeListeningSnapshot(true, emptyList(), emptyList(), emptyList(), music, HomeFeed())
    assertEquals(HomeSource.PERSONALIZED, state.source)
    assertEquals(listOf("song", "album"), state.home.sections.single().cards.map(CatalogCard::kind))
    assertEquals(listOf(song), state.picks)
  }
}
