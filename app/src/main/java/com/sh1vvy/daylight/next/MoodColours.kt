// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.ui.graphics.Color

/** A mood or genre's own colour, as a hue and how strongly it's worn. */
internal data class MoodTint(val hue: Float, val saturation: Float) {
  fun tone(dark: Boolean) = if (dark) Color.hsl(hue, saturation * .93f, .27f) else Color.hsl(hue, saturation, .80f)

  fun deep(dark: Boolean) = if (dark) Color.hsl(hue, saturation, .17f) else Color.hsl(hue, saturation * .9f, .70f)

  /** The brighter light a mood's play button wears. */
  val glow
    get() = Color.hsl(hue, (saturation * 1.2f).coerceAtMost(1f), .62f)
}

/**
 * Colours chosen for what each mood and genre feels like (Sleep is night navy, Romance is Dawn
 * pink, Energize is the Sun), matched by a word in YouTube Music's name for it. The first match
 * wins, so the more specific words come first. Names not here keep a steady colour of their own.
 */
private val moodTints =
  listOf(
    "sleep" to MoodTint(230f, .40f),
    "chill" to MoodTint(205f, .38f),
    "relax" to MoodTint(205f, .38f),
    "focus" to MoodTint(175f, .30f),
    "study" to MoodTint(175f, .30f),
    "energ" to MoodTint(32f, .85f),
    "workout" to MoodTint(12f, .75f),
    "party" to MoodTint(315f, .60f),
    "romance" to MoodTint(345f, .55f),
    "love" to MoodTint(345f, .55f),
    "sad" to MoodTint(220f, .22f),
    "heartbreak" to MoodTint(220f, .22f),
    "feel good" to MoodTint(48f, .75f),
    "happy" to MoodTint(48f, .75f),
    "commute" to MoodTint(190f, .45f),
    "gaming" to MoodTint(265f, .55f),
    "hip-hop" to MoodTint(25f, .38f),
    "hip hop" to MoodTint(25f, .38f),
    "rap" to MoodTint(25f, .38f),
    "classical" to MoodTint(40f, .25f),
    "ghazal" to MoodTint(165f, .35f),
    "sufi" to MoodTint(165f, .35f),
    "devotional" to MoodTint(45f, .60f),
    "christian" to MoodTint(50f, .30f),
    "bollywood" to MoodTint(340f, .60f),
    "punjabi" to MoodTint(40f, .80f),
    "indie" to MoodTint(150f, .30f),
    "k-pop" to MoodTint(320f, .50f),
    "j-pop" to MoodTint(320f, .50f),
    "pop" to MoodTint(290f, .55f),
    "r&b" to MoodTint(275f, .40f),
    "soul" to MoodTint(275f, .40f),
    "dance" to MoodTint(255f, .65f),
    "electronic" to MoodTint(255f, .65f),
    "metal" to MoodTint(0f, .06f),
    "rock" to MoodTint(0f, .55f),
    "jazz" to MoodTint(200f, .55f),
    "blues" to MoodTint(215f, .50f),
    "folk" to MoodTint(90f, .30f),
    "acoustic" to MoodTint(90f, .30f),
    "country" to MoodTint(28f, .50f),
    "latin" to MoodTint(8f, .70f),
    "reggae" to MoodTint(120f, .50f),
    "african" to MoodTint(18f, .60f),
    "soundtrack" to MoodTint(230f, .30f),
    "family" to MoodTint(55f, .70f),
    "kids" to MoodTint(55f, .70f),
    "decades" to MoodTint(280f, .45f),
    "0s" to MoodTint(280f, .45f),
  )

internal fun moodTint(title: String): MoodTint {
  val name = title.lowercase()
  return moodTints.firstOrNull { (word, _) -> name.contains(word) }?.second
    ?: MoodTint(((name.hashCode() and 0x7fffffff) % 360).toFloat(), .45f)
}
