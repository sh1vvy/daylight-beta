// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.addons

import com.sh1vvy.daylight.addons.AddonFailure.Kind
import kotlin.test.*
import kotlin.time.measureTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test

// Real time throughout: the engine's timeouts race native code, which virtual time can't see.
class QuickJsAddonEngineTest {
  private class FakeHost(private val requestDelayMs: Long = 0) : AddonHost {
    val requests = mutableListOf<String>()
    val stored = mutableMapOf<String, String>()
    val logs = mutableListOf<String>()

    override suspend fun request(request: String): String {
      requests += request
      delay(requestDelayMs)
      return """{"status":200,"headers":{},"body":"pong"}"""
    }

    override suspend fun read(key: String) = stored[key]

    override suspend fun write(key: String, value: String?) {
      if (value == null) stored.remove(key) else stored[key] = value
    }

    override suspend fun credential(name: String) = if (name == "token") "secret" else null

    override fun log(message: String) {
      logs += message
    }
  }

  private fun addon(match: String, stream: String = "async () => null", before: String = "") =
    "$before\ndaylight.register({ match: $match, stream: $stream });"

  private fun failure(block: suspend () -> Unit): AddonFailure =
    assertFailsWith<AddonFailure> { runBlocking { block() } }

  @Test
  fun answersAsJson() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        addon("async (q) => ({ id: q.title.toUpperCase(), seconds: q.durationMs / 1000 })"),
        FakeHost(),
      )
    assertEquals(
      """{"id":"HELLO","seconds":200}""",
      engine.call("match", """{"title":"hello","durationMs":200000}""", 1_000),
    )
    engine.close()
  }

  @Test
  fun nothingAnswersAsNull() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => undefined"), FakeHost())
    assertEquals("null", engine.call("match", "{}", 1_000))
    assertEquals("null", engine.call("stream", "{}", 1_000))
    engine.close()
  }

  @Test
  fun reachesTheHostOnlyThroughDaylight() = runBlocking {
    val host = FakeHost()
    val engine =
      QuickJsAddonEngine.load(
        addon(
          """async () => {
            const answer = await daylight.http.request({ url: "https://music.test/a", method: "GET" });
            await daylight.storage.set("seen", 1);
            console.log("token", await daylight.credential("token"));
            return { body: answer.body, seen: await daylight.storage.get("seen"), missing: await daylight.credential("other") };
          }"""
        ),
        host,
      )
    assertEquals(
      """{"body":"pong","seen":"1","missing":null}""",
      engine.call("match", "{}", 1_000),
    )
    assertEquals(listOf("""{"url":"https://music.test/a","method":"GET"}"""), host.requests)
    assertEquals(mapOf("seen" to "1"), host.stored)
    assertEquals(listOf("token secret"), host.logs)
    engine.close()
  }

  @Test
  fun keepsItsStateBetweenCalls() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => ++count", before = "let count = 0;"), FakeHost())
    assertEquals("1", engine.call("match", "{}", 1_000))
    assertEquals("2", engine.call("match", "{}", 1_000))
    engine.close()
  }

  @Test
  fun hasNoWayOutOfTheSandbox() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        addon(
          """async () => {
            const names = ["std", "os", "require", "process", "setTimeout", "fetch", "XMLHttpRequest"];
            const open = names
              .filter((name) => typeof globalThis[name] !== "undefined")
              .concat(Object.getOwnPropertyNames(globalThis).filter((name) => name.startsWith("__host")));
            let imported = "refused";
            try { await import("os"); imported = "imported"; } catch (e) {}
            return { open, imported };
          }""",
          before = "try { globalThis.daylight = null; } catch (e) {}",
        ),
        FakeHost(),
      )
    assertEquals("""{"open":[],"imported":"refused"}""", engine.call("match", "{}", 1_000))
    engine.close()
  }

  @Test
  fun stopsARunawayLoopAndStaysUsable() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => 'ok'", "async () => { while (true) {} }"), FakeHost())
    lateinit var stopped: AddonFailure
    val took = measureTime { stopped = failure { engine.call("stream", "{}", 300) } }
    assertEquals(Kind.TIMEOUT, stopped.kind)
    assertTrue(took.inWholeMilliseconds < 2_000, "took $took")
    assertEquals("\"ok\"", engine.call("match", "{}", 1_000))
    engine.close()
  }

  @Test
  fun waitingOnTheHostCountsTowardTheTimeout() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        addon("async () => (await daylight.http.request({ url: 'https://music.test' })).body"),
        FakeHost(requestDelayMs = 5_000),
      )
    assertEquals(Kind.TIMEOUT, failure { engine.call("match", "{}", 300) }.kind)
    engine.close()
  }

  @Test
  fun runningOutOfMemoryClosesTheRuntime() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        addon("async () => { const all = []; while (true) all.push(new Array(10000).fill(1)); }"),
        FakeHost(),
        AddonLimits(memoryBytes = 8L * 1024 * 1024),
      )
    assertEquals(Kind.MEMORY, failure { engine.call("match", "{}", 5_000) }.kind)
    assertEquals(Kind.CLOSED, failure { engine.call("match", "{}", 1_000) }.kind)
  }

  @Test
  fun deepRecursionFailsAsAScriptError() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => { const f = (n) => f(n + 1) + 1; return f(0); }"), FakeHost())
    assertEquals(Kind.SCRIPT, failure { engine.call("match", "{}", 5_000) }.kind)
    engine.close()
  }

  @Test
  fun reportsWhatTheScriptThrew() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => { throw new Error('no such song'); }"), FakeHost())
    val thrown = failure { engine.call("match", "{}", 1_000) }
    assertEquals(Kind.SCRIPT, thrown.kind)
    assertContains(thrown.message.orEmpty(), "no such song")
    engine.close()
  }

  @Test
  fun aScriptThatNeverRegistersIsRefused() {
    assertEquals(Kind.CONTRACT, failure { QuickJsAddonEngine.load("const nothing = 1;", FakeHost()) }.kind)
    assertEquals(
      Kind.SCRIPT,
      failure { QuickJsAddonEngine.load("daylight.register({ match: async () => null });", FakeHost()) }.kind,
    )
  }

  @Test
  fun aScriptThatNeverFinishesLoadingIsStopped() {
    assertEquals(
      Kind.TIMEOUT,
      failure { QuickJsAddonEngine.load("while (true) {}", FakeHost(), AddonLimits(loadMs = 300)) }.kind,
    )
  }

  @Test
  fun answersOnlyMatchAndStream() = runBlocking {
    val engine = QuickJsAddonEngine.load(addon("async () => null"), FakeHost())
    assertFailsWith<IllegalArgumentException> { engine.call("download", "{}", 1_000) }
    engine.close()
  }
}
