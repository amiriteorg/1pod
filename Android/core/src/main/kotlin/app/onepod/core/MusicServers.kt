package app.onepod.core

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Ported from Native/OnePodCore/Sources/OnePodCore/MusicServers.swift.
//
// Music servers that do not speak the Subsonic API: Jellyfin, and Plex. This file only builds
// requests and reads replies, and turns both into the artists, albums and songs of
// `Subsonic.kt`, so every page, the player and Keep on this phone work the same with all
// three. The app's music server code is the one place that sends anything.

/** Which kind of music server an account is on. */
@Serializable
enum class ServerKind(val title: String) { subsonic("Music server"), jellyfin("Jellyfin"), plex("Plex") }

/** One request, as the app sends it. */
class ServerRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is ServerRequest && url == other.url && method == other.method && headers == other.headers && body.contentEquals(other.body)

    override fun hashCode(): Int = listOf(url, method, headers, body.contentHashCode()).hashCode()
}

/** What the app asks a music server for, whatever kind it is. */
sealed interface ServerCall {
    data object Artists : ServerCall
    data class Artist(val id: String) : ServerCall

    /** One of the album lists: alphabeticalByName, newest, recent, frequent or random. */
    data class Albums(val list: String, val size: Int, val offset: Int) : ServerCall
    data class Album(val id: String) : ServerCall
    data object Playlists : ServerCall
    data class Playlist(val id: String) : ServerCall
    data object Stations : ServerCall
    data class Search(val term: String) : ServerCall

    /** The song was heard. */
    data class Played(val id: String) : ServerCall

    /** The key the server gave is handed back, where the server can take it. */
    data object SignOut : ServerCall
}

/** An address on a server with its query, a plus sign spelled out: some servers read it as a space. */
internal fun serverAddress(server: String, path: String, items: List<Pair<String, String>> = emptyList()): String? {
    val parts = WebParts.of(server) ?: return null
    parts.path = parts.path.trimEnd('/') + "/" + path
    if (items.isNotEmpty()) {
        parts.setQueryItems(items)
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replace("+", "%2B")
    }
    return parts.url
}

/** An id that is safe as a part of a path: letters, digits and dashes. Ids come from the server. */
internal fun plainID(id: String): Boolean = id.isNotEmpty() && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

/** A JSON body, its keys in order, as JSONSerialization's `.sortedKeys` writes them. */
internal fun jsonBody(vararg items: Pair<String, JsonPrimitive>): ByteArray = JsonObject(sortedMapOf(*items)).toString().toByteArray(Charsets.UTF_8)

/** The request for a call, or null when that kind of server has no such thing. */
fun serverRequest(account: ServerAccount, call: ServerCall): ServerRequest? = when (account.kind) {
    ServerKind.subsonic -> subsonicRequest(account, call)
    ServerKind.jellyfin -> jellyfinRequest(account, call)
    ServerKind.plex -> plexRequest(account, call)
}

private fun subsonicRequest(account: ServerAccount, call: ServerCall): ServerRequest? {
    val url = when (call) {
        ServerCall.Artists -> serverRequestURL(account, "getArtists")
        is ServerCall.Artist -> serverRequestURL(account, "getArtist", listOf("id" to call.id))
        is ServerCall.Albums -> serverRequestURL(account, "getAlbumList2", listOf("type" to call.list, "size" to call.size.toString(), "offset" to call.offset.toString()))
        is ServerCall.Album -> serverRequestURL(account, "getAlbum", listOf("id" to call.id))
        ServerCall.Playlists -> serverRequestURL(account, "getPlaylists")
        is ServerCall.Playlist -> serverRequestURL(account, "getPlaylist", listOf("id" to call.id))
        ServerCall.Stations -> serverRequestURL(account, "getInternetRadioStations")
        is ServerCall.Search -> serverRequestURL(account, "search3", listOf("query" to call.term, "artistCount" to "5", "albumCount" to "10", "songCount" to "40"))
        is ServerCall.Played -> serverRequestURL(account, "scrobble", listOf("id" to call.id, "submission" to "true"))
        // The token is worked out from the password on this device. There is nothing to hand back.
        ServerCall.SignOut -> null
    }
    return url?.let { ServerRequest(it) }
}

/** Reading a reply: what kind of server it came from, and the answer's status. */
fun readServerArtists(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerArtist>> = when (kind) {
    ServerKind.subsonic -> parseServerArtists(data)
    ServerKind.jellyfin -> jellyfinItems(data, status).map { items -> items.mapNotNull { it.artist } }
    ServerKind.plex -> plexItems(data, status).map { items -> items.mapNotNull { it.artist } }
}

/** An artist's albums, oldest first where the server knows the year. */
fun readServerArtist(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerAlbum>> {
    if (kind == ServerKind.subsonic) return parseServerArtist(data)
    return readServerAlbums(kind, data, status).map { albums -> albums.sortedBy { it.year ?: Int.MAX_VALUE } }
}

fun readServerAlbums(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerAlbum>> = when (kind) {
    ServerKind.subsonic -> parseServerAlbums(data)
    ServerKind.jellyfin -> jellyfinItems(data, status).map { items -> items.mapNotNull { it.album }.distinctBy { it.id } }
    ServerKind.plex -> plexItems(data, status).map { items -> items.mapNotNull { it.album }.distinctBy { it.id } }
}

/** An album's songs in disc and track order, each once. */
fun readServerAlbum(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerSong>> {
    if (kind == ServerKind.subsonic) return parseServerAlbum(data)
    return readServerPlaylist(kind, data, status).map { songs -> distinctAlbumSongs(songs).sortedWith(compareBy({ it.disc }, { it.track })) }
}

fun readServerPlaylists(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerPlaylist>> = when (kind) {
    ServerKind.subsonic -> parseServerPlaylists(data)
    ServerKind.jellyfin -> jellyfinItems(data, status).map { items -> items.mapNotNull { it.playlist } }
    ServerKind.plex -> plexItems(data, status).map { items -> items.mapNotNull { it.playlist } }
}

/** A playlist's songs, in the order the playlist keeps them. */
fun readServerPlaylist(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<List<ServerSong>> = when (kind) {
    ServerKind.subsonic -> parseServerPlaylist(data)
    ServerKind.jellyfin -> jellyfinItems(data, status).map { items -> items.mapNotNull { it.song } }
    ServerKind.plex -> plexItems(data, status).map { items -> items.mapNotNull { it.song } }
}

fun readServerSearch(kind: ServerKind, data: ByteArray, status: Int = 200): ServerResult<ServerFinds> = when (kind) {
    ServerKind.subsonic -> parseServerSearch(data)
    ServerKind.jellyfin -> jellyfinItems(data, status).map { found ->
        ServerFinds(
            artists = found.mapNotNull { it.artist }.take(5),
            albums = found.filter { it.type == "MusicAlbum" }.mapNotNull { it.album }.take(10),
            songs = distinctAlbumSongs(found.mapNotNull { it.song }.take(40)),
        )
    }
    ServerKind.plex -> plexItems(data, status).map { found ->
        ServerFinds(
            artists = found.mapNotNull { it.artist }.take(5),
            albums = found.mapNotNull { it.album }.take(10),
            songs = distinctAlbumSongs(found.mapNotNull { it.song }.take(40)),
        )
    }
}

/** What an answer's status says went wrong, for the servers that say it that way. */
private fun statusFailure(status: Int): ServerFailure? = when (status) {
    in 200..299 -> null
    401 -> ServerFailure.NotAllowed("Sign in again.")
    403 -> ServerFailure.NotAllowed("")
    404 -> ServerFailure.NotFound
    else -> ServerFailure.Other("The server answered with $status.")
}

/** Reads a reply. Null when it is not of the shape `read` expects. */
internal fun <T> replyOrNull(data: ByteArray, read: ReplyJSON.(JsonElement?) -> T): T? = try {
    ReplyJSON.read(ReplyJSON.parse(data))
} catch (e: ReplyJSON.Mismatch) {
    null
}

private fun trimmed(text: String?, or: String): String = trimmingWhitespacesAndNewlines(text ?: "").ifEmpty { or }

/** A count from a server, which can be any whole number. */
private fun count(value: Long?, or: Int = 0): Int = value?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt() ?: or

// MARK: Jellyfin

/**
 * The header Jellyfin wants with every request: which app and device is asking, and the key it
 * gave at sign-in. The device's id is made up for this account, and says nothing about the phone.
 */
fun jellyfinAuthorization(device: String, token: String? = null): String =
    "MediaBrowser Client=\"1Pod\", Device=\"1Pod\", DeviceId=\"$device\", Version=\"1\"" + (token?.let { ", Token=\"$it\"" } ?: "")

/** Asks an address whether it is a Jellyfin server. It answers without being signed in to. */
fun jellyfinCheckURL(server: String): String? = serverAddress(server, "System/Info/Public")

fun isJellyfin(data: ByteArray, status: Int): Boolean {
    if (status != 200) return false
    val (product, id) = replyOrNull(data) { reply -> reply.asObject().let { Pair(it.optionalString("ProductName"), it.optionalString("Id")) } } ?: return false
    return !id.isNullOrEmpty() && product?.contains("jellyfin", ignoreCase = true) == true
}

fun jellyfinSignInRequest(server: String, user: String, password: String, device: String): ServerRequest? {
    val name = trimmingWhitespacesAndNewlines(user)
    if (name.isEmpty()) return null
    return ServerRequest(
        url = serverAddress(server, "Users/AuthenticateByName") ?: return null,
        method = "POST",
        headers = mapOf("Authorization" to jellyfinAuthorization(device), "Content-Type" to "application/json", "Accept" to "application/json"),
        body = jsonBody("Username" to JsonPrimitive(name), "Pw" to JsonPrimitive(password)),
    )
}

/** The account from Jellyfin's answer. The password was sent to it once and is not in it. */
fun parseJellyfinSignIn(data: ByteArray, status: Int, server: String, device: String): ServerResult<ServerAccount> {
    if (status == 401 || status == 400) return ServerResult.Failure(ServerFailure.WrongPassword)
    statusFailure(status)?.let { return ServerResult.Failure(it) }
    val account = replyOrNull(data) { reply ->
        val answer = reply.asObject()
        val user = answer.requiredObject("User")
        ServerAccount(
            server = server, user = user.optionalString("Name") ?: "", token = answer.requiredString("AccessToken"), salt = "",
            kind = ServerKind.jellyfin, userID = user.requiredString("Id"), device = device,
        )
    }
    if (account == null || !plainID(account.userID ?: "") || !plainID(account.token)) return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    return ServerResult.Success(account)
}

private fun jellyfinRequest(account: ServerAccount, call: ServerCall): ServerRequest? {
    val user = account.userID ?: return null
    val headers = mapOf("Authorization" to jellyfinAuthorization(account.device ?: "1pod", account.token), "Accept" to "application/json")
    fun get(path: String, items: List<Pair<String, String>>, method: String = "GET"): ServerRequest? =
        serverAddress(account.server, path, items)?.let { ServerRequest(it, method, headers) }
    val songs = listOf("fields" to "MediaSources,Genres", "enableTotalRecordCount" to "false")
    return when (call) {
        ServerCall.Artists ->
            get("Artists/AlbumArtists", listOf("userId" to user, "sortBy" to "SortName", "limit" to "5000", "enableTotalRecordCount" to "false"))
        is ServerCall.Artist -> if (!plainID(call.id)) null else get(
            "Items",
            listOf("userId" to user, "includeItemTypes" to "MusicAlbum", "recursive" to "true", "albumArtistIds" to call.id, "sortBy" to "ProductionYear,SortName", "limit" to "500"),
        )
        is ServerCall.Albums -> when (call.list) {
            // Jellyfin notes plays by song, so the albums are those of the songs heard last or most.
            "recent", "frequent" -> get(
                "Items",
                listOf(
                    "userId" to user, "includeItemTypes" to "Audio", "recursive" to "true", "filters" to "IsPlayed",
                    "sortBy" to (if (call.list == "recent") "DatePlayed" else "PlayCount"), "sortOrder" to "Descending", "limit" to "300",
                ),
            )
            else -> {
                val sort = when (call.list) {
                    "newest" -> listOf("sortBy" to "DateCreated", "sortOrder" to "Descending")
                    "random" -> listOf("sortBy" to "Random")
                    else -> listOf("sortBy" to "SortName")
                }
                get("Items", listOf("userId" to user, "includeItemTypes" to "MusicAlbum", "recursive" to "true") + sort + listOf("startIndex" to call.offset.toString(), "limit" to call.size.toString()))
            }
        }
        is ServerCall.Album -> if (!plainID(call.id)) null else get(
            "Items",
            listOf("userId" to user, "parentId" to call.id, "includeItemTypes" to "Audio", "recursive" to "true", "sortBy" to "ParentIndexNumber,IndexNumber,SortName") + songs,
        )
        ServerCall.Playlists ->
            get("Items", listOf("userId" to user, "includeItemTypes" to "Playlist", "recursive" to "true", "sortBy" to "SortName", "fields" to "ChildCount", "limit" to "500"))
        is ServerCall.Playlist -> if (!plainID(call.id)) null else get("Playlists/${call.id}/Items", listOf("userId" to user) + songs)
        ServerCall.Stations -> null
        is ServerCall.Search ->
            get("Items", listOf("userId" to user, "searchTerm" to call.term, "includeItemTypes" to "MusicArtist,MusicAlbum,Audio", "recursive" to "true", "limit" to "60") + songs)
        is ServerCall.Played -> if (!plainID(call.id)) null else get("UserPlayedItems/${call.id}", listOf("userId" to user), method = "POST")
        ServerCall.SignOut -> get("Sessions/Logout", emptyList(), method = "POST")
    }
}

private class JellyfinItem(
    id: String?,
    val name: String?,
    val type: String?,
    val mediaType: String?,
    val productionYear: Long?,
    val albumArtist: String?,
    val artists: List<String>?,
    val albumName: String?,
    albumId: String?,
    val albumPrimaryImageTag: String?,
    val primaryImage: String?,
    val indexNumber: Long?,
    val parentIndexNumber: Long?,
    val runTimeTicks: Long?,
    val container: String?,
    /** The container and size of each copy of the file. */
    val sources: List<Pair<String?, Long?>>?,
    val genres: List<String>?,
    val childCount: Long?,
) {
    val id: String? = id?.takeIf(::plainID)
    private val albumId: String? = albumId?.takeIf(::plainID)
    private val albumCover: String? = if (albumPrimaryImageTag != null) albumId else null
    private val ownCover: String? = if (primaryImage != null) id else null

    val artist: ServerArtist?
        get() {
            if (type != "MusicArtist" || id == null) return null
            return ServerArtist(id = id, name = trimmed(name, or = "Unknown artist"), albumCount = 0)
        }

    /** The album itself, or the album a song is on, for the lists made from songs. */
    val album: ServerAlbum?
        get() {
            val by = trimmed(albumArtist ?: artists?.firstOrNull(), or = "Unknown artist")
            if (type == "MusicAlbum" && id != null) {
                return ServerAlbum(
                    id = id, name = trimmed(name, or = "Untitled"), artist = by,
                    year = count(productionYear).takeIf { it > 0 }, songCount = count(childCount), cover = ownCover,
                )
            }
            if (type == "Audio" && albumId != null) {
                return ServerAlbum(id = albumId, name = trimmed(albumName, or = "Untitled"), artist = by, songCount = 0, cover = albumCover)
            }
            return null
        }

    val playlist: ServerPlaylist?
        get() {
            // One of films is not for here.
            if (type != "Playlist" || mediaType == "Video" || id == null) return null
            return ServerPlaylist(id = id, name = trimmed(name, or = "Untitled"), songCount = count(childCount))
        }

    val song: ServerSong?
        get() {
            if ((type != "Audio" && type != "AudioBook") || id == null) return null
            val source = sources?.firstOrNull()
            // Some containers are listed by all their names: "mov,mp4,m4a".
            val names = (source?.first ?: container ?: "").lowercase(Locale.ROOT).split(',').filter { it.isNotEmpty() }
            val suffix = names.firstOrNull { AudioFormat.fromExtension(it) != null } ?: if ("mp4" in names) "m4a" else names.firstOrNull() ?: ""
            return ServerSong(
                id = id,
                title = trimmed(name, or = "Untitled"),
                artist = trimmed(artists?.firstOrNull() ?: albumArtist, or = "Unknown artist"),
                album = trimmed(albumName, or = "Untitled"),
                albumArtist = trimmed(albumArtist, or = ""),
                track = maxOf(0, count(indexNumber)),
                disc = maxOf(1, count(parentIndexNumber, or = 1)),
                seconds = ((runTimeTicks ?: 0).coerceIn(0, 36_000_000_000_000) / 10_000_000).toInt(),
                suffix = suffix,
                byteLength = maxOf(0, source?.second ?: 0),
                cover = if (albumPrimaryImageTag != null) albumCover else ownCover,
                genre = genres?.firstOrNull()?.let(::cleanGenre),
            )
        }
}

private fun jellyfinItems(data: ByteArray, status: Int): ServerResult<List<JellyfinItem>> {
    statusFailure(status)?.let { return ServerResult.Failure(it) }
    val items = replyOrNull(data) { reply ->
        reply.asObject().requiredArray("Items").map { element ->
            val item = element.asObject()
            JellyfinItem(
                id = item.optionalString("Id"),
                name = item.optionalString("Name"),
                type = item.optionalString("Type"),
                mediaType = item.optionalString("MediaType"),
                productionYear = item.optionalInt("ProductionYear"),
                albumArtist = item.optionalString("AlbumArtist"),
                artists = item.optionalStrings("Artists"),
                albumName = item.optionalString("Album"),
                albumId = item.optionalString("AlbumId"),
                albumPrimaryImageTag = item.optionalString("AlbumPrimaryImageTag"),
                primaryImage = item.optionalObject("ImageTags")?.optionalString("Primary"),
                indexNumber = item.optionalInt("IndexNumber"),
                parentIndexNumber = item.optionalInt("ParentIndexNumber"),
                runTimeTicks = item.optionalInt("RunTimeTicks"),
                container = item.optionalString("Container"),
                sources = item.optionalArray("MediaSources")?.map { source -> source.asObject().let { Pair(it.optionalString("Container"), it.optionalInt("Size")) } },
                genres = item.optionalStrings("Genres"),
                childCount = item.optionalInt("ChildCount"),
            )
        }
    } ?: return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    return ServerResult.Success(items)
}

/** The song's own file. The player opens it by its address alone, so the key is in it. */
internal fun jellyfinSongURL(account: ServerAccount, song: ServerSong): String? {
    if (!plainID(song.id)) return null
    return serverAddress(account.server, "Audio/${song.id}/stream", listOf("static" to "true", "ApiKey" to account.token))
}

internal fun jellyfinCoverURL(account: ServerAccount, cover: String, size: Int): String? {
    if (!plainID(cover)) return null
    return serverAddress(account.server, "Items/$cover/Images/Primary", listOf("maxWidth" to size.toString(), "quality" to "90"))
}

// MARK: Plex

/**
 * Plex's own website and account service. Signing in goes through them, as Plex offers no other
 * way: the listener signs in on Plex's page, and the app is handed a key. After that the music
 * comes from the listener's own server.
 */
object PlexService {
    private const val api = "https://plex.tv/api/v2"

    internal fun headers(device: String, token: String? = null): Map<String, String> =
        mapOf("Accept" to "application/json", "X-Plex-Client-Identifier" to device, "X-Plex-Product" to "1Pod", "X-Plex-Device-Name" to "1Pod") +
            (token?.let { mapOf("X-Plex-Token" to it) } ?: emptyMap())

    /** Starts a sign-in. The answer names it. */
    fun start(device: String): ServerRequest? =
        serverAddress(api, "pins", listOf("strong" to "true"))?.let { ServerRequest(it, method = "POST", headers = headers(device)) }

    /** The page to sign in on, in the browser. */
    fun page(code: String, device: String): String? {
        if (!plainID(code)) return null
        return WebAddress.url("https://app.plex.tv/auth#?clientID=$device&code=$code&context%5Bdevice%5D%5Bproduct%5D=1Pod")?.text
    }

    /** Whether the listener has signed in yet. */
    fun check(pin: Long, device: String): ServerRequest? = serverAddress(api, "pins/$pin")?.let { ServerRequest(it, headers = headers(device)) }

    /** The servers the account can use. */
    fun servers(token: String, device: String): ServerRequest? =
        serverAddress(api, "resources", listOf("includeHttps" to "1", "includeRelay" to "1"))?.let { ServerRequest(it, headers = headers(device, token)) }
}

data class PlexPin(
    val id: Long,
    val code: String,
    /** Set once the listener has signed in. */
    val token: String? = null,
)

fun parsePlexPin(data: ByteArray): PlexPin? = replyOrNull(data) { reply ->
    val pin = reply.asObject()
    PlexPin(id = pin.optionalInt("id") ?: throw ReplyJSON.Mismatch(), code = pin.requiredString("code"), token = pin.optionalString("authToken")?.ifEmpty { null })
}

/** A Plex server the account can use, and the addresses it can be reached at. */
data class PlexServer(
    val id: String,
    val name: String,
    val token: String,
    /** All of them HTTPS: at home first, then from outside, then through Plex's relay. */
    val addresses: List<String>,
) {
    fun account(device: String): ServerAccount? {
        val first = addresses.firstOrNull() ?: return null
        return ServerAccount(server = first, user = name, token = token, salt = "", kind = ServerKind.plex, userID = id, device = device, addresses = addresses)
    }
}

fun parsePlexServers(data: ByteArray): List<PlexServer> {
    class Connection(val uri: String?, val rank: Int)
    class Reply(val name: String?, val provides: String?, val id: String?, val token: String?, val owned: Boolean, val connections: List<Connection>)
    val replies = replyOrNull(data) { reply ->
        (reply as? JsonArray ?: throw ReplyJSON.Mismatch()).map { element ->
            val entry = element.asObject()
            Reply(
                name = entry.optionalString("name"),
                provides = entry.optionalString("provides"),
                id = entry.optionalString("clientIdentifier"),
                token = entry.optionalString("accessToken"),
                owned = entry.optionalBoolean("owned") ?: false,
                connections = (entry.optionalArray("connections") ?: emptyList<JsonElement>()).map { connection ->
                    val way = connection.asObject()
                    val local = way.optionalBoolean("local") == true
                    Connection(uri = way.optionalString("uri"), rank = if (way.optionalBoolean("relay") == true) 2 else if (local) 0 else 1)
                },
            )
        }
    } ?: return emptyList()
    // The listener's own before those shared with them.
    return replies.sortedBy { if (it.owned) 0 else 1 }.mapNotNull { reply ->
        if ("server" !in (reply.provides ?: "").split(',') || reply.id == null || reply.token.isNullOrEmpty()) return@mapNotNull null
        val addresses = reply.connections.sortedBy { it.rank }.mapNotNull { it.uri?.let(WebAddress::url) }
            .filter { it.scheme?.lowercase(Locale.ROOT) == "https" && !it.urlHost.isNullOrEmpty() }.map { it.text }
        PlexServer(id = reply.id, name = trimmed(reply.name, or = "Plex"), token = reply.token, addresses = addresses)
    }
}

/** Asks an address whether the server that should be there answers. Plex answers this to anyone. */
fun plexIdentityURL(address: String): String? = serverAddress(address, "identity")

fun isPlexServer(data: ByteArray, status: Int, id: String): Boolean =
    status == 200 && replyOrNull(data) { it.asObject().requiredObject("MediaContainer").optionalString("machineIdentifier") } == id

private fun plexRequest(account: ServerAccount, call: ServerCall): ServerRequest? {
    val headers = PlexService.headers(account.device ?: "1pod", account.token)
    fun get(path: String, items: List<Pair<String, String>> = emptyList()): ServerRequest? =
        serverAddress(account.server, path, items)?.let { ServerRequest(it, headers = headers) }
    // Every music library on the server is read as one.
    return when (call) {
        ServerCall.Artists -> get("library/all", listOf("type" to "8", "sort" to "titleSort:asc"))
        is ServerCall.Artist -> if (plainID(call.id)) get("library/metadata/${call.id}/children") else null
        is ServerCall.Albums -> {
            val sort = when (call.list) {
                "newest" -> listOf("sort" to "addedAt:desc")
                "recent" -> listOf("sort" to "lastViewedAt:desc", "viewCount>" to "1")
                "frequent" -> listOf("sort" to "viewCount:desc", "viewCount>" to "1")
                "random" -> listOf("sort" to "random")
                else -> listOf("sort" to "titleSort:asc")
            }
            get("library/all", listOf("type" to "9") + sort + listOf("X-Plex-Container-Start" to call.offset.toString(), "X-Plex-Container-Size" to call.size.toString()))
        }
        is ServerCall.Album -> if (plainID(call.id)) get("library/metadata/${call.id}/children") else null
        ServerCall.Playlists -> get("playlists", listOf("playlistType" to "audio"))
        is ServerCall.Playlist -> if (plainID(call.id)) get("playlists/${call.id}/items") else null
        ServerCall.Stations -> null
        is ServerCall.Search -> get("hubs/search", listOf("query" to call.term, "limit" to "40", "includeCollections" to "0"))
        is ServerCall.Played -> if (plainID(call.id)) get(":/scrobble", listOf("identifier" to "com.plexapp.plugins.library", "key" to call.id)) else null
        // The key belongs to the server's owner list and is taken back on plex.tv.
        ServerCall.SignOut -> null
    }
}

private class PlexItem(
    ratingKey: String?,
    val type: String?,
    val title: String?,
    val parentTitle: String?,
    val grandparentTitle: String?,
    /** The artist of one song on an album of several. */
    val originalTitle: String?,
    val year: Long?,
    val leafCount: Long?,
    val index: Long?,
    val parentIndex: Long?,
    val duration: Long?,
    val thumb: String?,
    val parentThumb: String?,
    val playlistType: String?,
    val media: List<Version>?,
    val genres: List<String?>?,
) {
    class File(val key: String?, val size: Long?, val container: String?)
    class Version(val container: String?, val part: List<File>?)

    private val id: String? = ratingKey?.takeIf(::plainID)

    val artist: ServerArtist?
        get() {
            if (type != "artist" || id == null) return null
            return ServerArtist(id = id, name = trimmed(title, or = "Unknown artist"), albumCount = 0)
        }

    val album: ServerAlbum?
        get() {
            if (type != "album" || id == null) return null
            return ServerAlbum(
                id = id, name = trimmed(title, or = "Untitled"), artist = trimmed(parentTitle, or = "Unknown artist"),
                year = count(year).takeIf { it > 0 }, songCount = count(leafCount), cover = plexPath(thumb),
            )
        }

    val playlist: ServerPlaylist?
        get() {
            if (type != "playlist" || playlistType != "audio" || id == null) return null
            return ServerPlaylist(id = id, name = trimmed(title, or = "Untitled"), songCount = count(leafCount))
        }

    val song: ServerSong?
        get() {
            if (type != "track" || id == null) return null
            val version = media?.firstOrNull() ?: return null
            val part = version.part?.firstOrNull() ?: return null
            val file = plexPath(part.key) ?: return null
            val ending = NSPath.pathExtension(file).lowercase(Locale.ROOT)
            val container = (part.container ?: version.container ?: "").lowercase(Locale.ROOT)
            val albumArtist = trimmed(grandparentTitle, or = "")
            return ServerSong(
                id = id,
                title = trimmed(title, or = "Untitled"),
                artist = trimmed(originalTitle, or = albumArtist.ifEmpty { "Unknown artist" }),
                album = trimmed(parentTitle, or = "Untitled"),
                albumArtist = albumArtist,
                track = maxOf(0, count(index)),
                disc = maxOf(1, count(parentIndex, or = 1)),
                seconds = ((duration ?: 0).coerceIn(0, 3_600_000_000) / 1000).toInt(),
                suffix = if (AudioFormat.fromExtension(ending) != null) ending else if (container == "mp4") "m4a" else container,
                byteLength = maxOf(0, part.size ?: 0),
                cover = plexPath(parentThumb) ?: plexPath(thumb),
                genre = genres?.firstOrNull()?.let(::cleanGenre),
                file = file,
            )
        }
}

/**
 * A path on the server as Plex gives it. Anything that could name another host is refused: the
 * key goes with the request.
 */
private fun plexPath(text: String?): String? {
    if (text == null || !text.startsWith("/") || text.startsWith("//") || text.contains("..") || text.any { it in "\\?#" }) return null
    return text
}

private fun plexItems(data: ByteArray, status: Int): ServerResult<List<PlexItem>> {
    statusFailure(status)?.let { return ServerResult.Failure(it) }
    val items = replyOrNull(data) { reply ->
        val box = reply.asObject().requiredObject("MediaContainer")
        val lists = listOf(box) + (box.optionalArray("Hub")?.map { it.asObject() } ?: emptyList())
        lists.flatMap { it.optionalArray("Metadata") ?: emptyList<JsonElement>() }.map { plexItem(it.asObject()) }
    } ?: return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    return ServerResult.Success(items)
}

private fun plexItem(item: JsonObject): PlexItem = with(ReplyJSON) {
    PlexItem(
        ratingKey = item.optionalString("ratingKey"),
        type = item.optionalString("type"),
        title = item.optionalString("title"),
        parentTitle = item.optionalString("parentTitle"),
        grandparentTitle = item.optionalString("grandparentTitle"),
        originalTitle = item.optionalString("originalTitle"),
        year = item.optionalInt("year"),
        leafCount = item.optionalInt("leafCount"),
        index = item.optionalInt("index"),
        parentIndex = item.optionalInt("parentIndex"),
        duration = item.optionalInt("duration"),
        thumb = item.optionalString("thumb"),
        parentThumb = item.optionalString("parentThumb"),
        playlistType = item.optionalString("playlistType"),
        media = item.optionalArray("Media")?.map { element ->
            val version = element.asObject()
            PlexItem.Version(
                container = version.optionalString("container"),
                part = version.optionalArray("Part")?.map { part ->
                    part.asObject().let { PlexItem.File(key = it.optionalString("key"), size = it.optionalInt("size"), container = it.optionalString("container")) }
                },
            )
        },
        genres = item.optionalArray("Genre")?.map { it.asObject().optionalString("tag") },
    )
}

internal fun plexSongURL(account: ServerAccount, song: ServerSong): String? {
    val file = plexPath(song.file) ?: return null
    return serverAddress(account.server, file.drop(1), listOf("X-Plex-Token" to account.token))
}

internal fun plexCoverURL(account: ServerAccount, cover: String, size: Int): String? {
    val path = plexPath(cover) ?: return null
    return serverAddress(
        account.server,
        "photo/:/transcode",
        listOf("width" to size.toString(), "height" to size.toString(), "minSize" to "1", "url" to path, "X-Plex-Token" to account.token),
    )
}
