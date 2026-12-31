// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.lyrics

import com.sh1vvy.daylight.core.LyricLine
import com.sh1vvy.daylight.core.Lyrics
import com.sh1vvy.daylight.core.LyricsLookup
import com.sh1vvy.daylight.core.LyricsQuery
import com.sh1vvy.daylight.core.LyricsSource
import com.sh1vvy.daylight.core.LyricsTiming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Asks every source at once and settles as soon as waiting longer can't buy better lyrics. Word
 * timing beats line timing beats plain text; among equals, the source earlier in [sources] (more
 * trusted) wins. A slow or dead source never holds up the rest: once a word-timed answer is in,
 * more trusted sources get [wordGraceMs] to answer; a line-timed answer waits up to [lineWaitMs]
 * for word timing; plain text waits [plainWaitMs]. If nothing was found but a source couldn't be
 * reached, the answer is Failed (worth retrying), not Missing.
 */
class LyricsChain(
  private val sources: List<LyricsSource>,
  private val cache: LyricsCache = LyricsCache(),
  private val wordGraceMs: Long = 400,
  private val lineWaitMs: Long = 1_200,
  private val plainWaitMs: Long = 2_000,
) {
  suspend fun find(query: LyricsQuery): LyricsLookup {
    cache.get(query.key)?.let { return LyricsLookup.Found(it) }
    return cache.shared(query.key) { race(query) }
  }

  /** Already found for this song (no network). */
  fun cached(key: String): Lyrics? = cache.get(key)

  private suspend fun race(query: LyricsQuery): LyricsLookup = coroutineScope {
    val answers = Channel<Pair<Int, LyricsLookup>>(sources.size)
    val asks =
      sources.mapIndexed { index, source ->
        launch {
          val answer =
            try {
              source.find(query)
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              LyricsLookup.Failed
            }
          answers.send(index to answer)
        }
      }
    val results = arrayOfNulls<LyricsLookup>(sources.size)
    var received = 0
    // The best answer so far: best timing, then most trusted.
    fun best(): Pair<Int, Lyrics>? =
      results.withIndex()
        .mapNotNull { (i, r) -> (r as? LyricsLookup.Found)?.let { i to it.lyrics } }
        .minWithOrNull(compareBy({ it.second.timing.ordinal }, { it.first }))
    val expired = Channel<Unit>(Channel.CONFLATED)
    var timer: Job? = null
    var level: LyricsTiming? = null
    try {
      while (received < sources.size) {
        val lead = best()
        // Word timing from the most trusted source still waiting can't be beaten.
        if (lead != null && lead.second.timing == LyricsTiming.WORD && (0 until lead.first).all { results[it] != null }) break
        val stop =
          select {
            answers.onReceive { (index, answer) ->
              results[index] = answer
              received++
              val now = best()?.second?.timing
              if (now != null && now != level) {
                level = now
                timer?.cancel()
                expired.tryReceive()
                val wait = when (now) {
                  LyricsTiming.WORD -> wordGraceMs
                  LyricsTiming.LINE -> lineWaitMs
                  else -> plainWaitMs
                }
                timer = launch {
                  delay(wait)
                  expired.send(Unit)
                }
              }
              false
            }
            expired.onReceive { true }
          }
        if (stop) break
      }
    } finally {
      timer?.cancel()
      asks.forEach { it.cancel() }
    }
    best()?.let { LyricsLookup.Found(it.second.unshouted()) }
      ?: if (results.any { it == LyricsLookup.Failed } || received < sources.size) LyricsLookup.Failed else LyricsLookup.Missing
  }

  /** Drops cached lyrics for songs no longer near the queue. */
  fun retain(keys: Set<String>) = cache.retain(keys)
}

/**
 * Found lyrics only: a timeout or a missing answer never becomes a lasting negative. Bounded by
 * entries and by an estimate of memory; concurrent askers for one song share a single fetch.
 */
class LyricsCache(private val maxEntries: Int = 48, private val maxWeight: Int = 2 * 1024 * 1024) {
  private class Entry(val lyrics: Lyrics, val weight: Int)

  private class Gate(val mutex: Mutex = Mutex(), var users: Int = 0)

  private val entries = LinkedHashMap<String, Entry>(16, .75f, true)
  private val inFlight = mutableMapOf<String, Gate>()
  private var weight = 0

  @Synchronized fun get(key: String): Lyrics? = entries[key]?.lyrics

  @Synchronized fun weight() = weight

  @Synchronized fun size() = entries.size

  suspend fun shared(key: String, fetch: suspend () -> LyricsLookup): LyricsLookup {
    val gate = synchronized(this) { inFlight.getOrPut(key) { Gate() }.also { it.users++ } }
    return try {
      gate.mutex.withLock {
        get(key)?.let { LyricsLookup.Found(it) }
          ?: fetch().also { if (it is LyricsLookup.Found) put(key, it.lyrics) }
      }
    } finally {
      synchronized(this) { if (--gate.users == 0) inFlight.remove(key) }
    }
  }

  @Synchronized fun put(key: String, lyrics: Lyrics) {
    if (lyrics.lines.none { it.text.isNotBlank() }) return
    val entryWeight = lyrics.lines.sumOf(::lineWeight)
    if (entryWeight > maxWeight) return
    entries.remove(key)?.let { weight -= it.weight }
    entries[key] = Entry(lyrics, entryWeight)
    weight += entryWeight
    val oldest = entries.entries.iterator()
    while ((entries.size > maxEntries || weight > maxWeight) && oldest.hasNext()) {
      weight -= oldest.next().value.weight
      oldest.remove()
    }
  }

  @Synchronized fun retain(keys: Set<String>) {
    val iterator = entries.iterator()
    while (iterator.hasNext()) {
      val entry = iterator.next()
      if (entry.key !in keys) {
        weight -= entry.value.weight
        iterator.remove()
      }
    }
  }

  private fun lineWeight(line: LyricLine): Int =
    96 + line.text.length * 2 + line.words.sumOf { 48 + it.text.length * 2 } +
      (line.background?.let(::lineWeight) ?: 0)
}

/**
 * Some sheets arrive entirely in capitals (the artist's styling). Read as shouting, so they are
 * shown in sentence case; "I" and its contractions stay capitalised. Mixed-case sheets are untouched.
 */
fun Lyrics.unshouted(): Lyrics {
  var upper = 0
  var cased = 0
  for (line in lines) for (c in line.text) if (c.isLetter() && c.lowercaseChar() != c.uppercaseChar()) {
    cased++
    if (c.isUpperCase()) upper++
  }
  if (cased < 40 || upper < cased * .9) return this
  return copy(lines = lines.map { it.sentenceCase() })
}

private val pronoun = Regex("""\bi(?=$|[\s'’,.!?)\-])""")

private fun LyricLine.sentenceCase(): LyricLine {
  val lowered = text.lowercase()
  val first = lowered.indexOfFirst(Char::isLetter)
  fun fix(s: String, capitalizeAt: Int): String {
    val chars = s.replace(pronoun, "I").toCharArray()
    if (capitalizeAt in chars.indices) chars[capitalizeAt] = chars[capitalizeAt].uppercaseChar()
    return String(chars)
  }
  var seenLetter = false
  val newWords = words.map { word ->
    val w = word.text.lowercase()
    val at = if (!seenLetter) w.indexOfFirst(Char::isLetter) else -1
    if (at >= 0) seenLetter = true
    word.copy(text = fix(w, at))
  }
  return copy(text = fix(lowered, first), words = newWords, background = background?.sentenceCase())
}
