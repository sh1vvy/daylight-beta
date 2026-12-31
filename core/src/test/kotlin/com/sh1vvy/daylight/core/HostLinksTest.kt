// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.*

class HostLinksTest {
  private val zone = ZoneId.of("Asia/Kolkata")

  private fun song(id: String, title: String, artist: String) = Track("youtube", id, title, artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 10, day, hour, 15).atZone(zone).toInstant().toEpochMilli()

  private val dogs = song("d", "I Bet on Losing Dogs", "Mitski")
  private val sojourn = song("s", "Sojourn", "Joji")

  @Test
  fun factsSayOnlyWhatTheLogShows() {
    val listens = List(3) { Listen(dogs, at(20 + it, 15)) }
    val facts = linkFacts(dogs, sojourn, listens, emptyList(), at(23, 15), zone)
    assertTrue("Now: Friday afternoon" in facts.lines, facts.lines.toString())
    assertTrue("You have played \"I Bet on Losing Dogs\" 3 times" in facts.lines)
    assertTrue("\"Sojourn\" is new to you" in facts.lines)
    assertTrue("You have never played Joji before" in facts.lines)
  }

  @Test
  fun aLikedSongIsntCalledNew() {
    val facts = linkFacts(dogs, sojourn, emptyList(), listOf(sojourn), at(23, 15), zone)
    assertTrue(facts.lines.none { it.endsWith("is new to you") })
    assertTrue("\"Sojourn\" is one of your liked songs" in facts.lines)
  }

  @Test
  fun aLineFromTheFactsIsAccepted() {
    val facts = linkFacts(dogs, sojourn, List(3) { Listen(dogs, at(20 + it, 15)) }, emptyList(), at(23, 15), zone)
    assertEquals(
      "That was Mitski, your third time with I Bet on Losing Dogs. Here's Joji, something new for a Friday afternoon.",
      acceptLink("That was Mitski, your third time with I Bet on Losing Dogs. Here's Joji, something new for a Friday afternoon.", facts),
    )
    assertEquals("Up next, Sojourn by Joji.", acceptLink("\"Up next, Sojourn by Joji\"", facts))
  }

  @Test
  fun twoFersUpcomingTeasesAndWeatherClockAreAccepted() {
    val earlierSong = song("e", "Slow Dancing in the Dark", "Joji")
    val comingSong = song("c", "Cruel Summer", "Taylor Swift")
    val facts =
      linkFacts(
        dogs,
        sojourn,
        emptyList(),
        emptyList(),
        at(23, 15),
        zone,
        extra = listOf("Studio clock: 3:15 pm", "Weather outside right now: cloudy, 24°"),
        earlier = listOf(earlierSong),
        comingUp = comingSong,
      )
    assertNotNull(
      acceptLink(
        "It's 3:15 pm and a cloudy 24° out after Slow Dancing in the Dark and Mitski's I Bet on Losing Dogs. Up next is Sojourn by Joji, with Taylor Swift's Cruel Summer coming up in a few songs.",
        facts,
      )
    )
  }

  @Test
  fun claimsTheFactsDontMakeAreRefused() {
    val listens = List(4) { Listen(sojourn, at(18 + it, 15)) }
    val facts = linkFacts(dogs, sojourn, listens, listOf(dogs), at(23, 15), zone)
    // Seen on air: "new to you" turned into a release, and a play count turned into likes.
    assertNull(acceptLink("That was I Bet on Losing Dogs by Mitski. Next is Sojourn by Joji, a new release for you.", facts))
    assertNull(acceptLink("Here's Sojourn by Joji, which you've liked 4 times.", facts))
    assertNull(acceptLink("Here's Sojourn by Joji, which you've liked four times.", facts))
    assertNull(acceptLink("Here's Sojourn by Joji, climbing the charts right now.", facts))
    assertNull(acceptLink("Coming to you live from the studio, here's Sojourn by Joji.", facts))
    assertNull(acceptLink("Here's Sojourn by Joji in full lossless sound.", facts))
    assertNull(acceptLink("Here's Sojourn by Joji, played five times by you.", facts))
    // The same things said truly pass.
    assertNotNull(acceptLink("Here's Sojourn by Joji, which you've played 4 times.", facts))
    assertNotNull(acceptLink("Here's Sojourn by Joji, your fourth time with it, after I Bet on Losing Dogs, one of your liked songs.", facts))
    val released = LinkFacts(facts.lines + "\"Sojourn\" by Joji is a new release, out on Friday 23 October", facts.names + setOf("Friday", "October"))
    assertNotNull(acceptLink("Here's Sojourn by Joji, a new release out on Friday.", released))
    // A name that sounds like a claim is just a name.
    val cloud = song("c", "Cloudy Day", "Joji")
    assertNotNull(acceptLink("That was I Bet on Losing Dogs by Mitski. Here's Cloudy Day by Joji.", linkFacts(dogs, cloud, emptyList(), emptyList(), at(23, 15), zone)))
  }

  @Test
  fun inventedNamesAndNumbersAreRefused() {
    val facts = linkFacts(dogs, sojourn, emptyList(), emptyList(), at(23, 15), zone)
    // An artist that isn't in the facts.
    assertNull(acceptLink("That was Mitski, and before that some Taylor Swift. Here's Joji.", facts))
    // A number that isn't.
    assertNull(acceptLink("That was Mitski, played 12 times now. Here's Joji.", facts))
    assertNull(acceptLink("What a song! Here's Joji.", facts))
    // A hyped host gets one, no more.
    assertEquals("What a song! Here's Joji.", acceptLink("What a song! Here's Joji.", facts, excited = true))
    assertNull(acceptLink("What a song! Here's Joji!", facts, excited = true))
    // Claims in plain words the facts don't make.
    assertNull(acceptLink("That was Mitski, your favourite lately. Here's Joji.", facts))
    assertNull(acceptLink("That was Mitski, played more than anything this week. Here's Joji.", facts))
    assertNull(acceptLink("Joji.", facts))
  }
}

class GreetingTest {
  private val zone = ZoneId.of("Asia/Kolkata")
  private val dogs = Track("youtube", "d", "I Bet on Losing Dogs", "Mitski", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
  private val friday = LocalDateTime.of(2026, 10, 23, 15, 0).atZone(zone).toInstant().toEpochMilli()

  @Test
  fun theGreetingSaysTheMomentTheStationAndTheFirstSong() {
    val facts = greetingFacts(dogs, emptyList(), listOf(dogs), friday, zone, "daylight fm")
    assertTrue("Now: Friday afternoon" in facts.lines, facts.lines.toString())
    assertTrue("Starting with: \"I Bet on Losing Dogs\" by Mitski" in facts.lines)
    assertTrue(facts.lines.none { it.endsWith("is new to you") })
    assertEquals(
      "Good afternoon, this is daylight fm. We're starting with Mitski and I Bet on Losing Dogs, one you love.",
      acceptLink("Good afternoon, this is daylight fm. We're starting with Mitski and I Bet on Losing Dogs, one you love.", facts),
    )
    assertNull(acceptLink("Good afternoon, this is daylight fm. Starting with Mitski, then some Phoebe Bridgers.", facts))
  }
}

class MomentsTest2 {
  private val zone = ZoneId.of("Asia/Kolkata")
  private val a = Track("youtube", "a", "Instant Crush", "Daft Punk", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
  private val b = Track("youtube", "b", "Tum Hi Ho", "Arijit Singh", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
  private fun at(y: Int, m: Int, d: Int) = LocalDateTime.of(y, m, d, 18, 0).atZone(zone).toInstant().toEpochMilli()
  private val now = at(2026, 10, 23)

  @Test
  fun aMilestoneAnAnniversaryAndAComeback() {
    val plays = List(25) { Listen(a, now - it * 3_600_000L) }
    assertTrue("That was your play number 25 of \"Instant Crush\"" in listeningMoments(a, b, plays, now, zone))
    val first = listOf(Listen(b, at(2025, 10, 23)), Listen(b, at(2026, 5, 1)))
    val moments = listeningMoments(a, b, first, now, zone)
    assertTrue("You first played \"Tum Hi Ho\" 1 year ago today" in moments, moments.toString())
    assertTrue("You haven't played \"Tum Hi Ho\" in 5 months" in moments, moments.toString())
    assertTrue(listeningMoments(a, b, List(24) { Listen(a, now - it * 3_600_000L) }, now, zone).isEmpty())
  }

  @Test
  fun aStoryLetsTheHostUseItsNamesAndNumbersButNoOthers() {
    val facts = linkFacts(a, b, emptyList(), emptyList(), now, zone)
      .withSource("About \"Tum Hi Ho\" (from Last.fm)", "Tum Hi Ho is a song from the Indian movie Aashiqui 2, composed and written by Mithoon.")
    assertNotNull(acceptLink("Next, Tum Hi Ho from Aashiqui 2, written by Mithoon, sung by Arijit Singh.", facts))
    assertNull(acceptLink("Next, Tum Hi Ho from Aashiqui 2, written by Pritam.", facts))
  }
}

class LinkReasonTest {
  @Test
  fun theHostSpeaksWhenThereIsAReason() {
    assertEquals(LinkReason.START, linkReason(0, 4, started = true, partChanged = false, outgoingKnown = true, incomingKnown = true))
    // Never at two changes running, whatever happens.
    assertNull(linkReason(1, 4, started = false, partChanged = true, outgoingKnown = true, incomingKnown = false))
    assertEquals(LinkReason.DAY_PART, linkReason(2, 4, started = false, partChanged = true, outgoingKnown = true, incomingKnown = true))
    assertNull(linkReason(2, 4, started = false, partChanged = false, outgoingKnown = true, incomingKnown = false))
    assertEquals(LinkReason.INTO_NEW, linkReason(3, 5, started = false, partChanged = false, outgoingKnown = true, incomingKnown = false))
    assertEquals(LinkReason.BACK_TO_KNOWN, linkReason(3, 5, started = false, partChanged = false, outgoingKnown = false, incomingKnown = true))
    assertNull(linkReason(4, 5, started = false, partChanged = false, outgoingKnown = true, incomingKnown = true))
    assertEquals(LinkReason.TURN, linkReason(5, 5, started = false, partChanged = false, outgoingKnown = true, incomingKnown = true))
  }

  @Test
  fun onlyTheStartAndTheHourBecomeFacts() {
    assertEquals("The station is moving into the late night", reasonFact(LinkReason.DAY_PART, DayPart.LATE))
    assertNull(reasonFact(LinkReason.TURN, DayPart.EVENING))
  }
}
