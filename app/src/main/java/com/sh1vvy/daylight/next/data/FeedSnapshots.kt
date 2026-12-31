// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.HomeFeed
import com.sh1vvy.daylight.core.HomeSection
import com.sh1vvy.daylight.home.HomeSnapshot
import com.sh1vvy.daylight.library.SnapshotCodec
import com.sh1vvy.daylight.youtube.CatalogJson

/** A Home or Discover feed on disk: when it was last confirmed online, then the feed itself. */
internal object FeedSnapshotCodec : SnapshotCodec<HomeSnapshot<HomeSection>> {
  // v2: album tiles read as albums, not as their first song (older feeds stored them as songs).
  private const val VERSION = "feed-v2"

  override fun encode(value: HomeSnapshot<HomeSection>): ByteArray =
    "$VERSION\n${value.checkedAt}\n${CatalogJson.encodeHome(HomeFeed(sections(value)))}"
      .toByteArray(Charsets.UTF_8)

  override fun decode(bytes: ByteArray): HomeSnapshot<HomeSection> {
    val lines = bytes.toString(Charsets.UTF_8).split('\n', limit = 3)
    require(lines.size == 3 && lines[0] == VERSION) { "Unknown feed snapshot" }
    val checkedAt = requireNotNull(lines[1].toLongOrNull()) { "Damaged feed snapshot" }
    // The cache discards entries that fail with argument/state errors; parser errors join them.
    val feed =
      try {
        CatalogJson.decodeHome(lines[2])
      } catch (damaged: Exception) {
        throw IllegalArgumentException("Damaged feed snapshot", damaged)
      }
    return HomeSnapshot(feed.sections, null, emptyList(), checkedAt)
  }

  override fun weight(value: HomeSnapshot<HomeSection>): Int = sections(value).sumOf { it.cards.size }

  /** Feeds are single-page; anything appended later is kept in order. */
  fun sections(value: HomeSnapshot<HomeSection>): List<HomeSection> =
    listOfNotNull(value.recent) + value.primary + value.extras.flatten() + value.tail
}
