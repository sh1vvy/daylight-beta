// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A listen recorded somewhere else (a Last.fm scrobble): what, and when (epoch millis). */
data class OutsideListen(val artist: String, val title: String, val album: String?, val artwork: String?, val at: Long)

/** Within this of a listen here, the same song from outside is that listen coming back. */
const val SAME_LISTEN_MS = 10 * 60_000L

/** Within this, any song by the same lead artist is: scrobblers retitle songs ("- Topic", remasters). */
const val SAME_ARTIST_LISTEN_MS = 90_000L

/**
 * Daylight's own listens and history brought in from outside, as one log, newest first.
 *
 * - A song from outside that Daylight already knows as playable music ([known], same title and lead
 *   artist) becomes a listen of that track, so it can be played from what's built on the log.
 *   Anything else becomes a [TrackProvenance.LISTENED] track: it counts, it doesn't play. Each song
 *   gets one Track object however often it was played (96k scrobbles are ~15k songs).
 * - Outside listens that are Daylight's own coming back (Daylight scrobbling, or another scrobbler
 *   reading Daylight's playback) are dropped: the same song within [SAME_LISTEN_MS] of a listen
 *   here, or the same lead artist within [SAME_ARTIST_LISTEN_MS]. Daylight's copy is kept, since it
 *   knows how long was heard.
 */
fun withOutsideListens(
  own: List<Listen>,
  outside: List<OutsideListen>,
  known: Collection<Track>,
  names: SongNames = SongNames(),
): List<Listen> {
  if (outside.isEmpty()) return own
  // Catalog audio wins over a video of the same song.
  val playable = HashMap<String, Track>()
  known.filter { it.isPlayableMusic }.sortedBy { if (it.isCatalogAudio) 0 else 1 }.forEach { playable.putIfAbsent(songIdentity(it), it) }

  val ownBySong = HashMap<String, MutableList<Long>>()
  val ownByArtist = HashMap<String, MutableList<Long>>()
  own.forEach { l ->
    ownBySong.getOrPut(songIdentity(l.track)) { mutableListOf() } += l.at
    ownByArtist.getOrPut(SearchMatcher.normalize(leadArtistOf(l.track))) { mutableListOf() } += l.at
  }
  ownBySong.values.forEach { it.sort() }
  ownByArtist.values.forEach { it.sort() }

  // Identity work once per distinct artist + title, not per scrobble.
  class Song(val track: Track, val identity: String, val artist: String)
  val songs = HashMap<String, Song>()
  val kept =
    outside.mapNotNull { o ->
      val song =
        songs.getOrPut(o.artist + "\u0000" + o.title) {
          val identity = names.song(o.title, o.artist)
          val track =
            playable[identity]
              ?: Track(
                provider = OUTSIDE_PROVIDER,
                sourceId = identity,
                title = o.title,
                artist = o.artist,
                artwork = o.artwork,
                provenance = TrackProvenance.LISTENED,
                albumTitle = o.album,
              )
          Song(track, identity, names.artist(o.artist))
        }
      if (near(ownBySong[song.identity], o.at, SAME_LISTEN_MS) || near(ownByArtist[song.artist], o.at, SAME_ARTIST_LISTEN_MS)) null
      else Listen(song.track, o.at, outside = true)
    }
  return (own + kept).sortedByDescending { it.at }
}

/**
 * Normalized song and artist names, kept between merges: a long history has ~15k songs, and
 * normalizing them is most of a merge's cost. Not thread-safe; one merge at a time.
 */
class SongNames {
  private val songs = HashMap<String, String>()
  private val artists = HashMap<String, String>()

  fun song(title: String, artist: String): String = songs.getOrPut(artist + "\u0000" + title) { songIdentity(title, artist) }

  fun artist(artist: String): String = artists.getOrPut(artist) { SearchMatcher.normalize(leadArtistOf(artist)) }
}

/** Tracks of songs known only from outside history. */
const val OUTSIDE_PROVIDER = "listened"

// Is any of [times] (sorted) within [window] of [at]?
private fun near(times: List<Long>?, at: Long, window: Long): Boolean {
  if (times.isNullOrEmpty()) return false
  var i = times.binarySearch(at)
  if (i >= 0) return true
  i = -i - 1
  return (i < times.size && times[i] - at <= window) || (i > 0 && at - times[i - 1] <= window)
}

/**
 * Epoch millis → local day and time of day, for listens read in order: the zone is looked up once
 * per day, not once per listen (a long history is ~100k listens over a few hundred days). Exact on
 * days a clock change shortens or lengthens, which fall back to a full lookup.
 */
internal class LocalClock(private val zone: ZoneId) {
  private var start = Long.MAX_VALUE
  private var end = Long.MIN_VALUE
  private var even = true
  private var today: LocalDate = LocalDate.MIN

  fun day(at: Long): LocalDate {
    move(at)
    return today
  }

  /** Minutes since local midnight. */
  fun minuteOfDay(at: Long): Int {
    move(at)
    if (even) return ((at - start) / 60_000).toInt()
    val t = Instant.ofEpochMilli(at).atZone(zone)
    return t.hour * 60 + t.minute
  }

  fun dayOfWeek(at: Long): DayOfWeek = day(at).dayOfWeek

  private fun move(at: Long) {
    if (at in start until end) return
    today = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    start = today.atStartOfDay(zone).toInstant().toEpochMilli()
    end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    even = end - start == 24 * 60 * 60_000L
  }
}
