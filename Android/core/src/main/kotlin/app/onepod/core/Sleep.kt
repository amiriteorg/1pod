package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Sleep.swift.

/** When the sleep timer stops the music. */
@Serializable
enum class SleepSetting(val minutes: Int?, val title: String) {
    off(null, "Off"),

    /** The song, the episode or the book's chapter that is playing is the last. */
    endOfTrack(null, "End of song"),
    min15(15, "15 min"),
    min30(30, "30 min"),
    min45(45, "45 min"),
    min60(60, "60 min"),
    min90(90, "90 min"),
    min120(120, "2 hours"),
    ;

    /** The setting some steps of the wheel along. It stops at either end. */
    fun stepped(by: Int): SleepSetting = entries[minOf(maxOf(ordinal + by, 0), entries.size - 1)]

    /** The setting after this one, and from the last back to off. */
    val next: SleepSetting get() = if (this == entries.last()) off else stepped(by = 1)
}

/**
 * Stops the music after a while, or when the song ends. The sound goes down over the last seconds,
 * so its stopping wakes nobody. Kept by one owner, so it is a class with its own state where Swift
 * has a struct. The time now is in milliseconds, as `ResumePoints` takes it; what is left is in seconds.
 */
class SleepTimer {
    var setting = SleepSetting.off
        private set
    private var endsMillis: Long? = null

    fun set(setting: SleepSetting, atMillis: Long) {
        this.setting = setting
        endsMillis = setting.minutes?.let { atMillis + it * 60_000L }
    }

    /** Seconds left, or null when it is off or waits for the song to end. */
    fun left(atMillis: Long): Double? = endsMillis?.let { maxOf(0L, it - atMillis) / 1000.0 }

    /** How loud the music plays now, from 1 down to 0. */
    fun level(atMillis: Long): Double = left(atMillis)?.let { minOf(1.0, it / fade) } ?: 1.0

    /** Whether the time is up. Whoever stops the music then sets the timer to off. */
    fun isDue(atMillis: Long): Boolean = left(atMillis) == 0.0

    /** The song ended. True when that was to be the last, and then the timer is off again. */
    fun trackEnded(): Boolean {
        if (setting != SleepSetting.endOfTrack) return false
        setting = SleepSetting.off
        return true
    }

    companion object {
        /** Seconds the sound takes to go down. */
        const val fade = 20.0
    }
}
