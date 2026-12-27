package com.avidviewer.tv

import com.avidviewer.tv.data.Planned
import com.avidviewer.tv.data.Program
import com.avidviewer.tv.data.SeriesPlan
import com.avidviewer.tv.data.SeriesRule
import com.avidviewer.tv.data.Xmltv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/** Which episodes "Record every new episode" picks (Dec 25, 2026). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SeriesPlanTest {
    private val h = 3_600_000L
    private val zone = TimeZone.getTimeZone("America/Chicago")
    private val now = 1_798_221_600_000L // Dec 25, 2026, noon
    private fun rule(title: String = "Harbor Lights", id: String = "r", added: Long = now) = SeriesRule(id, title, "p:1", "One", "http://x/1.ts", "p", "p", "e", 0, 0, added, now + 8 * h)
    private fun show(at: Double, sub: String? = null, new: Boolean = false, repeat: Boolean = false, title: String = "Harbor Lights") =
        Program(now + (at * h).toLong(), now + ((at + 1) * h).toLong(), title, sub, new, repeat)
    private fun plan(guide: List<Program>, rules: List<SeriesRule> = listOf(rule()), fixed: List<Planned> = emptyList(), was: List<Planned> = emptyList(), done: Set<String> = emptySet(), at: Long = now) =
        SeriesPlan.plan(rules, rules.associate { it.id to guide }, fixed, was, done, at, zone)
    private fun SeriesPlan.Result.hours() = planned.map { (it.airStart - now) / h.toDouble() }

    @Test fun `marked new only, whatever the letters, and one of two airings`() {
        val r = plan(listOf(show(1.0, "Old"), show(3.0, "A", true), show(5.0, "A", true, title = "HARBOR LIGHTS"), show(27.0, "B", true), show(9.0, "A", true, title = "Harbor Lights Special")))
        assertEquals(listOf(3.0, 27.0), r.hours()); assertTrue(r.skipped.isEmpty())
    }
    @Test fun `a guide that marks only repeats`() = assertEquals(listOf(3.0), plan(listOf(show(1.0, "Old", repeat = true), show(3.0, "A"))).hours())
    @Test fun `no marks, each named episode once, never one recorded before`() {
        val guide = listOf(show(1.0, "A"), show(3.0, "B"), show(5.0, "A"), show(7.0, "C"))
        assertEquals(listOf(1.0, 3.0, 7.0), plan(guide).hours())
        assertEquals(listOf(1.0, 7.0), plan(guide, done = setOf(SeriesPlan.episode("Harbor lights", "b", 0))).hours())
    }
    @Test fun `no marks and no names, or the same line every time, is by time of day`() {
        for (sub in listOf(null, "News at eight")) assertEquals(listOf(8.0, 32.25), plan(listOf(show(2.0, sub), show(8.0, sub), show(14.0, sub), show(32.25, sub), show(40.0, sub))).hours())
        val daily = (0..3).map { show(8.0 + 24 * it, "News at eight", true) }
        assertEquals("marked new every day with the same line", 4, plan(daily).planned.size)
        assertEquals("one of them recorded: the others still are", 3, plan(daily, done = setOf(plan(daily).planned[0].episode)).planned.size)
        assertEquals(SeriesPlan.How.TIME, SeriesPlan.how("Harbor Lights", listOf(show(1.0), show(2.0))))
    }
    @Test fun `a daily show without names or marks is recorded where the channel marks its other shows`() {
        val others = listOf(show(1.0, "Pilot", true, title = "Metro Tonight"), show(5.0, "Old", repeat = true, title = "Kitchen Table"))
        assertEquals(listOf(8.0, 32.0), plan(others + show(2.0) + show(8.0) + show(32.0)).hours())
        assertEquals("called repeats, with nothing to tell them by", listOf(8.0, 32.0), plan(others + show(8.0, repeat = true) + show(32.0, repeat = true)).hours())
        assertEquals("the same line every time", listOf(8.0, 32.0), plan(others + show(8.0, "News at eight") + show(32.0, "News at eight")).hours())
        assertEquals("marked on some days: only those", listOf(32.0), plan(others + show(8.0) + show(32.0, new = true)).hours())
        assertTrue("named episodes that aren't marked are repeats", plan(others + show(8.0, "A") + show(32.0, "B")).planned.isEmpty())
    }
    @Test fun `a show chosen while its title was marked new is found without the mark`() {
        for (old in listOf("The Harbor Report \u1D3A\u1D49\u02B7", "The Harbor Report [New]", "The Harbor Report")) for (now in listOf("The Harbor Report", "The Harbor Report \u1D38\u1DA6\u1D5B\u1D49")) {
            val rule = SeriesRule("r", old, "k", "Channel", "http://x/1.ts", "p", "p", "g", 0, 0, 0, 8 * 3_600_000L)
            assertTrue("$old, $now", rule.isFor("k", now))
            val guide = listOf(Program(8 * 3_600_000L, 9 * 3_600_000L, now, null, true))
            assertEquals("$old, $now", 1, SeriesPlan.plan(listOf(rule), mapOf("r" to guide), emptyList(), emptyList(), emptySet(), 1000L).planned.size)
            assertEquals("The Harbor Report", SeriesRule.of(rule.toJson()).title)
        }
        val twice = plan(listOf(show(8.0, new = true), show(32.0, new = true)), listOf(rule("Harbor Lights \u1D3A\u1D49\u02B7", "old"), rule()))
        assertEquals("chosen twice, recorded once", listOf(8.0, 32.0), twice.hours()); assertTrue(twice.skipped.isEmpty())
        assertTrue("a long vowel mark is part of the name", SeriesPlan.norm("ニュース") != SeriesPlan.norm("ニュス"))
    }
    @Test fun `an episode after the end of a shorter guide stays set`() {
        val before = plan(listOf(show(8.0), show(32.0))).planned
        assertEquals(before.map { it.id }, plan(listOf(show(8.0), show(9.0, title = "Metro Tonight")), was = before).planned.map { it.id })
        assertEquals("the guide goes on past it, without it", listOf(8.0), plan(listOf(show(8.0), show(40.0, title = "Metro Tonight")), was = before).hours())
    }
    @Test fun `two shows at once, the first chosen wins and the other takes a later airing or is reported`() {
        val rules = listOf(rule(), rule("Metro Tonight", "m"))
        val guide = listOf(show(3.0, "A", true), show(3.5, "X", true, title = "Metro Tonight"), show(8.0, "X", true, title = "Metro Tonight"), show(27.0, "B", true), show(27.0, "Y", true, title = "Metro Tonight"))
        val r = plan(guide, rules)
        assertEquals(listOf(3.0, 8.0, 27.0), r.hours()); assertEquals(listOf("Y" to "Harbor Lights"), r.skipped.map { it.plan.subtitle to it.by })
        assertEquals("one ending as the next begins is no clash", 2, plan(listOf(show(3.0, "A", true), show(4.0, "B", true))).planned.size)
    }
    @Test fun `a changed time moves it, no guide keeps it, and half an episode isn't started`() {
        val before = plan(listOf(show(3.0, "A", true))).planned
        assertEquals(listOf(3.5), plan(listOf(show(3.5, "A", true)), was = before).hours())
        assertEquals(before, plan(emptyList(), was = before).planned)
        assertEquals("the same one, once it's on", before.map { it.id }, plan(listOf(show(3.0, "A", true)), was = before, at = now + 3 * h + h / 2).planned.map { it.id })
        assertTrue(plan(listOf(show(3.0, "A", true)), at = now + 3 * h + h / 2).planned.isEmpty())
        assertEquals("asked for while it's on", 1, plan(listOf(show(3.0, "A", true)), listOf(rule(added = now + 3 * h + h / 2)), at = now + 3 * h + h / 2).planned.size)
    }
    @Test fun `the guide's marks are read, those in a title too`() {
        fun p(s: Int, title: String, more: String = "") = "<programme channel='e' start='202612260${s}0000 +0000' stop='202612260${s}3000 +0000'><title>$title</title>$more</programme>"
        val xml = "<tv>" + p(0, "Harbor Lights", "<new/>") + p(1, "Harbor Lights", "<previously-shown start='20200101'/>") + p(2, "Harbor Lights ᴺᴱᵂ") + p(3, "[New] Harbor Lights") + p(4, "New Girl") + p(5, "NEW: Harbor Lights") + "</tv>"
        val server = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) { runCatching { server.accept().use { s -> val r = s.getInputStream().bufferedReader(); while (!r.readLine().isNullOrEmpty()) Unit
            val b = xml.toByteArray(); s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() } } } }
        val got = Xmltv.read("http://127.0.0.1:${server.localPort}/g.xml", setOf("e"), 0L, Long.MAX_VALUE)["e"]!!
        server.close()
        assertEquals(listOf("Harbor Lights", "Harbor Lights", "Harbor Lights", "Harbor Lights", "New Girl", "Harbor Lights"), got.map { it.title })
        assertEquals(listOf(true, false, true, true, false, true), got.map { it.isNew }); assertEquals(listOf(1), got.indices.filter { got[it].repeat })
    }
}
