package io.github.kavumahakim.vbd

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow

/** When the player should stop by itself. [PlaybackService] carries it out, also with the app closed. */
object SleepTimer {
    const val OFF = 0L
    const val END_OF_SONG = -1L

    /** [OFF], [END_OF_SONG], or the time to stop at on the clock that runs since the phone started. */
    val stopAt = MutableStateFlow(OFF)

    fun start(minutes: Int) { stopAt.value = SystemClock.elapsedRealtime() + minutes * 60_000L }

    /** "Off", "End of song" or "12 min left". */
    fun label(at: Long, now: Long = SystemClock.elapsedRealtime()): String = when (at) {
        OFF -> "Off"
        END_OF_SONG -> "End of song"
        else -> "${((at - now).coerceAtLeast(0) + 59_999) / 60_000} min left"
    }
}
