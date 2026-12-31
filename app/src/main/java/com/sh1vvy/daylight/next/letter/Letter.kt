// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.letter

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.next.Voice
import com.sh1vvy.daylight.next.artworkAt
import com.sh1vvy.daylight.next.design.AccentFont
import com.sh1vvy.daylight.next.design.DaylightShape
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import com.sh1vvy.daylight.next.design.LocalReducedMotion
import com.sh1vvy.daylight.next.design.pressable
import com.sh1vvy.daylight.next.design.room
import com.sh1vvy.daylight.next.sungLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * A letter, and the playlist that goes with it. Only a build that carries one has it
 * (`keepsakeLetter`, see design/LetterSource.kt); everywhere else nothing here shows.
 *
 * The first time the app opens with it, Home's sentence becomes the letter's opening line, sung in
 * the way the sentence always is; the page then lights up around those words and the rest of the
 * letter goes on singing in below, then the playlist arrives under it with a note beneath each
 * song and starts to play. Afterwards it waits behind a long press on the butterfly in Settings.
 */
data class LetterContent(
  /** Which letter this is: a new one shows again on its own. */
  val key: String,
  /** The first line, sung where Home's sentence would be. */
  val opening: String,
  /** The letter line by line, as written; a line in [stanzaStarts] begins a new stanza. */
  val paragraphs: List<String>,
  val stanzaStarts: Set<Int>,
  val signoff: String?,
  val playlistTitle: String,
  /** A YouTube Music playlist (VL… or PL…) holding the songs, in order; null for a letter alone. */
  val playlistId: String?,
  /** A note under a song, by its video id. */
  val notes: Map<String, String>,
  /** The notes in order too, for a song whose id differs from the one written down. */
  val noteList: List<String>,
  /** The notes by song name too (lowercase), so reordering the playlist keeps each on its song. */
  val noteByTitle: Map<String, String> = emptyMap(),
) {
  companion object {
    fun parse(json: String): LetterContent {
      val o = JSONObject(json)
      val list = o.optJSONObject("playlist")
      val songs = list?.optJSONArray("songs")
      val notes = linkedMapOf<String, String>()
      val byTitle = linkedMapOf<String, String>()
      val noteList = mutableListOf<String>()
      if (songs != null)
        for (i in 0 until songs.length()) {
          val s = songs.getJSONObject(i)
          val note = s.optString("note")
          noteList += note
          s.optString("id").takeIf(String::isNotBlank)?.let { notes[it] = note }
          s.optString("title").takeIf(String::isNotBlank)?.let { byTitle[it.lowercase()] = note }
        }
      // Each entry is a stanza; each of its lines is sung on its own.
      val paragraphs = mutableListOf<String>()
      val stanzaStarts = mutableSetOf<Int>()
      o.getJSONArray("letter").let { a ->
        for (i in 0 until a.length()) {
          val lines = a.getString(i).lines().map(String::trim).filter(String::isNotEmpty)
          if (lines.isEmpty()) continue
          stanzaStarts += paragraphs.size
          paragraphs += lines
        }
      }
      val id = list?.optString("id")?.takeIf(String::isNotBlank)?.let { if (it.startsWith("VL") || !it.startsWith("PL") && !it.startsWith("RD") && !it.startsWith("OLAK")) it else "VL$it" }
      return LetterContent(
        key = o.optString("key", "letter"),
        opening = o.getString("opening"),
        paragraphs = paragraphs,
        stanzaStarts = stanzaStarts,
        signoff = o.optString("signoff").takeIf(String::isNotBlank),
        playlistTitle = list?.optString("title").orEmpty(),
        playlistId = id,
        notes = notes,
        noteList = noteList,
        noteByTitle = byTitle,
      )
    }
  }

  fun noteFor(track: Track, index: Int): String? =
    (notes[track.sourceId] ?: track.title.lowercase().let { t -> noteByTitle.entries.firstOrNull { t.startsWith(it.key) }?.value } ?: noteList.getOrNull(index))?.takeIf(String::isNotBlank)
}

object Letter {
  private const val PREFS = "letter"

  var content by mutableStateOf<LetterContent?>(null)
    private set

  /** The letter is up. */
  var showing by mutableStateOf(false)
    private set

  /** It began on Home, from the sentence (rather than from Settings). */
  var fromHome by mutableStateOf(false)
    private set

  /** Where Home's sentence starts, in the window, once Home has laid out (px). */
  var anchor by mutableStateOf<Float?>(null)

  /** Its playlist was saved to the library already. */
  var saved by mutableStateOf(false)
    private set

  val available: Boolean
    get() = content != null

  /** Home leaves its sentence (and the suggestion under it) to the letter. */
  val takingHome: Boolean
    get() = showing && fromHome

  fun load(context: Context) {
    val letter = com.sh1vvy.daylight.next.design.keepsakeLetter(context) ?: return
    content = letter
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    saved = prefs.getBoolean("saved.${letter.key}", false)
    if (!prefs.getBoolean("seen.${letter.key}", false)) {
      fromHome = true
      showing = true
    }
  }

  /** Opens it again (the butterfly in Settings). */
  fun reopen() {
    if (content == null) return
    fromHome = false
    showing = true
  }

  fun markSaved(context: Context) {
    val key = content?.key ?: return
    saved = true
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("saved.$key", true).apply()
  }

  fun close(context: Context) {
    content?.key?.let { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("seen.$it", true).apply() }
    showing = false
    fromHome = false
    anchor = null
  }
}

/** The opening line's look: exactly Home's sentence, so the hand-off can't be seen. */
private fun openingStyle(roomy: Boolean) =
  if (roomy) Voice.copy(fontSize = 38.sp, lineHeight = 46.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold)
  else Voice.copy(fontSize = 31.sp, lineHeight = 38.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold)

private fun paragraphStyle(roomy: Boolean) =
  if (roomy) Voice.copy(fontSize = 27.sp, lineHeight = 38.sp, letterSpacing = (-.3).sp)
  else Voice.copy(fontSize = 22.sp, lineHeight = 31.sp, letterSpacing = (-.2).sp)

/**
 * The letter over everything, drawn in the window. [tracks] is the playlist as loaded (null while
 * it loads), [playingKey] the song playing now.
 */
@Composable
fun LetterOverlay(
  tracks: List<Track>?,
  playingKey: String?,
  onLoad: (String) -> Unit,
  onPlay: (List<Track>, Int) -> Unit,
  onSave: (String, List<Track>, (Boolean) -> Unit) -> Unit,
) {
  val letter = Letter.content ?: return
  if (!Letter.showing) return
  val context = LocalContext.current
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val density = LocalDensity.current
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val margin = room.margin
  // A tablet sets it larger, held to a reading width as Home holds its sentence.
  val roomy = room.roomy

  LaunchedEffect(letter.playlistId) { letter.playlistId?.let(onLoad) }

  // Where the first line sits: on Home's sentence when it begins there, else a little below the top.
  val statusTop = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
  var top by remember { mutableStateOf<Float?>(null) }
  LaunchedEffect(Unit) {
    top =
      if (Letter.fromHome) withTimeoutOrNull(6_000) { snapshotFlow { Letter.anchor }.first { it != null } } ?: (statusTop + with(density) { 150.dp.toPx() })
      else statusTop + with(density) { 110.dp.toPx() }
  }
  val start = top ?: return

  // 0 = the opening line, 1..n the paragraphs, n+1 the sign-off, then the playlist.
  val pieces = remember(letter) { listOf(letter.opening) + letter.paragraphs + listOfNotNull(letter.signoff) }
  var singing by remember { mutableIntStateOf(0) }
  var skip by remember { mutableIntStateOf(-1) }
  val lettered = singing >= pieces.size
  // The page's light comes up around the words once the first line is sung (at once from Settings).
  val wash = remember { Animatable(if (Letter.fromHome) 0f else 0f) }
  val shown = remember { Animatable(1f) }
  val playlistIn = remember { Animatable(0f) }
  var closing by remember { mutableStateOf(false) }
  LaunchedEffect(singing >= 1 || !Letter.fromHome) {
    if (singing >= 1 || !Letter.fromHome) wash.animateTo(1f, if (reduced) tween(150) else spring(.92f, 240f / 3))
  }
  fun close() {
    if (closing) return
    closing = true
    scope.launch {
      shown.animateTo(0f, tween(if (reduced) 150 else 450))
      Letter.close(context)
    }
  }
  BackHandler { close() }

  // The playlist arrives when the letter is done, and starts to play.
  var started by remember { mutableStateOf(false) }
  LaunchedEffect(lettered, tracks) {
    if (!lettered || letter.playlistId == null) return@LaunchedEffect
    if (playlistIn.value < 1f) {
      delay(500)
      playlistIn.animateTo(1f, if (reduced) tween(150) else spring(1f, 200f))
    }
    if (!started && !tracks.isNullOrEmpty()) {
      started = true
      onPlay(tracks, 0)
    }
  }

  val scroll = rememberScrollState()
  val dragged by scroll.interactionSource.collectIsDraggedAsState()
  var follow by remember { mutableStateOf(true) }
  LaunchedEffect(dragged) { if (dragged) follow = false }
  val tops = remember { mutableStateMapOf<Int, Int>() }

  BoxWithConstraints(
    Modifier.fillMaxSize()
      .graphicsLayer { alpha = shown.value }
      // Nothing underneath answers while the letter is up; a tap while it sings finishes the line.
      .pointerInput(Unit) { detectTapGestures { if (singing < pieces.size) skip = singing } }
  ) {
    val viewport = constraints.maxHeight
    // Keep the line being sung about a third of the way down, unless she has scrolled herself.
    LaunchedEffect(singing, tops[singing], playlistIn.value >= .01f) {
      if (!follow) return@LaunchedEffect
      val y = if (lettered) tops[pieces.size] else tops[singing]
      if (y != null) scroll.animateScrollTo((y - (viewport * .32f).toInt()).coerceAtLeast(0), spring(1f, 120f))
    }
    // The page: the keepsake's own backdrop (its hearts drifting behind the words) where there is one.
    val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = wash.value }) {
      if (keepsake != null) keepsake.Backdrop(Modifier.fillMaxSize()) { wash.value == 0f }
      else Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(c.background, c.surface))))
    }
    // Words scrolling up feather away under the status bar rather than run into it.
    val fadeTop = statusTop + with(density) { 36.dp.toPx() }
    Column(
      Modifier.fillMaxSize()
        .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
          drawContent()
          drawRect(
            Brush.verticalGradient(0f to androidx.compose.ui.graphics.Color.Transparent, statusTop / fadeTop to androidx.compose.ui.graphics.Color.Transparent, 1f to androidx.compose.ui.graphics.Color.Black, startY = 0f, endY = fadeTop),
            size = androidx.compose.ui.geometry.Size(size.width, fadeTop),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
          )
        }
        .verticalScroll(scroll).padding(horizontal = margin)
    ) {
     Column(Modifier.then(if (roomy) Modifier.widthIn(max = com.sh1vvy.daylight.next.design.Held.reading) else Modifier)) {
      Spacer(Modifier.height(with(density) { start.toDp() }))
      pieces.forEachIndexed { i, text ->
        if (i <= singing) {
          val opening = i == 0
          val signoff = letter.signoff != null && i == pieces.lastIndex
          val style =
            when {
              opening -> openingStyle(roomy)
              signoff -> TextStyle(fontFamily = AccentFont, fontSize = if (roomy) 34.sp else 28.sp, lineHeight = if (roomy) 40.sp else 34.sp)
              else -> paragraphStyle(roomy)
            }
          Box(
            Modifier.fillMaxWidth()
              // Lines of a stanza sit close; a new stanza takes a breath.
              .padding(top = when { opening -> 0.dp; signoff -> 34.dp; (i - 1) in letter.stanzaStarts -> 26.dp; else -> 4.dp })
              .onGloballyPositioned { tops[i] = it.positionInParent().y.toInt() }
          ) {
            SungPiece(text, style, c.text, haptic = opening && Letter.fromHome, skipped = skip >= i, wait = if (opening) 320 else 380) {
              if (singing == i) singing = i + 1
            }
          }
        }
      }
      if (lettered && letter.playlistId != null) {
        Column(
          Modifier.padding(top = 56.dp)
            .onGloballyPositioned { tops[pieces.size] = it.positionInParent().y.toInt() }
            .graphicsLayer {
              alpha = playlistIn.value
              translationY = (1f - playlistIn.value) * 48.dp.toPx()
            }
        ) {
          PlaylistHead(letter, tracks, roomy, onSave)
          tracks?.forEachIndexed { i, track ->
            SongWithNote(track, letter.noteFor(track, i), track.key == playingKey, i, playlistIn.value, roomy) { onPlay(tracks, i) }
          }
        }
      }
     }
      Spacer(Modifier.height(with(density) { (viewport * .4f).toDp() }))
    }
    // Leaving: once there's nothing left to sing (or at once from Settings).
    val canLeave = lettered || !Letter.fromHome
    if (canLeave)
      Box(
        Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 10.dp, end = 12.dp).size(48.dp)
          .graphicsLayer { alpha = wash.value }
          .background(c.surface.copy(alpha = .7f), DaylightShape.Sun)
          .pressable(onClickLabel = "Close") { close() },
        contentAlignment = Alignment.Center,
      ) { Icon(Icons.Rounded.Close, null, Modifier.size(22.dp), tint = c.text) }
  }
}

/** One piece of the letter, sung word by word the way Home's sentence is. */
@Composable
private fun SungPiece(text: String, style: TextStyle, ink: androidx.compose.ui.graphics.Color, haptic: Boolean, skipped: Boolean, wait: Long, onDone: () -> Unit) {
  val line = remember(text) { sungLine(text) }
  val wordTap = com.sh1vvy.daylight.next.design.rememberStrongTap()
  var clock by remember(text) { mutableLongStateOf(-wait) }
  val appear = remember { Animatable(0f) }
  LaunchedEffect(text) {
    launch { appear.animateTo(1f, tween(500)) }
    val began = android.os.SystemClock.elapsedRealtime() + wait
    var tapped = 0
    var done = false
    while (!done) {
      withFrameMillis {
        clock = android.os.SystemClock.elapsedRealtime() - began
        if (haptic) {
          val begun = line.words.count { it.startMs <= clock }
          if (begun > tapped) {
            tapped = begun
            wordTap()
          }
        }
        if (clock >= line.endMs + 450) done = true
      }
    }
    onDone()
  }
  LaunchedEffect(skipped) {
    if (skipped && clock < line.endMs) {
      // Finished at once: every word lit, the held glow kept short.
      val began = android.os.SystemClock.elapsedRealtime() - line.endMs
      while (clock < line.endMs + 450) withFrameMillis { clock = maxOf(clock, android.os.SystemClock.elapsedRealtime() - began) }
    }
  }
  Box(Modifier.graphicsLayer { alpha = appear.value }) {
    com.sh1vvy.daylight.next.lyrics.LyricText(line, style, ink, fill = true, position = { clock })
  }
}

@Composable
private fun PlaylistHead(letter: LetterContent, tracks: List<Track>?, roomy: Boolean, onSave: (String, List<Track>, (Boolean) -> Unit) -> Unit) {
  val c = LocalDaylightColors.current
  val context = LocalContext.current
  var saving by remember { mutableStateOf(false) }
  Row(verticalAlignment = Alignment.Bottom) {
    // A 2×2 of the first covers, as a playlist of yours shows.
    val covers = tracks.orEmpty().mapNotNull { it.artwork }.distinct().take(4)
    val side = if (roomy) 168.dp else 128.dp
    Box(Modifier.size(side).clip(RoundedCornerShape(if (roomy) 22.dp else 18.dp)).background(c.surface)) {
      if (covers.size >= 4)
        Column {
          for (r in 0..1) Row { for (k in 0..1) AsyncImage(artworkAt(covers[r * 2 + k], 256), null, Modifier.size(side / 2), contentScale = ContentScale.Crop) }
        }
      else covers.firstOrNull()?.let { AsyncImage(artworkAt(it, 384), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.padding(start = 16.dp).weight(1f)) {
      Text("PLAYLIST", style = Voice.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp), color = c.muted)
      Text(letter.playlistTitle, Modifier.padding(top = 4.dp), style = TextStyle(fontFamily = AccentFont, fontSize = if (roomy) 38.sp else 30.sp, lineHeight = if (roomy) 42.sp else 34.sp), color = c.text)
      tracks?.let { Text("${it.size} songs", Modifier.padding(top = 4.dp), style = Voice.copy(fontSize = 14.sp), color = c.muted) }
    }
  }
  if (!tracks.isNullOrEmpty()) {
    val label = when {
      Letter.saved -> "In your Library"
      saving -> "Adding…"
      else -> "Add to Library"
    }
    Box(
      Modifier.padding(top = 20.dp).heightIn(min = 48.dp)
        .background(if (Letter.saved) c.surface else c.accent, DaylightShape.Capsule)
        .pressable(enabled = !Letter.saved && !saving, onClickLabel = "Add to Library") {
          saving = true
          onSave(letter.playlistTitle, tracks) { ok ->
            saving = false
            if (ok) Letter.markSaved(context)
          }
        }
        .padding(horizontal = 22.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = if (Letter.saved) c.text else c.onAccent)
    }
  }
  Spacer(Modifier.height(18.dp))
}

/** A song, and what you wrote about it underneath. */
@Composable
private fun SongWithNote(track: Track, note: String?, playing: Boolean, index: Int, arrived: Float, roomy: Boolean, onPlay: () -> Unit) {
  val c = LocalDaylightColors.current
  // Rows follow the head in, 24 ms apart for the first six.
  val lag = (minOf(index, 6) * .06f)
  val t = ((arrived - lag) / (1f - lag)).coerceIn(0f, 1f)
  Column(
    Modifier.fillMaxWidth()
      .graphicsLayer {
        alpha = t
        translationY = (1f - t) * 20.dp.toPx()
      }
      .pressable(onClickLabel = "Play ${track.title}", onClick = onPlay)
      .padding(vertical = 12.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      val cover = if (roomy) 64.dp else 54.dp
      AsyncImage(artworkAt(track.artwork, 192), null, Modifier.size(cover).clip(RoundedCornerShape(12.dp)).background(c.surface), contentScale = ContentScale.Crop)
      Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.Center) {
        Text(track.title, style = Voice.copy(fontSize = if (roomy) 20.sp else 17.sp, fontWeight = FontWeight.SemiBold), color = if (playing) c.accent else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(track.artist, style = Voice.copy(fontSize = if (roomy) 16.sp else 14.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    note?.let {
      Text(it, Modifier.padding(start = if (roomy) 78.dp else 68.dp, top = 8.dp, end = 4.dp), style = Voice.copy(fontSize = if (roomy) 19.sp else 16.sp, lineHeight = if (roomy) 28.sp else 23.sp), color = c.text.copy(alpha = .86f))
    }
  }
}
