package app.onepod.player

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import app.onepod.core.ArchiveShelf
import app.onepod.core.AudioChapter
import app.onepod.core.AudioTags
import app.onepod.core.Audiobook
import app.onepod.core.AudiobookBookmark
import app.onepod.core.AudiobookBookmarks
import app.onepod.core.AudiobookSpeed
import app.onepod.core.BookKey
import app.onepod.core.BookPlace
import app.onepod.core.CloudItem
import app.onepod.core.CollectionKind
import app.onepod.core.DailyMix
import app.onepod.core.DailyMixes
import app.onepod.core.DemoCatalog
import app.onepod.core.DimMode
import app.onepod.core.DownloadLine
import app.onepod.core.EmbeddedArtwork
import app.onepod.core.ExtraApp
import app.onepod.core.FeedbackEvent
import app.onepod.core.ImportFailureReason
import app.onepod.core.ImportItemResult
import app.onepod.core.ImportPresentation
import app.onepod.core.ImportReport
import app.onepod.core.ImportSource
import app.onepod.core.LibraryStore
import app.onepod.core.LinkProbe
import app.onepod.core.ListenState
import app.onepod.core.MadePlaylists
import app.onepod.core.MadePlaylistsCache
import app.onepod.core.MediaLibraryPlaylist
import app.onepod.core.MediaLibraryScan
import app.onepod.core.MixList
import app.onepod.core.NavCommand
import app.onepod.core.NavigationState
import app.onepod.core.NowPlayingGate
import app.onepod.core.NowPlayingInfo
import app.onepod.core.Page
import app.onepod.core.PlayHistory
import app.onepod.core.PlayRecord
import app.onepod.core.PlaybackCheckpoint
import app.onepod.core.PlaybackController
import app.onepod.core.PlaybackSession
import app.onepod.core.PlayerSettings
import app.onepod.core.PlaylistsRow
import app.onepod.core.PodcastEpisode
import app.onepod.core.PodcastRef
import app.onepod.core.PodcastShow
import app.onepod.core.QuizSong
import app.onepod.core.RepeatMode
import app.onepod.core.ResumePoints
import app.onepod.core.SavedQueue
import app.onepod.core.SensoryOutput
import app.onepod.core.ServerPlace
import app.onepod.core.ServerSong
import app.onepod.core.ServerStation
import app.onepod.core.SessionAction
import app.onepod.core.SessionCommand
import app.onepod.core.ShelfPlace
import app.onepod.core.ShuffleMode
import app.onepod.core.SleepSetting
import app.onepod.core.SleepTimer
import app.onepod.core.SmartPlaylist
import app.onepod.core.SongCopies
import app.onepod.core.SongIndex
import app.onepod.core.Track
import app.onepod.core.TrackID
import app.onepod.core.TransportRequest
import app.onepod.core.UserPlaylists
import app.onepod.core.WheelSpin
import app.onepod.core.AlbumMates
import app.onepod.core.AudioFormat
import app.onepod.core.audioDuration
import app.onepod.core.audiobookKey
import app.onepod.core.audiobookRelativePath
import app.onepod.core.audiobookRowHint
import app.onepod.core.bookmarkNoting
import app.onepod.core.booksByUse
import app.onepod.core.chapterIndex
import app.onepod.core.chapterSkipTarget
import app.onepod.core.coverCacheKey
import app.onepod.core.coverNames
import app.onepod.core.currentLyricLine
import app.onepod.core.describeTrack
import app.onepod.core.episodeFileName
import app.onepod.core.episodeTrack
import app.onepod.core.folderArtwork
import app.onepod.core.formatBookClock
import app.onepod.core.groupAlbums
import app.onepod.core.groupAudiobooks
import app.onepod.core.handOver
import app.onepod.core.importNotice
import app.onepod.core.indexLetter
import app.onepod.core.isPlaylistFile
import app.onepod.core.isStationList
import app.onepod.core.listedTracks
import app.onepod.core.localDay
import app.onepod.core.lyricsCanBeAsked
import app.onepod.core.mediaLibraryNotice
import app.onepod.core.mediaLibraryPersistentID
import app.onepod.core.menuRows
import app.onepod.core.newScratchFolder
import app.onepod.core.nowPlayingInfo
import app.onepod.core.parsePlaylistFile
import app.onepod.core.parseShowList
import app.onepod.core.playOrder
import app.onepod.core.playedIntoNextChapter
import app.onepod.core.playlistSongs
import app.onepod.core.playlistsRows
import app.onepod.core.readMP4Chapters
import app.onepod.core.readTags
import app.onepod.core.recordPlay
import app.onepod.core.reduce
import app.onepod.core.resumePlace
import app.onepod.core.sensoryOutputs
import app.onepod.core.serverLibraryPath
import app.onepod.core.serverTags
import app.onepod.core.serverTrack
import app.onepod.core.serverTrackID
import app.onepod.core.setRating
import app.onepod.core.shrunkCover
import app.onepod.core.similarSongs
import app.onepod.core.sizeText
import app.onepod.core.smartRewind
import app.onepod.core.stagingFailure
import app.onepod.core.stationAddresses
import app.onepod.core.stationTrack
import app.onepod.core.storedBytes
import app.onepod.core.storedJson
import app.onepod.core.stageCopy
import app.onepod.core.Surface
import androidx.compose.ui.graphics.toArgb
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

// Ported from iOS/1Pod/AppModel.swift: the hub every page, the wheel, the lock screen and the
// services talk to. One lives for the whole process, made in OnePodApplication, because the
// Activity and PlaybackService share it. Everything here runs on the main thread.
//
// Adapted:
// - The iTunes library is the phone's own music library, `phoneLibrary` (PhoneLibrary). Apple
//   Music, the Cloud & Apple Music opt-in, `cloudQueueItems`, `appleMusicTrackAdvanced`, the
//   "Open Music app" row and the restricted authorization are left out: Android has no system
//   music player to hand items to, and no such opt-in.
// - Picked files and folders come through the Storage Access Framework. A picked folder is walked
//   with DocumentsContract and its files are copied to staging files under their relative paths,
//   with the pictures beside them, and then go through the import exactly as on the iPhone. A
//   linked folder's bookmark is its tree address, whose read permission is kept.
// - Chapters are read with core's `readMP4Chapters`, from a file or from the phone library's
//   file through its descriptor. The iPhone's fallback, AVURLAsset's chapter tracks, has no
//   counterpart, so a book whose chapters are only a QuickTime chapter track shows none.
// - Night dim's Auto reads the system brightness setting, put on the slider's scale.
// - The background task that keeps the app awake between two tracks is a short partial wake lock.
// - The app icon is switched with activity-aliases, one per icon.

/** How far a selection has got: the file being copied, and how many there are. */
data class ImportProgress(val done: Int, val total: Int) {
    val fraction: Double get() = if (total > 0) max(0, done - 1).toDouble() / total else 0.0
}

/** Files and folders on their way into the library, and how they came. */
private class Selection(
    val uris: List<Uri>,
    /** Opened with 1Pod or shared to it, from another app. */
    val opened: Boolean = false,
    val asAudiobook: Boolean = false,
)

/** A picked file copied to the app's scratch folder, with what was read out of it on the way. */
internal data class StagedFile(val copy: File, val tags: AudioTags)

/** One of the icons offered in Settings: Swift's `(key:, set:, title:)`. `set` null is the default. */
data class AppIconChoice(val key: String, val set: String?, val title: String)

class AppModel(context: Context) {
    internal val app: Context = context.applicationContext
    /** Swift's `Task { }` on the main actor: it runs on the main thread, after what started it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    internal fun task(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(Dispatchers.Main, block = block)

    val store: LibraryStore

    /**
     * False when the library on disk could not be opened. An empty one in memory stands in, which
     * keeps nothing, so nothing is added to it; the next launch tries the library on disk again.
     */
    val libraryOpened: Boolean
    val playback: PlaybackController
    val extras: Extras
    val podcasts: PodcastLibrary
    val lookup: Lookup
    val cloud = CloudLibrary(app)
    val server = MusicServer(app)
    val lyrics = LyricsServer(app)
    val phoneLibrary = PhoneLibrary(app)
    val radio: RadioDirectory
    val archive = ArchiveLibrary()
    val books: BookServer
    val links = LinkAdder()
    private var pendingMediaSettings = false

    /** Shows the sheet for signing in to a music server. */
    var showServerSetup by mutableStateOf(false)

    /** Shows the sheet for signing in to Audiobookshelf. */
    var showBookSetup by mutableStateOf(false)

    /** A list of podcasts on its way out, while the system's picker asks where to save it. */
    var exporting by mutableStateOf<ByteArray?>(null)

    /** Shows the sheet for typing a Nextcloud address. */
    var showCloudSetup by mutableStateOf(false)

    /** Shows the sheet for turning Lyrics on with the address of a Lyrica server. */
    var showLyricsSetup by mutableStateOf(false)

    /** The icon in use: null is the default, otherwise the name of its set. */
    var iconSet by mutableStateOf(AppIcons.current(app))
        private set

    private fun useIcon(set: String?) {
        if (set == iconSet) return
        if (AppIcons.use(app, set)) iconSet = set else notice = "Could not change the icon."
    }

    private var cloudTracks by mutableStateOf<Map<String, Pair<Track, CloudItem>>>(emptyMap())

    /** Songs from the music server that have been put on a list to play, by track id. */
    private var serverTracks by mutableStateOf<Map<String, Pair<Track, ServerSong>>>(emptyMap())

    /**
     * Albums and playlists being kept on the phone, one at a time, in the order they were picked.
     * In memory only: the line ends with the app.
     */
    private var keepLine by mutableStateOf(DownloadLine<List<ServerSong>>())
    private var serverJob: Job? = null

    /**
     * Books, concerts and files being downloaded from the internet, one at a time, and how far the
     * one under way has got. In memory only, as the lines above.
     */
    internal var fetchLine by mutableStateOf(DownloadLine<Fetch>())
    internal var fetchShare by mutableDoubleStateOf(0.0)
    internal var fetchJob: Job? = null

    /** Recordings on the Internet Archive that have been put on a list to play, by track id. */
    internal var streams by mutableStateOf<Map<String, ArchiveStream>>(emptyMap())

    /** What was worked out for the loaded track's length. */
    private var expected: Pair<TrackID, Double>? = null

    /** Cached file durations so audiobook lists never re-open files while a page is drawn. */
    private val durationCache = HashMap<TrackID, Double>()

    /** Opens a page that is waiting a moment for what it shows. */
    private var opening: Job? = null

    /** Stations that have been put on a list to play, by track id. */
    private var radioTracks by mutableStateOf<Map<String, Pair<Track, ServerStation>>>(emptyMap())

    /** Those of them that are the music server's, which go when the listener signs out of it. */
    private val serverStations = HashSet<String>()

    /** The addresses left to try for a station, the one in use first. */
    private val radioChoices = HashMap<String, List<String>>()

    /** Stations whose answer has been looked at for a list already. */
    private val radioInspected = HashSet<String>()
    private var tuning: Job? = null

    /**
     * Goes up whenever the listener starts something: a song, a station, a skip. A start that waits
     * for a file or for a station's list goes ahead only if nothing was started meanwhile.
     */
    private var startTicket = 0

    /** A Nextcloud file being fetched to be played, and its path on the server. */
    private var pendingStart: Job? = null
    private var pendingCloudPath: String? = null

    /** Set when a song chosen could not be played, so the menus go back to where it was chosen. */
    private var refusedPlay = false
    private var lastReconnect = 0L

    /** What the station says it is playing. */
    var radioTitle by mutableStateOf("")
        private set

    /** The server song whose stream failed, so the notice is given once. */
    internal var streamFailure: TrackID? = null
    private var cloudSiblings: List<CloudItem> = emptyList()

    /**
     * Nextcloud folders being added, one at a time, in the order they were picked, each with the
     * page it was picked on. In memory only: the line ends with the app.
     */
    private var folderLine by mutableStateOf(DownloadLine<Page>())
    private var cloudJob: Job? = null
    private var importJob: Job? = null

    /** What waits for the selection being added: files opened with 1Pod. */
    private val importsWaiting = ArrayDeque<Selection>()

    /** Files opened from another app can come one by one. They are added together. */
    private var openedFiles: List<Uri> = emptyList()
    private var openedSoon: Job? = null

    /** What the lock screen was told last. */
    private val gate = NowPlayingGate()

    /** Held while one track gives way to the next, so the phone does not sleep in between. */
    private var awake: PowerManager.WakeLock? = null

    /** The sleeve drawn for a track with no cover, as a picture for the lock screen. */
    private val blankSleeve: ImageBitmap by lazy { drawBlankSleeve() }

    /** The playing track's cover at full size, read from its file for the lock screen. */
    private var sharpCover: Pair<TrackID, ImageBitmap?>? = null
    private var sharpJob: Job? = null
    private var coverJob: Job? = null
    private var detailsJob: Job? = null

    /** Set while a selection is being copied in. The LCD shows it until the last file is done. */
    var importing by mutableStateOf<ImportProgress?>(null)
        private set

    /** Set when the search line is tapped. The device view answers by raising the system keyboard. */
    var wantsKeyboard by mutableStateOf(false)

    private var typedSong by mutableStateOf("")

    /** The library search: what was typed, where the key strip stands, and what it found. */
    var songQuery: String
        get() = typedSong
        set(value) {
            if (value == typedSong) return
            typedSong = value
            searchLibrary()
        }
    var songKey by mutableIntStateOf(SearchKeys.start)
    internal var searchHits by mutableStateOf<List<SearchHit>>(emptyList())
        private set

    /** How many mixes were started from a song, so the next one from the same song is another. */
    private var mixTurn = 0

    /**
     * The list that plays, in the order it plays: the list a song was chosen from, shuffled if
     * Shuffle is on. Null means the whole collection.
     */
    var queue: List<Track>?
        get() = playOrdered
        private set(value) {
            playOrdered = value
            queueChanged = true
        }
    private var playOrdered by mutableStateOf<List<Track>?>(null)

    /** The same list in the order it was shown, so switching Shuffle off puts it back. */
    private var queueSource: List<Track>? = null
        set(value) {
            field = value
            queueChanged = true
        }

    /** The list has not been written down since it changed. */
    private var queueChanged = false

    /** The list of the last run, while songs of it may still come from the phone's music library. */
    private var lastQueue: SavedQueue? = null
    private val queueFile: File
    private var queueForNextPlay by mutableStateOf<List<Track>?>(null)

    /** A song is in the list twice, so its place in it is written down at every skip. */
    private var queueRepeats = false
    private var savedIndex: Int? = null

    /** The shuffle a play asks for, whatever Settings says. Shuffle Songs shuffles even with Shuffle off. */
    private var shuffleForNextPlay: ShuffleMode? = null

    /**
     * The track whose play was counted, until it plays again. A song that ended and was counted is
     * not counted a second time when the listener moves on from it.
     */
    private var countedPlay: TrackID? = null
    private var history by mutableStateOf<PlayHistory>(emptyMap())

    /** The daily mixes as first drawn today, and where they are kept. */
    private var keptMixes = DailyMixes()
    private val mixesFile: File
    private val madeCache = MadePlaylistsCache()

    /** True while the wheel is setting stars on Now Playing. */
    var rating by mutableStateOf(false)
        private set
    private var ratingIdle: Job? = null

    /** True while Now Playing shows the song's lyrics, the step after the stars when Lyrics is on. */
    var lyricsShown by mutableStateOf(false)
        private set

    /**
     * The line the wheel has moved the lyrics to, for the song it was moved on. Timed lyrics go
     * back to following the song a few seconds after the wheel stops.
     */
    private var lyricsScroll by mutableStateOf<Pair<TrackID, Int>?>(null)
    private var lyricsIdle: Job? = null
    private var screenBrightness by mutableDoubleStateOf(1.0)
    private val historyFile: File

    /** Where the listener is in each podcast episode, and which have been heard. */
    var resumePoints by mutableStateOf(ResumePoints())
        internal set
    private val resumeFile: File
    private var lastEpisodeSave = 0L
    private var lastCheckpointSave = 0L

    /** The listener's own playlists and On-The-Go. */
    var playlists by mutableStateOf(UserPlaylists())
        private set
    private val playlistsFile: File

    /** The songs a song or album menu is about, from the hold that opened it. */
    internal var heldTracks: List<Track> = emptyList()

    /** What the Delete page asks about. */
    private var pendingDeletion: Deletion? = null

    /** The playlist whose name is being typed, while the system's text field is up. */
    var renamingPlaylist by mutableStateOf<String?>(null)
    var renameText by mutableStateOf("")
    private val bookmarksFile: File
    internal var bookmarks by mutableStateOf<AudiobookBookmarks>(emptyMap())
    private var chaptersCache by mutableStateOf<Map<TrackID, List<AudioChapter>>>(emptyMap())
    private val chapterLoading = HashSet<TrackID>()
    private var lastBookmarkSave = 0L
    private var indexed: Pair<String, SongIndex>? = null
    internal var playWhenDownloaded: String? = null
    internal var autoDownloadSoon: Job? = null
    private val engine: MediaEngine
    private val haptics = Haptics(app)
    private val system = SystemAudio(app)
    private val soundCheck: SoundCheck
    private val audioDirectory: File
    private val session = PlaybackSession()
    private var seekIdle: Job? = null
    val sleep = SleepTimer()

    /** What the sleep timer is set to, for the views. The timer itself is not seen to change. */
    var sleepSetting by mutableStateOf(SleepSetting.off)
        private set

    /** Steps of the wheel that have not made a whole step of the timer yet. */
    private var sleepDebt = 0

    /** The music was playing when the quiz began, and goes on when it is left. */
    private var waitsForQuiz = false
    private val spin = WheelSpin()

    /** The letter a list running under the wheel is at. */
    var letter by mutableStateOf<String?>(null)
        private set
    private var letterIdle: Job? = null

    private var shownNavigation by mutableStateOf(
        NavigationState(surface = Surface.player, page = Page.Home(0), collection = CollectionKind.demo, selectedTrackID = null),
    )
    var navigation: NavigationState
        get() = shownNavigation
        set(value) {
            if (value.page.screen != shownNavigation.page.screen) {
                PageClock.pageChanged()
                letter = null
            }
            shownNavigation = value
        }

    /** True when the last page change went deeper, false when it came back. The LCD slides to match. */
    var forward by mutableStateOf(true)
        private set

    /** What the engine last reported. Views read these, so they update as audio moves. */
    var isPlaying by mutableStateOf(false)
        private set
    var elapsed by mutableDoubleStateOf(0.0)
        private set
    var duration by mutableDoubleStateOf(0.0)
        private set

    /** Where the loaded sound comes from, for the title bar. */
    var source by mutableStateOf("LOCAL")
        private set

    /** The phone's own charge, 0 to 1, for the battery in the title bar. */
    var battery by mutableDoubleStateOf(1.0)
        private set

    private var ownedTracks by mutableStateOf<List<Track>>(emptyList())
    var owned: List<Track>
        get() = ownedTracks
        set(value) {
            if (value == ownedTracks) return
            ownedTracks = value
            mates = AlbumMates(value)
            indexed = null
        }

    /** Which songs belong to one album, for lending each other a cover. */
    private var mates = AlbumMates(emptyList())
    var demo by mutableStateOf<List<Track>>(emptyList())

    private var noticeText by mutableStateOf("")
    var notice: String
        get() = noticeText
        set(value) {
            noticeText = value
            notices += 1
        }

    /** Goes up with each notice, so the same one given again is shown again. */
    var notices by mutableIntStateOf(0)
        private set

    /** How many of them the display has shown. A display made anew does not show the last one again. */
    internal var noticesShown = 0
    var showFileImporter by mutableStateOf(false)
    var showFolderImporter by mutableStateOf(false)
    var importAsAudiobook by mutableStateOf(false)

    /**
     * What the music menus list. Downloaded podcast episodes and audiobooks are owned files as well,
     * but they belong under Podcasts and Audiobooks and stay out of Music menus, search, and playlists.
     * A song held more than once, as two files or as a file and in the phone's own library, is
     * listed once. The other copies stay in the library, and `resolve` still finds them.
     */
    val tracks: List<Track>
        get() {
            if (navigation.collection != CollectionKind.owned) return demo
            val phone = if (navigation.settings.mediaLibrary) phoneLibrary.tracks else emptyList()
            val held = podcasts.heldCount
            val owned = owned
            // The same list is handed out until what it is made from changes, so pages that sort the
            // library sort it once.
            tracksMemo?.let { memo -> if (memo.owned === owned && memo.phone === phone && memo.held == held) return memo.value }
            val files = owned.filter { !podcasts.holds(it.id) && !it.isAudiobook }
            val copies = SongCopies(files + phone)
            tracksMemo = TracksMemo(owned, phone, held, copies.listed, copies)
            return copies.listed
        }

    private class TracksMemo(val owned: List<Track>, val phone: List<Track>, val held: Int, val value: List<Track>, val copies: SongCopies)
    private var tracksMemo: TracksMemo? = null

    /** The songs held more than once among those the music menus list, found as the list is made. */
    private val songCopies: SongCopies
        get() {
            if (navigation.collection != CollectionKind.owned) return SongCopies.none
            tracks
            return tracksMemo?.copies ?: SongCopies.none
        }

    /** The same among the listener's own, whichever collection is on screen. */
    private val ownedCopies: SongCopies
        get() = if (navigation.collection == CollectionKind.owned) songCopies else SongCopies(owned.filter { !podcasts.holds(it.id) && !it.isAudiobook })

    /** All owned audiobook tracks: imported `.m4b` files, `Audiobooks/` folders, and the phone's own books. */
    val audiobookTracks: List<Track>
        get() {
            val files = owned.filter { !podcasts.holds(it.id) && it.isAudiobook }
            return if (navigation.settings.mediaLibrary) files + phoneLibrary.audiobooks else files
        }

    /** Grouped audiobooks for the Audiobooks menu. */
    val audiobooks: List<Audiobook> get() = groupAudiobooks(audiobookTracks)

    /**
     * The track the display is on, wherever it comes from: the list being played, the music on
     * screen, an audiobook, an episode, or a file fetched from Nextcloud.
     */
    val shownTrack: Track? get() = resolve(navigation.selectedTrackID) ?: tracks.firstOrNull()

    private fun resolve(id: TrackID?): Track? {
        if (id == null) return null
        (queueForNextPlay?.firstOrNull { it.id == id } ?: queue?.firstOrNull { it.id == id })?.let { return it }
        tracks.firstOrNull { it.id == id }?.let { return it }
        audiobookTracks.firstOrNull { it.id == id }?.let { return it }
        cloudTracks[id.rawValue]?.first?.let { return it }
        serverTracks[id.rawValue]?.first?.let { return it }
        radioTracks[id.rawValue]?.first?.let { return it }
        streams[id.rawValue]?.track?.let { return it }
        phoneLibrary.track(id)?.let { return it }
        return owned.firstOrNull { it.id == id } ?: demo.firstOrNull { it.id == id }
    }

    init {
        val root = File(app.filesDir, "1Pod")
        // When it cannot be opened, the library is not quietly replaced by a temporary one that
        // would be lost: see `libraryOpened`.
        val opened = try {
            LibraryStore(root)
        } catch (_: Exception) {
            null
        }
        store = opened ?: LibraryStore.inMemory()
        libraryOpened = opened != null
        engine = MediaEngine(app)
        soundCheck = SoundCheck(app, root)
        extras = Extras(root, sound = ExoQuizSound(app)) { CameraFeed(app) }
        podcasts = PodcastLibrary(app, root)
        lookup = Lookup(app, root)
        radio = RadioDirectory(root)
        books = BookServer(app, root)
        historyFile = File(root, "history.json")
        queueFile = File(root, "queue.json")
        mixesFile = File(root, "mixes.json")
        keptMixes = readJson(mixesFile) { DailyMixes.read(it) } ?: DailyMixes()
        playlistsFile = File(root, "playlists.json")
        resumeFile = File(root, "episodes.json")
        readJson(resumeFile) { storedJson.decodeFromString(ResumePoints.serializer(), it) }?.let { resumePoints = it }
        readJson(playlistsFile) { storedJson.decodeFromString(UserPlaylists.serializer(), it) }?.let { playlists = it }
        bookmarksFile = File(root, "audiobooks.json")
        readJson(historyFile) { storedJson.decodeFromString(historySerializer, it) }?.let { history = it }
        readJson(bookmarksFile) { storedJson.decodeFromString(bookmarksSerializer, it) }?.let { bookmarks = it }
        playback = PlaybackController(engine)
        val directory = demoAudioDirectory(app)
        val demoTracks = DemoCatalog.tracks(directory)
        val ownedTracks = try { store.ownedTracks() } catch (_: Exception) { emptyList() }
        audioDirectory = directory
        demo = demoTracks
        val labelled = labelled(ownedTracks, podcasts)
        owned = labelled
        mates = AlbumMates(labelled)
        val settings = try { store.loadSettings() } catch (_: Exception) { PlayerSettings() }
        val checkpoint = try { store.loadCheckpoint() } catch (_: Exception) { null }
        val launchOwned = ownedTracks.toMutableList()
        if (settings.mediaLibrary && phoneLibrary.isAuthorized &&
            checkpoint != null && checkpoint.collection == CollectionKind.owned && checkpoint.trackID.isFromPhoneLibrary
        ) {
            phoneLibrary.loadSingle(checkpoint.trackID)?.let { launchOwned.add(it) }
        }
        navigation = NavigationState.launch(
            demo = demoTracks,
            owned = launchOwned,
            savedCollection = try { store.loadCollection() } catch (_: Exception) { null },
            checkpoint = checkpoint,
            settings = settings,
            isEpisode = { podcasts.holds(it.id) },
        )
        engine.gainFor = { url -> if (navigation.settings.soundCheck) soundCheck.gain(url) else 1f }
        engine.equalizer = settings.equalizer
        // Only pick up where it left off when that track is in the collection on screen.
        // Otherwise the display would name one track while another one played.
        if (checkpoint != null && checkpoint.collection == navigation.collection) {
            var restored = checkpoint
            var track = track(checkpoint.trackID, checkpoint.collection)
            var url = track?.let { fileURL(it) }
            if (track != null && url != null) {
                // A book's bookmark is saved while it plays and when the app goes to the background. The
                // general place may be older, so for a book the bookmark says where to come back to.
                val marked = if (track.isAudiobook) bookPlace(track, checkpoint.collection) else null
                val markedURL = marked?.let { fileURL(it.first) }
                if (marked != null && markedURL != null) {
                    track = marked.first
                    url = markedURL
                    restored = PlaybackCheckpoint(checkpoint.collection, track.id, marked.second, wasPlaying = false)
                    navigation = navigation.copy(selectedTrackID = track.id)
                }
                engine.setRate(rate(track))
                attempt { playback.restore(restored, track, url) }
                val feed = podcasts.show(track.id)
                if (feed != null) {
                    queue = episodeTracks(feed)
                } else if (track.isAudiobook) {
                    val key = audiobookKey(track)
                    audiobooks.firstOrNull { it.key == key }?.let { queue = it.tracks }
                    loadChapters(track)
                } else {
                    lastQueue = readJson(queueFile) { storedJson.decodeFromString(SavedQueue.serializer(), it) }
                    bringBackQueue()
                }
            }
        }
        // Told on the main thread, and acted on there and then. In the background every moment
        // with no sound is one in which the phone may put the app to sleep.
        engine.onEnded = { trackEnded() }
        engine.onChange = { refreshPlayback() }
        engine.following = { fileToFollow() }
        soundCheck.onMeasured = { url ->
            if (engine.loadedURL == url && playback.track?.let(::isChecked) == true) engine.setGain(soundCheck.gain(url))
        }
        engine.onStreamTitle = { title ->
            val said = (title ?: "").trim()
            if (said != radioTitle) {
                // A station does not end, but its song has when it names the next.
                if (said.isNotEmpty() && radioTitle.isNotEmpty() && sleepAfterTrack()) remotePause()
                radioTitle = if (playback.track?.id?.isRadio == true || title == null) said else ""
                publishNowPlaying()
            }
        }
        haptics.strength = settings.hapticStrength.scale.toFloat()
        extras.onGameEvent = { feel(it) }
        // Songs that are on the phone: a stream takes too long to begin.
        extras.quiz.songs = { tracks.filter { it.available }.map(::QuizSong) }
        extras.quiz.place = { id -> resolve(id)?.let { fileURL(it) } }
        extras.quiz.onSound = { starts ->
            // What was playing waits while the quiz plays songs of its own, and then goes on.
            if (starts && playback.engine.isPlaying) {
                waitsForQuiz = true
                remotePause()
            } else if (!starts && waitsForQuiz) {
                waitsForQuiz = false
                remotePlay()
            }
        }
        podcasts.onDownloaded = { episode, show, file, asked -> adopt(episode, show, file, asked) }
        podcasts.onRefreshed = { show -> fetchNew(show) }
        podcasts.onLabelsChanged = { owned = labelled(owned, podcasts) }
        lookup.onArrival = { publishNowPlaying() }
        server.onArrival = { publishNowPlaying() }
        archive.onArrival = { publishNowPlaying() }
        phoneLibrary.onArrival = { publishNowPlaying() }
        podcasts.onCover = { publishNowPlaying() }
        phoneLibrary.onChange = { scan, userRequested -> mediaLibraryUpdated(scan, userRequested) }
        phoneLibrary.onFailure = { text -> notice = text }
        // The home menu has a Music server row while the listener is signed in to one.
        updateSettings { it.copy(server = server.account != null) }
        server.onAccountChange = {
            updateSettings { it.copy(server = server.account != null) }
            attempt { store.saveSettings(navigation.settings) }
            val page = navigation.page
            if (server.account != null && page is Page.Server) server.list(page.place)
        }
        lyrics.onConnect = { server -> turnOnLyrics(server) }
        podcasts.onFailed = { episode -> notice = "Could not download ${episode.title}." }
        screenBrightness = readBrightness()
        app.contentResolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
            false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    screenBrightness = readBrightness()
                }
            },
        )
        (app as? Application)?.registerActivityLifecycleCallbacks(Foreground { inFront ->
            if (!inFront) {
                extras.pause()
                recordBookProgress(force = true)
                keepPlayingBookInStep()
                // The place is kept, in case the app is closed while it is away.
                playback.remember()
                attempt { store.saveCheckpoint(playback.checkpoint) }
            } else {
                handleMediaLibraryForeground()
                catchUp()
            }
            refreshPlayback()
            gate.reset()
            publishNowPlaying()
        })
        readBattery(ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
        }, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED))
        // Already on a main-thread turn of its own. Acting here, not a turn later, means the
        // session's request is complete only once the app has acted on it.
        system.install { command -> handleSession(command) }
        publishNowPlaying()
        refreshLinks()
        refreshPlayback()
        // Copies left by imports that were cut short. Nothing is at work yet.
        importScratch.deleteRecursively()
        if (settings.mediaLibrary && phoneLibrary.isAuthorized) phoneLibrary.start(userRequested = false)
        fillCovers()
        if (!libraryOpened) notice = unopenedNotice
    }

    /**
     * What is seen to by itself when the app is opened or comes back: new episodes, and places in
     * the server's books.
     */
    private fun catchUp() {
        if (!libraryOpened) return
        freshenPodcasts()
        keepBooksInStep()
    }

    /**
     * Whether something can be added to the library. When it could not be opened, nothing is: the
     * empty one standing in keeps nothing, and the work would be lost. The listener is told.
     */
    internal fun canAddToLibrary(): Boolean {
        if (!libraryOpened) notice = unopenedNotice
        return libraryOpened
    }

    internal val importScratch: File get() = File(File(app.cacheDir, "tmp"), "1Pod-import")

    /**
     * Songs the library has no cover for and has not looked for one in are read again, in the
     * background and one at a time, for their cover and for names an older version could not
     * read. It happens once after an update that reads more. Then there is nothing to do.
     */
    private fun fillCovers() {
        if (coverJob != null) return
        val backlog = try { store.artworkBacklog() } catch (_: Exception) { null }
        if (backlog.isNullOrEmpty()) {
            prefetchCovers()
            fillDetails()
            return
        }
        coverJob = task {
            var renamed = 0
            for ((count, item) in backlog.withIndex()) {
                val tags = offMain {
                    val tags = readTags(item.file)
                    tags.copy(artwork = tags.artwork?.let { shrunkCover(it) })
                }
                if (!isActive) return@task
                if (attempt { store.settle(tags, item.id) } == true) renamed += 1
                if (tags.artwork != null) lookup.found(item.id)
                if (renamed > 0 && (count % 40 == 39 || count == backlog.size - 1)) {
                    renamed = 0
                    owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                }
            }
            coverJob = null
            prefetchCovers()
            fillDetails()
        }
    }

    /**
     * Songs added before the library kept genres are read once more for their genre and whether
     * they belong to a compilation, in the background and one at a time. Covers are left alone.
     */
    private fun fillDetails() {
        if (detailsJob != null) return
        val backlog = try { store.detailsBacklog() } catch (_: Exception) { null }
        if (backlog.isNullOrEmpty()) return
        detailsJob = task {
            var found = 0
            for ((count, item) in backlog.withIndex()) {
                val tags = offMain { readTags(item.file).copy(artwork = null) }
                if (!isActive) return@task
                if (attempt { store.settleDetails(tags, item.id) } == true) found += 1
                if (found > 0 && (count % 100 == 99 || count == backlog.size - 1)) {
                    found = 0
                    owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                }
            }
            detailsJob = null
        }
    }

    /** With Online lookup on, every album with no cover is looked for, not only the one on screen. */
    internal fun prefetchCovers() {
        if (!navigation.settings.lookup) return
        val have = attempt { store.tracksWithArtwork() } ?: return
        val seen = HashSet<String>()
        val wanted = ArrayList<Pair<String, String>>()
        for (track in owned) {
            if (track.id in have || podcasts.holds(track.id) || track.isAudiobook) continue
            val names = coverNames(track) ?: continue
            if (!seen.add(coverCacheKey(names.first, names.second))) continue
            if (mates.others(track).any { it in have }) continue
            wanted.add(names)
        }
        if (navigation.settings.mediaLibrary) {
            for (track in phoneLibrary.tracks) {
                if (phoneLibrary.hasArtwork(track.id)) continue
                val names = coverNames(track) ?: continue
                if (!seen.add(coverCacheKey(names.first, names.second))) continue
                wanted.add(names)
            }
        }
        lookup.prefetch(wanted)
    }

    fun send(command: NavCommand) {
        val open = navigation.page
        if (open is Page.Extra && open.app == ExtraApp.clock && command is NavCommand.Wheel) {
            turnSleep(command.steps)
            return
        }
        // An open Extras app reads the wheel itself. MENU and play or pause still reach the player.
        if (open is Page.Extra) {
            val feedback = extras.handle(open.app, command)
            if (feedback != null) {
                feel(feedback)
                return
            }
        }
        if (handleRating(command)) return
        if (handleLyrics(command)) return
        if (command is NavCommand.Hold && holdOnAppPage()) return
        if (handleAppPages(command)) return
        val before = navigation
        var listed = tracks
        if (command is NavCommand.Play) queueForNextPlay?.let { listed = listed + it }
        val step = reduce(navigation, command, listed)
        val chosen = step.effect.transport
        if (chosen is TransportRequest.Play && queueForNextPlay == null) {
            // A song chosen on an album, an artist, a folder or Songs plays through what that page lists.
            val shown = listedTracks(before.page, listed)
            if (shown.any { it.id == chosen.id }) queueForNextPlay = shown
        }
        if (step.state.page.screen != before.page.screen) {
            // MENU always goes back, also from a page the app opened on with nothing behind it. On
            // the home menu it opens Now Playing, which is forward.
            forward = if (command is NavCommand.Menu && before.page.screen != "home") false else step.state.backStack.size >= before.backStack.size
        }
        navigation = step.state
        if (command is NavCommand.Hold) {
            when (val page = navigation.page) {
                is Page.SongMenu -> heldTracks = resolve(page.id)?.let { listOf(it) } ?: emptyList()
                is Page.AlbumMenu -> heldTracks = groupAlbums(listed).firstOrNull { it.key == page.key }?.tracks ?: emptyList()
                else -> {}
            }
        }
        if (navigation.settings.shuffle != before.settings.shuffle) reorderQueue()
        engine.equalizer = navigation.settings.equalizer
        if (navigation.settings.soundCheck != before.settings.soundCheck) soundCheckChanged()
        if (navigation.settings.audiobookSpeed != before.settings.audiobookSpeed || navigation.settings.podcastSpeed != before.settings.podcastSpeed) speedChanged()
        if (navigation.settings.autoDownload != before.settings.autoDownload) autoDownloadChanged()
        haptics.strength = navigation.settings.hapticStrength.scale.toFloat()
        feel(step.effect.feedback, command, moved = step.state != before)
        when (if (step.effect.present != null && !canAddToLibrary()) null else step.effect.present) {
            ImportPresentation.files -> {
                importAsAudiobook = false
                showFileImporter = true
            }
            ImportPresentation.folder -> {
                importAsAudiobook = false
                showFolderImporter = true
            }
            ImportPresentation.link -> askForLink(LinkAdder.Kind.any)
            null -> {}
        }
        refusedPlay = false
        step.effect.transport?.let { apply(it) }
        if (step.effect.transport is TransportRequest.Play && refusedPlay) {
            // It could not play: the menus stay where it was chosen, on what is playing.
            navigation = navigation.copy(
                page = before.page,
                backStack = before.backStack,
                selectedTrackID = before.selectedTrackID,
                surface = before.surface,
            )
        }
        if (navigation.settings != before.settings) attempt { store.saveSettings(navigation.settings) }
        if (navigation.collection != before.collection) attempt { store.saveCollection(navigation.collection) }
        if (navigation.collection == CollectionKind.owned && navigation.selectedTrackID == null) {
            navigation = navigation.copy(selectedTrackID = tracks.firstOrNull()?.id)
        }
        if (navigation.collection == CollectionKind.demo && navigation.selectedTrackID == null) {
            navigation = navigation.copy(selectedTrackID = demo.firstOrNull()?.id)
        }
        if (navigation.collection != before.collection) {
            queue = null
            searchLibrary()
        }
        if (navigation.page != before.page) {
            (before.page as? Page.Extra)?.let { extras.close(it.app) }
            (navigation.page as? Page.Extra)?.let { extras.open(it.app) }
            if (!navigation.page.isSearch) wantsKeyboard = false
            if (navigation.page !is Page.NowPlaying) {
                rating = false
                lyricsShown = false
            }
            when (val page = navigation.page) {
                is Page.ArtistInfo -> if (navigation.settings.lookup) lookup.findArtist(page.name)
                is Page.Cloud -> cloud.list(page.path, fresh = forward)
                is Page.Server -> server.list(page.place)
                is Page.BookServer -> books.load(page.place)
                is Page.Archive -> archive.load(page.shelf)
                is Page.MediaLibrary -> phoneLibrary.refreshAuthorization()
                is Page.Audiobook -> {
                    val book = audiobooks.firstOrNull { it.key == page.key }
                    val single = book?.tracks?.singleOrNull()
                    if (single != null) loadChapters(single)
                }
                else -> {}
            }
        }
        if (step.effect.transport != null || navigation.selectedTrackID != before.selectedTrackID || navigation.collection != before.collection) {
            publishNowPlaying()
        }
        refreshPlayback()
        leaveSeekWhenIdle()
    }

    /** Steps turned on the wheel itself. Kept turning fast in a long list, each takes more rows. */
    fun wheelSteps(steps: Int) {
        val page = navigation.page
        if (!page.isLongList) {
            send(NavCommand.Wheel(steps))
            return
        }
        send(NavCommand.Wheel(spin.rows(steps, rows(page).size, uptime())))
        showLetter()
    }

    /**
     * While a list runs under the wheel its rows go by too fast to read, so the letter they are at
     * is shown over them, on the pages sorted by name. It goes when the wheel rests.
     */
    private fun showLetter() {
        letterIdle?.cancel()
        val page = navigation.page
        if (spin.stride <= 1 || !page.isSortedByName) {
            letter = null
            return
        }
        letter = rows(page).getOrNull(page.index)?.let { indexLetter(it.title) }
        letterIdle = task {
            delay(600)
            letter = null
        }
    }

    // MARK: Sleep timer

    private fun setSleep(setting: SleepSetting) {
        sleep.set(setting, System.currentTimeMillis())
        sleepSetting = setting
    }

    /** True when the song that ended was to be the last. The timer is off again then. */
    private fun sleepAfterTrack(): Boolean {
        val last = sleep.trackEnded()
        sleepSetting = sleep.setting
        return last
    }

    /** The wheel on Extras › Clock: two steps go on to the next setting, and the time starts again. */
    private fun turnSleep(steps: Int) {
        sleepDebt += steps
        val by = sleepDebt / 2
        if (by == 0) return
        sleepDebt -= by * 2
        val next = sleep.setting.stepped(by)
        if (next == sleep.setting) {
            sleepDebt = 0
            feel(ExtraFeedback.bump)
            return
        }
        setSleep(next)
        feel(ExtraFeedback.tick)
    }

    /**
     * Follows the timer as the sound moves: goes quiet over its last seconds, then stops the music.
     * `went` is whether it was playing before now. A timer that ran out while nothing played is only
     * put away, so it does not stop what is started the next day.
     */
    private fun followSleep(playing: Boolean, went: Boolean, position: Double) {
        if (!playing) return
        val now = System.currentTimeMillis()
        if (sleep.isDue(now)) {
            setSleep(SleepSetting.off)
            // The level stays down until something plays again, so nothing is heard of the stop.
            if (went) {
                remotePause()
                return
            }
        }
        engine.level = sleep.level(now).toFloat()
        // For a book in one file, the song that ends is the chapter.
        if (sleep.setting == SleepSetting.endOfTrack && went) {
            val chapters = playback.track?.let { chaptersCache[it.id] } ?: return
            if (playedIntoNextChapter(elapsed, position, chapters) && sleepAfterTrack()) remotePause()
        }
    }

    // MARK: Sound Check

    /** Whether Sound Check is about this track: songs, in files. Speech is made to one loudness already. */
    private fun isChecked(track: Track): Boolean =
        navigation.settings.soundCheck && !track.isAudiobook && !podcasts.holds(track.id) && !track.id.isRadio

    private fun soundCheckChanged() {
        val track = playback.track ?: return
        val url = engine.loadedURL ?: return
        engine.setGain(if (isChecked(track)) soundCheck.gain(url) else 1f)
        val list = playingList
        measureLoudness(list.indexOfFirst { it.id == track.id }.takeIf { it >= 0 }, list)
    }

    /** Has the song playing and the next one measured, if they have not been. */
    private fun measureLoudness(around: Int?, list: List<Track>) {
        if (around == null || !navigation.settings.soundCheck) return
        for (near in listOfNotNull(list.getOrNull(around), list.getOrNull(around + 1))) {
            if (isChecked(near)) fileURL(near)?.let(soundCheck::measure)
        }
    }

    // MARK: Lists

    /** The rows a list page shows. The pages in `pageRows` are filled and worked there. */
    fun rows(page: Page): List<LCDRow> = pageRows(page)?.map { it.row } ?: when (page) {
        is Page.Playlists -> playlistsEntries().map { it.first }
        is Page.GenreMixes, is Page.MoodMixes -> mixLists(page).map { LCDRow(title = it.mix.title, hint = "${it.tracks.size}") }
        is Page.Mix -> mixTracks(page.mix).map { LCDRow(title = it.title, hint = shownArtist(it.artist)) }
        is Page.OnTheGo -> onTheGoEntries().map { it.row }
        is Page.UserPlaylist -> userPlaylistEntries(page.id).map { it.row }
        is Page.SongMenu, is Page.AlbumMenu -> songMenuEntries().map { it.row }
        is Page.AddToPlaylist -> listOf(LCDRow(title = "New Playlist", hint = "+")) +
            playlists.sorted.map { LCDRow(title = it.name, hint = "${listedSongs(it.items).size}") }
        is Page.ConfirmDelete -> deleteEntries().map { it.row }
        is Page.Playlist -> playlistTracks(page.kind).map { LCDRow(title = it.title, hint = shownArtist(it.artist)) }
        is Page.MediaPlaylist -> phoneLibrary.playlistTracks(page.ref.id).map { LCDRow(title = it.title, hint = shownArtist(it.artist)) }
        is Page.MediaLibrary -> mediaLibraryEntries().map { it.row }
        is Page.Audiobooks -> audiobookMenuEntries().map { it.row }
        is Page.Audiobook -> audiobookDetailEntries(page.key).map { it.row }
        is Page.Cloud -> cloudEntries(page.path).map { it.row }
        is Page.Server -> serverEntries(page.place).map { it.row }
        is Page.Icons -> icons.map {
            LCDRow(title = it.title, hint = if (it.set == iconSet) "✓" else "", thumb = LCDRow.Thumb.Image(AppIcons.preview(app, it.key)))
        }
        is Page.PodcastSearch, is Page.ServerSearch, is Page.Search, is Page.RadioSearch, is Page.ArchiveSearch, is Page.ArtistInfo, Page.About -> emptyList()
        else -> menuRows(page, tracks, navigation.collection, navigation.settings).map { LCDRow(title = it.title, hint = it.hint) }
    }

    /** A downloaded episode's row: a dot when it is new, the time left when it is part heard, a tick when heard. */
    internal fun listenHint(id: TrackID): String = when (val state = resumePoints.state(id)) {
        ListenState.Unplayed -> "●"
        is ListenState.InProgress -> if (state.left > 0) "${max(1, swiftRound(state.left / 60))} min left" else "▶"
        ListenState.Played -> "✓"
    }

    /** Downloaded episodes of a show not heard yet. */
    internal fun unheardEpisodes(feed: String): Int =
        (podcasts.episodes[feed] ?: emptyList()).mapNotNull { ownedTrack(it) }.count { resumePoints.state(it.id) != ListenState.Played }

    internal fun episodeHint(episode: PodcastEpisode): String {
        episode.duration?.let { return "${max(1, swiftRound(it / 60))} min" }
        episode.published?.let { millis ->
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "dMMM")
            return java.text.SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
        }
        return "↓"
    }

    // MARK: Search and playlists

    /** What a search of the library finds. A book is one row, however many files it is. */
    internal sealed interface SearchHit {
        data class Song(val track: Track) : SearchHit
        data class Book(val book: Audiobook) : SearchHit
        data class Episode(val track: Track) : SearchHit
    }

    /**
     * Looks through the songs, then the books and the downloaded episodes, which the music menus
     * leave out.
     */
    private fun searchLibrary() {
        val hits = songIndex.search(songQuery).mapTo(mutableListOf<SearchHit>()) { SearchHit.Song(it) }
        if (navigation.collection == CollectionKind.owned && songQuery.isNotEmpty()) {
            val seen = HashSet<BookKey>()
            val books = audiobooks
            for (part in SongIndex(books.flatMap { it.tracks }).search(songQuery, limit = 200)) {
                val key = audiobookKey(part)
                if (seen.add(key)) books.firstOrNull { it.key == key }?.let { hits.add(SearchHit.Book(it)) }
            }
            SongIndex(owned.filter { podcasts.holds(it.id) }).search(songQuery, limit = 30).mapTo(hits) { SearchHit.Episode(it) }
        }
        searchHits = hits
    }

    internal val searchRows: List<LCDRow>
        get() = searchHits.map { hit ->
            when (hit) {
                is SearchHit.Song -> LCDRow(title = hit.track.title, hint = shownArtist(hit.track.artist))
                is SearchHit.Book -> LCDRow(title = hit.book.title, hint = "Book")
                is SearchHit.Episode -> LCDRow(title = hit.track.title, hint = "Episode")
            }
        }

    private fun choose(hit: SearchHit) {
        when (hit) {
            is SearchHit.Song -> play(hit.track, searchHits.mapNotNull { (it as? SearchHit.Song)?.track })
            is SearchHit.Book -> perform(AudiobookMenuAction.Open(hit.book.key))
            is SearchHit.Episode -> play(hit.track, podcasts.show(hit.track.id)?.let { episodeTracks(it) } ?: listOf(hit.track))
        }
    }

    /** The song index for the collection on screen. It is rebuilt only when the collection changes. */
    private val songIndex: SongIndex
        get() {
            val list = tracks
            val key = "${navigation.collection.name}/${list.size}/${list.firstOrNull()?.id?.rawValue ?: ""}/${list.lastOrNull()?.id?.rawValue ?: ""}"
            indexed?.let { if (it.first == key) return it.second }
            val index = SongIndex(list)
            indexed = Pair(key, index)
            return index
        }

    /** Days since 1970, from midnight where the phone is. */
    private val today: Long get() = localDay(System.currentTimeMillis(), ZoneId.systemDefault())

    /**
     * The smart playlists and the daily mixes, built once for each day, library and history: the
     * page is drawn again at every turn of the wheel. A mix is kept in a file the first time it is
     * drawn on a day, so it is the same list until midnight, whatever is played.
     */
    private val made: MadePlaylists
        get() {
            // What was played and rated on a copy the menus leave out counts for the one they list.
            val (value, kept) = madeCache.playlists(tracks, history, today, navigation.collection.name, keptMixes, copies = songCopies.listedAs)
            if (kept != keptMixes) {
                keptMixes = kept
                writeJson(mixesFile) { kept.encoded() }
            }
            return value
        }

    fun playlistTracks(kind: SmartPlaylist): List<Track> = made.tracks(kind)

    fun mixTracks(mix: DailyMix): List<Track> = made.tracks(mix)

    /** The mixes listed on the Genre Mixes or the Mood Mixes page. */
    private fun mixLists(page: Page): List<MixList> = when (page) {
        is Page.GenreMixes -> made.genreMixes
        is Page.MoodMixes -> made.moodMixes
        else -> emptyList()
    }

    /**
     * The Playlists page, row by row, with the page each row opens. Lists with nothing in them are
     * left off. The wheel counts these rows, and the center opens the one it is on.
     */
    private fun playlistsEntries(): List<Pair<LCDRow, Page>> {
        val own = playlists.sorted
        val media = shownMediaPlaylists
        val made = made
        return playlistsRows(own.size, made, media.size).map { row ->
            when (row) {
                PlaylistsRow.OnTheGo -> Pair(LCDRow(title = "On-The-Go", hint = "${onTheGoSongs.size}"), Page.OnTheGo(index = 0))
                is PlaylistsRow.Own -> own[row.place].let { Pair(LCDRow(title = it.name, hint = "${listedSongs(it.items).size}"), Page.UserPlaylist(it.id, index = 0)) }
                is PlaylistsRow.Smart -> Pair(LCDRow(title = row.kind.title, hint = "${made.tracks(row.kind).size}"), Page.Playlist(row.kind, index = 0))
                PlaylistsRow.GenreMixes -> Pair(LCDRow(title = "Genre Mixes", hint = "›"), Page.GenreMixes(index = 0))
                PlaylistsRow.MoodMixes -> Pair(LCDRow(title = "Mood Mixes", hint = "›"), Page.MoodMixes(index = 0))
                is PlaylistsRow.Media -> media[row.place].let { Pair(LCDRow(title = it.ref.title, hint = "${it.trackIDs.size}"), Page.MediaPlaylist(it.ref, index = 0)) }
            }
        }
    }

    /** Playlists of the phone's own music library that hold songs 1Pod can play. */
    private val shownMediaPlaylists: List<MediaLibraryPlaylist>
        get() {
            if (navigation.collection != CollectionKind.owned || !navigation.settings.mediaLibrary) return emptyList()
            return phoneLibrary.playlists
        }

    /** The list Now Playing counts through and that next and previous walk. */
    val playingList: List<Track> get() = queue ?: tracks

    /**
     * Brings back the list that was playing when the app was closed. The phone's music library is
     * read a moment after the start, so a list with songs of it is brought back again then.
     */
    private fun bringBackQueue() {
        val saved = lastQueue ?: return
        lastQueue = null
        val current = playback.track
        if (queueChanged || current == null) return
        val phone = if (navigation.settings.mediaLibrary) phoneLibrary.tracks else emptyList()
        val library = (if (navigation.collection == CollectionKind.owned) phone + owned else demo).associateBy { it.id }
        val back = saved.restored(playing = current.id, from = library)
        if (back != null) {
            queue = back.tracks
            queueSource = back.source
            playback.moved(back.index)
        }
        if (navigation.settings.mediaLibrary && !phoneLibrary.loaded && saved.tracks.any { it.isFromPhoneLibrary && it !in library }) lastQueue = saved
        // A list that is not the one playing is let go, so it cannot come back at a later start.
        queueChanged = back == null && lastQueue == null
    }

    /** Writes the list down when it has changed, for the next start. Nothing is kept for the whole library. */
    private fun saveQueue() {
        if (!queueChanged && !(queueRepeats && playback.listIndex != savedIndex)) return
        queueChanged = false
        lastQueue = null
        savedIndex = playback.listIndex
        val queue = queue
        if (queue == null) {
            queueRepeats = false
            queueFile.delete()
            return
        }
        queueRepeats = queue.map { it.id }.toSet().size < queue.size
        val saved = SavedQueue(tracks = queue.map { it.id }, source = queueSource?.map { it.id }, index = savedIndex)
        writeJson(queueFile) { storedJson.encodeToString(SavedQueue.serializer(), saved) }
    }

    internal fun play(track: Track, list: List<Track>) {
        queueForNextPlay = list
        send(NavCommand.Play(track.id))
    }

    /**
     * The listener started something. A start still waiting for a file, a station's list or an
     * episode's download is let go, so it cannot take over when it arrives.
     */
    private fun newStart(): Int {
        startTicket += 1
        pendingStart?.cancel()
        pendingStart = null
        pendingCloudPath = null
        tuning?.cancel()
        tuning = null
        playWhenDownloaded = null
        return startTicket
    }

    /**
     * Shuffle was switched while a list plays. The song playing goes on; what follows it is the
     * rest of its list in the new order, or back in the order it was shown.
     */
    private fun reorderQueue() {
        val current = playback.track ?: return
        val source = queueSource ?: return
        val shown = source.indexOfFirst { it.id == current.id }
        if (shown < 0 || source.any { it.isAudiobook || podcasts.holds(it.id) || it.id.isRadio }) return
        val order = playOrder(source, shown, navigation.settings.shuffle)
        queue = order.tracks
        playback.moved(order.index)
        saveQueue()
        publishNowPlaying()
    }

    private fun countPlay(track: Track?) {
        if (track == null || countedPlay == track.id) return
        countedPlay = track.id
        history = recordPlay(history, track.id, System.currentTimeMillis())
        saveHistory()
        serverTracks[track.id.rawValue]?.let { server.scrobble(it.second) }
    }

    /**
     * Counts the track that is playing if at least half of it has been heard. Called whenever the
     * listener moves on to another track, whichever way they do it.
     */
    private fun countIfHeard() {
        if (duration > 0 && elapsed >= duration / 2) countPlay(playback.track)
    }

    private fun saveHistory() = writeJson(historyFile) { storedJson.encodeToString(historySerializer, history) }

    // MARK: Rating

    /** A song held more than once shows the most stars any copy of it was given. */
    fun stars(track: Track?): Int = track?.let { held -> songCopies.copies(held).maxOfOrNull { history[it.id.rawValue]?.rating ?: 0 } } ?: 0

    /**
     * On Now Playing the center steps through three states: progress, seek, then stars. While stars
     * are up, the wheel sets them. They put themselves away after a few seconds.
     */
    private fun handleRating(command: NavCommand): Boolean {
        val page = navigation.page
        if (page !is Page.NowPlaying) {
            rating = false
            return false
        }
        if (playback.track?.id?.isRadio == true && shownTrack?.id?.isRadio == true) {
            // A station has nothing to seek in and no stars.
            if (command is NavCommand.Select || command is NavCommand.Wheel) {
                if (navigation.settings.haptics) haptics.bump()
                return true
            }
        }
        if (rating) {
            // The wheel sets the stars. So do the two side buttons, one star at a time.
            val steps = when (command) {
                is NavCommand.Wheel -> command.steps
                NavCommand.Previous -> -1
                NavCommand.Next -> 1
                else -> 0
            }
            return when (command) {
                is NavCommand.Wheel, NavCommand.Previous, NavCommand.Next -> {
                    val track = currentTrack ?: return true
                    val before = stars(track)
                    var (changed, after) = setRating(history, track.id, before + steps)
                    // Every copy of the song is given the same stars, so fewer can be set as well as more.
                    for (copy in songCopies.copies(track)) if (copy.id != track.id) changed = setRating(changed, copy.id, after).first
                    if (after != before) {
                        history = changed
                        saveHistory()
                        tickFeedback()
                    } else if (navigation.settings.haptics) {
                        haptics.bump()
                    }
                    leaveRatingWhenIdle()
                    true
                }
                NavCommand.Select -> {
                    rating = false
                    // With Lyrics on, the stars give way to the song's words.
                    currentTrack?.let { if (lyricsAvailable(it)) openLyrics(it) }
                    pressFeedback()
                    true
                }
                else -> {
                    rating = false
                    false
                }
            }
        }
        if (page.seekMode && command == NavCommand.Select && currentTrack != null) {
            setPage(Page.NowPlaying(seekMode = false))
            rating = true
            pressFeedback()
            leaveRatingWhenIdle()
            return true
        }
        return false
    }

    private fun leaveRatingWhenIdle() {
        ratingIdle?.cancel()
        ratingIdle = task {
            delay(5000)
            rating = false
        }
    }

    // MARK: Lyrics

    /**
     * Whether Now Playing can show this song's lyrics: Lyrics is on, and the song is one the
     * server is asked about. Stations, episodes, audiobooks and the demo songs have none.
     */
    fun lyricsAvailable(track: Track): Boolean =
        navigation.settings.lyricsServer != null && lyricsCanBeAsked(track, isEpisode = podcasts.holds(track.id))

    /** True while Now Playing shows lyrics in place of the progress bar and the cover. */
    val showsLyrics: Boolean
        get() {
            if (!lyricsShown || navigation.page !is Page.NowPlaying) return false
            val track = shownTrack ?: return false
            return lyricsAvailable(track)
        }

    /** What is known about a song's lyrics, for the LCD. */
    fun lyricsState(track: Track): LyricsServer.State? = lyrics.state(track)

    /** The line the wheel moved to on this song, if it has been turned since the song came up. */
    fun lyricsLine(track: Track): Int? = lyricsScroll?.takeIf { it.first == track.id }?.second

    private fun openLyrics(track: Track) {
        lyricsShown = true
        lyricsScroll = null
        wantLyrics(track, again = true)
    }

    /**
     * Asks for a song's lyrics when the lyrics screen shows it, and for the next song in the list,
     * so its words are there when it comes up. Nothing else is asked ahead.
     */
    fun wantLyrics(track: Track, again: Boolean = false) {
        val server = navigation.settings.lyricsServer ?: return
        if (!lyricsAvailable(track)) return
        lyrics.load(track, server, again)
        val list = playingList
        val at = list.indexOfFirst { it.id == track.id }
        val next = if (at >= 0) list.getOrNull(at + 1) else null
        if (next != null && lyricsAvailable(next)) lyrics.load(next, server)
    }

    /**
     * The wheel scrolls the words. Pressing the center goes back to the progress bar. Everything
     * else does what it does on Now Playing, and a change of song keeps the lyrics up.
     */
    private fun handleLyrics(command: NavCommand): Boolean {
        if (!lyricsShown) return false
        val track = currentTrack
        if (navigation.page !is Page.NowPlaying || track == null || !lyricsAvailable(track)) {
            lyricsShown = false
            return false
        }
        return when (command) {
            is NavCommand.Wheel -> {
                val words = (lyrics.state(track) as? LyricsServer.State.Found)?.lyrics
                if (words == null || words.lines.isEmpty()) {
                    if (navigation.settings.haptics) haptics.bump()
                    return true
                }
                val following = if (words.isTimed) currentLyricLine(words, playingMillis(track)) ?: 0 else 0
                val from = lyricsLine(track) ?: following
                val to = min(max(from + command.steps, 0), words.lines.size - 1)
                lyricsScroll = track.id to to
                if (to != from) tickFeedback() else if (navigation.settings.haptics) haptics.bump()
                if (words.isTimed) followSongWhenIdle()
                true
            }
            NavCommand.Select -> {
                lyricsShown = false
                lyricsScroll = null
                pressFeedback()
                true
            }
            else -> false
        }
    }

    /** Where the song is, in milliseconds, when it is the one loaded. Another song is at its start. */
    fun playingMillis(track: Track): Int = if (playback.track?.id == track.id) (max(0.0, elapsed) * 1000).toInt() else 0

    private fun followSongWhenIdle() {
        lyricsIdle?.cancel()
        lyricsIdle = task {
            delay(4000)
            lyricsScroll = null
        }
    }

    /** The sheet found a Lyrica server at the address. It is kept with the settings. */
    private fun turnOnLyrics(server: String) {
        updateSettings { it.copy(lyricsServer = server) }
        attempt { store.saveSettings(navigation.settings) }
        showLyricsSetup = false
    }

    /** Lyrics off: the address is forgotten, and so is every answer kept from the server. */
    internal fun turnOffLyrics() {
        updateSettings { it.copy(lyricsServer = null) }
        attempt { store.saveSettings(navigation.settings) }
        lyrics.forget()
        lyricsShown = false
        lyricsScroll = null
    }

    // MARK: Night dim

    /** Whether the case and screen are dimmed. Auto follows the phone's own brightness. */
    val dimmed: Boolean
        get() = when (navigation.settings.dim) {
            DimMode.off -> false
            DimMode.on -> true
            DimMode.auto -> screenBrightness < 0.35
        }

    /** The text the system keyboard is typing into: whichever search is on screen. */
    var typedQuery: String
        get() = when (navigation.page) {
            is Page.PodcastSearch -> podcasts.query
            is Page.ServerSearch -> server.query
            is Page.RadioSearch -> radio.query
            is Page.ArchiveSearch -> archive.query
            else -> songQuery
        }
        set(value) {
            when (navigation.page) {
                is Page.PodcastSearch -> podcasts.query = value
                is Page.ServerSearch -> server.query = value
                is Page.RadioSearch -> radio.query = value
                is Page.ArchiveSearch -> archive.query = value
                else -> songQuery = value
            }
        }

    // MARK: Covers

    /** A row as it is drawn: its cover is looked for now, and only for rows on screen. */
    fun drawn(row: LCDRow): LCDRow {
        val thumb = row.thumb as? LCDRow.Thumb.Cover ?: return row
        return when (val ref = thumb.ref) {
            is CoverRef.Server -> row.copy(thumb = LCDRow.Thumb.Image(server.cover(ref.id).image))
            is CoverRef.Track -> row.copy(thumb = LCDRow.Thumb.Image(cover(resolve(ref.id))))
            is CoverRef.Archive -> row.copy(thumb = LCDRow.Thumb.Image(archive.cover(ref.id)))
            is CoverRef.Shelf -> row.copy(thumb = LCDRow.Thumb.Image(books.cover(ref.id)))
        }
    }

    /**
     * A song's cover, by one rule however it came in: from a picked file, a folder, Nextcloud, the
     * music server, the phone's music library or a podcast. Its own picture comes first. While that
     * is on its way, or when it has none, a cover another song of the same album has shown stands
     * in, from whichever source that song came. Last comes one found online, if that is switched on.
     */
    fun cover(track: Track?): ImageBitmap? {
        if (track == null || track.collection != CollectionKind.owned) return null
        // A station is not an album, so nothing is looked for by its name.
        if (track.id.isRadio) return server.cover(radioTracks[track.id.rawValue]?.second?.cover).image
        val names = coverNames(track)
        return when (val own = ownCover(track)) {
            is CoverState.Ready -> {
                if (names != null) lookup.share(own.image, names.first, names.second)
                own.image
            }
            CoverState.Pending -> names?.let { lookup.cover(it.first, it.second, fetch = false) }
            CoverState.None -> names?.let { lookup.cover(it.first, it.second, fetch = navigation.settings.lookup) }
        }
    }

    /**
     * The picture that belongs to the song itself, wherever it came from: inside its file, beside
     * it in its folder, on the server it streams from, in the phone's music library, or its show's.
     * For a song in the library with none, the picture of another song of its album.
     */
    private fun ownCover(track: Track): CoverState {
        if (track.id.isFromPhoneLibrary) return phoneLibrary.cover(track.id)
        serverTracks[track.id.rawValue]?.let { return server.cover(it.second.cover) }
        streams[track.id.rawValue]?.let { streamed -> return archive.cover(streamed.item.id)?.let { CoverState.Ready(it) } ?: CoverState.Pending }
        cloudTracks[track.id.rawValue]?.let { fetched ->
            return lookup.embedded(track.id) { embeddedArt(cloud.local(fetched.second)) ?: cloud.knownFolderCover(fetched.second) }
        }
        val own = lookup.embedded(track.id) { attempt { store.artwork(track.id) } }
        if (own != CoverState.None) return own
        podcasts.cover(forTrack = track.id)?.let { return CoverState.Ready(it) }
        for (id in mates.others(track)) {
            val lent = lookup.embedded(id) { attempt { store.artwork(id) } }
            if (lent == CoverState.None) continue
            return lent
        }
        return CoverState.None
    }

    /** Starts decoding or fetching the covers of the songs either side of this one, so a change of song shows its cover at once. */
    private fun warmCovers(index: Int?, list: List<Track>) {
        if (index == null) return
        for (near in listOf(index + 1, index - 1, index + 2)) {
            if (near in list.indices) cover(list[near])
        }
    }

    /**
     * Pages whose rows live in the app, so the wheel is read here instead of in the reducer. MENU
     * is left to the reducer, which pops the page like any other.
     */
    private fun handleAppPages(command: NavCommand): Boolean {
        val steps = when (command) {
            is NavCommand.Wheel -> command.steps
            NavCommand.Previous -> -1
            NavCommand.Next -> 1
            NavCommand.Select -> 0
            else -> return false
        }
        val isSelect = command == NavCommand.Select
        val turnedWheel = command is NavCommand.Wheel

        pageRows(navigation.page)?.let { list ->
            if (isSelect) {
                pressFeedback()
                list.getOrNull(navigation.page.index)?.press?.invoke()
            } else {
                moveRow(steps, list.size)
            }
            return true
        }

        when (val page = navigation.page) {
            is Page.PodcastSearch -> {
                val picked = searchInput(
                    page.index, steps, isSelect, turnedWheel,
                    podcasts.query, { podcasts.query = it }, podcasts.keyIndex, { podcasts.keyIndex = it }, podcasts.results.size,
                )
                if (picked != null && picked in podcasts.results.indices) openShow(podcasts.results[picked].ref)
                return true
            }

            is Page.ServerSearch -> {
                val picked = searchInput(
                    page.index, steps, isSelect, turnedWheel,
                    server.query, { server.query = it }, server.keyIndex, { server.keyIndex = it }, server.results.size,
                )
                when (val found = picked?.let { server.results.getOrNull(it) }) {
                    is ServerEntry.Place -> perform(ServerAction.Open(found.place), ServerPlace.root)
                    is ServerEntry.Song -> playServer(found.song, server.results.filterIsInstance<ServerEntry.Song>().map { it.song })
                    is ServerEntry.Station, null -> {}
                }
                return true
            }

            is Page.Search -> {
                val picked = searchInput(
                    page.index, steps, isSelect, turnedWheel,
                    songQuery, { songQuery = it }, songKey, { songKey = it }, searchHits.size,
                )
                picked?.let { searchHits.getOrNull(it) }?.let { choose(it) }
                return true
            }

            is Page.RadioSearch -> {
                val picked = searchInput(
                    page.index, steps, isSelect, turnedWheel,
                    radio.query, { radio.query = it }, radio.keyIndex, { radio.keyIndex = it }, radio.results.size,
                )
                picked?.let { radio.results.getOrNull(it) }?.let { tune(it, radio.results) }
                return true
            }

            is Page.ArchiveSearch -> {
                val picked = searchInput(
                    page.index, steps, isSelect, turnedWheel,
                    archive.query, { archive.query = it }, archive.keyIndex, { archive.keyIndex = it }, archive.results.size,
                )
                picked?.let { archive.results.getOrNull(it) }?.let { openArchive(it, page.shelf) }
                return true
            }

            is Page.Playlists -> {
                val entries = playlistsEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { open(it.second) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.GenreMixes, is Page.MoodMixes -> {
                val lists = mixLists(page)
                if (isSelect) {
                    pressFeedback()
                    lists.getOrNull(page.index)?.let { open(Page.Mix(it.mix, index = 0)) }
                } else {
                    moveRow(steps, lists.size)
                }
                return true
            }

            is Page.Mix -> {
                val list = mixTracks(page.mix)
                if (isSelect) {
                    list.getOrNull(page.index)?.let { play(it, list) }
                } else {
                    moveRow(steps, list.size)
                }
                return true
            }

            is Page.OnTheGo -> {
                val entries = onTheGoEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.UserPlaylist -> {
                val entries = userPlaylistEntries(page.id)
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.SongMenu, is Page.AlbumMenu -> {
                val entries = songMenuEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(navigation.page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.AddToPlaylist -> {
                val index = page.index
                val own = playlists.sorted
                if (isSelect) {
                    pressFeedback()
                    val ids = heldTracks.map { it.id }
                    val name: String
                    if (index == 0) {
                        val (made, list) = playlists.create()
                        playlists = made.add(ids, list.id)
                        name = list.name
                    } else if (index - 1 in own.indices) {
                        playlists = playlists.add(ids, own[index - 1].id)
                        name = own[index - 1].name
                    } else {
                        return true
                    }
                    savePlaylists()
                    notice = "Added to $name"
                    leaveMenu()
                } else {
                    moveRow(steps, 1 + own.size)
                }
                return true
            }

            is Page.ConfirmDelete -> {
                val entries = deleteEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.Playlist -> {
                val list = playlistTracks(page.kind)
                if (isSelect) {
                    list.getOrNull(page.index)?.let { play(it, list) }
                } else {
                    moveRow(steps, list.size)
                }
                return true
            }

            is Page.MediaPlaylist -> {
                val list = phoneLibrary.playlistTracks(page.ref.id)
                if (isSelect) {
                    list.getOrNull(page.index)?.let { play(it, list) }
                } else {
                    moveRow(steps, list.size)
                }
                return true
            }

            is Page.MediaLibrary -> {
                val entries = mediaLibraryEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.Audiobooks -> {
                val entries = audiobookMenuEntries()
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.Audiobook -> {
                val entries = audiobookDetailEntries(page.key)
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action, page.key) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.ArtistInfo -> {
                if (isSelect && navigation.settings.lookup) lookup.findArtist(page.name, again = true)
                return true
            }

            is Page.Icons -> {
                if (isSelect) {
                    pressFeedback()
                    icons.getOrNull(page.index)?.let { useIcon(it.set) }
                } else {
                    moveRow(steps, icons.size)
                }
                return true
            }

            is Page.Server -> {
                val entries = serverEntries(page.place)
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action, page.place) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            is Page.Cloud -> {
                val entries = cloudEntries(page.path)
                if (isSelect) {
                    pressFeedback()
                    entries.getOrNull(page.index)?.let { perform(it.action, page.path) }
                } else {
                    moveRow(steps, entries.size)
                }
                return true
            }

            else -> return false
        }
    }

    /**
     * One wheel event on a search page. Row 0 is the key strip and the rows after it are results.
     * Returns the result that was chosen, if the center was pressed on one. The query and the key
     * are Swift's `inout` parameters, read from the first of each pair and written with the second.
     */
    private fun searchInput(
        index: Int, steps: Int, isSelect: Boolean, turnedWheel: Boolean,
        query: String, setQuery: (String) -> Unit, key: Int, setKey: (Int) -> Unit, resultCount: Int,
    ): Int? {
        if (index == 0) {
            if (isSelect) {
                setQuery(SearchKeys.type(SearchKeys.all[key], query))
                pressFeedback()
            } else if (turnedWheel) {
                val count = SearchKeys.all.size
                setKey(((key + steps) % count + count) % count)
                tickFeedback()
            } else if (steps < 0) {
                setQuery(SearchKeys.type("⌫", query))
                pressFeedback()
            } else if (resultCount > 0) {
                wantsKeyboard = false
                setPage(navigation.page.replacingIndex(1))
                pressFeedback()
            }
            return null
        }
        if (isSelect) {
            pressFeedback()
            return index - 1
        }
        // Turning up past the first result goes back to the keys.
        val next = min(max(index + steps, 0), resultCount)
        if (next != index) {
            setPage(navigation.page.replacingIndex(next))
            tickFeedback()
        } else if (navigation.settings.haptics) {
            haptics.bump()
        }
        return null
    }

    /**
     * A result row was touched. The row is highlighted directly: while the key strip has the wheel,
     * a turn would move along the keys and the press would type a letter.
     */
    fun pickSearchResult(slot: Int) {
        if (!navigation.page.isSearch || slot < 0) return
        wantsKeyboard = false
        setPage(navigation.page.replacingIndex(slot + 1))
        selectShown()
    }

    /** A touch on a row: the highlight moves there, and once that has been seen, the center is pressed. */
    fun tapRow(index: Int) {
        val steps = index - navigation.page.index
        if (steps != 0) send(NavCommand.Wheel(steps))
        selectShown()
    }

    /** Presses the center a moment later, so the page that leaves leaves with its highlight in place. */
    private fun selectShown() {
        val page = navigation.page
        task {
            delay(40)
            if (navigation.page == page) send(NavCommand.Select)
        }
    }

    /** The system keyboard finished a query: move to the results. */
    fun submitSearch() {
        wantsKeyboard = false
        val found = when (navigation.page) {
            is Page.PodcastSearch -> podcasts.results.size
            is Page.ServerSearch -> server.results.size
            is Page.Search -> searchHits.size
            is Page.RadioSearch -> radio.results.size
            is Page.ArchiveSearch -> archive.results.size
            else -> return
        }
        if (found > 0) setPage(navigation.page.replacingIndex(1))
    }

    internal fun open(page: Page) {
        forward = true
        navigation = navigation.copy(backStack = navigation.backStack + navigation.page, page = page)
    }

    /**
     * Opens a page once it has something to show, or after a quarter of a second. A server that is
     * near answers in less, and its list is there when the page slides in.
     */
    internal fun openWhenReady(page: Page, ready: () -> Boolean) {
        opening?.cancel()
        if (ready()) {
            open(page)
            return
        }
        val from = navigation.page
        opening = task {
            val limit = SystemClock.uptimeMillis() + 250
            while (!ready() && SystemClock.uptimeMillis() < limit) delay(12)
            // The listener may have gone elsewhere in the meantime.
            if (navigation.page.screen == from.screen) open(page)
        }
    }

    internal fun openShow(show: PodcastRef) {
        podcasts.refresh(show)
        openWhenReady(Page.PodcastShow(show, index = 0)) { podcasts.episodes[show.feed] != null || show.feed in podcasts.failed }
    }

    private fun moveRow(steps: Int, count: Int) {
        if (steps == 0 || count <= 0) return
        val index = navigation.page.index
        val next = min(max(index + steps, 0), count - 1)
        if (next != index) {
            setPage(navigation.page.replacingIndex(next))
            tickFeedback()
        } else if (navigation.settings.haptics) {
            haptics.bump()
        }
    }

    private fun tickFeedback() {
        if (navigation.settings.haptics) haptics.tick()
        if (navigation.settings.clicks) haptics.click()
    }

    private fun pressFeedback() {
        if (navigation.settings.haptics) haptics.release()
        if (navigation.settings.clicks) haptics.click()
    }

    /** The owned track for an episode, if it was downloaded and its file is still there. */
    internal fun ownedTrack(episode: PodcastEpisode): Track? {
        val id = podcasts.trackID(episode) ?: return null
        return owned.firstOrNull { it.id == id && it.available }
    }

    /**
     * Plays an episode, and on through the list it was chosen from. One that is not on the phone
     * is downloaded first.
     */
    internal fun play(episode: PodcastEpisode, show: PodcastRef, list: List<Track>) {
        ownedTrack(episode)?.let { track ->
            play(track, if (list.any { it.id == track.id }) list else listOf(track))
            return
        }
        // The episode chosen last plays when it arrives, also one chosen again while it is on its
        // way. Asked for twice, it is still downloaded once. Anything started meanwhile wins.
        if (!canAddToLibrary()) return
        newStart()
        playWhenDownloaded = episode.id
        podcasts.download(episode, show)
        notice = if (podcasts.isWaiting(episode)) "${episode.title} is in line to download." else "Downloading ${episode.title}"
    }

    /**
     * A finished download becomes an owned file in the library, under Podcasts and the show's name.
     * One nobody asked for says nothing.
     */
    private fun adopt(episode: PodcastEpisode, show: PodcastRef, file: File, asked: Boolean) {
        val folder = episodeFileName(show.title, "file:///show.mp3").dropLast(4)
        val path = "Podcasts/$folder/${episodeFileName(episode.title, episode.audio)}"
        val modified = episode.published ?: System.currentTimeMillis()
        // The download is the app's own file, so the library takes it without copying it.
        val report = attempt { store.import(listOf(ImportSource(path, modified, file, staged = true))) } ?: ImportReport(emptyList())
        val id = report.added.firstOrNull() ?: report.duplicates.firstOrNull()
        if (id == null) {
            if (asked) notice = "Could not keep ${episode.title}. ${importNotice(report)}"
            return
        }
        podcasts.remember(episode, id, show)
        reloadOwned()
        if (asked) notice = "Downloaded ${episode.title}"
        val track = owned.firstOrNull { it.id == id }
        if (playWhenDownloaded != episode.id || track == null) return
        val page = navigation.page
        val list = when {
            page is Page.PodcastShow && page.show.feed == show.feed -> episodeTracks(show.feed)
            page is Page.LatestEpisodes -> latestOnPhone
            else -> return
        }
        playWhenDownloaded = null
        play(track, list)
    }

    /** Reads the library again after something was added to it or taken out. */
    internal fun reloadOwned() {
        owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
    }

    /** The downloaded episodes of a show, newest first. Next and previous move through these. */
    internal fun episodeTracks(feed: String): List<Track> = (podcasts.episodes[feed] ?: emptyList()).mapNotNull { ownedTrack(it) }

    /**
     * The episodes that were downloaded from a show, which go when it does. Another show can list
     * the same ones, and those it brought are its own.
     */
    internal fun downloads(of: String): List<Track> = owned.filter { podcasts.show(it.id) == of }

    // MARK: Song menu, playlists and deleting

    /** A row and what the center does on it: Swift's `(row:, action:)`. */
    private data class Entry<A>(val row: LCDRow, val action: A)

    private sealed interface SongAction {
        data class Play(val track: Track, val list: List<Track>) : SongAction
        data object PlayNext : SongAction
        data object AddToOnTheGo : SongAction
        data object AddToPlaylist : SongAction
        data class Remove(val from: String?, val at: Int) : SongAction
        data object AskDelete : SongAction
        data object SaveOnTheGo : SongAction
        data object ClearOnTheGo : SongAction
        data class Rename(val id: String) : SongAction
        data class AskDeletePlaylist(val id: String) : SongAction
        data class MarkPlayed(val played: Boolean) : SongAction
        data class MarkFinished(val finished: Boolean) : SongAction
        data object CycleSleep : SongAction
        data class StartMix(val track: Track) : SongAction
        data class KeepStation(val station: ServerStation) : SongAction
        data class CycleSpeed(val track: Track) : SongAction
        data object Confirm : SongAction
        data object Cancel : SongAction
    }

    /**
     * What the Delete page is about: songs to take off the phone, a playlist, something named in
     * Storage, or a podcast with all its episodes.
     */
    internal sealed interface Deletion {
        data class Songs(val list: List<Track>) : Deletion
        data class Playlist(val id: String) : Deletion
        data class Named(val list: List<Track>, val name: String) : Deletion
        data class Show(val show: PodcastRef) : Deletion
    }

    internal fun askToDelete(what: Deletion) {
        pendingDeletion = what
        open(Page.ConfirmDelete(index = 0))
    }

    /**
     * A song that can be kept in a playlist: in the library, as a file or from the phone's music
     * library. Songs streamed from a server or fetched from Nextcloud are not kept.
     */
    private fun listable(track: Track): Boolean =
        track.collection == CollectionKind.owned && !track.id.isFromServer && !track.id.isRadio && cloudTracks[track.id.rawValue] == null

    /** A song that is the app's own file, which can be taken off the phone. The phone library's are not. */
    private fun deletable(track: Track): Boolean = listable(track) && !track.id.isFromPhoneLibrary

    /**
     * The songs a playlist lists that can still be found, with their place in it. A song of the
     * phone's music library is found again by its media store id.
     */
    private fun listedSongs(items: List<String>): List<Pair<Int, Track>> = items.mapIndexedNotNull { place, raw ->
        val id = TrackID.of(raw) ?: return@mapIndexedNotNull null
        val found = resolve(id)
        if (found != null && listable(found)) return@mapIndexedNotNull Pair(place, found)
        val pid = mediaLibraryPersistentID(id)
        val again = pid?.let { phoneLibrary.track(forPersistentID = it) }
        if (again != null) Pair(place, again) else null
    }

    private val onTheGoSongs: List<Pair<Int, Track>> get() = listedSongs(playlists.onTheGo)

    private fun onTheGoEntries(): List<Entry<SongAction>> {
        val songs = onTheGoSongs
        val list = songs.map { it.second }
        val entries = songs.map { Entry<SongAction>(LCDRow(title = it.second.title, hint = shownArtist(it.second.artist)), SongAction.Play(it.second, list)) }.toMutableList()
        if (songs.isEmpty()) {
            entries.add(Entry(LCDRow(title = "Hold the center on a song to add it."), SongAction.Cancel))
        } else {
            entries.add(Entry(LCDRow(title = "Save as Playlist", hint = "+"), SongAction.SaveOnTheGo))
            entries.add(Entry(LCDRow(title = "Clear On-The-Go"), SongAction.ClearOnTheGo))
        }
        return entries
    }

    private fun userPlaylistEntries(id: String): List<Entry<SongAction>> {
        val playlist = playlists.list(id) ?: return emptyList()
        val songs = listedSongs(playlist.items)
        val list = songs.map { it.second }
        return songs.map { Entry<SongAction>(LCDRow(title = it.second.title, hint = shownArtist(it.second.artist)), SongAction.Play(it.second, list)) } +
            listOf(Entry(LCDRow(title = "Rename", hint = "›"), SongAction.Rename(id)), Entry(LCDRow(title = "Delete Playlist"), SongAction.AskDeletePlaylist(id)))
    }

    private fun songMenuEntries(): List<Entry<SongAction>> {
        val held = heldTracks
        val first = held.firstOrNull() ?: return emptyList()
        // Opened on Now Playing, the menu is also about how it plays.
        val from = navigation.backStack.lastOrNull()
        val onNowPlaying = from is Page.NowPlaying
        val sleepRow = Entry<SongAction>(LCDRow(title = "Sleep Timer", hint = sleepSetting.title), SongAction.CycleSleep)
        if (first.id.isRadio) {
            // A station does not end, so nothing comes after it. What it can be is kept.
            val station = radioTracks[first.id.rawValue]?.second
            return listOfNotNull(
                station?.let { Entry(LCDRow(title = if (radio.saved.holds(it)) "Remove from Radio" else "Keep in Radio"), SongAction.KeepStation(it)) },
                sleepRow.takeIf { onNowPlaying },
            )
        }
        val entries = mutableListOf<Entry<SongAction>>(Entry(LCDRow(title = "Play Next"), SongAction.PlayNext))
        if (held.size == 1 && listable(first) && !first.isAudiobook && !podcasts.holds(first.id)) entries.add(Entry(LCDRow(title = "Start a Mix"), SongAction.StartMix(first)))
        if (held.all(::listable)) {
            entries.add(Entry(LCDRow(title = "Add to On-The-Go"), SongAction.AddToOnTheGo))
            entries.add(Entry(LCDRow(title = "Add to Playlist", hint = "›"), SongAction.AddToPlaylist))
        }
        // Opened on a playlist's song, the song can be taken out of that playlist.
        if (held.size == 1 && navigation.page is Page.SongMenu && from != null) {
            when (from) {
                is Page.UserPlaylist -> playlists.list(from.id)?.let { playlist ->
                    val songs = listedSongs(playlist.items)
                    songs.getOrNull(from.index)?.let { entries.add(Entry(LCDRow(title = "Remove from Playlist"), SongAction.Remove(from.id, it.first))) }
                }
                is Page.OnTheGo -> onTheGoSongs.getOrNull(from.index)?.let {
                    entries.add(Entry(LCDRow(title = "Remove from On-The-Go"), SongAction.Remove(null, it.first)))
                }
                else -> {}
            }
        }
        if (held.size == 1 && podcasts.holds(first.id)) {
            val played = resumePoints.state(first.id) == ListenState.Played
            entries.add(Entry(LCDRow(title = if (played) "Mark as Unplayed" else "Mark as Played"), SongAction.MarkPlayed(!played)))
        }
        val book = held.all { it.isAudiobook }
        if (book) {
            val finished = bookmarks[audiobookKey(first).storageKey]?.finished == true
            entries.add(Entry(LCDRow(title = if (finished) "Mark as Not Finished" else "Mark as Finished"), SongAction.MarkFinished(!finished)))
        }
        if (onNowPlaying) {
            speed(first)?.let { entries.add(Entry(LCDRow(title = "Speed", hint = it.title), SongAction.CycleSpeed(first))) }
            entries.add(sleepRow)
        }
        if (held.all(::deletable)) {
            val title = if (held.size == 1) "Delete from Phone" else if (book) "Delete Book from Phone" else "Delete Album from Phone"
            entries.add(Entry(LCDRow(title = title), SongAction.AskDelete))
        }
        return entries
    }

    private fun deleteEntries(): List<Entry<SongAction>> {
        var hint = ""
        val what = when (val deletion = pendingDeletion) {
            is Deletion.Songs -> when {
                deletion.list.size == 1 -> "Delete “${deletion.list[0].title}”"
                deletion.list.all { it.isAudiobook } -> "Delete “${audiobookKey(deletion.list[0]).title}”"
                else -> "Delete ${deletion.list.size} songs"
            }
            is Deletion.Playlist -> "Delete “${playlists.list(deletion.id)?.name ?: "Playlist"}”"
            is Deletion.Named -> {
                hint = sizeText(storedBytes(deletion.list))
                "Delete ${deletion.name}"
            }
            is Deletion.Show -> {
                val count = downloads(of = deletion.show.feed).size
                hint = if (count == 0) "" else if (count == 1) "1 episode" else "$count episodes"
                "Remove “${deletion.show.title}”"
            }
            null -> return listOf(Entry(LCDRow(title = "Cancel"), SongAction.Cancel))
        }
        // Cancel comes first, so a press made without looking keeps everything.
        return listOf(Entry(LCDRow(title = "Cancel"), SongAction.Cancel), Entry(LCDRow(title = what, hint = hint), SongAction.Confirm))
    }

    private fun perform(action: SongAction) {
        when (action) {
            is SongAction.Play -> play(action.track, action.list)
            SongAction.PlayNext -> {
                playNext(heldTracks)
                leaveMenu()
            }
            SongAction.AddToOnTheGo -> {
                playlists = playlists.addToOnTheGo(heldTracks.map { it.id })
                savePlaylists()
                notice = "Added to On-The-Go"
                leaveMenu()
            }
            SongAction.AddToPlaylist -> open(Page.AddToPlaylist(index = 0))
            is SongAction.Remove -> {
                playlists = playlists.remove(action.at, action.from)
                savePlaylists()
                leaveMenu()
            }
            SongAction.AskDelete -> askToDelete(Deletion.Songs(heldTracks))
            SongAction.SaveOnTheGo -> {
                val (saved, list) = playlists.saveOnTheGo()
                if (list != null) {
                    playlists = saved
                    savePlaylists()
                    notice = "Saved as ${list.name}"
                    setPage(navigation.page.replacingIndex(0))
                }
            }
            SongAction.ClearOnTheGo -> {
                playlists = playlists.copy(onTheGo = emptyList())
                savePlaylists()
                setPage(navigation.page.replacingIndex(0))
            }
            is SongAction.Rename -> {
                renameText = playlists.list(action.id)?.name ?: ""
                renamingPlaylist = action.id
            }
            is SongAction.AskDeletePlaylist -> askToDelete(Deletion.Playlist(action.id))
            SongAction.Confirm -> {
                when (val deletion = pendingDeletion) {
                    is Deletion.Songs -> deleteFromPhone(deletion.list)
                    is Deletion.Playlist -> {
                        val name = playlists.list(deletion.id)?.name ?: "Playlist"
                        playlists = playlists.delete(deletion.id)
                        savePlaylists()
                        notice = "Deleted $name"
                    }
                    is Deletion.Named -> {
                        deleteFromPhone(deletion.list, copies = false, quietly = true)
                        notice = "Deleted ${deletion.name}"
                    }
                    is Deletion.Show -> {
                        pendingDeletion = null
                        leaveMenu()
                        remove(deletion.show)
                        return
                    }
                    null -> {}
                }
                pendingDeletion = null
                leaveMenu()
            }
            SongAction.Cancel -> {
                pendingDeletion = null
                if (navigation.page is Page.ConfirmDelete) leaveMenu()
            }
            is SongAction.MarkPlayed -> {
                val now = System.currentTimeMillis()
                if (action.played) letGo { track -> heldTracks.any { it.id == track.id } }
                for (track in heldTracks) resumePoints = resumePoints.mark(track.id, action.played, now)
                saveResumePoints()
                leaveMenu()
            }
            SongAction.CycleSleep -> setSleep(sleep.setting.next)
            is SongAction.CycleSpeed -> {
                updateSettings { if (action.track.isAudiobook) it.copy(audiobookSpeed = it.audiobookSpeed.next) else it.copy(podcastSpeed = it.podcastSpeed.next) }
                attempt { store.saveSettings(navigation.settings) }
                speedChanged()
            }
            is SongAction.StartMix -> startMix(action.track)
            is SongAction.KeepStation -> {
                notice = if (keepOrLetGo(action.station)) "${action.station.name} is in Radio" else "Removed ${action.station.name}"
                leaveMenu()
            }
            is SongAction.MarkFinished -> {
                heldTracks.firstOrNull()?.let { first ->
                    val key = audiobookKey(first)
                    if (action.finished) {
                        letGo { it.isAudiobook && audiobookKey(it) == key }
                        finishBook(first)
                    } else {
                        // At its start, rather than with no place: a server the book is from has it as finished.
                        bookmarks = bookmarks + (key.storageKey to AudiobookBookmark.of(first.id, 0.0, 0.0, System.currentTimeMillis()))
                        saveBookmarks()
                        keepInStep(key.storageKey)
                    }
                }
                leaveMenu()
            }
        }
    }

    /** What is marked as heard leaves the player, as its place in there would undo the mark. */
    internal fun letGo(matches: (Track) -> Boolean) {
        if (playback.track?.let(matches) != true) return
        emptyPlayer()
        queue = null
        queueSource = null
        persistPlayback()
        publishNowPlaying()
    }

    /** Nothing is loaded: no place and no length of the last track are left to show. */
    private fun emptyPlayer() {
        playback.clear()
        engine.unload()
        navigation = navigation.copy(selectedTrackID = null)
    }

    /** What the LCD's title bar says. Pages about one song or playlist name it. */
    fun title(page: Page): String = when (page) {
        is Page.SongMenu -> {
            // Held on a book or an album, the menu is about all of it.
            val first = heldTracks.firstOrNull()
            if (heldTracks.size > 1 && first != null) {
                if (first.isAudiobook) audiobookKey(first).title else first.album
            } else {
                resolve(page.id)?.title ?: page.title
            }
        }
        is Page.UserPlaylist -> playlists.list(page.id)?.name ?: page.title
        is Page.EpisodeMenu -> podcasts.episodes[page.show.feed]?.firstOrNull { it.id == page.episode }?.title ?: page.title
        is Page.ConfirmDelete -> if (pendingDeletion is Deletion.Show) "Remove Podcast" else page.title
        else -> page.title
    }

    /** The name typed for a playlist. */
    fun finishRename() {
        renamingPlaylist?.let { playlists = playlists.rename(it, renameText) }
        renamingPlaylist = null
        savePlaylists()
    }

    private fun savePlaylists() = writeJson(playlistsFile) { storedJson.encodeToString(UserPlaylists.serializer(), playlists) }

    /** The center held on a song in a list the app fills: a playlist, a search, On-The-Go. */
    private fun holdOnAppPage(): Boolean {
        val index = navigation.page.index
        pageRows(navigation.page)?.let { list ->
            val hold = list.getOrNull(index)?.hold ?: return true
            pressFeedback()
            hold()
            return true
        }
        val held: Track? = when (val page = navigation.page) {
            is Page.NowPlaying -> {
                // A station or an episode plays with the demo songs on the menus as well.
                val track = currentTrack
                if (navigation.collection != CollectionKind.demo || track?.collection != CollectionKind.owned) return false
                track
            }
            is Page.RadioSearch -> {
                val station = (if (index > 0) radio.results.getOrNull(index - 1) else null) ?: return true
                pressFeedback()
                holdStation(station)
                return true
            }
            is Page.Playlist -> playlistTracks(page.kind).getOrNull(index)
            is Page.Mix -> mixTracks(page.mix).getOrNull(index)
            is Page.MediaPlaylist -> phoneLibrary.playlistTracks(page.ref.id).getOrNull(index)
            is Page.Search -> when (val hit = if (index > 0) searchHits.getOrNull(index - 1) else null) {
                is SearchHit.Song -> hit.track
                is SearchHit.Episode -> hit.track
                is SearchHit.Book -> {
                    holdBook(hit.book)
                    return true
                }
                null -> null
            }
            is Page.OnTheGo -> onTheGoSongs.getOrNull(index)?.second
            is Page.UserPlaylist -> listedSongs(playlists.list(page.id)?.items ?: emptyList()).getOrNull(index)?.second
            is Page.Audiobooks -> {
                shownBooks.getOrNull(index)?.let { holdBook(it) }
                return true
            }
            else -> return false
        }
        // The demo songs have no menu. A book or an episode kept beside them does.
        if (held == null || held.collection != CollectionKind.owned) return true
        heldTracks = listOf(held)
        pressFeedback()
        open(Page.SongMenu(held.id, index = 0))
        return true
    }

    private fun holdBook(book: Audiobook) {
        val first = book.tracks.firstOrNull() ?: return
        heldTracks = book.tracks
        pressFeedback()
        open(Page.SongMenu(first.id, index = 0))
    }

    /**
     * Plays songs that go with one, starting with it. Playing already, the song goes on and the mix
     * comes after it.
     */
    private fun startMix(from: Track) {
        mixTurn += 1
        // The copy the menus list stands for every copy of the song.
        val known = songCopies.copies(from).firstOrNull() ?: from
        val mix = similarSongs(known, tracks, history, today, turn = mixTurn)
        if (mix.isEmpty()) {
            notice = "Not enough songs like this one yet."
            return
        }
        leaveMenu()
        val playing = playback.track
        if (playing?.id == from.id && playback.engine.isPlaying) {
            queue = listOf(playing) + mix.drop(1)
            queueSource = null
            playback.moved(0)
            saveQueue()
            publishNowPlaying()
        } else {
            shuffleForNextPlay = ShuffleMode.off
            play(mix[0], mix)
        }
        notice = "A mix of ${mix.size} songs, from ${from.title}"
    }

    /** Takes a podcast off the phone: its episodes, its subscription and all that was kept about it. */
    private fun remove(show: PodcastRef) {
        deleteFromPhone(downloads(of = show.feed), copies = false, quietly = true)
        podcasts.remove(show)
        // Its own pages have nothing to show any more.
        var page = navigation.page
        val stack = navigation.backStack.toMutableList()
        while (isAbout(show, page) && stack.isNotEmpty()) page = stack.removeAt(stack.size - 1)
        val count = rows(page).size
        if (count > 0 && page.index >= count) page = page.replacingIndex(count - 1)
        forward = false
        navigation = navigation.copy(backStack = stack, page = page)
        notice = "Removed ${show.title}"
    }

    private fun isAbout(show: PodcastRef, page: Page): Boolean = when (page) {
        is Page.PodcastShow -> page.show.feed == show.feed
        is Page.PodcastMenu -> page.show.feed == show.feed
        is Page.EpisodeMenu -> page.show.feed == show.feed
        else -> false
    }

    /** A touch held on a row: the highlight moves there, then the center is held. */
    fun holdRow(index: Int) {
        val steps = index - navigation.page.index
        if (steps != 0) send(NavCommand.Wheel(steps))
        send(NavCommand.Hold)
    }

    /** Songs go in after the one playing, in the list it plays from. With nothing playing they start. */
    private fun playNext(list: List<Track>) {
        if (list.isEmpty()) return
        val current = playback.track
        if (current == null) {
            play(list[0], list)
            return
        }
        val order = (queue ?: playingList).toMutableList()
        val at = (playback.place(order) ?: order.indexOfFirst { it.id == current.id }.takeIf { it >= 0 } ?: -1) + 1
        order.addAll(min(max(at, 0), order.size), list)
        queue = order
        // What was added keeps its place if Shuffle is switched afterwards.
        queueSource = null
        playback.moved(if (at - 1 >= 0) at - 1 else null)
        saveQueue()
        notice = if (list.size == 1) "${list[0].title} plays next" else "${list.size} songs play next"
        publishNowPlaying()
    }

    /**
     * Takes songs off the phone, with everything kept about them. A song held more than once goes
     * with all its copies, or the next copy would take its place in the list. Without `copies` only
     * the files given go, and a copy that stays takes their place in playlists, with their plays
     * and stars.
     */
    internal fun deleteFromPhone(list: List<Track>, copies: Boolean = true, quietly: Boolean = false) {
        val shown = list.filter(::deletable)
        if (shown.isEmpty()) return
        val songCopies = ownedCopies
        val doomed = shown.toMutableList()
        val ids = shown.map { it.id }.toMutableSet()
        if (copies) {
            for (track in shown) {
                for (copy in songCopies.copies(track)) if (deletable(copy) && ids.add(copy.id)) doomed.add(copy)
            }
        } else {
            val stays = HashMap<TrackID, TrackID>()
            for (track in shown) songCopies.copies(track).firstOrNull { it.id !in ids }?.let { stays[track.id] = it.id }
            playlists = playlists.replace(stays)
            for ((gone, kept) in stays) history = handOver(history, gone, kept)
        }
        val heard = shown.filter { resumePoints.state(it.id) == ListenState.Played }.map { it.id }.toSet()
        if (playback.track?.let { it.id in ids } == true) emptyPlayer()
        val gone = attempt { store.delete(doomed.map { it.id }) } ?: emptyList()
        playlists = playlists.forget(ids)
        savePlaylists()
        resumePoints = resumePoints.forget(ids)
        saveResumePoints()
        history = history - ids.map { it.rawValue }.toSet()
        for (id in ids) podcasts.forget(track = id, heard = id in heard)
        saveHistory()
        queue = queue?.filter { it.id !in ids }
        queueSource = queueSource?.filter { it.id !in ids }
        val current = playback.track
        val left = queue
        if (current != null && left != null) playback.moved(left.indexOfFirst { it.id == current.id }.takeIf { it >= 0 })
        reloadOwned()
        // Told by the songs the listener chose, not by how many copies each had.
        val deleted = gone.toSet()
        val songs = shown.filter { it.id in deleted }
        if (!quietly) notice = if (songs.size == 1) "Deleted ${songs[0].title}" else "Deleted ${songs.size} songs"
        persistPlayback()
        publishNowPlaying()
    }

    /** Back out of a song menu and what it opened, to the list it was opened on. */
    internal fun leaveMenu() {
        forward = false
        var page = navigation.page
        val stack = navigation.backStack.toMutableList()
        while (isMenuFlow(page) && stack.isNotEmpty()) page = stack.removeAt(stack.size - 1)
        // The list may be shorter now, after a delete or a song taken out.
        val count = rows(page).size
        if (count > 0 && page.index >= count) page = page.replacingIndex(count - 1)
        navigation = navigation.copy(backStack = stack, page = page)
    }

    private fun isMenuFlow(page: Page): Boolean =
        page is Page.SongMenu || page is Page.AlbumMenu || page is Page.PodcastMenu || page is Page.EpisodeMenu || page is Page.AddToPlaylist || page is Page.ConfirmDelete

    // MARK: Audiobooks

    private sealed interface AudiobookMenuAction {
        data class Open(val key: BookKey) : AudiobookMenuAction
        data object OpenFree : AudiobookMenuAction
        data object OpenServer : AudiobookMenuAction
        data object AddFiles : AudiobookMenuAction
        data object AddFolder : AudiobookMenuAction
    }

    private sealed interface AudiobookDetailAction {
        data class Resume(val place: BookPlace) : AudiobookDetailAction
        data class PlayPart(val track: Track, val at: Double) : AudiobookDetailAction
        data object Nothing : AudiobookDetailAction
    }

    /** The books as the Audiobooks page lists them: those being read first, the last one on top. */
    private val shownBooks: List<Audiobook> get() = booksByUse(audiobooks, bookmarks)

    private fun audiobookMenuEntries(): List<Entry<AudiobookMenuAction>> {
        val entries = mutableListOf<Entry<AudiobookMenuAction>>()
        for (book in shownBooks) {
            val mark = bookmarks[book.key.storageKey]
            val art: LCDRow.Thumb = book.tracks.firstOrNull()?.let { LCDRow.Thumb.Cover(CoverRef.Track(it.id)) } ?: LCDRow.Thumb.Image(null)
            entries.add(Entry(LCDRow(title = book.title, hint = audiobookRowHint(book, mark), thumb = art, wholeThumb = true), AudiobookMenuAction.Open(book.key)))
        }
        if (books.account != null) entries.add(Entry(LCDRow(title = "Audiobookshelf", hint = "›"), AudiobookMenuAction.OpenServer))
        entries.add(Entry(LCDRow(title = "Free audiobooks", hint = "›"), AudiobookMenuAction.OpenFree))
        entries.add(Entry(LCDRow(title = "Add audiobook", hint = "+"), AudiobookMenuAction.AddFiles))
        entries.add(Entry(LCDRow(title = "Add audiobook folder", hint = "+"), AudiobookMenuAction.AddFolder))
        return entries
    }

    private fun perform(action: AudiobookMenuAction) {
        when (action) {
            is AudiobookMenuAction.Open -> {
                audiobooks.firstOrNull { it.key == action.key }?.tracks?.singleOrNull()?.let { loadChapters(it) }
                keepInStep(action.key.storageKey)
                open(Page.Audiobook(action.key, index = 0))
            }
            AudiobookMenuAction.OpenFree -> {
                archive.load(ArchiveShelf.books)
                openWhenReady(Page.Archive(ArchiveShelf.books, index = 0)) { ArchiveShelf.books.name !in archive.loading }
            }
            AudiobookMenuAction.OpenServer -> openBookPlace(ShelfPlace.root)
            AudiobookMenuAction.AddFiles -> {
                importAsAudiobook = true
                showFileImporter = true
            }
            AudiobookMenuAction.AddFolder -> {
                importAsAudiobook = true
                showFolderImporter = true
            }
        }
    }

    private fun audiobookDetailEntries(key: BookKey): List<Entry<AudiobookDetailAction>> {
        val book = audiobooks.firstOrNull { it.key == key }
        if (book == null || book.tracks.isEmpty()) return listOf(Entry(LCDRow(title = "Book not found"), AudiobookDetailAction.Nothing))
        val entries = mutableListOf<Entry<AudiobookDetailAction>>()
        val place = resumePlace(book, bookmarks[key.storageKey])
        if (place != null) {
            val clock = formatBookClock(place.position)
            entries.add(Entry(LCDRow(title = "Resume", hint = if (book.tracks.size > 1) "Part ${place.part + 1} · $clock" else clock), AudiobookDetailAction.Resume(place)))
        }
        val single = book.tracks.singleOrNull()
        if (single != null) {
            val chapters = chaptersCache[single.id] ?: emptyList()
            if (chapters.isNotEmpty()) {
                for (chapter in chapters) {
                    entries.add(Entry(LCDRow(title = chapter.title, hint = formatBookClock(chapter.start)), AudiobookDetailAction.PlayPart(single, chapter.start)))
                }
            } else {
                val label = if (entries.isEmpty()) "Play" else "Start from beginning"
                val length = expectedDuration(single)
                entries.add(Entry(LCDRow(title = label, hint = if (length > 0) formatBookClock(length) else single.format.label), AudiobookDetailAction.PlayPart(single, 0.0)))
            }
        } else {
            for ((slot, part) in book.tracks.withIndex()) {
                val hint = if (place == null || slot > place.part) part.format.label else if (slot == place.part) "▶" else "✓"
                entries.add(Entry(LCDRow(title = part.title, hint = hint), AudiobookDetailAction.PlayPart(part, 0.0)))
            }
        }
        return entries
    }

    private fun perform(action: AudiobookDetailAction, key: BookKey) {
        val book = audiobooks.firstOrNull { it.key == key } ?: return
        when (action) {
            is AudiobookDetailAction.Resume -> {
                val target = book.tracks.getOrNull(action.place.part) ?: return
                // Left a while ago, it goes on a little before, to pick up the thread.
                val back = rewind(since = bookmarks[key.storageKey]?.updatedAtMillis)
                startAudiobook(target, book.tracks, max(0.0, action.place.position - back))
            }
            is AudiobookDetailAction.PlayPart -> startAudiobook(action.track, book.tracks, action.at)
            AudiobookDetailAction.Nothing -> {}
        }
    }

    /**
     * Where the book a track is part of goes on. A phone library that has not been read yet has no
     * books, only the tracks asked for by name, so there the part the bookmark names stands alone.
     */
    private fun bookPlace(track: Track, collection: CollectionKind): Pair<Track, Double>? {
        val key = audiobookKey(track)
        val mark = bookmarks[key.storageKey] ?: return null
        val book = audiobooks.firstOrNull { it.key == key }
            ?: Audiobook(key = key, title = key.title, author = "", tracks = listOfNotNull(this.track(mark.trackID, collection)))
        return resumePlace(book, mark)?.let { book.tracks[it.part] to it.position }
    }

    private fun startAudiobook(track: Track, list: List<Track>, time: Double) {
        loadChapters(track)
        play(track, list)
        // Only the book that started is moved to its place: one that could not play leaves the song playing where it is.
        if (time > 0 && playback.track?.id == track.id) {
            playback.seekTo(time)
            elapsed = time
            persistPlayback()
            publishNowPlaying()
        }
    }

    fun activeChapterTitle(track: Track): String? {
        if (!track.isAudiobook) return null
        val chapters = chaptersCache[track.id]
        if (chapters.isNullOrEmpty()) return null
        val position = if (playback.track?.id == track.id) elapsed else (bookmarks[audiobookKey(track).storageKey]?.position ?: 0.0)
        val index = chapterIndex(position, chapters) ?: return null
        return chapters[index].title
    }

    internal fun loadChapters(track: Track) {
        if (!track.isAudiobook || chaptersCache[track.id] != null || track.id in chapterLoading) return
        val url = fileURL(track) ?: return
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "file" && !(scheme == "content" && track.id.isFromPhoneLibrary)) return
        chapterLoading.add(track.id)
        task {
            val found = withContext(Dispatchers.IO) { readChapters(url) }
            PageClock.settled()
            chapterLoading.remove(track.id)
            chaptersCache = chaptersCache + (track.id to found)
        }
    }

    /**
     * Nero chapters (`chpl`) of an MP4 book: from its file, or for a book of the phone's music
     * library, from that file through its descriptor. Blocking: call it off the main thread.
     */
    private fun readChapters(url: String): List<AudioChapter> {
        localFile(url)?.let { return readMP4Chapters(it) }
        return try {
            app.contentResolver.openFileDescriptor(url.toUri(), "r")?.use { descriptor ->
                readMP4Chapters(File("/proc/self/fd/${descriptor.fd}"))
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun recordBookProgress(force: Boolean = false) {
        noteEpisode(force)
        val track = playback.track ?: return
        if (!track.isAudiobook) return
        val now = System.currentTimeMillis()
        if (!force && now - lastBookmarkSave < 4000) return
        val key = audiobookKey(track).storageKey
        val position = playback.engine.position
        val length = if (playback.engine.duration > 0) playback.engine.duration else expectedDuration()
        bookmarks = bookmarks + (key to bookmarkNoting(bookmarks[key], track.id, position, length, now))
        lastBookmarkSave = now
        saveBookmarks()
    }

    internal fun saveBookmarks() = writeJson(bookmarksFile) { storedJson.encodeToString(bookmarksSerializer, bookmarks) }

    /** Tells the listener's Audiobookshelf where they are, when the book is one of its. */
    private fun keepPlayingBookInStep() {
        val track = playback.track ?: return
        if (track.isAudiobook) keepInStep(audiobookKey(track).storageKey)
    }

    // MARK: Speech

    /** Books and episodes each have a speed of their own. Music plays as it is. */
    private fun speed(of: Track): AudiobookSpeed? =
        if (of.isAudiobook) navigation.settings.audiobookSpeed else if (podcasts.holds(of.id)) navigation.settings.podcastSpeed else null

    private fun rate(track: Track): Float = speed(track)?.rate ?: 1f

    /** The speed shown beside the format on Now Playing, when it is not the normal one. */
    fun speedBadge(track: Track): String? = speed(track)?.takeIf { it != AudiobookSpeed.x1_0 }?.title

    private fun speedChanged() {
        val track = playback.track ?: return
        engine.setRate(rate(track))
        publishNowPlaying()
    }

    /** How far a book or an episode steps back when it goes on, by how long ago it was left. */
    private fun rewind(since: Long?): Double {
        if (!navigation.settings.smartRewind || since == null || since <= 0) return 0.0
        return smartRewind(max(0.0, (System.currentTimeMillis() - since) / 1000.0))
    }

    /** Where the episode playing is, kept every few seconds and at every change. */
    private fun noteEpisode(force: Boolean = false) {
        val track = playback.track ?: return
        if (!podcasts.holds(track.id)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastEpisodeSave < 5000) return
        lastEpisodeSave = now
        val length = if (playback.engine.duration > 0) playback.engine.duration else expectedDuration()
        resumePoints = resumePoints.note(track.id, playback.engine.position, length, now)
        saveResumePoints()
    }

    internal fun saveResumePoints() = writeJson(resumeFile) { storedJson.encodeToString(ResumePoints.serializer(), resumePoints) }

    /** A song that just started: an episode goes on where it was left. */
    private fun resumeIfEpisode(previous: TrackID?) {
        val track = playback.track ?: return
        if (track.id == previous || !podcasts.holds(track.id)) return
        val place = resumePoints.resume(track.id) ?: return
        playback.seekTo(max(0.0, place - rewind(since = resumePoints.points[track.id.rawValue]?.updatedMillis)))
    }

    /** The last part of a book played to its end. */
    private fun finishBook(track: Track) {
        val key = audiobookKey(track)
        val first = audiobooks.firstOrNull { it.key == key }?.tracks?.firstOrNull() ?: track
        bookmarks = bookmarks + (key.storageKey to AudiobookBookmark.of(first.id, 0.0, 0.0, System.currentTimeMillis(), finished = true))
        saveBookmarks()
        keepInStep(key.storageKey)
    }

    // MARK: Phone music

    private sealed interface MediaLibraryAction {
        data object Connect : MediaLibraryAction
        data object OpenSettings : MediaLibraryAction
        data object OpenSongs : MediaLibraryAction
        data object OpenAudiobooks : MediaLibraryAction
        data object OpenPlaylists : MediaLibraryAction
        data object Refresh : MediaLibraryAction
        data object Disconnect : MediaLibraryAction
        data class Note(val text: String) : MediaLibraryAction
        data object Nothing : MediaLibraryAction
    }

    private fun mediaLibraryEntries(): List<Entry<MediaLibraryAction>> {
        if (phoneLibrary.authorization == PhoneLibraryAuthorization.denied) {
            val rows = mutableListOf<Entry<MediaLibraryAction>>(
                Entry(LCDRow(title = "Access denied in Settings"), MediaLibraryAction.OpenSettings),
                Entry(LCDRow(title = "Open Settings", hint = "›"), MediaLibraryAction.OpenSettings),
            )
            if (navigation.settings.mediaLibrary) rows.add(Entry(LCDRow(title = "Disconnect", hint = "Off"), MediaLibraryAction.Disconnect))
            return rows
        }
        if (!navigation.settings.mediaLibrary) return listOf(Entry(LCDRow(title = "Connect phone music", hint = "›"), MediaLibraryAction.Connect))
        if (phoneLibrary.loading && !phoneLibrary.loaded) return listOf(Entry(LCDRow(title = "Reading phone music…"), MediaLibraryAction.Nothing))

        val entries = mutableListOf<Entry<MediaLibraryAction>>()
        if (phoneLibrary.tracks.isNotEmpty()) {
            entries.add(Entry(LCDRow(title = "Songs", hint = "${phoneLibrary.tracks.size}"), MediaLibraryAction.OpenSongs))
        } else {
            entries.add(Entry(LCDRow(title = "No songs found"), MediaLibraryAction.Note(mediaLibraryNotice(phoneLibrary.currentScan))))
        }
        if (phoneLibrary.audiobooks.isNotEmpty()) {
            entries.add(Entry(LCDRow(title = "Audiobooks", hint = "${phoneLibrary.audiobooks.size}"), MediaLibraryAction.OpenAudiobooks))
        }
        if (phoneLibrary.playlists.isNotEmpty()) {
            entries.add(Entry(LCDRow(title = "Playlists", hint = "${phoneLibrary.playlists.size}"), MediaLibraryAction.OpenPlaylists))
        }
        if (phoneLibrary.skippedProtected > 0) {
            entries.add(Entry(LCDRow(title = "${phoneLibrary.skippedProtected} copy-protected", hint = "DRM"), MediaLibraryAction.Note("1Pod plays only songs that are not copy-protected.")))
        }
        entries.add(Entry(LCDRow(title = if (phoneLibrary.loading) "Refreshing…" else "Refresh library", hint = "↻"), MediaLibraryAction.Refresh))
        entries.add(Entry(LCDRow(title = "Disconnect", hint = "Off"), MediaLibraryAction.Disconnect))
        return entries
    }

    private fun perform(action: MediaLibraryAction) {
        when (action) {
            MediaLibraryAction.Connect -> connectMediaLibrary()
            MediaLibraryAction.OpenSettings -> {
                pendingMediaSettings = true
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                attempt { app.startActivity(intent) }
            }
            MediaLibraryAction.OpenSongs -> {
                showOwnedCollection()
                open(Page.Songs(index = 0))
            }
            MediaLibraryAction.OpenAudiobooks -> open(Page.Audiobooks(index = 0))
            MediaLibraryAction.OpenPlaylists -> {
                showOwnedCollection()
                open(Page.Playlists(index = 0))
            }
            MediaLibraryAction.Refresh -> if (!phoneLibrary.loading) phoneLibrary.refresh(userRequested = true)
            MediaLibraryAction.Disconnect -> disconnectMediaLibrary()
            is MediaLibraryAction.Note -> notice = action.text
            MediaLibraryAction.Nothing -> {}
        }
    }

    private fun connectMediaLibrary() {
        task {
            val granted = phoneLibrary.requestAccess()
            if (!granted) {
                notice = "Allow Music and audio for 1Pod in Settings to play your phone's music."
                return@task
            }
            updateSettings { it.copy(mediaLibrary = true) }
            attempt { store.saveSettings(navigation.settings) }
            phoneLibrary.start(userRequested = true)
        }
    }

    private fun disconnectMediaLibrary() {
        pendingMediaSettings = false
        updateSettings { it.copy(mediaLibrary = false) }
        attempt { store.saveSettings(navigation.settings) }
        phoneLibrary.disconnect()
        indexed = null
        searchLibrary()
        stopMediaLibraryPlayback()
        setPage(Page.MediaLibrary(index = 0))
        notice = "Phone music disconnected."
    }

    private fun stopMediaLibraryPlayback() {
        val matches: (TrackID) -> Boolean = { it.isFromPhoneLibrary }
        if (queue?.any { matches(it.id) } == true) queue = null
        val playingMatches = playback.track?.let { matches(it.id) } ?: false
        val selectedMatches = navigation.selectedTrackID?.let(matches) ?: false
        if (!playingMatches && !selectedMatches) return
        if (playingMatches) {
            recordBookProgress(force = true)
            playback.pause()
            val first = tracks.firstOrNull { !matches(it.id) }
            val url = first?.let { fileURL(it) }
            if (first != null && url != null) {
                attempt { playback.restore(PlaybackCheckpoint(first.collection, first.id, 0.0, wasPlaying = false), first, url) }
            } else {
                playback.clear()
                engine.unload()
            }
        }
        if (selectedMatches) navigation = navigation.copy(selectedTrackID = tracks.firstOrNull { !matches(it.id) }?.id)
        persistPlayback()
        publishNowPlaying()
    }

    internal fun showOwnedCollection() {
        if (navigation.collection != CollectionKind.owned) {
            navigation = navigation.copy(collection = CollectionKind.owned)
            attempt { store.saveCollection(CollectionKind.owned) }
            queue = null
            searchLibrary()
        }
        if (navigation.selectedTrackID == null) navigation = navigation.copy(selectedTrackID = tracks.firstOrNull()?.id)
    }

    private fun mediaLibraryUpdated(scan: MediaLibraryScan, userRequested: Boolean) {
        indexed = null
        searchLibrary()
        if (!navigation.settings.mediaLibrary) return
        if (userRequested) {
            notice = mediaLibraryNotice(scan)
            if ((scan.tracks.isNotEmpty() || scan.audiobooks.isNotEmpty()) && navigation.collection != CollectionKind.owned) {
                navigation = navigation.copy(collection = CollectionKind.owned)
                attempt { store.saveCollection(CollectionKind.owned) }
                queue = null
                navigation = navigation.copy(selectedTrackID = tracks.firstOrNull()?.id ?: audiobookTracks.firstOrNull()?.id)
            }
        }
        if (navigation.collection == CollectionKind.owned && navigation.selectedTrackID == null) {
            navigation = navigation.copy(selectedTrackID = tracks.firstOrNull()?.id)
        }
        bringBackQueue()
        followMovedMediaLibraryTracks()
        val playing = playback.track
        if (playing != null && playing.id.isFromPhoneLibrary && phoneLibrary.track(playing.id) == null) stopMediaLibraryPlayback()
        val page = navigation.page
        if (page is Page.MediaLibrary) {
            val count = mediaLibraryEntries().size
            if (page.index >= count) setPage(Page.MediaLibrary(index = max(0, count - 1)))
        }
        prefetchCovers()
        publishNowPlaying()
        refreshPlayback()
    }

    /**
     * A song of the phone's library keeps its media store id, but its track id changes between
     * `phone-` and `phone-book-` when the phone starts or stops calling it a book. The song playing
     * goes on, and the display, the list it plays from and the place kept follow it by that id.
     */
    private fun followMovedMediaLibraryTracks() {
        fun moved(id: TrackID): Track? {
            if (!id.isFromPhoneLibrary || phoneLibrary.track(id) != null) return null
            val pid = mediaLibraryPersistentID(id) ?: return null
            return phoneLibrary.track(forPersistentID = pid)?.takeIf { it.id != id }
        }
        fun follow(list: List<Track>?): List<Track>? = list?.map { moved(it.id) ?: it }
        queue = follow(queue)
        queueSource = follow(queueSource)
        navigation.selectedTrackID?.let { selected -> moved(selected)?.let { navigation = navigation.copy(selectedTrackID = it.id) } }
        val playing = playback.track ?: return
        val now = moved(playing.id) ?: return
        val place = playback.listIndex
        playback.syncExternalTrack(now, now.collection)
        playback.moved(place)
        persistPlayback()
    }

    private fun handleMediaLibraryForeground() {
        phoneLibrary.refreshAuthorization()
        if (pendingMediaSettings && phoneLibrary.isAuthorized) {
            pendingMediaSettings = false
            updateSettings { it.copy(mediaLibrary = true) }
            attempt { store.saveSettings(navigation.settings) }
            phoneLibrary.start(userRequested = true)
            return
        }
        if (navigation.settings.mediaLibrary) {
            if (phoneLibrary.isAuthorized) {
                if (!phoneLibrary.loaded && !phoneLibrary.loading) phoneLibrary.start(userRequested = false)
            } else {
                phoneLibrary.disconnect()
                indexed = null
                searchLibrary()
                stopMediaLibraryPlayback()
            }
        }
    }

    // MARK: Music server

    private sealed interface ServerAction {
        data object Connect : ServerAction
        data object Search : ServerAction
        data class Open(val place: ServerPlace) : ServerAction
        data class Play(val song: ServerSong) : ServerAction
        data class Tune(val station: ServerStation) : ServerAction
        data object Keep : ServerAction
        data class OpenKept(val path: String) : ServerAction
        data object Reload : ServerAction
        data object Disconnect : ServerAction
        data object Nothing : ServerAction
    }

    /** The rows of a music server page, each with what the center does on it. */
    private fun serverEntries(place: ServerPlace): List<Entry<ServerAction>> {
        if (server.account == null) return listOf(Entry(LCDRow(title = "Connect to a music server", hint = "›"), ServerAction.Connect))
        val entries = mutableListOf<Entry<ServerAction>>()
        if (place.kind == ServerPlace.Kind.root) entries.add(Entry(LCDRow(title = "Search", hint = "›"), ServerAction.Search))
        if ((place.kind == ServerPlace.Kind.album || place.kind == ServerPlace.Kind.playlist) && server.songs(place).isNotEmpty()) {
            val paths = server.songs(place).map { serverLibraryPath(it) }
            if (!keepLine.contains(place.key) && countOnPhone(paths) >= paths.toSet().size) {
                entries.add(Entry(LCDRow(title = "On this phone", hint = "›"), ServerAction.OpenKept(paths[0])))
            } else {
                entries.add(Entry(LCDRow(title = if (keepLine.contains(place.key)) "Stop Download" else "Keep on this phone", hint = keepLine.hint(place.key) ?: "↓"), ServerAction.Keep))
            }
        }
        val found = server.entries(place)
        if (found != null) {
            val playing = playback.track?.id
            for (entry in found) {
                when (entry) {
                    is ServerEntry.Place -> {
                        val thumb: LCDRow.Thumb = if (entry.place.kind == ServerPlace.Kind.album) LCDRow.Thumb.Cover(CoverRef.Server(entry.cover)) else LCDRow.Thumb.None
                        entries.add(Entry(LCDRow(title = entry.place.title, hint = entry.hint, thumb = thumb), ServerAction.Open(entry.place)))
                    }
                    is ServerEntry.Song -> {
                        val here = serverTrackID(entry.song) == playing
                        entries.add(Entry(LCDRow(title = entry.song.title, hint = if (here) "▶" else clock(entry.song.seconds.toDouble())), ServerAction.Play(entry.song)))
                    }
                    is ServerEntry.Station -> {
                        val here = stationTrack(entry.station)?.id == playing
                        entries.add(Entry(LCDRow(title = entry.station.name, hint = if (here) "▶" else ""), ServerAction.Tune(entry.station)))
                    }
                }
            }
            if (found.isEmpty()) {
                entries.add(Entry(LCDRow(title = if (place.kind == ServerPlace.Kind.radio) "No stations on this server" else "Nothing here"), ServerAction.Nothing))
            }
            server.failed[place.key]?.let { entries.add(Entry(LCDRow(title = "$it Press to retry."), ServerAction.Reload)) }
        } else {
            val line = server.failed[place.key]?.let { "$it Press to retry." } ?: "Loading…"
            entries.add(Entry(LCDRow(title = line), ServerAction.Reload))
        }
        if (place.kind == ServerPlace.Kind.root) entries.add(Entry(LCDRow(title = "Sign Out", hint = server.host), ServerAction.Disconnect))
        return entries
    }

    /** What a search on the server found, as rows. */
    val serverSearchRows: List<LCDRow>
        get() = server.results.map {
            when (it) {
                is ServerEntry.Place -> LCDRow(title = it.place.title, hint = it.hint)
                is ServerEntry.Song -> LCDRow(title = it.song.title, hint = shownArtist(it.song.artist))
                is ServerEntry.Station -> LCDRow(title = it.station.name)
            }
        }

    private fun perform(action: ServerAction, place: ServerPlace) {
        when (action) {
            ServerAction.Connect -> showServerSetup = true
            ServerAction.Search -> open(Page.ServerSearch(index = 0))
            is ServerAction.Open -> {
                val next = action.place
                server.list(next, fresh = true)
                openWhenReady(Page.Server(next, index = 0)) { next.key !in server.loading }
            }
            is ServerAction.Play -> playServer(action.song, server.songs(place))
            is ServerAction.Tune -> {
                val stations = server.stations(place)
                stations.mapNotNullTo(serverStations) { stationTrack(it)?.id?.rawValue }
                tune(action.station, stations)
            }
            ServerAction.Keep -> keepOnPhone(place)
            is ServerAction.OpenKept -> openKept(action.path)
            ServerAction.Reload -> server.list(place, force = true)
            ServerAction.Disconnect -> {
                server.disconnect()
                // The line goes with the account. The album being kept stops, and what was kept stays.
                keepLine = keepLine.clear().first
                serverJob?.cancel()
                serverJob = null
                // A song or a station from the server that is still loaded is put away, so nothing
                // streams after signing out. What plays from anywhere else plays on.
                val loaded = playback.track?.id?.rawValue ?: ""
                val fromServer = serverTracks[loaded] != null || loaded in serverStations
                serverTracks = emptyMap()
                radioTracks = radioTracks - serverStations
                radioChoices.keys.removeAll(serverStations)
                serverStations.clear()
                tuning?.cancel()
                if (fromServer) putAwaySignedOutTrack()
                setPage(Page.Server(ServerPlace.root, index = 0))
            }
            ServerAction.Nothing -> {}
        }
    }

    /**
     * After signing out of a server, nothing from it plays on. Its song is put away with the list it
     * played from, and the player is left paused on the first song on the phone, or on nothing.
     */
    private fun putAwaySignedOutTrack() {
        playback.pause()
        queue = null
        queueSource = null
        val first = tracks.firstOrNull()
        val url = first?.let { fileURL(it) }
        if (first != null && url != null) {
            attempt { playback.restore(PlaybackCheckpoint(first.collection, first.id, 0.0, wasPlaying = false), first, url) }
        } else {
            playback.clear()
            engine.unload()
        }
        navigation = navigation.copy(selectedTrackID = tracks.firstOrNull()?.id)
        persistPlayback()
        publishNowPlaying()
    }

    /**
     * Plays a song from the server, and the rest of its album or playlist after it. They stream:
     * nothing is downloaded first, and nothing is kept.
     */
    private fun playServer(song: ServerSong, songs: List<ServerSong>) {
        val known = serverTracks.toMutableMap()
        val list = songs.mapNotNull { item ->
            val track = serverTrack(item) ?: return@mapNotNull null
            known[track.id.rawValue] = Pair(track, item)
            track
        }
        serverTracks = known
        val track = list.firstOrNull { serverTrackID(song) == it.id } ?: return
        streamFailure = null
        play(track, list)
    }

    /** Tunes to a station. Next and previous move along the list it is on. */
    internal fun tune(station: ServerStation, stations: List<ServerStation>) {
        val list = stations.mapNotNull { noted(it) }
        val wanted = stationTrack(station) ?: return
        val track = list.firstOrNull { it.id == wanted.id } ?: return
        tune(track, list, show = true)
    }

    /** A station as a track, known from now on by its id. */
    internal fun noted(station: ServerStation): Track? {
        val track = stationTrack(station) ?: return null
        radioTracks = radioTracks + (track.id.rawValue to Pair(track, station))
        return track
    }

    /** `show` opens Now Playing, as choosing a station does. Skipping leaves the screen as it is. */
    private fun tune(track: Track, list: List<Track>, show: Boolean) {
        fun start() {
            if (show) {
                play(track, list)
            } else {
                queueForNextPlay = list
                apply(TransportRequest.Play(track.id))
                publishNowPlaying()
            }
        }
        tuning?.cancel()
        val station = radioTracks[track.id.rawValue]?.second ?: return
        if (playback.track?.id == track.id && playback.engine.isPlaying && radioChoices[track.id.rawValue]?.isEmpty() == false) {
            start()
            return
        }
        streamFailure = null
        radioInspected.remove(track.id.rawValue)
        val direct = stationAddresses(station.address)
        val first = direct.firstOrNull()
        if (first == null) {
            notice = "${station.name} has no address 1Pod can play."
            return
        }
        if (!isStationList(first)) {
            radioChoices[track.id.rawValue] = direct
            start()
            return
        }
        // The address is a list that names the stream. It is read before anything plays.
        notice = "Tuning to ${station.name}…"
        val ticket = newStart()
        tuning = task {
            var choices = emptyList<String>()
            for (url in direct) {
                if (choices.isNotEmpty()) break
                choices = server.addresses(inListAt = url)
            }
            // Something else was started meanwhile, or the listener signed out: this station is let go.
            if (startTicket != ticket || radioTracks[track.id.rawValue] == null) return@task
            notice = ""
            radioInspected.add(track.id.rawValue)
            // Where the list could not be read, the player is given it as it is.
            radioChoices[track.id.rawValue] = choices.ifEmpty { direct }
            start()
        }
    }

    /**
     * A station's address did not play. The next one is tried, then whether its answer is a list
     * under another name, and then it is given up on and said so.
     */
    private fun radioFailed(track: Track) {
        if (streamFailure == track.id) return
        stayAwake()
        val key = track.id.rawValue
        // It was playing and the connection was lost: the same address again, unless that just happened.
        val again = radioChoices[key]?.firstOrNull()
        if (elapsed > 3 && again != null && System.currentTimeMillis() - lastReconnect > 10_000) {
            lastReconnect = System.currentTimeMillis()
            elapsed = 0.0
            attempt { engine.load(again) }
            attempt { playback.play(track, again, track.collection) }
            return
        }
        val left = (radioChoices[key] ?: emptyList()).toMutableList()
        val failed = if (left.isEmpty()) null else left.removeAt(0)
        fun turn(choices: List<String>) {
            radioChoices[key] = choices
            val url = choices.firstOrNull() ?: return
            attempt { engine.load(url) }
            attempt { playback.play(track, url, track.collection) }
        }
        if (left.isNotEmpty()) {
            turn(left)
            return
        }
        streamFailure = track.id
        val station = radioTracks[key]?.second
        tuning?.cancel()
        tuning = task {
            if (failed != null && radioInspected.add(key)) {
                val more = server.addresses(inListAt = failed)
                if (playback.track?.id != track.id) return@task
                if (more.isNotEmpty()) {
                    streamFailure = null
                    turn(more)
                    return@task
                }
            }
            if (playback.track?.id != track.id) return@task
            playback.pause()
            refreshPlayback()
            notice = if (station?.isPlain == true) {
                "${track.title} is only offered without encryption, which 1Pod does not play."
            } else {
                "Could not play ${track.title}."
            }
        }
    }

    /** Moves to the next or previous station on the list that is playing. */
    private fun tune(delta: Int) {
        val list = playingList.filter { it.id.isRadio }
        if (list.isEmpty()) return
        val current = list.indexOfFirst { it.id == playback.track?.id }.takeIf { it >= 0 } ?: 0
        val next = ((current + delta) % list.size + list.size) % list.size
        tune(list[next], list, show = false)
    }

    /**
     * Copies an album or playlist from the server into the library, so it plays with the radios
     * off. One picked while another is being kept waits its turn, and one picked again is stopped.
     */
    private fun keepOnPhone(place: ServerPlace) {
        val songs = server.songs(place)
        if (songs.isEmpty() || !canAddToLibrary()) return
        val (line, joined) = keepLine.add(place.key, songs)
        keepLine = line
        when (joined) {
            is DownloadLine.Joined.Started -> keep(joined.entry)
            DownloadLine.Joined.Waiting -> notice = "${place.title} is in line to be kept."
            is DownloadLine.Joined.Already -> {
                // What was kept by then stays.
                val (rest, left) = keepLine.leave(place.key)
                keepLine = rest
                if (left.stopped != null) serverJob?.cancel()
                left.started.forEach { keep(it) }
            }
        }
    }

    /**
     * Keeps one album or playlist, then starts the next in line. Signing out stops it after the
     * song it is on, and what was kept by then stays.
     */
    private fun keep(entry: DownloadLine.Entry<List<ServerSong>>) {
        val songs = entry.job
        serverJob = task {
            val scratch = newScratchFolder(within = importScratch)
            try {
                val results = mutableListOf<ImportItemResult>()
                val coverFor = HashMap<String, EmbeddedArtwork?>()
                for ((index, song) in songs.withIndex()) {
                    if (!isActive) break
                    keepLine = keepLine.count(entry.ticket, done = index + 1, of = songs.size)
                    val path = serverLibraryPath(song)
                    val known = attempt { store.imported(path, song.byteLength, 0) }
                    if (known != null) {
                        results.add(ImportItemResult.Duplicate(known))
                        continue
                    }
                    val file = tryOrNull { server.download(song, scratch) }
                    if (file == null) {
                        results.add(ImportItemResult.Failed(song.title, ImportFailureReason.unreadable))
                        continue
                    }
                    // The file's own tags come first. Where it has none, the server's catalog fills in.
                    var staged = offMain { stage(file, scratch, take = true) }
                    val ready = staged.getOrNull()
                    if (ready != null) {
                        val catalog = serverTags(song)
                        var tags = ready.tags.copy(
                            title = ready.tags.title ?: catalog.title,
                            artist = ready.tags.artist ?: catalog.artist,
                            album = ready.tags.album ?: catalog.album,
                            albumArtist = ready.tags.albumArtist ?: catalog.albumArtist,
                            trackNumber = ready.tags.trackNumber ?: catalog.trackNumber,
                            disc = ready.tags.disc ?: catalog.disc,
                        )
                        val cover = song.cover
                        if (tags.artwork == null && cover != null) {
                            if (!coverFor.containsKey(cover)) {
                                val bytes = server.coverBytes(cover)
                                val art = bytes?.let { EmbeddedArtwork.of("", it) }
                                if (art != null) coverFor[cover] = offMain { shrunkCover(art) }
                            }
                            tags = tags.copy(artwork = coverFor[cover])
                        }
                        staged = Result.success(ready.copy(tags = tags))
                    }
                    staged.fold(
                        onSuccess = { kept ->
                            val source = ImportSource(path, 0, kept.copy, staged = true, tags = kept.tags)
                            val report = attempt { store.import(listOf(source)) } ?: ImportReport(listOf(ImportItemResult.Failed(song.title, ImportFailureReason.unreadable)))
                            kept.copy.delete()
                            results += report.results
                        },
                        onFailure = { error ->
                            file.delete()
                            results.add(stagingFailure(song.title, error))
                        },
                    )
                }
                owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                if (!isActive) return@task
                notice = importNotice(ImportReport(results))
            } finally {
                scratch.deleteRecursively()
                if (isActive) {
                    serverJob = null
                    val (line, next) = keepLine.finish(entry.ticket)
                    keepLine = line
                    next.forEach { keep(it) }
                } else {
                    // Signing out stopped it, or a press on Stop Download. What was kept by then stays.
                    owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                }
            }
        }
    }

    // MARK: Nextcloud

    private sealed interface CloudAction {
        data object Connect : CloudAction
        data class AddFolder(val path: String) : CloudAction
        data class Open(val item: CloudItem) : CloudAction
        data class Play(val item: CloudItem) : CloudAction
        data class Reload(val path: String) : CloudAction
        data object Disconnect : CloudAction
        data object Nothing : CloudAction
    }

    /** The rows of a Nextcloud folder, each with what the center does on it. */
    private fun cloudEntries(path: String): List<Entry<CloudAction>> {
        if (cloud.account == null) return listOf(Entry(LCDRow(title = "Connect to Nextcloud", hint = "›"), CloudAction.Connect))
        val entries = mutableListOf<Entry<CloudAction>>()
        if (path.isNotEmpty()) entries.add(Entry(LCDRow(title = if (folderLine.contains(path)) "Stop Download" else "Add this folder", hint = folderLine.hint(path) ?: "↓"), CloudAction.AddFolder(path)))
        val items = cloud.listings[path]
        if (items != null) {
            for (item in items) {
                if (item.isFolder) {
                    entries.add(Entry(LCDRow(title = item.name, hint = "›"), CloudAction.Open(item)))
                } else {
                    val megabytes = item.byteLength?.let { String.format(Locale.ROOT, "%.0f MB", max(1.0, it.toDouble() / 1_048_576)) } ?: ""
                    entries.add(Entry(LCDRow(title = item.name, hint = if (cloud.isLocal(item)) "▶" else megabytes), CloudAction.Play(item)))
                }
            }
            if (items.isEmpty()) entries.add(Entry(LCDRow(title = "No folders or audio here"), CloudAction.Nothing))
        } else {
            val line = if (path in cloud.failed) "Could not load. Press to retry." else "Loading…"
            entries.add(Entry(LCDRow(title = line), CloudAction.Reload(path)))
        }
        if (path.isEmpty()) entries.add(Entry(LCDRow(title = "Sign Out", hint = cloud.host), CloudAction.Disconnect))
        return entries
    }

    private fun perform(action: CloudAction, path: String) {
        when (action) {
            CloudAction.Connect -> showCloudSetup = true
            is CloudAction.AddFolder -> addCloudFolder(action.path)
            is CloudAction.Open -> {
                val item = action.item
                cloud.list(item.path, fresh = true)
                openWhenReady(Page.Cloud(item.path, index = 0)) { item.path !in cloud.loading }
            }
            is CloudAction.Play -> playCloud(action.item, (cloud.listings[path] ?: emptyList()).filter { !it.isFolder })
            is CloudAction.Reload -> cloud.list(action.path, force = true)
            CloudAction.Disconnect -> {
                cloud.disconnect()
                // The line goes with the account. The folder being added stops, and what was added stays.
                folderLine = folderLine.clear().first
                cloudJob?.cancel()
                cloudJob = null
                pendingStart?.cancel()
                pendingStart = null
                pendingCloudPath = null
                // A file from Nextcloud that is still loaded is put away, as a song from the music
                // server is: its copy on the phone went with the account.
                val fromCloud = playback.track?.let { cloudTracks[it.id.rawValue] != null } ?: false
                cloudTracks = emptyMap()
                cloudSiblings = emptyList()
                if (fromCloud) putAwaySignedOutTrack()
                setPage(Page.Cloud("", index = 0))
            }
            CloudAction.Nothing -> {}
        }
    }

    /** A file on the server as a track. Its tags are read once it is on the phone. */
    private fun cloudTrack(item: CloudItem, file: File): Track? {
        val id = TrackID.of("cloud-" + cloud.stableName(item.path)) ?: return null
        cloudTracks[id.rawValue]?.let { if (it.second == item) return it.first }
        val described = describeTrack(item.path, readTags(file))
        val track = Track(
            id = id,
            collection = CollectionKind.owned,
            relativePath = item.path,
            byteLength = item.byteLength ?: 0,
            modifiedAtMillis = item.modifiedAtMillis,
            title = described.title,
            artist = described.artist,
            album = described.album,
            albumArtist = described.albumArtist,
            disc = described.disc,
            trackNumber = described.trackNumber,
            format = item.format ?: AudioFormat.mp3,
            folder = described.folder,
            available = true,
            genre = described.genre,
            compilation = described.compilation,
        )
        cloudTracks = cloudTracks + (id.rawValue to Pair(track, item))
        return track
    }

    /** Fetches a file and plays it. It is not kept in the library: "Add this folder" does that. */
    private fun playCloud(item: CloudItem, siblings: List<CloudItem>) {
        notice = if (cloud.isLocal(item)) "" else "Fetching ${item.name}"
        cloudSiblings = siblings
        val ticket = newStart()
        pendingCloudPath = item.path
        pendingStart = task {
            val file = tryOrNull { cloud.file(item) }
            // Something else was started while it came, or the listener signed out: it does not
            // take over. It stays fetched, for when it is chosen again.
            if (startTicket != ticket || cloud.account == null) return@task
            pendingStart = null
            pendingCloudPath = null
            val track = file?.let { cloudTrack(item, it) }
            if (file == null || track == null) {
                notice = "Could not fetch ${item.name}."
                return@task
            }
            // Whatever else in the folder is already on the phone plays on from here, in order.
            val ready = siblings.mapNotNull { sibling ->
                if (sibling.path == item.path) track else if (cloud.isLocal(sibling)) cloudTrack(sibling, cloud.local(sibling)) else null
            }
            play(track, ready)
            fetchNextCloudFile(item)
            // A song with no picture of its own shows the one lying beside it on the server. One
            // kept from before shows at once; when the server's has changed since, it takes its place.
            if (embeddedArt(file) == null) {
                val shown = cloud.knownFolderCover(item)
                val cover = cloud.folderCover(item, within = "")
                if (cover != null) {
                    val changed = shown != null && shown != cover
                    for (fetched in cloudTracks.values) {
                        if (cloud.knownFolderCover(fetched.second) != cover) continue
                        if (changed) lookup.refresh(fetched.first.id) else lookup.found(fetched.first.id)
                    }
                    publishNowPlaying()
                }
            }
        }
    }

    /** Brings in the file after the one playing, so the folder plays through without a gap in the menu. */
    private fun fetchNextCloudFile(item: CloudItem) {
        val index = cloudSiblings.indexOfFirst { it.path == item.path }
        if (index < 0 || index + 1 !in cloudSiblings.indices) return
        val next = cloudSiblings[index + 1]
        task {
            val file = tryOrNull { cloud.file(next) } ?: return@task
            val track = cloudTrack(next, file) ?: return@task
            val list = queue?.toMutableList() ?: return@task
            if (list.any { it.relativePath == item.path } && list.none { it.id == track.id }) {
                val at = (list.indexOfFirst { it.relativePath == item.path }.takeIf { it >= 0 } ?: (list.size - 1)) + 1
                list.add(min(at, list.size), track)
                queue = list
            }
        }
    }

    /**
     * Copies every audio file in a server folder, and the folders inside it, into the library.
     * One picked while another is being added waits its turn, and one picked again is stopped.
     */
    private fun addCloudFolder(path: String) {
        if (!canAddToLibrary()) return
        val name = path.substringAfterLast('/')
        val (line, joined) = folderLine.add(path, navigation.page)
        folderLine = line
        when (joined) {
            is DownloadLine.Joined.Started -> addFolder(joined.entry)
            DownloadLine.Joined.Waiting -> notice = "$name is in line to be added."
            is DownloadLine.Joined.Already -> {
                val (rest, left) = folderLine.leave(path)
                folderLine = rest
                if (left.stopped != null) cloudJob?.cancel()
                left.started.forEach { addFolder(it) }
            }
        }
    }

    /**
     * Adds one folder, then starts the next in line. Signing out stops it after the file it is
     * on, and what was added by then stays.
     */
    private fun addFolder(entry: DownloadLine.Entry<Page>) {
        val path = entry.key
        cloudJob = task {
            val scratch = newScratchFolder(within = importScratch)
            try {
                val found = cloud.everything(under = path)
                val files = found.files
                if (!isActive) return@task
                if (files.isEmpty()) {
                    notice = if (found.missed > 0) "Could not reach ${cloud.host}." else "No audio files in that folder."
                    return@task
                }
                // Paths are kept from the chosen folder down, so albums stay in their folders.
                val parent = if ('/' in path) path.substringBeforeLast('/') else ""
                val results = mutableListOf<ImportItemResult>()
                for ((index, item) in files.withIndex()) {
                    if (!isActive) break
                    folderLine = folderLine.count(entry.ticket, done = index + 1, of = files.size)
                    // A file fetched for this alone is moved into the library. One the player has, or
                    // is fetching to play, is copied, off the main thread, so it can go on playing.
                    var keep = cloud.isLocal(item) || cloud.isFetching(item)
                    val file = tryOrNull { cloud.file(item) }
                    if (file == null) {
                        results.add(ImportItemResult.Failed(item.name, ImportFailureReason.unreadable))
                        continue
                    }
                    if (!isActive) break
                    keep = keep || playerWants(item)
                    val relative = if (parent.isEmpty()) item.path else item.path.drop(parent.length + 1)
                    val staged = offMain { stage(file, scratch, take = !keep) }
                    val ready = staged.getOrNull()
                    if (ready == null) {
                        results.add(stagingFailure(item.name, staged.exceptionOrNull() ?: IOException("Could not read ${item.name}.")))
                    } else {
                        var tags = ready.tags
                        // A song with no picture of its own takes the one lying beside it on the server.
                        if (tags.artwork == null) tags = tags.copy(artwork = cloud.folderCover(item, within = path))
                        var copy = ready.copy
                        // Chosen to play while it was being read: it is copied after all.
                        if (!keep && playerWants(item)) {
                            keep = true
                            val copied = offMain { runCatching { stageCopy(file, scratch) } }.getOrNull()
                            if (copied == null) {
                                results.add(ImportItemResult.Failed(item.name, ImportFailureReason.unreadable))
                                continue
                            }
                            copy = copied
                        }
                        val source = ImportSource(relative, item.modifiedAtMillis, copy, staged = true, tags = tags)
                        val report = attempt { store.import(listOf(source)) } ?: ImportReport(listOf(ImportItemResult.Failed(item.name, ImportFailureReason.unreadable)))
                        if (keep) copy.delete()
                        results += report.results
                    }
                    if (!keep) cloud.forget(item)
                }
                owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                if (!isActive) return@task
                val report = ImportReport(results)
                notice = importNotice(report) +
                    (if (found.missed > 0) " · ${found.missed} ${if (found.missed == 1) "folder" else "folders"} could not be read" else "") +
                    (if (found.more) " · There is more. Add the folders inside it one by one." else "")
                // Songs opens when the listener is still where the folder was picked, as after a
                // picker import. Anywhere else they are left to what they are doing.
                if (navigation.page.screen == entry.job.screen) showImported(report)
            } finally {
                scratch.deleteRecursively()
                if (isActive) {
                    cloudJob = null
                    val (line, next) = folderLine.finish(entry.ticket)
                    folderLine = line
                    next.forEach { addFolder(it) }
                } else {
                    // Signing out stopped it, or a press on Stop Download. What was added by then stays.
                    owned = labelled(attempt { store.ownedTracks() } ?: owned, podcasts)
                }
            }
        }
    }

    /**
     * Whether the player has a Nextcloud file, in what it plays or fetches next, or is fetching it
     * to be played.
     */
    private fun playerWants(item: CloudItem): Boolean =
        pendingCloudPath == item.path || cloudTracks.values.any { it.second.path == item.path }

    private fun embeddedArt(file: File): EmbeddedArtwork? = readTags(file).artwork

    /** The center dome going down. The press itself is sent when the finger lifts. */
    fun centerDown() {
        if (navigation.settings.haptics) haptics.press()
    }

    private fun feel(feedback: FeedbackEvent, command: NavCommand, moved: Boolean) {
        val turnedWheel = command is NavCommand.Wheel
        for (output in sensoryOutputs(feedback.haptic, feedback.click)) {
            when (output) {
                SensoryOutput.selectionTick -> if (turnedWheel) haptics.tick() else haptics.button()
                SensoryOutput.centerImpact -> haptics.release()
                SensoryOutput.click -> haptics.click()
            }
        }
        // Turning past the end of a list changes nothing, and the wheel says so.
        if (turnedWheel && !moved && feedback.haptic == null && navigation.settings.haptics) haptics.bump()
    }

    private fun feel(feedback: ExtraFeedback) {
        if (feedback == ExtraFeedback.none) return
        if (navigation.settings.haptics) {
            when (feedback) {
                ExtraFeedback.tick -> haptics.tick()
                ExtraFeedback.press -> haptics.button()
                ExtraFeedback.bump -> haptics.bump()
                ExtraFeedback.shutter -> haptics.shutter()
                ExtraFeedback.none -> {}
            }
        }
        if (navigation.settings.clicks) haptics.click()
    }

    /** Seek mode lets go by itself a few seconds after the wheel stops. */
    private fun leaveSeekWhenIdle() {
        seekIdle?.cancel()
        if ((navigation.page as? Page.NowPlaying)?.seekMode != true) return
        seekIdle = task {
            delay(4000)
            if ((navigation.page as? Page.NowPlaying)?.seekMode == true) setPage(Page.NowPlaying(seekMode = false))
        }
    }

    internal fun refreshPlayback() {
        val track = playback.track
        val from = when {
            track?.id?.isRadio == true -> "RADIO"
            track != null && streams[track.id.rawValue] != null -> "STREAM"
            track?.id?.isFromServer == true -> "SERVER"
            track?.isAudiobook == true -> "BOOK"
            track?.id?.isFromPhoneLibrary == true -> "PHONE"
            else -> "LOCAL"
        }
        if (from != source) source = from
        followSleep(playback.engine.isPlaying, went = isPlaying, position = playback.engine.position)
        val playing = playback.engine.isPlaying
        val position = playback.engine.position
        val length = if (playback.engine.duration > 0) playback.engine.duration else expectedDuration()
        if (playing != isPlaying) {
            isPlaying = playing
            publishNowPlaying()
        }
        if (abs(position - elapsed) > 0.05) elapsed = position
        if (abs(length - duration) > 0.01) duration = length
        if (playing && (track?.isAudiobook == true || track?.let { podcasts.holds(it.id) } == true)) recordBookProgress()
        if (playing && System.currentTimeMillis() - lastCheckpointSave > 15_000) {
            lastCheckpointSave = System.currentTimeMillis()
            playback.remember()
            attempt { store.saveCheckpoint(playback.checkpoint) }
        }
        // The lock screen moves its playhead by itself. Where that is no longer where the sound is,
        // or a length has become known, it is told again.
        val told = track ?: currentTrack
        if (told != null && gate.isStale(info(told), uptime())) publishNowPlaying()
        // A stream or library item that could not be opened says so, once, instead of sitting at 0:00.
        if (engine.failed && track != null && track.id.isRadio) radioFailed(track)
        if (engine.failed && track != null && track.id.isFromServer && streamFailure != track.id) {
            streamFailure = track.id
            val place = if (streams[track.id.rawValue] != null) "the Internet Archive" else server.host.ifEmpty { "the server" }
            notice = "Could not play ${track.title} from $place."
        }
        if (engine.failed && track != null && track.id.isFromPhoneLibrary && streamFailure != track.id) {
            streamFailure = track.id
            notice = "Could not play ${track.title} from Phone music."
        }
        // Nor does a file of a kind this phone has no decoder for sit there without a word.
        if (engine.failed && track != null && engine.loadedURL?.startsWith("file:") == true && streamFailure != track.id) {
            streamFailure = track.id
            notice = "Could not play ${track.title}."
        }
    }

    /**
     * How long the loaded track plays, before the player has found out for itself. Read from the
     * file's header, the phone's music library, or the server's catalog, so Now Playing has it when
     * it slides in.
     */
    private fun expectedDuration(): Double {
        val track = playback.track ?: currentTrack ?: return 0.0
        if (track.id.isRadio) return 0.0
        expected?.let { if (it.first == track.id) return it.second }
        val seconds = expectedDuration(track)
        expected = Pair(track.id, seconds)
        return seconds
    }

    /** Cached track length for audiobook detail rows and Now Playing pre-population. */
    internal fun expectedDuration(track: Track): Double {
        if (track.id.isRadio) return 0.0
        durationCache[track.id]?.let { return it }
        var seconds = 0.0
        val streamed = serverTracks[track.id.rawValue]
        if (track.id.isFromPhoneLibrary) {
            seconds = phoneLibrary.duration(track.id)
        } else if (streamed != null) {
            seconds = streamed.second.seconds.toDouble()
        } else if (streams[track.id.rawValue] != null) {
            seconds = streams[track.id.rawValue]?.seconds?.toDouble() ?: 0.0
        } else {
            fileURL(track)?.let { localFile(it) }?.let { seconds = audioDuration(it) ?: 0.0 }
        }
        if (seconds > 0) durationCache[track.id] = seconds
        return seconds
    }

    private fun readBattery(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        battery = if (level < 0 || scale <= 0) 1.0 else level.toDouble() / scale
    }

    /** The system brightness setting, put on the slider's scale from 0 to 1. */
    private fun readBrightness(): Double = try {
        sliderBrightness(Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255.0)
    } catch (_: Exception) {
        1.0
    }

    /**
     * Picked files or a picked folder, from the Storage Access Framework: document addresses from
     * the file picker, or one tree address from the folder picker.
     */
    fun importPicked(result: Result<List<Uri>>, asAudiobook: Boolean = false) {
        importAsAudiobook = false
        if (!canAddToLibrary()) return
        val uris = result.getOrElse {
            notice = "Could not read this selection."
            return
        }
        if (importJob != null) {
            notice = "Still adding the last selection. Pick again when it is done."
            return
        }
        importsWaiting.add(Selection(uris, asAudiobook = asAudiobook))
        importNext()
    }

    /** Files opened with 1Pod from another app, or shared to it. */
    internal fun importSoon(uris: List<Uri>) {
        if (uris.isEmpty() || !canAddToLibrary()) return
        openedFiles = openedFiles + uris
        openedSoon?.cancel()
        openedSoon = task {
            delay(300)
            importsWaiting.add(Selection(openedFiles, opened = true))
            openedFiles = emptyList()
            importNext()
        }
    }

    private fun importNext() {
        if (importJob != null) return
        val next = importsWaiting.removeFirstOrNull() ?: return
        importJob = task {
            try {
                runImport(next)
            } finally {
                importJob = null
            }
            importNext()
        }
    }

    /**
     * Brings a selection into the library one file at a time. Each file is copied once, off the
     * main thread, and the copy is then moved into place, so the player stays in use meanwhile and
     * a file that is here already is not copied at all. Lists come after the songs: podcasts are
     * subscribed to, and a playlist finds its songs in the library.
     */
    private suspend fun runImport(selection: Selection) {
        val uris = selection.uris
        val asAudiobook = selection.asAudiobook
        // Its own, so a Keep or a folder add running alongside keeps its copies when this one is done.
        val scratch = newScratchFolder(within = importScratch)
        val cameFrom = navigation.page
        val results = mutableListOf<ImportItemResult>()
        var total = uris.size
        var done = 0
        var covers = 0
        val playlistsRead = mutableListOf<Pair<String, List<String>>>()
        var shows: List<PodcastShow>? = null
        importing = ImportProgress(0, total)
        for (uri in uris) {
            val picked = offMain { PickedDocuments.read(app, uri, scratch) }
            if (picked == null || picked.refused) {
                results.add(ImportItemResult.Failed(picked?.name ?: (uri.lastPathSegment ?: "File"), ImportFailureReason.unreadable))
                if (picked?.refused == true) attempt { store.markNeedsReconnect(picked.displayPath) }
                done += 1
                continue
            }
            for (list in picked.lists) {
                val data = offMain { attempt { PickedDocuments.bytes(app, list.uri) } }
                if (data == null) {
                    if (!picked.isFolder) results.add(ImportItemResult.Failed(list.name, ImportFailureReason.unreadable))
                } else if (isPlaylistFile(pathExtension(list.name))) {
                    if (!asAudiobook) playlistsRead.add(list.name.substringBeforeLast('.') to parsePlaylistFile(data))
                } else {
                    shows = (shows ?: emptyList()) + parseShowList(data)
                }
            }
            if (!picked.isFolder && picked.files.isEmpty()) {
                done += 1
                continue
            }
            if (picked.isFolder && !selection.opened) {
                // The folder stays linked: its tree address is its bookmark, with the read permission kept.
                attempt { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                attempt { store.linkFolder(picked.displayPath, uri.toString().toByteArray(Charsets.UTF_8)) }
            }
            total += picked.files.size - 1
            for (file in picked.files) {
                done += 1
                importing = ImportProgress(done, total)
                val name = file.name
                val folder: File? = if (picked.isFolder) picked.root else null
                val relativePath = if (asAudiobook) audiobookRelativePath(file.relativePath) else file.relativePath
                val known = attempt { store.imported(relativePath, file.byteLength, file.modifiedAtMillis) }
                if (known != null) {
                    results.add(ImportItemResult.Duplicate(known))
                    // Here already, but with no cover: picking its folder again is a way to give it the one lying beside it.
                    if (folder != null && attempt { store.hasArtwork(known) } != true) {
                        val found = offMain { folderArtwork(file.file, folder)?.let { shrunkCover(it) } }
                        if (found != null) {
                            attempt { store.settleArtwork(found, known) }
                            lookup.found(known)
                            covers += 1
                        }
                    }
                    continue
                }
                val staged = offMain {
                    runCatching { PickedDocuments.copy(app, file.uri, file.file) }.fold(
                        onSuccess = { stage(file.file, scratch, take = true, pickedFolder = folder) },
                        onFailure = { Result.failure(it) },
                    )
                }
                staged.fold(
                    onSuccess = { ready ->
                        val source = ImportSource(relativePath, file.modifiedAtMillis, ready.copy, staged = true, tags = ready.tags)
                        val report = attempt { store.import(listOf(source)) } ?: ImportReport(listOf(ImportItemResult.Failed(name, ImportFailureReason.unreadable)))
                        // Taken by the library when it was added. Still here when it was not.
                        ready.copy.delete()
                        results += report.results
                    },
                    onFailure = { error ->
                        file.file.delete()
                        results.add(stagingFailure(name, error))
                    },
                )
            }
        }
        scratch.deleteRecursively()
        importing = null
        val report = ImportReport(results)
        reloadOwned()
        val made = addPlaylists(playlistsRead)
        val songs = if (results.isEmpty() && (made.isNotEmpty() || shows != null)) {
            made
        } else {
            importSummary(report) + (if (covers > 0) " · $covers ${if (covers == 1) "cover" else "covers"} found" else "") + if (made.isEmpty()) "" else " · $made"
        }
        // Songs that came in as well are shown below.
        shows?.let { subscribed(it, after = songs, stay = results.isNotEmpty()) } ?: run { notice = songs }
        prefetchCovers()
        // Open the matching section when the listener is still where the import began. Anywhere
        // else they are left to what they are doing.
        if (results.isEmpty() || navigation.page.screen != cameFrom.screen) return
        // One song opened from another app was opened to be heard.
        val single = if (selection.opened && results.size == 1) report.added.firstOrNull() ?: report.duplicates.firstOrNull() else null
        val track = single?.let { id -> owned.firstOrNull { it.id == id } }
        if (track != null && !track.isAudiobook) {
            showOwnedCollection()
            play(track, listOf(track))
        } else {
            showImported(report, asAudiobook)
        }
    }

    /**
     * Makes playlists of the lists found in M3U files, of the songs on the phone. One that was
     * brought in before and has not changed is not made again. Says what was made.
     */
    private fun addPlaylists(found: List<Pair<String, List<String>>>): String {
        if (found.isEmpty()) return ""
        val songs = owned.filter { !podcasts.holds(it.id) && !it.isAudiobook }
        val made = mutableListOf<String>()
        var empty = 0
        for ((name, paths) in found) {
            val ids = playlistSongs(paths, songs)
            if (ids.isEmpty()) {
                empty += 1
                continue
            }
            if (playlists.lists.any { it.name == name && it.trackIDs == ids }) continue
            val (with, list) = playlists.create(named = name)
            playlists = with.add(ids, list.id)
            made.add(name)
        }
        if (made.isNotEmpty()) savePlaylists()
        return when {
            made.size == 1 -> "Playlist ${made[0]} added"
            made.size > 1 -> "${made.size} playlists added"
            empty > 0 -> "None of that playlist’s songs are on this phone"
            else -> "That playlist is here already"
        }
    }

    /**
     * Opens the section that shows what an import brought in: Audiobooks when it was all books,
     * which Songs leaves out, and Songs otherwise.
     */
    private fun showImported(report: ImportReport, asAudiobook: Boolean = false) {
        val addedTracks = report.added.mapNotNull { id -> owned.firstOrNull { it.id == id } }
        val addedAudiobooks = asAudiobook || (addedTracks.isNotEmpty() && addedTracks.all { it.isAudiobook })
        if (addedAudiobooks && report.added.isNotEmpty()) {
            showOwnedCollection()
            if (navigation.page is Page.Audiobooks) {
                setPage(Page.Audiobooks(index = 0))
            } else {
                forward = true
                navigation = navigation.copy(backStack = listOf(Page.Home(index = 2)), page = Page.Audiobooks(index = 0))
            }
        } else {
            send(NavCommand.ImportFinished(added = report.added.size, loaded = playback.track?.id))
        }
    }

    private fun importSummary(report: ImportReport): String {
        var text = importNotice(report)
        attempt { store.reconnectNotice() }?.let { reconnect ->
            text = if (text == "No audio files selected.") reconnect else "$text · $reconnect"
        }
        return text
    }

    /**
     * Checks every linked folder can still be read: its tree address still has its permission and
     * answers. Asking a folder's provider can wait on the network, for a cloud provider, and this
     * runs while the app starts, so the providers are asked off the main thread. The library is
     * read and told on it.
     */
    private fun refreshLinks() {
        val folders = attempt { store.linkedFolders() } ?: emptyList()
        if (folders.isEmpty()) return
        task {
            val probes = withContext(Dispatchers.IO) {
                folders.map { folder ->
                    val uri = try {
                        String(folder.bookmark, Charsets.UTF_8).toUri().takeIf { DocumentsContract.isTreeUri(it) }
                    } catch (_: Exception) {
                        null
                    }
                    // Null when the folder has no tree address to ask about.
                    Pair(folder, uri?.let { PickedDocuments.readable(app, it) })
                }
            }
            for ((folder, readable) in probes) {
                attempt { store.applyProbe(folder.id, readable?.let { LinkProbe(readable = it, stale = false) }) }
            }
            attempt { store.reconnectNotice() }?.let { notice = it }
        }
    }

    /**
     * Where a track plays from: a `file://` address for a demo, owned or fetched file, a
     * `content://media/` address for the phone's music library, or an `https://` address for a
     * song or station from the music server.
     */
    fun fileURL(track: Track): String? {
        if (track.collection == CollectionKind.demo) return DemoCatalog.fileURL(track.id, audioDirectory)?.let { Uri.fromFile(it).toString() }
        if (track.id.isFromPhoneLibrary) return phoneLibrary.url(track.id)
        cloudTracks[track.id.rawValue]?.let { fetched ->
            return if (cloud.isLocal(fetched.second)) Uri.fromFile(cloud.local(fetched.second)).toString() else null
        }
        serverTracks[track.id.rawValue]?.let { return server.streamURL(it.second) }
        streams[track.id.rawValue]?.let { return it.address }
        if (track.id.isRadio) return radioChoices[track.id.rawValue]?.firstOrNull()
        return attempt { store.fileURL(track.id) }?.let { Uri.fromFile(it).toString() }
    }

    private fun apply(request: TransportRequest) {
        // However it was asked for, from the wheel or from the lock screen, the lock screen is told.
        try {
            applyTransport(request)
        } finally {
            publishNowPlaying()
        }
    }

    private fun applyTransport(request: TransportRequest) {
        val radio = playback.track?.id?.isRadio == true
        when {
            request == TransportRequest.Toggle -> {
                if (playback.engine.isPlaying) remotePause() else remotePlay()
                return
            }
            request is TransportRequest.Play -> {
                val id = request.id
                // Looked up first: a choice that cannot play leaves the list playing as it was, and says so.
                val picked = resolve(id)
                val url = picked?.takeIf { it.available }?.let { fileURL(it) }
                if (picked == null || url == null) {
                    queueForNextPlay = null
                    shuffleForNextPlay = null
                    refusedPlay = true
                    notice = picked?.let { "Could not play ${it.title}." } ?: "Could not play that song."
                    return
                }
                val track: Track = picked
                newStart()
                stayAwake()
                // A track plays on through the list it was chosen from, in the order Shuffle gives.
                val source = queueForNextPlay
                // Books, episodes and stations are heard in order whatever Shuffle says.
                val inOrder = source?.any { it.isAudiobook || podcasts.holds(it.id) || it.id.isRadio } == true
                val shuffle = shuffleForNextPlay ?: if (inOrder) ShuffleMode.off else navigation.settings.shuffle
                queueForNextPlay = null
                shuffleForNextPlay = null
                var place: Int? = null
                val chosen = source?.indexOfFirst { it.id == id } ?: -1
                if (source != null && chosen >= 0) {
                    val order = playOrder(source, chosen, shuffle)
                    queueSource = source
                    queue = order.tracks
                    place = order.index
                } else {
                    queueSource = null
                    queue = null
                }
                if (playback.track?.id != track.id) {
                    recordBookProgress(force = true)
                    countIfHeard()
                    streamFailure = null
                }
                countedPlay = null
                engine.setRate(rate(track))
                if (track.isAudiobook) loadChapters(track)
                // Chosen again, a stream that failed is opened again, and so is a station that was paused.
                if (playback.track?.id == track.id && (engine.failed || (track.id.isRadio && !playback.engine.isPlaying))) {
                    streamFailure = null
                    attempt { engine.load(url) }
                }
                val previous = playback.track?.id
                attempt { playback.play(track, url, track.collection, place ?: playingList.indexOfFirst { it.id == id }.takeIf { it >= 0 }) }
                resumeIfEpisode(previous)
                navigation = navigation.copy(selectedTrackID = id, surface = Surface.player)
                if (previous != track.id) tidyHeard()
                cloudTracks[id.rawValue]?.let { fetchNextCloudFile(it.second) }
            }
            request == TransportRequest.ShuffleAll -> {
                val all = tracks
                if (all.isEmpty()) return
                queueForNextPlay = all
                shuffleForNextPlay = if (navigation.settings.shuffle == ShuffleMode.albums) ShuffleMode.albums else ShuffleMode.songs
                applyTransport(TransportRequest.Play(all.random().id))
                return
            }
            request is TransportRequest.Skip && radio -> tune(request.delta)
            request is TransportRequest.Seek && radio -> {
                // There is nowhere to seek to in a live stream.
                if (navigation.settings.haptics) haptics.bump()
            }
            request is TransportRequest.Skip && playback.track?.isAudiobook == true && playingList.size == 1 -> {
                val track = playback.track
                if (track != null) {
                    val chapters = chaptersCache[track.id]
                    if (chapters != null && chapters.size > 1) {
                        val target = chapterSkipTarget(playback.engine.position, request.delta, chapters)
                        if (target != null) {
                            playback.seekTo(target)
                            recordBookProgress(force = true)
                        } else if (navigation.settings.haptics) {
                            haptics.bump()
                        }
                    } else {
                        playback.seekBy(request.delta.toDouble() * 30)
                        recordBookProgress(force = true)
                    }
                }
            }
            request is TransportRequest.Skip -> {
                newStart()
                stayAwake()
                recordBookProgress(force = true)
                if (request.delta > 0) countIfHeard()
                val previous = playback.track?.id
                attempt { playback.skip(request.delta, playingList) { fileURL(it) } }
                resumeIfEpisode(previous)
                countedPlay = null
                playback.track?.let { next ->
                    engine.setRate(rate(next))
                    if (next.isAudiobook) loadChapters(next)
                }
                navigation = navigation.copy(selectedTrackID = playback.track?.id ?: navigation.selectedTrackID)
            }
            request is TransportRequest.Seek -> {
                val step = if (playback.track?.isAudiobook == true && duration >= 900) request.by * 5 else request.by
                playback.seekBy(step)
                recordBookProgress(force = true)
            }
        }
        persistPlayback()
        syncSession()
    }

    private fun handleSession(command: SessionCommand) {
        // A call or the headphones going stops the quiz's own songs too, which the session does not know of.
        if (command == SessionCommand.InterruptionBegan || command is SessionCommand.RouteDeviceRemoved) extras.quiz.pause()
        when (val action = session.handle(command)) {
            SessionAction.Play -> remotePlay()
            SessionAction.Pause -> remotePause()
            SessionAction.Toggle -> {
                // Straight to the player, as play and pause are: a press on the headphones is not a
                // press on the wheel, so it neither buzzes nor clicks.
                apply(TransportRequest.Toggle)
                syncSession()
            }
            SessionAction.Next -> apply(TransportRequest.Skip(1))
            SessionAction.Previous -> apply(TransportRequest.Skip(-1))
            is SessionAction.Seek -> seekAbsolute(action.time)
            SessionAction.None -> {
                syncSession()
                publishNowPlaying()
            }
        }
    }

    private fun remotePlay() {
        // Started from the headphones or the lock screen, the music does not play over the quiz.
        extras.quiz.pause()
        if (playback.engine.isPlaying) {
            syncSession()
            return
        }
        // What the display names is what plays. After the collection is switched, that is no
        // longer the track the engine has loaded.
        val track = currentTrack ?: playback.track
        val url = track?.let { fileURL(it) }
        if (track != null && url != null) {
            if (playback.track?.id != track.id) {
                recordBookProgress(force = true)
                countIfHeard()
            }
            engine.setRate(rate(track))
            if (track.isAudiobook) loadChapters(track)
            // A stream that failed is opened again, so Play works once the server is back. A station
            // is always opened again: what was heard before the pause is in the past.
            if ((engine.failed || track.id.isRadio) && playback.track?.id == track.id) {
                val reached = elapsed
                streamFailure = null
                attempt { engine.load(url) }
                if (!track.id.isRadio && reached > 1) engine.seek(reached)
            } else if (playback.track?.id == track.id && !track.id.isRadio && duration > 1 && elapsed >= duration - 0.5) {
                // Pressing Play at the very end of a track restarts it from 0:00.
                playback.seekTo(0.0)
                countedPlay = null
            } else if (playback.track?.id == track.id && speed(track) != null) {
                val left = if (track.isAudiobook) bookmarks[audiobookKey(track).storageKey]?.updatedAtMillis else resumePoints.points[track.id.rawValue]?.updatedMillis
                val back = rewind(since = left)
                if (back > 0 && elapsed > back) playback.seekTo(elapsed - back)
            }
            val at = if (playback.track?.id == track.id) playback.listIndex else playingList.indexOfFirst { it.id == track.id }.takeIf { it >= 0 }
            attempt { playback.play(track, url, track.collection, at) }
            navigation = navigation.copy(selectedTrackID = track.id)
        }
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private fun remotePause() {
        recordBookProgress(force = true)
        playback.pause()
        keepPlayingBookInStep()
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private fun seekAbsolute(time: Double) {
        if (playback.track?.id?.isRadio == true) return
        playback.seekTo(time)
        recordBookProgress(force = true)
        persistPlayback()
        publishNowPlaying()
    }

    /**
     * The song to have ready when the one playing ends, for no silence between the songs of an
     * album. Books and episodes keep their place at the very end, so the player stays on them.
     */
    private fun fileToFollow(): String? {
        val track = playback.track ?: return null
        if (track.isAudiobook || podcasts.holds(track.id) || sleep.setting == SleepSetting.endOfTrack) return null
        return playback.following(playingList, { fileURL(it) }, navigation.settings.repeatMode)
    }

    private fun trackEnded() {
        stayAwake()
        val playing = playback.track
        if (playing != null && playing.id.isRadio) {
            // A station does not end. Its connection did, so it is made again, unless that just happened.
            val url = fileURL(playing)
            if (url == null || System.currentTimeMillis() - lastReconnect <= 10_000) {
                playback.pause()
                refreshPlayback()
                notice = "${playing.title} stopped."
                return
            }
            lastReconnect = System.currentTimeMillis()
            attempt { engine.load(url) }
            attempt { playback.play(playing, url, playing.collection) }
            return
        }
        recordBookProgress(force = true)
        countPlay(playback.track)
        val endedTrack = playback.track
        if (endedTrack != null && podcasts.holds(endedTrack.id)) {
            resumePoints = resumePoints.finished(endedTrack.id, System.currentTimeMillis())
            saveResumePoints()
        }
        // The timer waited for this song. The next is made ready, unheard, for whenever Play is pressed.
        val wasLast = sleepAfterTrack()
        if (wasLast) engine.level = 0f
        val ended = Pair(playback.track?.id, playback.listIndex)
        // Books and episodes are not repeated: one heard to its end is finished.
        val spoken = endedTrack?.let { it.isAudiobook || podcasts.holds(it.id) } ?: false
        attempt { playback.advanceAfterEnd(playingList, { fileURL(it) }, if (spoken) RepeatMode.off else navigation.settings.repeatMode) }
        // The next song, or the same one again, starts to count afresh. A list that stopped at its end does not.
        if (playback.engine.isPlaying || Pair(playback.track?.id, playback.listIndex) != ended) countedPlay = null
        resumeIfEpisode(endedTrack?.id)
        // A book whose last part ended is finished. Marked after its place is noted below, which would undo it.
        val bookEnded = endedTrack?.let { it.isAudiobook && !playback.engine.isPlaying && playback.track?.id == it.id } ?: false
        playback.track?.let { next ->
            engine.setRate(rate(next))
            if (next.isAudiobook) {
                loadChapters(next)
                recordBookProgress(force = true)
            }
        }
        navigation = navigation.copy(selectedTrackID = playback.track?.id ?: navigation.selectedTrackID)
        if (bookEnded && endedTrack != null) finishBook(endedTrack)
        if (wasLast) playback.pause()
        tidyHeard()
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private fun syncSession() = session.notePlayback(playback.engine.isPlaying)

    internal fun persistPlayback() {
        attempt { store.saveCheckpoint(playback.checkpoint) }
        saveQueue()
        refreshPlayback()
    }

    /** What the lock screen, the notification and the rest are told about a track. */
    private fun info(track: Track): NowPlayingInfo {
        // They lead with the song a station says it is playing.
        val shown = if (track.id.isRadio && radioTitle.isNotEmpty()) track.copy(title = radioTitle, artist = track.title) else track
        val known = playback.engine.duration
        return nowPlayingInfo(shown, playback.engine.position, if (known > 0) known else expectedDuration(), playback.engine.isPlaying, engine.playbackRate.toDouble())
    }

    internal fun publishNowPlaying() {
        val track = playback.track ?: currentTrack
        if (track == null) {
            gate.reset()
            system.clear()
            return
        }
        val list = playingList
        val index = list.indexOfFirst { it.id == track.id }.takeIf { it >= 0 }
        val cover = systemCover(track)
        val info = info(track)
        val extra = "${track.id.rawValue}|${cover?.first ?: ""}|${index ?: -1}|${list.size}"
        if (!gate.pass(info, extra, uptime())) return
        system.update(info, cover, index, list.size, live = track.id.isRadio)
        warmCovers(index, list)
        measureLoudness(index, list)
    }

    /**
     * Asks the phone for a little time while a track gives way to the next. With the app in the
     * background and no sound, it could otherwise go to sleep before the next one starts.
     */
    private fun stayAwake() {
        if (awake != null) return
        val lock = wakeLock("next track", 20_000) ?: return
        awake = lock
        task {
            repeat(100) {
                delay(200)
                if (awake !== lock) return@task
                if (engine.isAdvancing || !engine.isPlaying) {
                    letSleep()
                    return@task
                }
            }
            letSleep()
        }
    }

    /** Keeps the phone awake for a short job, `millis` at the most. Null when it will not be kept. */
    internal fun wakeLock(what: String, millis: Long): PowerManager.WakeLock? = attempt {
        (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "1Pod:$what").apply {
            setReferenceCounted(false)
            acquire(millis)
        }
    }

    private fun letSleep() {
        val lock = awake ?: return
        if (lock.isHeld) lock.release()
        awake = null
    }

    /**
     * The picture the phone shows for a track outside the app: in the notification and on the lock
     * screen. It is the cover the LCD shows. A track with none gets the same sleeve the LCD draws
     * for it, so those screens are never left with an empty square.
     */
    private fun systemCover(track: Track): Pair<String, ImageBitmap>? {
        sharpCover?.let { (id, image) -> if (id == track.id && image != null) return Pair(track.id.rawValue + "/full", image) }
        cover(track)?.let { image ->
            sharpen(track)
            return Pair(track.id.rawValue + "/cover", image)
        }
        sleeveAsset(track.album)?.let { name ->
            val sleeve = Sleeves.cached(name)
            if (sleeve != null) return Pair("sleeve/$name", sleeve)
            task { if (Sleeves.load(app, name) != null) publishNowPlaying() }
        }
        return Pair("sleeve/blank", blankSleeve)
    }

    /**
     * The library keeps covers small. The lock screen can show one across the whole display, so
     * for the track that is playing the picture is read again from the file, at full size.
     */
    private fun sharpen(track: Track) {
        if (sharpCover?.first == track.id || track.collection != CollectionKind.owned || cloudTracks[track.id.rawValue] != null) return
        if (track.id.isFromPhoneLibrary) {
            sharpCover = Pair(track.id, null)
            sharpJob?.cancel()
            sharpJob = task {
                val image = phoneLibrary.fullCover(track.id) ?: return@task
                if (sharpCover?.first != track.id || image.width <= 620) return@task
                sharpCover = Pair(track.id, image)
                publishNowPlaying()
            }
            return
        }
        val file = attempt { store.fileURL(track.id) } ?: return
        sharpCover = Pair(track.id, null)
        sharpJob?.cancel()
        sharpJob = task {
            val image = offMain { readTags(file).artwork?.let { Lookup.picture(it.bytes, maxPixel = 1400) } }
            if (sharpCover?.first != track.id || image == null || image.width <= 620) return@task
            sharpCover = Pair(track.id, image)
            publishNowPlaying()
        }
    }

    private val currentTrack: Track? get() = shownTrack

    private fun track(id: TrackID, collection: CollectionKind): Track? {
        if (collection == CollectionKind.owned) return owned.firstOrNull { it.id == id } ?: phoneLibrary.track(id)
        return demo.firstOrNull { it.id == id }
    }

    // MARK: Helpers

    internal fun setPage(page: Page) {
        navigation = navigation.copy(page = page)
    }

    internal fun updateSettings(change: (PlayerSettings) -> PlayerSettings) {
        navigation = navigation.copy(settings = change(navigation.settings))
    }

    /** What is left on the phone, in bytes. */
    internal val freeBytes: Long get() = app.filesDir.usableSpace

    private fun uptime(): Double = SystemClock.uptimeMillis() / 1000.0

    private fun writeJson(file: File, encode: () -> String) {
        attempt { writeAtomically(file, encode().toByteArray(Charsets.UTF_8)) }
    }

    private fun <T> readJson(file: File, decode: (String) -> T): T? = try {
        if (file.isFile) decode(file.readText()) else null
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val unopenedNotice = "Could not open your library. Close 1Pod and open it again to retry."

        /** The icons offered in Settings. The first is the default. */
        val icons: List<AppIconChoice> = listOf(
            AppIconChoice("launch", null, "LCD"), AppIconChoice("night", "AppIcon-Night", "Night"),
            AppIconChoice("black", "AppIcon-Black", "Black"), AppIconChoice("white", "AppIcon-White", "White"),
            AppIconChoice("steel", "AppIcon-Steel", "Steel"), AppIconChoice("row", "AppIcon-Row", "Menu row"),
            AppIconChoice("cord", "AppIcon-Cord", "Cord"), AppIconChoice("wheel", "AppIcon-Wheel", "White wheel"),
            AppIconChoice("wheel-silver", "AppIcon-Wheel-Silver", "Silver wheel"), AppIconChoice("wheel-black", "AppIcon-Wheel-Black", "Black wheel"),
            AppIconChoice("wheel-violet", "AppIcon-Wheel-Violet", "Violet wheel"), AppIconChoice("wheel-green", "AppIcon-Wheel-Green", "Green wheel"),
            AppIconChoice("wheel-blue", "AppIcon-Wheel-Blue", "Blue wheel"), AppIconChoice("wheel-orange", "AppIcon-Wheel-Orange", "Orange wheel"),
            AppIconChoice("wheel-pink", "AppIcon-Wheel-Pink", "Pink wheel"), AppIconChoice("wheel-plum", "AppIcon-Wheel-Plum", "Plum wheel"),
        )

        private val historySerializer = MapSerializer(String.serializer(), PlayRecord.serializer())
        private val bookmarksSerializer = MapSerializer(String.serializer(), AudiobookBookmark.serializer())

        /** Reading and copying whole files happens here, never on the main thread. */
        internal suspend fun <T> offMain(work: () -> T): T = withContext(Dispatchers.IO) { work() }

        /**
         * Copies one picked file to the scratch folder and reads its tags and cover from the copy.
         * `take` skips the copy for a file that is already the app's own to move. Given the folder
         * that was picked, a song with no picture of its own takes the cover lying beside it.
         */
        internal fun stage(file: File, scratch: File, take: Boolean = false, pickedFolder: File? = null): Result<StagedFile> = runCatching {
            val copy = if (take) file else stageCopy(file, scratch)
            var tags = readTags(copy)
            if (tags.artwork == null && pickedFolder != null) tags = tags.copy(artwork = folderArtwork(file, pickedFolder))
            tags = tags.copy(artwork = tags.artwork?.let { shrunkCover(it) })
            StagedFile(copy, tags)
        }

        /** Gives downloaded episodes their show's name and author, in place of "Unknown artist". */
        private fun labelled(tracks: List<Track>, podcasts: PodcastLibrary): List<Track> = tracks.map { track ->
            val label = podcasts.label(track.id) ?: return@map track
            episodeTrack(track, label.title, label.show)
        }

        /**
         * The sleeve the LCD draws for a file with no cover, drawn here on the processor, which an
         * app in the background may use.
         */
        private fun drawBlankSleeve(): ImageBitmap {
            val side = 600
            val bitmap = createBitmap(side, side)
            val pen = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = Theme.lcdTitle.toArgb()
            pen.drawRect(0f, 0f, side.toFloat(), side.toFloat(), paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = side * 0.02f
            paint.color = Theme.lcdRule.toArgb()
            for (ring in 1 until 6) {
                val inset = ring * side * 0.075f
                pen.drawOval(inset, inset, side - inset, side - inset, paint)
            }
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = Theme.lcdInk.copy(alpha = 0.8f).toArgb()
            pen.drawOval(side * 0.45f, side * 0.45f, side * 0.55f, side * 0.55f, paint)
            return bitmap.asImageBitmap()
        }
    }
}

/** Swift's `try?`: the value, or null when it threw. */
internal inline fun <T> attempt(block: () -> T): T? = try {
    block()
} catch (_: Exception) {
    null
}

/** Swift's `Int(x.rounded())`: halves away from zero. */
internal fun swiftRound(value: Double): Int = (if (value >= 0) Math.floor(value + 0.5) else Math.ceil(value - 0.5)).toInt()

/** A `file://` address as the file it names. */
internal fun localFile(url: String): File? {
    if (!url.startsWith("file:", ignoreCase = true)) return null
    val path = url.toUri().path ?: return null
    return File(path)
}

/**
 * Android's brightness setting is linear in light. Its slider, like the iPhone's, is on a curve
 * that follows the eye: this is the platform's own mapping from the one to the other
 * (BrightnessUtils.convertLinearToGamma), both from 0 to 1.
 */
internal fun sliderBrightness(linear: Double): Double {
    val scaled = min(1.0, max(0.0, linear)) * 12
    val gamma = if (scaled <= 1) sqrt(scaled) * 0.5 else 0.17883277 * ln(scaled - 0.28466892) + 0.55991073
    return min(1.0, max(0.0, gamma))
}

/** Tells whether any of the app's screens is started, as the iPhone tells background and foreground. */
private class Foreground(private val changed: (Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        started += 1
        if (started == 1) changed(true)
    }

    override fun onActivityStopped(activity: Activity) {
        started = max(0, started - 1)
        if (started == 0 && !activity.isChangingConfigurations) changed(false)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

// MARK: Picked documents

/** One audio file in what was picked: where it came from, where its copy goes, and its fingerprint. */
internal class PickedDocument(
    val uri: Uri,
    /** Its staging file, at its relative path under the staged folder. Written only when it is imported. */
    val file: File,
    val relativePath: String,
    val modifiedAtMillis: Long,
    val byteLength: Long,
) {
    val name: String get() = relativePath.substringAfterLast('/')
}

/** A playlist or a list of podcasts in what was picked. */
internal class PickedList(val uri: Uri, val name: String)

/**
 * What a picked document or folder holds, read through the Storage Access Framework: `pickedFiles`
 * for documents. A picked folder is walked with DocumentsContract; its pictures are copied into a
 * staged folder at their relative paths, so the cover lying beside a song is found there as on
 * the phone's own files, and each audio file is copied there when it is imported.
 */
internal class PickedDocuments(
    val isFolder: Boolean,
    /** The staged folder, which stands for the picked one. */
    val root: File?,
    /** What the library calls a linked folder, and the name a reconnect notice gives. */
    val displayPath: String,
    val name: String,
    val files: List<PickedDocument>,
    val lists: List<PickedList> = emptyList(),
    /** The permission to read it is gone. */
    val refused: Boolean = false,
) {
    /** One entry met while walking a picked folder. */
    internal data class Node(
        /** The path inside the picked folder, with no slash at either end. */
        val path: String,
        val documentId: String,
        val byteLength: Long,
        val modifiedAtMillis: Long,
    )

    companion object {
        private val pictureEndings = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "avif")
        private val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        /**
         * The audio files and the pictures of a walked folder. Hidden files and folders are passed
         * over, as on the phone. Audio files are in the order the iPhone imports them: by path,
         * compared scalar by scalar. Pure, so it is tested on the JVM.
         */
        internal fun select(nodes: List<Node>): Pair<List<Node>, List<Node>> {
            val visible = nodes.filter { node -> node.path.split('/').none { it.startsWith(".") } }
            val audio = visible.filter { AudioFormat.fromExtension(extensionOf(it.path)) != null }.sortedWith { a, b -> scalarCompare(a.path, b.path) }
            val pictures = visible.filter { extensionOf(it.path) in pictureEndings && it.byteLength in 1 until EmbeddedArtwork.maxBytes }
            return Pair(audio, pictures)
        }

        /** The playlists of a walked folder, 200 at the most. */
        internal fun playlists(nodes: List<Node>): List<Node> = nodes
            .filter { node -> isPlaylistFile(extensionOf(node.path)) && node.path.split('/').none { it.startsWith(".") } }
            .sortedWith { a, b -> scalarCompare(a.path, b.path) }
            .take(200)

        /** Whether a file is a list, by its name: a playlist, or podcasts in an OPML file. */
        internal fun isList(name: String): Boolean = extensionOf(name).let { isPlaylistFile(it) || it == "opml" || it == "xml" }

        /**
         * A shared file's name. Another app may give one with no ending, or only a number, and says
         * what the file is by its type. A name is never a path.
         */
        internal fun fileName(said: String, type: String?, ending: (String) -> String?): String {
            val name = said.substringAfterLast('/').trimStart('.').ifEmpty { "File" }
            if (isList(name) || AudioFormat.fromExtension(extensionOf(name)) != null) return name
            val kind = type?.substringBefore(';')?.trim()?.lowercase() ?: return name
            val found = when {
                "mpegurl" in kind -> "m3u8"
                "opml" in kind -> "opml"
                kind == "text/xml" || kind == "application/xml" -> "xml"
                kind == "audio/mpeg" -> "mp3"
                else -> ending(kind)
            }
            return if (found == null) name else "$name.$found"
        }

        /**
         * The phone's storage names a folder "primary:Music/Albums", which is the folder Music/Albums.
         * Other providers' ids mean nothing to the listener, so the folder's own name stands in.
         */
        internal fun displayPath(authority: String?, documentId: String, fallback: String): String {
            val path = if (authority == "com.android.externalstorage.documents") documentId.substringAfter(':', "").trim('/') else ""
            return path.ifEmpty { fallback.ifEmpty { documentId } }
        }

        internal fun scalarCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = a.codePointAt(i)
                val y = b.codePointAt(j)
                if (x != y) return x.compareTo(y)
                i += Character.charCount(x)
                j += Character.charCount(y)
            }
            return (a.length - i).compareTo(b.length - j)
        }

        private fun extensionOf(path: String): String {
            val name = path.substringAfterLast('/')
            val dot = name.lastIndexOf('.')
            return if (dot <= 0) "" else name.substring(dot + 1).lowercase()
        }

        /** Reads a pick. Null when nothing could be read; `refused` when the permission is gone. Blocking. */
        fun read(context: Context, uri: Uri, scratch: File): PickedDocuments? {
            return try {
                if (DocumentsContract.isTreeUri(uri)) {
                    val rootId = DocumentsContract.getTreeDocumentId(uri)
                    val rootName = query(context, DocumentsContract.buildDocumentUriUsingTree(uri, rootId))?.second ?: rootId.substringAfterLast('/').substringAfterLast(':')
                    val displayPath = displayPath(uri.authority, rootId, rootName)
                    val nodes = ArrayList<Node>()
                    walk(context, uri, rootId, "", nodes)
                    val (audio, pictures) = select(nodes)
                    val staged = File(File(scratch, "picked-" + UUID.randomUUID().toString()), rootName.ifEmpty { "Folder" }.replace('/', '-'))
                    // The pictures go first, so a song's cover is beside its staged copy when it is read.
                    for (picture in pictures) {
                        attempt { copy(context, DocumentsContract.buildDocumentUriUsingTree(uri, picture.documentId), File(staged, picture.path)) }
                    }
                    val files = audio.map { node ->
                        PickedDocument(
                            uri = DocumentsContract.buildDocumentUriUsingTree(uri, node.documentId),
                            file = File(staged, node.path),
                            relativePath = staged.name + "/" + node.path,
                            modifiedAtMillis = node.modifiedAtMillis,
                            byteLength = node.byteLength,
                        )
                    }
                    val lists = playlists(nodes).map { PickedList(DocumentsContract.buildDocumentUriUsingTree(uri, it.documentId), it.path.substringAfterLast('/')) }
                    PickedDocuments(true, staged, displayPath, rootName, files, lists)
                } else {
                    val (_, name, size, modified) = (if (DocumentsContract.isDocumentUri(context, uri)) describe(context, uri) else describeShared(context, uri)) ?: return null
                    if (isList(name)) return PickedDocuments(false, null, name, name, emptyList(), listOf(PickedList(uri, name)))
                    val file = File(scratch, UUID.randomUUID().toString().uppercase(Locale.ROOT) + ".partial")
                    PickedDocuments(false, null, name, name, listOf(PickedDocument(uri, file, name, modified, size)))
                }
            } catch (_: SecurityException) {
                val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Folder"
                val displayPath = if (DocumentsContract.isTreeUri(uri)) displayPath(uri.authority, DocumentsContract.getTreeDocumentId(uri), name) else name
                PickedDocuments(DocumentsContract.isTreeUri(uri), null, displayPath, name, emptyList(), refused = true)
            } catch (_: Exception) {
                null
            }
        }

        /** Whether a linked folder's tree can still be read. Blocking but quick: one row. */
        fun readable(context: Context, tree: Uri): Boolean {
            val kept = context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
            if (!kept) return false
            return try {
                query(context, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))) != null
            } catch (_: Exception) {
                false
            }
        }

        /** Copies a document to a file, flushed to the disk. */
        fun copy(context: Context, uri: Uri, to: File) {
            to.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the document.")
            input.use { source ->
                FileOutputStream(to).use { out ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                    out.fd.sync()
                }
            }
        }

        /** The longest list that is read. */
        private const val longestList = 20_000_000

        /** All of a list. Null when it is longer than any list would be. Blocking. */
        fun bytes(context: Context, uri: Uri): ByteArray? = context.contentResolver.openInputStream(uri)?.use { source ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
                if (out.size() > longestList) return null
            }
            out.toByteArray()
        }

        private data class Description(val id: String, val name: String, val size: Long, val modified: Long)

        private fun describe(context: Context, uri: Uri): Description? {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val name = cursor.getString(1) ?: uri.lastPathSegment ?: "File"
                val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                val modified = if (cursor.isNull(4)) 0L else cursor.getLong(4)
                return Description(cursor.getString(0) ?: "", name, size, modified)
            }
            return null
        }

        /** What another app says of a file it shares. It need not say more than the name and the size. */
        private fun describeShared(context: Context, uri: Uri): Description? {
            if (uri.scheme != "content") return null
            val resolver = context.contentResolver
            var said: String? = null
            var size: Long? = null
            var modified = 0L
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use
                fun column(name: String): Int? = cursor.getColumnIndex(name).takeIf { it >= 0 && !cursor.isNull(it) }
                said = column(OpenableColumns.DISPLAY_NAME)?.let { cursor.getString(it) }
                size = column(OpenableColumns.SIZE)?.let { cursor.getLong(it) }
                modified = column(MediaStore.MediaColumns.DATE_MODIFIED)?.let { cursor.getLong(it) * 1000 } ?: 0L
            }
            val name = fileName(said ?: uri.lastPathSegment ?: "File", resolver.getType(uri)) { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            val length = size ?: resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            return Description("", name, max(0L, length), modified)
        }

        /** A document's id and name. */
        private fun query(context: Context, uri: Uri): Pair<String, String>? = describe(context, uri)?.let { Pair(it.id, it.name) }

        private fun walk(context: Context, tree: Uri, parent: String, path: String, into: MutableList<Node>) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val folders = ArrayList<Pair<String, String>>()
            context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    // Hidden files and folders are passed over, and nothing inside a hidden folder is read.
                    if (name.startsWith(".")) continue
                    val inside = if (path.isEmpty()) name else "$path/$name"
                    if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        folders.add(Pair(id, inside))
                    } else {
                        val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                        val modified = if (cursor.isNull(4)) 0L else cursor.getLong(4)
                        into.add(Node(inside, id, size, modified))
                    }
                }
            }
            for ((id, inside) in folders) walk(context, tree, id, inside, into)
        }
    }
}

// MARK: App icons

/**
 * The launcher icon, switched with activity-aliases: one alias per icon, each showing the app
 * under its own picture, and exactly one of them enabled. The default one is enabled in the
 * manifest. `set` is the iPhone's name for the icon's set, null for the default.
 */
internal object AppIcons {
    private val previews = HashMap<String, ImageBitmap?>()

    /** The alias that shows an icon. */
    private fun alias(context: Context, choice: AppIconChoice): ComponentName =
        ComponentName(context.packageName, "app.onepod.player.Icon" + choice.key.split('-').joinToString("") { part -> part.replaceFirstChar { it.uppercase() } })

    fun current(context: Context): String? {
        val manager = context.packageManager
        for (choice in AppModel.icons) {
            if (choice.set == null) continue
            val state = try { manager.getComponentEnabledSetting(alias(context, choice)) } catch (_: Exception) { continue }
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return choice.set
        }
        return null
    }

    /** Enables the chosen icon's alias and then disables the rest, so the app is never without one. */
    fun use(context: Context, set: String?): Boolean {
        val chosen = AppModel.icons.firstOrNull { it.set == set } ?: return false
        val manager = context.packageManager
        return try {
            manager.setComponentEnabledSetting(alias(context, chosen), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            for (choice in AppModel.icons) {
                if (choice == chosen) continue
                manager.setComponentEnabledSetting(alias(context, choice), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** The small picture of an icon shown beside its row, read once from the app's assets. */
    fun preview(context: Context, key: String): ImageBitmap? = previews.getOrPut(key) {
        try {
            context.assets.open("art/icons/$key.png").use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }
}
