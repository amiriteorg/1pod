package app.onepod.player

import android.content.Context
import android.graphics.ImageDecoder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import app.onepod.core.LCDAccent
import kotlin.math.abs
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.onepod.core.ArtistInfo
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.Page
import app.onepod.core.ServerPlace
import app.onepod.core.ServerRequest
import app.onepod.core.RecentItems
import app.onepod.core.TrackID
import app.onepod.core.nameKey
import app.onepod.core.sameServer
import app.onepod.core.artistLookupURL
import app.onepod.core.catalogueEntriesURL
import app.onepod.core.catalogueSearchURL
import app.onepod.core.coverCacheKey
import app.onepod.core.coverImageURLs
import app.onepod.core.coverLookupURLs
import app.onepod.core.parseArtistInfo
import app.onepod.core.parseCatalogueSearch
import app.onepod.core.rankCatalogueMatches
import app.onepod.core.rankCoverMatches
import app.onepod.core.shrunkCover
import app.onepod.core.storedJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.ProtocolException
import java.net.URL
import java.nio.ByteBuffer
import java.text.BreakIterator
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.Serializable

// Ported from iOS/1Pod/Library.swift: the search keys, the cover cache, and Lookup. The screens in
// that file (SearchScreen, ArtistInfoScreen, AboutScreen) are not ported here yet.

/** Keys on a search strip. The wheel walks them and the center types one. */
object SearchKeys {
    val all: List<String> = listOf("⌫", "␣") + "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".map { it.toString() }

    /** The strip opens on A, with space and delete one and two steps to its left. */
    const val start = 2

    /** The query after typing `key` into it. Swift changes the query in place; here the new one is handed back. */
    fun type(key: String, into: String): String {
        var query = into
        when (key) {
            "⌫" -> if (query.isNotEmpty()) query = droppingLastCharacter(query)
            "␣" -> if (query.isNotEmpty() && !query.endsWith(" ")) query += " "
            else -> if (characterCount(query) < 40) query += if (query.isEmpty()) key else key.lowercase()
        }
        return query
    }
}

val Page.isSearch: Boolean
    get() = this is Page.Search || this is Page.PodcastSearch || this is Page.ServerSearch || this is Page.RadioSearch || this is Page.ArchiveSearch

/** Whether a fast wheel runs through this page. Everywhere else a step is always one step. */
internal val Page.isLongList: Boolean
    get() = when (this) {
        is Page.NowPlaying, is Page.Shelf, is Page.Extra, is Page.ArtistInfo, Page.About -> false
        else -> !isSearch
    }

/** The pages whose rows run by name, where a letter says how far down the list is. */
internal val Page.isSortedByName: Boolean
    get() = when (this) {
        is Page.Songs, is Page.Artists, is Page.Albums, is Page.Compilations, is Page.Genres, is Page.GenreSongs, is Page.Folders -> true
        is Page.Server -> place.kind == ServerPlace.Kind.artists
        else -> false
    }

/**
 * Decoded covers: the last ones used kept whatever happens, and more as memory allows. See
 * `RecentItems` for why both. Used on the main thread only.
 */
class CoverCache(megabytes: Int, keep: Int = 24) {
    private val spare = Spare(megabytes.toLong() * 1024 * 1024)
    private val recent = RecentItems<ImageBitmap>(keep)

    fun image(key: String): ImageBitmap? {
        recent.value(key)?.let { return it }
        val image = spare.get(key) ?: return null
        recent.set(image, key)
        return image
    }

    fun hold(image: ImageBitmap, key: String) {
        spare.put(key, image, image.width.toLong() * image.height * 4)
        recent.set(image, key)
    }

    fun remove(key: String) {
        spare.remove(key)
        recent.remove(key)
    }

    fun removeAll() {
        spare.clear()
        recent.removeAll()
    }

    /**
     * NSCache's part: pictures kept up to a total size, the least recently used let go first.
     * NSCache also empties itself when the system is short of memory; this one keeps to its limit.
     */
    private class Spare(private val limit: Long) {
        private val entries = LinkedHashMap<String, Pair<ImageBitmap, Long>>(16, 0.75f, true)
        private var total = 0L

        fun get(key: String): ImageBitmap? = entries[key]?.first

        fun put(key: String, image: ImageBitmap, cost: Long) {
            entries.remove(key)?.let { total -= it.second }
            entries[key] = image to cost
            total += cost
            val oldest = entries.entries.iterator()
            while (total > limit && oldest.hasNext()) {
                total -= oldest.next().value.second
                oldest.remove()
            }
        }

        fun remove(key: String) {
            entries.remove(key)?.let { total -= it.second }
        }

        fun clear() {
            entries.clear()
            total = 0
        }
    }
}

/**
 * Where a cover stands for the screen: decoded and ready, being decoded off the main thread, or
 * not there. While one is being decoded nothing else is looked for, so a song whose own picture
 * is a moment away does not go asking online.
 */
sealed interface CoverState {
    data class Ready(override val image: ImageBitmap) : CoverState
    data object Pending : CoverState
    data object None : CoverState

    val image: ImageBitmap? get() = null
}

/**
 * Covers and artist details. Pictures inside the listener's own files are read locally.
 * Anything fetched comes from MusicBrainz, or Wikidata where that has no answer, and the Cover
 * Art Archive, and only after "Online lookup" is switched on in Settings. Searches go out one a
 * second. Runs on the main thread.
 */
class Lookup internal constructor(
    root: File,
    /** The app's version, for the User-Agent MusicBrainz asks for. */
    private val version: String,
    private val scope: CoroutineScope,
) {
    constructor(context: Context, root: File) : this(root, appVersion(context), mainScope())

    sealed interface ArtistState {
        data object Searching : ArtistState
        data class Found(val info: ArtistInfo) : ArtistState
        data object Unknown : ArtistState
        data object Unreachable : ArtistState
    }

    /** Goes up whenever a cover may have arrived, so a view that asked for one draws again. */
    var arrivals by mutableIntStateOf(0)
        private set
    var artists by mutableStateOf<Map<String, ArtistState>>(emptyMap())
        private set

    /** Where an online cover stands while it is not on the phone. Times are milliseconds since 1970. */
    private sealed interface Fetch {
        data object Queued : Fetch

        /** The database has no cover for it. Asked again after this time. */
        data class Missing(val until: Long) : Fetch

        /** The database or the archive did not answer. Asked again after this time. */
        data class Failed(val tries: Int, val retryAt: Long) : Fetch
    }

    private data class Wanted(
        val key: String,
        val artist: String,
        val album: String,
        val tries: Int,
        /** Asked for by something on screen, not ahead of time. */
        val visible: Boolean = false,
    )

    private sealed interface Found {
        class Cover(val bytes: ByteArray, val image: ImageBitmap) : Found
        data object Nothing : Found

        /** The archive that holds the pictures did not answer for this one. */
        data object TryLater : Found

        /** Neither catalogue can be reached, so there is no use asking about the next album. */
        data object Closed : Found

        /** Put aside, unfinished, for a cover something on screen is waiting for. */
        data object SetAside : Found
    }

    /**
     * Albums the database had no cover for, and when to ask again, in milliseconds since 1970.
     * Kept so each launch does not ask afresh.
     */
    @Serializable
    private data class Misses(val search: Int = searchVersion, val until: Map<String, Long> = emptyMap())

    private val directory = File(root, "Covers")

    /**
     * Decoded covers. A cover is over a megabyte once decoded and a library has thousands, so
     * this holds the ones in use and lets the rest go. They are read back from the phone when needed.
     */
    private val pictures = CoverCache(megabytes = 96)

    /** Tracks known to have no picture of their own, so the library is not asked on every frame. */
    private val bare = HashSet<String>()

    /** Covers being decoded now, by their key in `pictures`. */
    private val decoding = HashSet<String>()

    /** Pictures let go while they were being decoded. What comes of those is not kept. */
    private val outdated = HashSet<String>()

    /** Albums with no fetched cover on the phone. */
    private val unfetched = HashSet<String>()
    private val fetches = HashMap<String, Fetch>()
    private var misses = Misses()
    private val waiting = ArrayList<Wanted>()
    private var worker: Job? = null

    /** True from when online lookup is switched off until something asks again. */
    private var halted = false

    /** The database could not be reached, and is left alone until then. */
    private var databaseClosedUntil = 0L
    private var databaseClosures = 0

    /** How many times in a row nothing could be reached. */
    private var closures = 0
    /** One request to the database at a time until it is sent; see `turn`. */
    private val line = Mutex()

    /** When the last request to the database was sent, by `now()`. */
    @Volatile private var lastSent = now() - 1100

    /** Called when a cover has arrived, for whoever shows covers outside the views. */
    var onArrival: (() -> Unit)? = null

    init {
        directory.mkdirs()
        val saved = try {
            storedJson.decodeFromString(Misses.serializer(), missesFile.readText())
        } catch (_: Exception) {
            null
        }
        if (saved != null && saved.search == searchVersion) {
            misses = saved
            val now = System.currentTimeMillis()
            for ((key, until) in saved.until) if (until > now) fetches[key] = Fetch.Missing(until)
        }
    }

    private val missesFile: File get() = File(directory, "misses.json")

    private fun hold(image: ImageBitmap, key: String) {
        pictures.hold(image, key)
    }

    /**
     * The picture inside a file. Reading the few kilobytes kept for it is quick and happens here.
     * Decoding it takes milliseconds, enough to make the wheel stutter, so that happens off the
     * main thread and the screen draws again when it is done.
     */
    fun embedded(id: TrackID, read: () -> EmbeddedArtwork?): CoverState {
        observe(arrivals)
        val key = "track/" + id.rawValue
        pictures.image(key)?.let { return CoverState.Ready(it) }
        if (id.rawValue in bare) return CoverState.None
        if (key in decoding) return CoverState.Pending
        val art = read()
        if (art == null) {
            bare.add(id.rawValue)
            return CoverState.None
        }
        decode({ art.bytes }, key) { bare.add(id.rawValue) }
        return CoverState.Pending
    }

    /**
     * Decodes a picture off the main thread and keeps it. `bytes` is read off the main thread too.
     * `failed` runs when it is not a picture.
     */
    private fun decode(bytes: () -> ByteArray?, key: String, failed: () -> Unit) {
        decoding.add(key)
        scope.launch {
            val image = withContext(Dispatchers.Default) { bytes()?.let { picture(it) } }
            decoding.remove(key)
            if (outdated.remove(key)) {
                // The picture it came from is not the one to show any more. Drawing again reads the new one.
                arrivals += 1
                return@launch
            }
            if (image != null) hold(image, key) else failed()
            arrivals += 1
            if (image != null) onArrival?.invoke()
        }
    }

    /**
     * A cover one song of an album has shown, lent to the other songs of that album wherever they
     * came from. It is kept with the covers found online, in memory only.
     */
    fun share(image: ImageBitmap, artist: String, album: String) {
        if (isBlankSpaces(album)) return
        val key = "album/" + coverCacheKey(artist, album)
        if (pictures.image(key) !== image) hold(image, key)
    }

    /**
     * A song's picture changed where it came from. The one decoded before is let go, so it is read
     * again: its own picture first, as always, and otherwise the new one.
     */
    fun refresh(coverFor: TrackID) {
        val key = "track/" + coverFor.rawValue
        pictures.remove(key)
        // The old one may still be on its way, and must not land after the new one.
        if (key in decoding) outdated.add(key)
        found(coverFor)
    }

    /** A cover was found for a track that had none. Whatever shows it draws again. */
    fun found(coverFor: TrackID) {
        bare.remove(coverFor.rawValue)
        arrivals += 1
        onArrival?.invoke()
    }

    /** A cover found earlier, or null while one is looked for. With `fetch` off nothing is requested. */
    fun cover(artist: String, album: String, fetch: Boolean): ImageBitmap? {
        observe(arrivals)
        if (isBlankSpaces(album)) return null
        val key = coverCacheKey(artist, album)
        pictures.image("album/$key")?.let { return it }
        // One fetched before is on the phone. It is read and decoded off the main thread, and
        // nothing is asked online meanwhile.
        if (key !in unfetched) {
            if ("album/$key" in decoding) return null
            val kept = file(key)
            if (kept.isFile) {
                decode({ readOrNull(kept) }, "album/$key") { unfetched.add(key) }
                return null
            }
            unfetched.add(key)
        }
        if (!fetch) return null
        if (fetches[key] == Fetch.Queued) {
            // Asked for ahead of time and now on screen: it goes to the front of the line.
            val place = waiting.indexOfFirst { it.key == key }
            if (place >= 0) waiting.add(waiting.removeAt(place).copy(visible = true))
            return null
        }
        mayAsk(key)?.let { tries ->
            fetches[key] = Fetch.Queued
            waiting.add(Wanted(key, artist, album, tries, visible = true))
            work()
        }
        return null
    }

    /**
     * Looks for covers nothing on screen needs yet. They wait behind any that is on screen. Each
     * pair is an artist and an album, as the Swift's `(artist:, album:)`.
     */
    fun prefetch(albums: List<Pair<String, String>>) {
        for ((artist, album) in albums) {
            if (isBlankSpaces(album)) continue
            val key = coverCacheKey(artist, album)
            if (file(key).exists()) continue
            if (fetches[key] == Fetch.Queued) continue
            val tries = mayAsk(key) ?: continue
            fetches[key] = Fetch.Queued
            waiting.add(0, Wanted(key, artist, album, tries))
        }
        work()
    }

    /** Online lookup was switched off. Nothing more is asked, not even what was half asked. */
    fun stopFetching() {
        halted = true
        for (wanted in waiting) fetches.remove(wanted.key)
        waiting.clear()
    }

    /** How often an album has been asked for and failed, or null when it is not its turn again yet. */
    private fun mayAsk(key: String): Int? {
        val now = System.currentTimeMillis()
        return when (val fetch = fetches[key]) {
            Fetch.Queued -> null
            is Fetch.Missing -> if (fetch.until > now) null else 0
            is Fetch.Failed -> if (fetch.retryAt > now) null else fetch.tries
            null -> 0
        }
    }

    private fun file(key: String): File = File(directory, "$key.jpg")

    /** One album at a time. The one asked for last goes first: it is the one on screen. */
    private fun work() {
        halted = false
        if (worker != null) return
        // Started after it is noted, so a worker that finds nothing to do clears itself after.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            while (true) {
                val wanted = waiting.removeLastOrNull() ?: break
                val found = find(wanted)
                if (halted) {
                    fetches.remove(wanted.key)
                    continue
                }
                if (found == Found.SetAside) {
                    // Back in line behind what is on screen, ahead of what was asked for ahead of time.
                    val at = waiting.indexOfFirst { it.visible }
                    waiting.add(if (at >= 0) at else waiting.size, wanted)
                    continue
                }
                if (found == Found.Closed) {
                    // Everything waits together, longer each time: a minute, two, up to ten.
                    waiting.add(wanted)
                    closures += 1
                    delay(seconds(min(600.0, 60 * 2.0.pow(closures - 1))))
                    continue
                }
                closures = 0
                when (found) {
                    is Found.Cover -> {
                        PageClock.settled()
                        val target = file(wanted.key)
                        withContext(Dispatchers.IO) { writeAtomically(target, found.bytes) }
                        hold(found.image, "album/" + wanted.key)
                        unfetched.remove(wanted.key)
                        fetches.remove(wanted.key)
                        arrivals += 1
                        onArrival?.invoke()
                    }
                    Found.Nothing -> {
                        val until = System.currentTimeMillis() + 14 * 86_400_000L
                        fetches[wanted.key] = Fetch.Missing(until)
                        misses = misses.copy(until = misses.until + (wanted.key to until))
                        val text = storedJson.encodeToString(Misses.serializer(), misses)
                        val target = missesFile
                        withContext(Dispatchers.IO) { writeAtomically(target, text.toByteArray(Charsets.UTF_8)) }
                    }
                    Found.TryLater -> {
                        // Busy or out of reach. It is asked for again by itself, later each time.
                        val wait = min(600.0, 15 * 2.0.pow(wanted.tries))
                        fetches[wanted.key] = Fetch.Failed(wanted.tries + 1, System.currentTimeMillis() + seconds(wait))
                        scope.launch {
                            delay(seconds(wait + 0.5))
                            if (halted || wanted.tries >= 6 || fetches[wanted.key] !is Fetch.Failed) return@launch
                            fetches[wanted.key] = Fetch.Queued
                            waiting.add(0, Wanted(wanted.key, wanted.artist, wanted.album, wanted.tries + 1))
                            work()
                        }
                    }
                    Found.Closed, Found.SetAside -> {}
                }
            }
            worker = null
        }
        worker = job
        job.start()
    }

    /**
     * Tries each search of the database in turn, and for each the matches it gives, until one has
     * a front cover. Then the other catalogue, which also stands in while the database is down.
     */
    private suspend fun find(wanted: Wanted): Found {
        var unanswered = false
        var reached = false
        val tried = HashSet<String>()

        /**
         * A search for an album nobody is looking at makes way, between two questions, for one
         * that is on screen. Without this the one on screen waited behind every question of it.
         */
        fun makeWay(): Boolean = !wanted.visible && waiting.any { it.visible }

        suspend fun cover(among: List<String>): Found? {
            for (id in among) {
                if (!tried.add(id)) continue
                if (halted) return Found.TryLater
                if (makeWay()) return Found.SetAside
                when (val found = front(id)) {
                    is Found.Cover -> return found
                    Found.Nothing -> continue
                    Found.SetAside -> return Found.SetAside
                    Found.TryLater, Found.Closed -> unanswered = true
                }
            }
            return null
        }

        if (databaseClosedUntil > System.currentTimeMillis()) {
            unanswered = true
        } else {
            for (search in coverLookupURLs(wanted.artist, wanted.album)) {
                if (halted) return Found.TryLater
                if (makeWay()) return Found.SetAside
                val reply = ask(search)
                if (reply == null) {
                    unanswered = true
                    databaseClosures += 1
                    databaseClosedUntil = System.currentTimeMillis() + seconds(min(900.0, 60 * 2.0.pow(databaseClosures - 1)))
                    break
                }
                reached = true
                databaseClosures = 0
                val matches = withContext(Dispatchers.Default) { rankCoverMatches(reply, wanted.artist, wanted.album) }
                cover(matches.take(4))?.let { return it }
            }
        }
        if (halted) return Found.TryLater
        if (makeWay()) return Found.SetAside
        val search = catalogueSearchURL(wanted.artist, wanted.album)
        if (search != null) {
            val reply = ask(search)
            val ids = reply?.let { parseCatalogueSearch(it) }
            if (ids != null) {
                reached = true
                val address = catalogueEntriesURL(ids)
                if (address != null) {
                    val entries = ask(address)
                    if (entries != null) {
                        val matches = withContext(Dispatchers.Default) { rankCatalogueMatches(entries, ids, wanted.artist, wanted.album) }
                        cover(matches.take(3))?.let { return it }
                    } else {
                        unanswered = true
                    }
                }
            } else {
                unanswered = true
            }
        }
        if (!reached) return Found.Closed
        return if (unanswered) Found.TryLater else Found.Nothing
    }

    /**
     * The front cover of a release group, in the first size the archive has. The archive drops
     * connections when it is busy, so each is tried again before the next.
     */
    private suspend fun front(id: String): Found {
        val missing = HashSet<String>()
        for (address in coverImageURLs(id)) {
            for (attempt in 1..3) {
                if (halted) return Found.TryLater
                val reply = tryOrNull { Requests.data(address, headers = request(), timeout = 25.0) }
                if (reply != null) {
                    if (reply.status == 200) {
                        val image = withContext(Dispatchers.Default) { picture(reply.body) }
                        if (image != null) {
                            // Kept at the size the screen shows it. The archive's own can be many megabytes.
                            val kept = withContext(Dispatchers.Default) {
                                EmbeddedArtwork.of("", reply.body)?.let { shrunkCover(it).bytes } ?: reply.body
                            }
                            return Found.Cover(kept, image)
                        }
                    }
                    if (reply.status == 404) {
                        missing.add(address.substringAfterLast('/'))
                        break
                    }
                }
                delay(attempt * 800L)
            }
            // Neither at the usual size nor in full: there is no front cover.
            if (missing.contains("front-500") && missing.contains("front")) return Found.Nothing
        }
        return Found.TryLater
    }

    /**
     * One search, in its turn. The database answers 503 when it is busy, which is often, so that
     * is asked again a few times before giving up. Null means it could not be reached.
     */
    private suspend fun ask(url: String): ByteArray? {
        for (attempt in 1..3) {
            val sent = turn()
            val reply = try {
                if (halted && artists.values.none { it == ArtistState.Searching }) return null
                tryOrNull { Requests.data(url, headers = request(), timeout = 12.0, onSent = sent) }
            } finally {
                sent()
            }
            if (reply != null) {
                if (reply.status == 200) return reply.body
                // A refused question has no answer to wait for. It counts as no match.
                if (reply.status != 503 && reply.status != 429 && reply.status < 500) return ByteArray(0)
            }
            delay(attempt * 2000L)
        }
        return null
    }

    /**
     * Waits for this request's place in line: one a second to the database, whoever is asking.
     * The second is counted from when the one before was actually sent, not from when it set off:
     * a first request spends part of its turn opening the connection, and the next, which reuses
     * it, then arrived as little as 1.01 s after it, or less on a slow network. Hands back what
     * to call once this request is sent; calling it again does nothing.
     */
    private suspend fun turn(): () -> Unit {
        line.lock()
        try {
            val wait = lastSent + 1100 - now()
            if (wait > 0) delay(wait)
        } catch (stopped: Throwable) {
            line.unlock()
            throw stopped
        }
        val released = AtomicBoolean(false)
        return {
            if (released.compareAndSet(false, true)) {
                lastSent = now()
                line.unlock()
            }
        }
    }

    /** Milliseconds on a clock that does not jump. */
    private fun now(): Long = System.nanoTime() / 1_000_000

    fun findArtist(name: String, again: Boolean = false) {
        val state = artists[name]
        if (state != null && (!again || state == ArtistState.Searching)) return
        if (state is ArtistState.Found) return
        val url = artistLookupURL(name)
        if (url == null) {
            artists = artists + (name to ArtistState.Unknown)
            return
        }
        artists = artists + (name to ArtistState.Searching)
        scope.launch {
            val data = ask(url)
            if (data == null) {
                artists = artists + (name to ArtistState.Unreachable)
                return@launch
            }
            val info = withContext(Dispatchers.Default) { parseArtistInfo(data) }
            artists = artists + (name to (info?.let { ArtistState.Found(it) } ?: ArtistState.Unknown))
        }
    }

    /** The header MusicBrainz asks every client to send: the app's name and version, and where to find out about it. */
    private fun request(): List<Pair<String, String>> = listOf("User-Agent" to "1Pod/$version ( https://1pod.app )")

    companion object {
        /** Raised when the search gets better, so albums it missed before are asked for again. */
        private const val searchVersion = 4

        /**
         * A picture at the size the screen shows it: scaled to fit `maxPixel` on its longer side,
         * never enlarged, and turned upright as its EXIF says. Decoded here and now, so call it off
         * the main thread.
         */
        fun picture(data: ByteArray, maxPixel: Int = 600): ImageBitmap? = decoder(data, maxPixel)

        /** What [picture] decodes with. The JVM tests, which have no Android decoders, put their own here. */
        internal var decoder: (ByteArray, Int) -> ImageBitmap? = ::decodeOnPhone
    }
}

/** Android's decoders, which read JPEG, PNG, WebP, GIF, BMP, HEIF and AVIF. */
private fun decodeOnPhone(data: ByteArray, maxPixel: Int): ImageBitmap? = try {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
        val longer = max(info.size.width, info.size.height)
        if (longer > maxPixel) {
            val ratio = maxPixel.toDouble() / longer
            decoder.setTargetSize(
                max(1, (info.size.width * ratio).roundToInt()),
                max(1, (info.size.height * ratio).roundToInt()),
            )
        }
        // In ordinary memory, so whatever draws it can read it, and decoded in full now.
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    bitmap.prepareToDraw()
    bitmap.asImageBitmap()
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}

// MARK: Requests

/**
 * What a server answered: its status, its body (the error page's for a failure), where the
 * answer came from after any redirect, and what kind of thing it says it sent.
 */
internal class WebReply(val status: Int, val body: ByteArray, val url: String, val contentType: String?)

/** How an answer begins: as `WebReply`, with its headers and the first bytes of its body. */
internal class WebStart(
    val status: Int,
    val url: String,
    val contentType: String?,
    /** Null when the server does not say. */
    val byteLength: Long?,
    private val headers: Map<String?, List<String>>,
    val head: ByteArray,
) {
    val names: List<String> get() = headers.keys.filterNotNull()

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.lastOrNull()
}

/**
 * Every request the app sends goes through here: to the listener's Nextcloud, music server and
 * Audiobookshelf, a radio station, the podcast directory and feeds, the radio directory, the
 * Internet Archive, an address the listener adds, and, with Online lookup on, MusicBrainz,
 * Wikidata and the Cover Art Archive. HTTPS only, with no cache and no cookies.
 * `timeout` is in seconds of waiting with nothing arriving, as `URLRequest.timeoutInterval` is.
 * A request is stopped when the coroutine that sent it is cancelled.
 *
 * A request with a name and password for one host, such as a private podcast's, may be sent on to
 * another. The login stays home: it goes to the host it was meant for and to no other, as the
 * iPhone's LoginStaysHome has it.
 */
internal object Requests {
    private val io = Dispatchers.IO.asExecutor()

    /**
     * A connection set up but not opened. Anything but an HTTPS address is refused. With
     * `sameServer`, or a login among its headers, it follows no redirect by itself: `follow` does.
     */
    fun open(
        address: String,
        method: String = "GET",
        headers: List<Pair<String, String>> = emptyList(),
        timeout: Double = 60.0,
        sameServer: Boolean = false,
    ): HttpURLConnection {
        val url = URL(address)
        // The address can carry a token, so it is not repeated in the error.
        if (!url.protocol.equals("https", ignoreCase = true)) throw IOException("Only HTTPS addresses are asked.")
        val connection = url.openConnection() as HttpURLConnection
        connection.useCaches = false
        connection.instanceFollowRedirects = !sameServer && !hasLogin(headers)
        val millis = (timeout * 1000).toInt()
        connection.connectTimeout = millis
        connection.readTimeout = millis
        setMethod(connection, method)
        for ((name, value) in headers) connection.setRequestProperty(name, value)
        return connection
    }

    /**
     * Runs the blocking part of a request on an I/O thread. Cancelling the coroutine closes the
     * connection, which ends whatever it was waiting for.
     */
    suspend fun <T> blocking(connection: HttpURLConnection, work: () -> T): T = blocking(AtomicReference(connection), work)

    /** As `blocking`, closing whichever connection `latest` holds when the coroutine is cancelled. */
    private suspend fun <T> blocking(latest: AtomicReference<HttpURLConnection>, work: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { latest.get().disconnect() }
            io.execute { continuation.resumeWith(runCatching(work)) }
        }

    /**
     * A request and the whole of its answer, whatever its status. Throws for an answer that could
     * not be had at all. With `limit`, a body longer than that throws too, or with `cut` is cut there.
     */
    suspend fun data(
        address: String,
        method: String = "GET",
        headers: List<Pair<String, String>> = emptyList(),
        body: ByteArray? = null,
        timeout: Double = 60.0,
        limit: Int = Int.MAX_VALUE,
        cut: Boolean = false,
        /** For the listener's own server: a redirect is followed only on that server. */
        sameServer: Boolean = false,
        /** Told, on the I/O thread, once the connection is open and the request is about to go out. */
        onSent: (() -> Unit)? = null,
    ): WebReply {
        val first = open(address, method, headers, timeout, sameServer)
        val latest = AtomicReference(first)
        return blocking(latest) {
            try {
                if (onSent != null) {
                    first.connect()
                    onSent()
                }
                if (body != null) write(first, body)
                val connection = follow(first, latest, address, method, headers, body, timeout, sameServer)
                val status = connection.responseCode
                val stream = if (status >= 400) connection.errorStream else connection.inputStream
                val bytes = stream?.use { read(it, limit, cut) } ?: ByteArray(0)
                WebReply(status, bytes, connection.url.toString(), connection.contentType)
            } catch (failure: Exception) {
                latest.get().disconnect()
                throw failure
            }
        }
    }

    /** A request made by the rules in core, sent as it says. `agent` is the name the app goes by there. */
    suspend fun data(request: ServerRequest, agent: Pair<String, String>, timeout: Double, sameServer: Boolean = true): WebReply =
        data(request.url, request.method, request.headers.toList() + agent, request.body, timeout, sameServer = sameServer)

    /**
     * What an address answers with, and no more of the answer than its first `count` bytes. The
     * connection is closed then: a radio station would go on for ever.
     */
    suspend fun start(of: String, headers: List<Pair<String, String>>, timeout: Double, count: Int): WebStart {
        val first = open(of, "GET", headers, timeout)
        val latest = AtomicReference(first)
        return blocking(latest) {
            try {
                val connection = follow(first, latest, of, "GET", headers, null, timeout, sameServer = false)
                val status = connection.responseCode
                val head = java.io.ByteArrayOutputStream()
                if (status < 400) {
                    try {
                        val input = connection.inputStream
                        val buffer = ByteArray(count)
                        while (head.size() < count) {
                            val read = input.read(buffer, 0, count - head.size())
                            if (read < 0) break
                            head.write(buffer, 0, read)
                        }
                    } catch (_: IOException) {
                        // What arrived before the connection broke is read.
                    }
                }
                WebStart(status, connection.url.toString(), connection.contentType, connection.contentLengthLong.takeIf { it > 0 }, connection.headerFields, head.toByteArray())
            } finally {
                latest.get().disconnect()
            }
        }
    }

    /**
     * A request whose answer, when it is a success, goes straight to `to`, however large it is:
     * written beside it and moved there when it is complete. Hands back the status. `progress` is
     * told the bytes so far and the bytes expected, -1 when the server does not say, on the I/O thread.
     */
    suspend fun download(
        address: String,
        to: File,
        headers: List<Pair<String, String>> = emptyList(),
        timeout: Double = 60.0,
        /** For the listener's own server: a redirect is followed only on that server. */
        sameServer: Boolean = false,
        progress: ((Long, Long) -> Unit)? = null,
    ): Int {
        val first = open(address, "GET", headers, timeout, sameServer)
        val latest = AtomicReference(first)
        return blocking(latest) {
            try {
                val connection = follow(first, latest, address, "GET", headers, null, timeout, sameServer)
                val status = connection.responseCode
                if (status !in 200..299) {
                    connection.errorStream?.close()
                    return@blocking status
                }
                val expected = connection.contentLengthLong
                to.parentFile?.mkdirs()
                val partial = File(to.parentFile, to.name + ".part")
                try {
                    connection.inputStream.use { input ->
                        FileOutputStream(partial).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var written = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                out.write(buffer, 0, count)
                                written += count
                                progress?.invoke(written, expected)
                            }
                            out.fd.sync()
                        }
                    }
                    if (!partial.renameTo(to)) throw IOException("Could not keep the download.")
                } finally {
                    if (partial.exists()) partial.delete()
                }
                status
            } catch (failure: Exception) {
                latest.get().disconnect()
                throw failure
            }
        }
    }

    private val redirects = setOf(301, 302, 303, 307, 308)

    private fun hasLogin(headers: List<Pair<String, String>>): Boolean = headers.any { it.first.equals("Authorization", ignoreCase = true) }

    /**
     * Follows redirects by hand where it matters who is asked next. With `sameServer`, only to
     * HTTPS on the host `address` names, as the iPhone's SameServerRedirects does; at most five,
     * then the answer is what it is. A redirect anywhere else throws, so the password or token a
     * request carries for the listener's server goes to that server and nowhere else.
     *
     * A login for any other host stays home, as LoginStaysHome has it: a podcast's feed may send
     * the app on to wherever its files are, and only the host the login is for is given it. Never on
     * to plain HTTP: `open` refuses that. A request with neither has followed them already.
     */
    private fun follow(
        first: HttpURLConnection,
        latest: AtomicReference<HttpURLConnection>,
        address: String,
        method: String,
        headers: List<Pair<String, String>>,
        body: ByteArray?,
        timeout: Double,
        sameServer: Boolean,
    ): HttpURLConnection {
        if (!sameServer && !hasLogin(headers)) return first
        val home = URL(address).host
        var connection = first
        var verb = method
        var payload = body
        repeat(if (sameServer) 5 else 20) {
            val status = connection.responseCode
            if (status !in redirects) return connection
            val location = connection.getHeaderField("Location") ?: return connection
            val next = try {
                URL(connection.url, location).toString()
            } catch (_: MalformedURLException) {
                null
            }
            connection.disconnect()
            if (next == null || sameServer && !sameServer(next, address)) throw IOException("The server sent the request to another address.")
            val sent = if (URL(next).host.equals(home, ignoreCase = true)) headers else headers.filterNot { it.first.equals("Authorization", ignoreCase = true) }
            // As HttpURLConnection does: after a 303, or a 301 or 302 answering a POST, the new address is asked with GET.
            if (status == 303 || (status == 301 || status == 302) && verb == "POST") {
                verb = "GET"
                payload = null
            }
            connection = open(next, verb, sent, timeout, sameServer)
            connection.instanceFollowRedirects = false
            latest.set(connection)
            if (payload != null) write(connection, payload)
        }
        return connection
    }

    private fun write(connection: HttpURLConnection, body: ByteArray) {
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
    }

    private fun read(stream: InputStream, limit: Int, cut: Boolean): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val room = if (limit == Int.MAX_VALUE) buffer.size else min(buffer.size, limit - out.size() + 1)
            if (room <= 0) break
            val count = stream.read(buffer, 0, room)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > limit) {
                if (cut) return out.toByteArray().copyOf(limit)
                throw IOException("The answer is larger than asked for.")
            }
        }
        return out.toByteArray()
    }

    /**
     * HttpURLConnection takes only plain HTTP's methods, and Nextcloud lists a folder with WebDAV's
     * PROPFIND. Android's connection sends whatever its `method` field holds, so the method is put
     * there: the field is part of the public API, for subclasses. An HTTPS connection hands
     * everything to an HTTP connection inside it, so it goes there too. When the connection still
     * says another method, the request is not sent at all.
     */
    private fun setMethod(connection: HttpURLConnection, method: String) {
        try {
            connection.requestMethod = method
        } catch (refused: ProtocolException) {
            try {
                force(connection, method, depth = 0)
            } catch (_: Exception) {
                throw refused
            }
            if (connection.requestMethod != method) throw refused
        }
    }

    private fun force(connection: HttpURLConnection, method: String, depth: Int) {
        var type: Class<*>? = connection.javaClass
        while (depth < 2 && type != null && type != HttpURLConnection::class.java) {
            for (field in type.declaredFields) {
                if (!HttpURLConnection::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                (field.get(connection) as? HttpURLConnection)?.takeIf { it !== connection }?.let { force(it, method, depth + 1) }
            }
            type = type.superclass
        }
        val field = HttpURLConnection::class.java.getDeclaredField("method")
        field.isAccessible = true
        field.set(connection, method)
    }
}

// MARK: Helpers shared by the four ported files

/** The scope each of the ported classes runs its work on: the main thread, as the Swift's main actor. */
internal fun mainScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Swift's `try?` around a suspending call: null for any failure, but cancelling still cancels. */
internal suspend fun <T> tryOrNull(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** Reads a value so that whoever drew it draws again when it changes, as `_ = arrivals` does. */
@Suppress("UNUSED_PARAMETER")
internal fun observe(value: Int) {}

internal fun seconds(value: Double): Long = (value * 1000).toLong()

/** Empty once spaces and tabs are trimmed: Swift's `trimmingCharacters(in: .whitespaces).isEmpty`. */
internal fun isBlankSpaces(text: String): Boolean = trimmingSpaces(text).isEmpty()

/** Swift's `trimmingCharacters(in: .whitespaces)`: tabs and the Unicode space separators, not newlines. */
internal fun trimmingSpaces(text: String): String = text.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }

/** Swift's `String.count`: characters as a reader sees them, not UTF-16 units. */
internal fun characterCount(text: String): Int {
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(text)
    var count = 0
    while (boundaries.next() != BreakIterator.DONE) count += 1
    return count
}

/** Swift's `removeLast()` on a string: the last character as a reader sees it. */
internal fun droppingLastCharacter(text: String): String {
    if (text.isEmpty()) return text
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(text)
    boundaries.last()
    return text.substring(0, max(0, boundaries.previous()))
}

internal fun readOrNull(file: File): ByteArray? = try {
    file.readBytes()
} catch (_: Exception) {
    null
}

/** Writes a file beside its place and moves it there, as `Data.write(options: .atomic)` does. */
internal fun writeAtomically(file: File, bytes: ByteArray) {
    try {
        file.parentFile?.mkdirs()
        val temporary = File.createTempFile(".write", ".tmp", file.parentFile)
        try {
            FileOutputStream(temporary).use { it.write(bytes) }
            if (!temporary.renameTo(file)) temporary.delete()
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    } catch (_: IOException) {
    }
}

private fun appVersion(context: Context): String = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
} catch (_: Exception) {
    "1.0"
}

// MARK: Screens

/**
 * A query line, what it finds, and a strip of keys the wheel walks. Tapping the query line brings
 * up the system keyboard instead. `index` 0 is the key strip; results start at 1.
 */
@Composable
fun SearchScreen(
    metrics: LCDMetrics,
    accent: LCDAccent,
    placeholder: String,
    query: String,
    keyIndex: Int,
    index: Int,
    results: List<LCDRow>,
    note: String,
    /** Finds a row's cover as the row is drawn. */
    drawn: (LCDRow) -> LCDRow = { it },
    onQueryTap: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val m = metrics
    val typing = index == 0
    val visible = max(1, m.rows - 2)
    val top = LCDMetrics.window(previous = max(0, index - visible), selection = max(0, index - 1), visible = visible, count = results.size)
    with(m.density) {
        Column(Modifier.size(m.body.width.toDp(), m.body.height.toDp())) {
            LCDButton(
                onClick = onQueryTap,
                modifier = Modifier
                    .height(m.row.toDp())
                    .padding(horizontal = (4 * m.unit).toDp())
                    .semantics {
                        contentDescription = placeholder
                        stateDescription = query
                    },
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height((m.row - m.points(4f)).toDp())
                        .align(Alignment.Center)
                        .background(Color.White.copy(alpha = 0.75f))
                        .strokeBorder(if (typing) Theme.selection(accent) else Theme.lcdRule, m.points(1.5f))
                        .padding(horizontal = (8 * m.unit).toDp()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy((6 * m.unit).toDp()),
                ) {
                    Canvas(Modifier.size((12 * m.unit).toDp())) { drawMagnifier(Theme.lcdSecondary, 1.8f * m.unit) }
                    HeadTruncatedText(
                        query.ifEmpty { placeholder },
                        m.lcd(m.row * 0.56f).copy(color = if (query.isEmpty()) Theme.lcdSecondary else Theme.lcdInk),
                        Modifier.weight(1f, fill = false),
                    )
                    if (typing) {
                        var lit by remember { mutableStateOf(true) }
                        LaunchedEffect(Unit) {
                            while (true) {
                                delay(500)
                                lit = !lit
                            }
                        }
                        Box(
                            Modifier
                                .size((2 * m.unit).toDp(), (m.row * 0.6f).toDp())
                                .alpha(if (lit) 1f else 0f)
                                .background(Theme.selection(accent)),
                        )
                    }
                    Spacer(Modifier.weight(0.0001f))
                }
            }
            for (slot in top until min(results.size, top + visible)) {
                LCDButton(onClick = { onPick(slot) }, modifier = Modifier.height(m.row.toDp())) {
                    LCDRowView(drawn(results[slot]), selected = index == slot + 1, accent = accent, metrics = m)
                }
            }
            if (results.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = (10 * m.unit).toDp()), contentAlignment = Alignment.Center) {
                    BasicText(note, style = m.lcd(12.5f * m.unit, strong = false).copy(color = Theme.lcdSecondary, textAlign = TextAlign.Center))
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            KeyStrip(m, accent, keyIndex, typing)
        }
    }
}

@Composable
private fun KeyStrip(m: LCDMetrics, accent: LCDAccent, keyIndex: Int, typing: Boolean) {
    val keys = SearchKeys.all
    val cursor = min(max(keyIndex, 0), keys.size - 1)
    val shown = 13
    val cell = m.body.width / shown
    with(m.density) {
        Row(
            Modifier
                .size(m.body.width.toDp(), m.row.toDp())
                .alpha(if (typing) 1f else 0.55f)
                .background(Theme.lcdTitle.copy(alpha = 0.8f))
                .drawWithContent {
                    drawContent()
                    drawRect(Theme.lcdRule, size = Size(size.width, m.points(1f)))
                }
                .clearAndSetSemantics {},
        ) {
            for (offset in -(shown / 2)..(shown / 2)) {
                val slot = ((cursor + offset) % keys.size + keys.size) % keys.size
                val center = offset == 0
                Box(
                    Modifier
                        .size(cell.toDp(), m.row.toDp())
                        .drawBehind {
                            if (center) {
                                drawRect(if (typing) Theme.selection(accent) else Theme.lcdRule)
                                drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.3f), Color.Transparent, Color.Black.copy(alpha = 0.12f))))
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val ink = if (center && typing) Color.White else Theme.lcdInk.copy(alpha = (1 - abs(offset) * 0.11f))
                    BasicText(keys[slot], style = m.lcd(m.row * 0.56f).copy(color = ink), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** A line that keeps its end in sight: too long, it loses its start behind an ellipsis, as SwiftUI's `.truncationMode(.head)`. */
@Composable
private fun HeadTruncatedText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val room = constraints.maxWidth
        val shown = remember(text, style, room) {
            if (room == Constraints.Infinity || measurer.measure(text, style, softWrap = false, maxLines = 1).size.width <= room) {
                text
            } else {
                var start = 0
                var fitted = "…"
                while (start < text.length) {
                    start = text.offsetByCodePoints(start, 1)
                    val candidate = "…" + text.substring(start)
                    if (measurer.measure(candidate, style, softWrap = false, maxLines = 1).size.width <= room) {
                        fitted = candidate
                        break
                    }
                }
                fitted
            }
        }
        BasicText(shown, style = style, maxLines = 1, softWrap = false)
    }
}

/** The magnifying glass before the query: SF Symbols' "magnifyingglass" on the iPhone. */
private fun DrawScope.drawMagnifier(color: Color, line: Float) {
    val radius = size.minDimension * 0.33f
    val center = Offset(size.width * 0.42f, size.height * 0.42f)
    drawCircle(color, radius, center, style = Stroke(line))
    val reach = radius * 0.7071f
    drawLine(color, Offset(center.x + reach, center.y + reach), Offset(size.width - line / 2, size.height - line / 2), strokeWidth = line * 1.2f, cap = StrokeCap.Round)
}

/** What is known about an artist, and how much of them is in the collection. */
@Composable
fun ArtistInfoScreen(model: AppModel, name: String, metrics: LCDMetrics) {
    val m = metrics
    val key = nameKey(name)
    val songs = model.tracks.filter { nameKey(it.artist) == key }
    val albums = songs.map { it.album }.filter { it.isNotEmpty() }.map(::nameKey).toSet().size
    with(m.density) {
        Column(
            Modifier
                .size(m.body.width.toDp(), m.body.height.toDp())
                .padding(horizontal = (12 * m.unit).toDp(), vertical = (9 * m.unit).toDp()),
            verticalArrangement = Arrangement.spacedBy((5 * m.unit).toDp()),
        ) {
            BasicText(
                shownArtist(name),
                style = m.lcd(19 * m.unit).copy(color = Theme.lcdInk),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = pixelsToSp(19 * m.unit * 1.09f * 0.7f, m.density), maxFontSize = pixelsToSp(19 * m.unit * 1.09f, m.density)),
            )
            BasicText(
                "${songs.size} ${if (songs.size == 1) "song" else "songs"} · $albums ${if (albums == 1) "album" else "albums"} here",
                style = m.lcd(12.5f * m.unit, strong = false).copy(color = Theme.lcdSecondary),
            )
            Box(Modifier.fillMaxWidth().height(m.points(1f).toDp()).background(Theme.lcdRule))
            ArtistDetails(model, name, m)
        }
    }
}

@Composable
private fun ArtistDetails(model: AppModel, name: String, m: LCDMetrics) {
    if (!model.navigation.settings.lookup) {
        ArtistNote("Artist details come from an online music database. Turn on Online lookup in Settings, Advanced to fetch them.", m)
        return
    }
    when (val state = model.lookup.artists[name]) {
        is Lookup.ArtistState.Found -> {
            val info = state.info
            with(m.density) {
                Column(verticalArrangement = Arrangement.spacedBy((4 * m.unit).toDp())) {
                    ArtistFact("Kind", listOf(info.kind, info.note).filter { it.isNotEmpty() }.joinToString(", "), m)
                    ArtistFact("From", info.area, m)
                    ArtistFact("Active", if (info.began.isEmpty()) "" else info.began + "–" + info.ended, m)
                    ArtistFact("Style", info.tags.joinToString(", "), m)
                    BasicText(
                        "Source: MusicBrainz",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = pixelsToSp(9.5f * m.unit, m.density),
                            color = Theme.lcdSecondary,
                        ),
                        modifier = Modifier.padding(top = (2 * m.unit).toDp()),
                    )
                }
            }
        }
        Lookup.ArtistState.Unknown -> ArtistNote("No confident match for this artist.", m)
        Lookup.ArtistState.Unreachable -> ArtistNote("Could not reach the database. Press the center to try again.", m)
        Lookup.ArtistState.Searching, null -> ArtistNote("Looking up…", m)
    }
}

@Composable
private fun ArtistFact(label: String, value: String, m: LCDMetrics) {
    if (value.isEmpty()) return
    with(m.density) {
        Row(horizontalArrangement = Arrangement.spacedBy((8 * m.unit).toDp())) {
            BasicText(label, style = m.lcd(11.5f * m.unit).copy(color = Theme.lcdSecondary), modifier = Modifier.width((44 * m.unit).toDp()).alignByBaseline())
            BasicText(value, style = m.lcd(13.5f * m.unit, strong = false).copy(color = Theme.lcdInk), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.alignByBaseline())
        }
    }
}

@Composable
private fun ArtistNote(text: String, m: LCDMetrics) {
    BasicText(text, style = m.lcd(12.5f * m.unit, strong = false).copy(color = Theme.lcdSecondary))
}

/**
 * What the app is, what it does with data, and whose work it shows: the metal housing is Michał
 * Sulik's photograph under CC BY 3.0, and the type is Source Sans 3 under the SIL OFL 1.1, as
 * CREDITS.md says. The credit has to stay here.
 */
@Composable
fun AboutScreen(metrics: LCDMetrics) {
    val m = metrics
    val context = LocalContext.current
    val version = remember(context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName ?: ""} (${info.longVersionCode})"
        } catch (_: Exception) {
            ""
        }
    }
    with(m.density) {
        Column(
            Modifier
                .size(m.body.width.toDp(), m.body.height.toDp())
                .padding(horizontal = (12 * m.unit).toDp(), vertical = (8 * m.unit).toDp()),
            verticalArrangement = Arrangement.spacedBy((4 * m.unit).toDp()),
        ) {
            Row(Modifier.fillMaxWidth()) {
                BasicText(
                    "1Pod",
                    style = TextStyle(fontFamily = Fonts.lcd, fontWeight = FontWeight.Bold, fontSize = pixelsToSp(24 * m.unit, m.density), color = Theme.lcdInk),
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(Modifier.weight(1f))
                BasicText(
                    version,
                    style = m.lcd(11.5f * m.unit, strong = false).monospacedDigit().copy(color = Theme.lcdSecondary),
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Box(Modifier.fillMaxWidth().height(m.points(1f).toDp()).background(Theme.lcdRule))
            AboutLine("Your music stays on this phone. No account, no ads, no analytics. Nothing about you is collected.", m, ink = true)
            AboutLine("Podcasts, Radio, LibriVox, Live & Free Music, links you add, Online lookup and your Accounts reach those services and your own servers, and only when you use them or have switched them on.", m)
            AboutLine("Metal housing photograph by Michał Sulik, CC BY 3.0, cropped and regraded. Type: Source Sans 3, SIL OFL 1.1.", m)
            AboutLine("An independent project. Not made by or connected with Apple.", m)
        }
    }
}

@Composable
private fun AboutLine(text: String, m: LCDMetrics, ink: Boolean = false) {
    BasicText(text, style = m.lcd(10.5f * m.unit, strong = false).copy(color = if (ink) Theme.lcdInk else Theme.lcdSecondary))
}
