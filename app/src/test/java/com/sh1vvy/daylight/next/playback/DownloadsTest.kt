// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import com.sh1vvy.daylight.next.collectionDownloadTile
import kotlin.test.*

class DownloadsTest {
  private val song =
    Track("youtube", "dQw4w9WgXcQ", "Song", "Artist", "https://art", 212_000, TrackProvenance.MUSIC_CATALOG_AUDIO, "MPREb_x", "Album")

  @Test
  fun aTrackSurvivesTheDownloadIndex() {
    assertEquals(song, Downloads.decode(Downloads.encode(song)))
    val bare = Track("youtube", "abcdefghijk", "T", "A", provenance = TrackProvenance.MUSIC_VIDEO)
    assertEquals(bare, Downloads.decode(Downloads.encode(bare)))
  }

  @Test
  fun aStreamIsKnownByItsFormatNumber() {
    val free = PlayableStream("https://rr1.googlevideo.com/videoplayback?expire=1&itag=251&id=x", mimeType = "audio/webm; codecs=\"opus\"", bitrate = 160_000)
    val refreshed = free.copy(url = "https://rr5.googlevideo.com/videoplayback?itag=251&expire=9")
    val premium = free.copy(url = "https://rr1.googlevideo.com/videoplayback?itag=774", bitrate = 256_000)
    assertEquals("itag:251", Downloads.identity(free))
    // A fresh link to the same stream is the same download; Premium's is a different file.
    assertEquals(Downloads.identity(free), Downloads.identity(refreshed))
    assertNotEquals(Downloads.identity(free), Downloads.identity(premium))
    assertEquals("audio/mp4|128000", Downloads.identity(PlayableStream("https://x/y", mimeType = "audio/mp4", bitrate = 128_000)))
  }

  @Test
  fun theLabelSaysWhatWasSaved() {
    assertEquals("Opus · 160 kbps", Downloads.label(PlayableStream("u", mimeType = "audio/webm; codecs=\"opus\"", bitrate = 160_000)))
    assertEquals("AAC · 256 kbps", Downloads.label(PlayableStream("u", mimeType = "audio/mp4", bitrate = 256_000)))
    assertEquals("Opus", Downloads.label(PlayableStream("u", mimeType = "audio/webm; codecs=opus")))
    assertEquals("Opus · 160 kbps", Downloads.label(PlayableStream("u", mimeType = "audio/webm", bitrate = 160_000)))
    val flac = PlayableStream("https://cdn.example/song.flac", mimeType = "audio/flac", identity = "addon:tone:m1:abc", label = "FLAC · 24-bit/96 kHz")
    assertEquals("addon:tone:m1:abc", Downloads.identity(flac))
    assertEquals("FLAC · 24-bit/96 kHz", Downloads.label(flac))
  }

  @Test
  fun aPageTileFollowsItsSongs() {
    val other = song.copy(sourceId = "zzzzzzzzzzz")
    val songs = listOf(song, other)
    assertEquals("Download", collectionDownloadTile(songs, emptyMap()).first)
    val half =
      mapOf(
        song.key to SongDownload(song, SongDownload.State.DONE, 1f),
        other.key to SongDownload(other, SongDownload.State.QUEUED, 0f),
      )
    assertEquals("50%", collectionDownloadTile(songs, half).first)
    val all = half + (other.key to SongDownload(other, SongDownload.State.DONE, 1f))
    assertEquals("Saved" to true, collectionDownloadTile(songs, all).let { it.first to it.third })
    // A failure doesn't count as saving: the tile offers the download again.
    val failed = half + (other.key to SongDownload(other, SongDownload.State.FAILED))
    assertEquals("Download", collectionDownloadTile(songs, failed).first)
  }
}
