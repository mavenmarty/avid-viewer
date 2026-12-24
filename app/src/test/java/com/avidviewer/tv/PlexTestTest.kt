package com.avidviewer.tv

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.PlexApi
import com.avidviewer.tv.data.PlexTestAuth
import com.avidviewer.tv.data.PlexTestStore
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.PlexTestBlock
import com.avidviewer.tv.ui.PlexTestState
import com.avidviewer.tv.ui.Screen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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
    @Volatile var entered = false
    @Volatile var signedOut = false
    /** Replaces the server's addresses. */
    @Volatile var links: String? = null
    val base get() = "http://127.0.0.1:${server.localPort}"

    private fun link(uri: String, local: Boolean) = """{"uri":"$uri","address":"127.0.0.1","port":1,"local":$local,"relay":false}"""
    private fun titles(path: String) = when {
        "/sections/1/" in path -> """{"MediaContainer":{"Metadata":[{"ratingKey":"10","title":"Test Movie","addedAt":5,"Media":[{"videoResolution":"1080","videoCodec":"h264","audioCodec":"dca","container":"mkv","Part":[{"key":"/library/parts/10/1/file.mkv"}]}]},{"ratingKey":"11","title":"No file"}]}}"""
        "/sections/2/" in path -> """{"MediaContainer":{"Metadata":[{"ratingKey":"20","title":"Pilot","grandparentTitle":"Test Show","parentIndex":1,"index":2,"addedAt":6,"Media":[{"videoResolution":"4k","videoCodec":"hevc","audioCodec":"eac3","container":"mp4","Part":[{"key":"/library/parts/20/1/file.mp4"}]}]}]}}"""
        else -> """{"MediaContainer":{}}"""
    }

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use { conn ->
                    val r = conn.getInputStream().bufferedReader()
                    val first = r.readLine() ?: return@use
                    var token: String? = null
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("X-Plex-Token:", true)) token = l.substringAfter(':').trim() }
                    seen.add(Seen(first, token))
                    val path = first.split(" ")[1]
                    val (status, body) = when {
                        first.startsWith("POST /api/v2/pins") -> 201 to """{"id":77,"code":"AB12","expiresIn":900,"authToken":null}"""
                        path == "/api/v2/pins/77" -> 200 to (if (entered) """{"id":77,"code":"AB12","authToken":"ACCOUNT"}""" else """{"id":77,"code":"AB12","authToken":null}""")
                        path.startsWith("/api/v2/resources") -> if (signedOut) 401 to "{}" else 200 to
                            """[{"name":"A player","provides":"client"},{"name":"Test server","provides":"server","owned":true,"accessToken":"SERVER","connections":[${links ?: (link("http://127.0.0.1:1", true) + "," + link(base, true))}]}]"""
                        token != "SERVER" -> 401 to "{}"
                        path == "/library/sections" -> 200 to """{"MediaContainer":{"Directory":[{"key":"1","type":"movie"},{"key":"2","type":"show"},{"key":"3","type":"artist"}]}}"""
                        path.startsWith("/library/sections/") -> 200 to titles(path)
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

/** Dec 24, 2026: the Plex connection test signs in with a code, finds the server, and never leaks the sign-in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class PlexTestTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val plex = FakePlex()
    private val logFile by lazy { File(tmp.root, "log.txt") }

    private val scope = CoroutineScope(Dispatchers.Main)

    @After fun close() {
        scope.cancel(); shadowOf(android.os.Looper.getMainLooper()).idle()
        plex.close(); PlexTestAuth.use(null)
    }

    /** Runs what's waiting on the screen's thread (Robolectric's clock only moves when told) until [ok]. */
    private fun waitFor(ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting")
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20)
        }
    }

    private fun api() = PlexApi("client-1", "1.35.0", plex.base, plex.base)
    private fun state() = PlexTestState(app, scope, PlaybackLog(logFile), "1.35.0", pollMs = 50L, api = api())

    @Test
    fun signingInWithTheCodeListsAMovieAndAnEpisode() {
        val s = state()
        rule.setContent { PlexTestBlock(s) { } }
        rule.runOnUiThread { s.signIn() }
        waitFor { s.code != null }
        rule.onNodeWithTag("plex-code").assertIsDisplayed()
        assertFalse(s.signedIn)
        plex.entered = true
        waitFor { s.items.isNotEmpty() && !s.busy }
        assertNull(s.code); assertNull(s.message)
        assertEquals(listOf("Test Movie", "Test Show · S1 E2 · Pilot"), s.items.map { it.title })
        assertEquals("1080p · H264 · DCA · MKV", s.items[0].format)
        assertEquals("home network", s.server!!.how)
        assertEquals("ACCOUNT", PlexTestStore(app).token)
        // The sign-in goes in a header only, and each place gets its own.
        assertTrue(plex.seen.none { "SERVER" in it.line || "ACCOUNT" in it.line })
        assertTrue(plex.seen.filter { "/library/" in it.line }.all { it.token == "SERVER" })
        // The log has no titles, names, addresses or sign-ins.
        val url = s.start(s.items[0])!!
        rule.runOnUiThread { s.finished(1_200, null) }
        rule.waitForIdle()
        assertTrue(s.results.single().contains("The picture came after 1.2 s"))
        assertFalse("SERVER" in url)
        val log = logFile.readText()
        for (secret in listOf("Test Movie", "Test server", "127.0.0.1", "SERVER", "ACCOUNT", "AB12")) assertFalse(secret, secret in log)
        assertTrue("connected: home network" in log)
    }

    @Test
    fun aServerThatDoesNotAnswerIsSaid() {
        PlexTestStore(app).token = "ACCOUNT"
        plex.links = """{"uri":"http://127.0.0.1:1","address":"127.0.0.1","port":1,"local":true,"relay":false}"""
        val s = state()
        rule.runOnUiThread { s.find() }
        waitFor { !s.busy }
        assertTrue(s.message!!, "couldn't connect" in s.message!!)
        assertTrue(s.signedIn)
    }

    @Test
    fun signedOutByPlexAsksToSignInAgain() {
        PlexTestStore(app).token = "ACCOUNT"
        plex.signedOut = true
        val s = state()
        rule.runOnUiThread { s.find() }
        waitFor { !s.busy }
        assertFalse(s.signedIn); assertNull(PlexTestStore(app).token)
        assertTrue(s.message!!.contains("Sign in again"))
    }

    @Test
    fun theSignInGoesOnlyToThatServer() {
        PlexTestAuth.use(PlexApi.Connected("x", "http://10.0.0.5:32400", "SERVER", "home network"))
        assertEquals(mapOf("X-Plex-Token" to "SERVER"), PlexTestAuth.headers("http://10.0.0.5:32400/library/parts/1/file.mkv"))
        assertTrue(PlexTestAuth.headers("http://10.0.0.5:324001/live.ts").isEmpty())
        assertTrue(PlexTestAuth.headers("http://provider.example/live/1.ts").isEmpty())
        PlexTestAuth.use(null)
        assertTrue(PlexTestAuth.headers("http://10.0.0.5:32400/library/parts/1/file.mkv").isEmpty())
    }

    @Test
    fun onlyHomeAddressesAreTriedWithoutEncryption() {
        assertTrue(PlexApi.isPrivate("192.168.1.9")); assertTrue(PlexApi.isPrivate("10.1.2.3")); assertTrue(PlexApi.isPrivate("172.20.0.1"))
        assertFalse(PlexApi.isPrivate("172.32.0.1")); assertFalse(PlexApi.isPrivate("8.8.8.8")); assertFalse(PlexApi.isPrivate("my.server.example"))
    }
}

/** Playing from the test: the app's own player asks the server with the sign-in, and nothing about the title is kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlexTestPlayTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val plex = FakePlex()
    private var vm: AppViewModel? = null

    @After
    fun stop() {
        vm?.viewModelScope?.cancel(); shadowOf(android.os.Looper.getMainLooper()).idle()
        plex.close(); PlexTestAuth.use(null)
    }

    private fun idleUntil(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for: $what")
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(20)
        }
    }

    @Test
    fun theTitlePlaysWithTheSignInAndBackReturnsToSettings() {
        TestData.seed(app)
        PlexTestStore(app).token = "ACCOUNT"
        val vm = AppViewModel(app).also { this.vm = it }
        idleUntil("channels") { vm.channels.isNotEmpty() }
        val s = PlexTestState(app, vm.viewModelScope, vm.playbackLog, "1.35.0", api = PlexApi("client-1", "1.35.0", plex.base, plex.base))
        s.find()
        idleUntil("titles") { s.items.isNotEmpty() }
        vm.navSelect(Screen.SETTINGS)
        val resume = vm.resumeOf("plex-test:10")
        vm.playPlexTest(s.items[0], s)
        assertEquals(Screen.PLAYER, vm.screen); assertNotNull(vm.vodPlaying)
        idleUntil("the player's request") { plex.seen.any { "/library/parts/10/" in it.line } }
        assertTrue(plex.seen.filter { "/library/parts/10/" in it.line }.all { it.token == "SERVER" })
        vm.closeFullScreen()
        assertEquals(Screen.SETTINGS, vm.screen); assertNull(vm.vodPlaying)
        assertEquals(resume, vm.resumeOf("plex-test:10")); assertFalse(vm.isWatched("plex-test:10"))
    }
}
