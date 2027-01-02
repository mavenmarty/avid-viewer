package com.avidviewer.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.avidviewer.tv.data.PlaybackLog
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** What Stream info shows (Picture & sound panel), refreshed every second while something plays. */
data class StreamStats(
    val video: String = "",
    val streamKbps: Int = 0,
    val downloadKbps: Int = 0,
    val bufferedMs: Long = 0,
    val freezes: Int = 0,
    val longestFreezeS: Int = 0,
    val droppedFrames: Int = 0,
    val lastProblem: String? = null,
)

/**
 * Watches the player and writes the playback log (1.5.0). A freeze is playback waiting for data after it had
 * started ([Player.STATE_BUFFERING] after [Player.STATE_READY]); a picture stop is the picture not changing for
 * 3 seconds while playback (and the sound) goes on. Each one is logged when it ends, with a likely cause from what
 * happened just before: failed downloads (provider answered with an error, or timed out), the buffer running out
 * with a download speed below the stream's bitrate (network or provider too slow), or a stuck picture with
 * frames dropped (the TV's decoder).
 */
@UnstableApi
class PlaybackMonitor(
    /** The player watched (Dec 15, 2026: replaced when the app builds a new one, see AppViewModel.rebuildPlayer). */
    internal var player: ExoPlayer,
    private val meter: DefaultBandwidthMeter,
    private val log: PlaybackLog,
    private val clock: () -> Long = System::currentTimeMillis,
) : AnalyticsListener {
    var stats by mutableStateOf(StreamStats()); private set

    private var name = ""
    private var everReady = false
    private var stallAt = 0L
    private var bufferBefore = 0L
    private var lastBuffered = 0L
    private var picStuckSince = 0L
    /** Dec 17, 2026: "playing" but the position hasn't moved (no sound, picture still): since when, and logged yet. */
    private var clockStuckSince = 0L
    private var clockLogged = false
    /** Called once a stream's clock has been stuck for 4 s (the app then plays it without its sound). */
    var onClockStuck: (() -> Unit)? = null
    /** Jan 2, 2027 (#88, #90): this sound held playback up; true when it's played in stereo from the next start. */
    var onTryStereo: ((Format?) -> Boolean)? = null
    /** When playback last stopped for [SURROUND_STOP_MS] with plenty loaded, and the stop counted last. */
    private val fullStops = ArrayDeque<Long>()
    private var fullStopSeen = 0L
    /** Dec 17, 2026: a picture is showing but the stream never started playing; logged once per stream. */
    private var neverStartedLogged = false
    /** From when "not playing yet" is counted: the stream's start, or the last thing tried. */
    private var startCheckFrom = 0L
    /** Called when the stream shows a picture but hasn't started playing 8 s after it began. */
    var onNeverStarted: (() -> Unit)? = null
    /**
     * Dec 23, 2026 (#82): the player's own thread hasn't answered for [STUCK_S] seconds, or a new player has data but no
     * video decoder has started. The TV's decoder is hung, and nothing else in here can tell: no state changes and
     * no error comes until the player is told to let go of its window, minutes later. ([started]: whether a video
     * decoder has started, on this player and stream.)
     */
    var onPlayerStuck: ((why: String, started: Boolean) -> Unit)? = null
    /** A message sent to the player's thread, and how many seconds it has gone unanswered. */
    private class Ping { @Volatile var answered = false }
    private var ping: Ping? = null
    private var unanswered = 0
    private var noDecoderFor = 0
    /** Whether a video decoder has started on the player watched now. */
    private var decoderOnPlayer = false
    /** For tests: whether the player's thread answers (null: ask it). */
    internal var threadAnswersForTests: Boolean? = null
    /** Whether the software decoder may take a picture this size over (Dec 23, 2026: it couldn't keep up on this TV). */
    var softwareTooSlow: ((width: Int, height: Int) -> Boolean)? = null
    /** The software decoder dropped most frames of a picture this size. */
    var onSoftwareBehind: ((width: Int, height: Int) -> Unit)? = null
    /** Everything plays on the software decoder (the TV's own doesn't answer): there's no other one to go back to. */
    var softwareOnly: (() -> Boolean)? = null
    /** Called when the stream's sound was lined up with its picture (Dec 17, 2026). */
    var onRetimed: (() -> Unit)? = null
    private var picturesAt = 0L
    private var audioDecoder = ""
    private var picLogged = false
    private var lastRendered = -1
    private var lastPosition = 0L
    private var dropped = 0
    private var droppedWindow = 0
    private var droppedWindowAt = 0L
    private val recentLoadErrors = ArrayDeque<Pair<Long, String>>()
    private var live = false
    private var startedAt = 0L

    // ---- Reconnecting (Nov 15) ----
    /** Reconnects the stream ([live]: at the live point; else where it was). Set by AppViewModel. */
    var onReconnect: ((live: Boolean, full: Boolean, otherDecoder: Boolean) -> Unit)? = null
    /** Dec 24, 2026: a live channel is paused or playing behind live. */
    var behindLive: (() -> Boolean)? = null
    /** Dec 19, 2026: reconnects got no data three times running; returns true when a new player was made. */
    var onStuckAfterReconnect: ((why: String) -> Boolean)? = null
    /** How many reconnects in a row ended with the buffer still not growing (reset when it plays again). */
    private var dryReconnects = 0
    private val reconnects = ArrayDeque<Long>()
    private var reconnectAt = 0L
    private var reconnectWhy = ""
    private var lastBufferEnd = 0L
    private var bufferGrewAt = 0L
    /** 3 reconnects in 3 minutes: from then on at most one every [SLOW_RECONNECT_MS]. */
    private var slowReconnect = false
    /** #30: reconnects for a still picture on this channel, and whether it was switched to the other decoder. */
    private var pictureReconnects = 0
    private var decoderSwitched = false
    /** The video decoder in use ("" until one starts), e.g. "OMX.MTK.VIDEO.DECODER.AVC" or "c2.android.avc.decoder". */
    var decoderName = ""; private set
    /** The picture of the stream playing, also after an error (the player forgets it then); null until it's known. */
    var pictureSeen: Format? = null; private set

    // ---- Device load (Nov 21, 2026) ----
    /** The TV's memory and the app's processor use, e.g. "Memory 410 MB free of 1.9 GB · app 74% of a core". Set by AppViewModel. */
    var deviceLoad: (() -> String)? = null
    /** Which screen is open ("Settings"), never what's on it. Set by AppViewModel. */
    var screenName: (() -> String)? = null
    /** Whether the Picture & sound panel is over the picture. Set by AppViewModel. */
    var panelOpen: (() -> Boolean)? = null
    private val trail = DecoderTrail()
    private var placeSeen = ""
    private var droppedLoggedAt = 0L
    private var decoderStarts = 0
    /** Whether a video decoder has started on this stream (Dec 15, 2026: none did, on a TV whose decoder was stuck). */
    val decoderStarted get() = decoderStarts > 0
    /** Nov 22, 2026: the buffer when data last arrived, to tell a stream that ran dry from one that just isn't being played. */
    private var bytesSeenAt = 0L
    private var bufferAtBytes = 0L
    /** Software decoding windows in a row where most frames were dropped. */
    private var softwareBehind = 0
    private var deviceLoggedAt = 0L

    /** A channel or title is starting ([key]: its key, never shown; the log gets a code instead of the name). */
    fun started(key: String, live: Boolean) {
        logSkips(); slowTitleOver(); titleFreezes.clear(); lastState = Player.STATE_IDLE
        endStall(left = true)
        endPicture()
        this.live = live
        startedAt = clock(); reconnects.clear(); reconnectAt = 0; slowReconnect = false; pictureReconnects = 0; decoderSwitched = false; dryReconnects = 0
        seekAt = 0; stallAt = 0; resumedAt = 0; stallStarts.clear(); lastStallEnd = 0; stutterCount = 0; stutterSince = 0; lastBufferEnd = 0; bufferGrewAt = startedAt; minuteAt = 0
        DataFlow.lastBytesAt = startedAt
        name = log.label(key, live)
        everReady = false; lastRendered = -1; dropped = 0; droppedWindow = 0; recentLoadErrors.clear()
        fullStops.clear(); fullStopSeen = 0L
        decoderStarts = 0; deviceLoggedAt = startedAt; bytesSeenAt = 0L; bufferAtBytes = 0L
        stats = StreamStats()
        clockStuckSince = 0L; clockLogged = false; audioDecoder = ""; neverStartedLogged = false; startCheckFrom = startedAt; soundTracksLogged = ""
        trail.clear(); placeSeen = ""; droppedLoggedAt = 0L; pictureSeen = null
        log.add(PlaybackLog.START, name, if (live) "live channel" else "movie or episode")
    }

    private var steadySeen = com.avidviewer.tv.data.SteadyStamps.times.get()
    private var steadyLoggedAt = 0L
    private var alignedSeen = com.avidviewer.tv.data.SoundAlign.applied

    /** The app built a new player ([PlaybackMonitor.player] was replaced): no decoder has started on it yet. */
    fun newPlayer() { ping = null; unanswered = 0; noDecoderFor = 0; decoderOnPlayer = false; decoderStarts = 0 }

    /** Every second: whether the player's thread still answers, and a new player got a video decoder (#82). */
    private fun checkStuck(): Boolean {
        if (name.isEmpty() || !player.playWhenReady || player.mediaItemCount == 0) { ping = null; unanswered = 0; noDecoderFor = 0; return false }
        // Counted in checks, not by the clock: a TV that slept in between didn't have a stuck player.
        val sent = ping
        // (Tests check many times within a millisecond, so there it only counts when they say so.)
        val inTest = android.os.Build.FINGERPRINT == "robolectric"
        val answered = threadAnswersForTests ?: (inTest || sent == null || sent.answered)
        if (answered) {
            unanswered = 0
            val p = Ping()
            ping = if (runCatching { android.os.Handler(player.playbackLooper).post { p.answered = true } }.getOrDefault(false)) p else null
        } else if (++unanswered == STUCK_S) {
            onPlayerStuck?.invoke("the player didn't answer for $STUCK_S s", decoderOnPlayer && decoderStarted)
            return true
        }
        val waiting = !decoderOnPlayer && player.totalBufferedDuration >= 1_000 && player.surfaceSize.width > 0 &&
            !com.avidviewer.tv.data.SoundAlign.waitingForPicture &&
            player.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected }
        noDecoderFor = if (waiting) noDecoderFor + 1 else 0
        if (noDecoderFor == STUCK_S) { onPlayerStuck?.invoke("no video decoder started in $STUCK_S s, with data arriving", false); return true }
        return false
    }

    /** Every second: buffer, speed, frames; spots a picture that stopped while playback goes on. */
    fun sample() {
        val now = clock()
        skips?.let { if (now - it.at >= 2_000) logSkips() }
        if (checkStuck()) return
        // Dec 17, 2026: the stream's sound was stamped far from its picture and was lined up with it.
        com.avidviewer.tv.data.SoundAlign.applied.let { n ->
            if (n != alignedSeen) {
                alignedSeen = n
                val g = com.avidviewer.tv.data.SoundAlign.lastGapUs
                val extra = com.avidviewer.tv.data.SoundAlign.extraUs
                put(PlaybackLog.RECOVER, "The stream's sound was stamped ${"%.1f".format(kotlin.math.abs(g) / 1e6)} s ${if (g > 0) "before" else "after"} its picture: lined it up with the picture" +
                    (if (extra != 0L) ", then ${"%.1f".format(kotlin.math.abs(extra) / 1e6)} s ${if (extra > 0) "later" else "earlier"} (Sound timing)" else "") +
                    (if (extra > 0) "; waiting for the picture that goes with it" else "") + ".")
                onRetimed?.invoke()
            }
        }
        // Dec 24, 2026: the stream's stamps stood still and were filled in; at most a line a minute.
        com.avidviewer.tv.data.SteadyStamps.times.get().let { n ->
            if (n != steadySeen && (steadyLoggedAt == 0L || now - steadyLoggedAt > 60_000)) {
                put(PlaybackLog.RECOVER, "The stream's time stamps stood still (${n - steadySeen} times, sound and picture counted apart): kept time by counting its frames.")
                steadySeen = n; steadyLoggedAt = now
            }
        }
        val buffered = player.totalBufferedDuration
        lastBuffered = buffered
        seePlace()
        val counters = player.videoDecoderCounters
        counters?.ensureUpdated()
        val rendered = counters?.renderedOutputBufferCount ?: -1
        val pos = player.currentPosition
        if (player.isPlaying && player.videoFormat != null && rendered >= 0) {
            val moved = pos - lastPosition
            if (rendered == lastRendered && lastRendered >= 0 && moved > 500) {
                if (picStuckSince == 0L) picStuckSince = now
                if (!picLogged && now - picStuckSince >= 3_000) picLogged = true
            } else endPicture()
        } else if (!player.isPlaying) endPicture()
        // Dec 17, 2026 (owner, some channels of one playlist on a Fire TV): ready and "playing", but the position doesn't
        // move: the picture sits on its first frame and there's no sound. The clock follows the sound, and the TV's
        // sound output takes none. Nothing else was logged, the player believing it was playing.
        if (player.isPlaying && player.playbackState == Player.STATE_READY && stallAt == 0L && kotlin.math.abs(pos - lastPosition) < 100) {
            if (clockStuckSince == 0L) clockStuckSince = now
            if (!clockLogged && now - clockStuckSince >= 4_000) {
                clockLogged = true
                val a = player.audioFormat
                if (!stereoInstead(now, a, "the TV's sound output stopped taking this stream's sound")) { put(PlaybackLog.PICTURE, "Playing, but the stream hasn't moved for 4 s (no sound, picture still): the TV's sound output isn't taking " +
                    "this stream's sound (${a?.let { audioText(it) } ?: "no sound format"}${if (audioDecoder.isNotEmpty()) ", $audioDecoder" else ""}). Playing it without sound.")
                onClockStuck?.invoke() }
            }
        } else clockStuckSince = 0L
        // Dec 17, 2026 (owner, Marcos channels on the bedroom Fire TV): the first picture shows, then the player waits
        // for ever with data arriving, and nothing was logged. Said with what the player knows, once per stream.
        // Dec 17, 2026: while waiting for the picture that goes with sound played later (Sound timing), not stuck.
        if (com.avidviewer.tv.data.SoundAlign.waitingForPicture) { startCheckFrom = now; bufferGrewAt = now }
        if (!everReady && !neverStartedLogged && rendered > 0 && player.playbackState == Player.STATE_BUFFERING && now - startCheckFrom >= 8_000) {
            neverStartedLogged = true
            val ahead = (player.bufferedPosition - pos).coerceAtLeast(0)
            val flowing = DataFlow.lastBytesAt > 0 && now - DataFlow.lastBytesAt < 2_000
            put(PlaybackLog.STALL, "Showing a picture but not playing ${(now - startedAt) / 1000} s after it started: buffer ${buffered / 1000.0} s " +
                "(${ahead / 1000.0} s ahead), ${if (flowing) "data arriving" else "no data arriving"}, ${if (player.isLoading) "loading" else "not loading"}, " +
                "$rendered frames shown, sound ${player.audioFormat?.let { audioText(it) } ?: "none yet"}${videoText().let { if (it.isBlank()) "" else ", $it" }}.")
            onNeverStarted?.invoke()
        }
        lastRendered = rendered; lastPosition = pos
        // Dec 8, 2026: a freeze whose "ready again" never came was closed only when the channel was left (one log had
        // "Waited 3687 s for data" over an hour that played normally). Playing steadily for 2 s ends it, at the moment
        // playback came back.
        if (stallAt != 0L && player.isPlaying && player.playbackState == Player.STATE_READY) {
            if (resumedAt == 0L) resumedAt = now else if (now - resumedAt >= 2_000) endStall(left = false, endAt = resumedAt)
        } else resumedAt = 0L
        if (stutterCount > 0 && stallAt == 0L && now - lastStallEnd >= 3_000) endStutter()
        // #23: the buffer's end, to tell a stream that trickles a few bytes (so "no data" never fires) from one that flows.
        val bufEnd = player.bufferedPosition
        if (bufEnd > lastBufferEnd) { lastBufferEnd = bufEnd; bufferGrewAt = now }
        if (DataFlow.lastBytesAt != bytesSeenAt) { bytesSeenAt = DataFlow.lastBytesAt; bufferAtBytes = buffered }
        if (seekAt > 0L) {
            // Played on without a wait (the place was in the buffer), or still waiting after a while: a freeze from here.
            if (player.playbackState == Player.STATE_READY) seekAt = 0L
            else if (player.playbackState == Player.STATE_BUFFERING && now - seekAt >= SEEK_WAIT_MS) { stallAt = seekAt; bufferBefore = 0L; seekAt = 0L }
        }
        if (seekAt == 0L) checkFullStops(now, buffered)
        if (seekAt == 0L) checkReconnect(now, buffered)
        // Every 2 minutes while something plays: how busy the TV is.
        if (player.playWhenReady && name.isNotEmpty() && now - deviceLoggedAt >= DEVICE_EVERY_MS) { deviceLoggedAt = now; logDevice("") }
        if (droppedWindowAt > 0 && now - droppedWindowAt > 10_000) {
            // Dec 18, 2026: with how many pictures the stream sent in that time (more than its frame rate: split oddly).
            val sent = com.avidviewer.tv.data.SoundAlign.picturesIn.get().let { val d = it - picturesAt; picturesAt = it; d }
            if (droppedWindow >= 30) put(PlaybackLog.DROPPED, "$droppedWindow frames dropped in 10 s (the TV struggled to decode${videoText().let { if (it.isBlank()) "" else ": $it" }}; the stream sent $sent pictures" +
                "${player.videoFormat?.frameRate?.takeIf { it > 0 }?.let { ", ${"%.0f".format(it)} a second" } ?: ""})")
            // Dec 25, 2026: with what came before it, for the first of a run.
            if (droppedWindow >= 30) { if (droppedLoggedAt == 0L || now - droppedLoggedAt > 60_000) decoderDetail("frames dropped"); droppedLoggedAt = now }
            // Nov 22, 2026: the software decoder dropping most frames can't keep up: back to the TV's own (once a stream).
            val fps = player.videoFormat?.frameRate?.takeIf { it > 0 } ?: 30f
            // Dec 23, 2026 (#49): counted over channel starts too (a viewer choosing the channel again started the count over,
            // and it stayed on the software decoder for 2 minutes), and remembered for this TV.
            softwareBehind = if (com.avidviewer.tv.data.Decoders.isSoftware(decoderName) && droppedWindow >= fps * 10 / 2) softwareBehind + 1 else 0
            if (softwareBehind == 2) player.videoFormat?.let { onSoftwareBehind?.invoke(it.width, it.height) }
            if (softwareBehind >= 2 && softwareOnly?.invoke() != true && !decoderSwitched && onReconnect != null && name.isNotEmpty()) {
                softwareBehind = 0; decoderSwitched = true; reconnectAt = now; reconnectWhy = "the software video decoder couldn't keep up"
                put(PlaybackLog.RECOVER, "Back to the TV's own video decoder: the software one dropped most frames.")
                onReconnect?.invoke(live, true, true)
            }
            droppedWindow = 0; droppedWindowAt = 0
        }
        stats = stats.copy(
            video = videoText(),
            streamKbps = streamKbps(),
            downloadKbps = (meter.bitrateEstimate / 1000).toInt(),
            bufferedMs = buffered,
            droppedFrames = dropped,
        )
    }

    /** The second stop in 3 minutes of a stream with 5.1 sound, though plenty is loaded: its sound in stereo. */
    private fun checkFullStops(now: Long, buffered: Long) {
        if (stallAt == 0L || stallAt == fullStopSeen || now - stallAt < SURROUND_STOP_MS || buffered < STUCK_BUFFER_TITLE_MS || !player.playWhenReady || com.avidviewer.tv.data.SoundAlign.waitingForPicture) return
        fullStopSeen = stallAt
        fullStops.addLast(now); while (now - fullStops.first() > 180_000) fullStops.removeFirst()
        if (fullStops.size >= 2) stereoInstead(now, player.audioFormat, "it stopped twice in 3 minutes with ${buffered / 1000} s loaded")
    }

    /** Plays the stream again with its 5.1 sound in stereo; false when that isn't possible or was done already. */
    internal fun stereoInstead(now: Long, sound: Format?, why: String): Boolean {
        if (onReconnect == null || name.isEmpty() || onTryStereo?.invoke(sound) != true) return false
        put(PlaybackLog.RECOVER, "Playing the sound in stereo from now on (${sound?.let { audioText(it) } ?: "no sound format"}): $why.")
        endStall(left = false); endPicture()
        // Watched afresh: if the sound still sticks, the stream goes on without it, as before.
        clockLogged = false; clockStuckSince = 0L; fullStops.clear()
        reconnectAt = now; reconnectWhy = "its sound in stereo"
        DataFlow.lastBytesAt = now; bufferGrewAt = now; stallStarts.clear()
        onReconnect?.invoke(live, true, false)
        return true
    }

    /**
     * Reconnects when the picture has stood still for 5 seconds while the sound plays (usually a jump in the
     * provider's timestamps the player doesn't recover from), or when no data has arrived for 4 seconds and
     * less than 8 seconds is left in the buffer (the provider's server stopped sending), before the screen
     * freezes (a movie or episode: 15 seconds, see [reconnectReason]). Not in the first 10 seconds of a channel or after a reconnect, and at most 3 times in 3 minutes on
     * one channel, so a channel that keeps failing isn't reconnected over and over.
     */
    private fun checkReconnect(now: Long, buffered: Long) {
        if (onReconnect == null || name.isEmpty() || !player.playWhenReady) return
        // Dec 24, 2026: playing from the copy on the drive; the copy sees to the provider's connection itself. (Jan 2,
        // 2027: but not to a player that's stuck with plenty loaded: that moment is opened again.)
        val behind = behindLive?.invoke() == true
        val state = player.playbackState
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return
        if (reconnectAt > 0 && player.isPlaying && now - reconnectAt in 1..60_000 && reconnectWhy.isNotEmpty()) {
            put(PlaybackLog.RECOVER, "Playing again ${((now - reconnectAt) / 1000).coerceAtLeast(1)} s after reconnecting ($reconnectWhy).")
            reconnectWhy = ""
            dryReconnects = 0
        }
        while (reconnects.isNotEmpty() && now - reconnects.first() > 180_000) reconnects.removeFirst()
        val stops = stallStarts.count { now - it <= 30_000 }
        val why = reconnectReason(now, startedAt, reconnectAt, picStuckSince, DataFlow.lastBytesAt, buffered, everReady,
            // Waiting for the picture that goes with sound played later (Sound timing) isn't standing still.
            stallingSince = if (com.avidviewer.tv.data.SoundAlign.waitingForPicture) 0L else stallAt, bufferGrewAt = bufferGrewAt, stopsIn30s = stops, drainedMs = bufferAtBytes - buffered, title = !live) ?: return
        if (behind && !why.startsWith(STUCK_FULL)) return
        val picture = why.startsWith("the picture")
        // #31: stops with a full buffer are the TV's decoder falling behind, not the download: reconnecting throws the
        // buffer away and doesn't help. The only thing worth trying is the other decoder, once.
        val decoderBehind = why.startsWith(DECODER_BEHIND)
        if (decoderBehind && (decoderSwitched || !mayUseOtherDecoder())) return
        if (reconnects.size < 3) slowReconnect = false
        if (reconnects.size >= 3) {
            // BUG-058: after 3 in 3 minutes the app used to stop trying, and a channel could sit frozen for minutes
            // (295 s in one log) until the viewer changed it. Now it keeps trying while it stays stuck: every 30 s,
            // or every 15 s for a still picture (#30: the sound goes on, so a frozen picture is all the viewer sees).
            if (!slowReconnect) { slowReconnect = true; put(PlaybackLog.RECOVER, "Reconnecting less often: 3 reconnects in 3 minutes ($why); trying every ${(if (picture) SLOW_PICTURE_MS else SLOW_RECONNECT_MS) / 1000} s while it stays stuck.") }
            if (!mayReconnect(now, reconnects, if (picture) SLOW_PICTURE_MS else SLOW_RECONNECT_MS)) return
        }
        // Dec 19, 2026: the third reconnect in a row that found the buffer still not growing: a new player instead.
        if (why.startsWith("waiting") && reconnectAt > 0 && now - reconnectAt < 60_000) dryReconnects++ else if (!why.startsWith("waiting")) dryReconnects = 0
        if (dryReconnects >= 3 && onStuckAfterReconnect?.invoke(why) == true) {
            dryReconnects = 0
            reconnects.addLast(now); endStall(left = false)
            reconnectAt = now; reconnectWhy = "a new player"
            DataFlow.lastBytesAt = now; bufferGrewAt = now; stallStarts.clear()
            return
        }
        if (picture) pictureReconnects++
        // #30: a second still picture on a channel (a reconnect didn't cure it): the TV's other video decoder.
        val otherDecoder = !decoderSwitched && (decoderBehind || (picture && pictureReconnects >= 2 && mayUseOtherDecoder()))
        if (otherDecoder) decoderSwitched = true
        reconnects.addLast(now)
        if (picture) endPicture() else endStall(left = false)
        put(PlaybackLog.RECOVER, "Reconnected: $why." + if (otherDecoder) " Trying the TV's other video decoder for this stream." else "")
        logDevice("at the reconnect")
        reconnectAt = now; reconnectWhy = why
        DataFlow.lastBytesAt = now; bufferGrewAt = now; stallStarts.clear()
        // #23: a reconnect within a minute of the last one rebuilds the player (a restart alone rarely helped again).
        val full = otherDecoder || (reconnects.size >= 2 && now - reconnects[reconnects.size - 2] < 60_000)
        onReconnect?.invoke(live, full, otherDecoder)
    }

    /**
     * Whether this stream may change decoder for a freeze: back to the TV's own decoder at any time, or to the software
     * one when it can keep up with the stream ([com.avidviewer.tv.data.Decoders.softwareCanKeepUp]).
     */
    /** Dec 19, 2026: several decoding errors on the TV's own decoder in 10 minutes: the software decoder took the stream. */
    fun decoderErrorsToSoftware(code: String, count: Int) =
        put(PlaybackLog.RECOVER, "$count decoding errors ($code) in 10 minutes on the TV's video decoder: switched this stream to the software decoder.")

    /** Dec 28, 2026: the same, for a picture the software decoder can't keep up with: only until it's opened again. */
    fun decoderErrorsLastResort(code: String, count: Int) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, "$count decoding errors ($code) in 10 minutes on the TV's video decoder: the software decoder for now, though it may drop frames.")
        reconnectAt = clock(); reconnectWhy = "decoding error"
    }

    /** Dec 19, 2026: reconnects found no data three times running. */
    fun playerReplacedStuck(why: String, limit: Boolean) = put(PlaybackLog.RECOVER,
        if (limit) "Reconnects found no data three times running ($why); already started a new player 3 times in 10 minutes, so not again." else "Reconnects found no data three times running ($why): started a new player.")

    /** Dec 20, 2026: "Still watching?" was asked and nobody answered, or the TV's HDMI connection went away. */
    fun askedStillWatching(wait: String) = put(PlaybackLog.DEVICE, "No button pressed for $wait: asked \"Still watching?\".")
    fun keptWatching() = put(PlaybackLog.DEVICE, "Still watching: a button was pressed.")
    fun stoppedNobodyWatching() = put(PlaybackLog.DEVICE, "Stopped playback: nobody answered \"Still watching?\" within a minute.")
    fun stoppedTvDisconnected() = put(PlaybackLog.DEVICE, "Stopped playback: the TV's HDMI connection went away (the TV was turned off or switched to another input).")

    private fun mayUseOtherDecoder(): Boolean {
        if (decoderName.isNotEmpty() && com.avidviewer.tv.data.Decoders.isSoftware(decoderName)) return true
        val f = player.videoFormat ?: return false
        if (softwareTooSlow?.invoke(f.width, f.height) == true) return false
        return com.avidviewer.tv.data.Decoders.softwareCanKeepUp(f.width, f.height, f.frameRate, f.sampleMimeType ?: f.codecs)
    }

    /** #32: a decoding error made the app restart the stream on the other decoder ([other]: software; else the TV's own). */
    fun decoderError(error: String, other: Boolean) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, "Restarted after a decoding error ($error) with " + (if (other) "the TV's other (software) video decoder." else "the TV's own video decoder again."))
        reconnectAt = clock(); reconnectWhy = "decoding error"
    }

    /** Dec 16, 2026: the connection failed ([why]); trying again quietly, try [n] of [of]. */
    fun connectRetry(n: Int, of: Int, why: String) {
        put(PlaybackLog.RECOVER, "Couldn't connect ($why): trying again ($n of $of).")
    }

    /** Dec 17, 2026: what the app tries for a stream that shows a picture but never plays. */
    fun neverStartedTry(what: String, again: Boolean = true) {
        put(PlaybackLog.RECOVER, "Not playing: $what.")
        if (again) { neverStartedLogged = false; startCheckFrom = clock() }
    }

    /** Dec 15, 2026: the TV's own video decoder isn't answering; the app plays with the software one from now on. */
    fun hardwareDecoderStuck(error: String) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, "The TV's video decoder isn't answering ($error, no decoder started since the channel did): " +
            "playing with Android's software decoder until the app restarts. Restarting the TV usually fixes its decoder.")
        reconnectAt = clock(); reconnectWhy = "the software decoder"
    }

    /** Dec 23, 2026 (#82): the player is stuck ([why]), found by [checkStuck]; a new one is made. */
    fun playerStuck(why: String, limit: Boolean) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, if (limit) "The player is stuck ($why); already started a new player 3 times in 10 minutes, so not again." else "The player is stuck ($why): started a new player.")
        if (!limit) { reconnectAt = clock(); reconnectWhy = "a new player" }
    }

    /** Dec 15, 2026: the TV's decoder was slow to move the picture to another window; the stream started again. */
    fun surfaceSlow() {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, "The TV's decoder was slow to move the picture to the new window: started the stream again.")
        reconnectAt = clock(); reconnectWhy = "a slow window change"
    }

    /** Dec 15, 2026: the player stopped answering ([error]) and the app built a new one ([again]: it had already, lately). */
    fun playerRebuilt(error: String, again: Boolean) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, if (again) "The player stopped answering again ($error): not started over again, 3 new players in 10 minutes already."
            else "The player stopped answering ($error): started a new player and the stream again.")
        if (!again) { reconnectAt = clock(); reconnectWhy = "a new player" }
    }

    /** #59: another decoding error on a stream already switched once: restarted on the same decoder. */
    fun decoderErrorAgain(error: String) {
        endStall(left = false); endPicture()
        put(PlaybackLog.RECOVER, "Restarted after another decoding error ($error), on the same video decoder.")
        reconnectAt = clock(); reconnectWhy = "decoding error"
    }

    /** Playback stopped (leaving full screen or the app). (The temporary buffer log of 1.10.0 was removed in 1.17.1.) */
    fun finished() {
        // BUG-059: close a freeze or picture stop under this channel's code before forgetting it (a later close had none).
        endStall(left = true); endPicture()
        name = ""
    }

    private fun endPicture() {
        if (picLogged) {
            val s = ((clock() - picStuckSince) / 1000).toInt()
            val why = if (droppedWindow > 0 || dropped > 0) "the TV's video decoder (frames dropped while the picture stood still" + videoText().let { if (it.isBlank()) ")" else "; $it)" }
                else "the stream or the TV's decoder (the picture stood still while the sound went on)"
            note(PlaybackLog.PICTURE, "Picture stopped for $s s while playback went on. Likely: $why.", s)
        }
        picStuckSince = 0; picLogged = false
    }

    // ---- Jan 1, 2027: a movie or episode that arrives too slowly ----
    /** True: a title froze again, so more should be loaded before it plays on. False: that wait is over. */
    var onSlowTitle: ((Boolean) -> Unit)? = null
    private var slowTitle = false
    private val titleFreezes = ArrayDeque<Long>()
    private var lastState = Player.STATE_IDLE

    private fun titleFroze(now: Long) {
        titleFreezes.addLast(now)
        while (now - titleFreezes.first() > SLOW_TITLE_MS) titleFreezes.removeFirst()
        if (titleFreezes.size < SLOW_TITLE_FREEZES || slowTitle) return
        slowTitle = true
        put(PlaybackLog.RECOVER, "Arriving slowly (${titleFreezes.size} freezes in 3 minutes): loading ${com.avidviewer.tv.data.TitleWait.NEED_MS / 1000} s before playing on.")
        onSlowTitle?.invoke(true)
    }

    private fun slowTitleOver() { if (slowTitle) { slowTitle = false; onSlowTitle?.invoke(false) } }

    /** The viewer's skips since the last one was logged: where they began and led, how many, and when the last one was. */
    private class Skips(val from: Long, var to: Long, var count: Int, var at: Long)
    private var skips: Skips? = null

    /** The viewer skipped in a movie or episode. Presses close together are one entry. */
    fun skipped(fromMs: Long, toMs: Long) {
        val s = skips
        if (s == null) skips = Skips(fromMs, toMs, 1, clock()) else { s.to = toMs; s.count++; s.at = clock() }
    }

    private fun logSkips() {
        val s = skips ?: return
        skips = null
        if (name.isEmpty()) return
        put(PlaybackLog.DEVICE, "The viewer skipped ${if (s.to < s.from) "back" else "ahead"} from ${place(s.from)} to ${place(s.to)}" + (if (s.count > 1) " (${s.count} presses)" else "") + ".")
    }

    /** Where a movie or episode was opened. */
    fun openedAt(ms: Long) = put(PlaybackLog.DEVICE, if (ms <= 0) "Opened at the start." else "Opened at ${place(ms)}.")

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        // Only a stop while it was playing: not its start, a skip, or the wait after the app's own reconnect.
        if (state == Player.STATE_BUFFERING && lastState == Player.STATE_READY && !live && name.isNotEmpty() && seekAt == 0L && lastBuffered < NO_DATA_LEFT_MS) titleFroze(clock())
        if (state == Player.STATE_READY || state == Player.STATE_ENDED) slowTitleOver()
        lastState = state
        when (state) {
            Player.STATE_READY -> { seekAt = 0L; everReady = true; endStall(left = false) }
            Player.STATE_BUFFERING -> if (everReady && stallAt == 0L && seekAt == 0L) {
                stallAt = clock(); bufferBefore = lastBuffered
                stallStarts.addLast(stallAt); while (stallStarts.size > 40) stallStarts.removeFirst()
            }
            Player.STATE_ENDED, Player.STATE_IDLE -> { seekAt = 0L; endStall(left = true) }
        }
    }

    /** When the viewer skipped in a movie or episode and it hasn't played on yet (0: not waiting for that). */
    private var seekAt = 0L

    /**
     * Dec 25, 2026 (#49): a skip in a movie empties the buffer, and nothing had been downloaded for a while because it was
     * full. That read as "no data for 6 s with 0 s left": the app reconnected in the middle of the skip and logged a
     * freeze blamed on the TV's decoder (38 of 196 logs). The wait after a skip is the skip's, for up to [SEEK_WAIT_MS].
     */
    override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val now = clock()
        // The file can't be opened part-way, so the player went to its start (or near it) by itself.
        if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT && !live && name.isNotEmpty() && oldPosition.positionMs - newPosition.positionMs > 10_000)
            put(PlaybackLog.RECOVER, "Went back by itself from ${place(oldPosition.positionMs)} to ${place(newPosition.positionMs)}: the title couldn't be opened there.")
        if (reason != Player.DISCONTINUITY_REASON_SEEK || live || !everReady || (reconnectAt > 0 && now - reconnectAt < 1_000)) return
        slowTitleOver() // the viewer chose another place: it plays as soon as it can
        seekAt = now; stallAt = 0L; resumedAt = 0L
        DataFlow.lastBytesAt = now; bytesSeenAt = now; bufferAtBytes = 0L; lastBufferEnd = 0L; bufferGrewAt = now
        picStuckSince = 0L
    }

    // ---- #25: stutter (the player flipping between waiting and playing, many times a second) ----
    private val stallStarts = ArrayDeque<Long>()
    private var lastStallEnd = 0L
    private var stutterCount = 0
    private var stutterSince = 0L

    /** A burst of short stops has ended: one entry for all of them. */
    private fun endStutter() {
        if (stutterCount >= 2) note(PlaybackLog.STALL, "Stuttered $stutterCount times over ${((lastStallEnd - stutterSince) / 1000).coerceAtLeast(1)} s (the picture kept stopping for a moment). Likely: data arriving unevenly from the provider.", 0)
        stutterCount = 0; stutterSince = 0
    }

    private var resumedAt = 0L

    private fun endStall(left: Boolean, endAt: Long = clock()) {
        resumedAt = 0L
        if (stallAt == 0L) return
        if (name.isEmpty()) { stallAt = 0; return }
        val now = endAt
        val ms = now - stallAt
        // A stop under a second is never a freeze on its own (#34: 398 "Froze 0 s" entries in 2 minutes): it starts or
        // joins a stutter (stops within 3 s of each other), logged once at its end if there were at least 2.
        if (ms < 1_000) {
            if (stutterCount > 0 && stallAt - lastStallEnd < 3_000) stutterCount++
            else { endStutter(); stutterCount = 1; stutterSince = stallAt }
            lastStallEnd = now; stallAt = 0
            if (left) endStutter()
            return
        }
        // Dec 15, 2026: the wait while the stream starts again after the app's own reconnect (or restart after a
        // decoding error) isn't another freeze: "Playing again N s after reconnecting" already says how long it took.
        // It was logged as one, with the old stream's buffer as "buffered" (110 of 272 freezes in a week, most of them
        // read as "the TV's video decoder fell behind" or "unclear").
        if (!left && reconnectAt > 0 && stallAt >= reconnectAt && stallAt - reconnectAt < AFTER_RECONNECT_MS && ms < 60_000) {
            endStutter(); lastStallEnd = now; stallAt = 0
            return
        }
        endStutter()
        lastStallEnd = now
        val s = (ms / 1000).toInt()
        val errs = recentLoadErrors.filter { it.first >= stallAt - 15_000 }.map { it.second }
        val why = cause(errs, bufferBefore, (meter.bitrateEstimate / 1000).toInt(), streamKbps(), droppedWindow)
        val decoder = why.startsWith("the TV's video decoder")
        note(PlaybackLog.STALL, (if (left) "Waited $s s for data, then left the channel. " else if (decoder) "Froze $s s. " else "Froze $s s waiting for data. ") + "Likely: $why.", s)
        stallAt = 0
    }

    // ---- #25: one channel can't flood the log ----
    private var minuteAt = 0L
    private var minuteCount = 0
    private var minuteSkipped = 0
    /** Writes to the log, at most [MAX_PER_MINUTE] entries a minute for a channel; the rest are counted, then noted once. */
    private fun put(kind: String, text: String) {
        val now = clock()
        if (now - minuteAt >= 60_000) {
            if (minuteSkipped > 0) log.add(PlaybackLog.STALL, name, "…and $minuteSkipped more entries in that minute, left out.")
            minuteAt = now; minuteCount = 0; minuteSkipped = 0
        }
        if (++minuteCount > MAX_PER_MINUTE) { minuteSkipped++; return }
        log.add(kind, name, text)
    }

    private fun note(kind: String, text: String, seconds: Int) {
        put(kind, text)
        stats = stats.copy(freezes = stats.freezes + 1, longestFreezeS = maxOf(stats.longestFreezeS, seconds), lastProblem = text)
    }

    override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
        if (wasCanceled) return
        val what = describe(error)
        recentLoadErrors.addLast(clock() to what)
        while (recentLoadErrors.size > 20) recentLoadErrors.removeFirst()
        put(PlaybackLog.LOAD, what)
    }

    /** The viewer pressed a button on the message of a title that stopped. */
    fun titleRetried(skipMs: Long) = put(PlaybackLog.RECOVER, "Opened again by the viewer" + (if (skipMs == 0L) "" else ", ${skipMs / 1000} s from where it stopped") + ".")

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        slowTitleOver()
        endStall(left = false)
        val cause = generateSequence(error.cause) { it.cause }.firstOrNull { it is IOException }?.let { describe(it as IOException) }
            // Dec 15, 2026: which step timed out ("Detaching surface timed out.", "Player release timed out.").
            ?: error.cause?.message?.takeIf { error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT }?.trimEnd('.')?.take(80)
            // Dec 17, 2026: what failed (ERROR_CODE_FAILED_RUNTIME_CHECK said nothing more).
            ?: error.cause?.let { c -> c.javaClass.simpleName + (c.message?.let { ": " + it.take(100) } ?: "") }
        note(PlaybackLog.ERROR, "Player stopped: ${error.errorCodeName}" + (cause?.let { " ($it)" } ?: "") + ".", 0)
        if (error.errorCode in DECODER_ERRORS) decoderDetail("the decoder failed", error)
    }

    /**
     * Dec 25, 2026 (owner: the TV's own decoder fails, or shows a green picture, on a live channel whose recording plays
     * well): what the decoder said, and what happened just before. DEVICE entries, so they stay when a long log is cut.
     */
    private fun decoderDetail(why: String, error: Throwable? = null) {
        if (name.isEmpty()) return
        seePlace()
        val c = player.videoDecoderCounters
        c?.ensureUpdated()
        put(PlaybackLog.DEVICE, listOfNotNull(
            "Decoder detail ($why): ${decoderName.ifEmpty { "no decoder yet" }}",
            error?.let { codecText(it) },
            (player.videoFormat ?: pictureSeen)?.let { pictureText(it) },
            "${"%.1f".format(java.util.Locale.US, lastBuffered / 1000.0)} s buffered",
            c?.let { "${it.queuedInputBufferCount} pictures given, ${it.renderedOutputBufferCount} shown, ${it.droppedBufferCount} dropped, ${it.skippedOutputBufferCount} skipped" },
        ).joinToString(" · "))
        put(PlaybackLog.DEVICE, "Before that: " + trail.text(clock()))
    }

    /** The viewer sends the log: what's playing now, since a broken picture is no error to the player. */
    fun logSent() { logSkips(); decoderDetail("the log was sent") }

    /** Notes when another screen or the Picture & sound panel opened or closed. */
    private fun seePlace() {
        val at = (runCatching { screenName?.invoke() }.getOrNull().orEmpty()) + if (runCatching { panelOpen?.invoke() }.getOrNull() == true) " with Picture & sound" else ""
        if (at == placeSeen) return
        if (placeSeen.isNotEmpty()) trail.add(clock(), "screen: $at")
        placeSeen = at
    }

    override fun onSurfaceSizeChanged(eventTime: AnalyticsListener.EventTime, width: Int, height: Int) =
        trail.add(clock(), if (width <= 0 || height <= 0) "no window" else "window ${width}×$height")

    override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) = trail.add(clock(), "decoder error: " + (codecText(videoCodecError) ?: "unknown"))

    /** One DEVICE entry: memory, the app's processor use and the screen open (never a channel or title). */
    private fun logDevice(why: String) {
        val load = runCatching { deviceLoad?.invoke() }.getOrNull()?.ifBlank { null } ?: return
        val screen = runCatching { screenName?.invoke() }.getOrNull()?.ifBlank { null }
        put(PlaybackLog.DEVICE, load + (screen?.let { " · on $it" } ?: "") + (if (why.isNotBlank()) " ($why)" else ""))
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        // Nov 21, 2026: every start of the video decoder after the first on a stream (a new video window, a reconnect).
        decoderStarts++; decoderOnPlayer = true
        trail.add(clock(), "decoder started")
        if (decoderStarts > 1) put(PlaybackLog.FORMAT, "Video decoder started again ($decoderStarts times on this stream, ${initializationDurationMs} ms)")
        if (decoderName == this.decoderName) return
        this.decoderName = decoderName
        put(PlaybackLog.FORMAT, "Video decoder: $decoderName" + if (com.avidviewer.tv.data.Decoders.isSoftware(decoderName)) " (software)" else "")
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        pictureSeen = format
        put(PlaybackLog.FORMAT, formatText(format))
        trail.add(clock(), "video ${pictureText(format)}" + when (decoderReuseEvaluation?.result) {
            null -> ""
            DecoderReuseEvaluation.REUSE_RESULT_NO -> " (needs a new decoder)"
            else -> " (same decoder goes on)"
        })
    }

    private var soundTracksLogged = ""
    fun trackText(g: androidx.media3.common.Tracks.Group): String = g.getTrackFormat(0).let { f -> listOfNotNull(f.language?.takeIf { it != "und" }, audioText(f)).joinToString(" ") }
    // Dec 17, 2026: which sound tracks a stream has (a channel whose sound held it up had to be played without sound).
    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
        val sound = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
        if (sound.isEmpty()) return
        val text = sound.joinToString("; ") { g -> g.getTrackFormat(0).let { f -> listOfNotNull(f.language?.takeIf { it != "und" }, audioText(f)).joinToString(" ") } + if (g.isSelected) " (playing)" else "" }
        if (text == soundTracksLogged) return
        soundTracksLogged = text
        put(PlaybackLog.FORMAT, "Sound tracks (${sound.size}): $text")
    }

    // Dec 17, 2026: the sound's format and decoder too (only the video's were logged).
    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        put(PlaybackLog.FORMAT, "Sound: " + audioText(format))
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        audioDecoder = decoderName
        put(PlaybackLog.FORMAT, "Sound decoder: $decoderName")
    }

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
        put(PlaybackLog.LOAD, "The TV's sound output failed: " + (audioSinkError.message ?: audioSinkError.javaClass.simpleName).take(120))
    }

    override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
        put(PlaybackLog.LOAD, "The sound decoder failed: " + (audioCodecError.message ?: audioCodecError.javaClass.simpleName).take(120))
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        dropped += droppedFrames
        if (droppedWindowAt == 0L) droppedWindowAt = clock()
        droppedWindow += droppedFrames
    }

    private fun videoText() = player.videoFormat?.let { formatText(it) } ?: ""
    private fun streamKbps(): Int = player.videoFormat?.let { f -> listOf(f.bitrate, f.peakBitrate, f.averageBitrate).firstOrNull { it > 0 } }?.let { it / 1000 } ?: 0

    /** When stream data last arrived (any bytes from the provider). Fed by [transfer]. */
    object DataFlow {
        @Volatile var lastBytesAt = 0L
    }

    /** The last things that happened to the picture on this stream, with their times. */
    internal class DecoderTrail {
        private val list = ArrayDeque<Pair<Long, String>>()
        fun clear() = list.clear()
        fun add(at: Long, what: String) {
            // A window that grows step by step is one change: its last size counts.
            if (what.startsWith("window ") && list.lastOrNull()?.let { it.second.startsWith("window ") && at - it.first < 1_000 } == true) list.removeLast()
            list.addLast(at to what)
            while (list.size > 6) list.removeFirst()
        }
        /** Newest first, so an entry cut for its length loses the oldest. */
        fun text(now: Long): String = if (list.isEmpty()) "nothing" else list.asReversed().joinToString(", ") { (at, what) -> "$what ${"%.1f".format(java.util.Locale.US, (now - at) / 1000.0)} s ago" }
    }

    companion object {
        private val DECODER_ERRORS = setOf(PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES)

        /** What Android says about a failed decoder: its own code, and whether it could have gone on. */
        fun codecText(error: Throwable): String? {
            val chain = generateSequence(error) { it.cause }.take(8).toList()
            val codec = chain.firstNotNullOfOrNull { it as? android.media.MediaCodec.CodecException }
            val window = chain.firstNotNullOfOrNull { it as? androidx.media3.exoplayer.video.MediaCodecVideoDecoderException }
            return listOfNotNull(
                codec?.let { "code ${it.errorCode}, ${it.diagnosticInfo.take(70)}, ${if (it.isTransient) "passing" else if (it.isRecoverable) "recoverable" else "not recoverable"}" }
                    ?: chain.firstNotNullOfOrNull { it as? IllegalStateException }?.let { "wrong state" + (it.message?.let { m -> ": " + m.take(70) } ?: "") },
                window?.let { if (it.isSurfaceValid) "window valid" else "window gone" },
            ).joinToString(", ").ifEmpty { null }
        }

        /** The picture's size, profile, and whether it's interlaced (as H.264 says in its header). */
        fun pictureText(f: Format): String = listOfNotNull(
            if (f.width > 0 && f.height > 0) "${f.width}×${f.height}" else null,
            f.codecs,
            f.initializationData.firstOrNull()?.takeIf { f.sampleMimeType == androidx.media3.common.MimeTypes.VIDEO_H264 && it.size > 5 }?.let { b ->
                // The header comes after a start code: zeros, then a 1.
                runCatching { if (androidx.media3.container.NalUnitUtil.parseSpsNalUnit(b, b.indexOf(1.toByte()) + 1, b.size).frameMbsOnlyFlag) "progressive" else "interlaced" }.getOrNull()
            },
        ).joinToString(" ")

        const val DEVICE_EVERY_MS = 120_000L
        /** #82: how long the player's thread may not answer, or a new player go without a decoder, in seconds. */
        const val STUCK_S = 8
        /** #49: how long a skip in a movie may take before it counts as a freeze. */
        const val SEEK_WAIT_MS = 10_000L
        /** #48: "no data" reconnects only once less than this is left in the buffer. */
        const val NO_DATA_LEFT_MS = 3_000L
        /** How long a movie or episode may go without any data before it's reconnected (a live channel: 4 s). */
        const val TITLE_QUIET_MS = 15_000L
        /** The same when a little data comes but nothing that can be played. */
        const val TITLE_STUCK_MS = 30_000L
        /** This many freezes of a title within [SLOW_TITLE_MS]: more is loaded before it plays on. */
        const val SLOW_TITLE_FREEZES = 2
        const val SLOW_TITLE_MS = 180_000L

        /** "1:02:03" or "4:05". */
        fun place(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.US, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.US, s / 60, s % 60) }
        /** After 3 reconnects in 3 minutes, the shortest gap between reconnects (BUG-058). */
        const val SLOW_RECONNECT_MS = 30_000L
        /** A wait that starts this soon after a reconnect is the stream starting again, not a freeze of its own. */
        const val AFTER_RECONNECT_MS = 10_000L
        /** #30: the same for a still picture. */
        const val SLOW_PICTURE_MS = 15_000L
        /** #31: how a stutter with a full buffer is named ([reconnectReason]). */
        const val DECODER_BEHIND = "the TV's decoder falling behind"
        /** Jan 2, 2027: how standing still with plenty loaded is named, after how long, and how much is plenty. */
        const val STUCK_FULL = "stood still"
        const val STUCK_FULL_MS = 10_000L
        const val STUCK_BUFFER_TITLE_MS = com.avidviewer.tv.data.TitleWait.NEED_MS + 2_000
        /** A stop this long with plenty loaded counts against 5.1 sound. */
        const val SURROUND_STOP_MS = 3_000L
        /** #25: at most this many log entries a minute for one channel. */
        const val MAX_PER_MINUTE = 20

        /** [recent]: reconnects in the last 3 minutes, oldest first. Up to 3 at once, then one every [SLOW_RECONNECT_MS]. */
        fun mayReconnect(now: Long, recent: Collection<Long>, gap: Long = SLOW_RECONNECT_MS): Boolean = recent.size < 3 || now - recent.last() >= gap
        /**
         * Why the stream should be reconnected now, or null (see checkReconnect): the picture still for 5 s, or no
         * data for 4 s with under 8 s buffered; never in the first 10 s of a channel or of a reconnect.
         */
        /** "AC-3 · 6 channels · 48 kHz" (Dec 17, 2026). */
        fun audioText(f: Format): String = listOfNotNull(
            when (val m = f.sampleMimeType ?: f.containerMimeType) {
                "audio/mp4a-latm" -> "AAC" + (f.codecs?.let { " ($it)" } ?: "")
                "audio/ac3" -> "AC-3 (Dolby Digital)"; "audio/eac3" -> "E-AC-3 (Dolby Digital Plus)"; "audio/eac3-joc" -> "E-AC-3 JOC (Atmos)"
                "audio/ac4" -> "AC-4"; "audio/mpeg" -> "MP3"; "audio/mpeg-L2" -> "MPEG audio layer 2"; "audio/opus" -> "Opus"
                "audio/vnd.dts" -> "DTS"; "audio/raw" -> "PCM"; null -> "unknown sound"; else -> m
            },
            f.channelCount.takeIf { it > 0 }?.let { "$it channel" + if (it == 1) "" else "s" },
            f.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" },
        ).joinToString(" · ")

        fun reconnectReason(now: Long, startedAt: Long, reconnectAt: Long, picStuckSince: Long, lastBytesAt: Long, bufferedMs: Long, everReady: Boolean,
                            stallingSince: Long = 0L, bufferGrewAt: Long = now, stopsIn30s: Int = 0, drainedMs: Long = Long.MAX_VALUE, title: Boolean = false): String? {
            if (now - startedAt < 10_000 || (reconnectAt > 0 && now - reconnectAt < 10_000)) return null
            if (picStuckSince > 0 && now - picStuckSince >= 5_000) return "the picture stood still for ${(now - picStuckSince) / 1000} s"
            val quiet = now - lastBytesAt
            // Jan 1, 2027 (AVR-e0e4b75c): a movie or episode isn't live, so waiting loses nothing, and a reconnect throws away
            // what was loaded and takes 4-12 s to play again. Its server often goes on by itself within that time.
            if (title) return when {
                !everReady -> null
                quiet >= TITLE_QUIET_MS && bufferedMs < NO_DATA_LEFT_MS && (stallingSince > 0 || drainedMs >= 2_000) -> "no data for ${quiet / 1000} s with ${bufferedMs / 1000} s left in the buffer"
                // Loading ahead after repeated freezes (TitleWait) ends below this much.
                stallingSince > 0 && now - stallingSince >= STUCK_FULL_MS && bufferedMs >= STUCK_BUFFER_TITLE_MS -> "$STUCK_FULL for ${(now - stallingSince) / 1000} s with ${bufferedMs / 1000} s loaded"
                stallingSince > 0 && now - stallingSince >= TITLE_STUCK_MS && now - bufferGrewAt >= TITLE_STUCK_MS && bufferedMs < 8_000 -> "waiting ${(now - stallingSince) / 1000} s with the buffer not growing"
                stopsIn30s > 5 && bufferedMs >= 20_000 -> "$DECODER_BEHIND ($stopsIn30s stops in 30 s with ${bufferedMs / 1000} s buffered)"
                else -> null
            }
            // Nov 22, 2026: only when the buffer is running down. One that holds steady while no data comes isn't being
            // played (the decoder is behind, or playback is waiting): reconnecting threw it away and froze the picture
            // for 2–3 s, about 90 times a day on two TVs ("no data for 22 s with 7 s left").
            // #48, Dec 18, 2026: not while 3 s or more is left. Almost every one was "with 7 s left", and reconnecting threw
            // those 7 s away (a 1-2 s freeze) when the provider often came back before they ran out. Now it waits until
            // the buffer is nearly gone, so a pause the buffer covers costs nothing.
            if (everReady && quiet >= 4_000 && bufferedMs < NO_DATA_LEFT_MS && drainedMs >= 2_000) return "no data for ${quiet / 1000} s with ${bufferedMs / 1000} s left in the buffer"
            // #23: waiting 6 s with the buffer not growing, though a few bytes keep arriving (the provider trickling).
            // (#31: not with 8 s or more buffered: a full buffer doesn't grow because it's full.)
            if (everReady && stallingSince > 0 && now - stallingSince >= 6_000 && now - bufferGrewAt >= 6_000 && bufferedMs < 8_000) return "waiting ${(now - stallingSince) / 1000} s with the buffer not growing"
            // Jan 2, 2027 (AVR-5381fc9d): a channel stood still for 387 s with 154 s loaded, and no rule above covers that.
            // Waiting this long with this much loaded isn't the data or a slow decoder: playback itself is stuck.
            if (everReady && stallingSince > 0 && now - stallingSince >= STUCK_FULL_MS && bufferedMs >= 8_000) return "$STUCK_FULL for ${(now - stallingSince) / 1000} s with ${bufferedMs / 1000} s loaded"
            // #25: the picture keeps stopping for a moment. #31: with 20 s or more buffered it isn't the data.
            if (everReady && stopsIn30s > 5) return if (bufferedMs >= 20_000) "$DECODER_BEHIND ($stopsIn30s stops in 30 s with ${bufferedMs / 1000} s buffered)" else "stuttering ($stopsIn30s stops in 30 s)"
            return null
        }

        /** Notes each piece of data that arrives, for the "no data for 4 s" rule. */
        val transfer = object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) { DataFlow.lastBytesAt = System.currentTimeMillis() }
            override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) { if (bytesTransferred > 0) DataFlow.lastBytesAt = System.currentTimeMillis() }
            override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
        }

        /** "1920×1080 · H.264 · 30 fps · 6.2 Mb/s" */
        fun formatText(f: Format): String = listOfNotNull(
            if (f.width > 0 && f.height > 0) "${f.width}×${f.height}" else null,
            codecName(f.sampleMimeType ?: f.codecs),
            if (f.frameRate > 0) "${Math.round(f.frameRate)} fps" else null,
            listOf(f.bitrate, f.peakBitrate, f.averageBitrate).firstOrNull { it > 0 }?.let { mbps(it / 1000) },
        ).joinToString(" · ")

        fun codecName(mime: String?): String? = when {
            mime == null -> null
            mime.contains("avc", true) -> "H.264"
            mime.contains("hevc", true) || mime.contains("hvc", true) || mime.contains("hev", true) -> "HEVC (H.265)"
            mime.contains("mpeg2", true) || mime.contains("mp2v", true) -> "MPEG-2"
            mime.contains("av01", true) || mime.contains("av1", true) -> "AV1"
            mime.contains("vp9", true) -> "VP9"
            else -> mime.substringAfter('/')
        }

        fun mbps(kbps: Int) = if (kbps >= 1000) "%.1f Mb/s".format(kbps / 1000.0) else "$kbps kb/s"

        /** Dec 23, 2026 (#77): what was wrong with the answer, never the answer itself (it can hold anything). */
        private fun protocolProblem(message: String?): String {
            val m = message.orEmpty().lowercase()
            return when {
                m.isBlank() -> ""
                "unexpected end of stream" in m -> " (it stopped part way)"
                "status line" in m && "icy" in m -> " (an old radio-style answer, ICY)"
                "status line" in m -> " (not an HTTP answer)"
                "redirect" in m || "follow-up" in m -> " (sent on to another address too many times)"
                "content-length" in m -> " (its length was wrong)"
                "chunk" in m -> " (its data was cut up wrongly)"
                else -> " (another problem)"
            }
        }

        /** A failed download in plain words: "HTTP 503 from the provider", "timed out", "server not found"… */
        /** What the reader failed with and where (the release's mapping file names the place); never an address. */
        private fun readerProblem(t: Throwable?): String {
            if (t == null) return ""
            val said = t.message?.takeIf { !it.contains("/") }?.take(80)
            val at = t.stackTrace.firstOrNull()?.let { ", at ${it.className}.${it.methodName}:${it.lineNumber}" }.orEmpty()
            return " (${t.javaClass.simpleName}${said?.let { ": $it" }.orEmpty()}$at)"
        }

        fun describe(e: IOException): String {
            val chain = generateSequence<Throwable>(e) { it.cause }.toList()
            chain.firstNotNullOfOrNull { it as? HttpDataSource.InvalidResponseCodeException }?.let { return "provider answered HTTP ${it.responseCode}" }
            // Dec 30, 2026: the reader failed on the data itself. It was logged as "download failed", which it wasn't.
            chain.firstOrNull { it is androidx.media3.exoplayer.upstream.Loader.UnexpectedLoaderException }?.let { return "the app couldn't read the data" + readerProblem(it.cause) }
            return when {
                chain.any { it is SocketTimeoutException } -> "connection timed out"
                chain.any { it is UnknownHostException } -> "server not found (DNS)"
                chain.any { it is java.net.ConnectException } -> "couldn't connect to the server"
                chain.any { it is java.net.SocketException } -> "connection dropped"
                // BUG-059: never the class name: release builds are obfuscated, so it read as "t" in the logs.
                chain.any { it is javax.net.ssl.SSLException } -> "secure connection failed (SSL)"
                chain.any { it is java.io.EOFException } -> "the connection ended early"
                chain.any { it is java.io.InterruptedIOException } -> "connection timed out"
                chain.any { it is java.net.ProtocolException } -> "the server's answer couldn't be read" + protocolProblem(chain.first { it is java.net.ProtocolException }.message)
                chain.any { it is androidx.media3.common.ParserException } -> "the stream's data couldn't be read"
                chain.any { it is HttpDataSource.CleartextNotPermittedException } -> "plain http isn't allowed for this address"
                chain.any { it is HttpDataSource.HttpDataSourceException } -> "download failed (network)"
                else -> "download failed"
            }
        }

        /**
         * The likely cause of a freeze, from the download errors around it, how much was buffered just before,
         * and the download speed against the stream's bitrate (0 = unknown).
         */
        fun cause(loadErrors: List<String>, bufferBeforeMs: Long, downloadKbps: Int, streamKbps: Int, droppedFrames: Int = 0): String {
            val http = loadErrors.filter { it.startsWith("provider answered HTTP") }
            val net = loadErrors.filter { it.contains("timed out") || it.contains("dropped") || it.contains("connect") || it.contains("DNS") }
            return when {
                http.isNotEmpty() -> "the provider (" + http.groupingBy { it.removePrefix("provider answered ") }.eachCount().entries.joinToString(", ") { "${it.key} ×${it.value}" } + ")"
                net.isNotEmpty() -> "the network or the provider's server (" + net.groupingBy { it }.eachCount().entries.joinToString(", ") { "${it.key} ×${it.value}" } + ")"
                streamKbps > 0 && downloadKbps in 1 until streamKbps -> "the network or provider is too slow (getting ${mbps(downloadKbps)}, the stream needs ${mbps(streamKbps)})"
                // #31: a stop with plenty buffered and nothing failing to download is the TV's video player, not the data.
                bufferBeforeMs >= 10_000 && loadErrors.isEmpty() -> "the TV's video decoder fell behind, not the download (${bufferBeforeMs / 1000} s was buffered, no download errors" +
                    (if (droppedFrames > 0) ", $droppedFrames frames dropped" else "") + ")"
                bufferBeforeMs < 1_500 -> "data stopped arriving: the buffer ran out with no download error" + (if (downloadKbps > 0) " (download speed ${mbps(downloadKbps)})" else "") + ", which usually means the provider's server paused the stream"
                else -> "unclear (${bufferBeforeMs / 1000} s was buffered, no download errors)"
            }
        }
    }
}
