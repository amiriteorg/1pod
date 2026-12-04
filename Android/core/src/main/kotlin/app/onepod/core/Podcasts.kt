package app.onepod.core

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
    )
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
    val reader = FeedReader()
    XMLReading.parse(data, reader)
    // Swift's own sort, because an episode without a date compares by its place in the feed and
    // the order that gives depends on how the sort walks the list.
    val sorted = swiftSorted(reader.episodes.withIndex().toList()) { lhs, rhs ->
        val a = lhs.value.published
        val b = rhs.value.published
        if (a != null && b != null && a != b) a > b else lhs.index < rhs.index
    }.map { it.value }
    return PodcastFeed(title = reader.title, author = reader.author, artwork = reader.artwork, episodes = sorted.take(maxOf(0, limit)))
}

/** `1:02:03`, `62:03`, or a bare count of seconds. */
fun podcastDuration(text: String): Double? {
    val parts = SwiftText.split(text.trim(), ":").map(::swiftDouble)
    if (parts.isEmpty() || parts.size > 3 || parts.any { it == null }) return null
    val total = parts.filterNotNull().fold(0.0) { sum, part -> sum * 60 + part }
    return if (total > 0) total else null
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
                    "title" -> if (draft.title.isEmpty()) draft.title = value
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
            if (name == "title" && title.isEmpty()) title = value
            if (name == "itunes:author" && author.isEmpty()) author = value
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
            published = WebDates.feed(draft.date),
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

private val swiftDecimal = Regex("[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][+-]?[0-9]+)?")
private val swiftHex = Regex("([+-]?)0x([0-9a-fA-F]+\\.?[0-9a-fA-F]*|\\.[0-9a-fA-F]+)([pP][+-]?[0-9]+)?")
private val swiftInfinity = Regex("[+-]?(inf|infinity)", RegexOption.IGNORE_CASE)
private val swiftNaN = Regex("[+-]?s?nan(\\([0-9A-Za-z_]*\\))?", RegexOption.IGNORE_CASE)

/**
 * Swift's `Double(text)`: decimal or hexadecimal ("0x", lower-case x), "inf", "infinity" and
 * "nan" in any case, and nothing around them, not even a space.
 */
private fun swiftDouble(text: String): Double? = when {
    swiftDecimal.matches(text) -> text.toDouble()
    swiftHex.matches(text) -> {
        val match = swiftHex.matchEntire(text)!!.groupValues
        val mantissa = match[2].let { if (it.endsWith(".")) it.dropLast(1) else it }
        (match[1] + "0x" + mantissa + match[3].ifEmpty { "p0" }).toDouble()
    }
    swiftInfinity.matches(text) -> if (text.startsWith("-")) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
    swiftNaN.matches(text) -> Double.NaN
    else -> null
}

/**
 * Swift's `sorted(by:)`: a stable merge sort that takes runs as it finds them, with insertion
 * sort below the minimum run length. Ported so an ordering that is not consistent comes out as
 * the Swift's does.
 */
private fun <T> swiftSorted(items: List<T>, areInIncreasingOrder: (T, T) -> Boolean): List<T> {
    val elements = items.toMutableList()
    val count = elements.size
    val minimumRunLength = minimumMergeRunLength(count)
    if (count <= minimumRunLength) {
        if (count > 0) insertionSort(elements, 0, count, 1, areInIncreasingOrder)
        return elements
    }
    val runs = mutableListOf<IntArray>()
    var start = 0
    while (start < count) {
        var (end, descending) = findNextRun(elements, start, areInIncreasingOrder)
        if (descending) elements.subList(start, end).reverse()
        if (end < count && end - start < minimumRunLength) {
            val newEnd = minOf(count, start + minimumRunLength)
            insertionSort(elements, start, newEnd, end, areInIncreasingOrder)
            end = newEnd
        }
        runs += intArrayOf(start, end)
        mergeTopRuns(elements, runs, areInIncreasingOrder)
        start = end
    }
    while (runs.size > 1) mergeRuns(elements, runs, runs.size - 1, areInIncreasingOrder)
    return elements
}

private fun minimumMergeRunLength(count: Int): Int {
    val bitsToUse = 6
    if (count < (1 shl bitsToUse)) return count
    val offset = (Int.SIZE_BITS - bitsToUse) - Integer.numberOfLeadingZeros(count)
    val mask = (1 shl offset) - 1
    return (count shr offset) + (if (count and mask == 0) 0 else 1)
}

private fun <T> insertionSort(elements: MutableList<T>, lower: Int, upper: Int, sortedEnd: Int, less: (T, T) -> Boolean) {
    var end = sortedEnd
    while (end != upper) {
        var i = end
        do {
            val j = i - 1
            if (!less(elements[i], elements[j])) break
            val swap = elements[i]
            elements[i] = elements[j]
            elements[j] = swap
            i = j
        } while (i != lower)
        end++
    }
}

private fun <T> findNextRun(elements: List<T>, start: Int, less: (T, T) -> Boolean): Pair<Int, Boolean> {
    var previous = start
    var current = start + 1
    if (current >= elements.size) return current to false
    val descending = less(elements[current], elements[previous])
    do {
        previous = current
        current++
    } while (current < elements.size && descending == less(elements[current], elements[previous]))
    return current to descending
}

private fun <T> merge(elements: MutableList<T>, low: Int, mid: Int, high: Int, less: (T, T) -> Boolean) {
    val lowCount = mid - low
    val highCount = high - mid
    if (lowCount < highCount) {
        val buffer = ArrayList(elements.subList(low, mid))
        var destination = low
        var bufferLow = 0
        var source = mid
        while (bufferLow < buffer.size && source < high) {
            if (less(elements[source], buffer[bufferLow])) {
                elements[destination] = elements[source]
                source++
            } else {
                elements[destination] = buffer[bufferLow]
                bufferLow++
            }
            destination++
        }
        while (bufferLow < buffer.size) elements[destination++] = buffer[bufferLow++]
    } else {
        val buffer = ArrayList(elements.subList(mid, high))
        var bufferHigh = buffer.size
        var destinationHigh = high
        var sourceHigh = mid
        var destinationLow = mid
        while (bufferHigh > 0 && sourceHigh > low) {
            destinationHigh--
            if (less(buffer[bufferHigh - 1], elements[sourceHigh - 1])) {
                sourceHigh--
                elements[destinationHigh] = elements[sourceHigh]
                destinationLow--
            } else {
                bufferHigh--
                elements[destinationHigh] = buffer[bufferHigh]
            }
        }
        for (k in 0 until bufferHigh) elements[destinationLow + k] = buffer[k]
    }
}

private fun <T> mergeRuns(elements: MutableList<T>, runs: MutableList<IntArray>, i: Int, less: (T, T) -> Boolean) {
    val low = runs[i - 1][0]
    val middle = runs[i][0]
    val high = runs[i][1]
    merge(elements, low, middle, high, less)
    runs[i - 1] = intArrayOf(low, high)
    runs.removeAt(i)
}

private fun <T> mergeTopRuns(elements: MutableList<T>, runs: MutableList<IntArray>, less: (T, T) -> Boolean) {
    fun size(run: IntArray) = run[1] - run[0]
    while (runs.size > 1) {
        var lastIndex = runs.size - 1
        if (lastIndex >= 3 && size(runs[lastIndex - 3]) <= size(runs[lastIndex - 2]) + size(runs[lastIndex - 1])) {
            if (size(runs[lastIndex - 2]) < size(runs[lastIndex])) lastIndex--
        } else if (lastIndex >= 2 && size(runs[lastIndex - 2]) <= size(runs[lastIndex - 1]) + size(runs[lastIndex])) {
            if (size(runs[lastIndex - 2]) < size(runs[lastIndex])) lastIndex--
        } else if (size(runs[lastIndex - 1]) <= size(runs[lastIndex])) {
            // Merge the top two.
        } else {
            break
        }
        mergeRuns(elements, runs, lastIndex, less)
    }
}

/**
 * The dates the Swift reads with DateFormatter in the en_US_POSIX locale: an RSS pubDate, and
 * WebDAV's getlastmodified. ICU's parser is more forgiving than the patterns say, and this reads
 * what it was seen to read on macOS 27: a day name in full or cut short, a month name in full or
 * cut short, any case, numbers of any length, a time with ":" or "." or "-" between its parts,
 * spaces where one is written, and an offset or one of the zone names ICU knows for these
 * patterns. Dates before 15 October 1582 are Julian, as ICU's calendar has them. The result is
 * milliseconds since 1970.
 */
internal object WebDates {
    /** `EEE, dd MMM yyyy HH:mm:ss Z`, `EEE, dd MMM yyyy HH:mm:ss zzz`, then `dd MMM yyyy HH:mm:ss Z`. */
    fun feed(text: String): Long? = parse(text, weekday = true, zoneNames = true) ?: parse(text, weekday = false, zoneNames = false)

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
