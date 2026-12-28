package app.onepod.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.onepod.core.Page
import app.onepod.core.RadioList
import app.onepod.core.SavedStations
import app.onepod.core.ServerStation
import app.onepod.core.parseRadioStations
import app.onepod.core.radioListURL
import app.onepod.core.radioSearchURLs
import app.onepod.core.stationTrack
import app.onepod.core.storedJson
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Ported from iOS/1Pod/Radio.swift.

/**
 * Internet radio. The stations the listener keeps are on the phone. Lists and searches come from
 * Radio Browser, an open directory, when a page that shows them is opened; a search sends what
 * was typed. A station then plays from its own address. Runs on the main thread.
 */
class RadioDirectory internal constructor(root: File, private val scope: CoroutineScope) {
    constructor(root: File) : this(root, mainScope())

    var saved by mutableStateOf(SavedStations())
        private set
    var lists by mutableStateOf<Map<RadioList, List<ServerStation>>>(emptyMap())
        private set
    var loading by mutableStateOf<Set<RadioList>>(emptySet())
        private set
    var failed by mutableStateOf<Set<RadioList>>(emptySet())
        private set

    private var typed by mutableStateOf("")
    var query: String
        get() = typed
        set(value) {
            if (value == typed) return
            typed = value
            searchSoon()
        }
    var keyIndex by mutableIntStateOf(SearchKeys.start)
    var results by mutableStateOf<List<ServerStation>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var searchNote by mutableStateOf("")
        private set

    /** The time, in milliseconds. */
    internal var now: () -> Long = System::currentTimeMillis

    private val file = File(root, "radio.json")

    /** When each list was read, in milliseconds since 1970. */
    private val read = HashMap<RadioList, Long>()
    private var searchTask: Job? = null

    init {
        try {
            saved = storedJson.decodeFromString(SavedStations.serializer(), file.readText())
        } catch (_: Exception) {
            // None are kept yet.
        }
    }

    /** Keeps a station, or lets go of one that is kept. Says which it did. */
    fun toggle(station: ServerStation): Boolean {
        val keep = !saved.holds(station)
        saved = if (keep) saved.save(station) else saved.remove(station)
        writeAtomically(file, storedJson.encodeToString(SavedStations.serializer(), saved).toByteArray(Charsets.UTF_8))
        return keep
    }

    /** Asks for a list unless it was read in the last hour. */
    fun load(list: RadioList, force: Boolean = false) {
        if (list in loading || !force && lists[list] != null && now() - (read[list] ?: 0) <= 3_600_000) return
        loading = loading + list
        failed = failed - list
        scope.launch {
            try {
                val found = stations(radioListURL(list))
                PageClock.settled()
                if (found != null) {
                    lists = lists + (list to found)
                    read[list] = now()
                } else if (lists[list] == null) {
                    failed = failed + list
                }
            } finally {
                loading = loading - list
            }
        }
    }

    private suspend fun stations(url: String?): List<ServerStation>? {
        if (url == null) return null
        val reply = tryOrNull { Requests.data(url, headers = headers, timeout = 20.0) } ?: return null
        if (reply.status != 200) return null
        return withContext(Dispatchers.Default) { parseRadioStations(reply.body) }
    }

    /** Waits for typing to settle, then looks for stations by name, and by kind after those. */
    private fun searchSoon() {
        searchTask?.cancel()
        val term = trimmingSpaces(query)
        if (characterCount(term) < 2) {
            results = emptyList()
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = scope.launch {
            delay(650)
            val found = mutableListOf<ServerStation>()
            var answered = false
            for (url in radioSearchURLs(term)) {
                val more = stations(url) ?: continue
                answered = true
                found += more.filter { station -> found.none { it.id == station.id } }
            }
            results = found
            searchNote = if (!answered) "Could not reach the radio directory." else if (found.isEmpty()) "No stations found." else ""
            searching = false
        }
    }

    private companion object {
        val headers = listOf("User-Agent" to "1Pod")
    }
}

/**
 * Keeps a station, or lets it go. The kept ones come first in Radio, so the way back there
 * follows the row it was left at.
 */
internal fun AppModel.keepOrLetGo(station: ServerStation): Boolean {
    val before = radio.saved.stations.size
    val kept = radio.toggle(station)
    val moved = radio.saved.stations.size - before
    navigation = navigation.copy(backStack = navigation.backStack.map { page ->
        if (page is Page.Radio && page.index >= before) Page.Radio(index = page.index + moved) else page
    })
    return kept
}

/** Radio: the stations kept, then where to find more. */
internal fun AppModel.radioRows(): List<PageRow> {
    val kept = radio.saved.stations
    val rows = kept.map { stationRow(it, kept, hint = "") }.toMutableList()
    rows.add(PageRow("Popular", "›") { openRadioList(RadioList.Popular) })
    // The country the phone is set to, whose stations are likely wanted most.
    val code = Locale.getDefault().country
    if (code.length == 2) {
        val list = RadioList.Country(code)
        rows.add(PageRow(list.title, "›") { openRadioList(list) })
    }
    rows.add(PageRow("Genres", "›") { open(Page.RadioGenres(index = 0)) })
    rows.add(PageRow("Search", "›") { open(Page.RadioSearch(index = 0)) })
    if (kept.isEmpty()) rows.add(PageRow("Hold the center on a station to keep it."))
    return rows
}

internal fun AppModel.radioGenreRows(): List<PageRow> =
    RadioList.genres.map { name -> PageRow(name, "›") { openRadioList(RadioList.Genre(name)) } }

internal fun AppModel.radioListRows(list: RadioList): List<PageRow> {
    val found = radio.lists[list]
        ?: return listOf(PageRow(if (list in radio.failed) "Could not load. Press to retry." else "Loading…") { radio.load(list, force = true) })
    if (found.isEmpty()) return listOf(PageRow("No stations found."))
    return found.map { stationRow(it, found, hint = it.country ?: "") }
}

private fun AppModel.stationRow(station: ServerStation, list: List<ServerStation>, hint: String): PageRow {
    val playing = playback.track?.let { it.id == stationTrack(station)?.id } == true
    val mark = if (playing) "▶" else if (hint.isNotEmpty() && radio.saved.holds(station)) "✓" else hint
    return PageRow(LCDRow(title = station.name, hint = mark), press = { tune(station, list) }, hold = { holdStation(station) })
}

private fun AppModel.openRadioList(list: RadioList) {
    radio.load(list)
    openWhenReady(Page.RadioList(list, index = 0)) { list !in radio.loading }
}

internal val AppModel.radioSearchRows: List<LCDRow>
    get() = radio.results.map { LCDRow(title = it.name, hint = if (radio.saved.holds(it)) "✓" else it.country ?: "") }

/** Held on a station, its menu opens: whether it is kept. */
internal fun AppModel.holdStation(station: ServerStation) {
    val track = noted(station) ?: return
    heldTracks = listOf(track)
    open(Page.SongMenu(track.id, index = 0))
}
