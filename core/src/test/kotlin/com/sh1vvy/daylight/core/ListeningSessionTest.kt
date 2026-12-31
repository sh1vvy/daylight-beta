// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class ListeningSessionTest {
  private fun track(id: String) = Track("fixture", id, id, "Artist")

  @Test
  fun duplicateTracksKeepIndependentQueueIdentityAndCurrentPositionWhenMoved() {
    val s = ListeningSession().enqueue(track("a")).enqueue(track("a")).enqueue(track("b"))
    assertNotEquals(s.entries[0].id, s.entries[1].id)
    val selected = s.select(s.entries[1].id).copy(positionMs = 1234)
    val moved = selected.move(selected.currentId!!, 0)
    assertEquals(selected.currentId, moved.entries[0].id)
    assertEquals(1234, moved.positionMs)
  }

  @Test
  fun removingCurrentSelectsNextThenPreviousWithoutInvalidPosition() {
    val s = ListeningSession().enqueue(track("a")).enqueue(track("b")).enqueue(track("c"))
    val after = s.select(s.entries[1].id).copy(positionMs = 700).remove(s.entries[1].id)
    assertEquals("c", after.current!!.track.sourceId)
    assertEquals(0, after.positionMs)
    assertEquals("a", after.remove(after.currentId!!).current!!.track.sourceId)
    assertEquals(ListeningSession(), after.remove(after.currentId!!).remove(s.entries[0].id))
  }

  @Test
  fun longMutationSequenceAlwaysPreservesValidCurrentEntryAndUniqueIds() {
    var s = ListeningSession()
    repeat(400) { i ->
      s = s.enqueue(track("${i % 7}"))
      if (i % 2 == 0) s = s.move(s.entries.last().id, i % s.entries.size)
      if (i % 3 == 0) s = s.remove(s.currentId!!)
      assertEquals(s.entries.size, s.entries.map { it.id }.distinct().size)
      assertTrue(s.entries.isEmpty() || s.current != null)
    }
  }
}
