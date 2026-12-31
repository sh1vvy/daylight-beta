// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** What the sky is doing, in the few kinds Home draws. */
enum class Conditions(val label: String) {
  CLEAR("Clear"),
  PARTLY("Partly cloudy"),
  CLOUDY("Cloudy"),
  FOG("Fog"),
  DRIZZLE("Drizzle"),
  RAIN("Rain"),
  SNOW("Snow"),
  STORM("Thunderstorm");

  val wet: Boolean
    get() = this == DRIZZLE || this == RAIN || this == STORM

  companion object {
    /** From the WMO weather code Open-Meteo reports. */
    fun ofCode(code: Int): Conditions =
      when (code) {
        0, 1 -> CLEAR
        2 -> PARTLY
        3 -> CLOUDY
        45, 48 -> FOG
        51, 53, 55, 56, 57 -> DRIZZLE
        61, 63, 65, 66, 67, 80, 81, 82 -> RAIN
        71, 73, 75, 77, 85, 86 -> SNOW
        95, 96, 99 -> STORM
        else -> CLOUDY
      }
  }
}

/** The weather where you are, with today's sunrise and sunset (minutes of the day, local time). */
data class Weather(
  val conditions: Conditions,
  val temperature: Int,
  val sunrise: Int?,
  val sunset: Int?,
  val fetchedAt: Long,
) {
  fun encode(): String =
    JSONObject()
      .put("c", conditions.name)
      .put("t", temperature)
      .put("r", sunrise ?: -1)
      .put("s", sunset ?: -1)
      .put("at", fetchedAt)
      .toString()

  companion object {
    fun decode(json: String?): Weather? =
      runCatching {
          val o = JSONObject(json ?: return null)
          Weather(
            Conditions.valueOf(o.getString("c")),
            o.getInt("t"),
            o.getInt("r").takeIf { it >= 0 },
            o.getInt("s").takeIf { it >= 0 },
            o.getLong("at"),
          )
        }
        .getOrNull()

    /** Reads Open-Meteo's forecast response (current conditions plus today's sun times). */
    fun parse(body: String, now: Long): Weather {
      val o = JSONObject(body)
      val current = o.getJSONObject("current")
      val daily = o.optJSONObject("daily")
      fun minuteOf(iso: String?) = iso?.takeIf(String::isNotBlank)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }?.let { it.hour * 60 + it.minute }
      return Weather(
        Conditions.ofCode(current.getInt("weather_code")),
        Math.round(current.getDouble("temperature_2m")).toInt(),
        minuteOf(daily?.optJSONArray("sunrise")?.optString(0)),
        minuteOf(daily?.optJSONArray("sunset")?.optString(0)),
        now,
      )
    }
  }
}

/**
 * Optional weather for Home's sky. Only with your permission: it reads the phone's approximate
 * location (rounded to about a kilometre) and asks Open-Meteo, a free forecast service, for the
 * conditions there and today's sunrise and sunset. Nothing else leaves the phone. Results are
 * kept for half an hour.
 */
class WeatherSource(private val context: Context, private val store: LibraryStore) {
  fun permitted(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

  suspend fun cached(): Weather? = Weather.decode(store.setting(KEY))

  suspend fun current(force: Boolean = false): Weather? {
    if (!permitted()) return null
    val saved = cached()
    val now = System.currentTimeMillis()
    // A reading is fresh for half an hour; one from the "future" (the clock moved back) never is.
    if (!force && saved != null && now - saved.fetchedAt in 0 until FRESH_MS) return saved
    val place = location() ?: return saved
    val lat = String.format(Locale.ROOT, "%.2f", place.latitude)
    val lon = String.format(Locale.ROOT, "%.2f", place.longitude)
    val url =
      "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
        // Sun times in the phone's own time zone, so they line up with the clock Home shows.
        "&current=weather_code,temperature_2m&daily=sunrise,sunset&forecast_days=1&timezone=" +
        java.net.URLEncoder.encode(java.time.ZoneId.systemDefault().id, "UTF-8")
    val fresh =
      withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
              connectTimeout = 6_000
              readTimeout = 6_000
            }
            try {
              if (connection.responseCode != 200) null
              else Weather.parse(connection.inputStream.bufferedReader().use { it.readText() }, now)
            } finally {
              connection.disconnect()
            }
          }
          .getOrNull()
      } ?: return saved
    store.setting(KEY, fresh.encode())
    return fresh
  }

  @SuppressLint("MissingPermission")
  private suspend fun location(): Location? {
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
    val last =
      providers
        .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
        .maxByOrNull { it.time }
    if (last != null && System.currentTimeMillis() - last.time < 6 * 60 * 60 * 1000L) return last
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return last
    val provider = providers.firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return last
    return withTimeoutOrNull(8_000) {
      suspendCancellableCoroutine<Location?> { continuation ->
        val cancel = android.os.CancellationSignal()
        continuation.invokeOnCancellation { cancel.cancel() }
        runCatching {
            manager.getCurrentLocation(provider, cancel, context.mainExecutor) { continuation.resume(it) }
          }
          .onFailure { continuation.resume(null) }
      }
    } ?: last
  }

  private companion object {
    const val KEY = "weather-v1"
    const val FRESH_MS = 30 * 60 * 1000L
  }
}
