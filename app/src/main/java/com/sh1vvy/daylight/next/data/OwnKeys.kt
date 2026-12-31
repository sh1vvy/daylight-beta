// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Keys a listener brings for Daylight FM's hosts: their own Gemini key (the hosts' words and
 * voices, no daily limit) and their own ElevenLabs key (studio voices first). Kept only on this
 * phone, encrypted with a key in Android's keystore, never backed up and never sent anywhere but
 * the service it belongs to.
 */
class OwnKeys(context: Context) {
  data class Keys(val gemini: String = "", val eleven: String = "")

  private val file = AtomicFile(File(context.noBackupFilesDir, "own-keys.bin"))
  private val mutable = MutableStateFlow(runCatching { read() }.getOrNull() ?: Keys())
  val keys: StateFlow<Keys> = mutable.asStateFlow()

  fun set(keys: Keys) {
    val clean = Keys(keys.gemini.trim(), keys.eleven.trim())
    mutable.value = clean
    runCatching { write(clean) }.onFailure { android.util.Log.w("OwnKeys", "couldn't save: $it") }
  }

  private fun secret(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      .apply {
        init(
          KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        )
      }
      .generateKey()
  }

  private fun write(keys: Keys) {
    val plain = JSONObject().put("gemini", keys.gemini).put("eleven", keys.eleven).toString().toByteArray()
    val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, secret()) }
    val sealed = cipher.iv.let { byteArrayOf(it.size.toByte()) + it } + cipher.doFinal(plain)
    val out = file.startWrite()
    try {
      out.write(sealed)
      file.finishWrite(out)
    } catch (e: Exception) {
      file.failWrite(out)
      throw e
    }
  }

  private fun read(): Keys? {
    val sealed = runCatching { file.readFully() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    val ivLength = sealed[0].toInt()
    val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, sealed, 1, ivLength)) }
    val json = JSONObject(String(cipher.doFinal(sealed, 1 + ivLength, sealed.size - 1 - ivLength)))
    return Keys(json.optString("gemini"), json.optString("eleven"))
  }

  private companion object {
    const val ALIAS = "daylight.fm.own-keys.v1"
    const val TRANSFORM = "AES/GCM/NoPadding"
  }
}
