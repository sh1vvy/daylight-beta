// Copyright (C) 2026 sh1vvy. Original Daylight navigation regression checks.
package com.sh1vvy.daylight.next

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.ArtistRepository
import com.sh1vvy.daylight.youtube.CatalogJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SpaceNavigationTest {
  @get:Rule val scene = createAndroidComposeRule<MainActivity>()

  @Test
  fun nativeSwipesAndAccessibleTabsPreserveSelectionAndOpenCachedPublicArtist(): Unit =
    runBlocking {
      val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as DaylightApp
      lateinit var model: DaylightModel
      scene.runOnIdle { model = ViewModelProvider(scene.activity)[DaylightModel::class.java] }
      scene.waitUntil(10_000) { model.experience.value.ready }
      val id = "UC" + "a".repeat(22)
      val artist = CatalogCard(id, "Navigation artist", kind = "artist", browseId = id)
      val previous = app.library.cache("guest", "music-v1:discover")
      val profile =
        ArtistProfile(
          id,
          artist.title,
          tracks = listOf(Track("fixture", "song", "Public song", artist.title)),
        )
      val catalog =
        object : ArtistCatalog {
          override suspend fun searchArtists(query: String) = listOf(artist)

          override suspend fun profile(id: String, name: String) = profile

          override suspend fun visuals(name: String): ArtistVisuals? = null
        }
      try {
        ArtistRepository(app, catalog).load(id, artist.title) {}
        app.library.cache(
          "guest",
          "music-v1:discover",
          CatalogJson.encodeHome(
            HomeFeed(listOf(HomeSection("navigation", "For this test", listOf(artist))))
          ),
        )
        app.experience.signOut()
        scene.waitUntil(10_000) {
          !model.experience.value.welcome &&
            model.experience.value.discover.sections.firstOrNull()?.id == "navigation"
        }
        fun selected(tag: String) =
          scene.waitUntil(5_000) {
            scene
              .onAllNodesWithTag(tag)
              .fetchSemanticsNodes()
              .firstOrNull()
              ?.config
              ?.getOrElse(SemanticsProperties.Selected) { false } == true
          }
        scene.onNodeWithTag("dock-discover").performClick()
        selected("dock-discover")
        scene
          .onNodeWithTag("dock-discover")
          .assertIsSelected()
          .assertHeightIsAtLeast(48.dp)
          .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        scene.onNodeWithTag("discover-$id").performClick()
        scene.waitUntil(5_000) { model.artist.value.profile?.id == id }
        scene.onNodeWithTag("public-artist-page").assertIsDisplayed()
        scene.runOnIdle {
          assertEquals("Public song", model.artist.value.profile?.tracks?.single()?.title)
        }
        scene.onNodeWithContentDescription("Back").performClick()
        scene.onNodeWithTag("discover-$id").assertIsDisplayed()
        scene.onNodeWithTag("dock-discover").assertIsSelected()
        scene.onNodeWithTag("dock-library").performClick()
        selected("dock-library")
        scene.activityRule.scenario.recreate()
        scene.onNodeWithTag("dock-library").assertIsSelected()
        scene.onNodeWithTag("dock-home").performClick()
        selected("dock-home")
        scene.onNodeWithTag("open-search").performClick()
        scene.onNodeWithTag("search-field").assertIsFocused()
        scene.onNodeWithTag("search-close").performClick()
        scene.onNodeWithTag("dock-home").assertIsSelected()
      } finally {
        app.library.cache("guest", "music-v1:discover", previous ?: CatalogJson.encodeHome(HomeFeed()))
        app.experience.signOut()
      }
    }
}
