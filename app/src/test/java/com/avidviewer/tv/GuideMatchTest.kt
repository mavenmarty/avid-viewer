package com.avidviewer.tv

import com.avidviewer.tv.data.GuideMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which guide channel a channel gets by name ([GuideMatch]), and above all which ones it must not get. */
class GuideMatchTest {
    private val us = "US| ENTERTAINMENT"

    /** The guide id [name] gets from [guide] (id to name), where all but [empty] have programmes. */
    private fun match(name: String, group: String, vararg guide: Pair<String, String>, epg: String? = null, empty: Set<String> = emptySet()): String? {
        val m = GuideMatch.Matcher()
        m.add("k", epg, name, group)
        guide.forEach { (id, n) -> m.offer(id, n) }
        return m.resolve(guide.map { it.first }.toSet() - empty).first["k"]
    }

    @Test
    fun theSameNameWithOtherTags() {
        assertEquals("tnt.us", match("US: TNT FHD ◉", us, "tnt.us" to "TNT HD"))
        assertEquals("tnt.us", match("US| TNT ᴿᴬᵂ", us, "tnt.us" to "TNT"))
        assertEquals("bbc2.uk", match("UK: BBC 2 HEVC HD", "UK| GENERAL", "bbc2.uk" to "BBC Two HD"))
        assertEquals("ae.us", match("US A&E (HD)", us, "ae.us" to "A and E HD East"))
        assertEquals("fs1.us", match("US Fox Sports 1", us, "fs1.us" to "FS1 HD"))
        assertEquals("usa.us", match("US: USA Network HD", us, "usa.us" to "USA"))
        assertEquals("food.us", match("US: FOOD NETWORK", us, "food.us" to "Food"))
        assertEquals("tele.us", match("Télé Uno", us, "tele.us" to "TELE UNO"))
    }

    @Test
    fun differentChannelsStayApart() {
        assertNull(match("US: ESPN HD", us, "espn2.us" to "ESPN 2", "plus.us" to "ESPN+", "news.us" to "ESPNews"))
        assertNull(match("US: MLB Network", us, "tv.us" to "MLB TV"))
        assertNull(match("US: Paramount Network", us, "pp.us" to "Paramount+"))
        assertNull(match("US: Discovery Life", us, "d.us" to "Discovery Channel"))
        // Two guide channels it could be.
        assertNull(match("US: Comedy", us, "a.us" to "Comedy TV", "b.us" to "Comedy Channel"))
    }

    @Test
    fun feedsAgree() {
        val g = arrayOf("w.us" to "TBS HD (Pacific)", "e.us" to "TBS HD")
        assertEquals("e.us", match("US: TBS HD", us, *g))
        assertEquals("e.us", match("US TBS (East)", us, *g))
        assertEquals("w.us", match("US TBS (West)", us, *g))
        assertEquals("w.us", match("US: TBS WEST HD", us, *g))
        assertNull(match("US BET Her (West)", us, "b.us" to "BET Her"))
        assertNull(match("GB : ITV4", "UK| GENERAL", "p.uk" to "ITV4+1"))
        assertEquals("p.uk", match("GB : ITV4 +1", "UK| GENERAL", "i.uk" to "ITV4", "p.uk" to "ITV4+1"))
        // "West" inside a name isn't a feed.
        assertNull(match("US: West Wing", us, "x.us" to "Wing"))
    }

    @Test
    fun neverAcrossCountries() {
        assertNull(match("CA: FX", "CA| ENTERTAINMENT", "fx.us" to "FX", "a.ca" to "CTV"))
        assertEquals("fx.ca", match("CA: FX", "CA| ENTERTAINMENT", "fx.us" to "FX", "fx.ca" to "FX HD"))
        // It doesn't say its country, and the guide has several: not guessed.
        assertNull(match("FX", "Entertainment", "fx.us" to "FX", "fx.ca" to "FX HD"))
        assertEquals("fx.us", match("FX", "Entertainment", "fx.us" to "FX", "tnt.us" to "TNT"))
        assertEquals("a guide that names no country", "77", match("US: FX", us, "77" to "FX"))
    }

    @Test
    fun stationsByCallSignOnly() {
        val locals = "US| LOCALS"
        assertEquals("WDAY-DT.us", match("US: ABC 6 (WDAY) FARGO HD", locals, "WDAY-DT.us" to "WDAY-DT", "KVLY-DT.us" to "KVLY-DT"))
        assertEquals("2", match("US CBS 40 (WNKY-DT2) Bowling Green", locals, "1" to "NBC (WNKY-DT)", "2" to "CBS (WNKY-DT2)"))
        assertNull("another network of that station", match("US CBS (WNKY) Bowling Green", locals, "1" to "NBC (WNKY-DT)"))
        assertNull("never another station of the network", match("US: ABC 6 (WDAY) FARGO", locals, "abc.us" to "ABC", "x.us" to "ABC (WABC) New York"))
        assertEquals("WBOC-DT.us", match("US: CBS (WBOC) SALISBURY", locals, "WBOC-LD.us" to "WBOC-LD", "WBOC-DT.us" to "WBOC-DT"))
        assertNull("the low-power station is another one", match("US: CBS (WBOC) SALISBURY", locals, "WBOC-LD.us" to "WBOC-LD", "WBOC-DT.us" to "WBOC-DT", empty = setOf("WBOC-DT.us")))
        assertEquals("WRDE-LD.us", match("US: NBC (WRDE) SALISBURY", locals, "WRDE-LD.us" to "WRDE-LD"))
        assertEquals("KING-DT.us", match("US NBC 5 (KING) Seattle", locals, "KING-DT.us" to "KING-DT"))
    }

    @Test
    fun wordsThatLookLikeACallSignAreNot() {
        // "WORLD" was read as the station WORL-D, so every channel with that word got the same listings.
        val world = "CNBCWorld.us" to "US: CNBC WORLD HD"
        for (n in listOf("US: A DIFFERENT WORLD 4K", "US: WORLD FISHING NETWORK HD", "US: WORLD'S MOST EVIL KILLERS", "UK: IDEAL WORLD HD")) assertNull(n, match(n, us, world))
        assertEquals("CNBCWorld.us", match("US: CNBC WORLD", us, world))
        assertEquals("a suffix after four letters still counts", "KPSPCD2.us", match("US CBS KPSPCD2 Palm Springs", "US| LOCALS", "KPSPCD2.us" to "CBS 2 (KPSP-CD2)"))
    }

    @Test
    fun sistersOfAChannelAreNotIt() {
        assertNull("MyNetworkTV on a FOX station", match("US: MYNET - KS - WICHITA (KSAS)", "US LOCALS", "f.us" to "FOX - KS - WICHITA (KSAS)"))
        assertNull(match("CA: SPORTSNET WEST", "CA| SPORTS", "SportsnetPacific.ca" to "CA: SPORTSNET PACIFIC HD"))
        assertEquals("w.ca", match("CA: SPORTSNET WEST HD", "CA| SPORTS", "p.ca" to "CA: SPORTSNET PACIFIC", "w.ca" to "CA: SPORTSNET WEST"))
        assertNull(match("UK: BBC ONE SOUTH", "UK| BBC", "BBCOneSouthEast.uk" to "UK: BBC ONE SOUTH EAST"))
        assertNull(match("US CBS Sports HQ", us, "CBSSportsNetwork.us" to "US CBS Sports Network"))
    }

    @Test
    fun onlyChannelsWithoutListings() {
        assertNull(match("US: TNT", us, "own" to "Something", "tnt.us" to "TNT", epg = "own"))
        assertEquals("tnt.us", match("US: TNT", us, "own" to "Something", "tnt.us" to "TNT", epg = "own", empty = setOf("own")))
        assertEquals("the same id in capitals", "OWN", match("US: TNT", us, "OWN" to "Something", "tnt.us" to "TNT", epg = "own"))
        assertNull("no programmes", match("US: TNT", us, "tnt.us" to "TNT", empty = setOf("tnt.us")))
    }

    @Test
    fun eventSlotsHeadingsAndLoopsAreLeftOut() {
        assertNull(GuideMatch.ofChannel("##### SPORTS #####", us))
        assertNull(GuideMatch.ofChannel("NFL 03: Bears @ Packers", "US| NFL GAMES"))
        assertNull(GuideMatch.ofChannel("Friends 24/7", us))
        assertNull(GuideMatch.ofChannel("Friends", "24/7 CHANNELS"))
        assertNull(GuideMatch.ofChannel("US: 12", us))
    }

    @Test
    fun theSignatureFollowsNamesNotOrder() {
        fun sig(vararg names: Pair<String, String>) = GuideMatch.Matcher().also { m -> names.forEach { (k, n) -> m.add(k, null, n, us) } }.signature
        assertEquals(sig("a" to "TNT", "b" to "TBS"), sig("b" to "TBS", "a" to "TNT"))
        assertNotEquals(sig("a" to "TNT"), sig("a" to "TBS"))
    }
}
