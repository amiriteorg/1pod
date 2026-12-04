package app.onepod.core

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.SerialName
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

// MARK: Moods

/**
 * A mood a mix can be drawn for. It is read from the genre names alone, through a fixed table:
 * nothing is sent anywhere, and nothing more is read from the files. The constant names are
 * Swift's raw values.
 */
@Serializable
enum class Mood(val title: String) {
    chill("Chill"),
    energy("Energy"),
    feelGood("Feel Good"),
    focus("Focus"),
}

/**
 * Genre words and the moods they stand for.
 *
 * A genre's name is read as words, in any case and without accents; anything that is not a letter
 * or a digit stands between words, so "Hip-Hop", "R&B" and "Lo-Fi" read as "hip hop", "r b" and
 * "lo fi". Only whole words match: "Classic Rock" is not "classical", and "Popcorn" is not "pop".
 * Where several words make one entry, the longest entry that fits is taken, so post-rock is Focus
 * and not also Energy, and lo-fi hip hop is not Energy. A genre whose words name nothing here is in
 * no mood; one that names several is in each of them.
 */
private val moodTable: List<Pair<String, List<Mood>>> = run {
    val chill = Mood.chill
    val energy = Mood.energy
    val feelGood = Mood.feelGood
    val focus = Mood.focus
    listOf(
        // Chill: slow, soft, in the background.
        "ambient" to listOf(chill, focus), "chill" to listOf(chill), "chillout" to listOf(chill), "chill out" to listOf(chill),
        "chillwave" to listOf(chill), "chillhop" to listOf(chill, focus), "lo fi" to listOf(chill, focus), "lofi" to listOf(chill, focus),
        "lo fi hip hop" to listOf(chill, focus), "lofi hip hop" to listOf(chill, focus), "downtempo" to listOf(chill),
        "trip hop" to listOf(chill), "lounge" to listOf(chill), "new age" to listOf(chill), "easy listening" to listOf(chill),
        "acoustic" to listOf(chill), "bossa nova" to listOf(chill), "jazz" to listOf(chill), "folk" to listOf(chill), "sleep" to listOf(chill),
        "meditation" to listOf(chill), "relaxation" to listOf(chill), "soft rock" to listOf(chill, feelGood),
        "dream pop" to listOf(chill, feelGood), "deep house" to listOf(chill, energy),
        // Energy: loud, fast, made to move to.
        "rock" to listOf(energy), "metal" to listOf(energy), "metalcore" to listOf(energy), "punk" to listOf(energy), "hardcore" to listOf(energy),
        "grunge" to listOf(energy), "edm" to listOf(energy), "dance" to listOf(energy), "techno" to listOf(energy), "house" to listOf(energy),
        "trance" to listOf(energy), "drum and bass" to listOf(energy), "drum n bass" to listOf(energy), "drum bass" to listOf(energy),
        "dnb" to listOf(energy), "dubstep" to listOf(energy), "jungle" to listOf(energy), "breakbeat" to listOf(energy), "big beat" to listOf(energy),
        "hip hop" to listOf(energy), "hiphop" to listOf(energy), "rap" to listOf(energy), "trap" to listOf(energy), "grime" to listOf(energy),
        "drill" to listOf(energy), "electro" to listOf(energy), "hardstyle" to listOf(energy), "industrial" to listOf(energy), "workout" to listOf(energy),
        // Feel Good: bright, warm, to sing along to.
        "pop" to listOf(feelGood), "synthpop" to listOf(feelGood), "electropop" to listOf(feelGood), "kpop" to listOf(feelGood), "jpop" to listOf(feelGood),
        "disco" to listOf(feelGood), "funk" to listOf(feelGood), "soul" to listOf(feelGood), "motown" to listOf(feelGood), "gospel" to listOf(feelGood),
        "r b" to listOf(feelGood), "rnb" to listOf(feelGood), "rhythm and blues" to listOf(feelGood), "rhythm blues" to listOf(feelGood),
        "reggae" to listOf(feelGood), "ska" to listOf(feelGood), "dancehall" to listOf(feelGood), "reggaeton" to listOf(feelGood),
        "latin" to listOf(feelGood), "latina" to listOf(feelGood), "latino" to listOf(feelGood), "salsa" to listOf(feelGood), "samba" to listOf(feelGood),
        "afrobeat" to listOf(feelGood), "afrobeats" to listOf(feelGood), "swing" to listOf(feelGood), "country" to listOf(feelGood),
        // Focus: few or no words, steady.
        "classical" to listOf(focus), "neoclassical" to listOf(focus), "baroque" to listOf(focus), "orchestral" to listOf(focus),
        "chamber music" to listOf(focus), "instrumental" to listOf(focus), "piano" to listOf(focus), "soundtrack" to listOf(focus),
        "score" to listOf(focus), "post rock" to listOf(focus), "postrock" to listOf(focus), "study" to listOf(focus),
    )
}

private val moodsByWords: Map<String, List<Mood>> = LinkedHashMap<String, List<Mood>>().also { map -> for ((words, moods) in moodTable) map.putIfAbsent(words, moods) }
private val longestMoodEntry: Int = moodTable.maxOfOrNull { it.first.split(' ').size } ?: 1
private val notALetterOrDigit = Regex("[^\\p{L}\\p{N}]+")

/** The words of a genre's name, folded: lower case, without accents, split at anything that is not a letter or a digit. */
internal fun genreWords(genre: String): List<String> = folded(genre).split(notALetterOrDigit).filter { it.isNotEmpty() }

/** Swift's `moods(ofGenre:)`: the moods a genre belongs to, in the order of `Mood`. See `moodTable`. */
fun moodsOfGenre(genre: String): List<Mood> {
    val words = genreWords(genre)
    val found = HashSet<Mood>()
    var at = 0
    while (at < words.size) {
        var taken = 1
        for (length in minOf(longestMoodEntry, words.size - at) downTo 1) {
            val moods = moodsByWords[words.subList(at, at + length).joinToString(" ")]
            if (moods != null) {
                found += moods
                taken = length
                break
            }
        }
        at += taken
    }
    return Mood.entries.filter { it in found }
}

// MARK: Genre and mood mixes

/**
 * A mix 1Pod draws by itself each day, from the songs of one genre or of one mood. It leans toward
 * songs not heard lately and keeps one artist from playing twice in a row, as Today's Mix does,
 * and it is kept for the day as Today's Mix is.
 */
@Serializable
sealed interface DailyMix {
    /** The genre as the Genres page spells it. */
    @Serializable @SerialName("byGenre")
    data class ByGenre(val name: String) : DailyMix

    @Serializable @SerialName("byMood")
    data class ByMood(val mood: Mood) : DailyMix

    /** "Rock Mix", "Feel Good Mix". */
    val title: String
        get() = when (this) {
            is ByGenre -> "$name Mix"
            is ByMood -> "${mood.title} Mix"
        }

    /** What its list is kept under for the day. A genre is the same genre in any case, as on the Genres page. */
    val key: String
        get() = when (this) {
            is ByGenre -> "genre/${name.lowercase()}"
            is ByMood -> "mood/${mood.name}"
        }

    companion object {
        /** A mix is made from at least this many playable songs, and holds at most this many. */
        const val least = 10
        const val length = 25

        /** Only the genres with the most songs get a mix. */
        const val mostGenres = 8
    }
}

/** A mix and its songs. */
data class MixList(val mix: DailyMix, val tracks: List<Track>)

/**
 * A number of its own for each mix, so mixes drawn on the same day differ, and the same on every
 * phone: FNV-1a over the key's UTF-8 bytes, in 64-bit wrapping arithmetic as Swift's UInt64.
 */
internal fun mixSalt(key: String): Long {
    var hash = 0xCBF2_9CE4_8422_2325uL.toLong()
    for (byte in key.toByteArray(Charsets.UTF_8)) hash = (hash xor (byte.toLong() and 0xFF)) * 0x0000_0100_0000_01B3L
    return hash
}

/** The songs each mix is drawn from. They change only when the library does, so they are kept apart from what the history changes. */
internal class MixPools(tracks: List<Track>) {
    /** The tracks that can play, in the order they were added, and each by its id. */
    val playable: List<Track> = tracks.filter { it.available }
    val library: Map<String, Track> = HashMap<String, Track>(playable.size * 2).also { map -> for (track in playable) map.putIfAbsent(track.id.rawValue, track) }

    /** The genres with at least ten playable songs, the eight with the most, A to Z. */
    val genres: List<MixList>

    /** Each mood with at least ten playable songs, in the order of `Mood`. */
    val moods: List<MixList>

    init {
        // The index the Genres page uses, so genres are spelled and grouped as it shows them.
        val index = LibraryIndex.of(tracks)
        class Counted(val place: Int, val name: String, val songs: List<Track>)
        val counted = index.genres.mapIndexedNotNull { place, name ->
            val songs = index.songsInGenre(name).filter { it.available }
            if (songs.size >= DailyMix.least) Counted(place, name, songs) else null
        }
        val biggest = counted.sortedWith { lhs, rhs ->
            if (lhs.songs.size != rhs.songs.size) rhs.songs.size.compareTo(lhs.songs.size) else lhs.place.compareTo(rhs.place)
        }.take(DailyMix.mostGenres)
        genres = biggest.sortedBy { it.place }.map { MixList(DailyMix.ByGenre(it.name), it.songs) }

        val known = HashMap<String, List<Mood>>()
        val pools = LinkedHashMap<Mood, MutableList<Track>>()
        for (track in playable) {
            if (track.genre.isEmpty()) continue
            val found = known.getOrPut(track.genre) { moodsOfGenre(track.genre) }
            for (mood in found) pools.getOrPut(mood) { mutableListOf() } += track
        }
        moods = Mood.entries.mapNotNull { mood ->
            val songs = pools[mood]
            if (songs != null && songs.size >= DailyMix.least) MixList(DailyMix.ByMood(mood), songs.toList()) else null
        }
    }
}

// MARK: The playlists 1Pod makes

/** The lists the Playlists page shows that 1Pod makes by itself. */
data class MadePlaylists(
    /** Every smart playlist's songs. Today's Mix is the one kept for the day. */
    val smart: Map<SmartPlaylist, List<Track>> = emptyMap(),
    /** The genre mixes, A to Z by genre, and the mood mixes. Mixes with nothing in them are left off. */
    val genreMixes: List<MixList> = emptyList(),
    val moodMixes: List<MixList> = emptyList(),
) {
    fun tracks(kind: SmartPlaylist): List<Track> = smart[kind] ?: emptyList()

    /** A mix's songs, or none when it is not made today. */
    fun tracks(mix: DailyMix): List<Track> =
        (genreMixes.firstOrNull { it.mix == mix } ?: moodMixes.firstOrNull { it.mix == mix })?.tracks ?: emptyList()
}

/**
 * Today's Mix and the genre and mood mixes as kept for the day, and the other smart playlists as
 * the history has them now, with the kept mixes after them.
 *
 * `scope` keeps the lists of one collection apart from another's, so a mix drawn from the demo
 * songs does not stand in for the listener's own.
 */
fun madePlaylists(tracks: List<Track>, history: PlayHistory, day: Long, scope: String = "", kept: DailyMixes): Pair<MadePlaylists, DailyMixes> =
    madePlaylists(MixPools(tracks), history, day, scope, kept)

internal fun madePlaylists(pools: MixPools, history: PlayHistory, day: Long, scope: String, kept: DailyMixes): Pair<MadePlaylists, DailyMixes> {
    val playable = pools.playable
    val library = pools.library
    val records = playable.map { history[it.id.rawValue] ?: PlayRecord() }
    val smart = LinkedHashMap<SmartPlaylist, List<Track>>()
    for (kind in SmartPlaylist.entries) {
        if (kind != SmartPlaylist.todaysMix) smart[kind] = smartPlaylist(kind, playable, records, day)
    }
    var mixes = kept
    val (today, afterToday) = mixes.list(keptKey(SmartPlaylist.todaysMix.name, scope), day, library) {
        weightedDraw(playable, history, day, limit = SmartPlaylist.todaysMix.cap)
    }
    smart[SmartPlaylist.todaysMix] = today
    mixes = afterToday
    val genreMixes = ArrayList<MixList>()
    val moodMixes = ArrayList<MixList>()
    for (pool in pools.genres + pools.moods) {
        val key = pool.mix.key
        val (songs, after) = mixes.list(keptKey(key, scope), day, library) {
            weightedDraw(pool.tracks, history, day, salt = mixSalt(key), limit = DailyMix.length)
        }
        mixes = after
        if (songs.isEmpty()) continue
        if (pool.mix is DailyMix.ByGenre) genreMixes += MixList(pool.mix, songs) else moodMixes += MixList(pool.mix, songs)
    }
    return Pair(MadePlaylists(smart, genreMixes, moodMixes), mixes)
}

private fun keptKey(key: String, scope: String): String = if (scope.isEmpty()) key else "$scope/$key"

/**
 * The made playlists, built once and kept while the day, the library and the history stay the
 * same. The Playlists page is drawn again at every turn of the wheel, and building them sorts and
 * draws from the whole library. The songs each mix is drawn from are kept apart, while the library
 * stays the same, so a play builds only what the history changes.
 *
 * The tracks are kept as a copy, as `LibraryIndex.of` keeps them, and compared one by one, which
 * costs an identity check each for the same tracks. The history is a value the app replaces at
 * each change, never changes in place, so the same history is the same map.
 */
class MadePlaylistsCache {
    private class Built(
        val tracks: List<Track>,
        val history: PlayHistory,
        val copies: Map<TrackID, TrackID>,
        val day: Long,
        val scope: String,
        val value: MadePlaylists,
    )

    private var pools: Pair<List<Track>, MixPools>? = null
    private var built: Built? = null

    /**
     * Swift's `playlists(…, kept: &kept)`: the playlists, and the kept mixes after them. `copies` is
     * `SongCopies.listedAs` for the list the tracks were made from: what was played and rated on a
     * copy the menus leave out counts for the copy in `tracks`. The history is kept as it is given,
     * so a play on a copy makes the lists again.
     */
    @Synchronized
    fun playlists(
        tracks: List<Track>,
        history: PlayHistory,
        day: Long,
        scope: String = "",
        kept: DailyMixes,
        copies: Map<TrackID, TrackID> = emptyMap(),
    ): Pair<MadePlaylists, DailyMixes> {
        built?.let {
            if (it.day == day && it.scope == scope && (it.history === history || it.history == history) &&
                (it.copies === copies || it.copies == copies) && it.tracks == tracks
            ) {
                return Pair(it.value, kept)
            }
        }
        val known = pools
        val pool = if (known != null && known.first == tracks) known.second else MixPools(tracks).also { pools = Pair(tracks.toList(), it) }
        val counted = if (copies.isEmpty()) history else countingCopies(history, copies)
        val (value, after) = madePlaylists(pool, counted, day, scope, kept)
        built = Built(tracks.toList(), history, copies, day, scope, value)
        return Pair(value, after)
    }
}

// MARK: The Playlists page

/** A row of the Playlists page. The app turns each into a line and the page it opens. */
sealed interface PlaylistsRow {
    data object OnTheGo : PlaylistsRow

    /** The listener's playlist at this place in their list. */
    data class Own(val place: Int) : PlaylistsRow

    data class Smart(val kind: SmartPlaylist) : PlaylistsRow

    data object GenreMixes : PlaylistsRow

    data object MoodMixes : PlaylistsRow

    /** The phone library's playlist at this place in its list. */
    data class Media(val place: Int) : PlaylistsRow
}

/**
 * The Playlists page, top to bottom: On-The-Go, the listener's own playlists, Today's Mix, Genre
 * Mixes, Mood Mixes, the other smart playlists, then the phone library's playlists. Smart
 * playlists and mixes with nothing in them are left off.
 */
fun playlistsRows(own: Int, made: MadePlaylists, media: Int): List<PlaylistsRow> {
    val rows = mutableListOf<PlaylistsRow>(PlaylistsRow.OnTheGo)
    for (place in 0 until maxOf(0, own)) rows += PlaylistsRow.Own(place)
    if (made.tracks(SmartPlaylist.todaysMix).isNotEmpty()) rows += PlaylistsRow.Smart(SmartPlaylist.todaysMix)
    if (made.genreMixes.isNotEmpty()) rows += PlaylistsRow.GenreMixes
    if (made.moodMixes.isNotEmpty()) rows += PlaylistsRow.MoodMixes
    for (kind in SmartPlaylist.entries) {
        if (kind != SmartPlaylist.todaysMix && made.tracks(kind).isNotEmpty()) rows += PlaylistsRow.Smart(kind)
    }
    for (place in 0 until maxOf(0, media)) rows += PlaylistsRow.Media(place)
    return rows
}
