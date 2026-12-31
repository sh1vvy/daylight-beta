// Copyright (C) 2026 sh1vvy. Original Daylight music-session migration.
package com.sh1vvy.daylight.next.playback

import com.sh1vvy.daylight.core.*

/** Retain occurrence identity; never apply a removed entry's position to another recording. */
internal fun verifiedMusicSession(
  saved: ListeningSession,
  confirmed: Map<String, Track>,
  allowFixture: Boolean,
): ListeningSession {
  val entries =
    saved.entries.mapNotNull { entry ->
      val track =
        entry.track.takeIf { it.isPlayableMusic || (allowFixture && it.provider == "fixture") }
          ?: confirmed[entry.track.key]?.takeIf(Track::isPlayableMusic)
      track?.let { entry.copy(track = it) }
    }
  if (entries.isEmpty()) return ListeningSession()
  val current =
    entries.find { it.id == saved.currentId }
      ?: saved.entries.drop(saved.currentIndex.coerceAtLeast(0)).firstNotNullOfOrNull { old ->
        entries.find { it.id == old.id }
      }
      ?: entries.last()
  val unchanged = current.id == saved.currentId && current.track.key == saved.current?.track?.key
  return ListeningSession(entries, current.id, if (unchanged) saved.positionMs else 0)
}

/**
 * Keep unverified occurrences durable while saving the visible queue's current recording/position.
 */
internal fun retainingPendingMusicSession(
  pending: ListeningSession,
  visible: ListeningSession,
  allowFixture: Boolean,
): ListeningSession {
  if (visible.entries.isEmpty()) return pending
  val current = visible.entries.associateBy(QueueEntry::id)
  val pendingIds = pending.entries.mapTo(hashSetOf(), QueueEntry::id)
  val entries =
    pending.entries.mapNotNull { previous ->
      current[previous.id]
        ?: previous.takeUnless {
          it.track.isPlayableMusic || (allowFixture && it.track.provider == "fixture")
        }
    } + visible.entries.filter { it.id !in pendingIds }
  return ListeningSession(entries, visible.currentId, visible.positionMs)
}

/** Canonicalized tracks retain their occurrence ID; unresolved occurrences remain retryable. */
internal fun pendingMusicSession(
  original: ListeningSession,
  visible: ListeningSession,
  allowFixture: Boolean,
): ListeningSession? =
  retainingPendingMusicSession(original, visible, allowFixture).takeIf { saved ->
    saved.entries.any {
      !it.track.isPlayableMusic && !(allowFixture && it.track.provider == "fixture")
    }
  }
