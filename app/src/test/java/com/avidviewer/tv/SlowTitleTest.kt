@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv

import android.app.Application
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.TitleWait
import com.avidviewer.tv.ui.PlaybackMonitor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Jan 1, 2027 (AVR-e0e4b75c): an episode whose data came too slowly froze and reconnected over and over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SlowTitleTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val log = PlaybackLog(java.io.File(app.filesDir, "slow-title.txt").apply { delete() })
    private var t = 1_000_000L
    private val player = ExoPlayer.Builder(app).build()
    private val slow = ArrayList<Boolean>()
    private val m = PlaybackMonitor(player, DefaultBandwidthMeter.Builder(app).build(), log) { t }.apply { onSlowTitle = { slow += it } }
    private val ev = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)

    /** What's queued for the screen's thread runs first: thrown away with the test, it left every later screen test waiting. */
    @After fun release() {
        player.release()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun state(s: Int) = m.onPlaybackStateChanged(ev, s)
    private fun freeze(ms: Long = 5_000) { state(Player.STATE_BUFFERING); t += ms; state(Player.STATE_READY) }
    private fun texts(kind: String) = log.entries().filter { it.kind == kind }.map { it.text }
    private fun place(ms: Long) = Player.PositionInfo(null, 0, null, null, 0, ms, ms, -1, -1)

    @Test
    fun aTitleWaitsLongerThanALiveChannelBeforeItReconnects() {
        fun r(quiet: Long, title: Boolean, buf: Long = 0, stalled: Long = quiet, grew: Long = stalled, stops: Int = 0, ready: Boolean = true) = 100_000L.let { now ->
            PlaybackMonitor.reconnectReason(now, 0, 0, 0, now - quiet, buf, ready, if (stalled > 0) now - stalled else 0L, now - grew, stops, title = title)
        }
        assertTrue(r(4_000, title = false)!!.startsWith("no data for 4 s"))
        assertNull(r(4_000, title = true))
        assertNull("the 11 s freeze in the video ended by itself", r(14_000, title = true))
        assertEquals("no data for 15 s with 0 s left in the buffer", r(15_000, title = true))
        assertNull("still something to play", r(15_000, title = true, buf = 6_000))
        // A little data that can't be played yet: a live channel after 6 s, a title after 30 s.
        assertTrue(r(0, title = false, stalled = 6_000)!!.startsWith("waiting 6 s"))
        assertNull(r(0, title = true, stalled = 29_000))
        assertTrue(r(0, title = true, stalled = 30_000)!!.startsWith("waiting 30 s"))
        // Stopping for a moment again and again: reconnecting a slow title doesn't help, more in the buffer does.
        assertTrue(r(0, title = false, stalled = 0, stops = 6)!!.startsWith("stuttering"))
        assertNull(r(0, title = true, stalled = 0, stops = 6))
        assertNull(r(20_000, title = true, ready = false))
    }

    @Test
    fun aSecondFreezeLoadsMoreAndItEndsWhenItPlays() {
        m.started("p:e1", live = false); state(Player.STATE_BUFFERING); state(Player.STATE_READY)
        t += 20_000; freeze()
        assertEquals("one freeze: as before", emptyList<Boolean>(), slow)
        t += 10_000; state(Player.STATE_BUFFERING)
        assertEquals(listOf(true), slow)
        assertEquals(listOf("Arriving slowly (2 freezes in 3 minutes): loading 20 s before playing on."), texts(PlaybackLog.RECOVER))
        // The app's own reconnect meanwhile doesn't end it.
        state(Player.STATE_IDLE); state(Player.STATE_BUFFERING)
        assertEquals(listOf(true), slow)
        t += 15_000; state(Player.STATE_READY)
        assertEquals(listOf(true, false), slow)
        // Much later, one freeze is one again.
        t += 400_000; freeze()
        assertEquals(listOf(true, false), slow)
    }

    @Test
    fun aSkipAnErrorOrAnotherTitleEndsTheWaitAndLiveChannelsNeverHaveIt() {
        fun slowNow() { m.started("p:e1", live = false); state(Player.STATE_READY); t += 20_000; freeze(); t += 10_000; slow.clear(); state(Player.STATE_BUFFERING); assertEquals(listOf(true), slow) }
        slowNow(); m.onPositionDiscontinuity(ev, place(60_000), place(0), Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(listOf(true, false), slow)
        slowNow(); m.onPlayerError(ev, PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals(listOf(true, false), slow)
        slowNow(); m.started("p:e2", live = false)
        assertEquals(listOf(true, false), slow)
        slow.clear()
        // Skips aren't freezes.
        state(Player.STATE_READY)
        repeat(4) { t += 20_000; m.onPositionDiscontinuity(ev, place(60_000), place(90_000), Player.DISCONTINUITY_REASON_SEEK); freeze(3_000) }
        m.started("p:ch1", live = true); state(Player.STATE_READY)
        repeat(4) { t += 10_000; freeze() }
        assertEquals(emptyList<Boolean>(), slow)
    }

    @Test
    fun theLogHasWhereATitleOpenedAndTheViewersSkips() {
        m.started("p:e1", live = false); m.openedAt(754_000)
        assertEquals(listOf("Opened at 12:34."), texts(PlaybackLog.DEVICE))
        repeat(3) { m.skipped(754_000L - it * 10_000, 744_000L - it * 10_000); t += 500 }
        m.sample(); assertEquals("still pressing", 1, texts(PlaybackLog.DEVICE).size)
        t += 2_000; m.sample()
        assertEquals("The viewer skipped back from 12:34 to 12:04 (3 presses).", texts(PlaybackLog.DEVICE).last())
        m.skipped(3_700_000, 3_730_000); t += 2_000; m.sample()
        assertEquals("The viewer skipped ahead from 1:01:40 to 1:02:10.", texts(PlaybackLog.DEVICE).last())
        // The player went back by itself.
        m.onPositionDiscontinuity(ev, place(754_000), place(0), Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
        assertEquals("Went back by itself from 12:34 to 0:00: the title couldn't be opened there.", texts(PlaybackLog.RECOVER).last())
        m.started("p:e2", live = false); m.openedAt(0)
        assertEquals("Opened at the start.", texts(PlaybackLog.DEVICE).last())
    }

    @Test
    fun thePlayerWaitsForTwentySecondsButNeverForEver() {
        var now = 5_000L
        val wait = TitleWait { now }
        val c = wait.loadControl()
        c.onPrepared(PlayerId.UNSET)
        fun plays(ms: Long) = c.shouldStartPlayback(LoadControl.Parameters(PlayerId.UNSET, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), 0, ms * 1000, 1f, true, true, androidx.media3.common.C.TIME_UNSET))
        assertFalse("the player's own rule", plays(4_000)); assertTrue(plays(5_000))
        wait.hold()
        assertFalse(plays(19_000)); assertTrue(plays(20_000))
        now += TitleWait.MAX_MS
        assertTrue("long enough", plays(5_000)); assertFalse(plays(4_000))
        wait.hold(); assertFalse(plays(5_000)); wait.clear(); assertTrue(plays(5_000))
        wait.hold()
        assertTrue("a full buffer can't grow", wait.enough(8_000, TitleWait.FULL_BYTES))
        assertTrue(TitleWait.FULL_BYTES < com.avidviewer.tv.data.DeviceClass.BUFFER_BYTES)
    }
}
