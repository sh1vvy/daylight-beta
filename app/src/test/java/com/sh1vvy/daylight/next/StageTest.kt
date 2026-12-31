// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.core.*
import java.time.LocalDateTime
import kotlin.test.*

class StageTest {
  private fun song(id: String, artist: String = "Artist $id") = Track("youtube", id, "Song $id", artist, artwork = "art:$id", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private val evening = List(8) { song("e$it") }
  private val release = CatalogCard("MPRE1", "SOS", "Album • SZA • 2022", "art", browseId = "MPRE1", kind = "album")

  @Test
  fun eveningsLeadWithWhatYouPlayAtThisHourAndMorningsWithWhatsNew() {
    val base = StageInputs(DayPart.EVENING, hourSongs = evening, mix = listOf(song("m1")), releases = listOf(release))
    assertEquals(listOf("hour", "station:host", "mymix", "release:MPRE1"), stageCards(base).map { it.id })
    assertEquals("Your evening songs, with a host", stageCards(base)[1].reason)
    val morning = stageCards(base.copy(part = DayPart.MORNING))
    assertEquals("release:MPRE1", morning.first().id)
    assertEquals("A new album from SZA", morning.first().reason)
    assertEquals("Your mornings", morning[1].title)
  }

  @Test
  fun anHourStationNeedsEnoughSongsAndNothingIsInvented() {
    // The hour's songs and the station built from them both need enough of them.
    val cards = stageCards(StageInputs(DayPart.LATE, hourSongs = evening.take(3)))
    assertTrue(cards.isEmpty())
  }

  @Test
  fun someoneNewGetsTheChartAndRealSongsToStartFrom() {
    val chart = HomeSection("region-chart", "Top songs in India", List(5) { i -> song("c$i").let { CatalogCard(it.key, it.title, track = it, kind = "song") } })
    val cards = stageCards(StageInputs(DayPart.AFTERNOON, quick = listOf(song("q1"), song("q2")), chart = chart))
    assertEquals("chart", cards.first().id)
    assertTrue(cards.drop(1).all { it.reason == "Something to start with" })
    assertTrue(cards.size in 2..4)
  }

  @Test
  fun theGreetingAndTheSentenceSpeakToTheMoment() {
    assertEquals("Good evening, Sam", homeGreeting(LocalDateTime.of(2026, 10, 20, 19, 40), "Sam Rivers"))
    assertEquals("Hello", homeGreeting(LocalDateTime.of(2026, 10, 21, 2, 5), null))
    val mornings = List(3) { song("o$it", "Olivia Dean") } + song("x", "SZA")
    assertEquals(
      "Clear skies this morning, 24°. You usually start the day with Olivia Dean.",
      homeStatement(LocalDateTime.of(2026, 10, 21, 8, 0), com.sh1vvy.daylight.next.data.Conditions.CLEAR, 24, mornings),
    )
    assertEquals("Tuesday evening. Something to wind down with.", homeStatement(LocalDateTime.of(2026, 10, 20, 19, 0), null, null, emptyList()))
    // Never "late" twice, and 2 am isn't Monday night.
    assertEquals("The small hours. This late, it's usually Olivia Dean.", homeStatement(LocalDateTime.of(2026, 11, 9, 2, 0), null, null, mornings))
    assertEquals("Rain tonight, 21°. This late, it's usually Olivia Dean.", homeStatement(LocalDateTime.of(2026, 10, 21, 1, 0), com.sh1vvy.daylight.next.data.Conditions.RAIN, 21, mornings))
  }

  @Test
  fun stageTitlesDropCreditsAndSoundtrackNotes() {
    assertEquals("All The Stars", stageTitle("All The Stars (From \"Black Panther: The Album\")"))
    assertEquals("I Feel It Coming", stageTitle("I Feel It Coming (feat. Daft Punk)"))
    assertEquals("Pink + White", stageTitle("Pink + White"))
  }

  @Test
  fun theSentenceIsSungWordByWordWithAHeldLastWord() {
    val line = sungLine("Monday evening. Evenings, you lean towards The Weeknd.")
    assertEquals(line.text.split(' ').size, line.words.size)
    assertTrue(line.words.zipWithNext().all { (a, b) -> b.startMs >= a.endMs })
    // A breath after the full stop.
    assertTrue(line.words[2].startMs - line.words[1].endMs > 200)
    // The last word is held long enough to glow like a sustained lyric.
    assertTrue(line.words.last().let { it.endMs - it.startMs } >= 1_000)
  }

  @Test
  fun theArtistTheSentenceNamesLeadsTheSuggestions() {
    val mornings = List(3) { song("e$it", "Ed Sheeran") } + List(5) { song("o$it") }
    val cards = stageCards(StageInputs(DayPart.MORNING, hourSongs = mornings, artist = habitArtist(mornings)))
    assertEquals("habit:Ed Sheeran", cards.first().id)
    assertEquals("Ed Sheeran", cards.first().title)
    assertEquals("How your mornings usually start", cards.first().reason)
    assertTrue((cards.first().action as StageAction.Songs).tracks.all { it.artist == "Ed Sheeran" })
  }

  @Test
  fun aNewSingleSongPlaysAsASongNotAnEmptyCollection() {
    val single = song("pz", "Taylor Swift").let { CatalogCard(it.key, "Patient Zero", "Song • Taylor Swift", "art", track = it, kind = "song") }
    val card = stageCards(StageInputs(DayPart.MORNING, releases = listOf(single))).first()
    assertTrue(card.action is StageAction.Radio)
    assertNull(card.open)
    assertEquals("A new song from Taylor Swift", card.reason)
  }
}
