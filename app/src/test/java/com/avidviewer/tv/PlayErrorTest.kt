@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv

import android.app.Application
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.upstream.Loader
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.VodItem
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.PlaybackMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** Dec 30, 2026 (owner): a title that stops says why in words, readable over the picture, and its buttons work. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class PlayErrorTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var vm: AppViewModel

    private fun settle(ms: Long = 200) = repeat(3) {
        rule.waitForIdle()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        Thread.sleep(40)
    }

    private fun key(k: Key) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, k.nativeKeyCode, 0))
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, k.nativeKeyCode, 0))
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) = runCatching {
        settle()
        rule.runOnUiThread {
            val v = rule.activity.window.decorView
            val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
            File("build/reports/tests/testDebugUnitTest/screens").apply { mkdirs() }.resolve("$name.png").outputStream()
                .use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }.onFailure { println("screenshot $name skipped: $it") }

    private fun has(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun log(kind: String) = vm.playbackLog.entries().filter { it.kind == kind }.map { it.text }

    private val unreadable = PlaybackException("Source error", Loader.UnexpectedLoaderException(IllegalStateException("bad sample")), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
    private val pid = TestData.P1
    private val one = VodItem("$pid:stop1", pid, "movie", "Stopping Movie", null, "http://127.0.0.1:9/s1.mp4", category = "Movies")
    private val two = VodItem("$pid:stop2", pid, "movie", "4K - Stopping Movie", null, "http://127.0.0.1:9/s2.mp4", category = "Movies 4K")

    private fun open(vararg items: VodItem) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        vm = AppViewModel(app)
        rule.setContent { androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) { AppRoot(vm) } }
        for (i in 1..100) { settle(); if (vm.currentKey != null) break }
        rule.runOnIdle { vm.setTheme("roast"); vm.catalog.replace(pid, items.asSequence()) { false } }
        for (i in 1..50) { settle(); if (vm.versionsOfItem(one).size == items.size) break }
        assertEquals(items.size, vm.versionsOfItem(one).size)
        rule.runOnIdle { vm.playVod(one) }
        settle()
    }

    /** The stand-in address refuses connections, so the title's own quiet tries are stopped before each error. */
    private fun fail(e: PlaybackException, played: Boolean) = rule.runOnIdle {
        vm.player.stop()
        if (played) vm.playingAgainForTests()
        vm.playerFailedForTests(e)
    }

    @Test
    fun aTitleThatStopsSaysWhyAndOkAndRightOpenItAgain() {
        open(one, two)
        fail(unreadable, played = true)
        settle()
        assertEquals("The app couldn't read the video past this point. This copy may be damaged.", vm.playerError)
        assertTrue(has("This title stopped playing"))
        assertTrue(has("Press OK to try again, or ▶ to skip ahead 30 seconds. For another version, press Back."))
        assertFalse("no code on the screen", has("ERROR_CODE"))
        assertFalse("the bar doesn't say it is loading", has("Loading…"))
        shot("40-title-stopped")

        rule.runOnIdle { vm.player.seekTo(600_000) }
        key(Key.DirectionCenter)
        assertEquals(listOf("Opened again by the viewer."), log(PlaybackLog.RECOVER).filter { it.startsWith("Opened again") })
        assertEquals("where it stopped", 600_000L, vm.player.currentPosition)
        assertNull(vm.playerError)
        assertTrue("opened again", vm.player.playbackState != Player.STATE_IDLE && vm.player.playWhenReady)

        fail(unreadable, played = true)
        key(Key.DirectionRight)
        assertEquals("30 s further on", 630_000L, vm.player.currentPosition)
        assertTrue(log(PlaybackLog.RECOVER).any { it == "Opened again by the viewer, 30 s from where it stopped." })
        assertNull(vm.playerError)
        assertTrue(vm.player.playbackState != Player.STATE_IDLE)
        assertEquals("still the same title", one.key, vm.vodPlaying?.key)
        // Without an error the button only skips.
        assertFalse(vm.retryTitle(30_000))
    }

    @Test
    fun aTitleThatNeverPlayedWithoutOtherVersionsOffersOnlyWhatWorks() {
        open(one)
        fail(unreadable, played = false)
        settle()
        assertEquals("The app couldn't read this video. This copy may be damaged.", vm.playerError)
        assertTrue(has("This title won't play"))
        assertTrue(has("Press OK to try again."))
        assertFalse(has("skip ahead")); assertFalse(has("another version"))
        shot("41-title-wont-play")
    }

    @Test
    fun aLiveChannelsMessageHasNoCodeAndNoTitleButtons() {
        open(one)
        rule.runOnIdle { vm.closeFullScreen() }
        settle()
        assertNull(vm.vodPlaying)
        val (text, refused) = vm.playErrorText(unreadable)
        assertEquals("Can't play this channel. The app couldn't read this channel's stream. Try another channel, or switch Stream format in Settings.", text)
        assertFalse(refused)
        assertFalse("nothing to open again", vm.retryTitle())
    }

    @Test
    fun theCauseIsSaidInWordsAndLoggedInDetail() {
        open(one)
        fun words(e: PlaybackException) = vm.plainCause(e, title = true)
        assertEquals("The TV ran out of memory for this video.", words(PlaybackException("x", Loader.UnexpectedLoaderException(OutOfMemoryError()), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)))
        assertEquals("The video stopped arriving.", words(PlaybackException("x", IOException("closed"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)))
        assertEquals("This TV had a problem decoding the video.", words(PlaybackException("x", null, PlaybackException.ERROR_CODE_DECODING_FAILED)))
        assertEquals("The video player had a problem.", words(PlaybackException("x", null, PlaybackException.ERROR_CODE_UNSPECIFIED)))
        val logged = PlaybackMonitor.describe(Loader.UnexpectedLoaderException(IllegalStateException("bad sample")))
        assertTrue(logged, logged.startsWith("the app couldn't read the data (IllegalStateException: bad sample, at "))
        val address = PlaybackMonitor.describe(Loader.UnexpectedLoaderException(IllegalArgumentException("http://user:pass@host/1.mp4")))
        assertFalse("never an address", address.contains("host"))
        assertNotNull(vm.vodPlaying)
    }

    /** Jan 1, 2027: a title that keeps freezing says why it stands still while more is loaded. */
    @Test
    fun aTitleThatArrivesSlowlySaysSoAndItsSkipsAreLogged() {
        open(one)
        fun says() = rule.onAllNodesWithTag("arriving-slowly").fetchSemanticsNodes().isNotEmpty()
        assertEquals(1, log(PlaybackLog.DEVICE).count { it == "Opened at the start." })
        assertFalse(says())
        rule.runOnIdle { vm.playback.onSlowTitle!!(true) }
        settle()
        assertTrue(says())
        assertTrue(has("This video is arriving slowly. Loading more before it plays on…"))
        shot("42-title-arriving-slowly")
        rule.runOnIdle { vm.playback.onSlowTitle!!(false) }
        settle()
        assertFalse(says())
        rule.runOnIdle { vm.player.seekTo(600_000); vm.playback.logSent() }
        key(Key.DirectionLeft)
        rule.runOnIdle { vm.playback.logSent() }
        assertTrue(log(PlaybackLog.DEVICE).toString(), log(PlaybackLog.DEVICE).any { it == "The viewer skipped back from 10:00 to 9:50." })
    }
}
