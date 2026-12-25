package com.avidviewer.tv.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C as MediaC
import androidx.media3.common.MediaItem
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import com.avidviewer.tv.data.Channel
import com.avidviewer.tv.data.DeviceClass
import com.avidviewer.tv.data.DriveTest
import com.avidviewer.tv.data.Planned
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.Program
import com.avidviewer.tv.data.Recorder
import com.avidviewer.tv.data.Recording
import com.avidviewer.tv.data.RecordingPlace
import com.avidviewer.tv.data.SeriesPlan
import com.avidviewer.tv.data.SeriesRule
import com.avidviewer.tv.data.VodItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/** The category list's entry for recordings (never a provider's category). */
const val REC_KEY = "\u2605recordings"

/**
 * Recording shows, as the screens see it (Dec 25, 2026, owner). The work is [Recorder]'s, which goes on without any screen;
 * this holds the choices in Settings › Playback, the list, and what's played from it. Off until switched on.
 */
class Recordings(private val context: Context, private val scope: CoroutineScope, private val log: () -> PlaybackLog, private val say: (String) -> Unit) {
    private val saved = context.getSharedPreferences("recordings", Context.MODE_PRIVATE)
    val recorder = Recorder.get(context)
    val possible = DeviceClass.canRecord(context)
    var on by mutableStateOf(possible && saved.getBoolean("on", false)); private set
    var onShare by mutableStateOf(RecordingPlace.onShare(context)); private set
    var earlyMin by mutableIntStateOf(saved.getInt("early", 1)); private set
    var lateMin by mutableIntStateOf(saved.getInt("late", 5)); private set

    var active by mutableStateOf(recorder.active); private set
    var planned by mutableStateOf(recorder.planned); private set
    var missed by mutableStateOf(recorder.missed); private set
    /** Shows whose new episodes are all recorded, and the episodes of them that can't be. */
    var series by mutableStateOf(recorder.series); private set
    var skipped by mutableStateOf(recorder.skipped); private set
    /** When the guide is looked through for new episodes next (the device's running time); 0: now. At first, once the start is over. */
    @Volatile var planAt = android.os.SystemClock.elapsedRealtime() + 20_000L
    /** What's on the drive or share; null until it was read. */
    var list by mutableStateOf<List<Recording>?>(null); private set
    /** Why the list can't be read, the end of a sentence. */
    var problem by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var freeGb by mutableStateOf<Long?>(null); private set
    var check by mutableStateOf<String?>(null); private set

    /** The recording needs a stream the viewer is using: which one ([Planned.id]). */
    var needsStream by mutableStateOf<Planned?>(null); private set
    private var asked: String? = null
    /** The viewer wants a channel, and the provider's stream is taken by this recording. */
    var takesStream by mutableStateOf<Planned?>(null)

    /** On the row of the list to highlight when it's opened or come back to. */
    var focusId: String? = null
    var focusTick by mutableIntStateOf(0)

    init {
        recorder.onChange = { scope.launch(Dispatchers.Main) { changed() } }
        recorder.onNote = { scope.launch(Dispatchers.Main) { log().add(PlaybackLog.DEVICE, "", "Recording: $it.") } }
        // Set while the app was closed, or cut off by it: goes on now. (Android also calls the app at the set time.)
        if (recorder.planned.isNotEmpty()) recorder.fire()
    }

    private fun changed() {
        val was = active
        active = recorder.active; planned = recorder.planned; missed = recorder.missed; series = recorder.series; skipped = recorder.skipped
        val a = active
        if (a == null) { needsStream = null; takesStream = null }
        else {
            if (a.trouble != null && a.trouble != was?.trouble && !a.inUse) say("Not recording right now: ${a.trouble}.")
            if (a.inUse && asked != a.plan.id && usesSameStream(a.plan)) { asked = a.plan.id; needsStream = a.plan }
            if (!a.inUse) needsStream = null
        }
        // An episode that failed may be on again later.
        if (was != null && was.plan.id != a?.plan?.id) { load(); planAt = 0L }
    }
    /** Whether the viewer is watching something else from the playlist [Planned] needs. */
    var usesSameStream: (Planned) -> Boolean = { false }
    fun keepWatching() { needsStream = null }

    // ---- settings ----
    fun turn(v: Boolean) { if (!possible) return; on = v; saved.edit().putBoolean("on", v).apply(); note("turned " + if (v) "on" else "off"); if (v) tryPlace() }
    fun saveTo(share: Boolean) { onShare = share; saved.edit().putString("where", if (share) "share" else "usb").commit(); list = null; note("saving to " + if (share) "the network share" else "the USB drive"); tryPlace() }
    fun startEarly(min: Int) { earlyMin = min; saved.edit().putInt("early", min).apply() }
    fun endLate(min: Int) { lateMin = min; saved.edit().putInt("late", min).apply() }
    fun tryPlace() {
        if (busy) return
        busy = true; check = "Checking…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { RecordingPlace.current(context).let { p -> try { p.what to p.freeBytes() } finally { p.release() } } } }
            busy = false
            r.onSuccess { (_, free) -> freeGb = if (free < 0) null else free shr 30 }
            check = r.fold({ (what, free) -> "Ready: $what" + if (free < 0) "." else " has ${free shr 30} GB free, about ${free / HD_BYTES_AN_HOUR} hours of HD." }, { "Can't save there: ${DriveTest.why(it)}." })
        }
    }

    // ---- recording ----
    fun isSet(key: String, p: Program): Planned? = planned.firstOrNull { it.isFor(key, p.start) }
    fun isRecording(key: String?): Boolean = key != null && active?.plan?.channelKey == key

    /** Records [p] of [c]: from now when it's on, else at its time. */
    fun record(c: Channel, name: String, address: String, pid: String, p: Program, early: Int = earlyMin, late: Int = lateMin) {
        val now = System.currentTimeMillis()
        val on = p.start <= now
        begin(Planned(java.util.UUID.randomUUID().toString().take(12), c.key, name, address, p.title, p.subtitle, p.start, p.end,
            if (on) 0L else early * 60_000L, late * 60_000L, askedAt = now, playlistId = pid), if (on) "Recording “${p.title}”." else "“${p.title}” is set to record.")
    }

    /** Records [c] until it's stopped, [OPEN_MAX_MS] at most, or until the next show that's set. */
    fun recordOpen(c: Channel, name: String, address: String, pid: String, title: String) {
        val now = System.currentTimeMillis()
        val next = planned.filter { it.airStart > now }.minOfOrNull { it.from }?.takeIf { it > now + 60_000 }
        val end = minOf(now + OPEN_MAX_MS, next ?: Long.MAX_VALUE)
        begin(Planned(java.util.UUID.randomUUID().toString().take(12), c.key, name, address, title, null, now, end, open = true, askedAt = now, playlistId = pid),
            "Recording until you stop it" + if (next != null) ", or until the next show that's set." else ".")
    }

    private fun begin(p: Planned, done: String) {
        val other = recorder.clash(p)
        if (other != null) { say("“${other.title}” is set to record at that time. One show can be recorded at a time."); return }
        val gives = recorder.displaced(p)
        if (!recorder.set(p)) return
        planned = recorder.planned; active = recorder.active; planAt = 0L
        say(done + (gives?.let { " “${it.title}” is at the same time: a later airing is recorded if there is one." } ?: ""))
        // Told now rather than at the show's time that there's nowhere to save it.
        if (p.from > System.currentTimeMillis()) scope.launch {
            withContext(Dispatchers.IO) { runCatching { RecordingPlace.current(context).let { try { it.freeBytes() } finally { it.release() } } } }
                .onFailure { say("Set to record, but the app can't save it yet: ${DriveTest.why(it)}.") }
        }
    }

    fun recordEvery(rule: SeriesRule) {
        recorder.addSeries(rule); series = recorder.series
        say("Every new episode of “${rule.title}” will be recorded.")
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { RecordingPlace.current(context).let { try { it.freeBytes() } finally { it.release() } } } }
                .onFailure { say("Set to record, but the app can't save it yet: ${DriveTest.why(it)}.") }
        }
    }
    fun stopEvery(rule: SeriesRule) { recorder.removeSeries(rule.id); series = recorder.series; planned = recorder.planned; skipped = recorder.skipped; planAt = 0L; note("every new episode of a show was turned off"); say("New episodes of “${rule.title}” won't be recorded any more. Recorded ones are kept.") }
    /** The episode that gave way, by hand after all: the other one gives way when it's planned the same way. */
    fun recordSkipped(s: SeriesPlan.Skipped) = begin(s.plan.copy(id = java.util.UUID.randomUUID().toString().take(12), series = "", askedAt = System.currentTimeMillis()), "“${s.plan.title}” is set to record.")
    internal fun noteSeries(text: String) = note("every new episode of a show was set: $text")

    /** Stops [p], or takes it off the list. */
    fun remove(p: Planned) { val going = active?.plan?.id == p.id; recorder.remove(p.id); if (!going) { planned = recorder.planned; missed = recorder.missed; planAt = 0L }; say(if (going) "Recording stopped. What was saved is kept." else "“${p.title}” won't be recorded.") }

    // ---- the list ----
    private var tvs by mutableStateOf<Map<String, String>>(emptyMap())
    /** The name of the TV that recorded it, on a network share only (Dec 25, 2026, owner): a USB drive has just the one. */
    fun madeBy(r: Recording): String? = if (onShare) tvs[r.by] else null
    fun load() {
        if (!on) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { recorder.list() } }
            r.onSuccess { list = it; tvs = recorder.tvs; problem = null }.onFailure { problem = DriveTest.why(it) }
        }
    }
    fun delete(r: Recording) {
        if (busy) return
        busy = true
        val i = list.orEmpty().indexOfFirst { it.id == r.id }
        scope.launch {
            val done = withContext(Dispatchers.IO) { runCatching { recorder.delete(r) } }
            busy = false
            done.onSuccess {
                list = list?.filter { it.id != r.id }
                saved.edit().apply { saved.all.keys.filter { it.startsWith("place:") && it.endsWith(":" + r.id) }.forEach(::remove) }.apply()
                focusId = list.orEmpty().let { it.getOrNull(i) ?: it.lastOrNull() }?.id; focusTick++
            }.onFailure { say("It couldn't be deleted: ${DriveTest.why(it)}.") }
        }
    }

    // ---- where each profile is in a recording: this TV only ----
    private var places by mutableIntStateOf(0)
    /** 0: not started; -1: watched to the end. */
    fun placeOf(profile: String, id: String): Long { places; return saved.getLong("place:$profile:$id", 0L) }
    fun keepPlace(profile: String, id: String, pos: Long, dur: Long) {
        val to = when { dur > 0 && pos >= dur * 0.95 -> -1L; pos > 60_000 -> pos; else -> return }
        saved.edit().putLong("place:$profile:$id", to).apply(); places++
    }

    // ---- playing one ----
    private var playing: Recording? = null
    private var from: RecordingPlace? = null
    fun item(r: Recording): VodItem { playing = r; return VodItem("rec:" + r.id, "", KIND, r.title + (r.subtitle?.let { " · " + it.lineSequence().first() } ?: ""), null, "$SCHEME:///" + r.id) }
    /** The connection for playing, once nothing recorded is on screen any more. */
    fun donePlaying() { val p = synchronized(this) { from.also { from = null } } ?: return; scope.launch(Dispatchers.IO) { runCatching { p.release() } } }
    private fun place(): RecordingPlace = synchronized(this) { from ?: RecordingPlace.current(context).also { from = it } }

    /** The recording's files, one after the other as one title. */
    fun source(item: MediaItem, extractors: ExtractorsFactory): MediaSource {
        val r = playing
        val parts = r?.parts.orEmpty().filter { it.bytes > 0 && it.ms > 0 }
        val files = ProgressiveMediaSource.Factory({ Files(parts).also { it.addTransferListener(PlaybackMonitor.transfer) } }, extractors)
        fun uri(i: Int) = Uri.parse("$SCHEME:///${r?.id}/$i")
        if (parts.size < 2) return files.createMediaSource(item.buildUpon().setUri(uri(0)).build())
        return ConcatenatingMediaSource2.Builder().setMediaItem(item).apply {
            parts.forEachIndexed { i, p -> add(files.createMediaSource(MediaItem.fromUri(uri(i))), p.ms) }
        }.build()
    }

    private inner class Files(private val parts: List<Recording.Part>) : BaseDataSource(false) {
        private var stream: InputStream? = null
        private var uri: Uri? = null
        private var left = 0L
        private var began = false
        override fun open(s: DataSpec): Long {
            transferInitializing(s)
            uri = s.uri
            val p = s.uri.lastPathSegment?.toIntOrNull()?.let(parts::getOrNull) ?: throw IOException("no such recording")
            left = if (s.length != MediaC.LENGTH_UNSET.toLong()) s.length else p.bytes - s.position
            if (left < 0) throw IOException("past the end")
            stream = try { place().open(p.file, s.position) } catch (e: IOException) { throw e } catch (e: RuntimeException) { throw IOException(e) }
            began = true; transferStarted(s)
            return left
        }
        override fun read(b: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0L) return MediaC.RESULT_END_OF_INPUT
            val n = try { stream!!.read(b, offset, minOf(length.toLong(), left).toInt()) } catch (e: IOException) { throw e } catch (e: RuntimeException) { throw IOException(e) }
            if (n < 0) return MediaC.RESULT_END_OF_INPUT
            left -= n; bytesTransferred(n)
            return n
        }
        override fun getUri(): Uri? = uri
        override fun close() { uri = null; try { runCatching { stream?.close() } } finally { stream = null; if (began) { began = false; transferEnded() } } }
    }

    private fun note(text: String) { log().add(PlaybackLog.DEVICE, "", "Recording: $text.") }

    companion object {
        const val KIND = "recording"
        const val SCHEME = "avid-rec"
        /** About 4.6 Mb/s, a usual HD channel. */
        const val HD_BYTES_AN_HOUR = 2_070_000_000L
        const val OPEN_MAX_MS = 6 * 60 * 60_000L
    }
}

private fun menuPress() = if (MenuKey.hasMenu) "press Menu or hold OK" else "hold OK"
private fun size(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"
private fun length(ms: Long): String { val m = (ms + 30_000) / 60_000; return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min" }

/** "New", "14 min left", or what's wrong with it. */
fun recordingNote(vm: AppViewModel, r: Recording): String {
    val at = vm.recordings.placeOf(vm.profile.id, r.id)
    return when {
        r.state == Recording.RECORDING -> "● Recording now"
        r.state == Recording.FAILED -> "Not recorded: ${r.why}"
        else -> listOfNotNull(
            when { at < 0 -> "✓ Watched"; at > 0 -> length((r.ms - at).coerceAtLeast(60_000)) + " left"; else -> "New" },
            if (r.state == Recording.CUT) "part is missing: ${r.why}" else null).joinToString(" · ")
    }
}

/** Live TV › Recordings: what's set to record, and what's recorded, newest first. */
@Composable
fun RecordingsScreen(vm: AppViewModel) {
    val r = vm.recordings
    LaunchedEffect(Unit) { r.load(); r.tryPlace() }
    var menuFor by remember { mutableStateOf<Recording?>(null) }
    var planFor by remember { mutableStateOf<Planned?>(null) }
    var skipFor by remember { mutableStateOf<SeriesPlan.Skipped?>(null) }
    var seriesFor by remember { mutableStateOf<SeriesRule?>(null) }
    val list = r.list.orEmpty().filter { x -> r.active?.plan?.id != x.id || x.playable }
    val state = rememberLazyListState()
    val requesters = remember { HashMap<String, FocusRequester>() }
    fun fr(id: String) = requesters.getOrPut(id) { FocusRequester() }
    var focused by remember { mutableStateOf<String?>(null) }
    // Of the new episodes the next three only, so the recorded shows aren't a long way down; the show's row says how many are set.
    val soon = r.planned.filter { it.series.isNotEmpty() && it.id != r.active?.plan?.id }.take(3).map { it.id }.toSet()
    val set = r.planned.filter { it.series.isEmpty() || it.id in soon || it.id == r.active?.plan?.id }
    val keys = set.map { it.id } + r.skipped.map { "skip:" + it.plan.id } + r.missed.map { "missed:" + it.id } + r.series.map { "series:" + it.id } + list.map { "rec:" + it.id }
    val now = remember { arrayOf(keys) }.also { it[0] = keys }
    // The row come back to, else the first one; the button when there's nothing yet. The list is read in the background,
    // so a row that comes later still gets it, unless the viewer has moved.
    val opened = remember { android.os.SystemClock.uptimeMillis() }
    LaunchedEffect(r.focusTick, r.list == null, keys.firstOrNull()) {
        val want = r.focusId?.let { "rec:$it" }?.takeIf { it in keys } ?: keys.firstOrNull()?.takeIf { focused == null || focused == BACK && vm.lastKeyAt < opened } ?: BACK.takeIf { focused == null } ?: return@LaunchedEffect
        val i = keys.indexOf(want)
        if (i > 3) state.scrollToItem(i + if (want.startsWith("rec:") && r.series.isNotEmpty()) 1 else 0)
        focusWhenReady(vm, isFocused = { focused == want }) { runCatching { fr(want).requestFocus() }.isSuccess }
        if (r.focusId != null && want != BACK) r.focusId = null
    }
    fun row(key: String) = Modifier.focusRequester(fr(key)).onFocusChanged { if (it.isFocused) focused = key else if (focused == key && key in now[0]) focused = null }

    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TvButton("‹ Live TV", modifier = row(BACK).testTag("recordings-back")) { vm.closeRecordings() }
            Label("Recordings", size = 26.sp, color = C.Text, weight = FontWeight.Bold)
            Label((if (r.onShare) "on your network share" else "on your USB drive") + (r.freeGb?.let { " · $it GB free, about ${(it shl 30) / Recordings.HD_BYTES_AN_HOUR} hours of HD" } ?: ""), size = 13.sp, color = C.Soft)
        }
        r.problem?.let { Label("The recordings can't be reached: $it.", size = 14.sp, color = C.Accent, lines = 2, modifier = Modifier.testTag("recordings-problem")) }
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.testTag("recordings-list")) {
            if (set.isNotEmpty() || r.skipped.isNotEmpty() || r.missed.isNotEmpty()) item(key = "t1") { SectionTitle("Set to record", Modifier.padding(top = 4.dp)) }
            items(set.size, key = { set[it].id }) { i ->
                val p = set[i]
                val going = r.active?.takeIf { it.plan.id == p.id }
                RecRow(row(p.id), p.title + episodeName(p.subtitle), listOfNotNull(p.channel, if (going != null) (if (p.open) "until you stop it" else "until ${vm.fmtTime(going.until)}") else "${vm.dayLabel(p.airStart)} ${vm.fmtTime(p.airStart)} – ${vm.fmtTime(p.airEnd)}").joinToString(" · "),
                    if (going == null) (if (p.series.isEmpty()) "Set" else "Set · every new episode") else if (going.trouble != null) "Not recording right now: ${going.trouble}" else "● Recording · ${length(going.ms)} · ${size(going.bytes)}", going != null, onMenu = { planFor = p }) { planFor = p }
            }
            items(r.skipped.size, key = { "skip:" + r.skipped[it].plan.id }) { i ->
                val s = r.skipped[i]
                RecRow(row("skip:" + s.plan.id), s.plan.title + episodeName(s.plan.subtitle), "${s.plan.channel} · ${vm.dayLabel(s.plan.airStart)} ${vm.fmtTime(s.plan.airStart)}", "Won't be recorded: “${s.by}” is at the same time", false, onMenu = { skipFor = s }) { skipFor = s }
            }
            items(r.missed.size, key = { "missed:" + r.missed[it].id }) { i ->
                val p = r.missed[i]
                RecRow(row("missed:" + p.id), p.title, "${p.channel} · ${vm.dayLabel(p.airStart)} ${vm.fmtTime(p.airStart)}", "Not recorded", false, onMenu = { r.remove(p) }) { r.remove(p) }
            }
            if (r.series.isNotEmpty()) item(key = "t3") { SectionTitle("Every new episode", Modifier.padding(top = 10.dp)) }
            items(r.series.size, key = { "series:" + r.series[it].id }) { i ->
                val s = r.series[i]
                val mine = r.planned.filter { it.series == s.id }
                val next = mine.firstOrNull()
                RecRow(row("series:" + s.id), s.title, s.channel, if (next != null) "Next: ${vm.dayLabel(next.airStart)} ${vm.fmtTime(next.airStart)}" + (if (mine.size > 1) " · ${mine.size} episodes set" else "") else "No new episode in the guide yet", false, onMenu = { seriesFor = s }) { seriesFor = s }
            }
            item(key = "t2") { SectionTitle("Recorded", Modifier.padding(top = 10.dp)) }
            if (r.list == null && r.problem == null) item(key = "wait") { Label("Reading the list…", size = 14.sp, color = C.Soft) }
            else if (list.isEmpty() && r.problem == null) item(key = "none") {
                Label("Nothing recorded yet. In the TV guide, ${menuPress()} on a show and choose Record, or do the same while watching a channel.", size = 14.sp, color = C.Soft, lines = 3)
            }
            items(list.size, key = { "rec:" + list[it].id }) { i ->
                val x = list[i]
                RecRow(row("rec:" + x.id), x.title + (x.subtitle?.let { " · " + it.lineSequence().first() } ?: ""),
                    listOfNotNull(x.channel, vm.fmtDate(x.airStart), if (x.playable) length(x.ms) else null, if (x.playable) size(x.bytes) else null, r.madeBy(x)?.let { "recorded on $it" }).joinToString(" · "),
                    recordingNote(vm, x), x.state == Recording.RECORDING, onMenu = { menuFor = x }) { if (x.playable) vm.playRecording(x) else menuFor = x }
            }
        }
    }
    menuFor?.let { x -> RecordingMenu(vm, x) { menuFor = null } }
    skipFor?.let { s ->
        AlertDialog(onDismissRequest = { skipFor = null }, containerColor = C.Surface, title = { Text(s.plan.title, color = C.Text, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("“${s.by}” is recorded at the same time, and one show can be recorded at a time. The guide has no later airing of this episode yet.", size = 13.sp, color = C.Soft, lines = 3)
                OptionRow("●  Record this one instead", Modifier.testTag("skip-instead")) { skipFor = null; r.recordSkipped(s) }
            } },
            confirmButton = { TvButton("Close", primary = true) { skipFor = null } })
    }
    seriesFor?.let { s ->
        AlertDialog(onDismissRequest = { seriesFor = null }, containerColor = C.Surface, title = { Text(s.title, color = C.Text, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val set = r.planned.filter { it.series == s.id }
                Label(s.channel + " · " + (if (set.isEmpty()) "no new episode in the guide yet" else "${set.size} episode${if (set.size == 1) "" else "s"} set in the coming days"), size = 13.sp, color = C.Soft, lines = 2)
                OptionRow("✕  Stop recording every new episode", Modifier.testTag("series-stop")) { seriesFor = null; r.stopEvery(s) }
            } },
            confirmButton = { TvButton("Close", primary = true) { seriesFor = null } })
    }
    planFor?.let { p ->
        val going = r.active?.plan?.id == p.id
        AlertDialog(onDismissRequest = { planFor = null }, containerColor = C.Surface, title = { Text(p.title, color = C.Text, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(p.channel, size = 13.sp, color = C.Soft)
                if (going) OptionRow("▶  Watch the channel") { planFor = null; vm.watchRecording(p) }
                OptionRow(if (going) "■  Stop recording" else "✕  Don't record this show", Modifier.testTag("plan-remove")) { planFor = null; r.remove(p) }
                r.series.firstOrNull { it.id == p.series }?.let { s -> OptionRow("✕  Stop recording every new episode", Modifier.testTag("plan-series-stop")) { planFor = null; r.stopEvery(s) } }
            } },
            confirmButton = { TvButton("Close", primary = true) { planFor = null } })
    }
}

private const val BACK = "back"
private fun episodeName(s: String?) = s?.lineSequence()?.first()?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""

@Composable
private fun RecRow(modifier: Modifier, title: String, about: String, note: String, going: Boolean, onMenu: () -> Unit, onClick: () -> Unit) {
    Focusable(modifier.fillMaxWidth().height(58.dp).testTag("rec-row"), color = C.Surface, onMenu = onMenu, onClick = onClick) {
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Label(title, size = 15.sp, color = C.Text, weight = FontWeight.SemiBold)
            Label(about, size = 12.sp, color = C.Soft)
        }
        Label(note, size = 13.sp, color = if (going) C.Live else C.Accent, lines = 2, modifier = Modifier.width(300.dp).padding(end = 14.dp))
    }
}

/** Menu on a recording: from the beginning, delete. */
@Composable
fun RecordingMenu(vm: AppViewModel, x: Recording, close: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    val r = vm.recordings
    val going = r.active?.plan?.takeIf { it.id == x.id }
    val keep = remember { FocusRequester() }
    AlertDialog(onDismissRequest = close, containerColor = C.Surface,
        title = { Text(if (sure) "Delete “${x.title}”?" else x.title, color = C.Text, fontWeight = FontWeight.Bold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sure) Label("It's deleted from ${if (r.onShare) "the network share, for all your TVs" else "the USB drive"}. This can't be undone.", size = 14.sp, color = C.Soft, lines = 3)
            else {
                Label(recordingNote(vm, x), size = 13.sp, color = C.Soft, lines = 3)
                r.madeBy(x)?.let { Label("Recorded on $it", size = 13.sp, color = C.Soft, modifier = Modifier.testTag("rec-made-by")) }
                val at = r.placeOf(vm.profile.id, x.id)
                if (x.playable) OptionRow(if (at > 0) "▶  Resume" else "▶  Play") { close(); vm.playRecording(x) }
                if (x.playable && at > 0) OptionRow("↺  From the beginning", Modifier.testTag("rec-restart")) { close(); vm.playRecording(x, fromStart = true) }
                if (going != null) OptionRow("■  Stop recording") { close(); r.remove(going) }
                else if (r.recorder.byAnother(x)) Label("${r.madeBy(x) ?: "Another TV"} is recording it. It can be deleted here once that's done.", size = 13.sp, color = C.Soft, lines = 2, modifier = Modifier.testTag("rec-other-tv"))
                else OptionRow("🗑  Delete…", Modifier.testTag("rec-delete")) { sure = true }
            }
        } },
        confirmButton = { if (sure) TvButton("Delete", modifier = Modifier.testTag("rec-delete-yes")) { close(); r.delete(x) } else TvButton("Close", primary = true) { close() } },
        dismissButton = { if (sure) TvButton("Keep it", primary = true, modifier = Modifier.focusRequester(keep)) { close() } })
    LaunchedEffect(sure) { if (sure) focusWhenReady(vm) { runCatching { keep.requestFocus() }.isSuccess } }
}

/** How a show in the guide is recorded: this once, with some minutes before and after. */
@Composable
fun RecordDialog(vm: AppViewModel) {
    val (key, p) = vm.recordAsk ?: return
    val c = vm.channel(key) ?: run { vm.recordAsk = null; return }
    val r = vm.recordings
    var early by remember { mutableIntStateOf(r.earlyMin) }
    var late by remember { mutableIntStateOf(r.lateMin) }
    val go = remember { FocusRequester() }
    val on = p.start <= vm.now
    val every = vm.recordEvery
    var look by remember { mutableStateOf<Pair<SeriesPlan.How, Int>?>(null) }
    LaunchedEffect(key, p) { if (every) look = vm.seriesLook(c, p) }
    AlertDialog(onDismissRequest = { vm.recordAsk = null }, containerColor = C.Surface, modifier = Modifier.testTag("record-dialog"),
        title = { Text(if (every) "Record every new episode of “${p.title}”" else "Record “${p.title}”", color = C.Text, fontWeight = FontWeight.Bold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("${vm.channelName(c)} · ${vm.dayLabel(p.start)} ${vm.fmtTime(p.start)} – ${vm.fmtTime(p.end)}", size = 14.sp, color = C.Soft, lines = 2)
            if (every) Label(when (look?.first) {
                null -> "Looking in the guide…"
                SeriesPlan.How.MARKED -> look!!.second.let { n -> "This channel's guide marks what's new. " + if (n == 0) "It has no new episode in the coming days yet." else "It has $n new in the coming days." }
                SeriesPlan.How.ONCE -> "This channel's guide doesn't mark what's new, so each episode is recorded once, older ones included."
                SeriesPlan.How.TIME -> "This channel's guide doesn't tell episodes apart, so the show is recorded whenever it's on around ${vm.fmtTime(p.start)}."
            }, size = 13.sp, color = C.Text, lines = 3, modifier = Modifier.testTag("series-how"))
            if (on && !every) Label("It's on now, so the recording starts from this moment.", size = 13.sp, color = C.Soft, lines = 2)
            else MinutesRow("Start early", EARLY, early) { early = it }
            MinutesRow("End late", LATE, late) { late = it }
            if (!on || every) Label("Leave the TV device plugged in and connected. Starting a recording while it sleeps is still being tested.", size = 12.sp, lines = 2)
        } },
        confirmButton = { TvButton("Record", primary = true, modifier = Modifier.focusRequester(go).testTag("record-go")) { vm.recordAsk = null; if (every) vm.recordEveryNew(c, p, early, late) else vm.recordShow(c, p, early, late) } },
        dismissButton = { TvButton("Cancel") { vm.recordAsk = null } })
    LaunchedEffect(key) { focusWhenReady(vm) { runCatching { go.requestFocus() }.isSuccess } }
}

private val EARLY = listOf(0, 1, 5)
private val LATE = listOf(0, 5, 15, 30)

@Composable
private fun MinutesRow(label: String, choices: List<Int>, now: Int, onPick: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(label, size = 14.sp, color = C.Text, modifier = Modifier.width(90.dp))
        choices.forEach { m -> TvButton(if (m == 0) "On time" else "$m min", selected = m == now) { onPick(m) } }
    }
}

/** The provider allows one stream, and the recording has it. */
@Composable
fun StreamTakenDialog(vm: AppViewModel) {
    val r = vm.recordings
    val taken = r.takesStream; val needs = r.needsStream
    val p = taken ?: needs ?: return
    if (vm.linkRequired || vm.choosingProfile) return
    val first = remember { FocusRequester() }
    val close = { r.takesStream = null; r.keepWatching() }
    AlertDialog(onDismissRequest = close, containerColor = C.Surface, modifier = Modifier.testTag("stream-taken"),
        title = { Text(if (taken != null) "“${p.title}” is being recorded" else "“${p.title}” can't be recorded yet", color = C.Text, fontWeight = FontWeight.Bold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(if (taken != null) "Your provider doesn't allow another stream right now, and the recording is using one." else "Your provider doesn't allow another stream right now, and the channel you're watching is using one.", size = 14.sp, color = C.Soft, lines = 3)
            OptionRow("▶  Watch “${p.title}” while it records", Modifier.focusRequester(first).testTag("taken-watch")) { close(); vm.watchRecording(p) }
            if (taken != null) {
                OptionRow("☰  Watch something recorded") { close(); vm.openRecordings() }
                OptionRow("■  Stop recording and watch this channel", Modifier.testTag("taken-stop")) { close(); vm.stopRecordingAndWatch(p) }
            } else OptionRow("✕  Don't record it") { close(); r.remove(p) }
        } },
        confirmButton = { TvButton(if (taken != null) "Close" else "Keep watching this channel") { close() } })
    LaunchedEffect(p.id, taken != null) { focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess } }
}

/** Settings › Playback › Recording. */
@Composable
internal fun RecordingsBlock(vm: AppViewModel) {
    val r = vm.recordings
    SettingBlock("Record shows", if (r.possible) "Saves shows to your USB drive or network share, to watch whenever you like. In the TV guide or while watching a channel, ${menuPress()} and choose Record. Recordings are in Live TV, under My List. One show at a time; for MPEG-TS channels. For new episodes, open the app at least once a week, so it has the guide." else "This TV device doesn't have enough memory to record while it does other things.") {
        if (!r.possible) return@SettingBlock
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton("On", selected = r.on, modifier = Modifier.testTag("recordings-on")) { r.turn(true) }
            TvButton("Off", selected = !r.on, modifier = Modifier.testTag("recordings-off")) { r.turn(false) }
        }
        if (r.on) {
            Label("Save to:", size = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton("USB drive", selected = !r.onShare, modifier = Modifier.testTag("recordings-usb")) { r.saveTo(share = false) }
                TvButton("Network share (SMB)", selected = r.onShare, modifier = Modifier.testTag("recordings-share")) { r.saveTo(share = true) }
                TvButton("Check", busy = r.busy, modifier = Modifier.testTag("recordings-check")) { r.tryPlace() }
            }
            if (r.onShare && !vm.liveRewind.shareReady) Label("No share is set up yet. Choose Network share under Pause and rewind live TV above and enter it there, or enter it at avidviewer.app/devices.", size = 12.sp, lines = 2)
            r.check?.let { Label(it, size = 12.sp, color = C.Accent, lines = 3, modifier = Modifier.testTag("recordings-status")) }
            MinutesRow("Start early", EARLY, r.earlyMin) { r.startEarly(it) }
            MinutesRow("End late", LATE, r.lateMin) { r.endLate(it) }
        }
    }
}

/** A recording in Continue watching. */
@Composable
internal fun RecordingTile(vm: AppViewModel, x: Recording, modifier: Modifier, onMenu: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(230.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Focusable(modifier.fillMaxWidth().height(120.dp).testTag("cw-tile"), color = badgeColor(x.title), focusedColor = badgeColor(x.title), ringWidth = 3.dp, onMenu = onMenu, onClick = onClick) {
            Box(Modifier.fillMaxSize()) {
                Label(x.title, size = 17.sp, color = Color.White, weight = FontWeight.Bold, lines = 2, modifier = Modifier.align(Alignment.Center).padding(12.dp))
                Label("RECORDED", size = 11.sp, color = Color.White, weight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF3A4660)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
        }
        Label(x.title, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
        Label(x.channel + " · " + vm.fmtDate(x.airStart), size = 12.sp, color = C.Soft)
        Label(recordingNote(vm, x), size = 12.sp, color = C.Accent)
    }
}
