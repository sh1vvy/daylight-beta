// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.updates

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseTest {
  private val sha = "a".repeat(64)

  @Test
  fun readsLatestJson() {
    val r = Release.parse("""{"versionCode":512345,"versionName":"0.0.5.3","notes":["Lyrics scroll smoother",""],"size":4096,"sha256":"${sha.uppercase()}"}""")!!
    assertEquals(512345L, r.code)
    assertEquals("0.0.5.3", r.name)
    assertEquals(listOf("Lyrics scroll smoother"), r.notes)
    assertEquals(sha, r.sha256)
  }

  @Test
  fun refusesAnythingOff() {
    assertNull(Release.parse("not json"))
    assertNull(Release.parse("""{"versionCode":2,"versionName":"x","size":10,"sha256":"abc"}"""))
    assertNull(Release.parse("""{"versionCode":2,"versionName":"x","size":0,"sha256":"$sha"}"""))
    assertNull(Release.parse("""{"versionCode":0,"versionName":"x","size":10,"sha256":"$sha"}"""))
    assertNull(Release.parse("""{"versionName":"x","size":10,"sha256":"$sha"}"""))
  }
}
