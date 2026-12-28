package com.avidviewer.tv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.avidviewer.tv.data.DriveOut
import com.avidviewer.tv.data.DrivePlace
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.LiveCopy
import com.avidviewer.tv.data.TsIndex
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Pause and rewind live TV (Dec 24, 2026): the copy of the channel, with a made-up provider and a folder for a drive. */
@RunWith(RobolectricTestRunner::class)
class LiveCopyTest {
    /** One connection to the provider: gives what the test sends, then waits, fails or ends when told. */
    private inner class Line : DataSource {
        val sent = LinkedBlockingQueue<Any>()
        @Volatile var open = false
        private var now = ByteArray(0); private var at = 0
        override fun addTransferListener(l: TransferListener) {}
        override fun open(spec: DataSpec): Long { refuse?.takeIf { refuseAtOpen }?.let { throw it }; open = true; return C.LENGTH_UNSET.toLong() }
        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun close() { open = false; sent.add(IOException("closed")) }
        override fun read(b: ByteArray, offset: Int, length: Int): Int {
            while (at == now.size) when (val x = sent.take()) { is ByteArray -> { now = x; at = 0 }; is IOException -> { sent.add(x); throw x }; else -> return -1 }
            val n = minOf(length, now.size - at); now.copyInto(b, offset, at, at + n); at += n
            return n
        }
    }
    private val lines = java.util.concurrent.CopyOnWriteArrayList<Line>()
    @Volatile private var refuse: IOException? = null
    @Volatile private var refuseAtOpen = true
    private val web = DataSource.Factory { Line().also { l -> refuse?.let { l.sent.add(it) } ; lines.add(l) } }

    private lateinit var dir: File
    private val copies = ArrayList<LiveCopy>()
    @Before fun setUp() { dir = File.createTempFile("drive", "").also { it.delete(); it.mkdirs() } }
    @After fun tearDown() { copies.forEach { it.stop() }; dir.deleteRecursively() }

    private fun copy(place: DrivePlace? = FolderPlace(dir, "drive ${dir.name}", LiveCopy.FOLDER), held: Int = 512 * 1024, piece: Int = 64 * 1024, keepMs: Long = 7_200_000, slowMs: Long = 10_000, waitMs: Long = 45_000) =
        LiveCopy(web, { place }, heldMax = held, pieceBytes = piece, keepMs = keepMs, leaveFree = 0, retryMs = longArrayOf(50), slowMs = slowMs, waitMs = waitMs, recentBytes = 64 * 1024).also { copies.add(it) }

    private fun until(what: String, f: () -> Boolean) { val t = System.nanoTime(); while (!f()) { if (System.nanoTime() - t > 10_000_000_000L) fail("waited for $what"); Thread.sleep(10) } }
    private fun DataSource.take(n: Int): ByteArray { val o = ByteArray(n); var i = 0; while (i < n) { val r = read(o, i, n - i); if (r < 0) return o.copyOf(i); i += r }; return o }
    private fun DataSource.go(uri: Any) = apply { open(DataSpec(uri as? Uri ?: Uri.parse(uri as String))) }
    private fun files() = File(dir, LiveCopy.FOLDER).listFiles().orEmpty().toList()

    @Test fun `the index knows the time and the pictures, over the clock's wrap and any cut of the data`() {
        val data = TestTs(clock = (1L shl 33) - 90_000 * 5).ms(20_000)
        val ix = TsIndex()
        var i = 0; var n = 1
        while (i < data.size) { val k = minOf(n, data.size - i); ix.feed(data, i, k); i += k; n = n % 977 + 13 }
        assertTrue(ix.usable)
        assertEquals(19_900L, ix.endMs)
        val o = ix.offsetFor(7_300)!!
        assertEquals("at the picture before it", 6_000L, ix.timeAt(o))
        assertEquals(0x47.toByte(), data[o.toInt()]); assertTrue(data[o.toInt() + 5].toInt() and 0x40 != 0)
        val t = ix.tables()
        assertEquals(376, t.size); assertArrayEquals(TestTs().pat(), t.copyOf(188)); assertArrayEquals(TestTs().pmt(), t.copyOfRange(188, 376))
    }

    @Test fun `something that isn't MPEG-TS is given up on`() {
        val ix = TsIndex(); val junk = ByteArray(64 * 1024) { (it * 7 % 71).toByte() }
        repeat(60) { ix.feed(junk, 0, junk.size) }
        assertTrue(ix.hopeless); assertFalse(ix.usable)
    }

    @Test fun `live is passed on as it is, over one connection, and saved`() {
        val c = copy(); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val data = TestTs().ms(60_000)
        lines[0].sent.add(data)
        assertArrayEquals(data, p.take(data.size))
        until("the copy") { c.state()!!.let { it.ready && it.bytes == data.size.toLong() } }
        assertEquals(1, lines.size)
        assertEquals(59_900L, c.state()!!.endMs)
        c.stop()
        until("the files to go") { files().isEmpty() }
        until("the connection to close") { !lines[0].open }
    }

    @Test fun `paused, the download goes on, and what was missed plays from the drive`() {
        val c = copy(); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val data = TestTs().ms(120_000) // far more than memory holds
        lines[0].sent.add(data)
        val a = p.take(10_000)
        c.behind = true
        until("the copy") { c.state()!!.bytes == data.size.toLong() }
        assertArrayEquals(data, a + p.take(data.size - 10_000))
        assertEquals(1, lines.size)
    }

    /** Dec 24, 2026: the same on a real Samba server (the build starts one), its connection lost on the way. */
    @Test fun `paused, what was missed plays from a network share, across a lost connection`() {
        val address = System.getenv("SMB_TEST_ADDRESS"); org.junit.Assume.assumeTrue("no test Samba server", !address.isNullOrBlank())
        val own = "copy-${System.nanoTime()}"
        val share = com.avidviewer.tv.data.SmbPlace(com.avidviewer.tv.data.Smb.target(address!!, "test", "test"), own)
        val c = copy(share); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val data = TestTs().ms(120_000)
        lines[0].sent.add(data.copyOf(data.size / 2))
        val a = p.take(10_000)
        c.behind = true
        until("half the copy") { c.state()!!.bytes == (data.size / 2).toLong() }
        share.release()
        lines[0].sent.add(data.copyOfRange(data.size / 2, data.size))
        until("the copy") { c.state()!!.bytes == data.size.toLong() }
        val b = p.take(data.size / 3)
        share.release()
        assertArrayEquals(data, a + b + p.take(data.size - 10_000 - b.size))
        assertNull(c.state()!!.problem)
        // As the player does: a file still open on the share only goes once it's closed.
        p.close(); c.stop()
        until("the files to go") { share.doing { s, _ -> s.list(own).none { it.fileName.endsWith(".ts") } } }
        share.cleanUp(); share.release()
    }

    @Test fun `rewinding opens an earlier picture, tables first, and leaves the connection alone`() {
        val c = copy(); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val data = TestTs().ms(60_000); lines[0].sent.add(data); p.take(data.size)
        until("the copy") { c.state()!!.bytes == data.size.toLong() }
        c.behind = true
        val uri = c.placeUri(21_000)!!
        p.close()
        val q = c.factory().createDataSource().go(uri)
        assertEquals(20_000L, c.baseMs)
        assertArrayEquals(TestTs().pat() + TestTs().pmt(), q.take(376))
        val from = data.size / 600 * 200 // about 20 s in; found exactly below
        val rest = q.take(5_000)
        val at = (from - 5_000..from + 5_000).first { i -> rest.indices.all { data[i + it] == rest[it] } }
        assertEquals(0x47.toByte(), data[at])
        // It catches up with live and goes on with what arrives.
        assertArrayEquals(data.copyOfRange(at + 5_000, data.size), q.take(data.size - at - 5_000))
        val more = ByteArray(188) { 0x47 }; lines[0].sent.add(more)
        assertArrayEquals(more, q.take(188))
        assertEquals(1, lines.size); assertTrue(lines[0].open)
    }

    @Test fun `live, a lost connection is the player's to deal with, as before`() {
        val c = copy(); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val ts = TestTs(); val one = ts.ms(10_000); lines[0].sent.add(one); p.take(one.size)
        val lost = IOException("dropped"); lines[0].sent.add(lost)
        try { p.take(1); fail("no error") } catch (e: IOException) { assertEquals(lost, e) }
        p.close(); Thread.sleep(200)
        assertEquals("not made again by itself", 1, lines.size)
        p.go(URL)
        assertEquals(2, lines.size)
        val two = ts.ms(10_000); lines[1].sent.add(two)
        assertArrayEquals(two, p.take(two.size))
        // The ten seconds from before are still kept.
        until("the copy") { c.state()!!.endMs > 19_000 }
        assertEquals(0L, c.state()!!.startMs)
    }

    @Test fun `paused, a lost connection is made again, and playback stops at the break and goes on after it`() {
        val c = copy(); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val ts = TestTs(); val one = ts.ms(10_000); lines[0].sent.add(one); p.take(1_000)
        c.behind = true
        lines[0].sent.add(IOException("dropped"))
        until("a new connection") { lines.size == 2 && lines[1].open }
        val two = TestTs(clock = 77).ms(10_000); lines[1].sent.add(two)
        until("the copy") { c.state()!!.bytes == (one.size + two.size).toLong() }
        assertEquals("up to the break", one.size - 1_000, p.take(one.size + 5_000).size)
        val (uri, ms) = c.afterBreak()!!
        assertTrue("$ms", ms in 9_700L..9_900L)
        p.close(); p.go(uri); p.take(376)
        assertArrayEquals(two, p.take(two.size))
        assertNull(c.afterBreak())
    }

    @Test fun `a provider that refuses is an error when live and tried again while paused`() {
        for (atOpen in listOf(true, false)) {
        lines.clear(); refuse = null; refuseAtOpen = atOpen
        val c = copy(waitMs = 300); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val one = TestTs().ms(5_000); lines[0].sent.add(one); p.take(one.size)
        c.behind = true; refuse = IOException("refused"); lines[0].sent.add(IOException("dropped"))
        try { p.take(1); fail("no error") } catch (_: IOException) {}
        until("some tries") { lines.size > 2 }
        assertEquals("one at a time", 0, lines.dropLast(1).count { it.open })
        c.stop(); Thread.sleep(200)
        }
    }

    @Test fun `the oldest minutes go when there's more than is kept`() {
        val c = copy(keepMs = 30_000); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val data = TestTs().ms(100_000); lines[0].sent.add(data); p.take(data.size)
        until("the copy") { c.state()!!.endMs == 99_900L && c.state()!!.startMs > 50_000 }
        val kept = c.state()!!.let { it.endMs - it.startMs }
        assertTrue("$kept ms", kept in 25_000..50_000)
        until("old files to go") { files().sumOf { it.length() } < data.size / 2 }
        // The oldest there is: a while after the part that goes next, so there's time to play it.
        val oldest = c.state()!!.startMs
        val q = c.factory().createDataSource().go(c.placeUri(0)!!); q.take(376)
        assertTrue("${c.baseMs} ms, the oldest is $oldest ms", c.baseMs >= oldest + 4_000)
        assertTrue(q.take(50_000).size == 50_000)
    }

    @Test fun `going back stops a minute short of the oldest part once that part goes`() {
        fun kept(from: Long, to: Long, dropping: Boolean) = LiveCopy.State(true, from, to, 1, null, false, true, dropping)
        assertEquals("all of it is there", 0L, kept(0, 7_000_000, dropping = false).reachMs)
        assertEquals(1_060_000L, kept(1_000_000, 8_200_000, dropping = true).reachMs)
        assertEquals("little is kept: a quarter of it", 110_000L, kept(100_000, 140_000, dropping = true).reachMs)
    }

    /** A drive that works until it's unplugged. */
    private class Unpluggable(private val on: DrivePlace, private val slow: Boolean = false) : DrivePlace by on {
        @Volatile var gone = false
        override fun create(name: String): DriveOut { check(); val o = on.create(name); return object : DriveOut by o { override fun write(b: ByteArray, n: Int) { check(); if (slow) Thread.sleep(60_000); o.write(b, n) } } }
        override fun open(name: String): java.io.InputStream { check(); return on.open(name) }
        private fun check() { if (gone) throw IOException("EIO") }
    }

    @Test fun `unplugging the drive ends the copy and not the picture`() {
        val drive = Unpluggable(FolderPlace(dir, "unplugged ${dir.name}", LiveCopy.FOLDER))
        val c = copy(drive); c.starting(URL)
        val p = c.factory().createDataSource().go(URL)
        val ts = TestTs(); val one = ts.ms(20_000); lines[0].sent.add(one); p.take(one.size)
        until("the copy") { c.state()!!.ready }
        drive.gone = true
        val two = ts.ms(60_000); lines[0].sent.add(two)
        assertArrayEquals(two, p.take(two.size))
        until("the problem") { c.state()!!.problem != null }
        assertFalse(c.state()!!.ready)
        assertTrue(c.state()!!.problem!!, "unplugged" in c.state()!!.problem!!)
    }

    @Test fun `a drive that's far too slow, or none at all, leaves live as it was`() {
        for (place in listOf(Unpluggable(FolderPlace(dir, "slow ${dir.name}", LiveCopy.FOLDER), slow = true), null)) {
            lines.clear()
            val c = copy(place, slowMs = 300); c.starting(URL)
            val p = c.factory().createDataSource().go(URL)
            val data = TestTs().ms(100_000); lines[0].sent.add(data)
            assertArrayEquals(data, p.take(data.size))
            assertFalse(c.state()!!.ready); assertNotNull(c.state()!!.problem)
            assertEquals(1, lines.size)
        }
    }

    @Test fun `another channel ends the first one's connection, and other addresses aren't copied`() {
        val c = copy(); c.starting(URL)
        c.factory().createDataSource().go(URL)
        lines[0].sent.add(TestTs().ms(1_000))
        c.starting("http://tv.example/2.ts")
        until("the first to close") { !lines[0].open }
        assertNull(c.state())
        // The player tries the old channel once more before it lets go of it: no second stream for that.
        try { c.factory().createDataSource().go(URL); fail("opened") } catch (_: IOException) {}
        assertEquals(1, lines.size)
        val film = c.factory().createDataSource().go("http://tv.example/film.mkv")
        lines[1].sent.add(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), film.take(3))
        assertNull(c.state())
    }

    /** Dec 25, 2026: the player's last try of a rewound channel opened the next one, so the provider saw two connections. */
    @Test fun `after a rewind, the old channel's place doesn't open the next channel`() {
        val c = copy(); c.starting(URL)
        c.factory().createDataSource().go(URL)
        lines[0].sent.add(TestTs().ms(60_000))
        until("the copy") { c.state()!!.ready && c.state()!!.endMs > 59_000 }
        c.behind = true
        val old = c.placeUri(10_000)!!
        c.starting("http://example.invalid/next.ts")
        try { c.factory().createDataSource().go(old); fail("opened") } catch (e: IOException) { assertEquals("the channel was changed", e.message) }
        assertEquals("nothing asked of the provider", 1, lines.size)
        c.factory().createDataSource().go("http://example.invalid/next.ts")
        assertEquals(2, lines.size)
        // The app off screen and back on the same channel: the place opens it again, live.
        lines[1].sent.add(TestTs().ms(60_000))
        until("the next copy") { c.state()!!.ready && c.state()!!.endMs > 59_000 }
        val same = c.placeUri(10_000)!!
        c.end()
        c.factory().createDataSource().go(same)
        assertEquals(3, lines.size)
    }

    @Test fun `a channel that was copied can be played again, copied or not`() {
        val c = copy(); c.starting(URL); c.factory().createDataSource().go(URL)
        c.stop(); c.stop(URL) // switched off, and the same channel chosen again
        c.factory().createDataSource().go(URL); assertEquals(2, lines.size); assertNull(c.state())
        c.starting(URL); c.factory().createDataSource().go(URL); assertEquals(3, lines.size); assertNotNull(c.state())
    }

    private companion object { const val URL = "http://tv.example/1.ts" }
}

/** A made-up MPEG-TS stream: every 100 ms a clock and some data, a full picture every 2 s, the tables every second. */
internal class TestTs(var clock: Long = 5_000_000L) {
    private var step = 0
    fun ms(ms: Int): ByteArray {
        val o = ByteArrayOutputStream()
        repeat(ms / 100) {
            if (step % 10 == 0) { o.write(pat()); o.write(pmt()) }
            o.write(video(step % 20 == 0))
            repeat(7) { k -> o.write(filler(step * 7 + k)) }
            clock = (clock + 9_000) and ((1L shl 33) - 1); step++
        }
        return o.toByteArray()
    }
    private fun packet(pid: Int, starts: Boolean, control: Int, body: ByteArray) = ByteArray(188) { 0xff.toByte() }.also { p ->
        p[0] = 0x47; p[1] = ((if (starts) 0x40 else 0) or (pid shr 8)).toByte(); p[2] = pid.toByte(); p[3] = (control shl 4).toByte()
        body.copyInto(p, 4)
    }
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    fun pat() = packet(0, true, 1, b(0, 0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xe1, 0x00, 1, 2, 3, 4))
    fun pmt() = packet(0x100, true, 1, b(0, 2, 0xb0, 18, 0, 1, 0xc1, 0, 0, 0xe1, 0x01, 0xf0, 0, 0x1b, 0xe1, 0x01, 0xf0, 0, 1, 2, 3, 4))
    private fun video(key: Boolean) = packet(0x101, true, 3, b(7, if (key) 0x50 else 0x10, (clock shr 25).toInt(), (clock shr 17).toInt(), (clock shr 9).toInt(), (clock shr 1).toInt(),
        ((clock and 1) shl 7).toInt() or 0x7e, 0, 0, 0, 1, 0xe0))
    private fun filler(n: Int) = packet(0x101, false, 1, ByteArray(184) { (n * 31 + it).toByte() })
}
