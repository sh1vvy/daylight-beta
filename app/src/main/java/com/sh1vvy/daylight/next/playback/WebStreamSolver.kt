// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.sh1vvy.daylight.youtube.StreamSolver
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Unscrambles Premium stream URLs in a hidden WebView. yt-dlp's EJS solver (`assets/solver`) reads
 * the music site's player script and finds its signature and `n` functions, which then run for
 * every Premium song. Each player script is downloaded once and kept by its path; the WebView goes
 * away after a while unused and is rebuilt on the next song.
 */
class WebStreamSolver(private val context: Context, private val scope: CoroutineScope) : StreamSolver {
  private val folder = File(context.noBackupFilesDir, "player-scripts")
  private val lock = Mutex()
  private val files = Mutex()
  private val timestamps = ConcurrentHashMap<String, Int>()
  private val replies = ConcurrentHashMap<Int, CompletableDeferred<String>>()
  private val ids = AtomicInteger()
  /** Main thread only, like the WebView itself. */
  private var view: WebView? = null
  private var ready: CompletableDeferred<Unit>? = null
  /** Player scripts loaded into [view]. */
  private val prepared = ConcurrentHashMap.newKeySet<String>()
  private var idle: Job? = null

  override suspend fun timestamp(path: String, source: suspend () -> String): Int =
    files.withLock {
      timestamps[path]?.let { return@withLock it }
      val file = File(folder, fileName(path))
      val script =
        withContext(Dispatchers.IO) {
          if (file.isFile) file.readText()
          else
            source().also { text ->
              folder.mkdirs()
              val partial = File(folder, "${file.name}.part")
              partial.writeText(text)
              if (!partial.renameTo(file)) throw IOException("Could not keep the player script")
              // Only the newest player is any use; older ones go.
              folder.listFiles()?.filter { it != file }?.forEach(File::delete)
            }
        }
      (StreamSolver.signatureTimestamp(script) ?: throw IOException("The player script has no signature timestamp"))
        .also { timestamps[path] = it }
    }

  override suspend fun prepare(path: String) =
    lock.withLock {
      keepAlive()
      if (path in prepared) return@withLock
      val started = System.currentTimeMillis()
      try {
        call("load", path)
      } catch (error: Exception) {
        Log.w(TAG, "Couldn't prepare $path: $error")
        throw error
      }
      Log.i(TAG, "Prepared ${path.substringAfter("/s/player/").substringBefore('/')} in ${System.currentTimeMillis() - started} ms")
      prepared += path
    }

  override suspend fun solve(path: String, signature: String?, n: String?): StreamSolver.Solved =
    lock.withLock {
      keepAlive()
      if (path !in prepared) throw IOException("The player script isn't ready")
      val answer = JSONObject(call("solve", path, signature, n))
      StreamSolver.Solved(answer.optString("sig").ifEmpty { null }, answer.optString("n").ifEmpty { null })
    }

  /** Runs `daylight.<name>(arguments…)` in the WebView and waits for its reply through [Host]. */
  private suspend fun call(name: String, vararg arguments: String?): String {
    val id = ids.incrementAndGet()
    val reply = CompletableDeferred<String>()
    replies[id] = reply
    try {
      val page = withContext(Dispatchers.Main) { page() }
      page.second.await()
      val list = arguments.joinToString(",") { if (it == null) "null" else JSONObject.quote(it) }
      withContext(Dispatchers.Main) { page.first.evaluateJavascript("daylight.run($id,'$name',[$list])", null) }
      // A page that never answers mustn't hold the lock: the parse takes a second or two, a solve far less.
      return withTimeout(if (name == "load") 30_000 else 5_000) { reply.await() }
    } finally {
      replies.remove(id)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun page(): Pair<WebView, CompletableDeferred<Unit>> {
    view?.let { return it to ready!! }
    val opened = CompletableDeferred<Unit>()
    val web = WebView(context.applicationContext)
    web.settings.javaScriptEnabled = true
    web.settings.allowFileAccess = false
    web.settings.allowContentAccess = false
    web.addJavascriptInterface(Host(), "host")
    web.webChromeClient =
      object : android.webkit.WebChromeClient() {
        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
          if (message.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) Log.w(TAG, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
          return true
        }
      }
    web.webViewClient =
      object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        override fun onPageFinished(view: WebView, url: String?) {
          opened.complete(Unit)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
          if (request.isForMainFrame) {
            Log.w(TAG, "The solver page didn't load: ${error.description}")
            opened.completeExceptionally(IOException("The solver page didn't load"))
          }
        }

        // The page only reaches Daylight's own files; the player script never touches the network.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
          val url = request.url
          val body =
            if (url.host != HOST) null
            else
              when (url.path) {
                "/" -> PAGE.byteInputStream()
                "/solver.js" -> runCatching { context.assets.open("solver/yt.solver.js") }.getOrNull()
                "/player.js" -> url.getQueryParameter("path")?.let { File(folder, fileName(it)) }?.takeIf(File::isFile)?.inputStream()
                else -> null
              }
          return if (body == null) WebResourceResponse("text/plain", "utf-8", 404, "Not here", emptyMap(), null)
          else WebResourceResponse(if (url.path == "/") "text/html" else "text/javascript", "utf-8", body)
        }
      }
    web.loadUrl("https://$HOST/")
    view = web
    ready = opened
    return web to opened
  }

  /** Puts the WebView away after [IDLE_MS] without a song to solve. */
  private fun keepAlive() {
    idle?.cancel()
    idle =
      scope.launch {
        delay(IDLE_MS)
        lock.withLock {
          withContext(Dispatchers.Main) {
            view?.destroy()
            view = null
            ready = null
          }
          prepared.clear()
        }
      }
  }

  private inner class Host {
    @JavascriptInterface
    fun reply(id: Int, ok: Boolean, value: String) {
      val reply = replies[id] ?: return
      if (ok) reply.complete(value) else reply.completeExceptionally(IOException(value))
    }
  }

  private companion object {
    const val TAG = "DaylightSolver"
    const val HOST = "solver.daylight.invalid"
    const val IDLE_MS = 15 * 60_000L

    fun fileName(path: String) = path.trim('/').replace(Regex("[^A-Za-z0-9_.-]"), "_")

    // The solver bundle, then a small dispatcher: each call answers through host.reply, so a slow
    // preparation (fetch + parse) doesn't need evaluateJavascript to wait on a promise.
    val PAGE =
      """
      <!doctype html><meta charset="utf-8"><script src="/solver.js"></script><script>
      const daylight = {
        solvers: {},
        async load(path) {
          const response = await fetch("/player.js?path=" + encodeURIComponent(path));
          if (!response.ok) throw new Error("no player script");
          const solvers = ytSolver.getFromPrepared(ytSolver.preprocessPlayer(await response.text()));
          if (!solvers.sig || !solvers.n) throw new Error("the solver found no " + (solvers.sig ? "n" : "signature") + " function");
          daylight.solvers[path] = solvers;
          return "";
        },
        solve(path, sig, n) {
          const solvers = daylight.solvers[path];
          return JSON.stringify({ sig: sig == null ? "" : solvers.sig(sig), n: n == null ? "" : solvers.n(n) });
        },
        async run(id, name, args) {
          try { host.reply(id, true, String(await daylight[name](...args))); }
          catch (error) { host.reply(id, false, String(error && error.message || error)); }
        },
      };
      </script>
      """.trimIndent()
  }
}
