// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.data.Backup
import com.sh1vvy.daylight.next.data.BackupCounts
import com.sh1vvy.daylight.next.data.BackupTooNew
import com.sh1vvy.daylight.next.data.DriveBackup
import com.sh1vvy.daylight.next.data.NotABackup
import com.sh1vvy.daylight.next.data.copyTo
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Backup: your library to your Google Drive once a day, or to a file you keep. Restoring joins a
 * backup to what's on the phone (nothing here is taken away), then Daylight starts again.
 */
@Composable
internal fun BackupSettings() {
  val c = LocalDaylightColors.current
  val context = LocalContext.current
  val app = context.applicationContext as DaylightApp
  val drive by app.driveBackup.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val arrivals = rememberArrivals(2)

  var copies by remember { mutableStateOf<List<DriveBackup.Copy>?>(null) }
  var saying by remember { mutableStateOf<String?>(null) }
  var savingFile by remember { mutableStateOf(false) }
  // A restore waits for a second tap in its own row: which backup, and what it holds.
  var asking by remember { mutableStateOf<Pending?>(null) }
  var restoring by remember { mutableStateOf(false) }

  LaunchedEffect(drive.account, drive.lastAt) {
    copies = if (drive.account == null) null else runCatching { app.driveBackup.copies() }.getOrNull()
  }

  suspend fun connect(consent: android.content.Intent? = null, ask: (DriveBackup.NeedsConsent) -> Unit) {
    try {
      app.driveBackup.connect(consent)
      saying = null
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (needs: DriveBackup.NeedsConsent) {
      ask(needs)
    } catch (_: Exception) {
      saying = "Google Drive didn't answer. Try again in a moment."
    }
  }
  val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
    if (result.data != null) scope.launch { connect(result.data) { saying = "Drive wasn't allowed." } }
  }
  fun turnOn() = scope.launch { connect { consent.launch(IntentSenderRequest.Builder(it.intent).build()) } }

  fun restore(pending: Pending) {
    restoring = true
    scope.launch {
      val counts =
        runCatching {
          when (pending) {
            is Pending.Drive -> app.driveBackup.restore(pending.copy)
            is Pending.File -> context.contentResolver.openInputStream(pending.uri)!!.use { app.backup.restore(it) }
          }
        }
      counts.onSuccess {
        saying = "Restored. Daylight is starting again…"
        delay(1_200)
        Backup.restartApp(context)
      }
      counts.onFailure {
        restoring = false
        asking = null
        saying = failure(it)
      }
    }
  }

  val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    savingFile = true
    scope.launch {
      saying =
        runCatching {
          val made = app.backup.make()
          try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.contentResolver.openOutputStream(uri)!!.use(made::copyTo) }
          } finally {
            made.file.delete()
          }
          "Saved: ${counted(made.manifest.counts)}."
        }.getOrElse { "Couldn't save the file." }
      savingFile = false
    }
  }
  val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      runCatching { context.contentResolver.openInputStream(uri)!!.use { app.backup.peek(it) } }
        .onSuccess { asking = Pending.File(uri, it) }
        .onFailure { saying = failure(it) }
    }
  }

  saying?.let {
    Text(it, Modifier.padding(horizontal = Space.page).padding(top = 12.dp), style = Voice.copy(fontSize = 14.sp), color = c.text)
  }

  // Drive needs an OAuth client registered for this build's signing key; without one there's only the file.
  if (app.googleAuthorization.configured || drive.account != null) {
    SettingsGroup("Google Drive", arrivals[0]) {
      val account = drive.account
      SettingRow(
        Icons.Rounded.CloudUpload,
        if (account == null) "Back up to Google Drive" else "Backing up daily",
        when {
          account == null -> null
          drive.busy -> "Backing up now…"
          drive.problem != null -> drive.problem
          else -> account + (drive.lastAt?.let { " · ${backupWhen(it)}" } ?: "")
        },
      ) {
        when {
          account == null -> TextAction("Turn on") { turnOn() }
          drive.problem == DriveBackup.ASK_AGAIN -> TextAction("Allow") { turnOn() }
          else -> TextAction("Back up now", !drive.busy && !restoring) { scope.launch { app.driveBackup.backUp(force = true) } }
        }
      }
      if (account != null) {
        copies.orEmpty().forEach { copy ->
          Hairline()
          val pending = asking
          val here = pending is Pending.Drive && pending.copy.id == copy.id
          SettingRow(
            Icons.Rounded.History,
            stamp(context, copy.manifest.created),
            if (here) "Merges, then Daylight restarts" else listOf(copy.manifest.device.takeIf(String::isNotBlank), counted(copy.manifest.counts)).filterNotNull().joinToString(" · "),
          ) { RestoreActions(here, restoring, onAsk = { asking = Pending.Drive(copy) }, onKeep = { asking = null }, onRestore = { restore(Pending.Drive(copy)) }) }
        }
        Hairline()
        SettingRow(Icons.Rounded.CloudOff, "Stop backing up", "Copies in Drive stay") {
          TextAction("Turn off", quiet = true) { app.driveBackup.disconnect() }
        }
      }
    }
  }

  SettingsGroup("A file", arrivals[1]) {
    SettingRow(Icons.Rounded.SaveAlt, "Save a backup", null) {
      TextAction(if (savingFile) "Saving…" else "Save", !savingFile && !restoring) { save.launch(Backup.fileName()) }
    }
    Hairline()
    val pending = asking
    val file = pending as? Pending.File
    SettingRow(
      Icons.Rounded.FolderOpen,
      if (file != null) stamp(context, file.manifest.created) else "Restore from a file",
      if (file != null) listOf(file.manifest.device.takeIf(String::isNotBlank), counted(file.manifest.counts)).filterNotNull().joinToString(" · ") + ". Merges, then Daylight restarts"
      else null,
    ) {
      if (file != null) RestoreActions(true, restoring, onAsk = {}, onKeep = { asking = null }, onRestore = { restore(file) })
      else TextAction("Choose", !restoring) { open.launch(arrayOf("*/*")) }
    }
  }
}

private sealed interface Pending {
  data class Drive(val copy: DriveBackup.Copy) : Pending

  data class File(val uri: Uri, val manifest: Backup.Manifest) : Pending
}

@Composable
private fun RestoreActions(asking: Boolean, restoring: Boolean, onAsk: () -> Unit, onKeep: () -> Unit, onRestore: () -> Unit) {
  if (!asking) TextAction("Restore", !restoring, onClick = onAsk)
  else {
    TextAction("Cancel", !restoring, quiet = true, onClick = onKeep)
    TextAction(if (restoring) "Restoring…" else "Restore", !restoring, onClick = onRestore)
  }
}

private fun failure(error: Throwable): String =
  when (error) {
    is BackupTooNew -> "This backup was made by a newer Daylight. Update first."
    is NotABackup -> "That file isn't a Daylight backup."
    is java.io.IOException -> "Couldn't reach Google Drive."
    else -> "The restore didn't finish."
  }

private fun counted(counts: BackupCounts): String =
  listOfNotNull(
    counts.likes.takeIf { it > 0 }?.let { if (it == 1) "1 like" else "%,d likes".format(it) },
    counts.plays.takeIf { it > 0 }?.let { if (it == 1) "1 play" else "%,d plays".format(it) },
  ).joinToString(" · ").ifEmpty { "nothing yet" }

private fun stamp(context: android.content.Context, at: Long): String =
  DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/** "backed up 3 hours ago". */
internal fun backupWhen(at: Long): String =
  if (System.currentTimeMillis() - at < DateUtils.MINUTE_IN_MILLIS) "backed up just now"
  else "backed up " + DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar(Char::lowercase)
