// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.addons

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import com.sh1vvy.daylight.addons.AddonFailure.Kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * An add-on in its own QuickJS runtime. The runtime has the language and nothing else: no files,
 * network, timers or modules of its own. Everything outside comes through [AddonHost], wrapped by
 * [PRELUDE] into the `daylight` object the script sees.
 */
class QuickJsAddonEngine private constructor(private val js: QuickJs) : AddonEngine {
  private val turn = Mutex()

  /** The current call's input, read by the prelude through `__host_input()`. */
  @Volatile private var input = "null"

  override suspend fun call(function: String, input: String, timeoutMs: Long): String {
    require(function in FUNCTIONS) { "Add-ons answer only ${FUNCTIONS.joinToString()}" }
    return turn.withLock {
      if (js.isClosed) throw AddonFailure(Kind.CLOSED, "The add-on is closed")
      this.input = input
      guarded<String>(timeoutMs, "await __daylightCall(\"$function\")", "call.js")
    }
  }

  override fun close() = js.close()

  private suspend inline fun <reified T> guarded(timeoutMs: Long, code: String, file: String): T =
    try {
      withTimeout(timeoutMs) { js.evaluate<T>(code, file) }
    } catch (error: TimeoutCancellationException) {
      throw AddonFailure(Kind.TIMEOUT, "The add-on ran past $timeoutMs ms", error)
    } catch (error: QuickJsInterruptedException) {
      throw AddonFailure(Kind.TIMEOUT, "The add-on ran past $timeoutMs ms", error)
    } catch (error: QuickJsException) {
      if (error.message.orEmpty().contains("out of memory", ignoreCase = true)) {
        // A runtime that ran out of memory may be half-built; it isn't used again.
        js.close()
        throw AddonFailure(Kind.MEMORY, "The add-on ran out of memory", error)
      }
      throw AddonFailure(Kind.SCRIPT, error.message ?: "The add-on threw", error)
    }

  companion object {
    private val FUNCTIONS = setOf("match", "stream")

    /**
     * Starts a runtime within [limits], runs [script] in it, and checks that it registered. Fails
     * with [AddonFailure] (and leaves nothing running) when it doesn't.
     */
    suspend fun load(
      script: String,
      host: AddonHost,
      limits: AddonLimits = AddonLimits(),
    ): QuickJsAddonEngine {
      val js = QuickJs.create(Dispatchers.Default.limitedParallelism(1))
      js.memoryLimit = limits.memoryBytes
      js.maxStackSize = limits.stackBytes
      val engine = QuickJsAddonEngine(js)
      // Plain global functions, not one `define`d object: QuickJS-kt fixes objects onto the global
      // so they can't be deleted, while functions can, and the prelude takes these away.
      js.function("__host_input") { engine.input }
      js.asyncFunction("__host_request") { host.request(text(it, 0)) }
      js.asyncFunction("__host_read") { host.read(text(it, 0)) }
      js.asyncFunction("__host_write") { host.write(text(it, 0), it.getOrNull(1) as String?) }
      js.asyncFunction("__host_credential") { host.credential(text(it, 0)) }
      js.function("__host_log") { host.log(text(it, 0)) }
      try {
        engine.guarded<Any?>(limits.loadMs, PRELUDE, "prelude.js")
        engine.guarded<Any?>(limits.loadMs, script, "addon.js")
        if (!engine.guarded<Boolean>(limits.loadMs, "__daylightReady()", "ready.js"))
          throw AddonFailure(Kind.CONTRACT, "The add-on never called daylight.register()")
      } catch (error: Throwable) {
        js.close()
        throw error
      }
      return engine
    }

    private fun text(args: Array<Any?>, index: Int) =
      args.getOrNull(index) as? String ?: throw IllegalArgumentException("Expected text")

    /**
     * The add-on's whole view of the world. It takes the raw `__host_*` bindings off the global
     * before the script runs, exposes `daylight` and `console` as fixed globals the script can't
     * replace, and turns each call's JSON into an object and the answer back into JSON (`null` for
     * nothing).
     */
    private val PRELUDE =
      """
      (() => {
        const host = {};
        for (const name of ["input", "request", "read", "write", "credential", "log"]) {
          host[name] = globalThis["__host_" + name];
          if (!delete globalThis["__host_" + name]) throw new Error("__host_" + name + " stayed visible");
        }
        const { parse, stringify } = JSON;
        const freeze = Object.freeze;
        const text = (value) => String(value);
        let addon = null;
        const daylight = freeze({
          register(entry) {
            if (addon) throw new Error("daylight.register() was already called");
            if (typeof entry?.match !== "function" || typeof entry?.stream !== "function")
              throw new TypeError("daylight.register() takes { match, stream } functions");
            addon = freeze({ match: entry.match, stream: entry.stream });
          },
          http: freeze({
            async request(options) { return parse(await host.request(stringify(options))); },
          }),
          storage: freeze({
            get: (key) => host.read(text(key)),
            set: (key, value) => host.write(text(key), value == null ? null : text(value)),
          }),
          credential: (name) => host.credential(text(name)),
          log: (...parts) => host.log(parts.map(text).join(" ")),
        });
        const log = daylight.log;
        const globals = [
          ["daylight", daylight],
          ["console", freeze({ log, info: log, warn: log, error: log })],
          ["__daylightReady", () => addon !== null],
          ["__daylightCall", async (name) => {
            const answer = await addon[name](parse(host.input()));
            return stringify(answer === undefined ? null : answer) ?? "null";
          }],
        ];
        for (const [name, value] of globals) Object.defineProperty(globalThis, name, { value });
      })();
      """
        .trimIndent()
  }
}
