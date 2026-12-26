package app.onepod.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.StandardOpenOption

// Ported from Native/OnePodCore/Sources/OnePodCore/TagReader.swift.

/** A picture read out of a file or found beside it. Compared by its bytes. */
class EmbeddedArtwork private constructor(val mime: String, val bytes: ByteArray) {
    companion object {
        /** The largest picture read out of a file. What is kept for the menus is far smaller: see `shrunkCover`. */
        const val maxBytes = 20_000_000

        private val allowed = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp", "image/tiff", "image/heic", "image/avif")

        /**
         * Null when the bytes are too many or are not a picture. Taggers write "image/jpg", "JPG",
         * or nothing at all, so the picture's own first bytes say what it is.
         */
        fun of(mime: String, bytes: ByteArray): EmbeddedArtwork? {
            if (bytes.size >= maxBytes) return null
            val declared = trimmingWhitespacesAndNewlines(mime).lowercase()
            val kind = kind(bytes) ?: declared.takeIf { it in allowed } ?: return null
            return EmbeddedArtwork(kind, bytes)
        }

        internal fun kind(bytes: ByteArray): String? {
            val head = IntArray(minOf(12, bytes.size)) { bytes[it].toInt() and 0xFF }
            fun starts(vararg prefix: Int) = head.size >= prefix.size && prefix.indices.all { head[it] == prefix[it] }
            fun at(from: Int, vararg values: Int) = head.size >= from + values.size && values.indices.all { head[from + it] == values[it] }
            if (starts(0xFF, 0xD8, 0xFF)) return "image/jpeg"
            if (starts(0x89, 0x50, 0x4E, 0x47)) return "image/png"
            if (starts(0x47, 0x49, 0x46, 0x38)) return "image/gif"
            if (head.size >= 12 && at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)) return "image/webp"
            if (head.size >= 12 && at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code)) {
                val brand = String(CharArray(4) { head[8 + it].toChar() })
                if (brand.startsWith("avi")) return "image/avif"
                if (brand in setOf("heic", "heix", "mif1", "msf1", "hevc")) return "image/heic"
            }
            if (starts(0x49, 0x49, 0x2A, 0x00) || starts(0x4D, 0x4D, 0x00, 0x2A)) return "image/tiff"
            if (head.size >= 10 && starts(0x42, 0x4D) && (6 until 10).all { head[it] == 0 }) return "image/bmp"
            return null
        }
    }

    override fun equals(other: Any?): Boolean = other is EmbeddedArtwork && other.mime == mime && other.bytes.contentEquals(bytes)
    override fun hashCode(): Int = 31 * mime.hashCode() + bytes.contentHashCode()
    override fun toString(): String = "EmbeddedArtwork($mime, ${bytes.size} bytes)"
}

/** A picture's width and height, in pixels. */
data class PictureSize(val width: Int, val height: Int)

/**
 * What the phone does with pictures, for `shrunkCover`. On the iPhone this is ImageIO, which
 * the package calls itself. Here the app installs one in `Pictures.installed`. Until it does,
 * covers are kept as they are, as the Swift keeps them where there is no ImageIO.
 */
interface Pictures {
    /** The picture's size, or null when the bytes cannot be read as a picture. */
    fun size(bytes: ByteArray): PictureSize?

    /**
     * The picture scaled to fit `maxPixel` on its longer side, never enlarged, turned upright as
     * its orientation says, and saved as a JPEG at `quality` (0 to 1). Null when that fails.
     */
    fun scaledJPEG(bytes: ByteArray, maxPixel: Int, quality: Double): ByteArray?

    companion object {
        /** Filled in by the app when it starts. */
        @Volatile
        var installed: Pictures? = null
    }
}

/**
 * A cover made small enough to keep one for every song: scaled to fit `maxPixel` and saved as
 * a JPEG. A picture that is small already is handed back untouched, and so is anything that
 * cannot be read as a picture.
 */
fun shrunkCover(artwork: EmbeddedArtwork, maxPixel: Int = 600): EmbeddedArtwork {
    val pictures = Pictures.installed ?: return artwork
    val size = pictures.size(artwork.bytes) ?: return artwork
    val plain = artwork.mime == "image/jpeg" || artwork.mime == "image/png"
    if (plain && maxOf(size.width, size.height) <= maxPixel && artwork.bytes.size <= 200_000) return artwork
    val out = pictures.scaledJPEG(artwork.bytes, maxPixel, 0.85) ?: return artwork
    val small = EmbeddedArtwork.of("image/jpeg", out) ?: return artwork
    if (plain && small.bytes.size >= artwork.bytes.size) return artwork
    return small
}

data class AudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val disc: Int? = null,
    val trackNumber: Int? = null,
    val artwork: EmbeddedArtwork? = null,
    val genre: String? = null,
    /** The tagger marked the song as part of a compilation of several artists. */
    val compilation: Boolean? = null,
)

fun sniffFormat(header: ByteArray, filename: String): AudioFormat? {
    fun at(from: Int, text: String) = header.size >= from + text.length && text.indices.all { header[from + it] == text[it].code.toByte() }
    if (header.size >= 4) {
        if (at(0, "fLaC")) return AudioFormat.flac
        if (at(0, "ID3")) {
            // Some programs glue an ID3 tag onto files that are not MP3. The name says which those are.
            val named = AudioFormat.fromExtension(NSPath.pathExtension(filename))
            return if (named == AudioFormat.flac || named == AudioFormat.aac) named else AudioFormat.mp3
        }
        if (at(0, "OggS")) return AudioFormat.ogg
        if (at(0, "RIFF") && header.size >= 12 && at(8, "WAVE")) return AudioFormat.wav
        if (at(0, "FORM") && header.size >= 12) {
            if (at(8, "AIFF") || at(8, "AIFC")) return AudioFormat.aiff
        }
        if (header.size >= 8 && at(4, "ftyp")) {
            val named = AudioFormat.fromExtension(NSPath.pathExtension(filename))
            if (named == AudioFormat.m4b) return AudioFormat.m4b
            if (header.size >= 12 && at(8, "M4B ")) return AudioFormat.m4b
            return AudioFormat.m4a
        }
        if (header.size >= 2 && header.u(0) == 0xFF && header.u(1) and 0xE0 == 0xE0) {
            // Raw AAC (ADTS) shares the frame sync. Its layer bits are zero, which no MP3 frame has.
            return if (header.u(1) and 0x06 == 0) AudioFormat.aac else AudioFormat.mp3
        }
    }
    return AudioFormat.fromExtension(NSPath.pathExtension(filename))
}

fun readTags(prefix: ByteArray): AudioTags =
    parseTags(MemoryBytes(prefix.copyOf(minOf(prefix.size, 4 * 1024 * 1024))))

/**
 * Reads a file's tags wherever in it they are, and nothing else. Only the parts that hold tags
 * are read, so a file of any size costs the same.
 */
fun readTags(file: File): AudioTags {
    val bytes = FileBytes.open(file) ?: return AudioTags()
    try {
        return parseTags(bytes)
    } finally {
        bytes.close()
    }
}

/** The most that is read for any one tag. A cover larger than this is not a cover. */
private const val tagReadLimit = 24 * 1024 * 1024

/** A file or a piece of one, read by position. Positions are Longs, so a file past 2 GB reads as any other. */
private interface ByteSource {
    val size: Long

    /** Up to `count` bytes from `position`. Fewer at the end, none past it. */
    fun read(position: Long, count: Long): ByteArray
}

private class MemoryBytes(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, count: Long): ByteArray {
        if (position < 0 || count <= 0 || position >= bytes.size) return ByteArray(0)
        val end = if (count >= bytes.size - position) bytes.size else (position + count).toInt()
        return bytes.copyOfRange(position.toInt(), end)
    }
}

private class FileBytes private constructor(private val channel: FileChannel, override val size: Long) : ByteSource {
    companion object {
        fun open(file: File): FileBytes? = try {
            val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)
            try {
                FileBytes(channel, channel.size())
            } catch (error: Exception) {
                channel.close()
                throw error
            }
        } catch (_: Exception) {
            null
        }
    }

    fun close() {
        try { channel.close() } catch (_: Exception) {}
    }

    override fun read(position: Long, count: Long): ByteArray {
        if (position < 0 || count <= 0 || position >= size) return ByteArray(0)
        val wanted = minOf(count, size - position, Int.MAX_VALUE.toLong()).toInt()
        val buffer = ByteBuffer.allocate(wanted)
        try {
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, position + buffer.position()) < 0) break
            }
        } catch (_: Exception) {
            return ByteArray(0)
        }
        return if (buffer.position() == wanted) buffer.array() else buffer.array().copyOf(buffer.position())
    }
}

/** A picture and what the tag says it is of. 3 is the front cover. */
private class Picture(val kind: Int, val art: EmbeddedArtwork)

/**
 * What has been found so far. The first tag to name a thing wins, except that a front cover
 * replaces a picture of something else. One reading's own helper, so its fields change in place.
 */
private class Found {
    var title: String? = null
    var artist: String? = null
    var album: String? = null
    var albumArtist: String? = null
    var disc: Int? = null
    var trackNumber: Int? = null
    var artwork: EmbeddedArtwork? = null
    var genre: String? = null
    var compilation: Boolean? = null
    var pictureKind: Int? = null

    val tags: AudioTags
        get() = AudioTags(title, artist, album, albumArtist, disc, trackNumber, artwork, genre, compilation)

    fun take(picture: Picture?) {
        if (picture != null) keep(picture)
    }

    /** The front cover wins. Without one, the first picture in the file is used. */
    private fun keep(found: Picture) {
        if (pictureKind == null || (found.kind == 3 && pictureKind != 3)) {
            artwork = found.art
            pictureKind = found.kind
        }
    }

    /** Fills what is still missing from another tag in the same file. */
    fun fill(other: Found) {
        title = nonEmpty(title) ?: other.title
        artist = nonEmpty(artist) ?: other.artist
        album = nonEmpty(album) ?: other.album
        albumArtist = nonEmpty(albumArtist) ?: other.albumArtist
        trackNumber = trackNumber ?: other.trackNumber
        disc = disc ?: other.disc
        genre = nonEmpty(genre) ?: other.genre
        compilation = compilation ?: other.compilation
        other.artwork?.let { take(Picture(other.pictureKind ?: 0, it)) }
    }
}

private fun parseTags(source: ByteSource): AudioTags {
    val head = source.read(0, 16)
    if (head.size < 4) return AudioTags()
    var found: Found
    if (ascii(head, 0, 3) == "ID3" && head.size >= 10) {
        val end = id3Length(head).toLong()
        found = readID3(source.read(0, minOf(end, tagReadLimit.toLong())))
        if (ascii(source.read(end, 4), 0, 4) == "fLaC") {
            val flac = readFLAC(source, end)
            flac.fill(found)
            return flac.tags
        }
        found.fill(readTail(source))
    } else if (ascii(head, 0, 4) == "fLaC") {
        found = readFLAC(source, 0)
    } else if (head.size >= 12 && ascii(head, 4, 8) == "ftyp") {
        found = readMP4(source)
    } else if (head.size >= 12 && ascii(head, 0, 4) in setOf("RIFF", "RF64") && ascii(head, 8, 12) == "WAVE") {
        found = readChunks(source, littleEndian = true)
    } else if (head.size >= 12 && ascii(head, 0, 4) == "FORM" && ascii(head, 8, 11) == "AIF") {
        found = readChunks(source, littleEndian = false)
    } else if (ascii(head, 0, 4) == "OggS") {
        found = readOgg(source)
    } else {
        found = readTail(source)
    }
    return found.tags
}

/**
 * How long a file plays, in seconds, read from its header. Exact for everything but an MP3 with
 * no length in it, which is worked out from its bit rate. Null when the file does not say.
 * It is quick enough to ask before a page that shows it is drawn.
 */
fun audioDuration(file: File): Double? {
    val bytes = FileBytes.open(file) ?: return null
    try {
        return duration(bytes)?.takeIf { it.isFinite() && it > 0 && it < 1_000_000 }
    } finally {
        bytes.close()
    }
}

internal fun audioDuration(data: ByteArray): Double? =
    duration(MemoryBytes(data))?.takeIf { it.isFinite() && it > 0 && it < 1_000_000 }

private fun duration(source: ByteSource): Double? {
    val head = source.read(0, 16)
    if (head.size < 12) return null
    var start = 0L
    if (ascii(head, 0, 3) == "ID3") start = id3Length(head).toLong()
    if (ascii(source.read(start, 4), 0, 4) == "fLaC") {
        val info = source.read(start + 8, 34)
        if (info.size < 18) return null
        val rate = (info.u(10) shl 12) or (info.u(11) shl 4) or (info.u(12) shr 4)
        val samples = ((info.u(13) and 0x0F).toLong() shl 32) or uint32(info, 14)
        return if (rate > 0 && samples > 0) samples.toDouble() / rate else null
    }
    if (ascii(head, 4, 8) == "ftyp") {
        var position = 0L
        var seen = 0
        while (position + 8 <= source.size && seen < 400) {
            seen += 1
            val box = source.read(position, 16)
            if (box.size < 8) return null
            var size = uint32(box, 0)
            if (size == 1L && box.size == 16) size = uint64Clamped(box, 8)
            if (size == 0L) size = source.size - position
            if (size < 8 || size > source.size - position) return null
            if (ascii(box, 4, 8) == "moov") {
                // The movie header is the first box inside.
                val movie = source.read(position + 8, 48)
                if (ascii(movie, 4, 8) != "mvhd" || movie.size != 48) return null
                val long = movie.u(8) == 1
                val scale = uint32(movie, if (long) 28 else 20)
                val length = if (long) uint64Clamped(movie, 32) else uint32(movie, 24)
                return if (scale > 0) length.toDouble() / scale.toDouble() else null
            }
            position += size
        }
        return null
    }
    val wav = ascii(head, 0, 4) in setOf("RIFF", "RF64") && ascii(head, 8, 12) == "WAVE"
    if (wav || (ascii(head, 0, 4) == "FORM" && ascii(head, 8, 11) == "AIF")) {
        var position = 12L
        var seen = 0
        var byteRate = 0L
        while (position + 8 <= source.size && seen < 400) {
            seen += 1
            val chunk = source.read(position, 8 + 18)
            if (chunk.size < 8) return null
            val length = if (wav) int32LE(chunk, 4) else uint32(chunk, 4)
            val id = ascii(chunk, 0, 4)
            if (wav && id == "fmt " && chunk.size >= 20) byteRate = int32LE(chunk, 16)
            if (wav && id == "data") {
                return if (byteRate > 0) minOf(length, source.size - position - 8).toDouble() / byteRate.toDouble() else null
            }
            if (!wav && id == "COMM" && chunk.size >= 26) {
                val frames = uint32(chunk, 10)
                // The sample rate is an eighty-bit float. Only whole rates are in use.
                val exponent = (((chunk.u(16) and 0x7F) shl 8) or chunk.u(17)) - 16383
                val mantissa = uint64(chunk, 18).toULong()
                if (exponent !in 0 until 63) return null
                val rate = (mantissa shr (63 - exponent)).toDouble()
                return if (rate > 0) frames.toDouble() / rate else null
            }
            if (length >= source.size) return null
            position += 8 + length + length % 2
        }
        return null
    }
    if (ascii(head, 0, 4) == "OggS") {
        val first = source.read(0, 27 + 255 + 64)
        if (first.size <= 28) return null
        val body = 27 + first.u(26)
        var rate = 48_000L
        var skip = 0L
        if (ascii(first, body, body + 8) == "OpusHead" && first.size >= body + 12) {
            skip = (first.u(body + 10) or (first.u(body + 11) shl 8)).toLong()
        } else if (ascii(first, body + 1, body + 7) == "vorbis") {
            rate = int32LE(first, body + 12)
        } else {
            return null
        }
        // The last page says how many samples there were.
        val length = minOf(source.size, 70_000L)
        val tail = source.read(source.size - length, length)
        var at = tail.size - 27
        while (at >= 0) {
            if (tail.u(at) == 0x4F && ascii(tail, at, at + 4) == "OggS") {
                var samples = 0L
                for (index in (at + 13) downTo (at + 6)) samples = (samples shl 8) or tail.u(index).toLong()
                // Read as unsigned: anything past 2^50 is not a real count.
                val counted = samples >= 0 && samples < (1L shl 50)
                return if (rate > 0 && counted) (samples - skip).toDouble() / rate.toDouble() else null
            }
            at -= 1
        }
        return null
    }
    return mp3Duration(source, start)
}

private fun mp3Duration(source: ByteSource, start: Long): Double? {
    val bytes = source.read(start, 16L * 1024)
    var at = 0
    while (at + 4 < bytes.size) {
        if (bytes.u(at) != 0xFF || bytes.u(at + 1) and 0xE0 != 0xE0) {
            at += 1
            continue
        }
        val version = (bytes.u(at + 1) shr 3) and 3
        val layer = (bytes.u(at + 1) shr 1) and 3
        val rateIndex = bytes.u(at + 2) shr 4
        val sampleIndex = (bytes.u(at + 2) shr 2) and 3
        if (version == 1 || layer != 1 || rateIndex <= 0 || rateIndex >= 15 || sampleIndex >= 3) {
            at += 1
            continue
        }
        val first = version == 3
        val rates = if (first) mpeg1Rates else mpeg2Rates
        val sampleRate = intArrayOf(44_100, 48_000, 32_000)[sampleIndex] / (if (first) 1 else if (version == 2) 2 else 4)
        val mono = bytes.u(at + 3) shr 6 == 3
        val perFrame = if (first) 1152 else 576
        val xing = at + 4 + (if (first) (if (mono) 17 else 32) else (if (mono) 9 else 17))
        if (ascii(bytes, xing, xing + 4) in setOf("Xing", "Info") && xing + 12 <= bytes.size && bytes.u(xing + 7) and 1 != 0) {
            return uint32(bytes, xing + 8).toDouble() * perFrame.toDouble() / sampleRate.toDouble()
        }
        if (ascii(bytes, at + 36, at + 40) == "VBRI" && at + 54 <= bytes.size) {
            return uint32(bytes, at + 50).toDouble() * perFrame.toDouble() / sampleRate.toDouble()
        }
        // A chance pair of bytes looks like a frame. A real one is followed by another.
        val length = (if (first) 144 else 72) * rates[rateIndex] * 1000 / sampleRate + ((bytes.u(at + 2) shr 1) and 1)
        if (at + length + 1 < bytes.size && (bytes.u(at + length) != 0xFF || bytes.u(at + length + 1) and 0xE0 != 0xE0)) {
            at += 1
            continue
        }
        return (source.size - start - at).toDouble() * 8 / (rates[rateIndex] * 1000).toDouble()
    }
    return null
}

private val mpeg1Rates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val mpeg2Rates = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

data class DescribedTrack(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val disc: Int,
    val trackNumber: Int,
    val folder: String,
    val genre: String = "",
    val compilation: Boolean = false,
)

fun describeTrack(relativePath: String, tags: AudioTags): DescribedTrack {
    val filename = NSPath.lastPathComponent(relativePath)
    val stem = NSPath.deletingPathExtension(filename)
    val folder = if (relativePath.contains("/")) NSPath.deletingLastPathComponent(relativePath) else "Loose files"
    val tagged = tags.album
    val album = when {
        tagged != null && tagged.isNotEmpty() -> tagged
        folder == "Loose files" -> "Loose files"
        else -> NSPath.lastPathComponent(folder)
    }
    return DescribedTrack(
        title = nonEmpty(tags.title) ?: stem,
        artist = nonEmpty(tags.artist) ?: "Unknown artist",
        album = album,
        albumArtist = nonEmpty(tags.albumArtist) ?: "",
        disc = tags.disc ?: 1,
        trackNumber = tags.trackNumber ?: 0,
        folder = folder,
        genre = nonEmpty(tags.genre) ?: "",
        compilation = tags.compilation ?: false,
    )
}

fun groupAlbums(tracks: List<Track>): List<Album> {
    val buckets = LinkedHashMap<AlbumKey, MutableList<Track>>()
    for (track in tracks) {
        buckets.getOrPut(AlbumKey(track.groupingArtist, track.album)) { mutableListOf() } += track
    }
    val albums = buckets.map { (key, songs) ->
        val sorted = songs.sortedWith { lhs, rhs ->
            when {
                lhs.disc != rhs.disc -> lhs.disc.compareTo(rhs.disc)
                lhs.trackNumber != rhs.trackNumber -> lhs.trackNumber.compareTo(rhs.trackNumber)
                else -> standardCompare(lhs.title, rhs.title)
            }
        }
        Album(key, key.title, key.artist, sorted)
    }
    return albums.sortedWith { lhs, rhs ->
        if (!sameText(lhs.artist, rhs.artist)) standardCompare(lhs.artist, rhs.artist) else standardCompare(lhs.title, rhs.title)
    }
}

/**
 * A genre as taggers write it, made readable: the old numbered list ("(17)", "17", "(17)Rock"),
 * "RX" and "CR", and several genres in one field, of which the first is kept.
 */
fun cleanGenre(raw: String): String? {
    var text = raw.split('\u0000', ';').map(::trimmingWhitespacesAndNewlines).firstOrNull { it.isNotEmpty() } ?: return null
    // "(17)Rock": the name after the number is the one meant.
    if (text.startsWith("(")) {
        val close = text.indexOf(')')
        if (close >= 0) {
            val inside = text.substring(1, close)
            val rest = trimmingWhitespaces(text.substring(close + 1))
            if (rest.isNotEmpty() && !rest.startsWith("(")) return rest
            text = inside
        }
    }
    when (text.uppercase()) {
        "RX" -> return "Remix"
        "CR" -> return "Cover"
    }
    swiftInt(text)?.let { return if (it in 0..Int.MAX_VALUE.toLong()) id3v1Genre(it.toInt()) else null }
    return text
}

/** Swift's `Int(text)`: an optional sign, then ASCII digits and nothing else, within 64 bits. */
private fun swiftInt(text: String): Long? {
    val digits = if (text.startsWith("+") || text.startsWith("-")) text.substring(1) else text
    if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
    return text.toLongOrNull()
}

/**
 * Foundation's `trimmingCharacters(in: .whitespacesAndNewlines)`, character for character.
 * Kotlin's `trim()` is not the same: it also takes U+001C to U+001F, and leaves U+0085 and
 * U+200B, which Foundation takes.
 */
internal fun trimmingWhitespacesAndNewlines(text: String): String = text.trim { isWhitespaceOrNewline(it) }

/** Foundation's `trimmingCharacters(in: .whitespaces)`: as above, without the line breaks. */
internal fun trimmingWhitespaces(text: String): String = text.trim { isWhitespaceOrNewline(it) && it !in '\u000A'..'\u000D' && it != '\u0085' && it != '\u2028' && it != '\u2029' }

/** Foundation's `CharacterSet.whitespacesAndNewlines`, as it is on macOS 27. */
private fun isWhitespaceOrNewline(c: Char): Boolean =
    c in '\u0009'..'\u000D' || c == ' ' || c == '\u0085' || c == '\u00A0' || c == '\u1680' || c in '\u2000'..'\u200B' ||
        c == '\u2028' || c == '\u2029' || c == '\u202F' || c == '\u205F' || c == '\u3000'

/** The genres of the old ID3v1 list, by their number. Spelled as people would write them now. */
internal fun id3v1Genre(number: Int): String? = id3v1Genres.getOrNull(number)

private val id3v1Genres = listOf(
    "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
    "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
    "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz-Funk",
    "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
    "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic",
    "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
    "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes",
    "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
    "Folk", "Folk-Rock", "National Folk", "Swing", "Fast Fusion", "Bebop", "Latin", "Revival", "Celtic", "Bluegrass",
    "Avant-garde", "Gothic Rock", "Progressive Rock", "Psychedelic Rock", "Symphonic Rock", "Slow Rock", "Big Band", "Chorus", "Easy Listening", "Acoustic",
    "Humour", "Speech", "Chanson", "Opera", "Chamber Music", "Sonata", "Symphony", "Booty Bass", "Primus", "Porn Groove",
    "Satire", "Slow Jam", "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul", "Freestyle",
    "Duet", "Punk Rock", "Drum Solo", "A Cappella", "Euro-House", "Dance Hall", "Goa", "Drum & Bass", "Club-House", "Hardcore Techno",
    "Terror", "Indie", "BritPop", "Afro-Punk", "Polsk Punk", "Beat", "Christian Gangsta Rap", "Heavy Metal", "Black Metal", "Crossover",
    "Contemporary Christian", "Christian Rock", "Merengue", "Salsa", "Thrash Metal", "Anime", "J-Pop", "Synthpop", "Abstract", "Art Rock",
    "Baroque", "Bhangra", "Big Beat", "Breakbeat", "Chillout", "Downtempo", "Dub", "EBM", "Eclectic", "Electro",
    "Electroclash", "Emo", "Experimental", "Garage", "Global", "IDM", "Illbient", "Industro-Goth", "Jam Band", "Krautrock",
    "Leftfield", "Lounge", "Math Rock", "New Romantic", "Nu-Breakz", "Post-Punk", "Post-Rock", "Psytrance", "Shoegaze", "Space Rock",
    "Trop Rock", "World Music", "Neoclassical", "Audiobook", "Audio Theatre", "Neue Deutsche Welle", "Podcast", "Indie Rock", "G-Funk", "Dubstep",
    "Garage Rock", "Psybient",
)

private fun isTrue(text: String): Boolean = trimmingWhitespacesAndNewlines(text).lowercase() in setOf("1", "true", "yes")

private fun nonEmpty(value: String?): String? {
    val trimmed = trimmingWhitespacesAndNewlines(value ?: return null)
    return trimmed.ifEmpty { null }
}

/** The bytes as text when every one is ASCII, and "" otherwise or when the range is not in the bytes. */
private fun ascii(bytes: ByteArray, start: Int, end: Int): String {
    if (start < 0 || end > bytes.size || start >= end) return ""
    for (index in start until end) if (bytes[index] < 0) return ""
    return String(bytes, start, end - start, Charsets.US_ASCII)
}

/** The number a text starts with, in ASCII digits. Null when it starts with none or is too large. */
private fun leadingInt(value: String): Int? {
    var end = 0
    while (end < value.length && isNumberCharacter(value[end])) end += 1
    val digits = value.substring(0, end)
    // Swift's Int() takes ASCII digits only, so "٣" or "½" in front make no number.
    if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
    return digits.toIntOrNull()
}

private fun isNumberCharacter(character: Char): Boolean {
    val kind = Character.getType(character).toByte()
    return kind == Character.DECIMAL_DIGIT_NUMBER || kind == Character.LETTER_NUMBER || kind == Character.OTHER_NUMBER
}

/** Where an ID3v2 tag ends, counted from its start. */
private fun id3Length(head: ByteArray): Int =
    10 + synchsafe(head, 6) + (if (head.u(3) == 4 && head.u(5) and 0x10 != 0) 10 else 0)

/**
 * Undoes "unsynchronisation", which puts a zero after every FF so that old players do not take
 * a tag for audio. Some programs set the flag and do not do it. Bytes that were treated cannot
 * hold an FF with E0 or more after it, so finding one means they were not.
 */
private fun resynchronised(source: ByteArray, from: Int, to: Int): ByteArray {
    val plain = source.copyOfRange(from, to)
    var index = 0
    while (index + 1 < plain.size) {
        if (plain.u(index) == 0xFF && plain.u(index + 1) >= 0xE0) return plain
        index += 1
    }
    val out = ByteArrayOutputStream(plain.size)
    index = 0
    while (index < plain.size) {
        out.write(plain[index].toInt())
        if (plain.u(index) == 0xFF && index + 1 < plain.size && plain[index + 1].toInt() == 0) index += 1
        index += 1
    }
    return out.toByteArray()
}

private fun readID3(raw: ByteArray): Found {
    val found = Found()
    if (raw.size < 10 || ascii(raw, 0, 3) != "ID3") return found
    val version = raw.u(3)
    val flags = raw.u(5)
    if (version !in 2..4 || (version == 2 && flags and 0x40 != 0)) return found
    val tagEnd = minOf(raw.size, 10 + synchsafe(raw, 6))
    val unsynchronised = flags and 0x80 != 0
    // In 2.2 and 2.3 the whole tag is treated. In 2.4 each frame is, and its size is the treated size.
    val bytes = if (unsynchronised && version < 4) resynchronised(raw, 10, tagEnd) else raw.copyOfRange(10, tagEnd)
    var skipped = 0L
    if (flags and 0x40 != 0 && version == 3) skipped = 4 + uint32(bytes, 0)
    if (flags and 0x40 != 0 && version == 4) skipped = maxOf(6, synchsafe(bytes, 0)).toLong()
    if (skipped < 0 || skipped > bytes.size) return found
    var position = skipped.toInt()

    val idLength = if (version == 2) 3 else 4
    val headerLength = if (version == 2) 6 else 10
    fun isFrame(at: Int): Boolean {
        val id = ascii(bytes, at, at + idLength)
        return id.length == idLength && id.all { it in 'A'..'Z' || it in '0'..'9' }
    }
    while (position + headerLength <= bytes.size && isFrame(position)) {
        val id = ascii(bytes, position, position + idLength)
        val start = position + headerLength
        val length: Long = when (version) {
            2 -> ((bytes.u(position + 3) shl 16) or (bytes.u(position + 4) shl 8) or bytes.u(position + 5)).toLong()
            3 -> uint32(bytes, position + 4)
            else -> {
                var size = synchsafe(bytes, position + 4).toLong()
                // iTunes wrote 2.4 sizes the 2.3 way for years. Where only that reading lands on
                // another frame, or on the end, it is the right one.
                val other = uint32(bytes, position + 4)
                fun lands(candidate: Long): Boolean {
                    val next = start + candidate
                    return next == bytes.size.toLong() || (next < bytes.size && (bytes[next.toInt()].toInt() == 0 || isFrame(next.toInt())))
                }
                if (other != size && other <= bytes.size - start && !lands(size) && lands(other)) size = other
                size
            }
        }
        if (length < 0 || length > bytes.size - start) break
        var bodyStart = start
        val bodyEnd = start + length.toInt()
        position = bodyEnd
        var treated: ByteArray? = null
        if (version >= 3 && length > 0) {
            val format = bytes.u(start - 1)
            // Compressed and encrypted frames are left alone.
            if (if (version == 3) format and 0xC0 != 0 else format and 0x0C != 0) continue
            val extra = if (version == 3) (if (format and 0x20 != 0) 1 else 0) else (if (format and 0x40 != 0) 1 else 0) + (if (format and 0x01 != 0) 4 else 0)
            if (extra > bodyEnd - bodyStart) continue
            bodyStart += extra
            if (version == 4 && (unsynchronised || format and 0x02 != 0)) treated = resynchronised(bytes, bodyStart, bodyEnd)
        }
        val data = treated ?: bytes.copyOfRange(bodyStart, bodyEnd)
        if (data.isEmpty()) continue
        fun text() = decodeID3Text(data, 0, data.size)
        when (id) {
            "TIT2", "TT2" -> if (nonEmpty(found.title) == null) found.title = text()
            "TPE1", "TP1" -> if (nonEmpty(found.artist) == null) found.artist = text()
            "TALB", "TAL" -> if (nonEmpty(found.album) == null) found.album = text()
            "TPE2", "TP2" -> if (nonEmpty(found.albumArtist) == null) found.albumArtist = text()
            "TRCK", "TRK" -> found.trackNumber = found.trackNumber ?: leadingInt(text())
            "TPOS", "TPA" -> found.disc = found.disc ?: leadingInt(text())
            "TCON", "TCO" -> found.genre = found.genre ?: cleanGenre(text())
            "TCMP", "TCP" -> found.compilation = found.compilation ?: isTrue(text())
            "APIC" -> found.take(decodeAPIC(data, 0, data.size))
            "PIC" -> found.take(decodePIC(data, 0, data.size))
        }
    }
    return found
}

/** The tags some files carry at their end: APEv2, then the old fixed-size ID3v1. */
private fun readTail(source: ByteSource): Found {
    var found = Found()
    val last = source.read(source.size - 128, 128)
    val hasID3v1 = last.size == 128 && ascii(last, 0, 3) == "TAG"
    val apeEnd = source.size - (if (hasID3v1) 128 else 0)
    val footer = source.read(apeEnd - 32, 32)
    if (footer.size == 32 && ascii(footer, 0, 8) == "APETAGEX") {
        val length = int32LE(footer, 12)
        val count = int32LE(footer, 16)
        if (length >= 32 && length <= minOf(apeEnd, tagReadLimit.toLong())) {
            found = readAPE(source.read(apeEnd - length, length - 32), count)
        }
    }
    if (hasID3v1) {
        fun field(from: Int, to: Int): String? {
            var end = from
            while (end < to && last[end].toInt() != 0) end += 1
            val bytes = last.copyOfRange(from, end)
            return nonEmpty(utf8(bytes) ?: latin1(bytes))
        }
        val old = Found()
        old.title = field(3, 33)
        old.artist = field(33, 63)
        old.album = field(63, 93)
        if (last.u(125) == 0 && last.u(126) != 0) old.trackNumber = last.u(126)
        old.genre = id3v1Genre(last.u(127))
        found.fill(old)
    }
    return found
}

private fun readAPE(bytes: ByteArray, count: Long): Found {
    val found = Found()
    var position = 0
    var index = 0
    while (index < minOf(count, 400L) && position + 8 < bytes.size) {
        val length = int32LE(bytes, position)
        position += 8
        var end = position
        while (end < bytes.size && bytes[end].toInt() != 0) end += 1
        val key = ascii(bytes, position, end).lowercase()
        val start = end + 1
        if (length < 0 || start > bytes.size || length > bytes.size - start) break
        val value = bytes.copyOfRange(start, start + length.toInt())
        position = start + length.toInt()
        index += 1
        fun text(): String? = nonEmpty(utf8(value)?.replace("\u0000", "; "))
        when (key) {
            "title" -> found.title = text()
            "artist" -> found.artist = text()
            "album" -> found.album = text()
            "album artist", "albumartist" -> found.albumArtist = text()
            "track" -> found.trackNumber = text()?.let(::leadingInt)
            "disc" -> found.disc = text()?.let(::leadingInt)
            "genre" -> found.genre = text()?.let(::cleanGenre)
            "compilation" -> found.compilation = text()?.let(::isTrue)
            "cover art (front)", "cover art (back)", "cover art (other)" -> {
                // A file name, a zero, then the picture.
                val zero = value.indexOfFirst { it.toInt() == 0 }
                val picture = if (zero < 0) ByteArray(0) else value.copyOfRange(zero + 1, value.size)
                EmbeddedArtwork.of("", picture)?.let { found.take(Picture(if (key.contains("front")) 3 else 4, it)) }
            }
        }
    }
    return found
}

private fun decodeID3Text(bytes: ByteArray, start: Int, end: Int): String {
    if (start >= end) return ""
    val encoding = bytes.u(start)
    var payload = bytes.copyOfRange(start + 1, end)
    val text = when (encoding) {
        0 -> {
            // Said to be Latin-1. A good many programs wrote UTF-8 here all the same.
            val wide = payload.any { it < 0 }
            (if (wide) utf8(payload) else null) ?: decoded(payload, windows1252) ?: latin1(payload)
        }
        1 -> {
            if (payload.size % 2 == 1) payload = payload.copyOf(payload.size - 1)
            val marked = payload.size >= 2 && ((payload.u(0) == 0xFF && payload.u(1) == 0xFE) || (payload.u(0) == 0xFE && payload.u(1) == 0xFF))
            decoded(payload, if (marked) Charsets.UTF_16 else Charsets.UTF_16LE) ?: ""
        }
        2 -> {
            if (payload.size % 2 == 1) payload = payload.copyOf(payload.size - 1)
            decoded(payload, Charsets.UTF_16BE) ?: ""
        }
        3 -> utf8(payload) ?: ""
        else -> ""
    }
    // Several values in one frame are parted by zeros.
    return text.split('\u0000')
        .map { part -> part.trim { isWhitespaceOrNewline(it) || it == '\uFEFF' } }
        .filter { it.isNotEmpty() }
        .joinToString("; ")
}

private fun readFLAC(source: ByteSource, start: Long): Found {
    val found = Found()
    var position = start + 4
    while (position - start < 4L * tagReadLimit) {
        val header = source.read(position, 4)
        if (header.size != 4) break
        val type = header.u(0) and 0x7F
        val length = ((header.u(1) shl 16) or (header.u(2) shl 8) or header.u(3)).toLong()
        // A block that runs past the end is cut short, and what is after it is not there either.
        if (position + 4 + length > source.size) break
        if ((type == 4 || type == 6) && length <= tagReadLimit) {
            val body = source.read(position + 4, length)
            if (type == 4) readVorbisComment(body, 0, found) else found.take(decodeFLACPicture(body, 0, body.size))
        }
        position += 4 + length
        if (header.u(0) and 0x80 != 0) break
    }
    return found
}

/** The comment block FLAC, Vorbis and Opus share: a vendor name, then NAME=value lines. */
private fun readVorbisComment(bytes: ByteArray, start: Int, found: Found) {
    if (start + 8 > bytes.size) return
    val vendor = int32LE(bytes, start)
    if (vendor > bytes.size - start - 8) return
    var cursor = start + 4 + vendor.toInt()
    val count = int32LE(bytes, cursor)
    cursor += 4
    var index = 0
    while (index < minOf(count, 4000L) && cursor + 4 <= bytes.size) {
        val length = int32LE(bytes, cursor)
        cursor += 4
        if (length > bytes.size - cursor) break
        val rowStart = cursor
        val rowEnd = cursor + length.toInt()
        cursor = rowEnd
        index += 1
        var equals = rowStart
        while (equals < rowEnd && bytes[equals] != '='.code.toByte()) equals += 1
        if (equals == rowEnd) continue
        val key = String(bytes, rowStart, equals - rowStart, Charsets.UTF_8).lowercase()
        val value = bytes.copyOfRange(equals + 1, rowEnd)
        if (key == "metadata_block_picture") {
            base64Decoded(value)?.let { found.take(decodeFLACPicture(it, 0, it.size)) }
            continue
        }
        if (key == "coverart") {
            base64Decoded(value)?.let { EmbeddedArtwork.of("", it) }?.let { found.take(Picture(0, it)) }
            continue
        }
        val text = nonEmpty(utf8(value)) ?: continue
        // A name given more than once is a list. Titles and albums keep the first.
        when (key) {
            "title" -> found.title = found.title ?: text
            "album" -> found.album = found.album ?: text
            "artist" -> found.artist = found.artist?.let { "$it; $text" } ?: text
            "albumartist", "album artist", "album_artist" -> found.albumArtist = found.albumArtist ?: text
            "discnumber", "disc" -> found.disc = found.disc ?: leadingInt(text)
            "tracknumber", "track" -> found.trackNumber = found.trackNumber ?: leadingInt(text)
            "genre" -> found.genre = found.genre ?: cleanGenre(text)
            "compilation" -> found.compilation = found.compilation ?: isTrue(text)
        }
    }
}

/** A box in an MP4 file: its four-letter type, where its contents start, and where it ends. */
private class Box(val type: String, val start: Long, val end: Long)

/** The boxes one after another between two places, walked by their sizes. */
private fun children(source: ByteSource, from: Long, to: Long): List<Box> {
    val boxes = mutableListOf<Box>()
    var position = from
    while (position + 8 <= to && boxes.size < 4000) {
        val head = source.read(position, 16)
        if (head.size < 8) break
        var size = uint32(head, 0)
        var body = position + 8
        if (size == 1L && head.size == 16) {
            size = uint64Clamped(head, 8)
            body = position + 16
        } else if (size == 0L) {
            size = to - position
        }
        if (size < body - position || size > to - position) break
        // The © in Apple's names is one byte, and not ASCII.
        boxes += Box(latin1(head.copyOfRange(4, 8)), body, position + size)
        position += size
    }
    return boxes
}

/**
 * M4A: boxes inside boxes. The names and the cover are in moov › udta › meta › ilst, and moov
 * is as often after the audio as before it, so the top level is walked by its sizes.
 */
private fun readMP4(source: ByteSource): Found {
    val found = Found()
    val moov = children(source, 0, source.size).firstOrNull { it.type == "moov" } ?: return found
    val inside = children(source, moov.start, moov.end)
    val metas = inside.filter { it.type == "meta" }.toMutableList()
    for (udta in inside) if (udta.type == "udta") metas += children(source, udta.start, udta.end).filter { it.type == "meta" }
    for (meta in metas) {
        // Usually four bytes of version come before the boxes. QuickTime's own files have none.
        val peek = source.read(meta.start, 8)
        val first = if (ascii(peek, 4, 8) == "hdlr") meta.start else meta.start + 4
        for (list in children(source, first, meta.end)) {
            if (list.type != "ilst") continue
            for (item in children(source, list.start, list.end)) {
                val values = children(source, item.start, item.end).filter { it.type == "data" && it.end - it.start > 8 }
                val value = values.firstOrNull() ?: continue
                fun bytes(box: Box): ByteArray {
                    val length = box.end - box.start - 8
                    return if (length <= tagReadLimit) source.read(box.start + 8, length) else ByteArray(0)
                }
                fun text(): String? = nonEmpty(utf8(bytes(value)))
                when (item.type) {
                    "\u00A9nam" -> found.title = found.title ?: text()
                    "\u00A9ART" -> found.artist = found.artist ?: text()
                    "\u00A9alb" -> found.album = found.album ?: text()
                    "aART" -> found.albumArtist = found.albumArtist ?: text()
                    "\u00A9gen" -> found.genre = found.genre ?: text()?.let(::cleanGenre)
                    "gnre" -> {
                        // The old genre list, counted from one.
                        val number = bytes(value)
                        if (number.size >= 2) found.genre = found.genre ?: id3v1Genre(((number.u(0) shl 8) or number.u(1)) - 1)
                    }
                    "cpil" -> {
                        val flag = bytes(value).firstOrNull()
                        if (flag != null) found.compilation = found.compilation ?: (flag.toInt() != 0)
                    }
                    "trkn" -> {
                        val pair = bytes(value)
                        if (pair.size >= 4) found.trackNumber = (pair.u(2) shl 8) or pair.u(3)
                    }
                    "disk" -> {
                        val pair = bytes(value)
                        if (pair.size >= 4) found.disc = (pair.u(2) shl 8) or pair.u(3)
                    }
                    "covr" -> {
                        for (picture in values) {
                            val art = EmbeddedArtwork.of("", bytes(picture)) ?: continue
                            found.take(Picture(3, art))
                            break
                        }
                    }
                }
            }
        }
    }
    if (found.trackNumber == 0) found.trackNumber = null
    if (found.disc == 0) found.disc = null
    return found
}

/**
 * Reads Nero `chpl` chapters from an `.m4b` or `.m4a` file (`moov › udta › chpl`), returning
 * chapters sorted by start time. Empty when the file holds no `chpl` atom.
 */
fun readMP4Chapters(file: File): List<AudioChapter> {
    val bytes = FileBytes.open(file) ?: return emptyList()
    try {
        return parseMP4Chapters(bytes)
    } finally {
        bytes.close()
    }
}

fun readMP4Chapters(data: ByteArray): List<AudioChapter> = parseMP4Chapters(MemoryBytes(data))

private fun parseMP4Chapters(source: ByteSource): List<AudioChapter> {
    val moov = children(source, 0, source.size).firstOrNull { it.type == "moov" } ?: return emptyList()
    val inside = children(source, moov.start, moov.end)
    for (udta in inside) {
        if (udta.type != "udta") continue
        for (chpl in children(source, udta.start, udta.end)) {
            if (chpl.type != "chpl") continue
            val length = minOf(chpl.end - chpl.start, 2L * 1024 * 1024)
            if (length < 9) continue
            val raw = source.read(chpl.start, length)
            if (raw.isEmpty()) continue
            // FullBox: 1 byte version, 3 bytes flags. Version 1 adds 4 reserved bytes before count.
            val version = raw.u(0)
            val countOffset = if (version == 1) 8 else 4
            if (countOffset >= raw.size) continue
            val count = raw.u(countOffset)
            var at = countOffset + 1
            val parsed = mutableListOf<AudioChapter>()
            for (index in 0 until count) {
                if (at + 9 > raw.size) break
                // Timestamp in 100-nanosecond ticks (10,000,000 ticks per second).
                val ticks = uint64(raw, at).toULong()
                val startSeconds = ticks.toDouble() / 10_000_000.0
                val nameLength = raw.u(at + 8)
                at += 9
                if (at + nameLength > raw.size) break
                val title = nonEmpty(utf8(raw.copyOfRange(at, at + nameLength))) ?: "Chapter ${index + 1}"
                at += nameLength
                parsed += AudioChapter.of(title, startSeconds)
            }
            if (parsed.isNotEmpty()) {
                val sorted = parsed.sortedBy { it.start }.toMutableList()
                for (index in 0 until sorted.size - 1) {
                    sorted[index] = sorted[index].copy(duration = maxOf(0.0, sorted[index + 1].start - sorted[index].start))
                }
                return sorted
            }
        }
    }
    return emptyList()
}

/** WAV and AIFF: a row of chunks, one of which may be an ID3 tag. WAV also has its own INFO list. */
private fun readChunks(source: ByteSource, littleEndian: Boolean): Found {
    val found = Found()
    val listed = Found()
    var position = 12L
    var seen = 0
    fun number(bytes: ByteArray, at: Int): Long = if (littleEndian) int32LE(bytes, at) else uint32(bytes, at)
    fun plain(bytes: ByteArray): String? {
        var end = 0
        while (end < bytes.size && bytes[end].toInt() != 0) end += 1
        val text = bytes.copyOf(end)
        return nonEmpty(utf8(text) ?: decoded(text, windows1252))
    }
    while (position + 8 <= source.size && seen < 4000) {
        val head = source.read(position, 8)
        if (head.size != 8) break
        seen += 1
        val id = ascii(head, 0, 4)
        val length = number(head, 4)
        val start = position + 8
        // An ID3 chunk whose length runs past the end is read as far as the file goes.
        val there = minOf(length, source.size - start)
        when {
            id == "ID3 " || id == "id3 " ->
                found.fill(readID3(source.read(start, minOf(there, tagReadLimit.toLong()))))
            id == "LIST" && littleEndian && ascii(source.read(start, 4), 0, 4) == "INFO" -> {
                val list = source.read(start, minOf(there, 1024L * 1024))
                var at = 4
                while (at + 8 <= list.size) {
                    val size = int32LE(list, at + 4)
                    if (size > list.size - at - 8) break
                    val value = plain(list.copyOfRange(at + 8, at + 8 + size.toInt()))
                    when (ascii(list, at, at + 4)) {
                        "INAM" -> listed.title = value
                        "IART" -> listed.artist = value
                        "IPRD" -> listed.album = value
                        "IPRT", "ITRK" -> listed.trackNumber = value?.let(::leadingInt)
                        "IGNR" -> listed.genre = value
                    }
                    at += 8 + size.toInt() + (size % 2).toInt()
                }
            }
            id == "NAME" && !littleEndian -> listed.title = plain(source.read(start, minOf(there, 4096L)))
            id == "AUTH" && !littleEndian -> listed.artist = plain(source.read(start, minOf(there, 4096L)))
        }
        if (length < 0 || length >= source.size) break
        position = start + length + length % 2
    }
    found.fill(listed)
    return found
}

/**
 * Ogg: pages of packets. The second packet of a Vorbis or Opus stream is its comments, which
 * run over many pages when they hold a cover.
 */
private fun readOgg(source: ByteSource): Found {
    val found = Found()
    val packets = mutableListOf<ByteArray>()
    var current = ByteArrayOutputStream()
    var position = 0L
    var serial: List<Byte>? = null
    while (packets.size < 2 && position + 27 <= source.size && current.size() < tagReadLimit && position < 2L * tagReadLimit) {
        val head = source.read(position, 27)
        if (head.size != 27 || ascii(head, 0, 4) != "OggS") break
        val segments = source.read(position + 27, head.u(26).toLong())
        if (segments.size != head.u(26)) break
        val length = segments.sumOf { it.toInt() and 0xFF }
        val stream = head.copyOfRange(14, 18).toList()
        if (serial == null) serial = stream
        if (serial == stream) {
            val body = source.read(position + 27 + segments.size, length.toLong())
            var at = 0
            for (segment in segments) {
                if (packets.size >= 2) break
                val segmentLength = segment.toInt() and 0xFF
                if (at + segmentLength > body.size) break
                current.write(body, at, segmentLength)
                at += segmentLength
                if (segmentLength < 255) {
                    packets += current.toByteArray()
                    current = ByteArrayOutputStream()
                }
            }
        }
        position += 27 + segments.size + length
    }
    if (packets.size != 2) return found
    val comments = packets[1]
    if (ascii(comments, 0, 8) == "OpusTags") {
        readVorbisComment(comments, 8, found)
    } else if (comments.firstOrNull()?.toInt() == 3 && ascii(comments, 1, 7) == "vorbis") {
        readVorbisComment(comments, 7, found)
    } else if (ascii(packets[0], 1, 5) == "FLAC") {
        readVorbisComment(comments, 4, found)
    }
    return found
}

private fun decodeAPIC(bytes: ByteArray, start: Int, end: Int): Picture? {
    if (start >= end) return null
    val encoding = bytes.u(start)
    var cursor = start + 1
    while (cursor < end && bytes[cursor].toInt() != 0) cursor += 1
    val mime = ascii(bytes, start + 1, cursor)
    // The byte after the type label says what the picture is of. 3 is the front cover.
    val kind = if (cursor + 1 < end) bytes.u(cursor + 1) else 0
    cursor += 2
    if (cursor > end) return null
    return picture(bytes, cursor, end, encoding, mime)?.let { Picture(kind, it) }
}

/** Text encoding, a three-letter format, the picture type, a description, then the picture. */
private fun decodePIC(bytes: ByteArray, start: Int, end: Int): Picture? {
    if (start + 5 >= end) return null
    return picture(bytes, start + 5, end, bytes.u(start), "")?.let { Picture(bytes.u(start + 4), it) }
}

/**
 * The picture after a description, which ends in one zero or two depending on the encoding.
 * Programs get that wrong, so if no picture starts there, the first that starts nearby is used.
 */
private fun picture(bytes: ByteArray, start: Int, end: Int, encoding: Int, mime: String): EmbeddedArtwork? {
    var cursor = start
    if (encoding == 1 || encoding == 2) {
        while (cursor + 1 < end && (bytes[cursor].toInt() != 0 || bytes[cursor + 1].toInt() != 0)) cursor += 2
        cursor += 2
    } else {
        while (cursor < end && bytes[cursor].toInt() != 0) cursor += 1
        cursor += 1
    }
    if (cursor < end && EmbeddedArtwork.kind(bytes.copyOfRange(cursor, minOf(end, cursor + 16))) != null) {
        return EmbeddedArtwork.of(mime, bytes.copyOfRange(cursor, end))
    }
    var nearby = start
    while (nearby < minOf(end, start + 600)) {
        if (EmbeddedArtwork.kind(bytes.copyOfRange(nearby, minOf(end, nearby + 16))) != null) {
            return EmbeddedArtwork.of(mime, bytes.copyOfRange(nearby, end))
        }
        nearby += 1
    }
    return if (cursor < end) EmbeddedArtwork.of(mime, bytes.copyOfRange(cursor, end)) else null
}

private fun decodeFLACPicture(bytes: ByteArray, start: Int, end: Int): Picture? {
    if (start + 8 > end) return null
    val kind = minOf(255L, uint32(bytes, start)).toInt()
    val mimeLength = uint32(bytes, start + 4)
    if (mimeLength > end - (start + 8)) return null
    val mime = ascii(bytes, start + 8, start + 8 + mimeLength.toInt())
    var cursor = start + 8 + mimeLength.toInt()
    if (cursor + 4 > end) return null
    val descriptionLength = uint32(bytes, cursor)
    if (descriptionLength > end - (cursor + 4)) return null
    cursor += 4 + descriptionLength.toInt()
    if (cursor + 20 > end) return null
    cursor += 16
    val length = uint32(bytes, cursor)
    val imageStart = cursor + 4
    if (length > end - imageStart) return null
    return EmbeddedArtwork.of(mime, bytes.copyOfRange(imageStart, imageStart + length.toInt()))?.let { Picture(kind, it) }
}

/** The byte at an index, from 0 to 255. */
private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

private fun synchsafe(bytes: ByteArray, index: Int): Int {
    if (index < 0 || index + 4 > bytes.size) return 0
    var value = 0
    for (offset in 0 until 4) value = (value shl 7) or (bytes.u(index + offset) and 0x7F)
    return value
}

/** Four bytes, big-endian, unsigned. 0 when they are not all there. */
private fun uint32(bytes: ByteArray, index: Int): Long {
    if (index < 0 || index + 4 > bytes.size) return 0
    return (bytes.u(index).toLong() shl 24) or (bytes.u(index + 1).toLong() shl 16) or
        (bytes.u(index + 2).toLong() shl 8) or bytes.u(index + 3).toLong()
}

/** Four bytes, little-endian, unsigned. 0 when they are not all there. */
private fun int32LE(bytes: ByteArray, index: Int): Long {
    if (index < 0 || index + 4 > bytes.size) return 0
    return bytes.u(index).toLong() or (bytes.u(index + 1).toLong() shl 8) or
        (bytes.u(index + 2).toLong() shl 16) or (bytes.u(index + 3).toLong() shl 24)
}

/** Eight bytes, big-endian, as the bits of an unsigned number. The caller must have eight bytes there. */
private fun uint64(bytes: ByteArray, index: Int): Long {
    var value = 0L
    for (offset in 0 until 8) value = (value shl 8) or bytes.u(index + offset).toLong()
    return value
}

/** Eight bytes, big-endian, unsigned, held at the largest Long where they are larger. */
private fun uint64Clamped(bytes: ByteArray, index: Int): Long {
    val value = uint64(bytes, index)
    return if (value < 0) Long.MAX_VALUE else value
}

// Text as Foundation decodes it: an encoding that does not fit the bytes gives null, not
// replacement characters.

private val windows1252: Charset = Charset.forName("windows-1252")

private fun decoded(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

/** UTF-8 as Foundation reads it: null when the bytes are not UTF-8, and a byte order mark in front is dropped. */
private fun utf8(bytes: ByteArray): String? = decoded(bytes, Charsets.UTF_8)?.removePrefix("\uFEFF")

private fun latin1(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

/**
 * Base64 as Foundation's `Data(base64Encoded:options: .ignoreUnknownCharacters)` reads it:
 * anything outside the alphabet is passed over. Padding ends the data. Bytes after a padded group
 * are ignored, but after whole groups only more padding may follow. An unfinished group without
 * padding, or nothing at all decoded, gives null. No bytes give no bytes.
 */
private fun base64Decoded(text: ByteArray): ByteArray? {
    if (text.isEmpty()) return ByteArray(0)
    fun value(byte: Byte): Int = when (val c = byte.toInt() and 0xFF) {
        in 'A'.code..'Z'.code -> c - 'A'.code
        in 'a'.code..'z'.code -> c - 'a'.code + 26
        in '0'.code..'9'.code -> c - '0'.code + 52
        '+'.code -> 62
        '/'.code -> 63
        else -> -1
    }
    val pad = '='.code.toByte()
    val out = ByteArrayOutputStream(text.size / 4 * 3)
    val group = IntArray(4)
    var count = 0
    var index = 0
    while (index < text.size) {
        val byte = text[index]
        index += 1
        if (byte == pad) {
            when (count) {
                0 -> {
                    while (index < text.size) {
                        if (value(text[index]) >= 0) return null
                        index += 1
                    }
                    return if (out.size() == 0) null else out.toByteArray()
                }
                1 -> return null
                2 -> {
                    while (index < text.size && text[index] != pad && value(text[index]) < 0) index += 1
                    if (index >= text.size || text[index] != pad) return null
                    out.write((group[0] shl 2) or (group[1] shr 4))
                    return out.toByteArray()
                }
                else -> {
                    out.write((group[0] shl 2) or (group[1] shr 4))
                    out.write(((group[1] shl 4) or (group[2] shr 2)) and 0xFF)
                    return out.toByteArray()
                }
            }
        }
        val v = value(byte)
        if (v < 0) continue
        group[count] = v
        count += 1
        if (count == 4) {
            out.write(((group[0] shl 2) or (group[1] shr 4)) and 0xFF)
            out.write(((group[1] shl 4) or (group[2] shr 2)) and 0xFF)
            out.write(((group[2] shl 6) or group[3]) and 0xFF)
            count = 0
        }
    }
    return if (count != 0 || out.size() == 0) null else out.toByteArray()
}
