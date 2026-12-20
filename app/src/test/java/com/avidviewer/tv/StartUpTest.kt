package com.avidviewer.tv

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Dec 20, 2026 (1.33.2 beta 3 wouldn't open): the screen itself starts, comes on screen and leaves without closing the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartUpTest {
    @Test
    fun theAppOpens() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        c.pause().stop()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        c.start().resume()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        c.pause().stop().destroy()
    }
}
