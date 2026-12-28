package app.onepod.core

import java.util.Base64
import java.util.Locale
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

// Ported from Native/OnePodCore/Sources/OnePodCore/Links.swift.
//
// Adding something by its address, and the two kinds of list files other players write: OPML for
// podcasts and M3U for playlists. Nothing here sends anything.

/** A name and password a feed asks for. Kept encrypted on the phone, by the app. */
@Serializable
data class FeedLogin(val user: String, val password: String) {
    val authorization: String get() = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
}

/**
 * An address as it was typed or pasted. Plain HTTP is read as HTTPS, the schemes podcast apps
 * give their links are read as the web's, and a name and password written into it are taken out,
 * so they are never kept with the address.
 */
data class TypedLink(val url: String, val login: FeedLogin? = null)

fun typedLink(typed: String): TypedLink? {
    var text = trimmingWhitespacesAndNewlines(typed)
    // "feed:https://…" holds a whole address; "feed://…" stands in for the scheme.
    for (scheme in listOf("feed", "podcast", "pcast", "itpc", "itms-podcast")) {
        if (!text.startsWith("$scheme:", ignoreCase = true)) continue
        text = text.drop(scheme.length + 1)
        if (text.startsWith("//")) text = "https:$text"
        break
    }
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    if (!SwiftText.contains(text, "://")) text = "https://$text"
    val parts = WebParts.of(text) ?: return null
    val scheme = parts.scheme?.lowercase(Locale.ROOT)
    val host = parts.host ?: return null
    if ((scheme != "https" && scheme != "http") || !host.contains(".") || host.startsWith(".") || host.endsWith(".")) return null
    val login = parts.user?.takeIf { it.isNotEmpty() }?.let { FeedLogin(user = it, password = parts.password ?: "") }
    parts.user = null
    parts.password = null
    parts.fragment = null
    return TypedLink(url = secureURL(parts.url ?: return null), login = login)
}

/** What an address turned out to be. */
enum class LinkKind {
    /** A podcast's feed. */
    feed,

    /** One audio file. */
    audio,

    /** Sound that does not end: a radio station. */
    station,

    /** A list of podcasts. */
    showList,

    /** A page or a file 1Pod has no use for. */
    other,
}

/** The first of an answer's bytes as text. */
private fun headText(data: ByteArray): String = String(data, 0, minOf(data.size, 4096), Charsets.UTF_8)

/**
 * Tells an address by what it answered with: its type, whether it says how long it is, the
 * headers radio stations send, and the first of its bytes.
 */
fun linkKind(url: String, contentType: String?, byteLength: Long?, isRadio: Boolean, head: ByteArray): LinkKind {
    val type = trimmingWhitespaces((contentType ?: "").lowercase(Locale.ROOT).split(';').firstOrNull { it.isNotEmpty() } ?: "")
    val text = headText(head).lowercase(Locale.ROOT)
    val ending = WebAddress.url(url)?.pathExtension ?: ""
    if (text.contains("<opml")) return LinkKind.showList
    if (text.contains("<rss") || text.contains("<rdf:rdf")) return LinkKind.feed
    if (isRadio || isStationList(url, contentType) || type.contains("apple.mpegurl") || ending.lowercase(Locale.ROOT) == "m3u8") return LinkKind.station
    if (text.startsWith("#extm3u") || text.startsWith("[playlist]")) return LinkKind.station
    val named = AudioFormat.fromExtension(ending) != null
    if (type.startsWith("audio/")) return if (byteLength == null && !named) LinkKind.station else LinkKind.audio
    if (type.startsWith("text/html") || text.contains("<!doctype html") || text.contains("<html")) return LinkKind.other
    return if (named) LinkKind.audio else LinkKind.other
}

/**
 * What a station list, a .pls or .m3u file, calls its first station. Null when it does not say.
 * Lists that name several servers for one station number them, "Name (#1): about", and only the
 * name is kept.
 */
fun stationListName(data: ByteArray): String? {
    for (line in headText(data).split(*newlines)) {
        val comma = line.indexOf(',')
        val said = when {
            line.startsWith("title1=", ignoreCase = true) -> line.substring(7)
            line.startsWith("#extinf:-1", ignoreCase = true) && comma >= 0 -> line.substring(comma + 1)
            else -> continue
        }
        val mark = said.indexOf("(#")
        val name = when {
            mark < 0 -> said
            said.substring(0, mark).isBlank() -> said.substring(mark + 2).dropWhile { it != ')' }.drop(1)
            else -> said.substring(0, mark)
        }
        return trimmingWhitespaces(name).ifEmpty { null }
    }
    return null
}

/**
 * The feed a web page says it has, as podcasts' own sites do, for an address copied from the
 * address bar. Null when the page names none.
 */
fun feedLink(inPage: ByteArray, at: String): String? {
    val text = String(inPage, Charsets.UTF_8)
    var from = 0
    while (true) {
        val start = text.indexOf("<link", from, ignoreCase = true)
        if (start < 0) return null
        val end = text.indexOf('>', start)
        if (end < 0) return null
        val tag = text.substring(start + 5, end)
        from = end
        val name = tag.indexOf("href", ignoreCase = true)
        if (!tag.contains("application/rss+xml", ignoreCase = true) || name < 0) continue
        val after = tag.substring(name + 4).dropWhile { it == '=' || it.isWhitespace() }
        val quote = after.firstOrNull()
        if (quote != '"' && quote != '\'') continue
        val found = resolved(decodedEntities(after.drop(1).takeWhile { it != quote }), at) ?: continue
        val scheme = WebAddress.url(found)?.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") continue
        return secureURL(found)
    }
}

/** `URL(string:relativeTo:)`'s `absoluteURL`: an address as a page at `base` means it (RFC 3986, 5.2). */
private fun resolved(address: String, base: String): String? {
    val link = WebAddress.url(address) ?: return null
    if (link.scheme != null) return link.text
    val page = WebAddress.url(base) ?: return null
    if (link.hasAuthority) return "${page.scheme}:${link.text}"
    // The base's scheme, name and port, up to its path.
    val site = page.text.length.let { all -> page.text.indexOfAny(charArrayOf('/', '?', '#'), page.text.indexOf("://") + 3).let { if (it < 0) all else it } }
    val path = when {
        link.path.isEmpty() -> page.path
        link.path.startsWith("/") -> withoutDots(link.path)
        else -> withoutDots(page.path.substringBeforeLast('/', "") + "/" + link.path)
    }
    val query = link.query ?: if (link.path.isEmpty()) page.query else null
    return page.text.substring(0, site) + path + (query?.let { "?$it" } ?: "") + (link.fragment?.let { "#$it" } ?: "")
}

/** A path from the root with its "." and ".." worked out. */
private fun withoutDots(path: String): String {
    val kept = mutableListOf<String>()
    val parts = path.substring(1).split('/')
    for ((place, part) in parts.withIndex()) {
        if (part == "..") kept.removeLastOrNull()
        if (part != "." && part != "..") kept += part else if (place == parts.size - 1) kept += ""
    }
    return "/" + kept.joinToString("/")
}

/**
 * Where the directory tells the feed of a show, for a link shared from Apple Podcasts. Its answer
 * is read like a search's. Null for any other address.
 */
fun sharedShowURL(url: String): String? {
    val address = WebAddress.url(url) ?: return null
    val host = address.urlHost?.lowercase(Locale.ROOT)
    if (host != "podcasts.apple.com" && host != "itunes.apple.com") return null
    val number = address.urlPath.split('/').lastOrNull { it.startsWith("id") }?.drop(2) ?: return null
    if (number.isEmpty() || number.length > 20 || !number.all { it in '0'..'9' }) return null
    return "https://itunes.apple.com/lookup?id=$number&entity=podcast"
}

/**
 * What a file fetched from an address is called: the last part of the address, with an ending
 * its type stands for when it has none of its own.
 */
fun linkFileName(url: String, contentType: String?): String {
    val address = WebAddress.url(url)
    val part = WebAddress.lastPathComponent(address?.path ?: "").let { WebAddress.percentDecode(it) ?: "" }
    val last = (WebAddress.percentDecode(part) ?: part).replace("/", "-").replace(":", "-")
    val stem = NSPath.deletingPathExtension(last).trim {
        val kind = Character.getType(it)
        it == '.' || it == ' ' || kind == Character.CONTROL.toInt() || kind == Character.FORMAT.toInt()
    }.ifEmpty { address?.urlHost ?: "Audio" }
    val short = SwiftText.characters(stem).take(120).joinToString("")
    val ending = NSPath.pathExtension(last)
    if (AudioFormat.fromExtension(ending) != null) return short + "." + ending.lowercase(Locale.ROOT)
    val type = (contentType ?: "").lowercase(Locale.ROOT)
    val endings = listOf("mp4" to "m4a", "m4a" to "m4a", "aac" to "aac", "flac" to "flac", "wav" to "wav", "aiff" to "aiff", "opus" to "opus", "ogg" to "ogg")
    return short + "." + (endings.firstOrNull { type.contains(it.first) }?.second ?: "mp3")
}

// MARK: Lists of podcasts

/** The shows in an OPML file, as podcast apps export them, each once and in order. */
fun parseShowList(data: ByteArray): List<PodcastShow> {
    val reader = OutlineReader()
    if (!XMLReading.parse(data, reader)) {
        val second = OutlineReader()
        XMLReading.parse(mendedFeed(data), second)
        if (second.shows.size > reader.shows.size) return second.shows
    }
    return reader.shows
}

private class OutlineReader : DefaultHandler() {
    val shows = mutableListOf<PodcastShow>()
    private val seen = mutableSetOf<String>()

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        if (qName.lowercase(Locale.ROOT) != "outline") return
        val named = HashMap<String, String>()
        for (at in 0 until attributes.length) named.putIfAbsent(attributes.getQName(at).lowercase(Locale.ROOT), attributes.getValue(at))
        // A feed with a name and password in its address is left out: they are not kept with it.
        val address = named["xmlurl"] ?: return
        val link = typedLink(address) ?: return
        if (link.login != null || !seen.add(link.url)) return
        val title = decodedEntities(trimmingWhitespacesAndNewlines(named["title"] ?: named["text"] ?: ""))
        shows += PodcastShow(feed = link.url, title = title.ifEmpty { WebAddress.url(link.url)?.urlHost ?: address }, author = "")
    }
}

/** An OPML file of the listener's shows, for another podcast app. */
fun showList(shows: List<PodcastShow>): ByteArray {
    fun plain(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    val rows = shows.joinToString("") { "    <outline type=\"rss\" text=\"${plain(it.title)}\" title=\"${plain(it.title)}\" xmlUrl=\"${plain(it.feed)}\"/>\n" }
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n  <head><title>1Pod podcasts</title></head>\n  <body>\n$rows  </body>\n</opml>\n".toByteArray(Charsets.UTF_8)
}

// MARK: Playlists

/** The songs an M3U file lists, in order, as the paths it gives them. */
fun parsePlaylistFile(data: ByteArray): List<String> {
    val marked = data.size >= 3 && data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() && data[2] == 0xBF.toByte()
    val bytes = if (marked) data.copyOfRange(3, data.size) else data
    val text = SwiftText.decode(bytes, Charsets.UTF_8) ?: String(bytes, Charsets.ISO_8859_1)
    // A stream's own list of pieces is no playlist.
    if (text.contains("#EXT-X-")) return emptyList()
    return text.split(*newlines).map(::trimmingWhitespaces)
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("http", ignoreCase = true) }
        .map { path ->
            val bare = if (path.startsWith("file://", ignoreCase = true)) path.drop(7) else path
            (WebAddress.percentDecode(bare) ?: bare).replace("\\", "/")
        }
}

/**
 * The library's songs a playlist file means, in its order. Its paths are from another computer,
 * so a song is told by as much of the end of its path as agrees: the file's name must, without
 * its ending, and of several with that name the one whose folders agree the furthest is meant.
 */
fun playlistSongs(paths: List<String>, tracks: List<Track>): List<TrackID> {
    /** The parts of a path from its end, the file's name first and without its ending. */
    fun parts(path: String): List<String> {
        val parts = path.split('/').filter { it.isNotEmpty() }.map { swiftLowercased(canonicalForm(it)) }.reversed()
        return parts.take(1).map(NSPath::deletingPathExtension) + parts.drop(1)
    }
    val named = HashMap<String, MutableList<Pair<List<String>, TrackID>>>()
    for (track in tracks) {
        val all = parts(track.relativePath)
        all.firstOrNull()?.let { named.getOrPut(it) { mutableListOf() } += Pair(all, track.id) }
    }
    return paths.mapNotNull { path ->
        val wanted = parts(path)
        val found = wanted.firstOrNull()?.let { named[it] }
        // The first of those that agree the furthest.
        found?.maxByOrNull { (parts, _) -> wanted.zip(parts).takeWhile { it.first == it.second }.size }?.second
    }
}
