package com.avidviewer.tv

import com.avidviewer.tv.data.Channel
import com.avidviewer.tv.data.OneLive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Nov 29, 2026: shared channel maps (they use org.json, so this runs with Robolectric). */
@RunWith(RobolectricTestRunner::class)
class OneLiveMapTest {
    private var n = 0
    private fun ch(g: String, name: String) = Channel("k:${n++}", name, g, null, "http://x/$n.ts", null)
    private val first = listOf(
        ch("🇺🇸 TV Guide (USA)", "ESPN"), ch("🇺🇸 TV Guide (USA)", "ESPN (Backup)"), ch("🥏 DirecTV", "Espn"), ch("🏈 Sport Networks", "ESPN (720p)"),
        ch("🇺🇸 TV Guide (USA)", "A&E"), ch("🥏 DirecTV", "A&e"), ch("📺 ABC Network (Local Affiliates)", "ABC (WDAY) FARGO ND"),
        ch("🇨🇦 TV Guide (Canada)", "A&E"), ch("🇺🇸 TV Guide (USA)", "Big Ten Network"), ch("🏈 NFL Sunday Ticket", "NFL 01: Bears @ Packers"),
        ch("📰 News Networks", "CNN"), ch("🧸 Kids Channels", "Cartoon Network"), ch("24/7 Channels", "24/7 | Friends"),
    )

    /**
     * Nov 29, 2026: a shared map built with the rules gives the same guide as the rules, without running them; the
     * admin's fixes apply; channels the map doesn't have (new ones, event slots) still go by the rules.
     */
    @Test
    fun aSharedMapPlacesChannelsLikeTheRulesAndTakesTheAdminsFixes() {
        val map = OneLive.mapOf(first, uhd = false)
        val text = org.json.JSONObject().put("id", "map_x").put("rev", 7).put("overrides", org.json.JSONObject().put("cat", org.json.JSONObject().put(first[4].key.substringAfter(':'), "Movies"))).put("map", map).toString()
        val m = OneLive.ChannelMap.parse(text)!!
        val plain = OneLive.build(listOf(first), listOf("8K Live"), uhd = false)
        val mapped = OneLive.build(listOf(first), listOf("8K Live"), uhd = false, maps = mapOf("k" to m))
        fun groupsOf(r: OneLive.Result) = r.channels.associate { (r.shownAs[it.key] ?: it.key) to it.group }
        val a = groupsOf(plain); val b = groupsOf(mapped)
        // Same channels shown, same copies, same categories, except the fixed one.
        assertEquals(plain.channels.map { it.key }.toSet(), mapped.channels.map { it.key }.toSet())
        assertEquals(plain.versions.mapValues { it.value.map { v -> v.key } }, mapped.versions.mapValues { it.value.map { v -> v.key } })
        for ((k, g) in a) if (k != first[4].key) assertEquals(k, g, b[k])
        assertEquals("the admin's fix", "Movies", mapped.channels.first { it.key == (mapped.shownAs[first[4].key] ?: first[4].key) }.group)
        // A channel added since the map was built goes by the rules.
        val added = Channel("k:new1", "CNN International", "📰 News", null, "http://x/new.ts", null)
        val more = OneLive.build(listOf(first + added), listOf("8K Live"), uhd = false, maps = mapOf("k" to m))
        assertEquals(OneLive.NEWS, more.channels.first { it.key == "k:new1" || more.shownAs["k:new1"] == it.key }.group)
    }
}
