// Copyright (C) 2026 sh1vvy. Original Daylight implementation.

package com.sh1vvy.daylight.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.lerp
import com.sh1vvy.daylight.next.design.room
import com.sh1vvy.daylight.next.design.glow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sign
import kotlinx.coroutines.isActive

@Immutable
data class PlayerColors(val background: Color, val ink: Color, val muted: Color, val accent: Color, val container: Color, val onAccent: Color)

enum class PlayerPanel { ARTWORK, LYRICS, QUEUE }

/** The clock is observed only by the seek bar and the lyric window. */
@Stable
class PlayerPlayhead {
    var millis by mutableLongStateOf(0)
        internal set
}

@Composable
fun rememberPlayerPlayhead(trackId: String, playing: Boolean, busy: Boolean, duration: Long, sample: () -> PlayheadSample): PlayerPlayhead {
    val playhead = remember(trackId) { PlayerPlayhead() }
    val currentSample by rememberUpdatedState(sample)
    LaunchedEffect(trackId, playing, busy, duration) {
        if (playing && !busy) {
            while (isActive) withFrameNanos { now -> playhead.millis = projectedPosition(currentSample(), now, true, duration) }
        } else {
            snapshotFlow { currentSample() }.collect { playhead.millis = projectedPosition(it, System.nanoTime(), false, duration) }
        }
    }
    return playhead
}

/** Original Daylight presentation. Audio, providers and platform output are supplied through slots. */
@Composable
fun DaylightPlayer(
    track: PlayerTrack,
    session: PlayerSession,
    playhead: PlayerPlayhead,
    queue: List<PlayerTrack>,
    queueIndex: Int,
    colors: PlayerColors,
    labels: PlayerLabels,
    actions: PlayerActions,
    reduceMotion: Boolean,
    panel: PlayerPanel,
    onPanel: (PlayerPanel) -> Unit,
    onMenuAnchor: (Rect) -> Unit,
    artwork: @Composable (Modifier) -> Unit,
    progress: @Composable (Modifier, PlayerPlayhead, Boolean) -> Unit,
    output: @Composable () -> Unit,
    lyricsContent: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    motion: PlayerSurfaceMotion? = null,
    queueBlurEnabled: Boolean = true,
    /** A neighbouring song's cover, drawn beside the artwork while it's swiped. */
    peek: @Composable (PlayerTrack, Modifier) -> Unit = { _, _ -> },
    /** Whether the ••• menu has taken the controls' place. */
    menuOpen: Boolean = false,
    /** On one of the menu's own pages: ••• shows ← instead of ×. */
    menuBack: Boolean = false,
    /** The menu, laid out in exactly the controls' space; given how far it has arrived (0..1). */
    menuContent: (@Composable (Modifier, () -> Float) -> Unit)? = null,
    /** On air: the station's mark, set above the title. */
    onAirMark: @Composable () -> Unit = {},
    /** Drawn on the player's ground, under everything on it; given how open the player is (0..1). */
    scenery: (androidx.compose.ui.graphics.drawscope.DrawScope.(Float) -> Unit)? = null,
) {
    val currentOnPanel by rememberUpdatedState(onPanel)
    // The controls hand their space to the menu and take it back; interruptible either way.
    val menuShown = animateFloatAsState(if (menuOpen) 1f else 0f,
        if (reduceMotion) tween(150) else spring(.92f, 240f), label = "player-menu")
    val swipe = rememberTrackSwipe(track.id, reduceMotion)
    val previousTrack = queue.getOrNull(queueIndex - 1)
    val nextTrack = queue.getOrNull(queueIndex + 1)
    val panelExpansion = animateFloatAsState(if (panel == PlayerPanel.ARTWORK) 0f else 1f,
        if (reduceMotion) tween(0) else spring(.92f, 240f), label = "panel-layout")
    val density = LocalDensity.current
    // Where the cover's bottom is this frame, relative to the panel, for the on-air log's rail to leave from.
    val coverEdge = remember { FloatArray(1) }
    val coverBottom = { coverEdge[0] }
    val compactInline = (motion?.miniArtwork?.invoke()?.height ?: with(density) { 40.dp.toPx() }) < with(density) { 36.dp.toPx() }
    var anchor by remember { mutableStateOf(Offset.Zero) }
    val expansion = { motion?.expansion?.invoke()?.coerceIn(0f, 1f) ?: 1f }
    val surface = { bounds: Rect -> motion?.miniSurface?.invoke()?.translate(-anchor)?.let { morphBounds(bounds, it, expansion()) } ?: bounds }
    val path = remember { Path() }
    val statusTop = WindowInsets.statusBars.getTop(density)
    val navigationBottom = WindowInsets.navigationBars.getBottom(density)
    val ime = WindowInsets.ime
    // A tablet: sideways, lyrics or Up next open beside the art (only from their buttons), so the
    // art stays whole and lit; upright, the sleeve is the phone's: full-bleed down to the title.
    val window = room
    val aside = window.playerAside
    val heldIn = window.playerHeldIn
    // Either way up on a tablet the header, timers and tiles are set for the tablet, not a phone's sizes.
    val big = heldIn || aside
    val wide = window.width > window.height && window.width >= 560.dp
    val host = modifier.fillMaxSize().testTag("daylight-player")
        .onGloballyPositioned { coordinates ->
            anchor = coordinates.positionOnScreen() - Offset(0f, (motion?.sheetOffset?.invoke() ?: 0f).toInt().toFloat())
        }
        // Counter the window's sheet placement: the scene itself travels into the measured pill.
        .offset { IntOffset(0, -(motion?.sheetOffset?.invoke() ?: 0f).toInt()) }
        // Touches follow what's drawn: as the surface shrinks into the pill, the page around it
        // takes them again (the layer's clip bounds hit testing; the drawing is clipped the same below).
        .graphicsLayer {
            val open = expansion()
            clip = open < 1f
            if (open < 1f) {
                val compactHeight = motion?.miniSurface?.invoke()?.height ?: 56.dp.toPx()
                shape = SurfaceOutline(surface(Rect(Offset.Zero, size)), (1f - open) * compactHeight / 2f)
            }
        }
        // Closing, what's left of the surface answers no control: a tap there brings the player back.
        .then(if (motion != null) Modifier.pointerInput(motion) {
            awaitPointerEventScope {
                var tapped = false
                var down = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!motion.closing()) { tapped = false; continue }
                    event.changes.forEach { change ->
                        if (change.changedToDown()) { tapped = true; down = change.position }
                        if ((change.position - down).getDistance() > viewConfiguration.touchSlop) tapped = false
                        if (change.changedToUp() && tapped) { tapped = false; motion.reopen() }
                        change.consume()
                    }
                }
            }
        } else Modifier)
        .drawWithContent {
            val content = this
            val bounds = surface(Rect(Offset.Zero, size))
            val compactHeight = motion?.miniSurface?.invoke()?.height ?: 56.dp.toPx()
            val radius = (1f - expansion()) * compactHeight / 2f
            path.reset(); path.addRoundRect(RoundRect(bounds, CornerRadius(radius)))
            clipPath(path) {
                drawRect(lerp(motion?.miniColor ?: colors.background, colors.background, expansion()))
                scenery?.invoke(this, expansion())
                content.drawContent()
            }
        }
        // Typing in the menu (a playlist's name, a Jam code), the whole player rises with the
        // keyboard, artwork and header with it, over its own ground; it follows the keyboard per frame.
        .graphicsLayer {
            if (menuShown.value > 0f)
                translationY = -(ime.getBottom(density) - navigationBottom - 8.dp.toPx()).coerceAtLeast(0f)
        }
        .surfaceSwipe(panel == PlayerPanel.ARTWORK || aside, motion, { currentOnPanel(PlayerPanel.QUEUE) }, actions.dismiss)
    Layout(content = {
        Box(Modifier.graphicsLayer {
                val open = expansion()
                val panel = panelExpansion.value.coerceIn(0f, 1f)
                val compactRadius = motion?.miniArtworkRadius?.invoke() ?: 8.dp.toPx()
                val radius = androidx.compose.ui.util.lerp(if (aside) 0f else panel * 8.dp.toPx(), compactRadius, coverFold(open, panel))
                shape = RoundedCornerShape(with(density) { radius.toDp() }); clip = true
            }
            // Radio doesn't skip: no swiping between songs on air.
            .trackSwipe(swipe, (panel == PlayerPanel.ARTWORK || aside) && !session.controlsLocked && session.onAir == null, reduceMotion,
                previousTrack != null, nextTrack != null && session.next, actions.previousTrack, actions.next)
            .testTag("daylight-player-artwork-action")
            .clickable(onClickLabel = if (panel != PlayerPanel.ARTWORK && !aside) labels.returnToPlayer else null) {
                if (panel == PlayerPanel.ARTWORK || aside) actions.artwork() else currentOnPanel(PlayerPanel.ARTWORK)
            }) {
            // The song in hand moves with the finger and its neighbour comes in beside it.
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = swipe.offset() }) {
                // Upright on a tablet too: the cover fills the sleeve down to the title, as on a
                // phone, so there's no band between them (lyrics only open from their button).
                artwork(Modifier.fillMaxSize().testTag("daylight-player-artwork"))
            }
            // Only which side is showing recomposes; the movement itself is drawn per frame.
            val side by remember(swipe) { derivedStateOf { sign(swipe.offset()) } }
            val neighbour = if (side > 0f) previousTrack else if (side < 0f) nextTrack else null
            if (neighbour != null)
                peek(neighbour, Modifier.fillMaxSize().graphicsLayer {
                    val offset = swipe.offset()
                    translationX = offset - sign(offset) * size.width
                })
            Box(Modifier.fillMaxSize().graphicsLayer {
                // Retire the full-view shading before the mini artwork takes over.
                alpha = (if (aside) 1f else 1f - panelExpansion.value) * (1f - coverFold(expansion(), if (aside) 0f else panelExpansion.value))
            }
                .drawWithCache {
                    val bottom = Brush.verticalGradient(listOf(Color.Transparent, colors.background), startY = size.height * .46f, endY = size.height * .96f)
                    val top = Brush.verticalGradient(listOf(Color.Black.copy(alpha = .6f), Color.Transparent), endY = 200.dp.toPx())
                    // Sideways the art meets the controls' half: it fades into it, never a hard edge.
                    // Eased over the last half of the art, so it has no line where the fade starts or
                    // where the art meets the controls' ground.
                    val side = Brush.horizontalGradient(
                        0f to Color.Transparent, .1f to colors.background.copy(alpha = .04f), .3f to colors.background.copy(alpha = .22f),
                        .5f to colors.background.copy(alpha = .52f), .7f to colors.background.copy(alpha = .8f), .86f to colors.background.copy(alpha = .95f),
                        1f to colors.background, startX = size.width * .5f, endX = size.width)
                    onDrawBehind { drawRect(bottom); drawRect(top); if (wide) drawRect(side) }
                })
        }
        // Main-view dismissal remains gesture-first, with an invisible accessible target.
        Box(Modifier.fillMaxWidth().graphicsLayer { alpha = expansion() * (1f - panelExpansion.value) }
            .testTag("daylight-player-close")
            .clickable(enabled = panel == PlayerPanel.ARTWORK, onClickLabel = labels.close, onClick = actions.dismiss)
            .semantics { if (panel == PlayerPanel.ARTWORK) contentDescription = labels.close })
        PlayerTrackHeader(track, session, colors, labels, actions, onMenuAnchor, panel != PlayerPanel.ARTWORK, { panelExpansion.value }, if (menuBack) 2 else if (menuOpen) 1 else 0, reduceMotion,
            onAirMark, Modifier.graphicsLayer { alpha = ((expansion() - .2f) / .8f).coerceIn(0f, 1f) }, big)
        PlayerPanelContent(panel, session, queue, queueIndex, colors, labels, actions, reduceMotion, queueBlurEnabled,
            lyricsContent,
            coverBottom, { panelExpansion.value }, Modifier.graphicsLayer { alpha = expansion() })
        Box(Modifier.graphicsLayer { alpha = ((expansion() - .35f) / .65f).coerceIn(0f, 1f) }) {
            PlayerDeck(track, session, playhead, colors, labels, actions, panel, onPanel, onMenuAnchor, reduceMotion, progress, output,
                short = false, tall = big, menu = { menuShown.value })
            // The menu fills exactly the controls' space; while it's there it takes every touch in it.
            if (menuContent != null && (menuOpen || menuShown.value > 0f))
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures {} }) {
                    menuContent(Modifier.fillMaxSize()) { menuShown.value }
                }
        }
        // Compact text/transport blend in only at the end; they have no duplicate accessibility nodes.
        // As it lands, its ink becomes the mini player's, so the two match at the handoff.
        val compactInk = motion?.miniInk?.takeIf { it.isSpecified }?.let { lerp(it, colors.ink, (expansion() / .32f).coerceIn(0f, 1f)) } ?: colors.ink
        Row(Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = ((.32f - expansion()) / .32f).coerceIn(0f, 1f) },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(track.title, color = compactInk, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compactInline) Text(track.artist, color = colors.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(if (compactInline) 32.dp else 40.dp), contentAlignment = Alignment.Center) {
                Icon(playGlyph(session.playing, session.onAir != null), null, Modifier.size(if (compactInline) 24.dp else 30.dp), tint = compactInk)
            }
            // On air nothing skips, so the mini player it lands on has no next button either.
            if (!compactInline && session.onAir == null) {
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.FastForward, null, Modifier.size(28.dp), tint = compactInk)
                }
            }
        }
        // The compact panel handle returns to artwork; only the main view can minimize.
        Box(Modifier.fillMaxWidth().graphicsLayer { alpha = expansion() * panelExpansion.value }
            .testTag("daylight-player-panel-return")
            .panelReturnSwipe(panel != PlayerPanel.ARTWORK) { currentOnPanel(PlayerPanel.ARTWORK) }
            .clickable(enabled = panel != PlayerPanel.ARTWORK, onClickLabel = labels.returnToPlayer) {
                currentOnPanel(PlayerPanel.ARTWORK)
            }.semantics { if (panel != PlayerPanel.ARTWORK) contentDescription = labels.returnToPlayer },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(32.dp, 4.dp).background(colors.muted.copy(alpha = .45f), RoundedCornerShape(2.dp)))
        }
    }, modifier = host) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gutter = 24.dp.roundToPx()
        val t = expansion()
        val panelT = panelExpansion.value.coerceIn(0f, 1f)
        val landscape = width > height && width >= 560.dp.roundToPx()
        val laneWidth = if (landscape) width / 2 else width
        val laneX = width - laneWidth
        // The deck runs its whole lane. A phone keeps its 24dp gutter (deckX is exactly laneX +
        // gutter). Upright on a tablet it comes in from the page's margin, so the controls line up
        // with the cover above them; sideways it runs the controls' half less 40dp a side.
        val deckWidth = (when {
            heldIn -> laneWidth - window.margin.roundToPx() * 2
            window.roomy -> laneWidth - 40.dp.roundToPx() * 2
            else -> laneWidth - gutter * 2
        }).coerceAtLeast(1)
        val deckX = laneX + (laneWidth - deckWidth) / 2
        val deck = measurables[4].measure(Constraints(maxWidth = deckWidth, minWidth = deckWidth, maxHeight = (height * .6f).toInt()))
        val restDeckY = (height - navigationBottom - 8.dp.roundToPx() - deck.height).coerceAtLeast(statusTop + 48.dp.roundToPx())
        // Let the 48dp touch targets overhang the gutter; the visible 24dp icons align with timers.
        val headerOverhang = ((1f - panelT) * 12.dp.toPx()).roundToInt()
        // Beside the art there's no small cover at the header's start to make room for.
        val coverRoom = if (aside) 0 else (panelT * 56.dp.toPx()).roundToInt()
        val headerWidth = (deckWidth + headerOverhang * 2 - coverRoom).coerceAtLeast(1)
        val header = measurables[2].measure(Constraints(minWidth = headerWidth, maxWidth = headerWidth, maxHeight = height))
        // Sideways on a tablet, with nothing open beside the art, the title and controls sit as one
        // block in the middle of their half rather than under a tall empty space; opening lyrics or
        // Up next settles the controls to the foot, with the panel's own spring.
        val deckY = if (aside) {
            val centred = ((height - header.height - 10.dp.roundToPx() - deck.height) / 2 + header.height + 10.dp.roundToPx())
                .coerceAtMost(restDeckY)
            androidx.compose.ui.util.lerp(centred.toFloat(), restDeckY.toFloat(), panelT).roundToInt()
        } else restDeckY
        val fullHeaderY = (deckY - header.height - 10.dp.roundToPx()).coerceAtLeast(statusTop + 48.dp.roundToPx())
        val panelHeaderY = statusTop + 48.dp.roundToPx()
        val headerY = androidx.compose.ui.util.lerp(fullHeaderY.toFloat(), panelHeaderY.toFloat(), panelT).roundToInt()
        val sleeveBottom = (fullHeaderY + header.height + 85.dp.roundToPx()).toFloat()
        val expandedArt = if (landscape) Rect(0f, 0f, laneX.toFloat(), height.toFloat()) else Rect(0f, 0f, width.toFloat(), sleeveBottom)
        val panelArt = Rect(deckX.toFloat(), panelHeaderY.toFloat(), (deckX + 48.dp.roundToPx()).toFloat(), (panelHeaderY + 48.dp.roundToPx()).toFloat())
        val artInPlayer = if (landscape) expandedArt else morphBounds(expandedArt, panelArt, 1f - panelT)
        val targetArt = motion?.miniArtwork?.invoke()?.translate(-anchor)
        val surfaceRect = surface(Rect(0f, 0f, width.toFloat(), height.toFloat()))
        val artRect = if (targetArt != null && !landscape && panelT == 0f && t < 1f) {
            // Keep the sleeve full-bleed through the large part of the descent. It folds into
            // the cover only as the controls retire and the surface reaches the mini player.
            val sleeve = Rect(surfaceRect.left, surfaceRect.top, surfaceRect.right,
                surfaceRect.top + (artInPlayer.height * (.5f + .5f * t)).coerceAtMost(surfaceRect.height))
            morphBounds(sleeve, targetArt, 1f - coverFold(t, panelT))
        } else if (targetArt != null) morphBounds(artInPlayer, targetArt, t) else artInPlayer
        val art = measurables[0].measure(Constraints.fixed(artRect.width.roundToInt().coerceAtLeast(1), artRect.height.roundToInt().coerceAtLeast(1)))
        val close = measurables[1].measure(Constraints.fixed(deckWidth, 48.dp.roundToPx()))
        val panelY = panelHeaderY + header.height + 14.dp.roundToPx()
        coverEdge[0] = artRect.bottom - panelY
        val body = measurables[3].measure(Constraints.fixed(deckWidth, (restDeckY - panelY - 12.dp.roundToPx()).coerceAtLeast(1)))
        val mini = motion?.miniSurface?.invoke()?.translate(-anchor)
        val compactX = (targetArt?.right ?: (mini?.left ?: 0f) + 52.dp.toPx()) + (if (compactInline) 8.dp else 10.dp).toPx()
        val compactW = ((mini?.right ?: width.toFloat()) - compactX - (if (compactInline) 8.dp else 12.dp).toPx()).roundToInt().coerceAtLeast(1)
        val compact = measurables[5].measure(Constraints.fixed(compactW, (mini?.height ?: 56.dp.toPx()).roundToInt().coerceAtLeast(1)))
        val panelReturn = measurables[6].measure(Constraints.fixed(deckWidth, 48.dp.roundToPx()))
        layout(width, height) {
            art.place(artRect.left.roundToInt(), artRect.top.roundToInt())
            if (panelT < 1f) close.place(deckX, statusTop)
            body.place(deckX, panelY)
            val destinationY = mini?.top ?: headerY.toFloat()
            header.place(deckX - headerOverhang + coverRoom, androidx.compose.ui.util.lerp(destinationY, headerY.toFloat(), t).roundToInt())
            deck.place(deckX, androidx.compose.ui.util.lerp(destinationY, deckY.toFloat(), t).roundToInt())
            compact.place(compactX.roundToInt(), (mini?.top ?: height.toFloat()).roundToInt())
            if (panelT > 0f) panelReturn.place(deckX, statusTop)
        }
    }
}

@Composable
private fun PlayerTrackHeader(track: PlayerTrack, session: PlayerSession, colors: PlayerColors, labels: PlayerLabels,
    actions: PlayerActions, onMenuAnchor: (Rect) -> Unit, compact: Boolean, panelProgress: () -> Float, menuGlyph: Int,
    reduceMotion: Boolean, onAirMark: @Composable () -> Unit = {}, modifier: Modifier = Modifier,
    /** On a tablet: the title at 28sp (24 in a panel) and the artist a size up. */
    big: Boolean = false) {
    val titleSize = if (big) 28f else 21f
    val panelTitle = if (big) 24f else 18f
    // The same metadata and controls travel between both layouts; there is no duplicate header.
    Layout(content = {
        IconToggleButton(session.liked, { actions.like() }, enabled = session.canLike, modifier = Modifier.testTag("daylight-player-heart")) {
            Icon(if (session.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, labels.like,
                modifier = Modifier.size(24.dp).testTag("daylight-player-heart-glyph"), tint = if (session.liked) colors.accent else colors.ink)
        }
        Text(track.title, color = colors.ink, fontSize = titleSize.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = (if (big) -.5 else -.4).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = if (compact) TextAlign.Start else TextAlign.Center,
            modifier = Modifier.testTag("daylight-player-title").graphicsLayer {
                val scale = 1f - panelProgress().coerceIn(0f, 1f) * (1f - panelTitle / titleSize)
                scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f)
            })
        Text(track.artist, color = colors.muted, style = if (big) MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp) else MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("daylight-player-artist"))
        IconButton(actions.menu, Modifier.size(48.dp).testTag("daylight-player-menu").onGloballyPositioned { onMenuAnchor(it.boundsInWindow()) }) {
            // ••• becomes × while the menu holds the controls' place, ← on one of its pages (glyph swap: fade + 0.85 scale).
            AnimatedContent(menuGlyph, transitionSpec = {
                (fadeIn(tween(if (reduceMotion) 0 else 140)) + scaleIn(tween(if (reduceMotion) 0 else 180), initialScale = .85f)) togetherWith
                    (fadeOut(tween(if (reduceMotion) 0 else 90)) + scaleOut(tween(if (reduceMotion) 0 else 120), targetScale = .85f))
            }, label = "menu-glyph") { shown ->
                Icon(when (shown) { 2 -> Icons.AutoMirrored.Rounded.ArrowBack; 1 -> Icons.Rounded.Close; else -> Icons.Rounded.MoreHoriz },
                    when (shown) { 2 -> "Back"; 1 -> labels.close; else -> labels.menu },
                    Modifier.size(24.dp).testTag("daylight-player-menu-glyph"), tint = colors.ink)
            }
        }
        if (session.onAir != null) Box(Modifier.testTag("daylight-player-on-air")) { onAirMark() }
    }, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        val width = constraints.maxWidth
        val p = panelProgress().coerceIn(0f, 1f)
        val scale = 1f - p * (1f - panelTitle / titleSize)
        val buttonSize = 48.dp.roundToPx()
        val labelWidth = (width - buttonSize * 2 - 8.dp.roundToPx()).coerceAtLeast(1)
        val buttonConstraints = Constraints.fixed(buttonSize, buttonSize)
        val heart = measurables[0].measure(buttonConstraints)
        val title = measurables[1].measure(Constraints(maxWidth = (labelWidth / scale).roundToInt(), maxHeight = constraints.maxHeight))
        val artist = measurables[2].measure(Constraints(maxWidth = labelWidth, maxHeight = constraints.maxHeight))
        val menu = measurables[3].measure(buttonConstraints)
        // On air, the station's mark sits above the title, folding away as a panel opens.
        val mark = measurables.getOrNull(4)?.measure(Constraints(maxWidth = labelWidth))
        val markHeight = ((mark?.height?.plus(6.dp.roundToPx()) ?: 0) * (1f - p)).roundToInt()
        val titleHeight = (title.height * scale).roundToInt()
        val labelHeight = markHeight + titleHeight + artist.height
        val height = maxOf(buttonSize, labelHeight).coerceAtMost(constraints.maxHeight)
        val titleY = (height - labelHeight) / 2
        val titleX = ((width - title.width * scale) * .5f * (1f - p)).roundToInt()
        val artistX = ((width - artist.width) * .5f * (1f - p)).roundToInt()
        val heartX = ((width - buttonSize * 2) * p).roundToInt()
        // Give the moving heart a shallow arc so it never sweeps through the song text.
        val heartLift = (kotlin.math.sin(p * kotlin.math.PI) * 64.dp.toPx()).roundToInt()
        layout(width, height) {
            mark?.placeWithLayer((width - mark.width) / 2, titleY) { alpha = 1f - p }
            title.place(titleX, titleY + markHeight)
            artist.place(artistX, titleY + markHeight + titleHeight)
            heart.place(heartX, (height - buttonSize) / 2 - heartLift)
            menu.place(width - buttonSize, (height - buttonSize) / 2)
        }
    }
}

@Composable
private fun PlayerDeck(track: PlayerTrack, session: PlayerSession, playhead: PlayerPlayhead, colors: PlayerColors, labels: PlayerLabels,
    actions: PlayerActions, panel: PlayerPanel, onPanel: (PlayerPanel) -> Unit, onMenuAnchor: (Rect) -> Unit, reduceMotion: Boolean,
    progress: @Composable (Modifier, PlayerPlayhead, Boolean) -> Unit, output: @Composable () -> Unit, short: Boolean,
    /** On a tablet: the tiles run a wide lane, so they stand a little taller, glyphs a size up. */
    tall: Boolean = false,
    menu: () -> Float = { 0f }, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // Radio: the timeline can't be scrubbed and the song can't be skipped. On air the side tiles
        // become the dial (the stations either side) and the play tile rounds into the stop button.
        val onAir = session.onAir != null
        val dial = session.onAir?.let { it.previousStation != null && it.nextStation != null } == true
        progress(Modifier.fillMaxWidth().leaveFor(menu, 0), playhead, !session.controlsLocked && session.durationMs > 0 && !onAir)
        Spacer(Modifier.height(if (short) 2.dp else 10.dp))
        // On air the play tile draws in to a round button in the middle while the side tiles narrow
        // into the dial (or fold away with no other station), all one continuous motion (sides: 1 =
        // the three tiles, 0 = on air).
        val sides by animateFloatAsState(if (onAir) 0f else 1f, if (reduceMotion) tween(150) else spring(.9f, Spring.StiffnessMediumLow), label = "on-air-sides")
        val keep = if (dial) 1f else sides
        BoxWithConstraints(Modifier.fillMaxWidth().leaveFor(menu, 1)) {
            val gap = 8.dp
            val tileHeight = if (short) 64.dp else if (tall) 96.dp else 80.dp
            val playHeight = if (short) 72.dp else if (tall) 104.dp else 88.dp
            val round = if (short) 80.dp else if (tall) 112.dp else 96.dp
            val sideWidth = (maxWidth - gap * 2) / 3.18f
            // On the dial the side tiles take the room the round button leaves, so the row still
            // runs edge to edge under the timeline, as the three tiles do.
            val dialWidth = (maxWidth - round - gap * 2) / 2
            val playWidth = lerp(round, sideWidth * 1.18f, sides)
            Row(Modifier.fillMaxWidth().height(maxOf(playHeight, round)), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                if (keep > .01f) {
                    TransportButton(labels.previous, Icons.Rounded.FastRewind, if (onAir) dial else session.previous && !session.controlsLocked, colors.container, colors.ink,
                        if (onAir) actions.tunePrevious else actions.previous, reduceMotion, Modifier.width(if (dial) lerp(dialWidth, sideWidth, sides) else sideWidth * keep).height(tileHeight).graphicsLayer { alpha = keep },
                        station = session.onAir?.previousStation?.takeIf { dial }?.let { "‹ $it" }, big = tall)
                    Spacer(Modifier.width(gap * keep))
                }
                PlayButton(session, labels, colors, actions.playPause, reduceMotion,
                    Modifier.width(playWidth).height(lerp(round, playHeight, sides))
                        .then(if (onAir) Modifier.glow(colors.accent, alpha = .45f * (1f - sides)) else Modifier),
                    round = 1f - sides, big = tall)
                if (keep > .01f) {
                    Spacer(Modifier.width(gap * keep))
                    TransportButton(labels.next, Icons.Rounded.FastForward, if (onAir) dial else session.next && !session.controlsLocked, colors.container, colors.ink,
                        if (onAir) actions.tuneNext else actions.next, reduceMotion, Modifier.width(if (dial) lerp(dialWidth, sideWidth, sides) else sideWidth * keep).height(tileHeight).graphicsLayer { alpha = keep },
                        station = session.onAir?.nextStation?.takeIf { dial }?.let { "$it ›" }, big = tall)
                }
            }
        }
        Row(Modifier.fillMaxWidth().leaveFor(menu, 2).padding(top = if (short) 0.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconToggleButton(checked = panel == PlayerPanel.LYRICS, onCheckedChange = { onPanel(if (it) PlayerPanel.LYRICS else PlayerPanel.ARTWORK) },
                enabled = !session.lyricsMissing, modifier = Modifier.testTag("daylight-player-lyrics")) {
                Icon(Icons.Rounded.FormatQuote, labels.lyrics, Modifier.size(if (tall) 28.dp else 24.dp), tint = if (session.lyricsMissing) colors.muted.copy(alpha = .4f) else if (panel == PlayerPanel.LYRICS) colors.accent else colors.muted)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { output() }
            // On air the queue's panel is the station's log (with "not this one" on the song now playing).
            IconToggleButton(panel == PlayerPanel.QUEUE, { onPanel(if (it) PlayerPanel.QUEUE else PlayerPanel.ARTWORK) }, Modifier.testTag("daylight-player-queue")) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, labels.queue, Modifier.size(if (tall) 28.dp else 24.dp), tint = if (panel == PlayerPanel.QUEUE) colors.accent else colors.muted)
            }
        }
    }
}

@Composable
private fun PlayButton(session: PlayerSession, labels: PlayerLabels, colors: PlayerColors, action: () -> Unit, reduceMotion: Boolean, modifier: Modifier,
    /** 0 = the tile's own corners, 1 = fully round (on air). */
    round: Float = 0f, big: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val corner = animateFloatAsState(if (session.playing) 28f else 36f, if (reduceMotion) tween(0) else spring(.9f, Spring.StiffnessMedium), label = "play-shape")
    val scale = animateFloatAsState(if (pressed) .94f else 1f, if (reduceMotion) tween(0) else spring(.7f, Spring.StiffnessMedium), label = "play-press")
    FilledTonalButton(onClick = action, enabled = !session.controlsLocked, interactionSource = source,
        // Round on air: a corner past half the button's size just makes it a circle.
        shape = RoundedCornerShape((corner.value + (48f - corner.value) * round).dp), contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.accent, contentColor = colors.onAccent,
            disabledContainerColor = colors.accent.copy(alpha = .65f), disabledContentColor = colors.onAccent),
        modifier = modifier.testTag("daylight-player-play").semantics { contentDescription = if (!session.playing) labels.play else if (session.onAir != null) "Stop" else labels.pause }
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }) {
        if (session.busy && session.playing) CircularProgressIndicator(Modifier.size(26.dp), color = colors.onAccent, strokeWidth = 2.dp)
        else AnimatedContent(session.playing, transitionSpec = {
            (fadeIn(tween(if (reduceMotion) 0 else 140)) + scaleIn(tween(if (reduceMotion) 0 else 180), initialScale = .85f)) togetherWith
                (fadeOut(tween(if (reduceMotion) 0 else 90)) + scaleOut(tween(if (reduceMotion) 0 else 120), targetScale = .85f))
        }, label = "play-glyph") { playing ->
            Icon(playGlyph(playing, session.onAir != null), null, Modifier.size(if (big) 44.dp else 38.dp), tint = colors.onAccent)
        }
    }
}

/** Play, or what stops it: a pause, or on a station a stop (radio doesn't pause, it goes off). */
internal fun playGlyph(playing: Boolean, onAir: Boolean): ImageVector =
    when {
        !playing -> Icons.Rounded.PlayArrow
        onAir -> Icons.Rounded.Stop
        else -> Icons.Rounded.Pause
    }

@Composable
private fun TransportButton(label: String, icon: ImageVector, enabled: Boolean, container: Color, ink: Color, action: () -> Unit,
    reduceMotion: Boolean, modifier: Modifier,
    /** On air: the neighbouring station this tile tunes to, in place of the skip glyph. */
    station: String? = null, big: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) .94f else 1f, if (reduceMotion) tween(0) else spring(.7f, Spring.StiffnessMedium), label = "transport-press")
    FilledTonalButton(action, modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }, enabled = enabled,
        shape = RoundedCornerShape(24.dp), interactionSource = source, contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = container, contentColor = ink,
            disabledContainerColor = container.copy(alpha = .6f), disabledContentColor = ink.copy(alpha = .3f))) {
        // The glyph and the station's name swap like any glyph: a short fade and a little scale.
        AnimatedContent(station, transitionSpec = {
            (fadeIn(tween(if (reduceMotion) 0 else 140)) + scaleIn(tween(if (reduceMotion) 0 else 180), initialScale = .85f)) togetherWith
                (fadeOut(tween(if (reduceMotion) 0 else 90)) + scaleOut(tween(if (reduceMotion) 0 else 120), targetScale = .85f))
        }, label = "transport-glyph") { name ->
            if (name == null) Icon(icon, label, Modifier.size(if (big) 34.dp else 30.dp))
            else Text(name, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlayerPanelContent(panel: PlayerPanel, session: PlayerSession,
    queue: List<PlayerTrack>, queueIndex: Int, colors: PlayerColors, labels: PlayerLabels, actions: PlayerActions,
    reduceMotion: Boolean, queueBlurEnabled: Boolean, lyricsContent: @Composable (Modifier) -> Unit,
    coverBottom: () -> Float, panelProgress: () -> Float, modifier: Modifier) {
    val onAir = session.onAir != null
    AnimatedContent(panel, modifier, transitionSpec = {
        when {
            reduceMotion -> fadeIn(tween(0)) togetherWith fadeOut(tween(0))
            // On air the log draws itself down out of the header's cover rather than rising as a sheet.
            onAir && targetState == PlayerPanel.QUEUE -> fadeIn(tween(0)) togetherWith fadeOut(tween(160))
            onAir && initialState == PlayerPanel.QUEUE -> fadeIn(tween(180)) togetherWith fadeOut(tween(160))
            targetState == PlayerPanel.QUEUE -> (slideInVertically(spring(.9f, Spring.StiffnessMediumLow)) { it } + fadeIn(tween(180))) togetherWith fadeOut(tween(160))
            initialState == PlayerPanel.QUEUE -> fadeIn(tween(180)) togetherWith (slideOutVertically(tween(260)) { it } + fadeOut(tween(220)))
            else -> fadeIn(tween(220)) togetherWith fadeOut(tween(160))
        }
    }, label = "player-panel") { shown ->
        when (shown) {
            PlayerPanel.ARTWORK -> Spacer(Modifier.fillMaxSize())
            PlayerPanel.LYRICS -> Box(Modifier.fillMaxSize().testTag("daylight-player-lyric-list")) {
                lyricsContent(Modifier.fillMaxSize())
            }
            PlayerPanel.QUEUE -> if (session.onAir != null) {
                session.airLog?.let { OnAirLogPanel(it, session.source, colors, actions, reduceMotion, coverBottom, panelProgress, Modifier.fillMaxSize()) }
                    ?: Spacer(Modifier.fillMaxSize())
            } else Column(Modifier.fillMaxSize()) {
                DaylightQueue(queue, queueIndex, session.controlsLocked, session.shuffle, session.source, colors, labels, actions,
                    reduceMotion, queueBlurEnabled, Modifier.weight(1f), repeat = session.repeat)
                // Shuffle, repeat and autoplay sit at the foot of the queue, just over the timeline,
                // where the thumb already is.
                if (session.queueModesAvailable) Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlaybackModePill(if (session.shuffle) labels.shuffleOn else labels.shuffleOff, Icons.Rounded.Shuffle,
                        session.shuffle, !session.controlsLocked, colors, actions.shuffle, reduceMotion,
                        Modifier.weight(1f).testTag("daylight-player-shuffle"))
                    PlaybackModePill(when (session.repeat) { 1 -> labels.repeatOne; 2 -> labels.repeatAll; else -> labels.repeatOff },
                        if (session.repeat == 1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        session.repeat != 0, !session.controlsLocked, colors, actions.repeat, reduceMotion,
                        Modifier.weight(1f).testTag("daylight-player-repeat"))
                    // Repeat all keeps autoplay waiting (the service adds nothing while it's on), so ∞
                    // shows as paused: still chosen, but dimmed, until Repeat is off again.
                    val autoplayWaits = session.autoplay && session.repeat == 2
                    PlaybackModePill(
                        if (autoplayWaits) "${labels.autoplayOn}, waiting while Repeat is on"
                        else if (session.autoplay) labels.autoplayOn else labels.autoplayOff,
                        Icons.Rounded.AllInclusive,
                        session.autoplay, !session.controlsLocked, colors, actions.autoplay, reduceMotion,
                        Modifier.weight(1f).testTag("daylight-player-autoplay"), waiting = autoplayWaits)
                }
            }
        }
    }
}

/** Queue-only playback modes: contrasting fills, with explicit states for accessibility. */
@Composable
private fun PlaybackModePill(label: String, icon: ImageVector, selected: Boolean, enabled: Boolean,
    colors: PlayerColors, action: () -> Unit, reduceMotion: Boolean, modifier: Modifier, waiting: Boolean = false) {
    // Waiting: chosen but paused for now, a faint fill with the icon in ink rather than a full one.
    val container = animateColorAsState(when {
        waiting -> colors.ink.copy(alpha = .28f)
        selected -> colors.ink
        else -> colors.ink.copy(alpha = .10f)
    },
        tween(if (reduceMotion) 0 else 180), label = "queue-mode-fill")
    val ink = animateColorAsState(if (selected && !waiting) colors.background else colors.ink,
        tween(if (reduceMotion) 0 else 180), label = "queue-mode-ink")
    FilledTonalButton(action, modifier.heightIn(min = 48.dp).semantics {
        this.selected = selected
        contentDescription = label
    }, enabled = enabled, shape = RoundedCornerShape(50), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = container.value, contentColor = ink.value,
            disabledContainerColor = container.value.copy(alpha = .25f), disabledContentColor = ink.value.copy(alpha = .4f))) {
        Icon(icon, null, Modifier.size(24.dp))
    }
}

/** Vertical touch slop leaves taps, horizontal track swipes and the seek bar to their own controls. */
private fun Modifier.panelReturnSwipe(enabled: Boolean, action: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(Unit) {
        val distanceThreshold = 24.dp.toPx()
        val flickThreshold = 600.dp.toPx()
        val velocity = VelocityTracker()
        var distance = 0f
        detectVerticalDragGestures(
            onDragStart = { velocity.resetTracking(); distance = 0f },
            onDragEnd = {
                if (distance >= distanceThreshold ||
                    (distance >= 12.dp.toPx() && velocity.calculateVelocity().y >= flickThreshold)) action()
            },
            onVerticalDrag = { change, delta ->
                change.consume(); distance += delta; velocity.addPosition(change.uptimeMillis, change.position)
            },
        )
    }

/** Up opens the queue; down directly drives the surface, preserving velocity on release. */
private fun Modifier.surfaceSwipe(enabled: Boolean, motion: PlayerSurfaceMotion?, queue: () -> Unit, dismiss: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(motion) {
        val tracker = VelocityTracker()
        var distance = 0f
        var closing = false
        detectVerticalDragGestures(onDragStart = { distance = 0f; closing = false; tracker.resetTracking() },
            onDragCancel = { if (closing) motion?.release?.invoke(0f) }, onDragEnd = {
                if (closing) motion?.release?.invoke(tracker.calculateVelocity().y)
                else if (distance < -40.dp.toPx()) queue()
                else if (distance > 40.dp.toPx() && motion == null) dismiss()
            }) { change, delta ->
                change.consume(); tracker.addPosition(change.uptimeMillis, change.position)
                distance += delta
                if (!closing && distance > 0f && motion != null) { closing = true; motion.drag(distance) }
                else if (closing) motion?.drag?.invoke(delta)
            }
    }

/**
 * The controls stepping aside for the menu, row by row from the top ([order]): each sinks a
 * little and fades, a beat after the one above, and comes back the same way.
 */
private fun Modifier.leaveFor(menu: () -> Float, order: Int): Modifier = graphicsLayer {
    // Out within the first ~half of the swap, so the controls and the menu never sit on each other.
    val gone = ((menu() - order * .06f) / .34f).coerceIn(0f, 1f)
    alpha = 1f - gone
    translationY = gone * 14.dp.toPx()
    val scale = 1f - gone * .04f
    scaleX = scale; scaleY = scale
}

/** The surface as it is drawn mid-morph, so the layer's clip (and hit testing) matches it. */
private class SurfaceOutline(private val bounds: Rect, private val radius: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline =
        androidx.compose.ui.graphics.Outline.Rounded(RoundRect(bounds, CornerRadius(radius)))
}
