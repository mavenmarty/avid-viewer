@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.avidviewer.tv.ui

import com.avidviewer.tv.data.Updater

import androidx.compose.ui.graphics.Color

import androidx.compose.ui.input.key.type

import androidx.compose.ui.input.key.key

import androidx.compose.ui.input.key.Key

import androidx.compose.ui.input.key.onPreviewKeyEvent

import kotlinx.coroutines.launch

import androidx.compose.foundation.focusable
import androidx.compose.foundation.border

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.onImeAction
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------------------------------------------------------------- Favorites
@Composable
fun FavoritesScreen(vm: AppViewModel) {
    val favs = vm.favoriteChannels()
    LaunchedEffect(vm.prefs.favorites) { vm.loadOtherFavorites() }
    val other = vm.otherFavorites
    val myList = vm.prefs.myList
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("My List", color = C.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        if (favs.isEmpty() && other.isEmpty() && myList.isEmpty()) {
            Label("Nothing here yet. ${MenuKey.press} on a channel to add it, or use ☆ Favorite and + My List in Search.", size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE)
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            if (favs.isNotEmpty()) {
                item { SectionTitle("Channels · ${vm.activePlaylist()?.name ?: ""}", Modifier.padding(start = 4.dp, top = 4.dp)) }
                item { Label("In full screen, Up/Down and CH+/CH− move through this list.", size = 12.sp, modifier = Modifier.padding(start = 4.dp)) }
                items(favs, key = { it.key }) { c ->
                    ChannelRow(vm, c, null, selected = false, onFocus = {}, onClick = { vm.openFullScreen(c.key, PlayContext.FAVORITES) })
                }
            }
            other.groupBy { it.first }.forEach { (pl, list) ->
                item(key = "of-" + pl.id) { SectionTitle("Channels · ${pl.name}", Modifier.padding(start = 4.dp, top = 10.dp)) }
                items(list.map { it.second }, key = { "o-" + it.key }) { c ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Focusable(Modifier.weight(1f).height(50.dp), onClick = { vm.playFavoriteFrom(pl.id, c.key) }) {
                            ChannelBadge(c.name, c.logo, 32.dp)
                            Label(c.name, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp).weight(1f))
                            Label("▶ Watch", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
                        }
                        TvButton("Remove") { vm.toggleFavorite(c.key) }
                    }
                }
            }
            if (myList.isNotEmpty()) {
                item(key = "ml") { SectionTitle("My List · movies & series", Modifier.padding(start = 4.dp, top = 10.dp)) }
                items(myList, key = { "ml-" + it.key }) { v ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Focusable(Modifier.weight(1f).height(50.dp), onClick = { if (v.kind == "series") vm.openVodDetail(v) else vm.playVod(v) }) {
                            ChannelBadge(v.name, v.logo, 32.dp)
                            Column(Modifier.padding(horizontal = 10.dp).weight(1f)) {
                                Label(v.name, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                                Label((if (v.kind == "series") "Series" else if (v.kind == "episode") "Episode" else "Movie") + " · " + (vm.playlists.firstOrNull { it.id == v.playlistId }?.name ?: ""), size = 12.sp)
                            }
                            Label(if (v.kind == "series") "▶ Episodes" else "▶ Play", size = 13.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
                        }
                        TvButton("Remove") { vm.toggleMyList(v) }
                    }
                }
            }
        }
    }
    SeriesDialog(vm)
}

// ---------------------------------------------------------------- Manage
@Composable
fun ManageScreen(vm: AppViewModel) {
    var editGroup by remember { mutableStateOf<String?>(null) }
    var editChannel by remember { mutableStateOf<String?>(null) }
    var manageGroup by remember { mutableStateOf(vm.selectedGroup) }
    val groups = vm.groups(includeHidden = true)
    if (manageGroup == null || groups.none { it.raw == manageGroup }) manageGroup = groups.firstOrNull()?.raw

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Manage channels", color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Label("Rename, reorder or hide groups and channels. Changes apply everywhere, including channel numbers and the TV Guide.", size = 12.sp, lines = Int.MAX_VALUE)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyColumn(Modifier.width(330.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                item { SectionTitle("Groups", Modifier.padding(4.dp)) }
                items(groups, key = { it.raw }) { g ->
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (g.raw == manageGroup) C.Surface2 else C.Surface).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Focusable(Modifier.weight(1f).fillMaxHeight(), color = androidx.compose.ui.graphics.Color.Transparent, onClick = { manageGroup = g.raw }) {
                            Column(Modifier.padding(horizontal = 6.dp)) {
                                Label(g.name, size = 14.sp, color = if (g.hidden) C.Muted else C.Text, weight = FontWeight.SemiBold)
                                Label("${g.count} channels" + if (g.hidden) " · hidden" else "", size = 12.sp)
                            }
                        }
                        TvButton("▲") { vm.moveGroup(g.raw, -1) }
                        TvButton("▼") { vm.moveGroup(g.raw, 1) }
                        TvButton("Rename") { editGroup = g.raw }
                        TvButton(if (g.hidden) "Show" else "Hide") { vm.toggleHidden(g.raw) }
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                item { SectionTitle("Channels in ${vm.groupName(manageGroup ?: "")}", Modifier.padding(4.dp)) }
                items(vm.channelsIn(manageGroup).distinctBy { it.key }, key = { it.key }) { c ->
                    Row(
                        Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(10.dp)).background(C.Surface).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ChannelBadge(vm.channelName(c), c.logo, 30.dp)
                        Label(vm.channelName(c), size = 14.sp, color = C.Text, modifier = Modifier.weight(1f))
                        TvButton("▲") { vm.moveChannel(c.key, -1) }
                        TvButton("▼") { vm.moveChannel(c.key, 1) }
                        TvButton("Rename") { editChannel = c.key }
                    }
                }
            }
        }
    }

    editGroup?.let { raw ->
        RenameDialog("Rename group", vm.groupName(raw), onDismiss = { editGroup = null }) { vm.renameGroup(raw, it); editGroup = null }
    }
    editChannel?.let { key ->
        val c = vm.channel(key)
        if (c != null) RenameDialog("Rename channel", vm.channelName(c), onDismiss = { editChannel = null }) { vm.renameChannel(key, it); editChannel = null }
    }
}

@Composable
fun RenameDialog(title: String, current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    // The keyboard opens with the dialog, the current name selected; Done saves (BUG-043: 9 presses → 5).
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.Surface,
        title = { Text(title, color = C.Text) },
        text = { TvField("Name", text, autoOpen = true, selectAll = true, next = { onSave(text) }) { text = it } },
        confirmButton = { TvButton("Save", primary = true) { onSave(text) } },
        dismissButton = { TvButton("Cancel") { onDismiss() } },
    )
}

/**
 * Remote-friendly text field. Moving onto it only highlights it; pressing OK opens the
 * on-screen keyboard. Done (or Back) closes the keyboard and leaves focus on the field.
 *
 * Navigation audit (Nov 15):
 * - [autoOpen]: the keyboard opens as soon as the field appears (a dialog with one field), with the text
 *   selected when [selectAll].
 * - [next]: what the keyboard's Next / Done does instead of staying on the field: open the next field
 *   ([openSignal] on it), save, or move to Save (BUG-044). The field doesn't take the highlight back then.
 * - After the keyboard closes, the field asks for the highlight until it has it (BUG-042): asking once could
 *   come too early on a Fire TV, leaving nothing highlighted.
 */
@Composable
fun TvField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onSubmit: (() -> Unit)? = null,
    autoOpen: Boolean = false,
    selectAll: Boolean = false,
    openSignal: Int = 0,
    next: (() -> Unit)? = null,
    /** Nov 26, 2026: drawn like an item of the main menu (this icon, then the label or what was typed). */
    navIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onChange: (String) -> Unit,
) {
    // JVM tests only: a text field being edited inside a dialog never lets a test settle, so there the field
    // stays closed and the tests type through its accessibility actions (below), as TalkBack can.
    val inTestDialog = android.os.Build.FINGERPRINT == "robolectric" &&
        androidx.compose.ui.platform.LocalView.current.rootView !== FocusSpots.mainRoot?.get()
    var editing by remember { mutableStateOf(autoOpen && !inTestDialog) }
    var wasEditing by remember { mutableStateOf(false) }
    var hadFocus by remember { mutableStateOf(false) }
    var boxHas by remember { mutableStateOf(false) }
    var handedOn by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val boxFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // The previous field's Next opens this one.
    LaunchedEffect(openSignal) { if (openSignal > 0) editing = true }

    /** Done / Back: the keyboard closes and the field takes the highlight back (unless [next] handed it on). */
    var reclaim by remember { mutableStateOf(false) }
    fun finish() {
        keyboard?.hide()
        reclaim = true
        editing = false
    }

    /** The keyboard's Done / Next. */
    fun submit() {
        if (next != null) { handedOn = true; finish(); next() } else { finish(); onSubmit?.invoke() }
    }

    if (!editing && navIcon != null) {
        Focusable(
            modifier = modifier.fillMaxWidth().height(36.dp).focusRequester(boxFocus).onFocusChanged { boxHas = it.isFocused }
                .semantics {
                    setText { onChange(it.text); true }
                    onImeAction(imeAction) { submit(); true }
                },
            color = Color.Transparent,
            focusedColor = C.FocusRaised,
            onClick = { editing = true },
        ) { focused ->
            androidx.compose.material3.Icon(navIcon, contentDescription = null, tint = if (focused) C.Text else C.Soft, modifier = Modifier.padding(start = 10.dp).size(20.dp))
            Text(if (value.isEmpty()) label else "“$value”", color = if (value.isEmpty() && !focused) C.Soft else C.Text, fontSize = 14.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp, end = 8.dp))
        }
        LaunchedEffect(Unit) {
            if (wasEditing) {
                wasEditing = false
                val back = reclaim && !handedOn
                reclaim = false; handedOn = false
                if (!back) return@LaunchedEffect
                for (frame in 0 until 60) {
                    androidx.compose.runtime.withFrameNanos { }
                    if (boxHas) break
                    runCatching { boxFocus.requestFocus() }
                }
            }
        }
    } else if (!editing) {
        Focusable(
            modifier = modifier.fillMaxWidth().height(56.dp).focusRequester(boxFocus).onFocusChanged { boxHas = it.isFocused }
                // TalkBack (and the tests) can set the text and submit it without opening the keyboard.
                .semantics {
                    setText { onChange(it.text); true }
                    onImeAction(imeAction) { submit(); true }
                },
            color = C.Surface2,
            focusedColor = C.FocusRaised,
            onClick = { editing = true },
        ) { focused ->
            Column(Modifier.padding(horizontal = 14.dp)) {
                Label(label, size = 12.sp, color = if (focused) C.AccentFocus else C.Muted)
                val shown = when {
                    value.isEmpty() -> if (focused) "Press OK to type" else ""
                    password -> "•".repeat(value.length.coerceAtMost(24))
                    else -> value
                }
                Label(shown, size = 15.sp, color = if (value.isEmpty()) C.Muted else C.Text)
            }
        }
        LaunchedEffect(Unit) {
            if (wasEditing) {
                wasEditing = false
                val back = reclaim && !handedOn
                reclaim = false; handedOn = false
                // Left by moving to something else: that keeps the highlight.
                if (!back) return@LaunchedEffect
                // Keep asking until the field really has the highlight (~1 s at most).
                for (frame in 0 until 60) {
                    androidx.compose.runtime.withFrameNanos { }
                    if (boxHas) break
                    runCatching { boxFocus.requestFocus() }
                }
            }
        }
    } else {
        var tfv by remember { mutableStateOf(TextFieldValue(value, if (selectAll) TextRange(0, value.length) else TextRange(value.length))) }
        if (tfv.text != value) tfv = TextFieldValue(value, TextRange(value.length))
        val fieldModifier = modifier.fillMaxWidth().focusRequester(fieldFocus).onFocusChanged {
                FocusSpots.typing = it.isFocused
                if (it.isFocused) hadFocus = true
                else if (hadFocus) { hadFocus = false; editing = false }
            }
        val actions = KeyboardActions(
            onDone = { submit() },
            onSearch = { submit() },
            onGo = { submit() },
            onNext = { submit() },
        )
        val options = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Uri, imeAction = imeAction)
        val transform = if (password) PasswordVisualTransformation() else VisualTransformation.None
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { FocusSpots.typing = false } }
        if (android.os.Build.FINGERPRINT == "robolectric") {
            // JVM tests: a plain field with no cursor. The outlined field's endlessly blinking cursor never lets
            // a test settle while a dialog has the keyboard open.
            androidx.compose.foundation.text.BasicTextField(
                value = tfv,
                onValueChange = { tfv = it; if (it.text != value) onChange(it.text) },
                singleLine = true,
                modifier = fieldModifier.height(56.dp),
                visualTransformation = transform,
                keyboardOptions = options,
                keyboardActions = actions,
                cursorBrush = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Unspecified),
                textStyle = androidx.compose.ui.text.TextStyle(color = C.Text),
            )
        } else OutlinedTextField(
            value = tfv,
            onValueChange = { tfv = it; if (it.text != value) onChange(it.text) },
            label = { Text(label) },
            singleLine = true,
            modifier = fieldModifier,
            visualTransformation = transform,
            keyboardOptions = options,
            keyboardActions = actions,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = C.Text, unfocusedTextColor = C.Text,
                focusedBorderColor = C.Accent, unfocusedBorderColor = C.Line,
                focusedLabelColor = C.Accent, unfocusedLabelColor = C.Muted, cursorColor = C.Accent,
            ),
        )
        BackHandler { finish() }
        LaunchedEffect(Unit) {
            wasEditing = true
            // In a dialog that has just opened the field may not be ready on the first frame: retry briefly.
            for (frame in 0 until 30) {
                if (runCatching { fieldFocus.requestFocus() }.isSuccess && frame > 0) break
                androidx.compose.runtime.withFrameNanos { }
            }
            if (android.os.Build.FINGERPRINT != "robolectric") keyboard?.show()
        }
    }
}

// ---------------------------------------------------------------- Playlists
private const val ADD_PLAYLIST = "__add__"

/** An action that needs a yes before it runs. */
internal class Confirm(val title: String, val message: String, val yes: String, val run: () -> Unit)

/** "This can't be undone" confirmation; Cancel has the highlight. */
@Composable
internal fun ConfirmDialog(c: Confirm, close: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = close,
        containerColor = C.Surface,
        title = { Text(c.title, color = C.Text, fontWeight = FontWeight.Bold) },
        text = { Label(c.message, size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE) },
        confirmButton = { TvButton(c.yes, primary = true) { close(); c.run() } },
        dismissButton = { TvButton("Cancel", modifier = Modifier.focusRequester(cancelFocus)) { close() } },
    )
    LaunchedEffect(c) { focusWhenReady { runCatching { cancelFocus.requestFocus() }.isSuccess } }
}

/**
 * Settings › Playlists, laid out left to right for the remote:
 * the list (Up/Down picks a playlist or "Add playlist"), then that playlist's actions and switches,
 * then the add / edit form on the far right.
 */
@Composable
fun PlaylistsScreen(vm: AppViewModel) {
    var sel by remember { mutableStateOf(vm.activePlaylist()?.id ?: vm.playlists.firstOrNull()?.id ?: ADD_PLAYLIST) }
    var editing by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    LaunchedEffect(sel) { sources = false }
    var formFocused by remember { mutableStateOf(false) }
    val selP = vm.playlists.firstOrNull { it.id == sel }
    val adding = selP == null
    val active = vm.activePlaylist()?.id
    val seenSaves = remember { mutableStateOf(vm.playlistSaved) }
    LaunchedEffect(vm.playlistSaved) {
        if (vm.playlistSaved != seenSaves.value) {
            seenSaves.value = vm.playlistSaved
            editing = false
            if (sel == ADD_PLAYLIST) sel = vm.prefs.activePlaylist ?: vm.playlists.lastOrNull()?.id ?: ADD_PLAYLIST
        }
    }

    Row(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. The list. SET-03, one rule for every settings page: at most three full columns. Settings' own section
        // list already shrinks to icons; with the highlight in the form (the 3rd column) this list narrows too.
        // #15: with the highlight in the form or Guide sources, the list steps aside altogether (the actions column
        // still names the playlist), so the right side has room; Left brings it back.
        val listW by androidx.compose.animation.core.animateDpAsState(if (formFocused && selP != null) 0.dp else if (formFocused) 140.dp else 220.dp, label = "playlistList")
        if (listW > 1.dp) LazyColumn(Modifier.width(listW).fillMaxHeight().staysInSection().dimWhenInactive(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text("Playlists", color = C.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
            if (!formFocused) item { Label("Up/Down to choose · Right for options", size = 12.sp, modifier = Modifier.padding(bottom = 4.dp)) }
            item(key = "add") {
                Focusable(
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    color = if (adding) C.Surface2 else C.Surface,
                    onFocus = { if (sel != ADD_PLAYLIST) { sel = ADD_PLAYLIST; editing = false } },
                    onClick = { sel = ADD_PLAYLIST; editing = false },
                ) {
                    Text("＋", color = C.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, end = 10.dp))
                    Label("Add playlist", size = 15.sp, color = C.Text, weight = FontWeight.SemiBold)
                }
            }
            items(vm.playlists, key = { "pl-" + it.id }) { p ->
                val on = p.id == sel
                Focusable(
                    modifier = Modifier.fillMaxWidth().height(58.dp).activePath(on),
                    color = if (on) C.Surface2 else C.Surface,
                    onFocus = { if (sel != p.id) { sel = p.id; editing = false } },
                    onClick = { sel = p.id },
                ) {
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Label(p.name, size = 15.sp, color = if (p.enabled) C.Text else C.Muted, weight = FontWeight.SemiBold)
                        // Dec 2, 2026 (owner): the card's yellow line is the last update (the content types are under Details).
                        val line = if (p.enabled && p.liveOn) updatedText(vm.loadInfo(p.id), short = true).first else playlistState(p, false)
                        Label(line, size = 12.sp, color = if (p.enabled) C.Accent else C.Muted, modifier = Modifier.testTag("pl-updated-" + p.id))
                    }
                    if (on) Glyph("›", C.Accent, 20.sp, Modifier.padding(end = 10.dp))
                }
            }
            if (vm.playlists.isEmpty()) item { Label("No playlists yet. Avid Viewer doesn't include any channels; add your provider.", size = 12.sp, lines = Int.MAX_VALUE) }
        }

        // 2. Actions and switches for the chosen playlist
        if (selP != null) {
            LazyColumn(Modifier.width(250.dp).fillMaxHeight().staysInSection().dimWhenInactive(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(Modifier.padding(bottom = 4.dp)) {
                        Label(selP.name, size = 17.sp, color = C.Text, weight = FontWeight.Bold, lines = 2)
                        Label(if (selP.isXtream) "Xtream Codes" else "M3U link", size = 12.sp)
                        vm.expiries[selP.id]?.let { at -> Label(expiryText(at), size = 12.sp, color = if (at - System.currentTimeMillis() < 30 * 86_400_000L) C.Accent else C.Soft, modifier = Modifier.testTag("pl-expiry")) }
                    }
                }
                item { TvButton("✎  Edit", modifier = Modifier.fillMaxWidth(), selected = editing) { editing = true; sources = false } }
                item { TvButton("▤  Guide sources", modifier = Modifier.fillMaxWidth().testTag("pl-guide-sources"), selected = sources) { sources = true; editing = false } }
                item {
                    TvButton(if (vm.busy) "Working…" else "↻  Refresh", modifier = Modifier.fillMaxWidth(), busy = vm.busy) {
                        if (!vm.busy) confirm = Confirm(
                            "Refresh ${selP.name}?",
                            "Your saved channels, guide, movies and series for this playlist are replaced with what your provider has now. This can't be undone.",
                            "Refresh",
                        ) { vm.refreshPlaylist(selP.id) }
                    }
                }
                item {
                    TvButton("✕  Remove", modifier = Modifier.fillMaxWidth()) {
                        confirm = Confirm(
                            "Remove ${selP.name}?",
                            "The playlist, its login and everything saved from it are deleted from this device. This can't be undone. To keep it for later, turn it off instead.",
                            "Remove",
                        ) {
                            vm.removePlaylist(selP.id)
                            sel = vm.playlists.firstOrNull()?.id ?: ADD_PLAYLIST
                            editing = false
                        }
                    }
                }
                item { Spacer(Modifier.height(4.dp)) }
                item { MiniToggle("Playlist on", if (selP.enabled) "Shown in the guide, search and Sports" else "Hidden everywhere; nothing is deleted", selP.enabled) { vm.setPlaylistEnabled(selP.id, !selP.enabled) } }
                item { MiniToggle("Live TV & guide", if (selP.liveOn) "Channels and TV guide load" else "Live channels aren't loaded", selP.liveOn, enabled = selP.enabled) { vm.setPlaylistContent(selP.id, !selP.liveOn, selP.vodOn) } }
                item {
                    // 1.18.0: how this playlist's channels are sorted (every category, profile and TV). OK steps through.
                    val mode = vm.channelSortOf(selP.id)
                    val next = when (mode) { SORT_PROVIDER -> SORT_AZ; SORT_AZ -> SORT_MANUAL; else -> SORT_PROVIDER }
                    androidx.compose.foundation.layout.Box(Modifier.testTag("channel-sort")) { OptionRow("Channel order: " + vm.sortLabel(mode)) { vm.setChannelSort(selP.id, next) } }
                }
                item { MiniToggle("Movies & series", if (selP.vodOn) "Movies and series load" else "Movies and series aren't loaded", selP.vodOn, enabled = selP.enabled) { vm.setPlaylistContent(selP.id, selP.liveOn, !selP.vodOn) } }
                vm.status?.let { st -> item { Label(st, size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE, modifier = Modifier.padding(top = 4.dp)) } }
            }
        }

        // 3. Add or edit form (far right)
        Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(C.Surface).onFocusChanged { formFocused = it.hasFocus }) {
            when {
                adding && vm.accountEmail == null -> LinkToAddPane(vm)
                adding -> PlaylistForm(vm, null, onCancel = null) { f ->
                    vm.addPlaylist(f.name, f.type, f.server, f.user, f.pass, f.m3u, f.epg, f.liveOn, f.vodOn)
                }
                editing -> PlaylistForm(vm, selP, onCancel = { editing = false }) { f ->
                    confirm = Confirm(
                        "Save changes to ${selP!!.name}?",
                        "If you changed the server, login or links, the saved channels and guide are cleared and downloaded again. Favorites from the old details may no longer match. This can't be undone.",
                        "Save",
                    ) { vm.updatePlaylist(selP.id, f.name, f.type, f.server, f.user, f.pass, f.m3u, f.epg) }
                }
                sources && selP != null -> GuideSourcesPane(vm, selP) { t, m, y, r -> confirm = Confirm(t, m, y, r) }
                else -> PlaylistDetails(selP!!, selP.id == active, vm.expiries[selP.id], vm.loadInfo(selP.id))
            }
        }
    }

    confirm?.let { c ->
        val cancelFocus = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = C.Surface,
            title = { Text(c.title, color = C.Text, fontWeight = FontWeight.Bold) },
            text = { Label(c.message, size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE) },
            confirmButton = { TvButton(c.yes, primary = true) { confirm = null; c.run() } },
            dismissButton = { TvButton("Cancel", modifier = Modifier.focusRequester(cancelFocus)) { confirm = null } },
        )
        LaunchedEffect(c) { focusWhenReady { runCatching { cancelFocus.requestFocus() }.isSuccess } }
    }
}

private fun playlistState(p: com.avidviewer.tv.data.Playlist, active: Boolean): String = when {
    !p.enabled -> "Off"
    !p.liveOn && !p.vodOn -> "Nothing loaded"
    else -> listOfNotNull(if (p.liveOn) "Live TV" else null, if (p.vodOn) "Movies & series" else null).joinToString(" · ")
}

@Composable
private fun MiniToggle(title: String, desc: String, on: Boolean, enabled: Boolean = true, onToggle: () -> Unit) =
    SettingSwitch(title, if (enabled) desc else "Turn the playlist on first", on, enabled = enabled, compact = true, onToggle = onToggle)

@Composable
private fun PlaylistDetails(p: com.avidviewer.tv.data.Playlist, active: Boolean, expiresAt: Long? = null, loadInfo: AppViewModel.LoadInfo? = null) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Details", color = C.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        DetailLine("Name", p.name)
        DetailLine("Type", if (p.isXtream) "Xtream Codes" else "M3U link")
        if (p.isXtream) {
            DetailLine("Server", p.server)
            DetailLine("Username", p.username)
            DetailLine("Password", "•••••• (stored encrypted on this device)")
        } else {
            DetailLine("Playlist link", p.m3uUrl)
        }
        DetailLine("TV guide", p.epgUrl.ifBlank { if (p.isXtream) "From your login" else "From the playlist, if it lists one" })
        DetailLine("Status", playlistState(p, active).ifBlank { "On" })
        DetailLine("Loads", listOfNotNull(if (p.liveOn) "Live TV" else null, if (p.vodOn) "Movies & series" else null).joinToString(" · ").ifEmpty { "Nothing" })
        if (expiresAt != null) DetailLine("Subscription", expiryText(expiresAt))
        DetailLine("Last update", updatedText(loadInfo).first)
        Label("Choose Edit to change these details.", size = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column {
        Label(label, size = 12.sp)
        Label(value, size = 14.sp, color = C.Text, lines = 2)
    }
}

private class PlaylistFields(
    val name: String, val type: String, val server: String, val user: String, val pass: String,
    val m3u: String, val epg: String, val liveOn: Boolean, val vodOn: Boolean,
)

/**
 * Back on a form with changes that aren't saved asks first (SET-02): "Keep editing" has the highlight, so a
 * stray Back loses nothing; Discard drops the changes and does what Back would have done ([onDiscard]).
 */
@Composable
fun DiscardGuard(dirty: Boolean, onDiscard: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty && !asking) { asking = true }
    if (!asking) return
    val keep = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = { asking = false },
        containerColor = C.Surface,
        title = { Text("Discard changes?", color = C.Text, fontWeight = FontWeight.Bold) },
        text = { Label("What you typed here hasn't been saved.", size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE) },
        confirmButton = { TvButton("Keep editing", primary = true, modifier = Modifier.focusRequester(keep)) { asking = false } },
        dismissButton = { TvButton("Discard") { asking = false; onDiscard() } },
    )
    LaunchedEffect(Unit) { focusWhenReady { runCatching { keep.requestFocus() }.isSuccess } }
}

/** The add form, or the edit form when [existing] is given. */
@Composable
private fun PlaylistForm(vm: AppViewModel, existing: com.avidviewer.tv.data.Playlist?, onCancel: (() -> Unit)?, onSubmit: (PlaylistFields) -> Unit) {
    val k = existing?.id ?: ADD_PLAYLIST
    var type by remember(k) { mutableStateOf(existing?.type ?: "xtream") }
    var name by remember(k) { mutableStateOf(existing?.name ?: "") }
    var server by remember(k) { mutableStateOf(existing?.server ?: "") }
    var user by remember(k) { mutableStateOf(existing?.username ?: "") }
    var pass by remember(k) { mutableStateOf("") }
    var open2 by remember(existing?.id) { mutableStateOf(0) }
    var open3 by remember(existing?.id) { mutableStateOf(0) }
    var open4 by remember(existing?.id) { mutableStateOf(0) }
    var toSave by remember(existing?.id) { mutableStateOf(0) }
    val saveFr = remember { FocusRequester() }
    var m3u by remember(k) { mutableStateOf(existing?.m3uUrl ?: "") }
    var epg by remember(k) { mutableStateOf(existing?.epgUrl ?: "") }
    var liveOn by remember(k) { mutableStateOf(true) }
    var vodOn by remember(k) { mutableStateOf(true) }
    val dirty = type != (existing?.type ?: "xtream") || name != (existing?.name ?: "") || server != (existing?.server ?: "") ||
        user != (existing?.username ?: "") || pass.isNotEmpty() || m3u != (existing?.m3uUrl ?: "") || epg != (existing?.epgUrl ?: "")
    DiscardGuard(dirty) {
        type = existing?.type ?: "xtream"; name = existing?.name ?: ""; server = existing?.server ?: ""; user = existing?.username ?: ""
        pass = ""; m3u = existing?.m3uUrl ?: ""; epg = existing?.epgUrl ?: ""
        if (onCancel != null) onCancel() else vm.navBack()
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text(if (existing == null) "Add playlist" else "Edit ${existing.name}", color = C.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton("Xtream Codes", selected = type == "xtream") { type = "xtream" }
                TvButton("M3U link", selected = type == "m3u") { type = "m3u" }
            }
        }
        // Next on the keyboard opens the next field; Done on the last moves to Add playlist / Save changes (BUG-044).
        val nx = androidx.compose.ui.text.input.ImeAction.Next
        item { TvField("Playlist name", name, imeAction = nx, next = { open2++ }) { name = it } }
        if (type == "xtream") {
            item { TvField("Server (DNS), e.g. http://example.com:8080", server, imeAction = nx, openSignal = open2, next = { open3++ }) { server = it } }
            item { TvField("Username", user, imeAction = nx, openSignal = open3, next = { open4++ }) { user = it } }
            item { TvField(if (existing != null) "Password (leave empty to keep the current one)" else "Password", pass, password = true, openSignal = open4, next = { toSave++ }) { pass = it } }
            item { Label("Live TV and the TV guide load from your login. Your password is stored encrypted on this device only.", size = 12.sp, lines = Int.MAX_VALUE) }
        } else {
            item { TvField("M3U playlist link", m3u, imeAction = if (existing == null) nx else androidx.compose.ui.text.input.ImeAction.Done, openSignal = open2, next = { if (existing == null) open3++ else toSave++ }) { m3u = it } }
            if (existing == null) item { TvField("TV guide (XMLTV) link, optional", epg, openSignal = open3, next = { toSave++ }) { epg = it } }
            else item { Label("Guide sources for this playlist (add, edit, remove, time offset) are under ▤ Guide sources.", size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE) }
        }
        if (existing == null) item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label("Load from this playlist", size = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvButton((if (liveOn) "✓ " else "") + "Live TV & guide", selected = liveOn) { liveOn = !liveOn }
                    TvButton((if (vodOn) "✓ " else "") + "Movies & series", selected = vodOn) { vodOn = !vodOn }
                }
            }
        }
        item {
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LaunchedEffect(toSave) { if (toSave > 0) focusWhenReady(vm, frames = 30) { runCatching { saveFr.requestFocus() }.isSuccess } }
                TvButton(if (vm.busy) "Working…" else if (existing == null) "Add playlist" else "Save changes", primary = true, busy = vm.busy, modifier = Modifier.focusRequester(saveFr)) {
                    if (!vm.busy) {
                        onSubmit(PlaylistFields(name, type, server, user, pass, m3u, epg, liveOn, vodOn))
                        if (existing == null) pass = ""
                    }
                }
                if (onCancel != null) TvButton("Cancel") { onCancel() }
            }
        }
        if (existing == null) vm.status?.let { st -> item { Label(st, size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE) } }
        // 1.14.0: or enter it on a phone at avidviewer.app/playlists and send it to this device.
        if (existing == null) item {
            Label("Easier with a phone: link this device to your account (Settings › Account), then add playlists at avidviewer.app/playlists.", size = 12.sp, color = C.Soft, lines = 2)
        }
    }
}

// ---------------------------------------------------------------- Settings
private val ZONES = listOf(
    "auto" to "Auto", "device" to "Device",
    "America/New_York" to "Eastern", "America/Chicago" to "Central", "America/Denver" to "Mountain",
    "America/Phoenix" to "Arizona", "America/Los_Angeles" to "Pacific", "America/Anchorage" to "Alaska",
    "Pacific/Honolulu" to "Hawaii", "America/Halifax" to "Atlantic",
)

private data class SettingsSection(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
/**
 * A settings section's content: Up/Down never leave it; Left at its left edge goes to the section
 * it belongs to in the list ([sectionFr], not whichever row happens to be nearest, NAV-02); Right
 * into it lands on its first control ([firstFr], NAV-10).
 */
private fun Modifier.staysInSection(sectionFr: FocusRequester? = null, firstFr: FocusRequester? = null, firstOn: () -> Boolean = { false }): Modifier = this
    .focusProperties {
        exit = { dir ->
            when (dir) {
                androidx.compose.ui.focus.FocusDirection.Up, androidx.compose.ui.focus.FocusDirection.Down -> FocusRequester.Cancel
                androidx.compose.ui.focus.FocusDirection.Left -> sectionFr ?: FocusRequester.Default
                else -> FocusRequester.Default
            }
        }
        // Only while the stop is on screen (scrolled away, a lazy list has dropped it and asking it would crash).
        if (firstFr != null) enter = { dir -> if (dir == androidx.compose.ui.focus.FocusDirection.Right && firstOn()) firstFr else FocusRequester.Default }
    }
    .focusGroup()

private val SECTIONS = listOf(
    // 1.12.0: Account first (linking and backups); Settings still opens on Playlists.
    SettingsSection("account", "Account", NavIcons.Profiles),
    SettingsSection("playlists", "Playlists", NavIcons.Playlists),
    SettingsSection("profiles", "Profiles", NavIcons.Profiles),
    SettingsSection("channels", "List Editor", NavIcons.Manage),
    SettingsSection("location", "Location & weather", NavIcons.Location),
    SettingsSection("display", "Display & time", NavIcons.Guide),
    SettingsSection("guide", "TV guide", NavIcons.Guide),
    SettingsSection("sports", "Sports tab", NavIcons.Sports),
    SettingsSection("discover", "Discover", NavIcons.Discover),
    SettingsSection("playback", "Playback", NavIcons.Live),
    SettingsSection("privacy", "Privacy & analytics", NavIcons.Privacy),
    SettingsSection("storage", "Storage", NavIcons.Storage),
    SettingsSection("about", "Updates & about", NavIcons.Settings),
)

/**
 * An invisible stop at the top of a settings page: entering the page lands here, and it hands the
 * highlight straight down to the page's first control (whatever kind of control that is).
 */
@Composable
private fun FirstControlStop(fr: FocusRequester, on: androidx.compose.runtime.MutableState<Boolean>) {
    androidx.compose.runtime.DisposableEffect(fr) { on.value = true; onDispose { on.value = false } }
    val fm = androidx.compose.ui.platform.LocalFocusManager.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.foundation.layout.Box(
        // Full width and 1 dp high: never "to the left" of a control, so Left from the page can't land here.
        Modifier.fillMaxWidth().height(1.dp).focusRequester(fr)
            // "Next" follows the page's order, so this is its first control (the leftmost of a row of buttons),
            // where "Down" picked whichever was nearest the middle.
            .onFocusChanged { if (it.isFocused) scope.launch { fm.moveFocus(androidx.compose.ui.focus.FocusDirection.Next) } }
            .focusable(),
    )
}

/** Settings: sections on the left (OK opens one), options on the right. */
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val p = vm.prefs
    val section = SECTIONS.firstOrNull { it.id == vm.settingsSection }?.id ?: "playlists"
    // The section list shows names while it has focus; once you move into a section it shrinks to icons,
    // giving the page the width. Moving back left (or Back) brings the names back.
    var compact by remember { mutableStateOf(false) }
    var settingsConfirm by remember { mutableStateOf<Confirm?>(null) }
    settingsConfirm?.let { c -> ConfirmDialog(c) { settingsConfirm = null } }
    val listWidth by androidx.compose.animation.core.animateDpAsState(if (compact) 64.dp else 230.dp, label = "settingsNav")
    // One handle per section row, so Left and Back from a section come back to its own row.
    val sectionFrs = remember { SECTIONS.associate { it.id to FocusRequester() } }
    // The first control of a section (a hidden stop at the top of the page that hands the highlight down).
    val firstFr = remember(section) { FocusRequester() }
    val firstOn = remember(section) { mutableStateOf(false) }
    // OK on a section: once its page is on screen, step into it (as Right does: its first control).
    var openTick by remember { mutableStateOf(0) }
    val fm = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(openTick) {
        if (openTick > 0) focusWhenReady(vm, frames = 60, isFocused = { vm.settingsInContent }) { fm.moveFocus(androidx.compose.ui.focus.FocusDirection.Right) }
    }
    // Back inside a section goes up one level, to its row in the section list (NAV-07); Back there opens the menu.
    LaunchedEffect(vm.settingsBackTick) {
        if (vm.settingsBackTick > 0) focusWhenReady(vm) { runCatching { sectionFrs[section]?.requestFocus() }.isSuccess }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.settingsInContent = false } }
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.width(listWidth).fillMaxHeight().background(C.Bg).dimWhenInactive()
                // More sections than fit on a TV screen: the list scrolls to keep the highlighted one in view.
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(if (compact) 6.dp else 10.dp)
                .onFocusChanged { if (it.hasFocus) compact = false },
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (compact) Spacer(Modifier.height(44.dp))
            else Text("Settings", color = C.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 10.dp))
            SECTIONS.forEach { sec ->
                val on = sec.id == section
                Focusable(
                    modifier = Modifier.fillMaxWidth().height(42.dp).focusRequester(sectionFrs.getValue(sec.id)).activePath(on)
                        .then(if (sec.id == "playlists") Modifier.entryFocus(vm, Screen.SETTINGS) else Modifier),
                    color = if (on) C.Surface2 else androidx.compose.ui.graphics.Color.Transparent,
                    // Highlighting a section only shows its summary; OK opens it and moves into it (NAV-08).
                    onClick = { vm.settingsSection = sec.id; openTick++ },
                ) {
                    androidx.compose.material3.Icon(sec.icon, contentDescription = if (compact) sec.title else null, tint = if (on) C.Accent else C.Muted, modifier = Modifier.padding(start = if (compact) 12.dp else 10.dp).width(20.dp).height(20.dp))
                    if (!compact) Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Label(sec.title, size = 14.sp, color = if (on) C.Text else C.Soft, weight = if (on) FontWeight.Bold else FontWeight.Normal)
                        sectionSummary(vm, sec.id)?.let { Label(it, size = 12.sp) }
                    }
                }
            }
        }
        // Up/Down never leave the section you're in: at the top or bottom of its options the highlight stays put
        // (only Left goes back to the list of sections).
        val generic = section != "playlists" && section != "channels"
        Column(Modifier.weight(1f).fillMaxHeight().onFocusChanged { vm.settingsInContent = it.hasFocus; if (it.hasFocus) compact = true }
            .staysInSection(sectionFrs[section], if (generic) firstFr else null) { firstOn.value }) {
            when (section) {
                "playlists" -> PlaylistsScreen(vm)
                "channels" -> ListEditor(vm)
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FirstControlStop(firstFr, firstOn)
                        Text(SECTIONS.first { it.id == section }.title, color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    when (section) {
                        "location" -> locationSettings(vm)
                        "display" -> displaySettings(vm)
                        "guide" -> guideSettings(vm) { t, m, y, r -> settingsConfirm = Confirm(t, m, y, r) }
                        "sports" -> sportsSettings(vm)
                        "discover" -> discoverSettings(vm) { settingsConfirm = it }
                        "playback" -> item {
                            SettingBlock("Stream format (Xtream)", "If channels won't play, try the other format. Applies after Refresh in Playlists.") {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TvButton("MPEG-TS (.ts)", selected = p.streamFormat == "ts") { vm.updatePrefs { it.copy(streamFormat = "ts") } }
                                    TvButton("HLS (.m3u8)", selected = p.streamFormat == "m3u8") { vm.updatePrefs { it.copy(streamFormat = "m3u8") } }
                                }
                            }
                        }
                        "privacy" -> privacySettings(vm) { settingsConfirm = it }
                        "account" -> accountSettings(vm) { settingsConfirm = it }
                        "profiles" -> profilesSettings(vm) { settingsConfirm = it }
                        "storage" -> {
                            item {
                                Label("The cache holds copies of channel logos, posters and recently streamed video, so screens load faster. Clearing it never removes your playlists, favorites, lists, TV guide, watch history or settings.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
                            }
                            item {
                                ToggleRow(
                                    "Clear cache on exit",
                                    if (p.clearCacheOnExit) "On: every time you leave Avid Viewer, the cache is emptied. Logos and posters download again the next time you open the app, so the first screens may load more slowly."
                                    else "Off: the cache is kept between visits, so logos and posters appear right away. Turn this on to free up storage each time you leave the app.",
                                    p.clearCacheOnExit,
                                ) {
                                    vm.updatePrefs { it.copy(clearCacheOnExit = !it.clearCacheOnExit) }
                                }
                            }
                            item {
                                var size by remember { mutableStateOf(vm.store.cacheSizeBytes()) }
                                var note by remember { mutableStateOf<String?>(null) }
                                fun mb(b: Long) = if (b < 1024 * 1024) "${b / 1024} KB" else "${b / (1024 * 1024)} MB"
                                SettingBlock("Cache size: ${mb(size)}", "Clear it now to free up that space. Your playlists and settings stay as they are.") {
                                    TvButton("Clear cache now") {
                                        settingsConfirm = Confirm("Clear the cache?", "Logos and posters (${mb(size)}) will download again as you browse. Playlists and settings stay.", "Clear cache") {
                                            val before = size
                                            vm.store.clearCache(); size = vm.store.cacheSizeBytes()
                                            note = "Cleared ${mb((before - size).coerceAtLeast(0))}. Logos and posters will download again as you browse."
                                        }
                                    }
                                    note?.let { Label(it, size = 12.sp, color = C.Accent, lines = Int.MAX_VALUE) }
                                }
                            }
                        }
                        "about" -> {
                            vm.lastCrash?.let { crash ->
                                item {
                                    SettingBlock("Last crash", "The app closed unexpectedly. Report issue sends these details to avidviewer.app (no playlists, addresses or logins) and then clears them.") {
                                        Label(crash.lines().take(14).joinToString("\n"), size = 11.sp, color = C.Soft, lines = Int.MAX_VALUE)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TvButton(if (vm.crashReportBusy) "Sending…" else "Report issue", primary = true, busy = vm.crashReportBusy, modifier = Modifier.testTag("settings-crash-report")) { vm.reportCrash() }
                                            TvButton("Clear crash report") { settingsConfirm = Confirm("Clear the crash report?", "Its details can't be shared after this.", "Clear") { vm.clearCrash() } }
                                        }
                                        vm.crashReportStatus?.let { Label(it, size = 12.sp, color = C.Accent, lines = 3) }
                                    }
                                }
                            }
                            item { BugReportBlock(vm) }
                            item { GuideAndDriverBlock() }
                            item { BackupBlock(vm) }
                            item {
                                SettingBlock("App updates", "Installed: version ${vm.installed.second}" + (vm.update?.let { " · version ${it.versionName} available" } ?: "")) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (vm.update != null) TvButton(if (vm.updateBusy) "Working…" else "Download and install", primary = true, busy = vm.updateBusy) { if (!vm.updateBusy) vm.installUpdate() }
                                        if (vm.updateFile != null && !vm.updateBusy) TvButton("Open installer", modifier = Modifier.testTag("update-open-installer")) { vm.openInstaller() }
                                        TvButton("Check now") { vm.checkForUpdate() }
                                    }
                                    SettingSwitch("Check for updates automatically", "Looks for a new version when the app starts.", p.autoUpdateCheck, compact = true) { vm.updatePrefs { it.copy(autoUpdateCheck = !it.autoUpdateCheck) } }
                                    vm.updateStatus?.let { Label(it, size = 12.sp, color = C.Soft, lines = 3) }
                                }
                            }
                            if (vm.inBeta || vm.betaInstalled) item(key = "beta") {
                                SettingBlock("Beta", Updater.betaText(vm.inBeta)) {
                                    Label("BETA", size = 12.sp, color = C.Accent, modifier = Modifier.testTag("beta-tag"))
                                }
                            }
                            item(key = "playback-log") {
                                @Suppress("UNUSED_VARIABLE") val rev = vm.playbackLogRev
                                val log = vm.playbackLog
                                SettingBlock("Playback log", "When video freezes or stops, the app notes what happened and the likely cause (network, provider or this TV). It's sent to Avid Viewer (and, on a linked device, shows at avidviewer.app › Reports) without channel or title names: each one is a short code (e.g. Live channel 4F2A) that can't be turned back into a name. Never addresses or logins.") {
                                    Label(log.summary(), size = 13.sp, color = C.Soft, lines = 2, modifier = Modifier.testTag("playback-log-summary"))
                                    log.problems().takeLast(3).reversed().forEach { e ->
                                        Label("• " + e.what + ": " + e.text, size = 11.sp, color = C.Muted, lines = 3)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TvButton(if (vm.playbackLogBusy) "Sending…" else "Send playback log", primary = true, busy = vm.playbackLogBusy, modifier = Modifier.testTag("settings-send-playback-log")) { vm.sendPlaybackLog() }
                                        TvButton("Clear log") { settingsConfirm = Confirm("Clear the playback log?", "Freezes logged so far can't be sent after this.", "Clear") { vm.clearPlaybackLog() } }
                                    }
                                    SettingSwitch("Send it automatically", "At most once a day, when there were freezes or errors since the last send.", p.autoSendPlaybackLog, compact = true) { vm.updatePrefs { it.copy(autoSendPlaybackLog = !it.autoSendPlaybackLog) } }
                                    vm.playbackLogStatus?.let { Label(it, size = 12.sp, color = C.Accent, lines = 2) }
                                }
                            }
                            item { Label("Avid Viewer ${appVersion(vm)} · Bring your own provider; no channels are included.", size = 12.sp, lines = Int.MAX_VALUE) }
                            item {
                                SettingBlock("Credits", "This product uses the TMDB API but is not endorsed or certified by TMDB.") {
                                    Label("Streaming availability data provided by JustWatch.", size = 12.sp, color = C.Soft)
                                    Label("Weather by Open-Meteo. Sports scores from ESPN's public scoreboard.", size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sectionSummary(vm: AppViewModel, id: String): String? = when (id) {
    "playlists" -> "${vm.playlists.size} added" + (vm.playlists.count { !it.enabled }.takeIf { it > 0 }?.let { " · $it off" } ?: "")
    "channels" -> (vm.prefs.hiddenGroups.size + vm.prefs.hiddenChannels.size).let { if (it == 0) "Nothing hidden" else "$it hidden" }
    "guide" -> "Every ${vm.prefs.guideRefreshHours} h" + (vm.epgMatchCount().takeIf { it > 0 }?.let { " · $it matched" } ?: "")
    "location" -> vm.prefs.postalCode.ifBlank { null }?.let { "$it · ${vm.prefs.placeName.substringBefore(',')}" } ?: "Not set"
    "display" -> vm.zoneLabel()
    "sports" -> "${vm.sportLeagues().count { it.on }} leagues on"
    "discover" -> if (vm.prefs.tmdbKeyEnc.isBlank()) "Needs TMDB key" else "${vm.prefs.myServices.size} services"
    "privacy" -> if (vm.prefs.historyPaused) "History paused" else "History on"
    "profiles" -> if (vm.profiles.multiple) "${vm.profiles.list.size} profiles · ${vm.profile.name}" else "Just you"
    "about" -> vm.update?.let { "Update ${it.versionName} available" } ?: ("Version ${vm.installed.second}" + if (vm.inBeta) " · Beta" else "")
    "account" -> vm.accountEmail ?: "Not linked"
    else -> null
}

private fun androidx.compose.foundation.lazy.LazyListScope.locationSettings(vm: AppViewModel) {
    val p = vm.prefs
    item {
        var code by remember(p.postalCode) { mutableStateOf(p.postalCode) }
        SettingBlock(
            "Postal code",
            if (p.postalCode.isBlank()) "US ZIP or Canadian postal code. Used for weather and the Auto time zone. Only the code is sent, to Open-Meteo."
            else "${p.postalCode} · ${p.placeName}",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Done on the keyboard saves too; Back with an unsaved code asks first (SET-02).
                TvField("Postal code", code, modifier = Modifier.width(220.dp), onSubmit = { if (code != p.postalCode) vm.setPostalCode(code) }) { code = it.take(8) }
                DiscardGuard(code != p.postalCode) { code = p.postalCode; vm.navBack() }
                TvButton("Save", primary = true) { vm.setPostalCode(code) }
            }
            vm.postalStatus?.let { Label(it, size = 12.sp, color = C.Soft) }
        }
    }
    item { ToggleRow("Show weather", "Current conditions under the clock, refreshed every 30 minutes", p.showWeather) { vm.toggleWeather() } }
    item { ToggleRow("Suggest local channels", "At the top of ★ Favorites: channels from your playlists that look local to your postal code. Favorites aren't suggested.", p.showSuggestions) { vm.setShowSuggestions(!p.showSuggestions) } }
    if (p.dismissedSuggestions.isNotEmpty()) item {
        SettingBlock("Dismissed suggestions", "${p.dismissedSuggestions.size} channel(s) you dismissed won't be suggested again.") {
            TvButton("Show them again") { vm.restoreSuggestions() }
        }
    }
    item {
        SettingBlock("Temperature units", vm.weatherLine()?.let { "Now: $it" } ?: "Set a postal code to see the weather.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton("°F", selected = p.units == "F") { vm.setUnits("F") }
                TvButton("°C", selected = p.units == "C") { vm.setUnits("C") }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.displaySettings(vm: AppViewModel) {
    val p = vm.prefs
    item(key = "display-theme") {
        SettingBlock("Theme", "Colours for ${vm.profile.name}. Every profile has its own; change another's in Profiles.") {
            ThemePicker(vm.profile.theme) { vm.setTheme(it) }
        }
    }
    item { ToggleRow("Show clock", "Time and date in the menu and the full-screen info bar", p.showClock) { vm.updatePrefs { it.copy(showClock = !it.showClock) } } }
    item {
        SettingBlock("Time zone", "Guide times, program times and the clock use this zone. Now: ${vm.fmtTime(vm.now)} ${vm.zoneLabel()}") {
            Label(vm.timeZoneSource(), size = 12.sp, color = C.Soft)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ZONES.forEach { (id, label) -> TvButton(label, selected = p.timeZone == id) { vm.updatePrefs { it.copy(timeZone = id) } } }
            }
        }
    }
}

/** Watch history and a viewing summary, all computed and kept on this device. */
/**
 * Settings › Account (1.11.0): link this TV to an avidviewer.app account with a code shown here (and a QR code for
 * avidviewer.app/link), or sign it out. Linking sends only the TV's name, model and app version.
 */
/** Nov 20, 2026: this device's code was entered on an account that already has the most devices it can have. */
@Composable
internal fun LinkFullNotice(vm: AppViewModel, size: androidx.compose.ui.unit.TextUnit = 14.sp) {
    val n = vm.linkFull
    if (n <= 0) return
    Label(
        "That account already has $n devices, the most it can have. Remove one you no longer use at avidviewer.app/devices, then choose Add this device again. This code keeps working.",
        size = size, color = C.Live, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE, modifier = Modifier.testTag("link-full"),
    )
}

/** The code and QR code for linking this TV at avidviewer.app/link (Settings › Account and the welcome screen). */
@Composable
internal fun LinkCodePanel(vm: AppViewModel, code: AppViewModel.LinkCode) {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        QrCode(code.qrUrl, Modifier.size(170.dp).testTag("account-qr"))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("On your phone or computer, go to", size = 14.sp, color = C.Soft)
            Label("avidviewer.app/link", size = 22.sp, color = C.Text, weight = FontWeight.Bold)
            Label("and enter this code (or scan the QR code):", size = 14.sp, color = C.Soft)
            Label(com.avidviewer.tv.data.AccountApi.pretty(code.code), size = 40.sp, color = C.Accent, weight = FontWeight.Bold, modifier = Modifier.testTag("account-code"))
            val mins = ((code.expiresAt - vm.now) / 60_000L + 1).coerceAtLeast(1)
            Label("The code works for $mins more minute${if (mins == 1L) "" else "s"}. This screen updates by itself once you've approved it.", size = 13.sp, color = C.Muted, lines = 2)
            LinkFullNotice(vm)
            TvButton("Cancel") { vm.cancelLinking() }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.accountSettings(vm: AppViewModel, ask: (Confirm) -> Unit) {
    val email = vm.accountEmail
    val code = vm.linkCode
    when {
        email != null -> item {
            SettingBlock("Linked to $email", "This device is \"${vm.accountTvName}\" on your account. Rename or remove it at avidviewer.app/account. Backups of this device go to your account (Settings › Updates & about › Backup & restore).") {
                TvButton("Sign out of this device", modifier = Modifier.testTag("account-signout")) {
                    ask(Confirm("Sign out of this device?", "It will no longer be linked to $email. Playlists, favorites and settings on this device stay as they are.", "Sign out") { vm.signOutOfAccount() })
                }
            }
        }
        code != null -> item { LinkCodePanel(vm, code) }
        else -> item {
            SettingBlock("Link this device to your account", "Sign in at avidviewer.app to manage your playlists, profiles and devices in one place. Linking lets this device get playlists and profiles from your account, back up to it and restore another device's backup. Linking itself shares only this device's name, model and app version.") {
                TvButton("Link this device", primary = true, modifier = Modifier.testTag("account-link")) { vm.startLinking() }
            }
        }
    }
    // 1.15.0: the account's profiles on this device, and what each one has.
    if (email != null && vm.profiles.managed) item {
        val lines = vm.profiles.list.filter { it.remoteId.isNotEmpty() }.map { p ->
            val pls = vm.playlists.filter { pl -> pl.remoteId.isNotEmpty() && pl.visibleTo(p) && pl.profiles != null }.map { it.name }
            p.name + (if (p.kids) " (Kids)" else "") + " · " + (pls.joinToString(", ").ifEmpty { "no playlists from the account yet" })
        }
        SettingBlock("Profiles on this device",
            (if (lines.isEmpty()) "None yet. Choose this device's profiles at avidviewer.app/devices." else lines.joinToString("\n")) +
                "\n\nProfiles, their playlists and what they can see are managed at avidviewer.app. Changes arrive within a minute.") {
            TvButton("Check for changes now", modifier = Modifier.testTag("account-sync")) { vm.syncAccountPlaylists() }
        }
    }
    vm.accountStatus?.let { st -> item { Label(st, size = 13.sp, color = C.Accent, lines = Int.MAX_VALUE, modifier = Modifier.testTag("account-status")) } }
}

private fun androidx.compose.foundation.lazy.LazyListScope.privacySettings(vm: AppViewModel, ask: (Confirm) -> Unit) {
    val p = vm.prefs
    item { Label("Everything here stays on this device in the app's private storage. Nothing is uploaded or backed up to the cloud.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE) }
    item { ToggleRow("Pause watch history", "Stop recording what you watch. Existing history is kept until you clear it.", p.historyPaused) { vm.updatePrefs { it.copy(historyPaused = !it.historyPaused) } } }
    item {
        val week = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val recent = vm.history.filter { it.time >= week }
        val hours = recent.sumOf { it.seconds } / 3600.0
        val top = recent.groupBy { it.key }.mapValues { (_, l) -> l.sumOf { it.seconds } }.toList().sortedByDescending { it.second }.take(5)
        SettingBlock("Your viewing, last 7 days", if (recent.isEmpty()) "No viewing recorded this week." else "%.1f hours across %d channels".format(hours, recent.map { it.key }.distinct().size)) {
            top.forEachIndexed { i, (key, secs) ->
                val name = vm.channel(key)?.let { vm.channelName(it) } ?: "Channel from another playlist"
                Label("${i + 1}.  $name  ·  ${secs / 3600}h ${(secs / 60) % 60}m", size = 13.sp, color = C.Text)
            }
        }
    }
    item {
        SettingBlock("Watch history", if (vm.history.isEmpty()) "No watch history" else "${vm.history.size} viewing sessions from the last 90 days") {
            TvButton("Clear watch history") { ask(Confirm("Clear watch history?", "All ${vm.history.size} viewing sessions will be deleted. This can't be undone.", "Clear history") { vm.clearHistory() }) }
        }
    }
}

@Composable
private fun BugReportBlock(vm: AppViewModel) {
    val version = appVersion(vm)
    val crash = vm.lastCrash
    val details = remember(version, crash) { com.avidviewer.tv.data.BugReport.details(version, crash) }
    // Nov 20: the QR code opens avidviewer.app's Report a problem page for this device. No email: when the site can't be
    // reached, say so and keep trying every 30 seconds while this is on screen.
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { if (vm.bugFormUrl == null) vm.loadBugForm(); kotlinx.coroutines.delay(30_000) } }
    val form = vm.bugFormUrl
    SettingBlock(
        "Report a bug",
        when {
            form != null -> "Something not working? Scan the code with your phone to tell us on avidviewer.app: this device's details are sent with it." +
                (if (vm.account.linked) " Follow it afterwards at avidviewer.app › Reports." else "")
            vm.bugFormFailed -> "avidviewer.app can't be reached right now, so the Report a problem page isn't ready. Check this device's internet connection; it tries again by itself."
            else -> "Getting the Report a problem page ready…"
        },
        focusable = true,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (form != null) QrCode(form, Modifier.size(132.dp).testTag("bug-qr"))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (form != null) {
                    Label("Report a problem", size = 16.sp, color = C.Accent, weight = FontWeight.Bold)
                    Label("Scan with your phone's camera. The page knows it's this device; no sign-in needed.", size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE)
                }
                details.forEach { (k, v) -> Label("$k: $v", size = 12.sp, color = C.Text, lines = Int.MAX_VALUE) }
                Label("No playlists, logins or provider addresses are included.", size = 11.sp, color = C.Muted, lines = Int.MAX_VALUE)
            }
        }
    }
}

/**
 * Nov 25, 2026: how to get a free TMDB key, with what to enter in each field of TMDB's form (it asks about the
 * "application"), and a QR code for the same steps on a phone (avidviewer.app/tmdb, with copy buttons).
 */
@Composable
private fun TmdbHowTo(saved: Boolean) {
    val L = com.avidviewer.tv.data.Links
    SettingBlock(
        "How to get a free key",
        if (saved) "For a new key, or another TV. Scan to open these steps on your phone, with copy buttons." else "TMDB gives each person a free key for personal use. It takes about five minutes. Scan to open these steps on your phone, with copy buttons.",
        focusable = true,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
            QrCode(L.TMDB_HELP, Modifier.size(150.dp).testTag("tmdb-qr"))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label("1. At themoviedb.org, sign in and confirm your email. Open Settings › API › Request an API Key, choose Developer and accept the terms.", size = 12.sp, color = C.Text, lines = Int.MAX_VALUE)
                Label("2. Fill in TMDB's form with these, and your own name and contact details:", size = 12.sp, color = C.Text, lines = Int.MAX_VALUE)
                TmdbField("Type of Use", "Personal (or the closest choice)")
                TmdbField("Application Name", L.TMDB_APP_NAME)
                TmdbField("Application URL", L.TMDB_APP_URL)
                TmdbField("Application Summary", L.TMDB_APP_SUMMARY)
                Label("3. Copy the API Key (32 letters and numbers). Easiest: paste it at avidviewer.app › Profiles › Discover and every TV gets it. Or type it in TMDB API key above.", size = 12.sp, color = C.Text, lines = Int.MAX_VALUE)
            }
        }
    }
}

@Composable
private fun TmdbField(name: String, value: String) {
    Row(Modifier.padding(start = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(name, size = 12.sp, color = C.Soft, modifier = Modifier.width(150.dp))
        Label(value, size = 12.sp, color = C.Accent, weight = FontWeight.Bold, lines = Int.MAX_VALUE, modifier = Modifier.weight(1f))
    }
}

/** QR codes for the user guide and the Control4 driver: a TV can't open them, a phone can. */
@Composable
private fun GuideAndDriverBlock() {
    SettingBlock("User guide and Control4 driver", "Scan with your phone's camera to open them.", focusable = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            LinkQr("User guide", "Setup, every screen and what's new, at avidviewer.app.", com.avidviewer.tv.data.Links.USER_GUIDE, "guide-qr")
            LinkQr("Control4 mini driver", "Puts Avid Viewer in the Control4 Watch menu (um_avid_viewer.c4z). Setup is in the user guide, section 12.", com.avidviewer.tv.data.Links.CONTROL4_DRIVER, "control4-qr")
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.LinkQr(title: String, note: String, url: String, tag: String) {
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        QrCode(url, Modifier.size(120.dp).testTag(tag))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label(title, size = 14.sp, color = C.Accent, weight = FontWeight.Bold)
            Label(note, size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE)
        }
    }
}

/** A QR code drawn from its modules (white background so phones can read it on a dark screen). */
@Composable
internal fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching {
            com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 2, com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"))
        }.getOrNull()
    } ?: return
    androidx.compose.foundation.Canvas(modifier.clip(RoundedCornerShape(6.dp)).background(androidx.compose.ui.graphics.Color.White)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y)) drawRect(androidx.compose.ui.graphics.Color.Black, topLeft = androidx.compose.ui.geometry.Offset(x * cell, y * cell), size = androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

private fun appVersion(vm: AppViewModel): String = try {
    val ctx = vm.getApplication<android.app.Application>()
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
} catch (e: Exception) {
    ""
}

@Composable
private fun ToggleRow(title: String, desc: String, on: Boolean, onToggle: () -> Unit) = SettingSwitch(title, desc, on, onToggle = onToggle)

/**
 * The one on/off control in Settings (STATE-03): the title and what it does, then "On"/"Off" and a switch.
 * OK flips it. [compact] is the smaller size used inside a playlist's options. TalkBack hears a switch, on or off.
 */
@Composable
fun SettingSwitch(title: String, desc: String, on: Boolean, enabled: Boolean = true, compact: Boolean = false, onToggle: () -> Unit) {
    Focusable(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 58.dp else 60.dp)
            .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Switch; toggleableState = androidx.compose.ui.state.ToggleableState(on) },
        onClick = { if (enabled) onToggle() },
    ) {
        Column(Modifier.weight(1f).padding(start = if (compact) 12.dp else 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
            Label(title, size = if (compact) 14.sp else 15.sp, color = if (enabled) C.Text else C.Muted, weight = FontWeight.SemiBold, lines = 2)
            if (desc.isNotBlank()) Label(desc, size = 12.sp, lines = Int.MAX_VALUE)
        }
        Label(if (on) "On" else "Off", size = 13.sp, color = if (on && enabled) C.Accent else C.Muted, weight = FontWeight.Bold, modifier = Modifier.padding(end = 8.dp))
        SwitchTrack(on && enabled, Modifier.padding(end = if (compact) 12.dp else 14.dp))
    }
}

/** The switch drawing on its own (for rows that are more than a switch, like a league). */
@Composable
fun SwitchTrack(on: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.width(46.dp).height(26.dp).clip(RoundedCornerShape(13.dp)).background(if (on) C.Accent else C.Line).padding(3.dp),
        horizontalArrangement = if (on) Arrangement.End else Arrangement.Start,
    ) {
        Spacer(Modifier.width(20.dp).height(20.dp).clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color.White))
    }
}

@Composable
internal fun SettingBlock(title: String, desc: String, focusable: Boolean = false, content: @Composable () -> Unit) {
    // A block with nothing to press (a QR code, details) can still take the highlight when [focusable],
    // so the remote can reach it and the page scrolls it fully into view instead of skipping past it.
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.Surface)
            .then(if (focusable) Modifier.testTag("block-$title").onFocusChanged { focused = it.isFocused }.focusable()
                .border(2.dp, if (focused) C.AccentFocus else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(10.dp)) else Modifier)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(title, size = 15.sp, color = C.Text, weight = FontWeight.SemiBold, lines = 2)
        if (desc.isNotBlank()) Label(desc, size = 12.sp, lines = Int.MAX_VALUE)
        content()
    }
}

// ---------------------------------------------------------------- Sports tab settings
private fun androidx.compose.foundation.lazy.LazyListScope.sportsSettings(vm: AppViewModel) {
    item(key = "leagues") {
        val leagues = vm.sportLeagues()
        var moving by remember { mutableStateOf<String?>(null) }
        SettingBlock(
            "Leagues",
            "Games come from ESPN's schedules. Choose the leagues to show; their order is the order of the filters on the Sports screen. OK switches a league on or off; Menu on a league: Re-order.",
        ) {
            leagues.forEachIndexed { i, s ->
                val l = com.avidviewer.tv.data.League.of(s.id) ?: return@forEachIndexed
                val isMoving = moving == s.id
                val fr = remember(s.id) { FocusRequester() }
                // The moving row keeps the highlight as it changes place.
                LaunchedEffect(isMoving, i) { if (isMoving) focusWhenReady(vm, frames = 30) { runCatching { fr.requestFocus() }.isSuccess } }
                Focusable(
                    modifier = Modifier.fillMaxWidth().height(46.dp).focusRequester(fr)
                        .then(if (isMoving) Modifier.border(2.dp, C.Accent, RoundedCornerShape(8.dp)) else Modifier)
                        .onPreviewKeyEvent { e ->
                            if (!isMoving || e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            fun moveTo(j: Int) { if (j != i && j in leagues.indices) vm.updateSportLeagues(leagues.toMutableList().apply { add(j, removeAt(i)) }) }
                            when (e.key) {
                                Key.DirectionUp -> { moveTo(i - 1); true }
                                Key.DirectionDown -> { moveTo(i + 1); true }
                                Key.DirectionLeft -> { moveTo(0); true }
                                Key.DirectionRight -> { moveTo(leagues.size - 1); true }
                                Key.DirectionCenter, Key.Enter, Key.Back, Key.Escape -> { moving = null; true }
                                else -> false
                            }
                        },
                    color = C.Surface2,
                    onMenu = { moving = if (isMoving) null else s.id },
                    onClick = { if (isMoving) moving = null else vm.updateSportLeagues(leagues.mapIndexed { j, x -> if (j == i) x.copy(on = !x.on) else x }) },
                ) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Label(l.tag, size = 10.sp, color = Color.White, weight = FontWeight.Bold,
                            modifier = Modifier.width(48.dp).clip(RoundedCornerShape(4.dp)).background(Color(l.color)).padding(vertical = 2.dp))
                        Column(Modifier.weight(1f)) {
                            Label(l.name, size = 14.sp, color = C.Text, weight = FontWeight.SemiBold)
                            Label(if (isMoving) "▲ ▼ move · ◀ top · ▶ bottom · OK done" else l.season, size = 11.sp, color = if (isMoving) C.AccentFocus else C.Muted)
                        }
                        Label(if (s.on) "On" else "Off", size = 13.sp, weight = FontWeight.Bold, color = if (s.on) C.Accent else C.Muted)
                        SwitchTrack(s.on)
                    }
                }
            }
        }
    }
    item(key = "games") {
        val p = vm.prefs
        SettingBlock("Games", "") {
            Label("Games with no channel found", size = 13.sp, color = C.Text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TvButton("Show", selected = p.sportsShowUnmatched) { vm.updateSportsOptions(showUnmatched = true) }
                TvButton("Hide", selected = !p.sportsShowUnmatched) { vm.updateSportsOptions(showUnmatched = false) }
            }
            Label("Shown greyed out, with the networks ESPN lists.", size = 11.sp, color = C.Muted)
            Label("Finished games stay for", size = 13.sp, color = C.Text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(6, 12, 24).forEach { h -> TvButton("$h h", selected = p.sportsFinalHours == h) { vm.updateSportsOptions(finalHours = h) } }
            }
            Label("Then they drop off the list.", size = 11.sp, color = C.Muted)
            Label("Scores", size = 13.sp, color = C.Text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TvButton("Show", selected = p.sportsShowScores) { vm.updateSportsOptions(showScores = true) }
                TvButton("Hide", selected = !p.sportsShowScores) { vm.updateSportsOptions(showScores = false) }
            }
            Label("Hide them to avoid spoilers: live games show only the period.", size = 11.sp, color = C.Muted)
        }
    }
    item(key = "not-yet") {
        SettingBlock(
            "Not included yet",
            "Soccer, rugby, cricket, golf, motor racing and combat sports. Schedules, scores and TV networks: ESPN (unofficial public feed). If ESPN can't be reached, Sports says so and keeps the last list.",
            focusable = true,
        ) {}
    }
}


private fun androidx.compose.foundation.lazy.LazyListScope.discoverSettings(vm: AppViewModel, ask: (Confirm) -> Unit) {
    val p = vm.prefs
    item {
        var key by remember { mutableStateOf("") }
        SettingBlock(
            "TMDB API key",
            if (p.tmdbKeyEnc.isBlank()) "Free from themoviedb.org (Settings › API). Stored encrypted on this device only." else "Saved (encrypted on this device). Enter a new key to replace it.",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvField("API key", key, modifier = Modifier.width(360.dp), password = p.tmdbKeyEnc.isNotBlank() && key.isEmpty(), onSubmit = { if (key.isNotBlank()) { vm.setTmdbKey(key); key = "" } }) { key = it.trim() }
                DiscardGuard(key.isNotBlank()) { key = ""; vm.navBack() }
                TvButton("Save", primary = true) { vm.setTmdbKey(key); key = "" }
                if (p.tmdbKeyEnc.isNotBlank()) TvButton("Remove") { ask(Confirm("Remove the TMDB key?", "Discover stops working until you enter a key again.", "Remove key") { vm.setTmdbKey("") }) }
            }
            vm.tmdbStatus?.let { Label(it, size = 12.sp, color = C.Soft, lines = 2) }
        }
    }
    item(key = "tmdb-how") { TmdbHowTo(saved = p.tmdbKeyEnc.isNotBlank()) }
    if (p.tmdbKeyEnc.isNotBlank() && !vm.kidsMode) {
        item {
            val prog = vm.genreProgress
            val desc = when {
                !p.genreSort -> "Lists TMDB genres (Action, Comedy, Drama…) in Movies and Series in place of your provider's categories. Titles are looked up on TMDB by name and year, newest first. Turn off to go back to your provider's categories."
                prog != null && prog.first < prog.second -> "Sorting into genres… ${"%,d".format(prog.first)} of ${"%,d".format(prog.second)} titles. Titles not sorted yet are under Not sorted yet."
                else -> "Movies and Series list TMDB genres. A title can be in more than one genre; titles TMDB doesn't know are under Other."
            }
            SettingSwitch("Sort Movies and Series by genre", desc, p.genreSort) { vm.setGenreSort(!p.genreSort) }
        }
        // Nov 22, 2026: the profile's TMDB account, for rating titles on their pages.
        item {
            SettingBlock("TMDB account for ratings",
                if (p.tmdbSessionEnc.isNotBlank()) "Linked as ${p.tmdbUser.ifBlank { "your TMDB account" }}. ☆ Rate on a movie or series page sends your rating to it."
                else "Link ${vm.profile.name}'s TMDB account to rate movies and series from their pages. Each profile links its own.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (p.tmdbSessionEnc.isNotBlank()) TvButton("Unlink") { ask(Confirm("Unlink the TMDB account?", "Ratings already sent stay on TMDB.", "Unlink") { vm.unlinkTmdb() }) }
                    else TvButton("Link TMDB account", primary = true, modifier = Modifier.testTag("tmdb-link")) { vm.startTmdbLink() }
                }
            }
        }
        if (p.genreSort && p.vodHiddenGenres.isNotEmpty()) item {
            SettingBlock("Hidden genres", "${p.vodHiddenGenres.size} hidden from Movies and Series (Menu on a genre hides it).") {
                TvButton("Show hidden genres") { vm.showHiddenGenres() }
            }
        }
        item {
            LaunchedEffect(Unit) { if (vm.availableServices.isEmpty()) vm.loadServices() }
            SettingBlock("My streaming services", "Pick the services you subscribe to. Discover can then show only titles you can watch now. Region: ${vm.region()}") {
                if (vm.availableServices.isEmpty()) Label("Loading services…", size = 12.sp)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    vm.availableServices.let { row ->
                        row.forEach { s ->
                            val on = p.myServices.any { it.id == s.id }
                            TvButton((if (on) "✓ " else "") + s.name, selected = on) { vm.toggleService(s) }
                        }
                    }
                }
            }
        }
    }
}

/** Settings › Channels: editing now happens in the TV Guide (Menu key); this lists what's hidden. */
/** Which part of Settings › List Editor is showing. */
private enum class LeTab(val title: String) { LIVE("Live TV"), MOVIES("Movies"), SERIES("Series"), LISTS("☰ My lists") }

/** One category in the List Editor: a live category of a playlist, or a movie/series category of a playlist. */
private data class LeCat(val key: String, val pid: String, val raw: String, val name: String, val count: Int)

/**
 * Settings › List Editor (layout "A"): only showing and hiding, one at a time or in bulk.
 * Tabs: Live TV · Movies · Series · My lists. Categories from every playlist are grouped under the
 * playlist's name; highlighting one lists its channels or titles on the right. Rename, re-order and
 * Add to List live on the Menu key where the item is (TV Guide, Movies, Series).
 */
@Composable
private fun ListEditor(vm: AppViewModel) {
    var tab by remember { mutableStateOf(LeTab.LIVE) }
    Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("List Editor", color = C.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Label(
            "Show or hide categories, channels, movies and series — one at a time with OK, or many at once with the filter and Show all / Hide all. " +
                "To rename, re-order or add to a list, press Menu on the item itself in the TV Guide, Movies or Series.",
            size = 12.sp, lines = Int.MAX_VALUE,
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LeTab.values().forEach { t ->
                val label = if (t == LeTab.LISTS) "${t.title} (${vm.prefs.lists.size})" else t.title
                TvButton(label, selected = tab == t, modifier = Modifier.testTag("le-tab-" + t.name)) { tab = t }
            }
        }
        when (tab) {
            LeTab.LISTS -> MyListsPane(vm, Modifier.weight(1f).fillMaxWidth())
            else -> EditorColumns(vm, tab, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun EditorColumns(vm: AppViewModel, tab: LeTab, modifier: Modifier) {
    val live = tab == LeTab.LIVE
    val kind = if (tab == LeTab.SERIES) "series" else "movie"
    // Live channels of every playlist (hidden ones included), loaded once per visit.
    var liveData by remember { mutableStateOf<Map<String, List<com.avidviewer.tv.data.Channel>>>(emptyMap()) }
    LaunchedEffect(live, vm.playlists, vm.channels) {
        if (live) liveData = vm.playlists.filter { it.liveOn }.associate { it.id to vm.editorChannels(it.id) }
        else vm.ensureVod()
    }
    // Sections: one per playlist, with its categories.
    val sections: List<Pair<com.avidviewer.tv.data.Playlist, List<LeCat>>> = vm.playlists.map { p ->
        p to if (live) {
            liveData[p.id]?.let { chs -> vm.editorGroups(chs, p.id).map { (raw, n) -> LeCat("L|${p.id}|$raw", p.id, raw, vm.groupName(raw), n) } } ?: emptyList()
        } else {
            vm.vodEditorCategories(kind, p.id).map { (c, n) -> LeCat(vm.vodCatKey(kind, p.id, c), p.id, c, vm.vodCatName(kind, c), n) }
        }
    }
    fun hidden(c: LeCat) = if (live) vm.isGroupHidden(c.pid, c.raw) else c.key in vm.prefs.vodHiddenCats
    fun setHidden(cs: List<LeCat>, h: Boolean) {
        if (live) cs.groupBy { it.pid }.forEach { (pid, l) -> vm.setGroupsHidden(pid, l.map { it.raw }, h) }
        else vm.setVodCatsHidden(cs.map { it.key }, h)
    }
    var catQ by remember(tab) { mutableStateOf("") }
    var itemQ by remember(tab) { mutableStateOf("") }
    var selKey by remember(tab) { mutableStateOf<String?>(null) }
    val filtered = sections.map { (p, l) -> p to l.filter { catQ.isBlank() || it.name.contains(catQ, ignoreCase = true) } }
    val allShown = filtered.flatMap { it.second }
    val sel = allShown.firstOrNull { it.key == selKey } ?: allShown.firstOrNull()

    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Categories, grouped by playlist
        Column(Modifier.width(320.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val hidCount = allShown.count { hidden(it) }
            Label("CATEGORIES · ${allShown.size}" + if (hidCount > 0) " · $hidCount hidden" else "", size = 12.sp, weight = FontWeight.Bold)
            TvField("Filter categories", catQ, modifier = Modifier.fillMaxWidth()) { catQ = it }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val n = if (catQ.isBlank()) "all" else "${allShown.size}"
                TvButton("Show $n", modifier = Modifier.testTag("le-cats-show")) { setHidden(allShown, false) }
                TvButton("Hide $n", modifier = Modifier.testTag("le-cats-hide")) { setHidden(allShown, true) }
            }
            if (!live && vm.vodLoading && vm.vod.isEmpty()) Label("Loading movies and series…", size = 13.sp)
            LazyColumn(Modifier.weight(1f).testTag("le-cats"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                filtered.forEach { (p, cats) ->
                    item(key = "h-" + p.id) {
                        val off = when {
                            !p.enabled -> " · playlist is off"
                            live && !p.liveOn -> " · live TV is off"
                            !live && !p.vodOn -> " · movies & series are off"
                            cats.isEmpty() -> if (catQ.isBlank()) " · nothing saved yet" else " · no matches"
                            else -> ""
                        }
                        Label(p.name.uppercase() + off, size = 11.sp, weight = FontWeight.Bold, lines = 2, modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp))
                    }
                    items(cats, key = { "c-" + it.key }) { c ->
                        val h = hidden(c)
                        EditorRow(
                            title = c.name, sub = "${c.count} " + if (live) "channels" else "titles", hidden = h, selected = c.key == sel?.key,
                            onFocus = { selKey = c.key; itemQ = "" }, onToggle = { setHidden(listOf(c), !h) },
                        )
                    }
                }
            }
        }
        // What's in the highlighted category
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (sel == null) {
                Label("Choose a category on the left.", size = 13.sp)
                return@Column
            }
            val chs = if (live) vm.editorChannelsIn(liveData[sel.pid] ?: emptyList(), sel.raw) else emptyList()
            val titles = if (live) emptyList() else remember(sel.key, vm.vodVersion) { vm.vodEditorTitles(kind, sel.pid, sel.raw) }
            val total = if (live) chs.size else titles.size
            val hiddenN = if (live) chs.count { it.key in vm.prefs.hiddenChannels } else titles.count { it.key in vm.prefs.vodHiddenTitles }
            Label(sel.name.uppercase() + " · $total" + (if (hiddenN > 0) " · $hiddenN hidden" else ""), size = 12.sp, weight = FontWeight.Bold, lines = 2)
            TvField(if (live) "Filter channels" else "Filter titles", itemQ, modifier = Modifier.fillMaxWidth()) { itemQ = it }
            val shownChs = chs.filter { itemQ.isBlank() || vm.channelName(it).contains(itemQ, ignoreCase = true) }
            val shownTitles = if (live || itemQ.isBlank()) titles else remember(sel.key, itemQ, vm.vodVersion) { vm.vodEditorTitles(kind, sel.pid, sel.raw, itemQ) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val n = if (itemQ.isBlank()) "all" else "${if (live) shownChs.size else shownTitles.size}"
                TvButton("Show $n", modifier = Modifier.testTag("le-items-show")) {
                    if (live) vm.setChannelsHidden(shownChs.map { it.key }, false) else vm.setVodTitlesHidden(shownTitles.map { it.key }, false)
                }
                TvButton("Hide $n", modifier = Modifier.testTag("le-items-hide")) {
                    if (live) vm.setChannelsHidden(shownChs.map { it.key }, true) else vm.setVodTitlesHidden(shownTitles.map { it.key }, true)
                }
                if (hidden(sel)) Label("This category is hidden, so none of these show.", size = 12.sp, color = C.Soft, lines = 2, modifier = Modifier.weight(1f))
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (live) itemsIndexed(shownChs, key = { i, c -> "lc-$i-${c.key}" }) { _, c ->
                    val h = c.key in vm.prefs.hiddenChannels
                    EditorRow(title = vm.channelName(c), sub = null, hidden = h, selected = false, logo = c.logo, onFocus = {}, onToggle = { vm.setChannelsHidden(listOf(c.key), !h) })
                } else itemsIndexed(shownTitles, key = { i, v -> "lv-$i-${v.key}" }) { _, v ->
                    val h = v.key in vm.prefs.vodHiddenTitles
                    EditorRow(title = v.name, sub = null, hidden = h, selected = false, logo = v.logo, onFocus = {}, onToggle = { vm.setVodTitlesHidden(listOf(v.key), !h) })
                }
            }
        }
    }
}

/** List Editor › My lists: show or hide the lists you made. Rename, re-order and delete are on Menu in the TV Guide. */
@Composable
private fun MyListsPane(vm: AppViewModel, modifier: Modifier) {
    val lists = vm.prefs.lists
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Label("Hidden lists keep their channels but don't appear in the TV Guide. To rename, re-order or delete a list, press Menu on it in the TV Guide's category list. ★ Favorites is always shown.", size = 12.sp, lines = Int.MAX_VALUE)
        }
        if (lists.isNotEmpty()) item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TvButton("Show all") { lists.forEach { vm.setListHidden(LIST_PREFIX + it.id, false) } }
                TvButton("Hide all") { lists.forEach { vm.setListHidden(LIST_PREFIX + it.id, true) } }
            }
        }
        item { EditorRow(title = "★ My List", sub = "${vm.prefs.favorites.size} channels · always shown", hidden = false, selected = false, onFocus = {}, onToggle = {}) }
        if (lists.isEmpty()) item { Label("You haven't made any lists yet. In the TV Guide, press Menu on a channel and choose Add to List.", size = 13.sp, lines = Int.MAX_VALUE) }
        items(lists, key = { "ml-" + it.id }) { l ->
            EditorRow(
                title = l.name, sub = "${l.keys.size} channels" + if (l.hidden) " · not in the TV Guide" else "", hidden = l.hidden, selected = false,
                onFocus = {}, onToggle = { vm.setListHidden(LIST_PREFIX + l.id, !l.hidden) },
            )
        }
    }
}

@Composable
private fun EditorRow(title: String, sub: String?, hidden: Boolean, selected: Boolean, logo: String? = null, logoName: String = title, onFocus: () -> Unit, onToggle: () -> Unit) {
    Focusable(
        modifier = Modifier.fillMaxWidth().heightIn(min = if (sub != null) 50.dp else 46.dp),
        color = if (selected) C.Surface2 else C.Surface,
        onFocus = onFocus,
        onClick = onToggle,
    ) {
        if (sub == null) Row(Modifier.padding(start = 8.dp)) { ChannelBadge(logoName, logo, 26.dp) }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 5.dp)) {
            Label(title, size = 13.sp, color = if (hidden) C.Muted else C.Text, weight = FontWeight.SemiBold, lines = 3)
            if (sub != null) Label(sub, size = 12.sp)
        }
        Label(if (hidden) "Hidden" else "Shown", size = 12.sp, color = if (hidden) C.Muted else C.Accent, weight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp))
    }
}

/** Settings › Updates & about › Backup & restore: backups live in the avidviewer.app account (1.12.0). */
@Composable
private fun BackupBlock(vm: AppViewModel) {
    var choosingPin by remember { mutableStateOf(false) }
    if (vm.accountEmail == null) {
        SettingBlock(
            "Backup & restore",
            "Backups are kept in your avidviewer.app account, so a reinstalled app or a new device can get everything back. Link this device to your account to back up or restore.",
        ) {
            TvButton("Link this device", primary = true, modifier = Modifier.testTag("backup-link")) { vm.settingsSection = "account"; vm.startLinking() }
        }
        if (vm.pendingRestore != null) RestorePinDialog(vm)
        return
    }
    val fmt = remember { java.text.SimpleDateFormat("MMM d, yyyy h:mm a", java.util.Locale.getDefault()) }
    SettingBlock(
        "Backup & restore",
        "Backs up your playlists (with their logins), favorites, lists, names, order, hidden items, profiles, Sports categories, location and settings to your account, ${vm.accountEmail}. " +
            "Each device keeps one backup there, its most recent, locked with a backup PIN. Restore it on this device, or copy it to a new one. Channels, guides and movies download again on their own.",
    ) {
        Label(
            if (vm.lastBackupAt > 0) "Last backup: " + fmt.format(vm.lastBackupAt) else "This device hasn't backed up yet.",
            size = 13.sp, color = C.Text, modifier = Modifier.testTag("backup-last"),
        )
        if (vm.backupFailedAt > vm.lastBackupAt) Label(
            "The last backup didn't go through (" + fmt.format(vm.backupFailedAt) + "): " + (vm.backupFailure ?: "unknown reason") + ".",
            size = 13.sp, color = C.Accent, lines = 3, modifier = Modifier.testTag("backup-failed"),
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TvButton(if (vm.backupBusy) "Working…" else "Back up now", primary = true, busy = vm.backupBusy, modifier = Modifier.testTag("backup-now")) {
                if (!vm.backupBusy) { if (vm.backupPinSet) vm.backUp() else choosingPin = true }
            }
            TvButton("Restore from your account", modifier = Modifier.testTag("backup-restore")) { if (!vm.backupBusy) vm.loadCloudBackups() }
            if (vm.backupPinSet) TvButton("Change PIN", modifier = Modifier.testTag("backup-pin")) { choosingPin = true }
        }
        if (vm.backupPinSet) SettingSwitch(
            "Back up every day", "Once a day, only when something changed. Turn off to back up only when you choose Back up now.",
            vm.autoBackup, compact = true,
        ) { vm.changeAutoBackup(!vm.autoBackup) }
        vm.backupStatus?.let { Label(it, size = 12.sp, color = C.Soft, lines = Int.MAX_VALUE, modifier = Modifier.testTag("backup-status")) }
        vm.cloudBackups?.takeIf { it.isNotEmpty() }?.let { list ->
            Label("Backups in your account — choose one to restore on this device:", size = 12.sp, lines = Int.MAX_VALUE)
            list.take(10).forEach { b ->
                val who = when { b.thisTv -> "This device"; b.removed -> "${b.name} (removed)"; else -> b.name }
                val pls = b.playlists?.let { n -> "  ·  $n playlist" + if (n == 1) "" else "s" } ?: ""
                TvButton("$who  ·  ${fmt.format(b.createdAt)}$pls", modifier = Modifier.testTag("cloud-backup")) { vm.chooseCloudBackup(b) }
            }
            TvButton("Close") { vm.closeCloudBackups() }
        }
    }
    if (choosingPin) BackupPinDialog(vm) { choosingPin = false }
    if (vm.pendingRestore != null) RestorePinDialog(vm)
}

/** Choose (or change) the backup PIN, entered twice; then backs up. */
@Composable
private fun BackupPinDialog(vm: AppViewModel, close: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        containerColor = C.Surface,
        title = { Text(if (vm.backupPinSet) "Choose a new backup PIN" else "Choose a backup PIN", color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("The backup holds your provider logins, so it's locked with this PIN. You'll enter it to restore. " +
                    "This device remembers it for the daily backups, and if you forget it, sign in at avidviewer.app/account and choose Show PIN.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
                TvField("PIN (4 or more digits)", pin, password = true, modifier = Modifier.fillMaxWidth()) { pin = it.filter { c -> c.isDigit() }.take(12) }
                TvField("Enter the PIN again", again, password = true, modifier = Modifier.fillMaxWidth()) { again = it.filter { c -> c.isDigit() }.take(12) }
                problem?.let { Label(it, size = 12.sp, color = C.AccentFocus, lines = Int.MAX_VALUE) }
            }
        },
        confirmButton = {
            TvButton("Back up", primary = true, modifier = Modifier.testTag("backup-pin-save")) {
                problem = when {
                    pin.length < 4 -> "Use at least 4 digits."
                    pin != again -> "The two PINs don't match."
                    else -> null
                }
                if (problem == null) { vm.backUp(newPin = pin); close() }
            }
        },
        dismissButton = { TvButton("Cancel") { close() } },
    )
}

/** Enter the backup's PIN and confirm replacing what's on this device. */
@Composable
internal fun RestorePinDialog(vm: AppViewModel) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    val cancel = remember { FocusRequester() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { vm.cancelRestore() },
        containerColor = C.Surface,
        title = { Text("Restore this backup?", color = C.Text, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(vm.pendingRestoreInfo, size = 13.sp, color = C.Text, lines = Int.MAX_VALUE)
                Label("Restoring replaces the playlists and settings on this device with the ones in the backup. This can't be undone.", size = 13.sp, color = C.Soft, lines = Int.MAX_VALUE)
                TvField("Backup PIN", pin, password = true, modifier = Modifier.fillMaxWidth().testTag("restore-pin")) { pin = it.filter { c -> c.isDigit() }.take(12) }
                Label("Forgot it? Sign in at avidviewer.app/account and choose Show PIN next to the backup.", size = 12.sp, color = C.Muted, lines = Int.MAX_VALUE)
                wrong?.let { Label(it, size = 12.sp, color = C.AccentFocus, lines = Int.MAX_VALUE) }
            }
        },
        confirmButton = {
            TvButton(if (vm.backupBusy) "Restoring…" else "Restore", primary = true, busy = vm.backupBusy) {
                if (!vm.backupBusy) vm.restore(pin) { ok -> if (!ok) wrong = vm.backupStatus ?: "That PIN doesn't open this backup." }
            }
        },
        dismissButton = { TvButton("Cancel", modifier = Modifier.focusRequester(cancel)) { vm.cancelRestore() } },
    )
}

/**
 * Settings › Playlists › Add playlist on a device that isn't linked (1.16.1): devices are tied to an account, so it
 * shows this device's link code instead of the form. Once linked, the form comes back.
 */
@Composable
private fun LinkToAddPane(vm: AppViewModel) {
    LaunchedEffect(Unit) { if (vm.linkCode == null) vm.startLinking() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (vm.accountEmail == null && !vm.linkReminder) vm.cancelLinking() } }
    Column(Modifier.fillMaxSize().padding(20.dp).testTag("link-to-add"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Link this device to add playlists", color = C.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Label("Avid Viewer devices are tied to an account. Link this one, then add playlists here or at avidviewer.app/playlists (no typing logins with the remote).", size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE)
        val code = vm.linkCode
        if (code != null) LinkCodePanel(vm, code)
        else Label(vm.accountStatus ?: "Getting a code…", size = 14.sp, color = C.Soft, lines = Int.MAX_VALUE)
    }
}

/** "Subscription ends December 3, 2026" / "Subscription ended …", from the provider (Nov 21, 2026). */
/** Dec 2, 2026 (owner): when a playlist's channels were last updated on this device (and whether that's a problem). */
fun updatedText(li: AppViewModel.LoadInfo?, short: Boolean = false): Pair<String, Boolean> {
    fun whenText(t: Long): String {
        val z = java.time.ZoneId.systemDefault()
        val d = java.time.Instant.ofEpochMilli(t).atZone(z)
        val today = java.time.LocalDate.now(z)
        val day = when (d.toLocalDate()) { today -> "today"; today.minusDays(1) -> "yesterday"; else -> d.format(java.time.format.DateTimeFormatter.ofPattern("MMM d")) }
        return day + " " + d.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a"))
    }
    if (li == null || (li.at == null && li.startedAt == null)) return (if (short) "Not updated yet" else "Not updated on this device yet") to true
    if (li.running) return (if (short) "Updating now…" else "Updating now… (started ${whenText(li.startedAt!!)})") to false
    if (short && li.startedAt != null && (li.at == null || li.startedAt > li.at)) return "Last update didn't finish" to true
    if (short) return (li.at?.let { if (li.ok) "Updated ${whenText(it)}" else "Update failed ${whenText(it)}" } ?: "Not updated yet") to (!li.ok)
    val last = li.at?.let { if (li.ok) "Updated ${whenText(it)} · ${"%,d".format(li.channels)} channels" else "Update failed ${whenText(it)}" }
    if (li.startedAt != null && (li.at == null || li.startedAt > li.at)) return ("Last update didn't finish (started ${whenText(li.startedAt)})" + (last?.let { ". Before that: $it" } ?: "")) to true
    return (last ?: "Not updated on this device yet") to (!li.ok)
}

fun expiryText(at: Long): String {
    val day = java.text.SimpleDateFormat("MMMM d, yyyy", java.util.Locale.getDefault()).format(java.util.Date(at))
    return if (at <= System.currentTimeMillis()) "Subscription ended $day" else "Subscription ends $day"
}
