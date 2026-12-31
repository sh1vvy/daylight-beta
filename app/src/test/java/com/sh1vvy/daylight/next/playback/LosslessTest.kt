// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import com.sh1vvy.daylight.core.MusicProvider
import com.sh1vvy.daylight.core.PlayableStream
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer

class LosslessTest {
  private val client = OkHttpClient()
  private val song =
    Track("youtube", "dQw4w9WgXcQ", "Song", "Artist", "https://art", 200_000, TrackProvenance.MUSIC_CATALOG_AUDIO, "MPREb_x", "Album")

  private fun flacBytes(rate: Int, channels: Int, depth: Int, seconds: Int): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("fLaC".toByteArray())
    out.write(byteArrayOf(0x80.toByte(), 0, 0, 34))
    out.write(byteArrayOf(0x10, 0, 0x10, 0, 0, 0, 0, 0, 0, 0))
    val samples = rate.toLong() * seconds
    val packed = (rate.toLong() shl 44) or ((channels - 1).toLong() shl 41) or ((depth - 1).toLong() shl 36) or samples
    for (shift in 56 downTo 0 step 8) out.write(((packed ushr shift) and 0xFF).toInt())
    out.write(ByteArray(16) { (it + depth).toByte() })
    out.write(ByteArray(128))
    return out.toByteArray()
  }

  private val youtube =
    object : MusicProvider {
      override val id = "youtube"

      override suspend fun search(query: String) = emptyList<Track>()

      override suspend fun resolve(track: Track, refresh: Boolean) =
        PlayableStream("https://rr1.googlevideo.com/videoplayback?itag=251", mimeType = "audio/webm", bitrate = 160_000)
    }

  @Test
  fun installingFirstAddonTurnsOnLosslessAndRemovingLastResetsToStandard() = runBlocking {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setBody("""{"daylight":1,"id":"tone","name":"Test tone","version":"1"}"""))
      server.start()
      var saved = SoundState()
      val sound = Sound(client, SoundState(), save = { saved = it }, metered = { false })
      assertNull(sound.install(server.url("/").toString().replace("localhost", "127.0.0.1")))
      assertEquals(SoundTier.LOSSLESS, sound.state.value.tier)
      assertTrue(sound.state.value.lossless)
      assertEquals(1, saved.addons.size)
      sound.setTier(SoundTier.HI_RES)
      assertEquals(SoundTier.HI_RES, sound.state.value.tier)
      sound.remove("tone")
      assertEquals(SoundTier.STANDARD, sound.state.value.tier)
      assertFalse(sound.state.value.lossless)
    }
  }

  @Test
  fun checksMatchAndProbesRealFlacHeaderBeforeChoosing() = runBlocking {
    MockWebServer().use { server ->
      server.start()
      val flacUrl = server.url("/audio/song.flac").toString().replace("localhost", "127.0.0.1")
      server.enqueue(MockResponse().setBody("""{"daylight":1,"id":"tone","name":"Test tone","version":"1"}"""))
      server.enqueue(MockResponse().setBody("""{"id":"m1","title":"Song","artists":["Artist"],"durationMs":200000,"qualities":["cd","hi_res","max"]}"""))
      server.enqueue(MockResponse().setBody("""{"url":"$flacUrl","codec":"flac","bitDepth":24,"sampleRateHz":96000}"""))
      val bytes = flacBytes(96_000, 2, 24, 200)
      server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(bytes)))

      var metered = false
      val sound = Sound(client, SoundState(), save = {}, metered = { metered })
      assertNull(sound.install(server.url("/").toString().replace("localhost", "127.0.0.1")))
      sound.setTier(SoundTier.HI_RES)

      // Streaming on a metered connection stays on YouTube without asking the add-on.
      metered = true
      assertNull(sound.choose(song, Sound.Purpose.STREAM))

      // On Wi-Fi (or for downloads), it checks the match and reads the FLAC STREAMINFO block.
      metered = false
      val choice = assertNotNull(sound.choose(song, Sound.Purpose.STREAM))
      assertEquals("Hi-Res Lossless · 24-bit/96 kHz", choice.header.label)
      assertEquals("addon:tone:m1:18191a1b1c1d1e1f2021222324252627", choice.identity)
    }
  }

  @Test
  fun aStartedLosslessDownloadFailsInsteadOfMixingWithYouTube() = runBlocking<Unit> {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setBody("""{"daylight":1,"id":"tone","name":"Test tone","version":"1"}"""))
      server.enqueue(MockResponse().setResponseCode(503))
      server.start()

      val sound = Sound(client, SoundState(), save = {}, metered = { false })
      assertNull(sound.install(server.url("/").toString().replace("localhost", "127.0.0.1")))

      val freshDownload = ChoosingProvider(youtube, sound, startedLossless = { false })
      assertEquals("audio/webm", freshDownload.resolve(song, false).mimeType)

      server.enqueue(MockResponse().setResponseCode(503))
      val halfDownloadedLossless = ChoosingProvider(youtube, sound, startedLossless = { true })
      assertFailsWith<IOException> { halfDownloadedLossless.resolve(song, true) }
    }
  }
}
