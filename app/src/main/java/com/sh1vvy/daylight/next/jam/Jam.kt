// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.jam

import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.TrackProvenance
import org.json.JSONArray
import org.json.JSONObject

// The Jam wire format (jam/PROTOCOL.md) and the state it adds up to. No Android or I/O here.

data class JamPerson(val id: String, val name: String, val avatar: String?, val here: Boolean)

/** What's playing, anchored to the server clock: at server time [at] the song was at [positionMs]. */
data class JamPlay(
  val rev: Long,
  val current: String?,
  val playing: Boolean,
  val positionMs: Long,
  val at: Long,
  val by: String?,
) {
  /** Where [current] is at server time [serverNow]; never past [durationMs] when it's known. */
  fun positionAt(serverNow: Long, durationMs: Long = 0): Long {
    val pos = positionMs + if (playing) (serverNow - at).coerceAtLeast(0) else 0
    return if (durationMs > 0) pos.coerceAtMost(durationMs) else pos
  }
}

enum class JamLink { CONNECTING, LIVE, RECONNECTING, ENDED }

data class JamState(
  val code: String,
  val you: String,
  val link: JamLink = JamLink.CONNECTING,
  val people: List<JamPerson> = emptyList(),
  val queue: List<QueueEntry> = emptyList(),
  val queueRev: Long = -1,
  val play: JamPlay? = null,
  /** Why the Jam ended for us ("left", "replaced", "ended", "kicked"…), once [link] is ENDED. */
  val endedBecause: String? = null,
  /** The last op the room refused, so the UI can say so once. */
  val refused: JamFrame.Nope? = null,
  /** Our recent ops the room has answered (applied or refused), newest last. */
  val answered: List<String> = emptyList(),
) {
  val current: QueueEntry?
    get() = play?.current?.let { id -> queue.firstOrNull { it.id == id } }

  val partner: JamPerson?
    get() = people.firstOrNull { it.id != you }

  /** Folds one frame in. Frames older than what we hold (by rev) are dropped. */
  fun apply(frame: JamFrame): JamState =
    when (frame) {
      is JamFrame.Welcome ->
        copy(you = frame.you, link = JamLink.LIVE, people = frame.people, queue = frame.queue,
          queueRev = frame.queueRev, play = frame.play, endedBecause = null)
      is JamFrame.People -> copy(people = frame.people)
      is JamFrame.Queue ->
        (if (frame.rev < queueRev) this else copy(queue = frame.entries, queueRev = frame.rev)).answering(frame.op)
      is JamFrame.Play -> (if (play != null && frame.play.rev < play.rev) this else copy(play = frame.play)).answering(frame.op)
      is JamFrame.Nope -> copy(refused = frame).answering(frame.op)
      is JamFrame.Bye -> copy(link = JamLink.ENDED, endedBecause = frame.why)
      is JamFrame.Pong, is JamFrame.Say, JamFrame.Unknown -> this
    }

  private fun answering(op: String?) = if (op == null || op in answered) this else copy(answered = (answered + op).takeLast(16))
}

sealed interface JamFrame {
  data class Welcome(
    val you: String,
    val code: String,
    val people: List<JamPerson>,
    val queue: List<QueueEntry>,
    val queueRev: Long,
    val play: JamPlay,
    val now: Long,
  ) : JamFrame
  data class People(val people: List<JamPerson>) : JamFrame
  data class Queue(val rev: Long, val entries: List<QueueEntry>, val by: String?, val op: String?) : JamFrame
  data class Play(val play: JamPlay, val op: String?, val now: Long) : JamFrame
  data class Pong(val sentAt: Long?, val now: Long) : JamFrame
  data class Nope(val op: String?, val why: String, val message: String) : JamFrame
  data class Bye(val why: String) : JamFrame
  /** A Daylight FM host line for both phones: the clip at [url] goes over the change from [from] to [to] (track keys). */
  data class Say(val by: String, val from: String, val to: String, val url: String, val talk: String, val text: String, val host: String?) : JamFrame
  data object Unknown : JamFrame

  companion object {
    /** Never throws: anything unreadable is [Unknown]. */
    fun parse(text: String): JamFrame =
      runCatching {
          val o = JSONObject(text)
          when (o.optString("t")) {
            "welcome" -> {
              val q = o.getJSONObject("queue")
              Welcome(o.getString("you"), o.getString("code"), people(o.getJSONArray("people")),
                entries(q.getJSONArray("entries")), q.getLong("rev"), play(o.getJSONObject("play")), o.getLong("now"))
            }
            "people" -> People(people(o.getJSONArray("people")))
            "queue" -> Queue(o.getLong("rev"), entries(o.getJSONArray("entries")), o.text("by"), o.text("op"))
            "play" -> Play(play(o), o.text("op"), o.getLong("now"))
            "pong" -> Pong(if (o.isNull("c")) null else o.optLong("c"), o.getLong("now"))
            "nope" -> Nope(o.text("op"), o.optString("why"), o.optString("message"))
            "bye" -> Bye(o.optString("why", "ended"))
            "say" -> Say(o.getString("by"), o.getString("from"), o.getString("to"), o.getString("url"), o.getString("talk"), o.optString("text"), o.text("host"))
            else -> Unknown
          }
        }
        .getOrDefault(Unknown)

    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifEmpty { null }

    private fun people(a: JSONArray) =
      List(a.length()) { i ->
        val p = a.getJSONObject(i)
        JamPerson(p.getString("id"), p.optString("name"), p.text("avatar"), p.optBoolean("here"))
      }

    private fun play(o: JSONObject) =
      JamPlay(o.getLong("rev"), o.text("current"), o.optBoolean("playing"), o.optLong("positionMs"),
        o.getLong("at"), o.text("by"))

    internal fun entries(a: JSONArray): List<QueueEntry> =
      (0 until a.length()).mapNotNull { i ->
        runCatching {
            val e = a.getJSONObject(i)
            val t = e.getJSONObject("track")
            QueueEntry(
              e.getString("id"),
              Track(
                provider = t.getString("provider"),
                sourceId = t.getString("sourceId"),
                title = t.optString("title"),
                artist = t.optString("artist"),
                artwork = t.text("artwork"),
                durationMs = t.optLong("durationMs"),
                provenance = t.text("provenance")?.let { name ->
                  TrackProvenance.entries.firstOrNull { it.name == name }
                } ?: TrackProvenance.UNVERIFIED,
              ),
            )
          }
          .getOrNull()
      }
  }
}

/** Something one phone asks the room to do. Entries keep their [QueueEntry.id] on the wire. */
sealed interface JamOp {
  data class Play(val positionMs: Long? = null) : JamOp
  data class Pause(val positionMs: Long? = null) : JamOp
  data class Seek(val positionMs: Long) : JamOp
  data class Select(val entry: String, val positionMs: Long = 0, val playing: Boolean = true) : JamOp
  /** Next after [from]; the room ignores it if the other phone already moved on. */
  data class Advance(val from: String) : JamOp
  data class Back(val from: String) : JamOp
  /** After [after] (play next = after the current entry), or at the end. */
  data class Add(val entries: List<QueueEntry>, val after: String? = null) : JamOp
  data class Remove(val entry: String) : JamOp
  data class Move(val entry: String, val to: Int) : JamOp
  data object Clear : JamOp
  data class Replace(
    val entries: List<QueueEntry>,
    val current: String? = null,
    val positionMs: Long = 0,
    val playing: Boolean = true,
  ) : JamOp

  fun encode(id: String): String {
    val o = JSONObject().put("t", "do").put("op", id)
    when (this) {
      is Play -> o.put("kind", "play").putOpt("positionMs", positionMs)
      is Pause -> o.put("kind", "pause").putOpt("positionMs", positionMs)
      is Seek -> o.put("kind", "seek").put("positionMs", positionMs)
      is Select -> o.put("kind", "select").put("entry", entry).put("positionMs", positionMs).put("playing", playing)
      is Advance -> o.put("kind", "advance").put("from", from)
      is Back -> o.put("kind", "back").put("from", from)
      is Add -> o.put("kind", "add").put("entries", entries.wire()).putOpt("after", after)
      is Remove -> o.put("kind", "remove").put("entry", entry)
      is Move -> o.put("kind", "move").put("entry", entry).put("to", to)
      Clear -> o.put("kind", "clear")
      is Replace ->
        o.put("kind", "replace").put("entries", entries.wire()).putOpt("current", current)
          .put("positionMs", positionMs).put("playing", playing)
    }
    return o.toString()
  }
}

/** The room takes https artwork only, and up to 1,000 songs. */
internal fun List<QueueEntry>.wire(): JSONArray =
  JSONArray().also { a ->
    for (e in take(MAX_ENTRIES)) {
      val t = e.track
      a.put(
        JSONObject().put("id", e.id).put(
          "track",
          JSONObject().put("provider", t.provider).put("sourceId", t.sourceId).put("title", t.title.take(300))
            .put("artist", t.artist.take(300)).putOpt("artwork", t.artwork?.takeIf { it.startsWith("https://") && it.length <= 1000 })
            .put("durationMs", t.durationMs).put("provenance", t.provenance.name),
        ),
      )
    }
  }

const val MAX_ENTRIES = 1000

/**
 * The server's clock as seen from this phone. Each ping gives an offset estimate; the one from
 * the quickest round trip is the least wrong, so that's the one used.
 */
class JamClock(private val keep: Int = 8) {
  private data class Sample(val offset: Long, val rtt: Long)
  private val samples = ArrayDeque<Sample>()
  /** A first reading with an unknown round trip, used only until a ping comes back. */
  private var rough: Long? = null

  /** Takes a server timestamp that arrived without a ping (the welcome) as a rough first reading. */
  @Synchronized
  fun roughly(serverNow: Long, receivedAt: Long) {
    rough = serverNow - receivedAt
  }

  /** [sentAt] and [receivedAt] are this phone's clock (elapsed ms); [serverNow] is from the pong. */
  @Synchronized
  fun sample(sentAt: Long, receivedAt: Long, serverNow: Long) {
    val rtt = receivedAt - sentAt
    if (rtt < 0) return
    samples.addLast(Sample(serverNow - (sentAt + rtt / 2), rtt))
    while (samples.size > keep) samples.removeFirst()
  }

  val ready: Boolean
    @Synchronized get() = samples.isNotEmpty()

  /** Round trip of the sample in use, for knowing how much to trust it. */
  val rtt: Long?
    @Synchronized get() = samples.minByOrNull { it.rtt }?.rtt

  @Synchronized
  fun serverNow(localNow: Long): Long = localNow + (samples.minByOrNull { it.rtt }?.offset ?: rough ?: 0)

  @Synchronized
  fun reset() {
    samples.clear()
    rough = null
  }
}
