package com.avidviewer.tv

import android.app.Application
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.Screen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.input.key.nativeKeyCode

/**
 * Pictures of the main screens on a TV-sized screen, saved with the test report (the screens folder), so a change to
 * how things look can be checked without a device. Nothing is asserted beyond the screens drawing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private lateinit var vm: AppViewModel
    private val out = File("build/reports/tests/testDebugUnitTest/screens").apply { mkdirs() }

    private fun settle(ms: Long = 300) {
        repeat(3) {
            rule.waitForIdle()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
            Thread.sleep(60)
        }
        rule.waitForIdle()
    }

    private fun waitFor(ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { settle(100); if (cond()) return }
    }

    private fun shot(name: String) {
        settle()
        // Drawn straight from the window (captureToImage waits for a frame Robolectric's paused clock never gives).
        // A picture that can't be made is skipped: this never fails the build.
        runCatching {
            rule.runOnUiThread {
                val v = rule.activity.window.decorView
                val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
                v.draw(android.graphics.Canvas(bmp))
                File(out, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.onFailure { println("screenshot $name skipped: $it") }
    }

    /** A remote button, delivered to the window the way UsabilityTest does it. */
    private fun key(k: androidx.compose.ui.input.key.Key) {
        val code = k.nativeKeyCode
        rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, code, 0))
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, code, 0))
        }
        settle()
    }

    /** Opens Movies › Featured and highlights a poster with artwork (Right, Down, Right, as UsabilityTest does). */
    private fun highlightPoster() {
        rule.runOnIdle { vm.navSelect(Screen.SETTINGS) }
        settle()
        rule.runOnIdle { vm.navSelect(Screen.MOVIES) }
        settle(400)
        rule.runOnIdle { vm.chooseVodCategory("movie", "Featured") }
        settle(400)
        listOf(androidx.compose.ui.input.key.Key.DirectionRight, androidx.compose.ui.input.key.Key.DirectionDown, androidx.compose.ui.input.key.Key.DirectionRight).forEach { key(it) }
        settle(800)
    }

    @Test
    fun mainScreens() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        vm = AppViewModel(app)
        rule.setContent {
            androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = com.avidviewer.tv.ui.C.Accent, background = com.avidviewer.tv.ui.C.Bg, surface = com.avidviewer.tv.ui.C.Surface)) { AppRoot(vm) }
        }
        waitFor { vm.channels.isNotEmpty() }
        rule.runOnIdle { vm.setTheme("roast") } // the test data is an "existing install", which keeps Midnight blue
        rule.runOnIdle { vm.chooseGroup(TestData.P1, "KIDS") }
        waitFor { vm.guideLastEnd > System.currentTimeMillis() + 24 * 3600_000L }
        shot("01-guide-day-strip")
        rule.runOnIdle { vm.navSelect(Screen.MOVIES) }
        waitFor { vm.vodOf("movie").isNotEmpty() }
        shot("02-movies-categories")
        rule.runOnIdle { vm.navSelect(Screen.SETTINGS); vm.settingsSection = "playlists" }
        shot("03-settings-playlists")
        rule.runOnIdle { vm.settingsSection = "privacy" }
        shot("04-settings-privacy-switches")
        rule.runOnIdle { vm.settingsSection = "playback" }
        shot("05-settings-current-value")
        rule.runOnIdle { vm.settingsSection = "about" }
        shot("06-settings-about")
        rule.runOnIdle { vm.navSelect(Screen.DISCOVER) }
        shot("07-discover-needs-key")
        // Profiles: a grown-up and a Kids profile (the owner sets a PIN first).
        rule.runOnIdle { vm.addProfile("Sam", kids = false, color = 1); vm.addKidsProfile("Kids", 2) }
        rule.runOnIdle { vm.answerPin("1234") }
        rule.runOnIdle { vm.answerPin("1234") }
        rule.runOnIdle { vm.navSelect(Screen.SETTINGS); vm.settingsSection = "profiles" }
        shot("08-settings-profiles")
        rule.runOnIdle { vm.editingProfile = vm.profiles.list.first { it.kids }.id }
        shot("09-kids-profile-categories")
        rule.runOnIdle { vm.editingProfile = null; vm.askWhoIsWatching() }
        shot("10-whos-watching")
        rule.runOnIdle { vm.chooseProfile(vm.profiles.owner.id) }
        shot("11-pin")
        rule.runOnIdle { vm.cancelPin(); vm.chooseProfile(vm.profiles.list.first { it.kids }.id) }
        shot("12-kids-guide")
    }

    /** The poster grid with artwork (1.4.0): art fills each tile; the highlighted poster shows its title on a fade. */
    @Test
    fun posterGrid() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        // Stand-in artwork: plain painted pictures on disk (no network in tests). Every third has none.
        val dir = File(app.cacheDir, "art").apply { mkdirs() }
        val hues = listOf(0xFF8C5A3C, 0xFF3F5A6B, 0xFF6B3F4A, 0xFF7A6A3A, 0xFF3F6B55, 0xFF5A4A7A, 0xFF9A6A4A, 0xFF4A6A7A)
        val vod = (1..24).map { i ->
            val logo = if (i % 3 == 0) null else File(dir, "p$i.png").also { f ->
                val w = 300; val h = 450
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(bmp)
                val top = hues[i % hues.size].toInt(); val bottom = hues[(i * 5 + 3) % hues.size].toInt()
                c.drawPaint(android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, w * 0.4f, h.toFloat(), top, bottom, android.graphics.Shader.TileMode.CLAMP) })
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                p.color = 0x55FFFFFF; c.drawCircle(w * (0.25f + (i % 4) * 0.15f), h * 0.32f, w * 0.22f, p)
                p.color = 0x66000000; c.drawRect(0f, h * 0.62f, w.toFloat(), h.toFloat(), p)
                p.color = 0x33FFE7C4; c.drawCircle(w * 0.7f, h * 0.7f, w * 0.35f, p)
                f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }.toURI().toString()
            com.avidviewer.tv.data.VodItem("${TestData.P1}:art$i", TestData.P1, "movie", "Sample Feature $i", logo, "http://127.0.0.1:9/none/a$i.mp4",
                category = "Featured", added = i.toLong(), year = "${2000 + i}", rating = if (i % 2 == 0) "7.${i % 10}" else "")
        }
        com.avidviewer.tv.data.Store(app).saveVod(TestData.P1, vod)
        vm = AppViewModel(app)
        rule.setContent {
            androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = com.avidviewer.tv.ui.C.Accent, background = com.avidviewer.tv.ui.C.Bg, surface = com.avidviewer.tv.ui.C.Surface)) { AppRoot(vm) }
        }
        waitFor { vm.channels.isNotEmpty() }
        rule.runOnIdle { vm.setTheme("roast") }
        rule.runOnIdle { vm.navSelect(Screen.MOVIES) }
        waitFor { vm.vodOf("movie").isNotEmpty() }
        highlightPoster()
        shot("13-movies-poster-grid")
        // Nov 18, 2026: Featured is retired; the Grid shows the highlighted title's artwork and TMDB details.
        rule.runOnIdle {
            vm.vodOf("movie").take(40).forEach { vm.putArtForTests(it, com.avidviewer.tv.data.Art(null,
                "A lone engineer on a silent research station picks up a signal that seems to come from her own future.", 7.9, 4213, listOf(878))) }
        }
        highlightPoster()
        shot("15-movies-grid-art")
        rule.runOnIdle { vm.setVodLayout("showcase") }
        highlightPoster()
        shot("16-movies-showcase")
        rule.runOnIdle { vm.setVodLayout("grid") }
        // Every theme: Settings › Display (the theme picker, one highlighted) and the poster grid.
        com.avidviewer.tv.ui.Themes.all.forEachIndexed { k, t ->
            rule.runOnIdle { vm.setTheme(t.id); vm.navSelect(Screen.SETTINGS); vm.settingsSection = "display" }
            settle(500)
            key(androidx.compose.ui.input.key.Key.DirectionRight)
            settle(500)
            shot("${17 + 2 * k}-theme-${t.id}-settings")
            highlightPoster()
            shot("${18 + 2 * k}-theme-${t.id}-movies")
        }
    }

    /**
     * One picture for each section of the user guide (docs/images/g-*.jpg), in Dark roast. Sports reads games
     * from a stand-in ESPN; the crash message uses a made-up crash.
     */
    @Test
    fun guideSections() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        val now = System.currentTimeMillis()
        val wings = FakeEspn.Companion.T("DET", "Red Wings", "Detroit", "e30526", "7-8-3", "2")
        val blues = FakeEspn.Companion.T("STL", "Blues", "St. Louis", "0070b9", "7-8-2", "1")
        val espn = FakeEspn(mapOf("hockey/nhl" to FakeEspn.board(
            FakeEspn.event("401", now - 30 * 60_000L, "in", wings, blues, listOf(Triple("TNT", "national", "TV")), "3:44 - 2nd", period = 2, clock = "3:44"),
            FakeEspn.event("402", now + 3 * 3600_000L, "pre", FakeEspn.Companion.T("COL", "Avalanche", "Colorado"), FakeEspn.Companion.T("TOR", "Maple Leafs", "Toronto"), listOf(Triple("ESPN+", "national", "Streaming"))),
        )))
        com.avidviewer.tv.data.EspnFeed.base = espn.base
        try {
            vm = AppViewModel(app)
            rule.setContent {
                androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = com.avidviewer.tv.ui.C.Accent, background = com.avidviewer.tv.ui.C.Bg, surface = com.avidviewer.tv.ui.C.Surface)) { AppRoot(vm) }
            }
            waitFor { vm.channels.isNotEmpty() }
            rule.runOnIdle { vm.setTheme("roast") }
            FakeAvidSite().use { site ->
                rule.runOnIdle { vm.accountApi = site.base; vm.showWelcome = true }
                waitFor { vm.linkCode != null }
                settle(600)
                shot("g-welcome")
                rule.runOnIdle { vm.showWelcome = false }
            }
            rule.runOnIdle { vm.chooseGroup(TestData.P1, "NEWS") }
            settle(800)
            shot("g-tv-guide")
            // The main menu with its names: Left from the channels steps out to it.
            repeat(4) { key(androidx.compose.ui.input.key.Key.DirectionLeft) }
            settle(400)
            shot("g-main-menu")
            rule.runOnIdle { vm.channelMenu = vm.channels.first().key }
            settle(400)
            shot("g-channel-options")
            rule.runOnIdle { vm.channelMenu = null; vm.navSelect(Screen.SEARCH); vm.searchQuery = "news"; vm.search("news") }
            // The results, not "Searching…".
            waitFor { !vm.searching && !vm.searchResults.isNullOrEmpty() }
            settle(800)
            shot("g-search")
            rule.runOnIdle { vm.navSelect(Screen.DISCOVER) }
            settle(400)
            shot("g-discover")
            rule.runOnIdle { vm.openSportsScreen() }
            waitFor { vm.sportGames.isNotEmpty() }
            settle(800)
            shot("g-sports")
            rule.runOnIdle { vm.navSelect(Screen.SERIES) }
            settle(600)
            shot("g-series")
            // Nov 18, 2026: the title pages in the hero style (artwork, facts, ratings).
            rule.runOnIdle {
                vm.vodOf("series").firstOrNull()?.let { v ->
                    vm.putArtForTests(v, com.avidviewer.tv.data.Art(null, "Two harbor families fight over the docks of a fading port town.", 8.7, 1312, listOf(80)))
                    vm.openVodDetail(v)
                }
            }
            settle(1200)
            shot("g-series-page")
            rule.runOnIdle { vm.closeVodDetail(); vm.navSelect(Screen.MOVIES) }
            settle(400)
            rule.runOnIdle {
                vm.vodOf("movie").firstOrNull()?.let { v ->
                    vm.putArtForTests(v, com.avidviewer.tv.data.Art(null, "A lone engineer on a silent research station picks up a signal from her own future.", 7.9, 4213, listOf(878)))
                    vm.openVodDetail(v)
                }
            }
            settle(1200)
            shot("g-movie-page")
            rule.runOnIdle { vm.closeVodDetail() }
            settle(300)
            for (sec in listOf("playlists", "channels", "guide", "location", "display", "sports", "discover", "playback", "privacy", "storage", "about")) {
                rule.runOnIdle { vm.navSelect(Screen.SETTINGS); vm.settingsSection = sec }
                settle(500)
                shot("g-settings-$sec")
            }
            // Full screen with Picture & sound open (the stand-in stream doesn't play).
            rule.runOnIdle { vm.tuneAnywhere(vm.channels.first().key) }
            settle(400)
            rule.runOnIdle { vm.navSelect(Screen.PLAYER); vm.avPanel = true }
            settle(800)
            // The stand-in stream can't play: leave its error off the picture.
            rule.runOnIdle { vm.clearPlayerErrorForTests() }
            settle(300)
            shot("g-picture-sound")
            rule.runOnIdle { vm.avPanel = false }
            // The crash message (Troubleshooting).
            java.io.File(app.filesDir, "last_crash.txt").writeText("Avid Viewer 1.4.0 · Fire TV Stick 4K Max\n\njava.lang.IllegalStateException: sample crash for the guide\n  at com.avidviewer.tv.ui.Sample.run(Sample.kt:1)\n")
            rule.runOnIdle { vm.navSelect(Screen.SETTINGS); vm.settingsSection = "about"; vm.reloadCrash() }
            settle(600)
            shot("g-crash-message")
        } finally {
            espn.close()
            com.avidviewer.tv.data.EspnFeed.base = "http://127.0.0.1:9/espn/"
        }
    }

    /**
     * Dec 3, 2026: pictures for a one-page marketing sheet. Sample data only: made-up channels and titles with
     * generated poster art (test resources/posters), never a real programme or provider.
     */
    @Test
    fun marketingShots() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        TestData.seed(app)
        fun art(name: String) = "file://" + File(javaClass.getResource("/posters/$name")!!.toURI()).absolutePath
        val titles = listOf("Harbor Lights", "The Quiet Signal", "Northbound", "Salt & Cedar", "Glass Orchard", "Midnight Relay",
            "Copper Valley", "Paper Kingdoms", "The Long Field", "Low Tide", "Ember Street", "Second Sunrise")
        val blurbs = listOf("Two harbor families fight over the docks of a fading port town.", "A lone engineer picks up a signal from her own future.",
            "Three siblings drive the length of the country to bury their father.", "A chef returns home to run the diner she swore she'd never touch.",
            "An orchard that only blooms at night, and the town that guards it.", "A night-shift dispatcher hears a call that hasn't happened yet.")
        // Made-up channels, programmes and titles (with generated posters) for these pictures only; no tip bubble.
        app.getSharedPreferences("menu-key", android.content.Context.MODE_PRIVATE).edit().putBoolean("saw-menu", true).commit()
        val st = com.avidviewer.tv.data.Store(app)
        val chs = listOf("Harbor News 24" to "News", "Metro Sports 1" to "Sports", "Classic Movies" to "Movies", "Cartoon Corner" to "Kids", "Weather Now" to "News", "Coastline TV" to "Entertainment")
            .mapIndexed { i, (n, g) -> com.avidviewer.tv.data.Channel("${TestData.P1}:mk$i", n, g, null, "http://127.0.0.1:9/mk$i.ts", "mk$i") }
        st.saveChannels(TestData.P1, chs)
        val shows = listOf("Morning Briefing", "Match Day Live", "Saturday Matinee", "Pip & Pals", "Storm Watch", "Island Kitchens")
        val half = 30 * 60_000L; val t0 = (System.currentTimeMillis() / half) * half - half
        // Dec 4, 2026: Metro Sports 1 carries made-up games, now and tonight, so Sports finds where to watch them.
        val liveGame = "Harbor Hawks at Ridge Foxes"; val laterGame = "Bay City Comets at Lakeside Owls"
        fun showAt(i: Int, k: Int) = if (i == 1 && k in 0..4) liveGame else if (i == 1 && k in 8..11) laterGame else shows[(i + k) % shows.size]
        st.saveGuide(TestData.P1, chs.mapIndexed { i, c -> c.epgId!! to (0 until 12).map { k -> com.avidviewer.tv.data.Program(t0 + k * half, t0 + (k + 1) * half, showAt(i, k), null, false) } }.toMap())
        val hawks = FakeEspn.Companion.T("HAR", "Hawks", "Harbor", "c8102e", "9-4-2", "3")
        val foxes = FakeEspn.Companion.T("RDG", "Foxes", "Ridge", "1f5fa8", "8-6-1", "2")
        val comets = FakeEspn.Companion.T("BAY", "Comets", "Bay City", "2a7d4f", "10-3-1")
        val owls = FakeEspn.Companion.T("LAK", "Owls", "Lakeside", "6b3fa0", "6-7-2")
        val net = listOf(Triple("Metro Sports", "national", "TV"))
        val espn = FakeEspn(mapOf("hockey/nhl" to FakeEspn.board(
            FakeEspn.event("901", t0 + 10 * 60_000L, "in", hawks, foxes, net, "8:12 - 2nd", period = 2, clock = "8:12", venue = Triple("Ridge Center", "Ridgeport", "MN")),
            FakeEspn.event("902", t0 + 8 * half, "pre", comets, owls, net, venue = Triple("Lakeside Arena", "Lakeside", "WI")),
        )))
        com.avidviewer.tv.data.EspnFeed.base = espn.base
        st.saveVod(TestData.P1, titles.mapIndexed { i, t ->
            com.avidviewer.tv.data.VodItem("${TestData.P1}:mv$i", TestData.P1, if (i % 2 == 0) "movie" else "series", t, art("p$i.jpg"), "http://127.0.0.1:9/v$i.mp4",
                seriesId = if (i % 2 == 0) null else "s$i", category = "Drama", added = i.toLong(), year = "2026")
        })
        vm = AppViewModel(app)
        rule.setContent {
            androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = com.avidviewer.tv.ui.C.Accent, background = com.avidviewer.tv.ui.C.Bg, surface = com.avidviewer.tv.ui.C.Surface)) { AppRoot(vm) }
        }
        waitFor { vm.channels.isNotEmpty() }
        rule.runOnIdle { vm.setTheme("roast") }
        // Continue watching: two live channels, movies and series part-way through, with artwork.
        rule.runOnIdle { vm.navSelect(Screen.MOVIES) }
        waitFor { vm.vodOf("movie").isNotEmpty() && vm.vodOf("series").isNotEmpty() }
        val movies = vm.vodOf("movie").take(4); val series = vm.vodOf("series").take(4)
        rule.runOnIdle {
            (movies + series).forEachIndexed { i, v ->
                vm.putArtForTests(v, com.avidviewer.tv.data.Art(art("b${titles.indexOf(v.name).coerceAtLeast(0)}.jpg"), blurbs[i % blurbs.size], 7.2 + (i % 5) * 0.3, 900 + i * 77, listOf(18)))
                vm.resumeForTests(v.key, 600_000L + i * 240_000L)
            }
        }
        val pid = vm.profile.id; val now = System.currentTimeMillis()
        val live = vm.channels.take(4)
        val arr = org.json.JSONArray()
        live.forEachIndexed { i, c -> arr.put(org.json.JSONObject().put("key", c.key).put("pl", "").put("ch", c.key.substringAfter(':')).put("name", c.name).put("at", now - (i + 1) * 900_000L).put("tv", "Living room").put("dev", "here")) }
        com.avidviewer.tv.data.Store(app).saveLive(org.json.JSONObject().put("recent", arr), pid)
        rule.runOnIdle { vm.navSelect(Screen.CONTINUE) }
        waitFor { vm.recent.isNotEmpty() && vm.continueTitles("movie").isNotEmpty() }
        settle(2000)
        shot("m-continue")
        repeat(2) { key(androidx.compose.ui.input.key.Key.DirectionDown) }
        settle(1500)
        shot("m-continue-titles")
        // Discover: new and trending, made-up titles.
        rule.runOnIdle {
            vm.tmdbKeyForTests = "sample"
            vm.setDiscoverForTests("new", titles.mapIndexed { i, t ->
                com.avidviewer.tv.data.Title(9000 + i, if (i % 3 == 2) "tv" else "movie", t, "2026", blurbs[i % blurbs.size], art("p$i.jpg"), art("b$i.jpg"), 7.0 + (i % 6) * 0.3, listOf(18), "2026-11-0${1 + i % 9}", 1200 + i * 41)
            })
            vm.navSelect(Screen.DISCOVER)
        }
        settle(2500)
        shot("m-discover")
        rule.runOnIdle { vm.discoverDetail = vm.discoverLists["new"]!!.first() }
        settle(2000)
        shot("m-discover-title")
        // Sports: today's games, the score, and the channel carrying each one.
        rule.runOnIdle { vm.discoverDetail = null; vm.openSportsScreen() }
        waitFor { vm.sportGames.any { it.channels.isNotEmpty() } }
        settle(1500)
        shot("m-sports")
        espn.close()
    }
}
