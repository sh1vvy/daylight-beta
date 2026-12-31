// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import com.sh1vvy.daylight.core.DaylightFm
import com.sh1vvy.daylight.core.Playout
import com.sh1vvy.daylight.core.Slot
import com.sh1vvy.daylight.core.Station
import com.sh1vvy.daylight.core.StationListening
import com.sh1vvy.daylight.core.StationSource
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.knownTo
import com.sh1vvy.daylight.core.next
import com.sh1vvy.daylight.core.recentlyPlayed
import com.sh1vvy.daylight.next.DaylightApp
import com.sh1vvy.daylight.next.ListeningService
import com.sh1vvy.daylight.next.data.musicGuard
import com.sh1vvy.daylight.youtube.CatalogJson
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Daylight FM on the air: every station's playout log ([Playout]), written at least an hour
 * ahead, saved, and the one place the stations' programmes come from. Discover's dial reads it;
 * the listening service plays it and tells it when songs really start or are turned down. Songs
 * written for a later hour come from that hour's part of the day, so a station turns into the
 * evening on its own.
 */
internal class Broadcast(private val app: DaylightApp) {
  private val mutable = MutableStateFlow<Map<String, Playout>>(emptyMap())
  val logs: StateFlow<Map<String, Playout>> = mutable.asStateFlow()

  // The host's links on the shared stations, by station and "<from key>><to key>".
  private val sharedLinksMutable = MutableStateFlow<Map<String, Map<String, com.sh1vvy.daylight.next.data.SharedAir.Link>>>(emptyMap())
  private val sharedReadAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

  private val stationLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
  // The next seed each station asks the radio about, turning through its segment's seeds.
  private val seedTurn = java.util.concurrent.ConcurrentHashMap<String, Int>()

  private fun stationLock(stationId: String): Mutex = stationLocks.computeIfAbsent(stationId) { Mutex() }

  /** Loads any still-live playout logs from disk at once, before network warming begins. */
  suspend fun loadSaved(now: Long = System.currentTimeMillis()) {
    for (station in DaylightFm.stations) {
      if (mutable.value[station.id]?.at(now) != null) continue
      val saved = read(station.id)?.trimmed(now)?.takeIf { it.until > now } ?: continue
      mutable.update { if (it[station.id]?.at(now) != null) it else it + (station.id to saved) }
    }
  }

  /**
   * Ensures [stationId] has a playable slot at [now] as fast as possible, locking only that
   * station and returning as soon as the current hour's songs are ready.
   */
  suspend fun ensureStation(stationId: String, now: Long = System.currentTimeMillis()): Playout? {
    mutable.value[stationId]?.takeIf { it.at(now) != null }?.let { return it }
    val station = DaylightFm.station(stationId) ?: return null
    return stationLock(stationId).withLock {
      mutable.value[stationId]?.takeIf { it.at(now) != null }?.let { return@withLock it }
      read(stationId)?.trimmed(now)?.takeIf { it.at(now) != null }?.let { saved ->
        mutable.update { it + (stationId to saved) }
        return@withLock saved
      }
      val base = listening()
      val overlap = overlapMs()
      val log = if (station.shared) sharedFast(station, base, now) else ahead(station, base, overlap, now, fast = true)
      if (log != null) {
        mutable.update { it + (station.id to log) }
        save(log)
      }
      log
    }
  }

  /** Every station's log, read back and written ahead so it runs at least an hour past [now]. */
  suspend fun keepAhead(now: Long = System.currentTimeMillis()) {
    loadSaved(now)
    val base = listening()
    val overlap = overlapMs()
    for (station in DaylightFm.stations) {
      try {
        stationLock(station.id).withLock {
          val log = if (station.shared) shared(station, base, now) else ahead(station, base, overlap, now, fast = false)
          if (log != null && log != mutable.value[station.id]) {
            mutable.update { it + (station.id to log) }
            save(log)
          }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (e: Exception) {
        android.util.Log.w(TAG, "${station.id}: $e")
      }
    }
  }

  /** The song at [key] began on [stationId] at [startedAt] (and runs [lengthMs]): the log follows. */
  suspend fun aired(stationId: String, key: String, startedAt: Long, lengthMs: Long?) =
    edit(stationId) { log ->
      val i = log.slots.indexOfFirst { it.track.key == key && it.endsAt > startedAt - Playout.HOUR_MS }
      if (i < 0) log else log.retimed(i, startedAt, lengthMs?.takeIf { it > 0 })
    }

  /** [keys] turned down: they leave what's still to come on [stationId] (a shared station plays on as it is for everyone). */
  suspend fun turnedDown(stationId: String, keys: Set<String>, now: Long = System.currentTimeMillis()) {
    if (DaylightFm.station(stationId)?.shared == true) return
    edit(stationId) { it.without(keys, now) }
  }

  /** The shared station's link for the change from [from] to [to] (track keys), once it's voiced. */
  fun sharedLink(stationId: String, from: String, to: String): com.sh1vvy.daylight.next.data.SharedAir.Link? =
    sharedLinksMutable.value[stationId]?.get(com.sh1vvy.daylight.next.data.SharedAir.pair(from, to))

  /** Reads a shared station's log again if it's been a while: links are voiced after they're written. */
  suspend fun refreshShared(stationId: String, now: Long = System.currentTimeMillis()) {
    val station = DaylightFm.station(stationId)?.takeIf { it.shared } ?: return
    if (now - (sharedReadAt[stationId] ?: 0L) < 20_000L) return
    val region = app.experience.stationRegion()
    val air = app.sharedAir.read(station.id, region, now) ?: return
    sharedReadAt[stationId] = now
    sharedLinksMutable.update { it + (station.id to air.links) }
    if (air.log.slots.isNotEmpty() && air.log != mutable.value[stationId] && sharedFitsShow(station, air.log, now)) {
      mutable.update { it + (stationId to air.log) }
      save(air.log)
    }
  }

  /** What's coming on [stationId] is off (turned down twice running): everything after the song on air is written again. */
  suspend fun rewrite(stationId: String, now: Long = System.currentTimeMillis()) {
    if (DaylightFm.station(stationId)?.shared == true) return
    edit(stationId) { log -> log.at(now)?.let { (i, _) -> log.copy(slots = log.slots.take(i + 1)) } ?: log }
    keepAhead(now)
  }

  private suspend fun edit(stationId: String, change: (Playout) -> Playout) =
    stationLock(stationId).withLock {
      val log = mutable.value[stationId] ?: read(stationId) ?: return@withLock
      val next = change(log)
      if (next == log) return@withLock
      mutable.update { it + (stationId to next) }
      save(next)
    }

  private suspend fun ahead(station: Station, base: StationListening, overlap: Long, now: Long, fast: Boolean = false): Playout? {
    val mood = station.mood(now, base.zone)
    val pool = if (station.source == StationSource.Yours) emptyList() else app.experience.stationPool(station.source, fast = fast, mood = mood)
    val fresh = app.experience.stationFresh(station.source, fast = fast)
    val listening = base.copy(pool = pool, fresh = fresh)
    // A log that ran out while nobody had the app open starts again at the top of this hour.
    var log =
      (mutable.value[station.id] ?: read(station.id))?.trimmed(now)?.takeIf { it.at(now) != null }
        ?: run {
          val start = Playout.topOfHour(now, base.zone)
          val songs = write(station, listening, at = start, have = emptySet(), opening = true)
          if (songs.isEmpty()) return null
          Playout.of(station.id, songs, start, overlap)
        }
    if (fast && log.at(now) != null) return log
    // Up to three passes: each writes about an hour; a short answer just means try again later.
    repeat(3) {
      if (!log.needsMore(now)) return log
      val atMood = station.mood(log.until, base.zone)
      val atPool =
        if (station.source == StationSource.Yours) emptyList()
        else if (atMood == mood) pool
        else app.experience.stationPool(station.source, fast = fast, mood = atMood)
      val songs = write(station, listening.copy(pool = atPool), at = log.until, have = log.slots.mapTo(HashSet()) { it.track.key }, opening = false)
      if (songs.isEmpty()) return log
      log = log.extended(songs)
    }
    return log
  }

  /** True when a shared server log respects the active show's mood (at most 2 high-energy songs during gentle shows, and not opening on one). */
  private fun sharedFitsShow(station: Station, log: Playout, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    val mood = station.mood(now, zone)
    if (mood != com.sh1vvy.daylight.core.ShowMood.GENTLE) return true
    val upcoming = log.upcoming(now, 15).map { it.track }
    val current = upcoming.firstOrNull() ?: return false
    if (com.sh1vvy.daylight.core.isHighEnergy(current)) return false
    if (upcoming.any { com.sh1vvy.daylight.core.isExtremeEnergy(it) }) return false
    return upcoming.count { com.sh1vvy.daylight.core.isHighEnergy(it) } <= 2
  }

  /** Fast path for tuning into a shared station without waiting on batch LLM link generation. */
  private suspend fun sharedFast(station: Station, base: StationListening, now: Long): Playout? {
    val region = app.experience.stationRegion()
    val air = app.sharedAir.read(station.id, region, now)
    if (air != null) {
      sharedReadAt[station.id] = now
      sharedLinksMutable.update { it + (station.id to air.links) }
      if (air.log.at(now) != null && sharedFitsShow(station, air.log, now, base.zone)) return air.log
    }
    return ahead(station, base, DaylightFm.SHARED_OVERLAP_MS, now, fast = true)
  }

  /**
   * A shared station's log from Daylight FM's server, the same for everyone in the music region.
   * When it runs out within the hour, this phone writes the next hour (from the catalogue alone,
   * nothing of yours) with its host's words and posts it; if another phone got there first, the
   * server's log is what plays. Without the server, the station plays its own log on this phone.
   */
  private suspend fun shared(station: Station, base: StationListening, now: Long): Playout? {
    val region = app.experience.stationRegion()
    var air = app.sharedAir.read(station.id, region, now) ?: return ahead(station, base, DaylightFm.SHARED_OVERLAP_MS, now)
    if (!sharedFitsShow(station, air.log, now, base.zone)) {
      return ahead(station, base, DaylightFm.SHARED_OVERLAP_MS, now)
    }
    sharedReadAt[station.id] = now
    sharedLinksMutable.update { it + (station.id to air.links) }
    if (air.log.slots.isNotEmpty() && air.log != mutable.value[station.id]) {
      mutable.update { it + (station.id to air.log) }
      save(air.log)
    }
    if (air.log.needsMore(now)) {
      val live = air.log.until > now
      val start = if (live) air.log.until else Playout.topOfHour(now, base.zone)
      val mood = station.mood(start, base.zone)
      val pool = app.experience.stationPool(station.source, mood = mood)
      val fresh = app.experience.stationFresh(station.source)
      val everyone = StationListening(emptyList(), emptyList(), base.zone, pool = pool, fresh = fresh)
      val have = air.log.slots.mapTo(HashSet()) { it.track.key }
      val songs = write(station, everyone, at = start, have = have, opening = !live)
      if (songs.isNotEmpty()) {
        // Publish locally right away so tuning never waits for the shared host's batch LLM call.
        val provisional = if (live) air.log.extended(songs) else Playout.of(station.id, songs, start, DaylightFm.SHARED_OVERLAP_MS)
        if (provisional.slots.isNotEmpty()) {
          mutable.update { it + (station.id to provisional) }
          save(provisional)
        }
        val before = air.log.slots.lastOrNull()?.track?.takeIf { live }
        val startsAt = if (live) air.log.until - DaylightFm.SHARED_OVERLAP_MS else start
        val links = runCatching { app.sharedHost.links(station, before, songs, startsAt, base.zone, pool, fresh) }.getOrDefault(emptyList())
        app.sharedAir.write(station.id, region, start, base.zone, songs, links)?.let { air = it }
      }
    }
    sharedLinksMutable.update { it + (station.id to air.links) }
    return air.log.takeIf { it.slots.isNotEmpty() } ?: mutable.value[station.id]
  }

  /**
   * About an hour of [station]'s songs from [at]: its segment for that hour, the radio's finds
   * around one of its seeds (stations built on your own music), nothing it already [have]s,
   * nothing you heard in the last hours, and nothing another station plays in the same hour.
   */
  private suspend fun write(station: Station, listening: StationListening, at: Long, have: Set<String>, opening: Boolean): List<Track> {
    val segment = withContext(Dispatchers.Default) { station.segment(at, listening) } ?: return emptyList()
    val mood = segment.mood
    val discoveries =
      if (station.source != StationSource.Yours) emptyList()
      else {
        val seeds = segment.seeds
        val seed = seeds.getOrNull((seedTurn.merge(station.id, 1, Int::plus)!! - 1) % seeds.size.coerceAtLeast(1))
        val guard = app.experience.state.value.musicGuard()
        val rawFound = seed?.let { runCatching { app.experience.stationRadio(it) }.getOrDefault(emptyList()) }.orEmpty().filter(guard::allows)
        val moodFiltered = com.sh1vvy.daylight.core.orderByMood(rawFound.filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }.ifEmpty { rawFound }, mood)
        if (station.discoveriesPerTurn > station.familiarPerDiscovery) moodFiltered.filter { !knownTo(it, listening.listens, listening.likes) } else moodFiltered
      }
    val elsewhere =
      mutable.value.filterKeys { it != station.id }.values
        .flatMap { log -> log.slots.filter { it.endsAt > at && it.startsAt < at + Playout.HOUR_MS } }
        .mapTo(HashSet()) { it.track.key }
    val resting = recentlyPlayed(listening.listens, at)
    val songs =
      withContext(Dispatchers.Default) {
        segment.next(discoveries, played = have + resting + elsewhere, limit = SONGS_AN_HOUR).ifEmpty {
          segment.next(discoveries, played = have, limit = SONGS_AN_HOUR)
        }
      }
    val opener = segment.opener?.takeIf { opening && it.key !in have && it.key !in elsewhere }
    return listOfNotNull(opener) + songs.filter { it.key != opener?.key }
  }

  private suspend fun listening(): StationListening {
    val disliked = app.library.setting(ListeningService.STATION_DISLIKED).orEmpty().lines().filterTo(HashSet(), String::isNotBlank)
    return StationListening(app.experience.listens(), app.experience.state.value.likes, ZoneId.systemDefault(), disliked)
  }

  private suspend fun overlapMs(): Long =
    (app.library.setting(ListeningService.CROSSFADE_SECONDS)?.toIntOrNull() ?: 6).coerceIn(0, 12) * 1_000L

  private suspend fun read(stationId: String): Playout? =
    runCatching { decode(stationId, app.library.setting(key(stationId)) ?: return null) }.getOrNull()

  private suspend fun save(log: Playout) {
    runCatching { app.library.setting(key(log.stationId), encode(log)) }
  }

  companion object {
    private const val TAG = "Broadcast"

    /** Enough songs for an hour of a station, with room for the ones a check turns away. */
    private const val SONGS_AN_HOUR = 20

    private fun key(stationId: String) = "playout:v3:$stationId"

    internal fun encode(log: Playout): String =
      JSONObject()
        .put("overlap", log.overlapMs)
        .put("starts", JSONArray(log.slots.map { it.startsAt }))
        .put("ends", JSONArray(log.slots.map { it.endsAt }))
        .put("tracks", CatalogJson.encodeTracks(log.slots.map(Slot::track)))
        .toString()

    internal fun decode(stationId: String, raw: String): Playout {
      val o = JSONObject(raw)
      val starts = o.getJSONArray("starts")
      val ends = o.getJSONArray("ends")
      val tracks = CatalogJson.decodeTracks(o.getString("tracks"))
      return Playout(stationId, tracks.indices.map { Slot(tracks[it], starts.getLong(it), ends.getLong(it)) }, o.optLong("overlap"))
    }
  }
}
