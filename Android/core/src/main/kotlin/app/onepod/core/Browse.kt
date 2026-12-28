package app.onepod.core

import java.text.Normalizer
import java.util.Locale

// Ported from Native/OnePodCore/Sources/OnePodCore/Browse.swift.

/**
 * Foundation's `folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)`, as far
 * as the JVM's Unicode tables go. Checked against Foundation on macOS 27 for every character of the
 * Basic Multilingual Plane and for letters with marks after them: 26 of 75,721 differ, all of them
 * characters newer than JDK 17's tables. Foundation folds case fully ("ß" is "ss",
 * "ﬁ" is "fi", "ς" is "σ"), and then takes accents off a letter only when the letter is below
 * U+0510: "Ö" is "o", but "が" keeps its voicing mark and a Hangul syllable stays whole.
 */
internal fun folded(text: String): String {
    if (text.all { it < '\u0080' }) return text.lowercase(Locale.ROOT)
    return withoutAccents(foldedCase(text))
}

private fun foldedCase(text: String): String {
    val out = StringBuilder(text.length)
    var index = 0
    while (index < text.length) {
        val point = text.codePointAt(index)
        index += Character.charCount(point)
        val one = String(Character.toChars(point))
        when {
            // The dotless i, and Cyrillic's rounded letter forms, stay as they are.
            point == 0x131 || point in 0x1C80..0x1C88 -> out.append(one)
            // A Greek letter with iota below folds to its small letter; the iota then goes with the accents.
            point != 0x345 && Normalizer.normalize(one, Normalizer.Form.NFD).contains('\u0345') -> out.append(one.lowercase(Locale.ROOT))
            // Through the capitals and back, which is full case folding: "ß" becomes "SS", then "ss".
            else -> out.append(one.lowercase(Locale.ROOT).uppercase(Locale.ROOT).lowercase(Locale.ROOT))
        }
    }
    return out.toString()
}

/** A combining mark, or a skin tone, which goes with the character before it. */
private fun isMark(point: Int): Boolean {
    val kind = Character.getType(point)
    return kind == Character.NON_SPACING_MARK.toInt() || kind == Character.COMBINING_SPACING_MARK.toInt() ||
        kind == Character.ENCLOSING_MARK.toInt() || point in 0x1F3FB..0x1F3FF
}

/**
 * Each character with the marks after it: a letter below U+0510 loses all of them, decomposed if
 * it has to be ("ạ" is "a"). Any other keeps them, as written, but for the first when that one is
 * below U+0510, which is what Foundation does.
 */
internal fun withoutAccents(text: String): String {
    val out = StringBuilder(text.length)
    var index = 0
    while (index < text.length) {
        val start = index
        val first = text.codePointAt(index)
        index += Character.charCount(first)
        while (index < text.length) {
            val mark = text.codePointAt(index)
            if (!isMark(mark)) break
            index += Character.charCount(mark)
        }
        val base = if (first < 0x80) first else Normalizer.normalize(text.substring(start, index), Normalizer.Form.NFD).codePointAt(0)
        if (base < 0x510) {
            out.appendCodePoint(base)
            continue
        }
        var rest = start + Character.charCount(first)
        if (rest < index && text.codePointAt(rest) < 0x510) rest += Character.charCount(text.codePointAt(rest))
        out.appendCodePoint(first).append(text, rest, index)
    }
    return out.toString()
}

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
 * a library of thousands. Plainly is as Swift compares Strings: by Unicode scalar, in one normal
 * form.
 */
internal fun <T> sortedByName(items: List<T>, name: (T) -> String): List<T> {
    val keys = items.map { canonicalForm(sortName(name(it))) }
    // sortedWith is stable, so equal names keep their order.
    return items.indices.sortedWith { lhs, rhs -> scalarCompare(keys[lhs], keys[rhs]) }.map { items[it] }
}

/**
 * The letter a name is found under in a list sorted by `sortName`: "B" for The Beatles, and "#" for
 * one that starts with a digit or a sign.
 */
fun indexLetter(name: String): String {
    val first = CharacterView.of(sortName(name)).prefix(1)
    // Swift's `Character.isLetter`: the first scalar is alphabetic.
    if (first.isEmpty() || !Character.isAlphabetic(first.codePointAt(0))) return "#"
    return CharacterView.of(first.uppercase(Locale.ROOT)).prefix(1)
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
        // Names are kept by canonical form, as a Swift Set or Dictionary of Strings keeps them: the
        // same name in another Unicode form is the same name, under the first spelling met.
        val seenArtists = HashSet<String>()
        artists = sortedByName(tracks.map { it.artist }.filter { seenArtists.add(canonicalForm(it)) }) { it }
        val grouped = groupAlbums(tracks)
        albums = sortedByName(grouped) { it.title }
        compilations = albums.filter { album ->
            album.artist.lowercase() in variousArtists || album.tracks.any { it.compilation }
        }

        val spellings = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        val byGenre = LinkedHashMap<String, MutableList<Track>>()
        for (track in songs) {
            if (track.genre.isEmpty()) continue
            val key = genreKey(track.genre)
            val counts = spellings.getOrPut(key) { LinkedHashMap() }
            val spelling = counts.keys.firstOrNull { sameText(it, track.genre) } ?: track.genre
            counts[spelling] = (counts[spelling] ?: 0) + 1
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
                if (track.genre.isNotEmpty() && genreKey(track.genre) !in keys) keys += genreKey(track.genre)
            }
            for (key in keys) albumsByGenre.getOrPut(key) { mutableListOf() } += album
        }
        this.albumsByGenre = albumsByGenre

        val byFolder = LinkedHashMap<String, MutableList<Track>>()
        val folderNames = LinkedHashMap<String, String>()
        for (track in tracks) {
            val key = canonicalForm(track.folder)
            folderNames.getOrPut(key) { track.folder }
            byFolder.getOrPut(key) { mutableListOf() } += track
        }
        // Within a folder, in the order of the files' names, with numbers by their value: 1, 2, 10.
        songsByFolder = byFolder.mapValues { (_, list) -> sortedByName(list) { it.relativePath } }
        folders = sortedByName(folderNames.values.toList()) { it }
    }

    /** Swift's `songs(inGenre:)`. */
    fun songsInGenre(genre: String): List<Track> = songsByGenre[genreKey(genre)] ?: emptyList()

    /** Swift's `albums(inGenre:)`. */
    fun albumsInGenre(genre: String): List<Album> = albumsByGenre[genreKey(genre)] ?: emptyList()

    /** Swift's `songs(inFolder:)`. */
    fun songsInFolder(folder: String): List<Track> = songsByFolder[canonicalForm(folder)] ?: emptyList()

    /** Swift's `genre.lowercased()` as a dictionary key: spellings that differ in case or Unicode form are one. */
    private fun genreKey(genre: String): String = canonicalForm(genre.lowercase())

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
            // By canonical form, as Swift's Strings compare: an accent written apart is the same name.
            artist = canonicalForm(track.groupingArtist.lowercase()),
            album = canonicalForm(track.album.lowercase()),
            title = canonicalForm(track.title.lowercase()),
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
