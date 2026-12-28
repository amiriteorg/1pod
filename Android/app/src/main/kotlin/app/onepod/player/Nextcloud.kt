package app.onepod.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.onepod.core.CloudAccount
import app.onepod.core.CloudItem
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.KeptCovers
import app.onepod.core.cloudFilesURL
import app.onepod.core.cloudListingBody
import app.onepod.core.cloudLoginStartURL
import app.onepod.core.cloudServerURL
import app.onepod.core.cloudUserURL
import app.onepod.core.coverFolders
import app.onepod.core.folderCoverName
import app.onepod.core.parseCloudFolder
import app.onepod.core.parseCloudLoginResult
import app.onepod.core.parseCloudLoginStart
import app.onepod.core.parseCloudUserID
import app.onepod.core.scanFolderNames
import app.onepod.core.shrunkCover
import app.onepod.core.storedJson
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/Nextcloud.swift.

/**
 * The listener's own Nextcloud. Signing in happens in the browser, on their server, and hands
 * back an app password that they can revoke there. The app never sees their real password.
 * Everything here talks to that one server over HTTPS and to nothing else. Runs on the main thread.
 */
class CloudLibrary internal constructor(
    cacheRoot: File,
    private val keychain: CloudKeychain,
    /** Opens the server's sign-in page in the phone's browser. */
    private val openBrowser: (String) -> Unit,
    private val scope: CoroutineScope,
) {
    constructor(context: Context) : this(
        context.cacheDir,
        CloudKeychain(Keychain.of(context)),
        browser(context.applicationContext),
        mainScope(),
    )

    var account by mutableStateOf<CloudAccount?>(null)
        private set
    var listings by mutableStateOf<Map<String, List<CloudItem>>>(emptyMap())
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

    private var signIn: Job? = null

    /** The time, in milliseconds. */
    internal var now: () -> Long = System::currentTimeMillis

    /** When each folder was read from the server. */
    private val listed = HashMap<String, Long>()

    /** The pictures each listed folder holds, which only serve as covers. */
    private val pictures = HashMap<String, List<CloudItem>>()

    /**
     * The cover found for a folder, or null inside when it has none. Asked for once per folder
     * while the app is open. A folder not asked about yet has no key here.
     */
    private val folderCovers = HashMap<String, EmbeddedArtwork?>()

    /** Where everything fetched from the server is kept: the files being played and the covers. */
    private val cache = File(cacheRoot, "1Pod-nextcloud")

    /**
     * Where a file is written while it comes, apart from the account's files. It is moved in among
     * them on the main thread, only if the listener is still signed in as when it was asked for: a
     * download that is stopped can still finish on its own thread, and must not land among them.
     * Emptied when the app starts and at every sign-out.
     */
    private val arriving = File(cacheRoot, "1Pod-nextcloud-arriving")

    /**
     * Covers found for folders before, kept on the phone, so the app opening again does not
     * fetch them again.
     */
    private val kept = KeptCovers(File(cache, "covers"))

    /** What has been read back of those, or null inside when nothing is kept for the folder. */
    private val keptRead = HashMap<String, EmbeddedArtwork?>()

    /** Files being fetched now, by their path on the server. */
    private val fetching = HashMap<String, Deferred<File>>()

    /** The server being asked for the account's id, for an account kept before the id was asked for. */
    private var identifying: Deferred<UserID>? = null

    /** Set once the server has answered that question while the app is open, so it is asked once. */
    private var identityAnswered = false

    /** What the server said about the account's id: the id, and whether it answered at all. */
    private class UserID(val id: String?, val answered: Boolean)

    /**
     * Where listings, fetches and the question of the account's id run. Signing out cancels it and
     * starts another, so nothing asked of the old account goes on.
     */
    private var session = newSession()

    private fun newSession(): CoroutineScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    /**
     * Goes up at every sign-in and sign-out. Whatever was asked before it changed is let go when
     * its answer comes, so nothing from an account signed out of lands in the lists or on the phone.
     */
    private var signedIn = 0

    init {
        cache.mkdirs()
        arriving.deleteRecursively()
        arriving.mkdirs()
        account = keychain.load()
    }

    val host: String get() = account?.let { hostOf(it.server) } ?: ""

    // MARK: Sign in

    /** Starts Nextcloud's browser sign-in for the server the listener typed. */
    fun connect(typed: String) {
        val server = cloudServerURL(typed)
        if (server == null) {
            note = if (typed.lowercase().startsWith("http://")) "The address has to start with https." else "That does not look like a server address."
            return
        }
        signIn?.cancel()
        signingIn = true
        note = "Contacting ${hostOf(server) ?: "the server"}…"
        signIn = scope.launch {
            try {
                // Nextcloud lists this under Devices & sessions, so the listener can recognise and revoke it.
                val begin = tryOrNull {
                    Requests.data(cloudLoginStartURL(server), "POST", listOf(userAgent), ByteArray(0), timeout = 20.0, sameServer = true)
                }
                val flow = begin?.let { parseCloudLoginStart(it.body, server) }
                if (flow == null) {
                    note = "Could not reach a Nextcloud server at that address."
                    return@launch
                }
                note = "Finish signing in in your browser, then come back here."
                openBrowser(flow.login)
                val token = "token=${flow.token}".toByteArray(Charsets.UTF_8)
                val form = listOf(userAgent, "Content-Type" to "application/x-www-form-urlencoded")
                // The server keeps the sign-in open for twenty minutes.
                repeat(600) {
                    delay(2000)
                    val reply = tryOrNull { Requests.data(flow.poll, "POST", form, token, timeout = 20.0, sameServer = true) }
                    if (reply == null || reply.status != 200) return@repeat
                    val login = parseCloudLoginResult(reply.body, server) ?: return@repeat
                    // The folder of files is named by the account's id, which the name signed in with
                    // may not be. When the server does not say, it is asked again at the next listing.
                    val named = userID(login)
                    val found = login.copy(userID = named.id)
                    identityAnswered = named.answered
                    keychain.save(found)
                    signedIn += 1
                    account = found
                    note = ""
                    listings = emptyMap()
                    listed.clear()
                    list("")
                    return@launch
                }
                note = "The sign-in timed out. Try again."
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
     * Signs out. What is on its way from the server is stopped, and whatever still arrives is let
     * go: the lists, the files and the covers kept on the phone all go with the account.
     */
    fun disconnect() {
        signIn?.cancel()
        signingIn = false
        identifying = null
        identityAnswered = false
        signedIn += 1
        session.cancel()
        session = newSession()
        fetching.clear()
        loading = emptySet()
        keychain.delete()
        account = null
        listings = emptyMap()
        listed.clear()
        pictures.clear()
        folderCovers.clear()
        keptRead.clear()
        failed = emptySet()
        cache.deleteRecursively()
        cache.mkdirs()
        arriving.deleteRecursively()
        arriving.mkdirs()
    }

    // MARK: Browsing

    /**
     * Asks for a folder's rows unless they are here. `fresh` is for a folder being opened: rows read
     * some minutes ago are asked for again, and shown until the new ones come.
     */
    fun list(path: String, force: Boolean = false, fresh: Boolean = false) {
        val old = fresh && now() - (listed[path] ?: 0) > 300_000
        if (account == null || path in loading || !(force || old || listings[path] == null)) return
        loading = loading + path
        failed = failed - path
        val started = signedIn
        session.launch {
            try {
                val answer = fetchListing(path)
                PageClock.settled()
                // Signed out meanwhile: the answer is not shown, and the listing is not kept.
                if (signedIn != started) return@launch
                if (answer != null) {
                    listings = listings + (path to answer)
                    listed[path] = now()
                } else if (listings[path] == null) {
                    failed = failed + path
                }
            } finally {
                if (signedIn == started) loading = loading - path
            }
        }
    }

    /** The account's id, from the server it is signed in to. Nothing else is asked or sent. */
    private suspend fun userID(account: CloudAccount): UserID {
        val headers = listOf(
            userAgent,
            "Authorization" to account.authorization,
            "OCS-APIRequest" to "true",
            "Accept" to "application/json",
        )
        val reply = tryOrNull { Requests.data(cloudUserURL(account.server), headers = headers, timeout = 20.0, sameServer = true) } ?: return UserID(null, answered = false)
        if (reply.status != 200) return UserID(null, answered = true)
        return UserID(parseCloudUserID(reply.body), answered = true)
    }

    /**
     * The account to ask with. One kept from before the id was asked for asks the server for it
     * once; until it is known, the name signed in with stands in.
     */
    private suspend fun identified(): CloudAccount? {
        val account = account ?: return null
        if (account.userID != null || identityAnswered) return account
        val asking = identifying ?: session.async(start = CoroutineStart.LAZY) { userID(account) }.also { identifying = it }
        val named = try {
            asking.await()
        } finally {
            if (identifying === asking) identifying = null
        }
        // Signed out, or in again, while the server was asked: that answer is not about this account.
        val current = this.account ?: return null
        if (current.server != account.server || current.user != account.user || current.appPassword != account.appPassword) return null
        if (named.answered) identityAnswered = true
        val id = named.id
        if (current.userID == null && id != null) {
            val known = current.copy(userID = id)
            keychain.save(known)
            this.account = known
        }
        return this.account
    }

    private suspend fun fetchListing(path: String): List<CloudItem>? {
        val started = signedIn
        val account = identified() ?: return null
        if (signedIn != started) return null
        val headers = listOf(
            userAgent,
            "Depth" to "1",
            "Content-Type" to "application/xml",
            "Authorization" to account.authorization,
        )
        val reply = tryOrNull { Requests.data(cloudFilesURL(account, path), "PROPFIND", headers, cloudListingBody, timeout = 30.0, sameServer = true) }
        if (reply == null || reply.status != 207) return null
        val folder = withContext(Dispatchers.Default) { parseCloudFolder(reply.body, account, path) }
        if (signedIn != started) return null
        pictures[path] = folder.pictures
        return folder.items
    }

    // MARK: Covers

    /**
     * The cover lying beside a song on the server, for a song with none inside it: cover.jpg,
     * folder.jpg and the rest, chosen as on the phone. For one disc of an album it is looked for
     * in the album's folder too, never above `within`. Each folder is asked about once while the
     * app is open, and its picture is fetched only when it is not the one kept on the phone.
     */
    suspend fun folderCover(item: CloudItem, within: String): EmbeddedArtwork? {
        val started = signedIn
        for (folder in coverFolders(item.path, within)) {
            if (folderCovers.containsKey(folder)) {
                folderCovers[folder]?.let { return it }
                continue
            }
            val found = fetchCover(folder)
            if (signedIn != started) return null
            // When the server could not answer, the cover kept from before stands in, and the
            // folder is asked about again the next time.
            if (found.answered) folderCovers[folder] = found.art
            found.art?.let { return it }
        }
        return null
    }

    /**
     * A folder's cover found earlier, without asking the server: this time the app is open, or
     * before and kept on the phone.
     */
    fun knownFolderCover(item: CloudItem): EmbeddedArtwork? {
        for (folder in coverFolders(item.path, "")) {
            if (folderCovers.containsKey(folder)) {
                folderCovers[folder]?.let { return it }
                continue
            }
            keptCover(folder)?.let { return it }
        }
        return null
    }

    /** The cover kept on the phone for a folder. Read from the phone once, then from memory. */
    private fun keptCover(folder: String): EmbeddedArtwork? {
        if (keptRead.containsKey(folder)) return keptRead[folder]
        val art = kept.picture(keptName(folder))
        keptRead[folder] = art
        return art
    }

    private class FolderCover(val art: EmbeddedArtwork?, val answered: Boolean)

    /**
     * The cover in a folder, or in a folder of scans inside it, and whether the server answered.
     * A picture is fetched only when it is not the one kept: a different file, size or date.
     */
    private suspend fun fetchCover(folder: String): FolderCover {
        val started = signedIn
        if (pictures[folder] == null) fetchListing(folder)?.let { listings = listings + (folder to it) }
        if (signedIn != started) return FolderCover(null, answered = false)
        if (pictures[folder] == null) return FolderCover(keptCover(folder), answered = false)
        var unsure = false
        val candidates = mutableListOf(folder to (pictures[folder] ?: emptyList()))
        // A folder of scans inside the album's folder.
        for (sub in listings[folder] ?: emptyList()) {
            if (!sub.isFolder || sub.name.lowercase() !in scanFolderNames) continue
            if (pictures[sub.path] == null) fetchListing(sub.path)?.let { listings = listings + (sub.path to it) }
            if (signedIn != started) return FolderCover(null, answered = false)
            if (pictures[sub.path] == null) unsure = true
            candidates += sub.path to (pictures[sub.path] ?: emptyList())
        }
        for ((place, found) in candidates) {
            val chosen = folderCoverName(found.map { it.name }, place.substringAfterLast('/')) ?: continue
            val picture = found.firstOrNull { it.name == chosen } ?: continue
            if ((picture.byteLength ?: 0) >= EmbeddedArtwork.maxBytes) continue
            val mark = "${picture.path}\n${picture.byteLength ?: -1}\n${picture.modifiedAtMillis}"
            if (kept.mark(keptName(folder)) == mark) keptCover(folder)?.let { return FolderCover(it, answered = true) }
            val bytes = download(picture)
            if (signedIn != started) return FolderCover(null, answered = false)
            if (bytes == null) {
                unsure = true
                continue
            }
            val shrunk = withContext(Dispatchers.Default) { EmbeddedArtwork.of("", bytes)?.let { shrunkCover(it) } }
            // Kept only for the account it was fetched for.
            if (signedIn != started) return FolderCover(null, answered = false)
            if (shrunk != null) {
                kept.keep(shrunk, mark, keptName(folder))
                keptRead[folder] = shrunk
                return FolderCover(shrunk, answered = true)
            }
        }
        if (unsure) return FolderCover(keptCover(folder), answered = false)
        // The folder has no cover now, so one kept from before is not shown any more.
        kept.forget(keptName(folder))
        keptRead[folder] = null
        return FolderCover(null, answered = true)
    }

    /** A picture from the server. Null for anything that is not a picture. */
    private suspend fun download(picture: CloudItem): ByteArray? {
        val account = identified() ?: return null
        val reply = tryOrNull {
            Requests.data(
                cloudFilesURL(account, picture.path),
                headers = listOf(userAgent, "Authorization" to account.authorization),
                timeout = 30.0,
                limit = EmbeddedArtwork.maxBytes - 1,
                sameServer = true,
            )
        }
        if (reply == null || reply.status != 200) return null
        return reply.body
    }

    /** What is under a folder: the audio files, how many folders the server did not give, and whether there was more. */
    class Everything(val files: List<CloudItem>, val missed: Int, val more: Boolean)

    /**
     * Every audio file under a folder, including the folders inside it, in the order they are
     * listed, how many folders the server did not give, and whether there was more than `limit`.
     */
    suspend fun everything(under: String, limit: Int = 2000): Everything {
        val started = signedIn
        val files = mutableListOf<CloudItem>()
        val waiting = ArrayDeque(listOf(under))
        var missed = 0
        while (waiting.isNotEmpty() && files.size < limit) {
            val folder = waiting.removeFirst()
            val found = fetchListing(folder)
            // Signed out, or in as someone else: nothing more is asked, and nothing found is added.
            if (signedIn != started) return Everything(emptyList(), 0, false)
            if (found == null) {
                missed += 1
                continue
            }
            val items = found
            listings = listings + (folder to items)
            files += items.filter { !it.isFolder }
            waiting += items.filter { it.isFolder }.map { it.path }
        }
        return Everything(files.take(limit), missed, files.size > limit || waiting.isNotEmpty())
    }

    // MARK: Files

    /**
     * Where a file from the server is kept on the phone while it is being played. The name comes
     * from the account as well as the path, so a file fetched for one account is never taken for
     * another's at the same path, and from its date and size, so one replaced on the server is
     * fetched again.
     */
    fun local(item: CloudItem): File =
        File(cache, place(item) + "-" + stableName("${item.modifiedAtMillis}/${item.byteLength ?: -1}") + "." + pathExtension(item.path).lowercase())

    /** The part of a kept file's name that says which file on the server it is, whatever its date. */
    private fun place(item: CloudItem): String = stableName(accountKey + "\n" + item.path)

    /** Lets go of copies of this file as it was on the server before, which nothing asks for any more. */
    private fun dropOlder(item: CloudItem) {
        val place = place(item)
        val current = local(item).name
        for (name in cache.list().orEmpty()) {
            if (name != current && (name.startsWith("$place-") || name.startsWith("$place."))) File(cache, name).delete()
        }
    }

    /** The server and the name signed in with, which say whose files these are. */
    private val accountKey: String get() = account?.let { it.server + "\n" + it.user } ?: ""

    /** The name a folder's cover is kept under on the phone, for this account only. */
    private fun keptName(folder: String): String = accountKey + "\n" + folder

    fun isLocal(item: CloudItem): Boolean = local(item).exists()

    /** Whether the file is on its way from the server, asked for by someone. */
    fun isFetching(item: CloudItem): Boolean = fetching.containsKey(item.path)

    /**
     * Fetches a file from the server unless it is already on the phone, and returns where it is.
     * A file asked for again while it is on its way is fetched once: playing a song asks for the
     * next one, and so does the song starting.
     */
    suspend fun file(item: CloudItem): File {
        val started = signedIn
        if (local(item).exists()) return local(item)
        fetching[item.path]?.let { return it.await() }
        val account = identified() ?: throw IOException("Not signed in to Nextcloud.")
        if (signedIn != started) throw IOException("Signed out of Nextcloud.")
        val destination = local(item)
        // Asked for again while the account's id was being asked for.
        if (destination.exists()) return destination
        fetching[item.path]?.let { return it.await() }
        val fetch = session.async(start = CoroutineStart.LAZY) {
            val arrival = File(arriving, java.util.UUID.randomUUID().toString())
            try {
                val status = Requests.download(
                    cloudFilesURL(account, item.path),
                    arrival,
                    headers = listOf(userAgent, "Authorization" to account.authorization),
                    timeout = 60.0,
                    sameServer = true,
                )
                // Signed out while it came: it is not kept, for this account or the next.
                if (signedIn != started) throw IOException("Signed out of Nextcloud.")
                if (status != 200) throw IOException("The server answered $status.")
                destination.parentFile?.mkdirs()
                if (!arrival.renameTo(destination)) {
                    destination.delete()
                    if (!arrival.renameTo(destination)) throw IOException("Could not keep ${item.name}.")
                }
                dropOlder(item)
                destination
            } finally {
                // Gone already when it was kept.
                arrival.delete()
                if (signedIn == started) fetching.remove(item.path)
            }
        }
        fetching[item.path] = fetch
        return fetch.await()
    }

    fun forget(item: CloudItem) {
        local(item).delete()
    }

    /** A file name that depends only on the path, with nothing from the server in it but hex. */
    fun stableName(path: String): String = app.onepod.core.stableName(path)

    private companion object {
        /**
         * What the app calls itself to the server. On the iPhone it is "1Pod (iPhone)" for the
         * sign-in and the system's own for the rest; here it is the same for all, and says no more
         * about the phone than that it is one.
         */
        val userAgent = "User-Agent" to "1Pod (Android)"
    }
}

/** Opens an address in the phone's browser. */
internal fun browser(context: Context): (String) -> Unit = { address ->
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}

/** `NSString.pathExtension`: what follows the last dot of the last component, if it is not the first character. */
internal fun pathExtension(path: String): String {
    val name = path.trimEnd('/').substringAfterLast('/')
    val dot = name.lastIndexOf('.')
    return if (dot <= 0) "" else name.substring(dot + 1)
}

/** Swift's `URL.host`: the host of a web address, without brackets around an IPv6 one, or null. */
internal fun hostOf(address: String): String? {
    val start = address.indexOf("://")
    if (start < 0) return null
    var authority = address.substring(start + 3).takeWhile { it != '/' && it != '?' && it != '#' }
    authority = authority.substringAfterLast('@')
    val host = if (authority.startsWith("[")) authority.substringBefore(']').removePrefix("[") else authority.substringBefore(':')
    return host.ifEmpty { null }
}

/** The account lives in the keychain, on this device only, and is not part of any backup that leaves it. */
internal class CloudKeychain(private val keychain: Keychain) {
    fun save(account: CloudAccount) {
        keychain.save(service, "account", storedJson.encodeToString(CloudAccount.serializer(), account).toByteArray(Charsets.UTF_8))
    }

    fun load(): CloudAccount? {
        val data = keychain.load(service, "account") ?: return null
        return try {
            storedJson.decodeFromString(CloudAccount.serializer(), String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    fun delete() {
        keychain.delete(service, "account")
    }

    private companion object {
        const val service = "app.1pod.player.nextcloud"
    }
}

/**
 * The one screen that is not on the LCD: typing a server address with a click wheel would be
 * unkind. A dialog over the player, showing what `CloudLibrary` says. `onCancel` stops the
 * sign-in and closes it; `onClose` only closes it, as swiping the iPhone's sheet away does, and
 * is called by itself once the listener has signed in.
 */
@Composable
fun CloudSetupSheet(
    signingIn: Boolean,
    note: String,
    account: CloudAccount?,
    onConnect: (String) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    val typing = remember { FocusRequester() }
    ClosesOnSignIn(account, onClose)
    SetupSheet(title = "Nextcloud", onCancel = onCancel, onDismiss = onClose) { style ->
        SheetSection(
            style,
            header = "Your Nextcloud address",
            footer = "You sign in on your own server, in your browser. 1Pod gets an app password for your files that you can revoke there at any time. It never sees your real password, and it talks to no other server.",
        ) {
            SheetField(
                style,
                value = address,
                onValueChange = { address = it },
                placeholder = "cloud.example.org",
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
                title = if (signingIn) "Waiting for you to sign in…" else "Continue in browser",
                enabled = !signingIn && !isBlankSpaces(address),
                onClick = { onConnect(address) },
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { typing.requestFocus() } }
}

/** Calls `onClose` when an account arrives while the sheet is open, as the sheet's `onChange` does. */
@Composable
internal fun <T> ClosesOnSignIn(account: T?, onClose: () -> Unit, clear: () -> Unit = {}) {
    val opened = remember { mutableStateOf(account) }
    LaunchedEffect(account) {
        if (account != opened.value) {
            opened.value = account
            if (account != null) {
                clear()
                onClose()
            }
        }
    }
}

// MARK: The sheets' look, shared with the music server's

/** The colours of the iPhone's grouped forms, light or dark as the phone is set. */
internal class SheetStyle(dark: Boolean) {
    val back = if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)
    val cell = if (dark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)
    val ink = if (dark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val secondary = if (dark) Color(0xFF8E8E93) else Color(0xFF6D6D72)
    val placeholder = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val accent = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val rule = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
}

/** A sheet that rises from the bottom over the player, with a title and Cancel, and moves up for the keyboard. */
@Composable
internal fun SetupSheet(title: String, onCancel: () -> Unit, onDismiss: () -> Unit, content: @Composable ColumnScope.(SheetStyle) -> Unit) {
    val style = SheetStyle(isSystemInDarkTheme())
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(style.back)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    BasicText(
                        "Cancel",
                        style = TextStyle(color = style.accent, fontSize = 17.sp),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clickable(role = Role.Button, onClick = onCancel)
                            .padding(vertical = 12.dp),
                    )
                    BasicText(title, style = TextStyle(color = style.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold))
                }
                content(style)
            }
        }
    }
}

/** A group of rows with a small header above and a note below, as a Form's Section. */
@Composable
internal fun SheetSection(style: SheetStyle, header: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = if (header == null) 20.dp else 16.dp)) {
        if (header != null) {
            BasicText(
                header.uppercase(),
                style = TextStyle(color = style.secondary, fontSize = 13.sp),
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
            )
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(style.cell), content = content)
        if (!footer.isNullOrEmpty()) {
            BasicText(
                footer,
                style = TextStyle(color = style.secondary, fontSize = 13.sp, lineHeight = 18.sp),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
            )
        }
    }
}

/** A one-line text field in a section, with its placeholder shown while it is empty. */
@Composable
internal fun SheetField(
    style: SheetStyle,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardOptions,
    actions: KeyboardActions,
    modifier: Modifier = Modifier,
    hidden: VisualTransformation = VisualTransformation.None,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(color = style.ink, fontSize = 17.sp),
        cursorBrush = SolidColor(style.accent),
        keyboardOptions = keyboard,
        keyboardActions = actions,
        visualTransformation = hidden,
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) BasicText(placeholder, style = TextStyle(color = style.placeholder, fontSize = 17.sp))
                field()
            }
        },
    )
}

/** A rule between two rows of a section, inset as the iPhone's are. */
@Composable
internal fun SheetRule(style: SheetStyle) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp)) {
        Spacer(Modifier.fillMaxWidth().heightIn(min = 0.5.dp, max = 0.5.dp).background(style.rule))
    }
}

/** A row that is a button, in the accent colour, grey while it cannot be pressed. */
@Composable
internal fun SheetButton(style: SheetStyle, title: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        BasicText(
            title,
            style = TextStyle(color = if (enabled) style.accent else style.secondary.copy(alpha = 0.6f), fontSize = 17.sp, textAlign = TextAlign.Start),
        )
    }
}

/** The two rows for a name and a password, shared by the sheets that ask for them. */
@Composable
internal fun LoginFields(
    style: SheetStyle,
    user: String,
    onUserChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    userField: FocusRequester,
    passwordField: FocusRequester,
    onGo: () -> Unit,
) {
    SheetField(
        style,
        value = user,
        onValueChange = onUserChange,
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
        onValueChange = onPasswordChange,
        placeholder = "Password",
        keyboard = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
        ),
        actions = KeyboardActions(onGo = { onGo() }),
        modifier = Modifier.focusRequester(passwordField),
        hidden = PasswordVisualTransformation(),
    )
}
