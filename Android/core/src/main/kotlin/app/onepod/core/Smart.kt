package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Smart.swift.

@Serializable
enum class SmartPlaylist(
    /**
     * How long the list may get. A "latest" or a "most" is a short list. The others are every
     * track that fits, or the count beside them would stop meaning anything.
     */
    val cap: Int,
    val title: String,
) {
    todaysMix(25, "Today's Mix"),
    recentlyAdded(50, "Recently Added"),
    mostPlayed(50, "Most Played"),
    recentlyPlayed(50, "Recently Played"),
    unplayed(Int.MAX_VALUE, "Unplayed"),
    lossless(Int.MAX_VALUE, "Lossless"),
    topRated(Int.MAX_VALUE, "Top Rated"),
}
