// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class HistoryTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun at(day: Int, hour: Int, minute: Int = 0, second: Int = 0) =
    LocalDateTime.of(2026, 10, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

  private val delicate =
    Track("youtube", "delicate001", "Delicate (Official Video)", "Taylor Swift", durationMs = 232_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun scrobble(artist: String, title: String, at: Long) = OutsideListen(artist, title, null, null, at)

  @Test
  fun aKnownSongBecomesItsPlayableTrack() {
    val merged = withOutsideListens(emptyList(), listOf(scrobble("Taylor Swift", "Delicate", at(1, 9))), listOf(delicate))
    assertSame(delicate, merged.single().track)
    assertTrue(merged.single().track.isPlayableMusic)
  }

  @Test
  fun anUnknownSongCountsButNeverPlays() {
    val merged =
      withOutsideListens(
        emptyList(),
        listOf(scrobble("Zeph", "world's end", at(1, 9)), scrobble("Zeph", "world's end", at(2, 9))),
        listOf(delicate),
      )
    val track = merged.first().track
    assertEquals(TrackProvenance.LISTENED, track.provenance)
    assertEquals(OUTSIDE_PROVIDER, track.provider)
    assertTrue(track.isListening)
    assertFalse(track.isPlayableMusic)
    // One Track object per song, however many scrobbles.
    assertSame(merged[0].track, merged[1].track)
  }

  @Test
  fun daylightsOwnListenComingBackIsDroppedOnce() {
    val own = listOf(Listen(delicate, at(1, 9), 232_000))
    val outside =
      listOf(
        scrobble("Taylor Swift", "Delicate", at(1, 9, 0, 40)), // Daylight's play, scrobbled
        scrobble("Taylor Swift", "Delicate", at(1, 9, 25)), // played again later: a real listen
      )
    val merged = withOutsideListens(own, outside, listOf(delicate))
    assertEquals(listOf(at(1, 9, 25), at(1, 9)), merged.map { it.at })
    // Daylight's copy stays: it knows how long was heard.
    assertEquals(232_000, merged.last().heardMs)
    assertEquals(listOf(true, false), merged.map { it.outside })
  }

  @Test
  fun aRetitledScrobbleOfTheSameArtistRightThenIsTheSameListen() {
    val own = listOf(Listen(delicate, at(1, 9)))
    val merged =
      withOutsideListens(
        own,
        listOf(
          scrobble("Taylor Swift", "Delicate - 2017 single", at(1, 9, 1)),
          scrobble("Taylor Swift", "Gorgeous", at(1, 9, 5)), // the next song: kept
        ),
        listOf(delicate),
      )
    assertEquals(listOf("Gorgeous", "Delicate (Official Video)"), merged.map { it.track.title })
  }

  @Test
  fun historyCountsInReplayAndDaysButNotInSongsToPlay() {
    val outside = (1..5).map { d -> scrobble("Zeph", "world's end", at(d, 9)) } + (1..5).map { d -> scrobble("Taylor Swift", "Delicate", at(d, 10)) }
    val merged = withOutsideListens(emptyList(), outside, listOf(delicate))
    val now = at(6, 9)
    assertEquals(5, listeningDays(merged, zone))
    val replay = assertNotNull(replay(merged, ReplaySpan.MONTH, now, zone))
    assertEquals(10, replay.plays)
    assertEquals(setOf("Zeph", "Taylor Swift"), replay.artists.map { it.name }.toSet())
    // Only the song that can play comes back to be played.
    assertEquals(listOf(delicate), songsForNow(merged, now, zone))
  }

  @Test
  fun theLocalClockMatchesAFullLookupEvenWhenTheClocksChange() {
    val london = ZoneId.of("Europe/London")
    val clock = LocalClock(london)
    // Every 7 minutes across the spring change (29 March 2026), in order, as listens are read.
    val from = LocalDateTime.of(2026, 3, 28, 12, 0).atZone(london).toInstant().toEpochMilli()
    generateSequence(from) { it + 7 * 60_000L }.take(600).forEach { at ->
      val t = java.time.Instant.ofEpochMilli(at).atZone(london)
      assertEquals(t.toLocalDate(), clock.day(at))
      assertEquals(t.hour * 60 + t.minute, clock.minuteOfDay(at))
    }
  }

  @Test
  fun daylightsOwnScrobbleComesBackAsTheSameListen() {
    // Played in Daylight as a video with full credits; scrobbled as the lead artist and the song's own name.
    val video = Track("youtube", "saopaulo001", "São Paulo (Official Music Video)", "The Weeknd, Anitta", durationMs = 300_000, provenance = TrackProvenance.MUSIC_VIDEO)
    val own = listOf(Listen(video, at(2, 21), 300_000))
    val merged = withOutsideListens(own, listOf(scrobble("The Weeknd", "São Paulo", at(2, 21))), listOf(video))
    assertEquals(1, merged.size)
    assertFalse(merged.single().outside)
  }
}
