package com.avidviewer.tv

import android.app.Application
import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.StereoSound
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

/** Jan 2, 2027 (#88, #90, AVR-5381fc9d): playback that stands still with plenty loaded, and 5.1 sound that holds it up. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StuckWithBufferTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val log = PlaybackLog(java.io.File(app.filesDir, "stuck.txt").apply { delete() })
    private var t = 1_000_000L
    private val player = ExoPlayer.Builder(app).build()
    private val m = PlaybackMonitor(player, DefaultBandwidthMeter.Builder(app).build(), log) { t }
    private val ev = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)
    private fun sound(channels: Int, mime: String = "audio/mp4a-latm") = Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setSampleRate(48_000).build()

    @After fun release() { player.release(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }

    private fun why(stood: Long, buf: Long, title: Boolean, stops: Int = 0) = 500_000L.let { now ->
        PlaybackMonitor.reconnectReason(now, 0, 0, 0, now - 500, buf, true, if (stood > 0) now - stood else 0L, now, stops, title = title)
    }

    @Test
    fun standingStillWithPlentyLoadedIsOpenedAgain() {
        assertEquals("stood still for 10 s with 154 s loaded", why(10_000, 154_000, title = false))
        assertEquals("stood still for 10 s with 52 s loaded", why(10_000, 52_000, title = true))
        assertNull("it may go on by itself", why(9_000, 154_000, title = false))
        assertNull(why(9_000, 52_000, title = true))
        assertNull("a slow title loading ahead isn't stuck", why(15_000, 20_500, title = true))
        assertNull("playing", why(0, 52_000, title = true))
        assertTrue("before the rule for a slow decoder, which may do nothing", why(10_000, 50_000, title = false, stops = 6)!!.startsWith("stood still"))
    }

    @Test
    fun fiveOneSoundIsPlayedInStereoOnceAndThenTheOldWayApplies() {
        val stereo = StereoSound(null) { t }
        val opened = ArrayList<Boolean>()
        m.onReconnect = { live, full, _ -> assertTrue(full); opened += live }
        m.onTryStereo = { stereo.take(it) }
        m.started("p:m1", live = false); m.onPlaybackStateChanged(ev, Player.STATE_READY)
        assertFalse("stereo sound", m.stereoInstead(t, sound(2), "x"))
        assertFalse("Dolby goes to the TV as it is", m.stereoInstead(t, sound(6, "audio/ac3"), "x"))
        assertTrue(m.stereoInstead(t, sound(6), "the TV's sound output stopped taking this stream's sound"))
        assertEquals(listOf(false), opened)
        assertEquals("Playing the sound in stereo from now on (AAC · 6 channels · 48 kHz): the TV's sound output stopped taking this stream's sound.",
            log.entries().last { it.kind == PlaybackLog.RECOVER }.text)
        assertFalse("already in stereo: on without sound, as before", m.stereoInstead(t, sound(6), "x"))
    }

    @Test
    fun theDecoderIsAskedForStereoOnlyOnceItsNeededAndThatWearsOff() {
        val prefs = app.getSharedPreferences("sound-stereo-test", 0).also { it.edit().clear().commit() }
        fun asked(s: StereoSound, f: Format) = MediaFormat().also { s.tell(it, f) }.containsKey(MediaFormat.KEY_AAC_MAX_OUTPUT_CHANNEL_COUNT)
        val s = StereoSound(prefs) { t }
        assertFalse(asked(s, sound(6)))
        assertTrue(s.take(sound(6)))
        assertTrue(asked(s, sound(6)))
        assertFalse(asked(s, sound(2)))
        assertFalse(asked(s, sound(6, "audio/eac3")))
        assertTrue("after a restart", asked(StereoSound(prefs) { t }, sound(6)))
        t += StereoSound.KEEP_MS
        assertFalse("tried in 5.1 again", asked(StereoSound(prefs) { t }, sound(6)))
    }
}
