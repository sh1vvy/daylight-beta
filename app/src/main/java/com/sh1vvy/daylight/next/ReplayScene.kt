// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.Listen
import com.sh1vvy.daylight.core.RankedGenre
import com.sh1vvy.daylight.core.Replay
import com.sh1vvy.daylight.core.ReplaySpan
import com.sh1vvy.daylight.core.SearchMatcher
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.replay
import com.sh1vvy.daylight.core.replayPeriods
import com.sh1vvy.daylight.core.topGenres
import com.sh1vvy.daylight.next.design.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DateText
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Words get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)
private val Spans = listOf(ReplaySpan.WEEK, ReplaySpan.MONTH, ReplaySpan.YEAR)
private val Soft = CubicBezierEasing(.45f, 0f, .2f, 1f)

/**
 * Where Replay was opened from (root coordinates): the mark's centre, which its light spreads from
 * and folds back into, and the word "Replay" itself, which becomes the page's title and returns.
 * [away] is true while the word is in Replay, so the row leaves its own copy out.
 */
internal object ReplayDoor {
  var origin: Offset? = null
  var word: Rect? = null
  var ring: Rect? = null
  var wordSize: TextUnit = 20.sp
  var away by mutableStateOf(false)
  /** True while Replay is closing homeward: the door it came from reports where it is now. */
  var landing by mutableStateOf(false)
  /** Where the door's ring and word are as Replay closes (null until it's on screen to say). */
  var liveWord by mutableStateOf<Rect?>(null)
  var liveRing by mutableStateOf<Rect?>(null)
  /** Home's list position of its door when it was tapped (item index, top), so Home can put it back. */
  var homeAnchor: Pair<Int, Int>? = null
  /** Which door opened Replay ("home" or "history"), so only that one keeps [ink] current. */
  var source: String? = null
  /** The opening row's ink as it is now (Home's follows the sky), for the ring and word to blend from and back to. */
  var ink by mutableStateOf(Color.Unspecified)
  /**
   * Whether Replay is leaving for where it was opened (back, or that same tab), so its ring and word
   * fly home; false when it's leaving for another tab, where they've nowhere to land.
   */
  var homeward = true
}

/** Replay's word as it sits in a row; the same face and size open Replay and land back in it. */
internal val ReplayRowWord = 20.sp

/**
 * Replay: your listening over a week, a month or a year. It opens as its own small world: the word
 * "Replay" lifts out of the row you tapped, grows in the middle of a turning glow while the page's
 * light spreads out from the mark beside it, then settles into the top bar as the page arrives,
 * every number rolling into place. Closing runs the same way back: the light folds into the mark and
 * the word returns to its row. Swipe sideways for earlier periods. Counted from the play log only; a
 * part with too little behind it is left out.
 */
@Composable
internal fun ReplayPage(
  book: ReplayBook,
  /** The Last.fm history still coming in, if it is. */
  building: com.sh1vvy.daylight.next.data.LastFmImport?,
  portraits: Map<String, String>,
  loadPortrait: (String) -> Unit,
  genres: Map<String, String>,
  loadGenres: (List<String>) -> Unit,
  onBack: () -> Unit,
  onPlayTracks: (List<Track>, Int) -> Unit,
  lastWeek: Boolean = false,
) {
  val reduced = LocalReducedMotion.current
  val zone = remember { ZoneId.systemDefault() }
  val now = book.now
  val listens = book.listens
  var spanIndex by rememberSaveable { mutableIntStateOf(0) }
  val span = Spans[spanIndex]
  // Opening Replay: every span's newest period (and last week, from Rediscover) gets worked out.
  LaunchedEffect(book) { book.open(if (lastWeek) listOf(ReplaySpan.WEEK to 1) else emptyList()) }
  val periods = book.periods(span)
  // The page in view lights everything: the lead of the period you're looking at.
  var looking by remember { mutableStateOf(if (lastWeek) 1 else 0) }
  val shown = book.replay(span, looking) ?: periods?.firstOrNull()?.let { book.replay(span, it) }
  val portrait = { name: String -> portraits[SearchMatcher.normalize(name)] }
  shown?.artists?.take(5)?.forEach { LaunchedEffect(it.name) { loadPortrait(it.name) } }
  LaunchedEffect(shown?.artists?.take(40)?.map { it.name }) { shown?.artists?.take(40)?.map { it.name }?.let(loadGenres) }
  val genreOf = { name: String -> genres[SearchMatcher.normalize(name)] }
  val lead = shown?.artists?.firstOrNull()?.let { portrait(it.name) } ?: shown?.songs?.firstOrNull()?.track?.artwork
  val palette = rememberArtworkPalette(lead)
  // Warmer than the bare palette: the deep tone lifted a little toward the glow, so it reads as lamplight, not night.
  val ground = lerp(palette.deep, palette.glow, .07f)
  val colours =
    DaylightColors.Night.copy(
      background = ground,
      surface = lerp(ground, palette.ink, .07f),
      surfaceHigh = lerp(ground, palette.ink, .14f),
      text = palette.ink,
      muted = palette.muted,
      accent = palette.glow,
    )
  // The mini player and dock take the page's light, as on album, playlist and artist pages.
  LendPageLight("replay", colours)

  // The way in and out: [door] carries the word (row → middle → top bar) and its glow; [reveal] the
  // light spreading from the mark. Leaving runs both back down; a cancelled back gesture runs them up again.
  val door = remember { Animatable(if (reduced) 1f else 0f) }
  val reveal = remember { Animatable(if (reduced) 1f else 0f) }
  val content = remember { Animatable(if (reduced) 1f else 0f) }
  val pageAlpha = remember { Animatable(1f) }
  var ready by remember { mutableStateOf(reduced) }
  val leaving = LocalRouteAnimation.current?.transition?.targetState == EnterExitState.PostExit
  LaunchedEffect(leaving) {
    if (reduced) return@LaunchedEffect
    if (!leaving) {
      // The clock starts once the page is on screen, so a slow first frame never eats the word's flight.
      if (door.value == 0f) repeat(2) { withFrameNanos {} }
      launch { reveal.animateTo(1f, tween(((1f - reveal.value) * 1000).toInt().coerceAtLeast(1), easing = Soft)) }
      launch {
        delay(((1f - door.value) * 1100).toLong())
        ready = true
        content.animateTo(1f, tween(380))
      }
      door.animateTo(1f, tween(((1f - door.value) * 1900).toInt().coerceAtLeast(1), easing = LinearEasing))
    } else if (!ReplayDoor.homeward) {
      // Going elsewhere: the page fades as a whole (see SpaceScene), the ring and word with it,
      // and the row they came from has them back at once.
      ReplayDoor.away = false
    } else {
      // Ask the door where it is now (the page beneath may have moved while Replay was open), and
      // give it up to 0.7 s to come into view and answer (History works its list out off the main thread).
      ReplayDoor.liveWord = null
      ReplayDoor.liveRing = null
      ReplayDoor.landing = true
      launch { content.animateTo(0f, tween(200)) }
      // By time, not frames: at 120 Hz a handful of frames is over before History has rebuilt.
      val asked = System.nanoTime()
      while (ReplayDoor.liveWord == null && System.nanoTime() - asked < 700_000_000L) withFrameNanos {}
      if (ReplayDoor.liveWord == null) {
        // The door isn't on screen: nowhere to land, so Replay fades away where it is.
        ReplayDoor.landing = false
        ReplayDoor.away = false
        launch { reveal.animateTo(1f) }
        pageAlpha.animateTo(0f, tween(260))
        return@LaunchedEffect
      }
      launch {
        // The light folds home with the ring, easing in and out, reaching its row as the ring does.
        delay(260)
        reveal.animateTo(0f, tween(820, easing = CubicBezierEasing(.45f, 0f, .35f, 1f)))
      }
      door.animateTo(0f, tween((door.value * 1080).toInt().coerceAtLeast(1), easing = LinearEasing))
      ReplayDoor.away = false
      ReplayDoor.landing = false
    }
  }
  // Each opening starts out headed home; a tab switch says otherwise (see ReplayDoor.homeward).
  remember { true.also { ReplayDoor.homeward = it } }
  DisposableEffect(Unit) {
    onDispose {
      ReplayDoor.away = false
      ReplayDoor.landing = false
    }
  }
  val clock = rememberAmbientClock(!reduced)
  var origin by remember { mutableStateOf(Offset.Unspecified) }
  val startWord = remember { ReplayDoor.word }
  val startRing = remember { ReplayDoor.ring }
  var ringBounds by remember { mutableStateOf(Rect.Zero) }
  val startSize = remember { ReplayDoor.wordSize }
  var titleBounds by remember { mutableStateOf(Rect.Zero) }
  var pageBounds by remember { mutableStateOf(Rect.Zero) }
  val arrived = remember { mutableSetOf<Any>() }
  var sharing by remember { mutableStateOf(false) }

  CompositionLocalProvider(LocalDaylightColors provides colours, LocalArrived provides arrived) {
    // The word travels above the light, so it's whole the moment it leaves its row and until it lands back.
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = pageAlpha.value }) {
    Box(
      Modifier.fillMaxSize()
        .onGloballyPositioned { coordinates ->
          pageBounds = coordinates.boundsInRoot()
          if (origin == Offset.Unspecified) {
            val at = ReplayDoor.origin
            val root = coordinates.positionInRoot()
            origin = if (at != null) at - root else Offset(coordinates.size.width / 2f, coordinates.size.height * .3f)
          }
        }
        // Touches follow the light: while it spreads out or folds home only what it covers is
        // Replay's, and the page beneath (on screen around it) takes the rest. The layer's clip
        // bounds hit testing; the mask below draws nothing past it anyway. Faded right out, none.
        .graphicsLayer {
          val p = reveal.value
          val faded = pageAlpha.value <= .01f
          clip = faded || (p < 1f && origin != Offset.Unspecified)
          if (clip) {
            val o = ReplayDoor.liveRing?.takeIf { ReplayDoor.landing }?.center?.minus(pageBounds.topLeft) ?: origin
            val far = maxOf(hypot(o.x, o.y), hypot(size.width - o.x, o.y), hypot(o.x, size.height - o.y), hypot(size.width - o.x, size.height - o.y)) + 72.dp.toPx()
            val r = if (faded) 0f else far * p.coerceAtLeast(0f)
            shape = LightOutline(Rect(o.x - r, o.y - r, o.x + r, o.y + r))
          }
        }
        .drawWithContent {
          // The light spreads from the mark until it fills the screen, and folds back into it.
          val p = reveal.value
          if (p >= 1f || origin == Offset.Unspecified) drawContent()
          else if (p > 0f) {
            // A soft edge, never a hard circle: the light feathers out where it meets the page beneath.
            // Closing, it folds into the ring where it is now.
            val o = ReplayDoor.liveRing?.takeIf { ReplayDoor.landing }?.center?.minus(pageBounds.topLeft) ?: origin
            val feather = 72.dp.toPx()
            val far = maxOf(hypot(o.x, o.y), hypot(size.width - o.x, o.y), hypot(o.x, size.height - o.y), hypot(size.width - o.x, size.height - o.y)) + feather
            val r = (far * p).coerceAtLeast(1f)
            // In a layer of its own, so the soft edge fades this page alone and not the one beneath.
            drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), androidx.compose.ui.graphics.Paint()) }
            drawContent()
            drawRect(
              Brush.radialGradient(0f to Color.Black, ((r - feather) / r).coerceIn(0f, .99f) to Color.Black, 1f to Color.Transparent, center = o, radius = r),
              blendMode = BlendMode.DstIn,
            )
            drawIntoCanvas { it.restore() }
          }
        }
        .testTag("replay")
    ) {
      CozyLight(palette, ground, clock)
      // A tablet holds Replay's story to a reading column in the middle, over the full-screen
      // light; the pages still swipe and scroll from anywhere. A phone's gutter is 0.
      val gutter = room.heldGutter(com.sh1vvy.daylight.next.design.Held.reading)
      val spread = room.twoPane
      Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.size(48.dp).alpha(content.value).pressable(onClickLabel = "Back", onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = colours.text)
          }
          // The ring and the word land here; while they travel, their places are kept but empty.
          ReplayRing(Modifier.padding(start = 2.dp).size(30.dp).onGloballyPositioned { ringBounds = it.boundsInRoot() }.alpha(if (door.value >= 1f) 1f else 0f), colours.text)
          Text(
            "Replay",
            Modifier.padding(start = 4.dp).onGloballyPositioned { titleBounds = it.boundsInRoot() }.alpha(if (door.value >= 1f) 1f else 0f),
            style = ReplayStyle(26.sp),
            color = colours.text,
          )
          Spacer(Modifier.weight(1f))
          SpanSwitch(spanIndex, Modifier.alpha(content.value)) { spanIndex = it }
        }
        // Kept through the fold-away once the import is done, so the line leaves with its last numbers.
        var lastBuilding by remember { mutableStateOf(building) }
        if (building != null) lastBuilding = building
        androidx.compose.animation.AnimatedVisibility(
          building != null,
          Modifier.padding(horizontal = gutter).graphicsLayer { alpha = content.value },
          enter = androidx.compose.animation.fadeIn(tween(if (reduced) 150 else 520, delayMillis = if (reduced) 0 else 200)) + if (reduced) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.expandVertically(spring(1f, 240f)),
          exit = androidx.compose.animation.fadeOut(tween(if (reduced) 150 else 420)) + if (reduced) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.shrinkVertically(spring(1f, 240f)),
        ) {
          lastBuilding?.let { ReplayBuilding(it) }
        }
        AnimatedContent(
          span,
          Modifier.weight(1f).graphicsLayer { alpha = content.value },
          transitionSpec = { chipSwap(targetState.ordinal > initialState.ordinal, reduced) },
          label = "replay-span",
        ) { s -> ActiveWhileShown {
          val pages = book.periods(s)
          // Still being worked out: nothing yet, rather than "no Replay".
          if (pages == null) Box(Modifier.fillMaxSize())
          else if (pages.isEmpty()) ReplayEmpty(listens.isEmpty(), ready)
          else {
            // Newest on the right: swipe right to go back in time.
            val pager = rememberPagerState(initialPage = if (lastWeek && s == ReplaySpan.WEEK) pages.indexOf(1).coerceAtLeast(0) else 0) { pages.size }
            LaunchedEffect(pager, pages, book) {
              snapshotFlow { pager.currentPage }.collect { page ->
                looking = pages.getOrElse(page) { 0 }
                // The pages a swipe reaches next, ready before it does.
                listOf(page - 1, page + 1).mapNotNull(pages::getOrNull).forEach { book.replay(s, it) }
              }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), reverseLayout = true, beyondViewportPageCount = 0, key = { pages[it] }) { page ->
              val b = pages[page]
              val r = book.replay(s, b)
              CompositionLocalProvider(LocalPeriod provides "$s:$b") {
                if (!book.ready(s, b)) Box(Modifier.fillMaxSize())
                else if (r == null) ReplayEmpty(false, ready)
                else {
                  // Rows feather out under the header rather than meeting it at an edge.
                  val feathered =
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                      .drawWithContent {
                        drawContent()
                        val fade = 28.dp.toPx() / size.height
                        drawRect(Brush.verticalGradient(0f to Color.Transparent, fade to Color.Black), blendMode = BlendMode.DstIn)
                      }
                  val fling = rememberGlideFling()
                  val older = pages.size > 1 && page == 0
                  if (spread)
                    // Sideways on a tablet the story opens like a spread: the time and who you
                    // played on the left, the songs and the rest on the right, each scrolling.
                    Row(Modifier.fillMaxSize().padding(horizontal = room.margin - Space.page), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                      LazyColumn(Modifier.weight(1f).fillMaxHeight().then(feathered), flingBehavior = fling, contentPadding = PaddingValues(bottom = dockPadding() + 32.dp)) {
                        replayLead(r, b, older, ready, portrait, onPlayTracks)
                      }
                      LazyColumn(Modifier.weight(1f).fillMaxHeight().then(feathered), flingBehavior = fling, contentPadding = PaddingValues(bottom = dockPadding() + 32.dp)) {
                        replayRest(r, ready, topGenres(r, genreOf), onPlayTracks, opening = true) { sharing = true }
                      }
                    }
                  else
                    LazyColumn(
                      Modifier.fillMaxSize().then(feathered),
                      flingBehavior = fling,
                      contentPadding = PaddingValues(start = gutter, end = gutter, bottom = dockPadding() + 32.dp),
                    ) {
                      replayLead(r, b, older, ready, portrait, onPlayTracks)
                      replayRest(r, ready, topGenres(r, genreOf), onPlayTracks) { sharing = true }
                    }
                }
              }
            }
          }
        }
        }
      }
      shown?.let { r ->
        ReplayShare(sharing, r, portrait(r.artists.firstOrNull()?.name.orEmpty()), topGenres(r, genreOf).firstOrNull()?.name, palette, ground, periodTitle(r.span, looking, now, zone)) { sharing = false }
      }
    }
    // Once they've landed (the row has its own back), the flying copies are gone.
    if (door.value < 1f && titleBounds != Rect.Zero && !(leaving && !ReplayDoor.away)) {
      // Opening, they leave from where the door was tapped; closing, they land where it is now.
      val homeWord = ReplayDoor.liveWord?.takeIf { leaving && ReplayDoor.landing } ?: startWord
      val homeRing = ReplayDoor.liveRing?.takeIf { leaving && ReplayDoor.landing } ?: startRing
      DoorWord(door.value, homeWord, startSize, homeRing, titleBounds, ringBounds, pageBounds, palette, clock)
    }
    }
  }
}

/**
 * Week, Month, Year as quiet words; the one you're on is in ink with a small Sun dot under it that
 * glides to whichever you choose.
 */
@Composable
private fun SpanSwitch(selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val centres = remember { mutableStateMapOf<Int, Float>() }
  val dot = remember { Animatable(Float.NaN) }
  LaunchedEffect(selected, centres[selected]) {
    val x = centres[selected] ?: return@LaunchedEffect
    if (dot.value.isNaN() || reduced) dot.snapTo(x) else dot.animateTo(x, spring(.78f, 300f))
  }
  Box(modifier) {
    Row {
      listOf("Week", "Month", "Year").forEachIndexed { i, label ->
        val ink by androidx.compose.animation.animateColorAsState(if (i == selected) c.text else c.muted.copy(alpha = .8f), tween(180), label = "span-ink")
        Box(
          Modifier.height(48.dp)
            .onPlaced { centres[i] = it.positionInParent().x + it.size.width / 2f }
            .pressable(role = Role.Tab, onClickLabel = label) { onSelect(i) }
            .padding(horizontal = 9.dp)
            .testTag("replay-span-$i"),
          contentAlignment = Alignment.Center,
        ) {
          Text(label, style = Words.copy(fontSize = 15.sp, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium), color = ink)
        }
      }
    }
    if (!dot.value.isNaN())
      Box(
        Modifier.align(Alignment.BottomStart)
          .padding(bottom = 6.dp)
          .graphicsLayer { translationX = dot.value - 2.5.dp.toPx() }
          .size(5.dp)
          .background(Sun, CircleShape)
      )
  }
}

/** Seconds since the page appeared, for the slow drift of its light; frozen when motion is reduced. */
@Composable
private fun rememberAmbientClock(running: Boolean): State<Float> {
  val time = remember { mutableFloatStateOf(0f) }
  LaunchedEffect(running) {
    if (!running) return@LaunchedEffect
    val start = withFrameMillis { it }
    while (true) withFrameMillis { time.floatValue = (it - start) / 1000f }
  }
  return time
}

/**
 * The page's light: three broad, soft pools in the lead's colours drifting slowly over a warm
 * ground (one turn takes most of a minute), feathered to nothing. Read only while drawing, so it
 * never recomposes the page.
 */
@Composable
internal fun CozyLight(palette: ArtworkPalette, ground: Color, clock: State<Float>, modifier: Modifier = Modifier.fillMaxSize()) {
  val glow = palette.glow
  val ember = lerp(palette.glow, Sun, .35f)
  val haze = lerp(palette.tone, palette.glow, .45f)
  Canvas(modifier) {
    val t = clock.value
    drawRect(ground)
    fun pool(colour: Color, alpha: Float, cx: Float, cy: Float, radius: Float) =
      drawCircle(
        Brush.radialGradient(0f to colour.copy(alpha = alpha), .55f to colour.copy(alpha = alpha * .35f), 1f to colour.copy(alpha = 0f), center = Offset(cx, cy), radius = radius),
        radius,
        Offset(cx, cy),
      )
    val w = size.width
    val h = size.height
    pool(glow, .42f, w * (.78f + .10f * sin(t / 9f)), h * (.08f + .05f * cos(t / 11f)), w * 1.05f)
    pool(haze, .30f, w * (.12f + .12f * cos(t / 13f)), h * (.42f + .06f * sin(t / 10f)), w * .95f)
    pool(ember, .16f, w * (.65f + .14f * sin(t / 15f + 1f)), h * (.86f + .04f * cos(t / 12f)), w * .85f)
    // A soft fall-off toward the bottom, so the mini player sits on calm ground.
    drawRect(Brush.verticalGradient(.62f to Color.Transparent, 1f to ground.copy(alpha = .55f)))
  }
}

private fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/**
 * Replay's ring and word on their way: out of their row ([fromWord], [fromRing]) to the middle,
 * the ring above the word, both growing a touch past full size in a turning glow of the lead's
 * colours with Daylight's sun and a little rose; settling; then up into the top bar side by side
 * while the glow spreads out and melts into the page. [t] runs 0 → 1 to open and back down to
 * close, so closing retraces the same path. Opened from somewhere without them, they rise in the middle.
 */
@Composable
private fun DoorWord(t: Float, fromWord: Rect?, fromSize: TextUnit, fromRing: Rect?, title: Rect, ringSlot: Rect, page: Rect, palette: ArtworkPalette, clock: State<Float>) {
  val density = androidx.compose.ui.platform.LocalDensity.current
  val big = 52f
  val ringBig = with(density) { 112.dp.toPx() }
  val centre = Offset(page.width / 2f, page.height * .44f)
  val wordMid = centre + Offset(0f, with(density) { 46.dp.toPx() })
  val ringMid = centre - Offset(0f, with(density) { 52.dp.toPx() })
  val a = smooth(t / .36f)
  val settle = smooth((t - .36f) / .14f)
  val up = smooth((t - .5f) / .5f)
  // The ring leads a little on the way up, so it's in its place as the word arrives beside it.
  val ringUp = smooth((t - .48f) / .46f)
  val wordUp = smooth((t - .52f) / .46f)
  fun path(start: Offset, middle: Offset, end: Offset, rise: Float): Offset {
    val m = Offset(start.x + (middle.x - start.x) * a, start.y + (middle.y - start.y) * a)
    return Offset(m.x + (end.x - m.x) * rise, m.y + (end.y - m.y) * rise)
  }
  fun scaleOf(s0: Float, s1: Float, rise: Float): Float {
    val grown = s0 + (1.08f - s0) * a
    return (grown + (1f - grown) * settle) * (1f + (s1 - 1f) * rise)
  }
  val wordAt = path(fromWord?.center?.minus(page.topLeft) ?: wordMid, wordMid, title.center - page.topLeft, wordUp)
  val wordScale = scaleOf(if (fromWord != null) fromSize.value / big else .72f, 26f / big, wordUp)
  val ringAt = path(fromRing?.center?.minus(page.topLeft) ?: ringMid, ringMid, ringSlot.center - page.topLeft, ringUp)
  val ringScale = scaleOf(if (fromRing != null) fromRing.width / ringBig else .5f, ringSlot.width / ringBig, ringUp)
  val alphaIn = if (fromWord != null) 1f else smooth(t / .12f)
  // In the row's ink at the row, in Replay's light by the middle; closing, back to the row's ink as
  // they settle, so they land in exactly the colour the row has now.
  val rowInk = ReplayDoor.ink.takeIf { it.isSpecified && fromWord != null } ?: palette.ink
  val ink = lerp(rowInk, palette.ink, a)
  val haloIn = smooth((t - .04f) / .3f)
  val haloOut = 1f - up
  val glowAt = Offset((ringAt.x + wordAt.x) / 2f, (ringAt.y + wordAt.y) / 2f)
  // The row's own ring and word step away only once these are drawn to carry them.
  var took by remember { mutableStateOf(false) }
  SideEffect {
    if (!took && fromWord != null) {
      took = true
      ReplayDoor.away = true
    }
  }
  // The lead's light warmed with Daylight's own: sun and a little rose, so the glow is never dull.
  val colours = listOf(palette.glow, lerp(palette.glow, Sun, .65f), lerp(palette.glow, Color(0xFFFF8FA3), .55f), lerp(palette.glow, palette.ink, .35f))
  Box(Modifier.fillMaxSize()) {
    Canvas(Modifier.fillMaxSize()) {
      val spin = clock.value * .9f
      val base = 170.dp.toPx() * (.5f + .5f * haloIn) * (1f + 1.6f * up)
      val alpha = haloIn * haloOut
      if (alpha > 0f) {
        // Four pools of colour circling them, so the glow turns as they rise.
        colours.forEachIndexed { i, c ->
          val angle = spin + i * (Math.PI.toFloat() / 2f)
          val o = Offset(glowAt.x + cos(angle) * base * .32f, glowAt.y + sin(angle) * base * .26f)
          drawCircle(Brush.radialGradient(0f to c.copy(alpha = .62f * alpha), .5f to c.copy(alpha = .22f * alpha), 1f to c.copy(alpha = 0f), center = o, radius = base), base, o)
        }
        drawCircle(Brush.radialGradient(0f to palette.ink.copy(alpha = .14f * alpha), 1f to Color.Transparent, center = glowAt, radius = base * .6f), base * .6f, glowAt)
      }
    }
    ReplayRing(
      Modifier.size(112.dp).graphicsLayer {
        translationX = ringAt.x - size.width / 2f
        translationY = ringAt.y - size.height / 2f
        scaleX = ringScale
        scaleY = ringScale
        this.alpha = alphaIn
      },
      ink,
    )
    Text(
      "Replay",
      Modifier.graphicsLayer {
        translationX = wordAt.x - size.width / 2f
        translationY = wordAt.y - size.height / 2f
        scaleX = wordScale
        scaleY = wordScale
        alpha = alphaIn
      },
      style = ReplayStyle(big.sp),
      color = ink,
      maxLines = 1,
    )
  }
}

/** What has already arrived on this visit, so a row built again on the way back doesn't arrive twice. */
private val LocalArrived = staticCompositionLocalOf { mutableSetOf<Any>() }

/** Which period's page this is, so its numbers are told apart from another period's. */
private val LocalPeriod = staticCompositionLocalOf { "" }

/** A number on this page: rolls in once per visit (see RollingNumber), then only its changes roll. */
@Composable
private fun Roll(value: Int, style: TextStyle, color: Color, name: String, delayMs: Long = 0) =
  RollingNumber(value, style, color, delayMs = delayMs, key = "${LocalPeriod.current}/$name", rolled = LocalArrived.current)

/**
 * Arrives once: rises a little and comes into focus on a soft spring, [order] steps after the
 * first. Counted as arrived as soon as it starts, so a row built again later is simply there.
 */
@Composable
private fun Modifier.arrive(name: String, ready: Boolean, order: Int = 0): Modifier {
  val reduced = LocalReducedMotion.current
  val arrived = LocalArrived.current
  val key = "${LocalPeriod.current}/$name"
  val p = remember(key) { Animatable(if (reduced || key in arrived) 1f else 0f) }
  LaunchedEffect(key, ready) {
    if (!ready || p.value >= 1f) return@LaunchedEffect
    arrived += key
    delay(order.coerceAtMost(6) * 70L)
    p.animateTo(1f, spring(dampingRatio = .82f, stiffness = 90f))
  }
  return graphicsLayer {
    val v = p.value
    alpha = v.coerceIn(0f, 1f)
    translationY = (1f - v) * 26.dp.toPx()
    val s = .965f + .035f * v
    scaleX = s
    scaleY = s
  }
}

/** The period as a title: "This week", "Last week", "6 – 12 Oct", "September", "2025". */
internal fun periodTitle(span: ReplaySpan, back: Int, now: Long, zone: ZoneId): String {
  val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val (start, end) = com.sh1vvy.daylight.core.replayPeriod(span, today, back)
  return when (span) {
    ReplaySpan.WEEK ->
      when (back) {
        0 -> "This week"
        1 -> "Last week"
        else -> dayRange(start, end.minusDays(1))
      }
    ReplaySpan.MONTH -> if (back == 0) "This month" else start.month.getDisplayName(DateText.FULL, Locale.getDefault()) + if (start.year != today.year) " ${start.year}" else ""
    ReplaySpan.YEAR -> if (back == 0) "This year" else "${start.year}"
  }
}

private fun dayRange(from: LocalDate, to: LocalDate): String {
  val day = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
  return if (from.month == to.month) "${from.dayOfMonth} – ${to.format(day)}" else "${from.format(day)} – ${to.format(day)}"
}

/** The sentence over the big number, which also says which period this is. */
private fun headlineWords(r: Replay, back: Int): String {
  val word = spanWord(r.span)
  return when {
    back == 0 -> "So far this $word, you've listened for"
    r.span == ReplaySpan.WEEK && back == 1 -> "Last week, you listened for"
    r.span == ReplaySpan.WEEK -> "The week of ${r.start.format(DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault()))}, you listened for"
    r.span == ReplaySpan.MONTH -> "In ${r.start.month.getDisplayName(DateText.FULL, Locale.getDefault())}, you listened for"
    else -> "In ${r.start.year}, you listened for"
  }
}

@Composable
private fun ReplayEmpty(nothing: Boolean, ready: Boolean) {
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxSize().padding(horizontal = Space.page).arrive("empty", ready), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
      if (nothing) "Play some music. Your Replay begins after a few songs." else "Not enough listening here yet.",
      style = Words.copy(fontSize = 17.sp, textAlign = TextAlign.Center),
      color = c.muted,
    )
  }
}

internal fun spanWord(span: ReplaySpan) = when (span) { ReplaySpan.WEEK -> "week"; ReplaySpan.MONTH -> "month"; ReplaySpan.YEAR -> "year" }

/** The story's opening: the time you listened, its figures and your artists. */
private fun LazyListScope.replayLead(
  r: Replay,
  back: Int,
  hintOlder: Boolean,
  ready: Boolean,
  portrait: (String) -> String?,
  onPlayTracks: (List<Track>, Int) -> Unit,
) {
  item("minutes") { Box(Modifier.arrive("minutes", ready, 0)) { Headline(r, back, hintOlder, ready) } }
  item("figures") { Box(Modifier.arrive("figures", ready, 1)) { Figures(r, ready) } }
  if (r.artists.isNotEmpty()) {
    item("artists-head") { Heading(if (r.artists.size == 1) "Your artist" else "Your top artists", ready, "artists-head") }
    item("artist-1") { Box(Modifier.arrive("artist-1", ready, 1)) { LeadArtist(r.artists.first(), portrait(r.artists.first().name), onPlayTracks) } }
    itemsIndexed(r.artists.drop(1).take(4), key = { _, a -> "artist:${a.name}" }) { i, a ->
      Box(Modifier.arrive("artist:${a.name}", ready, 2 + i)) { ArtistRow(i + 2, a, portrait(a.name), ready, onPlayTracks) }
    }
  }
}

/**
 * The rest of the story, from your top songs to the play button. [opening] when it starts a column of
 * its own (a tablet's spread), so its first heading sits level with the minutes beside it.
 */
private fun LazyListScope.replayRest(
  r: Replay,
  ready: Boolean,
  genres: List<RankedGenre>,
  onPlayTracks: (List<Track>, Int) -> Unit,
  opening: Boolean = false,
  onShare: () -> Unit,
) {
  if (r.songs.isNotEmpty()) {
    val top = r.songs.take(10)
    item("songs-head") { Heading("Your top songs", ready, "songs-head", top = if (opening) 16.dp else 56.dp) }
    item("song-1") { Box(Modifier.arrive("song-1", ready, 1)) { LeadSong(top.first(), ready) { onPlayTracks(top.map { it.track }, 0) } } }
    itemsIndexed(top.drop(1), key = { _, s -> "song:${s.track.key}" }) { i, s ->
      Box(Modifier.arrive("song:${s.track.key}", ready, 2 + i)) { SongRow(i + 2, s, ready) { onPlayTracks(top.map { it.track }, i + 1) } }
    }
  }
  if (genres.isNotEmpty()) item("genres") { Box(Modifier.arrive("genres", ready, 0)) { Genres(genres, ready) } }
  if (r.albums.size >= 2) {
    item("albums-head") { Heading("Albums you came back to", ready, "albums-head") }
    itemsIndexed(r.albums.take(5), key = { _, a -> "album:${a.id}" }) { i, a -> Box(Modifier.arrive("album:${a.id}", ready, 1 + i)) { AlbumRow(i + 1, a, ready) } }
  }
  item("ridges") { Box(Modifier.arrive("ridges", ready, 0)) { Ridges(r, ready) } }
  item("days") { Box(Modifier.arrive("days", ready, 0)) { Days(r, ready) } }
  item("facts") { Box(Modifier.arrive("facts", ready, 0)) { Facts(r, ready) } }
  item("play") {
    val songs = r.songs.map { it.track }.take(100)
    Row(Modifier.fillMaxWidth().padding(top = 40.dp).arrive("play", ready, 1), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
      PlayPill("Play this ${spanWord(r.span)}") { onPlayTracks(songs, 0) }
      Spacer(Modifier.width(12.dp))
      ShareButton(onShare)
    }
  }
}

/**
 * While the Last.fm history comes in (in the background, over minutes or a few hours), a quiet line
 * under the header: Replay's ring turning, how far it has got, and a hairline of the page's light
 * filling on a slow spring. The numbers below grow as it lands.
 */
@Composable
private fun ReplayBuilding(progress: com.sh1vvy.daylight.next.data.LastFmImport) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val fraction = if (progress.total > 0) (progress.kept.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
  val filled by androidx.compose.animation.core.animateFloatAsState(
    fraction,
    if (reduced) androidx.compose.animation.core.snap() else spring(dampingRatio = 1f, stiffness = 40f),
    label = "replay-building",
  )
  fun count(n: Long) = String.format(java.util.Locale.getDefault(), "%,d", n)
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 6.dp, bottom = 12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      ReplayRing(Modifier.size(20.dp), c.accent, animate = !reduced)
      Text("Your Replay is building", Modifier.padding(start = 10.dp).weight(1f), style = Words.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.text)
      RollingNumber((fraction * 100).toInt(), ReplayStyle(15.sp), c.text)
      Text("%", style = ReplayStyle(15.sp), color = c.text)
    }
    Text(
      "${count(progress.kept)} of ${count(progress.total)} listens from Last.fm",
      Modifier.padding(start = 30.dp, top = 2.dp),
      style = Words.copy(fontSize = 12.sp),
      color = c.muted,
    )
    Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(3.dp).background(c.text.copy(alpha = .1f), DaylightShape.Capsule)) {
      Box(
        Modifier.fillMaxHeight().fillMaxWidth(filled)
          .glow(c.accent, alpha = .45f, spread = .5f)
          .background(Brush.horizontalGradient(listOf(c.accent.copy(alpha = .5f), c.accent)), DaylightShape.Capsule)
      )
    }
  }
}

@Composable
private fun Headline(r: Replay, back: Int, hintOlder: Boolean, ready: Boolean) {
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 20.dp)) {
    Text(headlineWords(r, back), style = Words.copy(fontSize = 16.sp), color = c.muted)
    // A year of a long history runs to six figures: the number steps down so the word still fits beside it.
    val size = when { r.minutes < 10_000 -> 88.sp; r.minutes < 100_000 -> 72.sp; else -> 60.sp }
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
      Roll(if (ready) r.minutes else 0, ReplayStyle(size), c.text, "minutes")
      Text("minutes", Modifier.padding(start = 10.dp, bottom = 17.dp * size.value / 88f), style = Words.copy(fontSize = 18.sp), color = c.text, maxLines = 1, softWrap = false)
    }
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
      r.minutesBefore?.takeIf { it > 0 }?.let { before ->
        val change = ((r.minutes - before) * 100f / before).toInt()
        val what = "the ${spanWord(r.span)} before"
        val line = when {
          change > 0 -> "$change% more than $what"
          change < 0 -> "${-change}% less than $what"
          else -> "The same as $what"
        }
        Text(line, Modifier.background(c.surfaceHigh.copy(alpha = .7f), DaylightShape.Capsule).padding(horizontal = 14.dp, vertical = 7.dp), style = Words.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = c.text)
        Spacer(Modifier.width(12.dp))
      }
      // A quiet word that there's more behind, the first time you're on the newest period.
      if (hintOlder) Text("Swipe for earlier", style = Words.copy(fontSize = 13.sp), color = c.muted.copy(alpha = .7f))
    }
  }
}

@Composable
private fun Figures(r: Replay, ready: Boolean) {
  val c = LocalDaylightColors.current
  val figures =
    listOf(
      r.plays to if (r.plays == 1) "play" else "plays",
      r.distinctSongs to if (r.distinctSongs == 1) "song" else "songs",
      r.distinctArtists to if (r.distinctArtists == 1) "artist" else "artists",
      r.activeDays to if (r.activeDays == 1) "day" else "days",
    )
  // Four across while they fit; a long history's year ("19,706 plays") goes two by two instead.
  val across = if (figures.maxOf { it.first } >= 10_000) 2 else 4
  Column(
    Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = 26.dp)
      .background(c.surface.copy(alpha = .62f), RoundedCornerShape(28.dp))
      .padding(horizontal = 18.dp, vertical = 18.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    figures.chunked(across).forEachIndexed { row, line ->
      Row {
        line.forEachIndexed { i, (value, label) -> Figure(value, label, ready, row * across + i, Modifier.weight(1f)) }
      }
    }
  }
}

@Composable
private fun Figure(value: Int, label: String, ready: Boolean, order: Int, modifier: Modifier) {
  val c = LocalDaylightColors.current
  Column(modifier) {
    Roll(if (ready) value else 0, ReplayStyle(28.sp), c.text, "figure:$label", delayMs = 260L + order * 90L)
    Text(label, Modifier.padding(top = 2.dp), style = Words.copy(fontSize = 13.sp), color = c.muted)
  }
}

@Composable
private fun Heading(words: String, ready: Boolean, key: String, top: androidx.compose.ui.unit.Dp = 56.dp) {
  val c = LocalDaylightColors.current
  Text(words, Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = top, bottom = 16.dp).arrive(key, ready, 0), style = ReplayStyle(26.sp), color = c.accent)
}

/** A slow, steady breath (one every six seconds) for things that should feel alive without asking for attention. */
@Composable
private fun rememberBreath(): State<Float> {
  val reduced = LocalReducedMotion.current
  val clock = rememberAmbientClock(!reduced)
  return remember { derivedStateOf { .5f + .5f * sin(clock.value * 2f * Math.PI.toFloat() / 6f) } }
}

@Composable
private fun LeadArtist(a: com.sh1vvy.daylight.core.RankedArtist, photo: String?, onPlayTracks: (List<Track>, Int) -> Unit) {
  val c = LocalDaylightColors.current
  val breath = rememberBreath()
  Column(
    Modifier.fillMaxWidth().padding(horizontal = Space.page).pressable(onClickLabel = "Play ${a.name}") { if (a.songs.isNotEmpty()) onPlayTracks(a.songs.shuffled(), 0) },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(Modifier.padding(top = 8.dp).size(232.dp), contentAlignment = Alignment.Center) {
      // A glow that breathes slowly behind the portrait.
      Box(
        Modifier.matchParentSize()
          .graphicsLayer {
            val s = 1.04f + .05f * breath.value
            scaleX = s
            scaleY = s
          }
          .glow(c.accent, alpha = .30f + .12f * breath.value, spread = .66f)
      )
      AsyncImage(artworkAt(photo, 640), a.name, Modifier.size(212.dp).clip(DaylightShape.Sun).background(c.surface), contentScale = ContentScale.Crop)
    }
    Text(a.name, Modifier.padding(top = 18.dp), style = ReplayStyle(34.sp).copy(textAlign = TextAlign.Center), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
      Roll(a.plays, ReplayStyle(18.sp, 500), c.text, "lead-artist:${a.name}", delayMs = 300)
      Text(" plays · ${duration(a.minutes)}", style = Words.copy(fontSize = 15.sp), color = c.muted)
    }
  }
}

@Composable
private fun RankedRow(rank: Int, title: String, subtitle: String, trailing: Int?, trailingWord: String, label: String, ready: Boolean, onClick: (() -> Unit)?, cover: @Composable () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth().then(if (onClick != null) Modifier.pressable(onClickLabel = label, onClick = onClick) else Modifier).padding(horizontal = Space.page, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text("$rank", Modifier.width(32.dp), style = ReplayStyle(20.sp), color = c.muted, maxLines = 1)
    Box(Modifier.size(54.dp)) { cover() }
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(title, style = Words.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (subtitle.isNotBlank()) Text(subtitle, style = Words.copy(fontSize = 13.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (trailing != null)
      Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.Bottom) {
        Roll(if (ready) trailing else 0, ReplayStyle(17.sp, 500), c.text, "row:$label", delayMs = 200)
        Text(" $trailingWord", style = Words.copy(fontSize = 13.sp), color = c.muted)
      }
  }
}

@Composable
private fun ArtistRow(rank: Int, a: com.sh1vvy.daylight.core.RankedArtist, photo: String?, ready: Boolean, onPlayTracks: (List<Track>, Int) -> Unit) {
  val c = LocalDaylightColors.current
  RankedRow(rank, a.name, duration(a.minutes), a.plays, "plays", "Play ${a.name}", ready, { if (a.songs.isNotEmpty()) onPlayTracks(a.songs.shuffled(), 0) }) {
    AsyncImage(artworkAt(photo, 256), a.name, Modifier.fillMaxSize().clip(DaylightShape.Sun).background(c.surface), contentScale = ContentScale.Crop)
  }
}

@Composable
private fun LeadSong(s: com.sh1vvy.daylight.core.RankedSong, ready: Boolean, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  val breath = rememberBreath()
  Column(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Play ${s.track.title}", onClick = onClick).padding(horizontal = Space.page, vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(Modifier.size(232.dp), contentAlignment = Alignment.Center) {
      Box(Modifier.matchParentSize().glow(c.accent, alpha = .26f + .10f * breath.value, spread = .66f))
      AsyncImage(artworkAt(s.track.artwork, 640), null, Modifier.size(208.dp).clip(DaylightShape.pane(208.dp)).background(c.surface), contentScale = ContentScale.Crop)
    }
    Text(stageTitle(s.track.title), Modifier.padding(top = 16.dp), style = ReplayStyle(26.sp).copy(textAlign = TextAlign.Center), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(s.track.artist, Modifier.padding(top = 4.dp), style = Words.copy(fontSize = 15.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
      Roll(if (ready) s.plays else 0, ReplayStyle(20.sp), c.accent, "lead-song:${s.track.key}", delayMs = 300)
      Text(" plays", style = Words.copy(fontSize = 14.sp), color = c.muted)
    }
  }
}

@Composable
private fun SongRow(rank: Int, s: com.sh1vvy.daylight.core.RankedSong, ready: Boolean, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  RankedRow(rank, stageTitle(s.track.title), s.track.artist, s.plays, "plays", "Play ${s.track.title}", ready, onClick) {
    AsyncImage(artworkAt(s.track.artwork, 256), null, Modifier.fillMaxSize().clip(DaylightShape.pane(54.dp)).background(c.surface), contentScale = ContentScale.Crop)
  }
}

@Composable
private fun AlbumRow(rank: Int, a: com.sh1vvy.daylight.core.RankedAlbum, ready: Boolean) {
  val c = LocalDaylightColors.current
  RankedRow(rank, a.title, a.artist, a.plays, "plays", a.title, ready, null) {
    AsyncImage(artworkAt(a.artwork, 256), null, Modifier.fillMaxSize().clip(DaylightShape.pane(54.dp)).background(c.surface), contentScale = ContentScale.Crop)
  }
}

/**
 * Top genres as capsules (the shape Daylight gives genres), each in its own steady colour and as
 * long as its share, growing out one after another. From Apple Music's genre for each artist.
 */
@Composable
private fun Genres(genres: List<RankedGenre>, ready: Boolean) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val arrived = LocalArrived.current
  val key = "${LocalPeriod.current}/genres:${genres.joinToString { it.name }}"
  val grow = remember(key) { genres.map { Animatable(if (reduced || key in arrived) 1f else 0f) } }
  LaunchedEffect(grow, ready) {
    if (!ready || grow.all { it.value >= 1f }) return@LaunchedEffect
    arrived += key
    grow.forEachIndexed { i, g ->
      launch {
        delay(i * 90L)
        g.animateTo(1f, spring(.8f, 70f))
      }
    }
  }
  val most = genres.maxOf { it.share }
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
    Text("Your top genres", Modifier.padding(top = 56.dp, bottom = 16.dp), style = ReplayStyle(26.sp), color = c.accent)
    genres.forEachIndexed { i, g ->
      val tint = moodTint(g.name)
      val fill = lerp(c.background, tint.glow, .55f)
      val ink = if (fill.luminance() > .45f) Color(0xFF17120F) else Color(0xFFFFF6EE)
      Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f)) {
          val full = maxWidth
          Box(
            Modifier.height(50.dp)
              .width(full * (.42f + .58f * g.share / most) * grow[i].value.coerceIn(0f, 1.05f))
              .background(fill, DaylightShape.Capsule)
              .padding(horizontal = 18.dp),
            contentAlignment = Alignment.CenterStart,
          ) {
            Text(g.name, style = ReplayStyle(18.sp, 500), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        Row(Modifier.width(64.dp).padding(start = 10.dp), verticalAlignment = Alignment.Bottom) {
          Roll(if (ready) Math.round(g.share * 100) else 0, ReplayStyle(20.sp), c.text, "genre:${g.name}", delayMs = 150L + i * 90L)
          Text("%", style = Words.copy(fontSize = 14.sp), color = c.muted)
        }
      }
    }
    Text("Genres from Apple Music, by artist", Modifier.padding(top = 4.dp), style = Words.copy(fontSize = 12.sp), color = c.muted.copy(alpha = .75f))
  }
}

internal fun duration(minutes: Int): String =
  if (minutes < 60) "$minutes min" else "${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""

internal fun hourName(h: Int) = when (h) { 0 -> "midnight"; 12 -> "noon"; else -> "${(h + 11) % 12 + 1} ${if (h < 12) "am" else "pm"}" }

/** "Your favourite time to listen was 2 am": the hour's sky, then the day's hours. */
@Composable
private fun Ridges(r: Replay, ready: Boolean) {
  val c = LocalDaylightColors.current
  val peak = r.clock.indices.maxBy { r.clock[it] }
  if (r.clock[peak] <= 0) return
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
    Text(
      buildAnnotatedString {
        append("Your favourite time to listen was ")
        withStyle(SpanStyle(color = c.accent)) { append(hourName(peak)) }
      },
      Modifier.padding(top = 56.dp),
      style = ReplayStyle(26.sp),
      color = c.text,
    )
    HourSky(peak, ready, "sky", Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp).size(176.dp))
    HourStrip(r.clock, ready, "hours", Modifier.padding(top = 4.dp))
  }
}

/** Meteocons (MIT, Bas Milius) for each part of the day, as Lottie in res/raw. */
internal fun hourSky(hour: Int): Int =
  when (hour) {
    in 0..4 -> R.raw.meteocons_starry_night
    in 5..7 -> R.raw.meteocons_sunrise
    in 8..16 -> R.raw.meteocons_clear_day
    in 17..19 -> R.raw.meteocons_sunset
    in 20..21 -> R.raw.meteocons_moonrise
    else -> R.raw.meteocons_clear_night
  }

/**
 * The sky at that hour, animated (Meteocons' starry night, sunrise, day, sunset, moonrise), over a
 * soft glow of the page's light. It rises in once, then plays on a gentle loop; still with reduced
 * motion or [animate] off. The horizon line takes the page's own muted ink.
 */
@Composable
internal fun HourSky(hour: Int, ready: Boolean, name: String, modifier: Modifier = Modifier, animate: Boolean = true) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val arrived = LocalArrived.current
  val key = "${LocalPeriod.current}/$name"
  val rise = remember(key) { Animatable(if (reduced || key in arrived || !animate) 1f else 0f) }
  LaunchedEffect(rise, ready) {
    if (!ready || rise.value >= 1f) return@LaunchedEffect
    arrived += key
    rise.animateTo(1f, spring(dampingRatio = .7f, stiffness = 90f))
  }
  val composition by com.airbnb.lottie.compose.rememberLottieComposition(com.airbnb.lottie.compose.LottieCompositionSpec.RawRes(hourSky(hour)))
  val horizon = c.muted.copy(alpha = .7f).toArgb()
  val tint =
    com.airbnb.lottie.compose.rememberLottieDynamicProperties(
      com.airbnb.lottie.compose.rememberLottieDynamicProperty(com.airbnb.lottie.LottieProperty.COLOR, horizon, "Layer 2", "**")
    )
  Box(
    modifier.graphicsLayer {
      val v = rise.value
      alpha = v.coerceIn(0f, 1f)
      scaleX = .8f + .2f * v
      scaleY = .8f + .2f * v
      translationY = (1f - v) * 24.dp.toPx()
    },
    contentAlignment = Alignment.Center,
  ) {
    Box(Modifier.matchParentSize().glow(c.accent, alpha = .22f, spread = .6f))
    com.airbnb.lottie.compose.LottieAnimation(
      composition,
      Modifier.fillMaxSize(),
      isPlaying = animate && !reduced,
      iterations = com.airbnb.lottie.compose.LottieConstants.IterateForever,
      dynamicProperties = tint,
    )
  }
}

/**
 * The day's 24 hours as slim rounded capsules, each as tall as the minutes in that hour. They rise
 * one after another left to right; then your hour lights in gold to pink with its minutes above
 * it. Tap or hold and slide along to read any hour; let go and the light returns to yours.
 */
@Composable
private fun HourStrip(clock: List<Int>, ready: Boolean, name: String, modifier: Modifier = Modifier) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val arrived = LocalArrived.current
  val key = "${LocalPeriod.current}/$name"
  val still = reduced || key in arrived
  val peak = clock.indices.maxBy { clock[it] }
  val most = clock.max().coerceAtLeast(1)
  val heights = remember(key) { List(24) { Animatable(if (still) 1f else 0f) } }
  val lit = remember(key) { Animatable(if (still) 1f else 0f) }
  var looking by remember { mutableStateOf<Int?>(null) }
  val scope = rememberCoroutineScope()
  var home by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  LaunchedEffect(heights, ready) {
    if (!ready || heights.all { it.value >= 1f }) return@LaunchedEffect
    arrived += key
    heights.forEachIndexed { h, bar ->
      launch {
        delay(h * 26L)
        bar.animateTo(1f, spring(dampingRatio = .6f, stiffness = 120f))
      }
    }
    delay(24 * 26L + 250)
    lit.animateTo(1f, tween(500))
  }
  val shown = looking ?: peak
  val gold = Color(0xFFFFB45B)
  val pink = Color(0xFFFF8FB0)
  Column(modifier.fillMaxWidth()) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(26.dp)) {
      val x = (maxWidth * ((shown + .5f) / 24f) - 60.dp).coerceIn(0.dp, maxWidth - 120.dp)
      Text(
        "${hourName(shown)} · ${clock[shown]} min",
        Modifier.offset(x = x).width(120.dp).graphicsLayer { alpha = lit.value },
        style = Words.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
        color = if (looking != null) c.text else c.accent,
        maxLines = 1,
      )
    }
    Canvas(
      Modifier.fillMaxWidth().height(96.dp)
        .pageGate()
        .pointerInput(Unit) {
          fun hourAt(x: Float) = (x / size.width * 24f).toInt().coerceIn(0, 23)
          detectTapGestures { o ->
            home?.cancel()
            looking = hourAt(o.x)
            home = scope.launch {
              delay(2400)
              looking = null
            }
          }
        }
        .pointerInput(Unit) {
          fun hourAt(x: Float) = (x / size.width * 24f).toInt().coerceIn(0, 23)
          detectDragGesturesAfterLongPress(
            onDragStart = {
              home?.cancel()
              looking = hourAt(it.x)
            },
            onDrag = { change, _ -> looking = hourAt(change.position.x) },
            onDragEnd = { home = scope.launch { delay(700); looking = null } },
            onDragCancel = { looking = null },
          )
        }
    ) {
      val slot = size.width / 24f
      val bar = (slot * .52f).coerceAtMost(9.dp.toPx())
      val floor = bar
      for (h in 0 until 24) {
        val v = clock[h].toFloat() / most
        val hgt = (floor + (size.height - floor) * kotlin.math.sqrt(v) * heights[h].value).coerceAtLeast(floor)
        val x = h * slot + (slot - bar) / 2f
        val top = size.height - hgt
        val on = h == shown
        if (on && lit.value > 0f) {
          // The lit hour glows a little into the page.
          drawRoundRect(Brush.verticalGradient(listOf(pink.copy(alpha = .0f), pink.copy(alpha = .28f * lit.value)), startY = top - 12.dp.toPx(), endY = size.height), Offset(x - bar * .6f, top - 6.dp.toPx()), Size(bar * 2.2f, hgt + 6.dp.toPx()), CornerRadius(bar * 1.1f))
          drawRoundRect(Brush.verticalGradient(listOf(lerp(c.text.copy(alpha = .3f), gold, lit.value), lerp(c.text.copy(alpha = .3f), pink, lit.value)), startY = top, endY = size.height), Offset(x, top), Size(bar, hgt), CornerRadius(bar / 2f))
        } else drawRoundRect(c.text.copy(alpha = if (clock[h] > 0) .26f else .1f), Offset(x, top), Size(bar, hgt), CornerRadius(bar / 2f))
      }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
      listOf(0 to "12am", 6 to "6am", 12 to "12pm", 18 to "6pm").forEach { (h, label) ->
        Text(label, Modifier.offset(x = maxWidth * ((h + .5f) / 24f) - 20.dp).width(40.dp), style = Words.copy(fontSize = 11.sp, textAlign = TextAlign.Center), color = c.muted)
      }
    }
  }
}

/** Day by day (month by month for a year), the busiest lit. */
@Composable
private fun Days(r: Replay, ready: Boolean) {
  val c = LocalDaylightColors.current
  val year = r.span == ReplaySpan.YEAR
  val values = if (year) (1..12).map { m -> r.days.filter { it.first.monthValue == m }.sumOf { it.second } } else r.days.map { it.second }
  if (values.count { it > 0 } < 2) return
  val peak = values.indices.maxBy { values[it] }
  val busiest =
    if (year) "${java.time.Month.of(peak + 1).getDisplayName(DateText.FULL, Locale.getDefault())}, ${duration(values[peak])}"
    else r.days[peak].first.let { "${it.dayOfWeek.getDisplayName(DateText.FULL, Locale.getDefault())}, ${duration(values[peak])}" }
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
    Text(if (year) "Month by month" else "Day by day", Modifier.padding(top = 56.dp, bottom = 6.dp), style = ReplayStyle(26.sp), color = c.accent)
    Text("Your biggest: $busiest", style = Words.copy(fontSize = 17.sp), color = c.text)
    Column(Modifier.padding(top = 22.dp)) {
      Bars(if (r.span == ReplaySpan.WEEK) values + List(7 - values.size) { 0 } else values, peak, ready, "days")
      if (r.span == ReplaySpan.WEEK)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
          java.time.DayOfWeek.entries.forEach { Text(it.getDisplayName(DateText.NARROW, Locale.getDefault()), Modifier.weight(1f), style = Words.copy(fontSize = 12.sp, textAlign = TextAlign.Center), color = c.muted) }
        }
    }
  }
}

/** Bars that rise one after another on a soft spring, settling with a little give; once per visit. */
@Composable
private fun Bars(values: List<Int>, peak: Int, ready: Boolean, name: String) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val arrived = LocalArrived.current
  val key = "${LocalPeriod.current}/bars:$name"
  val heights = remember(key, values.size) { values.map { Animatable(if (reduced || key in arrived) 1f else 0f) } }
  LaunchedEffect(heights, ready) {
    if (!ready || heights.all { it.value >= 1f }) return@LaunchedEffect
    arrived += key
    heights.forEachIndexed { i, h ->
      launch {
        delay(i * 28L)
        h.animateTo(1f, spring(dampingRatio = .62f, stiffness = 110f))
      }
    }
  }
  val most = (values.maxOrNull() ?: 0).coerceAtLeast(1)
  Canvas(Modifier.fillMaxWidth().height(116.dp)) {
    val slot = size.width / values.size
    val bar = (slot * .58f).coerceAtMost(26.dp.toPx())
    val floor = 4.dp.toPx()
    values.forEachIndexed { i, v ->
      val grow = heights[i].value
      val h = if (v <= 0) floor else (size.height * v / most * grow).coerceAtLeast(floor)
      val x = i * slot + (slot - bar) / 2
      val top = size.height - h
      if (i == peak)
        drawRoundRect(Brush.verticalGradient(listOf(lerp(c.accent, Sun, .3f), c.accent), startY = top, endY = size.height), Offset(x, top), Size(bar, h), CornerRadius(bar / 2, bar / 2))
      else drawRoundRect(c.text.copy(alpha = if (v > 0) .24f else .08f), Offset(x, top), Size(bar, h), CornerRadius(bar / 2, bar / 2))
    }
  }
}

/** The smaller things worth knowing, each only when there's something real to say. */
@Composable
private fun Facts(r: Replay, ready: Boolean) {
  val facts = buildList {
    if (r.longestStreak >= 2) add(r.longestStreak to "days in a row")
    r.newArtists?.size?.takeIf { it > 0 }?.let { add(it to if (it == 1) "artist new to you" else "artists new to you") }
    r.songs.firstOrNull()?.takeIf { it.plays >= 3 }?.let { add(it.plays to "plays of your top song") }
    if (r.skips > 0) add(r.skips to if (r.skips == 1) "song skipped" else "songs skipped")
  }
  if (facts.isEmpty()) return
  val c = LocalDaylightColors.current
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.page)) {
    Text("A few more", Modifier.padding(top = 56.dp, bottom = 4.dp), style = ReplayStyle(26.sp), color = c.accent)
    facts.chunked(2).forEachIndexed { row, pair ->
      Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        pair.forEachIndexed { i, (n, what) -> Fact(n, what, ready, row * 2 + i, Modifier.weight(1f)) }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun Fact(number: Int, words: String, ready: Boolean, order: Int, modifier: Modifier) {
  val c = LocalDaylightColors.current
  Column(modifier.background(c.surface.copy(alpha = .62f), RoundedCornerShape(28.dp)).padding(horizontal = 20.dp, vertical = 18.dp)) {
    Roll(if (ready) number else 0, ReplayStyle(40.sp), c.text, "fact:$words", delayMs = 120L + order * 110L)
    Text(words, Modifier.padding(top = 4.dp), style = Words.copy(fontSize = 14.sp), color = c.muted)
  }
}

@Composable
private fun PlayPill(label: String, onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.height(54.dp).glow(c.accent, alpha = .35f, spread = .6f).pressable(onClickLabel = label, onClick = onClick).background(c.accent, DaylightShape.Capsule).padding(start = 22.dp, end = 26.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = c.onAccent)
    Text(label, Modifier.padding(start = 8.dp), style = Words.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), color = c.onAccent)
  }
}

@Composable
private fun ShareButton(onClick: () -> Unit) {
  val c = LocalDaylightColors.current
  Box(
    Modifier.size(54.dp).pressable(onClickLabel = "Share your Replay", onClick = onClick).background(c.surfaceHigh, CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    Icon(Icons.Rounded.IosShare, "Share", Modifier.size(22.dp), tint = c.text)
  }
}

/** The light's circle (empty when it has folded away), as the clip that keeps Replay's touches inside it. */
private class LightOutline(private val circle: Rect) : androidx.compose.ui.graphics.Shape {
  override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
    androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(circle, CornerRadius(circle.width / 2f)))
}
