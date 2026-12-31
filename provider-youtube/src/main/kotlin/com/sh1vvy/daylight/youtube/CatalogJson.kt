// Copyright (C) 2026 sh1vvy. Original Daylight catalog parser and cache format.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.*
import com.sh1vvy.daylight.core.*

/** Deliberately reads item renderers, never arbitrary video IDs from menus or tracking data. */
object CatalogJson {
  internal fun obj(vararg values: Pair<String, Any?>) = JsonObject(values.toMap())

  internal fun parse(value: String): JsonObject = JsonParser.`object`().from(value)

  internal fun nodes(value: Any?, key: String): List<JsonObject> = buildList {
    fun visit(node: Any?) {
      when (node) {
        is JsonObject ->
          node.forEach { (k, v) -> if (k == key && v is JsonObject) add(v) else visit(v) }
        is JsonArray -> node.forEach(::visit)
      }
    }
    visit(value)
  }

  internal fun text(value: JsonObject?): String =
    value?.getString("simpleText")
      ?: value
        ?.getArray("runs")
        ?.filterIsInstance<JsonObject>()
        ?.joinToString("") { it.getString("text", "") }
        .orEmpty()

  internal fun thumbnail(value: Any?): String? =
    nodes(value, "musicThumbnailRenderer").firstOrNull()?.let { thumbnail(it) }
      ?: when (value) {
        is JsonObject ->
          value
            .getArray("thumbnails")
            ?.filterIsInstance<JsonObject>()
            ?.maxByOrNull { it.getInt("width", 0) }
            ?.getString("url") ?: value.values.firstNotNullOfOrNull { thumbnail(it) }
        is JsonArray -> value.firstNotNullOfOrNull { thumbnail(it) }
        else -> null
      }

  private fun runs(row: JsonObject): List<JsonObject> =
    row
      .getArray("flexColumns")
      ?.filterIsInstance<JsonObject>()
      ?.flatMap {
        it
          .getObject("musicResponsiveListItemFlexColumnRenderer")
          ?.getObject("text")
          ?.getArray("runs")
          ?.filterIsInstance<JsonObject>()
          .orEmpty()
      }
      .orEmpty()

  private fun title(row: JsonObject): String =
    text(row.getObject("title")).ifBlank {
      row
        .getArray("flexColumns")
        ?.getObject(0)
        ?.getObject("musicResponsiveListItemFlexColumnRenderer")
        ?.getObject("text")
        ?.let(::text)
        .orEmpty()
    }

  private fun credits(row: JsonObject): List<Pair<String, String>> =
    (runs(row) +
        row
          .getObject("longBylineText")
          ?.getArray("runs")
          ?.filterIsInstance<JsonObject>()
          .orEmpty() +
        row.getObject("subtitle")?.getArray("runs")?.filterIsInstance<JsonObject>().orEmpty())
      .mapNotNull { run ->
        val id =
          run.getObject("navigationEndpoint")?.getObject("browseEndpoint")?.getString("browseId")
        if (id?.startsWith("UC") == true) id to run.getString("text", "").trim() else null
      }
      .filter { it.second.isNotBlank() }
      .distinctBy { it.first }

  /**
   * The album and artists linked from [videoId]'s row in a "next" (watch) response: its byline
   * runs point at the artists' channels (UC…) and the album (MPRE…).
   */
  internal fun songLinks(value: JsonObject, videoId: String): SongLinks {
    val row = nodes(value, "playlistPanelVideoRenderer").firstOrNull { sourceId(it) == videoId } ?: return SongLinks()
    val links =
      row.getObject("longBylineText")?.getArray("runs")?.filterIsInstance<JsonObject>().orEmpty().mapNotNull { run ->
        val id = run.getObject("navigationEndpoint")?.getObject("browseEndpoint")?.getString("browseId") ?: return@mapNotNull null
        id to run.getString("text", "").trim()
      }
    val artists = links.filter { it.first.startsWith("UC") && it.second.isNotBlank() }.distinctBy { it.first }
    val album =
      links.firstOrNull { it.first.startsWith("MPRE") }?.let { (id, title) ->
        CatalogCard(id, title, artists.joinToString { it.second }, browseId = id, kind = "album")
      }
    return SongLinks(album, artists)
  }

  private fun duration(text: String): Long {
    val pieces = text.split(':').map { it.toLongOrNull() ?: return 0L }
    return if (pieces.size in 2..3) pieces.fold(0L) { n, p -> n * 60 + p } * 1000 else 0
  }

  private fun watchEndpoints(row: JsonObject): List<JsonObject> =
    listOfNotNull(row.getObject("navigationEndpoint")?.getObject("watchEndpoint")) +
      nodes(row.getObject("overlay"), "watchEndpoint") +
      nodes(row.getObject("thumbnailOverlay"), "watchEndpoint") +
      runs(row).mapNotNull { it.getObject("navigationEndpoint")?.getObject("watchEndpoint") }

  private fun videoType(endpoint: JsonObject): String? =
    endpoint
      .getObject("watchEndpointMusicSupportedConfigs")
      ?.getObject("watchEndpointMusicConfig")
      ?.getString("musicVideoType")

  private fun sourceId(row: JsonObject): String? =
    row.getObject("playlistItemData")?.getString("videoId")
      ?: row.getString("videoId")
      ?: watchEndpoints(row).firstNotNullOfOrNull { it.getString("videoId") }

  internal fun type(row: JsonObject): String? {
    val id = sourceId(row) ?: return null
    return watchEndpoints(row)
      .filter { it.getString("videoId") == id }
      .firstNotNullOfOrNull(::videoType)
  }

  private fun allRuns(row: JsonObject): List<JsonObject> =
    runs(row) +
      row.getObject("longBylineText")?.getArray("runs")?.filterIsInstance<JsonObject>().orEmpty() +
      row.getObject("subtitle")?.getArray("runs")?.filterIsInstance<JsonObject>().orEmpty()

  private val typeLabels = setOf("song", "video", "single", "ep", "album", "episode", "playlist", "artist")

  /** "Song • Taylor Swift • 1989 • 3:14" → "Taylor Swift": search rows lead with a type label. */
  internal fun bylineArtist(byline: String): String {
    val parts = byline.split(" • ").map(String::trim).filter(String::isNotEmpty)
    val name = (if (parts.firstOrNull()?.lowercase() in typeLabels) parts.drop(1) else parts).firstOrNull().orEmpty()
    // A runtime or a play count is never an artist.
    return name.takeUnless {
      it.matches(Regex("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?")) ||
        it.matches(Regex("""[0-9.,]+\s*[KMB]?\s+(plays|views)""", RegexOption.IGNORE_CASE))
    }.orEmpty()
  }

  /** An album page names its artist, title and cover once, in the header, not on each row. */
  private data class PageContext(val artist: String, val album: String, val artwork: String?)

  private fun pageContext(value: Any?): PageContext? {
    val header = nodes(value, "musicResponsiveHeaderRenderer").firstOrNull() ?: return null
    val artist = text(header.getObject("straplineTextOne")).takeIf(String::isNotBlank) ?: return null
    return PageContext(artist, text(header.getObject("title")), thumbnail(header["thumbnail"]))
  }

  private fun track(row: JsonObject, page: PageContext? = null): Track? {
    // WEB_REMIX uses the same renderer for songs, music videos, shorts, covers, and podcasts.
    // Only the item's own explicit audio type is proof; menu endpoints are deliberately ignored.
    if (row.has("unplayableText")) return null
    // Podcast episodes can carry an audio type; their byline says what they are.
    val byline =
      row.getArray("flexColumns")?.getObject(1)?.getObject("musicResponsiveListItemFlexColumnRenderer")?.getObject("text")?.let(::text).orEmpty()
    if (byline.startsWith("Episode", ignoreCase = true)) return null
    // Official audio is a song; official and uploaded music videos are kept as videos (they play
    // their own audio). Podcasts, shorts and anything untyped are not music here.
    val provenance =
      when (type(row)) {
        "MUSIC_VIDEO_TYPE_ATV" -> TrackProvenance.MUSIC_CATALOG_AUDIO
        "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC" -> TrackProvenance.MUSIC_VIDEO
        else -> return null
      }
    val id = sourceId(row)?.takeIf { Regex("[A-Za-z0-9_-]{11}").matches(it) } ?: return null
    val name = title(row).takeIf(String::isNotBlank) ?: return null
    val artists =
      credits(row)
        .joinToString(", ") { it.second }
        .ifBlank {
          text(row.getObject("shortBylineText")).ifBlank {
            text(row.getObject("longBylineText")).substringBefore(" • ").ifBlank {
              row
                .getArray("flexColumns")
                ?.getObject(1)
                ?.getObject("musicResponsiveListItemFlexColumnRenderer")
                ?.getObject("text")
                ?.let(::text)
                ?.let(::bylineArtist)
                .orEmpty()
            }
          }
        }
      .ifBlank { page?.artist.orEmpty() }
    if (artists.isBlank()) return null
    val album =
      allRuns(row).firstOrNull {
        it
          .getObject("navigationEndpoint")
          ?.getObject("browseEndpoint")
          ?.getString("browseId")
          ?.startsWith("MPRE") == true
      }
    val length =
      text(row.getObject("lengthText"))
        .ifBlank {
          nodes(row.getArray("fixedColumns"), "text").firstOrNull()?.let(::text).orEmpty()
        }
        .ifBlank {
          allRuns(row)
            .mapNotNull { it.getString("text") }
            .firstOrNull { Regex("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?").matches(it) }
            .orEmpty()
        }
    return Track(
      "youtube",
      id,
      name,
      artists.removeSuffix(" - Topic"),
      // Some rows (often ones matched to their official audio) come without a picture; the video's
      // own still is the album cover for official audio, so it stands in.
      thumbnail(row["thumbnailRenderer"] ?: row["thumbnail"]) ?: page?.artwork ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
      duration(length),
      provenance,
      album?.getObject("navigationEndpoint")?.getObject("browseEndpoint")?.getString("browseId"),
      album?.getString("text") ?: page?.album?.takeIf(String::isNotBlank),
    )
  }

  /** Server-linked counterparts are a relationship, unlike a similarly named search result. */
  internal fun audioMappings(value: JsonObject): Map<String, Track> {
    val result = linkedMapOf<String, Track>()
    val page = pageContext(value)
    rows(value).forEach { row -> track(row, page)?.takeIf(Track::isCatalogAudio)?.let { result[it.sourceId] = it } }
    nodes(value, "playlistPanelVideoWrapperRenderer").forEach { wrapper ->
      val primary =
        wrapper.getObject("primaryRenderer")?.getObject("playlistPanelVideoRenderer")
          ?: return@forEach
      val original = sourceId(primary) ?: return@forEach
      val audio =
        track(primary)?.takeIf(Track::isCatalogAudio)
          ?: if (type(primary) == "MUSIC_VIDEO_TYPE_OMV") {
            wrapper
              .getArray("counterpart")
              ?.filterIsInstance<JsonObject>()
              ?.mapNotNull {
                it.getObject("counterpartRenderer")?.getObject("playlistPanelVideoRenderer")
              }
              ?.firstNotNullOfOrNull { track(it)?.takeIf(Track::isCatalogAudio) }
          } else null
      if (audio != null) result[original] = audio
    }
    return result
  }

  /** Every playable song or music video in [value] by id (audio and official videos alike). */
  internal fun musicMappings(value: JsonObject): Map<String, Track> {
    val page = pageContext(value)
    return rows(value).mapNotNull { row -> track(row, page)?.takeIf(Track::isPlayableMusic) }.associateBy(Track::sourceId)
  }

  private fun rows(value: Any?): List<JsonObject> =
    nodes(value, "musicResponsiveListItemRenderer") + nodes(value, "playlistPanelVideoRenderer")

  /** Primary item identities in source order, excluding counterpart/menu duplicates. */
  internal fun itemIds(value: JsonObject): List<String> = buildList {
    fun visit(node: Any?) {
      when (node) {
        is JsonObject ->
          when {
            node.has("playlistPanelVideoWrapperRenderer") -> {
              val primary =
                node
                  .getObject("playlistPanelVideoWrapperRenderer")
                  ?.getObject("primaryRenderer")
                  ?.getObject("playlistPanelVideoRenderer")
              primary?.let(::sourceId)?.let(::add)
            }
            node.has("musicResponsiveListItemRenderer") ->
              node.getObject("musicResponsiveListItemRenderer")?.let(::sourceId)?.let(::add)
            node.has("playlistPanelVideoRenderer") ->
              node.getObject("playlistPanelVideoRenderer")?.let(::sourceId)?.let(::add)
            else -> node.values.forEach(::visit)
          }
        is JsonArray -> node.forEach(::visit)
      }
    }
    visit(value)
  }

  internal fun unverifiedMusicIds(value: JsonObject): List<String> =
    rows(value)
      .filter { type(it) == null || type(it) == "MUSIC_VIDEO_TYPE_OMV" }
      .mapNotNull(::sourceId)
      .distinct()

  fun tracks(value: JsonObject): List<Track> {
    val page = pageContext(value)
    return rows(value).mapNotNull { track(it, page) }.distinctBy(Track::key)
  }

  /**
   * A page of listening history: each shelf with its heading ("Today", "November 2026"), in order.
   * A continuation page that carries on a shelf comes back with a null title. The next page's token
   * is the section list's own (a shelf's would only page that shelf).
   */
  fun history(value: JsonObject): HistoryPage {
    val page = pageContext(value)
    val sections =
      nodes(value, "musicShelfContinuation").map { HistorySection(null, rows(it).mapNotNull { row -> track(row, page) }) } +
        nodes(value, "musicShelfRenderer").map { shelf ->
          HistorySection(text(shelf.getObject("title")).takeIf(String::isNotBlank), rows(shelf).mapNotNull { row -> track(row, page) })
        }
    val next =
      sectionContinuation(value)
        ?: nodes(value, "sectionListContinuation").firstNotNullOfOrNull { list ->
          list.getArray("continuations")?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { it.getObject("nextContinuationData")?.getString("continuation") }
        }
        ?: nodes(value, "musicShelfContinuation").firstNotNullOfOrNull { shelf ->
          shelf.getArray("continuations")?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { it.getObject("nextContinuationData")?.getString("continuation") }
        }
    return HistoryPage(sections.filter { it.tracks.isNotEmpty() }, next)
  }

  fun playlistTracks(value: JsonObject): List<Track> {
    val page = pageContext(value)
    return rows(value).mapNotNull { track(it, page) }
  }

  /** Music videos on a playlist or album page, by id: they play as themselves. */
  internal fun musicVideos(value: JsonObject): Map<String, Track> {
    val page = pageContext(value)
    return rows(value).mapNotNull { track(it, page)?.takeIf(Track::isMusicVideo) }.associateBy(Track::sourceId)
  }

  fun liked(value: JsonObject): LikedCollection {
    val items =
      rows(value)
        .mapNotNull { row -> track(row)?.let { Triple(it, credits(row), row) } }
        .distinctBy { it.first.key }
    val artists = linkedMapOf<String, LibraryArtist>()
    items.forEach { (song, people, _) ->
      people.forEach { (id, name) ->
        val old = artists[id]
        artists[id] =
          LibraryArtist(id, name, old?.artwork, (old?.trackKeys.orEmpty() + song.key).distinct())
      }
    }
    return LikedCollection(items.map { it.first }, artists.values.toList())
  }

  /** A collection link on a row (album, artist, playlist), regardless of any play button on it. */
  private fun browseCard(row: JsonObject): CatalogCard? {
    val endpoint = row.getObject("navigationEndpoint")?.getObject("browseEndpoint") ?: return null
    val id = endpoint.getString("browseId") ?: return null
    if (JsonWriter.string(endpoint).contains("PODCAST") || id in listOf("VLLM", "VLSE")) return null
    val kind =
      when {
        id.startsWith("UC") -> "artist"
        id.startsWith("MPRE") -> "album"
        id.startsWith("VL") -> "playlist"
        else -> return null
      }
    val name = title(row).takeIf(String::isNotBlank) ?: return null
    val subtitle =
      text(row.getObject("subtitle")).ifBlank {
        row.getArray("flexColumns")?.getObject(1)?.getObject("musicResponsiveListItemFlexColumnRenderer")?.getObject("text")?.let(::text).orEmpty()
      }
    return CatalogCard(id, name, subtitle, thumbnail(row["thumbnailRenderer"] ?: row["thumbnail"]), browseId = id, kind = kind)
  }

  /**
   * A search page, rows in the provider's order. Collections are recognised before songs: an album
   * row also carries a play button. Videos appear only for [SearchKind.VIDEOS]; every other filter
   * is music-only.
   */
  fun search(value: JsonObject, kind: SearchKind): CatalogSearch {
    val top =
      nodes(value, "musicCardShelfRenderer").firstOrNull()?.let { shelf ->
        val run = shelf.getObject("title")?.getArray("runs")?.firstOrNull() as? JsonObject
        val endpoint = run?.getObject("navigationEndpoint")?.getObject("browseEndpoint")
        val id = endpoint?.getString("browseId")
        val name = run?.getString("text")
        val type =
          when {
            id == null || name.isNullOrBlank() -> null
            id.startsWith("UC") -> "artist"
            id.startsWith("MPRE") -> "album"
            id.startsWith("VL") -> "playlist"
            else -> null
          }
        type?.let { CatalogCard(id!!, name!!, text(shelf.getObject("subtitle")), thumbnail(shelf["thumbnail"]), browseId = id, kind = it) }
      }
    // A song can be the top result too: its title links straight to playback.
    val topSong =
      nodes(value, "musicCardShelfRenderer").firstOrNull()?.let { shelf ->
        val run = shelf.getObject("title")?.getArray("runs")?.firstOrNull() as? JsonObject ?: return@let null
        val watch = run.getObject("navigationEndpoint")?.getObject("watchEndpoint") ?: return@let null
        val id = watch.getString("videoId")?.takeIf { Regex("[A-Za-z0-9_-]{11}").matches(it) } ?: return@let null
        if (videoType(watch) != "MUSIC_VIDEO_TYPE_ATV") return@let null
        val artist = bylineArtist(text(shelf.getObject("subtitle"))).takeIf(String::isNotBlank) ?: return@let null
        Track("youtube", id, run.getString("text").orEmpty(), artist, thumbnail(shelf["thumbnail"]), 0, TrackProvenance.MUSIC_CATALOG_AUDIO)
      }
    val page = pageContext(value)
    // Rows inside an artist's top-result card are that artist's songs; their bylines omit the name.
    val cardRows =
      nodes(value, "musicCardShelfRenderer").firstOrNull()?.let { shelf -> nodes(shelf, "musicResponsiveListItemRenderer").toSet() }.orEmpty()
    val cardArtist = top?.takeIf { it.kind == "artist" }?.let { PageContext(it.title, "", null) }
    val songs = mutableListOf<Track>()
    val cards = mutableListOf<CatalogCard>()
    nodes(value, "musicResponsiveListItemRenderer").forEach { row ->
      val card = browseCard(row)?.takeIf(::musicCard)
      if (card != null) {
        // On All the top result is already shown above; elsewhere it is an ordinary row.
        if (kind != SearchKind.ALL || card.id != top?.id) cards += card
        return@forEach
      }
      val song = track(row, if (cardArtist != null && cardRows.any { it === row }) cardArtist else page) ?: return@forEach
      if (if (kind == SearchKind.VIDEOS) song.isMusicVideo else song.isCatalogAudio) songs += song
    }
    val wanted =
      when (kind) {
        SearchKind.ALBUMS -> setOf("album")
        SearchKind.ARTISTS -> setOf("artist")
        SearchKind.PLAYLISTS -> setOf("playlist")
        SearchKind.ALL -> setOf("album", "artist", "playlist")
        else -> emptySet()
      }
    return CatalogSearch(
      top.takeIf { kind == SearchKind.ALL },
      (listOfNotNull(topSong.takeIf { kind == SearchKind.ALL }) + songs).distinctBy(Track::key),
      cards.filter { it.kind in wanted }.distinctBy(CatalogCard::id),
    )
  }

  internal fun card(row: JsonObject): CatalogCard? {
    // A tile that opens a page is that record, playlist or artist, even when it also carries a
    // play shortcut for its first song (album shelves on Home do).
    if (row.getObject("navigationEndpoint")?.has("browseEndpoint") == true) return linkCard(row)
    // Shelves are music-first: a song card is audio; videos stay out of Home and Discover.
    track(row)?.takeIf(Track::isCatalogAudio)?.let {
      return CatalogCard(it.key, it.title, it.artist, it.artwork, track = it, kind = "song")
    }
    return linkCard(row)
  }

  /**
   * A card for where a tile leads (album, playlist, artist), ignoring the play shortcut a tile
   * may carry for its first song: on an album page's shelves those tiles are records, not songs.
   */
  internal fun linkCard(row: JsonObject): CatalogCard? {
    val name = title(row).takeIf(String::isNotBlank) ?: return null
    val endpoint = row.getObject("navigationEndpoint")?.getObject("browseEndpoint") ?: return null
    val id = endpoint.getString("browseId") ?: return null
    val pageType = JsonWriter.string(endpoint)
    val kind =
      when {
        pageType.contains("PODCAST") -> return null
        id.startsWith("UC") -> "artist"
        id.startsWith("MPRE") -> "album"
        id.startsWith("VL") -> "playlist"
        else -> return null
      }
    if (id in listOf("VLLM", "VLSE")) return null
    val subtitle = text(row.getObject("subtitle"))
    // Daylight is music only: podcasts, their episodes and the "New Episodes" auto playlist stay out.
    if (podcast(name, subtitle) || id.startsWith("VLRDPN")) return null
    return CatalogCard(
      id,
      name,
      subtitle,
      thumbnail(row["thumbnailRenderer"] ?: row["thumbnail"]),
      browseId = id,
      kind = kind,
    )
  }

  fun cards(value: JsonObject): List<CatalogCard> =
    (nodes(value, "musicTwoRowItemRenderer") + nodes(value, "musicResponsiveListItemRenderer"))
      .mapNotNull(::card)
      .distinctBy(CatalogCard::id)

  private val videoWord = Regex("""\bvideos?\b""", RegexOption.IGNORE_CASE)
  private val videoCount = Regex("""\b[0-9][0-9,.]*\s*[KkMm]?\s+videos?\b""", RegexOption.IGNORE_CASE)
  private val podcastWord = Regex("""\b(podcasts?|episodes?)\b""", RegexOption.IGNORE_CASE)

  /** A podcast, an episode, or a collection of them, by what its title or byline says. */
  internal fun podcast(title: String, subtitle: String = "") = podcastWord.containsMatchIn(title) || podcastWord.containsMatchIn(subtitle)

  /** Shelves of video compilations or podcasts are dead ends in a music-only Home. */
  internal fun musicShelf(title: String) = !videoWord.containsMatchIn(title) && !podcastWord.containsMatchIn(title)

  /** A playlist or album billed as videos ("Daily Top Music Videos", "50 videos") is one too. */
  internal fun musicCard(card: CatalogCard) =
    card.track != null || (!videoWord.containsMatchIn(card.title) && !videoCount.containsMatchIn(card.subtitle))

  /** The chart playlists on YouTube Music's charts page ("Top 100 Music Videos India", "Trending 20 India"…). */
  fun chartPlaylists(value: JsonObject): List<CatalogCard> =
    nodes(value, "musicTwoRowItemRenderer").mapNotNull(::linkCard).filter { it.kind == "playlist" }.distinctBy { it.id }

  /** An album or playlist page's extras: its artist, its shelves, and who's credited on its rows. */
  fun collectionExtras(value: JsonObject): CollectionExtras {
    val header = nodes(value, "musicResponsiveHeaderRenderer").firstOrNull()
    val artist =
      header?.getObject("straplineTextOne")?.getArray("runs")?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { run ->
        val id = run.getObject("navigationEndpoint")?.getObject("browseEndpoint")?.getString("browseId")
        if (id?.startsWith("UC") == true)
          CatalogCard(id, run.getString("text", "").trim(), artwork = thumbnail(header["straplineThumbnail"]), browseId = id, kind = "artist")
        else null
      }
    val counts = linkedMapOf<String, Pair<String, Int>>()
    rows(value).forEach { row -> credits(row).forEach { (id, name) -> counts[id] = name to ((counts[id]?.second ?: 0) + 1) } }
    val credited =
      counts.entries
        .sortedByDescending { it.value.second }
        .map { (id, v) -> CatalogCard(id, v.first, browseId = id, kind = "artist") to v.second }
    val shelves =
      nodes(value, "musicCarouselShelfRenderer").mapIndexedNotNull { i, shelf ->
        val title = nodes(shelf.getObject("header"), "title").firstOrNull()?.let(::text).orEmpty()
        if (title.isBlank() || !musicShelf(title)) return@mapIndexedNotNull null
        val cards = nodes(shelf, "musicTwoRowItemRenderer").mapNotNull(::linkCard).filter(::musicCard).distinctBy { it.id }.take(16)
        if (cards.isEmpty()) null else HomeSection("$i:$title", title, cards)
      }
    return CollectionExtras(artist, shelves, credited, editable = editablePlaylist(value))
  }

  /** YouTube Music sends a playlist's owner an editable header; everyone else gets the plain one. */
  internal fun editablePlaylist(value: JsonObject): Boolean =
    nodes(value, "musicEditablePlaylistDetailHeaderRenderer").isNotEmpty()

  /**
   * The token for what follows a playlist page's songs: on your own playlists, the Suggestions
   * shelf. It's the section list's own continuation, not the songs' next page.
   */
  internal fun sectionContinuation(value: JsonObject): String? =
    nodes(value, "sectionListRenderer").firstNotNullOfOrNull { list ->
      list.getArray("continuations")?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { it.getObject("nextContinuationData")?.getString("continuation") }
    }

  /** The Suggestions shelf in a continuation: as a section on the first batch, as itself on a refresh. */
  internal fun suggestionShelf(value: JsonObject): JsonObject? =
    (nodes(value, "musicShelfContinuation") + nodes(value, "musicShelfRenderer")).firstOrNull()

  /** A shelf's Refresh: the token for a new batch of the same shelf. */
  internal fun reloadToken(shelf: JsonObject): String? =
    nodes(shelf, "reloadContinuationData").firstOrNull()?.getString("continuation")

  /** A playlist page's title, from its header. */
  internal fun playlistTitle(value: JsonObject): String? =
    nodes(value, "musicResponsiveHeaderRenderer").firstOrNull()?.getObject("title")?.let(::text)?.takeIf(String::isNotBlank)

  /** A playlist page's rows in order, as (video id in the playlist, its per-row setVideoId). */
  internal fun playlistRows(value: JsonObject): List<Pair<String, String?>> =
    nodes(value, "musicResponsiveListItemRenderer").mapNotNull { row ->
      val id = sourceId(row) ?: return@mapNotNull null
      id to row.getObject("playlistItemData")?.getString("playlistSetVideoId")
    }

  fun home(value: JsonObject): HomeFeed =
    HomeFeed(
      nodes(value, "musicCarouselShelfRenderer")
        .mapIndexedNotNull { i, shelf ->
          val title = nodes(shelf.getObject("header"), "title").firstOrNull()?.let(::text).orEmpty()
          if (title.isBlank() || !musicShelf(title)) return@mapIndexedNotNull null
          val cards = cards(shelf).filter(::musicCard).take(16)
          if (cards.isEmpty()) null else HomeSection("$i:$title", title, cards)
        }
        .take(12)
    )

  internal fun categories(value: JsonObject): HomeFeed =
    HomeFeed(
      (nodes(value, "gridRenderer") + nodes(value, "musicCarouselShelfRenderer"))
        .mapIndexedNotNull { index, shelf ->
          val cards =
            nodes(shelf, "musicNavigationButtonRenderer")
              .mapNotNull { row ->
                val endpoint =
                  row.getObject("clickCommand")?.getObject("browseEndpoint")
                    ?: row.getObject("navigationEndpoint")?.getObject("browseEndpoint")
                    ?: return@mapNotNull null
                val id = endpoint.getString("browseId") ?: return@mapNotNull null
                val params = endpoint.getString("params")
                val title =
                  text(row.getObject("buttonText")).ifBlank { text(row.getObject("title")) }
                if (title.isBlank() || podcast(title)) null
                else
                  CatalogCard(
                    "$id:${params.orEmpty()}",
                    title,
                    browseId = id,
                    kind = "category",
                    params = params,
                  )
              }
              .distinctBy(CatalogCard::id)
          val title = nodes(shelf.getObject("header"), "title").firstOrNull()?.let(::text).orEmpty()
          if (cards.isEmpty()) null
          else HomeSection("moods:$index", title.ifBlank { "Moods & genres" }, cards)
        }
    )

  internal fun continuation(value: JsonObject): String? =
    nodes(value, "nextContinuationData").firstOrNull()?.getString("continuation")
      ?: nodes(value, "continuationCommand").firstOrNull()?.getString("token")

  internal fun profile(value: JsonObject, fallbackId: String): AccountProfile {
    val header = nodes(value, "activeAccountHeaderRenderer").firstOrNull() ?: throw AccountExpired()
    val name =
      text(header.getObject("accountName")).takeIf(String::isNotBlank) ?: throw AccountExpired()
    return AccountProfile(
      text(header.getObject("channelHandle")).ifBlank { fallbackId },
      name,
      thumbnail(header.getObject("accountPhoto")),
    )
  }

  // Versioned, app-owned metadata cache. It contains no credentials or stream URLs.
  private fun encodeTrack(t: Track) =
    obj(
      "provider" to t.provider,
      "source" to t.sourceId,
      "title" to t.title,
      "artist" to t.artist,
      "artwork" to t.artwork,
      "duration" to t.durationMs,
      "provenance" to t.provenance.name,
      "albumId" to t.albumId,
      "albumTitle" to t.albumTitle,
    )

  private fun decodeTrack(t: JsonObject) =
    Track(
      t.getString("provider"),
      t.getString("source"),
      t.getString("title"),
      t.getString("artist"),
      t.getString("artwork"),
      t.getLong("duration"),
      runCatching { TrackProvenance.valueOf(t.getString("provenance", "UNVERIFIED")) }
        .getOrDefault(TrackProvenance.UNVERIFIED),
      t.getString("albumId"),
      t.getString("albumTitle"),
    )

  fun encodeTracks(tracks: List<Track>): String =
    JsonWriter.string(obj("tracks" to tracks.map(::encodeTrack)))

  fun decodeTracks(raw: String): List<Track> =
    parse(raw).getArray("tracks").filterIsInstance<JsonObject>().map(::decodeTrack)

  fun encodeLiked(liked: LikedCollection): String =
    JsonWriter.string(
      obj(
        "tracks" to liked.tracks.map(::encodeTrack),
        "artists" to
          liked.artists.map {
            obj("id" to it.id, "name" to it.name, "artwork" to it.artwork, "keys" to it.trackKeys)
          },
      )
    )

  fun decodeLiked(raw: String): LikedCollection {
    val data = parse(raw)
    return LikedCollection(
      data.getArray("tracks").filterIsInstance<JsonObject>().map(::decodeTrack),
      data.getArray("artists").filterIsInstance<JsonObject>().map {
        LibraryArtist(
          it.getString("id"),
          it.getString("name"),
          it.getString("artwork"),
          it.getArray("keys").filterIsInstance<String>(),
        )
      },
    )
  }

  private fun encodeCard(c: CatalogCard): JsonObject =
    obj(
      "id" to c.id,
      "title" to c.title,
      "subtitle" to c.subtitle,
      "artwork" to c.artwork,
      "track" to c.track?.let(::encodeTrack),
      "browse" to c.browseId,
      "kind" to c.kind,
      "params" to c.params,
    )

  private fun decodeCard(c: JsonObject) =
    CatalogCard(
      c.getString("id"),
      c.getString("title"),
      c.getString("subtitle", ""),
      c.getString("artwork"),
      (c["track"] as? JsonObject)?.let(::decodeTrack),
      c.getString("browse"),
      c.getString("kind", "playlist"),
      c.getString("params"),
    )

  fun encodeCards(cards: List<CatalogCard>): String =
    JsonWriter.string(obj("cards" to cards.map(::encodeCard)))

  fun decodeCards(raw: String): List<CatalogCard> =
    parse(raw).getArray("cards").filterIsInstance<JsonObject>().map(::decodeCard)

  fun encodeHome(feed: HomeFeed): String =
    JsonWriter.string(
      obj(
        "sections" to
          feed.sections.map {
            obj("id" to it.id, "title" to it.title, "cards" to it.cards.map(::encodeCard))
          }
      )
    )

  fun decodeHome(raw: String): HomeFeed =
    HomeFeed(
      parse(raw).getArray("sections").filterIsInstance<JsonObject>().map {
        HomeSection(
          it.getString("id"),
          it.getString("title"),
          it.getArray("cards").filterIsInstance<JsonObject>().map(::decodeCard),
        )
      }
    )
}

class AccountExpired : java.io.IOException("YouTube sign-in needs to be renewed")
