package com.sh1vvy.daylight.next.jam

import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.json.JSONObject

class JamTest {
  private fun entry(id: String) =
    QueueEntry(id, Track("youtube", "v$id", "Song $id", "Artist", "https://img/$id", 200_000, TrackProvenance.MUSIC_CATALOG_AUDIO))

  private val welcome =
    """{"t":"welcome","you":"me","code":"ABC234",
      "people":[{"id":"me","name":"Sam","avatar":null,"here":true},{"id":"p2","name":"Partner","avatar":"https://a","here":false}],
      "queue":{"rev":3,"entries":[
        {"id":"a","track":{"provider":"youtube","sourceId":"va","title":"A","artist":"X","artwork":null,"durationMs":180000,"provenance":"MUSIC_VIDEO"}},
        {"id":"bad","track":{"title":"no provider"}},
        {"id":"b","track":{"provider":"youtube","sourceId":"vb","title":"B","artist":"Y","durationMs":0,"provenance":"SOMETHING_NEW"}}],"by":"p2"},
      "play":{"rev":5,"current":"a","playing":true,"positionMs":1000,"at":50000,"by":"p2"},"now":50100}"""

  @Test
  fun welcomeBuildsTheStateAndSkipsBrokenEntries() {
    val s = JamState("ABC234", "me").apply(JamFrame.parse(welcome))
    assertEquals(JamLink.LIVE, s.link)
    assertEquals(listOf("a", "b"), s.queue.map { it.id })
    assertEquals(TrackProvenance.MUSIC_VIDEO, s.queue[0].track.provenance)
    assertEquals(TrackProvenance.UNVERIFIED, s.queue[1].track.provenance)
    assertEquals("a", s.current?.id)
    assertEquals("Partner", s.partner?.name)
    assertEquals(3, s.queueRev)
  }

  @Test
  fun staleFramesAreDropped() {
    val s = JamState("ABC234", "me").apply(JamFrame.parse(welcome))
    val oldPlay = JamFrame.parse("""{"t":"play","rev":4,"current":"b","playing":false,"positionMs":0,"at":1,"by":null,"now":2}""")
    assertEquals("a", s.apply(oldPlay).play?.current)
    val oldQueue = JamFrame.parse("""{"t":"queue","rev":2,"entries":[],"by":null}""")
    assertEquals(2, s.apply(oldQueue).queue.size)
    val newPlay = JamFrame.parse("""{"t":"play","rev":6,"current":"b","playing":false,"positionMs":0,"at":1,"by":"me","op":"o1","now":2}""")
    assertEquals("b", s.apply(newPlay).play?.current)
    assertEquals("o1", (newPlay as JamFrame.Play).op)
  }

  @Test
  fun byeEndsAndNopeIsKept() {
    val s = JamState("ABC234", "me").apply(JamFrame.parse(welcome))
    val nope = s.apply(JamFrame.parse("""{"t":"nope","op":"o9","why":"not_found","message":"gone"}"""))
    assertEquals("not_found", nope.refused?.why)
    val ended = s.apply(JamFrame.parse("""{"t":"bye","why":"ended"}"""))
    assertEquals(JamLink.ENDED, ended.link)
    assertEquals("ended", ended.endedBecause)
  }

  @Test
  fun garbageIsUnknownNotACrash() {
    assertIs<JamFrame.Unknown>(JamFrame.parse("not json"))
    assertIs<JamFrame.Unknown>(JamFrame.parse("""{"t":"play"}"""))
    assertIs<JamFrame.Unknown>(JamFrame.parse("""{"t":"teleport"}"""))
  }

  @Test
  fun positionFollowsTheAnchorAndStopsAtTheEnd() {
    val p = JamPlay(1, "a", playing = true, positionMs = 1_000, at = 10_000, by = null)
    assertEquals(1_000, p.positionAt(9_000)) // before the anchor: waiting to start together
    assertEquals(6_000, p.positionAt(15_000))
    assertEquals(180_000, p.positionAt(1_000_000, durationMs = 180_000))
    assertEquals(1_000, p.copy(playing = false).positionAt(99_999))
  }

  @Test
  fun opsEncodeAsTheProtocolSays() {
    val add = JSONObject(JamOp.Add(listOf(entry("x")), after = "a").encode("o1"))
    assertEquals("do", add.getString("t"))
    assertEquals("o1", add.getString("op"))
    assertEquals("add", add.getString("kind"))
    assertEquals("a", add.getString("after"))
    val track = add.getJSONArray("entries").getJSONObject(0).getJSONObject("track")
    assertEquals("vx", track.getString("sourceId"))
    assertEquals("MUSIC_CATALOG_AUDIO", track.getString("provenance"))

    assertEquals("advance", JSONObject(JamOp.Advance("a").encode("o2")).getString("kind"))
    assertEquals(false, JSONObject(JamOp.Play().encode("o3")).has("positionMs"))
    assertEquals(42, JSONObject(JamOp.Seek(42).encode("o4")).getLong("positionMs"))
  }

  @Test
  fun wireDropsInsecureArtworkAndCapsTheQueue() {
    val insecure = entry("a").let { it.copy(track = it.track.copy(artwork = "http://img")) }
    assertEquals(false, listOf(insecure).wire().getJSONObject(0).getJSONObject("track").has("artwork"))
    assertEquals(MAX_ENTRIES, List(MAX_ENTRIES + 5) { entry("e$it") }.wire().length())
  }

  @Test
  fun entriesRoundTrip() {
    val back = JamFrame.entries(listOf(entry("a"), entry("b")).wire())
    assertEquals(listOf(entry("a"), entry("b")), back)
  }

  @Test
  fun clockTrustsTheQuickestRoundTrip() {
    val clock = JamClock()
    assertEquals(false, clock.ready)
    clock.roughly(serverNow = 80_000, receivedAt = 1_000)
    assertEquals(false, clock.ready)
    assertEquals(81_000, clock.serverNow(2_000)) // rough until a ping comes back
    clock.sample(sentAt = 1_000, receivedAt = 1_400, serverNow = 50_300) // slow: offset 49_100
    clock.sample(sentAt = 2_000, receivedAt = 2_040, serverNow = 51_020) // quick: offset 49_000
    assertEquals(40, clock.rtt)
    assertEquals(52_000, clock.serverNow(3_000))
    clock.sample(sentAt = 5_000, receivedAt = 4_000, serverNow = 0) // clock went backwards: ignored
    assertEquals(40, clock.rtt)
    clock.reset()
    assertNull(clock.rtt)
  }

  @Test
  fun codesNormalise() {
    assertEquals("ABC234", JamClient.normalize(" abc-234 "))
  }
}
