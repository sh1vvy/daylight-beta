// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sh1vvy.daylight.next.DaylightApp
import java.util.concurrent.TimeUnit

/**
 * Last.fm's work while Daylight isn't on screen (Android cuts a background app's network, but a
 * scheduled job gets it): sends scrobbles that are waiting, then a share of the history import.
 * Only with a network and a battery that isn't low. While the import isn't done it comes back
 * every [REST_MINUTES]; a long history (100k scrobbles) finishes within hours.
 */
class LastFmWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = applicationContext as DaylightApp
    if (app.lastFm.session() == null) return Result.success()
    val sent = app.lastFmScrobbler.send()
    val imported = app.lastFmHistory.runInBackground()
    if (!imported) schedule(applicationContext, REST_MINUTES)
    return if (sent) Result.success() else Result.retry()
  }

  companion object {
    private const val NOW = "lastfm"
    private const val NEXT = "lastfm-next"
    private const val REST_MINUTES = 20L

    /** Runs as soon as there's a network (or after [delayMinutes]). */
    fun schedule(context: Context, delayMinutes: Long = 0) {
      val request =
        OneTimeWorkRequestBuilder<LastFmWork>()
          .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
          .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
          .build()
      // The next turn queues behind the one running (which may be the one asking); asking now keeps a
      // turn already waiting.
      WorkManager.getInstance(context).enqueueUniqueWork(if (delayMinutes > 0) NEXT else NOW, if (delayMinutes > 0) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request)
    }
  }
}
