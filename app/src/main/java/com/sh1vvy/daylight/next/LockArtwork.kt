// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sh1vvy.daylight.next

import android.app.KeyguardManager
import android.app.WallpaperColors
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.ui.graphics.Color
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.data.WeatherSource
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.Sky
import com.sh1vvy.daylight.next.widget.WidgetSnapshot
import com.sh1vvy.daylight.next.widget.Widgets
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The lock screen, lit by what's playing: Daylight as a live wallpaper. Locked with a song
 * playing, it fills the screen with the album's motion cover (Apple's, where the album has one)
 * over its still cover; otherwise, and on the home screen, it's the sky as it is now. The system's
 * own lock-screen player stays on top for the controls.
 *
 * Everything is drawn by one GL renderer on its own thread, so the sky, the cover and the video
 * cross-fade into each other instead of swapping. Video decodes only while the lock screen is
 * actually showing; with the screen off, unlocked, on battery saver or with animation turned off,
 * nothing plays.
 */
class LockArtwork : WallpaperService() {
  override fun onCreateEngine(): Engine = LockEngine()

  private inner class LockEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val app = applicationContext as DaylightApp
    private val thread = HandlerThread("daylight-lock").apply { start() }
    private val handler = Handler(thread.looper)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val keyguard = getSystemService(KeyguardManager::class.java)
    private val power = getSystemService(PowerManager::class.java)
    private val widgetPrefs = getSharedPreferences("daylight-widgets", MODE_PRIVATE)
    private val prefs = LockArtworkSettings.prefs(this@LockArtwork)

    // What should show (main thread writes, GL thread reads).
    @Volatile private var visible = false
    @Volatile private var locked = true
    @Volatile private var track: Track? = null
    @Volatile private var playing = false

    // GL thread only.
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var flat = 0
    private var external = 0
    private var skyProgram = 0
    private var vao = 0
    private var cover = 0
    private var coverAspect = 1f
    private var oldCover = 0
    private var oldAspect = 1f
    private var videoTexture = 0
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var videoAspect = 1f
    private val videoMatrix = FloatArray(16)
    private var player: ExoPlayer? = null
    private var playerUrl: String? = null
    private var pendingUrl: String? = null
    private var videoReady = false

    // Fades (0..1), moved toward their targets each frame.
    private var art = 0f
    private var coverMix = 1f
    private var video = 0f
    private var lastFrame = 0L
    private var framePosted = false
    private val minuteTick = Runnable { drawSoon() }
    private var shownKey: String? = null
    private var shownCover: Bitmap? = null
    private var loading: Job? = null
    private var skyMinute = -1f
    private var sunrise = DaylightSky.sunrise
    private var sunset = DaylightSky.sunset

    private val screen =
      object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = recheck()
      }

    override fun onCreate(surfaceHolder: SurfaceHolder) {
      super.onCreate(surfaceHolder)
      registerReceiver(
        screen,
        IntentFilter().apply {
          addAction(Intent.ACTION_SCREEN_ON)
          addAction(Intent.ACTION_SCREEN_OFF)
          addAction(Intent.ACTION_USER_PRESENT)
          addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        },
      )
      widgetPrefs.registerOnSharedPreferenceChangeListener(this)
      prefs.registerOnSharedPreferenceChangeListener(this)
      readSnapshot()
      scope.launch {
        runCatching { WeatherSource(app, app.library).cached() }.getOrNull()?.let { w ->
          sunrise = w.sunrise ?: sunrise
          sunset = w.sunset ?: sunset
          skyMinute = -1f
          wake()
        }
      }
    }

    override fun onDestroy() {
      super.onDestroy()
      runCatching { unregisterReceiver(screen) }
      widgetPrefs.unregisterOnSharedPreferenceChangeListener(this)
      prefs.unregisterOnSharedPreferenceChangeListener(this)
      scope.cancel()
      handler.post {
        releasePlayer()
        releaseGl()
        thread.quitSafely()
      }
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
      if (p === widgetPrefs) readSnapshot() else recheck()
    }

    override fun onVisibilityChanged(visible: Boolean) {
      this.visible = visible
      recheck()
    }

    override fun onSurfaceCreated(holder: SurfaceHolder) {
      val s = holder.surface
      handler.post { surface = s }
    }

    override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
      handler.post {
        width = w
        height = h
        skyMinute = -1f
        drawSoon()
      }
    }

    override fun onSurfaceDestroyed(holder: SurfaceHolder) {
      // Wait for the GL thread to let go of the surface before the system takes it away.
      val done = java.util.concurrent.CountDownLatch(1)
      handler.post {
        destroyWindow()
        surface = null
        done.countDown()
      }
      done.await(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    @androidx.annotation.RequiresApi(27)
    override fun onComputeColors(): WallpaperColors? {
      shownCover?.takeIf { showingArt() }?.let { return runCatching { WallpaperColors.fromBitmap(it) }.getOrNull() }
      val g = Sky.gradientAt(Sky.minuteOf(LocalTime.now()), sunrise, sunset)
      fun c(x: Color) = android.graphics.Color.valueOf(x.red, x.green, x.blue)
      return WallpaperColors(c(g.middle), c(g.top), c(g.horizon))
    }

    // ——— What to show ———

    /** The listening service's latest state; positions are saved often, so only a new song or play/pause counts. */
    private fun readSnapshot() {
      val snapshot = WidgetSnapshot.load(this@LockArtwork)
      val nowPlaying = snapshot.playing && Widgets.serviceAlive
      if (snapshot.track?.key == track?.key && nowPlaying == playing) return
      track = snapshot.track
      playing = nowPlaying
      recheck()
    }

    /** The lock screen is showing (or the picker's preview is). */
    private fun onLockScreen() = isPreview || (locked && power.isInteractive)

    private fun showingArt() = LockArtworkSettings.enabled(prefs) && playing && track != null && (isPreview || locked)

    private fun animate() =
      LockArtworkSettings.animate(prefs) && !power.isPowerSaveMode && visible && onLockScreen() && showingArt()

    private fun recheck() {
      locked = keyguard.isKeyguardLocked
      val current = track
      if (showingArt() && current != null && current.key != shownKey) load(current)
      handler.post {
        updatePlayer()
        drawSoon()
      }
      val art = showingArt()
      if (art != colorsForArt) {
        colorsForArt = art
        if (Build.VERSION.SDK_INT >= 27) notifyColorsChanged()
      }
    }

    /** Whether the colours last given to the system were the cover's (they change only when that does). */
    private var colorsForArt = false

    /** The new song's still cover (cross-faded in) and its motion cover, looked up together. */
    private fun load(t: Track) {
      shownKey = t.key
      loading?.cancel()
      handler.post {
        pendingUrl = null
        updatePlayer()
      }
      loading =
        scope.launch {
          launch {
            val bitmap = coverBitmap(t) ?: return@launch
            shownCover = bitmap
            handler.post { upload(bitmap) }
            if (Build.VERSION.SDK_INT >= 27) notifyColorsChanged()
          }
          val url = runCatching { app.experience.motionArtwork(t) }.getOrNull()
          handler.post {
            pendingUrl = url
            updatePlayer()
          }
        }
    }

    private suspend fun coverBitmap(t: Track): Bitmap? {
      val url = artworkAt(t.artwork, LARGE_ARTWORK_PX) ?: return null
      return runCatching {
          SingletonImageLoader.get(app)
            .execute(ImageRequest.Builder(app).data(url).size(LARGE_ARTWORK_PX, LARGE_ARTWORK_PX).allowHardware(false).build())
            .image
            ?.toBitmap()
        }
        .getOrNull()
    }

    // ——— Video (GL thread) ———

    /**
     * Plays the motion cover only while it can be seen. A new song's video waits for the old one to
     * fade out, so one video never cuts into the next.
     */
    private fun updatePlayer() {
      if (playerUrl != null && playerUrl != pendingUrl) {
        if (video > 0f) return drawSoon() // The last song's video fades out first.
        releasePlayer()
      }
      val want = if (animate()) pendingUrl else null
      if (want == null) {
        if (showingArt()) player?.pause() else releasePlayer()
        return
      }
      if (playerUrl == want) return player?.play() ?: Unit
      if (!ensureGl()) return
      val p = player ?: makePlayer().also { player = it }
      videoReady = false
      playerUrl = want
      p.setMediaItem(MediaItem.Builder().setUri(want).setMimeType(MimeTypes.APPLICATION_M3U8).build())
      p.prepare()
      p.play()
    }

    private fun makePlayer(): ExoPlayer {
      val st = SurfaceTexture(videoTexture)
      st.setOnFrameAvailableListener({ drawSoon() }, handler)
      videoSurfaceTexture = st
      val vs = Surface(st)
      videoSurface = vs
      return ExoPlayer.Builder(app)
        .setLooper(thread.looper)
        .build()
        .apply {
          volume = 0f
          repeatMode = Player.REPEAT_MODE_ONE
          trackSelectionParameters =
            trackSelectionParameters
              .buildUpon()
              .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
              // Full screen from the first frame: adaptive selection starts low and a loop never earns its way up.
              .setMaxVideoSize(MAX_VIDEO_PX, MAX_VIDEO_PX)
              .setForceHighestSupportedBitrate(true)
              .build()
          setVideoSurface(vs)
          addListener(
            object : Player.Listener {
              override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) videoAspect = size.width * size.pixelWidthHeightRatio / size.height
              }

              override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w(TAG, "Motion cover failed", error)
              }

              override fun onRenderedFirstFrame() {
                videoReady = true
                drawSoon()
              }
            }
          )
        }
    }

    private fun releasePlayer() {
      player?.release()
      player = null
      playerUrl = null
      videoReady = false
      video = 0f
      videoSurface?.release()
      videoSurface = null
      videoSurfaceTexture?.release()
      videoSurfaceTexture = null
    }

    // ——— Drawing (GL thread) ———

    private fun wake() = handler.post { drawSoon() }

    private fun drawSoon() {
      if (framePosted) return
      framePosted = true
      handler.post(::frame)
    }

    private fun frame() {
      framePosted = false
      if (!visible || surface == null || width == 0) {
        // Hidden: jump straight to where things should be, so the next look starts there.
        art = if (showingArt() && cover != 0) 1f else 0f
        coverMix = 1f
        video = 0f
        lastFrame = 0L
        return
      }
      if (!ensureGl() || !ensureWindow()) return
      val now = SystemClock.uptimeMillis()
      val dt = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(1, 100).toFloat()
      lastFrame = now
      val step = dt / FADE_MS
      val artTarget = if (showingArt() && cover != 0) 1f else 0f
      val videoTarget = if (videoReady && animate() && playerUrl == pendingUrl && playerUrl != null) 1f else 0f
      art = toward(art, artTarget, step)
      coverMix = toward(coverMix, 1f, step)
      video = toward(video, videoTarget, step)
      if (videoTarget == 0f && video == 0f && playerUrl != null && playerUrl != pendingUrl) updatePlayer()

      videoSurfaceTexture?.let { st ->
        runCatching {
          st.updateTexImage()
          st.getTransformMatrix(videoMatrix)
        }
      }

      GLES30.glViewport(0, 0, width, height)
      GLES30.glDisable(GLES30.GL_BLEND)
      drawSky()
      GLES30.glEnable(GLES30.GL_BLEND)
      GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
      if (art > 0f) {
        if (oldCover != 0 && coverMix < 1f) drawFlat(oldCover, oldAspect, art)
        if (cover != 0) drawFlat(cover, coverAspect, art * ease(coverMix))
      }
      if (video > 0f && videoSurfaceTexture != null) drawVideo(art.coerceAtMost(ease(video)))
      EGL14.eglSwapBuffers(display, window)

      val moving = art != artTarget || coverMix < 1f || video != videoTarget
      if (moving) drawSoon() else lastFrame = 0L
      // The sky moves with the clock: once a minute is plenty.
      // One pending tick at most: every redraw replaces it rather than starting another chain.
      handler.removeCallbacks(minuteTick)
      if (!moving && art < 1f) handler.postDelayed(minuteTick, 60_000)
    }

    private fun drawSky() {
      val g = Sky.gradientAt(Sky.minuteOf(LocalTime.now()), sunrise, sunset)
      GLES30.glUseProgram(skyProgram)
      uniform(skyProgram, "top", g.top)
      uniform(skyProgram, "middle", g.middle)
      uniform(skyProgram, "horizon", g.horizon)
      GLES30.glBindVertexArray(vao)
      GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun drawFlat(texture: Int, aspect: Float, alpha: Float) {
      GLES30.glUseProgram(flat)
      GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
      GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
      crop(flat, aspect, alpha)
      GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun drawVideo(alpha: Float) {
      GLES30.glUseProgram(external)
      GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
      GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture)
      GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(external, "transform"), 1, false, videoMatrix, 0)
      crop(external, videoAspect, alpha)
      GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** Fills the screen with a picture of [aspect], cropping what doesn't fit (never stretching). */
    private fun crop(program: Int, aspect: Float, alpha: Float) {
      val screenAspect = width.toFloat() / height
      val sx = if (aspect > screenAspect) screenAspect / aspect else 1f
      val sy = if (aspect > screenAspect) 1f else aspect / screenAspect
      GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "scale"), sx, sy)
      GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "alpha"), alpha)
    }

    private fun upload(bitmap: Bitmap) {
      if (!ensureGl()) return
      // The shown cover becomes the old one and the new one fades in over it.
      if (oldCover != 0) GLES30.glDeleteTextures(1, intArrayOf(oldCover), 0)
      oldCover = cover
      oldAspect = coverAspect
      cover = texture(GLES30.GL_TEXTURE_2D)
      GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
      coverAspect = bitmap.width.toFloat() / bitmap.height
      coverMix = if (oldCover != 0 && art > 0f) 0f else 1f
      drawSoon()
    }

    // ——— GL plumbing ———

    private fun ensureGl(): Boolean {
      if (display != EGL14.EGL_NO_DISPLAY) return true
      return try {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes =
          intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 0,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
          )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0)
        config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT)
        // A tiny offscreen surface, so textures and the video can be set up before the window exists.
        val pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context))
        offscreen = pbuffer
        flat = program(VERTEX, FLAT_FS)
        external = program(VERTEX_VIDEO, VIDEO_FS)
        skyProgram = program(VERTEX_SKY, SKY_FS)
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glBindVertexArray(vao)
        videoTexture = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        true
      } catch (e: Throwable) {
        android.util.Log.w(TAG, "Lock screen renderer unavailable", e)
        false
      }
    }

    private var offscreen: EGLSurface = EGL14.EGL_NO_SURFACE

    private fun ensureWindow(): Boolean {
      if (window != EGL14.EGL_NO_SURFACE) return true
      val s = surface ?: return false
      window = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
      if (window == EGL14.EGL_NO_SURFACE) return false
      return EGL14.eglMakeCurrent(display, window, window, context)
    }

    private fun destroyWindow() {
      if (window == EGL14.EGL_NO_SURFACE) return
      EGL14.eglMakeCurrent(display, offscreen, offscreen, context)
      EGL14.eglDestroySurface(display, window)
      window = EGL14.EGL_NO_SURFACE
    }

    private fun releaseGl() {
      if (display == EGL14.EGL_NO_DISPLAY) return
      destroyWindow()
      EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
      if (offscreen != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, offscreen)
      EGL14.eglDestroyContext(display, context)
      EGL14.eglTerminate(display)
      display = EGL14.EGL_NO_DISPLAY
    }

    private fun texture(target: Int): Int {
      val ids = IntArray(1)
      GLES30.glGenTextures(1, ids, 0)
      GLES30.glBindTexture(target, ids[0])
      GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
      GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
      GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
      GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
      return ids[0]
    }

    private fun program(vertex: String, fragment: String): Int {
      fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "compile: ${GLES30.glGetShaderInfoLog(shader)}" }
        return shader
      }
      val id = GLES30.glCreateProgram()
      GLES30.glAttachShader(id, compile(GLES30.GL_VERTEX_SHADER, vertex))
      GLES30.glAttachShader(id, compile(GLES30.GL_FRAGMENT_SHADER, fragment))
      GLES30.glLinkProgram(id)
      val ok = IntArray(1)
      GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
      check(ok[0] != 0) { "link: ${GLES30.glGetProgramInfoLog(id)}" }
      return id
    }

    private fun uniform(program: Int, name: String, c: Color) = GLES30.glUniform3f(GLES30.glGetUniformLocation(program, name), c.red, c.green, c.blue)
  }

  private companion object {
    /** The light token: artwork changes cross-fade over 450 ms. */
    const val FADE_MS = 450f
    const val MAX_VIDEO_PX = 2048
    const val TAG = "DaylightLock"

    fun toward(value: Float, target: Float, step: Float) =
      if (value < target) (value + step).coerceAtMost(target) else (value - step).coerceAtLeast(target)

    fun ease(t: Float) = 1f - (1f - t) * (1f - t)

    // One triangle covering the screen; uv runs 0..1 over it, top-down.
    const val VERTEX_SKY =
      """#version 300 es
      out vec2 uv;
      void main() {
        vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
        uv = vec2(p.x, 1.0 - p.y);
        gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
      }"""

    const val VERTEX =
      """#version 300 es
      uniform vec2 scale;
      out vec2 uv;
      out float fromTop;
      void main() {
        vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
        vec2 screen = vec2(p.x, 1.0 - p.y);
        fromTop = screen.y;
        uv = (screen - 0.5) * scale + 0.5;
        gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
      }"""

    const val VERTEX_VIDEO =
      """#version 300 es
      uniform vec2 scale;
      uniform mat4 transform;
      out vec2 uv;
      out float fromTop;
      void main() {
        vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
        vec2 screen = vec2(p.x, 1.0 - p.y);
        fromTop = screen.y;
        vec2 c = (screen - 0.5) * scale + 0.5;
        // SurfaceTexture's frames are bottom-up.
        uv = (transform * vec4(c.x, 1.0 - c.y, 0.0, 1.0)).xy;
        gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
      }"""

    // A soft shade under the clock and the controls, feathered to nothing: no edge where it ends.
    const val SHADE =
      """
      float shade(float y) {
        float top = 1.0 - 0.28 * (1.0 - smoothstep(0.0, 0.32, y));
        float bottom = 1.0 - 0.38 * smoothstep(0.62, 1.0, y);
        return top * bottom;
      }"""

    const val FLAT_FS =
      """#version 300 es
      precision mediump float;
      uniform sampler2D image;
      uniform float alpha;
      in vec2 uv;
      in float fromTop;
      out vec4 colour;
      $SHADE
      void main() { colour = vec4(texture(image, uv).rgb * shade(fromTop), alpha); }"""

    const val VIDEO_FS =
      """#version 300 es
      #extension GL_OES_EGL_image_external_essl3 : require
      precision mediump float;
      uniform samplerExternalOES image;
      uniform float alpha;
      in vec2 uv;
      in float fromTop;
      out vec4 colour;
      $SHADE
      void main() { colour = vec4(texture(image, uv).rgb * shade(fromTop), alpha); }"""

    const val SKY_FS =
      """#version 300 es
      precision mediump float;
      uniform vec3 top;
      uniform vec3 middle;
      uniform vec3 horizon;
      in vec2 uv;
      out vec4 colour;
      void main() {
        float y = uv.y;
        vec3 c = y < 0.55 ? mix(top, middle, smoothstep(0.0, 0.55, y)) : mix(middle, horizon, smoothstep(0.55, 1.0, y));
        // A whisper of grain so the gradient never bands.
        float n = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
        colour = vec4(c + n / 255.0, 1.0);
      }"""
  }
}

/** The lock-screen artwork's own settings: on/off, and whether the motion cover plays. */
internal object LockArtworkSettings {
  fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("daylight-lock", Context.MODE_PRIVATE)

  fun enabled(p: SharedPreferences) = p.getBoolean("enabled", true)

  fun animate(p: SharedPreferences) = p.getBoolean("animate", true)

  fun setAnimate(context: Context, on: Boolean) = prefs(context).edit().putBoolean("animate", on).apply()

  /** Whether Daylight is the wallpaper now. */
  fun isSet(context: Context): Boolean =
    android.app.WallpaperManager.getInstance(context).wallpaperInfo?.packageName == context.packageName

  /** The system's live-wallpaper picker, opened on Daylight. */
  fun picker(context: Context): Intent =
    Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
      .putExtra(android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(context, LockArtwork::class.java))
}
