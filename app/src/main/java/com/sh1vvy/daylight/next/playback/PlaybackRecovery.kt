// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import androidx.media3.common.PlaybackException

/** What to do when a song fails to play, so one bad stream never stops the music. */
internal enum class Recovery {
  /** Ask for the same song again; its stream link is looked up afresh. */
  RETRY,
  /** Move on to the next song. */
  SKIP,
  /** Stay put and say so: tapping Play tries again. */
  STOP,
}

internal object PlaybackRecovery {
  /** Songs skipped one after another before it stops, so a lost connection can't empty the queue. */
  const val MAX_SKIPS = 3

  fun next(errorCode: Int, retried: Boolean, skipped: Int, hasNext: Boolean): Recovery =
    when {
      // Nothing is wrong with the song: skipping it would only lose the queue. Wait for a signal.
      errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> Recovery.STOP
      !retried -> Recovery.RETRY
      hasNext && skipped < MAX_SKIPS -> Recovery.SKIP
      else -> Recovery.STOP
    }
}
