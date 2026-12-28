package app.onepod.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.math.abs

// Ported from Native/OnePodCore/Sources/OnePodCore/Audiobooks.swift.

// Audiobooks: .m4b files (with embedded chapters), multi-file audiobook folders, and
// audiobooks from the phone's own music library. Kept separate from Music menus,
// with per-book resume bookmarks and adjustable playback speed.

/** Playback speed options for audiobooks. */
@Serializable
enum class AudiobookSpeed(val rate: Float, val title: String) {
    x1_0(1.0f, "1.0×"),
    x1_25(1.25f, "1.25×"),
    x1_5(1.5f, "1.5×"),
    x1_75(1.75f, "1.75×"),
    x2_0(2.0f, "2.0×");

    val next: AudiobookSpeed get() = entries[(ordinal + 1) % entries.size]
}

/** One chapter marker inside a single-file audiobook such as an `.m4b`. */
@Serializable
data class AudioChapter(val title: String, val start: Double, val duration: Double = 0.0) {
    companion object {
        /** As Swift's init does: a negative start or length counts as 0. */
        fun of(title: String, start: Double, duration: Double = 0.0) = AudioChapter(title, swiftMax(0.0, start), swiftMax(0.0, duration))
    }
}

/** Stable identifier for one audiobook on the navigation stack and in bookmarks. */
@Serializable
data class BookKey(val author: String, val title: String) {
    /** Stable dictionary key for storing resume bookmarks on disk. */
    val storageKey: String get() = swiftLowercased(author) + "\u001F" + swiftLowercased(title)
}

/** One audiobook: either a single `.m4b` file or a multi-part folder of audio chapters. */
data class Audiobook(val key: BookKey, val title: String, val author: String, val tracks: List<Track>)

/** Where the listener stopped in an audiobook, so returning to it picks up at the same spot. */
@Serializable(with = AudiobookBookmarkSerializer::class)
data class AudiobookBookmark(
    val trackID: TrackID,
    val position: Double,
    val duration: Double,
    val updatedAtMillis: Long,
    /** The book was heard to its end, or marked so. Starting it again clears this. */
    val finished: Boolean = false,
) {
    /** True when the listener is part way through the book rather than at the very start or end. */
    val isResumable: Boolean
        get() {
            if (finished || !(position >= 3)) return false
            if (duration > 15 && position >= duration - 5) return false
            return true
        }

    companion object {
        /** As Swift's init does: a negative position, length or time counts as 0. */
        fun of(trackID: TrackID, position: Double, duration: Double, updatedAtMillis: Long, finished: Boolean = false) =
            AudiobookBookmark(trackID, swiftMax(0.0, position), swiftMax(0.0, duration), maxOf(0L, updatedAtMillis), finished)
    }
}

@Serializable
private class AudiobookBookmarkSurrogate(
    val trackID: TrackID,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val updatedAtMillis: Long = 0,
    val finished: Boolean = false,
)

/** Bookmarks saved before books could be finished have no such mark, and still open. A missing number is 0, a negative one counts as 0. */
object AudiobookBookmarkSerializer : KSerializer<AudiobookBookmark> {
    override val descriptor: SerialDescriptor = AudiobookBookmarkSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: AudiobookBookmark) = encoder.encodeSerializableValue(
        AudiobookBookmarkSurrogate.serializer(),
        AudiobookBookmarkSurrogate(value.trackID, value.position, value.duration, value.updatedAtMillis, value.finished),
    )

    override fun deserialize(decoder: Decoder): AudiobookBookmark {
        val saved = decoder.decodeSerializableValue(AudiobookBookmarkSurrogate.serializer())
        return AudiobookBookmark.of(saved.trackID, saved.position, saved.duration, saved.updatedAtMillis, saved.finished)
    }
}

typealias AudiobookBookmarks = Map<String, AudiobookBookmark>

/**
 * The bookmark for a book playing at a place. A finished book whose last part stays loaded at its
 * end is still finished; one that is playing anywhere else has been started again.
 */
fun bookmarkNoting(old: AudiobookBookmark?, track: TrackID, position: Double, duration: Double, atMillis: Long): AudiobookBookmark {
    if (old != null && old.finished && duration > 0 && position >= duration - 5) return old
    // One that has not moved was heard when it was heard, however late it is noted again.
    if (old != null && !old.finished && old.trackID == track && abs(old.position - position) < 0.5) {
        return if (duration > 0) old.copy(duration = duration) else old
    }
    return AudiobookBookmark.of(track, position, duration, atMillis)
}

/** Where a book goes on: a part, by its place in the book, and the time in it. */
data class BookPlace(val part: Int, val position: Double)

/**
 * Where a book goes on from its bookmark, or null when it starts from the beginning. Left in the
 * first seconds of a later part, it goes on there; left in the last seconds of a part, at the next.
 */
fun resumePlace(book: Audiobook, bookmark: AudiobookBookmark?): BookPlace? {
    if (bookmark == null || bookmark.finished) return null
    val part = book.tracks.indexOfFirst { it.id == bookmark.trackID }
    if (part < 0) return null
    if (bookmark.isResumable) return BookPlace(part, bookmark.position)
    if (bookmark.position < 3) return if (part > 0) BookPlace(part, bookmark.position) else null
    return if (part + 1 in book.tracks.indices) BookPlace(part + 1, 0.0) else null
}

/**
 * The books as the Audiobooks page lists them: those being read first, the one read last on top,
 * then those not begun, then the finished ones, each in the order given.
 */
fun booksByUse(books: List<Audiobook>, bookmarks: AudiobookBookmarks): List<Audiobook> {
    fun going(book: Audiobook): Long? {
        val mark = bookmarks[book.key.storageKey] ?: return null
        return if (resumePlace(book, mark) != null) mark.updatedAtMillis else null
    }
    fun done(book: Audiobook): Boolean = bookmarks[book.key.storageKey]?.finished == true
    // A stable sort, so books read at the same moment stay in the order given.
    val begun = books.mapNotNull { book -> going(book)?.let { Pair(it, book) } }.sortedByDescending { it.first }.map { it.second }
    val rest = books.filter { going(it) == null }
    return begun + rest.filter { !done(it) } + rest.filter { done(it) }
}

/**
 * Groups audiobook tracks into books. Single-file `.m4b` tracks with generic album names
 * use their own title as the book title; multi-file folders stay together under their album
 * or folder name, ordered by disc, track number, and path.
 */
fun groupAudiobooks(tracks: List<Track>): List<Audiobook> {
    // Swift's dictionary takes two keys that are canonically equivalent for one, and keeps the first.
    val keys = HashMap<Pair<String, String>, BookKey>()
    val buckets = HashMap<BookKey, MutableList<Track>>()
    val order = ArrayList<BookKey>()

    for (track in tracks) {
        if (!(track.isAudiobook && track.available)) continue
        val found = audiobookKey(track)
        val key = keys.getOrPut(Pair(canonicalForm(found.author), canonicalForm(found.title))) {
            order.add(found)
            found
        }
        buckets.getOrPut(key) { mutableListOf() }.add(track)
    }

    val books = order.map { key ->
        val parts = (buckets[key] ?: emptyList<Track>()).sortedWith { lhs, rhs ->
            when {
                lhs.disc != rhs.disc -> lhs.disc.compareTo(rhs.disc)
                lhs.trackNumber != rhs.trackNumber -> lhs.trackNumber.compareTo(rhs.trackNumber)
                else -> {
                    val pathOrder = standardCompare(lhs.relativePath, rhs.relativePath)
                    if (pathOrder != 0) pathOrder else standardCompare(lhs.title, rhs.title)
                }
            }
        }
        Audiobook(key = key, title = key.title, author = key.author, tracks = parts)
    }

    return books.sortedWith { lhs, rhs ->
        val titleOrder = standardCompare(lhs.title, rhs.title)
        if (titleOrder != 0) titleOrder else standardCompare(lhs.author, rhs.author)
    }
}

/**
 * Album names that say nothing about which book a track is. "iTunes audiobooks" is the folder the
 * iPhone files books from its iTunes library under; the phone library's own name for that folder
 * belongs here too, once the Android library has one.
 */
private val genericAlbums = setOf("", "Loose files", "Untitled", "Unknown album", "Audiobooks", "iTunes audiobooks")

/** Computes the `BookKey` that identifies which audiobook a track belongs to. */
fun audiobookKey(track: Track): BookKey {
    val author = track.groupingArtist.ifEmpty { "Unknown artist" }
    val title = if (track.album !in genericAlbums) {
        track.album
    } else {
        val parts = splitCharacters(track.relativePath, "/")
        if (parts.size >= 3 && parts[0] == "Audiobooks") parts[1] else track.title.ifEmpty { "Untitled" }
    }
    return BookKey(author = author, title = title)
}

/**
 * Relative path for a file imported through Add audiobook or Add audiobook folder.
 * Ensures it stays under `Audiobooks/` so MP3/M4A/FLAC audiobooks stay separate from Music.
 */
fun audiobookRelativePath(pickedPath: String): String {
    val trimmed = pickedPath.trim('/')
    if (CharacterView.of(swiftLowercased(trimmed)).hasPrefix(CharacterView.of("audiobooks/"))) {
        return "Audiobooks/" + trimmed.substring(CharacterView.of(trimmed).start("audiobooks/".length))
    }
    return "Audiobooks/" + trimmed.ifEmpty { "Untitled" }
}

/** Index of the active chapter at `position`, assuming chapters are sorted by start time. */
fun chapterIndex(position: Double, chapters: List<AudioChapter>): Int? {
    if (chapters.isEmpty()) return null
    var active = 0
    for ((index, chapter) in chapters.withIndex()) {
        if (chapter.start <= position + 0.05) {
            active = index
        } else {
            break
        }
    }
    return active
}

/**
 * Target timestamp for chapter skip (`delta > 0` next chapter, `delta < 0` restart chapter or previous).
 * Returns null when past the last chapter.
 */
fun chapterSkipTarget(position: Double, delta: Int, chapters: List<AudioChapter>): Double? {
    if (chapters.isEmpty() || delta == 0) return null
    val current = chapterIndex(position, chapters) ?: return null
    if (delta < 0) {
        // Past 3 seconds into the chapter, Previous restarts the current chapter.
        if (position - chapters[current].start > 3) {
            return chapters[current].start
        }
        return chapters[maxOf(0, current - 1)].start
    }
    val next = current + 1
    if (next !in chapters.indices) return null
    return chapters[next].start
}

/**
 * Whether playing on from one place to another went over the start of the next chapter. A jump there
 * is not playing on.
 */
fun playedIntoNextChapter(from: Double, to: Double, chapters: List<AudioChapter>): Boolean {
    if (!(to > from) || !(to - from < 2)) return false
    val before = chapterIndex(from, chapters) ?: return false
    val after = chapterIndex(to, chapters) ?: return false
    return after == before + 1
}

/** Short right-hand hint for one audiobook row on the Audiobooks menu. */
fun audiobookRowHint(book: Audiobook, bookmark: AudiobookBookmark?): String {
    if (bookmark?.finished == true) return "Finished"
    if (book.tracks.size > 1) {
        resumePlace(book, bookmark)?.let { return "Part ${it.part + 1}/${book.tracks.size}" }
    }
    if (book.tracks.size <= 1 && bookmark != null && bookmark.isResumable) {
        if (bookmark.duration > 0) {
            // Swift's `rounded()` takes a half away from zero; the share here is never negative.
            val pct = Math.round((bookmark.position / bookmark.duration) * 100)
            if (pct > 0 && pct < 100) return "$pct%"
        }
        return formatBookClock(bookmark.position)
    }
    if (book.tracks.size > 1) return "${book.tracks.size} parts"
    return book.tracks.firstOrNull()?.format?.label ?: "›"
}

/** Formats `H:MM:SS` for long audiobooks and `M:SS` for shorter ones. */
fun formatBookClock(seconds: Double): String {
    if (!seconds.isFinite() || !(seconds >= 0)) return "0:00"
    val total = Math.floor(seconds).toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    fun two(value: Long) = value.toString().padStart(2, '0')
    if (hours > 0) {
        return "$hours:${two(minutes)}:${two(secs)}"
    }
    return "$minutes:${two(secs)}"
}
