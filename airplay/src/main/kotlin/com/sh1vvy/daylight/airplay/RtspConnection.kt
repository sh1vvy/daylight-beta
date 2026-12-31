// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.airplay

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

internal class RtspResponse(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
  fun plist(): Map<String, Any?> =
    if (body.isEmpty()) emptyMap() else BinaryPlist.decode(body) as? Map<String, Any?> ?: emptyMap()

  override fun toString() = "$code ${headers["content-type"].orEmpty()} ${body.size}B"
}

internal class AirPlayException(message: String, val code: Int = 0) : IOException(message)

/**
 * The control connection to a receiver (port 7000). HTTP-style pairing requests and RTSP share
 * it; once pair-verify has run, everything on it is sealed with [HapFraming].
 */
internal class RtspConnection(host: String, port: Int, timeoutMs: Int = 5_000) : AutoCloseable {
  private val socket = Socket().apply {
    tcpNoDelay = true
    connect(InetSocketAddress(host, port), timeoutMs)
    // Long enough for a receiver that asks its owner to allow the phone first.
    soTimeout = 30_000
  }
  private val output = socket.getOutputStream()
  private val input = socket.getInputStream().buffered()
  private var framing: HapFraming? = null
  private var plain = ByteArray(0)
  private var cseq = 0

  val localAddress: String = socket.localAddress.hostAddress
  val remoteAddress: String = socket.inetAddress.hostAddress
  val sessionId: Long = SecureRandom().nextInt().toLong() and 0xFFFFFFFFL
  private val dacpId = "%016X".format(SecureRandom().nextLong())
  private val activeRemote = (SecureRandom().nextInt().toLong() and 0xFFFFFFFFL).toString()
  // IPv6 hosts go in brackets, without the interface scope.
  val uri get() = "rtsp://${localAddress.substringBefore('%').let { if (':' in it) "[$it]" else it }}/$sessionId"

  fun encrypt(outKey: ByteArray, inKey: ByteArray) {
    framing = HapFraming(outKey, inKey)
  }

  @Synchronized
  fun request(
    method: String,
    path: String = uri,
    body: ByteArray? = null,
    contentType: String? = null,
    headers: Map<String, String> = emptyMap(),
    protocol: String = "RTSP/1.0",
    userAgent: String = "AirPlay/550.10",
  ): RtspResponse {
    val text = StringBuilder("$method $path $protocol\r\n")
    val all =
      linkedMapOf(
        "CSeq" to (cseq++).toString(),
        "DACP-ID" to dacpId,
        "Active-Remote" to activeRemote,
        "Client-Instance" to dacpId,
        "User-Agent" to userAgent,
      )
    all += headers
    if (contentType != null) all["Content-Type"] = contentType
    all["Content-Length"] = (body?.size ?: 0).toString()
    all.forEach { (k, v) -> text.append(k).append(": ").append(v).append("\r\n") }
    text.append("\r\n")
    val bytes = text.toString().toByteArray() + (body ?: ByteArray(0))
    output.write(framing?.seal(bytes) ?: bytes)
    output.flush()
    return readResponse()
  }

  fun plist(method: String, body: Map<String, Any?>, path: String = uri): RtspResponse =
    request(method, path, BinaryPlist.encode(body), "application/x-apple-binary-plist")

  /** A pairing step: TLV8 in, TLV8 out, over HTTP/1.1. */
  fun pairing(path: String, tlv: ByteArray, transient: Boolean): Map<Int, ByteArray> {
    val response =
      request(
        "POST", path, tlv, "application/octet-stream",
        mapOf("Connection" to "keep-alive", "X-Apple-HKP" to if (transient) "4" else "3"),
        protocol = "HTTP/1.1",
        userAgent = "AirPlay/320.20",
      )
    if (response.code != 200) throw AirPlayException("$path answered ${response.code}", response.code)
    val result = Tlv8.decode(response.body)
    result[Tlv8.ERROR]?.let { throw AirPlayException("$path refused (error ${it[0]})", 470) }
    return result
  }

  private fun readResponse(): RtspResponse {
    val head = readHead()
    val lines = head.split("\r\n")
    val code = lines.first().split(" ").getOrNull(1)?.toIntOrNull() ?: throw AirPlayException("bad response: ${lines.first()}")
    val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    val length = headers["content-length"]?.toIntOrNull() ?: 0
    return RtspResponse(code, headers, take(length))
  }

  private fun readHead(): String {
    val out = ByteArrayOutputStream()
    var matched = 0
    val end = byteArrayOf(13, 10, 13, 10)
    while (matched < 4) {
      val b = take(1)[0]
      out.write(b.toInt())
      matched = if (b == end[matched]) matched + 1 else if (b == end[0]) 1 else 0
      if (out.size() > 16_384) throw AirPlayException("header too long")
    }
    return String(out.toByteArray(), Charsets.UTF_8)
  }

  /** [size] plain bytes, opening frames as needed. */
  private fun take(size: Int): ByteArray {
    val f = framing ?: return input.readFully(size)
    while (plain.size < size) plain += f.readFrame(input)
    val result = plain.copyOfRange(0, size)
    plain = plain.copyOfRange(size, plain.size)
    return result
  }

  override fun close() {
    runCatching { socket.close() }
  }
}

/**
 * The receiver's event connection. It sends us RTSP-style requests (state updates) and only
 * needs a 200 back; it's sealed like the control connection with its own keys.
 */
internal class EventChannel(
  host: String,
  port: Int,
  outKey: ByteArray,
  inKey: ByteArray,
  log: (String) -> Unit,
  /** A plist the receiver posted to /command (remote-control presses among them). */
  onCommand: (Map<*, *>) -> Unit = {},
) : AutoCloseable {
  private val socket = Socket()
  private val framing = HapFraming(outKey, inKey)
  private val thread: Thread

  init {
    var attempts = 0
    while (true) {
      try {
        socket.connect(InetSocketAddress(host, port), 3_000)
        break
      } catch (e: IOException) {
        if (++attempts >= 5) throw e
        Thread.sleep(300)
      }
    }
    thread =
      Thread({
        val input: InputStream = socket.getInputStream()
        val output = socket.getOutputStream()
        var pending = ByteArray(0)
        try {
          while (!socket.isClosed) {
            pending += framing.readFrame(input)
            while (true) {
              val end = pending.indexOfHeadEnd()
              if (end < 0) break
              val head = String(pending, 0, end, Charsets.UTF_8)
              val length = Regex("(?im)^content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
              val total = end + 4 + length
              if (pending.size < total) break
              val body = pending.copyOfRange(end + 4, total)
              pending = pending.copyOfRange(total, pending.size)
              if (head.startsWith("POST /command") && body.isNotEmpty()) {
                runCatching { BinaryPlist.decode(body) as? Map<*, *> }.getOrNull()?.let { command ->
                  runCatching { onCommand(command) }
                }
              }
              val cseq = Regex("(?im)^cseq:\\s*(\\S+)").find(head)?.groupValues?.get(1)
              log("event: ${head.lineSequence().first()}")
              val reply = "RTSP/1.0 200 OK\r\nContent-Length: 0\r\nAudio-Latency: 0\r\n" + (cseq?.let { "CSeq: $it\r\n" } ?: "") + "\r\n"
              output.write(framing.seal(reply.toByteArray()))
              output.flush()
            }
          }
        } catch (_: IOException) {}
      }, "airplay-events").apply { isDaemon = true; start() }
  }

  override fun close() {
    runCatching { socket.close() }
  }
}

private fun ByteArray.indexOfHeadEnd(): Int {
  for (i in 0..size - 4) if (this[i] == 13.toByte() && this[i + 1] == 10.toByte() && this[i + 2] == 13.toByte() && this[i + 3] == 10.toByte()) return i
  return -1
}
