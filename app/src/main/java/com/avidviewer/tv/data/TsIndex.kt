package com.avidviewer.tv.data

/**
 * Reads an MPEG-TS stream as it goes by and remembers where each moment of it is (Dec 24, 2026: pause and rewind live
 * TV). Times come from the stream's own clock (PCR) and carry on across a reconnect. It also keeps the latest programme
 * tables, so playback that starts in the middle knows its tracks from the first packet.
 * Not safe to use from two threads: [LiveCopy] calls it under its lock.
 */
class TsIndex {
    private var times = LongArray(1024)
    private var offsets = LongArray(1024)
    private var keys = BooleanArray(1024)
    private var first = 0
    private var n = 0

    /** How far the stream has come, in ms from the start of the copy. */
    var endMs = 0L; private set
    /** True once the data looks like MPEG-TS with a clock. */
    val usable get() = n - first > 0 && sawClock
    /** Enough was read to tell that this isn't MPEG-TS (or has no clock). */
    var hopeless = false; private set
    private var sawClock = false

    private val part = ByteArray(PACKET)
    private var partLen = 0
    /** Position in the copy of the next byte given to [feed]. */
    private var at = 0L
    private var synced = false
    private var sinceStart = 0L
    private var clockPid = -1
    private var lastClock = -1L
    private var lastEntryMs = -1L
    /** What's left of a clock step under 1 ms (the clock runs at 90 per ms). */
    private var spare = 0L

    private val pat = Table()
    private val pmt = Table()
    private var pmtPid = -1

    /** The programme tables as packets, or an empty array until both were seen. */
    fun tables(): ByteArray = if (pat.last.isEmpty() || pmt.last.isEmpty()) ByteArray(0) else pat.last + pmt.last

    /** A new connection begins at [offset]: its clock may be anything, and time carries on from where it was. */
    fun connection(offset: Long) {
        at = offset; partLen = 0; synced = false; sinceStart = 0; clockPid = -1; lastClock = -1; lastEntryMs = -1; spare = 0
        pat.reset(); pmt.reset(); pmtPid = -1
    }

    fun feed(b: ByteArray, from: Int, len: Int) {
        var i = from; val end = from + len
        while (i < end) {
            if (partLen == 0 && !synced) {
                // Finding the start of a packet: a sync byte (checked again by the next packet's).
                while (i < end && b[i] != SYNC) { i++; at++; sinceStart++ }
                if (i >= end) break
            }
            val take = minOf(PACKET - partLen, end - i)
            System.arraycopy(b, i, part, partLen, take)
            partLen += take; i += take; at += take; sinceStart += take
            if (partLen < PACKET) break
            if (part[0] == SYNC) { synced = true; packet(at - PACKET); partLen = 0 }
            else {
                // Lost the packets' rhythm: look for the next sync byte in what's held.
                synced = false
                var k = 1
                while (k < PACKET && part[k] != SYNC) k++
                System.arraycopy(part, k, part, 0, PACKET - k); partLen = PACKET - k
            }
        }
        if (!sawClock && sinceStart > GIVE_UP_BYTES) hopeless = true
    }

    private fun packet(offset: Long) {
        val b1 = part[1].toInt() and 0xff
        val pid = ((b1 and 0x1f) shl 8) or (part[2].toInt() and 0xff)
        val starts = b1 and 0x40 != 0
        val control = (part[3].toInt() shr 4) and 3
        var payload = 4
        var randomAccess = false
        if (control and 2 != 0) {
            val len = part[4].toInt() and 0xff
            payload = 5 + len
            if (len > 0) {
                val flags = part[5].toInt() and 0xff
                randomAccess = flags and 0x40 != 0
                if (flags and 0x10 != 0 && len >= 7) clock(pid, offset,
                    ((part[6].toLong() and 0xff) shl 25) or ((part[7].toLong() and 0xff) shl 17) or ((part[8].toLong() and 0xff) shl 9) or
                        ((part[9].toLong() and 0xff) shl 1) or ((part[10].toLong() and 0x80) shr 7))
            }
        }
        if (control and 1 == 0 || payload >= PACKET) return
        if (pid == 0) { if (pat.take(part, payload, starts)) pat.section?.let { s -> pmtPid = programme(s) } }
        else if (pid == pmtPid) pmt.take(part, payload, starts)
        // A picture that can be shown on its own: where playback can start at once.
        if (randomAccess && starts && sawClock && payload + 3 < PACKET && part[payload].toInt() == 0 && part[payload + 1].toInt() == 0 &&
            part[payload + 2].toInt() == 1 && (part[payload + 3].toInt() and 0xf0) == 0xe0) add(offset, true)
    }

    private fun clock(pid: Int, offset: Long, value: Long) {
        if (clockPid == -1) clockPid = pid
        if (pid != clockPid) return
        if (lastClock >= 0) {
            val step = (value - lastClock) and CLOCK_MASK
            // A jump (an advert spliced in, the provider starting over) counts as no time.
            if (step < MAX_STEP) { val t = step + spare; endMs += t / 90; spare = t % 90 }
        }
        lastClock = value; sawClock = true
        if (lastEntryMs < 0 || endMs - lastEntryMs >= ENTRY_MS) add(offset, false)
    }

    private fun add(offset: Long, key: Boolean) {
        if (n == times.size) {
            if (first > n / 2) {
                System.arraycopy(times, first, times, 0, n - first); System.arraycopy(offsets, first, offsets, 0, n - first); System.arraycopy(keys, first, keys, 0, n - first)
                n -= first; first = 0
            } else { times = times.copyOf(n * 2); offsets = offsets.copyOf(n * 2); keys = keys.copyOf(n * 2) }
        }
        times[n] = endMs; offsets[n] = offset; keys[n] = key; n++
        lastEntryMs = endMs
    }

    /** The oldest data went away: forgets the places before [offset]. */
    fun dropBefore(offset: Long) { while (first < n && offsets[first] < offset) first++ }

    val startMs: Long get() = if (first < n) times[first] else endMs

    /** The moment at [offset]. */
    fun timeAt(offset: Long): Long {
        var lo = first; var hi = n - 1; var best = -1
        while (lo <= hi) { val m = (lo + hi) / 2; if (offsets[m] <= offset) { best = m; lo = m + 1 } else hi = m - 1 }
        return if (best < 0) startMs else times[best]
    }

    /**
     * Where to start reading to play from [ms]: the last picture before it that can be shown on its own, or, in a stream
     * that doesn't mark them, the last place known before it. Null when nothing is kept.
     */
    fun offsetFor(ms: Long): Long? {
        if (first >= n) return null
        var lo = first; var hi = n - 1; var best = first
        while (lo <= hi) { val m = (lo + hi) / 2; if (times[m] <= ms) { best = m; lo = m + 1 } else hi = m - 1 }
        var k = best
        while (k >= first && times[best] - times[k] <= KEY_WITHIN_MS) { if (keys[k]) return offsets[k]; k-- }
        return offsets[best]
    }

    /** The first picture at or after [offset] that can be shown on its own ([marked]), or the first place known there; null: none yet. */
    fun placeFrom(offset: Long, marked: Boolean): Long? {
        var lo = first; var hi = n
        while (lo < hi) { val m = (lo + hi) / 2; if (offsets[m] < offset) lo = m + 1 else hi = m }
        while (lo < n) { if (!marked || keys[lo]) return offsets[lo]; lo++ }
        return null
    }

    /** The programme map's packet id from a programme association section. */
    private fun programme(s: ByteArray): Int {
        var i = 8
        while (i + 4 <= s.size - 4) {
            val number = ((s[i].toInt() and 0xff) shl 8) or (s[i + 1].toInt() and 0xff)
            val pid = ((s[i + 2].toInt() and 0x1f) shl 8) or (s[i + 3].toInt() and 0xff)
            if (number != 0) return pid
            i += 4
        }
        return -1
    }

    /** One table, kept as the packets it came in. */
    private class Table {
        var last = ByteArray(0); private set
        var section: ByteArray? = null; private set
        private var packets = ByteArray(0)
        private var data = ByteArray(0)
        private var need = -1

        fun reset() { packets = ByteArray(0); data = ByteArray(0); need = -1 }

        /** True when the table is complete. */
        fun take(p: ByteArray, payload: Int, starts: Boolean): Boolean {
            var from = payload
            if (starts) {
                from = payload + 1 + (p[payload].toInt() and 0xff)
                reset()
                if (from + 3 > PACKET) return false
                need = 3 + (((p[from + 1].toInt() and 0x0f) shl 8) or (p[from + 2].toInt() and 0xff))
            } else if (need < 0) return false
            packets += p
            data += p.copyOfRange(from, minOf(PACKET, from + need - data.size))
            if (data.size < need) return false
            last = packets; section = data; need = -1
            return true
        }
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47
        private const val CLOCK_MASK = (1L shl 33) - 1
        /** 10 s of the stream's clock. */
        private const val MAX_STEP = 900_000L
        private const val ENTRY_MS = 250L
        /** How far back from the asked moment a marked picture may be; pictures come every 1 to 10 s. */
        private const val KEY_WITHIN_MS = 12_000L
        private const val GIVE_UP_BYTES = 3L * 1024 * 1024
    }
}
