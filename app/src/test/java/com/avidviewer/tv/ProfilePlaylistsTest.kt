package com.avidviewer.tv

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.Profile
import com.avidviewer.tv.data.ProfileSet
import com.avidviewer.tv.data.Store
import com.avidviewer.tv.ui.AppViewModel
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Dec 5, 2026 (owner): a profile the account limited to some playlists doesn't see the others in Settings › Playlists
 * or Manage channels either, and can't change them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProfilePlaylistsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val made = ArrayList<AppViewModel>()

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

    @Test
    fun aLimitedProfileSeesAndChangesOnlyItsOwnPlaylistsInSettings() {
        TestData.seed(app)
        val store = Store(app)
        store.saveProfiles(ProfileSet(listOf(Profile(Profile.OWNER, "Dad"), Profile("sam", "Sam")), active = "sam", startMode = "last"))
        store.savePlaylists(listOf(
            Playlist("p1", "Family", "m3u", m3uUrl = "http://example.invalid/a.m3u", vodOn = false),
            Playlist("p2", "Dad's 8K", "m3u", m3uUrl = "http://example.invalid/b.m3u", vodOn = false, remoteId = "r2", profiles = listOf(Profile.OWNER)),
        ))
        val vm = AppViewModel(app).also { made.add(it) }
        assertEquals("sam", vm.profile.id)
        assertEquals(listOf("p1"), vm.profilePlaylists.map { it.id })

        // Changes to the hidden playlist are refused; its own still work.
        vm.setPlaylistEnabled("p2", false)
        vm.setPlaylistContent("p2", liveOn = false, vodOn = true)
        vm.addEpgSource("p2", "Extra", "http://example.invalid/epg.xml", 0)
        val p2 = vm.playlists.first { it.id == "p2" }
        assertTrue(p2.enabled); assertTrue(p2.liveOn); assertTrue(p2.epgSources.isEmpty())
        vm.setPlaylistEnabled("p1", false)
        assertFalse(vm.playlists.first { it.id == "p1" }.enabled)
        vm.setPlaylistEnabled("p1", true)

        // Dad sees both.
        vm.chooseProfile(Profile.OWNER)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(Profile.OWNER, vm.profile.id)
        assertEquals(listOf("p1", "p2"), vm.profilePlaylists.map { it.id })
    }
}
