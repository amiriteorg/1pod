package app.onepod.player

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import app.onepod.core.FeedLogin
import app.onepod.core.LinkKind
import app.onepod.core.Page
import app.onepod.core.PodcastFeed
import app.onepod.core.PodcastShow
import app.onepod.core.ServerStation
import app.onepod.core.feedLink
import app.onepod.core.linkFileName
import app.onepod.core.linkKind
import app.onepod.core.parsePodcastFeed
import app.onepod.core.parsePodcastSearch
import app.onepod.core.parseShowList
import app.onepod.core.secureURL
import app.onepod.core.sharedShowURL
import app.onepod.core.stationListName
import app.onepod.core.typedLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/LinkSheet.swift.

/**
 * Adding something by its web address: a podcast, a private one with its name and password, an
 * audio file, a radio station, or a list of podcasts. The address is asked once, and what it
 * answers with says which it is. Runs on the main thread.
 */
class LinkAdder internal constructor(private val scope: CoroutineScope) {
    constructor() : this(mainScope())

    enum class Kind { any, podcast, privatePodcast }

    /** The sheet that is up, and what it opened with. Each is a new one, so its fields start afresh. */
    class Request(val kind: Kind, val address: String)

    sealed interface Found {
        class Feed(val address: String, val feed: PodcastFeed, val login: FeedLogin?) : Found
        class Shows(val shows: List<PodcastShow>) : Found
        class Audio(val address: String, val headers: List<Pair<String, String>>, val name: String, val byteLength: Long) : Found
        class Station(val station: ServerStation) : Found
    }

    var asked by mutableStateOf<Request?>(null)
        private set
    var working by mutableStateOf(false)
        private set

    /**
     * The sheet has a name and a password to fill in: for a private podcast, or as the address
     * asked for them.
     */
    var needsLogin by mutableStateOf(false)
        private set
    var askedForLogin by mutableStateOf(false)
        private set

    /** What the sheet says about the address. */
    var note by mutableStateOf("")
        private set

    private var task: Job? = null

    fun open(kind: Kind, address: String) {
        cancel()
        needsLogin = kind == Kind.privatePodcast
        asked = Request(kind, address)
    }

    /** Stops looking, and takes the sheet down. */
    fun cancel() {
        task?.cancel()
        working = false
        note = ""
        needsLogin = false
        askedForLogin = false
        asked = null
    }

    fun resolve(typed: String, user: String, password: String, use: (Found) -> Unit) {
        val link = typedLink(typed)
        if (link == null) {
            note = "That does not look like a web address."
            return
        }
        val name = trimmingSpaces(user)
        val login = if (name.isEmpty()) link.login else FeedLogin(user = name, password = password)
        task?.cancel()
        working = true
        note = ""
        task = scope.launch {
            val found = look(link.url, login, hops = 2)
            working = false
            if (found == null) return@launch
            note = ""
            asked = null
            use(found)
        }
    }

    /**
     * Asks an address and reads as much of the answer as it takes to know what it is. Null says
     * why in `note`.
     */
    private suspend fun look(address: String, login: FeedLogin?, hops: Int): Found? {
        // A link shared from Apple Podcasts: the directory the search uses knows the show's feed.
        val shared = if (hops > 0) sharedShowURL(address) else null
        if (shared != null) {
            val show = tryOrNull { parsePodcastSearch(Requests.data(shared, headers = headers(null), timeout = timeout).body).firstOrNull() }
                ?: return say("Could not find that show's feed.")
            return look(secureURL(show.feed), login, hops = 0)
        }
        val headers = headers(login)
        val name = hostOf(address)
        val reply = tryOrNull { Requests.start(address, headers, timeout, count = 4096) } ?: return say("Could not reach ${name ?: "that address"}.")
        if (reply.status == 401) {
            needsLogin = true
            askedForLogin = true
            return say(if (login == null) "This podcast asks for a name and a password." else "The name or the password is wrong.")
        }
        if (reply.status != 200) return say("${name ?: "The address"} answered with an error (${reply.status}).")
        val isRadio = reply.names.any { it.lowercase().startsWith("icy-") }

        // All of it is asked for afresh: the first asking ended with its first bytes.
        suspend fun whole(): ByteArray {
            if ((reply.byteLength ?: 0) >= most) return ByteArray(0)
            return tryOrNull { Requests.data(address, headers = headers, timeout = timeout, limit = most) }?.body ?: ByteArray(0)
        }
        return when (linkKind(reply.url, reply.contentType, reply.byteLength, isRadio, reply.head)) {
            LinkKind.feed -> {
                val data = whole()
                val feed = withContext(Dispatchers.Default) { parsePodcastFeed(data) }
                if (feed.episodes.isEmpty()) say("That feed has no episodes to play.") else Found.Feed(address, feed, login)
            }
            LinkKind.showList -> {
                val shows = parseShowList(whole())
                if (shows.isEmpty()) say("That list has no podcasts in it.") else Found.Shows(shows)
            }
            LinkKind.audio -> Found.Audio(address, headers, linkFileName(reply.url, reply.contentType), reply.byteLength ?: 0)
            LinkKind.station -> {
                val said = trimmingSpaces(reply.header("icy-name") ?: "")
                Found.Station(ServerStation(id = address, name = said.ifEmpty { stationListName(reply.head) ?: name ?: "Station" }, address = address))
            }
            LinkKind.other -> {
                // A page a podcast has of its own says where its feed is.
                val feed = if (hops > 0) feedLink(whole(), reply.url) else null
                if (feed != null) look(feed, null, hops = 0) else say("1Pod found no podcast, audio file or station there.")
            }
        }
    }

    private fun say(text: String): Found? {
        note = text
        return null
    }

    internal companion object {
        /** Seconds a request waits with nothing arriving. */
        const val timeout = 30.0

        /** The longest feed, list or page that is read. */
        private const val most = 40_000_000

        private fun headers(login: FeedLogin?): List<Pair<String, String>> =
            listOfNotNull("User-Agent" to "1Pod", login?.let { "Authorization" to it.authorization })
    }
}

internal fun AppModel.askForLink(kind: LinkAdder.Kind, address: String = "") {
    if (!canAddToLibrary()) return
    links.open(kind, address)
}

/** Takes what an address turned out to be, and goes to it. */
internal fun AppModel.take(found: LinkAdder.Found) {
    when (found) {
        is LinkAdder.Found.Feed -> {
            val show = podcasts.add(found.address, found.feed, found.login)
            notice = "Subscribed to ${show.title}"
            if ((navigation.page as? Page.PodcastShow)?.show?.feed != show.feed) open(Page.PodcastShow(show, index = 0))
        }
        is LinkAdder.Found.Shows -> subscribed(found.shows)
        is LinkAdder.Found.Audio -> {
            val title = found.name.substringBeforeLast('.')
            // Kept by its host as well, so two files both called "download.mp3" are two songs.
            val path = "Links/${hostOf(found.address) ?: "web"}/${found.name}"
            fetch(
                "link/" + found.address,
                Fetch(title, listOf(Fetch.Part(title, path, found.byteLength, tags = null) { Fetch.Request(found.address, found.headers) }), timeout = LinkAdder.timeout),
            )
        }
        is LinkAdder.Found.Station -> {
            if (!radio.saved.holds(found.station)) keepOrLetGo(found.station)
            tune(found.station, radio.saved.stations)
        }
    }
}

/**
 * Subscribes to a list of shows, from an address or a file, and says so after `after`, which is
 * what else came in with it. Podcasts opens unless `stay` is set.
 */
internal fun AppModel.subscribed(to: List<PodcastShow>, after: String = "", stay: Boolean = false) {
    val new = podcasts.subscribe(to)
    val said = when {
        to.isEmpty() -> "That list has no podcasts in it."
        new == 0 -> "You are subscribed to all of these already."
        new == 1 -> "Subscribed to 1 podcast"
        else -> "Subscribed to $new podcasts"
    }
    notice = if (after.isEmpty()) said else "$after · $said"
    if (new == 0) return
    podcasts.refreshAll()
    if (stay || navigation.page is Page.Podcasts) return
    open(Page.Podcasts(index = 0))
}

/** Something opened with 1Pod or shared to it from another app: files, or a link to a podcast. */
fun AppModel.opened(files: List<Uri>) = importSoon(files)

fun AppModel.opened(address: String) = askForLink(LinkAdder.Kind.podcast, address)

/**
 * Typing an address with a click wheel would be unkind, so this is not on the LCD. A dialog over
 * the player, showing what `LinkAdder` says. `onAdd` is given the address, the name and the password.
 */
@Composable
fun LinkSheet(
    request: LinkAdder.Request,
    working: Boolean,
    needsLogin: Boolean,
    askedForLogin: Boolean,
    note: String,
    onAdd: (String, String, String) -> Unit,
    onCancel: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf(request.address) }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val addressField = remember { FocusRequester() }
    val userField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val context = LocalContext.current
    val add = { onAdd(address, user, password) }
    val title = when (request.kind) {
        LinkAdder.Kind.any -> "Add from a link"
        LinkAdder.Kind.podcast -> "Add a podcast"
        LinkAdder.Kind.privatePodcast -> "Private podcast"
    }
    val help = when (request.kind) {
        LinkAdder.Kind.any -> "A podcast’s feed or page, a link from Apple Podcasts, an audio file, a radio station, or a list of podcasts (OPML)."
        LinkAdder.Kind.podcast -> "The podcast’s feed, its web page, or a link from Apple Podcasts."
        LinkAdder.Kind.privatePodcast -> "The address you were given. Many are secret and need no password."
    }
    SetupSheet(title = title, onCancel = onCancel, onDismiss = onCancel) { style ->
        SheetSection(style, header = "Web address", footer = note.ifEmpty { help }) {
            SheetField(
                style,
                value = address,
                onValueChange = { address = it },
                placeholder = "https://",
                keyboard = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                actions = KeyboardActions(onGo = { add() }),
                modifier = Modifier.focusRequester(addressField),
            )
            SheetRule(style)
            SheetButton(style, title = "Paste", enabled = true) { clipboardText(context)?.let { address = it } }
        }
        if (needsLogin) {
            SheetSection(
                style,
                header = if (askedForLogin) "Your account" else "If it asks for one",
                footer = "Kept on this phone only, and sent to that podcast’s server alone.",
            ) {
                LoginFields(style, user, { user = it }, password, { password = it }, userField, passwordField, onGo = add)
            }
        }
        SheetSection(style) {
            SheetButton(style, title = if (working) "Looking…" else "Add", enabled = !working && !isBlankSpaces(address), onClick = add)
        }
    }
    LaunchedEffect(Unit) { if (request.address.isEmpty()) runCatching { addressField.requestFocus() } }
    LaunchedEffect(askedForLogin) { if (askedForLogin) runCatching { userField.requestFocus() } }
}

/** The text on the clipboard. It is read only when Paste is pressed. */
private fun clipboardText(context: Context): String? {
    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.let { trimmingSpaces(it.toString()) }?.ifEmpty { null }
}
