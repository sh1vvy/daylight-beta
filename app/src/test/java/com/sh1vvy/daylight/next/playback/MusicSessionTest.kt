// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import org.junit.Test

class MusicSessionTest {
  private fun unknown(id: String) = Track("youtube", id, "Track $id", "Artist")

  private fun audio(id: String) = unknown(id).copy(provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  private fun entry(id: String, track: Track) = QueueEntry(id, track)

  @Test
  fun unchangedCurrentRecordingKeepsOccurrenceIdsOrderingAndResumePosition() {
    val first = entry("first-occurrence", audio("first"))
    val current = entry("selected-occurrence", unknown("current"))
    val duplicate = entry("repeat-occurrence", audio("current"))
    val saved = ListeningSession(listOf(first, current, duplicate), current.id, 42_500)
    val verified = audio("current").copy(title = "Correct studio title", albumTitle = "Album")

    val restored = verifiedMusicSession(saved, mapOf(current.track.key to verified), false)

    assertEquals(saved.entries.map(QueueEntry::id), restored.entries.map(QueueEntry::id))
    assertEquals(current.id, restored.currentId)
    assertEquals(42_500L, restored.positionMs)
    assertEquals(verified, restored.current?.track)
    assertEquals(listOf("first", "current", "current"), restored.entries.map { it.track.sourceId })
    assertFalse(saved.current!!.track.isCatalogAudio)
  }

  @Test
  fun removingUnsafeCurrentChoosesFollowingValidOccurrenceAndResetsItsPosition() {
    val earlier = entry("earlier", audio("earlier"))
    val current = entry("unsafe-current", unknown("video"))
    val anotherUnsafe = entry("another-unsafe", unknown("unresolved"))
    val following = entry("following", audio("following"))
    val last = entry("last", audio("last"))
    val saved =
      ListeningSession(listOf(earlier, current, anotherUnsafe, following, last), current.id, 91_000)

    val restored = verifiedMusicSession(saved, emptyMap(), false)

    assertEquals(listOf(earlier, following, last), restored.entries)
    assertEquals(following.id, restored.currentId)
    assertEquals(0L, restored.positionMs)
    assertEquals(current.id, saved.currentId)
    assertEquals(91_000L, saved.positionMs)
  }

  @Test
  fun explicitlyLinkedMusicCounterpartKeepsOccurrenceIdentityButCannotReuseVideoPosition() {
    val current = entry("same-occurrence", unknown("music-video"))
    val next = entry("next-occurrence", audio("next"))
    val saved = ListeningSession(listOf(current, next), current.id, 75_000)
    val counterpart = audio("studio-audio")

    val restored = verifiedMusicSession(saved, mapOf(current.track.key to counterpart), false)

    assertEquals(listOf(current.id, next.id), restored.entries.map(QueueEntry::id))
    assertEquals(current.id, restored.currentId)
    assertEquals(counterpart, restored.current?.track)
    assertEquals(0L, restored.positionMs)
    assertEquals("music-video", saved.current?.track?.sourceId)
  }

  @Test
  fun allUnresolvedReturnsAnEmptyVisibleQueueWithoutMutatingSavedEntries() {
    val first = entry("first", unknown("unresolved-first"))
    val selected = entry("selected", unknown("unresolved-selected"))
    val saved = ListeningSession(listOf(first, selected), selected.id, 18_700)
    val originalEntries = saved.entries.toList()
    // An unverified response cannot grant music provenance.
    val restored = verifiedMusicSession(saved, mapOf(first.track.key to first.track), false)

    assertEquals(ListeningSession(), restored)
    assertEquals(originalEntries, saved.entries)
    assertEquals(selected.id, saved.currentId)
    assertEquals(18_700L, saved.positionMs)
  }

  @Test
  fun localFixturesAreAvailableOnlyWhenExplicitlyAllowedAndOtherUnknownProvidersStayOut() {
    val fixture = entry("fixture", Track("fixture", "file:///private/test.wav", "Fixture", "Test"))
    val other = entry("other", Track("other", "unknown", "Unknown provider", "Test"))
    val saved = ListeningSession(listOf(fixture, other), fixture.id, 1_200)

    assertEquals(ListeningSession(), verifiedMusicSession(saved, emptyMap(), false))
    val debug = verifiedMusicSession(saved, emptyMap(), true)
    assertEquals(listOf(fixture), debug.entries)
    assertEquals(fixture.id, debug.currentId)
    assertEquals(1_200L, debug.positionMs)
  }

  @Test
  fun removedLastCurrentFallsBackToLastRetainedOccurrenceAndResetsPosition() {
    val first = entry("first", audio("first"))
    val previous = entry("previous", audio("previous"))
    val removed = entry("removed", unknown("video"))
    val saved = ListeningSession(listOf(first, previous, removed), removed.id, 9_500)

    val restored = verifiedMusicSession(saved, emptyMap(), false)

    assertEquals(previous.id, restored.currentId)
    assertEquals(listOf(first, previous), restored.entries)
    assertEquals(0L, restored.positionMs)
  }

  @Test
  fun partialProjectionKeepsAllUnresolvedOccurrencesForTheNextRestore() {
    val first = entry("first", unknown("first"))
    val middle = entry("middle", unknown("middle"))
    val last = entry("last", unknown("last"))
    val original = ListeningSession(listOf(first, middle, last), first.id, 4_500)
    val projection = verifiedMusicSession(original, mapOf(first.track.key to audio("first")), false)
    val durable = pendingMusicSession(original, projection, false)!!
    assertEquals(original.entries.map(QueueEntry::id), durable.entries.map(QueueEntry::id))
    assertEquals(audio("first"), durable.entries.first().track)
    assertEquals(middle, durable.entries[1])
    assertEquals(last, durable.entries[2])
    assertEquals(4_500L, durable.positionMs)
    val nextProjection =
      verifiedMusicSession(durable, mapOf(last.track.key to audio("last")), false)
    assertEquals(listOf("first", "last"), nextProjection.entries.map(QueueEntry::id))
    assertEquals(3, pendingMusicSession(durable, nextProjection, false)!!.entries.size)
  }

  @Test
  fun durablePendingQueueTracksVisiblePlaybackAndRadioAppendsWithoutRevivingTrimmedKnownSongs() {
    val trimmed = entry("trimmed", audio("trimmed"))
    val unresolved = entry("unresolved", unknown("unresolved"))
    val current = entry("current", audio("current"))
    val radio = entry("radio", audio("radio"))
    val original = ListeningSession(listOf(trimmed, unresolved, current), current.id, 12_000)
    val visible = ListeningSession(listOf(current, radio), radio.id, 2_300)
    val durable = retainingPendingMusicSession(original, visible, false)
    assertEquals(listOf(unresolved, current, radio), durable.entries)
    assertEquals(radio.id, durable.currentId)
    assertEquals(2_300L, durable.positionMs)
    assertEquals(original, retainingPendingMusicSession(original, ListeningSession(), false))
    val fullyConfirmed =
      verifiedMusicSession(durable, mapOf(unresolved.track.key to audio("unresolved")), false)
    assertNull(pendingMusicSession(durable, fullyConfirmed, false))
  }
}
