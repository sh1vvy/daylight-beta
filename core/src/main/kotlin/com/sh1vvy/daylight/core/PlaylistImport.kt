// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/** Where an imported playlist lives. */
enum class ImportService(val title: String) {
  SPOTIFY("Spotify"),
  APPLE("Apple Music"),
}

/**
 * A playlist link from another service. [id] is empty for a short link (spotify.link, spoti.fi)
 * until it's been followed to the full one.
 */
data class ImportLink(val service: ImportService, val id: String, val url: String) {
  val short: Boolean
    get() = id.isEmpty()
}

/** A song as another service lists it: what's needed to find the same recording here. */
data class ImportedTrack(val title: String, val artist: String, val album: String? = null, val durationMs: Long = 0) {
  /** As a [Track] to match against, never played. */
  fun asTarget(index: Int): Track =
    Track("import", "import-$index", title, artist, durationMs = durationMs, albumTitle = album)
}

/**
 * A playlist read from another service: its name and cover, its songs in order, and how many it
 * has in all ([total]; more than [tracks] when the service shared only part of it). [capped] is a
 * page that stops at a limit without saying how many there are (Spotify's: 100).
 */
data class ImportedPlaylist(
  val service: ImportService,
  val name: String,
  val artwork: String?,
  val tracks: List<ImportedTrack>,
  val total: Int = tracks.size,
  val capped: Boolean = false,
)

object ImportLinks {
  private val spotify = Regex("""(?:https?://)?open\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-z]{2})?/)?(?:embed/)?playlist/([A-Za-z0-9]{22})""")
  private val spotifyUri = Regex("""spotify:playlist:([A-Za-z0-9]{22})""")
  private val spotifyShort = Regex("""(?:https?://)?(?:spotify\.link|spoti\.fi)/[A-Za-z0-9]+""")
  private val apple = Regex("""(?:https?://)?(?:embed\.)?music\.apple\.com/([a-z]{2})/playlist/(?:[^/?#\s]+/)?(pl\.(?:u-)?[A-Za-z0-9]+)""")

  /** The first playlist link in [text] (a pasted link, or a share's "Listen to … on Spotify: <link>"). */
  fun find(text: String): ImportLink? {
    spotify.find(text)?.let { return ImportLink(ImportService.SPOTIFY, it.groupValues[1], "https://open.spotify.com/playlist/${it.groupValues[1]}") }
    spotifyUri.find(text)?.let { return ImportLink(ImportService.SPOTIFY, it.groupValues[1], "https://open.spotify.com/playlist/${it.groupValues[1]}") }
    spotifyShort.find(text)?.let { return ImportLink(ImportService.SPOTIFY, "", it.value.let { url -> if (url.startsWith("http")) url else "https://$url" }) }
    apple.find(text)?.let { m ->
      val (country, id) = m.destructured
      return ImportLink(ImportService.APPLE, id, "https://music.apple.com/$country/playlist/$id")
    }
    return null
  }
}
