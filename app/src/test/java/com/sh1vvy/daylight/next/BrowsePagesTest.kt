// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.arrangePlaylists
import kotlin.test.*

class BrowsePagesTest {
  private fun card(id: String, title: String = id, subtitle: String = "", kind: String = "playlist") = CatalogCard(id, title, subtitle, browseId = id, kind = kind)

  @Test
  fun aCollectionSaysWhatItIsAndItsYear() {
    assertEquals("ALBUM · 2020", collectionLabel(card("MPRE1", subtitle = "Album • The Weeknd • 2020", kind = "album")))
    assertEquals("SINGLE · 2024", collectionLabel(card("MPRE2", subtitle = "Single • Olivia Rodrigo • 2024", kind = "album")))
    assertEquals("PLAYLIST", collectionLabel(card("VL1", subtitle = "Playlist • YouTube Music")))
  }

  @Test
  fun libraryStartsInYouTubesOrder() {
    val incoming = listOf(card("a"), card("b"), card("c"))
    assertEquals(listOf("a", "b", "c"), arrangePlaylists(null, incoming).map { it.id })
  }

  @Test
  fun libraryKeepsItsOrderAndOnlyNewOrGrownPlaylistsRise() {
    val saved = listOf(card("a", subtitle = "sh1vvy • 3 tracks"), card("b", subtitle = "sh1vvy • 5 tracks"), card("c", subtitle = "sh1vvy • 1 track"))
    // YouTube reorders on its own (here: c first); that alone moves nothing.
    val reordered = listOf(saved[2], saved[0], saved[1])
    assertEquals(listOf("a", "b", "c"), arrangePlaylists(saved, reordered).map { it.id })
    // b gained a song and n is new: both rise, the rest keep their places; d (removed) is gone.
    val incoming = listOf(card("n", subtitle = "sh1vvy • 0 tracks"), card("c", subtitle = "sh1vvy • 1 track"), card("b", subtitle = "sh1vvy • 6 tracks"), card("a", subtitle = "sh1vvy • 3 tracks"))
    assertEquals(listOf("n", "b", "a", "c"), arrangePlaylists(saved, incoming).map { it.id })
    // Losing a song doesn't raise it.
    val shrunk = listOf(card("a", subtitle = "sh1vvy • 2 tracks"), card("b", subtitle = "sh1vvy • 5 tracks"), card("c", subtitle = "sh1vvy • 1 track"))
    assertEquals(listOf("a", "b", "c"), arrangePlaylists(saved, shrunk).map { it.id })
  }

  @Test
  fun discoverSortsTheExploreFeedByWhatEachShelfHolds() {
    val moods = HomeSection("m", "Moods & moments", listOf(card("chill", kind = "category")))
    val genres = HomeSection("g", "Genres", listOf(card("pop", kind = "category")))
    val news = HomeSection("n", "New albums & singles", listOf(card("MPRE9", kind = "album")))
    val videos = HomeSection("v", "New music videos", listOf(card("vid", kind = "song")))
    val content = discoverContent(listOf(moods, genres, news, videos))
    assertEquals(listOf("chill"), content.moods.map { it.id })
    assertEquals(listOf("pop"), content.genres.map { it.id })
    assertEquals(listOf("MPRE9"), content.releases.map { it.id })
    // Everything to browse is one chip; daylight.fm's is there from the start, never arriving late.
    assertEquals(listOf(DiscoverView.BROWSE), content.views)
    assertEquals(listOf(DiscoverView.FOR_YOU, DiscoverView.RADIO, DiscoverView.BROWSE), content.copy(forYou = true, stations = true).views)
    assertEquals(listOf("chill", "pop"), content.moodsAndGenres.map { it.id })
  }
}
