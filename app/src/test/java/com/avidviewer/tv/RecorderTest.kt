package com.avidviewer.tv

import android.app.AlarmManager
import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.DiskPlace
import com.avidviewer.tv.data.DriveOut
import com.avidviewer.tv.data.Planned
import com.avidviewer.tv.data.Recorder
import com.avidviewer.tv.data.Recording
import com.avidviewer.tv.data.RecordingPlace
import com.avidviewer.tv.data.SharePlace
import com.avidviewer.tv.data.Smb
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/** Recording shows (Dec 25, 2026): with a made-up provider, a folder for a drive, and a clock the test sets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecorderTest {
    private inner class Line(val refused: IOException?) : DataSource {
        val sent = LinkedBlockingQueue<Any>()
        @Volatile var open = false
        private var now = ByteArray(0); private var at = 0
        override fun addTransferListener(l: TransferListener) {}
        override fun open(spec: DataSpec): Long { refused?.let { throw it }; open = true; return C.LENGTH_UNSET.toLong() }
        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun close() { open = false; sent.add(IOException("closed")) }
        override fun read(b: ByteArray, offset: Int, length: Int): Int {
            while (at == now.size) when (val x = sent.take()) { is ByteArray -> { now = x; at = 0 }; is IOException -> { sent.add(x); throw x }; else -> return -1 }
            val n = minOf(length, now.size - at); now.copyInto(b, offset, at, at + n); at += n
            return n
        }
    }
    private val lines = CopyOnWriteArrayList<Line>()
    @Volatile private var refuse: IOException? = null
    private val web = DataSource.Factory { Line(refuse).also { lines.add(it) } }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var dir: File
    @Volatile private var time = 1_798_000_000_000L
    private val time0 = time
    private val made = ArrayList<Recorder>()
    private fun recorder() = Recorder(app, web) { time }.also { made += it }

    @Before fun setUp() { dir = File.createTempFile("drive", "").also { it.delete(); it.mkdirs() }; RecordingPlace.forTests = DiskPlace(dir) }
    @After fun tearDown() { made.forEach { r -> r.active?.let { r.remove(it.plan.id) }; until("the end") { !r.busy } }; RecordingPlace.forTests = null; dir.deleteRecursively() }

    private fun until(what: String, f: () -> Boolean) { val t = System.nanoTime(); while (!f()) { if (System.nanoTime() - t > 15_000_000_000L) fail("waited for $what"); Thread.sleep(10) } }
    private fun DataSource.take(n: Int): ByteArray { val o = ByteArray(n); var i = 0; while (i < n) { val r = read(o, i, n - i); if (r < 0) return o.copyOf(i); i += r }; return o }
    private fun show(id: String = "a", start: Long = time - 60_000, minutes: Int = 30, title: String = "Harbor Lights", early: Int = 0, late: Int = 0) =
        Planned(id, "p:1", "News 1", URL, title, "The Last Ferry", start, start + minutes * 60_000, early * 60_000L, late * 60_000L, askedAt = time, playlistId = "p")
    /** The last of [data] is on the drive: what isn't written yet when a recording is stopped isn't in it. */
    private fun saved(data: ByteArray): Boolean = File(dir, RecordingPlace.FOLDER).walk().filter { it.name.endsWith(".ts") }.any { f ->
        val b = f.readBytes(); b.size >= 1_000 && b.copyOfRange(b.size - 1_000, b.size).contentEquals(data.copyOfRange(data.size - 1_000, data.size))
    }
    private fun file(r: Recording, i: Int = 0) = File(File(dir, RecordingPlace.FOLDER), r.parts[i].file)

    private fun rule(id: String = "s", title: String = "Harbor Lights") = com.avidviewer.tv.data.SeriesRule(id, title, "p:1", "News 1", URL, "p", "p", "epg1", 0L, 0L, time, time)

    @Test fun `every new episode is set, goes on after a restart, is recorded once, and gives way to a show set by hand`() {
        val h = 3_600_000L
        fun ep(at: Long, sub: String, title: String = "Harbor Lights") = com.avidviewer.tv.data.Program(time0 + at, time0 + at + h / 2, title, sub, true)
        val guide = mapOf("s" to listOf(ep(2 * h, "One"), ep(5 * h, "One"), ep(8 * h, "Two")))
        val r = recorder(); r.addSeries(rule()); r.planSeries(r.series, guide)
        assertEquals(listOf(2 * h, 8 * h), r.planned.map { it.airStart - time0 })
        val alarms = shadowOf(app.getSystemService(android.content.Context.ALARM_SERVICE) as AlarmManager)
        assertEquals("the alarm is for the first one", time0 + 2 * h, alarms.scheduledAlarms.maxOf { it.triggerAtTime })
        val ids = r.planned.map { it.id }
        r.planSeries(r.series, guide); assertEquals("looked through again: the same ones", ids, r.planned.map { it.id })
        val again = recorder(); assertEquals(listOf("s"), again.series.map { it.id }); assertEquals(ids, again.planned.map { it.id })

        assertTrue("by hand goes first", again.set(show("hand", start = time0 + 2 * h, title = "Metro Tonight")))
        again.planSeries(again.series, guide)
        assertEquals("episode One at its later airing", listOf("Metro Tonight" to 2 * h, "Harbor Lights" to 5 * h, "Harbor Lights" to 8 * h), again.planned.map { it.title to it.airStart - time0 })
        again.remove("hand"); again.planSeries(again.series, guide)
        assertEquals(listOf(2 * h, 8 * h), again.planned.map { it.airStart - time0 })

        time = time0 + 2 * h; again.fire(); until("a line") { lines.isNotEmpty() }
        val ts = TestTs(); lines.last().sent.add(ts.ms(60_000)); until("some of it") { (again.active?.ms ?: 0) > 30_000 }
        again.remove(again.active!!.plan.id); until("the end") { !again.busy }
        again.planSeries(again.series, guide)
        assertEquals("recorded: not again at five", listOf(8 * h), again.planned.map { it.airStart - time0 })
        again.remove(again.planned.single().id); again.planSeries(again.series, guide)
        assertTrue("turned down: stays off", again.planned.isEmpty())
        again.removeSeries("s"); assertTrue(recorder().series.isEmpty())
    }

    @Test fun `a show another TV is recording can't be deleted here, and can once it's done`() {
        val place = RecordingPlace.current(app); val r = recorder()
        val x = Recording("x", "Harbor Lights", null, "News 1", time, time, listOf(Recording.Part("Harbor Lights/a.ts", 5, 5)), Recording.RECORDING, by = "other", at = time)
        place.write("Harbor Lights/a.ts", ByteArray(5)); place.write(Recording.infoName("x"), x.toJson().toString().toByteArray())
        val seen = r.list().single(); assertTrue(r.byAnother(seen))
        try { r.delete(seen); fail("deleted") } catch (e: IOException) { assertEquals("another TV is recording it right now", e.message) }
        assertTrue(file(x).exists())
        // Listed as finished, and started again by the other TV meanwhile, or the other way round: what's on the drive counts.
        place.write(Recording.infoName("x"), x.copy(state = Recording.DONE).toJson().toString().toByteArray())
        r.delete(seen); assertFalse(file(x).exists()); assertTrue(r.list().isEmpty())
    }

    @Test fun `on a share each TV leaves its name for the others, and follows a new one, and a USB drive has none`() {
        val place = RecordingPlace.current(app); val r = recorder()
        val account = app.getSharedPreferences("account", 0); val saved = app.getSharedPreferences("recordings", 0)
        account.edit().putString("name", "Living room").commit(); saved.edit().putString("id", "me").commit()
        fun put(id: String, by: String) = place.write(Recording.infoName(id), Recording(id, "Harbor Lights", null, "News 1", time, time, emptyList(), Recording.FAILED, by = by, at = time).toJson().toString().toByteArray())
        put("x", "me"); put("y", "other"); put("z", "old"); place.write(Recording.tvName("other"), "Bedroom".toByteArray())
        saved.edit().putString("where", "usb").commit(); assertEquals(3, r.list().size)
        assertTrue(r.tvs.isEmpty()); assertFalse(File(dir, "${RecordingPlace.FOLDER}/${Recording.tvName("me")}").exists())
        saved.edit().putString("where", "share").commit(); assertEquals("the names aren't recordings", 3, r.list().size)
        assertEquals(mapOf("other" to "Bedroom", "me" to "Living room"), r.tvs)
        account.edit().putString("name", "Den").commit(); r.list()
        assertEquals("Den", r.tvs["me"]); assertEquals("Den", String(place.read(Recording.tvName("me"))))
        account.edit().clear().commit(); saved.edit().clear().commit()
    }

    @Test fun `the channel being watched is recorded over the same connection, and the player misses nothing`() {
        val r = recorder(); r.shared.live = URL
        val p = r.shared.factory(web).createDataSource(); p.open(DataSpec(Uri.parse(URL)))
        val data = TestTs().ms(60_000)
        lines[0].sent.add(data.copyOf(40_000))
        val a = p.take(30_000)
        assertTrue(r.set(show()))
        until("the start") { r.active?.url == URL }
        lines[0].sent.add(data.copyOfRange(40_000, data.size))
        assertArrayEquals(data, a + p.take(data.size - 30_000))
        until("all of it saved") { saved(data) }
        assertEquals("one connection", 1, lines.size)
        r.remove("a"); until("the end") { r.active == null && !r.busy }
        val rec = r.list().single()
        assertEquals("stopped by hand: whole", "Harbor Lights", rec.title)
        assertEquals(1, rec.parts.size)
        assertTrue(rec.parts[0].file, Regex("Harbor Lights/Harbor Lights - 20\\d\\d-\\d\\d-\\d\\d - The Last Ferry\\.ts").matches(rec.parts[0].file))
        val saved = file(rec).readBytes()
        assertArrayEquals("tables first", TestTs().pat() + TestTs().pmt(), saved.copyOf(376))
        assertArrayEquals("then the channel as it came, to its end", data.copyOfRange(data.size - (saved.size - 376), data.size), saved.copyOfRange(376, saved.size))
        assertEquals(saved.size.toLong(), rec.bytes)
        // The player goes on over the connection there is, until the channel is left.
        val more = TestTs().ms(2_000); lines[0].sent.add(more)
        assertArrayEquals(more, p.take(more.size))
        assertTrue(lines[0].open); p.close()
        until("the connection to close") { !lines[0].open }
        assertEquals(1, lines.size)
    }

    @Test fun `leaving the channel doesn't stop it, and coming back opens nothing new`() {
        val r = recorder(); r.shared.live = URL
        r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        val data = TestTs().ms(40_000); lines[0].sent.add(data)
        until("some of it") { (r.active?.ms ?: 0) > 30_000 }
        val p = r.shared.factory(web).createDataSource(); p.open(DataSpec(Uri.parse(URL)))
        assertArrayEquals("on a picture, its tables first", TestTs().pat() + TestTs().pmt(), p.take(376))
        p.close()
        lines[0].sent.add(TestTs(clock = 5_000_000L + 9_000 * 400).ms(20_000))
        until("the rest") { (r.active?.ms ?: 0) > 50_000 }
        assertEquals(1, lines.size); assertTrue(lines[0].open)
    }

    @Test fun `a lost connection makes a second file, and it's one recording`() {
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        lines[0].sent.add(TestTs().ms(30_000)); until("some of it") { (r.active?.ms ?: 0) > 25_000 }
        lines[0].sent.add(IOException("reset"))
        until("another connection") { lines.size == 2 && lines[1].open }
        lines[1].sent.add(TestTs(clock = 77L).ms(30_000)); until("the rest") { r.active?.bytes == 2L * TestTs().ms(30_000).size }
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single()
        assertEquals(2, rec.parts.size); assertTrue(rec.parts[1].file.endsWith(" - pt2.ts"))
        assertArrayEquals(TestTs().pat() + TestTs().pmt(), file(rec, 1).readBytes().copyOf(376))
        assertEquals(TestTs().ms(30_000).size + 0L, rec.parts[1].bytes)
    }

    @Test fun `a new connection that sends the last part again goes on in the same file, with nothing twice`() {
        val notes = CopyOnWriteArrayList<String>()
        val r = recorder(); r.onNote = { notes += it }; r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        val data = TestTs().ms(90_000); val s = data.size / 90
        // Lost in the middle of a packet.
        lines[0].sent.add(data.copyOf(30 * s + 77)); until("some of it") { (r.active?.ms ?: 0) > 25_000 }
        lines[0].sent.add(IOException("reset"))
        // This one is lost again before it says anything new.
        until("another connection") { lines.size == 2 && lines[1].open }
        lines[1].sent.add(data.copyOfRange(5 * s, 20 * s)); lines[1].sent.add(IOException("reset"))
        until("a third") { lines.size == 3 && lines[2].open }
        lines[2].sent.add(data.copyOfRange(10 * s / 188 * 188, 60 * s)); until("more of it") { (r.active?.ms ?: 0) > 55_000 }
        lines[2].sent.add(IOException("reset"))
        until("a fourth") { lines.size == 4 && lines[3].open }
        lines[3].sent.add(data.copyOfRange(40 * s / 188 * 188, data.size))
        until("the rest") { saved(data) }
        assertTrue("${r.active!!.ms}", r.active!!.ms <= 91_000)
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single()
        assertEquals(1, rec.parts.size)
        assertArrayEquals(data, file(rec).readBytes())
        assertTrue("$notes", notes.any { "1 file, went on without a repeat after 2 lost connections" in it })
    }

    @Test fun `a file as big as the drive takes goes on in the next one, with nothing missing`() {
        RecordingPlace.forTests = DiskPlace(dir, fileMax = (64L shl 20) + 100_000)
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        val data = TestTs().ms(60_000)
        // As a channel sends it, not all at once.
        for (i in 0 until data.size step 50_000) { lines[0].sent.add(data.copyOfRange(i, minOf(i + 50_000, data.size))); Thread.sleep(150) }
        until("two files") { saved(data) }
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single()
        assertTrue("${rec.parts.size}", rec.parts.size >= 2)
        val whole = rec.parts.indices.map { file(rec, it).readBytes().let { b -> b.copyOfRange(376, b.size) } }.reduce { x, y -> x + y }
        assertArrayEquals(data.copyOfRange(data.size - whole.size, data.size), whole)
    }

    @Test fun `a show that's set starts at its time by an alarm, and ends after its extra minutes`() {
        val r = recorder(); val start = time + 3_600_000
        assertTrue(r.set(show(start = start, early = 1, late = 5)))
        assertFalse(r.busy); assertEquals(0, lines.size)
        val alarm = shadowOf(app.getSystemService(AlarmManager::class.java)).nextScheduledAlarm!!
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type); assertEquals(start - 60_000, alarm.triggerAtTime)
        // The app was closed since; the alarm starts it.
        val again = recorder(); assertEquals("a", again.planned.single().id); assertEquals(URL, again.planned.single().url)
        time = start - 60_000; again.fire()
        until("a connection") { lines.size == 1 && lines[0].open }
        lines[0].sent.add(TestTs().ms(100_000)); until("some of it") { (again.active?.ms ?: 0) > 90_000 }
        assertEquals(start + 35 * 60_000, again.active!!.until)
        time = start + 35 * 60_000 + 1
        until("the end") { !again.busy }
        assertTrue(again.planned.isEmpty()); until("the connection to close") { !lines[0].open }
        val rec = again.list().single()
        assertEquals("only 100 s came of 30 min", Recording.CUT, rec.state)
        assertFalse("nothing named in the notes", ArrayList<String>().also { l -> again.onNote = { l += it } }.any { "Harbor" in it || "News" in it || "http" in it })
    }

    @Test fun `one show at a time, and back to back ones follow on`() {
        val r = recorder(); val at = time + 3_600_000
        assertTrue(r.set(show("a", at, 30, late = 5)))
        assertFalse(r.set(show("b", at + 10 * 60_000, 30))); assertEquals("a", r.clash(show("b", at + 10 * 60_000))!!.id)
        assertTrue(r.set(show("c", at + 30 * 60_000, 30, title = "Next Up", early = 1)))
        time = at; r.fire(); until("the first") { r.active?.plan?.id == "a" }
        assertEquals("its extra minutes give way to the next show", at + 30 * 60_000, r.active!!.until)
        time = at + 30 * 60_000 + 1
        until("the second") { r.active?.plan?.id == "c" }
    }

    @Test fun `a show missed while the TV was off is said to be missed`() {
        val r = recorder(); r.set(show(start = time + 60_000)); time += 5 * 3_600_000
        val again = recorder(); again.fire()
        assertTrue(again.planned.isEmpty()); assertEquals("a", again.missed.single().id); assertFalse(again.busy)
    }

    @Test fun `a drive that goes away for a while leaves a gap, not a lost recording`() {
        val ok = DiskPlace(dir); val gone = java.util.concurrent.atomic.AtomicBoolean()
        RecordingPlace.forTests = object : RecordingPlace by ok {
            override fun freeBytes(): Long { if (gone.get()) throw IOException("ENOENT"); return ok.freeBytes() }
            override fun create(name: String): DriveOut { if (gone.get()) throw IOException("ENOENT"); val o = ok.create(name); return object : DriveOut by o { override fun write(b: ByteArray, n: Int) { if (gone.get()) throw IOException("ENOENT"); o.write(b, n) } } }
        }
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        lines[0].sent.add(TestTs().ms(30_000)); until("some of it") { (r.active?.ms ?: 0) > 25_000 }
        gone.set(true); lines[0].sent.add(TestTs(5_000_000L + 9_000 * 300).ms(20_000))
        until("the trouble") { r.active?.trouble != null }
        gone.set(false)
        // (Tried again after 5 s.)
        until("saving again") { lines[0].sent.add(TestTs(5_000_000L + 9_000 * 500).ms(4_000)); Thread.sleep(300); r.active?.trouble == null }
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single()
        assertEquals(2, rec.parts.size); assertTrue(rec.parts[0].ms > 25_000)
        assertEquals("one connection", 1, lines.size)
    }

    @Test fun `after a restart of the TV the same recording goes on`() {
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        lines[0].sent.add(TestTs().ms(30_000)); until("some of it") { (r.active?.ms ?: 0) > 25_000 }
        until("its description") { File(dir, "${RecordingPlace.FOLDER}/${Recording.infoName("a")}").exists() }
        // What a power cut leaves: the show still set, and a description that says it's being recorded.
        val keptPlan = app.getSharedPreferences("recordings", 0).getString("planned", null)
        val info = File(dir, "${RecordingPlace.FOLDER}/${Recording.infoName("a")}")
        val part = r.active!!.let { Recording.of(org.json.JSONObject(info.readText())) }.let { it.copy(parts = listOf(it.parts[0].copy(bytes = 20_000, ms = 10_000))) }
        r.remove("a"); until("the end") { !r.busy }
        info.writeText(part.copy(state = Recording.RECORDING).toJson().toString())
        app.getSharedPreferences("recordings", 0).edit().putString("planned", keptPlan).commit()
        val again = recorder()
        assertEquals("until it goes on", Recording.CUT, again.list().single().state)
        again.fire(); until("another connection") { lines.size == 2 && lines[1].open }
        lines[1].sent.add(TestTs().ms(20_000)); until("more of it") { (again.active?.ms ?: 0) > 25_000 }
        assertEquals(Recording.RECORDING, again.list().single().state)
        again.remove("a"); until("the end") { !again.busy }
        assertEquals(2, again.list().single().parts.size)
    }

    @Test fun `two TVs that start the same show at the same moment each get a file of their own`() {
        val ok = DiskPlace(dir); var other: String? = null
        RecordingPlace.forTests = object : RecordingPlace by ok {
            // The other TV makes the file after this one looked and before it made its own.
            override fun claim(name: String): Boolean { if (other == null) { other = name; ok.write(name, "the other TV's".toByteArray()) }; return ok.claim(name) }
        }
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        lines[0].sent.add(TestTs().ms(30_000)); until("some of it") { (r.active?.ms ?: 0) > 25_000 }
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single()
        assertEquals(other!!.removeSuffix(".ts") + " (2).ts", rec.parts.single().file); assertTrue(file(rec).length() > 100_000)
        assertEquals("the other TV's", String(ok.read(other!!)))
        // Nothing arrives: the empty file goes, and the other TV's stays.
        r.set(show("b")); until("a connection") { lines.size == 2 && lines[1].open }
        until("its file") { ok.files("Harbor Lights").size == 3 }
        r.remove("b"); until("the end") { !r.busy }
        assertEquals(2, ok.files("Harbor Lights").size)
    }

    @Test fun `the provider allowing no more streams is told apart, and it goes on once one is free`() {
        refuse = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(458, null, null, emptyMap(), DataSpec(Uri.parse(URL)), ByteArray(0))
        val r = recorder(); r.set(show())
        until("the reason") { r.active?.inUse == true }
        refuse = null
        until("a connection") { lines.lastOrNull()?.open == true }
        lines.last().sent.add(TestTs().ms(20_000)); until("saving") { r.active?.trouble == null && r.active!!.ms > 15_000 }
        assertFalse(r.active!!.inUse)
    }

    @Test fun `a refused channel tells the player's listeners of no data that began or ended`() {
        refuse = IOException("no")
        val r = recorder(); r.shared.live = URL; val told = ArrayList<String>()
        val p = r.shared.factory(web, object : TransferListener {
            override fun onTransferInitializing(s: DataSource, d: DataSpec, n: Boolean) {}
            override fun onTransferStart(s: DataSource, d: DataSpec, n: Boolean) { told += "start" }
            override fun onBytesTransferred(s: DataSource, d: DataSpec, n: Boolean, b: Int) {}
            override fun onTransferEnd(s: DataSource, d: DataSpec, n: Boolean) { told += "end" }
        }).createDataSource()
        assertTrue(runCatching { p.open(DataSpec(Uri.parse(URL))) }.isFailure); p.close()
        assertTrue("$told", told.isEmpty())
        refuse = null; p.open(DataSpec(Uri.parse(URL))); p.close()
        assertEquals(listOf("start", "end"), told)
    }

    @Test fun `nothing arrived, a full drive, and deleting`() {
        refuse = IOException("no")
        val r = recorder(); r.set(show("x")); until("the reason") { r.active?.trouble != null }
        r.remove("x"); until("the end") { !r.busy }
        assertEquals(Recording.FAILED, r.list().single().state)
        r.delete(r.list().single()); assertTrue(r.list().isEmpty())
        refuse = null
        val ok = DiskPlace(dir); RecordingPlace.forTests = object : RecordingPlace by ok { override fun freeBytes() = 100L shl 20 }
        r.set(show("y")); until("a connection") { lines.last().open }; lines.last().sent.add(TestTs().ms(20_000))
        until("the end by itself") { !r.busy }
        assertTrue(r.list().single().let { it.state == Recording.FAILED && it.why!!.endsWith("is full") })
        RecordingPlace.forTests = ok
        time += 3_600_000; r.set(show("z")); until("a connection") { lines.last().open }; lines.last().sent.add(TestTs().ms(20_000))
        until("some of it") { (r.active?.ms ?: 0) > 15_000 }; r.remove("z"); until("the end") { !r.busy }
        val z = r.list().first { it.id == "z" }; assertTrue(file(z).exists())
        r.delete(z); assertFalse(file(z).exists()); assertNull(r.list().firstOrNull { it.id == "z" })
        assertFalse("its folder goes when it's empty", file(z).parentFile!!.exists())
    }

    @Test fun `on a network share`() {
        val address = System.getenv("SMB_TEST_ADDRESS"); org.junit.Assume.assumeTrue("no test Samba server", !address.isNullOrBlank())
        fun place() = SharePlace(Smb.target("$address/rec-${dir.name}", "test", "test"))
        val p = place(); RecordingPlace.forTests = p
        val r = recorder(); r.set(show()); until("a connection") { lines.size == 1 && lines[0].open }
        val data = TestTs().ms(60_000); lines[0].sent.add(data); until("all of it") { r.active?.bytes == data.size.toLong() }
        r.remove("a"); until("the end") { !r.busy }
        val rec = r.list().single(); val part = rec.parts.single()
        val all = p.read(part.file); assertEquals(part.bytes, all.size.toLong())
        assertArrayEquals(data.copyOfRange(data.size - (all.size - 376), data.size), all.copyOfRange(376, all.size))
        // From the middle, as the player reads it.
        assertArrayEquals(all.copyOfRange(700_000, all.size), p.open(part.file, 700_000).use { it.readBytes() })
        assertTrue(p.freeBytes() > 0)
        // Of two TVs that want the same file, one gets it, and what's in it stays.
        val q = place(); val got = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        listOf(p, q).map { x -> kotlin.concurrent.thread { got += x.claim("Metro Tonight/a.ts") } }.forEach { it.join() }
        assertEquals(setOf(true, false), got.toSet()); assertFalse(q.claim(part.file)); assertEquals(all.size, p.read(part.file).size)
        p.delete("Metro Tonight/a.ts"); p.deleteFolder("Metro Tonight"); q.release()
        r.delete(rec); assertTrue(r.list().isEmpty()); assertTrue(p.files("Harbor Lights").isEmpty())
        p.release()
    }

    private companion object { const val URL = "http://provider.example/live/1.ts" }
}
