// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.core.*
import kotlin.test.*

class HomeModuleTest {
  private fun song(id: String) =
    Track("youtube", id, "Song", "Artist", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO).let { CatalogCard(it.key, "Song", track = it, kind = "song") }

  private fun card(id: String, kind: String) = CatalogCard(id, "Card $id", browseId = id, kind = kind)

  private fun section(title: String, vararg cards: CatalogCard) = HomeSection(title, title, cards.toList())

  @Test
  fun shelvesGetTheirModuleFromWhatTheyHoldThenTheirTitle() {
    assertEquals(HomeModule.MOODS, moduleOf(section("Moods & moments", card("a", "category"))))
    assertEquals(HomeModule.ARTISTS, moduleOf(section("Recommended artists", card("UC1", "artist"))))
    assertEquals(HomeModule.NEW_RELEASES, moduleOf(section("New releases", card("MPRE1", "album"))))
    assertEquals(HomeModule.LISTEN_AGAIN, moduleOf(section("Listen again", card("VL1", "playlist"), song("x"))))
    assertEquals(HomeModule.FORGOTTEN, moduleOf(section("Forgotten favourites", song("y1"), song("y2"), song("y3"))))
    // A "forgotten favourites" shelf of playlists is not something to play as songs.
    assertEquals(HomeModule.COLLECTIONS, moduleOf(section("Forgotten favourites", card("VL9", "playlist"))))
    assertEquals(HomeModule.CHART, moduleOf(section("Trending songs for you", song("z"))))
    assertEquals(HomeModule.SONGS, moduleOf(section("From the community", song("s1"), song("s2"))))
    assertEquals(HomeModule.COLLECTIONS, moduleOf(section("Hindi Hits", card("VL2", "playlist"))))
  }

  @Test
  fun homeKeepsItsOwnOrderShowsEachThingOnceAndOnlyYourArtistsReleases() {
    fun card(id: String, title: String, subtitle: String = "", kind: String = "album") = CatalogCard(id, title, subtitle, kind = kind, browseId = id)
    val recent = card("r1", "SOS", "Album • SZA")
    val again = section("Listen again", card("r1", "SOS", "Album • SZA"), card("pl", "Gym", kind = "playlist"), song("q1"))
    val quick = HomeSection("quick-picks", "Quick picks", listOf(song("q1"), song("q2")))
    val spotlight = HomeSection("s", "'expectations' is here", listOf(card("e", "expectations", "Single • Olivia Rodrigo"), card("p1", "Main Pop Girlies", kind = "playlist")))
    val fresh = HomeSection("n", "New releases", listOf(card("pz", "Patient Zero", "Album • Taylor Swift"), card("x", "Stranger", "Single • Nobody You Play")))
    val chart = section("Trending", song("q1"), song("c2"), song("c3"))
    val plan = homePlan(listOf(again, quick, spotlight, fresh, chart), listOf(recent), setOf("taylorswift"))

    assertEquals(listOf("r1", "pl"), plan.jumpBackIn.map { it.id })
    assertEquals(listOf(song("q1").id, song("q2").id), plan.quick?.cards?.map { it.id })
    // The spotlight's own release leads; general releases stay only for artists you play.
    assertEquals(listOf("e", "pz"), plan.fromYourArtists?.cards?.map { it.id })
    // Too few picks would be left around the chart's songs, so the chart steps aside.
    assertNull(plan.chart)
    val many = HomeSection("quick-picks", "Quick picks", (1..10).map { song("m$it") } + song("c2"))
    val roomy = homePlan(listOf(many, chart), emptyList(), emptySet())
    assertEquals(3, roomy.chart?.cards?.size)
    assertFalse(roomy.quick!!.cards.any { it.id == song("c2").id })
  }
}
