// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.next.data.KeyCheck.Answer
import kotlin.test.Test
import kotlin.test.assertEquals

class KeyCheckTest {
  @Test
  fun onlyARefusalIsARefusal() {
    assertEquals(Answer.WORKS, KeyCheck.answer(200, ""))
    assertEquals(Answer.REFUSED, KeyCheck.answer(400, "API key not valid"))
    assertEquals(Answer.REFUSED, KeyCheck.answer(401, "invalid_api_key"))
    assertEquals(Answer.UNKNOWN, KeyCheck.answer(429, ""))
    assertEquals(Answer.UNKNOWN, KeyCheck.answer(503, ""))
  }

  @Test
  fun aSpeechOnlyElevenLabsKeyWorks() {
    assertEquals(Answer.WORKS, KeyCheck.answer(401, """{"detail":{"status":"missing_permissions"}}"""))
  }
}
