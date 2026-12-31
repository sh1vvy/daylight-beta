// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.addons

import com.sh1vvy.daylight.addons.AddonFailure.Kind
import com.sh1vvy.daylight.core.LosslessMatch
import com.sh1vvy.daylight.core.LosslessQuality
import com.sh1vvy.daylight.core.LosslessQuery
import com.sh1vvy.daylight.core.LosslessSource
import com.sh1vvy.daylight.core.LosslessStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

/** An add-on as its manifest describes it, and where it answers. */
data class AddonManifest(
  val id: String,
  val name: String,
  val version: String,
  val description: String,
  /** Where `match`/`search` and `stream` are reached, ending in "/". */
  val base: String,
  val protocol: Protocol = Protocol.DAYLIGHT,
) {
  enum class Protocol {
    /** Daylight's own `POST {base}match` and `POST {base}stream`. */
    DAYLIGHT,
    /** Resource add-ons (`"resources": ["search", "stream"]`): `GET {base}search?q=…` and `GET {base}stream/{id}`. */
    RESOURCE,
  }
}

/**
 * An add-on that runs on a server the listener chose: Daylight asks its questions there and checks
 * the answers against [AddonJson]'s contract.
 *
 * Supports both Daylight add-ons (`"daylight": 1`, `POST match` / `POST stream`) and resource
 * add-ons (`"resources": ["search", "stream"]`, `GET search?q=…` / `GET stream/{id}?quality=…`).
 *
 * Only https, or plain http to the phone itself for trying one out. Redirects aren't followed: a
 * server answers for itself.
 */
class HttpAddon(private val manifest: AddonManifest, client: OkHttpClient) : LosslessSource {
  override val id: String = manifest.id
  val protocol: AddonManifest.Protocol = manifest.protocol
  private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).callTimeout(8, TimeUnit.SECONDS).build()

  override suspend fun match(query: LosslessQuery): LosslessMatch? =
    matches(query).firstOrNull()

  /** Accepted matches for [query], best first. */
  suspend fun matches(query: LosslessQuery): List<LosslessMatch> =
    when (manifest.protocol) {
      AddonManifest.Protocol.DAYLIGHT -> listOfNotNull(AddonJson.match(post("match", AddonJson.query(query), MATCH_MS)))
      AddonManifest.Protocol.RESOURCE -> {
        val text = listOfNotNull(query.title.trim().takeIf(String::isNotEmpty), query.artists.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)).joinToString(" ")
        val url = manifest.base.toHttpUrl().newBuilder().addPathSegment("search").addQueryParameter("q", text).build()
        AddonJson.searchMatches(get(url, MATCH_MS), query)
      }
    }

  override suspend fun stream(matchId: String, quality: LosslessQuality): LosslessStream? =
    when (manifest.protocol) {
      AddonManifest.Protocol.DAYLIGHT -> AddonJson.stream(post("stream", AddonJson.streamRequest(matchId, quality), STREAM_MS))
      AddonManifest.Protocol.RESOURCE -> {
        val tier = if (quality == LosslessQuality.CD) "LOSSLESS" else "HI_RES"
        val url = manifest.base.toHttpUrl().newBuilder().addPathSegment("stream").addPathSegment(matchId).addQueryParameter("quality", tier).build()
        AddonJson.stream(get(url, STREAM_MS))
      }
    }

  private suspend fun get(url: HttpUrl, timeoutMs: Long): String =
    request(Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build(), timeoutMs)

  private suspend fun post(path: String, body: String, timeoutMs: Long): String =
    request(Request.Builder().url(manifest.base + path).header("User-Agent", USER_AGENT).post(body.toRequestBody(JSON)).build(), timeoutMs)

  private suspend fun request(request: Request, timeoutMs: Long): String =
    try {
      withTimeout(timeoutMs) {
        runInterruptible(Dispatchers.IO) {
          http.newCall(request).execute().use { response ->
            if (response.code == 404 || response.code == 204) return@use "null"
            if (!response.isSuccessful) throw AddonFailure(Kind.SCRIPT, "The add-on answered HTTP ${response.code}")
            response.body?.let { limited(it.byteStream()) } ?: "null"
          }
        }
      }
    } catch (timeout: TimeoutCancellationException) {
      throw AddonFailure(Kind.TIMEOUT, "The add-on took longer than $timeoutMs ms", timeout)
    } catch (error: IOException) {
      throw AddonFailure(Kind.SCRIPT, error.message ?: "The add-on couldn't be reached", error)
    }

  companion object {
    private val JSON = "application/json; charset=utf-8".toMediaType()
    const val USER_AGENT = "Daylight-Addons/1"
    const val MATCH_MS = 5_000L
    const val STREAM_MS = 5_000L
    private const val MAX_BYTES = 256 * 1024

    private fun limited(input: java.io.InputStream): String {
      val bytes = input.readNBytesCompat(MAX_BYTES + 1)
      if (bytes.size > MAX_BYTES) throw AddonFailure(Kind.CONTRACT, "The add-on's answer is too large")
      return String(bytes, Charsets.UTF_8)
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
      val out = java.io.ByteArrayOutputStream()
      val buffer = ByteArray(8 * 1024)
      while (out.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
      }
      return out.toByteArray()
    }

    /**
     * Where an add-on lives, from what the listener pasted: its root or its manifest.json. Null
     * when it isn't https (or http to the phone itself), or carries a login, query or fragment.
     */
    fun base(pasted: String): HttpUrl? {
      val url = pasted.trim().toHttpUrlOrNull() ?: return null
      if (url.scheme != "https" && !AddonJson.isLoopback(url.toString())) return null
      if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
      val path = url.encodedPath.removeSuffix("manifest.json").trimEnd('/') + "/"
      return url.newBuilder().encodedPath(path).build()
    }

    /** Reads the add-on's manifest at [pasted], or fails with what's wrong, in words. */
    suspend fun install(pasted: String, client: OkHttpClient): AddonManifest {
      val base = base(pasted) ?: throw AddonFailure(Kind.CONTRACT, "Add-ons are reached over https")
      val http = client.newBuilder().followRedirects(false).followSslRedirects(false).callTimeout(8, TimeUnit.SECONDS).build()
      val text =
        runInterruptible(Dispatchers.IO) {
          try {
            http.newCall(Request.Builder().url(base.resolve("manifest.json")!!).header("User-Agent", USER_AGENT).build()).execute().use {
              if (!it.isSuccessful) throw AddonFailure(Kind.CONTRACT, "No add-on answered there (HTTP ${it.code})")
              it.body?.let { body -> limited(body.byteStream()) } ?: ""
            }
          } catch (error: IOException) {
            throw AddonFailure(Kind.SCRIPT, "That address couldn't be reached", error)
          }
        }
      val o =
        try {
          JSONObject(text)
        } catch (error: JSONException) {
          throw AddonFailure(Kind.CONTRACT, "That isn't a Daylight add-on", error)
        }
      val resources =
        o.optJSONArray("resources")
          ?.let { list ->
            (0 until list.length()).mapNotNull { i ->
              when (val r = list.opt(i)) {
                is String -> r.trim().lowercase()
                is JSONObject -> (r.opt("name") as? String)?.trim()?.lowercase()
                else -> null
              }
            }.toSet()
          }
          .orEmpty()
      val protocol =
        when {
          o.optInt("daylight") == 1 -> AddonManifest.Protocol.DAYLIGHT
          "search" in resources && "stream" in resources -> AddonManifest.Protocol.RESOURCE
          else -> throw AddonFailure(Kind.CONTRACT, "That isn't a Daylight add-on")
        }
      fun text(key: String) = (o.opt(key) as? String)?.trim()?.takeIf(String::isNotEmpty)
      return AddonManifest(
        id = text("id")?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,64}")) } ?: throw AddonFailure(Kind.CONTRACT, "The add-on needs an id"),
        name = text("name")?.take(60) ?: throw AddonFailure(Kind.CONTRACT, "The add-on needs a name"),
        version = text("version")?.take(20).orEmpty(),
        description = text("description")?.take(200).orEmpty(),
        base = base.toString(),
        protocol = protocol,
      )
    }
  }
}
