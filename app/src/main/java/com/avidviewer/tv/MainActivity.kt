package com.avidviewer.tv

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.C

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.avidviewer.tv.data.CrashLog.install(this, runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        coil.Coil.setImageLoader(com.avidviewer.tv.ui.Images.imageLoader(applicationContext))
        val genuine = com.avidviewer.tv.data.Integrity.isGenuine(this)
        checkNotNull(vm) // made here, outside any Compose snapshot, so its set-up can change state
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = C.Accent, background = C.Bg, surface = C.Surface)) {
                // Dec 20, 2026: after a stop with nobody watching, the Fire TV may go to its screensaver and sleep again.
                // Read here, in the screen, and never in a snapshotFlow: 1.33.2 beta 3 first created the view model inside
                // one (a read-only snapshot), its set-up couldn't change any state, and the app closed at every start.
                val sleep = vm.mayLetTvSleep
                androidx.compose.runtime.LaunchedEffect(sleep) {
                    if (sleep) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                if (genuine) AppRoot(vm) else TamperBlock()
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Nov 21, 2026: the start-up screen gives the TV a head start; remote keys wait until it closes.
        if (vm.startSplash) return true
        // Dec 20, 2026: any button answers "Still watching?" (and is used up, with its release); any button wakes the TV.
        if (event.action == android.view.KeyEvent.ACTION_DOWN) vm.pressedAKey()
        if (vm.stillWatchingAsked != null) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) { vm.keepWatching(); swallowUp = event.keyCode }
            return true
        }
        if (swallowUp == event.keyCode) { if (event.action == android.view.KeyEvent.ACTION_UP) swallowUp = -1; return true }
        // A held OK that opened options: its repeats and release go nowhere (Dec 3, 2026).
        if (com.avidviewer.tv.ui.MenuKey.swallowOk && (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (event.action == android.view.KeyEvent.ACTION_UP) { com.avidviewer.tv.ui.MenuKey.swallowOk = false; return true }
            if (event.repeatCount > 0) return true
            com.avidviewer.tv.ui.MenuKey.swallowOk = false // a new press (the release was missed): it goes through
        }
        // #22: a key that makes Compose follow a focus link to something not on screen threw "FocusRequester is not
        // initialized" and closed the app. Now it's noted for crash reports and the press is used up instead.
        val handled = try { super.dispatchKeyEvent(event) } catch (e: IllegalStateException) {
            if (e.message?.contains("FocusRequester is not initialized") != true) throw e
            com.avidviewer.tv.data.CrashLog.note(this, "Focus target missing on ${vm.screen.name.lowercase()}; key ignored")
            vm.focusRescue++
            true
        }
        // A remote arrow or OK that reached nothing because nothing is highlighted: put the highlight back.
        if (!handled && event.action == android.view.KeyEvent.ACTION_DOWN && !vm.anyFocus && event.keyCode in rescueKeys) vm.focusRescue++
        // Dec 24, 2026 (owner: play/pause on a live channel took its sound away until the volume was changed): a transport
        // button the app has no use for went on to Android, which gives it to another app. Not while something plays here.
        if (ownsTransport(event, playing = vm.player.mediaItemCount > 0)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) vm.transportPressed(android.view.KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_MEDIA_"), event.device?.name)
            return true
        }
        return handled
    }

    companion object {
        private val transportKeys = setOf(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_STOP, android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        /** Whether [event] is a transport button that stays in the app. */
        internal fun ownsTransport(event: android.view.KeyEvent, playing: Boolean) = playing && event.keyCode in transportKeys
    }

    private var swallowUp = -1

    /**
     * Dec 20, 2026 (owner): the TV's HDMI connection went away (turned off, another input): playback stops
     * ([AppViewModel.hdmiChanged]). The first, sticky answer when registering is the state now, not a change.
     */
    private val hdmiReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (isInitialStickyBroadcast) return
            val state = intent.getIntExtra(android.media.AudioManager.EXTRA_AUDIO_PLUG_STATE, -1)
            if (state >= 0) vm.hdmiChanged(state == 1)
        }
    }
    private var hdmiRegistered = false

    private val rescueKeys = setOf(
        android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
        android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
        android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
    )

    /** Dec 17, 2026 (#62, #63): the TV is short of memory: let go of what isn't on screen before it closes the app. */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) vm.freeMemory("the TV is low on memory (level $level)")
    }

    override fun onStop() {
        super.onStop()
        com.avidviewer.tv.data.CrashLog.leftNormally(this)
        com.avidviewer.tv.data.CrashLog.stopWatching()
        // Leaving the app (Home button or Back) stops playback so it doesn't run in the background.
        vm.stop()
        vm.onAppExit()
        if (hdmiRegistered) { runCatching { unregisterReceiver(hdmiReceiver) }; hdmiRegistered = false }
    }

    override fun onStart() {
        super.onStart()
        // On screen: if the app is closed before onStop, the next launch reports it (CrashLog.adoptUncleanExit).
        com.avidviewer.tv.data.CrashLog.inUse(this)
        if (android.os.Build.FINGERPRINT != "robolectric") com.avidviewer.tv.data.CrashLog.watchMainThread(this) { vm.screen.name.lowercase() }
        vm.resetIdle()
        vm.pressedAKey()
        if (!hdmiRegistered) hdmiRegistered = runCatching {
            androidx.core.content.ContextCompat.registerReceiver(this, hdmiReceiver,
                android.content.IntentFilter(android.media.AudioManager.ACTION_HDMI_AUDIO_PLUG), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess
        val startedOver = vm.backAfterAWhile()
        vm.onAppOpened()
        if (!startedOver && vm.player.mediaItemCount > 0) {
            vm.player.prepare()
            vm.player.play()
        }
    }

    override fun onDestroy() {
        if (isFinishing) vm.onAppExit()
        super.onDestroy()
    }
}

/** Shown in place of the app when it has been re-signed with a key that isn't Avid Viewer's (see Integrity). */
@Composable
private fun TamperBlock() {
    Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.width(560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("This copy of Avid Viewer isn’t genuine", fontSize = 24.sp, textAlign = TextAlign.Center)
            Text(
                "It was signed by someone other than Avid Viewer, so it won’t run. " +
                    "Install the official app from the Avid Viewer GitHub Releases page.",
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }
}
