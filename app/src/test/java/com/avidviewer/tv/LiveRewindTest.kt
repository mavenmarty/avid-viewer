package com.avidviewer.tv

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.LiveCopy
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.PlayContext
import com.avidviewer.tv.ui.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** The remote's transport buttons on a live channel (Dec 24, 2026), with a channel served from this computer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class LiveRewindTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var vm: AppViewModel
    private lateinit var dir: File
    private val asked = AtomicInteger()
    private val open = AtomicInteger()
    /** Each connection the channel's server saw: when, for what, and when it ended (said when a test fails). */
    private val seen = java.util.Collections.synchronizedList(ArrayList<String>())
    private val from = System.currentTimeMillis()
    private fun at() = "${System.currentTimeMillis() - from} ms"
    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))

    /** 100 s of a channel at once, then nothing to see, with the connection left open. */
    private fun serve() = kotlin.concurrent.thread(isDaemon = true) {
        while (!server.isClosed) {
            val c = runCatching { server.accept() }.getOrNull() ?: break
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    c.use {
                        val r = it.getInputStream().bufferedReader()
                        val first = r.readLine()
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                        seen += "$first at ${at()}"
                        asked.incrementAndGet(); open.incrementAndGet()
                        try {
                            it.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray()); write(TestTs().ms(100_000)); flush()
                                // Empty packets from then on, as a quiet channel sends; ends when the app closes the connection.
                                val empty = ByteArray(188) { 0xff.toByte() }.also { p -> p[0] = 0x47; p[1] = 0x1f; p[3] = 0x10 }
                                while (true) { write(empty); flush(); Thread.sleep(50) } }
                        } finally { open.decrementAndGet(); seen += "$first ended at ${at()}" }
                    }
                }
            }
        }
    }

    @Before fun start() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        app.getSharedPreferences("live-rewind", 0).edit().clear().commit()
        dir = File.createTempFile("drive", "").also { it.delete(); it.mkdirs() }
        serve()
        val store = com.avidviewer.tv.data.Store(app)
        val group = "NEWS"
        store.saveChannels(TestData.P1, (1..3).map { com.avidviewer.tv.data.Channel("${TestData.P1}:n$it", "News $it", group, null, "http://127.0.0.1:${server.localPort}/$it.ts", null) })
        vm = AppViewModel(app)
        rule.setContent { AppRoot(vm) }
        rule.runOnUiThread { rule.activity.window.decorView.requestFocus() }
        waitFor("the channels") { vm.channels.isNotEmpty() }
    }
    @After fun stop() { rule.runOnUiThread { vm.stop(); vm.player.release() }; server.close(); dir.deleteRecursively() }

    private fun settle(ms: Long = 150) { rule.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms)); Thread.sleep(30); rule.waitForIdle() }
    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { settle(); if (cond()) return }
        throw AssertionError("waited for $what; asked=${asked.get()} open=${open.get()} ready=${vm.liveRewind.ready} behindMs=${vm.liveRewind.behindMs} osd=${vm.osd} error=${vm.playerError} now=${at()}\nconnections: ${synchronized(seen) { seen.toList() }}\nplayback log:\n" +
            vm.playbackLog.entries().joinToString("\n") { "${it.time - from} ms ${it.kind} ${it.text}" })
    }
    private fun key(code: Int) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            rule.activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0)); rule.activity.dispatchKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, code, 0))
        }
        settle()
    }
    private fun bar() = rule.onAllNodesWithTag("live-rewind-bar", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun watch(n: Int = 0) { rule.runOnUiThread { vm.openFullScreen(vm.channels[n].key, PlayContext.GROUP) }; waitFor("full screen") { vm.screen == Screen.PLAYER && vm.currentKey == vm.channels[n].key && open.get() == 1 } }

    @Test fun `pause, back, forward, play and live with the remote's own buttons`() {
        rule.runOnUiThread { vm.liveRewind.placeForTests = FolderPlace(dir, "test ${dir.name}", LiveCopy.FOLDER); vm.liveRewind.turn(true) }
        watch(1) // another channel than the guide's preview: the copy starts with the next one opened
        waitFor("the copy") { vm.liveRewind.ready }
        val before = asked.get()
        // Nothing behind live to go forward to.
        key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD); assertEquals("This is live.", vm.osd); assertFalse(vm.liveRewind.behind)
        key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertTrue(vm.liveRewind.behind); assertTrue(vm.paused); waitFor("the bar") { bar() }
        // The made-up picture can't be decoded, so the player stands at its start: all that was sent is ahead of it.
        waitFor("how far behind") { vm.liveRewind.behindMs > 90_000 }
        key(KeyEvent.KEYCODE_MEDIA_REWIND); assertEquals("That's as far back as it goes.", vm.osd)
        key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD); key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        waitFor("the jump") { vm.player.currentMediaItem?.localConfiguration?.uri?.scheme == LiveCopy.SCHEME }
        assertTrue("${vm.liveRewind.behindMs}", vm.liveRewind.behindMs in 36_000..43_000); assertTrue("still paused", vm.paused)
        key(KeyEvent.KEYCODE_MEDIA_REWIND); waitFor("back 10 s") { vm.liveRewind.behindMs in 46_000..53_000 }
        key(KeyEvent.KEYCODE_DPAD_CENTER); assertFalse("OK plays", vm.paused); assertTrue(vm.liveRewind.behind)
        key(KeyEvent.KEYCODE_DPAD_CENTER); assertFalse("OK again: live", vm.liveRewind.behind); assertEquals("Live", vm.osd)
        settle(500); assertFalse(bar())
        assertEquals("one connection all along", before, asked.get()); assertEquals(1, open.get())
        // Another channel: its own connection and copy, and the first one's go.
        key(KeyEvent.KEYCODE_CHANNEL_UP)
        seen += "channel up done at ${at()}"
        waitFor("the next channel only") { asked.get() == before + 1 && open.get() == 1 && vm.liveRewind.ready }
        // Leaving the app stops everything.
        rule.runOnUiThread { vm.stop() }
        waitFor("no connection") { open.get() == 0 }
        waitFor("no files") { File(dir, LiveCopy.FOLDER).listFiles().orEmpty().isEmpty() }
    }

    @Test fun `the share and a folder can be picked with the highlight always in the list`() {
        val at = System.getenv("SMB_TEST_ADDRESS").orEmpty()
        org.junit.Assume.assumeTrue("no test Samba server", at.isNotBlank())
        val r = vm.liveRewind; val server = at.substringBeforeLast('/')
        rule.runOnUiThread { r.saveTo(share = true); r.saveShare("$server/media/pick me", "test", "test") }
        waitFor("a first folder") { !r.shareBusy && r.shareStatus!!.startsWith("Connected") }
        rule.runOnUiThread { vm.navSelect(Screen.SETTINGS); vm.settingsSection = "playback"; vm.settingsInContent = true }
        settle()
        rule.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasTestTag("share-find"))
        fun press(tag: String) = rule.onNodeWithTag(tag).performScrollTo().performClick()
        fun lit(tag: String) = rule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag) and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty()
        press("share-find"); waitFor("the shares, highlighted") { lit("share-pick-media") }
        press("share-pick-media"); waitFor("its folders") { r.browse?.path == listOf("media") && lit("share-use") }
        press("share-pick-pick me"); waitFor("inside it") { r.browse?.path == listOf("media", "pick me") && lit("share-use") }
        press("share-up"); waitFor("back up") { r.browse?.path == listOf("media") && lit("share-use") }
        press("share-pick-pick me"); waitFor("inside again") { r.browse?.path?.size == 2 && lit("share-use") }
        press("share-use"); waitFor("saved") { !r.shareBusy && r.browse == null && r.shareStatus!!.startsWith("Connected") }
        assertTrue(r.shareAddress, r.shareAddress.endsWith("\\media\\pick me")); assertTrue("the highlight stays here", lit("share-save"))
        rule.runOnUiThread { r.saveShare("", "", null) }
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("live-rewind", 0).edit().clear().commit()
    }

    @Test fun `a network share can be chosen, and says why when it can't be used`() {
        val r = vm.liveRewind
        rule.runOnUiThread { r.turn(true); r.saveTo(share = true); r.saveShare("just-a-name", "someone", "secret") }
        waitFor("an answer") { !r.shareBusy }
        assertTrue(r.shareStatus, r.shareStatus!!.startsWith("Not connected: the address needs a server and a share"))
        assertTrue(r.shareHasPassword)
        val kept = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("live-rewind", 0)
        assertEquals("share", kept.getString("where", null))
        // The channel plays all the same, and the reason is said when it's asked to pause.
        watch(1)
        waitFor("the reason") { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); vm.osd?.contains("needs a server and a share") == true }
        assertFalse(vm.paused)
        rule.runOnUiThread { r.saveShare("", "", null) }
        assertFalse(r.shareReady); assertFalse("the login goes too", r.shareHasPassword)
        kept.edit().clear().commit()
    }

    @Test fun `switched off, live TV plays as it did and the buttons say where to switch it on`() {
        watch()
        key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertFalse(vm.paused); assertFalse(vm.liveRewind.behind)
        assertTrue(vm.osd, vm.osd!!.contains("Settings › Playback"))
        assertTrue(File(dir, LiveCopy.FOLDER).listFiles().orEmpty().isEmpty())
        // Nothing of a transport button is left for Android to give to another app, its release included.
        rule.runOnUiThread { for (k in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP)) for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertTrue("$k $a", MainActivity.ownsTransport(KeyEvent(0, 0, a, k, 0), playing = true)) }
        // ◀ still shows the info bar, as the owner asked.
        key(KeyEvent.KEYCODE_DPAD_LEFT); assertFalse(vm.liveRewind.behind); assertFalse(bar())
    }
}
