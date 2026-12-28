package app.onepod.core

import kotlinx.serialization.Serializable

// Ported from Native/OnePodCore/Sources/OnePodCore/Spoken.swift.
//
// Small things that make spoken audio go by itself: coming back a little before where it was
// left, the newest episodes of every show in one list, and which episodes to fetch or let go.

/**
 * How far to step back when a book or an episode goes on after a pause, both in seconds. The
 * longer it was, the more of the thread is lost.
 */
fun smartRewind(after: Double): Double = when {
    after < 30 -> 0.0
    after < 300 -> 3.0
    after < 3600 -> 10.0
    after < 86_400 -> 20.0
    else -> 30.0
}

/** How many of a show's newest episodes are fetched by themselves. */
@Serializable
enum class AutoDownload(val title: String, val count: Int) {
    off("Off", 0),
    newest("Newest", 1),
    newestThree("Newest 3", 3),
}

/** An episode in Latest Episodes, with the show it is from. */
data class LatestEpisode(val episode: PodcastEpisode, val show: PodcastRef)

/**
 * The newest episodes over all shows: those part heard first, the one heard last on top, then
 * the ones not heard, newest first. Heard ones are left out, and so are those older than a month
 * that were never fetched. `now` is in milliseconds since 1970. `state` gives how an episode
 * stands and when that last changed, and null for one that is not on the phone.
 */
fun latestEpisodes(
    shows: List<Pair<PodcastRef, List<PodcastEpisode>>>,
    now: Long,
    limit: Int = 40,
    state: (PodcastEpisode) -> Pair<ListenState, Long>?,
): List<LatestEpisode> {
    val day = 86_400_000L
    val going = mutableListOf<Pair<Long, LatestEpisode>>()
    val fresh = mutableListOf<Pair<Long, LatestEpisode>>()
    for ((show, episodes) in shows) {
        for (episode in episodes) {
            val entry = LatestEpisode(episode, show)
            val date = episode.published ?: Long.MIN_VALUE
            val held = state(episode)
            when (held?.first) {
                null -> if (date >= now - 30 * day && date <= now + day) fresh += Pair(date, entry)
                ListenState.Unplayed -> fresh += Pair(date, entry)
                is ListenState.InProgress -> going += Pair(held.second, entry)
                ListenState.Played -> {}
            }
        }
    }
    // Stable sorts, so those of one moment stay in the order given.
    return (going.sortedByDescending { it.first } + fresh.sortedByDescending { it.first }).map { it.second }.take(maxOf(0, limit))
}

/**
 * The episodes of one show to fetch: of its newest few, those not on the phone, not heard and
 * not let go before. A show nothing was ever fetched from starts with its newest one only, so
 * turning this on does not fill the phone.
 */
fun episodesToFetch(episodes: List<PodcastEpisode>, keep: AutoDownload, onPhone: Set<String>, letGo: Set<String>): List<PodcastEpisode> {
    val known = episodes.any { it.id in onPhone || it.id in letGo }
    return episodes.take(if (known) keep.count else minOf(1, keep.count)).filter { it.id !in onPhone && it.id !in letGo }
}
