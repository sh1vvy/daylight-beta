// Copyright (C) 2026 sh1vvy. Original Daylight web-catalog adapter.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.*
import com.sh1vvy.daylight.core.*
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Credentials are supplied per request, so account switching cannot reuse another account's
 * headers.
 */
class YouTubeCatalog internal constructor(private val client: OkHttpClient) : AccountCatalog {
  constructor() : this(
    OkHttpClient.Builder()
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(25, TimeUnit.SECONDS)
      .callTimeout(35, TimeUnit.SECONDS)
      .build()
  )

  private val lane = Semaphore(6)
  private val accountApi by lazy {
    YouTubeAccountApi(client) { ids -> canonicalMusicMappings(ids, null) }
  }
  @Volatile private var version = "1.20261013.15.00"
  @Volatile private var visitor: String? = null
  @Volatile private var playerPath: String? = null
  private val versionLock = Mutex()
  private var versionUntil = 0L

  override fun updateClientVersion(value: String?) {
    if (value != null && Regex("[0-9.]{10,30}").matches(value)) {
      version = value
      versionUntil = System.currentTimeMillis() + 6 * 60 * 60_000
    }
  }

  private suspend fun refreshVersion(force: Boolean = false) =
    versionLock.withLock {
      if (!force && System.currentTimeMillis() < versionUntil) return@withLock
      try {
        val html = runInterruptible(Dispatchers.IO) { text("$ORIGIN/?hl=en&gl=US", 2_097_152) }
        val metadata = publicClientMetadata(html)
        playerPath = playerPath(html) ?: playerPath
        updateClientVersion(metadata.first)
        visitor = metadata.second ?: visitor
        if (metadata.first == null) versionUntil = System.currentTimeMillis() + 60_000
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: IOException) {
        versionUntil = System.currentTimeMillis() + 60_000
      }
    }

  private fun text(url: String, limit: Int): String =
    client
      .newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
      .execute()
      .use { response ->
        if (!response.isSuccessful) throw IOException("YouTube HTTP ${response.code}")
        response.body
          ?.charStream()
          ?.use { reader ->
            val output = StringBuilder()
            val chunk = CharArray(8192)
            while (true) {
              val count = reader.read(chunk)
              if (count < 0) break
              if (output.length + count > limit) throw IOException("YouTube answer was too large")
              output.append(chunk, 0, count)
            }
            output.toString()
          }
          .orEmpty()
      }

  /** The player script the music site runs now, e.g. `/s/player/096efeec/player_es6.vflset/en_GB/base.js`. */
  internal suspend fun playerScript(): String? {
    // A version handed in from sign-in skips the page, and with it the player's path.
    refreshVersion(force = playerPath == null)
    return playerPath
  }

  internal suspend fun playerSource(path: String): String =
    runInterruptible(Dispatchers.IO) { text("$ORIGIN$path", 8_388_608) }

  private suspend fun request(
    endpoint: String,
    fields: Map<String, Any?>,
    auth: CatalogAuth?,
    priority: Boolean = false,
  ): JsonObject {
    suspend fun execute(): JsonObject {
      refreshVersion()
      return runInterruptible(Dispatchers.IO) {
        val context =
          CatalogJson.obj(
            "client" to
              CatalogJson.obj(
                "clientName" to "WEB_REMIX",
                "clientVersion" to version,
                "hl" to "en",
                "gl" to "US",
              ),
            "user" to
              CatalogJson.obj().apply {
                (auth as? CatalogAuth.Cookie)?.channel?.let { put("onBehalfOfUser", it) }
              },
          )
        val body =
          CatalogJson.obj(*fields.toList().toTypedArray()).apply { put("context", context) }
        val builder =
          Request.Builder()
            .url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Origin", ORIGIN)
            .header("X-Origin", ORIGIN)
            .header("Referer", "$ORIGIN/")
            .header("User-Agent", USER_AGENT)
            .header("X-Youtube-Client-Name", "67")
            .header("X-Youtube-Client-Version", version)
        visitor?.let { builder.header("X-Goog-Visitor-Id", it) }
        applyAuthorization(builder, auth, System.currentTimeMillis() / 1000)
        builder.post(
          JsonWriter.string(body).toRequestBody("application/json; charset=utf-8".toMediaType())
        )
        client.newCall(builder.build()).execute().use { response ->
          if (response.code in listOf(401, 403) && auth != null) throw AccountExpired()
          if (response.code == 403) throw CatalogRefused()
          if (!response.isSuccessful) throw IOException("YouTube catalog HTTP ${response.code}")
          val data =
            CatalogJson.parse(
              response.body?.string() ?: throw IOException("Empty catalog response")
            )
          if (data.has("error")) throw IOException("YouTube could not complete this request")
          if (
            auth != null &&
              data
                .getObject("responseContext")
                ?.getObject("mainAppWebResponseContext")
                ?.getBoolean("loggedOut") == true
          )
            throw AccountExpired()
          data
        }
      }
    }
    return if (priority) execute() else lane.withPermit { execute() }
  }

  /**
   * The signed-in web player's answer for [videoId]. A Premium account is offered Premium audio
   * formats here; [signatureTimestamp] is the player script's, so ciphered URLs can be unscrambled.
   */
  internal suspend fun player(videoId: String, signatureTimestamp: Int?, auth: CatalogAuth.Cookie): JsonObject =
    request(
      "player",
      buildMap {
        put("videoId", videoId)
        if (signatureTimestamp != null)
          put("playbackContext", CatalogJson.obj("contentPlaybackContext" to CatalogJson.obj("signatureTimestamp" to signatureTimestamp)))
        put("racyCheckOk", true)
        put("contentCheckOk", true)
      },
      auth,
      priority = signatureTimestamp != null,
    )

  /**
   * Tells YouTube the account played the song behind [playbackUrl] (see [playbackUrl] in the companion), the same
   * call the Music website makes as a song starts: it's what puts the song in the account's history.
   */
  internal suspend fun reportPlayback(playbackUrl: String, auth: CatalogAuth.Cookie) {
    refreshVersion()
    runInterruptible(Dispatchers.IO) {
      val url =
        playbackUrl.toHttpUrl().newBuilder()
          .setQueryParameter("ver", "2")
          .setQueryParameter("c", "WEB_REMIX")
          .setQueryParameter("cver", version)
          .setQueryParameter("cpn", playbackNonce())
          .build()
      val builder =
        Request.Builder().url(url)
          .header("Origin", ORIGIN)
          .header("Referer", "$ORIGIN/")
          .header("User-Agent", USER_AGENT)
      applyAuthorization(builder, auth, System.currentTimeMillis() / 1000)
      // The ping carries no request body to name the profile in, so a brand profile is named the
      // way the website names it, or the listen lands in the Google account's own history.
      auth.channel?.let { builder.header("X-Goog-PageId", it) }
      client.newCall(builder.get().build()).execute().use { response ->
        if (response.code in listOf(401, 403)) throw AccountExpired()
        if (!response.isSuccessful) throw IOException("YouTube playback report HTTP ${response.code}")
      }
    }
  }

  /**
   * YouTube refuses some signed-out searches as automated, so searches the listener types carry
   * their web session ([auth]). Matching done in the background passes null and stays out of the
   * account's history. An expired session gets one signed-out try; the library asks to renew it.
   */
  private suspend fun searchRequest(fields: Map<String, Any?>, auth: CatalogAuth?): JsonObject {
    if (auth is CatalogAuth.Cookie)
      try {
        return request("search", fields, auth)
      } catch (_: AccountExpired) {}
    return try {
      request("search", fields, null)
    } catch (_: CatalogRefused) {
      throw SearchNeedsAccount()
    }
  }

  /** Search is the Music Songs catalog, never the general YouTube video index. */
  internal suspend fun searchMusic(query: String, auth: CatalogAuth? = null): SearchResponse {
    val data =
      searchRequest(
        mapOf("query" to query.take(200), "params" to "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"),
        auth,
      )
    val corrected =
      (CatalogJson.nodes(data, "showingResultsForRenderer") +
          CatalogJson.nodes(data, "didYouMeanRenderer"))
        .firstNotNullOfOrNull { renderer ->
          CatalogJson.text(renderer.getObject("correctedQuery")).takeIf(String::isNotBlank)
        }
    return SearchResponse(CatalogJson.tracks(data).filter(Track::isCatalogAudio), corrected)
  }

  override suspend fun searchSongs(query: String): List<Track> = searchMusic(query).tracks

  override suspend fun firstTrack(id: String, auth: CatalogAuth?): Track? {
    require(id.startsWith("VL") || id.startsWith("MPRE"))
    val data = request("browse", mapOf("browseId" to id), auth.takeUnless { it is CatalogAuth.OAuthBearer }, priority = true)
    val tracks = CatalogJson.playlistTracks(data)
    // Prefer a song's square cover; a video's frame only if the list has no songs.
    return tracks.firstOrNull(Track::isCatalogAudio) ?: tracks.firstOrNull()
  }

  override suspend fun search(query: String, kind: SearchKind, auth: CatalogAuth?): CatalogSearch {
    val params =
      when (kind) {
        SearchKind.ALL -> null
        SearchKind.SONGS -> "EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D"
        SearchKind.VIDEOS -> "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"
        SearchKind.ALBUMS -> "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"
        SearchKind.ARTISTS -> "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"
        SearchKind.PLAYLISTS -> "EgWKAQIoAWoKEAkQChAFEAMQBA%3D%3D"
      }
    val data =
      searchRequest(buildMap { put("query", query.take(200)); if (params != null) put("params", params) }, auth)
    return CatalogJson.search(data, kind)
  }

  override suspend fun searchVideos(query: String): List<Track> =
    CatalogJson.tracks(
        request(
          "search",
          mapOf("query" to query.take(200), "params" to "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"),
          null,
        )
      )
      .filter(Track::isMusicVideo)

  /** Exact-ID validation also provides canonical Music titles, album art and artist credits. */
  suspend fun catalogTrack(track: Track, auth: CatalogAuth? = null): Track? =
    if (track.provider != "youtube") null
    else canonicalMusicIds(listOf(track.sourceId), auth).firstOrNull()

  /**
   * The song behind a shared id: its catalogue audio when YouTube Music pairs one with it, the
   * music video itself otherwise (albums and playlists already play both).
   */
  suspend fun sharedTrack(id: String, auth: CatalogAuth? = null): Track? {
    if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
    val data = request("music/get_queue", mapOf("videoIds" to listOf(id)), auth.takeUnless { it is CatalogAuth.OAuthBearer })
    return CatalogJson.audioMappings(data)[id] ?: CatalogJson.musicMappings(data)[id]
  }

  internal suspend fun canonicalMusicIds(ids: List<String>, auth: CatalogAuth?): List<Track> {
    val mapped = canonicalMusicMappings(ids, auth)
    return ids.mapNotNull(mapped::get).distinctBy(Track::key)
  }

  internal suspend fun canonicalMusicMappings(
    ids: List<String>,
    auth: CatalogAuth?,
    priority: Boolean = false,
  ): Map<String, Track> {
    val result = linkedMapOf<String, Track>()
    for (batch in ids.filter { it.matches(Regex("[A-Za-z0-9_-]{11}")) }.distinct().chunked(50)) {
      val data =
        request(
          "music/get_queue",
          mapOf("videoIds" to batch),
          auth.takeUnless { it is CatalogAuth.OAuthBearer },
          priority = priority,
        )
      if (data["queueDatas"] !is JsonArray)
        throw IOException("Music catalog metadata was unavailable")
      val mapped = CatalogJson.audioMappings(data)
      batch.forEach { id -> mapped[id]?.let { result[id] = it } }
    }
    return result
  }

  private suspend fun playlistMusic(data: JsonObject, auth: CatalogAuth?, priority: Boolean = false): List<Track> {
    val music = playlistMusicById(data, auth, priority = priority)
    return CatalogJson.itemIds(data).mapNotNull(music::get)
  }

  /** Each row's music by the video id in the playlist: its official audio, else the video itself. */
  private suspend fun playlistMusicById(data: JsonObject, auth: CatalogAuth?, priority: Boolean = false): Map<String, Track> {
    val known = CatalogJson.audioMappings(data)
    val needed = CatalogJson.unverifiedMusicIds(data).filterNot(known::containsKey)
    val verified = canonicalMusicMappings(needed, auth, priority = priority)
    // A video with no official audio counterpart stays in the list as itself (the canary's model).
    val videos = CatalogJson.musicVideos(data)
    return CatalogJson.itemIds(data).distinct().mapNotNull { id -> (known[id] ?: verified[id] ?: videos[id])?.let { id to it } }.toMap()
  }

  override suspend fun verify(auth: CatalogAuth): AccountProfile {
    if (auth is CatalogAuth.OAuthBearer) return accountApi.profile(auth)
    val fallback =
      when (auth) {
        is CatalogAuth.Cookie -> {
          val secret =
            cookieValue(auth.value, "SAPISID")
              ?: cookieValue(auth.value, "__Secure-3PAPISID")
              ?: throw AccountExpired()
          digest("SHA-256", "$secret:${auth.authUser}:${auth.channel.orEmpty()}")
        }
        is CatalogAuth.OAuthBearer -> auth.subject
      }
    return CatalogJson.profile(request("account/account_menu", emptyMap(), auth), fallback)
  }

  override suspend fun home(auth: CatalogAuth?, discover: Boolean): HomeFeed = coroutineScope {
    val session = auth.takeUnless { it is CatalogAuth.OAuthBearer }
    val primary = async { feed(if (discover) "FEmusic_explore" else "FEmusic_home", session) }
    if (!discover) return@coroutineScope primary.await()
    val categories = async {
      try {
        CatalogJson.categories(
          request("browse", mapOf("browseId" to "FEmusic_moods_and_genres"), session)
        )
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        HomeFeed()
      }
    }
    val charts = async {
      try {
        val data = charts(region, session)
        // Read shelf by shelf so "Video charts" and podcast charts drop out by their heading.
        val cards = CatalogJson.home(data).sections.flatMap { it.cards }.distinctBy { it.id }.take(12)
        if (cards.isEmpty()) emptyList() else listOf(HomeSection("charts", "Charts", cards))
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        emptyList()
      }
    }
    HomeFeed(
      (categories.await().sections + primary.await().sections + charts.await()).distinctBy { it.id }
    )
  }

  @Volatile private var region: String? = null

  override fun setRegion(region: String?) {
    this.region = region?.takeIf { it in MUSIC_REGIONS }
  }

  /** Charts are the one browse page that honours an explicit country rather than the network's. */
  private suspend fun charts(country: String?, auth: CatalogAuth?): JsonObject =
    request(
      "browse",
      buildMap {
        put("browseId", "FEmusic_charts")
        if (country != null) put("formData", CatalogJson.obj("selectedValues" to JsonArray().apply { add(country) }))
      },
      auth,
    )

  override suspend fun weeklyCharts(region: String?, auth: CatalogAuth?): WeeklyCharts = coroutineScope {
    val country = region?.takeIf { it in MUSIC_REGIONS || it == GLOBAL_CHARTS } ?: this@YouTubeCatalog.region
    val page = charts(country, auth.takeUnless { it is CatalogAuth.OAuthBearer })
    val lists = CatalogJson.chartPlaylists(page)
    // The weekly chart is "Top 100 Music Videos <country>"; what's rising is "Trending 20 <country>".
    // Their videos are matched to the official audio where one exists, as playlists are.
    val weekly = lists.firstOrNull { it.title.startsWith("Top 100 Music Videos", true) }
    val trending = lists.firstOrNull { it.title.startsWith("Trending", true) }
    fun songs(tracks: List<Track>) = tracks.filter(Track::isPlayableMusic).distinctBy(Track::key).take(20)
    val top = weekly?.browseId?.let { id -> async { runCatching { songs(collectionPage(id, null, auth).tracks) }.getOrDefault(emptyList()) } }
    val rising = trending?.browseId?.let { id -> async { runCatching { songs(collectionPage(id, null, auth).tracks) }.getOrDefault(emptyList()) } }
    WeeklyCharts(top?.await().orEmpty(), rising?.await().orEmpty(), CatalogJson.cards(page).filter { it.kind == "artist" }.take(20))
  }

  override suspend fun categories(auth: CatalogAuth?): List<CatalogCard> =
    CatalogJson.categories(request("browse", mapOf("browseId" to "FEmusic_moods_and_genres"), auth.takeUnless { it is CatalogAuth.OAuthBearer }))
      .sections
      .flatMap { it.cards }

  override suspend fun regionArtists(region: String): List<CatalogCard> {
    require(region in MUSIC_REGIONS)
    return CatalogJson.cards(charts(region, null)).filter { it.kind == "artist" }.take(40)
  }

  override suspend fun homePage(auth: CatalogAuth?, continuation: String?): HomePage {
    val session = auth.takeUnless { it is CatalogAuth.OAuthBearer }
    val response =
      request(
        "browse",
        if (continuation == null) mapOf("browseId" to "FEmusic_home")
        else mapOf("continuation" to continuation),
        session,
      )
    // Later pages restart shelf numbering; keep their ids distinct from page one's.
    val page = continuation?.let { "p${it.hashCode().toUInt().toString(36)}:" }.orEmpty()
    return HomePage(
      CatalogJson.home(response).sections.map { it.copy(id = page + it.id) },
      CatalogJson.continuation(response),
    )
  }

  /** Listening history needs the Music web session; the limited Data API grant has none. */
  override suspend fun history(auth: CatalogAuth): List<Track> {
    if (auth is CatalogAuth.OAuthBearer) return emptyList()
    return CatalogJson.tracks(request("browse", mapOf("browseId" to "FEmusic_history"), auth))
  }

  override suspend fun historyPage(auth: CatalogAuth, continuation: String?): HistoryPage {
    if (auth is CatalogAuth.OAuthBearer) return HistoryPage(emptyList(), null)
    val response =
      request("browse", if (continuation == null) mapOf("browseId" to "FEmusic_history") else mapOf("continuation" to continuation), auth)
    return CatalogJson.history(response)
  }

  override suspend fun newReleases(auth: CatalogAuth?): HomeFeed =
    CatalogJson.home(
      request(
        "browse",
        mapOf("browseId" to "FEmusic_new_releases"),
        auth.takeUnless { it is CatalogAuth.OAuthBearer },
      )
    )

  private suspend fun feed(id: String, auth: CatalogAuth?): HomeFeed {
    val sections = mutableListOf<HomeSection>()
    var token: String? = null
    repeat(3) { page ->
      val response =
        request(
          "browse",
          if (page == 0) mapOf("browseId" to id) else mapOf("continuation" to token),
          auth,
        )
      sections += CatalogJson.home(response).sections
      token = CatalogJson.continuation(response)
      if (token == null) return HomeFeed(sections.distinctBy { it.title }.take(12))
    }
    return HomeFeed(sections.distinctBy { it.title }.take(12))
  }

  override suspend fun category(id: String, params: String?, auth: CatalogAuth?): HomeFeed {
    require(id.startsWith("FEmusic_"))
    val data =
      request(
        "browse",
        mapOf("browseId" to id, "params" to params),
        auth.takeUnless { it is CatalogAuth.OAuthBearer },
      )
    val feed = CatalogJson.home(data)
    return if (feed.sections.isNotEmpty()) feed
    else HomeFeed(listOf(HomeSection(id, "Playlists", CatalogJson.cards(data))))
  }

  override suspend fun liked(auth: CatalogAuth): LikedCollection =
    withContext(Dispatchers.Default) {
      if (auth is CatalogAuth.OAuthBearer) return@withContext accountApi.liked(auth)
      val tracks = linkedMapOf<String, Track>()
      val artists = linkedMapOf<String, LibraryArtist>()
      var token: String? = null
      val tokens = hashSetOf<String>()
      repeat(200) { page ->
        val response =
          request(
            "browse",
            if (page == 0) mapOf("browseId" to "VLLM") else mapOf("continuation" to token),
            auth,
          )
        val parsed = CatalogJson.liked(response)
        val music = playlistMusic(response, auth)
        val safeKeys = music.mapTo(hashSetOf(), Track::key)
        // A layout change must never overwrite a cached library with an invented empty list.
        if (
          page == 0 &&
            parsed.tracks.isEmpty() &&
            CatalogJson.nodes(response, "musicPlaylistShelfRenderer").isEmpty() &&
            CatalogJson.nodes(response, "musicShelfRenderer").isEmpty()
        )
          throw IOException("Liked music could not be read")
        music.forEach { tracks[it.key] = it }
        parsed.artists
          .map { it.copy(trackKeys = it.trackKeys.filter(safeKeys::contains)) }
          .filter { it.trackKeys.isNotEmpty() }
          .forEach { person ->
            val old = artists[person.id]
            artists[person.id] =
              person.copy(trackKeys = (old?.trackKeys.orEmpty() + person.trackKeys).distinct())
          }
        token = CatalogJson.continuation(response)
        if (token == null)
          return@withContext LikedCollection(tracks.values.toList(), artists.values.toList())
        if (!tokens.add(token)) throw IOException("YouTube repeated a library page")
      }
      throw IOException("Library sync did not finish; the previous copy is preserved")
    }

  override suspend fun playlists(auth: CatalogAuth): List<CatalogCard> =
    withContext(Dispatchers.Default) {
      if (auth is CatalogAuth.OAuthBearer) return@withContext accountApi.playlists(auth)
      val cards = mutableListOf<CatalogCard>()
      var token: String? = null
      val tokens = hashSetOf<String>()
      repeat(100) { page ->
        val response =
          request(
            "browse",
            // "Recently added" (newest first), not YouTube's default A–Z.
            if (page == 0) mapOf("browseId" to "FEmusic_liked_playlists", "params" to "ggMGKgQIABAB")
            else mapOf("continuation" to token),
            auth,
          )
        cards += CatalogJson.cards(response).filter { it.kind == "playlist" }
        token = CatalogJson.continuation(response)
        if (token == null) return@withContext cards.distinctBy(CatalogCard::id)
        if (!tokens.add(token)) throw IOException("YouTube repeated a playlist page")
      }
      throw IOException("Playlist sync did not finish")
    }

  override suspend fun collection(id: String, auth: CatalogAuth?): List<Track> =
    withContext(Dispatchers.Default) {
      require(id.startsWith("VL") || id.startsWith("MPRE"))
      if (auth is CatalogAuth.OAuthBearer && id.startsWith("VL"))
        return@withContext accountApi.collection(id, auth)
      val rows = mutableListOf<Track>()
      var token: String? = null
      val tokens = hashSetOf<String>()
      repeat(200) { page ->
        val response =
          request(
            "browse",
            if (page == 0) mapOf("browseId" to id) else mapOf("continuation" to token),
            auth.takeUnless { it is CatalogAuth.OAuthBearer },
          )
        rows += playlistMusic(response, auth)
        token = CatalogJson.continuation(response)
        if (token == null) return@withContext rows.toList()
        if (!tokens.add(token)) throw IOException("YouTube repeated a collection page")
      }
      throw IOException("Collection did not finish loading")
    }

  override suspend fun collectionPage(id: String, token: String?, auth: CatalogAuth?): CollectionPage =
    withContext(Dispatchers.Default) {
      require(id.startsWith("VL") || id.startsWith("MPRE"))
      if (auth is CatalogAuth.OAuthBearer && id.startsWith("VL"))
        return@withContext CollectionPage(if (token == null) accountApi.collection(id, auth) else emptyList(), null)
      val response =
        request(
          "browse",
          if (token == null) mapOf("browseId" to id) else mapOf("continuation" to token),
          auth.takeUnless { it is CatalogAuth.OAuthBearer },
        )
      CollectionPage(playlistMusic(response, auth), CatalogJson.continuation(response))
    }

  override suspend fun collectionExtras(id: String, auth: CatalogAuth?): CollectionExtras =
    withContext(Dispatchers.Default) {
      require(id.startsWith("VL") || id.startsWith("MPRE"))
      val extras = CatalogJson.collectionExtras(request("browse", mapOf("browseId" to id), auth.takeUnless { it is CatalogAuth.OAuthBearer }))
      if (auth is CatalogAuth.OAuthBearer && id.startsWith("VL")) extras.copy(editable = accountApi.owns(id.removePrefix("VL"), auth))
      else extras
    }

  override suspend fun editablePlaylist(id: String, auth: CatalogAuth): EditablePlaylist? =
    withContext(Dispatchers.Default) {
      require(id.startsWith("VL"))
      if (auth is CatalogAuth.OAuthBearer) return@withContext accountApi.editablePlaylist(id.removePrefix("VL"), auth)
      val items = mutableListOf<CollectionItem>()
      var title = ""
      var token: String? = null
      val tokens = hashSetOf<String>()
      repeat(200) { page ->
        val response = request("browse", if (page == 0) mapOf("browseId" to id) else mapOf("continuation" to token), auth)
        if (page == 0) {
          if (!CatalogJson.editablePlaylist(response)) return@withContext null
          title = CatalogJson.playlistTitle(response).orEmpty()
        }
        val music = playlistMusicById(response, auth)
        // Rows that aren't music (podcast episodes, removed videos) can't be shown, so they stay
        // where they are on the account: edits address rows by setVideoId, never by index.
        CatalogJson.playlistRows(response).forEach { (videoId, setVideoId) ->
          music[videoId]?.let { items += CollectionItem(it, setVideoId = setVideoId, videoId = videoId) }
        }
        token = CatalogJson.continuation(response)
        if (token == null) return@withContext EditablePlaylist(title, items.toList())
        if (!tokens.add(token)) throw IOException("YouTube repeated a playlist page")
      }
      throw IOException("Playlist did not finish loading")
    }

  override suspend fun editPlaylist(id: String, edits: List<PlaylistEdit>, auth: CatalogAuth) {
    if (edits.isEmpty()) return
    val playlistId = id.removePrefix("VL")
    if (auth is CatalogAuth.OAuthBearer) return accountApi.editPlaylist(playlistId, edits, auth)
    fun set(item: CollectionItem) = item.setVideoId ?: throw IOException("YouTube Music didn't name this row")
    val actions =
      edits.map { edit ->
        when (edit) {
          is PlaylistEdit.Rename -> CatalogJson.obj("action" to "ACTION_SET_PLAYLIST_NAME", "playlistName" to edit.title)
          is PlaylistEdit.Remove ->
            CatalogJson.obj("action" to "ACTION_REMOVE_VIDEO", "setVideoId" to set(edit.item), "removedVideoId" to (edit.item.videoId ?: edit.item.track.sourceId))
          is PlaylistEdit.Move ->
            JsonObject(
              buildMap {
                put("action", "ACTION_MOVE_VIDEO_BEFORE")
                put("setVideoId", set(edit.item))
                edit.successor?.let { put("movedSetVideoIdSuccessor", set(it)) }
              }
            )
        }
      }
    // One request: YouTube applies the actions in order, or none of them.
    val result = request("browse/edit_playlist", mapOf("playlistId" to playlistId, "actions" to JsonArray(actions)), auth)
    if (result.getString("status") != "STATUS_SUCCEEDED") throw IOException("YouTube Music didn't save the playlist")
  }

  override suspend fun playlistSuggestions(id: String, refresh: String?, auth: CatalogAuth): PlaylistSuggestions? =
    withContext(Dispatchers.Default) {
      // YouTube Music suggests only to the playlist's owner, on the Music session; the Data API has none.
      if (auth is CatalogAuth.OAuthBearer) return@withContext null
      val token =
        refresh
          ?: CatalogJson.sectionContinuation(request("browse", mapOf("browseId" to id), auth))
          ?: return@withContext null
      val response = request("browse", mapOf("continuation" to token), auth)
      val shelf = CatalogJson.suggestionShelf(response) ?: return@withContext null
      val tracks = playlistMusic(shelf, auth).distinctBy(Track::key)
      if (tracks.isEmpty()) null else PlaylistSuggestions(tracks, CatalogJson.reloadToken(shelf))
    }

  override suspend fun deletePlaylist(id: String, auth: CatalogAuth) {
    val playlistId = id.removePrefix("VL")
    if (auth is CatalogAuth.OAuthBearer) return accountApi.deletePlaylist(playlistId, auth)
    request("playlist/delete", mapOf("playlistId" to playlistId), auth)
  }

  override suspend fun songLinks(track: Track, auth: CatalogAuth?): SongLinks =
    withContext(Dispatchers.Default) {
      CatalogJson.songLinks(
        request("next", mapOf("videoId" to track.sourceId, "isAudioOnly" to true), auth.takeUnless { it is CatalogAuth.OAuthBearer }),
        track.sourceId,
      )
    }

  override suspend fun createPlaylist(title: String, track: Track?, auth: CatalogAuth): CatalogCard {
    require(track == null || track.isPlayableMusic) { "Only catalog music can go in a playlist" }
    val id =
      if (auth is CatalogAuth.OAuthBearer)
        accountApi.createPlaylist(title, auth).also { id -> track?.let { accountApi.addToPlaylist(id, it, auth) } }
      else
        request(
            "playlist/create",
            buildMap {
              put("title", title)
              put("privacyStatus", "PRIVATE")
              track?.let { put("videoIds", JsonArray(listOf(it.sourceId))) }
            },
            auth,
          )
          .getString("playlistId") ?: throw IOException("YouTube Music didn't make the playlist")
    return CatalogCard("VL$id", title, "", track?.artwork, browseId = "VL$id", kind = "playlist")
  }

  override suspend fun addToPlaylist(playlistId: String, track: Track, auth: CatalogAuth) {
    require(track.isPlayableMusic) { "Only catalog music can be added to a playlist" }
    val id = playlistId.removePrefix("VL")
    if (auth is CatalogAuth.OAuthBearer) return accountApi.addToPlaylist(id, track, auth)
    val result =
      request(
        "browse/edit_playlist",
        mapOf(
          "playlistId" to id,
          "actions" to JsonArray(listOf(CatalogJson.obj("action" to "ACTION_ADD_VIDEO", "addedVideoId" to track.sourceId))),
        ),
        auth,
      )
    if (result.getString("status") != "STATUS_SUCCEEDED") throw IOException("YouTube Music didn't add the song")
  }

  override suspend fun addAllToPlaylist(playlistId: String, tracks: List<Track>, auth: CatalogAuth) {
    if (auth is CatalogAuth.OAuthBearer) return super.addAllToPlaylist(playlistId, tracks, auth)
    val id = playlistId.removePrefix("VL")
    // The Music session takes many adds in one edit; sent in batches of 50 so no request is huge.
    tracks.filter(Track::isPlayableMusic).chunked(50).forEach { batch ->
      val actions = batch.map { CatalogJson.obj("action" to "ACTION_ADD_VIDEO", "addedVideoId" to it.sourceId, "dedupeOption" to "DEDUPE_OPTION_SKIP") }
      val result = request("browse/edit_playlist", mapOf("playlistId" to id, "actions" to JsonArray(actions)), auth)
      if (result.getString("status") != "STATUS_SUCCEEDED") throw IOException("YouTube Music didn't add the songs")
    }
  }

  override suspend fun radio(track: Track, auth: CatalogAuth?): List<Track> =
    withContext(Dispatchers.Default) {
      playlistMusic(
          request(
            "next",
            mapOf(
              "videoId" to track.sourceId,
              "playlistId" to "RDAMVM${track.sourceId}",
              "isAudioOnly" to true,
              "enablePersistentPlaylistPanel" to true,
            ),
            auth.takeUnless { it is CatalogAuth.OAuthBearer },
            priority = true,
          ),
          auth,
          priority = true,
        )
        .distinctBy(Track::key)
    }

  override suspend fun setLike(track: Track, liked: Boolean, auth: CatalogAuth) {
    require(track.isPlayableMusic) { "Only catalog music can be liked" }
    if (auth is CatalogAuth.OAuthBearer) return accountApi.like(track, liked, auth)
    request(
      if (liked) "like/like" else "like/removelike",
      mapOf("target" to CatalogJson.obj("videoId" to track.sourceId)),
      auth,
    )
  }

  override suspend fun artistImage(id: String, auth: CatalogAuth?): String? {
    require(id.startsWith("UC"))
    val data =
      request("browse", mapOf("browseId" to id), auth.takeUnless { it is CatalogAuth.OAuthBearer })
    return CatalogJson.thumbnail(data.getObject("header"))
  }

  private val publicProvider by lazy { YouTubeProvider() }

  override suspend fun findArtistImage(name: String) = publicProvider.artistImage(name)

  companion object {
    /** The history ping in a signed-in player answer, only if it points at YouTube itself. */
    internal fun playbackUrl(player: JsonObject): String? =
      player.getObject("playbackTracking")?.getObject("videostatsPlaybackUrl")?.getString("baseUrl")
        ?.toHttpUrlOrNull()
        ?.takeIf { it.isHttps && it.host.endsWith(".youtube.com") }
        ?.toString()

    /** A client playback nonce: 16 characters of the web player's alphabet. */
    internal fun playbackNonce(random: java.util.Random = java.security.SecureRandom()): String {
      val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
      return String(CharArray(16) { alphabet[random.nextInt(alphabet.length)] })
    }

    private const val ORIGIN = "https://music.youtube.com"
    const val USER_AGENT =
      "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    internal fun playerPath(html: String): String? =
      Regex("\"jsUrl\":\"(/s/player/[A-Za-z0-9_-]{1,32}/[A-Za-z0-9_./-]{1,120}\\.js)\"").find(html)?.groupValues?.get(1)?.takeUnless { ".." in it }

    internal fun publicClientMetadata(html: String): Pair<String?, String?> {
      val version =
        Regex("\"INNERTUBE_CLIENT_VERSION\":\"([0-9.]+)\"").find(html)?.groupValues?.get(1)
      val visitor =
        Regex("\"VISITOR_DATA\":\"([A-Za-z0-9_%=.-]{1,4096})\"").find(html)?.groupValues?.get(1)
      return version to visitor
    }

    internal fun applyAuthorization(builder: Request.Builder, auth: CatalogAuth?, now: Long) {
      // Do not let a reused builder carry the previous account or authentication method.
      listOf("Cookie", "Authorization", "X-Goog-AuthUser", "X-Goog-Request-Time")
        .forEach(builder::removeHeader)
      when (auth) {
        null -> Unit
        is CatalogAuth.Cookie ->
          builder
            .header("Cookie", auth.value)
            .header("Authorization", authorization(auth.value, now))
            .header(
              "X-Goog-AuthUser",
              auth.authUser.also { require(it.matches(Regex("[0-9]{1,2}"))) },
            )
        is CatalogAuth.OAuthBearer -> {
          require(auth.accessToken.isNotBlank() && auth.subject.isNotBlank())
          builder
            .header("Authorization", "Bearer ${auth.accessToken}")
            .header("X-Goog-Request-Time", now.toString())
        }
      }
    }

    internal fun cookieValue(cookie: String, key: String): String? =
      cookie
        .split(';')
        .firstOrNull { it.trim().startsWith("$key=") }
        ?.trim()
        ?.substringAfter('=')
        ?.takeIf(String::isNotBlank)

    internal fun authorization(cookie: String, now: Long): String {
      val secret =
        cookieValue(cookie, "SAPISID")
          ?: cookieValue(cookie, "__Secure-3PAPISID")
          ?: throw AccountExpired()
      return "SAPISIDHASH ${now}_${digest("SHA-1", "$now $secret $ORIGIN")}"
    }

    private fun digest(type: String, value: String) =
      MessageDigest.getInstance(type).digest(value.toByteArray()).joinToString("") {
        "%02x".format(it)
      }
  }
}

/** A signed-out request answered with HTTP 403. */
internal class CatalogRefused : IOException("YouTube catalog HTTP 403")
