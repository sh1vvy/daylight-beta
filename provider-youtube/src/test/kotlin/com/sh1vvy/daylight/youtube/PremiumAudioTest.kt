// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import kotlin.test.*

class PremiumAudioTest {
  private fun player(status: String = "OK", vararg formats: String) =
    CatalogJson.parse(
      """{"playabilityStatus":{"status":"$status"},"streamingData":{"adaptiveFormats":[${formats.joinToString(",")}]}}"""
    )

  private fun opus(itag: Int, average: Int, extra: String = "\"url\":\"https://rr.test/$itag\"") =
    """{"itag":$itag,"mimeType":"audio/webm; codecs=\"opus\"","bitrate":${average + 4000},"averageBitrate":$average,$extra}"""

  @Test
  fun takesTheBestOpusAboveTheFreeStream() {
    val best =
      PremiumAudio.best(
        player(
          "OK",
          opus(251, 135_000),
          opus(774, 257_000),
          """{"itag":141,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":256000,"url":"https://rr.test/141"}""",
        )
      )
    assertEquals(774, best?.itag)
    assertEquals(257_000, best?.bitrate)
    assertEquals("audio/webm", best?.mimeType)
  }

  @Test
  fun aFreeAccountLeavesPlaybackOnTheFreeStream() {
    assertNull(PremiumAudio.best(player("OK", opus(251, 135_000), opus(250, 70_000))))
  }

  @Test
  fun nothingWhenTheSongCantPlayOrIsADub() {
    assertNull(PremiumAudio.best(player("LOGIN_REQUIRED", opus(774, 257_000))))
    assertNull(PremiumAudio.best(player("OK", opus(774, 257_000, "\"url\":\"https://rr.test/x\",\"audioTrack\":{\"audioIsDefault\":false}"))))
  }

  @Test
  fun readsAScrambledUrl() {
    val format = PremiumAudio.best(player("OK", opus(774, 257_000, "\"signatureCipher\":\"s=AB%3DC&sp=sig&url=https%3A%2F%2Frr.test%2Fv%3Fa%3D1\"")))
    assertNull(format?.url)
    assertEquals(PremiumAudio.Cipher("AB=C", "sig", "https://rr.test/v?a=1"), PremiumAudio.cipher(format?.cipher.orEmpty()))
    assertNull(PremiumAudio.cipher("s=AB&url=http%3A%2F%2Frr.test"))
  }

  @Test
  fun putsTheSolvedValuesIntoTheUrl() {
    val cipher = PremiumAudio.Cipher("AB=C", "sig", "https://rr.test/v?itag=774&n=ab%2Dc&x=1")
    assertEquals("ab-c", PremiumAudio.n(cipher.url))
    assertEquals(
      "https://rr.test/v?itag=774&n=xy%2Bz&x=1&sig=S%2F1",
      PremiumAudio.unscrambled(cipher.url, cipher, StreamSolver.Solved("S/1", "xy+z")),
    )
    // Half solved is no use: googlevideo refuses or throttles it.
    assertNull(PremiumAudio.unscrambled(cipher.url, cipher, StreamSolver.Solved("S", null)))
    assertNull(PremiumAudio.unscrambled(cipher.url, cipher, StreamSolver.Solved(null, "n")))
    assertEquals("https://rr.test/v?itag=774", PremiumAudio.unscrambled("https://rr.test/v?itag=774", null, StreamSolver.Solved(null, null)))
  }

  @Test
  fun readsThePlayersSignatureTimestamp() {
    assertEquals(20752, StreamSolver.signatureTimestamp("x={signatureTimestamp:20752,y:1}"))
    assertNull(StreamSolver.signatureTimestamp("nothing here"))
  }
}
