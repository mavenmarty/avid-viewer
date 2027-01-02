package com.avidviewer.tv.ui

import android.app.Application
import android.text.format.DateFormat
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.avidviewer.tv.data.Channel
import com.avidviewer.tv.data.ServerAddresses
import com.avidviewer.tv.data.EventNames
import com.avidviewer.tv.data.Catalog
import com.avidviewer.tv.data.EpgSource
import com.avidviewer.tv.data.GuideChannel
import com.avidviewer.tv.data.ChannelList
import com.avidviewer.tv.data.LocalSuggest
import com.avidviewer.tv.data.Suggestion
import com.avidviewer.tv.data.HistoryEntry
import com.avidviewer.tv.data.M3u
import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.Prefs
import com.avidviewer.tv.data.Program
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.data.USER_AGENT
import com.avidviewer.tv.data.Episode
import com.avidviewer.tv.data.Crypto
import com.avidviewer.tv.data.Tmdb
import com.avidviewer.tv.data.Title
import com.avidviewer.tv.data.WatchProvider
import com.avidviewer.tv.data.WhereToWatch
import com.avidviewer.tv.data.VodInfo
import com.avidviewer.tv.data.Updater
import com.avidviewer.tv.data.Game
import com.avidviewer.tv.data.ChannelMatch
import com.avidviewer.tv.data.VodItem
import com.avidviewer.tv.data.XtreamVod
import com.avidviewer.tv.data.Weather
import com.avidviewer.tv.data.WeatherService
import com.avidviewer.tv.data.Net
import com.avidviewer.tv.data.Profile
import com.avidviewer.tv.data.ProfileSet
import com.avidviewer.tv.data.Kids
import com.avidviewer.tv.data.Xmltv
import com.avidviewer.tv.data.Xtream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** The kind of a title played by the Plex connection test: nothing about it is remembered. */

enum class Screen { SEARCH, CONTINUE, DISCOVER, FAVORITES, LIVE, GUIDE, SPORTS, MOVIES, SERIES, MANAGE, PLAYLISTS, SETTINGS, PLAYER, RECORDINGS }

/** Where full-screen Up/Down and Channel Up/Down move: the group the user came from, or Favorites. */
enum class PlayContext { GROUP, FAVORITES, SPORTS }

/**
 * Left navigation depth.
 * FULL: menu with icons and labels. COLLAPSED: icons only (plus the playlist tree on Live TV / TV Guide).
 * GROUPS: menu hidden; the active playlist's categories are the left navigation.
 */
enum class NavMode { FULL, COLLAPSED, GROUPS }

/** The combined Favorites category shown first in the TV Guide. */
enum class GuideFocus {
    TOP, KEEP, CURRENT,
    /** The first channel fully on screen (▶ from the category list). */
    VISIBLE,
}

/** How many days of guide a download keeps (the guide scrolls as far as its data goes, up to this). */
const val GUIDE_DAYS = 7
/** 1.18.0: the live card in Continue watching is a [VodItem] of this kind, keyed [LIVE_PREFIX] + channel key. */
const val LIVE_KIND = "live"
/** Movies and Series categories that are TMDB genres: "genre:28" (Nov 21, 2026). */
const val GENRE_CAT = "genre:"
/** The start-up screen stays at least this long, and at most [SPLASH_MAX_MS]. Nov 21, 2026. */
const val SPLASH_MIN_MS = 1_500L
const val SPLASH_MAX_MS = 5_000L
/** Tests: the quiet start runs as on a TV (it's skipped in tests otherwise). */
@Volatile internal var quietStartInTests = false

/** A quiet start ends once the video has played steadily this long… Nov 21, 2026. */
const val QUIET_PLAYING_MS = 30_000L
/** …or nothing has played for this long, or at the latest after [QUIET_MAX_MS]. */
const val QUIET_IDLE_MS = 30_000L
const val QUIET_MAX_MS = 120_000L

/** No video on screen for this long (another screen): the stream stops. Nov 21, 2026. */
const val PARK_SCREEN_MS = 10_000L
/** The main menu open over the Guide or Sports for this long: the stream stops. */
const val PARK_MENU_MS = 1_500L
/** Sorts for Movies, Series and Discover (Nov 22, 2026). */
val VOD_SORTS = listOf("added", "az", "rating")
/** The categories above the provider's (or the genres) in Movies and Series. */
// Nov 26, 2026 (owner): Continue watching moved to the main menu (one place for live TV, series and movies).
val VOD_SPECIALS = listOf("All", "Recently added", "My List")
/** 1.18.0: how channels and lists are sorted. */
const val SORT_PROVIDER = "provider"
/** How long after start Sports' schedules and channels are loaded in the background. */
const val SPORTS_PRELOAD_AFTER = 120_000L
/** After hiding or showing channels, how long to wait for more changes before the guide is downloaded again. */
const val GUIDE_WANTED_SETTLE = 20_000L
/** #29: how long a channel the provider refused stays marked in the guide. */
const val FAILED_MARK_MS = 24 * 3600_000L
const val SORT_AZ = "az"
const val SORT_MANUAL = "manual"
const val LIVE_PREFIX = "live|"
/** A live channel is shared with the profile's other TVs after this long on it. */
const val LIVE_AFTER = 2 * 60_000L
/** What the live entry's item id is made from: one entry per profile. */
const val LIVE_MATCH = "l|live"
/** 1.18.0's live card in Continue watching (Nov 26, 2026: replaced by the TV Guide's Recent list). */
const val LIVE_CARD = false
/** Tests: whether a new view model opens on Continue watching at launch like on a TV. */
@Volatile internal var OPEN_ON_CONTINUE_IN_TESTS = false

/** Dec 2, 2026 (owner): the app opens on Continue watching (in tests only when [OPEN_ON_CONTINUE_IN_TESTS]). */
internal fun opensOnContinue() = android.os.Build.FINGERPRINT != "robolectric" || OPEN_ON_CONTINUE_IN_TESTS

const val FAV_GROUP = "\u2605favorites"
/**
 * Nov 26, 2026: Continue watching (main menu) › Live TV: the last [RECENT_MAX] live channels this profile watched, on
 * any of its TVs, newest first (it replaces 1.18.0's live card in Movies and Series › Continue watching).
 */
const val RECENT_MAX = 10
/** What a Recent entry's history item id is made from: [RECENT_MATCH] + the playlist's account id + ":" + channel id. */
const val RECENT_MATCH = "l|r|"
/** Group id prefix for the user's own channel lists: LIST_PREFIX + list id. */
const val LIST_PREFIX = "\u2605list:"

/** True for Favorites and the user's own lists (collections of channels from any playlist). */
fun isListGroup(g: String?) = g != null && (g == FAV_GROUP || g.startsWith(LIST_PREFIX))

data class GroupInfo(val raw: String, val name: String, val count: Int, val hidden: Boolean)

/** One search result. Channel and program hits tune [channelKey]; movie/episode hits play [vod]; series hits open episodes. */
data class Hit(val kind: String, val playlistId: String, val title: String, val detail: String, val logo: String?, val channelKey: String? = null, val vod: VodItem? = null)

data class PlaylistHits(val playlist: Playlist, val stations: List<Hit>, val programs: List<Hit>, val movies: List<Hit>, val series: List<Hit>) {
    val total get() = stations.size + programs.size + movies.size + series.size
}

@OptIn(UnstableApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)

    /**
     * Dec 25, 2026 (owner): channel key → the guide channel of the same name, for channels whose own guide id is missing
     * or has no listings ([com.avidviewer.tv.data.GuideMatch]); worked out as each playlist's guide downloads. A plain
     * lookup here: [epgIdOf] runs on the screen's thread for every channel.
     */
    private var autoGuide by mutableStateOf(runCatching { store.loadAutoGuides() }.getOrDefault(emptyMap()))
    /** A playlist removed, or now from another provider: its channel keys may mean other channels. */
    private fun forgetAutoGuide(pid: String) { autoGuide = autoGuide.filterKeys { !it.startsWith("$pid:") } }

    /** Movies and series of every playlist, on the device; screens read pages from it. */
    val catalog = com.avidviewer.tv.data.Catalog(app)
    /** Live channels and guide programmes of every playlist, in the same database. */
    val live = com.avidviewer.tv.data.LiveDb(catalog)
    /** One guide download per playlist at a time (declared before init, which can start one). */
    private val guideLocks = HashMap<String, kotlinx.coroutines.sync.Mutex>()
    /** Bumped whenever the catalog's contents or hidden flags change, so lists are read again. */
    var vodVersion by mutableStateOf(0); private set

    var playlists by mutableStateOf(store.loadPlaylists()); private set
    init {
        // 1.35.0: connections to Plex servers, shared with the picture loader (tests bring their own).
        if (com.avidviewer.tv.data.Plex.hub == null) com.avidviewer.tv.data.Plex.hub = com.avidviewer.tv.data.PlexStore(app).let { keep ->
            com.avidviewer.tv.data.PlexHub(keep, com.avidviewer.tv.data.PlexApi(keep.clientId, runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: ""))
        }
        com.avidviewer.tv.data.Plex.hub?.use(playlists)
    }
    private fun savePlaylists() { store.savePlaylists(playlists); com.avidviewer.tv.data.Plex.hub?.use(playlists) }

    // ---------------- profiles ----------------
    /**
     * At start ([ProfileSet.launch]): with a Kids profile on the device, Who's watching? (Kids behind it); otherwise the
     * last profile used, behind Who's watching? only when it's locked with its own PIN.
     */
    private val startup: Pair<ProfileSet, ProfileSet.Launch> = run {
        val existing = !store.isNewInstall()
        val s = store.loadProfiles().let { s0 -> s0.withThemes(existing)?.also { store.saveProfiles(it) } ?: s0 }
        val l = s.launch()
        store.profileId = l.id
        s.copy(active = l.id) to l
    }
    var profiles by mutableStateOf(startup.first); private set
    val profile: Profile get() = profiles.activeProfile
    /** The active profile's colour theme; every screen reads its colours through it ([C]). */
    val theme: Theme get() = Themes.of(profile.theme)
    init { C.source = { theme }; MenuKey.init(app) }
    // One Live TV load timings (see step()); declared before the first load, which starts while the view model is made.
    var liveLoadTimes by mutableStateOf<String?>(null)
    private val loadSteps = ArrayList<String>()
    private var combinedTimes = 0
    fun setTheme(id: String, p: Profile = profile) = profiles.get(p.id)?.let { updateProfile(it.copy(theme = id)) }
    /** Movies and Series layout for the profile: "grid", "featured" or "showcase". */
    // Nov 18, 2026: Featured is retired; the Grid now carries the highlighted title's artwork. A profile set to
    // Featured shows the Grid.
    /** Nov 22, 2026 (owner): one layout, the Grid; Movies, Series and Discover choose a sort instead. */
    val vodLayout: String get() = "grid"
    /** How Movies, Series and Discover sort for this profile: "added" (newest first), "az" or "rating". */
    val vodSort: String get() = profile.vodSort.takeIf { it in VOD_SORTS } ?: "added"
    fun setVodSort(s: String) { if (s in VOD_SORTS && s != vodSort) updateProfile(profile.copy(vodSort = s)) }
    /** Nov 24, 2026 (owner): Movies and Series lists show English and unmarked titles only (not My List, Continue watching or searches). */
    val vodEnglishOnly: Boolean get() = profile.englishOnly
    fun setVodEnglishOnly(on: Boolean) { if (on != vodEnglishOnly) updateProfile(profile.copy(englishOnly = on)) }
    fun setVodLayout(l: String) = updateProfile(profile.copy(vodLayout = l))
    /** The profile in use is a Kids profile: only its categories, no Settings, Discover or Sports. */
    val kidsMode: Boolean get() = profile.kids
    /** Who's watching? is on screen; nothing plays until a profile is chosen. */
    var choosingProfile by mutableStateOf(startup.second.choose); private set
    /** 1.15.0: the 5-second "Watching as Kids" splash at start (only when the app opens on a Kids profile). */
    var splashProfile by mutableStateOf(if (startup.second.splash) startup.second.id else null); private set
    fun dismissSplash() { splashProfile = null }
    /** Change profile on the splash: Who's watching? (a grown-up profile then asks for its PIN). */
    fun changeFromSplash() { splashProfile = null; askWhoIsWatching() }
    /** The profile switcher (from the main menu) is open. */
    var profileSwitcher by mutableStateOf(false)
    /** A PIN is being asked for: why, and what to do with a right one. */
    data class PinAsk(val title: String, val note: String, val avatar: Profile?, val check: (String) -> Boolean, val then: () -> Unit)
    var pinAsk by mutableStateOf<PinAsk?>(null); private set
    private var pinFails = 0
    private var pinLockedUntil = 0L

    /** The PIN dialog's answer: right → its action; wrong → false (5 wrong in a row wait a minute). */
    fun answerPin(pin: String): String? {
        val ask = pinAsk ?: return null
        val nowMs = System.currentTimeMillis()
        if (nowMs < pinLockedUntil) return "Too many tries. Wait ${((pinLockedUntil - nowMs) / 1000 + 1)} s."
        if (ask.check(pin)) { pinFails = 0; pinAsk = null; ask.then(); return null }
        pinFails++
        if (pinFails >= 5) { pinFails = 0; pinLockedUntil = nowMs + 60_000L; return "Too many tries. Wait a minute." }
        return "That PIN isn't right."
    }
    fun cancelPin() { pinAsk = null }

    /** Shows Who's watching? again (as at start); nothing plays until a profile is chosen. */
    fun askWhoIsWatching() { if (profiles.multiple) { recordWatch(); player.stop(); choosingProfile = true } }

    /** Asks for a parent's PIN, then runs [then]. Without a parent PIN set yet, runs it straight away. */
    fun withParentPin(why: String, then: () -> Unit) {
        if (profiles.list.none { it.isParent && it.hasPin }) { then(); return }
        pinAsk = PinAsk("Parent PIN", why, null, { profiles.isParentPin(it) }, then)
    }

    /** Opens profile [id] (from Who's watching? or the switcher), asking for its PIN when it has to. */
    fun chooseProfile(id: String) {
        val p = profiles.get(id) ?: return
        // #70: profile switches go in the playback log (which one by place, never its name).
        if (p.id != profile.id) runCatching { playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Profile switched: profile ${profiles.list.indexOf(p) + 1} of ${profiles.list.size}") }
        profileSwitcher = false
        if (p.id == profile.id && !choosingProfile) return
        if (profiles.needsPin(p)) {
            pinAsk = PinAsk(
                if (p.hasPin) "Enter ${p.name}'s PIN" else "Parent PIN to open ${p.name}",
                "",
                p, { profiles.unlocks(p, it) }, { openProfile(p.id) },
            )
        } else openProfile(p.id)
    }

    /** Switches to profile [id]: its favorites, lists, hidden items, history and limits. */
    private fun openProfile(id: String) {
        val target = profiles.get(id) ?: return
        openingJob?.cancel(); openingGroup = null
        recordWatch()
        if (id != profile.id) {
            player.stop(); player.clearMediaItems(); vodPlaying = null
            lastLive = null; curLive = null
            store.profileId = id
            profiles = profiles.copy(active = id, lastKids = if (target.kids) id else profiles.lastKids).also { store.saveProfiles(it) }
            prefs = store.loadPrefs()
            reorderSportChannels()
            history = store.loadHistory(); resume = store.loadResume(); watched = LinkedHashSet(store.loadWatched()); placeInfo = store.loadPlaceInfo()
            applyDiscoverStart()
            otherLive.clear(); playlistGroups = emptyMap(); favDataTick++
            applyProfileVodLimits()
            refreshRecent()
            // Nov 22, 2026 (beta report): searches belong to the profile that typed them; a Kids profile saw the
            // grown-up's Movies search. Every search box starts empty in the new profile.
            searchQuery = ""; searchResults = null; guideQuery = ""; guideSearchHits = GuideHits()
            vodQuery = mapOf("movie" to "", "series" to ""); vodNear.clear()
            // Ratings belong to the profile's own TMDB account.
            myRatings = emptyMap(); rateTarget = null; cancelTmdbLink()
            // Playlists limited to some profiles: what this profile sees may differ (1.14.0).
            if (playlists.any { it.profiles != null }) { resetVod(); reloadAfterActiveChange() }
        }
        choosingProfile = false; splashProfile = null
        // Start like at launch, on this profile's last channel.
        if (opensOnContinue()) { screen = Screen.CONTINUE; navMode = NavMode.COLLAPSED; entryFocusFor = Screen.CONTINUE; previewDeferred = true; cwFocusTick++ }
        else { screen = Screen.GUIDE; navMode = NavMode.GROUPS }
        vodDetail = null
        currentKey = null; selectedGroup = null; startupPreviewDone = false
        status = "Watching as ${target.name}"
        // One Live TV combines again for this profile (its hidden categories and Kids rules decide what's left out).
        if (acrossShown && oneLive) viewModelScope.launch { applyAcross(livePlaylists) }
        else if (channels.isNotEmpty()) { val chs = channels; viewModelScope.launch { applyChannelsAsync(chs) } }
        ensureFavoriteData()
    }

    /**
     * The catalog's hidden marks for the profile in use: its own hidden titles and categories, and for a
     * Kids profile everything outside its chosen categories (and any adult category). Run on a switch and
     * when a Kids profile's categories change; a background pass then picks each title's copy again.
     */
    private fun applyProfileVodLimits() {
        val p = profile
        val cats = prefs.vodHiddenCats
        val titles = prefs.vodHiddenTitles
        viewModelScope.launch {
            withContext(catalogWrites) {
                runCatching { catalog.applyHidden(cats, titles, if (p.kids) kidsVodAllowed(p) else null) }
                store.catalogProfile = p.id
            }
            vodVersion++
            regroupLater()
        }
    }

    private fun kidsVodAllowed(p: Profile): Set<String> = p.allowedVodCats.filterNot { Kids.isAdult(it.substringAfterLast('|')) }.toSet()

    /** A Kids profile may see live category [raw] of playlist [pid]. */
    private fun kidsAllowsGroup(pid: String, raw: String) =
        (hiddenId(pid, raw) in profile.allowedGroups) && !Kids.isAdult(raw)

    /** [c] can be shown and played by the profile in use. */
    fun channelAllowed(c: Channel): Boolean = !kidsMode || kidsAllowsGroup(c.key.substringBefore(':'), rawGroupOf(c))

    // ---- managing profiles (Settings › Profiles) ----
    private fun newProfileId() = "p" + java.lang.Long.toString(System.currentTimeMillis(), 36)

    /** Adds a profile; returns its id. A Kids profile starts with the categories whose names look made for children. */
    fun addProfile(name: String, kids: Boolean, color: Int): String {
        val id = newProfileId()
        val p = Profile(id, name.trim().ifEmpty { if (kids) "Kids" else "Profile" }, color, kids = kids, theme = com.avidviewer.tv.data.THEME_DEFAULT,
            allowedGroups = if (kids) suggestedKidsGroups() else emptySet(), allowedVodCats = if (kids) suggestedKidsVodCats() else emptySet())
        // A new grown-up profile starts with a copy of the owner's favorites and lists; Kids starts empty.
        if (!kids) store.savePersonal(id, com.avidviewer.tv.data.personalOf(store.loadPrefs(Profile.OWNER)).apply { remove("lastChannel"); remove("tmdbSessionEnc"); remove("tmdbUser") })
        else store.savePersonal(id, org.json.JSONObject())
        saveProfiles(profiles.copy(list = profiles.list + p))
        return id
    }

    fun updateProfile(p: Profile) {
        val before = profiles.get(p.id)
        saveProfiles(profiles.copy(list = profiles.list.map { if (it.id == p.id) p else it }))
        if (p.id == profile.id && before != null && (before.allowedVodCats != p.allowedVodCats || before.kids != p.kids)) applyProfileVodLimits()
        if (p.id == profile.id) favDataTick++
    }

    fun deleteProfile(id: String) {
        if (id == Profile.OWNER || id == profile.id) return
        store.deleteProfileData(id)
        saveProfiles(profiles.copy(list = profiles.list.filterNot { it.id == id }))
    }

    fun setStartMode(mode: String) = saveProfiles(profiles.copy(startMode = mode))

    /** The profile being edited in Settings › Profiles. */
    var editingProfile by mutableStateOf<String?>(null)

    /** Asks for a new 4-digit PIN twice, then gives it to [done]. */
    fun askNewPin(p: Profile, done: (String) -> Unit) {
        var first = ""
        pinAsk = PinAsk("New PIN for ${p.name}", "4 digits. You'll enter it twice.", p, { first = it; true }) {
            pinAsk = PinAsk("Enter the new PIN again", "", p, { it == first }) { done(first) }
        }
    }

    fun setProfilePin(id: String, pin: String?) { profiles.get(id)?.let { updateProfile(it.withPin(pin)) } }

    /**
     * Adds a Kids profile. Kids opens without a PIN and every other profile needs one, so when no parent
     * has a PIN yet the owner sets one first.
     */
    fun addKidsProfile(name: String, color: Int, done: (String) -> Unit = {}) {
        // Nov 22, 2026: grown-up PINs are optional, Kids profile or not (each household decides).
        done(addProfile(name, true, color))
    }

    private fun saveProfiles(s: ProfileSet) { profiles = s; store.saveProfiles(s) }

    /** Live categories of every live playlist that look made for children (for a new Kids profile). */
    private fun suggestedKidsGroups(): Set<String> = livePlaylists.flatMap { pl ->
        runCatching { live.groupCounts(pl.id).map { it.first } }.getOrDefault(emptyList()).filter { Kids.looksForKids(it) }.map { hiddenId(pl.id, it) }
    }.toSet()

    private fun suggestedKidsVodCats(): Set<String> = listOf("movie", "series").flatMap { k ->
        catalog.categories(k, vodPids(), includeHidden = true).filter { Kids.looksForKids(it.second) }.map { (pid, c, _) -> vodCatKey(k, pid, c) }
    }.toSet()

    /** Every live category of every live playlist, for choosing a Kids profile's: (playlist, raw name, channels). */
    fun allLiveCategories(): List<Triple<Playlist, String, Int>> {
        val key = livePlaylists.map { it.id } to System.identityHashCode(channels)
        liveCatsCache?.let { (k, v) -> if (k == key) return v }
        val v = livePlaylists.flatMap { pl -> runCatching { live.groupCounts(pl.id) }.getOrDefault(emptyList()).map { (g, n) -> Triple(pl, g, n) } }
        liveCatsCache = key to v
        return v
    }
    private var liveCatsCache: Pair<Pair<List<String>, Int>, List<Triple<Playlist, String, Int>>>? = null
    private var vodCatsCache: Pair<Pair<List<String>, Int>, List<Triple<String, String, Int>>>? = null

    /** Every movie and series category, for choosing a Kids profile's: (key, label, titles). */
    fun allVodCategories(): List<Triple<String, String, Int>> {
        val key = vodPids() to vodVersion
        vodCatsCache?.let { (k, v) -> if (k == key) return v }
        val v = listOf("movie" to "Movies", "series" to "Series").flatMap { (k, label) ->
            runCatching { catalog.categories(k, vodPids(), includeHidden = true) }.getOrDefault(emptyList()).map { (pid, c, n) ->
                val pl = playlists.firstOrNull { it.id == pid }?.name.orEmpty()
                Triple(vodCatKey(k, pid, c), "$label · $c" + if (vodPids().size > 1) " · $pl" else "", n)
            }
        }
        vodCatsCache = key to v
        return v
    }

    /** Screens the profile in use can open: a Kids profile has no Discover, Sports or Settings. */
    fun screenAllowed(s: Screen) = !kidsMode || (s != Screen.DISCOVER && s != Screen.SPORTS && s != Screen.SETTINGS && s != Screen.PLAYLISTS)

    fun liveCategoryId(pid: String, raw: String) = hiddenId(pid, raw)
    fun isAdultCategory(name: String) = Kids.isAdult(name)

    var prefs by mutableStateOf(store.loadPrefs()); private set
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    var guide by mutableStateOf<Map<String, List<Program>>>(emptyMap()); private set
    var history by mutableStateOf(store.loadHistory()); private set

    var screen by mutableStateOf(if (opensOnContinue()) Screen.CONTINUE else Screen.GUIDE)
    var navMode by mutableStateOf(if (opensOnContinue()) NavMode.COLLAPSED else NavMode.GROUPS)
    var expandedPlaylist by mutableStateOf<String?>(null)
    var playlistGroups by mutableStateOf<Map<String, List<GroupInfo>>>(emptyMap()); private set
    var lastScreen by mutableStateOf(Screen.GUIDE)
    private var startupPreviewDone = false
    /** Bumped when the TV Guide should scroll to and focus the current channel. */
    var guideFocusTick by mutableStateOf(0)
    /** What the guide does on the next [guideFocusTick]: jump to the top, keep its place, or find the current channel. */
    var guideFocusMode = GuideFocus.CURRENT
    /** Where the highlight and scroll were in each guide category and Movies/Series category (by item key). */
    val nav = NavStore()
    /** The guide's place for a category of the playlist being watched. */
    fun guidePath(group: String?) = "guide/${activePlaylist()?.id}/$group"
    /** The Movies / Series grid's place for a category and search. */
    fun vodPath(kind: String, category: String, query: String) = "vod/$kind/$category|$query"
    /** Set when a title's page closes: the grid puts the highlight back on that title. */
    var vodFocusBack by mutableStateOf(0)

    /** Movies / Series category: each category keeps its own place (a new one starts at the top). */
    fun chooseVodCategory(kind: String, name: String) {
        vodCategory = vodCategory + (kind to name)
    }

    /** Movies / Series: the highlight is on a poster (not the category list). */
    var vodOnPoster = false
    /** Movies / Series: put the highlight on the current category (Back or Left from the posters). */
    var vodCatFocus by mutableIntStateOf(0)
    var selectedGroup by mutableStateOf<String?>(null)
    var currentKey by mutableStateOf<String?>(null); private set
    var playContext by mutableStateOf(PlayContext.GROUP)
    var osd by mutableStateOf<String?>(null); private set
    var status by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false); private set
    var playerError by mutableStateOf<String?>(null); private set
    /** Screenshots for the user guide: the stand-in stream never plays, so its error would cover the picture. */
    internal fun clearPlayerErrorForTests() { player.stop(); player.clearMediaItems(); playerError = null }
    var now by mutableLongStateOf(System.currentTimeMillis()); private set
    var weather by mutableStateOf<Weather?>(null); private set
    var vod by mutableStateOf<List<VodItem>>(emptyList()); private set
    var vodPlaying by mutableStateOf<VodItem?>(null); private set
    var vodError by mutableStateOf<String?>(null); private set
    // Discover (TMDB)
    var discoverTab by mutableStateOf("new")
    var onlyMyServices by mutableStateOf(false)
    /** Discover shows only titles your own playlists have (the "▶ ON YOUR PROVIDER" ones), issue #13. */
    var onlyOnProvider by mutableStateOf(false)
    var discoverLists by mutableStateOf<Map<String, List<Title>>>(emptyMap()); private set
    var discoverLoading by mutableStateOf(false); private set
    var discoverError by mutableStateOf<String?>(null); private set
    var discoverNote by mutableStateOf<String?>(null); private set
    var discoverDetail by mutableStateOf<Title?>(null)
    var whereCache by mutableStateOf<Map<String, WhereToWatch>>(emptyMap()); private set
    var availableServices by mutableStateOf<List<WatchProvider>>(emptyList()); private set
    var tmdbStatus by mutableStateOf<String?>(null); private set
    private var discoverLoadedAt = HashMap<String, Long>()
    var vodCategory by mutableStateOf(mapOf("movie" to "All", "series" to "All"))
    /** The player is actually playing right now (false while buffering or paused); screens redraw when it changes. */
    var playing by mutableStateOf(false); private set
    /** The viewer paused (as opposed to buffering). The full-screen bar stays up only while paused. */
    var paused by mutableStateOf(false); private set
    var vodDetail by mutableStateOf<VodItem?>(null); private set
    var vodInfo by mutableStateOf<VodInfo?>(null); private set
    var detailEpisodes by mutableStateOf<List<Episode>?>(null); private set
    var detailSeason by mutableStateOf<String?>(null)
    /** Whether anything on screen has the highlight; a remote key with nothing highlighted asks for it back. */
    var anyFocus = false
    /** Recent focus-placement steps, for test diagnostics. */
    val focusTrail = java.util.concurrent.ConcurrentLinkedDeque<String>()
    fun trail(s: String) { focusTrail.add(s); while (focusTrail.size > 40) focusTrail.pollFirst() }
    var focusRescue by mutableStateOf(0)
    /** The episode last started from a series page, so Back from the player lands on it again. */
    var lastEpisode: Episode? = null
    private var resume: Map<String, Long> = store.loadResume()
    /** Episodes (and movies) played to the end, oldest first. */
    private var watched: LinkedHashSet<String> = LinkedHashSet(store.loadWatched())
    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<PlaylistHits>?>(null); private set
    var searching by mutableStateOf(false); private set
    var seriesOpen by mutableStateOf<VodItem?>(null); private set
    var episodes by mutableStateOf<List<Episode>?>(null); private set
    /** Games from ESPN with the channels found for them (Sports screen). */
    var sportGames by mutableStateOf<List<SportGame>>(emptyList()); private set
    /** The league filter on the Sports screen (null = All). */
    var sportLeague by mutableStateOf<String?>(null)
    /** Why the list may be stale ("Couldn't reach ESPN…"), or null. */
    var sportsNote by mutableStateOf<String?>(null); private set
    var sportsLoading by mutableStateOf(false); private set
    var settingsSection by mutableStateOf("playlists")
    /** Search boxes on the TV Guide, Movies and Series screens (applied when OK/Search is pressed). */
    var guideQuery by mutableStateOf("")
    var vodQuery by mutableStateOf(mapOf("movie" to "", "series" to ""))
    var update by mutableStateOf<Updater.Release?>(null); internal set

    // Beta channel (Nov 18, 2026). Declared here, before init runs checkForUpdate.
    private val betaPrefs = app.getSharedPreferences("beta", android.content.Context.MODE_PRIVATE)
    /** This device is in the beta (avidviewer.app chose it), as of the last check-in. */
    var inBeta by mutableStateOf(betaPrefs.getBoolean("in", false)); private set
    /** The beta build offered to this device, e.g. beta-v1.20.0-2.360. */
    private var betaTag: String? = betaPrefs.getString("tag", null)
    /** The installed version is a beta build ("1.20.0 beta 2"). */
    val betaInstalled: Boolean get() = Updater.isBetaVersion(installed.second)

    /** Keeps what the account said about the beta; null when the device isn't linked (public versions only). */
    internal fun noteBeta(m: com.avidviewer.tv.data.AccountApi.Me?) {
        inBeta = m?.beta == true
        betaTag = if (inBeta) m?.betaTag else null
        betaPrefs.edit().putBoolean("in", inBeta).putString("tag", betaTag).apply()
    }

    var updateStatus by mutableStateOf<String?>(null); private set
    var updateBusy by mutableStateOf(false); private set
    /** The downloaded update, when the installer needs a second way in ("Open installer"). */
    var updateFile by mutableStateOf<java.io.File?>(null); private set
    private var installAnswered = false
    var updatePromptDismissed by mutableStateOf(false)
    /**
     * Whether the "Update available" dialog may open (Nov 15): only once the latest release has been out for
     * 24 hours without being installed (a newer build starts the 24 hours again), or 24 hours after "Later".
     * Before that the menu shows "Update …" and Settings › Updates & about has it. Never over full screen.
     */
    var updatePromptAllowed by mutableStateOf(false); private set
    private val updateReminder = com.avidviewer.tv.data.UpdateReminder(app)
    private var lastUpdateCheck = 0L
    private val startedAt = System.currentTimeMillis()

    // ---------------- avidviewer.app account (1.11.0; data/Account.kt) ----------------
    val account = com.avidviewer.tv.data.AccountStore(app)
    /** Where the account API lives; tests point it at a fake server. */
    private companion object { const val ACCOUNT_GUIDE = "acct-guide"; const val LINK_REMINDER_EVERY = 7L * 24 * 60 * 60_000 }

    // Tests never reach the real site: under Robolectric the default address goes nowhere (each test sets a fake).
    internal var accountApi = if (android.os.Build.FINGERPRINT == "robolectric") "http://127.0.0.1:9" else com.avidviewer.tv.data.AccountApi.BASE
    var accountEmail by mutableStateOf(account.email.takeIf { account.linked }); private set
    var accountTvName by mutableStateOf(account.name); private set
    /** The code on screen while linking: the 8 characters, the QR code's address, when it runs out. */
    data class LinkCode(val code: String, val qrUrl: String, val expiresAt: Long)
    var linkCode by mutableStateOf<LinkCode?>(null); private set
    var accountStatus by mutableStateOf<String?>(null); private set
    private var linkJob: Job? = null
    /**
     * The live stream was stopped because no video was on screen (another screen, or the main menu, for a while).
     * The guide then fills the screen until a channel is picked; nothing restarts on its own.
     */
    var streamParked by mutableStateOf(false); private set
    /**
     * Nov 21, 2026: the start-up screen, over everything while the channels and guide saved on this TV are read
     * (at least [SPLASH_MIN_MS], at most [SPLASH_MAX_MS]); keys are ignored meanwhile. Downloads go on afterwards.
     * Off in tests.
     */
    var startSplash by mutableStateOf(android.os.Build.FINGERPRINT != "robolectric"); private set

    // ---------------- a quiet start (Nov 21, 2026) ----------------
    /**
     * Done once the start is over: the video has played steadily for [QUIET_PLAYING_MS], or nothing has played for
     * [QUIET_IDLE_MS], or [QUIET_MAX_MS] have passed. Until then only the guide and the preview run; downloads,
     * the account sync, catalog work, update and episode checks wait. At once without playlists, and in tests.
     */
    internal val quietStartDone = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** Start-up work that waits for [quietStartDone] runs one job at a time, in turn. */
    private val backgroundTurn = kotlinx.coroutines.sync.Mutex()
    /** A low-priority thread for the catalog's heavy work, so it never competes with the video or the remote. */
    /**
     * #47: changes to the catalog's hidden marks, one at a time and in order, off the screen's thread (not on
     * [backgroundThread], which can be busy with lookups for minutes). Tests apply them at once unless [asyncHides].
     */
    private val catalogWrites: kotlinx.coroutines.CoroutineDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "avid-catalog-writes").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    internal var asyncHides = android.os.Build.FINGERPRINT != "robolectric"

    private val backgroundThread: kotlinx.coroutines.CoroutineDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "avid-background").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    /** Start-up timings for the playback log: (label, ms after start). Never names. */
    private val startupMarks = java.util.Collections.synchronizedList(ArrayList<Pair<String, Long>>())
    @Volatile private var firstPictureAt = 0L
    private val startedUptime = android.os.SystemClock.uptimeMillis()
    /** Off in tests, which turn it on where they check it. */
    internal var stopWhenNoVideo = android.os.Build.FINGERPRINT != "robolectric"
    /** Something is playing (read by background work off the screen's thread, which waits while it is). */
    @Volatile internal var videoBusy = false
    /** The screen open, for the playback log ("Settings"); never what's on it. */
    @Volatile private var screenNow = "TV Guide"

    private var lastAccountCheck = 0L
    // Declared up here: start-up (init) already uses them. Nov 21, 2026.
    /** Per playlist: categories left out of the last download because every profile hides them. */
    var skippedGroups by mutableStateOf<Map<String, Set<String>>>(emptyMap()); private set
    /** Each playlist's last channel load (website Troubleshooting) and when reseller lines were last checked. */
    private val loadStatus: JSONObject by lazy { store.loadLoadStatus() }
    private var loadReportJob: Job? = null
    private var loadsReported = false
    /**
     * Nov 21, 2026 (owner): when each playlist's subscription ends, as its provider says (Xtream exp_date; M3U links on
     * an Xtream server too). Reminders at 30, 14 and 2 days (each dismissed once); playing from an expired one says so.
     */
    var expiries by mutableStateOf<Map<String, Long>>(emptyMap()); private set
    /** The reminder on screen: (playlist id, stage in days: 30, 14 or 2). */
    var expiryReminder by mutableStateOf<Pair<String, Int>?>(null); private set
    /** "Service has expired", for this playlist id. */
    var expiredNotice by mutableStateOf<String?>(null)

    private fun accountInfo() = com.avidviewer.tv.data.AccountApi.info(getApplication(), installed.second.ifBlank { com.avidviewer.tv.BuildConfig.VERSION_NAME })

    private fun linkedNow(l: com.avidviewer.tv.data.AccountApi.Linked) {
        account.save(l)
        accountEmail = l.email; accountTvName = l.name; linkCode = null; linkFull = 0
        accountStatus = "Linked to ${l.email} as \"${l.name}\"."
        if (linkReminder) { linkReminder = false; status = "This device is linked to ${l.email}. Manage its playlists at avidviewer.app." }
        trail("account linked")
        syncAccountPlaylists()
        claimReports()
        bugFormUrl = null; bugFormExpires = 0L
        if (reportUnlinkedNotice) { reportUnlinkedNotice = false; status = "This device is linked. Its reports show at avidviewer.app › Reports." }
    }

    /** Settings › Account › Link this TV: shows a code + QR code and waits (polling) for approval on the phone. */
    fun startLinking() {
        linkJob?.cancel()
        linkFull = 0
        accountStatus = "Getting a code…"
        linkJob = viewModelScope.launch {
            val start = try {
                withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.start(accountInfo(), accountApi) }
            } catch (e: Exception) { accountStatus = e.message; return@launch }
            linkCode = LinkCode(start.userCode, start.qrUrl, System.currentTimeMillis() + start.expiresIn * 1000L)
            accountStatus = null
            while (true) {
                delay(start.interval * 1000L)
                val l = try {
                    withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.poll(start.deviceCode, accountApi) }
                } catch (e: com.avidviewer.tv.data.AccountApi.Problem) {
                    if (System.currentTimeMillis() > (linkCode?.expiresAt ?: 0L)) {
                        linkCode = null
                        // The welcome screen always shows a working code: an expired one is replaced.
                        if (showWelcome || linkRequired) { startLinking(); return@launch }
                        accountStatus = e.message; return@launch
                    }
                    continue // a network blip: keep trying until the code runs out
                }
                linkFull = l.full
                l.linked?.let { linkedNow(it); return@launch }
            }
        }
    }

    fun cancelLinking() { linkJob?.cancel(); linkJob = null; linkCode = null; accountStatus = null; linkFull = 0 }

    /**
     * Nov 20, 2026: an account can have at most 4 devices. When this device's code was entered on a full account,
     * the website says so on the next poll and every link screen shows [LinkFullNotice]; 0 when it isn't.
     */
    var linkFull by mutableStateOf(0); private set

    /** Settings › Account › Sign out of this TV: forgets the link here and tells the account (best effort). */
    fun signOutOfAccount() {
        val token = account.token
        account.clear(); accountEmail = null; accountTvName = ""; linkCode = null; noteBeta(null)
        accountShareJob?.cancel(); viewModelScope.launch { liveRewind.forgetAccountShare() }
        accountStatus = "This device is no longer linked to an account. Its playlists and settings stay."
        if (token != null) viewModelScope.launch(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.signOut(token, accountApi) }
    }

    /** Is this TV still linked? A TV removed on the account page unlinks here; network trouble changes nothing. */
    fun checkAccount() {
        val token = account.token ?: return
        lastAccountCheck = System.currentTimeMillis()
        viewModelScope.launch {
            val me = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.me(token, accountInfo().appVersion, accountApi) } }
            me.onSuccess { m ->
                if (m == null) {
                    account.clear(); accountEmail = null; accountTvName = ""; noteBeta(null)
                    accountShareJob?.cancel(); viewModelScope.launch { liveRewind.forgetAccountShare() }
                    accountStatus = "This device was removed from your account on avidviewer.app. Link it again any time."
                } else {
                    account.update(m); accountEmail = m.email; accountTvName = m.name; noteBeta(m)
                    // "It's still happening" on one of this device's reports: send a new playback log now.
                    if (m.sendLog && playbackLog.entries().isNotEmpty()) sendPlaybackLog(auto = true)
                    if (unclaimedReports().isNotEmpty()) claimReports()
                    if (m.reloadChannels) reloadAllLive()
                    takeAccountPostal(m)
                    takeServerMove(m)
                    viewModelScope.launch { runCatching { takeMaps(token, m.maps) } }
                    m.liveOrder?.let { o -> if (o != liveOrder) { liveOrderCache = o; account.liveOrder = o.joinToString(","); favDataTick++; trail("live order from the account"); if (oneLive) loadActive(refresh = false) } }
                    account.fixChecks = org.json.JSONArray(m.fixChecks.map { org.json.JSONObject().put("id", it.id).put("text", it.text).put("fixedIn", it.fixedIn) }).toString()
                    sendFixAnswers(token)
                    resellerAfterCheckIn(token, m)
                    // Once per run (playlists may have changed while it was off); after that, each download reports itself.
                    if (!loadsReported) { loadsReported = true; reportLoadsLater() }
                }
            }
        }
    }

    val installed: Pair<Long, String> = runCatching { Updater.installedVersion(app) }.getOrDefault(0L to "")
    /** The game highlighted on the Sports screen. */
    var selectedGame by mutableStateOf<String?>(null)
    private var sportsPlayLeague: String? = null
    /** The game whose channels Channel Up/Down steps through in full screen from Sports (issue #12). */
    private var sportsPlayGame: String? = null
    /** Set when Back leaves full screen for Sports: the screen puts the highlight back on the game (issue #11). */
    var sportsReturnPending by mutableStateOf(false)
    /** Matched channels of other playlists, so they can be shown and played (only those). */
    private var sportsChannels: Map<String, Channel> = emptyMap()
    private var sportsFetchedAt = 0L
    /**
     * Other playlists' channels that are in ★ Favorites or a list, with their guide: only those channels,
     * never whole playlists, so memory stays small however many playlists there are.
     */
    private val otherLive = HashMap<String, Pair<List<Channel>, Map<String, List<Program>>>>()
    /** Kept for call sites that drop a playlist's cache; nothing is cached here any more. */
    private val otherVod = HashMap<String, List<VodItem>>()
    /** Other playlists' channels found by the TV Guide's search box, with their guide; dropped when search ends. */
    private var searchLive: Map<String, Pair<List<Channel>, Map<String, List<Program>>>> = emptyMap()
    /** Which playlist [vod] currently holds (null = not loaded yet; VOD loads only when a VOD screen needs it). */
    private var vodLoadedFor: String? = null
    var vodLoading by mutableStateOf(false); private set
    var weatherError by mutableStateOf<String?>(null); private set
    var postalStatus by mutableStateOf<String?>(null); private set

    /** Download speed while streaming, for Stream info and the playback log. */
    private val bandwidth = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(app).build()

    /** #30, #32: which video decoder each stream uses (the TV's own, or Android's software one after trouble). */
    /**
     * Dec 23, 2026 (#79): this TV allows the app only 256 MB, so a few hours of guide are held for every channel. Nothing
     * is lost: other times are read for the channels on screen, and searches read the database. (Up here, with
     * [guideHeld]: the start-up below uses them.)
     */
    internal var shortGuide = com.avidviewer.tv.data.DeviceClass.shortGuide()
    /** [shortGuide]: the times the guide in memory was read for (it isn't downloaded again for hours, and time moves on). */
    internal var guideHeld = 0L to 0L; private set
    internal val decoders = com.avidviewer.tv.data.Decoders(app.getSharedPreferences("decoders", android.content.Context.MODE_PRIVATE))

    /**
     * Nov 20, 2026: a lighter start-up on ~2 GB devices (DeviceClass): the preview waits [DeviceClass.PREVIEW_DELAY_MS]
     * after the guide appears and the player's buffer is capped. Tests set it themselves.
     */
    var lightStart = com.avidviewer.tv.data.DeviceClass.isSmall(app)

    /**
     * Dec 15, 2026 (owner): one video window for the whole app. The preview windows and full screen only say where it
     * goes ([VideoSlot]); the window itself stays, and moves and changes size. Before, each was a window of its own,
     * and moving between them made the TV's decoder let go of one and take the next (on some TVs it took too long and
     * failed, "Detaching surface timed out"), with a moment of black each time.
     */
    data class VideoSlot(val id: Int, val bounds: androidx.compose.ui.geometry.Rect, val fullScreen: Boolean, val fit: Boolean)
    /** Where the video window goes; null: nowhere on screen (it waits, very small, out of sight). */
    var videoSlot by mutableStateOf<VideoSlot?>(null); private set
    private var slotIds = 0
    fun newVideoSlotId() = ++slotIds
    fun putVideoSlot(slot: VideoSlot) { if (videoSlot != slot) videoSlot = slot }
    /** A place that's going away: only if it's still the current one (the next screen's may have come first). */
    fun dropVideoSlot(id: Int) { if (videoSlot?.id == id) videoSlot = null }

    /** Recording shows (Dec 25, 2026, owner): Settings › Playback, the guide, and Live TV › Recordings. */
    val recordings: Recordings = Recordings(app, viewModelScope, { playbackLog }) { showNotice(it, 5000) }
    /** Offered on this profile: switched on, and not a Kids profile. */
    val recordingShown: Boolean get() = recordings.on && !kidsMode

    /** Pausing and rewinding live TV (Dec 24, 2026; off until switched on in Settings › Playback). Made before the player, which reads through it. */
    val liveRewind: LiveRewind = LiveRewind(app, viewModelScope, { player }, { playbackLog }, { flashOsd(it) },
        onScreen = { screen == Screen.PLAYER && vodPlaying == null })

    /** Jan 1, 2027: a title that keeps freezing loads more before it plays on. Made before the player, which asks it. */
    private val titleWait = com.avidviewer.tv.data.TitleWait()
    /** That's happening now: the player says so. */
    var titleArrivingSlowly by mutableStateOf(false); private set

    private val stereoSound = com.avidviewer.tv.data.StereoSound(app.getSharedPreferences("sound-stereo", 0))

    /**
     * The player. Dec 15, 2026: it can be built again ([rebuildPlayer]) when it stops answering (ERROR_CODE_TIMEOUT: its
     * playback thread is stuck, usually in the TV's video decoder, and every channel after fails the same way).
     */
    var player: ExoPlayer by mutableStateOf(buildPlayer()); private set

    private fun buildPlayer(): ExoPlayer = getApplication<android.app.Application>().let { app -> ExoPlayer.Builder(app)
        .setBandwidthMeter(bandwidth)
        // Dec 15, 2026 (ERROR_CODE_TIMEOUT on Fire TV Stick 4K Max): the TV's decoder can take longer than the default
        // 0.5 s to let go, and a player that gives up waiting is stuck from then on.
        .setReleaseTimeoutMs(3_000)
        // ...and to let go of the window when the picture moves between the guide's preview and full screen
        // (default 2 s; AVR-25cc8876).
        .setDetachSurfaceTimeoutMs(4_000)
        .apply {
            setLoadControl(if (lightStart) titleWait.loadControl(com.avidviewer.tv.data.DeviceClass.BUFFER_BYTES) else titleWait.loadControl())
        }
        .setRenderersFactory(
            stereoSound.renderers(app)
                .setMediaCodecSelector(decoders.selector)
                // A decoder that can't start hands over to the next one on the list instead of failing.
                .setEnableDecoderFallback(true)
        )
        .setMediaSourceFactory(streamSources(app))
        .build() }

    /**
     * How streams are read. Dec 17, 2026 (owner: some Marcos channels showed their first picture and then waited for ever,
     * on a Fire TV and a Google TV Streamer, with .ts and HLS alike, and played on an iPad): MPEG-TS streams are read
     * accepting key frames that aren't marked the standard way (IDR) and finding frame boundaries in streams that don't
     * mark them; without these the player can wait for a marker the stream never sends. The usual settings for IPTV.
     */
    private fun streamSources(app: android.app.Application): androidx.media3.exoplayer.source.MediaSource.Factory {
        val web = DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000).setReadTimeoutMs(20000)
            // When data last arrived, for reconnecting a stream that stopped (PlaybackMonitor).
            .setTransferListener(PlaybackMonitor.transfer)
        // 1.35.0: a Plex reference becomes the server's address, with the sign-in (that server only); all else is unchanged.
        val http = androidx.media3.datasource.ResolvingDataSource.Factory(web) { spec ->
            val hub = com.avidviewer.tv.data.Plex.hub
            val asked = spec.uri.toString()
            val url = hub?.resolve(asked) ?: asked
            val h = hub?.headers(url).orEmpty()
            (if (url == asked) spec else spec.withUri(android.net.Uri.parse(url))).let { if (h.isEmpty()) it else it.withAdditionalHeaders(h) }
        }
        val tsFlags = androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
            androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        // Dec 17, 2026: sound stamped minutes away from the picture is lined up with it (SoundAlign).
        val extractors = com.avidviewer.tv.data.SoundAlign.factory(androidx.media3.extractor.DefaultExtractorsFactory(),
            androidx.media3.extractor.DefaultExtractorsFactory().setTsExtractorFlags(tsFlags))
        // A recording's length is read from its last time stamps, which can be further from the end than usual.
        val recordedExtractors = com.avidviewer.tv.data.SoundAlign.factory(androidx.media3.extractor.DefaultExtractorsFactory()
            .setTsExtractorFlags(tsFlags).setTsExtractorTimestampSearchBytes(1500 * 188))
        // Dec 24, 2026: a live channel being kept for pausing and rewinding is read through its copy; all else as before.
        val plain = DefaultMediaSourceFactory(liveRewind.sources(recordings.recorder.shared.factory(http, PlaybackMonitor.transfer)), extractors)
        val hls = androidx.media3.exoplayer.hls.HlsMediaSource.Factory(http)
            .setExtractorFactory(androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(tsFlags, true))
        return object : androidx.media3.exoplayer.source.MediaSource.Factory by plain {
            override fun createMediaSource(mediaItem: androidx.media3.common.MediaItem): androidx.media3.exoplayer.source.MediaSource {
                val c = mediaItem.localConfiguration
                if (c?.uri?.scheme == Recordings.SCHEME) return recordings.source(mediaItem, recordedExtractors)
                val isHls = c?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8 ||
                    androidx.media3.common.util.Util.inferContentType(c?.uri ?: return plain.createMediaSource(mediaItem)) == androidx.media3.common.C.CONTENT_TYPE_HLS
                liveRewind.opening(c.uri, isHls)
                // Subtitles in files of their own (Plex) are joined to the stream by the usual reader, for HLS too.
                return if (isHls && c.subtitleConfigurations.isEmpty()) hls.createMediaSource(mediaItem) else plain.createMediaSource(mediaItem)
            }
        }
    }

    // ---------------- playback log (1.5.0) ----------------
    val playbackLog = com.avidviewer.tv.data.PlaybackLog(java.io.File(app.filesDir, "playback-log.txt"))
    val playback = PlaybackMonitor(player, bandwidth, playbackLog)
    init {
        com.avidviewer.tv.data.CrashLog.takeRestart(app)?.let { playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "The TV restarted or lost power while the app was on screen (just before: $it).") }
    }
    /** USB drive check (Dec 24, 2026): Settings › Playback. */
    val driveCheck by lazy { DriveCheckState(getApplication(), viewModelScope, playbackLog) }
    var playbackLogBusy by mutableStateOf(false); private set
    var playbackLogStatus by mutableStateOf<String?>(null)
    /** Changes whenever the log does, so Settings redraws its summary. */
    var playbackLogRev by mutableStateOf(0); private set
    internal var playbackRelay: String = com.avidviewer.tv.data.Links.CRASH_RELAY

    /**
     * Sends the playback log to avidviewer.app (else through the email relay) ([auto]: the once-a-day send, or the one the
     * account asked for after "It's still happening").
     */
    fun sendPlaybackLog(auto: Boolean = false) {
        if (playbackLogBusy) return
        if (!auto) playback.logSent()
        val newest = playbackLog.entries().lastOrNull()?.time ?: return
        playbackLogBusy = true
        if (!auto) playbackLogStatus = "Sending…"
        viewModelScope.launch {
            val sent = withContext(Dispatchers.IO) {
                val c = com.avidviewer.tv.data.CrashReport
                c.deliver(c.logPayload(installed.second, playbackLog.summary(), playbackLog.text()), reportsSite, account.token, playbackRelay)
            }
            playbackLogBusy = false
            if (sent.ok) { playbackLog.markSent(newest, auto); noteReportSent(sent, show = !auto) }
            if (!auto) playbackLogStatus = if (!sent.ok) "Couldn't send the log. Check the connection and try again."
                else if (sent.viaSite && sent.linked) "Sent. Follow it at avidviewer.app › Reports. Thanks."
                else "Sent. Thanks."
            playbackLogRev++
        }
    }

    /** Where reports go first (avidviewer.app; nowhere in tests, so they use the relay as before). */
    internal var reportsSite: String = if (android.os.Build.FINGERPRINT == "robolectric") "" else com.avidviewer.tv.data.AccountApi.BASE

    /**
     * Shown after a report is sent from a device that isn't linked: it can't be followed on avidviewer.app until the
     * device is linked (owner, Nov 20), with the link code and QR code to do it now.
     */
    var reportUnlinkedNotice by mutableStateOf(false); private set
    private val reportPrefs by lazy { app.getSharedPreferences("reports", android.content.Context.MODE_PRIVATE) }

    /** Reports this device sent before it was linked, to hand to the account once it is (see [claimReports]). */
    internal fun unclaimedReports(): List<String> = reportPrefs.getString("unclaimed", "").orEmpty().split(',').filter { it.startsWith("AVR-") }

    private fun noteReportSent(sent: com.avidviewer.tv.data.CrashReport.Sent, show: Boolean) {
        if (!sent.viaSite || sent.linked || sent.id == null) return
        reportPrefs.edit().putString("unclaimed", (unclaimedReports() + sent.id).takeLast(50).joinToString(",")).apply()
        if (show && !account.linked) { reportUnlinkedNotice = true; if (linkCode == null) startLinking() }
    }

    fun closeReportUnlinkedNotice() {
        reportUnlinkedNotice = false
        if (!account.linked) cancelLinking()
    }

    /**
     * Report a bug (Settings › Updates & about): the QR code opens avidviewer.app/report/?c=… (owner, Nov 20), where the
     * problem is written on a phone; the code tells the site which device it's about. Null until the site answers (or
     * when it can't be reached): the block then shows the email QR code as before.
     */
    var bugFormUrl by mutableStateOf<String?>(null); private set
    private var bugFormExpires = 0L
    private var bugFormBusy = false
    /** Nov 20: avidviewer.app couldn't be reached for the Report a problem page (no email fallback any more). */
    var bugFormFailed by mutableStateOf(false); private set

    fun loadBugForm() {
        if (bugFormBusy || (bugFormUrl != null && System.currentTimeMillis() < bugFormExpires - 3_600_000L)) return
        bugFormBusy = true; bugFormFailed = false
        val token = account.token
        val info = accountInfo()
        val crash = com.avidviewer.tv.data.BugReport.crashSummary(lastCrash)
        viewModelScope.launch {
            val form = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.reportForm(token, info, com.avidviewer.tv.data.BugReport.device(), crash, accountApi) } }.getOrNull()
            bugFormBusy = false
            if (form != null) { bugFormUrl = form.url; bugFormExpires = form.expiresAt } else if (bugFormUrl == null) bugFormFailed = true
        }
    }

    /** After linking: the reports sent before now show on the account's Reports page. */
    private fun claimReports() {
        val token = account.token ?: return
        val ids = unclaimedReports().ifEmpty { return }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.avidviewer.tv.data.AccountApi.claimReports(token, ids, accountApi) }
                .onSuccess { reportPrefs.edit().remove("unclaimed").apply() }
        }
    }

    fun clearPlaybackLog() { playbackLog.clear(); playbackLogStatus = null; playbackLogRev++ }

    /**
     * freeRASP alerts (a rooted TV, hooking, a tampered copy…; see SecurityMonitor) go to avidviewer.app (Admin › Reports):
     * each kind once, at most one a day.
     */
    private var securityBusy = false
    private fun maybeSendSecurityAlert() {
        val log = com.avidviewer.tv.data.SecurityMonitor.log ?: return
        if (securityBusy || android.os.Build.FINGERPRINT == "robolectric") return
        val kinds = log.pending().ifEmpty { return }
        if (System.currentTimeMillis() - log.lastSent < 24 * 3_600_000L) return
        securityBusy = true
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val c = com.avidviewer.tv.data.CrashReport
                c.deliver(c.securityPayload(installed.second, log.summary(kinds), log.text()), reportsSite, account.token, com.avidviewer.tv.data.Links.CRASH_RELAY).ok
            }
            if (ok) log.markSent(kinds)
            securityBusy = false
        }
    }

    /** At most once a day, when freezes or errors happened since the last send ([Prefs.autoSendPlaybackLog]). */
    private fun maybeAutoSendPlaybackLog() {
        if (!prefs.autoSendPlaybackLog || playbackLogBusy) return
        if (android.os.Build.FINGERPRINT == "robolectric") return // never from tests
        if (playbackLog.unsent().isEmpty()) return
        if (System.currentTimeMillis() - playbackLog.lastAutoSend < 24 * 3_600_000L) return
        sendPlaybackLog(auto = true)
    }

    /**
     * The welcome screen: shown at start while the app has no playlists. It links the device to an account; playlists
     * are then added at avidviewer.app.
     */
    var showWelcome by mutableStateOf(false)

    private var osdJob: Job? = null
    private var watchStart = 0L
    private var watchKey: String? = null

    // Dec 3, 2026 (owner, #54): backups are retired. The account keeps playlists, profiles, lists and history, so a
    // new or reset device gets them by linking. What earlier versions saved for backups here is forgotten once.
    init { account.forgetBackups() }

    /** Details of the last crash, if the app closed unexpectedly (shown once at start and in Settings › About). */
    // Closed while on screen last time with nothing caught (the TV freed memory, a native crash): that counts too.
    var lastCrash by mutableStateOf(com.avidviewer.tv.data.CrashLog.read(app)); private set // adopted in AvidViewerApp.onCreate
    var crashNoticeSeen by mutableStateOf(false)

    fun clearCrash() { com.avidviewer.tv.data.CrashLog.clear(getApplication()); lastCrash = null }

    /** For tests: reads the saved crash report again (as the next launch would). */
    internal fun reloadCrash() { lastCrash = com.avidviewer.tv.data.CrashLog.read(getApplication()) }

    /** "Report issue" is sending the crash report. */
    var crashReportBusy by mutableStateOf(false); private set
    /** What the last "Report issue" did ("sent" or why it couldn't), shown in the dialog and in Settings. */
    var crashReportStatus by mutableStateOf<String?>(null)
    /** The report went out: the crash dialog shows a thank-you, then closes. */
    var crashReportSent by mutableStateOf(false); private set

    /** For tests: where reports go (the deployed relay by default). */
    internal var crashRelay: String = com.avidviewer.tv.data.Links.CRASH_RELAY

    /**
     * "Report issue": sends the saved crash report to avidviewer.app (the relay only passes it on there) and,
     * once it's sent, clears it. If it can't be sent, the report stays (Settings › Updates & about) and
     * the reason is shown; Cancel leaves it as it is.
     */
    fun reportCrash() {
        val crash = lastCrash ?: return
        if (crashReportBusy) return
        crashReportBusy = true
        crashReportStatus = "Sending…"
        viewModelScope.launch {
            val sent = withContext(Dispatchers.IO) {
                val c = com.avidviewer.tv.data.CrashReport
                c.deliver(c.payload(installed.second, crash), reportsSite, account.token, crashRelay)
            }
            val ok = sent.ok
            crashReportBusy = false
            if (ok) {
                clearCrash()
                crashReportSent = true
                crashReportStatus = if (sent.viaSite && sent.linked) "Thanks. The report was sent; follow it at avidviewer.app › Reports." else "Thanks. The report was sent."
                noteReportSent(sent, show = true)
                kotlinx.coroutines.delay(2500)
                if (crashReportSent) closeCrashNotice()
            } else {
                crashReportStatus = "Couldn't send the report. Check the connection and try again; it's kept in Settings › Updates & about."
            }
        }
    }

    /** Closes the crash dialog (Cancel, Back, or after the thank-you). The report stays unless it was sent. */
    fun closeCrashNotice() {
        crashNoticeSeen = true
        if (crashReportSent) { crashReportSent = false; crashReportStatus = null }
    }

    /** Other playlists' channels found by the TV Guide's search box (only the matches). */
    var searchPool by mutableStateOf<List<Channel>>(emptyList()); private set
    /** Bumped when other playlists' favorites finish loading, so the guide redraws. */
    var favDataTick by mutableStateOf(0); private set
    // Declared before init: startup code below already asks for these (a later declaration
    // would still be null when the saved channels load quickly).
    // ---- derived lists, computed once per data change (screens ask for them on every highlight move) ----
    /** Remembers one value until any of its inputs is replaced by a different object. */
    private class Memo<V> {
        private var inputs: Array<out Any?>? = null
        private var value: Any? = null
        @Suppress("UNCHECKED_CAST")
        @Synchronized fun get(vararg now: Any?, compute: () -> V): V {
            val last = inputs
            // Same object, or an equal string/number (those are often new instances with the same value).
            fun same(a: Any?, b: Any?) = a === b || ((a is String || a is Number) && a == b)
            if (last != null && last.size == now.size && last.indices.all { same(last[it], now[it]) }) return value as V
            val v = compute(); inputs = now; value = v
            return v
        }
    }
    private val groupsMemo = Memo<List<GroupInfo>>()
    private val groupsAllMemo = Memo<List<GroupInfo>>()
    private val numbersMemo = Memo<Map<String, Int>>()
    private val channelIndexMemo = Memo<Map<String, Channel>>()
    private val channelsByGroupMemo = Memo<Map<String, List<Channel>>>()
    private val channelsInMemo = Memo<HashMap<String, List<Channel>>>()
    private val vodOfMemo = HashMap<String, BgMemo<List<VodItem>>>()
    private val vodCatsMemo = HashMap<String, BgMemo<List<Pair<String, Int>>>>()
    private val vodItemsMemo = HashMap<String, BgMemo<List<VodItem>>>()
    private val vodSearchMemo = HashMap<String, BgMemo<List<VodItem>>>()

    /**
     * Nov 24, 2026 (#42): Movies and Series lists and their category lists are read off the screen's thread. The count
     * and first page of a poster list used to be read while the screen drew it; with big catalogs on a Fire TV Cube
     * that took long enough for Fire OS to close the app. Off in tests, which build lists straight away.
     */
    internal var asyncLists = android.os.Build.FINGERPRINT != "robolectric"
    /** Bumped when a list built in the background is ready, so the screen shows it. */
    var vodListTick by mutableIntStateOf(0); private set

    /**
     * Like [Memo], but finished on a background thread: until it's ready the last value (or [empty]) is returned.
     * [onScreen] runs first, on the screen's thread (what reads the view model's own state); [inBackground] then does
     * the database work with its result.
     */
    private inner class BgMemo<V>(private val empty: V) {
        private var inputs: Array<out Any?>? = null
        private var value: V = empty
        private var pending: Array<out Any?>? = null
        private var job: Job? = null
        /** Nothing to show yet: the first list for these inputs is still being read. */
        val loading: Boolean get() = pending != null && value === empty
        private fun same(a: Array<out Any?>?, b: Array<out Any?>) = a != null && a.size == b.size &&
            a.indices.all { val x = a[it]; val y = b[it]; x === y || ((x is String || x is Number || x is Boolean) && x == y) }

        fun get(vararg now: Any?, compute: () -> V): V = get(*now, onScreen = { }, inBackground = { compute() })

        fun <T> get(vararg now: Any?, onScreen: () -> T, readyNow: (T) -> Boolean = { false }, inBackground: (T) -> V): V {
            vodListTick // read, so the screen draws again when a list is ready
            if (same(inputs, now)) return value
            if (!asyncLists) { value = inBackground(onScreen()); inputs = now; pending = null; return value }
            if (same(pending, now)) return value
            pending = now
            job?.cancel()
            val start = onScreen()
            if (readyNow(start)) { job?.cancel(); job = null; value = inBackground(start); inputs = now; pending = null; return value }
            job = viewModelScope.launch {
                val v = runCatching { withContext(Dispatchers.IO) { inBackground(start) } }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; empty }
                if (pending === now) { value = v; inputs = now; pending = null; vodListTick++ }
            }
            return value
        }
    }

    /** Whether Movies or Series is still reading the list for [kind] (the screen says Loading… instead of "No titles"). */
    fun vodListLoading(kind: String): Boolean = (vodItemsMemo[kind]?.loading == true) || (vodSearchMemo[kind]?.loading == true)

    /** A list with nothing left to read (My List, Continue watching, a category read ahead) is shown straight away. */
    private fun shownAtOnce(list: List<VodItem>) = list !is com.avidviewer.tv.data.PagedTitles || list.warmed

    /** The list as it will be shown: counted, and its first page read (off the screen's thread). */
    private fun warmed(list: List<VodItem>): List<VodItem> { (list as? com.avidviewer.tv.data.PagedTitles)?.warm(); return list }
    private val vodAllMemo = HashMap<String, Memo<List<VodItem>>>()
    private val matchCache = HashMap<String, VodItem?>()
    private val versionsCache = HashMap<String, List<VodItem>>()
    private var matchCacheFor = -1

    init {
        loadExpiries() // before anything plays: an expired playlist says so instead
        if (prefs.clearCacheOnExit) store.clearCache() // catches exits Android didn't report
        // Memory in use, every 30 s while on screen, so a hard close shows what it was just before (CrashLog).
        if (android.os.Build.FINGERPRINT != "robolectric") viewModelScope.launch {
            // #20: every 5 s for the first 2 minutes (when most hard closes happened), then every 30 s.
            while (true) {
                delay(if (System.currentTimeMillis() - startedAt < 120_000L) 5_000 else 30_000); com.avidviewer.tv.data.CrashLog.tick(getApplication())
                // Dec 17, 2026 (#62, #63): close to the app's memory limit, let go of what isn't on screen.
                val rt = Runtime.getRuntime()
                if (android.os.Build.FINGERPRINT != "robolectric" && rt.totalMemory() - rt.freeMemory() > rt.maxMemory() * 85 / 100) freeMemory("the app's memory nearly full")
                // Dec 19, 2026 (#70): the settings file couldn't be read for a save: said in the playback log, which is sent.
                if (store.ownerUnreadable > settingsUnreadableSaid) {
                    settingsUnreadableSaid = store.ownerUnreadable
                    playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Settings: the main profile's settings couldn't be read for a save (${store.ownerUnreadable} time(s)); nothing was saved over them.")
                    sendPlaybackLog(auto = true)
                }
            }
        }
        viewModelScope.launch {
            // Playlists sent from avidviewer.app/playlists: once a minute while the app is on screen (1.14.0).
            delay(5_000)
            afterQuietStart() // Nov 21, 2026: after the quiet start (at once on a TV with no playlists yet)
            while (true) { if (onScreen && account.linked) syncAccountPlaylists(); delay(60_000) }
        }
        viewModelScope.launch {
            // Watching now (1.15.0): which playlist and profile are playing, every 15 s, and a Stop from the account.
            delay(3_000)
            while (true) { if (account.linked) runCatching { reportPlaying() }; runCatching { noteLive() }; delay(15_000) }
        }
        viewModelScope.launch {
            while (true) { delay(10_000); runCatching { idleToFullScreen() }; runCatching { checkStillWatching() }; runCatching { maybeDownloadUpdate() } }
        }
        // The catalog's hidden marks belong to one profile: put this profile's in place if another's are there,
        // or (a Kids profile) its categories may have changed.
        if (store.catalogProfile != profile.id || kidsMode) applyProfileVodLimits()
        // Titles saved before 1.0.160 get their language in the background, a few hundred at a time,
        // a little after start-up (channels and the guide come first); then Movies & Series regroup.
        viewModelScope.launch {
            // Which copy stands for each title, worked out in the background (not while a list is read).
            // Nov 21, 2026: after the quiet start, in turn, on the low-priority thread.
            delay(3_000)
            afterQuietStart()
            inTurn("catalog") {
                // #14 (1.5.1): titles saved with the older name rules get them again once, so "NF - Allen" and
                // "Allen" count as one title.
                val marker = java.io.File(getApplication<android.app.Application>().filesDir, "catalog-names-2")
                if (!marker.exists()) withContext(backgroundThread) { runCatching { catalog.renormalize(); marker.writeText("1") } }
                val pids = vodPlaylists.map { it.id }
                // Dec 25, 2026 (#69): not when nothing changed since they were last worked out.
                withContext(backgroundThread) { runCatching { catalog.regroupIfNeeded(pids) } }.onSuccess { groupedFor = pids; if (it) vodVersion++ }
                val n = withContext(backgroundThread) { runCatching { if (catalog.needsLanguages()) catalog.fillLanguages() else 0 }.getOrDefault(0) }
                if (n > 0) regroupLater(0) // English copies first now that languages are known
            }
        }
        watchQuietStart()
        player.addAnalyticsListener(playback)
        // Dec 24, 2026: a stream whose sound did play gets it back when it's opened again (a moment of it was bad, not its format).
        playback.onClockStuck = { val played = player.currentPosition > 10_000 || liveRewind.behind; if (!playingWithoutSound) soundPlayedBefore = played; soundStuck() }
        // Jan 2, 2027 (#88, #90): 5.1 sound the TV can't keep up with is played in stereo, before going without sound.
        playback.onTryStereo = { f -> stereoSound.take(f).also { if (it) trail("5.1 sound in stereo from now on: it held playback up") } }
        liveRewind.onFresh = { soundAfterTrouble() }
        recordings.recorder.watchedAddress = { p -> recordings.recorder.shared.live?.takeIf { currentKey == p.channelKey && vodPlaying == null && !streamParked && streamingNow } }
        recordings.usesSameStream = { p -> onScreen && streamingNow && !streamParked && (if (vodPlaying == null) currentKey != p.channelKey else vodPlaying?.kind != Recordings.KIND) && playingPlaylist() == p.playlistId }
        liveRewind.onShareTested = { v, r -> account.token?.let { t -> viewModelScope.launch { tellShare(t, v, r) } } }
        playback.onNeverStarted = { neverStarted() }
        playback.onSlowTitle = { slow -> if (slow) titleWait.hold() else titleWait.clear(); titleArrivingSlowly = slow }
        playback.onPlayerStuck = { why, started -> playerStuck(why, started) }
        playback.softwareTooSlow = { w, h -> decoders.softwareTooSlow(w, h) }
        playback.onSoftwareBehind = { w, h -> decoders.softwareFellBehind(w, h) }
        playback.softwareOnly = { decoders.allSoftware }
        playback.onRetimed = { soundRetimed = true }
        if (startSplash) viewModelScope.launch {
            val t0 = android.os.SystemClock.uptimeMillis()
            fun waited() = android.os.SystemClock.uptimeMillis() - t0
            while (waited() < SPLASH_MAX_MS) {
                delay(100) // first, so everything this reads exists before it's read (the view model is still starting)
                val ready = playlists.none { it.enabled } || (channels.isNotEmpty() && guide.isNotEmpty())
                if (ready && waited() >= SPLASH_MIN_MS) break
            }
            trail("start-up screen closed after ${waited()} ms (channels ${channels.size}, guide ${guide.size})")
            startSplash = false
            markStart("guide on screen")
            guideFocusTick++
        }
        val load = com.avidviewer.tv.data.DeviceLoad(app)
        playback.deviceLoad = { load.text() }
        playback.screenName = { screenNow }
        playback.panelOpen = { avPanel }
        watchVideoOnScreen()
        // Nov 15: the stream is reopened when the picture sticks or the data stops (PlaybackMonitor.checkReconnect).
        playback.behindLive = { liveRewind.behind }
        playback.onReconnect = { live, full, other -> reconnectStream(live, full, other) }
        playback.onStuckAfterReconnect = { why -> newPlayerWhenStuck(why) }
        viewModelScope.launch {
            var tick = 0
            while (true) {
                delay(1_000)
                val before = playbackLog.entries().size
                liveRewind.tick()
                if (vodPlaying?.kind != Recordings.KIND) recordings.donePlaying()
                if (recordings.on && recordings.series.isNotEmpty() && android.os.SystemClock.elapsedRealtime() >= recordings.planAt) planSeries()
                playback.sample()
                if (playbackLog.entries().size != before) playbackLogRev++
                // Not while a stream is starting; checked every minute.
                if (++tick % 60 == 30) maybeAutoSendPlaybackLog()
                if (tick % 60 == 45) maybeSendSecurityAlert()
            }
        }
    }

    /** Dec 17, 2026: the sound of the current stream is turned off because the TV couldn't play it (stuck clock). */
    var playingWithoutSound by mutableStateOf(false); private set

    /** The stream's clock stuck (no sound, picture still): play it without its sound, until the next stream. */
    private fun soundStuck() {
        if (playingWithoutSound) return
        playingWithoutSound = true
        trail("sound off: the TV's sound output isn't taking this stream's sound")
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
        showNotice("This TV can't play this channel's sound: playing it without sound.", 6000)
    }

    /** The stream ([playingKey]) and how many things were tried for it not starting (Dec 17, 2026). */
    private var neverStartedKey: String? = null
    private var neverStartedTries = 0
    /** The app chose another sound track for the last stream (not the viewer). */
    private var soundTrackTried = false

    /**
     * Dec 17, 2026 (owner, some Marcos channels on a Fire TV, fine on an iPad): a picture shows, then nothing plays.
     * First the other video decoder is tried, then the stream without its sound; each is logged.
     */
    private fun neverStarted() {
        val key = playingKey() ?: return
        if (key != neverStartedKey) { neverStartedKey = key; neverStartedTries = 0 }
        // Dec 17, 2026 (beta 10 on the Google TV Streamer): without its sound it played, so another sound track comes
        // first, when the stream has one, before going without sound.
        val sound = player.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
        val playingAt = sound.indexOfFirst { it.isSelected }
        when (neverStartedTries++) {
            // Dec 23, 2026 (#49): not the software decoder when it can't keep up with this picture on this TV.
            0 -> {
                val f = player.videoFormat
                if (decoders.usesOther(key) || (!decoders.allSoftware && (f == null || f.width <= 0 || decoders.softwareMayTake(f.width, f.height, f.frameRate, f.sampleMimeType ?: f.codecs)))) {
                    playback.neverStartedTry("trying the other video decoder"); reconnectStream(live = vodPlaying == null, full = true, otherDecoder = true)
                } else neverStarted()
            }
            // Dec 18, 2026: the stream-reading settings (key frames not marked the standard way, frame edges found by
            // reading) only for a stream that needs them; read that way, one TV dropped most frames on every channel.
            1 -> { playback.neverStartedTry("reading the stream another way"); com.avidviewer.tv.data.SoundAlign.useAlt = true; reconnectStream(live = vodPlaying == null, full = true) }
            2 -> if (sound.size > 1) {
                val next = sound[(playingAt + 1).mod(sound.size)]
                playback.neverStartedTry("trying its other sound track (${playback.trackText(next)})")
                soundTrackTried = true
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(next.mediaTrackGroup, 0)).build()
                reconnectStream(live = vodPlaying == null, full = true)
            } else { neverStartedTries++; neverStarted() }
            3 -> { playback.neverStartedTry("trying without its sound"); soundStuck(); reconnectStream(live = vodPlaying == null, full = true) }
            else -> playback.neverStartedTry("nothing more to try on this TV", again = false)
        }
    }

    /** A new stream: its sound is on again (it may be a format the TV plays). */
    // ---------------- sound timing (Dec 17, 2026) ----------------
    private val soundPrefs by lazy { getApplication<android.app.Application>().getSharedPreferences("sound-timing", 0) }
    /** The current stream's sound was lined up with its picture (SoundAlign): Picture & sound shows Sound timing. */
    var soundRetimed by mutableStateOf(false); private set
    /** The channel (or movie/episode) the sound timing is for, and its playlist. Dec 17, 2026 (owner): per channel. */
    private var soundTimingFor: String? = null
    private var soundTimingPid: String? = null

    /**
     * How much later (ms) the lined-up sound of [key] plays: the viewer's setting for that channel. Dec 17, 2026 (owner,
     * evening): it differs by channel, so it's kept per channel; a value set the day before for the whole playlist
     * ("p:" + playlist, then the bare playlist id) is the starting point for channels not set yet.
     */
    fun soundDelayMs(key: String?, pid: String? = null): Long {
        // Dec 18, 2026 (owner: "Share across TVs"): the account's value for this stream comes first.
        soundAccountKey(key)?.let { k -> if (soundPrefs.contains("a:$k")) return soundPrefs.getLong("a:$k", 0L) }
        if (key != null && soundPrefs.contains("c:$key")) return soundPrefs.getLong("c:$key", 0L)
        return pid?.let { soundPrefs.getLong(it, 0L) } ?: 0L
    }
    /** The value being chosen, before it's applied (the stream starts again 1.5 s after the last press). */
    private var soundDelayChoosing by mutableStateOf<Long?>(null)
    private var soundDelayJob: Job? = null
    val soundDelayNow: Long get() = soundDelayChoosing ?: soundDelayMs(soundTimingFor, soundTimingPid)

    /** A stream starts: its lined-up sound is moved by the channel's setting. */
    private fun soundTimingStarting(key: String?, pid: String?, shownKey: String? = null) {
        // A value kept under the channel's shown key (1.33.0 beta 2-3) moves to the stream's own key.
        if (key != null && shownKey != null && shownKey != key && !soundPrefs.contains("c:$key") && soundPrefs.contains("c:$shownKey"))
            soundPrefs.edit().putLong("c:$key", soundPrefs.getLong("c:$shownKey", 0L)).apply()
        soundTimingFor = key; soundTimingPid = pid
        com.avidviewer.tv.data.SoundAlign.useAlt = false // a new stream is read the usual way first
        soundRetimed = false
        soundDelayJob?.cancel(); soundDelayChoosing = null
        com.avidviewer.tv.data.SoundAlign.extraUs = soundDelayMs(key, pid) * 1000
        reportPlayingSoon()
    }

    /**
     * Dec 18, 2026 (owner: "Share across TVs"): the name a stream's Sound timing has on the account: a keyed hash (with
     * the history key) of its playlist's account id and the stream, so the website can't tell which channel it is.
     * Null when the playlist isn't on the account or this TV has no history key: then it stays on this TV.
     */
    private val soundKeys = HashMap<String, String?>()
    private fun soundAccountKey(key: String?): String? {
        if (key == null || !account.linked) return null
        return soundKeys.getOrPut(key) {
            val remote = playlists.firstOrNull { it.id == key.substringBefore(':') }?.remoteId?.takeIf { it.isNotBlank() } ?: return null
            val hk = account.historyKey ?: return null
            val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(hk, "HmacSHA256")) }
            val d = mac.doFinal("sound:$remote:${key.substringAfter(':')}".toByteArray())
            android.util.Base64.encodeToString(d.copyOf(24), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        }
    }

    /** The account's Sound timing values, with this TV's own from before sharing sent up once (during history sync). */
    private suspend fun syncSoundTimings(token: String) {
        val acct = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.soundTimings(token, accountApi) } }.getOrNull() ?: return
        val e = soundPrefs.edit()
        for ((k, v) in acct) if (soundPrefs.getLong("t:$k", 0L) < v.second) e.putLong("a:$k", v.first).putLong("t:$k", v.second)
        e.apply()
        // Set on this TV before sharing (1.33.0 betas 1-3): sent up unless the account already has that stream.
        if (!soundPrefs.getBoolean("sent", false)) {
            for ((name, v) in soundPrefs.all) {
                if (!name.startsWith("c:") || v !is Long) continue
                val k = soundAccountKey(name.removePrefix("c:")) ?: continue
                if (k in acct) continue
                runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.saveSoundTiming(token, k, v, accountApi) } }
                    .onSuccess { at -> soundPrefs.edit().putLong("a:$k", v).putLong("t:$k", at).apply() }
            }
            soundPrefs.edit().putBoolean("sent", true).apply()
        }
    }

    /** Picture & sound › Sound timing: saved for this channel, and the stream starts again with it. */
    fun setSoundDelay(ms: Long) {
        val key = soundTimingFor ?: return
        soundDelayChoosing = ms
        // Dec 18, 2026 (owner: the setting was gone after an update): saved at once, on disk before anything else
        // happens; only starting the stream again waits for the presses to stop.
        soundPrefs.edit().putLong("c:$key", ms).apply { soundAccountKey(key)?.let { k -> putLong("a:$k", ms) } }.commit()
        soundDelayJob?.cancel()
        soundDelayJob = viewModelScope.launch {
            delay(1_500)
            // To the account once the presses stop, for the other TVs.
            val k = soundAccountKey(key); val token = account.token
            if (k != null && token != null) launch {
                runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.saveSoundTiming(token, k, ms, accountApi) } }
                    .onSuccess { at -> soundPrefs.edit().putLong("t:$k", at).apply() }
            }
            soundDelayChoosing = null
            com.avidviewer.tv.data.SoundAlign.extraUs = ms * 1000
            trail("sound timing ${ms / 1000.0} s")
            reconnectStream(live = vodPlaying == null, full = true)
        }
    }

    private var transportJob: Job? = null
    /** Beta builds: whether the TV's own sound was muted after a transport button (Dec 24, 2026), for the playback log. */
    fun transportPressed(button: String, from: String?) {
        if (!betaInstalled || transportJob?.isActive == true) return
        val am = getApplication<android.app.Application>().getSystemService(android.media.AudioManager::class.java) ?: return
        fun state() = runCatching { "volume ${am.getStreamVolume(3)} of ${am.getStreamMaxVolume(3)}" + if (am.isStreamMute(3)) ", muted" else "" }.getOrDefault("unknown")
        val before = state()
        transportJob = viewModelScope.launch {
            delay(2_000)
            val after = state()
            playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Transport button pressed ($button, from ${from ?: "an unnamed remote"}; pausing live TV is ${if (liveRewind.on) "on" else "off"}, ${if (player.isPlaying) "playing" else "not playing"}): the TV's sound " + (if (after == before) "stayed at $before." else "went from $before to $after."))
        }
    }

    /** The sound of the stream playing was given up on after it had played. */
    private var soundPlayedBefore = false
    private fun soundAfterTrouble() { if (playingWithoutSound && soundPlayedBefore) { trail("sound on again: it played before"); soundBackOn() } }

    private fun soundBackOn() {
        soundPlayedBefore = false
        // A sound track chosen for the last stream (Dec 17, 2026) isn't this one's.
        if (soundTrackTried) {
            soundTrackTried = false
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO).build()
        }
        if (!playingWithoutSound) return
        playingWithoutSound = false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, false).build()
    }

    private val playerListener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { paused = !playWhenReady }
            override fun onPlayerError(error: PlaybackException) = playerFailed(error)
            // Nov 22, 2026: a movie or episode that plays to its end is watched, even when the stream gives no length.
            override fun onPlaybackStateChanged(state: Int) {
                streamingNow = state == Player.STATE_BUFFERING || state == Player.STATE_READY // the background download waits
                if (state == Player.STATE_ENDED) { markEndedWatched(); if (vodPlaying == null) liveRewind.ended() }
                if (state == Player.STATE_READY) { connectTries = 0; inUseQuiet = 0; inUseLookupJob?.cancel(); if (inUse != null) { inUse = null; inUseJob?.cancel() } }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                videoBusy = isPlaying
                if (isPlaying) { playerError = null; decoderRetried = null; if (vodPlaying != null) titlePlayed = true; if (vodPlaying == null) currentKey?.let { noteFailedChannel(it, false) } }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { tracksChanged(tracks) }
            override fun onRenderedFirstFrame() { pictureAt = android.os.SystemClock.uptimeMillis(); if (firstPictureAt == 0L) { firstPictureAt = android.os.SystemClock.uptimeMillis() - startedUptime } }
        }

    init {
        player.addListener(playerListener)
        viewModelScope.launch {
            while (true) {
                now = System.currentTimeMillis()
                // The update reminder comes due while the app stays open; a TV left on for days still hears
                // of new versions (checked every 6 hours when automatic checks are on).
                if (update != null) onUpdateFound(now)
                checkExpiryReminders(now)
                if (prefs.autoUpdateCheck && lastUpdateCheck > 0 && now - lastUpdateCheck > 6 * 60 * 60 * 1000L) checkForUpdate(quiet = true)
                // Linked to an account: check in a minute after start, then every 10 minutes (removed TVs unlink; Reload
                // channels and Check my subscription on the website are picked up). Was every 6 hours before Nov 21, 2026.
                if (account.linked && now - lastAccountCheck > (if (lastAccountCheck == 0L) 60_000L else 10 * 60 * 1000L) && now - startedAt > 60_000L) checkAccount()
                delay(15_000)
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                // Schedules and scores: every minute while Sports is on screen and a game is live, every
                // 5 minutes otherwise while it's on screen; in the background only every 30 minutes.
                val sportsVisible = screen == Screen.SPORTS || (screen == Screen.PLAYER && playContext == PlayContext.SPORTS)
                val age = System.currentTimeMillis() - sportsFetchedAt
                val due = if (sportsVisible) (if (sportGames.any { it.game.live }) 60_000L else 5 * 60_000L) else 30 * 60_000L
                if (sportsFetchedAt > 0 && age >= due) refreshSports()
                // Nov 18: Sports is ready before it's opened: 2 minutes after start (channels and guide in), on every
                // TV with live TV and a league switched on; not for a Kids profile (it has no Sports).
                else if (sportsFetchedAt == 0L && quietStartDone.isCompleted && System.currentTimeMillis() - startedAt > SPORTS_PRELOAD_AFTER && !profile.kids &&
                    livePlaylists.any { it.enabled } && leaguesOn().isNotEmpty() && onScreen) refreshSports()
            }
        }
        viewModelScope.launch {
            while (true) {
                refreshWeather()
                delay(30 * 60 * 1000L) // every 30 minutes
            }
        }
        if (shortGuide) viewModelScope.launch { while (true) { delay(10 * 60 * 1000L); runCatching { moveGuideOn() } } }
        // The guide downloads again on the chosen schedule even when the app stays open for days.
        viewModelScope.launch {
            delay(15 * 60 * 1000L)
            while (true) {
                runCatching {
                    activePlaylist()?.let { p ->
                        val at = withContext(Dispatchers.IO) { live.guideSavedAt(p.id) }
                        if (at > 0 && System.currentTimeMillis() - at > guideMs() && guideBusy == null) refreshGuide(p)
                    }
                    syncAllPlaylists(force = false)
                }
                delay(15 * 60 * 1000L)
            }
        }
        Updater.onStatus = { msg ->
            viewModelScope.launch {
                installAnswered = true
                updateBusy = false
                updateStatus = if (msg == Updater.NO_CONFIRM) "The installer screen didn't open. Choose Open installer to finish." else msg
            }
        }
        if (prefs.autoUpdateCheck) viewModelScope.launch { afterQuietStart(); checkForUpdate(quiet = true) }
        if (activePlaylist() == null) { screen = Screen.SETTINGS; settingsSection = "playlists"; navMode = NavMode.COLLAPSED }
        // First time (1.6.0): with no playlists at all, a welcome screen comes first.
        if (playlists.isEmpty()) showWelcome = true
        activePlaylist()?.let { loadActive(refresh = false) }
        maybeRemindToLink()
        applyDiscoverStart()
        // 1.17.1: series being watched are checked for new episodes (twice a day), so they come back to Continue watching.
        if (android.os.Build.FINGERPRINT != "robolectric") viewModelScope.launch {
            delay(45_000)
            afterQuietStart()
            // Dec 3, 2026 (owner): hourly (was every 6 hours, each series at most every 12: a new episode took up to 18 h).
            while (true) { checkSeriesForNewEpisodes(); delay(3600_000L) }
        }
    }

    // ---------------- linking for licensing (1.16.1) ----------------
    /**
     * Devices are tied to an account. One that has playlists but was never linked keeps working; a few seconds after
     * start it shows "Link this device to your account" with its code, which Not now puts off for 7 days.
     */
    var linkReminder by mutableStateOf(false); private set

    /**
     * 1.22.0 (owner, Nov 20): a device that isn't linked can't be used until it is. A full-screen "Link this device"
     * covers everything (no Not now; Back leaves the app) and nothing plays. New installs link from the welcome screen.
     * A device removed from its account, or signed out, gets it again. Off in tests, which turn it on where they check it.
     */
    var requireLink by mutableStateOf(android.os.Build.FINGERPRINT != "robolectric")
    val linkRequired: Boolean get() = requireLink && accountEmail == null && !showWelcome

    /** Shown with Link this device: stops what's playing and keeps a code on screen. */
    fun linkRequiredShown() {
        if (player.isPlaying || player.playWhenReady) { player.playWhenReady = false; player.stop() }
        if (linkCode == null && linkJob?.isActive != true) startLinking()
    }
    /** Off in tests, which turn it on where they check it. */
    var remindToLink = android.os.Build.FINGERPRINT != "robolectric"
    internal fun maybeRemindToLink(wait: Long = 4000) {
        if (!remindToLink || requireLink || account.linked || playlists.isEmpty()) return
        if (System.currentTimeMillis() - account.linkReminderAt < LINK_REMINDER_EVERY) return
        viewModelScope.launch {
            delay(wait)
            if (!account.linked && !showWelcome) { linkReminder = true; if (linkCode == null) startLinking() }
        }
    }
    fun remindLinkLater() {
        account.linkReminderAt = System.currentTimeMillis()
        linkReminder = false
        if (linkCode != null && screen != Screen.SETTINGS) cancelLinking()
    }

    // ---------------- time ----------------
    /** "auto" uses the postal code's zone when one is set, otherwise the device's zone. */
    val timeZone: TimeZone
        get() = when {
            prefs.timeZone == "device" -> TimeZone.getDefault()
            prefs.timeZone == "auto" && prefs.placeTz.isNotBlank() -> TimeZone.getTimeZone(prefs.placeTz)
            prefs.timeZone == "auto" -> TimeZone.getDefault()
            else -> TimeZone.getTimeZone(prefs.timeZone)
        }

    fun timeZoneSource(): String = when {
        prefs.timeZone == "auto" && prefs.placeTz.isNotBlank() -> "From postal code ${prefs.postalCode} (${prefs.placeName})"
        prefs.timeZone == "auto" || prefs.timeZone == "device" -> "From this device"
        else -> "Set manually"
    }

    // ---------------- postal code & weather ----------------
    /**
     * Nov 26, 2026: a postal code set on the website (first-time setup) reaches every TV. Taken once per change there,
     * so a code chosen later on the TV (Settings › Location & weather) stays until the website's changes again.
     */
    fun takeAccountPostal(m: com.avidviewer.tv.data.AccountApi.Me) {
        takeAccountSuggest(m)
        val code = m.postalCode
        // Dec 17, 2026 (#67): the account has none yet but this TV does: it becomes the account's, for TVs added later.
        if (code == null) { if (prefs.postalCode.isNotBlank()) sendPostal(prefs.postalCode); return }
        if (m.postalAt <= prefs.postalAccountAt) return
        updatePrefs { it.copy(postalAccountAt = m.postalAt) }
        if (!code.equals(prefs.postalCode, ignoreCase = true)) setPostalCode(code, fromAccount = true)
    }

    /**
     * Dec 18, 2026 (owner: suggested locals showed in My List on a TV once the account's postal code reached it, though
     * they'd been turned off): "Suggest local channels" follows the account, most recent change wins. A TV that chose
     * "off" before this existed sends it, so the others follow.
     */
    private fun takeAccountSuggest(m: com.avidviewer.tv.data.AccountApi.Me) {
        val on = m.suggest
        if (on == null) { if (!prefs.showSuggestions) sendSuggest(false); return }
        if (m.suggestAt <= prefs.suggestAccountAt) return
        updatePrefs { it.copy(suggestAccountAt = m.suggestAt, showSuggestions = on) }
        if (on) refreshSuggestions()
    }

    private fun sendSuggest(on: Boolean) {
        val token = account.token ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.suggestLocal(token, on, accountApi) } }
                .onSuccess { at -> if (at > 0) updatePrefs { it.copy(suggestAccountAt = at) } }
        }
    }

    /** Dec 17, 2026 (#67): a postal code chosen on this TV goes to the account (the most recent change wins). */
    private fun sendPostal(code: String) {
        val token = account.token ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.postal(token, code, accountApi) } }
                .onSuccess { at -> if (at > 0) updatePrefs { it.copy(postalAccountAt = at) } }
        }
    }

    fun setPostalCode(code: String, fromAccount: Boolean = false) {
        val c = code.trim().uppercase()
        if (c.isEmpty()) {
            updatePrefs { it.copy(postalCode = "", placeName = "", placeTz = "", lat = 0.0, lon = 0.0) }
            weather = null
            postalStatus = "Postal code removed."
            if (!fromAccount) sendPostal("")
            return
        }
        viewModelScope.launch {
            postalStatus = "Looking up $c…"
            val place = try {
                withContext(Dispatchers.IO) { WeatherService.lookup(c) }
            } catch (e: Exception) {
                postalStatus = "Couldn't look up $c: ${e.message}"
                return@launch
            }
            if (place == null) {
                postalStatus = "No place found for $c. Check the code and try again."
                return@launch
            }
            updatePrefs { it.copy(postalCode = c, placeName = place.name, placeTz = place.timeZone, lat = place.lat, lon = place.lon) }
            if (!fromAccount) sendPostal(c)
            postalStatus = "Found ${place.name}."
            refreshWeather()
            refreshSuggestions()
        }
    }

    fun setUnits(u: String) {
        updatePrefs { it.copy(units = u) }
        viewModelScope.launch { refreshWeather() }
    }

    private suspend fun refreshWeather() {
        val p = prefs
        if (!p.showWeather || p.postalCode.isBlank() || (p.lat == 0.0 && p.lon == 0.0)) return
        try {
            weather = withContext(Dispatchers.IO) { WeatherService.current(p.lat, p.lon, p.units) }
            weatherError = null
        } catch (e: Exception) {
            weatherError = "Weather unavailable"
        }
    }

    fun toggleWeather() {
        updatePrefs { it.copy(showWeather = !it.showWeather) }
        if (prefs.showWeather) viewModelScope.launch { refreshWeather() }
    }

    /** e.g. "62°F · Partly cloudy", or null when weather is off or not set up. */
    fun weatherLine(): String? {
        if (!prefs.showWeather || prefs.postalCode.isBlank()) return null
        val w = weather ?: return weatherError
        return "${w.temp}°${w.units}" + if (w.condition.isNotBlank()) " · ${w.condition}" else ""
    }

    fun fmtTime(ms: Long): String {
        val pattern = if (DateFormat.is24HourFormat(getApplication())) "HH:mm" else "h:mm a"
        return SimpleDateFormat(pattern, Locale.getDefault()).apply { timeZone = this@AppViewModel.timeZone }.format(ms)
    }

    fun fmtDate(ms: Long): String =
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).apply { timeZone = this@AppViewModel.timeZone }.format(ms)

    fun zoneLabel(): String = timeZone.getDisplayName(timeZone.inDaylightTime(java.util.Date(now)), TimeZone.SHORT)

    // ---------------- playlists ----------------
    /**
     * Playlists that are switched on and that the profile in use may see (1.14.0: a playlist sent from avidviewer.app can
     * be limited to some profiles); the others are kept but hidden everywhere.
     */
    val shownPlaylists: List<Playlist> get() = playlists.filter { isOn(it) }
    fun isOn(p: Playlist) = p.enabled && p.visibleTo(profile)

    /** Playlist that feeds the TV Guide and Sports: switched on, with live TV on (any switched-on one as a last resort). */
    fun activePlaylist(): Playlist? =
        shownPlaylists.firstOrNull { it.id == prefs.activePlaylist && it.liveOn } ?: livePlaylists.firstOrNull()
            ?: shownPlaylists.firstOrNull { it.id == prefs.activePlaylist } ?: shownPlaylists.firstOrNull()

    /**
     * Playlists the TV Guide lists: switched on with live TV on. Nov 28, 2026 (owner): in the account's playlist order
     * for live TV (avidviewer.app › Playlists), primary first; playlists it doesn't rank (typed on this TV) after them.
     */
    val livePlaylists: List<Playlist> get() = shownPlaylists.filter { it.liveOn }.let { l ->
        val order = liveOrder
        if (order.isEmpty()) l else l.sortedBy { p -> order.indexOf(p.remoteId).let { if (p.remoteId.isEmpty() || it < 0) Int.MAX_VALUE else it } }
    }
    /**
     * One Live TV (Nov 28, 2026, owner): with two or more live playlists, Live TV shows them as one: categories with the
     * same name joined, copies of a channel combined (the primary playlist's first), and no playlist step.
     */
    // Dec 3, 2026 (owner): One Live TV with any number of live playlists, one too (most of the merging and mapping
    // happens within one playlist).
    val oneLive: Boolean get() = prefs.oneLiveTv && livePlaylists.isNotEmpty()

    // ---------------- shared channel maps (Nov 29, 2026) ----------------
    /** The shared maps the account's playlists use (from the last check-in), by this TV's playlist id. */
    private var mapRefsMemo: Triple<String, List<Any>, Map<String, com.avidviewer.tv.data.AccountApi.MapRef>>? = null
    private fun mapRefs(): Map<String, com.avidviewer.tv.data.AccountApi.MapRef> {
        // Dec 4, 2026: kept until the account's maps or the playlists change (channel names ask for every channel).
        val memo = mapRefsMemo
        if (memo != null && memo.first == account.maps && memo.second === playlists) return memo.third
        return mapRefsNow().also { mapRefsMemo = Triple(account.maps, playlists, it) }
    }
    private fun mapRefsNow(): Map<String, com.avidviewer.tv.data.AccountApi.MapRef> {
        val refs = runCatching { com.avidviewer.tv.data.AccountApi.mapRefsOf(org.json.JSONArray(account.maps)) }.getOrDefault(emptyList())
        return refs.mapNotNull { r -> playlists.firstOrNull { it.remoteId == r.pl || it.id == r.pl }?.let { it.id to r } }.toMap()
    }
    private fun mappedPids(): Set<String> = mapRefs().keys
    /** Dec 3, 2026 (owner): the One Live TV switch is offered whenever there's a live playlist. */
    val oneLiveOffered: Boolean get() = livePlaylists.isNotEmpty()
    private fun mapFile(id: String) = java.io.File(java.io.File(getApplication<android.app.Application>().filesDir, "maps").apply { mkdirs() }, id.replace(Regex("[^A-Za-z0-9_]"), "_") + ".json")
    private val loadedMaps = java.util.concurrent.ConcurrentHashMap<String, com.avidviewer.tv.data.OneLive.ChannelMap>()
    /** The saved maps for [pids] (read from the TV's storage once, then kept). */
    private fun mapsFor(pids: List<String>): Map<String, com.avidviewer.tv.data.OneLive.ChannelMap> {
        val refs = mapRefs()
        return pids.mapNotNull { pid ->
            val r = refs[pid] ?: return@mapNotNull null
            val m = loadedMaps[r.id]?.takeIf { it.rev == r.rev } ?: mapFile(r.id).takeIf { it.isFile }?.let { f ->
                com.avidviewer.tv.data.OneLive.ChannelMap.parse(f.readText())?.also { loadedMaps[r.id] = it } }
            m?.let { pid to it }
        }.toMap()
    }

    /**
     * After a check-in: downloads maps that are new or changed (then combines again), and when this TV (an admin's) is
     * asked, builds one from its playlist's channels with the rules and uploads it.
     */
    private suspend fun takeMaps(token: String, refs: List<com.avidviewer.tv.data.AccountApi.MapRef>) {
        val before = account.maps
        account.maps = org.json.JSONArray(refs.map { org.json.JSONObject().put("pl", it.pl).put("id", it.id).put("rev", it.rev).put("build", it.build) }).toString()
        var changed = before != account.maps && refs.isEmpty() != (before == "[]")
        for (r in refs) {
            val pl = playlists.firstOrNull { it.remoteId == r.pl && it.liveOn } ?: continue
            if (r.build) {
                // A failed build is told to the website (Admin › Channel maps shows it), never kept to this TV.
                val v = accountInfo().appVersion
                val err = try {
                    val built = withContext(Dispatchers.Default) {
                        liveReady()
                        val chs = live.channels(pl.id)
                        if (chs.isEmpty()) null else com.avidviewer.tv.data.OneLive.mapOf(chs, uhdScreen)
                    }
                    if (built == null) "this TV has no channels for the playlist yet"
                    else withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.uploadMap(token, r.id, built, v, accountApi) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { e.javaClass.simpleName + ": " + (e.message ?: "") }
                if (err == null) trail("map built and sent") else {
                    trail("map build failed")
                    withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.mapBuildFailed(token, r.id, err, v, accountApi) }
                }
                continue // the new one is downloaded at the next check-in
            }
            val saved = loadedMaps[r.id]?.rev ?: mapFile(r.id).takeIf { it.isFile }?.let { f -> com.avidviewer.tv.data.OneLive.ChannelMap.parse(f.readText())?.rev }
            if (saved == r.rev) continue
            val text = withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.channelMap(token, r.id, accountInfo().appVersion, accountApi) } ?: continue
            val m = com.avidviewer.tv.data.OneLive.ChannelMap.parse(text) ?: continue
            withContext(Dispatchers.IO) { mapFile(r.id).writeText(text) }
            loadedMaps[r.id] = m
            trail("map ${m.size} channels")
            changed = true
        }
        if (changed && prefs.oneLiveTv) loadActive(refresh = false)
    }

    internal fun takeMapForTests(pid: String, text: String) {
        val m = com.avidviewer.tv.data.OneLive.ChannelMap.parse(text) ?: return
        val pl = playlists.first { it.id == pid }
        account.maps = org.json.JSONArray().put(org.json.JSONObject().put("pl", pl.remoteId?.takeIf { it.isNotBlank() } ?: pid).put("id", m.id).put("rev", m.rev).put("build", false)).toString()
        mapFile(m.id).writeText(text)
        loadedMaps[m.id] = m
    }
    /** Whether [pid]'s channels are in the guide now (the playlist in use, or every live playlist with One Live TV). */
    fun isLiveNow(pid: String?): Boolean = pid != null && (if (oneLive) livePlaylists.any { it.id == pid } else pid == activePlaylist()?.id)
    /** The live playlists after the Back step: none with One Live TV (it behaves like one playlist). */
    val playlistStep: Boolean get() = livePlaylists.size > 1 && !oneLive

    // Read when first needed (the list is used while the view model is still being set up).
    private var liveOrderCache: List<String>? = null
    val liveOrder: List<String>
        get() = liveOrderCache ?: (runCatching { account.liveOrder.split(',').filter { it.isNotBlank() } }.getOrNull() ?: emptyList()).also { liveOrderCache = it }

    /** Playlists Movies, Series, Discover and search can use: switched on with movies & series on. */
    val vodPlaylists: List<Playlist> get() = shownPlaylists.filter { it.vodOn }

    /** First playlist with movies & series (used only for messages). */
    fun vodPlaylist(): Playlist? = vodPlaylists.firstOrNull()

    /**
     * Movies, Series and Discover show movies & series from every playlist that has them switched on, merged.
     * They load the first time one of those screens opens (or again with [refresh]).
     */
    fun ensureVod(refresh: Boolean = false) {
        val pls = vodPlaylists
        if (pls.isEmpty()) { vod = emptyList(); vodLoadedFor = null; return }
        val sig = pls.joinToString(",") { it.id }
        if (!refresh && vodLoadedFor == sig) return
        vodLoadedFor = sig
        viewModelScope.launch {
            for (p in pls) {
                loadVodSource(p, refresh, sig)
                if (vodLoadedFor != sig) return@launch
                vod = allTitles(pls.map { it.id })
                vodVersion++
            }
            vodLoading = false
        }
    }

    /** Every title of these playlists (movies, episodes and series), read from the catalog a page at a time. */
    private fun allTitles(pids: List<String>): List<VodItem> {
        val a = com.avidviewer.tv.data.PagedTitles(catalog, com.avidviewer.tv.data.Catalog.Query("movie", pids, includeHidden = true))
        val b = com.avidviewer.tv.data.PagedTitles(catalog, com.avidviewer.tv.data.Catalog.Query("series", pids, includeHidden = true))
        return object : AbstractList<VodItem>(), RandomAccess {
            override val size get() = a.size + b.size
            override fun get(index: Int) = if (index < a.size) a[index] else b[index - a.size]
            // By identity, like PagedTitles: comparing items would read the whole catalog.
            override fun equals(other: Any?) = this === other
            override fun hashCode() = System.identityHashCode(this)
        }
    }

    /** Titles saved by versions before the catalog database: move them in once (any screen may need them). */
    private suspend fun importOldTitles(p: Playlist): Boolean = withContext(Dispatchers.IO) {
        var oldFormat = false
        if (!catalog.has(p.id)) {
            val saved = store.loadVod(p.id).distinctBy { it.key }
            if (saved.isNotEmpty()) {
                oldFormat = saved.all { it.category.isBlank() }
                catalog.replace(p.id, saved.asSequence()) { vodHiddenNow(it) }
            }
            store.deleteVodFile(p.id)
        }
        oldFormat
    }

    /** Hidden flag for a title being saved to the catalog. */
    private fun vodHiddenNow(v: VodItem) = isVodHidden(v)

    /** Loads (and downloads when needed) one playlist's movies & series; returns them. */
    private suspend fun loadVodSource(p: Playlist, refresh: Boolean, sig: String) {
        vodLoading = true
        val oldFormat = importOldTitles(p)
        if (vodLoadedFor != sig) return
        val empty = withContext(Dispatchers.IO) { !catalog.has(p.id) }
        // An M3U playlist with live TV off: its movies come from the same file, so read it just for them.
        if (p.isM3u && (refresh || empty) && !p.liveOn) {
            status = "Loading movies from ${p.name}…"
            runCatching {
                val done = ingestVod(p.id) { add -> M3u.read(p, add) }
                status = "Loaded ${done.added} movies and series."
            }.onFailure { vodError = "Movies couldn't load: ${it.message}" }
        }
        // Re-download when asked, when nothing is saved, or when the saved list predates categories.
        if (!p.isM3u && (refresh || empty || oldFormat)) {
            status = "Loading movies from ${p.name}…"
            val (movies, series, err) = ingestOwnVod(p) { viewModelScope.launch { status = "Loading series…" } }
            vodError = err
            status = vodError ?: "Loaded $movies movies and $series series."
        }
    }

    /** Forget loaded movies & series (after a playlist change); they load again when a VOD screen opens. */
    private fun resetVod() {
        vod = emptyList(); vodLoadedFor = null; otherVod.clear()
        vodVersion++ // the copies of a title found before may be of a playlist that's now off, or lack a new one's
        if (screen == Screen.MOVIES || screen == Screen.SERIES || screen == Screen.DISCOVER) ensureVod()
    }

    fun addPlaylist(name: String, type: String, server: String, user: String, pass: String, m3u: String, epg: String, liveOn: Boolean = true, vodOn: Boolean = true) {
        val p = Playlist(
            id = UUID.randomUUID().toString().take(8),
            name = name.ifBlank { if (type == "xtream") "My provider" else "M3U playlist" },
            type = type, server = server.trim(), username = user.trim(), password = pass,
            m3uUrl = m3u.trim(), liveOn = liveOn, vodOn = vodOn,
            // A guide address typed when adding becomes the playlist's first guide source (the provider's guide stays on too).
            epgSources = if (epg.isBlank()) emptyList() else listOf(EpgSource(newSourceId(), "Guide address", epg.trim())),
        )
        viewModelScope.launch {
            busy = true
            status = "Checking ${p.name}…"
            val problem = withContext(Dispatchers.IO) {
                if (p.isXtream) Xtream.checkLogin(p) else if (p.m3uUrl.isBlank()) "Enter the playlist link." else null
            }
            if (problem != null) {
                status = problem
                busy = false
                return@launch
            }
            val added = withOldId(p)
            playlists = playlists + added
            savePlaylists()
            updatePrefs { it.copy(activePlaylist = added.id) }
            busy = false
            status = "Added ${p.name}."
            playlistSaved++
            loadActive(refresh = true)
        }
    }

    /** Bumped after a playlist is added or edited successfully, so the form can close. */
    var playlistSaved by mutableStateOf(0); private set

    /** Saves changes to a playlist. A blank [pass] keeps the current password. Logins are checked first. */
    fun updatePlaylist(id: String, name: String, type: String, server: String, user: String, pass: String, m3u: String, epg: String) {
        val old = playlists.firstOrNull { it.id == id } ?: return
        val p = old.copy(
            name = name.ifBlank { old.name }, type = type, server = server.trim(), username = user.trim(),
            password = pass.ifEmpty { old.password }, m3uUrl = m3u.trim(),
            epgSources = if (epg.isBlank() || old.epgSources.any { it.url == epg.trim() }) old.epgSources
                else old.epgSources + EpgSource(newSourceId(), "Guide address", epg.trim()),
        )
        viewModelScope.launch {
            busy = true
            status = "Checking ${p.name}…"
            val sourceChanged = p.type != old.type || p.server != old.server || p.username != old.username ||
                p.password != old.password || p.m3uUrl != old.m3uUrl
            val problem = if (!sourceChanged) null else withContext(Dispatchers.IO) {
                if (p.isXtream) Xtream.checkLogin(p) else if (p.m3uUrl.isBlank()) "Enter the playlist link." else null
            }
            if (problem != null) { status = problem; busy = false; return@launch }
            replacePlaylist(p)
            busy = false
            status = "Saved ${p.name}."
            playlistSaved++
            if (sourceChanged) {
                forgetAutoGuide(p.id)
                withContext(Dispatchers.IO) { store.deletePlaylistData(p.id); live.delete(p.id) }
                if (p.enabled) refreshPlaylist(p.id)
            }
        }
    }

    private fun replacePlaylist(p: Playlist) {
        playlists = playlists.map { if (it.id == p.id) p else it }
        savePlaylists()
        otherLive.remove(p.id); otherVod.remove(p.id)
        playlistGroups = playlistGroups - p.id
    }

    /** Turns a whole playlist on or off. Its data and favorites are kept for when it's turned back on. */
    fun setPlaylistEnabled(id: String, on: Boolean) {
        val p = playlists.firstOrNull { it.id == id } ?: return
        val wasActive = activePlaylist()?.id == id
        replacePlaylist(p.copy(enabled = on))
        status = if (on) "${p.name} is on." else "${p.name} is off. It's hidden from the guide, search and Sports until you turn it back on."
        if (on && (wasActive || shownPlaylists.size == 1)) {
            updatePrefs { it.copy(activePlaylist = id) }
            loadActive(refresh = false)
        } else if (!on && wasActive) reloadAfterActiveChange()
        resetVod()
        rebuildSportEventsLater()
    }

    /** Chooses whether a playlist supplies live TV (with its guide) and movies & series. */
    fun setPlaylistContent(id: String, liveOn: Boolean, vodOn: Boolean) {
        val p = playlists.firstOrNull { it.id == id } ?: return
        val liveTurnedOn = liveOn && !p.liveOn
        val wasActive = activePlaylist()?.id == id
        replacePlaylist(p.copy(liveOn = liveOn, vodOn = vodOn))
        status = "${p.name}: " + when {
            liveOn && vodOn -> "live TV and movies & series"
            liveOn -> "live TV only"
            vodOn -> "movies & series only"
            else -> "nothing is loaded until you turn live TV or movies & series back on"
        } + "."
        when {
            // Live TV switched off on the guide's playlist: move the guide to another playlist with live TV.
            wasActive && !liveOn -> reloadAfterActiveChange()
            wasActive -> loadActive(refresh = false, download = liveTurnedOn)
            activePlaylist()?.id == id -> reloadAfterActiveChange()
        }
        if (vodOn != p.vodOn) resetVod()
        rebuildSportEventsLater()
    }

    private fun reloadAfterActiveChange() {
        updatePrefs { it.copy(activePlaylist = activePlaylist()?.id) }
        applyChannels(emptyList()); guide = emptyMap()
        selectedGroup = null; currentKey = null
        if (activePlaylist() != null) loadActive(refresh = false)
    }

    private fun rebuildSportEventsLater() { viewModelScope.launch { rematchSports() }; refreshSuggestions() }

    /**
     * Dec 25, 2026 (#70): a playlist removed and added again got a new id, so its favorites, lists, renames and hidden
     * channels named a playlist that no longer existed (13 on one TV): they counted but never showed, and a list made only
     * of them was sent to the account as empty. The id is kept by its login (as a hash, never the login itself), and the
     * same login added again gets it back.
     */
    private val removedPlaylists by lazy { getApplication<Application>().getSharedPreferences("removed-playlists", 0) }
    private fun loginHash(p: Playlist): String? {
        val host = p.server.trim().lowercase().removeSuffix("/").let { if ("://" in it) it else "http://$it" }
        val login = when {
            p.isPlex -> return null
            p.type == "m3u" -> p.m3uUrl.trim().ifEmpty { return null }
            p.username.isBlank() -> return null
            else -> host + "|" + p.username.trim()
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest((p.type + "|" + login).toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private fun rememberRemoved(p: Playlist) {
        val h = loginHash(p) ?: return
        if (playlists.none { it.id != p.id && loginHash(it) == h }) removedPlaylists.edit().putString(h, p.id).apply()
    }
    /** [p], new here, with the id it had when it was on this TV before. */
    private fun withOldId(p: Playlist): Playlist {
        val old = loginHash(p)?.let { removedPlaylists.getString(it, null) } ?: return p
        return if (playlists.any { it.id == old }) p else { trail("a playlist removed before is back: its choices too"); p.copy(id = old) }
    }

    fun removePlaylist(id: String) {
        val wasActive = activePlaylist()?.id == id
        val gone = playlists.firstOrNull { it.id == id }?.name ?: "Playlist"
        playlists.firstOrNull { it.id == id }?.let(::rememberRemoved)
        playlists = playlists.filterNot { it.id == id }
        savePlaylists()
        otherLive.remove(id); otherVod.remove(id)
        forgetAutoGuide(id)
        // Its channels, guide and movies can be hundreds of thousands of rows, and a download may still be writing them:
        // delete them in the background (1.15.2: doing it here froze the app until Fire OS closed it). Once more a minute
        // later, for anything a download that was still running wrote meanwhile.
        viewModelScope.launch(Dispatchers.IO) {
            repeat(2) { round ->
                if (round == 1) delay(60_000)
                if (round == 0) com.avidviewer.tv.data.Plex.hub?.remove(id)
                // (Asked before each: it may be added again meanwhile, with the same id.)
                fun gone() = playlists.none { it.id == id }
                runCatching { if (gone()) store.deletePlaylistData(id); if (gone()) catalog.delete(id); if (gone()) live.delete(id) }
            }
            withContext(Dispatchers.Main) { vodVersion++ }
        }
        playlistGroups = playlistGroups - id
        if (wasActive || prefs.activePlaylist == id) reloadAfterActiveChange()
        if (vodLoadedFor?.split(',')?.contains(id) == true) resetVod()
        status = "Removed $gone."
        rebuildSportEventsLater()
    }

    fun refreshPlaylist(id: String) {
        val p = playlists.firstOrNull { it.id == id } ?: return
        if (!p.enabled) { status = "Turn ${p.name} on to refresh it."; return }
        if (!p.liveOn && !p.vodOn) { status = "Turn on live TV or movies & series for ${p.name} first."; return }
        if (p.liveOn) {
            if (prefs.activePlaylist != id) updatePrefs { it.copy(activePlaylist = id) }
            loadActive(refresh = true)
        }
        if (p.vodOn && !p.isM3u) {
            // Download the movies & series again, then show them if a VOD screen is open.
            viewModelScope.launch {
                withContext(Dispatchers.IO) { catalog.markStale(id) }
                vodLoadedFor = null
                if (screen == Screen.MOVIES || screen == Screen.SERIES || screen == Screen.DISCOVER) ensureVod(refresh = true)
                else syncAllPlaylists(force = false)
            }
        }
    }

    fun setActive(id: String) {
        updatePrefs { it.copy(activePlaylist = id) }
        loadActive(refresh = false)
    }

    /** Loads channels and guide from storage, downloading when missing, stale or [refresh] is set. */
    fun loadActive(refresh: Boolean, download: Boolean = false) {
        val p = activePlaylist() ?: return
        if (oneLive && p.liveOn) { loadAllLive(refresh, download); return }
        viewModelScope.launch {
            busy = true
            if (!p.liveOn) { applyChannels(emptyList()); guide = emptyMap() }
            val skippedNow = withContext(Dispatchers.IO) { store.loadSkippedGroups(p.id) }
            skippedGroups = skippedGroups + (p.id to skippedNow)
            val cached = if (p.liveOn) withContext(Dispatchers.IO) { liveReady(); live.channels(p.id) } else emptyList()
            if (cached.isNotEmpty()) applyChannelsAsync(cached)
            if (p.liveOn && (refresh || download || cached.isEmpty())) {
                status = "Loading channels from ${p.name}…"
                try {
                    downloadLive(p)
                    val list = withContext(Dispatchers.IO) { live.channels(p.id) }
                    applyChannelsAsync(list)
                    status = "Loaded ${list.size} channels."
                    otherLive.remove(p.id)
                    if (p.isM3u && p.vodOn) {
                        otherVod.remove(p.id)
                        if (vodLoadedFor?.split(',')?.contains(p.id) == true) vodLoadedFor = null
                    }
                } catch (e: Exception) {
                    status = if (cached.isEmpty()) "Couldn't load channels: ${e.message}" else "Couldn't refresh, showing saved channels."
                }
            }
            if (p.liveOn) {
                val (savedGuide, savedAt) = withContext(Dispatchers.IO) { guideWindow(p.id, null) to live.guideSavedAt(p.id) }
                if (savedGuide.isNotEmpty()) { guide = savedGuide; noteGuideHeld() }
                refreshGuideEnd()
                val stale = System.currentTimeMillis() - savedAt > guideMs()
                if (refresh || download || savedGuide.isEmpty()) refreshGuide(p)
                // Out of date but there: downloaded after the quiet start, in turn (Nov 21, 2026).
                else if (stale) { if (quietStartDone.isCompleted) refreshGuide(p) else viewModelScope.launch { afterQuietStart(); inTurn("guide of the playlist in use") { if (guideStale(p.id)) refreshGuide(p) } } }
            }
            ensureFavoriteData()
            busy = false
            refreshSuggestions()
            syncAllPlaylists(force = false)
        }
    }

    // ---------------- local suggestions (postal code) ----------------
    /** Everything that looks local; favorites and dismissed channels are filtered out when shown. */
    private var allSuggestions by mutableStateOf<List<Suggestion>>(emptyList())

    /** What the Favorites category shows: local channels not yet favorited or dismissed. */
    fun suggestions(): List<Suggestion> =
        if (!prefs.showSuggestions) emptyList()
        else allSuggestions.filter { !inAnyList(it.key) && it.key !in prefs.dismissedSuggestions && channel(it.key) != null }.take(12)

    /** For tests: suggestions without a postal code lookup. */
    // Tests: kept even when the guide reloads and looks again (it cleared them, which made a test flaky).
    private var suggestionsFixedForTests = false
    internal fun setSuggestionsForTests(l: List<com.avidviewer.tv.data.Suggestion>) { allSuggestions = l; suggestionsFixedForTests = true }

    fun suggestionPlace(): String = LocalSuggest.parsePlace(prefs.placeName).let { (city, _, abbr) -> if (abbr != null) "$city, $abbr" else city }

    fun refreshSuggestions() {
        val place = prefs.placeName
        if (suggestionsFixedForTests) return
        if (place.isBlank()) { allSuggestions = emptyList(); return }
        viewModelScope.launch {
            // One playlist at a time, so only one channel list is in memory.
            val found = ArrayList<Suggestion>()
            for (p in livePlaylists) {
                val chs = liveFor(p).first
                found.addAll(withContext(Dispatchers.Default) { LocalSuggest.find(listOf(p to chs), place, { raw -> groupName(raw) }) })
            }
            if (!suggestionsFixedForTests) allSuggestions = found.take(40)
            favDataTick++
        }
    }

    fun dismissSuggestion(key: String) = updatePrefs { it.copy(dismissedSuggestions = it.dismissedSuggestions + key) }

    fun setShowSuggestions(on: Boolean) {
        updatePrefs { it.copy(showSuggestions = on) }
        if (on) refreshSuggestions()
        sendSuggest(on) // Dec 18, 2026: the account's other TVs follow
    }

    fun restoreSuggestions() {
        updatePrefs { it.copy(dismissedSuggestions = emptySet()) }
        refreshSuggestions()
    }

    fun dismissedSuggestionCount() = prefs.dismissedSuggestions.size

    /** Dec 25, 2026 (#69): asked again when its turn comes: one waiting before it may have downloaded it (twice in a row, 1,150 s and 787 s, on a Chromecast). */
    private suspend fun guideStale(pid: String): Boolean =
        System.currentTimeMillis() - withContext(Dispatchers.IO) { live.guideSavedAt(pid) } > guideMs()

    private suspend fun refreshGuide(p: Playlist) {
        status = "Loading TV guide…"
        try {
            val n = downloadGuide(p, guideIdsFor(p)) ?: return
            if (oneLive) {
                val g = withContext(Dispatchers.IO) { guideWindow(p.id, shownGuideIds(p.id)) }
                guides = guides + (p.id to g)
                if (p.id == activePlaylist()?.id) guide = g
            } else {
                if (p.id == activePlaylist()?.id) guideAfterSwitch?.cancel() // it would put the guide from before the download back
                guide = withContext(Dispatchers.IO) { guideWindow(p.id, null) }; noteGuideHeld()
            }
            refreshGuideEnd()
            rematchSports()
            status = "Guide loaded for $n channels."
        } catch (e: Exception) {
            status = "Couldn't load the TV guide: ${e.message}"
        }
    }

    // ---------------- stable channel keys (saved choices follow a changed list) ----------------
    /**
     * The guide times held in memory for every channel: from 3 hours ago to 36 hours ahead. Downloads keep
     * up to [GUIDE_DAYS] days in the database; later times are read for the category on screen (GUIDE-01).
     */
    // Nov 29, 2026: One Live TV holds every playlist's guide, so it keeps a shorter time in memory (a Fire TV Cube ran out
    // of memory with 36 hours of five playlists); later times are read for the channels on screen (guideViewing).
    // Dec 23, 2026 (#79): the same on a TV that allows the app only 256 MB ([shortGuide]).
    private fun guideFrom() = System.currentTimeMillis() - (if (acrossShown || shortGuide) 1 else 3) * 3600 * 1000L
    private fun guideTo() = System.currentTimeMillis() + (if (acrossShown || shortGuide) 6 else 36) * 3600 * 1000L
    /** Downloads keep from here; [guideFrom] is what's held in memory. */
    private fun guideKeepFrom() = System.currentTimeMillis() - (if (acrossShown) 1 else 3) * 3600 * 1000L
    private fun noteGuideHeld() { guideHeld = guideFrom() to guideTo() }
    /** Whether [from]–[to] is in memory for every channel. */
    private fun guideHolds(from: Long, to: Long): Boolean {
        val margin = 30 * 60 * 1000L
        if (!shortGuide || acrossShown) return to <= guideTo() - margin
        return from >= guideHeld.first && to <= guideHeld.second - margin
    }

    /** [shortGuide]: reads the guide in memory again once less than 4 hours of it are left. No download. */
    internal suspend fun moveGuideOn(now: Long = System.currentTimeMillis()) {
        if (!shortGuide || oneLive || guide.isEmpty() || guideHeld.second - now > 4 * 3600 * 1000L) return
        val p = activePlaylist() ?: return
        val g = withContext(Dispatchers.IO) { guideWindow(p.id, null) }
        if (p.id != activePlaylist()?.id || oneLive || g.isEmpty()) return
        guide = g; noteGuideHeld()
    }
    private fun guideKeepTo() = System.currentTimeMillis() + GUIDE_DAYS * 24 * 3600 * 1000L

    /** Where the saved guide of the active playlist ends (0 = no guide), at most [GUIDE_DAYS] days ahead. */
    var guideLastEnd by mutableStateOf(0L); private set
    private suspend fun refreshGuideEnd() {
        val p = activePlaylist() ?: run { guideLastEnd = 0L; return }
        val end = withContext(Dispatchers.IO) { runCatching { live.guideEnd(p.id) }.getOrDefault(0L) }
        guideLastEnd = minOf(end, guideKeepTo())
        guideLaterSpan = 0L to 0L // a new download: read the later times again
    }

    /** Programmes for times past what is held in memory, by "playlist|guide id", and the span they cover. */
    private var guideLater by mutableStateOf<Map<String, List<Program>>>(emptyMap())
    private var guideLaterSpan = 0L to 0L
    private var guideLaterIds: Set<String> = emptySet()
    private var guideLaterJob: Job? = null

    /**
     * The guide on screen shows [from]–[to] for [shown] channels: if that runs past the times held in memory,
     * read those channels' programmes for a few hours around it (in the background) so the guide can scroll days ahead.
     */
    fun guideViewing(shown: List<Channel>, from: Long, to: Long) {
        if (guideHolds(from, to)) return
        val ids = shown.mapNotNull { c -> epgIdOf(c)?.let { c.key.substringBefore(':') + "|" + it } }.toHashSet()
        val (a, b) = guideLaterSpan
        if (from >= a && to <= b && guideLaterIds.containsAll(ids)) return
        val spanFrom = from - 3 * 3600 * 1000L
        val spanTo = to + 6 * 3600 * 1000L
        guideLaterJob?.cancel()
        guideLaterJob = viewModelScope.launch {
            val out = HashMap<String, List<Program>>()
            withContext(Dispatchers.IO) {
                liveReady()
                ids.groupBy({ it.substringBefore('|') }, { it.substringAfter('|') }).forEach { (pid, eids) ->
                    live.guide(pid, eids, spanFrom, spanTo).forEach { (e, list) -> out["$pid|$e"] = list }
                }
            }
            guideLater = out; guideLaterSpan = spanFrom to spanTo; guideLaterIds = ids
        }
    }

    /** A channel's programmes overlapping [from]–[to]: from memory, or (days ahead) from what [guideViewing] read. */
    fun programsAt(c: Channel?, from: Long, to: Long): List<Program> {
        if (c == null) return emptyList()
        if (guideHolds(from, to)) return programs(c)
        val id = epgIdOf(c) ?: return emptyList()
        return guideLater[c.key.substringBefore(':') + "|" + id] ?: programs(c)
    }

    /** A playlist's saved programmes for [ids] (null = every channel) in the guide's time window. */
    private fun guideWindow(pid: String, ids: Collection<String>?) = live.guide(pid, ids, guideFrom(), guideTo())

    /** Moves channel and guide files of older versions into the database (once; cheap afterwards). Call off the main thread. */
    private fun liveReady() { if (live.hasOldFiles(store)) live.importFiles(store) }

    /**
     * Downloads a playlist's live channels straight into the database (an M3U file's movies & series are
     * saved from the same read when VOD is on), then moves favorites, lists, renames etc. onto changed
     * keys. The old list stays if the download fails. Returns how many channels came in.
     */
    private suspend fun downloadLive(p: Playlist): Int {
        // Dec 2, 2026: the start is recorded too, so an update that never finishes (the app closed or ran out of
        // memory part way) shows as "didn't finish" here and on the website, not as nothing at all.
        noteLoadStart(p); busyLoading.add(p.id)
        // A cancelled download (the app moving on, a newer download) isn't a failed load: nothing more is recorded.
        val r = try { Result.success(downloadLiveNow(p)) } catch (e: kotlinx.coroutines.CancellationException) { busyLoading.remove(p.id); loadTick++; throw e } catch (e: Exception) { Result.failure(e) }
        busyLoading.remove(p.id)
        noteLoad(p, r)
        return r.getOrThrow()
    }

    private suspend fun downloadLiveNow(p: Playlist): Int {
        withContext(Dispatchers.IO) { liveReady() }
        val wanted = with(com.avidviewer.tv.data.ChannelKeys) { prefs.referencedKeys(resume, history) }.filter { it.startsWith(p.id + ":") }
        val old = withContext(Dispatchers.IO) {
            live.channelRefs(p.id, wanted) + store.loadKeyRefs(p.id).filter { !it.isVod }
        }
        val fmt = prefs.streamFormat
        val skip = groupsToSkip(p, wanted)
        val skipped = HashSet<String>()
        val count = if (p.isM3u && p.vodOn) {
            // One read of the file fills both (the channels' save sits inside the titles' save).
            ingestVod(p.id) { addVod -> live.replacingChannels(p.id) { addCh -> M3u.read(p, addCh, addVod) }.added }.result
        } else withContext(Dispatchers.IO) {
            // An empty answer (an expired account, a server error page) keeps the saved list.
            live.replacingChannels(p.id, keep = { _: Int, n -> n > 0 }) { add ->
                if (p.isXtream) Xtream.liveChannels(p, fmt, skip, skipped, add) else M3u.read(p, add, null)
            }.added
        }
        if (count > 0) {
            withContext(Dispatchers.IO) { store.saveSkippedGroups(p.id, skipped) }
            skippedGroups = skippedGroups + (p.id to skipped.toSet())
        }
        val m = withContext(Dispatchers.IO) {
            val map = live.remapChannels(p.id, old)
            store.saveKeyRefs(p.id, store.loadKeyRefs(p.id).filter { it.isVod })
            map
        }
        applyKeyRemap(m)
        return count
    }

    // ---------------- categories nobody sees aren't downloaded (Nov 21, 2026) ----------------

    /**
     * Categories of [p] that no profile sees (hidden everywhere, not allowed in any Kids profile) and that hold no
     * favorite, list channel, last channel or channel in history. Only for Xtream playlists, and only when they hold
     * at least 40% of the channels (or were already left out last time); otherwise one full download is cheaper.
     */
    private suspend fun groupsToSkip(p: Playlist, wanted: Collection<String>): Set<String> = withContext(Dispatchers.IO) {
        if (!p.isXtream) return@withContext emptySet()
        val pid = p.id
        val views = profiles.list.map { prof -> prof to (if (prof.id == profile.id) prefs else runCatching { store.loadPrefs(prof.id) }.getOrDefault(prefs)) }
        val kept = HashSet<String>(wanted)
        views.forEach { (_, pr) -> (pr.favorites + pr.lists.flatMap { it.keys } + listOfNotNull(pr.lastChannel)).forEach { if (it.startsWith("$pid:")) kept.add(it) } }
        fun seen(raw: String) = views.any { (prof, pr) ->
            raw !in pr.hiddenGroups && hiddenId(pid, raw) !in pr.hiddenGroups &&
                (!prof.kids || (hiddenId(pid, raw) in prof.allowedGroups && !com.avidviewer.tv.data.Kids.isAdult(raw)))
        }
        val counts = HashMap<String, Int>(); val keptIn = HashSet<String>()
        live.forEachChannel(pid) { key, _, raw, _ -> counts[raw] = (counts[raw] ?: 0) + 1; if (key in kept) keptIn.add(raw) }
        val before = store.loadSkippedGroups(pid)
        val skip = (counts.keys + before).filter { it !in keptIn && !seen(it) }.toSet()
        val total = counts.values.sum()
        val left = skip.sumOf { counts[it] ?: 0 }
        if (skip.isEmpty() || (total == 0 && before.isEmpty())) emptySet()
        else if (before.isNotEmpty() || left * 10 >= total * 4) skip else emptySet()
    }

    /** Showing a category that wasn't downloaded: download the playlist again so its channels come in. */
    private fun afterShowing(pid: String, raws: Collection<String>) {
        if (raws.none { it in skippedGroups[pid].orEmpty() }) return
        val p = playlists.firstOrNull { it.id == pid } ?: return
        status = "Loading the category's channels…"
        if (oneLive && isLiveNow(p.id)) viewModelScope.launch { runCatching { downloadLive(p) }; applyAcross(livePlaylists); playlistGroups = playlistGroups - p.id }
        else if (p.id == activePlaylist()?.id) loadActive(refresh = true)
        else viewModelScope.launch { runCatching { downloadLive(p) }; otherLive.remove(p.id); playlistGroups = playlistGroups - p.id }
    }

    // ---------------- each playlist's last channel load, for the website (Nov 21, 2026) ----------------

    /** Records how [p]'s download went (no channel names, no addresses) and tells the website a little later. */
    private suspend fun noteLoad(p: Playlist, r: Result<Int>) {
        val n = r.getOrNull() ?: 0
        refreshExpiry(p)
        val problem = if (n > 0) null else withContext(Dispatchers.IO) {
            val m = if (p.isXtream) Xtream.checkLogin(p) else r.exceptionOrNull()?.let { "Couldn't reach the server" }
            when {
                m == null -> if (r.isSuccess) "empty" else "other"
                m.contains("not accepted", true) || m.contains("didn't recognise", true) -> "login"
                m.contains("expired", true) -> "expired"
                m.contains("Couldn't reach", true) -> "unreachable"
                else -> "other"
            }
        }
        withContext(Dispatchers.IO) {
            synchronized(loadStatus) {
                val loads = loadStatus.optJSONObject("loads") ?: JSONObject().also { loadStatus.put("loads", it) }
                val started = loads.optJSONObject(p.id)?.optLong("startedAt") ?: 0L
                loads.put(p.id, JSONObject().put("ok", problem == null).put("channels", n).put("problem", problem ?: JSONObject.NULL).put("at", System.currentTimeMillis())
                    .put("startedAt", started))
                store.saveLoadStatus(loadStatus)
            }
        }
        loadTick++
        reportLoadsLater()
    }

    /** Counts changes to [loadStatus], so the Playlists screen shows the newest update times. */
    var loadTick by mutableStateOf(0); private set

    private suspend fun noteLoadStart(p: Playlist) {
        withContext(Dispatchers.IO) {
            synchronized(loadStatus) {
                val loads = loadStatus.optJSONObject("loads") ?: JSONObject().also { loadStatus.put("loads", it) }
                val o = loads.optJSONObject(p.id) ?: JSONObject().also { loads.put(p.id, it) }
                o.put("startedAt", System.currentTimeMillis())
                store.saveLoadStatus(loadStatus)
            }
        }
        loadTick++
        reportLoadsLater()
    }

    /** A playlist's last update, for Settings › Playlists: when, how many channels, whether it failed or didn't finish. */
    data class LoadInfo(val at: Long?, val ok: Boolean, val channels: Int, val startedAt: Long?, val running: Boolean)
    fun loadInfo(pid: String): LoadInfo? {
        loadTick
        val o = synchronized(loadStatus) { loadStatus.optJSONObject("loads")?.optJSONObject(pid) } ?: return null
        val at = o.optLong("at").takeIf { it > 0 }
        val started = o.optLong("startedAt").takeIf { it > 0 }
        return LoadInfo(at, o.optBoolean("ok"), o.optInt("channels"), started, running = started != null && (at == null || started > at) && System.currentTimeMillis() - started < 15 * 60_000L && busyLoading.contains(pid))
    }
    /** Playlists downloading now (so an unfinished update in progress reads "Updating…"). */
    private val busyLoading = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun reportLoadsLater() {
        val token = account.token ?: return
        loadReportJob?.cancel()
        loadReportJob = viewModelScope.launch {
            delay(20_000)
            val arr = JSONArray()
            synchronized(loadStatus) {
                val loads = loadStatus.optJSONObject("loads") ?: JSONObject()
                playlists.forEach { p ->
                    loads.optJSONObject(p.id)?.let { o ->
                        arr.put(JSONObject().put("localId", p.id).put("name", p.name).put("ok", o.optBoolean("ok")).put("channels", o.optInt("channels"))
                            .put("problem", o.opt("problem") ?: JSONObject.NULL).put("at", o.optLong("at").takeIf { it > 0 } ?: JSONObject.NULL)
                            .put("startedAt", o.optLong("startedAt").takeIf { it > 0 } ?: JSONObject.NULL)
                            .put("expiresAt", expiries[p.id] ?: JSONObject.NULL))
                    }
                }
            }
            withContext(Dispatchers.IO) { runCatching { com.avidviewer.tv.data.AccountApi.loadStatus(token, arr, accountApi) } }
        }
    }

    // ---------------- subscription end dates (Nov 21, 2026) ----------------
    private fun loadExpiries() {
        val o = synchronized(loadStatus) { loadStatus.optJSONObject("expiry") } ?: return
        expiries = o.keys().asSequence().associateWith { o.optLong(it) }.filterValues { it > 0 }
    }

    /** Asks [p]'s provider when its subscription ends (one small request) and remembers it. */
    private suspend fun refreshExpiry(p: Playlist): Result<Long?> {
        val login = Xtream.loginOf(p) ?: return Result.success(null)
        val r = withContext(Dispatchers.IO) { runCatching { Xtream.expiry(login) } }
        r.onSuccess { setExpiry(p.id, it) }
        return r
    }

    private suspend fun setExpiry(pid: String, at: Long?) {
        val before = expiries[pid]
        if (before == at) return
        expiries = if (at == null) expiries - pid else expiries + (pid to at)
        withContext(Dispatchers.IO) {
            synchronized(loadStatus) {
                val o = loadStatus.optJSONObject("expiry") ?: JSONObject().also { loadStatus.put("expiry", it) }
                if (at == null) o.remove(pid) else o.put(pid, at)
                // Renewed (a later end date): its reminders start over.
                if (at == null || (before != null && at > before)) loadStatus.optJSONObject("expiryShown")?.remove(pid)
                store.saveLoadStatus(loadStatus)
            }
        }
        checkExpiryReminders()
    }

    private fun expiryStage(at: Long, now: Long): Int? {
        if (at <= now) return null
        val days = Math.ceil((at - now) / 86_400_000.0).toInt()
        return when { days <= 2 -> 2; days <= 14 -> 14; days <= 30 -> 30; else -> null }
    }

    /** Shows the next reminder that's due and not yet dismissed (checked every 15 s and when a date changes). */
    fun checkExpiryReminders(now: Long = System.currentTimeMillis()) {
        if (expiryReminder != null) return
        val shown = synchronized(loadStatus) { loadStatus.optJSONObject("expiryShown") }
        for (p in playlists) {
            if (!p.enabled) continue
            val stage = expiryStage(expiries[p.id] ?: continue, now) ?: continue
            val last = shown?.optInt(p.id, 0) ?: 0
            if (last == 0 || stage < last) { expiryReminder = p.id to stage; return }
        }
    }

    fun dismissExpiryReminder() {
        val (pid, stage) = expiryReminder ?: return
        expiryReminder = null
        synchronized(loadStatus) {
            val o = loadStatus.optJSONObject("expiryShown") ?: JSONObject().also { loadStatus.put("expiryShown", it) }
            o.put(pid, stage)
        }
        viewModelScope.launch(Dispatchers.IO) { synchronized(loadStatus) { store.saveLoadStatus(loadStatus) } }
    }

    /**
     * True (and "Service has expired" on screen) when [pid]'s subscription has ended. The provider is asked again
     * at once: if it was renewed, the notice closes and [retry] plays what was chosen.
     */
    private fun expiredBlocks(pid: String, retry: () -> Unit): Boolean {
        val at = expiries[pid] ?: return false
        if (at > System.currentTimeMillis()) return false
        expiredNotice = pid
        val p = playlists.firstOrNull { it.id == pid } ?: return true
        viewModelScope.launch {
            val r = refreshExpiry(p)
            val e = r.getOrNull()
            if (r.isSuccess && (e == null || e > System.currentTimeMillis())) {
                if (expiredNotice == pid) expiredNotice = null
                retry()
            }
        }
        return true
    }

    // ---------------- provider addresses (Dec 5, 2026, owner) ----------------
    private val addressPrefs get() = getApplication<Application>().getSharedPreferences("server-addresses", android.content.Context.MODE_PRIVATE)
    init { runCatching { ServerAddresses.load(addressPrefs.getString("move", null)) } }
    /** The provider address in use and the others moved to it, from the check-in; kept for the next start. */
    private fun takeServerMove(m: com.avidviewer.tv.data.AccountApi.Me) {
        ServerAddresses.set(m.serverMove?.first, m.serverMove?.second.orEmpty())
        runCatching { addressPrefs.edit().putString("move", ServerAddresses.save()).apply() }
    }

    // ---------------- reseller lines (Nov 21, 2026) ----------------
    /** [p]'s server and login, when it's on one of the reseller addresses: (server, username, password). */
    private fun resellerLogin(p: Playlist, hosts: List<String>): Triple<String, String, String>? {
        if (hosts.isEmpty() || p.isPlex) return null
        val (server, u, pw) = if (p.isXtream) Triple(p.xtreamBase(), p.username, p.password) else {
            val uri = runCatching { android.net.Uri.parse(p.m3uUrl.trim()) }.getOrNull() ?: return null
            Triple(p.m3uUrl.trim(), uri.getQueryParameter("username").orEmpty(), uri.getQueryParameter("password").orEmpty())
        }
        val host = runCatching { java.net.URI(if (server.contains("://")) server else "http://$server").host?.lowercase() }.getOrNull() ?: return null
        if (host !in hosts || u.isBlank() || pw.isBlank()) return null
        return Triple(server, u, pw)
    }

    /**
     * After a check-in: confirms this device's reseller playlists with the website every 12 hours (or when asked on
     * the website), then carries out renewals the owner asked for. Logins go to the website for that one call only.
     */
    private suspend fun resellerAfterCheckIn(token: String, m: com.avidviewer.tv.data.AccountApi.Me) {
        if (m.resellerHosts.isEmpty()) return
        val now = System.currentTimeMillis()
        val checked = synchronized(loadStatus) { loadStatus.optJSONObject("reseller") ?: JSONObject().also { loadStatus.put("reseller", it) } }
        val due = JSONArray()
        playlists.forEach { p ->
            val l = resellerLogin(p, m.resellerHosts) ?: return@forEach
            if (m.checkSubscription || now - checked.optLong(p.id) > 12 * 3600 * 1000L) {
                due.put(JSONObject().put("localId", p.id).put("name", p.name).put("server", l.first).put("username", l.second).put("password", l.third))
            }
        }
        if (due.length() > 0) {
            val res = withContext(Dispatchers.IO) { runCatching { com.avidviewer.tv.data.AccountApi.resellerCheck(token, due, accountApi) }.getOrDefault(emptyMap()) }
            withContext(Dispatchers.IO) { synchronized(loadStatus) { res.keys.forEach { checked.put(it, now) }; store.saveLoadStatus(loadStatus) } }
        }
        for ((id, localId) in m.renewals) {
            val p = playlists.firstOrNull { it.id == localId } ?: continue
            val l = resellerLogin(p, m.resellerHosts) ?: continue
            val ok = withContext(Dispatchers.IO) { runCatching { com.avidviewer.tv.data.AccountApi.resellerRenew(token, id, localId, l.second, l.third, accountApi) }.getOrDefault(false) }
            com.avidviewer.tv.data.CrashLog.note(getApplication(), if (ok) "Reseller line renewed from the website" else "Reseller line renewal not done")
        }
    }

    /** Account › Troubleshooting › Reload channels now: every switched-on live playlist downloads its channels again. */
    private fun reloadAllLive() {
        if (activePlaylist()?.liveOn == true) loadActive(refresh = true)
        viewModelScope.launch {
            for (p in shownPlaylists) {
                if (!p.liveOn || isLiveNow(p.id)) continue
                runCatching { downloadLive(p) }
                otherLive.remove(p.id); playlistGroups = playlistGroups - p.id
            }
        }
    }

    /** The same for a playlist's movies & series (resume points, My List, hidden titles, history). */
    /**
     * Saves a playlist's movies & series as [fill] hands them over (straight from the download,
     * nothing collected in memory), then moves saved choices to any changed keys. The old titles stay
     * if [fill] throws, or when [keep] says no; returns what [fill] returned and how many were added.
     */
    private suspend fun <T> ingestVod(
        playlistId: String,
        keep: (T, Int) -> Boolean = { _, _ -> true },
        fill: ((VodItem) -> Unit) -> T,
    ): com.avidviewer.tv.data.Ingest<T> {
        val wanted = with(com.avidviewer.tv.data.ChannelKeys) { prefs.referencedKeys(resume, history) }.filter { it.startsWith("$playlistId:") }
        val (done, m, leftover) = withContext(Dispatchers.IO) {
            val refs = store.loadKeyRefs(playlistId)
            // Only titles the user's choices point at need following to their new keys.
            val old = (if (wanted.isEmpty()) emptyList() else catalog.refs(playlistId, wanted)) + refs.filter { it.isVod }
            val done = catalog.replacing(playlistId, { vodHiddenNow(it) }, keep, fill)
            if (!done.committed) return@withContext Triple(done, emptyMap(), null)
            val map = catalog.remap(playlistId, old)
            store.deleteVodFile(playlistId)
            Triple(done, map, refs.filter { !it.isVod })
        }
        if (!done.committed) return done
        withContext(Dispatchers.IO) { store.saveKeyRefs(playlistId, leftover!!) }
        applyKeyRemap(m)
        vodVersion++
        regroupLater()
        return done
    }

    private var regroupJob: Job? = null
    /** The playlists the catalog's "each title once" marks were last worked out for. */
    private var groupedFor: List<String>? = null

    /**
     * Works out again, in the background, which copy stands for each title in Movies and Series
     * (after a download, hidden titles changing, languages filled in, or the playlists changing),
     * then refreshes the lists. Several calls close together do the work once.
     */
    fun regroupLater(delayMs: Long = 400) {
        regroupJob?.cancel()
        regroupJob = viewModelScope.launch {
            delay(delayMs)
            val pids = vodPlaylists.map { it.id }
            val ok = withContext(Dispatchers.IO) { runCatching { catalog.regroup(pids) }.isSuccess }
            if (ok) { groupedFor = pids; vodVersion++ }
        }
    }

    /** The lists are about to be read: if the playlists changed since the last regroup, do it again. */
    private fun ensureGrouped() {
        val pids = vodPlaylists.map { it.id }
        if (groupedFor != null && groupedFor != pids && regroupJob?.isActive != true) regroupLater(0)
    }

    /** Movies and series of a playlist that keeps them apart from its channels (Xtream, Plex). */
    private suspend fun ingestOwnVod(p: Playlist, onSeries: () -> Unit = {}) = if (p.isPlex) ingestPlexVod(p) else ingestXtreamVod(p, onSeries)

    /** Downloads an Xtream playlist's movies and series into the catalog (one save); null error when both loaded. */
    private suspend fun ingestXtreamVod(p: Playlist, onSeries: () -> Unit = {}): Triple<Int, Int, String?> {
        var movies = 0; var series = 0
        val hadTitles = withContext(Dispatchers.IO) { catalog.has(p.id) }
        // A part that failed would drop its titles: keep the saved ones instead, unless there are none.
        val done = ingestVod(p.id, keep = { errs: List<String>, added -> added > 0 && (errs.isEmpty() || !hadTitles) }) { add ->
            val errs = ArrayList<String>()
            runCatching { movies = XtreamVod.movies(p, add) }.onFailure { errs.add("Movies couldn't load: ${it.message}") }
            onSeries()
            runCatching { series = XtreamVod.series(p, add) }.onFailure { errs.add("Series couldn't load: ${it.message}") }
            errs.toList()
        }
        val err = done.result.joinToString("\n").ifBlank { null }
            ?: if (!done.committed) "Nothing came back from ${p.name}." else null
        return Triple(movies, series, err?.let { if (!done.committed && hadTitles) "$it Showing saved titles." else it })
    }

    /** Moves every saved choice from old keys to new ones. */
    internal fun applyKeyRemap(m: Map<String, String>) {
        if (m.isEmpty()) return
        with(com.avidviewer.tv.data.ChannelKeys) { updatePrefs { it.remapped(m) } }
        if (resume.keys.any { it in m }) { resume = resume.mapKeys { (k, _) -> m[k] ?: k }; store.saveResume(resume) }
        if (history.any { it.key in m }) { history = history.map { h -> m[h.key]?.let { h.copy(key = it) } ?: h }; store.saveHistory(history) }
        currentKey?.let { k -> m[k]?.let { currentKey = it } }
        recordings.recorder.rename(m)
        favDataTick++
    }

    // ---------------- guide sources, matching and refresh ----------------
    fun guideMs() = prefs.guideRefreshHours * 3600 * 1000L

    /** [channelKey]'s listings come from a guide channel found by name. */
    fun guideMatchedByName(channelKey: String): Boolean = !prefs.epgMap.containsKey(channelKey) && channelKey in autoGuide

    /** For Settings: channels of a playlist that can have a guide, with listings of their own, and matched by name; null = not matched yet. */
    fun guideMatchCounts(pid: String): com.avidviewer.tv.data.GuideMatch.Counts? =
        validatorPrefs.getString("auto|$pid", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 }
            ?.let { (all, own, matched) -> com.avidviewer.tv.data.GuideMatch.Counts(all, own, matched) }

    // ---- the name matches, sent for checking (Dec 27, 2026, owner: a one-time review; beta builds only, by hand) ----
    var matchesSending by mutableStateOf(false); private set
    var matchesSendStatus by mutableStateOf<String?>(null); private set

    /**
     * The channels matched by name, a line each: playlist number, channel, its category, the guide channel's id and name,
     * and the guide id the provider gave it (which had no listings). Split so each part fits a report. No addresses.
     */
    internal suspend fun nameMatchParts(limit: Int = 15_500): List<String> {
        val all = autoGuide.filterKeys { !prefs.epgMap.containsKey(it) }
        val out = ArrayList<StringBuilder>()
        livePlaylists.forEachIndexed { i, p ->
            val names = guideChannels(p.id).associate { it.id to it.name }
            val chs = withContext(Dispatchers.IO) { live.channelsByKeys(all.keys.filter { it.startsWith(p.id + ":") }) }
            fun f(s: String?, n: Int) = s.orEmpty().replace(Regex("[\\t\\r\\n]"), " ").take(n)
            for (c in chs) {
                val id = all[c.key] ?: continue
                val line = listOf("${i + 1}", f(c.name, 80), f(c.group, 40), f(id, 60), f(names[id], 60), f(c.epgId, 60)).joinToString("\t")
                if (out.isEmpty() || out.last().length + line.length + 1 > limit) out.add(StringBuilder())
                out.last().append(line).append('\n')
            }
        }
        return out.map { it.toString() }
    }

    fun sendNameMatches() {
        if (matchesSending || !betaInstalled) return
        matchesSending = true; matchesSendStatus = "Sending…"
        viewModelScope.launch {
            val parts = runCatching { nameMatchParts() }.getOrDefault(emptyList())
            var sent = 0
            for ((i, part) in parts.withIndex()) {
                val ok = withContext(Dispatchers.IO) {
                    com.avidviewer.tv.data.CrashReport.sendMatches(installed.second, "Channels matched by name, part ${i + 1} of ${parts.size}", part, reportsSite, account.token)
                }
                if (!ok) break
                sent++
            }
            matchesSending = false
            matchesSendStatus = when {
                parts.isEmpty() -> "No channels are matched by name on this TV. Download the guide first."
                sent < parts.size -> "Sent $sent of ${parts.size} parts. Check the connection and try again."
                else -> "Sent. Thanks."
            }
        }
    }

    /**
     * The guide channel a channel uses: the one matched by hand, else the provider's (or, when that has no listings,
     * the one found by name), else (an event slot without a guide id) listings read from its name, see [EventNames]
     * (null = no guide).
     */
    fun epgIdOf(c: Channel): String? {
        savedCopy(c)?.let { return epgIdOf(it) } // Dec 20, 2026: the copy saved in My List brings its guide
        val m = prefs.epgMap[c.key]
        if (m != null) return m.ifBlank { null }
        autoGuide[c.key]?.let { return it }
        if (!c.epgId.isNullOrEmpty()) return c.epgId
        return if (EventNames.parse(c.name, c.group) != null) EventNames.ID_PREFIX + c.key else null
    }

    /** Result of the last download of each guide source: "playlistId|sourceId" → message. */
    var guideSourceStatus by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var guideBusy by mutableStateOf<String?>(null); private set

    /** The guide sources a playlist downloads, in order: (status key, label, url, offset hours). */
    private suspend fun guideSourcesOf(p: Playlist): List<GuideSourceRef> {
        val out = ArrayList<GuideSourceRef>()
        if (p.providerGuide) {
            val url = p.providerGuideUrl().ifBlank { if (!p.isM3u) "" else withContext(Dispatchers.IO) { runCatching { M3u.headerGuideUrl(p) }.getOrNull() } ?: "" }
            if (url.isNotBlank()) out.add(GuideSourceRef("provider", "Provider's guide", url, 0))
        }
        p.epgSources.filter { it.enabled && it.url.isNotBlank() }.forEach { out.add(GuideSourceRef(it.id, it.name.ifBlank { "Guide source" }, it.url.trim(), it.offsetHours)) }
        return out
    }

    data class GuideSourceRef(val id: String, val name: String, val url: String, val offsetHours: Int)

    /**
     * Downloads and saves a playlist's guide for [chs] from all its sources; null when it has none.
     * Sources are read in order and the first one with programmes for a channel wins. Every source's
     * channel list is saved too, for matching channels by hand.
     */
    private suspend fun downloadGuide(p: Playlist, wanted: Set<String>): Int? =
        guideLocks.getOrPut(p.id) { kotlinx.coroutines.sync.Mutex() }.withLock {
            // One download per playlist at a time, each with the sources as they are when it starts,
            // so a quick second change can't be overwritten by an older download finishing last.
            downloadGuideNow(playlists.firstOrNull { it.id == p.id } ?: p, wanted)
        }
    private suspend fun downloadGuideNow(p: Playlist, wanted: Set<String>): Int? {
        val sources = guideSourcesOf(p)
        if (sources.isEmpty()) return null
        val from = guideKeepFrom()
        val to = guideKeepTo()
        val directory = ArrayList<GuideChannel>()
        // This playlist's lines only: downloads of other playlists run at the same time, and copying the whole map
        // here would let one finishing later put back what another had replaced (a source's status vanished).
        val statuses = HashMap<String, String>()
        val covered = HashSet<String>()
        // DATA-05: when every source says it hasn't changed since the last download (and the same channels are
        // wanted), the saved guide is kept and nothing is downloaded again.
        val idsSig = wanted.sorted().hashCode().toString()
        // The channels' names count too: a renamed channel may match another guide channel by name.
        val matcher = withContext(Dispatchers.IO) {
            com.avidviewer.tv.data.GuideMatch.Matcher().also { m ->
                forEachGuideChannel(p.id) { key, name, raw, epg ->
                    val byHand = prefs.epgMap[key]
                    if (byHand != "") m.add(key, byHand ?: epg, name, raw) // "" = No guide, chosen by hand
                }
            }
        }
        val wantedSig = idsSig + "." + matcher.signature
        val known = sources.map { guideValidators(p.id, it.url) }
        if (known.all { it != null && it.first.any && it.second == wantedSig } && live.guideSavedAt(p.id) > 0) {
            val same = withContext(Dispatchers.IO) { sources.zip(known).all { (src, k) -> runCatching { Net.unchanged(src.url, k!!.first) }.getOrDefault(false) } }
            if (same) {
                withContext(Dispatchers.IO) { live.guideChecked(p.id) }
                sources.forEach { statuses[p.id + "|" + it.id] = "Checked ${fmtTime(System.currentTimeMillis())} · unchanged" }
                putGuideStatus(p.id, statuses)
                return known.first()!!.third
            }
        }
        val got = HashMap<String, Net.Validators>()
        var byName: Map<String, String> = emptyMap()
        var counts = com.avidviewer.tv.data.GuideMatch.Counts(0, 0, 0)
        // Programmes go straight into the database as each source is read; nothing is collected here.
        val done = withContext(Dispatchers.IO) {
            live.replacingGuide(p.id, keep = { ok: Boolean, _ -> ok }) { add ->
                var anyOk = false
                for (src in sources) {
                    val dir = ArrayList<Pair<String, String>>()
                    val seen = HashSet<String>()
                    runCatching {
                        Xmltv.read(src.url, wanted, from, to, src.offsetHours * 3600 * 1000L, dir, onResponse = { r -> got[src.url] = Net.Validators.of(r) }, also = matcher::offer) { id, pr ->
                            if (id !in covered) { add(id, pr); seen.add(id) }
                        }
                    }.onSuccess {
                        anyOk = true
                        dir.forEach { (id, name) -> directory.add(GuideChannel(id, name, src.name)) }
                        statuses[p.id + "|" + src.id] = "Updated ${fmtTime(System.currentTimeMillis())} · ${dir.size} guide channels · programmes for ${seen.size} of your channels"
                    }.onFailure { e ->
                        statuses[p.id + "|" + src.id] = "Couldn't download: ${e.message ?: e.javaClass.simpleName}"
                    }
                    covered.addAll(seen)
                }
                matcher.resolve(covered).let { (found, n) -> byName = found; counts = n }
                // Guide channels read in case a channel needed them, and none did.
                val needed = wanted + byName.values
                val spare = covered.filter { it !in needed }
                live.dropGuide(p.id, spare); covered.removeAll(spare.toSet())
                anyOk
            }
        }
        putGuideStatus(p.id, statuses)
        if (!done.committed) throw java.io.IOException("no guide source could be downloaded")
        // Remember what each source said, for asking "changed?" next time (only when every source was read).
        sources.forEach { src -> saveGuideValidators(p.id, src.url, got[src.url]?.takeIf { got.size == sources.size }, wantedSig, covered.size) }
        validatorPrefs.edit().putString("kept|${p.id}", idsSig).putString("auto|${p.id}", "${counts.channels},${counts.own},${counts.matched}").apply()
        autoGuide = autoGuide.filterKeys { !it.startsWith(p.id + ":") } + byName
        withContext(Dispatchers.IO) { runCatching { store.saveAutoGuide(p.id, byName) } }
        // No names: only how many, so the beta's logs show what matching fills in.
        val nth = livePlaylists.indexOfFirst { it.id == p.id } + 1
        playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Guide downloaded, playlist $nth of ${livePlaylists.size}: " +
            "${counts.channels} channels · ${counts.own} with their own listings · ${counts.matched} matched by name")
        recordings.planAt = 0L // new episodes, or other times
        withContext(Dispatchers.IO) { store.saveGuideChannels(p.id, directory.distinctBy { it.id }) }
        guideChannelCache.remove(p.id)
        return covered.size
    }

    /** Replaces one playlist's guide source lines in [guideSourceStatus], leaving the other playlists' alone. */
    private fun putGuideStatus(pid: String, lines: Map<String, String>) {
        guideSourceStatus = guideSourceStatus.filterKeys { !it.startsWith("$pid|") } + lines
    }

    private val validatorPrefs by lazy { getApplication<Application>().getSharedPreferences("guide_validators", android.content.Context.MODE_PRIVATE) }
    /** A guide source's ETag / Last-Modified from its last download, the channels asked for then, and how many got programmes. */
    private fun guideValidators(pid: String, url: String): Triple<Net.Validators, String, Int>? =
        validatorPrefs.getString("$pid|$url", null)?.split('\n')?.takeIf { it.size == 4 }?.let { (e, m, w, n) ->
            Triple(Net.Validators(e.ifBlank { null }, m.ifBlank { null }), w, n.toIntOrNull() ?: 0)
        }
    private fun saveGuideValidators(pid: String, url: String, v: Net.Validators?, wanted: String, count: Int) {
        val e = validatorPrefs.edit()
        if (v == null || !v.any) e.remove("$pid|$url") else e.putString("$pid|$url", listOf(v.etag ?: "", v.lastModified ?: "", wanted, count.toString()).joinToString("\n"))
        e.apply()
    }

    /** The guide ids a playlist needs: its channels' own, plus any matched by hand. */
    /**
     * The guide ids whose programmes [p]'s guide keeps (Nov 18): the channels some profile on this TV can see, plus
     * any channel in a profile's favorites or lists or its last channel. Channels hidden on every profile (or in a
     * category hidden on every profile) aren't kept, so the guide is smaller and searching it and Sports are quicker.
     * Showing them again downloads the guide again ([guideWantedChanged]).
     */
    private suspend fun guideIdsFor(p: Playlist): Set<String> = withContext(Dispatchers.IO) {
        val ids = HashSet<String>()
        forEachGuideChannel(p.id) { key, _, _, epg ->
            val e = prefs.epgMap[key]?.let { m -> m.ifBlank { null } } ?: epg
            if (!e.isNullOrBlank()) ids.add(e)
        }
        ids
    }

    /** The channels whose guide is kept (see [guideIdsFor]): key, name, the provider's category and guide id. */
    private fun forEachGuideChannel(pid: String, fn: (String, String, String, String?) -> Unit) {
        liveReady()
        val views = profiles.list.map { prof -> prof to (if (prof.id == profile.id) prefs else runCatching { store.loadPrefs(prof.id) }.getOrDefault(prefs)) }
        val kept = HashSet<String>()
        views.forEach { (_, pr) -> (pr.favorites + pr.lists.flatMap { it.keys } + listOfNotNull(pr.lastChannel)).forEach { if (it.startsWith("$pid:")) kept.add(it) } }
        fun seen(key: String, raw: String) = views.any { (prof, pr) ->
            key !in pr.hiddenChannels && raw !in pr.hiddenGroups && hiddenId(pid, raw) !in pr.hiddenGroups &&
                (!prof.kids || (hiddenId(pid, raw) in prof.allowedGroups && !com.avidviewer.tv.data.Kids.isAdult(raw)))
        }
        live.forEachChannel(pid) { key, name, raw, epg -> if (key in kept || seen(key, raw)) fn(key, name, raw, epg) }
    }

    /**
     * Hidden channels or categories, favorites or lists changed (here or from the account): once things settle, each
     * playlist whose kept guide ids changed downloads its guide again (a different set never counts as "unchanged").
     */
    fun guideWantedChanged() {
        guideWantedJob?.cancel()
        guideWantedJob = viewModelScope.launch {
            delay(GUIDE_WANTED_SETTLE)
            for (p in livePlaylists.filter { it.enabled && it.liveOn }) {
                val ids = guideIdsFor(p)
                val sig = ids.sorted().hashCode().toString()
                // What the saved guide was downloaded for (none yet: a download now uses the new set anyway).
                if (validatorPrefs.getString("kept|${p.id}", null) == sig) continue
                trail("guide: the channels kept changed, downloading again")
                if (isLiveNow(p.id)) refreshGuide(p) else runCatching { downloadGuide(p, ids) }
            }
        }
    }
    private var guideWantedJob: Job? = null

    // ---------------- #29: channels that didn't play ----------------
    /**
     * What to tell the viewer when a stream won't play, and whether the provider refused it (an HTTP 4xx answer, or
     * its server can't be found), which marks the channel in the guide for a day.
     */
    fun playErrorText(error: PlaybackException): Pair<String, Boolean> {
        val chain = generateSequence<Throwable>(error) { it.cause }.toList()
        val http = chain.firstNotNullOfOrNull { it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }?.responseCode
        return when {
            // Dec 16, 2026 (owner): 458 is the provider's "all of this subscription's streams are in use".
            http == 458 -> "This subscription is in use on another device (HTTP 458). Stop it there, then try again." to false
            http != null && http in 400..499 -> "The provider refused this channel (HTTP $http). It may not be part of your subscription, or it's off the air. Try another channel." to true
            http != null -> "The provider's server had a problem with this channel (HTTP $http). Try again in a moment." to false
            chain.any { it is java.net.UnknownHostException } -> "Can't find the provider's server. Check the TV's internet connection (or DNS) and try again." to true
            chain.any { it is java.net.SocketTimeoutException || it is java.net.ConnectException } -> "The provider's server isn't answering. Try again in a moment." to false
            // Dec 16, 2026: other failed connections (dropped, reset, secure connection) after the tries again.
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Couldn't connect to the provider's server (${chain.firstNotNullOfOrNull { it as? java.io.IOException }?.let { PlaybackMonitor.describe(it) } ?: "no answer"}). " +
                    "Check the TV's internet connection, or try again in a moment." to false
            else -> "$CANT_PLAY_CHANNEL ${plainCause(error, title = false)} Try another channel, or switch Stream format in Settings." to false
        }
    }

    /**
     * Dec 30, 2026 (owner: "Can't play this title (ERROR_CODE_IO_UNSPECIFIED)" said nothing to a viewer): what went
     * wrong, in words. The code stays in the playback log.
     */
    internal fun plainCause(error: PlaybackException, title: Boolean): String {
        val chain = generateSequence<Throwable>(error) { it.cause }.take(10).toList()
        return when {
            chain.any { it is OutOfMemoryError } -> "The TV ran out of memory for this video."
            // The player's reader gave up on the data itself: trying the connection again doesn't help.
            chain.any { it is androidx.media3.exoplayer.upstream.Loader.UnexpectedLoaderException } || error.errorCode in 3000..3999 -> when {
                !title -> "The app couldn't read this channel's stream."
                titlePlayed -> "The app couldn't read the video past this point. This copy may be damaged."
                else -> "The app couldn't read this video. This copy may be damaged."
            }
            error.errorCode in 2000..2999 -> "The video stopped arriving."
            com.avidviewer.tv.data.Decoders.isDecoderError(error.errorCode) -> "This TV had a problem decoding the video."
            else -> "The video player had a problem."
        }
    }

    /** The movie or episode chosen last has played since it was chosen: it "stopped playing", else it "won't play". */
    var titlePlayed by mutableStateOf(false); private set

    /** The playing movie has other versions, chosen on its page. */
    fun titleHasVersions(): Boolean = vodPlaying?.let { v -> v.kind == "movie" && runCatching { versionsOfItem(v).size }.getOrDefault(1) > 1 } == true

    /**
     * Dec 30, 2026: a movie or episode that stopped with an error is opened again where it was, [skipMs] further on
     * (past a damaged spot). Before, the buttons did nothing until the viewer left the title. False: there's no error.
     */
    fun retryTitle(skipMs: Long = 0L): Boolean {
        val item = vodPlaying ?: return false
        if (playerError == null) return false
        playback.titleRetried(skipMs)
        if (player.mediaItemCount == 0) { playVod(item); return true } // a Plex title that never got to the player
        playerError = null
        connectRetryJob?.cancel(); connectTries = 0
        if (skipMs != 0L) seek(skipMs, log = false)
        player.prepare()
        player.playWhenReady = true
        return true
    }

    /** Channel key → when it last failed to play; kept a day, cleared when it plays. */
    private val failedPrefs by lazy { getApplication<Application>().getSharedPreferences("failed_channels", android.content.Context.MODE_PRIVATE) }
    var failedChannels by mutableStateOf<Map<String, Long>>(runCatching {
        val now = System.currentTimeMillis()
        failedPrefs.all.mapNotNull { (k, v) -> (v as? Long)?.takeIf { now - it < FAILED_MARK_MS }?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())); private set
    internal fun noteFailedChannel(key: String, failed: Boolean) {
        if (!failed && key !in failedChannels) return
        failedChannels = if (failed) failedChannels + (key to System.currentTimeMillis()) else failedChannels - key
        failedPrefs.edit().apply { if (failed) putLong(key, System.currentTimeMillis()) else remove(key) }.apply()
    }
    /** [key] didn't play the last time it was tried, in the last day. */
    fun failedRecently(key: String): Boolean = failedChannels[key]?.let { System.currentTimeMillis() - it < FAILED_MARK_MS } == true
    internal suspend fun guideIdsForTests(pid: String): Set<String> = guideIdsFor(playlists.first { it.id == pid })
    internal fun guideKeptSigForTests(pid: String): String? = validatorPrefs.getString("kept|$pid", null)

    fun setGuideRefreshHours(h: Int) {
        if (h !in listOf(4, 8, 12, 24)) return
        updatePrefs { it.copy(guideRefreshHours = h) }
        status = "The TV guide now downloads again every $h hours."
    }

    /** Downloads a playlist's guide again now (null = every playlist with live TV). */
    fun refreshGuideNow(playlistId: String? = null) {
        viewModelScope.launch {
            val targets = livePlaylists.filter { playlistId == null || it.id == playlistId }
            for (p in targets) {
                guideBusy = p.id
                try {
                    if (isLiveNow(p.id)) refreshGuide(p)
                    else {
                        runCatching { downloadGuide(p, guideIdsFor(p)) }.onFailure { status = "Couldn't load the TV guide for ${p.name}: ${it.message}" }
                        otherLive.remove(p.id)
                    }
                } finally { guideBusy = null }
            }
            favDataTick++
        }
    }

    fun guideSavedAt(playlistId: String): Long = live.guideSavedAt(playlistId)

    private fun updateSources(playlistId: String, f: (Playlist) -> Playlist) {
        val p = playlists.firstOrNull { it.id == playlistId } ?: return
        replacePlaylist(f(p))
    }

    fun setProviderGuide(playlistId: String, on: Boolean) { updateSources(playlistId) { it.copy(providerGuide = on) }; refreshGuideNow(playlistId) }

    fun addEpgSource(playlistId: String, name: String, url: String, offsetHours: Int) {
        val src = EpgSource(newSourceId(), name.trim().ifBlank { "Guide source" }, url.trim(), true, offsetHours.coerceIn(-12, 12))
        updateSources(playlistId) { it.copy(epgSources = it.epgSources + src) }
        status = "Added ${src.name}. Downloading the guide…"
        refreshGuideNow(playlistId)
    }

    fun updateEpgSource(playlistId: String, id: String, name: String, url: String, offsetHours: Int) {
        updateSources(playlistId) { p -> p.copy(epgSources = p.epgSources.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }, url = url.trim(), offsetHours = offsetHours.coerceIn(-12, 12)) else it }) }
        refreshGuideNow(playlistId)
    }

    fun setEpgSourceEnabled(playlistId: String, id: String, on: Boolean) {
        updateSources(playlistId) { p -> p.copy(epgSources = p.epgSources.map { if (it.id == id) it.copy(enabled = on) else it }) }
        refreshGuideNow(playlistId)
    }

    fun moveEpgSource(playlistId: String, id: String, by: Int) = updateSources(playlistId) { p ->
        val l = p.epgSources.toMutableList(); val i = l.indexOfFirst { it.id == id }
        if (i < 0) return@updateSources p
        val j = (i + by).coerceIn(0, l.lastIndex); val x = l.removeAt(i); l.add(j, x)
        p.copy(epgSources = l)
    }.also { refreshGuideNow(playlistId) }

    fun removeEpgSource(playlistId: String, id: String) {
        updateSources(playlistId) { p -> p.copy(epgSources = p.epgSources.filterNot { it.id == id }) }
        guideSourceStatus = guideSourceStatus - (playlistId + "|" + id)
        refreshGuideNow(playlistId)
    }

    private val guideChannelCache = HashMap<String, List<GuideChannel>>()

    /** Channels listed in a playlist's guide sources (from the last download). */
    suspend fun guideChannels(playlistId: String): List<GuideChannel> =
        guideChannelCache[playlistId] ?: withContext(Dispatchers.IO) { store.loadGuideChannels(playlistId) }.also { guideChannelCache[playlistId] = it }

    /** The channel whose guide match is being chosen (Menu › Match guide…). */
    var matchingChannel by mutableStateOf<String?>(null)

    private var matchRefreshJob: kotlinx.coroutines.Job? = null

    /**
     * Matches a channel to a guide channel by hand: [epgId] = a guide channel id, "" = no guide,
     * null = back to the provider's match. The guide downloads again shortly after (once for several changes).
     */
    fun setEpgMatch(channelKey: String, epgId: String?, allTvs: Boolean = false) {
        val now = System.currentTimeMillis()
        val share = allTvs && canShareGuideMatch(channelKey)
        updatePrefs { p -> p.copy(epgMap = if (epgId == null) p.epgMap - channelKey else p.epgMap + (channelKey to epgId),
            epgMapAt = p.epgMapAt + (channelKey to now), epgShared = if (share) p.epgShared + channelKey else p.epgShared - channelKey) }
        if (share) shareGuideMatch(channelKey, epgId)
        val pid = channelKey.substringBefore(':')
        matchRefreshJob?.cancel()
        matchRefreshJob = viewModelScope.launch {
            delay(2500)
            status = "Updating the guide for your matched channels…"
            refreshGuideNow(pid)
        }
    }

    fun epgMatchCount(): Int = prefs.epgMap.size
    fun clearEpgMatches() { updatePrefs { it.copy(epgMap = emptyMap(), epgShared = emptySet()) }; refreshGuideNow() }

    // ---------------- Match guide… for all TVs (Dec 20, 2026) ----------------
    /**
     * Owner (Dec 20): a hand match made on one TV didn't reach the others. Match guide… now asks: All my TVs or This TV
     * only. A match for all TVs replaces that channel's hand matches on every TV (older ones from any TV included); a
     * This TV only match made after it wins on that TV. On the account each match is locked with the history key: the
     * website stores a keyed hash and a blob it can't read (which playlist, stream and guide channel).
     */
    private val guideSharePrefs by lazy { getApplication<android.app.Application>().getSharedPreferences("guide-share", 0) }

    /** A match for [channelKey] can be shared: the TV is linked, has the history key, and the playlist is on the account. */
    fun canShareGuideMatch(channelKey: String): Boolean = account.linked && account.historyKey != null &&
        playlists.any { it.id == channelKey.substringBefore(':') && it.remoteId.isNotBlank() }

    /** How [channelKey] is matched by hand: "all" (for all TVs), "here" (this TV only) or null (not by hand). */
    fun guideMatchKind(channelKey: String): String? = when {
        !prefs.epgMap.containsKey(channelKey) -> null
        channelKey in prefs.epgShared -> "all"
        else -> "here"
    }

    private fun guideMatchId(hk: ByteArray, remote: String, stream: String) = com.avidviewer.tv.data.History.itemId(hk, "guide|$remote|$stream")

    private fun shareGuideMatch(channelKey: String, epgId: String?) {
        val hk = account.historyKey ?: return
        val remote = playlists.firstOrNull { it.id == channelKey.substringBefore(':') }?.remoteId?.takeIf { it.isNotBlank() } ?: return
        val stream = channelKey.substringAfter(':')
        val id = guideMatchId(hk, remote, stream)
        val blob = com.avidviewer.tv.data.History.lock(hk, org.json.JSONObject().put("pl", remote).put("ch", stream).put("epg", epgId ?: org.json.JSONObject.NULL))
        guideSharePrefs.edit().putString("p:$id", channelKey + "\n" + blob).apply() // sent now, or at the next sync if offline
        val token = account.token ?: return
        viewModelScope.launch { sendGuideMatch(token, id) }
    }

    private suspend fun sendGuideMatch(token: String, id: String) {
        val v = guideSharePrefs.getString("p:$id", null) ?: return
        val key = v.substringBefore('\n'); val blob = v.substringAfter('\n')
        runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.saveGuideMatch(token, id, blob, accountApi) } }.onSuccess { at ->
            guideSharePrefs.edit().remove("p:$id").apply()
            // The account's time, so other TVs compare like with like.
            if (at > 0) updatePrefs { p -> if (key in p.epgShared) p.copy(epgMapAt = p.epgMapAt + (key to at)) else p }
        }
    }

    /** The account's matches for all TVs (during the history sync), and this TV's not yet sent. */
    private suspend fun syncGuideMatches(token: String) {
        val hk = account.historyKey ?: return
        guideSharePrefs.all.keys.filter { it.startsWith("p:") }.forEach { sendGuideMatch(token, it.removePrefix("p:")) }
        val items = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.guideMatches(token, accountApi) } }.getOrNull() ?: return
        val toLocal = playlists.filter { it.remoteId.isNotBlank() }.associate { it.remoteId to it.id }
        val got = withContext(Dispatchers.Default) {
            items.mapNotNull { (blob, at) ->
                val o = runCatching { com.avidviewer.tv.data.History.open(hk, blob) }.getOrNull() ?: return@mapNotNull null
                val pid = toLocal[o.optString("pl")] ?: return@mapNotNull null
                Triple("$pid:${o.optString("ch")}", if (o.isNull("epg")) null else o.optString("epg"), at)
            }
        }
        applyGuideMatches(got)
    }

    /** Applies matches for all TVs that are newer than this TV's own for the same channel. */
    internal fun applyGuideMatches(got: List<Triple<String, String?, Long>>) {
        val p0 = prefs
        val newer = got.filter { (key, _, at) -> (p0.epgMapAt[key] ?: 0L) < at }
        if (newer.isEmpty()) return
        updatePrefs { p ->
            var m = p.epgMap; var at = p.epgMapAt; var sh = p.epgShared
            for ((key, epg, t) in newer) {
                if ((at[key] ?: 0L) >= t) continue
                m = if (epg == null) m - key else m + (key to epg)
                sh = if (epg == null) sh - key else sh + key
                at = at + (key to t)
            }
            p.copy(epgMap = m, epgMapAt = at, epgShared = sh)
        }
        trail("guide matches from the account: ${newer.size}")
        newer.map { it.first.substringBefore(':') }.distinct().forEach { refreshGuideNow(it) }
    }

    // ---------------- every playlist kept current (no "active" playlist for the user) ----------------
    private var syncJob: kotlinx.coroutines.Job? = null

    /**
     * In the background, one playlist at a time, downloads what's missing or out of date for every switched-on
     * playlist — live channels and guide where live TV is on, movies & series where they're on — so search,
     * the guide, Movies and Series cover all playlists. [force] downloads everything again.
     */
    fun syncAllPlaylists(force: Boolean = false) {
        if (syncJob?.isActive == true && !force) return
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            if (!force) { delay(10_000); afterQuietStart() } // let the first screen settle (Nov 21, 2026: the quiet start)
            val dayMs = 24 * 3600 * 1000L; val guideMs = guideMs()
            val all = shownPlaylists
            for ((n, p) in all.withIndex()) inTurn("playlist ${n + 1} of ${all.size}", force) {
                val nowMs = System.currentTimeMillis()
                val isGuidePlaylist = p.id == activePlaylist()?.id
                if (p.liveOn && !isGuidePlaylist) runCatching {
                    val chAt = withContext(Dispatchers.IO) { liveReady(); live.channelsSavedAt(p.id) }
                    if (force || chAt == 0L || nowMs - chAt > dayMs) {
                        downloadLive(p)
                        otherLive.remove(p.id); playlistGroups = playlistGroups - p.id
                        if (oneLive && isLiveNow(p.id)) applyAcross(livePlaylists)
                    }
                    if (force || nowMs - withContext(Dispatchers.IO) { live.guideSavedAt(p.id) } > guideMs) {
                        if (oneLive && isLiveNow(p.id)) refreshGuide(p) else downloadGuide(p, guideIdsFor(p))
                        otherLive.remove(p.id)
                    }
                }
                if (p.vodOn && !p.isM3u) runCatching {
                    val at = withContext(Dispatchers.IO) { catalog.savedAt(p.id) }
                    // A Plex server says when its libraries changed, so new titles come in within minutes.
                    if (force || at == 0L || nowMs - at > dayMs || (p.isPlex && plexChanged(p))) {
                        val (movies, series, _) = ingestOwnVod(p)
                        if (movies + series > 0 || p.isPlex) {
                            otherVod.remove(p.id)
                            if (vodLoadedFor != null && p.id in vodLoadedFor!!.split(',')) { vodLoadedFor = null; if (screen == Screen.MOVIES || screen == Screen.SERIES || screen == Screen.DISCOVER) ensureVod() }
                        }
                    }
                }
            }
            refreshPlexPlaces(force)
            logStartupWork()
            if (prefs.showSuggestions) refreshSuggestions()
        }
    }


    /** What the TV Guide's search box found: channels, then programmes on now or later. */
    data class GuideHits(val query: String = "", val channels: List<Channel> = emptyList(), val programs: List<Pair<Channel, Program>> = emptyList())
    var guideSearchHits by mutableStateOf(GuideHits()); private set
    private var guideSearchJob: Job? = null

    /**
     * Searches the playlist being watched (in memory) and every other playlist with live TV (in the
     * database). Only the matches of other playlists, with their guide, are held, until [endGuideSearch].
     */
    fun runGuideSearch(query: String) {
        guideSearchJob?.cancel()
        val q = query.trim()
        if (q.isEmpty()) { guideSearchHits = GuideHits(); return }
        guideSearchJob = viewModelScope.launch {
            delay(150) // typing: wait for a pause
            com.avidviewer.tv.data.CrashLog.note(getApplication(), "TV Guide search: ${com.avidviewer.tv.data.SearchText.words(q).size} word(s)")
            val nowMs = System.currentTimeMillis()
            val sq = com.avidviewer.tv.data.SearchText.prepare(q)
            val hidden = prefs.hiddenChannels
            val others = HashMap<String, Pair<List<Channel>, Map<String, List<Program>>>>()
            for (p in livePlaylists) {
                // On a TV that holds a few hours of guide, the playlist being watched is searched in the database too.
                if ((isLiveNow(p.id) && (!shortGuide || oneLive)) || !p.enabled) continue
                others[p.id] = withContext(Dispatchers.IO) { liveHits(p, q, 60, 80, nowMs) }
            }
            val active = channels
            val activeGuide = guide
            val res = withContext(Dispatchers.Default) {
                val all = (active + others.values.flatMap { it.first }).distinctBy { it.key }.filter { it.key !in hidden && channelAllowed(it) }
                fun progs(c: Channel): List<Program> {
                    val id = epgIdOf(c) ?: return emptyList()
                    val pid = c.key.substringBefore(':')
                    return if (isLiveNow(pid)) others[pid]?.second?.get(id) ?: programs(c) else others[pid]?.second?.get(id).orEmpty()
                }
                val chHits = bestChannels(all, sq, 60)
                val progHits = bestPrograms(all, sq, nowMs, 80) { progs(it) }
                GuideHits(query, chHits, progHits)
            }
            searchLive = others
            searchPool = others.values.flatMap { it.first }
            guideSearchHits = res
            favDataTick++
        }
    }

    /**
     * Dec 17, 2026 (#62, #63): the TV closed the app to free memory twice on a 2 GB Fire TV (the app at 365 of 384 MB
     * on Settings, after searching). Lets go of what isn't on screen and can be fetched again: search results and the
     * other playlists' matches when the search isn't showing, other playlists' channels kept for Favorites, Discover's
     * rows and where-to-watch answers away from Discover, and pictures held in memory. Runs when the TV says memory is
     * low (MainActivity.onTrimMemory) and when the app nears its own limit.
     */
    fun freeMemory(why: String, pictures: Boolean = true) {
        val before = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1_048_576
        if (screen != Screen.SEARCH && detailFrom != Screen.SEARCH && jumpedFrom != Screen.SEARCH) { searchJob?.cancel(); searchResults = null; searchedFor = ""; searching = false }
        if (guideQuery.isBlank()) { guideSearchJob?.cancel(); searchLive = emptyMap(); searchPool = emptyList(); guideSearchHits = GuideHits() }
        if (screen != Screen.DISCOVER) { discoverLists = emptyMap(); discoverLoadedAt.clear(); whereCache = emptyMap() }
        // Dec 18, 2026: other playlists' favorite channels are kept (dropping them showed My List empty on a TV).
        if (pictures) runCatching { coil.Coil.imageLoader(getApplication()).memoryCache?.clear() }
        com.avidviewer.tv.data.CrashLog.note(getApplication(), "Freed memory ($why): ${before} MB in use before")
        // Dec 23, 2026 (#79): whether it helped, once the TV has had time to take the memory back.
        if (android.os.Build.FINGERPRINT != "robolectric") viewModelScope.launch {
            delay(5_000)
            val after = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1_048_576
            com.avidviewer.tv.data.CrashLog.note(getApplication(), "After freeing memory: $after MB in use")
        }
    }

    /** Search box closed: let go of the other playlists' matches. */
    fun endGuideSearch() {
        guideSearchJob?.cancel()
        searchLive = emptyMap(); searchPool = emptyList(); guideSearchHits = GuideHits()
    }

    /**
     * The [limit] channels whose names match [sq] best ([SearchText.score]), in list order within each rank.
     * Stops when cancelled (a newer search started), so searches never pile up.
     */
    private suspend fun bestChannels(chs: List<Channel>, sq: com.avidviewer.tv.data.SearchText.Prepared, limit: Int): List<Channel> {
        val byRank = Array(5) { ArrayList<Channel>() }
        for ((i, c) in chs.withIndex()) {
            if (i and 255 == 0) currentCoroutineContext().ensureActive()
            val s = com.avidviewer.tv.data.SearchText.score(channelName(c), sq)
            if (s > 0 && byRank[s].size < limit) byRank[s].add(c)
        }
        return (4 downTo 1).flatMap { byRank[it] }.take(limit)
    }

    /**
     * The [limit] programmes (on now or later) that match [sq] best, soonest first within each rank.
     * Only [limit] are kept per rank while the guide is read, however many match: a short word such as
     * "the" matches much of a week's guide, and collecting all of it ran a 1 GB Fire TV out of memory (#16).
     */
    private suspend fun bestPrograms(
        chs: List<Channel>, sq: com.avidviewer.tv.data.SearchText.Prepared, nowMs: Long, limit: Int, progs: (Channel) -> List<Program>,
    ): List<Pair<Channel, Program>> {
        val cmp = compareByDescending<Pair<Channel, Program>> { it.second.start } // the head is the latest: dropped first
        val byRank = Array(5) { java.util.PriorityQueue(limit + 1, cmp) }
        var n = 0
        // A programme title repeats across a week: score each title once.
        val seen = HashMap<String, Int>()
        for (c in chs) {
            for (pr in progs(c)) {
                if (n++ and 1023 == 0) currentCoroutineContext().ensureActive()
                if (pr.end <= nowMs) continue
                val text = pr.title + " " + pr.subtitle.orEmpty()
                val s = seen[text] ?: com.avidviewer.tv.data.SearchText.score(text, sq).also { if (seen.size < 20_000) seen[text] = it }
                if (s <= 0) continue
                val q = byRank[s]
                if (q.size < limit) q.add(c to pr)
                else if (pr.start < q.peek()!!.second.start) { q.poll(); q.add(c to pr) }
            }
        }
        return (4 downTo 1).flatMap { r -> byRank[r].sortedBy { it.second.start } }.take(limit)
    }

    /**
     * Another playlist's channels matching [q] by name (own or renamed) plus the channels of programmes
     * matching it, with those channels' guide — looked up in the database, nothing else loaded.
     */
    private fun liveHits(p: Playlist, q: String, maxChannels: Int, maxPrograms: Int, nowMs: Long): Pair<List<Channel>, Map<String, List<Program>>> {
        liveReady()
        val sq = com.avidviewer.tv.data.SearchText.prepare(q)
        val renamed = prefs.channelNames.filter { (k, v) -> k.startsWith(p.id + ":") && com.avidviewer.tv.data.SearchText.near(v, sq) }.keys
        // Every word first, then near matches (a typo, or a word left out); the screen ranks them.
        // Nov 26, 2026: near matches only when the exact ones are few (each is another pass over the whole list).
        val exactCh = live.searchChannels(p.id, q, maxChannels)
        val byName = exactCh + (if (exactCh.size < 10) live.nearChannels(p.id, q, maxChannels) else emptyList()) + live.channelsByKeys(renamed)
        val exactPr = live.searchPrograms(p.id, q, nowMs, maxPrograms * 2)
        val progs = exactPr + if (exactPr.size < 20) live.nearPrograms(p.id, q, nowMs, maxPrograms) else emptyList()
        val ids = progs.map { it.first }.toHashSet()
        val mapped = (autoGuide + prefs.epgMap).filter { (k, v) -> v in ids && k.startsWith(p.id + ":") }.keys
        val byProg = (live.channelsWithEpg(p.id, ids) + live.channelsByKeys(mapped)).filter { epgIdOf(it) in ids }
        val chs = (byName + byProg).distinctBy { it.key }
        // Dec 23, 2026: 36 hours of these few channels, also when less is held in memory for every channel.
        return chs to live.guide(p.id, chs.mapNotNull { epgIdOf(it) }, guideFrom(), nowMs + 36 * 3600 * 1000L)
    }

    /** Tunes a channel from any playlist: the guide moves to that playlist and category, then previews it. */
    fun tuneAnywhere(key: String) {
        val pid = key.substringBefore(':')
        if (isLiveNow(pid)) { selectChannel(shownKey(key) ?: key, PlayContext.GROUP); return }
        viewModelScope.launch {
            switchPlaylist(pid, key = key)
            val c = channel(key) ?: return@launch
            selectedGroup = c.group
            guideFocusMode = GuideFocus.CURRENT
            preview(key)
            guideFocusTick++
        }
    }

    /**
     * Nov 28, 2026: each channel's versions, best first (copies in one category combined, [com.avidviewer.tv.data.ChannelMerge]),
     * and which channel each version is shown as. Empty when nothing was combined or combining is off.
     */
    var channelVersions: Map<String, List<Channel>> = emptyMap(); private set
    private var shownAs: Map<String, String> = emptyMap()
    private var rawChannels: List<Channel> = emptyList()

    internal fun applyChannelsForTests(list: List<Channel>) = applyChannels(list)

    /** Settings › TV guide › Show each channel once. */
    fun setCombineCopies(on: Boolean) {
        updatePrefs { it.copy(combineCopies = on) }
        if (oneLive) loadActive(refresh = false) else viewModelScope.launch { applyChannelsAsync(rawChannels); favDataTick++ }
        favDataTick++
    }

    /** "Now 13,400 channels instead of 19,689." for the playlist in use, when copies were combined. */
    fun combinedNote(): String? = if (!prefs.combineCopies || channelVersions.isEmpty()) null
        else "${if (oneLive) "Your playlists" else activePlaylist()?.name ?: "This playlist"}: ${"%,d".format(channels.size)} channels instead of ${"%,d".format(rawCount)}."

    /** The channel a version's key is shown as (itself when it isn't a combined copy). */
    fun shownKey(key: String?): String? = key?.let { shownAs[it] ?: it }

    /** The TV shows 4K (its display reports at least 3840 pixels across). */
    /** Tests set this to stand for a 4K (true) or HD (false) screen. */
    internal var uhdForTests: Boolean? = null
    private val uhdScreen: Boolean get() = uhdForTests ?: uhdScreenReal
    private val uhdScreenReal: Boolean by lazy {
        runCatching {
            val dm = (getApplication<Application>().getSystemService(android.content.Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            dm.supportedModes.any { it.physicalWidth >= 3840 }
        }.getOrDefault(false)
    }

    private fun applyChannels(raw: List<Channel>) {
        val distinct = raw.distinctBy { it.key }
        showMerged(distinct, if (prefs.combineCopies) com.avidviewer.tv.data.ChannelMerge.merge(distinct, uhdScreen) else null)
    }

    /**
     * Dec 3, 2026 (crash AVR-ea0d75ae): combining copies of 20,000 channels took over 10 s on the screen's thread
     * (Combine copies, a playlist load), and Android closed the app as not responding. It's worked out in the
     * background now; only showing the result happens on the screen's thread.
     */
    private suspend fun applyChannelsAsync(raw: List<Channel>) {
        val (distinct, merged) = combined(raw)
        showMerged(distinct, merged)
    }

    private suspend fun combined(raw: List<Channel>): Pair<List<Channel>, com.avidviewer.tv.data.ChannelMerge.Result?> {
        val combine = prefs.combineCopies
        return withContext(Dispatchers.Default) {
            val d = raw.distinctBy { it.key }
            d to (if (combine) com.avidviewer.tv.data.ChannelMerge.merge(d, uhdScreen) else null)
        }
    }

    private fun showMerged(distinct: List<Channel>, merged: com.avidviewer.tv.data.ChannelMerge.Result?) {
        rawChannels = distinct
        rawCount = rawChannels.size
        rawGroups = emptyMap(); acrossShown = false; guideFrom = emptyMap(); guides = emptyMap()
        channelVersions = merged?.versions ?: emptyMap()
        shownAs = merged?.shownAs ?: emptyMap()
        val list = merged?.channels ?: rawChannels
        if (merged != null && merged.versions.isNotEmpty()) trail("combined ${rawChannels.size} channels into ${list.size}")
        showChannels(list)
    }

    // ---------------- One Live TV (Nov 28, 2026) ----------------
    /** One Live TV: shown channel → its playlist's own category (it's shown under a common one). */
    private var rawGroups: Map<String, String> = emptyMap()
    /** Whether the guide shows One Live TV's common categories (hidden ones are kept under [OneLive.PID]). */
    private var acrossShown = false
    /** Shown channel → the copy whose guide it shows (another playlist's), when it has none of its own. */
    private var guideFrom: Map<String, Channel> = emptyMap()
    /** One Live TV: each live playlist's guide in memory, for the channels shown. */
    private var guides: Map<String, Map<String, List<Program>>> = emptyMap()
    /** How many channels the playlists have before copies are combined. */
    private var rawCount = 0

    /** Guide ids of [pid] that the guide shows (its shown channels, and copies lending their guide to another). */
    private fun shownGuideIds(pid: String): Set<String> {
        val pre = "$pid:"
        val ids = HashSet<String>()
        channels.forEach { c -> if (c.key.startsWith(pre)) epgIdOf(c)?.let { ids.add(it) } }
        guideFrom.values.forEach { c -> if (c.key.startsWith(pre)) epgIdOf(c)?.let { ids.add(it) } }
        return ids
    }

    /**
     * Shows every live playlist's channels as one guide ([com.avidviewer.tv.data.OneLive.build]): each channel once, in
     * common categories. Read and combined off the screen's thread; only the combined list stays in memory. Channels in
     * categories hidden for the playlist (on the TV or the website) or not allowed for a Kids profile are left out.
     */
    // ---------------- load timings (Nov 29, 2026: "several minutes before playlist information is available") -------
    /** The last One Live TV load, step by step (Settings › TV guide, and reports): where the time goes on this TV. */
    private fun step(what: String, startedAt: Long, endedAt: Long = android.os.SystemClock.elapsedRealtime()) {
        val ms = endedAt - startedAt
        val t = if (ms >= 10_000) "${ms / 1000} s" else if (ms >= 1000) "%.1f s".format(ms / 1000.0) else "$ms ms"
        synchronized(loadSteps) { loadSteps.add("$what $t") }
        trail("load: $what $t")
        liveLoadTimes = synchronized(loadSteps) { loadSteps.joinToString(" · ") } + " · combined $combinedTimes× since start"
    }

    private suspend fun applyAcross(pls: List<Playlist>) {
        val combine = prefs.combineCopies
        combinedTimes++
        val t0 = android.os.SystemClock.elapsedRealtime()
        var readAt = 0L
        val r = withContext(Dispatchers.Default) {
            liveReady()
            val lists = pls.map { p -> live.channels(p.id).distinctBy { it.key } }
            readAt = android.os.SystemClock.elapsedRealtime()
            val n = lists.sumOf { it.size }
            val maps = mapsFor(pls.map { it.id })
            com.avidviewer.tv.data.OneLive.build(lists, pls.map { it.name }, uhdScreen, combine, { pid, raw -> !isGroupHidden(pid, raw) }, maps) to n
        }
        val (m, n) = r
        // Timings noted here, on the screen's thread (the trail isn't for other threads).
        step("read ${"%,d".format(n)} channels", t0, readAt)
        step("combine", readAt)
        rawChannels = emptyList(); rawCount = n
        rawGroups = m.rawGroups; acrossShown = true; guideFrom = m.guideFrom
        channelVersions = m.versions; shownAs = m.shownAs
        trail("one live TV: ${pls.size} playlists, $n channels shown as ${m.channels.size}")
        showChannels(m.channels)
    }

    /** One Live TV: [loadActive] for every live playlist, primary first. */
    private fun loadAllLive(refresh: Boolean, download: Boolean) {
        val pls = livePlaylists
        viewModelScope.launch {
          try {
            busy = true
            synchronized(loadSteps) { loadSteps.clear() }
            val t0 = android.os.SystemClock.elapsedRealtime()
            for (p in pls) skippedGroups = skippedGroups + (p.id to withContext(Dispatchers.IO) { store.loadSkippedGroups(p.id) })
            val counts = withContext(Dispatchers.IO) { liveReady(); pls.map { live.channelCount(it.id) } }
            step("open", t0)
            if (counts.any { it > 0 }) { applyAcross(pls); step("channels on screen after", t0) }
            val toLoad = pls.filterIndexed { i, _ -> refresh || download || counts[i] == 0 }
            for (p in toLoad) {
                status = "Loading channels from ${p.name}…"
                try {
                    val td = android.os.SystemClock.elapsedRealtime()
                    downloadLive(p)
                    step("download ${p.name}", td)
                    otherLive.remove(p.id)
                    if (p.isM3u && p.vodOn) {
                        otherVod.remove(p.id)
                        if (vodLoadedFor?.split(',')?.contains(p.id) == true) vodLoadedFor = null
                    }
                } catch (e: Exception) {
                    status = "Couldn't load channels from ${p.name}: ${e.message}"
                }
            }
            if (toLoad.isNotEmpty()) { applyAcross(pls); status = "Loaded ${"%,d".format(channels.size)} channels from ${pls.size} playlists." }
            val tg = android.os.SystemClock.elapsedRealtime()
            val loaded = withContext(Dispatchers.IO) { pls.associate { it.id to (guideWindow(it.id, shownGuideIds(it.id)) to live.guideSavedAt(it.id)) } }
            step("guides read", tg)
            guides = loaded.mapValues { it.value.first }
            pls.firstOrNull()?.let { guide = guides[it.id].orEmpty() }
            refreshGuideEnd()
            for (p in pls) {
                val (g, savedAt) = loaded[p.id] ?: continue
                val stale = System.currentTimeMillis() - savedAt > guideMs()
                if (refresh || download || g.isEmpty()) { val tr = android.os.SystemClock.elapsedRealtime(); refreshGuide(p); step("guide download ${p.name}", tr) }
                else if (stale) { if (quietStartDone.isCompleted) refreshGuide(p) else viewModelScope.launch { afterQuietStart(); inTurn("guide of ${p.name}") { if (guideStale(p.id)) refreshGuide(p) } } }
            }
            ensureFavoriteData()
            busy = false
            step("all done after", t0)
            refreshSuggestions()
            syncAllPlaylists(force = false)
          } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Exception) {
            // A failed read (the database closed under it as the app shuts) never takes the app down.
            busy = false
            trail("one live TV load failed: ${e.javaClass.simpleName}")
            status = "Couldn't load your channels: ${e.message ?: "unknown error"}"
          }
        }
    }

    /** Settings › TV guide › One Live TV for all playlists. */
    fun setOneLiveTv(on: Boolean) {
        updatePrefs { it.copy(oneLiveTv = on) }
        selectedGroup = null
        loadActive(refresh = false)
        favDataTick++
    }

    internal suspend fun applyAcrossForTests() = applyAcross(livePlaylists)

    private var remergeJob: Job? = null
    /** Combines the playlists again after a moment (several hiding changes in a row combine once). */
    private fun remergeSoon() {
        remergeJob?.cancel()
        remergeJob = viewModelScope.launch { delay(400); if (oneLive) applyAcross(livePlaylists) }
    }

    private fun showChannels(list: List<Channel>) {
        channels = list
        refreshRecent()
        val gs = groups()
        if (!startupPreviewDone && list.isNotEmpty()) {
            startupPreviewDone = true
            // Nov 26, 2026 (owner): the app opens on Continue watching when it has something in it (nothing plays
            // then: the guide's preview starts when Live TV is opened).
            // Dec 2, 2026 (owner): always, from the moment it starts (not only when the playlists are in and Continue
            // has something): the guide's preview waits while the viewer is still there.
            val toContinue = screen == Screen.CONTINUE
            if (toContinue) cwFocusTick++
            // At launch: the last channel watched, else the first favorite, else the first channel.
            val shownHere = shownChannel(prefs.lastChannel, list, gs)
            if (shownHere != null) {
                currentKey = shownHere.key; selectedGroup = shownHere.group
                if (!toContinue) launchPreview(currentKey) else previewDeferred = true; guideFocusTick++
            } else {
                selectedGroup = selectedGroup?.takeIf { g -> gs.any { it.raw == g } } ?: gs.firstOrNull()?.raw
                viewModelScope.launch { startOnListedChannel() }
            }
            return
        }
        if (currentKey == null) currentKey = prefs.lastChannel?.takeIf { k -> list.any { it.key == k } } ?: list.firstOrNull()?.key
        // Open on the last channel's category in the guide.
        val lastGroup = channel(currentKey)?.group
        if (selectedGroup == null || gs.none { it.raw == selectedGroup }) {
            selectedGroup = lastGroup?.takeIf { g -> gs.any { it.raw == g } } ?: gs.firstOrNull()?.raw
        }
    }

    /** [key] if it's a channel of [list] the guide shows (not hidden, in a shown category). */
    private fun shownChannel(key: String?, list: List<Channel>, gs: List<GroupInfo>): Channel? {
        if (key == null || key in prefs.hiddenChannels) return null
        val c = list.firstOrNull { it.key == key } ?: return null
        return c.takeIf { gs.any { g -> g.raw == c.group } }
    }

    /**
     * Launch, when the last channel isn't in a shown category of this playlist: the last channel from
     * ★ Favorites or a list (it may be another playlist's), else the first favorite that can play,
     * else the first channel of the first category.
     */
    private suspend fun startOnListedChannel() {
        val last = prefs.lastChannel
        // Other playlists' favorites and list channels, so they can be found.
        val pids = (listOf(last) + prefs.favorites).filterNotNull().map { it.substringBefore(':') }.distinct().filter { !isLiveNow(it) }
        for (pid in pids) livePlaylists.firstOrNull { it.id == pid }?.let { runCatching { liveFavorites(it) } }
        favDataTick++
        fun ok(k: String?) = k != null && k !in prefs.hiddenChannels && channel(k) != null
        val (key, group) = when {
            ok(last) && last in prefs.favorites -> last to FAV_GROUP
            ok(last) && prefs.lists.any { !it.hidden && last in it.keys } -> last to (LIST_PREFIX + prefs.lists.first { !it.hidden && last in it.keys }.id)
            else -> prefs.favorites.firstOrNull { ok(it) }?.let { it to FAV_GROUP }
                ?: groups().firstNotNullOfOrNull { g -> channelsIn(g.raw).firstOrNull()?.let { it.key to g.raw } } ?: return
        }
        if (currentKey != null && lastKeyAt > 0) return // the viewer has already picked something
        currentKey = key; selectedGroup = group
        guideFocusMode = GuideFocus.CURRENT
        if (screen != Screen.CONTINUE) launchPreview(key) else previewDeferred = true; guideFocusTick++
    }

    /**
     * The preview at launch. On a small device ([lightStart]) it waits [DeviceClass.PREVIEW_DELAY_MS] so the guide and
     * its logos are on screen before the video decoder starts, and doesn't start at all if the viewer has already
     * picked something (or is on another screen) by then.
     */
    internal fun launchPreview(key: String?) {
        if (!lightStart) { preview(key); return }
        val pressedBefore = lastKeyAt
        com.avidviewer.tv.data.CrashLog.note(getApplication(), "Light start-up: preview in ${com.avidviewer.tv.data.DeviceClass.PREVIEW_DELAY_MS / 1000} s")
        viewModelScope.launch {
            delay(com.avidviewer.tv.data.DeviceClass.PREVIEW_DELAY_MS)
            if (lastKeyAt != pressedBefore || currentKey != key || screen != Screen.GUIDE || player.mediaItemCount > 0) return@launch
            preview(key)
        }
    }

    // ---------------- prefs ----------------
    fun updatePrefs(f: (Prefs) -> Prefs) {
        val before = prefs
        prefs = f(prefs)
        store.savePrefs(prefs)
        if (before.hiddenGroups != prefs.hiddenGroups || before.hiddenChannels != prefs.hiddenChannels ||
            before.favorites != prefs.favorites || before.lists != prefs.lists) guideWantedChanged()
        if (before.favorites != prefs.favorites || before.lists != prefs.lists) reorderSportChannels()
        // #47 (Nov 28, 2026): only when what's hidden really changed (the sets were compared as objects, so every
        // account sync that rebuilt them wrote the catalog), and on its own thread: on a TV with slow storage, with
        // lookups writing the catalog meanwhile, the screen's thread waited 30 s and more and Fire OS closed the app.
        if (before.vodHiddenCats != prefs.vodHiddenCats || before.vodHiddenTitles != prefs.vodHiddenTitles) {
            val bc = before.vodHiddenCats; val ac = prefs.vodHiddenCats; val bt = before.vodHiddenTitles; val at = prefs.vodHiddenTitles
            if (!asyncHides) {
                runCatching { catalog.applyHiddenChange(bc, ac, bt, at) }
                vodVersion++
                regroupLater() // a hidden copy may have stood for its title
            } else viewModelScope.launch {
                withContext(catalogWrites) { runCatching { catalog.applyHiddenChange(bc, ac, bt, at) } }
                vodVersion++
                regroupLater()
            }
        }
        if (!applyingAccount && account.token != null) {
            if (before.favorites != prefs.favorites || before.lists != prefs.lists) runCatching {
                account.listsChanged = org.json.JSONObject(account.listsChanged).put(profile.id, System.currentTimeMillis()).toString()
            }
            if (before.favSort != prefs.favSort) runCatching {
                account.listsChanged = org.json.JSONObject(account.listsChanged).put(profile.id, System.currentTimeMillis()).toString()
            }
            if (before.groupOrder != prefs.groupOrder || before.groupNames != prefs.groupNames || before.channelOrder != prefs.channelOrder || before.channelNames != prefs.channelNames || before.channelSort != prefs.channelSort)
                account.orderChangedAt = System.currentTimeMillis()
            // Dec 7, 2026: hidden on this TV: the account hears about it at the next syncHides.
            if (before.hiddenGroups != prefs.hiddenGroups || before.hiddenChannels != prefs.hiddenChannels || before.vodHiddenCats != prefs.vodHiddenCats) runCatching {
                account.hidesChanged = org.json.JSONObject(account.hidesChanged).put(profile.id, System.currentTimeMillis()).toString()
            }
        }
        if (before.favorites !== prefs.favorites || before.lists !== prefs.lists) {
            // A channel from another playlist was added to a list: reload that playlist's small cache.
            val added = listedKeys(prefs) - listedKeys(before)
            val stale = added.map { it.substringBefore(':') }.filter { it in otherLive }.toSet()
            if (stale.isNotEmpty()) { stale.forEach { otherLive.remove(it) }; ensureFavoriteData() }
        }
    }

    // ---------------- groups & channels ----------------
    fun groupName(raw: String) = when {
        raw == FAV_GROUP -> "★ My List"
        raw.startsWith(LIST_PREFIX) -> "☰ " + (userList(raw)?.name ?: "List")
        else -> prefs.groupNames[raw] ?: raw
    }
    /**
     * A channel's name: your rename, else the provider's. Dec 3, 2026 (owner): a rename belongs to the copy that was
     * renamed; when copies are combined (One Live TV, Combine copies) another copy may be the one shown, so a rename
     * of any of its versions counts (it looked as if renames had been cleared).
     */
    fun channelName(c: Channel): String = prefs.channelNames[c.key]
        ?: (channelVersions[shownAs[c.key] ?: c.key])?.firstNotNullOfOrNull { prefs.channelNames[it.key] }
        ?: savedCopy(c)?.let { s -> mapName(s) ?: s.name }
        ?: mapName(c)
        ?: (channelVersions[shownAs[c.key] ?: c.key])?.firstNotNullOfOrNull { mapName(it) }
        ?: c.name

    private var savedKeysFor: Prefs? = null
    private var savedKeysMemo: Set<String> = emptySet()

    /**
     * Dec 20, 2026 (owner: ESPN in My List was "us : ESPN" on one TV and "4K : ESPN" on the 4K Bedroom TV): the copy
     * saved in My List or a list is the combined channel's preferred copy on every TV (its name, guide and stream),
     * unless another version was chosen with ⇄ Versions. A saved 4K copy is skipped on a screen that isn't 4K.
     */
    internal fun savedCopy(c: Channel): Channel? {
        val vs = channelVersions[c.key] ?: return null
        val p = prefs
        if (savedKeysFor !== p) { savedKeysMemo = (p.favorites + p.lists.flatMap { it.keys }).toHashSet(); savedKeysFor = p }
        if (savedKeysMemo.isEmpty()) return null
        if (vs.first().key in savedKeysMemo) return null // the copy shown is the one saved
        return vs.firstOrNull { it.key in savedKeysMemo && (uhdScreen || com.avidviewer.tv.data.ChannelMerge.quality(it.name, true) < 4) }
    }

    private fun savedCopyIndex(key: String): Int = channelVersions[key]?.let { vs -> channel(key)?.let { c -> savedCopy(c) }?.let { s -> vs.indexOfFirst { it.key == s.key } } } ?: -1

    /**
     * Dec 4, 2026 (owner): the name given in the playlist's shared channel map (Admin › Channel maps), the same for
     * every account. Your own rename still comes first.
     */
    private fun mapName(c: Channel): String? {
        val pid = c.key.substringBefore(':')
        val ref = mapRefs()[pid] ?: return null
        val map = loadedMaps[ref.id] ?: mapsFor(listOf(pid))[pid] ?: return null
        return map.nameOf(c.key.substringAfter(':'))
    }

    fun groups(includeHidden: Boolean = false): List<GroupInfo> =
        (if (includeHidden) groupsAllMemo else groupsMemo).get(channels, prefs, activePlaylist()?.id) { computeGroups(includeHidden) }

    private fun computeGroups(includeHidden: Boolean): List<GroupInfo> {
        val counts = LinkedHashMap<String, Int>()
        channels.forEach { counts[it.group] = (counts[it.group] ?: 0) + 1 }
        // Categories left out of the download (hidden everywhere) are still listed, so they can be shown again.
        if (includeHidden) (if (oneLive) livePlaylists.flatMap { skippedGroups[it.id].orEmpty() } else skippedGroups[activePlaylist()?.id].orEmpty())
            .forEach { if (it !in counts) counts[it] = 0 }
        val inOrder = prefs.groupOrder.toHashSet()
        val ordered = prefs.groupOrder.filter { it in counts } + counts.keys.filterNot { it in inOrder }
        val pid = activePlaylist()?.id ?: ""
        return ordered.map { GroupInfo(it, groupName(it), counts[it] ?: 0, isShownGroupHidden(pid, it)) }
            .filter { includeHidden || !it.hidden }
    }

    // ---------------- hiding (List Editor) ----------------
    /** Hidden categories are stored per playlist as "playlistId\u0001name"; a bare name (older versions) hides it everywhere. */
    private fun hiddenId(pid: String, raw: String) = pid + "\u0001" + raw

    fun isGroupHidden(pid: String, raw: String) = raw in prefs.hiddenGroups || hiddenId(pid, raw) in prefs.hiddenGroups ||
        (kidsMode && raw != FAV_GROUP && !raw.startsWith(LIST_PREFIX) && !kidsAllowsGroup(pid, raw))

    /**
     * One Live TV: a category shown in the guide is hidden when every playlist's own category in it is hidden (so hiding
     * it on one playlist only, on the website, leaves the others' channels).
     */
    fun isShownGroupHidden(pid: String, raw: String): Boolean =
        if (acrossShown) raw in prefs.hiddenGroups || hiddenId(com.avidviewer.tv.data.OneLive.PID, raw) in prefs.hiddenGroups
        else isGroupHidden(pid, raw)

    /** The playlist's own name for [c]'s category (One Live TV shows joined categories under the primary's name). */
    fun rawGroupOf(c: Channel): String = rawGroups[c.key] ?: c.group

    /** Shows or hides many categories of one playlist at once. */
    fun setGroupsHidden(pid: String, raws: Collection<String>, hidden: Boolean) {
        updatePrefs { p ->
            val ids = raws.map { hiddenId(pid, it) }
            p.copy(hiddenGroups = if (hidden) p.hiddenGroups + ids else p.hiddenGroups - ids.toSet() - raws.toSet())
        }
        afterHidingChanged(pid)
        if (!hidden) afterShowing(pid, raws)
    }

    /** Shows or hides many channels at once. */
    fun setChannelsHidden(keys: Collection<String>, hidden: Boolean) {
        updatePrefs { p -> p.copy(hiddenChannels = if (hidden) p.hiddenChannels + keys else p.hiddenChannels - keys.toSet()) }
        keys.firstOrNull()?.substringBefore(':')?.let { afterHidingChanged(it) }
    }

    private fun afterHidingChanged(pid: String) {
        // One Live TV leaves out the playlists' hidden categories when it combines: combine again.
        if (acrossShown && pid != com.avidviewer.tv.data.OneLive.PID && isLiveNow(pid)) remergeSoon()
        playlistGroups = playlistGroups - pid
        if (expandedPlaylist == pid) loadPlaylistGroups(pid)
        viewModelScope.launch { rematchSports() }
    }

    /** All channels of a playlist, hidden ones included, for the List Editor. */
    suspend fun editorChannels(pid: String): List<Channel> {
        val p = playlists.firstOrNull { it.id == pid } ?: return emptyList()
        if (!p.liveOn) return emptyList()
        if (p.id == activePlaylist()?.id && !oneLive) return channels
        val skippedNow = withContext(Dispatchers.IO) { store.loadSkippedGroups(p.id) }
        skippedGroups = skippedGroups + (p.id to skippedNow)
        return withContext(Dispatchers.IO) { liveReady(); live.channels(p.id) }
    }

    /** Categories of [chs] in the user's order: (name, channel count). */
    fun editorGroups(chs: List<Channel>, pid: String? = null): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        chs.forEach { counts[it.group] = (counts[it.group] ?: 0) + 1 }
        if (pid != null) skippedGroups[pid].orEmpty().forEach { if (it !in counts) counts[it] = 0 }
        val inOrder = prefs.groupOrder.toHashSet()
        val ordered = prefs.groupOrder.filter { it in counts } + counts.keys.filterNot { it in inOrder }
        return ordered.map { it to (counts[it] ?: 0) }
    }

    /** Channels of one category in the user's order, hidden ones included. */
    fun editorChannelsIn(chs: List<Channel>, raw: String): List<Channel> = sortedIn(chs.filter { it.group == raw }, raw)

    // ---------------- sorting (1.18.0, design boards 25–27, note 20) ----------------
    /** How [pid]'s channels are sorted: the setting, else Manual when it has an order of its own, else the provider's. */
    fun channelSortOf(pid: String): String = prefs.channelSort[pid]
        ?: if (prefs.channelOrder.values.any { l -> l.any { it.startsWith("$pid:") } }) SORT_MANUAL else SORT_PROVIDER

    /** A–Z by the name exactly as shown (renames count, nothing skipped), case ignored. */
    private val byShownName: Comparator<Channel> = compareBy<Channel, String>(String.CASE_INSENSITIVE_ORDER) { channelName(it) }.thenBy { channelName(it) }

    /** One category's channels ([list], in the provider's order) as its playlist is sorted. */
    private fun sortedIn(list: List<Channel>, group: String): List<Channel> {
        val pid = list.firstOrNull()?.key?.substringBefore(':') ?: return list
        return when (channelSortOf(pid)) {
            SORT_AZ -> list.sortedWith(byShownName)
            SORT_PROVIDER -> list
            else -> { val order = prefs.channelOrder[group] ?: return list; val byKey = list.associateBy { it.key }; val inOrder = order.toHashSet(); order.mapNotNull { byKey[it] } + list.filterNot { it.key in inOrder } }
        }
    }

    /** Sets how [pid]'s channels are sorted, for every category, profile and device. Manual starts from the order shown now. */
    fun setChannelSort(pid: String, mode: String) {
        if (channelSortOf(pid) == mode) return
        updatePrefs { p ->
            val order = if (mode == SORT_MANUAL) p.channelOrder + manualSnapshot(pid) else p.channelOrder
            p.copy(channelSort = p.channelSort + (pid to mode), channelOrder = order)
        }
        status = "Channels in ${playlists.firstOrNull { it.id == pid }?.name ?: "this playlist"}: " + sortLabel(mode) + "."
    }

    fun sortLabel(mode: String) = when (mode) { SORT_AZ -> "A–Z"; SORT_PROVIDER -> "Provider’s order"; else -> "Manual" }

    /** Every category of [pid] (when it's the playlist in memory) in the order shown now, to start Manual from. */
    private fun manualSnapshot(pid: String): Map<String, List<String>> {
        if (channels.firstOrNull()?.key?.substringBefore(':') != pid) return emptyMap()
        return channels.groupBy { it.group }.mapValues { (g, l) -> sortedIn(l, g).map { it.key } }
    }

    /** ★ Favorites or a list sorted "az" or "manual" (its own order). Lists belong to the profile. */
    fun listSortOf(group: String): String = if (group == FAV_GROUP) prefs.favSort else userList(group)?.sort ?: SORT_MANUAL

    fun setListSort(group: String, mode: String) {
        if (listSortOf(group) == mode) return
        // Manual starts from the A–Z order on screen.
        val shown = if (mode == SORT_MANUAL) listKeys(group).let { ks -> sortKeysAz(ks) } else null
        updatePrefs { p ->
            if (group == FAV_GROUP) p.copy(favSort = mode, favorites = shown ?: p.favorites)
            else p.copy(lists = p.lists.map { if (LIST_PREFIX + it.id == group) it.copy(sort = mode, keys = shown ?: it.keys) else it })
        }
        status = (if (group == FAV_GROUP) "My List" else userList(group)?.name ?: "List") + ": " + sortLabel(mode) + "."
    }

    /** [keys] in A–Z order by the channels' shown names (channels not found keep their place at the end). */
    private fun sortKeysAz(keys: List<String>): List<String> {
        val found = keys.mapNotNull { k -> channel(k) }
        return found.sortedWith(byShownName).map { it.key } + keys.filter { k -> found.none { it.key == k } }
    }


    fun channelsIn(group: String?): List<Channel> {
        if (group == null) return emptyList()
        val cache = channelsInMemo.get(channels, prefs, favDataTick, searchPool) { HashMap() }
        synchronized(cache) { cache[group]?.let { return it } }
        val list = computeChannelsIn(group)
        synchronized(cache) { cache[group] = list }
        return list
    }

    private fun computeChannelsIn(group: String): List<Channel> {
        // Nov 28, 2026: a favorite on one copy of a combined channel shows that channel (once).
        if (isListGroup(group)) return listKeys(group).mapNotNull { channel(it) }.distinctBy { it.key }.let { l -> if (listSortOf(group) == SORT_AZ) l.sortedWith(byShownName) else l }
        // #20: this used to go through every channel of the playlist for each category, so numbering the channels
        // (every category in turn) after any settings change went through the whole list once per category on the
        // screen's thread: millions of checks with a big playlist, and the guide stopped answering for seconds.
        val inGroup = channelsByGroupMemo.get(channels) { channels.groupBy { it.group } }[group] ?: return emptyList()
        val hidden = prefs.hiddenChannels
        return sortedIn(inGroup.filter { it.key !in hidden && channelAllowed(it) }, group)
    }

    /** Looks in the active playlist first, then in other playlists' saved channels (for combined Favorites). */
    fun channel(key: String?): Channel? = anyChannel(key)?.takeIf { channelAllowed(it) }

    /** [key]'s channel whether or not the profile in use may watch it. */
    private fun anyChannel(key: String?): Channel? {
        if (key == null) return null
        channelIndexMemo.get(channels) { channels.associateBy { it.key } }[shownAs[key] ?: key]?.let { return it }
        val pid = key.substringBefore(':')
        if (livePlaylists.none { it.id == pid }) return null
        return otherLive[pid]?.first?.firstOrNull { it.key == key } ?: searchLive[pid]?.first?.firstOrNull { it.key == key } ?: sportsChannels[key] ?: liveCardChannels[key]
    }

    fun playlistName(c: Channel?): String = c?.let { ch -> playlists.firstOrNull { ch.key.startsWith(it.id + ":") }?.name } ?: ""


    /** Loads channels and guides of other playlists that hold favorites. */
    fun ensureFavoriteData() {
        val active = activePlaylist()?.id
        val pids = (prefs.favorites + prefs.lists.flatMap { it.keys }).map { it.substringBefore(':') }.distinct().filter { it != active && !isLiveNow(it) && !otherLive.containsKey(it) }
        if (pids.isEmpty()) return
        viewModelScope.launch {
            pids.forEach { pid -> livePlaylists.firstOrNull { it.id == pid }?.let { liveFavorites(it) } }
            favDataTick++
        }
    }

    /** Channel numbers follow the user's group and channel order, skipping hidden groups. */
    fun numbers(): Map<String, Int> = numbersMemo.get(channels, prefs, activePlaylist()?.id) { computeNumbers() }

    private fun computeNumbers(): Map<String, Int> {
        val m = HashMap<String, Int>()
        var n = 1
        groups().forEach { g -> channelsIn(g.raw).forEach { m[it.key] = n++ } }
        return m
    }

    /** The category being re-ordered in the TV Guide's category list (null = not re-ordering). */
    var movingGroup by mutableStateOf<String?>(null)

    /** Moves a category to [index] among the visible categories (hidden ones keep their places). */
    fun moveGroupTo(raw: String, index: Int) {
        val all = groups(includeHidden = true).map { it.raw }.toMutableList()
        val visible = groups().map { it.raw }.filter { it != raw }
        if (raw !in all) return
        val i = index.coerceIn(0, visible.size)
        all.remove(raw)
        val at = if (i >= visible.size) all.size else all.indexOf(visible[i])
        all.add(at, raw)
        updatePrefs { it.copy(groupOrder = all) }
    }

    /** Moves a category [delta] places among the visible categories. */
    fun moveGroupBy(raw: String, delta: Int) {
        val i = groups().indexOfFirst { it.raw == raw }
        if (i >= 0) moveGroupTo(raw, i + delta)
    }

    fun moveGroup(raw: String, dir: Int) {
        val order = groups(includeHidden = true).map { it.raw }.toMutableList()
        val i = order.indexOf(raw); val j = i + dir
        if (i < 0 || j !in order.indices) return
        order[i] = order[j].also { order[j] = order[i] }
        updatePrefs { it.copy(groupOrder = order) }
    }

    /** The channel being re-ordered in the TV Guide (null = not re-ordering). */
    var movingChannel by mutableStateOf<String?>(null)

    /** Moves a channel to [index] in the category or list the guide is showing. */
    fun moveChannelTo(key: String, index: Int) {
        val g = selectedGroup ?: return
        ensureManual(g, key)
        val order = channelsIn(g).map { it.key }.toMutableList()
        if (!order.remove(key)) return
        order.add(index.coerceIn(0, order.size), key)
        when {
            g == FAV_GROUP -> updatePrefs { p -> p.copy(favorites = order + p.favorites.filter { it !in order }) }
            g.startsWith(LIST_PREFIX) -> updatePrefs { p -> p.copy(lists = p.lists.map { if (LIST_PREFIX + it.id == g) it.copy(keys = order + it.keys.filter { k -> k !in order }) else it }) }
            else -> updatePrefs { it.copy(channelOrder = it.channelOrder + (g to order)) }
        }
    }

    /** Re-ordering in a list or playlist sorted A–Z (or the provider's order) switches it to Manual, from the order shown. */
    private fun ensureManual(group: String, key: String) {
        if (isListGroup(group)) { if (listSortOf(group) != SORT_MANUAL) setListSort(group, SORT_MANUAL) }
        else { val pid = key.substringBefore(':'); if (channelSortOf(pid) != SORT_MANUAL) setChannelSort(pid, SORT_MANUAL) }
    }

    fun moveChannelBy(key: String, delta: Int) {
        val i = channelsIn(selectedGroup).indexOfFirst { it.key == key }
        if (i >= 0) moveChannelTo(key, i + delta)
    }

    fun moveChannel(key: String, dir: Int) {
        val c = channel(key) ?: return
        ensureManual(c.group, key)
        val order = channelsIn(c.group).map { it.key }.toMutableList()
        val i = order.indexOf(key); val j = i + dir
        if (i < 0 || j !in order.indices) return
        order[i] = order[j].also { order[j] = order[i] }
        updatePrefs { it.copy(channelOrder = it.channelOrder + (c.group to order)) }
    }

    fun renameGroup(raw: String, name: String) = updatePrefs {
        it.copy(groupNames = if (name.isBlank() || name == raw) it.groupNames - raw else it.groupNames + (raw to name.trim()))
    }

    fun renameChannel(key: String, name: String) {
        val c = channel(key) ?: return
        updatePrefs { it.copy(channelNames = if (name.isBlank() || name == c.name) it.channelNames - key else it.channelNames + (key to name.trim())) }
    }

    fun toggleHidden(raw: String) {
        if (acrossShown) { setGroupsHidden(com.avidviewer.tv.data.OneLive.PID, listOf(raw), !isShownGroupHidden("", raw)); return }
        val pid = activePlaylist()?.id ?: ""
        val wasHidden = raw in prefs.hiddenGroups || hiddenId(pid, raw) in prefs.hiddenGroups
        updatePrefs {
            val id = hiddenId(pid, raw)
            it.copy(hiddenGroups = if (raw in it.hiddenGroups || id in it.hiddenGroups) it.hiddenGroups - raw - id else it.hiddenGroups + id)
        }
        if (wasHidden) afterShowing(pid, listOf(raw))
    }

    fun isFavorite(key: String?) = key != null && (key in prefs.favorites || channelVersions[key]?.any { it.key in prefs.favorites } == true)

    // ---------------- TV Guide options menus (Menu key) ----------------
    var channelMenu by mutableStateOf<String?>(null)
    var groupMenu by mutableStateOf<String?>(null)

    fun moveFavorite(key: String, dir: Int) {
        ensureManual(FAV_GROUP, key)
        val l = prefs.favorites.toMutableList(); val i = l.indexOf(key); val j = i + dir
        if (i < 0 || j !in l.indices) return
        l[i] = l[j].also { l[j] = l[i] }
        updatePrefs { it.copy(favorites = l) }
    }

    /** Moves a channel within the category being shown (Favorites has its own order). */
    fun moveInGuide(key: String, dir: Int) = when {
        selectedGroup == FAV_GROUP -> moveFavorite(key, dir)
        selectedGroup?.startsWith(LIST_PREFIX) == true -> moveInList(selectedGroup!!, key, dir)
        else -> moveChannel(key, dir)
    }

    // ---------------- channel lists (Favorites + the user's own) ----------------
    fun userList(group: String): ChannelList? = prefs.lists.firstOrNull { LIST_PREFIX + it.id == group }

    fun listKeys(group: String): List<String> = if (group == FAV_GROUP) prefs.favorites else userList(group)?.keys ?: emptyList()

    /** Every list as (group id, name), Favorites first. */
    fun allLists(): List<Pair<String, String>> = listOf(FAV_GROUP to "★ My List") + prefs.lists.map { (LIST_PREFIX + it.id) to (it.name + if (it.hidden) " (hidden)" else "") }

    fun inList(group: String, key: String) = listKeys(group).let { keys -> key in keys || sameChannel(key).any { it in keys } }

    /**
     * Dec 15, 2026 (#66): [key] and every other key the same channel goes by: the copy shown for it (One Live TV
     * combines copies of a channel from several playlists) and its other copies. A channel saved to a list as one
     * copy and shown as another is still that list's channel, and taking it out takes out every copy.
     */
    private fun sameChannel(key: String): Set<String> {
        val shown = shownKey(key) ?: key
        return setOf(key, shown) + channelVersions[shown].orEmpty().map { it.key } + channelVersions[key].orEmpty().map { it.key }
    }

    fun inAnyList(key: String) = key in prefs.favorites || prefs.lists.any { key in it.keys }

    /** Names of the lists a channel is in, e.g. "Favorites, Kids". */
    fun listsFor(key: String): String = allLists().filter { inList(it.first, key) }.joinToString(", ") { it.second.removePrefix("★ ") }

    /** The channel whose "Add to List" picker is open. */
    var listPickerKey by mutableStateOf<String?>(null)
    /** The list whose Menu-key options are open. */
    var listMenu by mutableStateOf<String?>(null)

    fun toggleInList(group: String, key: String) {
        if (group == FAV_GROUP) return toggleFavorite(key)
        viewModelScope.launch { ensureFavoriteData() }
        leavingGuide(key, group) {
            val same = sameChannel(key)
            updatePrefs { p -> p.copy(lists = p.lists.map { if (LIST_PREFIX + it.id == group) it.copy(keys = if (it.keys.any { k -> k in same }) it.keys.filterNot { k -> k in same } else it.keys + key) else it }) }
        }
    }

    /**
     * #19: [change] may take [key] out of the TV Guide category on screen ([group]: removed from this list, or
     * hidden). The row that had the highlight is then gone and the highlight went to the top-left of the
     * screen; instead it goes to the channel that took its place (the next one, or the one before when it was
     * the last), or to the category in the category list when the list is now empty.
     */
    private fun leavingGuide(key: String, group: String?, change: () -> Unit) {
        val shown = screen == Screen.GUIDE && group != null && group == selectedGroup && guideQuery.isBlank() &&
            channelsIn(group).any { it.key == key }
        change()
        if (shown && channelsIn(group).none { it.key == key }) focusGuideList()
    }

    /** Puts the highlight back on the guide's channels where it was (or its neighbour), or on the category when it's empty. */
    fun focusGuideList() {
        val g = selectedGroup ?: return
        if (channelsIn(g).isEmpty()) navFocusKey = g
        else { guideFocusMode = GuideFocus.KEEP; guideFocusTick++ }
    }

    /**
     * #18: a local suggestion whose ＋ Add to List (or ✕) was pressed, and the suggestion next to it: once the
     * picker closes, the highlight goes back to it if it's still suggested, else to that neighbour.
     */
    var suggestionReturn by mutableStateOf<Pair<String, String?>?>(null)
    /** When the suggestions row last took the highlight back after the picker or ✕ (BUG-033). */
    var suggestionLandedAt = 0L
    /** Whether the highlight is in the Favorites suggestions row (the guide doesn't take it away on its own). */
    var suggestionsFocused = false

    /** Makes a new list, optionally starting with one channel. Returns its group id. */
    fun createList(name: String, firstKey: String? = null): String {
        val id = UUID.randomUUID().toString().take(8)
        val n = name.trim().ifBlank { "My list ${prefs.lists.size + 1}" }
        updatePrefs { it.copy(lists = it.lists + ChannelList(id, n, listOfNotNull(firstKey))) }
        if (firstKey != null) viewModelScope.launch { ensureFavoriteData() }
        return LIST_PREFIX + id
    }

    /** Hidden lists keep their channels but don't appear in the TV Guide's menus. */
    fun setListHidden(group: String, hidden: Boolean) {
        updatePrefs { p -> p.copy(lists = p.lists.map { if (LIST_PREFIX + it.id == group) it.copy(hidden = hidden) else it }) }
        if (hidden && selectedGroup == group) { selectedGroup = FAV_GROUP; guideFocusTick++ }
    }

    /** Lists shown in the TV Guide's menus. */
    val shownLists get() = prefs.lists.filter { !it.hidden }

    fun renameList(group: String, name: String) {
        if (name.isBlank()) return
        updatePrefs { p -> p.copy(lists = p.lists.map { if (LIST_PREFIX + it.id == group) it.copy(name = name.trim()) else it }) }
    }

    fun deleteList(group: String) {
        updatePrefs { p -> p.copy(lists = p.lists.filterNot { LIST_PREFIX + it.id == group }) }
        if (selectedGroup == group) { selectedGroup = FAV_GROUP; guideFocusTick++ }
    }

    fun moveList(group: String, dir: Int) {
        val l = prefs.lists.toMutableList(); val i = l.indexOfFirst { LIST_PREFIX + it.id == group }; val j = i + dir
        if (i < 0 || j !in l.indices) return
        l[i] = l[j].also { l[j] = l[i] }
        updatePrefs { it.copy(lists = l) }
    }

    private fun moveInList(group: String, key: String, dir: Int) {
        ensureManual(group, key)
        val lst = userList(group) ?: return
        val l = lst.keys.toMutableList(); val i = l.indexOf(key); val j = i + dir
        if (i < 0 || j !in l.indices) return
        l[i] = l[j].also { l[j] = l[i] }
        updatePrefs { p -> p.copy(lists = p.lists.map { if (it.id == lst.id) it.copy(keys = l) else it }) }
    }

    fun hideChannel(key: String) = leavingGuide(key, selectedGroup) { updatePrefs { it.copy(hiddenChannels = it.hiddenChannels + key) } }
    fun showChannel(key: String) = updatePrefs { it.copy(hiddenChannels = it.hiddenChannels - key) }

    fun toggleFavorite(key: String?) {
        key ?: return
        viewModelScope.launch { ensureFavoriteData() }
        val same = sameChannel(key)
        leavingGuide(key, FAV_GROUP) { updatePrefs { it.copy(favorites = if (it.favorites.any { f -> f in same }) it.favorites.filterNot { f -> f in same } else it.favorites + key) } }
    }

    fun favoriteChannels(): List<Channel> = prefs.favorites.mapNotNull { channel(it) }

    /** Favorites from every playlist (a favorite added from search may belong to another playlist). */
    var otherFavorites by mutableStateOf<List<Pair<Playlist, Channel>>>(emptyList()); private set

    fun loadOtherFavorites() {
        val active = activePlaylist()?.id
        viewModelScope.launch {
            val out = ArrayList<Pair<Playlist, Channel>>()
            for (p in shownPlaylists) {
                if (p.id == active || isLiveNow(p.id) || prefs.favorites.none { it.startsWith(p.id + ":") }) continue
                val chs = liveFavorites(p).first.associateBy { it.key }
                prefs.favorites.filter { it.startsWith(p.id + ":") }.mapNotNull { chs[it] }.forEach { out.add(p to it) }
            }
            otherFavorites = out
        }
    }

    fun playFavoriteFrom(pid: String, key: String) {
        viewModelScope.launch {
            switchPlaylist(pid, key = key)
            openFullScreen(key, PlayContext.FAVORITES)
        }
    }

    // ---------------- My List (movies & series) ----------------
    fun inMyList(key: String?) = key != null && prefs.myList.any { it.key == key }

    fun toggleMyList(item: VodItem) = updatePrefs {
        if (it.myList.any { x -> x.key == item.key }) myListTakenOut[profile.id] = (myListTakenOut[profile.id] ?: 0) + 1
        it.copy(myList = if (it.myList.any { x -> x.key == item.key }) it.myList.filterNot { x -> x.key == item.key } else it.myList + item)
    }.also { syncAccountSoon() }

    private var settingsUnreadableSaid = 0

    /** Titles the viewer took out of My List here since it was last shared, per profile (Dec 19, 2026). */
    private val myListTakenOut = HashMap<String, Int>()

    private var accountSoonJob: Job? = null
    /** For tests: what each profile hides was put back from the account (#46); the status line may move on. */
    internal var hidesRestored = false

    /**
     * Nov 27, 2026: a My List change goes to the account a few seconds later (not at the next minute), so the other
     * TVs have it sooner and are less likely to save an older list in the meantime.
     */
    private fun syncAccountSoon() {
        if (account.token == null || !profiles.managed) return
        accountSoonJob?.cancel()
        accountSoonJob = viewModelScope.launch { delay(3_000); syncAccountPlaylists() }
    }

    // ---------------- guide ----------------
    fun programs(ch: Channel?): List<Program> {
        // One Live TV: a channel with no guide of its own shows another playlist's copy's guide.
        val c = ch?.let { if (epgIdOf(it) == null) guideFrom[it.key] ?: it else it }
        val id = c?.let { epgIdOf(it) } ?: return emptyList()
        val pid = c.key.substringBefore(':')
        if (guides.isNotEmpty()) guides[pid]?.get(id)?.let { return it }
        return if (pid == activePlaylist()?.id) guide[id] ?: emptyList() else otherLive[pid]?.second?.get(id) ?: searchLive[pid]?.second?.get(id) ?: emptyList()
    }

    fun nowNext(c: Channel?): Pair<Program?, Program?> {
        val list = programs(c)
        val i = list.indexOfFirst { now >= it.start && now < it.end }
        if (i < 0) return null to list.firstOrNull { it.start > now }
        return list[i] to list.getOrNull(i + 1)
    }

    // ---------------- playback ----------------
    fun preview(key: String?) {
        val c = channel(key) ?: return
        if (isCopy(key)) { if (!isPreviewing(key)) startCopy(key!!); return }
        if (currentKey == c.key && player.playbackState != Player.STATE_IDLE && player.mediaItemCount > 0 && playerError == null) return
        start(c)
    }

    /** True when [key] is the channel already playing in the preview. */
    // Nov 29, 2026: a copy (Sports lists each copy) plays as its combined channel, with that copy's version.
    fun isPreviewing(key: String?) = key != null && currentKey != null && vodPlaying == null &&
        (currentKey == key || (isCopy(key) && currentKey == shownAs[key] && versionPlaying == copyIndex(key))) &&
        player.mediaItemCount > 0 && playerError == null

    /** [key] is a copy shown as another channel (One Live TV, Show each channel once). */
    private fun isCopy(key: String?) = key != null && shownAs[key]?.let { it != key } == true
    private fun copyIndex(key: String?): Int = shownAs[key]?.let { channelVersions[it] }?.indexOfFirst { it.key == key } ?: -1

    /** Plays copy [key]: its combined channel, on that copy's version (the others are still tried if it fails). */
    private fun startCopy(key: String) {
        val c = channel(key) ?: return
        val i = copyIndex(key)
        start(c)
        val v = channelVersions[c.key]?.getOrNull(i) ?: return
        if (i <= 0 || versionPlaying == i) return
        versionPlaying = i
        versionsTried = mutableSetOf(i)
        player.setMediaItem(liveItem(v.url))
        player.prepare()
        player.playWhenReady = true
        watchVersionStart(c.key)
    }

    /** First OK on a channel plays it in the preview window; OK again on the same channel goes full screen. */
    fun selectChannel(key: String?, ctx: PlayContext) {
        if (isPreviewing(key)) openFullScreen(key, ctx) else preview(key)
    }

    fun openFullScreen(key: String?, ctx: PlayContext) {
        val c = channel(key) ?: return
        playContext = ctx
        if (ctx == PlayContext.SPORTS) {
            sportsPlayLeague = sportLeague
            sportsPlayGame = (sportGames.firstOrNull { g -> g.game.id == selectedGame && g.channels.any { it.key == key } }
                ?: sportGames.firstOrNull { g -> g.channels.any { it.key == key } })?.game?.id ?: selectedGame
        }
        if (ctx == PlayContext.GROUP && !isListGroup(selectedGroup)) selectedGroup = c.group
        if (screen != Screen.PLAYER) lastScreen = screen
        if (isCopy(key)) { if (!isPreviewing(key) || player.mediaItemCount == 0 || playerError != null) startCopy(key!!) }
        else if (currentKey != c.key || player.mediaItemCount == 0 || playerError != null) start(c)
        screen = Screen.PLAYER
        flashOsd(contextLabel())
    }

    // ---------------- playlists and profiles from avidviewer.app (1.14.0, profiles 1.15.0) ----------------
    private var reported = ""
    private var accountSyncBusy = false
    private var accountSyncAgain = false

    /**
     * Reports this device's key and profiles (when they changed; the first time the account takes the profiles in),
     * applies the account's profiles for this device, then adds, changes or removes the playlists it sent, and tells the
     * account how each went. Offline or unlinked: nothing happens until the next minute.
     */
    fun syncAccountPlaylists() {
        val token = account.token ?: return
        // One at a time; a request during a sync runs right after it, so nothing asked for is lost.
        if (accountSyncBusy) { accountSyncAgain = true; return }
        accountSyncBusy = true; accountSyncAgain = false
        viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { account.deviceKey() } ?: return@launch
                val prof = reportProfiles()
                val sig = key.publicB64 + prof + profiles.managed
                if (sig != reported) {
                    val vis = if (profiles.list.any { it.remoteId.isNotEmpty() }) null else withContext(Dispatchers.IO) { runCatching { reportVisibility() }.getOrNull() }
                    val map = withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.report2(token, key.publicB64, prof, vis, accountApi) }
                    if (!profiles.managed || map.isNotEmpty()) {
                        // The account has these profiles now: remember which account profile each one is.
                        saveProfiles(profiles.copy(managed = true, list = profiles.list.map { p -> map[p.id]?.takeIf { p.remoteId.isEmpty() }?.let { p.copy(remoteId = it) } ?: p }))
                        account.profilesHash = ""
                    }
                    reported = key.publicB64 + reportProfiles() + profiles.managed
                }
                // #46 (Nov 28, 2026): a settings file on this TV couldn't be read at start: put the account's hidden
                // items back (the profiles are asked for even if unchanged).
                if (store.settingsRecovered) { store.settingsRecovered = false; restoreAccountHides = true }
                // Dec 16, 2026 (owner, Maven on the Google TV Streamer): once each time the app starts, the profiles are
                // asked for even if unchanged, so hidden items this TV lost are put back (see missingAccountHides).
                if (!profilesCheckedThisRun) { profilesCheckedThisRun = true; account.profilesHash = "" }
                // Until the one-time repair has run, ask for the profiles even if they haven't changed.
                val box = withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.inbox2(token, account.profilesHash.ifEmpty { null }?.takeIf { account.hidesRepaired && !restoreAccountHides }, accountApi) }
                box.profiles?.let { list ->
                    account.profilesJson = list.toString()
                    applyAccountProfiles(list)
                    account.profilesHash = box.profilesHash
                }
                box.share?.let { applyAccountShare(token, it, key) }
                var changed = false
                for (item in box.items) {
                    val problem = runCatching { applyAccountPlaylist(item, key) }.getOrElse { it.message ?: "Something went wrong on the device." }
                    trail("account playlist ${item.action}: " + (problem?.let { "failed" } ?: "done"))
                    if (problem == null) changed = true
                    // Say so on the TV too (the website lists it under Needs your attention).
                    else if (item.action != "remove") status = "Couldn't add ${item.name.ifBlank { "a playlist" }} from your account: ${problem.trimEnd('.')}. Details at avidviewer.app/playlists."
                    runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.ack(token, item, problem, accountApi) } }
                }
                // A playlist that just arrived: map the profiles' hidden categories onto it. Dec 17, 2026 (owner: Maven
                // added to the Fire TV Cube saw every category): also when the profiles came in the same check, as they
                // do when a profile is added to a TV; they were applied before the playlists were here.
                if (changed && account.profilesJson.isNotEmpty()) {
                    runCatching { applyAccountProfiles(org.json.JSONArray(account.profilesJson)) }
                }
                runCatching { mergeDuplicateAccountPlaylists() }
                if (box.managed) runCatching { sendDevicePlaylists(token, box.accountKey) }
                if (box.managed) runCatching { sendCatalogs(token) }
                if (box.managed) runCatching { syncHistory(token) }.onFailure { e ->
                    trail("history sync: failed")
                    val why = e.message.orEmpty()
                    if (why.isNotEmpty() && why != historyProblem) { historyProblem = why; status = "Couldn't share where you stopped with your account: $why" }
                }
                if (box.managed) runCatching { syncHides(token) }.onFailure { trail("hides sync: failed") }
                if (box.managed) runCatching { syncLists(token) }.onFailure { e ->
                    trail("lists sync: failed")
                    val why = e.message.orEmpty()
                    if (why.isNotEmpty() && why != listsProblem) { listsProblem = why; status = "Couldn't sync favorites and lists with your account: $why" }
                }
            } catch (_: Exception) {
                // Offline, or the site is busy: try again at the next check.
            } finally {
                accountSyncBusy = false
                if (accountSyncAgain) { accountSyncAgain = false; syncAccountPlaylists() }
            }
        }
    }

    private var accountShareJob: Job? = null

    /**
     * The network share entered on avidviewer.app/devices: takes, tries or forgets it, and tells the account how it went.
     * On its own, since a share that doesn't answer takes a while and the playlists shouldn't wait for it.
     */
    private fun applyAccountShare(token: String, item: com.avidviewer.tv.data.AccountApi.ShareItem, key: com.avidviewer.tv.data.DeviceKey.Pair) {
        // Dec 28, 2026: unlinked while the account was being asked. The share was just forgotten, and mustn't come back.
        if (account.token != token) return
        if (accountShareJob?.isActive == true) return // it's asked for again at the next check
        accountShareJob = viewModelScope.launch {
            val r: Result<Long?> = when (item.action) {
                "set" -> {
                    val o = item.payload?.let { p -> runCatching { withContext(Dispatchers.Default) { com.avidviewer.tv.data.DeviceKey.open(key, p) } }.getOrNull() }
                    if (o?.optString("kind") != "share" || o.optString("address").isBlank()) Result.failure(com.avidviewer.tv.data.Smb.Problem("this TV couldn't open what it was sent; send it again"))
                    else liveRewind.takeAccountShare(item.version, o.optString("address"), o.optString("user"), o.optString("password"))
                }
                "test" -> if (liveRewind.shareFromAccount) liveRewind.testAccountShare(item.version)
                    else Result.failure(com.avidviewer.tv.data.Smb.Problem("this TV doesn't have the share any more; send it again"))
                "remove" -> { liveRewind.forgetAccountShare(); Result.success(null) }
                else -> return@launch // something a newer website asks for
            }
            trail("account share ${item.action}: " + if (r.isSuccess) "done" else "failed")
            tellShare(token, item.version, r)
        }
    }
    private suspend fun tellShare(token: String, version: Long, r: Result<Long?>) {
        val problem = r.exceptionOrNull()?.let { com.avidviewer.tv.data.DriveTest.why(it) }
        runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.shareAck(token, version, problem, r.getOrNull()?.let { it shr 30 }, accountApi) } }
    }

    // ---------------- what each profile hides, to the account (Dec 7, 2026) ----------------
    // Before, a TV told the account what its profiles hide only once, when it was first linked; later hides stayed on the
    // TV, and the website's "What each profile sees" no longer matched it. Now a profile's hides in the account's
    // playlists go up once they've settled for [HIDES_SETTLE], so a session of hiding is sent once. The most recent
    // change wins: if the account changed after, the TV takes the account's instead.

    /** Hides changed on the TV wait this long after the first change before they're sent (between 20 and 21 minutes). */
    internal val HIDES_SETTLE = 20 * 60_000L

    /** [p]'s hides in the account's playlists on this device, in the form [Profile.acctHidden] uses ("g:", "c:", "v:"). */
    private fun hidesInAccountPlaylists(pr: Prefs, acctLocal: Set<String>): Set<String> {
        val out = HashSet<String>()
        pr.hiddenGroups.forEach { g -> if (g.contains('\u0001') && g.substringBefore('\u0001') in acctLocal) out += "g:$g" }
        pr.hiddenChannels.forEach { c -> if (c.contains(':') && c.substringBefore(':') in acctLocal) out += "c:$c" }
        pr.vodHiddenCats.forEach { v -> if (v.split('|').getOrNull(1) in acctLocal) out += "v:$v" }
        return out
    }

    /** [hides] (from [hidesInAccountPlaylists]) as the account's visibility for each of [pls] (empty ones too, so un-hiding all goes up). */
    private fun hidesDoc(hides: Set<String>, pls: List<Playlist>): org.json.JSONObject {
        val out = org.json.JSONObject()
        for (pl in pls) {
            val live = org.json.JSONArray(); val movie = org.json.JSONArray(); val series = org.json.JSONArray(); val ch = org.json.JSONArray()
            for (h in hides.sorted()) {
                val k = h.substring(2)
                when (h.take(2)) {
                    "g:" -> k.split('\u0001', limit = 2).takeIf { it.size == 2 && it[0] == pl.id }?.let { live.put(it[1]) }
                    "c:" -> if (k.substringBefore(':') == pl.id) ch.put(k.substringAfter(':'))
                    "v:" -> k.split('|', limit = 3).takeIf { it.size == 3 && it[1] == pl.id }?.let { if (it[0] == "series") series.put(it[2]) else movie.put(it[2]) }
                }
            }
            out.put(pl.remoteId, org.json.JSONObject().put("hidden", org.json.JSONObject().put("live", live).put("movie", movie).put("series", series)).put("channels", ch))
        }
        return out
    }

    /** Sends what profiles hid on this TV since the account last had it, once the changes have settled. */
    internal suspend fun syncHides(token: String, now: Long = System.currentTimeMillis()) {
        val changed = runCatching { org.json.JSONObject(account.hidesChanged) }.getOrDefault(org.json.JSONObject())
        if (changed.length() == 0) return
        val pending = changed.keys().asSequence().associateWith { changed.optLong(it) }
        if (pending.values.none { now - it >= HIDES_SETTLE }) return
        val acctPls = playlists.filter { it.remoteId.isNotEmpty() }
        val acctLocal = acctPls.map { it.id }.toSet()
        // Which of the account's playlists each account profile has (from the last profiles the account sent).
        val plsOf = HashMap<String, Set<String>>()
        runCatching { org.json.JSONArray(account.profilesJson) }.getOrNull()?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> plsOf[o.optString("id")] = ls(o.optJSONArray("playlists")).toSet() }
        }
        val send = org.json.JSONArray()
        val sentAt = HashMap<String, Long>() // account profile id → the change it carries
        val byRemote = HashMap<String, Profile>()
        val done = HashSet<String>() // local profile ids with nothing left to send
        for ((localId, at) in pending) {
            if (now - at < HIDES_SETTLE) continue
            val p = profiles.list.firstOrNull { it.id == localId }
            if (p == null || p.remoteId.isEmpty()) { done += localId; continue }
            val pr = if (p.id == profile.id) prefs else withContext(Dispatchers.IO) { store.loadPrefs(p.id) }
            val hides = withContext(Dispatchers.Default) { hidesInAccountPlaylists(pr, acctLocal) }
            // Hidden and un-hidden again, or the account already says the same: nothing to tell it.
            if (hides == p.acctHidden) { done += localId; continue }
            val mine = acctPls.filter { pl -> plsOf[p.remoteId]?.contains(pl.remoteId) ?: true }
            if (mine.isEmpty()) { done += localId; continue }
            send.put(org.json.JSONObject().put("id", p.remoteId).put("changedAt", at).put("playlists", withContext(Dispatchers.Default) { hidesDoc(hides, mine) }))
            sentAt[p.remoteId] = at; byRemote[p.remoteId] = p
        }
        val answer = if (send.length() == 0) emptyMap()
            else withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.visibility(token, org.json.JSONObject().put("profiles", send), accountApi) }
        var took = false
        for ((rid, applied) in answer) {
            val p = byRemote[rid] ?: continue
            done += p.id
            if (applied) { took = true; continue }
            // The account changed after: this TV takes the account's hides for its playlists (the TV's own playlists keep theirs).
            putAccountHides(p, p.acctHidden, p.acctHidden, acctLocal)
            trail("hides sync: the account's were newer")
        }
        // Forget what was sent (or had nothing to send), unless it changed again meanwhile.
        if (done.isNotEmpty()) {
            val cur = runCatching { org.json.JSONObject(account.hidesChanged) }.getOrDefault(org.json.JSONObject())
            done.forEach { id -> if (cur.optLong(id) == pending[id]) cur.remove(id) }
            account.hidesChanged = cur.toString()
        }
        if (took) {
            trail("hides sync: sent")
            // Ask for the profiles at the next check, so what the TV hides is the account's again (acctHidden).
            account.profilesHash = ""
        }
    }

    /** This device's profiles as the account sees them (the PIN only as its salted hash). */
    private fun reportProfiles(): org.json.JSONArray = org.json.JSONArray().apply {
        profiles.list.forEach { p ->
            put(org.json.JSONObject().put("id", p.id).put("name", p.name).put("kids", p.kids).put("parent", p.isParent)
                .put("color", p.color).put("pin", p.pinHash))
        }
    }

    /**
     * For the first report: what each profile hid (or, Kids, may see) in the playlists that came from the account, so the
     * account starts from what this device already does. Keyed by local profile id, then account playlist id.
     */
    private fun reportVisibility(): org.json.JSONObject {
        val acct = playlists.filter { it.remoteId.isNotEmpty() }.associateBy { it.id }
        val out = org.json.JSONObject()
        if (acct.isEmpty()) return out
        for (p in profiles.list) {
            val pr = if (p.id == profile.id) prefs else store.loadPrefs(p.id)
            val per = HashMap<String, org.json.JSONObject>()
            fun vis(pid: String) = per.getOrPut(acct.getValue(pid).remoteId) {
                org.json.JSONObject().put("hidden", org.json.JSONObject().put("live", org.json.JSONArray()).put("movie", org.json.JSONArray()).put("series", org.json.JSONArray()))
                    .put("allowed", org.json.JSONObject().put("live", org.json.JSONArray()).put("movie", org.json.JSONArray()).put("series", org.json.JSONArray()))
                    .put("channels", org.json.JSONArray())
            }
            fun liveId(id: String) = id.split('\u0001', limit = 2).takeIf { it.size == 2 && it[0] in acct }
            fun vodKey(k: String) = k.split('|', limit = 3).takeIf { it.size == 3 && it[1] in acct }
            for (g in pr.hiddenGroups) liveId(g)?.let { (pid, raw) -> vis(pid).getJSONObject("hidden").getJSONArray("live").put(raw) }
            for (c in pr.hiddenChannels) c.substringBefore(':').takeIf { it in acct && c.contains(':') }?.let { pid -> vis(pid).getJSONArray("channels").put(c.substringAfter(':')) }
            for (v in pr.vodHiddenCats) vodKey(v)?.let { (k, pid, cat) -> vis(pid).getJSONObject("hidden").getJSONArray(k).put(cat) }
            if (p.kids) {
                for (g in p.allowedGroups) liveId(g)?.let { (pid, raw) -> vis(pid).getJSONObject("allowed").getJSONArray("live").put(raw) }
                for (v in p.allowedVodCats) vodKey(v)?.let { (k, pid, cat) -> vis(pid).getJSONObject("allowed").getJSONArray(k).put(cat) }
            }
            if (per.isNotEmpty()) out.put(p.id, org.json.JSONObject().apply { per.forEach { (k, v) -> put(k, v) } })
        }
        return out
    }

    /**
     * The account's profiles for this device (1.15.0), in the account's order: they replace the device's own. A profile
     * the device already has keeps its favorites, lists and history; one taken off the device just isn't shown (its data
     * stays, in case it comes back). With none, the device goes back to one profile of its own and shows no profiles.
     */
    /** Set when a settings file couldn't be read at start, until the account's hidden items are put back. */
    private var restoreAccountHides = false
    /** The profiles were asked for in full once since the app started (Dec 16, 2026). */
    private var profilesCheckedThisRun = false

    /**
     * Dec 16, 2026 (owner): whether profile [p] on this TV is missing some of the account's hidden items ([hidden]) that
     * it believes it has. Only account hides came down as "already applied" were never put back, so a TV that lost them
     * (a new TV, settings reset) showed every category. Not while this TV has its own unsent changes for [p].
     */
    private fun missingAccountHides(p: Profile, hidden: Set<String>): Boolean {
        if (hidden.isEmpty() || p.acctHidden != hidden) return false
        val pending = runCatching { org.json.JSONObject(account.hidesChanged).has(p.id) }.getOrDefault(false)
        if (pending) return false
        val pr = if (p.id == profile.id) prefs else store.loadPrefs(p.id)
        return hidden.any { h ->
            when {
                h.startsWith("g:") -> h.substring(2) !in pr.hiddenGroups
                h.startsWith("c:") -> h.substring(2) !in pr.hiddenChannels
                h.startsWith("v:") -> h.substring(2) !in pr.vodHiddenCats
                else -> false
            }
        }
    }

    internal fun applyAccountProfiles(list: org.json.JSONArray) {
        val cur = profiles.list
        val acctPl = playlists.filter { it.remoteId.isNotEmpty() }
        val byRemote = acctPl.associateBy { it.remoteId }
        val acctLocal = acctPl.map { it.id }.toSet()
        if (list.length() == 0) {
            if (cur.none { it.remoteId.isNotEmpty() }) { if (!profiles.managed) saveProfiles(profiles.copy(managed = true)); return }
            val me = (cur.firstOrNull { it.isOwner } ?: Profile(Profile.OWNER, "Me", theme = com.avidviewer.tv.data.THEME_DEFAULT))
            clearAccountHides(me)
            val single = me.copy(remoteId = "", kids = false, parent = false, pinHash = "", acctHidden = emptySet(), allowedGroups = emptySet(), allowedVodCats = emptySet())
            val wasActive = profile.id
            saveProfiles(ProfileSet(listOf(single), single.id, profiles.startMode, managed = true))
            if (wasActive != single.id) openProfile(single.id) else { favDataTick++; applyProfileVodLimits() }
            return
        }
        // 1.17.2: once, every profile's hidden items in the account's playlists become exactly the account's (1.17.0–1.17.1
        // could write one profile's settings onto another during a sync; the account has each profile's own).
        val repair = !account.hidesRepaired
        val restore = restoreAccountHides
        val used = HashSet<String>()
        val out = ArrayList<Profile>()
        for (i in 0 until list.length()) {
            val a = list.getJSONObject(i)
            val rid = a.getString("id")
            val old = cur.firstOrNull { it.remoteId == rid }
                ?: cur.firstOrNull { it.isOwner && it.remoteId.isEmpty() && it.id !in used }
                ?: cur.firstOrNull { it.id == rid }
            val kids = a.optBoolean("kids")
            var p = (old ?: Profile(rid, "", theme = com.avidviewer.tv.data.THEME_DEFAULT)).copy(
                remoteId = rid, name = a.optString("name", "Profile"), kids = kids, parent = !kids && a.optBoolean("parent"),
                color = a.optInt("color", 0).coerceIn(0, com.avidviewer.tv.data.PROFILE_COLORS.lastIndex), pinHash = if (kids) "" else a.optString("pin"),
            )
            used += p.id
            // What it may see in each account playlist that's on this device.
            val vis = a.optJSONObject("visibility") ?: org.json.JSONObject()
            val hidden = HashSet<String>()
            val allowLive = HashSet<String>(); val allowVod = HashSet<String>()
            for (rk in vis.keys()) {
                val pl = byRemote[rk] ?: continue
                val v = vis.getJSONObject(rk)
                val h = v.optJSONObject("hidden"); val al = v.optJSONObject("allowed")
                fun arr(o: org.json.JSONObject?, k: String) = o?.optJSONArray(k)?.let { x -> List(x.length()) { x.getString(it) } } ?: emptyList()
                arr(h, "live").forEach { hidden += "g:" + hiddenId(pl.id, it) }
                listOf("movie", "series").forEach { k -> arr(h, k).forEach { hidden += "v:" + vodCatKey(k, pl.id, it) } }
                v.optJSONArray("channels")?.let { x -> for (j in 0 until x.length()) hidden += "c:" + pl.id + ":" + x.getString(j) }
                if (kids) {
                    arr(al, "live").forEach { allowLive += hiddenId(pl.id, it) }
                    listOf("movie", "series").forEach { k -> arr(al, k).forEach { allowVod += vodCatKey(k, pl.id, it) } }
                }
            }
            if (kids) {
                // Categories of the device's own playlists stay as they were; the account's playlists follow the account.
                p = p.copy(allowedGroups = p.allowedGroups.filterNot { it.substringBefore('\u0001') in acctLocal }.toSet() + allowLive,
                    allowedVodCats = p.allowedVodCats.filterNot { it.split('|').getOrNull(1) in acctLocal }.toSet() + allowVod)
            }
            // restore: every hide the account has is added again (the TV's own hides stay).
            val lost = missingAccountHides(p, hidden)
            if (lost) trail("profile ${p.name}: put back hidden items this TV had lost")
            if (repair || restore || lost || p.acctHidden != hidden) {
                // Lost ones: added again on top of what the TV has (nothing it hid itself is taken away).
                putAccountHides(p, if (lost) emptySet() else p.acctHidden, hidden, if (repair) acctLocal else null); p = p.copy(acctHidden = hidden)
            }
            out += p
        }
        val before = profile
        val active = out.firstOrNull { it.id == profiles.active }?.id
        val set = profiles.copy(list = out, active = active ?: out.first().id, managed = true)
        saveProfiles(set)
        if (repair) { account.hidesRepaired = true; trail("hidden items matched to the account") }
        if (restore) {
            restoreAccountHides = false
            trail("hidden items put back from the account")
            hidesRestored = true
            status = "Some settings on this TV couldn't be read after it was switched off. What each profile hides was put back from your account."
        }
        // Another profile's hidden items (or a Kids profile's categories) may have changed what the guide keeps.
        guideWantedChanged()
        val now = profile
        when {
            active == null -> { splashProfile = null; val l = set.launch(); openProfile(l.id); if (l.choose) askWhoIsWatching() }
            before.kids != now.kids || before.allowedVodCats != now.allowedVodCats || before.allowedGroups != now.allowedGroups -> { applyProfileVodLimits(); favDataTick++ }
            else -> favDataTick++
        }
    }

    /**
     * Replaces what the account hid before ([old]) with what it hides now ([new]) in [p]'s own hidden lists. With
     * [exact] (the account's playlists on this device), everything hidden in those playlists is replaced, not just the
     * account's earlier hides.
     */
    private fun putAccountHides(p: Profile, old: Set<String>, new: Set<String>, exact: Set<String>? = null) {
        fun part(set: Set<String>, k: String) = set.filter { it.startsWith(k) }.map { it.substring(2) }.toSet()
        fun inAcct(pid: String?) = exact != null && pid != null && pid in exact
        val f: (Prefs) -> Prefs = { pr ->
            pr.copy(hiddenGroups = pr.hiddenGroups.filterNot { it.contains('\u0001') && inAcct(it.substringBefore('\u0001')) }.toSet() - part(old, "g:") + part(new, "g:"),
                hiddenChannels = pr.hiddenChannels.filterNot { it.contains(':') && inAcct(it.substringBefore(':')) }.toSet() - part(old, "c:") + part(new, "c:"),
                vodHiddenCats = pr.vodHiddenCats.filterNot { inAcct(it.split('|').getOrNull(1)) }.toSet() - part(old, "v:") + part(new, "v:"))
        }
        // The account's own hides coming down are not a change made on this TV (see syncHides).
        if (p.id == profile.id) { val was = applyingAccount; applyingAccount = true; try { updatePrefs(f) } finally { applyingAccount = was } }
        else store.savePersonal(p.id, com.avidviewer.tv.data.personalOf(f(store.loadPrefs(p.id))))
    }
    private fun clearAccountHides(p: Profile) { if (p.acctHidden.isNotEmpty()) putAccountHides(p, p.acctHidden, emptySet()) }

    /**
     * Sends each account playlist's categories and channel names to the account (for choosing what profiles see on the
     * website) when they changed, or once a day. Names and counts only; never what's watched.
     */
    private suspend fun sendCatalogs(token: String) {
        val sent = runCatching { org.json.JSONObject(account.catalogSent) }.getOrDefault(org.json.JSONObject())
        val nowMs = System.currentTimeMillis()
        for (pl in playlists.filter { it.remoteId.isNotEmpty() && it.enabled }) {
            val (was, at) = sent.optString(pl.remoteId).split('@').let { it.getOrElse(0) { "" } to (it.getOrNull(1)?.toLongOrNull() ?: 0L) }
            // BUG-057: the catalog (every channel name, up to ~1.8 MB) was rebuilt and turned into text on the screen's
            // thread at every account check (each minute), long enough on a Fire TV for "not responding". Now it's only
            // rebuilt when the playlist's channels or movie/series catalog changed, or once a day, and always off it.
            val stamp = withContext(Dispatchers.IO) {
                runCatching { live.channelsSavedAt(pl.id) }.getOrDefault(0L).toString() + "/" + runCatching { catalog.savedAt(pl.id) }.getOrDefault(0L) + "/" + pl.liveOn + pl.vodOn
            }
            if (catalogStamp[pl.id] == stamp && nowMs - at < 24 * 60 * 60_000L) continue
            catalogBuilds++
            val built = withContext(Dispatchers.IO) { catalogOf(pl)?.let { b -> b to b.toString().hashCode().toString(16) } }
            catalogStamp[pl.id] = stamp
            val (body, sig) = built ?: continue
            if (was == sig && nowMs - at < 24 * 60 * 60_000L) continue
            withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.catalog(token, body, accountApi) }
            sent.put(pl.remoteId, "$sig@$nowMs")
            account.catalogSent = sent.toString()
        }
    }
    /** What each playlist's catalog was last built from (channels saved at, catalog version), so it isn't rebuilt each minute. */
    private val catalogStamp = HashMap<String, String>()
    /** How many times a catalog was built (tests: not at every account check). */
    internal var catalogBuilds = 0; private set

    /**
     * Tells the account every playlist on this device (1.15.1), when something changed: names, types and switches, and,
     * once the account has its own key, each login locked so only the owner's browser can open it (to add a TV's
     * playlist to the account, or keep a login the account doesn't have yet, without typing it).
     */
    private suspend fun sendDevicePlaylists(token: String, accountKey: String?) {
        // 1.35.0: a Plex playlist belongs to this TV only (the website can't add or change one), so it isn't sent.
        val playlists = playlists.filterNot { it.isPlex }
        val logins = playlists.joinToString("|") { listOf(it.id, it.server, it.username, it.password, it.m3uUrl, it.epgUrl).joinToString("\u0001") }
        val sig = (playlists.joinToString("|") { listOf(it.id, it.name, it.type, it.enabled, it.liveOn, it.vodOn, it.remoteId).joinToString(",") } +
            "#" + (accountKey ?: "") + "#" + logins.hashCode()).hashCode().toString(16)
        if (sig == account.playlistsSent) return
        val list = withContext(Dispatchers.Default) {
            org.json.JSONArray().apply {
                playlists.forEach { p ->
                    val o = org.json.JSONObject().put("id", p.id).put("name", p.name).put("type", p.type).put("enabled", p.enabled)
                        .put("live", p.liveOn).put("vod", p.vodOn).put("remoteId", p.remoteId)
                    if (accountKey != null) runCatching {
                        val epg = p.epgSources.firstOrNull { it.id == ACCOUNT_GUIDE }?.url ?: p.epgSources.firstOrNull()?.url ?: p.epgUrl
                        val login = org.json.JSONObject().put("name", p.name).put("type", p.type).put("server", p.server)
                            .put("username", p.username).put("password", p.password).put("m3uUrl", p.m3uUrl).put("epgUrl", epg)
                        o.put("sealed", com.avidviewer.tv.data.DeviceKey.seal(accountKey, login))
                    }
                    put(o)
                }
            }
        }
        withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.devicePlaylists(token, list, accountApi) }
        account.playlistsSent = sig
    }

    // ---------------- pick up where you left off (1.17.0) ----------------
    // Places in movies and episodes, episodes finished, My List and Discover settings follow the profile to every TV,
    // locked with the account's history key (data/History.kt). Live TV never leaves the TV. Matching: the same account
    // playlist exactly; otherwise movies by title and year, episodes by series, season and episode (decision 13).

    private var placeInfo: Map<String, com.avidviewer.tv.data.Store.PlaceInfo> = store.loadPlaceInfo()
    private val EPISODE_KEY = Regex(":(\\d+):(\\d+)$")
    private var historyProblem = ""

    /** "Stopped at 34:12 on Living room, today 8:40 PM" for a place another TV sent; null when it's this TV's own. */
    fun placeLine(key: String): String? {
        val info = placeInfo[key] ?: return null
        val tv = info.tv ?: return null
        val pos = resumeOf(key).takeIf { it > 0 } ?: return null
        return "Stopped at ${fmtClock(pos)} on $tv, ${whenText(info.at)}"
    }
    /** The latest episode of [series] another TV stopped in, with its line (for the series page). */
    fun seriesPlaceLine(series: VodItem): String? {
        val k = resume.keys.filter { it.startsWith(series.key + ":") }.maxByOrNull { placeInfo[it]?.at ?: 0 } ?: return null
        val m = EPISODE_KEY.find(k) ?: return null
        return placeLine(k)?.let { "S${m.groupValues[1]} E${m.groupValues[2]} · $it" }
    }
    /** For Continue watching: "from Living room" when the latest place for this title came from another TV. */
    fun continueFrom(item: VodItem): String? = if (item.kind == LIVE_KIND) liveOther?.let { o -> "from ${o.optString("tv", "another TV")} · " + clockText(o.optLong("at")) } else
        resume.keys.filter { it == item.key || it.startsWith(item.key + ":") }.maxByOrNull { placeInfo[it]?.at ?: 0 }
            ?.let { placeInfo[it]?.tv }?.let { "from $it" }
    private fun fmtClock(ms: Long): String {
        val s = ms / 1000; val h = s / 3600; val m = (s / 60) % 60; val ss = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }
    private fun whenText(t: Long): String {
        val cal = java.util.Calendar.getInstance(); val now = cal.get(java.util.Calendar.DAY_OF_YEAR)
        cal.timeInMillis = t
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(t))
        val d = now - cal.get(java.util.Calendar.DAY_OF_YEAR)
        return when { d == 0 -> "today $time"; d == 1 -> "yesterday $time"; else -> java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.US).format(java.util.Date(t)) }
    }
    private var seriesLatest: Map<String, com.avidviewer.tv.data.Store.SeriesLatest> = store.loadSeriesLatest()
    /**
     * A series has no episode left to watch when its newest known episode has been watched (Nov 22, 2026: a place
     * left part-way in an earlier episode no longer keeps it; that one was skipped or watched elsewhere).
     */
    private fun seriesFinished(series: String, byTitle: Map<String, Set<String>> = watchedByTitle()): Boolean {
        val latest = seriesLatest[series] ?: return false
        val k = "$series:${latest.season}:${latest.episode}"
        if (k in resume) return false
        // Dec 8, 2026 (owner): watched on any copy of the series (another language, quality or playlist) counts.
        return k in watched || seriesTitles[series]?.let { t -> "${latest.season}:${latest.episode}" in byTitle[t].orEmpty() } == true
    }

    // ---------------- one "watched" for every copy of a series (Dec 8, 2026, owner) ----------------
    /** Series copy key → its normalized title (Tmdb.normalize), learned from title pages, episodes played and the catalog. */
    private var seriesTitles: Map<String, String> = store.loadSeriesTitles()
    private fun noteSeriesTitle(series: VodItem) {
        val t = Tmdb.normalize(series.name).takeIf { it.isNotBlank() } ?: return
        if (seriesTitles[series.key] == t) return
        seriesTitles = seriesTitles + (series.key to t)
        store.saveSeriesTitles(seriesTitles)
        watchedTitlesMemo = null
    }
    /** Titles of series copies with watched episodes, places or My List entries that aren't known yet, read once in the background. */
    private var learningTitles = false
    private fun learnSeriesTitles() {
        if (learningTitles) return
        val want = ((watched + resume.keys).mapNotNull { seriesOf(it) } + prefs.myList.filter { it.kind == "series" }.map { it.key } + seriesLatest.keys)
            .distinct().filter { it !in seriesTitles }
        if (want.isEmpty()) return
        learningTitles = true
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { catalog.byKeys(want.take(500)) }.getOrDefault(emptyList()) }
            val add = found.filter { it.kind == "series" }.associate { it.key to Tmdb.normalize(it.name) }.filterValues { it.isNotBlank() }
            if (add.isNotEmpty()) { seriesTitles = seriesTitles + add; store.saveSeriesTitles(seriesTitles); watchedTitlesMemo = null; vodVersion++ }
            learningTitles = false
        }
    }
    private var watchedTitlesMemo: Pair<Int, Map<String, Set<String>>>? = null
    /** Normalized series title → the "season:episode" watched on any of its copies. */
    private fun watchedByTitle(): Map<String, Set<String>> {
        val stamp = watched.size * 31 + (watched.lastOrNull()?.hashCode() ?: 0)
        watchedTitlesMemo?.takeIf { it.first == stamp }?.let { return it.second }
        val m = HashMap<String, MutableSet<String>>()
        for (k in watched) {
            val s = seriesOf(k) ?: continue
            val t = seriesTitles[s] ?: continue
            m.getOrPut(t) { HashSet() }.add(k.substring(s.length + 1))
        }
        return m.also { watchedTitlesMemo = stamp to it }
    }
    /** An episode watched to the end on this copy of [series] or on any other copy of the same title. */
    fun isEpisodeWatched(series: VodItem, e: Episode): Boolean {
        val k = episodeKey(series, e)
        if (k in watched) return true
        val t = seriesTitles[series.key] ?: Tmdb.normalize(series.name)
        return "${seasonNum(e.season)}:${e.number}" in watchedByTitle()[t].orEmpty()
    }
    private fun seriesOf(k: String): String? = EPISODE_KEY.find(k)?.let { k.substring(0, it.range.first) }

    /**
     * Continue watching, newest first (1.17.1). Movies while they're part-way. A series stays until its latest
     * episode has been watched; a new episode or season puts it back (the time it was found counts as activity).
     * Menu › remove hides a title until something new happens to it.
     */
    private fun continueKeys(): List<String> {
        val act = HashMap<String, Long>()
        fun bump(k: String, t: Long) { act[k] = maxOf(act[k] ?: 0L, t) }
        // Movies (anything that isn't an episode) while they're part-way.
        for (k in resume.keys) if (seriesOf(k) == null) bump(k, placeInfo[k]?.at ?: 1L)
        // Series: the last time any of their episodes was watched or stopped...
        val seen = HashMap<String, Long>()
        for (k in resume.keys + watched) seriesOf(k)?.let { s -> seen[s] = maxOf(seen[s] ?: 1L, placeInfo[k]?.at ?: 1L) }
        // ...and, Nov 22, 2026 (owner), series in My List.
        for (m in prefs.myList) if (m.kind == "series") seen.putIfAbsent(m.key, 1L)
        val byTitle = watchedByTitle()
        if (seen.keys.any { it !in seriesTitles }) learnSeriesTitles()
        for ((s, t) in seen) {
            // Nov 22, 2026 (owner): gone once no episode is left to watch; back when a new one appears.
            if (seriesFinished(s, byTitle)) continue
            val latest = seriesLatest[s]
            // Nov 22, 2026 (owner): series sort by the release date of their newest episode, when the provider gives
            // one; otherwise by when they were last watched (or a new episode was found).
            bump(s, latest?.released?.takeIf { it > 0 } ?: maxOf(t, latest?.newAt ?: 0L))
        }
        return act.entries.filter { (k, t) -> (placeInfo["hide|$k"]?.at ?: 0L) < t }.sortedByDescending { it.value }.map { it.key }
    }

    // ---------------- live TV in pick up where you left off (1.18.0, design boards 23–24) ----------------
    /** The newest live channel this profile watched on another TV (from the account), for the live card. */
    private var liveOther: org.json.JSONObject? = null
    private var liveOtherFor: String? = null
    /** Channels the live card found in a playlist not loaded in memory, so they can be played. */
    private val liveCardChannels = HashMap<String, Channel>()

    private fun liveState(): org.json.JSONObject = store.loadLive(profile.id)
    private fun clockText(t: Long) = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(t))

    /**
     * Every 15 s: after 2 minutes on a live channel, the profile's last live channel is saved here and sent locked
     * with the next history sync: the playlist, the channel, its guide id, and when the program on now ends (a time,
     * never its name; the next one's end when under 10 minutes remain; 1 hour on when the channel has no guide).
     * One entry per profile, overwritten. Never for Kids profiles, or while history is paused.
     */
    internal fun noteLive(now: Long = System.currentTimeMillis()) {
        if (profile.kids || prefs.historyPaused || vodPlaying != null || !onScreen || !isStreaming()) return
        val key = currentKey ?: return
        if (watchKey != key || now - watchStart < LIVE_AFTER) return
        val c = channel(key) ?: return
        val st = liveState()
        val mine = st.optJSONObject("mine")
        val until = liveUntil(c, now)
        if (mine != null && mine.optString("key") == key && mine.optLong("until") == until && now - mine.optLong("at") < 10 * 60_000L) return
        val pl = playlists.firstOrNull { it.id == key.substringBefore(':') }
        val o = org.json.JSONObject().put("key", key).put("pl", pl?.remoteId ?: "").put("ch", key.substringAfter(':'))
            .put("name", c.name).put("epg", epgIdOf(c) ?: "").put("at", now).put("until", until)
        st.put("mine", o)
        // Recent: this channel first, watched here.
        putRecent(st, org.json.JSONObject().put("key", key).put("pl", pl?.remoteId ?: "").put("ch", key.substringAfter(':'))
            .put("name", c.name).put("epg", epgIdOf(c) ?: "").put("at", now).put("tv", accountTvName).put("dev", myDevice()), now)
        store.saveLive(st, profile.id)
        refreshRecent()
    }

    // ---------------- Recent (Nov 26, 2026) ----------------
    /** A channel in Recent: this TV's copy of it, where it was last watched and when. */
    data class RecentChannel(val key: String, val tv: String, val at: Long, val here: Boolean, val rid: String, val on: String? = null)

    /** The Recent list as shown, newest first (worked out in the background from live.json). */
    var recent by mutableStateOf<List<RecentChannel>>(emptyList()); private set
    private var recentJob: Job? = null

    /** Who this TV is in Recent entries: its account device id (names can be the same on two TVs), or "here" unlinked. */
    private fun myDevice() = account.deviceId.ifBlank { "here" }
    private fun recentId(o: org.json.JSONObject): String =
        o.optString("pl").takeIf { it.isNotBlank() }?.let { it + ":" + o.optString("ch") } ?: ("local:" + o.optString("key"))
    private fun isMine(o: org.json.JSONObject) = o.optString("dev").let { d -> if (d.isNotBlank()) d == myDevice() else o.optString("tv") == accountTvName }

    /**
     * Puts [e] first in the profile's Recent entries in [st] (an entry for the same channel is replaced) and keeps the
     * newest [RECENT_MAX]. Entries of this TV that fall off are marked gone, so the account forgets them too.
     */
    private fun putRecent(st: org.json.JSONObject, e: org.json.JSONObject, now: Long) {
        val rid = recentId(e)
        val old = st.optJSONArray("recent") ?: org.json.JSONArray()
        val list = ArrayList<org.json.JSONObject>()
        list.add(e)
        for (i in 0 until old.length()) old.optJSONObject(i)?.takeIf { recentId(it) != rid }?.let { list.add(it) }
        list.sortByDescending { it.optLong("at") }
        val gone = st.optJSONObject("recentGone") ?: org.json.JSONObject()
        list.drop(RECENT_MAX).forEach { if (isMine(it)) gone.put(recentId(it), now) }
        st.put("recent", org.json.JSONArray(list.take(RECENT_MAX)))
        st.put("recentGone", gone)
    }

    /** Works out [recent] again: each entry matched to this TV's copy of its channel (off the screen's thread). */
    fun refreshRecent() {
        if (profile.kids) { if (recent.isNotEmpty()) recent = emptyList(); return }
        val pid = profile.id
        recentJob?.cancel()
        recentJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                val a = store.loadLive(pid).optJSONArray("recent") ?: org.json.JSONArray()
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                    val c = runCatching {
                        o.optString("key").takeIf { it.isNotBlank() && isMine(o) }?.let { k -> live.channelsByKeys(listOf(k)).firstOrNull()?.takeIf { channelAllowed(it) } }
                            ?: liveMatch(o)
                    }.getOrNull() ?: return@mapNotNull null
                    c to o
                }
            }
            if (profile.id != pid) return@launch
            found.forEach { (c, _) -> liveCardChannels[c.key] = c }
            val t = System.currentTimeMillis()
            val now = withContext(Dispatchers.IO) { found.distinctBy { it.first.key }.map { (c, o) ->
                RecentChannel(c.key, o.optString("tv"), o.optLong("at"), isMine(o), recentId(o), runCatching { liveGuideNow(c, t).first?.title }.getOrNull()) } }
            if (now != recent) recent = now // the same list: nothing on screen redraws
        }
    }

    /** Under a channel in Recent: where and when it was last watched ("This TV · 8:40 PM", "Living room · Yesterday"). */
    fun recentNote(key: String): String {
        val r = recent.firstOrNull { it.key == key } ?: return ""
        val day = dayLabel(r.at)
        val time = if (day == "Today") clockText(r.at) else day + " " + clockText(r.at)
        return (if (r.here) "This TV" else r.tv.ifBlank { "Another TV" }) + " · " + time
    }

    /** Continue watching › Live TV › Menu › Clear Live TV history: every channel off, here and on the profile's other TVs. */
    fun clearRecent() {
        val st = liveState(); val now = System.currentTimeMillis()
        val a = st.optJSONArray("recent") ?: org.json.JSONArray()
        val gone = st.optJSONObject("recentGone") ?: org.json.JSONObject()
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { gone.put(recentId(it), now) }
        st.put("recent", org.json.JSONArray()); st.put("recentGone", gone)
        if (st.has("mine")) { st.remove("mine"); st.put("removedAt", now) }
        st.remove("other")
        store.saveLive(st, profile.id)
        recent = emptyList()
        status = "Cleared your Live TV history" + if (account.token != null) " on every TV." else "."
    }

    /** Menu › Remove from Recent: off the list here and, through the account, on the profile's other TVs. */
    fun removeRecent(key: String) {
        val r = recent.firstOrNull { it.key == key } ?: return
        val st = liveState()
        val a = st.optJSONArray("recent") ?: org.json.JSONArray()
        val keep = org.json.JSONArray(); val now = System.currentTimeMillis()
        val gone = st.optJSONObject("recentGone") ?: org.json.JSONObject()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (recentId(o) == r.rid) gone.put(r.rid, now) else keep.put(o)
        }
        st.put("recent", keep); st.put("recentGone", gone)
        // The last channel for older TVs' live card goes too, when it was this one.
        if (st.optJSONObject("mine")?.optString("key") == key) { st.remove("mine"); st.put("removedAt", now) }
        store.saveLive(st, profile.id)
        recent = recent.filter { it.key != key }
        status = "Removed from Continue watching" + if (account.token != null) " on every TV." else "."
    }

    private fun liveUntil(c: Channel, now: Long): Long {
        val (cur, next) = nowNext(c).let { (a, b) -> if (a != null) a to b else liveGuideNow(c, now) }
        val end = cur?.end ?: return now + 3600_000L
        return if (end - now < 10 * 60_000L) next?.end ?: end else end
    }

    /** What's on [c] at [now] and next, read from the saved guide (the channel's playlist may not be in memory). */
    private fun liveGuideNow(c: Channel, now: Long): Pair<Program?, Program?> {
        val id = epgIdOf(c) ?: return null to null
        val list = runCatching { live.guide(c.key.substringBefore(':'), listOf(id), now - 6 * 3600_000L, now + 12 * 3600_000L)[id] }.getOrNull().orEmpty().sortedBy { it.start }
        val i = list.indexOfFirst { now >= it.start && now < it.end }
        return if (i < 0) null to list.firstOrNull { it.start > now } else list[i] to list.getOrNull(i + 1)
    }

    /** Words providers add round a channel's name ("US|", "HD", "ᴿᴬᵂ 60fps"…) are ignored when names are matched. */
    private fun liveName(n: String): String = n.lowercase()
        .replace(LIVE_PREFIX_RX, "").replace(LIVE_SUPER_RX, " ").replace(LIVE_TAGS_RX, " ").replace(LIVE_NON_ALNUM_RX, "")
    private val LIVE_PREFIX_RX = Regex("^[a-z]{2,3}\\s*[|:\\-]\\s*")
    private val LIVE_SUPER_RX = Regex("[\\u1d00-\\u1dbf\\u2070-\\u209f\\u1d2c-\\u1d6a]+")
    private val LIVE_TAGS_RX = Regex("\\b(uhd|fhd|hd|sd|4k|8k|hevc|h265|raw|60fps|50fps|backup|vip)\\b")
    private val LIVE_NON_ALNUM_RX = Regex("[^a-z0-9]")

    /** This TV's copy of the channel in [o]: the same playlist and channel, else the same guide id, else the same name. */
    private fun liveMatch(o: org.json.JSONObject): Channel? {
        fun ok(c: Channel?) = c?.takeIf { channelAllowed(it) && it.key !in prefs.hiddenChannels && !isGroupHidden(it.key.substringBefore(':'), rawGroupOf(it)) }
        val pids = livePlaylists.map { it.id }
        playlists.firstOrNull { it.remoteId.isNotEmpty() && it.remoteId == o.optString("pl") && it.id in pids }?.let { p ->
            ok(runCatching { live.channelsByKeys(listOf(p.id + ":" + o.optString("ch"))) }.getOrNull()?.firstOrNull())?.let { return it }
        }
        val epg = o.optString("epg")
        if (epg.isNotBlank()) for (pid in pids) ok(runCatching { live.channelsWithEpg(pid, listOf(epg)) }.getOrNull()?.firstOrNull())?.let { return it }
        val want = liveName(o.optString("name")); if (want.length < 2) return null
        val word = o.optString("name").split(Regex("[^A-Za-z0-9]+")).filter { it.length >= 3 && it.uppercase() !in setOf("HD", "FHD", "UHD", "RAW", "FPS") }.maxByOrNull { it.length } ?: return null
        for (pid in pids) runCatching { live.searchChannels(pid, word, 200) }.getOrNull().orEmpty().firstOrNull { liveName(it.name) == want }?.let { c -> ok(c)?.let { return it } }
        return null
    }

    /** The live card for Continue watching, or null: from another TV, until the program ends, never for Kids. */
    private fun liveCard(now: Long = System.currentTimeMillis()): Pair<VodItem, Boolean>? {
        if (profile.kids || prefs.historyPaused || !account.linked) return null
        val st = liveState()
        val o = st.optJSONObject("other") ?: return null
        if (now >= o.optLong("until")) return null
        val c = liveMatch(o) ?: return null
        liveCardChannels[c.key] = c
        liveOther = o; liveOtherFor = c.key
        val on = liveGuideNow(c, now).first?.title
        val item = VodItem(LIVE_PREFIX + c.key, c.key.substringBefore(':'), LIVE_KIND, c.name, c.logo, "", category = on ?: "",
            added = o.optLong("at"))
        // If this TV's own last channel is newer, the card stays but comes second.
        val second = (st.optJSONObject("mine")?.optLong("at") ?: 0L) > o.optLong("at")
        return item to second
    }

    // Nov 26, 2026: live channels moved to the TV Guide's Recent list; Continue watching is movies and episodes again.
    private fun withLiveCard(list: List<VodItem>): List<VodItem> {
        if (!LIVE_CARD) return list
        val (card, second) = runCatching { liveCard() }.getOrNull() ?: return list
        return if (second && list.isNotEmpty()) listOf(list[0], card) + list.drop(1) else listOf(card) + list
    }

    /** OK on the live card: the channel, full screen, on this TV. */
    private fun watchLiveCard(item: VodItem) {
        val key = item.key.removePrefix(LIVE_PREFIX)
        trail("live card: watching")
        openFullScreen(key, PlayContext.GROUP)
    }

    /** Menu on the live card: off Continue watching here and, through the account, on every TV. */
    private fun removeLiveCard() {
        val st = liveState()
        st.remove("other"); st.remove("mine"); st.put("removedAt", System.currentTimeMillis())
        store.saveLive(st, profile.id)
        liveOther = null
        vodVersion++
        status = "Removed the live channel from Continue watching" + if (account.token != null) " on every TV." else "."
    }

    /** For tests: the live card's channel key and whether it comes second, or null. */
    internal fun liveCardForTests(): Pair<String, Boolean>? = liveCard()?.let { (it.first.key.removePrefix(LIVE_PREFIX)) to it.second }

    // ---------------- Continue watching on the main menu (Nov 26, 2026, design board 51) ----------------
    private val cwMemo = HashMap<String, BgMemo<List<VodItem>>>()

    /** Continue watching › Series or Movies ([kind] "series" or "movie"): newest first, one copy per title. */
    fun continueTitles(kind: String): List<VodItem> {
        val ks = continueKeys()
        return cwMemo.getOrPut(kind) { BgMemo(emptyList()) }.get(ks.joinToString("\u0001"), vodVersion, vodPids().joinToString(","), prefs.vodHiddenTitles.size, onScreen = { ks }, readyNow = { it.isEmpty() }) { keys ->
            val g = vodKindKey(kind); val at = keys.withIndex().associate { it.value to it.index }
            runCatching { catalog.byKeys(keys) }.getOrDefault(emptyList()).filter { Catalog.group(it.kind) == g && !isVodHidden(it) }
                .groupBy { Tmdb.normalize(it.name) }.values.map { same -> same.firstOrNull { watchedCopy(it.key) } ?: same.first() }
                .sortedBy { at[it.key] ?: Int.MAX_VALUE }
        }
    }

    /** Whether Continue watching has anything to show (the app opens on it then). */
    fun continueHasAny(): Boolean = recent.isNotEmpty() || continueKeys().isNotEmpty() ||
        (!profile.kids && (liveState().optJSONArray("recent")?.length() ?: 0) > 0)

    /** The app opened on Continue watching, so the guide's start-up preview waits until Live TV is opened. */
    private var previewDeferred = opensOnContinue()

    /** A title page opened from Continue watching: Back from it returns there. */
    var detailFrom: Screen? = null
    /** The tile in Continue watching to highlight again when coming back ("live:<key>" or a title's key). */
    var cwFocusKey by mutableStateOf<String?>(null)
    var cwFocusTick by mutableIntStateOf(0)
    /**
     * Nov 29, 2026 (owner): where the highlight goes when [cwFocusKey]'s tile has gone (every episode marked watched on
     * its page, or Remove): the tile after it in its row, else the one before, as when a channel is hidden or a title
     * leaves My List. Taken when the tile is left, since the row has changed by the time the highlight comes back.
     */
    var cwFocusNear: List<String> = emptyList()
    /**
     * Dec 8, 2026 (owner's video): the title of the tile came back from. Continue watching shows one copy per title,
     * the one last watched, so after watching another copy the tile is the same title under another key.
     */
    var cwFocusTitle: String? = null

    /** The tiles after and before [key] in its row of Continue watching (the next first). */
    fun cwNeighbours(key: String): List<String> {
        val rows = listOf(continueRecordings().map { "rec:" + it.id }, recent.map { "live:" + it.key }, continueTitles("series").map { it.key }, continueTitles("movie").map { it.key })
        val row = rows.firstOrNull { key in it } ?: return emptyList()
        val i = row.indexOf(key)
        return listOfNotNull(row.getOrNull(i + 1), row.getOrNull(i - 1))
    }

    /** Continue watching › Recordings: the ones not watched yet, those left part-way first. */
    fun continueRecordings(): List<com.avidviewer.tv.data.Recording> = if (!recordingShown) emptyList() else recordings.list.orEmpty()
        .filter { it.playable && it.state != com.avidviewer.tv.data.Recording.RECORDING && recordings.placeOf(profile.id, it.id) >= 0 }
        .sortedBy { if (recordings.placeOf(profile.id, it.id) > 0) 0 else 1 }.take(20)

    /** OK on a Live TV tile: the channel, full screen; Back comes back to Continue watching. */
    fun watchRecent(key: String) {
        cwFocusKey = "live:$key"; cwFocusNear = cwNeighbours("live:$key")
        val c = channel(key) ?: liveCardChannels[key] ?: run { status = "That channel isn't in your playlists on this TV."; return }
        trail("continue watching: live")
        // Dec 18, 2026 (owner: from Continue watching, Channel Up on a channel in My List went to the next channel of
        // its category): a channel in My List plays in My List, so Channel Up/Down goes through My List.
        if (isFavorite(c.key)) {
            ensureFavoriteData()
            val favs = favoriteChannels()
            val f = favs.firstOrNull { it.key == c.key } ?: favs.firstOrNull { x -> channelVersions[c.key]?.any { it.key == x.key } == true }
            openFullScreen(f?.key ?: c.key, PlayContext.FAVORITES)
        } else openFullScreen(c.key, PlayContext.GROUP)
        jumpedFrom = Screen.CONTINUE; lastHit = null
    }

    /** OK on a series or movie: its page, which opens where the profile left off; Back comes back here. */
    fun openFromContinue(v: VodItem) {
        cwFocusKey = v.key; cwFocusNear = cwNeighbours(v.key); cwFocusTitle = Tmdb.normalize(v.name)
        openVodDetail(v)
        detailFrom = Screen.CONTINUE
    }


    /** For tests: a place part-way through [key], saved now. */
    internal fun resumeForTests(key: String, ms: Long) {
        resume = resume + (key to ms); placeInfo = placeInfo + (key to com.avidviewer.tv.data.Store.PlaceInfo(ms * 3, System.currentTimeMillis()))
        vodVersion++
    }

    /** For tests: Continue watching's titles, newest first. */
    internal fun continueKeysForTests() = continueKeys()

    /** A series page loaded its episodes: remember the latest one, and move places saved under the provider's ids. */
    private fun noteSeriesEpisodes(series: VodItem, eps: List<Episode>) {
        noteSeriesTitle(series)
        val last = eps.maxWithOrNull(compareBy<Episode>({ seasonNum(it.season) }, { it.number })) ?: return
        val now = System.currentTimeMillis()
        val old = seriesLatest[series.key]
        val s = seasonNum(last.season); val e = last.number
        val newer = old != null && (s > old.season || (s == old.season && e > old.episode))
        val released = eps.maxOf { it.released }
        seriesLatest = seriesLatest + (series.key to com.avidviewer.tv.data.Store.SeriesLatest(s, e, now, if (newer) now else old?.newAt ?: 0L, released))
        store.saveSeriesLatest(seriesLatest)
        val rm = resume.toMutableMap(); val inf = placeInfo.toMutableMap(); var moved = false
        for (x in eps) {
            if (x.key.isBlank()) continue
            val nk = episodeKey(series, x)
            rm.remove(x.key)?.let { if (nk !in rm) rm[nk] = it; moved = true }
            if (watched.remove(x.key)) { watched.add(nk); moved = true }
            inf.remove(x.key)?.let { if (nk !in inf) inf[nk] = it; moved = true }
        }
        if (moved) { resume = rm; placeInfo = inf; store.saveResume(rm); store.saveWatched(watched); store.savePlaceInfo(inf) }
        if (moved || newer || released != (old?.released ?: 0L)) vodVersion++
    }

    /**
     * Series in Continue watching (or with finished episodes) whose latest episode hasn't been checked for 12 hours:
     * reads their episodes in the background, so a new episode or season puts them back. A few at a time.
     */
    private var checkingSeries = false
    fun checkSeriesForNewEpisodes(limit: Int = 20) {
        if (checkingSeries) return
        val now = System.currentTimeMillis()
        val keys = (watched.mapNotNull { seriesOf(it) } + resume.keys.mapNotNull { seriesOf(it) } + prefs.myList.filter { it.kind == "series" }.map { it.key }).distinct()
            .sortedBy { seriesLatest[it]?.checked ?: 0L } // the longest unchecked first
            .filter { now - (seriesLatest[it]?.checked ?: 0L) > 3 * 3600_000L }.take(limit)
        if (keys.isEmpty()) return
        checkingSeries = true
        viewModelScope.launch {
            try {
                val items = withContext(Dispatchers.IO) { runCatching { catalog.byKeys(keys) }.getOrDefault(emptyList()) }
                for (item in items) {
                    val p = playlists.firstOrNull { it.id == item.playlistId && !it.isM3u } ?: continue
                    val eps = withContext(Dispatchers.IO) { runCatching { episodesOf(p, item.seriesId ?: "") }.getOrNull() } ?: continue
                    noteSeriesEpisodes(item, eps)
                }
            } finally { checkingSeries = false }
        }
    }

    /** Menu on a poster in Continue watching: off the list here and, through the account, on every TV. */
    fun removeFromContinue(item: VodItem) {
        if (item.kind == LIVE_KIND) { removeLiveCard(); return }
        val gone = resume.keys.filter { it == item.key || it.startsWith(item.key + ":") }.toSet()
        resume = resume - gone; store.saveResume(resume)
        // A series also stays off until something new happens to it (a new place, or a new episode found).
        placeInfo = placeInfo - gone + if (item.kind == "series") mapOf("hide|${item.key}" to com.avidviewer.tv.data.Store.PlaceInfo(0, System.currentTimeMillis())) else emptyMap()
        store.savePlaceInfo(placeInfo)
        vodVersion++
        status = "Removed ${item.name} from Continue watching" + if (account.token != null) " on every TV." else "."
    }

    private fun notePlace(key: String, dur: Long) {
        placeInfo = placeInfo + (key to com.avidviewer.tv.data.Store.PlaceInfo(dur.coerceAtLeast(0), System.currentTimeMillis(), null))
        store.savePlaceInfo(placeInfo)
    }

    /** One local entry, as the account sees it (account playlist ids), or null if the title isn't known here. */
    private class LocalEntry(val key: String, val match: String, val v: org.json.JSONObject, val at: Long)

    private fun localEntries(resumeMap: Map<String, Long>, watchedSet: Set<String>, info: Map<String, com.avidviewer.tv.data.Store.PlaceInfo>): List<LocalEntry> {
        val hides = info.keys.filter { it.startsWith("hide|") }
        val keys = (resumeMap.keys + watchedSet).distinct().filter { EPISODE_KEY.find(it) != null || !Regex(":e\\d+$").containsMatchIn(it) } + hides
        val seriesKeys = (keys.mapNotNull { k -> EPISODE_KEY.find(k)?.let { k.substring(0, it.range.first) } } + hides.map { it.removePrefix("hide|") }).distinct()
        val known = runCatching { catalog.byKeys(keys.filter { EPISODE_KEY.find(it) == null } + seriesKeys) }.getOrDefault(emptyList()).associateBy { it.key }
        val remote = playlists.associate { it.id to it.remoteId }
        return keys.mapNotNull { k ->
            if (k.startsWith("hide|")) {
                val series = known[k.removePrefix("hide|")] ?: return@mapNotNull null
                val v = org.json.JSONObject().put("t", "h").put("series", series.name).put("tv", accountTvName.ifBlank { "A TV" })
                return@mapNotNull LocalEntry(k, "h|" + com.avidviewer.tv.data.Tmdb.normalize(series.name), v, info[k]?.at ?: 1L)
            }
            val m = EPISODE_KEY.find(k)
            val title = known[if (m != null) k.substring(0, m.range.first) else k] ?: return@mapNotNull null
            val pid = k.substringBefore(':'); val rest = k.substringAfter(':')
            val done = k in watchedSet && k !in resumeMap
            val pos = resumeMap[k] ?: 0L
            val i = info[k]
            val v = org.json.JSONObject().put("pos", if (done) 0 else pos).put("done", done).put("dur", i?.dur ?: 0)
                .put("tv", i?.tv ?: accountTvName.ifBlank { "A TV" }).put("id", rest)
            remote[pid]?.takeIf { it.isNotEmpty() }?.let { v.put("pl", it) }
            val match = if (m != null) {
                v.put("t", "e").put("series", title.name).put("s", m.groupValues[1].toInt()).put("e", m.groupValues[2].toInt())
                // The latest episode this TV knows of: lets the website tell a finished series from one with more to watch.
                seriesLatest[title.key]?.let { l -> v.put("lastS", l.season).put("lastE", l.episode) }
                com.avidviewer.tv.data.History.episodeMatch(title.name, m.groupValues[1], m.groupValues[2])
            } else {
                v.put("t", "m").put("title", title.name).put("year", title.year)
                com.avidviewer.tv.data.History.movieMatch(title.name, title.year)
            }
            LocalEntry(k, match, v, i?.at ?: 1L)
        }
    }

    /** Where an entry from the account is on this TV: the same account playlist, else by title. Null: not here. */
    private fun resolveEntry(v: org.json.JSONObject): String? {
        if (v.optString("t") == "h") {
            val pids = playlists.filter { it.vodOn }.map { it.id }
            val s = runCatching { catalog.findByName(vodKindKey("series"), com.avidviewer.tv.data.Tmdb.normalize(v.optString("series")), pids) }.getOrNull() ?: return null
            return "hide|${s.key}"
        }
        val local = playlists.firstOrNull { it.remoteId.isNotEmpty() && it.remoteId == v.optString("pl") }?.id
        if (local != null) {
            val k = "$local:" + v.optString("id")
            val base = EPISODE_KEY.find(k)?.let { k.substring(0, it.range.first) } ?: k
            if (runCatching { catalog.byKeys(listOf(base)) }.getOrDefault(emptyList()).isNotEmpty()) return k
        }
        val pids = playlists.filter { it.vodOn }.map { it.id }
        return if (v.optString("t") == "e") {
            val s = runCatching { catalog.findByName(vodKindKey("series"), com.avidviewer.tv.data.Tmdb.normalize(v.optString("series")), pids) }.getOrNull() ?: return null
            "${s.key}:${v.optInt("s")}:${v.optInt("e")}"
        } else {
            val year = v.optString("year")
            runCatching { catalog.findAllByName(vodKindKey("movie"), com.avidviewer.tv.data.Tmdb.normalize(v.optString("title")), pids, includeHidden = true, limit = 20) }
                .getOrDefault(emptyList()).firstOrNull { year.isBlank() || it.year.isBlank() || it.year.take(4) == year.take(4) }?.key
        }
    }

    /** My List and Discover settings, as the account sees them (no stream addresses). */
    private fun discoverDoc(p: Prefs, keep: org.json.JSONArray?): org.json.JSONObject {
        val remote = playlists.associate { it.id to it.remoteId }
        val list = org.json.JSONArray()
        p.myList.forEach { x ->
            val o = org.json.JSONObject().put("t", if (x.kind == "series") "series" else "movie").put("name", x.name).put("year", x.year)
                .put("id", x.key.substringAfter(':')).put("cat", x.category).put("rating", x.rating).put("poster", x.logo?.takeIf { !com.avidviewer.tv.data.Plex.isRef(it) } ?: "").put("added", x.added)
            remote[x.playlistId]?.takeIf { it.isNotEmpty() }?.let { o.put("pl", it) }
            list.put(o)
        }
        // Titles from the account this TV doesn't have stay in the account's list.
        if (keep != null) for (i in 0 until keep.length()) list.put(keep.getJSONObject(i))
        return org.json.JSONObject().put("myList", list)
            .put("services", org.json.JSONArray().apply { p.myServices.forEach { put(org.json.JSONObject().put("id", it.id).put("name", it.name).put("logo", it.logo ?: "")) } })
            .put("start", p.discoverStart).put("grownUps", p.discoverGrownUps).put("genres", p.genreSort)
    }

    /** A My List entry from the account, on this TV: the same account playlist's title, else by name and year. */
    private fun findListEntry(o: org.json.JSONObject): VodItem? {
        val series = o.optString("t") == "series"
        val local = playlists.firstOrNull { it.remoteId.isNotEmpty() && it.remoteId == o.optString("pl") }?.id
        return local?.let { runCatching { catalog.byKeys(listOf("$it:" + o.optString("id"))) }.getOrDefault(emptyList()).firstOrNull() }
            ?: runCatching { catalog.findAllByName(vodKindKey(if (series) "series" else "movie"), com.avidviewer.tv.data.Tmdb.normalize(o.optString("name")), playlists.filter { it.vodOn }.map { it.id }, includeHidden = true, limit = 20) }
                .getOrDefault(emptyList()).firstOrNull { val y = o.optString("year"); y.isBlank() || it.year.isBlank() || it.year.take(4) == y.take(4) }
    }

    /** The same title in every TV's My List, whichever playlist each TV has it from. */
    private fun listId(o: org.json.JSONObject): String =
        (if (o.optString("t") == "series") "s|" else "m|") + com.avidviewer.tv.data.Tmdb.normalize(o.optString("name")) + "|" + o.optString("year").take(4)

    /** What the account and this TV last agreed on (to tell this TV's own changes from other TVs'). */
    private fun discoverBase(doc: org.json.JSONObject): org.json.JSONObject {
        val l = doc.optJSONArray("myList") ?: org.json.JSONArray()
        val sv = doc.optJSONArray("services") ?: org.json.JSONArray()
        return org.json.JSONObject().put("ids", org.json.JSONArray().apply { for (i in 0 until l.length()) put(listId(l.getJSONObject(i))) })
            .put("services", org.json.JSONArray().apply { for (i in 0 until sv.length()) put(sv.getJSONObject(i).optInt("id")) })
            .put("start", doc.optString("start", "all")).put("grownUps", doc.optBoolean("grownUps", true)).put("genres", doc.optBoolean("genres", false))
    }

    /**
     * Nov 27, 2026: another TV (or the website) changed My List after this TV last had it, and this TV changed it too:
     * the account's [remote] list with this TV's own changes since [base] joined in: titles added here are added,
     * titles removed here are removed, everything the others did stays. Settings changed here win; the rest are theirs.
     * Before, the TV that saved last replaced the whole list, so a title added on one TV could vanish everywhere.
     */
    internal fun mergeDiscover(remote: org.json.JSONObject, mine: org.json.JSONObject, base: org.json.JSONObject?): org.json.JSONObject {
        val baseIds = base?.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        val ml = mine.optJSONArray("myList") ?: org.json.JSONArray()
        val mineIds = (0 until ml.length()).map { listId(ml.getJSONObject(it)) }.toSet()
        val removedHere = if (base == null) emptySet() else baseIds - mineIds
        val rl = remote.optJSONArray("myList") ?: org.json.JSONArray()
        val out = org.json.JSONArray(); val have = HashSet<String>()
        for (i in 0 until rl.length()) { val o = rl.getJSONObject(i); val id = listId(o); if (id !in removedHere && have.add(id)) out.put(o) }
        for (i in 0 until ml.length()) { val o = ml.getJSONObject(i); val id = listId(o); if (id !in baseIds && have.add(id)) out.put(o) }
        val doc = org.json.JSONObject(remote.toString()).put("myList", out)
        if (base != null) {
            val ms = mine.optJSONArray("services") ?: org.json.JSONArray()
            val mineSv = (0 until ms.length()).map { ms.getJSONObject(it).optInt("id") }
            val bs = base.optJSONArray("services") ?: org.json.JSONArray()
            if (mineSv.toSet() != (0 until bs.length()).map { bs.getInt(it) }.toSet()) doc.put("services", org.json.JSONArray(ms.toString()))
            if (mine.optString("start", "all") != base.optString("start", "all")) doc.put("start", mine.optString("start", "all"))
            if (mine.optBoolean("grownUps", true) != base.optBoolean("grownUps", true)) doc.put("grownUps", mine.optBoolean("grownUps", true))
            if (mine.optBoolean("genres", false) != base.optBoolean("genres", false)) doc.put("genres", mine.optBoolean("genres", false))
        }
        return doc
    }

    private fun withDiscoverDoc(p: Prefs, d: org.json.JSONObject): Pair<Prefs, org.json.JSONArray> {
        val keep = org.json.JSONArray()
        val list = ArrayList<VodItem>()
        val a = d.optJSONArray("myList") ?: org.json.JSONArray()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val found = findListEntry(o)
            if (found != null) list.add(found) else keep.put(o)
        }
        val sv = d.optJSONArray("services") ?: org.json.JSONArray()
        val services = (0 until sv.length()).map { sv.getJSONObject(it) }.map { WatchProvider(it.optInt("id"), it.optString("name"), it.optString("logo").ifBlank { null }) }
        return p.copy(myList = list.distinctBy { it.key }, myServices = services, discoverStart = d.optString("start", "all").ifBlank { "all" }, discoverGrownUps = d.optBoolean("grownUps", true), genreSort = d.optBoolean("genres", p.genreSort)) to keep
    }

    /**
     * Sends this TV's changes for every account profile on it and applies what other TVs and the website changed
     * (the most recent change wins). Runs with the account check while the TV is managed.
     */
    private suspend fun syncHistory(token: String) {
        // Kids profiles keep their places on each TV and have no Discover: nothing of theirs is sent (privacy).
        val acc = profiles.list.filter { it.remoteId.isNotEmpty() && !it.kids }
        if (acc.isEmpty()) return
        val H = account.historyKey
        val discSent = HashSet<String>()
        val body = org.json.JSONObject(); val arr = org.json.JSONArray(); body.put("profiles", arr)
        val states = HashMap<String, org.json.JSONObject>()
        val sent = HashMap<String, Map<String, String>>()
        val sentDisc = HashMap<String, String>()
        val builtDocs = HashMap<String, org.json.JSONObject>()
        val resolved = HashMap<String, List<VodItem>>()
        // BUG-057: off the screen's thread (an HMAC for every place, AES for each one sent).
        withContext(Dispatchers.Default) { for (p in acc) {
            val st = withContext(Dispatchers.IO) { store.loadHistorySync(p.id) }; states[p.id] = st
            val o = org.json.JSONObject().put("id", p.remoteId).put("since", st.optLong("since"))
            if (H != null) {
                val hk: ByteArray = H
                val cur = p.id == profile.id
                var pr = if (cur) prefs else withContext(Dispatchers.IO) { store.loadPrefs(p.id) }
                // Nov 27, 2026: titles from the account this TV couldn't find when the list arrived (its playlist
                // still loading, a title not there yet) are looked for again each time, so they show up in My List
                // here. Before, they stayed out of sight on this TV until another TV changed the list.
                val kept = st.optJSONArray("keep")
                if (kept != null && kept.length() > 0) {
                    val found = ArrayList<VodItem>(); val still = org.json.JSONArray()
                    withContext(Dispatchers.IO) { for (i in 0 until kept.length()) { val e = kept.getJSONObject(i); findListEntry(e)?.let { found.add(it) } ?: still.put(e) } }
                    if (found.isNotEmpty()) { pr = pr.copy(myList = (pr.myList + found).distinctBy { it.key }); st.put("keep", still); resolved[p.id] = found }
                }
                val rm = if (cur) resume else withContext(Dispatchers.IO) { store.loadResume(p.id) }
                val ws = if (cur) watched else withContext(Dispatchers.IO) { store.loadWatched(p.id) }
                val inf = if (cur) placeInfo else withContext(Dispatchers.IO) { store.loadPlaceInfo(p.id) }
                val items = st.optJSONObject("items") ?: org.json.JSONObject()
                val put = org.json.JSONArray(); val sigs = HashMap<String, String>()
                if (!pr.historyPaused) {
                    val local = withContext(Dispatchers.IO) { localEntries(rm, ws, inf) }
                    val seen = HashSet<String>()
                    for (e in local) {
                        val id = com.avidviewer.tv.data.History.itemId(hk, e.match); seen.add(id)
                        val sig = (e.v.optLong("pos") / 10_000).toString() + e.v.optBoolean("done") + e.v.optInt("lastS") + ":" + e.v.optInt("lastE") + (if (e.key.startsWith("hide|")) e.at.toString() else "")
                        sigs[id] = e.key + "\u0001" + sig
                        if (items.optJSONObject(id)?.optString("s") != sig) put.put(org.json.JSONObject().put("item", id).put("blob", com.avidviewer.tv.data.History.lock(hk, e.v)).put("at", e.at))
                    }
                    // 1.18.0: the profile's last live channel, one entry overwritten; Menu on the live card removes it everywhere.
                    val ls = withContext(Dispatchers.IO) { store.loadLive(p.id) }
                    val lid = com.avidviewer.tv.data.History.itemId(hk, LIVE_MATCH); seen.add(lid)
                    val mine = ls.optJSONObject("mine"); val gone = ls.optLong("removedAt")
                    if (mine != null && mine.optLong("at") > gone) {
                        val v = org.json.JSONObject().put("t", "l").put("pl", mine.optString("pl")).put("ch", mine.optString("ch"))
                            .put("name", mine.optString("name")).put("epg", mine.optString("epg")).put("until", mine.optLong("until"))
                            .put("tv", accountTvName.ifBlank { "A TV" })
                        val sig = "l" + mine.optLong("at") + ":" + mine.optLong("until")
                        sigs[lid] = LIVE_PREFIX + "\u0001" + sig
                        if (items.optJSONObject(lid)?.optString("s") != sig) put.put(org.json.JSONObject().put("item", lid).put("blob", com.avidviewer.tv.data.History.lock(hk, v)).put("at", mine.optLong("at")))
                    } else if (gone > 0) {
                        val sig = "x$gone"
                        sigs[lid] = LIVE_PREFIX + "\u0001" + sig
                        if (items.optJSONObject(lid)?.optString("s") != sig) put.put(org.json.JSONObject().put("item", lid).put("blob", org.json.JSONObject.NULL).put("at", gone))
                    }
                    // Nov 26, 2026: Recent: one entry per channel this TV watched last (the same channel on two TVs is one
                    // entry: the newest wins), and removals. Only the channel is sent, never what was on.
                    val ra = ls.optJSONArray("recent") ?: org.json.JSONArray()
                    for (i in 0 until ra.length()) {
                        val e = ra.optJSONObject(i) ?: continue
                        if (!isMine(e) || e.optString("pl").isBlank()) continue // a playlist only on this TV: nothing to share
                        val rid = recentId(e)
                        val id = com.avidviewer.tv.data.History.itemId(hk, RECENT_MATCH + rid); seen.add(id)
                        val v = org.json.JSONObject().put("t", "r").put("pl", e.optString("pl")).put("ch", e.optString("ch"))
                            .put("name", e.optString("name")).put("epg", e.optString("epg")).put("tv", accountTvName.ifBlank { "A TV" }).put("dev", myDevice())
                        val sig = "r" + e.optLong("at")
                        sigs[id] = LIVE_PREFIX + "r|" + rid + "\u0001" + sig
                        if (items.optJSONObject(id)?.optString("s") != sig) put.put(org.json.JSONObject().put("item", id).put("blob", com.avidviewer.tv.data.History.lock(hk, v)).put("at", e.optLong("at")))
                    }
                    val rg = ls.optJSONObject("recentGone") ?: org.json.JSONObject()
                    rg.keys().forEach { rid ->
                        if (rid.startsWith("local:")) return@forEach
                        val id = com.avidviewer.tv.data.History.itemId(hk, RECENT_MATCH + rid); seen.add(id)
                        val gat = rg.optLong(rid); val sig = "x$gat"
                        sigs[id] = LIVE_PREFIX + "r|" + rid + "\u0001" + sig
                        if (items.optJSONObject(id)?.optString("s") != sig) put.put(org.json.JSONObject().put("item", id).put("blob", org.json.JSONObject.NULL).put("at", gat))
                    }
                    // Removed here (Continue watching › Menu): removed everywhere.
                    items.keys().forEach { id -> val k = items.optJSONObject(id)?.optString("k").orEmpty(); if (id !in seen && k.isNotEmpty() && !k.startsWith("hide|") && !k.startsWith(LIVE_PREFIX) && k !in rm && k !in ws) put.put(org.json.JSONObject().put("item", id).put("blob", org.json.JSONObject.NULL).put("at", System.currentTimeMillis())) }
                }
                if (put.length() > 0) o.put("put", put)
                sent[p.id] = sigs
                val doc = discoverDoc(pr, st.optJSONArray("keep"))
                val dsig = doc.toString().hashCode().toString(16)
                sentDisc[p.id] = dsig; builtDocs[p.id] = doc
                // Dec 19, 2026 (owner: Evan's My List went from about 42 titles to 13): a My List that lost most of its
                // titles at once (5 or more, over half) without the viewer taking them out here isn't sent; the TV
                // takes the account's list back instead. The website can't check this itself (My List is locked).
                val lastN = st.optJSONObject("base")?.optJSONArray("ids")?.length() ?: -1
                val nowN = doc.optJSONArray("myList")?.length() ?: 0
                val dropped = lastN - nowN
                val bigLoss = lastN >= 0 && dropped >= 5 && dropped * 2 > lastN && (myListTakenOut[p.id] ?: 0) < dropped
                if (bigLoss && st.has("disc") && st.optString("disc") != dsig) {
                    playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "My List: not shared; it went from $lastN to $nowN titles at once without them being taken out here. The account's list is put back.")
                    st.put("discAt", 0L) // the account's list is applied below
                } else
                // base: when the account last gave this TV the list (its clock): it's only saved if nobody changed it since.
                if (st.has("disc") && st.optString("disc") != dsig) { o.put("discover", org.json.JSONObject().put("blob", com.avidviewer.tv.data.History.lock(hk, doc)).put("at", System.currentTimeMillis()).put("base", st.optLong("discAt"))); discSent.add(p.id) }
            }
            arr.put(o)
        } }
        val res = withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.history(token, body, accountApi) }
        if (H == null) {
            val sealed = res.key ?: return
            val k = withContext(Dispatchers.IO) { account.deviceKey() }?.let { dk -> runCatching { com.avidviewer.tv.data.DeviceKey.open(dk, sealed) }.getOrNull() }
            val got = k?.optString("historyKey")?.let { runCatching { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }.getOrNull() }
            if (got != null) { account.historyKey = got; trail("history key received"); accountSyncAgain = true } // send this TV's places next
            return
        }
        val HK: ByteArray = H
        syncSoundTimings(token) // Dec 18, 2026: Sound timing shared by the account's TVs
        syncGuideMatches(token) // Dec 20, 2026: Match guide… for all TVs
        // Dec 17, 2026 (#67): the account's TVs that don't have the key yet get it from this one, locked with their own
        // public key (as the website does with the passkey), so a new TV has My List, Discover and the TMDB key at once.
        if (res.needKey.length() > 0) runCatching {
            val seal = org.json.JSONArray()
            val inner = org.json.JSONObject().put("historyKey", android.util.Base64.encodeToString(HK, android.util.Base64.NO_WRAP))
            for (i in 0 until minOf(res.needKey.length(), 20)) {
                val d = res.needKey.optJSONObject(i) ?: continue
                runCatching { com.avidviewer.tv.data.DeviceKey.seal(d.optString("pubkey"), inner, com.avidviewer.tv.data.DeviceKey.INFO) }
                    .onSuccess { seal.put(org.json.JSONObject().put("deviceId", d.optString("id")).put("sealed", it)) }
            }
            if (seal.length() > 0) {
                withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.history(token, org.json.JSONObject().put("profiles", org.json.JSONArray()).put("seal", seal), accountApi) }
                trail("history key passed to ${seal.length()} new TV(s)")
            }
        }
        // The account's TMDB key.
        res.tmdb?.optString("blob")?.takeIf { it.isNotEmpty() }?.let { b ->
            val k = runCatching { com.avidviewer.tv.data.History.open(HK, b).optString("tmdb") }.getOrNull()
            if (!k.isNullOrBlank() && k != account.tmdbFromAccount) runCatching {
                val enc = Crypto.encrypt(k)
                applyingAccount = true; try { updatePrefs { it.copy(tmdbKeyEnc = enc) } } finally { applyingAccount = false }
                account.tmdbFromAccount = k
                discoverLists = emptyMap(); discoverLoadedAt.clear()
            }
        }
        val onMain = ArrayList<() -> Unit>()
        var liveChanged = false
        withContext(Dispatchers.IO) { for (i in 0 until res.profiles.length()) {
            val o = res.profiles.getJSONObject(i)
            val p = acc.firstOrNull { it.remoteId == o.optString("id") } ?: continue
            val st = states[p.id] ?: org.json.JSONObject()
            val items = st.optJSONObject("items") ?: org.json.JSONObject()
            // What was just sent is now known to the account.
            sent[p.id]?.forEach { (id, ks) -> items.put(id, org.json.JSONObject().put("k", ks.substringBefore('\u0001')).put("s", ks.substringAfter('\u0001'))) }
            val cur = p.id == profile.id
            val rm = (if (cur) resume else store.loadResume(p.id)).toMutableMap()
            val ws = LinkedHashSet(if (cur) watched else store.loadWatched(p.id))
            val inf = (if (cur) placeInfo else store.loadPlaceInfo(p.id)).toMutableMap()
            var changed = false
            if (o.optBoolean("enabled")) {
                val got = o.optJSONArray("items") ?: org.json.JSONArray()
                for (j in 0 until got.length()) {
                    val it = got.getJSONObject(j); val id = it.optString("item"); val at = it.optLong("at")
                    val rk = items.optJSONObject(id)?.optString("k").orEmpty()
                    if (it.isNull("blob") && rk.startsWith(LIVE_PREFIX + "r|")) {
                        // A Recent channel removed on another TV or on the website (or one that fell off its list).
                        val rid = rk.removePrefix(LIVE_PREFIX + "r|")
                        val ls = store.loadLive(p.id); val a = ls.optJSONArray("recent") ?: org.json.JSONArray()
                        val keep = org.json.JSONArray()
                        for (x in 0 until a.length()) a.optJSONObject(x)?.let { e -> if (recentId(e) == rid && e.optLong("at") <= at) liveChanged = true else keep.put(e) }
                        ls.put("recent", keep); store.saveLive(ls, p.id)
                        items.put(id, org.json.JSONObject().put("k", rk).put("s", "x$at"))
                        continue
                    }
                    if (it.isNull("blob") && items.optJSONObject(id)?.optString("k") == LIVE_PREFIX) {
                        // The live card was removed on another TV (or on the website).
                        val ls = store.loadLive(p.id)
                        if ((ls.optJSONObject("other")?.optLong("at") ?: 0L) <= at) { ls.remove("other"); store.saveLive(ls, p.id); liveChanged = true }
                        continue
                    }
                    if (it.isNull("blob")) {
                        val k = items.optJSONObject(id)?.optString("k")
                        if (!k.isNullOrEmpty() && (inf[k]?.at ?: 0) <= at) { rm.remove(k); inf.remove(k); changed = true }
                        items.put(id, org.json.JSONObject().put("x", true))
                        continue
                    }
                    val v = runCatching { com.avidviewer.tv.data.History.open(HK, it.optString("blob")) }.getOrNull() ?: continue
                    if (v.optString("t") == "r" || v.optString("t") == "l") {
                        // Recent: another TV's channel (older TVs send only their last one, as "l").
                        val e = org.json.JSONObject().put("pl", v.optString("pl")).put("ch", v.optString("ch")).put("name", v.optString("name"))
                            .put("epg", v.optString("epg")).put("at", at).put("tv", v.optString("tv")).put("dev", v.optString("dev"))
                        if (v.optString("t") == "r") items.put(id, org.json.JSONObject().put("k", LIVE_PREFIX + "r|" + recentId(e)).put("s", "r$at"))
                        if (!isMine(e) && e.optString("pl").isNotBlank()) {
                            val ls = store.loadLive(p.id); val a = ls.optJSONArray("recent") ?: org.json.JSONArray()
                            val known = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { recentId(it) == recentId(e) }
                            val goneAt = ls.optJSONObject("recentGone")?.optLong(recentId(e)) ?: 0L
                            if ((known == null || known.optLong("at") < at) && at > goneAt) { putRecent(ls, e, System.currentTimeMillis()); store.saveLive(ls, p.id); liveChanged = true }
                        }
                        if (v.optString("t") == "r") continue
                    }
                    if (v.optString("t") == "l") {
                        // Another TV's live channel: kept for the live card (this TV's own comes back too: ignored).
                        items.put(id, org.json.JSONObject().put("k", LIVE_PREFIX).put("s", "l" + at + ":" + v.optLong("until")))
                        val ls = store.loadLive(p.id)
                        if (v.optString("tv") != accountTvName && at > (ls.optJSONObject("other")?.optLong("at") ?: 0L) && at > ls.optLong("removedAt")) {
                            ls.put("other", org.json.JSONObject(v.toString()).put("at", at)); store.saveLive(ls, p.id); liveChanged = true
                        }
                        continue
                    }
                    val k = resolveEntry(v) ?: continue
                    if ((inf[k]?.at ?: 0) > at) continue // changed here since: this TV's is newer
                    val tvName = v.optString("tv").takeIf { n -> n.isNotBlank() && n != accountTvName }
                    if (k.startsWith("hide|")) Unit
                    else if (v.optBoolean("done")) { rm.remove(k); ws.remove(k); ws.add(k) } else { rm[k] = v.optLong("pos"); }
                    inf[k] = com.avidviewer.tv.data.Store.PlaceInfo(v.optLong("dur"), at, tvName)
                    items.put(id, org.json.JSONObject().put("k", k).put("s", (v.optLong("pos") / 10_000).toString() + v.optBoolean("done") + v.optInt("lastS") + ":" + v.optInt("lastE") + (if (k.startsWith("hide|")) at.toString() else "")))
                    changed = true
                }
                st.put("since", o.optLong("seq"))
            }
            if (changed) {
                store.saveResume(rm, p.id); store.saveWatched(ws, p.id); store.savePlaceInfo(inf, p.id)
                // Nov 17: decided when it's applied, not when it was read: the profile in use may have changed since.
                onMain.add { if (p.id == profile.id) { resume = rm; watched = ws; placeInfo = inf; vodVersion++ } }
            }
            st.put("items", items)
            // Discover settings and My List: the first time, the account's and this TV's join; after that each TV's
            // changes are joined into the account's list (Nov 27, 2026; before, the newer list replaced the other).
            val d = o.optJSONObject("discover")
            val first = !st.has("disc")
            resolved[p.id]?.let { found ->
                onMain.add {
                    if (p.id == profile.id) { applyingAccount = true; try { updatePrefs { it.copy(myList = (it.myList + found).distinctBy { x -> x.key }) } } finally { applyingAccount = false } }
                    else store.savePersonal(p.id, com.avidviewer.tv.data.personalOf(store.loadPrefs(p.id).let { it.copy(myList = (it.myList + found).distinctBy { x -> x.key }) }))
                }
            }
            fun applyDoc(doc: org.json.JSONObject) {
                val pr = if (cur) prefs else store.loadPrefs(p.id)
                val (np, keep) = withDiscoverDoc(pr, doc)
                // Nov 17 (Evan's TV showed Maven's categories): only the Discover fields change, on the profile the doc
                // is for, read when it's applied. Writing the whole settings read earlier put one profile's hidden
                // categories, favorites and My List on another when the profile in use changed during the sync.
                onMain.add {
                    if (p.id == profile.id) { applyingAccount = true; try { updatePrefs { withDiscoverDoc(it, doc).first } } finally { applyingAccount = false }; applyDiscoverStart() }
                    else store.savePersonal(p.id, com.avidviewer.tv.data.personalOf(withDiscoverDoc(store.loadPrefs(p.id), doc).first))
                }
                st.put("keep", keep)
                st.put("disc", if (first) "" else discoverDoc(np, keep).toString().hashCode().toString(16))
            }
            when {
                first -> {
                    if (d != null) runCatching { com.avidviewer.tv.data.History.open(HK, d.optString("blob")) }.getOrNull()?.let { doc ->
                        val mine = discoverDoc(if (cur) prefs else store.loadPrefs(p.id), null)
                        val l = doc.optJSONArray("myList") ?: org.json.JSONArray().also { doc.put("myList", it) }
                        val names = (0 until l.length()).map { n -> l.getJSONObject(n).optString("name").lowercase() }.toSet()
                        val ml = mine.optJSONArray("myList")!!
                        for (n in 0 until ml.length()) if (ml.getJSONObject(n).optString("name").lowercase() !in names) l.put(ml.getJSONObject(n))
                        val sv = doc.optJSONArray("services") ?: org.json.JSONArray().also { doc.put("services", it) }
                        val ids = (0 until sv.length()).map { n -> sv.getJSONObject(n).optInt("id") }.toSet()
                        val ms = mine.optJSONArray("services")!!
                        for (n in 0 until ms.length()) if (ms.getJSONObject(n).optInt("id") !in ids) sv.put(ms.getJSONObject(n))
                        applyDoc(doc)
                        st.put("discAt", d.optLong("at")).put("base", discoverBase(doc))
                    }
                    st.put("disc", "") // send the joined (or this TV's) next time
                }
                p.id in discSent && o.optString("discoverError").isNotEmpty() -> {
                    // Not saved (too long): said on the TV, tried again with the next change.
                    val why = o.optString("discoverError")
                    if (why != discoverProblem) { discoverProblem = why; status = "Couldn't share My List with your other TVs: $why" }
                }
                p.id in discSent && o.optBoolean("discoverOk", true) -> {
                    myListTakenOut.remove(p.id)
                    st.put("disc", sentDisc[p.id]).put("discAt", d?.optLong("at")?.takeIf { it > 0 } ?: System.currentTimeMillis())
                    builtDocs[p.id]?.let { st.put("base", discoverBase(it)) }
                    discoverProblem = ""
                }
                p.id in discSent -> {
                    // Another TV or the website changed it since this TV last had it: join this TV's changes into
                    // theirs, show that here, and send the joined list right away.
                    val remote = d?.let { runCatching { com.avidviewer.tv.data.History.open(HK, it.optString("blob")) }.getOrNull() }
                    val mine = builtDocs[p.id]
                    if (remote != null && mine != null) {
                        trail("my list: joined with a newer list")
                        applyDoc(mergeDiscover(remote, mine, st.optJSONObject("base")))
                        st.put("disc", "").put("discAt", d?.optLong("at") ?: 0L).put("base", discoverBase(remote))
                        accountSyncAgain = true
                    }
                }
                d != null && d.optLong("at") > st.optLong("discAt") ->
                    runCatching { com.avidviewer.tv.data.History.open(HK, d.optString("blob")) }.getOrNull()?.let { doc -> applyDoc(doc); st.put("discAt", d.optLong("at")).put("base", discoverBase(doc)) }
                !st.has("base") -> {
                    // Set up by an older version: what's on this TV is what the account has (nothing to send).
                    builtDocs[p.id]?.let { st.put("base", discoverBase(it)) }
                    d?.optLong("at")?.takeIf { it > 0 }?.let { st.put("discAt", it) }
                }
            }
            store.saveHistorySync(st, p.id)
        } }
        onMain.forEach { it() }
        if (liveChanged) { vodVersion++; refreshRecent() }
        historyProblem = ""
    }

    private var discoverProblem = ""

    /** Discover opens the way the profile chose (on your provider / my services / everything). */
    fun applyDiscoverStart() {
        onlyOnProvider = prefs.discoverStart == "provider"
        onlyMyServices = prefs.discoverStart == "services"
    }

    // ---------------- favorites, lists, order and names with the account (1.16.0) ----------------
    // Favorites and lists belong to a profile and follow it to every device; category and channel order and names
    // belong to a playlist. Either side can change them; the most recent change wins. The account uses its own
    // playlist ids in keys ("<account playlist>:<channel id>"); this device maps them to its own playlist ids.

    private var applyingAccount = false
    private var listsProblem = ""

    private fun lj(a: List<String>) = org.json.JSONArray().apply { a.forEach { put(it) } }
    private fun ls(a: org.json.JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
    private fun sigOf(o: org.json.JSONObject) = o.toString().hashCode().toString(16)

    /**
     * #70 (Dec 18, 2026): a profile's favorites once held keys this TV couldn't match to its playlists (13 in My List's
     * count, none in the list), and that list later replaced the account's. This notes, in the playback log, how many
     * favorites and list entries don't name one of this TV's playlists, and what they name instead: one of the account's
     * playlists (written in the account's terms) or nothing known. Only counts and kinds, never channel ids or names.
     * The first time a profile has any (and at most once a day after), the playback log is sent.
     */
    private val listsDiag by lazy { getApplication<android.app.Application>().getSharedPreferences("lists-check", 0) }
    private fun checkListKeys(pr: Prefs, toRemote: Map<String, String>, n: Int, of: Int, current: Boolean) {
        val here = playlists.map { it.id }.toSet()
        if (here.isEmpty()) return
        val keys = pr.favorites + pr.lists.flatMap { it.keys }
        val pids = keys.map { it.substringBefore(':') }.filter { it !in here }
        val inAccountTerms = pids.count { it in toRemote.values }
        val unknown = pids.size - inAccountTerms
        val tag = "p$n"
        if (pids.isEmpty()) { listsDiag.edit().putInt(tag, 0).apply(); return }
        val before = listsDiag.getInt(tag, 0)
        val now = System.currentTimeMillis()
        val firstTime = before == 0
        if (!firstTime && now - listsDiag.getLong("$tag-at", 0L) < 24 * 3_600_000L) return
        listsDiag.edit().putInt(tag, pids.size).putLong("$tag-at", now).apply()
        playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Lists check (#70), profile $n of $of${if (current) ", on screen" else ""}: " +
            "${keys.size} favorites and list entries; ${pids.size} don't name one of this TV's ${here.size} playlists " +
            "($inAccountTerms name one of the account's playlists, $unknown name none known)" +
            "; ${pr.favorites.size} favorites${if (firstTime) "; first seen now" else ""}.")
        sendPlaybackLog(auto = true)
    }

    /** [p]'s favorites and lists as the account sees them (account playlists only; others stay on this device). */
    private fun listsDocOf(p: Prefs, toRemote: Map<String, String>, accountDoc: org.json.JSONObject?): org.json.JSONObject {
        // Keys for account playlists this device doesn't have are kept as the account has them.
        val mine = toRemote.values.toSet()
        // Dec 18, 2026: a key already in the account's terms is sent as it is (it used to be dropped, which emptied a list).
        fun map(keys: List<String>) = keys.mapNotNull { k -> val pid = k.substringBefore(':'); toRemote[pid]?.let { it + ":" + k.substringAfter(':') } ?: k.takeIf { pid in mine } }
        fun keep(keys: List<String>) = keys.filter { it.substringBefore(':') !in mine }
        val accLists = accountDoc?.optJSONArray("lists")
        fun accKeys(id: String): List<String> { if (accLists == null) return emptyList(); for (i in 0 until accLists.length()) { val l = accLists.getJSONObject(i); if (l.optString("id") == id) return keep(ls(l.optJSONArray("keys"))) }; return emptyList() }
        return org.json.JSONObject()
            .put("favorites", lj(map(p.favorites) + keep(ls(accountDoc?.optJSONArray("favorites")))))
            .put("favSort", p.favSort)
            .put("lists", org.json.JSONArray().apply {
                p.lists.forEach { l -> put(org.json.JSONObject().put("id", l.id).put("name", l.name).put("hidden", l.hidden).put("sort", l.sort).put("keys", lj(map(l.keys) + accKeys(l.id)))) }
            })
    }

    /** [p] with the account's favorites and lists; this device's channels from playlists not in the account stay. */
    private fun withAccountLists(p: Prefs, doc: org.json.JSONObject, toLocal: Map<String, String>, toRemote: Map<String, String>): Prefs {
        fun map(keys: List<String>) = keys.mapNotNull { k -> toLocal[k.substringBefore(':')]?.let { it + ":" + k.substringAfter(':') } }
        // Dec 18, 2026: a key left in the account's terms is turned into this TV's (it showed in the count, not the list).
        fun localOnly(keys: List<String>) = keys.filter { it.substringBefore(':') !in toRemote && it.substringBefore(':') !in toLocal }
        val lists = doc.optJSONArray("lists") ?: org.json.JSONArray()
        val out = (0 until lists.length()).map { i ->
            val l = lists.getJSONObject(i); val id = l.optString("id")
            val old = p.lists.firstOrNull { it.id == id }
            ChannelList(id = id, name = l.optString("name"), hidden = l.optBoolean("hidden"), keys = (map(ls(l.optJSONArray("keys"))) + localOnly(old?.keys.orEmpty())).distinct(),
                sort = when (l.optString("sort")) { SORT_AZ -> SORT_AZ; SORT_MANUAL -> SORT_MANUAL; else -> old?.sort ?: SORT_MANUAL })
        } + p.lists.filter { o -> out0(lists).none { it == o.id } && o.keys.isNotEmpty() && o.keys.all { it.substringBefore(':') !in toRemote } }
        val fs = when (doc.optString("favSort")) { SORT_AZ -> SORT_AZ; SORT_MANUAL -> SORT_MANUAL; else -> p.favSort }
        return p.copy(favorites = (map(ls(doc.optJSONArray("favorites"))) + localOnly(p.favorites)).distinct(), lists = out, favSort = fs)
    }
    private fun out0(a: org.json.JSONArray) = (0 until a.length()).map { a.getJSONObject(it).optString("id") }

    /** One account playlist's live order and names, in the account's terms (channel ids without the playlist prefix). */
    private fun orderDocOf(p: Prefs, pl: Playlist, groups: Set<String>): org.json.JSONObject {
        val pre = pl.id + ":"
        return org.json.JSONObject()
            .put("groupOrder", lj(p.groupOrder.filter { it in groups }))
            .put("groupNames", org.json.JSONObject().apply { p.groupNames.filterKeys { it in groups }.toSortedMap().forEach { (k, v) -> put(k, v) } })
            .put("channelOrder", org.json.JSONObject().apply {
                p.channelOrder.filterKeys { it in groups }.toSortedMap().forEach { (g, keys) -> keys.filter { it.startsWith(pre) }.map { it.removePrefix(pre) }.takeIf { it.isNotEmpty() }?.let { put(g, lj(it)) } }
            })
            .put("channelNames", org.json.JSONObject().apply { p.channelNames.filterKeys { it.startsWith(pre) }.toSortedMap().forEach { (k, v) -> put(k.removePrefix(pre), v) } })
            .apply { p.channelSort[pl.id]?.let { put("channelSort", it) } }
    }

    private fun withAccountOrder(p: Prefs, doc: org.json.JSONObject, pl: Playlist, groups: Set<String>): Prefs {
        val pre = pl.id + ":"
        val order = ls(doc.optJSONArray("groupOrder")).filter { it in groups }
        val gn = doc.optJSONObject("groupNames") ?: org.json.JSONObject()
        val co = doc.optJSONObject("channelOrder") ?: org.json.JSONObject()
        val cn = doc.optJSONObject("channelNames") ?: org.json.JSONObject()
        val names = p.groupNames.filterKeys { it !in groups } + gn.keys().asSequence().filter { it in groups }.associateWith { gn.optString(it) }
        val chOrder = p.channelOrder.mapValues { (g, keys) -> if (g in groups) keys.filterNot { it.startsWith(pre) } else keys }.toMutableMap()
        co.keys().forEach { g -> if (g in groups) chOrder[g] = ls(co.optJSONArray(g)).map { pre + it } + chOrder[g].orEmpty() }
        val chNames = p.channelNames.filterKeys { !it.startsWith(pre) } + cn.keys().asSequence().associate { pre + it to cn.optString(it) }
        // This playlist's categories first in the account's order (the rest keep theirs); unlisted ones follow the provider.
        val groupOrder = if (order.isEmpty()) p.groupOrder.filter { it !in groups } else order + p.groupOrder.filter { it !in groups }
        val sort = doc.optString("channelSort").takeIf { it == SORT_PROVIDER || it == SORT_AZ || it == SORT_MANUAL }
        return p.copy(groupOrder = groupOrder, groupNames = names, channelOrder = chOrder.filterValues { it.isNotEmpty() }, channelNames = chNames,
            channelSort = if (sort == null) p.channelSort else p.channelSort + (pl.id to sort))
    }

    /** Sends this device's changes to favorites, lists, order and names, and applies the account's newer ones. */
    private suspend fun syncLists(token: String) {
        // BUG-057: the documents (every channel key of a playlist's order, each profile's lists) are built, compared and
        // read back off the screen's thread; only the writes to the profile's settings run on it.
        val acctPls = playlists.filter { it.remoteId.isNotEmpty() }
        val toRemote = acctPls.associate { it.id to it.remoteId }
        val toLocal = acctPls.associate { it.remoteId to it.id }
        val state = withContext(Dispatchers.Default) { runCatching { org.json.JSONObject(account.listsState) }.getOrDefault(org.json.JSONObject()) }
        val ps = state.optJSONObject("p") ?: org.json.JSONObject().also { state.put("p", it) }
        val os = state.optJSONObject("o") ?: org.json.JSONObject().also { state.put("o", it) }
        val changed = runCatching { org.json.JSONObject(account.listsChanged) }.getOrDefault(org.json.JSONObject())
        val body = org.json.JSONObject()
        val known = org.json.JSONObject(); val kp = org.json.JSONObject(); val ko = org.json.JSONObject()
        known.put("profiles", kp).put("playlists", ko); body.put("known", known)
        val accProfiles = profiles.list.filter { it.remoteId.isNotEmpty() }
        val sendP = org.json.JSONArray()
        for (p in accProfiles) {
            val st = ps.optJSONObject(p.remoteId)
            val pr = if (p.id == profile.id) prefs else withContext(Dispatchers.IO) { store.loadPrefs(p.id) }
            checkListKeys(pr, toRemote, accProfiles.indexOf(p) + 1, accProfiles.size, p.id == profile.id)
            val (doc, sig) = withContext(Dispatchers.Default) { listsDocOf(pr, toRemote, st?.optJSONObject("d")).let { it to sigOf(it) } }
            st?.optString("h")?.takeIf { it.isNotEmpty() }?.let { kp.put(p.remoteId, it) }
            if (st == null || st.optString("s") != sig) {
                // Dec 18, 2026 (owner: Evan's My List went down to 4 channels from one TV): a list that differs here
                // without a change made here (one recorded when the viewer changed it) is never newer than the account's.
                val at = changed.optLong(p.id, 0L).takeIf { it > 0 } ?: 1L
                sendP.put(org.json.JSONObject().put("id", p.remoteId).put("changedAt", at).put("data", doc))
            }
        }
        body.put("profiles", sendP)
        val groupsOf = HashMap<String, Set<String>>()
        val sendO = org.json.JSONArray()
        for (pl in acctPls) {
            val groups = withContext(Dispatchers.IO) { HashSet<String>().also { g -> runCatching { live.forEachChannel(pl.id) { _, _, grp, _ -> g.add(grp) } } } }
            if (groups.isEmpty()) continue
            groupsOf[pl.remoteId] = groups
            val st = os.optJSONObject(pl.remoteId)
            st?.optString("h")?.takeIf { it.isNotEmpty() }?.let { ko.put(pl.remoteId, it) }
            val snap = prefs
            val (doc, sig) = withContext(Dispatchers.Default) { orderDocOf(snap, pl, groups).let { it to sigOf(it) } }
            if (st == null || st.optString("s") != sig) {
                // Never changed here and never synced: only send it if there is something to say.
                val empty = doc.optJSONArray("groupOrder")!!.length() == 0 && doc.optJSONObject("groupNames")!!.length() == 0 && doc.optJSONObject("channelOrder")!!.length() == 0 && doc.optJSONObject("channelNames")!!.length() == 0 && !doc.has("channelSort")
                if (st == null && empty) { os.put(pl.remoteId, org.json.JSONObject().put("s", sig)); continue }
                val at = account.orderChangedAt.takeIf { it > 0 } ?: 1L
                sendO.put(org.json.JSONObject().put("id", pl.remoteId).put("changedAt", at).put("data", doc))
            }
        }
        body.put("playlists", sendO)
        val res = withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.listsSync(token, body, accountApi) }
        // What was sent is now this device's last-known version.
        withContext(Dispatchers.Default) {
            for (i in 0 until sendP.length()) { val o = sendP.getJSONObject(i); ps.put(o.getString("id"), (ps.optJSONObject(o.getString("id")) ?: org.json.JSONObject()).put("s", sigOf(o.getJSONObject("data")))) }
            for (i in 0 until sendO.length()) { val o = sendO.getJSONObject(i); os.put(o.getString("id"), (os.optJSONObject(o.getString("id")) ?: org.json.JSONObject()).put("s", sigOf(o.getJSONObject("data")))) }
        }
        // The account's versions this device doesn't have yet.
        var changedHere = false
        res.optJSONArray("profiles")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i); val id = o.optString("id"); val doc = o.optJSONObject("data") ?: continue
                val p = accProfiles.firstOrNull { it.remoteId == id } ?: continue
                // Read and written in one step for the profile [doc] is for (never another profile's settings).
                val next: Prefs
                if (p.id == profile.id) {
                    val snap = prefs
                    val made = withContext(Dispatchers.Default) { withAccountLists(snap, doc, toLocal, toRemote) }
                    // Worked out from the settings as they were; if they changed meanwhile, again from the new ones.
                    applyingAccount = true; try { updatePrefs { pr -> if (pr === snap) made else withAccountLists(pr, doc, toLocal, toRemote) } } finally { applyingAccount = false }; next = prefs
                } else { next = withContext(Dispatchers.IO) { withAccountLists(store.loadPrefs(p.id), doc, toLocal, toRemote).also { store.savePersonal(p.id, com.avidviewer.tv.data.personalOf(it)) } } }
                val sig = withContext(Dispatchers.Default) { sigOf(listsDocOf(next, toRemote, doc)) }
                ps.put(id, org.json.JSONObject().put("h", o.optString("hash")).put("d", doc).put("s", sig))
                changedHere = true
            }
        }
        res.optJSONArray("playlists")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i); val id = o.optString("id"); val doc = o.optJSONObject("data") ?: continue
                val pl = acctPls.firstOrNull { it.remoteId == id } ?: continue
                val groups = groupsOf[id] ?: continue
                val snap = prefs
                val made = withContext(Dispatchers.Default) { withAccountOrder(snap, doc, pl, groups) }
                applyingAccount = true; try { updatePrefs { pr -> if (pr === snap) made else withAccountOrder(pr, doc, pl, groups) } } finally { applyingAccount = false }
                val next = prefs
                val sig = withContext(Dispatchers.Default) { sigOf(orderDocOf(next, pl, groups)) }
                os.put(id, org.json.JSONObject().put("h", o.optString("hash")).put("s", sig))
                changedHere = true
            }
        }
        account.listsState = withContext(Dispatchers.Default) { state.toString() }
        if (changedHere) { trail("lists sync: applied the account's changes"); regroupLater(); favDataTick++ }
        listsProblem = ""
    }

    /** One playlist's categories, with each live category's channels (id after the playlist's prefix, and name). */
    private fun catalogOf(pl: Playlist): org.json.JSONObject? {
        val groups = LinkedHashMap<String, org.json.JSONArray>()
        if (pl.liveOn) live.forEachChannel(pl.id) { key, name, group, _ ->
            groups.getOrPut(group) { org.json.JSONArray() }.put(org.json.JSONArray().put(key.substringAfter(':')).put(name))
        }
        fun vod(k: String) = org.json.JSONArray().apply {
            if (pl.vodOn) runCatching { catalog.categories(k, listOf(pl.id), includeHidden = true) }.getOrDefault(emptyList())
                .forEach { (_, c, n) -> put(org.json.JSONArray().put(c).put(n)) }
        }
        val movie = vod("movie"); val series = vod("series")
        if (groups.isEmpty() && movie.length() == 0 && series.length() == 0) return null
        var withChannels = true
        while (true) {
            val liveA = org.json.JSONArray()
            groups.forEach { (g, ch) -> liveA.put(org.json.JSONObject().put("n", g).put("c", ch.length()).put("ch", if (withChannels) ch else org.json.JSONArray())) }
            val o = org.json.JSONObject().put("playlistId", pl.remoteId).put("live", liveA).put("movie", movie).put("series", series)
            // The website keeps up to about 1.9 MB: a very big playlist sends its categories without channel names.
            if (!withChannels || o.toString().length < 1_800_000) return o
            withChannels = false
        }
    }

    // ---------------- Watching now (1.15.0) ----------------
    /** When the current stream started (for "playing for 42 min" on the website). */
    private var playingSince = 0L
    private var playingReported = false
    /** The account stopped this stream from avidviewer.app ("This stream was stopped from your account"). */
    var streamStopped by mutableStateOf(false); private set
    private var stoppedKey: String? = null
    private var stoppedVod: VodItem? = null

    /** Something is playing (or about to): a channel, a preview, a movie or an episode. */
    // Dec 17, 2026 (owner: "In use on another device" found no other TV): a paused movie still holds the provider's
    // stream open, so it counts as playing too.
    private fun isStreaming(): Boolean = player.mediaItemCount > 0 && playerError == null &&
        player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED

    /** A stream just started: the account hears of it within a few seconds, not up to 15 s later. */
    private var reportSoonJob: Job? = null
    private fun reportPlayingSoon() {
        if (!account.linked) return
        reportSoonJob?.cancel()
        reportSoonJob = viewModelScope.launch { delay(3_000); runCatching { reportPlaying() } }
    }

    /** Every 15 s while linked: tells the account which playlist and profile are playing (never the channel or title). */
    internal suspend fun reportPlaying() {
        val token = account.token ?: return
        val on = isStreaming() && onScreen
        if (!on && !playingReported) { playingSince = 0L; return }
        val data = org.json.JSONObject().put("playing", on)
        if (on) {
            if (playingSince == 0L) playingSince = System.currentTimeMillis()
            val pid = vodPlaying?.playlistId ?: currentKey?.substringBefore(':')
            val pl = playlists.firstOrNull { it.id == pid }
            data.put("playlistId", pl?.remoteId ?: "").put("playlistName", pl?.name ?: "A playlist").put("startedAt", playingSince)
            if (profiles.multiple) data.put("profileId", profile.accountKey).put("profileName", profile.name)
        } else playingSince = 0L
        val stop = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.playing(token, data, accountApi) } }.getOrNull() ?: return
        playingReported = on
        if (stop && on) stopFromAccount()
    }

    /** The account asked this device to stop (Watching now › Stop stream). */
    private fun stopFromAccount() {
        trail("stream stopped from the account")
        stoppedKey = currentKey; stoppedVod = vodPlaying
        if (screen == Screen.PLAYER) closeFullScreen()
        player.stop()
        playingSince = 0L; playingReported = false
        streamStopped = true
    }
    /** "Back to the guide" on the stopped message. */
    fun dismissStopped() { streamStopped = false }
    /** "Watch again": starts the same stream again. */
    fun watchAgain() {
        streamStopped = false
        val v = stoppedVod
        if (v != null) { playVod(v); return }
        val c = channel(stoppedKey) ?: return
        start(c)
    }

    /** The same provider login: same type, and the same server and username, or the same M3U link. */
    private fun sameLogin(p: Playlist, login: org.json.JSONObject): Boolean {
        val type = login.optString("type", p.type)
        if (type != p.type) return false
        fun host(u: String) = u.trim().lowercase().removeSuffix("/").let { if ("://" in it) it else "http://$it" }
        return if (type == "m3u") login.optString("m3uUrl").trim().isNotEmpty() && login.optString("m3uUrl").trim() == p.m3uUrl.trim()
        else host(login.optString("server")) == host(p.server) && login.optString("username").trim() == p.username.trim() && p.username.isNotBlank()
    }
    private fun loginOf(p: Playlist) = org.json.JSONObject().put("type", p.type).put("server", p.server).put("username", p.username).put("m3uUrl", p.m3uUrl)

    /**
     * 1.15.2: a playlist from the account that was also typed on this device (two copies of one provider) becomes one:
     * the device's own copy, with its favorites and history, takes the account's place, and the account's copy goes.
     */
    private fun mergeDuplicateAccountPlaylists() {
        val pairs = playlists.filter { it.remoteId.isNotEmpty() }.mapNotNull { acct ->
            playlists.firstOrNull { it.remoteId.isEmpty() && it.id != acct.id && sameLogin(it, loginOf(acct)) }?.let { acct to it }
        }
        if (pairs.isEmpty()) return
        for ((acct, mine) in pairs) {
            trail("merged a duplicate account playlist")
            playlists = playlists.map { if (it.id == mine.id) it.copy(remoteId = acct.remoteId, profiles = acct.profiles) else it }
            savePlaylists()
            if (prefs.activePlaylist == acct.id) updatePrefs { it.copy(activePlaylist = mine.id) }
            // Dec 25, 2026 (#70): choices made on the copy that goes move to the one that stays, for every profile.
            with(com.avidviewer.tv.data.ChannelKeys) {
                applyingAccount = true
                try { updatePrefs { it.movedPlaylist(acct.id, mine.id) } } finally { applyingAccount = false }
                val others = profiles.list.map { it.id }.filter { it != profile.id }
                viewModelScope.launch(Dispatchers.IO) {
                    others.forEach { id -> runCatching { store.savePersonal(id, com.avidviewer.tv.data.personalOf(store.loadPrefs(id).movedPlaylist(acct.id, mine.id))) } }
                }
            }
            removePlaylist(acct.id)
            status = "${mine.name} was on this device twice; kept one copy."
        }
        account.playlistsSent = ""
        playlistSaved++
    }

    /** One instruction from the account; returns why it couldn't be done, or null. */
    private suspend fun applyAccountPlaylist(item: com.avidviewer.tv.data.AccountApi.InboxItem, key: com.avidviewer.tv.data.DeviceKey.Pair): String? {
        var existing = playlists.firstOrNull { it.remoteId == item.playlistId }
            // 1.15.1 "Add to account": a playlist added here becomes that account playlist, keeping everything.
            ?: item.localId?.let { lid -> playlists.firstOrNull { it.id == lid && it.remoteId.isEmpty() } }
        if (item.action == "remove") {
            existing?.let { removePlaylist(it.id) }
            return null
        }
        val login = item.payload?.let { env ->
            runCatching { withContext(Dispatchers.Default) { com.avidviewer.tv.data.DeviceKey.open(key, env) } }
                .getOrElse { return "This device couldn't open the login. Enter it again on the website." }
        }
        if (login == null && existing == null) return "The login is missing. Enter it again on the website."
        // 1.15.2: the same playlist typed on this device before becomes the account's one, instead of a second copy.
        if (existing == null && login != null) existing = playlists.firstOrNull { it.remoteId.isEmpty() && sameLogin(it, login) }
        var p = (existing ?: Playlist(id = UUID.randomUUID().toString().take(8), name = item.name, type = item.type))
            .copy(name = item.name.ifBlank { existing?.name ?: "My provider" }, profiles = item.profiles, remoteId = item.playlistId)
        if (login != null) {
            val epg = login.optString("epgUrl").trim()
            val others = p.epgSources.filterNot { it.id == ACCOUNT_GUIDE }
            p = p.copy(
                type = login.optString("type", item.type), server = login.optString("server").trim(), username = login.optString("username").trim(),
                password = login.optString("password"), m3uUrl = login.optString("m3uUrl").trim(),
                epgSources = if (epg.isBlank()) others else listOf(EpgSource(ACCOUNT_GUIDE, "Guide address", epg)) + others,
            )
            val problem = withContext(Dispatchers.IO) {
                if (p.isXtream) Xtream.checkLogin(p) else if (p.m3uUrl.isBlank()) "No playlist link." else null
            }
            if (problem != null) return problem
        }
        val first = playlists.isEmpty()
        if (existing == null) p = withOldId(p)
        playlists = if (existing == null) playlists + p else playlists.map { if (it.id == p.id) p else it }
        savePlaylists()
        playlistSaved++
        when {
            existing == null && first -> {
                updatePrefs { it.copy(activePlaylist = p.id) }
                showWelcome = false
                status = "Added ${p.name} from your account."
                loadActive(refresh = true)
            }
            existing == null -> { status = "Added ${p.name} from your account."; syncAllPlaylists(force = false) }
            login != null -> refreshPlaylist(p.id)
            else -> if (!p.visibleTo(profile) || existing.profiles != p.profiles) { resetVod(); reloadAfterActiveChange() }
        }
        return null
    }

    // ---------------- burn-in guard (1.14.0) ----------------
    /** How long the menus may stay on screen over a playing preview with no button pressed. */
    internal var idleFullScreenMs = 5 * 60_000L
    private var idleFrom = android.os.SystemClock.uptimeMillis()
    /** Counts from now (the app came back on screen), not from a button pressed before it left. */
    fun resetIdle() { idleFrom = android.os.SystemClock.uptimeMillis(); onScreen = true }
    /** The app is on screen (between onStart and onStop). */
    var onScreen = true; private set

    /**
     * Owner request (Nov 16): with a channel playing in a preview and the menus on screen, 5 minutes without a button
     * press goes to full screen, so still menus don't burn into the screen. Back returns to where the viewer was.
     */
    internal fun idleToFullScreen(nowUptime: Long = android.os.SystemClock.uptimeMillis()) {
        if (screen == Screen.PLAYER || showWelcome || vodPlaying != null) return
        val key = currentKey ?: return
        if (player.mediaItemCount == 0 || !player.playWhenReady || playerError != null) return
        if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return
        if (nowUptime - maxOf(lastKeyAt, idleFrom) < idleFullScreenMs) return
        trail("menus idle: full screen")
        openFullScreen(key, if (screen == Screen.SPORTS) PlayContext.SPORTS else PlayContext.GROUP)
    }

    // ---------------- Still watching? and HDMI (Dec 20, 2026) ----------------
    /**
     * Owner (Dec 20): the Bedroom TV kept a channel playing for hours with the TV turned off, because the app keeps
     * the Fire TV awake while video plays. After [stillWatchingMs] with no button pressed, "Still watching?" asks;
     * no answer within [stillWatchingAnswerMs] stops playback and goes to Continue watching. Settings › Playback can
     * turn it off. The TV's HDMI connection going away stops playback straight away ([hdmiChanged]).
     */
    internal var stillWatchingMs = 4 * 60 * 60_000L
    internal var stillWatchingAnswerMs = 60_000L
    /** "4 hours" (or "5 minutes" in a test build), for messages and Settings. */
    val stillWatchingWait: String get() = if (stillWatchingMs >= 3_600_000L) "${stillWatchingMs / 3_600_000} hours" else "${stillWatchingMs / 60_000} minutes"
    /** When "Still watching?" was put on screen (uptime), or null when it isn't showing. */
    var stillWatchingAsked by mutableStateOf<Long?>(null); private set
    /** Why playback was stopped by this check, shown once when someone comes back ("" = nothing to show). */
    var stoppedUnwatched by mutableStateOf(""); private set
    /** After a stop with nobody watching, the Fire TV may sleep again (MainActivity lets go of keep-screen-on). */
    var mayLetTvSleep by mutableStateOf(false); private set

    internal fun checkStillWatching(nowUptime: Long = android.os.SystemClock.uptimeMillis()) {
        val asked = stillWatchingAsked
        if (asked != null) {
            if (!isStreaming()) { stillWatchingAsked = null; return }
            if (nowUptime - asked >= stillWatchingAnswerMs) {
                stillWatchingAsked = null
                playback.stoppedNobodyWatching()
                stopNobodyWatching("Playback stopped because no button was pressed for $stillWatchingWait and nobody answered \"Still watching?\".")
            }
            return
        }
        if (!prefs.stillWatchingCheck || !onScreen || !isStreaming() || !player.playWhenReady) return
        if (nowUptime - maxOf(lastKeyAt, idleFrom) < stillWatchingMs) return
        trail("still watching? asked")
        playback.askedStillWatching(stillWatchingWait)
        stillWatchingAsked = nowUptime
    }

    /** A button was pressed while "Still watching?" was showing: keep playing. */
    fun keepWatching() {
        if (stillWatchingAsked == null) return
        stillWatchingAsked = null
        lastKeyAt = android.os.SystemClock.uptimeMillis() // the key was used up before the screens saw it
        playback.keptWatching()
    }

    /** A button was pressed: the Fire TV is in use, so it stays awake again. */
    fun pressedAKey() { if (mayLetTvSleep) mayLetTvSleep = false }

    fun dismissStoppedUnwatched() { stoppedUnwatched = "" }

    private var hdmiOffJob: Job? = null
    /**
     * The TV's HDMI connection changed (MainActivity, from the TV's HDMI audio plug broadcast). Gone for 3 s while
     * something plays (a brief drop when a receiver switches inputs doesn't count): playback stops.
     */
    fun hdmiChanged(connected: Boolean) {
        hdmiOffJob?.cancel(); hdmiOffJob = null
        if (connected) return
        trail("hdmi disconnected")
        hdmiOffJob = viewModelScope.launch {
            delay(3_000)
            if (!isStreaming()) return@launch
            playback.stoppedTvDisconnected()
            stopNobodyWatching("Playback stopped because the TV was turned off or switched to another input.")
        }
    }

    private fun stopNobodyWatching(why: String) {
        trail("stopped: nobody watching")
        stillWatchingAsked = null
        osd = null; avPanel = false
        playback.finished()
        if (vodPlaying != null) saveResumePoint()
        recordWatch()
        player.stop(); player.clearMediaItems()
        vodPlaying = null; playerError = null; jumpedFrom = null
        navSelect(Screen.CONTINUE)
        previewDeferred = currentKey != null
        stoppedUnwatched = why
        mayLetTvSleep = true
    }

    fun closeFullScreen() {
        osd = null
        avPanel = false
        if (vodPlaying != null) {
            saveResumePoint()
            val recorded = vodPlaying?.takeIf { it.kind == Recordings.KIND }?.key
            player.stop()
            player.clearMediaItems()
            vodPlaying = null
            screen = lastScreen
            if (recorded != null) {
                if (screen == Screen.CONTINUE) { cwFocusKey = recorded; cwFocusTick++ } else { recordings.focusId = recorded.removePrefix("rec:"); recordings.focusTick++ }
            }
            if (jumpedFrom != null) { jumpedFrom = null; navFocusKey = lastHit }
            return
        }
        // Opened from Search: Back goes back to the results, on the result that was chosen (NAV-12).
        val from = jumpedFrom
        if (from != null) {
            jumpedFrom = null
            screen = from; navMode = NavMode.COLLAPSED
            if (from == Screen.CONTINUE) { cwFocusTick++; return }
            navFocusKey = lastHit
            return
        }
        if (playContext == PlayContext.GROUP) {
            // Back from live TV: the guide, on this channel's category, with the channel focused.
            if (!isListGroup(selectedGroup)) channel(currentKey)?.let { selectedGroup = it.group }
            screen = Screen.GUIDE
            navMode = NavMode.GROUPS
            guideFocusTick++
        } else {
            if (playContext == PlayContext.SPORTS && lastScreen == Screen.SPORTS) {
                // Back from a game: Sports, with the game (and the channel playing) highlighted again.
                sportsPlayGame?.let { selectedGame = it }
                sportsReturnPending = true
            }
            screen = lastScreen
        }
    }

    // ---------------- Discover (TMDB) ----------------
    fun tmdbKey(): String = tmdbKeyForTests ?: if (prefs.tmdbKeyEnc.isBlank()) "" else Crypto.decrypt(prefs.tmdbKeyEnc)
    /** Tests: a TMDB key without the device's key store. */
    internal var tmdbKeyForTests: String? = null
    /** For the screenshot test: a Discover tab's titles (made-up sample titles). */
    internal fun setDiscoverForTests(tab: String, titles: List<Title>) { discoverLists = discoverLists + (tab to titles); discoverLoadedAt[tab] = System.currentTimeMillis() }

    /** Country for release dates and streaming services, from the postal code (US by default). */
    fun region(): String = if (Regex("^[A-Za-z]\\d").containsMatchIn(prefs.postalCode)) "CA" else "US"

    fun setTmdbKey(key: String) {
        val k = key.trim()
        viewModelScope.launch {
            if (k.isEmpty()) { updatePrefs { it.copy(tmdbKeyEnc = "") }; tmdbStatus = "Key removed."; return@launch }
            tmdbStatus = "Checking the key…"
            val ok = runCatching { withContext(Dispatchers.IO) { Tmdb.trending(k) } }
            ok.onSuccess {
                updatePrefs { p -> p.copy(tmdbKeyEnc = Crypto.encrypt(k)) }
                tmdbStatus = "Key saved. Discover is ready."
                discoverLists = emptyMap(); discoverLoadedAt.clear()
                loadServices()
            }.onFailure { tmdbStatus = "That key didn't work: ${it.message}" }
        }
    }

    fun loadServices() {
        val key = tmdbKey(); if (key.isBlank()) return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { Tmdb.services(key, region()) } }.onSuccess { availableServices = it }
        }
    }

    fun toggleService(s: WatchProvider) {
        updatePrefs { p -> p.copy(myServices = if (p.myServices.any { it.id == s.id }) p.myServices.filterNot { it.id == s.id } else p.myServices + s) }
        discoverLoadedAt.remove("new")
    }

    fun openDiscover() {
        screen = Screen.DISCOVER
        loadDiscover(discoverTab)
    }

    fun chooseDiscoverTab(t: String) {
        discoverTab = t
        loadDiscover(t)
    }

    fun loadDiscover(tab: String, force: Boolean = false) {
        val key = tmdbKey()
        if (key.isBlank()) { discoverError = null; return }
        val fresh = System.currentTimeMillis() - (discoverLoadedAt[tab] ?: 0L) < 6 * 3600 * 1000L
        if (!force && fresh && discoverLists[tab] != null) return
        viewModelScope.launch {
            discoverLoading = true; discoverError = null; discoverNote = null
            val region = region(); val services = prefs.myServices.map { it.id }; val family = !prefs.discoverGrownUps
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    when (tab) {
                        "new" -> {
                            val m = Tmdb.newMovies(key, region, services, family); val s = Tmdb.newShows(key, region, services)
                            (m.zip(s).flatMap { listOf(it.first, it.second) } + m.drop(s.size) + s.drop(m.size))
                        }
                        "trending" -> if (family) Tmdb.trendingFamily(key) else Tmdb.trending(key)
                        "theaters" -> if (family) Tmdb.inTheatersFamily(key, region) else Tmdb.inTheaters(key, region)
                        else -> forYou(key)
                    }
                }
            }
            res.onSuccess { list ->
                discoverLists = discoverLists + (tab to list.distinctBy { it.key })
                discoverLoadedAt[tab] = System.currentTimeMillis()
                fetchWhere(list.take(36))
            }.onFailure { discoverError = it.message }
            discoverLoading = false
        }
    }

    /** Blends what you watch here (My List, titles you started) with trending titles in the same genres. */
    private fun forYou(key: String): List<Title> {
        val seeds = (prefs.myList + catalog.byKeys(resume.keys.filter { resumeOf(it) > 0 })).distinctBy { it.key }.take(6)
        val trending = Tmdb.trending(key)
        if (seeds.isEmpty()) {
            discoverNote = "Add titles to My List or start watching movies and series, and these picks will follow your taste. Showing what's trending for now."
            return trending
        }
        val found = seeds.mapNotNull { v -> runCatching { Tmdb.find(key, v.name, if (v.kind == "series") "tv" else "movie") }.getOrNull() }
        val score = HashMap<String, Pair<Title, Double>>()
        found.forEach { seed ->
            runCatching { Tmdb.recommendations(key, seed) }.getOrDefault(emptyList()).forEachIndexed { i, t ->
                val prev = score[t.key]
                score[t.key] = t to ((prev?.second ?: 0.0) + 2.0 - i * 0.05)
            }
        }
        val likedGenres = found.flatMap { it.genres }.groupingBy { it }.eachCount()
        trending.forEach { t ->
            val g = t.genres.sumOf { likedGenres[it] ?: 0 }
            if (g > 0) { val prev = score[t.key]; score[t.key] = t to ((prev?.second ?: 0.0) + 0.5 * g) }
        }
        val seedKeys = found.map { it.key }.toSet()
        discoverNote = "Based on " + seeds.take(3).joinToString(", ") { Tmdb.cleanName(it.name) } + (if (seeds.size > 3) " and more" else "") + ", plus what's trending."
        return score.values.filter { it.first.key !in seedKeys }.sortedByDescending { it.second }.map { it.first }.take(60)
    }

    private fun fetchWhere(list: List<Title>) {
        val key = tmdbKey(); val region = region()
        viewModelScope.launch {
            for (t in list) {
                if (whereCache.containsKey(t.key)) continue
                runCatching { withContext(Dispatchers.IO) { Tmdb.whereToWatch(key, t, region) } }.onSuccess { whereCache = whereCache + (t.key to it) }
            }
        }
    }

    fun openTitle(t: Title) {
        discoverDetail = t
        if (!whereCache.containsKey(t.key)) fetchWhere(listOf(t))
    }

    /** A short note at the bottom of Discover (e.g. after Menu on a title); cleared after a few seconds. */
    var discoverHint by mutableStateOf<String?>(null)

    /**
     * Menu on a Discover title (issue #10): adds it to My List, or takes it off, as Menu does on the
     * Movies and Series screens. Only titles on your provider can go in My List; for the others the
     * note says why and how to find them.
     */
    // ---------------- rating titles on TMDB with the profile's own TMDB account (Nov 22, 2026) ----------------
    /** A title to rate: TMDB's type ("movie" or "tv"), id and name. */
    data class RateTarget(val type: String, val id: Int, val name: String)
    /** Linking in progress: the address to approve (shown as a QR code). */
    var tmdbLinkUrl by mutableStateOf<String?>(null); private set
    var tmdbLinkError by mutableStateOf<String?>(null); private set
    private var tmdbLinkJob: Job? = null
    /** The rating dialog's title, and the profile's own ratings looked up so far ("movie:603" → 8.0; absent = not rated). */
    var rateTarget by mutableStateOf<RateTarget?>(null); private set
    var myRatings by mutableStateOf<Map<String, Double?>>(emptyMap()); private set
    var rateStatus by mutableStateOf<String?>(null); private set
    private var rateAfterLink: RateTarget? = null

    /** Rating is offered with a TMDB key, never on a Kids profile. */
    fun canRate(): Boolean = !kidsMode && tmdbKey().isNotBlank()
    fun tmdbLinked(): Boolean = prefs.tmdbSessionEnc.isNotBlank()
    private fun tmdbSession(): String? = prefs.tmdbSessionEnc.takeIf { it.isNotBlank() }?.let { runCatching { Crypto.decrypt(it) }.getOrNull() }
    fun rateTargetOf(v: VodItem): RateTarget? = artOf(v)?.tmdbId?.takeIf { it > 0 }?.let { RateTarget(if (v.kind == "series") "tv" else "movie", it, v.name) }
    fun myRatingOf(t: RateTarget): Double? = myRatings["${t.type}:${t.id}"]

    /** Looks up the profile's own rating of a title once (for "★ 8 · Your rating" on its page). */
    fun loadMyRating(t: RateTarget) {
        val k = "${t.type}:${t.id}"
        if (k in myRatings || !canRate()) return
        val s = tmdbSession() ?: return
        val key = tmdbKey()
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Tmdb.myRating(key, t.type, t.id, s) } }
            if (r.isSuccess) myRatings = myRatings + (k to r.getOrNull())
        }
    }

    /** "Rate" on a title page: the rating dialog, or first linking the profile's TMDB account. */
    fun openRate(t: RateTarget) {
        if (!canRate()) return
        rateStatus = null
        if (!tmdbLinked()) { rateAfterLink = t; startTmdbLink(); return }
        rateTarget = t; loadMyRating(t)
    }
    fun closeRate() { rateTarget = null; rateStatus = null }

    /** Sends the rating (0.5–10), or removes it ([value] null). */
    fun submitRating(value: Double?) {
        val t = rateTarget ?: return
        val s = tmdbSession() ?: run { rateStatus = "Link your TMDB account first."; return }
        val key = tmdbKey()
        rateStatus = "Sending…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Tmdb.rate(key, t.type, t.id, s, value) } }
            if (r.isSuccess) {
                myRatings = myRatings + ("${t.type}:${t.id}" to value)
                rateTarget = null; rateStatus = null
                status = if (value == null) "Your rating of ${t.name} was removed on TMDB." else "Rated ${t.name} ${fmtRating(value)} on TMDB."
            } else {
                val e = r.exceptionOrNull()
                if ((e?.cause as? Tmdb.AnswerCode)?.code == 401) { updatePrefs { it.copy(tmdbSessionEnc = "", tmdbUser = "") }; rateStatus = "TMDB ended this TV's link. Link your account again." }
                else rateStatus = "Couldn't reach TMDB: ${e?.message ?: "try again"}"
            }
        }
    }
    private fun fmtRating(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()

    /** Linking: a request token approved by the person on themoviedb.org (QR code), then a session for this profile. */
    fun startTmdbLink() {
        if (kidsMode) return
        val key = tmdbKey(); if (key.isBlank()) return
        tmdbLinkJob?.cancel(); tmdbLinkError = null; tmdbLinkUrl = null
        tmdbLinkJob = viewModelScope.launch {
            val token = withContext(Dispatchers.IO) { runCatching { Tmdb.newRequestToken(key) } }.getOrElse {
                tmdbLinkError = "Couldn't reach TMDB: ${it.message}"; return@launch
            }
            tmdbLinkUrl = Tmdb.approveUrl(token)
            val until = System.currentTimeMillis() + 15 * 60_000L
            while (System.currentTimeMillis() < until) {
                delay(3_000)
                val session = withContext(Dispatchers.IO) { runCatching { Tmdb.newSession(key, token) } }.getOrNull() ?: continue
                val name = withContext(Dispatchers.IO) { runCatching { Tmdb.accountName(key, session) }.getOrDefault("") }
                val enc = runCatching { Crypto.encrypt(session) }.getOrNull() ?: run { tmdbLinkError = "Couldn't keep the link on this TV."; return@launch }
                updatePrefs { it.copy(tmdbSessionEnc = enc, tmdbUser = name) }
                tmdbLinkUrl = null; myRatings = emptyMap()
                status = "Linked TMDB account ${name.ifBlank { "" }} to ${profile.name}.".replace("  ", " ")
                rateAfterLink?.let { rateAfterLink = null; rateTarget = it; loadMyRating(it) }
                return@launch
            }
            tmdbLinkUrl = null; tmdbLinkError = "The link wasn't approved in time. Try again."
        }
    }
    fun cancelTmdbLink() { tmdbLinkJob?.cancel(); tmdbLinkUrl = null; tmdbLinkError = null; rateAfterLink = null }

    fun unlinkTmdb() {
        val s = tmdbSession(); val key = tmdbKey()
        updatePrefs { it.copy(tmdbSessionEnc = "", tmdbUser = "") }
        myRatings = emptyMap()
        if (s != null && key.isNotBlank()) viewModelScope.launch(Dispatchers.IO) { Tmdb.endSession(key, s) }
    }

    /** Discover's sort (Nov 22, 2026): null = TMDB's order; "az", "rating" or "added" (release date, newest first). */
    var discoverSort by mutableStateOf<String?>(null)

    fun sortDiscover(list: List<Title>): List<Title> = when (discoverSort) {
        "az" -> list.sortedBy { com.avidviewer.tv.data.Tmdb.cleanName(it.name).lowercase().removePrefix("the ") }
        "rating" -> list.sortedWith(compareByDescending<Title> { if (it.votes > 0) it.rating else -1.0 }.thenByDescending { it.votes })
        "added" -> list.sortedByDescending { it.date }
        else -> list
    }

    fun discoverMenu(t: Title) {
        val match = matchVod(t)
        discoverHint = if (match == null) {
            "“${t.name}” isn't on your provider, so it can't go in My List. Press OK for where to watch."
        } else {
            val adding = !inMyList(match.key)
            toggleMyList(match)
            if (adding) "Added “${t.name}” to My List." else "Removed “${t.name}” from My List."
        }
    }

    /** The same title in the user's own provider catalog, if there is one. */
    /** The version of a Discover title to play by default: the first of [versionsOf] (English first). */
    fun matchVod(t: Title): VodItem? = versionsOf(t).firstOrNull()

    /**
     * Every version of a Discover title in your playlists (each language, quality and playlist), English
     * first, then unmarked, multi-language and other languages; titles you've hidden are left out.
     * One indexed lookup per title, remembered until the catalog changes.
     */
    fun versionsOf(t: Title): List<VodItem> = versionsByName(if (t.type == "tv") "series" else "movie", t.name)

    /** The other copies of a Movies / Series title (each listed once): its languages, qualities and playlists. */
    fun versionsOfItem(v: VodItem): List<VodItem> = versionsByName(Catalog.group(v.kind), v.name).ifEmpty { listOf(v) }

    private fun versionsByName(group: String, name: String): List<VodItem> {
        if (matchCacheFor != vodVersion) { versionsCache.clear(); matchCache.clear(); matchCacheFor = vodVersion }
        val k = group + "|" + Tmdb.normalize(name)
        versionsCache[k]?.let { return it }
        val pids = vodPlaylists.map { it.id }
        val found = runCatching { catalog.findAllByName(group, Tmdb.normalize(name), pids) }.getOrDefault(emptyList())
            .sortedBy { com.avidviewer.tv.data.Language.rank(com.avidviewer.tv.data.Language.of(it.name, it.category)) } // stable: list order within a language
        versionsCache[k] = found
        return found
    }

    /** The title page's "versions" list is open for this title. */
    var versionPicker by mutableStateOf<VodItem?>(null)

    /** Another copy chosen on the title page: the page shows that one (its episodes, resume point, My List). */
    fun chooseVersion(v: VodItem) {
        versionPicker = null
        if (v.key != vodDetail?.key) openVodDetail(v)
    }

    fun playMatched(v: VodItem) { if (v.kind == "series") openVodDetail(v) else playVod(v) }

    /** A guide source's id: the time plus a random part, so two added in the same millisecond never share one. */
    private fun newSourceId() = "src-" + System.currentTimeMillis().toString(36) + java.util.UUID.randomUUID().toString().take(4)

    // ---------------- artwork and details from TMDB (Nov 18, 2026: the hero style) ----------------
    /** ▶ from the Movies/Series categories: a poster takes the highlight (the Grid's details sit above the posters). */
    var vodPosterFocus by mutableStateOf(0)

    private val artStore by lazy { com.avidviewer.tv.data.ArtStore(app.filesDir) }
    /** Looked-up artwork by [com.avidviewer.tv.data.ArtStore.key]; a key with a null value has no TMDB match. */
    var art by mutableStateOf<Map<String, com.avidviewer.tv.data.Art?>>(emptyMap()); private set
    private var artJob: Job? = null

    /** The title's TMDB artwork and details, if looked up. */
    fun artOf(v: VodItem): com.avidviewer.tv.data.Art? = art[artStore.key(v)] ?: artStore.get(artStore.key(v))?.second

    /**
     * Looks up a title on TMDB once (the highlighted poster, a title page). Needs the profile's TMDB key; never for a
     * Kids profile, whose titles aren't sent anywhere. One lookup at a time: a newer title replaces a waiting one.
     */
    fun wantArt(v: VodItem) {
        val k = artStore.key(v)
        // Done: artwork with its content rating looked up, or no match on TMDB.
        fun done(a: com.avidviewer.tv.data.Art?) = a == null || a.cert != null
        if (art.containsKey(k) && done(art[k])) return
        val saved = artStore.get(k)
        if (saved != null && (done(saved.second) || kidsMode)) { art = art + (k to saved.second); return }
        if (kidsMode) return
        val key = tmdbKey(); if (key.isBlank()) return
        val type = if (v.kind == "series") "tv" else "movie"
        artJob?.cancel()
        artJob = viewModelScope.launch {
            val had = saved?.second
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    // Saved before content ratings (Nov 21, 2026) with TMDB's id: only the rating is looked up.
                    if (had != null && had.tmdbId > 0) {
                        had.copy(cert = runCatching { com.avidviewer.tv.data.Tmdb.certification(key, type, had.tmdbId, region()) }.getOrNull())
                    } else {
                        val name = if (v.year.isNotBlank() && !v.name.contains("(" + v.year + ")")) v.name + " (" + v.year + ")" else v.name
                        com.avidviewer.tv.data.Tmdb.find(key, name, type)?.let { t ->
                            com.avidviewer.tv.data.Art.from(t, runCatching { com.avidviewer.tv.data.Tmdb.certification(key, type, t.id, region()) }.getOrNull())
                        }
                    }
                }
            }
            if (found.isFailure) return@launch // offline or refused: try again next time
            val a = found.getOrNull()
            withContext(Dispatchers.IO) { artStore.put(k, a) }
            art = art + (k to a)
        }
    }

    /** The content rating to show: the provider's when it gives one, else TMDB's. */
    fun certificationOf(v: VodItem, info: VodInfo? = null): String? =
        info?.certification?.ifBlank { null } ?: artOf(v)?.cert?.let { com.avidviewer.tv.data.Certification.clean(it).ifBlank { it.takeIf { c -> c.length in 1..6 } } }

    /** Tests: puts artwork in place without TMDB. */
    internal fun putArtForTests(v: VodItem, a: com.avidviewer.tv.data.Art?) { artStore.put(artStore.key(v), a); art = art + (artStore.key(v) to a) }

    // ---------------- app updates ----------------
    fun checkForUpdate(quiet: Boolean = false) {
        viewModelScope.launch {
            if (!quiet) updateStatus = "Checking for updates…"
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    // Ask the account first whether this device is in the beta (and which build it's offered).
                    account.token?.let { t -> runCatching { com.avidviewer.tv.data.AccountApi.me(t, accountInfo().appVersion, accountApi) }.getOrNull()?.let { m -> withContext(Dispatchers.Main) { noteBeta(m) } } }
                    val pub = Updater.latest()
                    val beta = betaTag?.takeIf { inBeta }?.let { tag -> runCatching { Updater.byTag(tag) }.getOrNull() }
                    pub to beta
                }
            }
            lastUpdateCheck = System.currentTimeMillis()
            r.map { (pub, beta) -> Updater.pick(pub, beta, installed.first) ?: pub }.onSuccess { rel ->
                update = rel?.takeIf { it.versionCode > installed.first }
                onUpdateFound()
                clearOldUpdateFiles()
                maybeDownloadUpdate()
                updateStatus = when {
                    rel == null -> if (quiet) null else "Couldn't read the latest release."
                    update != null -> "Version ${rel.versionName} is available."
                    else -> if (quiet) null else "You have the latest version."
                }
            }.onFailure { if (!quiet) updateStatus = "Couldn't check for updates: ${it.message}" }
        }
    }

    /** Decides whether the update dialog is due now (see [updatePromptAllowed]). */
    internal fun onUpdateFound(at: Long = System.currentTimeMillis()) {
        val rel = update
        val due = rel != null && at >= updateReminder.dueAt(rel, at)
        if (due && !updatePromptAllowed) updatePromptDismissed = false
        updatePromptAllowed = due
    }

    /** "Later" (or Back) on the update dialog: ask again in 24 hours. */
    fun remindAboutUpdateLater(at: Long = System.currentTimeMillis()) {
        update?.let { updateReminder.later(it, at) }
        updatePromptDismissed = true
        updatePromptAllowed = false
    }

    /** Second way to install: Android's own install screen for the downloaded file. */
    fun openInstaller() {
        val f = updateFile?.takeIf { it.exists() } ?: run { updateStatus = "Download the update again first."; updateFile = null; return }
        val ok = Updater.openInstaller(getApplication(), f)
        updateStatus = if (ok) "Follow the steps on the install screen." else "Couldn't open the install screen on this device."
    }

    // ---------------- updates downloaded ahead (Dec 21, 2026) ----------------
    /**
     * Owner (Dec 21): download a new version in the background so it only needs installing. Starts when an update is
     * found and nothing plays, stops as soon as something plays (the part already downloaded is kept), and is checked
     * (this app, this version) before it counts. Then the menu, the update message and Settings say Install update.
     */
    @Volatile private var streamingNow = false
    var updateReady by mutableStateOf(false); private set
    private var updateReadyFile: java.io.File? = null
    private var updateBgJob: Job? = null
    /** Tests: no background downloads unless a test asks for them. */
    internal var backgroundUpdatesForTests: Boolean? = null

    private fun bgUpdateName(rel: Updater.Release) = "AvidViewer-${rel.versionCode}.apk"

    /** Run each 10 seconds and when an update is found. */
    internal fun maybeDownloadUpdate() {
        val rel = update ?: return
        if (backgroundUpdatesForTests == false || (backgroundUpdatesForTests == null && android.os.Build.FINGERPRINT == "robolectric")) return
        val ctx = getApplication<Application>()
        val dir = java.io.File(ctx.cacheDir, "updates")
        if (updateReady && updateReadyFile?.name == bgUpdateName(rel) && updateReadyFile?.exists() == true) return
        // One already downloaded (an earlier run, or before the app restarted)?
        val f = java.io.File(dir, bgUpdateName(rel))
        if (f.exists() && (rel.size <= 0 || f.length() == rel.size) && Updater.versionOf(ctx, f) == rel.versionCode) {
            updateReadyFile = f; updateReady = true; return
        }
        updateReady = false; updateReadyFile = null
        if (updateBusy || updateBgJob?.isActive == true || streamingNow) return
        if (dir.usableSpaceOr(0L) < 3 * maxOf(rel.size, 80L * 1024 * 1024)) return // keep room on small Fire TVs
        // Older versions' files go.
        dir.listFiles()?.filter { it.name != f.name && it.name.startsWith("AvidViewer-") && it.name != "AvidViewer-update.apk" }?.forEach { it.delete() }
        updateBgJob = viewModelScope.launch {
            val got = runCatching {
                withContext(Dispatchers.IO) {
                    Updater.download(ctx, rel.apkUrl, rel.size, checkApk = false, fileName = f.name, keepPartial = true, stop = { streamingNow }) { _, _ -> }
                }
            }
            val file = got.getOrNull()
            if (file != null && update?.versionCode == rel.versionCode && withContext(Dispatchers.IO) { Updater.versionOf(ctx, file) } == rel.versionCode) {
                updateReadyFile = file; updateReady = true
                trail("update ${rel.versionName} downloaded ahead")
            } else if (file != null) file.delete()
        }
    }

    private fun java.io.File.usableSpaceOr(d: Long) = runCatching { mkdirs(); usableSpace }.getOrDefault(d)

    /** The installed version caught up (or passed) a downloaded file: it goes. */
    private fun clearOldUpdateFiles() {
        val dir = java.io.File(getApplication<Application>().cacheDir, "updates")
        val mine = installed.first
        dir.listFiles()?.forEach { f ->
            val code = f.name.removePrefix("AvidViewer-").removeSuffix(".apk").toLongOrNull()
            if (code != null && code <= mine) f.delete()
        }
    }

    /** Dec 21, 2026: the menu's Update available opens Settings › Updates & about with Download and install highlighted. */
    var focusUpdateInstall by mutableStateOf(false)
    fun openUpdateSettings() {
        settingsSection = "about"; screen = Screen.SETTINGS; navMode = NavMode.COLLAPSED
        focusUpdateInstall = true
    }

    fun installUpdate() {
        val rel = update ?: return
        val ctx = getApplication<Application>()
        if (!Updater.canInstall(ctx)) {
            updateStatus = "Allow Avid Viewer to install apps, then choose Install again. On Fire TV: Settings › My Fire TV › Developer options › Install unknown apps › Avid Viewer."
            Updater.permissionIntent(ctx)?.let { runCatching { ctx.startActivity(it) } }
            return
        }
        com.avidviewer.tv.data.RelaunchAfterUpdate.remember(ctx) // open again once it's installed
        val ahead = updateReadyFile?.takeIf { updateReady && it.exists() && it.name == bgUpdateName(rel) }
        updateBgJob?.cancel()
        viewModelScope.launch {
            updateBusy = true
            updateFile = null
            try {
                var downloading = true
                val file = ahead?.takeIf { withContext(Dispatchers.IO) { Updater.versionOf(ctx, it) } == rel.versionCode } ?: withContext(Dispatchers.IO) {
                    Updater.download(ctx, rel.apkUrl, rel.size) { pct, note ->
                        viewModelScope.launch { if (downloading) updateStatus = "Downloading ${rel.versionName}… $pct%" + (note?.let { " · $it" } ?: "") }
                    }
                }
                downloading = false
                updateFile = file
                updateStatus = if (com.avidviewer.tv.data.installsWithoutAsking)
                    "Installing ${rel.versionName}… Avid Viewer closes when it's done: open it again to use the new version."
                else "Installing ${rel.versionName}…"
                installAnswered = false
                withContext(Dispatchers.IO) { Updater.install(ctx, file) }
                // Some Fire TVs never answer the installer request: after a while, offer the system install screen.
                delay(25_000)
                if (!installAnswered) {
                    updateBusy = false
                    updateStatus = "The installer hasn't responded. Choose Open installer to finish the update."
                }
            } catch (e: Exception) {
                updateStatus = "Update failed: ${e.message}"
                updateBusy = false
                if (updateFile != null) updateStatus += " You can also choose Open installer."
            }
        }
    }

    // ---------------- sports ----------------
    /**
     * A game from ESPN and the channels that carry it, in the order shown ([channels]: see [orderForProfile]) and as
     * found ([found], best match first).
     */
    data class SportGame(val game: Game, val channels: List<ChannelMatch>, val found: List<ChannelMatch> = channels)

    /**
     * Nov 21, 2026 (owner): Where to watch lists, for the profile in use, ★ Favorites first, then the teams' own
     * channels (their local or regional networks), then channels in the profile's lists, then everything else. Within
     * each, the best match first, as found (national TV, the guide, event channels, local TV; US before Canada).
     */
    internal fun orderForProfile(found: List<ChannelMatch>): List<ChannelMatch> {
        // Nov 21, 2026 (owner): ★ Favorites and your lists, then channels in the playlists' categories for the game's
        // league ("NHL", "NHL Teams"; replays left out), then regional sports networks, then everything else.
        val favs = (prefs.favorites + prefs.lists.flatMap { it.keys }).toHashSet()
        fun tier(m: ChannelMatch) = when {
            m.key in favs -> 0
            m.leagueCategory -> 1
            com.avidviewer.tv.data.MatchKind.LOCAL in m.kinds -> 2
            else -> 3
        }
        return found.withIndex().sortedWith(compareBy({ tier(it.value) }, { it.index })).map { it.value }.take(12) // Where to watch lists 12
    }

    private fun sportGame(g: Game, found: List<ChannelMatch>) = SportGame(g, orderForProfile(found), found)

    /** Favorites, lists or the profile changed: Where to watch follows. */
    private fun reorderSportChannels() {
        if (sportGames.isNotEmpty()) sportGames = sportGames.map { sportGame(it.game, it.found) }
    }

    /** The leagues switched on, in the user's order. */
    fun sportLeagues(): List<com.avidviewer.tv.data.LeagueSetting> = com.avidviewer.tv.data.LeagueSetting.complete(prefs.sportLeagues)
    fun leaguesOn(): List<com.avidviewer.tv.data.League> = sportLeagues().filter { it.on }.mapNotNull { com.avidviewer.tv.data.League.of(it.id) }

    fun updateSportLeagues(list: List<com.avidviewer.tv.data.LeagueSetting>) {
        updatePrefs { it.copy(sportLeagues = list) }
        if (sportLeague != null && list.none { it.id == sportLeague && it.on }) sportLeague = null
        viewModelScope.launch { refreshSports() }
    }

    fun updateSportsOptions(showUnmatched: Boolean = prefs.sportsShowUnmatched, finalHours: Int = prefs.sportsFinalHours, showScores: Boolean = prefs.sportsShowScores) {
        updatePrefs { it.copy(sportsShowUnmatched = showUnmatched, sportsFinalHours = finalHours, sportsShowScores = showScores) }
        sportGames = sportGames.toList() // re-filter on screen
    }

    fun openSportsScreen() {
        screen = Screen.SPORTS
        // Recent enough (a minute) is fine; otherwise get the schedules again.
        if (System.currentTimeMillis() - sportsFetchedAt > 60_000L || sportGames.isEmpty()) viewModelScope.launch { refreshSports() }
    }

    private var sportsJob: Job? = null

    /** Each league's games per day (key "league|YYYYMMDD"), with when ESPN last answered for it. */
    private val sportsDays = HashMap<String, Pair<Long, List<Game>>>()

    /**
     * Gets yesterday's (late games, finals), today's and the next 2 days' games from ESPN, one day at a
     * time (ESPN refuses ranges), for each league switched on, then finds their channels. Today is asked
     * again every minute when needed, the other days every 30 minutes. A day ESPN can't answer keeps
     * its last answer (saved on the device).
     */
    suspend fun refreshSports() {
        if (sportsJob?.isActive == true) { sportsJob?.join(); return }
        val job = viewModelScope.launch {
            sportsLoading = true
            try {
                val zone = timeZone
                val t = System.currentTimeMillis()
                val days = com.avidviewer.tv.data.EspnFeed.days(t, zone)
                val today = days[1]
                val failed = LinkedHashSet<String>()
                val leagues = leaguesOn()
                val games = withContext(Dispatchers.IO) {
                    store.pruneSportsCache(days.toSet())
                    leagues.flatMap { l ->
                        days.flatMap { d ->
                            val k = l.id + "|" + d
                            val have = sportsDays[k]
                            val maxAge = if (d == today || d == days[0]) 55_000L else 30 * 60_000L
                            if (have != null && t - have.first < maxAge) return@flatMap have.second
                            val fresh = runCatching { com.avidviewer.tv.data.EspnFeed.fetchDay(l, d) }
                                .onSuccess { store.saveSportsCache(l.id, d, it) }
                                .getOrNull()
                                ?.let { runCatching { com.avidviewer.tv.data.EspnFeed.parse(l.id, it) }.getOrNull() }
                            if (fresh != null) { sportsDays[k] = t to fresh; fresh }
                            else {
                                failed.add(l.name)
                                have?.second ?: store.loadSportsCache(l.id, d)?.let { runCatching { com.avidviewer.tv.data.EspnFeed.parse(l.id, it) }.getOrNull() }.orEmpty()
                            }
                        }
                    }
                }
                sportsDays.keys.removeAll { k -> k.substringAfter('|') !in days || leagues.none { it.id == k.substringBefore('|') } }
                sportsNote = if (failed.isEmpty()) null else "Couldn't reach ESPN for ${failed.joinToString()}; showing the last list."
                sportsFetchedAt = System.currentTimeMillis()
                matchSports(games)
            } finally { sportsLoading = false }
        }
        sportsJob = job
        job.join()
    }

    /** The guide or channels changed: find channels again for the games already listed. */
    private suspend fun rematchSports() {
        if (sportGames.isEmpty()) return
        // A match is already running (a guide download often lands while one does): ask for one more
        // pass after it instead of starting another alongside it.
        if (sportsMatchLock.isLocked) { sportsRematchWanted = true; return }
        matchSports(sportGames.map { it.game })
    }

    /** One channel match at a time; requests that come in meanwhile are folded into one more pass. */
    private val sportsMatchLock = kotlinx.coroutines.sync.Mutex()
    private var sportsRematchWanted = false

    /**
     * Games whose channels have been looked for at least once. Until then a game shows "Finding
     * channels…" (and is listed even when games with no channel are hidden), so the schedule appears
     * as soon as ESPN answers instead of after the whole guide has been read.
     */
    var sportsMatchedIds by mutableStateOf<Set<String>>(emptySet()); private set

    private suspend fun matchSports(games: List<Game>) {
        sportsMatchLock.withLock { matchSportsNow(games) }
        if (sportsRematchWanted && sportGames.isNotEmpty()) {
            sportsRematchWanted = false
            matchSports(sportGames.map { it.game })
        }
    }

    private suspend fun matchSportsNow(games: List<Game>) {
        val zone = timeZone
        val t = System.currentTimeMillis()
        val endDay = java.util.Calendar.getInstance(zone).apply {
            timeInMillis = t; add(java.util.Calendar.DAY_OF_YEAR, 2)
            set(java.util.Calendar.HOUR_OF_DAY, 23); set(java.util.Calendar.MINUTE, 59); set(java.util.Calendar.SECOND, 59)
        }.timeInMillis
        val keepFinal = prefs.sportsFinalHours * 3600_000L
        // Today and the next 2 days, games on now, and finals of the last hours.
        val kept = games.distinctBy { it.id }.filter { g ->
            when { g.live -> true; g.final -> t - g.likelyEnd() < keepFinal; else -> g.start <= endDay && g.likelyEnd() > t - 3600_000L }
        }
        if (kept.isEmpty()) { sportGames = emptyList(); return }
        // List the games now, with the channels already found for them; matching fills in the rest.
        val before = sportGames.associateBy { it.game.id }
        sportGames = kept.sortedBy { it.start }.map { g -> sportGame(g, before[g.id]?.found.orEmpty()) }
        val hiddenKeys = prefs.hiddenChannels
        val epgMap = autoGuide + prefs.epgMap
        val pls = livePlaylists.filter { it.enabled }
        // Reading the guide can still fail if it is replaced under us (issue #9): try once more, and if
        // that fails too, keep the games and channels already shown. Matching is never worth a crash.
        val found = runCatching { matchChannels(kept, hiddenKeys, epgMap, pls) }
            .recoverCatching { e -> if (e is CancellationException) throw e; matchChannels(kept, hiddenKeys, epgMap, pls) }
        found.exceptionOrNull()?.let { e -> if (e is CancellationException) throw e }
        val (matched, chans) = found.getOrNull() ?: run {
            sportsMatchedIds = kept.mapTo(HashSet()) { it.id } // keep the channels already shown; stop "Finding channels…"
            return
        }
        sportsChannels = chans
        sportGames = kept.sortedBy { it.start }.map { sportGame(it, matched[it.id].orEmpty()) }
        sportsMatchedIds = kept.mapTo(HashSet()) { it.id }
    }

    private suspend fun matchChannels(
        kept: List<Game>,
        hiddenKeys: Set<String>,
        epgMap: Map<String, String>,
        pls: List<Playlist>,
    ): Pair<Map<String, List<com.avidviewer.tv.data.ChannelMatch>>, Map<String, Channel>> =
        withContext(Dispatchers.IO) {
            liveReady()
            // Every profile's ★ Favorites and lists on this TV: matched loosely and never cut (Where to watch puts them first).
            val favs = profiles.list.flatMapTo(HashSet()) { prof ->
                val pr = if (prof.id == profile.id) prefs else runCatching { store.loadPrefs(prof.id) }.getOrDefault(prefs)
                pr.favorites + pr.lists.flatMap { it.keys }
            }
            val m = com.avidviewer.tv.data.SportsMatcher(kept, favs) { it in hiddenKeys }
            val from = kept.minOf { it.start } - 2 * 3600_000L
            val to = kept.maxOf { it.likelyEnd() } + 3600_000L
            for (p in pls) {
                // Hidden channels and channels in hidden categories are left out from the start, and only the guide
                // listings of channels that can be shown are looked at (Nov 18: most of the time went on the rest).
                live.forEachChannel(p.id) { key, name, group, epg ->
                    if (key !in hiddenKeys && !isGroupHidden(p.id, group)) m.addChannel(p.id, key, name, epg, epgMap[key], group)
                }
                if (m.anyGuide()) live.forEachProgram(p.id, from, to) { e, s0, e0, title, sub -> if (m.wantsGuide(p.id, e)) m.addProgram(p.id, e, s0, e0, title, sub) }
                m.nextPlaylist()
            }
            val r = m.result(max = 40) // ordered for the profile and cut to 12 in sportGame
            val keys = r.values.flatten().map { it.key }.distinct()
            r to live.channelsByKeys(keys).associateBy { it.key }
        }

    /** [games] in the order the Sports list shows them: live, then upcoming by start, then finals newest first (#24). */
    fun sportsListOrder(games: List<SportGame>): List<SportGame> =
        games.filter { it.game.live } + games.filter { !it.game.live && it.game.state == "pre" }.sortedBy { it.game.start } +
            games.filter { !it.game.live && it.game.final }.sortedByDescending { it.game.start }

    /** The games the Sports screen lists (league filter, and the "no channel found" setting). */
    fun sportsVisibleGames(): List<SportGame> = sportGames.filter { g ->
        (sportLeague == null || g.game.league == sportLeague) && (prefs.sportsShowUnmatched || g.channels.isNotEmpty() || g.game.id !in sportsMatchedIds)
    }

    /** Sports' shortcut: the TV Guide's search, for a team. */
    fun searchGuideFor(text: String) {
        jumpedFrom = null
        screen = Screen.GUIDE
        navMode = NavMode.GROUPS
        guideQuery = text
    }

    /** A matched channel of any playlist (another playlist's matches are kept just for Sports, see [channel]). */
    fun sportsChannel(key: String?): Channel? = channel(key)

    // ---------------- search (all playlists) ----------------
    /** Live channels + guide of a playlist; nothing at all when its live TV is off. Never touches movies & series. */
    /** A playlist's whole channel list and guide, read from its saved files and not kept (the active one is in memory). */
    private suspend fun liveFor(p: Playlist): Pair<List<Channel>, Map<String, List<Program>>> {
        if (!p.liveOn || !isOn(p)) return emptyList<Channel>() to emptyMap()
        if (p.id == activePlaylist()?.id && !oneLive) return channels to guide
        return withContext(Dispatchers.IO) { liveReady(); live.channels(p.id) to guideWindow(p.id, null) }
    }

    /** For tests: how many channels of each other playlist are held in memory. */
    internal fun otherLiveSizes(): Map<String, Int> = otherLive.mapValues { it.value.first.size }

    /** Keys in ★ Favorites or any list. */
    private fun listedKeys(pr: Prefs = prefs): Set<String> = (pr.favorites + pr.lists.flatMap { it.keys }).toHashSet()

    /** Another playlist's favorite/list channels and their guide, kept in memory (small). */
    private suspend fun liveFavorites(p: Playlist): Pair<List<Channel>, Map<String, List<Program>>> {
        if (!p.liveOn || !isOn(p)) return emptyList<Channel>() to emptyMap()
        if (p.id == activePlaylist()?.id && !oneLive) return channels to guide
        otherLive[p.id]?.let { return it }
        val keys = listedKeys()
        val t = withContext(Dispatchers.IO) {
            liveReady()
            val chs = live.channelsByKeys(keys.filter { it.startsWith(p.id + ":") })
            chs to guideWindow(p.id, chs.mapNotNull { epgIdOf(it) })
        }
        otherLive[p.id] = t
        return t
    }

    /** What the results on the Search screen are for (the box may already hold something newer). */
    var searchedFor by mutableStateOf(""); private set
    private var searchJob: Job? = null

    private var typingJob: Job? = null

    /** The Search box changed: search after a short pause in typing. */
    /** The Search box changed. Nov 26, 2026: nothing is searched until Search is pressed (each pause in typing used to start one). */
    fun typeSearch(text: String) {
        searchQuery = text
    }

    /** The TV Guide's search box changed: show its results after a short pause in typing. */
    fun typeGuideQuery(text: String) {
        typingJob?.cancel()
        typingJob = viewModelScope.launch {
            delay(450)
            val t = text.trim()
            if (t != guideQuery && (t.length >= 2 || t.isEmpty())) guideQuery = t
        }
    }

    fun search(query: String) {
        val q = query.trim()
        searchQuery = query
        if (q.length < 2) { searchJob?.cancel(); searchResults = null; searchedFor = ""; searching = false; return }
        if (q == searchedFor && searchResults != null && searchJob?.isActive != true) return
        searchJob?.cancel()
        // Not what was searched: only its shape, in case the app is closed (CrashLog).
        com.avidviewer.tv.data.CrashLog.note(getApplication(), "Search: ${com.avidviewer.tv.data.SearchText.words(q).size} word(s), ${q.length} letters")
        searchJob = viewModelScope.launch {
            searching = true
            // Nov 26, 2026: results show as each playlist is done (they used to wait for every playlist).
            searchResults = null
            val sq = com.avidviewer.tv.data.SearchText.prepare(q)
            val nowMs = System.currentTimeMillis()
            val out = ArrayList<PlaylistHits>()
            for (p in shownPlaylists) {
                if (!p.liveOn && !p.vodOn) continue
                ensureActive()
                val isActive = p.id == activePlaylist()?.id && !oneLive
                // The playlist being watched is in memory; the others are searched in the database.
                val (chsAll, g) = if ((isActive && !shortGuide) || !p.liveOn || !isOn(p)) liveFor(p) else com.avidviewer.tv.data.QueryCancel.run { liveHits(p, q, 50, 60, nowMs) }
                val chs = chsAll.filter { channelAllowed(it) } // a Kids profile: only its categories
                // Titles: searched in the catalog database, not loaded. Every word first, then near matches.
                if (p.vodOn && isOn(p)) importOldTitles(p)
                val vodHitList = if (!p.vodOn || !isOn(p)) emptyList() else com.avidviewer.tv.data.QueryCancel.run {
                    // Near matches (a typo) only when the exact ones are few: each is another pass over every title.
                    fun find(query: Catalog.Query) = catalog.page(query, 0, 50).let { exact -> if (exact.size >= 10) exact else (exact + catalog.near(query, 50)).distinctBy { it.key } }
                    find(Catalog.Query("movie", listOf(p.id), nameContains = q, kind = "movie")) +
                        find(Catalog.Query("series", listOf(p.id), nameContains = q)) +
                        find(Catalog.Query("movie", listOf(p.id), nameContains = q, kind = "episode"))
                }
                val res = withContext(Dispatchers.Default) {
                    val names = HashMap<String, String>()
                    fun nameOf(c: Channel) = names.getOrPut(c.key) { channelName(c) }
                    val stations = bestChannels(chs, sq, 50)
                        .map { Hit("channel", p.id, nameOf(it), groupName(it.group), it.logo, channelKey = it.key) }
                    val progs = bestPrograms(chs, sq, nowMs, 60) { c -> epgIdOf(c)?.let { g[it] }.orEmpty() }.map { (c, pr) ->
                        val whenText = if (pr.start <= nowMs) "On now" else "${dayLabel(pr.start)} ${fmtTime(pr.start)}"
                        Hit("program", p.id, pr.title + (pr.subtitle?.let { " · $it" } ?: ""), "${nameOf(c)} · $whenText", c.logo, channelKey = c.key)
                    }
                    // Best matches first (provider order kept within each).
                    val vodHits = vodHitList.map { it to com.avidviewer.tv.data.SearchText.score(it.name, sq) }
                        .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
                    PlaylistHits(
                        playlist = p,
                        stations = stations,
                        programs = progs,
                        movies = vodHits.filter { it.kind == "movie" }.take(50).map { Hit("movie", p.id, it.name, "Movie", it.logo, vod = it) },
                        series = vodHits.filter { it.kind != "movie" }.take(50).map { Hit(it.kind, p.id, it.name, if (it.kind == "series") "Series" else "Episode", it.logo, vod = it) },
                    )
                }
                out.add(res)
                searchResults = out.toList()
            }
            searchResults = out
            searchedFor = q
            searching = false
        }
    }

    fun dayLabel(ms: Long): String {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = this@AppViewModel.timeZone }
        val d = f.format(ms); val today = f.format(now); val tomorrow = f.format(now + 24 * 3600 * 1000L)
        return when (d) {
            today -> "Today"
            tomorrow -> "Tomorrow"
            else -> SimpleDateFormat("EEE", Locale.getDefault()).apply { timeZone = this@AppViewModel.timeZone }.format(ms)
        }
    }

    /**
     * Tunes a channel from any playlist, switching the active playlist first if needed.
     *
     * Dec 25, 2026 (owner: about 2 minutes on My List after choosing a category of a playlist with 19,745 channels): the
     * whole guide was read, and Sports matched again, before anything changed on screen. Now it's done once the channels
     * are in; the guide follows ([readGuideAfterSwitch]), first for [group] (or the category of [key]).
     * Nothing changes until everything the switch needs is ready, so one that's cancelled leaves the old playlist whole.
     */
    private suspend fun switchPlaylist(pid: String, group: String? = null, key: String? = null) {
        if (pid == activePlaylist()?.id || isLiveNow(pid)) return
        val p = shownPlaylists.firstOrNull { it.id == pid } ?: return
        if (!p.liveOn) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        switchWaitForTests?.invoke("channels")
        val chs = if (!isOn(p)) emptyList() else withContext(Dispatchers.IO) { liveReady(); live.channels(p.id) }
        val (distinct, merged) = combined(chs)
        guideAfterSwitch?.cancel()
        updatePrefs { it.copy(activePlaylist = p.id) }
        guide = emptyMap()
        guideHeld = 0L to 0L // nothing is held yet: a TV with a short guide reads the channels on screen meanwhile
        selectedGroup = null; currentKey = null
        showMerged(distinct, merged)
        readGuideAfterSwitch(p, group ?: channel(key)?.group ?: selectedGroup, t0)
    }

    private var guideAfterSwitch: Job? = null
    /** Tests: runs before a switch reads the playlist's "channels" and its "guide", to stand for a slow TV. */
    internal var switchWaitForTests: (suspend (String) -> Unit)? = null

    /** After [switchPlaylist]: the guide of [group]'s channels, then of the whole playlist, then Sports' channels. */
    private fun readGuideAfterSwitch(p: Playlist, group: String?, startedAt: Long) {
        fun after() = "%.1f s".format(Locale.US, (android.os.SystemClock.elapsedRealtime() - startedAt) / 1000.0)
        val channelsAfter = after()
        val n = rawCount
        val ids = channelsIn(group).mapNotNull { epgIdOf(it) }
        guideAfterSwitch = viewModelScope.launch {
            try {
                switchWaitForTests?.invoke("guide")
                val first = withContext(Dispatchers.IO) { guideWindow(p.id, ids) }
                if (p.id != activePlaylist()?.id || oneLive) return@launch
                guide = first
                val categoryAfter = after()
                val all = withContext(Dispatchers.IO) { guideWindow(p.id, null) }
                if (p.id != activePlaylist()?.id || oneLive) return@launch
                guide = all; noteGuideHeld()
                // No names: only how long each step took.
                playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Guide: another playlist opened, ${"%,d".format(Locale.US, n)} channels: " +
                    "channels after $channelsAfter · its category's listings after $categoryAfter · all listings after ${after()}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { trail("guide after a switch failed: ${e.javaClass.simpleName}") }
            rematchSports()
        }
    }

    // ---------------- left navigation ----------------
    /** Set when a screen is picked in the left menu; that screen's first item takes the highlight once. */
    var entryFocusFor by mutableStateOf<Screen?>(if (opensOnContinue()) Screen.CONTINUE else null)
    /** When the last remote button was pressed (so a late automatic highlight never overrides the viewer). */
    var lastKeyAt = 0L
    /** The last key pressed (Android key code). */
    var lastKeyCode = 0

    fun navSelect(target: Screen) {
        if (!screenAllowed(target) || (target == Screen.MANAGE && kidsMode)) return
        jumpedFrom = null; detailFrom = null
        // Going elsewhere while another playlist's category is still opening: it doesn't take the screen back later.
        if (openingGroup != null) { openingJob?.cancel(); openingGroup = null }
        // Dec 3, 2026 (owner): opening Continue watching also looks for new episodes (series not checked in 3 hours).
        if (target == Screen.CONTINUE) { refreshRecent(); if (android.os.Build.FINGERPRINT != "robolectric") checkSeriesForNewEpisodes(); screen = Screen.CONTINUE; navMode = NavMode.COLLAPSED; entryFocusFor = Screen.CONTINUE; cwFocusKey = null; cwFocusTick++; return }
        // Opened on Continue watching: the guide's preview starts when Live TV is first opened (only then: a stream
        // stopped because no video was on screen still waits for a channel to be picked).
        if ((target == Screen.GUIDE || target == Screen.LIVE) && previewDeferred) { previewDeferred = false; if (player.mediaItemCount == 0 && vodPlaying == null && currentKey != null) launchPreview(currentKey) }
        entryFocusFor = if (target == Screen.PLAYLISTS || target == Screen.MANAGE) Screen.SETTINGS else target
        val s = if (target == Screen.LIVE) Screen.GUIDE else target
        if (s == Screen.FAVORITES) {
            ensureFavoriteData()
            screen = Screen.GUIDE; selectedGroup = FAV_GROUP; navMode = NavMode.GROUPS; guideFocusTick++
            return
        }
        if (s == Screen.DISCOVER) { ensureVod(); openDiscover(); navMode = NavMode.COLLAPSED; return }
        if (s == Screen.MOVIES || s == Screen.SERIES) {
            closeVodDetail(returnFocus = false); ensureVod()
            // Dec 2, 2026 (owner): Movies and Series open on My List when it has titles of that kind.
            val kind = if (s == Screen.SERIES) "series" else "movie"
            if (prefs.myList.any { if (kind == "series") it.kind == "series" else it.kind != "series" }) vodCategory = vodCategory + (kind to "My List")
        }
        if (s == Screen.SPORTS) openSportsScreen() else {
            when (s) {
                Screen.SETTINGS -> { settingsSection = "playlists"; screen = s }
                Screen.MANAGE -> { settingsSection = "channels"; screen = Screen.SETTINGS }
                Screen.PLAYLISTS -> { settingsSection = "playlists"; screen = Screen.SETTINGS }
                else -> screen = s
            }
        }
        navMode = NavMode.COLLAPSED
        if (s == Screen.LIVE || s == Screen.GUIDE) {
            // Dec 2, 2026 (owner): Live TV opens on My List when it has channels.
            // Dec 3, 2026 (owner): with the My List card at the top of the list highlighted (not "All playlists").
            if (favoriteChannels().isNotEmpty()) {
                if (selectedGroup != FAV_GROUP) { selectedGroup = FAV_GROUP; guideFocusTick++ }
                navFocusKey = FAV_GROUP
            }
            expandedPlaylist = activePlaylist()?.id
            loadPlaylistGroups(expandedPlaylist)
        }
    }

    fun togglePlaylist(pid: String) {
        expandedPlaylist = if (expandedPlaylist == pid) null else pid
        loadPlaylistGroups(pid)
    }

    private fun loadPlaylistGroups(pid: String?) {
        val p = playlists.firstOrNull { it.id == pid } ?: return
        if (p.id == activePlaylist()?.id) { playlistGroups = playlistGroups + (p.id to groups()); return }
        viewModelScope.launch {
            val counts = if (!p.liveOn || !isOn(p)) emptyMap() else withContext(Dispatchers.IO) { liveReady(); live.groupCounts(p.id) }.toMap(LinkedHashMap())
            val list = counts.filterKeys { !isGroupHidden(p.id, it) }.map { (raw, n) -> GroupInfo(raw, groupName(raw), n, false) }
            playlistGroups = playlistGroups + (p.id to list)
        }
    }

    /** Picking a category: switch playlist if needed, hide the menu and show categories as the left nav. */
    /** ▶ from the category list: into the guide on the first channel on screen, or another category as OK opens it. */
    fun intoGuide(group: String) {
        if (group == FAV_GROUP || isListGroup(group)) ensureFavoriteData()
        if (group != selectedGroup) { chooseGroup(activePlaylist()?.id ?: "", group); return }
        if (channelsIn(group).isEmpty()) return
        // Nov 28, 2026 (owner): the channel you were last on in this category, not the first one on screen.
        guideFocusMode = GuideFocus.KEEP
        guideFocusTick++
    }

    /** A category of another playlist, chosen but not on screen yet: the guide says so instead of still showing the old one. */
    class Opening(val raw: String)
    var openingGroup by mutableStateOf<Opening?>(null); private set
    private var openingJob: Job? = null

    fun chooseGroup(pid: String, raw: String) {
        // BUG-045: OK on a category comes from the category list, not the suggestions row. A flag left set when
        // that row went away made the guide keep the highlight off the channels, so OK seemed to do nothing.
        suggestionsFocused = false
        openingJob?.cancel()
        val opening = if (pid.isEmpty() || isLiveNow(pid)) null else Opening(raw)
        openingGroup = opening
        openingJob = viewModelScope.launch {
            val same = raw == selectedGroup && (pid == activePlaylist()?.id || oneLive)
            try { switchPlaylist(pid, group = raw) } finally { if (openingGroup === opening) openingGroup = null }
            // A category seen before comes back on the channel it was on; a new one starts at its first channel.
            guideFocusMode = if (same || nav.has(guidePath(raw))) GuideFocus.KEEP else GuideFocus.TOP
            selectedGroup = raw
            navMode = NavMode.GROUPS
            guideFocusTick++
        }
    }

    /** Back walks up the navigation: categories → playlists → full menu → TV Guide. Returns false to let the app exit. */
    /** Which left-hand list has the highlight, so Back and Left know which layer the viewer is on. */
    var inGroupNav = false
    /**
     * The viewer is in the TV Guide itself (channels, programmes, preview): it then fills the screen. Set when the guide
     * takes the highlight; cleared only when the main menu, the playlist list or the category list takes it (Left/Back
     * also set [navFocusKey]). Leaving for full screen or a dialog doesn't clear it, so coming back doesn't first draw
     * the menu and categories and then fold them away (Nov 18 redraw audit, R-1). Starts set: the app opens in the guide.
     */
    var guideHasFocus by mutableStateOf(true)
    /** The guide is drawn full width (main menu and category list hidden): 2 hours across the screen. Worked out in the
     *  same frame as the layout, so the guide's time scale never lags a frame behind it (R-2). */
    val guideFullLayout: Boolean
        get() = (screen == Screen.LIVE || screen == Screen.GUIDE) && navMode == NavMode.GROUPS && selectedGroup != null &&
            guideHasFocus && navFocusKey == null
    /** The guide lost the highlight only for a moment: full screen, or a dialog about a channel (R-1). */
    fun guideAwayBriefly(): Boolean = screen == Screen.PLAYER || channelMenu != null || channelVersionPicker != null || matchingChannel != null || listPickerKey != null || recordAsk != null
    /** The width of the guide's programme area last measured, full width and not (R-3: the first frame uses it). */
    var guideGridWidthFull = 0f
    var guideGridWidthNarrow = 0f

    var inPlaylistTree = false
    /** Whether the highlight is inside a Settings section (not on the section list). */
    var settingsInContent = false
    /** Bumped when Back inside a Settings section should go to that section's row in the list. */
    var settingsBackTick by mutableStateOf(0); private set
    /** When Back was pressed at the top of the app; a second press within 2.5 s exits (NAV-11). */
    private var exitArmedAt = 0L
    /** A screen a jump started from (Search): Back from what it opened returns there (NAV-12). */
    var jumpedFrom: Screen? = null

    /** Nov 28, 2026: the main menu beside the screen; inside Live TV, Movies and Series only as its own step (board 67). */
    val railShown: Boolean get() = navMode == NavMode.FULL || screen !in setOf(Screen.GUIDE, Screen.LIVE, Screen.MOVIES, Screen.SERIES, Screen.RECORDINGS)

    /** Where the remote is in the layers (to tell whether a key already stepped back). */
    fun navSignature(): List<Any?> = listOf(screen, navMode, vodDetail?.key, discoverDetail, vodOnPoster, navFocusKey, vodCatFocus, settingsInContent)

    /** ▶ from the main menu on the screen in use: back into it where you were (the category), not its first item. */
    fun railIntoScreen(): Boolean = when (screen) {
        Screen.GUIDE, Screen.LIVE -> { navMode = NavMode.GROUPS; inGroupNav = true; navFocusKey = selectedGroup ?: FAV_GROUP; true }
        Screen.MOVIES, Screen.SERIES -> { navMode = NavMode.COLLAPSED; vodOnPoster = false; vodCatFocus++; true }
        else -> false
    }

    /** A category (raw name, ★ Favorites or a list) the left-hand list should highlight next; cleared once it has. */
    private var navFocusKeyState by mutableStateOf<String?>(null)
    var navFocusKey: String?
        get() = navFocusKeyState
        set(v) { if (v != null) navFocusSetAt = android.os.SystemClock.uptimeMillis(); navFocusKeyState = v }
    /** When a category was last asked to take the highlight (the guide doesn't cancel a request that young). */
    var navFocusSetAt = 0L

    /**
     * Back, one layer at a time: guide channels → the current category in the category list →
     * the same category in the playlist list → the main menu.
     */
    fun navBack(): Boolean = if (movingGroup != null || movingChannel != null || vodMovingCat != null) { movingGroup = null; movingChannel = null; vodMovingCat = null; true }
    // A movie or series page: back to its poster (◀ at its left edge has nothing to go to now the menu is hidden).
    else if ((screen == Screen.MOVIES || screen == Screen.SERIES) && vodDetail != null) { closeVodDetail(); true }
    else if (screen == Screen.RECORDINGS) { closeRecordings(); true }
    else if (screen == Screen.SETTINGS && settingsInContent) { settingsBackTick++; true }
    // Movies / Series: Back from the posters goes to the category list first (on the current category),
    // then the main menu. (It used to skip the category list.)
    else if ((screen == Screen.MOVIES || screen == Screen.SERIES) && vodDetail == null && vodOnPoster) { vodOnPoster = false; vodCatFocus++; true }
    else when (navMode) {
        NavMode.GROUPS -> {
            if (!inGroupNav && (screen == Screen.GUIDE || screen == Screen.LIVE) && selectedGroup != null) {
                navFocusKey = selectedGroup
            } else if ((screen == Screen.GUIDE || screen == Screen.LIVE) && !playlistStep) {
                // With one playlist the playlist list only repeats the same name, so Back from the categories goes
                // straight to the main menu: every Back press now visibly moves up a level (BUG-019, #7).
                inGroupNav = false; inPlaylistTree = false; navFocusKey = null; navMode = NavMode.FULL
            } else {
                inGroupNav = false
                navMode = NavMode.COLLAPSED
                expandedPlaylist = activePlaylist()?.id
                loadPlaylistGroups(expandedPlaylist)
                navFocusKey = selectedGroup
            }
            true
        }
        NavMode.COLLAPSED -> { inPlaylistTree = false; navFocusKey = null; navMode = NavMode.FULL; true }
        // Dec 19, 2026 (owner): Back on the main menu no longer jumps to Live TV's first category; it only asks for a
        // second Back to leave the app, on every screen.
        NavMode.FULL -> exitPressed()
    }

    /** Identifies a search result, so Back can put the highlight back on it. */
    fun hitId(h: Hit) = "hit|${h.playlistId}|${h.kind}|${h.channelKey ?: h.vod?.key}|${h.title}"
    private var lastHit: String? = null

    fun openHit(h: Hit) {
        // Dec 19, 2026 (owner): from Search only live TV plays at once; a movie, episode or series opens its page, and
        // Back from that page goes back to the results, on the result that was chosen.
        val fromSearch = screen == Screen.SEARCH
        if (fromSearch && h.kind in setOf("channel", "program")) { jumpedFrom = Screen.SEARCH; lastHit = hitId(h) }
        when (h.kind) {
            "channel", "program" -> viewModelScope.launch {
                switchPlaylist(h.playlistId, key = h.channelKey)
                openFullScreen(h.channelKey, PlayContext.GROUP)
            }
            "movie", "episode", "series" -> h.vod?.let {
                openVodDetail(it)
                if (fromSearch) { detailFrom = Screen.SEARCH; lastHit = hitId(h) }
            }
        }
    }

    fun openSeries(item: VodItem) {
        seriesOpen = item
        episodes = null
        val p = playlists.firstOrNull { it.id == item.playlistId } ?: return
        viewModelScope.launch {
            episodes = try {
                withContext(Dispatchers.IO) { episodesOf(p, item.seriesId ?: "") }.also { noteSeriesEpisodes(item, it) }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    fun closeSeries() { seriesOpen = null; episodes = null }

    fun playEpisode(e: Episode) {
        val s = seriesOpen ?: return
        playVod(VodItem(episodeKey(s, e), s.playlistId, "episode", "${s.name} · S${e.season} E${e.number} · ${e.title}", s.logo, e.url))
    }

    fun playVod(item: VodItem, fromStart: Boolean = false) {
        if (linkRequired) return // nothing plays until the device is linked (1.22.0)
        if (expiredBlocks(item.playlistId) { playVod(item, fromStart) }) return
        recordWatch()
        if (screen != Screen.PLAYER) lastScreen = screen
        if (!vodFallback) vodTried.clear()
        vodPlaying = item
        playerError = null; titlePlayed = false
        soundBackOn()
        soundTimingStarting(item.key, item.playlistId)
        playback.started(item.key, live = false)
        decoders.startingNow(item.key); decoderRetried = null
        if (plex.has(item)) {
            // The server is asked for the title's file first; the player starts once it answers.
            player.stop(); player.clearMediaItems()
            tracksChanged(androidx.media3.common.Tracks.EMPTY)
            screen = Screen.PLAYER
            plex.start(item, sharesWithPlex(item.playlistId)) { if (fromStart) 0L else resumeOf(item.key) }
            return
        }
        val at = if (fromStart) 0L else resumeOf(item.key)
        playback.openedAt(at)
        player.setMediaItem(MediaItem.fromUri(com.avidviewer.tv.data.ServerAddresses.move(item.url)), at)
        tracksChanged(androidx.media3.common.Tracks.EMPTY)
        player.prepare()
        player.playWhenReady = true
        screen = Screen.PLAYER
    }

    // ---------------- recording shows (Dec 25, 2026) ----------------
    /** A show chosen to be recorded, being asked how: its channel's key, and the show. */
    var recordAsk by mutableStateOf<Pair<String, Program>?>(null)
    /** The show Menu was pressed on in the guide; null on a channel's name. */
    var menuProgram by mutableStateOf<Program?>(null)

    private fun versionToRecord(key: String): Channel? = versionsOfChannel(key).let { it.getOrNull(versionNowPlaying(key) ?: preferredVersion(key)) ?: it.firstOrNull() }
    private fun playingPlaylist(): String? = vodPlaying?.playlistId ?: currentKey?.let { (channelVersions[it]?.getOrNull(versionPlaying)?.key ?: it).substringBefore(':') }

    fun recordShow(c: Channel, p: Program, early: Int = recordings.earlyMin, late: Int = recordings.lateMin) {
        val v = versionToRecord(c.key) ?: c
        recordings.record(c, channelName(c), ServerAddresses.move(v.url), v.key.substringBefore(':'), p, early, late)
    }
    /** Asked about every new episode of the show in [recordAsk], and not about that show only. */
    var recordEvery by mutableStateOf(false)
    fun askRecord(key: String, p: Program, every: Boolean = false) { recordEvery = every; recordAsk = key to p }
    /** Where [c]'s guide is: the playlist it's from, and its id there. Null without a guide that lists shows. */
    private fun guideAt(c: Channel): Pair<String, String>? {
        val g = if (epgIdOf(c) == null) guideFrom[c.key] ?: c else c
        return epgIdOf(g)?.takeIf { !it.startsWith(EventNames.ID_PREFIX) }?.let { g.key.substringBefore(':') to it }
    }
    fun canRecordEvery(c: Channel): Boolean = guideAt(c) != null
    private fun guideWeek(at: Pair<String, String>): List<Program> = live.guide(at.first, listOf(at.second), System.currentTimeMillis(), guideKeepTo())[at.second].orEmpty()
    private fun ruleFor(c: Channel, p: Program, early: Int, late: Int): com.avidviewer.tv.data.SeriesRule? {
        val at = guideAt(c) ?: return null
        val v = versionToRecord(c.key) ?: c
        return com.avidviewer.tv.data.SeriesRule(java.util.UUID.randomUUID().toString().take(12), p.title, c.key, channelName(c), ServerAddresses.move(v.url), v.key.substringBefore(':'),
            at.first, at.second, early * 60_000L, late * 60_000L, System.currentTimeMillis(), p.start)
    }
    /** What the guide gives to tell [p]'s new episodes by, and how many airings of them it has; null without a guide. */
    suspend fun seriesLook(c: Channel, p: Program): Pair<com.avidviewer.tv.data.SeriesPlan.How, Int>? {
        val rule = ruleFor(c, p, 0, 0) ?: return null
        return withContext(Dispatchers.IO) {
            val week = guideWeek(rule.guidePid to rule.guideId)
            com.avidviewer.tv.data.SeriesPlan.how(p.title, week) to com.avidviewer.tv.data.SeriesPlan.airings(rule, week).size
        }
    }
    fun recordEveryNew(c: Channel, p: Program, early: Int, late: Int) {
        val rule = ruleFor(c, p, early, late) ?: return
        recordings.recordEvery(rule)
        viewModelScope.launch {
            val week = withContext(Dispatchers.IO) { guideWeek(rule.guidePid to rule.guideId) }
            val shows = week.filter { com.avidviewer.tv.data.SeriesPlan.norm(it.title) == com.avidviewer.tv.data.SeriesPlan.norm(p.title) }
            // For the log, never a name: whether the guide's marks are worth going by.
            recordings.noteSeries("the channel's guide has ${week.size} shows, ${week.count { it.isNew }} marked new, ${week.count { it.repeat }} marked repeats; this show ${shows.size} times, ${shows.count { it.isNew }} new, ${shows.count { !it.subtitle.isNullOrBlank() }} with an episode name")
            planSeries()
        }
    }
    private var planningSeries = false
    /** Finds the episodes to record in the saved guide: after it's downloaded, after a change, and twice an hour. */
    private fun planSeries() {
        if (planningSeries) return
        planningSeries = true
        recordings.planAt = android.os.SystemClock.elapsedRealtime() + 30 * 60_000L
        // The channel as it is now, when it's loaded: its address and guide can change.
        val rules = recordings.recorder.series.map { r ->
            val c = anyChannel(r.channelKey)
            val at = c?.let { guideAt(it) }
            if (c == null || at == null) r else (versionToRecord(c.key) ?: c).let { v -> r.copy(channel = channelName(c), url = ServerAddresses.move(v.url), playlistId = v.key.substringBefore(':'), guidePid = at.first, guideId = at.second) }
        }
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { recordings.recorder.planSeries(rules, rules.associate { it.id to guideWeek(it.guidePid to it.guideId) }) } }
            finally { planningSeries = false }
        }
    }
    /** The channel being watched, until it's stopped. */
    fun recordOpen() {
        val c = channel(currentKey) ?: return
        val v = versionToRecord(c.key) ?: c
        recordings.recordOpen(c, channelName(c), ServerAddresses.move(v.url), v.key.substringBefore(':'), nowNext(c).first?.title ?: channelName(c))
    }
    fun playRecording(r: com.avidviewer.tv.data.Recording, fromStart: Boolean = false) { trail("recording played"); playVod(recordings.item(r), fromStart) }
    /** The channel a show is being recorded from. */
    fun watchRecording(p: com.avidviewer.tv.data.Planned) {
        dismissInUse(); playerError = null
        viewModelScope.launch { switchPlaylist(p.channelKey.substringBefore(':'), key = p.channelKey); openFullScreen(shownKey(p.channelKey) ?: p.channelKey, PlayContext.GROUP) }
    }
    fun stopRecordingAndWatch(p: com.avidviewer.tv.data.Planned) {
        recordings.remove(p)
        inUseQuiet = 0
        inUseJob?.cancel()
        // The provider takes a moment to free the stream; a refusal after that is tried again as usual.
        inUseJob = viewModelScope.launch { delay(1_500); playerError = null; player.prepare(); player.playWhenReady = true }
    }

    private var recordingsFrom = NavMode.GROUPS
    /** Live TV › Recordings. */
    fun openRecordings() {
        if (!recordingShown) return
        if (screen == Screen.PLAYER) { player.stop(); player.clearMediaItems(); recordWatch(); vodPlaying = null; streamParked = true; playerError = null }
        dismissInUse()
        recordingsFrom = if (navMode == NavMode.COLLAPSED && screen != Screen.CONTINUE) NavMode.COLLAPSED else NavMode.GROUPS
        navMode = recordingsFrom; navFocusKey = null
        recordings.focusTick++
        screen = Screen.RECORDINGS
    }
    /** Back to the list of Live TV it was opened from, on its entry. */
    fun closeRecordings() { screen = Screen.GUIDE; navMode = recordingsFrom; guideHasFocus = false; navFocusKey = REC_KEY }

    // ---------------- Plex (1.35.0) ----------------
    private val plexHub get() = com.avidviewer.tv.data.Plex.hub!!
    /** What the last contact with each Plex playlist's server gave, for Settings: null, or what's wrong. */
    var plexProblems by mutableStateOf<Map<String, String>>(emptyMap()); private set
    /** Plex playlists whose server answered the last time it was asked. */
    var plexReached by mutableStateOf<Set<String>>(emptySet()); private set
    /** Never titles, names or addresses. */
    private fun plexNote(text: String) = playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Plex: $text")

    internal val plex: PlexPlayback by lazy {
        PlexPlayback(viewModelScope, { com.avidviewer.tv.data.Plex.hub }, { player }, { vodPlaying },
            open = { item, at -> playerError = null; playback.openedAt(at); player.setMediaItem(item, at); player.prepare(); player.playWhenReady = true },
            place = { at -> playlists.firstOrNull { it.id == at.key.substringBefore(':') }?.let { mergePlexPlaces(it, listOf(at)) } },
            failed = { playerError = it }, notice = { showNotice(it, 5000) }, log = ::plexNote)
    }

    /** Adding or changing a Plex playlist in Settings. */
    val plexSetup: PlexSetup by lazy { PlexSetup(plexHub.api, viewModelScope, ::plexNote, ready = { savePlex(null) }) }
    fun openPlexSetup(p: Playlist?) = plexSetup.open(p?.plex, p?.let { plexHub.store.token(it.id) })

    /** The playlist saved last, for the list to land on. */
    var lastSavedPlaylist: String? = null; private set

    /** Saves what was chosen in [plexSetup]: a new playlist, or changes to [id]. */
    fun savePlex(id: String?) {
        val d = plexSetup.done() ?: return // the form says what's missing
        // Adding a server that's already there signs it in again, instead of a second copy of every title.
        val old = if (id != null) playlists.firstOrNull { it.id == id } ?: return else playlists.firstOrNull { it.plex?.serverId == d.source.serverId }
        // The profile adding it shares its progress with Plex, until another is chosen.
        val source = d.source.copy(watchProfile = if (old == null) profile.accountKey else old.plex?.watchProfile.orEmpty())
        // The server's own name is often a computer's: "Plex" says what it is.
        val name = d.server.name.trim().let { if (it.isEmpty()) "Plex" else if (it.contains("plex", ignoreCase = true)) it else "Plex ($it)" }
        val p = (old ?: Playlist(id = UUID.randomUUID().toString().take(8), name = name, type = "plex", liveOn = false, providerGuide = false)).copy(plex = source)
        val moved = old != null && old.plex?.serverId != source.serverId
        if (moved) plexHub.store.forget(p.id)
        plexHub.store.setToken(p.id, d.token)
        playlists = if (old == null) playlists + p else playlists.map { if (it.id == p.id) p else it }
        savePlaylists()
        plexHub.forget(p.id, all = true)
        plexProblems = plexProblems - p.id
        otherVod.remove(p.id)
        lastSavedPlaylist = p.id
        plexSetup.finished()
        plexNote(if (old == null) "added as a playlist, ${source.libraries.size} libraries" else "playlist changed, ${source.libraries.size} libraries")
        playlistSaved++
        if (old == null) showNotice("Plex is connected. ${p.name} is now in your playlists.", 6000)
        status = "Loading movies and series from ${p.name}…"
        viewModelScope.launch {
            // Titles of another server mean nothing here.
            if (moved) withContext(Dispatchers.IO) { catalog.delete(p.id) }
            val (movies, series, err) = ingestPlexVod(p)
            status = err ?: "Loaded from Plex: ${if (movies == 1) "1 movie" else "$movies movies"} and $series series."
            searchedFor = "" // the same search again finds its titles
            resetVod()
            refreshPlexPlaces(true)
        }
    }

    /** Whether the profile in use shares its places and watched marks with this playlist's Plex account. */
    private fun sharesWithPlex(pid: String) = playlists.firstOrNull { it.id == pid }?.plex?.sharesWith(profile) == true

    /** Shows or hides a Plex playlist for one profile. */
    fun setPlexProfile(pid: String, who: Profile, on: Boolean) {
        val p = playlists.firstOrNull { it.id == pid && it.isPlex } ?: return
        val seen = profiles.list.filter { if (it.id == who.id) on else p.visibleTo(it) }
        // Everyone: no list, so a profile added later sees it too.
        replacePlaylist(p.copy(profiles = if (seen.size == profiles.list.size) null else seen.map { it.accountKey }))
        resetVod()
    }

    /** The next choice of who shares progress with Plex: each profile that sees the playlist, then nobody. */
    fun nextPlexWatcher(pid: String) {
        val p = playlists.firstOrNull { it.id == pid } ?: return
        val src = p.plex ?: return
        val who = profiles.list.filter { p.visibleTo(it) }
        val next = who.getOrNull(who.indexOfFirst { src.sharesWith(it) } + 1)
        plexHub.store.setPlayedAt(pid, 0L) // the new profile gets all of it
        replacePlaylist(p.copy(plex = src.copy(watchProfile = next?.accountKey.orEmpty())))
        if (next != null) refreshPlexPlaces(true)
    }

    private fun plexSaid(p: Playlist, problem: com.avidviewer.tv.data.PlexProblem?) {
        val text = problem?.kind?.text
        if (text != plexProblems[p.id] && text != null) plexNote("library not reached: ${problem.kind.name.lowercase()}")
        plexProblems = if (text == null) plexProblems - p.id else plexProblems + (p.id to text)
        plexReached = if (text == null) plexReached + p.id else plexReached - p.id
    }

    /** Whether the playlist's libraries changed on the server since they were last loaded. */
    private suspend fun plexChanged(p: Playlist): Boolean = try {
        val now = withContext(Dispatchers.IO) { plexHub.stamp(p) }
        plexSaid(p, null)
        now != plexHub.store.stamp(p.id)
    } catch (e: com.avidviewer.tv.data.PlexProblem) { plexSaid(p, e); false }

    /** Loads a Plex playlist's titles into the catalog; the saved ones stay when the server can't be reached. */
    private suspend fun ingestPlexVod(p: Playlist): Triple<Int, Int, String?> {
        var counts = 0 to 0
        var stamp = ""
        val places = ArrayList<com.avidviewer.tv.data.PlexPlace>()
        // An empty library is a fine answer; an error isn't.
        val done = ingestVod(p.id, keep = { problem: com.avidviewer.tv.data.PlexProblem?, _ -> problem == null }) { add ->
            try {
                stamp = plexHub.stamp(p)
                counts = plexHub.load(p, add, places::add)
                null
            } catch (e: com.avidviewer.tv.data.PlexProblem) { e }
        }
        plexSaid(p, done.result)
        done.result?.let { return Triple(0, 0, it.kind.text) }
        plexHub.store.setStamp(p.id, stamp)
        plexNote("${counts.first} movies and ${counts.second} series loaded")
        mergePlexPlaces(p, places)
        return Triple(counts.first, counts.second, null)
    }

    private fun episodesOf(p: Playlist, seriesId: String): List<Episode> =
        if (p.isPlex) plexHub.episodes(p.id, seriesId) { } else XtreamVod.episodes(p, seriesId)

    private var plexPlacesAt = 0L
    private var plexPlacesJob: Job? = null
    /** Reads what was watched on Plex elsewhere, and sends marks still waiting. At most every 2 minutes unless [force]. */
    fun refreshPlexPlaces(force: Boolean = false) {
        val from = playlists.filter { it.plex?.watchProfile?.isNotEmpty() == true && it.enabled }
        val now = android.os.SystemClock.elapsedRealtime()
        if (from.isEmpty() || (!force && plexPlacesAt > 0 && now - plexPlacesAt < 2 * 60_000L)) return
        plexPlacesAt = now
        val before = plexPlacesJob
        plexPlacesJob = viewModelScope.launch {
            before?.join()
            for (p in from) try {
                mergePlexPlaces(p, withContext(Dispatchers.IO) { plexHub.sendWaiting(p.id); plexHub.played(p) })
            } catch (_: com.avidviewer.tv.data.PlexProblem) { } // said when the library is checked
        }
    }

    /**
     * Joins what Plex has into the profile that shares its progress: the newer of the two wins, title by title. (Nothing
     * is taken away here: a title marked unwatched on Plex keeps its mark in the app.)
     */
    private fun mergePlexPlaces(p: Playlist, places: List<com.avidviewer.tv.data.PlexPlace>) {
        val src = playlists.firstOrNull { it.id == p.id }?.plex ?: return
        val who = profiles.list.firstOrNull { src.sharesWith(it) } ?: return
        if (places.isEmpty()) return
        val here = who.id == profile.id
        val rm = (if (here) resume else store.loadResume(who.id)).toMutableMap()
        val ws = LinkedHashSet(if (here) watched else store.loadWatched(who.id))
        val inf = (if (here) placeInfo else store.loadPlaceInfo(who.id)).toMutableMap()
        var changed = false
        for (x in places.sortedBy { it.at }) {
            if ((inf[x.key]?.at ?: 0L) >= x.at) continue
            // What's playing now is this TV's to say.
            if (here && vodPlaying?.key == x.key && player.mediaItemCount > 0) continue
            // This TV's own report coming back.
            if (if (x.watched) x.key in ws && x.key !in rm else kotlin.math.abs((rm[x.key] ?: -60_000L) - x.posMs) < 15_000) continue
            if (x.watched) { rm.remove(x.key); ws.remove(x.key); ws.add(x.key) } else if (x.posMs > 60_000) rm[x.key] = x.posMs else continue
            inf[x.key] = com.avidviewer.tv.data.Store.PlaceInfo(x.durMs, x.at, "Plex")
            changed = true
        }
        if (!changed) return
        store.saveResume(rm, who.id); store.saveWatched(ws, who.id); store.savePlaceInfo(inf, who.id)
        if (here) { resume = rm; watched = ws; placeInfo = inf; vodVersion++ }
    }

    // ---------------- movies & series browsing ----------------
    fun resumeOf(key: String): Long = if (key.startsWith("rec:")) recordings.placeOf(profile.id, key.removePrefix("rec:")).coerceAtLeast(0L) else resume[key] ?: 0L

    /** Remembers where a movie or episode was stopped (cleared when nearly finished). */
    private fun saveResumePoint() {
        val item = vodPlaying ?: return
        // A Plex title that never got to the player: the place it had stays.
        if (plex.has(item) && player.mediaItemCount == 0) return
        val pos = player.currentPosition; val dur = player.duration
        // A recording's place stays on this TV.
        if (item.kind == Recordings.KIND) { recordings.keepPlace(profile.id, item.key.removePrefix("rec:"), pos, dur); return }
        val m = resume.toMutableMap()
        if (pos > 60_000 && (dur <= 0 || pos < dur * 0.95)) m[item.key] = pos else m.remove(item.key)
        resume = m
        store.saveResume(m)
        if (pos > 60_000) notePlace(item.key, dur) // 1.17.0: when it changed and how long it is, for the other TVs
        // Played to (nearly) the end: watched, so the series page opens on the next episode (BUG-020, #8).
        if (dur > 0 && pos >= dur * 0.95) { watched.remove(item.key); watched.add(item.key); store.saveWatched(watched) }
    }

    /** The key an episode of [series] is played (and remembered) under. */
    /**
     * An episode's key for its place and "watched": series, season, episode. (Up to 1.17.0 the series page used the
     * provider's episode id, which says nothing about the series: such episodes never reached Continue watching or
     * the account. Old keys move over when the series page loads, see [noteSeriesEpisodes].)
     */
    fun episodeKey(series: VodItem, e: Episode) = "${series.key}:${seasonNum(e.season)}:${e.number}"
    private fun seasonNum(s: String) = s.trim().toIntOrNull() ?: Regex("\\d+").find(s)?.value?.toIntOrNull() ?: 0

    fun isWatched(key: String) = key in watched

    /** The movie or episode playing reached its end: watched, and no place kept. */
    private fun markEndedWatched() {
        val v = vodPlaying ?: return
        if (v.kind == Recordings.KIND) { recordings.keepPlace(profile.id, v.key.removePrefix("rec:"), 1L, 1L); return }
        watched.remove(v.key); watched.add(v.key); store.saveWatched(watched)
        if (v.key in resume) { resume = resume - v.key; store.saveResume(resume) }
        notePlace(v.key, player.duration.coerceAtLeast(0L))
        vodVersion++
    }

    /** Whether [key] (a movie, or a series by its episodes) has been watched or stopped part-way on this profile. */
    private fun watchedCopy(key: String): Boolean = key in resume || resume.keys.any { it.startsWith("$key:") } || watched.any { it.startsWith("$key:") }

    /** For tests: what the player does when the movie or episode playing reaches its end. */
    internal fun endedForTests() = markEndedWatched()

    /** For tests: marks an episode watched to the end, as the player does. */
    internal fun markWatched(key: String) { watched.add(key); store.saveWatched(watched); notePlace(key, 0) }

    // ---------------- series: watched marks and the next episode (Nov 22, 2026, owner request) ----------------
    /** Menu (or hold OK) on an episode of the title page: its options. */
    var episodeMenu by mutableStateOf<Episode?>(null)

    /**
     * Marks [eps] of [series] watched (their places cleared) or not watched. Like a finished or removed episode,
     * it goes to the account with the next history sync, so the profile's other TVs follow.
     */
    fun setEpisodesWatched(series: VodItem, eps: List<Episode>, on: Boolean) {
        val keys = eps.map { episodeKey(series, it) }
        val now = System.currentTimeMillis()
        if (on) {
            resume = resume - keys.toSet()
            keys.forEach { watched.remove(it); watched.add(it) }
            placeInfo = placeInfo + keys.associateWith { com.avidviewer.tv.data.Store.PlaceInfo(placeInfo[it]?.dur ?: 0L, now, null) }
        } else {
            // Dec 8, 2026: the same episodes on the series' other copies too, since they count as one.
            val t = seriesTitles[series.key] ?: Tmdb.normalize(series.name)
            val se = eps.map { "${seasonNum(it.season)}:${it.number}" }.toSet()
            val others = watched.filter { k -> seriesOf(k)?.let { sk -> sk != series.key && seriesTitles[sk] == t && k.substring(sk.length + 1) in se } == true }
            watched.removeAll(keys.toSet() + others)
            placeInfo = placeInfo - keys.toSet() - others.toSet()
            watchedTitlesMemo = null
        }
        store.saveResume(resume); store.saveWatched(watched); store.savePlaceInfo(placeInfo)
        vodVersion++
        if (sharesWithPlex(series.playlistId)) {
            val ids = eps.mapNotNull { com.avidviewer.tv.data.Plex.ratingKey(it.url) }
            viewModelScope.launch(Dispatchers.IO) { plexHub.mark(series.playlistId, ids, on) }
        }
        val what = if (eps.size == 1) "S${eps[0].season} E${eps[0].number}" else "${eps.size} episodes"
        status = (if (on) "Marked $what as watched" else "Marked $what as not watched") + "."
    }

    /** The episodes of [season] on the title page, in order. */
    fun seasonEpisodes(season: String): List<Episode> = detailEpisodes.orEmpty().filter { it.season == season }

    /** The episode after the one playing, in season and episode order, when it was started from its title page. */
    fun nextEpisode(): Episode? {
        val v = vodPlaying?.takeIf { it.kind == "episode" } ?: return null
        val s = vodDetail?.takeIf { it.kind == "series" } ?: return null
        val eps = detailEpisodes?.sortedWith(compareBy<Episode>({ seasonNum(it.season) }, { it.number })) ?: return null
        val i = eps.indexOfFirst { episodeKey(s, it) == v.key }
        return if (i < 0) null else eps.getOrNull(i + 1)
    }

    /**
     * Whether the player offers ▶ Next episode: there's a next one, and this one ended or is in its last 2 minutes
     * (Dec 20, 2026, owner: 95 % came too early on long episodes; an episode under 4 minutes still uses 95 %).
     */
    fun nextEpisodeDue(pos: Long, dur: Long, ended: Boolean): Episode? {
        val due = ended || (dur > 0 && pos >= (if (dur > 4 * 60_000L) dur - 2 * 60_000L else (dur * 0.95).toLong()))
        return if (due) nextEpisode() else null
    }

    /** ▶ Next episode: this one is saved (watched), then the next starts (from its own place, if it has one). */
    fun playNextEpisode() {
        val e = nextEpisode() ?: return
        saveResumePoint()
        if (player.playbackState == Player.STATE_ENDED) markEndedWatched()
        trail("next episode")
        playDetailEpisode(e)
    }

    /**
     * Where a series page starts: Season 1, Episode 1 if nothing has been watched; otherwise the episode after
     * the last one watched to the end, or the one part-watched if that came later.
     */
    fun nextUpEpisode(series: VodItem, eps: List<Episode>): Episode? {
        if (eps.isEmpty()) return null
        // Nov 22, 2026 (owner): bias for the furthest episode (season and episode order) that's watched or part-way:
        // part-way opens itself; watched opens the next episode after it not watched yet (else the one after it).
        val ordered = eps.sortedWith(compareBy<Episode>({ seasonNum(it.season) }, { it.number }))
        val at = ordered.indexOfLast { isEpisodeWatched(series, it) || resumeOf(episodeKey(series, it)) > 0 }
        if (at < 0) return ordered.first()
        val e = ordered[at]
        if (resumeOf(episodeKey(series, e)) > 0) return e
        val after = ordered.drop(at + 1)
        return after.firstOrNull { !isEpisodeWatched(series, it) } ?: after.firstOrNull() ?: e
    }

    /** Every movie (or series) of the switched-on playlists, hidden ones included. */
    /** Playlists whose titles the Movies and Series screens show, in order. */
    private fun vodPids(): List<String> = vodPlaylists.map { it.id }

    private fun titles(q: com.avidviewer.tv.data.Catalog.Query): List<VodItem> = com.avidviewer.tv.data.PagedTitles(catalog, q)

    /** Every movie (or series) of the switched-on playlists, hidden ones included; read a page at a time. */
    fun vodAll(kind: String): List<VodItem> = vodAllMemo.getOrPut(kind) { Memo() }.get(vodVersion, vodPids().joinToString(",")) {
        titles(com.avidviewer.tv.data.Catalog.Query(vodKindKey(kind), vodPids(), includeHidden = true))
    }

    /**
     * Titles whose name contains every word of [q] (the Movies / Series search). When few do, near
     * matches follow once [loadVodNear] has found them: a typo ("godfathr") or a word left out.
     */
    fun vodSearch(kind: String, q: String): List<VodItem> {
        val t = q.trim()
        vodNear[kind]?.takeIf { it.first == t && it.third == vodVersion }?.second?.let { return it }
        val q = vodSearchQuery(kind, t)
        return vodSearchMemo.getOrPut(kind) { BgMemo(emptyList()) }.get(t, vodVersion, vodPids().joinToString(","), onScreen = { titles(q) }, readyNow = ::shownAtOnce, inBackground = { warmed(it) })
    }

    private fun vodSearchQuery(kind: String, t: String) =
        com.avidviewer.tv.data.Catalog.Query(vodKindKey(kind), vodPids(), nameContains = t, grouped = true)

    /** Per kind: the search, its titles with near matches (null: enough exact ones), and the catalog version. */
    private val vodNear = androidx.compose.runtime.mutableStateMapOf<String, Triple<String, List<VodItem>?, Int>>()

    /** The Movies / Series search box settled on [q]: look for near matches when fewer than 30 titles hold every word. */
    suspend fun loadVodNear(kind: String, q: String) {
        val t = q.trim()
        if (t.length < 2) return
        val version = vodVersion
        if (vodNear[kind]?.let { it.first == t && it.third == version } == true) return
        val query = vodSearchQuery(kind, t)
        val list = withContext(Dispatchers.IO) {
            runCatching {
                if (catalog.count(query) >= 30) null
                else {
                    val sq = com.avidviewer.tv.data.SearchText.prepare(t)
                    (catalog.page(query, 0, 30) + catalog.near(query, 100)).distinctBy { it.key }
                        .map { it to com.avidviewer.tv.data.SearchText.score(it.name, sq) }
                        .sortedByDescending { it.second }.map { it.first }
                }
            }.getOrNull()
        }
        vodNear[kind] = Triple(t, list, version)
    }

    /** List Editor: one playlist's categories of this kind with counts, hidden ones included. */
    fun vodEditorCategories(kind: String, pid: String): List<Pair<String, Int>> {
        @Suppress("UNUSED_VARIABLE") val v = vodVersion
        val rows = catalog.categories(vodKindKey(kind), listOf(pid), includeHidden = true)
        return orderVodCats(kind, rows.map { it.second }).map { c -> c to (rows.firstOrNull { it.second == c }?.third ?: 0) }
    }

    /** List Editor: the titles of one playlist's category, hidden ones included. */
    fun vodEditorTitles(kind: String, pid: String, cat: String, q: String = ""): List<VodItem> {
        @Suppress("UNUSED_VARIABLE") val v = vodVersion
        return titles(com.avidviewer.tv.data.Catalog.Query(vodKindKey(kind), listOf(pid), includeHidden = true, category = cat, nameContains = q.trim().ifBlank { null }))
    }

    /** "movie" or "series": the editor's name for a VOD kind. */
    fun vodKindKey(kind: String) = if (kind == "series") "series" else "movie"

    fun vodCatKey(kind: String, pid: String, cat: String) = vodKindKey(kind) + "|" + pid + "|" + cat

    fun isVodCatHidden(kind: String, pid: String, cat: String) = vodCatKey(kind, pid, cat).let { k ->
        k in prefs.vodHiddenCats || (kidsMode && (k !in profile.allowedVodCats || Kids.isAdult(cat)))
    }

    fun isVodHidden(v: VodItem) = v.key in prefs.vodHiddenTitles || isVodCatHidden(v.kind, v.playlistId, v.category.ifBlank { "Other" })

    /** What the Movies / Series screens show: hidden titles and categories left out. */
    fun vodOf(kind: String): List<VodItem> = vodOfMemo.getOrPut(kind) { BgMemo(emptyList()) }.get(vodVersion, vodPids().joinToString(","),
        onScreen = { titles(com.avidviewer.tv.data.Catalog.Query(vodKindKey(kind), vodPids(), grouped = true)) }, readyNow = ::shownAtOnce, inBackground = { warmed(it) })

    /** Whether the whole list for [kind] is still being counted (Movies says Loading… rather than "no titles"). */
    fun vodOfLoading(kind: String) = vodOfMemo[kind]?.loading == true

    fun vodCatName(kind: String, cat: String) = prefs.vodCatNames[vodKindKey(kind) + "|" + cat] ?: genreOf(cat)?.let { genreCatName(it) } ?: cat

    /** Orders category names by the user's order (new ones keep the provider's order, after). */
    fun orderVodCats(kind: String, names: List<String>): List<String> {
        val ord = prefs.vodCatOrder[vodKindKey(kind)] ?: return names
        return ord.filter { it in names } + names.filterNot { it in ord }
    }

    fun vodCategories(kind: String): List<Pair<String, Int>> = vodCatsMemo.getOrPut(kind) { BgMemo(emptyList()) }.get(vodVersion, vodPids().joinToString(","), prefs, genreVersion, kidsMode) {
        if (genresOn()) computeGenreCategories(kind) else computeVodCategories(kind)
    }

    // ---------------- Movies and Series by TMDB genre (Nov 21, 2026) ----------------
    /** Whether this profile lists TMDB genres in place of the provider's categories (never on a Kids profile). */
    fun genresOn(): Boolean = prefs.genreSort && !kidsMode && prefs.tmdbKeyEnc.isNotBlank()

    /** The genre id of a genre category ("genre:28"), or null for a provider category. */
    fun genreOf(cat: String): Int? = if (cat.startsWith(GENRE_CAT)) cat.removePrefix(GENRE_CAT).toIntOrNull() else null

    private fun genreCatName(id: Int) = when (id) {
        com.avidviewer.tv.data.Catalog.GENRE_OTHER -> "Other (not on TMDB)"
        com.avidviewer.tv.data.Catalog.GENRE_PENDING -> "Not sorted yet"
        com.avidviewer.tv.data.Catalog.GENRE_TRENDING -> "Trending this week"
        com.avidviewer.tv.data.Catalog.GENRE_TOP -> "Top rated"
        else -> com.avidviewer.tv.data.Art.genreLabel(id)
    }

    /**
     * Trending this week and Top rated (titles on the user's playlists), then the genres by name (or the user's
     * order), then Other, then titles not looked up yet. Each title counted once.
     */
    private fun computeGenreCategories(kind: String): List<Pair<String, Int>> {
        val g = vodKindKey(kind)
        val counts = runCatching { catalog.genreCounts(g, vodPids()) }.getOrDefault(emptyMap())
        val hidden = prefs.vodHiddenGenres
        val named = counts.filter { it.key > 0 && it.value > 0 && "$g|${it.key}" !in hidden }
            .map { GENRE_CAT + it.key }.sortedBy { vodCatName(kind, it).lowercase() }
        val other = com.avidviewer.tv.data.Catalog.GENRE_OTHER; val pending = com.avidviewer.tv.data.Catalog.GENRE_PENDING
        val head = listOf(com.avidviewer.tv.data.Catalog.GENRE_TRENDING, com.avidviewer.tv.data.Catalog.GENRE_TOP)
            .filter { (counts[it] ?: 0) > 0 && "$g|$it" !in hidden }.map { GENRE_CAT + it }
        val tail = listOfNotNull(
            (counts[other] ?: 0).takeIf { it > 0 && "$g|$other" !in hidden }?.let { GENRE_CAT + other },
            (counts[pending] ?: 0).takeIf { it > 0 }?.let { GENRE_CAT + pending },
        )
        return (head + orderVodCats(kind, named) + tail).map { it to (counts[genreOf(it)] ?: 0) }
    }

    /** Bumped as lookups are saved, so the genre list and counts follow. */
    var genreVersion by mutableStateOf(0); private set
    /** (titles sorted, all titles) while genres are being looked up; null when nothing is running. */
    var genreProgress by mutableStateOf<Pair<Int, Int>?>(null); private set
    private var genreJob: Job? = null
    /** Pause between TMDB lookups (tests: 0). */
    internal var genreDelayMs = 250L
    /** Looks a title up on TMDB: its genre ids, or null when TMDB has no match. Tests replace it. */
    internal var genreFinder: (key: String, name: String, type: String) -> com.avidviewer.tv.data.Catalog.GenreFound? = { key, name, type ->
        com.avidviewer.tv.data.Tmdb.find(key, name, type)?.let { com.avidviewer.tv.data.Catalog.GenreFound(it.genres, it.rating, it.votes, it.id) }
    }
    /** This week's trending titles' names, for "movie" or "tv". Tests replace it. */
    internal var trendingFinder: (key: String, type: String) -> List<String> = { key, type ->
        com.avidviewer.tv.data.Tmdb.trendingWeek(key, type).map { it.name }
    }
    private var trendingAt = 0L

    /** Turns sorting by genre on or off for this profile; on starts the lookups. */
    fun setGenreSort(on: Boolean) {
        updatePrefs { it.copy(genreSort = on) }
        vodCategory = vodCategory.mapValues { (_, c) -> if (c in VOD_SPECIALS) c else "All" }
        if (on) startGenreLookups() else { genreJob?.cancel(); genreProgress = null }
    }

    fun showHiddenGenres() = updatePrefs { it.copy(vodHiddenGenres = emptySet()) }

    /**
     * Looks up, newest first, every movie and series not sorted yet: one title at a time with a short pause, each
     * title once for all its copies. Only the title's name and year are sent, with the profile's own TMDB key; never
     * from a Kids profile. Stops when offline or refused, and carries on the next time Movies or Series opens.
     */
    fun startGenreLookups() {
        if (genreJob?.isActive == true || !genresOn()) return
        val key = tmdbKey(); if (key.isBlank()) return
        val pids = vodPids(); if (pids.isEmpty()) return
        genreJob = viewModelScope.launch {
            try {
                afterQuietStart()
                // Trending this week, at most every 6 hours (matched to the playlists by name).
                if (System.currentTimeMillis() - trendingAt > 6 * 3600_000L) withContext(Dispatchers.IO) {
                    runCatching {
                        val keys = listOf("movie" to "movie", "tv" to "series").flatMap { (type, g) ->
                            trendingFinder(key, type).map { g + "|" + com.avidviewer.tv.data.Tmdb.normalize(it) }.filter { !it.endsWith("|") }
                        }
                        catalog.saveTrending(keys); trendingAt = System.currentTimeMillis()
                    }
                }
                genreVersion++
                var batches = 0
                while (genresOn() && vodPids() == pids) {
                    ensureActive()
                    genreProgress = withContext(Dispatchers.IO) { runCatching { catalog.genreProgress(pids) }.getOrNull() }
                    // A batch at a time off the screen's thread; stops when offline or the key is refused.
                    val more = withContext(backgroundThread) {
                        val batch = runCatching { catalog.pendingGenres(pids, 40) }.getOrDefault(emptyList())
                        for (t in batch) {
                            ensureActive()
                            while (videoBusy) delay(5_000) // the TV's processor goes to the video first
                            val name = if (t.year.isNotBlank() && !t.name.contains("(" + t.year.take(4) + ")")) t.name + " (" + t.year.take(4) + ")" else t.name
                            val found = runCatching { genreFinder(key, name, if (t.group == "series") "tv" else "movie") }
                            if (found.isFailure) return@withContext false // try again next time
                            runCatching { catalog.saveGenres(t.gk, found.getOrNull()) }
                            if (genreDelayMs > 0) delay(genreDelayMs)
                        }
                        batch.isNotEmpty()
                    }
                    // Nov 26, 2026: copies TMDB matched to the same title show once (every 10 batches, and at the end).
                    if (++batches % 10 == 0 || !more) withContext(backgroundThread) { runCatching { catalog.regroupByTmdb(pids) } }
                    genreVersion++
                    if (!more) break
                }
            } finally {
                genreVersion++
                genreProgress = null
            }
        }
    }

    /** Tests: whether lookups are running. */
    internal fun genreLookupsRunning() = genreJob?.isActive == true

    private fun computeVodCategories(kind: String): List<Pair<String, Int>> {
        // Same category name in several playlists: one entry, counts added, first appearance first.
        val counts = LinkedHashMap<String, Int>()
        catalog.categories(vodKindKey(kind), vodPids(), includeHidden = false).forEach { (_, c, n) -> counts[c] = (counts[c] ?: 0) + n }
        return orderVodCats(kind, counts.keys.toList()).map { it to (counts[it] ?: 0) }
    }

    // ---- Movies / Series category Menu: rename, re-order, hide ----
    var vodCatMenu by mutableStateOf<Pair<String, String>?>(null)   // kind to category
    var vodMovingCat by mutableStateOf<Pair<String, String>?>(null)

    fun renameVodCat(kind: String, cat: String, name: String) = updatePrefs {
        val k = vodKindKey(kind) + "|" + cat
        it.copy(vodCatNames = if (name.isBlank() || name == cat) it.vodCatNames - k else it.vodCatNames + (k to name.trim()))
    }

    fun moveVodCatTo(kind: String, cat: String, index: Int) {
        val names = vodCategories(kind).map { it.first }.toMutableList()
        if (!names.remove(cat)) return
        names.add(index.coerceIn(0, names.size), cat)
        val k = vodKindKey(kind)
        val old = prefs.vodCatOrder[k] ?: emptyList()
        updatePrefs { it.copy(vodCatOrder = it.vodCatOrder + (k to (names + old.filterNot { n -> n in names }))) }
    }

    fun moveVodCatBy(kind: String, cat: String, delta: Int) {
        val i = vodCategories(kind).indexOfFirst { it.first == cat }
        if (i >= 0) moveVodCatTo(kind, cat, i + delta)
    }

    /** Hides a category everywhere it appears (in every playlist that has it). */
    fun hideVodCatEverywhere(kind: String, cat: String) {
        genreOf(cat)?.let { id ->
            updatePrefs { it.copy(vodHiddenGenres = it.vodHiddenGenres + (vodKindKey(kind) + "|" + id)) }
            if (vodCategory[kind] == cat) vodCategory = vodCategory + (kind to "All")
            return
        }
        val keys = catalog.playlistsWithCategory(vodKindKey(kind), cat).map { vodCatKey(kind, it, cat) }.toSet()
        updatePrefs { it.copy(vodHiddenCats = it.vodHiddenCats + keys) }
        if (vodCategory[kind] == cat) vodCategory = vodCategory + (kind to "All")
    }

    /** List Editor: show or hide many movie/series categories (keys from [vodCatKey]). */
    fun setVodCatsHidden(keys: Collection<String>, hidden: Boolean) =
        updatePrefs { it.copy(vodHiddenCats = if (hidden) it.vodHiddenCats + keys else it.vodHiddenCats - keys.toSet()) }

    /** List Editor: show or hide many movies/series. */
    fun setVodTitlesHidden(keys: Collection<String>, hidden: Boolean) =
        updatePrefs { it.copy(vodHiddenTitles = if (hidden) it.vodHiddenTitles + keys else it.vodHiddenTitles - keys.toSet()) }

    fun vodItems(kind: String): List<VodItem> = vodItemsNow(kind).also { ensureGrouped() }

    private fun vodItemsNow(kind: String): List<VodItem> =
        vodItemsMemo.getOrPut(kind) { BgMemo(emptyList()) }.get(vodVersion, vodPids().joinToString(","), prefs, vodCategory[kind] ?: "All", resume, genreVersion, vodSort, vodEnglishOnly, onScreen = { computeVodItems(kind) }, readyNow = ::shownAtOnce, inBackground = { warmed(it) })
    private fun computeVodItems(kind: String): List<VodItem> {
        val g = vodKindKey(kind)
        val en = vodEnglishOnly
        return when (val c = vodCategory[kind] ?: "All") {
            "All" -> titles(com.avidviewer.tv.data.Catalog.Query(g, vodPids(), grouped = true, sort = vodSort, englishOnly = en))
            "Recently added" -> titles(com.avidviewer.tv.data.Catalog.Query(g, vodPids(), newestFirst = true, limit = 200, grouped = true, englishOnly = en))
            "My List" -> prefs.myList.filter { if (kind == "series") it.kind == "series" else it.kind != "series" }
            "Continue watching" -> continueKeys().let { ks -> val at = ks.withIndex().associate { it.value to it.index }
                withLiveCard(catalog.byKeys(ks).filter { Catalog.group(it.kind) == g && !isVodHidden(it) }.sortedBy { at[it.key] ?: Int.MAX_VALUE }
                    // Nov 22, 2026 (owner): one entry per title, the copy (version) that was being watched, not another
                    // copy of it that's in My List.
                    .let { list -> list.groupBy { Tmdb.normalize(it.name) }.values.map { same -> same.firstOrNull { watchedCopy(it.key) } ?: same.first() }
                        .sortedBy { at[it.key] ?: Int.MAX_VALUE } }) }
            // Nov 26, 2026: Top rated keeps to its 100 here too (its count said 100; the list showed thousands).
            else -> if (genreOf(c) != null) titles(com.avidviewer.tv.data.Catalog.Query(g, vodPids(), grouped = true, genre = genreOf(c), sort = vodSort, englishOnly = en,
                    limit = if (genreOf(c) == com.avidviewer.tv.data.Catalog.GENRE_TOP) com.avidviewer.tv.data.Catalog.TOP_LIMIT else null))
                else synchronized(vodPrefetched) { vodPrefetched.remove(prefetchKey(kind, c)) } ?: titles(com.avidviewer.tv.data.Catalog.Query(g, vodPids(), category = c, grouped = true, sort = vodSort, englishOnly = en))
        }
    }

    // DATA-06: a category that keeps the highlight for a moment has its count and first page of posters read in the
    // background, so OK shows it at once. Moving on cancels it; only the last few are kept.
    private val vodPrefetched = object : LinkedHashMap<String, List<VodItem>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<VodItem>>?) = size > 3
    }
    private var vodPrefetchJob: Job? = null
    private fun prefetchKey(kind: String, cat: String) = "$kind|$cat|$vodVersion|${vodPids().joinToString(",")}|${prefs.vodHiddenTitles.size}|$vodSort|$vodEnglishOnly"

    fun prefetchVodCategory(kind: String, cat: String) {
        vodPrefetchJob?.cancel()
        if (genreOf(cat) != null) return
        val key = prefetchKey(kind, cat)
        if (synchronized(vodPrefetched) { key in vodPrefetched }) return
        val q = com.avidviewer.tv.data.Catalog.Query(vodKindKey(kind), vodPids(), category = cat, grouped = true, sort = vodSort, englishOnly = vodEnglishOnly)
        vodPrefetchJob = viewModelScope.launch {
            delay(250)
            val list = withContext(Dispatchers.IO) { titles(q).also { if (it.size > 0) it[0] } }
            if (prefetchKey(kind, cat) == key) synchronized(vodPrefetched) { vodPrefetched[key] = list }
        }
    }

    /** For tests: whether a category's first page has been read ahead. */
    internal fun vodPrefetchedFor(kind: String, cat: String) = prefetchKey(kind, cat) in vodPrefetched

    fun openVodDetail(item: VodItem) {
        if (item.kind == LIVE_KIND) { watchLiveCard(item); return }
        screen = if (item.kind == "series") Screen.SERIES else Screen.MOVIES
        if (navMode == NavMode.FULL || navMode == NavMode.GROUPS) navMode = NavMode.COLLAPSED
        vodDetail = item; vodInfo = null; detailEpisodes = null; detailSeason = null
        // A page opened afresh starts where the profile left off; the episode last played here only steers the
        // highlight when coming back from the player (the page stays open then).
        lastEpisode = null
        val p = playlists.firstOrNull { it.id == item.playlistId }
        if (p == null || p.isM3u) { vodInfo = VodInfo(); detailEpisodes = emptyList(); return }
        viewModelScope.launch {
            val places = ArrayList<com.avidviewer.tv.data.PlexPlace>()
            try {
                if (item.kind == "series") {
                    val (info, eps) = withContext(Dispatchers.IO) { if (p.isPlex) plexHub.seriesInfo(p.id, item.seriesId ?: "", places::add) else XtreamVod.seriesInfo(p, item.seriesId ?: "") }
                    mergePlexPlaces(p, places)
                    noteSeriesEpisodes(item, eps)
                    vodInfo = info; detailEpisodes = eps
                    // Coming back from an episode keeps its season; opening the page goes to the next one up.
                    val back = lastEpisode?.takeIf { l -> eps.any { it.key == l.key && it.season == l.season && it.number == l.number } }
                    detailSeason = (back ?: nextUpEpisode(item, eps))?.season ?: eps.firstOrNull()?.season
                } else {
                    vodInfo = withContext(Dispatchers.IO) { if (p.isPlex) plexHub.movieInfo(p.id, item.streamId ?: "", places::add) else XtreamVod.movieInfo(p, item.streamId ?: "") }
                    mergePlexPlaces(p, places)
                }
            } catch (e: Exception) {
                vodInfo = VodInfo(plot = (e as? com.avidviewer.tv.data.PlexProblem)?.kind?.text ?: "Details aren't available right now.")
                if (item.kind == "series") detailEpisodes = emptyList()
            }
        }
    }

    /** Closes a title's page; [returnFocus] puts the highlight back on its poster (not when leaving via the menu). */
    fun closeVodDetail(returnFocus: Boolean = true) {
        val had = vodDetail != null
        vodDetail = null; vodInfo = null; detailEpisodes = null; episodeMenu = null
        if (had && returnFocus && detailFrom == Screen.CONTINUE) { detailFrom = null; screen = Screen.CONTINUE; navMode = NavMode.COLLAPSED; cwFocusTick++; return }
        if (had && returnFocus && detailFrom == Screen.SEARCH) { detailFrom = null; screen = Screen.SEARCH; navMode = NavMode.COLLAPSED; navFocusKey = lastHit; return }
        if (!returnFocus) detailFrom = null
        if (had && returnFocus) vodFocusBack++
    }

    fun playDetailEpisode(e: Episode, fromStart: Boolean = false) {
        val s = vodDetail ?: return
        lastEpisode = e
        detailSeason = e.season // Back from the player (also after Next episode into a new season) shows its season
        playVod(VodItem(episodeKey(s, e), s.playlistId, "episode", "${s.name} · S${e.season} E${e.number} · ${e.title}", s.logo, e.url), fromStart)
    }

    fun seek(ms: Long, log: Boolean = true) {
        val d = player.duration
        val from = player.currentPosition
        val target = (from + ms).coerceAtLeast(0L).let { if (d > 0) it.coerceAtMost(d - 1000) else it }
        if (log) playback.skipped(from, target)
        player.seekTo(target)
    }

    // ---------------- no video on screen, no stream (Nov 21, 2026) ----------------
    /** Whether video is on screen: full screen, or the Guide or Sports with the preview (not with the main menu open). */
    private fun videoOnScreen(): Boolean = when (screen) {
        Screen.PLAYER -> true
        Screen.GUIDE, Screen.SPORTS -> navMode != NavMode.FULL
        else -> false
    }

    /** Twice a second: once no video has been on screen long enough, the live stream stops. */
    private fun watchVideoOnScreen() {
        viewModelScope.launch {
            var hiddenSince = 0L
            while (true) {
                delay(500)
                screenNow = (if (navMode == NavMode.FULL && screen != Screen.PLAYER) "the main menu over " else "") + screen.name.lowercase().replace('_', ' ')
                if (!stopWhenNoVideo || videoOnScreen() || streamParked || vodPlaying != null) { hiddenSince = 0L; continue }
                val now = android.os.SystemClock.uptimeMillis()
                if (hiddenSince == 0L) hiddenSince = now
                val menu = (screen == Screen.GUIDE || screen == Screen.SPORTS) && navMode == NavMode.FULL
                if (now - hiddenSince >= (if (menu) PARK_MENU_MS else PARK_SCREEN_MS)) { hiddenSince = 0L; parkStream() }
            }
        }
    }

    /** Waits for the end of the quiet start (Nov 21, 2026). */
    internal suspend fun afterQuietStart() = quietStartDone.await()

    private fun markStart(label: String) { startupMarks.add(label to android.os.SystemClock.uptimeMillis() - startedUptime) }

    /**
     * Start-up work, one job at a time ([backgroundTurn]); its time goes in the playback log's start-up entry while
     * the first round after the quiet start runs. [now]: a download the viewer asked for doesn't wait its turn.
     */
    private suspend fun inTurn(label: String, now: Boolean = false, block: suspend () -> Unit) {
        if (now) { block(); return }
        backgroundTurn.withLock {
            val t = android.os.SystemClock.uptimeMillis()
            try { block() } finally {
                if (!startupLogged) startupJobs.add("$label ${secs(android.os.SystemClock.uptimeMillis() - t)}")
            }
        }
    }
    private val startupJobs = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile private var startupLogged = false
    private fun secs(ms: Long) = if (ms < 10_000) String.format(java.util.Locale.US, "%.1f s", ms / 1000.0) else "${ms / 1000} s"

    /** Ends the quiet start once the video has played steadily, nothing has played for a while, or at the latest. */
    private fun watchQuietStart() {
        if ((android.os.Build.FINGERPRINT == "robolectric" && !quietStartInTests) || playlists.none { it.enabled }) { quietStartDone.complete(Unit); return }
        viewModelScope.launch {
            var playingFrom = 0L
            var why: String? = null
            while (why == null) {
                delay(500)
                val now = android.os.SystemClock.uptimeMillis(); val since = now - startedUptime
                val steady = player.isPlaying && playerError == null
                playingFrom = if (steady) (if (playingFrom == 0L) now else playingFrom) else 0L
                val nothing = player.mediaItemCount == 0 || playerError != null || streamParked || choosingProfile || linkRequired
                why = when {
                    playingFrom > 0 && now - playingFrom >= QUIET_PLAYING_MS -> "the video played steadily for ${QUIET_PLAYING_MS / 1000} s"
                    nothing && since >= QUIET_IDLE_MS -> "nothing was playing"
                    since >= QUIET_MAX_MS -> "${QUIET_MAX_MS / 1000} s passed"
                    else -> null
                }
            }
            markStart("quiet start over")
            quietStartDone.complete(Unit)
            val marks = startupMarks.toList().joinToString(" · ") { "${it.first} ${secs(it.second)}" }
            val pic = if (firstPictureAt > 0) " · first picture ${secs(firstPictureAt)}" else ""
            playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "Start-up: $marks$pic ($why)")
        }
    }

    /** After the first round of downloads: how long each start-up job took, in the playback log. */
    private fun logStartupWork() {
        if (startupLogged || !quietStartDone.isCompleted) return
        startupLogged = true
        val jobs = startupJobs.toList()
        if (jobs.isEmpty()) return
        playbackLog.add(com.avidviewer.tv.data.PlaybackLog.DEVICE, "", "After start-up, one at a time: " + jobs.joinToString(" · ") +
            " · all done ${secs(android.os.SystemClock.uptimeMillis() - startedUptime)} after start")
    }

    /** Stops the live stream (the channel is remembered, so OK on it plays it again). */
    private fun parkStream() {
        if (player.mediaItemCount == 0 && !isStreaming()) return
        trail("stream stopped: no video on screen ($screenNow)")
        recordWatch()
        playback.finished()
        player.stop(); player.clearMediaItems()
        liveRewind.left()
        streamParked = true
    }

    /** How long a channel is watched before it counts as the last channel (shorter in tests). */
    internal var lastChannelMs = 10_000L

    private fun start(c: Channel) {
        streamParked = false
        if (choosingProfile || linkRequired) { currentKey = c.key; return } // nothing plays behind Who's watching? or Link this device
        if (!channelAllowed(c)) return
        if (expiredBlocks(c.key.substringBefore(':')) { start(c) }) { currentKey = c.key; return }
        // Dec 8, 2026: the channel being left becomes the last channel once it was watched 10 s.
        curLive?.let { was -> if (!swapping && was.key != c.key && System.currentTimeMillis() - curSince >= lastChannelMs) lastLive = was }
        recordWatch()
        vodPlaying = null
        currentKey = c.key
        playerError = null
        // Nov 28, 2026: a combined channel plays its best version first (the shown channel is that version), or the
        // version chosen for it in the guide (Nov 29).
        val vs = channelVersions[c.key]
        // A channel being recorded plays the version that's recorded, over the same connection.
        val recorded = recordings.recorder.active?.takeIf { it.plan.channelKey == c.key }?.url?.let { u -> vs?.indexOfFirst { ServerAddresses.move(it.url) == u } }?.takeIf { it >= 0 }
        versionPlaying = recorded ?: vs?.indexOfFirst { it.key == prefs.liveVersions[c.key] }?.takeIf { it >= 0 } ?: savedCopyIndex(c.key).takeIf { it > 0 } ?: 0
        versionsTried = mutableSetOf(versionPlaying)
        watchVersionStart(c.key)
        val item = liveItem(vs?.getOrNull(versionPlaying)?.url ?: c.url)
        soundBackOn()
        // Dec 18, 2026: kept for the stream that plays (a combined channel's shown key can change between runs).
        (vs?.getOrNull(versionPlaying)?.key ?: c.key).let { k -> soundTimingStarting(k, k.substringBefore(':'), c.key) }
        playback.started(c.key, live = true)
        decoders.startingNow(c.key); decoderRetried = null
        player.setMediaItem(item)
        tracksChanged(androidx.media3.common.Tracks.EMPTY) // this channel's own choices (captions on/off) from the start
        player.prepare()
        player.playWhenReady = true
        watchKey = c.key; watchStart = System.currentTimeMillis()
        curLive = LastLive(c.key, playContext, selectedGroup, sportsPlayGame, sportsPlayLeague); curSince = watchStart
        updatePrefs { it.copy(lastChannel = c.key) }
    }

    // ---------------- last channel (Dec 8, 2026) ----------------
    /** A live channel and where it was watched from, so Channel Up/Down carry on there after a swap. */
    data class LastLive(val key: String, val ctx: PlayContext, val group: String?, val game: String?, val league: String?)
    /**
     * The owner (like TiviMate): ▶ in live full screen (or a remote's Last/Recall button) swaps between this channel
     * and the one before it. A channel counts as the last one once it was watched 10 s, so flipping past channels
     * doesn't replace it. Per profile, on this TV, until the app closes.
     */
    var lastLive by mutableStateOf<LastLive?>(null); private set
    private var curLive: LastLive? = null
    private var curSince = 0L
    private var swapping = false

    fun swapToLast(): Boolean {
        val l = lastLive ?: run { flashOsd("No last channel yet. Watch another channel for 10 seconds, then press ▶ to swap."); return false }
        val c = channel(l.key) ?: run { lastLive = null; flashOsd("The last channel isn't in this profile's playlists any more."); return false }
        val back = curLive?.takeIf { it.key == currentKey }
        playContext = l.ctx
        selectedGroup = l.group
        if (l.ctx == PlayContext.SPORTS) { sportsPlayGame = l.game; l.league?.let { sportsPlayLeague = it } }
        swapping = true
        try { start(c) } finally { swapping = false }
        if (currentKey != c.key) return false // not allowed or the subscription has ended (start said why)
        lastLive = back
        flashOsd("Last channel · " + contextLabel())
        return true
    }

    // ---------------- picture & sound (Menu in full screen) ----------------
    /** The full-screen Picture & sound panel is open. */
    var avPanel by mutableStateOf(false)
    /** Audio and caption tracks of what's playing (from the player). */
    var audioTracks by mutableStateOf<List<com.avidviewer.tv.data.AvTrack>>(emptyList()); private set
    var captionTracks by mutableStateOf<List<com.avidviewer.tv.data.AvTrack>>(emptyList()); private set
    private var lastTracks: androidx.media3.common.Tracks = androidx.media3.common.Tracks.EMPTY

    /** What the panel's choices are saved under: the movie playing, the series of an episode, else the channel. */
    fun avKey(): String? = vodPlaying?.let { v -> if (v.kind == "episode") v.key.substringBeforeLast(':').substringBeforeLast(':') else v.key } ?: currentKey

    /** The choices in force for [key]: its own, then the default for all. */
    fun avFor(key: String?): com.avidviewer.tv.data.AvChoice =
        (key?.let { prefs.avChannels[it] } ?: com.avidviewer.tv.data.AvChoice()).over(prefs.avDefault)

    fun hasOwnAv(key: String?): Boolean = key != null && prefs.avChannels[key]?.isEmpty == false

    fun screenFormat(): com.avidviewer.tv.data.ScreenFormat =
        com.avidviewer.tv.data.ScreenFormat.of(avFor(avKey()).format) ?: com.avidviewer.tv.data.ScreenFormat.AUTO

    /** Saves a change for the channel playing, or for all channels (the panel's "Save for" choice). */
    private fun changeAv(f: (com.avidviewer.tv.data.AvChoice) -> com.avidviewer.tv.data.AvChoice) {
        val key = avKey()
        updatePrefs { p ->
            if (p.avForAll || key == null) p.copy(avDefault = f(p.avDefault))
            else {
                val mine = f(p.avChannels[key] ?: com.avidviewer.tv.data.AvChoice())
                p.copy(avChannels = if (mine.isEmpty) p.avChannels - key else p.avChannels + (key to mine))
            }
        }
        applyTracks()
    }

    fun setScreenFormat(f: com.avidviewer.tv.data.ScreenFormat) {
        changeAv { it.copy(format = f.id) }
        flashOsd("Screen format: ${f.label}")
    }

    /** [t] null = the stream's own choice. */
    fun setAudioTrack(t: com.avidviewer.tv.data.AvTrack?) {
        changeAv { it.copy(audio = t?.let { com.avidviewer.tv.data.Av.signature(it) }) }
        flashOsd("Audio: " + (t?.let { com.avidviewer.tv.data.Av.describe(it, audioTracks) } ?: "Automatic"))
    }

    /** Stands for "captions on, whichever track there is" (before any is found). */
    val anyCaptions = com.avidviewer.tv.data.AvTrack(audio = false, group = -1, index = -1, lang = null, label = null, channels = 0, mime = null, roles = 0, selected = false)

    /** [t] null = captions off; [anyCaptions] = on, the first track found. */
    fun setCaptions(t: com.avidviewer.tv.data.AvTrack?) {
        val sig = t?.takeIf { it !== anyCaptions }?.let { com.avidviewer.tv.data.Av.signature(it) }
        changeAv { it.copy(captions = t != null, captionTrack = sig) }
        flashOsd("Closed captions: " + when { t == null -> "Off"; t === anyCaptions -> "On"; else -> com.avidviewer.tv.data.Av.describe(t, captionTracks) })
    }

    fun setCaptionStyle(st: com.avidviewer.tv.data.CaptionStyle) = updatePrefs { it.copy(captionStyle = st) }

    fun setAvForAll(all: Boolean) = updatePrefs { it.copy(avForAll = all) }

    /** The channel playing goes back to the choices for all channels. */
    fun resetAvForChannel() {
        val key = avKey() ?: return
        updatePrefs { it.copy(avChannels = it.avChannels - key) }
        applyTracks()
        flashOsd("Back to the settings for all channels")
    }

    /** Reads the player's audio and caption tracks, then applies the saved choices to them. */
    internal fun tracksChanged(tracks: androidx.media3.common.Tracks) {
        lastTracks = tracks
        val audio = ArrayList<com.avidviewer.tv.data.AvTrack>()
        val text = ArrayList<com.avidviewer.tv.data.AvTrack>()
        tracks.groups.forEachIndexed { gi, g ->
            val type = g.type
            if (type != androidx.media3.common.C.TRACK_TYPE_AUDIO && type != androidx.media3.common.C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val t = com.avidviewer.tv.data.AvTrack(
                    audio = type == androidx.media3.common.C.TRACK_TYPE_AUDIO, group = gi, index = i,
                    lang = f.language, label = f.label, channels = f.channelCount, mime = f.sampleMimeType ?: f.codecs,
                    roles = f.roleFlags, selected = g.isTrackSelected(i), cc = f.accessibilityChannel,
                )
                if (t.audio) audio.add(t) else text.add(t)
            }
        }
        audioTracks = audio
        captionTracks = text
        applyTracks()
        plex.tracks(tracks)
    }

    /** Puts the saved audio track and captions on the player (only when something would change). */
    @OptIn(UnstableApi::class)
    private fun applyTracks() {
        val want = avFor(avKey())
        val groups = lastTracks.groups
        val b = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
        com.avidviewer.tv.data.Av.pick(audioTracks, want.audio)?.let { t ->
            groups.getOrNull(t.group)?.let { b.setOverrideForType(androidx.media3.common.TrackSelectionOverride(it.mediaTrackGroup, t.index)) }
        }
        if (want.captions == true) {
            b.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
            val t = com.avidviewer.tv.data.Av.pick(captionTracks, want.captionTrack) ?: captionTracks.firstOrNull()
            t?.let { groups.getOrNull(it.group)?.let { g -> b.setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, it.index)) } }
        } else b.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
        val next = b.build()
        if (next != player.trackSelectionParameters) player.trackSelectionParameters = next
    }

    /** The audio track and captions playing now (for the panel). */
    fun currentAudio(): com.avidviewer.tv.data.AvTrack? =
        avFor(avKey()).audio?.let { com.avidviewer.tv.data.Av.pick(audioTracks, it) } ?: audioTracks.firstOrNull { it.selected }

    fun currentCaptions(): com.avidviewer.tv.data.AvTrack? =
        if (avFor(avKey()).captions != true) null else com.avidviewer.tv.data.Av.pick(captionTracks, avFor(avKey()).captionTrack) ?: captionTracks.firstOrNull()

    /**
     * Reopens the stream: a live channel at the live point, a movie or episode where it was. The picture is back
     * in a second or two, instead of staying frozen.
     */
    private fun reconnectStream(live: Boolean, full: Boolean = false, otherDecoder: Boolean = false) {
        if (otherDecoder) playingKey()?.let { decoders.switch(it) }
        // Paused or behind live: the same moment again from the copy, not the live point.
        if (live && liveRewind.again()) return
        soundAfterTrouble()
        val pos = player.currentPosition
        player.stop()
        // #23: a second reconnect within a minute starts the player afresh with the same stream (decoders and all).
        if (full) player.currentMediaItem?.let { item -> player.clearMediaItems(); player.setMediaItem(item) }
        player.prepare()
        if (live) player.seekToDefaultPosition() else player.seekTo(pos)
        player.playWhenReady = true
        showNotice("Reconnecting…", 2000)
    }

    // ---------------- versions of a combined channel (Nov 28, 2026) ----------------
    /** Which version of the playing channel plays now (0 = the best one). */
    var versionPlaying by mutableIntStateOf(0); private set
    private var versionWatch: Job? = null
    @Volatile private var pictureAt = 0L

    private fun liveItem(url0: String) = ServerAddresses.move(url0).let { url -> MediaItem.Builder().setUri(url).apply {
        if (url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        recordings.recorder.shared.live = url
        liveRewind.starting(url)
    }.build() }

    /** A combined channel that shows no picture within 8 s of starting goes on to its next version. */
    private fun watchVersionStart(key: String) {
        versionWatch?.cancel()
        if ((channelVersions[key]?.size ?: 0) < 2) return
        val since = android.os.SystemClock.uptimeMillis()
        versionWatch = viewModelScope.launch {
            delay(8_000)
            if (currentKey == key && vodPlaying == null && pictureAt < since && !streamParked) tryNextVersion("it didn't start in 8 s")
        }
    }

    /** The versions of the playing channel tried since it started (a chosen version starts part-way down the list). */
    private var versionsTried = mutableSetOf(0)

    /** Plays the playing channel's next version not tried yet, if any; false when there's none left. */
    private fun tryNextVersion(why: String): Boolean {
        val key = currentKey ?: return false
        val vs = channelVersions[key] ?: return false
        val next = vs.indices.firstOrNull { it !in versionsTried } ?: return false
        versionsTried.add(next)
        versionPlaying = next
        val v = vs[next]
        trail("version ${next + 1} of ${vs.size}: $why")
        playerError = null
        player.setMediaItem(liveItem(v.url))
        player.prepare()
        player.playWhenReady = true
        showNotice("Trying another version (${com.avidviewer.tv.data.ChannelMerge.versionLabel(v)})…", 3000)
        watchVersionStart(key)
        return true
    }

    // ---------------- choosing a version in the guide (Nov 29, 2026, owner: like Movies and Series) ----------------
    /** The channel whose versions are being chosen from (Menu › Versions on a channel). */
    var channelVersionPicker by mutableStateOf<String?>(null)

    /** Every version of the channel [key] (the channel alone when it has one). */
    fun versionsOfChannel(key: String): List<Channel> = channelVersions[key] ?: listOfNotNull(channel(key))

    /** The version [key] plays first: the one chosen for it, else the best (index into [versionsOfChannel]). */
    fun preferredVersion(key: String): Int = channelVersions[key]?.indexOfFirst { it.key == prefs.liveVersions[key] }?.takeIf { it >= 0 } ?: savedCopyIndex(key).takeIf { it > 0 } ?: 0

    /** Which version of [key] is playing now, or null when [key] isn't playing. */
    fun versionNowPlaying(key: String): Int? = if (currentKey == key && vodPlaying == null && !streamParked) versionPlaying else null

    /** A version's line: its quality and the playlist it's from ("FHD · Home TV"). */
    fun versionText(v: Channel): String = listOf(com.avidviewer.tv.data.ChannelMerge.versionLabel(v).takeIf { it != v.name }, playlistName(v))
        .filter { !it.isNullOrBlank() }.joinToString(" · ")

    /**
     * Plays version [index] of channel [key] and keeps it as the channel's choice (on every start from then on, until
     * another is chosen; the best version again clears the choice). If it fails, the others are tried as usual.
     */
    fun chooseChannelVersion(key: String, index: Int) {
        val vs = channelVersions[key] ?: return
        val v = vs.getOrNull(index) ?: return
        val usual = savedCopyIndex(key).takeIf { it > 0 } ?: 0 // the version it plays anyway: no choice to keep
        updatePrefs { p -> p.copy(liveVersions = if (index == usual) p.liveVersions - key else (p.liveVersions + (key to v.key)).let { m -> if (m.size > 300) m.entries.drop(m.size - 300).associate { it.toPair() } else m }) }
        channelVersionPicker = null
        trail("version ${index + 1} of ${vs.size} chosen")
        if (currentKey == key && vodPlaying == null && !streamParked) {
            versionPlaying = index
            versionsTried = mutableSetOf(index)
            playerError = null
            player.setMediaItem(liveItem(v.url))
            player.prepare()
            player.playWhenReady = true
            watchVersionStart(key)
            showNotice("Playing ${versionText(v).ifBlank { v.name }}", 2500)
        } else channel(key)?.let { start(it) }
    }

    private fun playerFailed(error: PlaybackException) {
        if (liveRewind.failed()) return
        if (recoverFromStuckPlayer(error)) return
        if (plex.handled(error, badFile = isFormatError(error.errorCode))) return
        if (recoverFromDecoderError(error)) return
        if (com.avidviewer.tv.data.Decoders.isDecoderError(error.errorCode) && plex.handled(error, badFile = true)) return
        if (retryConnection(error)) return
        // Nov 28, 2026: a combined channel tries its next version before showing the error.
        // While waiting for another device to stop (HTTP 458), the same answer is expected: no other copy, no new message.
        if (inUse?.stopping == true && streamsInUse(error)) return
        if (vodPlaying == null && tryNextVersion("it failed (${error.errorCodeName})")) return
        // #58 (Dec 8, 2026): a movie whose file this TV can't read plays another copy of it, when there is one.
        if (vodPlaying != null && tryOtherCopy(error)) return
        if (streamsInUse(error)) return
        val (text, refused) = playErrorText(error)
        playerError = if (vodPlaying == null) text else
            plex.words(error, isFormatError(error.errorCode) || com.avidviewer.tv.data.Decoders.isDecoderError(error.errorCode)) ?: vodErrorText(error, text)
        // #29: a live channel the provider refused (or whose server can't be found) is marked in the guide.
        if (refused && vodPlaying == null) currentKey?.let { noteFailedChannel(it, true) }
    }
    internal fun playerFailedForTests(error: PlaybackException) = playerFailed(error)

    /** Connection tries since the stream last played (Dec 16, 2026). */
    private var connectTries = 0
    /** The stream the tries are for: another one starts over. */
    private var connectTriesFor: android.net.Uri? = null
    private var connectRetryJob: Job? = null

    /**
     * Dec 16, 2026 (owner's TV, ERROR_CODE_IO_NETWORK_CONNECTION_FAILED): a stream whose connection fails is tried again
     * quietly, 3 times over about 10 s (1, 3 and 6 s apart), before the viewer is told: most of these are a moment's
     * drop at the provider or on the TV's network.
     */
    private fun retryConnection(error: PlaybackException): Boolean {
        if (error.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) return false
        val p = player
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: return false
        if (uri != connectTriesFor) { connectTriesFor = uri; connectTries = 0 }
        if (connectTries >= CONNECT_RETRIES.size) return false
        val wait = CONNECT_RETRIES[connectTries++]
        val why = (error.cause as? java.io.IOException)?.let { PlaybackMonitor.describe(it) } ?: error.errorCodeName
        playback.connectRetry(connectTries, CONNECT_RETRIES.size, why)
        trail("connection failed ($why): try $connectTries again in ${wait / 1000} s")
        val live = vodPlaying == null
        val pos = p.currentPosition
        connectRetryJob?.cancel()
        connectRetryJob = viewModelScope.launch {
            delay(wait)
            // Another channel or title since: nothing to do.
            if (player !== p || p.currentMediaItem?.localConfiguration?.uri != uri) return@launch
            p.prepare()
            if (!live && pos > 0) p.seekTo(pos)
            p.playWhenReady = true
        }
        return true
    }

    /**
     * Dec 16, 2026 (owner): "in use on another device": the provider answered HTTP 458 (a subscription that allows one
     * stream, already playing elsewhere). [others]: this account's devices playing that playlist now, as "Name (profile)";
     * null while being looked up, or when this TV can't ask (not linked, or a playlist typed on this TV).
     */
    data class InUse(val playlist: String, val others: List<String>?, val stopping: Boolean = false, val gaveUp: Boolean = false,
                     /** Trying again by itself every 10 s (Dec 17, 2026). */ val retrying: Boolean = false)
    var inUse by mutableStateOf<InUse?>(null); private set
    private var inUseJob: Job? = null

    /** Quiet tries after a 458 before the message, reset once a stream plays or another starts (Dec 17, 2026). */
    private var inUseQuiet = 0
    private var inUseLookupJob: Job? = null
    private val IN_USE_QUIET = longArrayOf(2_000, 4_000, 8_000, 15_000)

    private fun streamsInUse(error: PlaybackException): Boolean {
        val http = generateSequence<Throwable>(error) { it.cause }.firstNotNullOfOrNull { it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }?.responseCode
        if (http != 458) return false
        playerError = playErrorText(error).first
        // The recording has the stream: said after one more try, in case it was this TV's own from a moment ago.
        val rec = recordings.recorder.active?.plan
        if (rec != null && inUse == null && inUseQuiet >= 1 && rec.playlistId == playingPlaylist() && currentKey.let { vodPlaying != null || it != rec.channelKey }) {
            inUseJob?.cancel(); inUseLookupJob?.cancel()
            trail("in use by the recording (HTTP 458)")
            recordings.takesStream = rec
            return true
        }
        // While it waits for the other device to stop, a 458 is expected: keep waiting.
        if (inUse?.stopping == true && inUse?.gaveUp == false) return true
        // Trying again by itself (Dec 17, 2026): still in use, keep going.
        if (inUse != null && inUse?.gaveUp == false) return true
        // Dec 17, 2026 (owner: the message came right after "Reconnecting…", with nothing else using the playlist): the
        // provider still counted this TV's own stream from before the reconnect or channel change. Tried again quietly
        // (2, 4, 8 and 15 s) before the message; the provider frees an old stream within seconds.
        if (inUse == null && inUseQuiet < IN_USE_QUIET.size) {
            // Dec 18, 2026 (owner: the message took about a minute): at the first one the account is asked at once; if
            // another of the account's TVs is playing this playlist, the message (with its Stop button) shows right away.
            if (inUseQuiet == 0) {
                val qpid = vodPlaying?.playlistId ?: currentKey?.substringBefore(':')
                val qpl = playlists.firstOrNull { it.id == qpid }
                val qtoken = account.token
                if (qpl != null && qpl.remoteId.isNotEmpty() && qtoken != null) {
                    inUseLookupJob?.cancel()
                    inUseLookupJob = viewModelScope.launch {
                        val o = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.inUse(qtoken, qpl.remoteId, false, accountApi) } }.getOrNull()
                        val found = othersOf(o)
                        if (found.isNotEmpty() && inUse == null && player.playbackState != Player.STATE_READY) {
                            inUseJob?.cancel()
                            inUseQuiet = IN_USE_QUIET.size
                            trail("in use on another of the account's TVs (HTTP 458)")
                            inUse = InUse(qpl.name, found)
                        }
                    }
                }
            }
            val wait = IN_USE_QUIET[inUseQuiet++]
            trail("in use (HTTP 458): trying again in ${wait / 1000} s (try $inUseQuiet), it may be this TV's stream from before")
            inUseJob?.cancel()
            inUseJob = viewModelScope.launch {
                delay(wait)
                playerError = null
                player.prepare(); player.playWhenReady = true
            }
            return true
        }
        val pid = vodPlaying?.playlistId ?: currentKey?.substringBefore(':')
        val pl = playlists.firstOrNull { it.id == pid }
        trail("in use on another device (HTTP 458)")
        inUse = InUse(pl?.name ?: "This playlist", if (account.linked && pl?.remoteId?.isNotEmpty() == true) null else emptyList())
        val token = account.token
        if (pl != null && pl.remoteId.isNotEmpty() && token != null) {
            inUseJob?.cancel()
            inUseJob = viewModelScope.launch {
                // Dec 17, 2026 (owner: no other TV found, so no Stop button): a TV that just started reports within a few
                // seconds, so the account is asked again; meanwhile the stream is tried again every 10 s for 2 minutes,
                // since a stream stopped elsewhere can take the provider up to a minute to free.
                for (attempt in 0 until 12) {
                    if (attempt in setOf(0, 1, 3)) {
                        val o = runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.inUse(token, pl.remoteId, false, accountApi) } }.getOrNull()
                        val found = othersOf(o)
                        if (inUse?.stopping == true) return@launch
                        if (found.isNotEmpty() || inUse?.others == null) inUse = inUse?.copy(others = found)
                        if (found.isNotEmpty()) return@launch
                    }
                    delay(10_000)
                    if (inUse == null || inUse?.stopping == true) return@launch
                    playerError = null
                    inUse = inUse?.copy(retrying = true)
                    player.prepare(); player.playWhenReady = true
                }
                if (inUse != null && inUse?.stopping != true) inUse = inUse?.copy(gaveUp = true)
            }
        } else {
            inUseJob?.cancel()
            inUseJob = viewModelScope.launch {
                repeat(12) {
                    delay(10_000)
                    if (inUse == null || inUse?.stopping == true) return@launch
                    playerError = null
                    inUse = inUse?.copy(retrying = true)
                    player.prepare(); player.playWhenReady = true
                }
                if (inUse != null && inUse?.stopping != true) inUse = inUse?.copy(gaveUp = true)
            }
        }
        return true
    }

    private fun othersOf(o: org.json.JSONObject?): List<String> {
        val a = o?.optJSONArray("others") ?: return emptyList()
        return List(a.length()) { i -> a.getJSONObject(i).let { x -> x.optString("name", "Another device") + x.optString("profile").takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" }.orEmpty() } }
    }

    /** "Stop it there and watch here": asks the other devices to stop, then tries this stream every 5 s for a minute. */
    fun stopOtherAndWatch() {
        val cur = inUse ?: return
        val pid = vodPlaying?.playlistId ?: currentKey?.substringBefore(':')
        val pl = playlists.firstOrNull { it.id == pid } ?: return
        val token = account.token ?: return
        inUse = cur.copy(stopping = true, gaveUp = false)
        trail("in use: stopping it on the other device")
        inUseJob?.cancel()
        inUseJob = viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.inUse(token, pl.remoteId, true, accountApi) } }
            // The other device checks every 15 s, and the provider may take a few seconds more to free the stream.
            repeat(12) {
                delay(5_000)
                if (inUse == null) return@launch
                playerError = null
                player.prepare(); player.playWhenReady = true
            }
            if (inUse != null) inUse = inUse?.copy(gaveUp = true)
        }
    }

    /** "Try again" (when the other device was stopped by hand, or isn't on this account). */
    fun tryAgainInUse() {
        inUse = inUse?.copy(stopping = true, gaveUp = false)
        inUseJob?.cancel()
        inUseJob = viewModelScope.launch {
            playerError = null
            player.prepare(); player.playWhenReady = true
            delay(8_000)
            if (inUse != null) inUse = inUse?.copy(gaveUp = true)
        }
    }

    fun dismissInUse() { inUse = null; inUseJob?.cancel() }

    /** How long to wait before each quiet try again of a failed connection (Dec 16, 2026). */
    private val CANT_PLAY_CHANNEL = "Can't play this channel."
    private val CONNECT_RETRIES = longArrayOf(1_000, 3_000, 6_000)

    /** When the stream was started again after a slow window change (Dec 15, 2026), for not doing it over and over. */
    private val surfaceRetries = ArrayDeque<Long>()
    /** When the player was built again lately, for not doing it over and over. */
    private val rebuiltAt = ArrayDeque<Long>()
    /** How many times the player has been built again (for tests and Stream info). */
    var playerRebuilds = 0; private set

    /**
     * Dec 15, 2026 (AVR-eddf9139, Fire TV Stick 4K Max): ERROR_CODE_TIMEOUT means the player's own thread is stuck
     * (usually in the TV's video decoder), and from then on every channel failed the same way for 40 minutes, until the
     * app was restarted. The player is released and a new one built, and the stream started again; up to 3 times in 10 minutes.
     */
    private fun recoverFromStuckPlayer(error: PlaybackException): Boolean {
        if (error.errorCode != PlaybackException.ERROR_CODE_TIMEOUT) return false
        val now = android.os.SystemClock.elapsedRealtime()
        // Dec 15, 2026 (AVR-25cc8876, Fire TV Stick 4K Max): "Detaching surface timed out" every time the picture moved
        // between the guide's preview and full screen, on new players too. The player isn't stuck: the TV's decoder
        // took longer than the wait to let go of the old window. The stream is just started again, in the new window.
        val timeout = error.cause as? androidx.media3.exoplayer.ExoTimeoutException
        // Dec 15, 2026 (AVR-25cc8876, Brent's TV): black in the preview and full screen alike, every channel, after
        // restarting the app too. No video decoder started on any of them: the player's thread was stuck waiting
        // for the TV's own decoder, which wasn't answering. A new player that uses Android's software decoder plays.
        if (!playback.decoderStarted && !decoders.allSoftware) {
            useSoftwareOnly(timeout?.message?.trimEnd('.') ?: error.errorCodeName)
            return true
        }
        if (timeout?.timeoutOperation == androidx.media3.exoplayer.ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE) {
            while (surfaceRetries.isNotEmpty() && now - surfaceRetries.first() > 10 * 60_000L) surfaceRetries.removeFirst()
            if (surfaceRetries.size >= 20) return false
            surfaceRetries.addLast(now)
            playback.surfaceSlow()
            trail("restart after a slow window change")
            if (player.currentMediaItem != null) {
                val live = vodPlaying == null
                val pos = player.currentPosition
                player.prepare()
                if (!live && pos > 0) player.seekTo(pos)
                player.playWhenReady = true
            }
            playerError = null
            return true
        }
        while (rebuiltAt.isNotEmpty() && now - rebuiltAt.first() > 10 * 60_000L) rebuiltAt.removeFirst()
        // Dec 15, 2026 (AVR-70ba8be4): it can happen several times in a few minutes on the same TV; up to 3 in 10 minutes.
        val again = rebuiltAt.size >= 3
        playback.playerRebuilt(error.errorCodeName, again)
        if (again) return false
        rebuiltAt.addLast(now)
        trail("new player after ${error.errorCodeName}")
        rebuildPlayer()
        return true
    }

    /** The TV's own video decoder doesn't answer ([why]): a new player on Android's software decoder, until the app restarts. */
    private fun useSoftwareOnly(why: String) {
        decoders.allSoftware = true
        playback.hardwareDecoderStuck(why)
        trail("software decoder: the TV's decoder isn't answering")
        playerError = null
        rebuildPlayer()
        showNotice("The TV's video decoder isn't answering: using the backup decoder. Restarting the TV usually fixes it.", 8000)
    }

    /**
     * Dec 23, 2026 (#82, AVR-635bb473): the TV's decoder hung, and the app waited for the player's own timeout, which came
     * only when the viewer left the channel, 2.5 to 10 minutes later. Now a player that doesn't answer for 8 s is
     * replaced at once; if no video decoder had started on it (so the hang came with it), the new one uses
     * the software decoder.
     */
    private fun playerStuck(why: String, started: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        while (rebuiltAt.isNotEmpty() && now - rebuiltAt.first() > 10 * 60_000L) rebuiltAt.removeFirst()
        val again = rebuiltAt.size >= 3
        if (!decoders.allSoftware && (!started || again)) { useSoftwareOnly(why); return }
        playback.playerStuck(why, again)
        if (again) return
        rebuiltAt.addLast(now)
        trail("new player: $why")
        playerError = null
        rebuildPlayer()
    }
    internal fun playerStuckForTests(started: Boolean) = playerStuck("test", started)

    /**
     * Dec 19, 2026 (owner, Graham: "All TV Channels locked up… cycles through channels but never lands on a working
     * one"): reconnects that got no data three times running left a player that no channel could start on, and only
     * a TV timeout used to replace it. Now that replaces it too (shares the 3-in-10-minutes limit).
     */
    private fun newPlayerWhenStuck(why: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        while (rebuiltAt.isNotEmpty() && now - rebuiltAt.first() > 10 * 60_000L) rebuiltAt.removeFirst()
        val again = rebuiltAt.size >= 3
        playback.playerReplacedStuck(why, again)
        if (again) return false
        rebuiltAt.addLast(now)
        trail("new player: no data after reconnecting")
        playerError = null
        rebuildPlayer()
        return true
    }

    /** Releases the player and builds a new one, carrying over what it was playing, where, and the chosen tracks. */
    private fun rebuildPlayer() {
        val old = player
        val item = old.currentMediaItem
        val pos = old.currentPosition
        val wasLive = old.isCurrentMediaItemLive || vodPlaying == null
        val params = old.trackSelectionParameters
        val volume = old.volume
        old.removeListener(playerListener)
        old.removeAnalyticsListener(playback)
        // A stuck player's release itself times out; it is let go either way.
        runCatching { old.release() }
        val fresh = buildPlayer()
        fresh.trackSelectionParameters = params
        fresh.volume = volume
        fresh.addAnalyticsListener(playback)
        fresh.addListener(playerListener)
        playback.player = fresh
        playback.newPlayer()
        player = fresh
        playerRebuilds++
        playerError = null
        if (item != null) {
            fresh.setMediaItem(item)
            fresh.prepare()
            if (!wasLive && pos > 0) fresh.seekTo(pos)
            fresh.playWhenReady = true
            showNotice("Reconnecting…", 2000)
        }
    }
    /** For tests: what the player does when the stream plays again (a decoding error was got over). */
    internal fun playingAgainForTests() { playerError = null; decoderRetried = null; if (vodPlaying != null) titlePlayed = true }

    /** #58: errors that mean this TV can't read the file itself (its container or format), not the network. */
    private fun isFormatError(code: Int) = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
        code == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
        code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED

    /** Copies of the movie already tried since it was chosen (a copy that failed isn't tried again). */
    private val vodTried = HashSet<String>()
    private var vodFallback = false

    private fun tryOtherCopy(error: PlaybackException): Boolean {
        val v = vodPlaying ?: return false
        if (v.kind != "movie" || !isFormatError(error.errorCode)) return false
        vodTried.add(v.key)
        val next = runCatching { versionsOfItem(v) }.getOrDefault(emptyList()).firstOrNull { it.key != v.key && it.key !in vodTried && !isVodHidden(it) } ?: return false
        trail("other copy after ${error.errorCodeName}")
        vodFallback = true
        try { playVod(next) } finally { vodFallback = false }
        showNotice("That version's file can't be played on this TV, so another version is playing" + (next.category.takeIf { it.isNotBlank() }?.let { " (from $it)" } ?: "") + ".", 5000)
        return true
    }

    /** What a movie or episode that won't play says (#58: words for titles, not channels). */
    private fun vodErrorText(error: PlaybackException, general: String): String = when {
        // A file that played until now isn't in a format this TV can't play: its data is bad from here on.
        isFormatError(error.errorCode) && !titlePlayed -> "This title's file format can't be played on this TV" +
            (if (vodPlaying?.kind == "movie" && (vodPlaying?.let { runCatching { versionsOfItem(it).size }.getOrDefault(1) } ?: 1) > 1) ", and neither can its other versions." else ". If it has other versions, try one with ⇄ on its page.")
        general.startsWith(CANT_PLAY_CHANNEL) -> plainCause(error, title = true)
        else -> general.replace("this channel", "this title").replace("Try another channel.", "Try again later.")
    }

    /** The key of what's playing: the movie or episode, else the channel. */
    private fun playingKey(): String? = vodPlaying?.key ?: currentKey

    /** #32: the stream that restarted after a decoding error and hasn't played since. */
    private var decoderRetried: String? = null
    /** #59: when each stream last had decoding errors (the last 10 minutes): on the TV's own decoder, and on the software one. */
    private val decoderErrorTimes = HashMap<String, ArrayDeque<Long>>()
    private val softwareErrorTimes = HashMap<String, ArrayDeque<Long>>()

    /** Counts an error of [key] now; how many there were in 10 minutes. */
    private fun HashMap<String, ArrayDeque<Long>>.count(key: String): Int {
        val now = System.currentTimeMillis()
        val times = getOrPut(key) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() > 10 * 60_000L) times.removeFirst()
        times.addLast(now)
        return times.size
    }

    /**
     * #32: a decoding error (ERROR_CODE_DECODING_FAILED and the like) used to stop the channel for good. The stream
     * restarts instead, and the error shows only when nothing helps.
     *
     * Dec 28, 2026 (owner's Fire TV Sticks, and 4 of 6 TVs of that model): their own decoder stops by itself now and then and
     * mostly plays on after a restart, while the software one drops nearly every frame of a 1080p channel. So the TV's own
     * decoder starts again first; the software one comes at the second error in 10 minutes when it can keep up with the
     * picture, else at the fourth, until the channel is opened again. A stream that fails again before it played goes
     * to the software decoder at once: the TV can't play it.
     */
    private fun recoverFromDecoderError(error: PlaybackException): Boolean {
        if (!com.avidviewer.tv.data.Decoders.isDecoderError(error.errorCode)) return false
        val key = playingKey() ?: return false
        val unplayed = decoderRetried == key
        if (decoders.allSoftware || decoders.usesOther(key)) {
            // Both decoders failed: the error shows, and the next try starts on the TV's own.
            if (unplayed) { if (decoders.usesOther(key)) decoders.switch(key); decoderRetried = null; return false }
            if (softwareErrorTimes.count(key) > 3) return false
            playback.decoderErrorAgain(error.errorCodeName)
        } else {
            val n = decoderErrorTimes.count(key)
            // The player has forgotten the picture's size by now; unknown sizes used to go to the software decoder.
            val f = (player.videoFormat ?: playback.pictureSeen)?.takeIf { it.width > 0 && it.height > 0 }
            val mime = f?.let { it.sampleMimeType ?: it.codecs }
            val keepsUp = f == null || decoders.softwareMayTake(f.width, f.height, f.frameRate, mime)
            when {
                unplayed -> { if (keepsUp) decoders.switch(key) else decoders.useForNow(key); playback.decoderError(error.errorCodeName, true) }
                n == 1 -> playback.decoderError(error.errorCodeName, false)
                keepsUp -> { decoders.switch(key); playback.decoderErrorsToSoftware(error.errorCodeName, n) }
                n < 4 -> playback.decoderErrorAgain(error.errorCodeName)
                f != null && com.avidviewer.tv.data.Decoders.softwareCanKeepUp(f.width, f.height, f.frameRate, mime) -> {
                    decoders.useForNow(key); playback.decoderErrorsLastResort(error.errorCodeName, n)
                }
                else -> return false // 4K and the like: no use in software
            }
        }
        decoderRetried = key
        reconnectStream(live = vodPlaying == null, full = true)
        return true
    }

    fun stop() {
        playback.finished()
        if (vodPlaying != null) saveResumePoint()
        recordWatch()
        player.stop()
        liveRewind.left(forGood = false)
    }

    private fun contextList(): List<Channel> =
        if (playContext == PlayContext.FAVORITES) favoriteChannels() else channelsIn(selectedGroup ?: channel(currentKey)?.group)

    /** Live games with a channel, for Channel Up/Down in full screen from Sports. */
    private fun liveGames(league: String?): List<SportGame> =
        sportGames.filter { (league == null || it.game.league == league) && it.game.live && it.channels.isNotEmpty() }

    private fun leagueLabel(id: String?): String = com.avidviewer.tv.data.League.of(id)?.name ?: "Sports"

    /** The game playing from Sports, with its channels (best first), if it's still listed. */
    private fun playingGame(): SportGame? = sportGames.firstOrNull { it.game.id == sportsPlayGame }

    fun contextLabel(): String {
        if (playContext == PlayContext.SPORTS) {
            playingGame()?.takeIf { it.channels.isNotEmpty() }?.let { g ->
                val i = g.channels.indexOfFirst { it.key == currentKey }
                val name = g.game.away.name + " at " + g.game.home.name
                return name + if (i >= 0) " · channel ${i + 1} of ${g.channels.size}" else ""
            }
            val live = liveGames(sportsPlayLeague)
            val i = live.indexOfFirst { g -> g.channels.any { it.key == currentKey } }
            return "Live ${leagueLabel(sportsPlayLeague)} games" + if (i >= 0) " · ${i + 1} of ${live.size}" else ""
        }
        val list = contextList()
        val i = list.indexOfFirst { it.key == currentKey }
        val name = if (playContext == PlayContext.FAVORITES) "My List" else groupName(selectedGroup ?: "")
        return if (i < 0) name else "$name · ${i + 1} of ${list.size}"
    }

    /** Remote Up / Channel Up = -1 (previous), Down / Channel Down = +1 (next). Wraps at both ends. */
    fun step(dir: Int) {
        if (playContext == PlayContext.SPORTS) {
            // Channel Up/Down goes through the channels found for the game being watched (issue #12).
            playingGame()?.takeIf { it.channels.isNotEmpty() }?.let { g ->
                val chans = g.channels
                if (chans.size == 1) { flashOsd(contextLabel() + " · the only channel found for this game"); return }
                var i = chans.indexOfFirst { it.key == currentKey }
                i = if (i < 0) 0 else (i + dir + chans.size) % chans.size
                sportsChannel(chans[i].key)?.let { start(it) }
                flashOsd(contextLabel())
                return
            }
            // No game to stay on (it dropped off the list): move between live games, each on its best channel.
            val live = liveGames(sportsPlayLeague)
            if (live.isEmpty()) { flashOsd("No live ${leagueLabel(sportsPlayLeague)} games with a channel"); return }
            var i = live.indexOfFirst { g -> g.channels.any { it.key == currentKey } }
            i = if (i < 0) 0 else (i + dir + live.size) % live.size
            val g = live[i]
            sportsChannel(g.channels.first().key)?.let { start(it) }
            flashOsd(contextLabel() + " · " + g.game.away.name + " at " + g.game.home.name)
            return
        }
        val list = contextList()
        if (list.isEmpty()) return
        var i = list.indexOfFirst { it.key == currentKey }
        i = if (i < 0) 0 else (i + dir + list.size) % list.size
        start(list[i])
        val wrapped = (dir > 0 && i == 0) || (dir < 0 && i == list.size - 1)
        flashOsd(contextLabel() + if (wrapped && list.size > 1) " · back to ${if (dir > 0) "top" else "bottom"} of list" else "")
    }

    /** A short notice over any screen (e.g. "Press Back again to exit"). */
    var notice by mutableStateOf<String?>(null); private set
    private var noticeJob: Job? = null
    fun showNotice(text: String, ms: Long = 2500) {
        notice = text
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch { delay(ms); notice = null }
    }

    /** Back at the very top: the first press says how to exit, a second one within 2.5 s exits (false). */
    private fun exitPressed(): Boolean {
        val t = android.os.SystemClock.uptimeMillis()
        if (exitArmedAt > 0 && t - exitArmedAt < 2500) { exitArmedAt = 0; notice = null; return false }
        exitArmedAt = t
        showNotice("Press Back again to exit")
        return true
    }

    private fun flashOsd(text: String) {
        osd = text
        osdJob?.cancel()
        osdJob = viewModelScope.launch {
            delay(2500)
            osd = null
        }
    }

    // ---------------- watch history (on device only) ----------------
    private fun recordWatch() {
        val k = watchKey ?: return
        val secs = (System.currentTimeMillis() - watchStart) / 1000
        watchKey = null
        if (prefs.historyPaused || secs < 10) return
        history = history + HistoryEntry(k, watchStart, secs)
        store.saveHistory(history)
    }

    fun clearHistory() {
        history = emptyList()
        store.saveHistory(emptyList())
    }

    // ---------------- "Is it fixed?" (Nov 28, 2026) ----------------
    /**
     * The owner: someone who reported a problem is asked whether the fix works once the TV has the fixed version, on
     * the 2nd or 3rd time the app is opened on it (not the first, so updating and getting back to watching stays
     * quick). One press answers; Back is Ask me later. After the 3rd opening it isn't asked again on the TV (the
     * account's Reports page still has It's still happening).
     */
    var fixCheck by mutableStateOf<com.avidviewer.tv.data.AccountApi.FixCheck?>(null); private set
    private var openedThisRun = false
    private var askedThisOpen = false

    private fun vnum(v: String): Long = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(v)?.destructured?.let { (a, b, c) -> a.toLong() * 1_000_000 + b.toLong() * 1_000 + c.toLong() } ?: -1L

    internal fun accountInfoVersionForTests() = accountInfo().appVersion

    /** The app came on screen ([now]): a new opening when it started, or after 30 minutes away. */
    /**
     * Dec 19, 2026 (owner: turning the TV on in the morning brought the app back in full screen on last night's channel,
     * in its category, instead of on Continue watching): back on screen after 30 minutes or more away (the TV was
     * off, or another app was used), the app starts over like a new launch: nothing resumes playing, and it opens
     * on Continue watching. Returns true when it did, so the caller doesn't start the player again.
     */
    fun backAfterAWhile(now: Long = System.currentTimeMillis()): Boolean {
        val away = account.awaySince
        if (!openedThisRun || away <= 0L || now - away < 30 * 60_000L) return false
        trail("back after ${(now - away) / 60_000} min away: Continue watching")
        recordWatch()
        player.stop(); player.clearMediaItems()
        vodPlaying = null; playerError = null
        navSelect(Screen.CONTINUE)
        previewDeferred = currentKey != null // the guide's preview starts again when Live TV is opened
        return true
    }

    fun onAppOpened(now: Long = System.currentTimeMillis()) {
        val v = accountInfo().appVersion
        val fresh = !openedThisRun || now - account.awaySince > 30 * 60_000L
        openedThisRun = true
        if (!fresh) return
        if (account.opensVersion != v) { account.opensVersion = v; account.opens = 1 } else account.opens = account.opens + 1
        askedThisOpen = false
        if (account.opens in 2..3) viewModelScope.launch { askFixWhenCalm() }
    }

    /** Within 20 s of opening, while nothing else asks for attention and no video fills the screen; else next time. */
    private suspend fun askFixWhenCalm() {
        val v = vnum(accountInfo().appVersion)
        val done = account.fixAnswered
        val next = runCatching { com.avidviewer.tv.data.AccountApi.fixChecksOf(org.json.JSONArray(account.fixChecks)) }.getOrDefault(emptyList())
            .firstOrNull { it.id !in done && vnum(it.fixedIn) in 0..v } ?: return
        delay(3_000)
        repeat(17) {
            if (account.token == null || askedThisOpen) return
            val busy = startSplash || screen == Screen.PLAYER || linkRequired || choosingProfile || showWelcome || expiredNotice != null || expiryReminder != null
            if (!busy) { askedThisOpen = true; fixCheck = next; trail("asked: is it fixed"); return }
            delay(1_000)
        }
    }

    /** [answer]: fixed, still or later. */
    fun answerFix(answer: String) {
        val c = fixCheck ?: return
        fixCheck = null
        if (answer != "later") account.fixAnswered = account.fixAnswered + c.id
        status = when (answer) {
            "fixed" -> "Thanks for letting us know it's fixed."
            "still" -> "Thanks. It's back on our list, and this TV will send a playback log to help."
            else -> null
        } ?: status
        account.fixUnsent = account.fixUnsent + (c.id + ":" + answer)
        account.token?.let { t -> viewModelScope.launch { sendFixAnswers(t) } }
    }

    private suspend fun sendFixAnswers(token: String) {
        val v = accountInfo().appVersion
        for (e in account.fixUnsent) {
            val (id, answer) = e.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "later" } }
            if (withContext(Dispatchers.IO) { com.avidviewer.tv.data.AccountApi.verifyFix(token, id, answer, v, accountApi) }) account.fixUnsent = account.fixUnsent - e
        }
    }

    fun onAppExit() {
        account.awaySince = System.currentTimeMillis()
        onScreen = false
        recordWatch()
        if (prefs.clearCacheOnExit) store.clearCache()
    }

    override fun onCleared() {
        recordWatch()
        player.release()
        super.onCleared()
    }
}
