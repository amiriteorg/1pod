package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Podcasts.swift.

/** A show as the directory or a feed names it. `feed` is the RSS address and doubles as its id. */
@Serializable
data class PodcastRef(val feed: String, val title: String)
