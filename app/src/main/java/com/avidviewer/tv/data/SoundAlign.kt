@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor

/**
 * Dec 17, 2026 (owner: some channels of one provider showed one picture and then waited for ever, on a Fire TV and a
 * Google TV Streamer alike, and played on an iPad). Their sound is stamped minutes away from their picture (one log:
 * "expected …254810333, got …000012333", about 4 minutes), so the player waits for sound that lines up with the
 * picture and it never comes; without the sound they played at once.
 *
 * MPEG-TS streams are read through [SoundAlign.Ex]: when a stream's first sound and first picture are more than
 * [GAP_US] apart, every sound sample is moved by that gap, so the sound starts with the picture. Streams whose sound
 * and picture line up (nearly all) are passed through untouched.
 */
object SoundAlign {
    /** A gap between the first sound and the first picture beyond this is a mistake in the stream, not a delay. */
    const val GAP_US = 3_000_000L
    /**
     * How many sound samples wait for the first picture before going on unmoved: about 14 s of AAC (Dec 17, 2026:
     * these channels send a full picture only every few seconds, and the wait was 2 s).
     */
    const val HOLD_MAX = 600

    /** The last gap applied to a stream's sound (µs) and how many times, for the playback log. */
    @Volatile var lastGapUs = 0L; private set
    /**
     * How much later the sound of a lined-up stream plays (µs; negative: earlier), set by the viewer for the playlist
     * playing (Dec 17, 2026). Only streams that were lined up are moved by it.
     */
    @Volatile var extraUs = 0L
    @Volatile var applied = 0; private set
    /**
     * Dec 17, 2026 (owner's log: Sound timing +30 s, then 1,000-1,500 frames dropped every 10 s and reconnects). Sound
     * played later means the player starts where that sound starts: the picture before it was skipped as late, which
     * left nothing buffered and the stream kept stalling. The picture before the moved sound is now left out here, and
     * the player waits for the picture that goes with the sound (as long as the delay). True while it waits.
     */
    @Volatile var waitingForPicture = false; private set
    /** How long the last stream waited for its picture (µs), for the playback log. */
    @Volatile var lastWaitUs = 0L; private set

    /** Extractors as [inner] makes them, with each MPEG-TS one wrapped. */
    /** Pictures the stream has sent (for the playback log: more than its frame rate means it's split oddly). */
    val picturesIn = java.util.concurrent.atomic.AtomicLong()

    /**
     * Dec 18, 2026 (owner's Google TV Streamer: choppy on every channel since the TS reading settings, 1,000-1,700
     * frames dropped every 10 s, more than the channels have; his Fire TVs were fine): the stream-reading settings
     * ([alt]) are used only for a stream that shows a picture but doesn't play ([useAlt]); others are read as before.
     */
    @Volatile var useAlt = false
    fun factory(plain: ExtractorsFactory, alt: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = (if (useAlt) alt else plain).createExtractors().map(::wrap).toTypedArray()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            (if (useAlt) alt else plain).createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()
    }
    fun factory(inner: ExtractorsFactory): ExtractorsFactory = factory(inner, inner)

    private fun wrap(e: Extractor): Extractor = if (e is TsExtractor) Ex(e) else e

    /** An MPEG-TS extractor whose sound is lined up with its picture. */
    class Ex(private val inner: Extractor) : Extractor {
        private var out: Out? = null
        override fun sniff(input: ExtractorInput) = inner.sniff(input)
        override fun init(output: ExtractorOutput) { out = Out(output); inner.init(out!!) }
        override fun read(input: ExtractorInput, seekPosition: PositionHolder) = inner.read(input, seekPosition)
        override fun seek(position: Long, timeUs: Long) { out?.reset(); inner.seek(position, timeUs) }
        override fun release() = inner.release()
        override fun getUnderlyingImplementation(): Extractor = inner
        /** The gap applied to the sound (µs), or null if not decided yet; for the log and tests. */
        val gapUs: Long? get() = out?.gap
    }

    /** Hands the tracks out, wrapping the sound ones; knows when the first picture came. */
    class Out(private val inner: ExtractorOutput) : ExtractorOutput {
        /** The first picture's time, or null until it comes. */
        var firstVideoUs: Long? = null; private set
        /** Whether the stream has a picture at all (known once the tracks are made). */
        private var hasVideo = false
        private var tracksEnded = false
        /** Moved by this much (µs); null until decided. */
        var gap: Long? = null; private set
        private val sounds = ArrayList<Sound>()

        fun reset() { firstVideoUs = null; gap = null; sounds.forEach { it.reset() }; videos.forEach { it.reset() }; steadied.values.forEach { it.reset() } }
        private val steadied = HashMap<Int, SteadyStamps>()
        private val videos = ArrayList<Video>()

        override fun track(id: Int, type: Int): TrackOutput {
            val made = inner.track(id, type)
            // Dec 24, 2026: stamps that stand still are filled in (SteadyStamps).
            val t = if (type == C.TRACK_TYPE_VIDEO || type == C.TRACK_TYPE_AUDIO) steadied.getOrPut(id) { SteadyStamps(made, type) } else made
            return when (type) {
                C.TRACK_TYPE_VIDEO -> { hasVideo = true; Video(t).also { videos.add(it) } }
                C.TRACK_TYPE_AUDIO -> Sound(t).also { sounds.add(it) }
                else -> t
            }
        }

        override fun endTracks() {
            tracksEnded = true
            inner.endTracks()
            // Sound only (radio): nothing to line up with.
            if (!hasVideo) decide(0L)
        }

        override fun seekMap(seekMap: SeekMap) = inner.seekMap(seekMap)

        /** The gap is known: every sound track lets its waiting samples go, moved. */
        internal fun decide(gapUs: Long) {
            if (gap != null) return
            val g = if (gapUs != 0L) gapUs + extraUs else 0L
            gap = g
            if (gapUs != 0L) { lastGapUs = gapUs; applied++ }
            sounds.forEach { it.release(g) }
            videos.forEach { it.flush() }
        }

        internal fun firstSound(): Long? = sounds.firstNotNullOfOrNull { it.firstUs }

        /**
         * The picture track. Until a picture is kept, its bytes wait here, so a picture before the moved sound can be
         * left out whole; from the first kept picture (a full one, at or after the moved sound) everything goes straight on.
         */
        private inner class Video(private val t: TrackOutput) : TrackOutput {
            private var passing = false
            private var pending = ByteArray(0)
            private var pendingLen = 0
            private var droppedUs = 0L
            /**
             * Pictures waiting (their bytes are in [pending], in order). Dec 18, 2026 (owner's Google TV: 1,000-7,000
             * frames dropped every 10 s with Sound timing set): when the picture came before the first sound, it went on
             * before the timing was known and the skip-ahead came back. Pictures now wait until it's known (at most 5 s
             * of picture or 600 of them, then they go on as they are).
             */
            private val held = ArrayList<LongArray>() // [timeUs, flags, size, end (in pending)]

            fun reset() { passing = false; pendingLen = 0; droppedUs = 0L; held.clear(); waitingForPicture = false }

            override fun format(format: Format) = t.format(format)

            private fun room(n: Int) {
                if (pendingLen + n > pending.size) pending = pending.copyOf(maxOf(pending.size * 2, pendingLen + n, 65_536))
            }

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                if (passing) return t.sampleData(input, length, allowEndOfInput, sampleDataPart)
                room(length)
                val n = input.read(pending, pendingLen, length)
                if (n == C.RESULT_END_OF_INPUT) { if (allowEndOfInput) return n else throw java.io.EOFException() }
                pendingLen += n
                return n
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                if (passing) { t.sampleData(data, length, sampleDataPart); return }
                room(length)
                data.readBytes(pending, pendingLen, length)
                pendingLen += length
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                picturesIn.incrementAndGet()
                if (firstVideoUs == null) {
                    firstVideoUs = timeUs
                    // The first sound with the first picture. Dec 17, 2026: the stamps tell nothing (402 s, 254 s); what's
                    // left is set by the viewer for the channel (Picture & sound › Sound timing, [extraUs]).
                    val a = firstSound()
                    if (a != null) decide(if (kotlin.math.abs(timeUs - a) > GAP_US) timeUs - a else 0L)
                }
                if (passing) { t.sampleMetadata(timeUs, flags, size, offset, cryptoData); return }
                // Where it ends in what's waiting (the bytes after it belong to the next one); Dec 18, 2026: kept as a place,
                // since the TS reader's pictures aren't always back to back (beta 9 stopped every channel).
                held.add(longArrayOf(timeUs, flags.toLong(), size.toLong(), (pendingLen - offset).toLong()))
                // No sound track, or none heard within 5 s of picture: nothing to wait for.
                if (gap == null && (sounds.isEmpty() || held.size >= HOLD_MAX || timeUs - (firstVideoUs ?: timeUs) > 5_000_000L)) decide(0L)
                else flush()
            }

            /** Leaves out the pictures before the moved sound, and lets the rest go once one is kept. */
            fun flush() {
                if (passing || held.isEmpty()) return
                val g = gap ?: return
                val a = firstSound()
                val soundStarts = if (g != 0L && a != null) a + g else null
                while (held.isNotEmpty()) {
                    val (timeUs, flags, size) = held[0].let { Triple(it[0], it[1].toInt(), it[2].toInt()) }
                    val before = soundStarts != null && timeUs < soundStarts + 120_000_000L &&
                        (timeUs < soundStarts || flags and C.BUFFER_FLAG_KEY_FRAME == 0)
                    if (!before) break
                    if (!waitingForPicture) waitingForPicture = true
                    droppedUs = timeUs - (firstVideoUs ?: timeUs)
                    // Left out with everything before it.
                    val end = held[0][3].toInt()
                    System.arraycopy(pending, end, pending, 0, pendingLen - end)
                    pendingLen -= end
                    held.removeAt(0)
                    for (h in held) h[3] -= end.toLong()
                }
                if (held.isEmpty()) return
                if (waitingForPicture) { lastWaitUs = droppedUs; waitingForPicture = false }
                passing = true
                t.sampleData(ParsableByteArray(pending.copyOf(pendingLen)), pendingLen, TrackOutput.SAMPLE_DATA_PART_MAIN)
                // Each waiting picture ends this many bytes before the end of what was written.
                for (h in held) t.sampleMetadata(h[0], h[1].toInt(), h[2].toInt(), pendingLen - h[3].toInt(), null)
                held.clear(); pendingLen = 0; pending = ByteArray(0)
            }
        }

        /**
         * A sound track. Until the gap is known its samples' details wait (their bytes go straight on), then go on
         * in order, moved; a sample's place in the bytes is kept by counting what was written since.
         */
        inner class Sound(private val t: TrackOutput) : TrackOutput {
            var firstUs: Long? = null; private set
            var lastUs: Long? = null; private set
            private var written = 0L
            private val held = ArrayList<Held>()

            fun reset() { firstUs = null; lastUs = null; held.clear() }

            override fun format(format: Format) = t.format(format)

            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val n = t.sampleData(input, length, allowEndOfInput, sampleDataPart)
                if (n > 0) written += n
                return n
            }

            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                t.sampleData(data, length, sampleDataPart)
                written += length
            }

            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                lastUs = timeUs
                if (firstUs == null) {
                    firstUs = timeUs
                    // The picture came first: decided now.
                    firstVideoUs?.let { v -> decide(if (kotlin.math.abs(v - timeUs) > GAP_US) v - timeUs else 0L) }
                }
                val g = gap
                if (g != null && held.isEmpty()) { t.sampleMetadata(timeUs + g, flags, size, offset, cryptoData); return }
                held.add(Held(timeUs, flags, size, offset, written, cryptoData))
                // No picture yet after a good while: go on unmoved.
                if (held.size >= HOLD_MAX) decide(0L)
            }

            internal fun release(gapUs: Long) {
                for (h in held) t.sampleMetadata(h.timeUs + gapUs, h.flags, h.size, h.offset + (written - h.writtenAt).toInt(), h.crypto)
                held.clear()
            }
        }

        private class Held(val timeUs: Long, val flags: Int, val size: Int, val offset: Int, val writtenAt: Long, val crypto: TrackOutput.CryptoData?)
    }
}
