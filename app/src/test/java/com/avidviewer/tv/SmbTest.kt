package com.avidviewer.tv

import com.avidviewer.tv.data.DriveTest
import com.avidviewer.tv.data.Smb
import com.avidviewer.tv.data.SmbPlace
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.InterruptedIOException

/** Network shares (Dec 24, 2026), on a real Samba server the build starts; without one those tests are skipped. */
class SmbTest {
    private val address = System.getenv("SMB_TEST_ADDRESS")
    private val places = ArrayList<SmbPlace>()
    private fun place(password: String = "test", patience: Long = 5_000): SmbPlace {
        assumeTrue("no test Samba server", !address.isNullOrBlank())
        return SmbPlace(Smb.target("$address/some folder", "test", password), "own-${System.nanoTime()}", patience).also { places += it }
    }
    @After fun tidy() { places.forEach { runCatching { it.cleanUp() }; it.release() } }

    @Test fun `share addresses in every usual form`() {
        val a = Smb.target("\\\\NAS\\Media\\Avid\\TV", "HOME\\someone", "pw")
        assertEquals(listOf("NAS", 445, "Media", "Avid\\TV", "HOME", "someone"), listOf(a.host, a.port, a.share, a.folder, a.domain, a.user))
        val b = Smb.target(" smb://192.168.1.20:1445/media/ ", "", "")
        assertEquals(listOf("192.168.1.20", 1445, "media", ""), listOf(b.host, b.port, b.share, b.folder))
        assertFalse("pw" in a.toString()); assertFalse("NAS" in a.toString())
        val e = runCatching { Smb.target("NAS", "", "") }.exceptionOrNull()!!
        assertTrue(DriveTest.why(e), DriveTest.why(e).startsWith("the address needs"))
    }

    @Test fun `files are saved, read while they grow, and removed`() {
        val p = place()
        assertTrue(p.tryOut() > 0)
        val data = ByteArray(700_000) { (it * 31 / 7).toByte() }
        val out = p.create("a.ts")
        out.write(data, 400_000)
        var known = 400_000L
        val input = p.open("a.ts") { known }
        assertEquals(1_000L, input.skip(1_000))
        val got = java.io.ByteArrayOutputStream(); val buf = ByteArray(30_000)
        while (true) { val n = input.read(buf, 0, buf.size); if (n < 0) break; got.write(buf, 0, n) }
        assertArrayEquals("only what's known to be there", data.copyOfRange(1_000, 400_000), got.toByteArray())
        // The connection goes away between two parts, for the writer and the reader.
        p.release()
        out.write(data.copyOfRange(400_000, 700_000), 300_000); known = 700_000
        out.close()
        while (true) { val n = input.read(buf, 0, buf.size); if (n < 0) break; got.write(buf, 0, n) }
        assertArrayEquals(data.copyOfRange(1_000, 700_000), got.toByteArray())
        input.close()
        p.delete("a.ts")
        assertTrue(runCatching { p.open("a.ts").read() }.isFailure)
    }

    @Test fun `a read the player stops isn't a problem with the share`() {
        val p = place()
        p.create("b.ts").use { it.write(ByteArray(300_000), 300_000) }
        val input = p.open("b.ts")
        Thread.currentThread().interrupt()
        val e = runCatching { input.read() }.exceptionOrNull()
        assertTrue("$e", e is InterruptedIOException)
        Thread.interrupted()
        assertEquals(0, input.read())
        input.close()
    }

    @Test fun `reasons in plain words`() {
        val wrong = runCatching { place(password = "wrong").tryOut() }.exceptionOrNull()!!
        assertEquals("the share refused the user name or password", DriveTest.why(wrong))
        val none = runCatching { SmbPlace(Smb.target(address!!.substringBeforeLast('/') + "/nothing", "test", "test"), "x").tryOut() }.exceptionOrNull()!!
        assertEquals("the server is there, but has no share by that name", DriveTest.why(none))
        val off = runCatching { SmbPlace(Smb.target("//127.0.0.1:9/x", "", ""), "x", 0).freeBytes() }.exceptionOrNull()!!
        assertTrue(DriveTest.why(off), DriveTest.why(off).startsWith("the server didn't answer"))
    }

    @Test fun `the drive check runs on a share`() {
        val r = DriveTest(place(), 200_000, 4, 2, 4, 1, 1_000_000).run()
        assertTrue(r.verdict() + r.details(), r.passed)
    }
}
