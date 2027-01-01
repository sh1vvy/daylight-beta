// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import kotlin.test.*

class HomeOrderTest {
  private val listening = listOf("Most played artist this week: Olivia Dean, 9 plays", "On repeat this week: \"Dive\" by Olivia Dean, 5 plays")
  private val candidates =
    listOf(
      HomeOrder.Candidate("repeat:1", "On repeat", "Dive", "Olivia Dean"),
      HomeOrder.Candidate("release:2", "New this week", "Purple Rain Again", "Raye"),
      HomeOrder.Candidate("mix:3", "Made for you", "Your mix", "Blood Orange, SZA"),
    )

  private fun parse(raw: String?, from: List<HomeOrder.Candidate> = candidates) = HomeOrder.parse(raw, listening, from)

  @Test
  fun givesTheOrderAndTheLineAboutWhatLeads() {
    val got = parse("""{"order":[1,3,2],"line":"You've played Dive by Olivia Dean 5 times this week"}""")
    assertEquals(listOf("repeat:1", "mix:3", "release:2"), got.ids)
    assertEquals("You've played Dive by Olivia Dean 5 times this week.", got.line)
    assertEquals("repeat:1", got.lead)
  }

  @Test
  fun aBadHalfDoesntCostTheOther() {
    val line = parse("""{"order":[9],"line":"You've played Olivia Dean 9 times this week."}""")
    assertNull(line.ids)
    assertNull(line.line, "with no order there's nothing it's known to be about")
    val order = parse("""{"order":[1,2,3],"line":"You've played Olivia Dean 40 times this week."}""")
    assertEquals(3, order.ids?.size)
    assertNull(order.line)
    assertNull(order.lead)
  }

  @Test
  fun refusesTheWeatherButNotASongNamedForIt() {
    assertNull(parse("""{"order":[1,2,3],"line":"You keep playing Olivia Dean when it's raining."}""").line)
    assertNotNull(parse("""{"order":[2,1,3],"line":"You have something new from Raye in Purple Rain Again."}""").line)
  }

  @Test
  fun refusesNamesFromFurtherDownTheList() {
    assertNull(parse("""{"order":[1,2,3],"line":"You might like some Blood Orange and SZA."}""").line)
  }

  @Test
  fun theArtistOfTheHourLeadsWhateverTheAnswer() {
    val habit = candidates + HomeOrder.Candidate("habit:SZA", "Your evenings", "SZA", "Kill Bill, Snooze")
    val got = parse("""{"order":[1,2,3,4],"line":"You usually have SZA on around now."}""", habit)
    assertEquals("habit:SZA", got.lead)
    assertNotNull(got.line)
    assertTrue("4. FIRST [habit]" in HomeOrder.prompt(emptyList(), listening, emptyList(), habit, emptyMap()))
  }

  @Test
  fun countsWrittenOutAreHeldToTheFactsToo() {
    assertEquals("You've played Dive five times this week.", parse("""{"order":[1,2,3],"line":"you've played Dive five times this week"}""").line)
    assertNull(parse("""{"order":[1,2,3],"line":"You've played Dive four times this week."}""").line)
  }

  // Seen on a phone: six rows, a name twice and a count written out.
  @Test
  fun refusesALongOrRepeatingLine() {
    assertNull(parse("""{"order":[1,2,3],"line":"Olivia Dean is ready for you since you played Olivia Dean 9 times."}""").line)
    assertNull(parse("""{"order":[1,2,3],"line":"You played Olivia Dean and then Olivia Dean 9 times."}""").line)
    assertNull(parse("""{"order":[1,2,3],"line":"You've played Olivia Dean twenty times this week."}""").line)
  }

  @Test
  fun refusesMoreThanTheLogShows() {
    for (line in listOf("You play Olivia Dean every afternoon.", "You played Olivia Dean today.", "Olivia Dean is your go to on Fridays."))
      assertNull(parse("{\"order\":[1,2,3],\"line\":\"$line\"}").line, line)
  }

  // Seen from the model: a real number, but the streak's or the week's, not the artist's.
  @Test
  fun aNumberHasToBeAboutWhatTheLineNames() {
    val facts = listOf("Songs played in the last 7 days: 6", "Most played artist this week: Olivia Dean, 14 plays", "Also played a lot this week: Raye, 9 plays", "Days in a row they've listened: 5")
    fun line(text: String) = HomeOrder.parse("{\"order\":[1,2,3],\"line\":\"$text\"}", facts, candidates).line
    assertNotNull(line("You've played Olivia Dean 14 times this week."))
    for (wrong in listOf("You've played Olivia Dean 6 times this week.", "You've played Olivia Dean 9 times this week.", "You've played Olivia Dean 5 days running.", "You've played Olivia Dean five days running."))
      assertNull(line(wrong), wrong)
  }

  @Test
  fun theTimeOfDayIsTheFactsOwn() {
    val facts = listOf("What they usually play in the afternoon: Olivia Dean")
    fun line(text: String) = HomeOrder.parse("{\"order\":[1,2,3],\"line\":\"$text\"}", facts, candidates).line
    assertNotNull(line("You usually play Olivia Dean in the afternoon."))
    assertNull(line("You usually play Olivia Dean in the morning."))
  }

  @Test
  fun titlesAreGivenAsTheyreSaid() {
    assertEquals("On repeat this week: \"Enchanted\" by Taylor Swift, 5 plays", HomeOrder.spoken("On repeat this week: \"Enchanted (Taylor's Version)\" by Taylor Swift, 5 plays"))
    assertEquals("Dive", HomeOrder.spoken("Dive"))
    assertEquals("(I Can't Get No) Satisfaction", HomeOrder.spoken("(I Can't Get No) Satisfaction"))
  }

  @Test
  fun nonsenseGivesNothing() {
    for (raw in listOf(null, "", "1, 2, 3", "{}", "[]")) assertEquals(HomeOrder.Arranged(null, null, null), parse(raw))
  }
}
