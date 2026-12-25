package com.avidviewer.tv.ui

import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.R
import kotlinx.coroutines.delay

/** Simple outline icons (24×24) drawn from path data, so no icon library is needed. */
object NavIcons {
    private fun icon(name: String, d: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = PathParser().parsePathString(d).toNodes(),
            stroke = SolidColor(Color.White), strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()

    val Search = icon("search", "M11 4a7 7 0 1 0 0 14a7 7 0 1 0 0-14z M20 20l-4.2-4.2")
    val Favorites = icon("favorites", "M12 3l2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3 6.5 20.2l1-6.2L3 9.6l6.2-.9z")
    val Live = icon("live", "M3 7h18v12H3z M8 3l4 4 4-4")
    val Guide = icon("guide", "M3 4h18v16H3z M3 10h18 M9 10v10")
    val Continue = icon("continue", "M3.5 12a8.5 8.5 0 1 0 2.5-6 M3 3.5v4.5h4.5 M12 7.5v4.5l3 2")
    val Sports = icon("sports", "M8 21h8 M12 17v4 M7 4h10v5a5 5 0 0 1-10 0z M17 5h3v2a3 3 0 0 1-3 3 M7 5H4v2a3 3 0 0 0 3 3")
    val Discover = icon("discover", "M12 3l1.8 4.7 4.7 1.8-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8z M19 15l.8 2.2 2.2.8-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z")
    val Movies = icon("movies", "M3 4h18v16H3z M7 4v16 M17 4v16 M3 9h4 M3 15h4 M17 9h4 M17 15h4")
    val Series = icon("series", "M4 8h16v12H4z M7 4h10 M10 12l5 2-5 2z")
    val Manage = icon("manage", "M4 7h10 M18 7h2 M4 17h4 M12 17h8 M16 5v4 M10 15v4")
    val Playlists = icon("playlists", "M4 6h12 M4 12h12 M4 18h8 M18 15v6 M15 18h6")
    val Location = icon("location", "M12 21s-7-6.2-7-11.5a7 7 0 0 1 14 0C19 14.8 12 21 12 21z M12 7a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z")
    val Privacy = icon("privacy", "M12 3l8 3v6c0 4.5-3.4 8.3-8 9-4.6-.7-8-4.5-8-9V6z")
    val Storage = icon("storage", "M4 5h16v5H4z M4 14h16v5H4z M8 7.5h.01 M8 16.5h.01")
    val Profiles = icon("profiles", "M9 4.5a3.5 3.5 0 1 0 0 7a3.5 3.5 0 1 0 0-7z M2.5 20c.8-3.5 3.4-5.5 6.5-5.5s5.7 2 6.5 5.5 M17 6.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z M16 14.6c2.6.2 4.6 2 5.3 4.9")
    val Settings = icon("settings", "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z M12 2v3 M12 19v3 M4.2 4.2l2.1 2.1 M17.7 17.7l2.1 2.1 M2 12h3 M19 12h3 M4.2 19.8l2.1-2.1 M17.7 6.3l2.1-2.1")
}

// Nov 26, 2026 (owner): this order; Continue watching joins the menu and the TV Guide is called Live TV.
private val MENU = listOf(
    Triple(Screen.SEARCH, "Search", NavIcons.Search),
    Triple(Screen.CONTINUE, "Continue watching", NavIcons.Continue),
    Triple(Screen.DISCOVER, "Discover", NavIcons.Discover),
    Triple(Screen.SPORTS, "Sports", NavIcons.Sports),
    Triple(Screen.GUIDE, "Live TV", NavIcons.Guide),
    Triple(Screen.SERIES, "Series", NavIcons.Series),
    Triple(Screen.MOVIES, "Movies", NavIcons.Movies),
    Triple(Screen.SETTINGS, "Settings", NavIcons.Settings),
)

/** Main menu. Full width with labels at the top level; icons only once a choice is made (labels return while it has focus). */
@Composable
fun NavRail(vm: AppViewModel, hidden: Boolean = false) {
    // Nov 28, 2026: hidden inside Live TV, Movies and Series (board 67): kept in place with no width, and it can't
    // take the highlight, so the layers beside it behave as before.
    if (hidden) { androidx.compose.foundation.layout.Box(Modifier.width(0.dp).fillMaxHeight().focusProperties { canFocus = false }); return }
    var railFocused by remember { mutableStateOf(false) }
    val expanded = vm.navMode == NavMode.FULL || railFocused
    // A Kids profile has no Discover, Sports or Settings.
    val menu = remember(vm.kidsMode) { MENU.filter { vm.screenAllowed(it.first) } }
    val requesters = remember(menu) { menu.map { FocusRequester() } }

    LaunchedEffect(vm.navMode, menu) {
        if (vm.navMode == NavMode.FULL) {
            val i = menu.indexOfFirst { it.first == vm.screen }.coerceAtLeast(0)
            focusWhenReady(vm) { runCatching { requesters[i].requestFocus() }.isSuccess }
        }
    }

    Column(
        Modifier.width(if (expanded) 176.dp else 60.dp).fillMaxHeight().background(C.Rail)
            .onFocusChanged { railFocused = it.hasFocus }
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)) {
            Image(painterResource(R.drawable.logo), contentDescription = "Avid Viewer", modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)))
            if (expanded) {
                Spacer(Modifier.width(8.dp))
                Text("Avid Viewer", color = C.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        // Who's watching: opens the profile switcher (only with more than one profile).
        if (vm.profiles.multiple) {
            Focusable(
                modifier = Modifier.fillMaxWidth().height(44.dp).padding(bottom = 4.dp),
                color = Color.Transparent, focusedColor = C.FocusRaised,
                onClick = { vm.profileSwitcher = true },
            ) {
                ProfileAvatar(vm.profile, 30.dp, Modifier.padding(start = 6.dp))
                if (expanded) Column(Modifier.padding(start = 10.dp)) {
                    Text(vm.profile.name, color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text("Switch profile", color = C.Soft, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        menu.forEachIndexed { i, (s, label, icon) ->
            val active = vm.screen == s
            Focusable(
                modifier = Modifier.fillMaxWidth().height(36.dp).focusRequester(requesters[i]).activePath(active)
                    .onPreviewKeyEvent { e ->
                        e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight && e.nativeKeyEvent.repeatCount == 0 && active && vm.railIntoScreen()
                    },
                color = if (active) C.Surface2 else Color.Transparent,
                focusedColor = C.FocusRaised,
                onClick = { vm.navSelect(s) },
            ) {
                Icon(icon, contentDescription = if (expanded) null else label, tint = if (active) C.Accent else C.Soft, modifier = Modifier.padding(start = 10.dp).size(20.dp))
                if (expanded) {
                    Text(
                        label, color = if (active) C.Text else C.Soft, fontSize = 14.sp, maxLines = 1,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
            if (s == Screen.CONTINUE || s == Screen.MOVIES) Spacer(Modifier.height(4.dp))
        }
        // Dec 21, 2026 (owner): at the bottom of the menu this was squeezed into a yellow pill with no readable text. It
        // sits right under the menu now, says what it is, and opens Settings › Updates & about on Download and install.
        if (expanded) vm.update?.let {
            TvButton(if (vm.updateReady) "Install update" else "Update available", primary = true, modifier = Modifier.padding(top = 8.dp).testTag("rail-update")) { vm.openUpdateSettings() }
        }
        Spacer(Modifier.weight(1f))
        if (vm.prefs.showClock) {
            Column(Modifier.padding(start = 4.dp)) {
                Text(vm.fmtTime(vm.now), color = C.Text, fontSize = if (expanded) 22.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (expanded) Label(vm.fmtDate(vm.now))
            }
        }
        if (expanded) {
            vm.weatherLine()?.let { Label(it, size = 13.sp, color = C.Soft, lines = 2, modifier = Modifier.padding(start = 4.dp, top = 6.dp)) }
        }
    }
}

/** Second level on Live TV / TV Guide: every playlist, each expandable to its categories. */
@Composable
fun PlaylistTree(vm: AppViewModel) {
    val active = vm.activePlaylist()?.id
    val first = remember { FocusRequester() }
    // One Live TV: one entry for every playlist together (its categories are the joined ones).
    val treePlaylists = if (vm.oneLive) listOfNotNull(vm.activePlaylist()) else vm.livePlaylists
    /** The keys of the list's items, in order: the same keys the items below are given. */
    fun treeKeys(): List<String> = buildList {
        add("tfav"); if (vm.recordingShown) add("trec"); vm.shownLists.forEach { add("tl-" + it.id) }; add("ttitle")
        if (vm.livePlaylists.isEmpty()) add("tempty")
        treePlaylists.forEach { p ->
            add("pl-" + p.id)
            if (vm.expandedPlaylist == p.id) {
                val groups = if (p.id == active) vm.groups() else vm.playlistGroups[p.id]
                if (groups == null) add("ld-" + p.id) else groups.forEach { add("g-" + p.id + "-" + it.raw) }
            }
        }
    }
    // R-4: opens scrolled to the category being come back from, instead of drawing from the top and jumping.
    val treeState = remember {
        val k = vm.navFocusKey
        val item = if (k == null) -1 else treeKeys().indexOf(when { k == FAV_GROUP -> "tfav"; k == REC_KEY -> "trec"; isListGroup(k) -> "tl-" + k.removePrefix(LIST_PREFIX); else -> "g-$active-$k" })
        androidx.compose.foundation.lazy.LazyListState(if (item > 3) item - 3 else 0)
    }
    // Leaving the screen while it had the highlight must not leave "in the playlist list" set (NAV-03):
    // Left would then act as Back from somewhere else entirely.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.inPlaylistTree = false } }
    LaunchedEffect(Unit) {
        // Coming back from a category: that category takes the highlight instead (see below).
        val k = vm.navFocusKey
        if (k != null) {
            // Found by key in the list's own item keys (no counting of header rows, NAV-13). Nov 28, 2026: the
            // playlist's categories may still be loading: wait for them (up to ~2 s) instead of going to the top.
            val want = when { k == FAV_GROUP -> "tfav"; k == REC_KEY -> "trec"; isListGroup(k) -> "tl-" + k.removePrefix(LIST_PREFIX); else -> "g-$active-$k" }
            vm.trail("tree want=$want keys=${treeKeys().size}")
            for (f in 0 until 120) {
                val item = treeKeys().indexOf(want)
                if (f == 0 || item >= 0) vm.trail("tree f$f item=$item")
                if (item >= 0) { launch { treeState.scrollToItem((item - 3).coerceAtLeast(0)) }; return@LaunchedEffect }
                if (treeKeys().none { it.startsWith("ld-") } && f > 2) break
                androidx.compose.runtime.withFrameNanos { }
            }
            vm.navFocusKey = null
        }
        focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess }
    }
    LazyColumn(
        Modifier.width(250.dp).fillMaxHeight().background(C.Bg).onFocusChanged { vm.inPlaylistTree = it.hasFocus },
        state = treeState,
        contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "tfav") {
            Focusable(
                modifier = Modifier.fillMaxWidth().height(44.dp).navFocusTarget(vm, FAV_GROUP),
                color = C.Surface,
                onMenu = { vm.listMenu = FAV_GROUP },
                onClick = { vm.ensureFavoriteData(); vm.chooseGroup(active ?: "", FAV_GROUP) },
            ) {
                Text("★", color = C.Accent, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp, end = 8.dp))
                Column(Modifier.weight(1f)) {
                    Label("My List", size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                    Label("${vm.prefs.favorites.size} channels · all playlists", size = 12.sp)
                }
            }
        }
        if (vm.recordingShown) item(key = "trec") {
            Focusable(Modifier.fillMaxWidth().height(44.dp).navFocusTarget(vm, REC_KEY).testTag("tree-recordings"), color = C.Surface, onClick = { vm.openRecordings() }) {
                Text("●", color = C.Live, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp, end = 8.dp))
                Column(Modifier.weight(1f)) {
                    Label("Recordings", size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                    Label(recordingsLine(vm), size = 12.sp)
                }
            }
        }
        items(vm.shownLists, key = { "tl-" + it.id }) { l ->
            val g = LIST_PREFIX + l.id
            Focusable(
                modifier = Modifier.fillMaxWidth().height(44.dp).navFocusTarget(vm, g),
                color = C.Surface,
                onMenu = { vm.listMenu = g },
                onClick = { vm.ensureFavoriteData(); vm.chooseGroup(active ?: "", g) },
            ) {
                Text("☰", color = C.Accent, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp, end = 8.dp))
                Column(Modifier.weight(1f)) {
                    Label(l.name, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                    Label("${l.keys.size} channels · your list", size = 12.sp)
                }
            }
        }
        item(key = "ttitle") { SectionTitle("Playlists", Modifier.padding(start = 6.dp, top = 10.dp, bottom = 6.dp)) }
        if (vm.livePlaylists.isEmpty()) item(key = "tempty") { Label(if (vm.playlists.isEmpty()) "No playlists yet. Add one in Settings › Playlists." else "No playlist has live TV switched on. Turn it on in Settings › Playlists.", size = 13.sp, lines = 3) }
        treePlaylists.forEach { p ->
            val open = vm.expandedPlaylist == p.id
            item(key = "pl-" + p.id) {
                Focusable(
                    modifier = Modifier.fillMaxWidth().height(44.dp).then(if (p.id == active) Modifier.focusRequester(first) else Modifier).activePath(p.id == active),
                    color = if (open || p.id == active) C.Surface2 else C.Surface,
                    onClick = { vm.togglePlaylist(p.id) },
                ) {
                    Glyph(if (open) "▾" else "▸", C.Accent, 14.sp, Modifier.padding(start = 10.dp, end = 8.dp))
                    Column(Modifier.weight(1f)) {
                        Label(if (vm.oneLive) "All playlists" else p.name, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                        if (vm.oneLive) Label("${vm.livePlaylists.size} playlists as one", size = 12.sp, color = C.Accent)
                        else if (p.id == active) Label("Active", size = 12.sp, color = C.Accent)
                    }
                }
            }
            if (open) {
                val groups = if (p.id == active) vm.groups() else vm.playlistGroups[p.id]
                if (groups == null) item(key = "ld-" + p.id) { Label("Loading…", size = 12.sp, modifier = Modifier.padding(start = 30.dp)) }
                else items(groups, key = { "g-" + p.id + "-" + it.raw }) { g ->
                    Focusable(
                        modifier = Modifier.fillMaxWidth().padding(start = 18.dp).height(36.dp).navFocusTarget(vm, if (p.id == active) g.raw else null),
                        color = C.Bg,
                        onClick = { vm.chooseGroup(p.id, g.raw) },
                    ) {
                        Label(g.name, size = 13.sp, color = C.Soft, modifier = Modifier.padding(start = 10.dp).weight(1f))
                        Label("${g.count}", size = 12.sp, modifier = Modifier.padding(end = 10.dp))
                    }
                }
            }
        }
    }
}

private fun recordingsLine(vm: AppViewModel): String {
    val r = vm.recordings
    return if (r.active != null) "Recording now" else if (r.planned.isNotEmpty()) "${r.planned.size} set to record" else r.list?.let { if (it.isEmpty()) "Nothing yet" else "${it.size} recorded" } ?: "Shows you recorded"
}

/** Third level: the menu is hidden and the active playlist's categories are the left navigation. */
@Composable
fun GroupNav(vm: AppViewModel) {
    val groups = vm.groups()
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.inGroupNav = false } }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    /** The keys of the list's items, in order: the same keys the items below are given. */
    fun navKeys(): List<String> = buildList {
        // Nov 29, 2026 (owner): like Movies and Series: Search, My List, your lists, then the categories.
        add("search"); add("fav"); if (vm.recordingShown) add("rec"); vm.shownLists.forEach { add("list-" + it.id) }
        add("newlist"); add("title"); groups.forEach { add("g:" + it.raw) }
    }
    // R-4: a current category further down than a screenful opens already scrolled to it (it used to draw from the
    // top and then jump there). Nearer the top nothing changes: it's on screen either way.
    val navState = remember {
        val k = vm.navFocusKey ?: vm.selectedGroup
        val item = k?.let { navKeys().indexOf(when { it == FAV_GROUP -> "fav"; it == REC_KEY -> "rec"; isListGroup(it) -> "list-" + it.removePrefix(LIST_PREFIX); else -> "g:$it" }) } ?: -1
        androidx.compose.foundation.lazy.LazyListState(if (item >= 12) item - 3 else 0)
    }
    // Re-order mode: keep the moving category on screen as it moves.
    val moving = vm.movingGroup
    LaunchedEffect(moving, groups.indexOfFirst { it.raw == moving }) {
        if (moving == null) return@LaunchedEffect
        val idx = groups.indexOfFirst { it.raw == moving }
        if (idx < 0) return@LaunchedEffect
        val item = navKeys().indexOf("g:$moving")
        val vis = navState.layoutInfo.visibleItemsInfo.map { it.index }
        if (vis.isNotEmpty() && (item <= vis.first() || item >= vis.last())) navState.scrollToItem((item - 3).coerceAtLeast(0))
    }
    val wrap = rememberListWrap(navState)
    // Back/Left from the guide: bring the current category into view (it then takes the highlight itself).
    LaunchedEffect(vm.navFocusKey) {
        val k = vm.navFocusKey ?: return@LaunchedEffect
        // Found by key in the list's own item keys (no counting of header rows, NAV-13).
        val item = navKeys().indexOf(when { k == FAV_GROUP -> "fav"; k == REC_KEY -> "rec"; isListGroup(k) -> "list-" + k.removePrefix(LIST_PREFIX); else -> "g:$k" })
            .coerceAtLeast(0)
        val vis = navState.layoutInfo.visibleItemsInfo.map { it.index }
        if (vis.isEmpty() || item < vis.first() || item > vis.last()) scope.launch { navState.scrollToItem((item - 3).coerceAtLeast(0)) }
    }
    LazyColumn(
        state = navState,
        modifier = Modifier.width(210.dp).fillMaxHeight().background(C.Rail).onFocusChanged { vm.inGroupNav = it.hasFocus }.dimWhenInactive(),
        contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "search") {
            // Search sits with the categories it searches; results replace the guide.
            var text by remember(vm.guideQuery.isBlank()) { mutableStateOf(vm.guideQuery) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Nov 29, 2026 (owner): drawn like Search in Movies, Series and the main menu (a row, the plain icon).
                TvField("Search", text, modifier = Modifier.fillMaxWidth().wrapEnds(wrap, isFirst = true, isLast = false).testTag("nav-search"), imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                    navIcon = NavIcons.Search, onSubmit = { vm.guideQuery = text.trim() }) { text = it; vm.typeGuideQuery(it) } // results as you type
                if (vm.guideQuery.isNotBlank()) TvButton("✕  Clear search", modifier = Modifier.fillMaxWidth()) { text = ""; vm.guideQuery = "" }
            }
        }
        item(key = "fav") {
            val on = vm.selectedGroup == FAV_GROUP
            Focusable(
                modifier = Modifier.fillMaxWidth().height(38.dp).navFocusTarget(vm, FAV_GROUP).rightIntoGuide(vm, FAV_GROUP).activePath(on),
                color = if (on) C.Surface2 else Color.Transparent,
                onMenu = { vm.listMenu = FAV_GROUP },
                onClick = { vm.ensureFavoriteData(); vm.chooseGroup(vm.activePlaylist()?.id ?: "", FAV_GROUP) },
            ) {
                Glyph("★", C.Accent, 14.sp, Modifier.padding(start = 10.dp, end = 6.dp))
                Label("My List", size = 14.sp, color = if (on) C.Text else C.Accent, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Label("${vm.prefs.favorites.size}", size = 12.sp, modifier = Modifier.padding(end = 10.dp))
            }
        }
        if (vm.recordingShown) item(key = "rec") {
            Focusable(
                modifier = Modifier.fillMaxWidth().height(38.dp).navFocusTarget(vm, REC_KEY).testTag("nav-recordings")
                    // ▶ opens it, as it does a category.
                    .onPreviewKeyEvent { e -> (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight && e.nativeKeyEvent.repeatCount == 0).also { if (it) vm.openRecordings() } },
                color = Color.Transparent, onClick = { vm.openRecordings() },
            ) {
                Glyph("●", C.Live, 14.sp, Modifier.padding(start = 10.dp, end = 6.dp))
                Label("Recordings", size = 14.sp, color = C.Accent, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                vm.recordings.list?.size?.let { Label("$it", size = 12.sp, modifier = Modifier.padding(end = 10.dp)) }
            }
        }
        items(vm.shownLists, key = { "list-" + it.id }) { l ->
            val g = LIST_PREFIX + l.id
            val on = vm.selectedGroup == g
            Focusable(
                modifier = Modifier.fillMaxWidth().height(38.dp).navFocusTarget(vm, g).rightIntoGuide(vm, g).activePath(on),
                color = if (on) C.Surface2 else Color.Transparent,
                onMenu = { vm.listMenu = g },
                onClick = { vm.ensureFavoriteData(); vm.chooseGroup(vm.activePlaylist()?.id ?: "", g) },
            ) {
                Glyph("☰", C.Accent, 14.sp, Modifier.padding(start = 10.dp, end = 6.dp))
                Label(l.name, size = 14.sp, color = if (on) C.Text else C.Accent, weight = if (on) FontWeight.Bold else FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Label("${l.keys.size}", size = 12.sp, modifier = Modifier.padding(end = 10.dp))
            }
        }
        item(key = "newlist") {
            var naming by remember { mutableStateOf(false) }
            if (naming) NewListDialog(vm) { naming = false }
            Focusable(Modifier.fillMaxWidth().height(34.dp), color = Color.Transparent, onClick = { naming = true }) {
                Label("＋ New list", size = 13.sp, color = C.Muted, modifier = Modifier.padding(start = 10.dp))
            }
        }
        item(key = "title") { SectionTitle(if (vm.oneLive) "Categories" else vm.activePlaylist()?.name ?: "Categories", Modifier.padding(start = 6.dp, top = 8.dp, bottom = 6.dp)) }
        items(groups, key = { "g:" + it.raw }) { g ->
            val on = g.raw == vm.selectedGroup
            val isMoving = g.raw == moving
            val fr = remember { FocusRequester() }
            var hasFocus by remember { mutableStateOf(false) }
            LaunchedEffect(isMoving, groups.indexOf(g)) {
                if (isMoving) focusWhenReady(vm, frames = 30, isFocused = { hasFocus }) { runCatching { fr.requestFocus() }.isSuccess }
            }
            Focusable(
                modifier = Modifier.fillMaxWidth().height(38.dp).focusRequester(fr).onFocusChanged { hasFocus = it.isFocused }.navFocusTarget(vm, g.raw).then(if (!isMoving) Modifier.rightIntoGuide(vm, g.raw) else Modifier).activePath(on && !isMoving)
                    .then(if (!isMoving) Modifier.wrapEnds(wrap, isFirst = false, isLast = g == groups.last()) else Modifier)
                    .then(if (isMoving) Modifier.border(2.dp, C.AccentFocus, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) else Modifier)
                    .onPreviewKeyEvent { e ->
                        if (!isMoving) return@onPreviewKeyEvent false
                        // While re-ordering, the remote moves this category instead of the highlight.
                        reorderKeys(e, onMove = { vm.moveGroupBy(g.raw, it) }, onTop = { vm.moveGroupTo(g.raw, 0) },
                            onBottom = { vm.moveGroupTo(g.raw, Int.MAX_VALUE) }, onDone = { vm.movingGroup = null })
                    },
                color = if (isMoving) C.Surface2 else if (on) C.Surface2 else Color.Transparent,
                onMenu = { if (!isMoving) vm.groupMenu = g.raw },
                onClick = { if (isMoving) vm.movingGroup = null else vm.chooseGroup(vm.activePlaylist()?.id ?: "", g.raw) },
            ) {
                if (isMoving) Label("⇅", size = 14.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
                Label(g.name, size = 14.sp, color = if (on || isMoving) C.Text else C.Soft, weight = if (on || isMoving) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(start = 10.dp).weight(1f))
                Label(if (isMoving) "${groups.indexOf(g) + 1}/${groups.size}" else "${g.count}", size = 12.sp, color = if (isMoving) C.Accent else C.Muted, modifier = Modifier.padding(end = 10.dp))
            }
        }
    }
}


/**
 * ▶ on a category (or ★ Favorites, a list) in the category list goes into the guide (Nov 15): to the first channel
 * on screen for the category being shown (its scroll kept), or opens another category as OK does. Before,
 * ▶ landed on the day strip at the top.
 */
fun Modifier.rightIntoGuide(vm: AppViewModel, group: String): Modifier = this.then(Modifier.onPreviewKeyEvent { e ->
    if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown || e.key != androidx.compose.ui.input.key.Key.DirectionRight || e.nativeKeyEvent.repeatCount != 0) return@onPreviewKeyEvent false
    vm.intoGuide(group); true
})
