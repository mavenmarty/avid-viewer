package com.avidviewer.tv

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.NavMode
import com.avidviewer.tv.ui.Screen
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Nov 21, 2026: the live stream stops when no video is on screen (another screen for 10 s, or the main menu for
 * 1.5 s), so a slow TV isn't decoding video nobody sees; the guide then fills the screen until a channel is picked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StopWhenNoVideoTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val made = ArrayList<AppViewModel>()

    @After
    fun stop() {
        made.forEach { it.viewModelScope.cancel() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun idle(ms: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    private fun idleUntil(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for: $what")
            idle(100); Thread.sleep(20)
        }
    }

    /** Dec 19, 2026 (owner): Back on the main menu stays put and asks for a second Back to leave, on any screen. */
    @Test
    fun backOnTheMainMenuOnlyAsksToExit() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.navSelect(Screen.SETTINGS); idle(200)
        vm.navMode = com.avidviewer.tv.ui.NavMode.FULL
        assertTrue(vm.navBack())
        assertEquals("not sent to Live TV", Screen.SETTINGS, vm.screen)
        assertEquals("Press Back again to exit", vm.notice)
        assertFalse("a second Back leaves", vm.navBack())
    }

    /** Dec 19, 2026 (owner): a movie or series from Search opens its page, and Back goes back to the results. */
    @Test
    fun aTitleFromSearchOpensItsPageAndBackReturnsToTheResults() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val pid = vm.channels.first().key.substringBefore(':')
        vm.navSelect(Screen.SEARCH); idle(200)
        for (kind in listOf("movie", "series")) {
            val v = com.avidviewer.tv.data.VodItem("$pid:$kind-1", pid, kind, "Shifting Gears", null, "http://x/$kind")
            vm.openHit(com.avidviewer.tv.ui.Hit(kind, pid, v.name, "", null, vod = v)); idle(200)
            assertEquals("$kind: its page", v, vm.vodDetail)
            assertEquals("$kind: not playing", null, vm.vodPlaying)
            vm.closeVodDetail(); idle(200)
            assertEquals("$kind: back on Search", Screen.SEARCH, vm.screen)
        }
    }

    /** Dec 19, 2026 (owner): back on screen after a night away, the app opens on Continue watching, not last night's channel. */
    @Test
    fun backAfterAWhileOpensOnContinueWatching() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.onAppOpened()
        vm.openFullScreen(vm.channels.first().key, com.avidviewer.tv.ui.PlayContext.GROUP); idle(300)
        assertEquals(Screen.PLAYER, vm.screen)
        vm.stop(); vm.onAppExit()
        val now = System.currentTimeMillis()
        assertFalse("a few minutes away: back where it was", vm.backAfterAWhile(now + 5 * 60_000L))
        assertTrue(vm.backAfterAWhile(now + 8 * 3_600_000L)); idle(300)
        assertEquals(Screen.CONTINUE, vm.screen)
        assertEquals("nothing resumes playing", 0, vm.player.mediaItemCount)
    }

    /** Dec 20, 2026 (owner): 4 hours with no button: "Still watching?"; no answer in a minute stops and goes to Continue watching. */
    @Test
    fun stillWatchingAsksAfterFourHoursAndStopsWhenNobodyAnswers() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        vm.stillWatchingMs = 4 * 3_600_000L // a 5-minute test build tests the same way
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.openFullScreen(vm.channels.first().key, com.avidviewer.tv.ui.PlayContext.GROUP); idle(500)
        val t = android.os.SystemClock.uptimeMillis()
        vm.checkStillWatching(t + 3 * 3_600_000L)
        assertEquals("3 hours: nothing asked", null, vm.stillWatchingAsked)
        vm.checkStillWatching(t + 4 * 3_600_000L + 1)
        assertTrue("asked", vm.stillWatchingAsked != null)
        // A button keeps it playing and starts the 4 hours again.
        vm.keepWatching()
        vm.checkStillWatching(android.os.SystemClock.uptimeMillis() + 60_000L)
        assertEquals(null, vm.stillWatchingAsked)
        assertEquals(Screen.PLAYER, vm.screen)
        // Asked again, nobody answers within a minute: stopped, on Continue watching, and the TV may sleep.
        val t2 = android.os.SystemClock.uptimeMillis() + 5 * 3_600_000L
        vm.checkStillWatching(t2)
        assertTrue(vm.stillWatchingAsked != null)
        vm.checkStillWatching(t2 + 61_000L); idle(300)
        assertEquals(Screen.CONTINUE, vm.screen)
        assertEquals("nothing playing", 0, vm.player.mediaItemCount)
        assertTrue(vm.stoppedUnwatched.isNotEmpty())
        assertTrue(vm.mayLetTvSleep)
        vm.pressedAKey()
        assertFalse("a button keeps the TV awake again", vm.mayLetTvSleep)
    }

    /** Dec 20, 2026 (owner): turned off in Settings, it never asks. */
    @Test
    fun stillWatchingCanBeTurnedOff() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.updatePrefs { it.copy(stillWatchingCheck = false) }
        vm.openFullScreen(vm.channels.first().key, com.avidviewer.tv.ui.PlayContext.GROUP); idle(500)
        vm.checkStillWatching(android.os.SystemClock.uptimeMillis() + 10 * 3_600_000L)
        assertEquals(null, vm.stillWatchingAsked)
    }

    /** Dec 20, 2026 (owner): the TV's HDMI connection gone for 3 s stops playback; a brief drop doesn't. */
    @Test
    fun hdmiGoingAwayStopsPlayback() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.openFullScreen(vm.channels.first().key, com.avidviewer.tv.ui.PlayContext.GROUP); idle(500)
        vm.hdmiChanged(false); idle(1_000); vm.hdmiChanged(true); idle(3_000)
        assertEquals("a 1-second drop: still playing", Screen.PLAYER, vm.screen)
        val before = "state ${vm.player.playbackState}, error ${vm.playerError}"
        vm.hdmiChanged(false); idle(3_500)
        assertEquals("before: $before; now: state ${vm.player.playbackState}, error ${vm.playerError}", Screen.CONTINUE, vm.screen)
        assertEquals(0, vm.player.mediaItemCount)
        assertTrue(vm.stoppedUnwatched.contains("turned off"))
    }

    /** Dec 18, 2026 (owner): a channel in My List, opened from Continue watching, steps through My List. */
    @Test
    fun aMyListChannelFromContinueWatchingStepsThroughMyList() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val a = vm.channels.first()
        val b = vm.channels.last { it.group != a.group }
        vm.updatePrefs { it.copy(favorites = listOf(a.key, b.key)) }
        vm.watchRecent(a.key); idle(300)
        assertTrue(vm.contextLabel(), vm.contextLabel().startsWith("My List"))
        vm.step(1); idle(300)
        assertEquals("the next channel in My List, not in its category", b.key, vm.currentKey)
    }

    /** Dec 17, 2026 (owner): Sound timing is kept per channel; yesterday's playlist value is where a channel starts. */
    @Test
    fun soundTimingIsKeptPerChannel() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val keys = vm.channels.take(2).map { it.key }
        val pid = keys[0].substringBefore(':')
        app.getSharedPreferences("sound-timing", 0).edit().putLong(pid, 22_000L).apply()
        vm.selectChannel(keys[0], com.avidviewer.tv.ui.PlayContext.GROUP); idle(200)
        assertEquals(22_000L, vm.soundDelayNow)
        vm.setSoundDelay(18_000L); idle(2_000)
        assertEquals(18_000L, vm.soundDelayMs(keys[0], pid))
        assertEquals("another channel keeps the playlist's starting value", 22_000L, vm.soundDelayMs(keys[1], pid))
        // Dec 18, 2026 (owner: gone after an update): the app starting again finds it, even right after the press.
        vm.setSoundDelay(19_500L)
        val vm2 = AppViewModel(app).also { made.add(it) }
        idleUntil("channels again") { vm2.channels.isNotEmpty() }
        vm2.selectChannel(keys[0], com.avidviewer.tv.ui.PlayContext.GROUP); idle(200)
        assertEquals(19_500L, vm2.soundDelayNow)
    }

    /** Dec 17, 2026 (#62, #63): short of memory away from Search, the search results are let go (searched again later). */
    @Test
    fun shortOfMemoryAwayFromSearchLetsGoOfItsResults() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        vm.navSelect(Screen.SEARCH); idle(200)
        vm.typeSearch("news"); vm.search("news")
        idleUntil("results") { vm.searchResults != null && !vm.searching }
        vm.freeMemory("test")
        assertTrue("kept while Search is showing", vm.searchResults != null)
        vm.navSelect(Screen.SETTINGS); idle(200)
        vm.freeMemory("test")
        assertEquals(null, vm.searchResults)
    }

    @Test
    fun theStreamStopsWhenNoVideoIsOnScreenAndOnlyAChannelStartsItAgain() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        vm.stopWhenNoVideo = true
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val key = vm.channels.first().key
        vm.preview(key); idle(200)
        assertTrue(vm.player.mediaItemCount > 0)

        // A quick look at Settings: still playing.
        vm.navSelect(Screen.SETTINGS); idle(4_000)
        vm.navSelect(Screen.GUIDE); vm.navMode = NavMode.GROUPS; idle(15_000)
        assertFalse(vm.streamParked)
        assertTrue(vm.player.mediaItemCount > 0)

        // Settings for longer: the stream stops, and coming back doesn't start it.
        vm.navSelect(Screen.SETTINGS); idle(12_000)
        assertTrue(vm.streamParked)
        assertEquals(0, vm.player.mediaItemCount)
        vm.navSelect(Screen.GUIDE); vm.navMode = NavMode.GROUPS; idle(15_000)
        assertTrue("the guide fills the screen until a channel is picked", vm.streamParked)
        assertEquals(key, vm.currentKey)

        // OK on a channel plays it in the preview again.
        vm.selectChannel(key, com.avidviewer.tv.ui.PlayContext.GROUP); idle(200)
        assertFalse(vm.streamParked)
        assertTrue(vm.player.mediaItemCount > 0)

        // The main menu over the guide stops it sooner.
        vm.navMode = NavMode.FULL; idle(3_000)
        assertTrue(vm.streamParked)
    }

    @Test
    fun searchesDontFollowYouIntoAnotherProfile() {
        // Beta report (Nov 20): text typed into the grown-up profile's Movies search was still there in the Kids profile.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val kids = vm.addProfile("Kids", kids = true, color = 0)
        vm.vodQuery = mapOf("movie" to "horror", "series" to "crime")
        vm.guideQuery = "news"; vm.searchQuery = "fargo"
        vm.chooseProfile(kids)
        idleUntil("watching as Kids") { vm.kidsMode }
        assertEquals(mapOf("movie" to "", "series" to ""), vm.vodQuery)
        assertEquals("", vm.guideQuery)
        assertEquals("", vm.searchQuery)
    }
}
