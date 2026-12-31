// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import kotlin.test.*

class WeatherTest {
  @Test
  fun readsOpenMeteoConditionsAndSunTimes() {
    val body = """{"current":{"time":"2026-10-19T18:00","weather_code":63,"temperature_2m":24.6},"daily":{"time":["2026-10-19"],"sunrise":["2026-10-19T05:42"],"sunset":["2026-10-19T17:21"]}}"""
    val weather = Weather.parse(body, 1L)
    assertEquals(Conditions.RAIN, weather.conditions)
    assertEquals(25, weather.temperature)
    assertEquals(5 * 60 + 42, weather.sunrise)
    assertEquals(17 * 60 + 21, weather.sunset)
    assertEquals(weather, Weather.decode(weather.encode()))
  }

  @Test
  fun weatherCodesMapToWhatTheSkyDraws() {
    assertEquals(Conditions.CLEAR, Conditions.ofCode(0))
    assertEquals(Conditions.PARTLY, Conditions.ofCode(2))
    assertEquals(Conditions.FOG, Conditions.ofCode(45))
    assertEquals(Conditions.SNOW, Conditions.ofCode(73))
    assertEquals(Conditions.STORM, Conditions.ofCode(95))
    assertTrue(Conditions.DRIZZLE.wet && !Conditions.CLOUDY.wet)
  }
}
