package com.avidviewer.tv.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.VodItem
import kotlinx.coroutines.delay

/** Movies or Series: categories on the left, posters on the right, details page on OK. */
@Composable
fun VodScreen(vm: AppViewModel, kind: String) {
    val detail = vm.vodDetail
    if (detail != null && (detail.kind == "series") == (kind == "series")) {
        VodDetail(vm, detail)
        return
    }
    val title = if (kind == "series") "Series" else "Movies"
    LaunchedEffect(Unit) { vm.ensureVod(); vm.refreshPlexPlaces() }
    val src = vm.vodPlaylist()
    val all = vm.vodOf(kind)
    if (all.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(30.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = C.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            val playlists = "Playlists" to { vm.navSelect(Screen.PLAYLISTS) }
            when {
                src == null -> StateMessage(StateKind.EMPTY, "Movies & series are off", "Turn them on for a playlist in Settings › Playlists.", action = playlists)
                vm.vodLoading || vm.vodOfLoading(kind) -> StateMessage(StateKind.LOADING, "Loading ${title.lowercase()}…", vm.status)
                vm.vodError != null -> StateMessage(StateKind.ERROR, "Couldn't load ${title.lowercase()}", vm.vodError, retry = { vm.ensureVod(refresh = true) }, action = playlists)
                else -> StateMessage(StateKind.EMPTY, "No ${title.lowercase()} yet", "If your provider offers them, choose Refresh in Settings › Playlists.", action = playlists)
            }
        }
        return
    }
    val current = vm.vodCategory[kind] ?: "All"
    // Nov 26, 2026 (owner): Search first, then My List and Recently added, then the categories or genres (Trending,
    // Top rated first); Nov 29, 2026 (owner): All at the bottom. (Continue watching is on the main menu now.)
    val specials = listOf("My List" to -1, "Recently added" to -1)
    val cats = vm.vodCategories(kind) + ("All" to all.size)
    // Sorting by genre: titles not looked up yet are looked up while Movies or Series is open (and after).
    LaunchedEffect(kind, vm.genresOn(), vm.vodVersion) { vm.startGenreLookups() }
    val vq = (vm.vodQuery[kind] ?: "").trim()
    // Near matches (a typo, a word left out) when few titles hold every word; looked up after a short pause.
    LaunchedEffect(kind, vq, vm.vodVersion) { if (vq.length >= 2) { kotlinx.coroutines.delay(300); vm.loadVodNear(kind, vq) } }
    val items = if (vq.isNotBlank()) vm.vodSearch(kind, vq) else vm.vodItems(kind)

    // R-4: the category list opens scrolled to the category being shown (it used to start at the top on every visit).
    val catState = remember(kind) {
        val si = specials.indexOfFirst { it.first == current }
        val row = if (si >= 0) 2 + si else cats.indexOfFirst { it.first == current }.let { if (it >= 0) 2 + specials.size + it else 1 }
        androidx.compose.foundation.lazy.LazyListState((row - 2).coerceAtLeast(0))
    }
    // The category rows' highlight handles, by name: Back or Left from the posters goes to the current one.
    val catFrs = remember(kind) { HashMap<String, FocusRequester>() }
    val catWrap = rememberListWrap(catState)
    val allCats = specials + cats
    val catRow: @Composable (String, Int) -> Unit = { name, count ->
                val on = name == current
                val special = name == "All" || specials.any { it.first == name }
                val isMoving = vm.vodMovingCat == (kind to name)
                val fr = remember { androidx.compose.ui.focus.FocusRequester() }
                catFrs[name] = fr
                var hasFocus by remember { mutableStateOf(false) }
                LaunchedEffect(isMoving, cats.indexOfFirst { it.first == name }) {
                    if (isMoving) focusWhenReady(vm, frames = 30, isFocused = { hasFocus }) { runCatching { fr.requestFocus() }.isSuccess }
                }
                Focusable(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp).focusRequester(fr).activePath(on && !isMoving).onFocusChanged { hasFocus = it.isFocused; if (it.isFocused && !special && !on) vm.prefetchVodCategory(kind, name) }
                        .then(if (!isMoving) Modifier.wrapEnds(catWrap, isFirst = false, isLast = name == allCats.last().first) else Modifier)
                        .then(if (on) Modifier.entryFocus(vm, if (kind == "series") Screen.SERIES else Screen.MOVIES) else Modifier)
                        .then(if (isMoving) Modifier.border(2.dp, C.AccentFocus, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) else Modifier)
                        .onPreviewKeyEvent { e ->
                            // ▶ goes to a poster (the details above the Grid's posters would otherwise catch it).
                            if (!isMoving) {
                                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionRight && vm.vodLayout == "grid" && items.isNotEmpty()) { vm.vodPosterFocus++; true } else false
                            }
                            else reorderKeys(e, onMove = { vm.moveVodCatBy(kind, name, it) }, onTop = { vm.moveVodCatTo(kind, name, 0) },
                                onBottom = { vm.moveVodCatTo(kind, name, Int.MAX_VALUE) }, onDone = { vm.vodMovingCat = null })
                        },
                    color = if (on || isMoving) C.Surface2 else Color.Transparent,
                    onMenu = if (special || name == GENRE_CAT + com.avidviewer.tv.data.Catalog.GENRE_PENDING) null else ({ if (!isMoving) vm.vodCatMenu = kind to name }),
                    onClick = { if (isMoving) vm.vodMovingCat = null else vm.chooseVodCategory(kind, name) },
                ) {
                    val shown = if (special) name else vm.vodCatName(kind, name)
                    if (isMoving) Label("⇅", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
                    Label(shown, size = 13.sp, color = if (on || isMoving) C.Text else C.Soft, weight = if (on || isMoving) FontWeight.Bold else FontWeight.Normal, lines = 2, modifier = Modifier.padding(start = 10.dp, top = 4.dp, bottom = 4.dp).weight(1f))
                    if (isMoving) Label("${cats.indexOfFirst { it.first == name } + 1}/${cats.size}", size = 12.sp, color = C.Accent, modifier = Modifier.padding(end = 10.dp))
                    else if (count >= 0) Label("$count", size = 12.sp, modifier = Modifier.padding(end = 10.dp))
                }
            }
    // Back or Left from the posters: the highlight goes to the category being shown, scrolled into view
    // (Left used to land on whichever category was level with the poster).
    LaunchedEffect(vm.vodCatFocus) {
        if (vm.vodCatFocus == 0) return@LaunchedEffect
        val si = specials.indexOfFirst { it.first == current }
        val row = if (si >= 0) 2 + si else cats.indexOfFirst { it.first == current }.let { if (it >= 0) 2 + specials.size + it else 1 }
        val vis = catState.layoutInfo.visibleItemsInfo.map { it.index }
        if (vis.isEmpty() || row <= vis.first() || row >= vis.last()) catState.scrollToItem((row - 2).coerceAtLeast(0))
        focusWhenReady(vm) { runCatching { (catFrs[current] ?: catFrs["All"])!!.requestFocus() }.isSuccess }
    }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.width(220.dp).fillMaxHeight().background(C.Bg).onFocusChanged { if (it.hasFocus) vm.vodOnPoster = false }.dimWhenInactive(),
            state = catState,
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            item { Text(title, color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)) }
            item(key = "vod-search") {
                // Nov 26, 2026 (owner): Search at the top, drawn like Search in the main menu; results replace the grid.
                var text by remember(kind, vq.isBlank()) { mutableStateOf(vq) }
                Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TvField("Search", text, modifier = Modifier.fillMaxWidth().wrapEnds(catWrap, isFirst = true, isLast = false).testTag("vod-search"), imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                        navIcon = NavIcons.Search, onSubmit = { vm.vodQuery = vm.vodQuery + (kind to text.trim()) }) { text = it }
                    if (vq.isNotBlank()) TvButton("✕  Clear search", modifier = Modifier.fillMaxWidth()) { text = ""; vm.vodQuery = vm.vodQuery + (kind to "") }
                }
            }
            items(specials, key = { "c-" + it.first }) { (name, count) -> catRow(name, count) }
            items(cats, key = { "c-" + it.first }) { (name, count) -> catRow(name, count) }
            item { Label("Menu on a category: rename, re-order, hide", size = 11.sp, lines = Int.MAX_VALUE, modifier = Modifier.padding(start = 10.dp, top = 8.dp)) }
        }
        // Layouts (1.4.0, per profile): Grid, Featured (the highlighted title's art and details above the posters)
        // and Showcase (its art fills the screen, with one row of posters along the bottom).
        val layout = vm.vodLayout
        // R-7: starts on the title you were on (Back from its page or the player), not on the first poster, so the
        // big artwork isn't drawn for one title and then swapped.
        var hero by remember(kind, current, vq) { mutableStateOf<VodItem?>(vm.nav[vm.vodPath(kind, current, vq)]?.key?.let { k -> items.firstOrNull { it.key == k } }) }
        val shown = hero ?: items.firstOrNull()
        Box(Modifier.weight(1f).fillMaxHeight()) {
        if (layout == "showcase" && items.isNotEmpty()) VodHero(vm, shown, full = true, modifier = Modifier.fillMaxSize())
        // Nov 18, 2026: the Grid carries the highlighted title's artwork, filling the screen behind the posters and
        // fading into the page, with its name and details above them (Featured is retired).
        if (layout == "grid" && items.isNotEmpty()) GridArt(vm, shown, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 16.dp, top = 14.dp).onFocusChanged { if (it.hasFocus) vm.vodOnPoster = true }) {
            if (layout == "grid" && items.isNotEmpty()) GridDetails(vm, shown, Modifier.fillMaxWidth().height(176.dp).padding(start = 8.dp, bottom = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                Label(if (vq.isNotBlank()) "Results for “$vq”  ·  ${items.size} titles" else "${vm.vodCatName(kind, current)}  ·  ${items.size} titles", size = 14.sp, color = if (layout == "showcase") Color.White.copy(alpha = 0.85f) else C.Soft, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
                // Nov 22, 2026 (owner): a sort in place of the layouts (Grid stays). Lists with their own order (Recently
                // added, Continue watching, My List, Trending, Top rated) keep it.
                val ownOrder = vq.isBlank() && (current in listOf("Recently added", "Continue watching", "My List") ||
                    vm.genreOf(current).let { it == com.avidviewer.tv.data.Catalog.GENRE_TRENDING || it == com.avidviewer.tv.data.Catalog.GENRE_TOP })
                if (!ownOrder && vq.isBlank()) {
                    Label("Sort", size = 13.sp, color = C.Soft)
                    listOf("added" to "Date added", "az" to "A–Z", "rating" to "Rating").forEach { (id, label) ->
                        TvButton(label, selected = vm.vodSort == id, modifier = Modifier.testTag("vod-sort-$id")) { vm.setVodSort(id) }
                    }
                }
                // Nov 24, 2026 (owner): English only (with titles not marked with a language), per profile. Not on My
                // List, Continue watching or search results, which hold what you chose.
                if (vq.isBlank() && current != "Continue watching" && current != "My List") {
                    TvButton(if (vm.vodEnglishOnly) "✓ English only" else "English only", selected = vm.vodEnglishOnly, modifier = Modifier.testTag("vod-english")) { vm.setVodEnglishOnly(!vm.vodEnglishOnly) }
                }
            }
            if (items.isEmpty()) {
                Label(
                    if (vm.vodListLoading(kind)) "Loading…" else when (current) {
                        "My List" -> if (vq.isNotBlank()) "No titles match." else "Nothing in My List yet. Open a title and choose + My List."
                        "Continue watching" -> "Titles you stop part-way through appear here."
                        else -> "No titles in this category."
                    }, size = 14.sp, color = C.Muted, lines = 2,
                )
            } else {
                // Each category (and search) keeps its own place, by title key: coming back, or a list that
                // changed meanwhile (hidden titles, a refresh), lands on the same title (NAV-04).
                val path = vm.vodPath(kind, current, vq)
                val itemsNow by androidx.compose.runtime.rememberUpdatedState(items)
                // Only nearby titles are checked (a long list reads its pages from the database).
                fun findTitle(key: String?, index: Int) = NavStore.find(itemsNow.size, { itemsNow[it].key }, key, index, radius = 300)
                val gridState = remember(kind, path) {
                    val spot = vm.nav[path]
                    val i = spot?.let { findTitle(it.firstKey, it.firstIndex) } ?: -1
                    if (i >= 0) androidx.compose.foundation.lazy.grid.LazyGridState(i, spot!!.offset) else androidx.compose.foundation.lazy.grid.LazyGridState()
                }
                LaunchedEffect(gridState) {
                    androidx.compose.runtime.snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                        .collect { (i, o) -> vm.nav.scrolled(path, itemsNow.getOrNull(i)?.key, i, o) }
                }
                // Back from a title's page: the highlight goes back to that title's poster.
                val backFr = remember(path) { FocusRequester() }
                val backKey = remember(path, vm.vodFocusBack) { vm.nav[path]?.key }
                LaunchedEffect(vm.vodFocusBack) {
                    if (vm.vodFocusBack == 0 || backKey == null) return@LaunchedEffect
                    val idx = vm.nav[path]?.let { findTitle(it.key, it.index) } ?: return@LaunchedEffect
                    val vis = gridState.layoutInfo.visibleItemsInfo.map { it.index }
                    if (vis.isEmpty() || idx < vis.first() || idx > vis.last()) gridState.scrollToItem(idx)
                    focusWhenReady(vm) { runCatching { backFr.requestFocus() }.isSuccess }
                }
                val cols = 7
                // ▶ from the categories: the poster you were on if it's on screen, else the first one on screen.
                val posterFr = remember(path) { FocusRequester() }
                var posterIdx by remember(path) { mutableStateOf(-1) }
                LaunchedEffect(vm.vodPosterFocus) {
                    if (vm.vodPosterFocus == 0) return@LaunchedEffect
                    val vis = gridState.layoutInfo.visibleItemsInfo.map { it.index }
                    val was = vm.nav[path]?.let { findTitle(it.key, it.index) } ?: -1
                    posterIdx = if (was >= 0 && was in vis) was else (vis.firstOrNull() ?: 0)
                    focusWhenReady(vm) { runCatching { posterFr.requestFocus() }.isSuccess }
                }
                val posters: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                    // Dec 3, 2026 (#52): keyed by place only. A title not read yet is a blank tile ("loading:N"); when its
                    // page arrived the key changed, the highlighted poster was replaced, and the highlight fell out to
                    // the categories. Coming back to a title is by its key in the nav store, not this one.
                    itemsIndexed(items, key = { i, _ -> "p$i" }) { i, v ->
                        Poster(vm, v, Modifier.then(if (v.key == backKey) Modifier.focusRequester(backFr) else Modifier)
                            .then(if (i == posterIdx) Modifier.focusRequester(posterFr) else Modifier)
                            // Left from the first column: the current category, not the one level with this poster.
                            .then(if ((layout == "showcase" && i == 0) || (layout != "showcase" && i % cols == 0)) Modifier.onPreviewKeyEvent { e ->
                                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionLeft) { vm.vodCatFocus++; true } else false
                            } else Modifier),
                            note = if (current == "Continue watching") vm.continueFrom(v) else null,
                            onMenu = {
                                // 1.17.0: in Continue watching, Menu takes the title off it (on every TV); elsewhere My List.
                                if (current == "Continue watching") vm.removeFromContinue(v) else vm.toggleMyList(v)
                                // In My List the poster goes: the one that takes its place gets the highlight (BUG-039).
                                if (current == "My List" || current == "Continue watching") {
                                    val next = items.getOrNull(i + 1) ?: items.getOrNull(i - 1)
                                    if (next != null) { vm.nav.focused(path, next.key, if (items.getOrNull(i + 1) != null) i else i - 1); vm.vodFocusBack++ }
                                    else vm.vodCatFocus++
                                }
                            },
                        ) { vm.nav.focused(path, v.key, i); hero = v }
                    }
                }
                if (layout == "showcase") {
                    Spacer(Modifier.weight(1f))
                    androidx.compose.foundation.lazy.grid.LazyHorizontalGrid(
                        state = gridState,
                        rows = GridCells.Fixed(1),
                        modifier = Modifier.fillMaxWidth().height(236.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 22.dp),
                        content = posters,
                    )
                } else LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(cols),
                    // Room round the edges for the highlighted poster, which grows a little.
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 24.dp),
                    content = posters,
                )
            }
        }
        }
    }
}

/**
 * Grid: the highlighted title's artwork (TMDB's wide picture, else the provider's poster) fills the top right of the
 * screen and fades into the page to the left and below, so the posters sit on it. Moving the highlight cross-fades
 * to the next title's picture.
 */
@Composable
private fun GridArt(vm: AppViewModel, v: VodItem?, modifier: Modifier) {
    if (v == null) return
    // Looked up once the highlight rests on a title (holding a direction key doesn't send a lookup per poster).
    LaunchedEffect(v.key) { kotlinx.coroutines.delay(350); vm.wantArt(v) }
    val img = vm.artOf(v)?.backdrop ?: v.logo
    androidx.compose.animation.Crossfade(targetState = img, animationSpec = androidx.compose.animation.core.tween(300), modifier = modifier, label = "grid-art") { url ->
        Box(Modifier.fillMaxSize()) {
            if (url != null) Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(0.74f).fillMaxHeight(0.68f)) {
                TvImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag("grid-art"))
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to C.Bg, 0.32f to C.Bg.copy(alpha = 0.62f), 0.7f to C.Bg.copy(alpha = 0.12f), 1f to Color.Transparent)))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to C.Bg.copy(alpha = 0.25f), 0.75f to C.Bg.copy(alpha = 0.85f), 1f to C.Bg)))
            }
        }
    }
}

/** Grid: the highlighted title's name and details, above the posters. A fixed height, so the grid never moves. */
@Composable
private fun GridDetails(vm: AppViewModel, v: VodItem?, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (v == null) return@Column
        val a = vm.artOf(v)
        val genre = a?.genres?.firstNotNullOfOrNull { com.avidviewer.tv.data.Art.genreName(it) }
        val meta = listOfNotNull(v.year.ifBlank { null }, vm.certificationOf(v), if (v.kind == "series") "Series" else "Movie", genre).joinToString("  ·  ")
        Text(v.name, color = C.Text, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("vod-hero-title"))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(meta, color = C.Text.copy(alpha = 0.85f), fontSize = 14.sp, maxLines = 1)
            a?.ratingText?.let { r ->
                Text("★ $r TMDB  ·  ${a.votesText}", color = C.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.testTag("grid-rating"))
            }
        }
        a?.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = C.Soft, fontSize = 14.sp, maxLines = 2, lineHeight = 19.sp, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.62f))
        }
        Text("OK  Open" + if (vm.inMyList(v.key)) "   ·   ✓ In My List" else "   ·   Menu  ＋ My List", color = C.Muted, fontSize = 12.sp, maxLines = 1)
    }
}

/**
 * The highlighted title, large (1.4.0). [full] (Showcase): its art fills the screen, darkened from the left and
 * the bottom so the white text stays readable. Otherwise (Featured): the art sits on the right and fades into the
 * background, with the details on the left in the theme's colours.
 */
@Composable
private fun VodHero(vm: AppViewModel, v: VodItem?, full: Boolean, modifier: Modifier) {
    Box(modifier) {
        if (v == null) return@Box
        val meta = listOf(v.year, vm.certificationOf(v) ?: "", v.rating.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" } ?: "", if (v.kind == "series") "Series" else "Movie")
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        val black = Color.Black
        if (full) {
            Box(Modifier.fillMaxSize().background(badgeColor(v.name)))
            v.logo?.let { TvImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to black.copy(alpha = 0.9f), 0.34f to black.copy(alpha = 0.72f), 0.7f to black.copy(alpha = 0.15f), 1f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.4f to Color.Transparent, 0.62f to black.copy(alpha = 0.55f), 1f to black.copy(alpha = 0.95f))))
        } else {
            Box(Modifier.align(Alignment.TopEnd).fillMaxHeight().fillMaxWidth(0.62f).clip(RoundedCornerShape(10.dp))) {
                Box(Modifier.fillMaxSize().background(badgeColor(v.name)))
                v.logo?.let { TvImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to C.Bg, 0.45f to C.Bg.copy(alpha = 0.55f), 1f to Color.Transparent)))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to C.Bg.copy(alpha = 0.85f))))
            }
        }
        val ink = if (full) Color.White else C.Text
        Column(
            Modifier.align(if (full) Alignment.TopStart else Alignment.CenterStart).fillMaxWidth(if (full) 0.5f else 0.46f)
                .padding(start = if (full) 20.dp else 4.dp, top = if (full) 64.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(v.name, color = ink, fontSize = if (full) 30.sp else 24.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, lineHeight = if (full) 34.sp else 28.sp, modifier = Modifier.testTag("vod-hero-title"))
            Text(meta, color = ink.copy(alpha = 0.8f), fontSize = 14.sp, maxLines = 1)
            Text("OK  Open" + if (vm.inMyList(v.key)) "   ·   ✓ In My List" else "   ·   Menu  ＋ My List", color = if (full) Color.White.copy(alpha = 0.7f) else C.Muted, fontSize = 12.sp, maxLines = 1)
        }
    }
}

/**
 * A title in the poster grid (1.4.0): the artwork fills the tile, with no card or text block underneath. The title
 * and year show on a black fade over the bottom of the art only on the highlighted poster, and on a poster with no
 * artwork (most posters already carry their title). The highlighted poster grows a little and gets a warm-grey ring.
 */
@Composable
private fun Poster(vm: AppViewModel, v: VodItem, modifier: Modifier = Modifier, onMenu: () -> Unit = { vm.toggleMyList(v) }, note: String? = null, onFocus: () -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    val meta = listOf(v.year, v.rating.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" } ?: "").filter { it.isNotBlank() }.joinToString(" · ")
    Focusable(
        modifier = modifier.fillMaxWidth().aspectRatio(2f / 3f)
            .onFocusChanged { focused = it.hasFocus }
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer { val k = if (focused) 1.07f else 1f; scaleX = k; scaleY = k }
            // TalkBack: the title is read from the art when it isn't written on it.
            .semantics { if (v.kind == LIVE_KIND) contentDescription = listOf("Live: " + v.name, v.category.takeIf { it.isNotBlank() }?.let { "now $it" }, note).filterNotNull().joinToString(", ")
                else if (v.logo != null && !focused) contentDescription = listOf(v.name, meta).filter { it.isNotBlank() }.joinToString(", ") },
        onFocus = onFocus,
        shape = RoundedCornerShape(8.dp),
        color = badgeColor(v.name),
        focusedColor = badgeColor(v.name),
        ringWidth = 3.dp,
        onMenu = onMenu,
        onClick = { vm.openVodDetail(v) },
    ) {
        Box(Modifier.fillMaxSize().then(if (v.kind == LIVE_KIND) Modifier.testTag("live-card") else Modifier)) {
            if (v.kind == LIVE_KIND) {
                // 1.18.0: the live channel this profile was watching on another TV. What's on comes from this TV's guide.
                if (v.logo != null) TvImage(model = v.logo, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth(0.7f).aspectRatio(16f / 9f))
                Text("LIVE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFC8402F)).padding(horizontal = 6.dp, vertical = 1.dp))
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.72f)).padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 9.dp)) {
                    Text(v.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, lineHeight = 16.sp)
                    if (v.category.isNotBlank()) Text("Now: " + v.category, color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
                }
                if (note != null) Text(note, color = Color(0xFFF5C77E), fontSize = 11.sp, maxLines = 1,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 5.dp).testTag("poster-from"))
                return@Box
            }
            if (v.logo != null) TvImage(model = v.logo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (focused || v.logo == null) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Transparent, 0.38f to Color.Transparent, 0.66f to Color.Black.copy(alpha = 0.62f), 1f to Color.Black.copy(alpha = 0.92f))))
                Column(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 9.dp)) {
                    Text(v.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, lineHeight = 16.sp)
                    if (meta.isNotBlank()) Text(meta, color = Color.White.copy(alpha = 0.78f), fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                }
            }
            // 1.17.0: Continue watching says when the place came from another TV.
            if (note != null) Text(note, color = Color(0xFFF5C77E), fontSize = 11.sp, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 5.dp).testTag("poster-from"))
            if (vm.inMyList(v.key)) {
                Text("✓", color = C.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(C.Accent).padding(horizontal = 5.dp))
            }
        }
    }
}

/**
 * Jan 1, 2027 (owner: titles were cut off): a button in the details brings the page's top with it. On a TV a list
 * scrolls the highlighted button to 30% of the screen, which pushed the title off the top with no way back to it.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private object WithPageTop : androidx.compose.foundation.relocation.BringIntoViewResponder {
    override fun calculateRectForParent(localRect: androidx.compose.ui.geometry.Rect) = localRect.copy(top = 0f)
    override suspend fun bringChildIntoView(localRect: () -> androidx.compose.ui.geometry.Rect?) {}
}

/** A paragraph on the title page, never cut short. */
@Composable
private fun PageText(text: String, size: Int = 13, color: Color = C.Muted, modifier: Modifier = Modifier) =
    Text(text, color = color, fontSize = size.sp, lineHeight = (size * 1.35f).sp, modifier = modifier)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun VodDetail(vm: AppViewModel, v: VodItem) {
    BackHandler { vm.closeVodDetail() }
    val info = vm.vodInfo
    val playFocus = remember { FocusRequester() }
    val episodeFocus = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    var onEpisode by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val isSeries = v.kind == "series"
    val versions = vm.versionsOfItem(v)
    vm.versionPicker?.let { VersionPickerDialog(vm, it, versions) }
    vm.episodeMenu?.let { e -> EpisodeOptionsDialog(vm, v, e) }
    // Opening the page, coming back from the player, or episodes arriving: put the highlight
    // on the episode that was playing, else the main button. Retried per frame until it lands,
    // and dropped as soon as the user presses a key.
    LaunchedEffect(v.key, vm.screen, vm.detailEpisodes != null) {
        if (vm.screen == Screen.PLAYER) return@LaunchedEffect
        // Same clock as the key-press time (it used to compare wall time with uptime, so a press never stopped it).
        val started = android.os.SystemClock.uptimeMillis()
        var held = 0
        for (frame in 0 until 120) {
            androidx.compose.runtime.withFrameNanos { }
            if (vm.lastKeyAt > started) break
            // The episode that was playing, else (BUG-020) the next one to watch.
            val eps = vm.detailEpisodes
            val ep = vm.lastEpisode?.takeIf { l -> eps?.any { it.key == l.key && it.season == l.season && it.number == l.number } == true }
                ?: eps?.let { vm.nextUpEpisode(v, it) }
            val wantEpisode = isSeries && frame < 60 && ep != null && (vm.detailSeason ?: ep.season) == ep.season
            val ok = if (wantEpisode) onEpisode else inside
            // Done once the highlight has stayed for a few frames (the menu may grab it right after).
            if (ok) { if (++held >= 12) break; continue }
            held = 0
            if (wantEpisode) {
                // Nov 22, 2026: an episode further down isn't laid out, so it can't take the highlight: scroll to it
                // first (the highlight used to fall back to My List). Episodes are the list's last items.
                if (runCatching { episodeFocus.requestFocus() }.isFailure && ep != null && eps != null) {
                    val shown = eps.filter { it.season == (vm.detailSeason ?: ep.season) }
                    val i = shown.indexOfFirst { it.key == ep.key && it.season == ep.season && it.number == ep.number }
                    val total = listState.layoutInfo.totalItemsCount
                    if (i >= 0 && total >= shown.size) runCatching { listState.scrollToItem((total - shown.size + i).coerceAtLeast(0)) }
                }
            } else runCatching { playFocus.requestFocus() }
            if (frame % 20 == 0) vm.trail("vod f$frame ep=$wantEpisode in=$inside onEp=$onEpisode")
        }
    }
    // Nov 18, 2026 (hero style, design boards 32–34): the title's artwork fills the screen and fades into the page
    // to the left and below; the name, facts, buttons and ratings sit on it, then the seasons and episodes.
    LaunchedEffect(v.key) { vm.wantArt(v) }
    val art = vm.artOf(v)
    // Nov 22, 2026 (owner): Left at the page's left edge goes back to the posters (as Back does), not to the main menu.
    Box(Modifier.fillMaxSize().onFocusChanged { inside = it.hasFocus }.focusProperties {
        exit = { dir -> if (dir == androidx.compose.ui.focus.FocusDirection.Left) { vm.closeVodDetail(); FocusRequester.Cancel } else FocusRequester.Default }
    }) {
        val img = art?.backdrop ?: info?.image ?: v.logo
        Box(Modifier.fillMaxSize().background(C.Bg))
        if (img != null) Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(0.8f).fillMaxHeight(0.86f)) {
            TvImage(model = img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag("detail-art"))
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to C.Bg, 0.3f to C.Bg.copy(alpha = 0.78f), 0.62f to C.Bg.copy(alpha = 0.2f), 1f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to C.Bg.copy(alpha = 0.3f), 0.8f to C.Bg.copy(alpha = 0.9f), 1f to C.Bg)))
        }
        // One scrolling list: the details, then the seasons and every episode, so Down always reaches
        // them. (Given only the height left under the text, the episodes could get none: a long
        // description, or the versions line of a title with several copies, e.g. from My List.)
        val seasonFr = remember { FocusRequester() }
        /** #22: whether the selected season's button is on screen (▲ from the first episode only aims at it then). */
        val seasonOn = remember { mutableStateOf(false) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        /** Details too long for the screen: Down reads on before it leaves the buttons, Up goes back. True when it scrolled. */
        fun readOn(down: Boolean): Boolean {
            val l = listState.layoutInfo
            val head = l.visibleItemsInfo.firstOrNull { it.key == "head" } ?: return false
            val step = l.viewportSize.height * 0.6f
            val by = if (down) (head.offset + head.size + l.afterContentPadding - l.viewportEndOffset).toFloat().coerceAtMost(step)
                else -listState.firstVisibleItemScrollOffset.toFloat().coerceAtMost(step)
            if (if (down) by <= l.afterContentPadding else by >= 0f) return false
            scope.launch { listState.animateScrollBy(by) }
            return true
        }
        LazyColumn(Modifier.fillMaxSize().testTag("vod-detail"), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 32.dp, bottom = 20.dp)) {
          item(key = "head") { Column(Modifier.fillMaxWidth(0.62f).bringIntoViewResponder(WithPageTop).onPreviewKeyEvent {
              it.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && when (it.key) {
                  androidx.compose.ui.input.key.Key.DirectionDown -> readOn(down = true)
                  androidx.compose.ui.input.key.Key.DirectionUp -> readOn(down = false)
                  else -> false
              }
          }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // The whole title, however long: smaller when it needs more than one line.
            val titleSize = when { v.name.length <= 22 -> 44; v.name.length <= 56 -> 36; else -> 28 }
            Text(v.name, color = C.Text, fontSize = titleSize.sp, fontWeight = FontWeight.Bold, lineHeight = (titleSize + 4).sp, modifier = Modifier.testTag("detail-title"))
            val meta = listOf((info?.year?.ifBlank { null } ?: v.year), vm.certificationOf(v, info) ?: "", info?.duration ?: "", if (isSeries) "Series" else "Movie")
                .filter { it.isNotBlank() }.joinToString("  ·  ")
            if (meta.isNotBlank()) PageText(meta, 15, C.Text)
            // Three facts, as on the design: the genre, where it's on, and its rating from the provider.
            val genre = info?.genre?.split(',', '/')?.firstOrNull()?.trim()?.ifBlank { null }
                ?: art?.genres?.firstNotNullOfOrNull { com.avidviewer.tv.data.Art.genreName(it) } ?: v.category.ifBlank { null }
            val on = vm.playlists.firstOrNull { it.id == v.playlistId }?.name
            val stars = (info?.rating?.ifBlank { null } ?: v.rating).takeIf { it.isNotBlank() && it != "0" }
            // #43 (Nov 24, 2026): the language, from the provider's code on the name or category; other copies' languages under it.
            val lang = com.avidviewer.tv.data.Language.of(v.name, v.category)
            val otherLangs = versions.filter { it.key != v.key }.mapNotNull { com.avidviewer.tv.data.Language.of(it.name, it.category) }
                .distinct().filter { it != lang }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp).wrapContentWidth(Alignment.Start, unbounded = true).widthIn(max = 700.dp)) {
                genre?.let { DetailFact("Genre", it, v.category.takeIf { c -> c.isNotBlank() && !c.equals(it, true) }) }
                DetailFact("Language", lang ?: "Not marked", when {
                    otherLangs.isEmpty() -> null
                    otherLangs.size <= 2 -> "also in " + otherLangs.joinToString(" and ")
                    else -> "also in ${otherLangs.size} other languages"
                })
                on?.let { DetailFact("On", it, if (versions.size > 1) "and ${versions.size - 1} more copies" else null) }
                stars?.let { DetailFact("Rating", "★ $it", "provider") }
                // Ratings (TMDB only, decided Nov 18): the score and how many people rated it. Up here since Jan 1, 2027, so the page fits the screen.
                art?.ratingText?.let { DetailFact("TMDB", "★ $it", art.votesText, Modifier.testTag("detail-rating")) }
            }
            // 1.17.0: where this profile stopped on another TV.
            (if (isSeries) vm.seriesPlaceLine(v) else vm.placeLine(v.key))?.let { Label(it, size = 15.sp, color = C.Accent, lines = 2, modifier = Modifier.testTag("place-line")) }
            // May be wider than the text (Resume, Start over, a rating…): the last buttons were squeezed.
            Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!isSeries) {
                    val r = vm.resumeOf(v.key)
                    if (r > 0) {
                        TvButton("▶ Resume from ${fmtPos(r)}", primary = true, modifier = Modifier.focusRequester(playFocus)) { vm.playVod(v) }
                        TvButton("Start over") { vm.playVod(v, fromStart = true) }
                    } else {
                        TvButton("▶ Play", primary = true, modifier = Modifier.focusRequester(playFocus)) { vm.playVod(v) }
                    }
                }
                val inList = vm.inMyList(v.key)
                TvButton(if (inList) "✓ In My List" else "+ My List", selected = inList, modifier = if (isSeries) Modifier.focusRequester(playFocus) else Modifier) { vm.toggleMyList(v) }
                if (versions.size > 1) TvButton("⇄ ${versions.size} versions", modifier = Modifier.testTag("versions-button")) { vm.versionPicker = v }
                // Nov 22, 2026: rate it on TMDB with the profile's own TMDB account.
                if (vm.canRate()) vm.rateTargetOf(v)?.let { t ->
                    LaunchedEffect(t) { vm.loadMyRating(t) }
                    val mine = vm.myRatingOf(t)
                    TvButton(if (mine != null) "★ ${if (mine % 1.0 == 0.0) mine.toInt() else mine} · Your rating" else "☆ Rate", selected = mine != null, modifier = Modifier.testTag("rate-button")) { vm.openRate(t) }
                }
                TvButton("Back") { vm.closeVodDetail() }
            }
            // Movies and Series list each title once; this says which copy the page is on.
            if (versions.size > 1) PageText("This version: " + versionLabel(vm, v), color = C.Accent)
            if (info == null) Label("Loading details…", size = 13.sp)
            (info?.plot?.takeIf { it.isNotBlank() } ?: art?.overview?.takeIf { it.isNotBlank() })?.let { PageText(it, 16, C.Text) }
            info?.cast?.takeIf { it.isNotBlank() }?.let { PageText("Cast: $it") }
            info?.director?.takeIf { it.isNotBlank() }?.let { PageText("Director: $it") }
          } }
          if (isSeries) seasonsAndEpisodes(vm, v, seasonFr, seasonOn, episodeFocus) { onEpisode = it }
        }
    }
}

/** One of the title page's facts: a small label, the value, and a line under it. */
@Composable
private fun DetailFact(label: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Column(modifier.widthIn(max = 260.dp), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = C.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        Text(value, color = C.Text, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, color = C.Soft, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** The season buttons, then the chosen season's episodes, as items of the title page's list. */
private fun androidx.compose.foundation.lazy.LazyListScope.seasonsAndEpisodes(vm: AppViewModel, series: VodItem, seasonFr: FocusRequester, seasonOn: androidx.compose.runtime.MutableState<Boolean>, episodeFocus: FocusRequester, onLastFocused: (Boolean) -> Unit) {
    val eps = vm.detailEpisodes
    when {
        eps == null -> item(key = "eps-loading") { Label("Loading episodes…", size = 13.sp) }
        eps.isEmpty() -> item(key = "eps-none") { Label("No episodes found for this series.", size = 13.sp) }
        else -> {
            val seasons = eps.map { it.season }.distinct()
            val season = vm.detailSeason ?: seasons.first()
            item(key = "seasons") {
                // Opens scrolled to the selected season, so its button (▲'s target from the first episode) is there.
                val rowState = remember(series.key) { androidx.compose.foundation.lazy.LazyListState((seasons.indexOf(season) - 1).coerceAtLeast(0)) }
                LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seasons) { s ->
                        if (s == season) androidx.compose.runtime.DisposableEffect(Unit) { seasonOn.value = true; onDispose { seasonOn.value = false } }
                        TvButton("Season $s", selected = s == season, modifier = if (s == season) Modifier.focusRequester(seasonFr) else Modifier) { vm.detailSeason = s }
                    }
                }
            }
            item(key = "eps-hint") { Label("${MenuKey.short} on an episode: mark it or the whole season as watched.", size = 12.sp, color = C.Muted) }
            val shown = eps.filter { it.season == season }
            // The episode the page opens on: the one that was playing, else the next one to watch.
            val target = vm.lastEpisode?.takeIf { l -> eps.any { it.key == l.key && it.season == l.season && it.number == l.number } } ?: vm.nextUpEpisode(series, eps)
            items(shown, key = { "e:" + it.season + ":" + it.number + ":" + it.key }) { e ->
                val ek = vm.episodeKey(series, e)
                val r = vm.resumeOf(ek)
                val isLast = target != null && target.key == e.key && target.season == e.season && target.number == e.number
                Focusable(Modifier.fillMaxWidth().height(52.dp).then(if (e == shown.first()) Modifier.focusProperties { if (seasonOn.value) up = seasonFr } else Modifier).then(if (isLast) Modifier.focusRequester(episodeFocus).onFocusChanged { onLastFocused(it.isFocused) } else Modifier), onMenu = { vm.episodeMenu = e }, onClick = { vm.playDetailEpisode(e) }) {
                    Label("E${e.number}", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.width(50.dp).padding(start = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Label(e.title, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                        Label(listOf(e.duration, if (r > 0) "Resume from ${fmtPos(r)}" else if (vm.isEpisodeWatched(series, e)) "✓ Watched" else "", e.plot).filter { it.isNotBlank() }.joinToString(" · "), size = 12.sp)
                    }
                    Label("▶ Play", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
                }
            }
        }
    }
}

private fun fmtPos(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Menu on an episode: mark it, or its whole season, as watched or not watched. */
@Composable
private fun EpisodeOptionsDialog(vm: AppViewModel, series: VodItem, e: com.avidviewer.tv.data.Episode) {
    val first = remember { FocusRequester() }
    val season = vm.seasonEpisodes(e.season)
    val done = vm.isEpisodeWatched(series, e)
    val seasonDone = season.isNotEmpty() && season.all { vm.isEpisodeWatched(series, it) }
    fun close() { vm.episodeMenu = null }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { close() },
        containerColor = C.Surface,
        title = { Text("S${e.season} E${e.number} · ${e.title}", color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.focusRequester(first).testTag("episode-watched")) {
                    OptionRow(if (done) "○  Mark as not watched" else "✓  Mark as watched") { vm.setEpisodesWatched(series, listOf(e), !done); close() }
                }
                Box(Modifier.testTag("season-watched")) {
                    OptionRow(if (seasonDone) "○  Mark season ${e.season} as not watched" else "✓  Mark season ${e.season} as watched (${season.size} episodes)") { vm.setEpisodesWatched(series, season, !seasonDone); close() }
                }
                Label("Watched episodes follow this profile to its other TVs.", size = 12.sp, lines = Int.MAX_VALUE)
            }
        },
        confirmButton = { TvButton("Done", primary = true) { close() } },
    )
    LaunchedEffect(e) { focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess } }
}

/** The title page's "⇄ N versions": every copy of the title (language, category, playlist), English first. */
@Composable
private fun VersionPickerDialog(vm: AppViewModel, current: VodItem, versions: List<VodItem>) {
    val first = remember { FocusRequester() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.versionPicker = null },
        containerColor = C.Surface,
        title = { Text("Versions of “${com.avidviewer.tv.data.Tmdb.cleanName(current.name)}”", color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(versions.size, key = { versions[it].key }) { i ->
                    val o = versions[i]
                    val here = o.key == current.key
                    Focusable(
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("version-" + o.key).then(if (here || (i == 0 && versions.none { it.key == current.key })) Modifier.focusRequester(first) else Modifier),
                        color = if (here) C.Surface2 else C.Bg,
                        onClick = { vm.chooseVersion(o) },
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            val lang = com.avidviewer.tv.data.Language.of(o.name, o.category)
                            Label(lang ?: "Language not marked", size = 13.sp, weight = FontWeight.Bold, color = if (lang == "English") C.AccentFocus else C.Text, modifier = Modifier.width(150.dp))
                            Column(Modifier.weight(1f)) {
                                Label(o.name, size = 13.sp, color = C.Text)
                                Label(listOf(o.category, vm.playlists.firstOrNull { it.id == o.playlistId }?.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "), size = 11.sp, color = C.Muted)
                            }
                            Label(if (here) "✓ Showing" else "Choose ›", size = 12.sp, color = C.Accent, weight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = { TvButton("Close") { vm.versionPicker = null } },
    )
    LaunchedEffect(current.key) { focusWhenReady(vm) { runCatching { first.requestFocus() }.isSuccess } }
}
