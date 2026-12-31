// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.home.HomeSnapshot
import com.sh1vvy.daylight.library.SnapshotCache
import com.sh1vvy.daylight.library.SnapshotKey
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class FeedSnapshotCodecTest {
  private val song =
    Track(
      "youtube",
      "a1",
      "Song",
      "Artist",
      "https://music.invalid/a1",
      provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
    )
  private val feed =
    HomeSnapshot(
      listOf(
        HomeSection("quick", "Quick picks", listOf(CatalogCard(song.key, "Song", track = song, kind = "song"))),
        HomeSection("mixes", "Mixed for you", listOf(CatalogCard("RDAMX", "My Mix", browseId = "VLRDAMX"))),
      ),
      null,
      emptyList(),
      checkedAt = 1_234,
    )

  @Test
  fun feedSurvivesARestartPerAccount() = runBlocking {
    val directory = Files.createTempDirectory("feeds").toFile()
    try {
      SnapshotCache(directory, FeedSnapshotCodec).write(SnapshotKey("youtube:me", "home"), feed)
      val reopened = SnapshotCache(directory, FeedSnapshotCodec)
      val restored = reopened.read(SnapshotKey("youtube:me", "home"))
      assertEquals(feed.primary, restored?.primary)
      assertEquals(1_234, restored?.checkedAt)
      assertNull(reopened.read(SnapshotKey("guest", "home")))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun damagedPayloadIsRejectedAsAnArgumentError() {
    assertFailsWith<IllegalArgumentException> { FeedSnapshotCodec.decode("feed-v1\n5\n{".toByteArray()) }
    assertFailsWith<IllegalArgumentException> { FeedSnapshotCodec.decode("other\n5\n{}".toByteArray()) }
  }
}
