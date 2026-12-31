// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.sh1vvy.daylight.core.ImportedPlaylist
import com.sh1vvy.daylight.youtube.SpotifyApi
import com.sh1vvy.daylight.youtube.SpotifyPlaylist
import com.sh1vvy.daylight.youtube.SpotifySignedOut
import com.sh1vvy.daylight.youtube.SpotifyTokens
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed interface SpotifyState {
  /** This build has no Spotify app: nothing about connecting Spotify is shown. */
  data object Unavailable : SpotifyState

  data object Off : SpotifyState

  /** On Spotify's page, approving Daylight. */
  data object Waiting : SpotifyState

  data class Connected(val name: String) : SpotifyState
}

/**
 * The Spotify connection, for importing your own playlists in full: PKCE sign-in in a Custom Tab
 * (Spotify returns to daylight://spotify-callback), tokens kept encrypted on this phone and
 * refreshed as they expire, and sign-out. Your playlists come from it; others' links use their
 * public page.
 */
class SpotifyAccount(
  val api: SpotifyApi,
  private val vault: SpotifyVault,
  private val scope: CoroutineScope,
  private val notice: (String) -> Unit,
) {
  private val stateMutable = MutableStateFlow<SpotifyState>(if (api.configured) SpotifyState.Off else SpotifyState.Unavailable)
  val state = stateMutable.asStateFlow()

  private val playlistsMutable = MutableStateFlow<List<SpotifyPlaylist>>(emptyList())
  /** Your Spotify playlists, once connected (fetched on connect and when asked). */
  val playlists = playlistsMutable.asStateFlow()

  private var saved: Saved? = null
  private var pending: Pair<String, String>? = null
  private val refreshing = Mutex()

  private data class Saved(val name: String, val tokens: SpotifyTokens)

  init {
    if (api.configured)
      scope.launch {
        saved = runCatching { vault.load() }.getOrNull()?.let { Saved(it.name, it.tokens) }
        saved?.let {
          stateMutable.value = SpotifyState.Connected(it.name)
          loadPlaylists()
        }
      }
  }

  /** Opens Spotify's approval page via [open]; the answer comes back through [finish]. */
  fun connect(open: (String) -> Unit) {
    if (!api.configured || stateMutable.value is SpotifyState.Connected) return
    val verifier = api.verifier()
    val state = api.verifier().take(24)
    pending = state to verifier
    stateMutable.value = SpotifyState.Waiting
    open(api.authUrl(verifier, state))
  }

  /** Spotify's redirect, daylight://spotify-callback?code=…&state=… (or ?error=…). */
  fun finish(uri: Uri) {
    val (state, verifier) = pending ?: return
    pending = null
    val code = uri.getQueryParameter("code")
    if (uri.getQueryParameter("state") != state || code == null) {
      stateMutable.value = SpotifyState.Off
      if (uri.getQueryParameter("error") != "access_denied") notice("Spotify didn't connect")
      return
    }
    scope.launch {
      try {
        val tokens = api.exchange(code, verifier)
        val value = Saved(api.name(tokens.access), tokens)
        vault.save(value.name, value.tokens)
        saved = value
        stateMutable.value = SpotifyState.Connected(value.name)
        loadPlaylists()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        stateMutable.value = SpotifyState.Off
        notice("Spotify didn't connect")
      }
    }
  }

  /** Back in Daylight without an answer: the sign-in was left, so let it go. */
  fun resumed() {
    if (stateMutable.value == SpotifyState.Waiting && pending != null)
      scope.launch {
        kotlinx.coroutines.delay(1_500)
        // finish() clears pending as soon as Spotify answers, so an exchange under way isn't undone.
        if (stateMutable.value == SpotifyState.Waiting && pending != null) {
          pending = null
          stateMutable.value = SpotifyState.Off
        }
      }
  }

  fun disconnect() {
    saved = null
    playlistsMutable.value = emptyList()
    stateMutable.value = if (api.configured) SpotifyState.Off else SpotifyState.Unavailable
    scope.launch { runCatching { vault.clear() } }
  }

  fun loadPlaylists() {
    scope.launch { runCatching { withAccess { api.myPlaylists(it) } }.getOrNull()?.let { playlistsMutable.value = it } }
  }

  /** One of your playlists in full; null when it isn't yours to read (or not connected). */
  suspend fun playlist(id: String): ImportedPlaylist? =
    if (saved == null) null else runCatching { withAccess { api.playlist(it, id) } }.getOrNull()

  private suspend fun <T> withAccess(block: suspend (String) -> T): T {
    val current = refreshing.withLock {
      val now = saved ?: throw SpotifySignedOut("Not connected")
      if (now.tokens.expiresAt > System.currentTimeMillis()) now
      else
        try {
          now.copy(tokens = api.refresh(now.tokens)).also {
            saved = it
            vault.save(it.name, it.tokens)
          }
        } catch (signedOut: SpotifySignedOut) {
          disconnect()
          notice("Spotify needs you to connect again")
          throw signedOut
        }
    }
    return block(current.tokens.access)
  }
}

/** The Spotify sign-in, encrypted with a key that never leaves the phone's keystore. */
class SpotifyVault(context: Context) {
  private val file = AtomicFile(File(context.noBackupFilesDir, "spotify-session.bin"))
  private val alias = "daylight.spotify.session.v1"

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

  internal suspend fun load(): SpotifyAccountSaved? =
    withContext(Dispatchers.IO) {
      if (!file.baseFile.exists()) return@withContext null
      val bytes = file.readFully()
      require(bytes.size > 28)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
      val json = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
      SpotifyAccountSaved(json.getString("name"), SpotifyTokens(json.getString("access"), json.getString("refresh"), json.getLong("expires")))
    }

  suspend fun save(name: String, tokens: SpotifyTokens) =
    withContext(Dispatchers.IO) {
      val raw = JSONObject().put("name", name).put("access", tokens.access).put("refresh", tokens.refresh).put("expires", tokens.expiresAt).toString()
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
}

internal data class SpotifyAccountSaved(val name: String, val tokens: SpotifyTokens)
