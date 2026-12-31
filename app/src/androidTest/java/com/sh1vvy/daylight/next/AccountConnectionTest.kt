// Copyright (C) 2026 sh1vvy. Original Daylight account-connection checks.
package com.sh1vvy.daylight.next

import android.accounts.Account
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.sh1vvy.daylight.next.auth.GoogleAuthorization
import com.sh1vvy.daylight.next.auth.MusicWebConnection
import com.sh1vvy.daylight.next.auth.MusicWebPolicy
import com.sh1vvy.daylight.next.auth.googleAuthorizationRequest
import com.sh1vvy.daylight.next.data.AccountSession
import com.sh1vvy.daylight.next.design.DaylightTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountConnectionTest {
  @get:Rule val scene = createComposeRule()

  @Test
  fun sessionImportNeedsExplicitConfirmationAndKeepsTheDraftWhenVerificationFails() {
    var submitted: AccountSession.LegacyCookie? = null
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var cancellations = 0
    scene.setContent {
      DaylightTheme("dark") {
        MusicWebConnection(
          busy,
          error,
          {},
          { session, _ ->
            submitted = session
            busy = true
          },
          onCancelVerification = {
            cancellations++
            busy = false
          },
          startManual = true,
        )
      }
    }
    scene.runOnIdle { assertNull(submitted) }
    val field = scene.onNodeWithTag("music-session-input")
    field.performTextInput("SID=not-a-session")
    scene.onNodeWithText("Connect").performScrollTo().performClick()
    scene.runOnIdle { assertNull(submitted) }
    val draft = """{"cookie":"SAPISID=fixture","x-goog-authuser":"2","x-goog-pageid":"brand-id"}"""
    field.performTextReplacement(draft)
    scene.onNodeWithText("Connect").performClick()
    scene.runOnIdle {
      assertEquals("2", submitted?.authUser)
      assertEquals("brand-id", submitted?.channel)
    }
    scene.onNodeWithText("Cancel").performClick()
    scene.runOnIdle {
      assertEquals(1, cancellations)
      error = "Verification failed"
    }
    scene.onNodeWithText("Verification failed").assertIsDisplayed()
    scene.onNodeWithText("Connect").assertIsEnabled()
  }

  @Test
  fun aChosenGoogleAccountIsBoundWithoutThePromptThatOverridesIt() {
    val selected = Account("another-listener@example.invalid", "com.google")
    val bound = googleAuthorizationRequest(selected)
    assertEquals(selected, bound.account)
    assertEquals(AuthorizationRequest.Prompt.NOT_SET, bound.prompt)
    assertEquals(
      GoogleAuthorization.SCOPES.toSet(),
      bound.requestedScopes.map { it.scopeUri }.toSet(),
    )
    val interactive = googleAuthorizationRequest(null)
    assertNull(interactive.account)
    assertEquals(AuthorizationRequest.Prompt.SELECT_ACCOUNT, interactive.prompt)
    assertThrows(IllegalArgumentException::class.java) {
      googleAuthorizationRequest(Account("listener", "another-provider"))
    }
  }

  @Test
  fun confirmingMusicPreservesTheActualPageAccountAndBrandInsteadOfGuessingPersonal() {
    val (session, version) =
      MusicWebPolicy.confirmed(
        "SAPISID=fixture",
        """{"signed":true,"user":"2","channel":"brand-channel","version":"web-version"}""",
      )
    assertEquals("2", session.authUser)
    assertEquals("brand-channel", session.channel)
    assertEquals("web-version", version)
    assertTrue(MusicWebPolicy.profileUrl(session.authUser).endsWith("&authuser=2"))
    assertFalse(session.toString().contains("fixture"))
    val personal =
      MusicWebPolicy.confirmed(
        "SAPISID=fixture",
        """{"signed":true,"user":"0","channel":null,"version":null}""",
      )
    assertNull(personal.first.channel)
    assertNull(personal.second)
    assertThrows(IllegalArgumentException::class.java) {
      MusicWebPolicy.confirmed("SAPISID=fixture", """{"signed":false,"user":"2"}""")
    }
  }

  @Test
  fun importedSessionHandlesBrowserHeaderCaseAndRejectsInjectedOrIncompleteCredentials() {
    val session =
      MusicWebPolicy.imported(
        """{"Cookie":"SAPISID=fixture; SID=other","X-Goog-AuthUser":"3","X-Goog-PageId":"chosen-brand"}"""
      )
    assertEquals("3", session.authUser)
    assertEquals("chosen-brand", session.channel)
    listOf(
        "SID=not-a-session",
        "SAPISID=fixture\nInjected=x",
        "{}",
        """{"cookie":"SAPISID=fixture","x-goog-authuser":"wrong"}""",
      )
      .forEach { value -> assertThrows(Exception::class.java) { MusicWebPolicy.imported(value) } }
  }
}
