package app.onepod.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Ported from Native/OnePodCore/Sources/OnePodCore/Archive.swift.
//
// The Internet Archive's free recordings: LibriVox audiobooks, read by volunteers from books in
// the public domain, and music its artists and labels put there to be shared: live concerts and
// net labels. This file builds addresses and reads replies. The app's archive code sends them.

/** The two shelves 1Pod opens. Nothing else on the Archive is searched. */
@Serializable
enum class ArchiveShelf(val title: String) {
    books("LibriVox"),
    music("Live & Free Music");

    /**
     * What may be downloaded and kept. Concerts that may only be listened to on the site are left
     * out, as is anything that can only be borrowed.
     */
    internal val filter: String
        get() = when (this) {
            books -> "collection:librivoxaudio AND mediatype:audio"
            music -> "(collection:etree OR collection:netlabels) AND (mediatype:etree OR mediatype:audio) AND NOT collection:stream_only AND NOT access-restricted-item:true"
        }
}

/** A book or an album, as a list names it. */
@Serializable
data class ArchiveItem(val id: String, val title: String, val creator: String)

data class ArchiveFile(
    val name: String,
    val title: String,
    /** From 1, in the order they are heard. */
    val number: Int,
    val seconds: Int,
    val byteLength: Long,
) {
    val id: String get() = name
}

private const val archive = "https://archive.org"

/**
 * A search as the Archive reads one: every word has to be in the title, the author's name or the
 * subjects, whichever it is. Nothing typed can be read as a command. "gullivers" also finds
 * "Gulliver's", and the word still being typed finds those it begins.
 */
private fun archiveWords(term: String): String {
    class Word(val typed: String) {
        val plain = typed.replace("'", "")
    }
    val clean = SwiftText.characters(swiftLowercased(withoutAccents(term)).replace('\u2019', '\''))
        .joinToString("") { if (it == "'" || SwiftText.isLetterOrNumber(it)) it else " " }
    val words = clean.split(' ').map(::Word).filter { it.plain.isNotEmpty() }
    return words.mapIndexed { place, word ->
        val forms = mutableListOf(word.plain)
        if (word.typed != word.plain) {
            forms += "\"${word.typed}\""
        } else if (word.plain.endsWith("s") && word.plain.length > 3) {
            forms += "\"${word.plain.dropLast(1)}'s\""
        }
        if (place == words.size - 1 && word.plain.length > 2) forms += word.plain + "*"
        val any = "(" + forms.joinToString(" OR ") + ")"
        "(title:$any OR creator:$any OR subject:$any)"
    }.joinToString(" AND ")
}

/** The most downloaded on a shelf, or those a search finds by title, name or subject. */
fun archiveListURL(shelf: ArchiveShelf, term: String = "", limit: Int = 50): String? {
    var query = shelf.filter
    if (term.isNotEmpty()) {
        val words = archiveWords(term)
        if (words.isEmpty()) return null
        query += " AND $words"
    }
    return serverAddress(
        archive,
        "advancedsearch.php",
        listOf(
            "q" to query, "fl[]" to "identifier", "fl[]" to "title", "fl[]" to "creator",
            "sort[]" to "downloads desc", "rows" to limit.toString(), "page" to "1", "output" to "json",
        ),
    )
}

/** The Archive writes a field with one value as text and one with several as a list. The first is read. */
private fun JsonObject.oneOrMore(key: String): String? {
    fun text(value: JsonElement): String? = if (value is JsonPrimitive && value.isString && value.content != ReplyJSON.invalid) value.content else null
    return when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonArray -> value.map(::text).let { if (null in it) "" else it.firstOrNull() ?: "" }
        is JsonPrimitive -> text(value) ?: (if (value.isString) null else ReplyJSON.integral(value.content)?.toString()) ?: ""
        else -> ""
    }
}

private fun plainArchiveID(id: String): Boolean =
    id.isNotEmpty() && !id.startsWith(".") && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_." }

/** Null when the answer cannot be read. */
fun parseArchiveList(data: ByteArray): List<ArchiveItem>? {
    val docs = try {
        with(ReplyJSON) {
            parse(data).asObject().requiredObject("response").requiredArray("docs").map { element ->
                val entry = element.asObject()
                Triple(entry.optionalString("identifier"), entry.oneOrMore("title"), entry.oneOrMore("creator"))
            }
        }
    } catch (e: ReplyJSON.Mismatch) {
        return null
    }
    return docs.mapNotNull { (id, title, creator) ->
        if (id == null || !plainArchiveID(id)) return@mapNotNull null
        ArchiveItem(
            id = id,
            title = decodedEntities(trimmingWhitespacesAndNewlines(title ?: "")).ifEmpty { id },
            creator = decodedEntities(trimmingWhitespacesAndNewlines(creator ?: "")),
        )
    }
}

fun archiveItemURL(id: String): String? = if (plainArchiveID(id)) "$archive/metadata/$id" else null

fun archiveCoverURL(id: String): String? = if (plainArchiveID(id)) "$archive/services/img/$id" else null

fun archiveFileURL(id: String, file: ArchiveFile): String? {
    if (!plainArchiveID(id) || file.name.startsWith("/") || ".." in file.name.split('/')) return null
    return serverAddress(archive, "download/$id/${file.name}")
}

/** "1670.63" or "27:50" or "1:02:03", in seconds. */
private fun archiveSeconds(text: String): Int = (podcastDuration(text) ?: 0.0).toInt()

private class ArchiveEntry(
    val name: String?,
    val format: String?,
    val title: String?,
    val length: String?,
    val size: String?,
    val private: String?,
)

/** The files of an item, as the Archive lists them. Null when the answer cannot be read. */
private fun archiveEntries(data: ByteArray): List<ArchiveEntry>? = try {
    with(ReplyJSON) {
        parse(data).asObject().requiredArray("files").map { element ->
            val entry = element.asObject()
            ArchiveEntry(
                name = entry.optionalString("name"),
                format = entry.oneOrMore("format"),
                title = entry.oneOrMore("title"),
                length = entry.oneOrMore("length"),
                size = entry.oneOrMore("size"),
                private = entry.oneOrMore("private"),
            )
        }
    }
} catch (e: ReplyJSON.Mismatch) {
    null
}

/**
 * A book's or an album's recordings, in one format: the smaller MP3 for a book, which is speech,
 * and the better one for music. In the order of the file names, which is the order they are heard.
 */
fun parseArchiveFiles(data: ByteArray, shelf: ArchiveShelf): List<ArchiveFile>? {
    val files = archiveEntries(data) ?: return null
    val wanted = when (shelf) {
        ArchiveShelf.books -> listOf("64Kbps MP3", "128Kbps MP3", "VBR MP3", "MP3")
        ArchiveShelf.music -> listOf("VBR MP3", "320Kbps MP3", "256Kbps MP3", "192Kbps MP3", "128Kbps MP3", "MP3", "64Kbps MP3")
    }
    val open = files.filter { it.private != "true" && !it.name.isNullOrEmpty() }
    for (format in wanted) {
        val found = open.filter { it.format == format }
        if (found.isEmpty()) continue
        return found.sortedWith { a, b -> standardCompare(a.name ?: "", b.name ?: "") }.mapIndexed { place, entry ->
            val name = entry.name ?: ""
            ArchiveFile(
                name = name,
                title = decodedEntities(trimmingWhitespacesAndNewlines(entry.title ?: "")).ifEmpty { NSPath.deletingPathExtension(NSPath.lastPathComponent(name)) },
                number = place + 1,
                seconds = archiveSeconds(entry.length ?: ""),
                byteLength = maxOf(0, SwiftText.int64(entry.size ?: "") ?: 0),
            )
        }
    }
    return emptyList()
}

/**
 * The small picture of an item without one of its own is a drawing of its sound, four times as
 * wide as it is high. It says nothing in a list, so it is not taken for a cover.
 */
fun isArchiveCover(width: Int, height: Int): Boolean = width > 0 && width < height * 3L

/**
 * The picture an item was given: the one marked as its own, or its largest photograph. The PNG
 * files beside the recordings are drawings of their sound, and are passed over.
 */
fun archivePictureURL(id: String, data: ByteArray): String? {
    val files = archiveEntries(data) ?: return null
    fun largest(format: String): String? =
        files.filter { it.format == format && it.name?.contains("~") == false }
            .map { Pair(it.name ?: "", SwiftText.int64(it.size ?: "") ?: 0) }
            .filter { it.second < 12_000_000 }.maxByOrNull { it.second }?.first
    val name = largest("Item Image") ?: largest("JPEG") ?: return null
    return archiveFileURL(id, ArchiveFile(name = name, title = "", number = 0, seconds = 0, byteLength = 0))
}

/** A recording as a song that streams, so it can be heard before it is kept. */
fun archiveSong(item: ArchiveItem, file: ArchiveFile, shelf: ArchiveShelf): ServerSong = ServerSong(
    id = "archive/${item.id}/${file.name}",
    title = file.title,
    artist = item.creator.ifEmpty { shelf.title },
    album = item.title,
    albumArtist = "",
    track = file.number,
    disc = 1,
    seconds = file.seconds,
    suffix = "mp3",
    byteLength = file.byteLength,
)

/** Where a recording is filed in the library. A book goes under Audiobooks, which makes it one. */
fun archiveLibraryPath(item: ArchiveItem, file: ArchiveFile, shelf: ArchiveShelf): String =
    (if (shelf == ArchiveShelf.books) "Audiobooks/" else "") + serverLibraryPath(archiveSong(item, file, shelf))

/**
 * The names a recording is kept under. They come from the item, not from the file, so that every
 * part of a book or an album has the same ones and they stay together.
 */
fun archiveTags(item: ArchiveItem, file: ArchiveFile, shelf: ArchiveShelf): AudioTags {
    val by = item.creator.ifEmpty { shelf.title }
    return AudioTags(
        title = file.title, artist = by, album = item.title, albumArtist = by, disc = 1, trackNumber = file.number,
        genre = if (shelf == ArchiveShelf.books) "Audiobook" else null,
    )
}
