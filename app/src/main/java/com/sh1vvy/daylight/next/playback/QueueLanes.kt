// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import androidx.media3.common.MediaItem
import com.sh1vvy.daylight.player.PlayerQueueLane
import com.sh1vvy.daylight.player.PlayerQueueLane.ADDED
import com.sh1vvy.daylight.player.PlayerQueueLane.COLLECTION
import com.sh1vvy.daylight.player.PlayerQueueLane.RADIO
import kotlin.random.Random

internal const val LANE_EXTRA = "lane"

/** Which lane a queued song belongs to; a song with no mark is part of the list being played. */
internal fun MediaItem.lane(): PlayerQueueLane {
  // Looked up, not valueOf: most songs carry no mark, and a thrown exception per song per player
  // event adds up on a long queue.
  val mark = mediaMetadata.extras?.getString(LANE_EXTRA) ?: return PlayerQueueLane.COLLECTION
  return PlayerQueueLane.entries.firstOrNull { it.name == mark } ?: PlayerQueueLane.COLLECTION
}

/**
 * Where a song you add goes: right after what's playing and the songs you added before it, ahead
 * of the list and of anything autoplay has queued. Adding five in a row keeps their order.
 */
internal fun addedSlot(lanes: List<PlayerQueueLane>, current: Int): Int {
  var at = (current + 1).coerceIn(0, lanes.size)
  while (at < lanes.size && lanes[at] == PlayerQueueLane.ADDED) at++
  return at
}

/** Shuffling mixes only the list being played; what you added stays first, autoplay stays last. */
internal fun <T> shuffledUpcoming(upcoming: List<T>, laneOf: (T) -> PlayerQueueLane, random: Random = Random): List<T> {
  val byLane = upcoming.groupBy(laneOf)
  return PlayerQueueLane.entries.flatMap { lane ->
    val songs = byLane[lane].orEmpty()
    if (lane == PlayerQueueLane.COLLECTION) songs.shuffled(random) else songs
  }
}

/** Puts shuffled songs back in their original order, by lane first; songs added since keep theirs. */
internal fun <T> unshuffledUpcoming(upcoming: List<T>, original: List<String>, idOf: (T) -> String, laneOf: (T) -> PlayerQueueLane): List<T> {
  val rank = original.withIndex().associate { (i, id) -> id to i }
  return upcoming.sortedWith(compareBy({ laneOf(it).ordinal }, { rank[idOf(it)] ?: Int.MAX_VALUE }))
}

/**
 * Shuffle on, as the big players do it: the whole list is mixed, not only what's left of it. The
 * song playing stays playing; the list's other songs (heard ones too) come after it in a new
 * order, behind what you added and ahead of autoplay's. With no list to speak of (a song's radio),
 * the radio's songs to come are mixed instead. Returns the queue and where the song playing now is.
 */
internal fun <T> shuffledQueue(queue: List<T>, current: Int, laneOf: (T) -> PlayerQueueLane, random: Random = Random): Pair<List<T>, Int> {
  if (current !in queue.indices) return queue to current
  val playing = queue[current]
  val before = queue.subList(0, current)
  val after = queue.subList(current + 1, queue.size)
  if (laneOf(playing) == COLLECTION && queue.count { laneOf(it) == COLLECTION } > 1) {
    val heard = before.filter { laneOf(it) != COLLECTION }
    return (heard + playing + shuffledUpcoming(before.filter { laneOf(it) == COLLECTION } + after, laneOf, random)) to heard.size
  }
  // Playing something you added, or autoplay's: the songs still to come are mixed, the list's if
  // there are any, else autoplay's.
  val lane = if (after.count { laneOf(it) == COLLECTION } > 1) COLLECTION else RADIO
  val mixed = PlayerQueueLane.entries.flatMap { l -> after.filter { laneOf(it) == l }.let { if (l == lane) it.shuffled(random) else it } }
  return (before + playing + mixed) to current
}

/**
 * Shuffle off: the list carries on in its own order from the song playing, the way Spotify and
 * Apple Music do. The list's songs before it go behind it (so Previous steps back through the list),
 * the ones after it come next, heard or not. What you added stays first, autoplay's stays last, and
 * songs that weren't there when shuffle went on ([original] is the queue's order then) keep theirs.
 */
internal fun <T> unshuffledQueue(queue: List<T>, current: Int, original: List<String>, idOf: (T) -> String, laneOf: (T) -> PlayerQueueLane): Pair<List<T>, Int> {
  if (current !in queue.indices) return queue to current
  val rank = original.withIndex().associate { (i, id) -> id to i }
  val playing = queue[current]
  val at = rank[idOf(playing)]
  val after = queue.subList(current + 1, queue.size)
  if (at == null || laneOf(playing) != COLLECTION)
    return (queue.subList(0, current + 1) + unshuffledUpcoming(after, original, idOf, laneOf)) to current
  val before = queue.subList(0, current)
  fun listed(item: T) = laneOf(item) == COLLECTION && idOf(item) in rank
  val list = (before + after).filter(::listed).sortedBy { rank.getValue(idOf(it)) }
  val behind = before.filterNot(::listed) + list.filter { rank.getValue(idOf(it)) < at }
  val ahead =
    after.filter { laneOf(it) == ADDED } +
      list.filter { rank.getValue(idOf(it)) > at } +
      after.filter { laneOf(it) == COLLECTION && idOf(it) !in rank } +
      after.filter { laneOf(it) == RADIO }.sortedBy { rank[idOf(it)] ?: Int.MAX_VALUE }
  return (behind + playing + ahead) to behind.size
}

/**
 * "Clear" clears what's up next: the songs you added and the rest of the list. Autoplay's songs
 * stay; they're the ∞ switch's to keep or drop, and with it on they'd only be found again.
 */
internal fun <T> clearedUpcoming(upcoming: List<T>, laneOf: (T) -> PlayerQueueLane): List<T> =
  upcoming.filter { laneOf(it) == RADIO }
