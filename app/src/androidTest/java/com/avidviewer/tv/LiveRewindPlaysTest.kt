package com.avidviewer.tv

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.avidviewer.tv.data.FolderPlace
import com.avidviewer.tv.data.LiveCopy
import com.avidviewer.tv.data.PlaybackLog
import com.avidviewer.tv.ui.LiveRewind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Real player, real decoding: each second of the test video has its own brightness, so the picture tells the time. */
class LiveRewindPlaysTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val video by lazy { inst.context.assets.open("live.ts").readBytes() }
    private val rate = 75_000 // bytes a second (muxrate 600k)
    private val began = SystemClock.elapsedRealtime()
    private val sockets = CopyOnWriteArrayList<Socket>()
    @Volatile private var asked = 0
    private fun liveS() = (SystemClock.elapsedRealtime() - began) / 1000.0 + 10 // the server sends 10 s ahead at once
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    @Volatile private var luma = -1
    private val said = CopyOnWriteArrayList<String>()

    private fun serve() = kotlin.concurrent.thread(isDaemon = true) {
        while (true) {
            val c = runCatching { server.accept() }.getOrNull() ?: break
            asked++; sockets += c
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    val r = c.getInputStream().bufferedReader(); while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                    val o = c.getOutputStream(); o.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
                    var at = if (asked == 1) 0 else (((liveS() - 3) * rate).toInt() / 188) * 188
                    while (at < video.size) {
                        val to = minOf(video.size, (liveS() * rate).toInt())
                        if (to > at) { o.write(video, at, to - at); o.flush(); at = to }
                        Thread.sleep(40)
                    }
                    Thread.sleep(600_000)
                }
                c.close(); sockets.remove(c)
            }
        }
    }

    private fun <T> main(f: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, ms: Long, f: () -> Boolean): Long { val t = SystemClock.elapsedRealtime(); while (!main(f)) { if (SystemClock.elapsedRealtime() - t > ms) throw AssertionError("waited for $what; said=$said luma=$luma"); Thread.sleep(50) }; return SystemClock.elapsedRealtime() - t }
    private fun pic() = luma - 30.0 // the second of the video on screen
    private fun log(s: String) = Log.i("LiveRewindPlays", s)

    @Test fun pausesRewindsAndGoesLive() {
        serve()
        val t = HandlerThread("pictures").apply { start() }
        val reader = ImageReader.newInstance(320, 180, ImageFormat.YUV_420_888, 4)
        reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { i -> val p = i.planes[0]; luma = p.buffer.get(90 * p.rowStride + 160 * p.pixelStride).toInt() and 0xff } }, Handler(t.looper))
        val dir = File(ctx.cacheDir, "drive").apply { deleteRecursively(); mkdirs() }
        val errors = CopyOnWriteArrayList<String>()
        lateinit var p: ExoPlayer; lateinit var rw: LiveRewind
        val url = "http://127.0.0.1:${server.localPort}/1.ts"
        val h = Handler(ctx.mainLooper)
        main {
            val plog = PlaybackLog(File(ctx.cacheDir, "log.txt"))
            rw = LiveRewind(ctx, CoroutineScope(SupervisorJob() + Dispatchers.Main), { p }, { plog }, { said += it; log("said: $it") }, { true }, { true })
            rw.placeForTests = FolderPlace(dir, "emulator", LiveCopy.FOLDER); rw.turn(true)
            p = ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(rw.sources(DefaultHttpDataSource.Factory()))).build()
            p.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) { log("error ${e.errorCodeName} ${e.cause}"); if (!rw.failed()) errors += e.errorCodeName + " " + e.cause }
                override fun onPlaybackStateChanged(s: Int) { log("state $s"); if (s == Player.STATE_ENDED) rw.ended() }
            })
            p.setVideoSurface(reader.surface)
            rw.starting(url); p.setMediaItem(MediaItem.fromUri(url)); p.prepare(); p.play()
            h.post(object : Runnable { override fun run() { rw.tick(); h.postDelayed(this, 1000) } })
        }
        log("first picture after ${until("the first picture", 20_000) { p.isPlaying && luma > 0 }} ms")
        until("the copy") { rw.ready }
        Thread.sleep(25_000)
        val lag = liveS() - pic(); log("live: picture ${pic()} live ${liveS()} lag $lag")

        // Pause for 15 s.
        main { rw.playPause() }; Thread.sleep(600); val at = pic(); Thread.sleep(15_000)
        assertEquals("the picture stands still", at, pic(), 0.1)
        main { rw.playPause() }; Thread.sleep(3_000)
        log("after the pause: was $at now ${pic()} behind ${main { rw.behindMs }}")
        assertEquals("goes on from the same moment", at + 3, pic(), 1.6)
        assertEquals(15_600.0, main { rw.behindMs }.toDouble(), 2_500.0)

        // Back 30 s in three presses.
        val b = pic(); repeat(3) { main { rw.skip(-10_000) }; Thread.sleep(150) }
        val took = until("the earlier picture", 8_000) { p.isPlaying && pic() < b - 20 }
        Thread.sleep(2_000); log("back 30 from $b: ${pic()} after $took ms (incl. 400 ms for more presses), behind ${main { rw.behindMs }}")
        assertEquals(b - 30 + 2 + took / 1000.0, pic(), 4.0)
        // Its clock agrees with its picture.
        assertEquals(liveS() - lag - pic(), main { rw.behindMs } / 1000.0, 3.0)

        // Forward 30 s.
        val f = pic(); main { rw.skip(30_000) }; val tf = until("the later picture", 8_000) { p.isPlaying && pic() > f + 20 }; log("forward from $f: ${pic()} after $tf ms")

        // Live, several times.
        repeat(6) { n ->
            main { rw.skip(-10_000) }; Thread.sleep(3_000)
            main { rw.goLive() }
            val tl = until("live $n", 8_000) { p.isPlaying && pic() > liveS() - lag - 4 }
            Thread.sleep(1_500); log("live $n: picture ${pic()}, ${liveS() - pic()} behind the server (was $lag) after $tl ms")
            assertTrue(liveS() - pic() < lag + 3.2)
        }
        assertEquals("one connection", 1, asked)

        // The provider drops the connection during a pause.
        main { rw.playPause() }; Thread.sleep(3_000); val d = pic()
        sockets.forEach { it.close() }
        until("a new connection", 10_000) { asked == 2 }; Thread.sleep(8_000)
        main { rw.playPause() }
        val from = SystemClock.elapsedRealtime()
        until("past the break", 40_000) { pic() > d + 14 && p.isPlaying }
        log("over the break: from $d to ${pic()} in ${SystemClock.elapsedRealtime() - from} ms; asked $asked")
        assertEquals(2, asked)
        assertEquals(emptyList<String>(), errors.toList())

        // Gone.
        main { p.stop(); p.clearMediaItems(); rw.left() }
        until("no files", 5_000) { File(dir, LiveCopy.FOLDER).listFiles().orEmpty().isEmpty() }
        log("ALL DONE")
    }
    private fun until(what: String, f: () -> Boolean) = until(what, 15_000, f)
}
