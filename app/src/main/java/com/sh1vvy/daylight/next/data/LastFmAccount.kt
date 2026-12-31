// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed interface LastFmState {
  /** This build has no Last.fm API account: nothing about Last.fm is shown. */
  data object Unavailable : LastFmState

  data object Off : LastFmState

  /** On Last.fm's page, approving Daylight. */
  data object Waiting : LastFmState

  data class Connected(val name: String) : LastFmState
}

/**
 * The Last.fm connection: sign-in, the session kept encrypted on this phone, and sign-out. A
 * session key doesn't expire; the user can revoke it on Last.fm, after which calls fail with code 9
 * and Daylight forgets it.
 *
 * Sign-in: a token, Last.fm's approval page in a Custom Tab sheet over Daylight (openSignIn), and
 * Daylight asking every 2 s whether the token has been approved (Last.fm stays on its own page
 * afterwards and ignores `cb`). Once it has, [bringBack] returns to Daylight, closing the tab.
 * Coming back without approving lets it go.
 */
class LastFmAccount(
  val api: LastFm,
  private val vault: LastFmVault,
  private val scope: CoroutineScope,
  private val notice: (String) -> Unit,
  private val bringBack: () -> Unit,
) {
  private val stateMutable = MutableStateFlow<LastFmState>(if (api.configured) LastFmState.Off else LastFmState.Unavailable)
  val state = stateMutable.asStateFlow()

  @Volatile private var session: LastFmSession? = null
  private var pending: Pending? = null
  private var watching: Job? = null
  private val asking = Mutex()

  private class Pending(val token: String, val at: Long)

  private enum class Outcome { CONNECTED, NOT_YET, OFFLINE, FAILED, STALE }

  init {
    if (api.configured)
      scope.launch {
        session = runCatching { vault.load() }.getOrNull()
        session?.let { stateMutable.value = LastFmState.Connected(it.name) }
      }
  }

  /** The signed-in session, or null. */
  fun session(): LastFmSession? = session

  /** When Last.fm was connected on this phone (epoch millis), as near as the saved session tells. */
  suspend fun connectedAt(): Long? = runCatching { vault.savedAt() }.getOrNull()

  /** Asks Last.fm for a token and hands [open] the page where the user approves it. */
  fun connect(open: (String) -> Unit) {
    if (!api.configured || stateMutable.value is LastFmState.Connected) return
    scope.launch {
      val token =
        try {
          api.token()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          android.util.Log.w(TAG, "token failed: $error")
          stateMutable.value = LastFmState.Off
          notice("Couldn't reach Last.fm. Check your connection.")
          return@launch
        }
      pending = Pending(token, System.currentTimeMillis())
      stateMutable.value = LastFmState.Waiting
      open(api.authUrl(token))
      watch(token)
    }
  }

  /**
   * Back in Daylight. Approved and closed before the next check: finish now. Not approved: they
   * backed out, so let it go without a word.
   */
  fun resumed() {
    val p = pending ?: return
    if (System.currentTimeMillis() - p.at < 1_500) return
    scope.launch {
      // The network comes back a moment after the app does.
      repeat(4) {
        when (ask(p.token)) {
          Outcome.NOT_YET -> return@launch drop(p.token)
          Outcome.OFFLINE -> delay(1_000)
          else -> return@launch
        }
      }
    }
  }

  fun disconnect() {
    pending = null
    watching?.cancel()
    scope.launch {
      runCatching { vault.clear() }
      session = null
      stateMutable.value = if (api.configured) LastFmState.Off else LastFmState.Unavailable
    }
  }

  /** A call answered "invalid session key" (code 9): the user revoked Daylight on Last.fm. */
  fun revoked() {
    if (session == null) return
    disconnect()
    notice("Last.fm disconnected. Connect again to keep scrobbling.")
  }

  // Every 2 s for up to 5 minutes, while this token is still the one waiting.
  private fun watch(token: String) {
    watching?.cancel()
    watching =
      scope.launch {
        delay(3_000)
        repeat(150) {
          when (ask(token)) {
            Outcome.CONNECTED -> return@launch bringBack()
            Outcome.NOT_YET, Outcome.OFFLINE -> delay(2_000)
            Outcome.FAILED, Outcome.STALE -> return@launch
          }
        }
        drop(token)
      }
  }

  private suspend fun drop(token: String) =
    asking.withLock {
      if (pending?.token != token) return@withLock
      pending = null
      watching?.cancel()
      if (stateMutable.value is LastFmState.Waiting) stateMutable.value = LastFmState.Off
    }

  // One question at a time, so the watcher and a return to the app never both spend the token.
  private suspend fun ask(token: String): Outcome =
    asking.withLock {
      if (pending?.token != token) return@withLock Outcome.STALE
      try {
        val s = api.session(token)
        vault.save(s)
        session = s
        pending = null
        stateMutable.value = LastFmState.Connected(s.name)
        notice("Connected to Last.fm as ${s.name}.")
        Outcome.CONNECTED
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: LastFmException) {
        // 14: not approved yet. 15: the token ran out (an hour).
        if (error.code == 14) return@withLock Outcome.NOT_YET
        android.util.Log.w(TAG, "session failed: $error")
        pending = null
        stateMutable.value = LastFmState.Off
        notice(if (error.code == 15) "That Last.fm sign-in ran out. Try again." else "Couldn't connect to Last.fm. Try again.")
        Outcome.FAILED
      } catch (error: Exception) {
        // No network (Android cuts it for apps in the background): ask again next time.
        android.util.Log.w(TAG, "session check failed: $error")
        Outcome.OFFLINE
      }
    }

  private companion object {
    const val TAG = "LastFm"
  }
}

/** The Last.fm session, encrypted with a key that never leaves the phone's keystore. */
class LastFmVault(context: Context) {
  private val file = AtomicFile(File(context.noBackupFilesDir, "lastfm-session.bin"))
  private val alias = "daylight.lastfm.session.v1"

  private fun key(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      .apply {
        init(
          KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        )
      }
      .generateKey()
  }

  suspend fun load(): LastFmSession? =
    withContext(Dispatchers.IO) {
      if (!file.baseFile.exists()) return@withContext null
      val bytes = file.readFully()
      require(bytes.size > 28)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
      val json = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
      LastFmSession(json.getString("name"), json.getString("key"))
    }

  suspend fun save(value: LastFmSession) =
    withContext(Dispatchers.IO) {
      val raw = JSONObject().put("name", value.name).put("key", value.key).toString()
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, key())
      val stream = file.startWrite()
      try {
        stream.write(cipher.iv + cipher.doFinal(raw.toByteArray(Charsets.UTF_8)))
        file.finishWrite(stream)
      } catch (error: Exception) {
        file.failWrite(stream)
        throw error
      }
    }

  suspend fun clear() = withContext(Dispatchers.IO) { file.delete() }

  /** When this session was saved, i.e. when Last.fm was connected (epoch millis); null when it isn't. */
  suspend fun savedAt(): Long? = withContext(Dispatchers.IO) { file.baseFile.takeIf { it.exists() }?.lastModified()?.takeIf { it > 0 } }
}
