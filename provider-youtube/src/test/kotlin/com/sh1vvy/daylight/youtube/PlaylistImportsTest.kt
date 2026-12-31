// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class PlaylistImportsTest {
  @Test
  fun spotifyEmbedGivesNameCoverAndSongs() {
    val html =
      """<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{
        "name":"Late night","coverArt":{"sources":[{"url":"https://i.scdn.co/image/small"},{"url":"https://i.scdn.co/image/large"}]},
        "trackList":[{"title":"Housewife","subtitle":"Tate McRae","duration":208810},{"title":"Song","subtitle":"A, B","duration":1000},{"title":""}]
      }}}}}}</script></html>"""
    val playlist = PlaylistImports.spotifyEmbed(html)
    assertEquals("Late night", playlist.name)
    assertEquals("https://i.scdn.co/image/large", playlist.artwork)
    assertEquals(listOf(ImportedTrack("Housewife", "Tate McRae", durationMs = 208810), ImportedTrack("Song", "A, B", durationMs = 1000)), playlist.tracks)
  }

  @Test
  fun applePageGivesAlbumsAndTheFullCount() {
    val html =
      """<script type="application/json" id="serialized-server-data">{"data":[{"data":{"sections":[
        {"itemKind":"containerDetailHeaderLockup","items":[{"title":"Today's Hits","trackCount":120,"artwork":{"dictionary":{"url":"https://is1.mzstatic.com/x/{w}x{h}{c}.{f}"}}}]},
        {"itemKind":"trackLockup","items":[{"title":"Housewife","artistName":"Tate McRae","duration":208810,"tertiaryLinks":[{"title":"Housewife - Single"}]}]}
      ]}}]}</script>"""
    val playlist = PlaylistImports.applePage(html)
    assertEquals("Today's Hits", playlist.name)
    assertEquals("https://is1.mzstatic.com/x/1200x1200.jpg", playlist.artwork)
    assertEquals(listOf(ImportedTrack("Housewife", "Tate McRae", "Housewife", 208810)), playlist.tracks)
    assertEquals(120, playlist.total)
  }

  @Test
  fun liveSpotifyAndApplePlaylistsRead() = runBlocking {
    assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val imports = PlaylistImports()
    val spotify = imports.read(ImportLinks.find("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")!!)
    println("Spotify: ${spotify.name}, ${spotify.tracks.size} songs")
    assertTrue(spotify.tracks.isNotEmpty())
    val apple = imports.read(ImportLinks.find("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb")!!)
    println("Apple: ${apple.name}, ${apple.tracks.size} of ${apple.total}")
    assertTrue(apple.tracks.isNotEmpty())
  }
}
