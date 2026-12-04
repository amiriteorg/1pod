package app.onepod.player

import kotlinx.coroutines.delay
import kotlin.math.max

// Ported from the `PageClock` in iOS/1Pod/LCDScreens.swift, which the covers, Nextcloud, the music
// server and the podcasts wait on. It is here on its own so those can be built before the LCD
// screens are. When LCDScreens.kt brings its own PageClock, this file goes.

/**
 * When the page that is sliding in has arrived. Whatever a loader brings waits for it, so a page
 * does not change while it moves.
 */
object PageClock {
    const val slide = 0.3

    /** When the slide under way ends, on a clock that never jumps (`System.nanoTime`, in milliseconds). */
    @Volatile
    private var arrives = 0L

    fun pageChanged() {
        arrives = now() + ((slide + 0.04) * 1000).toLong()
    }

    suspend fun settled() {
        while (true) {
            val left = arrives - now()
            if (left <= 0) return
            delay(max(5L, left))
        }
    }

    private fun now(): Long = System.nanoTime() / 1_000_000
}
