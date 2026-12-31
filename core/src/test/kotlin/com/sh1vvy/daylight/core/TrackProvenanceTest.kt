// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.core

import kotlin.test.*
import org.junit.Test

class TrackProvenanceTest {
  @Test
  fun oldTrackMetadataIsNotProofOfCatalogAudio() {
    val unknown = Track("youtube", "abcdefghijk", "A song", "Artist")
    assertFalse(unknown.isCatalogAudio)
    val music = unknown.copy(provenance = TrackProvenance.MUSIC_CATALOG_AUDIO, albumId = "album")
    assertTrue(music.isCatalogAudio)
    assertEquals(unknown.key, music.key)
  }
}
