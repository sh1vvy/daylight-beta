// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.math.BigInteger
import java.security.MessageDigest

/**
 * The client half of SRP-6a as HomeKit pair-setup uses it: the 3072-bit group from RFC 5054,
 * SHA-512 and the username "Pair-Setup". Integers enter hashes as their minimal big-endian bytes
 * except where the protocol pads them to the group's length (k, u), which is what receivers expect.
 */
internal class SrpClient(
  private val password: String,
  private val username: String = "Pair-Setup",
  private val prime: BigInteger = GROUP_3072,
  private val generator: BigInteger = BigInteger.valueOf(5),
  private val algorithm: String = "SHA-512",
  private val private: BigInteger = BigInteger(1, HapCrypto.randomBytes(64)),
) {
  private val width = prime.minimalBytes().size
  val publicKey: BigInteger = generator.modPow(private, prime)

  /** K, the shared session key. */
  lateinit var sessionKey: ByteArray
    private set

  /** M1, the client's proof. */
  lateinit var proof: ByteArray
    private set

  /** S, before hashing; only the RFC test vectors look at it. */
  lateinit var premaster: BigInteger
    private set

  fun process(serverPublic: ByteArray, salt: ByteArray) {
    val b = BigInteger(1, serverPublic)
    require(b.mod(prime) != BigInteger.ZERO) { "bad server key" }
    val s = BigInteger(1, salt).minimalBytes()
    val k = int(hash(prime.minimalBytes(), pad(generator)))
    val u = int(hash(pad(publicKey), pad(b)))
    val x = int(hash(s, hash("$username:$password".toByteArray())))
    val v = generator.modPow(x, prime)
    premaster = b.subtract(k.multiply(v)).mod(prime).modPow(private.add(u.multiply(x)), prime)
    sessionKey = hash(premaster.minimalBytes())
    val groupHash = int(hash(prime.minimalBytes())).xor(int(hash(generator.minimalBytes())))
    proof =
      hash(
        groupHash.minimalBytes(),
        int(hash(username.toByteArray())).minimalBytes(),
        s,
        publicKey.minimalBytes(),
        b.minimalBytes(),
        sessionKey,
      )
  }

  /** M2 as the server should send it back. */
  fun expectedServerProof(): ByteArray = hash(publicKey.minimalBytes(), proof, sessionKey)

  fun publicKeyBytes(): ByteArray = publicKey.minimalBytes()

  private fun pad(value: BigInteger): ByteArray {
    val bytes = value.minimalBytes()
    return if (bytes.size >= width) bytes else ByteArray(width - bytes.size) + bytes
  }

  private fun hash(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance(algorithm).run {
      parts.forEach(::update)
      digest()
    }

  private fun int(bytes: ByteArray) = BigInteger(1, bytes)

  companion object {
    val GROUP_3072 =
      BigInteger(
        ("FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DD" +
            "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F" +
            "83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510" +
            "15728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
            "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200C" +
            "BBE117577A615D6C770988C0BAD946E208E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF"),
        16,
      )
  }
}

/** Big-endian bytes without BigInteger's sign byte. */
internal fun BigInteger.minimalBytes(): ByteArray {
  val bytes = toByteArray()
  return if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
}
