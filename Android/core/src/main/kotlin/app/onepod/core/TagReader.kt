package app.onepod.core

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
            val declared = mime.trim().lowercase()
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
        if (lhs.artist != rhs.artist) standardCompare(lhs.artist, rhs.artist) else standardCompare(lhs.title, rhs.title)
    }
}

/**
 * A genre as taggers write it, made readable: the old numbered list ("(17)", "17", "(17)Rock"),
 * "RX" and "CR", and several genres in one field, of which the first is kept.
 */
fun cleanGenre(raw: String): String? {
    var text = raw.split('\u0000', ';').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
    // "(17)Rock": the name after the number is the one meant.
    if (text.startsWith("(")) {
        val close = text.indexOf(')')
        if (close >= 0) {
            val inside = text.substring(1, close)
            val rest = text.substring(close + 1).trim()
            if (rest.isNotEmpty() && !rest.startsWith("(")) return rest
            text = inside
        }
    }
    when (text.uppercase()) {
        "RX" -> return "Remix"
        "CR" -> return "Cover"
    }
    text.toIntOrNull()?.let { return id3v1Genre(it) }
    return text
}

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
    "Duet", "Punk Rock", "Drum Solo", "A Cappella", "Euro-House", "Dance Hall",
)
