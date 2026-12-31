// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val softCovers = LruCache<String, ImageBitmap>(48)

/** Lets the soft covers go when Android needs the memory back; they rebuild from Coil on next use. */
internal fun dropSoftCovers() = softCovers.evictAll()

/**
 * A cover as light rather than as a picture: a small copy, blurred once on the CPU and kept, to be
 * drawn scaled up. Its colours wash across a surface while its lettering and detail disappear.
 * Pre-baked, so nothing is blurred live while a page scrolls.
 */
@Composable
fun rememberSoftCover(url: String?): ImageBitmap? {
  val context = LocalContext.current
  val soft by
    produceState(url?.let(softCovers::get), url) {
      if (url == null || value != null) return@produceState
      value =
        runCatching {
            val image =
              SingletonImageLoader.get(context)
                .execute(ImageRequest.Builder(context).data(url).size(64, 64).allowHardware(false).build())
                .image ?: return@runCatching null
            withContext(Dispatchers.Default) { blurred(image.toBitmap()).asImageBitmap() }
          }
          .getOrNull()
          ?.also { softCovers.put(url, it) }
    }
  return soft
}

/** Three passes of a box blur over a 64px copy: close to a gaussian, and cheap at this size. */
private fun blurred(source: Bitmap): Bitmap {
  val size = 64
  val small = Bitmap.createScaledBitmap(source, size, size, true)
  val pixels = IntArray(size * size)
  small.getPixels(pixels, 0, size, 0, 0, size, size)
  val buffer = IntArray(size * size)
  repeat(3) {
    box(pixels, buffer, size, horizontal = true, radius = 6)
    box(buffer, pixels, size, horizontal = false, radius = 6)
  }
  return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

private fun box(src: IntArray, dst: IntArray, size: Int, horizontal: Boolean, radius: Int) {
  for (line in 0 until size) {
    for (i in 0 until size) {
      var r = 0
      var g = 0
      var b = 0
      var n = 0
      for (k in -radius..radius) {
        val j = (i + k).coerceIn(0, size - 1)
        val p = if (horizontal) src[line * size + j] else src[j * size + line]
        r += (p shr 16) and 0xFF
        g += (p shr 8) and 0xFF
        b += p and 0xFF
        n++
      }
      val out = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
      if (horizontal) dst[line * size + i] = out else dst[i * size + line] = out
    }
  }
}
