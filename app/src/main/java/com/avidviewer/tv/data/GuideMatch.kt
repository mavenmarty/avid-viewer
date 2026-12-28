package com.avidviewer.tv.data

import java.text.Normalizer

/**
 * Automatic guide matching (Dec 25, 2026, owner): a channel whose guide id is missing, or has no listings, gets the
 * guide channel of the same name from the playlist's own guide sources, so a new user doesn't have to match by hand.
 *
 * It never guesses. A station matches by its call sign only; any other channel by its whole name, once country and
 * quality tags are taken off. Country and feed (West, +1) have to agree, and a name that could be two different guide
 * channels stays without a guide. A channel that has listings, or was matched by hand, is never changed.
 */
object GuideMatch {
    /** Raise it when the rules change: saved guides are then matched (and downloaded) again. */
    const val VERSION = 2

    /**
     * What a name says, for matching. [key]: the whole name; [loose]: without "channel", "network" and "TV"; [feed]: ""
     * (main or East), "west" or "+1"; [call]: a station's call sign, with the number of its extra channel ("WDAY2").
     */
    data class Name(val key: String, val loose: String, val feed: String, val country: String?, val call: String?, val network: String?,
        /** [call] is a low-power station's (WBOC-LD): another station than WBOC when there are both. */
        val lowPower: Boolean = false)

    // ---------------------------------------------------------------- names
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val PREFIX = rx("^\\s*(?:\\((?:us|usa|uk|gb|ca|au|nz|ie|tv)\\)|(?:us|usa|uk|gb|ca|can|au|nz|ie|mx|am|tv|en|eng|fr|de|es|it|pt|br|nl|in|pk|latam|ca[ -]en|ca[ -]fr?|frcan)\\s*(?:[|:»–]|-(?=\\s))|(?:us|usa|uk|gb)-(?=[a-z0-9]))\\s*")
    private val COUNTRY_WORD = rx("^(?:us|uk|ca)\\s+(?=\\S)")
    private val COUNTRY_END = rx("[\\[(]\\s*(?:us|usa|uk|gb|ca|can|au|nz|ie)\\s*[\\])]\\s*$")
    /** Brackets that only say quality or carry a provider's marker: "(HD)", "[FHD 60fps]", "(H)", "(Backup)". */
    private const val Q = "fhd|uhd|qhd|hd|sd|(?<!cbs sports )hq|lq|4k|8k|hevc|h\\.?26[45]|1080[pi]?|720p?|2160p?|480p?|\\d{2,3}\\s?fps|[56]0hz|backup"
    private val QUALITY_BRACKET = rx("[\\[(]\\s*(?:(?:$Q|raw|vip|alt|multi|[a-z])(?![\\p{L}\\p{N}])[\\s,/]*)+[\\])]")
    private val QUALITY = rx("(?<![\\p{L}\\p{N}])(?:$Q)(?![\\p{L}\\p{N}])")
    private val SHIFT = Regex("\\s*[\\[(]?\\s*\\+\\s?([1-9])\\s*(?:hrs?|hours?|h)?\\s*[\\])]?\\s*$", RegexOption.IGNORE_CASE)
    private val WEST = rx("(?<=\\s|\\(|\\[)(?:west|western|pacific)(?:\\s+(?:coast|feed|time))?\\s*[\\])]?\\s*$")
    private val EAST = rx("(?<=\\s|\\(|\\[)(?:east|eastern)(?:\\s+(?:coast|feed|time))?\\s*[\\])]?\\s*$")
    /** Here East and West are regions with listings of their own, not the same channel three hours apart. */
    private val REGIONAL = rx("(?<![\\p{L}\\p{N}])(?:bbc|itv|sportsnet)(?![\\p{L}\\p{N}])")
    private val APOSTROPHE = Regex("['’`´]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")
    private val GENERIC = setOf("channel", "network", "tv", "the")
    private val NUMBERS = mapOf("one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5")

    /** One channel, several names (renamed, or shortened by providers): each is read as the one on the right. */
    private val ALIASES = mapOf(
        "epix" to "mgmplus", "epixhits" to "mgmplushits", "epix2" to "mgmplushits", "epixdrivein" to "mgmplusdrivein",
        "fs1" to "foxsports1", "fs2" to "foxsports2", "natgeo" to "nationalgeographic", "natgeowild" to "nationalgeographicwild",
        "nationalgeographicchannel" to "nationalgeographic", "natgeotv" to "nationalgeographic", "msnbc" to "msnow",
        "usa" to "usanetwork", "eentertainment" to "e", "eentertainmenttelevision" to "e", "aande" to "ae",
        "investigationdiscovery" to "id", "investigationdiscoveryid" to "id", "idinvestigationdiscovery" to "id",
        "nfln" to "nflnetwork", "mlbn" to "mlbnetwork", "nhln" to "nhlnetwork", "btn" to "bigtennetwork", "secn" to "secnetwork", "accn" to "accnetwork",
        "hallmarkmoviesandmysteries" to "hallmarkmystery", "hallmarkmoviesmysteries" to "hallmarkmystery", "hallmarkdrama" to "hallmarkfamily",
        "oprahwinfreynetwork" to "own", "ownoprahwinfreynetwork" to "own", "turnerclassicmovies" to "tcm", "tcmturnerclassicmovies" to "tcm",
        "americanheroeschannel" to "ahc", "ahcamericanheroeschannel" to "ahc", "headlinenews" to "hln", "cnninternational" to "cnni",
        "countrymusictelevision" to "cmt", "cspan1" to "cspan", "skysportspl" to "skysportspremierleague", "skynewshd" to "skynews",
    )

    // A suffix written straight after the call sign needs four letters before it: "WORLD" isn't WOR-LD or WORL-D.
    private val CALL = Regex("(?<![A-Za-z])([KW][A-Z]{2,3})(?:(?:-|(?<=[KW][A-Z]{3})(?!D(?![A-Za-z])))(DT|TV|LD|CD|CA|D))?-?(\\d{1,2})?(?![A-Za-z0-9])")
    private val ID_CALL = Regex("^([KW][A-Z]{2,3})(?:[-.](?:DT|TV|LD|CD|CA|D)|(?<=[KW][A-Z]{3})(?:DT|TV|LD|CD|CA))?(\\d{1,2})?(?:\\.us.*)?$")
    private val NETWORKS = rx("(?<![A-Za-z])(ABC|NBC|CBS|FOX|CW|PBS|MNT|MY(?=\\s\\d)|MY\\s?NET(?:WORK(?:\\s?TV)?)?|MY ?TV|TELEMUNDO|UNIVISION|UNIM[AÁ]S|ION)(?![A-Za-z])")
    private val ID_COUNTRY = Regex("\\.([a-z]{2})\\d?(?:_\\w+)?$")
    private val ALWAYS_ON = Regex("24\\s*/\\s*7")

    private fun network(name: String): String? = NETWORKS.find(name)?.groupValues?.get(1)?.lowercase()?.replace(" ", "")?.let {
        when { it.startsWith("my") || it == "mnt" -> "my"; it == "unimás" -> "unimas"; else -> it }
    }

    /**
     * The call sign in [name] ("ABC 6 (WDAY) Fargo", "WDAY-DT2" → WDAY2). Three letters (WGN) count only in brackets or
     * with a station's suffix; [known]: the text around it already says it's a station.
     */
    private fun callIn(name: String, known: Boolean): String? {
        for (m in CALL.findAll(name)) {
            val (letters, suffix, sub) = m.destructured
            val bracketed = name.getOrNull(m.range.first - 1) == '(' && name.getOrNull(m.range.last + 1) == ')'
            // "FOX KIDS" isn't a station, "NBC 5 (KING)" is.
            if (OneLive.notACall(letters) && !(bracketed && known)) continue
            if (suffix.isEmpty() && (!known || letters.length == 3 && !bracketed)) continue
            return letters + subChannel(sub)
        }
        return null
    }
    private fun lowPower(name: String, call: String?) = call != null && Regex("${call.take(4).trimEnd { it.isDigit() }}-?(?:LD|CD)").containsMatchIn(name)
    /** "WDAY-DT1" is the station itself. */
    private fun subChannel(n: String) = if (n == "1") "" else n

    private fun parts(name: String): Triple<String, String, String>? {
        var s = buildString(name.length) {
            for (ch in name) { val t = Character.getType(ch); if (t != Character.MODIFIER_LETTER.toInt() && t != Character.OTHER_SYMBOL.toInt() && t != Character.SURROGATE.toInt() && ch !in '⁰'..'₟') append(ch) else append(' ') }
        }.trim()
        repeat(3) { val cut = PREFIX.replaceFirst(s, ""); if (cut.isNotBlank()) s = cut }
        s = COUNTRY_WORD.replaceFirst(s, "")
        s = COUNTRY_END.replace(s, "")
        s = QUALITY.replace(QUALITY_BRACKET.replace(s, " "), " ").trim()
        var feed = ""
        SHIFT.find(s)?.takeIf { it.range.first > 0 }?.let { feed = "+" + it.groupValues[1]; s = s.substring(0, it.range.first) }
        val regional = REGIONAL.containsMatchIn(s)
        if (feed.isEmpty() && !regional) WEST.find(s)?.let { feed = "west"; s = s.substring(0, it.range.first) }
        if (feed.isEmpty() && !regional) EAST.find(s)?.let { s = s.substring(0, it.range.first) }
        s = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
        s = APOSTROPHE.replace(s, "").replace("&", " and ").replace("+", " plus ")
        val words = s.split(NOT_WORD).filter { it.isNotEmpty() }.map { NUMBERS[it] ?: it }
        if (words.isEmpty()) return null
        val key = words.joinToString("").let { ALIASES[it] ?: it }
        val loose = words.filter { it !in GENERIC }.joinToString("").let { ALIASES[it] ?: it }.ifEmpty { key }
        if (key.all { it.isDigit() } || loose.all { it.isDigit() } && loose == key) return null
        return Triple(key, loose, feed)
    }

    /** What a playlist's channel is matched on; null = never matched (headings, event slots, 24/7 channels). */
    fun ofChannel(name: String, group: String): Name? {
        if (OneLive.isSeparator(name) || OneLive.isAlwaysOnGroup(group) || ALWAYS_ON.containsMatchIn(name)) return null
        if (ChannelMerge.isEvent(name, group) || EventNames.parse(name, group) != null) return null
        val (key, loose, feed) = parts(name) ?: return null
        val net = network(name)
        val call = callIn(name, known = net != null || OneLive.isLocalGroup(group))
        return Name(key, loose, feed, OneLive.country(name, group), call, net, lowPower(name, call))
    }

    /** What a guide channel can be matched on. */
    fun ofGuide(id: String, name: String): Name? {
        val (key, loose, feed) = parts(name) ?: return null
        val country = ID_COUNTRY.find(id)?.let { OneLive.countryOfCode(it.groupValues[1]) } ?: OneLive.country(name, "")
        val net = network(name)
        val call = ID_CALL.find(id.trim())?.takeIf { !OneLive.notACall(it.groupValues[1]) || '-' in it.value }?.let { it.groupValues[1] + subChannel(it.groupValues[2]) }
            ?: callIn(name, known = net != null) ?: ID_CALL.find(name.trim())?.takeIf { it.groupValues[1].length == 4 && !OneLive.notACall(it.groupValues[1]) }?.let { it.groupValues[1] + subChannel(it.groupValues[2]) }
        return Name(key, loose, feed, country, call, net, lowPower("$id $name", call))
    }

    // ---------------------------------------------------------------- one playlist
    /** How many channels were looked at, how many have listings of their own, and how many got them by name. */
    data class Counts(val channels: Int, val own: Int, val matched: Int)

    /**
     * Matches one playlist while its guide downloads: [add] every channel, [offer] every guide channel as it's read
     * (true = its programmes are needed), then [resolve] with the guide ids that turned out to have programmes.
     */
    class Matcher {
        private class Wanted(val key: String, val epg: String?, val name: Name)
        private class Entry(val id: String, val name: Name)
        private val channels = ArrayList<Wanted>()
        private val calls = HashMap<String, MutableList<Entry>>()
        private val names = HashMap<String, MutableList<Entry>>()
        private val looseNames = HashMap<String, MutableList<Entry>>()
        private val wantCalls = HashSet<String>()
        private val wantNames = HashSet<String>()
        private val offered = HashMap<String, Boolean>()
        /** Changes when a channel is added, removed or renamed: the guide has to be matched again then. */
        var signature = VERSION; private set

        fun add(key: String, epg: String?, name: String, group: String) {
            val n = ofChannel(name, group) ?: return
            channels.add(Wanted(key, epg?.ifBlank { null }, n))
            signature += (key + "\u0000" + n.key + n.feed + n.country + n.call).hashCode() // a sum: the order doesn't matter
            if (n.call != null) wantCalls.add(n.call) else { wantNames.add(n.key); wantNames.add(n.loose) }
        }

        /** A guide channel: true when a channel may be matched to it, so its programmes have to be kept. */
        // Asked once per guide channel: another guide source may list it too, and be the one with its programmes.
        fun offer(id: String, name: String): Boolean = offered.getOrPut(id) { wants(id, name) }

        private fun wants(id: String, name: String): Boolean {
            val n = ofGuide(id, name) ?: return false
            val e = Entry(id, n)
            var use = false
            if (n.call != null && n.call in wantCalls) { calls.getOrPut(n.call) { ArrayList(2) }.add(e); use = true }
            if (n.key in wantNames || n.loose in wantNames) {
                names.getOrPut(n.key) { ArrayList(2) }.add(e); looseNames.getOrPut(n.loose) { ArrayList(2) }.add(e); use = true
            }
            return use
        }

        /** Channel key → guide id for the channels without listings of their own. [covered]: guide ids with programmes. */
        fun resolve(covered: Set<String>): Pair<Map<String, String>, Counts> {
            // Guides and playlists don't always write an id in the same case.
            val anyCase = covered.associateBy { it.lowercase() }
            // A guide for one country only: a channel that doesn't say its country is from there.
            val countries = (names.values.asSequence() + calls.values.asSequence()).flatten().mapNotNull { it.name.country }.toSet()
            val out = HashMap<String, String>()
            var own = 0
            for (c in channels) {
                if (c.epg != null && c.epg in covered) { own++; continue }
                val id = c.epg?.let { anyCase[it.lowercase()] } ?: find(c.name, anyCase, countries.size <= 1)?.let { anyCase[it.lowercase()] }
                if (id != null) out[c.key] = id
            }
            return out to Counts(channels.size, own, out.size)
        }

        private fun find(c: Name, covered: Map<String, String>, oneCountry: Boolean): String? {
            if (c.call != null) {
                val stations = calls[c.call].orEmpty()
                val both = stations.any { it.name.lowPower } && stations.any { !it.name.lowPower }
                return stations.firstOrNull { it.id.lowercase() in covered && (!both || it.name.lowPower == c.lowPower) && (it.name.network == null || c.network == null || it.name.network == c.network) }?.id
            }
            val same = names[c.key].orEmpty().filter { it.id.lowercase() in covered && it.name.feed == c.feed }
            pick(c, same, oneCountry)?.let { return it }
            if (same.isNotEmpty()) return null
            // "Food" and "Food Network" are one channel; "NBA TV" and "NBA Network" may not be: one of the two has to be the bare name.
            val near = looseNames[c.loose].orEmpty().filter { it.id.lowercase() in covered && it.name.feed == c.feed && (c.key == c.loose || it.name.key == it.name.loose) }
            return if (near.mapTo(HashSet()) { it.name.key }.size == 1) pick(c, near, oneCountry) else null
        }

        private fun pick(c: Name, found: List<Entry>, oneCountry: Boolean): String? {
            if (found.isEmpty()) return null
            if (c.country != null) {
                found.firstOrNull { it.name.country == c.country }?.let { return it.id }
                return if (found.all { it.name.country == null }) found.first().id else null
            }
            return if (oneCountry || found.all { it.name.country == null }) found.first().id else null
        }
    }
}
