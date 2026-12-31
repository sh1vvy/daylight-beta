// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.PlaybackException
import com.sh1vvy.daylight.player.PlayerQueueLane.ADDED
import com.sh1vvy.daylight.player.PlayerQueueLane.COLLECTION
import com.sh1vvy.daylight.player.PlayerQueueLane.RADIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class QueueLanesTest {
  @Test
  fun anAddedSongGoesAfterWhatYouAddedBeforeAndAheadOfTheRest() {
    assertEquals(1, addedSlot(listOf(COLLECTION, COLLECTION, RADIO), 0))
    assertEquals(3, addedSlot(listOf(COLLECTION, ADDED, ADDED, COLLECTION, RADIO), 0))
    // Added songs behind the playing one don't count.
    assertEquals(2, addedSlot(listOf(ADDED, COLLECTION, COLLECTION, RADIO), 1))
    assertEquals(0, addedSlot(emptyList(), -1))
    assertEquals(2, addedSlot(listOf(COLLECTION, COLLECTION), 1))
  }

  @Test
  fun shuffleMixesOnlyTheList() {
    val queue = listOf("a1" to ADDED, "a2" to ADDED) + (1..30).map { "c$it" to COLLECTION } + listOf("r1" to RADIO, "r2" to RADIO)
    val shuffled = shuffledUpcoming(queue, { it.second }, Random(7))
    assertEquals(queue.take(2), shuffled.take(2))
    assertEquals(queue.takeLast(2), shuffled.takeLast(2))
    assertEquals(queue.toSet(), shuffled.toSet())
    assertNotEquals(queue.subList(2, 32), shuffled.subList(2, 32))
  }

  @Test
  fun turningShuffleOffRestoresTheOrderAndKeepsLateAdditionsInTheirLane() {
    val original = listOf("c1", "c2", "c3", "c4")
    val shuffled = listOf("a9" to ADDED, "c3" to COLLECTION, "c1" to COLLECTION, "c4" to COLLECTION, "c2" to COLLECTION, "r1" to RADIO)
    val restored = unshuffledUpcoming(shuffled, original, { it.first }, { it.second }).map { it.first }
    assertEquals(listOf("a9", "c1", "c2", "c3", "c4", "r1"), restored)
  }

  private val lane = { item: Pair<String, com.sh1vvy.daylight.player.PlayerQueueLane> -> item.second }
  private val id = { item: Pair<String, com.sh1vvy.daylight.player.PlayerQueueLane> -> item.first }
  private fun album(n: Int) = (1..n).map { "c$it" to COLLECTION }

  @Test
  fun shufflingMidAlbumMixesTheWholeAlbumAroundTheSongPlaying() {
    // On song 8 of 10: the other nine (heard ones too) come next, not only the last two.
    val queue = album(10) + listOf("r1" to RADIO)
    val (shuffled, now) = shuffledQueue(queue, 7, lane, Random(3))
    assertEquals(0, now)
    assertEquals("c8", shuffled[now].first)
    assertEquals(queue.toSet(), shuffled.toSet())
    assertEquals(9, shuffled.subList(1, 10).count { it.second == COLLECTION })
    assertEquals("r1", shuffled.last().first)
  }

  @Test
  fun aSongsRadioShufflesItsRadio() {
    val queue = listOf("seed" to COLLECTION) + (1..10).map { "r$it" to RADIO }
    val (shuffled, now) = shuffledQueue(queue, 0, lane, Random(5))
    assertEquals(0, now)
    assertEquals("seed", shuffled.first().first)
    assertEquals(queue.toSet(), shuffled.toSet())
    assertNotEquals(queue, shuffled)
  }

  @Test
  fun oneSongShufflesToItself() {
    val queue = listOf("only" to COLLECTION)
    assertEquals(queue to 0, shuffledQueue(queue, 0, lane, Random(1)))
    assertEquals(queue to 0, unshuffledQueue(queue, 0, listOf("only"), id, lane))
  }

  @Test
  fun shuffleOffCarriesOnInTheAlbumsOrderFromTheSongPlaying() {
    val original = (1..6).map { "c$it" }
    // Heard c5 then c2 in shuffle, now on c4; you added a9 meanwhile, autoplay is waiting.
    val queue = listOf("c5" to COLLECTION, "c2" to COLLECTION, "c4" to COLLECTION, "a9" to ADDED, "c6" to COLLECTION, "c1" to COLLECTION, "c3" to COLLECTION, "r1" to RADIO)
    val (restored, now) = unshuffledQueue(queue, 2, original, id, lane)
    assertEquals(listOf("c1", "c2", "c3", "c4", "a9", "c5", "c6", "r1"), restored.map { it.first })
    assertEquals(3, now)
  }

  @Test
  fun shuffleOffWhilePlayingSomethingYouAddedOnlyReordersWhatsToCome() {
    val original = listOf("a1", "c1", "c2", "c3")
    val queue = listOf("a1" to ADDED, "c3" to COLLECTION, "c1" to COLLECTION, "c2" to COLLECTION)
    val (restored, now) = unshuffledQueue(queue, 0, original, id, lane)
    assertEquals(listOf("a1", "c1", "c2", "c3"), restored.map { it.first })
    assertEquals(0, now)
  }

  @Test
  fun shuffleOnThenOffGivesTheListBack() {
    val queue = album(12)
    val (shuffled, now) = shuffledQueue(queue, 4, lane, Random(11))
    val (restored, back) = unshuffledQueue(shuffled, now, queue.map { it.first }, id, lane)
    assertEquals(queue, restored)
    assertEquals(4, back)
  }

  @Test
  fun clearClearsUpNextAndLeavesAutoplayToItsSwitch() {
    val upcoming = listOf("a1" to ADDED, "c2" to COLLECTION, "r1" to RADIO, "r2" to RADIO)
    assertEquals(listOf("r1", "r2"), clearedUpcoming(upcoming, lane).map { it.first })
    assertEquals(emptyList(), clearedUpcoming(listOf("a1" to ADDED), lane))
  }

  @Test
  fun aFailedSongIsRetriedOnceThenSkippedThenTheQueueStops() {
    val code = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    assertEquals(Recovery.RETRY, PlaybackRecovery.next(code, retried = false, skipped = 0, hasNext = true))
    assertEquals(Recovery.SKIP, PlaybackRecovery.next(code, retried = true, skipped = 0, hasNext = true))
    assertEquals(Recovery.STOP, PlaybackRecovery.next(code, retried = true, skipped = PlaybackRecovery.MAX_SKIPS, hasNext = true))
    assertEquals(Recovery.STOP, PlaybackRecovery.next(code, retried = true, skipped = 0, hasNext = false))
  }

  @Test
  fun losingTheConnectionNeverEatsTheQueue() {
    assertEquals(
      Recovery.STOP,
      PlaybackRecovery.next(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, retried = false, skipped = 0, hasNext = true),
    )
  }
}
