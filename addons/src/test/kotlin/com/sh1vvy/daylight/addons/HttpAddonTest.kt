// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.addons

import com.sh1vvy.daylight.core.LosslessQuality
import com.sh1vvy.daylight.core.LosslessQuery
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class HttpAddonTest {
  private val client = OkHttpClient()

  @Test
  fun onlyHttpsOrThisPhone() {
    assertEquals("https://addon.example/flac/", HttpAddon.base("https://addon.example/flac/manifest.json").toString())
    assertEquals("https://addon.example/", HttpAddon.base(" https://addon.example ").toString())
    assertEquals("http://127.0.0.1:8787/", HttpAddon.base("http://127.0.0.1:8787").toString())
    assertNull(HttpAddon.base("http://addon.example/"))
    assertNull(HttpAddon.base("https://user:pw@addon.example/"))
    assertNull(HttpAddon.base("https://addon.example/?key=1"))
  }

  @Test
  fun installsMatchesAndStreams() = runBlocking {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setBody("""{"daylight":1,"id":"tone","name":"Test tone","version":"1"}"""))
      server.enqueue(MockResponse().setBody("""{"id":"m1","title":"Song","artists":["Artist"],"durationMs":200000,"qualities":["cd","max"]}"""))
      server.enqueue(MockResponse().setBody("""{"url":"http://127.0.0.1:8787/a.flac","codec":"flac","bitDepth":24,"sampleRateHz":96000}"""))
      server.start()
      val manifest = HttpAddon.install(server.url("/").toString().replace("localhost", "127.0.0.1"), client)
      assertEquals("tone", manifest.id)
      assertEquals("/manifest.json", server.takeRequest().path)
      val addon = HttpAddon(manifest, client)
      val match = addon.match(LosslessQuery("Song", listOf("Artist"), durationMs = 200_000))!!
      assertEquals("m1", match.id)
      val asked = server.takeRequest()
      assertEquals("/match", asked.path)
      assertTrue(asked.body.readUtf8().contains("\"title\":\"Song\""))
      val stream = addon.stream("m1", LosslessQuality.MAX)!!
      assertEquals(24, stream.bitDepth)
      assertEquals("/stream", server.takeRequest().path)
    }
  }

  @Test
  fun notADaylightAddon() = runBlocking {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setBody("""{"name":"something else"}"""))
      server.start()
      val failure = assertFailsWith<AddonFailure> { HttpAddon.install(server.url("/").toString().replace("localhost", "127.0.0.1"), client) }
      assertEquals("That isn't a Daylight add-on", failure.message)
    }
  }

  @Test
  fun aMissIsNull() = runBlocking {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setResponseCode(404))
      server.start()
      val addon = HttpAddon(AddonManifest("t", "T", "1", "", server.url("/").toString()), client)
      assertNull(addon.match(LosslessQuery("Song", listOf("Artist"))))
    }
  }

  @Test
  fun installsAndStreamsFromResourceSearchAndStreamAddon() = runBlocking {
    val searchBody =
      """
      {
        "tracks": [
          {"id": "200775458", "title": "Dive", "artist": "Olivia Dean", "album": "Messy", "duration": 200, "audioQuality": "24-bit / 96 kHz"},
          {"id": "302561213", "title": "Dive", "artist": "Olivia Dean", "album": "Live At Eventim Apollo", "duration": 268, "audioQuality": "24-bit / 44.1 kHz"},
          {"id": "203118415", "title": "Dive", "artist": "Olivia Dean", "album": "Messy", "duration": 200, "audioQuality": "16-bit / 44.1 kHz"}
        ]
      }
      """.trimIndent()
    MockWebServer().use { server ->
      server.enqueue(
        MockResponse().setBody(
          """{"id":"dev.bitperfect.qobuz.de.personal","name":"Qobuz [Heisenbergg]","version":"1.0.0-de","resources":["search","stream"],"allowDownloads":1}"""
        )
      )
      server.enqueue(MockResponse().setBody(searchBody))
      server.enqueue(
        MockResponse().setBody(
          """{"url":"https://streaming-qobuz-std.akamaized.net/file?eid=203118415","format":"flac","codec":"flac","container":"flac","quality":"Qobuz FLAC · 16-bit · 44.1 kHz","mimeType":"audio/flac","encrypted":false,"sampleRate":44100,"bitDepth":16}"""
        )
      )
      server.enqueue(MockResponse().setBody(searchBody))
      server.enqueue(
        MockResponse().setBody(
          """{"url":"https://streaming-qobuz-std.akamaized.net/file?eid=200775458","format":"flac","codec":"flac","container":"flac","quality":"Qobuz FLAC · 24-bit · 96 kHz","mimeType":"audio/flac","encrypted":false,"sampleRate":96000,"bitDepth":24}"""
        )
      )
      server.start()
      val baseUrl = server.url("/qobuz-de/a/token/manifest.json").toString().replace("localhost", "127.0.0.1")
      val manifest = HttpAddon.install(baseUrl, client)
      assertEquals("dev.bitperfect.qobuz.de.personal", manifest.id)
      assertEquals(AddonManifest.Protocol.RESOURCE, manifest.protocol)
      assertEquals("/qobuz-de/a/token/manifest.json", server.takeRequest().path)

      val addon = HttpAddon(manifest, client)

      // Lossless (CD ceiling 16-bit / 48 kHz) picks the 16-bit / 44.1 kHz release.
      val cdMatch = assertNotNull(addon.match(LosslessQuery("Dive", listOf("Olivia Dean"), album = "Messy", durationMs = 200_000, quality = LosslessQuality.CD, maxSampleRateHz = 48_000, maxBitDepth = 16)))
      assertEquals("203118415", cdMatch.id)
      assertEquals("/qobuz-de/a/token/search?q=Dive%20Olivia%20Dean", server.takeRequest().path)
      val cdStream = assertNotNull(addon.stream(cdMatch.id, LosslessQuality.CD))
      assertEquals(16, cdStream.bitDepth)
      assertEquals(44_100, cdStream.sampleRateHz)
      assertEquals("/qobuz-de/a/token/stream/203118415?quality=LOSSLESS", server.takeRequest().path)

      // Hi-Res (MAX ceiling 24-bit / 192 kHz) picks the 24-bit / 96 kHz release.
      val hiResMatch = assertNotNull(addon.match(LosslessQuery("Dive", listOf("Olivia Dean"), album = "Messy", durationMs = 200_000, quality = LosslessQuality.MAX, maxSampleRateHz = 192_000, maxBitDepth = 24)))
      assertEquals("200775458", hiResMatch.id)
      server.takeRequest()
      val hiResStream = assertNotNull(addon.stream(hiResMatch.id, LosslessQuality.MAX))
      assertEquals(24, hiResStream.bitDepth)
      assertEquals(96_000, hiResStream.sampleRateHz)
      assertEquals("/qobuz-de/a/token/stream/200775458?quality=HI_RES", server.takeRequest().path)
    }
  }
}
