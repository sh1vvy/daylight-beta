// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

data class AccountProfile(val id: String, val name: String, val avatar: String?)

data class CatalogCard(
  val id: String,
  val title: String,
  val subtitle: String = "",
  val artwork: String? = null,
  val track: Track? = null,
  val browseId: String? = null,
  val kind: String = "playlist",
  val params: String? = null,
)

/** Where a song belongs: its album (as an openable card) and its credited artists' channels. */
data class SongLinks(val album: CatalogCard? = null, val artists: List<Pair<String, String>> = emptyList())

data class HomeSection(val id: String, val title: String, val cards: List<CatalogCard>)

data class HomeFeed(val sections: List<HomeSection> = emptyList())

/** YouTube Music's search filters. Everything except [VIDEOS] is music-only. */
enum class SearchKind(val title: String) {
  ALL("All"),
  SONGS("Songs"),
  VIDEOS("Videos"),
  ALBUMS("Albums"),
  ARTISTS("Artists"),
  PLAYLISTS("Playlists"),
}

/** A typed search: the provider's top result, then songs (or videos) and collections in order. */
data class CatalogSearch(
  val top: CatalogCard? = null,
  val songs: List<Track> = emptyList(),
  val cards: List<CatalogCard> = emptyList(),
)

/** One page of the account Home feed; [continuation] fetches the next page, null at the end. */
data class HomePage(val sections: List<HomeSection>, val continuation: String?)

/** One section of the account's listening history: its heading as the service words it, and its songs. */
data class HistorySection(val title: String?, val tracks: List<Track>)

data class HistoryPage(val sections: List<HistorySection>, val continuation: String?)

data class LibraryArtist(
  val id: String,
  val name: String,
  val artwork: String?,
  val trackKeys: List<String>,
)

data class LikedCollection(
  val tracks: List<Track> = emptyList(),
  val artists: List<LibraryArtist> = emptyList(),
)

data class LikeChange(val track: Track, val liked: Boolean, val revision: String)

/**
 * What an album or playlist page offers beyond its songs: the album's [artist], the page's own
 * shelves (YouTube's "Releases for you", "Other versions"), and the artists credited on its rows,
 * most featured first, each with how many of the songs they're on.
 */
/** A country's charts this week: the top songs in order, what's rising, and the top artists. */
data class WeeklyCharts(
  val top: List<Track> = emptyList(),
  val rising: List<Track> = emptyList(),
  val artists: List<CatalogCard> = emptyList(),
)

data class CollectionExtras(
  val artist: CatalogCard? = null,
  val shelves: List<HomeSection> = emptyList(),
  val credits: List<Pair<CatalogCard, Int>> = emptyList(),
  /** The signed-in account owns this playlist and may edit it. */
  val editable: Boolean = false,
)

interface AccountCatalog {
  fun updateClientVersion(value: String?)

  suspend fun verify(auth: CatalogAuth): AccountProfile

  suspend fun home(auth: CatalogAuth?, discover: Boolean = false): HomeFeed

  suspend fun liked(auth: CatalogAuth): LikedCollection

  suspend fun playlists(auth: CatalogAuth): List<CatalogCard>

  suspend fun collection(id: String, auth: CatalogAuth?): List<Track>

  /**
   * One page of an album or playlist: its songs and the token for the next page (null on the
   * last). [token] is null for the first page. By default the whole list arrives as one page.
   */
  suspend fun collectionPage(id: String, token: String?, auth: CatalogAuth?): CollectionPage =
    CollectionPage(if (token == null) collection(id, auth) else emptyList(), null)

  /**
   * This week's charts for [region] (ISO code, or [GLOBAL_CHARTS] for the world; null lets the
   * provider decide). Empty where unsupported.
   */
  suspend fun weeklyCharts(region: String?, auth: CatalogAuth?): WeeklyCharts = WeeklyCharts()

  /** The extras on a collection's first page; empty where the provider has none. */
  suspend fun collectionExtras(id: String, auth: CatalogAuth?): CollectionExtras = CollectionExtras()

  suspend fun radio(track: Track, auth: CatalogAuth?): List<Track>

  suspend fun setLike(track: Track, liked: Boolean, auth: CatalogAuth)

  suspend fun artistImage(id: String, auth: CatalogAuth?): String?

  suspend fun findArtistImage(name: String): String?

  suspend fun category(id: String, params: String?, auth: CatalogAuth?): HomeFeed = HomeFeed()

  /** The account Home one page at a time; null [continuation] is the first page. */
  suspend fun homePage(auth: CatalogAuth?, continuation: String? = null): HomePage =
    if (continuation == null) HomePage(home(auth).sections, null) else HomePage(emptyList(), null)

  /** The account's listening history, newest first, one entry per song. Empty when unsupported. */
  suspend fun history(auth: CatalogAuth): List<Track> = emptyList()

  /**
   * The account's listening history one page at a time, in its own sections ("Today", "Yesterday",
   * "This week", "November 2026"…), newest first; null [continuation] is the first page. A section
   * with a null title carries on the previous page's last section. Empty when unsupported.
   */
  suspend fun historyPage(auth: CatalogAuth, continuation: String? = null): HistoryPage = HistoryPage(emptyList(), null)

  /** New albums and singles, as shelves. */
  suspend fun newReleases(auth: CatalogAuth?): HomeFeed = HomeFeed()

  /** Country whose charts Discover shows (ISO 3166 code); null lets the provider decide. */
  fun setRegion(region: String?) {}

  /** The genres and moods the provider browses by, each a card for [category]. */
  suspend fun categories(auth: CatalogAuth?): List<CatalogCard> = emptyList()

  /** The most played artists in a country right now. */
  suspend fun regionArtists(region: String): List<CatalogCard> = emptyList()

  /** Official audio matching a query (the Songs search). */
  suspend fun searchSongs(query: String): List<Track> = emptyList()

  /** Music videos matching a query (the Videos search). */
  suspend fun searchVideos(query: String): List<Track> = emptyList()

  /** The first song of a playlist, album or mix (one page, no paging). */
  suspend fun firstTrack(id: String, auth: CatalogAuth?): Track? = null

  /** [track]'s album and artists, as the catalogue links them; empty when it doesn't. */
  suspend fun songLinks(track: Track, auth: CatalogAuth?): SongLinks = SongLinks()

  /** Makes a private playlist called [title] on the account, holding [track] if given; returns it as a card. */
  suspend fun createPlaylist(title: String, track: Track?, auth: CatalogAuth): CatalogCard =
    throw UnsupportedOperationException("Making playlists isn't supported here")

  /** Adds [track] to the account's playlist [playlistId] ("VL…" or bare). */
  suspend fun addToPlaylist(playlistId: String, track: Track, auth: CatalogAuth): Unit =
    throw UnsupportedOperationException("Adding to playlists isn't supported here")

  /** Adds [tracks] to the account's playlist [playlistId], in order, as few requests as the provider allows. */
  suspend fun addAllToPlaylist(playlistId: String, tracks: List<Track>, auth: CatalogAuth) {
    tracks.forEach { addToPlaylist(playlistId, it, auth) }
  }

  /** Your playlist [id] with every row's edit ids, fetched fresh; null when the account doesn't own it. */
  suspend fun editablePlaylist(id: String, auth: CatalogAuth): EditablePlaylist? = null

  /** Applies [edits] (from [planPlaylistEdits]) to your playlist [id], in order. */
  suspend fun editPlaylist(id: String, edits: List<PlaylistEdit>, auth: CatalogAuth): Unit =
    throw UnsupportedOperationException("Editing playlists isn't supported here")

  /**
   * The provider's own suggestions for your playlist [id] ([refresh]: a batch's token for the
   * next); null where it has none.
   */
  suspend fun playlistSuggestions(id: String, refresh: String?, auth: CatalogAuth): PlaylistSuggestions? = null

  /** Deletes your playlist [id] from the account. */
  suspend fun deletePlaylist(id: String, auth: CatalogAuth): Unit =
    throw UnsupportedOperationException("Deleting playlists isn't supported here")

  /**
   * One filtered search. Signed in with [auth] it may join the account's YouTube search history, so
   * only searches the listener typed pass it. Throws [SearchNeedsAccount] when refused signed out.
   */
  suspend fun search(query: String, kind: SearchKind, auth: CatalogAuth? = null): CatalogSearch = CatalogSearch()
}

/** The provider turned a signed-out search away; signing in may be what it takes. */
class SearchNeedsAccount : java.io.IOException("Search was refused without an account")

/** The charts for the whole world, where [AccountCatalog.weeklyCharts] takes a country. */
const val GLOBAL_CHARTS = "ZZ"

/**
 * Countries with music charts, as ISO 3166 codes. A chosen region shapes recommendations: the
 * provider's own feeds follow the network's location, so the region's charts are what moves them.
 */
val MUSIC_REGIONS =
  listOf(
    "AR", "AU", "AT", "BE", "BO", "BR", "CA", "CL", "CO", "CR", "CZ", "DK", "DO", "EC", "EG", "SV",
    "EE", "FI", "FR", "DE", "GT", "HN", "HK", "HU", "IS", "IN", "ID", "IE", "IL", "IT", "JP", "KE",
    "LU", "MY", "MX", "NL", "NZ", "NI", "NG", "NO", "PA", "PY", "PE", "PH", "PL", "PT", "RO", "RU",
    "SA", "RS", "SG", "ZA", "KR", "ES", "SE", "CH", "TW", "TZ", "TH", "TR", "UG", "UA", "AE", "GB",
    "US", "UY", "VN", "ZW",
  )

/** Pending device edits win over a remote snapshot until acknowledged by the server. */
fun mergeLikes(remote: List<Track>, changes: List<LikeChange>): List<Track> {
  val result = remote.associateByTo(linkedMapOf(), Track::key)
  changes.forEach { change ->
    result.remove(change.track.key)
    if (change.liked) {
      val previous = result.toMap()
      result.clear()
      result[change.track.key] = change.track
      result.putAll(previous)
    }
  }
  return result.values.toList()
}

fun listeningPicks(likes: List<Track>, history: List<Track>, feed: HomeFeed): List<Track> {
  val suggestions = feed.sections.flatMap { it.cards }.mapNotNull { it.track }
  return buildList {
      val familiar = (history + likes).distinctBy(Track::key)
      repeat(maxOf(familiar.size, suggestions.size).coerceAtMost(24)) { i ->
        familiar.getOrNull(i)?.let(::add)
        suggestions.getOrNull(i)?.let(::add)
      }
    }
    .distinctBy(Track::key)
    .take(12)
}

fun mixQueue(familiar: List<Track>, discovery: List<Track>, limit: Int = 25): List<Track> =
  buildList {
      val known = familiar.iterator()
      val fresh = discovery.iterator()
      while (size < limit && (known.hasNext() || fresh.hasNext())) {
        repeat(2) { if (known.hasNext()) add(known.next()) }
        if (fresh.hasNext()) add(fresh.next())
      }
    }
    .distinctBy(Track::key)
    .take(limit)

/**
 * The artist you've played most lately: the lead credit across your [history] (newest first, one
 * entry per song), counting only the latest [window] songs. Null until someone has at least
 * [minimum] songs there, so the guess is never a coin toss.
 */
fun favouriteArtist(history: List<Track>, window: Int = 60, minimum: Int = 3): String? =
  favouriteArtists(history, 1, window, minimum).firstOrNull()

/** The lead artists you've played at least [minimum] times lately, most played first. */
fun favouriteArtists(history: List<Track>, count: Int, window: Int = 60, minimum: Int = 3): List<String> =
  history
    .take(window)
    .mapNotNull { track -> track.artist.split(Regex("""\s*(?:,|&| x | and | feat\.? | ft\.? |•| with )\s*""", RegexOption.IGNORE_CASE)).firstOrNull()?.trim()?.takeIf(String::isNotEmpty) }
    .groupingBy { it }
    .eachCount()
    .filterValues { it >= minimum }
    .entries
    .sortedByDescending { it.value }
    .take(count)
    .map { it.key }

data class CollectionPage(val tracks: List<Track>, val next: String?)
