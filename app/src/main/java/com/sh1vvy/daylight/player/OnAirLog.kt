// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ThumbDownOffAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.next.design.Sun

// The rail runs down the middle of the header's cover column (48dp), so the songs that have
// played hang straight below the one playing now, and their titles start where its title does.
private val Lane = 48.dp
private val Bead = 40.dp
private val Gap = 8.dp

/**
 * On air, the queue panel is the station's trail. The song in the header is "now"; a rail runs
 * down out of its cover, the Sun marker where it leaves, and what has played since you tuned in
 * hangs on it, newest first, back to the moment you tuned in. It's the player's timeline turned on
 * its side: the marker stays, the songs move. When a song ends its cover drops out of the header
 * onto the rail and the others slide down to make room. Opening, the rail draws itself down out of
 * the cover and the songs arrive along it in order.
 *
 * [coverBottom] is where the header's cover ends this frame, in this panel's coordinates (above it,
 * so negative). [panelProgress] is the panel's own opening: the log is part of that one motion, so it
 * only draws itself out as the artwork lands in the header as a cover.
 */
@Composable
internal fun OnAirLogPanel(log: OnAirLog, station: QueueHeader?, colors: PlayerColors, actions: PlayerActions,
    reduced: Boolean, coverBottom: () -> Float, panelProgress: () -> Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val clock = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    fun time(at: Long) = clock.format(java.util.Date(at))
    val density = LocalDensity.current
    val list = rememberLazyListState()
    val fade = with(density) { 18.dp.toPx() }
    // The newest song is the one in the header; the trail is everything before it.
    val trail = log.songs.drop(1)
    // Songs already here when the panel opened arrive with it; a song that ends while it's open
    // drops in from the header instead.
    val known = remember { trail.mapTo(HashSet()) { it.key } }
    // Its own opening too, for when it takes over from lyrics with the cover already in place.
    val own = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) { own.animateTo(1f, if (reduced) tween(150) else spring(.92f, 240f)) }
    val open = { minOf(own.value, ((panelProgress() - .6f) / .4f).coerceIn(0f, 1f)) }
    val origin = remember { FloatArray(1) }
    val rail = colors.muted
    Box(modifier.testTag("daylight-player-air-log")
        .onPlaced { origin[0] = it.positionInWindow().y }
        .drawBehind {
            // Out of the header's cover and down to the list: the rail's first stretch grows as the panel opens.
            val x = Lane.toPx() / 2
            val top = coverBottom()
            val shown = open()
            drawLine(rail.copy(alpha = .45f), Offset(x, top), Offset(x, lerp(top, 0f, shown)), 2.dp.toPx())
            drawNow(x, top + 10.dp.toPx(), shown)
        }) {
        LazyColumn(Modifier.fillMaxSize().featherTop(list, fade), state = list,
            flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(bottom = 48.dp)) {
            item(key = "now") {
                // What's on: the station, and "not this one" for the song in the header.
                LogStop(Stop.THROUGH, rail, 0, open, reduced, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                    Text(station?.title?.let { "Live on $it" } ?: "Live", Modifier.weight(1f).padding(start = Lane + Gap),
                        style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(actions.dislike, Modifier.testTag("daylight-player-dislike")) {
                        Icon(Icons.Rounded.ThumbDownOffAlt, "Never play this on the radio", Modifier.size(20.dp), tint = colors.muted)
                    }
                }
            }
            itemsIndexed(trail, key = { _, song -> song.key }) { index, song ->
                val newcomer = remember(song.key) { song.key !in known }
                SideEffect { known += song.key }
                val drop = remember(song.key) { Animatable(if (newcomer && !reduced) 0f else 1f) }
                LaunchedEffect(song.key) { if (drop.value < 1f) drop.animateTo(1f, spring(.92f, 240f)) }
                val here = remember(song.key) { FloatArray(1) }
                LogStop(Stop.THROUGH, rail, index + 1, open, reduced,
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = if (reduced) null else spring(.92f, 240f))
                        .onPlaced { here[0] = it.positionInWindow().y - origin[0] }) {
                    Box(Modifier.width(Lane).graphicsLayer {
                        // A song that just ended falls from the header's cover onto the rail.
                        val p = drop.value
                        if (p < 1f) {
                            val from = coverBottom() - Lane.toPx() / 2
                            val to = here[0] + size.height / 2
                            translationY = (from - to) * (1f - p)
                            val grow = lerp(Lane.toPx() / Bead.toPx(), 1f, p)
                            scaleX = grow; scaleY = grow
                        }
                    }, contentAlignment = Alignment.Center) {
                        AsyncImage(song.artwork, null, Modifier.size(Bead).clip(RoundedCornerShape(8.dp)).background(colors.container), contentScale = ContentScale.Crop)
                    }
                    Column(Modifier.weight(1f).padding(start = Gap, end = 12.dp).graphicsLayer { alpha = drop.value }) {
                        Text(song.title, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(song.artist, color = colors.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(time(song.at), Modifier.padding(end = 4.dp).graphicsLayer { alpha = drop.value },
                        style = MaterialTheme.typography.labelMedium, color = colors.muted)
                }
            }
            item(key = "tuned") {
                LogStop(Stop.END, rail, trail.size + 1, open, reduced, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                    Text("Tuned in", Modifier.weight(1f).padding(start = Lane + Gap), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    Text(time(log.tunedAt), Modifier.padding(end = 4.dp), style = MaterialTheme.typography.labelMedium, color = colors.muted)
                }
            }
        }
    }
}

private enum class Stop { THROUGH, END }

/**
 * One stretch of the rail with what hangs on it. Each stretch draws itself as the opening reaches
 * it (the first six in turn) and the rail dims the further back it goes.
 */
@Composable
private fun LogStop(stop: Stop, rail: Color, position: Int, open: () -> Float, reduced: Boolean, modifier: Modifier,
    content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .graphicsLayer {
            val arrived = arrival(open(), position, reduced)
            alpha = arrived
            if (!reduced) translationY = (1f - arrived) * -10.dp.toPx()
        }
        .drawBehind {
            val x = Lane.toPx() / 2
            val back = (position / 10f).coerceAtMost(1f)
            val ink = rail.copy(alpha = lerp(.45f, .16f, back))
            val mid = size.height / 2
            drawLine(ink, Offset(x, 0f), Offset(x, if (stop == Stop.END) mid - 4.dp.toPx() else size.height), 2.dp.toPx())
            if (stop == Stop.END) drawCircle(ink, 4.dp.toPx(), Offset(x, mid), style = Stroke(1.5.dp.toPx()))
        }, verticalAlignment = Alignment.CenterVertically, content = content)
}

/** Stop [position]'s share of the opening: the rail reaches each in turn, so they arrive top to bottom. */
private fun arrival(progress: Float, position: Int, reduced: Boolean): Float {
    if (reduced || progress >= 1f) return progress.coerceIn(0f, 1f)
    val start = position.coerceAtMost(6) * .06f
    return ((progress - start) / .4f).coerceIn(0f, 1f)
}

/** The timeline's Sun marker, crossing the rail where it leaves the cover, with a glow that feathers out. */
private fun DrawScope.drawNow(x: Float, y: Float, shown: Float) {
    if (shown <= 0f) return
    val glow = 12.dp.toPx()
    drawCircle(Brush.radialGradient(listOf(Sun.copy(alpha = .35f * shown), Sun.copy(alpha = 0f)), Offset(x, y), glow), glow, Offset(x, y))
    drawRoundRect(Sun.copy(alpha = shown), Offset(x - 6.dp.toPx(), y - 1.dp.toPx()), Size(12.dp.toPx(), 2.dp.toPx()), CornerRadius(1.dp.toPx()))
}
