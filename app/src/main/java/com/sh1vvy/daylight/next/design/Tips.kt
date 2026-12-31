// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** The gestures Daylight teaches, each once, in place, the first time it matters. */
internal enum class Tip(val key: String, val words: String) {
  STAGE("stage", "Swipe for the next one"),
  TUCK("tuck", "Scroll down and it tucks in beside the dock"),
  TIMELINE("timeline", "The song moves, the marker stays. Drag it"),
  MENU("menu", "More for this song is under •••"),
  BACK("back", "Swipe in from the edge to go back"),
}

/**
 * Which tips are still to come. Only an install that began at the welcome gets them: someone
 * already at home in the app never sees one. A tip is learnt when you do its gesture or tap it
 * away; one you never act on retires after it has been shown on three opens of the app. One at a
 * time, never two on screen.
 */
internal object Tips {
  private val learnt = mutableStateMapOf<Tip, Boolean>()
  private var prefs: android.content.SharedPreferences? = null
  private val shownThisOpen = mutableSetOf<Tip>()

  /** The one being said now, in the caption above the dock (or in the player's own line). */
  var showing by mutableStateOf<Tip?>(null)
    private set

  fun load(context: Context) {
    if (prefs != null) return
    val p = context.applicationContext.getSharedPreferences("tips", Context.MODE_PRIVATE)
    prefs = p
    val on = p.getBoolean(ON, false)
    Tip.entries.forEach { learnt[it] = !on || p.getBoolean(it.key, false) }
  }

  /** The welcome was shown on this install: its tips are all to come. */
  fun begin(context: Context) {
    load(context)
    val p = prefs ?: return
    if (p.getBoolean(ON, false)) return
    p.edit().putBoolean(ON, true).apply()
    Tip.entries.forEach { learnt[it] = p.getBoolean(it.key, false) }
  }

  fun pending(tip: Tip): Boolean = learnt[tip] == false

  /** Whether [tip] may be said now: still to come, not already said this open, and nothing else being said. */
  fun mayShow(tip: Tip): Boolean = pending(tip) && tip !in shownThisOpen && (showing == null || showing == tip)

  /** Says [tip]; counted toward its three opens. */
  fun show(tip: Tip) {
    if (!pending(tip) || (showing != null && showing != tip)) return
    if (shownThisOpen.add(tip)) {
      val p = prefs ?: return
      val times = p.getInt("${tip.key}-shown", 0) + 1
      p.edit().putInt("${tip.key}-shown", times).apply()
      if (times >= RETIRE) p.edit().putBoolean(tip.key, true).apply()
    }
    showing = tip
  }

  /** It has been said for long enough: it comes back on a later open unless retired. */
  fun quiet(tip: Tip) {
    if (showing == tip) showing = null
  }

  /** You did it (or tapped it away): never again. */
  fun learnt(tip: Tip) {
    if (learnt[tip] == false) {
      learnt[tip] = true
      prefs?.edit()?.putBoolean(tip.key, true)?.apply()
    }
    if (showing == tip) showing = null
  }

  private const val ON = "on"
  private const val RETIRE = 3
}

/**
 * The tip being said, above the floating player: a capsule in the dock's colour like a note, but
 * marked with a small Sun so it reads as Daylight showing you something rather than telling you
 * something happened. Tap it to put it away; it goes quiet by itself after a while.
 */
@Composable
internal fun TipCaption(modifier: Modifier = Modifier, skip: Set<Tip> = emptySet()) {
  val c = LocalDaylightColors.current
  val tip = Tips.showing?.takeIf { it !in skip }
  LaunchedEffect(tip) {
    val shown = tip ?: return@LaunchedEffect
    delay(9_000)
    Tips.quiet(shown)
  }
  AnimatedContent(
    tip,
    modifier,
    transitionSpec = {
      (slideInVertically(spring(.82f, 320f)) { it / 2 } + fadeIn(tween(260))) togetherWith
        (slideOutVertically(tween(220)) { it / 3 } + fadeOut(tween(180)))
    },
    contentAlignment = Alignment.BottomCenter,
    label = "tip",
  ) { shown ->
    if (shown == null) return@AnimatedContent
    Row(
      Modifier.padding(horizontal = 24.dp)
        .widthIn(max = 420.dp)
        .heightIn(min = 44.dp)
        .glow(Color.Black, alpha = .12f, spread = .7f)
        .background(c.dock, DaylightShape.Capsule)
        .pressable(onClickLabel = "Got it") { Tips.learnt(shown) }
        .semantics { liveRegion = LiveRegionMode.Polite }
        .padding(horizontal = 18.dp)
        .testTag("tip-${shown.key}"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.size(6.dp).background(TipSun, CircleShape))
      Spacer(Modifier.width(10.dp))
      Text(
        shown.words,
        Modifier.padding(vertical = 11.dp),
        style = TextStyle(fontFamily = AppFont, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
        color = c.text,
        maxLines = 2,
      )
    }
  }
}

private val TipSun = Color(0xFFFFB45B)
