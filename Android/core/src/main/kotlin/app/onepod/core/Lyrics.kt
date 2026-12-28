package app.onepod.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Ported from Native/OnePodCore/Sources/OnePodCore/Lyrics.swift.
//
// Lyrics, an Advanced setting that is off until the listener turns it on. They come from a Lyrica
// server the listener runs (https://github.com/Wilooper/Lyrica), and from nowhere else: 1Pod
// ships no lyrics and knows no server of its own. This file only builds addresses and reads
// replies. The app's `LyricsServer` is the one place that sends a request, to that one server.
//
// What goes out is a song's artist and title, nothing else, and only for a song whose lyrics
// the listener opens, or the one after it in the list.

/**
 * One line of a song's words. `start` is when it is sung, in milliseconds from the start of the
 * song, for lyrics that follow the song. It is null for plain lyrics.
 */
@Serializable
data class LyricLine(val text: String, val start: Int? = null)

/**
 * A song's words as the server gave them: timed lines in the order they are sung, or plain
 * lines in which an empty line parts two verses.
 */
@Serializable
data class Lyrics(val lines: List<LyricLine>) {
    /** True when every line knows when it is sung. */
    val isTimed: Boolean get() = lines.isNotEmpty() && lines.all { it.start != null }
}

/** What the server said about one song. */
sealed interface LyricsAnswer {
    data class Found(val lyrics: Lyrics) : LyricsAnswer

    /** The server looked and has none. Kept for a day. */
    data object NotFound : LyricsAnswer

    /** The server could not answer, or the answer could not be read. Not kept, so the next look asks again. */
    data object Failed : LyricsAnswer
}

// MARK: The server's address

/**
 * Reads a Lyrica address the way people type one: a host, a port if it has one, and a path if
 * it sits behind a proxy. Plain HTTP is refused. The song being played goes out with every
 * request, and over plain HTTP anyone on the way could read it.
 */
fun lyricaServerURL(typed: String): String? {
    var text = trimmingWhitespacesAndNewlines(typed)
    if (text.isEmpty()) return null
    if (!SwiftText.contains(text, "://")) text = "https://$text"
    val parts = WebParts.of(text) ?: return null
    if (parts.scheme?.lowercase() != "https") return null
    val host = parts.host ?: return null
    if (host.isEmpty()) return null
    parts.setScheme("https")
    parts.user = null
    parts.password = null
    parts.query = null
    parts.fragment = null
    var path = parts.path
    while (SwiftText.hasSuffix(path, "/")) path = path.dropLast(1)
    // An address copied from the server's own examples ends in one of these.
    for (tail in listOf("/lyrics", "/health")) {
        if (SwiftText.hasSuffix(path.lowercase(), tail)) path = path.dropLast(tail.length)
    }
    while (SwiftText.hasSuffix(path, "/")) path = path.dropLast(1)
    parts.path = path
    return parts.url
}

/** The address of one of the server's own paths, below wherever it sits. Null for an address that is not HTTPS. */
private fun lyricaURL(server: String, tail: String, query: List<Pair<String, String>>): String? {
    val parts = WebParts.of(server) ?: return null
    if (parts.scheme?.lowercase() != "https") return null
    val host = parts.host ?: return null
    if (host.isEmpty()) return null
    parts.user = null
    parts.password = null
    parts.fragment = null
    var path = parts.path
    while (SwiftText.hasSuffix(path, "/")) path = path.dropLast(1)
    parts.path = path + tail
    if (query.isEmpty()) parts.query = null else parts.setQueryItems(query)
    // A plus sign in a query means a space to the server, so it is spelled out.
    parts.percentEncodedQuery = parts.percentEncodedQuery?.replace("+", "%2B")
    return parts.url
}

/**
 * The question for one song: its artist and its title, and that lines with times are wanted
 * where the server has them. Null when either name is empty, or when the server is not HTTPS.
 */
fun lyricaRequestURL(server: String, artist: String, title: String): String? {
    val artistName = trimmingWhitespacesAndNewlines(artist)
    val titleName = trimmingWhitespacesAndNewlines(title)
    if (artistName.isEmpty() || titleName.isEmpty()) return null
    return lyricaURL(server, "/lyrics/", listOf("artist" to artistName, "song" to titleName, "timestamps" to "true"))
}

/**
 * The server's health check, asked once when Lyrics is turned on, to see that the address is a
 * Lyrica server. Nothing about the listener's music goes with it.
 */
fun lyricaHealthURL(server: String): String? = lyricaURL(server, "/health", emptyList())

/** Whether a health check's answer came from a Lyrica server that is up. */
fun isLyricaHealthy(data: ByteArray, status: Int): Boolean {
    if (status != 200) return false
    val reply = ReplyJSON.parse(data) as? JsonObject ?: return false
    return reply.looseString("status") == "healthy" || reply.looseString("service") == "Lyrica"
}

// MARK: Which songs are asked about

/** The artist and title one song is asked about. */
data class LyricsQuery(val artist: String, val title: String)

/**
 * The artist and title to ask about, or null when there is nothing worth asking: a name is
 * missing, or the artist is the one given to a file with no tags. A file with no tags is never
 * asked about. A file with an artist tag but no title tag is: its title is its file name.
 */
fun lyricsQuery(track: Track): LyricsQuery? {
    val artist = trimmingWhitespacesAndNewlines(track.artist)
    val title = trimmingWhitespacesAndNewlines(track.title)
    if (artist.isEmpty() || title.isEmpty() || artist.lowercase() == "unknown artist") return null
    return LyricsQuery(artist, title)
}

/**
 * Whether a track can have lyrics. A radio station, a podcast episode, an audiobook and the
 * demo collection have none, so nothing is asked for them.
 */
fun lyricsCanBeAsked(track: Track, isEpisode: Boolean): Boolean {
    if (track.collection != CollectionKind.owned || track.id.isRadio || track.isAudiobook || isEpisode) return false
    return lyricsQuery(track) != null
}

// MARK: Reading the answer

/**
 * Reads what the server answered for one song. Lines with times win over plain lyrics. An error
 * that says there are no lyrics is `NotFound`, whatever the HTTP status: the server's code
 * answers it with 200 and its documentation says 404. Any other error, and an answer that is not
 * the server's JSON, is `Failed`.
 */
fun parseLyricaReply(data: ByteArray): LyricsAnswer {
    // `{"status": …, "data": {…}}` or `{"status": "error", "error": {"message": …}}`. A field of
    // the wrong type is read as missing.
    val reply = ReplyJSON.parse(data) as? JsonObject ?: return LyricsAnswer.Failed
    if (reply.containsKey(ReplyJSON.invalid)) return LyricsAnswer.Failed
    return when (reply.looseString("status")) {
        "success" -> {
            val found = reply.looseObject("data") ?: return LyricsAnswer.Failed
            val timed = timedLines(found)
            if (timed.isNotEmpty()) return LyricsAnswer.Found(Lyrics(timed))
            val plain = plainLyricLines(found.looseString("lyrics") ?: "")
            if (plain.isEmpty()) LyricsAnswer.NotFound else LyricsAnswer.Found(Lyrics(plain.map { LyricLine(it) }))
        }
        "error" -> {
            val message = (reply.looseObject("error")?.looseString("message") ?: "").lowercase()
            if (SwiftText.contains(message, "no lyrics")) LyricsAnswer.NotFound else LyricsAnswer.Failed
        }
        else -> LyricsAnswer.Failed
    }
}

/**
 * The song's `timed_lyrics` items with `text` and `start_time` in milliseconds. Items with no
 * words or no start are left out, and the rest are put in the order they are sung.
 */
private fun timedLines(data: JsonObject): List<LyricLine> {
    val list = data["timed_lyrics"] as? JsonArray ?: return emptyList()
    val lines = mutableListOf<LyricLine>()
    for (element in list) {
        val item = element as? JsonObject ?: continue
        if (item.containsKey(ReplyJSON.invalid)) continue
        val text = trimmingWhitespacesAndNewlines(item.looseString("text") ?: continue)
        if (text.isEmpty()) continue
        val start = item.looseNumber("start_time") ?: continue
        if (!start.isFinite() || start >= Int.MAX_VALUE.toDouble()) continue
        lines += LyricLine(text, maxOf(0.0, start).toInt())
    }
    return lines.sortedBy { it.start ?: 0 }
}

/** A string, or null when the key is missing or holds something else. */
private fun JsonObject.looseString(key: String): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || !value.isString || value.content == ReplyJSON.invalid) return null
    return value.content
}

/** A number, or null when the key is missing or holds something else, as JSONDecoder reads a Double. */
private fun JsonObject.looseNumber(key: String): Double? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || value.isString || value.content == "true" || value.content == "false") return null
    return ReplyJSON.double(value.content)
}

private fun JsonObject.looseObject(key: String): JsonObject? {
    val value: JsonElement = this[key] ?: return null
    val inner = value as? JsonObject ?: return null
    return if (inner.containsKey(ReplyJSON.invalid)) null else inner
}

/**
 * Plain lyrics as lines: spaces trimmed, one empty line kept between verses, none at either
 * end. LRC time tags at the start of a line, "[01:02.34]", are taken off, for a server that sent
 * timed lyrics as text.
 */
fun plainLyricLines(text: String): List<String> {
    val unified = text.replace("\r\n", "\n").replace("\r", "\n")
    val lines = mutableListOf<String>()
    for (raw in unified.split("\n")) {
        if (isHeaderTag(raw)) continue
        val line = trimmingWhitespacesAndNewlines(withoutTimeTags(raw))
        if (line.isNotEmpty()) {
            lines += line
        } else if (lines.isNotEmpty() && lines.last().isNotEmpty()) {
            lines += ""
        }
    }
    while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
    return lines
}

/** The line without the LRC time tags it starts with. */
private fun withoutTimeTags(line: String): String {
    var rest = line.trimStart()
    while (rest.startsWith("[")) {
        val close = rest.indexOf(']')
        if (close < 0 || !isTimeTag(rest.substring(1, close))) break
        rest = rest.substring(close + 1).trimStart()
    }
    return rest
}

private val headerTags = setOf("ar", "ti", "al", "au", "by", "re", "ve", "la", "offset", "length", "tool")

/** A line that says something about the lyrics and is not sung: "[ar:Queen]", "[offset:+500]". */
private fun isHeaderTag(line: String): Boolean {
    val text = trimmingWhitespacesAndNewlines(line)
    if (!text.startsWith("[") || !text.endsWith("]")) return false
    val colon = text.indexOf(':')
    return colon >= 0 && text.substring(1, colon).lowercase() in headerTags
}

/** "mm:ss", "mm:ss.xx" or "mm:ss:xx", in ASCII digits. */
private fun isTimeTag(inner: String): Boolean {
    val parts = inner.split(":", limit = 2)
    if (parts.size != 2 || !isDigits(parts[0])) return false
    return parts[1].split('.', ':', limit = 2).all(::isDigits)
}

private fun isDigits(text: String): Boolean = text.isNotEmpty() && text.all { it in '0'..'9' }

// MARK: Following the song

/**
 * The line being sung at a moment of the song: the last line that has started by then. Null
 * before the first line, and for lyrics with no times.
 */
fun currentLyricLine(lyrics: Lyrics, atMillis: Int): Int? {
    if (!lyrics.isTimed) return null
    var low = 0
    var high = lyrics.lines.size
    // The first line that starts later than now.
    while (low < high) {
        val middle = (low + high) / 2
        if ((lyrics.lines[middle].start ?: 0) <= atMillis) low = middle + 1 else high = middle
    }
    return if (low == 0) null else low - 1
}

// MARK: Keeping answers

/**
 * One answer kept in the app's caches, for one track. `lyrics` is null when the server had none.
 * The artist and title it was asked with are kept too, so a song whose tags change is asked again.
 */
@Serializable
data class LyricsCacheEntry(
    val track: String,
    val artist: String,
    val title: String,
    /** When it was kept, in milliseconds since 1970. */
    val savedAt: Long,
    val lyrics: Lyrics?,
)

/** How long the server's "none" is believed: a day. */
const val lyricsNotFoundMillis: Long = 86_400_000

/**
 * Whether a kept answer still stands for a track. Lyrics stand until the caches are cleared or
 * Lyrics is turned off. A "none" stands for a day.
 */
fun lyricsCacheEntryIsFresh(entry: LyricsCacheEntry, track: Track, nowMillis: Long): Boolean {
    val query = lyricsQuery(track) ?: return false
    if (entry.track != track.id.rawValue || entry.artist != query.artist || entry.title != query.title) return false
    if (entry.lyrics != null) return true
    val age = nowMillis - entry.savedAt
    return age >= 0 && age < lyricsNotFoundMillis
}

/**
 * The file a track's answer is kept in: the `stableName` of its id, so any id makes a short, safe
 * file name. The entry names its track, so two ids that met in one name would not be mixed up.
 */
fun lyricsCacheFileName(id: TrackID): String = stableName(id.rawValue).padStart(16, '0') + ".json"
