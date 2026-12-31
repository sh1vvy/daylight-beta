// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerHostTest {
  @Test
  fun flingsDecideTheDockRegardlessOfPosition() {
    assertEquals(0f, dockTarget(1f, .95f, 1500f))
    assertEquals(1f, dockTarget(0f, .05f, -1500f))
  }

  @Test
  fun slowDragsOpenPastAQuarterAndCloseBelowThreeQuarters() {
    assertEquals(1f, dockTarget(0f, .3f, 0f))
    assertEquals(0f, dockTarget(0f, .2f, 0f))
    assertEquals(1f, dockTarget(1f, .8f, 0f))
    assertEquals(0f, dockTarget(1f, .6f, 0f))
  }

  @Test
  fun googleArtworkIsRequestedAtTheAskedSizeAndOtherHostsAreLeftAlone() {
    val small = "https://yt3.googleusercontent.com/abc=w120-h120-l90-rj"
    assertEquals("https://yt3.googleusercontent.com/abc=w1400-h1400-l90-rj", artworkAt(small, 1400))
    val other = "https://i.ytimg.com/vi/abc/hqdefault.jpg"
    assertEquals(other, artworkAt(other, 1400))
    assertEquals(null, artworkAt(null, 1400))
  }

  @Test
  fun artworkRequestsRoundUpToSharedSizesAndStopAtTheServerMaximum() {
    assertEquals(256, artworkRequestPx(88))
    assertEquals(512, artworkRequestPx(300))
    assertEquals(LARGE_ARTWORK_PX, artworkRequestPx(1440))
  }
}
