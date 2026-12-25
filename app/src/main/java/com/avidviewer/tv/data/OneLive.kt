package com.avidviewer.tv.data

/**
 * One Live TV (Nov 28, 2026, owner): every live playlist's channels as one guide.
 *
 * Owner's decisions (after beta 2 showed the playlists' categories side by side with nothing combined, because providers
 * name their categories differently): each channel shows **once in the whole guide**, and channels are sorted into
 * Avid Viewer's own **common categories** (Local stations, Sports, News, Entertainment…, other countries by country).
 *
 * A channel is the same channel in every playlist and category when its name matches once country, quality and feed
 * tags are taken off ("US ESPN (HD)", "Espn", "ESPN (720p)" and "ESPN (Backup)" are one ESPN), in the
 * same country (US ESPN and Australian ESPN stay apart). A local station is matched by its call sign ("US ABC 6 (WDAY)
 * Fargo", "ABC (WDAY) FARGO ND" are WDAY; KVLY never joins WDAY). Versions play in playlist order first (the account's
 * order), then quality. Event and pay-per-view channels are never combined and keep their playlist's own category.
 */
object OneLive {
    /** The id the one guide's own choices are kept under (hidden common categories), like a playlist's id. */
    const val PID = "*live"

    // Common categories, in the guide's order. Other countries follow Religious, then events, then Adult.
    const val LOCALS = "Local stations"
    const val SPORTS = "Sports"
    const val NEWS = "News"
    const val ENTERTAINMENT = "Entertainment"
    const val MOVIES = "Movies"
    const val KIDS = "Kids"
    const val DOCS = "Documentary & science"
    const val MUSIC = "Music"
    const val SPANISH = "En español"
    const val RELIGIOUS = "Faith"
    const val ALWAYS_ON = "24/7 channels"
    const val ADULT = "Adult"
    // Sports (Nov 29, 2026, owner): combined across playlists, but kept granular: a category per league or sport
    // ("NFL", "College basketball", "NBA", "WNBA", "Formula 1", "UFC & MMA"…), and a streaming service's event slots
    // in their own category ("ESPN+", "TSN+"…). Slots that say nothing go to PPV & live events.
    const val NFL = "NFL"
    const val EVENTS = "PPV & live events"
    /** The sports categories, in the guide's order (each one is used only when a channel goes there). */
    val SPORTS_ORDER = listOf(
        "NFL", "College football", "College basketball", "College sports", "High school sports", "NBA", "WNBA", "Basketball",
        "MLB", "Minor league baseball", "NHL", "Hockey", "MLS", "Premier League", "Champions League", "Soccer", "Formula 1", "NASCAR",
        "Motorsport", "UFC & MMA", "Boxing", "Wrestling", "Golf", "Tennis", "Rugby", "Cricket", "Horse racing", "More sports",
    )
    /** Streaming services whose event slots keep a category of their own, in the guide's order. */
    val SERVICES = listOf(
        "ESPN+" to "espn\\s*(?:\\+|plus)", "TSN+" to "tsn\\s*\\+", "Sportsnet+" to "sportsnet\\s*\\+|\\bsn\\s*\\+", "BTN+" to "btn\\s*\\+",
        "Peacock" to "peacock", "Paramount+" to "paramount", "Prime Video" to "prime\\s*(?:video|ppv)|amazon\\s*prime", "Max" to "hbo\\s*max|\\bmax\\s*ppv|mono\\s*max",
        "Netflix" to "netflix", "Apple TV" to "apple\\s*tv", "Disney+" to "disney", "DAZN" to "dazn", "Flo Sports" to "\\bflo", "Fubo" to "fubo",
        "Victory+" to "victory", "Fox One" to "fox\\s*one", "Sky Sports+" to "sky\\s*sports?\\s*\\+",
    ).map { (n, r) -> n to Regex(r, RegexOption.IGNORE_CASE) }
    private val ORDER = listOf(LOCALS, SPORTS) + SPORTS_ORDER + SERVICES.map { it.first } + listOf(EVENTS,
        NEWS, ENTERTAINMENT, MOVIES, KIDS, DOCS, MUSIC, SPANISH, ALWAYS_ON, RELIGIOUS)

    class Result(
        val channels: List<Channel>,
        /** Shown key → its versions, best first (only channels with more than one copy). */
        val versions: Map<String, List<Channel>>,
        /** Shown key → its playlist's own category name, when it's shown under a common one. */
        val rawGroups: Map<String, String>,
        /** Shown key → the copy whose guide it shows, when it has none of its own. */
        val guideFrom: Map<String, Channel>,
    ) {
        val shownAs: Map<String, String> = HashMap<String, String>().apply { versions.forEach { (main, vs) -> vs.forEach { put(it.key, main) } } }
    }

    // ---------------------------------------------------------------- country
    private val CODES = mapOf(
        "us" to "us", "usa" to "us", "uk" to "uk", "gb" to "uk", "ca" to "ca", "can" to "ca", "au" to "au", "nz" to "nz", "ie" to "ie",
        "mx" to "mx", "br" to "br", "ar" to "ar", "es" to "es", "fr" to "fr", "de" to "de", "it" to "it", "pt" to "pt", "nl" to "nl",
        "be" to "be", "se" to "se", "no" to "no", "dk" to "dk", "fi" to "fi", "pl" to "pl", "tr" to "tr", "gr" to "gr", "ru" to "ru",
        "in" to "in", "pk" to "pk", "ph" to "ph", "za" to "za", "af" to "af", "ex" to "ex", "latam" to "latam",
    )
    private val WORDS = mapOf(
        "usa" to "us", "united states" to "us", "uk" to "uk", "united kingdom" to "uk", "britain" to "uk", "canada" to "ca",
        "canadian" to "ca", "australia" to "au", "new zealand" to "nz", "ireland" to "ie", "mexico" to "mx", "brazil" to "br",
        "argentina" to "ar", "spain" to "es", "france" to "fr", "germany" to "de", "italy" to "it", "portugal" to "pt",
        "netherlands" to "nl", "india" to "in", "pakistan" to "pk", "philippines" to "ph", "africa" to "af", "latino" to "latam",
        "latin" to "latam", "latam" to "latam", "mexican" to "mx", "australian" to "au", "brazilian" to "br", "german" to "de",
        "french" to "fr", "italian" to "it", "polish" to "pl", "portuguese" to "pt", "dutch" to "nl", "greek" to "gr", "chinese" to "cn",
        "thai" to "th", "lebanese" to "lb", "caribbean" to "cb", "african" to "af", "saudi" to "sa", "emirates" to "ae", "uae" to "ae",
        "philippine" to "ph", "irish" to "ie", "québec" to "ca", "quebec" to "ca",
    )
    val COUNTRY_NAMES = mapOf(
        "us" to "United States", "uk" to "United Kingdom", "ca" to "Canada", "au" to "Australia", "nz" to "New Zealand",
        "ie" to "Ireland", "mx" to "Mexico", "br" to "Brazil", "ar" to "Argentina", "es" to "Spain", "fr" to "France",
        "de" to "Germany", "it" to "Italy", "pt" to "Portugal", "nl" to "Netherlands", "be" to "Belgium", "se" to "Sweden",
        "no" to "Norway", "dk" to "Denmark", "fi" to "Finland", "pl" to "Poland", "tr" to "Turkey", "gr" to "Greece",
        "ru" to "Russia", "in" to "India", "pk" to "Pakistan", "ph" to "Philippines", "za" to "South Africa", "af" to "Africa",
        "ex" to "Ex-Yugoslavia", "latam" to "Latin America", "cn" to "China", "th" to "Thailand", "lb" to "Lebanon",
        "cb" to "Caribbean", "sa" to "Saudi Arabia", "ae" to "United Arab Emirates",
    )
    /** Spanish-language US networks: US channels even under a Spanish flag. */
    private val US_SPANISH = Regex("telemundo|univision|unim[aá]s|galavisi[oó]n|estrella\\s*tv", RegexOption.IGNORE_CASE)
    /** A code before a separator ("US|", "UK:", "AM | USA |", "(AU)"), or US/UK/CA/AU before a space ("US ESPN"). */
    private val NAME_CODE = Regex("^\\s*(?:\\(([a-zA-Z]{2,5})\\)|([a-zA-Z]{2,5})\\s*(?:\\||:|-|–|»)|(us|usa|uk|ca|au)\\s)", RegexOption.IGNORE_CASE)

    /** The flag emoji's country ("🇺🇸" → us), if [s] has one. */
    private fun flag(s: String): String? {
        var i = 0
        while (i < s.length - 3) {
            val a = s.codePointAt(i)
            if (a in 0x1F1E6..0x1F1FF) {
                val b = s.codePointAt(i + 2)
                if (b in 0x1F1E6..0x1F1FF) {
                    val code = "${'a' + (a - 0x1F1E6)}${'a' + (b - 0x1F1E6)}"
                    return CODES[code] ?: if (code == "gb") "uk" else code
                }
            }
            i += Character.charCount(a)
        }
        return null
    }

    /**
     * The channel's country, null when nothing says: the category first (a flag, "US | Sports", "AM | USA |", "TV Guide
     * (Canada)"), then a US call sign, then the name ("UK: …", "(AU) …", "US ESPN"). The category goes first because a
     * name's "CA:" can be California ("CA: LOS ANGELES: UNIMÁS 46 KFTR-DT" in "US| LATIN UNIMAS").
     */
    fun country(name: String, group: String): String? {
        if (US_SPANISH.containsMatchIn(group) || US_SPANISH.containsMatchIn(name)) return "us"
        flag(group)?.let { return it }
        val g = group.lowercase()
        for (part in g.split('|', ':', '-', '–', '»', '(', ')', '[', ']').map { it.trim() }) CODES[part]?.let { return it }
        for ((w, c) in WORDS) if (g.contains(w) && wordRx(w).containsMatchIn(g)) return c
        if (callSign(name, group) != null) return "us"
        flag(name)?.let { return it }
        NAME_CODE.find(name)?.let { m -> CODES[(m.groupValues[1] + m.groupValues[2] + m.groupValues[3]).lowercase()]?.let { return it } }
        return null
    }

    // ---------------------------------------------------------------- matching
    private val SEPARATOR = Regex("^[\\s#*=~_\\-–—|.]*$|^\\s*#{2,}|#{3,}\\s*$")
    /** A heading the provider puts in the list ("##### ENTERTAINMENT #####"): not a channel. */
    fun isSeparator(name: String) = SEPARATOR.containsMatchIn(name) || name.contains('⬇')

    private val CALL = Regex("(?<![A-Za-z])([KW][A-Z]{3})(?:-?(?:DT|TV|LD|CD|CA)\\d?)?(?![A-Za-z])")
    private val NOT_CALLS = setOf("KIDS", "WEST", "WILD", "WIFE", "WORK", "WISH", "KING", "KICK", "WOOD", "WARS", "WAVE", "WEEK", "WIND", "WINE", "WEAR", "WALK", "WALL", "WAKE", "KEEP", "KISS", "WOOF", "WOKE")
    private val NETWORK = Regex("(?<![A-Za-z])(?:ABC|NBC|CBS|FOX|CW|PBS|MNT|MYNETWORK|MY ?TV|TELEMUNDO|UNIVISION|UNIM[AÁ]S|ION|IND|INDEPENDENT)(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val LOCAL_GROUP = Regex("local|affiliate|network\\s*\\(|\\bota\\b|(?:^|\\|)\\s*(?:abc|nbc|cbs|fox|cw|pbs|mynetwork\\s*tv)(?:\\s*&\\s*my)?\\s*$", RegexOption.IGNORE_CASE)
    /** A network station named by its city: "NBC [Chicago]", "CBS (Denver)". */
    private val LOCAL_NAME = Regex("^\\s*(?:US\\s*[:|\\-]?\\s*)?(?:ABC|NBC|CBS|FOX|CW|PBS)\\s*(?:\\d{1,2}\\b|\\d*\\s*[\\[(]\\s*[A-Za-z])", RegexOption.IGNORE_CASE)

    /** Words that only look like a call sign ("WEST", "KIDS"). */
    internal fun notACall(letters: String) = letters in NOT_CALLS
    /** A category for local stations. */
    internal fun isLocalGroup(group: String) = LOCAL_GROUP.containsMatchIn(group)
    /** A two-letter country code as this app names it ("gb" → uk), null when it isn't one it knows. */
    internal fun countryOfCode(code: String): String? = CODES[code.lowercase()]

    /** A local station's call sign ("WDAY"), when the name has one with a network or the category is for locals. */
    fun callSign(name: String, group: String): String? {
        val m = CALL.findAll(name).map { it.groupValues[1] }.firstOrNull { it !in NOT_CALLS } ?: return null
        return if (NETWORK.containsMatchIn(name) || LOCAL_GROUP.containsMatchIn(group)) m else null
    }

    private val COUNTRY_WORD = Regex("^(?:us|usa|uk|ca|au)\\s+", RegexOption.IGNORE_CASE)
    private val FEED = Regex("(?<![a-z0-9])(?:east|eastern|feed|channel|tv|network|hd\\d?)(?![a-z0-9])")

    /** The name to match on: [ChannelMerge.key] without a country word, the East feed's "East" or symbols. */
    fun nameKey(name: String): String {
        var s = ChannelMerge.key(COUNTRY_WORD.replace(name.trim(), ""))
        s = COUNTRY_WORD.replace(s, "")
        s = s.replace(MARKER, " ") // provider markers: (H), (D)
        s = s.replace(FEED, " ")
        s = s.replace(NON_ALNUM, "")
        // One channel, several spellings (Nov 29, 2026: "SHO X BET" and "Show X BET").
        for ((from, to) in ALIASES) if (s.startsWith(from)) { s = to + s.removePrefix(from); break }
        return s
    }

    private val ALIASES = listOf("showtime" to "sho", "showxbet" to "shoxbet")

    // ---------------------------------------------------------------- common categories
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    /**
     * Adult content (Nov 29, 2026, owner: "adult" alone in a channel's name isn't adult content, e.g. Adult Swim). A
     * category counts when its name is an adult one ("ADULT", "ADULT PREMIUM", "For Adults", "XXX | Adults"); a channel
     * when its name carries a clear marker (XXX, porn, 18+, an adult studio's name).
     */
    private val R_ADULT_GROUP = rx("^\\W*(?:xxx\\b|adults?\\b(?!\\s*swim)|for\\s+adults\\b|18\\s*\\+)|\\|\\s*(?:xxx|adults?)\\s*$|\\bxxx\\b")
    private val R_ADULT_NAME = rx("\\bxxx\\b|\\bporn|(?:^|\\s)18\\s*\\+|playboy|hustler|brazzers|bangbros|penthouse|\\bvivid\\s*(?:tv|red)|redlight|\\bdorcel|private\\s*tv|\\berotic")
    fun isAdult(name: String, group: String) = R_ADULT_GROUP.containsMatchIn(group) || R_ADULT_NAME.containsMatchIn(name)
    private val R_SPANISH = rx("español|espanol|spanish|latino|latin\\b|deportes|telemundo|univision|unimas|galavision|\\btudn\\b|estrella|azteca|televisa|\\bcnn\\s*en\\s*espa")
    private val R_KIDS = rx("\\bkids?\\b|cartoon|disney|nick(?:elodeon|\\s*jr|toons)?\\b|boomerang|baby\\s*tv|babyfirst|pbs\\s*kids|universal\\s*kids|duck\\s*tv|\\bteen|toon|sprout|nat\\s*geo\\s*kids|discovery\\s*family")
    private val R_NEWS = rx("\\bnews|cnn|msnbc|cnbc|bloomberg|weather|c-?span|newsmax|\\bhln\\b|fox\\s*business|sky\\s*news|bbc\\s*world|al\\s*jazeera|\\bcheddar|\\bnewsnation|\\bcbsn|\\bcourt\\s*tv|\\bfbn\\b|\\bbusiness")
    private val R_SPORTS = rx("sport|espn|\\bfs[12]\\b|fox\\s*soccer|\\bnfl\\b|\\bnba\\b|\\bmlb\\b|\\bnhl\\b|\\bnba\\s*tv|golf|tennis|\\bbtn\\b|big\\s*ten|\\bsec\\s*net|\\bacc\\s*net|pac-?12|tsn|sportsnet|dazn|bein|tnt\\s*sports|racing|\\bwwe\\b|\\bufc\\b|fight|boxing|olympic|soccer|football|baseball|hockey|basketball|cricket|rugby|motor|\\bnascar|\\bf1\\b|\\bmsg\\b|\\bnesn\\b|\\byes\\s*network|marquee|\\bsny\\b|bally|\\bstadium\\b|\\bfanduel|\\btvg\\b|outdoor|\\bsportsman")
    private val R_MOVIES = rx("\\bsho\\b|\\bshow\\s*x\\s*bet|movie|cinema|\\bhbo|showtime|starz|cinemax|\\bepix|\\bmgm|\\btcm\\b|\\bflix|\\bmax\\b|film|hallmark\\s*mov|lifetime\\s*mov|\\bifc\\b|sundance|\\bthriller|\\bfxm\\b")
    private val R_MUSIC = rx("music|\\bmtv|\\bvh1|\\bcmt\\b|\\bbet\\s*jams|\\bfuse\\b|\\baxs\\b|stingray|\\bradio\\b|\\bhits\\b|\\bconcert|\\bjams\\b|\\bvevo")
    private val R_DOCS = rx("discovery|nat\\s*geo|national\\s*geographic|history|science|animal\\s*planet|smithsonian|documentar|\\bdocu|\\bdiy\\b|\\bnature|\\bplanet|\\bcuriosity|\\bmagnolia|\\bhistory|\\bahc\\b|\\bvice\\b|destination\\s*america")
    private val R_FAITH = rx("church|gospel|faith|christian|\\btbn\\b|\\bewtn|daystar|\\bgod\\b|\\bbible|\\bcatholic|\\bislam|\\bquran|\\bhillsong|\\binspiration|\\bcbn\\b|\\bsalt\\s*\\+|\\bcornerstone")
    // Leagues and sports, most specific first. Checked on an event slot's name (what it shows now), then its category.
    private val SPORT_RULES: List<Pair<String, Regex>> = listOf(
        "NFL" to "\\bnfl\\b|sunday\\s*ticket|red\\s*zone|monday\\s*night\\s*football|thursday\\s*night\\s*football",
        "College football" to "ncaa\\s*f(?:oot)?b?|\\bncaaf\\b|college\\s*football|\\bcfb\\b",
        "College basketball" to "ncaa\\s*b|\\bncaab\\b|ncaam|ncaaw|college\\s*basketball|march\\s*madness|women'?s\\s*college\\s*basketball",
        "High school sports" to "high\\s*school|\\bnfhs",
        "College sports" to "ncaa|college|\\bbig\\s*ten\\b|\\bbtn\\b|\\bsec\\s*network|\\bacc\\s*network|flo\\s*college",
        "WNBA" to "wnba",
        "NBA" to "\\bnba\\b",
        "Basketball" to "basketball|euroleague|\\bnbl\\b",
        "Minor league baseball" to "\\bmilb",
        "MLB" to "\\bmlb",
        "NHL" to "\\bnhl\\b|center\\s*ice",
        "Hockey" to "\\bahl\\b|\\bohl\\b|\\bwhl\\b|qmjhl|\\bchl\\b|hockey",
        "MLS" to "\\bmls\\b",
        "Premier League" to "\\bepl\\b|premier\\s*league",
        "Champions League" to "champions\\s*league|\\bucl\\b",
        "Formula 1" to "formula\\s*1|\\bf1\\b",
        "NASCAR" to "nascar",
        "Motorsport" to "motogp|mxgp|indycar|dirtvision|\\brally|tt\\s*races|motorsport|supercross|\\bwrc\\b|formula",
        "UFC & MMA" to "\\bufc\\b|\\bmma\\b|fight\\s*pass|\\bpfl\\b|bellator",
        "Boxing" to "boxing|triller",
        "Wrestling" to "\\bwwe\\b|\\baew\\b|wrestling",
        "Golf" to "golf|\\bpga\\b|\\bliv\\s*golf",
        "Tennis" to "tennis|\\batp\\b|\\bwta\\b|wimbledon",
        "Rugby" to "rugby|\\bnrl\\b|super\\s*league",
        "Cricket" to "cricket",
        "Horse racing" to "horse\\s*racing|\\btvg\\b",
        "Soccer" to "soccer|uefa|fifa|la\\s*liga|laliga|bundesliga|serie\\s*a|ligue\\s*1|championship|league\\s*(?:one|two)|national\\s*league|\\bspfl|scottish|fa\\s*cup|\\befl\\b|ifollow|a-league|liga\\s*portugal|world\\s*cup|\\bloi\\b|\\bnifl|cymru|\\bfootball\\b",
        "More sports" to "\\bafl\\b|\\bgaa|darts|\\bpdc\\b|\\bpool\\b|poker|snooker|\\bwst\\b|volley|cycling|athletics|olympic|lacrosse|\\bpll\\b|bowling|\\bnll\\b|\\bufl\\b|\\bcfl\\b|canadian\\s*football",
    ).map { (n, r) -> n to Regex(r, RegexOption.IGNORE_CASE) }

    /** The league or sport [s] names, if any. */
    private fun sport(s: String): String? = SPORT_RULES.firstOrNull { it.second.containsMatchIn(s) }?.first

    /** The streaming service a category is for ("🔴 ESPN+ ⱽᴵᴾ", "AM | USA | ESPN PLUS" → ESPN+), if any. */
    fun service(group: String): String? = SERVICES.firstOrNull { it.second.containsMatchIn(group) }?.first

    /** An event slot's category: its service's, else the sport its name or category names, else PPV & live events. */
    fun eventCategory(name: String, group: String): String = sport(group) ?: service(group) ?: sport(name) ?: EVENTS

    private val R_ALWAYS = rx("24/7|24-7|\\b247\\b|\\bnon-?stop|\\bmarathon|pluto|\\btubi\\b|\\bsamsung\\s*tv\\s*plus|\\bxumo|\\bfast\\s*channels?|\\broku\\s*channels?|prime\\s*channels?")

    /** A 24/7 category ("24/7 Channels", "AM | USA | 24/7"): its channels are never event slots. */
    fun isAlwaysOnGroup(group: String) = ALWAYS_ON_GROUP.containsMatchIn(group)
    // Dec 3, 2026: patterns built once (they were built for every channel: slow on a Fire TV with 20,000 channels).
    private val ALWAYS_ON_GROUP = Regex("24\\s*/\\s*7|24-7|\\b247\\b")
    private val CHANNELS_WORD = Regex("channels?\\b", RegexOption.IGNORE_CASE)
    private val MARKER = Regex("\\((?:h|d|s|b)\\)")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}+]")
    private val WORD_RX = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private fun wordRx(w: String) = WORD_RX.getOrPut(w) { Regex("(?<![a-z])" + Regex.escape(w) + "(?:s|n)?(?![a-z])") }

    /** The common category for a channel in [country] (the guide's [home] country or another). */
    fun category(name: String, group: String, country: String?, home: String?): String {
        val both = "$group  $name"
        if (isAdult(name, group)) return ADULT
        if (isAlwaysOnGroup(group)) return ALWAYS_ON
        // A league's category ("USA NBA", "US | NFL Teams", "GERMAN BUNDESLIGA"): that sport, whatever the country; a
        // streaming service's ("AM | USA | PEACOCK"; not "Peacock Channels", which are always-on channels): that service.
        sport(group)?.let { return it }
        service(group)?.takeIf { !CHANNELS_WORD.containsMatchIn(group) }?.let { return it }
        if (country != null && home != null && country != home) return COUNTRY_NAMES[country] ?: country.uppercase()
        if (callSign(name, group) != null || LOCAL_NAME.containsMatchIn(name)) return LOCALS
        if (R_SPANISH.containsMatchIn(both)) return SPANISH
        // The name first (a sports channel in a provider's "Entertainment" category is Sports), then the category.
        for (src in listOf(name, group)) {
            when {
                R_KIDS.containsMatchIn(src) -> return KIDS
                // Nov 29, 2026 (owner): a local station isn't News for "news" in its name.
                R_NEWS.containsMatchIn(src) -> return if (LOCAL_GROUP.containsMatchIn(group)) LOCALS else NEWS
                R_SPORTS.containsMatchIn(src) -> return if (src === name) (leagueNetwork(name) ?: SPORTS) else SPORTS
                R_MOVIES.containsMatchIn(src) -> return MOVIES
                R_MUSIC.containsMatchIn(src) -> return MUSIC
                R_DOCS.containsMatchIn(src) -> return DOCS
                R_FAITH.containsMatchIn(src) -> return RELIGIOUS
            }
        }
        if (R_ALWAYS.containsMatchIn(both)) return ALWAYS_ON
        if (LOCAL_GROUP.containsMatchIn(group)) return LOCALS
        return ENTERTAINMENT
    }

    /** A channel named for one league ("NFL Network", "NBA TV", "MLB Network", "Golf Channel"): that league's category. */
    private fun leagueNetwork(name: String): String? = sport(name)?.takeIf { it != "Soccer" && it != "More sports" && it != "College sports" }

    // ---------------------------------------------------------------- shared maps (Nov 29, 2026)
    /**
     * A shared channel map for one playlist's catalog, from avidviewer.app: channel id (the part of the key after the
     * playlist id) → its category and, for a copy, the id of the channel it's shown as. Built by an admin's TV with
     * [mapOf]; the admin's fixes ([overrides], channel id → category) are applied on top.
     */
    class ChannelMap(val id: String, val rev: Long, private val cats: List<String>, private val cat: HashMap<String, Int>,
                     private val shown: HashMap<String, String>, private val overrides: Map<String, String>,
                     private val join: Map<String, String> = emptyMap(), private val split: Set<String> = emptySet(),
                     private val rename: Map<String, String> = emptyMap(),
                     /** The admin's category order (the guide shows these first, in this order). */
                     val order: List<String> = emptyList(),
                     /** Dec 4, 2026 (owner): the admin's channel names (channel id → name), for every account. */
                     private val names: Map<String, String> = emptyMap()) {
        val size get() = cat.size
        // Nov 29, 2026: the admin's fixes, applied as the website does (maps.js effective()): a split copy is its own
        // channel; a joined channel is shown as the one it joins; categories can be moved and renamed.
        private fun built(chId: String) = shown[chId] ?: chId
        /** The id of the channel [chId] is shown as (itself unless it's a copy or joined to another). */
        fun shownId(chId: String): String {
            var x = chId
            repeat(8) {
                if (x in split) return x
                val j = join[x]
                if (j != null) { x = j; return@repeat }
                val b = built(x)
                if (b == x) return x
                x = b
            }
            return x
        }
        private fun base(chId: String) = cat[chId]?.let { cats.getOrNull(it) }
        /** The admin's name for the channel [chId] is shown as (or for [chId] itself), if any. */
        fun nameOf(chId: String): String? = if (names.isEmpty()) null else names[shownId(chId)] ?: names[chId]
        /** The channel's category, null when the map doesn't have it (a channel added since it was built). */
        fun categoryOf(chId: String): String? {
            if (chId !in cat) return null
            val sid = shownId(chId)
            val c = overrides[sid] ?: overrides[chId] ?: base(sid) ?: base(chId) ?: return null
            return rename[c] ?: c
        }

        companion object {
            /**
             * From the website's answer: {"id","rev","overrides":{"cat":{},"join":{},"split":{},"rename":{},"order":[],"name":{}},
             * "map":{"cats":[],"ch":{id: n | [n, shownId]}}}.
             */
            fun parse(text: String): ChannelMap? = runCatching {
                val o = org.json.JSONObject(text)
                val m = o.getJSONObject("map")
                val ca = m.getJSONArray("cats")
                val cats = (0 until ca.length()).map { ca.getString(it) }
                val ch = m.getJSONObject("ch")
                val cat = HashMap<String, Int>(ch.length() * 2); val shown = HashMap<String, String>()
                for (k in ch.keys()) {
                    val v = ch.get(k)
                    if (v is org.json.JSONArray) { cat[k] = v.optInt(0); v.optString(1).takeIf { it.isNotBlank() && it != k }?.let { shown[k] = it } }
                    else cat[k] = (v as? Number)?.toInt() ?: continue
                }
                val ov = o.optJSONObject("overrides")
                fun strMap(name: String) = ov?.optJSONObject(name)?.let { j -> j.keys().asSequence().associateWith { j.optString(it) } }.orEmpty()
                val split = ov?.optJSONObject("split")?.let { j -> j.keys().asSequence().filter { j.optBoolean(it) }.toSet() }.orEmpty()
                val order = ov?.optJSONArray("order")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                ChannelMap(o.optString("id"), o.optLong("rev"), cats, cat, shown, strMap("cat"), strMap("join"), split, strMap("rename"), order, strMap("name").filterValues { it.isNotBlank() })
            }.getOrNull()
        }
    }

    /**
     * Builds the shared map for one playlist's channels with the rules (each channel's category, and for a copy the
     * channel it's shown as): {"cats":[names],"ch":{id: catIndex | [catIndex, shownId]}}. Event slots are left out:
     * their names change daily, so TVs place them with the rules.
     */
    fun mapOf(channels: List<Channel>, uhd: Boolean): org.json.JSONObject {
        val r = build(listOf(channels), listOf(""), uhd)
        val cats = ArrayList<String>(); val idx = HashMap<String, Int>()
        val ch = org.json.JSONObject()
        fun id(c: Channel) = c.key.substringAfter(':')
        for (c in r.channels) {
            if (ChannelMerge.isEvent(c.name, r.rawGroups[c.key] ?: c.group) && !isAlwaysOnGroup(r.rawGroups[c.key] ?: c.group)) continue
            val n = idx.getOrPut(c.group) { cats.add(c.group); cats.size - 1 }
            ch.put(id(c), n)
            r.versions[c.key]?.drop(1)?.forEach { v -> ch.put(id(v), org.json.JSONArray().put(n).put(id(c))) }
        }
        return org.json.JSONObject().put("cats", org.json.JSONArray(cats)).put("ch", ch)
    }

    // ---------------------------------------------------------------- the guide
    private class Entry(var group: String, val order: Int, val fixed: Boolean = false) { val copies = ArrayList<Int>(2) }

    /**
     * Nov 29, 2026 (owner): every copy says where the channel belongs, the first playlist's first. A vague answer
     * (Entertainment, from a category like "🥏 DirecTV") gives way to a specific one from another copy ("PREMIUM
     * MOVIES" → Movies, "NEWS NETWORKS" → News); 24/7 likewise.
     */
    private fun better(now: String, other: String): String = when {
        // A copy known to be a local station keeps the channel with the locals (not News for "news" in a name).
        other == LOCALS && now == NEWS -> LOCALS
        (now == ENTERTAINMENT || now == ALWAYS_ON) && other != ENTERTAINMENT && other != ALWAYS_ON && other != ADULT -> other
        else -> now
    }

    /**
     * [lists]: the live playlists' channels, the account's first playlist first; [names]: their names. [keep]: whether a
     * channel of (playlist id, its own category) may be shown (hidden categories and Kids rules on the TV and website).
     * [uhd]: the TV shows 4K. [combine] off: nothing is combined (common categories still apply).
     */
    fun build(
        lists: List<List<Channel>>, names: List<String>, uhd: Boolean, combine: Boolean = true,
        keep: (String, String) -> Boolean = { _, _ -> true },
        /** Shared maps by playlist id: those playlists' channels are placed by the map, not the rules. */
        maps: Map<String, ChannelMap> = emptyMap(),
    ): Result {
        fun pidOf(c: Channel) = c.key.substringBefore(':')
        // With only mapped playlists, nothing has to be matched by name (the fast path for most TVs).
        val namesNeeded = lists.any { l -> l.firstOrNull()?.let { maps[pidOf(it)] } == null }
        // The guide's own country: the one most channels name.
        val seen = HashMap<String, Int>()
        if (namesNeeded) lists.forEach { l -> if (l.firstOrNull()?.let { maps[pidOf(it)] } == null) l.forEach { c -> country(c.name, c.group)?.let { seen[it] = (seen[it] ?: 0) + 1 } } }
        val home = seen.maxByOrNull { it.value }?.key
        val all = ArrayList<Channel>()
        val rank = ArrayList<Int>()
        val entries = ArrayList<Entry>()
        val byKey = HashMap<String, Entry>()
        val byGuide = HashMap<String, Entry>() // same playlist, same guide id
        var order = 0
        lists.forEachIndexed { r, l ->
            for (c in l) {
                if (isSeparator(c.name) || !keep(pidOf(c), c.group)) continue
                val i = all.size
                all.add(c); rank.add(r)
                // A mapped channel: its category and the channel it's a copy of come from the map.
                val map = maps[pidOf(c)]
                val mapCat = map?.categoryOf(c.key.substringAfter(':'))
                if (map != null && mapCat != null) {
                    val mk = "map:${map.id}:${map.shownId(c.key.substringAfter(':'))}"
                    val e = if (combine) byKey[mk] else null
                    if (e != null) { e.copies.add(i); continue }
                    val ne = Entry(mapCat, order++, fixed = true).also { it.copies.add(i) }
                    entries.add(ne)
                    byKey[mk] = ne
                    // Other (unmapped) playlists' copies find it by name.
                    if (namesNeeded && combine) {
                        val cc = country(c.name, c.group) ?: home
                        val call = callSign(c.name, c.group)
                        val k = if (call != null) "call:$call" else nameKey(c.name).let { if (it.isEmpty()) "" else "$cc:$it" }
                        if (k.isNotEmpty()) byKey.putIfAbsent(k, ne)
                    }
                    continue
                }
                if (!isAlwaysOnGroup(c.group) && ChannelMerge.isEvent(c.name, c.group)) {
                    // Never combined; in the sport's category (every playlist's slots together, the first playlist's first).
                    val g = if (isAdult(c.name, c.group)) ADULT else eventCategory(c.name, c.group)
                    entries.add(Entry(g, order++).also { it.copies.add(i) })
                    continue
                }
                val cc = country(c.name, c.group) ?: home
                val call = callSign(c.name, c.group)
                val k = if (call != null) "call:$call" else nameKey(c.name).let { if (it.isEmpty()) "" else "$cc:$it" }
                val epg = c.epgId?.trim()?.lowercase().orEmpty().let { if (it.isEmpty()) "" else pidOf(c) + "\u0001" + it }
                val e = if (!combine) null else (if (k.isNotEmpty()) byKey[k] else null) ?: (if (epg.isNotEmpty()) byGuide[epg] else null)
                if (e != null) {
                    e.copies.add(i)
                    if (!e.fixed) e.group = better(e.group, category(c.name, c.group, cc, home))
                    if (k.isNotEmpty()) byKey.putIfAbsent(k, e)
                    if (epg.isNotEmpty()) byGuide.putIfAbsent(epg, e)
                    continue
                }
                val ne = Entry(category(c.name, c.group, cc, home), order++).also { it.copies.add(i) }
                entries.add(ne)
                if (k.isNotEmpty()) byKey[k] = ne
                if (epg.isNotEmpty()) byGuide[epg] = ne
            }
        }
        // Categories: the common ones in their order, other countries by name, then events as found, Adult last.
        val countries = COUNTRY_NAMES.values.toSet()
        // The admin's order (from a shared map) comes first.
        val adminOrder = maps.values.firstOrNull { it.order.isNotEmpty() }?.order.orEmpty()
        fun catRank(g: String): Int = when {
            adminOrder.indexOf(g) >= 0 -> -10_000 + adminOrder.indexOf(g)
            g == ADULT -> 3000
            ORDER.indexOf(g) >= 0 -> ORDER.indexOf(g)
            g in countries -> 100
            else -> 1000
        }
        val firstOf = HashMap<String, Int>()
        entries.forEach { firstOf.putIfAbsent(it.group, it.order) }
        val sorted = entries.sortedWith(compareBy<Entry>({ catRank(it.group) }, { if (catRank(it.group) == 100) it.group else "" }, { firstOf[it.group] ?: 0 }, { it.order }))
        val out = ArrayList<Channel>(sorted.size)
        val versions = HashMap<String, List<Channel>>()
        val rawGroups = HashMap<String, String>()
        val guideFrom = HashMap<String, Channel>()
        for (e in sorted) {
            val ordered = if (e.copies.size == 1) e.copies else
                e.copies.sortedWith(compareBy<Int> { rank[it] }.thenBy { if (ChannelMerge.isStreamingService(all[it].group)) 1 else 0 }
                    .thenByDescending { ChannelMerge.quality(all[it].name, uhd) }.thenBy { it })
            val best = all[ordered.first()]
            val logo = ChannelMerge.logoOf(ordered.map { all[it] })
            val sameGuide = if (best.epgId.isNullOrBlank()) ordered.map { all[it] }.firstOrNull { !it.epgId.isNullOrBlank() && pidOf(it) == pidOf(best) }?.epgId else null
            val shown = if (best.group == e.group && logo == best.logo && sameGuide == null) best
                else best.copy(group = e.group, logo = logo, epgId = sameGuide ?: best.epgId)
            if (best.group != e.group) rawGroups[shown.key] = best.group
            if (shown.epgId.isNullOrBlank()) ordered.map { all[it] }.firstOrNull { !it.epgId.isNullOrBlank() }?.let { guideFrom[shown.key] = it }
            out.add(shown)
            if (ordered.size > 1) versions[shown.key] = listOf(shown) + ordered.drop(1).map { all[it] }
        }
        return Result(out, versions, rawGroups, guideFrom)
    }
}
