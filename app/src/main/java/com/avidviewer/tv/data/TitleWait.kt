@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.avidviewer.tv.data

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * Jan 1, 2027 (owner, an episode whose data came at under half the speed it needed): the player plays on after a freeze
 * as soon as it has 5 s, so a slow title froze every few seconds. After repeated freezes it waits here for [NEED_MS]
 * first: fewer, longer stops. On a fast connection that much arrives in a moment.
 */
class TitleWait(private val clock: () -> Long = android.os.SystemClock::elapsedRealtime) {
    @Volatile private var until = 0L

    fun hold() { until = clock() + MAX_MS }
    fun clear() { until = 0L }

    /** Whether playback may go on with [bufferedMs] loaded, in [bytes] of memory. Asked on the player's thread. */
    fun enough(bufferedMs: Long, bytes: Int): Boolean = until == 0L || clock() >= until || bufferedMs >= NEED_MS || bytes >= FULL_BYTES

    /** The player's usual rules for its buffer ([targetBytes]: its size, or C.LENGTH_UNSET), and this wait. */
    fun loadControl(targetBytes: Int = C.LENGTH_UNSET): LoadControl = Control(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), targetBytes)

    private inner class Control(private val memory: DefaultAllocator, targetBytes: Int) : DefaultLoadControl(
        memory, DEFAULT_MIN_BUFFER_MS, DEFAULT_MAX_BUFFER_MS, DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        targetBytes, DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS, DEFAULT_BACK_BUFFER_DURATION_MS, DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
    ) {
        override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
            super.shouldStartPlayback(parameters) && enough(parameters.bufferedDurationUs / 1000, memory.totalBytesAllocated)
    }

    companion object {
        const val NEED_MS = 20_000L
        /** However little has come, no longer than this. */
        const val MAX_MS = 40_000L
        /** Less than the smallest buffer a player gets ([DeviceClass.BUFFER_BYTES]): a full one can't grow any more. */
        const val FULL_BYTES = 40 * 1024 * 1024
    }
}
