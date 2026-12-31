// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.io.ByteArrayOutputStream

/**
 * Apple's binary property list ("bplist00"), enough for AirPlay: dictionaries with string keys,
 * arrays, strings, integers, reals, booleans and data.
 */
internal object BinaryPlist {
  fun encode(root: Any): ByteArray {
    val objects = ArrayList<Any>()
    val refs = ArrayList<IntArray?>()

    fun flatten(value: Any): Int {
      val index = objects.size
      objects += value
      refs += null
      when (value) {
        is Map<*, *> -> {
          val entries = value.entries.filter { it.value != null }
          val keys = entries.map { flatten(it.key as String) }
          val values = entries.map { flatten(it.value!!) }
          refs[index] = (keys + values).toIntArray()
        }
        is List<*> -> refs[index] = value.filterNotNull().map(::flatten).toIntArray()
      }
      return index
    }
    flatten(root)

    val refSize = if (objects.size < 256) 1 else 2
    val body = ByteArrayOutputStream()
    body.write("bplist00".toByteArray())
    val offsets = IntArray(objects.size)

    fun marker(type: Int, count: Int) {
      if (count < 15) body.write(type or count)
      else {
        body.write(type or 0xF)
        writeInt(body, count.toLong())
      }
    }

    fun ref(value: Int) {
      if (refSize == 1) body.write(value) else { body.write(value shr 8); body.write(value) }
    }

    objects.forEachIndexed { index, value ->
      offsets[index] = body.size()
      when (value) {
        is Boolean -> body.write(if (value) 0x09 else 0x08)
        is Int, is Long -> writeInt(body, (value as Number).toLong())
        is Float, is Double -> {
          body.write(0x23)
          body.write(java.nio.ByteBuffer.allocate(8).putDouble((value as Number).toDouble()).array())
        }
        is PlistDate -> {
          body.write(0x33)
          body.write(java.nio.ByteBuffer.allocate(8).putDouble(value.secondsSince2001).array())
        }
        is ByteArray -> {
          marker(0x40, value.size)
          body.write(value)
        }
        is String ->
          if (value.all { it.code < 128 }) {
            marker(0x50, value.length)
            body.write(value.toByteArray(Charsets.US_ASCII))
          } else {
            marker(0x60, value.length)
            body.write(value.toByteArray(Charsets.UTF_16BE))
          }
        is List<*> -> {
          val r = refs[index]!!
          marker(0xA0, r.size)
          r.forEach(::ref)
        }
        is Map<*, *> -> {
          val r = refs[index]!!
          marker(0xD0, r.size / 2)
          r.forEach(::ref)
        }
        else -> error("plist can't hold ${value::class.simpleName}")
      }
    }

    val tableOffset = body.size()
    val offsetSize = if (tableOffset < 256) 1 else if (tableOffset < 65536) 2 else 4
    offsets.forEach { offset -> for (shift in (offsetSize - 1) downTo 0) body.write(offset shr (8 * shift)) }
    body.write(ByteArray(6))
    body.write(offsetSize)
    body.write(refSize)
    body.write(long(objects.size.toLong()))
    body.write(long(0))
    body.write(long(tableOffset.toLong()))
    return body.toByteArray()
  }

  private fun writeInt(out: ByteArrayOutputStream, value: Long) {
    when {
      value in 0..0xFF -> { out.write(0x10); out.write(value.toInt()) }
      value in 0..0xFFFF -> { out.write(0x11); out.write((value shr 8).toInt()); out.write(value.toInt()) }
      value in 0..0xFFFFFFFFL -> { out.write(0x12); for (s in 3 downTo 0) out.write((value shr (8 * s)).toInt()) }
      else -> { out.write(0x13); out.write(long(value)) }
    }
  }

  private fun long(value: Long) = ByteArray(8) { (value shr (8 * (7 - it))).toByte() }

  fun decode(data: ByteArray): Any? {
    require(data.size > 40 && String(data, 0, 8, Charsets.US_ASCII).startsWith("bplist")) { "not a binary plist" }
    val trailer = data.size - 32
    val offsetSize = data[trailer + 6].toInt() and 0xFF
    val refSize = data[trailer + 7].toInt() and 0xFF
    val count = number(data, trailer + 8, 8).toInt()
    val top = number(data, trailer + 16, 8).toInt()
    val table = number(data, trailer + 24, 8).toInt()
    val offsets = IntArray(count) { number(data, table + it * offsetSize, offsetSize).toInt() }

    fun read(index: Int, depth: Int = 0): Any? {
      require(depth < 32) { "plist too deep" }
      var position = offsets[index]
      val marker = data[position].toInt() and 0xFF
      val type = marker and 0xF0
      val info = marker and 0x0F
      position++
      fun length(): Int {
        if (info != 0xF) return info
        val sizeMarker = data[position].toInt() and 0x0F
        val bytes = 1 shl sizeMarker
        val value = number(data, position + 1, bytes).toInt()
        position += 1 + bytes
        return value
      }
      return when (type) {
        0x00 -> when (marker) { 0x08 -> false; 0x09 -> true; else -> null }
        0x10 -> number(data, position, 1 shl info)
        0x20 -> {
          val bits = number(data, position, 1 shl info)
          if (info == 2) java.lang.Float.intBitsToFloat(bits.toInt()).toDouble() else java.lang.Double.longBitsToDouble(bits)
        }
        0x40 -> { val n = length(); data.copyOfRange(position, position + n) }
        0x50 -> { val n = length(); String(data, position, n, Charsets.US_ASCII) }
        0x60 -> { val n = length(); String(data, position, n * 2, Charsets.UTF_16BE) }
        0x80 -> number(data, position, info + 1)
        0xA0 -> {
          val n = length()
          List(n) { read(number(data, position + it * refSize, refSize).toInt(), depth + 1) }
        }
        0xD0 -> {
          val n = length()
          val map = LinkedHashMap<String, Any?>()
          for (i in 0 until n) {
            val key = read(number(data, position + i * refSize, refSize).toInt(), depth + 1) as String
            map[key] = read(number(data, position + (n + i) * refSize, refSize).toInt(), depth + 1)
          }
          map
        }
        else -> null
      }
    }
    return read(top)
  }

  private fun number(data: ByteArray, at: Int, size: Int): Long {
    var value = 0L
    for (i in 0 until size) value = (value shl 8) or (data[at + i].toLong() and 0xFF)
    return value
  }
}

/** A plist date: seconds since 2001-01-01 UTC, Apple's reference date. */
data class PlistDate(val secondsSince2001: Double) {
  companion object {
    fun ofEpochMillis(ms: Long) = PlistDate(ms / 1000.0 - 978_307_200.0)
  }
}
