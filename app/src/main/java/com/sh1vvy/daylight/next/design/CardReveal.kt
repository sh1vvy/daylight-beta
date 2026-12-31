// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.pow

/*
 * What you touch becomes the page. A tile that leads somewhere keeps note of where it sits; the
 * page it opens is laid out whole, at its real size, and shown through a window that grows from
 * the tile's exact rect (and shape) to the full screen, while the page's art is drawn from the
 * tile's rect into the top of that window. Closing runs the same path back into the tile. The page
 * beneath doesn't move.
 *
 * One number carries all of it: the page's progress (0 = the tile, 1 = the page), sprung on the
 * route's own transition so a predictive-back drag scrubs it and a reversal mid-way carries on from
 * where it is. Every fade is a range of that number, never a timer.
 */

/** Critically damped: no bounce, no tail. Fills the screen in ~190 ms, settled by ~350 ms. */
private val RevealSpring = spring(dampingRatio = 1f, stiffness = 340f, visibilityThreshold = .002f)

/** How a page opened from a tile goes away: whether the route is going deeper right now. */
val LocalRouteForward = compositionLocalOf<() -> Boolean> { { true } }

/** The stack's (currentDepth, targetDepth), so a page at its own depth knows whether a deeper page is covering it. */
val LocalRouteDepths = compositionLocalOf<() -> Pair<Int, Int>> { { 1 to 1 } }

/** The depth of this page in the stack. */
val LocalPageDepth = compositionLocalOf { 1 }

/** The reveal of the page this is in, for its hero art ([cardHero]). */
val LocalCardReveal = compositionLocalOf<CardReveal?> { null }

internal class TileSpot {
  var rect = Rect.Zero
  var corner = 0f
  var shown = false
  var attached = false
}

/** Where the tiles that open pages sit, and the progress of each page opened from one. */
object CardOrigins {
  private val spots = HashMap<String, TileSpot>()
  private val open = mutableStateMapOf<String, State<Float>>()

  /** Whether a page for [key] can grow out of its tile now: the tile is on the page being shown. */
  fun canOpen(key: String?): Boolean = key != null && spots[key]?.let { it.attached && it.shown && !it.rect.isEmpty } == true

  /** Whether the page for [key] came out of its tile, so it can fold back into it. */
  fun canClose(key: String?): Boolean = key != null && key in open

  internal fun spot(key: String): TileSpot? = spots[key]

  internal fun place(key: String, spot: TileSpot, rect: Rect, corner: Float, shown: Boolean) {
    spot.rect = rect
    spot.corner = corner
    spot.shown = shown
    spot.attached = true
    // A tile only takes the key over while it's on the page shown, so a hidden page's copy of
    // the same cover never steals it.
    if (shown || spots[key]?.let { it.attached && it.shown } != true) {
      spots[key] = spot
      if (spots.size > 256) spots.keys.firstOrNull { k -> spots[k]?.attached != true }?.let(spots::remove)
    }
  }

  internal fun shown(key: String, spot: TileSpot, shown: Boolean) {
    spot.shown = shown
    if (shown && spot.attached && !spot.rect.isEmpty) spots[key] = spot
  }

  internal fun detach(spot: TileSpot) {
    spot.attached = false
  }

  internal fun opened(key: String, progress: State<Float>) {
    open[key] = progress
  }

  internal fun closed(key: String, progress: State<Float>) {
    if (open[key] === progress) open.remove(key)
  }

  /** The tile's own opacity: it gives way to its page and comes back only as the page lands on it. */
  internal fun tileAlpha(key: String, spot: TileSpot): Float {
    val p = open[key]?.value ?: return 1f
    if (spots[key] !== spot) return 1f
    return 1f - pageAlpha(p)
  }
}

private fun grow(from: Float, to: Float, p: Float): Float =
  if (from <= 1f || to <= 1f) lerp(from, to, p) else from * (to / from).pow(p)

/** How far [now] is from [from] to [to], so the window's corner travels as its size grows. */
private fun along(from: Float, to: Float, now: Float, p: Float): Float =
  if (to - from > 1f) ((now - from) / (to - from)).coerceIn(0f, 1f) else p

/**
 * The page is opaque by 22% of the way: from then on it's the tile, grown. Below 4% it's the tile
 * itself, so the page's chrome (its back arrow) never shows in a window the tile's size.
 */
private fun pageAlpha(p: Float) = smoothstep(.04f, .22f, p)

private fun smoothstep(from: Float, to: Float, x: Float): Float {
  val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}

/**
 * A tile that opens the page [key] (a cover, a Sun): clipped to [shape], and noted for its page to
 * grow out of. Its rect is taken from its layout size about its centre, so a press shrinking it
 * doesn't shrink where the page starts.
 */
@Composable
fun Modifier.cardOrigin(key: String, shape: Shape): Modifier {
  val spot = remember(key) { TileSpot() }
  val shown = LocalPageShown.current
  val density = LocalDensity.current
  SideEffect { CardOrigins.shown(key, spot, shown) }
  DisposableEffect(spot) { onDispose { CardOrigins.detach(spot) } }
  return this
    .onGloballyPositioned { coordinates -> CardOrigins.place(key, spot, unpressedRect(coordinates), cornerOf(shape, coordinates.size, density), shown) }
    .graphicsLayer {
      alpha = CardOrigins.tileAlpha(key, spot)
      this.shape = shape
      clip = true
    }
}

private fun unpressedRect(coordinates: LayoutCoordinates): Rect {
  val w = coordinates.size.width.toFloat()
  val h = coordinates.size.height.toFloat()
  val a = coordinates.localToRoot(Offset.Zero)
  val b = coordinates.localToRoot(Offset(w, h))
  val centre = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
  return Rect(centre.x - w / 2f, centre.y - h / 2f, centre.x + w / 2f, centre.y + h / 2f)
}

private fun cornerOf(shape: Shape, size: IntSize, density: Density): Float {
  val s = Size(size.width.toFloat(), size.height.toFloat())
  return when (val outline = shape.createOutline(s, LayoutDirection.Ltr, density)) {
    is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
    is Outline.Rectangle -> 0f
    is Outline.Generic -> minOf(s.width, s.height) / 2f
  }
}

/** A page opening out of (and closing into) the tile for its key. */
class CardReveal internal constructor(val key: String, private val from: Rect, private val fromCorner: Float, val progress: State<Float>) {
  internal var pageInRoot = Offset.Zero
  internal var page: LayoutCoordinates? = null

  /** Where the tile is now, in root coordinates (where it was, if it has gone). */
  internal fun tile(): Rect = CardOrigins.spot(key)?.takeIf { it.attached && !it.rect.isEmpty }?.rect ?: from

  /** The window at [p], in the page's own coordinates. Closing, it heads for wherever the tile is now. */
  internal fun window(p: Float, size: Size): Rect {
    val spot = CardOrigins.spot(key)?.takeIf { it.attached && !it.rect.isEmpty }
    val tile = (spot?.rect ?: from).translate(-pageInRoot)
    // Grown by scale, not by length: a small tile stays small through the spring's slow end
    // (closing, it doesn't hang over the rows as a box several times its size), and the growth
    // reads as one steady zoom whatever the tile's size.
    val w = grow(tile.width, size.width, p)
    val h = grow(tile.height, size.height, p)
    val left = lerp(tile.left, 0f, along(tile.width, size.width, w, p))
    val top = lerp(tile.top, 0f, along(tile.height, size.height, h, p))
    return Rect(left, top, left + w, top + h)
  }

  /**
   * The window's corners keep the tile's proportions while it's small (a Sun stays round, a Pane
   * or Capsule keeps its rounding without swelling as a wide band grows tall) and square off as it
   * fills the screen.
   */
  internal fun corner(p: Float, window: Rect): Float {
    val spot = CardOrigins.spot(key)?.takeIf { it.attached }
    val tile = spot?.rect ?: from
    val corner = spot?.corner ?: fromCorner
    val scale = window.width / tile.width.coerceAtLeast(1f)
    return minOf(corner * scale, minOf(window.width, window.height) / 2f) * (1f - p)
  }
}

/**
 * The reveal for a page that opens out of the tile for [key], or null where there's nothing to grow
 * from (no tile on the page left, no route motion, reduced motion): the route's own fade covers it.
 */
@Composable
fun rememberCardReveal(key: String?): CardReveal? {
  // Whether this page came out of its tile, kept with the page: a page covered by a deeper one
  // (held with no route motion of its own, or even rebuilt from its saved state) still folds back
  // into its tile when you finally go back from it.
  val fromTile = androidx.compose.runtime.saveable.rememberSaveable(key) { androidx.compose.runtime.mutableStateOf(false) }
  val origin = remember(key) { arrayOfNulls<Pair<Rect, Float>>(1) }
  val route = LocalRouteAnimation.current
  if (key == null || route == null || LocalReducedMotion.current) return null
  val forward = LocalRouteForward.current
  val depths = LocalRouteDepths.current
  val depth = LocalPageDepth.current
  // Decided as the page is opened: whether it's opening out of a tile right now.
  if (!fromTile.value && forward() && depths().first <= depth && route.transition.targetState == EnterExitState.Visible && route.transition.currentState == EnterExitState.PreEnter)
    CardOrigins.spot(key)?.takeIf { CardOrigins.canOpen(key) }?.let {
      origin[0] = it.rect to it.corner
      fromTile.value = true
    }
  if (!fromTile.value) return null
  // Rebuilt while covered, the page no longer has the rect it opened from: the tile's own spot
  // (read live as it folds back) stands in.
  val from = origin[0] ?: CardOrigins.spot(key)?.let { it.rect to it.corner } ?: (Rect.Zero to 0f)
  val progress =
    route.transition.animateFloat(transitionSpec = { RevealSpring }, label = "card-reveal") { state ->
      val (currentDepth, targetDepth) = depths()
      when (state) {
        EnterExitState.Visible -> 1f
        // Only the page being opened grows; a page uncovered on the way back is simply there, and
        // a page covered by a deeper one stays whole beneath it.
        EnterExitState.PreEnter -> if (currentDepth > depth) 1f else if (forward()) 0f else 1f
        EnterExitState.PostExit -> if (targetDepth > depth) 1f else 0f
      }
    }
  val reveal = remember(key, progress) { CardReveal(key, from.first, from.second, progress) }
  DisposableEffect(reveal) {
    CardOrigins.opened(key, progress)
    onDispose { CardOrigins.closed(key, progress) }
  }
  return reveal
}

private data class RevealGate(val reveal: CardReveal) : androidx.compose.ui.node.ModifierNodeElement<RevealGateNode>() {
  override fun create() = RevealGateNode(reveal)
  override fun update(node: RevealGateNode) { node.reveal = reveal }
}

/** While the window is still flying out of or back into its tile, taps inside it go nowhere. */
private class RevealGateNode(var reveal: CardReveal) :
  Modifier.Node(), androidx.compose.ui.node.PointerInputModifierNode {
  override fun onPointerEvent(pointerEvent: androidx.compose.ui.input.pointer.PointerEvent, pass: androidx.compose.ui.input.pointer.PointerEventPass, bounds: IntSize) {
    if (pass == androidx.compose.ui.input.pointer.PointerEventPass.Initial && reveal.progress.value < .85f)
      pointerEvent.changes.forEach { it.consume() }
  }
  override fun onCancelPointerInput() {}
}

/** The page's root: drawn whole, at its real size, through the window. Use it before the page's background. */
fun Modifier.cardReveal(reveal: CardReveal?): Modifier {
  if (reveal == null) return this
  return this
    .onPlaced { reveal.pageInRoot = it.positionInRoot() }
    .graphicsLayer {
      val p = reveal.progress.value
      if (p >= 1f) {
        translationX = 0f
        translationY = 0f
        alpha = 1f
        clip = false
        shape = RectangleShape
        return@graphicsLayer
      }
      val window = reveal.window(p, size)
      // The page keeps its place inside the window's top-left corner as the window grows.
      translationX = window.left
      translationY = window.top
      shape = RevealWindow(window.width, window.height, reveal.corner(p, window))
      clip = true
      alpha = pageAlpha(p)
    }
    .then(RevealGate(reveal))
    .onPlaced { reveal.page = it }
}

private data class RevealWindow(val width: Float, val height: Float, val radius: Float) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
    if (radius <= 0f) Outline.Rectangle(Rect(0f, 0f, width, height))
    else Outline.Rounded(RoundRect(0f, 0f, width, height, CornerRadius(radius)))
}

/**
 * The page's art (cover, portrait): drawn from the tile's rect into the top of the window, filling
 * its width, so the tile is what grows. A taller hero is centred on the window while it's small, as
 * the tile crops it. [fade] brings in what only belongs to the page (the art's fade into the page)
 * as it opens.
 */
@Composable
fun Modifier.cardHero(fade: Boolean = false): Modifier {
  val reveal = LocalCardReveal.current ?: return this
  val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
  return this
    .onPlaced { coordinates[0] = it }
    .graphicsLayer {
      val p = reveal.progress.value
      val page = reveal.page
      val me = coordinates[0]
      if (p >= 1f || page == null || me == null || !page.isAttached || !me.isAttached || size.width <= 0f) {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        alpha = 1f
        return@graphicsLayer
      }
      val at = page.localPositionOf(me, Offset.Zero)
      val window = reveal.window(p, Size(page.size.width.toFloat(), page.size.height.toFloat()))
      val s = window.width / size.width
      val taller = (size.height * s - window.width).coerceAtLeast(0f)
      transformOrigin = TransformOrigin(0f, 0f)
      scaleX = s
      scaleY = s
      translationX = -at.x * (1f - p)
      translationY = (-at.y - taller / 2f) * (1f - p)
      alpha = if (fade) smoothstep(.2f, 1f, p) else 1f
    }
}

/**
 * What you touched, flying to its place on the page: drawn over the tile's rect while the window is
 * the tile, and carried to where it rests (scaled from the tile's size to its own) as the page
 * opens; closing, it flies back into the tile. For a page whose tile *is* one thing on it (your
 * picture becoming Settings' large one).
 */
@Composable
fun Modifier.cardFlight(): Modifier {
  val reveal = LocalCardReveal.current ?: return this
  val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
  return this
    .onPlaced { coordinates[0] = it }
    .graphicsLayer {
      val p = reveal.progress.value
      val page = reveal.page
      val me = coordinates[0]
      if (p >= 1f || page == null || me == null || !page.isAttached || !me.isAttached || size.width <= 0f) {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        return@graphicsLayer
      }
      val window = reveal.window(p, Size(page.size.width.toFloat(), page.size.height.toFloat()))
      val tile = reveal.tile().translate(-reveal.pageInRoot)
      val at = page.localPositionOf(me, Offset.Zero)
      // The page is drawn shifted by the window's corner, so the tile's place is measured from it.
      val fromX = tile.left - window.left
      val fromY = tile.top - window.top
      // It grows by the same law as the window (by scale), and travels as far as it has grown, so
      // while the window is still small the picture stays inside it, never sliding out ahead.
      val width = grow(tile.width, size.width, p)
      val f = along(tile.width, size.width, width, p)
      transformOrigin = TransformOrigin(0f, 0f)
      scaleX = width / size.width
      scaleY = width / size.width
      translationX = lerp(fromX, at.x, f) - at.x
      translationY = lerp(fromY, at.y, f) - at.y
    }
}

/**
 * A mood's name on its page: while the window is the band (or capsule pill), drawn at the band's
 * size and place inside it, and carried to where the page sets its title as the window opens;
 * closing, it glides back into the band.
 */
@Composable
fun Modifier.moodName(): Modifier {
  val reveal = LocalCardReveal.current ?: return this
  val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
  return this
    .onPlaced { coordinates[0] = it }
    .graphicsLayer {
      val p = reveal.progress.value
      val page = reveal.page
      val me = coordinates[0]
      if (p >= 1f || page == null || me == null || !page.isAttached || !me.isAttached || size.width <= 0f || size.height <= 0f) {
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
        return@graphicsLayer
      }
      val window = reveal.window(p, Size(page.size.width.toFloat(), page.size.height.toFloat()))
      val tile = reveal.tile().translate(-reveal.pageInRoot)
      val at = page.localPositionOf(me, Offset.Zero)
      val band = tile.height >= 72.dp.toPx()
      val fromScale = if (band) 30f / 46f else 14f / 46f
      val fromX = if (band) 30.dp.toPx() else ((tile.width - size.width * fromScale) / 2f).coerceAtLeast(12.dp.toPx())
      val fromY = (tile.height - size.height * fromScale) / 2f
      val f = along(tile.height, page.size.height.toFloat(), window.height, p)
      val s = lerp(fromScale, 1f, f)
      transformOrigin = TransformOrigin(0f, 0f)
      scaleX = s
      scaleY = s
      translationX = lerp(fromX, at.x, f) - at.x
      translationY = lerp(fromY, at.y, f) - at.y
    }
}
