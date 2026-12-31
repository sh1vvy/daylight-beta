// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.sh1vvy.daylight.core.AccountProfile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed interface AccountSession {
  class LegacyCookie(val value: String, val authUser: String = "0", val channel: String? = null) :
    AccountSession {
    override fun toString() = "LegacyCookie([redacted])"
  }

  data class Google(val subject: String, val email: String) : AccountSession {
    override fun toString() = "Google([redacted])"
  }
}

data class AccountCredentials(val profile: AccountProfile, val session: AccountSession)

/** Local durable identity boundary; tests can control completion after the disk commit. */
interface AccountSessionStore {
  suspend fun load(): AccountCredentials?

  suspend fun save(value: AccountCredentials)

  suspend fun clear()
}

/** The app never persists raw authentication headers in preferences, logs or metadata caches. */
class AccountVault(context: Context, name: String = "youtube-account.bin") : AccountSessionStore {
  private val file = AtomicFile(File(context.noBackupFilesDir, name))
  private val alias = "daylight.youtube.session.v1"

  private fun key(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let {
      return it
    }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      .apply {
        init(
          KeyGenParameterSpec.Builder(
              alias,
              KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        )
      }
      .generateKey()
  }

  override suspend fun load(): AccountCredentials? =
    withContext(Dispatchers.IO) {
      if (!file.baseFile.exists()) return@withContext null
      val bytes = file.readFully()
      require(bytes.size > 28)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
      val json =
        JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
      AccountCredentials(
        AccountProfile(
          json.getString("id"),
          json.getString("name"),
          json.optString("avatar").takeIf(String::isNotBlank),
        ),
        when (json.optString("authType", "cookie")) {
          "google" -> AccountSession.Google(json.getString("subject"), json.getString("email"))
          "cookie" ->
            AccountSession.LegacyCookie(
              json.getString("cookie"),
              json.optString("authUser", "0"),
              json.optString("channel").takeIf(String::isNotBlank),
            )
          else -> error("Unknown saved account type")
        },
      )
    }

  override suspend fun save(value: AccountCredentials) =
    withContext(Dispatchers.IO) {
      val raw =
        JSONObject()
          .put("id", value.profile.id)
          .put("name", value.profile.name)
          .put("avatar", value.profile.avatar.orEmpty())
          .apply {
            when (val session = value.session) {
              is AccountSession.LegacyCookie ->
                put("authType", "cookie")
                  .put("cookie", session.value)
                  .put("authUser", session.authUser)
                  .put("channel", session.channel.orEmpty())
              is AccountSession.Google ->
                put("authType", "google")
                  .put("subject", session.subject)
                  .put("email", session.email)
            }
          }
          .toString()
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

  override suspend fun clear() = withContext(Dispatchers.IO) { file.delete() }
}
