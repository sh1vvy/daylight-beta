// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** YouTube Music history in the play log: never doubled, never sent to Last.fm. */
@RunWith(AndroidJUnit4::class)
class ImportedPlaysTest {
  private fun song(id: String) = Track("youtube", id.padEnd(11, 'x'), "Song $id", "Artist", durationMs = 200_000, provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)

  @Test
  fun importedPlaysAreDedupedAndNeverScrobbled() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "imported-${System.nanoTime()}.db"
    val store = LibraryStore(context, name)
    try {
      val scope = "youtube:me"
      val now = System.currentTimeMillis()
      val day = 24 * 60 * 60_000L
      // Played here today, heard long enough to count.
      val row = store.recordListen(scope, song("a"))
      store.heardFor(row, 200_000)
      val today = now - 60_000
      val plays =
        listOf(
          // Already played here inside the stretch: left out.
          ImportedPlay(song("a"), today - 1_000, PlayOrigin.YOUTUBE_DAY, now - day, now + 1),
          ImportedPlay(song("b"), today - 2_000, PlayOrigin.YOUTUBE_DAY, now - day, now + 1),
          ImportedPlay(song("c"), now - 3 * day, PlayOrigin.YOUTUBE_WEEK, now - 5 * day, now - 2 * day),
        )
      assertEquals(2, store.importPlays(scope, plays))
      // A second run brings nothing twice.
      assertEquals(0, store.importPlays(scope, plays))

      val listens = store.listens(scope)
      assertEquals(3, listens.size)
      assertFalse(listens.single { it.track.sourceId.startsWith("a") }.outside)
      val c = listens.single { it.track.sourceId.startsWith("c") }
      assertTrue(c.outside)
      assertEquals(TimePrecision.WEEK, c.precision)

      // Only the play made here is waiting for Last.fm, even when nothing about the rest is known.
      assertEquals(listOf(song("a").key), store.unsentPlays(100).map { it.track.key })
      store.settleUnknownPlays(0)
      assertEquals(listOf(song("a").key), store.unsentPlays(100).map { it.track.key })
      assertEquals(2, store.lastFmTally()[LastFmSent.NEVER])
    } finally {
      store.close()
      context.deleteDatabase(name)
    }
  }
}
