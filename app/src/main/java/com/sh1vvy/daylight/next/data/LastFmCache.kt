// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sh1vvy.daylight.core.OutsideListen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Last.fm history copy, in the app's cache: it's Last.fm's data, so clearing the cache (in
 * Android's settings, or the system making room) costs a re-import, never anything of the user's.
 * Whether the import finished is kept here too, so an emptied cache starts it again by itself.
 * The user's own plays, likes and the Last.fm sign-in live elsewhere and stay.
 */
class LastFmCache(context: Context) {
  private val helper = Database(context.applicationContext)
  private val mutex = Mutex()

  /** Saves scrobbles for [user]; ones already kept are ignored. Returns how many were new. */
  suspend fun save(user: String, rows: List<LastFmScrobble>): Int = write { db ->
    rows.count { s ->
      db.insertWithOnConflict(
        "scrobbles",
        null,
        ContentValues().apply {
          put("user", user)
          put("at", s.at)
          put("artist", s.artist)
          put("title", s.title)
          put("album", s.album)
          put("mbid", s.mbid)
          put("image", s.image?.let(LastFmParse::imageKey))
          put("loved", if (s.loved) 1 else 0)
        },
        SQLiteDatabase.CONFLICT_IGNORE,
      ) != -1L
    }
  }

  /** How much of [user]'s history is kept: count, oldest and newest (epoch millis); null if none. */
  suspend fun span(user: String): ScrobbleSpan? = read { db ->
    db.rawQuery("SELECT COUNT(*), MIN(at), MAX(at) FROM scrobbles WHERE user=?", arrayOf(user)).use {
      if (it.moveToFirst() && it.getLong(0) > 0) ScrobbleSpan(it.getLong(0), it.getLong(1), it.getLong(2)) else null
    }
  }

  /** [user]'s history for the listening log, oldest first. Covers come back as URLs. */
  suspend fun listens(user: String): List<OutsideListen> = read { db ->
    db.rawQuery("SELECT at,artist,title,album,image FROM scrobbles WHERE user=? ORDER BY at", arrayOf(user)).use { c ->
      // Most songs repeat: share their strings.
      val strings = HashMap<String, String>()
      fun shared(s: String) = strings.getOrPut(s) { s }
      buildList(c.count) {
        while (c.moveToNext())
          add(
            OutsideListen(
              shared(c.getString(1)),
              shared(c.getString(2)),
              if (c.isNull(3)) null else shared(c.getString(3)),
              if (c.isNull(4)) null else shared(LastFmParse.imageUrl(c.getString(4))),
              c.getLong(0),
            )
          )
      }
    }
  }

  /** Whether [user]'s history has been read back to its start. */
  suspend fun complete(user: String): Boolean = read { db ->
    db.rawQuery("SELECT 1 FROM imports WHERE user=?", arrayOf(user)).use { it.moveToFirst() }
  }

  /** How many scrobbles Last.fm said [user] has, for showing the import's progress. */
  suspend fun total(user: String): Long? = read { db ->
    db.rawQuery("SELECT total FROM totals WHERE user=?", arrayOf(user)).use { if (it.moveToFirst()) it.getLong(0) else null }
  }

  suspend fun total(user: String, total: Long) = write { db ->
    db.insertWithOnConflict("totals", null, ContentValues().apply {
      put("user", user)
      put("total", total)
    }, SQLiteDatabase.CONFLICT_REPLACE)
    Unit
  }

  suspend fun markComplete(user: String) = write { db ->
    db.insertWithOnConflict("imports", null, ContentValues().apply {
      put("user", user)
      put("at", System.currentTimeMillis())
    }, SQLiteDatabase.CONFLICT_REPLACE)
    Unit
  }

  /**
   * Packs the file down after an import: rows arrive newest to oldest, which leaves the key-ordered
   * table's pages half full (24.5 MB for 96k scrobbles, 12 MB packed).
   */
  suspend fun compact() =
    withContext(Dispatchers.IO) {
      mutex.withLock {
        val db = helper.writableDatabase
        db.execSQL("VACUUM")
        // VACUUM goes through the write-ahead log, which keeps its size until truncated.
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
      }
    }

  /** Forgets [user]'s history (disconnecting). */
  suspend fun forget(user: String) = write { db ->
    db.delete("scrobbles", "user=?", arrayOf(user))
    db.delete("imports", "user=?", arrayOf(user))
    db.delete("totals", "user=?", arrayOf(user))
    Unit
  }

  private suspend fun <T> read(block: (SQLiteDatabase) -> T): T =
    withContext(Dispatchers.IO) { mutex.withLock { block(helper.readableDatabase) } }

  private suspend fun <T> write(block: (SQLiteDatabase) -> T): T =
    withContext(Dispatchers.IO) {
      mutex.withLock {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
          block(db).also { db.setTransactionSuccessful() }
        } finally {
          db.endTransaction()
        }
      }
    }

  private class Database(context: Context) : SQLiteOpenHelper(context, File(context.cacheDir, "lastfm-history.db").path, null, 2) {
    init {
      setWriteAheadLoggingEnabled(true)
    }

    // Stored in key order (no rowid, no second copy of the key). image: the cover's file name on
    // Last.fm's image host (LastFmParse.imageKey).
    override fun onCreate(db: SQLiteDatabase) {
      db.execSQL(
        "CREATE TABLE scrobbles(user TEXT NOT NULL,at INTEGER NOT NULL,artist TEXT NOT NULL,title TEXT NOT NULL,album TEXT,mbid TEXT,image TEXT,loved INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(user,at,artist,title)) WITHOUT ROWID"
      )
      db.execSQL("CREATE TABLE imports(user TEXT PRIMARY KEY,at INTEGER NOT NULL)")
      createTotals(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
      if (oldVersion < 2) createTotals(db)
    }

    private fun createTotals(db: SQLiteDatabase) = db.execSQL("CREATE TABLE totals(user TEXT PRIMARY KEY,total INTEGER NOT NULL)")
  }
}
