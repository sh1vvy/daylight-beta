package com.sh1vvy.daylight.next.jam

import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.core.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class JamSyncTest {
  private fun q(vararg ids: String) = ids.map { QueueEntry(it, Track("youtube", "v$it", it, "A")) }
  private fun ops(before: List<QueueEntry>, after: List<QueueEntry>) = queueOps(before, after, "a", 1_000, true)

  @Test
  fun sameQueueSendsNothing() = assertEquals(emptyList(), ops(q("a", "b"), q("a", "b")))

  @Test
  fun removals() = assertEquals(listOf(JamOp.Remove("b"), JamOp.Remove("d")), ops(q("a", "b", "c", "d"), q("a", "c")))

  @Test
  fun oneMove() {
    assertEquals(listOf(JamOp.Move("d", 1)), ops(q("a", "b", "c", "d"), q("a", "d", "b", "c")))
    assertEquals(listOf(JamOp.Move("b", 3)), ops(q("a", "b", "c", "d"), q("a", "c", "d", "b")))
  }

  @Test
  fun appendAndPlayNext() {
    assertEquals(listOf(JamOp.Add(q("x", "y"))), ops(q("a", "b"), q("a", "b", "x", "y")))
    assertEquals(listOf(JamOp.Add(q("x"), after = "a")), ops(q("a", "b"), q("a", "x", "b")))
    assertEquals(listOf(JamOp.Add(q("x"))), ops(emptyList(), q("x")))
  }

  @Test
  fun anythingElseIsAReplace() {
    // Inserted at the very start, a scattered insert, a swap of two, and a whole new album.
    for (after in listOf(q("x", "a", "b"), q("x", "a", "y", "b"), q("b", "a", "d", "c"), q("p", "q"))) {
      val op = ops(q("a", "b", "c", "d").take(if (after.size == 3) 2 else 4), after).single()
      assertIs<JamOp.Replace>(op)
      assertEquals(after, op.entries)
    }
    // current falls back to the room's choice when it isn't in the new queue
    assertEquals(null, (queueOps(q("a"), q("p", "q"), "a", 0, true).single() as JamOp.Replace).current)
  }

  @Test
  fun clearingEverything() = assertEquals(listOf(JamOp.Remove("a"), JamOp.Remove("b")), ops(q("a", "b"), emptyList()))

  @Test
  fun corrections() {
    assertEquals(Correction.None, correction(30))
    assertEquals(Correction.None, correction(-40))
    assertEquals(Correction.Nudge(0.97f), correction(100)) // ahead: slow down
    assertEquals(Correction.Nudge(1.03f), correction(-200)) // behind: catch up
    assertEquals(Correction.Seek, correction(401))
    assertEquals(Correction.Seek, correction(-5_000))
  }

  @Test
  fun answeredOpsAreRemembered() {
    var s = JamState("ABC234", "me")
    s = s.apply(JamFrame.parse("""{"t":"queue","rev":1,"entries":[],"by":"me","op":"o1"}"""))
    s = s.apply(JamFrame.parse("""{"t":"play","rev":1,"current":null,"playing":false,"positionMs":0,"at":0,"by":"me","op":"o1","now":0}"""))
    s = s.apply(JamFrame.parse("""{"t":"nope","op":"o2","why":"x","message":"y"}"""))
    s = s.apply(JamFrame.parse("""{"t":"play","rev":2,"current":null,"playing":false,"positionMs":0,"at":0,"by":"p2","now":0}"""))
    assertEquals(listOf("o1", "o2"), s.answered)
  }
}
