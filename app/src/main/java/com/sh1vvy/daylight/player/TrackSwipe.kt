// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A horizontal swipe between songs that follows the finger: the song in hand moves with it and
 * its neighbour comes in from the side. Let go past [COMMIT] of the width, or fling, and the skip
 * happens at once; the neighbour then glides the rest of the way with the finger's speed. The
 * skip never waits on the glide or on any artwork, so swiping through songs quickly skips every
 * time. Otherwise everything springs home. With no neighbour on that side the pull meets resistance.
 */
@Stable
class TrackSwipe internal constructor(private val scope: CoroutineScope, private val trackId: () -> String) {
    private val offset = Animatable(0f)

    // Skips asked for and not yet seen (quick swipes can ask for several), which way, and across
    // how wide a space.
    private var pending = 0
    private var pendingDirection = 0f
    private var pendingWidth = 0f

    /** Where the current song's content sits now, in px; its neighbour sits one width beyond. */
    fun offset(): Float = offset.value

    /**
     * Called when the song changes. After a swipe's skip, the song that was coming in is now the
     * current one: its content keeps exactly the place it had and glides on home from there.
     */
    internal suspend fun settle(reduced: Boolean) {
        if (pending == 0) {
            // The song changed some other way (it ended, a button): whatever was mid-swipe goes home.
            if (offset.value != 0f) offset.animateTo(0f, if (reduced) spring(1f, 800f) else spring(.92f, 240f))
            return
        }
        pending--
        val velocity = offset.velocity
        offset.snapTo((offset.value - pendingDirection * pendingWidth).coerceIn(-pendingWidth, pendingWidth))
        held = offset.value
        // More skips on the way: keep heading for the next neighbour; otherwise land.
        offset.animateTo(if (pending > 0) pendingDirection * pendingWidth else 0f, if (reduced) spring(1f, 800f) else spring(1f, 200f), velocity)
    }

    // The finger's position, kept here so drags add up even before the snaps they launch have run.
    private var held = 0f

    internal fun start() {
        held = offset.value
        scope.launch { offset.stop() }
    }

    internal fun drag(delta: Float, width: Float, canPrevious: Boolean, canNext: Boolean) {
        val next = held + delta
        // Past the last (or before the first) song, the pull gives a little and then holds.
        val blocked = (next > 0 && !canPrevious) || (next < 0 && !canNext)
        held = (if (blocked) held + delta * .3f * (1f - abs(held) / (width * .25f)).coerceIn(0f, 1f) else next).coerceIn(-width, width)
        val value = held
        scope.launch { offset.snapTo(value) }
    }

    internal fun release(velocity: Float, width: Float, flingVelocity: Float, reduced: Boolean,
        canPrevious: Boolean, canNext: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
        val current = held
        val direction = if (abs(velocity) > flingVelocity) sign(velocity) else if (abs(current) > width * COMMIT) sign(current) else 0f
        val allowed = (direction > 0 && canPrevious) || (direction < 0 && canNext)
        // A fling back toward the middle cancels, wherever the finger had got to.
        if (direction == 0f || !allowed || (current != 0f && direction != sign(current))) {
            scope.launch { offset.animateTo(0f, if (reduced) spring(1f, 800f) else spring(.92f, 240f), velocity) }
            return
        }
        // Skip now; the picture follows.
        val from = trackId()
        if (pending > 0 && pendingDirection != direction) pending = 0
        pending++
        pendingDirection = direction
        pendingWidth = width
        if (direction > 0) onPrevious() else onNext()
        scope.launch {
            // Glide toward the neighbour until the song changes (then [settle] carries it home).
            offset.animateTo(direction * width, if (reduced) spring(1f, 800f) else spring(1f, 200f), velocity)
        }
        scope.launch {
            // If the engine never moves (a failed skip), bring the song back rather than leave a gap.
            delay(1_500)
            if (pending > 0 && trackId() == from) {
                pending = 0
                offset.animateTo(0f, spring(.92f, 240f))
            }
        }
    }

    companion object {
        /** Share of the width past which a slow release commits. */
        const val COMMIT = .22f
    }
}

@Composable
fun rememberTrackSwipe(trackId: String, reduced: Boolean = false): TrackSwipe {
    val scope = rememberCoroutineScope()
    val id by rememberUpdatedState(trackId)
    val swipe = remember { TrackSwipe(scope) { id } }
    LaunchedEffect(trackId) { swipe.settle(reduced) }
    return swipe
}

/**
 * Drives [swipe] from horizontal drags on this element. The neighbours and actions are read as
 * they are at each moment, so a song changing mid-gesture (a quick second swipe) never restarts
 * or cancels the gesture in hand.
 */
fun Modifier.trackSwipe(swipe: TrackSwipe, enabled: Boolean, reduced: Boolean, canPrevious: Boolean, canNext: Boolean,
    onPrevious: () -> Unit, onNext: () -> Unit): Modifier =
    if (!enabled) this else composed {
        val previous by rememberUpdatedState(canPrevious)
        val next by rememberUpdatedState(canNext)
        val goPrevious by rememberUpdatedState(onPrevious)
        val goNext by rememberUpdatedState(onNext)
        pointerInput(swipe, reduced) {
            val tracker = VelocityTracker()
            val fling = 900.dp.toPx()
            detectHorizontalDragGestures(
                onDragStart = { tracker.resetTracking(); swipe.start() },
                onDragEnd = { swipe.release(tracker.calculateVelocity().x, size.width.toFloat(), fling, reduced, previous, next, goPrevious, goNext) },
                onDragCancel = { swipe.release(0f, size.width.toFloat(), fling, reduced, false, false, goPrevious, goNext) },
            ) { change, delta ->
                change.consume()
                tracker.addPosition(change.uptimeMillis, change.position)
                swipe.drag(delta, size.width.toFloat(), previous, next)
            }
        }
    }
