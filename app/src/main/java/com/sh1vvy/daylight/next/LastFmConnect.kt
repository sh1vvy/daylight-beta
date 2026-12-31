// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.design.AppFont
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.Space
import com.sh1vvy.daylight.next.design.pressable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.data.LastFmState
import com.sh1vvy.daylight.next.design.LocalDaylightColors

/**
 * Last.fm's approval page in the user's own browser (already signed in to Last.fm; passwords never
 * pass through Daylight), as a tall sheet over Daylight. Daylight stays visible under it, which
 * matters: Android cuts a background app's network after a few seconds, and Daylight has to keep
 * asking Last.fm whether the user has approved. A partial tab needs a bound Custom Tabs session;
 * without one (another browser, or binding fails) it opens full height, and closing it finishes.
 */
internal fun openSignIn(context: Context, url: String) {
  val uri = Uri.parse(url)
  val app = context.applicationContext as DaylightApp
  fun full() {
    runCatching { CustomTabsIntent.Builder().setShowTitle(true).setShareState(CustomTabsIntent.SHARE_STATE_OFF).build().launchUrl(context, uri) }
      .onFailure { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
  }
  val browser = CustomTabsClient.getPackageName(context, null)
  val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull()
  android.util.Log.i("LastFm", "sign-in: browser=$browser activity=${activity != null}")
  if (browser == null || activity == null) return full()
  val connection =
    object : CustomTabsServiceConnection() {
      override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
        val session = client.newSession(null)
        android.util.Log.i("LastFm", "sign-in: session=${session != null}")
        if (session == null) return full()
        val height = (context.resources.displayMetrics.heightPixels * .88f).toInt()
        // Chrome draws a partial tab for a bound session, or when started for a result; both here.
        runCatching {
            val tab =
              CustomTabsIntent.Builder(session)
                .setInitialActivityHeightPx(height, CustomTabsIntent.ACTIVITY_HEIGHT_FIXED)
                .setToolbarCornerRadiusDp(16)
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                .build()
            tab.intent.data = uri
            activity.startActivityForResult(tab.intent, SIGN_IN_TAB)
          }
          .onFailure {
            android.util.Log.w("LastFm", "sign-in: partial tab failed: $it")
            full()
          }
      }

      override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
  if (!CustomTabsClient.bindCustomTabsService(app, browser, connection)) {
    android.util.Log.i("LastFm", "sign-in: bind failed")
    return full()
  }
  // The session lives as long as the sign-in does.
  app.applicationScope.launch {
    app.lastFm.state.first { it != LastFmState.Waiting }
    runCatching { app.unbindService(connection) }
  }
}

private const val SIGN_IN_TAB = 0x1f4

/** The account menu's Spotify tile: connect (to import your own playlists in full), or disconnect. */
@Composable
internal fun SpotifyTile(modifier: androidx.compose.ui.Modifier, onDone: () -> Unit) {
  val context = LocalContext.current
  val account = (context.applicationContext as DaylightApp).spotify
  val state by account.state.collectAsStateWithLifecycle()
  when (state) {
    com.sh1vvy.daylight.next.data.SpotifyState.Unavailable -> Unit
    com.sh1vvy.daylight.next.data.SpotifyState.Off, com.sh1vvy.daylight.next.data.SpotifyState.Waiting ->
      PageTile(if (state == com.sh1vvy.daylight.next.data.SpotifyState.Waiting) "Connecting…" else "Spotify", Icons.Rounded.LibraryMusic, state == com.sh1vvy.daylight.next.data.SpotifyState.Off, modifier) {
        onDone()
        account.connect { url -> openSignIn(context, url) }
      }
    is com.sh1vvy.daylight.next.data.SpotifyState.Connected ->
      PageTile("Disconnect", Icons.Rounded.LibraryMusic, modifier = modifier) {
        onDone()
        account.disconnect()
      }
  }
}

/**
 * History's quiet offer to bring in a Last.fm history, under the Replay row: the way most people
 * find Last.fm. Only while not connected, and gone for good once dismissed. Once connected it folds
 * away and the Replay row above it takes over ("Building from Last.fm · N%").
 */
@Composable
internal fun LastFmOffer() {
  val context = LocalContext.current
  val app = context.applicationContext as DaylightApp
  val c = LocalDaylightColors.current
  val scope = rememberCoroutineScope()
  val state by app.lastFm.state.collectAsStateWithLifecycle()
  // Unknown until read, so a dismissed offer never flashes in.
  var dismissed by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(Unit) { dismissed = runCatching { app.library.setting(OFFER_DISMISSED) != null }.getOrDefault(false) }
  val waiting = state == LastFmState.Waiting
  AnimatedVisibility(
    dismissed == false && (state == LastFmState.Off || waiting),
    enter = fadeIn() + expandVertically(),
    exit = fadeOut() + shrinkVertically(),
  ) {
    Row(
      Modifier.fillMaxWidth()
        .pressable(enabled = !waiting, onClickLabel = "Connect Last.fm") { app.lastFm.connect { url -> openSignIn(context, url) } }
        .padding(start = Space.page, end = 8.dp, top = 6.dp, bottom = 6.dp)
        .testTag("history-lastfm"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.size(40.dp).clip(DaylightShape.Sun).background(c.surface), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Equalizer, null, Modifier.size(20.dp), tint = c.text)
      }
      Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
        Text("Bring in your Last.fm history", style = OfferWords.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text)
        if (waiting)
          Text("Waiting for Last.fm…", Modifier.padding(top = 2.dp), style = OfferWords.copy(fontSize = 13.sp, lineHeight = 18.sp), color = c.muted)
      }
      Box(
        Modifier.size(48.dp).pressable(onClickLabel = "Not now") {
          dismissed = true
          scope.launch { runCatching { app.library.setting(OFFER_DISMISSED, "1") } }
        },
        contentAlignment = Alignment.Center,
      ) {
        Icon(Icons.Rounded.Close, "Not now", Modifier.size(20.dp), tint = c.muted)
      }
    }
  }
}

private const val OFFER_DISMISSED = "lastfm-offer-dismissed"
private val OfferWords get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)
