// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/**
 * One row of a playlist with the ids its provider needs to move or remove it: YouTube Music's
 * per-row [setVideoId], the Data API's playlist item [itemId], and the [videoId] actually in the
 * playlist (which can differ from [track] when a video is shown as its official audio).
 */
data class CollectionItem(
  val track: Track,
  val setVideoId: String? = null,
  val itemId: String? = null,
  val videoId: String? = null,
)

/** Songs suggested for a playlist, and the token for a fresh batch ([refresh]; null when there's no other). */
data class PlaylistSuggestions(val tracks: List<Track>, val refresh: String?)

/** A playlist you can edit: its rows as they are on the account right now. */
data class EditablePlaylist(val title: String, val items: List<CollectionItem>)

/** One change to a playlist you own, as a provider applies it. */
sealed interface PlaylistEdit {
  data class Rename(val title: String) : PlaylistEdit

  data class Remove(val item: CollectionItem) : PlaylistEdit

  /**
   * Puts [item] directly before [successor] (null = at the end), which is also index [position]
   * once every earlier edit in the list has been applied.
   */
  data class Move(val item: CollectionItem, val successor: CollectionItem?, val position: Int) : PlaylistEdit
}

/**
 * The edits that turn [before] into [after] (a reordering of some of [before]'s rows): a rename
 * when the title changed, removals, then the fewest moves. Rows that keep their relative order
 * (the longest such run) stay put; the rest are placed left to right, so each Move's successor
 * and position hold whether the provider applies them by successor or by index.
 */
fun planPlaylistEdits(
  beforeTitle: String,
  before: List<CollectionItem>,
  afterTitle: String,
  after: List<CollectionItem>,
): List<PlaylistEdit> = buildList {
  val title = afterTitle.trim()
  if (title.isNotEmpty() && title != beforeTitle.trim()) add(PlaylistEdit.Rename(title))
  val kept = after.toSet()
  before.filterNot(kept::contains).forEach { add(PlaylistEdit.Remove(it)) }
  val remaining = before.filter(kept::contains)
  val stay = longestIncreasingRun(after.map(remaining::indexOf)).map(after::get).toSet()
  // The rest go in final order, each straight after its final predecessor (already in place: it
  // stays, or was moved just before). Successor and position are read off the simulated list.
  val current = remaining.toMutableList()
  after.forEachIndexed { index, item ->
    if (item in stay) return@forEachIndexed
    current.remove(item)
    val at = if (index == 0) 0 else current.indexOf(after[index - 1]) + 1
    current.add(at, item)
    add(PlaylistEdit.Move(item, current.getOrNull(at + 1), at))
  }
}

/** Indices (into [values]) of one longest strictly increasing subsequence. */
private fun longestIncreasingRun(values: List<Int>): List<Int> {
  if (values.isEmpty()) return emptyList()
  val tails = ArrayList<Int>()
  val previous = IntArray(values.size) { -1 }
  values.forEachIndexed { i, value ->
    var lo = 0
    var hi = tails.size
    while (lo < hi) {
      val mid = (lo + hi) / 2
      if (values[tails[mid]] < value) lo = mid + 1 else hi = mid
    }
    if (lo > 0) previous[i] = tails[lo - 1]
    if (lo == tails.size) tails.add(i) else tails[lo] = i
  }
  return generateSequence(tails.last()) { previous[it].takeIf { p -> p >= 0 } }.toList().reversed()
}

enum class PlaylistMutation {
  CREATE,
  ADD,
  REMOVE,
  MOVE,
}

data class PlaylistChange(
  val revision: String,
  val kind: PlaylistMutation,
  val playlistId: String,
  val title: String = "",
  val track: Track? = null,
  val setVideoId: String? = null,
  val itemId: String? = null,
  val beforeSetVideoId: String? = null,
  val toIndex: Int? = null,
)

fun localPlaylistId(revision: String) = "local:$revision"

fun pendingPlaylistId(revision: String) = "pending:$revision"

fun isEditablePlaylist(id: String) =
  id.startsWith("VL") || id.startsWith("local:") || id.startsWith("pending:")

fun playlistSourceId(id: String) = id.removePrefix("VL")

/** Pending device playlist edits win over a remote snapshot until acknowledged. */
fun mergePlaylistCards(remote: List<CatalogCard>, changes: List<PlaylistChange>): List<CatalogCard> {
  val cards = remote.associateByTo(linkedMapOf(), CatalogCard::id)
  changes.forEach { change ->
    when (change.kind) {
      PlaylistMutation.CREATE -> {
        val id = change.playlistId
        if (id !in cards) {
          val created =
            CatalogCard(
              id,
              change.title.ifBlank { "Playlist" },
              if (id.startsWith("local:")) "On this device" else "Saving…",
              browseId = id,
              kind = "playlist",
            )
          val previous = cards.toMap()
          cards.clear()
          cards[id] = created
          cards.putAll(previous)
        }
      }
      PlaylistMutation.ADD,
      PlaylistMutation.REMOVE,
      PlaylistMutation.MOVE -> Unit
    }
  }
  return cards.values.toList()
}

fun mergeCollectionItems(
  remote: List<CollectionItem>,
  playlistId: String,
  changes: List<PlaylistChange>,
): List<CollectionItem> {
  val items = remote.toMutableList()
  changes
    .filter { it.playlistId == playlistId }
    .forEach { change ->
      when (change.kind) {
        PlaylistMutation.CREATE ->
          change.track
            ?.takeIf { it.isCatalogAudio }
            ?.let { track -> if (items.none { it.track.key == track.key }) items.add(0, CollectionItem(track)) }
        PlaylistMutation.ADD ->
          change.track
            ?.takeIf { it.isCatalogAudio }
            ?.let { track -> items.add(CollectionItem(track, change.setVideoId, change.itemId)) }
        PlaylistMutation.REMOVE -> {
          val index =
            items.indexOfFirst {
              (change.setVideoId != null && it.setVideoId == change.setVideoId) ||
                (change.itemId != null && it.itemId == change.itemId) ||
                (change.setVideoId == null &&
                  change.itemId == null &&
                  it.track.key == change.track?.key)
            }
          if (index >= 0) items.removeAt(index)
        }
        PlaylistMutation.MOVE -> {
          val from =
            items.indexOfFirst {
              (change.setVideoId != null && it.setVideoId == change.setVideoId) ||
                (change.itemId != null && it.itemId == change.itemId) ||
                (change.setVideoId == null &&
                  change.itemId == null &&
                  it.track.key == change.track?.key)
            }
          val target = change.toIndex ?: return@forEach
          if (from >= 0) {
            val item = items.removeAt(from)
            items.add(target.coerceIn(0, items.size), item)
          }
        }
      }
    }
  return items.toList()
}
