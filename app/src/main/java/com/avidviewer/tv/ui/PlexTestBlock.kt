package com.avidviewer.tv.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.PlexApi
import com.avidviewer.tv.data.PlexTestAuth
import com.avidviewer.tv.data.PlexTestStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Plex connection test's state, kept while the viewer moves around the app (Dec 24, 2026; data/PlexTest.kt). */
class PlexTestState(
    context: Context,
    private val scope: CoroutineScope,
    private val log: PlaybackLog,
    version: String,
    private val store: PlexTestStore = PlexTestStore(context),
    private val pollMs: Long = 2_000L,
    private val api: PlexApi = PlexApi(store.clientId, version),
) {
    var signedIn by mutableStateOf(store.token != null); private set
    var code by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    var server by mutableStateOf<PlexApi.Connected?>(null); private set
    var items by mutableStateOf<List<PlexApi.Item>>(emptyList()); private set
    var results by mutableStateOf<List<String>>(emptyList()); private set
    private var job: Job? = null
    /** Counts the tasks started, so one that was replaced doesn't end the newer one's "busy". */
    private var turn = 0
    private var playing: PlexApi.Item? = null

    fun signIn() {
        job?.cancel(); message = null; busy = true
        val mine = ++turn
        job = scope.launch {
            try {
                val pin = withContext(Dispatchers.IO) { api.newPin() }
                code = pin.code
                val until = System.currentTimeMillis() + pin.expiresInSec * 1000
                while (System.currentTimeMillis() < until) {
                    delay(pollMs)
                    // A moment without a connection doesn't end the wait.
                    val token = withContext(Dispatchers.IO) { try { api.pinToken(pin.id) } catch (e: PlexApi.Refused) { if (e.code == 404) throw e; null } catch (_: java.io.IOException) { null } } ?: continue
                    store.token = token; signedIn = true; code = null
                    note("signed in")
                    look()
                    return@launch
                }
                code = null; message = "The code ran out. Choose Sign in to Plex for a new one."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                code = null
                message = if (e is PlexApi.Refused && e.code == 404) "The code ran out. Choose Sign in to Plex for a new one." else "Couldn't get a code from Plex${why(e)}. Check the connection and try again."
                note("sign-in failed${why(e)}")
            } finally { if (mine == turn) busy = false }
        }
    }

    fun cancel() { turn++; job?.cancel(); code = null; busy = false }

    fun find() {
        job?.cancel(); busy = true
        val mine = ++turn
        job = scope.launch { try { look() } finally { if (mine == turn) busy = false } }
    }

    private suspend fun look() {
        val token = store.token ?: run { signedIn = false; return }
        message = "Looking for your Plex server…"; server = null; items = emptyList(); PlexTestAuth.use(null)
        try {
            val found = withContext(Dispatchers.IO) { api.servers(token) }
            if (found.isEmpty()) { message = "Plex says this account has no server. Check that the server is running and signed in to the same account."; note("no server on the account"); return }
            var last: Exception? = null
            for (s in found) {
                val c = try { withContext(Dispatchers.IO) { api.connect(s) } } catch (e: java.io.IOException) { last = e; continue }
                server = c; PlexTestAuth.use(c)
                note("connected: ${c.how}")
                items = withContext(Dispatchers.IO) { api.newest(c) }
                note("${items.count { !it.episode }} movies and ${items.count { it.episode }} episodes listed")
                message = if (items.isEmpty()) "Connected, but no movies or episodes were found in its libraries." else null
                return
            }
            message = "Found ${found.first().name}, but this TV couldn't connect to it${why(last)}. Check that it's on and on the same network."
            note("couldn't connect${why(last)}")
        } catch (e: PlexApi.Refused) {
            if (e.code == 401 && server == null) { signOut(); message = "Plex signed this TV out. Sign in again." } else message = "Plex refused the request${why(e)}."
            note("refused${why(e)}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Couldn't read from Plex${why(e)}. Try again."
            note("couldn't read${why(e)}")
        }
    }

    fun signOut() {
        store.token = null; signedIn = false; code = null; server = null; items = emptyList(); message = null
        PlexTestAuth.use(null)
    }

    /** The address to play for [i]; the sign-in isn't in it. */
    fun start(i: PlexApi.Item): String? {
        val c = server ?: return null
        playing = i
        note("playing ${kind(i)}: ${i.format}, ${c.how}")
        return c.base + i.part
    }

    /** Back from full screen: [pictureMs] is how long the picture took (null: none came), [error] what the player said. */
    fun finished(pictureMs: Long?, error: String?) {
        val i = playing ?: return
        playing = null
        val said = when {
            error != null -> "Stopped with a problem: $error"
            pictureMs == null -> "No picture came."
            else -> "Played. The picture came after ${"%.1f".format(java.util.Locale.US, pictureMs / 1000.0)} s."
        }
        results = (listOf("${i.title} (${i.format}): $said") + results).take(6)
        note("${kind(i)}, ${i.format}: $said")
    }

    private fun kind(i: PlexApi.Item) = if (i.episode) "an episode" else "a movie"
    /** Never an exception's own words: they can hold the server's address. */
    private fun why(e: Exception?) = when (e) { null -> ""; is PlexApi.Refused -> " (answer ${e.code})"; else -> " (${e.javaClass.simpleName})" }
    /** Titles, names and addresses are never written to the log. */
    private fun note(text: String) = log.add(PlaybackLog.DEVICE, "", "Plex test: $text")
}

/** Settings › Updates & about, beta builds only. */
@Composable
internal fun PlexTestBlock(s: PlexTestState, play: (PlexApi.Item) -> Unit) {
    SettingBlock("Plex connection test", "A test for Plex support. Sign in, then play a movie and an episode from your Plex server. The sign-in stays on this TV, and nothing on your server is changed.") {
        s.code?.let {
            Label("On your phone or computer, go to plex.tv/link and enter:", size = 13.sp, color = C.Soft, lines = 2)
            Label(it, size = 34.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.testTag("plex-code"))
            Label("This screen updates by itself once you've entered it.", size = 12.sp)
        }
        s.server?.let { Label("Connected to ${it.name} (${it.how})", size = 13.sp, color = C.Soft, lines = 2, modifier = Modifier.testTag("plex-server")) }
        s.message?.let { Label(it, size = 13.sp, color = C.Accent, lines = 3, modifier = Modifier.testTag("plex-message")) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.code != null) TvButton("Cancel", modifier = Modifier.testTag("plex-cancel")) { s.cancel() }
            else if (!s.signedIn) TvButton("Sign in to Plex", primary = true, busy = s.busy, modifier = Modifier.testTag("plex-sign-in")) { s.signIn() }
            else {
                TvButton(if (s.server == null) "Find my server" else "Look again", primary = s.server == null, busy = s.busy, modifier = Modifier.testTag("plex-find")) { s.find() }
                TvButton("Sign out", modifier = Modifier.testTag("plex-sign-out")) { s.cancel(); s.signOut() }
            }
        }
        for (episodes in listOf(false, true)) {
            val some = s.items.filter { it.episode == episodes }
            if (some.isNotEmpty()) Label(if (episodes) "Newest episodes" else "Newest movies", size = 13.sp, color = C.Text, weight = FontWeight.SemiBold)
            some.forEach { i -> TvButton("▶ ${i.title.take(60)}  (${i.format})", modifier = Modifier.testTag("plex-play-${i.id}")) { play(i) } }
        }
        s.results.forEach { Label(it, size = 12.sp, color = C.Soft, lines = 3, modifier = Modifier.testTag("plex-result")) }
        if (s.results.isNotEmpty()) Label("The results are in the playback log below, without titles. Send playback log shares it.", size = 11.sp, lines = 2)
    }
}
