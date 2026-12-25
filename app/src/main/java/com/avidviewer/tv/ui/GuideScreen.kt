@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.avidviewer.tv.ui

import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.Program
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch

private const val DP_PER_MIN = 3.3f
private const val CH_COL = 200 // channel column width (dp)
private const val WINDOW_MIN = 150
/** How far ahead the guide can scroll at least; it goes further when the guide data does (up to [GUIDE_DAYS] days). */
private const val AHEAD_MIN = 12 * 60
private const val HALF_MS = 30 * 60 * 1000L
/** How far back the guide can scroll, in half hours: 2 hours of programmes that have aired, dimmed (GUIDE-04). */
/** How far back the guide scrolls: not before the current half hour (Nov 15), so Left from the first program goes to the channel and on to the categories. */
private const val BACK_SLOTS = 0
/** Key repeats of a held Left before the guide jumps back to now. */
private const val HOLD_TO_NOW = 4

/**
 * The start of the half hour [ms] falls in, on the clock of [zone]: the guide's columns sit on local :00 and :30
 * even in zones that are 15 or 45 minutes off the hour (GUIDE-03).
 */
fun localHalfHour(ms: Long, zone: java.util.TimeZone): Long {
    val off = zone.getOffset(ms).toLong()
    return Math.floorDiv(ms + off, HALF_MS) * HALF_MS - off
}

/** The start of the local day [ms] falls in, on the clock of [zone]. */
fun localDayStart(ms: Long, zone: java.util.TimeZone): Long =
    java.util.Calendar.getInstance(zone).apply {
        timeInMillis = ms; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

/** The guide while a category of another playlist opens: the preview goes on, and the list says what's coming. */
@Composable
private fun GuideOpening(vm: AppViewModel, raw: String) {
    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!vm.streamParked) Row(Modifier.fillMaxWidth().height(195.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PreviewWindow(vm, Modifier.width(347.dp).fillMaxHeight(), onOpen = { vm.openFullScreen(vm.currentKey, PlayContext.GROUP) })
            DetailsPanel(vm, vm.channel(vm.currentKey), null, null, Modifier.weight(1f).fillMaxHeight())
        }
        Label("Loading ${vm.groupName(raw)}…", size = 15.sp, color = C.Soft, weight = FontWeight.Bold, modifier = Modifier.testTag("guide-opening"))
    }
}

@Composable
fun GuideScreen(vm: AppViewModel) {
    // Another playlist's category was chosen and its channels are being read (Dec 25, 2026).
    val opening = vm.openingGroup
    if (opening != null) { GuideOpening(vm, opening.raw); return }
    if (vm.channels.isEmpty()) {
        EmptyState(vm, "No channels yet", "Add your provider on the Playlists screen.")
        return
    }
    @Suppress("UNUSED_VARIABLE") val favTick = vm.favDataTick // redraw when other playlists' favorites load
    val list = vm.channelsIn(vm.selectedGroup).distinctBy { it.key }
    val half = HALF_MS
    // Nov 15: the guide fills the screen (full layout: 2 hours across the whole width; with the category list
    // showing: 2.5 hours). Minutes are as wide as the room allows, measured from the timeline row.
    val winMin = if (vm.guideFullLayout) 120 else WINDOW_MIN
    // R-3: starts from the width measured last time (full width or not), so the first frame isn't drawn at a default
    // scale and then redrawn once measured.
    val full = vm.guideFullLayout
    var gridWidthDp by remember(full) { mutableStateOf(if (full) vm.guideGridWidthFull else vm.guideGridWidthNarrow) }
    val dpm = if (gridWidthDp > 0f) gridWidthDp / winMin else DP_PER_MIN
    // The visible 2.5-hour window starts at the current (local) half hour plus [slots] × 30 minutes: back 2 hours,
    // ahead as far as the guide data goes (at least 12 hours, at most GUIDE_DAYS days).
    val zone = vm.timeZone
    val base = localHalfHour(vm.now, zone)
    val aheadMs = maxOf(AHEAD_MIN * 60_000L, vm.guideLastEnd - base)
    val maxSlots = ((aheadMs - winMin * 60_000L) / half).toInt().coerceAtLeast(0) + 1
    // The window and the highlighted time are kept in the navigation store, so leaving the guide
    // (full screen, another screen) comes back to the same time (NAV-05).
    // A remembered window from long ago (or none yet) opens at now.
    var slots by remember { mutableStateOf(Math.floorDiv(vm.nav.guideWindowStart - base, half).let { if (it < BACK_SLOTS || it > Int.MAX_VALUE) 0 else it.toInt() }) }
    slots = slots.coerceIn(BACK_SLOTS, maxSlots)
    val winStart = base + slots * half
    val winEnd = winStart + winMin * 60 * 1000L
    var focusProg by remember { mutableStateOf<Pair<String, Program?>?>(null) }
    /** Which channel name cell has the highlight (-1 = none). */
    var focusedRow by remember { mutableStateOf(-1) }
    /** The channel (by key) whose name cell has the highlight; survives rows being replaced. */
    var focusedKey by remember { mutableStateOf<String?>(null) }
    val previewFr = remember { FocusRequester() }
    // Up from the top of the guide: the preview, or nowhere while it's hidden (the stream stopped).
    val upFr = if (vm.streamParked) FocusRequester.Default else previewFr

    // The time the highlight is on. Up/Down lands on the program airing at this time in the next row,
    // whatever the run times are; it only changes when you move left or right.
    var anchor by remember { mutableStateOf(vm.nav.guideAnchor.takeIf { it >= base + BACK_SLOTS * half } ?: vm.now) }
    LaunchedEffect(slots, anchor) { vm.nav.guideWindowStart = winStart; vm.nav.guideAnchor = anchor }
    val path = vm.guidePath(vm.selectedGroup)
    // Days ahead: the programmes for the times on screen are read for this category when they aren't in memory.
    LaunchedEffect(winStart, path, list.size) { vm.guideViewing(list, winStart, winEnd) }
    // Focus handles per channel, made only for rows that are actually shown (an 8,000-channel category
    // used to allocate 16,000 of them up front).
    val progFocusMap = remember(vm.selectedGroup) { HashMap<String, FocusRequester>() }
    fun progFr(i: Int): FocusRequester? = list.getOrNull(i)?.let { progFocusMap.getOrPut(it.key) { FocusRequester() } }
    var pendingProg by remember { mutableStateOf<Int?>(null) }
    // Each category keeps its scroll by the first visible channel's key (a changed list doesn't shift it).
    val listState = remember(path) {
        val spot = vm.nav[path]
        val i = spot?.let { sp -> NavStore.find(list.size, { list[it].key }, sp.firstKey, sp.firstIndex) } ?: -1
        if (i >= 0) androidx.compose.foundation.lazy.LazyListState(i, spot!!.offset) else androidx.compose.foundation.lazy.LazyListState()
    }
    val listNow by androidx.compose.runtime.rememberUpdatedState(list)
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (i, o) -> vm.nav.scrolled(path, listNow.getOrNull(i)?.key, i, o) }
    }
    /** Where the remembered channel of this category is now (-1 = nothing remembered). */
    fun rememberedRow(): Int = vm.nav[path]?.let { sp -> NavStore.find(list.size, { list[it].key }, sp.key, sp.index) } ?: -1
    val scope = rememberCoroutineScope()
    val rowFocusMap = remember(vm.selectedGroup) { HashMap<String, FocusRequester>() }
    fun rowFr(i: Int): FocusRequester? = list.getOrNull(i)?.let { rowFocusMap.getOrPut(it.key) { FocusRequester() } }
    var pendingFocus by remember { mutableStateOf<Int?>(null) }

    /** Scrolls only if row [i] isn't already comfortably on screen (a restored scroll stays as it was). */
    fun bringIntoView(i: Int) {
        val vis = listState.layoutInfo.visibleItemsInfo.map { it.index }
        if (vis.isEmpty() || i <= vis.first() || i >= vis.last()) scope.launch { listState.scrollToItem((i - 2).coerceAtLeast(0)) }
    }

    // Scroll to and focus the current channel (at startup and when returning from full screen).
    // Back from Recordings, the highlight belongs on its entry in the list: not taken from it until the guide is asked again.
    val backOnEntry = remember { if (vm.navFocusKey == REC_KEY) vm.guideFocusTick else -1 }
    LaunchedEffect(vm.guideFocusTick, list.isNotEmpty()) {
        if (vm.guideFocusTick == backOnEntry) return@LaunchedEffect
        val mode = vm.guideFocusMode
        vm.trail("tick${vm.guideFocusTick} $mode n=${list.size} nav=${vm.navMode}")
        if (list.isEmpty() || vm.navMode != NavMode.GROUPS) return@LaunchedEffect
        repeat(9) { androidx.compose.runtime.withFrameNanos { } }
        vm.trail("go $mode")
        // Only now is the request used up (if the screen was rebuilt during the pause, the new one uses it).
        vm.guideFocusMode = GuideFocus.CURRENT
        // The first favorite was just added from the suggestions row: the highlight stays there (#18).
        // BUG-033: also while a suggestion is getting the highlight back after Add to List or ✕ (the picker had it,
        // so the row didn't count as focused when Favorites went from empty to one channel).
        val returning = vm.suggestionReturn != null || android.os.SystemClock.uptimeMillis() - vm.suggestionLandedAt < 3000
        if (vm.selectedGroup == FAV_GROUP && vm.suggestions().isNotEmpty() && (returning || (mode != GuideFocus.KEEP && vm.suggestionsFocused))) return@LaunchedEffect
        when (mode) {
            // Newly chosen category: start at the top.
            GuideFocus.TOP -> { scope.launch { listState.scrollToItem(0) }; pendingFocus = 0 }
            // A category seen before: the channel it was on (or its nearest neighbour if that one is gone).
            GuideFocus.KEEP -> {
                val idx = rememberedRow().let { if (it < 0) listState.firstVisibleItemIndex.coerceIn(0, list.size - 1) else it }
                bringIntoView(idx)
                pendingFocus = idx
            }
            // ▶ from the category list: the first channel fully on screen, the scroll as it is.
            GuideFocus.VISIBLE -> {
                val vis = listState.layoutInfo.visibleItemsInfo
                pendingFocus = (vis.firstOrNull { it.offset >= 0 } ?: vis.firstOrNull())?.index ?: listState.firstVisibleItemIndex
            }
            // Startup or back from full screen: the channel that was playing, on the programme that was highlighted.
            GuideFocus.CURRENT -> {
                val idx = list.indexOfFirst { it.key == vm.currentKey }.let { if (it < 0) 0 else it }
                bringIntoView(idx)
                if (vm.nav.guideOnProgram && vm.nav[path]?.key == vm.currentKey) pendingProg = idx else pendingFocus = idx
            }
        }
    }
    LaunchedEffect(pendingFocus) {
        val i = pendingFocus ?: return@LaunchedEffect
        // Keep asking each frame (up to ~2 s) until that channel really has the highlight: on a slow
        // device the row may not be ready at once. A button press in the meantime wins.
        val started = android.os.SystemClock.uptimeMillis()
        val want = list.getOrNull(i)?.key
        vm.trail("want $i")
        var held = 0
        for (frame in 0 until 120) {
            androidx.compose.runtime.withFrameNanos { }
            if (vm.lastKeyAt > started) break
            // Done once the highlight has stayed there for a few frames (something else may grab it right after).
            if (focusedKey == want) { if (++held >= 12) break; continue }
            held = 0
            val r = runCatching { rowFr(i)?.requestFocus() }
            if (frame % 20 == 0) vm.trail("f$frame fk=$focusedKey ${r.exceptionOrNull()?.javaClass?.simpleName ?: "ok"}")
        }
        vm.trail("end fk=$focusedKey")
        pendingFocus = null
    }
    // Re-ordering a channel: keep it on screen and highlighted as it moves.
    val movingIdx = list.indexOfFirst { it.key == vm.movingChannel }
    var movingFocused by remember { mutableStateOf(false) }
    LaunchedEffect(vm.movingChannel, movingIdx) {
        if (movingIdx < 0) return@LaunchedEffect
        val vis = listState.layoutInfo.visibleItemsInfo.map { it.index }
        if (vis.isEmpty() || movingIdx <= vis.first() || movingIdx >= vis.last()) listState.scrollToItem((movingIdx - 2).coerceAtLeast(0))
        // A big jump (to the top or bottom) can drop the highlight; keep asking until the channel has it.
        focusWhenReady(vm, frames = 30, isFocused = { movingFocused }) { runCatching { rowFr(movingIdx)?.requestFocus() }.isSuccess }
    }
    LaunchedEffect(pendingProg, slots) {
        val i = pendingProg ?: return@LaunchedEffect
        // Retry for a few frames: the row may still be coming on screen after a scroll.
        for (frame in 0 until 30) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { progFr(i)!!.requestFocus() }.isSuccess && frame > 1) break
        }
        pendingProg = null
    }

    /** Puts the highlight on a channel name row, scrolling it into view (used for wrap-around). */
    fun wrapTo(i: Int) {
        val target = if (i == 0) 0 else (i - (listState.layoutInfo.visibleItemsInfo.size - 2)).coerceAtLeast(0)
        scope.launch { listState.scrollToItem(target) }
        pendingFocus = i
    }

    // The row a quick press is heading to before the highlight gets there (-1 = none): fast presses
    // count from it, not from the row that still has the highlight.
    val aim = remember(path) { intArrayOf(-1) }

    /**
     * Up/Down on a channel name, done here rather than by Compose's focus search. After a jump (a wrap
     * from the top to the bottom of 8,000 channels) the highlight can still sit on a row far off screen;
     * Compose then laid out row after row across the gap looking for the next one, and the app froze.
     */
    fun moveName(idx: Int, dir: Int, steps: Int, fresh: Boolean): Boolean {
        val from = aim[0].takeIf { it in list.indices } ?: idx
        if (dir > 0 && from == list.lastIndex) { if (fresh && list.size > 1) { aim[0] = 0; wrapTo(0) }; return true }
        if (dir < 0 && from == 0) {
            if (idx == 0) { aim[0] = -1; return false } // Up from the first channel goes to the preview, as before
            aim[0] = 0; wrapTo(0); return true
        }
        val target = (from + dir * steps).coerceIn(0, list.size - 1)
        aim[0] = target
        val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
        if (visible.size > 2 && target > visible.first() && target < visible.last() && runCatching { rowFr(target)!!.requestFocus() }.isSuccess) return true
        scope.launch {
            listState.scrollToItem((if (dir > 0) target - (visible.size - 3).coerceAtLeast(0) else target - 1).coerceAtLeast(0))
            pendingFocus = target
        }
        return true
    }

    /** Up/Down from a program: go to the program airing at [anchor] in the row above or below. */
    fun moveRow(from: Int, dir: Int, steps: Int = 1, fresh: Boolean = false): Boolean {
        // Down on the last row (a fresh press) wraps to the first row, keeping the time; Up on the first row
        // goes to the header as before (Up again from the top of the screen wraps to the last row).
        if (dir > 0 && from == list.lastIndex && fresh && list.size > 1) {
            scope.launch { listState.scrollToItem(0); pendingProg = 0 }
            return true
        }
        if (from + dir !in list.indices) return false
        val target = (from + dir * steps).coerceIn(0, list.size - 1)
        val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
        scope.launch {
            if (target !in visible || target == visible.lastOrNull() || target == visible.firstOrNull()) {
                listState.scrollToItem((if (dir > 0) target - (visible.size - 2).coerceAtLeast(0) else target).coerceAtLeast(0))
            }
            pendingProg = target
        }
        return true
    }

    /** Right on the last program in view (or Left on the first) scrolls the window by whole half hours. */
    fun shiftTo(time: Long, row: Int, forward: Boolean) {
        val need = if (forward) Math.floorDiv((time + half - (base + winMin * 60 * 1000L)) + half - 1, half) else Math.floorDiv(time - base, half)
        val n = need.toInt().coerceIn(BACK_SLOTS, maxSlots)
        if (n == slots) return
        slots = n
        anchor = time
        pendingProg = row
    }

    /** Puts the window on [time] (Now, a day in the day strip, or holding Left); [row] takes the highlight if given. */
    fun jumpTo(time: Long, row: Int?) {
        val n = Math.floorDiv(localHalfHour(time, zone) - base, half).toInt().coerceIn(BACK_SLOTS, maxSlots)
        slots = n
        anchor = time.coerceAtLeast(base + n * half)
        if (row != null) pendingProg = row
    }
    // The day strip (Now, Tomorrow, Sat…): shown when the guide reaches past today.
    val today = localDayStart(vm.now, zone)
    val days = remember(today, vm.guideLastEnd) {
        val out = ArrayList<Long>()
        var d = localDayStart(today + 26 * 3600 * 1000L, zone)
        while (d < vm.guideLastEnd && out.size < GUIDE_DAYS) { out.add(d); d = localDayStart(d + 26 * 3600 * 1000L, zone) }
        out
    }
    val dayFr = remember { FocusRequester() }

    // Channel Up / Channel Down (and Page Up / Page Down) move a full page; Up/Down still move one row.
    fun page(dir: Int) {
        if (list.isEmpty()) return
        val visible = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        val first = listState.firstVisibleItemIndex
        var target = first + dir * visible
        target = when {
            target >= list.size -> 0
            target < 0 -> ((list.size - 1) / visible) * visible
            else -> target
        }
        scope.launch {
            listState.scrollToItem(target)
            pendingFocus = target
        }
    }

    Column(
        Modifier.fillMaxSize().padding(14.dp).onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (it.key) {
                // Dec 8, 2026 (owner): CH+ pages on to higher channels (down the list), CH− back, like a cable box;
                // a keyboard's Page Up / Page Down keep their usual direction.
                Key.ChannelDown, Key.PageUp -> { page(-1); true }
                Key.ChannelUp, Key.PageDown -> { page(1); true }
                else -> false
            }
        },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Preview window + details of the focused show. Up from the top of the screen wraps to the last channel.
        // Nov 21, 2026: while the stream is stopped (no video was on screen), the guide fills the screen instead.
        if (vm.streamParked) Label("Choose a channel and press OK to watch", size = 13.sp, color = C.Soft, weight = FontWeight.Bold, modifier = Modifier.testTag("guide-parked"))
        else Row(
            Modifier.fillMaxWidth().height(195.dp), // Nov 15: preview half again as big (was 130 × 231)
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PreviewWindow(vm, Modifier.width(347.dp).fillMaxHeight().focusRequester(previewFr).onPreviewKeyEvent { e ->
                // Up from the preview (the top of the screen) wraps to the last channel; a fresh press only.
                if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && e.nativeKeyEvent.repeatCount == 0 && list.size > 1) { aim[0] = list.lastIndex; wrapTo(list.lastIndex); true } else false
            }, onOpen = { vm.openFullScreen(vm.currentKey, PlayContext.GROUP) })
            val fc = vm.channel(focusProg?.first ?: vm.currentKey)
            DetailsPanel(vm, fc, focusProg?.second, null, Modifier.weight(1f).fillMaxHeight())
        }
        // Search lives in the category list now (🔍 Search, under ＋ New list); results replace the guide.
        if (vm.guideQuery.isNotBlank()) Label("Results for “${vm.guideQuery}”  ·  clear it with ✕ in the category list", size = 13.sp, color = C.Soft, weight = FontWeight.Bold)
        if (vm.selectedGroup == FAV_GROUP && vm.guideQuery.isBlank()) LocalSuggestions(vm)
        if (list.isEmpty() && vm.selectedGroup == FAV_GROUP) {
            Label("No favorites yet. ${MenuKey.press} on any channel and choose Add to List — favorites from every playlist appear here.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
        } else if (list.isEmpty() && isListGroup(vm.selectedGroup)) {
            Label("This list is empty. ${MenuKey.press} on any channel and choose Add to List. Channels from every playlist can go in one list.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
        }
        if (vm.guideQuery.isNotBlank()) {
            GuideSearchResults(vm, Modifier.weight(1f))
        } else {
        if (days.isNotEmpty()) DayStrip(vm, days, winStart, dayFr, upFr,
            onNow = { jumpTo(vm.now, null) },
            onDay = { d -> jumpTo(d + (vm.now - today).coerceIn(0, 24 * 3600 * 1000L - 1), null) })
        // Timeline header: where you are (category · day · zone), then the half-hour marks.
        Row(Modifier.fillMaxWidth().height(18.dp)) {
            Label(listOfNotNull(vm.selectedGroup?.let { vm.groupName(it) }, vm.dayLabel(winStart)).joinToString(" · ") + " · ${vm.zoneLabel()}" + if (slots != 0) "  ◀" else "",
                size = 12.sp, modifier = Modifier.width((CH_COL + 3).dp))
            val density = androidx.compose.ui.platform.LocalDensity.current
            Box(Modifier.weight(1f).onSizeChanged {
                gridWidthDp = with(density) { it.width.toDp().value } - 6f
                if (full) vm.guideGridWidthFull = gridWidthDp else vm.guideGridWidthNarrow = gridWidthDp
            }) {
                for (i in 0 until winMin / 30) {
                    Label(vm.fmtTime(winStart + i * half), size = 12.sp, modifier = Modifier.offset(x = (i * 30 * dpm).dp))
                }
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Keyed by channel so a row keeps its highlight while it moves (re-order) or the list changes.
                itemsIndexed(list, key = { _, c -> c.key }) { idx, c ->
                    Row(Modifier.fillMaxWidth().height(50.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        // Channel name: a fixed-width cell with up to two lines (no widening while highlighted).
                        val isMoving = c.key == vm.movingChannel
                        Focusable(
                            modifier = Modifier.width(CH_COL.dp).fillMaxHeight().focusRequester(rowFr(idx)!!)
                                .then(if (idx == 0) Modifier.focusProperties { up = if (days.isNotEmpty()) dayFr else upFr } else Modifier)
                                // Nov 28, 2026 (owner): ▶ stays on this channel's row (the programme at the remembered time).
                                .focusProperties { right = progFr(idx)!! }
                                .then(if (isMoving) Modifier.border(2.dp, C.AccentFocus, RoundedCornerShape(8.dp)) else Modifier)
                                .onFocusChanged {
                                    if (isMoving) movingFocused = it.isFocused
                                    if (it.isFocused) { focusedRow = idx; focusedKey = c.key; vm.nav.focused(path, c.key, idx); vm.nav.guideOnProgram = false; if (aim[0] == idx) aim[0] = -1 }
                                    else if (focusedKey == c.key) { focusedRow = -1; focusedKey = null }
                                }
                                .onPreviewKeyEvent { e ->
                                    if (isMoving) reorderKeys(e, onMove = { vm.moveChannelBy(c.key, it) }, onTop = { vm.moveChannelTo(c.key, 0) },
                                        onBottom = { vm.moveChannelTo(c.key, Int.MAX_VALUE) }, onDone = { vm.movingChannel = null })
                                    // Left from a channel name goes back to the category list, on the current category (like Back).
                                    else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft && e.nativeKeyEvent.repeatCount == 0 && vm.navMode == NavMode.GROUPS && vm.selectedGroup != null) {
                                        vm.navFocusKey = vm.selectedGroup; true
                                    }
                                    // Up/Down move by channel (holding speeds up); Down on the last channel (a fresh press) goes back to the first.
                                    else if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionDown || e.key == Key.DirectionUp)) {
                                        moveName(idx, if (e.key == Key.DirectionDown) 1 else -1, holdSteps(e), e.nativeKeyEvent.repeatCount == 0)
                                    } else false
                                },
                            color = if (isMoving) C.Surface2 else C.Surface,
                            onFocus = { focusProg = c.key to vm.nowNext(c).first },
                            onMenu = { if (!isMoving) { vm.menuProgram = null; vm.channelMenu = c.key } },
                            onClick = { if (isMoving) vm.movingChannel = null else vm.selectChannel(c.key, PlayContext.GROUP) },
                        ) {
                            // Dec 2, 2026 (owner): no channel numbers (they mean nothing once playlists are mixed); the arrow shows while moving.
                            if (isMoving) Label("⇅", size = 12.sp, color = C.Accent, modifier = Modifier.width(30.dp).padding(start = 6.dp)) else Spacer(Modifier.width(10.dp))
                            ChannelBadge(vm.channelName(c), c.logo, 28.dp)
                            Label(
                                vm.channelName(c) + (if (vm.isFavorite(c.key)) " ★" else "") + if (vm.failedRecently(c.key)) "  ⚠ didn't play" else "",
                                size = 13.sp, color = C.Text, weight = FontWeight.SemiBold,
                                lines = 2,
                                modifier = Modifier.padding(start = 7.dp, end = 6.dp),
                            )
                        }
                        val progs = vm.programsAt(c, winStart, winEnd).filter { it.end > winStart && it.start < winEnd }
                        if (progs.isEmpty()) {
                            Focusable(
                                modifier = Modifier.width((winMin * dpm).dp).fillMaxHeight().focusRequester(progFr(idx)!!)
                                    .focusProperties { left = rowFr(idx)!!; right = FocusRequester.Cancel }
                                    .onPreviewKeyEvent { e ->
                                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when (e.key) {
                                            Key.DirectionUp -> moveRow(idx, -1, holdSteps(e), e.nativeKeyEvent.repeatCount == 0)
                                            Key.DirectionDown -> moveRow(idx, 1, holdSteps(e), e.nativeKeyEvent.repeatCount == 0)
                                            else -> false
                                        }
                                    },
                                color = C.Surface.copy(alpha = 0.6f),
                                onFocus = { focusProg = c.key to null; vm.nav.focused(path, c.key, idx); vm.nav.guideOnProgram = true },
                                onClick = { vm.selectChannel(c.key, PlayContext.GROUP) },
                            ) { Label("No guide information", size = 12.sp, modifier = Modifier.padding(horizontal = 10.dp)) }
                        } else {
                            var cursor = winStart
                            // Programmes that overlap (some guides list them) each start where the one before ends;
                            // laid out as listed, they pushed the row past the screen edge, where Right couldn't reach them.
                            val laid = ArrayList<Triple<Program, Long, Long>>()
                            run { var end = winStart; for (p in progs) { val a = maxOf(p.start, end); val b = minOf(p.end, winEnd); if (b > a) { laid.add(Triple(p, a, b)); end = b } } }
                            // The program at the remembered time (or the nearest one) takes Up/Down focus for this row.
                            val at = anchor.coerceIn(winStart, winEnd - 1)
                            val target = (laid.firstOrNull { at >= it.second && at < it.third }
                                ?: laid.firstOrNull { it.second >= at } ?: laid.last()).first
                            // Nov 28, 2026 (owner): ◀ ▶ move along this row only; the highlight never slides to a
                            // neighbouring channel because a programme there happens to line up better.
                            val cells = remember(c.key, laid.size) { List(laid.size) { FocusRequester() } }
                            laid.forEachIndexed { pi, (p, a, b) ->
                                if (a > cursor) Box(Modifier.width((((a - cursor) / 60000f * dpm).dp - 3.dp).coerceAtLeast(0.dp)))
                                val isNow = vm.now >= p.start && vm.now < p.end
                                // Already aired: dimmed; OK still tunes the channel live (there's no catch-up).
                                val aired = p.end <= vm.now
                                Focusable(
                                    modifier = Modifier.width(((((b - a) / 60000f) * dpm).dp - 3.dp).coerceAtLeast(4.dp)).fillMaxHeight()
                                        .then(if (p === target) Modifier.focusRequester(progFr(idx)!!) else Modifier)
                                        .focusRequester(cells[pi])
                                        .focusProperties {
                                            left = if (pi == 0) rowFr(idx)!! else cells[pi - 1]
                                            right = if (pi < laid.lastIndex) cells[pi + 1] else FocusRequester.Cancel
                                        }
                                        .then(if (aired) Modifier.semantics { stateDescription = "Already aired" } else Modifier)
                                        .onPreviewKeyEvent { e ->
                                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            when (e.key) {
                                                Key.DirectionUp -> moveRow(idx, -1, holdSteps(e), e.nativeKeyEvent.repeatCount == 0)
                                                Key.DirectionDown -> moveRow(idx, 1, holdSteps(e), e.nativeKeyEvent.repeatCount == 0)
                                                // Last program in view: scroll the guide forward to the next program.
                                                Key.DirectionRight -> if (pi == laid.lastIndex && slots < maxSlots) { shiftTo(maxOf(p.end, winEnd - 60_000L), idx, true); true } else false
                                                // Holding Left on a later window jumps straight back to now (NAV-15).
                                                // First program in view: scroll back to now at most; then Left goes to the channel name.
                                                Key.DirectionLeft -> when {
                                                    slots > 0 && e.nativeKeyEvent.repeatCount >= HOLD_TO_NOW -> { jumpTo(vm.now, idx); true }
                                                    pi == 0 && slots > BACK_SLOTS -> { shiftTo(minOf(p.start, winStart) - 60_000L, idx, false); true }
                                                    else -> false
                                                }
                                                else -> false
                                            }
                                        },
                                    color = if (isNow) C.Surface2 else if (aired) C.Surface.copy(alpha = 0.45f) else C.Surface,
                                    focusedColor = C.FocusRaised,
                                    onFocus = {
                                        focusProg = c.key to p
                                        vm.nav.focused(path, c.key, idx); vm.nav.guideOnProgram = true
                                        // Keep the remembered time if it falls in this program; otherwise it moves here.
                                        if (anchor < a || anchor >= b) anchor = a
                                    },
                                    onMenu = { vm.menuProgram = p; vm.channelMenu = c.key },
                                    onClick = { vm.selectChannel(c.key, PlayContext.GROUP) },
                                ) {
                                    Column(Modifier.padding(horizontal = 8.dp)) {
                                        // Red dot: set to record, or being recorded.
                                        Row {
                                            if (!aired && vm.recordingShown && vm.recordings.isSet(c.key, p) != null) Label("● ", size = 12.sp, color = C.Live, weight = FontWeight.Bold, modifier = Modifier.testTag("rec-dot"))
                                            Label((if (p.isNew && !aired) "NEW · " else "") + p.title, size = 12.sp, color = if (aired) C.Muted else C.Text, weight = FontWeight.SemiBold)
                                        }
                                        Label("${vm.fmtTime(p.start)} – ${vm.fmtTime(p.end)}", size = 12.sp, color = if (aired) C.Muted.copy(alpha = 0.7f) else C.Muted)
                                    }
                                }
                                cursor = b
                            }
                        }
                    }
                }
            }
            // "Now" line
            if (vm.now in winStart until winEnd) {
                val nowX = (CH_COL + 3) + ((vm.now - winStart) / 60000f) * dpm
                Box(Modifier.offset(x = nowX.dp).width(2.dp).fillMaxHeight().background(C.Accent))
            }
        }
        }
    }
}

/**
 * Now, then one chip per day the guide reaches (Tomorrow, Sat, Sun…). The chip of the day on screen is marked;
 * OK moves the guide there, at the same time of day as now (GUIDE-01).
 */
@Composable
private fun DayStrip(vm: AppViewModel, days: List<Long>, winStart: Long, first: FocusRequester, previewFr: FocusRequester, onNow: () -> Unit, onDay: (Long) -> Unit) {
    val onDayShown = days.lastOrNull { winStart >= it }
    Row(Modifier.fillMaxWidth().height(30.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        DayChip("Now", onDayShown == null && winStart <= vm.now, Modifier.focusRequester(first).focusProperties { up = previewFr }, onNow)
        days.forEach { d -> DayChip(vm.dayLabel(d + 12 * 3600 * 1000L), d == onDayShown, Modifier.focusProperties { up = previewFr }) { onDay(d) } }
    }
}

@Composable
private fun DayChip(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Focusable(modifier = modifier.height(26.dp), shape = RoundedCornerShape(13.dp), color = if (on) C.Accent else C.Surface2, focusedColor = if (on) C.AccentFocus else C.FocusRaised, onClick = onClick) {
        Text(text, color = if (on) C.OnAccent else C.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(horizontal = 12.dp))
    }
}

/** Menu on a channel: favorite, rename, move, hide. Stays open so Move can be pressed repeatedly. */
@Composable
fun ChannelOptionsDialog(vm: AppViewModel) {
    val key = vm.channelMenu ?: return
    val c = vm.channel(key) ?: run { vm.channelMenu = null; return }
    var renaming by remember(key) { mutableStateOf(false) }
    // Cancel closes the menu too, like Save: the highlight goes back to the channel (FOCUS-02).
    if (renaming) {
        RenameDialog("Rename channel", vm.channelName(c), onDismiss = { renaming = false; vm.channelMenu = null }) { vm.renameChannel(key, it); renaming = false; vm.channelMenu = null }
        return
    }
    val list = vm.channelsIn(vm.selectedGroup)
    val pos = list.indexOfFirst { it.key == key }
    val inLists = vm.listsFor(key)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.channelMenu = null },
        containerColor = C.Surface,
        title = { Text(vm.channelName(c), color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(listOf(vm.groupName(vm.selectedGroup ?: c.group), if (pos >= 0) "${pos + 1} of ${list.size}" else "", vm.playlistName(c)).filter { it.isNotBlank() }.joinToString(" · "), size = 13.sp, color = C.Soft, lines = 2)
                val versions = vm.versionsOfChannel(key)
                // Dec 25, 2026: the show Menu was pressed on, or on a channel's name what's on now.
                val show = (vm.menuProgram ?: vm.nowNext(c).first)?.takeIf { it.end > vm.now }
                if (vm.recordingShown && show != null) {
                    val set = vm.recordings.isSet(key, show)
                    val going = vm.recordings.active?.plan?.takeIf { it.channelKey == key && (it.id == set?.id || it.open && show.start <= vm.now) }
                    if (going != null) OptionRow("■  Stop recording", Modifier.testTag("record-stop")) { vm.channelMenu = null; vm.recordings.remove(going) }
                    else if (set != null) OptionRow("✕  Don't record “${show.title}”", Modifier.testTag("record-remove")) { vm.channelMenu = null; vm.recordings.remove(set) }
                    else OptionRow("●  Record “${show.title}”", Modifier.testTag("record-show")) { vm.channelMenu = null; vm.askRecord(key, show) }
                    val every = vm.recordings.series.firstOrNull { it.isFor(key, show.title) }
                    if (every != null) OptionRow("✕  Stop recording every new episode", Modifier.testTag("series-remove")) { vm.channelMenu = null; vm.recordings.stopEvery(every) }
                    else if (vm.canRecordEvery(c)) OptionRow("●  Record every new episode", Modifier.testTag("record-every")) { vm.channelMenu = null; vm.askRecord(key, show, every = true) }
                }
                // Nov 29, 2026 (owner): choose which version plays, like Movies and Series.
                if (versions.size > 1) OptionRow("⇄  Versions (${versions.size})   now: " + vm.versionText(versions[vm.versionNowPlaying(key) ?: vm.preferredVersion(key)]),
                    Modifier.testTag("channel-versions")) { vm.channelMenu = null; vm.channelVersionPicker = key }
                OptionRow("＋  Add to List…" + if (inLists.isNotBlank()) "   (in $inLists)" else "") { vm.channelMenu = null; vm.listPickerKey = key }
                if (isListGroup(vm.selectedGroup)) OptionRow("−  Remove from ${vm.groupName(vm.selectedGroup!!).removePrefix("★ ").removePrefix("☰ ")}") { vm.toggleInList(vm.selectedGroup!!, key); vm.channelMenu = null }
                OptionRow("✎  Rename") { renaming = true }
                OptionRow("⇅  Re-order") { vm.channelMenu = null; vm.movingChannel = key }
                OptionRow("▤  Match guide…" + when (vm.guideMatchKind(vm.channel(key)?.let { vm.savedCopy(it)?.key } ?: key)) { "all" -> "   (matched for all TVs)"; "here" -> "   (matched on this TV)"; else -> "" }) { vm.channelMenu = null; vm.matchingChannel = key }
                if (!isListGroup(vm.selectedGroup)) OptionRow("⊘  Hide channel") { vm.hideChannel(key); vm.channelMenu = null }
            }
        },
        confirmButton = { TvButton("Done", primary = true) { vm.channelMenu = null } },
    )
}

/**
 * Menu › Versions on a channel (Nov 29, 2026): its copies from every playlist, best first. Choosing one plays it in the
 * preview (or full screen) and keeps it as the channel's version; if it fails, the others are tried as usual.
 */
@Composable
fun ChannelVersionDialog(vm: AppViewModel) {
    val key = vm.channelVersionPicker ?: return
    val c = vm.channel(key) ?: run { vm.channelVersionPicker = null; return }
    val versions = vm.versionsOfChannel(key)
    val playing = vm.versionNowPlaying(key)
    val chosen = vm.preferredVersion(key)
    val first = remember { FocusRequester() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.channelVersionPicker = null },
        containerColor = C.Surface,
        title = { Text("Versions of “${vm.channelName(c)}”", color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(versions.size, key = { versions[it].key }) { i ->
                    val v = versions[i]
                    val here = i == (playing ?: chosen)
                    Focusable(
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("channel-version-" + v.key).then(if (here) Modifier.focusRequester(first) else Modifier),
                        color = if (here) C.Surface2 else C.Bg,
                        onClick = { vm.chooseChannelVersion(key, i) },
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Label(com.avidviewer.tv.data.ChannelMerge.versionLabel(v).takeIf { it != v.name } ?: "—", size = 13.sp, weight = FontWeight.Bold, color = C.AccentFocus, modifier = Modifier.width(56.dp))
                            Column(Modifier.weight(1f)) {
                                Label(v.name, size = 13.sp, color = C.Text)
                                Label(listOf(vm.playlistName(v), vm.rawGroupOf(v)).filter { it.isNotBlank() }.joinToString(" · "), size = 11.sp, color = C.Muted)
                            }
                            Label(when { i == playing -> "▶ Playing"; i == chosen && chosen > 0 -> "✓ Your choice"; i == 0 -> "Best"; else -> "Choose ›" }, size = 12.sp, color = C.Accent, weight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = { TvButton("Close") { vm.channelVersionPicker = null } },
    )
    LaunchedEffect(key) { focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess } }
}

/**
 * What's on the highlighted channel: number and name, the programme (with a New tag), its times,
 * time left and progress, up to two lines about it, and what's next. No key instructions.
 */
@Composable
private fun DetailsPanel(vm: AppViewModel, c: com.avidviewer.tv.data.Channel?, chosen: com.avidviewer.tv.data.Program?, number: Int?, modifier: Modifier) {
    val (nowP, nextP) = vm.nowNext(c)
    val p = chosen ?: nowP
    val following = if (chosen == null || chosen == nowP) nextP else vm.programs(c).firstOrNull { it.start >= chosen.end }
    Column(modifier.clip(RoundedCornerShape(10.dp)).background(C.Surface).padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(listOfNotNull(number?.toString(), c?.let { vm.channelName(it) }).joinToString(" · ").ifBlank { "No channel" }, size = 13.sp, color = C.Text, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            if (vm.livePlaylists.size > 1) c?.let {
                val n = vm.versionsOfChannel(it.key).size
                val shown = vm.versionsOfChannel(it.key).getOrNull(vm.versionNowPlaying(it.key) ?: vm.preferredVersion(it.key)) ?: it
                Label(vm.playlistName(shown) + if (n > 1) " · ⇄ $n versions (Menu)" else "", size = 11.sp, color = C.Muted)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(p?.title ?: "No guide information", size = 18.sp, color = C.Text, weight = FontWeight.Bold, modifier = Modifier.weight(1f, fill = false))
            if (p?.isNew == true) Label("New", size = 11.sp, color = C.OnAccent, weight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(C.Accent).padding(horizontal = 6.dp, vertical = 1.dp))
        }
        if (p != null) {
            val now = vm.now
            val airing = now >= p.start && now < p.end
            val left = ((p.end - now) / 60000L).coerceAtLeast(0)
            val untilStart = ((p.start - now) / 60000L).coerceAtLeast(0)
            Label("${vm.fmtTime(p.start)} – ${vm.fmtTime(p.end)}" + when {
                airing -> " · $left min left"
                p.start > now -> " · " + (if (vm.dayLabel(p.start) != "Today") vm.dayLabel(p.start) else "starts in " + (if (untilStart >= 60) "${untilStart / 60} h ${untilStart % 60} min" else "$untilStart min"))
                else -> " · already aired · OK plays the channel live"
            }, size = 12.sp, color = if (airing) C.Accent else C.Soft)
            if (airing) {
                val frac = ((now - p.start).toFloat() / (p.end - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(C.Line)) {
                    Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(C.Accent))
                }
            }
            p.subtitle?.let { Label(it, size = 12.sp, color = C.Soft, lines = 2) }
        }
        following?.let { Label("Next ${vm.fmtTime(it.start)} · ${it.title}", size = 12.sp, color = C.Muted) }
    }
}

/** "Suggested near Fargo, ND": local channels from the postal code that aren't favorites yet. */
@Composable
private fun LocalSuggestions(vm: AppViewModel) {
    val list = vm.suggestions()
    val rowState = rememberLazyListState()
    // Focus handles: each suggestion's ＋ Add to List, and Hide suggestions.
    val addFr = remember { HashMap<String, FocusRequester>() }
    fun addFor(key: String) = addFr.getOrPut(key) { FocusRequester() }
    val hideFr = remember { FocusRequester() }
    // #18: adding a suggestion to a list (or ✕) takes it out of this row, and the highlight went with it to the
    // top-left of the screen. It goes to the next suggestion (the one before when it was the last), back to the
    // same one when the picker was closed without adding it, or to the channels when none are left.
    LaunchedEffect(vm.listPickerKey, vm.suggestionReturn) {
        val (opened, next) = vm.suggestionReturn ?: return@LaunchedEffect
        if (vm.listPickerKey != null) return@LaunchedEffect // the picker is still open
        vm.suggestionLandedAt = android.os.SystemClock.uptimeMillis()
        vm.suggestionReturn = null
        val keys = vm.suggestions().map { it.key }
        val target = when {
            opened in keys -> opened
            next != null && next in keys -> next
            else -> keys.firstOrNull()
        }
        if (target == null) { vm.suggestionsFocused = false; vm.focusGuideList(); return@LaunchedEffect }
        val i = keys.indexOf(target)
        val vis = rowState.layoutInfo.visibleItemsInfo
        if (vis.none { it.index == i && it.offset >= 0 }) rowState.scrollToItem(i)
        focusWhenReady(vm) { runCatching { addFor(target).requestFocus() }.isSuccess }
    }
    if (list.isEmpty()) return
    fun neighbour(i: Int) = (list.getOrNull(i + 1) ?: list.getOrNull(i - 1))?.key
    Column(
        Modifier.onFocusChanged { vm.suggestionsFocused = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("Suggested near ${vm.suggestionPlace()}", size = 13.sp, color = C.Text, weight = FontWeight.Bold)
            Label("from your postal code · ${list.size}", size = 12.sp, modifier = Modifier.weight(1f))
            // #17: Down goes to the suggestion at the start of the row (it's far to the right of the cards).
            TvButton("Hide suggestions", modifier = Modifier.focusRequester(hideFr).focusProperties {
                down = list.getOrNull(rowState.firstVisibleItemIndex)?.let { addFor(it.key) } ?: FocusRequester.Default
            }) {
                vm.suggestionsFocused = false
                vm.setShowSuggestions(false)
                vm.focusGuideList() // the row is gone: to the channels, not the top-left
            }
        }
        LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(list, key = { _, s -> s.key }) { i, s ->
                val c = vm.channel(s.key) ?: return@itemsIndexed
                Row(
                    Modifier.width(300.dp).height(60.dp).clip(RoundedCornerShape(10.dp)).background(C.Surface).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ChannelBadge(vm.channelName(c), c.logo, 28.dp)
                    Column(Modifier.weight(1f)) {
                        Label(vm.channelName(c), size = 13.sp, color = C.Text, weight = FontWeight.SemiBold)
                        Label(listOf(s.reason, vm.playlistName(c)).filter { it.isNotBlank() }.joinToString(" · "), size = 12.sp)
                    }
                    // #17: Up from a suggestion reaches Hide suggestions (it isn't straight above most cards).
                    TvButton("＋ Add to List", modifier = Modifier.focusRequester(addFor(s.key)).focusProperties { up = hideFr }.testTag("sugg-add-${s.key}")) {
                        vm.suggestionReturn = s.key to neighbour(i)
                        vm.listPickerKey = s.key
                    }
                    TvButton("✕", modifier = Modifier.focusProperties { up = hideFr }.testTag("sugg-x-${s.key}")) {
                        vm.suggestionReturn = s.key to neighbour(i)
                        vm.dismissSuggestion(s.key)
                    }
                }
            }
        }
    }
}

/** Menu on a category in the left navigation: rename, move, hide. */
@Composable
fun GroupOptionsDialog(vm: AppViewModel) {
    val raw = vm.groupMenu ?: return
    var renaming by remember(raw) { mutableStateOf(false) }
    var sorting by remember(raw) { mutableStateOf(false) }
    if (renaming) {
        RenameDialog("Rename category", vm.groupName(raw), onDismiss = { renaming = false }) { vm.renameGroup(raw, it); renaming = false; vm.groupMenu = null }
        return
    }
    val pl = vm.activePlaylist()
    if (sorting && pl != null) {
        SortDialog("Sort channels", "For every category in ${pl.name}, on every profile and TV.", listOf(SORT_PROVIDER, SORT_AZ, SORT_MANUAL), vm.channelSortOf(pl.id), vm,
            onDismiss = { sorting = false }) { vm.setChannelSort(pl.id, it); sorting = false; vm.groupMenu = null }
        return
    }
    val all = vm.groups(includeHidden = true)
    val pos = all.indexOfFirst { it.raw == raw }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.groupMenu = null },
        containerColor = C.Surface,
        title = { Text(vm.groupName(raw), color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Category ${pos + 1} of ${all.size} · ${all.getOrNull(pos)?.count ?: 0} channels", size = 13.sp, lines = Int.MAX_VALUE, color = C.Soft)
                OptionRow("✎  Rename") { renaming = true }
                OptionRow("⇅  Re-order") { vm.groupMenu = null; vm.movingGroup = raw }
                if (pl != null) OptionRow("↕  Sort channels: " + vm.sortLabel(vm.channelSortOf(pl.id))) { sorting = true }
                OptionRow("⊘  Hide category") { vm.toggleHidden(raw); vm.groupMenu = null }
            }
        },
        confirmButton = { TvButton("Done", primary = true) { vm.groupMenu = null } },
    )
}

/** Pick how channels (or a list) are sorted; ✓ marks the current choice. */
@Composable
fun SortDialog(title: String, note: String, modes: List<String>, current: String, vm: AppViewModel, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.Surface,
        title = { Text(title, color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(note, size = 13.sp, lines = Int.MAX_VALUE, color = C.Soft)
                modes.forEach { m ->
                    Box(if (m == current) Modifier.focusRequester(first) else Modifier) {
                        OptionRow((if (m == current) "✓  " else "     ") + vm.sortLabel(m) + when (m) { SORT_AZ -> " (by the name shown)"; SORT_MANUAL -> " (your order)"; else -> "" }) { onPick(m) }
                    }
                }
            }
        },
        confirmButton = { TvButton("Cancel") { onDismiss() } },
    )
    LaunchedEffect(Unit) { focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess } }
}

@Composable
fun OptionRow(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Focusable(Modifier.fillMaxWidth().height(44.dp).then(modifier), color = C.Surface2, focusedColor = C.FocusRaised, onClick = onClick) {
        Label(label, size = 15.sp, color = C.Text, weight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 14.dp))
    }
}

/** TV Guide search: matching channels, then matching programs (on now or later), in this playlist and Favorites. */
@Composable
private fun GuideSearchResults(vm: AppViewModel, modifier: Modifier) {
    // Searched in the view model: this playlist in memory, the others in the database (only matches kept).
    LaunchedEffect(vm.guideQuery, vm.channels, vm.guide) { vm.runGuideSearch(vm.guideQuery) }
    // Search over: let go of the other playlists' matches.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.endGuideSearch() } }
    val chHits = vm.guideSearchHits.channels
    val progHits = vm.guideSearchHits.programs
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        item { SectionTitle("Channels (${chHits.size})", Modifier.padding(start = 4.dp, top = 4.dp)) }
        if (chHits.isEmpty()) item { Label("No channels match.", size = 13.sp, modifier = Modifier.padding(start = 4.dp)) }
        itemsIndexed(chHits, key = { i, c -> "c$i-${c.key}" }) { _, c ->
            val now = vm.nowNext(c).first
            Focusable(Modifier.fillMaxWidth().height(50.dp), onMenu = { vm.menuProgram = null; vm.channelMenu = c.key }, onClick = { vm.tuneAnywhere(c.key) }) {
                Spacer(Modifier.width(8.dp))
                ChannelBadge(vm.channelName(c), c.logo, 32.dp)
                Column(Modifier.padding(horizontal = 10.dp).weight(1f)) {
                    Label(vm.channelName(c) + if (vm.isFavorite(c.key)) "  ★" else "", size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                    Label(listOf(vm.groupName(c.group), vm.playlistName(c), now?.let { "Now: ${it.title}" } ?: "").filter { it.isNotBlank() }.joinToString(" · "), size = 12.sp)
                }
                Label(if (vm.isPreviewing(c.key)) "▶ Full screen" else "▶ Preview", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
            }
        }
        item { SectionTitle("Programs (${progHits.size})", Modifier.padding(start = 4.dp, top = 12.dp)) }
        if (progHits.isEmpty()) item { Label("No programs in the guide match.", size = 13.sp, modifier = Modifier.padding(start = 4.dp)) }
        itemsIndexed(progHits, key = { i, _ -> "p$i" }) { _, (c, p) ->
            val onNow = vm.now >= p.start
            Focusable(Modifier.fillMaxWidth().height(50.dp), onClick = { vm.tuneAnywhere(c.key) }) {
                Label(if (onNow) "On now" else "${vm.dayLabel(p.start)} ${vm.fmtTime(p.start)}", size = 12.sp, color = if (onNow) C.Accent else C.Soft, weight = FontWeight.Bold, modifier = Modifier.width(120.dp).padding(start = 12.dp))
                Column(Modifier.weight(1f)) {
                    Label((if (p.isNew) "NEW · " else "") + p.title + (p.subtitle?.let { " · $it" } ?: ""), size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                    Label(vm.channelName(c) + " · " + vm.fmtTime(p.start) + " – " + vm.fmtTime(p.end), size = 12.sp)
                }
                Label(if (onNow) "▶ Tune in" else "▶ Channel", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
            }
        }
    }
}
