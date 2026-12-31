// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.auth

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.sh1vvy.daylight.core.CatalogAuth
import com.sh1vvy.daylight.next.BuildConfig
import com.sh1vvy.daylight.next.data.AccountSession
import com.sh1vvy.daylight.youtube.AccountExpired
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Native Google authorization stays separate from the optional Music browser session. */
class GoogleAuthorization(context: Context) {
  private val appContext = context.applicationContext
  private val client by lazy { Identity.getAuthorizationClient(appContext) }
  private val lock = Mutex()
  private val memoryGuard = Any()
  private var cached: Granted? = null
  private var memoryEpoch = 0L

  val availability: Int
    get() = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext)

  val available: Boolean
    get() = availability == ConnectionResult.SUCCESS

  val configured: Boolean
    get() =
      Regex("[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com")
        .matches(BuildConfig.GOOGLE_ANDROID_CLIENT_ID)

  private fun request(account: Account? = null): Task<AuthorizationResult> {
    check(configured) { "Google authorization has not been configured for this build" }
    if (!available) throw GoogleAuthorizationUnavailable()
    return client.authorize(googleAuthorizationRequest(account))
  }

  suspend fun begin(account: AccountSession.Google? = null): AuthorizationResult =
    withTimeoutOrNull(30_000) {
      request(account?.let { Account(it.email, "com.google") }).awaitResult()
    } ?: throw IOException("Google authorization timed out")

  /** The interactive chooser supplies an explicit device account, avoiding a cached default. */
  suspend fun beginFor(account: Account): AuthorizationResult =
    withTimeoutOrNull(30_000) { request(account).awaitResult() }
      ?: throw IOException("Google authorization timed out")

  fun result(intent: android.content.Intent?): AuthorizationResult =
    client.getAuthorizationResultFromIntent(intent)

  suspend fun accept(
    result: AuthorizationResult,
    expected: AccountSession.Google? = null,
    selectedEmail: String? = null,
  ): Granted = accept(result, expected, synchronized(memoryGuard) { memoryEpoch }, selectedEmail)

  private suspend fun accept(
    result: AuthorizationResult,
    expected: AccountSession.Google?,
    epoch: Long,
    selectedEmail: String? = null,
  ): Granted {
    if (!result.grantedScopes.contains(YOUTUBE_SCOPE)) throw AccountExpired()
    val token = result.accessToken?.takeIf(String::isNotBlank) ?: throw AccountExpired()
    val account =
      withTimeoutOrNull(25_000) {
        val networkContext = kotlin.coroutines.coroutineContext
        runInterruptible(Dispatchers.IO) {
          val connection =
            URL("https://www.googleapis.com/oauth2/v3/userinfo").openConnection()
              as HttpURLConnection
          try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (connection.responseCode in listOf(401, 403)) throw AccountExpired()
            if (connection.responseCode != 200)
              throw IOException("Google account could not be verified")
            val raw =
              connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(2048)
                while (true) {
                  networkContext.ensureActive()
                  val count = input.read(buffer)
                  if (count < 0) break
                  if (output.size() + count > 32_768)
                    throw IOException("Google account response was too large")
                  output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
              }
            val data = JSONObject(raw)
            val subject = data.optString("sub").takeIf(String::isNotBlank) ?: throw AccountExpired()
            val email = data.optString("email").takeIf(String::isNotBlank) ?: throw AccountExpired()
            if (!data.optBoolean("email_verified")) throw AccountExpired()
            AccountSession.Google(subject, email)
          } finally {
            connection.disconnect()
          }
        }
      } ?: throw IOException("Google account verification timed out")
    if (expected != null && account != expected) throw AccountExpired()
    if (selectedEmail != null && !account.email.equals(selectedEmail, ignoreCase = true))
      throw AccountExpired()
    val grant = Granted(account, CatalogAuth.OAuthBearer(token, account.subject))
    synchronized(memoryGuard) {
      if (epoch != memoryEpoch) throw AccountExpired()
      cached = grant
    }
    return grant
  }

  suspend fun resolve(session: AccountSession): CatalogAuth =
    when (session) {
      is AccountSession.LegacyCookie ->
        CatalogAuth.Cookie(session.value, session.authUser, session.channel)
      is AccountSession.Google ->
        lock.withLock {
          if (!configured || !available) throw AccountExpired()
          val epoch = synchronized(memoryGuard) { memoryEpoch }
          val result =
            try {
              begin(session)
            } catch (error: com.google.android.gms.common.api.ApiException) {
              if (error.statusCode in listOf(4, 10, 12500, 12501)) throw AccountExpired()
              throw IOException("Google authorization could not connect")
            }
          // Let Google's token cache judge expiry on every operation. Copying a fixed lifetime
          // would incorrectly extend an already cached token close to its real expiry.
          if (result.hasResolution() || !result.grantedScopes.contains(YOUTUBE_SCOPE))
            throw AccountExpired()
          val remembered =
            synchronized(memoryGuard) {
              if (epoch != memoryEpoch) throw AccountExpired()
              cached?.takeIf { it.session == session && it.auth.accessToken == result.accessToken }
            }
          remembered?.auth ?: accept(result, session, epoch).auth
        }
    }

  suspend fun invalidate(auth: CatalogAuth) {
    if (auth !is CatalogAuth.OAuthBearer) return
    synchronized(memoryGuard) {
      if (cached?.auth?.accessToken == auth.accessToken) {
        cached = null
      }
    }
    clearToken(auth)
  }

  private suspend fun clearToken(auth: CatalogAuth.OAuthBearer) {
    try {
      withTimeoutOrNull(5_000) {
        client
          .clearToken(ClearTokenRequest.builder().setToken(auth.accessToken).build())
          .awaitResult()
      }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // No credential is copied into error text, analytics or logcat.
    }
  }

  /** Local sign-out does not revoke Google's grant or wait on network/token-cache work. */
  fun forget() {
    synchronized(memoryGuard) {
      memoryEpoch++
      cached = null
    }
  }

  data class Granted(val session: AccountSession.Google, val auth: CatalogAuth.OAuthBearer) {
    override fun toString() = "Granted([redacted])"
  }

  companion object {
    const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
    val SCOPES = listOf(YOUTUBE_SCOPE, "https://www.googleapis.com/auth/userinfo.email", "openid")
  }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
  addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
  addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
  addOnCanceledListener { continuation.cancel() }
}

class GoogleAuthorizationUnavailable :
  IllegalStateException("Google authorization is unavailable on this device")

/** SELECT_ACCOUNT overrides setAccount in Google's SDK, so never combine them. */
internal fun googleAuthorizationRequest(account: Account?): AuthorizationRequest {
  require(account == null || account.type == "com.google")
  val builder =
    AuthorizationRequest.builder().setRequestedScopes(GoogleAuthorization.SCOPES.map(::Scope))
  if (account == null) builder.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
  else builder.setAccount(account)
  return builder.build()
}
