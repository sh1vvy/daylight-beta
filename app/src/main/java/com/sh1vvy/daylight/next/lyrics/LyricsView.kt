// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.lyrics

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FloatExponentialDecaySpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.core.LyricLine
import com.sh1vvy.daylight.core.LyricWord
import com.sh1vvy.daylight.core.Lyrics
import com.sh1vvy.daylight.core.LyricsTiming
import com.sh1vvy.daylight.next.design.AppFont
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.player.PlayerColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Room the view draws into beyond its column on each side, so blurred lines, glowing words and
 * the daylight drawings aren't sliced at the edge. The text itself stays where the column is.
 */
private val BLEED = 16.dp

/** Where the playing line rests, as a fraction of the view's height. */
private const val ANCHOR = .18f

/** Lines light slightly early so the eye arrives with the voice. */
internal const val LEAD_MS = 120L

/** A finished line stays lit this long when the next one is not due yet. */
internal const val LINGER_MS = 700L

/** Silence before the first line, or between lines, long enough to count down. */
internal const val INTRO_GAP_MS = 3_000L
internal const val BREAK_GAP_MS = 5_000L

/** A word held at least this long is emphasised (sustained) and glows while sung. */
internal const val EMPHASIS_MS = 1_000L
private const val GLOW_FADE_MS = 500L

private const val RESUME_FOLLOW_MS = 2_500L

/** A row of the lyrics view: a sung line, or a countdown through silence. */
internal sealed interface LyricItem {
  val startMs: Long
  val endMs: Long

  data class Sung(val line: LyricLine) : LyricItem {
    override val startMs get() = line.startMs
    override val endMs get() = line.endMs
  }

  data class Pause(override val startMs: Long, override val endMs: Long) : LyricItem
}

/** Lines with countdown rows in the intro and in long instrumental breaks (timed lyrics only). */
internal fun lyricItems(lyrics: Lyrics): List<LyricItem> {
  val lines = lyrics.lines
  if (lyrics.timing == LyricsTiming.NONE) return lines.map(LyricItem::Sung)
  return buildList {
    lines.firstOrNull()?.let { if (it.startMs >= INTRO_GAP_MS) add(LyricItem.Pause(0, it.startMs)) }
    lines.forEachIndexed { i, line ->
      add(LyricItem.Sung(line))
      val next = lines.getOrNull(i + 1) ?: return@forEachIndexed
      val end = maxOf(line.endMs, line.background?.endMs ?: 0)
      if (next.startMs - end >= BREAK_GAP_MS) add(LyricItem.Pause(end, next.startMs))
    }
  }
}

/**
 * Rows sung right now. Duets and group lines overlap: a line stays lit until it ends even after
 * the next has started, so both voices fill together. The newest started row is always included
 * (with [LINGER_MS] grace when nothing has followed it yet); null before the first row.
 */
internal fun activeRows(items: List<LyricItem>, now: Long): IntRange? {
  val newest = focusIndex(items, now)
  if (newest < 0) return null
  var first = newest
  // Look back a few rows for lines whose voice is still going.
  for (i in newest - 1 downTo maxOf(0, newest - 3)) {
    val item = items[i] as? LyricItem.Sung ?: break
    if (sungUntil(item.line) > now) first = i else break
  }
  return first..newest
}

/** When a line's last voice, its own or its backing vocal, stops. */
internal fun sungUntil(line: LyricLine): Long = maxOf(line.endMs, line.background?.endMs ?: 0)

/** The row being sung (or counted down), or the last one; -1 before the first. */
internal fun focusIndex(items: List<LyricItem>, now: Long): Int {
  var low = 0
  var high = items.lastIndex
  var found = -1
  while (low <= high) {
    val mid = (low + high) ushr 1
    val lead = if (items[mid] is LyricItem.Pause) 0 else LEAD_MS
    if (items[mid].startMs <= now + lead) {
      found = mid
      low = mid + 1
    } else high = mid - 1
  }
  return found
}

internal fun wordProgress(word: LyricWord, now: Long): Float =
  when {
    now >= word.endMs -> 1f
    now <= word.startMs -> 0f
    else -> (now - word.startMs).toFloat() / (word.endMs - word.startMs)
  }

/** 0 → 1 while a sustained word is sung, then fading back to 0; 0 for ordinary words. */
internal fun glowOf(word: LyricWord, now: Long): Float {
  if (word.endMs - word.startMs < EMPHASIS_MS || word.text.count(Char::isLetter) > 12) return 0f
  return when {
    now <= word.startMs -> 0f
    now < word.endMs -> wordProgress(word, now)
    else -> (1f - (now - word.endMs).toFloat() / GLOW_FADE_MS).coerceAtLeast(0f)
  }
}

/** Character ranges of each timed word within the line text, or null if they don't line up. */
internal fun wordRanges(line: LyricLine): List<IntRange>? {
  var offset = 0
  return line.words.map { word ->
    val start = line.text.indexOf(word.text, offset)
    if (start < 0) return null
    offset = start + word.text.length
    start until offset
  }
}

private class LyricsLayoutState(count: Int) {
  val tops = IntArray(count + 1)
  var contentHeight = 0
  var ready by mutableStateOf(false)
}

@Composable
internal fun LyricsView(
  lyrics: Lyrics,
  position: () -> Long,
  colors: PlayerColors,
  visible: Boolean,
  reduced: Boolean,
  onSeek: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  val items = remember(lyrics) { lyricItems(lyrics) }
  val timed = lyrics.timing != LyricsTiming.NONE
  val active by remember(items) { derivedStateOf { if (timed) activeRows(items, position()) else null } }
  // The view follows the earliest row still being sung, so overlapping lines stay in view together.
  val focus = active?.first ?: -1
  val newest = active?.last ?: -1
  val lit by
    remember(items) {
      derivedStateOf {
        when (val item = items.getOrNull(active?.last ?: -1)) {
          null -> false
          is LyricItem.Pause -> position() < item.endMs
          is LyricItem.Sung -> position() < sungUntil(item.line) + LINGER_MS
        }
      }
    }
  fun isLit(index: Int): Boolean {
    val range = active ?: return false
    if (index !in range) return false
    return if (index == newest) lit else true
  }
  val state = remember(items) { LyricsLayoutState(items.size) }
  val scroll = remember(items) { Animatable(0f) }
  val trail = remember(items) { LyricSpringTrail() }
  var tick by remember { mutableIntStateOf(0) }
  var following by remember(items) { mutableStateOf(true) }
  var offset by remember(items) { mutableFloatStateOf(0f) }
  val scope = rememberCoroutineScope()
  var browse by remember { mutableStateOf<Job?>(null) }

  // Follow the sung row. A new row mid-glide re-bases the trail instead of restarting it.
  LaunchedEffect(items, focus, state.ready, visible) {
    if (!state.ready) return@LaunchedEffect
    val target = state.tops[focus.coerceAtLeast(0)].toFloat()
    if (!visible || reduced) {
      scroll.snapTo(target)
      trail.clear()
      tick++
      return@LaunchedEffect
    }
    val origin = scroll.value
    trail.begin(target - origin)
    coroutineScope {
      launch { scroll.animateTo(target, spring(1f, 170f)) }
      var last = 0L
      while (true) {
        val frame = withFrameNanos { it }
        if (last != 0L) trail.step(scroll.value - origin, (frame - last) / 1_000_000_000f)
        last = frame
        tick++
        if (!scroll.isRunning && trail.settled()) break
      }
    }
  }

  fun bounds(): ClosedFloatingPointRange<Float> =
    (scroll.value - state.contentHeight).coerceAtMost(scroll.value)..scroll.value

  val drag = rememberDraggableState { delta -> offset = (offset + delta).coerceIn(bounds()) }
  val density = LocalDensity.current
  val gap = with(density) { 10.dp.roundToPx() }
  val topInset = with(density) { 20.dp.roundToPx() }

  Layout(
    content = {
      items.forEachIndexed { index, item ->
        val distance = if (focus < 0) index + 1 else index - focus
        when (item) {
          is LyricItem.Pause -> Countdown(item, isLit(index), position, colors, reduced)
          is LyricItem.Sung ->
            LyricRow(
              line = item.line,
              distance = distance,
              active = isLit(index),
              timing = lyrics.timing,
              colors = colors,
              position = position,
              browsing = !following || !timed,
              reduced = reduced,
              onTap =
                if (timed) {
                  {
                    browse?.cancel()
                    following = true
                    offset = 0f
                    onSeek(item.line.startMs)
                  }
                } else null,
            )
        }
      }
      LyricsCredit(lyrics, colors)
    },
    modifier =
      modifier
        // Widen the view by the bleed on both sides and shift it back, so its clip sits outside
        // the text column instead of on it.
        .layout { measurable, constraints ->
          val extra = (BLEED * 2).roundToPx()
          val placeable =
            measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
          layout(constraints.maxWidth, placeable.height) { placeable.place(-BLEED.roundToPx(), 0) }
        }
        .clipToBounds()
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
          drawContent()
          drawRect(
            Brush.verticalGradient(
              0f to Color.Transparent,
              .03f to Color.Black,
              .8f to Color.Black,
              1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
          )
        }
        .draggable(
          drag,
          Orientation.Vertical,
          onDragStarted = {
            browse?.cancel()
            following = false
            trail.clear()
          },
          onDragStopped = { velocity ->
            browse =
              scope.launch {
                animateDecay(offset, velocity, FloatExponentialDecaySpec()) { value, _ ->
                  offset = value.coerceIn(bounds())
                }
                if (timed) {
                  delay(RESUME_FOLLOW_MS)
                  following = true
                  animate(offset, 0f, animationSpec = spring(1f, 200f)) { value, _ -> offset = value }
                }
              }
          },
        )
        .testTag("daylight-lyrics"),
  ) { measurables, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val child = Constraints(minWidth = width, maxWidth = width)
    val placeables = measurables.map { it.measure(child) }
    var y = 0
    placeables.forEachIndexed { i, p ->
      state.tops[i] = y
      y += p.height + gap
    }
    state.contentHeight = y
    if (!state.ready) state.ready = true
    val anchor = if (timed) (height * ANCHOR).toInt() else topInset
    layout(width, height) {
      placeables.forEachIndexed { i, p ->
        p.placeWithLayer(0, state.tops[i]) {
          tick
          val lag = if (following && focus >= 0 && i > focus && i < items.size) trail.offset(i - focus) else 0f
          // The resting place eases down to its anchor only once there are rows to fill the space
          // above it, so the first line (or the intro) starts near the top, not under a gap.
          val rest = minOf(anchor.toFloat(), topInset + scroll.value)
          val shift = rest - scroll.value + offset + lag
          translationY = shift
          // Skip drawing rows that are nowhere near the window.
          val top = state.tops[i] + shift
          alpha = if (top > height * 1.5f || top + p.height < -height * .5f) 0f else 1f
        }
      }
    }
  }
}

/**
 * The count-in through a silence: three dots where the line will begin, each filling in over its
 * third of the silence, with the seconds left beside them. Each second the changed digits roll up
 * and out as the next rolls in. Lit dots breathe softly; as the voice comes in, everything fades.
 * Only drawn while that silence is the current row; time is its only input, so it pauses with
 * playback.
 */
@Composable
private fun Countdown(
  pause: LyricItem.Pause,
  active: Boolean,
  position: () -> Long,
  colors: PlayerColors,
  reduced: Boolean,
) {
  val shown by animateFloatAsState(if (active) 1f else 0f, tween(if (reduced) 0 else 320), label = "countdown")
  val measurer = rememberTextMeasurer(cacheSize = 0)
  // One layout per glyph the clock can show; figures are tabular so digits share a width.
  val glyphs = remember(measurer) { "0123456789:".associateWith { measurer.measure(it.toString(), countdownStyle) } }
  Canvas(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = BLEED, vertical = 4.dp)) {
    if (shown == 0f) return@Canvas
    val now = position()
    val span = (pause.endMs - pause.startMs).coerceAtLeast(1)
    val progress = ((now - pause.startMs).toFloat() / span).coerceIn(0f, 1f)
    // The last 500 ms: the dots and the clock let go as the voice comes in.
    val release = ((now - (pause.endMs - 500)).toFloat() / 500f).coerceIn(0f, 1f)
    val fade = shown * (1f - release)
    val y = size.height / 2
    val step = 16.dp.toPx()
    val radius = 4.dp.toPx()
    val breath = if (reduced) 0f else sin(now / 1_700.0 * 2 * PI).toFloat()
    for (i in 0 until 3) {
      val fill = (progress * 3 - i).coerceIn(0f, 1f)
      val eased = 1f - (1f - fill) * (1f - fill)
      val center = Offset(radius + i * step, y)
      val lit = if (fill >= 1f) 1f + .07f * breath else 1f
      if (eased > 0f) {
        drawCircle(
          Brush.radialGradient(listOf(colors.ink.copy(alpha = .16f * eased * fade), Color.Transparent), center, radius * 3),
          radius * 3,
          center,
        )
      }
      drawCircle(colors.ink.copy(alpha = (.22f + .78f * eased) * fade), radius * (.82f + .18f * eased) * lit, center)
    }

    // The clock: seconds left, rolling over on each second.
    val remaining = (pause.endMs - now).coerceAtLeast(0)
    val seconds = ((remaining + 999) / 1_000).coerceAtLeast(1)
    val since = seconds * 1_000 - remaining
    val roll =
      if (reduced || now - pause.startMs < since) 1f
      else (since / 300f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
    val current = clockText(seconds)
    val previous = clockText(seconds + 1)
    val left = 3 * step + 2.dp.toPx()
    val travel = 12.dp.toPx()
    val ink = colors.ink.copy(alpha = .62f * fade)
    fun xs(text: String) = text.runningFold(left) { x, c -> x + glyphs.getValue(c).size.width }
    val nowX = xs(current)
    val wasX = xs(previous)
    // Digits are matched from the right, so 10 → 9 rolls the 1 away and the 0 into a 9.
    for (j in 0 until maxOf(current.length, previous.length)) {
      val c = current.getOrNull(current.length - 1 - j)
      val p = previous.getOrNull(previous.length - 1 - j)
      val x =
        when {
          c != null && p != null ->
            androidx.compose.ui.util.lerp(wasX[previous.length - 1 - j], nowX[current.length - 1 - j], roll)
          c != null -> nowX[current.length - 1 - j]
          else -> wasX[previous.length - 1 - j]
        }
      if (c == p && c != null) {
        drawGlyph(glyphs.getValue(c), x, y, 0f, ink, 1f)
        continue
      }
      if (c != null) drawGlyph(glyphs.getValue(c), x, y, (1f - roll) * travel, ink, roll)
      if (p != null && roll < 1f) drawGlyph(glyphs.getValue(p), x, y, -roll * travel, ink, 1f - roll)
    }
  }
}

private fun clockText(seconds: Long): String =
  if (seconds < 60) seconds.toString() else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGlyph(
  glyph: TextLayoutResult,
  x: Float,
  centerY: Float,
  shift: Float,
  ink: Color,
  alpha: Float,
) {
  if (alpha <= 0f) return
  drawText(glyph, color = ink, topLeft = Offset(x, centerY - glyph.size.height / 2f + shift), alpha = alpha)
}

private val countdownStyle get() =
  TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Medium, fontSize = 16.sp, fontFeatureSettings = "tnum")

@Composable
private fun LyricRow(
  line: LyricLine,
  distance: Int,
  active: Boolean,
  timing: LyricsTiming,
  colors: PlayerColors,
  position: () -> Long,
  browsing: Boolean,
  reduced: Boolean,
  onTap: (() -> Unit)?,
) {
  val target =
    when {
      active -> 1f
      browsing -> .62f
      distance < 0 -> .28f
      else -> .36f
    }
  val alpha by animateFloatAsState(target, tween(if (reduced) 0 else 320), label = "lyric-alpha")
  val blurTarget =
    if (reduced || browsing || active || Build.VERSION.SDK_INT < 31) 0f
    else (abs(distance).coerceAtMost(4) * 1.1f)
  val blurDp by animateFloatAsState(blurTarget, tween(if (reduced) 0 else 320), label = "lyric-blur")
  val density = LocalDensity.current
  // Quantised so the blur effect isn't rebuilt every frame of its fade.
  val step = (blurDp * 4).toInt()
  val blur =
    remember(step) {
      if (step == 0) null
      else with(density) { (step / 4f).dp.toPx() }.let { BlurEffect(it, it, TileMode.Decal) }
    }
  val wordFill = active && timing == LyricsTiming.WORD
  val align = if (line.alternate) TextAlign.End else TextAlign.Start
  Column(
    Modifier.fillMaxWidth()
      .then(if (onTap != null) Modifier.pressable(onClickLabel = "Play from this line", onClick = onTap) else Modifier)
      .graphicsLayer {
        this.alpha = alpha
        renderEffect = blur
      }
      .padding(horizontal = BLEED, vertical = 4.dp),
    horizontalAlignment = if (line.alternate) Alignment.End else Alignment.Start,
  ) {
    LyricText(line, mainStyle.copy(textAlign = align), colors.ink, wordFill, position)
    // Backing vocals by the same singer sit directly under the line, on the same side.
    line.background?.let { background ->
      LyricText(
        background,
        backgroundStyle.copy(textAlign = align),
        colors.ink.copy(alpha = .8f),
        wordFill,
        position,
        Modifier.padding(top = 2.dp),
      )
    }
  }
}

private val mainStyle get() =
  TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-.4).sp)

private val backgroundStyle get() =
  TextStyle(fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 24.sp)

/**
 * Word-timed text draws dim, then lights each sung word (or syllable) with a soft leading edge.
 * Sustained words also glow behind themselves while held. Only the active line reads the playhead
 * while drawing; every other line is static.
 */
@Composable
internal fun LyricText(
  line: LyricLine,
  style: TextStyle,
  ink: Color,
  fill: Boolean,
  position: () -> Long,
  modifier: Modifier = Modifier,
) {
  var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
  val ranges = remember(line) { wordRanges(line) }
  val filling = fill && ranges != null && line.words.isNotEmpty()
  val boxes =
    remember(layout, ranges) {
      val l = layout ?: return@remember null
      ranges?.map { l.getPathForRange(it.first, it.last + 1).getBounds() }
    }
  // Each sustained word is measured on its own so its glow can be drawn without its neighbours.
  val measurer = rememberTextMeasurer(cacheSize = 4)
  val emphasised =
    remember(layout, ranges, style) {
      val l = layout ?: return@remember emptyList()
      ranges.orEmpty().mapIndexedNotNull { i, range ->
        val word = line.words[i]
        if (word.endMs - word.startMs < EMPHASIS_MS) return@mapIndexedNotNull null
        val origin =
          Offset(l.getHorizontalPosition(range.first, true), l.getLineTop(l.getLineForOffset(range.first)))
        Triple(i, origin, measurer.measure(word.text, style.copy(textAlign = TextAlign.Start)))
      }
    }
  val edge = with(LocalDensity.current) { 14.dp.toPx() }
  val glowRadius = with(LocalDensity.current) { 14.dp.toPx() }
  BasicText(
    line.text,
    modifier.drawWithContent {
      if (!filling) {
        drawContent()
        return@drawWithContent
      }
      val l = layout ?: return@drawWithContent drawContent()
      val rects = boxes ?: return@drawWithContent drawContent()
      val now = position()
      // Glow sits behind the letters: a shadow-only pass of each held word.
      for ((i, origin, measured) in emphasised) {
        val glow = glowOf(line.words[i], now)
        if (glow <= 0f) continue
        drawText(
          measured,
          color = Color.Transparent,
          topLeft = origin,
          shadow = Shadow(ink.copy(alpha = .75f * glow), Offset.Zero, glowRadius * (.5f + .5f * glow)),
        )
      }
      drawContent()
      // Sung words are lit through rectangles, one per run of them on a line: the GPU clips to a
      // rectangle directly, where a path of word boxes is rasterised on the CPU every frame. A
      // line sung through needs no clip at all.
      val progress = FloatArray(line.words.size) { wordProgress(line.words[it], now) }
      var partial: Pair<Rect, Float>? = null
      if (progress.all { it >= 1f }) drawText(l, color = ink)
      else {
        var run: Rect? = null
        fun light() = run?.let { clipRect(it.left, it.top, it.right, it.bottom) { drawText(l, color = ink) } }
        progress.forEachIndexed { i, p ->
          val r = rects[i]
          if (p >= 1f) {
            val joined = run?.takeIf { it.top == r.top && it.bottom == r.bottom }
            if (joined != null) run = Rect(minOf(joined.left, r.left), r.top, maxOf(joined.right, r.right), r.bottom)
            else {
              light()
              run = r
            }
          } else {
            light()
            run = null
            if (p > 0f && partial == null) partial = r to p
          }
        }
        light()
      }
      partial?.let { (rect, p) ->
        val front = rect.left + (rect.width + edge) * p
        clipRect(rect.left, rect.top, rect.right, rect.bottom) {
          drawText(l, brush = Brush.horizontalGradient(listOf(ink, Color.Transparent), front - edge, front))
        }
      }
    },
    style = style.copy(color = if (filling) ink.copy(alpha = .38f) else ink),
    onTextLayout = { layout = it },
  )
}

@Composable
private fun LyricsCredit(lyrics: Lyrics, colors: PlayerColors) {
  Column(Modifier.fillMaxWidth().padding(start = BLEED, end = BLEED, top = 28.dp, bottom = 160.dp)) {
    if (lyrics.writers.isNotEmpty())
      BasicText(
        "Written by " + lyrics.writers.joinToString(", "),
        style = TextStyle(fontFamily = AppFont, fontSize = 13.sp, lineHeight = 18.sp, color = colors.muted),
      )
    BasicText(
      "Lyrics from ${lyrics.source}" + if (lyrics.timing == LyricsTiming.NONE) " · not time-synced" else "",
      Modifier.padding(top = 4.dp),
      style = TextStyle(fontFamily = AppFont, fontSize = 12.sp, lineHeight = 16.sp, color = colors.muted.copy(alpha = .8f)),
    )
  }
}
