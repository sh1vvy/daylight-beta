// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import androidx.core.content.res.ResourcesCompat
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.sh1vvy.daylight.next.R
import com.sh1vvy.daylight.next.design.ArtworkPalette
import com.sh1vvy.daylight.next.design.Sky
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/** A palette as plain ARGB ints, for drawing on an android.graphics.Canvas. */
internal class WidgetInk(val deep: Int, val tone: Int, val glow: Int, val onGlow: Int, val ink: Int, val muted: Int) {
  companion object {
    fun of(p: ArtworkPalette) = WidgetInk(p.deep.toArgb(), p.tone.toArgb(), p.glow.toArgb(), p.onGlow.toArgb(), p.ink.toArgb(), p.muted.toArgb())
  }
}

/**
 * The pictures behind the widgets. Everything a widget shows that isn't words is drawn here once
 * per change, at the widget's own size: the cover and the light it gives off, a fine grain, the
 * Daylight timeline and the play shape. RemoteViews can't animate, so each is a still of one state.
 */
internal object WidgetFaces {
  private const val SUN = 0xFFFFB45B.toInt()

  private fun alpha(color: Int, a: Float) = ColorUtils.setAlphaComponent(color, (a * 255).toInt().coerceIn(0, 255))

  private fun paint() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

  /** A tile of monochrome noise, made once. */
  private val grainTile: Bitmap by lazy {
    val size = 128
    val random = java.util.Random(7)
    val pixels = IntArray(size * size) { val v = random.nextInt(256); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
  }

  /** A fine film grain over everything drawn so far, about two thirds of a dp per speck. */
  private fun Canvas.grain(density: Float) {
    val shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    shader.setLocalMatrix(Matrix().apply { setScale(density / 1.5f, density / 1.5f) })
    drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint().apply {
      this.shader = shader
      alpha = 20
      xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
    })
  }

  /** [content] with its corners rounded (anti-aliased, which a software clipPath isn't). */
  private fun rounded(content: Bitmap, radius: Float): Bitmap {
    val out = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
    Canvas(out).drawRoundRect(RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), radius, radius,
      paint().apply { shader = BitmapShader(content, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) })
    content.recycle()
    return out
  }

  /** [cover] filling [dst], cropped to its centre. */
  private fun Canvas.cover(cover: Bitmap, dst: RectF) {
    val scale = max(dst.width() / cover.width, dst.height() / cover.height)
    val w = dst.width() / scale
    val h = dst.height() / scale
    val left = (cover.width - w) / 2
    val top = (cover.height - h) / 2
    drawBitmap(cover, Rect(left.toInt(), top.toInt(), (left + w).toInt(), (top + h).toInt()), dst, paint())
  }

  /** The cover fading into [deep] between [from] and [to] (y px): a long, soft edge. */
  private fun Canvas.wash(deep: Int, from: Float, to: Float) {
    drawRect(0f, from, width.toFloat(), height.toFloat(), paint().apply {
      shader = LinearGradient(0f, from, 0f, to, intArrayOf(alpha(deep, 0f), alpha(deep, .55f), deep), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
    })
  }

  /** A soft shade over the top [depth] px so the mark reads on any cover, like the player's sleeve. */
  private fun Canvas.shade(deep: Int, depth: Float) {
    drawRect(0f, 0f, width.toFloat(), depth, paint().apply {
      shader = LinearGradient(0f, 0f, 0f, depth, intArrayOf(alpha(deep, .5f), alpha(deep, .18f), alpha(deep, 0f)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
    })
  }

  /** Small: the cover full-bleed, its colour rising from the bottom under the words. */
  fun small(w: Int, h: Int, radius: Float, density: Float, cover: Bitmap?, ink: WidgetInk): Bitmap {
    val content = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(content).apply {
      drawColor(ink.deep)
      cover?.let { cover(it, RectF(0f, 0f, w.toFloat(), h.toFloat())) }
      shade(ink.deep, h * .3f)
      wash(ink.deep, h * .34f, h * .9f)
      grain(density)
    }
    return rounded(content, radius)
  }

  /** Wide: the cover as light (blurred, dimmed into its deep colour); the cover itself is a pane on top. */
  fun wide(w: Int, h: Int, radius: Float, density: Float, cover: Bitmap?, ink: WidgetInk): Bitmap {
    val content = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(content).apply {
      drawColor(ink.deep)
      cover?.let { cover(blurred(it), RectF(-w * .1f, -h * .1f, w * 1.1f, h * 1.1f)) }
      // Mostly its deep colour, so light words read even over a pale cover's light.
      drawColor(alpha(ink.deep, .72f))
      grain(density)
    }
    return rounded(content, radius)
  }

  /** Tall: the player's sleeve in miniature, the cover fading into its colour from 46% to 96% of its height. */
  fun tall(w: Int, h: Int, radius: Float, density: Float, cover: Bitmap?, ink: WidgetInk): Bitmap {
    val content = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(content).apply {
      drawColor(ink.deep)
      // Full-bleed like the player's sleeve: down to just above the deck, cropped at the sides,
      // so the cover fades out behind the title rather than above it.
      val sleeve = maxOf(w.toFloat(), h - 120 * density).coerceAtMost(h.toFloat())
      cover?.let { cover(it, RectF(0f, 0f, w.toFloat(), sleeve)) }
      shade(ink.deep, sleeve * .3f)
      wash(ink.deep, sleeve * .46f, sleeve * .96f)
      grain(density)
    }
    return rounded(content, radius)
  }

  /** The cover as a pane: a rounded square with the same grain. */
  fun pane(size: Int, radius: Float, density: Float, cover: Bitmap?, ink: WidgetInk): Bitmap {
    val content = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    Canvas(content).apply {
      drawColor(ink.tone)
      cover?.let { cover(it, RectF(0f, 0f, size.toFloat(), size.toFloat())) }
      grain(density)
    }
    return rounded(content, radius)
  }

  /**
   * The Daylight timeline: the track moves, the marker stays. The whole song is the strip's width;
   * what's been heard runs thin and dim to the left of the Sun marker, what's left bright to the
   * right, both feathering out where the strip ends.
   */
  fun timeline(w: Int, h: Int, density: Float, fraction: Float, ink: WidgetInk): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val center = w / 2f
    val y = h / 2f
    val start = w * (.5f - fraction)
    val end = w * (1.5f - fraction)
    val thin = 1.5f * density
    val thick = 3f * density
    val heard = alpha(ColorUtils.blendARGB(ink.glow, ink.ink, .35f), .45f)
    val left = max(start, 0f)
    if (center - left > thin)
      c.drawRoundRect(RectF(left, y - thin / 2, center, y + thin / 2), thin / 2, thin / 2, paint().apply {
        shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(alpha(heard, 0f), heard, heard), floatArrayOf(0f, .16f, 1f), Shader.TileMode.CLAMP)
      })
    val bright = alpha(ink.ink, .92f)
    val right = minOf(end, w.toFloat())
    if (right - center > thick)
      c.drawRoundRect(RectF(center, y - thick / 2, right, y + thick / 2), thick / 2, thick / 2, paint().apply {
        shader = LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(bright, bright, alpha(bright, 0f)), floatArrayOf(0f, .84f, 1f), Shader.TileMode.CLAMP)
      })
    c.drawRoundRect(RectF(center - density, y - 6 * density, center + density, y + 6 * density), density, density, paint().apply { color = SUN })
    return out
  }

  /**
   * The play control, the player's play tile in small: in the cover's glow, its [corner] tighter
   * while playing and rounder when paused (the caller picks, as the player does).
   */
  fun play(w: Int, h: Int, corner: Float, playing: Boolean, fill: Int, glyph: Int): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), corner, corner, paint().apply { color = fill })
    c.glyph(if (playing) Glyph.PAUSE else Glyph.PLAY, w / 2f, h / 2f, minOf(w, h) * .2f, glyph)
    return out
  }

  /** A transport tile for the tall widget: prev and next in the cover's tone, like the player's deck. */
  fun tile(w: Int, h: Int, radius: Float, fill: Int, glyph: Int, kind: Glyph): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, paint().apply { color = fill })
    c.glyph(kind, w / 2f, h / 2f, minOf(w, h) * .17f, glyph)
    return out
  }

  enum class Glyph { PLAY, PAUSE, PREVIOUS, NEXT }

  enum class Face(val font: Int) { UI(R.font.figtree), ACCENT(R.font.bricolage_grotesque) }

  /**
   * Words set in Daylight's own type. Launchers inflate widgets with system fonts only (checked on
   * the S22's One UI launcher: `android:fontFamily="@font/figtree"` came out as Roboto), so titles
   * are drawn here instead, at the phone's text scale, [width] px wide and as tall as the lines.
   */
  fun words(
    context: android.content.Context,
    text: String,
    sp: Float,
    weight: Int,
    color: Int,
    width: Int,
    maxLines: Int = 1,
    center: Boolean = false,
    face: Face = Face.UI,
  ): Bitmap {
    val paint =
      TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = ResourcesCompat.getFont(context, face.font)
        fontVariationSettings = "'wght' $weight"
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.resources.displayMetrics)
        letterSpacing = if (sp >= 15) -.01f else 0f
        this.color = color
      }
    val layout =
      StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
        .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .setIncludePad(false)
        .setLineSpacing(0f, 1.04f)
        .build()
    val out = Bitmap.createBitmap(width.coerceAtLeast(1), layout.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    layout.draw(Canvas(out))
    return out
  }

  /** Simple solid glyphs, [r] from the centre to their edge. */
  private fun Canvas.glyph(kind: Glyph, cx: Float, cy: Float, r: Float, color: Int) {
    val fill = paint().apply { this.color = color; pathEffect = CornerPathEffect(r * .22f) }
    when (kind) {
      Glyph.PAUSE -> {
        val bar = r * .5f
        val gap = r * .5f
        drawRoundRect(RectF(cx - gap / 2 - bar, cy - r * .85f, cx - gap / 2, cy + r * .85f), bar / 3, bar / 3, fill)
        drawRoundRect(RectF(cx + gap / 2, cy - r * .85f, cx + gap / 2 + bar, cy + r * .85f), bar / 3, bar / 3, fill)
      }
      Glyph.PLAY -> drawPath(Path().apply {
        moveTo(cx - r * .7f, cy - r)
        lineTo(cx + r * 1.05f, cy)
        lineTo(cx - r * .7f, cy + r)
        close()
      }, fill)
      Glyph.PREVIOUS, Glyph.NEXT -> {
        val d = if (kind == Glyph.NEXT) 1f else -1f
        drawPath(Path().apply {
          moveTo(cx - d * r * .75f, cy - r * .8f)
          lineTo(cx + d * r * .55f, cy)
          lineTo(cx - d * r * .75f, cy + r * .8f)
          close()
        }, fill)
        val x = cx + d * r * .78f
        drawRoundRect(RectF(x - r * .14f, cy - r * .8f, x + r * .14f, cy + r * .8f), r * .14f, r * .14f, fill)
      }
    }
  }

  /**
   * The sky as it is now, in a circle: the Daylight theme's gradient for this minute, the sun's
   * bloom on its arc between sunrise and sunset (larger and warmer when low), and stars as the
   * night deepens.
   */
  fun sky(d: Int, density: Float, minute: Float, sunrise: Int, sunset: Int): Bitmap {
    val content = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
    val c = Canvas(content)
    val g = Sky.gradientAt(minute, sunrise, sunset)
    val s = d.toFloat()
    c.drawRect(0f, 0f, s, s, paint().apply {
      shader = LinearGradient(0f, 0f, 0f, s, intArrayOf(g.top.toArgb(), g.middle.toArgb(), g.horizon.toArgb()), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    })
    if (g.night > .15f) {
      val random = java.util.Random(11)
      val star = paint()
      repeat(30) {
        val x = random.nextFloat() * s
        val y = random.nextFloat() * s * .7f
        star.color = alpha(0xFFFFFFFF.toInt(), g.night * (.25f + random.nextFloat() * .5f))
        c.drawCircle(x, y, (.5f + random.nextFloat() * .6f) * density, star)
      }
    }
    if (minute in (sunrise - 25f)..(sunset + 25f) && sunset > sunrise) {
      val t = ((minute - sunrise) / (sunset - sunrise)).coerceIn(-.05f, 1.05f)
      val lift = sin(PI * t.coerceIn(0f, 1f)).toFloat()
      val x = s * (.14f + .72f * t)
      val y = s * (.9f - .62f * lift)
      val sun = g.sun.toArgb()
      val bloom = s * (.32f + .18f * (1 - lift))
      c.drawCircle(x, y, bloom, paint().apply {
        shader = RadialGradient(x, y, bloom, intArrayOf(alpha(sun, .9f), alpha(sun, .55f), alpha(sun, .2f), alpha(sun, 0f)), floatArrayOf(0f, .12f, .45f, 1f), Shader.TileMode.CLAMP)
      })
      // The sun itself: a bright core that feathers into its bloom, never a hard-edged disc.
      val core = s * .07f
      val white = ColorUtils.blendARGB(sun, 0xFFFFFFFF.toInt(), .7f)
      c.drawCircle(x, y, core, paint().apply {
        shader = RadialGradient(x, y, core, intArrayOf(white, white, alpha(sun, .6f), alpha(sun, 0f)), floatArrayOf(0f, .38f, .62f, 1f), Shader.TileMode.CLAMP)
      })
    }
    c.grain(density)
    val out = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
    Canvas(out).drawCircle(s / 2, s / 2, s / 2, paint().apply { shader = BitmapShader(content, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) })
    content.recycle()
    return out
  }

  /** Three passes of a box blur over a 48 px copy: the cover's light with its detail gone. */
  private fun blurred(source: Bitmap): Bitmap {
    val size = 48
    val small = Bitmap.createScaledBitmap(source, size, size, true)
    val a = IntArray(size * size)
    small.getPixels(a, 0, size, 0, 0, size, size)
    val b = IntArray(size * size)
    repeat(3) {
      boxPass(a, b, size, horizontal = true, radius = 5)
      boxPass(b, a, size, horizontal = false, radius = 5)
    }
    return Bitmap.createBitmap(a, size, size, Bitmap.Config.ARGB_8888)
  }

  private fun boxPass(src: IntArray, dst: IntArray, size: Int, horizontal: Boolean, radius: Int) {
    for (line in 0 until size) {
      for (i in 0 until size) {
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        for (k in -radius..radius) {
          val j = (i + k).coerceIn(0, size - 1)
          val p = if (horizontal) src[line * size + j] else src[j * size + line]
          r += (p shr 16) and 0xFF
          g += (p shr 8) and 0xFF
          b += p and 0xFF
          n++
        }
        val color = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        if (horizontal) dst[line * size + i] = color else dst[i * size + line] = color
      }
    }
  }
}
