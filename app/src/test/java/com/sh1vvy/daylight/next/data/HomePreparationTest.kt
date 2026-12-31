// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*
import kotlin.test.*

class HomePreparationTest {
  private fun song(id: String, artist: String = "Artist $id") =
    Track("youtube", id, "Song $id", artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO).let {
      CatalogCard(it.key, it.title, it.artist, track = it, kind = "song")
    }

  private fun album(id: String) = CatalogCard("MPRE$id", "Album $id", browseId = "MPRE$id", kind = "album")

  private fun shelf(title: String, vararg cards: CatalogCard) = HomeSection(title, title, cards.toList())

  @Test
  fun quickPicksAlternateOneFamiliarSongWithTwoFreshOnes() {
    val sections =
      listOf(
        shelf("Recents", song("r1"), song("r2"), song("r3")),
        shelf("Quick picks", song("q1"), song("q2"), song("r1"), song("q3")),
        shelf("Hindi Hits", song("h1"), song("h2")),
      )
    assertEquals(
      listOf("r1", "q1", "q2", "r2", "q3", "h1", "r3", "h2").map { song(it).id },
      quickPicks(sections).map { it.id },
    )
  }

  @Test
  fun aNewSeedDrawsDifferentPicksFromYourOwnListening() {
    val sections = listOf(shelf("Quick picks", *Array(30) { song("q$it") }))
    val listened = List(30) { song("l$it") }
    val first = quickPicks(sections, listened = listened, seed = 1L)
    val second = quickPicks(sections, listened = listened, seed = 2L)
    assertEquals(12, first.size)
    assertNotEquals(first.map { it.id }, second.map { it.id })
    // Still one song you know, then two suggestions.
    assertTrue(first.map { it.id }.chunked(3).all { it.first() in listened.map { l -> l.id } })
    assertEquals(first, quickPicks(sections, listened = listened, seed = 1L))
    // One artist's radio can't take over the shelf.
    val oneArtist = listOf(shelf("Quick picks", *Array(30) { song("w$it", "The Weeknd") }, *Array(10) { song("o$it") }))
    assertTrue(quickPicks(oneArtist, listened = listened, seed = 3L).count { it.track?.artist == "The Weeknd" } <= 2)
  }

  @Test
  fun quickPicksStopAtTwelve() {
    val sections = listOf(shelf("Recents", *Array(20) { song("r$it") }), shelf("Mix", *Array(20) { song("m$it") }))
    assertEquals(12, quickPicks(sections).size)
  }

  @Test
  fun recentsFeedQuickPicksAndTheirCollectionsComeBackAtTheEnd() {
    val page =
      prepareHome(
        listOf(
          shelf("Recents", song("r1"), album("a1")),
          shelf("Listen again", album("l1")),
          shelf("Speed dial", song("s1"), album("a2")),
          shelf("New releases", album("n1")),
        )
      )
    assertEquals(listOf(QUICK_PICKS, "Listen again", "New releases", BACK_IN_ROTATION), page.map { it.title })
    assertEquals(listOf("MPREa1", "MPREa2"), page.last().cards.map { it.id })
  }

  @Test
  fun aSongAppearsOnceOnThePageAndRepeatedShelvesAreDropped() {
    val page =
      prepareHome(
        listOf(
          shelf("Quick picks", song("a"), song("b")),
          // Quick picks also draw discoveries from here; what's left keeps its own shelf.
          shelf("More like this", song("a"), *Array(16) { song("c$it") }),
          shelf("Albums", album("x"), album("y")),
          shelf("Albums again", album("y"), album("x")),
        )
      )
    val quick = page.first { it.title == QUICK_PICKS }.cards.map { it.id }
    val more = page.first { it.title == "More like this" }.cards.map { it.id }
    assertTrue(quick.intersect(more.toSet()).isEmpty())
    assertEquals(1, page.count { it.title.startsWith("Albums") })
  }

  @Test
  fun withNothingToPickRecentsBecomeBackInRotation() {
    val page = prepareHome(listOf(shelf("Recents", album("a")), shelf("Charts", album("c"))))
    assertEquals(listOf(BACK_IN_ROTATION, "Charts"), page.map { it.title })
  }

  @Test
  fun shelvesAndPagesAreBounded() {
    val page = prepareHome(List(20) { i -> shelf("Shelf $i", *Array(20) { album("$i-$it") }) })
    assertEquals(12, page.size)
    assertTrue(page.all { it.cards.size <= 12 })
  }
}

class MusicGuardTest {
  private fun track(id: String, artist: String) =
    Track("youtube", id, "Song $id", artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private val region =
    RegionPool("US", listOf(CatalogCard("UCd", "Drake", browseId = "UCd", kind = "artist")), emptyList(), 0)

  @Test
  fun withoutARegionEverythingPasses() {
    assertTrue(MusicGuard.of(null, emptyList()).allows(track("a", "Arijit Singh")))
  }

  @Test
  fun aRegionAdmitsItsArtistsAndYoursButNotStrangers() {
    val guard = MusicGuard.of(region, listOf(track("x", "Prateek Kuhad")))
    assertTrue(guard.allows(track("a", "Drake, Future")))
    assertTrue(guard.allows(track("b", "Prateek Kuhad")))
    assertFalse(guard.allows(track("c", "Arijit Singh")))
  }

  @Test
  fun quickPicksUseTheSupplementBeforeGuardedFeedSongs() {
    val guard = MusicGuard.of(region, emptyList())
    fun card(t: Track) = CatalogCard(t.key, t.title, t.artist, track = t, kind = "song")
    val feed = listOf(HomeSection("q", "Quick picks", listOf(card(track("h1", "Arijit Singh")), card(track("d1", "Drake")))))
    val picks = quickPicks(feed, guard, listOf(card(track("s1", "Morgan Wallen"))))
    assertEquals(listOf("youtube:s1", "youtube:d1"), picks.map { it.id })
  }

  @Test
  fun creditsAreComparedWithoutAccentsCaseOrSpacing() {
    assertEquals(setOf("beyonce", "jayz"), artistNames("Beyoncé & JAY-Z"))
  }
}
