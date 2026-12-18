package com.avidviewer.tv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.avidviewer.tv.data.SoundAlign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 17, 2026: sound stamped minutes away from the picture is lined up with it; normal streams are untouched. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SoundAlignTest {
    private class Rec : TrackOutput {
        val samples = ArrayList<Pair<Long, Int>>() // time, offset
        var written = 0
        override fun format(format: Format) {}
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int { written += length; return length }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { written += length }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { samples.add(timeUs to offset) }
    }

    private class Outs : ExtractorOutput {
        val tracks = HashMap<Int, Rec>()
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Rec() }
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) {}
    }

    /**
     * Dec 18, 2026 (beta 9: every channel stopped with ERROR_CODE_IO_UNSPECIFIED on the Google TV): real MPEG-TS
     * files go through the TS reader and SoundAlign, both ways of reading; each sample's bytes must have been written,
     * in order, as the player's sample queue requires.
     */
    private class Strict : TrackOutput {
        var written = 0L; var lastEnd = 0L; var count = 0
        override fun format(format: Format) {}
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val b = ByteArray(length); val n = input.read(b, 0, length); if (n > 0) written += n; return n
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length); written += length }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val start = written - offset - size
            assertTrue("sample $count starts at $start, before the last one ended ($lastEnd) or before 0", start >= lastEnd && start >= 0)
            lastEnd = start + size; count++
        }
    }

    private fun readAll(name: String, flags: Int, extraUs: Long = 0): Map<Int, Strict> {
        SoundAlign.extraUs = extraUs
        try {
            val bytes = javaClass.getResourceAsStream("/ts/$name")!!.readBytes()
            val tracks = HashMap<Int, Strict>()
            val raw = object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Strict() }
                override fun endTracks() {}
                override fun seekMap(seekMap: SeekMap) {}
            }
            val ts = androidx.media3.extractor.ts.TsExtractor(androidx.media3.extractor.ts.TsExtractor.MODE_SINGLE_PMT,
                androidx.media3.common.util.TimestampAdjuster(0), androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory(flags))
            val ex = SoundAlign.Ex(ts)
            ex.init(raw)
            val src = androidx.media3.datasource.ByteArrayDataSource(bytes)
            src.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("test://ts")))
            val input = androidx.media3.extractor.DefaultExtractorInput(src, 0, C.LENGTH_UNSET.toLong())
            val pos = androidx.media3.extractor.PositionHolder()
            var r = 0
            while (r != androidx.media3.extractor.Extractor.RESULT_END_OF_INPUT) {
                r = ex.read(input, pos)
                assertTrue("no seeking in a live stream", r != androidx.media3.extractor.Extractor.RESULT_SEEK)
            }
            return tracks
        } finally { SoundAlign.extraUs = 0 }
    }

    @Test
    fun realStreamsGoThroughBothWaysOfReading() {
        val iptv = androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
            androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        for (f in listOf("sample_h264.ts", "sample_h264_no_access_unit_delimiters.ts", "sample_h264_mpeg_audio.ts", "bbb_2500ms.ts"))
            for (flags in listOf(0, iptv)) for (extra in listOf(0L, 1_000_000L)) {
                val t = readAll(f, flags, extra)
                assertTrue("$f flags=$flags: samples came out", t.values.sumOf { it.count } > 0)
            }
    }

    private fun TrackOutput.sample(timeUs: Long, size: Int = 10) { sampleData(ParsableByteArray(size), size); sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, size, 0, null) }

    @Test
    fun soundFourMinutesAwayFromThePictureIsLinedUp() {
        val raw = Outs()
        val out = SoundAlign.Out(raw)
        val v = out.track(1, C.TRACK_TYPE_VIDEO)
        val a = out.track(2, C.TRACK_TYPE_AUDIO)
        out.endTracks()
        // Sound first, 254 s after the picture's clock; held until the picture comes.
        a.sample(254_000_000); a.sample(254_021_000)
        assertEquals(0, raw.tracks[2]!!.samples.size)
        v.sample(0)
        a.sample(254_042_000)
        assertEquals(-254_000_000L, out.gap)
        assertEquals(listOf(0L, 21_000L, 42_000L), raw.tracks[2]!!.samples.map { it.first })
        // A held sample's place in the bytes: the bytes written after it are counted.
        assertEquals(listOf(10, 0, 0), raw.tracks[2]!!.samples.map { it.second })
        assertEquals(listOf(0L), raw.tracks[1]!!.samples.map { it.first })
    }

    @Test
    fun theViewersSoundTimingMovesLinedUpSoundOnly() {
        // Dec 17, 2026 (owner: sound 20-25 s ahead after lining up): the viewer's setting moves the sound later.
        SoundAlign.extraUs = 22_000_000
        try {
            val raw = Outs()
            val out = SoundAlign.Out(raw)
            val v = out.track(1, C.TRACK_TYPE_VIDEO)
            val a = out.track(2, C.TRACK_TYPE_AUDIO)
            out.endTracks()
            v.sample(0); a.sample(402_000_000)
            assertEquals(22_000_000L, raw.tracks[2]!!.samples.single().first)
            // A stream that lines up by itself isn't moved.
            val raw2 = Outs()
            val out2 = SoundAlign.Out(raw2)
            val v2 = out2.track(1, C.TRACK_TYPE_VIDEO)
            val a2 = out2.track(2, C.TRACK_TYPE_AUDIO)
            out2.endTracks()
            v2.sample(1_000_000); a2.sample(1_300_000)
            assertEquals(1_300_000L, raw2.tracks[2]!!.samples.single().first)
        } finally { SoundAlign.extraUs = 0 }
    }

    @Test
    fun picturesBeforeTheFirstSoundWaitForTheTiming() {
        // Dec 18, 2026 (owner's Google TV: thousands of frames dropped with Sound timing): the picture came first.
        SoundAlign.extraUs = 22_000_000
        try {
            val raw = Outs()
            val out = SoundAlign.Out(raw)
            val v = out.track(1, C.TRACK_TYPE_VIDEO)
            val a = out.track(2, C.TRACK_TYPE_AUDIO)
            out.endTracks()
            fun pic(t: Long) { v.sampleData(ParsableByteArray(5), 5); v.sampleMetadata(t, if (t % 4_000_000L == 0L) C.BUFFER_FLAG_KEY_FRAME else 0, 5, 0, null) }
            for (t in 0L..3_000_000L step 500_000L) pic(t)
            assertTrue("nothing goes on before the timing is known", raw.tracks[1]?.samples.isNullOrEmpty())
            a.sample(402_000_000)
            for (t in 3_500_000L..30_000_000L step 500_000L) pic(t)
            val kept = raw.tracks[1]!!.samples.map { it.first }
            assertEquals(24_000_000L, kept.first())
            assertEquals(5 * kept.size, raw.tracks[1]!!.written)
            // Without a sound track, pictures aren't held.
            val raw2 = Outs(); val out2 = SoundAlign.Out(raw2)
            val v2 = out2.track(1, C.TRACK_TYPE_VIDEO); out2.endTracks()
            v2.sample(0)
            assertEquals(1, raw2.tracks[1]!!.samples.size)
        } finally { SoundAlign.extraUs = 0 }
    }

    @Test
    fun withSoundPlayedLaterThePictureBeforeItIsLeftOutWhole() {
        // Dec 17, 2026 (owner's log: +30 s, then 1,000-1,500 frames dropped every 10 s): the picture starts with the sound.
        SoundAlign.extraUs = 22_000_000
        try {
            val raw = Outs()
            val out = SoundAlign.Out(raw)
            val v = out.track(1, C.TRACK_TYPE_VIDEO)
            val a = out.track(2, C.TRACK_TYPE_AUDIO)
            out.endTracks()
            a.sample(402_000_000)
            for (sec in 0..30) {
                val t = sec * 1_000_000L
                v.sampleData(ParsableByteArray(7), 7)
                v.sampleMetadata(t, if (sec % 4 == 0) C.BUFFER_FLAG_KEY_FRAME else 0, 7, 0, null)
                if (sec < 24) assertEquals("waiting for the picture at $sec s", true, SoundAlign.waitingForPicture)
            }
            val kept = raw.tracks[1]!!.samples.map { it.first }
            assertEquals("starts at the first full picture after the moved sound", 24_000_000L, kept.first())
            assertEquals((24..30).map { it * 1_000_000L }, kept)
            assertEquals("only the kept pictures' bytes went on", 7 * 7, raw.tracks[1]!!.written)
            assertEquals(false, SoundAlign.waitingForPicture)
            assertEquals(22_000_000L, raw.tracks[2]!!.samples.single().first)
        } finally { SoundAlign.extraUs = 0 }
    }

    @Test
    fun soundThatLinesUpIsLeftAlone() {
        val raw = Outs()
        val out = SoundAlign.Out(raw)
        val v = out.track(1, C.TRACK_TYPE_VIDEO)
        val a = out.track(2, C.TRACK_TYPE_AUDIO)
        out.endTracks()
        v.sample(1_000_000); a.sample(1_400_000); a.sample(1_421_000)
        assertEquals(0L, out.gap)
        assertEquals(listOf(1_400_000L, 1_421_000L), raw.tracks[2]!!.samples.map { it.first })
    }

    @Test
    fun soundOnlyStreamsAreLeftAlone() {
        val raw = Outs()
        val out = SoundAlign.Out(raw)
        val a = out.track(2, C.TRACK_TYPE_AUDIO)
        out.endTracks()
        a.sample(500_000_000)
        assertEquals(listOf(500_000_000L), raw.tracks[2]!!.samples.map { it.first })
    }
}
