package com.sh1vvy.daylight.baselineprofile

import android.annotation.SuppressLint
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.os.ParcelFileDescriptor
import androidx.benchmark.Outputs
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The paths that should run at full speed straight after an install or update. Run with
 * `./gradlew :app:generateBaselineProfile -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`
 * on a phone that is signed in and has a library (Liked songs, a few artists).
 *
 * Every tap lands on a page or a dock item, never a song row or a play button: a stray tap plays
 * music. The journeys find things by their words and descriptions, so they don't depend on a
 * screen size, but they do expect English.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    /** Cold start through the butterfly to Home; also feeds the startup profile (dex layout). */
    @Test
    fun startup() = rule.collectOnAnyPhone("startup", maxIterations = 5, includeInStartupProfile = true) {
        launchHome()
    }

    @Test
    fun journeys() = rule.collectOnAnyPhone("journeys", maxIterations = 3) {
        launchHome()
        openAndCloseThePlayer()
        dockTo("Discover")
        dockTo("Library")
        libraryPlaylists()
        libraryArtist()
        dockTo("Home")
        searchAlbumAndArtist()
    }
}

private const val PACKAGE = "com.sh1vvy.daylight.next"
private const val DUMPED = "/data/misc/profman/$PACKAGE-primary.prof.txt"

/**
 * [BaselineProfileRule.collect], plus a way round Android 17 (seen on the OnePlus, 2026-10): the
 * library moves the dumped profile into the test app's `Android/media` folder from the shell, and
 * the shell may no longer write there ("Bad address"), so every run fails after the first pass.
 * When that happens the dump is still in place: read it through UiAutomation and write it where
 * the Gradle plugin collects it, named the way the plugin looks for.
 */
@SuppressLint("RestrictedApi")
private fun BaselineProfileRule.collectOnAnyPhone(
    name: String,
    maxIterations: Int,
    includeInStartupProfile: Boolean = false,
    block: MacrobenchmarkScope.() -> Unit,
) {
    try {
        collect(PACKAGE, maxIterations = maxIterations, stableIterations = 2, includeInStartupProfile = includeInStartupProfile, profileBlock = block)
    } catch (e: IllegalStateException) {
        if (e.message?.contains(DUMPED) != true) throw e
        // As the library does: drop inline-cache lines ("[…", "+…"), which older ART can't read.
        val rules = shell("cat $DUMPED").lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("[") && !it.contains("+") }
            .distinct().sorted().joinToString("\n")
        check(rules.isNotBlank()) { "The dumped profile was empty" }
        val stem = "BaselineProfileGenerator_$name"
        val date = Outputs.dateToFileName()
        val files = listOfNotNull("$stem-baseline-prof-$date.txt", "$stem-startup-prof-$date.txt".takeIf { includeInStartupProfile })
        files.forEach { file -> Outputs.writeFile(file) { it.writeText(rules) } }
        // The Gradle plugin only collects files announced to the IDE as links in the results.
        val summary = (listOf(stem) + files.map { "[$it](file://$it)" }).joinToString("\n")
        val dir = Outputs.outputDirectory.absolutePath
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("android.studio.v2display.benchmark", summary)
            putString("android.studio.v2display.benchmark.outputDirPath", dir)
            putString("android.studio.v3display.benchmark", summary)
            putString("android.studio.v3display.benchmark.outputDirPath", dir)
        })
    }
}

private fun shell(command: String): String {
    val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
}
private const val WAIT = 10_000L

private fun MacrobenchmarkScope.launchHome() {
    pressHome()
    startActivityAndWait()
    // Dawn's swirl (or the short flight home) ends with the dock on screen; Library is an icon
    // there unless it was the tab left open.
    check(device.wait(Until.hasObject(By.desc(Pattern.compile("Library|Discover"))), 20_000)) { "Home never appeared" }
    device.waitForIdle()
}

private fun MacrobenchmarkScope.find(selector: BySelector): UiObject2? =
    device.wait(Until.findObject(selector), WAIT).also { if (it == null) Log.w(TAG, "Not found: $selector") }

private const val TAG = "DaylightProfile"

private fun MacrobenchmarkScope.dockTo(name: String) {
    val item = device.findObject(By.desc(name))
    if (item != null) item.click() else device.findObject(By.text(name))?.click()
    device.waitForIdle()
    Thread.sleep(800)
}

private fun MacrobenchmarkScope.back() {
    device.pressBack()
    device.waitForIdle()
    Thread.sleep(700)
}

/** Swipes up the page, as a thumb would, [times] times. */
private fun MacrobenchmarkScope.scrollDown(times: Int) {
    val w = device.displayWidth
    val h = device.displayHeight
    repeat(times) {
        device.swipe(w / 2, (h * 0.70).toInt(), w / 2, (h * 0.25).toInt(), 6)
        Thread.sleep(250)
    }
    device.waitForIdle()
}

private fun MacrobenchmarkScope.scrollUp(times: Int) {
    val w = device.displayWidth
    val h = device.displayHeight
    repeat(times) {
        device.swipe(w / 2, (h * 0.25).toInt(), w / 2, (h * 0.70).toInt(), 6)
        Thread.sleep(250)
    }
    device.waitForIdle()
}

/** The mini player's text opens the player; its own play button is left alone. */
private fun MacrobenchmarkScope.openAndCloseThePlayer() {
    Log.i(TAG, "openAndCloseThePlayer")
    val h = device.displayHeight
    val button = device.findObjects(By.desc(Pattern.compile("Play|Pause")))
        .firstOrNull { it.visibleBounds.top > h * 0.7 } ?: return giveUp("mini player")
    val b = button.visibleBounds
    device.click(device.displayWidth * 2 / 5, b.centerY())
    find(By.desc("Close player")) ?: return
    Thread.sleep(1_200)
    device.findObject(By.desc("Lyrics"))?.let {
        it.click()
        Thread.sleep(1_500)
        it.click()
        Thread.sleep(800)
    }
    back()
}

/** Liked songs is the long playlist: open it, scroll well down and back, return. */
private fun MacrobenchmarkScope.libraryPlaylists() {
    Log.i(TAG, "libraryPlaylists")
    find(By.text("Playlists"))?.click()
    Thread.sleep(600)
    find(By.text("Liked songs"))?.click() ?: return
    find(By.text("PLAYLIST"))
    Thread.sleep(800)
    scrollDown(8)
    scrollUp(3)
    back()
    // A playlist of your own, if there is one: the row under "New playlist".
    device.findObject(By.text("New playlist"))?.let { newRow ->
        val below = device.findObjects(By.clickable(true))
            .filter { it.visibleBounds.top >= newRow.visibleBounds.bottom }
            .minByOrNull { it.visibleBounds.top }
        if (below != null && below.visibleBounds.top < device.displayHeight * 0.75) {
            below.click()
            Thread.sleep(1_500)
            scrollDown(2)
            back()
        }
    }
}

/** The first artist in Library's Artists, opened, scrolled and closed. */
private fun MacrobenchmarkScope.libraryArtist() {
    Log.i(TAG, "libraryArtist")
    find(By.text("Artists"))?.click() ?: return
    Thread.sleep(800)
    scrollUp(2)
    val chips = device.findObject(By.text("Artists"))?.visibleBounds ?: return giveUp("Artists chip")
    val card = device.findObjects(By.clickable(true))
        .filter { it.visibleBounds.top > chips.bottom + 20 && it.visibleBounds.bottom < device.displayHeight * 0.75 }
        .minByOrNull { it.visibleBounds.top * 10 + it.visibleBounds.left } ?: return giveUp("first artist")
    card.click()
    Thread.sleep(2_000)
    scrollDown(3)
    scrollUp(3)
    back()
}

/** Search from Home's round button: type, switch to Albums, open one, then the best artist. */
private fun MacrobenchmarkScope.searchAlbumAndArtist() {
    Log.i(TAG, "searchAlbumAndArtist")
    scrollUp(3)
    // While Home shows "Refreshing" its header is pulled down and clipped, which hides the button.
    device.wait(Until.gone(By.text("Refreshing")), 15_000)
    val account = find(By.desc("Account")) ?: return
    val a: Rect = account.visibleBounds
    // The round search button sits just left of the avatar. Home may still be settling (the
    // butterfly landing), so look a few times.
    val search = (0 until 10).firstNotNullOfOrNull {
        device.findObjects(By.clickable(true))
            .filter { it.visibleBounds.right <= a.left + 4 && it.visibleBounds.top < a.bottom && it.visibleBounds.bottom > a.top }
            .maxByOrNull { it.visibleBounds.right }
            ?: null.also { Thread.sleep(500) }
    } ?: return giveUp("search button")
    search.click()
    find(By.desc("Close search")) ?: return
    Thread.sleep(600)
    device.executeShellCommand("input text taylor")
    find(By.text("Albums"))
    Thread.sleep(1_500)

    find(By.text("Albums"))?.click()
    val album = find(By.text(Pattern.compile("(Album|Single|EP) • .*")))
    if (album != null) {
        album.click()
        Thread.sleep(2_000)
        scrollDown(1)
        back()
    }

    find(By.text("All"))?.click()
    Thread.sleep(1_000)
    // An artist row's subtitle is "Artist"; tap its name, never the play button beside it.
    val artist = find(By.text("Artist"))
    if (artist != null) {
        val b = artist.visibleBounds
        device.click(b.centerX(), b.top - 20)
        Thread.sleep(2_500)
        scrollDown(3)
        scrollUp(3)
        back()
    }
    device.findObject(By.desc("Close search"))?.click()
    device.waitForIdle()
}

private fun giveUp(at: String) {
    Log.w(TAG, "Gave up at $at")
}
