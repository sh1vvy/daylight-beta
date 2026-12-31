// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The launch. The system splash is AMOLED black with the white butterfly dead centre; the app's
 * first frame is the same picture. Then covers you've played and artists you love
 * swirl in around the butterfly, spiral faster and tighter, and fall into it one after another, the
 * butterfly giving a small pulse as each goes in. Once Daylight is ready the butterfly flies to its
 * place at Home's top left while the black opens out from behind it. The swirl plays once a day
 * (and after four hours away); other launches only fly the butterfly home. Real only: with nothing
 * played yet there's no swirl.
 */
internal object Dawn {
  /** From a fresh launch until the butterfly has landed. */
  var pending by mutableStateOf(false)

  /** Home's butterfly shows once the launch's has landed on it. */
  var landed by mutableStateOf(true)

  /** Where Home's butterfly sits (in the root) and its colour, while Home shows it. */
  var target by mutableStateOf<Rect?>(null)
  var targetTint by mutableStateOf(Color.White)

  /** Whether this launch plays the swirl, and with what. */
  var swirl: List<LaunchCover> = emptyList()
    private set

  /**
   * Before the activity's first frame. The swirl is a greeting, so it plays on the first launch of
   * the day, or after four hours or more away; every other launch just flies the butterfly home.
   */
  fun launch(context: Context, fresh: Boolean) {
    pending = fresh
    landed = !fresh
    val prefs = prefs(context)
    val today = java.time.LocalDate.now().toString()
    val away = System.currentTimeMillis() - prefs.getLong(LEFT_AT, 0L)
    val greet = fresh && (prefs.getString(SWIRL_DAY, null) != today || away >= AWAY_MS)
    swirl = if (greet) read(context) else emptyList()
    if (swirl.isNotEmpty()) prefs.edit().putString(SWIRL_DAY, today).apply()
    // On screen from now: an app ended without being left (an update installing, a crash) was
    // still last seen here, not whenever it was last put away, so it doesn't greet again.
    prefs.edit().putLong(LEFT_AT, System.currentTimeMillis()).apply()
  }

  /** What the next launch swirls: recent covers first, then liked ones, and a few of your artists. */
  fun keep(context: Context, state: com.sh1vvy.daylight.next.data.ExperienceState) {
    prefs(context).edit().putLong(LEFT_AT, System.currentTimeMillis()).apply()
    if (!state.ready) return
    val covers = (state.history + state.likes).mapNotNull { artworkAt(it.artwork, LAUNCH_PX) }.distinct().take(12)
    val artists = state.artists.mapNotNull { artworkAt(it.artwork, LAUNCH_PX) }.distinct().take(4)
    // Fetched now, while there's time, so the next launch finds every one on the phone.
    val loader = SingletonImageLoader.get(context)
    (covers + artists).forEach { loader.enqueue(ImageRequest.Builder(context).data(it).size(LAUNCH_PX).memoryCachePolicy(CachePolicy.DISABLED).build()) }
    val all = JSONArray()
    // Artists are spread through the covers rather than bunched together.
    val step = if (artists.isEmpty()) 0 else (covers.size / artists.size).coerceAtLeast(1)
    var a = 0
    covers.forEachIndexed { i, url ->
      all.put(JSONObject().put("url", url))
      if (step > 0 && i % step == step - 1 && a < artists.size) all.put(JSONObject().put("url", artists[a++]).put("round", true))
    }
    while (a < artists.size) all.put(JSONObject().put("url", artists[a++]).put("round", true))
    prefs(context).edit().putString(LAUNCH_SET, all.toString()).apply()
  }

  private fun read(context: Context): List<LaunchCover> =
    runCatching {
        val all = JSONArray(prefs(context).getString(LAUNCH_SET, null) ?: return emptyList())
        List(all.length()) { all.getJSONObject(it).let { o -> LaunchCover(o.getString("url"), o.optBoolean("round")) } }
      }
      .getOrDefault(emptyList())

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("dawn", Context.MODE_PRIVATE)

  private const val LAUNCH_SET = "launch-set"
  private const val SWIRL_DAY = "swirl-day"
  private const val LEFT_AT = "left-at"
  private const val AWAY_MS = 4 * 60 * 60 * 1000L

  const val LAUNCH_PX = 256
}

/** One thing in the launch's swirl: a cover (Pane) or, [round], an artist (Sun). */
internal data class LaunchCover(val url: String, val round: Boolean)

private class Swirling(val image: ImageBitmap, val round: Boolean, val index: Int)

/** The butterfly at the splash's size: 96dp wide (its 100 × 72 viewport). */
private val ButterflyWidth = 96.dp
private const val ButterflyAspect = 72f / 100f

// The swirl's beats (ms from its start).
private const val Enter = 760f
private const val EnterStagger = 42f
private const val Collapse = 950f
private const val CollapseStagger = 90f
private const val Fall = 780f
private const val Fly = 720f
private const val Settle = 620f

/** Covers the app from the first frame until the butterfly has landed; then calls [onDone]. */
@Composable
internal fun DawnOverlay(ready: Boolean, reduced: Boolean, onDone: () -> Unit) {
  val context = LocalContext.current
  val butterfly = painterResource(R.drawable.daylight_mark)
  val tap = com.sh1vvy.daylight.next.design.rememberFirmTap(.6f)
  var cards by remember { mutableStateOf<List<Swirling>?>(null) }
  // The swirl's own clock (ms), the fly home (0..1) and, for reduced motion, a plain fade.
  val clock = remember { mutableStateOf(0f) }
  val fly = remember { Animatable(0f) }
  val fade = remember { Animatable(1f) }
  val settle = remember { Animatable(0f) }
  var skipped by remember { mutableStateOf(false) }
  // Once it starts for home the app is showing, and answers taps from then on.
  var opening by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    // Only what's already on the phone: anything not in the cache within a moment is left out.
    val swirl = if (reduced) emptyList() else Dawn.swirl
    cards =
      if (swirl.isEmpty()) emptyList()
      else
        withTimeoutOrNull(450) {
            coroutineScope {
              val loader = SingletonImageLoader.get(context)
              swirl
                .map { cover ->
                  async {
                    val request =
                      ImageRequest.Builder(context).data(cover.url).size(Dawn.LAUNCH_PX).networkCachePolicy(CachePolicy.DISABLED).build()
                    (loader.execute(request) as? SuccessResult)?.image?.toBitmap()?.asImageBitmap()?.let { cover to it }
                  }
                }
                .awaitAll()
                .filterNotNull()
                .mapIndexed { i, (cover, image) -> Swirling(image, cover.round, i) }
            }
          }
          .orEmpty()
  }
  val all = cards
  val swirlEnd = if (all.isNullOrEmpty()) 0f else Collapse + (all.size - 1) * CollapseStagger + Fall + 140f
  LaunchedEffect(all) {
    if (all == null) return@LaunchedEffect
    // Runs until the overlay leaves: the swirl, then the butterfly's breathing while it waits.
    // A firm little tap as each one goes into the butterfly.
    var felt = 0
    val start = withFrameMillis { it }
    while (true)
      withFrameMillis {
        clock.value = (it - start).toFloat()
        if (!skipped && felt < all.size && clock.value >= landing(felt)) {
          felt++
          tap()
        }
      }
  }
  val swirled = all != null && (clock.value >= swirlEnd || skipped)
  LaunchedEffect(ready, swirled) {
    if (!ready || !swirled) return@LaunchedEffect
    opening = true
    if (reduced) {
      fade.animateTo(0f, tween(150))
      Dawn.landed = true
    } else {
      coroutineScope {
        launch { fly.animateTo(1f, tween(Fly.toInt(), easing = CubicBezierEasing(.32f, 0f, .12f, 1f))) }
        // As it eases onto its spot (not after), Home's chip (or mark) arrives in its place and the
        // butterfly dissolves into it: one motion, no pause on landing.
        snapshotFlow { fly.value }.first { it >= .94f }
        Dawn.landed = true
        if (Dawn.target != null) settle.animateTo(1f, tween(Settle.toInt(), easing = CubicBezierEasing(.25f, 0f, .15f, 1f)))
      }
    }
    onDone()
  }
  Canvas(
    Modifier.fillMaxSize().then(
      // A tap anywhere skips straight to the butterfly flying home; once it's on its way, the app has the touch.
      if (Dawn.landed || opening) Modifier else Modifier.pointerInput(Unit) { detectTapGestures { skipped = true } }
    )
  ) {
    val alpha = fade.value
    if (alpha <= 0f) return@Canvas
    val centre = Offset(size.width / 2f, size.height / 2f)
    val t = clock.value
    val f = fly.value
    // Where the butterfly is: dead centre, then on a gentle arc to Home's mark (or, with nowhere
    // to land, it shrinks away where it is).
    val home = Dawn.target
    val width = ButterflyWidth.toPx()
    val from = Rect(centre.x - width / 2f, centre.y - width * ButterflyAspect / 2f, centre.x + width / 2f, centre.y + width * ButterflyAspect / 2f)
    val to = home ?: Rect(from.center, 0f).inflate(width * .15f)
    val lift = sin(PI.toFloat() * f) * (to.center.x - from.center.x) * .18f
    val at = Offset(lerpF(from.center.x, to.center.x, f) + lift, lerpF(from.center.y, to.center.y, f) - lift * .5f)
    // On the chip's square icon the butterfly lands a little wider than the glyph it becomes.
    val bw = lerpF(from.width, if (to.height > to.width * .9f) to.width * 1.2f else to.width, f)
    // The black opens out from behind the butterfly as it flies, feathered so no edge shows.
    val far = maxOf(hypot(at.x, at.y), hypot(size.width - at.x, at.y), hypot(at.x, size.height - at.y), hypot(size.width - at.x, size.height - at.y))
    val r = f * far * 2.1f
    val black = Color.Black.copy(alpha = alpha)
    if (r < 1f) drawRect(black)
    else drawRect(Brush.radialGradient(0f to Color.Transparent, .5f to Color.Transparent, 1f to black, center = at, radius = r))
    // The swirl, back to front.
    all?.takeIf { it.isNotEmpty() && t > 0f && !skipped && t < swirlEnd }?.let { swirlFrame(it, t, centre) }
    // Each cover that goes in gives the butterfly a little pulse; it breathes while it waits.
    var pulse = 0f
    all?.forEach { card ->
      val x = (t - landing(card.index)) / 260f
      if (x in 0f..1f) pulse += .09f * sin(PI.toFloat() * x) * (1f - x * .4f)
    }
    val breath = if (swirled && !ready) .025f * sin(t / 1000f * 2.4f) else 0f
    val scale = (1f + pulse.coerceAtMost(.16f) + breath) * (1f - .2f * settle.value)
    val tint = lerp(Color.White, Dawn.targetTint, if (home != null) f else 0f)
    val shown = if (home == null) 1f - f else 1f - ((settle.value - .12f) / .63f).coerceIn(0f, 1f)
    val w = bw * scale
    val h = w * ButterflyAspect
    translate(at.x - w / 2f, at.y - h / 2f) {
      with(butterfly) { draw(Size(w, h), alpha = alpha * shown, colorFilter = ColorFilter.tint(tint)) }
    }
  }
}

private fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)

private fun easeIn(x: Float) = x * x * x

private fun landing(index: Int) = Collapse + index * CollapseStagger + Fall

/**
 * The swirl at [t] ms: every card on a wide ellipse around the butterfly (taller than wide, to fill
 * a phone), turning slowly as a whole; each drifts in from beyond the edges, then spirals in
 * faster and tighter, shrinking as it falls into the butterfly. Fast-moving cards leave a short
 * trail of fading copies instead of a live blur.
 */
private fun DrawScope.swirlFrame(cards: List<Swirling>, t: Float, centre: Offset) {
  data class Place(val card: Swirling, val at: Offset, val size: Float, val turn: Float, val alpha: Float, val depth: Float)
  fun place(card: Swirling, time: Float): Place? {
    val i = card.index
    val enter = ((time - i * EnterStagger) / Enter).coerceIn(0f, 1f)
    if (enter <= 0f) return null
    val fall = ((time - Collapse - i * CollapseStagger) / Fall).coerceIn(0f, 1f)
    if (fall >= 1f) return null
    // A golden-angle spread so no two start bunched, at a few different distances.
    val phase = i * 2.39996f
    // Sized by the short side and stretched along the long one, so a sideways tablet keeps the
    // ellipse on screen (a phone, upright, gets exactly what it always had).
    val short = minOf(size.width, size.height)
    val wide = size.width > size.height
    val orbit = short * (.34f + .12f * ((i * 7 % 5) / 4f))
    val start = maxOf(size.width, size.height) * .95f
    val radius = lerpF(start, orbit, easeOut(enter)) * (1f - easeIn(fall))
    val angle = phase + time / 1000f * .85f + 2.6f * easeIn(fall) - 1.1f * (1f - easeOut(enter))
    val depth = sin(angle)
    val at =
      if (wide) Offset(centre.x + radius * cos(angle) * 1.3f, centre.y + radius * depth)
      else Offset(centre.x + radius * cos(angle), centre.y + radius * depth * 1.3f)
    val base = (if (card.round) 86.dp else (94 + (i * 5 % 4) * 7).dp).toPx()
    val s = base * (.9f + .14f * depth) * (1f - .9f * easeIn(fall))
    val turn = 12f * sin(angle * 1.3f) + 140f * easeIn(fall)
    val alpha = (enter * 3f).coerceAtMost(1f) * (1f - ((fall - .8f) / .2f).coerceIn(0f, 1f))
    return Place(card, at, s, turn, alpha, depth)
  }
  val now = cards.mapNotNull { place(it, t) }.sortedBy { it.depth }
  now.forEach { p ->
    // The trail: where it was a few frames ago, fainter the older (only while it's falling fast).
    if (t > Collapse + p.card.index * CollapseStagger)
      for (k in 3 downTo 1) place(p.card, t - k * 22f)?.let { drawCard(it.card, it.at, it.size, it.turn, it.alpha * (.26f - k * .07f)) }
    drawCard(p.card, p.at, p.size, p.turn, p.alpha)
  }
}

private fun DrawScope.drawCard(card: Swirling, at: Offset, size: Float, turn: Float, alpha: Float) {
  if (alpha <= 0.01f || size < 1f) return
  val corner = if (card.round) size / 2f else (size * .2f).coerceIn(10.dp.toPx(), 22.dp.toPx())
  val box = Rect(at.x - size / 2f, at.y - size / 2f, at.x + size / 2f, at.y + size / 2f)
  rotate(turn, at) {
    clipPath(Path().apply { addRoundRect(RoundRect(box, CornerRadius(corner))) }) {
      // Centre-cropped to a square: video thumbnails are wide.
      val img = card.image
      val side = minOf(img.width, img.height)
      drawImage(
        img,
        srcOffset = IntOffset((img.width - side) / 2, (img.height - side) / 2),
        srcSize = IntSize(side, side),
        dstOffset = IntOffset(box.left.toInt(), box.top.toInt()),
        dstSize = IntSize(size.toInt(), size.toInt()),
        alpha = alpha,
      )
    }
  }
}
