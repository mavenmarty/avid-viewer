package com.avidviewer.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.PlexApi
import com.avidviewer.tv.data.PlexLibrary
import com.avidviewer.tv.data.PlexSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adding or changing a Plex playlist (1.35.0): a code to enter at plex.tv/link, then the server, then its libraries.
 * A new playlist is saved as soon as its server answers, with every library (owner, 1.35.0 beta 6: nobody could tell
 * that a linked server still had to be added); a changed one when Save is pressed. The sign-in is handed over then ([Done]).
 */
class PlexSetup(private val api: PlexApi, private val scope: CoroutineScope, private val note: (String) -> Unit,
    /** A new playlist's server answered: it's added at once, with all its libraries. */
    private val ready: () -> Unit = {}, private val pollMs: Long = 2_000L) {
    /** What was chosen. [token] is the Plex account's sign-in. */
    class Done(val token: String, val server: PlexApi.Connected, val source: PlexSource)

    var code by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    /** The account's servers, when there's more than one to choose from. */
    var servers by mutableStateOf<List<PlexApi.Server>>(emptyList()); private set
    var server by mutableStateOf<PlexApi.Connected?>(null); private set
    var libraries by mutableStateOf<List<PlexLibrary>>(emptyList()); private set
    var chosen by mutableStateOf<Set<String>>(emptySet()); private set
    /** Signed in during this set-up, or before it for a playlist being changed. */
    val signedIn get() = token != null

    /** A new playlist was started and isn't added yet: the form opens on it again. */
    val unfinished get() = existing == null && (code != null || token != null)

    private var token by mutableStateOf<String?>(null)
    private var serverId = ""
    private var existing by mutableStateOf<PlexSource?>(null)
    private var job: Job? = null
    /** Counts the steps started, so one that was replaced doesn't end the newer one's "busy". */
    private var turn = 0

    /**
     * Starts over: for a new playlist, or for [source] with the [saved] sign-in (null: it was signed out). Leaving the
     * form for a new playlist doesn't lose the code or the sign-in: the wait goes on, and coming back shows it.
     */
    fun open(source: PlexSource?, saved: String?) {
        if (source == null && existing == null && (code != null || busy)) return
        cancel()
        token = saved ?: token.takeIf { source == null && existing == null }
        existing = source; serverId = ""
        servers = emptyList(); server = null; libraries = emptyList(); chosen = emptySet(); message = null
        if (token != null) step { findServers() }
    }

    /** Saved: the next set-up starts from the beginning. */
    fun finished() { cancel(); token = null; existing = null; servers = emptyList(); server = null; libraries = emptyList(); message = null }

    fun cancel() { turn++; job?.cancel(); code = null; busy = false }

    private fun step(run: suspend () -> Unit) {
        job?.cancel(); message = null; busy = true
        val mine = ++turn
        job = scope.launch {
            try { run() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: PlexApi.Refused) {
                code = null
                if (e.code == 401) { token = null; servers = emptyList(); server = null; message = "Plex signed this TV out. Sign in again." }
                else message = "Plex refused the request (answer ${e.code}). Try again."
                note("set-up refused (answer ${e.code})")
            } catch (e: Exception) {
                code = null; message = "Couldn't reach Plex. Check the TV's internet connection and try again."
                note("set-up couldn't reach Plex")
            } finally { if (mine == turn) busy = false }
        }
    }

    fun signIn() = step {
        token = null
        val pin = withContext(Dispatchers.IO) { api.newPin() }
        code = pin.code
        val until = System.currentTimeMillis() + pin.expiresInSec * 1000
        while (System.currentTimeMillis() < until) {
            delay(pollMs)
            // A moment without a connection doesn't end the wait; 404 is a code that ran out.
            val t = withContext(Dispatchers.IO) {
                try { api.pinToken(pin.id) } catch (e: PlexApi.Refused) { if (e.code == 404) "" else null } catch (_: java.io.IOException) { null }
            } ?: continue
            if (t.isEmpty()) break
            token = t; code = null
            note("signed in")
            findServers()
            return@step
        }
        code = null; message = "The code ran out. Choose Sign in with Plex for a new one."
    }

    /** Looks for the account's servers again. */
    fun look() = step { findServers() }

    private suspend fun findServers() {
        val t = token ?: return
        server = null; libraries = emptyList()
        val found = withContext(Dispatchers.IO) { api.servers(t) }
        servers = found
        if (found.isEmpty()) { message = "You're signed in, but this Plex account has no server. Check that yours is on and signed in to the same account, then look again."; note("no server on the account"); return }
        val same = found.firstOrNull { it.id == existing?.serverId }
        if (same != null) connect(same) else if (found.size == 1) connect(found[0]) else note("${found.size} servers to choose from")
    }

    fun choose(s: PlexApi.Server) = step { connect(s) }

    private suspend fun connect(s: PlexApi.Server) {
        val c = try { withContext(Dispatchers.IO) { api.connect(s) } } catch (e: java.io.IOException) {
            message = if (e is PlexApi.Refused) "${s.name} refused this account (answer ${e.code})." else "You're signed in, but this TV couldn't connect to ${s.name}, so it isn't added yet. Check that it's on, and that this TV is on the same network, then look again."
            note("couldn't connect to the server")
            return
        }
        val libs = withContext(Dispatchers.IO) { api.libraries(c) }.map { it.first }
        note("connected: ${c.how}, ${libs.size} libraries")
        serverId = s.id
        libraries = libs
        val before = existing?.takeIf { it.serverId == s.id }?.libraries?.map { it.key }?.toSet()
        chosen = libs.map { it.key }.filter { before == null || it in before }.toSet()
        if (libs.isEmpty()) { message = "You're signed in, but ${s.name} has no movie or TV library yet. Add one in Plex, then look again."; return }
        server = c
        if (existing == null) ready()
    }

    /** Back to the list of servers. */
    fun otherServer() { server = null; libraries = emptyList(); message = null }

    fun toggle(key: String) { chosen = if (key in chosen) chosen - key else chosen + key }

    fun done(): Done? {
        val t = token; val c = server
        val libs = libraries.filter { it.key in chosen }
        if (t == null || c == null) return null
        if (libs.isEmpty()) { message = "Choose at least one library."; return null }
        return Done(t, c, PlexSource(serverId, c.name, libs, existing?.watchProfile.orEmpty()))
    }
}

/**
 * Starts the set-up while a form for it is on screen. For a playlist being changed, closing the form drops it; a new
 * one keeps waiting for its code to be entered (Cancel stops it), and the server is added wherever the viewer is by then.
 */
@Composable
internal fun PlexSetupOpen(vm: AppViewModel, existing: Playlist?) =
    DisposableEffect(existing?.id) { vm.openPlexSetup(existing); onDispose { if (existing != null) vm.plexSetup.cancel() } }

/** The form for changing a Plex playlist. */
@Composable
internal fun PlexPane(vm: AppViewModel, existing: Playlist, onCancel: () -> Unit) {
    PlexSetupOpen(vm, existing)
    LazyColumn(Modifier.fillMaxSize().testTag("plex-pane"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Label("Edit ${existing.name}", size = 17.sp, color = C.Text, weight = FontWeight.Bold) }
        plexItems(vm, existing, onCancel)
    }
}

/** The set-up's rows; the same for a new playlist, under the type buttons, and for [existing]. */
internal fun LazyListScope.plexItems(vm: AppViewModel, existing: Playlist?, onCancel: (() -> Unit)?) {
    item(key = "plex-steps") { PlexSteps(vm, existing, onCancel) }
}

/**
 * Each step of the set-up. The steps change by themselves (a code arrives, it's entered on a phone, the server
 * answers), so the main button is one button that stays and changes its words: when each step had its own, the one
 * just pressed went away, the highlight fell onto the list of playlists, and that closed the form and dropped the
 * sign-in (owner, 1.35.0 beta 6). A button that does go away hands the highlight to the main one first.
 */
@Composable
private fun PlexSteps(vm: AppViewModel, existing: Playlist?, onCancel: (() -> Unit)?) {
    val s = vm.plexSetup
    val c = s.server
    val code = s.code
    val main = remember { FocusRequester() }
    fun toMain() { runCatching { main.requestFocus() } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            code != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label("On your phone or computer, go to", size = 14.sp, color = C.Soft)
                Label("plex.tv/link", size = 22.sp, color = C.Text, weight = FontWeight.Bold)
                Label("sign in to Plex, and enter this code:", size = 14.sp, color = C.Soft)
                Label(code, size = 40.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.testTag("plex-code"))
                Label("This screen goes on by itself once you've entered it.", size = 12.sp, lines = 2)
            }
            c != null -> {
                Label("Libraries on ${c.name}", size = 15.sp, color = C.Text, weight = FontWeight.SemiBold, modifier = Modifier.testTag("plex-server"))
                Label("Their titles appear in Movies, Series and Search. Turn off any you don't want, below.", size = 12.sp, lines = 2)
            }
            s.servers.size > 1 -> Label("Choose a server below", size = 15.sp, color = C.Text, weight = FontWeight.SemiBold)
            !s.signedIn -> Label("Watch the movies and shows on your own Plex server here. You sign in on your phone or computer with a short code, so no password is typed on the TV. " +
                "Your server is then added to your playlists. The sign-in is stored encrypted on this TV only.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
        }
        s.message?.let { Label(it, size = 13.sp, color = C.Accent, lines = Int.MAX_VALUE, modifier = Modifier.testTag("plex-message")) }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val (tag, text) = when {
                code != null -> "plex-cancel" to "Cancel"
                c != null -> "plex-save" to if (existing == null) "Add to my playlists" else "Save"
                !s.signedIn -> "plex-sign-in" to if (s.busy) "Getting a code…" else "Sign in with Plex"
                else -> "plex-look" to if (s.busy) "Looking for your server…" else "Look again"
            }
            TvButton(text, primary = code == null, busy = s.busy && code == null, modifier = Modifier.focusRequester(main).testTag(tag)) {
                when {
                    s.code != null -> s.cancel()
                    s.busy -> Unit
                    s.server != null -> vm.savePlex(existing?.id)
                    !s.signedIn -> s.signIn()
                    else -> s.look()
                }
            }
            if (code == null && c != null && s.servers.size > 1) TvButton("Other server") { toMain(); s.otherServer() }
            if (code == null && onCancel != null) TvButton("Cancel") { onCancel() }
        }
        if (code == null && c != null) for (l in s.libraries) key(l.key) {
            Box(Modifier.testTag("plex-lib-" + l.key)) {
                SettingSwitch(l.title, if (l.show) "TV shows" else "Movies", l.key in s.chosen, compact = true) { s.toggle(l.key) }
            }
        }
        if (code == null && c == null && s.servers.size > 1) for (x in s.servers) key(x.id) {
            TvButton(x.name + if (x.owned) "" else " (shared with you)", busy = s.busy, modifier = Modifier.testTag("plex-server-" + x.id)) { if (!s.busy) { toMain(); s.choose(x) } }
        }
        if (code == null && s.signedIn) TvButton("Sign in again", modifier = Modifier.testTag("plex-again")) { toMain(); s.signIn() }
        Label("Watching away from home needs a paid Plex plan. Works with Plex. Plex is a trademark of Plex and used under a license. Privacy: avidviewer.app/privacy", size = 11.sp, lines = Int.MAX_VALUE)
    }
}

/** The switches and details of a Plex playlist, in the middle column of Settings › Playlists. */
internal fun LazyListScope.plexSwitches(vm: AppViewModel, p: Playlist) {
    val src = p.plex ?: return
    val people = vm.profiles.list
    if (people.size > 1) {
        item { Label("Who sees it", size = 12.sp) }
        items(people, key = { "see-" + it.id }) { who ->
            val on = p.visibleTo(who)
            androidx.compose.foundation.layout.Box(Modifier.testTag("plex-see-" + who.id)) {
                SettingSwitch(who.name, if (on && who.kids) "Also allow its categories in this Kids profile" else "", on, compact = true) { vm.setPlexProfile(p.id, who, !on) }
            }
        }
    }
    item {
        val who = people.firstOrNull { src.sharesWith(it) }
        // One step per press: nobody, then each profile that sees the playlist.
        androidx.compose.foundation.layout.Box(Modifier.testTag("plex-watch")) { OptionRow("Shares progress: " + (who?.name ?: "Off")) { vm.nextPlexWatcher(p.id) } }
    }
    item { Label("Places and watched marks are shared with Plex for this one profile, because a Plex account keeps a single record. Other profiles keep theirs in Avid Viewer.", size = 11.sp, lines = Int.MAX_VALUE) }
}
