// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A Last.fm error: its API code (e.g. 14 = token not authorized yet, 29 = rate limit) and message. */
class LastFmException(val code: Int, message: String) : Exception("Last.fm $code: $message")

data class LastFmSession(val name: String, val key: String) {
  override fun toString() = "LastFmSession($name, [redacted])"
}

data class LastFmUser(val name: String, val playcount: Long, val registered: Long?, val image: String?)

/** One scrobble. [at] is epoch millis; [loved] only when asked with extended data. */
data class LastFmScrobble(
  val artist: String,
  val title: String,
  val album: String?,
  val at: Long,
  val mbid: String?,
  val image: String?,
  val loved: Boolean = false,
)

data class LastFmRecentPage(val page: Int, val totalPages: Int, val total: Long, val scrobbles: List<LastFmScrobble>)

data class LastFmTop(val name: String, val artist: String?, val playcount: Long)

/** What to send for a scrobble or now playing. [at] is epoch millis when the song started. */
data class LastFmPlay(val artist: String, val title: String, val album: String?, val at: Long, val durationMs: Long)

/**
 * Last.fm's API: sign-in (desktop auth: a token the user approves in the browser, then a session
 * key that doesn't expire), reading a user's history, and scrobbling. Reads are GETs with the API
 * key; anything with a session key is signed and POSTed.
 */
class LastFm(
  private val apiKey: String,
  /**
   * Signs a request's parameters (api_sig). Daylight's secret never ships in the app: its server
   * signs ([Gate]); null when it can't.
   */
  private val sign: suspend (Map<String, String>) -> String?,
) {
  val configured: Boolean
    get() = apiKey.isNotBlank()

  // Last.fm asks clients to stay well under 5 calls a second.
  private val pace = Mutex()
  private var lastCall = 0L

  suspend fun token(): String = call("auth.getToken", emptyMap(), signed = true).getString("token")

  /**
   * Where the user approves Daylight. With a token in the link Last.fm stays on its own page after
   * approval (it ignores `cb`), so the app watches for the approval instead (LastFmAccount).
   */
  fun authUrl(token: String) = "https://www.last.fm/api/auth/?api_key=${encode(apiKey)}&token=${encode(token)}"

  suspend fun session(token: String): LastFmSession =
    call("auth.getSession", mapOf("token" to token), signed = true).getJSONObject("session").let {
      LastFmSession(it.getString("name"), it.getString("key"))
    }

  suspend fun user(name: String): LastFmUser = LastFmParse.user(call("user.getInfo", mapOf("user" to name)))

  /** One page of history, newest first; [from]/[to] are epoch millis. The playing-now row is left out. */
  suspend fun recent(session: LastFmSession, page: Int, from: Long? = null, to: Long? = null): LastFmRecentPage =
    LastFmParse.recent(
      call(
        "user.getRecentTracks",
        buildMap {
          put("user", session.name)
          put("limit", "200")
          put("page", page.toString())
          put("extended", "1")
          from?.let { put("from", (it / 1000).toString()) }
          to?.let { put("to", (it / 1000).toString()) }
        },
        session = session,
      )
    )

  suspend fun loved(session: LastFmSession, page: Int): LastFmRecentPage =
    LastFmParse.loved(call("user.getLovedTracks", mapOf("user" to session.name, "limit" to "200", "page" to page.toString())))

  /** period: overall, 7day, 1month, 3month, 6month or 12month. */
  suspend fun topArtists(session: LastFmSession, period: String, limit: Int = 50): List<LastFmTop> =
    LastFmParse.top(call("user.getTopArtists", mapOf("user" to session.name, "period" to period, "limit" to limit.toString())), "topartists", "artist")

  suspend fun topTracks(session: LastFmSession, period: String, limit: Int = 50): List<LastFmTop> =
    LastFmParse.top(call("user.getTopTracks", mapOf("user" to session.name, "period" to period, "limit" to limit.toString())), "toptracks", "track")

  /**
   * A song's background as Last.fm's wiki tells it (its own wiki, else its album's), as plain text
   * without Last.fm's "Read more" link; null when there's none. Shared under CC BY-SA by Last.fm.
   */
  suspend fun story(artist: String, title: String): String? {
    fun clean(raw: String?) =
      raw?.replace(Regex("<a [^>]*>Read more on Last\\.fm</a>\\.?"), "")?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.length >= 40 }
    val track = call("track.getInfo", mapOf("artist" to artist, "track" to title, "autocorrect" to "1")).optJSONObject("track") ?: return null
    clean(track.optJSONObject("wiki")?.optString("summary"))?.let { return it }
    val album = track.optJSONObject("album")?.optString("title")?.takeIf(String::isNotBlank) ?: return null
    return clean(call("album.getInfo", mapOf("artist" to artist, "album" to album, "autocorrect" to "1")).optJSONObject("album")?.optJSONObject("wiki")?.optString("summary"))
      ?.let { "From the album $album: $it" }
  }

  suspend fun nowPlaying(session: LastFmSession, play: LastFmPlay) {
    call(
      "track.updateNowPlaying",
      buildMap {
        put("artist", play.artist)
        put("track", play.title)
        play.album?.let { put("album", it) }
        if (play.durationMs > 0) put("duration", (play.durationMs / 1000).toString())
      },
      session = session,
    )
  }

  /**
   * Up to 50 plays in one call. Returns, for each play in order, Last.fm's ignored code: 0 taken,
   * 1 artist or 2 track filtered, 3 too far in the past, 4 too far in the future, 5 over the daily
   * limit. An ignored play still comes back "ok", so these are the only way to know.
   */
  suspend fun scrobble(session: LastFmSession, plays: List<LastFmPlay>): List<Int> {
    require(plays.size in 1..50)
    val params = buildMap {
      plays.forEachIndexed { i, play ->
        put("artist[$i]", play.artist)
        put("track[$i]", play.title)
        put("timestamp[$i]", (play.at / 1000).toString())
        play.album?.let { put("album[$i]", it) }
        if (play.durationMs > 0) put("duration[$i]", (play.durationMs / 1000).toString())
      }
    }
    return LastFmParse.scrobbled(call("track.scrobble", params, session = session), plays.size)
  }

  private suspend fun call(method: String, params: Map<String, String>, signed: Boolean = false, session: LastFmSession? = null): JSONObject {
    check(configured) { "Last.fm isn't set up in this build" }
    val all = buildMap {
      putAll(params)
      put("method", method)
      put("api_key", apiKey)
      session?.let { put("sk", it.key) }
    }
    val post = signed || session != null
    val signature = if (post) sign(all) ?: throw LastFmException(-1, "Last.fm couldn't be signed in from here") else null
    val body =
      (if (signature != null) all + ("api_sig" to signature) else all)
        .plus("format" to "json")
        .entries
        .joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
    return withContext(Dispatchers.IO) {
      // Retries after a rate limit, a temporary failure (codes 11, 16, 29) or a server error
      // (HTTP 5xx, which comes back as a negative code).
      var attempt = 0
      while (true) {
        pace.withLock {
          val wait = lastCall + 250 - System.currentTimeMillis()
          if (wait > 0) delay(wait)
          lastCall = System.currentTimeMillis()
        }
        val connection =
          (URL(if (post) ROOT else "$ROOT?$body").openConnection() as HttpURLConnection).apply {
            requestMethod = if (post) "POST" else "GET"
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", USER_AGENT)
            if (post) {
              doOutput = true
              setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
          }
        try {
          if (post) connection.outputStream.use { it.write(body.toByteArray()) }
          val code = connection.responseCode
          val text = (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
          val json = runCatching { JSONObject(text) }.getOrElse { throw LastFmException(-code, "HTTP $code") }
          val error = LastFmParse.error(json)
          if (error == null) return@withContext json
          if (attempt++ < 2 && (error.code in setOf(11, 16, 29) || error.code <= -500)) delay(if (error.code == 29) 5_000 else 1_500L * attempt) else throw error
        } finally {
          connection.disconnect()
        }
      }
      @Suppress("UNREACHABLE_CODE") error("unreachable")
    }
  }

  private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

  companion object {
    private const val ROOT = "https://ws.audioscrobbler.com/2.0/"
    private const val USER_AGENT = "Daylight/${com.sh1vvy.daylight.next.BuildConfig.VERSION_NAME} (Android; com.sh1vvy.daylight.next)"
  }
}

/** The parts with no network, kept apart so they can be tested. */
internal object LastFmParse {
  /** api_sig: every parameter but format and callback, sorted by name, name+value, then the secret, md5. */
  fun sign(params: Map<String, String>, secret: String): String {
    val text = params.filterKeys { it != "format" && it != "callback" }.toSortedMap().entries.joinToString("") { (k, v) -> k + v } + secret
    return MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
  }

  /**
   * Each scrobble's ignored code from a track.scrobble answer, [count] of them in the order sent.
   * Without per-scrobble rows, the totals: all taken when nothing was ignored, else all unknown (-1).
   */
  fun scrobbled(json: JSONObject, count: Int): List<Int> {
    val root = json.optJSONObject("scrobbles") ?: return List(count) { -1 }
    val rows = items(root, "scrobble")
    if (rows.size == count)
      return rows.map { row ->
        val ignored = row.opt("ignoredMessage")
        (if (ignored is JSONObject) ignored.optString("code") else null)?.toIntOrNull() ?: 0
      }
    val attr = root.optJSONObject("@attr")
    return List(count) { if (attr != null && attr.optInt("ignored", -1) == 0) 0 else -1 }
  }

  fun error(json: JSONObject): LastFmException? =
    if (json.has("error")) LastFmException(json.optInt("error"), json.optString("message")) else null

  fun user(json: JSONObject): LastFmUser {
    val u = json.getJSONObject("user")
    return LastFmUser(
      u.getString("name"),
      u.optString("playcount").toLongOrNull() ?: 0,
      u.optJSONObject("registered")?.let { it.optString("unixtime").ifBlank { it.optString("#text") } }?.toLongOrNull()?.times(1000),
      image(u.optJSONArray("image")),
    )
  }

  fun recent(json: JSONObject): LastFmRecentPage {
    val root = json.getJSONObject("recenttracks")
    val rows = items(root, "track").mapNotNull(::scrobble)
    return page(root.optJSONObject("@attr"), rows)
  }

  fun loved(json: JSONObject): LastFmRecentPage {
    val root = json.getJSONObject("lovedtracks")
    val rows = items(root, "track").mapNotNull { scrobble(it)?.copy(loved = true) }
    return page(root.optJSONObject("@attr"), rows)
  }

  fun top(json: JSONObject, root: String, item: String): List<LastFmTop> =
    items(json.getJSONObject(root), item).map {
      LastFmTop(it.getString("name"), it.optJSONObject("artist")?.let(::name), it.optString("playcount").toLongOrNull() ?: 0)
    }

  private fun page(attr: JSONObject?, rows: List<LastFmScrobble>) =
    LastFmRecentPage(
      attr?.optString("page")?.toIntOrNull() ?: 1,
      attr?.optString("totalPages")?.toIntOrNull() ?: 1,
      attr?.optString("total")?.toLongOrNull() ?: rows.size.toLong(),
      rows,
    )

  // The row playing now has no date: it's not a scrobble yet.
  private fun scrobble(t: JSONObject): LastFmScrobble? {
    val at = t.optJSONObject("date")?.optString("uts")?.toLongOrNull() ?: return null
    val artist = t.optJSONObject("artist")?.let(::name).orEmpty()
    val title = t.optString("name")
    if (artist.isBlank() || title.isBlank()) return null
    return LastFmScrobble(
      artist,
      title,
      t.optJSONObject("album")?.let(::name)?.takeIf(String::isNotBlank),
      at * 1000,
      t.optString("mbid").takeIf(String::isNotBlank),
      image(t.optJSONArray("image")),
      t.optString("loved") == "1",
    )
  }

  // Plain responses put the name in "#text", extended ones in "name".
  private fun name(o: JSONObject) = o.optString("name").ifBlank { o.optString("#text") }

  // Largest image; Last.fm's blank grey star counts as none.
  private fun image(images: JSONArray?): String? =
    (images?.length()?.let { n -> (n - 1 downTo 0).mapNotNull { images.optJSONObject(it)?.optString("#text") } }.orEmpty())
      .firstOrNull { it.isNotBlank() && BLANK_STAR !in it }

  private const val BLANK_STAR = "2a96cbd8b46e442fc41c2b86b821562f"

  /** Where Last.fm keeps covers; only the file name after it is stored. */
  const val IMAGE_ROOT = "https://lastfm-img.freetls.fastly.net/i/u/300x300/"

  /** A cover URL as stored: its file name when it's on Last.fm's host, else the whole URL. */
  fun imageKey(url: String): String = url.removePrefix(IMAGE_ROOT)

  /** Back to a URL, at [size] (e.g. "300x300", "500x500", "174s"). */
  fun imageUrl(key: String, size: String = "300x300"): String =
    if ("://" in key) key else IMAGE_ROOT.replace("300x300", size) + key

  // A single item comes back as an object, not an array.
  private fun items(root: JSONObject, name: String): List<JSONObject> =
    when (val v = root.opt(name)) {
      is JSONArray -> (0 until v.length()).mapNotNull(v::optJSONObject)
      is JSONObject -> listOf(v)
      else -> emptyList()
    }
}
