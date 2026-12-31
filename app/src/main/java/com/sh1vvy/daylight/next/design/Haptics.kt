// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * A crisp, definite tap: a real "click" from the vibration motor where the phone supports haptic
 * primitives (most recent phones, the S22 included), firmer than the system's light ticks, at
 * [strength] (0–1); a standard haptic otherwise.
 */
@Composable
fun rememberFirmTap(strength: Float = .75f): () -> Unit {
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  return remember(context, strength) {
    val vibrator =
      if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
      else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    val click = VibrationEffect.Composition.PRIMITIVE_CLICK
    if (Build.VERSION.SDK_INT >= 30 && vibrator?.areAllPrimitivesSupported(click) == true) {
      // A click with a short heavy tick under it: felt clearly, still crisp.
      val tick = VibrationEffect.Composition.PRIMITIVE_TICK
      val both = vibrator.areAllPrimitivesSupported(click, tick);
      { runCatching { vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(click, strength).apply { if (both && strength >= .99f) addPrimitive(tick, 1f, 12) }.compose()) } }
    } else {
      { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
  }
}

/**
 * A soft, crisp tick for word-by-word singing on Home: uses the hardware tick primitive at light
 * strength with a minimum spacing between ticks so rapid words feel smooth and intentional rather
 * than buzzing the motor.
 */
@Composable
fun rememberStrongTap(): () -> Unit {
  val context = LocalContext.current
  val haptics = LocalHapticFeedback.current
  return remember(context, haptics) {
    val vibrator =
      if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
      else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    val tick = VibrationEffect.Composition.PRIMITIVE_TICK
    var lastAt = 0L
    val pulse: () -> Unit =
      when {
        Build.VERSION.SDK_INT >= 30 && vibrator?.areAllPrimitivesSupported(tick) == true -> {
          { runCatching { vibrator.vibrate(VibrationEffect.startComposition().addPrimitive(tick, 0.32f).compose()) } }
        }
        Build.VERSION.SDK_INT >= 29 && vibrator != null -> {
          { runCatching { vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)) } }
        }
        else -> {
          { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
      }
    ({
      val now = android.os.SystemClock.elapsedRealtime()
      if (now - lastAt >= 135L) {
        lastAt = now
        pulse()
      }
    })
  }
}
