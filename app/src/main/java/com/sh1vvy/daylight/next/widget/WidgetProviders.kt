// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** Now playing: one widget that becomes small, wide or tall as it's resized. */
class NowPlayingWidget : AppWidgetProvider() {
  override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.refresh(context, goAsync())

  override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
    Widgets.refresh(context, goAsync())
}

/**
 * Sky: the sky as it is now. It redraws every quarter of an hour with a non-waking alarm, so the
 * colour keeps up with the day without ever waking the phone for it.
 */
class SkyWidget : AppWidgetProvider() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == TICK) Widgets.refresh(context, goAsync()) else super.onReceive(context, intent)
  }

  override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
    // Also after a reboot, which forgets alarms: setting it again replaces the old one.
    schedule(context)
    Widgets.refresh(context, goAsync())
  }

  override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
    Widgets.refresh(context, goAsync())

  override fun onDisabled(context: Context) {
    context.getSystemService(AlarmManager::class.java)?.cancel(tick(context))
  }

  private fun schedule(context: Context) {
    val quarter = 15 * 60 * 1000L
    val next = (System.currentTimeMillis() / quarter + 1) * quarter
    context.getSystemService(AlarmManager::class.java)?.setInexactRepeating(AlarmManager.RTC, next, quarter, tick(context))
  }

  private fun tick(context: Context) =
    PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, SkyWidget::class.java).setAction(TICK).setComponent(ComponentName(context, SkyWidget::class.java)),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

  private companion object {
    const val TICK = "com.sh1vvy.daylight.next.widget.SKY_TICK"
  }
}
