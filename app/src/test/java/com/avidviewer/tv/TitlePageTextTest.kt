package com.avidviewer.tv

import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.Art
import com.avidviewer.tv.data.VodItem
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.Screen
import org.junit.Assert.assertEquals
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

/**
 * Jan 1, 2027 (owner): the title page's text isn't cut off. Run as a TV ("leanback"): only there does a list scroll
 * the highlighted button to 30% of the screen, which pushed the title off the top. Text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class TitlePageTextTest {
    /** A remote, not a finger: outside touch mode the highlight shows and can be put on a button. */
    @get:Rule(order = 0) val remote = object : org.junit.rules.ExternalResource() { override fun before() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var vm: AppViewModel
    private val out = File("build/reports/tests/testDebugUnitTest/screens").apply { mkdirs() }

    @Before
    fun start() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        TestData.seed(app)
        vm = AppViewModel(app)
        // In the app's theme: its line spacing makes the text taller than it is without one.
        rule.setContent { androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) { AppRoot(vm) } }
        rule.runOnUiThread { rule.activity.window.decorView.requestFocus() }
        waitFor("channels") { vm.channels.isNotEmpty() }
    }

    private fun settle() = repeat(3) {
        rule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        Thread.sleep(40)
        rule.waitForIdle()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 40_000
        while (!cond()) { assertTrue("timed out waiting for $what", System.currentTimeMillis() < end); settle() }
    }

    private fun key(k: Key) {
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, k.nativeKeyCode, 0))
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, k.nativeKeyCode, 0))
        }
        settle()
    }

    private fun shot(name: String) = rule.runOnUiThread {
        val v = rule.activity.window.decorView
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun focused() = rule.onAllNodes(isFocused()).fetchSemanticsNodes()
        .joinToString("/") { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }

    /** How far the title's top is above the screen's top edge, in px (0 or less: all of it shows). */
    private fun titleCut() = rule.onNodeWithTag("detail-title").fetchSemanticsNode().let { -it.positionInRoot.y }

    /** The details' texts that end in "…" or are cut by their box. */
    private fun cropped(): List<String> = rule.onAllNodes(hasAnyAncestor(hasTestTag("vod-detail")) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes().mapNotNull { n ->
            val l = mutableListOf<TextLayoutResult>()
            n.config[SemanticsActions.GetTextLayoutResult].action?.invoke(l)
            l.firstOrNull()?.takeIf { r -> r.didOverflowHeight || (0 until r.lineCount).any { r.isLineEllipsized(it) } }?.layoutInput?.text?.text
        }

    private fun bottomOf(text: String): Float = rule.onAllNodes(SemanticsMatcher("has $text") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true }, useUnmergedTree = true)
        .fetchSemanticsNodes().maxOf { it.positionInRoot.y + it.size.height }

    private val screenHeight get() = rule.activity.window.decorView.height.toFloat()

    private fun open(name: String, plot: String, kind: String = "movie", check: () -> Unit) = Provider(name, plot).use { server ->
        rule.runOnIdle { vm.addPlaylist("Provider", "xtream", "http://127.0.0.1:${server.port}", "u", "", "", "", liveOn = false, vodOn = true) }
        waitFor("the provider") { vm.playlists.any { it.name == "Provider" } }
        val pid = vm.playlists.first { it.name == "Provider" }.id
        rule.runOnIdle { vm.navSelect(if (kind == "movie") Screen.MOVIES else Screen.SERIES) }
        settle()
        val v = if (kind == "movie") {
            // The list shows a title once; the page counts its copies.
            waitFor("the movies") { vm.vodOf("movie").any { it.playlistId == pid && vm.versionsOfItem(it).size == 3 } }
            vm.vodOf("movie").first { it.playlistId == pid }
        } else VodItem("$pid:s1", pid, "series", name, null, "", seriesId = "1", category = "EN | Drama Series", year = "2026")
        rule.runOnIdle { vm.putArtForTests(v, Art(null, "", 6.7, 263, listOf(35))); vm.openVodDetail(v) }
        waitFor("the details") { vm.vodInfo != null && (kind == "movie" || vm.detailEpisodes?.isNotEmpty() == true) }
        // Play (or a series' next episode) takes the highlight by itself; the page may scroll for it.
        waitFor("the highlight (${focused()})") { focused().contains(if (kind == "movie") "Play" else "Episode number 1") }
        settle()
        check()
    }

    private val plot = "Henry, the son of a retired ferry captain, plans to marry Olivia, a strong-willed former negotiator who appears to be his complete mismatch. To everyone's shock his grandfather takes a liking to her, and her rise into the family's inner circle sparks chaos before the old man's 80th birthday party."

    @Test
    fun aMoviePageOpensWithItsWholeTitleAndText() = open("The Long Way Back to Harbor Street (2026)", plot) {
        // Along the buttons and back: each move scrolls the page for the highlighted button.
        key(Key.DirectionRight); key(Key.DirectionLeft)
        shot("t-movie")
        assertTrue("on Play (${focused()})", focused().contains("Play"))
        assertTrue("the title is cut off at the top by ${titleCut()} px", titleCut() <= 0f)
        assertEquals("cut-off text", emptyList<String>(), cropped())
        assertTrue("the last line is off the screen", bottomOf("Director:") <= screenHeight)
    }

    /** A very long description isn't shortened: Down reads on to its end, Up goes back to the title. */
    @Test
    fun aVeryLongDescriptionCanBeReadToItsEnd() = open("The Chronicles of the Lighthouse Keepers: The Return to the Forgotten Northern Shore (2026)", List(4) { plot }.joinToString(" ")) {
        key(Key.DirectionRight)
        assertEquals("cut-off text", emptyList<String>(), cropped())
        assertTrue("the title is cut off", titleCut() <= 0f)
        shot("t-long-top")
        assertTrue("the test's text should be longer than the screen", bottomOf("Director:") > screenHeight)
        repeat(6) { key(Key.DirectionDown) }
        shot("t-long-end")
        assertTrue("the end of the details can't be reached", bottomOf("Director:") <= screenHeight)
        repeat(6) { key(Key.DirectionUp) }
        assertTrue("Up doesn't go back to the title", titleCut() <= 0f)
    }

    /** A series: Up from the episodes to the buttons shows its whole title again. */
    @Test
    fun aSeriesShowsItsWholeTitleFromTheButtons() = open("The Long Way Back to Harbor Street (2026)", plot, "series") {
        shot("t-series-open")
        var n = 0
        while (!focused().contains("My List") && n++ < 8) key(Key.DirectionUp)
        shot("t-series-buttons")
        assertTrue("couldn't go Up to the buttons (${focused()})", focused().contains("My List"))
        assertTrue("the title is cut off at the top by ${titleCut()} px", titleCut() <= 0f)
        assertEquals("cut-off text", emptyList<String>(), cropped())
        n = 0
        while (!focused().contains("Season 1") && n++ < 4) key(Key.DirectionDown)
        assertTrue("couldn't go Down to the seasons (${focused()})", focused().contains("Season 1"))
    }


    /** A provider with one movie in three copies, and a series. */
    private class Provider(name: String, plot: String) : AutoCloseable {
        private val info = """"name":"$name","plot":"$plot","genre":"Comedy","releasedate":"2026-01-01","duration":"01:45:30","rating":"6.863","mpaa_rating":"PG-13","cast":"Morgan Ellery, Priya Castellanos, Jonathan Whitcombe, Skyler Brandt, Teresa Polanco, Beatrice Feldman, Oliver Lindqvist","director":"Jonah Hartwell""""
        private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port get() = socket.localPort
        init {
            Thread {
                while (!socket.isClosed) {
                    val c = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching { c.use { conn ->
                        val r = conn.getInputStream().bufferedReader()
                        val target = r.readLine().split(" ")[1]
                        while (!r.readLine().isNullOrEmpty()) { }
                        val body = when {
                            target.contains("get_vod_info") -> "{\"info\":{$info}}"
                            target.contains("get_series_info") -> "{\"info\":{$info},\"episodes\":{\"1\":[" + (1..8).joinToString(",") { """{"id":"$it","episode_num":$it,"title":"Episode number $it","container_extension":"mp4","info":{}}""" } + "]}}"
                            target.contains("get_vod_categories") -> """[{"category_id":"1","category_name":"VOD | English 2026"},{"category_id":"2","category_name":"VOD | New releases"},{"category_id":"3","category_name":"VOD | Comedy"}]"""
                            target.contains("get_vod_streams") -> "[" + (1..3).joinToString(",") { """{"stream_id":$it,"name":"$name","category_id":"$it","container_extension":"mp4","added":"1"}""" } + "]"
                            target.contains("action=") -> "[]"
                            else -> """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}"""
                        }.toByteArray()
                        conn.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                    } }
                }
            }.apply { isDaemon = true; start() }
        }
        override fun close() { runCatching { socket.close() } }
    }
}
