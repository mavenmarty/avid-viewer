@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv.data

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput

/**
 * Keeps time when a stream's own time stamps stand still. Dec 24, 2026 (owner's Fire TV Stick, a live channel after its
 * provider had stalled): each sound frame was stamped 1/90,000 s after the one before instead of 21 ms, the picture
 * likewise. The player raced through the picture, its clock (which follows the sound) stood still, and after 4 s the
 * channel went on without sound. It's what a provider's re-streaming does while its source has jumped back in time.
 *
 * While the stamps stand still, each frame is placed one usual frame length after the last, and when they move again
 * they're moved by what was made up, so sound and picture stay together. Everything else is passed on untouched.
 */
class SteadyStamps(private val t: TrackOutput, type: Int) : TrackOutput {
    private val video = type == C.TRACK_TYPE_VIDEO
    /** Frames in a row without progress before it counts; a doubled stamp now and then is normal. */
    private val enough = if (video) 8 else 5

    private var previous = C.TIME_UNSET
    private var highest = C.TIME_UNSET
    /** Added to the stream's stamps since they last stood still. */
    private var offset = 0L
    /** Frames since the stamps stopped moving, and where they stopped (as passed on). */
    private var still = 0
    private var stoppedAt = 0L
    /** The usual length of a frame (µs), measured over [MEASURE] frames; 0: not known yet. */
    private var frame = 0.0
    private var measured = 0
    private var measureFrom = 0L

    fun reset() { previous = C.TIME_UNSET; highest = C.TIME_UNSET; offset = 0L; still = 0; measured = 0 }

    override fun format(format: Format) = t.format(format)
    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = t.sampleData(input, length, allowEndOfInput, sampleDataPart)
    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = t.sampleData(data, length, sampleDataPart)
    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) =
        t.sampleMetadata(steady(timeUs), flags, size, offset, cryptoData)

    internal fun steady(raw: Long): Long {
        if (previous == C.TIME_UNSET) { previous = raw; highest = raw; measureFrom = raw; return raw }
        // Pictures aren't sent in the order they're shown, so theirs are compared with the one before; several sound
        // frames can share one stamp of the stream, so theirs with the latest so far.
        val stands = if (video) kotlin.math.abs(raw - previous) < STILL_US else raw < highest + STILL_US && raw > highest - BACK_US
        previous = raw
        if (stands) {
            if (still == 0) stoppedAt = highest + offset
            still++
            highest = maxOf(highest, raw)
            val length = if (frame > 0) frame else if (video) lastPicture else 0.0
            if (still < enough || length <= 0) return raw + offset
            if (still == enough) times.incrementAndGet()
            return stoppedAt + (still * length).toLong()
        }
        if (still >= enough) {
            val length = if (frame > 0) frame else if (video) lastPicture else 0.0
            // Moving again: this frame comes one frame after the last one placed, and the rest follow it.
            if (length > 0) offset = stoppedAt + ((still + 1) * length).toLong() - raw
            measured = 0; highest = raw; measureFrom = raw
        }
        still = 0
        // A jump (an advert spliced in): measured from there again.
        if (raw < highest - JUMP_US || raw > highest + JUMP_US) { highest = raw; measureFrom = raw; measured = 0 }
        highest = maxOf(highest, raw)
        if (++measured == MEASURE) {
            val length = (highest - measureFrom).toDouble() / MEASURE
            if (length in 2_000.0..200_000.0) { frame = length; if (video) lastPicture = length }
            measured = 0; measureFrom = highest
        }
        return raw + offset
    }

    companion object {
        /** How often stamps stood still since the app started, for the playback log. */
        val times = java.util.concurrent.atomic.AtomicInteger()
        /** The picture length measured last: for a stream opened where its stamps already stand still. */
        @Volatile private var lastPicture = 0.0
        /** No two frames are this close (240 pictures a second are 4 ms apart). */
        private const val STILL_US = 1_000L
        private const val BACK_US = 200_000L
        private const val JUMP_US = 1_000_000L
        private const val MEASURE = 60
    }
}
