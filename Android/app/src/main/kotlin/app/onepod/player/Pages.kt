package app.onepod.player

import android.net.Uri
import app.onepod.core.ListenState
import app.onepod.core.Page
import app.onepod.core.PodcastRef
import app.onepod.core.ServerKind
import app.onepod.core.ServerPlace
import app.onepod.core.ShelfPlace
import app.onepod.core.StoragePart
import app.onepod.core.StorageShare
import app.onepod.core.audiobookKey
import app.onepod.core.showList
import app.onepod.core.sizeText
import app.onepod.core.spareCopies
import app.onepod.core.storageShares
import app.onepod.core.storedBytes

// Ported from iOS/1Pod/Pages.swift. There is no Apple Watch row, and Export podcasts asks where to
// save the list with the system's own picker, where the iPhone has its share sheet.

/**
 * One row of a page the app fills: what it shows, and what the center does when it is pressed or
 * held on it. A row with nothing to do only says something.
 */
internal class PageRow(val row: LCDRow, val press: (() -> Unit)? = null, val hold: (() -> Unit)? = null) {
    constructor(title: String, hint: String = "", press: (() -> Unit)? = null) : this(LCDRow(title = title, hint = hint), press)
}

/**
 * The rows of the pages that are read and worked in one way: the wheel moves along them, the
 * center presses or holds the one it is on, and a touch does the same. Null for any other page.
 */
internal fun AppModel.pageRows(page: Page): List<PageRow>? = when (page) {
    is Page.Podcasts -> podcastRows()
    is Page.LatestEpisodes -> latestRows()
    is Page.PodcastShow -> showRows(page.show)
    is Page.PodcastMenu -> showMenuRows(page.show)
    is Page.EpisodeMenu -> episodeMenuRows(page.episode, page.show)
    is Page.Radio -> radioRows()
    is Page.RadioGenres -> radioGenreRows()
    is Page.RadioList -> radioListRows(page.list)
    is Page.Archive -> archiveRows(page.shelf)
    is Page.ArchiveItem -> archiveItemRows(page.item, page.shelf)
    is Page.BookServer -> bookServerRows(page.place)
    is Page.Accounts -> accountRows()
    is Page.Advanced -> advancedRows()
    is Page.Storage -> storageRows()
    is Page.StoragePart -> storageRows(page.part)
    else -> null
}

// MARK: Accounts

/** Settings › Accounts. A place that is signed in to opens; another asks to sign in. */
private fun AppModel.accountRows(): List<PageRow> = listOf(
    PageRow("Music server", server.account?.let { if (it.kind == ServerKind.subsonic) server.host else it.kind.title } ?: "Sign in") {
        if (server.account == null) showServerSetup = true else open(Page.Server(ServerPlace.root, index = 0))
    },
    PageRow("Audiobookshelf", books.account?.let { books.host } ?: "Sign in") {
        if (books.account == null) showBookSetup = true else openBookPlace(ShelfPlace.root)
    },
    PageRow("Nextcloud", cloud.account?.let { cloud.host } ?: "Sign in") {
        if (cloud.account == null) {
            showCloudSetup = true
        } else {
            cloud.list("")
            open(Page.Cloud("", index = 0))
        }
    },
    PageRow("Private podcast", "+") { askForLink(LinkAdder.Kind.privatePodcast) },
)

// MARK: Advanced

private fun AppModel.advancedRows(): List<PageRow> = listOf(
    PageRow("Online lookup", if (navigation.settings.lookup) "On" else "Off") { toggleLookup() },
    // Turning Lyrics on asks for the server's address first.
    PageRow("Lyrics", if (navigation.settings.lyricsServer == null) "Off" else "On") {
        if (navigation.settings.lyricsServer == null) showLyricsSetup = true else turnOffLyrics()
    },
    PageRow("Export podcasts", if (podcasts.subscriptions.isEmpty()) "None" else "${podcasts.subscriptions.size}") { exportShows() },
)

private fun AppModel.toggleLookup() {
    updateSettings { it.copy(lookup = !it.lookup) }
    if (navigation.settings.lookup) prefetchCovers() else lookup.stopFetching()
    attempt { store.saveSettings(navigation.settings) }
}

/** The subscribed shows as an OPML file, for another podcast app. */
private fun AppModel.exportShows() {
    if (podcasts.subscriptions.isEmpty()) {
        notice = "Subscribe to a podcast first."
        return
    }
    // A private feed is no use without its name and password, which are never written to a file.
    val shows = podcasts.subscriptions.filter { !podcasts.isPrivate(it.ref) }
    if (shows.isEmpty()) {
        notice = "Only private podcasts here, and those are not exported."
        return
    }
    exporting = showList(shows)
}

/** Writes the list where the listener chose. Null when the picker was closed without a place. */
internal fun AppModel.saveExport(to: Uri?) {
    val list = exporting ?: return
    exporting = null
    if (to == null) return
    task {
        val saved = AppModel.offMain { attempt { app.contentResolver.openOutputStream(to, "wt")?.use { it.write(list) } } }
        notice = if (saved == null) "Could not save the list." else "Podcasts exported"
    }
}

// MARK: Storage

private fun AppModel.shares(part: StoragePart): List<StorageShare> =
    storageShares(part, owned) { track -> podcasts.show(of = track.id)?.let { PodcastRef(it, podcasts.label(track.id)?.show?.title ?: "Podcast") } }

/** Settings › Storage: what takes up the phone, then what could go. */
private fun AppModel.storageRows(): List<PageRow> {
    val rows = StoragePart.entries.map { part ->
        PageRow(part.title, sizeText(shares(part).sumOf { it.bytes })) { open(Page.StoragePart(part, index = 0)) }
    }.toMutableList()
    val heard = owned.filter { podcasts.holds(it.id) && resumePoints.state(it.id) == ListenState.Played }
    val finished = shares(StoragePart.books).flatMap { share ->
        if (share.tracks.firstOrNull()?.let { bookmarks[audiobookKey(it).storageKey]?.finished } == true) share.tracks else emptyList()
    }
    val spares = spareCopies(owned.filter { !podcasts.holds(it.id) }, seconds = { expectedDuration(it) })
    for ((title, tracks) in listOf("Heard episodes" to heard, "Finished books" to finished, "Duplicate songs" to spares)) {
        if (tracks.isEmpty()) continue
        rows.add(PageRow(title, sizeText(storedBytes(tracks))) { askToDelete(AppModel.Deletion.Named(tracks, title.lowercase())) })
    }
    rows.add(PageRow("Free on this phone", sizeText(freeBytes)))
    return rows
}

private fun AppModel.storageRows(part: StoragePart): List<PageRow> {
    val found = shares(part)
    if (found.isEmpty()) return listOf(PageRow("Nothing here"))
    return found.map { share ->
        // A show stays when its episodes go, so the question names the episodes.
        val what = if (part != StoragePart.podcasts) "“${share.title}”" else if (share.tracks.size == 1) "1 episode" else "${share.tracks.size} episodes"
        PageRow(share.title, sizeText(share.bytes)) { askToDelete(AppModel.Deletion.Named(share.tracks, what)) }
    }
}
