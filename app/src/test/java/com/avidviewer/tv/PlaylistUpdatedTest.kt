package com.avidviewer.tv

import com.avidviewer.tv.ui.AppViewModel
import com.avidviewer.tv.ui.updatedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dec 2, 2026 (owner): each playlist says when it was last updated on the device, and an update that didn't finish says so. */
class PlaylistUpdatedTest {
    private val now = System.currentTimeMillis()

    @Test
    fun aPlaylistSaysWhenItWasLastUpdated() {
        val (t, warn) = updatedText(AppViewModel.LoadInfo(now - 60_000, true, 19860, now - 120_000, running = false))
        assertTrue(t, t.startsWith("Updated today") && t.endsWith("19,860 channels"))
        assertEquals(false, warn)
    }

    @Test
    fun anUpdateThatNeverFinishedOrNeverRanSaysSo() {
        val (t, warn) = updatedText(AppViewModel.LoadInfo(now - 86_400_000L * 3, true, 100, now - 60_000, running = false))
        assertTrue(t, t.startsWith("Last update didn't finish") && t.contains("Before that: Updated"))
        assertTrue(warn)
        assertEquals("Not updated on this device yet", updatedText(null).first)
        assertTrue(updatedText(AppViewModel.LoadInfo(null, false, 0, now - 1000, running = true)).first.startsWith("Updating now"))
        assertTrue(updatedText(AppViewModel.LoadInfo(now, false, 0, now - 1000, running = false)).first.startsWith("Update failed"))
    }

    @Test
    fun theCardShowsAShortLine() {
        assertTrue(updatedText(AppViewModel.LoadInfo(now, true, 5, now - 1000, running = false), short = true).first.startsWith("Updated today"))
        assertEquals("Last update didn't finish", updatedText(AppViewModel.LoadInfo(now - 99_000, true, 5, now, running = false), short = true).first)
        assertEquals("Not updated yet", updatedText(null, short = true).first)
    }
}
