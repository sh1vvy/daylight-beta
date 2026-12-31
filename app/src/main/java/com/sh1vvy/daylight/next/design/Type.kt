// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.design

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.sh1vvy.daylight.next.R

/** Instrument Sans at a given width axis (75 = condensed, 100 = normal), weights 400–700. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun instrumentSans(width: Float) =
  FontFamily(
    listOf(400, 500, 600, 700).map { weight ->
      Font(
        R.font.instrument_sans,
        FontWeight(weight),
        variationSettings =
          FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
      )
    }
  )

/**
 * All UI text: Figtree, a soft, open grotesque (SIL OFL), chosen to sit close to the gentle
 * system type of the reference while staying Daylight's own. Variable, weights 300–700 used.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val OwnAppFont =
  FontFamily(
    listOf(300, 400, 500, 600, 700).map { weight ->
      Font(R.font.figtree, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    }
  )

/** The "daylight" wordmark as the site sets it: Figtree at weight 480, tracked tight (−0.05em). */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
internal val WordmarkFont =
  FontFamily(Font(R.font.figtree, FontWeight(480), variationSettings = FontVariation.Settings(FontVariation.weight(480))))

/** Condensed display text: screen titles, artist names. */
private val OwnDisplayFont = instrumentSans(75f)

/** The big centred search query. */
private val OwnSearchDisplayFont = instrumentSans(80f)

/**
 * Home's accent voice: mix titles, the Forgotten favourites card, chart ranks. Bricolage
 * Grotesque, bold, slightly condensed and at its display optical size, where its ink traps show.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val OwnAccentFont =
  FontFamily(
    Font(
      R.font.bricolage_grotesque,
      FontWeight.Bold,
      variationSettings =
        FontVariation.Settings(FontVariation.weight(700), FontVariation.width(80f), FontVariation.Setting("opsz", 72f)),
    )
  )

/**
 * Replay's numbers and headings: Bricolage Grotesque (the accent voice) at full width and its
 * text optics, semibold: round, warm and soft. The line box is trimmed to the letters so big
 * numbers sit close to their captions.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
internal fun ReplayStyle(size: androidx.compose.ui.unit.TextUnit, weight: Int = 600) =
  TextStyle(
    fontFamily =
      FontFamily(
        Font(
          R.font.bricolage_grotesque,
          FontWeight(weight),
          variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(100f), FontVariation.Setting("opsz", 36f)),
        )
      ),
    fontWeight = FontWeight(weight),
    fontSize = size,
    lineHeight = size * 1.08f,
    letterSpacing = size * -0.025f,
    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle =
      androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
        androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
      ),
  )

/**
 * daylight.fm's page voice: Google Sans Flex (SIL OFL),
 * cut per role on its axes. Display: heavy, wide, fully rounded, at its largest optical size, for
 * the big numbers and the song on now. Title: semibold, half-rounded. Text: book weight at text
 * optics. Label: wide and square for tracked capitals. Nowhere else in the app.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun googleSansFlex(weight: Int, width: Float, round: Float, opsz: Float) =
  FontFamily(
    Font(
      R.font.google_sans_flex,
      FontWeight(weight),
      variationSettings =
        FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width), FontVariation.Setting("ROND", round), FontVariation.Setting("opsz", opsz)),
    )
  )

internal val FmDisplayFont = googleSansFlex(680, 108f, 100f, 144f)
internal val FmTitleFont = googleSansFlex(600, 100f, 55f, 32f)
internal val FmTextFont = googleSansFlex(430, 100f, 25f, 16f)
internal val FmLabelFont = googleSansFlex(620, 118f, 0f, 12f)

/** Editorial moments only (greeting, mix names, section accents, list numbers). Never controls. */
internal val EditorialFont =
  FontFamily(Font(R.font.instrument_serif_italic, FontWeight.Normal, FontStyle.Italic))

/** Roles Material's scale doesn't cover. */
object DaylightText {
  val greeting get() =
    TextStyle(
      fontFamily = EditorialFont,
      fontStyle = FontStyle.Italic,
      fontSize = 34.sp,
      lineHeight = 38.sp,
      letterSpacing = (-.3).sp,
    )
  val sectionAccent get() =
    TextStyle(
      fontFamily = EditorialFont,
      fontStyle = FontStyle.Italic,
      fontSize = 24.sp,
      lineHeight = 28.sp,
    )
  val listNumber get() =
    TextStyle(
      fontFamily = EditorialFont,
      fontStyle = FontStyle.Italic,
      fontSize = 20.sp,
      lineHeight = 24.sp,
    )
  /** Artist names: Bold at 75% width, big and tight. */
  val artistName get() =
    TextStyle(
      fontFamily = DisplayFont,
      fontWeight = FontWeight.Bold,
      fontSize = 64.sp,
      lineHeight = 56.sp,
      letterSpacing = (-1.6).sp,
    )
  // Search's question: big, centred, Figtree Medium.
  val searchQuery get() =
    TextStyle(
      fontFamily = AppFont,
      fontWeight = FontWeight.Medium,
      fontSize = 46.sp,
      lineHeight = 52.sp,
      letterSpacing = (-1.2).sp,
    )
  val playerTitle get() =
    TextStyle(
      fontFamily = AppFont,
      fontWeight = FontWeight.SemiBold,
      fontSize = 21.sp,
      lineHeight = 26.sp,
      letterSpacing = (-.4).sp,
    )
}

private fun display(size: Int, line: Int, tracking: Float = 0f) =
  TextStyle(
    fontFamily = DisplayFont,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = tracking.sp,
  )

private fun ui(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
  TextStyle(fontFamily = AppFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

internal val DaylightTypography get() =
  Typography(
    displayLarge = display(40, 44, -.6f),
    displayMedium = display(34, 38, -.5f),
    displaySmall = display(30, 34, -.4f),
    headlineLarge = display(28, 32, -.3f),
    headlineMedium = display(24, 28, -.2f),
    headlineSmall = display(22, 26, -.2f),
    titleLarge = ui(20, 26, FontWeight.SemiBold),
    titleMedium = ui(17, 23, FontWeight.Medium),
    titleSmall = ui(14, 20, FontWeight.Medium),
    bodyLarge = ui(15, 22),
    bodyMedium = ui(14, 20),
    bodySmall = ui(12, 17),
    labelLarge = ui(14, 20, FontWeight.Medium),
    labelMedium = ui(12, 16, FontWeight.Medium),
    labelSmall = ui(11, 16, FontWeight.Medium),
  )

/**
 * The app's type families as set: their own, or a keepsake's lettering while one with its own is
 * the theme (see [KeepsakeTheme.font]). Read where text is composed, so a change re-sets the text.
 */
internal val AppFont: FontFamily
  get() = keepsakeLettering.value ?: OwnAppFont

internal val DisplayFont: FontFamily
  get() = keepsakeLettering.value ?: OwnDisplayFont

internal val SearchDisplayFont: FontFamily
  get() = keepsakeLettering.value ?: OwnSearchDisplayFont

internal val AccentFont: FontFamily
  get() = keepsakeLettering.value ?: OwnAccentFont

/** The families themselves, for the credits that name them. */
internal val FigtreeFont: FontFamily get() = OwnAppFont
internal val BricolageFont: FontFamily get() = OwnAccentFont
internal val InstrumentFont: FontFamily get() = OwnDisplayFont
