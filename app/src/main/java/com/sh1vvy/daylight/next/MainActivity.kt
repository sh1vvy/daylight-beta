// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sh1vvy.daylight.next.design.DaylightMode
import com.sh1vvy.daylight.next.jam.jamCode
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private lateinit var model: DaylightModel

  override fun onCreate(savedInstanceState: Bundle?) {
    // The splash is the white butterfly on black; the app's first frame is the same picture, and
    // the launch plays on from there (Dawn.kt).
    installSplashScreen().setOnExitAnimationListener { it.remove() }
    Dawn.launch(this, fresh = savedInstanceState == null)
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    WindowCompat.setDecorFitsSystemWindows(window, false)
    @Suppress("DEPRECATION")
    window.apply {
      statusBarColor = android.graphics.Color.TRANSPARENT
      navigationBarColor = android.graphics.Color.TRANSPARENT
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        isStatusBarContrastEnforced = false
        isNavigationBarContrastEnforced = false
      }
      if (android.os.Build.VERSION.SDK_INT >= 28) {
        attributes =
          attributes.apply {
            layoutInDisplayCutoutMode =
              if (android.os.Build.VERSION.SDK_INT >= 30)
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
              else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
          }
      }
    }
    model = ViewModelProvider(this)[DaylightModel::class.java]
    com.sh1vvy.daylight.next.design.Keepsake.load(this)
    com.sh1vvy.daylight.next.design.Keepsake.adopt(this, model::setTheme)
    com.sh1vvy.daylight.next.letter.Letter.load(this)
    takeSkyIntent(intent)
    if (savedInstanceState == null) {
      takeWidgetIntent(intent)
      takeJamInvite(intent)
      takeShareLink(intent)
      takeSharedPlaylist(intent)
      takeSpotifyCallback(intent)
    }
    setContent {
      val theme by model.theme.collectAsStateWithLifecycle()
      val onboarding by model.onboarding.collectAsStateWithLifecycle()
      val playerLight = model.playerStatusBarLight
      val skyLight = com.sh1vvy.daylight.next.design.DaylightSky.light
      SideEffect {
        // Light icons over the launch's black; the first open sits under the sky whatever the theme.
        val light = !Dawn.pending && if (onboarding) skyLight else lightTheme(theme, skyLight)
        applyBarStyle(playerLight ?: light, light)
      }
      DaylightAppScene(model)
    }
  }

  /** Dark bar icons on light themes; the Daylight theme is light or dark depending on the hour. */
  private fun lightTheme(theme: String, skyLight: Boolean) =
    when (DaylightMode.of(theme)) {
      DaylightMode.NIGHT -> false
      DaylightMode.DAYLIGHT, DaylightMode.KEEPSAKE -> skyLight
      else -> true
    }

  private fun applyBarStyle(statusLight: Boolean, navigationLight: Boolean) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = statusLight
      isAppearanceLightNavigationBars = navigationLight
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus && ::model.isInitialized) {
      // A dismissed platform popup can restore its previous bar appearance after this callback.
      // Apply the current screen style once the focus handoff has finished.
      window.decorView.post {
        if (hasWindowFocus() && !isDestroyed) {
          val skyLight = com.sh1vvy.daylight.next.design.DaylightSky.light
          val light = if (model.onboarding.value) skyLight else lightTheme(model.theme.value, skyLight)
          applyBarStyle(model.playerStatusBarLight ?: light, light)
        }
      }
    }
  }

  override fun onNewIntent(intent: android.content.Intent) {
    super.onNewIntent(intent)
    takeWidgetIntent(intent)
    takeJamInvite(intent)
    takeShareLink(intent)
    takeStationIntent(intent)
    takeSkyIntent(intent)
    takeSharedPlaylist(intent)
    takeSpotifyCallback(intent)
  }

  /** Spotify's sign-in coming back: daylight://spotify-callback?code=…&state=… */
  private fun takeSpotifyCallback(intent: android.content.Intent?) {
    val data = intent?.data ?: return
    if (intent.action == android.content.Intent.ACTION_VIEW && data.scheme == "daylight" && data.host == "spotify-callback") (application as DaylightApp).spotify.finish(data)
  }

  /** "Share → Daylight" from Spotify or Apple Music: a playlist link in the shared text. */
  private fun takeSharedPlaylist(intent: android.content.Intent?) {
    if (intent?.action != android.content.Intent.ACTION_SEND) return
    val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
    if (com.sh1vvy.daylight.core.ImportLinks.find(text) != null) model.importShared(text)
    else android.widget.Toast.makeText(this, "Daylight can import Spotify and Apple Music playlists", android.widget.Toast.LENGTH_SHORT).show()
  }

  /** daylight://jam/CODE or https://jam.streamdaylight.tech/j/CODE: opening the invite is the yes. */
  private fun takeJamInvite(intent: android.content.Intent?) {
    if (intent?.action != android.content.Intent.ACTION_VIEW) return
    jamCode(intent.data)?.let(model::joinJam)
  }

  /** streamdaylight.tech/s/{id} or /p/{id}, a song or playlist someone shared: opened here. */
  private fun takeShareLink(intent: android.content.Intent?) {
    if (intent?.action != android.content.Intent.ACTION_VIEW) return
    val data = intent.data ?: return
    com.sh1vvy.daylight.next.data.Shares.parse(data.scheme, data.host, data.path)?.let(model::openShared)
  }

  private fun takeWidgetIntent(intent: android.content.Intent?) {
    if (intent?.getBooleanExtra(OPEN_PLAYER, false) == true) model.playerRequest.value = true
  }

  // Debug builds only, until stations have a place in the app: adb … --es daylight.station day, or --es daylight.say "words"
  private fun takeStationIntent(intent: android.content.Intent?) {
    if (!BuildConfig.DEBUG) return
    intent?.getStringExtra("daylight.station")?.let(model::playStation)
    intent?.getStringExtra("daylight.say")?.let(model::say)
    // --es daylight.hostVoice eleven | phonon
    intent?.getStringExtra("daylight.hostVoice")?.let(model::setHostVoice)
    // --ez daylight.fmStock true: voice the stations' fixed lines to ship in the app (spends credits).
    if (intent?.getBooleanExtra("daylight.fmStock", false) == true) model.recordStationStock()
    // --ei daylight.tail 15: jump to 15 s before the song's end (testing the host's links).
    intent?.getIntExtra("daylight.tail", 0)?.takeIf { it > 0 }?.let { model.seekToTail(it * 1_000L) }
  }

  // Debug and preview builds: hold the sky in one weather and minute, to look at and measure it.
  // adb … --es daylight.sky rain --ef daylight.skyMinute 780; --es daylight.sky live lets go of both.
  private fun takeSkyIntent(intent: android.content.Intent?) {
    if (BuildConfig.BUILD_TYPE == "release") return
    val sky = com.sh1vvy.daylight.next.design.DaylightSky
    intent?.getStringExtra("daylight.sky")?.let { name ->
      sky.pinned = name != "live"
      if (name == "live") {
        model.weather.value?.let { sky.conditions = it.conditions }
        sky.pinnedMinute = null
      } else sky.conditions = com.sh1vvy.daylight.next.data.Conditions.entries.firstOrNull { it.name.equals(name, true) }
    }
    if (intent?.hasExtra("daylight.skyMinute") == true) sky.pinnedMinute = intent.getFloatExtra("daylight.skyMinute", -1f).takeIf { it >= 0f }
  }

  override fun onResume() {
    super.onResume()
    // Back from approving Daylight on Last.fm, if the sheet was closed by hand; and the history
    // import picks up again if leaving the screen cut it short.
    (application as DaylightApp).apply {
      lastFm.resumed()
      lastFmHistory.resumed()
      lastFmScrobbler.resumed()
      spotify.resumed()
      experience.importYouTubeHistory()
    }
    appUpdates?.opened(this)
  }

  override fun onStop() {
    model.checkpoint()
    Dawn.keep(this, model.experience.value)
    appUpdates?.left(this)
    super.onStop()
  }

  companion object {
    /** Extra on a widget's tap: open the player rather than just the app. */
    const val OPEN_PLAYER = "daylight.open-player"
  }
}
