import AVFoundation
import Foundation
import MediaPlayer
import OnePodCore
import SwiftUI
import UIKit

/// How far a selection has got: the file being copied, and how many there are.
struct ImportProgress: Equatable {
    var done: Int
    var total: Int

    var fraction: Double { total > 0 ? Double(max(0, done - 1)) / Double(total) : 0 }
}

/// Files and folders on their way into the library, and how they came.
struct Selection {
    enum Origin { case picked, opened, dropped }

    var urls: [URL]
    var origin = Origin.picked
    var asAudiobook = false
    /// They are the app's own copies, cleared away once the library has them.
    var take = false
    /// The files that are meant, by their paths, when what else is in the folders is not. Nil is all.
    var only: Set<String>?
    /// Told, when the selection is through, which files nothing could be made of.
    var done: @MainActor (Set<String>) -> Void = { _ in }
}

/// A playlist file that was read, on its way to being a playlist.
private struct FoundPlaylist {
    var file: URL
    var paths: [String]
    var name: String { file.deletingPathExtension().lastPathComponent }
}

/// A picked file copied to the app's scratch folder, with what was read out of it on the way.
struct StagedFile: Sendable {
    var copy: URL
    var tags: AudioTags
}

@MainActor
@Observable
final class AppModel {
    let store: LibraryStore
    /// False when the library on disk could not be opened. An empty one in memory stands in, which
    /// keeps nothing, so nothing is added to it; the next launch tries the library on disk again.
    let libraryOpened: Bool
    let playback: PlaybackController
    let extras: Extras
    let podcasts: PodcastLibrary
    let lookup: Lookup
    let cloud = CloudLibrary()
    let server = MusicServer()
    let lyrics = LyricsServer()
    let appleLibrary = AppleLibrary()
    let radio: RadioDirectory
    let archive = ArchiveLibrary()
    let books: BookServer
    let links = LinkAdder()
    @ObservationIgnored private var pendingMediaSettings = false
    /// Shows the sheet for signing in to a music server.
    var showServerSetup = false
    /// Shows the sheet for signing in to Audiobookshelf.
    var showBookSetup = false
    /// A file on its way out through the system's share sheet.
    var sharing: SharedFile?
    /// Shows the sheet for typing a Nextcloud address.
    var showCloudSetup = false
    /// Shows the sheet for turning Lyrics on with the address of a Lyrica server.
    var showLyricsSetup = false
    /// The icon in use: nil is the default, otherwise the name of its set in the asset catalog.
    private(set) var iconSet: String? = UIApplication.shared.alternateIconName

    /// The icons offered in Settings. The first is the default.
    static let icons: [(key: String, set: String?, title: String)] = [
        ("launch", nil, "LCD"), ("night", "AppIcon-Night", "Night"), ("black", "AppIcon-Black", "Black"), ("white", "AppIcon-White", "White"),
        ("steel", "AppIcon-Steel", "Steel"), ("row", "AppIcon-Row", "Menu row"), ("cord", "AppIcon-Cord", "Cord"), ("wheel", "AppIcon-Wheel", "White wheel"),
        ("wheel-silver", "AppIcon-Wheel-Silver", "Silver wheel"), ("wheel-black", "AppIcon-Wheel-Black", "Black wheel"),
        ("wheel-violet", "AppIcon-Wheel-Violet", "Violet wheel"), ("wheel-green", "AppIcon-Wheel-Green", "Green wheel"),
        ("wheel-blue", "AppIcon-Wheel-Blue", "Blue wheel"), ("wheel-orange", "AppIcon-Wheel-Orange", "Orange wheel"),
        ("wheel-pink", "AppIcon-Wheel-Pink", "Pink wheel"), ("wheel-plum", "AppIcon-Wheel-Plum", "Plum wheel"),
    ]

    private func useIcon(_ set: String?) {
        guard UIApplication.shared.supportsAlternateIcons, set != iconSet else { return }
        UIApplication.shared.setAlternateIconName(set) { [weak self] error in
            Task { @MainActor in
                if error == nil { self?.iconSet = set } else { self?.notice = "Could not change the icon." }
            }
        }
    }
    private var cloudTracks: [String: (track: Track, item: CloudItem)] = [:]
    /// Songs from the music server that have been put on a list to play, by track id.
    private var serverTracks: [String: (track: Track, song: ServerSong)] = [:]
    /// Albums and playlists being kept on the phone, one at a time, in the order they were picked.
    /// In memory only: the line ends with the app.
    private var keepLine = DownloadLine<[ServerSong]>()
    @ObservationIgnored private var serverJob: Task<Void, Never>?
    /// Books, concerts and files being downloaded from the internet, one at a time, and how far the
    /// one under way has got. In memory only, as the lines above.
    var fetchLine = DownloadLine<Fetch>()
    var fetchShare = 0.0
    @ObservationIgnored var fetchJob: Task<Void, Never>?
    /// Recordings on the Internet Archive that have been put on a list to play, by track id.
    var streams: [String: ArchiveStream] = [:]
    /// What was worked out for the loaded track's length.
    @ObservationIgnored private var expected: (id: TrackID, seconds: TimeInterval)?
    /// Cached file durations so audiobook lists never re-open files during SwiftUI renders.
    @ObservationIgnored private var durationCache: [TrackID: TimeInterval] = [:]
    /// Opens a page that is waiting a moment for what it shows.
    @ObservationIgnored private var opening: Task<Void, Never>?
    /// Stations that have been put on a list to play, by track id.
    private var radioTracks: [String: (track: Track, station: ServerStation)] = [:]
    /// Those of them that are the music server's, which go when the listener signs out of it.
    @ObservationIgnored private var serverStations: Set<String> = []
    /// The addresses left to try for a station, the one in use first.
    @ObservationIgnored private var radioChoices: [String: [URL]] = [:]
    /// Stations whose answer has been looked at for a list already.
    @ObservationIgnored private var radioInspected: Set<String> = []
    @ObservationIgnored private var tuning: Task<Void, Never>?
    /// Goes up whenever the listener starts something: a song, a station, a skip. A start that waits
    /// for a file or for a station's list goes ahead only if nothing was started meanwhile.
    @ObservationIgnored private var startTicket = 0
    /// A Nextcloud file being fetched to be played, and its path on the server.
    @ObservationIgnored private var pendingStart: Task<Void, Never>?
    @ObservationIgnored private var pendingCloudPath: String?
    /// Set when a song chosen could not be played, so the menus go back to where it was chosen.
    @ObservationIgnored private var refusedPlay = false
    @ObservationIgnored private var lastReconnect = Date.distantPast
    /// What the station says it is playing.
    private(set) var radioTitle = ""
    /// The server song whose stream failed, so the notice is given once.
    @ObservationIgnored var streamFailure: TrackID?
    private var cloudSiblings: [CloudItem] = []
    /// Nextcloud folders being added, one at a time, in the order they were picked, each with the
    /// page it was picked on. In memory only: the line ends with the app.
    private var folderLine = DownloadLine<Page>()
    private var cloudJob: Task<Void, Never>?
    private var importJob: Task<Void, Never>?
    /// What waits for the selection being added: files opened with 1Pod or dropped in its folder.
    @ObservationIgnored private var importsWaiting: [Selection] = []
    /// Files opened from another app come one by one. They are added together.
    @ObservationIgnored private var openedFiles: [URL] = []
    @ObservationIgnored private var openedSoon: Task<Void, Never>?
    /// The app's folder is being looked through, or what was in it brought in.
    @ObservationIgnored private var sweeping = false
    /// What the lock screen was told last.
    @ObservationIgnored private var gate = NowPlayingGate()
    /// Held while one track gives way to the next, so the app is not put to sleep in between.
    @ObservationIgnored private var awake = UIBackgroundTaskIdentifier.invalid
    /// The sleeve drawn for a track with no cover, as a picture for the lock screen.
    @ObservationIgnored private lazy var blankSleeve = Self.drawBlankSleeve()
    /// The playing track's cover at full size, read from its file for the lock screen.
    @ObservationIgnored private var sharpCover: (id: TrackID, image: UIImage?)?
    @ObservationIgnored private var sharpJob: Task<Void, Never>?
    private var coverJob: Task<Void, Never>?
    @ObservationIgnored private var detailsJob: Task<Void, Never>?
    /// Set while a selection is being copied in. The LCD shows it until the last file is done.
    private(set) var importing: ImportProgress?
    /// Set when the search line is tapped. The device view answers by raising the system keyboard.
    var wantsKeyboard = false
    /// The library search: what was typed, where the key strip stands, and what it found.
    var songQuery = "" {
        didSet { if songQuery != oldValue { searchLibrary() } }
    }
    var songKey = SearchKeys.start
    private(set) var searchHits: [SearchHit] = []
    /// How many mixes were started from a song, so the next one from the same song is another.
    @ObservationIgnored private var mixTurn = 0
    /// The list that plays, in the order it plays: the list a song was chosen from, shuffled if
    /// Shuffle is on. Nil means the whole collection.
    private(set) var queue: [Track]? {
        didSet { queueChanged = true }
    }
    /// The same list in the order it was shown, so switching Shuffle off puts it back.
    private var queueSource: [Track]? {
        didSet { queueChanged = true }
    }
    /// The list has not been written down since it changed.
    @ObservationIgnored private var queueChanged = false
    /// The list of the last run, while songs of it may still come from the iTunes library.
    @ObservationIgnored private var lastQueue: SavedQueue?
    @ObservationIgnored private let queueFile: URL
    private var queueForNextPlay: [Track]?
    /// A song is in the list twice, so its place in it is written down at every skip.
    @ObservationIgnored private var queueRepeats = false
    @ObservationIgnored private var savedIndex: Int?
    /// The shuffle a play asks for, whatever Settings says. Shuffle Songs shuffles even with Shuffle off.
    private var shuffleForNextPlay: ShuffleMode?
    /// The track whose play was counted, until it plays again. A song that ended and was counted is
    /// not counted a second time when the listener moves on from it.
    private var countedPlay: TrackID?
    private var history: PlayHistory = [:]
    /// The daily mixes as first drawn today, and where they are kept.
    @ObservationIgnored private var keptMixes = DailyMixes()
    private let mixesFile: URL
    private let madeCache = MadePlaylistsCache()
    /// True while the wheel is setting stars on Now Playing.
    private(set) var rating = false
    private var ratingIdle: Task<Void, Never>?
    /// True while Now Playing shows the song's lyrics, the step after the stars when Lyrics is on.
    private(set) var lyricsShown = false
    /// The line the wheel has moved the lyrics to, for the song it was moved on. Timed lyrics go
    /// back to following the song a few seconds after the wheel stops.
    private(set) var lyricsScroll: (track: TrackID, line: Int)?
    @ObservationIgnored private var lyricsIdle: Task<Void, Never>?
    private var screenBrightness = 1.0
    private let historyFile: URL
    /// Where the listener is in each podcast episode, and which have been heard.
    var resumePoints = ResumePoints()
    private let resumeFile: URL
    @ObservationIgnored private var lastEpisodeSave = Date.distantPast
    @ObservationIgnored private var lastCheckpointSave = Date.distantPast
    /// The listener's own playlists and On-The-Go.
    private(set) var playlists = UserPlaylists()
    private let playlistsFile: URL
    /// The Apple Watch player: what the listener has put on it, each a list there, in the order
    /// they were put on. Settings › Advanced › Apple Watch lists them.
    @ObservationIgnored let watch = WatchLink()
    private(set) var watchPicks: [WatchPick] = []
    /// What was last sent: how many files and bytes, and each pick's count, for the Watch page.
    private(set) var watchSent: (files: Int, bytes: Int64, counts: [WatchPick: Int]) = (0, 0, [:])
    private let watchFile: URL
    @ObservationIgnored private var watchRefresh: Task<Void, Never>?
    /// The songs a song or album menu is about, from the hold that opened it.
    @ObservationIgnored var heldTracks: [Track] = []
    /// What the Delete page asks about.
    @ObservationIgnored private var pendingDeletion: Deletion?
    /// The playlist whose name is being typed, while the system's text field is up.
    var renamingPlaylist: String?
    var renameText = ""
    private let bookmarksFile: URL
    var bookmarks: AudiobookBookmarks = [:]
    private var chaptersCache: [TrackID: [AudioChapter]] = [:]
    @ObservationIgnored private var chapterLoading: Set<TrackID> = []
    @ObservationIgnored private var lastBookmarkSave = Date.distantPast
    private var indexed: (key: String, index: SongIndex)?
    var playWhenDownloaded: String?
    @ObservationIgnored var autoDownloadSoon: Task<Void, Never>?
    private let engine: AVPlayerEngine
    private let haptics = Haptics()
    private let system = SystemAudio()
    private let soundCheck: SoundCheck
    private let audioDirectory: URL
    private var session = PlaybackSession()
    private var seekIdle: Task<Void, Never>?
    private(set) var sleep = SleepTimer()
    /// Steps of the wheel that have not made a whole step of the timer yet.
    @ObservationIgnored private var sleepDebt = 0
    /// The music was playing when Music Quiz began, and goes on when it is left.
    @ObservationIgnored private var waitsForQuiz = false
    @ObservationIgnored private var spin = WheelSpin()
    /// The letter a list running under the wheel is at.
    private(set) var letter: String?
    @ObservationIgnored private var letterIdle: Task<Void, Never>?

    var navigation: NavigationState {
        didSet {
            if navigation.page.screen != oldValue.page.screen {
                PageClock.pageChanged()
                letter = nil
            }
            if navigation.settings.shell != oldValue.settings.shell || navigation.collection != oldValue.collection { offerWatchSoon() }
        }
    }
    /// True when the last page change went deeper, false when it came back. The LCD slides to match.
    private(set) var forward = true
    /// What the engine last reported. Views read these, so they update as audio moves.
    private(set) var isPlaying = false
    private(set) var elapsed: TimeInterval = 0
    private(set) var duration: TimeInterval = 0
    /// Where the loaded sound comes from, for the title bar.
    private(set) var source = "LOCAL"
    /// The phone's own charge, 0 to 1, for the battery in the title bar.
    private(set) var battery = 1.0
    var owned: [Track] {
        didSet {
            guard owned != oldValue else { return }
            mates = AlbumMates(owned)
            indexed = nil
            offerWatchSoon()
        }
    }
    /// Which songs belong to one album, for lending each other a cover.
    @ObservationIgnored private var mates = AlbumMates([])
    var demo: [Track]
    var notice = "" {
        didSet { notices += 1 }
    }
    /// Goes up with each notice, so the same one given again is shown again.
    private(set) var notices = 0
    var showFileImporter = false
    var showFolderImporter = false
    var importAsAudiobook = false

    /// What the music menus list. Downloaded podcast episodes and audiobooks are owned files as well,
    /// but they belong under Podcasts and Audiobooks and stay out of Music menus, search, and playlists.
    /// A song held more than once, as two files or as a file and in the iTunes library, is listed
    /// once. The other copies stay in the library, and `resolve` still finds them.
    var tracks: [Track] {
        guard navigation.collection == .owned else { return demo }
        let apple = navigation.settings.mediaLibrary ? appleLibrary.tracks : []
        let held = podcasts.heldCount
        // The same list is handed out until what it is made from changes, so pages that sort the
        // library sort it once. Comparing lists that have not changed costs nothing.
        if let memo = tracksMemo, memo.owned == owned, memo.apple == apple, memo.held == held { return memo.value }
        let files = owned.filter { !podcasts.holds($0.id) && !$0.isAudiobook }
        let copies = SongCopies(files + apple)
        tracksMemo = (owned, apple, held, copies.listed, copies)
        return copies.listed
    }
    @ObservationIgnored private var tracksMemo: (owned: [Track], apple: [Track], held: Int, value: [Track], copies: SongCopies)?

    /// The songs held more than once among those the music menus list, found as the list is made.
    private var songCopies: SongCopies {
        guard navigation.collection == .owned else { return .none }
        _ = tracks
        return tracksMemo?.copies ?? .none
    }

    /// The same among the listener's own, whichever collection is on screen.
    private var ownedCopies: SongCopies {
        navigation.collection == .owned ? songCopies : SongCopies(owned.filter { !podcasts.holds($0.id) && !$0.isAudiobook })
    }

    /// All owned audiobook tracks (imported `.m4b` files, `Audiobooks/` folders, and iTunes audiobooks).
    var audiobookTracks: [Track] {
        let files = owned.filter { !podcasts.holds($0.id) && $0.isAudiobook }
        return navigation.settings.mediaLibrary ? files + appleLibrary.audiobooks : files
    }

    /// Grouped audiobooks for the Audiobooks menu.
    var audiobooks: [Audiobook] {
        groupAudiobooks(audiobookTracks)
    }

    /// The track the display is on, wherever it comes from: the list being played, the music
    /// on screen, an audiobook, an episode, or a file fetched from Nextcloud.
    var shownTrack: Track? {
        resolve(navigation.selectedTrackID) ?? tracks.first
    }

    private func resolve(_ id: TrackID?) -> Track? {
        guard let id else { return nil }
        if let found = queueForNextPlay?.first(where: { $0.id == id }) ?? queue?.first(where: { $0.id == id }) { return found }
        if let found = tracks.first(where: { $0.id == id }) { return found }
        if let found = audiobookTracks.first(where: { $0.id == id }) { return found }
        if let found = cloudTracks[id.rawValue]?.track { return found }
        if let found = serverTracks[id.rawValue]?.track { return found }
        if let found = radioTracks[id.rawValue]?.track { return found }
        if let found = streams[id.rawValue]?.track { return found }
        if let found = appleLibrary.track(for: id) { return found }
        return owned.first { $0.id == id } ?? demo.first { $0.id == id }
    }

    init() {
        let support = try? FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )
        let root = (support ?? FileManager.default.temporaryDirectory).appendingPathComponent("1Pod", isDirectory: true)
        // Without a place to keep it, or when it cannot be opened, the library is not quietly
        // replaced by a temporary one that would be lost: see `libraryOpened`.
        let opened = support == nil ? nil : try? LibraryStore(root: root)
        let store = opened ?? LibraryStore.inMemory()
        let engine = AVPlayerEngine()
        self.store = store
        self.libraryOpened = opened != nil
        self.extras = Extras(root: root)
        self.soundCheck = SoundCheck(root: root)
        self.podcasts = PodcastLibrary(root: root)
        self.lookup = Lookup(root: root)
        self.radio = RadioDirectory(root: root)
        self.books = BookServer(root: root)
        self.historyFile = root.appendingPathComponent("history.json")
        self.queueFile = root.appendingPathComponent("queue.json")
        self.mixesFile = root.appendingPathComponent("mixes.json")
        self.keptMixes = DailyMixes.read(try? Data(contentsOf: mixesFile))
        self.playlistsFile = root.appendingPathComponent("playlists.json")
        self.watchFile = root.appendingPathComponent("watch.json")
        if let data = try? Data(contentsOf: watchFile), let saved = try? JSONDecoder().decode(WatchChoice.self, from: data) {
            self.watchPicks = saved.picks
        }
        self.resumeFile = root.appendingPathComponent("episodes.json")
        if let data = try? Data(contentsOf: resumeFile), let saved = try? JSONDecoder().decode(ResumePoints.self, from: data) {
            self.resumePoints = saved
        }
        if let data = try? Data(contentsOf: playlistsFile), let saved = try? JSONDecoder().decode(UserPlaylists.self, from: data) {
            self.playlists = saved
        }
        self.bookmarksFile = root.appendingPathComponent("audiobooks.json")
        if let data = try? Data(contentsOf: historyFile), let saved = try? JSONDecoder().decode(PlayHistory.self, from: data) {
            self.history = saved
        }
        if let data = try? Data(contentsOf: bookmarksFile), let saved = try? JSONDecoder().decode(AudiobookBookmarks.self, from: data) {
            self.bookmarks = saved
        }
        self.engine = engine
        self.playback = PlaybackController(engine: engine)
        let directory = Bundle.main.url(forResource: "orbit", withExtension: "flac")?.deletingLastPathComponent()
            ?? Bundle.main.bundleURL
        let demoTracks = DemoCatalog.tracks(audioDirectory: directory)
        let ownedTracks = (try? store.ownedTracks()) ?? []
        self.audioDirectory = directory
        self.demo = demoTracks
        let labelled = Self.labelled(ownedTracks, by: podcasts)
        self.owned = labelled
        self.mates = AlbumMates(labelled)
        let settings = (try? store.loadSettings()) ?? PlayerSettings()
        let checkpoint = try? store.loadCheckpoint()
        var launchOwned = ownedTracks
        if settings.mediaLibrary, appleLibrary.isAuthorized,
           let checkpoint, checkpoint.collection == .owned, checkpoint.trackID.isFromMediaLibrary,
           let restoredMedia = appleLibrary.loadSingle(trackID: checkpoint.trackID, allowCloud: settings.appleMusicCloud) {
            launchOwned.append(restoredMedia)
        }
        let shows = podcasts
        self.navigation = NavigationState.launch(
            demo: demoTracks,
            owned: launchOwned,
            savedCollection: try? store.loadCollection(),
            checkpoint: checkpoint,
            settings: settings,
            isEpisode: { shows.holds($0.id) }
        )
        engine.resolveMediaItems = { [weak self] pid in
            self?.cloudQueueItems(startingAt: pid) ?? []
        }
        engine.gainFor = { [weak self] url in
            MainActor.assumeIsolated {
                guard let self, self.navigation.settings.soundCheck else { return 1 }
                return self.soundCheck.gain(for: url)
            }
        }
        engine.equalizer = settings.equalizer
        engine.onExternalItemChange = { [weak self] pid in
            MainActor.assumeIsolated { self?.appleMusicTrackAdvanced(to: pid) }
        }
        // Only pick up where it left off when that track is in the collection on screen.
        // Otherwise the display would name one track while another one played.
        if var checkpoint, checkpoint.collection == navigation.collection,
           var track = track(checkpoint.trackID, in: checkpoint.collection), var url = fileURL(track) {
            // A book's bookmark is saved while it plays and when the app goes to the background. The
            // general place may be older, so for a book the bookmark says where to come back to.
            if track.isAudiobook, let marked = bookPlace(for: track, in: checkpoint.collection), let markedURL = fileURL(marked.track) {
                track = marked.track
                url = markedURL
                checkpoint = PlaybackCheckpoint(collection: checkpoint.collection, trackID: track.id, position: marked.position, wasPlaying: false)
                navigation.selectedTrackID = track.id
            }
            engine.setRate(rate(for: track))
            try? playback.restore(checkpoint, track: track, url: url)
            if let feed = podcasts.show(of: track.id) {
                queue = episodeTracks(of: feed)
            } else if track.isAudiobook {
                let key = audiobookKey(for: track)
                if let book = audiobooks.first(where: { $0.key == key }) { queue = book.tracks }
                loadChapters(for: track)
            } else if let data = try? Data(contentsOf: queueFile) {
                lastQueue = try? JSONDecoder().decode(SavedQueue.self, from: data)
                bringBackQueue()
            }
        }
        // Told on the main queue, and acted on there and then. In the background every moment
        // with no sound is one in which the phone may put the app to sleep.
        engine.onEnded = { [weak self] in
            MainActor.assumeIsolated { self?.trackEnded() }
        }
        engine.onChange = { [weak self] in
            MainActor.assumeIsolated { self?.refreshPlayback() }
        }
        engine.following = { [weak self] in
            MainActor.assumeIsolated { self?.fileToFollow() }
        }
        soundCheck.onMeasured = { [weak self] url in
            guard let self, self.engine.loadedURL == url, let track = self.playback.track, self.isChecked(track) else { return }
            self.engine.setGain(self.soundCheck.gain(for: url))
        }
        engine.onStreamTitle = { [weak self] title in
            MainActor.assumeIsolated {
                guard let self else { return }
                let said = (title ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                guard said != self.radioTitle else { return }
                // A station does not end, but its song has when it names the next.
                if !said.isEmpty, !self.radioTitle.isEmpty, self.sleep.trackEnded() { self.remotePause() }
                self.radioTitle = self.playback.track?.id.isRadio == true || title == nil ? said : ""
                self.publishNowPlaying()
            }
        }
        haptics.strength = Float(settings.hapticStrength.scale)
        extras.onGameEvent = { [weak self] feedback in self?.feel(feedback) }
        extras.quiz.songs = { [weak self] in
            // Songs that are on the phone: a stream takes too long to begin.
            self?.tracks.filter { $0.available && !$0.id.isFromAppleMusic }.map(QuizSong.init) ?? []
        }
        extras.quiz.place = { [weak self] id in self?.resolve(id).flatMap { self?.fileURL($0) } }
        extras.quiz.onSound = { [weak self] starts in
            guard let self else { return }
            // What was playing waits while the quiz plays songs of its own, and then goes on.
            if starts, self.playback.engine.isPlaying {
                self.waitsForQuiz = true
                self.remotePause()
            } else if !starts, self.waitsForQuiz {
                self.waitsForQuiz = false
                self.remotePlay()
            }
        }
        podcasts.onDownloaded = { [weak self] episode, show, file, asked in self?.adopt(episode, from: show, file: file, asked: asked) }
        podcasts.onRefreshed = { [weak self] show in self?.fetchNew(of: show) }
        podcasts.onLabelsChanged = { [weak self] in
            guard let self else { return }
            self.owned = Self.labelled(self.owned, by: self.podcasts)
        }
        lookup.onArrival = { [weak self] in self?.publishNowPlaying() }
        server.onArrival = { [weak self] in self?.publishNowPlaying() }
        archive.onArrival = { [weak self] in self?.publishNowPlaying() }
        appleLibrary.onArrival = { [weak self] in self?.publishNowPlaying() }
        podcasts.onCover = { [weak self] in self?.publishNowPlaying() }
        appleLibrary.onChange = { [weak self] scan, userRequested in
            self?.mediaLibraryUpdated(scan, userRequested: userRequested)
        }
        // The home menu has a Music server row while the listener is signed in to one.
        navigation.settings.server = server.account != nil
        server.onAccountChange = { [weak self] in
            guard let self else { return }
            self.navigation.settings.server = self.server.account != nil
            try? self.store.saveSettings(self.navigation.settings)
            if self.server.account != nil, case .server(let place, _) = self.navigation.page { self.server.list(place) }
        }
        lyrics.onConnect = { [weak self] server in self?.turnOnLyrics(server) }
        podcasts.onFailed = { [weak self] episode in
            self?.notice = "Could not download \(episode.title)."
        }
        screenBrightness = Double(UIScreen.main.brightness)
        NotificationCenter.default.addObserver(
            forName: UIScreen.brightnessDidChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.screenBrightness = Double(UIScreen.main.brightness) }
        }
        for name in [UIApplication.didEnterBackgroundNotification, UIApplication.willEnterForegroundNotification] {
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    if name == UIApplication.didEnterBackgroundNotification {
                        self.recordBookProgress(force: true)
                        self.keepPlayingBookInStep()
                        // The place is kept, in case the app is closed while it is away.
                        self.playback.remember()
                        try? self.store.saveCheckpoint(self.playback.checkpoint)
                    } else if name == UIApplication.willEnterForegroundNotification {
                        self.handleMediaLibraryForeground()
                        self.offerWatchSoon()
                        self.catchUp()
                    }
                    self.refreshPlayback()
                    self.gate.reset()
                    self.publishNowPlaying()
                }
            }
        }
        UIDevice.current.isBatteryMonitoringEnabled = true
        readBattery()
        NotificationCenter.default.addObserver(
            forName: UIDevice.batteryLevelDidChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.readBattery() }
        }
        system.install { [weak self] command in
            Task { @MainActor in self?.handleSession(command) }
        }
        watch.onCommand = { [weak self] command in
            switch command {
            case .toggle: self?.handleSession(.remoteToggle)
            case .next: self?.handleSession(.remoteNext)
            case .previous: self?.handleSession(.remotePrevious)
            case .ask: break
            }
        }
        watch.nowPlaying = { [weak self] in
            guard let self, let track = self.playback.track ?? self.currentTrack else { return nil }
            let shown = self.info(for: track)
            return (shown.title, shown.artist, self.playback.engine.isPlaying)
        }
        watch.onReady = { [weak self] in self?.offerWatchSoon() }
        watch.start()
        publishNowPlaying()
        refreshLinks()
        refreshPlayback()
        // Copies left by imports that were cut short. Nothing is at work yet.
        try? FileManager.default.removeItem(at: Self.importScratch)
        if settings.mediaLibrary, appleLibrary.isAuthorized {
            appleLibrary.start(includeCloud: settings.appleMusicCloud, userRequested: false)
        }
        fillCovers()
        if !libraryOpened { notice = Self.unopenedNotice }
        catchUp()
    }

    /// What is seen to by itself when the app is opened or comes back: new episodes, places in the
    /// server's books, and files dropped in the app's folder.
    private func catchUp() {
        guard libraryOpened else { return }
        freshenPodcasts()
        keepBooksInStep()
        takeDroppedFiles()
    }

    private static let unopenedNotice = "Could not open your library. Close 1Pod and open it again to retry."

    /// Whether something can be added to the library. When it could not be opened, nothing is:
    /// the empty one standing in keeps nothing, and the work would be lost. The listener is told.
    func canAddToLibrary() -> Bool {
        if !libraryOpened { notice = Self.unopenedNotice }
        return libraryOpened
    }

    static var importScratch: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("1Pod-import", isDirectory: true)
    }

    /// Reading and copying whole files happens here, never on the main thread.
    nonisolated static func offMain<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
        await Task.detached(priority: .userInitiated) { work() }.value
    }

    /// Copies one picked file to the scratch folder and reads its tags and cover from the copy.
    /// `take` skips the copy for a file that is already the app's own to move. Given the folder
    /// that was picked, a song with no picture of its own takes the cover lying beside it.
    nonisolated static func stage(_ file: URL, into scratch: URL, take: Bool = false, pickedFolder: URL? = nil) -> Result<StagedFile, Error> {
        Result {
            let copy = take ? file : try stageCopy(of: file, into: scratch)
            var tags = readTags(file: copy)
            if tags.artwork == nil, let pickedFolder { tags.artwork = folderArtwork(for: file, within: pickedFolder) }
            tags.artwork = tags.artwork.map { shrunkCover($0) }
            return StagedFile(copy: copy, tags: tags)
        }
    }

    /// Songs the library has no cover for and has not looked for one in are read again, in the
    /// background and one at a time, for their cover and for names an older version could not
    /// read. It happens once after an update that reads more. Then there is nothing to do.
    private func fillCovers() {
        guard coverJob == nil else { return }
        guard let backlog = try? store.artworkBacklog(), !backlog.isEmpty else {
            prefetchCovers()
            fillDetails()
            return
        }
        coverJob = Task { [weak self] in
            var renamed = 0
            for (count, item) in backlog.enumerated() {
                let tags = await Self.offMain { () -> AudioTags in
                    var tags = readTags(file: item.file)
                    tags.artwork = tags.artwork.map { shrunkCover($0) }
                    return tags
                }
                guard let self, !Task.isCancelled else { return }
                if (try? self.store.settle(tags, for: item.id)) == true { renamed += 1 }
                if tags.artwork != nil { self.lookup.found(coverFor: item.id) }
                if renamed > 0, count % 40 == 39 || count == backlog.count - 1 {
                    renamed = 0
                    self.owned = Self.labelled((try? self.store.ownedTracks()) ?? self.owned, by: self.podcasts)
                }
            }
            self?.coverJob = nil
            self?.prefetchCovers()
            self?.fillDetails()
        }
    }

    /// Songs added before the library kept genres are read once more for their genre and whether
    /// they belong to a compilation, in the background and one at a time. Covers are left alone.
    private func fillDetails() {
        guard detailsJob == nil, let backlog = try? store.detailsBacklog(), !backlog.isEmpty else { return }
        detailsJob = Task { [weak self] in
            var found = 0
            for (count, item) in backlog.enumerated() {
                let tags = await Self.offMain { () -> AudioTags in
                    var tags = readTags(file: item.file)
                    tags.artwork = nil
                    return tags
                }
                guard let self, !Task.isCancelled else { return }
                if (try? self.store.settleDetails(tags, for: item.id)) == true { found += 1 }
                if found > 0, count % 100 == 99 || count == backlog.count - 1 {
                    found = 0
                    self.owned = Self.labelled((try? self.store.ownedTracks()) ?? self.owned, by: self.podcasts)
                }
            }
            self?.detailsJob = nil
        }
    }

    /// With Online lookup on, every album with no cover is looked for, not only the one on screen.
    func prefetchCovers() {
        guard navigation.settings.lookup, let have = try? store.tracksWithArtwork() else { return }
        var seen: Set<String> = []
        var wanted: [(artist: String, album: String)] = []
        for track in owned where !have.contains(track.id) && !podcasts.holds(track.id) && !track.isAudiobook {
            guard let names = coverNames(track), seen.insert(coverCacheKey(artist: names.artist, album: names.album)).inserted,
                  !mates.others(of: track).contains(where: { have.contains($0) })
            else { continue }
            wanted.append(names)
        }
        if navigation.settings.mediaLibrary {
            for track in appleLibrary.tracks where !appleLibrary.hasArtwork(for: track.id) {
                guard let names = coverNames(track), seen.insert(coverCacheKey(artist: names.artist, album: names.album)).inserted else { continue }
                wanted.append(names)
            }
        }
        lookup.prefetch(wanted)
    }

    func send(_ command: NavCommand) {
        if case .extra(.clock) = navigation.page, case .wheel(let steps) = command { return turnSleep(steps) }
        // An open Extras app reads the wheel itself. MENU and play or pause still reach the player.
        if case .extra(let app) = navigation.page, let feedback = extras.handle(app, command) {
            feel(feedback)
            return
        }
        if handleRating(command) { return }
        if handleLyrics(command) { return }
        if case .hold = command, holdOnAppPage() { return }
        if handleAppPages(command) { return }
        let before = navigation
        var listed = tracks
        if case .play = command, let queueForNextPlay { listed += queueForNextPlay }
        let step = reduce(navigation, command, tracks: listed)
        if case .play(let id) = step.effect.transport, queueForNextPlay == nil {
            // A song chosen on an album, an artist, a folder or Songs plays through what that page lists.
            let shown = listedTracks(on: before.page, tracks: listed)
            if shown.contains(where: { $0.id == id }) { queueForNextPlay = shown }
        }
        if step.state.page.screen != before.page.screen {
            // MENU always goes back, also from a page the app opened on with nothing behind it. On
            // the home menu it opens Now Playing, which is forward.
            if case .menu = command, before.page.screen != "home" {
                forward = false
            } else {
                forward = step.state.backStack.count >= before.backStack.count
            }
        }
        navigation = step.state
        if case .hold = command {
            switch navigation.page {
            case .songMenu(let id, _): heldTracks = resolve(id).map { [$0] } ?? []
            case .albumMenu(let key, _): heldTracks = groupAlbums(listed).first { $0.key == key }?.tracks ?? []
            default: break
            }
        }
        if navigation.settings.shuffle != before.settings.shuffle { reorderQueue() }
        engine.equalizer = navigation.settings.equalizer
        if navigation.settings.soundCheck != before.settings.soundCheck { soundCheckChanged() }
        if navigation.settings.audiobookSpeed != before.settings.audiobookSpeed || navigation.settings.podcastSpeed != before.settings.podcastSpeed { speedChanged() }
        if navigation.settings.autoDownload != before.settings.autoDownload { autoDownloadChanged() }
        if navigation.settings.repeatMode != before.settings.repeatMode { systemQueueChanged() }
        haptics.strength = Float(navigation.settings.hapticStrength.scale)
        feel(step.effect.feedback, command: command, moved: step.state != before)
        switch step.effect.present {
        case .some where !canAddToLibrary():
            break
        case .files:
            importAsAudiobook = false
            showFileImporter = true
        case .folder:
            importAsAudiobook = false
            showFolderImporter = true
        case .link: askForLink(.any)
        case nil: break
        }
        refusedPlay = false
        if let transport = step.effect.transport { apply(transport) }
        if case .play = step.effect.transport, refusedPlay {
            // It could not play: the menus stay where it was chosen, on what is playing.
            navigation.page = before.page
            navigation.backStack = before.backStack
            navigation.selectedTrackID = before.selectedTrackID
            navigation.surface = before.surface
        }
        if navigation.settings != before.settings { try? store.saveSettings(navigation.settings) }
        if navigation.collection != before.collection { try? store.saveCollection(navigation.collection) }
        if navigation.collection == .owned, navigation.selectedTrackID == nil {
            navigation.selectedTrackID = tracks.first?.id
        }
        if navigation.collection == .demo, navigation.selectedTrackID == nil {
            navigation.selectedTrackID = demo.first?.id
        }
        if navigation.collection != before.collection {
            queue = nil
            searchLibrary()
        }
        if navigation.page != before.page {
            if case .extra(let app) = before.page { extras.close(app) }
            if case .extra(let app) = navigation.page { extras.open(app) }
            if !navigation.page.isSearch { wantsKeyboard = false }
            if case .nowPlaying = navigation.page {} else {
                rating = false
                lyricsShown = false
            }
            if case .artistInfo(let name) = navigation.page, navigation.settings.lookup { lookup.findArtist(name) }
            if case .cloud(let path, _) = navigation.page { cloud.list(path, fresh: forward) }
            if case .server(let place, _) = navigation.page { server.list(place) }
            if case .bookServer(let place, _) = navigation.page { books.load(place) }
            if case .archive(let shelf, _) = navigation.page { archive.load(shelf) }
            if case .mediaLibrary = navigation.page { appleLibrary.refreshAuthorization() }
            if case .audiobook(let key, _) = navigation.page,
               let book = audiobooks.first(where: { $0.key == key }),
               book.tracks.count == 1, let single = book.tracks.first {
                loadChapters(for: single)
            }
        }
        if step.effect.transport != nil || navigation.selectedTrackID != before.selectedTrackID || navigation.collection != before.collection {
            publishNowPlaying()
        }
        refreshPlayback()
        leaveSeekWhenIdle()
    }

    /// Steps turned on the wheel itself. Kept turning fast in a long list, each takes more rows.
    func wheelSteps(_ steps: Int) {
        let page = navigation.page
        guard isLongList(page) else { return send(.wheel(steps)) }
        send(.wheel(spin.rows(steps: steps, count: rows(for: page).count, at: ProcessInfo.processInfo.systemUptime)))
        showLetter()
    }

    /// Whether a fast wheel runs through this page. Everywhere else a step is always one step.
    private func isLongList(_ page: Page) -> Bool {
        switch page {
        case .nowPlaying, .shelf, .extra, .artistInfo, .about: return false
        default: return !page.isSearch
        }
    }

    /// While a list runs under the wheel its rows go by too fast to read, so the letter they are at
    /// is shown over them, on the pages sorted by name. It goes when the wheel rests.
    private func showLetter() {
        letterIdle?.cancel()
        let page = navigation.page
        guard spin.stride > 1, isSortedByName(page) else {
            letter = nil
            return
        }
        let shown = rows(for: page)
        letter = shown.indices.contains(page.index) ? indexLetter(shown[page.index].title) : nil
        letterIdle = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            if !Task.isCancelled { self?.letter = nil }
        }
    }

    private func isSortedByName(_ page: Page) -> Bool {
        switch page {
        case .songs, .artists, .albums, .compilations, .genres, .genreSongs, .folders: return true
        case .server(let place, _): return place.kind == .artists
        default: return false
        }
    }

    // MARK: Sleep timer

    /// The wheel on Extras › Clock: two steps go on to the next setting, and the time starts again.
    private func turnSleep(_ steps: Int) {
        sleepDebt += steps
        let by = sleepDebt / 2
        guard by != 0 else { return }
        sleepDebt -= by * 2
        let next = sleep.setting.stepped(by: by)
        guard next != sleep.setting else {
            sleepDebt = 0
            return feel(ExtraFeedback.bump)
        }
        sleep.set(next, at: .now)
        feel(ExtraFeedback.tick)
    }

    /// Follows the timer as the sound moves: goes quiet over its last seconds, then stops the music.
    /// `went` is whether it was playing before now. A timer that ran out while nothing played is only
    /// put away, so it does not stop what is started the next day.
    private func followSleep(playing: Bool, went: Bool, at position: TimeInterval) {
        guard playing else { return }
        if sleep.isDue(at: .now) {
            sleep.set(.off, at: .now)
            // The level stays down until something plays again, so nothing is heard of the stop.
            if went { return remotePause() }
        }
        engine.level = Float(sleep.level(at: .now))
        // For a book in one file, the song that ends is the chapter.
        if sleep.setting == .endOfTrack, went, let book = playback.track, let chapters = chaptersCache[book.id],
           playedIntoNextChapter(from: elapsed, to: position, chapters: chapters), sleep.trackEnded() {
            remotePause()
        }
    }

    // MARK: Sound Check

    /// Whether Sound Check is about this track: songs, in files. Speech is made to one loudness already.
    private func isChecked(_ track: Track) -> Bool {
        navigation.settings.soundCheck && !track.isAudiobook && !podcasts.holds(track.id) && !track.id.isRadio
    }

    private func soundCheckChanged() {
        guard let track = playback.track, let url = engine.loadedURL else { return }
        engine.setGain(isChecked(track) ? soundCheck.gain(for: url) : 1)
        measureLoudness(around: playingList.firstIndex { $0.id == track.id }, in: playingList)
    }

    /// Has the song playing and the next one measured, if they have not been.
    private func measureLoudness(around index: Int?, in list: [Track]) {
        guard let index else { return }
        for near in [index, index + 1] where list.indices.contains(near) && isChecked(list[near]) {
            if let url = fileURL(list[near]) { soundCheck.measure(url) }
        }
    }

    // MARK: Lists

    /// The rows a list page shows. The pages in `pageRows` are filled and worked there.
    func rows(for page: Page) -> [LCDRow] {
        if let list = pageRows(page) { return list.map(\.row) }
        switch page {
        case .playlists:
            return playlistsEntries().map(\.row)
        case .genreMixes, .moodMixes:
            return mixLists(on: page).map { LCDRow(title: $0.mix.title, hint: "\($0.tracks.count)") }
        case .mix(let mix, _):
            let list = mixTracks(mix)
            return list.map { LCDRow(title: $0.title, hint: shownArtist($0.artist)) } + (list.isEmpty ? [] : [watchRow(.mix(mix))])
        case .onTheGo:
            return onTheGoEntries().map(\.row)
        case .userPlaylist(let id, _):
            return userPlaylistEntries(id).map(\.row)
        case .songMenu, .albumMenu:
            return songMenuEntries().map(\.row)
        case .addToPlaylist:
            return [LCDRow(title: "New Playlist", hint: "+")] + playlists.sorted.map { LCDRow(title: $0.name, hint: "\(listedSongs($0.items).count)") }
        case .confirmDelete:
            return deleteEntries().map(\.row)
        case .playlist(let kind, _):
            let list = playlistTracks(kind)
            return list.map { LCDRow(title: $0.title, hint: shownArtist($0.artist)) } + (list.isEmpty ? [] : [watchRow(.smart(kind))])
        case .mediaPlaylist(let ref, _):
            return appleLibrary.playlistTracks(id: ref.id).map { LCDRow(title: $0.title, hint: shownArtist($0.artist)) }
        case .mediaLibrary:
            return mediaLibraryEntries().map(\.row)
        case .audiobooks:
            return audiobookMenuEntries().map(\.row)
        case .audiobook(let key, _):
            return audiobookDetailEntries(for: key).map(\.row)
        case .cloud(let path, _):
            return cloudEntries(path).map(\.row)
        case .server(let place, _):
            return serverEntries(place).map(\.row)
        case .icons:
            return Self.icons.map { LCDRow(title: $0.title, hint: $0.set == iconSet ? "✓" : "", thumb: .image(UIImage(named: "IconPreview-\($0.key)"))) }
        case .watch:
            return watchEntries().map(\.row)
        case .podcastSearch, .serverSearch, .search, .radioSearch, .archiveSearch, .artistInfo, .about:
            return []
        default:
            return menuRows(page: page, tracks: tracks, collection: navigation.collection, settings: navigation.settings)
                .map { LCDRow(title: $0.title, hint: $0.hint) }
        }
    }

    /// A downloaded episode's row: a dot when it is new, the time left when it is part heard, a tick when heard.
    func listenHint(_ id: TrackID) -> String {
        switch resumePoints.state(id) {
        case .unplayed: return "●"
        case .inProgress(let left): return left > 0 ? "\(max(1, Int((left / 60).rounded()))) min left" : "▶"
        case .played: return "✓"
        }
    }

    /// Downloaded episodes of a show not heard yet.
    func unheardEpisodes(of feed: String) -> Int {
        (podcasts.episodes[feed] ?? []).compactMap { ownedTrack(for: $0) }.filter { resumePoints.state($0.id) != .played }.count
    }

    func episodeHint(_ episode: PodcastEpisode) -> String {
        if let seconds = episode.duration { return "\(max(1, Int((seconds / 60).rounded()))) min" }
        if let date = episode.published { return date.formatted(.dateTime.day().month(.abbreviated)) }
        return "↓"
    }

    // MARK: Search and playlists

    /// What a search of the library finds. A book is one row, however many files it is.
    enum SearchHit {
        case song(Track)
        case book(Audiobook)
        case episode(Track)
    }

    /// Looks through the songs, then the books and the downloaded episodes, which the music menus
    /// leave out.
    private func searchLibrary() {
        var hits = songIndex.search(songQuery).map(SearchHit.song)
        if navigation.collection == .owned, !songQuery.isEmpty {
            var seen: Set<BookKey> = []
            let books = audiobooks
            for part in SongIndex(tracks: books.flatMap(\.tracks)).search(songQuery, limit: 200) {
                let key = audiobookKey(for: part)
                if seen.insert(key).inserted, let book = books.first(where: { $0.key == key }) { hits.append(.book(book)) }
            }
            hits += SongIndex(tracks: owned.filter { podcasts.holds($0.id) }).search(songQuery, limit: 30).map(SearchHit.episode)
        }
        searchHits = hits
    }

    var searchRows: [LCDRow] {
        searchHits.map { hit in
            switch hit {
            case .song(let track): return LCDRow(title: track.title, hint: shownArtist(track.artist))
            case .book(let book): return LCDRow(title: book.title, hint: "Book")
            case .episode(let track): return LCDRow(title: track.title, hint: "Episode")
            }
        }
    }

    private func choose(_ hit: SearchHit) {
        switch hit {
        case .song(let track): play(track, in: searchHits.compactMap { if case .song(let song) = $0 { return song } else { return nil } })
        case .book(let book): perform(.open(book.key))
        case .episode(let track): play(track, in: podcasts.show(of: track.id).map(episodeTracks) ?? [track])
        }
    }

    /// The song index for the collection on screen. It is rebuilt only when the collection changes.
    private var songIndex: SongIndex {
        let list = tracks
        let key = "\(navigation.collection.rawValue)/\(list.count)/\(list.first?.id.rawValue ?? "")/\(list.last?.id.rawValue ?? "")"
        if let indexed, indexed.key == key { return indexed.index }
        let index = SongIndex(tracks: list)
        indexed = (key, index)
        return index
    }

    /// Days since 1970, from midnight where the phone is.
    private var today: Int { localDay(at: Date(), in: .autoupdatingCurrent) }

    /// The smart playlists and the daily mixes, built once for each day, library and history: the
    /// page is drawn again at every turn of the wheel. A mix is kept in a file the first time it
    /// is drawn on a day, so it is the same list until midnight, whatever is played.
    private var made: MadePlaylists {
        let before = keptMixes
        // What was played and rated on a copy the menus leave out counts for the one they list.
        let value = madeCache.playlists(tracks: tracks, history: history, copies: songCopies.listedAs, day: today, scope: navigation.collection.rawValue, kept: &keptMixes)
        if keptMixes != before, let data = keptMixes.encoded() { try? data.write(to: mixesFile, options: .atomic) }
        return value
    }

    func playlistTracks(_ kind: SmartPlaylist) -> [Track] {
        made.tracks(kind)
    }

    func mixTracks(_ mix: DailyMix) -> [Track] {
        made.tracks(mix)
    }

    /// The mixes listed on the Genre Mixes or the Mood Mixes page.
    private func mixLists(on page: Page) -> [MixList] {
        switch page {
        case .genreMixes: return made.genreMixes
        case .moodMixes: return made.moodMixes
        default: return []
        }
    }

    /// The Playlists page, row by row, with the page each row opens. Lists with nothing in them
    /// are left off. The wheel counts these rows, and the center opens the one it is on.
    private func playlistsEntries() -> [(row: LCDRow, page: Page)] {
        let own = playlists.sorted
        let media = shownMediaPlaylists
        let made = self.made
        return playlistsRows(own: own.count, made: made, media: media.count).map { row in
            switch row {
            case .onTheGo:
                return (LCDRow(title: "On-The-Go", hint: "\(onTheGoSongs.count)"), .onTheGo(index: 0))
            case .own(let place):
                return (LCDRow(title: own[place].name, hint: "\(listedSongs(own[place].items).count)"), .userPlaylist(own[place].id, index: 0))
            case .smart(let kind):
                return (LCDRow(title: kind.title, hint: "\(made.tracks(kind).count)"), .playlist(kind, index: 0))
            case .genreMixes:
                return (LCDRow(title: "Genre Mixes", hint: "›"), .genreMixes(index: 0))
            case .moodMixes:
                return (LCDRow(title: "Mood Mixes", hint: "›"), .moodMixes(index: 0))
            case .media(let place):
                return (LCDRow(title: media[place].ref.title, hint: "\(media[place].trackIDs.count)"), .mediaPlaylist(media[place].ref, index: 0))
            }
        }
    }

    /// Synced or user-built iTunes playlists that hold owned, playable songs on this iPhone.
    private var shownMediaPlaylists: [MediaLibraryPlaylist] {
        guard navigation.collection == .owned, navigation.settings.mediaLibrary else { return [] }
        return appleLibrary.playlists
    }

    /// The list Now Playing counts through and that next and previous walk.
    var playingList: [Track] { queue ?? tracks }

    /// Brings back the list that was playing when the app was closed. The iTunes library is read
    /// a moment after the start, so a list with songs of it is brought back again then.
    private func bringBackQueue() {
        guard let saved = lastQueue else { return }
        lastQueue = nil
        guard !queueChanged, let current = playback.track else { return }
        let library = Dictionary(
            (navigation.collection == .owned ? owned + appleLibrary.tracks : demo).map { ($0.id, $0) },
            uniquingKeysWith: { first, _ in first }
        )
        let back = saved.restored(playing: current.id, from: library)
        if let back {
            queue = back.tracks
            queueSource = back.source
            playback.moved(to: back.index)
        }
        if navigation.settings.mediaLibrary, !appleLibrary.loaded, saved.tracks.contains(where: { $0.isFromMediaLibrary && library[$0] == nil }) {
            lastQueue = saved
        }
        // A list that is not the one playing is let go, so it cannot come back at a later start.
        queueChanged = back == nil && lastQueue == nil
    }

    /// Writes the list down when it has changed, for the next start. Nothing is kept for the whole library.
    private func saveQueue() {
        guard queueChanged || queueRepeats && playback.listIndex != savedIndex else { return }
        queueChanged = false
        lastQueue = nil
        savedIndex = playback.listIndex
        guard let queue else {
            queueRepeats = false
            try? FileManager.default.removeItem(at: queueFile)
            return
        }
        queueRepeats = Set(queue.map(\.id)).count < queue.count
        let saved = SavedQueue(tracks: queue.map(\.id), source: queueSource?.map(\.id), index: savedIndex)
        if let data = try? JSONEncoder().encode(saved) { try? data.write(to: queueFile, options: .atomic) }
    }

    func play(_ track: Track, in list: [Track]) {
        queueForNextPlay = list
        send(.play(track.id))
    }

    /// The listener started something. A start still waiting for a file, a station's list or an
    /// episode's download is let go, so it cannot take over when it arrives.
    @discardableResult
    private func newStart() -> Int {
        startTicket += 1
        pendingStart?.cancel()
        pendingStart = nil
        pendingCloudPath = nil
        tuning?.cancel()
        tuning = nil
        playWhenDownloaded = nil
        return startTicket
    }

    /// Shuffle was switched while a list plays. The song playing goes on; what follows it is the
    /// rest of its list in the new order, or back in the order it was shown.
    private func reorderQueue() {
        guard let current = playback.track, let source = queueSource,
              let shown = source.firstIndex(where: { $0.id == current.id }),
              !source.contains(where: { $0.isAudiobook || podcasts.holds($0.id) || $0.id.isRadio })
        else { return }
        let order = playOrder(source, from: shown, shuffle: navigation.settings.shuffle)
        queue = order.tracks
        playback.moved(to: order.index)
        saveQueue()
        systemQueueChanged()
        publishNowPlaying()
    }

    private func countPlay(of track: Track?) {
        guard let track, countedPlay != track.id else { return }
        countedPlay = track.id
        recordPlay(&history, track: track.id, atMillis: Int64(Date().timeIntervalSince1970 * 1000))
        saveHistory()
        if let streamed = serverTracks[track.id.rawValue] { server.scrobble(streamed.song) }
    }

    /// Counts the track that is playing if at least half of it has been heard. Called whenever
    /// the listener moves on to another track, whichever way they do it.
    private func countIfHeard() {
        if duration > 0, elapsed >= duration / 2 { countPlay(of: playback.track) }
    }

    private func saveHistory() {
        if let data = try? JSONEncoder().encode(history) { try? data.write(to: historyFile, options: .atomic) }
    }

    // MARK: Rating

    /// A song held more than once shows the most stars any copy of it was given.
    func stars(for track: Track?) -> Int {
        guard let track else { return 0 }
        return songCopies.copies(of: track).map { history[$0.id.rawValue]?.rating ?? 0 }.max() ?? 0
    }

    /// On Now Playing the center steps through three states: progress, seek, then stars.
    /// While stars are up, the wheel sets them. They put themselves away after a few seconds.
    private func handleRating(_ command: NavCommand) -> Bool {
        guard case .nowPlaying(let seeking) = navigation.page else {
            rating = false
            return false
        }
        if playback.track?.id.isRadio == true, shownTrack?.id.isRadio == true {
            // A station has nothing to seek in and no stars.
            switch command {
            case .select, .wheel:
                if navigation.settings.haptics { haptics.bump() }
                return true
            default: break
            }
        }
        if rating {
            // The wheel sets the stars. So do the two side buttons, one star at a time.
            var steps = 0
            switch command {
            case .wheel(let turned): steps = turned
            case .previous: steps = -1
            case .next: steps = 1
            default: break
            }
            switch command {
            case .wheel, .previous, .next:
                guard let track = currentTrack else { return true }
                let before = stars(for: track)
                let after = setRating(&history, track: track.id, stars: before + steps)
                // Every copy of the song is given the same stars, so fewer can be set as well as more.
                for copy in songCopies.copies(of: track) where copy.id != track.id { setRating(&history, track: copy.id, stars: after) }
                if after != before {
                    saveHistory()
                    tickFeedback()
                } else if navigation.settings.haptics {
                    haptics.bump()
                }
                leaveRatingWhenIdle()
                return true
            case .select:
                rating = false
                // With Lyrics on, the stars give way to the song's words.
                if let track = currentTrack, lyricsAvailable(for: track) { openLyrics(for: track) }
                pressFeedback()
                return true
            default:
                rating = false
                return false
            }
        }
        if seeking, case .select = command, currentTrack != nil {
            navigation.page = .nowPlaying(seekMode: false)
            rating = true
            pressFeedback()
            leaveRatingWhenIdle()
            return true
        }
        return false
    }

    private func leaveRatingWhenIdle() {
        ratingIdle?.cancel()
        ratingIdle = Task { [weak self] in
            try? await Task.sleep(for: .seconds(5))
            guard !Task.isCancelled else { return }
            self?.rating = false
        }
    }

    // MARK: Lyrics

    /// Whether Now Playing can show this song's lyrics: Lyrics is on, and the song is one the
    /// server is asked about. Stations, episodes, audiobooks and the demo songs have none.
    func lyricsAvailable(for track: Track) -> Bool {
        navigation.settings.lyricsServer != nil && lyricsCanBeAsked(for: track, isEpisode: podcasts.holds(track.id))
    }

    /// True while Now Playing shows lyrics in place of the progress bar and the cover.
    var showsLyrics: Bool {
        guard lyricsShown, case .nowPlaying = navigation.page, let track = shownTrack else { return false }
        return lyricsAvailable(for: track)
    }

    /// What is known about a song's lyrics, for the LCD.
    func lyricsState(for track: Track) -> LyricsServer.State? {
        lyrics.state(for: track)
    }

    /// The line the wheel moved to on this song, if it has been turned since the song came up.
    func lyricsLine(for track: Track) -> Int? {
        lyricsScroll.flatMap { $0.track == track.id ? $0.line : nil }
    }

    private func openLyrics(for track: Track) {
        lyricsShown = true
        lyricsScroll = nil
        wantLyrics(for: track, again: true)
    }

    /// Asks for a song's lyrics when the lyrics screen shows it, and for the next song in the list,
    /// so its words are there when it comes up. Nothing else is asked ahead.
    func wantLyrics(for track: Track, again: Bool = false) {
        guard let server = navigation.settings.lyricsServer, lyricsAvailable(for: track) else { return }
        lyrics.load(track, from: server, again: again)
        let list = playingList
        if let at = list.firstIndex(where: { $0.id == track.id }), list.indices.contains(at + 1) {
            let next = list[at + 1]
            if lyricsAvailable(for: next) { lyrics.load(next, from: server) }
        }
    }

    /// The wheel scrolls the words. Pressing the center goes back to the progress bar. Everything
    /// else does what it does on Now Playing, and a change of song keeps the lyrics up.
    private func handleLyrics(_ command: NavCommand) -> Bool {
        guard lyricsShown else { return false }
        guard case .nowPlaying = navigation.page, let track = currentTrack, lyricsAvailable(for: track) else {
            lyricsShown = false
            return false
        }
        switch command {
        case .wheel(let steps):
            guard case .found(let words)? = lyrics.state(for: track), !words.lines.isEmpty else {
                if navigation.settings.haptics { haptics.bump() }
                return true
            }
            let following = words.isTimed ? currentLyricLine(words, atMillis: playingMillis(of: track)) ?? 0 : 0
            let from = lyricsLine(for: track) ?? following
            let to = min(max(from + steps, 0), words.lines.count - 1)
            lyricsScroll = (track.id, to)
            if to != from { tickFeedback() } else if navigation.settings.haptics { haptics.bump() }
            if words.isTimed { followSongWhenIdle() }
            return true
        case .select:
            lyricsShown = false
            lyricsScroll = nil
            pressFeedback()
            return true
        default:
            return false
        }
    }

    /// Where the song is, in milliseconds, when it is the one loaded. Another song is at its start.
    func playingMillis(of track: Track) -> Int {
        playback.track?.id == track.id ? Int(max(0, elapsed) * 1000) : 0
    }

    private func followSongWhenIdle() {
        lyricsIdle?.cancel()
        lyricsIdle = Task { [weak self] in
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled else { return }
            self?.lyricsScroll = nil
        }
    }

    /// The sheet found a Lyrica server at the address. It is kept with the settings.
    private func turnOnLyrics(_ server: URL) {
        navigation.settings.lyricsServer = server
        try? store.saveSettings(navigation.settings)
        showLyricsSetup = false
    }

    /// Lyrics off: the address is forgotten, and so is every answer kept from the server.
    func turnOffLyrics() {
        navigation.settings.lyricsServer = nil
        try? store.saveSettings(navigation.settings)
        lyrics.forget()
        lyricsShown = false
        lyricsScroll = nil
    }

    // MARK: Night dim

    /// Whether the case and screen are dimmed. Auto follows the phone's own brightness.
    var dimmed: Bool {
        switch navigation.settings.dim {
        case .off: return false
        case .on: return true
        case .auto: return screenBrightness < 0.35
        }
    }

    /// The text the system keyboard is typing into: whichever search is on screen.
    var typedQuery: String {
        get {
            switch navigation.page {
            case .podcastSearch: return podcasts.query
            case .serverSearch: return server.query
            case .radioSearch: return radio.query
            case .archiveSearch: return archive.query
            default: return songQuery
            }
        }
        set {
            switch navigation.page {
            case .podcastSearch: podcasts.query = newValue
            case .serverSearch: server.query = newValue
            case .radioSearch: radio.query = newValue
            case .archiveSearch: archive.query = newValue
            default: songQuery = newValue
            }
        }
    }

    // MARK: Covers

    /// A row as it is drawn: its cover is looked for now, and only for rows on screen.
    func drawn(_ row: LCDRow) -> LCDRow {
        guard case .cover(let ref) = row.thumb else { return row }
        var shown = row
        switch ref {
        case .server(let id): shown.thumb = .image(server.cover(id).image)
        case .track(let id): shown.thumb = .image(cover(for: resolve(id)))
        case .archive(let id): shown.thumb = .image(archive.cover(id))
        case .shelf(let id): shown.thumb = .image(books.cover(id))
        }
        return shown
    }

    /// A song's cover, by one rule however it came in: from Files, a folder, Nextcloud, the music
    /// server, the iTunes library or a podcast. Its own picture comes first. While that is on its
    /// way, or when it has none, a cover another song of the same album has shown stands in, from
    /// whichever source that song came. Last comes one found online, if that is switched on.
    func cover(for track: Track?) -> UIImage? {
        guard let track, track.collection == .owned else { return nil }
        // A station is not an album, so nothing is looked for by its name.
        if track.id.isRadio { return server.cover(radioTracks[track.id.rawValue]?.station.cover).image }
        let names = coverNames(track)
        switch ownCover(for: track) {
        case .ready(let image):
            if let names { lookup.share(image, artist: names.artist, album: names.album) }
            return image
        case .pending:
            return names.flatMap { lookup.cover(artist: $0.artist, album: $0.album, fetch: false) }
        case .none:
            return names.flatMap { lookup.cover(artist: $0.artist, album: $0.album, fetch: navigation.settings.lookup) }
        }
    }

    /// The picture that belongs to the song itself, wherever it came from: inside its file, beside
    /// it in its folder, on the server it streams from, in the iTunes library, or its show's. For
    /// a song in the library with none, the picture of another song of its album.
    private func ownCover(for track: Track) -> CoverState {
        if track.id.isFromMediaLibrary { return appleLibrary.cover(for: track.id) }
        if let streamed = serverTracks[track.id.rawValue] { return server.cover(streamed.song.cover) }
        if let streamed = streams[track.id.rawValue] { return archive.cover(streamed.item.id).map { .ready($0) } ?? .pending }
        if let fetched = cloudTracks[track.id.rawValue] {
            return lookup.embedded(track.id, read: { self.embeddedArt(in: self.cloud.local(fetched.item)) ?? self.cloud.knownFolderCover(for: fetched.item) })
        }
        let own = lookup.embedded(track.id, read: { try? self.store.artwork(for: track.id) })
        guard case .none = own else { return own }
        if let show = podcasts.cover(forTrack: track.id) { return .ready(show) }
        for id in mates.others(of: track) {
            let lent = lookup.embedded(id, read: { try? self.store.artwork(for: id) })
            if case .none = lent { continue }
            return lent
        }
        return .none
    }

    /// Starts decoding or fetching the covers of the songs either side of this one, so a change of
    /// song shows its cover at once.
    private func warmCovers(around index: Int?, in list: [Track]) {
        guard let index else { return }
        for near in [index + 1, index - 1, index + 2] where list.indices.contains(near) {
            _ = cover(for: list[near])
        }
    }

    /// Pages whose rows live in the app, so the wheel is read here instead of in the reducer.
    /// MENU is left to the reducer, which pops the page like any other.
    private func handleAppPages(_ command: NavCommand) -> Bool {
        let steps: Int
        switch command {
        case .wheel(let turned): steps = turned
        case .previous: steps = -1
        case .next: steps = 1
        case .select: steps = 0
        default: return false
        }
        var isSelect = false
        if case .select = command { isSelect = true }
        var turnedWheel = false
        if case .wheel = command { turnedWheel = true }

        if let list = pageRows(navigation.page) {
            let index = navigation.page.index
            if isSelect {
                pressFeedback()
                if list.indices.contains(index) { list[index].press?() }
            } else {
                moveRow(by: steps, count: list.count)
            }
            return true
        }

        switch navigation.page {
        case .podcastSearch(let index):
            let picked = searchInput(
                index: index, steps: steps, isSelect: isSelect, turnedWheel: turnedWheel,
                query: &podcasts.query, key: &podcasts.keyIndex, resultCount: podcasts.results.count
            )
            if let picked, podcasts.results.indices.contains(picked) { openShow(podcasts.results[picked].ref) }
            return true

        case .serverSearch(let index):
            let picked = searchInput(
                index: index, steps: steps, isSelect: isSelect, turnedWheel: turnedWheel,
                query: &server.query, key: &server.keyIndex, resultCount: server.results.count
            )
            guard let picked, server.results.indices.contains(picked) else { return true }
            switch server.results[picked] {
            case .place(let place, _, _): perform(.open(place), on: .root)
            case .song(let song):
                playServer(song, among: server.results.compactMap { if case .song(let song) = $0 { return song } else { return nil } })
            case .station: break
            }
            return true

        case .search(let index):
            let picked = searchInput(
                index: index, steps: steps, isSelect: isSelect, turnedWheel: turnedWheel,
                query: &songQuery, key: &songKey, resultCount: searchHits.count
            )
            if let picked, searchHits.indices.contains(picked) { choose(searchHits[picked]) }
            return true

        case .radioSearch(let index):
            let picked = searchInput(
                index: index, steps: steps, isSelect: isSelect, turnedWheel: turnedWheel,
                query: &radio.query, key: &radio.keyIndex, resultCount: radio.results.count
            )
            if let picked, radio.results.indices.contains(picked) { tune(radio.results[picked], among: radio.results) }
            return true

        case .archiveSearch(let shelf, let index):
            let picked = searchInput(
                index: index, steps: steps, isSelect: isSelect, turnedWheel: turnedWheel,
                query: &archive.query, key: &archive.keyIndex, resultCount: archive.results.count
            )
            if let picked, archive.results.indices.contains(picked) { openArchive(archive.results[picked], on: shelf) }
            return true

        case .playlists(let index):
            let entries = playlistsEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { open(entries[index].page) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .genreMixes(let index), .moodMixes(let index):
            let lists = mixLists(on: navigation.page)
            if isSelect {
                pressFeedback()
                if lists.indices.contains(index) { open(.mix(lists[index].mix, index: 0)) }
            } else {
                moveRow(by: steps, count: lists.count)
            }
            return true

        case .mix(let mix, let index):
            let list = mixTracks(mix)
            if isSelect {
                if list.indices.contains(index) { play(list[index], in: list) } else if index == list.count, !list.isEmpty { pressFeedback(); toggleWatch(.mix(mix)) }
            } else {
                moveRow(by: steps, count: list.isEmpty ? 0 : list.count + 1)
            }
            return true

        case .onTheGo(let index):
            let entries = onTheGoEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .userPlaylist(let id, let index):
            let entries = userPlaylistEntries(id)
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .songMenu, .albumMenu:
            let entries = songMenuEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(navigation.page.index) { perform(entries[navigation.page.index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .addToPlaylist(let index):
            let own = playlists.sorted
            if isSelect {
                pressFeedback()
                let ids = heldTracks.map(\.id)
                let name: String
                if index == 0 {
                    let made = playlists.create()
                    playlists.add(ids, to: made.id)
                    name = made.name
                } else if own.indices.contains(index - 1) {
                    playlists.add(ids, to: own[index - 1].id)
                    name = own[index - 1].name
                } else {
                    return true
                }
                savePlaylists()
                notice = "Added to \(name)"
                leaveMenu()
            } else {
                moveRow(by: steps, count: 1 + own.count)
            }
            return true

        case .confirmDelete(let index):
            let entries = deleteEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .playlist(let kind, let index):
            let list = playlistTracks(kind)
            if isSelect {
                if list.indices.contains(index) { play(list[index], in: list) } else if index == list.count, !list.isEmpty { pressFeedback(); toggleWatch(.smart(kind)) }
            } else {
                moveRow(by: steps, count: list.isEmpty ? 0 : list.count + 1)
            }
            return true

        case .mediaPlaylist(let ref, let index):
            let list = appleLibrary.playlistTracks(id: ref.id)
            if isSelect {
                if list.indices.contains(index) { play(list[index], in: list) }
            } else {
                moveRow(by: steps, count: list.count)
            }
            return true

        case .mediaLibrary(let index):
            let entries = mediaLibraryEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .audiobooks(let index):
            let entries = audiobookMenuEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .audiobook(let key, let index):
            let entries = audiobookDetailEntries(for: key)
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action, in: key) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .artistInfo(let name):
            if isSelect, navigation.settings.lookup { lookup.findArtist(name, again: true) }
            return true

        case .icons(let index):
            if isSelect {
                pressFeedback()
                if Self.icons.indices.contains(index) { useIcon(Self.icons[index].set) }
            } else {
                moveRow(by: steps, count: Self.icons.count)
            }
            return true

        case .watch(let index):
            let entries = watchEntries()
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index), let pick = entries[index].pick {
                    takeOffWatch(pick)
                } else if entries.indices.contains(index), entries[index].all {
                    watchPicks = []
                    saveWatch()
                    notice = "Taken everything off Apple Watch"
                }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .server(let place, let index):
            let entries = serverEntries(place)
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action, on: place) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        case .cloud(let path, let index):
            let entries = cloudEntries(path)
            if isSelect {
                pressFeedback()
                if entries.indices.contains(index) { perform(entries[index].action, in: path) }
            } else {
                moveRow(by: steps, count: entries.count)
            }
            return true

        default:
            return false
        }
    }

    /// One wheel event on a search page. Row 0 is the key strip and the rows after it are results.
    /// Returns the result that was chosen, if the center was pressed on one.
    private func searchInput(
        index: Int, steps: Int, isSelect: Bool, turnedWheel: Bool,
        query: inout String, key: inout Int, resultCount: Int
    ) -> Int? {
        if index == 0 {
            if isSelect {
                SearchKeys.type(SearchKeys.all[key], into: &query)
                pressFeedback()
            } else if turnedWheel {
                let count = SearchKeys.all.count
                key = ((key + steps) % count + count) % count
                tickFeedback()
            } else if steps < 0 {
                SearchKeys.type("⌫", into: &query)
                pressFeedback()
            } else if resultCount > 0 {
                wantsKeyboard = false
                navigation.page = navigation.page.replacingIndex(1)
                pressFeedback()
            }
            return nil
        }
        if isSelect {
            pressFeedback()
            return index - 1
        }
        // Turning up past the first result goes back to the keys.
        let next = min(max(index + steps, 0), resultCount)
        if next != index {
            navigation.page = navigation.page.replacingIndex(next)
            tickFeedback()
        } else if navigation.settings.haptics {
            haptics.bump()
        }
        return nil
    }

    /// A result row was touched. The row is highlighted directly: while the key strip has the
    /// wheel, a turn would move along the keys and the press would type a letter.
    func pickSearchResult(_ slot: Int) {
        guard navigation.page.isSearch, slot >= 0 else { return }
        wantsKeyboard = false
        navigation.page = navigation.page.replacingIndex(slot + 1)
        selectShown()
    }

    /// A touch on a row: the highlight moves there, and once that has been seen, the center is pressed.
    func tapRow(_ index: Int) {
        let steps = index - navigation.page.index
        if steps != 0 { send(.wheel(steps)) }
        selectShown()
    }

    /// Presses the center a moment later, so the page that leaves leaves with its highlight in place.
    private func selectShown() {
        let page = navigation.page
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(40))
            guard let self, self.navigation.page == page else { return }
            self.send(.select)
        }
    }

    /// The system keyboard finished a query: move to the results.
    func submitSearch() {
        wantsKeyboard = false
        let found: Int
        switch navigation.page {
        case .podcastSearch: found = podcasts.results.count
        case .serverSearch: found = server.results.count
        case .search: found = searchHits.count
        case .radioSearch: found = radio.results.count
        case .archiveSearch: found = archive.results.count
        default: return
        }
        if found > 0 { navigation.page = navigation.page.replacingIndex(1) }
    }

    func open(_ page: Page) {
        forward = true
        navigation.backStack.append(navigation.page)
        navigation.page = page
    }

    /// Opens a page once it has something to show, or after a quarter of a second. A server that
    /// is near answers in less, and its list is there when the page slides in.
    func openWhenReady(_ page: Page, ready: @escaping @MainActor () -> Bool) {
        opening?.cancel()
        guard !ready() else {
            open(page)
            return
        }
        let from = navigation.page
        opening = Task { [weak self] in
            let limit = Date.now.addingTimeInterval(0.25)
            while !ready(), Date.now < limit, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(12)) }
            // The listener may have gone elsewhere in the meantime.
            guard let self, !Task.isCancelled, self.navigation.page.screen == from.screen else { return }
            self.open(page)
        }
    }

    func openShow(_ show: PodcastRef) {
        podcasts.refresh(show)
        openWhenReady(.podcastShow(show, index: 0)) { self.podcasts.episodes[show.feed] != nil || self.podcasts.failed.contains(show.feed) }
    }

    private func moveRow(by steps: Int, count: Int) {
        guard steps != 0, count > 0 else { return }
        let index = navigation.page.index
        let next = min(max(index + steps, 0), count - 1)
        if next != index {
            navigation.page = navigation.page.replacingIndex(next)
            tickFeedback()
        } else if navigation.settings.haptics {
            haptics.bump()
        }
    }

    private func tickFeedback() {
        if navigation.settings.haptics { haptics.tick() }
        if navigation.settings.clicks { haptics.click() }
    }

    private func pressFeedback() {
        if navigation.settings.haptics { haptics.release() }
        if navigation.settings.clicks { haptics.click() }
    }

    /// The owned track for an episode, if it was downloaded and its file is still there.
    func ownedTrack(for episode: PodcastEpisode) -> Track? {
        guard let id = podcasts.trackID(for: episode) else { return nil }
        return owned.first { $0.id == id && $0.available }
    }

    /// Plays an episode, and on through the list it was chosen from. One that is not on the phone
    /// is downloaded first.
    func play(_ episode: PodcastEpisode, from show: PodcastRef, in list: [Track]) {
        if let track = ownedTrack(for: episode) {
            play(track, in: list.contains { $0.id == track.id } ? list : [track])
            return
        }
        // The episode chosen last plays when it arrives, also one chosen again while it is on its
        // way. Asked for twice, it is still downloaded once. Anything started meanwhile wins.
        guard canAddToLibrary() else { return }
        newStart()
        playWhenDownloaded = episode.id
        podcasts.download(episode, from: show)
        notice = podcasts.isWaiting(episode) ? "\(episode.title) is in line to download." : "Downloading \(episode.title)"
    }

    /// A finished download becomes an owned file in the library, under Podcasts and the show's name.
    /// One nobody asked for says nothing.
    private func adopt(_ episode: PodcastEpisode, from show: PodcastRef, file: URL, asked: Bool) {
        let folder = episodeFileName(title: show.title, audio: URL(fileURLWithPath: "show.mp3")).dropLast(4)
        let path = "Podcasts/\(folder)/\(episodeFileName(title: episode.title, audio: episode.audio))"
        let modified = Int64((episode.published ?? Date()).timeIntervalSince1970 * 1000)
        // The download is the app's own file, so the library takes it without copying it.
        let report = (try? store.import([ImportSource(relativePath: path, modifiedAtMillis: modified, fileURL: file, staged: true)])) ?? ImportReport(results: [])
        guard let id = report.added.first ?? report.duplicates.first else {
            if asked { notice = "Could not keep \(episode.title). \(importNotice(report))" }
            return
        }
        podcasts.remember(episode, as: id, from: show)
        reloadOwned()
        if asked { notice = "Downloaded \(episode.title)" }
        guard playWhenDownloaded == episode.id, let track = owned.first(where: { $0.id == id }) else { return }
        switch navigation.page {
        case .podcastShow(let open, _) where open.feed == show.feed:
            play(track, in: episodeTracks(of: show.feed))
        case .latestEpisodes:
            play(track, in: latestOnPhone)
        default:
            return
        }
        playWhenDownloaded = nil
    }

    /// Reads the library again after something was added to it or taken out.
    func reloadOwned() {
        owned = Self.labelled((try? store.ownedTracks()) ?? owned, by: podcasts)
    }

    /// Gives downloaded episodes their show's name and author, in place of "Unknown artist".
    private static func labelled(_ tracks: [Track], by podcasts: PodcastLibrary) -> [Track] {
        tracks.map { track in
            guard let label = podcasts.label(for: track.id) else { return track }
            return episodeTrack(track, title: label.title, show: label.show)
        }
    }

    /// The downloaded episodes of a show, newest first. Next and previous move through these.
    func episodeTracks(of feed: String) -> [Track] {
        (podcasts.episodes[feed] ?? []).compactMap { ownedTrack(for: $0) }
    }

    /// The episodes that were downloaded from a show, which go when it does. Another show can list
    /// the same ones, and those it brought are its own.
    func downloads(of feed: String) -> [Track] {
        owned.filter { podcasts.show(of: $0.id) == feed }
    }

    // MARK: Song menu, playlists and deleting

    private enum SongAction {
        case play(Track, in: [Track])
        case playNext
        case addToOnTheGo
        case addToPlaylist
        case remove(from: String?, at: Int)
        case askDelete
        case saveOnTheGo
        case clearOnTheGo
        case rename(String)
        case askDeletePlaylist(String)
        case markPlayed(Bool)
        case markFinished(Bool)
        case confirm
        case cancel
        case toggleWatch(WatchPick)
        case cycleSleep
        case startMix(Track)
        case keepStation(ServerStation)
        case cycleSpeed(Track)
    }

    /// What the Delete page is about: songs to take off the phone, a playlist, something named in
    /// Storage, or a podcast with all its episodes.
    enum Deletion {
        case songs([Track])
        case playlist(String)
        case named([Track], String)
        case show(PodcastRef)
    }

    func askToDelete(_ what: Deletion) {
        pendingDeletion = what
        open(.confirmDelete(index: 0))
    }

    /// A song that can be kept in a playlist: in the library, as a file or from the iTunes
    /// library. Songs streamed from a server or fetched from Nextcloud are not kept.
    private func listable(_ track: Track) -> Bool {
        track.collection == .owned && !track.id.isFromServer && !track.id.isRadio && cloudTracks[track.id.rawValue] == nil
    }

    /// A song that is the app's own file, which can be taken off the phone. The iTunes library's are not.
    private func deletable(_ track: Track) -> Bool {
        listable(track) && !track.id.isFromMediaLibrary
    }

    /// The songs a playlist lists that can still be found, with their place in it. A song from the
    /// iTunes library is found again after it was downloaded or offloaded, which changes its id.
    private func listedSongs(_ items: [String]) -> [(place: Int, track: Track)] {
        items.enumerated().compactMap { place, raw in
            guard let id = TrackID(rawValue: raw) else { return nil }
            if let found = resolve(id), listable(found) { return (place, found) }
            if let pid = mediaLibraryPersistentID(for: id), let found = appleLibrary.track(forPersistentID: pid) { return (place, found) }
            return nil
        }
    }

    private var onTheGoSongs: [(place: Int, track: Track)] { listedSongs(playlists.onTheGo) }

    private func onTheGoEntries() -> [(row: LCDRow, action: SongAction)] {
        let songs = onTheGoSongs
        let list = songs.map(\.track)
        var entries: [(row: LCDRow, action: SongAction)] = songs.map { (LCDRow(title: $0.track.title, hint: shownArtist($0.track.artist)), .play($0.track, in: list)) }
        if songs.isEmpty {
            entries.append((LCDRow(title: "Hold the center on a song to add it."), .cancel))
        } else {
            entries.append((watchRow(.onTheGo), .toggleWatch(.onTheGo)))
            entries.append((LCDRow(title: "Save as Playlist", hint: "+"), .saveOnTheGo))
            entries.append((LCDRow(title: "Clear On-The-Go"), .clearOnTheGo))
        }
        return entries
    }

    private func userPlaylistEntries(_ id: String) -> [(row: LCDRow, action: SongAction)] {
        guard let playlist = playlists.list(id) else { return [] }
        let songs = listedSongs(playlist.items)
        let list = songs.map(\.track)
        return songs.map { (LCDRow(title: $0.track.title, hint: shownArtist($0.track.artist)), SongAction.play($0.track, in: list)) }
            + (list.isEmpty ? [] : [(watchRow(.playlist(id)), .toggleWatch(.playlist(id)))])
            + [(LCDRow(title: "Rename", hint: "›"), .rename(id)), (LCDRow(title: "Delete Playlist"), .askDeletePlaylist(id))]
    }

    private func songMenuEntries() -> [(row: LCDRow, action: SongAction)] {
        let held = heldTracks
        guard let first = held.first else { return [] }
        // Opened on Now Playing, the menu is also about how it plays.
        var onNowPlaying = false
        if case .nowPlaying? = navigation.backStack.last { onNowPlaying = true }
        let sleepRow: (row: LCDRow, action: SongAction) = (LCDRow(title: "Sleep Timer", hint: sleep.setting.title), .cycleSleep)
        if first.id.isRadio {
            // A station does not end, so nothing comes after it. What it can be is kept.
            guard let station = radioTracks[first.id.rawValue]?.station else { return onNowPlaying ? [sleepRow] : [] }
            return [(LCDRow(title: radio.saved.holds(station) ? "Remove from Radio" : "Keep in Radio"), .keepStation(station))] + (onNowPlaying ? [sleepRow] : [])
        }
        var entries: [(row: LCDRow, action: SongAction)] = [(LCDRow(title: "Play Next"), .playNext)]
        if held.count == 1, listable(first), !first.isAudiobook, !podcasts.holds(first.id) { entries.append((LCDRow(title: "Start a Mix"), .startMix(first))) }
        if let pick = heldWatchPick() { entries.append((watchRow(pick), .toggleWatch(pick))) }
        if held.allSatisfy(listable) {
            entries.append((LCDRow(title: "Add to On-The-Go"), .addToOnTheGo))
            entries.append((LCDRow(title: "Add to Playlist", hint: "›"), .addToPlaylist))
        }
        // Opened on a playlist's song, the song can be taken out of that playlist.
        if held.count == 1, case .songMenu = navigation.page, let from = navigation.backStack.last {
            switch from {
            case .userPlaylist(let id, let row):
                if let playlist = playlists.list(id) {
                    let songs = listedSongs(playlist.items)
                    if songs.indices.contains(row) { entries.append((LCDRow(title: "Remove from Playlist"), .remove(from: id, at: songs[row].place))) }
                }
            case .onTheGo(let row):
                let songs = onTheGoSongs
                if songs.indices.contains(row) { entries.append((LCDRow(title: "Remove from On-The-Go"), .remove(from: nil, at: songs[row].place))) }
            default: break
            }
        }
        if held.count == 1, let episode = held.first, podcasts.holds(episode.id) {
            let played = resumePoints.state(episode.id) == .played
            entries.append((LCDRow(title: played ? "Mark as Unplayed" : "Mark as Played"), .markPlayed(!played)))
        }
        let book = held.allSatisfy(\.isAudiobook)
        if book, let first = held.first {
            let finished = bookmarks[audiobookKey(for: first).storageKey]?.finished == true
            entries.append((LCDRow(title: finished ? "Mark as Not Finished" : "Mark as Finished"), .markFinished(!finished)))
        }
        if onNowPlaying {
            if let speed = speed(of: first) { entries.append((LCDRow(title: "Speed", hint: speed.title), .cycleSpeed(first))) }
            entries.append(sleepRow)
        }
        if held.allSatisfy(deletable) {
            let title = held.count == 1 ? "Delete from iPhone" : (book ? "Delete Book from iPhone" : "Delete Album from iPhone")
            entries.append((LCDRow(title: title), .askDelete))
        }
        return entries
    }

    private func deleteEntries() -> [(row: LCDRow, action: SongAction)] {
        let what: String
        switch pendingDeletion {
        case .songs(let list) where list.count > 1 && list.allSatisfy(\.isAudiobook): what = "Delete “\(audiobookKey(for: list[0]).title)”"
        case .songs(let list): what = list.count == 1 ? "Delete “\(list[0].title)”" : "Delete \(list.count) songs"
        case .playlist(let id): what = "Delete “\(playlists.list(id)?.name ?? "Playlist")”"
        case .named(let list, let name): return [(LCDRow(title: "Cancel"), .cancel), (LCDRow(title: "Delete \(name)", hint: sizeText(storedBytes(list))), .confirm)]
        case .show(let show):
            let count = downloads(of: show.feed).count
            return [(LCDRow(title: "Cancel"), .cancel), (LCDRow(title: "Remove “\(show.title)”", hint: count == 0 ? "" : count == 1 ? "1 episode" : "\(count) episodes"), .confirm)]
        case nil: return [(LCDRow(title: "Cancel"), .cancel)]
        }
        // Cancel comes first, so a press made without looking keeps everything.
        return [(LCDRow(title: "Cancel"), .cancel), (LCDRow(title: what), .confirm)]
    }

    private func perform(_ action: SongAction) {
        switch action {
        case .play(let track, let list):
            play(track, in: list)
        case .playNext:
            playNext(heldTracks)
            leaveMenu()
        case .addToOnTheGo:
            playlists.addToOnTheGo(heldTracks.map(\.id))
            savePlaylists()
            notice = "Added to On-The-Go"
            leaveMenu()
        case .addToPlaylist:
            open(.addToPlaylist(index: 0))
        case .toggleWatch(let pick):
            toggleWatch(pick)
            if case .songMenu = navigation.page { leaveMenu() } else if case .albumMenu = navigation.page { leaveMenu() }
        case .cycleSleep:
            sleep.set(sleep.setting.next, at: .now)
        case .cycleSpeed(let track):
            if track.isAudiobook {
                navigation.settings.audiobookSpeed = navigation.settings.audiobookSpeed.next
            } else {
                navigation.settings.podcastSpeed = navigation.settings.podcastSpeed.next
            }
            try? store.saveSettings(navigation.settings)
            speedChanged()
        case .startMix(let track):
            startMix(from: track)
        case .keepStation(let station):
            notice = keepOrLetGo(station) ? "\(station.name) is in Radio" : "Removed \(station.name)"
            leaveMenu()
        case .remove(let list, let place):
            playlists.remove(at: place, from: list)
            savePlaylists()
            leaveMenu()
        case .askDelete:
            askToDelete(.songs(heldTracks))
        case .saveOnTheGo:
            if let saved = playlists.saveOnTheGo() {
                savePlaylists()
                notice = "Saved as \(saved.name)"
                navigation.page = navigation.page.replacingIndex(0)
            }
        case .clearOnTheGo:
            playlists.onTheGo = []
            savePlaylists()
            navigation.page = navigation.page.replacingIndex(0)
        case .rename(let id):
            renameText = playlists.list(id)?.name ?? ""
            renamingPlaylist = id
        case .askDeletePlaylist(let id):
            askToDelete(.playlist(id))
        case .confirm:
            switch pendingDeletion {
            case .songs(let list): deleteFromPhone(list)
            case .playlist(let id):
                let name = playlists.list(id)?.name ?? "Playlist"
                playlists.delete(id)
                savePlaylists()
                notice = "Deleted \(name)"
            case .named(let list, let name):
                deleteFromPhone(list, copies: false, quietly: true)
                notice = "Deleted \(name)"
            case .show(let show):
                pendingDeletion = nil
                leaveMenu()
                remove(show)
                return
            case nil: break
            }
            pendingDeletion = nil
            leaveMenu()
        case .cancel:
            pendingDeletion = nil
            if case .confirmDelete = navigation.page { leaveMenu() }
        case .markPlayed(let played):
            if played { letGo { track in heldTracks.contains { $0.id == track.id } } }
            for track in heldTracks { resumePoints.mark(track.id, played: played, atMillis: Int64(Date.now.timeIntervalSince1970 * 1000)) }
            saveResumePoints()
            leaveMenu()
        case .markFinished(let finished):
            if let first = heldTracks.first {
                let key = audiobookKey(for: first)
                if finished {
                    letGo { $0.isAudiobook && audiobookKey(for: $0) == key }
                    finishBook(first)
                } else {
                    // At its start, rather than with no place: a server the book is from has it as finished.
                    bookmarks[key.storageKey] = AudiobookBookmark(trackID: first.id, position: 0, duration: 0, updatedAtMillis: Int64(Date.now.timeIntervalSince1970 * 1000))
                    saveBookmarks()
                    keepInStep(key.storageKey)
                }
            }
            leaveMenu()
        }
    }

    /// What is marked as heard leaves the player, as its place in there would undo the mark.
    func letGo(_ matches: (Track) -> Bool) {
        guard let track = playback.track, matches(track) else { return }
        emptyPlayer()
        queue = nil
        queueSource = nil
        persistPlayback()
        publishNowPlaying()
    }

    /// Nothing is loaded: no place and no length of the last track are left to show.
    private func emptyPlayer() {
        playback.clear()
        engine.unload()
        navigation.selectedTrackID = nil
    }

    /// What the LCD's title bar says. Pages about one song or playlist name it.
    func title(for page: Page) -> String {
        switch page {
        case .songMenu(let id, _):
            // Held on a book or an album, the menu is about all of it.
            if heldTracks.count > 1, let first = heldTracks.first { return first.isAudiobook ? audiobookKey(for: first).title : first.album }
            return resolve(id)?.title ?? page.title
        case .userPlaylist(let id, _): return playlists.list(id)?.name ?? page.title
        case .episodeMenu(let show, let id, _): return podcasts.episodes[show.feed]?.first { $0.id == id }?.title ?? page.title
        case .confirmDelete: if case .show = pendingDeletion { return "Remove Podcast" } else { return page.title }
        default: return page.title
        }
    }

    /// The name typed for a playlist.
    func finishRename() {
        if let id = renamingPlaylist { playlists.rename(id, to: renameText) }
        renamingPlaylist = nil
        savePlaylists()
    }

    private func savePlaylists() {
        if !watchPicks.isEmpty { offerWatchSoon() }
        if let data = try? JSONEncoder().encode(playlists) { try? data.write(to: playlistsFile, options: .atomic) }
    }

    /// The center held on a song in a list the app fills: a playlist, a search, On-The-Go.
    private func holdOnAppPage() -> Bool {
        let index = navigation.page.index
        if let list = pageRows(navigation.page) {
            guard list.indices.contains(index), let hold = list[index].hold else { return true }
            pressFeedback()
            hold()
            return true
        }
        switch navigation.page {
        case .nowPlaying:
            // A station or an episode plays with the demo songs on the menus as well.
            guard navigation.collection == .demo, let track = currentTrack, track.collection == .owned else { return false }
            heldTracks = [track]
            pressFeedback()
            open(.songMenu(track.id, index: 0))
            return true
        case .radioSearch:
            guard index > 0, radio.results.indices.contains(index - 1) else { return true }
            pressFeedback()
            holdStation(radio.results[index - 1])
            return true
        default: break
        }
        var held: Track?
        switch navigation.page {
        case .playlist(let kind, _):
            let list = playlistTracks(kind)
            held = list.indices.contains(index) ? list[index] : nil
        case .mix(let mix, _):
            let list = mixTracks(mix)
            held = list.indices.contains(index) ? list[index] : nil
        case .mediaPlaylist(let ref, _):
            let list = appleLibrary.playlistTracks(id: ref.id)
            held = list.indices.contains(index) ? list[index] : nil
        case .search:
            guard index > 0, searchHits.indices.contains(index - 1) else { return true }
            switch searchHits[index - 1] {
            case .song(let track), .episode(let track): held = track
            case .book(let book):
                holdBook(book)
                return true
            }
        case .onTheGo:
            let songs = onTheGoSongs
            held = songs.indices.contains(index) ? songs[index].track : nil
        case .userPlaylist(let id, _):
            let songs = listedSongs(playlists.list(id)?.items ?? [])
            held = songs.indices.contains(index) ? songs[index].track : nil
        case .audiobooks:
            let books = shownBooks
            if books.indices.contains(index) { holdBook(books[index]) }
            return true
        default:
            return false
        }
        // The demo songs have no menu. A book or an episode kept beside them does.
        guard let held, held.collection == .owned else { return true }
        heldTracks = [held]
        pressFeedback()
        open(.songMenu(held.id, index: 0))
        return true
    }

    private func holdBook(_ book: Audiobook) {
        guard let first = book.tracks.first else { return }
        heldTracks = book.tracks
        pressFeedback()
        open(.songMenu(first.id, index: 0))
    }

    /// Plays songs that go with one, starting with it. Playing already, the song goes on and the mix
    /// comes after it.
    private func startMix(from seed: Track) {
        mixTurn += 1
        // The copy the menus list stands for every copy of the song.
        let known = songCopies.copies(of: seed).first ?? seed
        let mix = similarSongs(to: known, in: tracks, history: history, day: today, turn: mixTurn)
        guard !mix.isEmpty else {
            notice = "Not enough songs like this one yet."
            return
        }
        leaveMenu()
        if let playing = playback.track, playing.id == seed.id, playback.engine.isPlaying {
            queue = [playing] + mix.dropFirst()
            queueSource = nil
            playback.moved(to: 0)
            saveQueue()
            systemQueueChanged()
            publishNowPlaying()
        } else {
            shuffleForNextPlay = .off
            play(mix[0], in: mix)
        }
        notice = "A mix of \(mix.count) songs, from \(seed.title)"
    }

    /// Takes a podcast off the phone: its episodes, its subscription and all that was kept about it.
    private func remove(_ show: PodcastRef) {
        deleteFromPhone(downloads(of: show.feed), copies: false, quietly: true)
        watchPicks.removeAll { $0 == .podcast(show.feed) }
        saveWatch()
        podcasts.remove(show)
        // Its own pages have nothing to show any more.
        var page = navigation.page
        var stack = navigation.backStack
        while isAbout(show, page), let previous = stack.popLast() { page = previous }
        let count = rows(for: page).count
        if count > 0, page.index >= count { page = page.replacingIndex(count - 1) }
        forward = false
        navigation.backStack = stack
        navigation.page = page
        notice = "Removed \(show.title)"
    }

    private func isAbout(_ show: PodcastRef, _ page: Page) -> Bool {
        switch page {
        case .podcastShow(let open, _), .podcastMenu(let open, _), .episodeMenu(let open, _, _): return open.feed == show.feed
        default: return false
        }
    }

    /// A touch held on a row: the highlight moves there, then the center is held.
    func holdRow(_ index: Int) {
        let steps = index - navigation.page.index
        if steps != 0 { send(.wheel(steps)) }
        send(.hold)
    }

    /// Songs go in after the one playing, in the list it plays from. With nothing playing they start.
    private func playNext(_ list: [Track]) {
        guard !list.isEmpty else { return }
        guard let current = playback.track else {
            play(list[0], in: list)
            return
        }
        var order = queue ?? playingList
        let at = (playback.place(in: order) ?? order.firstIndex { $0.id == current.id } ?? -1) + 1
        order.insert(contentsOf: list, at: min(max(at, 0), order.count))
        queue = order
        // What was added keeps its place if Shuffle is switched afterwards.
        queueSource = nil
        playback.moved(to: at - 1 >= 0 ? at - 1 : nil)
        saveQueue()
        systemQueueChanged()
        notice = list.count == 1 ? "\(list[0].title) plays next" : "\(list.count) songs play next"
        publishNowPlaying()
    }

    /// Takes songs off the phone, with everything kept about them. A song held more than once goes
    /// with all its copies, or the next copy would take its place in the list. Without `copies` only
    /// the files given go, and a copy that stays takes their place in playlists, with their plays
    /// and stars.
    func deleteFromPhone(_ list: [Track], copies: Bool = true, quietly: Bool = false) {
        let shown = list.filter(deletable)
        guard !shown.isEmpty else { return }
        let songCopies = ownedCopies
        var doomed = shown
        var ids = Set(shown.map(\.id))
        if copies {
            for track in shown {
                for copy in songCopies.copies(of: track) where deletable(copy) && ids.insert(copy.id).inserted { doomed.append(copy) }
            }
        } else {
            var stays: [TrackID: TrackID] = [:]
            for track in shown {
                if let kept = songCopies.copies(of: track).first(where: { !ids.contains($0.id) }) { stays[track.id] = kept.id }
            }
            playlists.replace(stays)
            for (gone, kept) in stays { handOver(&history, from: gone, to: kept) }
        }
        let heard = Set(shown.filter { resumePoints.state($0.id) == .played }.map(\.id))
        if let current = playback.track, ids.contains(current.id) { emptyPlayer() }
        let gone = (try? store.delete(doomed.map(\.id))) ?? []
        playlists.forget(ids)
        savePlaylists()
        resumePoints.forget(ids)
        saveResumePoints()
        for id in ids {
            history[id.rawValue] = nil
            podcasts.forget(track: id, heard: heard.contains(id))
        }
        saveHistory()
        queue?.removeAll { ids.contains($0.id) }
        queueSource?.removeAll { ids.contains($0.id) }
        if let current = playback.track, let queue { playback.moved(to: queue.firstIndex { $0.id == current.id }) }
        reloadOwned()
        // Told by the songs the listener chose, not by how many copies each had.
        let deleted = Set(gone)
        let songs = shown.filter { track in deleted.contains(track.id) }
        if !quietly { notice = songs.count == 1 ? "Deleted \(songs[0].title)" : "Deleted \(songs.count) songs" }
        persistPlayback()
        publishNowPlaying()
    }

    /// Back out of a song menu and what it opened, to the list it was opened on.
    func leaveMenu() {
        forward = false
        var page = navigation.page
        var stack = navigation.backStack
        while isMenuFlow(page), let previous = stack.popLast() { page = previous }
        // The list may be shorter now, after a delete or a song taken out.
        let count = rows(for: page).count
        if count > 0, page.index >= count { page = page.replacingIndex(count - 1) }
        navigation.backStack = stack
        navigation.page = page
    }

    private func isMenuFlow(_ page: Page) -> Bool {
        switch page {
        case .songMenu, .albumMenu, .podcastMenu, .episodeMenu, .addToPlaylist, .confirmDelete: return true
        default: return false
        }
    }

    // MARK: Audiobooks

    private enum AudiobookMenuAction {
        case open(BookKey)
        case openFree
        case openServer
        case addFiles
        case addFolder
    }

    private enum AudiobookDetailAction {
        case resume(BookPlace)
        case playPart(Track, at: TimeInterval)
        case toggleWatch
        case nothing
    }

    /// The books as the Audiobooks page lists them: those being read first, the last one on top.
    private var shownBooks: [Audiobook] { booksByUse(audiobooks, bookmarks: bookmarks) }

    private func audiobookMenuEntries() -> [(row: LCDRow, action: AudiobookMenuAction)] {
        var entries: [(LCDRow, AudiobookMenuAction)] = []
        for book in shownBooks {
            let mark = bookmarks[book.key.storageKey]
            let art: LCDRow.Thumb = book.tracks.first.map { .cover(.track($0.id)) } ?? .image(nil)
            entries.append((
                LCDRow(title: book.title, hint: audiobookRowHint(book, bookmark: mark), thumb: art, wholeThumb: true),
                .open(book.key)
            ))
        }
        if books.account != nil { entries.append((LCDRow(title: "Audiobookshelf", hint: "›"), .openServer)) }
        entries.append((LCDRow(title: "Free audiobooks", hint: "›"), .openFree))
        entries.append((LCDRow(title: "Add audiobook", hint: "+"), .addFiles))
        entries.append((LCDRow(title: "Add audiobook folder", hint: "+"), .addFolder))
        return entries
    }

    private func perform(_ action: AudiobookMenuAction) {
        switch action {
        case .open(let key):
            if let book = audiobooks.first(where: { $0.key == key }), book.tracks.count == 1, let single = book.tracks.first {
                loadChapters(for: single)
            }
            keepInStep(key.storageKey)
            open(.audiobook(key, index: 0))
        case .openFree:
            archive.load(.books)
            openWhenReady(.archive(.books, index: 0)) { !self.archive.loading.contains(ArchiveShelf.books.rawValue) }
        case .openServer:
            openBookPlace(.root)
        case .addFiles:
            importAsAudiobook = true
            showFileImporter = true
        case .addFolder:
            importAsAudiobook = true
            showFolderImporter = true
        }
    }

    private func audiobookDetailEntries(for key: BookKey) -> [(row: LCDRow, action: AudiobookDetailAction)] {
        guard let book = audiobooks.first(where: { $0.key == key }), !book.tracks.isEmpty else {
            return [(LCDRow(title: "Book not found"), .nothing)]
        }
        var entries: [(LCDRow, AudiobookDetailAction)] = []
        let place = resumePlace(in: book, bookmark: bookmarks[key.storageKey])
        if let place {
            let clock = formatBookClock(place.position)
            entries.append((LCDRow(title: "Resume", hint: book.tracks.count > 1 ? "Part \(place.part + 1) · \(clock)" : clock), .resume(place)))
        }
        if book.tracks.count == 1, let single = book.tracks.first {
            let chapters = chaptersCache[single.id] ?? []
            if !chapters.isEmpty {
                for chapter in chapters {
                    entries.append((
                        LCDRow(title: chapter.title, hint: formatBookClock(chapter.start)),
                        .playPart(single, at: chapter.start)
                    ))
                }
            } else {
                let label = entries.isEmpty ? "Play" : "Start from beginning"
                let len = expectedDuration(for: single)
                entries.append((
                    LCDRow(title: label, hint: len > 0 ? formatBookClock(len) : single.format.label),
                    .playPart(single, at: 0)
                ))
            }
        } else {
            for (slot, part) in book.tracks.enumerated() {
                let hint = place.map { slot == $0.part ? "▶" : slot < $0.part ? "✓" : part.format.label } ?? part.format.label
                entries.append((LCDRow(title: part.title, hint: hint), .playPart(part, at: 0)))
            }
        }
        entries.append((watchRow(.audiobook(key)), .toggleWatch))
        return entries
    }

    private func perform(_ action: AudiobookDetailAction, in key: BookKey) {
        guard let book = audiobooks.first(where: { $0.key == key }) else { return }
        switch action {
        case .resume(let place):
            guard book.tracks.indices.contains(place.part) else { return }
            // Left a while ago, it goes on a little before, to pick up the thread.
            let back = rewind(since: bookmarks[key.storageKey]?.updatedAtMillis)
            startAudiobook(book.tracks[place.part], in: book.tracks, at: max(0, place.position - back))
        case .playPart(let track, let time):
            startAudiobook(track, in: book.tracks, at: time)
        case .toggleWatch:
            toggleWatch(.audiobook(key))
        case .nothing:
            break
        }
    }

    /// Where the book a track is part of goes on. An iTunes library that has not been read yet has
    /// no books, only the tracks asked for by name, so there the part the bookmark names stands alone.
    private func bookPlace(for track: Track, in collection: CollectionKind) -> (track: Track, position: TimeInterval)? {
        let key = audiobookKey(for: track)
        guard let mark = bookmarks[key.storageKey] else { return nil }
        let book = audiobooks.first { $0.key == key } ?? Audiobook(
            key: key, title: key.title, author: "", tracks: self.track(mark.trackID, in: collection).map { [$0] } ?? []
        )
        return resumePlace(in: book, bookmark: mark).map { (book.tracks[$0.part], $0.position) }
    }

    private func startAudiobook(_ track: Track, in list: [Track], at time: TimeInterval) {
        loadChapters(for: track)
        play(track, in: list)
        // Only the book that started is moved to its place: one that could not play leaves the song playing where it is.
        if time > 0, playback.track?.id == track.id {
            playback.seek(to: time)
            elapsed = time
            persistPlayback()
            publishNowPlaying()
        }
    }

    func activeChapterTitle(for track: Track) -> String? {
        guard track.isAudiobook, let chapters = chaptersCache[track.id], !chapters.isEmpty else { return nil }
        let pos = playback.track?.id == track.id ? elapsed : (bookmarks[audiobookKey(for: track).storageKey]?.position ?? 0)
        guard let idx = chapterIndex(at: pos, in: chapters) else { return nil }
        return chapters[idx].title
    }

    func loadChapters(for track: Track) {
        guard track.isAudiobook, chaptersCache[track.id] == nil, !chapterLoading.contains(track.id),
              let url = fileURL(track), url.isFileURL || url.scheme?.lowercased() == "ipod-library"
        else { return }
        chapterLoading.insert(track.id)
        Task { [weak self] in
            let found: [AudioChapter] = await Self.readChapters(at: url)
            await PageClock.settled()
            guard let self else { return }
            self.chapterLoading.remove(track.id)
            self.chaptersCache[track.id] = found
        }
    }

    nonisolated private static func readChapters(at url: URL) async -> [AudioChapter] {
        let listed = url.isFileURL ? readMP4Chapters(file: url) : []
        // That list holds 255 at most. A book with as many may have more in its chapter track.
        if !listed.isEmpty, listed.count < 255 { return listed }
        let asset = AVURLAsset(url: url)
        var groups = (try? await asset.loadChapterMetadataGroups(bestMatchingPreferredLanguages: Locale.preferredLanguages)) ?? []
        // Chapters in a language the phone is not set to are chapters all the same.
        if groups.isEmpty, let locale = try? await asset.load(.availableChapterLocales).first {
            groups = (try? await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])) ?? []
        }
        guard groups.count > listed.count else { return listed }
        var chapters: [AudioChapter] = []
        for (index, group) in groups.enumerated() {
            let start = group.timeRange.start.seconds
            let dur = group.timeRange.duration.seconds
            guard start.isFinite else { continue }
            var title: String?
            for item in group.items where item.commonKey == .commonKeyTitle {
                if let text = try? await item.load(.stringValue) {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty {
                        title = trimmed
                        break
                    }
                }
            }
            chapters.append(AudioChapter(
                title: title ?? "Chapter \(index + 1)",
                start: max(0, start),
                duration: dur.isFinite ? max(0, dur) : 0
            ))
        }
        chapters.sort { $0.start < $1.start }
        return chapters
    }

    private func recordBookProgress(force: Bool = false) {
        noteEpisode(force: force)
        guard let track = playback.track, track.isAudiobook else { return }
        let now = Date.now
        if !force, now.timeIntervalSince(lastBookmarkSave) < 4 { return }
        let key = audiobookKey(for: track).storageKey
        let pos = playback.engine.position
        let len = playback.engine.duration > 0 ? playback.engine.duration : expectedDuration()
        bookmarks[key] = bookmarkNoting(bookmarks[key], track: track.id, position: pos, duration: len, atMillis: Int64(now.timeIntervalSince1970 * 1000))
        lastBookmarkSave = now
        saveBookmarks()
    }

    func saveBookmarks() {
        if let data = try? JSONEncoder().encode(bookmarks) { try? data.write(to: bookmarksFile, options: .atomic) }
    }

    /// Tells the listener's Audiobookshelf where they are, when the book is one of its.
    private func keepPlayingBookInStep() {
        guard let track = playback.track, track.isAudiobook else { return }
        keepInStep(audiobookKey(for: track).storageKey)
    }

    // MARK: Speech

    /// Books and episodes each have a speed of their own. Music plays as it is.
    private func speed(of track: Track) -> AudiobookSpeed? {
        track.isAudiobook ? navigation.settings.audiobookSpeed : podcasts.holds(track.id) ? navigation.settings.podcastSpeed : nil
    }

    private func rate(for track: Track) -> Float { speed(of: track)?.rate ?? 1 }

    /// The speed shown beside the format on Now Playing, when it is not the normal one.
    func speedBadge(for track: Track) -> String? {
        speed(of: track).flatMap { $0 == .x1_0 ? nil : $0.title }
    }

    private func speedChanged() {
        guard let track = playback.track else { return }
        engine.setRate(rate(for: track))
        publishNowPlaying()
    }

    /// How far a book or an episode steps back when it goes on, by how long ago it was left.
    private func rewind(since millis: Int64?) -> TimeInterval {
        guard navigation.settings.smartRewind, let millis, millis > 0 else { return 0 }
        return smartRewind(after: max(0, Date.now.timeIntervalSince1970 - Double(millis) / 1000))
    }

    /// Where the episode playing is, kept every few seconds and at every change.
    private func noteEpisode(force: Bool = false) {
        guard let track = playback.track, podcasts.holds(track.id) else { return }
        let now = Date.now
        if !force, now.timeIntervalSince(lastEpisodeSave) < 5 { return }
        lastEpisodeSave = now
        let length = playback.engine.duration > 0 ? playback.engine.duration : expectedDuration()
        resumePoints.note(track.id, position: playback.engine.position, duration: length, atMillis: Int64(now.timeIntervalSince1970 * 1000))
        saveResumePoints()
    }

    func saveResumePoints() {
        if let data = try? JSONEncoder().encode(resumePoints) { try? data.write(to: resumeFile, options: .atomic) }
    }

    /// A song that just started: an episode goes on where it was left.
    private func resumeIfEpisode(from previous: TrackID?) {
        guard let track = playback.track, track.id != previous, podcasts.holds(track.id),
              let place = resumePoints.resume(track.id) else { return }
        playback.seek(to: max(0, place - rewind(since: resumePoints.points[track.id.rawValue]?.updatedMillis)))
    }

    /// The last part of a book played to its end.
    private func finishBook(_ track: Track) {
        let key = audiobookKey(for: track)
        let first = audiobooks.first { $0.key == key }?.tracks.first ?? track
        bookmarks[key.storageKey] = AudiobookBookmark(
            trackID: first.id, position: 0, duration: 0,
            updatedAtMillis: Int64(Date.now.timeIntervalSince1970 * 1000), finished: true
        )
        saveBookmarks()
        keepInStep(key.storageKey)
    }

    // MARK: iTunes library

    private enum MediaLibraryAction {
        case connect
        case openSettings
        case openSongs
        case openAudiobooks
        case openPlaylists
        case toggleCloud
        case openMusicApp
        case refresh
        case disconnect
        case note(String)
        case nothing
    }

    private func mediaLibraryEntries() -> [(row: LCDRow, action: MediaLibraryAction)] {
        switch appleLibrary.authorization {
        case .denied:
            var rows: [(LCDRow, MediaLibraryAction)] = [
                (LCDRow(title: "Access denied in Settings"), .openSettings),
                (LCDRow(title: "Open Settings", hint: "›"), .openSettings),
            ]
            if navigation.settings.mediaLibrary {
                rows.append((LCDRow(title: "Disconnect", hint: "Off"), .disconnect))
            }
            return rows
        case .restricted:
            var rows: [(LCDRow, MediaLibraryAction)] = [
                (LCDRow(title: "iTunes library is restricted"), .note("Media & Apple Music access is restricted on this iPhone.")),
            ]
            if navigation.settings.mediaLibrary {
                rows.append((LCDRow(title: "Disconnect", hint: "Off"), .disconnect))
            }
            return rows
        case .notDetermined, .authorized:
            break
        @unknown default:
            break
        }

        guard navigation.settings.mediaLibrary else {
            return [(LCDRow(title: "Connect iTunes library", hint: "›"), .connect)]
        }
        if appleLibrary.loading && !appleLibrary.loaded {
            return [(LCDRow(title: "Reading iTunes library…"), .nothing)]
        }

        var entries: [(LCDRow, MediaLibraryAction)] = []
        if !appleLibrary.tracks.isEmpty {
            entries.append((LCDRow(title: "Songs", hint: "\(appleLibrary.tracks.count)"), .openSongs))
        } else {
            entries.append((
                LCDRow(title: "No songs found"),
                .note(mediaLibraryNotice(appleLibrary.currentScan, cloudEnabled: navigation.settings.appleMusicCloud))
            ))
        }
        if !appleLibrary.audiobooks.isEmpty {
            entries.append((LCDRow(title: "Audiobooks", hint: "\(appleLibrary.audiobooks.count)"), .openAudiobooks))
        }
        if !appleLibrary.playlists.isEmpty {
            entries.append((LCDRow(title: "Playlists", hint: "\(appleLibrary.playlists.count)"), .openPlaylists))
        }
        entries.append((
            LCDRow(title: "Cloud & Apple Music", hint: navigation.settings.appleMusicCloud ? "On" : "Off"),
            .toggleCloud
        ))
        if !navigation.settings.appleMusicCloud && appleLibrary.skippedCloud > 0 {
            entries.append((
                LCDRow(title: "\(appleLibrary.skippedCloud) not downloaded", hint: "iCloud"),
                .note("Turn on Cloud & Apple Music to stream here, or open Music to download offline.")
            ))
        }
        if !navigation.settings.appleMusicCloud && appleLibrary.skippedProtected > 0 {
            entries.append((
                LCDRow(title: "\(appleLibrary.skippedProtected) Apple Music / DRM", hint: "DRM"),
                .note("Turn on Cloud & Apple Music to play Apple Music and DRM tracks inside 1Pod.")
            ))
        }
        if appleLibrary.undownloadedCount > 0 {
            entries.append((LCDRow(title: "Open Music app", hint: "›"), .openMusicApp))
        }
        entries.append((LCDRow(title: appleLibrary.loading ? "Refreshing…" : "Refresh library", hint: "↻"), .refresh))
        entries.append((LCDRow(title: "Disconnect", hint: "Off"), .disconnect))
        return entries
    }

    private func perform(_ action: MediaLibraryAction) {
        switch action {
        case .connect:
            connectMediaLibrary()
        case .openSettings:
            pendingMediaSettings = true
            if let url = URL(string: UIApplication.openSettingsURLString) {
                UIApplication.shared.open(url)
            }
        case .openSongs:
            showOwnedCollection()
            open(.songs(index: 0))
        case .openAudiobooks:
            open(.audiobooks(index: 0))
        case .openPlaylists:
            showOwnedCollection()
            open(.playlists(index: 0))
        case .toggleCloud:
            navigation.settings.appleMusicCloud.toggle()
            try? store.saveSettings(navigation.settings)
            if !navigation.settings.appleMusicCloud {
                stopMediaLibraryPlayback(cloudOnly: true)
            }
            appleLibrary.refresh(includeCloud: navigation.settings.appleMusicCloud, userRequested: true)
        case .openMusicApp:
            if let url = URL(string: "music://") {
                UIApplication.shared.open(url)
            }
        case .refresh:
            guard !appleLibrary.loading else { return }
            appleLibrary.refresh(includeCloud: navigation.settings.appleMusicCloud, userRequested: true)
        case .disconnect:
            disconnectMediaLibrary()
        case .note(let text):
            notice = text
        case .nothing:
            break
        }
    }

    private func connectMediaLibrary() {
        Task { [weak self] in
            guard let self else { return }
            let granted = await self.appleLibrary.requestAccess()
            guard granted else {
                self.notice = self.appleLibrary.authorization == .restricted
                    ? "Media & Apple Music access is restricted on this iPhone."
                    : "Allow Media & Apple Music in Settings to play your iTunes library."
                return
            }
            self.navigation.settings.mediaLibrary = true
            try? self.store.saveSettings(self.navigation.settings)
            self.appleLibrary.start(includeCloud: self.navigation.settings.appleMusicCloud, userRequested: true)
        }
    }

    private func cloudQueueItems(startingAt pid: UInt64) -> [MPMediaItem] {
        guard let primary = appleLibrary.mediaItem(forPersistentID: pid) else { return [] }
        // With Repeat One the system player is given the one song, so it does not go on to the
        // next by itself. When it ends, the song is started again as any other is.
        if navigation.settings.repeatMode == .one { return [primary] }
        let list = queueForNextPlay ?? playingList
        guard let start = list.firstIndex(where: { mediaLibraryPersistentID(for: $0.id) == pid }) else {
            return [primary]
        }
        var items: [MPMediaItem] = [primary]
        var cursor = start + 1
        // Queue contiguous Apple Music / cloud tracks so background playback advances natively.
        while cursor < list.count, list[cursor].id.isFromAppleMusic, items.count < 50 {
            if let nextPID = mediaLibraryPersistentID(for: list[cursor].id),
               let nextItem = appleLibrary.mediaItem(forPersistentID: nextPID) {
                items.append(nextItem)
            }
            cursor += 1
        }
        return items
    }

    /// What follows the song playing has changed. The system player, which plays Apple Music songs
    /// and goes on to the next by itself, is handed the list again from the song it is on.
    private func systemQueueChanged() {
        if engine.usesSystemMusicPlayer { engine.reloadAppleQueue() }
    }

    private func appleMusicTrackAdvanced(to pid: UInt64) {
        countPlay(of: playback.track)
        recordBookProgress(force: true)
        guard let next = appleLibrary.track(forPersistentID: pid) else { return }
        playback.syncExternalTrack(next, collection: next.collection)
        navigation.selectedTrackID = next.id
        if sleep.trackEnded() { remotePause() }
        persistPlayback()
        refreshPlayback()
    }

    private func disconnectMediaLibrary() {
        pendingMediaSettings = false
        navigation.settings.mediaLibrary = false
        try? store.saveSettings(navigation.settings)
        appleLibrary.disconnect()
        indexed = nil
        searchLibrary()
        stopMediaLibraryPlayback()
        navigation.page = .mediaLibrary(index: 0)
        notice = "iTunes library disconnected."
    }

    private func stopMediaLibraryPlayback(cloudOnly: Bool = false) {
        let matches: (TrackID) -> Bool = cloudOnly ? { $0.isFromAppleMusic } : { $0.isFromMediaLibrary }
        if let queue, queue.contains(where: { matches($0.id) }) {
            self.queue = nil
        }
        let playingMatches = playback.track.map { matches($0.id) } ?? false
        let selectedMatches = navigation.selectedTrackID.map(matches) ?? false
        guard playingMatches || selectedMatches else { return }
        if playingMatches {
            recordBookProgress(force: true)
            playback.pause()
            let fallback = tracks.first { !matches($0.id) }
            if let first = fallback, let url = fileURL(first) {
                try? playback.restore(
                    PlaybackCheckpoint(collection: first.collection, trackID: first.id, position: 0, wasPlaying: false),
                    track: first,
                    url: url
                )
            } else {
                playback.clear()
                engine.unload()
            }
        }
        if selectedMatches {
            navigation.selectedTrackID = tracks.first { !matches($0.id) }?.id
        }
        persistPlayback()
        publishNowPlaying()
    }

    func showOwnedCollection() {
        if navigation.collection != .owned {
            navigation.collection = .owned
            try? store.saveCollection(.owned)
            queue = nil
            searchLibrary()
        }
        if navigation.selectedTrackID == nil {
            navigation.selectedTrackID = tracks.first?.id
        }
    }

    private func mediaLibraryUpdated(_ scan: MediaLibraryScan, userRequested: Bool) {
        indexed = nil
        searchLibrary()
        guard navigation.settings.mediaLibrary else { return }
        if userRequested {
            notice = mediaLibraryNotice(scan, cloudEnabled: navigation.settings.appleMusicCloud)
            if (!scan.tracks.isEmpty || !scan.audiobooks.isEmpty), navigation.collection != .owned {
                navigation.collection = .owned
                try? store.saveCollection(.owned)
                queue = nil
                navigation.selectedTrackID = tracks.first?.id ?? audiobookTracks.first?.id
            }
        }
        if navigation.collection == .owned, navigation.selectedTrackID == nil {
            navigation.selectedTrackID = tracks.first?.id
        }
        bringBackQueue()
        followMovedMediaLibraryTracks()
        if let playing = playback.track, playing.id.isFromMediaLibrary, appleLibrary.track(for: playing.id) == nil {
            stopMediaLibraryPlayback()
        }
        if case .mediaLibrary(let index) = navigation.page {
            let count = mediaLibraryEntries().count
            if index >= count {
                navigation.page = .mediaLibrary(index: max(0, count - 1))
            }
        }
        prefetchCovers()
        publishNowPlaying()
        refreshPlayback()
    }

    /// A song of the iTunes library changes its id when it is downloaded or offloaded: `apple-`
    /// while it is in the cloud, `itunes-` once it is on the phone. The song playing goes on, and
    /// the display, the list it plays from and the place kept follow it by its persistent id.
    private func followMovedMediaLibraryTracks() {
        func moved(_ id: TrackID) -> Track? {
            guard id.isFromMediaLibrary, appleLibrary.track(for: id) == nil,
                  let pid = mediaLibraryPersistentID(for: id), let now = appleLibrary.track(forPersistentID: pid), now.id != id
            else { return nil }
            return now
        }
        let follow = { (list: [Track]?) in list.map { $0.map { moved($0.id) ?? $0 } } }
        if let followed = follow(queue), followed != queue { queue = followed }
        if let followed = follow(queueSource), followed != queueSource { queueSource = followed }
        if let selected = navigation.selectedTrackID, let now = moved(selected) { navigation.selectedTrackID = now.id }
        guard let playing = playback.track, let now = moved(playing.id) else { return }
        let place = playback.listIndex
        playback.syncExternalTrack(now, collection: now.collection)
        playback.moved(to: place)
        persistPlayback()
    }

    private func handleMediaLibraryForeground() {
        appleLibrary.refreshAuthorization()
        if pendingMediaSettings, appleLibrary.isAuthorized {
            pendingMediaSettings = false
            navigation.settings.mediaLibrary = true
            try? store.saveSettings(navigation.settings)
            appleLibrary.start(includeCloud: navigation.settings.appleMusicCloud, userRequested: true)
            return
        }
        if navigation.settings.mediaLibrary {
            if appleLibrary.isAuthorized {
                if !appleLibrary.loaded && !appleLibrary.loading {
                    appleLibrary.start(includeCloud: navigation.settings.appleMusicCloud, userRequested: false)
                }
            } else {
                appleLibrary.disconnect()
                indexed = nil
                searchLibrary()
                stopMediaLibraryPlayback()
            }
        }
    }

    // MARK: Music server

    private enum ServerAction {
        case connect
        case search
        case open(ServerPlace)
        case play(ServerSong)
        case tune(ServerStation)
        case keep
        case openKept(String)
        case reload
        case disconnect
        case nothing
    }

    /// The rows of a music server page, each with what the center does on it.
    private func serverEntries(_ place: ServerPlace) -> [(row: LCDRow, action: ServerAction)] {
        guard server.account != nil else { return [(LCDRow(title: "Connect to a music server", hint: "›"), .connect)] }
        var entries: [(LCDRow, ServerAction)] = []
        if place.kind == .root { entries.append((LCDRow(title: "Search", hint: "›"), .search)) }
        if place.kind == .album || place.kind == .playlist, !server.songs(place).isEmpty {
            let paths = server.songs(place).map(serverLibraryPath)
            if !keepLine.contains(place.key), let first = paths.first, countOnPhone(paths) >= Set(paths).count {
                entries.append((LCDRow(title: "On this iPhone", hint: "›"), .openKept(first)))
            } else {
                entries.append((LCDRow(title: keepLine.contains(place.key) ? "Stop Download" : "Keep on this iPhone", hint: keepLine.hint(place.key) ?? "↓"), .keep))
            }
        }
        if let found = server.entries(place) {
            let playing = playback.track?.id
            for entry in found {
                switch entry {
                case .place(let next, let hint, let cover):
                    let thumb: LCDRow.Thumb = next.kind == .album ? .cover(.server(cover)) : .none
                    entries.append((LCDRow(title: next.title, hint: hint, thumb: thumb), .open(next)))
                case .song(let song):
                    let here = serverTrackID(song) == playing
                    entries.append((LCDRow(title: song.title, hint: here ? "▶" : clock(TimeInterval(song.seconds))), .play(song)))
                case .station(let station):
                    let here = stationTrack(station)?.id == playing
                    entries.append((LCDRow(title: station.name, hint: here ? "▶" : ""), .tune(station)))
                }
            }
            if found.isEmpty { entries.append((LCDRow(title: place.kind == .radio ? "No stations on this server" : "Nothing here"), .nothing)) }
            if let failure = server.failed[place.key] { entries.append((LCDRow(title: "\(failure) Press to retry."), .reload)) }
        } else {
            let line = server.failed[place.key].map { "\($0) Press to retry." } ?? "Loading…"
            entries.append((LCDRow(title: line), .reload))
        }
        if place.kind == .root { entries.append((LCDRow(title: "Sign Out", hint: server.host), .disconnect)) }
        return entries
    }

    /// What a search on the server found, as rows.
    var serverSearchRows: [LCDRow] {
        server.results.map {
            switch $0 {
            case .place(let place, let hint, _): return LCDRow(title: place.title, hint: hint)
            case .song(let song): return LCDRow(title: song.title, hint: shownArtist(song.artist))
            case .station(let station): return LCDRow(title: station.name)
            }
        }
    }

    private func perform(_ action: ServerAction, on place: ServerPlace) {
        switch action {
        case .connect:
            showServerSetup = true
        case .search:
            open(.serverSearch(index: 0))
        case .open(let next):
            server.list(next, fresh: true)
            openWhenReady(.server(next, index: 0)) { !self.server.loading.contains(next.key) }
        case .play(let song):
            playServer(song, among: server.songs(place))
        case .tune(let station):
            let stations = server.stations(place)
            serverStations.formUnion(stations.compactMap { stationTrack($0)?.id.rawValue })
            tune(station, among: stations)
        case .keep:
            keepOnPhone(place)
        case .openKept(let path):
            openKept(path)
        case .reload:
            server.list(place, force: true)
        case .disconnect:
            server.disconnect()
            // The line goes with the account. The album being kept stops, and what was kept stays.
            keepLine.clear()
            serverJob?.cancel()
            serverJob = nil
            // A song or a station from the server that is still loaded is put away, so nothing
            // streams after signing out. What plays from anywhere else plays on.
            let loaded = playback.track?.id.rawValue ?? ""
            let fromServer = serverTracks[loaded] != nil || serverStations.contains(loaded)
            serverTracks = [:]
            radioTracks = radioTracks.filter { !serverStations.contains($0.key) }
            radioChoices = radioChoices.filter { !serverStations.contains($0.key) }
            serverStations = []
            tuning?.cancel()
            if fromServer { putAwaySignedOutTrack() }
            navigation.page = .server(.root, index: 0)
        case .nothing:
            break
        }
    }

    /// After signing out of a server, nothing from it plays on. Its song is put away with the list it
    /// played from, and the player is left paused on the first song on the phone, or on nothing.
    private func putAwaySignedOutTrack() {
        playback.pause()
        queue = nil
        queueSource = nil
        if let first = tracks.first, let url = fileURL(first) {
            try? playback.restore(PlaybackCheckpoint(collection: first.collection, trackID: first.id, position: 0, wasPlaying: false), track: first, url: url)
        } else {
            playback.clear()
            engine.unload()
        }
        navigation.selectedTrackID = tracks.first?.id
        persistPlayback()
        publishNowPlaying()
    }

    /// Plays a song from the server, and the rest of its album or playlist after it. They stream:
    /// nothing is downloaded first, and nothing is kept.
    private func playServer(_ song: ServerSong, among songs: [ServerSong]) {
        let list = songs.compactMap { item -> Track? in
            guard let track = serverTrack(item) else { return nil }
            serverTracks[track.id.rawValue] = (track, item)
            return track
        }
        guard let track = list.first(where: { serverTrackID(song) == $0.id }) else { return }
        streamFailure = nil
        play(track, in: list)
    }

    /// Tunes to a station. Next and previous move along the list it is on.
    func tune(_ station: ServerStation, among stations: [ServerStation]) {
        let list = stations.compactMap(noted)
        guard let wanted = stationTrack(station), let track = list.first(where: { $0.id == wanted.id }) else { return }
        tune(to: track, in: list, show: true)
    }

    /// A station as a track, known from now on by its id.
    func noted(_ station: ServerStation) -> Track? {
        guard let track = stationTrack(station) else { return nil }
        radioTracks[track.id.rawValue] = (track, station)
        return track
    }

    /// `show` opens Now Playing, as choosing a station does. Skipping leaves the screen as it is.
    private func tune(to track: Track, in list: [Track], show: Bool) {
        func start() {
            if show {
                play(track, in: list)
            } else {
                queueForNextPlay = list
                apply(.play(track.id))
                publishNowPlaying()
            }
        }
        tuning?.cancel()
        guard let station = radioTracks[track.id.rawValue]?.station else { return }
        if playback.track?.id == track.id, playback.engine.isPlaying, radioChoices[track.id.rawValue]?.isEmpty == false {
            start()
            return
        }
        streamFailure = nil
        radioInspected.remove(track.id.rawValue)
        let direct = stationAddresses(station.address)
        guard let first = direct.first else {
            notice = "\(station.name) has no address 1Pod can play."
            return
        }
        guard isStationList(first) else {
            radioChoices[track.id.rawValue] = direct
            start()
            return
        }
        // The address is a list that names the stream. It is read before anything plays.
        notice = "Tuning to \(station.name)…"
        let ticket = newStart()
        tuning = Task { [weak self] in
            var choices: [URL] = []
            for url in direct where choices.isEmpty { choices = await self?.server.addresses(inListAt: url) ?? [] }
            // Something else was started meanwhile, or the listener signed out: this station is let go.
            guard let self, !Task.isCancelled, self.startTicket == ticket, self.radioTracks[track.id.rawValue] != nil else { return }
            self.notice = ""
            self.radioInspected.insert(track.id.rawValue)
            // Where the list could not be read, the player is given it as it is.
            self.radioChoices[track.id.rawValue] = choices.isEmpty ? direct : choices
            start()
        }
    }

    /// A station's address did not play. The next one is tried, then whether its answer is a list
    /// under another name, and then it is given up on and said so.
    private func radioFailed(_ track: Track) {
        guard streamFailure != track.id else { return }
        stayAwake()
        let key = track.id.rawValue
        // It was playing and the connection was lost: the same address again, unless that just happened.
        if elapsed > 3, let url = radioChoices[key]?.first, Date.now.timeIntervalSince(lastReconnect) > 10 {
            lastReconnect = .now
            elapsed = 0
            try? engine.load(url)
            try? playback.play(track, url: url, collection: track.collection)
            return
        }
        var left = radioChoices[key] ?? []
        let failed = left.isEmpty ? nil : left.removeFirst()
        func turn(to choices: [URL]) {
            radioChoices[key] = choices
            guard let url = choices.first else { return }
            try? engine.load(url)
            try? playback.play(track, url: url, collection: track.collection)
        }
        if !left.isEmpty {
            turn(to: left)
            return
        }
        streamFailure = track.id
        let station = radioTracks[key]?.station
        tuning?.cancel()
        tuning = Task { [weak self] in
            if let failed, self?.radioInspected.insert(key).inserted == true {
                let more = await self?.server.addresses(inListAt: failed) ?? []
                guard let self, !Task.isCancelled, self.playback.track?.id == track.id else { return }
                if !more.isEmpty {
                    self.streamFailure = nil
                    turn(to: more)
                    return
                }
            }
            guard let self, !Task.isCancelled, self.playback.track?.id == track.id else { return }
            self.playback.pause()
            self.refreshPlayback()
            self.notice = station?.isPlain == true
                ? "\(track.title) is only offered without encryption, which 1Pod does not play."
                : "Could not play \(track.title)."
        }
    }

    /// Moves to the next or previous station on the list that is playing.
    private func tune(by delta: Int) {
        let list = playingList.filter(\.id.isRadio)
        guard !list.isEmpty else { return }
        let current = list.firstIndex { $0.id == playback.track?.id } ?? 0
        let next = ((current + delta) % list.count + list.count) % list.count
        tune(to: list[next], in: list, show: false)
    }

    /// Copies an album or playlist from the server into the library, so it plays with the radios
    /// off. One picked while another is being kept waits its turn, and one picked again is stopped.
    private func keepOnPhone(_ place: ServerPlace) {
        let songs = server.songs(place)
        guard !songs.isEmpty, canAddToLibrary() else { return }
        switch keepLine.add(place.key, songs) {
        case .started(let entry):
            keep(entry)
        case .waiting:
            notice = "\(place.title) is in line to be kept."
        case .already:
            // Stopped after the song it is on. What was kept by then stays.
            let left = keepLine.leave(place.key)
            if left.stopped != nil { serverJob?.cancel() }
            left.started.forEach(keep)
        }
    }

    /// Keeps one album or playlist, then starts the next in line. Signing out stops it after the
    /// song it is on, and what was kept by then stays.
    private func keep(_ entry: DownloadLine<[ServerSong]>.Entry) {
        let songs = entry.job
        serverJob = Task { [weak self] in
            guard let self else { return }
            let scratch = newScratchFolder(within: Self.importScratch)
            defer { try? FileManager.default.removeItem(at: scratch) }
            var results: [ImportItemResult] = []
            var coverFor: [String: EmbeddedArtwork] = [:]
            for (index, song) in songs.enumerated() {
                if Task.isCancelled { break }
                self.keepLine.count(entry.ticket, done: index + 1, of: songs.count)
                let path = serverLibraryPath(song)
                if let id = try? self.store.imported(relativePath: path, byteLength: song.byteLength, modifiedAtMillis: 0) {
                    results.append(.duplicate(id))
                    continue
                }
                guard let file = try? await self.server.download(song, into: scratch) else {
                    results.append(.failed(filename: song.title, reason: .unreadable))
                    continue
                }
                // The file's own tags come first. Where it has none, the server's catalog fills in.
                var staged = await Self.offMain { Self.stage(file, into: scratch, take: true) }
                if case .success(var ready) = staged {
                    let catalog = serverTags(song)
                    ready.tags.title = ready.tags.title ?? catalog.title
                    ready.tags.artist = ready.tags.artist ?? catalog.artist
                    ready.tags.album = ready.tags.album ?? catalog.album
                    ready.tags.albumArtist = ready.tags.albumArtist ?? catalog.albumArtist
                    ready.tags.trackNumber = ready.tags.trackNumber ?? catalog.trackNumber
                    ready.tags.disc = ready.tags.disc ?? catalog.disc
                    if ready.tags.artwork == nil, let cover = song.cover {
                        if coverFor[cover] == nil, let bytes = await self.server.coverBytes(cover), let art = EmbeddedArtwork(mime: "", bytes: bytes) {
                            coverFor[cover] = shrunkCover(art)
                        }
                        ready.tags.artwork = coverFor[cover]
                    }
                    staged = .success(ready)
                }
                switch staged {
                case .success(let ready):
                    let source = ImportSource(relativePath: path, modifiedAtMillis: 0, fileURL: ready.copy, staged: true, tags: ready.tags)
                    let report = (try? self.store.import([source])) ?? ImportReport(results: [.failed(filename: song.title, reason: .unreadable)])
                    try? FileManager.default.removeItem(at: ready.copy)
                    results += report.results
                case .failure(let error):
                    try? FileManager.default.removeItem(at: file)
                    results.append(stagingFailure(filename: song.title, error: error))
                }
            }
            self.owned = Self.labelled((try? self.store.ownedTracks()) ?? self.owned, by: self.podcasts)
            guard !Task.isCancelled else { return }
            self.notice = importNotice(ImportReport(results: results))
            self.serverJob = nil
            for next in self.keepLine.finish(entry.ticket) { self.keep(next) }
        }
    }

    // MARK: Nextcloud

    private enum CloudAction {
        case connect
        case addFolder(String)
        case open(CloudItem)
        case play(CloudItem)
        case reload(String)
        case disconnect
        case nothing
    }

    /// The rows of a Nextcloud folder, each with what the center does on it.
    private func cloudEntries(_ path: String) -> [(row: LCDRow, action: CloudAction)] {
        guard cloud.account != nil else { return [(LCDRow(title: "Connect to Nextcloud", hint: "›"), .connect)] }
        var entries: [(LCDRow, CloudAction)] = []
        if !path.isEmpty {
            entries.append((LCDRow(title: folderLine.contains(path) ? "Stop Download" : "Add this folder", hint: folderLine.hint(path) ?? "↓"), .addFolder(path)))
        }
        if let items = cloud.listings[path] {
            for item in items {
                if item.isFolder {
                    entries.append((LCDRow(title: item.name, hint: "›"), .open(item)))
                } else {
                    let megabytes = item.byteLength.map { String(format: "%.0f MB", max(1, Double($0) / 1_048_576)) } ?? ""
                    entries.append((LCDRow(title: item.name, hint: cloud.isLocal(item) ? "▶" : megabytes), .play(item)))
                }
            }
            if items.isEmpty { entries.append((LCDRow(title: "No folders or audio here"), .nothing)) }
        } else {
            let line = cloud.failed.contains(path) ? "Could not load. Press to retry." : "Loading…"
            entries.append((LCDRow(title: line), .reload(path)))
        }
        if path.isEmpty { entries.append((LCDRow(title: "Sign Out", hint: cloud.host), .disconnect)) }
        return entries
    }

    private func perform(_ action: CloudAction, in path: String) {
        switch action {
        case .connect:
            showCloudSetup = true
        case .addFolder(let folder):
            addCloudFolder(folder)
        case .open(let item):
            cloud.list(item.path, fresh: true)
            openWhenReady(.cloud(item.path, index: 0)) { !self.cloud.loading.contains(item.path) }
        case .play(let item):
            playCloud(item, among: (cloud.listings[path] ?? []).filter { !$0.isFolder })
        case .reload(let folder):
            cloud.list(folder, force: true)
        case .disconnect:
            cloud.disconnect()
            // The line goes with the account. The folder being added stops, and what was added stays.
            folderLine.clear()
            cloudJob?.cancel()
            cloudJob = nil
            pendingStart?.cancel()
            pendingStart = nil
            pendingCloudPath = nil
            // A file from Nextcloud that is still loaded is put away, as a song from the music
            // server is: its copy on the phone went with the account.
            let fromCloud = playback.track.map { cloudTracks[$0.id.rawValue] != nil } ?? false
            cloudTracks = [:]
            cloudSiblings = []
            if fromCloud { putAwaySignedOutTrack() }
            navigation.page = .cloud("", index: 0)
        case .nothing:
            break
        }
    }

    /// A file on the server as a track. Its tags are read once it is on the phone.
    private func cloudTrack(_ item: CloudItem, file: URL) -> Track? {
        guard let id = TrackID(rawValue: "cloud-" + cloud.stableName(item.path)) else { return nil }
        if let known = cloudTracks[id.rawValue], known.item == item { return known.track }
        let described = describeTrack(relativePath: item.path, tags: readTags(file: file))
        let track = Track(
            id: id,
            collection: .owned,
            relativePath: item.path,
            byteLength: item.byteLength ?? 0,
            modifiedAtMillis: item.modifiedAtMillis,
            title: described.title,
            artist: described.artist,
            album: described.album,
            albumArtist: described.albumArtist,
            disc: described.disc,
            trackNumber: described.trackNumber,
            format: item.format ?? .mp3,
            folder: described.folder,
            available: true,
            genre: described.genre,
            compilation: described.compilation
        )
        cloudTracks[id.rawValue] = (track, item)
        return track
    }

    /// Fetches a file and plays it. It is not kept in the library: "Add this folder" does that.
    private func playCloud(_ item: CloudItem, among siblings: [CloudItem]) {
        notice = cloud.isLocal(item) ? "" : "Fetching \(item.name)"
        cloudSiblings = siblings
        let ticket = newStart()
        pendingCloudPath = item.path
        pendingStart = Task {
            let file = try? await cloud.file(for: item)
            // Something else was started while it came, or the listener signed out: it does not
            // take over. It stays fetched, for when it is chosen again.
            guard startTicket == ticket, !Task.isCancelled, cloud.account != nil else { return }
            pendingStart = nil
            pendingCloudPath = nil
            guard let file, let track = cloudTrack(item, file: file) else {
                notice = "Could not fetch \(item.name)."
                return
            }
            // Whatever else in the folder is already on the phone plays on from here, in order.
            let ready = siblings.compactMap { sibling -> Track? in
                sibling.path == item.path ? track : (cloud.isLocal(sibling) ? cloudTrack(sibling, file: cloud.local(sibling)) : nil)
            }
            play(track, in: ready)
            fetchNextCloudFile(after: item)
            // A song with no picture of its own shows the one lying beside it on the server. One
            // kept from before shows at once; when the server's has changed since, it takes its place.
            if embeddedArt(in: file) == nil {
                let shown = cloud.knownFolderCover(for: item)
                if let cover = await cloud.folderCover(for: item, within: "") {
                    let changed = shown != nil && shown != cover
                    for fetched in cloudTracks.values where cloud.knownFolderCover(for: fetched.item) == cover {
                        if changed { lookup.refresh(coverFor: fetched.track.id) } else { lookup.found(coverFor: fetched.track.id) }
                    }
                    publishNowPlaying()
                }
            }
        }
    }

    /// Brings in the file after the one playing, so the folder plays through without a gap in the menu.
    private func fetchNextCloudFile(after item: CloudItem) {
        guard let index = cloudSiblings.firstIndex(where: { $0.path == item.path }), cloudSiblings.indices.contains(index + 1) else { return }
        let next = cloudSiblings[index + 1]
        Task {
            guard let file = try? await cloud.file(for: next), let track = cloudTrack(next, file: file) else { return }
            if var list = queue, list.contains(where: { $0.relativePath == item.path }), !list.contains(where: { $0.id == track.id }) {
                let at = (list.firstIndex { $0.relativePath == item.path } ?? list.count - 1) + 1
                list.insert(track, at: min(at, list.count))
                queue = list
            }
        }
    }

    /// Copies every audio file in a server folder, and the folders inside it, into the library.
    /// One picked while another is being added waits its turn, and one picked again is stopped.
    private func addCloudFolder(_ path: String) {
        guard canAddToLibrary() else { return }
        let name = (path as NSString).lastPathComponent
        switch folderLine.add(path, navigation.page) {
        case .started(let entry):
            addFolder(entry)
        case .waiting:
            notice = "\(name) is in line to be added."
        case .already:
            let left = folderLine.leave(path)
            if left.stopped != nil { cloudJob?.cancel() }
            left.started.forEach(addFolder)
        }
    }

    /// Adds one folder, then starts the next in line. Signing out stops it after the file it is
    /// on, and what was added by then stays.
    private func addFolder(_ entry: DownloadLine<Page>.Entry) {
        let path = entry.key
        cloudJob = Task {
            let scratch = newScratchFolder(within: Self.importScratch)
            defer { try? FileManager.default.removeItem(at: scratch) }
            let (files, missed, more) = await cloud.everything(under: path)
            guard !Task.isCancelled else { return }
            guard !files.isEmpty else {
                notice = missed > 0 ? "Could not reach \(cloud.host)." : "No audio files in that folder."
                cloudJob = nil
                for next in folderLine.finish(entry.ticket) { addFolder(next) }
                return
            }
            // Paths are kept from the chosen folder down, so albums stay in their folders.
            let parent = (path as NSString).deletingLastPathComponent
            var results: [ImportItemResult] = []
            for (index, item) in files.enumerated() {
                if Task.isCancelled { break }
                folderLine.count(entry.ticket, done: index + 1, of: files.count)
                // A file fetched for this alone is moved into the library. One the player has, or
                // is fetching to play, is copied, off the main thread, so it can go on playing.
                var keep = cloud.isLocal(item) || cloud.isFetching(item)
                guard let file = try? await cloud.file(for: item) else {
                    results.append(.failed(filename: item.name, reason: .unreadable))
                    continue
                }
                if Task.isCancelled { break }
                keep = keep || playerWants(item)
                let relative = parent.isEmpty ? item.path : String(item.path.dropFirst(parent.count + 1))
                switch await Self.offMain({ Self.stage(file, into: scratch, take: !keep) }) {
                case .success(var ready):
                    var tags = ready.tags
                    // A song with no picture of its own takes the one lying beside it on the server.
                    if tags.artwork == nil { tags.artwork = await cloud.folderCover(for: item, within: path) }
                    // Chosen to play while it was being read: it is copied after all.
                    if !keep, playerWants(item) {
                        keep = true
                        guard case .success(let copy) = await Self.offMain({ Result { try stageCopy(of: file, into: scratch) } }) else {
                            results.append(.failed(filename: item.name, reason: .unreadable))
                            continue
                        }
                        ready.copy = copy
                    }
                    let source = ImportSource(relativePath: relative, modifiedAtMillis: item.modifiedAtMillis, fileURL: ready.copy, staged: true, tags: tags)
                    let report = (try? store.import([source])) ?? ImportReport(results: [.failed(filename: item.name, reason: .unreadable)])
                    if keep { try? FileManager.default.removeItem(at: ready.copy) }
                    results += report.results
                case .failure(let error):
                    results.append(stagingFailure(filename: item.name, error: error))
                }
                if !keep { cloud.forget(item) }
            }
            owned = Self.labelled((try? store.ownedTracks()) ?? owned, by: podcasts)
            guard !Task.isCancelled else { return }
            let report = ImportReport(results: results)
            notice = importNotice(report)
                + (missed > 0 ? " · \(missed) \(missed == 1 ? "folder" : "folders") could not be read" : "")
                + (more ? " · There is more. Add the folders inside it one by one." : "")
            // Songs opens when the listener is still where the folder was picked, as after a Files
            // import. Anywhere else they are left to what they are doing.
            if navigation.page.screen == entry.job.screen { showImported(report) }
            cloudJob = nil
            for next in folderLine.finish(entry.ticket) { addFolder(next) }
        }
    }

    /// Whether the player has a Nextcloud file, in what it plays or fetches next, or is fetching
    /// it to be played.
    private func playerWants(_ item: CloudItem) -> Bool {
        pendingCloudPath == item.path || cloudTracks.values.contains { $0.item.path == item.path }
    }

    private func embeddedArt(in file: URL) -> EmbeddedArtwork? {
        readTags(file: file).artwork
    }

    /// The center dome going down. The press itself is sent when the finger lifts.
    func centerDown() {
        if navigation.settings.haptics { haptics.press() }
    }

    private func feel(_ feedback: FeedbackEvent, command: NavCommand, moved: Bool) {
        var turnedWheel = false
        if case .wheel = command { turnedWheel = true }
        for output in sensoryOutputs(haptic: feedback.haptic, click: feedback.click) {
            switch output {
            case .selectionTick:
                if turnedWheel { haptics.tick() } else { haptics.button() }
            case .centerImpact:
                haptics.release()
            case .click:
                haptics.click()
            }
        }
        // Turning past the end of a list changes nothing, and the wheel says so.
        if turnedWheel, !moved, feedback.haptic == nil, navigation.settings.haptics { haptics.bump() }
    }

    private func feel(_ feedback: ExtraFeedback) {
        guard feedback != .none else { return }
        if navigation.settings.haptics {
            switch feedback {
            case .tick: haptics.tick()
            case .press: haptics.button()
            case .bump: haptics.bump()
            case .shutter: haptics.shutter()
            case .none: break
            }
        }
        if navigation.settings.clicks { haptics.click() }
    }

    /// Seek mode lets go by itself a few seconds after the wheel stops.
    private func leaveSeekWhenIdle() {
        seekIdle?.cancel()
        guard case .nowPlaying(seekMode: true) = navigation.page else { return }
        seekIdle = Task { [weak self] in
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled, let self else { return }
            if case .nowPlaying(seekMode: true) = self.navigation.page {
                self.navigation.page = .nowPlaying(seekMode: false)
            }
        }
    }

    func refreshPlayback() {
        let from = playback.track?.id.isRadio == true ? "RADIO"
            : playback.track.map { streams[$0.id.rawValue] != nil } == true ? "STREAM"
            : playback.track?.id.isFromServer == true ? "SERVER"
            : playback.track?.id.isFromAppleMusic == true ? "APPLE"
            : playback.track?.isAudiobook == true ? "BOOK"
            : playback.track?.id.isFromLocalMediaLibrary == true ? "ITUNES"
            : "LOCAL"
        if from != source { source = from }
        followSleep(playing: playback.engine.isPlaying, went: isPlaying, at: playback.engine.position)
        let playing = playback.engine.isPlaying
        let position = playback.engine.position
        let length = playback.engine.duration > 0 ? playback.engine.duration : expectedDuration()
        if playing != isPlaying {
            isPlaying = playing
            publishNowPlaying()
        }
        if abs(position - elapsed) > 0.05 { elapsed = position }
        if abs(length - duration) > 0.01 { duration = length }
        if playing, playback.track?.isAudiobook == true || playback.track.map({ podcasts.holds($0.id) }) == true {
            recordBookProgress()
        }
        if playing, Date.now.timeIntervalSince(lastCheckpointSave) > 15 {
            lastCheckpointSave = .now
            playback.remember()
            try? store.saveCheckpoint(playback.checkpoint)
        }
        // The lock screen moves its playhead by itself. Where that is no longer where the sound
        // is, or a length has become known, it is told again.
        if let track = playback.track ?? currentTrack, gate.isStale(info(for: track), now: ProcessInfo.processInfo.systemUptime) {
            publishNowPlaying()
        }
        // A stream or media item that could not be opened says so, once, instead of sitting at 0:00.
        if engine.failed, let track = playback.track, track.id.isRadio { radioFailed(track) }
        if engine.failed, let track = playback.track, track.id.isFromServer, streamFailure != track.id {
            streamFailure = track.id
            let place = streams[track.id.rawValue] != nil ? "the Internet Archive" : server.host.isEmpty ? "the server" : server.host
            notice = "Could not play \(track.title) from \(place)."
        }
        if engine.failed, let track = playback.track, track.id.isFromMediaLibrary, streamFailure != track.id {
            streamFailure = track.id
            notice = track.id.isFromAppleMusic
                ? "Could not stream \(track.title) from Apple Music."
                : "Could not play \(track.title) from iTunes library."
        }
    }

    /// How long the loaded track plays, before the player has found out for itself. Read from the
    /// file's header, the iTunes library, or the server's catalog, so Now Playing has it when it slides in.
    private func expectedDuration() -> TimeInterval {
        guard let track = playback.track ?? currentTrack, !track.id.isRadio else { return 0 }
        if let known = expected, known.id == track.id { return known.seconds }
        let seconds = expectedDuration(for: track)
        expected = (track.id, seconds)
        return seconds
    }

    /// Cached track length for audiobook detail rows and Now Playing pre-population.
    private func expectedDuration(for track: Track) -> TimeInterval {
        if track.id.isRadio { return 0 }
        if let cached = durationCache[track.id] { return cached }
        var seconds: TimeInterval = 0
        if track.id.isFromMediaLibrary {
            seconds = appleLibrary.duration(for: track.id)
        } else if let streamed = serverTracks[track.id.rawValue] {
            seconds = TimeInterval(streamed.song.seconds)
        } else if let streamed = streams[track.id.rawValue] {
            seconds = TimeInterval(streamed.seconds)
        } else if let url = fileURL(track), url.isFileURL {
            seconds = audioDuration(file: url) ?? 0
        }
        if seconds > 0 { durationCache[track.id] = seconds }
        return seconds
    }

    private func readBattery() {
        let level = Double(UIDevice.current.batteryLevel)
        battery = level < 0 ? 1 : level
    }

    func importPicked(_ result: Result<[URL], Error>, asAudiobook: Bool = false) {
        importAsAudiobook = false
        guard canAddToLibrary() else { return }
        let urls: [URL]
        switch result {
        case .success(let picked): urls = picked
        case .failure:
            notice = "Could not read this selection."
            return
        }
        guard importJob == nil else {
            notice = "Still adding the last selection. Pick again when it is done."
            return
        }
        importsWaiting.append(Selection(urls: urls, asAudiobook: asAudiobook))
        importNext()
    }

    /// Files opened with 1Pod from another app.
    func importSoon(_ urls: [URL]) {
        guard canAddToLibrary() else { return }
        openedFiles += urls
        openedSoon?.cancel()
        openedSoon = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled, let self else { return }
            // Mail and Messages hand over a copy, in the app's Inbox. It is the app's to clear away.
            let copies = self.openedFiles.filter(Self.isInInbox)
            let others = self.openedFiles.filter { !copies.contains($0) }
            self.openedFiles = []
            if !others.isEmpty { self.importsWaiting.append(Selection(urls: others, origin: .opened)) }
            if !copies.isEmpty { self.importsWaiting.append(Selection(urls: copies, origin: .opened, take: true)) }
            self.importNext()
        }
    }

    private static func isInInbox(_ file: URL) -> Bool {
        let inbox = URL.documentsDirectory.appendingPathComponent("Inbox", isDirectory: true)
        return file.standardizedFileURL.path.hasPrefix(inbox.standardizedFileURL.path + "/")
    }

    private func importNext() {
        guard importJob == nil, !importsWaiting.isEmpty else { return }
        let next = importsWaiting.removeFirst()
        importJob = Task { [weak self] in
            next.done(await self?.runImport(next) ?? [])
            self?.importJob = nil
            self?.importNext()
        }
    }

    /// Brings a selection into the library one file at a time. Each file is copied once, off the
    /// main thread, and the copy is then moved into place, so the player stays in use meanwhile
    /// and a file that is here already is not copied at all. Lists come after the songs: podcasts
    /// are subscribed to, and a playlist finds its songs in the library. Hands back the files
    /// nothing could be made of.
    private func runImport(_ selection: Selection) async -> Set<String> {
        let (urls, asAudiobook, take) = (selection.urls, selection.asAudiobook, selection.take)
        // Its own, so a Keep or a folder add running alongside keeps its copies when this one is done.
        let scratch = newScratchFolder(within: Self.importScratch)
        let cameFrom = navigation.page
        var results: [ImportItemResult] = []
        var total = urls.count
        var done = 0
        var covers = 0
        var playlistsRead: [FoundPlaylist] = []
        var shows: [PodcastShow]?
        var useless: Set<String> = []
        // A list in the app's folder stays there until something has come of it.
        let clears = take && selection.origin != .dropped
        func path(_ file: URL) -> String { file.standardizedFileURL.path }
        func meant(_ file: URL) -> Bool { selection.only?.contains(path(file)) ?? true }
        importing = ImportProgress(done: 0, total: total)
        for url in urls {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            // The app's own folder needs no leave to be read.
            guard scoped || FileManager.default.isReadableFile(atPath: url.path) else {
                results.append(.failed(filename: url.lastPathComponent, reason: .unreadable))
                useless.insert(path(url))
                _ = try? store.markNeedsReconnect(displayPath: url.path)
                done += 1
                continue
            }
            if isPlaylistFile(url.pathExtension) || ["opml", "xml"].contains(url.pathExtension.lowercased()) {
                done += 1
                guard let data = await Self.offMain({ try? Data(contentsOf: url) }) else {
                    results.append(.failed(filename: url.lastPathComponent, reason: .unreadable))
                    useless.insert(path(url))
                    continue
                }
                if isPlaylistFile(url.pathExtension) {
                    playlistsRead.append(FoundPlaylist(file: url, paths: parsePlaylistFile(data)))
                } else {
                    let listed = parseShowList(data)
                    shows = (shows ?? []) + listed
                    if take, !listed.isEmpty { try? FileManager.default.removeItem(at: url) } else { useless.insert(path(url)) }
                }
                if clears { try? FileManager.default.removeItem(at: url) }
                continue
            }
            guard var picked = await Self.offMain({ pickedFiles(at: url) }) else {
                results.append(.failed(filename: url.lastPathComponent, reason: .unreadable))
                useless.insert(path(url))
                done += 1
                continue
            }
            picked.files.removeAll { !meant($0.fileURL) }
            if picked.isFolder, !take, let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
                _ = try? store.linkFolder(displayPath: url.path, bookmark: bookmark)
            }
            if picked.isFolder, !asAudiobook {
                let read = await Self.offMain {
                    playlistFiles(in: url).prefix(200).compactMap { file in
                        (try? Data(contentsOf: file)).map { FoundPlaylist(file: file, paths: parsePlaylistFile($0)) }
                    }
                }
                playlistsRead += read.filter { meant($0.file) }
            }
            total += picked.files.count - 1
            for file in picked.files {
                done += 1
                importing = ImportProgress(done: done, total: total)
                let name = file.fileURL.lastPathComponent
                let folder: URL? = picked.isFolder ? url : nil
                let relativePath = asAudiobook ? audiobookRelativePath(from: file.relativePath) : file.relativePath
                if let id = try? store.imported(relativePath: relativePath, byteLength: file.byteLength, modifiedAtMillis: file.modifiedAtMillis) {
                    results.append(.duplicate(id))
                    // Here already, but with no cover: picking its folder again is a way to give it the one lying beside it.
                    if let folder, (try? store.hasArtwork(id)) != true,
                       let found = await Self.offMain({ folderArtwork(for: file.fileURL, within: folder).map { shrunkCover($0) } }) {
                        try? store.settleArtwork(found, for: id)
                        lookup.found(coverFor: id)
                        covers += 1
                    }
                    if take { try? FileManager.default.removeItem(at: file.fileURL) }
                    continue
                }
                switch await Self.offMain({ Self.stage(file.fileURL, into: scratch, pickedFolder: folder) }) {
                case .success(let ready):
                    let source = ImportSource(relativePath: relativePath, modifiedAtMillis: file.modifiedAtMillis, fileURL: ready.copy, staged: true, tags: ready.tags)
                    let report = (try? store.import([source])) ?? ImportReport(results: [.failed(filename: name, reason: .unreadable)])
                    // Taken by the library when it was added. Still here when it was not.
                    try? FileManager.default.removeItem(at: ready.copy)
                    if take, !report.added.isEmpty || !report.duplicates.isEmpty { try? FileManager.default.removeItem(at: file.fileURL) }
                    results += report.results
                case .failure(let error):
                    results.append(stagingFailure(filename: name, error: error))
                }
                // One there was no room for goes in when there is.
                if case .failed(_, let reason) = results.last, reason != .noSpace { useless.insert(path(file.fileURL)) }
            }
        }
        try? FileManager.default.removeItem(at: scratch)
        importing = nil
        let report = ImportReport(results: results)
        reloadOwned()
        let (made, taken) = addPlaylists(playlistsRead)
        for list in playlistsRead where !taken.contains(list.file) { useless.insert(path(list.file)) }
        if take {
            for file in taken { try? FileManager.default.removeItem(at: file) }
            await Self.offMain { for url in urls where url.hasDirectoryPath { Self.clearEmptyFolders(in: url) } }
        }
        let songs = results.isEmpty && (!made.isEmpty || shows != nil) ? made
            : importSummary(report) + (covers > 0 ? " · \(covers) \(covers == 1 ? "cover" : "covers") found" : "") + (made.isEmpty ? "" : " · \(made)")
        if let shows {
            // Songs that came in as well are shown below, and a file left in the folder moves nobody.
            subscribed(to: shows, after: songs, stay: !results.isEmpty || selection.origin == .dropped)
        } else {
            notice = songs
        }
        prefetchCovers()
        // Open the matching section when the listener is still where the import began. Anywhere
        // else they are left to what they are doing.
        guard !results.isEmpty, navigation.page.screen == cameFrom.screen else { return useless }
        switch selection.origin {
        case .picked:
            showImported(report, asAudiobook: asAudiobook)
        case .opened:
            // One song opened from another app was opened to be heard.
            if results.count == 1, let id = report.added.first ?? report.duplicates.first, let track = owned.first(where: { $0.id == id }), !track.isAudiobook {
                showOwnedCollection()
                play(track, in: [track])
            } else {
                showImported(report, asAudiobook: asAudiobook)
            }
        case .dropped: break
        }
        return useless
    }

    /// Makes playlists of the lists found in M3U files, of the songs on the phone. One that was
    /// brought in before and has not changed is not made again. Says what was made, and hands back
    /// the files that are playlists here now.
    private func addPlaylists(_ found: [FoundPlaylist]) -> (said: String, taken: [URL]) {
        guard !found.isEmpty else { return ("", []) }
        let songs = owned.filter { !podcasts.holds($0.id) && !$0.isAudiobook }
        var made: [String] = []
        var taken: [URL] = []
        for next in found {
            let name = next.name
            let ids = playlistSongs(next.paths, in: songs)
            guard !ids.isEmpty else { continue }
            taken.append(next.file)
            if playlists.lists.contains(where: { $0.name == name && $0.trackIDs == ids }) { continue }
            let list = playlists.create(named: name)
            playlists.add(ids, to: list.id)
            made.append(name)
        }
        if !made.isEmpty { savePlaylists() }
        let said = made.count == 1 ? "Playlist \(made[0]) added"
            : made.count > 1 ? "\(made.count) playlists added"
            : taken.count < found.count ? "None of that playlist’s songs are on this iPhone" : "That playlist is here already"
        return (said, taken)
    }

    // MARK: The app's folder in Files

    /// The folder other apps see as "1Pod" in Files, and a computer sees in the Finder. What is put
    /// there is moved into the library. A file still being copied is left until it stops growing.
    private func takeDroppedFiles() {
        guard !sweeping else { return }
        let folder = URL.documentsDirectory
        let note = folder.appendingPathComponent("Put music here.txt")
        if !FileManager.default.fileExists(atPath: note.path) { try? Data(Self.folderNote.utf8).write(to: note) }
        sweeping = true
        Task { [weak self] in
            var found = await Self.offMain { Self.dropped(in: folder) }
            // What nothing could be made of the last time is not tried, and complained of, again.
            let refused = UserDefaults.standard.dictionary(forKey: Self.refusedKey) as? [String: Int] ?? [:]
            while !found.isEmpty, found != refused {
                try? await Task.sleep(for: .seconds(2))
                let now = await Self.offMain { Self.dropped(in: folder) }
                if now == found { break }
                found = now
            }
            guard let self else { return }
            guard found.contains(where: { refused[$0.key] != $0.value }) else {
                self.sweeping = false
                return
            }
            // A playlist that found none of its songs is asked about them again when others come.
            let new = found.keys.filter { found[$0] != refused[$0] || isPlaylistFile(($0 as NSString).pathExtension) }
            // A file left over in the Inbox goes in by itself, and a folder as the folder it is.
            let tops = Set(new.map { path in path.hasPrefix("Inbox/") ? path : path.split(separator: "/").first.map(String.init) ?? path }).sorted()
            let root = folder.standardizedFileURL.path + "/"
            self.importsWaiting.append(Selection(
                urls: tops.map { folder.appendingPathComponent($0) }, origin: .dropped, take: true, only: Set(new.map { root + $0 }),
                done: { [weak self] useless in
                    let left = found.filter { useless.contains(root + $0.key) || (refused[$0.key] == $0.value && !new.contains($0.key)) }
                    UserDefaults.standard.set(left, forKey: Self.refusedKey)
                    self?.sweeping = false
                }
            ))
            self.importNext()
        }
    }

    private static let refusedKey = "refusedFiles"

    private static let folderNote = """
    Put songs, audiobooks, folders of them, playlists (M3U) and lists of podcasts (OPML) in this folder.
    1Pod moves them into its library the next time you open it.

    """

    /// What the folder holds that the library takes, by its path in the folder, with its size.
    nonisolated private static func dropped(in folder: URL) -> [String: Int] {
        var found: [String: Int] = [:]
        let lists = playlistFiles(in: folder) + ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []).filter { $0.pathExtension.lowercased() == "opml" }
        for file in audioFiles(in: folder) + lists {
            let path = file.standardizedFileURL.path
            let root = folder.standardizedFileURL.path
            guard path.hasPrefix(root + "/") else { continue }
            let place = String(path.dropFirst(root.count + 1))
            let values = try? file.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            // One just opened from another app is being added already. One left from before is not.
            if place.hasPrefix("Inbox/"), Date.now.timeIntervalSince(values?.contentModificationDate ?? .now) < 600 { continue }
            found[place] = values?.fileSize ?? 0
        }
        return found
    }

    /// Clears away the folders the library took everything out of. One with anything left in it stays.
    nonisolated private static func clearEmptyFolders(in folder: URL) {
        let inside = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        for next in inside where (try? next.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == true { clearEmptyFolders(in: next) }
        let left = ((try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? ["?"]).filter { $0 != ".DS_Store" }
        if left.isEmpty { try? FileManager.default.removeItem(at: folder) }
    }

    /// Opens the section that shows what an import brought in: Audiobooks when it was all books,
    /// which Songs leaves out, and Songs otherwise.
    private func showImported(_ report: ImportReport, asAudiobook: Bool = false) {
        let addedTracks = report.added.compactMap { id in owned.first { $0.id == id } }
        let addedAudiobooks = asAudiobook || (!addedTracks.isEmpty && addedTracks.allSatisfy(\.isAudiobook))
        if addedAudiobooks, !report.added.isEmpty {
            showOwnedCollection()
            if case .audiobooks = navigation.page {
                navigation.page = .audiobooks(index: 0)
            } else {
                forward = true
                navigation.backStack = [.home(index: 2)]
                navigation.page = .audiobooks(index: 0)
            }
        } else {
            send(.importFinished(added: report.added.count, loaded: playback.track?.id))
        }
    }

    private func importSummary(_ report: ImportReport) -> String {
        var text = importNotice(report)
        if let reconnect = try? store.reconnectNotice() {
            text = text == "No audio files selected." ? reconnect : "\(text) · \(reconnect)"
        }
        return text
    }

    private func refreshLinks() {
        for folder in (try? store.linkedFolders()) ?? [] {
            var stale = false
            guard let url = try? URL(resolvingBookmarkData: folder.bookmark, options: [], relativeTo: nil, bookmarkDataIsStale: &stale) else {
                _ = try? store.applyProbe(id: folder.id, probe: nil)
                continue
            }
            let granted = withScopedAccess(
                start: { url.startAccessingSecurityScopedResource() },
                stop: { url.stopAccessingSecurityScopedResource() }
            ) { () -> Bool in
                if stale, let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
                    _ = try? store.linkFolder(displayPath: folder.displayPath, bookmark: bookmark)
                } else {
                    _ = try? store.applyProbe(id: folder.id, probe: LinkProbe(readable: true, stale: stale))
                }
                return true
            }
            if granted == nil {
                _ = try? store.applyProbe(id: folder.id, probe: LinkProbe(readable: false, stale: stale))
            }
        }
        if let reconnect = try? store.reconnectNotice() {
            notice = reconnect
        }
    }

    // MARK: Apple Watch

    private struct WatchChoice: Codable {
        var picks: [WatchPick]
    }

    private func saveWatch() {
        if let data = try? JSONEncoder().encode(WatchChoice(picks: watchPicks)) {
            try? data.write(to: watchFile, options: .atomic)
        }
        offerWatchSoon()
    }

    /// Puts it on the watch, or takes it off, and says which.
    func toggleWatch(_ pick: WatchPick) {
        let adding = !watchPicks.contains(pick)
        watchPicks = toggled(pick, in: watchPicks)
        saveWatch()
        if adding, !watch.hasWatch {
            notice = "No Apple Watch is paired with this iPhone."
        } else if adding, !watch.hasWatchApp {
            notice = "It goes over once 1Pod is on your Apple Watch. Install it from the Watch app."
        } else {
            notice = adding ? "Added to Apple Watch" : "Taken off Apple Watch"
        }
    }

    private func takeOffWatch(_ pick: WatchPick) {
        guard watchPicks.contains(pick) else { return }
        toggleWatch(pick)
    }

    /// The row on a list's page, or in a song or album menu, that puts it on the watch or shows
    /// it is there.
    func watchRow(_ pick: WatchPick) -> LCDRow {
        watchPicks.contains(pick) ? LCDRow(title: "On Apple Watch", hint: "✓") : LCDRow(title: "Add to Apple Watch", hint: "+")
    }

    /// What a song or album menu would put on the watch: the book, the album, or the one song.
    private func heldWatchPick() -> WatchPick? {
        let held = heldTracks
        // The watch is sent files. A song played from a server has none on the phone.
        guard let first = held.first, held.allSatisfy(listable) else { return nil }
        switch navigation.page {
        case .albumMenu(let key, _):
            return held.allSatisfy(\.isAudiobook) ? .audiobook(audiobookKey(for: first)) : .album(key)
        case .songMenu:
            if held.count > 1 { return held.allSatisfy(\.isAudiobook) ? .audiobook(audiobookKey(for: first)) : .album(AlbumKey(artist: first.groupingArtist, title: first.album)) }
            return first.isAudiobook ? .audiobook(audiobookKey(for: first)) : .song(first.id)
        default:
            return nil
        }
    }

    /// What a pick is called on the watch and on the Watch page.
    private func watchTitle(_ pick: WatchPick) -> String {
        switch pick {
        case .smart(let kind): return kind.title
        case .mix(let mix): return mix.title
        case .onTheGo: return "On-The-Go"
        case .playlist(let id): return playlists.list(id)?.name ?? "Playlist"
        case .album(let key): return key.title.isEmpty ? "Album" : key.title
        case .song(let id): return resolve(id)?.title ?? "Song"
        case .audiobook(let key): return key.title
        case .podcast(let feed): return podcasts.shows.first { $0.feed == feed }?.title ?? "Podcast"
        }
    }

    /// The pick's tracks, as its page lists them now.
    private func watchTracks(_ pick: WatchPick) -> [Track] {
        switch pick {
        case .smart(let kind): return playlistTracks(kind)
        case .mix(let mix): return mixTracks(mix)
        case .onTheGo: return onTheGoSongs.map(\.track)
        case .playlist(let id): return playlists.list(id).map { listedSongs($0.items).map(\.track) } ?? []
        case .album(let key): return groupAlbums(tracks).first { $0.key == key }?.tracks ?? []
        case .song(let id): return resolve(id).map { [$0] } ?? []
        case .audiobook(let key): return audiobooks.first { $0.key == key }?.tracks ?? []
        case .podcast(let feed): return (podcasts.episodes[feed] ?? []).compactMap { ownedTrack(for: $0) }
        }
    }

    /// Settings › Advanced › Apple Watch: how much is on the watch, then each thing on it, a press
    /// taking it off, and a way to take everything off.
    private func watchEntries() -> [(row: LCDRow, pick: WatchPick?, all: Bool)] {
        guard !watchPicks.isEmpty else {
            return [
                (LCDRow(title: "Nothing on Apple Watch yet"), nil, false),
                (LCDRow(title: "Hold the center on an album"), nil, false),
                (LCDRow(title: "or open a playlist or a book"), nil, false),
            ]
        }
        let size = ByteCountFormatter.string(fromByteCount: watchSent.bytes, countStyle: .file)
        var entries: [(row: LCDRow, pick: WatchPick?, all: Bool)] = [(LCDRow(title: "\(watchSent.files) on the watch", hint: size), nil, false)]
        for pick in watchPicks {
            entries.append((LCDRow(title: watchTitle(pick), hint: watchSent.counts[pick].map(String.init) ?? "–"), pick, false))
        }
        entries.append((LCDRow(title: "Take All Off"), nil, true))
        return entries
    }

    /// Sends the watch the chosen list a moment from now, once a burst of changes has settled.
    private func offerWatchSoon() {
        watchRefresh?.cancel()
        watchRefresh = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            self?.offerWatch()
        }
    }

    /// What is on the watch, as lists of files on this iPhone, as much as the watch holds.
    /// Nothing chosen sends nothing, and the watch lets its songs go.
    private func offerWatch() {
        // The demo songs are on screen, and the lists are read from what is. The watch keeps the
        // listener's own until they are back.
        if navigation.collection == .demo, !owned.isEmpty { return }
        var files: [TrackID: URL] = [:]
        var sizes: [TrackID: Int64] = [:]
        let wanted = watchPicks.map { WatchList(title: watchTitle($0), tracks: watchTracks($0)) }
        let lists = watchLists(wanted, bytes: { track in
            if let known = sizes[track.id] { return known }
            guard let url = self.fileURL(track), url.isFileURL,
                  let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize else { return nil }
            files[track.id] = url
            sizes[track.id] = Int64(size)
            return Int64(size)
        })
        var counts: [WatchPick: Int] = [:]
        for (pick, list) in zip(watchPicks, wanted) {
            counts[pick] = lists.first { $0.title == list.title && Set($0.tracks.map(\.id)).isSubset(of: Set(list.tracks.map(\.id))) }?.tracks.count ?? 0
        }
        let distinct = Set(lists.flatMap { $0.tracks.map(\.id) })
        watchSent = (distinct.count, distinct.reduce(0) { $0 + (sizes[$1] ?? 0) }, counts)
        watch.offer(lists.map { list in (list.title, list.tracks.compactMap { track in files[track.id].map { (track, $0) } }) }, finish: navigation.settings.shell)
    }

    func fileURL(_ track: Track) -> URL? {
        if track.collection == .demo {
            return DemoCatalog.fileURL(id: track.id, audioDirectory: audioDirectory)
        }
        if track.id.isFromMediaLibrary { return appleLibrary.url(for: track.id) }
        if let fetched = cloudTracks[track.id.rawValue] {
            return cloud.isLocal(fetched.item) ? cloud.local(fetched.item) : nil
        }
        if let streamed = serverTracks[track.id.rawValue] { return server.streamURL(streamed.song) }
        if let streamed = streams[track.id.rawValue] { return streamed.address }
        if track.id.isRadio { return radioChoices[track.id.rawValue]?.first }
        return try? store.fileURL(for: track.id)
    }

    private func apply(_ request: TransportRequest) {
        // However it was asked for, from the wheel or from the lock screen, the lock screen is told.
        defer { publishNowPlaying() }
        switch request {
        case .toggle:
            if playback.engine.isPlaying {
                remotePause()
                return
            } else {
                remotePlay()
                return
            }
        case .play(let id):
            // Looked up first: a choice that cannot play leaves the list playing as it was, and says so.
            let picked = resolve(id)
            guard let track = picked, track.available, let url = fileURL(track) else {
                queueForNextPlay = nil
                shuffleForNextPlay = nil
                refusedPlay = true
                notice = picked.map { "Could not play \($0.title)." } ?? "Could not play that song."
                return
            }
            newStart()
            stayAwake()
            // A track plays on through the list it was chosen from, in the order Shuffle gives.
            let source = queueForNextPlay
            // Books, episodes and stations are heard in order whatever Shuffle says.
            let inOrder = source?.contains { $0.isAudiobook || podcasts.holds($0.id) || $0.id.isRadio } == true
            let shuffle = shuffleForNextPlay ?? (inOrder ? .off : navigation.settings.shuffle)
            queueForNextPlay = nil
            shuffleForNextPlay = nil
            var place: Int?
            if let source, let chosen = source.firstIndex(where: { $0.id == id }) {
                let order = playOrder(source, from: chosen, shuffle: shuffle)
                queueSource = source
                queue = order.tracks
                place = order.index
            } else {
                queueSource = nil
                queue = nil
            }
            if playback.track?.id != track.id {
                recordBookProgress(force: true)
                countIfHeard()
                streamFailure = nil
            }
            countedPlay = nil
            engine.setRate(rate(for: track))
            if track.isAudiobook { loadChapters(for: track) }
            // Chosen again, a stream that failed is opened again, and so is a station that was paused.
            if playback.track?.id == track.id, engine.failed || (track.id.isRadio && !playback.engine.isPlaying) {
                streamFailure = nil
                try? engine.load(url)
            }
            let previous = playback.track?.id
            try? playback.play(track, url: url, collection: track.collection, at: place ?? playingList.firstIndex { $0.id == id })
            resumeIfEpisode(from: previous)
            navigation.selectedTrackID = id
            navigation.surface = .player
            if previous != track.id { tidyHeard() }
            if let fetched = cloudTracks[id.rawValue] { fetchNextCloudFile(after: fetched.item) }
        case .shuffleAll:
            let all = tracks
            guard !all.isEmpty else { return }
            queueForNextPlay = all
            shuffleForNextPlay = navigation.settings.shuffle == .albums ? .albums : .songs
            apply(.play(all[Int.random(in: all.indices)].id))
            return
        case .skip(let delta) where playback.track?.id.isRadio == true:
            tune(by: delta)
        case .seek where playback.track?.id.isRadio == true:
            // There is nowhere to seek to in a live stream.
            if navigation.settings.haptics { haptics.bump() }
        case .skip(let delta) where playback.track?.isAudiobook == true && playingList.count == 1:
            guard let track = playback.track else { break }
            if let chapters = chaptersCache[track.id], chapters.count > 1 {
                if let target = chapterSkipTarget(from: playback.engine.position, delta: delta, chapters: chapters) {
                    playback.seek(to: target)
                    recordBookProgress(force: true)
                } else if navigation.settings.haptics {
                    haptics.bump()
                }
            } else {
                playback.seek(by: Double(delta) * 30)
                recordBookProgress(force: true)
            }
        case .skip(let delta):
            newStart()
            stayAwake()
            recordBookProgress(force: true)
            if delta > 0 { countIfHeard() }
            let previous = playback.track?.id
            try? playback.skip(delta: delta, tracks: playingList, url: { self.fileURL($0) })
            resumeIfEpisode(from: previous)
            countedPlay = nil
            if let next = playback.track {
                engine.setRate(rate(for: next))
                if next.isAudiobook { loadChapters(for: next) }
            }
            navigation.selectedTrackID = playback.track?.id ?? navigation.selectedTrackID
        case .seek(let by):
            let step = (playback.track?.isAudiobook == true && duration >= 900) ? by * 5 : by
            playback.seek(by: step)
            recordBookProgress(force: true)
        }
        persistPlayback()
        syncSession()
    }

    private func handleSession(_ command: SessionCommand) {
        switch session.handle(command) {
        case .play:
            remotePlay()
        case .pause:
            remotePause()
        case .toggle:
            // Straight to the player, as play and pause are: a press on the headphones is not a
            // press on the wheel, so it neither taps nor clicks.
            apply(.toggle)
            syncSession()
        case .next:
            apply(.skip(1))
        case .previous:
            apply(.skip(-1))
        case .seek(let time):
            seekAbsolute(time)
        case .none:
            syncSession()
            publishNowPlaying()
        }
    }

    private func remotePlay() {
        // Started from the headphones or the lock screen, the music does not play over the quiz.
        extras.quiz.pause()
        if playback.engine.isPlaying {
            syncSession()
            return
        }
        // What the display names is what plays. After the collection is switched, that is
        // no longer the track the engine has loaded.
        if let track = currentTrack ?? playback.track, let url = fileURL(track) {
            if playback.track?.id != track.id {
                recordBookProgress(force: true)
                countIfHeard()
            }
            engine.setRate(rate(for: track))
            if track.isAudiobook { loadChapters(for: track) }
            // A stream that failed is opened again, so Play works once the server is back. A
            // station is always opened again: what was heard before the pause is in the past.
            if engine.failed || track.id.isRadio, playback.track?.id == track.id {
                let reached = elapsed
                streamFailure = nil
                try? engine.load(url)
                if !track.id.isRadio, reached > 1 { engine.seek(to: reached) }
            } else if playback.track?.id == track.id, !track.id.isRadio, duration > 1, elapsed >= duration - 0.5 {
                // Pressing Play at the very end of a track restarts it from 0:00.
                playback.seek(to: 0)
                countedPlay = nil
            } else if playback.track?.id == track.id, speed(of: track) != nil {
                let left = track.isAudiobook ? bookmarks[audiobookKey(for: track).storageKey]?.updatedAtMillis : resumePoints.points[track.id.rawValue]?.updatedMillis
                let back = rewind(since: left)
                if back > 0, elapsed > back { playback.seek(to: elapsed - back) }
            }
            try? playback.play(track, url: url, collection: track.collection, at: playback.track?.id == track.id ? playback.listIndex : playingList.firstIndex { $0.id == track.id })
            navigation.selectedTrackID = track.id
        }
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private func remotePause() {
        recordBookProgress(force: true)
        playback.pause()
        keepPlayingBookInStep()
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private func seekAbsolute(_ time: TimeInterval) {
        guard playback.track?.id.isRadio != true else { return }
        playback.seek(to: time)
        recordBookProgress(force: true)
        persistPlayback()
        publishNowPlaying()
    }

    /// The song to have ready when the one playing ends, for no silence between the songs of an
    /// album. Books and episodes keep their place at the very end, so the player stays on them.
    private func fileToFollow() -> URL? {
        guard let track = playback.track, !track.isAudiobook, !podcasts.holds(track.id), sleep.setting != .endOfTrack else { return nil }
        return playback.following(tracks: playingList, url: { fileURL($0) }, repeatMode: navigation.settings.repeatMode)
    }

    private func trackEnded() {
        stayAwake()
        if let track = playback.track, track.id.isRadio {
            // A station does not end. Its connection did, so it is made again, unless that just happened.
            guard let url = fileURL(track), Date.now.timeIntervalSince(lastReconnect) > 10 else {
                playback.pause()
                refreshPlayback()
                notice = "\(track.title) stopped."
                return
            }
            lastReconnect = .now
            try? engine.load(url)
            try? playback.play(track, url: url, collection: track.collection)
            return
        }
        recordBookProgress(force: true)
        countPlay(of: playback.track)
        let endedTrack = playback.track
        if let endedTrack, podcasts.holds(endedTrack.id) {
            resumePoints.finished(endedTrack.id, atMillis: Int64(Date.now.timeIntervalSince1970 * 1000))
            saveResumePoints()
        }
        // The timer waited for this song. The next is made ready, unheard, for whenever Play is pressed.
        let wasLast = sleep.trackEnded()
        if wasLast { engine.level = 0 }
        let ended = (playback.track?.id, playback.listIndex)
        // Books and episodes are not repeated: one heard to its end is finished.
        let spoken = endedTrack.map { $0.isAudiobook || podcasts.holds($0.id) } ?? false
        try? playback.advanceAfterEnd(tracks: playingList, url: { self.fileURL($0) }, repeatMode: spoken ? .off : navigation.settings.repeatMode)
        // The next song, or the same one again, starts to count afresh. A list that stopped at its end does not.
        if playback.engine.isPlaying || (playback.track?.id, playback.listIndex) != ended { countedPlay = nil }
        resumeIfEpisode(from: endedTrack?.id)
        // A book whose last part ended is finished. Marked after its place is noted below, which would undo it.
        let bookEnded = endedTrack.map { $0.isAudiobook && !playback.engine.isPlaying && playback.track?.id == $0.id } ?? false
        if let next = playback.track {
            engine.setRate(rate(for: next))
            if next.isAudiobook {
                loadChapters(for: next)
                recordBookProgress(force: true)
            }
        }
        navigation.selectedTrackID = playback.track?.id ?? navigation.selectedTrackID
        if bookEnded, let endedTrack { finishBook(endedTrack) }
        if wasLast { playback.pause() }
        tidyHeard()
        persistPlayback()
        syncSession()
        publishNowPlaying()
    }

    private func syncSession() {
        session.notePlayback(isPlaying: playback.engine.isPlaying)
    }

    func persistPlayback() {
        try? store.saveCheckpoint(playback.checkpoint)
        saveQueue()
        refreshPlayback()
    }

    /// What the lock screen, the Dynamic Island and the rest are told about a track.
    private func info(for track: Track) -> NowPlayingInfo {
        // They lead with the song a station says it is playing.
        var shown = track
        if track.id.isRadio, !radioTitle.isEmpty {
            shown.title = radioTitle
            shown.artist = track.title
        }
        let known = playback.engine.duration
        return nowPlayingInfo(
            track: shown,
            position: playback.engine.position,
            duration: known > 0 ? known : expectedDuration(),
            playing: playback.engine.isPlaying,
            speed: Double(engine.playbackRate)
        )
    }

    func publishNowPlaying() {
        // While MPMusicPlayerController owns playback for a cloud/Apple Music track, it manages
        // the lock screen and Control Center itself.
        guard !engine.usesSystemMusicPlayer else {
            gate.reset()
            return
        }
        guard let track = playback.track ?? currentTrack else {
            gate.reset()
            system.clear()
            return
        }
        let list = playingList
        let index = list.firstIndex { $0.id == track.id }
        let cover = systemCover(for: track)
        let info = info(for: track)
        let extra = "\(track.id.rawValue)|\(cover?.key ?? "")|\(index ?? -1)|\(list.count)"
        guard gate.pass(info, extra: extra, now: ProcessInfo.processInfo.systemUptime) else { return }
        system.update(info, cover: cover, index: index, count: list.count, live: track.id.isRadio)
        warmCovers(around: index, in: list)
        measureLoudness(around: index, in: list)
    }

    /// Asks the phone for a little time while a track gives way to the next. With the app in the
    /// background and no sound, it could otherwise be put to sleep before the next one starts.
    private func stayAwake() {
        guard awake == .invalid else { return }
        awake = UIApplication.shared.beginBackgroundTask(withName: "next track") { [weak self] in
            MainActor.assumeIsolated { self?.letSleep() }
        }
        Task { [weak self] in
            for _ in 0..<100 {
                try? await Task.sleep(for: .milliseconds(200))
                guard let self, self.awake != .invalid else { return }
                if self.engine.isAdvancing || !self.engine.isPlaying { break }
            }
            self?.letSleep()
        }
    }

    private func letSleep() {
        guard awake != .invalid else { return }
        UIApplication.shared.endBackgroundTask(awake)
        awake = .invalid
    }

    /// The picture iOS shows for a track outside the app: on the lock screen, in Control Center
    /// and in the Dynamic Island. It is the cover the LCD shows. A track with none gets the same
    /// sleeve the LCD draws for it, so those screens are never left with an empty square.
    private func systemCover(for track: Track) -> (key: String, image: UIImage)? {
        if let sharp = sharpCover, sharp.id == track.id, let image = sharp.image {
            return (track.id.rawValue + "/full", image)
        }
        if let image = cover(for: track) {
            sharpen(track)
            return (track.id.rawValue + "/cover", image)
        }
        if let name = sleeveAsset(track.album), let image = UIImage(named: name) {
            return ("sleeve/" + name, image)
        }
        return ("sleeve/blank", blankSleeve)
    }

    /// The sleeve the LCD draws for a file with no cover, drawn here without the graphics
    /// processor, which an app in the background may not use.
    private static func drawBlankSleeve() -> UIImage {
        let side: CGFloat = 600
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { context in
            let pen = context.cgContext
            pen.setFillColor(UIColor(Theme.lcdTitle).cgColor)
            pen.fill(CGRect(x: 0, y: 0, width: side, height: side))
            pen.setStrokeColor(UIColor(Theme.lcdRule).cgColor)
            pen.setLineWidth(side * 0.02)
            for ring in 1..<6 {
                let inset = CGFloat(ring) * side * 0.075
                pen.strokeEllipse(in: CGRect(x: 0, y: 0, width: side, height: side).insetBy(dx: inset, dy: inset))
            }
            pen.setFillColor(UIColor(Theme.lcdInk).withAlphaComponent(0.8).cgColor)
            pen.fillEllipse(in: CGRect(x: side * 0.45, y: side * 0.45, width: side * 0.1, height: side * 0.1))
        }
    }

    /// The library keeps covers small. The lock screen can show one across the whole display, so
    /// for the track that is playing the picture is read again from the file, at full size.
    private func sharpen(_ track: Track) {
        guard sharpCover?.id != track.id, track.collection == .owned, cloudTracks[track.id.rawValue] == nil else { return }
        if track.id.isFromMediaLibrary {
            sharpCover = (track.id, nil)
            sharpJob?.cancel()
            sharpJob = Task { [weak self] in
                guard let self, let image = await self.appleLibrary.fullCover(for: track.id) else { return }
                guard !Task.isCancelled, self.sharpCover?.id == track.id, image.size.width > 620 else { return }
                self.sharpCover = (track.id, image)
                self.publishNowPlaying()
            }
            return
        }
        guard let file = try? store.fileURL(for: track.id) else { return }
        sharpCover = (track.id, nil)
        sharpJob?.cancel()
        sharpJob = Task { [weak self] in
            let image = await Self.offMain { readTags(file: file).artwork.flatMap { Lookup.picture($0.bytes, maxPixel: 1400) } }
            guard !Task.isCancelled, let self, self.sharpCover?.id == track.id, let image, image.size.width > 620 else { return }
            self.sharpCover = (track.id, image)
            self.publishNowPlaying()
        }
    }

    private var currentTrack: Track? {
        shownTrack
    }

    private func track(_ id: TrackID, in collection: CollectionKind) -> Track? {
        if collection == .owned {
            return owned.first { $0.id == id } ?? appleLibrary.track(for: id)
        }
        return demo.first { $0.id == id }
    }
}
