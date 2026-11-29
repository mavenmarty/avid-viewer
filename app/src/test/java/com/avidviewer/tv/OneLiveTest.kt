package com.avidviewer.tv

import com.avidviewer.tv.data.Channel
import com.avidviewer.tv.data.OneLive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One Live TV with names from real playlists (Nov 28, 2026): each channel once in the whole guide, in Avid Viewer's
 * common categories; the first playlist's copy plays first.
 */
class OneLiveTest {
    private var n = 0
    private fun ch(p: String, g: String, name: String, epg: String? = null) = Channel("$p:${n++}", name, g, null, "http://x/$n.ts", epg)

    private val first = listOf(
        ch("k", "🇺🇸 TV Guide (USA)", "### LOCAL NETWORKS ###"), ch("k", "🇺🇸 TV Guide (USA)", "NBC [Chicago] 1080p"),
        ch("k", "🇺🇸 TV Guide (USA)", "NBC [Scranton] 1080p"), ch("k", "🇺🇸 TV Guide (USA)", "ESPN"), ch("k", "🇺🇸 TV Guide (USA)", "ESPN (Backup)"),
        ch("k", "🇺🇸 TV Guide (USA)", "ESPN 2"), ch("k", "🇺🇸 TV Guide (USA)", "ESPN U"), ch("k", "🇺🇸 TV Guide (USA)", "Big Ten Network"),
        ch("k", "🇺🇸 TV Guide (USA)", "A&E"), ch("k", "🇨🇦 TV Guide (Canada)", "A&E"), ch("k", "🇦🇺 TV Guide (Australia)", "ESPN"),
        ch("k", "📺 NBC Network (Local Affiliates)", "NBC 11 (KVLY) FARGO (H) ᴿᴬᵂ"), ch("k", "📺 ABC Network (Local Affiliates)", "ABC (WDAY) FARGO ND"),
        ch("k", "🥏 DirecTV", "Espn"), ch("k", "🥏 DirecTV", "Espnu"), ch("k", "🥏 DirecTV", "A&e"), ch("k", "🥏 DirecTV", "Big Ten Network Alternate"),
        ch("k", "🌀 Sling TV", "Btn"), ch("k", "🌀 Sling TV", "Espn 2"), ch("k", "🏈 Sport Networks", "ESPN (720p)"),
        ch("k", "📺 Prime Channels", "Storage Wars By A&e"), ch("k", "🏈 NFL Sunday Ticket", "Monday Night Football [ESPN]"),
        ch("k", "UK| ESPN+ PPV", "UK: ESPN PLUS 01 PPV"), ch("k", "US| LATIN UNIMAS ᴿᴬᵂ ⁶⁰ᶠᵖˢ", "CA: LOS ANGELES: UNIMÁS 46 KFTR-DT ᴿᴬᵂ"),
        ch("k", "Canada ᴳᴬᴺᴶᴬ", "A&E"), ch("k", "🥏 DirecTV", "Espn Deportes"), ch("k", "🏈 Sport Networks", "ESPN News (720p)"),
        ch("k", "📰 News", "CNN"), ch("k", "🧸 Kids", "Cartoon Network"),
    )
    private val second = listOf(
        ch("b", "US | Entertainment", "US A&E"), ch("b", "US | Entertainment", "US ESPN"), ch("b", "US | Sports", "US ESPN 2 (HD)"),
        ch("b", "US | Sports", "US Big Ten Network"), ch("b", "US | ABC", "US ABC 6 (WDAY) Fargo"), ch("b", "US | NBC", "US NBC (KVLY) Fargo, ND"),
        ch("b", "US | Entertainment", "US ABC (WDAY - Fargo)"), ch("b", "CA | Sports", "CA BIG TEN"), ch("b", "LIVE | PPV Events", "DAZN PPV FHD"),
        ch("b", "US | Sports", "US BTN"), ch("b", "AF | Canal+", "AF | BTN RWANDA"),
    )
    private val third = listOf(
        ch("m", "AM | USA | ENTERTAINMENT", "##### ENTERTAINMENT #####"), ch("m", "AM | USA | ENTERTAINMENT", "US - A&E EAST HD ◉"),
        ch("m", "AM | USA | ENTERTAINMENT", "US - A&E WEST HD"), ch("m", "AM | USA | NEWS", "US - CNN HD"),
    )
    private val r = OneLive.build(listOf(first, second, third), listOf("8K Live", "B1G", "Marcos"), uhd = false)
    private val dump = r.channels.joinToString("\n") { c -> "${c.group} | ${c.name} [${c.key}]" + (r.versions[c.key]?.drop(1)?.joinToString(", ", "  + ") { "${it.name} [${it.key}]" } ?: "") }
    private val inputs = first + second + third
    /** The channel shown for the input channel called [name] in playlist [pid] (itself, or the copy it's shown as). */
    private fun shown(name: String, pid: String = "k"): Channel {
        val c = inputs.firstOrNull { it.name == name && it.key.startsWith("$pid:") } ?: error("no input $name")
        val k = r.shownAs[c.key] ?: c.key
        return r.channels.firstOrNull { it.key == k } ?: error("$name not shown\n$dump")
    }
    private fun same(vararg names: Pair<String, String>) = names.map { (p, n) -> shown(n, p).key }.distinct().size == 1
    private fun copies(name: String, pid: String = "k") = r.versions[shown(name, pid).key].orEmpty().map { it.name }.toSet()

    @Test
    fun aChannelShowsOnceInTheWholeGuideWithItsCopiesBehindIt() {
        // ESPN from four 8K categories and B1G: one channel; 8K's copies first (best quality first), then B1G's.
        assertTrue(dump, same("k" to "ESPN", "k" to "ESPN (Backup)", "k" to "Espn", "k" to "ESPN (720p)", "b" to "US ESPN"))
        val espn = r.versions[shown("ESPN").key]!!
        assertEquals(dump, listOf("k", "k", "k", "k", "b"), espn.map { it.key.substringBefore(':') })
        assertEquals(dump, "ESPN (720p)", espn.first().name)
        assertEquals(dump, OneLive.SPORTS, shown("ESPN").group)
        assertTrue(dump, same("k" to "ESPN 2", "k" to "Espn 2", "b" to "US ESPN 2 (HD)"))
        assertTrue(dump, same("k" to "ESPN U", "k" to "Espnu"))
        assertTrue(dump, same("k" to "Big Ten Network", "b" to "US Big Ten Network"))
        assertTrue(dump, same("k" to "Btn", "b" to "US BTN"))
        // A&E: the East feed joins, the West feed doesn't; Canada's are apart.
        assertTrue(dump, same("k" to "A&E", "k" to "A&e", "b" to "US A&E", "m" to "US - A&E EAST HD ◉"))
        assertEquals(dump, OneLive.ENTERTAINMENT, shown("A&E").group)
        assertTrue(dump, shown("US - A&E WEST HD", "m").key != shown("A&E").key)
        assertEquals(dump, "Canada", r.channels.first { it.key == r.shownAs[first[9].key] ?: first[9].key }.group)
        assertEquals(dump, r.shownAs[first[9].key] ?: first[9].key, r.shownAs[first[24].key] ?: first[24].key)
        assertEquals(dump, "Australia", r.channels.first { it.key == first[10].key }.group)
        assertTrue(dump, same("k" to "CNN", "m" to "US - CNN HD"))
        assertEquals(dump, OneLive.NEWS, shown("CNN").group)
        assertEquals(dump, OneLive.KIDS, shown("Cartoon Network").group)
    }

    @Test
    fun localStationsJoinByCallSignAndStayApartOtherwise() {
        assertTrue(dump, same("k" to "ABC (WDAY) FARGO ND", "b" to "US ABC 6 (WDAY) Fargo", "b" to "US ABC (WDAY - Fargo)"))
        assertTrue(dump, same("k" to "NBC 11 (KVLY) FARGO (H) ᴿᴬᵂ", "b" to "US NBC (KVLY) Fargo, ND"))
        assertTrue(dump, shown("ABC (WDAY) FARGO ND").key != shown("NBC 11 (KVLY) FARGO (H) ᴿᴬᵂ").key)
        assertEquals(dump, OneLive.LOCALS, shown("ABC (WDAY) FARGO ND").group)
        assertEquals(dump, OneLive.LOCALS, shown("NBC [Chicago] 1080p").group)
        assertTrue(dump, shown("NBC [Scranton] 1080p").key != shown("NBC [Chicago] 1080p").key)
        // A California station in a US category stays a US local, not Canada.
        assertEquals(dump, OneLive.LOCALS, shown("CA: LOS ANGELES: UNIMÁS 46 KFTR-DT ᴿᴬᵂ").group)
        // Local stations come first.
        assertEquals(dump, OneLive.LOCALS, r.channels.first().group)
    }

    @Test
    fun headingsEventsAndOtherCategories() {
        assertTrue(dump, r.channels.none { it.name.contains("#####") || it.name.contains("###") })
        // Event slots: in their sport's category (every playlist's together), never combined.
        assertEquals(dump, OneLive.NFL, shown("Monday Night Football [ESPN]").group)
        assertEquals(dump, OneLive.EVENTS, shown("DAZN PPV FHD", "b").group)
        assertEquals(dump, OneLive.SPANISH, shown("Espn Deportes").group)
        assertEquals(dump, OneLive.ALWAYS_ON, shown("Storage Wars By A&e").group)
        assertEquals(dump, "Africa", shown("AF | BTN RWANDA", "b").group)
        // The playlist's own category is remembered for hiding and Kids rules.
        assertTrue(dump, r.rawGroups[shown("ESPN").key] in setOf("🇺🇸 TV Guide (USA)", "🏈 Sport Networks"))
        // Sports categories follow Sports; countries come after the common categories.
        val groups = r.channels.map { it.group }.distinct()
        assertTrue(dump, groups.indexOf(OneLive.NFL) in (groups.indexOf(OneLive.SPORTS) + 1) until groups.indexOf("Canada"))
    }

    /** Nov 29, 2026 (owner): categories are combined too, e.g. every playlist's 24/7 category is one. */
    @Test
    fun categoriesFromEveryPlaylistAreCombinedBySubject() {
        var i = 0
        fun c(p: String, g: String, name: String) = Channel("$p:z${i++}", name, g, null, "http://x/$i.ts", null)
        val a = listOf(c("k", "24/7 Channels", "24/7 | Friends"), c("k", "24/7 Channels", "24/7 | Seinfeld 1"), c("k", "🏈 NFL Sunday Ticket", "NFL 01: Bears @ Packers"),
            c("k", "🔴 ESPN+", "ESPN+ 07"), c("k", "🏀 NBA League Pass", "NBA 03: Lakers vs Celtics"), c("k", "⚽️ EPL Premier League", "EPL 02: Arsenal vs Chelsea"),
            c("k", "🇪🇸ﬞ Telemundo Networks", "Telemundo Este"), c("k", "🇨🇦 Canada ⬇️", "🇨🇦 Canada ⬇️"))
        val b = listOf(c("p", "24/7 CHANNELS", "24/7 FRIENDS"), c("p", "USA NFL", "NFL Network"), c("p", "GERMAN BUNDESLIGA", "Bundesliga 1"),
            c("p", "AUSTRALIAN TV", "Seven Network"), c("p", "USA NHL", "NHL 04: Wild @ Jets"))
        val m = listOf(c("m", "AM | USA | 24/7", "24/7 | The Office"), c("m", "AM | USA | NFL", "NFL 05: Vikings @ Lions"), c("m", "AM | USA | ESPN PLUS", "ESPN+ 12: Iowa vs Purdue (Basketball)"))
        val r = OneLive.build(listOf(a, b, m), listOf("8K Live", "PDS Live", "Marcos"), uhd = false)
        val byName = r.channels.associateBy { it.name }
        val d = r.channels.joinToString("\n") { "${it.group} | ${it.name}" }
        for (n in listOf("24/7 | Friends", "24/7 | Seinfeld 1", "24/7 | The Office")) assertEquals(d, OneLive.ALWAYS_ON, byName[n]?.group)
        // The same 24/7 channel in two playlists is one.
        assertEquals(d, "p:z8", r.versions["k:z0"]?.getOrNull(1)?.key)
        // NFL from three playlists, games and NFL Network: one NFL category, 8K's first.
        val nfl = r.channels.filter { it.group == OneLive.NFL }.map { it.name }
        assertEquals(d, listOf("NFL 01: Bears @ Packers", "NFL Network", "NFL 05: Vikings @ Lions"), nfl)
        assertEquals(d, "NBA", byName["NBA 03: Lakers vs Celtics"]?.group)
        // Nov 29, 2026 (owner): a service's slots stay in its own category.
        assertEquals(d, "ESPN+", byName["ESPN+ 12: Iowa vs Purdue (Basketball)"]?.group)
        assertEquals(d, "ESPN+", byName["ESPN+ 07"]?.group)
        assertEquals(d, "Premier League", byName["EPL 02: Arsenal vs Chelsea"]?.group)
        assertEquals(d, "Soccer", byName["Bundesliga 1"]?.group)
        assertEquals(d, "NHL", byName["NHL 04: Wild @ Jets"]?.group)
        assertEquals(d, "Australia", byName["Seven Network"]?.group)
        assertEquals(d, OneLive.SPANISH, byName["Telemundo Este"]?.group)
        assertTrue(d, r.channels.none { it.name.contains('⬇') })
    }

    /** Nov 29, 2026 (owner): "adult" in a channel's name isn't adult content. */
    @Test
    fun onlyAdultContentGoesToAdult() {
        var i = 0
        fun c(g: String, name: String) = Channel("k:a${i++}", name, g, null, "http://x/$i.ts", null)
        val l = listOf(c("AM | USA | ENTERTAINMENT", "US - ADULT SWIM EAST HD"), c("🧸 Kids Channels", "Adult Swim"), c("US | Entertainment", "US Young Adult Classics"),
            c("ADULT", "XXX: ADULT CHANNEL 1"), c("For Adults", "Channel 7"), c("XXX | Adults", "US Studio One"), c("ADULT PREMIUM", "Premium 1"),
            c("US | Entertainment", "Playboy TV"))
        val r = OneLive.build(listOf(l), listOf("8K Live"), uhd = false)
        val g = r.channels.associate { it.name to it.group }
        assertTrue(g.toString(), g["US - ADULT SWIM EAST HD"] != OneLive.ADULT && g["US Young Adult Classics"] != OneLive.ADULT)
        assertTrue(g.toString(), r.channels.none { it.group == OneLive.ADULT && it.name.contains("Swim", true) })
        for (n in listOf("XXX: ADULT CHANNEL 1", "Channel 7", "US Studio One", "Premium 1", "Playboy TV")) assertEquals(g.toString(), OneLive.ADULT, g[n])
    }

    /** Nov 29, 2026 (owner): a copy in a clear category (Movies, News) places the channel, whichever playlist has it first. */
    @Test
    fun theClearestCopyDecidesTheCategory() {
        var i = 0
        fun c(p: String, g: String, name: String) = Channel("$p:v${i++}", name, g, null, "http://x/$i.ts", null)
        val a = listOf(c("k", "🥏 DirecTV", "Sho X Bet"), c("k", "🥏 DirecTV", "Newsmax 2"), c("k", "🥏 DirecTV", "Free Speech TV"))
        val b = listOf(c("p", "USA TV WEST", "US: Show X BET"), c("p", "PREMIUM MOVIES", "US : SHO X BET"), c("p", "NEWS NETWORKS", "US: Free Speech TV"))
        val r = OneLive.build(listOf(a, b), listOf("8K Live", "PDS Live"), uhd = false)
        val d = r.channels.joinToString("\n") { "${it.group} | ${it.name} " + r.versions[it.key]?.map { v -> v.key } }
        // Every SHO X BET is one channel, in Movies.
        assertEquals(d, 1, r.channels.count { it.name.contains("bet", true) })
        assertEquals(d, OneLive.MOVIES, r.channels.first { it.name.contains("bet", true) }.group)
        assertEquals(d, 3, r.versions[r.channels.first { it.name.contains("bet", true) }.key]?.size)
        // In NEWS NETWORKS in one playlist: News.
        assertEquals(d, OneLive.NEWS, r.channels.first { it.name.contains("Free Speech") }.group)
    }

    /** Nov 29, 2026 (owner): granular sports and services; locals aren't News for "news" in their names. */
    @Test
    fun sportsStayGranularAndLocalsStayLocal() {
        var i = 0
        fun c(g: String, name: String) = Channel("k:g${i++}", name, g, null, "http://x/$i.ts", null)
        val l = listOf(c("🏀 WNBA League Pass", "WNBA 01: Lynx vs Storm"), c("🏀 NBA League Pass", "NBA 02: Bulls vs Heat"),
            c("CA| TSN+ PPV", "TSN+ 14"), c("🏟️ College Basketball", "NCAAB 03: Duke vs UNC"), c("🏟️ College Football", "NCAAF 04: Iowa vs Ohio State"),
            c("🏎️ Formula 1", "F1 05: Abu Dhabi GP"), c("UK| UFC PPV", "UFC 06: Main card"), c("AM | USA | ABC", "US - ABC 6 NEWS FARGO"),
            c("📰 News Networks", "ABC News Live"), c("USA FOX LOCALS", "FOX News Fargo"), c("🔴 ESPN+ ⱽᴵᴾ", "ESPN+ 99: Iowa vs Purdue"))
        val r = OneLive.build(listOf(l), listOf("8K Live"), uhd = false)
        val g = r.channels.associate { it.name to it.group }
        assertEquals(g.toString(), "WNBA", g["WNBA 01: Lynx vs Storm"]); assertEquals(g.toString(), "NBA", g["NBA 02: Bulls vs Heat"])
        assertEquals(g.toString(), "TSN+", g["TSN+ 14"]); assertEquals(g.toString(), "ESPN+", g["ESPN+ 99: Iowa vs Purdue"])
        assertEquals(g.toString(), "College basketball", g["NCAAB 03: Duke vs UNC"]); assertEquals(g.toString(), "College football", g["NCAAF 04: Iowa vs Ohio State"])
        assertEquals(g.toString(), "Formula 1", g["F1 05: Abu Dhabi GP"]); assertEquals(g.toString(), "UFC & MMA", g["UFC 06: Main card"])
        assertEquals(g.toString(), OneLive.LOCALS, g["US - ABC 6 NEWS FARGO"]); assertEquals(g.toString(), OneLive.LOCALS, g["FOX News Fargo"])
        assertEquals(g.toString(), OneLive.NEWS, g["ABC News Live"])
    }

    /**
     * Nov 29, 2026: a shared map built with the rules gives the same guide as the rules, without running them; the
     * admin's fixes apply; channels the map doesn't have (new ones, event slots) still go by the rules.
     */
    @Test
    fun aSharedMapPlacesChannelsLikeTheRulesAndTakesTheAdminsFixes() {
        val map = OneLive.mapOf(first, uhd = false)
        val text = org.json.JSONObject().put("id", "map_x").put("rev", 7).put("overrides", org.json.JSONObject().put("cat", org.json.JSONObject().put(first[8].key.substringAfter(':'), "Movies"))).put("map", map).toString()
        val m = OneLive.ChannelMap.parse(text)!!
        val plain = OneLive.build(listOf(first), listOf("8K Live"), uhd = false)
        val mapped = OneLive.build(listOf(first), listOf("8K Live"), uhd = false, maps = mapOf("k" to m))
        fun groupsOf(r: OneLive.Result) = r.channels.associate { (r.shownAs[it.key] ?: it.key) to it.group }
        val a = groupsOf(plain); val b = groupsOf(mapped)
        // Same channels shown, same copies, same categories, except the fixed one.
        assertEquals(plain.channels.map { it.key }.toSet(), mapped.channels.map { it.key }.toSet())
        assertEquals(plain.versions.mapValues { it.value.map { v -> v.key } }, mapped.versions.mapValues { it.value.map { v -> v.key } })
        for ((k, g) in a) if (k != first[8].key) assertEquals(k, g, b[k])
        assertEquals("the admin's fix", "Movies", mapped.channels.first { it.key == (mapped.shownAs[first[8].key] ?: first[8].key) }.group)
        // A channel added since the map was built goes by the rules.
        val added = Channel("k:new1", "CNN International", "📰 News", null, "http://x/new.ts", null)
        val more = OneLive.build(listOf(first + added), listOf("8K Live"), uhd = false, maps = mapOf("k" to m))
        assertEquals(OneLive.NEWS, more.channels.first { it.key == "k:new1" || more.shownAs["k:new1"] == it.key }.group)
    }
}
