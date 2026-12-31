// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assume.assumeTrue
import org.junit.Test

/** How many songs of real playlists find their recording here, with the app's own rules. Live only. */
class ImportMatchLiveTest {
  @Test
  fun realPlaylistsMatch() = runBlocking {
    assumeTrue(System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val imports = PlaylistImports()
    val catalog = YouTubeCatalog()
    val links = System.getenv("DAYLIGHT_IMPORT_LINKS")?.split(' ')
      ?: listOf("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M", "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb")
    for (url in links) {
      val playlist = imports.read(ImportLinks.find(url)!!)
      val lane = Semaphore(4)
      val results =
        playlist.tracks.mapIndexed { i, song ->
          async {
            lane.withPermit {
              val target = song.asTarget(i)
              var hit: Track? = null
              for (q in TrackMatch.queries(target)) {
                hit = TrackMatch.best(target, catalog.searchSongs(q).filter(Track::isCatalogAudio))
                if (hit != null) break
              }
              if (hit == null) TrackMatch.queries(target).firstOrNull()?.let { q -> hit = TrackMatch.best(target, catalog.searchVideos(q).filter(Track::isPlayableMusic)) }
              song to hit
            }
          }
        }.awaitAll()
      val missing = results.filter { it.second == null }.map { "${it.first.title} — ${it.first.artist}" }
      println("${playlist.service.title} “${playlist.name}”: ${results.size - missing.size}/${results.size} matched")
      missing.forEach { println("  missing: $it") }
      if (System.getenv("DAYLIGHT_IMPORT_DEBUG") == "1")
        results.filter { it.second == null }.forEach { (song, _) ->
          val target = song.asTarget(0)
          TrackMatch.queries(target).forEach { q ->
            println("  [$q] → " + catalog.searchSongs(q).take(4).joinToString(" | ") { "${it.title} · ${it.artist} · ${it.durationMs / 1000}s · ${it.provenance}" })
          }
          println("  wanted ${TrackMatch.parse(song.title, song.artist)} ${song.durationMs / 1000}s")
        }
    }
  }
}
