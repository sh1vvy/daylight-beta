// Copyright (C) 2026 sh1vvy. Original Daylight music catalog validation.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class MusicClassificationTest {
  private fun row(id: String, type: String?, title: String = "A recording"): String =
    """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"$title"}]},"longBylineText":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}},{"text":" • "},{"text":"The album","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREalbum"}}}]},"thumbnail":{"thumbnails":[{"url":"https://example.invalid/album.jpg","width":600,"height":600}]},"lengthText":{"runs":[{"text":"3:20"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{${type?.let { "\"musicVideoType\":\"$it\"" }.orEmpty()}}}}}}}"""

  @Test
  fun songsAndMusicVideosSurviveButShortsPodcastsAndUntypedRowsDoNot() {
    val rows =
      listOf(
        row("audioaudio1", "MUSIC_VIDEO_TYPE_ATV"),
        row("musicvideo1", "MUSIC_VIDEO_TYPE_OMV", "Official music video"),
        row("usercover01", "MUSIC_VIDEO_TYPE_UGC", "Acoustic cover"),
        row("shortshort1", "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC", "Short with music"),
        row("podcastepi1", "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"),
        row("unknown0001", null, "Official album audio"),
      )
    val result = CatalogJson.tracks(CatalogJson.parse("""{"contents":[${rows.joinToString()}]}"""))
    assertEquals(listOf("audioaudio1", "musicvideo1", "usercover01"), result.map(Track::sourceId))
    // Music videos are kept, marked as videos: they play their own audio (the canary's model).
    assertEquals(listOf(true, false, false), result.map(Track::isCatalogAudio))
    assertTrue(result.drop(1).all(Track::isMusicVideo))
    val song = result.first()
    assertTrue(song.isCatalogAudio)
    assertEquals("The album", song.albumTitle)
    assertEquals("MPREalbum", song.albumId)
    assertEquals("https://example.invalid/album.jpg", song.artwork)
    assertEquals(200_000, song.durationMs)
  }

  @Test
  fun unknownRowCannotBorrowAnAudioTypeFromItsMenuOrAnotherIdentity() {
    val unknown = CatalogJson.parse(row("unknown0001", null))
    val actual = unknown.getObject("playlistPanelVideoRenderer")
    actual["menu"] =
      CatalogJson.parse(
        """{"watchEndpoint":{"videoId":"audioaudio1","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}"""
      )
    assertTrue(CatalogJson.tracks(unknown).isEmpty())
    assertTrue(CatalogJson.audioMappings(unknown).isEmpty())
  }

  @Test
  fun explicitMusicCounterpartReplacesVideoIdentityAndMetadataTogether() {
    val video = row("musicvideo1", "MUSIC_VIDEO_TYPE_OMV", "Artist - A recording (Official video)")
    val audio = row("audioaudio1", "MUSIC_VIDEO_TYPE_ATV", "A recording")
    val wrapped =
      CatalogJson.parse(
        """{"queueDatas":[{"content":{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":$video,"counterpart":[{"counterpartRenderer":$audio}]}}}]}"""
      )
    val mapped = CatalogJson.audioMappings(wrapped)
    val song = assertNotNull(mapped["musicvideo1"])
    assertEquals("audioaudio1", song.sourceId)
    assertEquals("A recording", song.title)
    assertEquals("Artist", song.artist)
    assertEquals("https://example.invalid/album.jpg", song.artwork)
    assertEquals(listOf("musicvideo1"), CatalogJson.itemIds(wrapped))
    // A matching title alone never substitutes another recording.
    val unrelated = CatalogJson.parse("""{"contents":[$video,$audio]}""")
    assertNull(CatalogJson.audioMappings(unrelated)["musicvideo1"])
  }

  @Test
  fun legacyCacheDoesNotInventCatalogProofAndNewMetadataRoundTrips() {
    val old =
      CatalogJson.decodeTracks(
          """{"tracks":[{"provider":"youtube","source":"unknown0001","title":"A song","artist":"Artist","duration":0}]}"""
        )
        .single()
    assertFalse(old.isCatalogAudio)
    val song =
      CatalogJson.tracks(CatalogJson.parse(row("audioaudio1", "MUSIC_VIDEO_TYPE_ATV"))).single()
    assertEquals(listOf(song), CatalogJson.decodeTracks(CatalogJson.encodeTracks(listOf(song))))
  }

  @Test
  fun transportRefusesUnverifiedVideoEvenIfItHasAMusicLookingTitle() =
    runBlocking<Unit> {
      assertFailsWith<java.io.IOException> {
        YouTubeProvider().resolve(Track("youtube", "jNQXAC9IVRw", "Official album audio", "Artist"))
      }
    }

  @Test
  fun liveMusicCatalogRejectsRegularVideoAndMusicVideoButReturnsAlbumAudio() =
    runBlocking<Unit> {
      assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
      val catalog = YouTubeCatalog()
      val ids = listOf("jNQXAC9IVRw", "e-ORhEE9VVg", "dC9QIUKviJU")
      val mapped = catalog.canonicalMusicMappings(ids, null)
      assertNull(mapped["jNQXAC9IVRw"], "A regular short video was treated as music")
      // Guest responses do not promise a rendition relationship. Omit the MV if none is issued.
      mapped["e-ORhEE9VVg"]?.let { assertNotEquals("e-ORhEE9VVg", it.sourceId) }
      val song = assertNotNull(mapped["dC9QIUKviJU"])
      assertTrue(song.isCatalogAudio)
      assertEquals("Blank Space", song.title)
      assertTrue(song.artist.contains("Taylor Swift"))
      assertTrue(song.albumId?.startsWith("MPRE") == true)
      assertTrue(song.albumTitle?.contains("1989") == true)
      assertNotNull(song.artwork)
      val search = YouTubeProvider().search("Taylor Swift Blank Space")
      assertTrue(search.isNotEmpty())
      assertTrue(search.all(Track::isCatalogAudio))
      assertFalse(search.any { it.sourceId == "e-ORhEE9VVg" })
      println(
        "Music evidence: regular video rejected; music video retained only with an explicit audio counterpart; album song ${song.sourceId} / ${song.albumTitle}; ${search.size} proofed search songs"
      )
    }

  @Test
  fun albumRowsTakeTheirArtistTitleAndCoverFromThePageHeader() {
    val row =
      """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"albumtrack1"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Track one"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:05"}]}}}],"overlay":{"watchEndpoint":{"videoId":"albumtrack1","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}}"""
    val header =
      """{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"The record"}]},"straplineTextOne":{"runs":[{"text":"Ranjan Echo"}]},"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.invalid/cover.jpg","width":544,"height":544}]}}}}}"""
    val page = CatalogJson.parse("""{"header":$header,"contents":[$row]}""")
    val song = CatalogJson.tracks(page).single()
    assertEquals("Ranjan Echo", song.artist)
    assertEquals("The record", song.albumTitle)
    assertEquals("https://example.invalid/cover.jpg", song.artwork)
    // Without a header there is still no artist to credit, so the row is not a song.
    assertTrue(CatalogJson.tracks(CatalogJson.parse("""{"contents":[$row]}""")).isEmpty())
  }
}
