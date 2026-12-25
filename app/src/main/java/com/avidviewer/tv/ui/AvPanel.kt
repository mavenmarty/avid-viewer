package com.avidviewer.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.Av
import com.avidviewer.tv.data.AvTrack
import com.avidviewer.tv.data.CaptionStyle
import com.avidviewer.tv.data.ScreenFormat

/**
 * Full screen › Menu: picture & sound for what's playing. Left/Right (or OK) change a row's value;
 * changes are saved for this channel (or title) or for all channels, as "Save changes for" says.
 * Caption style is the same everywhere.
 */
@Composable
fun BoxScope.AvPanel(vm: AppViewModel) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusWhenReady(vm, frames = 30) { runCatching { first.requestFocus() }.isSuccess } }
    val live = vm.vodPlaying == null
    val key = vm.avKey()
    val choice = vm.avFor(key)
    val style = vm.prefs.captionStyle
    val what = vm.vodPlaying?.let { if (it.kind == "episode") "this series" else "this movie" } ?: "this channel"
    Column(
        Modifier.align(Alignment.CenterEnd).width(430.dp).fillMaxHeight()
            .background(C.Rail.copy(alpha = 0.95f)).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Label("Picture & sound", size = 20.sp, color = C.Text, weight = FontWeight.Bold)
        val name = vm.vodPlaying?.name ?: vm.channel(vm.currentKey)?.let { vm.channelName(it) } ?: ""
        Label(name + "  ·  " + (if (vm.prefs.avForAll) "changes apply to all channels" else "changes are saved for $what"), size = 12.sp)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Dec 25, 2026: record what's on; first, and the row that opens highlighted stays Screen format.
            if (live && vm.recordingShown) {
                val c = vm.channel(vm.currentKey)
                val going = vm.recordings.active?.plan?.takeIf { it.channelKey == vm.currentKey }
                val on = c?.let { vm.nowNext(it).first }
                if (going != null) PanelButton("record-stop", "■  Stop recording") { vm.avPanel = false; vm.recordings.remove(going) }
                else if (c != null) {
                    if (on != null) PanelButton("record", "●  Record “${on.title}”") { vm.avPanel = false; vm.recordShow(c, on) }
                    if (on != null && vm.canRecordEvery(c) && vm.recordings.series.none { it.isFor(c.key, on.title) }) PanelButton("record-every", "●  Record every new episode") { vm.avPanel = false; vm.askRecord(c.key, on, every = true) }
                    PanelButton("record-open", "●  Record until I stop it") { vm.avPanel = false; vm.recordOpen() }
                }
            }
            val format = ScreenFormat.of(choice.format) ?: ScreenFormat.AUTO
            ChoiceRow("format", "Screen format", ScreenFormat.entries, format, { it.label }, Modifier.focusRequester(first)) { vm.setScreenFormat(it) }

            val audio: List<AvTrack?> = listOf(null) + vm.audioTracks
            val audioNow = if (choice.audio == null) null else vm.currentAudio()
            ChoiceRow(
                "audio", "Audio track", audio, audioNow,
                { t -> t?.let { Av.describe(it, vm.audioTracks) } ?: ("Automatic" + (vm.audioTracks.firstOrNull { it.selected }?.let { " (" + Av.describe(it, vm.audioTracks) + ")" } ?: "")) },
                hint = when (vm.audioTracks.size) { 0 -> "Audio tracks show here once it's playing"; 1 -> "Only one audio track here"; else -> "${vm.audioTracks.size} audio tracks, incl. secondary audio (SAP) when the channel sends it" },
            ) { vm.setAudioTrack(it) }

            // Dec 17, 2026 (owner, one provider's channels: sound 20-25 s ahead): only on a stream whose sound was
            // stamped far from its picture and lined up by the app; saved for the playlist.
            if (vm.soundRetimed || vm.soundDelayNow != 0L) {
                val steps = (-120..120).map { it * 500L }
                ChoiceRow(
                    "sound-timing", "Sound timing", steps, steps.minBy { kotlin.math.abs(it - vm.soundDelayNow) },
                    { ms -> when { ms == 0L -> "As lined up"; ms > 0 -> "Sound %.1f s later".format(ms / 1000.0); else -> "Sound %.1f s earlier".format(-ms / 1000.0) } },
                    hint = "This channel's sound came stamped far from its picture. If they don't match, move the sound; it's kept for this channel.",
                ) { vm.setSoundDelay(it) }
            }

            // With no caption tracks found yet, "On" still means: show them when they appear.
            val cc: List<AvTrack?> = listOf(null) + vm.captionTracks.ifEmpty { listOf(vm.anyCaptions) }
            val ccNow = if (choice.captions == true && vm.captionTracks.isEmpty()) vm.anyCaptions else vm.currentCaptions()
            ChoiceRow(
                "captions", "Closed captions", cc, ccNow,
                { t -> when { t == null -> "Off"; t === vm.anyCaptions -> "On (when available)"; else -> Av.describe(t, vm.captionTracks) } },
                hint = if (vm.captionTracks.isEmpty()) "No captions found yet on what's playing" else null,
            ) { vm.setCaptions(it) }

            SectionTitle("Caption style (everywhere)", Modifier.padding(top = 6.dp))
            ChoiceRow("cc-size", "Text size", CaptionStyle.SIZES, CaptionStyle.SIZES.first { it.first == style.size }, { it.second }) { vm.setCaptionStyle(style.copy(size = it.first)) }
            ChoiceRow("cc-background", "Background", CaptionStyle.BACKGROUNDS, CaptionStyle.BACKGROUNDS.first { it.first == style.background }, { it.second }) { vm.setCaptionStyle(style.copy(background = it.first)) }
            ChoiceRow("cc-position", "Position", CaptionStyle.POSITIONS, CaptionStyle.POSITIONS.first { it.first == style.position }, { it.second }) { vm.setCaptionStyle(style.copy(position = it.first)) }

            SectionTitle("Remember", Modifier.padding(top = 6.dp))
            ChoiceRow("scope", "Save changes for", listOf(false, true), vm.prefs.avForAll, { if (it) "All channels" else what.replaceFirstChar { c -> c.uppercase() } + " only" }) { vm.setAvForAll(it) }
            if (vm.hasOwnAv(key)) {
                PanelButton("reset", "Use the settings for all channels here") { runCatching { first.requestFocus() }; vm.resetAvForChannel() }
            }
            if (live) PanelButton("add-to-list", "＋  Add to List…") { vm.avPanel = false; vm.listPickerKey = vm.currentKey }

            // Stream info (1.5.0): what the TV is getting right now, to tell a slow network or provider from the TV.
            SectionTitle("Stream info", Modifier.padding(top = 6.dp))
            val st = vm.playback.stats
            InfoLine("Video", st.video.ifBlank { "Not known yet" })
            InfoLine("Download speed", if (st.downloadKbps > 0) PlaybackMonitor.mbps(st.downloadKbps) + (if (st.streamKbps > 0) "  (stream needs ${PlaybackMonitor.mbps(st.streamKbps)})" else "") else "Measuring…")
            InfoLine("Buffered ahead", "${st.bufferedMs / 1000} s")
            InfoLine("Freezes here", if (st.freezes == 0) "None so far" else "${st.freezes}" + (if (st.longestFreezeS > 0) " · longest ${st.longestFreezeS} s" else ""))
            InfoLine("Dropped frames", "${st.droppedFrames}")
            st.lastProblem?.let { Label(it, size = 12.sp, color = C.Soft, lines = 4, modifier = Modifier.testTag("stream-last-problem")) }
            PanelButton("send-playback-log", if (vm.playbackLogBusy) "Sending…" else "Send playback log to avidviewer.app") { vm.sendPlaybackLog() }
            vm.playbackLogStatus?.let { Label(it, size = 12.sp, color = C.Accent, lines = 2) }
        }
        Label("◀ ▶ change  ·  Back close", size = 12.sp)
    }
}

/** A setting with a few values: Left/Right step through them, OK goes to the next one. */
@Composable
private fun <T> ChoiceRow(
    id: String,
    label: String,
    values: List<T>,
    current: T,
    text: (T) -> String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    onChange: (T) -> Unit,
) {
    val i = values.indexOf(current).coerceAtLeast(0)
    fun go(d: Int) { if (values.size > 1) onChange(values[(i + d + values.size) % values.size]) }
    Focusable(
        modifier = modifier.fillMaxWidth().testTag("av-$id").onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.key) {
                Key.DirectionLeft -> { go(-1); true }
                Key.DirectionRight -> { go(1); true }
                else -> false
            }
        },
        color = C.Surface, focusedColor = C.FocusRaised,
        onClick = { go(1) },
    ) { focused ->
        Column(Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(label, size = 13.sp, color = C.Soft, modifier = Modifier.weight(1f))
                if (values.size > 1) Label("${i + 1} of ${values.size}", size = 11.sp)
            }
            Label((if (focused && values.size > 1) "◀  " else "") + text(current) + (if (focused && values.size > 1) "  ▶" else ""), size = 15.sp, color = C.Text, weight = FontWeight.SemiBold)
            if (focused && hint != null) Label(hint, size = 11.sp)
        }
    }
}

@Composable
private fun PanelButton(id: String, text: String, onClick: () -> Unit) {
    Focusable(Modifier.fillMaxWidth().height(44.dp).testTag("av-$id"), color = C.Surface2, focusedColor = C.FocusRaised, onClick = onClick) {
        Box(Modifier.padding(horizontal = 12.dp)) { Label(text, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold) }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(label, size = 13.sp, color = C.Muted, modifier = Modifier.width(130.dp))
        Label(value, size = 13.sp, color = C.Text, lines = 2, modifier = Modifier.testTag("stream-" + label.lowercase().replace(' ', '-')))
    }
}
