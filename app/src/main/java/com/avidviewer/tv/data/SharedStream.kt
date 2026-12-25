package com.avidviewer.tv.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * One connection to a live channel for both watching and recording it (Dec 25, 2026, owner: record a show). Many
 * providers count streams, so a channel being recorded is never opened a second time to watch it, or the other way round.
 *
 * While nothing is recorded, the player reads the provider's stream itself, as it always has. When a recording of the
 * channel being watched starts, the open connection moves to a [Pump], which reads it from then on; the player goes on
 * from the pump's memory at the very next byte. Leaving the channel or the app closes only the player's end.
 */
class SharedStream(
    private val web: DataSource.Factory,
    /** How far behind the newest data the drive (or a player that stopped reading) may fall. */
    private val behindMax: Long = 24L shl 20,
    /** Always kept, so a channel being recorded opens at once, on a picture. */
    private val recent: Long = 6L shl 20,
    private val retryMs: LongArray = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000),
    private val attachMs: Long = 20_000,
) {
    /** The address of the live channel the player has, or had last. */
    @Volatile var live: String? = null
    private val lock = Any()
    /** The player's own connection to [live]. */
    private var direct: Source? = null
    private val pumps = HashMap<String, Pump>()

    /** How the player reads: [live] through here, anything else from [other]. [watcher] is told about data for the player. */
    fun factory(other: DataSource.Factory, watcher: TransferListener? = null): DataSource.Factory = DataSource.Factory { Source(other, watcher) }

    /** Starts (or goes on) reading [url] for a recording. Waits for a read in progress, so not on the main thread. */
    fun record(url: String): Pump {
        val p: Pump
        val from: Source?
        synchronized(lock) {
            pumps[url]?.let { if (it.keepRecording()) return it }
            p = Pump(url); pumps[url] = p
            from = direct?.takeIf { it.url == url }
        }
        from?.handOver(p)
        thread("record-read") { p.run() }
        return p
    }

    private inner class Source(private val other: DataSource.Factory, private val watcher: TransferListener?) : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var passed: DataSource? = null
        private var spec: DataSpec? = null
        @Volatile var url: String? = null
        private val io = Any()
        /** One of these while the channel is open: the provider's stream, or a place at a recording's. */
        private var source: DataSource? = null
        private var reader: Pump.Reader? = null
        private var headers: Map<String, List<String>> = emptyMap()
        @Volatile private var handing = false
        /** The listeners were told that data began: only then are they told that it ended. */
        private var began = false

        override fun addTransferListener(l: TransferListener) { listeners += l; passed?.addTransferListener(l) }
        private inline fun tell(f: (TransferListener) -> Unit) { watcher?.let(f); listeners.forEach(f) }

        override fun open(s: DataSpec): Long {
            val asked = s.uri.toString()
            if (asked != live || s.position != 0L) {
                val d = other.createDataSource(); listeners.forEach(d::addTransferListener); passed = d
                return d.open(s)
            }
            spec = s
            tell { it.onTransferInitializing(this, s, true) }
            var length = C.LENGTH_UNSET.toLong()
            val pump = synchronized(lock) { pumps[asked]?.takeIf { !it.over }.also { if (it == null) { url = asked; direct = this } } }
            if (pump != null) stoppable { pump.attach() }.let { reader = it; headers = pump.headers }
            else synchronized(io) {
                val d = web.createDataSource()
                try { length = d.open(s) } catch (e: Exception) { runCatching { d.close() }; forget(); throw e }
                source = d; headers = d.responseHeaders
            }
            began = true
            tell { it.onTransferStart(this, s, true) }
            return length
        }

        override fun read(b: ByteArray, offset: Int, length: Int): Int {
            passed?.let { return it.read(b, offset, length) }
            if (length == 0) return 0
            return stoppable {
                while (handing) Thread.sleep(2)
                val got = reader?.read(b, offset, length) ?: synchronized(io) { source?.read(b, offset, length) } ?: reader?.read(b, offset, length) ?: throw IOException("not open")
                if (got > 0) tell { it.onBytesTransferred(this, spec!!, true, got) }
                got
            }
        }

        /** The connection goes to [p]; this one reads on from it. Nothing happens when it isn't open. */
        fun handOver(p: Pump) {
            handing = true
            try { synchronized(io) { val s = source ?: return; source = null; reader = p.adopt(s) } } finally { handing = false }
        }

        private fun forget() { synchronized(lock) { if (direct === this) direct = null }; url = null }
        override fun getUri(): Uri? = passed?.uri ?: spec?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = passed?.responseHeaders ?: headers
        override fun close() {
            passed?.let { passed = null; it.close(); return }
            forget()
            val was = spec ?: return
            spec = null
            try { synchronized(io) { reader?.close(); reader = null; source?.let { source = null; it.close() } } } finally { if (began) { began = false; tell { it.onTransferEnd(this, was, true) } } }
        }
    }

    private class Block(val offset: Long) { val bytes = ByteArray(BLOCK); var len = 0; val end get() = offset + len }
    /** One connection: where its data begins, and where it ended ([to], -1 while it's open). */
    internal class Line(val from: Long) {
        var to = -1L; var error: IOException? = null
        /** When it ended, and its last bytes, to find them again in the next connection. */
        var endedAt = 0L; var tail: ByteArray? = null
        /** The connection the recording was at when this one began, and where in this one it goes on ([join], -1: not found). */
        var after: Line? = null; var join = -1L
        var search: Joiner? = null
        val began = System.nanoTime()
    }

    /** Finds [what] in data that comes in pieces (Knuth, Morris and Pratt's search, so no byte is looked at twice). */
    internal class Joiner(private val what: ByteArray) {
        private val back = IntArray(what.size)
        private var k = 0
        init { var j = 0; for (i in 1 until what.size) { while (j > 0 && what[i] != what[j]) j = back[j - 1]; if (what[i] == what[j]) j++; back[i] = j } }
        /** Where in this piece the first byte after it is, -1 when it hasn't come yet. */
        fun feed(b: ByteArray, len: Int): Int {
            for (i in 0 until len) {
                while (k > 0 && b[i] != what[k]) k = back[k - 1]
                if (b[i] == what[k]) k++
                if (k == what.size) return i + 1
            }
            return -1
        }
    }

    /** Reads one channel from the provider for as long as it's recorded, and connects again when it's lost. */
    inner class Pump internal constructor(val url: String) {
        private val l = Object()
        // All below under [l].
        private val index = TsIndex()
        private val blocks = ArrayDeque<Block>()
        private var end = 0L
        private val lines = ArrayList<Line>()
        private var source: DataSource? = null
        private val readers = LinkedHashSet<Reader>()
        private var writer: Writer? = null
        private var recording = true
        @Volatile internal var over = false; private set
        private var error: IOException? = null
        private var failures = 0
        private var hurry = false
        @Volatile var headers: Map<String, List<String>> = emptyMap(); private set

        /** Why there's no connection now: the provider's HTTP answer (458: all its streams are in use), -1: another reason, 0: connected. */
        @Volatile var refused = 0; private set
        /** Not MPEG-TS, so it can't be recorded. */
        val hopeless: Boolean get() = synchronized(l) { index.hopeless }

        internal fun keepRecording(): Boolean = synchronized(l) { if (over) false else { recording = true; hurry = true; l.notifyAll(); true } }

        internal fun adopt(s: DataSource): Reader = synchronized(l) {
            headers = s.responseHeaders
            source = s; lines += Line(0L); index.connection(0L)
            Reader(0L, lines.last(), ByteArray(0)).also { readers += it }
        }

        internal fun run() {
            var tries = 0
            while (true) {
                var s = synchronized(l) { if (over) return; source }
                if (s == null) {
                    val d = web.createDataSource()
                    try { d.open(DataSpec(Uri.parse(url))); s = d } catch (e: Exception) {
                        runCatching { d.close() }
                        val http = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                        refused = http ?: -1
                        synchronized(l) { error = e as? IOException ?: IOException(e); failures++; l.notifyAll() }
                        if (!pause(tries++)) return
                        continue
                    }
                    synchronized(l) {
                        if (over) { runCatching { d.close() }; return }
                        headers = d.responseHeaders; source = d; error = null
                        lines += Line(end).also(::joinTo); index.connection(end); l.notifyAll()
                    }
                }
                refused = 0
                val began = System.nanoTime()
                val failure = download(s)
                runCatching { s.close() }
                synchronized(l) {
                    source = null
                    lines.last().let { it.to = end; it.error = failure; it.endedAt = System.nanoTime(); it.search = null; it.tail = tail(it) }
                    error = failure ?: IOException("the channel ended"); refused = -1
                    l.notifyAll()
                    if (over) return
                }
                if ((System.nanoTime() - began) / 1_000_000 > STEADY_MS) tries = 0
                if (!pause(tries++)) return
            }
        }

        /** Waits before connecting again; false: there's nothing to connect for any more. */
        private fun pause(tries: Int): Boolean = synchronized(l) {
            val until = System.nanoTime() + retryMs[minOf(tries, retryMs.size - 1)] * 1_000_000
            while (!over && recording && !hurry && System.nanoTime() < until) l.wait(((until - System.nanoTime()) / 1_000_000).coerceIn(1, 500))
            hurry = false
            if (!recording) finish()
            !over
        }

        /**
         * Providers send the last half minute or so again on every connection. [line] is searched for the end of what the
         * recording has, so it goes on at the very next byte instead of saving that part twice.
         */
        private fun joinTo(line: Line) {
            val w = writer ?: return
            val last = lines.lastOrNull() ?: return
            // A connection that was lost before it got as far as the last one doesn't count.
            val from = if (last === w.line || last.join >= 0) last else last.after ?: last
            line.search = Joiner(from.tail ?: return); line.after = from
        }

        private fun tail(line: Line): ByteArray? {
            val from = maxOf(line.from, blocks.firstOrNull()?.offset ?: return null, end - TAIL)
            if (end - from < TAIL / 4) return null
            val b = ByteArray((end - from).toInt())
            var n = 0
            while (n < b.size) n += copy(from + n, b, n, b.size - n, end)
            // Nothing but padding could be anywhere.
            return b.takeIf { (TsIndex.PACKET until b.size).any { i -> b[i] != b[i - TsIndex.PACKET] } }
        }

        private fun search(b: ByteArray, len: Int) {
            val line = lines.last(); val s = line.search ?: return
            val past = s.feed(b, len)
            if (past >= 0) { line.join = end + past; line.search = null }
            else if (end + len - line.from > JOIN_BYTES) line.search = null
        }

        private fun download(s: DataSource): IOException? {
            val buf = ByteArray(32 * 1024)
            val began = System.nanoTime()
            val msAtStart = synchronized(l) { index.endMs }
            try {
                while (true) {
                    val got = s.read(buf, 0, buf.size)
                    if (got < 0) return null
                    synchronized(l) {
                        if (over) return null
                        index.feed(buf, 0, got)
                        search(buf, got)
                        put(buf, got)
                        l.notifyAll()
                        // A server that sends faster than the channel plays isn't let run ahead for ever.
                        while (!over && index.endMs - msAtStart - (System.nanoTime() - began) / 1_000_000 > AHEAD_MS) l.wait(500)
                    }
                }
            } catch (e: IOException) { return e } catch (e: RuntimeException) { return IOException(e) }
        }

        private fun put(b: ByteArray, len: Int) {
            var i = 0
            while (i < len) {
                var last = blocks.lastOrNull()
                if (last == null || last.len == BLOCK) { last = Block(end); blocks.addLast(last) }
                val take = minOf(BLOCK - last.len, len - i)
                System.arraycopy(b, i, last.bytes, last.len, take)
                last.len += take; i += take; end += take
            }
            var keep = end - recent
            for (r in readers) if (end - r.at > behindMax) r.lost = true else keep = minOf(keep, r.at)
            writer?.let { w -> if (end - w.at > behindMax) w.lost = true else keep = minOf(keep, w.at) }
            while (blocks.size > 1 && blocks.first().end <= keep) blocks.removeFirst()
            index.dropBefore(blocks.first().offset)
        }

        private fun copy(at: Long, b: ByteArray, offset: Int, length: Int, stop: Long): Int {
            val block = blocks[((at - blocks.first().offset) / BLOCK).toInt()]
            val from = (at - block.offset).toInt()
            val n = minOf(length.toLong(), (block.len - from).toLong(), stop - at).toInt()
            System.arraycopy(block.bytes, from, b, offset, n)
            return n
        }

        /** A player opens the channel: a moment back, on a picture. Waits for a connection being made. */
        internal fun attach(): Reader = synchronized(l) {
            val until = System.nanoTime() + attachMs * 1_000_000
            val failed = failures
            hurry = true; l.notifyAll()
            while (true) {
                if (over) throw IOException("the recording ended")
                val line = lines.lastOrNull()?.takeIf { it.to < 0 }
                if (line != null) {
                    val first = maxOf(line.from, blocks.firstOrNull()?.offset ?: 0L)
                    val at = if (index.usable) index.offsetFor(index.endMs - BACK_MS) else null
                    val r = if (at != null && at >= first) Reader(at, line, index.tables()) else Reader(first, line, ByteArray(0))
                    readers += r
                    return r
                }
                if (failures > failed || System.nanoTime() > until) throw error ?: IOException("not connected")
                l.wait(200)
            }
            @Suppress("UNREACHABLE_CODE") throw IllegalStateException()
        }

        /** The player's place in the channel. It ends where its connection ended, as the provider's own stream would. */
        inner class Reader internal constructor(at: Long, private val line: Line, private val tables: ByteArray) {
            internal var at = at
            internal var lost = false
            private var closed = false
            private var tablesAt = 0
            fun read(b: ByteArray, offset: Int, length: Int): Int {
                if (tablesAt < tables.size) {
                    val n = minOf(length, tables.size - tablesAt)
                    System.arraycopy(tables, tablesAt, b, offset, n); tablesAt += n
                    return n
                }
                synchronized(l) {
                    while (true) {
                        if (closed) throw IOException("closed")
                        if (lost) throw IOException("fell too far behind")
                        val stop = if (line.to < 0) end else line.to
                        if (at < stop) return copy(at, b, offset, length, stop).also { at += it }
                        if (line.to >= 0) { line.error?.let { throw IOException(it) }; return C.RESULT_END_OF_INPUT }
                        if (over) throw IOException("the recording ended")
                        l.wait(500)
                    }
                }
                @Suppress("UNREACHABLE_CODE") return -1
            }
            fun close() { synchronized(l) { closed = true; readers.remove(this); if (!recording && readers.isEmpty()) finish(); l.notifyAll() } }
        }

        // ---- the recording ----
        /** The recording's place. Files begin on a picture, and run across a lost connection only when the next one carries on from it exactly. */
        inner class Writer internal constructor(internal var at: Long) {
            internal var lost = false
            internal var line: Line? = null
            /** How often the recording went on in the same file after the connection was lost. */
            @Volatile var joins = 0; private set
            private var part = 0L
            private var partMs = 0L

            /** Finds where a file can begin and gives the programme tables that go first; null: nothing within [waitMs]. */
            fun begin(waitMs: Long): ByteArray? = synchronized(l) {
                val until = System.nanoTime() + waitMs * 1_000_000
                while (!over) {
                    if (lost) { lost = false; at = maxOf(at, end - recent, blocks.firstOrNull()?.offset ?: 0L) }
                    val line = lines.lastOrNull { it.from <= at }
                    if (line != null) {
                        val stop = if (line.to < 0) end else line.to
                        val place = index.placeFrom(at, marked = true)?.takeIf { it < stop }
                            // Some channels don't mark their pictures: after a while, any place will do.
                            ?: index.placeFrom(at, marked = false)?.takeIf { it < stop && index.timeAt(stop) - index.timeAt(it) > UNMARKED_MS }
                        val tables = index.tables()
                        if (place != null && tables.isNotEmpty()) { at = place; part = place; this.line = line; partMs = index.timeAt(place); return tables }
                        if (line.to >= 0) { val next = lines.firstOrNull { it.from >= line.to && it !== line }; if (next != null) { at = next.from; if (next.to < 0 || next.to > next.from) continue } }
                    }
                    val left = (until - System.nanoTime()) / 1_000_000
                    if (left <= 0) return null
                    l.wait(left.coerceAtMost(250))
                }
                null
            }

            /**
             * Up to a buffer of data, waiting up to a second for a fair amount: how much, 0 when nothing came, [BREAK] when the file must end
             * here (the connection was lost, and the next one doesn't carry on from it), [LOST] when the drive fell too far behind, [OVER] when the channel is closed.
             * [toPicture]: also ends at the next picture, for a file that's as big as it may be.
             */
            fun take(b: ByteArray, enough: Int, toPicture: Boolean = false): Int = synchronized(l) {
                val until = System.nanoTime() + 1_000_000_000L
                while (true) {
                    if (lost) return LOST
                    val line = line ?: return BREAK
                    val cut = if (line.to >= 0) line.to else Long.MAX_VALUE
                    if (at >= cut) {
                        val next = lines.firstOrNull { it.after === line && it.join >= 0 }
                        if (next != null) {
                            partMs += index.timeAt(next.join) - index.timeAt(at)
                            at = next.join; this.line = next; joins++
                            continue
                        }
                        if (over) return OVER
                        if (!mayJoin(line)) return BREAK
                        if (System.nanoTime() > until) return 0
                        l.wait(200)
                        continue
                    }
                    val picture = (if (toPicture) index.placeFrom(maxOf(at, part + 1), marked = true) else null)?.takeIf { it < cut } ?: Long.MAX_VALUE
                    val stop = minOf(end, cut, picture)
                    if (at >= picture) return BREAK
                    if (stop - at >= enough || (at < stop && (System.nanoTime() > until || stop < end)) ) {
                        var n = 0
                        while (n < b.size && at < stop) { val k = copy(at, b, n, b.size - n, stop); n += k; at += k }
                        return n
                    }
                    if (over) return OVER
                    if (System.nanoTime() > until) return 0
                    l.wait(200)
                }
                @Suppress("UNREACHABLE_CODE") 0
            }

            /** Whether a connection that carries on from [line] can still come. */
            private fun mayJoin(line: Line): Boolean {
                if (line.tail == null) return false
                val last = lines.last(); val now = System.nanoTime()
                return if (last.to >= 0) now - last.endedAt < JOIN_WAIT_NS && now - line.endedAt < 3 * JOIN_WAIT_NS
                else last.search != null && last.after === line && now - last.began < JOIN_WAIT_NS
            }

            /** How much time the file has so far. */
            val ms: Long get() = synchronized(l) { (index.timeAt(at) - partMs).coerceAtLeast(0) }
            /** After trouble with the drive: from the newest picture on. */
            fun skipToNow() = synchronized(l) { at = maxOf(at, index.offsetFor(index.endMs) ?: end); lost = false }
        }

        fun writer(): Writer = synchronized(l) { Writer(if (lines.size == 1 && end < recent) 0L else index.offsetFor(index.endMs) ?: end).also { writer = it } }

        /** The recording is over. A player still watching keeps the connection. */
        fun release() = synchronized(l) { recording = false; writer = null; if (readers.isEmpty()) finish(); l.notifyAll() }

        private fun finish() {
            if (over) return
            over = true
            val s = source
            // Not on the caller's thread: closing can touch the network.
            if (s != null) thread("record-close") { runCatching { s.close() } }
            thread("record-forget") { synchronized(lock) { if (pumps[url] === this) pumps.remove(url) } }
            l.notifyAll()
        }
    }

    companion object {
        const val BREAK = -1
        const val LOST = -2
        const val OVER = -3
        private const val BLOCK = 64 * 1024
        private const val TAIL = 16 * 1024
        /** How much of a new connection is searched, less than [behindMax] so nothing is dropped meanwhile. */
        private const val JOIN_BYTES = 20L shl 20
        private const val JOIN_WAIT_NS = 10_000_000_000L
        private const val AHEAD_MS = 120_000L
        private const val BACK_MS = 3_000L
        private const val STEADY_MS = 30_000L
        private const val UNMARKED_MS = 12_000L
        private inline fun <T> stoppable(f: () -> T): T = try { f() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
        private fun thread(name: String, run: () -> Unit) = kotlin.concurrent.thread(isDaemon = true, name = name, block = run)
    }
}
