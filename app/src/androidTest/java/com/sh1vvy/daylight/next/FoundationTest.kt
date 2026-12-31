// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next

import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.content.ComponentName
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.LibraryStore
import com.sh1vvy.daylight.next.playback.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoundationTest {
  private var foreground: ActivityScenario<MainActivity>? = null

  // Only UI-initiated playback tests launch an Activity. Process-restart fixtures stay in the
  // background and resume through a real system media-key event.
  private fun foregroundPlayer() {
    foreground = ActivityScenario.launch(MainActivity::class.java)
  }

  @After
  fun closeForegroundPlayer() {
    foreground?.close()
  }

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app
    get() = context.applicationContext as DaylightApp

  private fun <T> main(block: () -> T): T {
    val value = AtomicReference<T>()
    instrumentation.runOnMainSync { value.set(block()) }
    return value.get()
  }

  private fun await(message: String, timeout: Long = 20_000, predicate: () -> Boolean) {
    val end = System.currentTimeMillis() + timeout
    while (System.currentTimeMillis() < end) {
      if (main(predicate)) return
      Thread.sleep(50)
    }
    fail(message)
  }

  private fun connect(): MediaController {
    val future = main {
      MediaController.Builder(
          context,
          SessionToken(context, ComponentName(context, ListeningService::class.java)),
        )
        .buildAsync()
    }
    return future.get(15, TimeUnit.SECONDS)
  }

  private fun fixture(): Track {
    val file = File(context.filesDir, "foundation-tone.wav")
    if (!file.exists()) {
      val rate = 16_000
      val samples = rate * 30
      val data = samples * 2
      val bytes = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
      bytes
        .put("RIFF".toByteArray())
        .putInt(36 + data)
        .put("WAVEfmt ".toByteArray())
        .putInt(16)
        .putShort(1)
        .putShort(1)
        .putInt(rate)
        .putInt(rate * 2)
        .putShort(2)
        .putShort(16)
        .put("data".toByteArray())
        .putInt(data)
      repeat(samples) {
        bytes.putShort((kotlin.math.sin(it * 2 * Math.PI * 220 / rate) * 300).toInt().toShort())
      }
      file.writeBytes(bytes.array())
    }
    return Track(
      "fixture",
      file.toURI().toString(),
      "Foundation tone",
      "Daylight",
      durationMs = 30_000,
    )
  }

  private fun checkpoint(controller: MediaController) {
    val future = main {
      controller.sendCustomCommand(
        SessionCommand(ListeningService.CHECKPOINT, android.os.Bundle.EMPTY),
        android.os.Bundle.EMPTY,
      )
    }
    assertEquals(SessionResult.RESULT_SUCCESS, future.get(15, TimeUnit.SECONDS).resultCode)
  }

  private fun playFromSystemNotification(controller: MediaController) {
    // Preparing publishes Media3's paused media notification without starting audio or an Activity.
    main { controller.prepare() }
    await("Paused media notification was not published") {
      controller.playbackState == androidx.media3.common.Player.STATE_READY &&
        context.getSystemService(NotificationManager::class.java).activeNotifications.any {
          it.notification.actions.orEmpty().any { action -> action.title.toString() == "Play" }
        }
    }
    assertTrue(
      instrumentation.uiAutomation.performGlobalAction(
        AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
      )
    )
    val end = System.currentTimeMillis() + 10_000
    while (System.currentTimeMillis() < end) {
      val nodes = ArrayDeque<AccessibilityNodeInfo>()
      instrumentation.uiAutomation.rootInActiveWindow?.let(nodes::add)
      while (nodes.isNotEmpty()) {
        val node = nodes.removeFirst()
        if (
          node.packageName == "com.android.systemui" &&
            node.contentDescription?.toString()?.equals("Play", ignoreCase = true) == true
        ) {
          var action: AccessibilityNodeInfo? = node
          while (action != null && !action.isClickable) action = action.parent
          if (action?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        }
        repeat(node.childCount) { node.getChild(it)?.let(nodes::add) }
      }
      Thread.sleep(100)
    }
    fail("System UI's media Play control was unavailable")
  }

  @Test
  fun metadataUpdatesKeepLikesAndDuplicateQueueOccurrencesAcrossDatabaseReopen() = runBlocking {
    val name = "foundation-${System.nanoTime()}.db"
    var store = LibraryStore(context, name)
    try {
      val track =
        Track(
          "youtube",
          "12345678901",
          "Title",
          "Artist",
          "https://example.invalid/cover.jpg",
          90_000,
          TrackProvenance.MUSIC_CATALOG_AUDIO,
          "MPREalbum",
          "An album",
        )
      val first = QueueEntry.of(track)
      val second = QueueEntry.of(track)
      store.initialize()
      store.toggleLike(track)
      store.saveSession(ListeningSession(listOf(first, second), second.id, 12_345))
      store.writeSearch("title", listOf(track.copy(title = "Updated title")))
      store.setTheme("pink")
      store.close()
      store = LibraryStore(context, name)
      store.initialize()
      assertEquals(track.copy(title = "Updated title"), store.likes.value.single())
      assertEquals("Updated title", store.likes.value.single().title)
      val restored = store.loadSession()
      assertEquals(listOf(first.id, second.id), restored.entries.map { it.id })
      assertEquals(second.id, restored.currentId)
      assertEquals(12_345, restored.positionMs)
      assertEquals("pink", store.theme.value)
      assertEquals("Updated title", store.readSearch("title")!!.single().title)
      // An older cached record cannot erase newly verified catalog proof or its album metadata.
      store.writeSearch(
        "legacy-write",
        listOf(
          track.copy(
            title = "Stale video metadata",
            provenance = TrackProvenance.UNVERIFIED,
            albumId = null,
            albumTitle = null,
          )
        ),
      )
      assertEquals(track.copy(title = "Updated title"), store.loadSession().current!!.track)
      assertEquals(track.copy(title = "Updated title"), store.readSearch("legacy-write")!!.single())
      // A position-only checkpoint must preserve queue identity and references.
      store.saveSession(restored.copy(positionMs = 15_000))
      store.saveSession(restored.copy(positionMs = 17_000))
      repeat(45) { store.writeSearch("query-$it", listOf(track.copy(sourceId = "id-$it"))) }
      assertEquals(2, store.loadSession().entries.size)
      assertEquals(1, store.likes.value.size)
      assertEquals(17_000, store.loadSession().positionMs)
      assertNull(store.readSearch("title"))
    } finally {
      store.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun nativePlaybackQueueEditsAndCheckpointUseStableIdentity() {
    foregroundPlayer()
    val controller = connect()
    try {
      val track = fixture()
      val first = QueueEntry.of(track)
      val second = QueueEntry.of(track)
      val third = QueueEntry.of(track)
      main {
        controller.volume = 0f
        controller.setMediaItems(listOf(first, second, third).map { it.mediaItem() }, 1, 0)
        controller.prepare()
        controller.play()
      }
      await("Native playback did not become ready") {
        controller.isPlaying && controller.currentPosition > 200
      }
      main {
        controller.pause()
        controller.seekTo(4_567)
        controller.moveMediaItem(0, 2)
      }
      await("Reorder lost the current occurrence") {
        controller.currentMediaItem?.mediaId == second.id && controller.currentMediaItemIndex == 0
      }
      main { controller.removeMediaItem(2) }
      checkpoint(controller)
      val saved = runBlocking { app.library.loadSession() }
      assertEquals(listOf(second.id, third.id), saved.entries.map { it.id })
      assertEquals(second.id, saved.currentId)
      assertTrue(saved.positionMs in 4_400..4_800)
      assertFalse(main { controller.isPlaying })
    } finally {
      main { controller.release() }
    }
  }

  @Test
  fun liveYouTubePlaybackAdvancesUsingNewProvider() = runBlocking {
    Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
    foregroundPlayer()
    val track = app.provider.search("Daft Punk Instant Crush").first()
    val controller = connect()
    try {
      main {
        controller.volume = 0f
        controller.setMediaItem(QueueEntry.of(track).mediaItem())
        controller.prepare()
        controller.play()
      }
      await("Live YouTube audio did not advance", 60_000) {
        controller.isPlaying && controller.currentPosition > 1_000
      }
      assertNull(main { controller.playerError })
      main { controller.pause() }
      checkpoint(controller)
    } finally {
      main { controller.release() }
    }
  }

  @Test
  fun prepareProcessRestartFixture() {
    Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("stage") == "prepare")
    val controller = connect()
    try {
      val track = fixture()
      val entries = List(3) { QueueEntry.of(track) }
      main { controller.setMediaItems(entries.map { it.mediaItem() }, 1, 6_789) }
      checkpoint(controller)
      runBlocking {
        if (app.library.likes.value.none { it.key == track.key }) app.library.toggleLike(track)
        app.library.setTheme("dark")
      }
      File(context.filesDir, "foundation-expected.txt")
        .writeText(entries.joinToString("\n") { it.id })
    } finally {
      main { controller.release() }
    }
  }

  @Test
  fun verifyFreshProcessRestoresPausedAndCanResumeWithoutNetwork() {
    Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("stage") == "verify")
    val expected = File(context.filesDir, "foundation-expected.txt").readLines()
    val controller = connect()
    try {
      await("Fresh process did not restore queue") { controller.mediaItemCount == 3 }
      assertEquals(
        expected,
        main { (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId } },
      )
      assertEquals(expected[1], main { controller.currentMediaItem?.mediaId })
      assertEquals(6_789, main { controller.currentPosition })
      assertFalse(main { controller.playWhenReady })
      runBlocking { app.library.initialize() }
      assertTrue(app.library.likes.value.any { it.title == "Foundation tone" })
      main { controller.volume = 0f }
      if (InstrumentationRegistry.getArguments().getString("resume") == "notification") {
        playFromSystemNotification(controller)
      } else {
        // A headset/lock-screen media command is an actual background user entry point. A fresh
        // app-owned controller.play() from an otherwise invisible process has no such permission.
        val now = SystemClock.uptimeMillis()
        assertTrue(
          instrumentation.uiAutomation.injectInputEvent(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0),
            true,
          )
        )
        assertTrue(
          instrumentation.uiAutomation.injectInputEvent(
            KeyEvent(now, now + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0),
            true,
          )
        )
      }
      await("Restored local audio did not resume offline") {
        controller.isPlaying && controller.currentPosition > 7_000
      }
      main { controller.pause() }
      checkpoint(controller)
    } finally {
      main { controller.release() }
      if (InstrumentationRegistry.getArguments().getString("resume") == "notification")
        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }
  }
}
