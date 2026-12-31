// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.addons

/** How much one add-on's runtime may use. */
data class AddonLimits(
  val memoryBytes: Long = 32L * 1024 * 1024,
  val stackBytes: Long = 512L * 1024,
  /** Running the script once, until it has registered. */
  val loadMs: Long = 1_000,
)

/**
 * Everything an add-on can reach outside its own script. The app implements it in the main
 * process, where the domain allow-list is enforced; the engine only forwards. Calls carry JSON
 * text so they can cross the sandbox process's binder unchanged.
 */
interface AddonHost {
  /** One HTTP request, `{url, method, headers, body}`, answered as `{status, headers, body}`. */
  suspend fun request(request: String): String

  /** The add-on's own stored value for [key], or null. */
  suspend fun read(key: String): String?

  /** Stores [value] under [key] for this add-on; null removes it. */
  suspend fun write(key: String, value: String?)

  /** What the user entered for this add-on's credential field [name], or null. */
  suspend fun credential(name: String): String?

  fun log(message: String)
}

/** One loaded add-on. Calls run one at a time. */
interface AddonEngine : AutoCloseable {
  /**
   * Runs the add-on's [function] ("match" or "stream") on [input], JSON, and returns its answer as
   * JSON ("null" when it has none). Past [timeoutMs], counting time spent waiting on the host, the
   * call is stopped and fails with [AddonFailure.Kind.TIMEOUT].
   */
  suspend fun call(function: String, input: String, timeoutMs: Long): String
}

class AddonFailure(val kind: Kind, message: String, cause: Throwable? = null) :
  Exception(message, cause) {
  enum class Kind {
    /** Ran past its time. */
    TIMEOUT,
    /** Ran out of memory; the runtime is closed. */
    MEMORY,
    /** The script threw. */
    SCRIPT,
    /** The script broke the contract: didn't register, or answered with something unusable. */
    CONTRACT,
    /** The engine was already closed. */
    CLOSED,
  }
}
