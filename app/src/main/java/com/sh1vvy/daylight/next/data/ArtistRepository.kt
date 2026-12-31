// Copyright (C) 2026 sh1vvy. Original Daylight public artist metadata cache.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.util.AtomicFile
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.youtube.ArtistJson
import com.sh1vvy.daylight.youtube.YouTubeArtistCatalog
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Bounded, public-only metadata. Neither Apple videos nor audio files enter this cache. */
class ArtistRepository(
  context: Context,
  private val catalog: ArtistCatalog = YouTubeArtistCatalog(),
  cacheName: String = "artist-metadata-music-v2",
) {
  private val directory = File(context.cacheDir, cacheName)
  private val disk = Mutex()
  private val visualLock = Mutex()
  private val visualMemory =
    object : LinkedHashMap<String, Pair<Long, ArtistVisuals?>>(24, .75f, true) {
      override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<String, Pair<Long, ArtistVisuals?>>?
      ) = size > 24
    }

  // One lookup per artist at a time, shared by whoever asks (a warm-up, then the page); lookups for
  // different artists run side by side. The lock only guards the maps, never the network.
  private val visualLookups = HashMap<String, Deferred<ArtistVisuals?>>()
  private val visualScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun prepareVisuals(name: String): ArtistVisuals? {
    val key = SearchMatcher.normalize(name)
    val lookup =
      visualLock.withLock {
        val now = System.currentTimeMillis()
        visualMemory[key]?.takeIf { now < it.first }?.let { return it.second }
        visualLookups[key]?.takeIf { it.isActive }
          ?: visualScope.async {
              val found = catalog.visuals(name)
              visualLock.withLock {
                visualMemory[key] = (System.currentTimeMillis() + if (found == null) 120_000 else 6 * 60 * 60_000) to found
                visualLookups.remove(key)
              }
              found
            }
            .also { visualLookups[key] = it }
      }
    return lookup.await()
  }

  private val searches =
    object : LinkedHashMap<String, List<CatalogCard>>(16, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<CatalogCard>>?) =
        size > 24
    }

  private fun file(id: String) =
    File(
      directory,
      MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") {
        "%02x".format(it)
      } + ".json",
    )

  suspend fun cached(id: String): ArtistProfile? =
    withContext(Dispatchers.IO) {
      disk.withLock {
        val cached = file(id)
        if (!cached.isFile || cached.length() > 512_000) return@withLock null
        try {
          ArtistJson.decode(AtomicFile(cached).readFully().toString(Charsets.UTF_8)).takeIf {
            it.id == id
          }
        } catch (_: Exception) {
          null
        }
      }
    }

  suspend fun load(id: String, name: String, onUpdate: (ArtistProfile) -> Unit): ArtistProfile =
    coroutineScope {
      val previous = cached(id)
      previous?.let(onUpdate)
      val fresh =
        withContext(Dispatchers.IO) {
          file(id).let {
            it.isFile && System.currentTimeMillis() - it.lastModified() < 6 * 60 * 60_000
          }
        }
      // A page kept without songs is likely one of YouTube's cut-down answers: ask again.
      if (previous != null && fresh && previous.tracks.isNotEmpty()) return@coroutineScope previous
      // Public catalog and optional artwork are independent network paths.
      val artwork = async { runCatchingVisuals(name) }
      val profile =
        try {
          catalog.profile(id, name)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          artwork.cancel()
          return@coroutineScope previous ?: throw error
        }
      // Still cut down after the catalog's retries: the fuller page kept before stays.
      if (previous != null && profile.tracks.isEmpty() && profile.richness < previous.richness) {
        artwork.cancel()
        return@coroutineScope previous
      }
      val interim =
        profile.copy(visuals = previous?.visuals?.takeIf { previous.name == profile.name })
      onUpdate(interim)
      val visuals =
        if (SearchMatcher.normalize(profile.name) == SearchMatcher.normalize(name)) {
          artwork.await() ?: interim.visuals
        } else {
          artwork.cancel()
          runCatchingVisuals(profile.name) ?: interim.visuals
        }
      val result = profile.copy(visuals = visuals)
      // Disk pressure cannot discard a usable fresh profile.
      try {
        val payload = withContext(Dispatchers.Default) { ArtistJson.encode(result).toByteArray() }
        if (payload.size <= 512_000)
          withContext(Dispatchers.IO) {
            disk.withLock {
              directory.mkdirs()
              val target = AtomicFile(file(id))
              var stream: java.io.FileOutputStream? = null
              try {
                stream = target.startWrite()
                stream.write(payload)
                target.finishWrite(stream)
              } catch (error: Exception) {
                target.failWrite(stream)
                throw error
              }
              directory
                .listFiles()
                ?.filter { it.extension == "json" }
                ?.sortedByDescending(File::lastModified)
                ?.drop(24)
                ?.forEach(File::delete)
            }
          }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        /* Keep the current profile available even if cache storage is full. */
      }
      onUpdate(result)
      result
    }

  private suspend fun runCatchingVisuals(name: String): ArtistVisuals? =
    try {
      prepareVisuals(name)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }

  /** Artists for a search the listener typed, looked up with [find] (their account's search). */
  suspend fun searchTyped(query: String, find: suspend (String) -> List<CatalogCard>): List<CatalogCard> {
    val key = query.trim().lowercase(java.util.Locale.ROOT)
    if (key.length < 2) return emptyList()
    synchronized(searches) { searches[key] }?.let { return it }
    return find(query).take(8).also { synchronized(searches) { searches[key] = it } }
  }

  suspend fun searchArtists(query: String): List<CatalogCard> {
    val key = query.trim().lowercase(java.util.Locale.ROOT)
    if (key.length < 2) return emptyList()
    synchronized(searches) { searches[key] }
      ?.let {
        return it
      }
    return catalog.searchArtists(query).also { synchronized(searches) { searches[key] = it } }
  }
}
