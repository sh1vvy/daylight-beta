// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.addons

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sh1vvy.daylight.addons.AddonFailure.Kind
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** The Android build of QuickJS on a real phone: it loads, answers, and stops a runaway script. */
@RunWith(AndroidJUnit4::class)
class QuickJsAddonEngineDeviceTest {
  private object NoHost : AddonHost {
    override suspend fun request(request: String) = """{"status":200,"headers":{},"body":""}"""

    override suspend fun read(key: String): String? = null

    override suspend fun write(key: String, value: String?) {}

    override suspend fun credential(name: String): String? = null

    override fun log(message: String) {}
  }

  @Test
  fun runsOnTheDevice() = runBlocking {
    val engine =
      QuickJsAddonEngine.load(
        """daylight.register({
          match: async (q) => ({ id: q.title, open: Object.getOwnPropertyNames(globalThis).filter((n) => n.startsWith("__host")) }),
          stream: async () => { while (true) {} },
        });""",
        NoHost,
      )
    assertEquals("""{"id":"hello","open":[]}""", engine.call("match", """{"title":"hello"}""", 1_000))
    assertEquals(Kind.TIMEOUT, assertFailsWith<AddonFailure> { engine.call("stream", "{}", 300) }.kind)
    engine.close()
  }
}
