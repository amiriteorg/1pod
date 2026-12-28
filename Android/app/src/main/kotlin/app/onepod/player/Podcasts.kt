package app.onepod.player

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.onepod.core.DownloadLine
import app.onepod.core.FeedLogin
import app.onepod.core.PodcastEpisode
import app.onepod.core.PodcastFeed
import app.onepod.core.PodcastRef
import app.onepod.core.PodcastShow
import app.onepod.core.TrackID
import app.onepod.core.coverCacheKey
import app.onepod.core.episodeFileName
import app.onepod.core.episodesKeepingDownloads
import app.onepod.core.parsePodcastFeed
import app.onepod.core.parsePodcastSearch
import app.onepod.core.podcastSearchURL
import app.onepod.core.secureURL
import app.onepod.core.standardCompare
import app.onepod.core.storedJson
import java.io.File
import java.net.URL
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

// Ported from iOS/1Pod/Podcasts.swift.

/**
 * Podcasts are the one part of the player that uses the network, and only when asked:
 * a directory search, a feed refresh, or an episode download. A downloaded episode is
 * handed to the library and from then on is an owned file like any other. A feed that asks for a
 * name and password is sent them, and they go to no other host. Runs on the main thread.
 */
class PodcastLibrary internal constructor(
    root: File,
    /** Where downloads are put while they are under way: the phone's temporary files. */
    temporary: File,
    keychain: Keychain,
    /** Whether the phone is on a network that costs nothing by the megabyte, such as Wi-Fi. */
    private val unmetered: () -> Boolean,
    private val scope: CoroutineScope,
) {
    constructor(context: Context, root: File) : this(root, File(context.cacheDir, "tmp"), Keychain.of(context), unmetered(context), mainScope())

    var subscriptions by mutableStateOf<List<PodcastShow>>(emptyList())
        private set
    var episodes by mutableStateOf<Map<String, List<PodcastEpisode>>>(emptyMap())
        private set
    var loading by mutableStateOf<Set<String>>(emptySet())
        private set
    var failed by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Shows whose feed asked for a name and password, or did not take the ones it was given. */
    var locked by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * Episodes that are not on the phone but were heard, or marked so; and those taken off the
     * phone before they were heard. Neither is fetched again by itself.
     */
    var heard by mutableStateOf<Set<String>>(emptySet())
        private set
    var letGo by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Names and passwords of private feeds, by feed. Kept in the keychain. */
    private var logins by mutableStateOf<Map<String, FeedLogin>>(emptyMap())
    private val loginItem = KeychainItem(keychain, "app.1pod.player.feeds", MapSerializer(String.serializer(), FeedLogin.serializer()))
    var progress by mutableStateOf<Map<String, Double>>(emptyMap())
        private set
    var owned by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** Show covers that have been fetched, by feed. */
    var covers by mutableStateOf<Map<String, ImageBitmap>>(emptyMap())
        private set
    private var coverAddress by mutableStateOf<Map<String, String>>(emptyMap())
    private var showOfTrack by mutableStateOf<Map<String, String>>(emptyMap())

    /** Name and author of every show met so far, by feed. */
    private var known by mutableStateOf<Map<String, PodcastShow>>(emptyMap())

    /** The feed's title for each downloaded episode. Kept here because a feed drops old episodes. */
    private var titleOfTrack by mutableStateOf<Map<String, String>>(emptyMap())

    /** Called when a show with downloaded episodes gets a new name or author. */
    var onLabelsChanged: (() -> Unit)? = null

    private var typed by mutableStateOf("")
    var query: String
        get() = typed
        set(value) {
            if (value != typed) {
                typed = value
                searchSoon()
            }
        }
    var results by mutableStateOf<List<PodcastShow>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var searchNote by mutableStateOf("")
        private set
    var keyIndex by mutableIntStateOf(SearchKeys.start)

    /** Called when a show's cover has arrived. */
    var onCover: (() -> Unit)? = null

    /**
     * Called on the main thread with the episode, its show, and the downloaded file. The file is
     * deleted when it returns. The last says whether somebody asked for it.
     */
    var onDownloaded: ((PodcastEpisode, PodcastRef, File, Boolean) -> Unit)? = null
    var onFailed: ((PodcastEpisode) -> Unit)? = null

    /** Called when a show's episodes have been read from its feed. */
    var onRefreshed: ((PodcastRef) -> Unit)? = null

    /** Downloads nobody pressed for. One that fails says nothing and is tried another time. */
    private val unasked = HashSet<String>()

    private val file = File(root, "podcasts.json")
    private val scratch = File(temporary, "1Pod-podcasts")
    private val coverFolder = File(root, "PodcastCovers")
    private val coverAsked = HashSet<String>()

    /** Show covers that could not be fetched: how many times, and when last. Asked again later, each time later. */
    private val coverFailures = HashMap<String, CoverFailure>()
    private class CoverFailure(val count: Int, val at: Long)

    /** Goes up when a cover that failed may be asked for again, so whatever shows it draws again and asks. */
    private var coverRetries by mutableIntStateOf(0)

    /** Covers read back from the phone. Not observed: they are found while a view is being drawn. */
    private val kept = HashMap<String, ImageBitmap>()

    /** The files of covers that are shown but not kept on the phone, for when their show is. */
    private val loose = HashMap<String, ByteArray>()
    private var searchTask: Job? = null

    /** When each feed was last read, in milliseconds since 1970. */
    private val refreshed = HashMap<String, Long>()
    private val downloader by lazy { Downloader(scope) { handle(it) } }

    /**
     * Episodes chosen for download, in the order chosen. Three download at once and the rest wait
     * their turn, as on the iPhone, where the system lets four connections to one server run at
     * once and a download kept waiting behind them for longer than its timeout failed unstarted.
     */
    private var line by mutableStateOf(DownloadLine<Pair<PodcastEpisode, PodcastRef>>(lanes = 3))

    @Serializable
    private data class Saved(
        val subscriptions: List<PodcastShow> = emptyList(),
        val episodes: Map<String, List<PodcastEpisode>> = emptyMap(),
        val owned: Map<String, String> = emptyMap(),
        val coverAddress: Map<String, String>? = null,
        val showOfTrack: Map<String, String>? = null,
        val known: Map<String, PodcastShow>? = null,
        val titleOfTrack: Map<String, String>? = null,
        val heard: List<String>? = null,
        val letGo: List<String>? = null,
    )

    /** The feed's title for a downloaded episode and the show it came from: Swift's `(title:, show:)`. */
    data class Label(val title: String?, val show: PodcastShow?)

    init {
        // What a download left as it was stopped, or as the app was, is let go.
        scratch.deleteRecursively()
        scratch.mkdirs()
        coverFolder.mkdirs()
        val saved = try {
            storedJson.decodeFromString(Saved.serializer(), file.readText())
        } catch (_: Exception) {
            null
        }
        if (saved != null) {
            subscriptions = saved.subscriptions
            episodes = saved.episodes
            owned = saved.owned
            coverAddress = saved.coverAddress ?: emptyMap()
            val showOf = (saved.showOfTrack ?: emptyMap()).toMutableMap()
            val knownShows = (saved.known ?: emptyMap()).toMutableMap()
            titleOfTrack = saved.titleOfTrack ?: emptyMap()
            heard = saved.heard?.toSet() ?: emptySet()
            letGo = saved.letGo?.toSet() ?: emptySet()
            for (show in subscriptions) if (knownShows[show.feed] == null) knownShows[show.feed] = show
            // Downloads made before shows were recorded: find each one's show from the cached feeds.
            for ((episode, track) in owned) {
                if (showOf[track] != null) continue
                episodes.entries.firstOrNull { entry -> entry.value.any { it.id == episode } }?.let { showOf[track] = it.key }
            }
            showOfTrack = showOf
            known = knownShows
            // Downloads their feed dropped before such were kept in its list. Their own address is
            // gone, so the feed's stands in: nothing is fetched from it while the episode is here.
            for ((episode, track) in owned) {
                val feed = showOf[track] ?: continue
                val title = titleOfTrack[track] ?: continue
                val listed = episodes[feed] ?: emptyList()
                if (listed.any { it.id == episode }) continue
                episodes = episodes + (feed to listed + PodcastEpisode(id = episode, title = title, published = null, duration = null, audio = feed, byteLength = null))
            }
        }
        logins = loginItem.load() ?: emptyMap()
        sweepCovers()
    }

    // MARK: Covers

    /** The shows whose covers and episodes are kept on the phone: subscribed, or with downloads. */
    private val heldFeeds: Set<String> get() = subscriptions.map { it.feed }.toSet() + showOfTrack.values

    private fun coverFile(feed: String) = File(coverFolder, coverCacheKey("podcast", feed) + ".jpg")

    /**
     * Covers on the phone for shows that are neither subscribed nor downloaded from go: a search
     * shows a page of them, once.
     */
    private fun sweepCovers() {
        val wanted = heldFeeds.map { coverFile(it).name }.toSet()
        coverFolder.listFiles()?.forEach { if (it.name !in wanted) it.delete() }
    }

    /** Puts the cover of a show that is now held on the phone. It came while the show was only looked at. */
    private fun keepCover(feed: String) {
        loose.remove(feed)?.let { writeAtomically(coverFile(feed), it) }
    }

    /**
     * The show's cover, or null while it is being fetched. A held show's is kept on disk after the
     * first fetch, and one kept is read and decoded here and now, so it is in place when the page slides in.
     */
    fun cover(feed: String): ImageBitmap? {
        observe(coverRetries)
        (covers[feed] ?: kept[feed])?.let { return it }
        coverFailures[feed]?.let { failed ->
            if (failed.count >= 4 || System.currentTimeMillis() < failed.at + seconds(retryDelay(failed.count))) return null
        }
        if (!coverAsked.add(feed)) return null
        val local = coverFile(feed)
        readOrNull(local)?.let { Lookup.picture(it) }?.let { image ->
            kept[feed] = image
            return image
        }
        // No address yet, so nothing to ask. Learning one asks again.
        val address = coverAddress[feed] ?: return null
        scope.launch {
            val reply = tryOrNull { Requests.data(secureURL(address), headers = headers, timeout = timeout) }
            val bytes = reply?.takeIf { it.status == 200 }?.body
            val image = bytes?.let { withContext(Dispatchers.Default) { Lookup.picture(it) } }
            if (bytes == null || image == null) {
                coverFailed(feed)
                return@launch
            }
            coverFailures.remove(feed)
            PageClock.settled()
            covers = covers + (feed to image)
            loose[feed] = bytes
            if (feed in heldFeeds) keepCover(feed)
            onCover?.invoke()
        }
        return null
    }

    /** Notes a show's name and author, so its episodes can be labelled with them. */
    fun learn(show: PodcastShow) {
        var entry = known[show.feed] ?: show
        if (show.title.isNotEmpty()) entry = entry.copy(title = show.title)
        if (show.author.isNotEmpty()) entry = entry.copy(author = show.author)
        if (known[show.feed] == entry) return
        known = known + (show.feed to entry)
        if (show.feed in showOfTrack.values) onLabelsChanged?.invoke()
    }

    /** The feed's title and the show for a downloaded episode, or null for a track that is not one. */
    fun label(id: TrackID): Label? {
        val feed = showOfTrack[id.rawValue] ?: return null
        val show = known[feed] ?: subscriptions.firstOrNull { it.feed == feed }
        val title = titleOfTrack[id.rawValue] ?: (episodes[feed] ?: emptyList()).firstOrNull { owned[it.id] == id.rawValue }?.title
        return Label(title, show)
    }

    /** Whether an owned track is a downloaded episode. Episodes are listed under Podcasts, not with the music. */
    fun holds(id: TrackID): Boolean = showOfTrack[id.rawValue] != null

    /** How many owned tracks are episodes. It changes when an episode is downloaded or let go. */
    val heldCount: Int get() = showOfTrack.size

    fun show(of: TrackID): String? = showOfTrack[of.rawValue]

    /** The cover for a downloaded episode, found through the show it came from. */
    fun cover(forTrack: TrackID): ImageBitmap? = showOfTrack[forTrack.rawValue]?.let { cover(it) }

    /**
     * A cover that did not come is asked for again by itself after a while, each time later, as
     * the music server's are: after 15 seconds, a minute and four minutes, then not while the app is open.
     */
    private fun coverFailed(feed: String) {
        coverAsked.remove(feed)
        val failures = (coverFailures[feed]?.count ?: 0) + 1
        coverFailures[feed] = CoverFailure(failures, System.currentTimeMillis())
        if (failures >= 4) return
        scope.launch {
            delay(seconds(retryDelay(failures) + 0.5))
            coverRetries += 1
        }
    }

    private fun learnCover(address: String?, feed: String) {
        if (address == null || coverAddress[feed] == address) return
        coverAddress = coverAddress + (feed to address)
        coverAsked.remove(feed)
        // Another address is asked at once.
        coverFailures.remove(feed)
    }

    // MARK: Shows

    /**
     * The shows listed under Podcasts: the subscribed ones, and any other that episodes were
     * downloaded from, so those can be found.
     */
    val shows: List<PodcastShow>
        get() {
            val others = showOfTrack.values.toSet() - subscriptions.map { it.feed }.toSet()
            if (others.isEmpty()) return subscriptions
            return (subscriptions + others.map { known[it] ?: PodcastShow(feed = it, title = it, author = "") })
                .sortedWith { a, b -> standardCompare(a.title, b.title) }
        }

    fun isSubscribed(show: PodcastRef): Boolean = subscriptions.any { it.feed == show.feed }

    fun toggleSubscription(show: PodcastRef) {
        if (isSubscribed(show)) {
            subscriptions = subscriptions.filter { it.feed != show.feed }
            save()
        } else {
            val author = results.firstOrNull { it.feed == show.feed }?.author ?: known[show.feed]?.author ?: ""
            subscribe(listOf(PodcastShow(feed = show.feed, title = show.title, author = author)))
        }
    }

    /** Subscribes to shows, and says how many were not subscribed to already. */
    fun subscribe(shows: List<PodcastShow>): Int {
        val new = shows.filter { show -> subscriptions.none { it.feed == show.feed } }
        if (new.isEmpty()) return 0
        subscriptions = (subscriptions + new).sortedWith { a, b -> standardCompare(a.title, b.title) }
        for (show in new) {
            learn(show)
            keepCover(show.feed)
        }
        save()
        return new.size
    }

    /** Subscribes to a show by its address, with what its feed has just answered. */
    fun add(address: String, feed: PodcastFeed, login: FeedLogin?): PodcastRef {
        val show = PodcastShow(feed = address, title = feed.title.ifEmpty { hostOf(address) ?: address }, author = feed.author)
        if (login != null) {
            logins = logins + (address to login)
            loginItem.save(logins)
        }
        locked = locked - address
        failed = failed - address
        episodes = episodes + (address to episodesKeepingDownloads(feed.episodes, before = episodes[address] ?: emptyList(), downloaded = owned.keys))
        refreshed[address] = System.currentTimeMillis()
        learnCover(feed.artwork, address)
        subscribe(listOf(show))
        save()
        return show.ref
    }

    fun isPrivate(show: PodcastRef): Boolean = logins[show.feed] != null

    /**
     * Everything about a show goes: its subscription, its episodes' names, its cover, and the name
     * and password of a private one. The downloaded files are the library's, and are deleted there first.
     */
    fun remove(show: PodcastRef) {
        for (entry in line.running + line.waiting) if (entry.job.second.feed == show.feed) cancel(entry.job.first)
        subscriptions = subscriptions.filter { it.feed != show.feed }
        val listed = (episodes[show.feed] ?: emptyList()).map { it.id }.toSet()
        episodes = episodes - show.feed
        // A show and its private feed can list the same episodes. Those of the other are not touched.
        val gone = listed - episodes.values.flatten().map { it.id }.toSet()
        heard = heard - gone
        letGo = letGo - gone
        refreshed.remove(show.feed)
        failed = failed - show.feed
        locked = locked - show.feed
        kept.remove(show.feed)
        coverFile(show.feed).delete()
        save()
    }

    /** Reads the feeds of all subscribed shows again that were not read lately. */
    fun refreshAll() {
        for (show in subscriptions) refresh(show.ref)
    }

    /** Fetches the feed unless it was read in the last ten minutes. */
    fun refresh(show: PodcastRef, force: Boolean = false) {
        if (show.feed in loading) return
        if (!force) {
            val last = refreshed[show.feed]
            if (last != null && System.currentTimeMillis() - last < 600_000 && episodes[show.feed] != null) return
        }
        if (runCatching { URL(show.feed) }.isFailure) {
            failed = failed + show.feed
            return
        }
        loading = loading + show.feed
        failed = failed - show.feed
        scope.launch {
            try {
                val address = secureURL(show.feed)
                val reply = Requests.data(address, headers = headers(address, show.feed), timeout = timeout)
                val feed = withContext(Dispatchers.Default) { parsePodcastFeed(reply.body) }
                PageClock.settled()
                if (reply.status == 401) {
                    locked = locked + show.feed
                    return@launch
                }
                locked = locked - show.feed
                if (feed.episodes.isEmpty()) {
                    if (episodes[show.feed] == null) failed = failed + show.feed
                    return@launch
                }
                episodes = episodes + (show.feed to episodesKeepingDownloads(feed.episodes, before = episodes[show.feed] ?: emptyList(), downloaded = owned.keys))
                refreshed[show.feed] = System.currentTimeMillis()
                learn(PodcastShow(feed = show.feed, title = show.title.ifEmpty { feed.title }, author = feed.author))
                learnCover(feed.artwork, show.feed)
                save()
                onRefreshed?.invoke(show)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (episodes[show.feed] == null) failed = failed + show.feed
            } finally {
                loading = loading - show.feed
            }
        }
    }

    // MARK: Episodes

    fun trackID(episode: PodcastEpisode): TrackID? = owned[episode.id]?.let { TrackID.of(it) }

    fun remember(episode: PodcastEpisode, track: TrackID, from: PodcastRef) {
        owned = owned + (episode.id to track.rawValue)
        heard = heard - episode.id
        letGo = letGo - episode.id
        showOfTrack = showOfTrack + (track.rawValue to from.feed)
        titleOfTrack = titleOfTrack + (track.rawValue to episode.title)
        if (known[from.feed] == null) known = known + (from.feed to PodcastShow(feed = from.feed, title = from.title, author = ""))
        keepCover(from.feed)
        save()
    }

    fun forget(episode: PodcastEpisode) {
        owned = owned - episode.id
        save()
    }

    /** Marks episodes that are not on the phone as heard, or as not. */
    fun mark(episodes: List<PodcastEpisode>, heard: Boolean) {
        val ids = episodes.map { it.id }.toSet()
        this.heard = if (heard) this.heard + ids else this.heard - ids
        letGo = letGo - ids
        save()
    }

    /** The episode kept as this track was deleted from the phone. It can be downloaded again. */
    fun forget(track: TrackID, heard: Boolean = false) {
        if (showOfTrack[track.rawValue] == null && track.rawValue !in owned.values) return
        // One whose own address is gone cannot be downloaded again, so it leaves the list as well.
        showOfTrack[track.rawValue]?.let { feed ->
            val gone = owned.filterValues { it == track.rawValue }.keys
            episodes[feed]?.let { listed -> episodes = episodes + (feed to listed.filterNot { it.id in gone && it.audio == feed }) }
            if (heard) this.heard = this.heard + gone else letGo = letGo + gone
        }
        owned = owned.filterValues { it != track.rawValue }
        showOfTrack = showOfTrack - track.rawValue
        titleOfTrack = titleOfTrack - track.rawValue
        save()
    }

    /**
     * Downloads an episode, or puts it in line when three are downloading. One already on its way
     * or in line is not asked for again.
     */
    fun download(episode: PodcastEpisode, from: PodcastRef, asked: Boolean = true) {
        // Nobody pressed for it, so it waits for a time when the phone is on Wi-Fi.
        if (!asked && !unmetered()) return
        if (asked) unasked.remove(episode.id) else if (!line.contains(episode.id)) unasked.add(episode.id)
        val (next, joined) = line.add(episode.id, episode to from)
        line = next
        if (joined is DownloadLine.Joined.Started) start(joined.entry)
    }

    /** Whether an episode is downloading or in line to. */
    fun isComing(episode: PodcastEpisode): Boolean = line.contains(episode.id)

    /** Stops an episode's download, or takes it out of the line. */
    fun cancel(episode: PodcastEpisode) {
        val (next, left) = line.leave(episode.id)
        line = next
        if (left.stopped != null) downloader.cancel(episode.id)
        progress = progress - episode.id
        unasked.remove(episode.id)
        left.started.forEach { start(it) }
    }

    /** Auto-download was switched off: what it was fetching is let go. */
    fun cancelUnasked() {
        for (entry in line.running + line.waiting) if (entry.key in unasked) cancel(entry.job.first)
    }

    /** Whether an episode is waiting for its turn to download. */
    fun isWaiting(episode: PodcastEpisode): Boolean = line.isWaiting(episode.id)

    private fun start(entry: DownloadLine.Entry<Pair<PodcastEpisode, PodcastRef>>) {
        val episode = entry.job.first
        progress = progress + (episode.id to 0.0)
        val name = UUID.randomUUID().toString().uppercase() + "-" + episodeFileName(episode.title, episode.audio)
        val address = secureURL(episode.audio)
        downloader.start(episode.id, address, headers(address, entry.job.second.feed), File(scratch, name)) { episode.id !in unasked || unmetered() }
    }

    /** Takes a download that ended out of the line, and starts the next in its place. */
    private fun ended(id: String): Pair<PodcastEpisode, PodcastRef>? {
        val entry = line.running.firstOrNull { it.key == id } ?: return null
        val (next, started) = line.finish(entry.ticket)
        line = next
        started.forEach { start(it) }
        return entry.job
    }

    private fun handle(event: Downloader.Event) {
        when (event) {
            is Downloader.Event.Progress -> {
                val current = progress[event.id]
                if (current != null && event.fraction - current >= 0.01) progress = progress + (event.id to event.fraction)
            }
            is Downloader.Event.Finished -> {
                progress = progress - event.id
                val asked = !unasked.remove(event.id)
                val item = ended(event.id) ?: return
                onDownloaded?.invoke(item.first, item.second, event.file, asked)
                event.file.delete()
            }
            is Downloader.Event.Failed -> {
                progress = progress - event.id
                val quiet = unasked.remove(event.id)
                ended(event.id)?.let { if (!quiet) onFailed?.invoke(it.first) }
            }
        }
    }

    // MARK: Search

    /** Waits for typing to settle, then asks the directory. */
    private fun searchSoon() {
        searchTask?.cancel()
        val term = trimmingSpaces(query)
        val url = if (characterCount(term) >= 2) podcastSearchURL(term) else null
        if (url == null) {
            results = emptyList()
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = scope.launch {
            delay(650)
            try {
                val reply = Requests.data(url, headers = headers, timeout = timeout)
                val found = withContext(Dispatchers.Default) { parsePodcastSearch(reply.body) }
                results = found
                // The covers of the search before this one are let go.
                val shown = heldFeeds + found.map { it.feed }
                val passed = covers.keys - shown
                covers = covers - passed
                coverAsked -= passed
                loose -= passed
                found.forEach {
                    learn(it)
                    learnCover(it.artwork, it.feed)
                }
                searchNote = if (found.isEmpty()) "No shows found." else ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                results = emptyList()
                searchNote = "Could not reach the directory."
            }
            searching = false
        }
    }

    /** A request to a feed's own host carries the feed's name and password, when it has them. */
    private fun headers(address: String, feed: String): List<Pair<String, String>> {
        val login = logins[feed] ?: return headers
        val home = hostOf(feed) ?: return headers
        return if (hostOf(address).equals(home, ignoreCase = true)) headers + ("Authorization" to login.authorization) else headers
    }

    private fun save() {
        // Episodes and cover addresses are kept only for shows that are subscribed or have downloads.
        val keptFeeds = heldFeeds
        // The name and password of a private one go with the last of it. Its page asks for them again.
        val done = logins.keys - keptFeeds
        if (done.isNotEmpty()) {
            logins = logins - done
            refreshed.keys.removeAll(done)
            locked = locked + done
            loginItem.save(logins)
        }
        val listed = keptFeeds.flatMap { feed -> (episodes[feed] ?: emptyList()).map { it.id } }.toSet()
        val saved = Saved(
            subscriptions = subscriptions,
            episodes = episodes.filterKeys { it in keptFeeds },
            owned = owned,
            coverAddress = coverAddress.filterKeys { it in keptFeeds },
            showOfTrack = showOfTrack,
            known = known.filterKeys { it in keptFeeds },
            titleOfTrack = titleOfTrack,
            heard = heard.filter { it in listed }.sorted(),
            letGo = letGo.filter { it in listed }.sorted(),
        )
        writeAtomically(file, storedJson.encodeToString(Saved.serializer(), saved).toByteArray(Charsets.UTF_8))
    }

    private companion object {
        /** Seconds a podcast request waits with nothing arriving. */
        const val timeout = 30.0

        val headers = listOf("User-Agent" to "1Pod/0.1")

        fun retryDelay(failures: Int): Double = listOf(0.0, 15.0, 60.0, 240.0)[failures.coerceIn(0, 3)]

        /** Asks the phone about the network it is on. With none, nothing can be fetched either. */
        fun unmetered(context: Context): () -> Boolean {
            val network = context.getSystemService(ConnectivityManager::class.java)
            return { !network.isActiveNetworkMetered }
        }
    }
}

/** Runs episode downloads and reports them on the main thread. */
private class Downloader(private val scope: CoroutineScope, private val report: (Event) -> Unit) {
    sealed interface Event {
        data class Progress(val id: String, val fraction: Double) : Event
        data class Finished(val id: String, val file: File) : Event
        data class Failed(val id: String) : Event
    }

    /** The downloads under way, by episode. */
    private val jobs = HashMap<String, Job>()

    /** Stops a download. Nothing more is reported about it. */
    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    /** `allowed` is asked as the download starts, as it may have waited in line for a while. */
    fun start(id: String, address: String, headers: List<Pair<String, String>>, destination: File, allowed: () -> Boolean) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val own = coroutineContext[Job]
            fun end(event: Event) {
                if (jobs[id] !== own) return
                jobs.remove(id)
                report(event)
            }
            var shown = 0.0
            try {
                if (!allowed()) {
                    end(Event.Failed(id))
                    return@launch
                }
                val status = Requests.download(address, destination, headers, timeout = 30.0) { written, expected ->
                    if (expected <= 0) return@download
                    val fraction = min(0.99, written.toDouble() / expected)
                    // Told on the main thread only when it has moved enough to show.
                    if (fraction - shown >= 0.01) {
                        shown = fraction
                        scope.launch { if (jobs[id] === own) report(Event.Progress(id, fraction)) }
                    }
                }
                if (status !in 200..299) {
                    destination.delete()
                    end(Event.Failed(id))
                    return@launch
                }
                end(Event.Finished(id, destination))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                end(Event.Failed(id))
            }
        }
        jobs[id] = job
        job.start()
    }
}
