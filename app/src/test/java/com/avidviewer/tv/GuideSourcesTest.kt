package com.avidviewer.tv

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.GuideChannel
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.suggestMatches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

/** Guide sources per playlist, the first source winning per channel, time offsets, matching by hand, refresh setting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GuideSourcesTest {

    private val made = ArrayList<AppViewModel>()
    private fun track(vm: AppViewModel) = vm.also { made.add(it) }

    /** Stops each test's background work (downloads, timers) so nothing runs into the next test. */
    @org.junit.After
    fun stopBackgroundWork() {
        made.forEach { vm -> vm.viewModelScope.cancel() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private val hour = 3600_000L
    private val base = (System.currentTimeMillis() / hour) * hour

    private fun prog(ch: String, title: String, startH: Int) =
        """<programme channel="$ch" start="${fmt.format(base + startH * hour)}" stop="${fmt.format(base + (startH + 1) * hour)}"><title>$title</title></programme>"""

    private val guideA = """<?xml version="1.0"?><tv>
        <channel id="epgbig1"><display-name>BIG One</display-name></channel>
        ${prog("epgbig1", "From A", 0)}
        </tv>"""
    private val guideB = """<?xml version="1.0"?><tv>
        <channel id="epgbig1"><display-name>BIG One</display-name></channel>
        <channel id="epgbig2"><display-name>BIG Two</display-name></channel>
        <channel id="extra.us"><display-name>Extra One</display-name></channel>
        ${prog("epgbig1", "From B", 0)}
        ${prog("epgbig2", "From B two", 0)}
        ${prog("extra.us", "Extra Show", 0)}
        </tv>"""

    private fun serve(): ServerSocket {
        val s = ServerSocket(0)
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    c.use { conn ->
                        val r = conn.getInputStream().bufferedReader()
                        val line = r.readLine() ?: return@use
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                        val body = (if (line.contains("/b.xml")) guideB else guideA).toByteArray()
                        conn.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body); flush()
                        }
                    }
                }
            }
        }
        return s
    }

    private fun idleUntil(what: String, timeoutMs: Long = 30_000, info: () -> String = { "" }, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for: $what ${info()}")
            // Move the test clock too, so short waits in the app (like the 2.5 s before re-downloading) pass.
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            Thread.sleep(25)
        }
    }

    @Test
    fun sourcesMergeInOrderWithOffsetsAndHandMatches() {
        TestData.seed(app)
        val vm = track(AppViewModel(app))
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val p1 = vm.playlists.first { it.id == TestData.P1 }
        // An older single guide address becomes a source and keeps replacing the provider's guide, as before.
        assertFalse(p1.providerGuide)
        assertEquals(1, p1.epgSources.size)
        serve().use { srv ->
            val root = "http://127.0.0.1:${srv.localPort}"
            vm.removeEpgSource(TestData.P1, p1.epgSources.first().id)
            vm.addEpgSource(TestData.P1, "Source A", "$root/a.xml", 0)
            vm.addEpgSource(TestData.P1, "Source B", "$root/b.xml", 2)
            val pl = { vm.playlists.first { it.id == TestData.P1 } }
            assertEquals(listOf("Source A", "Source B"), pl().epgSources.map { it.name })
            idleUntil("both sources downloaded (${vm.guideSourceStatus})") {
                vm.guideBusy == null && pl().epgSources.all { s -> vm.guideSourceStatus[TestData.P1 + "|" + s.id]?.startsWith("Updated") == true } &&
                    vm.programs(vm.channel("${TestData.P1}:big2")).isNotEmpty()
            }
            val big1 = vm.programs(vm.channel("${TestData.P1}:big1"))
            assertEquals("the first source wins", "From A", big1.single().title)
            val big2 = vm.programs(vm.channel("${TestData.P1}:big2")).single()
            assertEquals("From B two", big2.title)
            assertEquals("Source B's +2 h offset", base + 2 * hour, big2.start)

            // Match a channel by hand to a guide channel the provider never linked.
            val list = kotlinx.coroutines.runBlocking { vm.guideChannels(TestData.P1) }
            assertTrue(list.any { it.id == "extra.us" && it.name == "Extra One" })
            assertEquals("extra.us", suggestMatches("Extra One HD", list).first().id)
            vm.setEpgMatch("${TestData.P1}:big3", "extra.us")
            idleUntil("hand match downloaded") { vm.programs(vm.channel("${TestData.P1}:big3")).firstOrNull()?.title == "Extra Show" }
            // "No guide", then back to the provider's match.
            vm.setEpgMatch("${TestData.P1}:big1", "")
            assertTrue(vm.programs(vm.channel("${TestData.P1}:big1")).isEmpty())
            vm.setEpgMatch("${TestData.P1}:big1", null)
            assertEquals("From A", vm.programs(vm.channel("${TestData.P1}:big1")).single().title)

            // Turning a source off and deleting one.
            val b = pl().epgSources.first { it.name == "Source B" }
            vm.setEpgSourceEnabled(TestData.P1, b.id, false)
            assertFalse(pl().epgSources.first { it.id == b.id }.enabled)
            vm.removeEpgSource(TestData.P1, b.id)
            assertEquals(listOf("Source A"), pl().epgSources.map { it.name })
        }
        // Saved with the playlist.
        val saved = Store(app).loadPlaylists().first { it.id == TestData.P1 }
        assertEquals(listOf("Source A"), saved.epgSources.map { it.name })
        assertEquals("extra.us", Store(app).loadPrefs().epgMap["${TestData.P1}:big3"])
    }

    /** DATA-05: a guide that hasn't changed (ETag) isn't downloaded again; the saved one is kept. */
    @Test
    fun anUnchangedGuideIsNotDownloadedAgain() {
        TestData.seed(app)
        val vm = track(AppViewModel(app))
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val bodies = java.util.concurrent.atomic.AtomicInteger()
        val notModified = java.util.concurrent.atomic.AtomicInteger()
        val s = ServerSocket(0)
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                c.use { conn ->
                    val r = conn.getInputStream().bufferedReader()
                    r.readLine() ?: return@use
                    var cond = false
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("If-None-Match:", true) && l.contains("\"v1\"")) cond = true }
                    val out = conn.getOutputStream()
                    if (cond) { notModified.incrementAndGet(); out.write("HTTP/1.1 304 Not Modified\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n".toByteArray()) }
                    else {
                        bodies.incrementAndGet()
                        val body = guideA.toByteArray()
                        out.write("HTTP/1.1 200 OK\r\nETag: \"v1\"\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(body)
                    }
                    out.flush()
                }
            }
        }
        s.use { srv ->
            val p1 = vm.playlists.first { it.id == TestData.P1 }
            vm.removeEpgSource(TestData.P1, p1.epgSources.first().id)
            vm.addEpgSource(TestData.P1, "Source A", "http://127.0.0.1:${srv.localPort}/a.xml", 0)
            val src = { vm.playlists.first { it.id == TestData.P1 }.epgSources.first() }
            idleUntil("first download", info = { "(${vm.guideSourceStatus}; status=${vm.status}; busy=${vm.guideBusy}; bodies=${bodies.get()}; source=${src().url}; sources=${vm.playlists.first { it.id == TestData.P1 }.epgSources.size})" }) {
                // Downloaded once. An automatic re-check may already have run and said "unchanged" (the test clock moves fast).
                val st = vm.guideSourceStatus[TestData.P1 + "|" + src().id]
                vm.guideBusy == null && bodies.get() == 1 && (st?.startsWith("Updated") == true || st?.contains("unchanged") == true)
            }
            assertEquals(1, bodies.get())
            vm.refreshGuideNow(TestData.P1)
            idleUntil("checked again (${vm.guideSourceStatus})") { vm.guideBusy == null && vm.guideSourceStatus[TestData.P1 + "|" + src().id]?.contains("unchanged") == true }
            assertTrue("asked whether it changed", notModified.get() >= 1)
            assertEquals("not downloaded again", 1, bodies.get())
            assertEquals("the saved guide is kept", "From A", vm.programs(vm.channel("${TestData.P1}:big1")).single().title)
        }
    }

    /** Dec 25, 2026: a channel without listings gets the guide channel of the same name; its own, or a hand match, always wins. */
    @Test
    fun channelsWithoutListingsAreMatchedByName() {
        TestData.seed(app)
        val dead = "http://127.0.0.1:1"
        val key = { n: String -> "${TestData.P1}:$n" }
        fun ch(n: String, name: String, epg: String?) = com.avidviewer.tv.data.Channel(key(n), name, "US| ENTERTAINMENT", null, "$dead/$n.ts", epg)
        Store(app).saveChannels(TestData.P1, listOf(
            ch("own", "US: Alpha HD", "alpha.us"), ch("noid", "US: Bravo FHD", null), ch("deadid", "US: Charlie Network", "old-charlie"),
            ch("west", "US: Bravo West", null), ch("hand", "US: Delta HD", null), ch("none", "US: Echo HD", null),
        ))
        val guide = """<?xml version="1.0"?><tv>
            <channel id="alpha.us"><display-name>Alpha</display-name></channel><channel id="alpha2.us"><display-name>Alpha HD</display-name></channel>
            <channel id="bravo.us"><display-name>Bravo</display-name></channel><channel id="charlie.us"><display-name>Charlie</display-name></channel>
            <channel id="delta.us"><display-name>Delta</display-name></channel><channel id="echo.us"><display-name>Echo</display-name></channel>
            ${prog("alpha.us", "Alpha Show", 0)}${prog("alpha2.us", "Wrong Show", 0)}${prog("bravo.us", "Bravo Show", 0)}
            ${prog("charlie.us", "Charlie Show", 0)}${prog("delta.us", "Delta Show", 0)}</tv>""".toByteArray()
        val vm = track(AppViewModel(app))
        idleUntil("channels") { vm.channel(key("own")) != null }
        fun title(n: String) = vm.programs(vm.channel(key(n))).firstOrNull()?.title
        ServerSocket(0).use { s ->
            thread(isDaemon = true) {
                while (!s.isClosed) {
                    val c = runCatching { s.accept() }.getOrNull() ?: break
                    c.use { conn ->
                        val r = conn.getInputStream().bufferedReader()
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                        conn.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${guide.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(guide); flush() }
                    }
                }
            }
            val old = vm.playlists.first { it.id == TestData.P1 }.epgSources.first().id
            vm.removeEpgSource(TestData.P1, old)
            vm.addEpgSource(TestData.P1, "Guide", "http://127.0.0.1:${s.localPort}/g.xml", 0)
            idleUntil("matched by name", info = { "${vm.guideSourceStatus} ${vm.guideMatchCounts(TestData.P1)}" }) { vm.guideBusy == null && title("noid") == "Bravo Show" }
            assertEquals("its own listings stay", "Alpha Show", title("own"))
            assertFalse(vm.guideMatchedByName(key("own")))
            assertEquals("an id without listings", "Charlie Show", title("deadid"))
            assertTrue(vm.guideMatchedByName(key("deadid")))
            assertEquals("the West feed isn't the main one", null, title("west"))
            assertEquals("a guide channel without programmes isn't used", null, vm.epgIdOf(vm.channel(key("none"))!!))
            assertEquals(com.avidviewer.tv.data.GuideMatch.Counts(channels = 6, own = 1, matched = 3), vm.guideMatchCounts(TestData.P1))
            val logged = vm.playbackLog.entries().last { it.text.startsWith("Guide downloaded") }.text
            assertTrue(logged, logged.endsWith("6 channels · 1 with their own listings · 3 matched by name"))
            assertFalse("no channel names in the log", logged.contains("Bravo"))
            // Read just in case, and not needed: not kept.
            assertTrue(vm.live.guide(TestData.P1, listOf("alpha2.us"), 0L, Long.MAX_VALUE).isEmpty())
            // The list sent for checking: what was matched to what, no addresses, split to fit.
            val parts = kotlinx.coroutines.runBlocking { vm.nameMatchParts() }
            val lines = parts.single().trim().split('\n').map { it.split('\t').drop(1) }
            assertEquals(3, lines.size)
            assertTrue("$lines", listOf("US: Charlie Network", "US| ENTERTAINMENT", "charlie.us", "Charlie", "old-charlie") in lines)
            assertFalse(parts.single().contains("127.0.0.1"))
            val small = kotlinx.coroutines.runBlocking { vm.nameMatchParts(limit = 80) }
            assertEquals(3, small.size); assertEquals(parts.single(), small.joinToString(""))
            // A hand match wins, "No guide" too.
            vm.setEpgMatch(key("hand"), "alpha.us")
            assertEquals("Alpha Show", title("hand"))
            assertFalse(vm.guideMatchedByName(key("hand")))
            vm.setEpgMatch(key("hand"), "")
            assertEquals(null, title("hand"))
        }
        // Kept for the next start.
        assertEquals("bravo.us", Store(app).loadAutoGuides()[key("noid")])
    }

    @Test
    fun refreshEveryIsSavedAndUsed() {
        TestData.seed(app)
        val vm = track(AppViewModel(app))
        assertEquals(8, vm.prefs.guideRefreshHours)
        vm.setGuideRefreshHours(4)
        assertEquals(4 * hour, vm.guideMs())
        vm.setGuideRefreshHours(5) // not offered: ignored
        assertEquals(4, Store(app).loadPrefs().guideRefreshHours)
    }

    @Test
    fun suggestionsPreferTheSameName() {
        val list = listOf(GuideChannel("a", "ESPN 2", "s"), GuideChannel("b", "ESPN", "s"), GuideChannel("c", "CNN", "s"), GuideChannel("d", "ESPN News", "s"))
        val got = suggestMatches("US: ESPN HD", list).map { it.id }
        assertEquals("b", got.first())
        assertFalse(got.contains("c"))
    }
}
