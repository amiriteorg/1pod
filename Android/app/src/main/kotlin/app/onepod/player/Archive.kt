package app.onepod.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.onepod.core.ArchiveFile
import app.onepod.core.ArchiveItem
import app.onepod.core.ArchiveShelf
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.Page
import app.onepod.core.Track
import app.onepod.core.archiveCoverURL
import app.onepod.core.archiveFileURL
import app.onepod.core.archiveItemURL
import app.onepod.core.archiveLibraryPath
import app.onepod.core.archiveListURL
import app.onepod.core.archivePictureURL
import app.onepod.core.archiveSong
import app.onepod.core.archiveTags
import app.onepod.core.isArchiveCover
import app.onepod.core.parseArchiveFiles
import app.onepod.core.parseArchiveList
import app.onepod.core.serverTrack
import app.onepod.core.shrunkCover
import app.onepod.core.sizeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/Archive.swift.

/**
 * LibriVox audiobooks and the Internet Archive's free music. A list is asked for when its page is
 * opened, and a search sends what was typed; nothing about the listener goes with either. What is
 * downloaded becomes a book or an album in the library like any other. Runs on the main thread.
 */
class ArchiveLibrary internal constructor(private val scope: CoroutineScope) {
    constructor() : this(mainScope())

    /** What an item holds, once it has been opened. */
    data class Contents(val files: List<ArchiveFile>, val picture: String?)

    var lists by mutableStateOf<Map<ArchiveShelf, List<ArchiveItem>>>(emptyMap())
        private set
    var contents by mutableStateOf<Map<String, Contents>>(emptyMap())
        private set

    /** Shelves, by their name, and items being asked for, or that could not be read. */
    var loading by mutableStateOf<Set<String>>(emptySet())
        private set
    var failed by mutableStateOf<Set<String>>(emptySet())
        private set
    var arrivals by mutableIntStateOf(0)
        private set
    var onArrival: (() -> Unit)? = null

    /** The shelf the search is on. Moving to the other one starts it afresh. */
    private var searched by mutableStateOf(ArchiveShelf.books)
    var shelf: ArchiveShelf
        get() = searched
        set(value) {
            if (value == searched) return
            searched = value
            query = ""
            keyIndex = SearchKeys.start
        }
    private var typed by mutableStateOf("")
    var query: String
        get() = typed
        set(value) {
            if (value == typed) return
            typed = value
            searchSoon()
        }
    var keyIndex by mutableIntStateOf(SearchKeys.start)
    var results by mutableStateOf<List<ArchiveItem>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var searchNote by mutableStateOf("")
        private set

    private var searchTask: Job? = null
    private val covers = CoverCache(megabytes = 24)
    private val coverAsked = HashSet<String>()

    private suspend fun ask(url: String?): ByteArray? {
        if (url == null) return null
        val reply = tryOrNull { Requests.data(url, headers = headers, timeout = timeout) } ?: return null
        return if (reply.status == 200) reply.body else null
    }

    private suspend fun items(url: String?): List<ArchiveItem>? = ask(url)?.let { withContext(Dispatchers.Default) { parseArchiveList(it) } }

    fun load(shelf: ArchiveShelf, force: Boolean = false) {
        val key = shelf.name
        if (key in loading || !force && lists[shelf] != null) return
        loading = loading + key
        failed = failed - key
        scope.launch {
            try {
                val found = items(archiveListURL(shelf))
                PageClock.settled()
                if (found != null) lists = lists + (shelf to found) else failed = failed + key
            } finally {
                loading = loading - key
            }
        }
    }

    fun open(item: ArchiveItem, on: ArchiveShelf, force: Boolean = false) {
        if (item.id in loading || !force && contents[item.id] != null) return
        loading = loading + item.id
        failed = failed - item.id
        scope.launch {
            try {
                val data = ask(archiveItemURL(item.id))
                val read = withContext(Dispatchers.Default) {
                    data?.let { parseArchiveFiles(it, on) }?.let { Contents(files = it, picture = archivePictureURL(item.id, data)) }
                }
                PageClock.settled()
                if (read != null) contents = contents + (item.id to read) else failed = failed + item.id
            } finally {
                loading = loading - item.id
            }
        }
    }

    /** The small picture an item is listed with. */
    fun cover(id: String): ImageBitmap? {
        observe(arrivals)
        covers.image(id)?.let { return it }
        if (!coverAsked.add(id)) return null
        val url = archiveCoverURL(id) ?: return null
        scope.launch {
            val data = ask(url) ?: return@launch
            val image = withContext(Dispatchers.Default) { Lookup.picture(data) } ?: return@launch
            if (!isArchiveCover(image.width, image.height)) return@launch
            PageClock.settled()
            covers.hold(image, id)
            coverAsked.remove(id)
            arrivals += 1
            onArrival?.invoke()
        }
        return null
    }

    /** The picture to keep with an item's files: its own, or the small one. */
    suspend fun picture(item: ArchiveItem): EmbeddedArtwork? {
        for (url in listOf(contents[item.id]?.picture, archiveCoverURL(item.id))) {
            val data = ask(url) ?: continue
            val art = withContext(Dispatchers.Default) {
                val image = Lookup.picture(data)
                if (image == null || !isArchiveCover(image.width, image.height)) null else EmbeddedArtwork.of("", data)?.let { shrunkCover(it) }
            }
            if (art != null) return art
        }
        return null
    }

    private fun searchSoon() {
        searchTask?.cancel()
        val term = trimmingSpaces(query)
        val url = if (characterCount(term) >= 2) archiveListURL(shelf, term) else null
        if (url == null) {
            results = emptyList()
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = scope.launch {
            delay(650)
            val found = items(url)
            results = found ?: emptyList()
            searchNote = if (found == null) "Could not reach the Internet Archive." else if (found.isEmpty()) "Nothing found." else ""
            searching = false
        }
    }

    internal companion object {
        /** Seconds a request waits with nothing arriving. */
        const val timeout = 40.0

        val headers = listOf("User-Agent" to "1Pod")
    }
}

internal fun AppModel.archiveRows(shelf: ArchiveShelf): List<PageRow> {
    val rows = mutableListOf(
        PageRow("Search", "›") {
            archive.shelf = shelf
            open(Page.ArchiveSearch(shelf, index = 0))
        },
    )
    val list = archive.lists[shelf]
    if (list == null) {
        rows.add(PageRow(if (shelf.name in archive.failed) "Could not load. Press to retry." else "Loading…") { archive.load(shelf, force = true) })
        return rows
    }
    rows += list.map { item -> PageRow(archiveRow(item), press = { openArchive(item, shelf) }) }
    return rows
}

internal fun archiveRow(item: ArchiveItem): LCDRow =
    LCDRow(title = item.title, hint = item.creator.ifEmpty { "›" }, thumb = LCDRow.Thumb.Cover(CoverRef.Archive(item.id)))

internal fun AppModel.openArchive(item: ArchiveItem, on: ArchiveShelf) {
    archive.open(item, on)
    openWhenReady(Page.ArchiveItem(on, item, index = 0)) { item.id !in archive.loading }
}

/** A book or an album: download it, or press a part of it to listen first. */
internal fun AppModel.archiveItemRows(item: ArchiveItem, on: ArchiveShelf): List<PageRow> {
    val held = archive.contents[item.id]
        ?: return listOf(PageRow(if (item.id in archive.failed) "Could not load. Press to retry." else "Loading…") { archive.open(item, on, force = true) })
    if (held.files.isEmpty()) return listOf(PageRow("Nothing here that 1Pod can play"))
    val paths = held.files.map { archiveLibraryPath(item, it, on) }
    val here = countOnPhone(paths)
    val first = fetchRow("archive/" + item.id) ?: if (here >= paths.size) {
        PageRow("On this phone", "›") { openKept(paths[0]) }
    } else {
        val size = sizeText(held.files.sumOf { it.byteLength })
        PageRow(if (here > 0) "Download the Rest" else "Download", if (here > 0) "$here of ${paths.size}" else size) { keep(item, on, held.files) }
    }
    val playing = playback.track?.id
    return listOf(first) + held.files.map { file ->
        val track = serverTrack(archiveSong(item, file, on))
        val hint = if (track != null && track.id == playing) "▶" else if (file.seconds > 0) clock(file.seconds.toDouble()) else ""
        PageRow(file.title, hint) { listen(file, item, held.files, on) }
    }
}

private fun AppModel.keep(item: ArchiveItem, on: ArchiveShelf, files: List<ArchiveFile>) {
    val parts = files.mapNotNull { file ->
        val url = archiveFileURL(item.id, file) ?: return@mapNotNull null
        Fetch.Part(file.title, archiveLibraryPath(item, file, on), file.byteLength, archiveTags(item, file, on)) { Fetch.Request(url, ArchiveLibrary.headers) }
    }
    fetch("archive/" + item.id, Fetch(item.title, parts, timeout = ArchiveLibrary.timeout, cover = { archive.picture(item) }))
}

/** Plays a part from the Archive, and the rest after it. Nothing is kept. */
private fun AppModel.listen(file: ArchiveFile, of: ArchiveItem, among: List<ArchiveFile>, on: ArchiveShelf) {
    val known = streams.toMutableMap()
    val list = among.mapNotNull { part ->
        val track = serverTrack(archiveSong(of, part, on)) ?: return@mapNotNull null
        val url = archiveFileURL(of.id, part) ?: return@mapNotNull null
        known[track.id.rawValue] = ArchiveStream(track, url, of, part.seconds)
        track
    }
    streams = known
    val track = serverTrack(archiveSong(of, file, on)) ?: return
    if (list.none { it.id == track.id }) return
    streamFailure = null
    play(track, list)
}

internal val AppModel.archiveSearchRows: List<LCDRow> get() = archive.results.map { archiveRow(it) }

/** A recording on the Internet Archive that has been put on a list to play. */
internal class ArchiveStream(val track: Track, val address: String, val item: ArchiveItem, val seconds: Int)
