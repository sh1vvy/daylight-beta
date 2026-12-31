// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import kotlin.test.*

class SharesTest {
  @Test
  fun readsDaylightLinksAndNothingElse() {
    assertEquals(SharedLink.Song("dQw4w9WgXcQ"), Shares.parse("https", "streamdaylight.tech", "/s/dQw4w9WgXcQ"))
    assertEquals(SharedLink.Song("dQw4w9WgXcQ"), Shares.parse("https", "www.streamdaylight.tech", "/s/dQw4w9WgXcQ/"))
    assertEquals(SharedLink.Playlist("5pKzFkDJfS"), Shares.parse("https", "streamdaylight.tech", "/p/5pKzFkDJfS"))
    assertNull(Shares.parse("http", "streamdaylight.tech", "/s/dQw4w9WgXcQ"))
    assertNull(Shares.parse("https", "evil.example", "/s/dQw4w9WgXcQ"))
    assertNull(Shares.parse("https", "streamdaylight.tech", "/s/short"))
    assertNull(Shares.parse("https", "streamdaylight.tech", "/p/has0and1ok"))
    assertNull(Shares.parse("https", "streamdaylight.tech", "/radio"))
    assertNull(Shares.parse("https", "streamdaylight.tech", "/s/dQw4w9WgXcQ/more"))
  }

  @Test
  fun songsGetDaylightLinksOnlyWhenTheyAreYouTubeMusic() {
    assertEquals("https://streamdaylight.tech/s/dQw4w9WgXcQ", Shares.songLink(Track("youtube", "dQw4w9WgXcQ", "Song", "Artist")))
    assertEquals("https://song.link/y/abc", Shares.songLink(Track("youtube", "abc", "Song", "Artist")))
  }

  @Test
  fun aSnapshotRoundTripsWhatThePageNeeds() {
    val tracks =
      listOf(
        Track("youtube", "dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", "https://lh3.googleusercontent.com/a=w120-h120", 213_000, TrackProvenance.MUSIC_CATALOG_AUDIO),
        Track("youtube", "kJQP7kiw5Fk", "Despacito", "Luis Fonsi", "file:///data/cover.jpg", 282_000, TrackProvenance.MUSIC_VIDEO),
        Track("lastfm", "not-a-video", "Listened", "Someone"),
      )
    val json = Shares.snapshotJson("late train home", "sh1vvy", "content://covers/1", tracks)
    assertEquals(org.json.JSONObject.NULL, json.get("art"))
    assertEquals(2, json.getJSONArray("tracks").length())
    val back = Shares.parsePlaylist(json.put("id", "5pKzFkDJfS"), "youtube")
    assertEquals("late train home", back.title)
    assertEquals("sh1vvy", back.by)
    assertNull(back.artwork)
    assertEquals(listOf("dQw4w9WgXcQ", "kJQP7kiw5Fk"), back.tracks.map { it.sourceId })
    assertEquals(TrackProvenance.MUSIC_VIDEO, back.tracks[1].provenance)
    assertNull(back.tracks[1].artwork)
    assertEquals(213_000, back.tracks[0].durationMs)
  }
}
