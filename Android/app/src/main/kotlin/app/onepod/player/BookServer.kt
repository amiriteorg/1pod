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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import app.onepod.core.AudiobookBookmark
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.Page
import app.onepod.core.PlaybackCheckpoint
import app.onepod.core.PodcastRef
import app.onepod.core.ServerFailure
import app.onepod.core.ServerRequest
import app.onepod.core.ServerResult
import app.onepod.core.ShelfAccount
import app.onepod.core.ShelfBook
import app.onepod.core.ShelfCall
import app.onepod.core.ShelfFile
import app.onepod.core.ShelfItem
import app.onepod.core.ShelfLink
import app.onepod.core.ShelfLinks
import app.onepod.core.ShelfMove
import app.onepod.core.ShelfPlace
import app.onepod.core.ShelfProgress
import app.onepod.core.audiobookKey
import app.onepod.core.formatBookClock
import app.onepod.core.parseShelfBook
import app.onepod.core.parseShelfItems
import app.onepod.core.parseShelfLibraries
import app.onepod.core.parseShelfProgress
import app.onepod.core.parseShelfSignIn
import app.onepod.core.shelfCoverURL
import app.onepod.core.shelfFileURL
import app.onepod.core.shelfLibraryPath
import app.onepod.core.shelfMove
import app.onepod.core.shelfRefreshRequest
import app.onepod.core.shelfRequest
import app.onepod.core.shelfServerURL
import app.onepod.core.shelfSignInRequest
import app.onepod.core.shelfTags
import app.onepod.core.shrunkCover
import app.onepod.core.sizeText
import app.onepod.core.storedJson
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/BookServer.swift.

/**
 * The listener's own Audiobookshelf. Every request goes to that one server over HTTPS. The
 * password is sent to it once and let go; the keys it gives are kept in the keychain, on this
 * device only. A book is downloaded and is then an audiobook like any other, and the place in it
 * is kept the same here and there. Runs on the main thread.
 */
class BookServer internal constructor(root: File, keychain: Keychain, private val scope: CoroutineScope) {
    constructor(context: Context, root: File) : this(root, Keychain.of(context), mainScope())

    var account by mutableStateOf<ShelfAccount?>(null)
        private set

    /** What each place lists: the libraries, by the top's key, and a library's books or shows. */
    var libraries by mutableStateOf<List<ShelfPlace>?>(null)
        private set
    var items by mutableStateOf<Map<String, List<ShelfItem>>>(emptyMap())
        private set
    var details by mutableStateOf<Map<String, ShelfBook>>(emptyMap())
        private set
    var loading by mutableStateOf<Set<String>>(emptySet())
        private set
    var failed by mutableStateOf<Set<String>>(emptySet())
        private set
    var signingIn by mutableStateOf(false)
        private set

    /** What the sign-in sheet says under its button. */
    var note by mutableStateOf("")
        private set
    var arrivals by mutableIntStateOf(0)
        private set

    /** The books on the phone that came from the server, while an account is signed in. */
    private var kept by mutableStateOf<ShelfLinks?>(null)
    val links: Map<String, ShelfLink> get() = kept?.books ?: emptyMap()

    private val keychain = KeychainItem(keychain, "app.1pod.player.audiobookshelf", ShelfAccount.serializer())
    private val file = File(root, "shelf.json")
    private val covers = CoverCache(megabytes = 24)
    private val coverAsked = HashSet<String>()
    private var signIn: Job? = null

    /** The next key being asked for, so two requests that find the old one spent ask once. */
    private var renewing: Deferred<Boolean>? = null

    /** Counts up when an account signs out, so an answer meant for it is not shown to the next. */
    private var visit = 0

    init {
        account = this.keychain.load()
        kept = account?.let(::savedLinks)
    }

    /** None when no book has come from the server yet. */
    private fun savedLinks(of: ShelfAccount): ShelfLinks =
        ShelfLinks.of(of, kept = attempt { storedJson.decodeFromString(ShelfLinks.serializer(), file.readText()) })

    val host: String get() = account?.let { hostOf(it.server) } ?: ""

    // MARK: Signing in

    fun connect(address: String, user: String, password: String) {
        val server = shelfServerURL(address)
        if (server == null) {
            note = if (trimmingSpaces(address).lowercase().startsWith("http://")) {
                "The address has to start with https."
            } else {
                "That does not look like a server address."
            }
            return
        }
        val request = shelfSignInRequest(server, user, password)
        if (request == null) {
            note = "Enter your name and password."
            return
        }
        signIn?.cancel()
        signingIn = true
        val name = hostOf(server) ?: "the server"
        note = "Contacting $name…"
        signIn = scope.launch {
            try {
                val answer = send(request)
                if (answer == null) {
                    note = "Could not reach $name."
                    return@launch
                }
                when (val made = parseShelfSignIn(answer.body, answer.status, server)) {
                    is ServerResult.Success -> {
                        keychain.save(made.value)
                        kept = savedLinks(of = made.value)
                        account = made.value
                        note = ""
                        load(ShelfPlace.root)
                    }
                    is ServerResult.Failure -> note = when (val failure = made.failure) {
                        ServerFailure.WrongPassword -> "The name or the password is wrong."
                        is ServerFailure.Other -> failure.message
                        else -> "That address answered, but it is not an Audiobookshelf server."
                    }
                }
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

    /**
     * Signs out. Books that were downloaded stay; their places are not kept in step until the same
     * account signs in again.
     */
    fun disconnect() {
        signIn?.cancel()
        account?.let { shelfRequest(it, ShelfCall.SignOut) }?.let { request -> scope.launch { send(request) } }
        keychain.delete()
        account = null
        visit += 1
        kept = null
        loading = emptySet()
        libraries = null
        items = emptyMap()
        details = emptyMap()
        failed = emptySet()
        covers.removeAll()
        coverAsked.clear()
    }

    // MARK: Requests

    private suspend fun send(request: ServerRequest): WebReply? = tryOrNull { Requests.data(request, agent, timeout) }

    /**
     * Asks the server for something. Its key works for an hour, so one that is spent is renewed and
     * the question asked again. Null when it could not be asked, or its account signed out meanwhile.
     */
    private suspend fun ask(call: ShelfCall): WebReply? {
        val by = account ?: return null
        val asked = visit
        var answer = send(shelfRequest(by, call) ?: return null) ?: return null
        if (visit != asked) return null
        if (answer.status == 401 && renew(after = by)) {
            if (visit != asked) return null
            answer = send(account?.let { shelfRequest(it, call) } ?: return null) ?: return null
        }
        return if (visit == asked) answer else null
    }

    private suspend fun renew(after: ShelfAccount): Boolean {
        // Renewed already, while the request that found it spent was under way.
        if (account != after) return account != null
        renewing?.let { return it.await() }
        val request = shelfRefreshRequest(after) ?: return false
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                val answer = send(request) ?: return@async false
                val made = parseShelfSignIn(answer.body, answer.status, after.server) as? ServerResult.Success ?: return@async false
                if (account != after) return@async false
                val next = made.value.copy(user = after.user, refresh = made.value.refresh ?: after.refresh)
                keychain.save(next)
                account = next
                true
            } finally {
                renewing = null
            }
        }
        renewing = job
        return job.await()
    }

    /**
     * Where a file of a book is, with a key that works: a book can take longer to come than a key
     * lasts. Null when the server cannot be reached.
     */
    internal suspend fun fileRequest(file: ShelfFile, of: String): Fetch.Request? {
        if (ask(ShelfCall.Progress(of)) == null) return null
        val fresh = account ?: return null
        return shelfFileURL(fresh, of, file)?.let { Fetch.Request(it, listOf(agent, bearer(fresh))) }
    }

    private fun bearer(account: ShelfAccount): Pair<String, String> = "Authorization" to "Bearer " + account.token

    // MARK: Browsing

    fun load(place: ShelfPlace, force: Boolean = false) {
        val key = place.key
        if (account == null || key in loading) return
        val here = when (place.kind) {
            ShelfPlace.Kind.root -> libraries != null
            ShelfPlace.Kind.books, ShelfPlace.Kind.shows -> items[key] != null
            ShelfPlace.Kind.book -> details[place.id] != null
        }
        if (here && !force) return
        loading = loading + key
        failed = failed - key
        val asked = visit
        scope.launch {
            try {
                val worked = when (place.kind) {
                    ShelfPlace.Kind.root -> {
                        val found = ask(ShelfCall.Libraries)?.let { parseShelfLibraries(it.body) }
                        PageClock.settled()
                        // Signed out in the meantime: nothing of the account is shown after it.
                        if (found != null && visit == asked) libraries = found
                        found != null
                    }
                    ShelfPlace.Kind.books, ShelfPlace.Kind.shows -> {
                        val found = everything(place.id)
                        PageClock.settled()
                        if (found != null && visit == asked) items = items + (key to found)
                        found != null
                    }
                    ShelfPlace.Kind.book -> {
                        val found = ask(ShelfCall.Book(place.id))?.let { parseShelfBook(it.body) }
                        PageClock.settled()
                        if (found != null && visit == asked) details = details + (place.id to found)
                        found != null
                    }
                }
                if (!worked && visit == asked) failed = failed + key
            } finally {
                if (visit == asked) loading = loading - key
            }
        }
    }

    /** A library, a page at a time, up to five thousand. */
    private suspend fun everything(library: String): List<ShelfItem>? {
        val found = mutableListOf<ShelfItem>()
        var read = 0
        for (page in 0 until 25) {
            val more = ask(ShelfCall.Items(library, page))?.let { withContext(Dispatchers.Default) { parseShelfItems(it.body) } }
                ?: return if (found.isEmpty()) null else found
            found += more.items
            read += more.read
            if (more.read == 0 || read >= more.total) break
        }
        return found
    }

    fun cover(id: String): ImageBitmap? {
        observe(arrivals)
        covers.image(id)?.let { return it }
        val account = account ?: return null
        if (!coverAsked.add(id)) return null
        val url = shelfCoverURL(account, id, size = 200) ?: return null
        scope.launch {
            val data = bytes(url) ?: return@launch
            val image = withContext(Dispatchers.Default) { Lookup.picture(data) } ?: return@launch
            PageClock.settled()
            if (this@BookServer.account == null) return@launch
            covers.hold(image, id)
            coverAsked.remove(id)
            arrivals += 1
        }
        return null
    }

    suspend fun picture(item: ShelfItem): EmbeddedArtwork? {
        val account = account ?: return null
        if (!item.hasCover) return null
        val data = bytes(shelfCoverURL(account, item.id, size = 800) ?: return null) ?: return null
        return withContext(Dispatchers.Default) { EmbeddedArtwork.of("", data)?.let { shrunkCover(it) } }
    }

    private suspend fun bytes(url: String): ByteArray? {
        val account = account ?: return null
        val reply = tryOrNull { Requests.data(url, headers = listOf(agent, bearer(account)), timeout = timeout, sameServer = true) } ?: return null
        return if (reply.status == 200) reply.body else null
    }

    // MARK: Places in books

    fun link(key: String, link: ShelfLink) {
        val next = kept?.let { it.copy(books = it.books + (key to link)) } ?: return
        if (next == kept) return
        kept = next
        writeAtomically(file, storedJson.encodeToString(ShelfLinks.serializer(), next).toByteArray(Charsets.UTF_8))
    }

    /** Where the server has the listener in a book: null inside when the book has not been begun. */
    class Place(val progress: ShelfProgress?)

    /** Null when the server could not be asked. */
    suspend fun progress(book: String): Place? {
        val answer = ask(ShelfCall.Progress(book)) ?: return null
        if (answer.status == 404) return Place(null)
        if (answer.status != 200) return null
        return parseShelfProgress(answer.body)?.let { Place(it) }
    }

    /**
     * Tells the server a place, where `there` is the one it had. Audiobookshelf lets go of the
     * place that comes with taking a book off the finished ones, and keeps the next, so then it is
     * told twice.
     */
    suspend fun keep(progress: ShelfProgress, link: ShelfLink, there: ShelfProgress?): Boolean {
        val call = ShelfCall.Keep(link.book, progress, duration = link.duration)
        if (ask(call)?.let { it.status in 200..299 } != true) return false
        if (there?.finished == true && !progress.finished) ask(call)
        return true
    }

    internal companion object {
        /** Seconds a request waits with nothing arriving. */
        const val timeout = 30.0

        private val agent = "User-Agent" to "1Pod"
    }
}

internal fun AppModel.openBookPlace(place: ShelfPlace) {
    books.load(place)
    openWhenReady(Page.BookServer(place, index = 0)) { place.key !in books.loading }
}

internal fun AppModel.bookServerRows(place: ShelfPlace): List<PageRow> {
    if (books.account == null) return listOf(PageRow("Sign in to Audiobookshelf", "›") { showBookSetup = true })
    val waiting = PageRow(if (place.key in books.failed) "Could not load. Press to retry." else "Loading…") { books.load(place, force = true) }
    return when (place.kind) {
        ShelfPlace.Kind.root -> {
            val found = books.libraries
            val rows = when {
                found == null -> listOf(waiting)
                found.isEmpty() -> listOf(PageRow("No libraries for this account"))
                else -> found.map { next -> PageRow(next.title, "›") { openBookPlace(next) } }
            }
            rows + PageRow("Sign Out", books.host) {
                (fetchLine.waiting + fetchLine.running).filter { it.key.startsWith("shelf/") }.forEach { stopFetch(it.key) }
                books.disconnect()
                notice = "Signed out. Your books stay on this phone."
                setPage(Page.BookServer(ShelfPlace.root, index = 0))
            }
        }
        ShelfPlace.Kind.books -> {
            val found = books.items[place.key] ?: return listOf(waiting)
            if (found.isEmpty()) return listOf(PageRow("No audiobooks here"))
            found.map { item ->
                val row = LCDRow(title = item.title, hint = item.author.ifEmpty { "›" }, thumb = LCDRow.Thumb.Cover(CoverRef.Shelf(item.id)), wholeThumb = true)
                PageRow(row, press = { openBookPlace(ShelfPlace(ShelfPlace.Kind.book, id = item.id, title = item.title)) })
            }
        }
        ShelfPlace.Kind.shows -> {
            val found = books.items[place.key] ?: return listOf(waiting)
            if (found.isEmpty()) return listOf(PageRow("No podcasts here"))
            found.map { item ->
                val feed = item.feed
                PageRow(
                    LCDRow(title = item.title, hint = if (feed == null) "No feed" else "›", thumb = LCDRow.Thumb.Cover(CoverRef.Shelf(item.id))),
                    press = feed?.let { { openShow(PodcastRef(feed = it, title = item.title)) } },
                )
            }
        }
        ShelfPlace.Kind.book -> bookRows(books.details[place.id] ?: return listOf(waiting))
    }
}

private fun AppModel.bookRows(book: ShelfBook): List<PageRow> {
    val paths = book.files.map { shelfLibraryPath(book.item, it) }
    val here = countOnPhone(paths)
    val first = fetchRow("shelf/" + book.item.id) ?: if (here >= paths.size && paths.isNotEmpty()) {
        PageRow("On this phone", "›") { openKept(paths[0]) }
    } else {
        PageRow(if (here > 0) "Download the Rest" else "Download", if (here > 0) "$here of ${paths.size}" else sizeText(book.files.sumOf { it.byteLength })) { keep(book) }
    }
    val rows = mutableListOf(first)
    if (book.item.author.isNotEmpty()) rows.add(PageRow("By", book.item.author))
    if (book.item.seconds > 0) rows.add(PageRow("Length", formatBookClock(book.item.seconds.toDouble())))
    return rows
}

private fun AppModel.keep(book: ShelfBook) {
    if (!canAddToLibrary()) return
    task {
        val first = book.files.firstOrNull()
        if (first == null || books.fileRequest(first, of = book.item.id) == null) {
            notice = "Could not reach ${books.host}."
            return@task
        }
        val parts = book.files.map { file ->
            Fetch.Part(file.title, shelfLibraryPath(book.item, file), file.byteLength, shelfTags(book.item, file)) { books.fileRequest(file, of = book.item.id) }
        }
        fetch(
            "shelf/" + book.item.id,
            Fetch(book.item.title, parts, timeout = BookServer.timeout, sameServer = true, cover = { books.picture(book.item) }) { ids ->
                val kept = ids.filterNotNull()
                val track = kept.firstOrNull()?.let { first -> owned.firstOrNull { it.id == first } }
                if (track == null || kept.size != ids.size) return@Fetch
                val key = audiobookKey(track).storageKey
                books.link(key, ShelfLink(book = book.item.id, tracks = kept, seconds = book.files.map { it.seconds }))
                keepInStep(key)
            },
        )
    }
}

// MARK: Places in step

/**
 * Makes the place in a book the same here and on the server: whichever is the later one wins.
 * The book being heard is only ever sent, never moved.
 */
internal fun AppModel.keepInStep(key: String) {
    val book = books.links[key]?.book ?: return
    // Asked for as the app goes away as well, which is when the place was left.
    val hold = wakeLock("place in a book", 30_000)
    task {
        try {
            val there = books.progress(book) ?: return@task
            val link = books.links[key]?.takeIf { it.book == book } ?: return@task
            var here = bookmarks[key]?.updatedAtMillis ?: 0
            var said = there.progress?.updatedMillis
            when (val move = shelfMove(link, here = bookmarks[key], there = there.progress)) {
                ShelfMove.Nothing -> {}
                is ShelfMove.Send -> {
                    val place = move.progress
                    if (!books.keep(place, link, there.progress)) return@task
                    // The time it was given there. Another place by now is another player's, and is new.
                    val now = books.progress(book)?.progress
                    if (now != null && now.finished == place.finished && abs(now.position - place.position) < 5) said = now.updatedMillis
                }
                is ShelfMove.Take -> {
                    if (playback.engine.isPlaying && playback.track?.let { it.isAudiobook && audiobookKey(it).storageKey == key } == true) return@task
                    bookmarks = bookmarks + (key to move.bookmark)
                    saveBookmarks()
                    moveLoadedBook(key, move.bookmark)
                    here = move.bookmark.updatedAtMillis
                }
            }
            books.link(key, link.copy(syncedMillis = here, serverMillis = said))
        } finally {
            if (hold?.isHeld == true) hold.release()
        }
    }
}

/**
 * A book that is loaded and paused goes to its new place, so Play goes on from there and the old
 * place is not noted again: to another part of it when it is in that, and out of the player when it
 * was finished elsewhere.
 */
private fun AppModel.moveLoadedBook(key: String, to: AudiobookBookmark) {
    val track = playback.track ?: return
    if (!track.isAudiobook || audiobookKey(track).storageKey != key) return
    if (to.finished) {
        letGo { it.id == track.id }
    } else if (track.id == to.trackID) {
        playback.seekTo(to.position)
    } else {
        val part = owned.firstOrNull { it.id == to.trackID }
        val url = part?.let(::fileURL)
        if (part != null && url != null) {
            attempt { playback.restore(PlaybackCheckpoint(collection = part.collection, trackID = part.id, position = to.position, wasPlaying = false), track = part, url = url) }
            navigation = navigation.copy(selectedTrackID = part.id)
            loadChapters(part)
            persistPlayback()
            publishNowPlaying()
        }
    }
    refreshPlayback()
}

/** The books from the server read lately, when the app comes to the front. */
internal fun AppModel.keepBooksInStep() {
    val recent = books.links.keys.sortedByDescending { bookmarks[it]?.updatedAtMillis ?: 0 }.take(8)
    for (key in recent) keepInStep(key)
}

/**
 * Typing an address and a password with a click wheel would be unkind, so this is not on the LCD.
 * A dialog over the player, showing what `BookServer` says. `onCancel` stops the sign-in and
 * closes it; `onClose` only closes it; `onSignedIn` is called once the listener has signed in,
 * with the password cleared.
 */
@Composable
fun BookSetupSheet(
    signingIn: Boolean,
    note: String,
    account: ShelfAccount?,
    onConnect: (String, String, String) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    onSignedIn: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val addressField = remember { FocusRequester() }
    val userField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val connect = { onConnect(address, user, password) }
    ClosesOnSignIn(account, onSignedIn, clear = { password = "" })
    SetupSheet(title = "Audiobookshelf", onCancel = onCancel, onDismiss = onClose) { style ->
        SheetSection(style, header = "Server address", footer = "Your own Audiobookshelf. The address has to start with https.") {
            SheetField(
                style,
                value = address,
                onValueChange = { address = it },
                placeholder = "books.example.org",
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
            footer = "1Pod does not keep your password. It keeps the key the server gives in its place, on this phone only.",
        ) {
            LoginFields(style, user, { user = it }, password, { password = it }, userField, passwordField, onGo = connect)
        }
        SheetSection(style, footer = note) {
            SheetButton(
                style,
                title = if (signingIn) "Signing in…" else "Sign in",
                enabled = !signingIn && !isBlankSpaces(address) && user.isNotEmpty(),
                onClick = connect,
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { addressField.requestFocus() } }
}
