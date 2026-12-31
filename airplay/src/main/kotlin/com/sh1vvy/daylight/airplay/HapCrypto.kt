// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.security.SecureRandom
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/** The primitives HomeKit pairing and AirPlay 2 use, all on BouncyCastle's lightweight API. */
internal object HapCrypto {
  val random = SecureRandom()

  fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

  fun hkdf(salt: String, info: String, secret: ByteArray, length: Int = 32): ByteArray {
    val generator = HKDFBytesGenerator(SHA512Digest())
    generator.init(HKDFParameters(secret, salt.toByteArray(), info.toByteArray()))
    return ByteArray(length).also { generator.generateBytes(it, 0, length) }
  }

  /** ChaCha20's 12-byte nonce: four zero bytes, then eight bytes (a little-endian counter or a label). */
  fun nonce(counter: Long) =
    ByteArray(12).also { for (i in 0 until 8) it[4 + i] = (counter ushr (8 * i)).toByte() }

  fun nonce(label: String): ByteArray = ByteArray(4) + label.toByteArray().copyOf(8)

  fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray =
    chacha(true, key, nonce, plain, aad)

  fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray =
    chacha(false, key, nonce, sealed, aad)

  private fun chacha(encrypt: Boolean, key: ByteArray, nonce: ByteArray, input: ByteArray, aad: ByteArray?): ByteArray {
    val cipher = ChaCha20Poly1305()
    cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, aad))
    val out = ByteArray(cipher.getOutputSize(input.size))
    val written = cipher.processBytes(input, 0, input.size, out, 0)
    val total = written + cipher.doFinal(out, written)
    return if (total == out.size) out else out.copyOf(total)
  }

  class SigningKey(val seed: ByteArray = randomBytes(32)) {
    private val private = Ed25519PrivateKeyParameters(seed, 0)
    val publicKey: ByteArray = private.generatePublicKey().encoded

    fun sign(message: ByteArray): ByteArray =
      Ed25519Signer().run {
        init(true, private)
        update(message, 0, message.size)
        generateSignature()
      }
  }

  fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
    Ed25519Signer().run {
      init(false, Ed25519PublicKeyParameters(publicKey, 0))
      update(message, 0, message.size)
      verifySignature(signature)
    }

  class AgreementKey {
    private val private = X25519PrivateKeyParameters(random)
    val publicKey: ByteArray = private.generatePublicKey().encoded

    fun agree(other: ByteArray): ByteArray =
      ByteArray(32).also { X25519Agreement().run { init(private); calculateAgreement(X25519PublicKeyParameters(other, 0), it, 0) } }
  }
}

/**
 * HomeKit's encrypted framing for a byte stream: frames of at most 1024 bytes, each a two-byte
 * little-endian length (also the AAD), the sealed frame and its tag, with a counter nonce per side.
 */
internal class HapFraming(private val outKey: ByteArray, private val inKey: ByteArray) {
  private var outCounter = 0L
  private var inCounter = 0L

  fun seal(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(data.size + 64)
    var position = 0
    while (position < data.size) {
      val size = minOf(1024, data.size - position)
      val length = byteArrayOf(size.toByte(), (size shr 8).toByte())
      out.write(length)
      out.write(HapCrypto.seal(outKey, HapCrypto.nonce(outCounter++), data.copyOfRange(position, position + size), length))
      position += size
    }
    return out.toByteArray()
  }

  /** Reads and opens one frame; throws at the end of the stream. */
  fun readFrame(input: InputStream): ByteArray {
    val length = input.readFully(2)
    val size = (length[0].toInt() and 0xFF) or ((length[1].toInt() and 0xFF) shl 8)
    return HapCrypto.open(inKey, HapCrypto.nonce(inCounter++), input.readFully(size + 16), length)
  }
}

internal fun InputStream.readFully(size: Int): ByteArray {
  val out = ByteArray(size)
  var read = 0
  while (read < size) {
    val n = read(out, read, size - read)
    if (n < 0) throw EOFException()
    read += n
  }
  return out
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
