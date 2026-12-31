// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything of yours Daylight keeps on the phone, as one file: the library's database without its
 * caches, the preferences you chose, playlist covers and import leftovers. Sign-ins aren't in it
 * (they're sealed to this phone's keystore), nor downloads (the songs come back on request).
 *
 * The file is a zip: manifest.json, library.db, prefs.json, files/<dir>/<name>. Entries carry a
 * fixed time, so the same data makes the same bytes and [Made.digest] says whether anything changed.
 */
class Backup(private val context: Context, private val library: LibraryStore) {
  data class Manifest(val created: Long, val device: String, val app: String, val counts: BackupCounts) {
    fun encode(): String =
      JSONObject()
        .put("format", FORMAT)
        .put("created", created)
        .put("device", device)
        .put("app", app)
        .put("likes", counts.likes)
        .put("plays", counts.plays)
        .put("queued", counts.queued)
        .toString()

    companion object {
      fun decode(raw: String): Manifest {
        val json = JSONObject(raw)
        if (json.optInt("format") > FORMAT) throw BackupTooNew()
        return Manifest(
          json.getLong("created"),
          json.optString("device"),
          json.optString("app"),
          BackupCounts(json.optInt("likes"), json.optInt("plays"), json.optInt("queued")),
        )
      }
    }
  }

  /** A backup written to [file]; [digest] covers everything but when it was made. */
  class Made(val file: File, val manifest: Manifest, val digest: String)

  /** Writes a backup into the cache; the caller sends it where it goes, then deletes it. */
  suspend fun make(): Made =
    withContext(Dispatchers.IO) {
      val work = workDir()
      try {
        val db = File(work, "library.db")
        val counts = library.exportTo(db)
        val manifest = Manifest(System.currentTimeMillis(), deviceName(), com.sh1vvy.daylight.next.BuildConfig.VERSION_NAME, counts)
        val out = File(context.cacheDir, "daylight-backup.zip")
        val digest = MessageDigest.getInstance("SHA-256")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
          fun put(name: String, bytes: ByteArray, counted: Boolean = true) {
            zip.putNextEntry(ZipEntry(name).apply { time = FIXED_TIME })
            zip.write(bytes)
            zip.closeEntry()
            if (counted) {
              digest.update(name.toByteArray())
              digest.update(bytes)
            }
          }
          put(MANIFEST, manifest.encode().toByteArray(), counted = false)
          put(DATABASE, db.readBytes())
          put(PREFS, preferences().toString().toByteArray())
          for (dir in KEPT_DIRS)
            File(context.filesDir, dir).listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }.sortedBy { it.name }.forEach {
              put("files/$dir/${it.name}", it.readBytes())
            }
        }
        Made(out, manifest, digest.digest().joinToString("") { "%02x".format(it) })
      } finally {
        work.deleteRecursively()
      }
    }

  /** Reads only the manifest, to say what a backup holds before you restore it. */
  suspend fun peek(input: InputStream): Manifest =
    withContext(Dispatchers.IO) {
      ZipInputStream(input.buffered()).use { zip ->
        while (true) {
          val entry = zip.nextEntry ?: break
          if (entry.name == MANIFEST) return@withContext Manifest.decode(zip.readBytes().toString(Charsets.UTF_8))
        }
        throw NotABackup()
      }
    }

  /**
   * Brings a backup in beside what's here (see [LibraryStore.mergeFrom]): preferences from the
   * backup win, covers already here are kept. Checks the whole file before touching anything.
   */
  suspend fun restore(input: InputStream): BackupCounts =
    withContext(Dispatchers.IO) {
      val work = workDir()
      try {
        var manifest: Manifest? = null
        var prefs: JSONObject? = null
        val db = File(work, "library.db")
        val files = File(work, "files")
        ZipInputStream(input.buffered()).use { zip ->
          var total = 0L
          while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name
            when {
              name == MANIFEST -> manifest = Manifest.decode(zip.readBytes().toString(Charsets.UTF_8))
              name == PREFS -> prefs = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
              name == DATABASE -> db.outputStream().use { total += zip.copyTo(it) }
              name.startsWith("files/") -> {
                val parts = name.split('/')
                // Only the directories a backup writes, one level deep, and plain names.
                if (parts.size != 3 || parts[1] !in KEPT_DIRS || !SAFE_NAME.matches(parts[2])) continue
                val target = File(files, "${parts[1]}/${parts[2]}").apply { parentFile?.mkdirs() }
                target.outputStream().use { total += zip.copyTo(it) }
              }
            }
            if (total > MAX_BYTES) throw NotABackup()
          }
        }
        if (manifest == null || !db.exists()) throw NotABackup()
        val counts = library.mergeFrom(db)
        prefs?.let(::restorePreferences)
        for (dir in KEPT_DIRS) {
          val into = File(context.filesDir, dir)
          File(files, dir).listFiles().orEmpty().forEach { file ->
            val target = File(into, file.name)
            if (!target.exists()) {
              into.mkdirs()
              file.copyTo(target)
            }
          }
        }
        counts
      } finally {
        work.deleteRecursively()
      }
    }

  // The name you gave the phone ("Sam's Phone"), else its model.
  private fun deviceName(): String =
    android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.takeIf(String::isNotBlank)
      ?: Build.MODEL.orEmpty()

  private fun workDir() = File(context.cacheDir, "backup-work").apply {
    deleteRecursively()
    mkdirs()
  }

  private fun preferences(): JSONObject {
    val all = JSONObject()
    for (name in KEPT_PREFS) {
      val values = JSONObject()
      context.getSharedPreferences(name, Context.MODE_PRIVATE).all.toSortedMap().forEach { (key, value) ->
        val typed =
          when (value) {
            is Boolean -> JSONObject().put("b", value)
            is Int -> JSONObject().put("i", value)
            is Long -> JSONObject().put("l", value)
            is Float -> JSONObject().put("f", value.toDouble())
            is String -> JSONObject().put("s", value)
            is Set<*> -> JSONObject().put("set", JSONArray(value.filterIsInstance<String>().sorted()))
            else -> null
          }
        if (typed != null) values.put(key, typed)
      }
      if (values.length() > 0) all.put(name, values)
    }
    return all
  }

  private fun restorePreferences(all: JSONObject) {
    for (name in KEPT_PREFS) {
      val values = all.optJSONObject(name) ?: continue
      val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
      for (key in values.keys()) {
        val typed = values.getJSONObject(key)
        when {
          typed.has("b") -> editor.putBoolean(key, typed.getBoolean("b"))
          typed.has("i") -> editor.putInt(key, typed.getInt("i"))
          typed.has("l") -> editor.putLong(key, typed.getLong("l"))
          typed.has("f") -> editor.putFloat(key, typed.getDouble("f").toFloat())
          typed.has("s") -> editor.putString(key, typed.getString("s"))
          typed.has("set") -> editor.putStringSet(key, typed.getJSONArray("set").let { a -> (0 until a.length()).map(a::getString).toSet() })
        }
      }
      // Written before the restart, not whenever.
      editor.commit()
    }
  }

  companion object {
    private const val FORMAT = 1
    private const val MANIFEST = "manifest.json"
    private const val DATABASE = "library.db"
    private const val PREFS = "prefs.json"
    private const val FIXED_TIME = 315532800000L // 1980-01-01, zip's own epoch
    private const val MAX_BYTES = 512L * 1024 * 1024
    private val SAFE_NAME = Regex("[A-Za-z0-9._-]{1,160}")

    /**
     * Choices you made. Left out: sign-in and key stores (gate, jam), this phone's pairings and
     * caches (airplay, downloads, fm-usage, widgets, the sky's last minute, the launch's swirl day).
     */
    private val KEPT_PREFS = listOf("sound", "start", "tips", "daylight-lock")
    private val KEPT_DIRS = listOf("playlist-covers", "import-leftovers")

    fun fileName(at: Long = System.currentTimeMillis()): String =
      "Daylight " + java.text.SimpleDateFormat("yyyy-MM-dd HHmm", java.util.Locale.ROOT).format(java.util.Date(at)) + ".daylight"

    /** Starts Daylight over, so every screen and the player read what was restored. */
    fun restartApp(context: Context) {
      val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
      context.startActivity(Intent.makeRestartActivityTask(launch.component))
      Runtime.getRuntime().exit(0)
    }
  }
}

class NotABackup : IllegalStateException("This file isn't a Daylight backup")

/** Writes [made] to [out] (a file you picked, or Drive's upload). */
fun Backup.Made.copyTo(out: OutputStream) = file.inputStream().use { it.copyTo(out) }
