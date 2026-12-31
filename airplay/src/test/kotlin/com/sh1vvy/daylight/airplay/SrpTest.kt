// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/** Vectors made with srptools (what pyatv pairs with), for the HomeKit Pair-Setup parameters. */
class SrpTest {
  private class Vector(val pin: String, val private: String, val salt: String, val serverPublic: String, val key: String, val proof: String, val serverProof: String)

  private val vectors = listOf(
    Vector(
      pin = "3939",
      private = "1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f",
      salt = "ce536362919b2b48",
      serverPublic =
        "d9cc6041053675c180ee712f1e23c1edc342fb84ef45bcd678c7eb8adbf6f98784bffb4fd905cdec7299bf4118400545" +
        "e782f341df0e2aabf6c1a7fa7fcfd7edf859db5ef0cb55ab3a63c12c2638de98de7d585c800490eaf71beee2ae5ac528" +
        "65785e2f3012adb5ac85c33b30667067dd085bad2cb4e33b04ec63cbcfb49305e535cf9854a263f11bf346baab39c259" +
        "6a8edb021147b84ff958d6e84f0f914d63e7fe83053bcf311deeaea6487a550223b4dfb73927dcbe5417482d4330392e" +
        "7040758471082ab53074f438ead89794c9c26c797f008cefcc7213d42bd2cb68d894a19907f724211a8e6e1e882bdcd0" +
        "e68550ee3c959e455ada79f1d028356aece7eb57f3affbb91a4f36343edd47f7470f56b6e538bbc0db7ec30c27dc21ad" +
        "a9d6c580fa79622c56ad76a3dab2455acce0d944ec987dc67cd50e1abad23645d0270f9e2789f93691f05fe255f44b39" +
        "9bb31bbfe8930e2592cb5bc3312682575e580aab8b366f53ac003191707189261d2736b79c2f5d9607c8813ebc7b228a",
      key = "b0f1ced85721f361ecdeeec854f9fe807ade065fb27a4d9ae8b5763350fadbfd89cfd12b598fd162734733f2aa115ade" +
        "68aabe71d290a2be1e11197a09389a1b",
      proof = "0fd1741e618a62f2ab89236a89df1d5d47b13ffb205ac4c4a22d4aada2546a01e0aa4e58649ad83723bccef5c71cf40c" +
        "30213b14bb8b0b7fe80f985525305b25",
      serverProof = "45fc076fe1fcd8cd509333cf5ba082bc53281389d77ee9f6e099c40404ba7700edbb97637fbda2806e46e32ae721fe13" +
        "9b1edcd9ed01da3e5768939b03f3f74d",
    ),
    Vector(
      pin = "8160",
      private = "a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5",
      salt = "a8ef14ba1d4ae3c1",
      serverPublic =
        "8e68160c8fcbc64897acd965bc4e4dc116ff69309ed2734799c5d6fb4d10e077c6e379290ed1d3673eff2508f749fbb6" +
        "ce8d5ee867f6e21b30923dec8b77d7e548d174a523aecac09019e9584f5bbb57b5c3fb52c69c86761f89e2436d6e7eb7" +
        "9afd15e88dddca2e844505dba3ce39826c4ddbadcbeb4618da192595b3d7744e81d49bf00d128be99e7156ab450b6199" +
        "86dff4c4e69d83c6b427b8c316b9d88c48f407017dd37c1f705c1add947dc0e0dd9d4af71e1cd9a60d2908c0b4cc3494" +
        "f954937f59066569452af24165deae8d5ed6b3f59a950fbfa14a85bbb81ff195bbc5adcc1bf8eb3d933853191bcd3b6b" +
        "4e6307859c8dc23376e63c0a460650800eab569790fc8db2288a709daf8ce0ea615030f9b5b8fb59c596e1af5c1b146a" +
        "e2a215fd4d24189619aa798b67cfaff6d4ab9ecb9b7bcc766ee38c3419ce122e65e263d03372d9319aa3ee8c960d6990" +
        "89c427889afed025f0b672662c1dc9b2d2dbcf76320b816daaf270d2fccc80866b92849ad7a2cc43d968eb485292c9b3",
      key = "a41b561441145982c97f0985dd58aa2ee16fd25f6ccde9461ca902a4cfbbce8671410199e03a8593fb69fd7f8d234f14" +
        "a35d0c36b18fa38f34276c4e85c3797f",
      proof = "1430df2bbb2757c196066b216f93706dbaeb96b472ae5e13c124a4da09ddb5f614269b065b067e5623a47033e8f1fa82" +
        "72e1ca779957e6135e6ada9656229a84",
      serverProof = "a3c7c321e27be159a7b75941b9e84a9ec9c3160eb1efa6a5c65dc1630baa200d4e2a7f4564262f22e6c1b9e2dcc62e97" +
        "88b881073543301e34047cf578889640",
    ),
  )

  @Test
  fun matchesReferenceSrp() {
    for (v in vectors) {
      val client = SrpClient(v.pin, private = BigInteger(v.private, 16))
      client.process(v.serverPublic.unhex(), v.salt.unhex())
      assertEquals(v.key, client.sessionKey.hex())
      assertEquals(v.proof, client.proof.hex())
      assertEquals(v.serverProof, client.expectedServerProof().hex())
    }
  }
}
