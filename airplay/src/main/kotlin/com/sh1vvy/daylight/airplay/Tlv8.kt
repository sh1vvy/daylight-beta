// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.io.ByteArrayOutputStream

/** HomeKit's TLV8: one byte tag, one byte length, values over 255 bytes split across repeats. */
internal object Tlv8 {
  const val METHOD = 0x00
  const val IDENTIFIER = 0x01
  const val SALT = 0x02
  const val PUBLIC_KEY = 0x03
  const val PROOF = 0x04
  const val ENCRYPTED_DATA = 0x05
  const val STATE = 0x06
  const val ERROR = 0x07
  const val SIGNATURE = 0x0A
  const val NAME = 0x11
  const val FLAGS = 0x13

  const val FLAG_TRANSIENT = 0x10

  fun encode(vararg items: Pair<Int, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    for ((tag, value) in items) {
      if (value.isEmpty()) {
        out.write(tag)
        out.write(0)
        continue
      }
      var position = 0
      while (position < value.size) {
        val size = minOf(255, value.size - position)
        out.write(tag)
        out.write(size)
        out.write(value, position, size)
        position += size
      }
    }
    return out.toByteArray()
  }

  fun decode(bytes: ByteArray): Map<Int, ByteArray> {
    val result = LinkedHashMap<Int, ByteArray>()
    var position = 0
    while (position + 2 <= bytes.size) {
      val tag = bytes[position].toInt() and 0xFF
      val length = bytes[position + 1].toInt() and 0xFF
      val end = minOf(bytes.size, position + 2 + length)
      val value = bytes.copyOfRange(position + 2, end)
      result[tag] = result[tag]?.plus(value) ?: value
      position = end
    }
    return result
  }

  fun byte(value: Int) = byteArrayOf(value.toByte())
}
