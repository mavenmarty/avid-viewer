@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv.data

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Jan 2, 2027 (#88, #90): on a 1 GB Fire TV Stick, movies with 5.1 AAC sound froze over and over with 50 s buffered, or the
 * TV's sound output stopped taking the sound and the app went on without any. Once that happens on a TV, its decoder is
 * asked to hand over 5.1 AAC sound as stereo, for [KEEP_MS]. Other sound (Dolby, stereo) isn't touched.
 *
 * [prefs] null = kept in memory only (tests).
 */
class StereoSound(private val prefs: SharedPreferences?, private val clock: () -> Long = System::currentTimeMillis) {
    /** Since when (0: off). Read on the player's thread. */
    @Volatile private var since = prefs?.getLong(KEY, 0L) ?: 0L

    val on: Boolean get() = since != 0L && clock() - since < KEEP_MS

    /** Turns it on for [f]; false when it can't help (not 5.1 AAC) or is on already. */
    fun take(f: Format?): Boolean {
        if (on || !applies(f)) return false
        since = clock()
        prefs?.edit()?.putLong(KEY, since)?.apply()
        return true
    }

    /** What the sound decoder is told, when it's on and [f] is such sound. */
    fun tell(media: MediaFormat, f: Format) {
        if (!on || !applies(f)) return
        media.setInteger(MediaFormat.KEY_AAC_MAX_OUTPUT_CHANNEL_COUNT, 2)
        if (Build.VERSION.SDK_INT >= 32) media.setInteger(MediaFormat.KEY_MAX_OUTPUT_CHANNEL_COUNT, 2)
    }

    /** The player's usual renderers, with a sound one that asks [tell]. */
    fun renderers(context: Context): DefaultRenderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                                         audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>) {
            out.add(Sound(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink))
        }
    }

    private inner class Sound(context: Context, adapter: MediaCodecAdapter.Factory, selector: MediaCodecSelector, fallback: Boolean,
                              handler: Handler, listener: AudioRendererEventListener, sink: AudioSink) :
        MediaCodecAudioRenderer(context, adapter, selector, fallback, handler, listener, sink) {
        override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int, codecOperatingRate: Float): MediaFormat =
            super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate).also { tell(it, format) }
    }

    companion object {
        const val KEEP_MS = 30L * 24 * 3600 * 1000
        private const val KEY = "since"

        fun applies(f: Format?): Boolean = f != null && f.channelCount > 2 && f.sampleMimeType == MimeTypes.AUDIO_AAC
    }
}
