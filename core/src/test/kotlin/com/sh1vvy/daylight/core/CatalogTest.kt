// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class CatalogTest {
  private fun track(id: String) = Track("youtube", id, id, "Artist")

  @Test
  fun pendingUnlikeAndNewLikeWinOverStaleRemoteLibrary() {
    val first = track("one")
    val second = track("two")
    val third = track("three")
    assertEquals(
      listOf(third, second),
      mergeLikes(
        listOf(first, second),
        listOf(LikeChange(first, false, "a"), LikeChange(third, true, "b")),
      ),
    )
  }

  @Test
  fun picksMixLocalAndProviderTracksWithoutDuplicateIdentity() {
    val local = (1..20).map { track("local$it") }
    val fresh = (1..20).map { track("fresh$it") }
    val home =
      HomeFeed(
        listOf(
          HomeSection(
            "one",
            "For you",
            (listOf(local.first()) + fresh).map { CatalogCard(it.key, it.title, track = it) },
          )
        )
      )
    val picks = listeningPicks(local, listOf(local.last()), home)
    assertEquals(12, picks.size)
    assertEquals(12, picks.map { it.key }.distinct().size)
    assertTrue(picks.any { it.key.startsWith("youtube:fresh") })
    assertEquals(local.last(), picks.first())
  }

  @Test
  fun playlistEditPlanRenamesRemovesAndMovesFewestRows() {
    val rows = ('a'..'e').map { CollectionItem(Track("youtube", "song${it}00000", "$it", "Artist"), setVideoId = "set-$it") }
    val (a, b, c, d, e) = rows
    // Moving one row to the end is one move, not four.
    val plan = planPlaylistEdits("Old", rows, " New ", listOf(b, d, e, a))
    assertEquals(
      listOf(PlaylistEdit.Rename("New"), PlaylistEdit.Remove(c), PlaylistEdit.Move(a, null, 3)),
      plan,
    )
    assertEquals(emptyList(), planPlaylistEdits("Same", rows, "Same", rows))
    assertEquals(emptyList(), planPlaylistEdits("Same", rows, "  ", rows))
  }

  @Test
  fun playlistEditPlanReachesTheNewOrderByIndexAndBySuccessor() {
    val random = kotlin.random.Random(7)
    val rows = (0 until 12).map { CollectionItem(Track("youtube", "song${it.toString().padStart(7, '0')}", "$it", "Artist"), setVideoId = "set-$it") }
    repeat(300) {
      val after = rows.shuffled(random).take(random.nextInt(rows.size + 1))
      val plan = planPlaylistEdits("t", rows, "t", after)
      val byIndex = rows.toMutableList()
      val bySuccessor = rows.toMutableList()
      plan.forEach { edit ->
        when (edit) {
          is PlaylistEdit.Remove -> { byIndex.remove(edit.item); bySuccessor.remove(edit.item) }
          is PlaylistEdit.Move -> {
            byIndex.remove(edit.item)
            byIndex.add(edit.position, edit.item)
            bySuccessor.remove(edit.item)
            bySuccessor.add(edit.successor?.let(bySuccessor::indexOf) ?: bySuccessor.size, edit.item)
          }
          is PlaylistEdit.Rename -> Unit
        }
      }
      assertEquals(after, byIndex)
      assertEquals(after, bySuccessor)
    }
  }

  @Test
  fun pendingPlaylistCreateAddRemoveAndMoveWinOverARemoteSnapshot() {
    val song = Track("youtube", "abcdefghijk", "Song", "Artist", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val extra = Track("youtube", "lmnopqrstuv", "Extra", "Artist", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val created = PlaylistChange("r1", PlaylistMutation.CREATE, pendingPlaylistId("r1"), "Late night")
    val cards =
      mergePlaylistCards(
        listOf(CatalogCard("VLone", "One playlist", browseId = "VLone")),
        listOf(created),
      )
    assertEquals(listOf(pendingPlaylistId("r1"), "VLone"), cards.map(CatalogCard::id))
    val items =
      mergeCollectionItems(
        listOf(CollectionItem(song, "set-a")),
        pendingPlaylistId("r1"),
        listOf(
          PlaylistChange("r2", PlaylistMutation.ADD, pendingPlaylistId("r1"), track = extra),
          PlaylistChange(
            "r3",
            PlaylistMutation.MOVE,
            pendingPlaylistId("r1"),
            track = extra,
            toIndex = 0,
          ),
          PlaylistChange(
            "r4",
            PlaylistMutation.REMOVE,
            pendingPlaylistId("r1"),
            track = song,
            setVideoId = "set-a",
          ),
        ),
      )
    assertEquals(listOf(extra.key), items.map { it.track.key })
  }

  @Test
  fun mixKeepsFamiliarSongsAlongsideDiscoveryAndHasBoundedUniqueEntries() {
    val familiar = (1..100).map { track("known$it") }
    val fresh = (1..100).map { track("new$it") }
    val mixed = mixQueue(familiar, fresh)
    assertEquals(25, mixed.size)
    assertEquals(listOf(familiar[0], familiar[1], fresh[0]), mixed.take(3))
    assertEquals(mixed.size, mixed.distinctBy(Track::key).size)
  }

  @Test
  fun favouriteArtistIsTheLeadCreditPlayedMostAndNeedsThreeSongs() {
    fun song(id: String, artist: String) = Track("youtube", id, id, artist, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val history =
      listOf(
        song("a", "Olivia Rodrigo"),
        song("b", "Taylor Swift, Ed Sheeran"),
        song("c", "Olivia Rodrigo & Chappell Roan"),
        song("d", "Taylor Swift"),
        song("e", "Olivia Rodrigo"),
      )
    assertEquals("Olivia Rodrigo", favouriteArtist(history))
    assertNull(favouriteArtist(history.take(2)))
  }
}
