// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import java.text.Normalizer
import kotlin.math.abs

/**
 * What Last.fm has of a logged play (the `lastfm` column of `plays`). Null there means not known:
 * a play from before Daylight kept track, or one a backup brought in, which may already be on
 * Last.fm and is checked against its history before anything is sent.
 */
object LastFmSent {
  /** Played here; Last.fm doesn't have it yet. */
  const val UNSENT = 0
  /** Last.fm took it. */
  const val TAKEN = 1
  /** Found on Last.fm already, so not sent again. */
  const val ALREADY = 2
  /** Not something Last.fm is told of (not music, or no artist or title). */
  const val NEVER = 3
  /** Last.fm refused it on its own as a bad request; not tried again. */
  const val REFUSED = 4

  /** Older than Last.fm takes ([LastFmBacklog.OLDEST_MS]), so left unsent. */
  const val SKIPPED_OLD = 5

  /** Last.fm answered "ok" but ignored it, with its code: 11 artist, 12 track filtered, 13 too old, 14 too new. */
  fun ignored(code: Int) = 10 + code

  const val TOO_OLD = 13
}

/** The parts of sending the backlog with no network or database, kept apart so they can be tested. */
internal object LastFmBacklog {
  /** Last.fm takes at most this many scrobbles a call. */
  const val BATCH = 50

  /**
   * Last.fm ignores scrobbles "too far in the past" (code 3); clients report the line at two weeks
   * (its docs don't say). Older plays aren't sent: re-dating them to now would be inventing.
   */
  const val OLDEST_MS = 14 * 24 * 60 * 60_000L

  /** The oldest a play can have started and still be sent, at [now]. */
  fun sendableFrom(now: Long) = now - OLDEST_MS

  /** How far apart a play here and a scrobble on Last.fm can be and still be the same listen. */
  const val SAME_LISTEN_MS = 5 * 60_000L

  /** The plays Last.fm is told of, as (row, play), and the rows it never will be ([LastFmSent.NEVER]). */
  fun prepare(unsent: List<UnsentPlay>): Pair<List<Pair<Long, LastFmPlay>>, Map<Long, Int>> {
    val plays = mutableListOf<Pair<Long, LastFmPlay>>()
    val never = mutableMapOf<Long, Int>()
    for (u in unsent) {
      val play = LastFmScrobbler.play(u.track, u.at, 0)
      if (play == null) never[u.row] = LastFmSent.NEVER else plays += u.row to play
    }
    return plays to never
  }

  /** What one batch's answer means for each row; [dailyLimit] when Last.fm will take no more today. */
  class Outcome(val sent: Map<Long, Int>, val taken: Int, val ignored: Map<Int, Int>, val dailyLimit: Boolean)

  /**
   * [codes] are Last.fm's ignored codes for [rows], in order. Over the daily limit (5) a play is
   * left as it was, to go tomorrow. A code Last.fm didn't give (-1) counts as taken: it answered
   * "ok", and sending again risks the play twice.
   */
  fun outcome(rows: List<Long>, codes: List<Int>): Outcome {
    require(rows.size == codes.size)
    val sent = mutableMapOf<Long, Int>()
    val ignored = mutableMapOf<Int, Int>()
    var taken = 0
    var dailyLimit = false
    rows.forEachIndexed { i, row ->
      when (val code = codes[i]) {
        0, -1 -> {
          sent[row] = LastFmSent.TAKEN
          taken++
        }
        5 -> dailyLimit = true
        else -> {
          sent[row] = LastFmSent.ignored(code)
          ignored[code] = (ignored[code] ?: 0) + 1
        }
      }
    }
    return Outcome(sent, taken, ignored, dailyLimit)
  }

  /** The time Last.fm's history has to be read over to check [plays] (sorted by time): epoch millis. */
  fun window(plays: List<Pair<Long, LastFmPlay>>): Pair<Long, Long> =
    (plays.minOf { it.second.at } - SAME_LISTEN_MS) to (plays.maxOf { it.second.at } + SAME_LISTEN_MS)

  /**
   * The rows of [plays] already on Last.fm: a scrobble of the same song within [SAME_LISTEN_MS].
   * Each scrobble stands for one play only (the nearest), so a song played twice in a row, once
   * scrobbled, still sends the other.
   */
  fun alreadyThere(plays: List<Pair<Long, LastFmPlay>>, scrobbles: List<LastFmScrobble>): Set<Long> {
    val bySong = scrobbles.groupBy { song(it.artist, it.title) }.mapValues { (_, list) -> list.map { it.at }.toMutableList() }
    val found = mutableSetOf<Long>()
    for ((row, play) in plays.sortedBy { it.second.at }) {
      val times = bySong[song(play.artist, play.title)] ?: continue
      val nearest = times.minByOrNull { abs(it - play.at) } ?: continue
      if (abs(nearest - play.at) <= SAME_LISTEN_MS) {
        times.remove(nearest)
        found += row
      }
    }
    return found
  }

  // Last.fm corrects names (Bjork → Björk) and keeps its own case: compare letters and digits only.
  private fun song(artist: String, title: String) = key(artist) + "\u0000" + key(title)

  private fun key(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().filter { it.isLetterOrDigit() }
}
