package app.onepod.core

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Ported from Native/OnePodCore/Sources/OnePodCore/Mixes.swift. Swift's `inout DailyMixes` is a
// value handed back here: each call answers the kept mixes as they are after it.

// MARK: Days

/**
 * Days since 1970, counted from midnight where the listener is. A daily mix changes at local
 * midnight: at 23:59 it is still today's, at 00:00 it is the next day's. The offset is the one in
 * force at that moment, so a change to or from summer time moves midnight with the clock.
 */
fun localDay(atMillis: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate().toEpochDay()

// MARK: Kept daily mixes

/** The saved form. Both keys must be there, as Swift's decoder asks. */
@Serializable
private class SavedMixes(val day: Long, val lists: Map<String, List<String>>)

/** Unknown keys are passed over, as Swift's decoder does; nothing missing is filled in. */
private val mixesJson = Json { ignoreUnknownKeys = true }

/**
 * The daily mixes as they were first drawn today, so that each one is the same list all day,
 * whatever is played. The draw leans away from what was heard lately, so drawing again after a
 * play would give another list.
 *
 * The app keeps this in a small JSON file. A file that is missing or cannot be read keeps
 * nothing, and the mixes are drawn again.
 */
data class DailyMixes(
    /** The day the lists are for, as `localDay` counts it. */
    val day: Long = Long.MIN_VALUE,
    /** Song ids in the order they play, by the key of the mix. */
    val lists: Map<String, List<String>> = emptyMap(),
) {
    fun encoded(): String = mixesJson.encodeToString(SavedMixes.serializer(), SavedMixes(day, lists.toSortedMap()))

    /**
     * Swift's mutating `list`: the list kept under `key` for `day`, without the songs that are no
     * longer in `library`, and the kept mixes after it. The first time a key is asked about on a
     * day, `draw` makes the list and it is kept. An empty draw is not kept, so a library that gains
     * its first songs gets its mix the same day, and a kept list none of whose songs are left is
     * drawn again. A new day forgets every list.
     */
    fun list(key: String, day: Long, library: Map<String, Track>, draw: () -> List<Track>): Pair<List<Track>, DailyMixes> {
        val lists = if (this.day == day) lists else emptyMap()
        lists[key]?.let { ids ->
            val left = ids.mapNotNull { library[it] }
            if (left.isNotEmpty()) return Pair(left, DailyMixes(day, lists))
        }
        val drawn = draw()
        val kept = if (drawn.isEmpty()) lists - key else lists + (key to drawn.map { it.id.rawValue })
        return Pair(drawn, DailyMixes(day, kept))
    }

    companion object {
        /** What a saved file holds. Missing or damaged, it holds nothing. */
        fun read(text: String?): DailyMixes {
            if (text == null) return DailyMixes()
            val saved = try {
                mixesJson.decodeFromString(SavedMixes.serializer(), text)
            } catch (_: Exception) {
                return DailyMixes()
            }
            return DailyMixes(saved.day, saved.lists)
        }
    }
}

// MARK: The playlists 1Pod makes

/** The lists the Playlists page shows that 1Pod makes by itself. */
data class MadePlaylists(
    /** Every smart playlist's songs. Today's Mix is the one kept for the day. */
    val smart: Map<SmartPlaylist, List<Track>> = emptyMap(),
) {
    fun tracks(kind: SmartPlaylist): List<Track> = smart[kind] ?: emptyList()
}

/**
 * Today's Mix kept for the day, and the other smart playlists as the history has them now, with
 * the kept mixes after them.
 *
 * `scope` keeps the lists of one collection apart from another's, so a mix drawn from the demo
 * songs does not stand in for the listener's own.
 */
fun madePlaylists(tracks: List<Track>, history: PlayHistory, day: Long, scope: String = "", kept: DailyMixes): Pair<MadePlaylists, DailyMixes> {
    val playable = tracks.filter { it.available }
    val library = HashMap<String, Track>(playable.size * 2)
    for (track in playable) library.putIfAbsent(track.id.rawValue, track)
    val smart = LinkedHashMap<SmartPlaylist, List<Track>>()
    for (kind in SmartPlaylist.entries) {
        if (kind != SmartPlaylist.todaysMix) smart[kind] = smartPlaylist(kind, playable, history, day)
    }
    val (mix, after) = kept.list(keptKey(SmartPlaylist.todaysMix.name, scope), day, library) {
        smartPlaylist(SmartPlaylist.todaysMix, playable, history, day)
    }
    smart[SmartPlaylist.todaysMix] = mix
    return Pair(MadePlaylists(smart), after)
}

private fun keptKey(key: String, scope: String): String = if (scope.isEmpty()) key else "$scope/$key"

/**
 * The made playlists, built once and kept while the day, the library and the history stay the
 * same. The Playlists page is drawn again at every turn of the wheel, and building them sorts and
 * draws from the whole library.
 *
 * The tracks are kept as a copy, as `LibraryIndex.of` keeps them, and compared one by one, which
 * costs an identity check each for the same tracks. The history is a value the app replaces at
 * each change, never changes in place, so the same history is the same map.
 */
class MadePlaylistsCache {
    private class Built(val tracks: List<Track>, val history: PlayHistory, val day: Long, val scope: String, val value: MadePlaylists)

    private var built: Built? = null

    /** Swift's `playlists(…, kept: &kept)`: the playlists, and the kept mixes after them. */
    @Synchronized
    fun playlists(tracks: List<Track>, history: PlayHistory, day: Long, scope: String = "", kept: DailyMixes): Pair<MadePlaylists, DailyMixes> {
        built?.let { if (it.day == day && it.scope == scope && (it.history === history || it.history == history) && it.tracks == tracks) return Pair(it.value, kept) }
        val (value, after) = madePlaylists(tracks, history, day, scope, kept)
        built = Built(tracks.toList(), history, day, scope, value)
        return Pair(value, after)
    }
}
