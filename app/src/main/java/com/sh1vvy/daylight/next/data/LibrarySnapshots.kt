// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.library.CollectionListing
import com.sh1vvy.daylight.library.SnapshotCodec
import com.sh1vvy.daylight.youtube.CatalogJson

/** An opened album or playlist on disk: when it was fetched, then its songs. */
internal object CollectionSnapshotCodec : SnapshotCodec<CollectionListing<Unit, Track>> {
  private const val VERSION = "collection-v1"

  override fun encode(value: CollectionListing<Unit, Track>): ByteArray =
    "$VERSION\n${value.checkedAt}\n${CatalogJson.encodeTracks(value.rows)}".toByteArray(Charsets.UTF_8)

  override fun decode(bytes: ByteArray): CollectionListing<Unit, Track> {
    val lines = bytes.toString(Charsets.UTF_8).split('\n', limit = 3)
    require(lines.size == 3 && lines[0] == VERSION) { "Unknown collection snapshot" }
    val checkedAt = requireNotNull(lines[1].toLongOrNull()) { "Damaged collection snapshot" }
    val tracks =
      try {
        CatalogJson.decodeTracks(lines[2])
      } catch (damaged: Exception) {
        throw IllegalArgumentException("Damaged collection snapshot", damaged)
      }
    return CollectionListing(Unit, tracks, complete = true, checkedAt = checkedAt)
  }

  override fun weight(value: CollectionListing<Unit, Track>): Int = value.rows.size
}

/** Your playlists as Library shows them, in Library's order, and when they were last synced. */
internal data class PlaylistShelf(val cards: List<CatalogCard>, val checkedAt: Long)

internal object PlaylistShelfCodec : SnapshotCodec<PlaylistShelf> {
  private const val VERSION = "playlists-v1"

  override fun encode(value: PlaylistShelf): ByteArray =
    "$VERSION\n${value.checkedAt}\n${CatalogJson.encodeCards(value.cards)}".toByteArray(Charsets.UTF_8)

  override fun decode(bytes: ByteArray): PlaylistShelf {
    val lines = bytes.toString(Charsets.UTF_8).split('\n', limit = 3)
    require(lines.size == 3 && lines[0] == VERSION) { "Unknown playlist snapshot" }
    val checkedAt = requireNotNull(lines[1].toLongOrNull()) { "Damaged playlist snapshot" }
    val cards =
      try {
        CatalogJson.decodeCards(lines[2])
      } catch (damaged: Exception) {
        throw IllegalArgumentException("Damaged playlist snapshot", damaged)
      }
    return PlaylistShelf(cards, checkedAt)
  }

  override fun weight(value: PlaylistShelf): Int = value.cards.size
}

private val songCount = Regex("""(\d[\d,]*)\s+(?:tracks?|songs?)\b""", RegexOption.IGNORE_CASE)

internal fun songCountOf(card: CatalogCard): Int? =
  songCount.find(card.subtitle)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()

/**
 * Library's playlist order. [incoming] arrives newest-added first. A playlist keeps its place
 * until something happens to it: one that's new to the library, or that has gained songs, moves
 * to the top. Opening or playing one never moves it. With nothing saved yet, YouTube's order is
 * used as it is.
 */
internal fun arrangePlaylists(previous: List<CatalogCard>?, incoming: List<CatalogCard>): List<CatalogCard> {
  if (previous == null) return incoming
  val before = previous.associateBy(CatalogCard::id)
  val fresh = incoming.associateBy(CatalogCard::id)
  fun moved(card: CatalogCard): Boolean {
    val old = before[card.id] ?: return true
    val was = songCountOf(old)
    val now = songCountOf(card)
    return was != null && now != null && now > was
  }
  val top = incoming.filter(::moved)
  val raised = top.mapTo(HashSet(), CatalogCard::id)
  val kept = previous.mapNotNull { old -> fresh[old.id]?.takeIf { it.id !in raised } }
  return top + kept
}
