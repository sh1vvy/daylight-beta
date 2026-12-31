// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.sh1vvy.daylight.next.DaylightApp
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Backups in your Google Drive, in Daylight's own app-data folder: private to Daylight, not in your
 * files, and cleared by Drive if you remove Daylight's access. Once a day when there's a network,
 * only when something changed; the newest [KEEP] stay.
 *
 * Asks Google for drive.appdata only, on its own grant, apart from the YouTube sign-in.
 */
class DriveBackup(private val context: Context, private val backup: Backup, private val http: OkHttpClient) {
  data class State(
    val account: String? = null,
    val lastAt: Long? = null,
    val busy: Boolean = false,
    /** Said in the row: why the last turn didn't finish. */
    val problem: String? = null,
  )

  data class Copy(val id: String, val manifest: Backup.Manifest, val bytes: Long)

  /** Google asked to show its consent; launch [intent], then hand its result to [connect]. */
  class NeedsConsent(val intent: PendingIntent) : Exception()

  private val prefs = context.getSharedPreferences("drive-backup", Context.MODE_PRIVATE)
  private val client by lazy { Identity.getAuthorizationClient(context) }
  private val lock = Mutex()
  private val mutable =
    MutableStateFlow(
      State(
        account = prefs.getString(ACCOUNT, null),
        lastAt = prefs.getLong(LAST_AT, 0).takeIf { it > 0 },
        problem = prefs.getString(PROBLEM, null),
      )
    )
  val state: StateFlow<State> = mutable.asStateFlow()

  /**
   * Turns Drive backups on: picks the account (Google's chooser), asks for Drive's app-data, then
   * backs up once. Throws [NeedsConsent] when Google wants to ask you first.
   */
  suspend fun connect(consent: Intent? = null) {
    val result = if (consent != null) client.getAuthorizationResultFromIntent(consent) else authorize(null)
    val token = token(result)
    val email = withContext(Dispatchers.IO) {
      val about = get("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)", token)
      JSONObject(about).getJSONObject("user").getString("emailAddress")
    }
    prefs.edit().putString(ACCOUNT, email).remove(PROBLEM).remove(DIGEST).apply()
    mutable.update { it.copy(account = email, problem = null) }
    DriveBackupWork.schedule(context)
    backUp()
  }

  /** Stops the daily backup. What's already in Drive stays until you remove Daylight's access. */
  fun disconnect() {
    prefs.edit().clear().apply()
    mutable.value = State()
    DriveBackupWork.cancel(context)
  }

  /** Backs up now unless nothing changed since the last one; false when it couldn't. */
  suspend fun backUp(force: Boolean = false): Boolean =
    lock.withLock {
      val email = mutable.value.account ?: return false
      mutable.update { it.copy(busy = true) }
      try {
        val token = token(authorize(email))
        val made = backup.make()
        try {
          if (force || made.digest != prefs.getString(DIGEST, null)) {
            withContext(Dispatchers.IO) {
              upload(made, token)
              prune(token)
            }
          }
          val now = System.currentTimeMillis()
          prefs.edit().putLong(LAST_AT, now).putString(DIGEST, made.digest).remove(PROBLEM).apply()
          mutable.update { it.copy(lastAt = now, problem = null) }
          true
        } finally {
          made.file.delete()
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: NeedsConsent) {
        problem(ASK_AGAIN)
        false
      } catch (_: IOException) {
        problem("Couldn't reach Drive; trying again later")
        false
      } catch (_: Exception) {
        problem("The last backup didn't finish")
        false
      } finally {
        mutable.update { it.copy(busy = false) }
      }
    }

  /** Your backups in Drive, newest first. */
  suspend fun copies(): List<Copy> {
    val token = token(authorize(mutable.value.account ?: return emptyList()))
    return withContext(Dispatchers.IO) {
      val raw = get("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&orderBy=createdTime%20desc&pageSize=20&fields=files(id,size,appProperties)", token)
      val files = JSONObject(raw).optJSONArray("files") ?: return@withContext emptyList()
      (0 until files.length()).mapNotNull { i ->
        val file = files.getJSONObject(i)
        val manifest = file.optJSONObject("appProperties")?.optString("manifest")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        runCatching { Copy(file.getString("id"), Backup.Manifest.decode(manifest), file.optString("size").toLongOrNull() ?: 0) }.getOrNull()
      }
    }
  }

  /** Downloads [copy] and brings it in (see [Backup.restore]). */
  suspend fun restore(copy: Copy): BackupCounts {
    val token = token(authorize(mutable.value.account ?: throw IOException("Drive isn't connected")))
    val file = File(context.cacheDir, "drive-restore.zip")
    try {
      withContext(Dispatchers.IO) {
        val request = Request.Builder().url("https://www.googleapis.com/drive/v3/files/${copy.id}?alt=media").header("Authorization", "Bearer $token").build()
        http.newCall(request).execute().use { response ->
          if (!response.isSuccessful) throw IOException("Drive answered ${response.code}")
          file.outputStream().use { response.body!!.byteStream().copyTo(it) }
        }
      }
      return file.inputStream().use { backup.restore(it) }
    } finally {
      file.delete()
    }
  }

  private fun problem(words: String) {
    prefs.edit().putString(PROBLEM, words).apply()
    mutable.update { it.copy(problem = words) }
  }

  // A resumable upload: one request for the session, one for the bytes, whatever the size.
  private fun upload(made: Backup.Made, token: String) {
    // appProperties values are capped at 124 bytes with their key, so the manifest is kept short.
    val metadata =
      JSONObject()
        .put("name", Backup.fileName(made.manifest.created))
        .put("parents", org.json.JSONArray().put("appDataFolder"))
        .put("appProperties", JSONObject().put("manifest", made.manifest.encodeShort()))
    val start =
      Request.Builder()
        .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable")
        .header("Authorization", "Bearer $token")
        .post(metadata.toString().toRequestBody(JSON))
        .build()
    val session = http.newCall(start).execute().use { response ->
      if (!response.isSuccessful) throw IOException("Drive answered ${response.code}")
      response.header("Location") ?: throw IOException("Drive gave no upload address")
    }
    val put = Request.Builder().url(session).put(made.file.asRequestBody(ZIP)).build()
    http.newCall(put).execute().use { if (!it.isSuccessful) throw IOException("Drive answered ${it.code}") }
  }

  private fun prune(token: String) {
    val raw = get("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&orderBy=createdTime%20desc&pageSize=100&fields=files(id)", token)
    val files = JSONObject(raw).optJSONArray("files") ?: return
    for (i in KEEP until files.length()) {
      val id = files.getJSONObject(i).getString("id")
      val request = Request.Builder().url("https://www.googleapis.com/drive/v3/files/$id").header("Authorization", "Bearer $token").delete().build()
      runCatching { http.newCall(request).execute().close() }
    }
  }

  private fun get(url: String, token: String): String {
    val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
    return http.newCall(request).execute().use { response ->
      if (!response.isSuccessful) throw IOException("Drive answered ${response.code}")
      response.body!!.string()
    }
  }

  private suspend fun authorize(email: String?): AuthorizationResult {
    val builder = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
    // SELECT_ACCOUNT overrides setAccount in Google's SDK, so never both.
    if (email == null) builder.setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT) else builder.setAccount(Account(email, "com.google"))
    return withTimeoutOrNull(30_000) { client.authorize(builder.build()).await() } ?: throw IOException("Google didn't answer")
  }

  private fun token(result: AuthorizationResult): String {
    if (result.hasResolution()) throw NeedsConsent(result.pendingIntent!!)
    if (!result.grantedScopes.contains(SCOPE)) throw IOException("Drive wasn't allowed")
    return result.accessToken?.takeIf(String::isNotBlank) ?: throw IOException("Google gave no token")
  }

  companion object {
    const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    const val ASK_AGAIN = "Google needs you to allow Drive again"
    private const val KEEP = 5
    private const val ACCOUNT = "account"
    private const val LAST_AT = "last-at"
    private const val DIGEST = "digest"
    private const val PROBLEM = "problem"
    private val JSON = "application/json; charset=UTF-8".toMediaType()
    private val ZIP = "application/zip".toMediaType()
  }
}

/** The manifest without the format field, short enough for one Drive appProperty. */
private fun Backup.Manifest.encodeShort(): String =
  JSONObject()
    .put("created", created)
    .put("device", device.take(24))
    .put("app", app.take(12))
    .put("likes", counts.likes)
    .put("plays", counts.plays)
    .toString()

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
  addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
  addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
  addOnCanceledListener { continuation.cancel() }
}

/** The daily turn, while Daylight isn't on screen. */
class DriveBackupWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val drive = (applicationContext as DaylightApp).driveBackup
    if (drive.state.value.account == null) return Result.success()
    return if (drive.backUp()) Result.success() else Result.retry()
  }

  companion object {
    private const val NAME = "drive-backup"

    fun schedule(context: Context) {
      val request =
        PeriodicWorkRequestBuilder<DriveBackupWork>(1, TimeUnit.DAYS)
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
          .setInitialDelay(1, TimeUnit.DAYS)
          .build()
      WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)
  }
}
