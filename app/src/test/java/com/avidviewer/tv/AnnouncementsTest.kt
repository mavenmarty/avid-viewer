package com.avidviewer.tv

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.AccountApi
import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.Screen
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Dec 5, 2026: messages sent from avidviewer.app/admin ("New: 8K movies on demand") arrive with the check-in, show
 * one at a time like "Service expires soon", once on each device, and their button opens the screen they name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AnnouncementsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val made = ArrayList<AppViewModel>()
    private fun newVm() = AppViewModel(app).also { made.add(it) }

    @org.junit.Before
    fun clearUncaught() { RecordingHandler.seen.clear() }

    @After
    fun stop() {
        made.forEach { it.viewModelScope.cancel() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        Thread.sleep(1500); shadowOf(android.os.Looper.getMainLooper()).idle()
        val seen = synchronized(RecordingHandler.seen) { RecordingHandler.seen.toList().also { RecordingHandler.seen.clear() } }
        if (seen.isNotEmpty()) throw AssertionError("uncaught: " + seen.joinToString("\n----\n") { it.stackTraceToString().take(3000) })
    }

    private fun idleUntil(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out waiting for: $what")
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            Thread.sleep(10)
        }
    }

    private val two = """[{"id":"m1","title":"New: 8K movies on demand","body":"Your 8K service now has movies on demand.\n\nFind them in Movies.","action":"movies"},
        {"id":"m2","title":"Sports scores","body":"Scores now show in the guide.","action":null}]"""

    @Test
    fun theCheckInReadsMessages() {
        FakeAvidSite().use { site ->
            assertTrue(AccountApi.me("TVTOKEN_1", "1.32.0", site.base)!!.announcements.isEmpty())
            site.announcements = two
            val m = AccountApi.me("TVTOKEN_1", "1.32.0", site.base)!!
            assertEquals(listOf("m1", "m2"), m.announcements.map { it.id })
            assertEquals("movies", m.announcements[0].action)
            assertNull(m.announcements[1].action)
            assertTrue(m.announcements[0].body.contains("\n\nFind them"))
        }
    }

    @Test
    fun messagesShowOnceEachAndTheButtonOpensItsScreen() {
        FakeAvidSite().use { site ->
            TestData.seed(app)
            Store(app).savePlaylists(listOf(Playlist("p1", "Home", "m3u", m3uUrl = "http://example.invalid/a.m3u", vodOn = false)))
            site.announcements = two
            val vm = newVm()
            vm.accountApi = site.base
            vm.account.save(AccountApi.Linked("TVTOKEN_abcdefghijklmnopqrstuvwxyz", "viewer@example.com", "Living room", "d1"))
            vm.checkAccount()
            idleUntil("first message on screen") { vm.announcement?.id == "m1" }
            assertEquals(Screen.MOVIES, vm.announcementScreen(vm.announcement!!))

            // Go to Movies: the next message follows, and the website hears this one was opened.
            vm.dismissAnnouncement(open = true)
            assertEquals(Screen.MOVIES, vm.screen)
            assertEquals("m2", vm.announcement?.id)
            assertNull(vm.announcementScreen(vm.announcement!!))
            idleUntil("seen sent") { site.announcementSeen.any { it.optString("id") == "m1" && it.optBoolean("opened") } }

            vm.dismissAnnouncement(open = false)
            assertNull(vm.announcement)
            idleUntil("second seen sent") { site.announcementSeen.any { it.optString("id") == "m2" && !it.optBoolean("opened") } }

            // The website hasn't caught up yet (it still lists both): neither shows again on this device.
            vm.checkAccount(); idleUntil("check-in") { site.calls.count { it.contains("/api/tv/me") } >= 2 }
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertNull(vm.announcement)
        }
    }

    @Test
    fun aMessageNotShownYetIsShownAtTheNextStart() {
        FakeAvidSite().use { site ->
            TestData.seed(app)
            site.announcements = """[{"id":"m9","title":"New: Search by actor","body":"Try it.","action":"search"}]"""
            val vm = newVm()
            vm.accountApi = site.base
            vm.account.save(AccountApi.Linked("TVTOKEN_abcdefghijklmnopqrstuvwxyz", "viewer@example.com", "Living room", "d1"))
            vm.checkAccount()
            idleUntil("message arrived") { vm.announcement?.id == "m9" }
            idleUntil("kept for next start") { Store(app).loadLoadStatus().optJSONArray("announcements")?.length() == 1 }

            // Closed before it was dismissed (the TV was turned off): the next start shows it before any check-in.
            site.announcements = null
            val next = newVm()
            assertEquals("m9", next.announcement?.id)
        }
    }
}
