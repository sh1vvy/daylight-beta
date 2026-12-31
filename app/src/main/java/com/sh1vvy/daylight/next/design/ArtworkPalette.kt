// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Colours borrowed from what's playing. Always a dark, artwork-lit set:
 * - [deep] background, [tone] containers,
 * - [glow] the accent (play button, active icons), [onGlow] on top of it,
 * - [ink] text, [muted] secondary text.
 */
@Immutable
data class ArtworkPalette(
  val deep: Color,
  val tone: Color,
  val glow: Color,
  val onGlow: Color,
  val ink: Color,
  val muted: Color,
) {
  companion object {
    /** No artwork, or artwork without colour: Night with Sun as the light. */
    val Neutral =
      ArtworkPalette(
        deep = Color(0xFF141214),
        tone = Color(0xFF26232A),
        glow = Sun,
        onGlow = OnSun,
        ink = Color(0xFFF4EFEA),
        muted = Color(0xFFA39C99),
      )
  }
}

/** WCAG contrast ratio between two opaque colours. */
fun contrast(a: Color, b: Color): Float {
  val la = a.luminance() + .05f
  val lb = b.luminance() + .05f
  return max(la, lb) / min(la, lb)
}

private fun hsl(h: Float, s: Float, l: Float): Color {
  val c = (1 - abs(2 * l - 1)) * s
  val hp = ((h % 360 + 360) % 360) / 60f
  val x = c * (1 - abs(hp % 2 - 1))
  val (r, g, b) =
    when (hp.toInt()) {
      0 -> Triple(c, x, 0f)
      1 -> Triple(x, c, 0f)
      2 -> Triple(0f, c, x)
      3 -> Triple(0f, x, c)
      4 -> Triple(x, 0f, c)
      else -> Triple(c, 0f, x)
    }
  val m = l - c / 2
  return Color((r + m).coerceIn(0f, 1f), (g + m).coerceIn(0f, 1f), (b + m).coerceIn(0f, 1f))
}

/** Lightens [h]/[s] from [l] until it reaches [ratio] against [against] (dark backgrounds). */
private fun lightAgainst(h: Float, s: Float, l: Float, against: Color, ratio: Float): Color {
  var light = l
  var color = hsl(h, s, light)
  while (contrast(color, against) < ratio && light < 1f) {
    light = min(1f, light + .02f)
    color = hsl(h, s, light)
  }
  return color
}

/** Darkens until it reaches [ratio] against [against] (light accents). */
private fun darkAgainst(h: Float, s: Float, l: Float, against: Color, ratio: Float): Color {
  var light = l
  var color = hsl(h, s, light)
  while (contrast(color, against) < ratio && light > 0f) {
    light = max(0f, light - .02f)
    color = hsl(h, s, light)
  }
  return color
}

private class HueBins {
  val weight = FloatArray(BINS)
  val sin = FloatArray(BINS)
  val cos = FloatArray(BINS)
  val saturation = FloatArray(BINS)

  fun add(hue: Float, sat: Float, w: Float) {
    val bin = ((hue / 360f) * BINS).toInt().coerceIn(0, BINS - 1)
    val rad = Math.toRadians(hue.toDouble())
    weight[bin] += w
    sin[bin] += (sin(rad) * w).toFloat()
    cos[bin] += (cos(rad) * w).toFloat()
    saturation[bin] += sat * w
  }

  /** Strongest neighbourhood (bin ± 1): its weighted mean hue and saturation. */
  fun peak(): Pair<Float, Float>? {
    var best = -1
    var bestWeight = 0f
    for (i in 0 until BINS) {
      val w = weight[(i + BINS - 1) % BINS] + weight[i] + weight[(i + 1) % BINS]
      if (w > bestWeight) {
        best = i
        bestWeight = w
      }
    }
    if (best < 0) return null
    var s = 0f
    var c = 0f
    var sat = 0f
    for (i in listOf((best + BINS - 1) % BINS, best, (best + 1) % BINS)) {
      s += sin[i]
      c += cos[i]
      sat += saturation[i]
    }
    val hue = ((Math.toDegrees(atan2(s.toDouble(), c.toDouble())).toFloat()) + 360f) % 360f
    return hue to sat / bestWeight
  }

  companion object {
    const val BINS = 24
  }
}

/**
 * Derives the palette from downsampled ARGB pixels. [deep]/[tone] follow the most present hue;
 * [glow] follows the brightest vivid hue, so a dark red cover with an orange highlight gets an
 * orange light. Text meets 4.5:1 on [deep] and [tone]; [onGlow] meets 4.5:1 on [glow].
 */
fun artworkPalette(pixels: IntArray): ArtworkPalette {
  val present = HueBins()
  val vivid = HueBins()
  var counted = 0
  var chromaTotal = 0f
  for (argb in pixels) {
    if ((argb ushr 24) < 128) continue
    val r = (argb shr 16 and 255) / 255f
    val g = (argb shr 8 and 255) / 255f
    val b = (argb and 255) / 255f
    val hi = max(r, max(g, b))
    val lo = min(r, min(g, b))
    val chroma = hi - lo
    val l = (hi + lo) / 2
    counted++
    if (chroma < .08f) continue
    val s = chroma / (1 - abs(2 * l - 1)).coerceAtLeast(.0001f)
    val h =
      when (hi) {
        r -> 60 * (((g - b) / chroma) % 6)
        g -> 60 * ((b - r) / chroma + 2)
        else -> 60 * ((r - g) / chroma + 4)
      }.let { (it + 360) % 360 }
    chromaTotal += chroma
    present.add(h, s, chroma)
    vivid.add(h, s, chroma * chroma * l)
  }
  if (counted == 0 || chromaTotal / counted < .04f) return ArtworkPalette.Neutral
  val (hue, sat) = present.peak() ?: return ArtworkPalette.Neutral
  val (glowHue, glowSat) = vivid.peak() ?: (hue to sat)

  val deepSat = sat.coerceIn(.12f, .55f)
  val deep = hsl(hue, deepSat, .11f)
  val tone = hsl(hue, deepSat * .88f, .20f)
  val glowS = (glowSat * 1.2f).coerceIn(.45f, 1f)
  val glow = lightAgainst(glowHue, glowS, .80f, tone, 3f)
  val onGlow = darkAgainst(hue, (deepSat + .1f).coerceAtMost(.65f), .14f, glow, 4.5f)
  val ink = lightAgainst(glowHue, glowS, .96f, tone, 4.5f)
  val muted = lightAgainst(glowHue, glowS * .5f, .78f, tone, 4.5f)
  return ArtworkPalette(deep, tone, glow, onGlow, ink, muted)
}

/** Downsample once on a worker; the image loader keeps the cover itself. */
fun artworkPalette(bitmap: Bitmap): ArtworkPalette {
  val size = 32
  val small = Bitmap.createScaledBitmap(bitmap, size, size, true)
  val pixels = IntArray(size * size)
  small.getPixels(pixels, 0, size, 0, 0, size, size)
  if (small !== bitmap) small.recycle()
  return artworkPalette(pixels)
}

private val palettes = LruCache<String, ArtworkPalette>(48)

/**
 * The palette for [artwork], cross-fading over 450 ms whenever it changes. Keeps the previous
 * palette while the next one loads so nothing flashes to neutral between tracks.
 */
@Composable
fun rememberArtworkPalette(artwork: String?): ArtworkPalette = animatePalette(rememberArtworkPaletteTarget(artwork))

/**
 * The palette without the cross-fade: for small things in long lists (a row's cover glow, a
 * tile's tint), which appear with their colour already set. Fading six colours per row while
 * a list scrolls costs frames for an effect nobody sees.
 */
@Composable
fun rememberArtworkPaletteTarget(artwork: String?): ArtworkPalette {
  val context = LocalContext.current
  // A cover a tile has already shown is in memory: its colours are worked out on the spot, so a
  // page opening from that tile is in its own colour from the first frame, not neutral first.
  var target by remember { mutableStateOf(artwork?.let { palettes.get(it) ?: paletteFromMemory(context, it) } ?: ArtworkPalette.Neutral) }
  LaunchedEffect(artwork) {
    if (artwork == null) {
      target = ArtworkPalette.Neutral
      return@LaunchedEffect
    }
    target = loadArtworkPalette(context, artwork) ?: ArtworkPalette.Neutral
  }
  return target
}

/**
 * The palette for [artwork], from the cache or computed and cached; null if the cover can't be
 * loaded. Also used to warm the player's colours as a song starts, before anyone opens it.
 */
suspend fun loadArtworkPalette(context: android.content.Context, artwork: String): ArtworkPalette? {
  palettes.get(artwork)?.let { return it }
  paletteFromMemory(context, artwork)?.let { return it }
  val loaded =
    try {
      SingletonImageLoader.get(context)
        .execute(ImageRequest.Builder(context).data(artwork).size(64, 64).allowHardware(false).build())
        .image
        ?.let { withContext(Dispatchers.Default) { artworkPalette(it.toBitmap()) } }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  if (loaded != null) palettes.put(artwork, loaded)
  return loaded
}

/** The palette from a copy of [artwork] already decoded in memory (the smallest), or null. */
fun paletteFromMemory(context: android.content.Context, artwork: String): ArtworkPalette? {
  val key = com.sh1vvy.daylight.next.cachedArtworkKey(context, artwork, smallest = true) ?: return null
  val image = SingletonImageLoader.get(context).memoryCache?.get(coil3.memory.MemoryCache.Key(key))?.image ?: return null
  // A hardware bitmap is copied back once by the scale; the smallest copy keeps that cheap.
  val palette = runCatching { artworkPalette(image.toBitmap()) }.getOrNull() ?: return null
  palettes.put(artwork, palette)
  return palette
}

@Composable
private fun animatePalette(target: ArtworkPalette): ArtworkPalette {
  val spec = Motion.light<Color>()
  val deep by animateColorAsState(target.deep, spec, label = "palette-deep")
  val tone by animateColorAsState(target.tone, spec, label = "palette-tone")
  val glow by animateColorAsState(target.glow, spec, label = "palette-glow")
  val onGlow by animateColorAsState(target.onGlow, spec, label = "palette-on-glow")
  val ink by animateColorAsState(target.ink, spec, label = "palette-ink")
  val muted by animateColorAsState(target.muted, spec, label = "palette-muted")
  return ArtworkPalette(deep, tone, glow, onGlow, ink, muted)
}
