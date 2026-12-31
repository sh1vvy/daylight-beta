// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import kotlin.test.*

class AppleAlbumMotionTest {
  private fun page(json: String) = """<html><script type="application/json" id="serialized-server-data">$json</script></html>"""

  @Test
  fun readsTheSquareMotionCoverFromApplesMediaHostOnly() {
    val good = page("""[{"data":{"sections":[{"items":[{"videoArtwork":{"dictionary":{"motionDetailSquare":{"video":"https://mvod.itunes.apple.com/itunes-assets/HLSMusic/x/P1_default.m3u8"}}}}]}]}}]""")
    assertEquals("https://mvod.itunes.apple.com/itunes-assets/HLSMusic/x/P1_default.m3u8", AppleAlbumMotion.motion(good))
    val elsewhere = page("""[{"videoArtwork":{"dictionary":{"motionDetailSquare":{"video":"https://example.com/a.m3u8"}}}}]""")
    assertNull(AppleAlbumMotion.motion(elsewhere))
    assertNull(AppleAlbumMotion.motion(page("""[{"videoArtwork":null}]""")))
  }

  @Test
  fun albumTitlesCompareWithoutPackaging() {
    assertEquals(AppleAlbumMotion.fold("After Hours"), AppleAlbumMotion.fold("After Hours - Single"))
    assertNotEquals(AppleAlbumMotion.fold("After Hours"), AppleAlbumMotion.fold("Dawn FM"))
  }
}
