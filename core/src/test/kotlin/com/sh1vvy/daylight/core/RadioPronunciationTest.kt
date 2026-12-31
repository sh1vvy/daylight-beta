// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.Test
import kotlin.test.assertEquals

class RadioPronunciationTest {

  @Test
  fun fixesWishListSzaAndXxxTentacion() {
    assertEquals(
      "Good morning, you're listening to Pop Radio on daylight FM, starting off with Wish List by Taylor Swift.",
      RadioPronunciation.spoken(
        "Good morning, you're listening to Pop Radio on daylight fm, starting off with Wi\$h Li\$t by Taylor Swift."
      ),
    )
    assertEquals(
      "That was Wishlist by Taylor Swift, and up next is Sizza.",
      RadioPronunciation.spoken("That was Wi\$hli\$t by Taylor Swift, and up next is SZA."),
    )
    assertEquals(
      "Here is Ex Ex Ex Tentah-see-ohn with Moonlight.",
      RadioPronunciation.spoken("Here is XXXTentacion with Moonlight."),
    )
    assertEquals(
      "Here is Ex Ex Ex Tentah-see-ohn with Sad.",
      RadioPronunciation.spoken("Here is XXXTENTACION with SAD."),
    )
  }

  @Test
  fun generalizesStylizedDollarExclamationAndDigitsInWords() {
    assertEquals(
      "Up next, Kesha, Joey Badass, Ty Dolla Sign, A-Sap Rocky, and Suicideboys.",
      RadioPronunciation.spoken("Up next, Ke\$ha, Joey Bada\$\$, Ty Dolla \$ign, A\$AP Rocky, and \$uicideboy\$."),
    )
    assertEquals(
      "Playing Cash Money and Mister Brightside, while keeping $100 intact.",
      RadioPronunciation.spoken("Playing CA\$H Money and Mi\$ter Brightside, while keeping $100 intact."),
    )
    assertEquals(
      "Here is Pink, Feen by Travis Scott, and Panic at the Disco.",
      RadioPronunciation.spoken("Here is P!nk, FE!N by Travi\$ Scott, and Panic! at the Disco."),
    )
  }

  @Test
  fun fixesStageNamesInitialismsAndGlobalArtists() {
    assertEquals(
      "From Black and Tupac to deadmouse, Churches, and Division.",
      RadioPronunciation.spoken("From 6LACK and 2Pac to deadmau5, CHVRCHES, and dvsn."),
    )
    assertEquals(
      "Lay-vay, Shah-day, Bohn Ee-vair, Chapel Roan, Bee-buh-doo-bee, and Roh-sah-lee-ah.",
      RadioPronunciation.spoken("Laufey, Sade, Bon Iver, Chappell Roan, beabadoobee, and Rosalía."),
    )
    assertEquals(
      "Charlie X C X, Rizza, Jizza, M F Doom, and A C D C.",
      RadioPronunciation.spoken("Charli xcx, RZA, GZA, MF DOOM, and AC/DC."),
    )
  }

  @Test
  fun cleansClutterTagsFeaturesAndRomanNumerals() {
    assertEquals(
      "Starting with Luther, with Sizza, by Kendrick Lamar.",
      RadioPronunciation.spoken("Starting with \"Luther (with SZA) (Official Audio)\" by Kendrick Lamar."),
    )
    assertEquals(
      "Next up is Part 2 from Volume 4 featuring Sizza and Saint Vincent.",
      RadioPronunciation.spoken("Next up is Pt. II from Vol. IV feat. SZA & St. Vincent [Official Music Video]."),
    )
    assertEquals(
      "It's 12:35 pm and a cloudy 24 degrees outside on daylight FM.",
      RadioPronunciation.spoken("It's 12:35 pm and a cloudy 24° outside on daylight fm."),
    )
  }
}
