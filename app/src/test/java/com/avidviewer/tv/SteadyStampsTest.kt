package com.avidviewer.tv

import androidx.media3.common.C
import androidx.media3.extractor.DiscardingTrackOutput
import com.avidviewer.tv.data.SteadyStamps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Dec 24, 2026: a live channel whose stamps moved 1/90,000 s a frame raced through its picture and lost its sound. */
@RunWith(RobolectricTestRunner::class)
class SteadyStampsTest {
    private fun of(type: Int) = SteadyStamps(DiscardingTrackOutput(), type)
    private val sound = 1024 * 1_000_000.0 / 48_000
    private val picture = 1_000_000.0 / 60

    /** [good] frames, [bad] a tick apart, then good again from there. */
    private fun raw(length: Double, good: Int, bad: Int, after: Int): List<Long> {
        val a = List(good) { (it * length).toLong() }
        val b = List(bad) { a.last() + ((it + 1) * 100 / 9.0).toLong() }
        return a + b + List(after) { b.last() + ((it + 1) * length).toLong() }
    }

    @Test fun `sound and picture keep time together while the stamps stand still, and after`() {
        // 5 s good, 20 s standing still, 5 s good.
        val s = of(C.TRACK_TYPE_AUDIO).let { t -> raw(sound, 235, 938, 235).map(t::steady) }
        val p = of(C.TRACK_TYPE_VIDEO).let { t -> raw(picture, 300, 1_200, 300).map(t::steady) }
        for (i in 240 until s.size) assertEquals("sound $i", i * sound, s[i].toDouble(), 40_000.0)
        for (i in 308 until p.size) assertEquals("picture $i", i * picture, p[i].toDouble(), 40_000.0)
        for (i in 241 until s.size) assertTrue("no jumps", s[i] - s[i - 1] in 15_000..45_000)
    }

    @Test fun `several sound frames to a stamp`() {
        val t = of(C.TRACK_TYPE_AUDIO)
        val raw = List(240) { (it * sound).toLong() } + List(600) { ((239 + it % 3) * sound).toLong() + it / 3 * 11 }
        val out = raw.map(t::steady)
        for (i in 250 until out.size) assertEquals("$i", i * sound, out[i].toDouble(), 80_000.0)
    }

    @Test fun `ordinary streams are passed on untouched`() {
        // Pictures out of order (shown I B B P), a doubled stamp now and then, two fields to a stamp, an advert's jump.
        val order = listOf(3, 1, 2)
        val frames = List(600) { ((it / 3 * 3 + order[it % 3]) * picture).toLong() }
        val doubled = List(600) { ((it - it / 50) * sound).toLong() }
        val fields = List(600) { (it / 2 * 2 * picture).toLong() }
        val jump = List(300) { (it * sound).toLong() } + List(300) { 90_000_000L + (it * sound).toLong() } + List(300) { 5_000_000L + (it * sound).toLong() }
        for ((what, raw, type) in listOf(Triple("order", frames, C.TRACK_TYPE_VIDEO), Triple("doubled", doubled, C.TRACK_TYPE_AUDIO),
            Triple("fields", fields, C.TRACK_TYPE_VIDEO), Triple("jump", jump, C.TRACK_TYPE_AUDIO))) {
            val t = of(type)
            assertEquals(what, raw, raw.map(t::steady))
        }
    }
}
