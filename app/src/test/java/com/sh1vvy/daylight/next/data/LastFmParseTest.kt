// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.json.JSONObject

class LastFmParseTest {
  private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

  @Test
  fun signsSortedParamsWithoutFormat() {
    val sig = LastFmParse.sign(mapOf("token" to "t1", "method" to "auth.getSession", "api_key" to "k", "format" to "json"), "s")
    assertEquals(md5("api_keykmethodauth.getSessiontokent1s"), sig)
  }

  @Test
  fun signsBatchKeysInAsciiOrder() {
    val params = mapOf("artist[10]" to "b", "artist[1]" to "a", "method" to "track.scrobble")
    assertEquals(md5("artist[10]bartist[1]amethodtrack.scrobbleS"), LastFmParse.sign(params, "S"))
  }

  @Test
  fun readsErrors() {
    val e = LastFmParse.error(JSONObject("""{"error":14,"message":"Unauthorized Token"}"""))!!
    assertEquals(14, e.code)
    assertNull(LastFmParse.error(JSONObject("""{"session":{}}""")))
  }

  @Test
  fun recentSkipsNowPlayingAndBlankImages() {
    val json =
      JSONObject(
        """
        {"recenttracks":{"track":[
          {"artist":{"name":"Olivia Dean","mbid":""},"name":"Nice To Each Other","album":{"#text":"The Art of Loving"},
           "image":[{"#text":"https://x/34s/a.jpg","size":"small"},{"#text":"https://x/300x300/a.jpg","size":"extralarge"}],
           "@attr":{"nowplaying":"true"},"loved":"0"},
          {"artist":{"name":"Prateek Kuhad","mbid":"m1"},"name":"cold/mess","album":{"#text":""},"mbid":"",
           "image":[{"#text":"https://x/300x300/2a96cbd8b46e442fc41c2b86b821562f.png"}],
           "date":{"uts":"1760000000","#text":"9 Oct 2025"},"loved":"1"}
        ],"@attr":{"user":"sh1vvy","page":"1","perPage":"200","totalPages":"42","total":"8301"}}}
        """
      )
    val page = LastFmParse.recent(json)
    assertEquals(42, page.totalPages)
    assertEquals(8301L, page.total)
    assertEquals(1, page.scrobbles.size)
    val s = page.scrobbles.single()
    assertEquals("Prateek Kuhad", s.artist)
    assertEquals("cold/mess", s.title)
    assertNull(s.album)
    assertNull(s.image)
    assertEquals(1_760_000_000_000L, s.at)
    assertEquals(true, s.loved)
  }

  @Test
  fun singleItemComesAsObject() {
    val json = JSONObject("""{"topartists":{"artist":{"name":"Olivia Dean","playcount":"412"}}}""")
    assertEquals(listOf(LastFmTop("Olivia Dean", null, 412)), LastFmParse.top(json, "topartists", "artist"))
  }

  @Test
  fun keepsOnlyTheImageFileName() {
    val url = "https://lastfm-img.freetls.fastly.net/i/u/300x300/51b8cd76546763550af19d0937cae80a.jpg"
    assertEquals("51b8cd76546763550af19d0937cae80a.jpg", LastFmParse.imageKey(url))
    assertEquals(url, LastFmParse.imageUrl(LastFmParse.imageKey(url)))
    assertEquals("https://lastfm-img.freetls.fastly.net/i/u/500x500/a.jpg", LastFmParse.imageUrl("a.jpg", "500x500"))
    // Anywhere else stays whole.
    assertEquals("https://example.com/a.jpg", LastFmParse.imageUrl(LastFmParse.imageKey("https://example.com/a.jpg")))
  }

  @Test
  fun readsUser() {
    val json = JSONObject("""{"user":{"name":"sh1vvy","playcount":"8301","registered":{"unixtime":"1500000000","#text":1500000000},"image":[]}}""")
    assertEquals(LastFmUser("sh1vvy", 8301, 1_500_000_000_000L, null), LastFmParse.user(json))
  }
}
