// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val fields = LruCache<String, Bitmap>(6)

/** Lets the blurred fields go when Android needs the memory back. */
internal fun dropAcrylicFields() = fields.evictAll()

/** Blur only 32 × 32 artwork pixels once per cover, on a worker, including Android 8–11. */
private fun soften(bitmap: Bitmap): Bitmap {
  val size = 32
  val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
  var pixels = IntArray(size * size)
  scaled.getPixels(pixels, 0, size, 0, 0, size, size)
  repeat(3) {
    val output = IntArray(pixels.size)
    for (y in 0 until size) for (x in 0 until size) {
      var red = 0
      var green = 0
      var blue = 0
      for (dy in -3..3) for (dx in -3..3) {
        val color = pixels[(y + dy).coerceIn(0, size - 1) * size + (x + dx).coerceIn(0, size - 1)]
        red += color shr 16 and 255
        green += color shr 8 and 255
        blue += color and 255
      }
      output[y * size + x] =
        (255 shl 24) or ((red / 49) shl 16) or ((green / 49) shl 8) or (blue / 49)
    }
    pixels = output
  }
  return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun ArtworkAcrylic(
  artwork: String?,
  playing: Boolean,
  reduced: Boolean,
  visible: Boolean = true,
) {
  val context = LocalContext.current
  var field by remember { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(artwork) {
    if (artwork == null) {
      field = null
      return@LaunchedEffect
    }
    field =
      fields.get(artwork)
        ?: try {
          val image =
            SingletonImageLoader.get(context)
              .execute(
                ImageRequest.Builder(context)
                  .data(artwork)
                  .size(64, 64)
                  .allowHardware(false)
                  .build()
              )
              .image
          image
            ?.let { withContext(Dispatchers.Default) { soften(it.toBitmap()) } }
            ?.also { fields.put(artwork, it) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
  }
  val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
  val animate = visible && !reduced && field != null && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
  val drift =
    if (animate) {
      rememberInfiniteTransition(label = "acrylic-ambient")
        .animateFloat(
          initialValue = 0f,
          targetValue = 1f,
          animationSpec =
            infiniteRepeatable(
              tween(if (playing) 8_000 else 16_000, easing = LinearEasing),
              RepeatMode.Restart,
            ),
          label = "acrylic-drift",
        )
    } else remember { mutableFloatStateOf(.5f) }
  val colors = MaterialTheme.colorScheme
  val dark = colors.background.luminance() < .2f
  Crossfade(
    field,
    Modifier.fillMaxSize()
      .testTag(if (field != null) "acrylic-field-ready" else "acrylic-field-loading"),
    animationSpec = tween(if (reduced) 0 else 550),
    label = "cover-colors",
  ) { bitmap ->
    if (bitmap != null) {
      val shader =
        remember(bitmap) {
          if (Build.VERSION.SDK_INT >= 33) runCatching { AcrylicShader(bitmap) }.getOrNull()
          else null
        }
      if (shader != null) {
        Canvas(Modifier.fillMaxSize().testTag("acrylic-native-field")) {
          if (Build.VERSION.SDK_INT >= 33) {
            shader.draw(size.width, size.height, drift.value)
            drawRect(shader.brush)
          }
        }
      } else {
        Image(
          bitmap.asImageBitmap(),
          null,
          Modifier.fillMaxSize().graphicsLayer {
            val angle = drift.value * 6.283185f
            scaleX = 1.8f
            scaleY = 2.2f
            translationX = sin(angle) * size.width * .25f
            translationY = cos(angle) * size.height * .35f
            rotationZ = sin(angle) * 8f
          },
          contentScale = ContentScale.FillBounds,
        )
      }
      // Large, overlapping pools remain obvious even with subdued or mostly monochrome covers.
      val pools =
        remember(bitmap) {
          listOf(8 to 8, 24 to 8, 8 to 24, 24 to 24).map { (x, y) -> Color(bitmap.getPixel(x, y)) }
        }
      Canvas(Modifier.fillMaxSize()) {
        val angle = drift.value * 6.283185f
        pools.forEachIndexed { index, color ->
          val phase = angle + index * 1.570796f
          val center =
            Offset(size.width * (.5f + .48f * sin(phase)), size.height * (.5f + .75f * cos(phase)))
          drawRect(
            Brush.radialGradient(
              listOf(color.copy(alpha = .72f), color.copy(alpha = 0f)),
              center,
              size.width * .42f,
            )
          )
        }
      }
    }
  }
  Box(
    Modifier.fillMaxSize()
      .background(if (dark) Color.Black.copy(alpha = .64f) else colors.surface.copy(alpha = .72f))
  )
  Box(
    Modifier.fillMaxSize()
      .background(
        Brush.verticalGradient(
          listOf(
            Color.White.copy(alpha = if (dark) .065f else .16f),
            Color.Transparent,
            Color.Black.copy(alpha = .055f),
          )
        )
      )
  )
}

/** API 33+ bends a tiny preblurred cover on Android's render thread; no backdrop capture. */
@androidx.annotation.RequiresApi(33)
private class AcrylicShader(bitmap: Bitmap) {
  private val shader =
    RuntimeShader(
      """
    uniform shader cover;
    uniform float2 resolution;
    uniform float phase;
    half4 main(float2 pixel) {
      float2 uv = pixel / resolution;
      float a = phase * 6.2831853;
      float u = 0.5 + 0.48 * sin(uv.x * 2.5 + sin(uv.y * 2.0 + a) + a);
      float v = 0.5 + 0.48 * cos(uv.y * 2.0 + sin(uv.x * 1.7 - a) - a);
      half4 color = cover.eval(float2(u, v) * 32.0);
      color.rgb = min(color.rgb * 1.6, half3(1.0));
      return color;
    }
  """
    )
  val brush = ShaderBrush(shader)

  init {
    shader.setInputShader(
      "cover",
      BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP),
    )
  }

  fun draw(width: Float, height: Float, phase: Float) {
    shader.setFloatUniform("resolution", width, height)
    shader.setFloatUniform("phase", phase)
  }
}
