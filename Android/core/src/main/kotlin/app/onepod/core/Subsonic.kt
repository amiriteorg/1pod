package app.onepod.core

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

// Ported from Native/OnePodCore/Sources/OnePodCore/Subsonic.swift.
//
// A music server of the listener's own: Navidrome, or anything else that speaks the Subsonic
// API. This file only builds addresses and reads replies. The app's music server code is the one
// place that sends a request, and it sends them to that one server.
//
// Web addresses are Strings. `WebAddress` and `WebParts` at the end of this file take them apart
// and put them together as Foundation's URL and URLComponents do, so the addresses come out as the
// Swift's do. `ReplyJSON` reads replies as Foundation's JSONDecoder reads them into the Swift's
// Decodable types. Nextcloud.kt and Podcasts.kt use both.

/**
 * An account on the server. The password is not kept. What is kept is what the API asks for
 * in its place: for Subsonic a salt, and the MD5 of the password followed by the salt; for
 * Jellyfin and Plex the key the server gave at sign-in. An account kept before there were other
 * kinds is a Subsonic one.
 */
@Serializable
data class ServerAccount(
    val server: String,
    val user: String,
    val token: String,
    val salt: String,
    val kind: ServerKind = ServerKind.subsonic,
    /** The account's id on Jellyfin, or the server's own id on Plex. */
    val userID: String? = null,
    /** The made-up id this app goes by on a Jellyfin or Plex server. */
    val device: String? = null,
    /** Every address a Plex server can be reached at. `server` is the one in use. */
    val addresses: List<String>? = null,
) {
    companion object {
        /** Works out the token from a password, which is then let go. Null where Swift's failable init fails. */
        fun of(server: String, user: String, password: String, salt: String): ServerAccount? {
            val name = user.trim()
            val saltCharacters = SwiftText.characters(salt)
            if (name.isEmpty() || password.isEmpty() || saltCharacters.size < 6 || !saltCharacters.all(SwiftText::isLetterOrNumber)) return null
            val token = md5Hex(password + salt) ?: return null
            return ServerAccount(server = server, user = name, token = token, salt = salt)
        }
    }
}

/** The MD5 of the text's UTF-8 bytes in lower-case hex. Nullable as in Swift, where it needs CryptoKit; never null here. */
internal fun md5Hex(text: String): String? {
    val hex = "0123456789abcdef"
    return buildString {
        for (byte in MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))) {
            append(hex[(byte.toInt() shr 4) and 0xF]).append(hex[byte.toInt() and 0xF])
        }
    }
}

/**
 * Reads a server address the way people type one. Plain HTTP is refused: the token goes out
 * with every request, and anyone on the network who read it could use the account.
 */
fun musicServerURL(typed: String): String? {
    var text = typed.trim()
    if (text.isEmpty()) return null
    if (!SwiftText.contains(text, "://")) text = "https://$text"
    val parts = WebParts.of(text) ?: return null
    if (parts.scheme?.lowercase() != "https") return null
    val host = parts.host ?: return null
    if (host.isEmpty()) return null
    parts.user = null
    parts.password = null
    parts.query = null
    parts.fragment = null
    var path = parts.path
    while (SwiftText.hasSuffix(path, "/")) path = path.dropLast(1)
    // The address bar of the server's own web player ends in one of these.
    for (tail in listOf("/web/index.html", "/web", "/app", "/rest", "/login")) {
        if (SwiftText.hasSuffix(path.lowercase(), tail)) path = path.dropLast(tail.length)
    }
    while (SwiftText.hasSuffix(path, "/")) path = path.dropLast(1)
    parts.path = path
    return parts.url
}

/**
 * The address of one API call. `view` is its name, such as "getAlbum". The account's name,
 * token and salt ride along, with the API version and the name this client goes by.
 */
fun serverRequestURL(account: ServerAccount, view: String, items: List<Pair<String, String>> = emptyList(), json: Boolean = true): String? {
    if (view.isEmpty() || !SwiftText.characters(view).all(SwiftText::isLetterOrNumber)) return null
    val rest = WebAddress.appendingPathComponent(account.server, "rest") ?: return null
    val address = WebAddress.appendingPathComponent(rest, "$view.view") ?: return null
    val parts = WebParts.of(address) ?: return null
    val query = mutableListOf(
        "u" to account.user,
        "t" to account.token,
        "s" to account.salt,
        "v" to "1.16.1",
        "c" to "1Pod",
    )
    if (json) query += "f" to "json"
    query += items
    parts.setQueryItems(query)
    // A plus sign in a query means a space to these servers, so it is spelled out.
    parts.percentEncodedQuery = parts.percentEncodedQuery?.replace("+", "%2B")
    return parts.url
}

/** The song's own file, as it sits on the server, not a re-encoded copy. */
fun serverSongURL(account: ServerAccount, song: ServerSong): String? = when (account.kind) {
    ServerKind.subsonic -> serverRequestURL(account, "stream", listOf("id" to song.id, "format" to "raw"), json = false)
    ServerKind.jellyfin -> jellyfinSongURL(account, song)
    ServerKind.plex -> plexSongURL(account, song)
}

fun serverCoverURL(account: ServerAccount, cover: String, size: Int = 600): String? {
    if (cover.isEmpty()) return null
    val pixels = maxOf(64, minOf(size, 1500))
    return when (account.kind) {
        ServerKind.subsonic -> serverRequestURL(account, "getCoverArt", listOf("id" to cover, "size" to pixels.toString()), json = false)
        ServerKind.jellyfin -> jellyfinCoverURL(account, cover, pixels)
        ServerKind.plex -> plexCoverURL(account, cover, pixels)
    }
}

// What the server holds

data class ServerArtist(val id: String, val name: String, val albumCount: Int)

data class ServerAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val year: Int? = null,
    val songCount: Int,
    val cover: String? = null,
)

data class ServerSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val track: Int,
    val disc: Int,
    val seconds: Int,
    /** The file's extension, as the server reports it. */
    val suffix: String,
    val byteLength: Long,
    val cover: String? = null,
    val genre: String? = null,
    /** Where the song's file is on a Plex server, which is not worked out from its id. */
    val file: String? = null,
) {
    val format: AudioFormat get() = AudioFormat.fromExtension(suffix) ?: AudioFormat.mp3
}

data class ServerPlaylist(val id: String, val name: String, val songCount: Int)

/** Where the listener is on the server. It carries its own title, so a page can name itself. */
@Serializable
data class ServerPlace(
    val kind: Kind,
    /** The artist, album or playlist, or for `albums` which list: newest, recent, frequent, random. */
    val id: String = "",
    val title: String,
) {
    @Serializable
    enum class Kind { root, artists, artist, albums, album, playlists, playlist, radio }

    /** Names the listing this place shows. */
    val key: String get() = kind.name + "/" + id

    companion object {
        val root = ServerPlace(Kind.root, title = "Music server")
    }
}

/** Why a reply could not be read. Thrown by [ServerResult.get], as Swift's `Result.get()` throws it. */
sealed class ServerFailure(message: String) : Exception(message) {
    /** The name or the password is wrong. */
    object WrongPassword : ServerFailure("The name or the password is wrong.") { private fun readResolve(): Any = WrongPassword }

    /** The account is not allowed to do this, or the server wants a kind of sign-in this app does not do. */
    data class NotAllowed(override val message: String) : ServerFailure(message)

    object NotFound : ServerFailure("Not found.") { private fun readResolve(): Any = NotFound }

    /** The server answered, but not in a way that could be read as this API. */
    object NotThisKindOfServer : ServerFailure("Not a music server.") { private fun readResolve(): Any = NotThisKindOfServer }

    data class Other(override val message: String) : ServerFailure(message)
}

/** Swift's `Result<T, ServerFailure>`: a reply read as a `T`, or why it could not be. */
sealed interface ServerResult<out T> {
    data class Success<out T>(val value: T) : ServerResult<T>
    data class Failure(val failure: ServerFailure) : ServerResult<Nothing>

    /** The value, or the failure thrown. */
    fun get(): T = when (this) {
        is Success -> value
        is Failure -> throw failure
    }

    fun <U> map(transform: (T) -> U): ServerResult<U> = when (this) {
        is Success -> Success(transform(value))
        is Failure -> this
    }
}

/**
 * The call the server wraps every answer in: `subsonic-response`, with its `status` and an
 * `error` when it failed. `body` reads the answer itself out of the same object; a body that
 * cannot be read makes the reply not this kind of server.
 */
private fun <T> open(data: ByteArray, body: ReplyJSON.(JsonObject) -> T): ServerResult<T> {
    val inner: JsonObject
    val status: String
    val code: Long?
    val message: String?
    try {
        with(ReplyJSON) {
            inner = parse(data).asObject().requiredObject("subsonic-response")
            status = inner.requiredString("status")
            val error = inner.optionalObject("error")
            code = error?.optionalInt("code")
            message = error?.optionalString("message")
        }
    } catch (e: ReplyJSON.Mismatch) {
        return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    }
    if (status != "ok") {
        val text = message ?: ""
        return ServerResult.Failure(
            when (code) {
                40L -> ServerFailure.WrongPassword
                41L, 50L -> ServerFailure.NotAllowed(text)
                70L -> ServerFailure.NotFound
                else -> ServerFailure.Other(text)
            },
        )
    }
    val value = try { ReplyJSON.body(inner) } catch (e: ReplyJSON.Mismatch) { null }
        ?: return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    return ServerResult.Success(value)
}

/** Some servers send ids and counts as numbers and some as text. Either is read: Swift's `Loose.int`. */
private fun looseInt(text: String): Int = SwiftText.int64(text)?.let { it.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() } ?: 0

private class ArtistBody(val id: String, val name: String?, val albumCount: String?, val album: List<AlbumBody>?) {
    val value: ServerArtist?
        get() {
            if (id.isEmpty()) return null
            return ServerArtist(id = id, name = clean(name, "Unknown artist"), albumCount = albumCount?.let(::looseInt) ?: 0)
        }
}

private class AlbumBody(
    val id: String,
    val name: String?,
    val title: String?,
    val artist: String?,
    val year: String?,
    val songCount: String?,
    val coverArt: String?,
    val song: List<SongBody>?,
) {
    val value: ServerAlbum?
        get() {
            if (id.isEmpty()) return null
            val year = year?.let(::looseInt) ?: 0
            return ServerAlbum(
                id = id,
                name = clean(name ?: title, "Untitled"),
                artist = clean(artist, "Unknown artist"),
                year = if (year > 0) year else null,
                songCount = songCount?.let(::looseInt) ?: song?.size ?: 0,
                cover = coverArt?.ifEmpty { null },
            )
        }
}

private class SongBody(
    val id: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val genre: String?,
    val displayAlbumArtist: String?,
    val track: String?,
    val discNumber: String?,
    val duration: String?,
    val suffix: String?,
    val size: String?,
    val coverArt: String?,
    val isDir: Boolean?,
) {
    val value: ServerSong?
        get() {
            if (id.isEmpty() || isDir == true) return null
            return ServerSong(
                id = id,
                title = clean(title, "Untitled"),
                artist = clean(artist, "Unknown artist"),
                album = clean(album, "Untitled"),
                albumArtist = clean(displayAlbumArtist, ""),
                track = maxOf(0, track?.let(::looseInt) ?: 0),
                disc = maxOf(1, discNumber?.let(::looseInt) ?: 1),
                seconds = maxOf(0, duration?.let(::looseInt) ?: 0),
                suffix = (suffix ?: "").lowercase(),
                byteLength = SwiftText.int64(size ?: "") ?: 0,
                cover = coverArt?.ifEmpty { null },
                genre = genre?.let(::cleanGenre),
            )
        }
}

private fun artistBody(element: JsonElement): ArtistBody = with(ReplyJSON) {
    val body = element.asObject()
    ArtistBody(
        id = body.requiredLoose("id"),
        name = body.optionalString("name"),
        albumCount = body.optionalLoose("albumCount"),
        album = body.optionalArray("album")?.map(::albumBody),
    )
}

private fun albumBody(element: JsonElement): AlbumBody = with(ReplyJSON) {
    val body = element.asObject()
    AlbumBody(
        id = body.requiredLoose("id"),
        name = body.optionalString("name"),
        title = body.optionalString("title"),
        artist = body.optionalString("artist"),
        year = body.optionalLoose("year"),
        songCount = body.optionalLoose("songCount"),
        coverArt = body.optionalLoose("coverArt"),
        song = body.optionalArray("song")?.map(::songBody),
    )
}

private fun songBody(element: JsonElement): SongBody = with(ReplyJSON) {
    val body = element.asObject()
    SongBody(
        id = body.requiredLoose("id"),
        title = body.optionalString("title"),
        artist = body.optionalString("artist"),
        album = body.optionalString("album"),
        genre = body.optionalString("genre"),
        displayAlbumArtist = body.optionalString("displayAlbumArtist"),
        track = body.optionalLoose("track"),
        discNumber = body.optionalLoose("discNumber"),
        duration = body.optionalLoose("duration"),
        suffix = body.optionalString("suffix"),
        size = body.optionalLoose("size"),
        coverArt = body.optionalLoose("coverArt"),
        isDir = body.optionalBoolean("isDir"),
    )
}

private fun clean(text: String?, fallback: String): String {
    val trimmed = (text ?: "").trim()
    return trimmed.ifEmpty { fallback }
}

/** Whether the account is good. Null means it is. */
fun parseServerPing(data: ByteArray): ServerFailure? = (open(data) { } as? ServerResult.Failure)?.failure

fun parseServerArtists(data: ByteArray): ServerResult<List<ServerArtist>> = open(data) { body ->
    val index = body.requiredObject("artists").optionalArray("index")?.map { it.asObject().optionalArray("artist")?.map(::artistBody) }
    (index ?: emptyList()).flatMap { it ?: emptyList() }.mapNotNull { it.value }
}

/** An artist's albums, oldest first where the server knows the year. */
fun parseServerArtist(data: ByteArray): ServerResult<List<ServerAlbum>> = open(data) { body ->
    (artistBody(body.required("artist")).album ?: emptyList()).mapNotNull { it.value }.sortedBy { it.year ?: Int.MAX_VALUE }
}

/** One of the server's album lists: newest, recently played and so on. */
fun parseServerAlbums(data: ByteArray): ServerResult<List<ServerAlbum>> = open(data) { body ->
    (body.requiredObject("albumList2").optionalArray("album")?.map(::albumBody) ?: emptyList()).mapNotNull { it.value }
}

/** An album's songs, in disc and track order, each song once. */
fun parseServerAlbum(data: ByteArray): ServerResult<List<ServerSong>> = open(data) { body ->
    distinctAlbumSongs((albumBody(body.required("album")).song ?: emptyList()).mapNotNull { it.value }).sortedWith(compareBy({ it.disc }, { it.track }))
}

/**
 * An album's songs with each song listed once. Navidrome makes one album of every copy of it it
 * finds, so an album kept in two folders, or as MP3 and as FLAC, lists each song once a copy.
 * Two entries are copies of one song when their disc, number, title and artist are the same,
 * leaving aside case and spaces at either end, and their lengths are within two seconds of each
 * other. The copy the server lists first is the one kept. A playlist does not go through this:
 * a song that is in one twice was put there twice.
 */
fun distinctAlbumSongs(songs: List<ServerSong>): List<ServerSong> {
    data class Song(val disc: Int, val track: Int, val title: String, val artist: String)
    fun plain(text: String) = trimmingWhitespacesAndNewlines(text).lowercase()
    val lengths = HashMap<Song, MutableList<Int>>()
    val kept = ArrayList<ServerSong>()
    for (song in songs) {
        val key = Song(song.disc, song.track, plain(song.title), plain(song.artist))
        if (lengths[key]?.any { kotlin.math.abs(it - song.seconds) <= 2 } == true) continue
        lengths.getOrPut(key) { mutableListOf() }.add(song.seconds)
        kept.add(song)
    }
    return kept
}

/** What a search on the server found, the best first in each. */
data class ServerFinds(
    val artists: List<ServerArtist> = emptyList(),
    val albums: List<ServerAlbum> = emptyList(),
    val songs: List<ServerSong> = emptyList(),
)

fun parseServerSearch(data: ByteArray): ServerResult<ServerFinds> = open(data) { body ->
    val found = body.requiredObject("searchResult3")
    // A song kept in two folders is found twice, and is listed once, as in its album.
    ServerFinds(
        artists = (found.optionalArray("artist")?.map(::artistBody) ?: emptyList()).mapNotNull { it.value },
        albums = (found.optionalArray("album")?.map(::albumBody) ?: emptyList()).mapNotNull { it.value },
        songs = distinctAlbumSongs((found.optionalArray("song")?.map(::songBody) ?: emptyList()).mapNotNull { it.value }),
    )
}

fun parseServerPlaylists(data: ByteArray): ServerResult<List<ServerPlaylist>> = open(data) { body ->
    val entries = body.requiredObject("playlists").optionalArray("playlist")?.map { element ->
        val entry = element.asObject()
        Triple(entry.requiredLoose("id"), entry.optionalString("name"), entry.optionalLoose("songCount"))
    }
    (entries ?: emptyList()).mapNotNull { (id, name, songCount) ->
        if (id.isEmpty()) null else ServerPlaylist(id = id, name = clean(name, "Untitled"), songCount = songCount?.let(::looseInt) ?: 0)
    }
}

/** A playlist's songs, in the order the playlist keeps them. */
fun parseServerPlaylist(data: ByteArray): ServerResult<List<ServerSong>> = open(data) { body ->
    (body.requiredObject("playlist").optionalArray("entry")?.map(::songBody) ?: emptyList()).mapNotNull { it.value }
}

// Radio stations

/**
 * An internet radio station on the server's list. It plays from the station's own address, not
 * from the server, so nothing about the account goes with the request.
 */
@Serializable
data class ServerStation(
    val id: String,
    val name: String,
    /** The address as the server has it, which can be anything. */
    val address: String,
    val cover: String? = null,
    /** Two letters, where the directory says it. */
    val country: String? = null,
) {
    val host: String get() = WebAddress.url(address)?.urlHost ?: ""

    /** True when the station is listed with a plain address, which is never asked as it stands. */
    val isPlain: Boolean get() = SwiftText.hasPrefix(trimSpaces(address).lowercase(), "http:")
}

fun parseServerStations(data: ByteArray): ServerResult<List<ServerStation>> = open(data) { body ->
    val entries = body.requiredObject("internetRadioStations").optionalArray("internetRadioStation")?.map { element ->
        val entry = element.asObject()
        listOf(entry.optionalLoose("id"), entry.optionalString("name"), entry.optionalString("streamUrl"), entry.optionalLoose("coverArt"))
    }
    (entries ?: emptyList()).mapNotNull { (id, name, streamUrl, coverArt) ->
        val address = (streamUrl ?: "").trim()
        if (address.isEmpty()) return@mapNotNull null
        val text = id ?: ""
        ServerStation(
            id = text.ifEmpty { address },
            name = clean(name, WebAddress.url(address)?.urlHost ?: "Station"),
            address = address,
            cover = coverArt?.ifEmpty { null },
        )
    }
}

/**
 * The addresses to try for a stream, all of them HTTPS. A station listed over plain HTTP is
 * very often there over HTTPS as well: on the same port, or on the usual one.
 */
fun stationAddresses(text: String): List<String> {
    val parts = WebParts.of(text.trim()) ?: return emptyList()
    val scheme = parts.scheme?.lowercase() ?: return emptyList()
    val host = parts.host ?: return emptyList()
    if (host.isEmpty()) return emptyList()
    parts.fragment = null
    // Written as "https" whatever case it was typed in: the app reads a station's list only at an https address.
    if (scheme == "https") {
        parts.setScheme("https")
        return listOfNotNull(parts.url)
    }
    if (scheme != "http" && scheme != "icy") return emptyList()
    parts.setScheme("https")
    val found = mutableListOf<String>()
    val port = parts.port
    if (port != null && port != 80L) parts.url?.let { found += it }
    parts.port = null
    parts.url?.let { found += it }
    return found
}

/** Whether an address, or what it answers with, is a list that names the stream and not the stream. */
fun isStationList(url: String, contentType: String? = null): Boolean {
    val extension = WebAddress.url(url)?.pathExtension ?: ""
    if (extension.lowercase() in listOf("pls", "m3u", "xspf", "asx")) return true
    val type = (contentType ?: "").lowercase()
    if (SwiftText.contains(type, "apple.mpegurl")) return false
    return listOf("scpls", "mpegurl", "pls+xml", "xspf", "x-ms-asf", "x-ms-asx").any { SwiftText.contains(type, it) }
}

// ICU's `\s` in NSRegularExpression, `[\t\n\f\r\p{Z}]`, spelled out so the pattern means the same on
// the JVM and on Android.
private const val icuSpace = "[\\t\\n\\f\\r\\p{Z}]"
private val listPatterns = listOf(
    Regex("<location>$icuSpace*([^<]+)</location>", RegexOption.IGNORE_CASE),
    Regex("<ref$icuSpace+href$icuSpace*=$icuSpace*\"([^\"]+)\"", RegexOption.IGNORE_CASE),
)
internal val newlines = charArrayOf('\n', '\u000B', '\u000C', '\r', '\u0085', '\u2028', '\u2029')

/** The stream addresses in a list, in order. An HLS list is a stream itself and gives none. */
fun parseStationList(data: ByteArray): List<String> {
    val head = data.copyOf(minOf(data.size, 65_536))
    val text = SwiftText.decode(head, Charsets.UTF_8) ?: String(head, Charsets.ISO_8859_1)
    if (SwiftText.contains(text, "#EXT-X-")) return emptyList()
    val found = mutableListOf<String>()
    fun add(address: String) {
        val trimmed = trimSpaces(address).replace("&amp;", "&")
        val lower = trimmed.lowercase()
        if (!(SwiftText.hasPrefix(lower, "http://") || SwiftText.hasPrefix(lower, "https://") || SwiftText.hasPrefix(lower, "icy://")) || trimmed in found) return
        found += trimmed
    }
    for (line in text.split(*newlines).filter { it.isNotEmpty() }) {
        val row = trimSpaces(line)
        val equals = row.indexOf('=')
        if (SwiftText.hasPrefix(row.lowercase(), "file") && equals >= 0) {
            add(row.substring(equals + 1))
        } else if (!SwiftText.hasPrefix(row, "#")) {
            add(row)
        }
    }
    if (found.isEmpty()) {
        // XSPF and ASX: the address is in a tag or an attribute.
        for (pattern in listPatterns) {
            for (match in pattern.findAll(text)) match.groups[1]?.let { add(it.value) }
        }
    }
    return found.take(8)
}

/** The station as Now Playing shows it. */
fun stationTrack(station: ServerStation): Track? {
    val id = TrackID.of("radio-" + stableName(station.id)) ?: return null
    return Track(
        id = id,
        collection = CollectionKind.owned,
        relativePath = "Radio/" + stableName(station.id),
        byteLength = 0,
        modifiedAtMillis = 0,
        title = station.name,
        artist = "Live radio",
        album = station.host,
        albumArtist = "",
        disc = 1,
        trackNumber = 0,
        format = AudioFormat.mp3,
        folder = "Radio",
        available = true,
    )
}

// A song as a track

/**
 * A name that depends only on what it is given, with nothing in it but hex. Used for ids and
 * for file names, so nothing the server sends becomes part of a path. FNV-1a over UTF-8.
 */
fun stableName(text: String): String {
    var hash = -0x340d631b7bdddcdbL // 0xCBF29CE484222325
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 0x100000001B3L
    }
    return java.lang.Long.toUnsignedString(hash, 16)
}

/** The id a song from the server plays under while it is not part of the library. */
fun serverTrackID(song: ServerSong): TrackID? = TrackID.of("server-" + stableName(song.id))

/**
 * Where a song is filed when it is added to the library: artist, album, then its number and
 * title. Slashes and dots that could climb out of a folder are taken out of every part.
 */
fun serverLibraryPath(song: ServerSong): String {
    fun part(text: String, fallback: String): String {
        var name = text.replace("/", "-").replace("\\", "-").replace(":", "-")
        name = trimCodePoints(name) { it == '.'.code || it == ' '.code || isKotlinWhitespace(it) || isControl(it) }
        name = buildString { name.codePoints().forEach { if (!isControl(it)) appendCodePoint(it) } }
        return if (name.isEmpty()) fallback else SwiftText.characters(name).take(120).joinToString("")
    }
    val by = part(song.albumArtist.ifEmpty { song.artist }, "Unknown artist")
    val album = part(song.album, "Untitled")
    val number = if (song.track > 0) String.format(Locale.ROOT, "%02d ", song.track) else ""
    val disc = if (song.disc > 1) "${song.disc}-" else ""
    val suffix = SwiftText.characters(part(song.suffix, "mp3").lowercase()).filter(SwiftText::isLetterOrNumber).joinToString("")
    return "$by/$album/$disc$number${part(song.title, "Untitled")}.${suffix.ifEmpty { "mp3" }}"
}

/** The song as the menus and Now Playing show it. Its names come from the server's catalog. */
fun serverTrack(song: ServerSong): Track? {
    val id = serverTrackID(song) ?: return null
    val path = serverLibraryPath(song)
    return Track(
        id = id,
        collection = CollectionKind.owned,
        relativePath = path,
        byteLength = song.byteLength,
        modifiedAtMillis = 0,
        title = song.title,
        artist = song.artist,
        album = song.album,
        albumArtist = song.albumArtist,
        disc = song.disc,
        trackNumber = song.track,
        format = song.format,
        folder = WebAddress.deletingLastPathComponent(path),
        available = true,
        genre = song.genre ?: "",
        compilation = song.albumArtist.lowercase() in listOf("various artists", "various"),
    )
}

/** The song's names as tags, for when it is added to the library. */
fun serverTags(song: ServerSong): AudioTags = AudioTags(
    title = song.title,
    artist = song.artist,
    album = song.album,
    albumArtist = song.albumArtist.ifEmpty { null },
    disc = song.disc,
    trackNumber = if (song.track > 0) song.track else null,
    genre = song.genre,
)

/**
 * Swift's Strings are sequences of Characters, extended grapheme clusters, and its `count`,
 * `prefix`, `split`, `hasPrefix`, `hasSuffix` and `contains` work on whole Characters: "://"
 * followed by a combining accent does not contain "://". These do the same.
 */
internal object SwiftText {
    private val cluster = Regex("\\X")

    fun characters(text: String): List<String> = cluster.findAll(text).map { it.value }.toList()

    private fun boundaries(text: String): BooleanArray {
        val boundary = BooleanArray(text.length + 1)
        boundary[text.length] = true
        for (match in cluster.findAll(text)) boundary[match.range.first] = true
        return boundary
    }

    fun hasPrefix(text: String, prefix: String): Boolean =
        text.startsWith(prefix) && (prefix.isEmpty() || boundaries(text)[prefix.length])

    fun hasSuffix(text: String, suffix: String): Boolean =
        text.endsWith(suffix) && (suffix.isEmpty() || boundaries(text)[text.length - suffix.length])

    fun contains(text: String, part: String): Boolean {
        var at = text.indexOf(part)
        if (at < 0 || part.isEmpty()) return at >= 0
        val boundary = boundaries(text)
        while (at >= 0) {
            if (boundary[at] && boundary[at + part.length]) return true
            at = text.indexOf(part, at + 1)
        }
        return false
    }

    /** `split(separator:)` with a one-Character separator; empty pieces are left out, as Swift leaves them out. */
    fun split(text: String, separator: String): List<String> {
        val pieces = mutableListOf<String>()
        val piece = StringBuilder()
        for (character in characters(text)) {
            if (character == separator) {
                if (piece.isNotEmpty()) pieces += piece.toString()
                piece.setLength(0)
            } else {
                piece.append(character)
            }
        }
        if (piece.isNotEmpty()) pieces += piece.toString()
        return pieces
    }

    /** `isLetter || isNumber`: the Character's first scalar is Alphabetic or has a numeric type. */
    fun isLetterOrNumber(character: String): Boolean {
        if (character.isEmpty()) return false
        val scalar = character.codePointAt(0)
        return Character.isAlphabetic(scalar) || Character.getNumericValue(scalar) != -1
    }

    /** `Int64(text)`: an optional sign and ASCII digits, nothing else, in range. */
    fun int64(text: String): Long? {
        val digits = if (text.startsWith("+") || text.startsWith("-")) text.substring(1) else text
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        return text.removePrefix("+").toLongOrNull()
    }

    /** `String(data:encoding:)`: the bytes as text in that encoding, or null where they are not valid in it. */
    fun decode(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }
}

/** Foundation's `.whitespaces`: tab and the space separators, not line ends. */
private fun trimSpaces(text: String): String = text.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }

private fun isKotlinWhitespace(codePoint: Int): Boolean = Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)

/** Foundation's `.controlCharacters`: the general categories Cc and Cf. */
private fun isControl(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
}

private fun trimCodePoints(text: String, trimmed: (Int) -> Boolean): String {
    var start = 0
    var end = text.length
    while (start < end && trimmed(text.codePointAt(start))) start += Character.charCount(text.codePointAt(start))
    while (end > start && trimmed(text.codePointBefore(end))) end -= Character.charCount(text.codePointBefore(end))
    return text.substring(start, end)
}


/**
 * JSON read the way Foundation's JSONDecoder reads it into the Swift's Decodable types. The
 * document is scanned as swift-foundation's JSONScanner scans it: only its shape is checked
 * there (a trailing comma is allowed, a bare word is not), and a string or a number is checked
 * when it is read. A string that cannot be read is kept as [invalid], a number as its text. A
 * key that is missing or null is nil where the Swift's property is optional, and a value of the
 * wrong type fails the whole reply with [Mismatch]. The values are kotlinx JsonElements.
 */
internal object ReplyJSON {
    /** The reply is not JSON, or not the shape the Swift's type has. */
    class Mismatch : SerializationException("The reply is not the JSON that was expected.")

    private class Malformed : Exception()

    /**
     * Stands for a string JSONDecoder could not read: bytes that are not UTF-8, a control
     * character, an unknown escape or half a surrogate pair. Reading it as a string fails; as a
     * key it makes its object fail. A non-character, so no real text is taken for it.
     */
    val invalid: String = Char(0xFDD0).toString()

    /**
     * The reply's top value, or null when it is not JSON. The encoding is found as JSONDecoder
     * finds it: a byte order mark, or where the zero bytes fall in the first four (RFC 4627).
     */
    fun parse(data: ByteArray): JsonElement? {
        fun byte(i: Int): Int? = if (i < data.size) data[i].toInt() and 0xFF else null
        val b0 = byte(0)
        val b1 = byte(1)
        val b2 = byte(2)
        val b3 = byte(3)
        val (charset, bom) = when {
            b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF -> Charset.forName("UTF-32BE") to 4
            // As JSONDecoder has it.
            b0 == 0xFE && b1 == 0xFF && b2 == 0 && b3 == 0 -> Charset.forName("UTF-32LE") to 4
            b0 == 0xFE && b1 == 0xFF -> Charsets.UTF_16BE to 2
            b0 == 0xFF && b1 == 0xFE -> Charsets.UTF_16LE to 2
            b0 == 0xEF && b1 == 0xBB && b2 == 0xBF -> Charsets.UTF_8 to 3
            b0 == 0 && b1 == 0 && b2 == 0 && b3 != null && b3 != 0 -> Charset.forName("UTF-32BE") to 0
            b0 == 0 && b1 != null && b1 != 0 && b2 == 0 && b3 != null && b3 != 0 -> Charsets.UTF_16BE to 0
            b0 != null && b0 != 0 && b1 == 0 && b2 == 0 && b3 == 0 -> Charset.forName("UTF-32LE") to 0
            b0 != null && b0 != 0 && b1 == 0 && b2 != null && b2 != 0 && b3 == 0 -> Charsets.UTF_16LE to 0
            data.size == 2 && b0 == 0 && b1 != 0 -> Charsets.UTF_16BE to 0
            data.size == 2 && b0 != 0 && b1 == 0 -> Charsets.UTF_16LE to 0
            else -> Charsets.UTF_8 to 0
        }
        val text = data.copyOfRange(minOf(bom, data.size), data.size)
        val bytes = if (charset == Charsets.UTF_8) text else SwiftText.decode(text, charset)?.toByteArray(Charsets.UTF_8) ?: return null
        return try {
            Scanner(bytes).document()
        } catch (e: Malformed) {
            null
        }
    }

    /** A string the Swift decodes. */
    fun checked(text: String): String = if (text == invalid) throw Mismatch() else text

    private class Scanner(private val bytes: ByteArray) {
        private var at = 0
        private var depth = 0

        private fun isSpace(b: Byte) = b == ' '.code.toByte() || b == '\t'.code.toByte() || b == '\r'.code.toByte() || b == '\n'.code.toByte()

        /** The next byte that is not a space, or a failure at the end. */
        private fun next(): Int {
            while (at < bytes.size && isSpace(bytes[at])) at++
            if (at >= bytes.size) throw Malformed()
            return bytes[at].toInt() and 0xFF
        }

        fun document(): JsonElement {
            val value = value()
            while (at < bytes.size && isSpace(bytes[at])) at++
            if (at != bytes.size) throw Malformed()
            return value
        }

        private fun value(): JsonElement = when (val c = next().toChar()) {
            '"' -> JsonPrimitive(string())
            '{' -> obj()
            '[' -> array()
            't' -> word("true", JsonPrimitive(true))
            'f' -> word("false", JsonPrimitive(false))
            'n' -> word("null", JsonNull)
            else -> if (c == '-' || c in '0'..'9') number() else throw Malformed()
        }

        private fun word(text: String, value: JsonElement): JsonElement {
            if (at + text.length > bytes.size) throw Malformed()
            for (k in text.indices) if (bytes[at + k] != text[k].code.toByte()) throw Malformed()
            at += text.length
            return value
        }

        @OptIn(ExperimentalSerializationApi::class)
        private fun number(): JsonElement {
            val start = at
            at++
            while (at < bytes.size) {
                val c = bytes[at].toInt().toChar()
                if (c in '0'..'9' || c == '.' || c == '+' || c == '-' || c == 'e' || c == 'E') at++ else break
            }
            return JsonUnquotedLiteral(String(bytes, start, at - start, Charsets.US_ASCII))
        }

        private fun array(): JsonElement {
            if (depth >= 512) throw Malformed()
            depth++
            at++
            val items = mutableListOf<JsonElement>()
            if (next() == ']'.code) {
                at++
            } else {
                while (true) {
                    items += value()
                    when (next()) {
                        ']'.code -> { at++; break }
                        ','.code -> {
                            at++
                            // JSONDecoder takes a trailing comma.
                            if (next() == ']'.code) { at++; break }
                        }
                        else -> throw Malformed()
                    }
                }
            }
            depth--
            return JsonArray(items)
        }

        private fun obj(): JsonElement {
            if (depth >= 512) throw Malformed()
            depth++
            at++
            val members = LinkedHashMap<String, JsonElement>()
            if (next() == '}'.code) {
                at++
            } else {
                while (true) {
                    if (next() != '"'.code) throw Malformed()
                    val key = string()
                    if (next() != ':'.code) throw Malformed()
                    at++
                    val value = value()
                    // The first of two equal keys is the one read.
                    if (key !in members) members[key] = value
                    when (next()) {
                        '}'.code -> { at++; break }
                        ','.code -> {
                            at++
                            if (next() == '}'.code) { at++; break }
                        }
                        else -> throw Malformed()
                    }
                }
            }
            depth--
            return JsonObject(members)
        }

        /** Finds the string's end as the scanner does, then reads it, or gives [invalid]. */
        private fun string(): String {
            at++
            val start = at
            while (true) {
                if (at >= bytes.size) throw Malformed()
                when (bytes[at]) {
                    '"'.code.toByte() -> break
                    '\\'.code.toByte() -> {
                        at++
                        if (at >= bytes.size) throw Malformed()
                        if (bytes[at] == 'u'.code.toByte()) {
                            if (at + 4 >= bytes.size) throw Malformed()
                            for (k in 1..4) if (bytes[at + k] == '"'.code.toByte()) throw Malformed()
                            at += 4
                        }
                        at++
                    }
                    else -> at++
                }
            }
            val end = at
            at++
            return read(start, end) ?: invalid
        }

        private fun hex(from: Int, end: Int): Int? {
            if (from + 4 > end) return null
            var value = 0
            for (k in 0 until 4) {
                val digit = Character.digit(bytes[from + k].toInt().toChar(), 16)
                if (digit < 0 || bytes[from + k] < 0) return null
                value = value * 16 + digit
            }
            return value
        }

        private fun read(start: Int, end: Int): String? {
            val out = StringBuilder()
            var chunk = start
            var i = start
            while (i < end) {
                val b = bytes[i].toInt() and 0xFF
                if (b == '\\'.code) {
                    out.append(SwiftText.decode(bytes.copyOfRange(chunk, i), Charsets.UTF_8) ?: return null)
                    i++
                    when (bytes[i].toInt().toChar()) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append(Char(8))
                        'f' -> out.append(Char(12))
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            val unit = hex(i + 1, end) ?: return null
                            i += 4
                            if (unit in 0xD800..0xDBFF) {
                                if (i + 2 >= end || bytes[i + 1] != '\\'.code.toByte() || bytes[i + 2] != 'u'.code.toByte()) return null
                                val trail = hex(i + 3, end) ?: return null
                                if (trail !in 0xDC00..0xDFFF) return null
                                out.append(unit.toChar()).append(trail.toChar())
                                i += 6
                            } else {
                                if (unit in 0xDC00..0xDFFF) return null
                                out.append(unit.toChar())
                            }
                        }
                        else -> return null
                    }
                    i++
                    chunk = i
                } else {
                    // A control character must be escaped.
                    if (b < 0x20) return null
                    i++
                }
            }
            out.append(SwiftText.decode(bytes.copyOfRange(chunk, end), Charsets.UTF_8) ?: return null)
            return out.toString()
        }
    }

    /** JSONScanner's check before a number is read: no leading zero, a digit after "-" and before "e", and a digit last. */
    private fun valid(number: String): Boolean {
        if (number.isEmpty()) return false
        var first = 0
        if (number[0] == '-') {
            if (number.length < 2 || number[1] !in '0'..'9') return false
            first = 1
        }
        if (number[first] == '0' && first + 1 < number.length && number[first + 1] !in ".eE") return false
        val exponent = number.indexOfFirst { it == 'e' || it == 'E' }
        if (exponent >= 0 && (exponent <= first || number[exponent - 1] !in '0'..'9')) return false
        return number.last() in '0'..'9'
    }

    private val plainInteger = Regex("-?[0-9]+")

    /** `strtod` over the whole text, or null where it stops short. */
    private fun strtod(number: String): Double? = number.toDoubleOrNull()

    /** A JSON number read as JSONDecoder reads one into an Int64 (and Swift's Int), or null where that fails. */
    fun integral(number: String): Long? {
        if (!valid(number)) return null
        if (plainInteger.matches(number)) number.toLongOrNull()?.let { return it }
        val double = strtod(number) ?: return null
        if (kotlin.math.abs(double) < 9007199254740992.0) return if (double == kotlin.math.floor(double)) double.toLong() else null
        // Past 2^53 the text itself decides, as Decimal does.
        return try {
            BigDecimal(number).stripTrailingZeros().takeIf { it.scale() <= 0 }?.longValueExact()
        } catch (e: NumberFormatException) {
            null
        } catch (e: ArithmeticException) {
            null
        }
    }

    // The Swift's Decodable shapes, read inside `with(ReplyJSON)`. A required key that is missing,
    // or a value of the wrong type, throws Mismatch.

    fun JsonElement?.asObject(): JsonObject {
        val value = this as? JsonObject ?: throw Mismatch()
        // An object whose keys cannot all be read cannot be read.
        if (value.containsKey(invalid)) throw Mismatch()
        return value
    }

    fun JsonObject.required(key: String): JsonElement = this[key] ?: throw Mismatch()

    fun JsonObject.requiredObject(key: String): JsonObject = required(key).asObject()

    fun JsonObject.requiredString(key: String): String {
        val value = this[key]
        return if (value is JsonPrimitive && value !is JsonNull && value.isString) checked(value.content) else throw Mismatch()
    }

    fun JsonObject.requiredArray(key: String): JsonArray = this[key] as? JsonArray ?: throw Mismatch()

    fun JsonObject.optionalString(key: String): String? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonPrimitive -> if (value.isString) checked(value.content) else throw Mismatch()
        else -> throw Mismatch()
    }

    fun JsonObject.optionalInt(key: String): Long? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonPrimitive -> if (value.isString || value.content == "true" || value.content == "false") throw Mismatch() else integral(value.content) ?: throw Mismatch()
        else -> throw Mismatch()
    }

    fun JsonObject.optionalBoolean(key: String): Boolean? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonPrimitive -> when {
            value.isString -> throw Mismatch()
            value.content == "true" -> true
            value.content == "false" -> false
            else -> throw Mismatch()
        }
        else -> throw Mismatch()
    }

    fun JsonObject.optionalObject(key: String): JsonObject? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonObject -> value.asObject()
        else -> throw Mismatch()
    }

    fun JsonObject.optionalArray(key: String): JsonArray? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonArray -> value
        else -> throw Mismatch()
    }

    fun JsonObject.optionalDouble(key: String): Double? = when (val value = this[key]) {
        null, is JsonNull -> null
        is JsonPrimitive -> if (value.isString || value.content == "true" || value.content == "false") throw Mismatch() else double(value.content) ?: throw Mismatch()
        else -> throw Mismatch()
    }

    /** A list of texts and nothing else, as `[String]?` is read. */
    fun JsonObject.optionalStrings(key: String): List<String>? = optionalArray(key)?.map { value ->
        if (value is JsonPrimitive && value !is JsonNull && value.isString) checked(value.content) else throw Mismatch()
    }

    /** A JSON number read as JSONDecoder reads one into a Double: never infinite, and not a non-zero rounded to zero. */
    fun double(number: String): Double? {
        if (!valid(number)) return null
        val double = strtod(number) ?: return null
        if (!double.isFinite()) return null
        if (double == 0.0 && number.takeWhile { it != 'e' && it != 'E' }.any { it in '1'..'9' }) return null
        return double
    }
}

/**
 * Swift's `Loose`: text as it is, a whole number as its digits, any other number cut to a whole
 * one, anything else empty. A number past what a count can hold, Int64's range, is no count: empty.
 */
private fun loose(value: JsonElement): String = when (value) {
    is JsonNull -> ""
    is JsonPrimitive -> when {
        value.isString -> if (value.content == ReplyJSON.invalid) "" else value.content
        value.content == "true" || value.content == "false" -> ""
        else -> ReplyJSON.integral(value.content)?.toString()
            ?: ReplyJSON.double(value.content)?.takeIf { it >= -9223372036854775808.0 && it < 9223372036854775808.0 }?.toLong()?.toString() ?: ""
    }
    else -> ""
}

/** A `Loose` the Swift's type requires: a missing key fails the reply. */
private fun JsonObject.requiredLoose(key: String): String = loose(with(ReplyJSON) { required(key) })

/** A `Loose?`: nil when missing or null. */
private fun JsonObject.optionalLoose(key: String): String? = when (val value = this[key]) {
    null, is JsonNull -> null
    else -> loose(value)
}

/**
 * A web address taken apart as Foundation's URL parser takes one apart (RFC 3986, as
 * swift-foundation does it on macOS 15 and iOS 18 and later). Each part is kept as it stands in
 * the address, percent-encoded. Characters that are not allowed are percent-encoded, a host
 * name outside ASCII is IDNA-encoded, and an address that cannot be mended is refused, as
 * `URL(string:)` and `URLComponents(string:)` do.
 */
internal class WebAddress private constructor(
    /** The whole address, as `absoluteString` gives it. */
    val text: String,
    val scheme: String?,
    val user: String?,
    val password: String?,
    /** As it stands in the address: percent- or IDNA-encoded. Null without an authority. */
    val host: String?,
    /** What follows the host's colon, as written. */
    val port: String?,
    val path: String,
    val query: String?,
    val fragment: String?,
    val isIPLiteral: Boolean,
    /** The host had to be encoded while the address was read. */
    private val encodedHost: Boolean,
) {
    val hasAuthority: Boolean get() = host != null

    /** `URL.host`: percent-decoded, without an IP literal's brackets. */
    val urlHost: String?
        get() {
            val encoded = host ?: return null
            if (encoded.isEmpty() && user == null && password == null && port == null) return null
            val requested = (if (encodedHost && !encoded.contains('%')) encoded else percentDecode(encoded, keepNul = true)) ?: return null
            return if (isIPLiteral) requested.substring(1, requested.length - 1) else requested
        }

    /** `URL.path`: percent-decoded, trailing slashes dropped. */
    val urlPath: String
        get() {
            val decoded = percentDecode(path) ?: return ""
            if (decoded.isEmpty()) return decoded
            val end = decoded.indexOfLast { it != '/' }
            return if (end < 0) "/" else decoded.substring(0, end + 1)
        }

    /** `URL.pathExtension`. */
    val pathExtension: String get() = pathExtension(urlPath)

    private class Split {
        var scheme: String? = null
        var user: String? = null
        var password: String? = null
        var host: String? = null
        var port: String? = null
        var path = ""
        var query: String? = null
        var fragment: String? = null
        var isIPLiteral = false
    }

    private enum class Part { user, password, host, path, query, fragment }

    companion object {
        /** `URL(string:)`. */
        fun url(text: String): WebAddress? = if (text.isEmpty()) null else parse(text, allowEmptyScheme = true)

        /** `URLComponents(string:)`. */
        fun components(text: String): WebAddress? = parse(text, allowEmptyScheme = false)

        /**
         * `URL.appendingPathComponent`: the component percent-encoded for a path, slashes kept, joined
         * to the address's path with one slash. Null when the address is not one.
         */
        fun appendingPathComponent(address: String, component: String): String? {
            val base = url(address) ?: return null
            if (component.isEmpty() && base.path.isEmpty() && (base.host == null || authority(base).isEmpty())) return base.text
            val appended = percentEncode(component, pathMask)
            var current = base.path
            if (current.isEmpty() && !base.hasAuthority) {
                if (base.scheme != null) return rebuild(base, appended)
                current = "."
            }
            if (!current.endsWith("/") && !appended.startsWith("/")) current += "/"
            else if (current.endsWith("/") && appended.startsWith("/")) current = current.dropLast(1)
            return rebuild(base, current + appended)
        }

        private fun authority(base: WebAddress): String = buildString {
            base.user?.let { append(it) }
            base.password?.let { append(':').append(it) }
            if (base.user != null || base.password != null) append('@')
            append(base.host ?: "")
            base.port?.let { append(':').append(it) }
        }

        private fun rebuild(base: WebAddress, path: String): String = buildString {
            base.scheme?.let { append(it).append(':') }
            if (base.hasAuthority) append("//")
            append(authority(base))
            append(path)
            base.query?.let { append('?').append(it) }
            base.fragment?.let { append('#').append(it) }
        }

        private fun parse(text: String, allowEmptyScheme: Boolean): WebAddress? {
            val found = split(text, allowEmptyScheme) ?: return null
            val invalid = mutableSetOf<Part>()
            found.user?.let { if (!valid(it, userMask)) invalid += Part.user }
            found.password?.let { if (!valid(it, userMask)) invalid += Part.password }
            found.host?.let { if (!validHost(it, found.isIPLiteral)) invalid += Part.host }
            if (!valid(found.path, pathMask)) invalid += Part.path
            found.query?.let { if (!valid(it, queryMask)) invalid += Part.query }
            found.fragment?.let { if (!valid(it, queryMask)) invalid += Part.fragment }
            if (invalid.isEmpty()) return make(text, found, false)

            // One or more parts were invalid: encode them, and read the result again.
            val mended = StringBuilder()
            found.scheme?.let { mended.append(it).append(':') }
            if (found.host != null) mended.append("//")
            found.user?.let { user ->
                mended.append(if (Part.user in invalid) percentEncode(user, userMask) else user)
                found.password?.let { mended.append(':').append(if (Part.password in invalid) percentEncode(it, userMask) else it) }
                mended.append('@')
            }
            found.host?.let { host ->
                when {
                    Part.host !in invalid -> mended.append(host)
                    found.isIPLiteral || shouldPercentEncodeHost(host, found.scheme) -> {
                        val encoded = percentEncodeHost(host) ?: return null
                        if (found.isIPLiteral && !validHost(encoded, true)) return null
                        mended.append(encoded)
                    }
                    else -> mended.append(Idna.toAscii(host)?.takeIf { validHost(it, false) } ?: return null)
                }
            }
            // The port is written again from its number: "0443" becomes "443", and one past Int64 is dropped.
            found.port?.let(SwiftText::int64)?.let { mended.append(':').append(it) }
            mended.append(if (Part.path in invalid) percentEncodePath(found.path) else found.path)
            found.query?.let { mended.append('?').append(if (Part.query in invalid) percentEncode(it, queryMask) else it) }
            found.fragment?.let { mended.append('#').append(if (Part.fragment in invalid) percentEncode(it, queryMask) else it) }
            val again = split(mended.toString(), allowEmptyScheme) ?: return null
            return make(mended.toString(), again, Part.host in invalid)
        }

        private fun make(text: String, found: Split, encodedHost: Boolean) = WebAddress(
            text, found.scheme, found.user, found.password, found.host, found.port, found.path, found.query, found.fragment,
            found.isIPLiteral, encodedHost,
        )

        private fun split(text: String, allowEmptyScheme: Boolean): Split? {
            val found = Split()
            if (text.isEmpty()) return found
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == ':') {
                    // A scheme is at least one character, or this is a relative reference.
                    if (i != 0 || allowEmptyScheme) {
                        val scheme = text.substring(0, i)
                        found.scheme = scheme
                        i++
                        if (i == text.length) return if (validScheme(scheme, allowEmptyScheme)) found else null
                    }
                    break
                } else if (c == '/' || c == '?' || c == '#' || c == '[' || c == ']' || c == '@') {
                    i = 0
                    break
                }
                i++
            }
            found.scheme?.let { if (!validScheme(it, allowEmptyScheme)) return null }
            if (i == text.length) i = 0

            if (i + 1 < text.length && text[i] == '/' && text[i + 1] == '/') {
                i += 2
                val start = i
                while (i < text.length && text[i] != '/' && text[i] != '?' && text[i] != '#') i++
                if (start == i) {
                    found.host = ""
                } else {
                    if (!splitAuthority(text.substring(start, i), found, allowEmptyScheme)) return null
                    found.port?.let { port -> if (!port.all { it in '0'..'9' } && found.scheme != "addressbook") return null }
                }
            }

            val pathStart = i
            while (i < text.length && text[i] != '?' && text[i] != '#') i++
            found.path = text.substring(pathStart, i)
            if (i == text.length) return found
            if (text[i] == '?') {
                val pound = text.indexOf('#', i + 1)
                if (pound >= 0) {
                    found.query = text.substring(i + 1, pound)
                    found.fragment = text.substring(pound + 1)
                } else {
                    found.query = text.substring(i + 1)
                }
            } else {
                found.fragment = text.substring(i + 1)
            }
            return found
        }

        private fun splitAuthority(authority: String, found: Split, allowEmptyScheme: Boolean): Boolean {
            var hostStart = 0
            var hostEnd = authority.length
            // The last "@", as WHATWG and other RFC 3986 parsers take it.
            val at = authority.lastIndexOf('@')
            if (at >= 0) {
                val colon = authority.indexOf(':')
                if (colon in 0 until at) {
                    found.user = authority.substring(0, colon)
                    found.password = authority.substring(colon + 1, at)
                } else {
                    found.user = authority.substring(0, at)
                }
                hostStart = at + 1
            }
            val endBracket = if (hostStart < authority.length && authority[hostStart] == '[') authority.indexOf(']', hostStart) else -1
            if (endBracket >= 0) {
                found.isIPLiteral = true
                hostEnd = endBracket + 1
                if (hostEnd != authority.length) {
                    if (authority[hostEnd] != ':') return false
                    found.port = authority.substring(hostEnd + 1)
                }
            } else {
                val colon = authority.indexOf(':', hostStart)
                if (colon >= 0) {
                    hostEnd = colon
                    // An empty port is dropped, except where URL allows an empty scheme too.
                    if (colon + 1 != authority.length || allowEmptyScheme) found.port = authority.substring(colon + 1)
                }
            }
            found.host = authority.substring(hostStart, hostEnd)
            return true
        }

        private fun mask(vararg sets: String, without: String = ""): BooleanArray {
            val allowed = BooleanArray(128)
            for (set in sets) for (c in set) allowed[c.code] = true
            for (c in without) allowed[c.code] = false
            return allowed
        }

        private const val alphaDigit = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val unreserved = "$alphaDigit-._~"
        private const val subDelims = "!$&'()*+,;="
        private val schemeMask = mask(alphaDigit, "+-.")
        internal val userMask = mask(unreserved, subDelims)
        private val ipFutureMask = mask(unreserved, subDelims, ":")
        private val zoneMask = mask(unreserved)
        internal val pathMask = mask(unreserved, subDelims, ":@/")
        private val pathFirstSegmentMask = mask(unreserved, subDelims, "@/")
        internal val queryMask = mask(unreserved, subDelims, ":@/?")
        private val hexDigits = "0123456789ABCDEF"

        private fun validScheme(scheme: String, allowEmpty: Boolean): Boolean {
            if (scheme.isEmpty()) return allowEmpty
            return scheme[0] >= 'A' && valid(scheme, schemeMask, percent = false)
        }

        internal fun valid(text: String, allowed: BooleanArray, percent: Boolean = true): Boolean {
            var hexNeeded = 0
            for (c in text) {
                if (c.code >= 128) return false
                if (percent && c == '%') {
                    if (hexNeeded != 0) return false
                    hexNeeded = 2
                } else if (!allowed[c.code]) {
                    return false
                } else if (hexNeeded > 0) {
                    if (Character.digit(c, 16) < 0) return false
                    hexNeeded--
                }
            }
            return hexNeeded == 0
        }

        private fun looksLikeIPLiteral(host: String): Boolean = host.startsWith("[") && host.endsWith("]") && host.length >= 2

        internal fun validHost(host: String, knownIPLiteral: Boolean = false): Boolean {
            if (!knownIPLiteral && !looksLikeIPLiteral(host)) return valid(host, userMask)
            if (host.length < 2) return false
            val percent = host.indexOf('%')
            if (percent < 0) return valid(host.substring(1, host.length - 1), ipFutureMask, percent = false)
            // The zone id's "%" must itself be encoded, as "%25".
            if (percent + 2 >= host.length || host[percent + 1] != '2' || host[percent + 2] != '5') return false
            val zoneStart = minOf(percent + 3, host.length - 1)
            return valid(host.substring(1, percent), ipFutureMask, percent = false) && valid(host.substring(zoneStart, host.length - 1), zoneMask)
        }

        private val hostEncodingSchemes = setOf(
            "tel", "telemergencycall", "telprompt", "callto", "facetime", "facetime-prompt", "facetime-audio",
            "facetime-audio-prompt", "imap", "pop", "addressbook", "contact", "phasset", "http+unix", "https+unix",
            "ws+unix", "wss+unix",
        )

        internal fun shouldPercentEncodeHost(host: String, scheme: String?): Boolean =
            looksLikeIPLiteral(host) || (scheme != null && scheme.lowercase() in hostEncodingSchemes)

        internal fun percentEncodeHost(host: String): String? {
            if (host.isEmpty()) return ""
            if (!looksLikeIPLiteral(host)) return percentEncode(host, userMask)
            val percent = host.indexOf('%')
            if (percent < 0) return if (validHost(host, true)) host else null
            return host.substring(0, percent) + percentEncode(host.substring(percent, host.length - 1), zoneMask) + "]"
        }

        /** Every UTF-8 byte that is not allowed, "%" included, as %XX with upper-case hex. */
        internal fun percentEncode(text: String, allowed: BooleanArray): String {
            val out = StringBuilder()
            for (byte in text.toByteArray(Charsets.UTF_8)) {
                val b = byte.toInt() and 0xFF
                if (b < 128 && allowed[b]) out.append(b.toChar())
                else out.append('%').append(hexDigits[b shr 4]).append(hexDigits[b and 0xF])
            }
            return out.toString()
        }

        /** A path, with a colon encoded in its first segment when it does not start with a slash. */
        internal fun percentEncodePath(path: String): String {
            if (path.isEmpty()) return ""
            val slash = path.indexOf('/')
            if (slash < 0) return percentEncode(path, pathFirstSegmentMask)
            if (slash == 0) return percentEncode(path, pathMask)
            return percentEncode(path.substring(0, slash), pathFirstSegmentMask) + percentEncode(path.substring(slash), pathMask)
        }

        /**
         * Foundation's `removingPercentEncoding`: null when a "%" is not followed by two hex digits
         * or the bytes are not UTF-8. `keepNul` leaves "%00" as it is, as URL's host does.
         */
        fun percentDecode(text: String, keepNul: Boolean = false): String? {
            if (text.isEmpty()) return ""
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = ByteArrayOutputStream(bytes.size)
            var i = 0
            while (i < bytes.size) {
                val b = bytes[i]
                if (b == '%'.code.toByte()) {
                    if (i + 2 >= bytes.size) return null
                    val high = Character.digit(bytes[i + 1].toInt().toChar(), 16)
                    val low = Character.digit(bytes[i + 2].toInt().toChar(), 16)
                    if (high < 0 || low < 0 || bytes[i + 1] < 0 || bytes[i + 2] < 0) return null
                    val value = high * 16 + low
                    if (keepNul && value == 0) {
                        out.write('%'.code)
                        out.write('0'.code)
                        out.write(bytes[i + 2].toInt())
                    } else {
                        out.write(value)
                    }
                    i += 3
                } else {
                    out.write(b.toInt())
                    i++
                }
            }
            return SwiftText.decode(out.toByteArray(), Charsets.UTF_8)
        }

        // NSString's path functions, which swift-foundation's String path functions are.

        private val invalidExtensionScalars = setOf(
            ' '.code, '/'.code, 0x061C, 0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069,
        )

        /** `lastPathComponent`: trailing slashes are passed over; a path of slashes is "/". */
        fun lastPathComponent(path: String): String {
            if (path.toByteArray(Charsets.UTF_8).size <= 1) return path
            val lastSlash = path.lastIndexOf('/')
            if (lastSlash < 0) return path
            if (lastSlash != path.length - 1) return path.substring(lastSlash + 1)
            val lastNonSlash = path.substring(0, lastSlash).indexOfLast { it != '/' }
            if (lastNonSlash < 0) return "/"
            val previousSlash = path.lastIndexOf('/', lastNonSlash)
            if (previousSlash < 0) return path.substring(0, lastNonSlash + 1)
            return path.substring(previousSlash + 1, lastNonSlash + 1)
        }

        /** `pathExtension`: none for a hidden file's name, ".", "..", or an extension holding a space or a direction mark. */
        fun pathExtension(path: String): String {
            val component = lastPathComponent(path)
            if (component.endsWith(".")) return ""
            val lastDot = component.lastIndexOf('.')
            if (lastDot <= 0) return ""
            val fileName = component.substring(0, lastDot)
            if ((fileName.length == 1 || fileName.length == 2) && fileName.all { it == '.' }) return ""
            val extension = component.substring(lastDot + 1)
            if (extension.codePoints().anyMatch { it in invalidExtensionScalars }) return ""
            return extension
        }

        /** `deletingLastPathComponent`. */
        fun deletingLastPathComponent(path: String): String {
            val lastSlash = path.lastIndexOf('/')
            if (lastSlash < 0) return ""
            val lastNonSlash = path.substring(0, lastSlash).indexOfLast { it != '/' }
            if (lastNonSlash < 0) return "/"
            if (lastSlash != path.length - 1) return path.substring(0, lastNonSlash + 1)
            val previousSlash = path.lastIndexOf('/', lastNonSlash)
            if (previousSlash < 0) return ""
            val previousNonSlash = path.substring(0, previousSlash).indexOfLast { it != '/' }
            if (previousNonSlash < 0) return "/"
            return path.substring(0, previousNonSlash + 1)
        }
    }
}

/**
 * Foundation's URLComponents over a [WebAddress]: the parts the Swift reads and sets, and the
 * address they make. A private helper of whoever made it; not shared.
 */
internal class WebParts private constructor(private val parsed: WebAddress) {
    private var modified = false

    var scheme: String? = parsed.scheme
        private set

    private var userText: String? = parsed.user
    private var passwordText: String? = parsed.password
    private var hostText: String? = parsed.host
    private var hostIsPercentEncoded = parsed.host?.contains('%') == true
    private var hostIsInvalid = false
    private var portIsSet = false
    private var portValue: Long? = null
    private var queryText: String? = parsed.query
    private var fragmentText: String? = parsed.fragment

    var percentEncodedPath: String = parsed.path
        set(value) {
            modified = true
            field = value
        }

    private val encodedUser: String? get() = userText ?: if (passwordText != null) "" else null

    private val encodedHost: String? get() = hostText ?: if (port != null || encodedUser != null) "" else null

    var user: String?
        get() = encodedUser?.let { WebAddress.percentDecode(it) }
        set(value) {
            modified = true
            userText = value?.let { if (WebAddress.valid(it, WebAddress.userMask, percent = false)) it else WebAddress.percentEncode(it, WebAddress.userMask) }
        }

    var password: String?
        get() = passwordText?.let { WebAddress.percentDecode(it) }
        set(value) {
            modified = true
            passwordText = value?.let { if (WebAddress.valid(it, WebAddress.userMask, percent = false)) it else WebAddress.percentEncode(it, WebAddress.userMask) }
        }

    /** Percent-decoded, or IDNA-decoded where the host is IDNA-encoded. */
    val host: String?
        get() {
            val encoded = encodedHost ?: return null
            if (encoded.isEmpty()) return ""
            return if (hostIsPercentEncoded) WebAddress.percentDecode(encoded, keepNul = true) else Idna.toUnicode(encoded)
        }

    private fun setHost(value: String?) {
        modified = true
        hostIsPercentEncoded = false
        hostIsInvalid = false
        if (value == null) {
            hostText = null
            return
        }
        if (WebAddress.validHost(value)) {
            hostText = value
            hostIsPercentEncoded = value.contains('%')
            return
        }
        if (WebAddress.shouldPercentEncodeHost(value, scheme)) {
            val encoded = WebAddress.percentEncodeHost(value)
            hostText = encoded
            if (encoded == null) hostIsInvalid = true else hostIsPercentEncoded = true
            return
        }
        val idna = Idna.toAscii(value)
        if (idna != null && WebAddress.validHost(idna)) {
            hostText = idna
            return
        }
        hostIsInvalid = true
        hostText = WebAddress.percentEncodeHost(value)
        hostIsPercentEncoded = true
    }

    /** Sets the scheme, and encodes the host again for it, as URLComponents does. */
    fun setScheme(value: String) {
        modified = true
        scheme = value
        if (encodedHost != null) setHost(host)
    }

    /** The port as a number; a port past Int64's range is none, but is written as it was. */
    var port: Long?
        get() = if (portIsSet) portValue else parsed.port?.let { SwiftText.int64(it) }
        set(value) {
            modified = true
            portIsSet = true
            portValue = value
        }

    var path: String
        get() = WebAddress.percentDecode(percentEncodedPath) ?: ""
        set(value) {
            percentEncodedPath = WebAddress.percentEncodePath(value)
        }

    var query: String?
        get() = queryText?.let { WebAddress.percentDecode(it) }
        set(value) {
            modified = true
            queryText = value?.let { if (WebAddress.valid(it, WebAddress.queryMask, percent = false)) it else WebAddress.percentEncode(it, WebAddress.queryMask) }
        }

    var percentEncodedQuery: String?
        get() = queryText
        set(value) {
            require(value == null || WebAddress.valid(value, WebAddress.queryMask)) { "Not a percent-encoded query: $value" }
            modified = true
            queryText = value
        }

    /** Sets `URLComponents.queryItems`: each name and value encoded as Web.kt's `queryString` does. */
    fun setQueryItems(items: List<Pair<String, String>>) {
        modified = true
        queryText = queryString(items)
    }

    var fragment: String?
        get() = fragmentText?.let { WebAddress.percentDecode(it) }
        set(value) {
            modified = true
            fragmentText = value?.let { if (WebAddress.valid(it, WebAddress.queryMask, percent = false)) it else WebAddress.percentEncode(it, WebAddress.queryMask) }
        }

    /** `URLComponents.url`'s `absoluteString`, or null where Foundation makes no address of the parts. */
    val url: String?
        get() {
            if (!modified) return parsed.text
            if (hostIsInvalid) return null
            val out = StringBuilder()
            scheme?.let { out.append(it).append(':') }
            val user = encodedUser
            val password = passwordText
            val host = encodedHost
            val port = port
            if (host != null || port != null || user != null || password != null) {
                if (percentEncodedPath.isNotEmpty() && !percentEncodedPath.startsWith("/")) return null
                out.append("//")
            } else if (percentEncodedPath.startsWith("//")) {
                return null
            }
            user?.let { out.append(it) }
            password?.let { out.append(':').append(it) }
            if (user != null || password != null) out.append('@')
            host?.let { out.append(it) }
            if (port != null) out.append(':').append(port) else if (!portIsSet && parsed.port != null) out.append(':').append(parsed.port)
            if (out.isEmpty()) out.append(pathWithoutColon(percentEncodedPath)) else out.append(percentEncodedPath)
            queryText?.let { out.append('?').append(it) }
            fragmentText?.let { out.append('#').append(it) }
            return out.toString()
        }

    /** A colon in the first segment of a path with nothing before it would read as a scheme, so it is encoded. */
    private fun pathWithoutColon(path: String): String {
        val first = path.indexOfFirst { it == ':' || it == '/' }
        if (first < 0 || path[first] != ':' || first == 0) return path
        val slash = path.indexOf('/').let { if (it < 0) path.length else it }
        return path.substring(0, slash).replace(":", "%3A") + path.substring(slash)
    }

    companion object {
        /** `URLComponents(string:)`. */
        fun of(text: String): WebParts? = WebAddress.components(text)?.let(::WebParts)
    }
}

/**
 * The IDNA (UTS #46, nontransitional) that Foundation applies to a host name outside ASCII,
 * as near as the JVM allows: mapped by NFKC and lower case, each label outside ASCII written as
 * Punycode. ICU's tables of disallowed characters and its bidi rule are not carried over.
 */
private object Idna {
    private const val base = 36
    private const val tMin = 1
    private const val tMax = 26
    private const val skew = 38
    private const val damp = 700
    private val ignored = setOf(0x00AD, 0x034F, 0x180B, 0x180C, 0x180D, 0x200B, 0x2060, 0xFEFF)

    /** Code points outside ASCII that UTS #46 disallows outright: controls, format characters, surrogates, private use, unassigned, non-characters, separators. */
    private fun hasDisallowed(text: String): Boolean = text.codePoints().anyMatch { cp ->
        val type = Character.getType(cp)
        cp >= 0x80 && cp != 0x200C && cp != 0x200D && (
            type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() ||
                type == Character.PRIVATE_USE.toInt() || type == Character.UNASSIGNED.toInt() ||
                type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt() ||
                type == Character.SPACE_SEPARATOR.toInt() || cp in 0xFDD0..0xFDEF || (cp and 0xFFFE) == 0xFFFE
            )
    }

    private fun map(text: String): String {
        val folded = StringBuilder()
        Normalizer.normalize(text, Normalizer.Form.NFKC).codePoints().forEach { cp ->
            when {
                cp in ignored || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF -> {}
                cp == 0x3002 || cp == 0xFF0E || cp == 0xFF61 -> folded.append('.')
                cp == 0x0130 -> folded.append("i\u0307")
                else -> folded.appendCodePoint(Character.toLowerCase(cp))
            }
        }
        return Normalizer.normalize(folded, Normalizer.Form.NFKC)
    }

    /** `uidna_nameToASCII`, or null where it reports any error. */
    fun toAscii(host: String): String? {
        val mapped = map(host)
        if (mapped.isEmpty() || mapped.contains('\u200C') || mapped.contains('\u200D') || hasDisallowed(mapped)) return null
        val labels = mapped.split('.')
        val out = mutableListOf<String>()
        for ((index, label) in labels.withIndex()) {
            if (label.isEmpty()) {
                if (index == labels.lastIndex && index > 0) {
                    out += ""
                    continue
                }
                return null
            }
            if (label.startsWith("-") || label.endsWith("-")) return null
            val ascii = label.all { it.code < 0x80 }
            if (ascii && label.startsWith("xn--")) {
                if (decodeLabel(label) == null) return null
                out += label
            } else {
                if (label.length >= 4 && label[2] == '-' && label[3] == '-') return null
                if (ascii) {
                    out += label
                } else {
                    val first = Character.getType(label.codePointAt(0))
                    if (first == Character.NON_SPACING_MARK.toInt() || first == Character.ENCLOSING_MARK.toInt() ||
                        first == Character.COMBINING_SPACING_MARK.toInt()
                    ) return null
                    out += "xn--" + (encode(label.codePoints().toArray()) ?: return null)
                }
            }
            if (out.last().length > 63) return null
        }
        val result = out.joinToString(".")
        if (result.length > (if (result.endsWith(".")) 254 else 253)) return null
        return result
    }

    /** `uidna_nameToUnicode` for an ASCII host, or null where an "xn--" label is not valid Punycode. */
    fun toUnicode(host: String): String? {
        val labels = host.split('.').map { label ->
            val lower = label.lowercase(Locale.ROOT)
            if (lower.startsWith("xn--")) decodeLabel(lower) ?: return null else lower
        }
        val out = labels.joinToString(".")
        // Foundation keeps the host as it was given when only the case of ASCII letters differs.
        val sameButCase = out.length == host.length && out.indices.all { out[it] == host[it] || (host[it].code < 128 && host[it].lowercaseChar() == out[it]) }
        return if (sameButCase) host else out
    }

    private fun decodeLabel(label: String): String? {
        val decoded = decode(label.substring(4).lowercase(Locale.ROOT)) ?: return null
        val text = String(decoded, 0, decoded.size)
        if (text.isEmpty() || text.all { it.code < 0x80 } || map(text) != text || hasDisallowed(text)) return null
        return text
    }

    private fun adapt(delta: Int, points: Int, first: Boolean): Int {
        var d = if (first) delta / damp else delta / 2
        d += d / points
        var k = 0
        while (d > ((base - tMin) * tMax) / 2) {
            d /= base - tMin
            k += base
        }
        return k + (base - tMin + 1) * d / (d + skew)
    }

    private fun digit(d: Int): Char = if (d < 26) 'a' + d else '0' + (d - 26)

    /** RFC 3492 Punycode, or null on overflow. */
    private fun encode(input: IntArray): String? {
        var n = 128
        var delta = 0
        var bias = 72
        val out = StringBuilder()
        for (c in input) if (c < 0x80) out.append(c.toChar())
        val basic = out.length
        var handled = basic
        if (basic > 0) out.append('-')
        while (handled < input.size) {
            val m = input.filter { it >= n }.minOrNull() ?: return null
            if (m - n > (Int.MAX_VALUE - delta) / (handled + 1)) return null
            delta += (m - n) * (handled + 1)
            n = m
            for (c in input) {
                if (c < n) {
                    delta++
                    if (delta == Int.MAX_VALUE) return null
                }
                if (c == n) {
                    var q = delta
                    var k = base
                    while (true) {
                        val t = if (k <= bias) tMin else if (k >= bias + tMax) tMax else k - bias
                        if (q < t) break
                        out.append(digit(t + (q - t) % (base - t)))
                        q = (q - t) / (base - t)
                        k += base
                    }
                    out.append(digit(q))
                    bias = adapt(delta, handled + 1, handled == basic)
                    delta = 0
                    handled++
                }
            }
            delta++
            n++
        }
        return out.toString()
    }

    /** RFC 3492 Punycode decoding, or null where the text is not Punycode. */
    private fun decode(input: String): IntArray? {
        var n = 128
        var i = 0
        var bias = 72
        val delimiter = input.lastIndexOf('-')
        val out = mutableListOf<Int>()
        if (delimiter > 0) {
            for (c in input.substring(0, delimiter)) {
                if (c.code >= 0x80) return null
                out += c.code
            }
        }
        var index = if (delimiter > 0) delimiter + 1 else 0
        while (index < input.length) {
            val old = i
            var w = 1
            var k = base
            while (true) {
                if (index >= input.length) return null
                val c = input[index++]
                val d = when (c) {
                    in '0'..'9' -> c - '0' + 26
                    in 'a'..'z' -> c - 'a'
                    in 'A'..'Z' -> c - 'A'
                    else -> return null
                }
                if (d > (Int.MAX_VALUE - i) / w) return null
                i += d * w
                val t = if (k <= bias) tMin else if (k >= bias + tMax) tMax else k - bias
                if (d < t) break
                if (w > Int.MAX_VALUE / (base - t)) return null
                w *= base - t
                k += base
            }
            val points = out.size + 1
            bias = adapt(i - old, points, old == 0)
            if (i / points > Int.MAX_VALUE - n) return null
            n += i / points
            i %= points
            if (n in 0xD800..0xDFFF || n > 0x10FFFF) return null
            out.add(i, n)
            i++
        }
        return out.toIntArray()
    }
}
