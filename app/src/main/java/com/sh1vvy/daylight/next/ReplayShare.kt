// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.Replay
import com.sh1vvy.daylight.next.design.*
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Words get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)

/**
 * Sharing a Replay: the card rises over a dimmed page, and Share sends it as an image (a phone
 * story's shape, 9:16). The card is drawn once, still and complete, in the same light as the page.
 */
@Composable
internal fun ReplayShare(
  visible: Boolean,
  r: Replay,
  portrait: String?,
  topGenre: String?,
  palette: ArtworkPalette,
  ground: Color,
  period: String,
  onClose: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val layer = rememberGraphicsLayer()
  var busy by remember { mutableStateOf(false) }
  // Its own layer above everything, the dock and mini player included; kept until it has gone.
  val shown = remember { androidx.compose.animation.core.MutableTransitionState(false) }
  shown.targetState = visible
  if (!shown.currentState && !shown.targetState && shown.isIdle) return
  val colours = LocalDaylightColors.current
  androidx.compose.ui.window.Dialog(
    onClose,
    androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
  (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setDimAmount(0f)
  CompositionLocalProvider(LocalDaylightColors provides colours) {
  Box(Modifier.fillMaxSize()) {
  AnimatedVisibility(shown, enter = fadeIn(tween(220)), exit = fadeOut(tween(180))) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .62f)).pressable(onClickLabel = "Close", onClick = onClose))
  }
  AnimatedVisibility(
    shown,
    Modifier.fillMaxSize(),
    enter = fadeIn(tween(260)) + scaleIn(spring(.82f, 260f), initialScale = .9f) + slideInVertically(spring(.86f, 260f)) { it / 10 },
    exit = fadeOut(tween(160)) + scaleOut(tween(200), targetScale = .94f),
  ) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
      Box(
        Modifier.graphicsLayer {
            scaleX = .84f
            scaleY = .84f
          }
          .requiredSize(CardWidth, CardHeight)
          .clip(RoundedCornerShape(28.dp))
          .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
          }
      ) {
        ShareCard(r, portrait, topGenre, palette, ground, period)
      }
      Row(Modifier.offset(y = (-CardHeight.value * .08f).dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).pressable(onClickLabel = "Close", onClick = onClose).background(Color.White.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
          Icon(Icons.Rounded.Close, "Close", tint = Color.White)
        }
        Row(
          Modifier.height(54.dp)
            .pressable(enabled = !busy, onClickLabel = "Share image") {
              busy = true
              scope.launch {
                runCatching { shareImage(context, layer.toImageBitmap().asAndroidBitmap()) }.onFailure { android.util.Log.w("ReplayShare", "Share failed", it) }
                busy = false
              }
            }
            .background(Color.White, DaylightShape.Capsule)
            .padding(start = 22.dp, end = 26.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Rounded.IosShare, null, Modifier.size(20.dp), tint = Color(0xFF17120F))
          Text("Share", Modifier.padding(start = 8.dp), style = Words.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), color = Color(0xFF17120F))
        }
      }
    }
  }
  }
  }
  }
}

private val CardWidth = 360.dp
private val CardHeight = 640.dp

private suspend fun shareImage(context: android.content.Context, bitmap: android.graphics.Bitmap) {
  val file =
    withContext(Dispatchers.IO) {
      val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
      java.io.File(dir, "daylight-replay.png").also { f -> f.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
    }
  val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.share", file)
  val send =
    Intent(Intent.ACTION_SEND).apply {
      type = "image/png"
      putExtra(Intent.EXTRA_STREAM, uri)
      clipData = android.content.ClipData.newRawUri(null, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * The card: Replay and the period, the minutes, your top artist in their Sun, five songs, the
 * ridgeline of your listening with its favourite hour, and the counts, on the page's light, signed
 * with the Replay ring and "Daylight". Everything on it is from the log; what isn't known is left off.
 */
@Composable
private fun ShareCard(r: Replay, portrait: String?, topGenre: String?, palette: ArtworkPalette, ground: Color, period: String) {
  val still = remember { mutableFloatStateOf(14f) }
  val ink = palette.ink
  val muted = palette.muted
  val accent = palette.glow
  val peak = r.clock.indices.maxBy { r.clock[it] }
  CompositionLocalProvider(LocalReducedMotion provides true, LocalDaylightColors provides DaylightColors.Night.copy(background = ground, text = ink, muted = muted, accent = accent)) {
    Box(Modifier.fillMaxSize()) {
      CozyLight(palette, ground, still)
      Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 26.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          ReplayRing(Modifier.size(26.dp), ink, animate = false)
          Text("Daylight", Modifier.padding(start = 8.dp).weight(1f), style = Words.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = ink)
          Text(period, style = Words.copy(fontSize = 13.sp), color = muted)
        }
        Text("Replay", Modifier.padding(top = 18.dp), style = ReplayStyle(36.sp), color = ink)
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
          Text(String.format(Locale.getDefault(), "%,d", r.minutes), style = ReplayStyle(68.sp), color = ink, maxLines = 1)
          Text("minutes", Modifier.padding(start = 8.dp, bottom = 14.dp), style = Words.copy(fontSize = 15.sp), color = ink)
        }
        r.artists.firstOrNull()?.let { a ->
          Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp).glow(accent, alpha = .35f, spread = .7f)) {
              AsyncImage(artworkAt(portrait, 384), a.name, Modifier.fillMaxSize().clip(DaylightShape.Sun).background(lerp(ground, ink, .08f)), contentScale = ContentScale.Crop)
            }
            Column(Modifier.padding(start = 16.dp)) {
              Text("Top artist", style = Words.copy(fontSize = 12.sp), color = muted)
              Text(a.name, style = ReplayStyle(24.sp), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
              Text("${a.plays} plays", style = Words.copy(fontSize = 13.sp), color = muted)
            }
          }
        }
        Column(Modifier.padding(top = 18.dp)) {
          r.songs.take(4).forEachIndexed { i, s ->
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
              Text("${i + 1}", Modifier.width(18.dp), style = ReplayStyle(14.sp), color = muted)
              AsyncImage(artworkAt(s.track.artwork, 128), null, Modifier.size(30.dp).clip(DaylightShape.pane(30.dp)).background(lerp(ground, ink, .08f)), contentScale = ContentScale.Crop)
              Text(stageTitle(s.track.title), Modifier.padding(start = 10.dp).weight(1f), style = Words.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text("${s.plays}", style = Words.copy(fontSize = 12.sp), color = muted)
            }
          }
        }
        Spacer(Modifier.weight(1f, fill = false).height(12.dp))
        if (r.clock[peak] > 0)
          Row(verticalAlignment = Alignment.CenterVertically) {
            HourSky(peak, ready = true, name = "share-sky", modifier = Modifier.size(84.dp), animate = false)
            Column(Modifier.padding(start = 14.dp)) {
              Text("Favourite time to listen", style = Words.copy(fontSize = 12.sp), color = muted)
              Text(hourName(peak), style = ReplayStyle(24.sp), color = ink)
            }
          }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
          CardFigure("${r.plays}", "plays", Modifier.weight(1f))
          CardFigure("${r.distinctSongs}", "songs", Modifier.weight(1f))
          CardFigure("${r.distinctArtists}", "artists", Modifier.weight(1f))
          if (topGenre != null) CardFigure(topGenre, "top genre", Modifier.weight(1.4f))
        }
      }
    }
  }
}

@Composable
private fun CardFigure(value: String, label: String, modifier: Modifier) {
  val c = LocalDaylightColors.current
  Column(modifier) {
    Text(value, style = ReplayStyle(20.sp), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(label, style = Words.copy(fontSize = 11.sp), color = c.muted)
  }
}
