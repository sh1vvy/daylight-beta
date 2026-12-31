// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.core.*
import kotlin.test.*

class LatestReleaseTest {
  private fun release(id: String, subtitle: String) = CatalogCard(id, "Title $id", subtitle, "art", browseId = id, kind = "album")

  private fun page(albums: List<CatalogCard>, singles: List<CatalogCard>) =
    listOf(
      HomeSection("0:Albums", "Albums", albums),
      HomeSection("1:Singles & EPs", "Singles & EPs", singles),
      HomeSection("2:Featured on", "Featured on", listOf(CatalogCard("VLx", "Presenting", "Playlist • YouTube Music • 2026", kind = "playlist"))),
    )

  @Test
  fun theNewestYearWinsAndASingleTakesATie() {
    val latest = latestRelease(page(listOf(release("a1", "2026"), release("a2", "2025")), listOf(release("s1", "Single • 2026"))), 2026)
    assertEquals("s1", latest?.card?.id)
    assertEquals("Single", latest?.kind)
    assertEquals(2026, latest?.year)
  }

  @Test
  fun anAlbumNewerThanEverySingleLeads() {
    val latest = latestRelease(page(listOf(release("a1", "2023"), release("a2", "2025")), listOf(release("e1", "EP • 2024"))), 2026)
    assertEquals("a2", latest?.card?.id)
    assertEquals("Album", latest?.kind)
  }

  @Test
  fun lastYearCountsAndAnythingOlderIsSkipped() {
    assertEquals("EP", latestRelease(page(emptyList(), listOf(release("e1", "EP • 2025"))), 2026)?.kind)
    assertNull(latestRelease(page(listOf(release("a1", "2024")), listOf(release("s1", "Single • 2023"))), 2026))
  }

  @Test
  fun noYearOrNoReleaseShelvesMeansNoTile() {
    assertNull(latestRelease(page(listOf(release("a1", "Album")), emptyList()), 2026))
    assertNull(latestRelease(listOf(HomeSection("0:Fans might also like", "Fans might also like", emptyList())), 2026))
  }
}
