// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random
import kotlin.test.*

class StationsTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String, artist: String = "Artist $id") = Track("youtube", id, id, artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 10, day, hour, 15).atZone(zone).toInstant().toEpochMilli()

  // A quiet station of your own music, two known songs to each new one.
  private val day = Station("day", "Day", "FM", host = null, StationSource.Yours, familiarPerDiscovery = 2)
  private val host = DaylightFm.station("host")!!

  @Test
  fun stationsHaveUniqueIdsAndOneSpeaks() {
    assertEquals(DaylightFm.stations.size, DaylightFm.stations.map { it.id }.toSet().size)
    assertFalse(day.voiced)
    assertTrue(host.voiced)
    assertEquals(listOf("host", "new", "local", "pop", "hiphop", "chill", "goat"), DaylightFm.stations.map { it.id })
  }

  @Test
  fun noListeningMeansNoStation() {
    assertNull(day.segment(at(18, 21), StationListening(emptyList(), emptyList(), zone)))
  }

  @Test
  fun theEveningIsSeededFromWhatYouPlayInTheEvening() {
    val listens = listOf(Listen(song("eve"), at(16, 21)), Listen(song("eve"), at(17, 22)), Listen(song("morn"), at(17, 8)))
    val listening = StationListening(listens, listOf(song("liked")), zone)
    val evening = day.segment(at(18, 21), listening)!!
    assertEquals(DayPart.EVENING, evening.part)
    assertEquals(listOf("eve"), evening.seeds.map { it.sourceId })
    assertEquals(listOf("eve", "liked"), evening.familiar.map { it.sourceId })
    val morning = day.segment(at(18, 8), listening)!!
    assertEquals(listOf("morn"), morning.seeds.map { it.sourceId })
    assertNotEquals(evening.key, morning.key)
    assertEquals(evening.key, day.segment(at(18, 23), listening)!!.key)
  }

  @Test
  fun likesSeedTheStationBeforeThereIsAnyListening() {
    val segment = day.segment(at(18, 21), StationListening(emptyList(), listOf(song("a"), song("b")), zone))!!
    assertEquals(listOf("a", "b"), segment.seeds.map { it.sourceId })
  }

  @Test
  fun dislikedAndUncataloguedSongsNeverPlay() {
    val video = Track("youtube", "v", "v", "V", provenance = TrackProvenance.MUSIC_VIDEO)
    val listening = StationListening(emptyList(), listOf(song("a"), song("bad"), video), zone, disliked = setOf("youtube:bad"))
    val segment = day.segment(at(18, 21), listening)!!
    assertEquals(listOf("a"), segment.familiar.map { it.sourceId })
    val next = segment.next(listOf(song("bad"), song("new")), played = emptySet())
    assertEquals(setOf("a", "new"), next.map { it.sourceId }.toSet())
  }

  @Test
  fun eachStationKeepsItsProportionAndSkipsWhatPlayed() {
    val likes = List(20) { song("k$it") }
    val found = List(20) { song("d$it") }
    val listening = StationListening(emptyList(), likes, zone)
    fun discoveries(s: Station) = s.segment(at(18, 21), listening)!!.next(found, played = setOf("youtube:k0"), limit = 12, random = Random(1))
    val dayNext = discoveries(day)
    assertEquals(12, dayNext.size)
    assertEquals(4, dayNext.count { it.sourceId.startsWith("d") })
    assertEquals(6, discoveries(host).count { it.sourceId.startsWith("d") })
    assertTrue(dayNext.none { it.sourceId == "k0" })
    assertEquals(dayNext.size, dayNext.map { it.key }.toSet().size)
  }

  @Test
  fun theRadiosFirstFindDoesntAlwaysOpenTheStation() {
    val likes = List(10) { song("k$it") }
    val found = List(10) { song("d$it") }
    val segment = day.segment(at(18, 21), StationListening(emptyList(), likes, zone))!!
    val firstFinds = (1..20).map { seed -> segment.next(found, emptySet(), limit = 12, random = Random(seed)).first { it.sourceId.startsWith("d") }.sourceId }.toSet()
    assertTrue(firstFinds.size > 3, firstFinds.toString())
  }

  @Test
  fun songsHeardInTheLastThreeHoursRest() {
    val now = at(18, 21)
    val listens = listOf(Listen(song("a"), now - 60 * 60 * 1000L), Listen(song("b"), now - 5 * 60 * 60 * 1000L), Listen(song("c"), now - 1000L, heardMs = 2_000))
    // A skip rests a song too: it means "not now".
    assertEquals(setOf("youtube:a", "youtube:c"), recentlyPlayed(listens, now))
  }

  @Test
  fun theSameArtistNeverPlaysTwiceRunningWhenSomeoneElseCan() {
    val likes = List(6) { song("s$it", "SZA") } + List(3) { song("o$it", "Olivia Dean") } + List(6) { song("x$it") }
    val next = day.segment(at(18, 21), StationListening(emptyList(), likes, zone))!!.next(emptyList(), emptySet(), limit = 12, random = Random(3))
    val artists = next.map { it.artist }
    assertEquals(0, artists.zipWithNext().count { (a, b) -> a == b }, artists.toString())
  }

  @Test
  fun oneArtistFillsAtMostASixthOfABatch() {
    val found = List(8) { song("a$it", "Arden Jones") } + List(8) { song("n$it") }
    val next = host.segment(at(18, 21), StationListening(emptyList(), List(12) { song("k$it") }, zone))!!.next(found, emptySet(), limit = 12, random = Random(5))
    assertEquals(2, next.count { it.artist == "Arden Jones" }, next.map { it.artist }.toString())
  }

  @Test
  fun aCatalogueStationNeedsItsPool() {
    val hiphop = DaylightFm.station("hiphop")!!
    assertNull(hiphop.segment(at(18, 21), StationListening(emptyList(), List(5) { song("k$it") }, zone)))
  }

  @Test
  fun aCatalogueStationMixesInOnlyYourSongsByItsArtists() {
    val hiphop = DaylightFm.station("hiphop")!!
    val pool = List(10) { song("p$it", if (it < 5) "Kendrick Lamar" else "Artist p$it") }
    val likes = listOf(song("mine", "Kendrick Lamar"), song("other", "Taylor Swift"))
    val segment = hiphop.segment(at(18, 21), StationListening(emptyList(), likes, zone, pool = pool))!!
    assertEquals(listOf("mine"), segment.familiar.map { it.sourceId })
    assertEquals(6, segment.seeds.size)
    assertTrue(segment.seeds.all { it.sourceId.startsWith("p") })
    // The pool plays even when the radio found nothing, still at most two songs of any one artist.
    val next = segment.next(emptyList(), emptySet(), limit = 9, random = Random(2))
    assertEquals(6, next.count { it.sourceId.startsWith("p") }, next.map { it.sourceId }.toString())
    assertEquals(2, next.count { it.artist == "Kendrick Lamar" })
  }

  @Test
  fun aCatalogueStationOpensDifferentlyEachDay() {
    val goat = DaylightFm.station("goat")!!
    val listening = StationListening(emptyList(), emptyList(), zone, pool = List(30) { song("p$it") })
    assertNotEquals(goat.segment(at(17, 21), listening)!!.seeds, goat.segment(at(18, 21), listening)!!.seeds)
    assertEquals(goat.segment(at(18, 9), listening)!!.seeds, goat.segment(at(18, 21), listening)!!.seeds)
  }

  @Test
  fun newToYouIsMostlyNew() {
    val listening = StationListening(emptyList(), List(20) { song("k$it") }, zone)
    val next = DaylightFm.station("new")!!.segment(at(18, 21), listening)!!.next(List(20) { song("d$it") }, emptySet(), limit = 12, random = Random(1))
    assertEquals(9, next.count { it.sourceId.startsWith("d") })
  }

  @Test
  fun onlyChillIsUnvoicedAndHostedStationsAreChatty() {
    assertEquals(listOf("host", "new", "local", "pop", "hiphop", "goat"), DaylightFm.stations.filter { it.voiced }.map { it.id })
    assertFalse(DaylightFm.station("chill")!!.voiced)
    // Every hosted station talks every 1–2 songs with a filler when silent.
    DaylightFm.stations.filter { it.voiced }.forEach { assertEquals(1..2, it.host!!.every, it.id) }
    // Never two changes running with default least=2; allowed when least=1.
    assertNull(linkReason(1, 1, started = false, partChanged = false, outgoingKnown = true, incomingKnown = true))
    assertEquals(LinkReason.TURN, linkReason(1, 1, started = false, partChanged = false, outgoingKnown = true, incomingKnown = true, least = 1))
    assertEquals(LinkReason.TURN, linkReason(3, 3, started = false, partChanged = false, outgoingKnown = true, incomingKnown = true))
    val pop = DaylightFm.station("pop")!!.host!!
    assertFalse(fillerDue(0, pop, 0f))
    assertTrue(fillerDue(1, pop, 0.1f))
    assertFalse(fillerDue(1, pop, 0.9f))
  }

  @Test
  fun everyHostedStationHasAShowAtEveryHourOfTheWeek() {
    for (station in DaylightFm.stations.filter { it.voiced }) {
      for (day in 0 until 7) for (hour in 0 until 24) {
        val now = java.time.LocalDateTime.of(2026, 10, 19 + day, hour, 30).atZone(zone).toInstant().toEpochMilli()
        assertNotNull(station.host!!.show(now, zone), "${station.id} day $day hour $hour")
      }
    }
    val friday = java.time.LocalDateTime.of(2026, 10, 23, 13, 0).atZone(zone).toInstant().toEpochMilli()
    assertEquals("Release Day", DaylightFm.station("pop")!!.host!!.show(friday, zone)!!.name)
    assertEquals("The Hook", DaylightFm.station("pop")!!.host!!.show(friday - 24 * 3_600_000L, zone)!!.name)
  }

  @Test
  fun theIdComesOnTheChangeNearestTheTopOfTheHour() {
    val nine = java.time.LocalDateTime.of(2026, 10, 18, 21, 0).atZone(zone).toInstant().toEpochMilli()
    assertEquals(nine, hourMark(nine - 3 * 60_000L, zone))
    assertEquals(nine, hourMark(nine + 2 * 60_000L, zone))
    assertNull(hourMark(nine + 10 * 60_000L, zone))
    assertEquals("nine o'clock", hourWords(nine, zone))
    assertEquals("midnight", hourWords(nine + 3 * 60 * 60_000L, zone))
  }

  @Test
  fun popOpensWithANewReleaseAndKnowsWhichAreNew() {
    val pop = DaylightFm.station("pop")!!
    val now = at(18, 21)
    val fresh = listOf(song("new1", "Sabrina Carpenter"), song("new2", "Tate McRae"))
    val listening = StationListening(listOf(Listen(fresh[0], now - 60_000)), listOf(song("mine", "Tate McRae")), zone, pool = List(10) { song("p$it") }, fresh = fresh)
    val segment = pop.segment(now, listening)!!
    // The newest was just heard, so the next one opens.
    assertEquals("new2", segment.opener?.sourceId)
    assertEquals(setOf("youtube:new1", "youtube:new2"), segment.fresh)
    // Your songs by its artists, including a new one you've already played.
    assertEquals(listOf("new1", "mine"), segment.familiar.map { it.sourceId })
    assertTrue(segment.catalogue.take(4).any { it.key in segment.fresh })
  }

  @Test
  fun gentleShowsKeepBalancedMixAndCapHighEnergyAtOneOrTwo() {
    val pop = DaylightFm.station("pop")!!
    val late = at(18, 3) // 03:15 -> Pop After Hours (ShowMood.GENTLE)
    val extreme = Track("youtube", "ext", "Party Club Remix", "Skrillex", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val sleepy = Track("youtube", "slp", "Deep Sleep Ambient Lullaby", "Sleep Sounds", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val edmHits = List(6) { Track("youtube", "edm$it", "Break Free $it", "Zedd & Artist $it", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO) }
    val gentlePop = List(10) { Track("youtube", "soft$it", "Midnight Dream $it", "Olivia Dean $it", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO) }
    val balancedPop = List(10) { Track("youtube", "bal$it", "Everyday Love $it", "Sabrina $it", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO) }
    val listening = StationListening(emptyList(), emptyList(), zone, pool = listOf(extreme, sleepy) + edmHits + balancedPop + gentlePop)
    val segment = pop.segment(late, listening)!!
    assertEquals(ShowMood.GENTLE, segment.mood)
    val next = segment.next(emptyList(), emptySet(), limit = 20, random = Random(7))
    assertEquals(20, next.size)
    // Extreme rave/club-remix and sleepy lullaby tracks never play on Pop After Hours.
    assertFalse(next.any { it.sourceId == "ext" || it.sourceId == "slp" })
    // High-energy EDM/pop tracks (like Zedd) are capped at 1–2 max per 20-song hour and never open the hour.
    val edmCount = next.count { it.sourceId.startsWith("edm") }
    assertTrue(edmCount in 1..2, "Expected 1..2 high-energy songs, got $edmCount: ${next.map { it.sourceId }}")
    assertFalse(next.take(2).any { it.sourceId.startsWith("edm") })
  }
}
