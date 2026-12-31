// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

/**
 * Runs the music site's own player script to unscramble Premium stream URLs: the `s` signature and
 * the `n` parameter that googlevideo throttles without. The JavaScript engine is the app's.
 */
interface StreamSolver {
  /**
   * The signature timestamp the player request has to name, read from the player script at [path]
   * (the solver's own copy, or [source]). Cheap: nothing runs yet.
   */
  suspend fun timestamp(path: String, source: suspend () -> String): Int

  /** Loads the player script at [path], after [timestamp], so [solve] can use it. The slow part. */
  suspend fun prepare(path: String)

  /** [signature] and [n] unscrambled by the player at [path]; null for one not asked. */
  suspend fun solve(path: String, signature: String?, n: String?): Solved

  data class Solved(val signature: String?, val n: String?)

  companion object {
    fun signatureTimestamp(player: String): Int? =
      Regex("signatureTimestamp:(\\d+)").find(player)?.groupValues?.get(1)?.toIntOrNull()
  }
}
