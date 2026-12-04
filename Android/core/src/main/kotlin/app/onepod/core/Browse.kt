package app.onepod.core

import java.text.Normalizer

// Ported from Native/OnePodCore/Sources/OnePodCore/Browse.swift.

private val combiningMarks = Regex("\\p{Mn}+")

/** Foundation's `folding(options: [.caseInsensitive, .diacriticInsensitive])`. */
internal fun folded(text: String): String =
    combiningMarks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

/**
 * How a name sorts: without "The", "A" or "An" in front, ignoring case and accents. Numbers in
 * it sort by their value, so "Track 2" comes before "Track 10".
 */
fun sortName(name: String): String {
    var folded = folded(trimmingWhitespacesAndNewlines(name))
    for (article in listOf("the ", "a ", "an ")) {
        if (folded.startsWith(article) && folded.length > article.length) {
            folded = folded.substring(article.length)
            break
        }
    }
    // Every run of digits is padded to the same width, so plain comparison puts 2 before 10.
    val key = StringBuilder()
    val digits = StringBuilder()
    fun flush() {
        if (digits.isEmpty()) return
        repeat(maxOf(0, 12 - digits.length)) { key.append('0') }
        key.append(digits)
        digits.setLength(0)
    }
    for (character in folded) {
        if (character in '0'..'9') {
            digits.append(character)
            continue
        }
        flush()
        key.append(character)
    }
    flush()
    return key.toString()
}

/**
 * Items in A to Z order by a name. Items with the same name keep the order they came in. The keys
 * are made once, and compared plainly: a locale-aware comparison for every pair took seconds for
 * a library of thousands.
 */
internal fun <T> sortedByName(items: List<T>, name: (T) -> String): List<T> {
    val keys = items.map { sortName(name(it)) }
    // sortedBy is stable, so equal names keep their order.
    return items.indices.sortedBy { keys[it] }.map { items[it] }
}

/** Album artists that mean "several artists". */
private val variousArtists: Set<String> = setOf("various artists", "various", "va", "verschiedene interpreten", "artistes divers", "varios artistas")

/** Swift's `Character.isUppercase` for the first character of a text. */
private fun startsUppercase(text: String): Boolean =
    text.isNotEmpty() && Character.isUpperCase(text.codePointAt(0))

/**
 * The library as the browsing pages show it, sorted once. Building it sorts every song, so it is
 * kept for as long as the same list of tracks is asked about: the wheel turns many times a second,
 * and each turn draws the page again.
 *
 * Where Swift walks a dictionary, whose order is not fixed, this walks the tracks in the order
 * they came in: two genre spellings used equally often and both capitalised, or two genres or
 * folders whose sort names are equal, come out in a fixed order here.
 */
class LibraryIndex(tracks: List<Track>) {
    /** Every song, A to Z by title. */
    val songs: List<Track> = sortedByName(tracks) { it.title }

    /** Every artist once, A to Z. */
    val artists: List<String>

    /** Every album, A to Z by title. */
    val albums: List<Album>

    /** Albums marked as a compilation, or by several artists. */
    val compilations: List<Album>

    /** Every genre once, A to Z. Spellings that differ only in case are one genre. */
    val genres: List<String>

    /** Every folder once, A to Z. */
    val folders: List<String>

    private val songsByGenre: Map<String, List<Track>>
    private val albumsByGenre: Map<String, List<Album>>
    private val songsByFolder: Map<String, List<Track>>

    init {
        val seenArtists = HashSet<String>()
        artists = sortedByName(tracks.map { it.artist }.filter { seenArtists.add(it) }) { it }
        val grouped = groupAlbums(tracks)
        albums = sortedByName(grouped) { it.title }
        compilations = albums.filter { album ->
            album.artist.lowercase() in variousArtists || album.tracks.any { it.compilation }
        }

        val spellings = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        val byGenre = LinkedHashMap<String, MutableList<Track>>()
        for (track in songs) {
            if (track.genre.isEmpty()) continue
            val key = track.genre.lowercase()
            val counts = spellings.getOrPut(key) { LinkedHashMap() }
            counts[track.genre] = (counts[track.genre] ?: 0) + 1
            byGenre.getOrPut(key) { mutableListOf() } += track
        }
        // A genre goes by the spelling most of its songs use; on a tie, the one with a capital.
        val names = spellings.values.mapNotNull { counts ->
            // As Swift's max(by:): a later entry wins only when the best so far orders before it.
            var best: Map.Entry<String, Int>? = null
            for (entry in counts.entries) {
                val current = best
                if (current == null) {
                    best = entry
                    continue
                }
                val before = if (current.value != entry.value) {
                    current.value < entry.value
                } else {
                    (if (startsUppercase(current.key)) 1 else 0) < (if (startsUppercase(entry.key)) 1 else 0)
                }
                if (before) best = entry
            }
            best?.key
        }
        genres = sortedByName(names) { it }
        songsByGenre = byGenre
        val albumsByGenre = LinkedHashMap<String, MutableList<Album>>()
        for (album in albums) {
            val keys = mutableListOf<String>()
            for (track in album.tracks) {
                if (track.genre.isNotEmpty() && track.genre.lowercase() !in keys) keys += track.genre.lowercase()
            }
            for (key in keys) albumsByGenre.getOrPut(key) { mutableListOf() } += album
        }
        this.albumsByGenre = albumsByGenre

        val byFolder = LinkedHashMap<String, MutableList<Track>>()
        for (track in tracks) byFolder.getOrPut(track.folder) { mutableListOf() } += track
        // Within a folder, in the order of the files' names, with numbers by their value: 1, 2, 10.
        songsByFolder = byFolder.mapValues { (_, list) -> sortedByName(list) { it.relativePath } }
        folders = sortedByName(byFolder.keys.toList()) { it }
    }

    /** Swift's `songs(inGenre:)`. */
    fun songsInGenre(genre: String): List<Track> = songsByGenre[genre.lowercase()] ?: emptyList()

    /** Swift's `albums(inGenre:)`. */
    fun albumsInGenre(genre: String): List<Album> = albumsByGenre[genre.lowercase()] ?: emptyList()

    /** Swift's `songs(inFolder:)`. */
    fun songsInFolder(folder: String): List<Track> = songsByFolder[folder] ?: emptyList()

    companion object {
        private var cachedTracks: List<Track>? = null
        private var built: LibraryIndex? = null

        /**
         * The index for a list of tracks, built once and kept while the same list is asked about.
         * The list is kept as a copy, so a list changed in place after it was asked about is not
         * taken for the same one. Comparing the same tracks costs one identity check each.
         */
        @Synchronized
        fun of(tracks: List<Track>): LibraryIndex {
            val index = built
            if (index != null && cachedTracks == tracks) return index
            val fresh = LibraryIndex(tracks)
            cachedTracks = tracks.toList()
            built = fresh
            return fresh
        }
    }
}

// Songs held more than once

/** Formats that keep the whole recording. Of two copies of a song, the lossless one is listed. */
private val losslessFormats = setOf(AudioFormat.flac, AudioFormat.wav, AudioFormat.aiff, AudioFormat.aif, AudioFormat.alac)

/**
 * The music menus without the songs a library holds more than once. A song comes in twice when
 * a folder is added and later the folder above it, when it comes from Nextcloud and is also kept
 * from the music server, or when it is both a file of the app's own and in the phone's own
 * library. Everything else keeps its place, and so does the copy that is listed. The copies left
 * out are not deleted: they are still in the library, and a playlist, the history or the place to
 * resume that names one still finds it.
 */
fun withoutCopies(tracks: List<Track>): List<Track> {
    val hidden = copyPlaces(tracks)
    if (hidden.isEmpty()) return tracks
    return tracks.filterIndexed { place, _ -> place !in hidden }
}

/** The songs `withoutCopies` leaves out, in the order they come in. */
fun songCopies(tracks: List<Track>): List<Track> {
    val hidden = copyPlaces(tracks)
    return tracks.filterIndexed { place, _ -> place in hidden }
}

/**
 * The songs a library holds more than once, found once for a list: the list with each song once,
 * and for each song held more than once, every copy of it. Deleting a song takes its copies too,
 * and what was played or rated on a copy counts for the one listed.
 */
class SongCopies(tracks: List<Track>) {
    /** Each song once, as `withoutCopies` lists it. */
    val listed: List<Track>

    /** The copy listed, by the id of each copy left out. */
    val listedAs: Map<TrackID, TrackID>

    /** Every copy of a song held more than once, the listed one first, by the id of each copy. */
    private val groups: Map<TrackID, List<Track>>

    init {
        val found = copyGroups(tracks)
        if (found.isEmpty()) {
            listed = tracks
            listedAs = emptyMap()
            groups = emptyMap()
        } else {
            val hidden = HashSet<Int>()
            val listedAs = HashMap<TrackID, TrackID>()
            val groups = HashMap<TrackID, List<Track>>()
            for (places in found) {
                val copies = places.map { tracks[it] }
                for ((rank, place) in places.withIndex()) {
                    groups[tracks[place].id] = copies
                    if (rank > 0) {
                        hidden.add(place)
                        listedAs[tracks[place].id] = copies[0].id
                    }
                }
            }
            listed = tracks.filterIndexed { place, _ -> place !in hidden }
            this.listedAs = listedAs
            this.groups = groups
        }
    }

    /** Every copy of the song a track is, the listed one first. A song held once is itself alone. */
    fun copies(of: Track): List<Track> = groups[of.id] ?: listOf(of)

    companion object {
        val none = SongCopies(emptyList())
    }
}

/**
 * Where the copies are in a list. Two tracks are one song when their artist (the album artist,
 * where there is one), album, disc, number and title are the same, leaving case aside. A song
 * with no number has to be the same size as well. Of the copies, the one listed is one that can
 * play, then a file of the app's own before one from the phone's own library, then lossless
 * before lossy, then the one that came first, which in the library is the one added first.
 * Audiobooks are left as they are, as parts of a book can share a title.
 */
private fun copyPlaces(tracks: List<Track>): Set<Int> {
    val hidden = HashSet<Int>()
    for (places in copyGroups(tracks)) hidden.addAll(places.drop(1))
    return hidden
}

/**
 * Each song held more than once, as the places of its copies in the list: the one listed first,
 * then the others in the order they come in. In the order the songs first come.
 */
private fun copyGroups(tracks: List<Track>): List<List<Int>> {
    data class Song(val artist: String, val album: String, val title: String, val disc: Int, val number: Int, val size: Long)
    fun rank(track: Track): Int =
        (if (track.available) 0 else 4) + (if (track.id.isFromPhoneLibrary) 2 else 0) + (if (track.format in losslessFormats) 0 else 1)
    // Where each song first comes, and where it comes again.
    val first = HashMap<Song, Int>()
    val again = HashMap<Int, MutableList<Int>>()
    for ((place, track) in tracks.withIndex()) {
        if (track.isAudiobook) continue
        val song = Song(
            artist = track.groupingArtist.lowercase(),
            album = track.album.lowercase(),
            title = track.title.lowercase(),
            disc = track.disc,
            number = track.trackNumber,
            size = if (track.trackNumber == 0) track.byteLength else 0,
        )
        val at = first[song]
        if (at != null) again.getOrPut(at) { mutableListOf() }.add(place) else first[song] = place
    }
    return again.keys.sorted().map { at ->
        val places = listOf(at) + (again[at] ?: emptyList())
        // The best, and of the best the one that came first, is listed.
        var best = at
        for (place in places.drop(1)) if (rank(tracks[place]) < rank(tracks[best])) best = place
        listOf(best) + places.filter { it != best }
    }
}
