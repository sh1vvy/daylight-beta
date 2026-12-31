// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.lyrics

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

class LyricsTest {
  // Invented words in the shape of an Apple document: syllables, a backing vocal, a duet line.
  private val ttml =
    """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:lrc="x" xmlns:ttm="y" lrc:timing="Word">""" +
      """<head><metadata><ttm:agent xml:id="v1"/><ttm:agent xml:id="v2"/>""" +
      """<songwriters><songwriter>Ada Lane</songwriter><songwriter>Bo Rhee</songwriter></songwriters></metadata></head>""" +
      """<body><div>""" +
      """<p begin="1.000" end="2.500" ttm:agent="v1"><span begin="1.000" end="1.400">Sum</span><span begin="1.400" end="1.800">mer</span> <span begin="1.800" end="2.500">light</span></p>""" +
      """<p begin="1:02.000" end="1:04.000" ttm:agent="v1"><span begin="1:02.000" end="1:03.000">Hold</span> <span begin="1:03.000" end="1:03.500">on</span> <span ttm:role="x-bg"><span begin="1:03.500" end="1:03.800">(oh,</span> <span begin="1:03.800" end="1:04.000">oh)</span></span></p>""" +
      """<p begin="1:05.000" end="1:06.000" ttm:agent="v2"><span begin="1:05.000" end="1:06.000">Answer</span></p>""" +
      """</div></body></tt>"""

  @Test
  fun ttmlKeepsSyllablesBackingVocalsSingersAndWriters() {
    val lyrics = assertNotNull(TtmlLyrics.parse(ttml, "Apple Music"))
    assertEquals(LyricsTiming.WORD, lyrics.timing)
    assertEquals(listOf("Ada Lane", "Bo Rhee"), lyrics.writers)
    val (first, second, third) = lyrics.lines
    assertEquals("Summer light", first.text)
    assertEquals(listOf(false, true, false), first.words.map { it.space })
    assertEquals(1_000L to 2_500L, first.startMs to first.endMs)
    assertEquals("Hold on", second.text)
    assertEquals("oh, oh", second.background?.text)
    assertEquals(63_500L, second.background?.startMs)
    assertFalse(second.alternate)
    assertTrue(third.alternate)
  }

  @Test
  fun ttmlWithADoctypeIsRefused() {
    assertNull(TtmlLyrics.parse("<!DOCTYPE tt [<!ENTITY x \"y\">]>$ttml", "Apple Music"))
    assertNull(TtmlLyrics.parse("not xml", "Apple Music"))
  }

  @Test
  fun timesAcceptSecondsMinutesAndHours() {
    assertEquals(3_484L, ttmlTime("3.484"))
    assertEquals(117_836L, ttmlTime("1:57.836"))
    assertEquals(3_723_400L, ttmlTime("1:02:03.4"))
    assertEquals(12_500L, ttmlTime("12.5s"))
    assertNull(ttmlTime("soon"))
  }

  @Test
  fun lrcLinesEndWhereTheNextBeginsAndGapsAreDropped() {
    val lyrics = assertNotNull(LrcLyrics.parse("[ar:x]\n[00:01.00] One\n[00:03.50]\n[00:04.25][00:20.00] Two\n", "LRCLIB"))
    assertEquals(LyricsTiming.LINE, lyrics.timing)
    assertEquals(listOf("One", "Two", "Two"), lyrics.lines.map { it.text })
    assertEquals(3_500L, lyrics.lines[0].endMs)
    assertEquals(listOf(4_250L, 20_000L), lyrics.lines.drop(1).map { it.startMs })
  }

  @Test
  fun enhancedLrcBecomesWordTimed() {
    val lyrics = assertNotNull(LrcLyrics.parse("[00:01.00] <00:01.00> One <00:01.50> two\n[00:03.00] Next", "LRCLIB"))
    assertEquals(LyricsTiming.WORD, lyrics.timing)
    assertEquals(listOf("One", "two"), lyrics.lines[0].words.map { it.text })
    assertEquals(1_500L to 3_000L, lyrics.lines[0].words[1].let { it.startMs to it.endMs })
  }

  @Test
  fun titlesMatchAcrossCatalogueDecorationsButNotAcrossVersions() {
    assertTrue(LyricsMatch.sameSong("Tum Hi Ho", "Arijit Singh", 262_000, "Tum Hi Ho (From \"Aashiqui 2\")", "Arijit Singh", 262_000))
    assertTrue(LyricsMatch.sameSong("Kesariya", "Arijit Singh", 268_000, "Kesariya (From \"Brahmastra\")", "Pritam, Arijit Singh, Amitabh Bhattacharya", 268_500))
    assertTrue(LyricsMatch.sameSong("Café", "Beyoncé & JAY-Z", 200_000, "Cafe (feat. Someone)", "Beyonce", 201_000))
    assertFalse(LyricsMatch.sameSong("Tum Hi Ho", "Arijit Singh", 262_000, "Tum Hi Ho (Remix)", "Arijit Singh", 262_000))
    assertFalse(LyricsMatch.sameSong("Tum Hi Ho", "Arijit Singh", 262_000, "Tum Hi Ho", "Arijit Singh", 237_000))
    assertFalse(LyricsMatch.sameSong("Tum Hi Ho", "Arijit Singh", 262_000, "Tum Hi Ho", "Someone Else", 262_000))
  }

  @Test
  fun appleSearchPrefersWordTimingAndOnlyTrustsItsMirrors() {
    val json =
      """{"results":[
        {"track_name":"Song","artist_name":"Ada","duration":200,"lyricsUrl":"https://lrc.red/s/A.ttml","timing_type":"line"},
        {"track_name":"Song","artist_name":"Ada","duration":201,"lyricsUrl":"https://lrc.red/s/B.ttml","timing_type":"word"},
        {"track_name":"Song","artist_name":"Ada","duration":200,"lyricsUrl":"https://evil.example/s/C.ttml","timing_type":"word"},
        {"track_name":"Song (Live)","artist_name":"Ada","duration":200,"lyricsUrl":"https://lrc.red/s/D.ttml","timing_type":"word"}
      ]}"""
    val apple = AppleLyrics()
    val hits = apple.parseHits(json)
    assertEquals(3, hits.size)
    val best = apple.best(hits, LyricsQuery("k", "id", "Song", "Ada", null, 200_000))
    assertEquals("https://lrc.red/s/B.ttml", best?.url)
  }

  private class Fake(override val name: String, val answer: LyricsLookup, val after: Long = 10) : LyricsSource {
    var calls = 0

    override suspend fun find(query: LyricsQuery): LyricsLookup {
      calls++
      delay(after)
      return answer
    }
  }

  private val query = LyricsQuery("youtube:x", "x", "Song", "Ada", null, 200_000)
  private val found = LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1)), LyricsTiming.LINE, "B"))

  @Test
  fun chainKeepsTheFirstFoundAndSharesOneFetch() = runTest {
    val a = Fake("A", LyricsLookup.Missing)
    val b = Fake("B", found)
    val c = Fake("C", LyricsLookup.Failed)
    val chain = LyricsChain(listOf(a, b, c))
    val results = List(3) { async { chain.find(query) } }.map { it.await() }
    assertTrue(results.all { it == found })
    assertEquals(1, b.calls)
    chain.find(query)
    assertEquals(1, b.calls, "found lyrics are cached")
  }

  @Test
  fun wordTimingFromALaterSourceBeatsLineTimingFromAnEarlierOne() = runTest {
    val line = LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1)), LyricsTiming.LINE, "A"))
    val word =
      LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1, listOf(LyricWord("la", 0, 1)))), LyricsTiming.WORD, "C"))
    val chain = LyricsChain(listOf(Fake("A", line), Fake("B", LyricsLookup.Failed), Fake("C", word)))
    assertEquals("C", (chain.find(query) as LyricsLookup.Found).lyrics.source)
    val noWords = LyricsChain(listOf(Fake("P", LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 0)), LyricsTiming.NONE, "P"))), Fake("A", line)))
    assertEquals("A", (noWords.find(query) as LyricsLookup.Found).lyrics.source)
  }

  @Test
  fun allCapsSheetsBecomeSentenceCaseButMixedCaseIsKept() {
    val shouting =
      Lyrics(
        listOf(
          LyricLine("I WANT YOU TO STAY, I'M HERE", 0, 1, listOf(LyricWord("I", 0, 1), LyricWord("WANT", 0, 1))),
          LyricLine("TILL I ROT AWAY, DEAD AND BURIED IN THE NIGHT", 1, 2, background = LyricLine("OH, OH", 1, 2)),
        ),
        LyricsTiming.WORD,
        "Apple Music",
      )
    val calm = shouting.unshouted()
    assertEquals("I want you to stay, I'm here", calm.lines[0].text)
    assertEquals(listOf("I", "want"), calm.lines[0].words.map { it.text })
    assertEquals("Till I rot away, dead and buried in the night", calm.lines[1].text)
    assertEquals("Oh, oh", calm.lines[1].background?.text)
    val mixed = Lyrics(listOf(LyricLine("Hello from NEW YORK, it is late and I am awake", 0, 1)), LyricsTiming.LINE, "x")
    assertSame(mixed, mixed.unshouted())
  }

  @Test
  fun krcDropsCreditsAndKeepsWordTiming() {
    val krc =
      "[ti:Song]\n[0,2000]<0,500,0>Song<500,100,0> <600,500,0>-<1100,100,0> <1200,800,0>Ada (阿达)\n" +
        "[2000,2000]<0,500,0>Lyrics<500,100,0> <600,400,0>by：Ada\n" +
        "[5000,1500]<0,400,0>Sum<400,300,0>mer <800,700,0>light\n"
    val lyrics = assertNotNull(KrcLyrics.parse(krc, "KuGou", "Song", "Ada"))
    assertEquals(listOf("Summer light"), lyrics.lines.map { it.text })
    assertEquals(listOf(5_000L, 5_400L, 5_800L), lyrics.lines[0].words.map { it.startMs })
    assertEquals(listOf(false, true, false), lyrics.lines[0].words.map { it.space })
  }

  @Test
  fun kuGouDurationsInSecondsAreNormalised() {
    val json = """{"candidates":[{"id":"1","accesskey":"k","song":"cold/mess","singer":"Prateek Kuhad","duration":281},
      {"id":"2","accesskey":"k","song":"cold/mess","singer":"Prateek Kuhad","duration":219000}]}"""
    val kugou = KuGouLyrics()
    val list = kugou.candidates(json)
    assertEquals(listOf(281_000L, 219_000L), list.map { it.durationMs })
    assertEquals("1", kugou.best(list, LyricsQuery("k", "x", "cold/mess", "Prateek Kuhad", null, 281_000))?.id)
  }

  @Test
  fun anUnreachableSourceMakesTheAnswerRetryableAndIsNotCached() = runTest {
    val failing = Fake("A", LyricsLookup.Failed)
    val chain = LyricsChain(listOf(failing, Fake("B", LyricsLookup.Missing)))
    assertEquals(LyricsLookup.Failed, chain.find(query))
    chain.find(query)
    assertEquals(2, failing.calls)
    assertEquals(LyricsLookup.Missing, LyricsChain(listOf(Fake("A", LyricsLookup.Missing))).find(query))
  }

  @Test
  fun cacheIsBoundedAndRetainsOnlyTheQueueWindow() {
    val cache = LyricsCache(maxEntries = 2)
    val lyrics = Lyrics(listOf(LyricLine("la", 0, 1)), LyricsTiming.LINE, "B")
    cache.put("a", lyrics)
    cache.put("b", lyrics)
    cache.put("c", lyrics)
    assertNull(cache.get("a"))
    cache.retain(setOf("c"))
    assertEquals(1, cache.size())
    assertNotNull(cache.get("c"))
    cache.put("blank", Lyrics(listOf(LyricLine(" ", 0, 1)), LyricsTiming.LINE, "B"))
    assertNull(cache.get("blank"))
  }

  @Test
  fun nonLatinScriptIsDetected() {
    assertTrue(listOf(LyricLine("तुम ही हो", 0, 1)).needsRomanization())
    assertFalse(listOf(LyricLine("Tum hi ho", 0, 1)).needsRomanization())
  }

  @Test
  fun aSlowTrustedSourceDoesNotHoldUpWordTimingFromAnother() = runTest {
    val word =
      LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1, listOf(LyricWord("la", 0, 1)))), LyricsTiming.WORD, "B"))
    val chain = LyricsChain(listOf(Fake("A", LyricsLookup.Missing, after = 10_000), Fake("B", word, after = 50)))
    val start = testScheduler.currentTime
    assertEquals("B", (chain.find(query) as LyricsLookup.Found).lyrics.source)
    assertTrue(testScheduler.currentTime - start < 1_000, "settled after the word grace, not the slow source")
  }

  @Test
  fun lineTimingWaitsBrieflyForWordTimingThenSettles() = runTest {
    val line = LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1)), LyricsTiming.LINE, "A"))
    val word =
      LyricsLookup.Found(Lyrics(listOf(LyricLine("la", 0, 1, listOf(LyricWord("la", 0, 1)))), LyricsTiming.WORD, "C"))
    // Word timing arrives inside the wait: it wins.
    val soon = LyricsChain(listOf(Fake("A", line, after = 100), Fake("C", word, after = 800)))
    assertEquals("C", (soon.find(query) as LyricsLookup.Found).lyrics.source)
    // Too late: the line-timed answer is used without waiting it out.
    val late = LyricsChain(listOf(Fake("A", line, after = 100), Fake("C", word, after = 9_000)))
    val start = testScheduler.currentTime
    assertEquals("A", (late.find(query) as LyricsLookup.Found).lyrics.source)
    assertTrue(testScheduler.currentTime - start < 2_000)
  }
}
