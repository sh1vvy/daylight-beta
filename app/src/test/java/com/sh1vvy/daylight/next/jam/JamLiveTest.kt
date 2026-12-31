package com.sh1vvy.daylight.next.jam

import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.core.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Two JamClients against the real server. Off by default; run with
 * `JAM_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*JamLiveTest'` (JAM_URL picks another server).
 */
class JamLiveTest {
  private class Memory : JamSeats {
    var seat: JamSeat? = null
    override fun load() = seat
    override fun save(seat: JamSeat?) { this.seat = seat }
  }

  private fun entry(id: String) = QueueEntry(id, Track("youtube", "v$id", "Live $id", "Smoke", durationMs = 180_000))

  @Test
  fun twoPhonesShareOneSession() {
    if (System.getenv("JAM_LIVE") != "1") return
    val server = System.getenv("JAM_URL") ?: JAM_SERVER
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val a = JamClient(Memory(), scope, server)
    val b = JamClient(Memory(), scope, server)
    val stamp = System.currentTimeMillis()
    try {
      runBlocking {
        withTimeout(20_000) {
          val started = a.start(JamIdentity("Live A", "live-a-$stamp"))
          b.join(started.code.lowercase(), JamIdentity("Live B", "live-b-$stamp"))
          a.state.filterNotNull().first { it.link == JamLink.LIVE && it.people.size == 2 }
          b.state.filterNotNull().first { it.link == JamLink.LIVE }
          assertEquals("Live B", a.state.value?.partner?.name)

          assertNotNull(a.send(JamOp.Replace(listOf(entry("a"), entry("b")), playing = true)))
          val synced = b.state.filterNotNull().first { it.current?.id == "a" && it.play?.playing == true }
          assertEquals(listOf("a", "b"), synced.queue.map { it.id })

          // Both reach the end of "a" together: one advance.
          a.send(JamOp.Advance("a"))
          b.send(JamOp.Advance("a"))
          val moved = a.state.filterNotNull().first { it.current?.id == "b" }
          kotlinx.coroutines.delay(500)
          assertEquals(moved.play?.rev, a.state.value?.play?.rev)

          // The clock: after the ping burst, both phones agree on server time within their round trips.
          a.state.filterNotNull().first { a.clock.ready }
          kotlinx.coroutines.delay(1_800)
          val gap = kotlin.math.abs(a.serverNow() - b.serverNow())
          println("jam live: rtt a=${a.clock.rtt}ms b=${b.clock.rtt}ms, clock gap ${gap}ms")
          assertTrue(gap < (a.clock.rtt ?: 0) + (b.clock.rtt ?: 0) + 50, "clocks ${gap}ms apart")

          b.send(JamOp.Select("nope"))
          assertEquals("not_found", b.state.filterNotNull().first { it.refused != null }.refused?.why)

          b.leave()
          assertEquals(1, a.state.filterNotNull().first { it.people.size == 1 }.people.size)
          a.leave()
          assertEquals(JamLink.ENDED, a.state.value?.link)
        }
      }
    } finally {
      scope.cancel()
    }
  }
}
