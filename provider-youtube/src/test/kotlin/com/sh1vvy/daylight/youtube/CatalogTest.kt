// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class CatalogTest {
  private val song =
    """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"abcdefghijk"},"navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"One song"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"An Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}}]}}}],"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://example.invalid/small","width":60},{"url":"https://example.invalid/large","width":544}]}}},"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:41"}]}}}]}}"""

  @Test
  fun playbackReportUsesOnlyYouTubesOwnTrackingUrl() {
    fun answer(url: String) = CatalogJson.parse("""{"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"$url"}}}""")
    assertEquals(
      "https://s.youtube.com/api/stats/playback?cl=1&docid=abc",
      YouTubeCatalog.playbackUrl(answer("https://s.youtube.com/api/stats/playback?cl=1&docid=abc")),
    )
    assertNull(YouTubeCatalog.playbackUrl(answer("http://s.youtube.com/api/stats/playback")))
    assertNull(YouTubeCatalog.playbackUrl(answer("https://evil.example/api/stats/playback")))
    assertNull(YouTubeCatalog.playbackUrl(answer("https://notyoutube.com/x")))
    assertNull(YouTubeCatalog.playbackUrl(CatalogJson.parse("{}")))
    val nonce = YouTubeCatalog.playbackNonce()
    assertTrue(nonce.matches(Regex("[A-Za-z0-9_-]{16}")))
  }

  @Test
  fun libraryUsesOnlyItemRenderersAndGroupsArtistIdentity() {
    val root =
      CatalogJson.parse(
        """{"contents":[$song,$song],"menu":{"watchEndpoint":{"videoId":"fakefakefak"}}}"""
      )
    val library = CatalogJson.liked(root)
    assertEquals(2, CatalogJson.playlistTracks(root).size)
    assertEquals(1, library.tracks.size)
    assertEquals("One song", library.tracks.single().title)
    assertEquals("An Artist", library.tracks.single().artist)
    assertEquals(221_000, library.tracks.single().durationMs)
    assertEquals("https://example.invalid/large", library.tracks.single().artwork)
    assertEquals(listOf("youtube:abcdefghijk"), library.artists.single().trackKeys)
    assertEquals("UCartist", library.artists.single().id)
  }

  @Test
  fun homeIncludesActualSongsAndExcludesPodcastCards() {
    val root =
      CatalogJson.parse(
        """{"musicCarouselShelfRenderer":{"header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"For you"}]}}},"contents":[$song,{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"An episode"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VLpodcast","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"}}}}}}]}}"""
      )
    val home = CatalogJson.home(root)
    assertEquals("For you", home.sections.single().title)
    assertEquals(1, home.sections.single().cards.size)
    assertNotNull(home.sections.single().cards.single().track)
    assertEquals(home, CatalogJson.decodeHome(CatalogJson.encodeHome(home)))
    val liked = CatalogJson.liked(root)
    assertEquals(liked, CatalogJson.decodeLiked(CatalogJson.encodeLiked(liked)))
  }

  @Test
  fun albumTileWithAPlayShortcutIsTheAlbum() {
    val album =
      CatalogJson.parse(
        """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Currents"}]},"subtitle":{"runs":[{"text":"Album"},{"text":" • "},{"text":"Tame Impala"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_currents"}},"thumbnailOverlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk","playlistId":"OLAK5uy_x","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}}}}}}}}"""
      )
    val card = assertNotNull(CatalogJson.card(album.getObject("musicTwoRowItemRenderer")))
    assertEquals("album", card.kind)
    assertEquals("MPREb_currents", card.browseId)
    assertNull(card.track)
  }

  @Test
  fun loggedOutSuccessIsNotAcceptedAsAProfile() {
    assertFailsWith<AccountExpired> { CatalogJson.profile(CatalogJson.parse("{}"), "fallback") }
  }

  @Test
  fun playlistMetadataWithMissingArtSurvivesCacheRoundTrip() {
    val cards = listOf(CatalogCard("VLone", "One playlist", browseId = "VLone"))
    assertEquals(cards, CatalogJson.decodeCards(CatalogJson.encodeCards(cards)))
  }

  @Test
  fun cookieMatchingIsExactAndRequiresASessionSecret() {
    assertNull(YouTubeCatalog.cookieValue("notSAPISID=wrong; SID=other", "SAPISID"))
    assertEquals("right", YouTubeCatalog.cookieValue("SID=other; SAPISID=right; HSID=x", "SAPISID"))
    assertFailsWith<AccountExpired> { YouTubeCatalog.authorization("SID=other", 100) }
    assertTrue(YouTubeCatalog.authorization("SAPISID=right", 100).startsWith("SAPISIDHASH 100_"))
  }

  @Test
  fun publicConfigurationExtractsVisitorWithoutMixingItWithAuthorization() {
    assertEquals(
      "1.20261016.01.00" to "public-visitor%3D",
      YouTubeCatalog.publicClientMetadata(
        """<script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"1.20261016.01.00","VISITOR_DATA":"public-visitor%3D"});</script>"""
      ),
    )
    assertEquals(null to null, YouTubeCatalog.publicClientMetadata("{}"))
    assertNull(YouTubeCatalog.publicClientMetadata("""{"VISITOR_DATA":"bad\nheader"}""").second)
  }

  @Test
  fun oauthAndCookieHeadersNeverLeakAcrossAccountsOrIntoGuestRequests() {
    val builder = okhttp3.Request.Builder().url("https://music.youtube.com/")
    val cookie = CatalogAuth.Cookie("SAPISID=private-cookie")
    val oauth = CatalogAuth.OAuthBearer("private-token", "stable-subject")
    YouTubeCatalog.applyAuthorization(builder, cookie, 100)
    assertEquals("SAPISID=private-cookie", builder.build().header("Cookie"))
    YouTubeCatalog.applyAuthorization(builder, oauth, 100)
    val request = builder.build()
    assertEquals("Bearer private-token", request.header("Authorization"))
    assertEquals("100", request.header("X-Goog-Request-Time"))
    assertNull(request.header("Cookie"))
    assertNull(request.header("X-Goog-AuthUser"))
    assertFalse(cookie.toString().contains("private-cookie"))
    assertFalse(oauth.toString().contains("private-token"))
    YouTubeCatalog.applyAuthorization(builder, null, 100)
    assertNull(builder.build().header("Authorization"))
    assertNull(builder.build().header("X-Goog-Request-Time"))
  }

  @Test
  fun liveHomeExploreAndRadioReturnPlayableMetadata() = runBlocking {
    assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val catalog = YouTubeCatalog()
    val home = catalog.home(null)
    println(
      "Public home: ${home.sections.size} shelves, ${home.sections.sumOf { it.cards.size }} cards"
    )
    assertTrue(home.sections.isNotEmpty())
    val playlist = home.sections.flatMap { it.cards }.first { it.kind == "playlist" }
    val collection = catalog.collection(playlist.browseId!!, null)
    println("Public collection: ${collection.size} songs")
    assertTrue(collection.isNotEmpty())
    val discover = catalog.home(null, true)
    assertTrue(discover.sections.isNotEmpty())
    val track = YouTubeProvider().search("Daft Punk Instant Crush").first()
    val radio = catalog.radio(track, null)
    println("Radio: ${radio.size} tracks")
    assertTrue(radio.size > 1)
  }

  @Test
  fun findsTheMusicSitesPlayerScript() {
    assertEquals(
      "/s/player/096efeec/player_es6.vflset/en_GB/base.js",
      YouTubeCatalog.playerPath("""{"jsUrl":"/s/player/096efeec/player_es6.vflset/en_GB/base.js","x":1}"""),
    )
    assertNull(YouTubeCatalog.playerPath("""{"jsUrl":"https://evil.test/base.js"}"""))
    assertNull(YouTubeCatalog.playerPath("""{"jsUrl":"/s/player/a/../../x.js"}"""))
  }
}
