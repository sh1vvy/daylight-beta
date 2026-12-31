// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Where the session pulls audio from: 16-bit stereo PCM at 44.1 kHz, big-endian, as many bytes
 * as are ready (up to [length]) without blocking. Returning fewer means "not yet"; the session
 * fills the gap with silence so the receiver's clock keeps running.
 */
fun interface PcmSource {
  fun read(into: ByteArray, offset: Int, length: Int): Int
}

/** Who we tell the receiver we are. */
data class SenderInfo(
  val name: String,
  val model: String,
  val osName: String = "Android",
  val osVersion: String = "",
  val deviceId: String = "02:00:00:00:00:00",
)

/** What's playing, as the receiver's Now Playing screen shows it. */
data class NowPlaying(
  val id: String,
  val title: String,
  val artist: String,
  val album: String,
  val durationMs: Long,
  /** Heard position at [measuredAtMs] (wall clock). */
  val positionMs: Long,
  val measuredAtMs: Long,
  val playing: Boolean,
  val artwork: ByteArray? = null,
  val artworkType: String = "image/jpeg",
  val artworkWidth: Int = 0,
  val artworkHeight: Int = 0,
)

/** A control pressed on the receiver (an Apple TV's remote, a HomePod's top). */
sealed interface RemoteCommand {
  data object Play : RemoteCommand
  data object Pause : RemoteCommand
  data object TogglePlayPause : RemoteCommand
  data object Next : RemoteCommand
  data object Previous : RemoteCommand
}

/** Thrown when the receiver wants a PIN pairing first (it doesn't take guests, or forgot us). */
class AirPlayNeedsPin(message: String) : Exception(message)

/**
 * One realtime audio session with an AirPlay 2 receiver: pair-verify (stored credentials) or
 * transient pairing, SETUP of the timing, event and audio channels, then RTP packets of raw PCM,
 * sealed with ChaCha20-Poly1305 and paced against the wall clock, with a sync packet every second
 * and retransmits on request.
 *
 * [play] starts (or restarts after [pause]) the stream; [pause] drops what the receiver has
 * buffered, so pausing and seeking take effect at once rather than after the latency.
 */
class AirPlaySession private constructor(
  private val connection: RtspConnection,
  private val secret: SessionSecret,
  private val source: PcmSource,
  private val log: (String) -> Unit,
) : AutoCloseable {
  private val timing = DatagramSocket(InetSocketAddress(InetAddress.getByName(connection.localAddress), 0))
  private val control = DatagramSocket(InetSocketAddress(InetAddress.getByName(connection.localAddress), 0))
  private val audio = DatagramSocket()
  private var events: EventChannel? = null
  private val streamKey = HapCrypto.randomBytes(32)
  private var audioNonce = 0L
  private lateinit var remote: InetAddress
  private var dataPort = 0
  private var controlPort = 0
  private val scheduler = Executors.newSingleThreadScheduledExecutor { Thread(it, "airplay-feedback").apply { isDaemon = true } }
  @Volatile private var closed = false

  // Stream position. rtpTime is the RTP timestamp of the next packet; anchorNtp/anchorFrames tie
  // it to the wall clock from the moment [play] last started.
  private var sequence = HapCrypto.random.nextInt(0x10000)
  private var rtpTime = LATENCY.toLong()
  private var anchorNanos = 0L
  private var anchorNtp = 0L
  private var framesSinceAnchor = 0L
  private var firstPacket = true
  private val backlog = arrayOfNulls<ByteArray>(BACKLOG)

  // What has really played: frames read from [source] (not silence), less those sent within the
  // last latency's worth of packets, which the receiver is still holding.
  private val window = IntArray((LATENCY + FRAMES - 1) / FRAMES)
  private var windowAt = 0
  private var windowFrames = 0L
  private var consumedFrames = 0L

  /** Frames from [source] the receiver has played so far (rewound by [pause]). */
  val playedFrames: Long get() = synchronized(lock) { consumedFrames - windowFrames }

  /** Frames from [source] sent and still waiting to play on the receiver. */
  val unplayedFrames: Long get() = synchronized(lock) { windowFrames }

  /** Called once if the receiver stops answering or hangs up. */
  @Volatile var onLost: (() -> Unit)? = null

  /** Called (on the event thread) when someone presses a control on the receiver's side. */
  @Volatile var onRemote: ((RemoteCommand) -> Unit)? = null

  private fun remoteCommand(command: Map<*, *>) {
    if (command["type"] != "sendMediaRemoteCommand") return
    val number = (command["modernMediaRemoteCommand"] as? String)?.toIntOrNull() ?: (command["modernMediaRemoteCommand"] as? Long)?.toInt() ?: return
    // "Modern" command numbers count from zero, unlike Media Remote's own enum (Play = 1).
    val remote =
      when (number) {
        0 -> RemoteCommand.Play
        1 -> RemoteCommand.Pause
        2 -> RemoteCommand.TogglePlayPause
        3 -> RemoteCommand.Pause
        4 -> RemoteCommand.Next
        5 -> RemoteCommand.Previous
        else -> {
          log("remote command $number not handled: $command")
          return
        }
      }
    onRemote?.invoke(remote)
  }
  private var missedFeedback = 0

  private fun lost(reason: String) {
    if (closed) return
    log("lost: $reason")
    onLost?.also { onLost = null }?.invoke()
  }
  private var sender: Thread? = null
  private val lock = Object()

  /** Wall-clock seconds the receiver plays behind what's sent. */
  val latencySeconds get() = LATENCY / RATE.toDouble()

  private fun setup(sender: SenderInfo) {
    val (outKey, inKey) = secret.keys("Control-Salt", "Control-Write-Encryption-Key", "Control-Read-Encryption-Key")
    connection.encrypt(outKey, inKey)
    remote = InetAddress.getByName(connection.remoteAddress)
    startTimingServer()

    val base =
      connection.plist(
        "SETUP",
        mapOf(
          "deviceID" to sender.deviceId,
          "sessionUUID" to UUID.randomUUID().toString().uppercase(),
          "timingPort" to timing.localPort,
          "timingProtocol" to "NTP",
          "isMultiSelectAirPlay" to true,
          "groupContainsGroupLeader" to false,
          "macAddress" to sender.deviceId,
          "model" to sender.model,
          "name" to sender.name,
          "osName" to sender.osName,
          "osVersion" to sender.osVersion,
          "senderSupportsRelay" to false,
          "sourceVersion" to "690.7.1",
          "statsCollectionEnabled" to false,
        ),
      )
    if (base.code != 200) throw AirPlayException("SETUP answered ${base.code}", base.code)
    val eventPort = (base.plist()["eventPort"] as? Long)?.toInt() ?: 0
    if (eventPort > 0) {
      val (eventOut, eventIn) = secret.keys("Events-Salt", "Events-Read-Encryption-Key", "Events-Write-Encryption-Key")
      events = EventChannel(connection.remoteAddress, eventPort, eventOut, eventIn, log, ::remoteCommand)
    }

    val stream =
      connection.plist(
        "SETUP",
        mapOf(
          "streams" to
            listOf(
              mapOf(
                "audioFormat" to 0x800, // PCM, 44.1 kHz, 16-bit, stereo
                "audioMode" to "default",
                "controlPort" to control.localPort,
                "ct" to 1, // raw PCM
                "isMedia" to true,
                "latencyMax" to 88200,
                "latencyMin" to 11025,
                "shk" to streamKey,
                "spf" to FRAMES,
                "sr" to RATE,
                "type" to 0x60, // realtime audio
                "supportsDynamicStreamID" to false,
                "streamConnectionID" to connection.sessionId,
              )
            )
        ),
      )
    if (stream.code != 200) throw AirPlayException("stream SETUP answered ${stream.code}", stream.code)
    val described = (stream.plist()["streams"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: throw AirPlayException("no stream in SETUP reply")
    dataPort = (described["dataPort"] as Long).toInt()
    controlPort = (described["controlPort"] as Long).toInt()
    log("ports: data $dataPort, control $controlPort, events $eventPort")
    startControlListener()

    connection.request("RECORD").also { if (it.code != 200) throw AirPlayException("RECORD answered ${it.code}", it.code) }
    connection.request("FLUSH", headers = mapOf("Range" to "npt=0-", "RTP-Info" to "seq=$sequence;rtptime=$rtpTime"))
    // The receiver's play, pause, skip and scrub controls only work for commands we say we take.
    command(
      mapOf(
        "type" to "updateMRSupportedCommands",
        "params" to
          mapOf(
            "mrSupportedCommandsFromSender" to
              // Play, pause, toggle, stop, next, previous (0-based, as the receiver sends them back).
              (0..6).map { BinaryPlist.encode(mapOf("kCommandInfoCommandKey" to it, "kCommandInfoEnabledKey" to true)) }
          ),
      )
    )
    scheduler.scheduleWithFixedDelay(
      {
        val ok = runCatching { connection.request("POST", "/feedback").code == 200 }.getOrDefault(false)
        missedFeedback = if (ok) 0 else missedFeedback + 1
        if (missedFeedback >= 2) lost("no feedback")
      },
      2, 2, TimeUnit.SECONDS,
    )
  }

  /**
   * Tells the receiver what's playing, for its Now Playing screen. AirPlay 2 receivers that
   * advertise feature bit 50 (Apple TVs, HomePods) take this as Media Remote's now-playing info in
   * a plist posted to /command, and ignore the DMAP metadata older receivers read.
   */
  fun publish(state: NowPlaying) {
    if (closed) return
    val info =
      buildMap<String, Any> {
        put("kMRMediaRemoteNowPlayingInfoTitle", state.title)
        put("kMRMediaRemoteNowPlayingInfoArtist", state.artist)
        put("kMRMediaRemoteNowPlayingInfoAlbum", state.album)
        put("kMRMediaRemoteNowPlayingInfoDuration", state.durationMs / 1000.0)
        put("kMRMediaRemoteNowPlayingInfoElapsedTime", state.positionMs / 1000.0)
        put("kMRMediaRemoteNowPlayingInfoPlaybackRate", if (state.playing) 1.0 else 0.0)
        put("kMRMediaRemoteNowPlayingInfoTimestamp", PlistDate.ofEpochMillis(state.measuredAtMs))
        put("kMRMediaRemoteNowPlayingInfoUniqueIdentifier", (state.id.hashCode().toLong() and 0x7FFFFFFFL))
        state.artwork?.let {
          put("kMRMediaRemoteNowPlayingInfoArtworkData", it)
          put("kMRMediaRemoteNowPlayingInfoArtworkMIMEType", state.artworkType)
          if (state.artworkWidth > 0) put("kMRMediaRemoteNowPlayingInfoArtworkDataWidth", state.artworkWidth)
          if (state.artworkHeight > 0) put("kMRMediaRemoteNowPlayingInfoArtworkDataHeight", state.artworkHeight)
        }
      }
    command(mapOf("type" to "updateMRNowPlayingInfo", "params" to mapOf("type" to "npi-text", "mergePolicy" to "replace", "params" to info)))
    command(mapOf("type" to "updateMRPlaybackState", "params" to mapOf("mrPlaybackState" to if (state.playing) 1 else 2)))
  }

  private fun command(body: Map<String, Any?>) {
    runCatching {
      val answer = connection.plist("POST", body, path = "/command")
      log("/command ${body["type"]} answered $answer")
    }.onFailure { log("/command failed: ${it.message}") }
  }

  /** Starts sending (from silence-filled realtime) at the current position of [source]. */
  fun play() {
    synchronized(lock) {
      if (closed || sender != null) return
      anchorNanos = System.nanoTime()
      anchorNtp = ntpNow()
      framesSinceAnchor = 0
      firstPacket = true
      sender = Thread(::stream, "airplay-audio").apply { priority = Thread.MAX_PRIORITY; isDaemon = true; start() }
    }
  }

  /**
   * Stops sending and has the receiver drop what it buffered. Returns how many frames from the
   * source were sent but never played, so the caller can hand them over again on [play].
   */
  fun pause(): Long {
    val thread = synchronized(lock) { sender.also { sender = null } } ?: return 0
    thread.interrupt()
    thread.join(500)
    flush()
    return synchronized(lock) {
      val unplayed = windowFrames
      consumedFrames -= unplayed
      windowFrames = 0
      window.fill(0)
      unplayed
    }
  }

  private fun flush() {
    synchronized(lock) {
      // The next stream starts a latency's worth later in RTP time, so nothing old can collide.
      rtpTime += LATENCY
    }
    runCatching { connection.request("FLUSH", headers = mapOf("RTP-Info" to "seq=$sequence;rtptime=$rtpTime")) }
  }

  /** 0 (silent) to 1 (full), sent as AirPlay's -30…0 dB, or -144 for mute. */
  fun setVolume(level: Float) {
    val db = if (level <= 0.001f) -144.0 else -30.0 + 30.0 * level.coerceIn(0f, 1f)
    runCatching { connection.request("SET_PARAMETER", body = "volume: %.6f\r\n".format(java.util.Locale.US, db).toByteArray(), contentType = "text/parameters") }
  }

  /**
   * Title, artist and album for the receiver's Now Playing screen, as a DMAP item the way iTunes
   * sent them (receivers look for the kind and ids as well as the words).
   */
  fun setNowPlaying(title: String, artist: String, album: String, durationMs: Long) {
    fun tag(name: String, value: ByteArray) = name.toByteArray() + ByteArray(4).also { putInt(it, 0, value.size.toLong()) } + value
    fun byte(value: Int) = byteArrayOf(value.toByte())
    fun int(value: Long) = ByteArray(4).also { putInt(it, 0, value) }
    fun long(value: Long) = int(value ushr 32) + int(value and 0xFFFFFFFFL)
    val id = (title + artist + album).hashCode().toLong() and 0x7FFFFFFFL
    val items =
      tag("mikd", byte(2)) +
        tag("asdk", byte(0)) +
        tag("miid", int(id)) +
        tag("minm", title.toByteArray()) +
        tag("mper", long(id)) +
        tag("asal", album.toByteArray()) +
        tag("asaa", artist.toByteArray()) +
        tag("asar", artist.toByteArray()) +
        tag("astm", int(durationMs.coerceAtLeast(0))) +
        tag("aeMK", int(1))
    parameter(tag("mlit", items), "application/x-dmap-tagged")
  }

  /** Cover art (JPEG or PNG bytes) for the Now Playing screen. */
  fun setArtwork(image: ByteArray, mimeType: String) = parameter(image, mimeType)

  /** Where the receiver's progress bar stands: [positionMs] heard now, of [durationMs]. */
  fun setProgress(positionMs: Long, durationMs: Long) {
    val heard = synchronized(lock) { rtpTime } - LATENCY
    val start = heard - positionMs * RATE / 1000
    val end = start + durationMs * RATE / 1000
    fun rtp(value: Long) = value and 0xFFFFFFFFL
    parameter("progress: ${rtp(start)}/${rtp(heard)}/${rtp(end)}\r\n".toByteArray(), "text/parameters")
  }

  private fun parameter(body: ByteArray, contentType: String) {
    if (closed) return
    val time = synchronized(lock) { rtpTime } - LATENCY
    runCatching {
      val answer = connection.request("SET_PARAMETER", body = body, contentType = contentType, headers = mapOf("RTP-Info" to "rtptime=${time and 0xFFFFFFFFL}"))
      if (answer.code != 200) log("$contentType answered ${answer.code}")
    }.onFailure { log("$contentType failed: ${it.message}") }
  }

  private fun stream() {
    val pcm = ByteArray(FRAMES * 4)
    var lastSync = -RATE.toLong()
    try {
      while (!Thread.currentThread().isInterrupted && !closed) {
        val due = ((System.nanoTime() - anchorNanos) * RATE / 1_000_000_000L)
        // Behind: catch up a few packets at a time; ahead: sleep until the next is due.
        if (framesSinceAnchor > due) {
          val waitNanos = ((framesSinceAnchor - due) * 1_000_000_000L / RATE)
          Thread.sleep(waitNanos / 1_000_000, (waitNanos % 1_000_000).toInt())
          continue
        }
        if (due - framesSinceAnchor > RATE) {
          // Fell more than a second behind (the phone slept): skip ahead rather than rush.
          val skip = (due - framesSinceAnchor) / FRAMES * FRAMES
          framesSinceAnchor += skip
          synchronized(lock) { rtpTime += skip }
        }
        if (framesSinceAnchor - lastSync >= RATE || firstPacket) {
          sendSync()
          lastSync = framesSinceAnchor
        }
        var filled = 0
        while (filled < pcm.size) {
          val n = source.read(pcm, filled, pcm.size - filled)
          if (n <= 0) break
          filled += n
        }
        if (filled < pcm.size) pcm.fill(0, filled, pcm.size)
        synchronized(lock) {
          val real = filled / 4
          windowFrames += real - window[windowAt]
          window[windowAt] = real
          windowAt = (windowAt + 1) % window.size
          consumedFrames += real
        }
        sendAudio(pcm)
      }
    } catch (_: InterruptedException) {
    } catch (e: java.io.IOException) {
      lost("audio: ${e.message}")
    }
  }

  private fun sendAudio(pcm: ByteArray) {
    val header = ByteArray(12)
    val seq: Int
    val time: Long
    synchronized(lock) {
      seq = sequence
      time = rtpTime
      sequence = (sequence + 1) and 0xFFFF
      rtpTime += FRAMES
      framesSinceAnchor += FRAMES
    }
    header[0] = 0x80.toByte()
    header[1] = (if (firstPacket) 0xE0 else 0x60).toByte()
    firstPacket = false
    putShort(header, 2, seq)
    putInt(header, 4, time)
    putInt(header, 8, connection.sessionId)
    val nonce = HapCrypto.nonce(audioNonce++)
    val sealed = HapCrypto.seal(streamKey, nonce, pcm, header.copyOfRange(4, 12))
    val packet = header + sealed + nonce.copyOfRange(4, 12)
    backlog[seq % BACKLOG] = packet
    audio.send(DatagramPacket(packet, packet.size, remote, dataPort))
  }

  /** Ties RTP time to our NTP clock: [rtpTime] - latency is playing at "now". */
  private fun sendSync() {
    val now = anchorNtp + ((framesSinceAnchor / RATE) shl 32) + (((framesSinceAnchor % RATE) shl 32) / RATE)
    val packet = ByteArray(20)
    packet[0] = (if (firstPacket) 0x90 else 0x80).toByte()
    packet[1] = 0xD4.toByte()
    putShort(packet, 2, 7)
    val time = synchronized(lock) { rtpTime }
    putInt(packet, 4, time - LATENCY)
    putInt(packet, 8, now ushr 32)
    putInt(packet, 12, now and 0xFFFFFFFFL)
    putInt(packet, 16, time)
    control.send(DatagramPacket(packet, packet.size, remote, controlPort))
  }

  private fun startControlListener() =
    Thread({
      val buffer = ByteArray(64)
      try {
        while (!closed) {
          val packet = DatagramPacket(buffer, buffer.size)
          control.receive(packet)
          if (packet.length >= 8 && (buffer[1].toInt() and 0x7F) == 0x55) {
            val first = short(buffer, 4)
            val count = short(buffer, 6)
            for (i in 0 until minOf(count, BACKLOG)) {
              val seq = (first + i) and 0xFFFF
              val original = backlog[seq % BACKLOG] ?: continue
              if (short(original, 2) != seq) continue
              val resend = byteArrayOf(0x80.toByte(), 0xD6.toByte(), original[2], original[3]) + original
              control.send(DatagramPacket(resend, resend.size, packet.address, packet.port))
            }
          }
        }
      } catch (_: SocketException) {}
    }, "airplay-control").apply { isDaemon = true; start() }

  private fun startTimingServer() =
    Thread({
      val buffer = ByteArray(64)
      try {
        while (!closed) {
          val request = DatagramPacket(buffer, buffer.size)
          timing.receive(request)
          if (request.length < 32) continue
          val now = ntpNow()
          val reply = ByteArray(32)
          reply[0] = buffer[0]
          reply[1] = (0x53 or 0x80).toByte()
          putShort(reply, 2, 7)
          // Reference = their send time; received = sent = now.
          System.arraycopy(buffer, 24, reply, 8, 8)
          putInt(reply, 16, now ushr 32)
          putInt(reply, 20, now and 0xFFFFFFFFL)
          putInt(reply, 24, now ushr 32)
          putInt(reply, 28, now and 0xFFFFFFFFL)
          timing.send(DatagramPacket(reply, reply.size, request.address, request.port))
        }
      } catch (_: SocketException) {}
    }, "airplay-timing").apply { isDaemon = true; start() }

  override fun close() {
    if (closed) return
    synchronized(lock) { sender?.interrupt(); sender = null }
    closed = true
    scheduler.shutdownNow()
    runCatching { connection.request("TEARDOWN") }
    events?.close()
    connection.close()
    timing.close()
    control.close()
    audio.close()
  }

  companion object {
    const val RATE = 44_100
    const val FRAMES = 352
    /** 1.5 s of room on the receiver for jitter and retransmits. */
    const val LATENCY = 66_150
    private const val BACKLOG = 512

    /**
     * Connects and sets up a session. With [credentials] it pair-verifies; without, it tries a
     * transient pairing and throws [AirPlayNeedsPin] if the receiver wants a PIN.
     */
    fun open(host: String, port: Int, credentials: AirPlayCredentials?, sender: SenderInfo, source: PcmSource, log: (String) -> Unit = {}): AirPlaySession {
      val connection = RtspConnection(host, port)
      try {
        val secret =
          if (credentials != null) {
            try {
              Pairing.verify(connection, credentials)
            } catch (e: AirPlayException) {
              if (e.code == 470) throw AirPlayNeedsPin("the receiver no longer knows this phone")
              throw e
            }
          } else {
            try {
              Pairing.transient(connection)
            } catch (e: AirPlayException) {
              if (e.code == 470 || e.code == 403) throw AirPlayNeedsPin("the receiver asks for a PIN")
              throw e
            }
          }
        return AirPlaySession(connection, secret, source, log).also { it.setup(sender) }
      } catch (e: Throwable) {
        connection.close()
        throw e
      }
    }

    /** Asks the receiver to show a PIN. Pass the result and the PIN to [finishPairing]. */
    fun startPairing(host: String, port: Int): PendingPairing {
      val connection = RtspConnection(host, port)
      return try {
        PendingPairing(connection, Pairing.startPin(connection))
      } catch (e: Throwable) {
        connection.close()
        throw e
      }
    }

    fun finishPairing(pending: PendingPairing, pin: String, name: String): AirPlayCredentials =
      pending.connection.use { Pairing.finishPin(it, pending.start, pin, name) }
  }

  class PendingPairing internal constructor(internal val connection: RtspConnection, internal val start: Pairing.SrpStart) : AutoCloseable {
    override fun close() = connection.close()
  }
}

/** NTP time (seconds since 1900 in the high 32 bits, fraction in the low) from the wall clock. */
internal fun ntpNow(): Long {
  val nanos = System.nanoTime() + epochOffsetNanos
  val seconds = nanos / 1_000_000_000L + 0x83AA7E80L
  val fraction = ((nanos % 1_000_000_000L) shl 32) / 1_000_000_000L
  return (seconds shl 32) or fraction
}

/** Wall-clock time read once and then advanced by the monotonic clock, so it never steps. */
private val epochOffsetNanos = System.currentTimeMillis() * 1_000_000L - System.nanoTime()

private fun putShort(into: ByteArray, at: Int, value: Int) {
  into[at] = (value shr 8).toByte()
  into[at + 1] = value.toByte()
}

private fun putInt(into: ByteArray, at: Int, value: Long) {
  for (i in 0 until 4) into[at + i] = (value shr (8 * (3 - i))).toByte()
}

private fun short(from: ByteArray, at: Int) = ((from[at].toInt() and 0xFF) shl 8) or (from[at + 1].toInt() and 0xFF)
