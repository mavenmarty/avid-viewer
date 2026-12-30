package com.avidviewer.tv

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.CrashLog
import com.avidviewer.tv.data.Decoders
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.PlaybackMonitor
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.21.1: decoder trouble (#30, #31, #32), 0-second freezes (#34), hangs (#20, #33). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackRecoveryTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val made = ArrayList<AppViewModel>()

    @After
    fun stop() {
        made.forEach { it.viewModelScope.cancel() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun idleUntil(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for: $what")
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(20)
        }
    }

    @Test
    fun aDecodingErrorRestartsTheTvsDecoderThenTheOtherOne() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val key = vm.currentKey!!
        val err = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        // #32: a decoding error restarts the stream instead of stopping; on the TV's own decoder first (Dec 28, 2026).
        vm.playerFailedForTests(err)
        assertFalse("the TV's own decoder again", vm.decoders.usesOther(key))
        assertNull(vm.playerError)
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.startsWith("Restarted after a decoding error") && it.text.endsWith("the TV's own video decoder again.") })
        // It fails again without having played: the other (software) decoder.
        vm.playerFailedForTests(err)
        assertTrue("switched to the other decoder", vm.decoders.usesOther(key))
        assertNull(vm.playerError)
        // The other decoder fails too: the error shows, and the stream goes back to the decoder it began with.
        vm.playerFailedForTests(err)
        assertNotNull(vm.playerError)
        assertTrue(vm.playerError!!, vm.playerError!!.startsWith("Can't play this channel. This TV had a problem decoding the video."))
        assertFalse(vm.decoders.usesOther(key))
    }

    @Test
    fun theSoundFormatIsDescribedForThePlaybackLog() {
        // Dec 17, 2026: only the video's format was logged.
        val ac3 = androidx.media3.common.Format.Builder().setSampleMimeType("audio/ac3").setChannelCount(6).setSampleRate(48_000).build()
        assertEquals("AC-3 (Dolby Digital) · 6 channels · 48 kHz", PlaybackMonitor.audioText(ac3))
        val mp2 = androidx.media3.common.Format.Builder().setSampleMimeType("audio/mpeg-L2").setChannelCount(2).setSampleRate(44_100).build()
        assertEquals("MPEG audio layer 2 · 2 channels · 44 kHz", PlaybackMonitor.audioText(mp2))
    }

    @Test
    fun aSubscriptionInUseOnAnotherDeviceSaysSoAndIsntMarkedAsRefused() {
        // Dec 16, 2026 (owner): HTTP 458, one stream allowed and it's playing on another device.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null && vm.player.currentMediaItem != null }
        val spec = androidx.media3.datasource.DataSpec(android.net.Uri.parse("http://127.0.0.1:9/s.ts"))
        val e458 = PlaybackException("x", androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(458, "", null, emptyMap(), spec, ByteArray(0)),
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        val (text, refused) = vm.playErrorText(e458)
        assertTrue(text, text.startsWith("This subscription is in use on another device"))
        assertFalse("not a channel the provider refused", refused)
        val key = vm.currentKey!!
        // Dec 17, 2026: the first four are tried again quietly (it may be this TV's own stream from before a reconnect).
        repeat(4) { vm.playerFailedForTests(e458); assertNull("quiet try ${it + 1}", vm.inUse) }
        vm.playerFailedForTests(e458)
        val u = vm.inUse
        assertTrue("the in-use message", u != null)
        assertEquals("not linked: no devices to name", emptyList<String>(), u!!.others)
        assertFalse(vm.failedRecently(key))
        // Dec 17, 2026: while it tries again by itself, another 458 keeps the same message (and its 2-minute count).
        vm.playerFailedForTests(e458)
        assertEquals(u, vm.inUse)
        vm.dismissInUse()
        assertNull(vm.inUse)
    }

    @Test
    fun aFailedConnectionIsTriedAgainQuietlyThreeTimesBeforeTheViewerIsTold() {
        // Dec 16, 2026 (owner's TV): ERROR_CODE_IO_NETWORK_CONNECTION_FAILED was shown on the first failed connection.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null && vm.player.currentMediaItem != null }
        val err = PlaybackException("x", java.net.SocketException("Connection reset"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        repeat(3) {
            vm.playerFailedForTests(err)
            assertNull("try ${it + 1} is quiet", vm.playerError)
        }
        assertEquals(3, vm.playbackLog.entries().count { it.kind == PlaybackLog.RECOVER && it.text.startsWith("Couldn't connect (connection dropped): trying again") })
        vm.playerFailedForTests(err)
        val shown = vm.playerError.orEmpty()
        assertTrue(shown, shown.startsWith("Couldn't connect to the provider's server (connection dropped)"))
        assertFalse(shown.contains("Stream format"))
    }

    @Test
    fun aDecoderThatNeverStartsSwitchesEverythingToTheSoftwareDecoder() {
        // AVR-25cc8876 (Dec 15, 2026): black on every channel; no decoder ever started, the player timed out.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        assertFalse(vm.playback.decoderStarted)
        val first = vm.player
        val err = androidx.media3.exoplayer.ExoPlaybackException.createForUnexpected(
            androidx.media3.exoplayer.ExoTimeoutException(androidx.media3.exoplayer.ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE),
            PlaybackException.ERROR_CODE_TIMEOUT)
        vm.playerFailedForTests(err)
        assertTrue(vm.decoders.allSoftware)
        assertTrue("a new player", vm.player !== first)
        assertNull(vm.playerError)
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.startsWith("The TV's video decoder isn't answering") })
        // Once: after that it's the slow-window handling, on the same player.
        val second = vm.player
        vm.playerFailedForTests(err)
        assertTrue(vm.player === second)
    }

    @Test
    fun aSlowWindowChangeStartsTheStreamAgainOnTheSamePlayer() {
        // AVR-25cc8876 (Dec 15, 2026): "Detaching surface timed out" on every move between preview and full screen.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        vm.decoders.allSoftware = true
        val first = vm.player
        val err = androidx.media3.exoplayer.ExoPlaybackException.createForUnexpected(
            androidx.media3.exoplayer.ExoTimeoutException(androidx.media3.exoplayer.ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE),
            PlaybackException.ERROR_CODE_TIMEOUT)
        repeat(5) { vm.playerFailedForTests(err) }
        assertTrue("the same player", vm.player === first)
        assertEquals(0, vm.playerRebuilds)
        assertNull(vm.playerError)
        assertTrue(first.playWhenReady)
        assertEquals(5, vm.playbackLog.entries().count { it.kind == PlaybackLog.RECOVER && it.text.startsWith("The TV's decoder was slow") })
    }

    @Test
    fun aPlayerThatStopsAnsweringIsBuiltAgainUpTo3TimesIn10Minutes() {
        // AVR-eddf9139 (Dec 15, 2026): after ERROR_CODE_TIMEOUT every channel failed the same way until the app restarted.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        vm.decoders.allSoftware = true
        val first = vm.player
        val item = first.currentMediaItem
        val err = PlaybackException("stuck", null, PlaybackException.ERROR_CODE_TIMEOUT)
        vm.playerFailedForTests(err)
        assertTrue("a new player", vm.player !== first)
        assertEquals(1, vm.playerRebuilds)
        assertNull(vm.playerError)
        assertEquals(item?.localConfiguration?.uri, vm.player.currentMediaItem?.localConfiguration?.uri)
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.startsWith("The player stopped answering") })
        assertTrue("the monitor watches the new player", vm.playback.player === vm.player)
        // Up to 3 in 10 minutes, then not over and over.
        vm.playerFailedForTests(err); vm.playerFailedForTests(err)
        assertEquals(3, vm.playerRebuilds)
        val last = vm.player
        vm.playerFailedForTests(err)
        assertTrue(vm.player === last)
        assertEquals(3, vm.playerRebuilds)
    }

    /** #59 (Dec 8, 2026): a stream that fails now and then on the software decoder stays on it, 3 times in 10 minutes. */
    @Test
    fun aStreamThatKeepsFailingToDecodeStaysOnTheSoftwareDecoder() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val key = vm.currentKey!!
        val err = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        vm.decoders.switch(key)
        repeat(3) {
            vm.playingAgainForTests(); vm.playerFailedForTests(err)
            assertTrue("still on the decoder it was switched to", vm.decoders.usesOther(key))
            assertNull("restarted, no error shown", vm.playerError)
        }
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.startsWith("Restarted after another decoding error") })
        vm.playingAgainForTests(); vm.playerFailedForTests(err)
        assertNotNull("the 4th in 10 minutes shows the error", vm.playerError)
    }

    /** Dec 19, 2026 (Graham's Fire TV: 7 decoding errors in a minute on the TV's own decoder, restarted on it each time). */
    @Test
    fun aSecondDecodingErrorGoesToTheSoftwareDecoderWhenItKeepsUp() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val key = vm.currentKey!!
        val err = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        vm.playerFailedForTests(err)
        assertFalse(vm.decoders.usesOther(key))
        vm.playingAgainForTests(); vm.playerFailedForTests(err)
        assertTrue("now on the software decoder", vm.decoders.usesOther(key))
        assertNull(vm.playerError)
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.contains("switched this stream to the software decoder") })
    }

    /**
     * Dec 28, 2026 (the owner's Fire TV Stick): its own decoder stops now and then on 1080p channels, and the software one,
     * known to be too slow there, dropped 280 frames every 10 s each time it took over.
     */
    @Test
    fun aDecoderTooSlowForThePictureIsOnlyTheLastResort() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val key = vm.currentKey!!
        val err = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        val ev = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        fun picture(w: Int, h: Int, mime: String) = vm.playback.onVideoInputFormatChanged(ev, androidx.media3.common.Format.Builder().setSampleMimeType(mime).setWidth(w).setHeight(h).build(), null)
        vm.decoders.softwareFellBehind(1920, 1080)
        picture(1920, 1080, "video/avc")
        repeat(3) {
            vm.playingAgainForTests(); vm.playerFailedForTests(err)
            assertFalse("error ${it + 1}: the TV's own decoder again", vm.decoders.usesOther(key))
            assertNull(vm.playerError)
        }
        vm.playingAgainForTests(); vm.playerFailedForTests(err)
        assertTrue("the 4th in 10 minutes: better choppy than nothing", vm.decoders.usesOther(key))
        assertNull(vm.playerError)
        // Opened again, it starts on the TV's own decoder.
        vm.decoders.startingNow(key)
        assertFalse(vm.decoders.softwareFirst)
        assertFalse(vm.decoders.usesOther(key))
        // A 4K picture is no use in software: the error shows.
        picture(3840, 2160, "video/hevc")
        vm.playingAgainForTests(); vm.playerFailedForTests(err)
        assertFalse(vm.decoders.usesOther(key))
        assertNotNull(vm.playerError)
    }

    /**
     * #58 (Dec 8, 2026): a movie whose file this TV can't read (its container) plays another copy of it; when every
     * copy fails, the message says it's the file format, in words for a title.
     */
    @Test
    fun aMovieThisTvCantReadPlaysAnotherCopy() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val pid = TestData.P1
        val a = com.avidviewer.tv.data.VodItem("$pid:mfmt1", pid, "movie", "Format Test Movie", null, "http://127.0.0.1:9/a.avi", category = "Movies")
        val b = com.avidviewer.tv.data.VodItem("$pid:mfmt2", pid, "movie", "4K - Format Test Movie", null, "http://127.0.0.1:9/b.mkv", category = "Movies 4K")
        vm.catalog.replace(pid, sequenceOf(a, b)) { false }
        idleUntil("both copies known") { vm.versionsOfItem(a).size == 2 }
        val err = PlaybackException("container", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        vm.playVod(a)
        vm.playerFailedForTests(err)
        assertEquals("the other copy plays", b.key, vm.vodPlaying?.key)
        assertNull(vm.playerError)
        assertTrue(vm.notice ?: "", (vm.notice ?: "").contains("another version"))
        vm.playerFailedForTests(err)
        assertEquals("no copy left: it stays", b.key, vm.vodPlaying?.key)
        assertTrue(vm.playerError ?: "", (vm.playerError ?: "").contains("file format can't be played on this TV"))
    }

    @Test
    fun theOtherDecoderIsRememberedPerStream() {
        var t = 1_000_000L
        val d = Decoders(null) { t }
        assertFalse(d.usesOther("p:a"))
        assertTrue(d.switch("p:a"))
        d.startingNow("p:a"); assertTrue(d.softwareFirst)
        d.startingNow("p:b"); assertFalse("another channel keeps the TV's decoder", d.softwareFirst)
        t += Decoders.KEEP_MS + 1
        assertFalse("forgotten after a week", d.usesOther("p:a"))
        assertTrue(Decoders.isSoftware("c2.android.avc.decoder"))
        assertTrue(Decoders.isSoftware("OMX.google.h264.decoder"))
        assertFalse(Decoders.isSoftware("OMX.MTK.VIDEO.DECODER.AVC"))
        assertTrue(Decoders.isDecoderError(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(Decoders.isDecoderError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun aPlayerThatDoesntAnswerFor8SecondsIsReplaced() {
        // #82 (AVR-635bb473, Dec 23, 2026): every channel stayed black for minutes; nothing noticed until the viewer left.
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null && vm.player.currentMediaItem != null }
        val first = vm.player
        vm.playback.newPlayer()
        vm.playback.threadAnswersForTests = false
        repeat(PlaybackMonitor.STUCK_S - 1) { vm.playback.sample() }
        assertTrue("not before 8 s", vm.player === first)
        // It answers once: the count starts over.
        vm.playback.threadAnswersForTests = true; vm.playback.sample()
        vm.playback.threadAnswersForTests = false
        repeat(PlaybackMonitor.STUCK_S - 1) { vm.playback.sample() }
        assertTrue("answered in between", vm.player === first)
        vm.playback.sample()
        assertTrue("a new player", vm.player !== first)
        assertTrue("no decoder had started: the software one", vm.decoders.allSoftware)
        assertNull(vm.playerError)
        assertTrue(vm.playbackLog.entries().any { it.kind == PlaybackLog.RECOVER && it.text.startsWith("The TV's video decoder isn't answering") })
    }

    @Test
    fun aPlayerStuckAfterPlayingKeepsTheTvsDecoderUntilItHappensOften() {
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null && vm.player.currentMediaItem != null }
        repeat(3) {
            val before = vm.player
            vm.playerStuckForTests(started = true)
            assertTrue("new player ${it + 1}", vm.player !== before)
            assertFalse(vm.decoders.allSoftware)
        }
        vm.playerStuckForTests(started = true)
        assertTrue("the 4th time in 10 minutes: the software decoder", vm.decoders.allSoftware)
        // On the software decoder too: no more new players for now.
        val last = vm.player
        vm.playerStuckForTests(started = false)
        assertTrue(vm.player === last)
        assertTrue(vm.playbackLog.entries().any { it.text.contains("already started a new player 3 times") })
    }

    @Test
    fun aSoftwareDecoderThatFellBehindIsntTriedAgainForAWeek() {
        // #49 (Dec 23, 2026, a Fire TV Cube): 1080p without a stated frame rate went to a decoder that couldn't keep up.
        var t = 1_000_000L
        val prefs = app.getSharedPreferences("decoders-test", 0).apply { edit().clear().commit() }
        val d = Decoders(prefs) { t }
        assertTrue(d.softwareMayTake(1920, 1080, 0f, "video/avc"))
        d.softwareFellBehind(1920, 1080)
        assertFalse(d.softwareMayTake(1920, 1080, 0f, "video/avc"))
        assertTrue("a smaller picture still may", d.softwareMayTake(1280, 720, 0f, "video/avc"))
        assertFalse("after the app restarts too", Decoders(prefs) { t }.softwareMayTake(1920, 1080, 0f, "video/avc"))
        t += Decoders.KEEP_MS + 1
        assertTrue("forgotten after a week", d.softwareMayTake(1920, 1080, 0f, "video/avc"))
    }

    @Test
    fun aTvWithLittleMemoryHoldsAFewHoursOfGuideAndStillShowsAndFindsTheRest() {
        // #79 (Dec 23, 2026): a 1 GB Fire TV Stick closed the app 6 times with its 256 MB full.
        val mb = 1024L * 1024
        // (Always false in tests, where the computer's own limit says nothing about a TV.)
        assertFalse(com.avidviewer.tv.data.DeviceClass.shortGuide(256 * mb))
        TestData.seed(app)
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("the guide") { vm.currentKey != null && vm.guide.isNotEmpty() }
        val now = System.currentTimeMillis()
        val c = vm.channels.first { it.name.startsWith("KIDS Channel 1 ") }
        val h = 3600_000L
        assertTrue("36 hours without the limit", vm.programs(c).last().start > now + 30 * h)
        vm.shortGuide = true
        // (It was read for 36 hours before the limit was set, so it's read again only near the end of those.)
        kotlinx.coroutines.runBlocking { vm.moveGuideOn(now + 34 * h) }
        val held = vm.programs(c)
        assertTrue("on now", held.any { it.start <= now && it.end > now })
        assertTrue("about 6 hours", held.last().start in (now + 4 * h)..(now + 7 * h))
        // Times past those are read for the channels on screen.
        vm.guideViewing(listOf(c), now + 20 * h, now + 23 * h)
        idleUntil("tomorrow's programmes") { vm.programsAt(c, now + 20 * h, now + 23 * h).any { it.start > now + 20 * h } }
        // A programme 20 hours ahead is found by the guide's search.
        val later = vm.programsAt(c, now + 20 * h, now + 23 * h).first { it.start > now + 20 * h }
        vm.runGuideSearch(later.title)
        idleUntil("the later programme") { vm.guideSearchHits.programs.any { it.first.key == c.key && it.second.title == later.title } }
        // With under 4 hours left it's read again.
        val before = vm.guideHeld
        Thread.sleep(5)
        kotlinx.coroutines.runBlocking { vm.moveGuideOn(now + h) }
        assertEquals("5 hours left: kept", before, vm.guideHeld)
        kotlinx.coroutines.runBlocking { vm.moveGuideOn(now + 3 * h) }
        assertTrue("3 hours left: read again", vm.guideHeld.second > before.second)
    }

    @Test
    fun onlyStreamsSoftwareCanDecodeAreSwitchedForAFrozenPicture() {
        assertTrue(Decoders.softwareCanKeepUp(1280, 720, 60f, "video/avc"))
        assertTrue(Decoders.softwareCanKeepUp(1920, 1080, 30f, "video/avc"))
        assertTrue(Decoders.softwareCanKeepUp(720, 576, 25f, "video/mpeg2"))
        assertFalse("1080p60 is too much", Decoders.softwareCanKeepUp(1920, 1080, 60f, "video/avc"))
        assertFalse("4K HEVC", Decoders.softwareCanKeepUp(3840, 2160, 50f, "video/hevc"))
        assertFalse(Decoders.softwareCanKeepUp(0, 0, 0f, "video/avc"))
    }

    @Test
    fun aFullBufferIsTheDecoderNotTheData() {
        fun r(stalling: Long = 0, grew: Long = 60_000, stops: Int = 0, buf: Long) =
            PlaybackMonitor.reconnectReason(60_000, 0, 0, 0, 60_000, buf, true, stalling, grew, stops)
        // #31: 50 s buffered and the player stops every few seconds: the decoder falling behind, not "stuttering".
        assertTrue(r(stops = 6, buf = 50_000)!!.startsWith(PlaybackMonitor.DECODER_BEHIND))
        assertTrue(r(stops = 6, buf = 5_000)!!.startsWith("stuttering"))
        // A full buffer doesn't grow because it's full: not a reason to reconnect.
        assertNull(r(stalling = 54_000, grew = 50_000, buf = 50_000))
        assertTrue(r(stalling = 54_000, grew = 50_000, buf = 5_000)!!.startsWith("waiting 6 s with the buffer not growing"))
        // The log names the decoder, not "unclear".
        val why = PlaybackMonitor.cause(emptyList(), 52_000, 0, 0, 120)
        assertTrue(why, why.startsWith("the TV's video decoder fell behind, not the download (52 s was buffered, no download errors, 120 frames dropped)"))
        assertTrue(PlaybackMonitor.cause(emptyList(), 9_000, 0, 0).startsWith("unclear"))
    }

    @Test
    fun aStillPictureIsRetriedEvery15SecondsOnceReconnectsPileUp() {
        val recent = listOf(10_000L, 50_000L, 90_000L)
        assertFalse(PlaybackMonitor.mayReconnect(100_000, recent, PlaybackMonitor.SLOW_PICTURE_MS))
        assertTrue(PlaybackMonitor.mayReconnect(105_000, recent, PlaybackMonitor.SLOW_PICTURE_MS))
        assertFalse("other reasons still wait 30 s", PlaybackMonitor.mayReconnect(105_000, recent))
    }

    @Test
    fun aStopUnderASecondIsNeverAFreezeOnItsOwn() {
        val log = PlaybackLog(java.io.File(app.filesDir, "blips.txt").apply { delete() })
        var t = 1_000_000L
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(app).build()
        val m = PlaybackMonitor(player, androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(app).build(), log) { t }
        val ev = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        m.started("p:ch1", live = true)
        m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        // #34: single 0-second stops, 5 s apart (each used to be a "Froze 0 s" entry and a freeze in the summary).
        repeat(10) {
            t += 5_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
            t += 200; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
            m.sample()
        }
        t += 5_000; m.sample()
        assertEquals(emptyList<PlaybackLog.Entry>(), log.entries().filter { it.kind == PlaybackLog.STALL })
        // A real freeze is still logged.
        m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
        t += 3_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        assertTrue(log.entries().any { it.kind == PlaybackLog.STALL && it.text.startsWith("Froze 3 s") })
        player.release()
    }

    @Test
    fun theStreamStartingAgainAfterAReconnectIsNotAnotherFreeze() {
        // Dec 15, 2026: 110 of 272 freezes in a week were the wait right after the app's own reconnect, logged as
        // "the TV's video decoder fell behind" with the old stream's buffer.
        val log = PlaybackLog(java.io.File(app.filesDir, "after-reconnect.txt").apply { delete() })
        var t = 1_000_000L
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(app).build()
        val m = PlaybackMonitor(player, androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(app).build(), log) { t }
        val ev = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        m.started("p:ch1", live = true)
        m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        t += 60_000; m.decoderError("ERROR_CODE_DECODING_FAILED", other = true)
        t += 500; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
        t += 2_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        assertEquals(emptyList<PlaybackLog.Entry>(), log.entries().filter { it.kind == PlaybackLog.STALL })
        // A freeze later on is still one.
        t += 30_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
        t += 4_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        assertTrue(log.entries().any { it.kind == PlaybackLog.STALL && it.text.startsWith("Froze 4 s") })
        player.release()
    }

    @Test
    fun aDecoderErrorIsLoggedWithWhatHappenedBeforeIt() {
        val log = PlaybackLog(java.io.File(app.filesDir, "decoder-detail.txt").apply { delete() })
        var t = 1_000_000L
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(app).build()
        val m = PlaybackMonitor(player, androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(app).build(), log) { t }
        val ev = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        fun fail(code: Int) = m.onPlayerError(ev, androidx.media3.common.PlaybackException("stopped", IllegalStateException("the decoder let go"), code))
        fun detail() = log.entries().filter { it.kind == PlaybackLog.DEVICE }.map { it.text }
        var panel = false
        m.screenName = { "player" }
        m.panelOpen = { panel }
        m.started("p:ch1", live = true)
        m.sample()
        // A window that grows step by step is one change.
        m.onSurfaceSizeChanged(ev, 640, 360); t += 100; m.onSurfaceSizeChanged(ev, 1920, 1080)
        m.onVideoDecoderInitialized(ev, "OMX.MTK.VIDEO.DECODER.AVC", 0, 20)
        t += 8_000; panel = true
        fail(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        assertEquals("only for decoder errors", emptyList<String>(), detail())
        fail(androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED)
        val (what, before) = detail()
        assertTrue(what, what.startsWith("Decoder detail (the decoder failed): OMX.MTK.VIDEO.DECODER.AVC · wrong state: the decoder let go"))
        assertEquals("Before that: screen: player with Picture & sound 0.0 s ago, decoder started 8.0 s ago, window 1920×1080 8.0 s ago", before)
        // A broken picture is no error to the player: said again when the viewer sends the log.
        m.logSent()
        assertTrue(detail()[2], detail()[2].startsWith("Decoder detail (the log was sent)"))
        // Another channel starts from nothing.
        m.started("p:ch2", live = true); m.logSent()
        assertEquals("Before that: nothing", detail().last())
        player.release()
    }

    @Test
    fun theLogSaysWhetherAPictureIsInterlaced() {
        fun h264(sps: String) = androidx.media3.common.Format.Builder().setSampleMimeType("video/avc").setWidth(1920).setHeight(1080)
            .setInitializationData(listOf(sps.chunked(2).map { it.toInt(16).toByte() }.toByteArray())).build()
        assertEquals("1920×1080 progressive", PlaybackMonitor.pictureText(h264("000001674d0028f280f0044c80")))
        assertEquals("1920×1080 interlaced", PlaybackMonitor.pictureText(h264("000001674d0028f280f00889")))
        assertEquals("unreadable: left out", "1920×1080", PlaybackMonitor.pictureText(h264("000001")))
    }

    @Test
    fun aSkipInAMovieIsNotAFreezeUnlessItTakesLong() {
        // #49 (AVR-fe79b63a, Dec 24, 2026): each skip in a movie was logged as a freeze, and reconnected in the middle.
        val log = PlaybackLog(java.io.File(app.filesDir, "skips.txt").apply { delete() })
        var t = 1_000_000L
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(app).build()
        val m = PlaybackMonitor(player, androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(app).build(), log) { t }
        val ev = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        fun at(ms: Long) = androidx.media3.common.Player.PositionInfo(null, 0, null, null, 0, ms, ms, -1, -1)
        fun skip() {
            m.onPositionDiscontinuity(ev, at(60_000), at(90_000), androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK)
            m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
        }
        m.started("p:m1", live = false)
        m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        repeat(4) {
            t += 20_000; skip()
            t += 3_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        }
        assertEquals(emptyList<PlaybackLog.Entry>(), log.entries().filter { it.kind == PlaybackLog.STALL || it.kind == PlaybackLog.RECOVER })
        // A wait that isn't a skip is still a freeze.
        t += 20_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_BUFFERING)
        t += 3_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        assertEquals(1, log.entries().count { it.kind == PlaybackLog.STALL })
        // On a live channel a jump to the live point changes nothing.
        m.started("p:ch1", live = true)
        m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        t += 20_000; skip()
        t += 3_000; m.onPlaybackStateChanged(ev, androidx.media3.common.Player.STATE_READY)
        assertEquals(2, log.entries().count { it.kind == PlaybackLog.STALL })
        player.release()
    }

    @Test
    fun aPlaylistRemovedAndAddedAgainKeepsItsFavorites() {
        // #70 (Dec 25, 2026): it got a new id, and every favorite named a playlist that no longer existed.
        TestData.seed(app)
        app.getSharedPreferences("removed-playlists", 0).edit().clear().commit()
        val vm = AppViewModel(app).also { made.add(it) }
        idleUntil("a channel") { vm.currentKey != null }
        val old = vm.playlists.first { it.id == TestData.P1 }
        val favs = vm.prefs.favorites
        assertTrue(favs.isNotEmpty() && favs.all { it.startsWith(TestData.P1 + ":") })
        vm.removePlaylist(TestData.P1)
        assertTrue(vm.playlists.none { it.id == TestData.P1 })
        vm.addPlaylist("Again", old.type, old.server, old.username, "", old.m3uUrl, "")
        idleUntil("added again") { vm.playlists.any { it.name == "Again" } }
        assertEquals("the same id", TestData.P1, vm.playlists.first { it.name == "Again" }.id)
        assertEquals(favs, vm.prefs.favorites)
        // Another login is another playlist.
        vm.addPlaylist("Other", "m3u", "", "", "", "http://127.0.0.1:9/none/other.m3u", "")
        idleUntil("the other one") { vm.playlists.any { it.name == "Other" } }
        assertTrue(vm.playlists.first { it.name == "Other" }.id != TestData.P1)
        // The login itself is never kept.
        assertTrue(app.getSharedPreferences("removed-playlists", 0).all.keys.all { it.matches(Regex("[0-9a-f]{64}")) })
        // Two copies of one provider becoming one: every choice moves along.
        with(com.avidviewer.tv.data.ChannelKeys) {
            val p = com.avidviewer.tv.data.Prefs(favorites = listOf("a:1", "b:2"), hiddenChannels = setOf("a:3")).movedPlaylist("a", "c")
            assertEquals(listOf("c:1", "b:2"), p.favorites); assertEquals(setOf("c:3"), p.hiddenChannels)
        }
    }

    @Test
    fun aBlockedScreenThreadSaysWhereItWasStuck() {
        val stack = arrayOf(
            StackTraceElement("java.util.ArrayList", "contains", "ArrayList.java", 10),
            StackTraceElement("kotlin.collections.CollectionsKt", "filter", "C.kt", 2),
            StackTraceElement("androidx.compose.runtime.Recomposer", "run", "R.kt", 3),
            StackTraceElement("android.os.Looper", "loop", "Looper.java", 4),
            StackTraceElement("androidx.compose.ui.Foo", "bar", "F.kt", 5),
            StackTraceElement("com.avidviewer.tv.ui.AppViewModel", "computeNumbers", "AppViewModel.kt", 2440),
            StackTraceElement("a3", "b", "SourceFile", 7),
        )
        val line = CrashLog.stackLine(stack)
        assertTrue(line, line.startsWith("ArrayList.contains:10 < CollectionsKt.filter:2"))
        assertTrue(line, line.contains("… < AppViewModel.computeNumbers:2440 < a3.b:7"))
        assertFalse(line, line.contains("Foo.bar"))
        // #33: Android 11's ANR record: the "main" thread's stack.
        val trace = "----- pid 123 -----\n\"Signal Catcher\" daemon\n  at x\n\n\"main\" prio=5 tid=1 Native\n  at a.b(c:1)\n  at d.e(f:2)\n\n\"other\"\n  at z\n"
        assertEquals("  \"main\" prio=5 tid=1 Native\n  at a.b(c:1)\n  at d.e(f:2)", CrashLog.anrMainThread(trace))
        assertNull(CrashLog.anrMainThread("nothing here"))
    }

    @Test
    fun settingsSavedInARowAreAllOnDiskForTheNextRead() {
        TestData.seed(app)
        val store = Store(app)
        val base = store.loadPrefs()
        // #20: saves are queued off the screen's thread; a read (here by another Store) waits for them.
        repeat(30) { i -> store.savePrefs(base.copy(lastChannel = "${TestData.P1}:c1-$i")) }
        assertEquals("${TestData.P1}:c1-29", Store(app).loadPrefs().lastChannel)
    }

    // ---- Nov 22, 2026: from the 1.27.0 playback logs (Cube and Fire Stick 4K Max) ----

    @Test
    fun noDataIsOnlyAReasonWhenTheBufferRunsDown() {
        fun why(buf: Long, drained: Long) = PlaybackMonitor.reconnectReason(60_000, 0, 0, 0, 40_000, buf, true, drainedMs = drained)
        assertEquals("a buffer steady at 7 s for 20 s isn't being played: not the data", null, why(7_000, 0))
        assertEquals(null, why(7_000, 1_500))
        assertTrue("a buffer running out with no data: reconnect", why(2_000, 5_000)!!.startsWith("no data for 20 s"))
        assertEquals("#48: 7 s still left covers the pause; no reconnect yet", null, why(7_000, 5_000))
    }

    @Test
    fun theSoftwareDecoderIsOnlyChosenWhenItCanKeepUp() {
        assertTrue(Decoders.softwareCanKeepUp(1280, 720, 30f, "video/avc"))
        assertTrue(Decoders.softwareCanKeepUp(1920, 1080, 30f, "video/avc"))
        assertFalse("1080p at 60 fps: the Cube's software decoder dropped nearly every frame", Decoders.softwareCanKeepUp(1920, 1080, 60f, "video/avc"))
        assertFalse("HEVC: never", Decoders.softwareCanKeepUp(1280, 720, 30f, "video/hevc"))
    }

    @Test
    fun aDashChannelGetsADashSourceInsteadOfCrashing() {
        // AVR-efddbf19: a .mpd channel crashed the app (ClassNotFoundException: DashMediaSource\$Factory).
        val f = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(app)
        val src = f.createMediaSource(androidx.media3.common.MediaItem.Builder().setUri("http://127.0.0.1:9/live/manifest.mpd").setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD).build())
        assertTrue(src.javaClass.name, src.javaClass.name.contains("DashMediaSource"))
    }
}
