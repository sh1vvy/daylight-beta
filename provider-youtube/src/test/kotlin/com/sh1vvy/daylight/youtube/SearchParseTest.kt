// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.SearchKind
import kotlin.test.*

class SearchParseTest {
  private fun song(id: String, type: String) =
    """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song $id"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}}]}}}],"overlay":{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}}}"""

  private fun collection(id: String, title: String) =
    """{"musicResponsiveListItemRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}}],"overlay":{"watchEndpoint":{"videoId":"playalbum01","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}}"""

  private val page =
    CatalogJson.parse(
      """{"contents":[
        {"musicCardShelfRenderer":{"title":{"runs":[{"text":"The Album","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREtop"}}}]},"subtitle":{"runs":[{"text":"Album"}]}}},
        ${collection("MPREtop", "The Album")},
        ${song("audioaudio1", "MUSIC_VIDEO_TYPE_ATV")},
        ${song("videovideo1", "MUSIC_VIDEO_TYPE_OMV")},
        ${collection("VLplaylist", "A Playlist")},
        ${collection("UCartist", "Artist")}
      ]}"""
    )

  @Test
  fun allLeadsWithTheTopResultAndStaysMusicOnly() {
    val all = CatalogJson.search(page, SearchKind.ALL)
    assertEquals("MPREtop", all.top?.id)
    assertEquals(listOf("audioaudio1"), all.songs.map { it.sourceId })
    // Album rows carry a play button but are collections; the top result is not repeated.
    assertEquals(listOf("VLplaylist", "UCartist"), all.cards.map { it.id })
  }

  @Test
  fun videosAppearOnlyUnderVideos() {
    val videos = CatalogJson.search(page, SearchKind.VIDEOS)
    assertEquals(listOf("videovideo1"), videos.songs.map { it.sourceId })
    assertNull(videos.top)
    assertTrue(videos.cards.isEmpty())
  }

  @Test
  fun collectionFiltersKeepTheirOwnKind() {
    assertEquals(listOf("VLplaylist"), CatalogJson.search(page, SearchKind.PLAYLISTS).cards.map { it.id })
    assertEquals(listOf("MPREtop"), CatalogJson.search(page, SearchKind.ALBUMS).cards.map { it.id })
  }
}
