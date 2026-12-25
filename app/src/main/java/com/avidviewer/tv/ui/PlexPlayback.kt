package com.avidviewer.tv.ui

import androidx.media3.common.C as M3
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.avidviewer.tv.data.Plex
import com.avidviewer.tv.data.PlexFile
import com.avidviewer.tv.data.PlexHub
import com.avidviewer.tv.data.PlexPlace
import com.avidviewer.tv.data.PlexProblem
import com.avidviewer.tv.data.VodItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Plays a Plex title (1.35.0): the original file first; when this TV can't play its sound or picture, the same title
 * converted by the server, from the same moment. While it plays, the server hears where playback is, when the profile
 * shares its progress. The app's own player and its recovery from dropped connections are used as for any movie.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlexPlayback(
    private val scope: CoroutineScope,
    private val hub: () -> PlexHub?,
    private val player: () -> Player,
    /** What the app is playing now. */
    private val current: () -> VodItem?,
    /** Puts the item on the player from a position. */
    private val open: (MediaItem, Long) -> Unit,
    /** Hears what Plex has for the title; answers where to start. */
    private val place: (PlexPlace) -> Unit,
    private val failed: (String) -> Unit,
    private val notice: (String) -> Unit,
    private val log: (String) -> Unit,
    private val reportMs: Long = 10_000L,
) {
    private enum class Stage { ORIGINAL, SOUND, ALL }
    private class Now(val item: VodItem, val pid: String, val file: PlexFile, val share: Boolean) {
        var session = UUID.randomUUID().toString()
        var stage = Stage.ORIGINAL
        var converted = false
    }
    private var now: Now? = null
    private var job: Job? = null
    private var reports: Job? = null

    /** Whether [i] is from a Plex server. */
    fun has(i: VodItem?) = i != null && Plex.isRef(i.url)

    fun start(item: VodItem, share: Boolean, from: () -> Long) {
        job?.cancel()
        val pid = item.playlistId
        val id = Plex.ratingKey(item.url)
        val h = hub()
        if (id == null || h == null) { failed(PlexProblem.Kind.GONE.text); return }
        job = scope.launch {
            val f = try { withContext(Dispatchers.IO) { h.file(pid, id) } } catch (e: PlexProblem) {
                if (current() === item) { failed(e.kind.text); log("couldn't open a title: ${e.kind.name.lowercase()}") }
                return@launch
            } catch (e: java.io.IOException) { if (current() === item) failed(PlexProblem.Kind.SERVER_OFF.text); return@launch }
            if (current() !== item) return@launch
            if (share) f.place?.let(place)
            val n = Now(item, pid, f, share)
            now = n
            log("playing ${if (item.kind == "episode") "an episode" else "a movie"}: ${f.format}, ${h.how(pid) ?: "connected"}")
            val at = from()
            if (f.parts > 1) convert(n, Stage.SOUND, at) // a title in several files: only the server can join them
            else open(original(n), at)
            report(n)
        }
    }

    private fun original(n: Now) = MediaItem.Builder().setMediaId(n.item.key).setUri(Plex.ref(n.pid, n.file.part)).setSubtitleConfigurations(subtitles(n)).build()

    private fun subtitles(n: Now) = n.file.subtitles.mapNotNull { s ->
        val mime = when (s.codec) { "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP; "ass", "ssa" -> MimeTypes.TEXT_SSA; "vtt", "webvtt" -> MimeTypes.TEXT_VTT; "ttml" -> MimeTypes.APPLICATION_TTML; else -> return@mapNotNull null }
        MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(Plex.ref(n.pid, s.path))).setMimeType(mime).setLanguage(s.lang).setLabel(s.label).build()
    }

    /** The player read what's in the file: sound or picture this TV can't play is left out without an error. */
    fun tracks(t: Tracks) {
        val n = now?.takeIf { it.item === current() } ?: return
        if (t.groups.isEmpty() || n.stage != Stage.ORIGINAL) return
        fun none(type: Int) = t.containsType(type) && !t.isTypeSupported(type)
        if (none(M3.TRACK_TYPE_VIDEO)) next(n, Stage.ALL, "its picture format") else if (none(M3.TRACK_TYPE_AUDIO)) next(n, Stage.SOUND, "its sound format")
    }

    /** The player stopped with [error]: true when this took care of it. */
    fun handled(error: PlaybackException, badFile: Boolean): Boolean {
        val n = now?.takeIf { it.item === current() } ?: return false
        val chain = generateSequence<Throwable>(error) { it.cause }.toList()
        chain.firstNotNullOfOrNull { it as? PlexProblem }?.let { say(it.kind); return true }
        val code = chain.firstNotNullOfOrNull { it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }?.responseCode
        if (badFile && n.stage != Stage.ALL) return next(n, Stage.ALL, error.errorCodeName)
        if (code != null) {
            // A conversion that isn't there any more (the server restarted, or a long pause) is started again.
            if (n.converted && code == 404 && !restarted) { restarted = true; convert(n, n.stage, player().currentPosition); return true }
            say(hub()?.refusal(n.pid, code) ?: PlexProblem.Kind.SERVER_OFF)
            return true
        }
        // A dropped connection: the app tries again, and the server's address is looked up afresh for it.
        hub()?.forget(n.pid)
        return false
    }
    private var restarted = false

    /** The words for an error nothing else could get over; null when it isn't a Plex title. */
    fun words(error: PlaybackException, badFile: Boolean): String? = if (!has(current())) null
        else if (badFile) PlexProblem.Kind.CONVERT.text
        else if (error.errorCode in 2000..2999) PlexProblem.Kind.SERVER_OFF.text
        else "Can't play this title (${error.errorCodeName}). Try again."

    private fun say(k: PlexProblem.Kind) { log("stopped: ${k.name.lowercase()}"); failed(k.text) }

    private fun next(n: Now, stage: Stage, why: String): Boolean {
        if (stage.ordinal <= n.stage.ordinal) return false
        log("this TV can't play $why: asking the server to convert ${if (stage == Stage.SOUND) "the sound" else "it"}")
        convert(n, stage, player().currentPosition)
        return true
    }

    private fun convert(n: Now, stage: Stage, at: Long) {
        val h = hub() ?: return
        n.stage = stage
        val old = n.session.takeIf { n.converted }
        n.session = UUID.randomUUID().toString(); n.converted = true
        notice("Your Plex server is converting this title for this TV. It may take a moment to start.")
        job?.cancel()
        job = scope.launch {
            // Not while the player is still telling its listeners about the tracks.
            player().stop()
            try {
                val url = withContext(Dispatchers.IO) {
                    old?.let { runCatching { h.ask(n.pid) { c -> h.api.stopConversion(c, it) } } }
                    h.convert(n.pid, n.file, n.session, stage == Stage.SOUND, at)
                }
                if (current() !== n.item) { end(n); return@launch }
                open(MediaItem.Builder().setMediaId(n.item.key).setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).setSubtitleConfigurations(subtitles(n)).build(), at)
            } catch (e: PlexProblem) { if (current() === n.item) say(e.kind) } catch (e: java.io.IOException) { if (current() === n.item) say(PlexProblem.Kind.SERVER_OFF) }
        }
        if (reports?.isActive != true && now === n) report(n)
    }

    /** Follows this title until something else plays, whichever way it was left, and tells the server where it is. */
    private fun report(n: Now) {
        reports?.cancel()
        restarted = false
        reports = scope.launch {
            var pos = 0L; var dur = n.file.durationMs; var said = ""; var last = 0L; var started = false
            while (current() === n.item) {
                val p = player()
                if (p.currentMediaItem?.mediaId == n.item.key) {
                    val state = when (p.playbackState) { Player.STATE_READY -> if (p.playWhenReady) "playing" else "paused"; Player.STATE_BUFFERING -> "buffering"; Player.STATE_ENDED -> "stopped"; else -> "" }
                    if (p.playbackState == Player.STATE_READY) started = true
                    if (started && state.isNotEmpty()) {
                        if (p.duration > 0) dur = p.duration
                        pos = if (state == "stopped") dur else p.currentPosition
                        val t = android.os.SystemClock.elapsedRealtime()
                        // Said when it changes, and every 10 s (as Plex asks); a pause is only said again now and then.
                        if (state != said || t - last >= (if (state == "paused") reportMs * 6 else reportMs)) { said = state; last = t; tell(n, state, pos, dur) }
                    }
                }
                delay(500)
            }
            if (started && said != "stopped") tell(n, "stopped", pos, dur)
            end(n)
            if (now === n) now = null
        }
    }

    private fun tell(n: Now, state: String, pos: Long, dur: Long) {
        if (!n.share) return
        val h = hub() ?: return
        // One at a time, in order; a report the server missed is made up for by the next one.
        scope.launch(line) { runCatching { h.ask(n.pid) { c -> h.api.timeline(c, n.session, n.file.ratingKey, state, pos, dur) } } }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val line = Dispatchers.IO.limitedParallelism(1)

    private fun end(n: Now) {
        val h = hub()?.takeIf { n.converted } ?: return
        val s = n.session
        scope.launch(line) { runCatching { h.ask(n.pid) { c -> h.api.stopConversion(c, s) } } }
    }
}
