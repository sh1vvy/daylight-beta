// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals

class CollectionExtrasTest {
  private fun run(text: String, id: String? = null) =
    """{"text":"$text"${id?.let { ",\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"$it\"}}" } ?: ""}}"""

  private fun row(title: String, vararg artists: Pair<String, String>) =
    """{"musicResponsiveListItemRenderer":{"flexColumns":[
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${run(title)}]}}},
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[${artists.joinToString(",") { run(it.second, it.first) }}]}}}]}}"""

  @Test
  fun readsTheAlbumsArtistItsShelvesAndWhoIsCredited() {
    val json =
      """{"contents":{"header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[${run("After Hours")}]},
        "straplineTextOne":{"runs":[${run("The Weeknd", "UCweeknd")}]}}},
      "list":[${row("Alone Again", "UCweeknd" to "The Weeknd")},${row("Save Your Tears", "UCweeknd" to "The Weeknd", "UCariana" to "Ariana Grande")}],
      "shelf":{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[${run("Releases for you")}]}}},
        "contents":[{"musicTwoRowItemRenderer":{"thumbnailOverlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}}}},"title":{"runs":[${run("Born To Die", "MPREborn")}]},"subtitle":{"runs":[${run("Album • Lana Del Rey")}]},
          "navigationEndpoint":{"browseEndpoint":{"browseId":"MPREborn","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ALBUM"}}}}}}]}}}}"""
    val extras = CatalogJson.collectionExtras(JsonParser.`object`().from(json) as JsonObject)
    assertEquals("UCweeknd", extras.artist?.browseId)
    assertEquals("The Weeknd", extras.artist?.title)
    assertEquals(listOf("Releases for you"), extras.shelves.map { it.title })
    // A record tile with a play shortcut is still the record.
    assertEquals("album", extras.shelves.single().cards.single().kind)
    assertEquals(listOf("The Weeknd" to 2, "Ariana Grande" to 1), extras.credits.map { it.first.title to it.second })
  }
}
