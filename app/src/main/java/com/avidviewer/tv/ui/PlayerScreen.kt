package com.avidviewer.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.border
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Why nothing plays, on a dark panel so it reads over any picture (Dec 30, 2026, owner). A movie or episode also says
 * what the buttons do; [okTaken]: OK starts the next episode instead of trying again.
 */
@Composable
private fun PlayErrorPanel(vm: AppViewModel, text: String, okTaken: Boolean, modifier: Modifier) {
    Column(
        modifier.padding(40.dp).widthIn(max = 560.dp).testTag("play-error")
            .clip(RoundedCornerShape(14.dp)).background(C.Surface2.copy(alpha = 0.96f)).padding(horizontal = 26.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (vm.vodPlaying != null) Text(if (vm.titlePlayed) "This title stopped playing" else "This title won't play", color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(text, color = if (vm.vodPlaying != null) C.Soft else C.Text, fontSize = 16.sp)
        if (vm.vodPlaying != null) {
            val retry = if (okTaken) null else if (vm.titlePlayed) "Press OK to try again, or ▶ to skip ahead 30 seconds." else "Press OK to try again."
            val other = if (vm.titleHasVersions()) "For another version, press Back." else null
            listOfNotNull(retry, other).takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" "), color = C.Text, fontSize = 16.sp) }
        }
    }
}

/**
 * Full-screen playback. Remote:
 *  Up / Channel Up     -> previous channel in the current group (or Favorites), wrapping to the bottom
 *  Down / Channel Down -> next channel, wrapping to the top
 *  OK                  -> show the info bar
 *  Play/pause, ⏪, ⏩     -> pause and rewind live TV (Dec 24, 2026: a test in beta builds)
 *  Menu or hold OK     -> Picture & sound (screen format, audio track, captions; Add to List)
 *  Back                -> return to the screen you came from
 */
@Composable
fun PlayerScreen(vm: AppViewModel) {
    val focus = remember { FocusRequester() }
    var showInfo by remember { mutableStateOf(true) }
    var infoTick by remember { mutableIntStateOf(0) }
    // Dec 3, 2026 (owner): remotes without a Menu button (Google TV) hold OK for Picture & sound. OK then acts when
    // it's let go, so a hold doesn't also pause or show the info bar.
    val okHeld = remember { booleanArrayOf(false, false) } // [down, opened by holding]
    // Nov 22, 2026 (owner): once an episode counts as watched (95 %, or it ended), ▶ Next episode is offered; OK starts it.
    var nextDue by remember { mutableStateOf<com.avidviewer.tv.data.Episode?>(null) }
    // Dec 20, 2026 (owner): Back hides the banner without disturbing the episode; it comes back when the episode ends.
    var nextHidden by remember { mutableStateOf(false) }
    var episodeEnded by remember { mutableStateOf(false) }
    LaunchedEffect(vm.vodPlaying?.key) {
        nextDue = null; nextHidden = false; episodeEnded = false
        while (vm.vodPlaying?.kind == "episode") {
            episodeEnded = vm.player.playbackState == androidx.media3.common.Player.STATE_ENDED
            nextDue = vm.nextEpisodeDue(vm.player.currentPosition, vm.player.duration.coerceAtLeast(0L), episodeEnded)
            delay(500)
        }
    }
    val nextUp = nextDue?.takeIf { !nextHidden || episodeEnded }

    LaunchedEffect(vm.listPickerKey, vm.avPanel) { if (vm.listPickerKey == null && !vm.avPanel) runCatching { focus.requestFocus() } }
    LaunchedEffect(infoTick) {
        showInfo = true
        delay(5000)
        showInfo = false
    }
    // Back closes the Picture & sound panel first, then full screen.
    BackHandler { if (vm.avPanel) vm.avPanel = false else if (nextUp != null && !episodeEnded) nextHidden = true else vm.closeFullScreen() }

    Box(
        Modifier
            .fillMaxSize()
            // See-through since Dec 15, 2026: the one video window is under it (it draws its own black).
            .focusRequester(focus)
            // Back while the panel is open closes it. Taken here, before the panel's rows see it:
            // Compose can use Back to move the highlight out of a group and never report it as Back.
            .onPreviewKeyEvent {
                if (!vm.avPanel || (it.key != Key.Back && it.key != Key.Escape)) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyUp) vm.avPanel = false
                true
            }
            .onKeyEvent {
                val ok = it.key == Key.DirectionCenter || it.key == Key.Enter || it.key == Key.NumPadEnter
                if (ok && !vm.avPanel) {
                    if (it.type == KeyEventType.KeyDown) {
                        val n = it.nativeKeyEvent
                        if (n.repeatCount == 0) { okHeld[0] = true; okHeld[1] = false }
                        else if (okHeld[0] && !okHeld[1] && MenuKey.isHold(n)) {
                            okHeld[1] = true; MenuKey.heldOk(); vm.avPanel = true; infoTick++
                        }
                        return@onKeyEvent true
                    }
                    if (it.type == KeyEventType.KeyUp) {
                        val short = okHeld[0] && !okHeld[1]
                        okHeld[0] = false; okHeld[1] = false
                        if (!short) return@onKeyEvent true
                        // A short press: what OK always did.
                        if (vm.vodPlaying != null) {
                            if (nextUp != null) vm.playNextEpisode() else if (vm.retryTitle()) Unit else if (vm.player.isPlaying) vm.player.pause() else vm.player.play()
                        } else if (vm.liveRewind.behind) {
                            // Dec 24, 2026: paused live TV plays on; behind live, the second OK goes back to live.
                            if (!vm.player.playWhenReady) vm.liveRewind.resume() else if (showInfo) vm.liveRewind.goLive()
                        }
                        infoTick++
                        return@onKeyEvent true
                    }
                }
                if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
                // The panel's own rows take the keys; nothing here may change channel underneath it.
                if (vm.avPanel) return@onKeyEvent it.key == Key.Menu && run { vm.avPanel = false; true }
                if (it.key == Key.Menu) { vm.avPanel = true; infoTick++; return@onKeyEvent true }
                if (vm.vodPlaying != null) return@onKeyEvent when (it.key) {
                    Key.DirectionLeft, Key.MediaRewind -> { if (!vm.retryTitle(-10_000)) vm.seek(-10_000); infoTick++; true }
                    Key.DirectionRight, Key.MediaFastForward -> { if (!vm.retryTitle(30_000)) vm.seek(30_000); infoTick++; true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (nextUp != null) vm.playNextEpisode()
                        else if (vm.player.isPlaying) vm.player.pause() else vm.player.play()
                        infoTick++; true
                    }
                    Key.MediaPlayPause -> {
                        if (vm.retryTitle()) Unit else if (vm.player.isPlaying) vm.player.pause() else vm.player.play(); infoTick++; true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.Info -> { infoTick++; true }
                    else -> false
                }
                when (it.key) {
                    // Dec 24, 2026 (owner): the remote's own transport buttons pause and rewind live TV.
                    Key.MediaPlayPause -> { if (it.nativeKeyEvent.repeatCount == 0) vm.liveRewind.playPause(); infoTick++; true }
                    Key.MediaPause -> { vm.liveRewind.pause(); infoTick++; true }
                    Key.MediaPlay -> { vm.liveRewind.resume(); infoTick++; true }
                    Key.MediaRewind -> { vm.liveRewind.skip(-10_000); infoTick++; true }
                    Key.MediaFastForward -> { vm.liveRewind.skip(30_000); infoTick++; true }
                    // Dec 8, 2026 (owner): the channel buttons work like a cable box, the reverse of the arrows:
                    // CH+ goes to the next (higher) channel, as ▼ does; CH− to the previous one, as ▲ does.
                    Key.DirectionUp, Key.ChannelDown -> { vm.step(-1); infoTick++; true }
                    Key.DirectionDown, Key.ChannelUp -> { vm.step(1); infoTick++; true }
                    // Dec 8, 2026 (owner, like TiviMate): ▶ swaps with the last channel; so does a Last/Recall button.
                    Key.DirectionRight, Key.LastChannel -> { vm.swapToLast(); infoTick++; true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.Info -> { infoTick++; true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        VideoSlotBox(vm, Modifier.fillMaxSize(), fullScreen = true)

        vm.playerError?.let { PlayErrorPanel(vm, it, okTaken = nextUp != null, Modifier.align(Alignment.Center)) }

        // Jan 1, 2027: the picture stands still on purpose, so it says why.
        if (vm.titleArrivingSlowly && vm.vodPlaying != null && vm.playerError == null) Text(
            "This video is arriving slowly. Loading more before it plays on…",
            color = C.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Center).testTag("arriving-slowly")
                .clip(RoundedCornerShape(14.dp)).background(C.Surface2.copy(alpha = 0.96f)).padding(horizontal = 22.dp, vertical = 14.dp),
        )

        vm.osd?.let {
            Text(
                it, color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 20.dp)
                    .clip(RoundedCornerShape(20.dp)).background(C.Surface2.copy(alpha = 0.95f)).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // Movies and episodes: the bar hides 3 s after the last button press, unless the viewer paused.
        if (vm.avPanel) AvPanel(vm)
        else if (showInfo || ((vm.vodPlaying != null || vm.liveRewind.behind) && vm.paused)) {
            if (vm.vodPlaying != null) VodBar(vm, Modifier.align(Alignment.BottomCenter)) else InfoBar(vm, Modifier.align(Alignment.BottomCenter))
        }
        nextUp?.takeIf { !vm.avPanel }?.let { e ->
            Column(
                Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 28.dp).testTag("next-episode")
                    .clip(RoundedCornerShape(12.dp)).background(C.Surface2.copy(alpha = 0.96f)).border(2.dp, C.Accent, RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Text("▶  Next episode", color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("S${e.season} E${e.number} · ${e.title}", color = C.Soft, fontSize = 13.sp, maxLines = 1)
                Text(if (episodeEnded) "Press OK" else "Press OK · Back to hide", color = C.Accent, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun VodBar(vm: AppViewModel, modifier: Modifier) {
    val item = vm.vodPlaying ?: return
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    LaunchedEffect(item.key) {
        while (true) {
            pos = vm.player.currentPosition
            dur = vm.player.duration.coerceAtLeast(0L)
            delay(500)
        }
    }
    fun t(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    Column(modifier.fillMaxWidth().background(C.Rail.copy(alpha = 0.96f)).padding(horizontal = 28.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(item.name, size = 20.sp, color = C.Text, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            ProfileChip(vm)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(t(pos), size = 12.sp)
            Spacer(Modifier.width(10.dp))
            androidx.compose.material3.LinearProgressIndicator(
                progress = { if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = C.Accent, trackColor = C.Line, drawStopIndicator = {},
            )
            Spacer(Modifier.width(10.dp))
            Label(if (dur > 0) t(dur) else "--:--", size = 12.sp)
        }
        Label((if (vm.playerError != null) "Stopped · " else if (vm.paused) "Paused · " else if (!vm.playing) "Loading… · " else "") + "OK: play/pause · ◀ back 10s · ▶ forward 30s · ${MenuKey.short}: picture & sound · Back: exit", size = 12.sp)
    }
}

@Composable
private fun InfoBar(vm: AppViewModel, modifier: Modifier) {
    val c = vm.channel(vm.currentKey) ?: return
    val (now, next) = vm.nowNext(c)
    Row(
        modifier.fillMaxWidth().background(C.Rail.copy(alpha = 0.96f)).padding(horizontal = 28.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        ChannelBadge(vm.channelName(c), c.logo, 52.dp)
        Column(Modifier.weight(1f)) {
            Row {
                Label(listOf(vm.channelName(c) + if (vm.isFavorite(c.key)) "  ★" else "", vm.playlistName(c)).filter { it.isNotBlank() }.joinToString(" · "), size = 13.sp)
                Label("  ·  ${vm.contextLabel()}", size = 13.sp, color = C.Accent)
                vm.recordings.active?.takeIf { it.plan.channelKey == c.key }?.let { a ->
                    Label("  ·  " + if (a.trouble != null) "Not recording: ${a.trouble}" else if (a.plan.open) "● REC" else "● REC until ${vm.fmtTime(a.until)}", size = 13.sp, color = C.Live, weight = FontWeight.Bold, modifier = Modifier.testTag("rec-mark"))
                }
            }
            Label(now?.title ?: "No guide information", size = 20.sp, color = C.Text, weight = FontWeight.Bold)
            vm.lastLive?.let { l -> vm.channel(l.key)?.let { lc -> Label("▶ Last channel: " + vm.channelName(lc), size = 12.sp, color = C.Accent) } }
            if (vm.liveRewind.behind) LiveRewindBar(vm.liveRewind, vm.paused)
            else if (now != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("${vm.fmtTime(now.start)} – ${vm.fmtTime(now.end)}", size = 12.sp)
                    Spacer(Modifier.width(10.dp))
                    ProgressBar(now, vm.now, Modifier.weight(1f))
                }
            }
        }
        if (next != null) {
            Column(Modifier.width(200.dp)) {
                SectionTitle("Up next")
                Label(next.title, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                Label(vm.fmtTime(next.start), size = 12.sp)
            }
        }
        val wx = vm.weatherLine()
        if (vm.prefs.showClock || wx != null || vm.profiles.multiple) {
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(170.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ProfileChip(vm)
                if (vm.prefs.showClock) {
                    Text(vm.fmtTime(vm.now), color = C.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Label(vm.fmtDate(vm.now), size = 12.sp)
                }
                if (wx != null) Label(wx, size = 13.sp, color = C.Soft, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
