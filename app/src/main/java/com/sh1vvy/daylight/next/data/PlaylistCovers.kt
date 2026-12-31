// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Covers you've chosen for playlists, kept on this phone (YouTube Music has no way to take one
 * from a third-party app signed in with the Music session). One square JPEG per playlist id; a new
 * file name each time, so the image cache never shows the old one.
 */
class PlaylistCovers(private val dir: File) {
  private val mutable = MutableStateFlow(load())
  val covers: StateFlow<Map<String, String>> = mutable.asStateFlow()

  private fun load(): Map<String, String> =
    dir.listFiles().orEmpty().filter { it.extension == "jpg" }.groupBy { it.name.substringBeforeLast('-') }
      .mapValues { (_, files) -> files.maxBy(File::lastModified).toURI().toString() }

  /** Takes [image], centre-cropped square at most [SIDE] px, as [playlistId]'s cover. */
  suspend fun set(playlistId: String, image: Uri, resolver: ContentResolver) = keep(playlistId) { decode(resolver.openInputStream(image)?.use { it.readBytes() } ?: throw java.io.IOException("Couldn't open the picture")) }

  /** An imported playlist's own cover, downloaded once (the service's image server can change). */
  suspend fun setFrom(playlistId: String, url: String) =
    withContext(Dispatchers.IO) {
      val bytes = java.net.URL(url).openStream().use { it.readNBytes(12_000_000) }
      keep(playlistId) { decode(bytes) }
    }

  /** The picture in [bytes], decoded no larger than needed: the short side just over [SIDE]. */
  private fun decode(bytes: ByteArray): Bitmap {
    if (Build.VERSION.SDK_INT >= 28)
      return ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val short = minOf(info.size.width, info.size.height)
        if (short > SIDE * 2) decoder.setTargetSampleSize(short / SIDE)
      }
    // Android 8: no ImageDecoder yet.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val options = BitmapFactory.Options().apply { inSampleSize = (minOf(bounds.outWidth, bounds.outHeight) / SIDE).coerceAtLeast(1) }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw java.io.IOException("Couldn't read the picture")
  }

  private suspend fun keep(playlistId: String, picture: () -> Bitmap) =
    withContext(Dispatchers.IO) {
      val decoded = picture()
      val side = minOf(decoded.width, decoded.height)
      val square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
      val sized = if (side > SIDE) Bitmap.createScaledBitmap(square, SIDE, SIDE, true) else square
      dir.mkdirs()
      val name = key(playlistId)
      val file = File(dir, "$name-${System.currentTimeMillis()}.jpg")
      val partial = File(dir, "${file.name}.part")
      partial.outputStream().use { sized.compress(Bitmap.CompressFormat.JPEG, 90, it) }
      if (!partial.renameTo(file)) throw java.io.IOException("Couldn't keep the cover")
      dir.listFiles().orEmpty().filter { it != file && it.name.substringBeforeLast('-') == name }.forEach(File::delete)
      mutable.update { it + (name to file.toURI().toString()) }
    }

  /** Back to the playlist's own cover. */
  suspend fun clear(playlistId: String) =
    withContext(Dispatchers.IO) {
      val name = key(playlistId)
      dir.listFiles().orEmpty().filter { it.name.substringBeforeLast('-') == name }.forEach(File::delete)
      mutable.update { it - name }
    }

  fun coverOf(covers: Map<String, String>, playlistId: String?): String? = playlistId?.let { covers[key(it)] }

  private fun key(playlistId: String) = playlistId.removePrefix("VL").replace(Regex("[^A-Za-z0-9_]"), "_")

  private companion object {
    const val SIDE = 1200
  }
}
