// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.util.UUID

/**
 * What a PIN pairing leaves behind, kept per receiver so later connections only verify:
 * the receiver's long-term public key and identifier, and our own signing seed and identifier.
 */
data class AirPlayCredentials(
  val receiverKey: ByteArray,
  val receiverId: ByteArray,
  val ownSeed: ByteArray,
  val ownId: ByteArray,
) {
  fun encode() = listOf(receiverKey, ownSeed, receiverId, ownId).joinToString(":") { it.hex() }

  override fun equals(other: Any?) = other is AirPlayCredentials && encode() == other.encode()

  override fun hashCode() = encode().hashCode()

  override fun toString() = "AirPlayCredentials(${receiverId.decodeToString()})"

  companion object {
    fun decode(text: String): AirPlayCredentials? =
      runCatching {
          val (key, seed, receiver, own) = text.trim().split(":").map(String::unhex)
          AirPlayCredentials(key, receiver, seed, own)
        }
        .getOrNull()
  }
}

/** Keys for the rest of the session, from whichever pairing ran. */
internal class SessionSecret(private val secret: ByteArray) {
  fun keys(salt: String, outInfo: String, inInfo: String) =
    HapCrypto.hkdf(salt, outInfo, secret) to HapCrypto.hkdf(salt, inInfo, secret)
}

internal object Pairing {
  /** Shows a PIN on the receiver; [finishPin] completes it with what the person reads off. */
  fun startPin(connection: RtspConnection): SrpStart {
    val response =
      connection.request(
        "POST", "/pair-pin-start", null, null,
        mapOf("Connection" to "keep-alive", "X-Apple-HKP" to "3"),
        protocol = "HTTP/1.1", userAgent = "AirPlay/320.20",
      )
    if (response.code != 200) throw AirPlayException("pair-pin-start answered ${response.code}", response.code)
    val m2 = connection.pairing("/pair-setup", Tlv8.encode(Tlv8.METHOD to Tlv8.byte(0), Tlv8.STATE to Tlv8.byte(1)), transient = false)
    return SrpStart(m2.getValue(Tlv8.SALT), m2.getValue(Tlv8.PUBLIC_KEY))
  }

  class SrpStart(val salt: ByteArray, val serverPublic: ByteArray)

  fun finishPin(connection: RtspConnection, start: SrpStart, pin: String, name: String): AirPlayCredentials {
    val srp = SrpClient(pin)
    srp.process(start.serverPublic, start.salt)
    val m4 =
      connection.pairing(
        "/pair-setup",
        Tlv8.encode(Tlv8.STATE to Tlv8.byte(3), Tlv8.PUBLIC_KEY to srp.publicKeyBytes(), Tlv8.PROOF to srp.proof),
        transient = false,
      )
    if (!m4[Tlv8.PROOF].contentEquals(srp.expectedServerProof())) throw AirPlayException("wrong PIN", 470)

    val signing = HapCrypto.SigningKey()
    val ownId = UUID.randomUUID().toString().uppercase().toByteArray()
    val controllerX = HapCrypto.hkdf("Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info", srp.sessionKey)
    val setupKey = HapCrypto.hkdf("Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info", srp.sessionKey)
    val signature = signing.sign(controllerX + ownId + signing.publicKey)
    val inner =
      Tlv8.encode(
        Tlv8.IDENTIFIER to ownId,
        Tlv8.PUBLIC_KEY to signing.publicKey,
        Tlv8.SIGNATURE to signature,
        Tlv8.NAME to opackName(name),
      )
    val m6 =
      connection.pairing(
        "/pair-setup",
        Tlv8.encode(Tlv8.STATE to Tlv8.byte(5), Tlv8.ENCRYPTED_DATA to HapCrypto.seal(setupKey, HapCrypto.nonce("PS-Msg05"), inner)),
        transient = false,
      )
    val reply = Tlv8.decode(HapCrypto.open(setupKey, HapCrypto.nonce("PS-Msg06"), m6.getValue(Tlv8.ENCRYPTED_DATA)))
    val receiverId = reply.getValue(Tlv8.IDENTIFIER)
    val receiverKey = reply.getValue(Tlv8.PUBLIC_KEY)
    val receiverX = HapCrypto.hkdf("Pair-Setup-Accessory-Sign-Salt", "Pair-Setup-Accessory-Sign-Info", srp.sessionKey)
    if (!HapCrypto.verify(receiverKey, receiverX + receiverId + receiverKey, reply.getValue(Tlv8.SIGNATURE))) {
      throw AirPlayException("receiver's pairing signature didn't check out")
    }
    return AirPlayCredentials(receiverKey, receiverId, signing.seed, ownId)
  }

  /** Pair-verify with stored credentials; the shared secret seeds every key after it. */
  fun verify(connection: RtspConnection, credentials: AirPlayCredentials): SessionSecret {
    val own = HapCrypto.AgreementKey()
    val m2 = connection.pairing("/pair-verify", Tlv8.encode(Tlv8.STATE to Tlv8.byte(1), Tlv8.PUBLIC_KEY to own.publicKey), transient = false)
    val theirs = m2.getValue(Tlv8.PUBLIC_KEY)
    val shared = own.agree(theirs)
    val verifyKey = HapCrypto.hkdf("Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info", shared)
    val inner = Tlv8.decode(HapCrypto.open(verifyKey, HapCrypto.nonce("PV-Msg02"), m2.getValue(Tlv8.ENCRYPTED_DATA)))
    val id = inner.getValue(Tlv8.IDENTIFIER)
    if (!id.contentEquals(credentials.receiverId)) throw AirPlayException("a different receiver answered", 470)
    if (!HapCrypto.verify(credentials.receiverKey, theirs + id + own.publicKey, inner.getValue(Tlv8.SIGNATURE))) {
      throw AirPlayException("receiver's signature didn't check out", 470)
    }
    val signing = HapCrypto.SigningKey(credentials.ownSeed)
    val proof = Tlv8.encode(Tlv8.IDENTIFIER to credentials.ownId, Tlv8.SIGNATURE to signing.sign(own.publicKey + credentials.ownId + theirs))
    connection.pairing(
      "/pair-verify",
      Tlv8.encode(Tlv8.STATE to Tlv8.byte(3), Tlv8.ENCRYPTED_DATA to HapCrypto.seal(verifyKey, HapCrypto.nonce("PV-Msg03"), proof)),
      transient = false,
    )
    return SessionSecret(shared)
  }

  /**
   * Transient pairing: the first half of pair-setup with the fixed PIN 3939 and the transient
   * flag, which HomePods and Apple TVs that allow anyone on the network accept. Throws with
   * code 470 when the receiver wants a real PIN.
   */
  fun transient(connection: RtspConnection): SessionSecret {
    val m2 =
      connection.pairing(
        "/pair-setup",
        Tlv8.encode(Tlv8.METHOD to Tlv8.byte(0), Tlv8.STATE to Tlv8.byte(1), Tlv8.FLAGS to Tlv8.byte(Tlv8.FLAG_TRANSIENT)),
        transient = true,
      )
    val srp = SrpClient("3939")
    srp.process(m2.getValue(Tlv8.PUBLIC_KEY), m2.getValue(Tlv8.SALT))
    connection.pairing(
      "/pair-setup",
      Tlv8.encode(Tlv8.STATE to Tlv8.byte(3), Tlv8.PUBLIC_KEY to srp.publicKeyBytes(), Tlv8.PROOF to srp.proof),
      transient = true,
    )
    return SessionSecret(srp.sessionKey)
  }

  /** OPACK for {"name": name}, which is how the receiver learns what to call this phone. */
  private fun opackName(name: String): ByteArray {
    fun string(value: String): ByteArray {
      val bytes = value.toByteArray()
      return if (bytes.size <= 0x20) byteArrayOf((0x40 + bytes.size).toByte()) + bytes
      else byteArrayOf(0x61, bytes.size.toByte()) + bytes.copyOf(minOf(bytes.size, 255))
    }
    return byteArrayOf(0xE1.toByte()) + string("name") + string(name.take(60))
  }
}
