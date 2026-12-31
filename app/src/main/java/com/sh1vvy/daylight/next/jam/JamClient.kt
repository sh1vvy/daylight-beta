// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.jam

import android.content.Context
import androidx.core.content.edit
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

const val JAM_SERVER = "https://jam.streamdaylight.tech"

/** Who you are to a Jam. [device] is stable per install, so rejoining replaces your old seat. */
data class JamIdentity(val name: String, val device: String, val avatar: String? = null)

/** A seat in a Jam: the secret only ever goes in the Authorization header. */
data class JamSeat(val code: String, val you: String, val secret: String)

/** Where the seat for the Jam you're in is kept between launches. */
interface JamSeats {
  fun load(): JamSeat?
  fun save(seat: JamSeat?)
}

class PrefsJamSeats(context: Context) : JamSeats {
  private val prefs = context.getSharedPreferences("jam", Context.MODE_PRIVATE)

  override fun load(): JamSeat? =
    prefs.getString("seat", null)?.let {
      runCatching { JSONObject(it).run { JamSeat(getString("code"), getString("you"), getString("secret")) } }.getOrNull()
    }

  override fun save(seat: JamSeat?) {
    prefs.edit {
      if (seat == null) remove("seat")
      else putString("seat", JSONObject().put("code", seat.code).put("you", seat.you).put("secret", seat.secret).toString())
    }
  }

  /** This install's device id, made once. */
  fun device(): String =
    prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("device", it) } }
}

class JamRefused(val status: Int, val why: String, message: String) : IOException(message)

/**
 * One phone's line to a Jam: create/join/leave over HTTPS, then a live WebSocket whose frames add
 * up to [state]. Reconnects with backoff on its own; ends only on leave, or when the room says so.
 */
class JamClient(
  private val seats: JamSeats,
  private val scope: CoroutineScope,
  private val server: String = JAM_SERVER,
  private val http: OkHttpClient = defaultHttp,
  /** A monotonic clock in ms (SystemClock.elapsedRealtime on the phone). */
  private val localNow: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val _state = MutableStateFlow<JamState?>(null)
  val state: StateFlow<JamState?> = _state.asStateFlow()
  val clock = JamClock()

  @Volatile private var seat: JamSeat? = null
  @Volatile private var socket: WebSocket? = null
  private var live: Job? = null
  private val opIds = AtomicLong()

  /** This phone opened the Jam (rather than joining it), so its music is the one the Jam starts with. */
  @Volatile var createdHere = false
    private set

  /** Server time now, once at least one ping has come back; the phone's own guess before that. */
  fun serverNow(): Long = clock.serverNow(localNow())

  suspend fun start(who: JamIdentity): JamState = switchTo(post("/v1/jams", who.json(), null)).also { createdHere = true }

  /** Joins [code]. If that fails (ended, full, offline) nothing changes: you stay in any Jam you're in. */
  suspend fun join(code: String, who: JamIdentity): JamState =
    switchTo(post("/v1/jams/${normalize(code)}/people", who.json(), null)).also { createdHere = false }

  /** Moves to the seat the room just gave us, then leaves the old Jam properly so nobody waits on a ghost. */
  private suspend fun switchTo(body: JSONObject): JamState {
    val old = seat
    val now = enter(body)
    if (old != null && old.code != now.code)
      runCatching { request("DELETE", "/v1/jams/${old.code}/people/me", null, old.secret) }
    return now
  }

  /** Picks the Jam back up after a restart, if a seat was kept. */
  fun resume(): Boolean {
    // Already joined in this process (an invite opened Daylight before the service started):
    // reconnecting the same seat would make the room replace, and end, the live connection.
    if (seat != null) return true
    val kept = seats.load() ?: return false
    seat = kept
    _state.value = JamState(kept.code, kept.you, JamLink.RECONNECTING)
    connect()
    return true
  }

  /** Sends [op]; returns its id, or null when not connected (nothing is queued behind your back). */
  fun send(op: JamOp): String? {
    val ws = socket ?: return null
    if (_state.value?.link != JamLink.LIVE) return null
    val id = "o${opIds.incrementAndGet()}"
    return id.takeIf { ws.send(op.encode(id)) }
  }

  /** Host lines from the room (either phone's, this one's included), as they arrive. */
  private val saysMutable = kotlinx.coroutines.flow.MutableSharedFlow<JamFrame.Say>(extraBufferCapacity = 8)
  val says: kotlinx.coroutines.flow.SharedFlow<JamFrame.Say> = saysMutable

  /** Passes a Daylight FM host line to everyone in the Jam; false when not connected. */
  fun say(from: String, to: String, url: String, talk: String, text: String, host: String?): Boolean {
    val ws = socket ?: return false
    if (_state.value?.link != JamLink.LIVE) return false
    return ws.send(
      JSONObject().put("t", "say").put("from", from).put("to", to).put("url", url).put("talk", talk).put("text", text).put("host", host).toString()
    )
  }

  suspend fun leave() {
    val kept = seat ?: return
    stop()
    runCatching { request("DELETE", "/v1/jams/${kept.code}/people/me", null, kept.secret) }
    _state.update { it?.copy(link = JamLink.ENDED, endedBecause = "left") }
  }

  private suspend fun enter(body: JSONObject): JamState {
    stop()
    val kept = JamSeat(body.getString("code"), body.getString("you"), body.getString("secret"))
    seat = kept
    seats.save(kept)
    val fresh = JamState(kept.code, kept.you)
    _state.value = fresh
    connect()
    return fresh
  }

  private fun stop() {
    live?.cancel()
    live = null
    socket?.close(1000, null)
    socket = null
    seat = null
    seats.save(null)
    clock.reset()
  }

  private fun connect() {
    live?.cancel()
    live =
      scope.launch {
        var backoff = 1_000L
        while (isActive) {
          val kept = seat ?: return@launch
          val closed = CompletableDeferred<Unit>()
          socket = http.newWebSocket(
            Request.Builder().url("${server.replace(Regex("^http"), "ws")}/v1/jams/${kept.code}/live")
              .header("Authorization", "Bearer ${kept.secret}").build(),
            Listener(closed, onLive = { backoff = 1_000L }),
          )
          val pinger = launch { ping() }
          closed.await()
          pinger.cancel()
          socket = null
          if (_state.value?.link == JamLink.ENDED) {
            seats.save(null)
            return@launch
          }
          _state.update { it?.copy(link = JamLink.RECONNECTING) }
          delay(backoff)
          backoff = (backoff * 2).coerceAtMost(15_000)
        }
      }
  }

  /** A quick burst so the clock is good from the start, then one every 20 s to keep it honest. */
  private suspend fun ping() {
    repeat(5) {
      delay(if (it == 0) 300 else 250)
      socket?.send(JSONObject().put("t", "ping").put("c", localNow()).toString())
    }
    while (true) {
      delay(20_000)
      socket?.send(JSONObject().put("t", "ping").put("c", localNow()).toString())
    }
  }

  private inner class Listener(
    private val closed: CompletableDeferred<Unit>,
    private val onLive: () -> Unit,
  ) : WebSocketListener() {
    override fun onMessage(webSocket: WebSocket, text: String) {
      val frame = JamFrame.parse(text)
      when (frame) {
        is JamFrame.Pong -> frame.sentAt?.let { clock.sample(it, localNow(), frame.now) }
        is JamFrame.Welcome -> {
          clock.roughly(frame.now, localNow())
          onLive()
        }
        is JamFrame.Say -> saysMutable.tryEmit(frame)
        else -> Unit
      }
      _state.update { it?.apply(frame) }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
      webSocket.close(1000, null)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
      closed.complete(Unit)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      // The room no longer knows this seat (ended, or we were replaced): that's final.
      if (response?.code == 401 || response?.code == 404)
        _state.update { it?.copy(link = JamLink.ENDED, endedBecause = if (response.code == 404) "ended" else "replaced") }
      closed.complete(Unit)
    }
  }

  private suspend fun post(path: String, body: JSONObject, secret: String?): JSONObject =
    request("POST", path, body, secret)

  private suspend fun request(method: String, path: String, body: JSONObject?, secret: String?): JSONObject =
    withContext(Dispatchers.IO) {
      val request = Request.Builder().url(server + path).apply {
        secret?.let { header("Authorization", "Bearer $it") }
        method(method, body?.toString()?.toRequestBody(JSON))
      }.build()
      http.newCall(request).execute().use { r ->
        val text = r.body?.string().orEmpty()
        val o = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        if (!r.isSuccessful) throw JamRefused(r.code, o.optString("why", "http_${r.code}"), o.optString("message", "Jam is unavailable."))
        o
      }
    }

  private fun JamIdentity.json() = JSONObject().put("name", name.take(60)).put("device", device).putOpt("avatar", avatar)

  companion object {
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val defaultHttp by lazy {
      // Timeouts cover HTTPS calls; OkHttp lifts them from a WebSocket once it's open.
      OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    /** What people type: any case, spaces or dashes. */
    fun normalize(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
  }
}

/** The Jam code in an invite link, or null if it isn't one. */
fun jamCode(link: android.net.Uri?): String? {
  if (link == null) return null
  val raw =
    when {
      link.scheme == "daylight" && link.host == "jam" -> link.pathSegments.firstOrNull()
      link.scheme == "https" && link.host == JAM_SERVER.removePrefix("https://") && link.pathSegments.firstOrNull() == "j" ->
        link.pathSegments.getOrNull(1)
      else -> null
    } ?: return null
  return JamClient.normalize(raw).takeIf { it.length == 6 }
}
