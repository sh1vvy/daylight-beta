// Copyright (C) 2026 sh1vvy. Original Daylight browser-session connection.
package com.sh1vvy.daylight.next.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.sh1vvy.daylight.next.data.AccountSession
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import java.net.URI
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import org.json.JSONObject

internal object MusicWebPolicy {
  const val origin = "https://music.youtube.com"
  const val login =
    "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"

  fun trusted(url: String?): Boolean =
    runCatching {
        val uri = URI(url.orEmpty())
        uri.scheme == "https" &&
          uri.port in listOf(-1, 443) &&
          uri.userInfo == null &&
          googleHost(uri.host.orEmpty().lowercase())
      }
      .getOrDefault(false)

  /**
   * Google's sign-in moves the whole page across its own domains after the password: through
   * accounts.youtube.com to set YouTube's cookies, and through a regional accounts.google.<cc>
   * (accounts.google.co.in from India). Any Google or YouTube domain is part of that flow; a
   * look-alike such as music.youtube.com.example.net is not.
   */
  private val googleDomain =
    Regex("""^(?:[a-z0-9-]+\.)*(?:google\.(?:com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})|youtube\.com|gstatic\.com)$""")

  fun googleHost(host: String): Boolean = googleDomain.matches(host)

  fun music(url: String?): Boolean = trusted(url) && URI(url).host == "music.youtube.com"

  fun session(
    cookie: String,
    user: String = "0",
    channel: String? = null,
  ): AccountSession.LegacyCookie {
    require(cookie.length in 1..65_536 && !cookie.contains('\r') && !cookie.contains('\n'))
    require(
      cookie.split(';').any {
        val name = it.trim().substringBefore('=')
        name in setOf("SAPISID", "__Secure-3PAPISID") && it.substringAfter('=', "").isNotBlank()
      }
    )
    require(user.matches(Regex("[0-9]{1,2}")))
    require(channel == null || channel.matches(Regex("[A-Za-z0-9_-]{1,128}")))
    return AccountSession.LegacyCookie(cookie, user, channel)
  }

  /**
   * Music's own page, signed in. Its avatar menu (Switch account) lists the personal and brand
   * profiles in a phone layout; YouTube's channel_switcher is a desktop page cut off on a phone.
   */
  fun profileUrl(user: String): String {
    require(user.matches(Regex("[0-9]{1,2}")))
    return "$origin/?authuser=$user"
  }

  fun confirmed(cookie: String, raw: String): Pair<AccountSession.LegacyCookie, String?> {
    val config = JSONObject(raw)
    require(config.optBoolean("signed"))
    val session =
      session(
        cookie,
        config.optString("user", "0"),
        config.optString("channel").takeIf { it.isNotBlank() && it != "null" },
      )
    return session to config.optString("version").takeIf { it != "null" && it.isNotBlank() }
  }

  fun imported(raw: String): AccountSession.LegacyCookie {
    require(raw.length <= 80_000)
    val value = raw.trim()
    if (!value.startsWith("{")) return session(value)
    val json = JSONObject(value)
    fun header(name: String): String? =
      json
        .keys()
        .asSequence()
        .firstOrNull { it.equals(name, true) }
        ?.let { json.optString(it).takeIf(String::isNotBlank) }
    return session(
      header("cookie") ?: error("Missing cookie"),
      header("x-goog-authuser") ?: "0",
      header("x-goog-pageid"),
    )
  }
}

/** Explicit confirmation reads only this app's trusted Music page; no external browser jar. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MusicWebConnection(
  busy: Boolean,
  error: String?,
  onBack: () -> Unit,
  onSession: (AccountSession.LegacyCookie, String?) -> Unit,
  initialSession: AccountSession.LegacyCookie? = null,
  onCancelVerification: () -> Unit = {},
  startManual: Boolean = false,
) {
  var web by remember { mutableStateOf<WebView?>(null) }
  var activeUser by remember { mutableStateOf(initialSession?.authUser ?: "0") }
  var ready by remember { mutableStateOf(false) }
  // Once Music has opened signed in, wandering off it (Manage account…) offers the way back.
  var seenMusic by remember { mutableStateOf(initialSession != null) }
  var loading by remember { mutableStateOf(true) }
  var progress by remember { mutableIntStateOf(0) }
  var navigation by remember { mutableIntStateOf(0) }
  var canGoBack by remember { mutableStateOf(false) }
  var browserFailure by remember { mutableStateOf<String?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  var manual by remember { mutableStateOf(startManual) }
  var pasted by remember { mutableStateOf("") }
  var capturing by remember { mutableStateOf(false) }
  var captureJob by remember { mutableStateOf<Job?>(null) }
  val scope = rememberCoroutineScope()
  val capture by rememberUpdatedState(onSession)
  val connecting = busy || capturing
  fun failPage(text: String) {
    loading = false
    ready = false
    browserFailure = text
  }
  fun navigate(url: String) {
    captureJob?.cancel()
    capturing = false
    message = null
    browserFailure = null
    web?.loadUrl(url)
  }
  fun back() {
    when {
      busy -> onCancelVerification()
      capturing -> {
        captureJob?.cancel()
        capturing = false
      }
      manual && !startManual -> manual = false
      canGoBack -> {
        browserFailure = null
        web?.goBack()
      }
      else -> onBack()
    }
  }
  BackHandler { back() }
  LaunchedEffect(loading, navigation) {
    if (loading) {
      delay(30_000)
      if (loading) {
        web?.stopLoading()
        failPage(
          "This page is taking too long. Try again, or paste a session instead."
        )
      }
    }
  }
  val c = LocalDaylightColors.current
  val roomy = com.sh1vvy.daylight.next.design.room.roomy
  Column(Modifier.fillMaxSize().background(c.background).systemBarsPadding()) {
    Row(
      Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      SignInBack { back() }
      Text(
        if (manual) "Paste a session" else "YouTube Music",
        Modifier.weight(1f).padding(start = 14.dp),
        style = SignInVoice.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.3).sp),
        color = c.text,
      )
    }
    if (manual) {
      Column(
        Modifier.weight(1f)
          .then(if (roomy) Modifier.align(Alignment.CenterHorizontally).widthIn(max = com.sh1vvy.daylight.next.design.Held.reading) else Modifier)
          .verticalScroll(rememberScrollState(), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling())
          .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(
          "Paste music.youtube.com’s Cookie header, or ytmusicapi’s browser JSON.",
          style = SignInVoice.copy(fontSize = 16.sp, lineHeight = 23.sp),
          color = c.text,
        )
        Text(
          "It opens your account. Paste it only here.",
          style = SignInVoice.copy(fontSize = 14.sp, lineHeight = 20.sp),
          color = c.muted,
        )
        BasicTextField(
          pasted,
          { pasted = it.take(80_000) },
          Modifier.fillMaxWidth()
            .heightIn(min = 120.dp, max = 200.dp)
            .background(c.surface, RoundedCornerShape(22.dp))
            .padding(18.dp)
            .testTag("music-session-input"),
          textStyle = SignInVoice.copy(fontSize = 15.sp, color = c.text),
          cursorBrush = SolidColor(c.accent),
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
          decorationBox = { field ->
            if (pasted.isEmpty())
              Text("Cookie header or browser JSON", style = SignInVoice.copy(fontSize = 15.sp), color = c.muted)
            field()
          },
        )
        SignInPill(
          if (busy) "Checking…" else "Connect",
          strong = true,
          enabled = !connecting && pasted.isNotBlank(),
        ) {
          try {
            val session = MusicWebPolicy.imported(pasted)
            message = null
            capture(session, null)
            // Retain the masked draft on a verification failure; disposal clears it on success.
          } catch (_: Exception) {
            message = "That doesn’t look like a signed-in YouTube Music session."
          }
        }
        if (startManual) SignInLink("Sign in on Google’s page instead", Modifier.offset(x = (-12).dp)) {
          manual = false
          message = null
        }
      }
    } else {
      SignInProgress(if (loading) progress / 100f else null, Modifier.alpha(if (loading) 1f else 0f))
      Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView(
          factory = { context ->
            WebView(context).apply {
              settings.javaScriptEnabled = true
              settings.domStorageEnabled = true
              settings.allowFileAccess = false
              settings.allowContentAccess = false
              settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
              settings.safeBrowsingEnabled = true
              // Use the platform WebView identity. No browser disguise or certificate bypass.
              CookieManager.getInstance().setAcceptCookie(true)
              CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
              webChromeClient =
                object : WebChromeClient() {
                  override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progress = newProgress
                  }
                }
              webViewClient =
                object : WebViewClient() {
                  override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                  ): Boolean {
                    if (!request.isForMainFrame) return false
                    if (MusicWebPolicy.trusted(request.url.toString())) return false
                    failPage(
                      "This sign-in tried to leave Google's secure account pages. You can go back or retry."
                    )
                    return true
                  }

                  override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    navigation++
                    loading = true
                    progress = 0
                    ready = false
                    browserFailure = null
                    canGoBack = view.canGoBack()
                  }

                  override fun onPageFinished(view: WebView, url: String?) {
                    loading = false
                    ready = browserFailure == null && MusicWebPolicy.music(url)
                    if (ready) seenMusic = true
                    canGoBack = view.canGoBack()
                    if (ready)
                      view.evaluateJavascript(
                        "(function(){return window.ytcfg&&window.ytcfg.get?String(window.ytcfg.get('SESSION_INDEX')??'0'):null;})()"
                      ) { raw ->
                        if (MusicWebPolicy.music(view.url)) {
                          val user =
                            runCatching { JSONObject("{\"user\":$raw}").optString("user") }
                              .getOrNull()
                          if (user?.matches(Regex("[0-9]{1,2}")) == true) activeUser = user
                        }
                      }
                  }

                  override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                  ) {
                    if (request.isForMainFrame)
                      failPage("The sign-in page could not load. Check your connection and retry.")
                  }

                  override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    response: WebResourceResponse,
                  ) {
                    if (request.isForMainFrame && response.statusCode >= 400)
                      failPage(
                        if (response.statusCode in listOf(401, 403))
                          "Google did not accept this browser session. Try again, or paste a session instead."
                        else "The sign-in page is unavailable. Retry in a moment."
                      )
                  }

                  override fun onReceivedSslError(
                    view: WebView,
                    handler: SslErrorHandler,
                    error: SslError,
                  ) {
                    handler.cancel()
                    failPage("The secure connection failed. Check your connection and retry.")
                  }

                  override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                  ): Boolean {
                    failPage(
                      "The sign-in browser stopped. Go back and reopen the Music connection."
                    )
                    web = null
                    view.destroy()
                    return true
                  }
                }
              web = this
              initializeMusicCookies(initialSession) {
                if (web === this && browserFailure == null)
                  loadUrl(
                    if (initialSession == null) MusicWebPolicy.login
                    else MusicWebPolicy.profileUrl(initialSession.authUser)
                  )
              }
            }
          },
          modifier = Modifier.fillMaxSize(),
          onRelease = {
            captureJob?.cancel()
            capturing = false
            it.stopLoading()
            it.destroy()
            if (web === it) web = null
          },
        )
        browserFailure?.let { failure ->
          Column(
            Modifier.fillMaxSize().background(c.background).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Spacer(Modifier.weight(1f))
            Text(
              "The page stopped.",
              style = SignInVoice.copy(fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-.8).sp),
              color = c.text,
            )
            Text(failure, Modifier.padding(bottom = 18.dp), style = SignInVoice.copy(fontSize = 16.sp, lineHeight = 23.sp), color = c.muted)
            SignInPill("Try again", strong = true, enabled = web != null) {
              navigate(web?.url?.takeIf(MusicWebPolicy::trusted) ?: MusicWebPolicy.login)
            }
            SignInLink("Paste a session instead", Modifier.offset(x = (-12).dp)) { manual = true }
            Spacer(Modifier.weight(1f))
          }
        }
      }
      // A tablet keeps the help and the two pills to a thumb's width, centred under the page.
      Column(
        (if (roomy) Modifier.align(Alignment.CenterHorizontally).widthIn(max = com.sh1vvy.daylight.next.design.Held.reading) else Modifier)
          .padding(horizontal = 20.dp)
          .padding(top = 10.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (ready)
          Text(
            "Brand profile: your picture, then Switch account.",
            style = SignInVoice.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = c.muted,
          )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SignInPill(
            "Music",
            Modifier.weight(1f),
            enabled = seenMusic && !ready && !loading && !connecting && browserFailure == null,
          ) {
            navigate(MusicWebPolicy.profileUrl(activeUser))
          }
          SignInPill(
            when {
              busy -> "Checking…"
              capturing -> "Reading…"
              else -> "Use this profile"
            },
            Modifier.weight(1.3f),
            strong = true,
            enabled = ready && !connecting,
          ) {
            val view = web ?: return@SignInPill
            if (!MusicWebPolicy.music(view.url)) return@SignInPill
            capturing = true
            message = null
            captureJob =
              scope.launch {
                try {
                  val result = withTimeout(10_000) { view.captureMusicPage() }
                  capture(result.first, result.second)
                } catch (_: TimeoutCancellationException) {
                  message = "The Music page didn’t answer. Give it a moment, then try again."
                } catch (cancelled: CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  message = "Finish signing in and let YouTube Music open, then try again."
                } finally {
                  capturing = false
                }
              }
          }
        }
      }
    }
    if (busy) SignInLink("Cancel", Modifier.align(Alignment.CenterHorizontally)) { onCancelVerification() }
    (error ?: message)?.let {
      Text(
        it,
        Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp),
        style = SignInVoice.copy(fontSize = 14.sp, lineHeight = 20.sp),
        color = SignInWarning,
      )
    }
  }
  DisposableEffect(Unit) {
    onDispose {
      pasted = ""
      captureJob?.cancel()
      CookieManager.getInstance().removeAllCookies(null)
    }
  }
}

/** Seed only this app's two first-party YouTube hosts; never Chrome or Google's other domains. */
private fun initializeMusicCookies(session: AccountSession.LegacyCookie?, ready: () -> Unit) {
  val jar = CookieManager.getInstance()
  jar.removeAllCookies {
    if (session == null) ready()
    else {
      val cookies = session.value.split(';').map(String::trim).filter { it.contains('=') }
      var remaining = cookies.size * 2
      if (remaining == 0) ready()
      else
        for (host in listOf(MusicWebPolicy.origin, "https://www.youtube.com")) for (cookie in
          cookies) {
          jar.setCookie(host, "$cookie; Path=/; Secure") {
            remaining--
            if (remaining == 0) {
              jar.flush()
              ready()
            }
          }
        }
    }
  }
}

private suspend fun WebView.captureMusicPage(): Pair<AccountSession.LegacyCookie, String?> {
  require(MusicWebPolicy.music(url))
  val raw =
    suspendCancellableCoroutine<String> { continuation ->
      evaluateJavascript(
        "(function(){const c=window.ytcfg;return c&&c.get?{signed:!!c.get('LOGGED_IN'),user:String(c.get('SESSION_INDEX')??'0'),channel:c.get('DELEGATED_SESSION_ID')||null,version:c.get('INNERTUBE_CLIENT_VERSION')||null}:null;})()"
      ) {
        if (continuation.isActive) continuation.resume(it)
      }
    }
  require(MusicWebPolicy.music(url))
  val cookie = CookieManager.getInstance().getCookie(MusicWebPolicy.origin).orEmpty()
  val captured = MusicWebPolicy.confirmed(cookie, raw)
  CookieManager.getInstance().flush()
  return captured
}
