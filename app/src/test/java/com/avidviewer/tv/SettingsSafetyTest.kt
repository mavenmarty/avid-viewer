package com.avidviewer.tv

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.avidviewer.tv.data.Prefs
import com.avidviewer.tv.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Dec 19, 2026 (#70; the owner's favorites and My List were emptied): saving another profile while the settings file
 * can't be read must not write empty favorites, lists and My List as the owner's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsSafetyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun anUnreadableSettingsFileIsNotReplacedWithEmptyListsForTheOwner() {
        val store = Store(app)
        val f = File(app.filesDir, "prefs.json")
        f.writeText("{ not json")
        File(app.filesDir, "prefs.json.bak").delete()
        store.profileId = "kid1"
        store.savePrefs(Prefs(favorites = listOf("p:1", "p:2")))
        store.flushPrefs()
        assertEquals("the owner's file is left as it was", "{ not json", f.readText())
        assertTrue(store.ownerUnreadable >= 1)
        // The other profile's own part is still saved.
        assertEquals(listOf("p:1", "p:2"), store.loadPrefs("kid1").favorites)
    }

    @Test
    fun aMissingSettingsFileOnAFreshInstallStillSaves() {
        val store = Store(app)
        File(app.filesDir, "prefs.json").delete(); File(app.filesDir, "prefs.json.bak").delete()
        store.profileId = "kid1"
        store.savePrefs(Prefs(favorites = listOf("p:3")))
        store.flushPrefs()
        assertTrue(File(app.filesDir, "prefs.json").exists())
    }
}
