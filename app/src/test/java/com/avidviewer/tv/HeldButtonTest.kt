package com.avidviewer.tv

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.ui.AppRoot
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.Hit
import com.avidviewer.tv.ui.PlaylistHits
import com.avidviewer.tv.ui.Screen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Jan 2, 2027 (AVR-ba53e3ac): ▲ held in long Search results laid out the whole list for each press; the TV closed the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class HeldButtonTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun holdingUpInLongSearchResultsGoesUpOneStretchAtATime() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // As on a TV: the list keeps the highlight about a third of the way down the screen.
        org.robolectric.Shadows.shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        TestData.seed(app)
        val vm = AppViewModel(app)
        rule.setContent { AppRoot(vm) }
        rule.runOnUiThread { rule.activity.window.decorView.requestFocus() }
        val until = System.currentTimeMillis() + 10_000
        while (vm.channels.isEmpty() && System.currentTimeMillis() < until) { rule.waitForIdle(); Thread.sleep(30) }
        val p = vm.playlists.first()
        var row = 0
        fun hits(kind: String, n: Int) = (1..n).map { Hit(kind, p.id, "$kind row ${++row}", "detail", null, channelKey = "${p.id}:$kind$it") }
        val results = (1..5).map { PlaylistHits(p.copy(id = "p$it", name = "Playlist $it"), hits("channel", 50), hits("program", 60), hits("channel", 50), hits("channel", 50)) }
        rule.runOnIdle { vm.navSelect(Screen.SEARCH) }
        rule.waitForIdle()
        rule.runOnIdle { AppViewModel::class.java.getDeclaredMethod("setSearchResults", List::class.java).apply { isAccessible = true }.invoke(vm, results) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        fun key(repeat: Int, code: Int): Long {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            var ms = 0L
            rule.runOnUiThread {
                val now = android.os.SystemClock.uptimeMillis()
                val began = System.nanoTime()
                rule.activity.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, repeat))
                ms = (System.nanoTime() - began) / 1_000_000
            }
            repeat(3) { rule.mainClock.advanceTimeByFrame() } // about 50 ms, as often as a remote repeats
            return ms
        }
        fun at() = rule.onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes(false).firstOrNull()
            ?.config?.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }?.firstNotNullOfOrNull { Regex("row (\\d+)").find(it.text)?.groupValues?.get(1)?.toInt() }
        repeat(3) { key(0, KeyEvent.KEYCODE_DPAD_DOWN); rule.mainClock.advanceTimeBy(300) }
        val down = (0 until 60).map { r -> key(r, KeyEvent.KEYCODE_DPAD_DOWN) }
        rule.mainClock.advanceTimeBy(3_000)
        val from = at()
        assertTrue("far down: $from", from != null && from > 80)
        // ▲ held: always somewhere in the results, and higher each time it moves.
        val seen = ArrayList<Int?>()
        val took = (0 until 40).map { r -> key(r, KeyEvent.KEYCODE_DPAD_UP).also { seen += at() } }
        // Before, each press took many times as long as one down; compared with those, so a slow computer doesn't matter.
        assertTrue("as quick as down: up $took, down $down", took.sum() < down.sum())
        assertTrue("$from, then $seen", null !in seen && seen.filterNotNull().zipWithNext().all { (a, b) -> b <= a })
        assertTrue("moves on: $from, then $seen", seen.last()!! <= from!! - 30)
    }
}
