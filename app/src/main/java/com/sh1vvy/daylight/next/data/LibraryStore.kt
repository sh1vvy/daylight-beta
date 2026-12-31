// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sh1vvy.daylight.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.sh1vvy.daylight.next.design.DaylightMode

/** All writes share a transaction lane. Updating metadata never REPLACEs a referenced track. */
class LibraryStore(context: Context, name: String = "daylight.db") : SearchCache {
  private val appContext = context.applicationContext
  private val helper = Database(appContext, name)
  /** Per-account feed snapshots live beside this database, one directory per store. */
  val snapshotDirectory =
    java.io.File(context.applicationContext.noBackupFilesDir, "snapshots/${name.removeSuffix(".db")}")
  private val mutex = Mutex()
  private var savedQueue: List<QueueEntry>? = null
  private val mutableLikes = MutableStateFlow<List<Track>>(emptyList())
  val likes = mutableLikes.asStateFlow()
  private val mutableTheme = MutableStateFlow(DaylightMode.DAYLIGHT.key)
  val theme = mutableTheme.asStateFlow()

  suspend fun setting(key: String): String? = read { db ->
    db.rawQuery("SELECT value FROM settings WHERE key=?", arrayOf(key)).use {
      if (it.moveToFirst()) it.getString(0) else null
    }
  }

  suspend fun setting(key: String, value: String) = write { db ->
    db.insertWithOnConflict(
      "settings",
      null,
      ContentValues().apply {
        put("key", key)
        put("value", value)
      },
      SQLiteDatabase.CONFLICT_REPLACE,
    )
    Unit
  }

  suspend fun cache(scope: String, key: String): String? = read { db ->
    db
      .rawQuery("SELECT payload FROM catalog_cache WHERE scope=? AND name=?", arrayOf(scope, key))
      .use { if (it.moveToFirst()) it.getString(0) else null }
  }

  suspend fun cache(scope: String, key: String, value: String) = write { db ->
    db.insertWithOnConflict(
      "catalog_cache",
      null,
      ContentValues().apply {
        put("scope", scope)
        put("name", key)
        put("payload", value)
      },
      SQLiteDatabase.CONFLICT_REPLACE,
    )
    // Collection previews are an LRU-like bounded metadata cache, not audio downloads.
    val collectionPrefix =
      when {
        key.startsWith("music-v1:collection:") -> "music-v1:collection:%"
        key.startsWith("collection:") -> "collection:%"
        else -> null
      }
    if (collectionPrefix != null)
      db.execSQL(
        "DELETE FROM catalog_cache WHERE scope=? AND name LIKE ? AND rowid NOT IN (SELECT rowid FROM catalog_cache WHERE scope=? AND name LIKE ? ORDER BY rowid DESC LIMIT 30)",
        arrayOf(scope, collectionPrefix, scope, collectionPrefix),
      )
    Unit
  }

  suspend fun dropCache(scope: String, vararg keys: String) = write { db ->
    keys.forEach { db.delete("catalog_cache", "scope=? AND name=?", arrayOf(scope, it)) }
  }

  suspend fun history(scope: String): List<Track> = read { db ->
    db
      .rawQuery(
        "SELECT t.* FROM listening h JOIN tracks t ON t.key=h.track_key WHERE h.scope=? ORDER BY h.played DESC LIMIT 50",
        arrayOf(scope),
      )
      .use { c -> buildList { while (c.moveToNext()) add(track(c)) } }
  }

  /** Logs a listen starting now and returns its row, for [heardFor] to fill in as it plays. */
  suspend fun recordListen(scope: String, track: Track): Long = write { db ->
    upsert(db, track)
    db.insertWithOnConflict(
      "listening",
      null,
      ContentValues().apply {
        put("scope", scope)
        put("track_key", track.key)
        put("played", System.currentTimeMillis())
      },
      SQLiteDatabase.CONFLICT_REPLACE,
    )
    db.execSQL(
      "DELETE FROM listening WHERE scope=? AND track_key NOT IN (SELECT track_key FROM listening WHERE scope=? ORDER BY played DESC LIMIT 100)",
      arrayOf(scope, scope),
    )
    // Every listen, with its time, so Home can learn what you play at each hour of the day. Kept
    // for good: Replay counts years of it, and a row is a few dozen bytes.
    db.insert(
      "plays",
      null,
      ContentValues().apply {
        put("scope", scope)
        put("track_key", track.key)
        put("at", System.currentTimeMillis())
        // Played here, so Last.fm can't have it yet (see LastFmSent).
        put("lastfm", LastFmSent.UNSENT)
      },
    )
  }

  /** How long a logged listen has actually played so far, in ms. */
  suspend fun heardFor(play: Long, ms: Long) = write { db ->
    db.execSQL("UPDATE plays SET heard=? WHERE rowid=?", arrayOf(ms, play))
  }

  /**
   * When you listened to what: the play log, plus each recent song's last play for the time before
   * the log existed. Newest first.
   */
  suspend fun listens(scope: String): List<com.sh1vvy.daylight.core.Listen> = read { db ->
    val logged =
      db.rawQuery("SELECT t.*, p.at AS at, p.heard AS heard, p.origin AS origin FROM plays p JOIN tracks t ON t.key=p.track_key WHERE p.scope=? ORDER BY p.at DESC", arrayOf(scope))
        .use { c ->
          val heard = c.getColumnIndexOrThrow("heard")
          val origin = c.getColumnIndexOrThrow("origin")
          buildList {
            while (c.moveToNext()) {
              val from = if (c.isNull(origin)) null else c.getInt(origin)
              add(
                com.sh1vvy.daylight.core.Listen(
                  track(c),
                  c.getLong(c.getColumnIndexOrThrow("at")),
                  if (c.isNull(heard)) null else c.getLong(heard),
                  outside = from != null,
                  precision = PlayOrigin.precision(from),
                )
              )
            }
          }
        }
    // The last-play rows are written beside the log a moment apart, so they never match it exactly:
    // they only stand in for the time before the log began.
    val logStart = logged.filterNot { it.outside }.minOfOrNull { it.at } ?: Long.MAX_VALUE
    val last =
      db.rawQuery("SELECT t.*, h.played AS at FROM listening h JOIN tracks t ON t.key=h.track_key WHERE h.scope=? ORDER BY h.played DESC LIMIT 100", arrayOf(scope))
        .use { c -> buildList { while (c.moveToNext()) add(com.sh1vvy.daylight.core.Listen(track(c), c.getLong(c.getColumnIndexOrThrow("at")))) } }
        .filter { it.at < logStart }
    (logged + last).sortedByDescending { it.at }
  }

  /**
   * Brings in plays from the account's history elsewhere ([PlayOrigin]): each is skipped when [scope]
   * already has a play of the same song within its stretch ([ImportedPlay.from] to [ImportedPlay.until]),
   * played here or brought in before. Never sent to Last.fm ([LastFmSent.NEVER]): they weren't
   * played here, and the history they came from may well be on Last.fm already. Returns how many
   * were new.
   */
  suspend fun importPlays(scope: String, plays: List<ImportedPlay>): Int = write { db ->
    var added = 0
    for (p in plays) {
      val known =
        db.rawQuery("SELECT 1 FROM plays WHERE scope=? AND track_key=? AND at>=? AND at<? LIMIT 1", arrayOf(scope, p.track.key, p.from.toString(), p.until.toString())).use { it.moveToFirst() }
      if (known) continue
      upsert(db, p.track)
      db.insert(
        "plays",
        null,
        ContentValues().apply {
          put("scope", scope)
          put("track_key", p.track.key)
          put("at", p.at)
          put("origin", p.origin)
          put("lastfm", LastFmSent.NEVER)
        },
      )
      added++
    }
    added
  }

  /**
   * Logged plays Last.fm hasn't had from Daylight, heard long enough to count, oldest first: those
   * played here ([LastFmSent.UNSENT]) and, with [unknown], those from before Daylight kept track
   * (or a backup's) that may be on Last.fm already ([LastFmSent.UNKNOWN] only, when false).
   */
  suspend fun unsentPlays(limit: Int, unknown: Boolean = true, known: Boolean = true): List<UnsentPlay> = read { db ->
    val which =
      when {
        unknown && known -> "(p.lastfm IS NULL OR p.lastfm=${LastFmSent.UNSENT})"
        unknown -> "p.lastfm IS NULL"
        else -> "p.lastfm=${LastFmSent.UNSENT}"
      }
    db.rawQuery("SELECT t.*, p.rowid AS play_row, p.at AS play_at FROM plays p JOIN tracks t ON t.key=p.track_key WHERE $which AND $PLAY_COUNTS ORDER BY p.at LIMIT ?", arrayOf(limit.toString())).use { c ->
      val row = c.getColumnIndexOrThrow("play_row")
      val at = c.getColumnIndexOrThrow("play_at")
      buildList { while (c.moveToNext()) add(UnsentPlay(c.getLong(row), track(c), c.getLong(at))) }
    }
  }

  /**
   * Without Last.fm's history to check against, plays whose fate isn't known are settled by when
   * Last.fm was connected ([connectedAt]): from then on, the old outbox sent them ([LastFmSent.ALREADY]);
   * before, nothing did ([LastFmSent.UNSENT]).
   */
  suspend fun settleUnknownPlays(connectedAt: Long) = write { db ->
    db.execSQL("UPDATE plays SET lastfm=CASE WHEN at>=? THEN ${LastFmSent.ALREADY} ELSE ${LastFmSent.UNSENT} END WHERE lastfm IS NULL", arrayOf(connectedAt))
  }

  /** How many plays since [from] (epoch millis) are waiting to go to Last.fm (see [unsentPlays]). */
  suspend fun unsentPlayCount(from: Long): Int = read { db ->
    db.rawQuery("SELECT COUNT(*) FROM plays p JOIN tracks t ON t.key=p.track_key WHERE (p.lastfm IS NULL OR p.lastfm=${LastFmSent.UNSENT}) AND p.at>=? AND $PLAY_COUNTS", arrayOf(from.toString())).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
  }

  /** Plays waiting for Last.fm that began before [before] are left unsent ([LastFmSent.SKIPPED_OLD]). */
  suspend fun skipOldPlays(before: Long) = write { db ->
    db.execSQL("UPDATE plays SET lastfm=${LastFmSent.SKIPPED_OLD} WHERE (lastfm IS NULL OR lastfm=${LastFmSent.UNSENT}) AND at<?", arrayOf(before))
  }

  /** What became of each play (by its row) on Last.fm: a [LastFmSent] value. One transaction. */
  suspend fun lastFmSent(outcome: Map<Long, Int>) = write { db ->
    if (outcome.isEmpty()) return@write
    val update = db.compileStatement("UPDATE plays SET lastfm=? WHERE rowid=?")
    outcome.forEach { (row, state) ->
      update.bindLong(1, state.toLong())
      update.bindLong(2, row)
      update.executeUpdateDelete()
    }
  }

  /** How the plays Daylight has tried on Last.fm came out: [LastFmSent] value → count. */
  suspend fun lastFmTally(): Map<Int, Int> = read { db ->
    db.rawQuery("SELECT lastfm, COUNT(*) FROM plays WHERE lastfm IS NOT NULL GROUP BY lastfm", null).use { c ->
      buildMap { while (c.moveToNext()) put(c.getInt(0), c.getInt(1)) }
    }
  }

  /** Every playable track this library knows, for matching history from outside to it. */
  suspend fun playableTracks(): List<Track> = read { db ->
    db.rawQuery("SELECT * FROM tracks WHERE provenance IN ('MUSIC_CATALOG_AUDIO','MUSIC_VIDEO')", null).use { c ->
      buildList { while (c.moveToNext()) add(track(c)) }
    }
  }

  suspend fun pendingLikes(scope: String): List<LikeChange> = read { db ->
    db
      .rawQuery(
        "SELECT t.*,o.liked,o.revision FROM like_outbox o JOIN tracks t ON t.key=o.track_key WHERE o.scope=? ORDER BY o.rowid",
        arrayOf(scope),
      )
      .use { c ->
        buildList {
          while (c.moveToNext()) add(
            LikeChange(
              track(c),
              c.getInt(c.getColumnIndexOrThrow("liked")) == 1,
              c.getString(c.getColumnIndexOrThrow("revision")),
            )
          )
        }
      }
  }

  suspend fun pendingLike(scope: String, track: Track, liked: Boolean) = write { db ->
    upsert(db, track)
    db.insertWithOnConflict(
      "like_outbox",
      null,
      ContentValues().apply {
        put("scope", scope)
        put("track_key", track.key)
        put("liked", if (liked) 1 else 0)
        put("revision", java.util.UUID.randomUUID().toString())
      },
      SQLiteDatabase.CONFLICT_REPLACE,
    )
    Unit
  }

  suspend fun acknowledgeLike(scope: String, change: LikeChange) = write { db ->
    db.delete(
      "like_outbox",
      "scope=? AND track_key=? AND revision=?",
      arrayOf(scope, change.track.key, change.revision),
    )
    Unit
  }

  suspend fun initialize() = read { db ->
    db
      .rawQuery(
        "SELECT t.* FROM liked l JOIN tracks t ON t.key=l.track_key ORDER BY l.added DESC,t.key",
        null,
      )
      .use { c -> mutableLikes.value = buildList { while (c.moveToNext()) add(track(c)) } }
    mutableTheme.value =
      db.rawQuery("SELECT value FROM settings WHERE key='theme'", null).use { c ->
        // The app follows the time of day unless you've picked a fixed theme.
        if (c.moveToFirst()) DaylightMode.stored(c.getString(0)) else DaylightMode.DAYLIGHT.key
      }
  }

  suspend fun setTheme(value: String) {
    require(DaylightMode.entries.any { it.key == value } || com.sh1vvy.daylight.next.design.keepsakeFor(value) != null)
    write(afterCommit = { mutableTheme.value = value }) { db ->
      db.insertWithOnConflict(
        "settings",
        null,
        ContentValues().apply {
          put("key", "theme")
          put("value", value)
        },
        SQLiteDatabase.CONFLICT_REPLACE,
      )
    }
  }

  private suspend fun <T> read(block: (SQLiteDatabase) -> T): T =
    withContext(Dispatchers.IO) { mutex.withLock { block(helper.readableDatabase) } }

  private suspend fun <T> write(afterCommit: (T) -> Unit = {}, block: (SQLiteDatabase) -> T): T =
    withContext(Dispatchers.IO) {
      mutex.withLock {
        val db = helper.writableDatabase
        db.beginTransaction()
        val result =
          try {
            val value = block(db)
            db.setTransactionSuccessful()
            value
          } finally {
            db.endTransaction()
          }
        afterCommit(result)
        result
      }
    }

  private fun upsert(db: SQLiteDatabase, track: Track) {
    val values =
      ContentValues().apply {
        put("key", track.key)
        put("provider", track.provider)
        put("source", track.sourceId)
        put("title", track.title)
        put("artist", track.artist)
        put("artwork", track.artwork)
        put("duration", track.durationMs)
        put("provenance", track.provenance.name)
        put("album_id", track.albumId)
        put("album_title", track.albumTitle)
      }
    db.insertWithOnConflict("tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    db.update(
      "tracks",
      values,
      if (track.isPlayableMusic) "key=?" else "key=? AND provenance NOT IN ('MUSIC_CATALOG_AUDIO','MUSIC_VIDEO')",
      arrayOf(track.key),
    )
  }

  private fun track(cursor: android.database.Cursor): Track =
    Track(
      cursor.getString(cursor.getColumnIndexOrThrow("provider")),
      cursor.getString(cursor.getColumnIndexOrThrow("source")),
      cursor.getString(cursor.getColumnIndexOrThrow("title")),
      cursor.getString(cursor.getColumnIndexOrThrow("artist")),
      cursor.getString(cursor.getColumnIndexOrThrow("artwork")),
      cursor.getLong(cursor.getColumnIndexOrThrow("duration")),
      runCatching {
          TrackProvenance.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("provenance")))
        }
        .getOrDefault(TrackProvenance.UNVERIFIED),
      cursor.getString(cursor.getColumnIndexOrThrow("album_id")),
      cursor.getString(cursor.getColumnIndexOrThrow("album_title")),
    )

  /** Upgrade metadata for the same identity without changing likes, history or queue references. */
  suspend fun updateTrackMetadata(track: Track) {
    if (!track.isPlayableMusic) return
    write(afterCommit = { refreshed: List<Track> -> mutableLikes.value = refreshed }) { db ->
      val exists =
        db.rawQuery("SELECT 1 FROM tracks WHERE key=?", arrayOf(track.key)).use { it.moveToFirst() }
      if (exists) upsert(db, track)
      db
        .rawQuery(
          "SELECT t.* FROM liked l JOIN tracks t ON t.key=l.track_key ORDER BY l.added DESC,t.key",
          null,
        )
        .use { c -> buildList { while (c.moveToNext()) add(track(c)) } }
    }
  }

  suspend fun toggleLike(track: Track) {
    write(afterCommit = { mutableLikes.value = it }) { db ->
      upsert(db, track)
      val exists =
        db.rawQuery("SELECT 1 FROM liked WHERE track_key=?", arrayOf(track.key)).use {
          it.moveToFirst()
        }
      if (exists) db.delete("liked", "track_key=?", arrayOf(track.key))
      else
        db.insertOrThrow(
          "liked",
          null,
          ContentValues().apply {
            put("track_key", track.key)
            put("added", System.currentTimeMillis())
          },
        )
      db
        .rawQuery(
          "SELECT t.* FROM liked l JOIN tracks t ON t.key=l.track_key ORDER BY l.added DESC,t.key",
          null,
        )
        .use { c -> buildList { while (c.moveToNext()) add(track(c)) } }
    }
  }

  suspend fun saveSession(session: ListeningSession) =
    write(afterCommit = { savedQueue = session.entries.toList() }) { db ->
      // Position ticks update one row; the entire queue is written only when it changes.
      if (savedQueue != session.entries) {
        session.entries.forEach { upsert(db, it.track) }
        db.delete("queue", null, null)
        session.entries.forEachIndexed { index, entry ->
          db.insertOrThrow(
            "queue",
            null,
            ContentValues().apply {
              put("id", entry.id)
              put("position", index)
              put("track_key", entry.track.key)
              put("lane", entry.lane)
            },
          )
        }
      }
      db.insertWithOnConflict(
        "session",
        null,
        ContentValues().apply {
          put("id", 1)
          put("current_id", session.currentId)
          put("elapsed", session.positionMs)
        },
        SQLiteDatabase.CONFLICT_REPLACE,
      )
      Unit
    }

  suspend fun loadSession(): ListeningSession = read { db ->
    val entries =
      db
        .rawQuery(
          "SELECT q.id AS entry_id,q.lane AS entry_lane,t.* FROM queue q JOIN tracks t ON t.key=q.track_key ORDER BY q.position",
          null,
        )
        .use { c ->
          buildList {
            while (c.moveToNext()) add(
              QueueEntry(c.getString(c.getColumnIndexOrThrow("entry_id")), track(c), c.getString(c.getColumnIndexOrThrow("entry_lane")))
            )
          }
        }
    if (entries.isEmpty()) ListeningSession()
    else {
      val (id, position) =
        db.rawQuery("SELECT current_id,elapsed FROM session WHERE id=1", null).use { c ->
          if (c.moveToFirst()) c.getString(0) to c.getLong(1).coerceAtLeast(0) else null to 0L
        }
      ListeningSession(
        entries,
        id?.takeIf { key -> entries.any { it.id == key } } ?: entries.first().id,
        if (entries.any { it.id == id }) position else 0,
      )
    }
  }

  override suspend fun readSearch(query: String): List<Track>? = read { db ->
    val exists =
      db.rawQuery("SELECT 1 FROM searches WHERE query=?", arrayOf(query)).use { it.moveToFirst() }
    if (!exists) null
    else
      db
        .rawQuery(
          "SELECT t.* FROM search_rows r JOIN tracks t ON t.key=r.track_key WHERE r.query=? ORDER BY r.position",
          arrayOf(query),
        )
        .use { c -> buildList { while (c.moveToNext()) add(track(c)) } }
  }

  override suspend fun knownTracks(): List<Track> = read { db ->
    db
      .rawQuery(
        "SELECT t.* FROM tracks t JOIN search_rows r ON r.track_key=t.key JOIN searches s ON s.query=r.query GROUP BY t.key ORDER BY MAX(s.updated) DESC LIMIT 1000",
        null,
      )
      .use { c -> buildList { while (c.moveToNext()) add(track(c)) } }
  }

  override suspend fun writeSearch(query: String, tracks: List<Track>) = write { db ->
    tracks.forEach { upsert(db, it) }
    db.insertWithOnConflict(
      "searches",
      null,
      ContentValues().apply {
        put("query", query)
        put("updated", System.currentTimeMillis())
      },
      SQLiteDatabase.CONFLICT_IGNORE,
    )
    db.update(
      "searches",
      ContentValues().apply { put("updated", System.currentTimeMillis()) },
      "query=?",
      arrayOf(query),
    )
    db.delete("search_rows", "query=?", arrayOf(query))
    tracks.take(50).forEachIndexed { index, track ->
      db.insertOrThrow(
        "search_rows",
        null,
        ContentValues().apply {
          put("query", query)
          put("position", index)
          put("track_key", track.key)
        },
      )
    }
    db.execSQL(
      "DELETE FROM searches WHERE query NOT IN (SELECT query FROM searches ORDER BY updated DESC LIMIT 40)"
    )
    db.execSQL(
      "DELETE FROM tracks WHERE key NOT IN (SELECT track_key FROM liked UNION SELECT track_key FROM queue UNION SELECT track_key FROM search_rows UNION SELECT track_key FROM listening UNION SELECT track_key FROM plays UNION SELECT track_key FROM like_outbox)"
    )
    Unit
  }

  /**
   * A copy of what's yours (likes, plays, queue, settings) as its own database at [target]; the
   * caches (catalog pages, searches) stay behind. Copied whole
   * under the lane after a checkpoint, since VACUUM INTO needs a newer SQLite than Android 8 has.
   */
  suspend fun exportTo(target: java.io.File): BackupCounts =
    withContext(Dispatchers.IO) {
      mutex.withLock {
        val db = helper.writableDatabase
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        java.io.File(db.path).copyTo(target, overwrite = true)
      }
      SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READWRITE).use { copy ->
        copy.disableWriteAheadLogging()
        copy.beginTransaction()
        try {
          for (table in BACKUP_DROPPED) copy.execSQL("DELETE FROM $table")
          copy.execSQL("DELETE FROM settings WHERE key IN (${BACKUP_DEVICE_SETTINGS.joinToString(",") { "'$it'" }})")
          copy.execSQL("DELETE FROM tracks WHERE key NOT IN (SELECT track_key FROM liked UNION SELECT track_key FROM queue UNION SELECT track_key FROM listening UNION SELECT track_key FROM plays UNION SELECT track_key FROM like_outbox)")
          copy.setTransactionSuccessful()
        } finally {
          copy.endTransaction()
        }
        copy.execSQL("VACUUM")
        counts(copy, "")
      }
    }

  /**
   * Brings a backup's database in beside what's here, never taking anything away: likes, plays and
   * listening are joined (a play already here isn't doubled), the backup's settings win, and its
   * queue comes back only when nothing is queued here. Run [Backup.restartApp] after, since the
   * screens and the player hold what they read.
   */
  suspend fun mergeFrom(source: java.io.File): BackupCounts =
    withContext(Dispatchers.IO) {
      val version = SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
      if (version > SCHEMA) throw BackupTooNew()
      // An older backup takes the same upgrades this phone's database once did.
      if (version < SCHEMA) Database(appContext, source.path).apply { writableDatabase; close() }
      mutex.withLock {
        val db = helper.writableDatabase
        db.execSQL("ATTACH DATABASE ? AS backup", arrayOf(source.path))
        try {
          val added = counts(db, "backup.")
          db.beginTransaction()
          try {
            db.execSQL("INSERT OR IGNORE INTO tracks(key,provider,source,title,artist,artwork,duration,provenance,album_id,album_title) SELECT key,provider,source,title,artist,artwork,duration,provenance,album_id,album_title FROM backup.tracks")
            db.execSQL("INSERT OR IGNORE INTO liked(track_key,added) SELECT track_key,added FROM backup.liked")
            // Imported plays keep where they came from, and stay off Last.fm.
            db.execSQL("INSERT INTO plays(scope,track_key,at,heard,origin,lastfm) SELECT scope,track_key,at,heard,origin,CASE WHEN origin IS NOT NULL THEN ${LastFmSent.NEVER} END FROM backup.plays b WHERE NOT EXISTS (SELECT 1 FROM plays p WHERE p.scope=b.scope AND p.track_key=b.track_key AND p.at=b.at)")
            db.execSQL("UPDATE listening SET played=(SELECT b.played FROM backup.listening b WHERE b.scope=listening.scope AND b.track_key=listening.track_key) WHERE played < (SELECT b.played FROM backup.listening b WHERE b.scope=listening.scope AND b.track_key=listening.track_key)")
            db.execSQL("INSERT OR IGNORE INTO listening(scope,track_key,played) SELECT scope,track_key,played FROM backup.listening")
            db.execSQL("INSERT OR IGNORE INTO like_outbox(scope,track_key,liked,revision) SELECT scope,track_key,liked,revision FROM backup.like_outbox")
            db.execSQL("INSERT OR REPLACE INTO settings(key,value) SELECT key,value FROM backup.settings")
            val empty = db.rawQuery("SELECT 1 FROM queue LIMIT 1", null).use { !it.moveToFirst() }
            if (empty) {
              db.execSQL("INSERT INTO queue(id,position,track_key,lane) SELECT id,position,track_key,lane FROM backup.queue")
              db.execSQL("DELETE FROM session")
              db.execSQL("INSERT INTO session(id,current_id,elapsed) SELECT id,current_id,elapsed FROM backup.session")
            }
            db.setTransactionSuccessful()
          } finally {
            db.endTransaction()
          }
          savedQueue = null
          added
        } finally {
          db.execSQL("DETACH DATABASE backup")
        }
      }
    }

  /** What a backup holds (or this phone, with [schema] ""): for its card and the restore line. */
  private fun counts(db: SQLiteDatabase, schema: String): BackupCounts {
    fun count(sql: String) = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    return BackupCounts(
      likes = count("SELECT COUNT(*) FROM ${schema}liked"),
      plays = count("SELECT COUNT(*) FROM ${schema}plays"),
      queued = count("SELECT COUNT(*) FROM ${schema}queue"),
    )
  }

  suspend fun close() = withContext(Dispatchers.IO) { mutex.withLock { helper.close() } }

  private class Database(context: Context, name: String) :
    SQLiteOpenHelper(context, name, null, SCHEMA) {
    init {
      setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
      db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
      db.execSQL("CREATE TABLE settings(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
      db.execSQL(
        "CREATE TABLE tracks(key TEXT PRIMARY KEY,provider TEXT NOT NULL,source TEXT NOT NULL,title TEXT NOT NULL,artist TEXT NOT NULL,artwork TEXT,duration INTEGER NOT NULL,provenance TEXT NOT NULL DEFAULT 'UNVERIFIED',album_id TEXT,album_title TEXT)"
      )
      db.execSQL(
        "CREATE TABLE liked(track_key TEXT PRIMARY KEY REFERENCES tracks(key),added INTEGER NOT NULL)"
      )
      db.execSQL(
        "CREATE TABLE queue(id TEXT PRIMARY KEY,position INTEGER NOT NULL UNIQUE,track_key TEXT NOT NULL REFERENCES tracks(key),lane TEXT)"
      )
      db.execSQL(
        "CREATE TABLE session(id INTEGER PRIMARY KEY,current_id TEXT,elapsed INTEGER NOT NULL)"
      )
      db.execSQL("CREATE TABLE searches(query TEXT PRIMARY KEY,updated INTEGER NOT NULL)")
      db.execSQL(
        "CREATE TABLE search_rows(query TEXT NOT NULL REFERENCES searches(query) ON DELETE CASCADE,position INTEGER NOT NULL,track_key TEXT NOT NULL REFERENCES tracks(key),PRIMARY KEY(query,position))"
      )
      createExperience(db)
      createPlays(db)
      addLastFm(db)
      addOrigin(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
      if (oldVersion < 2) createExperience(db)
      if (oldVersion < 3) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN provenance TEXT NOT NULL DEFAULT 'UNVERIFIED'")
        db.execSQL("ALTER TABLE tracks ADD COLUMN album_id TEXT")
        db.execSQL("ALTER TABLE tracks ADD COLUMN album_title TEXT")
      }
      if (oldVersion < 4) createPlays(db)
      else if (oldVersion < 5) db.execSQL("ALTER TABLE plays ADD COLUMN heard INTEGER")
      // v6 and v7 kept the Last.fm history here; it lives in the cache now (LastFmCache), where
      // clearing it costs a re-import, not anything of the user's.
      if (oldVersion in 6..7) {
        db.execSQL("DROP TABLE IF EXISTS scrobbles")
        db.execSQL("DELETE FROM settings WHERE key LIKE 'lastfm-history-complete:%'")
        compact = true
      }
      // Which lane each queued song is in (yours, the list's, autoplay's), so it survives a restart.
      if (oldVersion < 10) db.execSQL("ALTER TABLE queue ADD COLUMN lane TEXT")
      // Last.fm's waiting scrobbles were a separate outbox, filled only while connected; now each
      // play says itself whether Last.fm has it. Plays logged until now are UNKNOWN: some went
      // through the outbox, so they're checked against Last.fm before any is sent.
      if (oldVersion < 11) {
        addLastFm(db)
        // What was still waiting in the outbox certainly isn't on Last.fm (its time is the song's
        // start, a moment before the play was logged).
        if (oldVersion >= 9)
          db.execSQL("UPDATE plays SET lastfm=${LastFmSent.UNSENT} WHERE EXISTS (SELECT 1 FROM scrobble_outbox o WHERE plays.at BETWEEN o.at AND o.at+10000)")
        db.execSQL("DROP TABLE IF EXISTS scrobble_outbox")
      }
      if (oldVersion < 12) addOrigin(db)
    }

    // origin: where a play came from when it wasn't played here (PlayOrigin); null for Daylight's own.
    private fun addOrigin(db: SQLiteDatabase) = db.execSQL("ALTER TABLE plays ADD COLUMN origin INTEGER")

    // lastfm: what Last.fm has of this play (LastFmSent); null while that isn't known.
    private fun addLastFm(db: SQLiteDatabase) {
      db.execSQL("ALTER TABLE plays ADD COLUMN lastfm INTEGER")
      db.execSQL("CREATE INDEX plays_for_lastfm ON plays(at) WHERE lastfm IS NULL OR lastfm=${LastFmSent.UNSENT}")
    }

    private var compact = false

    // Space freed by an upgrade only goes back to the phone with a VACUUM, which can't run inside
    // the upgrade's transaction.
    override fun onOpen(db: SQLiteDatabase) {
      if (compact) {
        compact = false
        db.execSQL("VACUUM")
        // VACUUM goes through the write-ahead log, which keeps its size until truncated.
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
      }
    }

    // heard: ms actually played; null for listens logged before it was measured.
    private fun createPlays(db: SQLiteDatabase) {
      db.execSQL("CREATE TABLE plays(scope TEXT NOT NULL,track_key TEXT NOT NULL REFERENCES tracks(key),at INTEGER NOT NULL,heard INTEGER)")
      db.execSQL("CREATE INDEX plays_by_time ON plays(scope,at)")
    }

    private fun createExperience(db: SQLiteDatabase) {
      db.execSQL(
        "CREATE TABLE catalog_cache(scope TEXT NOT NULL,name TEXT NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(scope,name))"
      )
      db.execSQL(
        "CREATE TABLE listening(scope TEXT NOT NULL,track_key TEXT NOT NULL REFERENCES tracks(key),played INTEGER NOT NULL,PRIMARY KEY(scope,track_key))"
      )
      db.execSQL(
        "CREATE TABLE like_outbox(scope TEXT NOT NULL,track_key TEXT NOT NULL REFERENCES tracks(key),liked INTEGER NOT NULL,revision TEXT NOT NULL,PRIMARY KEY(scope,track_key))"
      )
    }
  }
}

private const val SCHEMA = 12

/** Caches a backup leaves out. (Its plays come back as UNKNOWN to Last.fm, so none goes twice.) */
private val BACKUP_DROPPED = listOf("search_rows", "searches", "catalog_cache")

/** Last.fm's rule for a play that counts ([LastFmScrobbler.counts]) over `plays p` joined to `tracks t`. */
private const val PLAY_COUNTS =
  "p.heard IS NOT NULL AND ((t.duration<=0 AND p.heard>=240000) OR (t.duration>30000 AND p.heard>=MIN(t.duration/2,240000)))"

/**
 * Where an imported play came from, and so how much of its time is real: YouTube Music's history
 * only says "Today", "This week" or "November 2026", so its plays get a time spread inside that
 * stretch ([com.sh1vvy.daylight.next.data.YouTubeHistory]).
 */
object PlayOrigin {
  /** YouTube Music history, its day known. */
  const val YOUTUBE_DAY = 1
  /** YouTube Music history, known to its week. */
  const val YOUTUBE_WEEK = 2
  /** YouTube Music history, known to its month. */
  const val YOUTUBE_MONTH = 3

  fun precision(origin: Int?): com.sh1vvy.daylight.core.TimePrecision =
    when (origin) {
      null -> com.sh1vvy.daylight.core.TimePrecision.EXACT
      YOUTUBE_DAY -> com.sh1vvy.daylight.core.TimePrecision.DAY
      YOUTUBE_WEEK -> com.sh1vvy.daylight.core.TimePrecision.WEEK
      else -> com.sh1vvy.daylight.core.TimePrecision.MONTH
    }
}

/** A play from history elsewhere: the song, the time given it, where it came from, and the stretch it's known to. */
data class ImportedPlay(val track: Track, val at: Long, val origin: Int, val from: Long, val until: Long)

/** A logged play Last.fm hasn't had from Daylight: its row in `plays`, the song, and when it began. */
data class UnsentPlay(val row: Long, val track: Track, val at: Long)

/** This phone's own answers and caches; a new phone asks for location itself. */
private val BACKUP_DEVICE_SETTINGS = listOf("weather-asked", "weather-v1")

data class BackupCounts(val likes: Int, val plays: Int, val queued: Int)

class BackupTooNew : IllegalStateException("This backup was made by a newer Daylight")
