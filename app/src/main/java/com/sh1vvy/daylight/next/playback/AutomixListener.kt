// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.sh1vvy.daylight.core.automix.Pcm
import com.sh1vvy.daylight.core.automix.SongAnalysis
import com.sh1vvy.daylight.core.automix.SongPart
import com.sh1vvy.daylight.core.automix.analyse
import java.io.File
import java.nio.ByteOrder

/**
 * Listens to one end of a song for Automix: decodes its opening ([SongPart.HEAD], the first
 * [HEAD_MS]) or its ending ([SongPart.TAIL], the last [TAIL_MS]) through the same sources playback
 * reads (a download, the audio cache, a lossless add-on), then [analyse]s it. Results are kept per
 * song in memory and on disk, both bounded. Blocking; call it off the main thread.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AutomixListener(private val sources: DataSource.Factory, private val dir: File) {
  private val memory = object : LinkedHashMap<String, SongAnalysis>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongAnalysis>) = size > MEMORY_ENTRIES
  }

  /** What's already known, without listening. */
  fun known(key: String, part: SongPart): SongAnalysis? {
    val id = id(key, part)
    synchronized(memory) { memory[id] }?.let { return it }
    val file = File(dir, id)
    if (!file.exists()) return null
    val analysis = runCatching { SongAnalysis.decode(file.readBytes()) }.getOrNull() ?: return null.also { file.delete() }
    file.setLastModified(System.currentTimeMillis())
    synchronized(memory) { memory[id] = analysis }
    return analysis
  }

  /** Listens to [part] of [item] (whose cache key is [key], length [durationMs]); null when it can't be read. */
  fun listen(item: MediaItem, key: String, durationMs: Long, part: SongPart): SongAnalysis? {
    known(key, part)?.let { return it }
    val uri = item.localConfiguration?.uri ?: return null
    val from = if (part == SongPart.HEAD) 0L else (durationMs - TAIL_MS).coerceAtLeast(0)
    val to = if (part == SongPart.HEAD) minOf(HEAD_MS, durationMs) else durationMs
    val pcm = decode(DataSpec.Builder().setUri(uri).setKey(key).build(), from, to, full = false) ?: return null
    if (pcm.frames < pcm.rate * 5) return null
    val analysis = analyse(pcm.samples, pcm.rate, pcm.startMs, part)
    remember(id(key, part), analysis)
    return analysis
  }

  private fun remember(id: String, analysis: SongAnalysis) {
    synchronized(memory) { memory[id] = analysis }
    runCatching {
      dir.mkdirs()
      val temp = File(dir, "$id.tmp")
      temp.writeBytes(analysis.encode())
      temp.renameTo(File(dir, id))
      val files = dir.listFiles { f -> !f.name.endsWith(".tmp") }.orEmpty()
      if (files.size > DISK_ENTRIES) files.sortedBy { it.lastModified() }.take(files.size - DISK_ENTRIES).forEach { it.delete() }
    }
  }

  /**
   * [fromMs]..[toMs] of [item] exactly as the player will play it (every channel, its own rate),
   * for rendering a change. Null when it can't be read.
   */
  fun audio(item: MediaItem, key: String, fromMs: Long, toMs: Long): Pcm? {
    val uri = item.localConfiguration?.uri ?: return null
    return decode(DataSpec.Builder().setUri(uri).setKey(key).build(), fromMs.coerceAtLeast(0), toMs, full = true)
  }

  /**
   * Decodes [fromMs]..[toMs] of the stream: [full], every channel at its own rate; otherwise mono,
   * at half the rate when that's above 32 kHz (enough to listen to).
   */
  private fun decode(spec: DataSpec, fromMs: Long, toMs: Long, full: Boolean): Pcm? {
    val source = Seekable(sources, spec)
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      extractor.setDataSource(source)
      val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
      extractor.selectTrack(track)
      val format = extractor.getTrackFormat(track)
      if (fromMs > 0) extractor.seekTo(fromMs * 1_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
      codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
      codec.configure(format, null, null, 0)
      codec.start()
      var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      var float = false
      val out = FloatBuilder(((toMs - fromMs) / 1_000 + 2).toInt() * rate / 2)
      var firstMs = -1L
      var firstUs = 0L
      var inputDone = false
      val info = MediaCodec.BufferInfo()
      // Two output samples summed into one, when halving the rate.
      var half = !full && rate > 32_000
      var carry = 0f
      var carried = false
      while (true) {
        if (Thread.currentThread().isInterrupted) return null
        if (!inputDone) {
          val index = codec.dequeueInputBuffer(10_000)
          if (index >= 0) {
            val buffer = codec.getInputBuffer(index)!!
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0 || extractor.sampleTime > toMs * 1_000 + 200_000) {
              codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }
        val index = codec.dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          val f = codec.outputFormat
          rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
          channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
          float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
          half = !full && rate > 32_000
        } else if (index >= 0) {
          val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
          buffer.position(info.offset)
          buffer.limit(info.offset + info.size)
          val frames = info.size / (channels * if (float) 4 else 2)
          val startUs = info.presentationTimeUs
          for (i in 0 until frames) {
            val atMs = (startUs + i * 1_000_000L / rate) / 1_000
            if (full) {
              val keep = atMs in fromMs until toMs
              if (keep && firstMs < 0) firstUs = startUs + i * 1_000_000L / rate
              for (c in 0 until channels) {
                val x = if (float) buffer.float else buffer.short / 32_768f
                if (keep) out.add(x)
              }
              if (keep && firstMs < 0) firstMs = atMs
              continue
            }
            var mono = 0f
            for (c in 0 until channels) mono += if (float) buffer.float else buffer.short / 32_768f
            mono /= channels
            if (atMs < fromMs || atMs >= toMs) continue
            if (firstMs < 0) firstMs = atMs
            if (!half) out.add(mono)
            else if (carried) {
              out.add((carry + mono) * 0.5f)
              carried = false
            } else {
              carry = mono
              carried = true
            }
          }
          codec.releaseOutputBuffer(index, false)
          if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
      }
      if (firstMs < 0) return null
      if (full) return Pcm(out.build(), channels, rate, firstUs / 1_000, firstUs)
      return Pcm(out.build(), 1, if (half) rate / 2 else rate, firstMs)
    } catch (e: Exception) {
      log("couldn't listen to ${spec.key}: $e")
      return null
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      extractor.release()
      source.close()
    }
  }

  private class FloatBuilder(capacity: Int) {
    private var data = FloatArray(maxOf(capacity, 1024))
    private var size = 0

    fun add(x: Float) {
      if (size == data.size) data = data.copyOf(size * 2)
      data[size++] = x
    }

    fun build(): FloatArray = data.copyOf(size)
  }

  /**
   * The platform extractor reads anywhere in the file, in small hops; this serves it from a Media3
   * source in [BLOCK]-sized blocks (a few kept), reading on through short skips and reopening only
   * on a real jump.
   */
  private class Seekable(private val factory: DataSource.Factory, private val spec: DataSpec) : MediaDataSource() {
    private var source: DataSource? = null
    private var at = -1L
    private var length = C.LENGTH_UNSET.toLong()
    private val blocks = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > 8
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
      if (size == 0) return 0
      var done = 0
      while (done < size) {
        val start = (position + done) / BLOCK * BLOCK
        val block = block(start) ?: break
        val from = (position + done - start).toInt()
        if (from >= block.size) break
        val n = minOf(size - done, block.size - from)
        System.arraycopy(block, from, buffer, offset + done, n)
        done += n
        if (block.size < BLOCK) break
      }
      return if (done == 0) -1 else done
    }

    /** The block at [start] (shorter at the end of the file), null past it. */
    private fun block(start: Long): ByteArray? {
      blocks[start]?.let { return it }
      if (length != C.LENGTH_UNSET.toLong() && start >= length) return null
      // A short skip ahead is read through; anything else reopens.
      if (source == null || start < at || start - at > SKIP_THROUGH) open(start)
      val s = source!!
      val skip = ByteArray(16 * 1024)
      while (at < start) {
        val n = s.read(skip, 0, minOf(skip.size.toLong(), start - at).toInt())
        if (n == C.RESULT_END_OF_INPUT) return null
        at += n
      }
      val data = ByteArray(BLOCK)
      var filled = 0
      while (filled < BLOCK) {
        val n = s.read(data, filled, BLOCK - filled)
        if (n == C.RESULT_END_OF_INPUT) break
        filled += n
      }
      at += filled
      if (filled == 0) return null
      return (if (filled < BLOCK) data.copyOf(filled) else data).also { blocks[start] = it }
    }

    private fun open(position: Long) {
      close()
      val s = factory.createDataSource()
      val opened = s.open(spec.subrange(position))
      if (opened != C.LENGTH_UNSET.toLong()) length = position + opened
      source = s
      at = position
    }

    override fun getSize(): Long {
      if (length == C.LENGTH_UNSET.toLong() && source == null) runCatching { open(0) }
      return if (length == C.LENGTH_UNSET.toLong()) -1 else length
    }

    override fun close() {
      runCatching { source?.close() }
      source = null
    }

    private companion object {
      const val BLOCK = 64 * 1024
      const val SKIP_THROUGH = 512L * 1024
    }
  }

  private fun id(key: String, part: SongPart) = "${part.name.lowercase()}-" + key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)

  companion object {
    const val TAG = "Automix"
    /** Debug builds also keep Automix's log in the app's cache (some phones drop app logs). */
    @Volatile var journal: File? = null

    fun log(message: String) {
      android.util.Log.i(TAG, message)
      val file = journal ?: return
      runCatching {
        synchronized(this) {
          if (file.length() > 512 * 1024) file.delete()
          file.appendText("${java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(java.util.Date())} $message\n")
        }
      }
    }
    const val HEAD_MS = 35_000L
    const val TAIL_MS = 30_000L
    private const val MEMORY_ENTRIES = 48
    private const val DISK_ENTRIES = 600
  }
}
