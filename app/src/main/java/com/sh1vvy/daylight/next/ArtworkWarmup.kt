package com.sh1vvy.daylight.next

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Decodes a page's artwork into Coil's memory cache ahead of the scroll, at the exact URL and
 * size the tiles ask for (see [artworkRequest]), so a row reaching the screen finds its image
 * ready instead of showing an empty box. Runs once per list change, [parallel] at a time, in
 * order, so what's nearest the top is ready first. Cancelled when the page leaves.
 */
@Composable
internal fun ArtworkWarmup(urls: List<String?>, px: Int, limit: Int = 12, parallel: Int = 2) {
  val context = LocalContext.current
  LaunchedEffect(urls, px, limit) {
    // Worked out here, after the frame, not while the page composes.
    val wanted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { urls.mapNotNull { artworkAt(it, px) }.distinct().take(limit) }
    if (wanted.isEmpty()) return@LaunchedEffect
    val loader = SingletonImageLoader.get(context)
    val gate = Semaphore(parallel)
    coroutineScope {
      wanted.map { url -> async { gate.withPermit { loader.execute(artworkRequest(context, url, px)) } } }.awaitAll()
    }
  }
}

/** [ArtworkWarmup] for tiles [size] wide: the request size follows [artworkRequestPx]. */
@Composable
internal fun ArtworkWarmup(urls: List<String?>, size: Dp, limit: Int = 12, parallel: Int = 2) =
  ArtworkWarmup(urls, artworkRequestPx(with(LocalDensity.current) { size.roundToPx() }), limit, parallel)

/** One request shape per artwork and size, shared by tiles and the warm-up so both hit one cache entry. */
internal fun artworkRequest(context: android.content.Context, url: String, px: Int): ImageRequest =
  ImageRequest.Builder(context).data(url).size(px, px).crossfade(false).build()

/** The tile's request for [url] at [px] (already sized with [artworkAt]), remembered per slot. */
@Composable
internal fun rememberArtwork(url: String, px: Int): ImageRequest {
  val context = LocalContext.current
  return remember(url, px) { artworkRequest(context, url, px) }
}

/** Every size a tile or page asks for (see [artworkRequestPx] and the fixed sizes in use), largest first. */
private val cachedSizes = intArrayOf(LARGE_ARTWORK_PX, 1280, 1200, 1024, 768, 540, 512, 384, 256, 144)

/**
 * The memory-cache key of a copy of [url] that's already decoded, at whatever size a tile showed
 * it (largest first, or smallest with [smallest]); null if none is. A page opening from a tile
 * shows this at once while its own large copy loads, so what grew out of the tile is never empty.
 */
internal fun cachedArtworkKey(context: android.content.Context, url: String?, smallest: Boolean = false): String? {
  if (url == null) return null
  val cache = SingletonImageLoader.get(context).memoryCache ?: return null
  val sizes = if (smallest) cachedSizes.reversed() else cachedSizes.asList()
  return (sizes.mapNotNull { artworkAt(url, it) } + url).distinct().firstOrNull { cache[coil3.memory.MemoryCache.Key(it)] != null }
}
