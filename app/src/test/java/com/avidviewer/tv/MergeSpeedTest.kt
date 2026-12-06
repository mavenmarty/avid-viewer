package com.avidviewer.tv

import com.avidviewer.tv.data.Channel
import com.avidviewer.tv.data.ChannelMerge
import com.avidviewer.tv.data.OneLive
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dec 3, 2026 (crash AVR-ea0d75ae): combining 20,000 channels built its patterns again for every channel and froze a
 * Google TV Streamer for over 10 s. Built once, the same work takes a fraction of that.
 */
class MergeSpeedTest {
    private val groups = listOf("🇺🇸 TV Guide (USA)", "UK| Sports ᴳᴬᴺᴶᴬ", "📺 NBC Network (Local Affiliates)", "🥏 DirecTV", "World Sports ᴼᴺ ᴬᴵᴿ")
    private val names = listOf("ESPN", "ESPN (720p)", "US: ESPN 2 FHD 1080", "BBC News ᴿᴬᵂ", "NBC 4 (WRC) LEESBURG (H) ᴿᴬᵂ", "Sky Sports Main Event UHD", "Cbs News Boston", "CNN HD", "Fox News 4", "TNT Sports 5")
    private fun list(n: Int) = List(n) { i -> Channel("p:$i", names[i % names.size] + " " + (i / names.size), groups[i % groups.size], null, "http://x/$i.ts", null) }

    @Test
    fun combiningTwentyThousandChannelsIsQuick() {
        val chs = list(20_000)
        ChannelMerge.merge(chs.take(500), false) // warm up
        val t = System.nanoTime()
        ChannelMerge.merge(chs, false)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("combining took $ms ms", ms < 4_000)
    }

    @Test
    fun oneLiveOverTwentyThousandChannelsIsQuick() {
        val chs = list(20_000)
        OneLive.build(listOf(chs.take(500)), listOf("Live A"), uhd = false)
        val t = System.nanoTime()
        OneLive.build(listOf(chs), listOf("Live A"), uhd = false)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("One Live took $ms ms", ms < 8_000)
    }
}
