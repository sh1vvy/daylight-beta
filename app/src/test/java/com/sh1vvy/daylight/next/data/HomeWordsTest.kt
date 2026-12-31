// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import kotlin.test.*

class HomeWordsTest {
  private val facts =
    HomeWords.prompt(
      listOf("Monday morning", "Weather: clear, 31°"),
      listOf("Most played artist this week: Taylor Swift, 14 plays", "Days in a row they've listened: 6"),
    )

  @Test
  fun keepsAGoodLineAndTidiesIt() {
    assertEquals(
      "Clear and 31° — Taylor Swift has had 14 plays from you this week.",
      HomeWords.accept("\"Clear and 31° — Taylor Swift has had 14 plays from you this week\"", facts),
    )
  }

  @Test
  fun refusesInventedNumbersEmojiAndShouting() {
    assertNull(HomeWords.accept("Taylor Swift, 20 plays this week. Steady.", facts))
    assertNull(HomeWords.accept("Sunny and bright ☀️ with Taylor Swift.", facts))
    assertNull(HomeWords.accept("What a week for Taylor Swift!", facts))
    assertNull(HomeWords.accept("ok", facts))
    assertNull(HomeWords.accept(null, facts))
  }

  // Seen on a phone: accepted though the facts named Taylor Swift for the afternoon.
  private val afternoon =
    HomeWords.prompt(
      listOf("Thursday afternoon", "Weather: clear, 31°"),
      listOf("What they usually play in the afternoon: Taylor Swift", "Most played artist this week: Taylor Swift, 14 plays"),
    )

  @Test
  fun refusesANameTheFactsDontGive() {
    assertNull(HomeWords.accept("Clear and 31° out, time for The Weeknd, who you play more in the afternoon than anyone else.", afternoon))
    assertNull(HomeWords.accept("Clear and 31° out, time for The Weeknd this afternoon.", afternoon))
    assertNull(HomeWords.accept("A clear Thursday, so here's Blinding Lights.", afternoon))
  }

  @Test
  fun refusesAComparisonTheFactsDontMake() {
    assertNull(HomeWords.accept("Clear and 31°, time for Taylor Swift, who you play more than anyone else.", afternoon))
    assertNull(HomeWords.accept("Clear and 31°, a good afternoon for your favourite, Taylor Swift.", afternoon))
  }

  @Test
  fun keepsNamesFromTheFactsWeekdaysAndPossessives() {
    assertEquals(
      "Clear and 31° this Thursday, an afternoon for Taylor Swift's songs, 14 plays this week.",
      HomeWords.accept("Clear and 31° this Thursday, an afternoon for Taylor Swift's songs, 14 plays this week.", afternoon),
    )
    assertEquals(
      "Clear and 31° out. Taylor Swift is what you usually play in the afternoon.",
      HomeWords.accept("Clear and 31° out. Taylor Swift is what you usually play in the afternoon.", afternoon),
    )
  }

  @Test
  fun everyVoicedStationHasADistinctPhononVoiceInTheStationBundle() {
    val voiced = com.sh1vvy.daylight.core.DaylightFm.stations.filter { it.voiced }
    assertTrue(voiced.isNotEmpty())
    val phononVoices = voiced.map { HostWords.persona(it).phonon }
    assertEquals(voiced.size, phononVoices.toSet().size)
    phononVoices.forEach { voice ->
      assertTrue(voice in com.sh1vvy.daylight.next.playback.PhononVoice.STATION_VOICES, "Missing $voice from STATION_VOICES")
    }
  }

  @Test
  fun stationIdsSayOnlyWhatsTrue() {
    val zone = java.time.ZoneId.of("Asia/Kolkata")
    val nine = java.time.LocalDateTime.of(2026, 10, 27, 21, 0).atZone(zone).toInstant().toEpochMilli()
    com.sh1vvy.daylight.core.DaylightFm.stations.filter { it.voiced }.forEach { station ->
      val show = station.host!!.show(nine, zone)
      val lines = HostWords.fillers(station, show) + HostWords.topOfHour(station, show, nine, zone)
      lines.forEach { line ->
        // Every filler names the station, by the brand or its own name.
        assertTrue("daylight fm" in line || station.name in line, line)
        val words = show?.let { line.replace(it.name, "") } ?: line
        listOf("lossless", "commercial", "24/7", "non-stop", "classic", "studio", "!").forEach { claim -> assertTrue(claim !in words.lowercase(), "$claim in $line") }
      }
    }
    val host = com.sh1vvy.daylight.core.DaylightFm.station("host")!!
    assertEquals("It's nine o'clock. This is After Dark, on daylight fm.", HostWords.topOfHour(host, host.host!!.show(nine, zone), nine, zone))
    assertEquals("It's nine o'clock. This is daylight fm.", HostWords.topOfHour(host, null, nine, zone))
  }

  @Test
  fun acceptsBreakSegmentWithNewsFactAndBranding() {
    val facts =
      com.sh1vvy.daylight.core.LinkFacts(
        listOf(
          "Just played: \"Espresso\" by Sabrina Carpenter",
          "Playing next: \"Greedy\" by Tate McRae",
          "Music news break: Trending on the pop charts this week, the brand new release \"Taste\" by Sabrina Carpenter is climbing fast, an artist you have played 14 times across your listening. Coming up later in our set on Daylight Pop.",
          "Name the station in these words: \"Pop Radio on daylight fm\"",
        ),
        setOf("Espresso", "Greedy", "Taste", "Sabrina Carpenter", "Tate McRae", "Sabrina", "Carpenter", "Tate", "McRae", "Daylight", "Pop", "Radio"),
      )
    val candidate = "Sabrina Carpenter with Espresso just wrapped up on Pop Radio on daylight fm. Her new drop Taste is climbing the charts this week with 14 plays from you, and next up is Greedy by Tate McRae."
    val accepted = com.sh1vvy.daylight.core.acceptLink(candidate, facts, excited = true)
    assertNotNull(accepted)
    assertTrue("Pop Radio on daylight fm" in accepted)
  }

  @Test
  fun fillersNeverRepeatTheLastOne() {
    val pop = com.sh1vvy.daylight.core.DaylightFm.station("pop")!!
    val all = HostWords.fillers(pop)
    assertTrue(all.size >= 4)
    repeat(50) { assertTrue(HostWords.filler(pop, null, all[0], kotlin.random.Random(it)) != all[0]) }
  }

  @Test
  fun acceptsAShortBroadcastLine() {
    val facts =
      com.sh1vvy.daylight.core.LinkFacts(
        listOf(
          "Just played: \"Nikes\" by Frank Ocean",
          "Playing next: \"Ivy\" by Frank Ocean",
          "The time: 4:20 pm",
          "Broadcast date: today",
          "Name the station in these words: \"daylight fm\"",
        ),
        setOf("Nikes", "Ivy", "Frank Ocean", "Frank", "Ocean", "Daylight", "FM"),
      )
    val candidate = "That was Nikes by Frank Ocean at 4:20. Keeping our set moving today with Ivy on daylight fm."
    val accepted = com.sh1vvy.daylight.core.acceptLink(candidate, facts)
    // There's no studio: saying so is refused.
    assertNull(com.sh1vvy.daylight.core.acceptLink("That was Nikes by Frank Ocean at 4:20 in the studio. Here's Ivy on daylight fm.", facts))
    assertNotNull(accepted)
    assertTrue("daylight fm" in accepted)
  }
}
