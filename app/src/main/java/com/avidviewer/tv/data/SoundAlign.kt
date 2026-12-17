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

    /** Extractors as [inner] makes them, with each MPEG-TS one wrapped. */
    fun factory(inner: ExtractorsFactory): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = inner.createExtractors().map(::wrap).toTypedArray()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            inner.createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()
    }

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

        fun reset() { firstVideoUs = null; gap = null; sounds.forEach { it.reset() } }

        override fun track(id: Int, type: Int): TrackOutput {
            val t = inner.track(id, type)
            return when (type) {
                C.TRACK_TYPE_VIDEO -> { hasVideo = true; Video(t) }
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
        }

        internal fun firstSound(): Long? = sounds.firstNotNullOfOrNull { it.firstUs }

        private inner class Video(private val t: TrackOutput) : TrackOutput by t {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                if (firstVideoUs == null) {
                    firstVideoUs = timeUs
                    // The first sound with the first picture. Dec 17, 2026: the stamps tell nothing (402 s, 254 s), and
                    // on one provider this left the sound 20-25 s ahead on every channel alike: the viewer sets that
                    // once (Picture & sound › Sound timing, [extraUs]).
                    val a = firstSound()
                    if (a != null) decide(if (kotlin.math.abs(timeUs - a) > GAP_US) timeUs - a else 0L)
                }
                t.sampleMetadata(timeUs, flags, size, offset, cryptoData)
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
