package com.avidviewer.tv

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.DiskPlace
import com.avidviewer.tv.data.Program
import com.avidviewer.tv.data.Recording
import com.avidviewer.tv.data.RecordingPlace
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.FAV_GROUP
import com.avidviewer.tv.ui.NavMode
import com.avidviewer.tv.ui.PlayContext
import com.avidviewer.tv.ui.Recordings
import com.avidviewer.tv.ui.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Recording shows from the screens (Dec 25, 2026), with channels served from this computer and a folder for a drive. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class RecordingsUiTest {
    /** A TV has no touch screen: before the window opens, so it shows a highlight. */
    @get:Rule(order = 0) val remote = object : org.junit.rules.ExternalResource() { override fun before() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var vm: AppViewModel
    private lateinit var dir: File
    private val asked = AtomicInteger()
    private val open = AtomicInteger()
    /** How many streams the made-up provider allows. */
    @Volatile private var allowed = 9
    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))

    private fun serve() = kotlin.concurrent.thread(isDaemon = true) {
        while (!server.isClosed) {
            val c = runCatching { server.accept() }.getOrNull() ?: break
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    c.use {
                        val r = it.getInputStream().bufferedReader()
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                        if (open.get() >= allowed) { it.getOutputStream().apply { write("HTTP/1.1 458 In use\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }; return@use }
                        asked.incrementAndGet(); open.incrementAndGet()
                        try {
                            it.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
                                val ts = TestTs(); write(ts.ms(100_000)); flush()
                                while (true) { write(ts.ms(1_000)); flush(); Thread.sleep(200) }
                            }
                        } finally { open.decrementAndGet() }
                    }
                }
            }
        }
    }

    @Before fun start() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        app.getSharedPreferences("live-rewind", 0).edit().clear().commit()
        app.getSharedPreferences("recordings", 0).edit().clear().putBoolean("on", true).commit()
        dir = File.createTempFile("drive", "").also { it.delete(); it.mkdirs() }
        RecordingPlace.forTests = DiskPlace(dir)
        serve()
        val store = com.avidviewer.tv.data.Store(app)
        store.saveChannels(TestData.P1, (1..6).map { com.avidviewer.tv.data.Channel("${TestData.P1}:n$it", "News $it", "NEWS", null, "http://127.0.0.1:${server.localPort}/$it.ts", "epg$it") })
        val half = 30 * 60_000L; val at = System.currentTimeMillis() / half * half
        store.saveGuide(TestData.P1, (1..6).associate { c -> "epg$c" to (0 until 20).map { k -> Program(at + k * half, at + (k + 1) * half, listOf("Harbor Lights", "Metro Tonight", "Kitchen Table", "The Long Way Home")[(k + c) % 4], "Episode $k", k == 0) } })
        vm = AppViewModel(app)
        rule.setContent { AppRoot(vm) }
        rule.runOnUiThread { rule.activity.window.decorView.requestFocus() }
        waitFor("the channels") { vm.channels.isNotEmpty() && vm.guide.isNotEmpty() }
    }
    @After fun stop() {
        rule.runOnUiThread { vm.recordings.active?.let { vm.recordings.remove(it.plan) }; vm.stop(); vm.player.release() }
        val end = System.currentTimeMillis() + 10_000; while (vm.recordings.recorder.busy && System.currentTimeMillis() < end) Thread.sleep(20)
        server.close(); RecordingPlace.forTests = null; dir.deleteRecursively()
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("recordings", 0).edit().clear().commit()
    }

    private fun settle(ms: Long = 150) { rule.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms)); Thread.sleep(30); rule.waitForIdle() }
    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { settle(); if (cond()) return }
        throw AssertionError("waited for $what; asked=${asked.get()} open=${open.get()} screen=${vm.screen}/${vm.navMode} active=${vm.recordings.active} list=${vm.recordings.list} problem=${vm.recordings.problem} notice=${vm.notice} error=${vm.playerError} inUse=${vm.inUse} cause=${generateSequence<Throwable>(vm.player.playerError) { it.cause }.joinToString(" < ")} highlighted=${highlighted()} trail=${vm.focusTrail.toList().takeLast(12)}")
    }
    private fun highlighted() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString { n -> n.config.joinToString(";") { (k, v) -> "${k.name}=$v" }.take(200) }
    private fun key(code: Int) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            rule.activity.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0)); rule.activity.dispatchKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, code, 0))
        }
        settle()
    }
    /** OK on it, without a touch: a touch would take the highlight away, as a remote never does. */
    private fun press(tag: String) { rule.onNodeWithTag(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
    private fun shown(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun lit(tag: String) = rule.onAllNodes(hasTestTag(tag) and isFocused()).fetchSemanticsNodes().isNotEmpty()
    private fun text(t: String) = rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun shot(name: String) {
        settle(400)
        runCatching {
            rule.runOnUiThread {
                val v = rule.activity.window.decorView
                val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
                val out = File("build/reports/tests/testDebugUnitTest/screens").also { it.mkdirs() }
                File(out, "recordings-$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.onFailure { println("screenshot $name skipped: $it") }
    }
    private fun watch(n: Int) { rule.runOnUiThread { vm.openFullScreen(vm.channels[n].key, PlayContext.GROUP) }; waitFor("full screen") { vm.screen == Screen.PLAYER && vm.currentKey == vm.channels[n].key && open.get() == 1 } }

    @Test fun `recorded while watching, kept after leaving the app, played from the list, and back to where it was`() {
        watch(1)
        val before = asked.get()
        key(KeyEvent.KEYCODE_MENU); waitFor("the panel") { shown("av-record") && shown("av-record-open") }
        waitFor("the first setting, highlighted") { lit("av-format") }; shot("panel")
        press("av-record")
        waitFor("saving") { (vm.recordings.active?.ms ?: 0) > 50_000 }
        key(KeyEvent.KEYCODE_DPAD_CENTER); waitFor("the mark") { shown("rec-mark") }; shot("info-bar")
        assertEquals("over the channel's own connection", before, asked.get()); assertEquals(1, open.get())
        // Home: playback stops, the recording doesn't.
        rule.runOnUiThread { vm.stop() }; settle(500)
        val had = vm.recordings.active!!.ms
        waitFor("more of it") { vm.recordings.active!!.ms > had + 1_000 }
        assertEquals(before, asked.get()); assertEquals(1, open.get())
        rule.runOnUiThread { vm.recordings.remove(vm.recordings.active!!.plan) }
        waitFor("the end") { vm.recordings.active == null && vm.recordings.list?.size == 1 && open.get() == 0 }

        rule.runOnUiThread { vm.closeFullScreen(); vm.openRecordings() }
        waitFor("the list, its row highlighted") { vm.screen == Screen.RECORDINGS && lit("rec-row") }; shot("list-one")
        // (The made-up channel has no real picture; real ones are played in the test below.)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("it plays") { vm.screen == Screen.PLAYER && vm.vodPlaying?.kind == Recordings.KIND }
        key(KeyEvent.KEYCODE_BACK)
        waitFor("the list again, on it") { vm.screen == Screen.RECORDINGS && lit("rec-row") }
        key(KeyEvent.KEYCODE_BACK)
        waitFor("Live TV, on Recordings") { vm.screen == Screen.GUIDE && lit("nav-recordings") }; shot("live-tv-menu")
        key(KeyEvent.KEYCODE_DPAD_UP); assertFalse("the highlight is the viewer's again", lit("nav-recordings"))
    }

    @Test fun `a show in the guide is set, marked, and taken off again`() {
        rule.runOnUiThread { vm.navSelect(Screen.GUIDE); vm.selectedGroup = "NEWS"; vm.navMode = NavMode.GROUPS }
        settle(500)
        val c = vm.channels[2]; val p = vm.programs(c)[2]
        rule.runOnUiThread { vm.menuProgram = p; vm.channelMenu = c.key }
        waitFor("the options") { shown("record-show") }
        press("record-show")
        waitFor("how, with Record highlighted") { lit("record-go") }
        press("record-go")
        waitFor("set") { vm.recordings.planned.size == 1 }
        val plan = vm.recordings.planned.single()
        assertEquals(p.start - 60_000, plan.from); assertEquals(p.end + 5 * 60_000, plan.until); assertEquals(TestData.P1, plan.playlistId)
        assertNull(vm.recordings.active)
        waitFor("the red dot") { shown("rec-dot") }; shot("guide")
        rule.runOnUiThread { vm.openRecordings() }; waitFor("the list") { lit("rec-row") }; shot("list-set")
        rule.runOnUiThread { vm.closeRecordings(); vm.menuProgram = p; vm.channelMenu = c.key }
        waitFor("the options") { shown("record-remove") }
        press("record-remove")
        waitFor("taken off") { vm.recordings.planned.isEmpty() && !shown("rec-dot") }
    }

    @Test fun `with one stream allowed, another channel asks first, and the recording is safe until then`() {
        allowed = 1
        watch(1)
        rule.runOnUiThread { vm.recordOpen() }; waitFor("saving") { (vm.recordings.active?.ms ?: 0) > 50_000 }
        rule.runOnUiThread { vm.step(1) }
        waitFor("the question, highlighted", 30_000) { lit("taken-watch") }
        assertNull("not the message about other devices", vm.inUse); assertEquals(1, open.get())
        press("taken-watch")
        waitFor("back on it") { vm.currentKey == vm.channels[1].key && vm.recordings.takesStream == null && vm.playerError == null }
        assertEquals(1, open.get()); assertTrue(vm.recordings.active != null)
        rule.runOnUiThread { vm.step(1) }
        waitFor("the question again", 30_000) { lit("taken-watch") }
        press("taken-stop")
        waitFor("the other channel", 40_000) { vm.recordings.active == null && open.get() == 1 && vm.playerError == null && vm.currentKey == vm.channels[2].key }
        waitFor("what was saved") { vm.recordings.list?.size == 1 }
    }

    @Test fun `two files play as one, a place is kept for each, and deleting asks first`() {
        val place = RecordingPlace.current(vm.getApplication())
        val clip = javaClass.getResourceAsStream("/ts/recorded-30s.ts")!!.readBytes() // a real picture and sound
        // Said to be 25 s, as the recorder's count can be a little off: the player goes by the file.
        fun put(name: String): Recording.Part { place.write(name, clip); return Recording.Part(name, clip.size.toLong(), 25_000) }
        fun rec(id: String, title: String, at: Long, state: String = Recording.DONE, why: String? = null) = Recording(id, title, "The Last Ferry", "News 1", at, at, listOf(put("$title/$id.ts"), put("$title/$id - pt2.ts"), put("$title/$id - pt3.ts")), state, why)
            .also { place.write(Recording.infoName(id), it.toJson().toString().toByteArray()) }
        val now = System.currentTimeMillis()
        rec("r1", "Harbor Lights", now - 3_600_000); rec("r2", "Metro Tonight", now - 7_200_000, Recording.CUT, "the channel isn't answering"); rec("r3", "Kitchen Table", now - 90_000_000)
        rule.runOnUiThread { vm.openRecordings() }
        waitFor("three, the first highlighted") { vm.recordings.list?.size == 3 && lit("rec-row") }; shot("list")
        assertFalse("one TV has the USB drive", text("recorded on"))
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("both files' length") { vm.vodPlaying?.key == "rec:r2" && vm.player.duration > 74_000 && vm.player.playbackState == androidx.media3.common.Player.STATE_READY }
        assertNull(vm.playerError)
        rule.runOnUiThread { vm.player.seekTo(68_000) }; waitFor("in the third file") { vm.player.currentPosition >= 68_000 && vm.player.playbackState == androidx.media3.common.Player.STATE_READY }
        assertNull(vm.playerError)
        key(KeyEvent.KEYCODE_BACK)
        waitFor("its place") { vm.resumeOf("rec:r2") >= 68_000 && lit("rec-row") }; assertTrue(text("left"))
        key(KeyEvent.KEYCODE_MENU); waitFor("its menu") { shown("rec-restart") && shown("rec-delete") }
        press("rec-delete"); waitFor("the question") { shown("rec-delete-yes") }
        assertEquals("nothing gone yet", 3, vm.recordings.list!!.size)
        press("rec-delete-yes")
        waitFor("gone, and the highlight on the next") { vm.recordings.list!!.map { it.id } == listOf("r1", "r3") && lit("rec-row") }
        assertFalse(File(dir, "${RecordingPlace.FOLDER}/Metro Tonight").exists())
        // On Continue watching too.
        rule.runOnUiThread { vm.closeRecordings(); vm.navSelect(Screen.CONTINUE) }
        waitFor("the row, its first tile highlighted") { shown("cw-recordings") && lit("cw-tile") }; shot("continue")
    }

    @Test fun `on a share the list says which TV recorded each show`() {
        val place = RecordingPlace.current(vm.getApplication()); val now = System.currentTimeMillis()
        place.write("Harbor Lights/a.ts", ByteArray(5)); place.write(Recording.tvName("other"), "Bedroom".toByteArray())
        fun put(id: String, by: String, at: Long) = place.write(Recording.infoName(id), Recording(id, "Harbor Lights", "The Last Ferry", "News 1", at, at, listOf(Recording.Part("Harbor Lights/a.ts", 1_900_000_000, 3_600_000)), Recording.DONE, by = by, at = at).toJson().toString().toByteArray())
        put("a", "other", now - 3_600_000); put("b", "before names", now - 7_200_000)
        rule.runOnUiThread { vm.recordings.saveTo(share = true); vm.openRecordings() }
        waitFor("the name") { vm.recordings.list?.size == 2 && text("recorded on Bedroom") && lit("rec-row") }; shot("list-share")
        assertEquals("none said for the one that's unknown", 1, rule.onAllNodesWithText("recorded on", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        key(KeyEvent.KEYCODE_MENU); waitFor("its menu") { shown("rec-made-by") && text("Recorded on Bedroom") }
    }

    @Test fun `one file has its own length and can be moved about in`() {
        val place = RecordingPlace.current(vm.getApplication()); val clip = javaClass.getResourceAsStream("/ts/recorded-30s.ts")!!.readBytes()
        place.write("Harbor Lights/a.ts", clip)
        rule.runOnUiThread { vm.playRecording(Recording("a", "Harbor Lights", null, "News 1", 1, 1, listOf(Recording.Part("Harbor Lights/a.ts", clip.size.toLong(), 25_000)), Recording.DONE)) }
        waitFor("its length") { vm.player.duration in 29_000..31_500 && vm.player.playbackState == androidx.media3.common.Player.STATE_READY }
        rule.runOnUiThread { vm.player.seekTo(20_000) }
        waitFor("20 s in") { vm.player.currentPosition >= 20_000 && vm.player.playbackState == androidx.media3.common.Player.STATE_READY }
        assertNull(vm.playerError)
    }

    @Test fun `every new episode is set from the guide, listed, and taken off again`() {
        rule.runOnUiThread { vm.navSelect(Screen.GUIDE); vm.selectedGroup = "NEWS"; vm.navMode = NavMode.GROUPS }
        settle(500)
        val c = vm.channels[2]; val p = vm.programs(c)[2] // on every two hours; its guide marks only the first show new
        rule.runOnUiThread { vm.menuProgram = p; vm.channelMenu = c.key }
        waitFor("the options") { shown("record-every") }; shot("menu-every")
        press("record-every")
        waitFor("what counts as new") { lit("record-go") && text("no new episode in the coming days") }; shot("every")
        rule.runOnUiThread { vm.recordAsk = null }; waitFor("closed") { !shown("record-go") }
        // A guide that marks this show's episodes.
        val store = vm.live
        store.replacingGuide(TestData.P1) { add -> vm.programs(c).forEach { add("epg3", it.copy(isNew = it.title == p.title)) } }
        rule.runOnUiThread { vm.askRecord(c.key, p, every = true) }
        waitFor("how many") { lit("record-go") && text("new in the coming days") }
        press("record-go")
        waitFor("the episodes") { vm.recordings.planned.size == vm.programs(c).count { it.title == p.title && it.end > System.currentTimeMillis() } && vm.recordings.planned.all { it.series.isNotEmpty() } }
        rule.runOnUiThread { vm.openRecordings() }; waitFor("the list") { lit("rec-row") && text("every new episode") }; shot("list-every")
        val first = vm.recordings.planned.first()
        rule.runOnUiThread { vm.closeRecordings(); vm.recordShow(c, Program(first.airStart, first.airEnd, "Something Else", null, false)) }
        waitFor("the episode gave way") { vm.recordings.skipped.size == 1 && vm.recordings.planned.any { it.title == "Something Else" } }
        rule.runOnUiThread { vm.openRecordings() }; waitFor("it says so") { text("is at the same time") }; shot("list-conflict")
        rule.runOnUiThread { vm.closeRecordings(); vm.menuProgram = p; vm.channelMenu = c.key }
        waitFor("the options") { shown("series-remove") }
        press("series-remove")
        waitFor("only the one by hand") { vm.recordings.planned.map { it.title } == listOf("Something Else") && vm.recordings.series.isEmpty() }
    }

    @Test fun `off, nothing of it shows, and it's switched on in Settings`() {
        rule.runOnUiThread { vm.recordings.turn(false); vm.navSelect(Screen.GUIDE); vm.selectedGroup = FAV_GROUP; vm.navMode = NavMode.GROUPS }
        settle(500); assertFalse(shown("nav-recordings"))
        rule.runOnUiThread { vm.navSelect(Screen.SETTINGS); vm.settingsSection = "playback"; vm.settingsInContent = true }; settle()
        rule.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("recordings-on"))
        press("recordings-on")
        waitFor("ready") { vm.recordings.on && vm.recordings.check?.startsWith("Ready") == true }; shot("settings")
    }
}
