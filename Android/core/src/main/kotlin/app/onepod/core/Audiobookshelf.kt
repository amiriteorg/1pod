package app.onepod.core

import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// Ported from Native/OnePodCore/Sources/OnePodCore/Audiobookshelf.swift.
//
// The listener's own Audiobookshelf: a server for audiobooks and podcasts. A book is downloaded
// into the library and is from then on an audiobook like any other; its place is kept in step
// with the server's. This file builds requests and reads replies. The app's book server code is
// the one place that sends them, and it sends them to that one server.

/**
 * An account on the server. The password is not kept. The server gives a key that works for a
 * while, and a second one that fetches the next.
 */
@Serializable
data class ShelfAccount(
    val server: String,
    val user: String,
    val token: String,
    /** Null on servers older than 2.26, whose one key does not run out. */
    val refresh: String? = null,
)

/** Where the listener is on the server. */
@Serializable
data class ShelfPlace(
    val kind: Kind,
    /** The library or the book. */
    val id: String = "",
    val title: String,
) {
    @Serializable
    enum class Kind { root, books, shows, book }

    val key: String get() = kind.name + "/" + id

    companion object {
        val root = ShelfPlace(Kind.root, title = "Audiobookshelf")
    }
}

/** A book or a podcast in a library. */
data class ShelfItem(
    val id: String,
    val title: String,
    val author: String,
    val seconds: Int,
    val byteLength: Long,
    val hasCover: Boolean,
    /** The podcast's own feed. 1Pod opens it like any other show. */
    val feed: String? = null,
)

@Serializable
data class ShelfFile(
    /** The file's number on the server. */
    val id: String,
    val name: String,
    val title: String,
    val number: Int,
    val seconds: Double,
    val byteLength: Long,
)

/** A book with its files, in order. */
data class ShelfBook(val item: ShelfItem, val files: List<ShelfFile>)

/** Where the listener is in a book, counted over all of its files. */
data class ShelfProgress(val position: Double, val finished: Boolean, val updatedMillis: Long)

/** Reads a server address the way people type one. HTTPS only, as with every other server. */
fun shelfServerURL(typed: String): String? {
    val parts = WebParts.of(musicServerURL(typed) ?: return null) ?: return null
    // Pasted from the address bar of the server's own page.
    val pages = setOf("library", "item", "config", "account", "login")
    val kept = parts.path.split('/').filter { it.isNotEmpty() }.takeWhile { it.lowercase(Locale.ROOT) !in pages }
    parts.path = kept.joinToString("") { "/$it" }
    return parts.url
}

sealed interface ShelfCall {
    data object Libraries : ShelfCall
    data class Items(val library: String, val page: Int) : ShelfCall
    data class Book(val id: String) : ShelfCall
    data class Progress(val id: String) : ShelfCall
    data class Keep(val id: String, val progress: ShelfProgress, val duration: Double) : ShelfCall
    data object SignOut : ShelfCall
}

const val shelfPageSize = 200

fun shelfSignInRequest(server: String, user: String, password: String): ServerRequest? {
    val name = trimmingWhitespacesAndNewlines(user)
    if (name.isEmpty()) return null
    return ServerRequest(
        url = serverAddress(server, "login") ?: return null,
        method = "POST",
        headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json", "x-return-tokens" to "true"),
        body = jsonBody("username" to JsonPrimitive(name), "password" to JsonPrimitive(password)),
    )
}

/** Asks for the next key with the one kept for that. */
fun shelfRefreshRequest(account: ShelfAccount): ServerRequest? {
    val refresh = account.refresh ?: return null
    val url = serverAddress(account.server, "auth/refresh") ?: return null
    return ServerRequest(url, method = "POST", headers = mapOf("Accept" to "application/json", "x-refresh-token" to refresh))
}

/** The account in the answer to a sign-in or to a request for the next key. */
fun parseShelfSignIn(data: ByteArray, status: Int, server: String): ServerResult<ShelfAccount> {
    if (status == 401) return ServerResult.Failure(ServerFailure.WrongPassword)
    if (status == 429) return ServerResult.Failure(ServerFailure.Other("Too many tries. Wait some minutes and try again."))
    if (status != 200) return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    val account = replyOrNull(data) { reply ->
        val user = reply.asObject().requiredObject("user")
        val token = user.optionalString("token")
        ShelfAccount(server = server, user = user.optionalString("username") ?: "", token = user.optionalString("accessToken") ?: token ?: "", refresh = user.optionalString("refreshToken"))
    }
    if (account == null || account.token.isEmpty() || account.token.any { it > '\u007F' }) return ServerResult.Failure(ServerFailure.NotThisKindOfServer)
    return ServerResult.Success(account)
}

fun shelfRequest(account: ShelfAccount, call: ShelfCall): ServerRequest? {
    val own = mapOf("Authorization" to "Bearer " + account.token, "Accept" to "application/json")
    fun request(path: String, items: List<Pair<String, String>> = emptyList(), method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null): ServerRequest? =
        serverAddress(account.server, path, items)?.let { ServerRequest(it, method, own + headers, body) }
    return when (call) {
        ShelfCall.Libraries -> request("api/libraries")
        is ShelfCall.Items -> if (!plainID(call.library)) null else request(
            "api/libraries/${call.library}/items",
            listOf("limit" to shelfPageSize.toString(), "page" to call.page.toString(), "sort" to "media.metadata.title", "minified" to "1"),
        )
        is ShelfCall.Book -> if (plainID(call.id)) request("api/items/${call.id}", listOf("expanded" to "1")) else null
        is ShelfCall.Progress -> if (plainID(call.id)) request("api/me/progress/${call.id}") else null
        is ShelfCall.Keep -> {
            val (id, progress, duration) = call
            if (!plainID(id) || !(duration > 0) || !progress.position.isFinite()) return null
            val position = swiftMin(swiftMax(0.0, progress.position), duration)
            val body = jsonBody(
                "currentTime" to JsonPrimitive(position),
                "duration" to JsonPrimitive(duration),
                "progress" to JsonPrimitive(if (progress.finished) 1.0 else position / duration),
                "isFinished" to JsonPrimitive(progress.finished),
            )
            request("api/me/progress/$id", method = "PATCH", headers = mapOf("Content-Type" to "application/json"), body = body)
        }
        ShelfCall.SignOut -> request("logout", method = "POST", headers = account.refresh?.let { mapOf("x-refresh-token" to it) } ?: emptyMap())
    }
}

fun shelfFileURL(account: ShelfAccount, book: String, file: ShelfFile): String? {
    if (!plainID(book) || !plainID(file.id)) return null
    return serverAddress(account.server, "api/items/$book/file/${file.id}/download")
}

fun shelfCoverURL(account: ShelfAccount, item: String, size: Int = 600): String? {
    if (!plainID(item)) return null
    return serverAddress(account.server, "api/items/$item/cover", listOf("width" to size.toString(), "format" to "jpeg"))
}

private fun shelfText(text: String?, or: String): String = trimmingWhitespacesAndNewlines(text ?: "").ifEmpty { or }

/** The server's libraries, books before podcasts, each in the server's order. */
fun parseShelfLibraries(data: ByteArray): List<ShelfPlace>? {
    val places = replyOrNull(data) { reply ->
        reply.asObject().requiredArray("libraries").map { element ->
            val library = element.asObject()
            ShelfPlace(
                kind = if (library.optionalString("mediaType") == "podcast") ShelfPlace.Kind.shows else ShelfPlace.Kind.books,
                id = library.requiredString("id"),
                title = shelfText(library.optionalString("name"), or = "Library"),
            )
        }
    } ?: return null
    return places.filter { plainID(it.id) }.sortedBy { if (it.kind == ShelfPlace.Kind.books) 0 else 1 }
}

private class ShelfAudio(val index: Long?, val ino: String?, val filename: String?, val size: Long?, val duration: Double?, val exclude: Boolean?, val tagTitle: String?)

/** One item as the server lists it. `item` is null for one that is not to be listed. */
private class ShelfEntry(val item: ShelfItem?, val audioFiles: List<ShelfAudio>, val chapters: List<String?>)

private fun shelfEntry(element: JsonElement?): ShelfEntry = with(ReplyJSON) {
    val entry = element.asObject()
    val id = entry.requiredString("id")
    val isMissing = entry.optionalBoolean("isMissing")
    val mediaType = entry.optionalString("mediaType")
    val media = entry.optionalObject("media") ?: return ShelfEntry(item = null, audioFiles = emptyList(), chapters = emptyList())
    val metadata = media.optionalObject("metadata")
    val author = metadata?.optionalString("author")
    val audioFiles = media.optionalArray("audioFiles")?.map { value ->
        val audio = value.asObject()
        val file = audio.optionalObject("metadata")
        ShelfAudio(
            index = audio.optionalInt("index"),
            ino = audio.optionalString("ino"),
            filename = file?.optionalString("filename"),
            size = file?.optionalInt("size"),
            duration = audio.optionalDouble("duration"),
            exclude = audio.optionalBoolean("exclude"),
            tagTitle = audio.optionalObject("metaTags")?.optionalString("tagTitle"),
        )
    } ?: emptyList()
    val sounds = media.optionalInt("numAudioFiles") ?: audioFiles.size.toLong()
    val item = ShelfItem(
        id = id,
        title = shelfText(metadata?.optionalString("title"), or = "Untitled"),
        author = shelfText(metadata?.optionalString("authorName") ?: author, or = ""),
        seconds = swiftMax(0.0, swiftMin(media.optionalDouble("duration") ?: 0.0, 36_000_000.0)).toInt(),
        byteLength = maxOf(0, media.optionalInt("size") ?: 0),
        hasCover = !media.optionalString("coverPath").isNullOrEmpty(),
        feed = metadata?.optionalString("feedUrl")?.let(::typedLink)?.url,
    )
    // A book with nothing to listen to is one to read, and is not for here.
    val listed = plainID(id) && isMissing != true && (mediaType == "podcast" || sounds != 0L)
    val chapters = media.optionalArray("chapters")?.map { value -> value.asObject().optionalString("title") } ?: emptyList()
    ShelfEntry(item = item.takeIf { listed }, audioFiles = audioFiles, chapters = chapters)
}

/** One page of a library: its books or shows, how many entries were read, and how many the library holds in all. */
data class ShelfItems(val items: List<ShelfItem>, val read: Int, val total: Int)

fun parseShelfItems(data: ByteArray): ShelfItems? = replyOrNull(data) { reply ->
    val page = reply.asObject()
    val results = page.requiredArray("results").map(::shelfEntry)
    ShelfItems(items = results.mapNotNull { it.item }, read = results.size, total = (page.optionalInt("total") ?: results.size.toLong()).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
}

fun parseShelfBook(data: ByteArray): ShelfBook? {
    val entry = replyOrNull(data) { shelfEntry(it) } ?: return null
    val item = entry.item ?: return null
    val audio = entry.audioFiles.filter { it.exclude != true && plainID(it.ino ?: "") }.sortedBy { it.index ?: 0 }
    val files = audio.mapIndexed { place, file ->
        val name = file.filename ?: ""
        // With a chapter for each file, the chapters' names are the files'.
        val chapter = if (entry.chapters.size == audio.size) entry.chapters[place] else null
        ShelfFile(
            id = file.ino ?: "",
            name = name,
            title = shelfText(chapter ?: file.tagTitle, or = shelfText(NSPath.deletingPathExtension(name), or = "Part ${place + 1}")),
            number = place + 1,
            seconds = swiftMax(0.0, swiftMin(file.duration ?: 0.0, 36_000_000.0)),
            byteLength = maxOf(0, file.size ?: 0),
        )
    }
    return ShelfBook(item, files)
}

fun parseShelfProgress(data: ByteArray): ShelfProgress? = replyOrNull(data) { reply ->
    val progress = reply.asObject()
    val at = progress.optionalInt("lastUpdate") ?: throw ReplyJSON.Mismatch()
    ShelfProgress(position = swiftMax(0.0, progress.optionalDouble("currentTime") ?: 0.0), finished = progress.optionalBoolean("isFinished") ?: false, updatedMillis = at)
}

/** Where a book's file is kept in the library. */
fun shelfLibraryPath(item: ShelfItem, file: ShelfFile): String {
    val song = ServerSong(
        id = file.id, title = file.title, artist = item.author.ifEmpty { "Unknown artist" }, album = item.title, albumArtist = "",
        track = file.number, disc = 1, seconds = file.seconds.toInt(), suffix = NSPath.pathExtension(file.name).lowercase(Locale.ROOT), byteLength = file.byteLength,
    )
    return "Audiobooks/" + serverLibraryPath(song)
}

/** The names come from the server's catalogue, so the parts of a book stay together. */
fun shelfTags(item: ShelfItem, file: ShelfFile): AudioTags {
    val by = item.author.ifEmpty { "Unknown artist" }
    return AudioTags(title = file.title, artist = by, album = item.title, albumArtist = by, disc = 1, trackNumber = file.number, genre = "Audiobook")
}

// MARK: Keeping the place in step

/** A book on the phone that came from the server, and its files there with how long each is. */
@Serializable
data class ShelfLink(
    val book: String,
    /** The library's id for each file, in order. */
    val tracks: List<TrackID>,
    val seconds: List<Double>,
    /** When the place was last the same on both sides: the time of the one here. */
    val syncedMillis: Long = 0,
    /** The time of the server's then, by its own clock. */
    val serverMillis: Long? = null,
) {
    val duration: Double get() = seconds.sum()

    /** A bookmark as the server counts: from the start of the book. */
    fun progress(bookmark: AudiobookBookmark): ShelfProgress? {
        if (bookmark.finished) return ShelfProgress(position = duration, finished = true, updatedMillis = bookmark.updatedAtMillis)
        val part = tracks.indexOf(bookmark.trackID)
        if (part !in seconds.indices) return null
        return ShelfProgress(position = seconds.take(part).sum() + swiftMin(bookmark.position, seconds[part]), finished = false, updatedMillis = bookmark.updatedAtMillis)
    }

    /** The server's place as a bookmark: the file it falls in, and the time in that. */
    fun bookmark(progress: ShelfProgress): AudiobookBookmark? {
        if (tracks.isEmpty() || tracks.size != seconds.size) return null
        if (progress.finished) return AudiobookBookmark.of(tracks[0], 0.0, 0.0, progress.updatedMillis, finished = true)
        var left = progress.position
        for ((part, length) in seconds.withIndex()) {
            if (left < length || part == seconds.size - 1) return AudiobookBookmark.of(tracks[part], swiftMin(left, length), length, progress.updatedMillis)
            left -= length
        }
        return null
    }
}

/**
 * The books on the phone that came from a server, by the key their bookmark is kept under. They
 * are kept through signing out, since the books are: when the same account signs in again, their
 * places are kept in step again. Another account has none of them.
 */
@Serializable
data class ShelfLinks(
    /** Whose they are: a mark made from the account, which does not name it. */
    val owner: String,
    val books: Map<String, ShelfLink> = emptyMap(),
) {
    companion object {
        fun of(account: ShelfAccount, kept: ShelfLinks? = null): ShelfLinks {
            val named = account.server + "\n" + account.user
            val owner = md5Hex(named) ?: named
            return ShelfLinks(owner, if (kept?.owner == owner) kept.books else emptyMap())
        }
    }
}

/** Which side's place in a book is the newer one. */
sealed interface ShelfMove {
    data object Nothing : ShelfMove
    data class Send(val progress: ShelfProgress) : ShelfMove
    data class Take(val bookmark: AudiobookBookmark) : ShelfMove
}

/**
 * Listening goes on from wherever it was left last, here or on another player. Places within a
 * few seconds of each other are the same place. The two clocks may not agree, so each side
 * is first held against its own time when the places were last the same: one that has it still has
 * not moved. Only when both have moved, or it is not known, are their times compared.
 */
fun shelfMove(link: ShelfLink, here: AudiobookBookmark?, there: ShelfProgress?): ShelfMove {
    val mine = here?.let(link::progress)
    if (there == null) return mine?.let { ShelfMove.Send(it) } ?: ShelfMove.Nothing
    if (mine != null) {
        if (mine.finished == there.finished && (mine.finished || abs(mine.position - there.position) < 5)) return ShelfMove.Nothing
        val onlyThere = link.serverMillis != null && mine.updatedMillis == link.syncedMillis
        if (there.updatedMillis == link.serverMillis || (!onlyThere && mine.updatedMillis >= there.updatedMillis)) return ShelfMove.Send(mine)
    }
    return link.bookmark(there)?.let { ShelfMove.Take(it) } ?: ShelfMove.Nothing
}
