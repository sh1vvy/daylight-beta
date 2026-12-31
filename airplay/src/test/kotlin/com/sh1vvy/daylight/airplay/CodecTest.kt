// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class CodecTest {
  @Test
  fun tlvSplitsAndJoinsLongValues() {
    val long = ByteArray(600) { it.toByte() }
    val encoded = Tlv8.encode(Tlv8.STATE to Tlv8.byte(1), Tlv8.PUBLIC_KEY to long)
    assertEquals(3 + 2 + 255 + 2 + 255 + 2 + 90, encoded.size)
    val decoded = Tlv8.decode(encoded)
    assertContentEquals(long, decoded[Tlv8.PUBLIC_KEY])
    assertEquals(1, decoded[Tlv8.STATE]!![0].toInt())
  }

  @Test
  fun plistRoundTrips() {
    val value =
      mapOf(
        "name" to "Daylight",
        "voix" to "Someone’s Mac mini",
        "port" to 7000,
        "big" to 0x1_0000_0000L,
        "on" to true,
        "off" to false,
        "level" to 0.5,
        "key" to ByteArray(32) { 7 },
        "streams" to listOf(mapOf("type" to 96, "ct" to 1)),
      )
    @Suppress("UNCHECKED_CAST")
    val back = BinaryPlist.decode(BinaryPlist.encode(value)) as Map<String, Any?>
    assertEquals("Daylight", back["name"])
    assertEquals("Someone’s Mac mini", back["voix"])
    assertEquals(7000L, back["port"])
    assertEquals(0x1_0000_0000L, back["big"])
    assertEquals(true, back["on"])
    assertEquals(false, back["off"])
    assertEquals(0.5, back["level"])
    assertContentEquals(ByteArray(32) { 7 }, back["key"] as ByteArray)
    assertEquals(listOf(mapOf("type" to 96L, "ct" to 1L)), back["streams"])
  }

  /** RFC 8439 §2.8.2. */
  @Test
  fun chachaPolyMatchesRfc() {
    val key = (0x80..0x9f).map { it.toByte() }.toByteArray()
    val nonce = "070000004041424344454647".unhex()
    val aad = "50515253c0c1c2c3c4c5c6c7".unhex()
    val plain = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".toByteArray()
    val sealed = HapCrypto.seal(key, nonce, plain, aad)
    assertEquals("1ae10b594f09e26a7e902ecbd0600691", sealed.copyOfRange(sealed.size - 16, sealed.size).hex())
    assertContentEquals(plain, HapCrypto.open(key, nonce, sealed, aad))
  }

  @Test
  fun framingRoundTrips() {
    val a = HapCrypto.randomBytes(32)
    val b = HapCrypto.randomBytes(32)
    val data = ByteArray(2500) { (it * 7).toByte() }
    val sealed = HapFraming(a, b).seal(data)
    val reader = HapFraming(b, a)
    val input = sealed.inputStream()
    val opened = reader.readFrame(input) + reader.readFrame(input) + reader.readFrame(input)
    assertContentEquals(data, opened)
  }

  @Test
  fun credentialsRoundTrip() {
    val c = AirPlayCredentials(ByteArray(32) { 1 }, "02:A4".toByteArray(), ByteArray(32) { 2 }, "ME".toByteArray())
    assertEquals(c, AirPlayCredentials.decode(c.encode()))
  }
}
