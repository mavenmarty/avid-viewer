package com.avidviewer.tv

import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.avidviewer.tv.data.DriveOut
import com.avidviewer.tv.data.DrivePlace
import com.avidviewer.tv.data.DriveTest
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.data.UsbDrives
import com.avidviewer.tv.ui.DriveCheckBlock
import com.avidviewer.tv.ui.DriveCheckState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Dec 24, 2026: the USB drive check saves and reads at once, notices trouble, and leaves nothing but the viewer's files. */
class DriveTestTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun small(p: DrivePlace, seconds: Int = 4, giveUp: Long = 30_000) =
        DriveTest(p, bytesPerSecond = 200_000, seconds = seconds, behindSeconds = 1, keepSeconds = 2, pieceSeconds = 1, burstBytes = 100_000, giveUpMs = giveUp)

    private open class Wrapped(val p: DrivePlace) : DrivePlace by p

    @Test
    fun aGoodDrivePassesAndOnlyTheChecksOwnFilesAreRemoved() {
        val mine = File(tmp.root, "holiday.mp4").apply { writeText("keep me") }
        val r = small(FolderPlace(tmp.root)).run()
        assertTrue(r.verdict(), r.passed)
        assertTrue(r.readBytes > 0 && r.writtenBytes > r.readBytes)
        assertEquals("keep me", mine.readText())
        assertEquals("nothing left behind", listOf("holiday.mp4"), tmp.root.list()!!.toList())
    }

    @Test
    fun dataThatComesBackDifferentFails() {
        val place = object : Wrapped(FolderPlace(tmp.root)) {
            override fun open(name: String): InputStream = p.open(name).use { it.readBytes() }.also { it[10] = (it[10] + 1).toByte() }.inputStream()
        }
        val r = small(place).run()
        assertFalse(r.passed); assertTrue(r.verdict(), r.badPieces > 0)
    }

    @Test
    fun aDriveThatIsUnpluggedSaysSo() {
        val place = object : Wrapped(FolderPlace(tmp.root)) {
            override fun create(name: String): DriveOut = if (name == "piece-2.bin") throw IOException("write failed: EIO (I/O error)") else p.create(name)
        }
        val r = small(place).run()
        assertFalse(r.passed); assertTrue(r.verdict(), "unplugged" in r.verdict())
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test
    fun aDriveThatIsTooSlowGivesUp() {
        val place = object : Wrapped(FolderPlace(tmp.root)) {
            override fun create(name: String): DriveOut { val o = p.create(name); return object : DriveOut by o { override fun write(b: ByteArray, n: Int) { if (name != "speed.bin") Thread.sleep(700); o.write(b, n) } } }
        }
        val r = small(place, giveUp = 600).run()
        assertFalse(r.passed); assertTrue(r.verdict(), "behind" in r.verdict())
    }

    @Test
    fun tooLittleSpaceIsSaidBeforeAnythingIsSaved() {
        val place = object : Wrapped(FolderPlace(tmp.root)) {
            override fun freeBytes() = 1000L
            override fun create(name: String): DriveOut = throw AssertionError("nothing may be saved")
        }
        val r = small(place).run()
        assertTrue(r.verdict(), "MB free" in r.verdict())
    }

    @Test
    fun stopEndsItAndCleansUp() {
        val t = small(FolderPlace(tmp.root), seconds = 60)
        val r = t.run { s, _ -> if (s >= 2) t.cancel() }
        assertTrue(r.stopped); assertTrue(r.verdict().startsWith("Stopped"))
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test
    fun theDrivesFormatIsReadFromWhatIsPluggedIn() {
        val mounts = "/dev/fuse /storage/1A2B-3C4D fuse rw 0 0\n/dev/block/vold/public:8,1 /mnt/media_rw/1A2B-3C4D vfat rw 0 0\n/dev/x /mnt/media_rw/EEEE-0000 exfat rw 0 0"
        assertEquals("FAT32", UsbDrives.format("1A2B-3C4D", mounts))
        assertEquals("exFAT", UsbDrives.format("EEEE-0000", mounts))
        assertNull(UsbDrives.format("0000-0000", mounts)); assertNull(UsbDrives.format(null, mounts))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = Application::class)
class DriveCheckScreenTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    // Everything on the test's own thread: a job still running when a test ends would stop the screen tests after it.
    private fun state() = DriveCheckState(rule.activity, CoroutineScope(Dispatchers.Unconfined), PlaybackLog(File(tmp.root, "log.txt")), Dispatchers.Unconfined)

    @Test
    fun withoutADriveItSaysWhatToDoAndHasNothingToStart() {
        val s = state()
        rule.setContent { DriveCheckBlock(s) }
        rule.waitForIdle()
        rule.onNodeWithText("No USB drive found", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("drive-look").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithTag("drive-start").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aRunShowsItsResultAndPutsItInTheLog() {
        val s = state()
        rule.setContent { DriveCheckBlock(s) }
        rule.runOnIdle { s.start(FolderPlace(tmp.newFolder())) { DriveTest(it, 200_000, 2, 1, 2, 1, 100_000) } }
        rule.waitForIdle()
        rule.onNodeWithTag("drive-result").assertIsDisplayed()
        assertTrue(File(tmp.root, "log.txt").readText().contains("USB drive check: Using the app's own folder. Passed"))
    }

    @Test
    fun aFolderOnTheTvItselfIsNotADrive() {
        assertTrue(UsbDrives.onTv(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMovies")))
        assertFalse(UsbDrives.onTv(Uri.parse("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AAvid")))
        val s = state()
        s.picked(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMovies"))
        assertTrue(s.message!!.contains("on the TV itself")); assertFalse(s.hasPicked)
    }
}
