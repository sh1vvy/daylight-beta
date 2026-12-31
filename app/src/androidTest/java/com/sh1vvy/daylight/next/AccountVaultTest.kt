// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.next

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.AccountProfile
import com.sh1vvy.daylight.next.data.AccountCredentials
import com.sh1vvy.daylight.next.data.AccountSession
import com.sh1vvy.daylight.next.data.AccountVault
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountVaultTest {
  @Test
  fun oldEncryptedCookieRecordMigratesAndGoogleSessionStoresNoAccessToken() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "vault-migration-${System.nanoTime()}.bin"
    val vault = AccountVault(context, name)
    try {
      // Create the device's vault key, then write the exact pre-0.0.3 plaintext schema encrypted
      // with the same device key. A missing authType must remain a valid legacy session.
      vault.save(
        AccountCredentials(
          AccountProfile("old-id", "Listener", null),
          AccountSession.LegacyCookie("SAPISID=old-secret"),
        )
      )
      val old =
        JSONObject()
          .put("id", "old-id")
          .put("name", "Listener")
          .put("avatar", "")
          .put("cookie", "SAPISID=old-secret")
          .toString()
      val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(
        Cipher.ENCRYPT_MODE,
        keys.getKey("daylight.youtube.session.v1", null) as SecretKey,
      )
      val path = File(context.noBackupFilesDir, name)
      path.writeBytes(cipher.iv + cipher.doFinal(old.toByteArray()))
      val legacy = vault.load()!!
      assertEquals("old-id", legacy.profile.id)
      assertEquals("SAPISID=old-secret", (legacy.session as AccountSession.LegacyCookie).value)
      vault.save(
        AccountCredentials(
          legacy.profile,
          AccountSession.LegacyCookie("SAPISID=selected", "2", "brand-id"),
        )
      )
      val selected = vault.load()!!.session as AccountSession.LegacyCookie
      assertEquals("2", selected.authUser)
      assertEquals("brand-id", selected.channel)
      val session = AccountSession.Google("subject-123", "listener@example.invalid")
      vault.save(AccountCredentials(AccountProfile("channel-id", "Listener", null), session))
      val restored = vault.load()!!
      assertEquals("channel-id", restored.profile.id)
      assertEquals(session, restored.session)
      val bytes = path.readBytes().toString(Charsets.ISO_8859_1)
      assertFalse(bytes.contains("listener@example.invalid"))
      assertFalse(bytes.contains("subject-123"))
      assertFalse(session.toString().contains("listener@example.invalid"))
      assertFalse(bytes.contains("old-secret"))
    } finally {
      vault.clear()
    }
  }
}
