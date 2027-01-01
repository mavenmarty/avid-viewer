package com.avidviewer.tv

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.Plex
import com.avidviewer.tv.data.PlexApi
import com.avidviewer.tv.data.PlexHub
import com.avidviewer.tv.data.PlexLibrary
import com.avidviewer.tv.data.PlexPictures
import com.avidviewer.tv.data.PlexProblem
import com.avidviewer.tv.data.PlexSource
import com.avidviewer.tv.data.PlexStore
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.data.VodItem
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.PlexPane
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A stand-in for plex.tv and one Plex server: records each request's first line and sign-in. */
class FakePlex : AutoCloseable {
    private val server = ServerSocket(0)
    data class Seen(val line: String, val token: String?)
    val seen = java.util.Collections.synchronizedList(ArrayList<Seen>())
    fun asked(part: String) = synchronized(seen) { seen.filter { part in it.line } }
    @Volatile var entered = false
    @Volatile var signedOut = false
    /** The server is off: nothing but plex.tv answers. */
    @Volatile var off = false
    /** What every request for a file or a conversion gets instead, when set. */
    @Volatile var fileAnswer = 0
    @Volatile var canConvert = true
    @Volatile var token = "SERVER"
    @Volatile var stamp = 1
    /** Movies in the library: number → title. */
    @Volatile var movies = mapOf(10 to "Test Movie", 11 to "Second Movie")
    /** What Plex says of movie 10 and of episode 21. */
    @Volatile var movieState = ""
    @Volatile var episodeState = ""
    val base get() = "http://127.0.0.1:${server.localPort}"

    private fun link(uri: String, local: Boolean) = """{"uri":"$uri","address":"127.0.0.1","port":1,"local":$local,"relay":false}"""
    private val media = """"Media":[{"videoResolution":"1080","videoCodec":"hevc","audioCodec":"dca","container":"mkv","Part":[{"key":"/library/parts/10/1/file.mkv","Stream":[
        {"streamType":1},{"streamType":3,"codec":"srt","key":"/library/streams/5","languageTag":"en","displayTitle":"English"},{"streamType":3,"codec":"pgs"}]}]}]"""
    private fun movie(id: Int, name: String) = """{"ratingKey":"$id","type":"movie","title":"$name","year":2020,"addedAt":${1000 + id},"duration":6000000,"thumb":"/library/metadata/$id/thumb/1","audienceRating":7.25,
        "summary":"About it","Genre":[{"tag":"Drama"}],"Role":[{"tag":"An Actor"}],"contentRating":"PG-13"${if (id == 10) movieState else ""},$media}"""
    private fun episode(n: Int) = """{"ratingKey":"${20 + n}","type":"episode","title":"Part $n","grandparentRatingKey":"20","grandparentTitle":"Test Show","parentIndex":1,"index":$n,"addedAt":6,"duration":1800000${if (n == 1) episodeState else ""},$media}"""
    private fun list(all: List<String>, start: Int, size: Int) = all.drop(start).take(size).let { """{"MediaContainer":{"offset":$start,"size":${it.size},"totalSize":${all.size},"Metadata":[${it.joinToString(",")}]}}""" }

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use { conn ->
                    val r = conn.getInputStream().bufferedReader()
                    val first = r.readLine() ?: return@use
                    var t: String? = null; var start = 0; var size = 1000
                    while (true) {
                        val l = r.readLine() ?: break
                        if (l.isEmpty()) break
                        val v = l.substringAfter(':').trim()
                        if (l.startsWith("X-Plex-Token:", true)) t = v
                        if (l.startsWith("X-Plex-Container-Start:", true)) start = v.toInt()
                        if (l.startsWith("X-Plex-Container-Size:", true)) size = v.toInt()
                    }
                    seen.add(Seen(first, t))
                    val path = first.split(" ")[1]
                    val plexTv = path.startsWith("/api/")
                    if (off && !plexTv) return@use
                    val (status, body) = when {
                        first.startsWith("POST /api/v2/pins") -> 201 to """{"id":77,"code":"AB12","expiresIn":900,"authToken":null}"""
                        path == "/api/v2/pins/77" -> 200 to (if (entered) """{"id":77,"code":"AB12","authToken":"ACCOUNT"}""" else """{"id":77,"code":"AB12","authToken":null}""")
                        path.startsWith("/api/v2/resources") -> if (signedOut) 401 to "{}" else 200 to
                            """[{"name":"A player","provides":"client"},{"name":"Test server","clientIdentifier":"srv1","provides":"server","owned":true,"accessToken":"$token","connections":[${link("http://127.0.0.1:1", true) + "," + link(base, true)}]}]"""
                        t != token -> 401 to "{}"
                        path == "/library/sections" -> 200 to """{"MediaContainer":{"Directory":[{"key":"1","type":"movie","title":"Films","contentChangedAt":$stamp},{"key":"2","type":"show","title":"Shows"},{"key":"3","type":"artist","title":"Music"}]}}"""
                        path.startsWith("/library/sections/1/") -> 200 to list(movies.map { (id, n) -> movie(id, n) }, start, size)
                        path.startsWith("/library/sections/2/") && "type=4" in path -> 200 to list(listOf(episode(1)), start, size)
                        path.startsWith("/library/sections/2/") -> 200 to list(listOf("""{"ratingKey":"20","type":"show","title":"Test Show","addedAt":5}"""), start, size)
                        path == "/library/metadata/20/allLeaves" -> 200 to list(listOf(episode(1), episode(2)), start, size)
                        path == "/library/metadata/20" -> 200 to list(listOf("""{"ratingKey":"20","type":"show","title":"Test Show","summary":"A show"}"""), 0, 1)
                        path == "/library/metadata/21" -> 200 to list(listOf(episode(1)), 0, 1)
                        path.startsWith("/library/metadata/") -> path.substringAfterLast('/').toInt().let { id -> movies[id]?.let { 200 to list(listOf(movie(id, it)), 0, 1) } ?: (404 to "{}") }
                        path.startsWith("/library/parts/") && fileAnswer != 0 -> fileAnswer to "no"
                        path.startsWith("/library/parts/") -> 200 to "not a video"
                        path.startsWith("/photo/") -> 200 to "a picture"
                        "/universal/decision" in path -> 200 to """{"MediaContainer":{"generalDecisionCode":${if (canConvert) 1001 else 2005}}}"""
                        "/universal/start.m3u8" in path -> 200 to "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsession/x/base/00000.ts\n#EXT-X-ENDLIST\n"
                        "/:/" in path || "/universal/" in path -> 200 to "{}"
                        else -> 404 to "{}"
                    }
                    val b = body.toByteArray()
                    conn.getOutputStream().apply { write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
                } } }
            }
        }
    }

    override fun close() = server.close()
}

/** 1.35.0: a Plex server as a playlist, against [FakePlex]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class PlexTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val fake = FakePlex()
    private var vm: AppViewModel? = null
    private lateinit var hub: PlexHub
    private var clock = System.currentTimeMillis()

    private val libs = listOf(PlexLibrary("1", "Films", false), PlexLibrary("2", "Shows", true))
    private fun playlist(watch: String = "") = Playlist(id = "px", name = "Test server", type = "plex", liveOn = false, providerGuide = false, plex = PlexSource("srv1", "Test server", libs, watch))

    @Before fun open() {
        hub = PlexHub(PlexStore(app), PlexApi("client-1", "1.35.0", fake.base, fake.base)) { clock }
        Plex.hub = hub
    }

    @After fun close() {
        // What's still asking the server ends first: without the hub it would fail in the next test's name.
        vm?.viewModelScope?.let { s -> s.cancel(); waitFor("the app's work to end") { s.coroutineContext[kotlinx.coroutines.Job]!!.children.all { it.isCompleted } } }
        fake.close(); Plex.hub = null
    }

    /** Runs what's waiting on the screen's thread (Robolectric's clock only moves when told) until [ok]. */
    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for: $what")
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20)
        }
    }

    private fun signedIn(watch: String = "") { hub.store.setToken("px", "ACCOUNT"); hub.use(listOf(playlist(watch))) }

    /** The app with the Plex playlist saved and its titles loaded. */
    private fun appWithPlex(): AppViewModel {
        TestData.seed(app)
        val store = Store(app)
        val me = store.loadProfiles().activeProfile
        store.savePlaylists(store.loadPlaylists() + playlist(me.accountKey))
        hub.store.setToken("px", "ACCOUNT")
        val v = AppViewModel(app).also { vm = it }
        waitFor("channels") { v.channels.isNotEmpty() }
        v.ensureVod(refresh = true)
        waitFor("the Plex titles") { v.vodAll("movie").any { it.playlistId == "px" } && v.vodAll("series").any { it.playlistId == "px" } }
        return v
    }
    private fun AppViewModel.plexMovie(id: Int = 10) = vodAll("movie").first { it.key == "px:m$id" }
    private fun failure(code: Int, cause: Throwable? = null) = PlaybackException("test", cause, code)

    // ---------------- setting up ----------------

    @Test
    fun aCodeThenTheLibrariesAddsThePlaylist() {
        TestData.seed(app)
        val v = AppViewModel(app).also { vm = it }
        v.openPlexSetup(null)
        val s = v.plexSetup
        s.signIn()
        waitFor("a code") { s.code == "AB12" }
        assertFalse(s.signedIn)
        fake.entered = true
        // Entering the code is all it takes: the server is added with its movie and TV libraries (owner, Dec 24, 2026).
        waitFor("the playlist") { v.playlists.any { it.isPlex } }
        assertNull(s.code)
        val added = v.playlists.single { it.isPlex }
        assertEquals("Plex (Test server)", added.name)
        assertEquals(listOf("Films", "Shows"), added.plex!!.libraries.map { it.title }) // no music
        waitFor("the show") { v.vodAll("series").any { it.playlistId == added.id } }
        waitFor("it to say it's connected") { added.id in v.plexReached }
        v.search("Second Movie")
        waitFor("it in Search") { !v.searching && v.searchResults?.any { r -> r.playlist.id == added.id && r.movies.size == 1 } == true }
        // Its libraries can be changed afterwards.
        v.openPlexSetup(added)
        waitFor("the libraries") { s.server != null && !s.busy }
        s.toggle("1"); s.toggle("2")
        v.savePlex(added.id)
        assertEquals("Choose at least one library.", s.message)
        s.toggle("1")
        v.savePlex(added.id)
        val p = v.playlists.single { it.isPlex }
        assertEquals(added.id, p.id); assertEquals(listOf("Films"), p.plex!!.libraries.map { it.title })
        assertFalse(p.liveOn); assertEquals(p.id, v.lastSavedPlaylist)
        assertEquals("ACCOUNT", hub.store.token(p.id))
        waitFor("only the movies") { v.vodAll("movie").count { it.playlistId == p.id } == 2 && v.vodAll("series").none { it.playlistId == p.id } }
        // It's still there after a restart, and the sign-in is in no playlist file.
        val again = Store(app).loadPlaylists().single { it.isPlex }
        assertEquals(p.plex, again.plex)
        val saved = app.filesDir.walkTopDown().filter { it.isFile && it.length() < 2_000_000 }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }
        for (secret in listOf("ACCOUNT", "\"SERVER\"", "127.0.0.1:${fake.base.substringAfterLast(':')}")) assertFalse(secret, secret in saved)
        // The log has no titles, names, addresses or sign-ins.
        val log = File(app.filesDir, "playback-log.txt").readText()
        for (secret in listOf("Test Movie", "Test server", "Films", "ACCOUNT", "AB12")) assertFalse(secret, secret in log)
        v.removePlaylist(p.id)
        waitFor("the sign-in to go") { hub.store.token(p.id) == null }
    }

    @Test
    fun theFormShowsTheCode() {
        TestData.seed(app)
        val v = AppViewModel(app).also { vm = it }
        hub.store.setToken("px", null)
        rule.setContent { PlexPane(v, playlist()) { } }
        rule.onNodeWithTag("plex-sign-in").assertIsDisplayed()
        rule.runOnUiThread { v.plexSetup.signIn() }
        waitFor("a code") { v.plexSetup.code != null }
        rule.onNodeWithTag("plex-code").assertIsDisplayed()
        rule.runOnUiThread { v.plexSetup.cancel() }
    }

    /** Signed in while the server is off: it says so, and coming back to the form goes on without a new code. */
    @Test
    fun aSignInIsKeptUntilTheServerAnswers() {
        TestData.seed(app)
        val v = AppViewModel(app).also { vm = it }
        val s = v.plexSetup
        fake.off = true; fake.entered = true
        v.openPlexSetup(null); s.signIn()
        waitFor("the answer") { s.message != null && !s.busy }
        assertTrue(s.message!!, "isn't added yet" in s.message!!)
        assertTrue(v.playlists.none { it.isPlex })
        s.cancel(); fake.off = false
        v.openPlexSetup(null)
        waitFor("the playlist") { v.playlists.any { it.isPlex } }
        assertEquals(1, fake.asked("POST /api/v2/pins").size)
        // The same server again: still one playlist.
        v.openPlexSetup(null); assertFalse(s.signedIn); s.signIn()
        waitFor("signed in again") { v.playlistSaved >= 2 }
        assertEquals(1, v.playlists.count { it.isPlex })
    }

    /** Owner, 1.35.0 beta 6: a movie that's on Plex is found with every other playlist's movies off, and among a title's copies. */
    @Test
    fun searchAndCopiesHaveThePlexTitle() {
        val other = Store(app).let { TestData.seed(app); it.loadPlaylists().first() }
        fake.movies = mapOf(10 to "Test Movie: Minus One")
        val v = appWithPlex()
        v.catalog.replace(other.id, sequenceOf(VodItem(key = "${other.id}:x1", playlistId = other.id, kind = "movie", name = "Test Movie Minus One (2020)", logo = null, url = "http://127.0.0.1:9/x.mp4", category = "Drama"))) { false }
        v.ensureVod(refresh = false)
        waitFor("both copies") { v.versionsOfItem(v.plexMovie()).map { it.playlistId }.toSet() == setOf("px", other.id) }
        for (p in v.playlists.filter { !it.isPlex }) v.setPlaylistContent(p.id, true, false)
        v.search("Test Movie: Minus One")
        waitFor("the search") { v.searchResults?.any { r -> r.playlist.id == "px" && r.movies.any { it.vod?.key == "px:m10" } } == true && !v.searching }
        assertTrue(v.searchResults!!.filter { it.playlist.id != "px" }.all { it.movies.isEmpty() })
        waitFor("one copy") { v.versionsOfItem(v.vodAll("movie").firstOrNull { it.key == "px:m10" } ?: return@waitFor false).map { it.playlistId } == listOf("px") }
    }

    /** Owner, 1.35.0 beta 6: the code showed for a moment, then another playlist's details did. Remote keys, whole app. */
    @Test
    fun theHighlightStaysInTheFormFromTheCodeToTheNewPlaylist() {
        TestData.seed(app)
        com.avidviewer.tv.data.AccountStore(app).save(com.avidviewer.tv.data.AccountApi.Linked("TVTOKEN_abcdefghijklmnopqrstuvwxyz", "viewer@example.com", "Living room", "d1"))
        val v = AppViewModel(app).also { vm = it }
        rule.setContent { com.avidviewer.tv.ui.AppRoot(v) }
        rule.runOnUiThread { rule.activity.window.decorView.requestFocus() }
        waitFor("channels") { v.channels.isNotEmpty() }
        /** Time for the app to put a lost highlight somewhere, which it does after about a quarter of a second. */
        fun settle() = repeat(8) { rule.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20) }
        fun ok() {
            rule.runOnUiThread {
                val t = android.os.SystemClock.uptimeMillis()
                for (a in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t, a, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 0))
            }
            settle()
        }
        fun shown(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        rule.runOnIdle { v.navSelect(com.avidviewer.tv.ui.Screen.SETTINGS) }; settle()
        rule.runOnIdle { v.settingsSection = "playlists" }; settle()
        rule.onAllNodesWithText("Add playlist").onFirst().requestFocus(); settle()
        rule.onNodeWithTag("type-plex").requestFocus(); ok()
        rule.onNodeWithTag("plex-sign-in").requestFocus(); ok()
        waitFor("a code") { v.plexSetup.code != null }
        settle()
        assertTrue("the code stays on screen", shown("plex-code") && v.plexSetup.code == "AB12")
        rule.onNodeWithTag("plex-cancel").assertIsFocused()
        // Going to another playlist and back: the same code is still there and still waited for.
        rule.onAllNodesWithText("My provider").onFirst().requestFocus(); settle()
        assertFalse(shown("plex-code")); assertEquals("AB12", v.plexSetup.code)
        rule.onAllNodesWithText("Add playlist").onFirst().requestFocus(); settle()
        assertTrue("the code again", shown("plex-code"))
        rule.onNodeWithTag("plex-cancel").requestFocus(); settle()
        assertEquals(1, fake.asked("POST /api/v2/pins").size)
        fake.entered = true
        waitFor("the playlist") { v.playlists.any { it.isPlex } }
        settle(); settle()
        assertTrue("the new playlist's own page", rule.onAllNodesWithText("Sign-in & libraries", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("says it's connected", shown("pl-plex-connected"))
        // Its libraries: the highlight can go in and out without leaving the playlist.
        rule.onNode(androidx.compose.ui.test.hasText("Sign-in & libraries", substring = true) and androidx.compose.ui.test.hasClickAction()).requestFocus(); ok()
        waitFor("the libraries") { v.plexSetup.server != null && !v.plexSetup.busy }
        settle()
        rule.onNodeWithTag("plex-again").requestFocus(); ok()
        waitFor("another code") { v.plexSetup.code != null || v.plexSetup.server != null }
        settle()
        assertTrue("still that playlist", shown("pl-plex-connected") && (shown("plex-cancel") || shown("plex-save")))
    }

    @Test
    fun signedOutByPlexAsksToSignInAgain() {
        fake.signedOut = true
        val v = TestData.seed(app).let { AppViewModel(app).also { vm = it } }
        hub.store.setToken("px", "OLD")
        v.openPlexSetup(playlist())
        waitFor("the answer") { !v.plexSetup.busy }
        assertFalse(v.plexSetup.signedIn); assertTrue(v.plexSetup.message!!.contains("Sign in again"))
    }

    // ---------------- the connection ----------------

    @Test
    fun theSignInGoesOnlyToThatServerAndNeverInAnAddress() {
        signedIn()
        val real = hub.resolve(Plex.ref("px", "/library/parts/10/1/file.mkv"))
        assertEquals(fake.base + "/library/parts/10/1/file.mkv", real)
        assertEquals("SERVER", hub.headers(real)["X-Plex-Token"])
        assertTrue(hub.headers(fake.base + "1/live.ts").isEmpty())
        assertTrue(hub.headers("http://provider.example/live/1.ts").isEmpty())
        assertEquals("http://provider.example/live/1.ts", hub.resolve("http://provider.example/live/1.ts"))
        assertTrue(fake.seen.none { "SERVER" in it.line || "ACCOUNT" in it.line })
        assertTrue(fake.seen.filter { "/library/" in it.line }.all { it.token == "SERVER" })
        hub.remove("px")
        assertTrue(hub.headers(real).isEmpty())
    }

    @Test
    fun aServerThatIsOffIsSaidOnceAndFoundAgainLater() {
        signedIn(); fake.off = true
        fun kind() = try { hub.connection("px"); null } catch (e: PlexProblem) { e.kind }
        assertEquals(PlexProblem.Kind.SERVER_OFF, kind())
        val asked = fake.seen.size
        assertEquals(PlexProblem.Kind.SERVER_OFF, kind()); assertEquals(asked, fake.seen.size) // not asked again at once
        fake.off = false; clock += 21_000
        assertNull(kind())
    }

    @Test
    fun aNewServerSignInIsFetchedAndTheHomeServerWorksWithoutPlexTv() {
        signedIn()
        hub.ask("px") { }
        fake.token = "SERVER2" // the old one stops working
        assertEquals(2, hub.ask("px") { hub.api.libraries(it) }.size)
        // plex.tv no longer accepts this TV, or can't be reached: the address that worked last is enough at home.
        fake.signedOut = true
        val later = PlexHub(PlexStore(app), hub.api).also { it.use(listOf(playlist())) }
        assertEquals(fake.base, later.connection("px").base)
    }

    @Test
    fun picturesAreFetchedWithTheSignInAndFiledWithoutIt() {
        signedIn()
        val client = okhttp3.OkHttpClient.Builder().addInterceptor(PlexPictures()).build()
        val ref = Plex.picture("px", "/library/metadata/10/thumb/1", 400, 600)!!
        client.newCall(okhttp3.Request.Builder().url(ref).build()).execute().use {
            assertEquals("a picture", it.body!!.string()); assertTrue(Plex.isRef(it.request.url.toString()))
        }
        assertEquals("SERVER", fake.asked("/photo/:/transcode").single().token)
    }

    @Test
    fun onlyHomeAddressesAreTriedWithoutEncryption() {
        assertTrue(PlexApi.isPrivate("192.168.1.9")); assertTrue(PlexApi.isPrivate("10.1.2.3")); assertTrue(PlexApi.isPrivate("172.20.0.1"))
        assertFalse(PlexApi.isPrivate("172.32.0.1")); assertFalse(PlexApi.isPrivate("8.8.8.8")); assertFalse(PlexApi.isPrivate("my.server.example"))
    }

    // ---------------- the library ----------------

    @Test
    fun aBigLibraryIsReadPageByPage() {
        signedIn()
        fake.movies = (1..450).associate { 1000 + it to "Movie $it" }
        val got = ArrayList<VodItem>()
        assertEquals(450 to 1, hub.load(playlist(), got::add) { })
        assertEquals(451, got.map { it.key }.distinct().size)
        assertEquals(3, fake.asked("/library/sections/1/all").size)
        val m = got.first()
        assertEquals("px:m1001", m.key); assertEquals("Plex · Films", m.category); assertEquals("2020", m.year)
        assertEquals("1001", Plex.ratingKey(m.url)); assertTrue(Plex.isRef(m.logo))
    }

    @Test
    fun titlesHaveTheirDetailsAndEpisodes() {
        val v = appWithPlex()
        v.openVodDetail(v.plexMovie())
        waitFor("details") { v.vodInfo != null }
        assertEquals("About it", v.vodInfo!!.plot); assertEquals("1h 40m", v.vodInfo!!.duration); assertEquals("PG-13", v.vodInfo!!.certification)
        v.openVodDetail(v.vodAll("series").first { it.playlistId == "px" })
        waitFor("episodes") { v.detailEpisodes?.isNotEmpty() == true }
        assertEquals(listOf("Part 1", "Part 2"), v.detailEpisodes!!.map { it.title })
    }

    @Test
    fun theSavedTitlesStayWhenTheServerIsOff() {
        val v = appWithPlex()
        fake.off = true
        v.syncAllPlaylists(force = true)
        waitFor("the problem") { v.plexProblems["px"] != null }
        assertTrue(v.vodAll("movie").any { it.playlistId == "px" })
        fake.off = false; clock += 60_000; fake.stamp = 2; fake.movies = mapOf(10 to "Test Movie")
        v.syncAllPlaylists(force = true)
        waitFor("the change") { v.vodAll("movie").count { it.playlistId == "px" } == 1 }
        assertNull(v.plexProblems["px"])
    }

    // ---------------- playing ----------------

    @Test
    fun theOriginalFileIsPlayedWithTheSignIn() {
        val v = appWithPlex()
        v.playVod(v.plexMovie())
        waitFor("the player's request") { fake.asked("/library/parts/10/").isNotEmpty() }
        assertTrue(fake.asked("/library/parts/10/").all { it.token == "SERVER" })
        val item = v.player.currentMediaItem!!.localConfiguration!!
        assertTrue(Plex.isRef(item.uri.toString()))
        assertEquals(listOf("English"), item.subtitleConfigurations.map { it.label }) // the one beside the file
        v.closeFullScreen()
        assertNull(v.vodPlaying)
    }

    @Test
    fun aFileThisTvCannotPlayIsConvertedFromTheSameMoment() {
        val v = appWithPlex()
        v.resumeForTests("px:m10", 600_000)
        v.playVod(v.plexMovie())
        waitFor("the player") { v.player.mediaItemCount > 0 }
        rule.runOnUiThread { v.playerFailedForTests(failure(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)) }
        waitFor("the conversion") { fake.asked("/universal/start.m3u8").isNotEmpty() }
        assertTrue(fake.asked("/universal/start.m3u8").all { "offset=600&" in it.line && "directStream=0" in it.line && it.token == "SERVER" })
        assertEquals(600_000L, v.player.currentPosition)
        v.closeFullScreen()
        waitFor("the conversion to be stopped") { fake.asked("/universal/stop").isNotEmpty() }
    }

    @Test
    fun aServerThatCannotConvertSaysSo() {
        val v = appWithPlex()
        fake.canConvert = false
        v.playVod(v.plexMovie())
        waitFor("the player") { v.player.mediaItemCount > 0 }
        rule.runOnUiThread { v.playerFailedForTests(failure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)) }
        waitFor("the message") { v.playerError == PlexProblem.Kind.CONVERT.text }
        assertTrue(fake.asked("/universal/start.m3u8").isEmpty())
    }

    @Test
    fun aTitleThatIsGoneAndAServerThatIsOffHaveTheirOwnMessages() {
        val v = appWithPlex()
        val gone = v.plexMovie(11)
        fake.movies = mapOf(10 to "Test Movie")
        v.resumeForTests("px:m11", 600_000)
        v.playVod(gone)
        waitFor("the message") { v.playerError == PlexProblem.Kind.GONE.text }
        v.closeFullScreen()
        assertEquals(600_000L, v.resumeOf("px:m11")) // its place isn't lost
        fake.off = true
        v.playVod(v.plexMovie())
        waitFor("the message") { v.playerError == PlexProblem.Kind.SERVER_OFF.text }
    }

    @Test
    fun awayFromHomeARefusalNamesThePaidPlan() {
        signedIn()
        assertEquals(PlexProblem.Kind.REFUSED, hub.refusal("px", 403)) // at home (or not connected yet)
        assertEquals(PlexProblem.Kind.GONE, hub.refusal("px", 404))
        val away = PlexApi.Connected("x", fake.base, "SERVER", "from outside the home network", home = false)
        try {
            // The same rule, from a server reached from outside.
            hub.javaClass.getDeclaredField("connected").apply { isAccessible = true }.get(hub).let { @Suppress("UNCHECKED_CAST") (it as MutableMap<String, PlexApi.Connected>)["px"] = away }
            hub.ask("px") { throw PlexApi.Refused(403) }
            fail("no problem")
        } catch (e: PlexProblem) { assertEquals(PlexProblem.Kind.REMOTE_PLAN, e.kind) }
    }

    // ---------------- places and watched marks ----------------

    @Test
    fun whatWasWatchedOnPlexComesInAndTheNewerPlaceWins() {
        val now = System.currentTimeMillis() / 1000
        fake.movieState = ""","viewOffset":900000,"lastViewedAt":${now - 100}"""
        fake.episodeState = ""","viewCount":1,"lastViewedAt":${now - 50}"""
        val v = appWithPlex()
        v.refreshPlexPlaces(force = true)
        waitFor("the place") { v.resumeOf("px:m10") == 900_000L }
        waitFor("the mark") { v.isWatched("px:s20:1:1") }
        // Watched further here since: Plex's older place doesn't replace it.
        v.resumeForTests("px:m10", 1_500_000)
        hub.store.setPlayedAt("px", 0)
        v.refreshPlexPlaces(force = true)
        v.openVodDetail(v.plexMovie()); waitFor("details") { v.vodInfo != null }
        assertEquals(1_500_000L, v.resumeOf("px:m10"))
    }

    @Test
    fun marksReachPlexAndWaitWhileTheServerIsOff() {
        val v = appWithPlex()
        val show = v.vodAll("series").first { it.playlistId == "px" }
        v.openVodDetail(show); waitFor("episodes") { v.detailEpisodes?.isNotEmpty() == true }
        val e = v.detailEpisodes!!
        v.setEpisodesWatched(show, listOf(e[0]), true)
        waitFor("the mark") { fake.asked("PUT /:/scrobble").any { "key=21 " in it.line } && hub.store.waiting("px").isEmpty() }
        fake.off = true
        v.setEpisodesWatched(show, listOf(e[1]), true)
        waitFor("the mark to wait") { hub.store.waiting("px") == mapOf("22" to true) }
        fake.off = false; clock += 60_000
        v.refreshPlexPlaces(force = true)
        waitFor("the waiting mark") { fake.asked("PUT /:/scrobble").any { "key=22 " in it.line } }
    }

    @Test
    fun anotherProfileKeepsItsOwnPlaces() {
        fake.movieState = ""","viewOffset":900000,"lastViewedAt":${System.currentTimeMillis() / 1000}"""
        val v = appWithPlex()
        v.nextPlexWatcher("px") // the only profile → nobody
        assertEquals("", v.playlists.first { it.id == "px" }.plex!!.watchProfile)
        val show = v.vodAll("series").first { it.playlistId == "px" }
        v.openVodDetail(show); waitFor("episodes") { v.detailEpisodes?.isNotEmpty() == true }
        v.setEpisodesWatched(show, v.detailEpisodes!!, true)
        shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(300)
        assertTrue(fake.asked("scrobble").isEmpty())
    }

    @Test
    fun aPlaylistSavedBeforePlexIsUnchanged() {
        TestData.seed(app)
        assertTrue(Store(app).loadPlaylists().all { it.plex == null && !it.isPlex })
        assertTrue(Playlist("a", "A", "m3u").isM3u); assertFalse(playlist().isM3u)
    }
}
