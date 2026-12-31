// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.updates

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sh1vvy.daylight.next.AppUpdates
import com.sh1vvy.daylight.next.BuildConfig
import com.sh1vvy.daylight.next.DaylightApp
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.Voice
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.pressable

/** What latest.json says is out: the build's versionCode and name, a few lines of what's new, the APK's size and SHA-256. */
internal data class Release(val code: Long, val name: String, val notes: List<String>, val size: Long, val sha256: String) {
  companion object {
    private const val MAX_SIZE = 400L * 1024 * 1024

    /** latest.json, or null when anything in it is missing or off. */
    fun parse(text: String): Release? =
      runCatching {
          val o = JSONObject(text)
          val notes = o.optJSONArray("notes")
          Release(
            code = o.getLong("versionCode"),
            name = o.getString("versionName"),
            notes = List(notes?.length() ?: 0) { notes!!.getString(it) }.filter { it.isNotBlank() }.take(5),
            size = o.getLong("size"),
            sha256 = o.getString("sha256").lowercase(),
          )
        }
        .getOrNull()
        ?.takeIf { it.code > 0 && it.name.isNotBlank() && it.size in 1..MAX_SIZE && it.sha256.matches(Regex("[0-9a-f]{64}")) }
  }
}

/**
 * Daylight keeps itself current. It asks its [UpdateFeed] what the newest build is (on open, and
 * about once a day in the background), downloads it (Settings shows its progress, can pause and
 * resume it, and can check on demand), and checks its SHA-256; Android checks it's signed with the
 * same key. Then a sheet offers it: "Update now" installs it there and then (Daylight closes for a
 * moment); "Later" installs it quietly the next time Daylight is out of sight and nothing is
 * playing. The first time, Android itself asks whether Daylight may install updates; after that,
 * on Android 12+, it goes through on its own. Afterwards a quiet note says what it's on now.
 */
internal object Updates : AppUpdates {
  private const val TAG = "Updates"
  private val feed: UpdateFeed = if (BuildConfig.UPDATE_CHANNEL == "public") PublicFeed else PrivateFeed
  private const val PREFS = "keepsake-updates"
  private const val CHECKED = "checked"
  private const val READY_CODE = "readyCode"
  private const val READY_NAME = "readyName"
  private const val READY_SHA = "readySha"
  private const val READY_SIZE = "readySize"
  private const val READY_NOTES = "readyNotes"
  private const val LATER = "later"
  private const val INSTALLING = "installing"
  private const val DECLINED_AT = "declinedAt"
  private const val SKIP = "skip"
  private const val FAILURES = "failures"
  private const val SET_ASIDE = "setAside"
  private const val PAUSED = "paused"
  private const val PART_CODE = "partCode"
  private const val PART_NAME = "partName"
  private const val PART_SIZE = "partSize"
  private const val WORK = "keepsake-updates"
  private const val OPEN_CHECK_MS = 15 * 60_000L
  private const val DAY_MS = 24 * 60 * 60_000L

  private val checking = Mutex()
  @Volatile private var installing = false
  @Volatile private var front: WeakReference<Activity>? = null

  /** The update on the phone, checked and waiting to go in. */
  private var ready by mutableStateOf<Release?>(null)
  /** The download under way: its name and how far along (0..1). */
  private var downloading by mutableStateOf<Pair<String, Float>?>(null)
  /** A newer build to download (found, not yet on the phone). */
  private var found by mutableStateOf<Release?>(null)
  /** The download was paused; where it stopped. */
  private var paused by mutableStateOf(false)
  private var pausedAt by mutableStateOf<Pair<String, Float>?>(null)
  /** Settings asked and is waiting for the answer. */
  private var checkingNow by mutableStateOf(false)
  /** The last check asked for in Settings couldn't reach the server. */
  private var unreachable by mutableStateOf(false)
  private var lastChecked by mutableStateOf(0L)
  @Volatile private var job: Job? = null
  /** Whether the sheet is up. */
  private var offering by mutableStateOf(false)
  /** "Update now" was tapped and it's going in. */
  private var updatingNow by mutableStateOf(false)

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  private fun file(context: Context) = File(context.filesDir, "updates/daylight.apk")
  private fun musicPlaying(context: Context) = (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive

  /** Whether Daylight installed the copy on the phone, so Android lets it update itself without asking. */
  private fun installedItself(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 30 &&
      runCatching { context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName }.getOrDefault(false)

  override fun started(app: DaylightApp) {
    val prefs = prefs(app)
    val installed = BuildConfig.VERSION_CODE.toLong()
    val wanted = prefs.getLong(INSTALLING, 0L)
    if (wanted in 1..installed) {
      app.notify("Updated to ${BuildConfig.VERSION_NAME}")
      prefs.edit().remove(INSTALLING).remove(FAILURES).remove(LATER).remove(DECLINED_AT).apply()
    }
    if (prefs.getLong(READY_CODE, 0L) <= installed || !file(app).exists()) forgetReady(app) else ready = storedReady(app)
    lastChecked = prefs.getLong(CHECKED, 0L)
    if (prefs.getLong(PAUSED, 0L) > installed) {
      paused = true
      val size = prefs.getLong(PART_SIZE, 0L)
      pausedAt = prefs.getString(PART_NAME, "").orEmpty() to (if (size > 0) (part(app).length().toFloat() / size).coerceIn(0f, 1f) else 0f)
    } else {
      prefs.edit().remove(PAUSED).apply()
    }
    WorkManager.getInstance(app).enqueueUniquePeriodicWork(
      WORK,
      ExistingPeriodicWorkPolicy.UPDATE,
      PeriodicWorkRequestBuilder<UpdateWork>(1, TimeUnit.DAYS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build(),
    )
  }

  override fun opened(activity: Activity) {
    front = WeakReference(activity)
    val app = activity.application as DaylightApp
    offerIfDue(app)
    if (System.currentTimeMillis() - prefs(app).getLong(CHECKED, 0L) > OPEN_CHECK_MS) {
      app.applicationScope.launch { check(app) }
    }
  }

  override fun left(activity: Activity) {
    if (front?.get() === activity) front = null
    val app = activity.application as DaylightApp
    app.applicationScope.launch { installIfQuiet(app) }
  }

  /** Puts the sheet up for a ready update that hasn't been answered (or was refused to Android today). */
  private fun offerIfDue(context: Context) {
    val release = ready ?: return
    val prefs = prefs(context)
    if (updatingNow || prefs.getLong(LATER, 0L) == release.code) return
    if (System.currentTimeMillis() - prefs.getLong(DECLINED_AT, 0L) < DAY_MS) return
    offering = true
  }

  /** Installs the update answered with "Later", if Daylight is out of sight and nothing is playing. */
  suspend fun installIfQuiet(app: DaylightApp) {
    val release = ready ?: return
    if (prefs(app).getLong(LATER, 0L) != release.code) return
    if (front?.get() == null && !musicPlaying(app)) install(app)
  }

  /** Asks what's out; downloads and checks it when it's newer than this build (unless it's paused). */
  suspend fun check(app: DaylightApp, manual: Boolean = false, resume: Boolean = false) {
    if (!checking.tryLock()) return
    job = coroutineContext[Job]
    checkingNow = manual
    if (manual) unreachable = false
    try {
      withContext(Dispatchers.IO) { fetch(app, manual, resume) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "check failed: $e")
      if (manual) unreachable = true
    } finally {
      checkingNow = false
      downloading = null
      job = null
      checking.unlock()
    }
  }

  /** "Check for updates" in Settings. */
  fun checkNow(app: DaylightApp) {
    app.applicationScope.launch { check(app, manual = true) }
  }

  /** Stops the download where it is; [resume] picks it up from there. */
  fun pause(app: DaylightApp) {
    val code = found?.code ?: return
    pausedAt = downloading ?: ((found?.name ?: "") to 0f)
    paused = true
    prefs(app).edit().putLong(PAUSED, code).apply()
    job?.cancel()
  }

  fun resume(app: DaylightApp) {
    paused = false
    prefs(app).edit().remove(PAUSED).apply()
    app.applicationScope.launch { check(app, manual = true, resume = true) }
  }

  private suspend fun fetch(app: DaylightApp, manual: Boolean, resume: Boolean) {
    val prefs = prefs(app)
    val ctx = coroutineContext
    val text =
      feed.latest(app) { c ->
        if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null.also { Log.w(TAG, "latest: ${c.responseCode}") }
      } ?: run { if (manual) unreachable = true; return }
    val release = Release.parse(text) ?: run { Log.w(TAG, "latest.json unreadable"); if (manual) unreachable = true; return }
    // Counted as checked once there's nothing left to fetch; a download cut short tries again next open.
    val done = {
      val now = System.currentTimeMillis()
      prefs.edit().putLong(CHECKED, now).apply()
      lastChecked = now
    }
    if (release.code <= BuildConfig.VERSION_CODE || (!manual && release.code == prefs.getLong(SKIP, 0L))) {
      found = null
      return done()
    }
    if (ready?.code == release.code && file(app).exists()) return done()
    found = release
    val pausedCode = prefs.getLong(PAUSED, 0L)
    if (pausedCode != 0L && pausedCode != release.code) {
      // A newer build replaced the paused one.
      prefs.edit().remove(PAUSED).apply()
      paused = false
    } else if (pausedCode == release.code && !resume) {
      paused = true
      if (pausedAt == null) pausedAt = release.name to partFraction(app, release)
      return done()
    }
    val target = file(app)
    target.parentFile?.mkdirs()
    val part = part(app)
    if (prefs.getLong(PART_CODE, 0L) != release.code || part.length() > release.size) {
      part.delete()
      prefs.edit().putLong(PART_CODE, release.code).putString(PART_NAME, release.name).putLong(PART_SIZE, release.size).apply()
    }
    downloading = release.name to partFraction(app, release)
    val sha =
      if (part.length() == release.size) sha256(part)
      else
        feed.apk(app, release, part.length()) { c ->
          val append =
            when (c.responseCode) {
              206 -> true
              200 -> false
              else -> return@apk null.also { Log.w(TAG, "apk: ${c.responseCode}") }
            }
          val digest = MessageDigest.getInstance("SHA-256")
          var got = 0L
          if (append) {
            part.inputStream().use { input -> digestInto(digest, input) }
            got = part.length()
          }
          var shown = -1
          c.inputStream.use { input ->
            java.io.FileOutputStream(part, append).use { out ->
              val buffer = ByteArray(64 * 1024)
              while (true) {
                ctx.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
                got += n
                val percent = (got * 100 / release.size).toInt().coerceIn(0, 100)
                if (percent != shown) {
                  shown = percent
                  downloading = release.name to percent / 100f
                }
              }
            }
          }
          digest.digest().joinToString("") { "%02x".format(it) }
        }
    if (sha == null || sha != release.sha256 || part.length() != release.size || !part.renameTo(target)) {
      if (sha != null) {
        Log.w(TAG, "download didn't match latest.json (${part.length()} bytes, $sha)")
        part.delete()
      }
      if (manual) unreachable = sha == null
      return
    }
    prefs.edit()
      .putLong(READY_CODE, release.code)
      .putString(READY_NAME, release.name)
      .putString(READY_SHA, sha)
      .putLong(READY_SIZE, release.size)
      .putString(READY_NOTES, release.notes.joinToString("\n"))
      .remove(LATER)
      .remove(PAUSED)
      .remove(PART_CODE)
      .apply()
    done()
    Log.i(TAG, "ready: ${release.name} (${release.code})")
    ready = release
    found = null
    downloading = null
    withContext(Dispatchers.Main) { if (front?.get() != null) offerIfDue(app) }
  }

  private fun part(context: Context) = File(context.filesDir, "updates/daylight.apk.part")

  private fun partFraction(context: Context, release: Release): Float =
    if (prefs(context).getLong(PART_CODE, 0L) == release.code) (part(context).length().toFloat() / release.size).coerceIn(0f, 1f) else 0f

  private fun digestInto(digest: MessageDigest, input: java.io.InputStream) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val n = input.read(buffer)
      if (n < 0) break
      digest.update(buffer, 0, n)
    }
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { digestInto(digest, it) }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun storedReady(context: Context): Release? {
    val p = prefs(context)
    return Release(
        p.getLong(READY_CODE, 0L),
        p.getString(READY_NAME, null) ?: return null,
        p.getString(READY_NOTES, "").orEmpty().lines().filter { it.isNotBlank() },
        p.getLong(READY_SIZE, 0L),
        p.getString(READY_SHA, null) ?: return null,
      )
      .takeIf { it.code > BuildConfig.VERSION_CODE }
  }

  private fun forgetReady(context: Context) {
    file(context).delete()
    prefs(context).edit().remove(READY_CODE).remove(READY_NAME).remove(READY_SHA).remove(READY_SIZE).remove(READY_NOTES).remove(LATER).apply()
    ready = null
    offering = false
  }

  /** Hands the downloaded build to PackageInstaller (checked again first: it's what gets installed). */
  private suspend fun install(app: DaylightApp) {
    if (installing) return
    installing = true
    try {
      withContext(Dispatchers.IO) {
        val release = ready ?: return@withContext
        val apk = file(app)
        if (!apk.exists()) return@withContext forgetReady(app)
        val prefs = prefs(app)
        val digest = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { input ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
          }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
          Log.w(TAG, "downloaded update changed on disk; dropping it")
          forgetReady(app)
          return@withContext
        }
        val installer = app.packageManager.packageInstaller
        val params =
          PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
          }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
          apk.inputStream().use { input ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
              input.copyTo(out, 64 * 1024)
              session.fsync(out)
            }
          }
          prefs.edit().putLong(INSTALLING, release.code).apply()
          val status =
            PendingIntent.getBroadcast(
              app,
              id,
              Intent(app, UpdateReceiver::class.java).setPackage(app.packageName),
              PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
            )
          Log.i(TAG, "installing ${release.name} (${release.code})")
          session.commit(status.intentSender)
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "install failed: $e")
      updatingNow = false
    } finally {
      installing = false
    }
  }

  /** PackageInstaller's answer about a session. */
  fun status(context: Context, intent: Intent) {
    val prefs = prefs(context)
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
    Log.i(TAG, "status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        @Suppress("DEPRECATION")
        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        val activity = front?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (confirm != null && activity != null) {
          activity.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
          // Android wants a yes but Daylight is out of sight: drop this session and offer the
          // sheet again next time it's opened. (Abandoning it reports "aborted"; that isn't an answer.)
          prefs.edit().remove(INSTALLING).remove(LATER).putInt(SET_ASIDE, id).commit()
          if (id >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(id) }
        }
      }
      PackageInstaller.STATUS_SUCCESS -> prefs.edit().remove(FAILURES).apply()
      PackageInstaller.STATUS_FAILURE_ABORTED -> {
        if (id == prefs.getInt(SET_ASIDE, -1)) return
        // Android was told not now: the sheet comes back tomorrow (Settings still offers it).
        updatingNow = false
        prefs.edit().remove(INSTALLING).remove(LATER).putLong(DECLINED_AT, System.currentTimeMillis()).apply()
      }
      else -> {
        updatingNow = false
        val failures = prefs.getInt(FAILURES, 0) + 1
        val hopeless = status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || failures >= 3
        val code = prefs.getLong(READY_CODE, 0L)
        prefs.edit().remove(INSTALLING).putInt(FAILURES, if (hopeless) 0 else failures).apply()
        if (hopeless) {
          // A build that can't go on this phone isn't fetched again; the next one is.
          prefs.edit().putLong(SKIP, code).apply()
          forgetReady(context)
        }
      }
    }
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Offer() {
    val release = ready
    if (!offering || release == null) return
    val context = LocalContext.current
    val app = context.applicationContext as DaylightApp
    val c = LocalDaylightColors.current
    val firstTime = remember(release.code) { !installedItself(context) }
    val later = {
      offering = false
      prefs(context).edit().putLong(LATER, release.code).apply()
    }
    ModalBottomSheet(
      onDismissRequest = later,
      containerColor = c.background,
      contentColor = c.text,
      dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 8.dp).size(36.dp, 4.dp).background(c.text.copy(alpha = .22f), DaylightShape.Capsule)) },
    ) {
      Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 4.dp, bottom = 24.dp)) {
        Text("Daylight ${release.name} is ready", style = Voice.copy(fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-.3).sp), color = c.text)
        if (release.notes.isNotEmpty()) {
          Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            release.notes.forEach { Text(it, style = Voice.copy(fontSize = 16.sp, lineHeight = 22.sp), color = c.text) }
          }
        }
        Text(
          if (firstTime) "Android will ask you once to let Daylight update itself. Daylight closes for a moment while it updates."
          else "Daylight closes for a moment while it updates.",
          Modifier.padding(top = 14.dp),
          style = Voice.copy(fontSize = 14.sp, lineHeight = 20.sp),
          color = c.muted,
        )
        Row(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SheetButton("Later", strong = false, Modifier.weight(1f), onClick = later)
          SheetButton("Update now", strong = true, Modifier.weight(1f)) {
            offering = false
            updatingNow = true
            app.applicationScope.launch { install(app) }
          }
        }
      }
    }
  }

  /** Settings' updates: check, watch the download (pause, resume), install what's ready. */
  @Composable
  override fun SettingsLine() {
    val c = LocalDaylightColors.current
    val app = LocalContext.current.applicationContext as DaylightApp
    val download = downloading
    val release = ready
    val waiting = found
    Column(Modifier.padding(top = 16.dp).width(260.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      when {
        updatingNow -> Quiet("Updating…")
        release != null -> SheetButton("Install ${release.name}", strong = true, Modifier.padding(horizontal = 24.dp)) { offering = true }
        download != null -> {
          Progress("Downloading ${download.first}", download.second)
          SmallButton("Pause") { pause(app) }
        }
        paused -> {
          val at = pausedAt
          Progress("Paused${at?.first?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}", at?.second ?: 0f)
          SmallButton("Resume") { resume(app) }
        }
        checkingNow -> Quiet("Checking…")
        waiting != null -> {
          Quiet("${waiting.name} is out")
          SmallButton("Download") { resume(app) }
        }
        else -> {
          when {
            unreachable -> Quiet("Couldn't reach the update server")
            lastChecked > 0L -> Quiet("Up to date")
          }
          SmallButton("Check for updates") { checkNow(app) }
        }
      }
    }
  }

  @Composable
  private fun Quiet(text: String) {
    Text(text, style = Voice.copy(fontSize = 13.sp), color = LocalDaylightColors.current.muted)
  }

  @Composable
  private fun Progress(label: String, fraction: Float) {
    val c = LocalDaylightColors.current
    Text("$label · ${(fraction * 100).toInt()}%", style = Voice.copy(fontSize = 13.sp), color = c.muted)
    Box(Modifier.padding(top = 8.dp).width(200.dp).height(3.dp).background(c.text.copy(alpha = .12f), DaylightShape.Capsule)) {
      Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(c.accent, DaylightShape.Capsule))
    }
  }

  @Composable
  private fun SmallButton(label: String, onClick: () -> Unit) {
    val c = LocalDaylightColors.current
    Box(
      Modifier.padding(top = 10.dp)
        .heightIn(min = 44.dp)
        .background(c.surface, DaylightShape.Capsule)
        .pressable(onClickLabel = label, onClick = onClick)
        .padding(horizontal = 18.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, style = Voice.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.text)
    }
  }

  @Composable
  private fun SheetButton(label: String, strong: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalDaylightColors.current
    Box(
      modifier.heightIn(min = 52.dp)
        .background(if (strong) c.accent else c.surfaceHigh, DaylightShape.Capsule)
        .pressable(onClickLabel = label, onClick = onClick),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = if (strong) c.onAccent else c.text, maxLines = 1)
    }
  }
}

/** Receives PackageInstaller's status for Daylight's own update sessions (not exported). */
class UpdateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) = Updates.status(context, intent)
}

/** About once a day: look for an update and, if Daylight is out of sight and quiet, install it. */
class UpdateWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext as DaylightApp
    Updates.check(app)
    Updates.installIfQuiet(app)
    return Result.success()
  }
}
