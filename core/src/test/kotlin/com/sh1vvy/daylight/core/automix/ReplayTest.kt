// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core.automix

import java.io.File
import kotlin.test.Test

/**
 * Replays plans from analyses pulled off a phone (`cache/automix/`), for tuning. Runs only with
 * AUTOMIX_REPLAY=<dir> and AUTOMIX_PAIR=<tail file>,<head file>,<outgoing ms>,<style>.
 */
class ReplayTest {
  @Test
  fun replay() {
    val dir = System.getenv("AUTOMIX_REPLAY") ?: return
    File(dir).listFiles().orEmpty().sortedBy { it.name }.forEach { f ->
      val a = SongAnalysis.decode(f.readBytes()) ?: return@forEach
      println("${f.name}: ${a.bpm}@${a.beatConfidence} beats=${a.beats.size} down=${a.downbeat} sound ${a.soundStartMs}..${a.soundEndMs} shape=${a.shapeMs} spoken=${a.spokenUntilMs} loud=${a.loudnessDb}")
    }
    val (t, h, ms, style) = System.getenv("AUTOMIX_PAIR")?.split(",") ?: return
    val tail = SongAnalysis.decode(File(dir, t).readBytes())
    val head = SongAnalysis.decode(File(dir, h).readBytes())
    val all = ArrayList<Pair<TransitionPlan, Float>>()
    val plan = planTransition(Outgoing(ms.toLong(), tail, null), Incoming(240_000, head, null), AutomixStyle.valueOf(style)) { p, c -> all += p to c }
    println("CHOSEN ${plan.describe()}")
    all.filter { it.first.beatMatched }.sortedBy { it.second }.take(5).forEach { println("beat ${"%.2f".format(it.second)} ${it.first.describe()}") }
    all.filter { !it.first.beatMatched }.sortedBy { it.second }.take(3).forEach { println("free ${"%.2f".format(it.second)} ${it.first.describe()}") }
  }
}
