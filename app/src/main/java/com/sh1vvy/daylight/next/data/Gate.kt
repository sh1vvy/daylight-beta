// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The way into Daylight's own accounts (Gemini, ElevenLabs, Last.fm's signing, Daylight FM's
 * server), none of whose keys ship in the app: they stay on Daylight's server (fm/src/gate.js).
 *
 * To get in, this install proves it's the real Daylight on a real, locked phone: it makes a key in
 * the phone's secure hardware with the server's challenge in it, and the hardware's certificate
 * chain (ending at Google's attestation root) says which app asked and how the phone booted. The
 * server checks it and hands back a token for a day. Each install also has a daily limit there.
 */
internal class Gate(context: Context) {
  private val prefs = context.getSharedPreferences("gate", Context.MODE_PRIVATE)
  private val lock = Mutex()
  @Volatile private var token: String? = prefs.getString(TOKEN, null)
  @Volatile private var until: Long = prefs.getLong(UNTIL, 0L)
  // A pass to the keepsake build's updates, handed out with the token only to that build.
  @Volatile private var updates: String? = prefs.getString(UPDATES, null)
  // A refused attestation isn't asked again for a while (an unlocked or unknown phone stays refused).
  @Volatile private var refusedUntil = 0L

  /** This install's id: random, made once. The server counts its daily use by it. */
  private val install: String =
    prefs.getString(INSTALL, null)
      ?: java.util.UUID.randomUUID().toString().replace("-", "").also { prefs.edit().putString(INSTALL, it).apply() }

  /** An address on Daylight's server. */
  fun url(path: String) = "$BASE$path"

  /** Last.fm's api_sig for [params], made on the server with Daylight's secret. */
  suspend fun lastFmSignature(params: Map<String, String>): String? =
    call("/v1/lastfm/sign", "POST", "application/json", JSONObject().put("params", JSONObject(params)).toString().toByteArray()) { c ->
      if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("sig").ifBlank { null } else null
    }

  /**
   * Opens [path] on Daylight's server with this install's token, runs [request] on it, and tries
   * once more with a new token if the server didn't accept the old one. Null when there's no way in.
   */
  suspend fun <T> call(path: String, method: String, contentType: String?, body: ByteArray?, read: (HttpURLConnection) -> T?): T? =
    open(path, method, contentType, body, forUpdates = false, read)

  /** As [call], carrying the update pass (only the keepsake build is given one; null elsewhere). */
  suspend fun <T> callForUpdates(path: String, headers: Map<String, String> = emptyMap(), read: (HttpURLConnection) -> T?): T? =
    open(path, "GET", null, null, forUpdates = true, read, headers)

  private suspend fun <T> open(
    path: String,
    method: String,
    contentType: String?,
    body: ByteArray?,
    forUpdates: Boolean,
    read: (HttpURLConnection) -> T?,
    headers: Map<String, String> = emptyMap(),
  ): T? =
    withContext(Dispatchers.IO) {
      repeat(2) { attempt ->
        val service = token(fresh = attempt > 0 || (forUpdates && updates == null)) ?: return@withContext null
        val pass = if (forUpdates) updates ?: return@withContext null else service
        val connection =
          (URL(url(path)).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = if (forUpdates) 60_000 else 30_000
            setRequestProperty("Authorization", "Bearer $pass")
            contentType?.let { setRequestProperty("Content-Type", it) }
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) doOutput = true
          }
        try {
          body?.let { b -> connection.outputStream.use { it.write(b) } }
          val code = connection.responseCode
          if (code == 401) return@repeat
          return@withContext read(connection)
        } finally {
          connection.disconnect()
        }
      }
      null
    }

  /** A token good for a while yet, attesting again when it isn't (or when [fresh]). */
  private suspend fun token(fresh: Boolean): String? =
    lock.withLock {
      val now = System.currentTimeMillis()
      if (!fresh && token != null && until - now > 10 * 60_000L) return@withLock token
      if (now < refusedUntil) return@withLock null
      val got = runCatching { hello() }.onFailure { android.util.Log.w(TAG, "hello failed: $it") }.getOrNull()
      if (got == null) {
        refusedUntil = now + 10 * 60_000L
        return@withLock null
      }
      token = got.token
      until = got.until
      updates = got.updates
      prefs.edit().putString(TOKEN, got.token).putLong(UNTIL, got.until).putString(UPDATES, got.updates).apply()
      got.token
    }

  private class Pass(val token: String, val until: Long, val updates: String?)

  private fun hello(): Pass? {
    val challengeResp = post("/v1/hello/challenge", JSONObject().put("install", install))
    val challenge = challengeResp?.optString("challenge")?.ifBlank { null }
    if (challenge == null) {
      android.util.Log.w(TAG, "challenge refused: ${challengeResp?.optString("why") ?: "no response"}")
      return null
    }
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    store.deleteEntry(ALIAS)
    KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
      .apply {
        initialize(
          KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge.toByteArray())
            .build()
        )
      }
      .generateKeyPair()
    val chain = store.getCertificateChain(ALIAS)?.map { android.util.Base64.encodeToString(it.encoded, android.util.Base64.NO_WRAP) } ?: return null
    val answer = post("/v1/hello", JSONObject().put("challenge", challenge).put("chain", JSONArray(chain))) ?: return null
    if (answer.has("why")) {
      android.util.Log.w(TAG, "not let in: ${answer.optString("why")}")
      return null
    }
    return Pass(answer.getString("token"), answer.getLong("until"), answer.optString("updates").ifBlank { null })
  }

  private fun post(path: String, body: JSONObject): JSONObject? {
    val connection =
      (URL(url(path)).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 5_000
        readTimeout = 15_000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
      }
    try {
      connection.outputStream.use { it.write(body.toString().toByteArray()) }
      val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream ?: return null
      return JSONObject(stream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

  private companion object {
    const val TAG = "Gate"
    const val BASE = "https://fm.streamdaylight.tech"
    const val ALIAS = "daylight.gate.v1"
    const val INSTALL = "install"
    const val TOKEN = "token"
    const val UNTIL = "until"
    const val UPDATES = "updates"
  }
}
