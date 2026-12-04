package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Audiobooks.swift.

/** Playback speed options for audiobooks. */
@Serializable
enum class AudiobookSpeed(val rate: Float, val title: String) {
    x1_0(1.0f, "1.0×"),
    x1_25(1.25f, "1.25×"),
    x1_5(1.5f, "1.5×"),
    x1_75(1.75f, "1.75×"),
    x2_0(2.0f, "2.0×");

    val next: AudiobookSpeed get() = entries[(ordinal + 1) % entries.size]
}

/** One chapter marker inside a single-file audiobook such as an `.m4b`. */
@Serializable
data class AudioChapter(val title: String, val start: Double, val duration: Double = 0.0) {
    companion object {
        /** As Swift's init does: a negative start or length counts as 0. */
        fun of(title: String, start: Double, duration: Double = 0.0) = AudioChapter(title, maxOf(0.0, start), maxOf(0.0, duration))
    }
}

/** Stable identifier for one audiobook on the navigation stack and in bookmarks. */
@Serializable
data class BookKey(val author: String, val title: String) {
    /** Stable dictionary key for storing resume bookmarks on disk. */
    val storageKey: String get() = author.lowercase() + "\u001F" + title.lowercase()
}
