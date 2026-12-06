package com.avidviewer.tv

import com.avidviewer.tv.data.Playlist
import com.avidviewer.tv.data.ServerAddresses
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Dec 5, 2026 (owner): playlists on the provider's other addresses connect to the reseller address instead. */
class ServerAddressesTest {
    @After fun clear() = ServerAddresses.set(null, emptyList())

    @Test
    fun otherAddressesMoveToTheOneInUseKeepingSchemePortAndLogin() {
        ServerAddresses.set("line.example.app", listOf("Old.Example.net"))
        assertEquals("http://line.example.app:8080", ServerAddresses.move("http://old.example.net:8080"))
        assertEquals("https://line.example.app/live/u/p/1.ts", ServerAddresses.move("https://OLD.example.net/live/u/p/1.ts"))
        assertEquals("http://line.example.app/get.php?username=a&password=b", ServerAddresses.move("http://old.example.net/get.php?username=a&password=b"))
        assertEquals("other addresses stay", "http://other.net:80/x", ServerAddresses.move("http://other.net:80/x"))
        val p = Playlist(id = "p", name = "P", type = "xtream", server = "old.example.net:8080", username = "u", password = "pw")
        assertEquals("http://line.example.app:8080", p.xtreamBase())
    }

    @Test
    fun keptBetweenStarts() {
        ServerAddresses.set("line.example.app", listOf("old.example.net"))
        val saved = ServerAddresses.save()
        ServerAddresses.set(null, emptyList())
        assertEquals("http://old.example.net", ServerAddresses.move("http://old.example.net"))
        ServerAddresses.load(saved)
        assertEquals("http://line.example.app", ServerAddresses.move("http://old.example.net"))
    }
}
