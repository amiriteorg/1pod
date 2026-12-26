package app.onepod.player

import android.content.Context
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.onepod.core.Lyrics
import app.onepod.core.LyricsAnswer
import app.onepod.core.LyricsCacheEntry
import app.onepod.core.ServerAccount
import app.onepod.core.ServerAlbum
import app.onepod.core.ServerFailure
import app.onepod.core.ServerPlace
import app.onepod.core.ServerResult
import app.onepod.core.ServerSong
import app.onepod.core.ServerStation
import app.onepod.core.Track
import app.onepod.core.isLyricaHealthy
import app.onepod.core.isStationList
import app.onepod.core.lyricaHealthURL
import app.onepod.core.lyricaRequestURL
import app.onepod.core.lyricaServerURL
import app.onepod.core.lyricsCacheEntryIsFresh
import app.onepod.core.lyricsCacheFileName
import app.onepod.core.lyricsQuery
import app.onepod.core.musicServerURL
import app.onepod.core.parseLyricaReply
import app.onepod.core.parseServerAlbum
import app.onepod.core.parseServerAlbums
import app.onepod.core.parseServerArtist
import app.onepod.core.parseServerArtists
import app.onepod.core.parseServerPing
import app.onepod.core.parseServerPlaylist
import app.onepod.core.parseServerPlaylists
import app.onepod.core.parseServerSearch
import app.onepod.core.parseServerStations
import app.onepod.core.parseStationList
import app.onepod.core.serverCoverURL
import app.onepod.core.serverRequestURL
import app.onepod.core.serverSongURL
import app.onepod.core.stableName
import app.onepod.core.stationAddresses
import app.onepod.core.storedJson
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/MusicServer.swift.

/** One row on a music server page: a place to open, a song to play, or a radio station to tune to. */
sealed interface ServerEntry {
    data class Place(val place: ServerPlace, val hint: String, val cover: String?) : ServerEntry
    data class Song(val song: ServerSong) : ServerEntry
    data class Station(val station: ServerStation) : ServerEntry
}

/**
 * The listener's own music server: Navidrome, or anything else that speaks the Subsonic API.
 * The password is turned into the token the API asks for and then let go. The token is kept
 * in the keychain, on this device only. Every request goes to that one server over HTTPS, but
 * one: a radio station on its list is asked for directly, when the listener tunes to it, and
 * nothing about the account goes with that. Every address carries the token, so no request is
 * cached and none sets a cookie. Runs on the main thread.
 */
class MusicServer internal constructor(
    cacheRoot: File,
    private val keychain: ServerKeychain,
    private val scope: CoroutineScope,
) {
    constructor(context: Context) : this(context.cacheDir, ServerKeychain(Keychain.of(context)), mainScope())

    var account by mutableStateOf<ServerAccount?>(null)
        private set
    var listings by mutableStateOf<Map<String, List<ServerEntry>>>(emptyMap())
        private set
    var loading by mutableStateOf<Set<String>>(emptySet())
        private set

    /** What went wrong for a place that could not be listed, by its key. */
    var failed by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var signingIn by mutableStateOf(false)
        private set

    /** What the sign-in sheet says under its button. */
    var note by mutableStateOf("")
        private set

    /** Goes up when a cover arrives, so whatever asked for it draws again. */
    var arrivals by mutableIntStateOf(0)
        private set

    /** Called when a cover has arrived, for whoever shows covers outside the views. */
    var onArrival: (() -> Unit)? = null

    /** Called when the listener signs in or out. */
    var onAccountChange: (() -> Unit)? = null

    /** The time, in milliseconds. */
    internal var now: () -> Long = System::currentTimeMillis

    /** When each place was read from the server. */
    private val listed = HashMap<String, Long>()

    /** Long lists the server stopped answering for part way through. */
    private val cutShort = HashSet<String>()

    private val cache = File(cacheRoot, "1Pod-server")
    private val covers = CoverCache(megabytes = 48)
    private val coverAsked = HashSet<String>()

    /** Covers waiting for the server, the newest last. The newest is what is on screen now, so it goes first. */
    private val coverQueue = ArrayList<String>()
    private var coverFetching = 0

    /** Covers being fetched now. Signing out stops them. */
    private val coverJobs = HashMap<String, Job>()

    /** Goes up at every sign-out, so a cover asked for before it is let go when it comes. */
    private var signedOut = 0

    private class CoverFailure(val count: Int, val at: Long)

    /** Covers the server did not give: how many times, and when last. Asked again later, each time later. */
    private val coverFailures = HashMap<String, CoverFailure>()
    private var signIn: Job? = null

    /**
     * What the listener is looking for on the server, and what it found: the artists, then the
     * albums, then the songs.
     */
    private var queryState by mutableStateOf("")
    var query: String
        get() = queryState
        set(value) {
            if (value == queryState) return
            queryState = value
            searchSoon()
        }
    var keyIndex by mutableIntStateOf(SearchKeys.start)
    var results by mutableStateOf<List<ServerEntry>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var searchNote by mutableStateOf("")
        private set
    private var searchTask: Job? = null

    init {
        File(cache, "covers").mkdirs()
        account = keychain.load()
    }

    val host: String get() = account?.let { hostOf(it.server) } ?: ""

    // MARK: Signing in

    fun connect(address: String, user: String, password: String) {
        val server = musicServerURL(address)
        if (server == null) {
            note = if (trimmingSpaces(address).lowercase().startsWith("http://")) {
                "The address has to start with https."
            } else {
                "That does not look like a server address."
            }
            return
        }
        val made = ServerAccount.of(server, user, password, salt())
        if (made == null) {
            note = "Enter your name and password."
            return
        }
        signIn?.cancel()
        signingIn = true
        val name = hostOf(server) ?: "the server"
        note = "Contacting $name…"
        signIn = scope.launch {
            try {
                val url = serverRequestURL(made, "ping")
                val reply = url?.let { tryOrNull { send(it) } }
                if (reply == null) {
                    note = "Could not reach $name."
                    return@launch
                }
                val failure = withContext(Dispatchers.Default) { parseServerPing(reply.body) }
                if (failure != null) {
                    note = explain(failure, reply.status)
                    return@launch
                }
                keychain.save(made)
                account = made
                listings = emptyMap()
                listed.clear()
                cutShort.clear()
                failed = emptyMap()
                note = ""
                onAccountChange?.invoke()
            } finally {
                // Stopped, or tried again with another address: that attempt says nothing more.
                if (isActive) signingIn = false
            }
        }
    }

    fun cancelSignIn() {
        signIn?.cancel()
        signingIn = false
        note = ""
    }

    fun disconnect() {
        signIn?.cancel()
        signingIn = false
        keychain.delete()
        account = null
        listings = emptyMap()
        listed.clear()
        cutShort.clear()
        failed = emptyMap()
        query = ""
        covers.removeAll()
        coverAsked.clear()
        coverQueue.clear()
        coverFailures.clear()
        // What is on its way stops, and whatever still arrives is not kept: it was the old account's,
        // and the folder it would be written to is the one made afresh below.
        signedOut += 1
        coverJobs.values.forEach { it.cancel() }
        coverJobs.clear()
        coverFetching = 0
        cache.deleteRecursively()
        File(cache, "covers").mkdirs()
        onAccountChange?.invoke()
    }

    // MARK: Browsing

    fun entries(place: ServerPlace): List<ServerEntry>? =
        if (place.kind == ServerPlace.Kind.root) rootEntries else listings[place.key]

    /** The songs on an album or playlist page, in its order. */
    fun songs(place: ServerPlace): List<ServerSong> =
        (listings[place.key] ?: emptyList()).filterIsInstance<ServerEntry.Song>().map { it.song }

    /** The stations on the radio page, in its order. */
    fun stations(place: ServerPlace): List<ServerStation> =
        (listings[place.key] ?: emptyList()).filterIsInstance<ServerEntry.Station>().map { it.station }

    /**
     * Asks for a place's rows unless they are here. `fresh` is for a place being opened: rows read
     * some minutes ago are asked for again, and shown until the new ones come. Coming back to a
     * place leaves it as it was.
     */
    fun list(place: ServerPlace, force: Boolean = false, fresh: Boolean = false) {
        if (account == null || place.kind == ServerPlace.Kind.root || place.key in loading) return
        if (fresh && place.kind == ServerPlace.Kind.albums && place.id == "random") listings = listings - place.key
        val old = fresh && now() - (listed[place.key] ?: 0) > 300_000
        if (!force && !old && listings[place.key] != null) return
        loading = loading + place.key
        failed = failed - place.key
        scope.launch {
            try {
                val asked = account
                val answer = fetch(place)
                PageClock.settled()
                // Signed out, or in to another server, in the meantime.
                if (account != asked) return@launch
                when (answer) {
                    is ServerResult.Success -> {
                        listings = listings + (place.key to answer.value)
                        // The start of a long list is shown, with a row to ask for the rest.
                        if (place.key in cutShort) {
                            listed.remove(place.key)
                            failed = failed + (place.key to "Could not load the rest.")
                        } else {
                            listed[place.key] = now()
                        }
                    }
                    is ServerResult.Failure ->
                        // Rows read before stay, unless they were not all of them.
                        if (listings[place.key] == null || place.key in cutShort) failed = failed + (place.key to explain(answer.failure, 200))
                }
            } finally {
                loading = loading - place.key
            }
        }
    }

    private suspend fun fetch(place: ServerPlace): ServerResult<List<ServerEntry>> {
        val account = account ?: return ServerResult.Failure(ServerFailure.WrongPassword)

        suspend fun ask(view: String, items: List<Pair<String, String>> = emptyList()): ByteArray? {
            val url = serverRequestURL(account, view, items) ?: return null
            return tryOrNull { send(url) }?.body
        }

        fun albums(found: List<ServerAlbum>, hint: (ServerAlbum) -> String): List<ServerEntry> =
            found.map { ServerEntry.Place(ServerPlace(ServerPlace.Kind.album, id = it.id, title = it.name), hint = hint(it), cover = it.cover) }

        /** A reply is read off the main thread: a list of albums can run to thousands. */
        suspend fun <T> read(parse: () -> T): T = withContext(Dispatchers.Default) { parse() }

        val unreachable = ServerResult.Failure(ServerFailure.Other("Could not reach $host."))
        return when (place.kind) {
            ServerPlace.Kind.root -> ServerResult.Success(rootEntries)
            ServerPlace.Kind.artists -> {
                val data = ask("getArtists") ?: return unreachable
                read { parseServerArtists(data) }.map { found ->
                    found.map { ServerEntry.Place(ServerPlace(ServerPlace.Kind.artist, id = it.id, title = it.name), hint = "›", cover = null) }
                }
            }
            ServerPlace.Kind.artist -> {
                val data = ask("getArtist", listOf("id" to place.id)) ?: return unreachable
                read { parseServerArtist(data) }.map { found -> albums(found) { it.year?.toString() ?: "›" } }
            }
            ServerPlace.Kind.albums -> {
                // A–Z is read a page at a time, up to five thousand albums. The other lists are short.
                val pages = if (place.id == "alphabeticalByName") 10 else 1
                val size = if (place.id == "alphabeticalByName") 500 else 100
                val found = mutableListOf<ServerAlbum>()
                fun startOnly(): ServerResult<List<ServerEntry>> {
                    cutShort.add(place.key)
                    return ServerResult.Success(albums(found) { it.artist })
                }
                for (page in 0 until pages) {
                    val data = ask("getAlbumList2", listOf("type" to place.id, "size" to size.toString(), "offset" to (page * size).toString()))
                        ?: return if (found.isEmpty()) unreachable else startOnly()
                    when (val more = read { parseServerAlbums(data) }) {
                        is ServerResult.Success -> {
                            found += more.value
                            if (more.value.size < size) break
                        }
                        is ServerResult.Failure -> return if (found.isEmpty()) more else startOnly()
                    }
                }
                cutShort.remove(place.key)
                ServerResult.Success(albums(found) { it.artist })
            }
            ServerPlace.Kind.album -> {
                val data = ask("getAlbum", listOf("id" to place.id)) ?: return unreachable
                read { parseServerAlbum(data) }.map { songs -> songs.map { ServerEntry.Song(it) } }
            }
            ServerPlace.Kind.playlists -> {
                val data = ask("getPlaylists") ?: return unreachable
                read { parseServerPlaylists(data) }.map { found ->
                    found.map { ServerEntry.Place(ServerPlace(ServerPlace.Kind.playlist, id = it.id, title = it.name), hint = "${it.songCount}", cover = null) }
                }
            }
            ServerPlace.Kind.radio -> {
                val data = ask("getInternetRadioStations") ?: return unreachable
                read { parseServerStations(data) }.map { stations -> stations.map { ServerEntry.Station(it) } }
            }
            ServerPlace.Kind.playlist -> {
                val data = ask("getPlaylist", listOf("id" to place.id)) ?: return unreachable
                read { parseServerPlaylist(data) }.map { songs -> songs.map { ServerEntry.Song(it) } }
            }
        }
    }

    // MARK: Search

    /** Waits for typing to settle, then asks the server. */
    private fun searchSoon() {
        searchTask?.cancel()
        val term = trimmingSpaces(query)
        val asked = account
        val url = if (asked == null || characterCount(term) < 2) {
            null
        } else {
            serverRequestURL(asked, "search3", listOf("query" to term, "artistCount" to "5", "albumCount" to "10", "songCount" to "40"))
        }
        if (url == null) {
            results = emptyList()
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = scope.launch {
            delay(650)
            val reply = tryOrNull { send(url) }
            val answer = reply?.let { withContext(Dispatchers.Default) { parseServerSearch(it.body) } }
                ?: ServerResult.Failure(ServerFailure.Other("Could not reach $host."))
            when (answer) {
                is ServerResult.Success -> {
                    val found = answer.value
                    results = found.artists.map { ServerEntry.Place(ServerPlace(ServerPlace.Kind.artist, id = it.id, title = it.name), hint = "Artist", cover = null) } +
                        found.albums.map { ServerEntry.Place(ServerPlace(ServerPlace.Kind.album, id = it.id, title = it.name), hint = "Album", cover = it.cover) } +
                        found.songs.map { ServerEntry.Song(it) }
                    searchNote = if (results.isEmpty()) "Nothing on the server matches." else ""
                }
                is ServerResult.Failure -> {
                    results = emptyList()
                    searchNote = explain(answer.failure, reply?.status ?: 0)
                }
            }
            searching = false
        }
    }

    // MARK: Radio

    /**
     * The addresses in a list a station points at, such as a .pls or .m3u file, or nothing when
     * it is not one. The station is asked, not the server, and only the start of the answer is read.
     */
    suspend fun addresses(inListAt: String): List<String> {
        if (inListAt.substringBefore(':') != "https") return emptyList()
        val connection = tryOrNull { Requests.open(inListAt, headers = headers, timeout = timeout) } ?: return emptyList()
        val data = tryOrNull {
            Requests.blocking(connection) {
                // A station that answers with sound instead would go on for ever, so the connection is always closed.
                try {
                    if (connection.responseCode != 200) return@blocking null
                    val type = connection.contentType
                    if (!isStationList(connection.url.toString(), type) && !isStationList(inListAt)) return@blocking null
                    val out = ByteArrayOutputStream()
                    try {
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(8192)
                            while (out.size() < 65_536) {
                                val count = input.read(buffer, 0, minOf(buffer.size, 65_536 - out.size()))
                                if (count < 0) break
                                out.write(buffer, 0, count)
                            }
                        }
                    } catch (_: IOException) {
                        // What arrived before the connection broke is read.
                    }
                    out.toByteArray()
                } finally {
                    connection.disconnect()
                }
            }
        } ?: return emptyList()
        return withContext(Dispatchers.Default) { parseStationList(data).flatMap { stationAddresses(it) } }
    }

    // MARK: Songs and covers

    /** Where the song plays from. The player streams it, asking the server for pieces as it goes. */
    fun streamURL(song: ServerSong): String? = account?.let { serverSongURL(it, song) }

    /** Tells the server a song was heard, so its Recently Played and Most Played lists stay true. */
    fun scrobble(song: ServerSong) {
        val account = account ?: return
        val url = serverRequestURL(account, "scrobble", listOf("id" to song.id, "submission" to "true")) ?: return
        scope.launch { tryOrNull { send(url) } }
    }

    /**
     * A cover from the server: ready, on its way, or not there. Once fetched it is kept on the
     * phone. Reading it back and decoding it happen off the main thread, so the wheel never waits.
     * Only what is drawn asks: a list of albums asks for the rows on screen, not for all of them.
     */
    fun cover(id: String?): CoverState {
        observe(arrivals)
        if (id.isNullOrEmpty() || account == null) return CoverState.None
        covers.image(id)?.let { return CoverState.Ready(it) }
        coverFailures[id]?.let { failed ->
            if (failed.count >= 4 || System.currentTimeMillis() < failed.at + seconds(retryDelay(failed.count))) return CoverState.None
        }
        if (id in coverAsked) {
            // Asked again while it waits for the server: it is on screen now, so it goes first.
            val at = coverQueue.indexOf(id)
            if (at >= 0 && at != coverQueue.size - 1) coverQueue.add(coverQueue.removeAt(at))
            return CoverState.Pending
        }
        coverAsked.add(id)
        val file = coverFile(id)
        val started = signedOut
        scope.launch {
            // One kept on the phone is read at once, without waiting for the server's turn.
            val kept = withContext(Dispatchers.IO) { readOrNull(file)?.let { Lookup.picture(it) } }
            if (signedOut != started) return@launch
            if (kept != null) {
                finishCover(id, kept)
            } else {
                coverQueue.add(id)
                pumpCovers()
            }
        }
        return CoverState.Pending
    }

    private fun coverFile(id: String): File = File(File(cache, "covers"), stableName(id) + ".jpg")

    /** Starts the newest waiting covers, a few at a time. */
    private fun pumpCovers() {
        while (coverFetching < coverLanes) {
            val id = coverQueue.removeLastOrNull() ?: break
            coverFetching += 1
            val account = account
            val file = coverFile(id)
            val started = signedOut
            coverJobs[id] = scope.launch {
                val answer = withContext(Dispatchers.IO) {
                    val url = account?.let { serverCoverURL(it, id, size = 600) } ?: return@withContext null
                    val reply = tryOrNull { send(url) } ?: return@withContext null
                    if (reply.status != 200) return@withContext null
                    val image = Lookup.picture(reply.body) ?: return@withContext null
                    Pair(reply.body, image)
                }
                // Signed out while it came: it belongs to the old account and is not kept.
                if (signedOut != started) return@launch
                coverJobs.remove(id)
                coverFetching -= 1
                // Written here, with no wait between the check and the write. A cover is small.
                answer?.let { writeAtomically(file, it.first) }
                if (answer != null) PageClock.settled()
                if (signedOut != started) return@launch
                finishCover(id, answer?.second)
                pumpCovers()
            }
        }
    }

    private fun finishCover(id: String, image: androidx.compose.ui.graphics.ImageBitmap?) {
        coverAsked.remove(id)
        if (image != null) {
            coverFailures.remove(id)
            covers.hold(image, id)
            arrivals += 1
            onArrival?.invoke()
            return
        }
        // Not on the server, or not reachable now. Asked for again by itself after a while, if it is
        // still on screen: the screen is drawn again then, which asks.
        val failures = (coverFailures[id]?.count ?: 0) + 1
        coverFailures[id] = CoverFailure(failures, System.currentTimeMillis())
        if (failures >= 4) return
        scope.launch {
            delay(seconds(retryDelay(failures) + 0.5))
            arrivals += 1
        }
    }

    /** The cover's bytes as the server sends them, for a song being kept on the phone. */
    suspend fun coverBytes(id: String?): ByteArray? {
        if (id.isNullOrEmpty()) return null
        val account = account ?: return null
        val url = serverCoverURL(account, id, size = 1200) ?: return null
        val reply = tryOrNull { send(url) } ?: return null
        return if (reply.status == 200) reply.body else null
    }

    /**
     * Downloads a song's file, as it is on the server, to a file of the app's own. The download
     * goes straight to disk, however large the file.
     */
    suspend fun download(song: ServerSong, into: File): File {
        val account = account ?: throw IOException("Not signed in to a music server.")
        val url = serverSongURL(account, song) ?: throw IOException("Not signed in to a music server.")
        into.mkdirs()
        val suffix = song.suffix.filter { Character.isLetterOrDigit(it) || isNumber(it) }
        val destination = File(into, UUID.randomUUID().toString().uppercase() + "." + suffix.ifEmpty { "mp3" })
        val status = Requests.download(url, destination, headers = headers, timeout = timeout, sameServer = true)
        if (status != 200) {
            destination.delete()
            throw IOException("The server answered $status.")
        }
        return destination
    }

    /** One request with what goes with every request here. */
    private suspend fun send(url: String): WebReply = Requests.data(url, headers = headers, timeout = timeout, sameServer = true)

    companion object {
        /** How many covers are asked of the server at once. More would only wait in line there. */
        private const val coverLanes = 4

        /** The session's request timeout, in seconds. */
        private const val timeout = 30.0

        /** What goes with every request: the name the app goes by, which says no more about the phone than that it is one. */
        private val headers = listOf("User-Agent" to "1Pod (Android)")

        /** The rows of the top page. They are always the same and need nothing from the server. */
        val rootEntries: List<ServerEntry> = listOf(
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.artists, title = "Artists"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.albums, id = "alphabeticalByName", title = "Albums"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.albums, id = "newest", title = "Recently Added"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.albums, id = "recent", title = "Recently Played"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.albums, id = "frequent", title = "Most Played"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.albums, id = "random", title = "Random Albums"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.playlists, title = "Playlists"), hint = "›", cover = null),
            ServerEntry.Place(ServerPlace(ServerPlace.Kind.radio, title = "Radio"), hint = "›", cover = null),
        )

        private val random = SecureRandom()

        private fun salt(): String {
            val letters = "abcdefghijklmnopqrstuvwxyz0123456789"
            return String(CharArray(16) { letters[random.nextInt(letters.length)] })
        }

        /** Asked again after 15 seconds, then a minute, then four; after that not until the app is opened again. */
        private fun retryDelay(failures: Int): Double = listOf(0.0, 15.0, 60.0, 240.0)[failures.coerceIn(0, 3)]

        private fun explain(failure: ServerFailure, status: Int): String = when (failure) {
            ServerFailure.WrongPassword -> "The name or the password is wrong."
            is ServerFailure.NotAllowed ->
                if (failure.message.isEmpty()) "The server refused this sign-in." else "The server refused this sign-in: ${failure.message}"
            ServerFailure.NotFound -> "The server did not find that."
            ServerFailure.NotThisKindOfServer ->
                if (status == 404 || status == 0) {
                    "That address answered, but it is not a Navidrome or Subsonic server."
                } else {
                    "That address answered with $status, not as a Navidrome or Subsonic server."
                }
            is ServerFailure.Other -> failure.message.ifEmpty { "The server could not do that." }
        }

        /** Swift's `Character.isNumber`, beyond the decimal digits: Roman numerals, fractions and the like. */
        private fun isNumber(c: Char): Boolean = when (Character.getType(c).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }
    }
}

/** The account lives in the keychain, on this device only, and is not part of any backup that leaves it. */
internal class ServerKeychain(private val keychain: Keychain) {
    fun save(account: ServerAccount) {
        keychain.save(service, "account", storedJson.encodeToString(ServerAccount.serializer(), account).toByteArray(Charsets.UTF_8))
    }

    fun load(): ServerAccount? {
        val data = keychain.load(service, "account") ?: return null
        return try {
            storedJson.decodeFromString(ServerAccount.serializer(), String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    fun delete() {
        keychain.delete(service, "account")
    }

    private companion object {
        const val service = "app.1pod.player.musicserver"
    }
}

/**
 * Typing an address and a password with a click wheel would be unkind, so this one screen is not
 * on the LCD. A dialog over the player, showing what `MusicServer` says. `onConnect` is given the
 * address, the name and the password. `onCancel` stops the sign-in and closes it; `onClose` only
 * closes it, and is called by itself once the listener has signed in, with the password cleared.
 */
@Composable
fun ServerSetupSheet(
    signingIn: Boolean,
    note: String,
    account: ServerAccount?,
    onConnect: (String, String, String) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val addressField = remember { FocusRequester() }
    val userField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val connect = { onConnect(address, user, password) }
    ClosesOnSignIn(account, onClose, clear = { password = "" })
    SetupSheet(title = "Music server", onCancel = onCancel, onDismiss = onClose) { style ->
        SheetSection(
            style,
            header = "Server address",
            footer = "Navidrome, or any server that speaks the Subsonic API. The address has to start with https.",
        ) {
            SheetField(
                style,
                value = address,
                onValueChange = { address = it },
                placeholder = "music.example.org",
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
                actions = KeyboardActions(onNext = { runCatching { userField.requestFocus() } }),
                modifier = Modifier.focusRequester(addressField),
            )
        }
        SheetSection(
            style,
            header = "Your account on it",
            footer = "1Pod does not keep your password. It keeps the key the server asks for in its place, on this phone only, and talks to this server and no other.",
        ) {
            SheetField(
                style,
                value = user,
                onValueChange = { user = it },
                placeholder = "Name",
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                actions = KeyboardActions(onNext = { runCatching { passwordField.requestFocus() } }),
                modifier = Modifier.focusRequester(userField),
            )
            SheetRule(style)
            SheetField(
                style,
                value = password,
                onValueChange = { password = it },
                placeholder = "Password",
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Go,
                ),
                actions = KeyboardActions(onGo = { connect() }),
                modifier = Modifier.focusRequester(passwordField),
                hidden = PasswordVisualTransformation(),
            )
        }
        SheetSection(style, footer = note) {
            SheetButton(
                style,
                title = if (signingIn) "Signing in…" else "Sign in",
                enabled = !signingIn && !isBlankSpaces(address) && user.isNotEmpty() && password.isNotEmpty(),
                onClick = connect,
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { addressField.requestFocus() } }
}

// MARK: Lyrics

/**
 * Lyrics from a Lyrica server the listener runs: Settings › Labs › Lyrics. A song's artist and
 * title go to that one server over HTTPS, and nothing else does: only when the listener opens
 * the song's lyrics, and for the song after it in the list, so a change of song finds its words
 * ready. Answers are kept in the app's caches by track id; "none" is believed for a day. Runs on
 * the main thread.
 */
class LyricsServer internal constructor(
    cacheRoot: File,
    private val scope: CoroutineScope,
) {
    constructor(context: Context) : this(context.cacheDir, mainScope())

    /** What the LCD shows for a song. */
    sealed interface State {
        data object Loading : State
        data class Found(val lyrics: Lyrics) : State
        data object NotFound : State
        data object Failed : State
    }

    /** An answer for this session. `entry` is the kept answer behind a found or none, to know when a none has run out. */
    data class Remembered(val state: State, val entry: LyricsCacheEntry? = null)

    var checking by mutableStateOf(false)
        private set

    /** What the sheet says under its button. */
    var note by mutableStateOf("")
        private set

    /** Answers for this session, by track and the names it was asked with. */
    var states by mutableStateOf<Map<String, Remembered>>(emptyMap())
        private set

    /** Called with the address once it has answered as a Lyrica server. */
    var onConnect: ((String) -> Unit)? = null

    private val cache = File(cacheRoot, "1Pod-lyrics")
    private var check: Job? = null
    private val asking = HashMap<String, Job>()

    init {
        cache.mkdirs()
    }

    // MARK: Turning it on

    fun connect(typed: String) {
        val server = lyricaServerURL(typed)
        if (server == null) {
            note = if (trimmingSpaces(typed).lowercase().startsWith("http://")) {
                "The address has to start with https."
            } else {
                "That does not look like a server address."
            }
            return
        }
        check?.cancel()
        checking = true
        val name = hostOf(server) ?: "the server"
        note = "Contacting $name…"
        check = scope.launch {
            try {
                val url = lyricaHealthURL(server)
                val reply = url?.let { tryOrNull { Requests.data(it, headers = headers, timeout = 65.0, sameServer = true) } }
                if (reply == null) {
                    note = "Could not reach $name."
                    return@launch
                }
                if (!isLyricaHealthy(reply.body, reply.status)) {
                    note = "That address answered, but not as a Lyrica server."
                    return@launch
                }
                note = ""
                onConnect?.invoke(server)
            } finally {
                checking = false
            }
        }
    }

    fun cancelCheck() {
        check?.cancel()
        checking = false
        note = ""
    }

    /** Lyrics was turned off: every answer is let go, and nothing more is asked. */
    fun forget() {
        cancelCheck()
        for (job in asking.values) job.cancel()
        asking.clear()
        states = emptyMap()
        cache.deleteRecursively()
        cache.mkdirs()
    }

    // MARK: Asking

    private fun key(track: Track): String? = lyricsQuery(track)?.let { "${track.id.rawValue}\n${it.artist}\n${it.title}" }

    /** What is known about a song's lyrics, or null when nothing has been asked yet. */
    fun state(track: Track): State? {
        val known = key(track)?.let { states[it] } ?: return null
        val entry = known.entry
        if (entry != null && !lyricsCacheEntryIsFresh(entry, track, now())) return null
        return known.state
    }

    /**
     * Finds a song's lyrics: in memory, then in the caches, then on the server. A failure is asked
     * again only when `again` is set, which is when the listener opens the lyrics.
     */
    fun load(track: Track, server: String, again: Boolean = false) {
        val key = key(track) ?: return
        val query = lyricsQuery(track) ?: return
        if (key in asking) return
        when (state(track)) {
            is State.Found, State.NotFound, State.Loading -> return
            State.Failed -> if (!again) return
            null -> {}
        }
        states = states + (key to Remembered(State.Loading))
        val file = File(cache, lyricsCacheFileName(track.id))
        asking[key] = scope.launch {
            try {
                val kept = withContext(Dispatchers.IO) {
                    readOrNull(file)?.let { bytes ->
                        try {
                            storedJson.decodeFromString(LyricsCacheEntry.serializer(), bytes.toString(Charsets.UTF_8))
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                if (kept != null && lyricsCacheEntryIsFresh(kept, track, now())) {
                    remember(key, kept)
                    return@launch
                }
                val url = lyricaRequestURL(server, query.artist, query.title)
                val reply = url?.let { tryOrNull { Requests.data(it, headers = headers, timeout = 65.0, sameServer = true) } }
                if (reply == null) {
                    states = states + (key to Remembered(State.Failed))
                    return@launch
                }
                val lyrics = when (val answer = withContext(Dispatchers.Default) { parseLyricaReply(reply.body) }) {
                    is LyricsAnswer.Found -> answer.lyrics
                    LyricsAnswer.NotFound -> null
                    LyricsAnswer.Failed -> {
                        states = states + (key to Remembered(State.Failed))
                        return@launch
                    }
                }
                val entry = LyricsCacheEntry(track = track.id.rawValue, artist = query.artist, title = query.title, savedAt = now(), lyrics = lyrics)
                remember(key, entry)
                val encoded = storedJson.encodeToString(LyricsCacheEntry.serializer(), entry).toByteArray(Charsets.UTF_8)
                withContext(Dispatchers.IO) { writeAtomically(file, encoded) }
            } finally {
                if (asking[key] === coroutineContext[Job]) asking.remove(key)
            }
        }
    }

    private fun remember(key: String, entry: LyricsCacheEntry) {
        val state = entry.lyrics?.let { State.Found(it) } ?: State.NotFound
        states = states + (key to Remembered(state, entry))
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        val headers = listOf("User-Agent" to "1Pod")
    }
}

/**
 * Typing an address with a click wheel would be unkind, so turning Lyrics on is not on the LCD.
 * A dialog over the player, showing what `LyricsServer` says. `onConnect` is given the address.
 * `onCancel` stops the check and closes it; `onClose` only closes it, and is called by itself once
 * Lyrics is on.
 */
@Composable
fun LyricsSetupSheet(
    checking: Boolean,
    note: String,
    server: String?,
    onConnect: (String) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    val typing = remember { FocusRequester() }
    ClosesOnSignIn(server, onClose)
    SetupSheet(title = "Lyrics", onCancel = onCancel, onDismiss = onClose) { style ->
        SheetSection(
            style,
            header = "Your Lyrica server",
            footer = "Lyrica is a lyrics server you run yourself. When you open the lyrics for a song, 1Pod sends this server the song's artist and title, and nothing else. The address has to start with https.",
        ) {
            SheetField(
                style,
                value = address,
                onValueChange = { address = it },
                placeholder = "lyrics.example.org",
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                actions = KeyboardActions(onGo = { onConnect(address) }),
                modifier = Modifier.focusRequester(typing),
            )
        }
        SheetSection(style, footer = note) {
            SheetButton(
                style,
                title = if (checking) "Checking…" else "Turn on Lyrics",
                enabled = !checking && !isBlankSpaces(address),
                onClick = { onConnect(address) },
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { typing.requestFocus() } }
}
