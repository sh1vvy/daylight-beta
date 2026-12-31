// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.CatalogCard
import org.json.JSONArray
import org.json.JSONObject

/** Where Home's "Jump back in" keeps what you opened lately. */
internal const val RECENTS_KEY = "recent-places-v1"

internal fun encodeRecents(cards: List<CatalogCard>): String =
  JSONArray(
      cards.map { card ->
        JSONObject()
          .put("id", card.id)
          .put("title", card.title)
          .put("subtitle", card.subtitle)
          .put("artwork", card.artwork)
          .put("browseId", card.browseId)
          .put("kind", card.kind)
          .put("params", card.params)
      }
    )
    .toString()

internal fun decodeRecents(json: String?): List<CatalogCard> {
  if (json.isNullOrBlank()) return emptyList()
  val array = JSONArray(json)
  return (0 until array.length()).mapNotNull { i ->
    val o = array.optJSONObject(i) ?: return@mapNotNull null
    val id = o.optString("id").takeIf(String::isNotEmpty) ?: return@mapNotNull null
    CatalogCard(
      id = id,
      title = o.optString("title"),
      subtitle = o.optString("subtitle"),
      artwork = o.optString("artwork").takeIf { it.isNotEmpty() && !o.isNull("artwork") },
      browseId = o.optString("browseId").takeIf { it.isNotEmpty() && !o.isNull("browseId") },
      kind = o.optString("kind", "playlist"),
      params = o.optString("params").takeIf { it.isNotEmpty() && !o.isNull("params") },
    )
  }
}
