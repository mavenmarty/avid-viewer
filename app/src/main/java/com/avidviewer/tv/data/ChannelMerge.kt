package com.avidviewer.tv.data

/**
 * Nov 28, 2026 (owner: "get rid of duplicate channels existing even in the same playlist"; design boards 72–73):
 * copies of one channel in the same category ("ESPN", "ESPN HD", "US| ESPN FHD", "ESPN ᴿᴬᵂ") show as one channel.
 * The best version plays first; if it fails or doesn't start, the next one does.
 *
 * Copies are the same channel when, in one category, their names match once country and quality tags are taken off,
 * or they share a guide id. East and West feeds and local stations stay apart (their names differ: "A&E East",
 * "NBC [Chicago]"). Event channels (PPV, game slots like "NFL 03: Bears @ Packers") are never combined: their names
 * change with what's on.
 */
object ChannelMerge {
    /**
     * Dec 4, 2026 (owner): a provider's categories that repackage free streaming services (Roku, Sling, Tubi, Prime
     * Channels and the like) come last among a channel's versions, and their logos are used only when no other copy
     * has one: the network's own copies (the local affiliates, the TV guide) play first and have the station's logo.
     */
    private val STREAMING_SERVICE = Regex("""(?i)\b(roku|sling|tubi|prime channels|pluto|plex|xumo|samsung tv plus|lg channels)\b""")
    fun isStreamingService(group: String?): Boolean = group != null && STREAMING_SERVICE.containsMatchIn(group)
    /** The logo for a combined channel: the first copy's not from a streaming service's category, else any copy's. */
    fun logoOf(ordered: List<Channel>): String? =
        ordered.firstOrNull { !isStreamingService(it.group) && !it.logo.isNullOrBlank() }?.logo
            ?: ordered.firstNotNullOfOrNull { it.logo?.takeIf { l -> l.isNotBlank() } }

    /** The result: the channels to show (one per copy set, in the list's order) and, for each, its versions best first. */
    class Result(val channels: List<Channel>, val versions: Map<String, List<Channel>>) {
        /** A version's key → the key of the channel it's shown as. */
        val shownAs: Map<String, String> = HashMap<String, String>().apply { versions.forEach { (main, vs) -> vs.forEach { put(it.key, main) } } }
    }

    /** Country and language tags providers put in front ("US|", "USA:", "AM | USA |", "EN -"); a network's name isn't one. */
    private val PREFIX = Regex("^\\s*(?:us|usa|uk|gb|ca|can|mx|am|en|eng|fr|de|es|sp|it|pt|br|ar|au|nz|ie|in|pk|latam|la|ex|ny)\\s*(?:\\||:|-|–|»)\\s*", RegexOption.IGNORE_CASE)
    private val QUALITY = Regex(
        "(?<![a-z0-9])(?:fhd|uhd|hd|sd|qhd|4k|8k|hevc|h\\.?265|h\\.?264|1080[pi]?|720p?|2160p?|480p?|\\d{2}\\s?fps|raw|vip|backup|alt|hq|lq|multi|50hz|60hz)(?![a-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val BRACKETED_QUALITY = Regex("[\\[(](?:[^\\])]*?)(?:hd|fhd|uhd|4k|sd|backup|alt)[^\\])]*[\\])]", RegexOption.IGNORE_CASE)
    private val EVENT_GROUP = Regex(
        "ppv|pay.?per.?view|event|nfl\\s*(?:game|sunday|ticket|plus|\\+)|nba\\s*(?:league|pass|game)|nhl\\s*(?:center|game|live)|mlb\\s*(?:extra|game|tv)|ncaa|espn\\s*\\+|espn\\s*plus|\\bf1\\b|formula|ufc|boxing|dazn|flo\\s*sports|matchday|sports?\\s*pass|live\\s*sports?\\s*events?",
        RegexOption.IGNORE_CASE,
    )
    private val EVENT_NAME = Regex("(?:^|\\s|\\|)(?:\\d{1,3}\\s*[:|\\-]|#\\s*\\d{1,3})|\\s(?:vs\\.?|v|@|x)\\s|\\b\\d{1,2}[:.]\\d{2}\\s*(?:am|pm|et|pt|ct|uk|cet)?\\b|no event|off air|\\b(?:live|replay)\\s*:", RegexOption.IGNORE_CASE)

    /** Whether [name] in category [group] is an event channel (never combined). */
    fun isEvent(name: String, group: String): Boolean = EVENT_GROUP.containsMatchIn(group) ||
        (EVENT_NAME.containsMatchIn(name) && !NOT_EVENT.containsMatchIn(name))
    /** Channels whose names look like a game ("A x B") but aren't (Nov 29, 2026: "SHO X BET"). */
    private val NOT_EVENT = Regex("\\b(?:sho|show|showtime)\\s*x\\s*bet\\b|\\bx\\s*bet\\b", RegexOption.IGNORE_CASE)

    /** [name] with country and quality tags, symbols and letter case taken off ("US| ESPN FHD ◉" → "espn"). */
    fun key(name: String): String {
        var s = name
        // Modifier letters (ᴿᴬᵂ, ⁶⁰ᶠᵖˢ) and symbols go first, so "ESPN ᴿᴬᵂ" is "ESPN".
        s = buildString { for (ch in s) { val t = Character.getType(ch); if (t != Character.MODIFIER_LETTER.toInt() && t != Character.OTHER_SYMBOL.toInt() && !(ch in '⁰'..'₟')) append(ch) } }
        repeat(3) { s = s.replace(PREFIX, "") }
        s = s.replace(BRACKETED_QUALITY, " ").replace(QUALITY, " ")
        s = s.lowercase().replace('&', '+')
        s = s.replace(NOT_WORD, " ").replace(SPACES, " ").trim()
        // Brackets left empty by a removed tag ("ESPN ()").
        s = s.replace(EMPTY_BRACKETS, "").trim()
        return s
    }

    // Dec 3, 2026 (crash AVR-ea0d75ae): built once. Building them for every channel froze the screen for 10 s or more.
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}+\\[\\]()]+")
    private val SPACES = Regex("\\s+")
    private val EMPTY_BRACKETS = Regex("[\\[(]\\s*[\\])]")
    private val TAGS = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private fun tag(t: String) = TAGS.getOrPut(t) { Regex("(?<![a-z0-9])" + Regex.escape(t) + "(?![a-z0-9])") }

    /** How good a copy is for this TV: FHD 3, HD 2, untagged 1, SD 0; 4K first on a 4K TV, else last. */
    fun quality(name: String, uhd: Boolean): Int {
        val n = name.lowercase()
        fun has(vararg t: String) = t.any { n.contains(it) && tag(it).containsMatchIn(n) }
        return when {
            has("4k", "uhd", "2160p", "2160", "8k") -> if (uhd) 4 else -1
            has("fhd", "1080p", "1080i", "1080") -> 3
            has("hd", "720p", "720") -> 2
            has("sd", "480p", "480") -> 0
            else -> 1
        }
    }

    /**
     * Combines copies in [list] (one playlist's channels, in its order). [uhd]: the TV shows 4K. A channel's versions
     * are best first (quality, then the list's order); the channel shown is the best one, in the place of the first copy.
     */
    fun merge(list: List<Channel>, uhd: Boolean): Result {
        val n = list.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) { if (ra < rb) parent[rb] = ra else parent[ra] = rb } }
        val byName = HashMap<String, Int>()
        val byEpg = HashMap<String, Int>()
        for (i in 0 until n) {
            val c = list[i]
            if (isEvent(c.name, c.group)) continue
            val k = key(c.name)
            if (k.isNotEmpty()) {
                val id = c.group + "\u0001" + k
                byName[id]?.let { union(it, i) } ?: byName.put(id, i)
            }
            val e = c.epgId?.trim()?.lowercase().orEmpty()
            if (e.isNotEmpty()) {
                val id = c.group + "\u0001" + e
                byEpg[id]?.let { union(it, i) } ?: byEpg.put(id, i)
            }
        }
        val sets = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until n) sets.getOrPut(find(i)) { ArrayList() }.add(i)
        val out = ArrayList<Channel>(sets.size)
        val versions = HashMap<String, List<Channel>>()
        // In the list's order (each set where its first copy was).
        for (first in 0 until n) {
            val members = sets[first] ?: continue
            if (find(first) != first) continue
            if (members.size == 1) { out.add(list[first]); continue }
            val ordered = members.sortedWith(compareBy<Int> { if (isStreamingService(list[it].group)) 1 else 0 }
                .thenByDescending { quality(list[it].name, uhd) }.thenBy { it }).map { list[it] }
            val best = ordered.first()
            val shown = best.copy(
                epgId = best.epgId?.takeIf { it.isNotBlank() } ?: ordered.firstNotNullOfOrNull { it.epgId?.takeIf { e -> e.isNotBlank() } },
                logo = logoOf(ordered),
            )
            out.add(shown)
            versions[shown.key] = listOf(shown) + ordered.drop(1)
        }
        return Result(out, versions)
    }

    /** A short label for a version ("FHD", "HD", "4K", "SD"), or the copy's name when it has no tag. */
    fun versionLabel(c: Channel): String = when (quality(c.name, true)) {
        4 -> "4K"; 3 -> "FHD"; 2 -> "HD"; 0 -> "SD"; else -> c.name
    }
}
