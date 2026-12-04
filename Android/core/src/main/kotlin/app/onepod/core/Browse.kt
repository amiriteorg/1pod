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
