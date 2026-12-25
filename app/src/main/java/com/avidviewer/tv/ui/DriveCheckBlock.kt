package com.avidviewer.tv.ui

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.data.DrivePlace
import com.avidviewer.tv.data.DriveResult
import com.avidviewer.tv.data.DriveTest
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.PickedPlace
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.UsbDrives
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The USB drive check's state, kept while the viewer moves around the app (Dec 24, 2026; data/DriveCheck.kt). */
class DriveCheckState(
    private val context: Context, private val scope: CoroutineScope, private val log: PlaybackLog,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    var drives by mutableStateOf<List<UsbDrives.Drive>?>(null); private set
    /** A folder on the drive was picked, now or before. */
    var hasPicked by mutableStateOf(false); private set
    var running by mutableStateOf(false); private set
    var progress by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)
    var results by mutableStateOf<List<String>>(emptyList()); private set
    private var test: DriveTest? = null
    private var lastSaid = ""

    fun look() {
        scope.launch {
            val found = withContext(io) { runCatching { UsbDrives.find(context) }.getOrDefault(emptyList()) }
            hasPicked = runCatching { UsbDrives.picked(context) != null }.getOrDefault(false)
            drives = found
            val said = found.joinToString { "${it.detail.ifBlank { "size not given" }}, ${it.state}, app's own folder ${if (it.folder != null) "works" else "not offered"}" }.ifBlank { "none" }
            if (said != lastSaid) { lastSaid = said; note("drives found: $said") }
        }
    }

    fun checkOwnFolder() { drives?.firstNotNullOfOrNull { it.folder }?.let { start(FolderPlace(it)) } }
    /** The same check on the network share set up for pausing (Dec 24, 2026: to compare it with the drive). */
    fun checkShare(r: LiveRewind) {
        val p = runCatching { r.sharePlace("AvidViewerCheck") }.getOrElse { message = "The share can't be used: ${DriveTest.why(it)}."; return }
        start(p, then = { p.release() })
    }
    fun checkPicked() { UsbDrives.picked(context)?.let { start(PickedPlace(context, it)) } }

    fun picked(uri: android.net.Uri?) {
        when {
            uri == null -> message = "No folder was picked."
            UsbDrives.onTv(uri) -> message = "That folder is on the TV itself. Pick one on the USB drive."
            !UsbDrives.keep(context, uri) -> message = "This TV didn't let the app keep using that folder."
            else -> { hasPicked = true; checkPicked() }
        }
        note("Folder screen: " + if (uri == null) "nothing picked" else if (hasPicked) "a folder on the drive was picked" else "the pick couldn't be used")
    }

    fun start(place: DrivePlace, then: () -> Unit = {}, make: (DrivePlace) -> DriveTest = { DriveTest(it) }) {
        if (running) return
        running = true; message = null; progress = "Measuring the drive's top speed…"
        val t = make(place); test = t
        scope.launch {
            val r = withContext(io) { try { t.run { s, of -> progress = "Saving and reading at once: ${DriveResult.time(s)} of ${DriveResult.time(of)}" } } finally { then() } }
            running = false; progress = null; test = null
            results = listOf("Using ${place.label}. ${r.verdict()}\n${r.details()}") + results.take(2)
            note("Using ${place.label}. ${r.verdict()} ${r.details()}")
            look()
        }
    }

    fun stop() { test?.cancel() }

    private fun note(text: String) = log.add(PlaybackLog.DEVICE, "", "USB drive check: $text")
}

private fun named(d: UsbDrives.Drive) = d.name + if (d.detail.isBlank()) "" else " (${d.detail})"

/** Settings › Playback. [picker] offers a folder picked by hand (beta builds: only the check uses it, pausing doesn't). */
@Composable
internal fun DriveCheckBlock(s: DriveCheckState, checkShare: (() -> Unit)? = null, picker: Boolean = true) {
    LaunchedEffect(Unit) { if (s.drives == null) s.look() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        s.picked(r.data?.data?.takeIf { _ -> r.resultCode == Activity.RESULT_OK })
    }
    SettingBlock("Drive check", "Optional. Checks whether this device can save to your USB drive or network share, and whether it keeps up with pausing and rewinding for 10 minutes. It uses about 520 MB of free space with made-up data, then deletes only that. It never formats the drive or touches your files.") {
        val drives = s.drives
        val drive = drives?.firstOrNull { it.folder != null } ?: drives?.firstOrNull()
        Label(
            when {
                drives == null -> "Looking for a USB drive…"
                drive == null -> "No USB drive found. Plug one in, wait a few seconds, then choose Look again."
                drive.folder != null -> "Found: ${named(drive)}. The app can save to it by itself."
                picker -> "Found: ${named(drive)}, ${drive.state}. The app can't save to it by itself on this device, so pick a folder on it."
                else -> "Found: ${named(drive)}, ${drive.state}. This device doesn't let the app save to it. A network share can be used instead."
            }, size = 13.sp, color = C.Soft, lines = 3, modifier = Modifier.testTag("drive-found"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.running) TvButton("Stop", modifier = Modifier.testTag("drive-stop")) { s.stop() }
            else {
                if (drive?.folder != null) TvButton("Start the check", primary = true, modifier = Modifier.testTag("drive-start")) { s.checkOwnFolder() }
                if (picker && s.hasPicked) TvButton("Check the picked folder", modifier = Modifier.testTag("drive-picked")) { s.checkPicked() }
                // Offered even when the app's own folder works, to learn whether the remote alone can do it.
                if (picker && drives != null) TvButton("Pick a folder", modifier = Modifier.testTag("drive-pick")) {
                    s.message = null
                    runCatching { pick.launch(UsbDrives.pickIntent(drive)) }.onFailure { s.message = "This TV has no screen for picking a folder." }
                }
                if (checkShare != null) TvButton("Check the network share", modifier = Modifier.testTag("drive-share")) { checkShare() }
                TvButton("Look again", modifier = Modifier.testTag("drive-look")) { s.look() }
            }
        }
        s.progress?.let { Label(it, size = 13.sp, color = C.Accent, lines = 2, modifier = Modifier.testTag("drive-progress")) }
        s.message?.let { Label(it, size = 12.sp, color = C.Accent, lines = 3) }
        s.results.forEach { Label(it, size = 12.sp, color = C.Soft, lines = 5, modifier = Modifier.testTag("drive-result")) }
        if (s.results.isNotEmpty()) Label("The result is in the playback log. Send playback log in Updates & about shares it.", size = 11.sp, lines = 2)
    }
}
