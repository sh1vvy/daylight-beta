// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

/**
 * Audio waiting to be sent, plus a little of what was already sent, so frames the receiver
 * dropped on a pause can be read again. Whole frames (4 bytes) only.
 */
class PcmRing(capacityFrames: Int) : PcmSource {
  private val buffer = ByteArray(capacityFrames * 4)
  private var read = 0L
  private var write = 0L
  private var oldest = 0L

  /** Bytes written and not yet read. */
  val unread: Int @Synchronized get() = (write - read).toInt()

  /** Copies in as much of [length] as fits without overwriting unread audio; returns bytes taken. */
  @Synchronized
  fun write(from: ByteArray, offset: Int, length: Int): Int {
    val n = minOf(length, buffer.size - unread) and 3.inv()
    for (i in 0 until n) buffer[((write + i) % buffer.size).toInt()] = from[offset + i]
    write += n
    oldest = maxOf(oldest, write - buffer.size)
    return n
  }

  @Synchronized
  override fun read(into: ByteArray, offset: Int, length: Int): Int {
    val n = minOf(length, unread) and 3.inv()
    for (i in 0 until n) into[offset + i] = buffer[((read + i) % buffer.size).toInt()]
    read += n
    return n
  }

  /** Steps back over up to [frames] already read; returns how many it could. */
  @Synchronized
  fun rewind(frames: Long): Long {
    val back = minOf(frames * 4, read - oldest) and 3L.inv()
    read -= back
    return back / 4
  }

  @Synchronized
  fun clear() {
    read = write
    oldest = write
  }
}
