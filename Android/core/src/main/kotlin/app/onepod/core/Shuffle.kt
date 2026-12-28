package app.onepod.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Ported from Native/OnePodCore/Sources/OnePodCore/Shuffle.swift.
//
// 1Pod on the Apple Watch: a small clip-on player with a round control pad, a three-way switch
// and a button that says what is playing. It holds the albums, songs, playlists, mixes, books
// and podcasts the listener puts on it from the iPhone, each as a list, and plays them. With
// nothing on it, its pad works the iPhone instead. These are its rules. Android has no watch
// player yet; they are kept here so the two cores stay the same.

/** The parts of the round pad. The center plays and pauses, the top and bottom change the volume, and the left and right go back and on. */
enum class ShuffleControl { playPause, volumeUp, volumeDown, previous, next }

/**
 * What a touch on the front of the player presses. [x] and [y] are measured from the center of
 * the pad in units of the pad's radius, with [y] growing downward, and [centerRadius] is the
 * center button's radius in the same units. Outside the center, a touch counts as the part of
 * the ring it lies toward, even past the ring's edge. The diagonals divide the parts, and a touch
 * on one counts as volume.
 */
fun shuffleControl(x: Double, y: Double, centerRadius: Double): ShuffleControl {
    if (x * x + y * y <= centerRadius * centerRadius) return ShuffleControl.playPause
    if (abs(x) > abs(y)) return if (x > 0) ShuffleControl.next else ShuffleControl.previous
    return if (y < 0) ShuffleControl.volumeUp else ShuffleControl.volumeDown
}

/** The three-way switch on the top edge: off, the songs in order, or shuffled. */
enum class ShuffleSwitch(
    /** What is said when the switch moves, for anyone who cannot see it. */
    val title: String,
) {
    off("Off"),
    inOrder("Play in order"),
    shuffle("Shuffle"),
    ;

    /** A tap moves it one place along, from shuffle back to off. */
    val next: ShuffleSwitch
        get() = when (this) {
            off -> inOrder
            inOrder -> shuffle
            shuffle -> off
        }

    /** How the songs play, or null when the switch is off and nothing plays. */
    val order: ShuffleMode?
        get() = when (this) {
            off -> null
            inOrder -> ShuffleMode.off
            shuffle -> ShuffleMode.songs
        }
}

/** Steps the volume, kept in sixteenths, by [steps] and holds it between silent and full. */
fun shuffleVolume(volume: Double, steps: Int): Double {
    // Swift's rounded() rounds halves away from zero; the volume is never negative here.
    val sixteenths = Math.round(volume * 16).toDouble() + steps
    return min(16.0, max(0.0, sixteenths)) / 16
}

/**
 * One thing put on the watch, as the listener chose it on the phone: an album, a song, a
 * playlist or a mix, On-The-Go, a book, or a podcast's downloaded episodes. Each goes to the
 * watch as one list, named for what it is, and follows it.
 */
sealed class WatchPick {
    data class Smart(val playlist: SmartPlaylist) : WatchPick()
    data class Mix(val mix: DailyMix) : WatchPick()
    data object OnTheGo : WatchPick()
    data class Playlist(val id: String) : WatchPick()
    data class Album(val key: AlbumKey) : WatchPick()
    data class Song(val id: String) : WatchPick()
    data class Audiobook(val key: BookKey) : WatchPick()
    data class Podcast(val feed: String) : WatchPick()
}

/** Adds the pick at the end, or takes it off when it is already on. */
fun toggled(pick: WatchPick, picks: List<WatchPick>): List<WatchPick> =
    if (pick in picks) picks.filter { it != pick } else picks + pick

/** How much goes on the watch: as much as the player it looks like held. */
const val watchSongLimit = 500
const val watchByteBudget = 2_000_000_000L

/** One list on the watch: its name, and its songs, episodes or book parts in order. */
data class WatchList(val title: String, val tracks: List<Track>)

/**
 * What of the chosen lists goes to the watch: each list in the order it was put on, its tracks
 * in their order and each once, only tracks that are files on the phone ([bytes] gives a track's
 * size, or null when it is not a file there). A file in two lists is sent and counted once. A
 * track that would take the watch past [budget] bytes or [limit] files is passed over and the
 * smaller ones after it still go, as iTunes' Autofill did. A list left with nothing is not sent.
 */
fun watchLists(lists: List<WatchList>, bytes: (Track) -> Long?, budget: Long = watchByteBudget, limit: Int = watchSongLimit): List<WatchList> {
    val sent = mutableSetOf<String>()
    var used = 0L
    val result = mutableListOf<WatchList>()
    for (list in lists) {
        val kept = mutableListOf<Track>()
        val inList = mutableSetOf<String>()
        for (track in list.tracks) {
            if (!track.available || track.id.rawValue in inList) continue
            val size = bytes(track) ?: continue
            if (size < 0) continue
            if (track.id.rawValue !in sent) {
                if (sent.size >= limit || used + size > budget) continue
                sent += track.id.rawValue
                used += size
            }
            inList += track.id.rawValue
            kept += track
        }
        if (kept.isNotEmpty()) result += WatchList(list.title, kept)
    }
    return result
}

/**
 * Where a long track on the watch starts again: a book's part or an episode goes on from where
 * it was left, unless it was left in its last half minute, which counts as heard. Songs, under
 * ten minutes, always start from the beginning.
 */
fun watchResume(saved: Double?, duration: Double): Double {
    if (saved == null || duration < 600 || saved <= 0 || saved >= duration - 30) return 0.0
    return saved
}

/**
 * What brings the watch to the songs wanted: the ones to send, in the order wanted, that it has
 * not got and that are not already on their way, and the ones it has that are no longer wanted,
 * in a fixed order.
 */
data class WatchSyncPlan(val send: List<String>, val remove: List<String>)

fun watchSyncPlan(wanted: List<String>, onWatch: Set<String>, sending: Set<String>): WatchSyncPlan {
    val send = mutableListOf<String>()
    val listed = mutableSetOf<String>()
    for (id in wanted) {
        if (listed.add(id) && id !in onWatch && id !in sending) send += id
    }
    // Sorted by UTF-16 code units, as Swift's sorted() on these ASCII ids is.
    val remove = (onWatch - listed).sorted()
    return WatchSyncPlan(send, remove)
}

/**
 * What the button on the top edge says: the song and who it is by, as the player it looks like
 * did. A song with no artist is said by its title alone. With nothing to play, it says how to put
 * songs on.
 */
fun spokenTitle(track: Track?): String {
    if (track == null) return "No songs. On your iPhone, choose them in Settings, Advanced, Apple Watch."
    val artist = track.artist.trim()
    if (artist.isEmpty() || artist == "Unknown artist") return track.title
    return "${track.title}, by $artist"
}
