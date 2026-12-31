// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.lyrics

import com.sh1vvy.daylight.core.LyricLine
import com.sh1vvy.daylight.core.LyricWord
import com.sh1vvy.daylight.core.Lyrics
import com.sh1vvy.daylight.core.LyricsTiming
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** "3.484", "1:57.836", "1:02:03.4" or "12.5s" → milliseconds. */
internal fun ttmlTime(value: String?): Long? {
  val text = value?.trim()?.removeSuffix("s")?.takeIf(String::isNotEmpty) ?: return null
  val parts = text.split(':')
  if (parts.size > 3) return null
  var seconds = 0.0
  for (part in parts) seconds = seconds * 60 + (part.toDoubleOrNull() ?: return null)
  return (seconds * 1000).toLong().takeIf { it >= 0 }
}

/**
 * Parses Apple-style TTML: `<p>` lines of `<span>` words (adjacent spans with no whitespace between
 * are syllables of one word), `ttm:role="x-bg"` backing vocals, and `ttm:agent` singers.
 */
object TtmlLyrics {
  fun parse(xml: String, source: String): Lyrics? {
    // Lyrics documents never need a DTD; refusing one rules out entity expansion entirely.
    if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true))
      return null
    val factory =
      DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        isExpandEntityReferences = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
      }
    val document =
      runCatching { factory.newDocumentBuilder().parse(InputSource(StringReader(xml))) }.getOrNull()
        ?: return null
    val root = document.documentElement
    val wordTimed =
      root.getAttribute("lrc:timing").equals("Word", ignoreCase = true) ||
        root.getAttribute("itunes:timing").equals("Word", ignoreCase = true)
    val paragraphs = root.getElementsByTagName("p")
    var firstAgent: String? = null
    val lines = buildList {
      for (i in 0 until paragraphs.length) {
        val p = paragraphs.item(i) as Element
        val agent = p.getAttribute("ttm:agent").ifBlank { null }
        if (firstAgent == null) firstAgent = agent
        line(p, alternate = agent != null && agent != firstAgent)?.let(::add)
      }
    }
    if (lines.isEmpty()) return null
    val writers =
      root.getElementsByTagName("songwriter").let { list ->
        (0 until list.length).mapNotNull { list.item(it).textContent?.trim()?.ifBlank { null } }
      }
    val timing = if (wordTimed && lines.any { it.words.isNotEmpty() }) LyricsTiming.WORD else LyricsTiming.LINE
    return Lyrics(lines, timing, source, writers)
  }

  private fun line(p: Element, alternate: Boolean): LyricLine? {
    val start = ttmlTime(p.getAttribute("begin")) ?: return null
    val end = ttmlTime(p.getAttribute("end")) ?: start
    val words = mutableListOf<LyricWord>()
    var background: LyricLine? = null
    var children = p.firstChild
    while (children != null) {
      val node = children
      when {
        node is Element && node.tagName == "span" && node.getAttribute("ttm:role") == "x-bg" ->
          background = backgroundLine(node)
        node is Element && node.tagName == "span" -> span(node)?.let(words::add)
        node.nodeType == Node.TEXT_NODE && node.textContent.isNotEmpty() && node.textContent.isBlank() ->
          words.lastIndex.takeIf { it >= 0 }?.let { words[it] = words[it].copy(space = true) }
      }
      children = node.nextSibling
    }
    val text =
      if (words.isEmpty()) p.ownText().trim()
      else words.joinToString("") { it.text + if (it.space) " " else "" }.trim()
    if (text.isBlank() && background == null) return null
    return LyricLine(text, start, end, words.fixTrailingSpace(), background, alternate)
  }

  private fun backgroundLine(container: Element): LyricLine? {
    val words = mutableListOf<LyricWord>()
    var child = container.firstChild
    while (child != null) {
      when {
        child is Element && child.tagName == "span" -> span(child)?.let(words::add)
        child.nodeType == Node.TEXT_NODE && child.textContent.isBlank() && child.textContent.isNotEmpty() ->
          words.lastIndex.takeIf { it >= 0 }?.let { words[it] = words[it].copy(space = true) }
      }
      child = child.nextSibling
    }
    if (words.isEmpty()) return null
    val text = words.joinToString("") { it.text + if (it.space) " " else "" }.trim()
    // Backing vocals are usually bracketed in the source; the renderer styles them instead.
    val clean = text.removeSurrounding("(", ")")
    val trimmed =
      if (clean != text)
        words.mapIndexed { i, w ->
          when (i) {
            0 -> w.copy(text = w.text.removePrefix("("))
            words.lastIndex -> w.copy(text = w.text.removeSuffix(")"))
            else -> w
          }
        }
      else words
    return LyricLine(clean, words.first().startMs, words.last().endMs, trimmed.fixTrailingSpace())
  }

  /** Words start without a following space; a whitespace text node after one sets it. */
  private fun span(node: Element): LyricWord? {
    val text = node.textContent ?: return null
    if (text.isBlank()) return null
    val start = ttmlTime(node.getAttribute("begin")) ?: return null
    val end = ttmlTime(node.getAttribute("end")) ?: start
    return LyricWord(text.trim(), start, end, space = false)
  }

  private fun List<LyricWord>.fixTrailingSpace() =
    if (isEmpty()) this else dropLast(1) + last().copy(space = false)

  private fun Element.ownText(): String = buildString {
    var child = firstChild
    while (child != null) {
      if (child.nodeType == Node.TEXT_NODE) append(child.textContent)
      child = child.nextSibling
    }
  }
}

/** LRC with optional enhanced word tags: `[01:02.30] <01:02.30> word <01:02.80> word`. */
object LrcLyrics {
  private val stamp = Regex("""\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)]""")
  private val wordStamp = Regex("""<(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)>""")

  private fun ms(minutes: String, seconds: String): Long =
    minutes.toLong() * 60_000 + (seconds.replace(':', '.').toDouble() * 1000).toLong()

  fun parse(lrc: String, source: String): Lyrics? {
    data class Raw(val start: Long, val body: String)
    val raw = mutableListOf<Raw>()
    for (row in lrc.lineSequence()) {
      val stamps = stamp.findAll(row).toList()
      if (stamps.isEmpty() || stamps.first().range.first != 0) continue
      val body = row.substring(stamps.last().range.last + 1).trim()
      for (s in stamps) raw += Raw(ms(s.groupValues[1], s.groupValues[2]), body)
    }
    if (raw.isEmpty()) return null
    raw.sortBy { it.start }
    var anyWords = false
    val lines =
      raw.mapIndexedNotNull { i, r ->
        val end = raw.getOrNull(i + 1)?.start ?: (r.start + 5_000)
        val words = words(r.body, end)
        if (words.isNotEmpty()) anyWords = true
        val text = if (words.isNotEmpty()) words.joinToString(" ") { it.text } else r.body
        // Empty timed rows are instrumental gaps; they only bound the previous line.
        if (text.isBlank()) null else LyricLine(text, r.start, end, words)
      }
    if (lines.isEmpty()) return null
    return Lyrics(lines, if (anyWords) LyricsTiming.WORD else LyricsTiming.LINE, source)
  }

  private fun words(body: String, lineEnd: Long): List<LyricWord> {
    val marks = wordStamp.findAll(body).toList()
    if (marks.isEmpty()) return emptyList()
    return marks.mapIndexedNotNull { i, m ->
      val text = body.substring(m.range.last + 1, marks.getOrNull(i + 1)?.range?.first ?: body.length).trim()
      if (text.isEmpty()) return@mapIndexedNotNull null
      val start = ms(m.groupValues[1], m.groupValues[2])
      val next = marks.getOrNull(i + 1)?.let { ms(it.groupValues[1], it.groupValues[2]) } ?: lineEnd
      LyricWord(text, start, next, space = i < marks.lastIndex)
    }
  }

  /** Untimed text: one line per row, blank rows dropped. */
  fun plain(text: String, source: String): Lyrics? {
    val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).map { LyricLine(it, 0, 0) }.toList()
    return if (lines.isEmpty()) null else Lyrics(lines, LyricsTiming.NONE, source)
  }
}

/**
 * KuGou KRC: `[lineStart,lineDuration]<offset,duration,0>word…`, word offsets relative to the line.
 * Spaces arrive as their own timed tokens. Leading credit rows ("作词：…", "Lyrics by：…") and the
 * "Title - Artist" banner are dropped.
 */
object KrcLyrics {
  private val lineHead = Regex("""^\[(\d+),(\d+)]""")
  private val token = Regex("""<(\d+),(\d+),\d+>([^<]*)""")

  fun parse(krc: String, source: String, title: String, artist: String): Lyrics? {
    val songTitle = LyricsMatch.coreTitle(title)
    // "Title - Artist", sometimes with the artist's name in another script appended.
    fun banner(text: String) = text.contains(" - ") && LyricsMatch.coreTitle(text.substringBefore(" - ")) == songTitle
    val lines =
      krc.lineSequence().mapNotNull { row ->
        val head = lineHead.find(row) ?: return@mapNotNull null
        val start = head.groupValues[1].toLong()
        val end = start + head.groupValues[2].toLong()
        val words = mutableListOf<LyricWord>()
        for (t in token.findAll(row.substring(head.range.last + 1))) {
          val text = t.groupValues[3]
          if (text.isBlank()) {
            words.lastIndex.takeIf { it >= 0 }?.let { words[it] = words[it].copy(space = true) }
            continue
          }
          val wordStart = start + t.groupValues[1].toLong()
          // Some sheets send spaces as their own tokens, others attach them to the word.
          words += LyricWord(text.trim(), wordStart, wordStart + t.groupValues[2].toLong(), space = text.last().isWhitespace())
        }
        if (words.isEmpty()) return@mapNotNull null
        val text = words.joinToString("") { it.text + if (it.space) " " else "" }.trim()
        LyricLine(text, start, end, words.dropLast(1) + words.last().copy(space = false))
      }
        .toList()
    val firstLyric =
      lines.indexOfFirst { line ->
        !line.text.contains('：') && !banner(line.text)
      }
    if (firstLyric < 0) return null
    val kept = lines.drop(firstLyric).filterNot { it.text.contains('：') }
    return if (kept.isEmpty()) null else Lyrics(kept, LyricsTiming.WORD, source)
  }
}
