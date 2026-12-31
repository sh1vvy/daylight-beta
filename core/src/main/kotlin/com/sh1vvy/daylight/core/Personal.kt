// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.pow

/**
 * How Home's picks lean on the play log, more as the log grows. With a day or two behind it Home
 * goes by the part of the day; from about three days, by the hour itself, recent plays counting
 * more and skips counting against; from a week, the day of the week too.
 */

/** Days the log has real plays on (here or in history brought in): how much Home has to learn from. */
fun listeningDays(listens: List<Listen>, zone: ZoneId): Int {
  val clock = LocalClock(zone)
  return listens.filter { it.hourKnown && it.track.isListening && !it.skipped }.mapTo(HashSet()) { clock.day(it.at) }.size
}

/**
 * The songs you reach for now, best first. Each listen counts by how near its hour is to this one
 * (within three hours either side), how recent it is (half as much every two weeks), whether it was
 * the same kind of day (weekday or weekend; with a week of log, the same weekday counts most), and
 * a skip counts against the song. With under three days of log, it's the part of the day, as
 * [songsFor].
 */
fun songsForNow(listens: List<Listen>, now: Long, zone: ZoneId, limit: Int = 40): List<Track> {
  val days = listeningDays(listens, zone)
  val at = Instant.ofEpochMilli(now).atZone(zone)
  if (days < 3) return songsFor(DayPart.of(at.hour), listens, zone, limit)
  val weekend = at.dayOfWeek == DayOfWeek.SATURDAY || at.dayOfWeek == DayOfWeek.SUNDAY
  val minuteOfDay = at.hour * 60 + at.minute
  val score = HashMap<String, Double>()
  val track = HashMap<String, Track>()
  val clock = LocalClock(zone)
  listens.forEach { l ->
    if (!l.hourKnown || !l.track.isPlayableMusic) return@forEach
    val gap = abs(clock.minuteOfDay(l.at) - minuteOfDay).let { minOf(it, 24 * 60 - it) }
    if (gap > 180) return@forEach
    var w = 1.0 - gap / 240.0
    w *= 0.5.pow((now - l.at).coerceAtLeast(0) / (14.0 * 24 * 60 * 60 * 1000))
    val weekday = clock.dayOfWeek(l.at)
    val sameKind = (weekday == DayOfWeek.SATURDAY || weekday == DayOfWeek.SUNDAY) == weekend
    w *= if (days >= 7 && weekday == at.dayOfWeek) 1.6 else if (sameKind) 1.2 else 0.8
    if (l.skipped) w *= -0.7
    score.merge(l.track.key, w, Double::plus)
    track.putIfAbsent(l.track.key, l.track)
  }
  return score.entries.filter { it.value > 0.05 }.sortedByDescending { it.value }.take(limit).map { track.getValue(it.key) }
}

/** What happened to one kind of Home suggestion: how often it was in front of you, and played. */
data class Taken(val shown: Double, val played: Double) {
  /** The share played, pulled toward a quarter while there's little to go on. */
  val rate: Double
    get() = (played + 1.0) / (shown + 4.0)
}

/** A suggestion's kind, from its id ("release:MPRE…" → "release"). */
fun suggestionKind(id: String): String = id.substringBefore(':')

/**
 * Home's suggestions reordered by what you've actually taken: each keeps most of its place in the
 * hour's own order, and a kind you play often moves up, one you never play moves down. Nothing
 * moves until enough has been shown to say ([minimumShown]); [pinned] ids keep their place.
 */
fun rankByTaste(ids: List<String>, taken: Map<String, Taken>, pinned: Set<String> = emptySet(), minimumShown: Double = 15.0): List<String> {
  if (taken.values.sumOf { it.shown } < minimumShown) return ids
  val free = ids.filterNot { it in pinned }
  val ranked = free.withIndex().sortedByDescending { (i, id) -> (taken[suggestionKind(id)] ?: Taken(0.0, 0.0)).rate - i * 0.05 }.map { it.value }
  val result = ArrayList<String>(ids.size)
  var next = 0
  ids.forEach { id -> result += if (id in pinned) id else ranked[next++] }
  return result
}

/** [order] as given by someone else (the language model), checked: only known ids, each once, the rest after in their own order. */
fun applyOrder(ids: List<String>, order: List<String>): List<String> {
  val known = ids.toSet()
  val chosen = order.filter { it in known }.distinct()
  return chosen + ids.filterNot { it in chosen }
}
