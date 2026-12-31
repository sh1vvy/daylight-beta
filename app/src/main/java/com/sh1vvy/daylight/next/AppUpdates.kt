// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.app.Activity
import androidx.compose.runtime.Composable

/** The builds that keep themselves current (signed releases, see UPDATE_CHANNEL); null in one built from source. */
internal val appUpdates: AppUpdates? =
  if (BuildConfig.UPDATE_CHANNEL.isNotEmpty()) com.sh1vvy.daylight.next.updates.Updates else null

/** How a build updates itself, and what it shows while it does (see updates/Updates.kt). */
internal interface AppUpdates {
  /** The app's process started. */
  fun started(app: DaylightApp)
  /** Daylight came to the front. */
  fun opened(activity: Activity)
  /** Daylight went out of sight. */
  fun left(activity: Activity)
  /** The sheet offering a downloaded update, over everything; nothing when there's none to offer. */
  @Composable fun Offer()
  /** A quiet line under the version in Settings: downloading, or ready to install. */
  @Composable fun SettingsLine()
}
