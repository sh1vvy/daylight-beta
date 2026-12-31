// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class YouTubeProviderTest {
  @Test
  fun unknownDimensionsStillUseFullResolutionArtwork() {
    val low =
      org.schabi.newpipe.extractor.Image(
        "https://example.invalid/tiny",
        -1,
        -1,
        org.schabi.newpipe.extractor.Image.ResolutionLevel.LOW,
      )
    val high =
      org.schabi.newpipe.extractor.Image(
        "https://example.invalid/cover",
        -1,
        -1,
        org.schabi.newpipe.extractor.Image.ResolutionLevel.HIGH,
      )
    assertEquals(high.url, YouTubeProvider.bestArtwork(listOf(low, high)))
    assertEquals(high.url, YouTubeProvider.bestArtwork(listOf(high, low)))
  }

  @Test
  fun stableIdentityDoesNotIncludeTransientQueryParameters() {
    assertEquals(
      "jNQXAC9IVRw",
      YouTubeProvider.sourceId("https://music.youtube.com/watch?v=jNQXAC9IVRw&list=ignored"),
    )
    assertEquals("jNQXAC9IVRw", YouTubeProvider.sourceId("https://youtu.be/jNQXAC9IVRw"))
    assertNull(YouTubeProvider.sourceId("https://music.youtube.com/watch?v=invalid"))
  }

  @Test
  fun liveTypoFindsACanonicalBestMatch() = runBlocking {
    assumeTrue("Explicit network smoke test only", System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val response = YouTubeProvider().searchDetailed("talyor swfit blnak spcae")
    val ranked =
      com.sh1vvy.daylight.core.SearchMatcher.rank(
        response.correctedQuery ?: "talyor swfit blnak spcae",
        response.tracks,
      )
    assertTrue(
      ranked.bestMatch?.title?.contains("Blank Space", ignoreCase = true) == true,
      "No canonical best match: $response",
    )
    assertTrue(ranked.bestMatch!!.artist.contains("Taylor", ignoreCase = true))
  }

  @Test
  fun liveCatalogAndStreamCanBeResolved() = runBlocking {
    assumeTrue("Explicit network smoke test only", System.getenv("DAYLIGHT_LIVE_PROVIDER") == "1")
    val provider = YouTubeProvider()
    val tracks = provider.search("Daft Punk Instant Crush")
    assertTrue(tracks.isNotEmpty(), "Live search has no results")
    val stream = provider.resolve(tracks.first())
    assertTrue(stream.url.startsWith("https://"))
    val client = okhttp3.OkHttpClient()
    val request = okhttp3.Request.Builder().url(stream.url).header("Range", "bytes=0-1023")
    stream.headers.forEach { (k, v) -> request.header(k, v) }
    client.newCall(request.build()).execute().use { response ->
      assertTrue(response.isSuccessful, "Audio stream HTTP ${response.code}")
      assertTrue(response.body!!.byteStream().read() >= 0)
    }
  }
}
