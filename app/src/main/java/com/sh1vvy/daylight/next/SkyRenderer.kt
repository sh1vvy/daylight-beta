// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.sh1vvy.daylight.next.data.Conditions
import com.sh1vvy.daylight.next.design.DaylightSky
import com.sh1vvy.daylight.next.design.Sky
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** What the sky shows, as Compose sees it; handed to the sky's own thread whenever it changes. */
internal data class SkyInput(
  val minute: Float,
  val sunrise: Int,
  val sunset: Int,
  val conditions: Conditions?,
  val reduced: Boolean,
  val visible: Boolean,
)

/**
 * The sky's renderer: its own thread, its own GL context, its own vsync, drawing into a
 * SurfaceView behind the app. Nothing the UI thread does can stall it, and it costs the UI nothing.
 *
 * Each layer runs at the rate it needs (the screen's refresh is never the target):
 * - the sky (gradient, sun, moon's glow, clouds, fog) at half resolution: 30 fps while clouds
 *   drift or the theme glides, 15 for twinkling stars alone, and otherwise only when something
 *   changes;
 * - rain and snow at 60;
 * and the screen is composed at the fastest of them. Between frames the thread sleeps rather
 * than waking every vsync. A warm phone or battery saver halves the rain and snow; a severely
 * hot one the clouds too; a critically hot one keeps only a still sky. Hidden, paused or
 * covered, it draws nothing at all.
 *
 * It never tells the system its frame rate (Surface.setFrameRate): Samsung takes that as the
 * whole display's rate and drops the panel to 24 Hz under a cloudy sky, so all of Home moves at
 * 24 until a touch pulls it back up.
 */
internal class SkyRenderer(context: Context, private val onFailure: () -> Unit) : SurfaceHolder.Callback, Choreographer.FrameCallback {
  private val app = context.applicationContext
  private val power = app.getSystemService(PowerManager::class.java)
  private val thread = HandlerThread("daylight-sky").apply { start() }
  private val handler = Handler(thread.looper)
  private lateinit var choreographer: Choreographer

  @Volatile var input = SkyInput(0f, 6 * 60, 18 * 60, null, false, true)
    set(value) {
      field = value
      handler.post(::wake)
    }

  @Volatile var resumed = false
    set(value) {
      field = value
      handler.post(::wake)
    }

  /** Where the surface sits in the window, so the ledges (window coordinates) land on it. */
  @Volatile var origin = floatArrayOf(0f, 0f)

  @Volatile private var thermal = 0
  // (Android 10+; created only there, since the listener type doesn't exist before.)
  private val thermalListener: Any? =
    if (android.os.Build.VERSION.SDK_INT >= 29) PowerManager.OnThermalStatusChangedListener { thermal = it } else null

  private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
  private var context: EGLContext = EGL14.EGL_NO_CONTEXT
  private var config: EGLConfig? = null
  private var window: EGLSurface = EGL14.EGL_NO_SURFACE
  private var surface: Surface? = null
  private var width = 0
  private var height = 0
  private var failed = false

  private lateinit var bake: Program
  private lateinit var sky: Program
  private lateinit var composite: Program
  private lateinit var stars: Program
  private lateinit var moon: Program
  private lateinit var rain: Program
  private lateinit var splash: Program
  private lateinit var snow: Program
  private var field = 0
  private var moonMap = 0
  private var skyTexture = 0
  private var skyBuffer = 0
  private var layerWidth = 0
  private var layerHeight = 0
  private var vao = 0

  // The sky's own clock: it runs only while the sky is shown, and never starts over.
  private var clock = 0f
  private var lastVsync = 0L
  private var lastSkyAt = 0L
  private var lastFrameAt = 0L
  private var skyDirty = true
  private var frameDirty = true
  private var shownKey: List<Any?> = emptyList()
  private var posted = false
  private var powerSave = false
  private var powerCheckedAt = 0L

  // Stats, for debug and preview builds: what was drawn and how long the thread spent drawing it.
  private var statFrames = 0
  private var statSky = 0
  private var statNanos = 0L
  private var statSkyNanos = 0L
  private var statSwapNanos = 0L
  private var statSince = 0L

  init {
    handler.post { choreographer = Choreographer.getInstance() }
    if (android.os.Build.VERSION.SDK_INT >= 29) power.addThermalStatusListener(app.mainExecutor, thermalListener as PowerManager.OnThermalStatusChangedListener)
  }

  fun release() {
    if (android.os.Build.VERSION.SDK_INT >= 29) power.removeThermalStatusListener(thermalListener as PowerManager.OnThermalStatusChangedListener)
    handler.post {
      choreographer.removeFrameCallback(this)
      destroyWindow()
      if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
      if (display != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(display)
      context = EGL14.EGL_NO_CONTEXT
      display = EGL14.EGL_NO_DISPLAY
      thread.quitSafely()
    }
  }

  override fun surfaceCreated(holder: SurfaceHolder) {
    val s = holder.surface
    handler.post {
      surface = s
      frameDirty = true
      skyDirty = true
    }
  }

  override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
    val s = holder.surface
    handler.post {
      surface = s
      if (w != width || h != height) {
        width = w
        height = h
        layerWidth = 0
      }
      skyDirty = true
      frameDirty = true
      wake()
    }
  }

  override fun surfaceDestroyed(holder: SurfaceHolder) {
    // The surface may not be touched once this returns: let go of it on the sky's thread first.
    val done = CountDownLatch(1)
    handler.post {
      choreographer.removeFrameCallback(this)
      posted = false
      destroyWindow()
      surface = null
      done.countDown()
    }
    done.await(1, TimeUnit.SECONDS)
  }

  private fun wake() {
    if (failed) return
    skyDirty = true
    frameDirty = true
    schedule(0L)
  }

  private val arm = Runnable { schedule(0L) }

  private fun schedule(delayMs: Long) {
    if (!running()) {
      choreographer.removeFrameCallback(this)
      handler.removeCallbacks(arm)
      posted = false
      lastVsync = 0L
      return
    }
    if (delayMs > 0) {
      handler.removeCallbacks(arm)
      handler.postDelayed(arm, delayMs)
    } else if (!posted) {
      posted = true
      choreographer.postFrameCallback(this)
    }
  }

  private fun running() = resumed && input.visible && surface != null && width > 0 && !failed

  override fun doFrame(vsync: Long) {
    posted = false
    if (!running()) return schedule(0L)
    if (!ready()) return
    val now = SystemClock.uptimeMillis()
    if (now - powerCheckedAt > 5_000) {
      powerSave = power.isPowerSaveMode
      powerCheckedAt = now
    }
    val inp = input
    val critical = thermal >= 4 // PowerManager.THERMAL_STATUS_CRITICAL
    val still = inp.reduced || critical
    val dt = if (lastVsync == 0L) 0f else ((vsync - lastVsync) / 1e9f).coerceIn(0f, .1f)
    lastVsync = vsync
    if (!still) clock += dt

    val conditions = inp.conditions
    val wet = conditions?.wet == true
    val snowing = conditions == Conditions.SNOW
    val skyNow = Sky.gradientAt(inp.minute, inp.sunrise, inp.sunset)
    val overcast = conditions != null && conditions != Conditions.CLEAR && conditions != Conditions.PARTLY
    val starry = skyNow.night > .3f && !overcast

    // What each layer asks for, and what that makes the frame rate. Clouds at 30, which divides
    // 60, 90 and 120 Hz evenly, so every frame is held for the same time (24 judders at 90).
    // Rain and snow give way first: from the first sign of heat (moderate: the phone already
    // feels warm) or in battery saver they halve; the clouds slow only once it's severe.
    val warm = powerSave || thermal >= 2 /* THERMAL_STATUS_MODERATE */
    val hot = thermal >= 3 /* THERMAL_STATUS_SEVERE */
    val key = listOf(inp.minute, inp.sunrise, inp.sunset, conditions, width, height)
    val changed = key != shownKey
    val skyRate =
      when {
        still -> 0f
        changed -> 30f
        cover(conditions) > 0f || conditions == Conditions.FOG -> if (hot) 15f else 30f
        starry -> if (warm) 10f else 15f
        else -> 0f
      }
    val particleRate = if (!still && (wet || snowing)) (if (warm) 30f else 60f) else 0f
    val rate = max(skyRate, particleRate)

    val skyDue = skyDirty || changed || (skyRate > 0f && (vsync - lastSkyAt) >= (1e9f / skyRate - 4e6f))
    val frameDue = skyDue || frameDirty || (rate > 0f && (vsync - lastFrameAt) >= (1e9f / rate - 4e6f))
    if (frameDue) {
      val started = System.nanoTime()
      if (skyDue) {
        val t0 = System.nanoTime()
        drawSky(inp, skyNow, conditions)
        statSkyNanos += System.nanoTime() - t0
        lastSkyAt = vsync
        shownKey = key
        skyDirty = false
        statSky++
      }
      drawFrame(inp, skyNow, conditions, starry, wet, snowing)
      lastFrameAt = vsync
      frameDirty = false
      statFrames++
      statNanos += System.nanoTime() - started
    }
    logStats(vsync)
    // Sleep until the next frame is due, then wait for that vsync.
    if (rate > 0f) {
      val waitMs = ((1e9f / rate - (System.nanoTime() - vsync)) / 1e6f - 6f).toLong()
      schedule(waitMs.coerceAtLeast(0L))
    }
  }

  private fun logStats(vsync: Long) {
    if (BuildConfig.BUILD_TYPE == "release") return
    if (statSince == 0L) statSince = vsync
    val span = (vsync - statSince) / 1e9f
    if (span < 10f) return
    android.util.Log.i(
      "DaylightSky",
      "%.1f fps (sky %.1f), %.2f ms/frame on the sky thread (sky layer %.2f, swap %.2f), thermal %d%s".format(
        statFrames / span, statSky / span, if (statFrames > 0) statNanos / 1e6f / statFrames else 0f,
        if (statSky > 0) statSkyNanos / 1e6f / statSky else 0f, if (statFrames > 0) statSwapNanos / 1e6f / statFrames else 0f,
        thermal, if (powerSave) ", saver" else "",
      ),
    )
    statFrames = 0
    statSky = 0
    statNanos = 0L
    statSkyNanos = 0L
    statSwapNanos = 0L
    statSince = vsync
  }

  // Context, window and resources, made on first use and kept while the app lives.
  private fun ready(): Boolean {
    if (failed) return false
    try {
      if (display == EGL14.EGL_NO_DISPLAY) makeContext()
      if (window == EGL14.EGL_NO_SURFACE) {
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface ${EGL14.eglGetError()}" }
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent ${EGL14.eglGetError()}" }
        if (!::sky.isInitialized) makeResources()
      }
      if (layerWidth == 0) makeLayer()
      return true
    } catch (e: Throwable) {
      android.util.Log.w("DaylightSky", "Sky surface unavailable; painting it instead", e)
      failed = true
      destroyWindow()
      Handler(android.os.Looper.getMainLooper()).post(onFailure)
      return false
    }
  }

  private fun makeContext() {
    display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val version = IntArray(2)
    check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
    val configs = arrayOfNulls<EGLConfig>(1)
    val count = IntArray(1)
    val attributes =
      intArrayOf(
        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 0,
        EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE,
      )
    check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no ES 3 config" }
    config = configs[0]
    context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
    check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext ${EGL14.eglGetError()}" }
  }

  private fun destroyWindow() {
    if (window == EGL14.EGL_NO_SURFACE) return
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context)
    EGL14.eglDestroySurface(display, window)
    window = EGL14.EGL_NO_SURFACE
  }

  private fun makeResources() {
    bake = Program(SKY_FULLSCREEN_VS, SKY_BAKE_FS)
    sky = Program(SKY_FULLSCREEN_VS, SKY_FS)
    composite = Program(SKY_FULLSCREEN_VS, SKY_COMPOSITE_FS)
    stars = Program(SKY_STARS_VS, SKY_STARS_FS)
    moon = Program(SKY_MOON_VS, SKY_MOON_FS)
    rain = Program(SKY_RAIN_VS, SKY_RAIN_FS)
    splash = Program(SKY_SPLASH_VS, SKY_SPLASH_FS)
    snow = Program(SKY_SNOW_VS, SKY_SNOW_FS)
    val ids = IntArray(1)
    GLES30.glGenVertexArrays(1, ids, 0)
    vao = ids[0]
    GLES30.glBindVertexArray(vao)
    bakeField()
    // The moon's surface: NASA's map, at half size, mipmapped so the small disc doesn't shimmer.
    val map = android.graphics.BitmapFactory.decodeResource(app.resources, R.drawable.moon_map, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })
    moonMap = texture(GLES30.GL_TEXTURE_2D)
    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, map, 0)
    map.recycle()
    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
    checkGl("resources")
  }

  /** The cloud field, once: FIELD_FRAMES moments of a loop, each a tile that repeats seamlessly. */
  private fun bakeField() {
    field = texture(GLES30.GL_TEXTURE_2D_ARRAY)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
    GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_R8, FIELD_WIDTH, FIELD_HEIGHT, FIELD_FRAMES)
    val ids = IntArray(1)
    GLES30.glGenFramebuffers(1, ids, 0)
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
    GLES30.glViewport(0, 0, FIELD_WIDTH, FIELD_HEIGHT)
    GLES30.glDisable(GLES30.GL_BLEND)
    bake.use()
    bake.set("size", FIELD_WIDTH.toFloat(), FIELD_HEIGHT.toFloat())
    bake.set("tile", FIELD_TILE_X, FIELD_TILE_Y)
    GLES30.glUniform1i(bake.at("loopCells"), FIELD_LOOP_CELLS)
    for (layer in 0 until FIELD_FRAMES) {
      GLES30.glFramebufferTextureLayer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, field, 0, layer)
      bake.set("z", layer.toFloat() / FIELD_FRAMES * FIELD_LOOP_CELLS)
      GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    GLES30.glDeleteFramebuffers(1, ids, 0)
    checkGl("bake")
  }

  private fun makeLayer() {
    if (skyTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(skyTexture), 0)
    if (skyBuffer != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(skyBuffer), 0)
    layerWidth = (width / LAYER_SCALE).toInt().coerceAtLeast(1)
    layerHeight = (height / LAYER_SCALE).toInt().coerceAtLeast(1)
    skyTexture = texture(GLES30.GL_TEXTURE_2D)
    GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, layerWidth, layerHeight)
    val ids = IntArray(1)
    GLES30.glGenFramebuffers(1, ids, 0)
    skyBuffer = ids[0]
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, skyBuffer)
    GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, skyTexture, 0)
    check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "sky layer incomplete" }
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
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

  private fun drawSky(inp: SkyInput, sky: com.sh1vvy.daylight.next.design.SkyGradient, conditions: Conditions?) {
    val w = width.toFloat()
    val h = height.toFloat()
    val dp = app.resources.displayMetrics.density * BUFFER_SCALE
    val minute = ((inp.minute % 1440f) + 1440f) % 1440f
    val overcast = conditions != null && conditions != Conditions.CLEAR && conditions != Conditions.PARTLY
    // A grey day mutes the sky toward slate; the light is still the hour's.
    val grey = if (overcast) .45f else 0f
    val slate = lerp(Color(0xFF8C93A0), Color(0xFF2A2F3A), sky.night)
    val middle = lerp(sky.middle, slate, grey)
    val place = skyPlace(w, h, dp, minute, inp.sunrise, inp.sunset, sky, overcast)
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, skyBuffer)
    GLES30.glViewport(0, 0, layerWidth, layerHeight)
    GLES30.glDisable(GLES30.GL_BLEND)
    val p = this.sky
    p.use()
    p.set("res", w, h)
    p.set("layer", layerWidth.toFloat(), layerHeight.toFloat())
    p.set("time", clock)
    p.colour("top", lerp(sky.top, slate, grey))
    p.colour("mid", middle)
    p.colour("hor", lerp(sky.horizon, slate, grey * .7f))
    p.set("horizon", place.horizon)
    p.set("sunPos", place.sunX, place.sunY)
    p.set("sunRadius", place.sunRadius)
    p.colour("sunColor", sky.sun)
    val sunUp = ((place.sunAlt + .1f) / .16f).coerceIn(0f, 1f)
    p.set("sunGlow", sunUp * if (overcast) .38f else 1f)
    p.set("sunLow", sunUp * (1f - (place.sunAlt / .4f).coerceIn(0f, 1f)) * if (overcast) .4f else 1f)
    // The 22° halo shows around a high sun in clear air.
    p.set("halo", if (overcast) 0f else ((place.sunAlt - .55f) / .3f).coerceIn(0f, 1f))
    p.set("moonPos", place.moonX, place.moonY)
    p.set("moonRadius", place.moonRadius)
    p.set("moonGlow", place.moonStrength)
    p.set("moonPhase", place.phase)
    p.set("cover", cover(conditions))
    // Clouds catch the hour's light: white by day, warm at sunset, slate by night, grey when overcast.
    var lit = lerp(lerp(Color.White, sky.sun, .22f), Color(0xFF3A4152), sky.night)
    if (overcast) lit = lerp(lit, lerp(Color(0xFFC3C8D0), Color(0xFF2E3440), sky.night), .55f)
    p.colour("cloudLit", lit)
    p.colour("cloudShade", lerp(lit, lerp(middle, Color(0xFF5B6475), .5f), .55f))
    val (flash, flashX) = if (conditions == Conditions.STORM) lightning(clock) else 0f to 0f
    p.set("flash", flash)
    p.set("flashPos", w * flashX, h * .22f)
    p.set("fog", if (conditions == Conditions.FOG) .62f else if (conditions == Conditions.DRIZZLE) .12f else 0f)
    p.colour("fogColor", lerp(lerp(sky.horizon, Color(0xFFDDE1E6), .5f), Color(0xFF2B303A), sky.night * .85f))
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, field)
    GLES30.glUniform1i(p.at("field"), 0)
    p.set("frame", (clock / FIELD_LOOP_SECONDS * FIELD_FRAMES) % FIELD_FRAMES)
    p.set("frames", FIELD_FRAMES.toFloat())
    p.set("drift", (clock * .007f) % FIELD_TILE_X, (clock * .0014f) % FIELD_TILE_Y)
    p.set("tile", FIELD_TILE_X, FIELD_TILE_Y)
    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
  }

  private fun drawFrame(inp: SkyInput, sky: com.sh1vvy.daylight.next.design.SkyGradient, conditions: Conditions?, starry: Boolean, wet: Boolean, snowing: Boolean) {
    val w = width.toFloat()
    val h = height.toFloat()
    val dp = app.resources.displayMetrics.density * BUFFER_SCALE
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    GLES30.glViewport(0, 0, width, height)
    GLES30.glDisable(GLES30.GL_BLEND)
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, skyTexture)
    composite.use()
    GLES30.glUniform1i(composite.at("sky"), 0)
    composite.set("res", w, h)
    composite.set("time", clock)
    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

    // Everything sharp goes over it, premultiplied.
    GLES30.glEnable(GLES30.GL_BLEND)
    GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    val minute = ((inp.minute % 1440f) + 1440f) % 1440f
    val overcast = conditions != null && conditions != Conditions.CLEAR && conditions != Conditions.PARTLY
    val place = skyPlace(w, h, dp, minute, inp.sunrise, inp.sunset, sky, overcast)
    if (starry) {
      stars.use()
      common(stars, w, h, dp)
      GLES30.glUniform1i(stars.at("sky"), 0)
      stars.set("horizon", place.horizon)
      stars.set("visible", ((sky.night - .3f) / .7f).coerceIn(0f, 1f))
      GLES30.glDrawArrays(GLES30.GL_POINTS, 0, STARS)
    }
    if (place.moonStrength > .01f) {
      moon.use()
      moon.set("res", w, h)
      moon.set("centre", place.moonX, place.moonY)
      moon.set("radius", place.moonRadius)
      moon.set("phase", place.phase)
      moon.set("light", place.lightX, place.lightY)
      moon.set("strength", place.moonStrength)
      moon.colour("skyColor", sky.middle)
      GLES30.glUniform1i(moon.at("sky"), 0)
      GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
      GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, moonMap)
      GLES30.glUniform1i(moon.at("moonMap"), 1)
      GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
      GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }
    val night = sky.night
    if (wet) {
      val drizzle = conditions == Conditions.DRIZZLE
      val storm = conditions == Conditions.STORM
      // Rain reads light against a dark sky and a little darker than a bright one, as it does outside.
      val bright = ((lerp(sky.horizon, sky.middle, .5f).luminance() - .35f) / .4f).coerceIn(0f, 1f)
      val tint = lerp(lerp(Color(0xFFF2F6FB), Color(0xFFB8C4D6), night), Color(0xFF6E7C92), bright * .85f)
      rain.use()
      common(rain, w, h, dp)
      rain.set("pace", if (drizzle) .75f else if (storm) 1.15f else 1f)
      rain.set("lengthScale", if (drizzle) .55f else if (storm) 1.2f else 1f)
      rain.set("widthScale", if (drizzle) .75f else 1f)
      rain.set("alphaScale", if (night > .5f) .6f else 1f)
      rain.set("slant", if (storm) -.22f else -.12f)
      rain.colour("tint", tint)
      GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, if (drizzle) 80 else if (storm) 260 else 170)
      if (!drizzle) {
        splash.use()
        common(splash, w, h, dp)
        splash.set("pace", if (storm) 1.4f else 1f)
        splash.set("alphaScale", if (night > .5f) .6f else 1f)
        splash.colour("tint", tint)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, if (storm) 36 else 24)
      }
    }
    if (snowing) {
      snow.use()
      common(snow, w, h, dp)
      snow.set("alphaScale", if (night > .5f) .75f else 1f)
      GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, 150)
    }
    val t0 = System.nanoTime()
    EGL14.eglSwapBuffers(display, window)
    statSwapNanos += System.nanoTime() - t0
  }

  /** Uniforms every particle program shares: the screen, the clock, and the ledges things land on. */
  private fun common(p: Program, w: Float, h: Float, dp: Float) {
    p.set("res", w, h)
    p.set("time", clock)
    p.set("dp", dp)
    ledge(p, "ledgeA", DaylightSky.ledges.get(0))
    ledge(p, "ledgeB", DaylightSky.ledges.get(1))
  }

  private fun ledge(p: Program, name: String, r: Rect?) {
    val (ox, oy) = origin.let { it[0] to it[1] }
    if (r == null || r.width < 1f) p.set(name, 0f, 0f, 0f, 0f)
    else p.set(name, (r.left - ox) * BUFFER_SCALE, (r.top - oy) * BUFFER_SCALE, (r.right - ox) * BUFFER_SCALE, (r.bottom - oy) * BUFFER_SCALE)
  }

  private fun checkGl(what: String) {
    val error = GLES30.glGetError()
    check(error == GLES30.GL_NO_ERROR) { "$what: GL error $error" }
  }

  /** A linked program and its uniforms' locations, looked up once. */
  private class Program(vertex: String, fragment: String) {
    val id: Int = GLES30.glCreateProgram()
    private val locations = HashMap<String, Int>()

    init {
      val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
      val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
      GLES30.glAttachShader(id, vs)
      GLES30.glAttachShader(id, fs)
      GLES30.glLinkProgram(id)
      val ok = IntArray(1)
      GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
      check(ok[0] != 0) { "link: ${GLES30.glGetProgramInfoLog(id)}" }
      GLES30.glDeleteShader(vs)
      GLES30.glDeleteShader(fs)
    }

    fun use() = GLES30.glUseProgram(id)

    fun at(name: String) = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set(name: String, x: Float) = GLES30.glUniform1f(at(name), x)

    fun set(name: String, x: Float, y: Float) = GLES30.glUniform2f(at(name), x, y)

    fun set(name: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(at(name), x, y, z, w)

    fun colour(name: String, c: Color) = GLES30.glUniform3f(at(name), c.red, c.green, c.blue)

    private fun compile(type: Int, source: String): Int {
      val shader = GLES30.glCreateShader(type)
      GLES30.glShaderSource(shader, source)
      GLES30.glCompileShader(shader)
      val ok = IntArray(1)
      GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
      check(ok[0] != 0) { "compile: ${GLES30.glGetShaderInfoLog(shader)}" }
      return shader
    }
  }

  companion object {
    /** The surface's buffer, as a fraction of the screen; the display's scaler fills the rest for free. */
    const val BUFFER_SCALE = .8f
    /** The sky layer is drawn at 1/LAYER_SCALE of the screen and scaled up (it is all soft light). */
    const val LAYER_SCALE = 2f
    const val FIELD_WIDTH = 256
    const val FIELD_HEIGHT = 512
    const val FIELD_TILE_X = 2f
    const val FIELD_TILE_Y = 4f
    const val FIELD_FRAMES = 64
    const val FIELD_LOOP_CELLS = 2
    const val FIELD_LOOP_SECONDS = 120f
    const val STARS = 80

    /** How much of the sky the weather fills with cloud. */
    fun cover(conditions: Conditions?) =
      when (conditions) {
        // Without weather, a fair-weather sky: soft cumulus with plenty of blue between.
        null -> .36f
        Conditions.CLEAR -> .16f
        Conditions.PARTLY -> .52f
        Conditions.CLOUDY -> .84f
        Conditions.FOG -> .6f
        Conditions.DRIZZLE -> .72f
        Conditions.RAIN -> .86f
        Conditions.STORM -> .95f
        Conditions.SNOW -> .8f
      }

    /** A storm's lightning at [t]: brightness and where across the sky, a double flash every few seconds. */
    fun lightning(t: Float): Pair<Float, Float> {
      val period = 7.3f
      val n = (t / period).toInt()
      val cycle = t - n * period
      val x = .2f + .6f * (((n * 2654435761L) ushr 8) and 1023L) / 1023f
      val strike = when {
        cycle < .09f -> 1f - cycle / .09f * .4f
        cycle < .2f -> .15f * (1f - (cycle - .09f) / .11f)
        cycle < .27f -> .75f * (1f - (cycle - .2f) / .07f)
        cycle < .6f -> .2f * (1f - (cycle - .27f) / .33f)
        else -> 0f
      }
      return strike to x
    }
  }
}
