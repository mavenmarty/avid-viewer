package com.avidviewer.tv.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.compose.ui.focus.focusRequester
import com.avidviewer.tv.data.Crypto
import com.avidviewer.tv.data.DrivePlace
import com.avidviewer.tv.data.DriveTest
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.LiveCopy
import com.avidviewer.tv.data.PickedPlace
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.Smb
import com.avidviewer.tv.data.SmbPlace
import com.avidviewer.tv.data.SmbShares
import com.avidviewer.tv.data.UsbDrives
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pause, rewind and Go live for a live channel (Dec 24, 2026, owner: the main feature of 1.35.0; the remote's own
 * play/pause, rewind and fast-forward buttons). The copy itself is [LiveCopy]; this decides what the player shows.
 * Off until it's switched on in Settings › Playback (in every build since Dec 25, 2026; a test in beta builds before).
 */
class LiveRewind(
    private val context: Context, private val scope: CoroutineScope,
    private val player: () -> Player, private val log: () -> PlaybackLog, private val say: (String) -> Unit,
    private val onScreen: () -> Boolean,
) {
    private val saved = context.getSharedPreferences("live-rewind", Context.MODE_PRIVATE)
    var on by mutableStateOf(saved.getBoolean("on", false)); private set
    /** For tests: where to save, instead of a USB drive. */
    internal var placeForTests: DrivePlace? = null
    private val active get() = on
    private var copy: LiveCopy? = null

    // ---- where to save ----
    /** On a network share rather than a USB drive. */
    var onShare by mutableStateOf(saved.getString("where", "usb") == "share"); private set
    val shareAddress: String get() = saved.getString("share", "").orEmpty()
    val shareUser: String get() = saved.getString("share-user", "").orEmpty()
    val shareHasPassword: Boolean get() = !saved.getString("share-pass", "").isNullOrEmpty()
    var shareStatus by mutableStateOf<String?>(null); private set
    var shareBusy by mutableStateOf(false); private set
    var shareReady by mutableStateOf(shareAddress.isNotEmpty()); private set

    fun saveTo(share: Boolean) { onShare = share; saved.edit().putString("where", if (share) "share" else "usb").apply(); note("saving to " + if (share) "the network share" else "the USB drive") }

    /** Saves the share's address and login on this TV, and tries it. [password] null: the one there is. */
    fun saveShare(address: String, user: String, password: String?) {
        if (shareBusy) return
        val e = saved.edit().putString("share", address.trim()).putString("share-user", user.trim())
        if (password != null || address.trim().isEmpty()) e.putString("share-pass", Crypto.encrypt(password.orEmpty()))
        e.commit()
        shareReady = address.isNotBlank()
        if (!shareReady) { shareStatus = "Network share removed."; return }
        scope.launch { tryShare() }
    }

    /** Tries the share there is. Returns the free bytes, or why it can't be used. */
    private suspend fun tryShare(): Result<Long> {
        shareBusy = true; shareStatus = "Connecting…"
        var leftOut: String? = null
        val r = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { val p = sharePlace(LiveCopy.FOLDER); try { p.tryOut().also { leftOut = p.leftOut } } finally { p.release() } }
            }
        } finally { shareBusy = false }
        shareStatus = r.fold({ "Connected, and the app can save there (${it shr 30} GB free)." + (leftOut?.let { v -> " \"$v\" isn't part of the share's address, so it's left out." } ?: "") }, { "Not connected: ${DriveTest.why(it)}." })
        note("network share " + r.fold({ "works, ${it shr 30} GB free" }, { "doesn't work: ${DriveTest.why(it)}" }))
        return r
    }

    /** Looking around the server: [path] is the share and the folders opened in it (empty: its shares), [names] what's there. */
    data class Browse(val server: String, val path: List<String>, val names: List<String>) { val address: String get() = Smb.addressOf(server, path) }
    var browse by mutableStateOf<Browse?>(null); private set

    /** Shows what's in [path] on the server of [address]: its shares, or a folder's folders. [password] null: the saved one. */
    fun look(address: String, user: String, password: String?, path: List<String> = emptyList()) {
        if (shareBusy) return
        shareBusy = true; shareStatus = "Looking…"
        scope.launch {
            val r = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val login = password ?: Crypto.decrypt(saved.getString("share-pass", "").orEmpty())
                        val server = Smb.server(address, user, login)
                        if (path.isEmpty()) SmbShares.list(server) else SmbShares.folders(Smb.target(Smb.addressOf(address, path), user, login))
                    }
                }
            } finally { shareBusy = false }
            r.onSuccess { browse = if (path.isEmpty() && it.isEmpty()) null else Browse(address, path, it) }
            shareStatus = r.fold({
                if (path.isNotEmpty()) (if (it.isEmpty()) "No folders in here. Choose Use this folder to keep the copy here." else "Open a folder, or choose Use this folder.")
                else if (it.isEmpty()) "No shares found for this user. Check the user name, or type the share's name." else "Pick a share:"
            }, { "Couldn't look there: ${DriveTest.why(it)}." })
            if (path.isEmpty()) note("looked for shares: " + r.fold({ "${it.size} found" }, { DriveTest.why(it) }))
        }
    }
    fun doneLooking() { browse = null }

    // ---- the share from avidviewer.app ----
    // Entered once on the website's Devices page for every TV, and locked for each. It takes the place of one typed here,
    // which stays until then. Changed on the website only, so all TVs keep the same one.
    /** The version of the account's share this TV has, 0 when its share (if any) was typed here. */
    var shareVersion by mutableStateOf(saved.getLong("share-version", 0L)); private set
    val shareFromAccount: Boolean get() = shareVersion != 0L
    /** Tells the account how a test started on this TV went. */
    var onShareTested: ((version: Long, result: Result<Long>) -> Unit)? = null

    /** Takes the account's share and tries it. */
    suspend fun takeAccountShare(version: Long, address: String, user: String, password: String): Result<Long> {
        saved.edit().putString("share", address.trim()).putString("share-user", user.trim()).putString("share-pass", Crypto.encrypt(password))
            .putLong("share-version", version).commit()
        shareVersion = version; shareReady = true
        // Nobody chose a place on this TV yet: the share is the one that's been set up.
        if (!saved.contains("where")) saveTo(share = true)
        return tryShare()
    }

    /** The website asked for another test. */
    suspend fun testAccountShare(version: Long): Result<Long> {
        saved.edit().putLong("share-version", version).commit(); shareVersion = version
        return tryShare()
    }

    /** Settings › Playback › Test the share. */
    fun testShare() {
        if (shareBusy) return
        val v = shareVersion
        scope.launch { val r = tryShare(); if (v != 0L && v == shareVersion) onShareTested?.invoke(v, r) }
    }

    /** Forgets the account's share and its login, and removes this TV's own files there if it can be reached. A typed one stays. */
    suspend fun forgetAccountShare() {
        if (!shareFromAccount) return
        val place = runCatching { sharePlace(LiveCopy.FOLDER) }.getOrNull()
        saved.edit().remove("share").remove("share-user").remove("share-pass").remove("share-version").commit()
        shareVersion = 0L; shareReady = false; shareStatus = null
        note("the account's network share was removed")
        // A copy still being played from there removes its own files when the channel changes.
        if (place != null && copy?.state() == null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { place.sweep() }; place.release() }
    }

    /** This TV's own folder on the share: another TV may use the same share. */
    internal fun sharePlace(folder: String): SmbPlace {
        val id = saved.getString("id", null) ?: java.util.UUID.randomUUID().toString().take(8).also { saved.edit().putString("id", it).commit() }
        return SmbPlace(Smb.target(shareAddress, shareUser, Crypto.decrypt(saved.getString("share-pass", "").orEmpty())), "$folder-$id")
    }

    /**
     * Files left by a run that was cut short are removed when the next channel is kept. This does it for a place that's
     * not in use any more (switched off, or the other place chosen); a while after the app starts, once.
     */
    private fun sweepLeft() = scope.launch {
        delay(90_000)
        val at = saved.getStringSet("left", emptySet()).orEmpty().filter { !active || it != (if (onShare) "share" else "usb") }
        if (at.isEmpty() || copy?.state() != null) return@launch
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            for (w in at) if (runCatching { placeAt(w == "share")?.also { it.sweep(); (it as? SmbPlace)?.release() } }.getOrNull() != null)
                saved.edit().putStringSet("left", saved.getStringSet("left", emptySet()).orEmpty() - w).apply()
        }
    }
    init { if (!saved.getStringSet("left", emptySet()).isNullOrEmpty()) sweepLeft() }

    /** Paused, or playing something that was on earlier. */
    var behind by mutableStateOf(false); private set
    /** How far behind live the picture is, and how far back it can go from live; for the bar. */
    var behindMs by mutableStateOf(0L); private set
    var keptMs by mutableStateOf(0L); private set
    /** This channel can be paused. */
    var ready by mutableStateOf(false); private set

    /** How far the picture is from the newest data while live: the player's own buffer, so it isn't counted as behind. */
    private var liveGapMs = 0L
    /** The same when the channel had just started: Go live returns to it, so each time doesn't end a little further behind. */
    private var firstGapMs = 0L
    /** Where a jump is going, until the picture is there; presses in a row add up. */
    private var goingTo: Long? = null
    private var jump: Job? = null
    private var idleTicks = 0
    private var saidProblem: String? = null
    private var lastEnded = 0L
    private var retriedAt = 0L
    /** Something else is opened: sound given up on at one moment of a channel may play at another. */
    var onFresh: (() -> Unit)? = null

    fun turn(to: Boolean) {
        on = to; saved.edit().putBoolean("on", to).apply()
        note(if (to) "switched on" else "switched off")
        // From the next channel; the one playing isn't disturbed.
    }

    /** Wraps how the player reads the web. */
    fun sources(web: DataSource.Factory): DataSource.Factory {
        // A new player reads through the same copy.
        copy?.let { return it.factory() }
        val c = LiveCopy(web, ::place).also { it.onNote = ::note }
        copy = c
        return c.factory()
    }

    // ---- told by AppViewModel ----
    /** A live channel's address is about to be given to the player (again, when it's the same one). */
    fun starting(url: String) {
        val c = copy ?: return
        reset()
        if (c.address != url) firstGapMs = 0
        if (active && !url.contains(".m3u8", ignoreCase = true)) c.starting(url) else c.stop(url)
    }
    /** The player was given [uri]: anything but the channel being kept ends its copy. */
    fun opening(uri: Uri, hls: Boolean) {
        val c = copy ?: return
        if (uri.scheme != LiveCopy.SCHEME && (hls || uri.toString() != c.wantedAddress)) { reset(); c.stop(uri.toString()) }
    }
    /** Playback stopped. [forGood]: the channel isn't kept on the player to be started again. */
    fun left(forGood: Boolean = true) {
        reset()
        if (forGood) { copy?.stop(); return }
        copy?.end()
        // The app is off screen: its files go first, then the share's connection.
        val p = kept?.second as? SmbPlace ?: return
        kotlin.concurrent.thread(isDaemon = true, name = "smb-release") { Thread.sleep(5_000); if (copy?.state() == null) p.release() }
    }

    /** The stream has to be opened again: at the same moment when paused or behind. False: live, as usual. */
    fun again(): Boolean {
        if (!behind) return false
        return play(position(), keepPaused = true)
    }

    /** The player ran to an end: a break in the connection, or the moment wasn't kept any more. */
    fun ended() {
        val c = copy ?: return
        if (c.address == null || now() - lastEnded < 5_000) return
        lastEnded = now()
        val next = c.afterBreak()
        if (next != null) { open(next.first, next.second, paused = false); note("went on after a break in the channel") }
        else { note("the channel ended: opened again"); liveAgain() }
    }

    /** An error while paused or behind: back to live, saying so. False: not this, handle it as usual. */
    fun failed(): Boolean {
        if (!behind || copy?.address == null) return false
        val why = copy?.state()?.problem
        // The TV's decoder gives up now and then: the same moment once more before going to live.
        if (why == null && (retriedAt == 0L || now() - retriedAt > 60_000)) {
            retriedAt = now()
            if (play(position(), keepPaused = true)) { note("opened the same moment again after an error"); return true }
        }
        note("went back to live after an error" + (why?.let { " ($it)" } ?: ""))
        say(if (why != null) "Back to live: $why." else "Back to live: that part couldn't be played.")
        liveAgain()
        return true
    }

    /** Every second. */
    fun tick() {
        val c = copy ?: return
        val p = player()
        val s = c.state()
        if (s == null) { if (behind || ready) reset(); return }
        // Something stopped the player without saying so: the provider's connection mustn't stay open.
        idleTicks = if (p.mediaItemCount == 0 || p.playbackState == Player.STATE_IDLE) idleTicks + 1 else 0
        if (s.connected && idleTicks >= (if (p.mediaItemCount == 0) 1 else 4)) { left(forGood = p.mediaItemCount == 0); return }
        ready = s.ready
        val at = position()
        c.watching(at)
        val gap = (s.endMs - at).coerceAtLeast(0)
        if (!behind && p.isPlaying) { liveGapMs = gap; if (firstGapMs == 0L && s.ready) firstGapMs = gap }
        keptMs = (s.endMs - s.startMs - liveGapMs).coerceAtLeast(0)
        behindMs = if (behind) (gap - liveGapMs).coerceAtLeast(0) else 0
        if (s.problem != null && s.problem != saidProblem) {
            saidProblem = s.problem
            if (!s.unsupported && onScreen()) say("Pause and rewind stopped: ${s.problem}.")
        }
        // The paused moment is about to be dropped: play on rather than lose it.
        if (behind && !p.playWhenReady && s.ready && s.dropping && at - s.startMs < NEARLY_GONE_MS && s.endMs - s.startMs > 4 * NEARLY_GONE_MS) {
            p.playWhenReady = true
            say("Playing again: this is as long as it can be kept paused.")
            note("a pause filled the space kept and played on")
        }
    }

    // ---- the remote ----
    fun playPause() { if (player().playWhenReady) pause() else resume() }

    fun pause() {
        val p = player()
        if (!p.playWhenReady) return
        if (!can()) return
        behind = true; copy?.behind = true
        p.playWhenReady = false
        note("paused")
    }

    fun resume() {
        val p = player()
        if (p.playWhenReady) return
        p.playWhenReady = true
        note("played on ${mins(behindMs)} behind live")
    }

    /** Back or forward by [ms]; presses close together count as one jump. */
    fun skip(ms: Long) {
        if (!can()) return
        if (!behind && ms > 0) { say("This is live."); return }
        val s = copy?.state() ?: return
        val from = goingTo ?: position()
        val liveAt = s.endMs - liveGapMs
        val to = (from + ms).coerceIn(s.startMs, maxOf(s.startMs, liveAt))
        if (ms < 0 && from - s.startMs < 1_000) { say("That's as far back as it goes."); return }
        if (ms > 0 && to >= liveAt - LIVE_ENOUGH_MS) { goLive(); return }
        behind = true; copy?.behind = true
        goingTo = to
        behindMs = (liveAt - to).coerceAtLeast(0)
        say(timeText(behindMs) + " behind live")
        jump?.cancel()
        jump = scope.launch { delay(PRESSES_MS); if (!play(to, keepPaused = true)) { goingTo = null; say("That moment isn't kept.") } else note("went to ${mins(behindMs)} behind live") }
    }

    fun goLive() {
        val s = copy?.state()
        if (s == null || !behind) return
        jump?.cancel()
        behind = false; behindMs = 0
        // From the copy, so the provider isn't asked for the channel a second time; while disconnected, as usual.
        if (!s.connected || !play(s.endMs - (firstGapMs.takeIf { it > 0 } ?: liveGapMs).coerceIn(MIN_GAP_MS, MAX_GAP_MS), keepPaused = false)) liveAgain()
        copy?.behind = false
        say("Live")
        note("went to live")
    }

    /** Says why when the channel can't be paused. */
    private fun can(): Boolean {
        val s = copy?.state()
        if (s?.ready == true) return true
        say(when {
            !active -> "To pause live TV, switch on Pause and rewind in Settings › Playback."
            s == null -> "This channel can't be paused yet."
            s.problem != null -> "This channel can't be paused: ${s.problem}."
            else -> "Not ready yet: try again in a few seconds."
        })
        return false
    }

    // ---- the player ----
    /** The moment on screen, on the copy's clock. */
    private fun position(): Long = goingTo?.takeIf { player().playbackState != Player.STATE_READY || jump?.isActive == true }
        ?: run { goingTo = null; (copy?.baseMs ?: 0L) + player().currentPosition.coerceAtLeast(0) }

    private fun play(ms: Long, keepPaused: Boolean): Boolean {
        val uri = copy?.placeUri(ms) ?: return false
        open(uri, ms, paused = keepPaused && !player().playWhenReady)
        return true
    }

    private fun open(uri: Uri, ms: Long, paused: Boolean) {
        goingTo = ms
        copy?.watching(ms)
        val p = player()
        onFresh?.invoke()
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
        p.playWhenReady = !paused
    }

    /** The channel's own address again: the provider's stream, at live. */
    private fun liveAgain() {
        val url = copy?.wantedAddress ?: return
        val p = player()
        reset()
        onFresh?.invoke()
        p.setMediaItem(MediaItem.fromUri(url)); p.prepare(); p.playWhenReady = true
    }

    private fun reset() {
        jump?.cancel(); goingTo = null
        copy?.behind = false
        behind = false; behindMs = 0; keptMs = 0; ready = false; idleTicks = 0; saidProblem = null
    }

    // ---- the drive ----
    private var kept: Pair<String, DrivePlace>? = null
    /** The app's own folder on a USB drive, else the folder picked in the drive check. Called off the main thread. */
    private fun place(): DrivePlace? {
        placeForTests?.let { return it }
        val share = onShare
        val p = placeAt(share) ?: throw Smb.Problem(if (share) "no network share is set up in Settings" else "no USB drive the app can save to")
        val w = if (share) "share" else "usb"
        val left = saved.getStringSet("left", emptySet()).orEmpty()
        if (w !in left) saved.edit().putStringSet("left", left + w).commit()
        return p
    }
    private fun placeAt(share: Boolean): DrivePlace? {
        if (share) {
            if (shareAddress.isEmpty()) return null
            val id = "share|$shareAddress|$shareUser|${saved.getString("share-pass", "")}"
            kept?.let { if (it.first == id) return it.second }
            return sharePlace(LiveCopy.FOLDER).also { kept = id to it }
        }
        val own = runCatching { UsbDrives.find(context) }.getOrDefault(emptyList()).firstNotNullOfOrNull { it.folder }
        val tree = if (own == null) runCatching { UsbDrives.picked(context) }.getOrNull() else null
        val id = own?.path ?: tree?.toString() ?: return null
        kept?.let { if (it.first == id) return it.second }
        val p = if (own != null) FolderPlace(own, folder = LiveCopy.FOLDER) else PickedPlace(context, tree!!, LiveCopy.FOLDER)
        kept = id to p
        return p
    }

    private fun note(text: String) { scope.launch { log().add(PlaybackLog.DEVICE, "", "Pause and rewind: $text.") } }
    private fun now() = android.os.SystemClock.elapsedRealtime()

    companion object {
        /** Presses of rewind closer together than this make one jump. */
        private const val PRESSES_MS = 400L
        private const val LIVE_ENOUGH_MS = 5_000L
        private const val NEARLY_GONE_MS = 30_000L
        private const val MIN_GAP_MS = 4_000L
        private const val MAX_GAP_MS = 20_000L
        fun timeText(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
        private fun mins(ms: Long) = if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min"
    }
}

/** Under the info bar's programme line while paused or behind: where this is between the oldest moment kept and live. */
@Composable
internal fun LiveRewindBar(r: LiveRewind, paused: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.testTag("live-rewind-bar"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(if (paused) "Paused" else "Playing", size = 13.sp, color = C.Accent, weight = FontWeight.SemiBold)
            Spacer(Modifier.width(10.dp))
            Label("${LiveRewind.timeText(r.behindMs)} behind live", size = 13.sp, color = C.Text)
            Spacer(Modifier.width(10.dp))
            LinearProgressIndicator(
                progress = { if (r.keptMs > 0) (1f - r.behindMs.toFloat() / r.keptMs).coerceIn(0f, 1f) else 1f },
                modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = C.Accent, trackColor = C.Line, drawStopIndicator = {},
            )
            Spacer(Modifier.width(10.dp))
            Label("Live", size = 12.sp)
        }
        Label("⏪ back 10 s · ⏩ forward 30 s · " + (if (paused) "OK: play" else "OK: go live"), size = 12.sp)
    }
}

/** Settings › Playback. */
@Composable
internal fun LiveRewindBlock(r: LiveRewind) {
    SettingBlock("Pause and rewind live TV", "Keeps up to 2 hours of the channel you're watching on a USB drive or a network share, so you can pause and rewind it with the remote's play/pause, rewind and fast-forward buttons. It starts with the next channel you open, needs at least 1 GB free, and removes its own files when you change channel. For MPEG-TS channels; HLS ones play as usual.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton("On", selected = r.on, modifier = Modifier.testTag("live-rewind-on")) { r.turn(true) }
            TvButton("Off", selected = !r.on, modifier = Modifier.testTag("live-rewind-off")) { r.turn(false) }
        }
        Label("Save to (from the next channel you open):", size = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton("USB drive", selected = !r.onShare, modifier = Modifier.testTag("live-rewind-usb")) { r.saveTo(share = false) }
            TvButton("Network share (SMB)", selected = r.onShare, modifier = Modifier.testTag("live-rewind-share")) { r.saveTo(share = true) }
        }
        if (r.onShare && r.shareFromAccount) {
            Label(r.shareAddress, modifier = Modifier.testTag("share-account"))
            Label("From your avidviewer.app account, for all your TVs. Change it at avidviewer.app/devices.", size = 12.sp, lines = 2)
            TvButton(if (r.shareBusy) "Connecting…" else "Test the share", busy = r.shareBusy, modifier = Modifier.testTag("share-test")) { r.testShare() }
            r.shareStatus?.let { Label(it, size = 12.sp, color = C.Accent, lines = 3, modifier = Modifier.testTag("share-status")) }
        } else if (r.onShare) {
            Label("Entering it once at avidviewer.app/devices sends it to all your TVs.", size = 12.sp)
            var address by remember { mutableStateOf(r.shareAddress) }
            var user by remember { mutableStateOf(r.shareUser) }
            var password by remember { mutableStateOf("") }
            val save = remember { androidx.compose.ui.focus.FocusRequester() }
            TvField("Share, e.g. \\\\192.168.1.20\\Media", address, modifier = Modifier.fillMaxWidth().testTag("share-address")) { address = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvField("User name (empty for a guest share)", user, modifier = Modifier.weight(1f)) { user = it }
                TvField(if (r.shareHasPassword) "Password (leave empty to keep)" else "Password", password, password = true, modifier = Modifier.weight(1f)) { password = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton("Find shares", busy = r.shareBusy, modifier = Modifier.testTag("share-find")) { r.look(address, user, password.ifEmpty { null }) }
                TvButton(if (r.shareBusy) "Connecting…" else "Save and test", busy = r.shareBusy, modifier = Modifier.focusRequester(save).testTag("share-save")) { r.saveShare(address, user, password.ifEmpty { null }); password = "" }
            }
            Label("Find shares needs only the server, e.g. 192.168.1.20, with the user name and password.", size = 11.sp)
            r.shareStatus?.let { Label(it, size = 12.sp, color = C.Accent, lines = 3, modifier = Modifier.testTag("share-status")) }
            r.browse?.let { b ->
                // Opening a folder takes the pressed button away, so the highlight is put where the next press is likely.
                val next = remember { androidx.compose.ui.focus.FocusRequester() }
                androidx.compose.runtime.LaunchedEffect(b) { for (i in 0 until 10) { androidx.compose.runtime.withFrameNanos { }; if (runCatching { next.requestFocus() }.isSuccess) break } }
                fun open(path: List<String>) = r.look(b.server, user, password.ifEmpty { null }, path)
                if (b.path.isNotEmpty()) {
                    Label(b.address, size = 13.sp, color = C.Soft, lines = 2, modifier = Modifier.testTag("share-path"))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvButton("Use this folder", primary = true, modifier = Modifier.focusRequester(next).testTag("share-use")) {
                            if (!r.shareBusy) { address = b.address; save.requestFocus(); r.doneLooking(); r.saveShare(b.address, user, password.ifEmpty { null }); password = "" }
                        }
                        TvButton("↑ Up", modifier = Modifier.testTag("share-up")) { open(b.path.dropLast(1)) }
                    }
                }
                b.names.take(MAX_NAMES).chunked(3).forEachIndexed { y, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { x, name ->
                            TvButton(name, modifier = (if (x + y == 0 && b.path.isEmpty()) Modifier.focusRequester(next) else Modifier).testTag("share-pick-$name")) { open(b.path + name) }
                        }
                    }
                }
                if (b.names.size > MAX_NAMES) Label("The first $MAX_NAMES of ${b.names.size} are shown. Type the address for another one.", size = 11.sp)
            }
        }
    }
}

private const val MAX_NAMES = 60
