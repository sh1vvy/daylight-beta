// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next.playback

import androidx.media3.session.CommandButton
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.LARGE_ARTWORK_PX
import com.sh1vvy.daylight.next.ListeningService
import com.sh1vvy.daylight.next.artworkAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotificationPanelTest {
  @Test
  fun artworkAtUpgradesLowResThumbnailToHighResArtwork() {
    val lowRes = "https://lh3.googleusercontent.com/xyz=w120-h120-l90-rj"
    val upgraded = artworkAt(lowRes, LARGE_ARTWORK_PX)

    // Artwork URI sent to MediaSession & notification panel is upgraded to 1400px
    assertEquals("https://lh3.googleusercontent.com/xyz=w1400-h1400-l90-rj", upgraded)
  }

  @Test
  fun artworkAtLeavesNonGoogleHostsUntouched() {
    val apple = "https://is1-ssl.mzstatic.com/image/thumb/a/1200x1200bb.jpg"
    assertEquals(apple, artworkAt(apple, LARGE_ARTWORK_PX))
    assertEquals(null, artworkAt(null, LARGE_ARTWORK_PX))
  }

  @Test
  fun notificationButtonsIncludeUnfilledHeartWhenTrackNotLiked() {
    val track = Track("youtube", "abc", "Song Title", "Artist Name")
    val buttons = buildNotificationButtons(track, liked = false, stationId = null)

    assertEquals(1, buttons.size)
    val button = buttons[0]
    assertEquals(LIKE, button.sessionCommand?.customAction)
    assertEquals("Like", button.displayName)
    assertTrue(button.slots.contains(CommandButton.SLOT_BACK_SECONDARY))
  }

  @Test
  fun notificationButtonsIncludeFilledHeartWhenTrackLiked() {
    val track = Track("youtube", "abc", "Song Title", "Artist Name")
    val buttons = buildNotificationButtons(track, liked = true, stationId = null)

    assertEquals(1, buttons.size)
    val button = buttons[0]
    assertEquals(LIKE, button.sessionCommand?.customAction)
    assertEquals("Unlike", button.displayName)
    assertTrue(button.slots.contains(CommandButton.SLOT_BACK_SECONDARY))
  }

  @Test
  fun notificationButtonsIncludeDislikeWhenOnAirInDaylightFm() {
    val track = Track("youtube", "abc", "Song Title", "Artist Name")
    val buttons = buildNotificationButtons(track, liked = false, stationId = "pop")

    assertEquals(2, buttons.size)

    val like = buttons[0]
    assertEquals(LIKE, like.sessionCommand?.customAction)
    assertTrue(like.slots.contains(CommandButton.SLOT_BACK_SECONDARY))

    val dislike = buttons[1]
    assertEquals(ListeningService.DISLIKE, dislike.sessionCommand?.customAction)
    assertEquals("Never play on this station", dislike.displayName)
    assertTrue(dislike.slots.contains(CommandButton.SLOT_FORWARD_SECONDARY))
  }

  @Test
  fun notificationButtonsAreEmptyWithoutCurrentTrack() {
    val buttons = buildNotificationButtons(track = null, liked = false, stationId = null)
    assertTrue(buttons.isEmpty())
  }
}
