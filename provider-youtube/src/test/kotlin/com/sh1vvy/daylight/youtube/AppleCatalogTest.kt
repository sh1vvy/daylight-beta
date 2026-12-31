// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import kotlin.test.*

class AppleCatalogTest {
  private fun song(id: Int, title: String, artist: String, album: String, seconds: Int, released: String) =
    """{"wrapperType":"track","kind":"song","trackId":$id,"trackName":"$title","artistName":"$artist","collectionId":${id + 1000},"collectionName":"$album","trackTimeMillis":${seconds * 1000},"releaseDate":"$released","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg"}"""

  @Test
  fun theOriginalLeadsCoversAndUnaskedVersionsDrop() {
    val body =
      """{"results":[
        ${song(1, "Blinding Lights", "CHVRT H!TS", "VIRAL HITS VOL1", 202, "2020-05-01T07:00:00Z")},
        ${song(2, "Blinding Lights (Remix)", "The Weeknd & ROSALÍA", "Blinding Lights (Remix) - Single", 216, "2021-01-01T07:00:00Z")},
        ${song(3, "Blinding Lights", "The Weeknd", "After Hours", 200, "2019-11-29T07:00:00Z")},
        ${song(4, "Blinding Lights (Tabata)", "Tabata Songs", "Blinding Lights (Tabata) - Single", 241, "2021-03-01T07:00:00Z")},
        ${song(5, "Blinding Lights", "The Weeknd", "The Highlights", 200, "2021-02-05T07:00:00Z")},
        ${song(6, "Save Your Tears", "The Weeknd", "After Hours", 215, "2020-03-20T07:00:00Z")}
      ]}"""
    val songs = AppleCatalog.parse("blinding lights", body).songs
    // The cover waits behind the other songs.
    assertEquals(listOf("Blinding Lights" to "The Weeknd", "Save Your Tears" to "The Weeknd", "Blinding Lights" to "CHVRT H!TS"), songs.map { it.title to it.artist })
    assertEquals("After Hours", songs.first().albumTitle)
    assertEquals("https://is1-ssl.mzstatic.com/image/thumb/a/1200x1200bb.jpg", songs.first().artwork)
  }

  @Test
  fun aVersionTheQueryAsksForStays() {
    val body = """{"results":[${song(2, "Kesariya (Lofi Flip)", "VIBIE, Arijit Singh & Pritam", "Kesariya (Lofi Flip) - Single", 240, "2022-09-01T07:00:00Z")}]}"""
    assertEquals(1, AppleCatalog.parse("kesariya lofi", body).songs.size)
    assertEquals(0, AppleCatalog.parse("kesariya", body).songs.size)
  }

  @Test
  fun anArtistTheQueryNamesLeadsAndAlbumsLoseTheirPackaging() {
    val body =
      """{"results":[
        {"wrapperType":"artist","artistId":159260351,"artistName":"Taylor Swift","primaryGenreName":"Pop"},
        {"wrapperType":"collection","collectionId":9,"collectionName":"Lover - Single","artistName":"Taylor Swift","releaseDate":"2019-08-16T07:00:00Z","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/b/100x100bb.jpg"}
      ]}"""
    val result = AppleCatalog.parse("taylor swift", body)
    assertEquals("Taylor Swift", result.top?.title)
    val album = result.cards.single { it.kind == "album" }
    assertEquals("Lover", album.title)
    assertEquals("Single · Taylor Swift · 2019", album.subtitle)
  }
}
