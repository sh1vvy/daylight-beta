// Copyright (C) 2026 sh1vvy. Original Daylight artist parser and metadata format.
package com.sh1vvy.daylight.youtube

import com.grack.nanojson.*
import com.sh1vvy.daylight.core.*
import java.io.IOException

object ArtistJson {
  fun profile(id: String, fallback: String, root: JsonObject): ArtistProfile {
    val header =
      CatalogJson.nodes(root["header"], "musicImmersiveHeaderRenderer").firstOrNull()
        ?: CatalogJson.nodes(root["header"], "musicVisualHeaderRenderer").firstOrNull()
        ?: CatalogJson.nodes(root["header"], "musicDetailHeaderRenderer").firstOrNull()
        ?: throw IOException("Artist profile could not be read")
    val title = CatalogJson.text(header["title"] as? JsonObject).ifBlank { fallback }
    // Only the dedicated song shelf seeds the artist queue. Videos elsewhere on the page are not
    // songs.
    val songs =
      CatalogJson.nodes(root, "musicShelfRenderer")
        .firstOrNull { CatalogJson.tracks(it).any(Track::isCatalogAudio) }
        ?.let(CatalogJson::tracks)
        .orEmpty()
        .filter(Track::isCatalogAudio)
        .take(30)
    val shelves =
      CatalogJson.home(root).sections.mapNotNull { section ->
        val cards = section.cards.filter { it.kind in listOf("album", "playlist", "artist") }
        if (cards.isEmpty()) null else section.copy(cards = cards.take(16))
      }
    return ArtistProfile(
      id,
      title,
      CatalogJson.thumbnail(header["thumbnail"]),
      songs,
      shelves.take(8),
    )
  }

  fun encode(profile: ArtistProfile): String =
    JsonWriter.string(
      CatalogJson.obj(
        "version" to 3,
        "id" to profile.id,
        "name" to profile.name,
        "artwork" to profile.artwork,
        "tracks" to CatalogJson.encodeTracks(profile.tracks),
        "sections" to CatalogJson.encodeHome(HomeFeed(profile.sections)),
        "visuals" to
          profile.visuals?.let { visual ->
            CatalogJson.obj(
              "still" to visual.stillUrl,
              "video" to visual.videoUrl,
              "wordmark" to visual.wordmarkUrl,
              "aspect" to visual.wordmarkAspect,
              "source" to visual.sourceUrl,
              "background" to visual.background,
              "ink" to visual.ink,
              "muted" to visual.muted,
            )
          },
      )
    )

  fun decode(raw: String): ArtistProfile {
    val root = CatalogJson.parse(raw)
    require(root.getInt("version") == 3)
    val visuals =
      (root["visuals"] as? JsonObject)?.let {
        ArtistVisuals(
          it.getString("still"),
          it.getString("video"),
          it.getString("wordmark"),
          it.getNumber("aspect")?.toFloat()?.coerceIn(.1f, 15f) ?: 1f,
          it.getString("source"),
          (it["background"] as? Number)?.toInt(),
          (it["ink"] as? Number)?.toInt(),
          (it["muted"] as? Number)?.toInt(),
        )
      }
    return ArtistProfile(
      root.getString("id"),
      root.getString("name"),
      root.getString("artwork"),
      CatalogJson.decodeTracks(root.getString("tracks")),
      CatalogJson.decodeHome(root.getString("sections")).sections,
      visuals,
    )
  }
}
