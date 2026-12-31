// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.accounts.Account
import android.accounts.AccountManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.common.AccountPicker
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.sh1vvy.daylight.next.auth.MusicWebConnection
import com.sh1vvy.daylight.next.auth.SignInBack
import com.sh1vvy.daylight.next.auth.SignInLink
import com.sh1vvy.daylight.next.auth.SignInPill
import com.sh1vvy.daylight.next.auth.SignInVoice
import com.sh1vvy.daylight.next.auth.SignInWarning
import com.sh1vvy.daylight.next.data.AccountSession
import com.sh1vvy.daylight.next.data.AccountVault
import com.sh1vvy.daylight.next.design.DaylightMode
import com.sh1vvy.daylight.next.design.DaylightTheme
import com.sh1vvy.daylight.next.design.LocalDaylightColors
import kotlinx.coroutines.*

/** Google accounts and YouTube Music personal/brand profiles have separate selection flows. */
class YouTubeSignInActivity : ComponentActivity() {
  private val app
    get() = application as DaylightApp

  private var connectionJob: Job? = null
  private var browser by mutableStateOf(false)
  private var connectionStep by mutableStateOf("Google authorization")
  private var busy by mutableStateOf(false)
  private var error by mutableStateOf<String?>(null)
  private var savedMusicSession by mutableStateOf<AccountSession.LegacyCookie?>(null)
  private var browserSession by mutableStateOf<AccountSession.LegacyCookie?>(null)
  private var selectedGoogleEmail: String? = null
  private var pasteFirst by mutableStateOf(false)
  /** Opened from "Reconnect": the saved account was refused, so go straight back to sign-in. */
  private var expired by mutableStateOf(false)

  private fun cancelConnection() {
    connectionJob?.cancel()
    connectionJob = null
    busy = false
    error = null
  }

  private fun closeBrowser() {
    cancelConnection()
    browser = false
  }

  private val chooseGoogleAccount =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val email =
        result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.takeIf(String::isNotBlank)
      val type = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
      if (result.resultCode != RESULT_OK || email == null || type != "com.google") {
        busy = false
        error = "Account selection was cancelled. Your saved music has been kept."
      } else {
        selectedGoogleEmail = email
        startAuthorization(Account(email, type))
      }
    }
  private val authorize =
    registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
      if (result.resultCode != RESULT_OK) {
        busy = false
        error = "Sign-in was cancelled. Your saved music has been kept."
      } else {
        try {
          finishAuthorization(app.googleAuthorization.result(result.data))
        } catch (failure: Exception) {
          showFailure(failure)
        }
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    selectedGoogleEmail = savedInstanceState?.getString("google-account-email")
    enableEdgeToEdge()
    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = false
      isAppearanceLightNavigationBars = false
    }
    expired = app.experience.state.value.needsSignIn
    lifecycleScope.launch {
      val saved = runCatching { AccountVault(this@YouTubeSignInActivity).load()?.session }.getOrNull()
      savedMusicSession = saved as? AccountSession.LegacyCookie
      // A refused Google grant asks Google again for the same account; a refused Music session
      // can't be revived, so its sign-in page opens at once.
      if (expired && savedInstanceState == null)
        when (saved) {
          is AccountSession.Google -> {
            selectedGoogleEmail = saved.email
            startAuthorization(Account(saved.email, "com.google"))
          }
          is AccountSession.LegacyCookie -> openBrowser(null)
          null -> Unit
        }
    }
    setContent {
      DaylightTheme(DaylightMode.NIGHT.key) {
        BackHandler {
          if (browser) closeBrowser()
          else {
            cancelConnection()
            finish()
          }
        }
        if (browser) {
          MusicWebConnection(
            busy,
            error,
            { closeBrowser() },
            { session, version ->
              if (!busy) {
                busy = true
                error = null
                connectionStep = "Music profile verification"
                connectionJob =
                  lifecycleScope.launch {
                    try {
                      val connected =
                        withTimeout(35_000) {
                          app.experience.signIn(
                            session,
                            com.sh1vvy.daylight.core.CatalogAuth.Cookie(
                              session.value,
                              session.authUser,
                              session.channel,
                            ),
                            version,
                          )
                        }
                      if (connected) {
                        setResult(RESULT_OK)
                        finish()
                      } else {
                        error = app.experience.state.value.error
                        busy = false
                      }
                    } catch (_: TimeoutCancellationException) {
                      busy = false
                      error =
                        "Music profile verification timed out. Check your current account, or retry when the connection is ready."
                    } catch (cancelled: CancellationException) {
                      throw cancelled
                    } catch (failure: Exception) {
                      showFailure(failure)
                    }
                  }
              }
            },
            initialSession = browserSession,
            onCancelVerification = { cancelConnection() },
            startManual = pasteFirst,
          )
          return@DaylightTheme
        }
        val configured = app.googleAuthorization.configured
        val available = app.googleAuthorization.available
        val c = LocalDaylightColors.current
        // On a tablet the page sits centred as one block with tablet-sized pills, as Welcome does;
        // a phone keeps its 24dp margin, left-aligned words and full-width pills.
        val roomy = com.sh1vvy.daylight.next.design.room.roomy
        val align = if (roomy) Alignment.CenterHorizontally else Alignment.Start
        val textAlign = if (roomy) TextAlign.Center else TextAlign.Start
        val hold = if (roomy) Modifier.widthIn(max = com.sh1vvy.daylight.next.design.Held.reading) else Modifier
        val pills = if (roomy) Modifier.width(420.dp) else Modifier
        Column(
          Modifier.fillMaxSize()
            .background(c.background)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState(), flingBehavior = com.sh1vvy.daylight.next.design.rememberGlideFling())
            .padding(horizontal = if (roomy) com.sh1vvy.daylight.next.design.room.margin else 24.dp, vertical = 12.dp),
          horizontalAlignment = align,
        ) {
          Box(Modifier.align(Alignment.Start)) {
            SignInBack {
              cancelConnection()
              finish()
            }
          }
          Spacer(Modifier.weight(1f).heightIn(min = 48.dp))
          Text(
            if (expired) "Welcome back." else if (roomy) "Bring your music in." else "Bring your\nmusic in.",
            hold,
            style = SignInVoice.copy(fontSize = if (roomy) 52.sp else 44.sp, lineHeight = if (roomy) 58.sp else 50.sp, letterSpacing = (-1).sp, textAlign = textAlign),
            color = c.text,
          )
          if (expired)
            Text(
              "YouTube Music signed you out.",
              hold.padding(top = 14.dp),
              style = SignInVoice.copy(fontSize = 17.sp, lineHeight = 24.sp, textAlign = textAlign),
              color = c.muted,
            )
          Spacer(Modifier.height(36.dp))
          error?.let {
            Text(it, hold.padding(bottom = 16.dp), style = SignInVoice.copy(fontSize = 15.sp, lineHeight = 21.sp, textAlign = textAlign), color = SignInWarning)
          }
          if (busy) {
            Text("$connectionStep…", Modifier.padding(bottom = 10.dp), style = SignInVoice.copy(fontSize = 15.sp), color = c.muted)
            SignInLink("Cancel", Modifier.padding(top = 8.dp)) { cancelConnection() }
          } else {
            Column(pills, verticalArrangement = Arrangement.spacedBy(10.dp)) {
              val saved = savedMusicSession
              if (saved != null && !expired)
                SignInPill("Choose your profile", strong = true, tall = roomy) { openBrowser(saved) }
              SignInPill(
                if (saved == null || expired) "Sign in with Google" else "Use another account",
                strong = saved == null || expired,
                tall = roomy,
              ) {
                openBrowser(null)
              }
              if (configured && available)
                SignInPill("Google account for likes only", tall = roomy, onClick = { selectGoogleAccount() })
            }
          }
          Text(
            "Your password stays on Google’s page.",
            hold.padding(top = 22.dp),
            style = SignInVoice.copy(fontSize = 13.sp, lineHeight = 18.sp, textAlign = textAlign),
            color = c.muted,
          )
          SignInLink("Paste a session instead", Modifier.padding(top = 6.dp).offset(x = if (roomy) 0.dp else (-12).dp), enabled = !busy) {
            openBrowser(null, paste = true)
          }
        }
      }
    }
  }

  private fun openBrowser(existing: AccountSession.LegacyCookie?, paste: Boolean = false) {
    browserSession = existing
    pasteFirst = paste
    browser = true
    error = null
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString("google-account-email", selectedGoogleEmail)
  }

  private fun selectGoogleAccount() {
    if (busy) return
    error = null
    busy = true
    connectionStep = "Choose a Google account"
    try {
      chooseGoogleAccount.launch(
        AccountPicker.newChooseAccountIntent(
          AccountPicker.AccountChooserOptions.Builder()
            .setAllowableAccountsTypes(listOf("com.google"))
            .setAlwaysShowAccountPicker(true)
            .build()
        )
      )
    } catch (failure: Exception) {
      showFailure(failure)
    }
  }

  private fun startAuthorization(account: Account) {
    busy = true
    error = null
    connectionStep = "Google authorization"
    connectionJob =
      lifecycleScope.launch {
        try {
          val result = app.googleAuthorization.beginFor(account)
          if (isFinishing || isDestroyed) return@launch
          if (result.hasResolution()) {
            val pending = result.pendingIntent
            if (pending == null) showFailure(IllegalStateException())
            else authorize.launch(IntentSenderRequest.Builder(pending.intentSender).build())
          } else finishAuthorization(result)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          showFailure(failure)
        }
      }
  }

  private fun finishAuthorization(result: AuthorizationResult) {
    busy = true
    connectionJob =
      lifecycleScope.launch {
        try {
          connectionStep = "Google account verification"
          val granted = app.googleAuthorization.accept(result, selectedEmail = selectedGoogleEmail)
          connectionStep = "YouTube account verification"
          if (withTimeout(35_000) { app.experience.signIn(granted.session, granted.auth) }) {
            setResult(RESULT_OK)
            finish()
          } else {
            app.googleAuthorization.invalidate(granted.auth)
            busy = false
            error = app.experience.state.value.error
          }
        } catch (_: TimeoutCancellationException) {
          busy = false
          error = "$connectionStep timed out. Retry when the connection is ready."
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          showFailure(failure)
        }
      }
  }

  private fun showFailure(failure: Exception) {
    busy = false
    error =
      if (failure is com.sh1vvy.daylight.next.auth.GoogleAuthorizationUnavailable)
        "Play services sign-in isn’t available on this phone. Sign in with Google above still works."
      else
        when ((failure as? ApiException)?.statusCode) {
          CommonStatusCodes.DEVELOPER_ERROR ->
            "This preview’s Google sign-in registration needs updating. Sign in with Google above still works."
          CommonStatusCodes.NETWORK_ERROR ->
            "Google couldn’t connect. Check your connection and try again."
          CommonStatusCodes.CANCELED -> "Sign-in was cancelled. Your saved music has been kept."
          else ->
            "$connectionStep failed" +
              ((failure as? ApiException)?.statusCode?.let { " (Google code $it)" } ?: "") +
              ". Try Sign in with Google, or choose the account again."
        }
  }
}
