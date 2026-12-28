package com.avidviewer.tv.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pause and rewind live TV (Dec 24, 2026, owner; USB first, then a network share). The channel is downloaded once, by
 * this class instead of by the player, and is read twice: the player gets it from memory as it arrives, and a writer
 * saves it to the drive in small files. Pausing stops only the player. Rewinding opens the copy at an earlier place.
 *
 * What a viewer who never pauses must not notice:
 *  - the player's requests, answers and errors are the provider's own, so reconnecting works as it always has;
 *  - a drive that is slow, full or unplugged only ends the copy: the live picture goes on from memory;
 *  - one connection to the provider, never two.
 *
 * The player sees two kinds of address: the channel's own (live) and [placeUri] (a place in the copy).
 */
class LiveCopy(
    private val web: DataSource.Factory,
    /** Where to save, asked for when a channel starts; null: nowhere, so the channel plays as usual. */
    private val place: () -> DrivePlace?,
    private val heldMax: Int = 16 * 1024 * 1024,
    private val pieceBytes: Int = 8 * 1024 * 1024,
    private val keepMs: Long = 2 * 60 * 60_000L,
    private val maxBytes: Long = 24L shl 30,
    private val leaveFree: Long = 500L shl 20,
    private val retryMs: LongArray = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000),
    /** How long saving may make the download wait before the drive counts as too slow. */
    private val slowMs: Long = 10_000,
    /** How long a viewer who caught up with a lost connection waits for it before the usual error handling. */
    private val waitMs: Long = 45_000,
    /** Always kept in memory as well: the live picture never waits for the drive. */
    private val recentBytes: Long = 2L * 1024 * 1024,
) {
    /** The address whose channel is copied; set just before the player is given it. Null: nothing is. */
    @Volatile private var wanted: String? = null
    @Volatile private var session: Session? = null
    /** The channel copied last. Until the player lets go of it, it tries it again: that must not open a second stream. */
    @Volatile private var left: String? = null
    /** Counts the channels started: a place in the copy is only good while its own channel is the one playing. */
    @Volatile private var visit = 0
    /** The viewer paused or is behind: a lost connection is made again here, not by the player. */
    @Volatile var behind = false
        set(v) { field = v; session?.let { s -> synchronized(s.lock) { s.lock.notifyAll() } } }
    /** Told about things worth a line in the playback log; any thread. */
    var onNote: ((String) -> Unit)? = null

    /** What's kept: [startMs] to [endMs] on the copy's clock. [problem]: why the copy ended early, in plain words. */
    data class State(val ready: Boolean, val startMs: Long, val endMs: Long, val bytes: Long, val problem: String?, val unsupported: Boolean, val connected: Boolean,
        /** The oldest part has begun to go, to make room or after 2 hours. */
        val dropping: Boolean = false) {
        /**
         * The oldest moment to go back to. Dec 28, 2026: once the oldest part goes, that's a minute after [startMs] (less when
         * little is kept): the very oldest was deleted before or while it played, and the channel jumped back to live.
         */
        val reachMs: Long get() = if (dropping) startMs + minOf(60_000L, (endMs - startMs).coerceAtLeast(0) / 4) else startMs
    }

    /** The channel's own address, while it's being copied or about to be. */
    val wantedAddress: String? get() = wanted
    val address: String? get() = session?.takeIf { !it.closed }?.url

    fun state(): State? = session?.takeIf { !it.closed }?.state()

    /** The app is about to play [url], a live channel. */
    fun starting(url: String) {
        if (session?.url != url) stop(url)
        if (wanted != url) visit++ // before [wanted]: see openNow
        wanted = url
    }

    /** Nothing live is playing any more: the connection closes and the copy goes away. [next]: what plays instead. */
    fun stop(next: String? = null) { left = (session?.url ?: left).takeIf { it != next }; wanted = null; end() }
    /** The same, for a channel that may be opened again as it is (the app comes back on screen). */
    fun end() { behind = false; session?.close(); session = null }

    /** The address of the moment [ms] in the copy (the oldest there's time to play, when it's gone by now), or null when nothing is kept. */
    fun placeUri(ms: Long): Uri? {
        val s = session ?: return null
        return synchronized(s.lock) { if (!s.index.usable) null else s.index.offsetFor(if (ms < s.index.startMs) s.state().reachMs else ms)?.coerceAtLeast(s.start)?.let(s::given) }
    }

    /** After a place ran to a break in the connection: the address of what comes after it, and its moment; or null. */
    fun afterBreak(): Pair<Uri, Long>? {
        val s = session ?: return null
        return synchronized(s.lock) { s.breaks.firstOrNull { it >= s.readTo && s.end > it }?.let { s.given(it) to s.index.timeAt(it) } }
    }

    /** Where the player's position 0 is on the copy's clock (it starts over with each opening). */
    val baseMs: Long get() = session?.baseMs ?: 0L
    /** The moment on screen, told by the app: where a stream that has to be opened again carries on. */
    fun watching(ms: Long) { session?.watchingMs = ms }

    fun factory(): DataSource.Factory = DataSource.Factory { Source() }

    /** What the player reads through. Every address that isn't the channel being copied goes straight to [web]. */
    private inner class Source : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var direct: DataSource? = null
        private var reader: Reader? = null
        private var uri: Uri? = null

        override fun addTransferListener(l: TransferListener) { listeners += l; direct?.addTransferListener(l) }

        override fun open(spec: DataSpec): Long = stoppable { openNow(spec) }

        private fun openNow(spec: DataSpec): Long {
            uri = spec.uri
            val place = spec.uri.scheme == SCHEME
            val url = if (place) session?.url ?: wanted ?: throw IOException("the copy is gone") else spec.uri.toString()
            // Dec 25, 2026: changing the channel after a pause or a rewind, the player tried the old place once more. That
            // opened the new channel, a moment before the player did: two connections at once, which some providers refuse.
            if (place && spec.uri.getQueryParameter("c") != "$visit") throw IOException("the channel was changed")
            val copied = place || (url == wanted && spec.position == 0L)
            if (!copied && url == left) throw IOException("the channel was changed")
            if (!copied) return web.createDataSource().also { d -> listeners.forEach(d::addTransferListener); direct = d }.open(spec)
            var s = session
            if (s == null || s.closed || s.url != url) { s?.close(); s = Session(url); session = s }
            // The channel may have been changed while this was on its way.
            if (wanted != url) { s.close(); throw IOException("the channel was changed") }
            val webSpec = if (place) DataSpec(Uri.parse(url)) else spec
            reader = s.open(if (place) spec.uri.getQueryParameter("n")?.toIntOrNull() else null) { web.createDataSource().also { d -> listeners.forEach(d::addTransferListener) }.also { d -> d.open(webSpec) } }
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            reader?.let { r -> stoppable { r.read(buffer, offset, length) } } ?: direct?.read(buffer, offset, length) ?: throw IOException("not open")

        override fun getUri(): Uri? = direct?.uri ?: uri
        override fun getResponseHeaders(): Map<String, List<String>> = direct?.responseHeaders ?: if (uri?.scheme == SCHEME) emptyMap() else session?.headers ?: emptyMap()
        override fun close() { reader?.close(); reader = null; direct?.let { direct = null; it.close() } }
    }

    private class Block(val offset: Long) { val bytes = ByteArray(BLOCK); var len = 0; val end get() = offset + len }

    private inner class Session(val url: String) {
        val lock = Object()
        val index = TsIndex()
        @Volatile var closed = false
        @Volatile var baseMs = 0L
        @Volatile var watchingMs = 0L
        @Volatile var headers: Map<String, List<String>> = emptyMap()
        private val places = AtomicInteger()
        /** Places given out: their first position in the copy; taken off once opened. */
        private val froms = HashMap<Int, Long>()
        fun given(offset: Long): Uri { val n = places.incrementAndGet(); froms.clear(); froms[n] = offset; return Uri.parse("$SCHEME:///live.ts?n=$n&c=$visit") }

        // All below under [lock].
        private val blocks = ArrayDeque<Block>()
        var start = 0L; private set
        var end = 0L; private set
        private var written = 0L
        /** Positions where a new connection began (after the first). */
        val breaks = ArrayList<Long>()
        private var source: DataSource? = null
        private var connection = 0
        private var error: IOException? = null
        private var ended = false
        private var connecting = false
        /** The reader opened last; only it counts for what memory must hold. */
        private var reader: Reader? = null
        /** Where the player ran into the end of a lost connection. */
        private var failedAt = -1L
        /** How far the player has read. */
        var readTo = 0L; private set
        private var drive: DrivePlace? = null
        /** Null until the writer has looked at the drive; false: nothing is saved (any more). */
        private var saving: Boolean? = null
        private var problem: String? = null
        private var room = 0L
        private val began = System.nanoTime()
        private var pieceFirst = 0
        private val id = ids.incrementAndGet()

        init { thread("live-copy-save") { save() } }

        fun state() = synchronized(lock) {
            State(index.usable && saving == true, index.startMs, index.endMs, (written - start).coerceAtLeast(0), problem, index.hopeless, source != null, dropping = start > 0)
        }

        /** [n]: a place in the copy; null: the live channel. [connect] opens the provider's stream. */
        fun open(n: Int?, connect: () -> DataSource): Reader {
            var from = -1L
            synchronized(lock) {
                if (n != null) {
                    from = froms.remove(n) ?: when {
                        failedAt >= 0 -> failedAt // ran into a lost connection: carries on after it
                        else -> index.offsetFor(watchingMs) ?: end
                    }
                    if (source != null || connecting || from < end) {
                        failedAt = -1L
                        return reader(from.coerceIn(start, end), tables = true)
                    }
                } else if (failedAt >= 0 && source != null && breaks.isNotEmpty() && breaks.last() >= failedAt) {
                    // The player gave up at a lost connection that was made again here in the meantime.
                    from = breaks.last(); failedAt = -1L
                    return reader(from.coerceIn(start, end), tables = false)
                }
            }
            connectNow(connect)
            synchronized(lock) {
                failedAt = -1L
                return reader(breaks.lastOrNull() ?: 0L, tables = false)
            }
        }

        private fun reader(from: Long, tables: Boolean): Reader {
            val r = Reader(this, from, if (tables) index.tables() else ByteArray(0))
            reader = r; readTo = from; baseMs = index.timeAt(from)
            trim(); lock.notifyAll()
            return r
        }

        /** Opens the provider's stream in place of the one there is (never two at once). */
        private fun connectNow(connect: () -> DataSource) {
            val old: DataSource?
            synchronized(lock) {
                while (connecting && !closed) lock.wait(200)
                if (closed) throw IOException("the channel was changed")
                connecting = true
                old = source; source = null; connection++
            }
            var fresh: DataSource? = null
            try {
                old?.let { runCatching { it.close() } }
                fresh = connect()
            } finally {
                synchronized(lock) {
                    connecting = false
                    if (fresh != null && !closed) {
                        headers = fresh.responseHeaders
                        error = null; ended = false; source = fresh
                        if (end > (breaks.lastOrNull() ?: 0L)) breaks += end
                        index.connection(end)
                        val c = connection
                        val s = fresh
                        thread("live-copy-read") { download(s, c) }
                    }
                    lock.notifyAll()
                }
            }
            if (closed) { runCatching { fresh?.close() }; throw IOException("the channel was changed") }
        }

        private fun download(s: DataSource, c: Int) {
            val buf = ByteArray(32 * 1024)
            var failure: IOException? = null
            var fullSince = 0L
            val connectedAt = System.nanoTime()
            val msAtConnect = synchronized(lock) { index.endMs }
            try {
                while (true) {
                    val got = s.read(buf, 0, buf.size)
                    if (got < 0) break
                    synchronized(lock) {
                        if (closed || c != connection) return
                        index.feed(buf, 0, got)
                        put(buf, got)
                        lock.notifyAll()
                        // Memory is full: the drive is behind, or nothing is saved and the player has enough for now.
                        while (!closed && c == connection && held() > heldMax) {
                            if (saving != false) {
                                if (fullSince == 0L) fullSince = System.nanoTime()
                                if ((System.nanoTime() - fullSince) / 1_000_000 > slowMs) stopSaving("${drive?.what ?: "the place it's saved to"} is too slow for this channel")
                            }
                            lock.wait(200)
                        }
                        fullSince = 0L
                        // A server that sends faster than the channel plays isn't let run ahead for ever.
                        while (!closed && c == connection && index.endMs - msAtConnect - (System.nanoTime() - connectedAt) / 1_000_000 > AHEAD_MS) lock.wait(500)
                    }
                }
            } catch (e: IOException) { failure = e } catch (e: RuntimeException) { failure = IOException(e) }
            finally { runCatching { s.close() } }
            synchronized(lock) {
                if (closed || c != connection) return
                source = null; error = failure; ended = failure == null
                lock.notifyAll()
            }
            again(c)
        }

        /** The connection was lost: while the viewer is paused or behind, it's made again here, for as long as it takes. */
        private fun again(c: Int) {
            var tries = 0
            while (true) {
                synchronized(lock) {
                    while (!closed && c == connection && !behind) lock.wait(1_000)
                    if (closed || c != connection) return
                    val until = System.nanoTime() + retryMs[minOf(tries, retryMs.size - 1)] * 1_000_000
                    while (!closed && c == connection && System.nanoTime() < until) lock.wait(((until - System.nanoTime()) / 1_000_000).coerceIn(1, 1_000))
                    if (closed || c != connection) return
                    if (!behind) { tries = 0 }
                }
                if (!behind) continue
                tries++
                val spec = DataSpec(Uri.parse(url))
                val d = web.createDataSource()
                try { d.open(spec) } catch (e: IOException) { runCatching { d.close() }; continue }
                synchronized(lock) {
                    if (closed || c != connection || connecting) { runCatching { d.close() }; return }
                    connection++
                    error = null; ended = false; source = d
                    if (end > (breaks.lastOrNull() ?: 0L)) breaks += end
                    index.connection(end)
                    val now = connection
                    thread("live-copy-read") { download(d, now) }
                    lock.notifyAll()
                }
                onNote?.invoke("the connection was lost and made again while paused or behind live (try $tries)")
                return
            }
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
            trim()
        }

        /** What memory holds that can't be let go of yet. */
        private fun held(): Long = if (saving != false) end - written else end - minOf(readTo, end)

        /** Lets go of what's on the drive (keeping the last moments, so live never reads the drive), or has been played. */
        private fun trim() {
            val upTo = if (saving != false) minOf(written, end - recentBytes) else minOf(readTo, end)
            while (blocks.size > 1 && blocks.first().end <= upTo) blocks.removeFirst()
            if (saving == false) blocks.firstOrNull()?.let { if (it.offset > start) { start = it.offset; index.dropBefore(start) } }
        }

        private fun stopSaving(why: String) {
            if (saving == false) return
            saving = false; problem = why
            trim(); lock.notifyAll()
            onNote?.invoke("the copy ended: $why")
        }

        /** Copies up to [length] bytes at [r]'s place. */
        fun read(r: Reader, b: ByteArray, offset: Int, length: Int): Int {
            var waitedFrom = 0L
            synchronized(lock) {
                while (true) {
                    if (closed || r.closed) throw IOException("the channel was changed")
                    if (r.at < start) throw IOException("this moment isn't kept any more")
                    // A new connection's clock can be anything, so nothing plays across a break: the app opens what's after it.
                    val stop = breaks.firstOrNull { it > r.from } ?: Long.MAX_VALUE
                    if (r.at >= stop && end > stop) return C.RESULT_END_OF_INPUT
                    if (r.at < end) {
                        val block = if (blocks.isEmpty() || r.at < blocks.first().offset) null else blocks[((r.at - blocks.first().offset) / BLOCK).toInt()]
                        if (block != null) {
                            val from = (r.at - block.offset).toInt()
                            val take = minOf(length.toLong(), (block.len - from).toLong(), stop - r.at).toInt()
                            System.arraycopy(block.bytes, from, b, offset, take)
                            moved(r, take)
                            return take
                        }
                        break // it's on the drive
                    }
                    if (source == null && !connecting) {
                        if (!behind || (waitedFrom != 0L && (System.nanoTime() - waitedFrom) / 1_000_000 > waitMs)) {
                            failedAt = r.at
                            if (ended) return C.RESULT_END_OF_INPUT
                            throw error ?: IOException("not connected")
                        }
                        if (waitedFrom == 0L) waitedFrom = System.nanoTime()
                    }
                    lock.wait(500)
                }
            }
            return fromDrive(r, b, offset, length)
        }

        private fun moved(r: Reader, by: Int) {
            r.at += by
            if (reader === r) { readTo = r.at; if (saving == false) { trim(); lock.notifyAll() } }
        }

        private fun fromDrive(r: Reader, b: ByteArray, offset: Int, length: Int): Int {
            val piece = (r.at / pieceBytes).toInt()
            val inPiece = (r.at % pieceBytes).toInt()
            val upTo = synchronized(lock) { minOf(written, breaks.firstOrNull { it > r.from } ?: Long.MAX_VALUE) - r.at }
            val got = try {
                if (r.piece != piece || r.file == null) {
                    r.file?.let { f -> runCatching { f.close() } }
                    r.file = null
                    val starts = piece.toLong() * pieceBytes
                    val f = (drive ?: throw IOException("nothing saved")).open(name(piece)) { synchronized(lock) { written } - starts }
                    r.file = f; r.piece = piece
                    var skip = inPiece.toLong()
                    while (skip > 0) { val k = f.skip(skip); if (k <= 0) throw IOException("a file is too short"); skip -= k }
                }
                r.file!!.read(b, offset, minOf(length.toLong(), (pieceBytes - inPiece).toLong(), upTo).toInt())
            } catch (e: java.io.InterruptedIOException) {
                throw e // the player no longer wants it; nothing is wrong with the drive
            } catch (e: IOException) {
                synchronized(lock) { if (!closed && r.at >= start) stopSaving(DriveTest.why(e)) }
                throw e
            }
            if (got <= 0) { r.file = null; throw IOException("a file is too short") }
            synchronized(lock) { moved(r, got) }
            return got
        }

        fun gone(r: Reader) = synchronized(lock) { if (reader === r) reader = null; lock.notifyAll() }

        private fun name(piece: Int) = "live-$id-$piece.ts"

        /** The writer: looks at the drive, then saves what arrives until the channel is left. */
        private fun save() {
            var out: DriveOut? = null
            var piece = -1
            var d: DrivePlace? = null
            // Saved in one go, not in memory's small blocks: over a network each write waits for its answer.
            val batch = ByteArray(1024 * 1024)
            try {
                d = place()
                if (d == null) { synchronized(lock) { stopSaving("there's nowhere to save it") }; return }
                synchronized(swept) { if (swept.add(d.label)) runCatching { d.sweep() } }
                val free = d.freeBytes()
                synchronized(lock) {
                    room = if (free < 0) 2L shl 30 else minOf(maxBytes, free - leaveFree)
                    if (room < 4L * pieceBytes) { stopSaving("${d.what} is nearly full"); return }
                    drive = d
                }
                while (true) {
                    val take: List<Triple<ByteArray, Int, Int>>
                    val at: Long
                    synchronized(lock) {
                        if (saving == null && index.usable) { saving = true; trim() }
                        if (index.hopeless) stopSaving("this channel's format can't be paused yet")
                        // In fair-sized pieces, at least once a second.
                        val until = System.nanoTime() + 1_000_000_000L
                        val enough = minOf(WRITE_AT_LEAST.toLong(), pieceBytes - written % pieceBytes)
                        while (!closed && saving != false && (end == written || (end - written < enough && System.nanoTime() < until))) lock.wait(250)
                        if (closed || saving == false) return
                        at = written
                        val upTo = minOf(end, (at / pieceBytes + 1) * pieceBytes, at + batch.size)
                        take = blocks.filter { it.end > at && it.offset < upTo }.map { Triple(it.bytes, (maxOf(at, it.offset) - it.offset).toInt(), (minOf(upTo, it.end) - it.offset).toInt()) }
                    }
                    if (take.isEmpty()) continue
                    val p = (at / pieceBytes).toInt()
                    if (p != piece) { out?.let { it.sync(); it.close() }; out = null; out = d.create(name(p)); piece = p }
                    var wrote = 0L
                    for ((bytes, from, to) in take) { System.arraycopy(bytes, from, batch, wrote.toInt(), to - from); wrote += to - from }
                    out!!.write(batch, wrote.toInt())
                    val old = ArrayList<Int>()
                    synchronized(lock) {
                        written = at + wrote
                        trim()
                        // The oldest files go once there's 2 hours, or as much as fits.
                        while (true) {
                            val pieceEnd = (pieceFirst + 1L) * pieceBytes
                            if (pieceEnd > written - 2L * pieceBytes) break
                            if ((written - start) <= room - pieceBytes && index.endMs - index.timeAt(pieceEnd) <= keepMs) break
                            old += pieceFirst++
                            start = pieceEnd; index.dropBefore(start); breaks.lastOrNull()?.let { l -> breaks.removeAll { it <= start && it != l } }
                        }
                        lock.notifyAll()
                    }
                    old.forEach { runCatching { d.delete(name(it)) } }
                }
            } catch (e: Exception) {
                synchronized(lock) { if (!closed) stopSaving(DriveTest.why(e)) }
            } finally {
                runCatching { out?.close() }
                synchronized(lock) { while (!closed) lock.wait(1_000) }
                d?.let { dr -> for (p in pieceFirst..piece) runCatching { dr.delete(name(p)) } }
            }
        }

        fun close() {
            val s: DataSource?
            val note: String?
            synchronized(lock) {
                if (closed) return
                closed = true; s = source; source = null; connection++
                val min = (index.endMs - index.startMs) / 60_000
                note = if (saving == true && min >= 1) "kept $min min of a channel (${(written - start) shr 20} MB${if (breaks.isEmpty()) "" else ", ${breaks.size} break${if (breaks.size == 1) "" else "s"}"}) over ${(System.nanoTime() - began) / 60_000_000_000L} min" else null
                blocks.clear(); lock.notifyAll()
            }
            // Not on the caller's thread: closing can touch the network.
            if (s != null) thread("live-copy-close") { runCatching { s.close() } }
            note?.let { onNote?.invoke(it) }
        }
    }

    private class Reader(private val session: Session, val from: Long, private val tables: ByteArray) {
        @Volatile var closed = false
        @Volatile var at = from
        var file: InputStream? = null
        var piece = -1
        private var tablesAt = 0

        fun read(b: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (tablesAt < tables.size) {
                val n = minOf(length, tables.size - tablesAt)
                System.arraycopy(tables, tablesAt, b, offset, n); tablesAt += n
                return n
            }
            return session.read(this, b, offset, length)
        }
        fun close() { closed = true; runCatching { file?.close() }; file = null; session.gone(this) }
    }

    companion object {
        const val SCHEME = "avid-rewind"
        const val FOLDER = "AvidViewerLive"
        private const val BLOCK = 64 * 1024
        private const val WRITE_AT_LEAST = 256 * 1024
        private const val AHEAD_MS = 120_000L
        private val ids = AtomicInteger()
        private val swept = HashSet<String>()
        /** The player interrupts a read it no longer wants. */
        private inline fun <T> stoppable(f: () -> T): T = try { f() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw java.io.InterruptedIOException() }
        private fun thread(name: String, run: () -> Unit) = kotlin.concurrent.thread(isDaemon = true, name = name, block = run)
    }
}
