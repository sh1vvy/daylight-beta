// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * What Daylight FM's host may say between two songs: plain facts, each true of the log. The line
 * is written from these and nothing else, then checked by [acceptLink] before it's spoken.
 */
data class LinkFacts(val lines: List<String>, val names: Set<String>) {
  val text: String
    get() = lines.joinToString("\n") { "- $it" }
}

fun clockPhrase(now: Long, zone: ZoneId): String {
  val at = Instant.ofEpochMilli(now).atZone(zone)
  val hour12 = (at.hour % 12).let { if (it == 0) 12 else it }
  val amPm = if (at.hour < 12) "am" else "pm"
  val min = at.minute.toString().padStart(2, '0')
  return "$hour12:$min $amPm"
}

fun linkFacts(
  outgoing: Track,
  incoming: Track,
  listens: List<Listen>,
  likes: List<Track>,
  now: Long,
  zone: ZoneId,
  extra: List<String> = emptyList(),
  earlier: List<Track> = emptyList(),
  comingUp: Track? = null,
  /** False on a shared station: one broadcast for everyone says nothing about anyone's listening. */
  personal: Boolean = true,
): LinkFacts {
  val at = Instant.ofEpochMilli(now).atZone(zone)
  val part = DayPart.of(at.hour)
  val day = at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
  val heard = listens.filter { it.track.isListening && !it.skipped }
  fun plays(t: Track) = heard.count { it.track.key == t.key }
  fun artistPlays(artist: String) = heard.count { it.track.leadArtist.equals(artist, ignoreCase = true) }
  val liked = likes.mapTo(HashSet(), Track::key)
  val lines = buildList {
    add("Now: $day ${if (part == DayPart.LATE) "late at night" else part.name.lowercase()}")
    add("Broadcast date: today")
    if (earlier.isNotEmpty()) {
      add("Played earlier in this set before \"${outgoing.title}\": " + earlier.joinToString(", ") { "\"${it.title}\" by ${it.artist}" })
    }
    add("Just played: \"${outgoing.title}\" by ${outgoing.artist}")
    add("Playing next: \"${incoming.title}\" by ${incoming.artist}")
    if (comingUp != null && comingUp.key != incoming.key && comingUp.key != outgoing.key) {
      add("Coming up in a few songs: \"${comingUp.title}\" by ${comingUp.artist}")
    }
    if (personal) {
      plays(outgoing).takeIf { it >= 2 }?.let { add("You have played \"${outgoing.title}\" $it times") }
      val next = plays(incoming)
      when {
        next >= 2 -> add("You have played \"${incoming.title}\" $next times")
        next == 0 && incoming.key !in liked -> add("\"${incoming.title}\" is new to you")
      }
      artistPlays(incoming.leadArtist).takeIf { it >= 3 }?.let { add("You have played ${incoming.leadArtist} $it times across your listening") }
      if (incoming.key in liked) add("\"${incoming.title}\" is one of your liked songs")
      if (heard.none { it.track.leadArtist.equals(incoming.leadArtist, ignoreCase = true) }) add("You have never played ${incoming.leadArtist} before")
    }
    addAll(extra)
  }
  val names = buildSet {
    for (t in earlier + listOfNotNull(outgoing, incoming, comingUp)) {
      add(t.title)
      add(t.artist)
      add(t.leadArtist)
      t.albumTitle?.let(::add)
    }
  }
  return LinkFacts(lines, names)
}

private val linkNumbers = Regex("""\d+(?:[.,:]\d+)?""")
private val linkWord = Regex("""[\p{L}\p{N}'’.&$-]+""")
// Words a host may capitalise that aren't names from the facts.
private val ordinary =
  setOf(
    "I", "I'm", "I’m", "I've", "I’ve", "I'll", "I’ll", "I'd", "I’d", "Daylight", "FM",
    "Radio", "Pop", "Hip", "Hop", "Local", "New", "Music", "Goat", "Chill", "Live", "Show",
    "Track", "Album", "Song", "Sound", "Beat", "Hits", "Single", "Record", "Records",
    "Tonight", "Afternoon", "Morning", "Evening", "Night", "Hour", "Hours", "Midnight",
    "Dial", "Set", "Mix", "Station", "First", "Light", "Open", "Sky", "Golden", "After",
    "Dark", "Small", "Breakfast", "Hook", "Release", "Day", "Early", "Bars", "Heavy",
    "Rotation", "Prime", "Time", "Late", "Sunday", "Classics", "Fresh", "Finds", "Spin",
    "Next", "Wave", "Shift", "City", "Town", "Square", "Homebound", "Lights", "Gold",
    "Vault", "Hall", "Fame", "Vinyl", "EP", "LP", "DJ", "UK", "US", "TV", "AM", "PM",
    "Cut", "Cuts", "Drop", "Drops", "Intro", "Outro", "Chorus", "Verse", "Bridge",
    "Remix", "Version", "Acoustic", "Indie", "Rock", "Soul", "Jazz", "Dance", "Club", "Electronic", "Rap", "R&B",
    "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday",
    "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
  )

// Comparisons that turn a fact into a claim; a line may only make one the facts already make.
private val claims =
  listOf("than anyone", "than anything", "than any ", "than ever", "more than", "favourite", "favorite", "of all time", "always", "every time", "number one", "this week", "lately", "today")

/**
 * Claims a line may make only when a fact backs them: what's said on the left needs one of the
 * words on the right somewhere in the facts. An empty right side is never true of Daylight FM (no
 * studio, no listeners phoning in, no promises about the sound). Names are taken out first, so a
 * song called "Cloud" isn't weather.
 */
private val licensed: List<Pair<Regex, List<String>>> =
  listOf(
    Regex("""\bnew (release|single|drop)|just (dropped|released|came out)|\bbrand[- ]new|fresh (drop|release|single)|\bout now\b|\breleased\b|\bdropped\b""") to listOf("new release", "released", "out on"),
    Regex("""\bcharts?\b|charting|climbing|trending|\btop (ten|10|40|100)\b|number one|biggest (song|hit)s?|\bsmash\b""") to listOf("chart", "most played", "trending"),
    Regex("""\bnews\b|headline|\breported\b|\bannounced\b""") to listOf("headline"),
    Regex("""weather|°|degrees|\braining\b|\bsunny\b|\bcloudy\b|\bstorm""") to listOf("weather"),
    Regex("""lossless|hi-?fi|fidelity|commercial|ad-free|24/7|non-?stop|live from|\bstudio\b|airwaves|\brequest(ed|s)?\b|dedicat|\blisteners\b|\beveryone\b|\bcallers?\b|phone lines""") to emptyList(),
  )

private val numberWords =
  mapOf("two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
    "eleven" to "11", "twelve" to "12", "fifteen" to "15", "twenty" to "20", "thirty" to "30", "forty" to "40", "fifty" to "50", "hundred" to "100")

/**
 * A count said about liking or playing must be that count of that thing: "liked four times" needs
 * a fact that something was liked 4 times, not one that it was played 4 times. Numbers as words
 * are read as numbers.
 */
private fun countsHold(words: List<String>, facts: LinkFacts): Boolean {
  val plain = words.map { it.lowercase().trim { c -> !c.isLetterOrDigit() } }
  val factLines = facts.lines.map(String::lowercase)
  for ((i, word) in plain.withIndex()) {
    val n = numberWords[word] ?: word.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: continue
    val near = plain.subList(maxOf(0, i - 5), minOf(plain.size, i + 6))
    val kind =
      when {
        near.any { it.startsWith("like") } -> "liked"
        near.any { it == "times" || it.startsWith("play") || it == "heard" || it == "spins" || it == "plays" } -> "played"
        else -> continue
      }
    if (factLines.none { line -> kind in line && Regex("""\b$n\b""").containsMatchIn(line) }) return false
  }
  return true
}

/**
 * The line, tidied, if it can be spoken: a short sentence or two, no exclamations or emoji, every
 * number one of the facts' numbers, and every capitalised word inside a sentence part of a name
 * the facts give (so it can't bring in an artist or song that isn't there). Null otherwise.
 */
fun acceptLink(raw: String?, facts: LinkFacts, excited: Boolean = false): String? {
  val line = raw?.trim()?.lines()?.filter(String::isNotBlank)?.joinToString(" ")?.trim()?.trim('"', '“', '”', '*', '`')?.trim() ?: return null
  val clean = line.replace("**", "").replace("*", "").replace("`", "")
  val words = clean.split(Regex("\\s+"))
  // Up to 85 words: a chatty link built around a two-fer, a song's background, weather, or a moment runs longer.
  if (words.size !in 3..85) return null
  // A hyped host may raise their voice, once. Degree symbol '°' is allowed for live weather checks.
  if ((if (excited) clean.count { it == '!' } > 1 else '!' in clean) || '#' in clean || clean.any { it != '°' && Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) return null
  val lower = clean.lowercase()
  val factsLower = facts.text.lowercase()
  if (claims.any { it in lower && it !in factsLower }) return null
  val unnamed = facts.names.sortedByDescending { it.length }.fold(lower) { text, name -> if (name.length >= 3) text.replace(name.lowercase(), " ") else text }
  if (licensed.any { (said, backing) -> said.containsMatchIn(unnamed) && backing.none { it in factsLower } }) return null
  if (!countsHold(words, facts)) return null
  val thirdPerson = listOf("to them", "for them", "they have", "they haven't", "they first", "their listening", "their library", "their liked", "they've", "they’ve", "their play")
  if (thirdPerson.any { it in lower }) return null
  val known = linkNumbers.findAll(facts.text).flatMap { sequenceOf(it.value) + it.value.split(':', '.', ',') }.toSet()
  if (linkNumbers.findAll(clean).any { it.value !in known }) return null
  val nameWords = facts.names.flatMap { name -> linkWord.findAll(name).map { it.value.trimEnd('.').removeSuffix("'s").removeSuffix("’s").lowercase() } }.toSet()
  var sentenceStart = true
  for (token in words) {
    // Trailing stops belong to the sentence and a possessive to the name ("Swift's." is "Swift").
    val word = linkWord.find(token)?.value?.trimEnd('.')?.removeSuffix("'s")?.removeSuffix("’s")?.takeIf(String::isNotEmpty)
    if (word != null && word.first().isUpperCase() && !sentenceStart && word !in ordinary && word.lowercase() !in nameWords) return null
    if (word != null) sentenceStart = false
    if (token.trimEnd('"', '”', '’', ')').lastOrNull() in setOf('.', '?', '!', '…', ':', ';', '—', '–', '-')) sentenceStart = true
  }
  return if (clean.last() in ".?…!") clean else "$clean."
}

/** Why the host speaks at a change. */
enum class LinkReason {
  START,
  DAY_PART,
  INTO_NEW,
  BACK_TO_KNOWN,
  TURN,
}

/**
 * When the host speaks, like a presenter rather than a timer: as the station starts, when the day
 * moves on, when the music turns from songs they know to something new (or back), and otherwise
 * after [every] songs (picked from the station's [Host.every] after each link). [songs]: songs played
 * since the last link, counting the one that's ending. Never within [least] songs of the last link
 * (at two changes running only for a host whose [Host.least] is one).
 */
fun linkReason(songs: Int, every: Int, started: Boolean, partChanged: Boolean, outgoingKnown: Boolean, incomingKnown: Boolean, least: Int = 2): LinkReason? =
  when {
    started -> LinkReason.START
    songs < least -> null
    partChanged -> LinkReason.DAY_PART
    songs >= 3 && outgoingKnown && !incomingKnown -> LinkReason.INTO_NEW
    songs >= 3 && !outgoingKnown && incomingKnown -> LinkReason.BACK_TO_KNOWN
    songs >= every -> LinkReason.TURN
    else -> null
  }

/**
 * At a change with no link: whether it gets a quick filler (the station's name or line). Only
 * after [silent] changes in a row with nothing said reach the host's [Host.fillerAfter], and then
 * by [Host.fillerChance], so fillers don't come like clockwork. [roll] is in 0..1.
 */
fun fillerDue(silent: Int, host: Host, roll: Float): Boolean = silent >= host.fillerAfter && roll < host.fillerChance

/**
 * On a shared station, the same filler on every phone: whether the change from [from] to [to]
 * (track keys) gets one, and which of [count], from the pair itself rather than chance. Null: none.
 */
fun sharedFiller(from: String, to: String, host: Host, count: Int): Int? {
  val seed = java.util.Random("$from>$to".hashCode().toLong())
  return if (count > 0 && seed.nextFloat() < host.fillerChance) seed.nextInt(count) else null
}

/**
 * The top of the hour a song starting at [nextStartsAt] sits on, if it starts within [windowMs] of
 * one (either side): that change is where the station gives its ID with the time, as radio does.
 */
fun hourMark(nextStartsAt: Long, zone: ZoneId, windowMs: Long = 4 * 60_000L): Long? {
  val near = Instant.ofEpochMilli(nextStartsAt + windowMs).atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS).toInstant().toEpochMilli()
  return near.takeIf { kotlin.math.abs(nextStartsAt - it) <= windowMs }
}

/** The hour as said on air: "nine o'clock", "midnight", "noon". */
fun hourWords(at: Long, zone: ZoneId): String {
  val hour = Instant.ofEpochMilli(at).atZone(zone).hour
  val words = listOf("twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven")
  return when (hour) {
    0 -> "midnight"
    12 -> "noon"
    else -> "${words[hour % 12]} o'clock"
  }
}

/** Played (and not skipped) or liked. */
fun knownTo(track: Track, listens: List<Listen>, likes: List<Track>): Boolean =
  likes.any { it.key == track.key } || listens.any { it.track.key == track.key && !it.skipped }

/** The reason as a fact the host may mention; null when it's just a turn. */
fun reasonFact(reason: LinkReason, part: DayPart): String? =
  when (reason) {
    LinkReason.START -> "The station has just started"
    LinkReason.DAY_PART -> "The station is moving into the ${if (part == DayPart.LATE) "late night" else part.name.lowercase()}"
    else -> null
  }

/**
 * What the host may say as the station opens: the moment, which station this is, and the song it
 * starts with (with the same counts as a link). Checked by [acceptLink] like any other line.
 */
fun greetingFacts(first: Track, listens: List<Listen>, likes: List<Track>, now: Long, zone: ZoneId, station: String): LinkFacts {
  val at = Instant.ofEpochMilli(now).atZone(zone)
  val part = DayPart.of(at.hour)
  val day = at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
  val heard = listens.filter { it.track.isListening && !it.skipped }
  val plays = heard.count { it.track.key == first.key }
  val artistPlays = heard.count { it.track.leadArtist.equals(first.leadArtist, ignoreCase = true) }
  val lines = buildList {
    add("Now: $day ${if (part == DayPart.LATE) "late at night" else part.name.lowercase()}")
    add("Broadcast date: today")
    add("This station: $station")
    add("Starting with: \"${first.title}\" by ${first.artist}")
    when {
      plays >= 2 -> add("You have played \"${first.title}\" $plays times")
      plays == 0 && likes.none { it.key == first.key } -> add("\"${first.title}\" is new to you")
    }
    if (artistPlays >= 3) add("You have played ${first.leadArtist} $artistPlays times across your listening")
    if (likes.any { it.key == first.key }) add("\"${first.title}\" is one of your liked songs")
  }
  return LinkFacts(lines, setOf(first.title, first.artist, first.leadArtist, station) + listOfNotNull(first.albumTitle))
}

private val MILESTONES = setOf(10, 25, 50, 100, 150, 200, 250, 300, 400, 500, 750, 1000)

/**
 * Moments from someone's own listening worth a sentence at a change, each a plain fact with its
 * exact numbers, rarest first: a play milestone on the song that just finished, the anniversary of
 * the day they first played either song, a song coming back after three months or more away.
 * Empty most of the time, as it should be.
 */
fun listeningMoments(outgoing: Track, incoming: Track, listens: List<Listen>, now: Long, zone: ZoneId): List<String> {
  val heard = listens.filter { !it.skipped && it.track.isListening }
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val day = 24L * 60 * 60 * 1000
  fun of(t: Track) = heard.filter { it.track.key == t.key }
  return buildList {
    val outPlays = of(outgoing).size
    if (outPlays in MILESTONES) add("That was your play number $outPlays of \"${outgoing.title}\"")
    for (t in listOf(outgoing, incoming)) {
      val first = of(t).minOfOrNull { it.at }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: continue
      val years = today.year - first.year
      if (years >= 1 && first.monthValue == today.monthValue && first.dayOfMonth == today.dayOfMonth)
        add("You first played \"${t.title}\" $years year${if (years == 1) "" else "s"} ago today")
    }
    // The next song hasn't started, so its latest listen really is the last time they heard it.
    of(incoming).maxOfOrNull { it.at }?.let { last ->
      val months = ((now - last) / (30 * day)).toInt()
      if (months >= 3) add("You haven't played \"${incoming.title}\" in $months months")
    }
  }
}

/** [facts] with a passage it may draw on (a song's background): its names and numbers become allowed. */
fun LinkFacts.withSource(label: String, text: String): LinkFacts {
  val names = Regex("""\b\p{Lu}[\p{L}\p{N}'’.&-]*""").findAll(text).map { it.value.trimEnd('.') }.toSet()
  return LinkFacts(lines + "$label: $text", this.names + names)
}

/** [facts] plus plain lines (a moment, a tip) that bring no new names. */
fun LinkFacts.with(vararg more: String): LinkFacts = LinkFacts(lines + more, names)
