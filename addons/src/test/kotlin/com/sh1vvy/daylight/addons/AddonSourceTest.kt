// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.addons

import com.sh1vvy.daylight.addons.AddonFailure.Kind
import com.sh1vvy.daylight.core.LosslessMatch
import com.sh1vvy.daylight.core.LosslessQuality
import com.sh1vvy.daylight.core.LosslessQuery
import com.sh1vvy.daylight.core.StreamDelivery
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class AddonSourceTest {
  private object NoHost : AddonHost {
    override suspend fun request(request: String) = """{"status":404,"headers":{},"body":""}"""

    override suspend fun read(key: String): String? = null

    override suspend fun write(key: String, value: String?) {}

    override suspend fun credential(name: String): String? = null

    override fun log(message: String) {}
  }

  private val query =
    LosslessQuery(
      title = "Kesariya",
      artists = listOf("Pritam", "Arijit Singh"),
      durationMs = 268_000,
      quality = LosslessQuality.HI_RES,
    )

  private fun contract(block: () -> Unit) = assertEquals(Kind.CONTRACT, assertFailsWith<AddonFailure> { block() }.kind)

  @Test
  fun aScriptAnswersThroughTheWholeChain() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        """daylight.register({
          match: async (q) => q.artists.includes("Arijit Singh") && q.quality === "hi_res" && q.isrc === null
            ? { id: "t-42", title: q.title, artists: ["Arijit Singh"], durationMs: 268400, qualities: ["cd", "hi_res", "dolby"] }
            : null,
          stream: async ({ id, quality }) => ({
            url: "https://cdn.music.test/" + id + ".flac?q=" + quality,
            codec: "flac", bitDepth: 24, sampleRateHz: 96000, headers: { "X-Session": "abc" },
          }),
        });""",
        NoHost,
      )
    val source = AddonSource("test", engine)
    val match = assertNotNull(source.match(query))
    assertEquals(LosslessMatch("t-42", "Kesariya", listOf("Arijit Singh"), durationMs = 268_400, qualities = setOf(LosslessQuality.CD, LosslessQuality.HI_RES)), match)
    val stream = assertNotNull(source.stream(match.id, LosslessQuality.HI_RES))
    assertEquals("https://cdn.music.test/t-42.flac?q=hi_res", stream.url)
    assertEquals(StreamDelivery.FILE, stream.delivery)
    assertEquals("audio/flac", stream.mimeType)
    assertEquals(24, stream.bitDepth)
    assertEquals(96_000, stream.sampleRateHz)
    assertEquals(mapOf("X-Session" to "abc"), stream.headers)
    assertNull(source.match(query.copy(artists = listOf("Someone Else"))))
    engine.close()
  }

  @Test
  fun aMatchMustSayWhatItFound() {
    assertNull(AddonJson.match("null"))
    contract { AddonJson.match("""{"title":"Kesariya","artists":["Arijit Singh"]}""") }
    contract { AddonJson.match("""{"id":"1","title":"Kesariya","artists":[]}""") }
    contract { AddonJson.match("""{"id":"1","title":"Kesariya","artists":["Arijit Singh"],"durationMs":-5}""") }
    contract { AddonJson.match("""{"id":"1","title":"Kesariya","artists":["Arijit Singh"],"durationMs":"long"}""") }
    contract { AddonJson.match("""["not", "an", "object"]""") }
  }

  @Test
  fun encryptedStreamsAreRefused() {
    contract { AddonJson.stream("""{"url":"https://a.test/x.mp4","codec":"flac","drm":{"type":"widevine"}}""") }
    contract { AddonJson.stream("""{"url":"https://a.test/x.mpd","delivery":"dash","codec":"flac","licenseUrl":"https://a.test/l"}""") }
  }

  @Test
  fun onlyLosslessOverHttps() {
    contract { AddonJson.stream("""{"url":"http://a.test/x.flac","codec":"flac"}""") }
    contract { AddonJson.stream("""{"url":"https://a.test/x.mp3","codec":"mp3"}""") }
    contract { AddonJson.stream("""{"url":"https://a.test/x.flac","codec":"flac","mimeType":"audio/mpeg"}""") }
    contract { AddonJson.stream("""{"url":"https://a.test/x.flac","codec":"flac","delivery":"torrent"}""") }
  }

  @Test
  fun aStreamPastItsExpiryIsRefused() {
    contract { AddonJson.stream("""{"url":"https://a.test/x.flac","codec":"flac","expiresAt":1000}""", nowMs = 2_000) }
    assertEquals(5_000, AddonJson.stream("""{"url":"https://a.test/x.flac","codec":"flac","expiresAt":5000}""", nowMs = 2_000)?.expiresAtMs)
  }

  @Test
  fun manifestsGetTheirOwnTypes() {
    assertEquals("application/dash+xml", AddonJson.stream("""{"url":"https://a.test/x.mpd","delivery":"dash","codec":"flac"}""")?.mimeType)
    assertEquals("audio/mp4", AddonJson.stream("""{"url":"https://a.test/x.m4a","codec":"alac"}""")?.mimeType)
    contract { AddonJson.stream("""{"url":"https://a.test/x.flac","codec":"flac","headers":{"X-Count":3}}""") }
  }
}
