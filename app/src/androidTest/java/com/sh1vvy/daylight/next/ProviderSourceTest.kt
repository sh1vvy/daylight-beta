// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.playback.*
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ProviderSourceTest {
  @Test
  fun expiredUrlRefreshesOnceWithoutLosingRangeOrHeaders() {
    val refreshes = mutableListOf<Boolean>()
    val resolved = mutableListOf<Track>()
    val song =
      Track(
        "youtube",
        "12345678901",
        "Canonical song",
        "Canonical artist",
        "https://example.invalid/album.jpg",
        240_000,
        TrackProvenance.MUSIC_CATALOG_AUDIO,
        "MPREalbum",
        "Canonical album",
      )
    val registry = MusicSourceRegistry().apply { register(song) }
    val provider =
      object : MusicProvider {
        override val id = "youtube"

        override suspend fun search(query: String) = emptyList<Track>()

        override suspend fun resolve(track: Track, refresh: Boolean): PlayableStream {
          refreshes += refresh
          resolved += track
          return PlayableStream(
            "https://example.invalid/audio?attempt=${refreshes.size}",
            mapOf("X-Provider" to "required"),
          )
        }
      }
    val opened = mutableListOf<DataSpec>()
    val upstream =
      object : DataSource {
        override fun addTransferListener(listener: TransferListener) {}

        override fun getUri(): Uri? = opened.lastOrNull()?.uri

        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1

        override fun close() {}

        override fun open(dataSpec: DataSpec): Long {
          opened += dataSpec
          if (opened.size == 1)
            throw HttpDataSource.InvalidResponseCodeException(
              403,
              "Expired",
              null,
              emptyMap(),
              dataSpec,
              byteArrayOf(),
            )
          return 123
        }
      }
    val source = MusicSourceGuard(ProviderDataSource(upstream, provider, registry), registry)
    val spec =
      DataSpec.Builder()
        .setUri("daylight://youtube/12345678901")
        .setPosition(4_096)
        .setLength(512)
        .setKey("youtube:12345678901")
        .setHttpRequestHeaders(mapOf("X-Client" to "retained"))
        .build()
    assertEquals(123, source.open(spec))
    assertEquals(listOf(false, true), refreshes)
    assertEquals(listOf(song, song), resolved)
    opened.forEach {
      assertEquals(4_096, it.position)
      assertEquals(512, it.length)
      assertEquals(spec.key, it.key)
      assertEquals("required", it.httpRequestHeaders["X-Provider"])
      assertEquals("retained", it.httpRequestHeaders["X-Client"])
    }
  }

  @Test
  fun legacyVideoBytesCannotBypassProofThroughACompletedCacheHit() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val directory = File(context.cacheDir, "source-guard-${System.nanoTime()}")
    val database = StandaloneDatabaseProvider(context)
    val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
    val key = "youtube:12345678901"
    val bytes = byteArrayOf(1, 2, 3, 4)
    var networkOpened = false
    val network =
      object : DataSource {
        override fun addTransferListener(listener: TransferListener) {}

        override fun getUri(): Uri? = null

        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1

        override fun close() {}

        override fun open(dataSpec: DataSpec): Long {
          networkOpened = true
          throw IOException("This test must use cached bytes")
        }
      }
    val spec =
      DataSpec.Builder()
        .setUri("daylight://youtube/12345678901")
        .setKey(key)
        .setLength(bytes.size.toLong())
        .build()
    try {
      val hole = cache.startReadWrite(key, 0, bytes.size.toLong())
      try {
        val file = cache.startFile(key, 0, bytes.size.toLong())
        file.writeBytes(bytes)
        cache.commitFile(file, bytes.size.toLong())
      } finally {
        cache.releaseHoleSpan(hole)
      }
      val cached =
        CacheDataSource.Factory()
          .setCache(cache)
          .setUpstreamDataSourceFactory { network }
          .createDataSource()
      // Establish that the legacy buffer really can satisfy this request without the provider.
      assertEquals(bytes.size.toLong(), cached.open(spec))
      val actual = ByteArray(4)
      assertEquals(4, cached.read(actual, 0, actual.size))
      assertArrayEquals(bytes, actual)
      cached.close()
      assertFalse(networkOpened)
      val guarded = MusicSourceGuard(cached, MusicSourceRegistry())
      expectRejected { guarded.open(spec) }
      assertFalse(networkOpened)
    } finally {
      cache.release()
      database.close()
      directory.deleteRecursively()
    }
  }

  @Test
  fun sourceGuardRejectsUnknownSourcesAndMismatchedCacheOrUriIdentities() {
    val song =
      Track(
        "youtube",
        "12345678901",
        "A recording",
        "Artist",
        provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
      )
    val registry = MusicSourceRegistry().apply { register(song) }
    var opened = 0
    val cached =
      object : DataSource {
        override fun addTransferListener(listener: TransferListener) {}

        override fun getUri(): Uri? = null

        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1

        override fun close() {}

        override fun open(dataSpec: DataSpec): Long {
          opened++
          return 4
        }
      }
    val guarded = MusicSourceGuard(cached, registry)
    fun spec(uri: String, key: String? = song.key) =
      DataSpec.Builder().setUri(uri).setKey(key).build()
    expectRejected { guarded.open(spec("daylight://youtube/unknown0001")) }
    expectRejected { guarded.open(spec("daylight://youtube/12345678901", "youtube:unknown0001")) }
    expectRejected { guarded.open(spec("daylight://youtube/12345678901", null)) }
    expectRejected { guarded.open(spec("daylight://youtube/12345678901/extra")) }
    expectRejected { guarded.open(spec("daylight://youtube:443/12345678901")) }
    expectRejected { guarded.open(spec("daylight://youtube/12345678901?video=other")) }
    assertEquals(0, opened)
    assertEquals(4, guarded.open(spec("daylight://youtube/12345678901")))
    assertEquals(1, opened)
    registry.clear()
    expectRejected { guarded.open(spec("daylight://youtube/12345678901")) }
    assertEquals(1, opened)
  }

  @Test
  fun unknownMetadataCannotRegisterItselfAsCatalogProof() {
    val registry = MusicSourceRegistry()
    val unknown = Track("youtube", "12345678901", "Official audio", "Artist")
    try {
      registry.register(unknown)
      fail("Unverified metadata became catalog proof")
    } catch (_: IllegalArgumentException) {}
    assertNull(registry.find("youtube", "12345678901"))
  }

  @Test
  fun activeQueueRetainsItsFirstSongBeyondTheRecentProofCacheCapacity() {
    val songs =
      (0 until 300).map { index ->
        Track(
          "youtube",
          "source${index.toString().padStart(5, '0')}",
          "Song $index",
          "Artist",
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      }
    val registry = MusicSourceRegistry(256)
    registry.registerAll(songs)
    assertNull(registry.find("youtube", songs.first().sourceId))
    registry.activate(songs)
    assertEquals(songs.first(), registry.find("youtube", songs.first().sourceId))
    assertEquals(songs.last(), registry.find("youtube", songs.last().sourceId))
    // Replacing the queue releases pins instead of growing an unbounded historical map.
    registry.activate(listOf(songs.last()))
    assertNull(registry.find("youtube", songs.first().sourceId))
    assertEquals(songs.last(), registry.find("youtube", songs.last().sourceId))
    registry.clear()
    assertNull(registry.find("youtube", songs.last().sourceId))
  }

  @Test
  fun mediaIdentityPreservesCanonicalProofAlbumAndQueueOccurrence() {
    val canonical =
      Track(
        "youtube",
        "12345678901",
        "A canonical recording",
        "An artist",
        "https://example.invalid/album.jpg",
        234_000,
        TrackProvenance.MUSIC_CATALOG_AUDIO,
        "MPREcanonical",
        "The canonical album",
      )
    val occurrence = QueueEntry("same-recording-second-occurrence", canonical)
    val media = occurrence.mediaItem()
    assertEquals(occurrence, media.queueEntry())
    assertEquals(canonical.key, media.localConfiguration?.customCacheKey)
    assertEquals("daylight://youtube/12345678901", media.localConfiguration?.uri.toString())

    // A restored 0.0.4 MediaItem has the old identity fields but no catalog proof.
    val legacyExtras =
      android.os.Bundle(checkNotNull(media.mediaMetadata.extras)).apply {
        remove("provenance")
        remove("album_id")
      }
    val legacy =
      media
        .buildUpon()
        .setMediaMetadata(
          media.mediaMetadata.buildUpon().setExtras(legacyExtras).setAlbumTitle(null).build()
        )
        .build()
        .queueEntry()
    assertEquals(occurrence.id, legacy.id)
    assertEquals(canonical.key, legacy.track.key)
    assertEquals(canonical.title, legacy.track.title)
    assertEquals(TrackProvenance.UNVERIFIED, legacy.track.provenance)
    assertFalse(legacy.track.isCatalogAudio)
    assertNull(legacy.track.albumId)
    assertNull(legacy.track.albumTitle)
  }

  private fun expectRejected(block: () -> Unit) {
    try {
      block()
      fail("Unverified or mismatched media reached the buffer")
    } catch (_: IOException) {}
  }
}
