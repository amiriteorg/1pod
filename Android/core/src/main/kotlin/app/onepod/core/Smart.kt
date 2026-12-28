package app.onepod.core

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Ported from Native/OnePodCore/Sources/OnePodCore/Smart.swift.

// MARK: Song index

/**
 * Every track's words, folded once, so a query can be answered while the wheel is still turning.
 *
 * A query matches a track when each of its words is found somewhere in the track. Where it is
 * found decides the order: the start of the title first, then a word in the title, the artist,
 * the album, the folder. A word of four letters or more may be one letter off.
 */
class SongIndex(tracks: List<Track>) {
    private class Entry(
        val track: Track,
        val title: CharacterView,
        val titleWords: List<CharacterView>,
        val artistWords: List<CharacterView>,
        val albumWords: List<CharacterView>,
        val folderWords: List<CharacterView>,
    )

    private class Scored(val score: Int, val order: Int, val track: Track)

    private val entries: List<Entry> = tracks.filter { it.available }.map { track ->
        val titleWords = words(track.title)
        Entry(
            track = track,
            title = CharacterView.canonical(titleWords.joinToString(" ")),
            titleWords = titleWords.map { CharacterView.canonical(it) },
            artistWords = (words(track.artist) + words(track.albumArtist)).map { CharacterView.canonical(it) },
            albumWords = words(track.album).map { CharacterView.canonical(it) },
            folderWords = words(track.folder).map { CharacterView.canonical(it) },
        )
    }

    val count: Int get() = entries.size

    fun search(query: String, limit: Int = 60): List<Track> {
        val raw = words(query)
        if (raw.isEmpty()) return emptyList()
        val wanted = raw.map { CharacterView.canonical(it) }
        val whole = CharacterView.canonical(raw.joinToString(" "))
        val scored = ArrayList<Scored>()
        for ((order, entry) in entries.withIndex()) {
            var total = if (entry.title.hasPrefix(whole)) 60 else 0
            var missed = false
            for (word in wanted) {
                val score = score(word, entry)
                if (score == 0) {
                    missed = true
                    break
                }
                total += score
            }
            if (!missed) scored.add(Scored(total, order, entry.track))
        }
        scored.sortWith { a, b -> if (a.score != b.score) b.score.compareTo(a.score) else a.order.compareTo(b.order) }
        return scored.take(maxOf(0, limit)).map { it.track }
    }

    companion object {
        private fun score(word: CharacterView, entry: Entry): Int {
            var best = 0
            best = maxOf(best, match(word, entry.titleWords, prefix = 80, inside = 50, near = 24))
            best = maxOf(best, match(word, entry.artistWords, prefix = 60, inside = 35, near = 20))
            best = maxOf(best, match(word, entry.albumWords, prefix = 45, inside = 25, near = 16))
            best = maxOf(best, match(word, entry.folderWords, prefix = 15, inside = 10, near = 0))
            return best
        }

        private fun match(word: CharacterView, words: List<CharacterView>, prefix: Int, inside: Int, near: Int): Int {
            var best = 0
            for (candidate in words) {
                if (candidate.hasPrefix(word)) {
                    return if (candidate.count == word.count) prefix + 10 else prefix
                }
                if (candidate.contains(word)) {
                    best = maxOf(best, inside)
                } else if (near > 0 && word.count >= 4 && charactersOneEditApart(word, candidate, limit = word.count + 1)) {
                    best = maxOf(best, near)
                }
            }
            return best
        }

        /**
         * Lowercased, accents removed, split on anything that is not a letter or a digit.
         *
         * The words are what Foundation's folding gives, character for character, so the ones that
         * are sent in a search address are the iPhone's. Compare them with `canonicalForm`, as
         * Swift compares strings: a word typed with a combining accent and one typed without are
         * the same word.
         */
        internal fun words(text: String): List<String> {
            val folded = searchFolded(text)
            val out = ArrayList<String>()
            val view = CharacterView.of(folded)
            var from = -1
            for (index in 0 until view.count) {
                val start = view.start(index)
                if (isWordCharacter(folded.codePointAt(start))) {
                    if (from < 0) from = start
                } else if (from >= 0) {
                    out.add(folded.substring(from, start))
                    from = -1
                }
            }
            if (from >= 0) out.add(folded.substring(from))
            return out
        }

        /** True when one insertion, deletion or substitution turns `a` into `b`. */
        internal fun oneEditApart(a: String, b: String): Boolean =
            charactersOneEditApart(CharacterView.canonical(a), CharacterView.canonical(b), limit = Int.MAX_VALUE)
    }
}

/** `SongIndex.oneEditApart` against the first `limit` characters of `b`, which is what the index asks. */
private fun charactersOneEditApart(a: CharacterView, b: CharacterView, limit: Int): Boolean {
    val xn = a.count
    val yn = minOf(b.count, limit)
    if (kotlin.math.abs(xn - yn) > 1) return false
    var i = 0
    var j = 0
    var edits = 0
    while (i < xn && j < yn) {
        if (a.sameCharacter(i, b, j)) {
            i += 1
            j += 1
            continue
        }
        edits += 1
        if (edits > 1) return false
        if (xn > yn) {
            i += 1
        } else if (xn < yn) {
            j += 1
        } else {
            i += 1
            j += 1
        }
    }
    return edits + (xn - i) + (yn - j) <= 1
}

// MARK: Smart playlists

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
    forgottenFavorites(50, "Forgotten Favorites"),
}

/** Stars, play count and when a track was last heard. */
@Serializable(with = PlayRecordSerializer::class)
data class PlayRecord(
    val plays: Int = 0,
    val lastPlayedMillis: Long = 0,
    /** Stars, 0 to 5. Zero is unrated. */
    val rating: Int = 0,
)

@Serializable
private class PlayRecordSurrogate(val plays: Int = 0, val lastPlayedMillis: Long = 0, val rating: Int = 0)

/** Reads a record as Swift's decoder does: a missing key is 0, and stars outside 0 to 5 are clamped. */
object PlayRecordSerializer : KSerializer<PlayRecord> {
    override val descriptor: SerialDescriptor = PlayRecordSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: PlayRecord) =
        encoder.encodeSerializableValue(PlayRecordSurrogate.serializer(), PlayRecordSurrogate(value.plays, value.lastPlayedMillis, value.rating))

    override fun deserialize(decoder: Decoder): PlayRecord {
        val saved = decoder.decodeSerializableValue(PlayRecordSurrogate.serializer())
        return PlayRecord(saved.plays, saved.lastPlayedMillis, minOf(5, maxOf(0, saved.rating)))
    }
}

/** Listening history, keyed by track id. */
typealias PlayHistory = Map<String, PlayRecord>

/**
 * One copy of a song is about to go. What was played and rated on it goes to the copy that stays.
 * Returns the new history.
 */
fun handOver(history: PlayHistory, from: TrackID, to: TrackID): PlayHistory {
    if (from == to) return history
    val past = history[from.rawValue] ?: return history
    val held = history[to.rawValue] ?: PlayRecord()
    val plays = held.plays.toLong() + past.plays
    val record = PlayRecord(
        plays = if (plays > Int.MAX_VALUE) Int.MAX_VALUE else plays.toInt(),
        lastPlayedMillis = maxOf(held.lastPlayedMillis, past.lastPlayedMillis),
        rating = maxOf(held.rating, past.rating),
    )
    return history - from.rawValue + (to.rawValue to record)
}

/** Sets a track's stars, clamped to 0 through 5. Returns the new history and what was stored. */
fun setRating(history: PlayHistory, track: TrackID, stars: Int): Pair<PlayHistory, Int> {
    val clamped = minOf(5, maxOf(0, stars))
    val record = history[track.rawValue] ?: PlayRecord()
    return Pair(history + (track.rawValue to record.copy(rating = clamped)), clamped)
}

/**
 * The history as the lists count it: what was played and rated on a copy the music menus leave
 * out counts for the copy they list (`SongCopies.listedAs`). Plays are added, the latest play is
 * kept, and the most stars. The copies' own records stay as they are. When no copy has a record,
 * the history comes back as it was.
 */
fun countingCopies(history: PlayHistory, listedAs: Map<TrackID, TrackID>): PlayHistory {
    var counted: MutableMap<String, PlayRecord>? = null
    for ((copy, listed) in listedAs) {
        val record = history[copy.rawValue] ?: continue
        val into = counted ?: history.toMutableMap().also { counted = it }
        val held = into[listed.rawValue] ?: PlayRecord()
        val plays = held.plays.toLong() + record.plays
        into[listed.rawValue] = PlayRecord(
            plays = if (plays > Int.MAX_VALUE) Int.MAX_VALUE else plays.toInt(),
            lastPlayedMillis = maxOf(held.lastPlayedMillis, record.lastPlayedMillis),
            rating = maxOf(held.rating, record.rating),
        )
    }
    return counted ?: history
}

/** Counts one listen. A track counts once it has been heard to the end or for half its length. */
fun recordPlay(history: PlayHistory, track: TrackID, atMillis: Long): PlayHistory {
    val record = history[track.rawValue] ?: PlayRecord()
    return history + (track.rawValue to record.copy(plays = record.plays + 1, lastPlayedMillis = maxOf(record.lastPlayedMillis, atMillis)))
}

/**
 * The tracks in a smart playlist. `tracks` is in the order it was added, oldest first.
 * `day` is days since 1970, counted from local midnight: see `localDay`. A Long, as Swift's Int
 * is 64 bits. Today's Mix drawn here follows the history, so it changes after a play. The
 * Playlists page shows it as `madePlaylists` keeps it, the same all day and different tomorrow.
 */
fun smartPlaylist(kind: SmartPlaylist, tracks: List<Track>, history: PlayHistory, day: Long, limit: Int? = null): List<Track> {
    val playable = tracks.filter { it.available }
    if (kind == SmartPlaylist.todaysMix) return weightedDraw(playable, history, day, limit = minOf(limit ?: kind.cap, 25))
    return smartPlaylist(kind, playable, playable.map { history[it.id.rawValue] ?: PlayRecord() }, day, limit)
}

/**
 * A smart playlist from the tracks that can play and each one's record, in the same order. The
 * records are looked up once, so the Playlists page makes every list from one pass over the
 * history. Today's Mix is a draw from the history and is not made here.
 */
internal fun smartPlaylist(kind: SmartPlaylist, playable: List<Track>, records: List<PlayRecord>, day: Long, limit: Int? = null): List<Track> {
    val cap = limit ?: kind.cap
    val result: List<Track> = when (kind) {
        SmartPlaylist.recentlyAdded -> playable.reversed()
        SmartPlaylist.mostPlayed -> playable.indices.filter { records[it].plays > 0 }.sortedWith { lhs, rhs ->
            val a = records[lhs]
            val b = records[rhs]
            when {
                a.plays != b.plays -> b.plays.compareTo(a.plays)
                a.lastPlayedMillis != b.lastPlayedMillis -> b.lastPlayedMillis.compareTo(a.lastPlayedMillis)
                else -> lhs.compareTo(rhs)
            }
        }.map { playable[it] }
        SmartPlaylist.recentlyPlayed -> playable.indices.filter { records[it].lastPlayedMillis > 0 }.sortedWith { lhs, rhs ->
            val a = records[lhs].lastPlayedMillis
            val b = records[rhs].lastPlayedMillis
            if (a != b) b.compareTo(a) else lhs.compareTo(rhs)
        }.map { playable[it] }
        SmartPlaylist.unplayed -> playable.indices.filter { records[it].plays == 0 }.map { playable[it] }
        SmartPlaylist.lossless -> {
            val lossless = setOf(AudioFormat.flac, AudioFormat.wav, AudioFormat.aiff, AudioFormat.aif, AudioFormat.alac)
            playable.filter { it.format in lossless }
        }
        SmartPlaylist.topRated -> playable.indices.filter { records[it].rating >= 4 }.sortedWith { lhs, rhs ->
            val a = records[lhs]
            val b = records[rhs]
            when {
                a.rating != b.rating -> b.rating.compareTo(a.rating)
                a.plays != b.plays -> b.plays.compareTo(a.plays)
                else -> lhs.compareTo(rhs)
            }
        }.map { playable[it] }
        SmartPlaylist.forgottenFavorites -> {
            // Played three times or more, or given four stars or more, and not heard in the sixty
            // days before today began. Most played first, then more stars, then the one heard longest ago.
            val cutoff = (day.toDouble() - 60) * 86_400_000
            playable.indices.filter {
                val played = records[it]
                (played.plays >= 3 || played.rating >= 4) && played.lastPlayedMillis.toDouble() < cutoff
            }.sortedWith { lhs, rhs ->
                val a = records[lhs]
                val b = records[rhs]
                when {
                    a.plays != b.plays -> b.plays.compareTo(a.plays)
                    a.rating != b.rating -> b.rating.compareTo(a.rating)
                    a.lastPlayedMillis != b.lastPlayedMillis -> a.lastPlayedMillis.compareTo(b.lastPlayedMillis)
                    else -> lhs.compareTo(rhs)
                }
            }.map { playable[it] }
        }
        SmartPlaylist.todaysMix -> return emptyList()
    }
    return result.take(maxOf(0, cap))
}

private class MixKey(val key: Double, val offset: Int, val track: Track)

/**
 * A weighted draw that leans toward what has not been heard lately, then spaced so one
 * artist does not play twice in a row where that can be avoided.
 *
 * The draw follows the history, so it is a different list after a play. A mix that must hold
 * for the day is drawn once and kept: see `DailyMixes`. `salt` gives each mix a draw of its
 * own on the same day; Today's Mix uses none.
 *
 * The draw is the iPhone's, bit for bit: the same seed, the same generator in 64-bit wrapping
 * arithmetic, the same doubles. Only `pow` comes from another maths library, whose last bit can
 * differ; that changes the order only if two keys are within one unit in the last place.
 */
internal fun weightedDraw(tracks: List<Track>, history: PlayHistory, day: Long, salt: Long = 0L, limit: Int): List<Track> {
    if (tracks.isEmpty() || limit <= 0) return emptyList()
    // In floating point throughout: a damaged history file can hold any number, and whole-number
    // arithmetic on it would overflow and stop the app.
    val nowMillis = day.toDouble() * 86_400_000
    var seed = ((day * 0x9E37_79B9_7F4A_7C15uL.toLong()) xor salt) or 1L
    fun next(): Double {
        seed = seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
        return ((seed ushr 11).toDouble() + 1) / (1L shl 53).toDouble()
    }
    val keyed = tracks.mapIndexed { offset, track ->
        val last = history[track.id.rawValue]?.lastPlayedMillis ?: 0L
        val idle = if (last == 0L) 30.0 else swiftMin(30.0, swiftMax(0.0, (nowMillis - last.toDouble()) / 86_400_000))
        val weight = 1 + idle
        MixKey(Math.pow(next(), 1 / weight), offset, track)
    }
    val pool = keyed.sortedWith { a, b -> if (a.key != b.key) b.key.compareTo(a.key) else a.offset.compareTo(b.offset) }
        .take(limit).map { it.track }.toMutableList()
    val mix = ArrayList<Track>()
    while (pool.isNotEmpty()) {
        val previous = mix.lastOrNull()?.let { canonicalForm(it.groupingArtist) }
        val pick = pool.indexOfFirst { canonicalForm(it.groupingArtist) != previous }.let { if (it < 0) 0 else it }
        mix.add(pool.removeAt(pick))
    }
    return mix
}

// MARK: Cover and artist lookup

/** What the open music database says about an artist. */
@Serializable
data class ArtistInfo(
    val name: String,
    val kind: String,
    val area: String,
    val began: String,
    val ended: String,
    val note: String,
    val tags: List<String>,
)

private fun musicBrainz(path: String, query: String): String =
    "https://musicbrainz.org/ws/2/" + path + "?" + queryString(listOf("query" to query, "fmt" to "json", "limit" to "10"))

private fun quoted(text: String): String =
    "\"" + replacingCharacters(replacingCharacters(text, "\\", " "), "\"", " ") + "\""

/** The artist's name is the only thing sent. */
fun artistLookupURL(name: String): String? {
    val trimmed = name.trimmingWhitespacesAndNewlines()
    if (trimmed.isEmpty()) return null
    return musicBrainz("artist", "artist:" + quoted(trimmed))
}

/** The artist and album names are the only things sent. */
fun coverLookupURL(artist: String, album: String): String? {
    val title = album.trimmingWhitespacesAndNewlines()
    if (title.isEmpty()) return null
    val by = artist.trimmingWhitespacesAndNewlines()
    val query = "releasegroup:" + quoted(title) + (if (by.isEmpty()) "" else " AND artist:" + quoted(by))
    return musicBrainz("release-group", query)
}

private val editionMarks = listOf(
    "deluxe", "remaster", "edition", "version", "expanded", "anniversary", "bonus", "reissue", "special",
    "collector", "explicit", "clean", "disc", "disk", "cd", "mono", "stereo", "single", "ep", "limited",
    "legacy", "platinum", "international", "edited", "digital", "flac", "mp3", "aac", "alac", "lossless", "vinyl",
    "web", "hdtracks", "sacd", "hires", "bit", "khz", "kbps", "rip", "import", "japan", "2cd", "3cd",
)

/**
 * ICU's \s, which Foundation's regular expressions use, is Unicode's White_Space. Java's is that
 * only under (?U), a flag Android's regular expressions refuse when the pattern is made, so the
 * set is written out: it reads the same on the JVM and on Android.
 */
private const val space = "[\\u0009-\\u000D\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]"

private val yearInFront = Regex("^([(\\[](19|20)[0-9]{2}[)\\]]$space*[-.]?$space*|(19|20)[0-9]{2}$space*[-.]$space+)")

/** A year, a catalogue of bit depths, and the like: "(1985)", "[24-96]", "[320]"; or a word an edition adds. */
private fun isEditionNote(note: String): Boolean {
    val parts = SongIndex.words(note)
    if (parts.isNotEmpty() && parts.all { word -> CharacterView.of(word).all(::isNumberCharacter) }) return true
    return parts.any { part ->
        val word = CharacterView.canonical(part)
        editionMarks.any { mark ->
            val starts = word.hasPrefix(CharacterView.of(mark))
            when {
                word.text == mark -> true
                mark.length >= 5 && starts -> true
                // "cd2", "disc1"
                else -> starts && word.count > mark.length && (mark.length until word.count).all { isNumberCharacter(word[it]) }
            }
        }
    }
}

/**
 * An album title without what an edition adds to it: "(Deluxe Edition)", "[2014 Remaster]",
 * " - Single", "(Disc 2)". The database files every edition under the plain title.
 */
fun plainAlbumTitle(album: String): String {
    val whole = album.trimmingWhitespacesAndNewlines()
    var title = whole
    // "1985 - Songs From The Big Chair", "(1985) Songs From The Big Chair"
    val year = yearInFront.find(title)
    if (year != null && year.range.last + 1 != title.length) {
        title = title.substring(year.range.last + 1).trimmingWhitespacesAndNewlines()
    }
    var changed = true
    while (changed) {
        changed = false
        val view = CharacterView.of(title)
        val last = if (view.count > 0) view[view.count - 1] else null
        if (last == ")" || last == "]") {
            val opener = if (last == ")") "(" else "["
            val open = (view.count - 1 downTo 0).firstOrNull { view[it] == opener }
            if (open != null && open != 0) {
                val note = title.substring(view.start(open + 1), view.start(view.count - 1))
                if (isEditionNote(note)) {
                    title = title.substring(0, view.start(open)).trimmingWhitespacesAndNewlines()
                    changed = true
                    continue
                }
            }
        }
        val dash = view.findLast(" - ")
        if (dash > 0) {
            val note = title.substring(dash + 3)
            if (isEditionNote(note) && SongIndex.words(note).size <= 4) {
                title = title.substring(0, dash).trimmingWhitespacesAndNewlines()
                changed = true
            }
        }
    }
    return title.ifEmpty { whole }
}

private val featuring = listOf(" feat. ", " feat ", " ft. ", " ft ", " featuring ", " (feat", " [feat", " (with ", ";", " / ")

/** The first artist named. A track credited to "Alicia Keys feat. Jay-Z" belongs to an Alicia Keys album. */
fun leadArtist(artist: String): String {
    val name = artist.trimmingWhitespacesAndNewlines()
    var cut = name.length
    val view = CharacterView.of(name)
    for (mark in featuring) {
        val found = view.findIgnoringCase(mark)
        if (found >= 0 && found < cut) cut = found
    }
    val lead = name.substring(0, cut).trimmingWhitespacesAndNewlines()
    return lead.ifEmpty { name }
}

private val plainFolders = setOf(
    "music", "my music", "songs", "audio", "flac", "mp3", "aac", "alac", "lossless", "downloads", "download",
    "albums", "artists", "library", "collection", "itunes", "media", "files", "compilations", "various", "various artists",
    "unsorted", "new", "podcasts",
)

/**
 * The artist and album to look a cover up by: the tags, or where a file has none, the folders
 * it is in. Null when there is no knowing, which is better than asking for the wrong thing.
 * `first` is the artist and `second` the album.
 */
fun coverNames(track: Track): Pair<String, String>? {
    val unknown = track.groupingArtist.isEmpty() || track.groupingArtist == "Unknown artist"
    val folders = splitCharacters(track.relativePath, "/").dropLast(1).toMutableList()
    while (folders.isNotEmpty() && isDiscFolder(folders.last()) && folders.size > 1) folders.removeAt(folders.size - 1)
    val fromFolder = folders.lastOrNull() ?: ""
    // With no album tag, an album goes by its folder's name. A disc's folder is not the album's.
    val tagged = track.album.isNotEmpty() && track.album != "Loose files" && track.album != "Untitled" && !isDiscFolder(track.album)
    var album = if (tagged) track.album else if (isDiscFolder(track.album)) fromFolder else ""
    if (album.isEmpty()) return null
    if (!unknown) return Pair(track.groupingArtist, album)

    // "Tears for Fears - The Hurting"
    if (canonicalForm(album) == canonicalForm(fromFolder)) {
        val dash = CharacterView.of(album).find(" - ")
        if (dash >= 0) {
            val artist = trimWhitespaces(album.substring(0, dash))
            val rest = trimWhitespaces(album.substring(dash + 3))
            if (artist.isNotEmpty() && rest.isNotEmpty() && !CharacterView.of(artist).all(::isNumberCharacter)) return Pair(artist, rest)
        }
    }
    album = plainAlbumTitle(album)
    // "Tears for Fears/The Hurting/01 The Hurting.flac"
    if (folders.size >= 2) {
        val artist = folders[folders.size - 2]
        if (swiftLowercased(artist) !in plainFolders) return Pair(artist, album)
    }
    // "01 - Tears for Fears - Mad World.mp3"
    val stem = deletingPathExtension(lastPathComponent(track.relativePath))
    val parts = componentsSeparated(stem, " - ").map(::trimWhitespaces)
        .filter { part -> part.isNotEmpty() && !CharacterView.of(part).all { isNumberCharacter(it) || it == "." || it == "-" } }
    if (parts.size >= 2) return Pair(parts[0], album)
    return null
}

/**
 * Songs of one album, which can lend each other a cover. An album is told by its artist and
 * title, and also by its folder and title, so a compilation by many artists holds together.
 */
class AlbumMates(tracks: List<Track>) {
    private val groups: Map<String, List<TrackID>>

    init {
        val groups = HashMap<String, MutableList<TrackID>>()
        for (track in tracks) {
            for (key in keys(track)) groups.getOrPut(key) { mutableListOf() }.add(track.id)
        }
        this.groups = groups
    }

    /** The other songs of this song's album. */
    fun others(track: Track, limit: Int = 30): List<TrackID> {
        val seen = mutableSetOf(track.id)
        val found = ArrayList<TrackID>()
        for (key in keys(track)) {
            for (id in groups[key] ?: emptyList()) {
                if (found.size < limit && seen.add(id)) found.add(id)
            }
        }
        return found
    }

    private companion object {
        fun keys(track: Track): List<String> {
            val album = SongIndex.words(plainAlbumTitle(track.album)).joinToString(" ")
            if (album.isEmpty() || track.album == "Loose files" || track.album == "Untitled") return emptyList()
            val keys = ArrayList<String>()
            val artist = SongIndex.words(track.groupingArtist).joinToString(" ")
            if (artist.isNotEmpty() && track.groupingArtist != "Unknown artist") keys.add(canonicalForm("a/$artist/$album"))
            if (track.folder != "Loose files" && track.folder.isNotEmpty()) keys.add(canonicalForm("f/" + swiftLowercased(track.folder) + "/" + album))
            return keys
        }
    }
}

/**
 * The searches to try for a cover, the most exact first: the title as it is tagged, then the
 * title without its edition, each with the artist as tagged and then with the first artist
 * named. Then a search among single releases, the title as loose words, which finds an album
 * the database punctuates differently, and the title as a collection by various artists.
 * Nothing but artist and album names is in any of them.
 */
fun coverLookupURLs(artist: String, album: String): List<String> {
    val seen = HashSet<String>()
    val urls = ArrayList<String>()
    fun add(url: String?) {
        if (url != null && seen.add(url)) urls.add(url)
    }
    val plain = plainAlbumTitle(album)
    val lead = leadArtist(artist)
    for (title in listOf(album, plain)) {
        for (by in listOf(artist, lead)) {
            add(coverLookupURL(by, title))
        }
    }
    val name = lead.trimmingWhitespacesAndNewlines()
    if (plain.isNotEmpty() && name.isNotEmpty()) {
        add(musicBrainz("release", "release:" + quoted(plain) + " AND artist:" + quoted(name)))
    }
    add(looseCoverLookupURL(lead, plain))
    if (SongIndex.words(plain).size >= 2) add(coverLookupURL("Various Artists", plain))
    return urls
}

private val yearSpan = Regex("[0-9]+$space*[-\\u2013\\u2014]$space*[0-9]+")

/**
 * Every word of the title, in any order and with any punctuation between them. A span of
 * years such as "82-92" is left out: the database writes it with a different dash and files
 * it as one word. One word alone is too little to go on, so that is not asked.
 */
private fun looseCoverLookupURL(artist: String, album: String): String? {
    var title = album
    while (true) {
        val span = yearSpan.find(title) ?: break
        title = title.replaceRange(span.range, " ")
    }
    val words = SongIndex.words(title)
    val by = artist.trimmingWhitespacesAndNewlines()
    if (words.size < 2 || by.isEmpty()) return null
    return musicBrainz("release-group", "releasegroup:(" + words.joinToString(" AND ") + ") AND artist:" + quoted(by))
}

/** Swift's `Character.isHexDigit` on one scalar: ASCII hex digits and their fullwidth forms. */
private fun isHexDigit(c: Int): Boolean =
    c in 0x30..0x39 || c in 0x41..0x46 || c in 0x61..0x66 || c in 0xFF10..0xFF19 || c in 0xFF21..0xFF26 || c in 0xFF41..0xFF46

/** The id as it stands in an address. `URL(string:)` percent-encodes the fullwidth digits Swift lets through. */
private fun releaseGroupPath(id: String): String? {
    if (id.isEmpty() || !id.codePoints().allMatch { isHexDigit(it) || it == '-'.code }) return null
    val out = StringBuilder()
    for (byte in id.toByteArray(Charsets.UTF_8)) {
        val b = byte.toInt() and 0xFF
        if (b < 0x80) out.append(b.toChar()) else out.append('%').append("0123456789ABCDEF"[b shr 4]).append("0123456789ABCDEF"[b and 0xF])
    }
    return out.toString()
}

fun coverImageURL(releaseGroup: String): String? {
    val path = releaseGroupPath(releaseGroup) ?: return null
    return "https://coverartarchive.org/release-group/$path/front-500"
}

/**
 * The addresses to try for a release group's front cover, the best size first. The archive makes
 * its smaller sizes later, so a cover can be there in full and not yet at the size asked for.
 */
fun coverImageURLs(releaseGroup: String): List<String> {
    val first = coverImageURL(releaseGroup) ?: return emptyList()
    val base = first.substring(0, first.length - "front-500".length)
    return listOf(first) + listOf("front", "front-1200", "front-250").map { base + it }
}

/** A stable file name for a fetched cover. */
fun coverCacheKey(artist: String, album: String): String {
    val text = SongIndex.words(artist).joinToString(" ") + "\u001F" + SongIndex.words(album).joinToString(" ")
    var hash = 0xCBF2_9CE4_8422_2325uL.toLong()
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 0x0000_0100_0000_01B3L
    }
    return java.lang.Long.toUnsignedString(hash, 16)
}

/** Only a confident match is used. A wrong cover is worse than the fallback sleeve. */
private const val confidentScore = 90L

fun parseReleaseGroupID(data: ByteArray): String? {
    val groups = decodeReply(data) { reply ->
        reply.obj().required("release-groups").array().map { group ->
            val box = group.obj()
            Pair(box.required("id").string(), box.optional("score")?.integer())
        }
    } ?: return null
    return groups.firstOrNull { (it.second ?: 0L) >= confidentScore }?.first
}

/**
 * Every confident match, albums before singles and the rest, in the order the database ranked
 * them. The first has no picture in the archive often enough that the others are worth asking for.
 */
fun parseReleaseGroupIDs(data: ByteArray): List<String> {
    val groups = decodeReply(data) { reply ->
        reply.obj().required("release-groups").array().map { group ->
            val box = group.obj()
            Triple(box.required("id").string(), box.optional("score")?.integer(), box.optional("primary-type")?.string())
        }
    } ?: return emptyList()
    val sure = groups.filter { (it.second ?: 0L) >= confidentScore }
    return (sure.filter { it.third == "Album" } + sure.filter { it.third != "Album" }).map { it.first }
}

/** Tells whether a title and a credit are the album and the artist that are wanted. */
private class CoverMatcher(artist: String, album: String) {
    enum class Likeness { same, near, other }

    val wanted: List<CharacterView> = words(plainAlbumTitle(album))
    val by: List<CharacterView> = words(leadArtist(artist))

    companion object {
        private val small = setOf("the", "a", "an", "and")

        fun words(text: String): List<CharacterView> {
            val all = SongIndex.words(text)
            val kept = all.filter { it !in small }
            return kept.ifEmpty { all }.map { CharacterView.canonical(it) }
        }

        fun same(a: CharacterView, b: CharacterView): Boolean = a == b || (a.count >= 5 && charactersOneEditApart(a, b, limit = Int.MAX_VALUE))

        fun inside(few: List<CharacterView>, many: List<CharacterView>): Boolean = few.all { one -> many.any { same(one, it) } }

        fun joined(words: List<CharacterView>): CharacterView = CharacterView.canonical(words.joinToString("") { it.text })
    }

    fun title(text: String): Likeness? {
        val title = words(plainAlbumTitle(text))
        if (title.isEmpty()) return null
        if (title.size == wanted.size && title.indices.all { same(title[it], wanted[it]) }) return Likeness.same
        // Numbers are often left out of one of the two: "Greatest Hits 82-92", "Vol. 2".
        val extra = title.size - wanted.size
        val near = wanted.size >= 2 && title.size >= 2 &&
            ((inside(wanted, title) && extra <= 2) || (inside(title, wanted) && extra >= -2 && title.size >= 3))
        return if (near) Likeness.near else Likeness.other
    }

    fun isBy(name: String): Boolean {
        val credit = words(name)
        if (credit.isEmpty() || by.isEmpty()) return false
        val joined = joined(credit)
        val asked = joined(by)
        return inside(by, credit) || inside(credit, by) || joined == asked || (asked.count >= 4 && charactersOneEditApart(joined, asked, limit = Int.MAX_VALUE))
    }

    /** Whether a sentence such as "2012 studio album by Alicia Keys" names the artist. */
    fun isNamed(sentence: String): Boolean {
        val said = SongIndex.words(sentence).map { CharacterView.canonical(it) }
        if (by.isEmpty() || said.isEmpty()) return false
        return by.all { it in said } || joined(said).contains(joined(by))
    }
}

/**
 * The search that stands in for the database: Wikidata, which is open data, knows the database's
 * id for most albums. Only the words of the artist and the album are in it, so nothing in a name
 * can turn into a search instruction.
 */
fun catalogueSearchURL(artist: String, album: String): String? {
    val title = SongIndex.words(plainAlbumTitle(album))
    val by = SongIndex.words(leadArtist(artist))
    if (title.isEmpty() || by.isEmpty()) return null
    return "https://www.wikidata.org/w/api.php?" + queryString(
        listOf(
            "action" to "query",
            "list" to "search",
            // P436 is the property that holds the database's id of an album.
            "srsearch" to "haswbstatement:P436 " + (title + by).joinToString(" "),
            "srlimit" to "8",
            "format" to "json",
        ),
    )
}

private val entryID = Regex("Q[0-9]+")

/** The entries a catalogue search found. Nothing but entry ids comes out of it. */
fun parseCatalogueSearch(data: ByteArray): List<String>? {
    val titles = decodeReply(data) { reply ->
        reply.obj().required("query").obj().required("search").array().map { it.obj().required("title").string() }
    } ?: return null
    return titles.filter { entryID.matches(it) }
}

fun catalogueEntriesURL(ids: List<String>): String? {
    if (ids.isEmpty()) return null
    return "https://www.wikidata.org/w/api.php?" + queryString(
        listOf(
            "action" to "wbgetentities",
            "ids" to ids.take(8).joinToString("|"),
            "props" to "claims|labels|aliases|descriptions",
            "languages" to "en|mul",
            "format" to "json",
        ),
    )
}

private class CatalogueEntry(
    val labels: List<String>,
    val aliases: List<String>,
    val descriptions: List<String>,
    /** The release group of each P436 claim, or null where a claim holds none. */
    val groups: List<String?>,
)

/** The service sends an empty list where it has no names, and a table where it does. Anything else reads as no names. */
private fun <T> table(element: JsonElement?, read: (JsonElement) -> T): List<T> {
    if (element == null) return emptyList()
    return try {
        element.obj().values.map(read)
    } catch (e: Mismatch) {
        emptyList()
    }
}

private fun catalogueEntry(element: JsonElement): CatalogueEntry {
    val box = element.obj()
    fun text(value: JsonElement) = value.obj().required("value").string()
    val claims = box.optional("claims")?.obj()
    val groups = claims?.optional("P436")?.array()?.map { claim ->
        val datavalue = claim.obj().required("mainsnak").obj().optional("datavalue")
        datavalue?.let { value ->
            try {
                value.obj().required("value").string()
            } catch (e: Mismatch) {
                null
            }
        }
    } ?: emptyList()
    return CatalogueEntry(
        labels = table(box.optional("labels"), ::text),
        aliases = table(box.optional("aliases")) { list -> list.array().map(::text) }.flatten(),
        descriptions = table(box.optional("descriptions"), ::text),
        groups = groups,
    )
}

/**
 * The release group ids of the entries that are the album asked for, in the order they were
 * found, albums before songs. An entry has to have the title, and its description the artist.
 */
fun rankCatalogueMatches(data: ByteArray, order: List<String>, artist: String, album: String): List<String> {
    val entities = decodeReply(data) { reply ->
        reply.obj().required("entities").obj().mapValues { catalogueEntry(it.value) }
    } ?: return emptyList()
    val names = CoverMatcher(artist, album)
    if (names.wanted.isEmpty()) return emptyList()
    val found = ArrayList<Pair<Boolean, String>>()
    for (id in order) {
        val entry = entities[id] ?: continue
        val titles = entry.labels + entry.aliases
        // Swift reads the descriptions out of a dictionary, in no set order. Here they keep the reply's order.
        val about = entry.descriptions.joinToString(" ")
        if (titles.none { names.title(it) == CoverMatcher.Likeness.same } || !names.isNamed(about)) continue
        val words = SongIndex.words(about).toSet()
        val song = words.any { it == "song" || it == "single" } && words.none { it == "album" || it == "ep" || it == "soundtrack" }
        for (group in entry.groups) {
            if (group == null || coverImageURL(group) == null) continue
            found.add(Pair(song, group))
        }
    }
    val seen = HashSet<String>()
    return (found.filter { !it.first } + found.filter { it.first }).map { it.second }.filter { seen.add(it) }
}

private class Credit(val name: String?, val artist: String?)

private class CoverMatch(
    val id: String,
    val score: Long?,
    val title: String?,
    val credits: List<Credit>?,
    val kind: String?,
    val others: List<String>?,
    val groupID: String?,
    val groupKind: String?,
    val groupOthers: List<String>?,
)

private fun coverMatch(element: JsonElement): CoverMatch {
    val box = element.obj()
    val group = box.optional("release-group")?.obj()
    return CoverMatch(
        id = box.required("id").string(),
        score = box.optional("score")?.integer(),
        title = box.optional("title")?.string(),
        credits = box.optional("artist-credit")?.array()?.map { credit ->
            val one = credit.obj()
            Credit(one.optional("name")?.string(), one.optional("artist")?.obj()?.optional("name")?.string())
        },
        kind = box.optional("primary-type")?.string(),
        others = box.optional("secondary-types")?.array()?.map { it.string() },
        groupID = group?.required("id")?.string(),
        groupKind = group?.optional("primary-type")?.string(),
        groupOthers = group?.optional("secondary-types")?.array()?.map { it.string() },
    )
}

/**
 * The albums in a search reply that are the one asked for, the surest first, as release group
 * ids. A reply is ranked by the database, but what it ranks first can still be another album,
 * and a wrong cover is worse than none. So the title and the artist are compared here too.
 */
fun rankCoverMatches(data: ByteArray, artist: String, album: String): List<String> {
    val matches = decodeReply(data) { reply ->
        val box = reply.obj()
        val groups = box.optional("release-groups")?.array()?.map(::coverMatch) ?: emptyList()
        val releases = box.optional("releases")?.array()?.map(::coverMatch) ?: emptyList()
        groups + releases
    } ?: return emptyList()
    val names = CoverMatcher(artist, album)
    if (names.wanted.isEmpty()) return emptyList()

    class Ranked(val rank: Int, val order: Int, val id: String)
    val ranked = ArrayList<Ranked>()
    for ((order, match) in matches.withIndex()) {
        val score = match.score ?: 0L
        val title = names.title(match.title ?: "") ?: continue
        val exact = title == CoverMatcher.Likeness.same
        val close = title != CoverMatcher.Likeness.other
        val credits = (match.credits ?: emptyList()).flatMap { listOf(it.name, it.artist) }.filterNotNull()
        val byThem = credits.any { names.isBy(it) }
        val collection = credits.any { SongIndex.words(it) == listOf("various", "artists") }
        val rank = when {
            exact && byThem -> 0
            exact && collection && names.wanted.size >= 2 -> 2
            // The artist is in another script or under another name, and the database knew them.
            exact && score >= 95 && !byThem && names.by.isNotEmpty() && credits.any { credit -> credit.codePoints().anyMatch { it > 0x24F } } -> 2
            close && byThem && score >= 70 -> 1
            else -> continue
        }
        val kind = match.kind ?: match.groupKind
        val others = match.others ?: match.groupOthers ?: emptyList()
        val lesser = (if (kind == "Album") 0 else if (kind == "EP") 1 else 2) + (if (others.isEmpty()) 0 else 1)
        ranked.add(Ranked(rank * 10 + lesser, order, match.groupID ?: match.id))
    }
    val seen = HashSet<String>()
    return ranked.sortedWith { a, b -> if (a.rank != b.rank) a.rank.compareTo(b.rank) else a.order.compareTo(b.order) }
        .map { it.id }.filter { seen.add(it) }
}

private class ArtistTag(val name: String, val count: Long?)

private class ArtistMatch(
    val name: String,
    val score: Long?,
    val type: String?,
    val area: String?,
    val disambiguation: String?,
    val begin: String?,
    val end: String?,
    val tags: List<ArtistTag>?,
)

private fun artistMatch(element: JsonElement): ArtistMatch {
    val box = element.obj()
    val span = box.optional("life-span")?.obj()
    return ArtistMatch(
        name = box.required("name").string(),
        score = box.optional("score")?.integer(),
        type = box.optional("type")?.string(),
        area = box.optional("area")?.obj()?.optional("name")?.string(),
        disambiguation = box.optional("disambiguation")?.string(),
        begin = span?.optional("begin")?.string(),
        end = span?.optional("end")?.string(),
        tags = box.optional("tags")?.array()?.map { tag ->
            val one = tag.obj()
            ArtistTag(one.required("name").string(), one.optional("count")?.integer())
        },
    )
}

fun parseArtistInfo(data: ByteArray): ArtistInfo? {
    val artists = decodeReply(data) { reply -> reply.obj().required("artists").array().map(::artistMatch) } ?: return null
    val artist = artists.firstOrNull { (it.score ?: 0L) >= confidentScore } ?: return null
    val tags = (artist.tags ?: emptyList()).filter { (it.count ?: 0L) > 0L }.sortedByDescending { it.count ?: 0L }.take(4).map { it.name }
    return ArtistInfo(
        name = artist.name,
        kind = artist.type ?: "",
        area = artist.area ?: "",
        began = CharacterView.of(artist.begin ?: "").prefix(4),
        ended = CharacterView.of(artist.end ?: "").prefix(4),
        note = artist.disambiguation ?: "",
        tags = tags,
    )
}

// MARK: Replies read as Swift's JSONDecoder reads them

/** A reply that is not the shape asked for. Swift's decoder throws, and the whole reply is unread. */
private class Mismatch : Exception() {
    override fun fillInStackTrace(): Throwable = this
}

/**
 * Reads a reply as `try? JSONDecoder().decode(...)` does. A key that is missing or null is nil;
 * a value of another type, or a required key that is not there, makes the whole reply null.
 * Two things differ: where a key appears twice Swift takes the first and this the last, and
 * bytes that are not UTF-8 are read with replacement characters where Swift gives up.
 */
private inline fun <T> decodeReply(data: ByteArray, read: (JsonElement) -> T): T? {
    val root = try {
        Json.parseToJsonElement(String(data, Charsets.UTF_8))
    } catch (e: Exception) {
        return null
    }
    return try {
        read(root)
    } catch (e: Mismatch) {
        null
    }
}

private fun JsonElement.obj(): JsonObject = this as? JsonObject ?: throw Mismatch()

private fun JsonElement.array(): JsonArray = this as? JsonArray ?: throw Mismatch()

private fun JsonObject.optional(key: String): JsonElement? = this[key]?.takeIf { it !is JsonNull }

private fun JsonObject.required(key: String): JsonElement = optional(key) ?: throw Mismatch()

private fun JsonElement.string(): String {
    val value = this as? JsonPrimitive ?: throw Mismatch()
    if (value is JsonNull || !value.isString) throw Mismatch()
    return value.content
}

/** A whole number, as Swift's `Int` takes one: `100`, `100.0` and `1e2` are 100; `100.5`, `"100"` and `true` are not numbers. */
private fun JsonElement.integer(): Long {
    val value = this as? JsonPrimitive ?: throw Mismatch()
    if (value is JsonNull || value.isString) throw Mismatch()
    val text = value.content
    if (text == "true" || text == "false") throw Mismatch()
    text.toLongOrNull()?.let { return it }
    val number = text.toBigDecimalOrNull() ?: throw Mismatch()
    return try {
        number.longValueExact()
    } catch (e: ArithmeticException) {
        throw Mismatch()
    }
}

// MARK: Text as Swift and Foundation see it


/**
 * A text in NFC. Swift compares strings by canonical equivalence: "é" typed as one character and
 * as "e" with a combining accent are the same string, and so are their NFC forms.
 */
internal fun canonicalForm(text: String): String {
    if (text.all { it < '\u0300' } || Normalizer.isNormalized(text, Normalizer.Form.NFC)) return text
    return Normalizer.normalize(text, Normalizer.Form.NFC)
}

/** Swift's `lowercased()`: each scalar by its own lowercase mapping, with no rule for a final sigma. */
internal fun swiftLowercased(text: String): String {
    if (text.all { it < '\u0080' }) return text.lowercase(Locale.ROOT)
    val out = StringBuilder(text.length)
    text.codePoints().forEach { out.append(String(Character.toChars(it)).lowercase(Locale.ROOT)) }
    return out.toString()
}

/**
 * Foundation's `CharacterSet.whitespaces`: the spaces (general category Zs), the tab, and the
 * zero width space U+200B, which Foundation still counts as a space.
 */
private fun isFoundationSpace(c: Char): Boolean =
    c == '\t' || c == '\u200b' || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()

/** `trimmingCharacters(in: .whitespaces)`: spaces and tabs, not line breaks. */
internal fun trimWhitespaces(text: String): String = text.trim(::isFoundationSpace)

/**
 * `trimmingCharacters(in: .whitespacesAndNewlines)`: Foundation's spaces, LF to CR, NEL, and the
 * line and paragraph separators. Kotlin's `trim()` differs: it also takes U+001C to U+001F, and
 * leaves NEL and the zero width space.
 */
internal fun String.trimmingWhitespacesAndNewlines(): String =
    trim { isFoundationSpace(it) || it in '\n'..'\r' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

/** `replacingOccurrences(of:with:)`, which replaces only where the text stands as whole characters. */
private fun replacingCharacters(text: String, target: String, replacement: String): String {
    val view = CharacterView.of(text)
    val out = StringBuilder(text.length)
    var from = 0
    while (true) {
        val at = view.find(target, from)
        if (at < 0) break
        out.append(text, from, at).append(replacement)
        from = at + target.length
    }
    return out.append(text, from, text.length).toString()
}

/** `split(separator:)` on whole characters, which leaves out empty pieces. */
internal fun splitCharacters(text: String, separator: String): List<String> =
    componentsSeparated(text, separator).filter { it.isNotEmpty() }

/** `components(separatedBy:)`, which splits only where the separator stands as whole characters. */
private fun componentsSeparated(text: String, separator: String): List<String> {
    val view = CharacterView.of(text)
    val out = ArrayList<String>()
    var from = 0
    while (true) {
        val at = view.find(separator, from)
        if (at < 0) break
        out.add(text.substring(from, at))
        from = at + separator.length
    }
    out.add(text.substring(from))
    return out
}

/** `NSString.lastPathComponent`: the name after the last slash, trailing slashes left out. */
private fun lastPathComponent(path: String): String {
    val trimmed = path.trimEnd('/')
    if (trimmed.isEmpty()) return if (path.isEmpty()) "" else "/"
    return trimmed.substring(trimmed.lastIndexOf('/') + 1)
}

/** `NSString.deletingPathExtension` on one name: an extension is what follows the last dot, if it is not empty and holds no space. */
private fun deletingPathExtension(name: String): String {
    val dot = name.lastIndexOf('.')
    if (dot <= 0) return name
    val ext = name.substring(dot + 1)
    if (ext.isEmpty() || ext.contains(' ')) return name
    return name.substring(0, dot)
}

/** Swift's `Character.isNumber`: the first scalar has a numeric type. */
internal fun isNumberCharacter(character: String): Boolean = isNumberScalar(character.codePointAt(0))

private fun isNumberScalar(c: Int): Boolean {
    when (Character.getType(c)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> return true
    }
    return c >= 0x3405 && java.util.Arrays.binarySearch(hanNumerals, c) >= 0
}

/** Swift's `isLetter || isNumber` on a character, by its first scalar. */
private fun isWordCharacter(c: Int): Boolean {
    if (c < 0x80) return c in 0x30..0x39 || c in 0x41..0x5A || c in 0x61..0x7A
    return Character.isAlphabetic(c) || isNumberScalar(c) || inRanges(newerAlphabetic, c)
}

/** Ideographs that count as numbers in Swift, from the Unihan numeric values the JDK does not carry. */
private val hanNumerals = intArrayOf(
    0x3405, 0x3483, 0x382A, 0x3B4D, 0x4E00, 0x4E03, 0x4E07, 0x4E09, 0x4E24, 0x4E5D, 0x4E8C, 0x4E94, 0x4E96, 0x4EAC,
    0x4EBF, 0x4EC0, 0x4EDF, 0x4EE8, 0x4F0D, 0x4F70, 0x4FE9, 0x5006, 0x5104, 0x5146, 0x5169, 0x516B, 0x516D, 0x5341,
    0x5343, 0x5344, 0x5345, 0x534C, 0x53C1, 0x53C2, 0x53C3, 0x53C4, 0x56DB, 0x58F1, 0x58F9, 0x5E7A, 0x5EFE, 0x5EFF,
    0x5F0C, 0x5F0D, 0x5F0E, 0x5F10, 0x62D0, 0x62FE, 0x634C, 0x67D2, 0x6D1E, 0x6F06, 0x7396, 0x767E, 0x7695, 0x79ED,
    0x8086, 0x842C, 0x8CAE, 0x8CB3, 0x8D30, 0x920E, 0x94A9, 0x9621, 0x9646, 0x964C, 0x9678, 0x96F6, 0xF96B, 0xF973,
    0xF978, 0xF9B2, 0xF9D1, 0xF9D3, 0xF9FD, 0x12038, 0x12039, 0x12079, 0x12226, 0x1222B, 0x1230B, 0x1230D, 0x12399,
    0x20001, 0x20064, 0x200E2, 0x20121, 0x2092A, 0x20983, 0x2098C, 0x2099C, 0x20AEA, 0x20AFD, 0x20B19, 0x22390,
    0x22998, 0x23B1B, 0x2626D, 0x2F890,
)

/** Marks that newer Unicode counts as letters and the JDK's tables do not, as first and last scalar of each range. */
private val newerAlphabetic = intArrayOf(0x363, 0x36F, 0xC04, 0xC04, 0xF82, 0xF83, 0x1DD3, 0x1DE6, 0x11080, 0x11081)

private fun inRanges(ranges: IntArray, c: Int): Boolean {
    var i = 0
    while (i < ranges.size) {
        if (c < ranges[i]) return false
        if (c <= ranges[i + 1]) return true
        i += 2
    }
    return false
}

/**
 * Foundation's `folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: nil)`,
 * as measured scalar by scalar on macOS: every scalar alone, and the marks after each base.
 *
 * Foundation folds a base and the marks that follow it together. A base is lowercased, made
 * narrow, and loses its accents where what is left of it is Latin, Greek or Cyrillic (below
 * U+0510); then every mark after it goes. After a base above that which folding changed, every
 * mark stays. After one it left alone, the first mark goes if it is an accent below U+0510, and
 * the rest stay. Marks that stay come out decomposed and in canonical order. So kana keep their voicing marks,
 * Hebrew and Arabic their points, Devanagari its virama, as on the iPhone.
 */
internal fun searchFolded(text: String): String {
    if (text.all { it < '\u0080' }) return text.lowercase(Locale.ROOT)
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val base = text.codePointAt(i)
        i += Character.charCount(base)
        val mapped = foldScalar(base)
        // After a NUL the marks are folded as characters of their own.
        if (base == 0) {
            out.append(mapped)
            continue
        }
        val marks = i
        while (i < text.length) {
            val c = text.codePointAt(i)
            if (!isNonbase(c)) break
            i += Character.charCount(c)
        }
        if (marks == i || mapped.codePointAt(0) < 0x510) {
            out.append(mapped)
            continue
        }
        var kept = marks
        if (mapped.length == Character.charCount(base) && mapped.codePointAt(0) == base) {
            // Only the first mark, and only if it is a Latin, Greek or Cyrillic accent.
            val first = text.codePointAt(marks)
            if (first < 0x510) kept += Character.charCount(first)
        }
        when {
            kept == i -> out.append(mapped)
            isNonbase(base) -> out.append(Normalizer.normalize(mapped + text.substring(kept, i), Normalizer.Form.NFD))
            else -> out.append(mapped).append(Normalizer.normalize(text.substring(kept, i), Normalizer.Form.NFD))
        }
    }
    return out.toString()
}

private val foldedScalars = ConcurrentHashMap<Int, String>()

/** One scalar folded alone: made narrow, stripped of its accents where its base is below U+0510, and case-folded. */
private fun foldScalar(c: Int): String {
    if (c < 0x80) return (if (c in 0x41..0x5A) c + 32 else c).toChar().toString()
    foldedScalars[c]?.let { return it }
    val text = foldException(c) ?: String(Character.toChars(c)).let { scalar ->
        var s = scalar
        if (c in 0xFF00..0xFFEF) s = Normalizer.normalize(s, Normalizer.Form.NFKD)
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        if (decomposed.codePointAt(0) < 0x510) {
            val kept = StringBuilder()
            var first = true
            decomposed.codePoints().forEach {
                if (first || !isNonbase(it)) kept.appendCodePoint(it)
                first = false
            }
            s = kept.toString()
        }
        s.uppercase(Locale.ROOT).lowercase(Locale.ROOT)
    }
    foldedScalars[c] = text
    return text
}

/** Where Foundation folds a scalar otherwise than the JDK's upper- then lowercasing, or knows a newer letter. */
private fun foldException(c: Int): String? {
    val to: Int = when (c) {
        0x131, in 0x1C80..0x1C88, 0xFFE3 -> c
        0x1E9E -> return "ss"
        0x1C89 -> 0x1C8A
        0x2C2F -> 0x2C5F
        0xA7C0 -> 0xA7C1
        0xA7CB -> 0x264
        0xA7DC -> 0x19B
        0xA7CC, 0xA7CE, 0xA7D0, 0xA7D2, 0xA7D4, 0xA7D6, 0xA7D8, 0xA7DA -> c + 1
        in 0x10570..0x10595 -> if (c == 0x1057B || c == 0x1058B || c == 0x10593) return null else c + 0x27
        in 0x10D50..0x10D65 -> c + 0x20
        in 0x16EA0..0x16EB8 -> c + 0x1B
        else -> return null
    }
    return String(Character.toChars(to))
}

/** A mark that joins the character before it in Foundation's folding: Mn and Me, and those added below. */
private fun isNonbase(c: Int): Boolean {
    if (c < 0x300) return false
    val type = Character.getType(c)
    if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()) return c != 0x1171E
    return inRanges(extraMarks, c)
}

/** Grapheme extenders that are not Mn or Me in the JDK's tables, and marks newer than them, as first and last scalar of each range. */
private val extraMarks = intArrayOf(
    0x897, 0x89F, 0x8CA, 0x8D2, 0x9BE, 0x9BE, 0x9D7, 0x9D7, 0xB3E, 0xB3E, 0xB57, 0xB57, 0xBBE, 0xBBE, 0xBD7, 0xBD7,
    0xC3C, 0xC3C, 0xCC0, 0xCC0, 0xCC2, 0xCC2, 0xCC7, 0xCC8, 0xCCA, 0xCCB, 0xCD5, 0xCD6, 0xD3E, 0xD3E, 0xD57, 0xD57,
    0xDCF, 0xDCF, 0xDDF, 0xDDF, 0xECE, 0xECE, 0x1715, 0x1715, 0x180F, 0x180F, 0x1AC1, 0x1ADD, 0x1AE0, 0x1AEB,
    0x1B35, 0x1B35, 0x1B3B, 0x1B3B, 0x1B3D, 0x1B3D, 0x1B43, 0x1B44, 0x1BAA, 0x1BAA, 0x1BF2, 0x1BF3, 0x1DFA, 0x1DFA,
    0x200C, 0x200C, 0x302E, 0x302F, 0xA953, 0xA953, 0xA9C0, 0xA9C0, 0xFF9E, 0xFF9F, 0x10D69, 0x10D6D, 0x10EFA, 0x10EFF,
    0x10F82, 0x10F85, 0x11070, 0x11070, 0x11073, 0x11074, 0x110C2, 0x110C2, 0x111C0, 0x111C0, 0x11235, 0x11235,
    0x11241, 0x11241, 0x1133E, 0x1133E, 0x1134D, 0x1134D, 0x11357, 0x11357, 0x113B8, 0x113B8, 0x113BB, 0x113C0,
    0x113C2, 0x113C2, 0x113C5, 0x113C5, 0x113C7, 0x113C9, 0x113CE, 0x113D0, 0x113D2, 0x113D2, 0x113E1, 0x113E2,
    0x114B0, 0x114B0, 0x114BD, 0x114BD, 0x115AF, 0x115AF, 0x116B6, 0x116B6, 0x11930, 0x11930, 0x1193D, 0x1193D,
    0x11B60, 0x11B60, 0x11B62, 0x11B64, 0x11B66, 0x11B66, 0x11F00, 0x11F01, 0x11F36, 0x11F3A, 0x11F40, 0x11F42,
    0x11F5A, 0x11F5A, 0x13440, 0x13440, 0x13447, 0x13455, 0x1611E, 0x16129, 0x1612D, 0x1612F, 0x16FF0, 0x16FF1,
    0x1CF00, 0x1CF2D, 0x1CF30, 0x1CF46, 0x1D165, 0x1D166, 0x1D16D, 0x1D172, 0x1E08F, 0x1E08F, 0x1E2AE, 0x1E2AE,
    0x1E4EC, 0x1E4EF, 0x1E5EE, 0x1E5EF, 0x1E6E3, 0x1E6E3, 0x1E6E6, 0x1E6E6, 0x1E6EE, 0x1E6EF, 0x1E6F5, 0x1E6F5,
    0x1F3FB, 0x1F3FF, 0xE0020, 0xE007F,
)

/**
 * A text as a Swift `String` is a sequence of characters, which are extended grapheme clusters.
 * Counts, prefixes and searches step over whole characters, as Swift's do: "कि" does not start
 * with "क", and "é" written with a combining accent does not contain "e".
 */
internal class CharacterView private constructor(val text: String) {
    /** Where each character begins, then the length. Null when every UTF-16 unit is one character. */
    private val starts: IntArray? = characterStarts(text)

    val count: Int = starts?.let { it.size - 1 } ?: text.length

    /** Where character `index` begins; `start(count)` is the length. */
    fun start(index: Int): Int = starts?.get(index) ?: index

    operator fun get(index: Int): String = text.substring(start(index), start(index + 1))

    fun isBoundary(offset: Int): Boolean =
        if (starts == null) offset in 0..text.length else java.util.Arrays.binarySearch(starts, offset) >= 0

    fun sameCharacter(index: Int, other: CharacterView, otherIndex: Int): Boolean {
        val from = start(index)
        val length = start(index + 1) - from
        val otherFrom = other.start(otherIndex)
        return length == other.start(otherIndex + 1) - otherFrom && text.regionMatches(from, other.text, otherFrom, length)
    }

    fun hasPrefix(prefix: CharacterView): Boolean = text.startsWith(prefix.text) && isBoundary(prefix.text.length)

    fun contains(other: CharacterView): Boolean = find(other.text) >= 0

    /** Where `target` first stands as whole characters, at `from` or later, or -1. */
    fun find(target: String, from: Int = 0): Int {
        var at = text.indexOf(target, from)
        while (at >= 0) {
            if (isBoundary(at) && isBoundary(at + target.length)) return at
            at = text.indexOf(target, at + 1)
        }
        return -1
    }

    /** Where `target` last stands as whole characters, or -1. */
    fun findLast(target: String): Int {
        var at = text.lastIndexOf(target)
        while (at >= 0) {
            if (isBoundary(at) && isBoundary(at + target.length)) return at
            at = if (at == 0) -1 else text.lastIndexOf(target, at - 1)
        }
        return -1
    }

    /** `range(of:options: .caseInsensitive)` for a mark in ASCII: letters match in either case, nothing else is folded. */
    fun findIgnoringCase(target: String): Int {
        var at = 0
        while (at + target.length <= text.length) {
            if (asciiMatches(at, target) && isBoundary(at) && isBoundary(at + target.length)) return at
            at += 1
        }
        return -1
    }

    private fun asciiMatches(at: Int, target: String): Boolean {
        for (k in target.indices) {
            val a = text[at + k]
            val b = target[k]
            if (a == b) continue
            if (a !in 'A'..'Z' && a !in 'a'..'z') return false
            if (a.lowercaseChar() != b.lowercaseChar()) return false
        }
        return true
    }

    /** The first `n` characters. */
    fun prefix(n: Int): String = text.substring(0, start(minOf(n, count)))

    fun all(test: (String) -> Boolean): Boolean = (0 until count).all { test(get(it)) }

    override fun equals(other: Any?): Boolean = other is CharacterView && other.text == text

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = text

    companion object {
        fun of(text: String): CharacterView = CharacterView(text)

        /** In NFC, so that equal means canonically equivalent, as for Swift's strings. */
        fun canonical(text: String): CharacterView = CharacterView(canonicalForm(text))
    }
}

private val clusterPattern = Regex("\\X")

/**
 * Where each extended grapheme cluster begins, and the length at the end; null when every UTF-16
 * unit is one (nothing from U+0300 on, and no CR LF). Java's `\X` is Unicode's rules but for
 * one added in 15.1, which Swift follows: a consonant, a virama and a consonant in Devanagari,
 * Bengali, Gujarati, Oriya, Telugu or Malayalam are one character. That rule is applied here.
 */
private fun characterStarts(text: String): IntArray? {
    var plain = true
    for (i in text.indices) {
        val c = text[i]
        if (c >= '\u0300' || (c == '\r' && i + 1 < text.length && text[i + 1] == '\n')) {
            plain = false
            break
        }
    }
    if (plain) return null
    val starts = ArrayList<Int>()
    var conjunct = -1
    for (match in clusterPattern.findAll(text)) {
        val at = match.range.first
        val consonant = inRanges(conjunctConsonants, text.codePointAt(at))
        if (consonant && conjunct >= 0 && endsInLinker(text, conjunct, at)) {
            conjunct = at
            continue
        }
        starts.add(at)
        conjunct = if (consonant) at else -1
    }
    starts.add(text.length)
    return starts.toIntArray()
}

/** True when what follows the consonant at `from`, up to `to`, is marks and joiners with a virama among them. */
private fun endsInLinker(text: String, from: Int, to: Int): Boolean {
    var i = from + Character.charCount(text.codePointAt(from))
    var linked = false
    while (i < to) {
        val c = text.codePointAt(i)
        if (c in conjunctLinkers) linked = true else if (c != 0x200D && !isNonbase(c)) return false
        i += Character.charCount(c)
    }
    return linked
}

private val conjunctLinkers = setOf(0x94D, 0x9CD, 0xACD, 0xB4D, 0xC4D, 0xD4D)

/** The consonants Swift joins across a virama, as first and last scalar of each range. */
private val conjunctConsonants = intArrayOf(
    0x915, 0x939, 0x958, 0x95F, 0x978, 0x97F, 0x995, 0x9A8, 0x9AA, 0x9B0, 0x9B2, 0x9B2, 0x9B6, 0x9B9, 0x9DC, 0x9DD,
    0x9DF, 0x9DF, 0x9F0, 0x9F1, 0xA95, 0xAA8, 0xAAA, 0xAB0, 0xAB2, 0xAB3, 0xAB5, 0xAB9, 0xAF9, 0xAF9, 0xB15, 0xB28,
    0xB2A, 0xB30, 0xB32, 0xB33, 0xB35, 0xB39, 0xB5C, 0xB5D, 0xB5F, 0xB5F, 0xB71, 0xB71, 0xC15, 0xC28, 0xC2A, 0xC39,
    0xC58, 0xC5A, 0xD15, 0xD3A, 0x1000, 0x102A, 0x103F, 0x103F, 0x1050, 0x1055, 0x105A, 0x105D, 0x1061, 0x1061,
    0x1065, 0x1066, 0x106E, 0x1070, 0x1075, 0x1081, 0x108E, 0x108E, 0x1780, 0x17B3, 0x1A20, 0x1A54, 0x1B0B, 0x1B0C,
    0x1B13, 0x1B33, 0x1B45, 0x1B4C, 0x1B83, 0x1BA0, 0x1BAE, 0x1BAF, 0x1BBB, 0x1BBD, 0xA989, 0xA98B, 0xA98F, 0xA9B2,
    0xA9E0, 0xA9E4, 0xA9E7, 0xA9EF, 0xA9FA, 0xA9FE, 0xAA60, 0xAA6F, 0xAA71, 0xAA73, 0xAA7A, 0xAA7A, 0xAA7E, 0xAA7F,
    0xAAE0, 0xAAEA, 0xABC0, 0xABDA, 0x10A00, 0x10A00, 0x10A10, 0x10A13, 0x10A15, 0x10A17, 0x10A19, 0x10A35,
    0x11103, 0x11126, 0x11144, 0x11144, 0x11147, 0x11147, 0x11380, 0x11389, 0x1138B, 0x1138B, 0x1138E, 0x1138E,
    0x11390, 0x113B5, 0x11900, 0x11906, 0x11909, 0x11909, 0x1190C, 0x11913, 0x11915, 0x11916, 0x11918, 0x1192F,
    0x11A00, 0x11A00, 0x11A0B, 0x11A32, 0x11A50, 0x11A50, 0x11A5C, 0x11A83, 0x11F04, 0x11F10, 0x11F12, 0x11F33,
)
