package com.avidviewer.tv.data

import android.content.SharedPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Which video decoder each channel or title uses (#30, #32). Fire TV's hardware decoders can get stuck on some
 * streams: the picture freezes while the sound goes on, or every start fails with ERROR_CODE_DECODING_FAILED for
 * hours. Such a stream is switched to the TV's other decoder (Android's software one), and that's remembered for
 * [KEEP_MS]. If the other decoder has trouble too, the stream goes back to the TV's usual one.
 *
 * [prefs] null = kept in memory only (tests).
 */
@UnstableApi
class Decoders(private val prefs: SharedPreferences?, private val clock: () -> Long = System::currentTimeMillis) {
    private val mem = HashMap<String, Long>()
    /** On the software decoder only until it's opened again ([useForNow]). */
    private var forNow: String? = null

    init {
        val now = clock()
        prefs?.all?.forEach { (k, v) -> (v as? Long)?.takeIf { now - it < KEEP_MS }?.let { mem[k] = it } }
    }

    /** The decoder used from the next start: software first when true. Read by [selector] on the player's thread. */
    @Volatile var softwareFirst = false; private set

    /**
     * Every video plays with the software decoder, until the app restarts (Dec 15, 2026): set when the TV's own
     * decoder doesn't answer at all, and the player waited on it for every channel.
     */
    @Volatile var allSoftware = false

    /** [key] plays with the other (software) decoder. */
    @Synchronized fun usesOther(key: String): Boolean = forNow == key || mem[key]?.let { clock() - it < KEEP_MS } == true

    /** Sets [softwareFirst] for [key], which is about to start. */
    @Synchronized fun startingNow(key: String) { forNow = null; softwareFirst = usesOther(key) }

    /**
     * Dec 28, 2026: the software decoder as a last resort, though it can't keep up with [key]'s picture: until the channel
     * or title is opened again. (Remembered for a week, it opened with most frames dropped every time.)
     */
    @Synchronized fun useForNow(key: String) { forNow = key; softwareFirst = true }

    /** Switches [key] to the other decoder (or back, if it's on it already). Returns true when it's now on the other one. */
    @Synchronized fun switch(key: String): Boolean {
        val other = !usesOther(key)
        forNow = null
        if (other) mem[key] = clock() else mem.remove(key)
        prefs?.edit()?.apply { if (other) putLong(key, clock()) else remove(key) }?.apply()
        softwareFirst = other
        return other
    }

    /**
     * Dec 23, 2026 (#49, a Fire TV Cube): the software decoder dropped most frames of a picture this size, so for
     * [KEEP_MS] it isn't tried for one as big or bigger. (Most streams don't say their frame rate, so
     * [softwareCanKeepUp] alone takes a 60 fps channel for 30.)
     */
    @Synchronized fun softwareFellBehind(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val k = BEHIND + width.toLong() * height
        mem[k] = clock()
        prefs?.edit()?.putLong(k, clock())?.apply()
    }

    /** The software decoder couldn't keep up with a picture this size, or a smaller one, on this TV lately. */
    @Synchronized fun softwareTooSlow(width: Int, height: Int): Boolean = mem.any { (k, at) ->
        k.startsWith(BEHIND) && clock() - at < KEEP_MS && (k.removePrefix(BEHIND).toLongOrNull() ?: Long.MAX_VALUE) <= width.toLong() * height
    }

    /** Whether the software decoder may take a stream over: it can keep up in principle, and did on this TV. */
    fun softwareMayTake(width: Int, height: Int, fps: Float, mime: String?): Boolean =
        softwareCanKeepUp(width, height, fps, mime) && !softwareTooSlow(width, height)

    /** For the player: Android's list of decoders, with software ones first while [softwareFirst] is on (video only). */
    val selector = MediaCodecSelector { mime, secure, tunneling ->
        val list = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        if ((softwareFirst || allSoftware) && mime.startsWith("video/")) order(list) else list
    }

    companion object {
        /** How long a stream stays on the other decoder. */
        const val KEEP_MS = 7L * 24 * 3600 * 1000

        private const val BEHIND = "software-behind:"

        /** Software decoders first, keeping the order within each kind. */
        fun order(list: List<MediaCodecInfo>): List<MediaCodecInfo> = list.sortedBy { if (isSoftware(it.name, it.softwareOnly)) 0 else 1 }

        fun isSoftware(name: String, softwareOnly: Boolean = false): Boolean = softwareOnly ||
            name.startsWith("OMX.google.") || name.startsWith("c2.android.") || name.startsWith("OMX.ffmpeg.")

        /**
         * Whether a picture freeze may switch the stream to the software decoder: only streams the TV can decode in
         * software without falling behind (H.264 / MPEG-2 up to 1080p at 30 fps, or 720p at 60). A decoding error
         * switches any stream, since otherwise it doesn't play at all.
         */
        fun softwareCanKeepUp(width: Int, height: Int, fps: Float, mime: String?): Boolean {
            if (width <= 0 || height <= 0) return false
            val m = mime.orEmpty().lowercase()
            if (!(m.contains("avc") || m.contains("mpeg2") || m.contains("mp2v") || m.contains("mpeg"))) return false
            val rate = width.toLong() * height * (if (fps > 0) fps else 30f)
            return rate <= 1920L * 1088 * 30
        }

        /** Media3's decoder error codes (4001–4005: init, query, decoding, format too big, format unsupported). */
        fun isDecoderError(code: Int): Boolean = code in 4001..4005
    }
}
