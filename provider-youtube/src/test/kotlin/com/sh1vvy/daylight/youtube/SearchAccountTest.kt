// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.youtube

import com.sh1vvy.daylight.core.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

/** Which searches carry the account, against a stand-in for YouTube that refuses signed-out ones. */
class SearchAccountTest {
  private val account = CatalogAuth.Cookie("SAPISID=test")
  private val asked = mutableListOf<Boolean>()

  private fun catalog(answer: (signedIn: Boolean) -> Int) =
    YouTubeCatalog(
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val request = chain.request()
          val search = request.url.encodedPath.endsWith("/search")
          val signedIn = request.header("Cookie") != null
          if (search) asked += signedIn
          Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
            .code(if (search) answer(signedIn) else 200)
            .body("{}".toResponseBody("application/json".toMediaType()))
            .build()
        }
        .build()
    )

  @Test
  fun typedSearchesCarryTheAccount() = runBlocking {
    val catalog = catalog { if (it) 200 else 403 }
    catalog.searchMusic("yellow", account)
    catalog.search("yellow", SearchKind.ALL, account)
    assertEquals(listOf(true, true), asked)
  }

  @Test
  fun backgroundMatchingStaysOutOfTheAccount() = runBlocking {
    val catalog = catalog { 200 }
    catalog.searchSongs("yellow")
    catalog.searchVideos("yellow")
    assertEquals(listOf(false, false), asked)
  }

  @Test
  fun aSignedOutRefusalAsksForAnAccount() {
    val catalog = catalog { 403 }
    assertFailsWith<SearchNeedsAccount> { runBlocking { catalog.search("yellow", SearchKind.ALL) } }
  }

  @Test
  fun anExpiredSessionTriesOnceSignedOut() = runBlocking {
    catalog { if (it) 401 else 200 }.searchMusic("yellow", account)
    assertEquals(listOf(true, false), asked)
  }

  @Test
  fun otherFailuresAreNotBlamedOnTheAccount() {
    val error = assertFails { runBlocking { catalog { 500 }.search("yellow", SearchKind.ALL) } }
    assertFalse(error is SearchNeedsAccount)
  }
}
