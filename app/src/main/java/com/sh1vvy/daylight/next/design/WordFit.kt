package com.sh1vvy.daylight.next.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer

/**
 * [style], made smaller only as far as it takes for the longest word of [text] to fit [width] px
 * on one line, so a big title never breaks inside a word ("beabadoobe / e"). Text whose words
 * all fit keeps its size; long titles still wrap between words.
 */
internal fun fitWords(measurer: TextMeasurer, text: String, style: TextStyle, width: Int): TextStyle {
  if (width <= 0) return style
  val widest = text.split(' ', '\n').filter { it.isNotBlank() }.maxOfOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } ?: return style
  if (widest <= width) return style
  val k = width.toFloat() / widest * .98f
  return style.copy(fontSize = style.fontSize * k, lineHeight = style.lineHeight * k, letterSpacing = style.letterSpacing * k)
}

// Fitted titles, so a page opened again (or rebuilt while covered) doesn't measure its words anew
// on the frame it opens on.
private val fitted = android.util.LruCache<FitKey, TextStyle>(64)

private data class FitKey(val text: String, val style: TextStyle, val width: Int, val density: Float, val fontScale: Float)

@Composable
internal fun rememberWordFit(text: String, style: TextStyle, width: Int): TextStyle {
  val measurer = rememberTextMeasurer()
  val density = androidx.compose.ui.platform.LocalDensity.current
  return remember(text, style, width, density) {
    val key = FitKey(text, style, width, density.density, density.fontScale)
    fitted.get(key) ?: fitWords(measurer, text, style, width).also { fitted.put(key, it) }
  }
}
