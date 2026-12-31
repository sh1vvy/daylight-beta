// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How wide the window is, by Android's window size classes (compact < 600dp, medium < 840,
 * expanded < 1200, large < 1600, extra large beyond). Phones are compact; a tablet is expanded
 * upright and large sideways (the Xiaomi Pad 8 is about 950 × 1420dp).
 *
 * Compact is the design as it's always been: every tablet change is gated on [Room.roomy], so phones
 * never move.
 */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED, LARGE, EXTRA_LARGE }

@Immutable
data class Room(val width: Dp, val height: Dp) {
  val widthClass: WidthClass
    get() =
      when {
        width < 600.dp -> WidthClass.COMPACT
        width < 840.dp -> WidthClass.MEDIUM
        width < 1200.dp -> WidthClass.EXPANDED
        width < 1600.dp -> WidthClass.LARGE
        else -> WidthClass.EXTRA_LARGE
      }

  /** Anything wider than a phone. */
  val roomy: Boolean
    get() = width >= 600.dp

  /** Wider than tall with room for two panes side by side (a tablet held sideways). */
  val twoPane: Boolean
    get() = width >= 840.dp && width > height

  /**
   * Sideways on a tablet the player keeps its art on the left and lyrics (or Up next) beside it,
   * above the controls, rather than leaving that half empty.
   */
  val playerAside: Boolean
    get() = twoPane && height >= 600.dp

  /** Upright on a tablet: the player shows the whole square cover, lit from behind by itself. */
  val playerHeldIn: Boolean
    get() = width >= 600.dp && width <= height

  /**
   * The page's side margin: a phone's 20dp, growing with the window so content never runs to
   * the edges of a large screen.
   */
  val margin: Dp
    get() =
      when (widthClass) {
        WidthClass.COMPACT -> Space.page
        WidthClass.MEDIUM -> 32.dp
        WidthClass.EXPANDED -> 40.dp
        else -> 56.dp
      }

  /**
   * How many columns a list of rows (songs, albums, artists as rows) runs in: one on phones and
   * narrow windows, two from expanded width (840dp, a tablet upright), three from 1400dp (sideways).
   * Each column stays 400–600dp, the width a row of cover, title and artist reads at; one row
   * stretched across a tablet leaves its ••• a hand's width from its title.
   */
  val rowColumns: Int
    get() =
      when {
        width >= 1400.dp -> 3
        width >= 840.dp -> 2
        else -> 1
      }

  /** Rows on a tablet are a size up: covers and type (a phone gets 1×). */
  val rowScale: Float
    get() = if (roomy) 1.1f else 1f
}

/** The window's size now (follows rotation and resizing without the activity restarting). */
val room: Room
  @Composable
  @ReadOnlyComposable
  get() = LocalConfiguration.current.let { Room(it.screenWidthDp.dp, it.screenHeightDp.dp) }

/** Widths things are held to on a big screen, so they read and reach like they were made for it. */
object Held {
  /** Running text and lists of rows: about 70 characters of body text. */
  val reading = 640.dp
  /** A column of words that isn't running text (daylight.fm's words, a list of ranked rows). */
  val column = 720.dp
}

/** Fills the width up to [max], centred: a phone never reaches the cap, a tablet holds content in. */
fun Modifier.held(max: Dp): Modifier = fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max)

/**
 * A list of rows laid out [columns] across inside a LazyColumn: each line of the grid is one lazy
 * item, so long lists stay lazy. [down] fills a column before the next (a ranked list read down,
 * like an album's top songs); otherwise rows run in reading order across. [line] is the lazy
 * item's own modifier (e.g. `animateItem`) for a line of the grid; a row's own `animateItem` only
 * reaches the lazy list when there is one column. With one column it is the plain list, keyed by
 * [key] as before, so a phone's list is unchanged.
 */
fun <T> LazyListScope.rowGrid(
  rows: List<T>,
  columns: Int,
  key: (Int, T) -> Any,
  contentType: Any? = "row",
  down: Boolean = false,
  gap: Dp = 0.dp,
  line: LazyItemScope.() -> Modifier = { Modifier },
  row: @Composable LazyItemScope.(Int, T) -> Unit,
) {
  if (columns <= 1) {
    items(rows.size, key = { key(it, rows[it]) }, contentType = { contentType }) { row(it, rows[it]) }
    return
  }
  val lines = (rows.size + columns - 1) / columns
  fun at(line: Int, column: Int): Int = if (down) column * lines + line else line * columns + column
  items(lines, key = { "grid:${key(at(it, 0), rows[at(it, 0)])}" }, contentType = { "grid-$contentType" }) { index ->
    Row(line().fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
      repeat(columns) { column ->
        Box(Modifier.weight(1f)) { at(index, column).takeIf { it < rows.size }?.let { row(it, rows[it]) } }
      }
    }
  }
}
