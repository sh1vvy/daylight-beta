// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.next

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.ArtistRepository
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArtistRepositoryTest {
  @Test
  fun artworkStartsAlongsideProfileAndIsReusedForTheNextOpen() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val cacheName = "parallel-artist-${UUID.randomUUID()}"
    val started = kotlinx.coroutines.CompletableDeferred<Unit>()
    var visualReads = 0
    val visuals =
      ArtistVisuals(
        "https://example.invalid/still",
        sourceUrl = "https://music.apple.com/us/artist/1",
      )
    val catalog =
      object : ArtistCatalog {
        override suspend fun searchArtists(query: String) = emptyList<CatalogCard>()

        override suspend fun profile(id: String, name: String): ArtistProfile {
          started.await()
          return ArtistProfile(id, name)
        }

        override suspend fun visuals(name: String): ArtistVisuals {
          visualReads++
          started.complete(Unit)
          return visuals
        }
      }
    try {
      val repo = ArtistRepository(context, catalog, cacheName)
      kotlinx.coroutines.withTimeout(3_000) {
        assertEquals(visuals, repo.load("first", "An Artist", {}).visuals)
        assertEquals(visuals, repo.load("second", "An Artist", {}).visuals)
      }
      assertEquals(1, visualReads)
    } finally {
      File(context.cacheDir, cacheName).deleteRecursively()
    }
  }

  private class Catalog : ArtistCatalog {
    var failed = false
    var reads = 0

    override suspend fun searchArtists(query: String) = emptyList<CatalogCard>()

    override suspend fun profile(id: String, name: String): ArtistProfile {
      reads++
      if (failed) throw IOException("Offline")
      return ArtistProfile(
        id,
        name,
        tracks = listOf(Track("youtube", "abcdefghijk", "A song", name)),
      )
    }

    override suspend fun visuals(name: String): ArtistVisuals? = null
  }

  @Test
  fun metadataSurvivesRepositoryRestartAndOfflineRefreshWithoutGrowingUnbounded() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val cacheName = "artist-test-${UUID.randomUUID()}"
    val directory = File(context.cacheDir, cacheName)
    try {
      val catalog = Catalog()
      val first = ArtistRepository(context, catalog, cacheName)
      val updates = mutableListOf<ArtistProfile>()
      val profile = first.load("artist-0", "An artist", updates::add)
      assertEquals(profile, updates.last())
      val restarted = ArtistRepository(context, catalog, cacheName)
      assertEquals(profile, restarted.cached("artist-0"))
      assertEquals(profile, restarted.load("artist-0", "An artist", {}))
      assertEquals(1, catalog.reads)
      directory.listFiles()!!.forEach {
        it.setLastModified(System.currentTimeMillis() - 7 * 60 * 60_000)
      }
      catalog.failed = true
      assertEquals(profile, restarted.load("artist-0", "An artist", {}))
      assertEquals(2, catalog.reads)
      catalog.failed = false
      repeat(27) { restarted.load("artist-${it + 1}", "Artist ${it + 1}", {}) }
      assertEquals(24, directory.listFiles()!!.count { it.extension == "json" })
    } finally {
      directory.deleteRecursively()
    }
  }
}
