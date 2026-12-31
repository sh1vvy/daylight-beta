// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.updates

import com.sh1vvy.daylight.next.DaylightApp
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where a build's updates come from: what's newest, and the APK itself, from a byte on. */
internal interface UpdateFeed {
  suspend fun <T> latest(app: DaylightApp, read: (HttpURLConnection) -> T?): T?
  suspend fun <T> apk(app: DaylightApp, release: Release, from: Long, read: (HttpURLConnection) -> T?): T?
}

private fun range(from: Long) = if (from > 0) mapOf("Range" to "bytes=$from-") else emptyMap()

/**
 * The public beta: the newest GitHub release, found through Daylight's own address so the project
 * can move without stranding anyone. Nothing about the phone or the listener is sent.
 */
internal object PublicFeed : UpdateFeed {
  private const val BASE = "https://streamdaylight.tech/get"

  override suspend fun <T> latest(app: DaylightApp, read: (HttpURLConnection) -> T?): T? = open("$BASE/latest.json", emptyMap(), read)

  override suspend fun <T> apk(app: DaylightApp, release: Release, from: Long, read: (HttpURLConnection) -> T?): T? =
    open("$BASE/daylight-${release.code}.apk", range(from), read)

  private suspend fun <T> open(url: String, headers: Map<String, String>, read: (HttpURLConnection) -> T?): T? =
    withContext(Dispatchers.IO) {
      val connection =
        (URL(url).openConnection() as HttpURLConnection).apply {
          connectTimeout = 10_000
          readTimeout = 60_000
          headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
      try {
        read(connection)
      } finally {
        connection.disconnect()
      }
    }
}

/** A private build's updates, from Daylight's server, with the pass its attestation earned. */
internal object PrivateFeed : UpdateFeed {
  override suspend fun <T> latest(app: DaylightApp, read: (HttpURLConnection) -> T?): T? = app.gate.callForUpdates("/v1/update/latest.json", emptyMap(), read)

  override suspend fun <T> apk(app: DaylightApp, release: Release, from: Long, read: (HttpURLConnection) -> T?): T? =
    app.gate.callForUpdates("/v1/update/apk/${release.code}.apk", range(from), read)
}
