// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.sh1vvy.daylight.next.design.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * A Daylight FM station's name, set as the wordmark is: "daylight" in its own setting and the
 * station's call sign in a slim outlined tag ("FM", "FM · LIVE", "HIP HOP"…). The tag is centred
 * on the middle of the word's letters, measured from its baseline, so it sits level with
 * "daylight" whatever the size. [size] is the wordmark's type size; the tag scales from it.
 */
/**
 * Standard station call sign tag pill: outlined slim rounded tag with exact typography and padding.
 */
@Composable
internal fun StationTag(
  sign: String,
  ink: Color,
  unit: Float,
  modifier: Modifier = Modifier,
) {
  val fontSize = maxOf(8.5f, unit * .34f).sp
  val corner = maxOf(3.dp, (unit * .16f).dp)
  val padH = maxOf(4.5.dp, (unit * .24f).dp)
  val padV = maxOf(1.5.dp, (unit * .1f).dp)
  Box(
    modifier
      .border(1.dp, ink.copy(alpha = .5f), RoundedCornerShape(corner))
      .padding(horizontal = padH, vertical = padV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      sign,
      style =
        TextStyle(
          fontFamily = WordmarkFont,
          fontSize = fontSize,
          letterSpacing = .14.em,
          fontWeight = FontWeight.SemiBold,
          lineHeight = fontSize,
          // Only the capitals' own height inside the tag, so they sit in its middle.
          lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        ),
      color = ink,
      maxLines = 1,
    )
  }
}

/**
 * A Daylight FM station's name, set as the wordmark is: "daylight" in its own setting and the
 * station's call sign in a slim outlined tag ("FM", "FM · LIVE", "HIP HOP"…). The tag is centred
 * on the middle of the word's letters, measured from its baseline, so it sits level with
 * "daylight" whatever the size. [size] is the wordmark's type size; the tag scales from it.
 */
@Composable
internal fun StationLockup(sign: String, ink: Color, size: TextUnit, modifier: Modifier = Modifier) {
  val unit = size.value
  Layout(
    {
      Text("daylight", style = TextStyle(fontFamily = WordmarkFont, fontSize = size, letterSpacing = (-0.05).em, lineHeight = size), color = ink, maxLines = 1)
      StationTag(sign = sign, ink = ink, unit = unit)
    },
    modifier,
  ) { measurables, constraints ->
    val word = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
    val tag = measurables[1].measure(Constraints())
    val gap = maxOf(4.dp.roundToPx(), (unit * .32f).dp.roundToPx())
    val baseline = word[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: word.height
    // Between the x-height and the ascenders: where the eye puts the middle of "daylight".
    val tagTop = (baseline - (unit * .31f).sp.toPx() - tag.height / 2f).roundToInt()
    val top = minOf(0, tagTop)
    layout(word.width + gap + tag.width, maxOf(word.height, tagTop + tag.height) - top) {
      word.place(0, -top)
      tag.place(word.width + gap, tagTop - top)
    }
  }
}


/**
 * A station's own cover (one per station) and how words sit on it: the ink, and a
 * feathered veil behind them where the cover alone wouldn't keep them readable (measured on each
 * cover so every line clears 4.5:1, the small label included). No veil on dark covers. [line] is
 * what the station is, in a few words.
 */
internal class StationArt(val drawable: Int, val ink: Color, val line: String, val veil: Color = Color.Black, val veilAlpha: Float = 0f)

private val DarkInk = Color(0xFF1A1614)
private val LightInk = Color(0xFFF4EFEA)
private val Ivory = Color(0xFFF5F0E8)

internal val STATION_ART =
  mapOf(
    "host" to StationArt(R.drawable.station_host, DarkInk, "your music, and the stories behind it", Ivory, .25f),
    "new" to StationArt(R.drawable.station_new, LightInk, "songs you haven't heard yet"),
    "local" to StationArt(R.drawable.station_local, LightInk, "what's playing around you", Color.Black, .55f),
    "pop" to StationArt(R.drawable.station_pop, LightInk, "new releases and the biggest hooks", Color.Black, .25f),
    "hiphop" to StationArt(R.drawable.station_hiphop, LightInk, "hip hop, with the stories"),
    "chill" to StationArt(R.drawable.station_chill, DarkInk, "slow, soft and easy. Just the music"),
    "goat" to StationArt(R.drawable.station_goat, LightInk, "the all-time greats. Just the music"),
  )

/**
 * What daylight.fm's page shows below a station, all of it real: music headlines (Pitchfork,
 * Billboard), the songs you know (so an hour can say how much is new to you), and the host's last
 * words with who said them and on which station.
 */
internal class FmExtras(
  val headlines: List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline> = emptyList(),
  val known: Set<String> = emptySet(),
  val hostLine: String? = null,
  val hostName: String? = null,
  val hostStation: String? = null,
)

/** Ink on the Sun: the darkest of its own colour, for the play button and the chosen chip. */
internal val OnSun = Color(0xFF3A1D05)

/**
 * daylight.fm's chip: the wordmark's lockup, and while a station plays a Sun dot beside it that
 * breathes (only then, and only while it's on screen).
 */
@Composable
internal fun FmChip(ink: Color, onAir: Boolean, chosen: Boolean) {
  val reduced = LocalReducedMotion.current
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (onAir) {
      val breath =
        if (reduced) null
        else rememberInfiniteTransition(label = "fm-chip").animateFloat(.35f, 1f, infiniteRepeatable(tween(1_600), RepeatMode.Reverse), label = "fm-dot")
      Box(Modifier.size(7.dp).graphicsLayer { alpha = breath?.value ?: 1f }.background(if (chosen) OnSun else Sun, CircleShape))
      Spacer(Modifier.width(7.dp))
    }
    StationLockup(sign = "FM", ink = ink, size = 16.sp)
  }
}

/**
 * Discover's daylight.fm: the whole page is the station on the dial. Its art fills the screen
 * below the chips (feathering into the sky above them) and crossfades with your finger as you
 * swipe to the next station; over it, low on the page, what's on now with its cover and how far
 * in, what comes next and when, and who's hosting. Tapping play tunes in, where the station is.
 */
@Composable
internal fun DaylightFmPage(
  stations: List<DaylightModel.StationTile>,
  onStation: (String) -> Unit,
  onAhead: () -> Unit,
  top: Dp,
  /** Whether the music is playing, so the station you're on says "listening" only while you are. */
  playing: Boolean,
  /** The page's colours, from the station on the dial's art. */
  page: DaylightColors,
  /** Told which station is on the dial as you swipe, so the page can take its light. */
  onDial: (String) -> Unit,
  extras: FmExtras,
  modifier: Modifier = Modifier,
  /** False while kept built out of sight: its clock stops. */
  shown: Boolean = true,
) {
  // The chip is there before the stations' programmes are written: a quiet line holds the page.
  if (stations.isEmpty())
    return Box(modifier.padding(top = top + 24.dp).padding(horizontal = room.margin)) {
      Text("Tuning in to the stations…", color = page.muted, style = MaterialTheme.typography.bodyLarge)
    }
  val start = remember { stations.indexOfFirst { it.active }.coerceAtLeast(0) }
  val pager = rememberPagerState(start) { stations.size }
  // One clock for the page, a tick a second while settled: paused during a swipe so nothing recomposes mid-gesture.
  val now by
    produceState(System.currentTimeMillis(), pager.isScrollInProgress, shown) {
      if (pager.isScrollInProgress || !shown) return@produceState
      while (true) {
        value = System.currentTimeMillis()
        delay(1_000 - value % 1_000)
      }
    }
  // The programmes stay written an hour ahead while you're here.
  LaunchedEffect(Unit) {
    while (true) {
      delay(5 * 60_000L)
      onAhead()
    }
  }
  val latestStations by rememberUpdatedState(stations)
  LaunchedEffect(pager) {
    snapshotFlow { pager.settledPage }.collect { pageIndex ->
      latestStations.getOrNull(pageIndex)?.let { s -> onDial(s.id) }
    }
  }
  val density = LocalDensity.current
  Box(modifier) {
    StationLight(stations, { pager.currentPage }, { pager.currentPageOffsetFraction }, with(density) { top.toPx() }, page.background, Modifier.fillMaxSize())
    HorizontalPager(
      pager,
      Modifier.fillMaxSize(),
      beyondViewportPageCount = 1,
      key = { stations[it].id },
      flingBehavior = androidx.compose.foundation.pager.PagerDefaults.flingBehavior(pager, snapAnimationSpec = spring(1f, 380f)),
    ) { i ->
      StationOnAir(stations[i], playing && stations[i].active, page.text, { now }, top, extras, Modifier.fillMaxSize()) { onStation(stations[i].id) }
    }
  }
}

/**
 * The station's art as the page's light: the one on the dial, and as you swipe, the next one coming
 * up through it. Masked so it rises out of the sky from the chips down; dimmed toward the bottom so
 * the words over it read.
 */
@Composable
private fun StationLight(stations: List<DaylightModel.StationTile>, page: () -> Int, offset: () -> Float, top: Float, deep: Color, modifier: Modifier) {
  val painters = stations.map { STATION_ART[it.id]?.let { art -> painterResource(art.drawable) } }
  Box(
    modifier
      .drawWithContent {
        val i = page()
        val f = offset()
        val next = (i + if (f >= 0f) 1 else -1).coerceIn(0, stations.lastIndex)
        fun art(index: Int, alpha: Float) {
          val painter = painters.getOrNull(index) ?: return
          val intrinsic = painter.intrinsicSize
          // Cropped to fill, as a cover is.
          val scale = maxOf(size.width / intrinsic.width, size.height / intrinsic.height)
          val w = intrinsic.width * scale
          val h = intrinsic.height * scale
          translate((size.width - w) / 2f, (size.height - h) / 2f) { with(painter) { draw(Size(w, h), alpha = alpha) } }
        }
        art(i, 1f)
        if (next != i) art(next, kotlin.math.abs(f).coerceIn(0f, 1f))
        // The art is the whole page. Behind the title it settles a little into the page's own
        // colour so the words over it read; toward the bottom it falls into that colour, which the
        // dock and mini player wear too, so there's no edge anywhere.
        drawRect(Brush.verticalGradient(0f to deep.copy(alpha = .55f), (top + 24.dp.toPx()) / size.height to deep.copy(alpha = 0f)))
        drawRect(Brush.verticalGradient(.32f to deep.copy(alpha = 0f), .68f to deep.copy(alpha = .8f), 1f to deep))
      }
  )
}

/** One station on the page: its name, its host, what's on and what's next, and the way in. */
@Composable
private fun StationOnAir(station: DaylightModel.StationTile, listening: Boolean, ink: Color, now: () -> Long, top: Dp, extras: FmExtras, modifier: Modifier, onTune: () -> Unit) {
  val density = LocalDensity.current
  val page = LocalDaylightColors.current.background
  // The station fills the first screen, short of the hour's track peeking up beneath it; scrolling
  // brings the rest up on the page's own colour, rising out of the art with no edge.
  BoxWithConstraints(modifier) {
    val screen = maxHeight
    Column(Modifier.fillMaxSize().fadeUnder { with(density) { top.roundToPx() } }.verticalScroll(rememberScrollState())) {
      StationHero(station, listening, ink, now, top, fmHeld().fillMaxWidth().height(screen - Peek), onTune)
      StationMore(
        station,
        ink,
        now,
        extras,
        Modifier
          .fillMaxWidth()
          .drawBehind { drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 140.dp.toPx() / size.height to page)) }
          .padding(bottom = dockPadding() + 40.dp),
      )
    }
  }
}

/**
 * daylight.fm's words on a tablet: a column as wide as reads well (margins included), at the
 * page's left; the hour's track and the art still run the full width. Nothing on a phone.
 */
@Composable
private fun fmHeld(): Modifier = room.let { if (it.roomy) Modifier.widthIn(max = Held.column + it.margin * 2) else Modifier }

/** How much of what's below a station shows under its first screen: the hour's track, inviting a scroll. */
private val Peek = 150.dp

/**
 * How big daylight.fm's pieces are. A phone keeps the sizes it was drawn at; a tablet (either way
 * up) sets them as if made for it: a bigger name, the song on now at a size you'd reach for, and
 * the hour's track with larger covers so it fills its width rather than trailing off.
 */
@Immutable
private class FmSizes(
  val lockup: TextUnit,
  val host: TextUnit,
  val tagline: TextUnit,
  val taglineLine: TextUnit,
  val cover: Dp,
  val coverCorner: Dp,
  val title: TextUnit,
  val titleLine: TextUnit,
  val artist: TextUnit,
  val play: Dp,
  val glyph: Dp,
  val nowHeight: Dp,
  val big: Dp,
  val small: Dp,
  val step: Dp,
  val trackHeight: Dp,
  val trackLabel: TextUnit,
  val trackTitle: TextUnit,
  val quote: TextUnit,
  val quoteLine: TextUnit,
) {
  companion object {
    val Phone = FmSizes(50.sp, 15.sp, 14.5.sp, 20.sp, 84.dp, 18.dp, 22.sp, 26.sp, 15.sp, 64.dp, 32.dp, 132.dp, 96.dp, 72.dp, 116.dp, 184.dp, 11.sp, 12.sp, 24.sp, 32.sp)
    val Tablet = FmSizes(76.sp, 19.sp, 17.sp, 24.sp, 124.dp, 26.dp, 30.sp, 36.sp, 18.sp, 80.dp, 40.dp, 176.dp, 128.dp, 96.dp, 156.dp, 230.dp, 12.sp, 14.sp, 30.sp, 40.sp)
  }
}

@Composable
@ReadOnlyComposable
private fun fmSizes(): FmSizes = if (room.roomy) FmSizes.Tablet else FmSizes.Phone

/** The space between the two columns below a station on a tablet. */
private val FmGutter = 48.dp

/**
 * How many songs ahead of the one on air the hour's track holds: a phone's five, and on a wider
 * screen as many as reach its right edge, so the line never runs on empty.
 */
@Composable
@ReadOnlyComposable
private fun trackAhead(): Int {
  val r = room
  if (!r.roomy) return 4
  val s = FmSizes.Tablet
  return ((r.width - r.margin - s.step) / s.step).toInt() + 1
}

@Composable
private fun StationHero(station: DaylightModel.StationTile, listening: Boolean, ink: Color, now: () -> Long, top: Dp, modifier: Modifier, onTune: () -> Unit) {
  val art = STATION_ART[station.id]
  val at = now()
  val onNow = remember(station.log, at / 1_000) { station.log.upcoming(at, 1).firstOrNull() }
  val zone = remember { java.time.ZoneId.systemDefault() }
  val part = remember(at / 60_000) { com.sh1vvy.daylight.core.DayPart.of(com.sh1vvy.daylight.core.hourOf(at, zone)) }
  val label =
    when {
      station.tuning -> "TUNING IN"
      listening -> listOfNotNull("LISTENING", station.show?.uppercase()).joinToString(" · ")
      station.show != null -> "ON AIR · ${station.show.uppercase()}"
      else -> "ON AIR · " + if (part == com.sh1vvy.daylight.core.DayPart.LATE) "LATE NIGHT" else part.name
    }
  val tagline =
    remember(station.showBrief, art?.line) {
      val raw = station.showBrief ?: art?.line
      raw
        ?.substringAfter(": ")
        ?.trim()
        ?.removeSuffix(".")
        ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
  val sizes = fmSizes()
  Column(modifier.padding(top = top).padding(horizontal = room.margin)) {
    Spacer(Modifier.weight(.76f))
    Arrive(0) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (listening) Sun else ink, CircleShape))
        Spacer(Modifier.width(9.dp))
        Text(label, style = FmLabel, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    Arrive(1) { StationLockup(station.sign, ink, sizes.lockup, Modifier.padding(top = 8.dp)) }
    Arrive(2) {
      Column(Modifier.padding(top = 6.dp)) {
        if (station.host != null) {
          Text(
            "Hosted by ${station.host}",
            style = TextStyle(fontFamily = FmTitleFont, fontSize = sizes.host, lineHeight = sizes.taglineLine),
            color = ink.copy(alpha = .92f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (!tagline.isNullOrEmpty()) {
          Text(
            tagline,
            Modifier.padding(top = if (station.host != null) 3.dp else 0.dp),
            style = TextStyle(fontFamily = FmTextFont, fontSize = sizes.tagline, lineHeight = sizes.taglineLine),
            color = ink.copy(alpha = .76f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    Spacer(Modifier.weight(.24f).heightIn(min = 18.dp))
    // Reserved even before the log has anything at this moment, so the page never jumps.
    Arrive(3) {
      Box(Modifier.fillMaxWidth().height(sizes.nowHeight)) {
        if (onNow != null) NowOnAir(onNow, at, ink, listening, station.name, sizes, onTune)
      }
    }
  }
}

/** The song on air now: its cover large, its name in the page's display cut, how long it has left, and the way in. */
@Composable
private fun NowOnAir(onNow: com.sh1vvy.daylight.core.Slot, at: Long, ink: Color, listening: Boolean, name: String, sizes: FmSizes, onTune: () -> Unit) {
  Column {
    Row(verticalAlignment = Alignment.CenterVertically) {
      coil3.compose.AsyncImage(
        onNow.track.artwork,
        null,
        Modifier.size(sizes.cover).glow(ink, alpha = .18f).clip(RoundedCornerShape(sizes.coverCorner)).background(ink.copy(alpha = .12f)),
        contentScale = ContentScale.Crop,
      )
      Spacer(Modifier.width(if (sizes === FmSizes.Phone) 16.dp else 22.dp))
      Column(Modifier.weight(1f)) {
        Text(stageTitle(onNow.track.title), style = TextStyle(fontFamily = FmTitleFont, fontSize = sizes.title, lineHeight = sizes.titleLine, letterSpacing = (-.3).sp), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(leadArtist(onNow.track.artist), Modifier.padding(top = 2.dp), style = TextStyle(fontFamily = FmTextFont, fontSize = sizes.artist, lineHeight = sizes.taglineLine), color = ink.copy(alpha = .78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Spacer(Modifier.width(12.dp))
      // The page's one primary action, in Sun: tune in, to this song where it is now.
      Box(
        Modifier
          .size(sizes.play)
          .glow(Sun, alpha = .35f)
          .clip(CircleShape)
          .background(Sun)
          .pressable(onClickLabel = if (listening) "Listening to $name" else "Tune in to $name", onClick = onTune),
        contentAlignment = Alignment.Center,
      ) {
        Icon(if (listening) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow, null, Modifier.size(sizes.glyph), tint = OnSun)
      }
    }
    val length = (onNow.endsAt - onNow.startsAt).coerceAtLeast(1L)
    val filled = ((at - onNow.startsAt).toFloat() / length).coerceIn(0f, 1f)
    Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.weight(1f).height(4.dp).drawBehind {
          val r = CornerRadius(size.height / 2f)
          drawRoundRect(ink.copy(alpha = .2f), cornerRadius = r)
          drawRoundRect(Sun, size = Size(size.width * filled, size.height), cornerRadius = r)
        }
      )
      Spacer(Modifier.width(12.dp))
      val left = ((onNow.endsAt - at) / 1000).coerceAtLeast(0)
      Text("${left / 60}:${(left % 60).toString().padStart(2, '0')} left", style = TextStyle(fontFamily = FmTextFont, fontSize = if (sizes === FmSizes.Phone) 13.sp else 15.sp, fontFeatureSettings = "tnum"), color = ink.copy(alpha = .75f))
    }
  }
}

/**
 * Below a station, on the page's own colour: its hour as a moving track (the player's language:
 * the marker stays, the songs move), the hour in numbers, the host's last words if you're tuned
 * to it, the rest of the hour, and the news about the artists it's playing. Each part only shows
 * when there's something real to show, and arrives just after the one before it.
 *
 * On a tablet the track runs the full width and what's under it sits in two columns, the hour on
 * the left and the news on the right, so the page uses its width instead of trailing one phone
 * column down the left. With no news the hour keeps a reading column at the left.
 */
@Composable
private fun StationMore(station: DaylightModel.StationTile, ink: Color, now: () -> Long, extras: FmExtras, modifier: Modifier) {
  val zone = remember { java.time.ZoneId.systemDefault() }
  val clock = clockFormat()
  val at = now()
  val surface = ink.copy(alpha = .07f)
  val sizes = fmSizes()
  val ahead = trackAhead()
  val margin = room.margin
  // This clock hour, counted from the log.
  val hourStart = com.sh1vvy.daylight.core.Playout.topOfHour(at, zone)
  val hour = remember(station.log, at / 60_000) { station.log.slots.filter { it.startsAt >= hourStart - 60_000 && it.startsAt < hourStart + com.sh1vvy.daylight.core.Playout.HOUR_MS } }
  // What the host just said, if it was on this station.
  val line = extras.hostLine?.takeIf { extras.hostStation == station.name && station.voiced }
  // The rest of the hour, after the ones on the track (a phone's track runs off the screen past the
  // next few, so it lists from the fifth; a tablet's shows them all, so it lists from past its end).
  val shown = if (ahead == 4) 4 else ahead + 1
  val later = remember(station.log, at / 15_000, shown) { station.log.upcoming(at, shown + 8).drop(shown).filter { it.startsAt < hourStart + com.sh1vvy.daylight.core.Playout.HOUR_MS + 15 * 60_000L } }
  // Station-specific news (Chill and Goat skip news; Daylight FM has general music news, Pop has pop news, Hip Hop has hip-hop news, New has new-music news).
  val news = remember(extras.headlines, station.log, station.id, at / 60_000) {
    stationNews(station.id, station.log, at, extras.headlines)
  }
  val links = androidx.compose.ui.platform.LocalUriHandler.current

  @Composable
  fun ThisHour(m: Modifier) {
    if (hour.isEmpty()) return
    val fresh = if (extras.known.isEmpty()) null else hour.count { it.track.key !in extras.known }
    val artists = hour.map { leadArtist(it.track.artist).lowercase() }.distinct().size
    Arrive(5, m) {
      Column {
        SectionLabel("THIS HOUR", ink)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          Figure("${hour.size}", "songs", ink, surface, Modifier.weight(1f))
          if (fresh != null && fresh > 0) Figure("$fresh", "new to you", ink, surface, Modifier.weight(1f))
          Figure("$artists", "artists", ink, surface, Modifier.weight(1f))
        }
      }
    }
  }

  @Composable
  fun HostWords(m: Modifier) {
    if (line == null) return
    Arrive(6, m) {
      Column {
        // The opening mark in the display cut, quiet, then the words as said.
        Text(
          androidx.compose.ui.text.buildAnnotatedString {
            pushStyle(androidx.compose.ui.text.SpanStyle(fontFamily = FmDisplayFont, color = ink.copy(alpha = .35f)))
            append("“")
            pop()
            append(line)
            pushStyle(androidx.compose.ui.text.SpanStyle(fontFamily = FmDisplayFont, color = ink.copy(alpha = .35f)))
            append("”")
            pop()
          },
          style = TextStyle(fontFamily = FmTitleFont, fontSize = sizes.quote, lineHeight = sizes.quoteLine, letterSpacing = (-.2).sp),
          color = ink,
        )
        Text(
          listOfNotNull(extras.hostName?.takeIf(String::isNotBlank), station.show ?: station.name).joinToString(" on ").uppercase(),
          Modifier.padding(top = 12.dp),
          style = FmLabel,
          color = ink.copy(alpha = .66f),
        )
      }
    }
  }

  @Composable
  fun Later(m: Modifier) {
    if (later.isEmpty()) return
    Arrive(7, m) {
      Column {
        SectionLabel("LATER", ink)
        later.forEach { slot -> LaterRow(slot, ink, clock, zone, sizes) }
      }
    }
  }

  @Composable
  fun News(m: Modifier) {
    if (news.isEmpty()) return
    Arrive(8, m) {
      Column {
        SectionLabel("IN THE NEWS", ink)
        news.forEach { h -> NewsCard(h, ink, surface) { runCatching { links.openUri(h.link) } } }
      }
    }
  }

  Column(modifier) {
    Arrive(4) { StationHour(station.log, at, ink, clock, zone, sizes, ahead, Modifier.padding(top = 18.dp)) }
    if (room.roomy) {
      // A tablet: the hour in numbers (and the host's words) beside the rest of the hour, then the
      // news as a grid across the width, two across upright and three sideways, so neither side
      // trails on alone.
      Row(Modifier.fillMaxWidth().padding(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(FmGutter)) {
        Column(Modifier.weight(1f)) {
          ThisHour(Modifier.padding(top = 30.dp))
          HostWords(Modifier.padding(top = 34.dp))
        }
        if (later.isNotEmpty()) Later(Modifier.weight(1f).padding(top = 30.dp)) else Spacer(Modifier.weight(1f))
      }
      if (news.isNotEmpty())
        Arrive(8, Modifier.fillMaxWidth().padding(horizontal = margin).padding(top = 40.dp)) {
          Column {
            SectionLabel("IN THE NEWS", ink)
            val across = if (room.width > room.height) 3 else 2
            // Headlines with pictures share rows, and those without share theirs, so a row's
            // cards match in height without one standing empty beside a picture.
            val (pictured, plain) = news.partition { it.image.isNotEmpty() }
            (pictured.chunked(across) + plain.chunked(across)).forEach { row ->
              Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { h -> NewsCard(h, ink, surface, Modifier.weight(1f).fillMaxHeight()) { runCatching { links.openUri(h.link) } } }
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
              }
            }
          }
        }
    } else {
      val column = fmHeld().padding(horizontal = margin)
      ThisHour(column.padding(top = 30.dp))
      HostWords(column.padding(top = 34.dp))
      Later(column.padding(top = 34.dp))
      News(column.padding(top = 34.dp))
    }
  }
}

/** A song later in the hour: its cover, name and artist, and when it starts. */
@Composable
private fun LaterRow(slot: com.sh1vvy.daylight.core.Slot, ink: Color, clock: java.time.format.DateTimeFormatter, zone: java.time.ZoneId, sizes: FmSizes) {
  val phone = sizes === FmSizes.Phone
  Row(Modifier.fillMaxWidth().padding(vertical = if (phone) 6.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
    coil3.compose.AsyncImage(slot.track.artwork, null, Modifier.size(if (phone) 48.dp else 60.dp).clip(RoundedCornerShape(if (phone) 12.dp else 14.dp)).background(ink.copy(alpha = .12f)), contentScale = ContentScale.Crop)
    Spacer(Modifier.width(if (phone) 14.dp else 18.dp))
    Column(Modifier.weight(1f)) {
      Text(stageTitle(slot.track.title), style = TextStyle(fontFamily = FmTitleFont, fontSize = if (phone) 16.sp else 18.sp, lineHeight = if (phone) 20.sp else 23.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(leadArtist(slot.track.artist), style = TextStyle(fontFamily = FmTextFont, fontSize = if (phone) 13.sp else 15.sp, lineHeight = if (phone) 18.sp else 20.sp), color = ink.copy(alpha = .7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(clock.format(java.time.Instant.ofEpochMilli(slot.startsAt).atZone(zone)), style = TextStyle(fontFamily = FmTextFont, fontSize = if (phone) 13.sp else 15.sp, fontFeatureSettings = "tnum"), color = ink.copy(alpha = .7f))
  }
}

/** One of the hour's numbers: big, round and soft in the display cut, its caption under it. */
@Composable
private fun Figure(value: String, caption: String, ink: Color, surface: Color, modifier: Modifier) {
  Column(modifier.clip(RoundedCornerShape(26.dp)).background(surface).padding(horizontal = 16.dp, vertical = 16.dp)) {
    Text(value, style = TextStyle(fontFamily = FmDisplayFont, fontSize = 44.sp, lineHeight = 46.sp, letterSpacing = (-1).sp, fontFeatureSettings = "tnum"), color = ink)
    Text(caption, Modifier.padding(top = 2.dp), style = TextStyle(fontFamily = FmTextFont, fontSize = 13.sp, lineHeight = 17.sp), color = ink.copy(alpha = .72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A headline: the article's own picture when the feed has one, where it's from, and what it says. */
@Composable
private fun NewsCard(
  h: com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline,
  ink: Color,
  surface: Color,
  modifier: Modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
  onOpen: () -> Unit,
) {
  Column(
    modifier
      .clip(RoundedCornerShape(26.dp))
      .background(surface)
      .pressable(enabled = h.link.isNotEmpty(), onClickLabel = "Read on ${h.source}", onClick = onOpen)
  ) {
    if (h.image.isNotEmpty())
      coil3.compose.AsyncImage(h.image, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(ink.copy(alpha = .1f)), contentScale = ContentScale.Crop)
    Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
      Text(h.source.uppercase(), style = FmLabel, color = ink.copy(alpha = .66f))
      Text(h.title, Modifier.padding(top = 6.dp), style = TextStyle(fontFamily = FmTitleFont, fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-.2).sp), color = ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
      if (h.summary.isNotBlank())
        Text(h.summary, Modifier.padding(top = 6.dp), style = TextStyle(fontFamily = FmTextFont, fontSize = 14.sp, lineHeight = 20.sp), color = ink.copy(alpha = .74f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** Tracked capitals in the page's label cut. */
private val FmLabel = TextStyle(fontFamily = FmLabelFont, fontSize = 11.sp, letterSpacing = .2.em)

@Composable
private fun SectionLabel(text: String, ink: Color, modifier: Modifier = Modifier) {
  Text(text, modifier.padding(bottom = 12.dp), style = FmLabel, color = ink.copy(alpha = .7f))
}

/**
 * A part of the page arriving: it rises a little and fades in, [order] × 24 ms after the first
 * (staggered, at most 6 steps), sprung, its space held from the start.
 */
@Composable
private fun Arrive(order: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val reduced = LocalReducedMotion.current
  val shown = remember { Animatable(if (reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    if (reduced) return@LaunchedEffect
    delay(minOf(order, 6) * 24L)
    shown.animateTo(1f, spring(1f, 300f))
  }
  val density = LocalDensity.current
  Box(modifier.graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * with(density) { 14.dp.toPx() } }) { content() }
}

/**
 * The station's hour on a track, as the player's timeline is: a fixed Sun marker for now, the
 * songs strung along the line in order, the whole string sliding left as the song on air plays,
 * so each one reaches the marker as it starts. The song on air is the largest; what's aired is dim
 * on the left; what's coming carries its start time and name.
 */
@Composable
private fun StationHour(
  log: com.sh1vvy.daylight.core.Playout,
  at: Long,
  ink: Color,
  clock: java.time.format.DateTimeFormatter,
  zone: java.time.ZoneId,
  sizes: FmSizes,
  /** How many songs past the one on air the track holds. */
  ahead: Int,
  modifier: Modifier = Modifier,
) {
  val window = remember(log, at / 1_000, ahead) {
    val (i, _) = log.at(at) ?: return@remember null
    i to log.slots.subList(maxOf(0, i - 1), minOf(log.slots.size, i + ahead + 1))
  }
  Column(modifier) {
    SectionLabel("THE HOUR", ink, Modifier.padding(horizontal = room.margin))
    if (window == null) return@Column
    val (index, slots) = window
    val first = maxOf(0, index - 1)
    val onAir = log.slots[index]
    // How far through the song on air: the string has slid that much of one step.
    val through = ((at - onAir.startsAt).toFloat() / (onAir.endsAt - onAir.startsAt).coerceAtLeast(1L)).coerceIn(0f, 1f)
    val big = sizes.big
    val small = sizes.small
    val step = sizes.step
    val density = LocalDensity.current
    val margin = room.margin
    Box(Modifier.fillMaxWidth().height(sizes.trackHeight).clipToBounds()) {
      // One step in from the margin: the song on air passes over it and never leaves the screen, the one before it dims beside.
      val marker = with(density) { margin.toPx() + step.toPx() }
      val stepPx = with(density) { step.toPx() }
      // The track under the covers: what's gone thin and dim, what's to come bright, the marker still.
      Box(
        Modifier.fillMaxWidth().padding(top = big + 12.dp).height(14.dp).drawBehind {
          val y = size.height / 2f
          drawLine(ink.copy(alpha = .28f), Offset(0f, y), Offset(marker, y), 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
          drawLine(ink.copy(alpha = .85f), Offset(marker, y), Offset(size.width, y), 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
          drawRoundRect(Sun, Offset(marker - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height), CornerRadius(1.5.dp.toPx()))
        }
      )
      slots.forEachIndexed { k, slot ->
        val place = (first + k - index) - through
        val past = first + k < index
        val now = first + k == index
        val size = if (now) big else small
        Column(
          Modifier
            .offset { IntOffset((marker + place * stepPx).roundToInt(), (big - size).roundToPx()) }
            .width(step - 12.dp)
            .graphicsLayer { alpha = if (past) .4f else 1f }
        ) {
          coil3.compose.AsyncImage(
            slot.track.artwork,
            slot.track.title,
            Modifier.size(size).then(if (now) Modifier.glow(ink, alpha = .2f) else Modifier).clip(RoundedCornerShape(if (now) sizes.coverCorner + 2.dp else sizes.coverCorner - 2.dp)).background(ink.copy(alpha = .12f)),
            contentScale = ContentScale.Crop,
          )
          if (!past) {
            Text(
              if (now) "NOW" else clock.format(java.time.Instant.ofEpochMilli(slot.startsAt).atZone(zone)),
              Modifier.padding(top = 30.dp),
              style = TextStyle(fontFamily = FmLabelFont, fontSize = sizes.trackLabel, letterSpacing = .12.em, fontFeatureSettings = "tnum"),
              color = if (now) Sun else ink.copy(alpha = .8f),
            )
            Text(stageTitle(slot.track.title), style = TextStyle(fontFamily = FmTextFont, fontSize = sizes.trackTitle, lineHeight = sizes.trackTitle * 1.25f), color = ink.copy(alpha = .72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
  }
}

/** Clock times as the phone keeps them (1:16 or 13:16). */
@Composable
private fun clockFormat(): java.time.format.DateTimeFormatter {
  val context = LocalContext.current
  val h24 = android.text.format.DateFormat.is24HourFormat(context)
  return remember(h24) { java.time.format.DateTimeFormatter.ofPattern(if (h24) "H:mm" else "h:mm") }
}

@Composable
private fun PageDots(count: Int, current: Int, ink: Color, modifier: Modifier = Modifier) {
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    repeat(count) { i ->
      val width by animateDpAsState(if (i == current) 18.dp else 6.dp, spring(1f, 200f), label = "dot")
      Box(Modifier.height(6.dp).width(width).clip(RoundedCornerShape(3.dp)).background(if (i == current) Sun else ink.copy(alpha = .4f)))
    }
  }
}

private val CARD = RoundedCornerShape(22.dp)

private val NEW_MUSIC_HINTS =
  listOf(
    "new song", "new album", "new single", "new ep", "new music", "announces", "announce",
    "releases", "release", "debut", "shares", "drops", "listen to", "out now", "premiere",
    "tracklist", "upcoming album", "hear ", "watch ", "stream ",
  )

private val POP_NEWS_HINTS =
  listOf(
    "pop", "taylor swift", "sabrina carpenter", "billie eilish", "ariana grande", "olivia rodrigo",
    "dua lipa", "charli xcx", "chappell roan", "tate mcrae", "the weeknd", "lady gaga", "lorde",
    "gracie abrams", "troye sivan", "harry styles", "beyoncé", "beyonce", "rihanna", "sza",
    "katy perry", "miley cyrus", "selena gomez", "shawn mendes", "camila cabello", "rosé", "lisa",
    "jennie", "blackpink", "bts", "justin bieber", "ed sheeran", "coldplay", "post malone", "lany",
  )

private val HIPHOP_NEWS_HINTS =
  listOf(
    "hip-hop", "hip hop", "rap", "rapper", "kendrick lamar", "drake", "travis scott", "future",
    "metro boomin", "j. cole", "tyler, the creator", "kanye", "ye ", "asap rocky", "a\$ap rocky",
    "nicki minaj", "cardi b", "megan thee stallion", "doechii", "glorilla", "ice spice", "central cee",
    "lil baby", "21 savage", "gunna", "young thug", "playboi carti", "lil uzi", "don toliver",
    "denzel curry", "freddie gibbs", "nas", "eminem", "jay-z", "wu-tang", "snoop", "50 cent",
  )

/** Interleaves headlines across sources so a single feed never dominates the section. */
private fun spreadBySource(items: List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline>): List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline> {
  val bySource = items.groupBy { it.source }.values.map { it.iterator() }
  val out = ArrayList<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline>(items.size)
  var added = true
  while (added) {
    added = false
    for (it in bySource) {
      if (it.hasNext()) {
        out += it.next()
        added = true
      }
    }
  }
  return out
}

internal fun stationNews(
  stationId: String,
  log: com.sh1vvy.daylight.core.Playout,
  at: Long,
  headlines: List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline>,
): List<com.sh1vvy.daylight.next.data.ExperienceRepository.MusicNewsHeadline> {
  if (stationId == "chill" || stationId == "goat" || headlines.isEmpty()) return emptyList()
  val artists = log.upcoming(at, 20).map { leadArtist(it.track.artist) }.filter { it.length >= 3 }.distinct()
  val aboutArtists =
    headlines.filter { h ->
      artists.any { a -> Regex("(^|\\W)${Regex.escape(a)}(\\W|$)", RegexOption.IGNORE_CASE).containsMatchIn(h.title) }
    }
  val tailored =
    when (stationId) {
      "pop" -> {
        val popDirect = headlines.filter { it.category == "pop" }
        val popMatched =
          headlines.filter { h ->
            val text = "${h.title} ${h.summary}".lowercase()
            POP_NEWS_HINTS.any { it in text }
          }
        spreadBySource(popDirect + popMatched)
      }
      "hiphop" -> {
        val hiphopDirect = headlines.filter { it.category == "hiphop" }
        val hiphopMatched =
          headlines.filter { h ->
            val text = "${h.title} ${h.summary}".lowercase()
            HIPHOP_NEWS_HINTS.any { it in text }
          }
        spreadBySource(hiphopDirect + hiphopMatched)
      }
      "new" -> {
        val newDirect = headlines.filter { it.category == "new" }
        val newMatched =
          headlines.filter { h ->
            val text = "${h.title} ${h.summary}".lowercase()
            NEW_MUSIC_HINTS.any { it in text }
          }
        spreadBySource(newMatched + newDirect)
      }
      // "host" (Daylight FM) and "local" (Local Radio): general overall music news across all major sources.
      else -> spreadBySource(headlines.filter { it.category == "general" } + headlines)
    }
  return (aboutArtists + tailored).distinctBy { it.title }.take(6)
}
