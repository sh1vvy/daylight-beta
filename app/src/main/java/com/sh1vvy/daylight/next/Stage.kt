// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.repeatOnLifecycle
import com.sh1vvy.daylight.next.design.morphOrClip
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FilterDrama
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.Umbrella
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.DayPart
import com.sh1vvy.daylight.core.HomeSection
import com.sh1vvy.daylight.core.Listen
import com.sh1vvy.daylight.core.Track
import com.sh1vvy.daylight.core.onRepeat
import com.sh1vvy.daylight.core.songsFor
import com.sh1vvy.daylight.next.data.Conditions
import com.sh1vvy.daylight.next.data.ExperienceState
import com.sh1vvy.daylight.next.data.Weather
import com.sh1vvy.daylight.next.design.*
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.absoluteValue
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a suggestion plays. */
internal sealed interface StageAction {
  data class Songs(val tracks: List<Track>) : StageAction

  data object Mix : StageAction

  data class Collection(val card: CatalogCard) : StageAction

  data class Artist(val card: CatalogCard) : StageAction

  data class Radio(val track: Track) : StageAction

  /** A Daylight FM station, by id. */
  data class Station(val id: String) : StageAction
}

/**
 * One thing Home offers for this hour. [reason] says why it's here in plain words, [detail] who's
 * in it; [covers] are a few of its records. [open] is what tapping the title opens, if anything.
 */
internal data class StageCard(
  val id: String,
  val reason: String,
  val title: String,
  val detail: String,
  val covers: List<String>,
  val action: StageAction,
  val open: CatalogCard? = null,
  val artist: Boolean = false,
)

internal data class StageInputs(
  val part: DayPart,
  val hourSongs: List<Track> = emptyList(),
  val mix: List<Track> = emptyList(),
  val mixes: List<CatalogCard> = emptyList(),
  val releases: List<CatalogCard> = emptyList(),
  val because: List<DaylightModel.BecauseYouPlay> = emptyList(),
  val forgotten: HomeSection? = null,
  val repeat: Pair<Track, Int>? = null,
  val quick: List<Track> = emptyList(),
  val chart: HomeSection? = null,
  val seed: Long = 0,
  /** The artist Home's sentence names; when set, they lead the suggestions. */
  val artist: String? = null,
)

private val leadSplit = Regex("""\s*(?:,|&| x | feat\.? | ft\.? )\s*""")
private val yearPattern = Regex("(19|20)\\d\\d")
private val titleNote = Regex("""\s*[(\[](?:from|feat\.?|ft\.?|with|featuring)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
private val spaces = Regex("\\s+")

internal fun leadArtist(artist: String) = artist.split(leadSplit).first().trim()

internal fun leadArtists(tracks: List<Track>, count: Int = 3) = tracks.map { leadArtist(it.artist) }.filter(String::isNotBlank).distinct().take(count)

internal fun covers(tracks: List<Track>) = tracks.mapNotNull { it.artwork }.distinct().take(3)

/** "Olivia Dean, Ravyn Lenae and more" */
internal fun whoIsIn(tracks: List<Track>): String {
  val names = leadArtists(tracks, 2)
  val more = tracks.map { leadArtist(it.artist) }.distinct().size > names.size
  return names.joinToString(", ") + if (more) " and more" else ""
}

/**
 * Home's suggestions, in the order this part of the day calls for. Mornings lead with what came
 * out overnight; evenings and late nights with what you yourself play at that hour; afternoons with
 * your rotation. Only real things: a suggestion whose data isn't there is skipped, and someone with
 * no history yet gets real songs and the chart rather than invented picks.
 */
internal fun stageCards(input: StageInputs): List<StageCard> {
  val random = Random(input.seed)
  val byKey = linkedMapOf<String, StageCard>()

  if (input.hourSongs.size >= 6) {
    val (title, reason) =
      when (input.part) {
        DayPart.MORNING -> "Your mornings" to "What you reach for before noon"
        DayPart.AFTERNOON -> "Your afternoons" to "What gets you through the afternoon"
        DayPart.EVENING -> "Your evenings" to "What you put on once the day is done"
        DayPart.LATE -> "Your late nights" to "What you play when it's quiet"
      }
    val songs = input.hourSongs.shuffled(random)
    byKey["hour"] = StageCard("hour", reason, title, whoIsIn(songs), covers(songs), StageAction.Songs(songs))
  }
  // Daylight FM's host station: built from the same hour's songs, so it only shows when they're there.
  if (input.hourSongs.size >= 6)
    com.sh1vvy.daylight.core.DaylightFm.stations.firstOrNull { it.voiced }?.let { station ->
      val songs = input.hourSongs.shuffled(random)
      val part = if (input.part == DayPart.LATE) "late-night" else input.part.name.lowercase()
      byKey["station"] = StageCard("station:${station.id}", "Your $part songs, with a host", station.name, whoIsIn(songs), covers(songs), StageAction.Station(station.id))
    }
  if (input.mix.isNotEmpty())
    byKey["mymix"] = StageCard("mymix", "Your rotation, with a few new ones", "My Mix", whoIsIn(input.mix), covers(input.mix), StageAction.Mix)
  input.mixes.shuffled(random).take(2).forEachIndexed { i, card ->
    val action = card.track?.let { StageAction.Radio(it) } ?: StageAction.Collection(card)
    byKey["mix$i"] = StageCard("mix:${card.id}", "Made for you", card.title, collectionByline(card.subtitle), listOfNotNull(card.artwork), action, card.takeIf { it.track == null })
  }
  input.releases.take(2).forEachIndexed { i, card ->
    val byline = collectionByline(card.subtitle)
    val kinds = setOf("album", "single", "ep", "song", "video")
    val who = byline.split(" · ").firstOrNull { it.isNotBlank() && it.lowercase() !in kinds && !it.matches(yearPattern) }
    val kind =
      when {
        card.subtitle.startsWith("Album", true) -> "album"
        card.subtitle.startsWith("Single", true) -> "single"
        card.subtitle.startsWith("EP", true) -> "EP"
        else -> "release"
      }
    // A single song plays with its radio; an album or EP plays as itself and opens its page.
    val song = card.track
    val action = if (song != null) StageAction.Radio(song) else StageAction.Collection(card)
    val kindWord = if (song != null) "song" else kind
    byKey["release$i"] = StageCard("release:${card.id}", if (who != null) "A new $kindWord from $who" else "Just released", stageTitle(card.title), byline, listOfNotNull(card.artwork), action, card.takeIf { song == null })
  }
  input.because.take(2).forEachIndexed { i, row ->
    row.related.randomOrNull(random)?.let { artist ->
      byKey["because$i"] = StageCard("artist:${artist.id}", "If you like ${row.artist.title}", artist.title, "An artist to try", listOfNotNull(artist.artwork), StageAction.Artist(artist), artist, artist = true)
    }
  }
  input.forgotten?.let { section ->
    val songs = section.cards.mapNotNull { it.track }
    if (songs.size >= 3)
      byKey["forgotten"] = StageCard("forgotten", "Songs you haven't played in a while", "Forgotten favourites", whoIsIn(songs), covers(songs), StageAction.Songs(songs))
  }
  input.repeat?.let { (track, plays) ->
    byKey["repeat"] = StageCard("repeat:${track.key}", "On repeat · $plays plays this week", stageTitle(track.title), track.artist, listOfNotNull(track.artwork), StageAction.Radio(track))
  }

  val order =
    when (input.part) {
      DayPart.MORNING -> listOf("release0", "hour", "station", "repeat", "mymix", "mix0", "because0", "forgotten", "mix1")
      DayPart.AFTERNOON -> listOf("mymix", "station", "hour", "release0", "because0", "mix0", "repeat", "forgotten", "because1")
      DayPart.EVENING -> listOf("hour", "station", "mymix", "because0", "forgotten", "release0", "mix0", "repeat", "because1")
      DayPart.LATE -> listOf("hour", "station", "forgotten", "mymix", "repeat", "mix0", "because0", "release0")
    }
  val cards = order.mapNotNull(byKey::get).toMutableList()
  // The sentence names an artist ("You usually start the day with Ed Sheeran"): they come first,
  // as your own songs by them, in the order you play them most.
  input.artist?.let { name ->
    val theirs = input.hourSongs.filter { leadArtist(it.artist) == name }
    if (theirs.isNotEmpty()) {
      val reason =
        when (input.part) {
          DayPart.MORNING -> "How your mornings usually start"
          DayPart.AFTERNOON -> "Your afternoon regular"
          DayPart.EVENING -> "Your evening regular"
          DayPart.LATE -> "Your late-night regular"
        }
      val titles = theirs.map { stageTitle(it.title) }.distinct()
      val detail = titles.take(2).joinToString(", ") + if (titles.size > 2) " and more" else ""
      cards.add(0, StageCard("habit:$name", reason, name, detail, covers(theirs), StageAction.Songs(theirs)))
    }
  }
  if (cards.size < 3) {
    input.chart?.let { chart ->
      val songs = chart.cards.mapNotNull { it.track }
      if (songs.size >= 3) cards += StageCard("chart", "What everyone's playing", chart.title, whoIsIn(songs), covers(songs), StageAction.Songs(songs))
    }
    input.quick.filter { q -> cards.none { it.id == "song:${q.key}" } }.take(4 - cards.size.coerceAtMost(4)).forEach { track ->
      cards += StageCard("song:${track.key}", "Something to start with", stageTitle(track.title), track.artist, listOfNotNull(track.artwork), StageAction.Radio(track))
    }
  }
  return cards.distinctBy { it.id }.take(6)
}

/** A title as Home shows it: "(From …)", "(feat. …)" and the like dropped, since the line below says who. */
internal fun stageTitle(title: String): String =
  title.replace(titleNote, "").trim().ifEmpty { title }

/** The artist you play most at this hour (from at least two plays), or null: the one Home's sentence names. */
internal fun habitArtist(hourSongs: List<Track>): String? =
  hourSongs.groupingBy { leadArtist(it.artist) }.eachCount().filterKeys(String::isNotBlank).maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.key

/** "Good evening, sh1vvy": said quietly above the sentence. */
internal fun homeGreeting(now: LocalDateTime, name: String?): String {
  val first = name?.trim()?.split(spaces)?.firstOrNull()?.takeIf(String::isNotBlank)
  // The same parts of the day as everything else on Home, so greeting and sentence agree.
  val hello =
    when (DayPart.of(now.hour)) {
      DayPart.MORNING -> "Good morning"
      DayPart.AFTERNOON -> "Good afternoon"
      DayPart.EVENING -> "Good evening"
      DayPart.LATE -> "Hello"
    }
  return if (first != null) "$hello, $first" else hello
}

private fun partWord(part: DayPart) =
  when (part) {
    DayPart.MORNING -> "morning"
    DayPart.AFTERNOON -> "afternoon"
    DayPart.EVENING -> "evening"
    DayPart.LATE -> "night"
  }

/**
 * Home's sentence: the moment, then what you tend to play in it. "Clear skies this morning, 24°.
 * You usually start the day with Olivia Dean." Every part is real: the weather only when it's
 * known, the artist only from what you've actually played at this hour.
 */
internal fun homeStatement(
  now: LocalDateTime,
  conditions: Conditions?,
  temperature: Int?,
  hourSongs: List<Track>,
  repeat: Pair<Track, Int>? = null,
): String {
  val part = DayPart.of(now.hour)
  val artist = habitArtist(hourSongs)
  val music =
    when {
      artist != null -> habitLine(part, artist)
      // The card below names the song and its plays; the sentence only says whose it is.
      repeat != null -> "You've had ${leadArtist(repeat.first.artist)} on repeat this week."
      hourSongs.isNotEmpty() -> "Picked around ${leadArtist(hourSongs.first().artist)} for ${if (part == DayPart.LATE) "tonight" else "this ${partWord(part)}"}."
      else ->
        when (part) {
          DayPart.MORNING -> "Something to start the day with."
          DayPart.AFTERNOON -> "Something to keep you going."
          DayPart.EVENING -> "Something to wind down with."
          DayPart.LATE -> "Something for the quiet hours."
        }
    }
  return "${homeMoment(now, conditions, temperature)} $music"
}

/** The first half of Home's sentence: the day, the part of it, and the weather when it's known. */
internal fun homeMoment(now: LocalDateTime, conditions: Conditions?, temperature: Int?): String {
  val part = DayPart.of(now.hour)
  val word = partWord(part)
  val day = now.dayOfWeek.getDisplayName(DateStyle.FULL, Locale.ENGLISH)
  val t = temperature?.let { ", $it°" }.orEmpty()
  // "this morning", "this evening", but "tonight".
  val now_ = if (part == DayPart.LATE) "tonight" else "this $word"
  val moment =
    when (conditions) {
      // Past midnight it isn't really that day's night any more: the small hours.
      null -> if (part == DayPart.LATE) (if (now.hour < 5) "The small hours." else "$day night.") else "$day $word."
      Conditions.CLEAR -> if (part == DayPart.EVENING || part == DayPart.LATE) "A clear $word$t." else "Clear skies $now_$t."
      Conditions.PARTLY -> "A little cloud $now_$t."
      Conditions.CLOUDY -> "A grey $word$t."
      Conditions.FOG -> "Fog $now_."
      Conditions.DRIZZLE -> "A light drizzle $now_."
      Conditions.RAIN -> "Rain $now_$t."
      Conditions.STORM -> "Storms $now_."
      Conditions.SNOW -> "Snow $now_$t."
    }
  return moment
}

/** The second half of Home's sentence when there's an artist you play at this hour (also the Sky widget's line). */
internal fun habitLine(part: DayPart, artist: String): String =
  when (part) {
    DayPart.MORNING -> "You usually start the day with $artist."
    DayPart.AFTERNOON -> "Afternoons, you keep coming back to $artist."
    DayPart.EVENING -> "Evenings, you lean towards $artist."
    DayPart.LATE -> "This late, it's usually $artist."
  }

/** Home's voice: Figtree at regular weight, large and plain. */
internal val Voice get() = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal)

private val Arrive = CubicBezierEasing(.2f, .8f, .2f, 1f)

/**
 * Home. Under the Daylight theme the sky is the picture, so Home keeps out of its way: a quiet
 * greeting, one sentence about the moment and what you play in it, open sky, and low on the screen
 * a single suggestion for this hour in large plain type with a play button in the sky's own colour. Swipe it for the
 * next. Scroll for the songs you play around now and what you had open last.
 */
@Composable
internal fun HomeScreen(
  state: ExperienceState,
  theme: String,
  onSearch: () -> Unit,
  onCard: (CatalogCard) -> Unit,
  onPlayMix: () -> Unit,
  onPlayTrack: (Track) -> Unit,
  onPlayTracks: (List<Track>, Int) -> Unit,
  onPlayCollection: (CatalogCard) -> Unit,
  onPlayArtist: (CatalogCard) -> Unit,
  onRefresh: () -> Unit,
  onSettings: () -> Unit = {},
  because: List<DaylightModel.BecauseYouPlay> = emptyList(),
  recents: List<CatalogCard> = emptyList(),
  listens: List<Listen> = emptyList(),
  seed: Long = 0,
  weather: Weather? = null,
  askWeather: Boolean = false,
  onWeatherAnswer: (Boolean) -> Unit = {},
  onWeatherRefresh: () -> Unit = {},
  homeLine: DaylightModel.HomeLine? = null,
  homeLinePending: Boolean = false,
  portraits: Map<String, String> = emptyMap(),
  loadPortrait: (String) -> Unit = {},
  onReplay: (lastWeek: Boolean) -> Unit = {},
  stageTaste: Map<String, com.sh1vvy.daylight.core.Taken> = emptyMap(),
  stageOrder: DaylightModel.StageOrder? = null,
  onStageShown: (String, DayPart) -> Unit = { _, _ -> },
  onStagePlayed: (String) -> Unit = {},
  onStageCandidates: (DayPart, List<com.sh1vvy.daylight.next.data.HomeOrder.Candidate>) -> Unit = { _, _ -> },
  onPlayStation: (String) -> Unit = {},
  /** Offline: the songs on the phone, and Home offers only from them. Null while online. */
  phone: List<DaylightModel.PhoneSong>? = null,
) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val offline = phone != null
  // On a tablet Home uses the room: wider margins, the sentence held to a readable width and a
  // little larger, and sideways the words and the suggestion side by side. A phone (compact) is
  // exactly as it always was: room.margin is Space.page there and every other change is gated.
  val window = room
  val roomy = window.roomy
  val twoPane = window.twoPane
  val margin = window.margin
  // The clock moves on its own; suggestions re-deal only when the part of the day changes.
  val now by produceState(LocalDateTime.now()) {
    while (true) {
      delay(30_000)
      value = LocalDateTime.now()
    }
  }
  LaunchedEffect(now.hour, now.minute / 30) { onWeatherRefresh() }
  val part = DayPart.of(now.hour)
  val feed = rememberHomeFeed(state, recents, seed)
  val zone = remember { ZoneId.systemDefault() }
  // What you play around now: by the part of the day at first, by the hour itself once the log
  // has a few days in it (see songsForNow).
  // Worked out off the main thread (a Last.fm history is ~100k listens); the last answer stays
  // until the next is in.
  // Offline, only plays of songs on the phone count.
  val heard = remember(listens, phone) { phone?.map { it.track.key }?.toSet()?.let { keys -> listens.filter { it.track.key in keys } } ?: listens }
  val syncSmall = remember(now.hour, heard) {
    if (heard.size <= 2_500) {
      val nowMs = System.currentTimeMillis()
      com.sh1vvy.daylight.core.songsForNow(heard, nowMs, zone) to onRepeat(heard, nowMs)
    } else null
  }
  // Ready once the songs for now are worked out from these very listens (a long history is worked
  // out off the main thread, so a new one isn't ready the moment it arrives).
  var workedOutFor by remember { mutableStateOf<List<Listen>?>(null) }
  val forNow by produceState(syncSmall ?: (emptyList<Track>() to null), now.hour, heard) {
    value = syncSmall ?: withContext(Dispatchers.Default) {
      val nowMs = System.currentTimeMillis()
      com.sh1vvy.daylight.core.songsForNow(heard, nowMs, zone) to onRepeat(heard, nowMs)
    }
    workedOutFor = heard
  }
  val asyncReady = syncSmall != null || workedOutFor === heard
  val hourSongs = forNow.first
  val repeat = forNow.second
  val dealt =
    remember(part, feed, because, hourSongs, repeat, state.picks, seed, phone) {
      if (phone != null) offlineStageCards(part, hourSongs, repeat, phone, seed)
      else stageCards(
        StageInputs(
          part = part,
          hourSongs = hourSongs,
          mix = state.picks,
          mixes = feed.made.cards,
          releases = feed.plan.fromYourArtists?.cards.orEmpty(),
          because = because,
          forgotten = feed.plan.forgotten,
          repeat = repeat,
          quick = feed.plan.quick?.cards?.mapNotNull { it.track }.orEmpty(),
          chart = feed.plan.chart,
          seed = seed,
          artist = habitArtist(hourSongs),
        )
      )
    }
  LaunchedEffect(part, dealt.map { it.id }) {
    if (dealt.isNotEmpty() && !offline) onStageCandidates(part, dealt.map { com.sh1vvy.daylight.next.data.HomeOrder.Candidate(it.id, it.reason, it.title, it.detail) })
  }
  // The order: the model's when it has given one for this part of the day, otherwise the hour's own
  // order moved by what you've taken from Home before. The artist the sentence names stays first.
  // It's settled in the first moments after the suggestions arrive and then held until the part of
  // the day changes, so they never reshuffle under a thumb.
  var settling by remember(part) { mutableStateOf(true) }
  LaunchedEffect(part, dealt.isNotEmpty()) {
    if (dealt.isNotEmpty()) {
      delay(2_500)
      settling = false
    }
  }
  // Leaving the app ([left]) lets go of the order too, so one that came late is there on coming back.
  var left by remember { mutableIntStateOf(0) }
  var held by remember(part, left) { mutableStateOf<List<String>?>(null) }
  val cards =
    if (offline) dealt
    else remember(dealt, stageTaste, stageOrder, settling, left) {
      val ids = dealt.map { it.id }
      val pinned = dealt.firstOrNull { it.id.startsWith("habit:") }?.id
      val order =
        if (!settling && held != null) com.sh1vvy.daylight.core.applyOrder(ids, held!!)
        else {
          val chosen = stageOrder?.takeIf { it.part == part }?.ids?.let { com.sh1vvy.daylight.core.applyOrder(ids, it) } ?: com.sh1vvy.daylight.core.rankByTaste(ids, stageTaste, setOfNotNull(pinned))
          (listOfNotNull(pinned) + chosen.filterNot { it == pinned }).also { held = it }
        }
      val byId = dealt.associateBy { it.id }
      order.mapNotNull(byId::get)
    }
  val play: (StageCard) -> Unit = { card ->
    onStagePlayed(card.id)
    when (val action = card.action) {
      is StageAction.Songs -> onPlayTracks(action.tracks, 0)
      StageAction.Mix -> onPlayMix()
      is StageAction.Collection -> onPlayCollection(action.card)
      is StageAction.Artist -> onPlayArtist(action.card)
      is StageAction.Radio -> onPlayTrack(action.track)
      is StageAction.Station -> onPlayStation(action.id)
    }
  }
  val greeting = remember(now.hour, state.profile?.name) { homeGreeting(now, state.profile?.name) }
  val ownWords =
    remember(part, now.dayOfWeek, weather?.conditions, weather?.temperature, hourSongs, repeat) {
      homeStatement(now, weather?.conditions, weather?.temperature, hourSongs, repeat)
    }
  // The written line when there is one for now and it's about what leads, after Home's own words on the moment (which stay
  // true as the weather and the day move on); Home's own sentence otherwise.
  val written = homeLine?.takeIf { it.part == part && (cards.isEmpty() || cards.first().id == it.lead) }?.let { "${homeMoment(now, weather?.conditions, weather?.temperature)} ${it.text}" }
  val candidateStatement = if (phone != null) offlineStatement(now, weather?.conditions, weather?.temperature, phone.size) else written ?: ownWords
  // On opening, the sentence waits for the launch butterfly to land and for your listening (at
  // most 3 s after landing), then locks in for this part of the day so it never mutates on screen.
  val landed = Dawn.landed
  var wordsReady by remember { mutableStateOf(landed && (!homeLinePending || HomeTyping.done) && asyncReady) }
  LaunchedEffect(landed, homeLinePending, asyncReady) {
    if (landed && (!homeLinePending || HomeTyping.done) && asyncReady) wordsReady = true
  }
  // Your listening normally loads well within this; past it, Home speaks with what it has.
  LaunchedEffect(landed) {
    if (!landed) return@LaunchedEffect
    delay(3_000)
    wordsReady = true
  }
  var settledPart by remember { mutableStateOf<DayPart?>(null) }
  var settledStatement by remember { mutableStateOf<String?>(null) }
  if (wordsReady && (settledStatement == null || settledPart != part)) {
    settledPart = part
    settledStatement = candidateStatement
  }
  // Leaving the app lets go of it: coming back, Home speaks with what it knows by then.
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    settledStatement = null
    left++
  }
  val statement = settledStatement ?: candidateStatement
  // Around now: the songs you play at this hour; with too little history, songs to start from.
  val (aroundNow, aroundIsYours) =
    remember(hourSongs, feed, offline) {
      if (hourSongs.size >= 5) hourSongs to true else if (offline) emptyList<Track>() to false else feed.plan.quick?.cards?.mapNotNull { it.track }.orEmpty() to false
    }
  // Where you left off: what you opened here first; while Daylight has little of its own (a fresh
  // install), YouTube Music's own "Listen again" tops it up, since that's real listening too.
  val leftOffCards = remember(feed, recents) { feed.plan.jumpBackIn.ifEmpty { recents }.take(4) }
  // Rediscover and Replay reach the network: offline they wait for it.
  val recap by produceState<com.sh1vvy.daylight.core.WeekRecap?>(null, listens, now.hour, offline) {
    value = if (offline) null else withContext(Dispatchers.Default) { com.sh1vvy.daylight.core.weekRecap(listens, System.currentTimeMillis(), zone) }
  }
  // Rediscover's portraits are asked for as soon as the week is known, so they're in by the time
  // it scrolls into view; and its display face is loaded up front (nothing above it uses Bricolage).
  recap?.let(::rediscoverArtists)?.forEach { (name, _) -> LaunchedEffect(name) { loadPortrait(name) } }
  val fonts = LocalFontFamilyResolver.current
  LaunchedEffect(fonts) { runCatching { fonts.preload(AccentFont) } }
  val rediscoverRise = remember { Animatable(if (reduced || RediscoverSeen.done) 1f else 0f) }
  val clearance = LocalDockClearance.current
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> onWeatherAnswer(granted) }
  val list = rememberLazyListState()
  // Coming back from Replay opened here: Home may have changed above its door while Replay was open
  // (new listening, a new hour), so the list is put back with the door exactly where it was tapped,
  // for the ring and word to land in.
  // Home's sections can still be settling as it comes back (they're worked out off the main thread),
  // so the door is held in place through the landing and a moment after, unless you scroll yourself.
  LaunchedEffect(ReplayDoor.landing) {
    val (index, top) = ReplayDoor.homeAnchor ?: return@LaunchedEffect
    if (!ReplayDoor.landing || ReplayDoor.source != "home") return@LaunchedEffect
    fun door() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "rediscover-replay" }
    list.scrollToItem(index)
    val at = door()?.index ?: (1..8).asSequence().flatMap { sequenceOf(index + it, index - it) }.filter { it >= 0 }.firstNotNullOfOrNull { i ->
      list.scrollToItem(i)
      door()?.index
    } ?: return@LaunchedEffect
    list.scrollToItem(at)
    list.scrollBy(-top.toFloat())
    val until = System.currentTimeMillis() + 2_500
    var touched = false
    while (System.currentTimeMillis() < until && !touched) {
      withFrameNanos {}
      if (list.isScrollInProgress) { touched = true; break }
      val now = door() ?: continue
      val drift = now.offset - top
      if (drift != 0) list.scrollBy(drift.toFloat())
    }
  }
  // Everything arrives in order each time Home appears: greeting, sentence, then the suggestion.
  // (Home stays built between visits, so a visit, not a build, starts it.)
  val visit = com.sh1vvy.daylight.next.design.LocalPageVisit.current
  val entrance = remember(visit) { List(3) { Animatable(if (reduced) 1f else 0f) } }
  LaunchedEffect(entrance) {
    entrance.take(2).forEachIndexed { i, a ->
      if (a.value < 1f)
        launch {
          delay(110L * i + 80L)
          a.animateTo(1f, tween(700, easing = Arrive))
        }
    }
  }
  // The suggestion arrives halfway through the sentence (straight away when it doesn't type).
  var typed by remember { mutableStateOf(reduced || HomeTyping.done) }
  val underSky = LocalUnderSky.current
  InlineRefresh(state.feedLoading && !offline, { if (!offline) onRefresh() }, Modifier.fillMaxSize().then(if (underSky) Modifier else Modifier.background(c.background))) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val viewport = maxHeight
      LazyColumn(Modifier.fillMaxSize().testTag("home"), list, flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling(), contentPadding = PaddingValues(bottom = clearance + 32.dp)) {
        item("moment", contentType = "moment") {
          // The first screen ends just above the floating player and dock, so the suggestion sits clear
          // of them at rest and the next section follows close behind it when you scroll.
          val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
          val stage = viewport - clearance - navBottom
          val density = androidx.compose.ui.platform.LocalDensity.current
          var topRow by remember { mutableStateOf(0.dp) }
          // A phone's first screen is the stage, exactly one screen tall. A tablet's carries your hour
          // too, so it is as tall as what's on it: a fixed screen left the room the rows didn't use
          // empty, with Rediscover pushed below it.
          Column(Modifier.fillMaxWidth().then(if (roomy) Modifier else Modifier.height(stage))) {
            Row(
              Modifier.fillMaxWidth().onSizeChanged { topRow = with(density) { it.height.toDp() } }
                .windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = margin).padding(top = TitleButtonTop),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              TopLeft(weather, askWeather) { permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }
              Spacer(Modifier.weight(1f))
              SearchSlot(Destination.HOME)
              Spacer(Modifier.width(2.dp))
              // Your picture opens Settings, which grows out of it.
              AccountButton(state, onSettings)
            }
            // As the page scrolls, the words drift up more slowly than the page and fade, while the
            // sky stays still behind: three depths.
            val words = @Composable {
            Column(
              Modifier.graphicsLayer {
                  val scrolled = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else size.height * 4
                  translationY = scrolled * .35f
                  alpha = (1f - scrolled / (viewport.toPx() * .4f)).coerceIn(0f, 1f)
                  compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .padding(horizontal = margin)
                .padding(top = 34.dp)
                // A tablet wraps the sentence into a few lines rather than one long one.
                .then(if (roomy) Modifier.widthIn(max = Held.reading) else Modifier)
            ) {
              val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
              if (keepsake == null) Text(greeting, Modifier.arrive(entrance[0]), style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.muted)
              else Row(Modifier.arrive(entrance[0]), verticalAlignment = Alignment.CenterVertically) {
                Text(greeting, style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.muted)
                keepsake.GreetingCharm(Modifier.padding(start = 8.dp).size(30.dp))
              }
              // The first time Home appears after the app opens, the sentence types itself out;
              // after that it simply cross-fades when the hour brings a new one.
              // A letter, the first time it's here, takes the sentence's place and sings from it.
              if (com.sh1vvy.daylight.next.letter.Letter.takingHome) {
                if (wordsReady)
                  Spacer(
                    Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp)
                      .onGloballyPositioned { com.sh1vvy.daylight.next.letter.Letter.anchor = it.positionInWindow().y }
                  )
              } else if (wordsReady) AnimatedContent(
                statement,
                Modifier.arrive(entrance[1]).padding(top = 10.dp),
                transitionSpec = { fadeIn(tween(600, delayMillis = 150)) togetherWith fadeOut(tween(300)) },
                label = "home-statement",
              ) { words ->
                // The lyrics' own weight: bold, a little tight.
                val style =
                  if (roomy) Voice.copy(fontSize = 38.sp, lineHeight = 46.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold)
                  else Voice.copy(fontSize = 31.sp, lineHeight = 38.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold)
                val shouldSing = remember(words) { !reduced && HomeTyping.claim(words) }
                if (shouldSing && !HomeTyping.done) SungText(words, style, c.text, startDelay = 320, onHalf = { typed = true }) { HomeTyping.done = true; typed = true }
                else {
                  LaunchedEffect(Unit) { typed = true }
                  Text(words, Modifier.testTag("home-statement"), style = style, color = c.text)
                }
              }
            }
            }
            val suggestion = @Composable {
              LaunchedEffect(typed, entrance) { if (typed && entrance[2].value < 1f) entrance[2].animateTo(1f, tween(760, easing = Arrive)) }
              Box(Modifier.arrive(entrance[2])) {
                if (cards.isEmpty()) SuggestionWaiting(!offline && (state.loading || !state.ready), offline, margin)
                else androidx.compose.runtime.CompositionLocalProvider(LocalKeptCovers provides offline) {
                  Suggestions(cards, play, onCard, inset = margin, titleMax = if (roomy) 56 else 48) { onStageShown(it, part) }
                }
              }
            }
            // A tablet has the room to put your hour on screen with the stage: the songs you play
            // around now and where you left off, right there rather than below the fold.
            val pickUpHere = leftOffCards.isNotEmpty() && !offline
            val hourHere = roomy && (aroundNow.isNotEmpty() || pickUpHere)
            val around = @Composable { m: Modifier ->
              if (aroundNow.isNotEmpty()) AroundNow(now, aroundNow, aroundIsYours, onPlayTracks, margin, m, top = 0.dp)
            }
            val leftOff = @Composable { m: Modifier -> if (pickUpHere) PickUp(leftOffCards, onCard, margin, m, top = 0.dp) }
            // A keepsake can keep the open space company (nothing shows without one).
            val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
            val company = @Composable { m: Modifier ->
              keepsake?.Companion(m.sizeIn(maxWidth = if (roomy) 148.dp else 116.dp, maxHeight = if (roomy) 148.dp else 116.dp).aspectRatio(1f))
            }
            if (twoPane) {
              // Sideways: the words and the suggestion together as one block on the left, your
              // hour on the right, under the right hand.
              // The words keep the rest of the screen to sit in; the hour beside them is as long as it is.
              Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f).heightIn(min = stage - topRow)) {
                  Spacer(Modifier.weight(.55f))
                  words()
                  Spacer(Modifier.height(44.dp))
                  suggestion()
                  Box(Modifier.weight(1f).fillMaxWidth()) { company(Modifier.align(Alignment.BottomStart).padding(start = margin, bottom = 4.dp)) }
                }
                if (hourHere)
                  Column(Modifier.weight(1f).padding(top = 40.dp).arrive(entrance[2])) {
                    around(Modifier)
                    leftOff(Modifier.padding(top = if (aroundNow.isNotEmpty()) 36.dp else 0.dp))
                  }
                else Spacer(Modifier.weight(1f))
              }
            } else if (roomy) {
              // Upright: the words and the suggestion at the top, your hour in two columns below.
              Column(Modifier.fillMaxWidth()) {
                words()
                Spacer(Modifier.height(44.dp))
                suggestion()
                // The keepsake's companion floats at the rows' lower right, over the pause before
                // Rediscover, rather than taking a block of its own (which read as a gap).
                if (hourHere) Box(Modifier.fillMaxWidth()) {
                  Row(Modifier.fillMaxWidth().padding(top = 40.dp).arrive(entrance[2]), verticalAlignment = Alignment.Top) {
                    Box(Modifier.weight(1f)) { around(Modifier) }
                    Box(Modifier.weight(1f)) { leftOff(Modifier) }
                  }
                  company(Modifier.align(Alignment.BottomEnd).offset(y = 90.dp).padding(end = margin))
                } else Box(Modifier.fillMaxWidth().padding(top = 16.dp)) { company(Modifier.align(Alignment.CenterEnd).padding(end = margin)) }
              }
            } else Box(Modifier.fillMaxWidth().weight(1f)) {
              Column(Modifier.fillMaxSize()) {
                words()
                Box(Modifier.weight(1f).fillMaxWidth()) { company(Modifier.align(Alignment.CenterEnd).padding(end = margin, top = 8.dp, bottom = 8.dp)) }
                suggestion()
                Spacer(Modifier.height(22.dp))
              }
            }
          }
        }
        val pickUp = leftOffCards.isNotEmpty() && !offline
        val rows = Modifier
        val rediscoverHold = Modifier
        val rediscoverItems: LazyListScope.() -> Unit = {
          recap?.let { week ->
            rediscover(week, portraits, rediscoverRise, onPlayTracks, onReplay, rediscoverHold) {
              ReplayDoor.homeAnchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "rediscover-replay" }?.let { it.index to it.offset }
            }
          }
        }
        if (roomy) {
          // On a tablet your hour is already on the stage; below it only Rediscover.
          rediscoverItems()
        } else {
          if (aroundNow.isNotEmpty()) item("around-now") { AroundNow(now, aroundNow, aroundIsYours, onPlayTracks, margin, rows) }
          rediscoverItems()
          if (pickUp) item("pick-up") { PickUp(leftOffCards, onCard, margin, rows) }
        }
      }
    }
  }
}

/** Rises 18dp and fades in as [progress] goes 0 → 1. */
private fun Modifier.arrive(progress: Animatable<Float, *>) =
  graphicsLayer {
    val p = progress.value
    alpha = p
    translationY = (1f - p) * 18.dp.toPx()
    compositingStrategy = CompositingStrategy.ModulateAlpha
  }

/**
 * Top left: the weather chip, or, with no weather to show, the butterfly. The launch's butterfly
 * lands here (Dawn.kt): on the chip's icon, where it dissolves into the chip as the icon grows in
 * and the temperature slides out from under it; or onto the butterfly itself.
 */
@Composable
private fun TopLeft(weather: Weather?, ask: Boolean, onAsk: () -> Unit) {
  val c = LocalDaylightColors.current
  SideEffect { Dawn.targetTint = c.text }
  DisposableEffect(Unit) { onDispose { Dawn.target = null } }
  // 0 until the launch's butterfly lands, then 1: the chip arrives. Already 1 on any later visit.
  val arrive = remember { Animatable(if (Dawn.landed) 1f else 0f) }
  LaunchedEffect(Dawn.landed) { if (Dawn.landed) arrive.animateTo(1f, tween(620, easing = CubicBezierEasing(.25f, 0f, .15f, 1f))) }
  if (weather == null && !ask) HomeMark(arrive) else WeatherChip(weather, onAsk, arrive)
}

@Composable
private fun HomeMark(arrive: Animatable<Float, *>) {
  val c = LocalDaylightColors.current
  Box(Modifier.height(44.dp), contentAlignment = Alignment.CenterStart) {
    Icon(
      painterResource(R.drawable.daylight_mark),
      "Daylight",
      Modifier.size(32.dp, 23.dp)
        .onGloballyPositioned { Dawn.target = it.boundsInRoot() }
        .graphicsLayer { alpha = arrive.value }
        .testTag("home-mark"),
      tint = c.text,
    )
  }
}

@Composable
private fun WeatherChip(weather: Weather?, onAsk: () -> Unit, arrive: Animatable<Float, *>) {
  val c = LocalDaylightColors.current
  val night = LocalDateTime.now().hour.let { it < 6 || it >= 19 }
  val icon: ImageVector =
    when (weather?.conditions) {
      null -> Icons.Rounded.NearMe
      Conditions.CLEAR -> if (night) Icons.Rounded.NightsStay else Icons.Rounded.WbSunny
      Conditions.PARTLY -> Icons.Rounded.FilterDrama
      Conditions.CLOUDY, Conditions.FOG -> Icons.Rounded.Cloud
      Conditions.DRIZZLE -> Icons.Rounded.Grain
      Conditions.RAIN -> Icons.Rounded.Umbrella
      Conditions.STORM -> Icons.Rounded.Thunderstorm
      Conditions.SNOW -> Icons.Rounded.AcUnit
    }
  Row(
    Modifier.height(44.dp)
      .then(if (weather == null) Modifier.pressable(onClickLabel = "Show the weather", onClick = onAsk) else Modifier)
      .testTag("weather-chip"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // The icon grows in where the butterfly is fading out; the words follow a beat later, sliding
    // out from behind it.
    Icon(
      icon,
      null,
      Modifier.size(22.dp)
        .onGloballyPositioned { Dawn.target = it.boundsInRoot() }
        .graphicsLayer {
          val a = arrive.value
          alpha = a
          scaleX = .7f + .3f * a
          scaleY = .7f + .3f * a
        },
      tint = c.text,
    )
    Text(
      weather?.let { "${it.temperature}°" } ?: "Show weather",
      Modifier.padding(start = 8.dp).graphicsLayer {
        val a = ((arrive.value - .25f) / .75f).coerceIn(0f, 1f)
        alpha = a
        translationX = -10.dp.toPx() * (1f - a)
      },
      style = Voice.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
      color = c.text,
    )
  }
}

/**
 * The suggestion for this hour, low on the screen: why it's here, its name in large plain type,
 * and who's in it, with the play button beside it. Swipe for the next: the words slide and fade
 * with your finger; the play button stays where it is and plays whichever is showing.
 */
@Composable
private fun Suggestions(
  cards: List<StageCard>,
  play: (StageCard) -> Unit,
  onCard: (CatalogCard) -> Unit,
  /** The page margin either side (Space.page on a phone). */
  inset: androidx.compose.ui.unit.Dp = Space.page,
  /** The title's largest size, in sp: a little larger on a tablet. */
  titleMax: Int = 48,
  onShown: (String) -> Unit,
) {
  val c = LocalDaylightColors.current
  val reduced = LocalReducedMotion.current
  val count = cards.size
  // A long loop of pages, so it can keep moving forward and still come round to the first.
  val loops = if (count > 1) 1000 else 1
  val pager = key(cards.map { it.id }) { rememberPagerState(initialPage = count * (loops / 2)) { count * loops } }
  val haptics = LocalHapticFeedback.current
  val dragged by pager.interactionSource.collectIsDraggedAsState()
  // Haptics only for your own swipes, not when it moves on by itself.
  LaunchedEffect(pager) {
    snapshotFlow { pager.currentPage }.drop(1).collect { if (dragged) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
  }
  // Counted as shown once it has rested in front of you for a moment.
  val pageShown = com.sh1vvy.daylight.next.design.LocalPageShown.current
  LaunchedEffect(pager, pageShown) {
    if (pageShown) snapshotFlow { pager.settledPage }.collectLatest { page ->
      delay(1_500)
      cards.getOrNull(page % count)?.let { onShown(it.id) }
    }
  }
  // Moves on by itself every few seconds, slowly; touching it pauses that, and it picks up again
  // a while after you let go.
  // Not while Home is kept out of sight behind another tab.
  val shown = com.sh1vvy.daylight.next.design.LocalPageShown.current
  // A finger on the stage (the words or the play button) holds it still: what you pressed is what
  // opens or plays, never the one sliding in behind it.
  var held by remember { mutableStateOf(false) }
  val settleScope = rememberCoroutineScope()
  val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(pager, dragged, held, reduced, shown, lifecycle) {
    if (reduced || count < 2 || dragged || held || !shown) return@LaunchedEffect
    // Only while Daylight is in front: it doesn't turn pages behind a locked screen.
    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
      while (true) {
        delay(7_000)
        if (!pager.isScrollInProgress) pager.animateScrollToPage(pager.currentPage + 1, animationSpec = tween(1_100, easing = Arrive))
      }
    }
  }
  // The first time, it leans toward the next one by itself and comes back: there's more to see.
  LaunchedEffect(pager, pageShown, count) {
    val tip = com.sh1vvy.daylight.next.design.Tip.STAGE
    if (count < 2 || reduced || !pageShown || !com.sh1vvy.daylight.next.design.Tips.mayShow(tip)) return@LaunchedEffect
    delay(2_400)
    if (dragged || held || !com.sh1vvy.daylight.next.design.Tips.mayShow(tip)) return@LaunchedEffect
    com.sh1vvy.daylight.next.design.Tips.show(tip)
    val page = pager.currentPage
    // Everything after it's said is inside the try: leaving Home mid-lean still puts it away.
    var leaning = true
    try {
      pager.animateScrollBy(pager.layoutInfo.pageSize * .3f, tween(520, easing = Arrive))
      delay(200)
      pager.animateScrollToPage(page, animationSpec = androidx.compose.animation.core.spring(.8f, 260f))
      leaning = false
      kotlinx.coroutines.awaitCancellation()
    } finally {
      // Home out of sight: it's not said over another page.
      com.sh1vvy.daylight.next.design.Tips.quiet(tip)
      // Cut off mid-lean, the suggestion is set straight for when Home shows again.
      if (leaning && !pager.isScrollInProgress)
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { pager.scrollToPage(page) }
    }
  }
  LaunchedEffect(pager) {
    snapshotFlow { dragged }.first { it }
    com.sh1vvy.daylight.next.design.Tips.learnt(com.sh1vvy.daylight.next.design.Tip.STAGE)
  }
  val density = androidx.compose.ui.platform.LocalDensity.current
  val keepsake = com.sh1vvy.daylight.next.design.LocalKeepsake.current
  Box {
  keepsake?.SuggestionLight(Modifier.matchParentSize())
  Column {
    Row(
      Modifier.pointerInput(pager) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
          held = true
          // Caught mid-slide, the one most in view settles back under the finger.
          if (pager.currentPageOffsetFraction != 0f && !dragged)
            settleScope.launch { pager.animateScrollToPage(pager.currentPage, animationSpec = androidx.compose.animation.core.spring(1f, 400f)) }
          do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
          } while (event.changes.any { it.pressed })
          held = false
        }
      },
      verticalAlignment = Alignment.Bottom,
    ) {
      HorizontalPager(
        pager,
        Modifier.weight(1f)
          // The sides fade, so words slide in out of the sky and away into it.
          .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
          .drawWithContent {
            drawContent()
            val left = with(density) { inset.toPx() } / size.width
            val right = with(density) { 28.dp.toPx() } / size.width
            drawRect(
              androidx.compose.ui.graphics.Brush.horizontalGradient(
                0f to androidx.compose.ui.graphics.Color.Transparent,
                left to androidx.compose.ui.graphics.Color.Black,
                1f - right to androidx.compose.ui.graphics.Color.Black,
                1f to androidx.compose.ui.graphics.Color.Transparent,
              ),
              blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
          }
          .testTag("home-suggestions"),
        key = { it },
      ) { page ->
        val card = cards.getOrNull(page % count) ?: return@HorizontalPager
        // Every suggestion has the room of a two-line title, set from the bottom: a one-line
        // title sits on the lower line, so the block never changes height as they pass. The room
        // is measured from an unseen tallest suggestion laid out with the same styles, so the
        // charm, a large font scale or a tablet's title size can never squeeze the covers row.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
        SuggestionRoom(titleMax, keepsake != null, Modifier.padding(start = inset, end = 12.dp))
        Column(
          Modifier.fillMaxWidth()
            .padding(start = inset, end = 12.dp)
            .graphicsLayer {
              val o = (pager.currentPage - page) + pager.currentPageOffsetFraction
              alpha = 1f - (o.absoluteValue * 1.1f).coerceAtMost(1f)
              translationX = o * size.width * .3f
              compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .pressable(onClickLabel = if (card.open != null) "Open ${card.title}" else "Play ${card.title}") { card.open?.let(onCard) ?: play(card) }
        ) {
          if (keepsake == null) Text(card.reason, style = Voice.copy(fontSize = 15.sp, lineHeight = 20.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
          else Row(verticalAlignment = Alignment.Bottom) {
            Text(card.reason, Modifier.weight(1f, fill = false), style = Voice.copy(fontSize = 15.sp, lineHeight = 20.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            keepsake.ReasonCharm(page % count, Modifier.padding(start = 6.dp).size(34.dp))
          }
          // Large, but never cut off: a long title steps down in size until it fits its two lines.
          androidx.compose.foundation.text.BasicText(
            card.title,
            Modifier.padding(top = 2.dp),
            style = Voice.copy(fontSize = titleMax.sp, lineHeight = 1.08.em, letterSpacing = (-.03).em, fontWeight = FontWeight.SemiBold, color = c.text),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 26.sp, maxFontSize = titleMax.sp, stepSize = 2.sp),
          )
          Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverStack(card.covers, card.artist)
            Text(card.detail, Modifier.padding(start = 10.dp), style = Voice.copy(fontSize = 14.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        }
      }
      val current = cards.getOrNull(pager.currentPage % count)
      Box(
        Modifier.padding(end = inset, bottom = 34.dp)
          .size(60.dp)
          .glow(c.accent, alpha = .4f, spread = .85f)
          .then(if (keepsake == null) Modifier.background(c.accent, DaylightShape.Sun) else Modifier)
          .pressable(onClickLabel = current?.let { "Play ${it.title}" } ?: "Play") { current?.let(play) }
          .testTag("home-play"),
        contentAlignment = Alignment.Center,
      ) {
        keepsake?.PlayFace(Modifier.matchParentSize())
        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(30.dp), tint = keepsake?.playGlyph ?: c.onAccent)
      }
    }
    if (count > 1) PageMarks(pager.currentPage % count, count, inset)
  }
  }
}

/**
 * The tallest a suggestion can be, laid out but never drawn: the reason line (with the keepsake's
 * charm), a two-line title at its largest size and the covers row. Each page is at least this
 * tall, so every page is the same height and nothing in it is ever squeezed.
 */
@Composable
private fun SuggestionRoom(titleMax: Int, charm: Boolean, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics {}) {
    Row(verticalAlignment = Alignment.Bottom) {
      Text("Ag", style = Voice.copy(fontSize = 15.sp, lineHeight = 20.sp), maxLines = 1)
      if (charm) Spacer(Modifier.padding(start = 6.dp).size(34.dp))
    }
    Text(
      "Ag\nAg",
      Modifier.padding(top = 2.dp),
      style = Voice.copy(fontSize = titleMax.sp, lineHeight = 1.08.em, letterSpacing = (-.03).em, fontWeight = FontWeight.SemiBold),
      maxLines = 2,
    )
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Spacer(Modifier.size(28.dp))
      Text("Ag", Modifier.padding(start = 10.dp), style = Voice.copy(fontSize = 14.sp), maxLines = 1)
    }
  }
}

/** A few of the suggestion's covers, overlapping, each edged in the page colour. */
/** Offline, covers come from what's saved on the phone, whatever size it was saved at. */
private val LocalKeptCovers = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
private fun CoverStack(covers: List<String>, round: Boolean) {
  val c = LocalDaylightColors.current
  if (covers.isEmpty()) return
  val shape = if (round) DaylightShape.Sun else RoundedCornerShape(7.dp)
  Box(Modifier.height(28.dp).width((28 + 16 * (covers.size - 1)).dp)) {
    val kept = LocalKeptCovers.current
    covers.forEachIndexed { i, art ->
      val cover = Modifier.offset(x = (16 * i).dp).size(28.dp).border(1.5.dp, c.background.copy(alpha = .9f), shape).clip(shape).background(c.surface)
      if (kept) KeptCover(art, cover) else AsyncImage(artworkAt(art, 96), null, cover, contentScale = ContentScale.Crop)
    }
  }
}

/** Which suggestion you're on: short marks, the current one longer and in the ink. */
@Composable
private fun PageMarks(current: Int, count: Int, inset: androidx.compose.ui.unit.Dp = Space.page) {
  val c = LocalDaylightColors.current
  Row(Modifier.padding(start = inset, top = 18.dp)) {
    repeat(count) { i ->
      val on = current == i
      val width by animateDpAsState(if (on) 16.dp else 5.dp, Motion.settle(), label = "home-mark")
      Box(Modifier.padding(end = 5.dp).size(width, 5.dp).background(c.text.copy(alpha = if (on) .85f else .25f), DaylightShape.Capsule))
    }
  }
}

/** Before anything is ready: the suggestion's shape in outline. Never a spinner. */
@Composable
private fun SuggestionWaiting(loading: Boolean, offline: Boolean = false, inset: androidx.compose.ui.unit.Dp = Space.page) {
  val c = LocalDaylightColors.current
  Column(Modifier.padding(horizontal = inset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (loading) {
      Box(Modifier.size(160.dp, 12.dp).background(c.text.copy(alpha = .1f), DaylightShape.Capsule))
      Box(Modifier.size(240.dp, 40.dp).background(c.text.copy(alpha = .1f), DaylightShape.Capsule))
    } else if (offline) Text("Songs you download, and songs you play to the end, stay on the phone for times like this.", style = Voice.copy(fontSize = 17.sp), color = c.muted)
    else Text("Play something, and Home starts learning what fits each hour of your day.", style = Voice.copy(fontSize = 17.sp), color = c.muted)
  }
}

/** Below the fold: the songs you play around this hour, and a way to play them all. */
@Composable
private fun AroundNow(
  now: LocalDateTime,
  tracks: List<Track>,
  yours: Boolean,
  onPlayTracks: (List<Track>, Int) -> Unit,
  inset: androidx.compose.ui.unit.Dp = Space.page,
  modifier: Modifier = Modifier,
  /** The pause above it: a clear break after the suggestion on a phone, none beside it on a tablet. */
  top: androidx.compose.ui.unit.Dp = 56.dp,
) {
  val c = LocalDaylightColors.current
  val hour = (now.hour % 12).let { if (it == 0) 12 else it }
  val label = "$hour ${if (now.hour < 12) "am" else "pm"}"
  // A clear pause after the suggestion: the next section is its own thing.
  Column(modifier.padding(top = top)) {
    Row(Modifier.fillMaxWidth().padding(horizontal = inset), verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.Bottom) {
          Text(if (yours) "Around $label" else "To start with", style = Voice.copy(fontSize = 26.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold), color = c.text)
          com.sh1vvy.daylight.next.design.LocalKeepsake.current?.Charm(com.sh1vvy.daylight.next.design.KeepsakeSpot.HOUR, Modifier.padding(start = 6.dp).size(40.dp))
        }
      }
      Text(
        "Play all",
        Modifier.pressable(onClickLabel = "Play all") { onPlayTracks(tracks.shuffled(), 0) }.padding(vertical = 8.dp).testTag("play-this-hour"),
        style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        color = c.sunText,
      )
    }
    Column(Modifier.padding(top = 10.dp)) { tracks.take(5).forEachIndexed { i, track -> SongLine(track, { onPlayTracks(tracks, i) }, inset = inset) } }
  }
}

@Composable
internal fun SongLine(
  track: Track,
  onClick: () -> Unit,
  kept: Boolean = false,
  inset: androidx.compose.ui.unit.Dp = Space.page,
  trailing: @Composable RowScope.() -> Unit = {},
) {
  val c = LocalDaylightColors.current
  Row(
    Modifier.fillMaxWidth().pressable(onClickLabel = "Play ${track.title}", onClick = onClick).padding(horizontal = inset, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val cover = Modifier.size(46.dp).clip(RoundedCornerShape(9.dp)).background(c.surface)
    if (kept) KeptCover(track.artwork, cover) else AsyncImage(artworkAt(track.artwork, 144), null, cover, contentScale = ContentScale.Crop)
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
      Text(stageTitle(track.title), style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(track.artist, style = Voice.copy(fontSize = 14.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    trailing()
  }
}

/** What you had open last, as plain rows. */
@Composable
private fun PickUp(
  items: List<CatalogCard>,
  onCard: (CatalogCard) -> Unit,
  inset: androidx.compose.ui.unit.Dp = Space.page,
  modifier: Modifier = Modifier,
  top: androidx.compose.ui.unit.Dp = 28.dp,
) {
  val c = LocalDaylightColors.current
  Column(modifier.padding(top = top)) {
    Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.Bottom) {
      Text("Pick up where you left off", Modifier.weight(1f, fill = false), style = Voice.copy(fontSize = 26.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold), color = c.text)
      com.sh1vvy.daylight.next.design.LocalKeepsake.current?.Charm(com.sh1vvy.daylight.next.design.KeepsakeSpot.PICK_UP, Modifier.padding(start = 6.dp).size(40.dp))
    }
    Column(Modifier.padding(top = 10.dp)) {
      items.forEach { card ->
        Row(
          Modifier.fillMaxWidth().pressable(onClickLabel = "Open ${card.title}") { onCard(card) }.padding(horizontal = inset, vertical = 7.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val shape = if (card.kind == "artist") DaylightShape.Sun else RoundedCornerShape(9.dp)
          AsyncImage(card.artwork?.let { artworkAt(it, 144) }, null, Modifier.size(46.dp).morphOrClip(morphKeyOf(card), shape).background(c.surface), contentScale = ContentScale.Crop)
          Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(card.title, style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val what =
              when (card.kind) {
                "artist" -> "Artist"
                "album" -> "Album"
                else -> if (card.id == LIKED_ID) "Your likes" else "Playlist"
              }
            Text(what, style = Voice.copy(fontSize = 14.sp), color = c.muted)
          }
        }
      }
    }
  }
}

/** Whether Home has typed its sentence since the app opened (once per open, not per visit). */
internal object HomeTyping {
  var done by mutableStateOf(false)
  private var text: String? = null
  private var startedAt = 0L

  /** Claims the single opening line to be sung this session; returns true only for that first line. */
  fun claim(line: String): Boolean {
    if (done) return false
    if (text == null) text = line
    return text == line
  }

  /** When this line's singing starts (elapsed-realtime ms), fixed the first time it's asked for. */
  fun begin(line: String, delay: Long): Long {
    if (text == null) text = line
    if (startedAt == 0L) {
      startedAt = android.os.SystemClock.elapsedRealtime() + delay
    }
    return startedAt
  }
}

/**
 * The sentence as a lyric line: each word gets a short beat (a little longer for longer words,
 * with a breath after a full stop or comma), and the last word is held long enough to glow, the
 * way a sustained word does in the lyrics.
 */
internal fun sungLine(text: String, startMs: Long = 0): com.sh1vvy.daylight.core.LyricLine {
  var t = startMs
  val parts = text.split(' ').filter(String::isNotEmpty)
  val words =
    parts.mapIndexed { i, part ->
      val last = i == parts.lastIndex
      val length = if (last) 1_150L else 150L + 22L * part.count(Char::isLetterOrDigit)
      val word = com.sh1vvy.daylight.core.LyricWord(part, t, t + length)
      t += length + if (!last && (part.endsWith('.') || part.endsWith(','))) 240L else 30L
      word
    }
  return com.sh1vvy.daylight.core.LyricLine(text, startMs, words.lastOrNull()?.endMs ?: startMs, words)
}

/**
 * Home's sentence sung in by the lyrics renderer: the whole line shows dim, as an upcoming lyric
 * does, then each word lights with the soft leading edge as its beat comes, a light haptic tick
 * on each word, and the held last word glows.
 */
@Composable
private fun SungText(text: String, style: TextStyle, color: androidx.compose.ui.graphics.Color, startDelay: Long, onHalf: () -> Unit, onDone: () -> Unit) {
  val line = remember(text) { sungLine(text) }
  val wordTap = com.sh1vvy.daylight.next.design.rememberStrongTap()
  // The singing keeps time on its own clock, started once per line: scroll away or switch tabs and
  // it carries on, so coming back finds it further along (or finished), never starting over.
  val startedAt = remember(text) { HomeTyping.begin(text, startDelay) }
  var clock by remember(text) { mutableLongStateOf(android.os.SystemClock.elapsedRealtime() - startedAt) }
  LaunchedEffect(text) {
    var tapped = line.words.count { it.startMs <= clock }
    var half = clock >= line.endMs / 2
    if (half) onHalf()
    while (clock < line.endMs + 600) {
      withFrameMillis {
        clock = android.os.SystemClock.elapsedRealtime() - startedAt
        // Halfway through the line, the suggestion begins to arrive beneath it.
        if (!half && clock >= line.endMs / 2) {
          half = true
          onHalf()
        }
        val begun = line.words.count { it.startMs <= clock }
        if (begun > tapped) {
          tapped = begun
          wordTap()
        }
      }
    }
    onDone()
  }
  com.sh1vvy.daylight.next.lyrics.LyricText(line, style, color, fill = true, position = { clock }, modifier = Modifier.testTag("home-statement"))
}

/**
 * Rediscover your week: the week's three most played artists, their portraits standing in the big
 * words "top artists", then the three songs played most under "on repeat". Each pair of words takes
 * its colour from the art of the one in first place. Only what the log shows: a row with fewer than
 * three to show is left out. Under them, a pill opens Replay.
 *
 * Four list items rather than one tall one, so the list can build each ahead of the scroll instead
 * of all of it in the frame it comes into view. [rise] is shared by them: the first time in a
 * session the art rises in one after another, the way Home's other parts arrive.
 */
private fun LazyListScope.rediscover(
  week: com.sh1vvy.daylight.core.WeekRecap,
  portraits: Map<String, String>,
  rise: Animatable<Float, *>,
  onPlayTracks: (List<Track>, Int) -> Unit,
  onReplay: (lastWeek: Boolean) -> Unit,
  /** Holds the portraits and covers to a column on a tablet (nothing on a phone). */
  hold: Modifier,
  onDoor: () -> Unit,
) {
  val artists = rediscoverArtists(week)
  val repeats = rediscoverSongs(week)
  if (artists == null && repeats == null) return
  val portrait = { name: String -> portraits[com.sh1vvy.daylight.core.SearchMatcher.normalize(name)] }
  fun Modifier.risen(order: Int) =
    graphicsLayer {
      val p = ((rise.value - order * .07f) / .55f).coerceIn(0f, 1f)
      alpha = p
      translationY = (1f - p) * 18.dp.toPx()
    }
  item("rediscover-head") {
    val c = LocalDaylightColors.current
    LaunchedEffect(Unit) {
      if (rise.value < 1f) rise.animateTo(1f, tween(1100, easing = Arrive))
      RediscoverSeen.done = true
    }
    Column(Modifier.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Text("Rediscover", style = Voice.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.3).sp), color = c.text)
      Text(if (week.closed) "your last week" else "your week", style = Voice.copy(fontSize = 16.sp), color = c.muted)
    }
  }
  artists?.let { top ->
    item("rediscover-artists") {
      val c = LocalDaylightColors.current
      BigWords("top artists", portrait(top.first().first), Modifier.padding(top = 18.dp).then(hold)) { colour, onColour ->
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          top.forEachIndexed { i, (name, _) ->
            Column(
              Modifier.weight(1f).risen(i).pressable(onClickLabel = "Play $name") { week.artistSongs[name]?.takeIf { it.isNotEmpty() }?.let { onPlayTracks(it.shuffled(), 0) } },
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Box {
                AsyncImage(
                  artworkAt(portrait(name), 360),
                  name,
                  Modifier.fillMaxWidth().aspectRatio(.7f).clip(RoundedCornerShape(percent = 50)).background(c.surface),
                  contentScale = ContentScale.Crop,
                )
                Box(
                  Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 10.dp).size(30.dp).background(colour, RoundedCornerShape(10.dp)),
                  contentAlignment = Alignment.Center,
                ) {
                  Text("${i + 1}", style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold), color = onColour)
                }
              }
              Text(name, Modifier.padding(top = 12.dp), style = Voice.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }
  repeats?.let { songs ->
    item("rediscover-repeat") {
      val c = LocalDaylightColors.current
      BigWords("on repeat", songs.first().first.artwork, Modifier.padding(top = 30.dp).then(hold), artTop = 56.dp) { _, _ ->
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          songs.forEachIndexed { i, (track, _) ->
            Column(Modifier.weight(1f).risen(3 + i).pressable(onClickLabel = "Play ${track.title}") { onPlayTracks(songs.map { it.first }, i) }, horizontalAlignment = Alignment.CenterHorizontally) {
              AsyncImage(artworkAt(track.artwork, 360), null, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(c.surface), contentScale = ContentScale.Crop)
              Text(stageTitle(track.title), Modifier.padding(top = 12.dp), style = Voice.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(track.artist, style = Voice.copy(fontSize = 14.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }
  // The way into Replay, opened on this week (or last week, while that's the one shown here).
  // Replay's own door, as in History: its ring and word, which lift out of the pill into Replay
  // (see ReplayDoor) and come back to it.
  item("rediscover-replay") {
    val c = LocalDaylightColors.current
    var ring by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var word by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    // While Replay is open from here, the sky may turn: the ring and word come home in its ink then.
    SideEffect { if (ReplayDoor.away && ReplayDoor.source == "home") ReplayDoor.ink = c.text }
    // When Replay asks where the door is, it answers at once (it may not move, so no new layout would).
    // Read here, not only in the effect, so the pill answers as soon as it's asked even when it hasn't moved.
    val asked = ReplayDoor.landing
    SideEffect {
      if (asked && ReplayDoor.source == "home" && word != androidx.compose.ui.geometry.Rect.Zero) {
        ReplayDoor.liveWord = word
        ReplayDoor.liveRing = ring
      }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
      Row(
        Modifier.padding(top = 28.dp).risen(6).height(52.dp)
          .pressable(onClickLabel = if (week.closed) "Open Replay for last week" else "Open Replay") {
            if (ReplayDoor.away) return@pressable
            ReplayDoor.origin = ring.center
            ReplayDoor.ring = ring
            ReplayDoor.word = word
            ReplayDoor.wordSize = ReplayRowWord
            ReplayDoor.source = "home"
            ReplayDoor.ink = c.text
            onDoor()
            onReplay(week.closed)
          }
          .background(c.surface, RoundedCornerShape(percent = 50)).padding(start = 14.dp, end = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        ReplayRing(
          Modifier.size(30.dp).onGloballyPositioned {
            ring = it.boundsInRoot()
            if (ReplayDoor.landing && ReplayDoor.source == "home") ReplayDoor.liveRing = ring
          }.graphicsLayer { alpha = if (ReplayDoor.away) 0f else 1f },
          c.text,
        )
        Text(
          "Replay",
          Modifier.padding(start = 8.dp).onGloballyPositioned {
            word = it.boundsInRoot()
            if (ReplayDoor.landing && ReplayDoor.source == "home") ReplayDoor.liveWord = word
          }.graphicsLayer { alpha = if (ReplayDoor.away) 0f else 1f },
          style = ReplayStyle(ReplayRowWord),
          color = c.text,
        )
      }
    }
  }
}

private fun rediscoverArtists(week: com.sh1vvy.daylight.core.WeekRecap) = week.topArtists.filter { it.second >= 2 }.takeIf { it.size >= 3 }

private fun rediscoverSongs(week: com.sh1vvy.daylight.core.WeekRecap) = week.songs.filter { it.second >= 2 }.take(3).takeIf { it.size >= 3 }

private object RediscoverSeen {
  var done = false
}

/**
 * Big words with the art standing in front of their lower half: Bricolage at display size, in a
 * colour from [artwork], fading toward the bottom where [content] overlaps them. The colour (and a
 * readable colour to go on it) is handed to [content] for its badges.
 */
@Composable
private fun BigWords(words: String, artwork: String?, modifier: Modifier = Modifier, artTop: androidx.compose.ui.unit.Dp = 42.dp, content: @Composable (Color, Color) -> Unit) {
  val c = LocalDaylightColors.current
  val palette = rememberArtworkPalette(artwork)
  // The art's colour, made to read on the page as it is now: under the Daylight theme that page is
  // the sky, so as the hour turns the words go from the art's deep tone on a bright day to its glow
  // at night. Drawn toward the page's own ink only if that still isn't enough (3:1, large type).
  val target =
    remember(palette, c.background, c.text) {
      val start = if (c.dark) palette.glow else palette.tone
      val toward = if (c.dark) palette.ink else palette.deep
      (0..10).map { androidx.compose.ui.graphics.lerp(start, toward, it / 10f) }.firstOrNull { contrast(it, c.background) >= 3f }
        ?: (0..10).map { androidx.compose.ui.graphics.lerp(toward, c.text, it / 10f) }.first { it == c.text || contrast(it, c.background) >= 3f }
    }
  val colour by androidx.compose.animation.animateColorAsState(target, tween(450, easing = androidx.compose.animation.core.EaseOut), label = "big-words")
  val onColour = if (colour.luminance() > .4f) Color(0xFF14110F) else Color(0xFFFFF8F2)
  Box(modifier.fillMaxWidth()) {
    Text(
      words,
      Modifier.fillMaxWidth(),
      style = TextStyle(
        fontFamily = AccentFont,
        fontSize = 76.sp,
        lineHeight = 76.sp,
        letterSpacing = (-2).sp,
        textAlign = TextAlign.Center,
        brush = Brush.verticalGradient(0f to colour, .35f to colour, .9f to colour.copy(alpha = 0f)),
      ),
      maxLines = 1,
      softWrap = false,
    )
    // The art stands over the words' lower half, so they read as a backdrop more than a heading.
    // [artTop] is where it starts: lower for words without tall letters, which have less to show.
    Box(Modifier.padding(top = artTop)) { content(colour, onColour) }
  }
}
