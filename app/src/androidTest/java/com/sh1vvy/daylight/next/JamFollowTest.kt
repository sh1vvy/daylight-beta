package com.sh1vvy.daylight.next

import android.content.ComponentName
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.QueueEntry
import com.sh1vvy.daylight.next.jam.JamClient
import com.sh1vvy.daylight.next.jam.JamIdentity
import com.sh1vvy.daylight.next.jam.JamLink
import com.sh1vvy.daylight.next.jam.JamOp
import com.sh1vvy.daylight.next.jam.JamSeat
import com.sh1vvy.daylight.next.jam.JamSeats
import com.sh1vvy.daylight.next.playback.mediaItem
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real listening service following a real Jam on jam.streamdaylight.tech. The other phone is
 * a second JamClient in this process. Needs the network; plays real songs.
 */
@RunWith(AndroidJUnit4::class)
class JamFollowTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app
    get() = context.applicationContext as DaylightApp
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var controller: MediaController? = null
  private var foreground: ActivityScenario<MainActivity>? = null

  private class Memory : JamSeats {
    var seat: JamSeat? = null
    override fun load() = seat
    override fun save(seat: JamSeat?) { this.seat = seat }
  }

  private fun <T> main(block: () -> T): T {
    val value = AtomicReference<T>()
    instrumentation.runOnMainSync { value.set(block()) }
    return value.get()
  }

  private fun await(message: String, timeout: Long = 30_000, predicate: () -> Boolean) {
    val end = System.currentTimeMillis() + timeout
    while (System.currentTimeMillis() < end) {
      if (main(predicate)) return
      Thread.sleep(50)
    }
    fail("$message — ${main(::describe)}")
  }

  private fun describe(): String {
    val p = controller ?: return "no player"
    val ids = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId.take(6) }
    return "player: ${p.currentMediaItem?.mediaId?.take(6)} of $ids, playing=${p.isPlaying} pwr=${p.playWhenReady} " +
      "state=${p.playbackState} pos=${p.currentPosition} err=${p.playerError?.errorCodeName}; " +
      "room: ${app.jam.state.value?.let { "${it.link} ${it.play}" }}; clock ready=${app.jam.clock.ready} rtt=${app.jam.clock.rtt}"
  }

  @After
  fun tidy() {
    runBlocking { runCatching { app.jam.leave() } }
    main { controller?.release() }
    foreground?.close()
    scope.cancel()
  }

  @Test
  fun followsTheRoomAndTellsIt() {
    val songs = runBlocking { app.provider.search("Olivia Dean") }.filter { it.isPlayableMusic }.distinctBy { it.key }.take(4)
    assertTrue("need four catalog songs, got ${songs.size}", songs.size == 4)
    val entries = songs.map { QueueEntry.of(it) }
    val (a, b, c, d) = entries

    // Joining happens with Daylight open; Android 15 gives audio focus only to a foreground app.
    foreground = ActivityScenario.launch(MainActivity::class.java)
    val player = main {
      MediaController.Builder(context, SessionToken(context, ComponentName(context, ListeningService::class.java))).buildAsync()
    }.get(15, TimeUnit.SECONDS).also { controller = it }

    // The other phone starts a Jam with three songs, playing.
    val partner = JamClient(Memory(), scope)
    val stamp = System.currentTimeMillis()
    val code = runBlocking { partner.start(JamIdentity("Partner", "follow-partner-$stamp")).code }
    await("partner live") { partner.state.value?.link == JamLink.LIVE }
    partner.send(JamOp.Replace(listOf(a, b, c), playing = true))
    await("room has the queue") { partner.state.value?.queue?.size == 3 }

    // This phone joins: its player becomes the room's.
    runBlocking { app.jam.join(code, JamIdentity("Emulator", "follow-phone-$stamp")) }
    await("player took the room's queue") {
      (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } == listOf(a.id, b.id, c.id)
    }
    await("playing the room's song", 45_000) { player.currentMediaItem?.mediaId == a.id && player.isPlaying }

    // In step with the room: sample the gap for a while.
    Thread.sleep(4_000)
    val gaps = (1..10).map {
      Thread.sleep(500)
      main {
        val play = partner.state.value!!.play!!
        player.currentPosition - play.positionAt(partner.serverNow())
      }
    }
    Log.i("JamFollowTest", "gap to room (ms): $gaps; rtt ${app.jam.clock.rtt}")
    assertTrue("drifted: $gaps", gaps.takeLast(4).all { abs(it) < 400 })

    // The other phone skips: this one follows.
    partner.send(JamOp.Select(c.id))
    await("followed the partner's skip") { player.currentMediaItem?.mediaId == c.id }

    // This phone goes back one: the room hears it.
    main { player.seekToPreviousMediaItem() }
    await("room took our skip") { partner.state.value?.play?.current == b.id }
    assertEquals("a skip keeps the room playing", true, partner.state.value?.play?.playing)
    await("playing b here") { player.currentMediaItem?.mediaId == b.id && player.isPlaying }

    // This phone adds a song at the end and pauses.
    main { player.addMediaItem(d.mediaItem()) }
    await("room took our song") { partner.state.value?.queue?.map { it.id } == listOf(a.id, b.id, c.id, d.id) }
    main { player.pause() }
    await("room paused") { partner.state.value?.play?.playing == false }

    // The other phone plays again: this one starts too.
    partner.send(JamOp.Play())
    await("resumed with the room", 20_000) { player.isPlaying }
    assertEquals(b.id, main { player.currentMediaItem?.mediaId })

    // The song ends here: this phone moves the room on, once.
    val length = main { player.duration }
    assertTrue("song length known", length > 10_000)
    val rev = partner.state.value!!.play!!.rev
    partner.send(JamOp.Seek(length - 3_000))
    await("room moved on when the song ended", 20_000) { partner.state.value?.play?.current == c.id }
    Thread.sleep(1_000)
    assertEquals("one seek + one advance", rev + 2, partner.state.value?.play?.rev)
    await("playing c here") { player.currentMediaItem?.mediaId == c.id && player.isPlaying }

    runBlocking { partner.leave() }
    await("partner gone") { app.jam.state.value?.people?.size == 1 }
    // Left alone in the Jam, the music carries on here.
    assertTrue("still playing after the partner left", main { player.playWhenReady })
  }

  @Test
  fun partnerStartsTheMusicWhileDaylightIsInTheBackground() {
    val songs = runBlocking { app.provider.search("Olivia Dean") }.filter { it.isPlayableMusic }.distinctBy { it.key }.take(2)
    assertTrue("need two catalog songs", songs.size == 2)
    val entries = songs.map { QueueEntry.of(it) }

    foreground = ActivityScenario.launch(MainActivity::class.java)
    val player = main {
      MediaController.Builder(context, SessionToken(context, ComponentName(context, ListeningService::class.java))).buildAsync()
    }.get(15, TimeUnit.SECONDS).also { controller = it }

    // A paused Jam: nothing has played on this phone yet.
    val partner = JamClient(Memory(), scope)
    val stamp = System.currentTimeMillis()
    val code = runBlocking { partner.start(JamIdentity("Partner", "bg-partner-$stamp")).code }
    await("partner live") { partner.state.value?.link == JamLink.LIVE }
    partner.send(JamOp.Replace(entries, playing = false))
    await("room has the queue") { partner.state.value?.queue?.size == 2 }
    runBlocking { app.jam.join(code, JamIdentity("Emulator", "bg-phone-$stamp")) }
    await("player took the room's queue") { player.mediaItemCount == 2 && !player.playWhenReady }

    // Daylight leaves the screen.
    foreground?.close()
    foreground = null
    Thread.sleep(3_000)
    val services = shell("dumpsys activity services ${context.packageName}/.ListeningService")
    Log.i("JamFollowTest", "service in background: " + services.lines().filter { "isForeground" in it }.joinToString { it.trim() })

    // The other phone presses play.
    partner.send(JamOp.Play())
    await("music started from the other phone", 30_000) { player.isPlaying }
  }

  private fun shell(command: String): String =
    instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
      android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }
}
