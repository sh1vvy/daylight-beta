// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test

class ArtistCatalogTest {
  private val track =
    """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"abcdefghijk"},"navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"A song"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"An artist"}]}}}]}}"""

  @Test
  fun artistProfileReadsSongShelfWithoutMixingInVideoOrMenuIds() {
    val data =
      CatalogJson.parse(
        """{"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"An artist"}]},"thumbnail":{"thumbnails":[{"url":"https://example.invalid/hero.jpg","width":1000}]}}},"contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Top songs"}]},"contents":[$track]}},{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Videos"}]}}},"contents":[$track]}},{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Albums"}]}}},"contents":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"An album"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREalbum"}}}}]}}],"menu":{"watchEndpoint":{"videoId":"fakefakefak"}}}"""
      )
    val profile = ArtistJson.profile("UCartist", "Fallback", data)
    assertEquals("An artist", profile.name)
    assertEquals("https://example.invalid/hero.jpg", profile.artwork)
    assertEquals(listOf("youtube:abcdefghijk"), profile.tracks.map(Track::key))
    assertEquals(listOf("Albums"), profile.sections.map(HomeSection::title))
    assertFailsWith<IOException> {
      ArtistJson.profile("UCartist", "Fallback", CatalogJson.parse("{}"))
    }
  }

  @Test
  fun artistCacheRetainsOptionalVisualMetadataAndNoVisualCase() {
    val profile =
      ArtistProfile(
        "UCartist",
        "An artist",
        tracks = listOf(Track("youtube", "abcdefghijk", "A song", "An artist")),
      )
    assertEquals(profile, ArtistJson.decode(ArtistJson.encode(profile)))
    val visual =
      ArtistVisuals(
        "https://is1-ssl.mzstatic.com/photo.jpg",
        "https://mvod.itunes.apple.com/clip.m3u8",
        "https://is1-ssl.mzstatic.com/title.png",
        3.6f,
        "https://music.apple.com/us/artist/1",
        0xff112233.toInt(),
      )
    assertEquals(
      profile.copy(visuals = visual),
      ArtistJson.decode(ArtistJson.encode(profile.copy(visuals = visual))),
    )
  }

  @Test
  fun appleVisualsRequireTheMatchedArtistAndUsePreviewWhenMotionExists() {
    val html =
      """<script id="serialized-server-data" type="application/json">[{"header":{"id":"123","artistLogo":{"dictionary":{"url":"https://is1-ssl.mzstatic.com/title/{w}x{h}{c}.{f}","width":1000,"height":250}},"artwork":{"dictionary":{"url":"https://is1-ssl.mzstatic.com/photo/{w}x{h}{c}.{f}","width":1000,"height":1000}},"videoArtwork":{"dictionary":{"motionArtistSquare1x1":{"previewFrame":{"url":"https://is1-ssl.mzstatic.com/preview/{w}x{h}{c}.{f}","width":1000,"height":1000,"bgColor":"102030"},"video":"https://mvod.itunes.apple.com/clip.m3u8"}}}}}]</script>"""
    val visual = AppleArtistVisuals.parse(html, "123", "https://music.apple.com/us/artist/123")!!
    assertTrue(visual.stillUrl.contains("preview/1000x1000bb.jpg"))
    assertEquals(4f, visual.wordmarkAspect)
    assertEquals(0xff102030.toInt(), visual.background)
    assertEquals("https://mvod.itunes.apple.com/clip.m3u8", visual.videoUrl)
    assertNull(AppleArtistVisuals.parse(html, "124", "https://music.apple.com/us/artist/124"))
    val untrusted =
      html.replace("https://mvod.itunes.apple.com/clip.m3u8", "http://untrusted.invalid/clip.m3u8")
    assertNull(
      AppleArtistVisuals.parse(untrusted, "123", "https://music.apple.com/us/artist/123")!!.videoUrl
    )
    assertEquals("beyonce", AppleArtistVisuals.normalized("Beyoncé"))
    assertNotEquals(AppleArtistVisuals.normalized("किशोर"), AppleArtistVisuals.normalized("कुशोर"))
  }

  @Test
  fun liveArtistSearchProfileAndMotionManifest() = runBlocking {
    assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val source = YouTubeArtistCatalog()
    val artists = source.searchArtists("Billie Eilish")
    val billie = artists.first { it.title.equals("Billie Eilish", ignoreCase = true) }
    val profile = source.profile(billie.id, billie.title)
    assertEquals("Billie Eilish", profile.name)
    assertTrue(profile.tracks.isNotEmpty())
    assertTrue(profile.sections.any { it.cards.any { card -> card.kind == "album" } })
    val visuals = source.visuals(profile.name)
    assertNotNull(visuals)
    val video = assertNotNull(visuals.videoUrl)
    OkHttpClient().newCall(Request.Builder().url(video).build()).execute().use {
      assertTrue(it.isSuccessful)
      assertTrue(it.body!!.string().startsWith("#EXTM3U"))
    }
    println(
      "Public artist: ${profile.tracks.size} songs, ${profile.sections.size} shelves; Apple motion HLS verified"
    )
  }
}
