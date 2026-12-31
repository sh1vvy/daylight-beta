// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import com.sh1vvy.daylight.next.auth.MusicWebPolicy
import kotlin.test.*

class MusicWebPolicyTest {
  @Test
  fun googlesOwnSignInHopsAreAllowed() {
    listOf(
        "https://accounts.google.com/v3/signin/challenge/pwd",
        "https://accounts.youtube.com/accounts/SetSID?ssdc=1",
        "https://accounts.google.co.in/accounts/SetSID",
        "https://accounts.google.com.au/accounts/SetSID",
        "https://www.youtube.com/channel_switcher",
        "https://music.youtube.com/",
        "https://consent.youtube.com/m",
      )
      .forEach { assertTrue(MusicWebPolicy.trusted(it), it) }
  }

  @Test
  fun lookalikesAndPlainHttpAreRefused() {
    listOf(
        "https://music.youtube.com.example.net/",
        "https://evilyoutube.com/",
        "https://accounts.google.evil.io/",
        "http://accounts.google.com/",
        "https://user@accounts.google.com/",
        "https://accounts.google.com:8443/",
      )
      .forEach { assertFalse(MusicWebPolicy.trusted(it), it) }
  }
}
