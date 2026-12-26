package app.onepod.core

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

// Ported from Native/OnePodCore/Sources/OnePodCore/Podcasts.swift.

/** A show as the directory or a feed names it. `feed` is the RSS address and doubles as its id. */
@Serializable
data class PodcastRef(val feed: String, val title: String)

@Serializable
data class PodcastShow(
    val feed: String,
    val title: String,
    val author: String,
    /** Where the show's cover can be fetched, when the directory or the feed gives one. */
    val artwork: String? = null,
) {
    val id: String get() = feed
    val ref: PodcastRef get() = PodcastRef(feed = feed, title = title)
}

/** One episode in a feed. `published` is in milliseconds since 1970; `duration` in seconds. */
@Serializable
data class PodcastEpisode(
    val id: String,
    val title: String,
    val published: Long? = null,
    val duration: Double? = null,
    val audio: String,
    val byteLength: Long? = null,
)

/** The directory lookup. The term is the only thing sent. */
fun podcastSearchURL(term: String): String? {
    val trimmed = term.trim()
    if (trimmed.isEmpty()) return null
    return "https://itunes.apple.com/search?" + queryString(
        listOf("media" to "podcast", "entity" to "podcast", "limit" to "25", "term" to trimmed),
        // A plus sign means a space in a query, so a real one is written out.
    ).replace("+", "%2B")
}

/**
 * Reads the directory's JSON. Shows without a feed address cannot be opened, so they are left out.
 *
 * @throws kotlinx.serialization.SerializationException when the reply is not the directory's
 * JSON, where the Swift throws a DecodingError.
 */
fun parsePodcastSearch(data: ByteArray): List<PodcastShow> {
    class Item(
        val collectionName: String?,
        val trackName: String?,
        val artistName: String?,
        val feedUrl: String?,
        val artworkUrl600: String?,
        val artworkUrl100: String?,
    )
    val results = with(ReplyJSON) {
        parse(data).asObject().requiredArray("results").map { element ->
            val item = element.asObject()
            Item(
                collectionName = item.optionalString("collectionName"),
                trackName = item.optionalString("trackName"),
                artistName = item.optionalString("artistName"),
                feedUrl = item.optionalString("feedUrl"),
                artworkUrl600 = item.optionalString("artworkUrl600"),
                artworkUrl100 = item.optionalString("artworkUrl100"),
            )
        }
    }
    val seen = mutableSetOf<String>()
    return results.mapNotNull { item ->
        val feed = item.feedUrl ?: return@mapNotNull null
        if (WebAddress.url(feed)?.scheme?.startsWith("http") != true) return@mapNotNull null
        if (!seen.add(feed)) return@mapNotNull null
        val title = (item.collectionName ?: item.trackName ?: "").trim()
        val artwork = (item.artworkUrl600 ?: item.artworkUrl100)?.takeIf { WebAddress.url(it)?.scheme?.startsWith("http") == true }
        PodcastShow(feed = feed, title = title.ifEmpty { feed }, author = item.artistName ?: "", artwork = artwork)
    }
}

/** Plain HTTP is upgraded. Hosts that only speak HTTP will fail the download instead of loading in the clear. */
fun secureURL(url: String): String {
    val address = WebAddress.url(url) ?: return url
    if (address.scheme?.lowercase() != "http") return address.text
    val parts = WebParts.of(address.text) ?: return address.text
    parts.setScheme("https")
    // Port 80 is plain HTTP's own. Nothing answers HTTPS there.
    if (parts.port == 80L) parts.port = null
    return parts.url ?: address.text
}

/** A file name for a downloaded episode: the episode title, cut down to what a file system takes. */
fun episodeFileName(title: String, audio: String): String {
    val kept = buildString {
        title.codePoints().forEach { scalar ->
            if (isAlphanumeric(scalar) || scalar == ' '.code || scalar == '-'.code || scalar == '_'.code) appendCodePoint(scalar) else append(' ')
        }
    }
    var stem = SwiftText.split(kept, " ").joinToString(" ")
    val characters = SwiftText.characters(stem)
    if (characters.size > 80) stem = characters.take(80).joinToString("").trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
    if (stem.isEmpty()) stem = "Episode"
    val extension = (WebAddress.url(audio)?.pathExtension ?: "").lowercase()
    return stem + "." + (if (AudioFormat.fromExtension(extension) == null) "mp3" else extension)
}

data class PodcastFeed(
    val title: String,
    val author: String,
    val artwork: String? = null,
    val episodes: List<PodcastEpisode>,
)

/** Reads an RSS feed. Items without an audio enclosure are skipped. Newest first, capped at `limit`. */
fun parsePodcastFeed(data: ByteArray, limit: Int = 60): PodcastFeed {
    var reader = FeedReader()
    // The parser stops at the first mistake, and many feeds have one. They are read again, mended.
    if (!XMLReading.parse(data, reader)) {
        val second = FeedReader()
        XMLReading.parse(mendedFeed(data), second)
        if (second.episodes.size >= reader.episodes.size) reader = second
    }
    // An episode with no date goes where it stands in the feed: with the one before it.
    var date = reader.episodes.firstNotNullOfOrNull { it.published } ?: Long.MIN_VALUE
    val dated = reader.episodes.map { episode ->
        date = episode.published ?: date
        date to episode
    }
    // Episodes of one date keep the feed's order: the sort is stable.
    val sorted = dated.sortedByDescending { it.first }.map { it.second }
    return PodcastFeed(title = reader.title, author = reader.author, artwork = reader.artwork, episodes = sorted.take(maxOf(0, limit)))
}

/**
 * A feed's episodes just read, with the downloaded ones it has dropped since still among them, each
 * where its date puts it. A feed often lists only its latest, and an episode on the phone that no
 * list shows can be neither played nor deleted.
 */
fun episodesKeepingDownloads(fresh: List<PodcastEpisode>, before: List<PodcastEpisode>, downloaded: Set<String>): List<PodcastEpisode> {
    val listed = fresh.map { it.id }.toSet()
    val episodes = fresh.toMutableList()
    for (episode in before) {
        if (episode.id !in downloaded || episode.id in listed) continue
        val date = episode.published ?: Long.MIN_VALUE
        val place = episodes.indexOfFirst { (it.published ?: Long.MAX_VALUE) < date }
        episodes.add(if (place < 0) episodes.size else place, episode)
    }
    return episodes
}

/** `1:02:03`, `62:03`, or a bare count of seconds. Null for anything longer than some months. */
fun podcastDuration(text: String): Double? {
    val parts = SwiftText.split(text.trim(), ":").map { part ->
        // Digits and a point only: a number can also be written "inf", "nan" and "0x10".
        if (part.all { it in '0'..'9' || it == '.' }) part.toDoubleOrNull() else null
    }
    if (parts.isEmpty() || parts.size > 3 || parts.any { it == null }) return null
    val total = parts.filterNotNull().fold(0.0) { sum, part -> sum * 60 + part }
    return if (total > 0 && total < 10_000_000) total else null
}

/**
 * A date as feeds write it: "Mon, 05 Jan 2026 08:00:00 GMT", with or without the day of the week
 * and the seconds, with a year of two digits, with a zone by name or by hours, or
 * "2026-01-05T08:00:00Z". No zone means UTC. In milliseconds since 1970.
 */
fun podcastDate(text: String): Long? {
    val clean = trimmingWhitespacesAndNewlines(text)
    if (clean.firstOrNull()?.isDigit() == true && clean.indexOf('-') == 4) return isoDate(clean)
    // Past the day of the week.
    val words = clean.substring(clean.indexOf(',') + 1).pieces(Char::isWhitespace)
    val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    if (words.size < 3) return null
    val day = SwiftText.int64(words[0]) ?: return null
    val month = months.indexOf(words[1].lowercase().take(3))
    var year = SwiftText.int64(words[2]) ?: return null
    if (month < 0 || year < 0) return null
    if (words[2].length == 2) year += if (year < 70) 2000 else 1900
    val clock = if (words.size > 3) clockSeconds(words[3]) ?: return null else 0
    val zone = if (words.size > 4) zoneSeconds(words[4]) ?: return null else 0
    return date(year, month + 1L, day, clock - zone)
}

/** The pieces between the characters that match, none of them empty. */
private fun String.pieces(separator: (Char) -> Boolean): List<String> {
    val pieces = mutableListOf<String>()
    var start = 0
    for (i in 0..length) {
        if (i < length && !separator(this[i])) continue
        if (i > start) pieces += substring(start, i)
        start = i + 1
    }
    return pieces
}

/** "2026-01-05", alone or with "T08:00:00", a fraction and a zone. */
private fun isoDate(text: String): Long? {
    val gap = text.indexOfFirst { it == 'T' || it == 't' || it == ' ' }
    val days = (if (gap < 0) text else text.substring(0, gap)).pieces { it == '-' }.map(SwiftText::int64)
    if (days.size != 3) return null
    val year = days[0] ?: return null
    val month = days[1] ?: return null
    val day = days[2] ?: return null
    if (gap < 0 || gap == text.length - 1) return date(year, month, day, 0)
    val time = trimmingWhitespaces(text.substring(gap + 1))
    val mark = time.indexOfFirst { !it.isDigit() && it != ':' && it != '.' }
    val clock = clockSeconds(if (mark < 0) time else time.substring(0, mark)) ?: return null
    val zone = if (mark < 0) 0 else zoneSeconds(trimmingWhitespaces(time.substring(mark))) ?: return null
    return date(year, month, day, clock - zone)
}

/** "08:00" or "08:00:30", the fraction of a second left off. */
private fun clockSeconds(text: String): Long? {
    val parts = text.pieces { it == ':' }.map { SwiftText.int64(it.substringBefore('.')) }
    if (parts.size !in 2..3) return null
    val hour = parts[0] ?: return null
    val minute = parts[1] ?: return null
    val second = if (parts.size == 3) parts[2] ?: return null else 0
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..60) return null
    return hour * 3600 + minute * 60 + second
}

private val zoneHours = mapOf(
    "EST" to -5, "EDT" to -4, "CST" to -6, "CDT" to -5, "MST" to -7, "MDT" to -6, "PST" to -8, "PDT" to -7, "BST" to 1, "CET" to 1,
    "CEST" to 2, "EET" to 2, "EEST" to 3, "JST" to 9, "AEST" to 10, "AEDT" to 11,
)

/** How far a zone is ahead of UTC. One that is not known counts as UTC: the day matters more than the hour. */
private fun zoneSeconds(text: String): Long? {
    if (text.startsWith("+") || text.startsWith("-")) {
        val digits = text.substring(1).replace(":", "")
        if (digits.length != 4 && digits.length != 2) return null
        val value = SwiftText.int64(digits) ?: return null
        val seconds = if (digits.length == 2) value * 3600 else (value / 100) * 3600 + (value % 100) * 60
        return if (text.startsWith("-")) -seconds else seconds
    }
    return (zoneHours[text.uppercase()] ?: 0) * 3600L
}

private fun date(year: Long, month: Long, day: Long, seconds: Long): Long? {
    val leap = year % 4 == 0L && (year % 100 != 0L || year % 400 == 0L)
    val lengths = listOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    if (year !in 1900..9999 || month !in 1..12 || day !in 1..lengths[month.toInt() - 1]) return null
    // Days since 1970, counting years from March so the leap day comes last.
    val shifted = if (month <= 2) year - 1 else year
    val era = shifted / 400
    val ofEra = shifted - era * 400
    val ofYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val days = era * 146_097 + ofEra * 365 + ofEra / 4 - ofEra / 100 + ofYear - 719_468
    return (days * 86_400 + seconds) * 1000
}

/** The names web pages use for signs, and XML does not know. */
private val entityNames = mapOf(
    "amp" to 38, "lt" to 60, "gt" to 62, "quot" to 34, "apos" to 39, "nbsp" to 160, "iexcl" to 161, "cent" to 162, "pound" to 163, "yen" to 165, "sect" to 167,
    "copy" to 169, "laquo" to 171, "reg" to 174, "deg" to 176, "plusmn" to 177, "middot" to 183, "raquo" to 187, "frac12" to 189, "iquest" to 191,
    "Agrave" to 192, "Aacute" to 193, "Acirc" to 194, "Atilde" to 195, "Auml" to 196, "Aring" to 197, "AElig" to 198, "Ccedil" to 199, "Egrave" to 200,
    "Eacute" to 201, "Ecirc" to 202, "Euml" to 203, "Iacute" to 205, "Icirc" to 206, "Iuml" to 207, "Ntilde" to 209, "Oacute" to 211, "Ocirc" to 212,
    "Otilde" to 213, "Ouml" to 214, "times" to 215, "Oslash" to 216, "Uacute" to 218, "Ucirc" to 219, "Uuml" to 220, "szlig" to 223, "agrave" to 224,
    "aacute" to 225, "acirc" to 226, "atilde" to 227, "auml" to 228, "aring" to 229, "aelig" to 230, "ccedil" to 231, "egrave" to 232, "eacute" to 233,
    "ecirc" to 234, "euml" to 235, "igrave" to 236, "iacute" to 237, "icirc" to 238, "iuml" to 239, "ntilde" to 241, "ograve" to 242, "oacute" to 243,
    "ocirc" to 244, "otilde" to 245, "ouml" to 246, "oslash" to 248, "ugrave" to 249, "uacute" to 250, "ucirc" to 251, "uuml" to 252, "yacute" to 253,
    "ndash" to 8211, "mdash" to 8212, "lsquo" to 8216, "rsquo" to 8217, "sbquo" to 8218, "ldquo" to 8220, "rdquo" to 8221, "bdquo" to 8222,
    "bull" to 8226, "hellip" to 8230, "euro" to 8364, "trade" to 8482,
)

/**
 * The sign an entity stands for, given what is between "&" and ";". Null when it stands for none,
 * or for one that text cannot hold.
 */
private fun entityScalar(name: String): Int? {
    if (!name.startsWith("#")) return entityNames[name]
    val digits = name.substring(1)
    val value = if (digits.startsWith("x") || digits.startsWith("X")) {
        digits.substring(1).takeIf { hex -> hex.all { it < '\u0080' } }?.toLongOrNull(16)
    } else {
        SwiftText.int64(digits)
    } ?: return null
    if (value < 32 && value != 9L && value != 10L && value != 13L) return null
    return if (value > 0x10FFFF || value in 0xD800..0xDFFF) null else value.toInt()
}

/**
 * Text with its entities read. Titles often carry them a second time, or inside CDATA, where XML
 * leaves them as they are.
 */
internal fun decodedEntities(text: String): String {
    val result = StringBuilder()
    var at = 0
    while (true) {
        val start = text.indexOf('&', at)
        if (start < 0) return result.append(text, at, text.length).toString()
        result.append(text, at, start)
        val near = text.substring(start + 1, minOf(start + 11, text.length))
        val end = near.indexOf(';')
        val scalar = if (end < 0) null else entityScalar(near.substring(0, end))
        if (scalar != null) {
            result.appendCodePoint(scalar)
            at = start + 1 + end + 1
        } else {
            result.append('&')
            at = start + 1
        }
    }
}

/**
 * A feed with the mistakes that stop an XML parser put right: anything before the first tag,
 * control characters, an "&" on its own, and entities XML has no name for. What stands in CDATA
 * is left as it is. The bytes are worked on, so any encoding that keeps ASCII as ASCII is fine.
 */
internal fun mendedFeed(data: ByteArray): ByteArray {
    val first = data.indexOf('<'.code.toByte())
    if (first < 0) return data
    fun found(text: String, at: Int): Boolean = at + text.length <= data.size && text.indices.all { data[at + it] == text[it].code.toByte() }
    val mended = ByteArrayOutputStream(data.size + 256)
    var at = first
    var quoted = false
    while (at < data.size) {
        val byte = data[at].toInt() and 0xFF
        if (byte < 32 && byte != 9 && byte != 10 && byte != 13) {
            at += 1
            continue
        }
        if (!quoted && found("<![CDATA[", at)) quoted = true
        if (quoted && found("]]>", at)) quoted = false
        if (!quoted && byte == '&'.code) {
            var end = at + 1
            while (end < data.size && end - at <= 10 && data[end] != ';'.code.toByte()) end += 1
            val scalar = if (end < data.size && data[end] == ';'.code.toByte()) entityScalar(String(data, at + 1, end - at - 1, Charsets.UTF_8)) else null
            mended.write((if (scalar != null) "&#$scalar;" else "&amp;").toByteArray(Charsets.UTF_8))
            at = if (scalar != null) end + 1 else at + 1
            continue
        }
        mended.write(byte)
        at += 1
    }
    return mended.toByteArray()
}

/**
 * Reads a feed as the Swift's XMLParser delegate does, without namespace processing: elements are
 * known by the name written, such as `itunes:duration`, and their path from the root is kept.
 */
private class FeedReader : DefaultHandler() {
    var title = ""
    var author = ""
    var artwork: String? = null
    val episodes = mutableListOf<PodcastEpisode>()

    private val path = mutableListOf<String>()
    private val text = StringBuilder()
    private var item: Draft? = null

    private class Draft {
        var title = ""
        var guid = ""
        var date = ""
        var duration = ""
        var audio: WebAddress? = null
        var length: Long? = null
    }

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        val name = qName
        path += name
        text.setLength(0)
        if (name == "item") item = Draft()
        // The show's cover: the iTunes image on the channel, three levels down.
        if (name == "itunes:image" && item == null && path.size == 3) {
            val address = attributes.getValue("href")
            if (address != null && WebAddress.url(address)?.scheme?.startsWith("http") == true) artwork = address
        }
        // Only web addresses. A feed must not be able to name a file on the phone, or anything else, as its audio.
        val draft = item
        val address = attributes.getValue("url")
        if (name == "enclosure" && draft != null && address != null) {
            val url = WebAddress.url(address.trim())
            val scheme = url?.scheme?.lowercase()
            if (url != null && (scheme == "https" || scheme == "http") && url.urlHost?.isEmpty() == false) {
                val type = attributes.getValue("type")?.lowercase() ?: ""
                val known = AudioFormat.fromExtension(url.pathExtension) != null
                if (SwiftText.hasPrefix(type, "audio") || (type.isEmpty() && known) || (known && !SwiftText.hasPrefix(type, "video"))) {
                    draft.audio = url
                    draft.length = attributes.getValue("length")?.let(SwiftText::int64)?.takeIf { it > 0 }
                }
            }
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        text.appendRange(ch, start, start + length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        val name = qName
        val value = text.toString().trim()
        try {
            val draft = item
            if (draft != null) {
                when (name) {
                    "title" -> if (draft.title.isEmpty()) draft.title = decodedEntities(value)
                    "guid" -> draft.guid = value
                    "pubDate" -> draft.date = value
                    "itunes:duration" -> draft.duration = value
                    "item" -> finishItem()
                }
                return
            }
            // A plain RSS image block is the fallback when there is no iTunes image.
            if (name == "url" && path.size == 4 && path[2] == "image" && artwork == null && WebAddress.url(value)?.scheme?.startsWith("http") == true) {
                artwork = value
            }
            // Channel fields sit two levels down: rss, channel, field. An image block has its own title.
            if (path.size != 3) return
            if (name == "title" && title.isEmpty()) title = decodedEntities(value)
            if (name == "itunes:author" && author.isEmpty()) author = decodedEntities(value)
        } finally {
            if (path.lastOrNull() == name) path.removeAt(path.lastIndex)
            text.setLength(0)
        }
    }

    private fun finishItem() {
        val draft = item
        item = null
        val audio = draft?.audio ?: return
        episodes += PodcastEpisode(
            id = draft.guid.ifEmpty { audio.text },
            title = draft.title.ifEmpty { "Untitled episode" },
            published = podcastDate(draft.date),
            duration = podcastDuration(draft.duration),
            audio = audio.text,
            byteLength = draft.length,
        )
    }
}

/**
 * A downloaded episode as it is listed and shown on Now Playing. Podcast files rarely carry
 * tags, so the title comes from the feed, the artist is the show's author and the album is the
 * show. With no author the show's own name stands in, and with nothing known the track is left alone.
 */
fun episodeTrack(track: Track, title: String?, show: PodcastShow?): Track {
    fun clean(text: String?): String = (text ?: "").trim()
    var named = track
    val episode = clean(title)
    val album = clean(show?.title)
    val author = clean(show?.author)
    val artist = author.ifEmpty { album }
    if (episode.isNotEmpty()) named = named.copy(title = episode)
    if (album.isNotEmpty()) named = named.copy(album = album)
    if (artist.isNotEmpty()) named = named.copy(artist = artist, albumArtist = artist)
    return named
}

/** Foundation's `CharacterSet.alphanumerics`: the general categories L*, M* and N*. */
private fun isAlphanumeric(scalar: Int): Boolean = when (Character.getType(scalar)) {
    Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
    Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(),
    Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
    Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt(),
    -> true
    else -> false
}

/**
 * The dates the Swift reads with DateFormatter in the en_US_POSIX locale: WebDAV's
 * getlastmodified. ICU's parser is more forgiving than the patterns say, and this reads
 * what it was seen to read on macOS 27: a day name in full or cut short, a month name in full or
 * cut short, any case, numbers of any length, a time with ":" or "." or "-" between its parts,
 * spaces where one is written, and an offset or one of the zone names ICU knows for these
 * patterns. Dates before 15 October 1582 are Julian, as ICU's calendar has them. The result is
 * milliseconds since 1970.
 */
internal object WebDates {
    /** `EEE, dd MMM yyyy HH:mm:ss zzz`. */
    fun webDAV(text: String): Long? = parse(text, weekday = true, zoneNames = true)

    private val weekdays = listOf(
        "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday",
        "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat",
        "Su", "Mo", "Tu", "We", "Th", "Fr", "Sa",
        "S", "M", "T", "W", "F",
    )
    private val months = listOf(
        "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    )

    /**
     * The zone names `zzz` reads in en_US_POSIX, and the zone ICU takes each for. A standard name
     * is that zone's standard offset on the day, a daylight name an hour more, so a date long ago
     * gets the zone's local mean time, as ICU gives it.
     */
    private val zoneNames = mapOf(
        "EST" to ("America/New_York" to false), "EDT" to ("America/New_York" to true),
        "CST" to ("America/Chicago" to false), "CDT" to ("America/Chicago" to true),
        "MST" to ("America/Denver" to false), "MDT" to ("America/Denver" to true),
        "PST" to ("America/Los_Angeles" to false), "PDT" to ("America/Los_Angeles" to true),
        "AKST" to ("America/Juneau" to false), "AKDT" to ("America/Juneau" to true),
        "HST" to ("Pacific/Honolulu" to false), "HAST" to ("America/Adak" to false), "HADT" to ("America/Adak" to true),
        "AST" to ("America/Halifax" to false), "ADT" to ("America/Halifax" to true),
    )

    /** A fixed offset in seconds east of UTC, or a named zone. */
    private class Zone(val offset: Int = 0, val id: String? = null, val daylight: Boolean = false)

    private const val maximumYear = 144_683

    private fun isSpace(c: Char): Boolean = c in '\t'..'\r' || c == '\u0085' || Character.isSpaceChar(c)

    private fun skipSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && isSpace(text[i])) i++
        return i
    }

    /** At least one space. */
    private fun spaces(text: String, from: Int): Int? = skipSpaces(text, from).takeIf { it > from }

    /** The longest name that starts here, in any case, with its index. */
    private fun name(text: String, from: Int, names: List<String>): Pair<Int, Int>? {
        var best: Int? = null
        for ((index, name) in names.withIndex()) {
            if (text.regionMatches(from, name, 0, name.length, ignoreCase = true) && (best == null || name.length > names[best].length)) best = index
        }
        return best?.let { it to from + names[it].length }
    }

    /** A number: spaces, an optional minus sign, then decimal digits of any script. */
    private fun number(text: String, from: Int): Pair<Long, Int>? {
        var i = skipSpaces(text, from)
        val negative = i < text.length && text[i] == '-'
        if (negative) i++
        val start = i
        var value = 0L
        while (i < text.length && Character.isDigit(text[i])) {
            if (i - start >= 10) return null
            value = value * 10 + Character.digit(text[i], 10)
            i++
        }
        if (i == start) return null
        return (if (negative) -value else value) to i
    }

    /** The ", " after the day's name. */
    private fun afterWeekday(text: String, from: Int): Int? {
        if (from >= text.length) return null
        if (text[from] == ',') return spaces(text, from + 1)
        fun ignorable(c: Char) = c == ',' || c == '.' || c == '/' || c == '-' || isSpace(c)
        if (!ignorable(text[from])) return null
        var i = from
        while (i < text.length && ignorable(text[i])) i++
        return i
    }

    /** The ":" between hours, minutes and seconds. */
    private fun timeSeparator(text: String, from: Int): Int? {
        if (from >= text.length) return null
        if (text[from] == ':') return from + 1
        fun ignorable(c: Char) = c == ':' || c == '.' || c == '-' || isSpace(c)
        if (!ignorable(text[from])) return null
        var i = from
        while (i < text.length && ignorable(text[i])) i++
        return i
    }

    /** Digits of any script, one after another, at most `most` of them. */
    private fun digits(text: String, from: Int, most: Int, asciiOnly: Boolean): String {
        var i = from
        while (i < text.length && i - from < most && (if (asciiOnly) text[i] in '0'..'9' else Character.isDigit(text[i]))) i++
        return text.substring(from, i)
    }

    private fun value(digits: String): Int = digits.fold(0) { sum, c -> sum * 10 + Character.digit(c, 10) }

    private fun seconds(hours: Int, minutes: Int, seconds: Int): Int? =
        if (hours > 23 || minutes > 59 || seconds > 59) null else hours * 3600 + minutes * 60 + seconds

    /** "+H", "+HH", "+H:mm", "+HH:mm", "+H:mm:ss" or "+HH:mm:ss" after "GMT", "UTC" or "UT", in digits of any script. */
    private fun localizedOffset(text: String, from: Int): Pair<Int, Int>? {
        val hours = digits(text, from, 2, asciiOnly = false)
        if (hours.isEmpty()) return null
        var i = from + hours.length
        var minutes = 0
        var secs = 0
        if (i < text.length && text[i] == ':') {
            val m = digits(text, i + 1, 2, asciiOnly = false)
            if (m.length == 2) {
                minutes = value(m)
                i += 3
                if (i < text.length && text[i] == ':') {
                    val s = digits(text, i + 1, 2, asciiOnly = false)
                    if (s.length == 2) {
                        secs = value(s)
                        i += 3
                    }
                }
            }
        }
        return seconds(value(hours), minutes, secs)?.let { it to i }
    }

    /** "+H", "+HH", "+Hmm", "+HHmm", "+Hmmss" or "+HHmmss", in ASCII digits. */
    private fun basicOffset(text: String, from: Int): Pair<Int, Int>? {
        val run = digits(text, from, 6, asciiOnly = true)
        val (h, m, s) = when (run.length) {
            1, 2 -> Triple(run, "0", "0")
            3 -> Triple(run.substring(0, 1), run.substring(1, 3), "0")
            4 -> Triple(run.substring(0, 2), run.substring(2, 4), "0")
            5 -> Triple(run.substring(0, 1), run.substring(1, 3), run.substring(3, 5))
            6 -> Triple(run.substring(0, 2), run.substring(2, 4), run.substring(4, 6))
            else -> return null
        }
        return seconds(value(h), value(m), value(s))?.let { it to from + run.length }
    }

    /** "+HH:mm" or "+HH:mm:ss", in ASCII digits. */
    private fun extendedOffset(text: String, from: Int): Pair<Int, Int>? {
        if (from + 5 > text.length || text[from + 2] != ':') return null
        val h = text.substring(from, from + 2)
        val m = text.substring(from + 3, from + 5)
        if (!(h + m).all { it in '0'..'9' }) return null
        var end = from + 5
        var s = "0"
        if (end + 3 <= text.length && text[end] == ':' && text.substring(end + 1, end + 3).all { it in '0'..'9' }) {
            s = text.substring(end + 1, end + 3)
            end += 3
        }
        return seconds(value(h), value(m), value(s))?.let { it to end }
    }

    /** The zone, and where it ends. */
    private fun zone(text: String, from: Int, withNames: Boolean): Pair<Zone, Int>? {
        if (withNames) {
            name(text, from, zoneNames.keys.toList())?.let { (index, end) ->
                val (id, daylight) = zoneNames.values.elementAt(index)
                return Zone(id = id, daylight = daylight) to end
            }
        }
        name(text, from, listOf("GMT", "UTC", "UT"))?.let { (index, end) ->
            if (end >= text.length || (text[end] != '+' && text[end] != '-')) return Zone() to end
            val sign = if (text[end] == '-') -1 else 1
            val localized = localizedOffset(text, end + 1)
            // After "UTC" or "UT" the digits may also run together, as in "+0100".
            val offset = if (index == 0) localized else listOfNotNull(localized, basicOffset(text, end + 1)).maxByOrNull { it.second }
            return offset?.let { (seconds, stop) -> Zone(sign * seconds) to stop }
        }
        if (from < text.length && (text[from] == 'Z' || text[from] == 'z')) return Zone() to from + 1
        if (from < text.length && (text[from] == '+' || text[from] == '-')) {
            val sign = if (text[from] == '-') -1 else 1
            val offset = extendedOffset(text, from + 1) ?: basicOffset(text, from + 1)?.takeIf { (_, end) -> end >= text.length || text[end] != ':' }
            return offset?.let { (seconds, stop) -> Zone(sign * seconds) to stop }
        }
        return null
    }

    private fun parse(text: String, weekday: Boolean, zoneNames: Boolean): Long? {
        var i = skipSpaces(text, 0)
        if (weekday) {
            i = name(text, i, weekdays)?.second ?: return null
            i = afterWeekday(text, i) ?: return null
        }
        val (day, afterDay) = number(text, i) ?: return null
        i = spaces(text, afterDay) ?: return null
        val (month, afterMonth) = name(text, i, months) ?: return null
        i = spaces(text, afterMonth) ?: return null
        val (year, afterYear) = number(text, i) ?: return null
        i = spaces(text, afterYear) ?: return null
        val (hour, afterHour) = number(text, i) ?: return null
        i = timeSeparator(text, afterHour) ?: return null
        val (minute, afterMinute) = number(text, i) ?: return null
        i = timeSeparator(text, afterMinute) ?: return null
        val (second, afterSecond) = number(text, i) ?: return null
        i = spaces(text, afterSecond) ?: return null
        val (zone, afterZone) = zone(text, i, zoneNames) ?: return null
        if (!text.substring(afterZone).all { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }) return null

        val monthNumber = month % 12 + 1
        if (year < 1 || year > maximumYear || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT)
        calendar.clear()
        val days = when (monthNumber) {
            2 -> if (calendar.isLeapYear(year.toInt())) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        if (day < 1 || day > days) return null
        calendar.set(year.toInt(), monthNumber - 1, day.toInt(), hour.toInt(), minute.toInt(), second.toInt())
        val local = calendar.timeInMillis
        val id = zone.id ?: return local - zone.offset * 1000L
        val rules = ZoneId.of(id).rules
        var standard = rules.getStandardOffset(Instant.ofEpochMilli(local)).totalSeconds
        standard = rules.getStandardOffset(Instant.ofEpochMilli(local - standard * 1000L)).totalSeconds
        return local - (standard + if (zone.daylight) 3600 else 0) * 1000L
    }
}
