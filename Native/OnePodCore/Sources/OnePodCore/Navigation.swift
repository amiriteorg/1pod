import Foundation

public enum Surface: String, Codable, Equatable, Sendable {
    case library
    case player
}

/// Small programs under Extras. Each one takes over the LCD and reads the wheel itself.
public enum ExtraApp: String, Codable, Equatable, Sendable, CaseIterable {
    case camera
    case photos
    case clock
    case snake
    case brick
    case quiz

    public var title: String {
        switch self {
        case .camera: return "Camera"
        case .photos: return "Photos"
        case .clock: return "Clock"
        case .snake: return "Snake"
        case .brick: return "Brick"
        case .quiz: return "Music Quiz"
        }
    }
}

/// The parts of Settings that have a page of their own, so the first page stays short.
public enum SettingsGroup: String, Codable, Equatable, Hashable, Sendable, CaseIterable {
    case sound
    case look
    case spoken

    public var title: String {
        switch self {
        case .sound: return "Sound"
        case .look: return "Look"
        case .spoken: return "Podcasts & Books"
        }
    }
}

public enum Page: Equatable, Codable, Sendable {
    case home(index: Int)
    /// Music browsing hub: Album Shelf, Playlists, Artists, Songs, Folders, Search.
    case music(index: Int)
    case shelf(index: Int)
    case album(AlbumKey, index: Int)
    case songs(index: Int)
    case artists(index: Int)
    case artist(String, index: Int)
    case artistSongs(String, index: Int)
    case folders(index: Int)
    case folder(String, index: Int)
    /// Every album, A to Z, and the albums marked as compilations.
    case albums(index: Int)
    case compilations(index: Int)
    /// Every genre, A to Z; a genre's albums; and all its songs.
    case genres(index: Int)
    case genre(String, index: Int)
    case genreSongs(String, index: Int)
    /// Audiobooks hub and individual book screen (chapters / parts / resume). The app supplies the rows.
    case audiobooks(index: Int)
    case audiobook(BookKey, index: Int)
    case settings(index: Int)
    case importMusic(index: Int)
    case extras(index: Int)
    case extra(ExtraApp)
    /// Podcast pages. Their rows come from the app's podcast store, not from the track list.
    case podcasts(index: Int)
    case podcastSearch(index: Int)
    case podcastShow(PodcastRef, index: Int)
    /// The newest episodes of every show in one list. What can be done with a show, and with an
    /// episode that is not on the phone: held center on it.
    case latestEpisodes(index: Int)
    case podcastMenu(PodcastRef, index: Int)
    case episodeMenu(PodcastRef, String, index: Int)
    /// Library pages filled by the app: a search over the song index, and the smart playlists.
    case search(index: Int)
    case playlists(index: Int)
    case playlist(SmartPlaylist, index: Int)
    /// Genre Mixes and Mood Mixes, which list the mixes 1Pod draws each day, and one mix's songs.
    /// The app supplies the rows.
    case genreMixes(index: Int)
    case moodMixes(index: Int)
    case mix(DailyMix, index: Int)
    case artistInfo(String)
    case about
    /// The app icons to choose from. The app supplies the rows.
    case icons(index: Int)
    /// Settings › Sound, Look, and Podcasts & Books.
    case settingsGroup(SettingsGroup, index: Int)
    /// Settings › Sound › EQ: the sound settings to choose from.
    case equalizer(index: Int)
    /// Settings › Accounts: every place the listener can sign in to. The app supplies the rows.
    case accounts(index: Int)
    /// Settings › Storage: what takes up the phone, and one part of it. The app supplies the rows.
    case storage(index: Int)
    case storagePart(StoragePart, index: Int)
    /// Settings › Advanced: what few listeners need, each off until turned on. The app supplies the rows.
    case advanced(index: Int)
    /// Settings › Advanced › Apple Watch: what is on the watch, each to take off. The app supplies the rows.
    case watch(index: Int)
    /// Internet radio: the stations kept, a list of them, the genres, and a search. The app supplies the rows.
    case radio(index: Int)
    case radioGenres(index: Int)
    case radioList(RadioList, index: Int)
    case radioSearch(index: Int)
    /// LibriVox and the Internet Archive's free music: a shelf, a search of it, and one book or
    /// recording on it. The app supplies the rows.
    case archive(ArchiveShelf, index: Int)
    case archiveSearch(ArchiveShelf, index: Int)
    case archiveItem(ArchiveShelf, ArchiveItem, index: Int)
    /// A place on the listener's own Audiobookshelf. The app supplies the rows.
    case bookServer(ShelfPlace, index: Int)
    /// A folder on the listener's Nextcloud. The empty path is the top of their files.
    case cloud(String, index: Int)
    /// A place on the listener's own music server. The app supplies the rows.
    case server(ServerPlace, index: Int)
    case serverSearch(index: Int)
    /// The iPhone's own iTunes / Music library of owned, DRM-free music (and optional cloud playback).
    case mediaLibrary(index: Int)
    /// A playlist synced or built in the iPhone's iTunes / Music library. The app supplies the rows.
    case mediaPlaylist(MediaLibraryPlaylistRef, index: Int)
    case nowPlaying(seekMode: Bool)
    /// What can be done with a song or an album: held center on it. The app supplies the rows.
    case songMenu(TrackID, index: Int)
    case albumMenu(AlbumKey, index: Int)
    /// On-The-Go, a playlist the listener made, the list of playlists to add songs to, and the
    /// question before songs are taken off the phone. The app supplies the rows.
    case onTheGo(index: Int)
    case userPlaylist(String, index: Int)
    case addToPlaylist(index: Int)
    case confirmDelete(index: Int)

    public var index: Int {
        switch self {
        case .albums(let index), .compilations(let index), .genres(let index):
            return index
        case .genre(_, let index), .genreSongs(_, let index):
            return index
        case .home(let index), .music(let index), .shelf(let index), .songs(let index), .artists(let index), .folders(let index), .audiobooks(let index), .settings(let index), .importMusic(let index), .extras(let index), .podcasts(let index), .podcastSearch(let index), .serverSearch(let index), .search(let index), .playlists(let index), .icons(let index), .equalizer(let index), .advanced(let index), .watch(let index), .mediaLibrary(let index):
            return index
        case .genreMixes(let index), .moodMixes(let index), .mix(_, let index):
            return index
        case .album(_, let index), .artist(_, let index), .artistSongs(_, let index), .folder(_, let index), .audiobook(_, let index), .podcastShow(_, let index), .playlist(_, let index), .cloud(_, let index), .server(_, let index), .mediaPlaylist(_, let index):
            return index
        case .songMenu(_, let index), .albumMenu(_, let index), .userPlaylist(_, let index):
            return index
        case .onTheGo(let index), .addToPlaylist(let index), .confirmDelete(let index):
            return index
        case .settingsGroup(_, let index), .accounts(let index), .storage(let index), .storagePart(_, let index), .radio(let index), .radioGenres(let index), .radioList(_, let index), .radioSearch(let index):
            return index
        case .latestEpisodes(let index), .podcastMenu(_, let index), .episodeMenu(_, _, let index), .archive(_, let index), .archiveSearch(_, let index), .archiveItem(_, _, let index), .bookServer(_, let index):
            return index
        case .nowPlaying, .extra, .artistInfo, .about:
            return 0
        }
    }

    public func replacingIndex(_ index: Int) -> Page {
        switch self {
        case .home: return .home(index: index)
        case .music: return .music(index: index)
        case .shelf: return .shelf(index: index)
        case .album(let key, _): return .album(key, index: index)
        case .songs: return .songs(index: index)
        case .artists: return .artists(index: index)
        case .artist(let name, _): return .artist(name, index: index)
        case .artistSongs(let name, _): return .artistSongs(name, index: index)
        case .folders: return .folders(index: index)
        case .folder(let name, _): return .folder(name, index: index)
        case .albums: return .albums(index: index)
        case .compilations: return .compilations(index: index)
        case .genres: return .genres(index: index)
        case .genre(let name, _): return .genre(name, index: index)
        case .genreSongs(let name, _): return .genreSongs(name, index: index)
        case .audiobooks: return .audiobooks(index: index)
        case .audiobook(let key, _): return .audiobook(key, index: index)
        case .settings: return .settings(index: index)
        case .importMusic: return .importMusic(index: index)
        case .extras: return .extras(index: index)
        case .extra(let app): return .extra(app)
        case .podcasts: return .podcasts(index: index)
        case .podcastSearch: return .podcastSearch(index: index)
        case .serverSearch: return .serverSearch(index: index)
        case .podcastShow(let show, _): return .podcastShow(show, index: index)
        case .search: return .search(index: index)
        case .playlists: return .playlists(index: index)
        case .playlist(let kind, _): return .playlist(kind, index: index)
        case .genreMixes: return .genreMixes(index: index)
        case .moodMixes: return .moodMixes(index: index)
        case .mix(let mix, _): return .mix(mix, index: index)
        case .artistInfo(let name): return .artistInfo(name)
        case .about: return .about
        case .icons: return .icons(index: index)
        case .equalizer: return .equalizer(index: index)
        case .settingsGroup(let group, _): return .settingsGroup(group, index: index)
        case .accounts: return .accounts(index: index)
        case .storage: return .storage(index: index)
        case .storagePart(let part, _): return .storagePart(part, index: index)
        case .advanced: return .advanced(index: index)
        case .watch: return .watch(index: index)
        case .latestEpisodes: return .latestEpisodes(index: index)
        case .podcastMenu(let show, _): return .podcastMenu(show, index: index)
        case .episodeMenu(let show, let episode, _): return .episodeMenu(show, episode, index: index)
        case .radio: return .radio(index: index)
        case .radioGenres: return .radioGenres(index: index)
        case .radioList(let list, _): return .radioList(list, index: index)
        case .radioSearch: return .radioSearch(index: index)
        case .archive(let shelf, _): return .archive(shelf, index: index)
        case .archiveSearch(let shelf, _): return .archiveSearch(shelf, index: index)
        case .archiveItem(let shelf, let item, _): return .archiveItem(shelf, item, index: index)
        case .bookServer(let place, _): return .bookServer(place, index: index)
        case .cloud(let path, _): return .cloud(path, index: index)
        case .server(let place, _): return .server(place, index: index)
        case .mediaLibrary: return .mediaLibrary(index: index)
        case .mediaPlaylist(let ref, _): return .mediaPlaylist(ref, index: index)
        case .nowPlaying(let seek): return .nowPlaying(seekMode: seek)
        case .songMenu(let id, _): return .songMenu(id, index: index)
        case .albumMenu(let key, _): return .albumMenu(key, index: index)
        case .onTheGo: return .onTheGo(index: index)
        case .userPlaylist(let id, _): return .userPlaylist(id, index: index)
        case .addToPlaylist: return .addToPlaylist(index: index)
        case .confirmDelete: return .confirmDelete(index: index)
        }
    }

    public var title: String {
        switch self {
        case .home: return "1Pod"
        case .music: return "Music"
        case .shelf: return "Album Shelf"
        case .album(let key, _): return key.title
        case .songs: return "Songs"
        case .artists: return "Artists"
        case .artist(let name, _): return name
        case .artistSongs(let name, _): return name
        case .folders: return "Folders"
        case .folder(let name, _): return name
        case .albums: return "Albums"
        case .compilations: return "Compilations"
        case .genres: return "Genres"
        case .genre(let name, _): return name
        case .genreSongs(let name, _): return name
        case .audiobooks: return "Audiobooks"
        case .audiobook(let key, _): return key.title
        case .settings: return "Settings"
        case .importMusic: return "Import"
        case .extras: return "Extras"
        case .extra(let app): return app.title
        case .podcasts: return "Podcasts"
        case .podcastSearch, .serverSearch, .radioSearch, .archiveSearch: return "Search"
        case .latestEpisodes: return "Latest Episodes"
        case .podcastMenu(let show, _): return show.title
        case .episodeMenu: return "Episode"
        case .radio: return "Radio"
        case .radioGenres: return "Genres"
        case .radioList(let list, _): return list.title
        case .archive(let shelf, _): return shelf.title
        case .archiveItem(_, let item, _): return item.title
        case .bookServer(let place, _): return place.title
        case .podcastShow(let show, _): return show.title
        case .search: return "Search"
        case .playlists: return "Playlists"
        case .playlist(let kind, _): return kind.title
        case .genreMixes: return "Genre Mixes"
        case .moodMixes: return "Mood Mixes"
        case .mix(let mix, _): return mix.title
        case .artistInfo(let name): return name
        case .about: return "About"
        case .icons: return "App icon"
        case .equalizer: return "EQ"
        case .settingsGroup(let group, _): return group.title
        case .accounts: return "Accounts"
        case .storage: return "Storage"
        case .storagePart(let part, _): return part.title
        case .advanced: return "Advanced"
        case .watch: return "Apple Watch"
        case .cloud(let path, _): return path.isEmpty ? "Nextcloud" : (path as NSString).lastPathComponent
        case .server(let place, _): return place.title
        case .mediaLibrary: return "iTunes library"
        case .mediaPlaylist(let ref, _): return ref.title
        case .nowPlaying(let seek): return seek ? "Seek" : "Now Playing"
        case .songMenu: return "Song"
        case .albumMenu(let key, _): return key.title
        case .onTheGo: return "On-The-Go"
        case .userPlaylist: return "Playlist"
        case .addToPlaylist: return "Add to Playlist"
        case .confirmDelete: return "Delete"
        }
    }
}

public struct NavigationState: Equatable, Sendable {
    public var surface: Surface
    public var page: Page
    public var backStack: [Page]
    public var collection: CollectionKind
    public var selectedTrackID: TrackID?
    public var settings: PlayerSettings

    public init(
        surface: Surface,
        page: Page,
        backStack: [Page] = [],
        collection: CollectionKind,
        selectedTrackID: TrackID?,
        settings: PlayerSettings = PlayerSettings()
    ) {
        self.surface = surface
        self.page = page
        self.backStack = backStack
        self.collection = collection
        self.selectedTrackID = selectedTrackID
        self.settings = settings
    }

    /// Where the app starts: what was playing, or else the first song. An episode or a part of a
    /// book is no song, and is shown only when it is what was playing.
    public static func launch(demo: [Track], owned: [Track], savedCollection: CollectionKind?, checkpoint: PlaybackCheckpoint?, settings: PlayerSettings, isEpisode: (Track) -> Bool = { _ in false }) -> NavigationState {
        let collection = savedCollection ?? (owned.isEmpty ? .demo : .owned)
        let tracks = collection == .owned ? owned : demo
        let selected = checkpoint.flatMap { saved in
            (collection == saved.collection ? tracks.first { $0.id == saved.trackID }?.id : nil)
        } ?? tracks.first { !$0.isAudiobook && !isEpisode($0) }?.id
        let page: Page = selected == nil ? .home(index: 0) : .nowPlaying(seekMode: false)
        return NavigationState(
            surface: .player,
            page: page,
            collection: collection,
            selectedTrackID: selected,
            settings: settings
        )
    }
}

public enum HapticCue: Equatable, Sendable {
    case selection
    case centerPress
}

public struct FeedbackEvent: Equatable, Sendable {
    public var haptic: HapticCue?
    public var click: Bool

    public static let silent = FeedbackEvent(haptic: nil, click: false)
}

public enum TransportRequest: Equatable, Sendable {
    case toggle
    case play(TrackID)
    case skip(Int)
    case seek(by: TimeInterval)
    /// Every song of the collection, in any order.
    case shuffleAll
}

public enum ImportPresentation: Equatable, Sendable {
    case files
    case folder
    /// The sheet for typing a web address.
    case link
}

public struct NavEffect: Equatable, Sendable {
    public var feedback: FeedbackEvent
    public var transport: TransportRequest?
    public var present: ImportPresentation?

    public static let none = NavEffect(feedback: .silent, transport: nil, present: nil)
}

public enum NavCommand: Equatable, Sendable {
    case showLibrary
    case showPlayer
    case menu
    case select
    case wheel(Int)
    case playPause
    case previous
    case next
    case openImport
    case openMediaLibrary
    case openSettings
    case openAlbum(AlbumKey)
    case play(TrackID)
    /// An import added `added` songs. `loaded` is the track the player has loaded, playing or
    /// paused, if any: Now Playing stays on it.
    case importFinished(added: Int, loaded: TrackID?)
    case toggleCollection
    /// The center held down: what can be done with the song or album under the highlight.
    case hold
}

public enum MenuAction: Equatable, Sendable {
    case openNowPlaying
    case openMusic
    case openAudiobooks
    case openShelf
    case openArtists
    case openArtistSongs(String)
    case openSongs
    case openFolders
    case openAlbums
    case openCompilations
    case openGenres
    case openGenre(String)
    case openGenreSongs(String)
    case openImport
    case openPodcasts
    case openSearch
    case openPlaylists
    case openArtistInfo(String)
    case cycleMaterial
    case cycleDim
    case togglePosition
    case openAbout
    case openServer
    case openMediaLibrary
    case openIcons
    case openEqualizer
    case setEqualizer(EqualizerPreset)
    case toggleSoundCheck
    case openSettingsGroup(SettingsGroup)
    case openAccounts
    case openStorage
    case openAdvanced
    case openRadio
    case openArchive(ArchiveShelf)
    case addLink
    case cyclePodcastSpeed
    case cycleAudiobookSpeed
    case cycleAutoDownload
    case toggleRemoveHeard
    case toggleSmartRewind
    case cycleHapticStrength
    case openExtras
    case openExtra(ExtraApp)
    case openSettings
    case play(TrackID)
    case openAlbum(AlbumKey)
    case openArtist(String)
    case openFolder(String)
    case addFiles
    case addFolder
    case toggleCollection
    case cycleShell
    case cycleWheel
    case cycleLCD
    case toggleHaptics
    case toggleClicks
    case cycleShuffle
    case cycleRepeat
    case shuffleSongs
}

public struct MenuRow: Equatable, Sendable {
    public var title: String
    public var hint: String
    public var action: MenuAction
}

public struct NavStep: Equatable, Sendable {
    public var state: NavigationState
    public var effect: NavEffect
}

public func menuRows(page: Page, tracks: [Track], collection: CollectionKind, settings: PlayerSettings) -> [MenuRow] {
    switch page {
    case .home:
        return [
            MenuRow(title: "Now Playing", hint: "›", action: .openNowPlaying),
            MenuRow(title: "Music", hint: "›", action: .openMusic),
            MenuRow(title: "Audiobooks", hint: "›", action: .openAudiobooks),
            MenuRow(title: "Podcasts", hint: "›", action: .openPodcasts),
            MenuRow(title: "Radio", hint: "›", action: .openRadio),
        ] + (settings.server ? [MenuRow(title: "Music server", hint: "›", action: .openServer)] : []) + [
            MenuRow(title: "Import", hint: "›", action: .openImport),
            MenuRow(title: "Extras", hint: "›", action: .openExtras),
            MenuRow(title: "Settings", hint: "›", action: .openSettings),
        ]
    case .music:
        let browse = LibraryIndex.of(tracks)
        return [
            MenuRow(title: "Album Shelf", hint: "›", action: .openShelf),
            MenuRow(title: "Playlists", hint: "›", action: .openPlaylists),
            MenuRow(title: "Artists", hint: "›", action: .openArtists),
            MenuRow(title: "Albums", hint: "›", action: .openAlbums),
        ] + (browse.compilations.isEmpty ? [] : [MenuRow(title: "Compilations", hint: "›", action: .openCompilations)]) + [
            MenuRow(title: "Songs", hint: "›", action: .openSongs),
        ] + (browse.genres.isEmpty ? [] : [MenuRow(title: "Genres", hint: "›", action: .openGenres)]) + [
            MenuRow(title: "Folders", hint: "›", action: .openFolders),
            MenuRow(title: "Search", hint: "›", action: .openSearch),
            MenuRow(title: "Shuffle Songs", hint: "", action: .shuffleSongs),
        ]
    case .songs:
        return LibraryIndex.of(tracks).songs.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .albums:
        return LibraryIndex.of(tracks).albums.map { MenuRow(title: $0.title, hint: $0.artist, action: .openAlbum($0.key)) }
    case .compilations:
        return LibraryIndex.of(tracks).compilations.map { MenuRow(title: $0.title, hint: "›", action: .openAlbum($0.key)) }
    case .genres:
        return LibraryIndex.of(tracks).genres.map { MenuRow(title: $0, hint: "›", action: .openGenre($0)) }
    case .genre(let name, _):
        let index = LibraryIndex.of(tracks)
        let albums = index.albums(inGenre: name)
        return [MenuRow(title: "All songs", hint: "\(index.songs(inGenre: name).count)", action: .openGenreSongs(name))]
            + albums.map { MenuRow(title: $0.title, hint: $0.artist, action: .openAlbum($0.key)) }
    case .genreSongs(let name, _):
        return LibraryIndex.of(tracks).songs(inGenre: name).map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .album(let key, _):
        let songs = groupAlbums(tracks).first { $0.key == key }?.tracks ?? []
        return songs.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .artists:
        return LibraryIndex.of(tracks).artists.map { MenuRow(title: $0, hint: "›", action: .openArtist($0)) }
    case .artist(let name, _):
        let songs = tracks.filter { $0.artist == name }
        let albums = groupAlbums(songs)
        if albums.count > 1 {
            return albums.map { MenuRow(title: $0.title, hint: "›", action: .openAlbum($0.key)) }
                + [
                    MenuRow(title: "All songs", hint: "\(songs.count)", action: .openArtistSongs(name)),
                    MenuRow(title: "About this artist", hint: "›", action: .openArtistInfo(name)),
                ]
        }
        return songs.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
            + [MenuRow(title: "About this artist", hint: "›", action: .openArtistInfo(name))]
    case .artistSongs(let name, _):
        return tracks.filter { $0.artist == name }.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .folders:
        return LibraryIndex.of(tracks).folders.map { MenuRow(title: $0, hint: "›", action: .openFolder($0)) }
    case .folder(let name, _):
        return LibraryIndex.of(tracks).songs(inFolder: name).map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .settings:
        return [
            MenuRow(title: "Shuffle", hint: settings.shuffle.title, action: .cycleShuffle),
            MenuRow(title: "Repeat", hint: settings.repeatMode.title, action: .cycleRepeat),
            MenuRow(title: "Sound", hint: "›", action: .openSettingsGroup(.sound)),
            MenuRow(title: "Look", hint: "›", action: .openSettingsGroup(.look)),
            MenuRow(title: "Podcasts & Books", hint: "›", action: .openSettingsGroup(.spoken)),
            MenuRow(title: "Accounts", hint: "›", action: .openAccounts),
            MenuRow(title: "Storage", hint: "›", action: .openStorage),
            MenuRow(title: "Advanced", hint: "›", action: .openAdvanced),
            MenuRow(title: "About", hint: "›", action: .openAbout),
        ]
    case .settingsGroup(.sound, _):
        return [
            MenuRow(title: "EQ", hint: settings.equalizer.title, action: .openEqualizer),
            MenuRow(title: "Sound Check", hint: settings.soundCheck ? "On" : "Off", action: .toggleSoundCheck),
            MenuRow(title: "Click sound", hint: settings.clicks ? "On" : "Off", action: .toggleClicks),
            MenuRow(title: "Haptics", hint: settings.haptics ? "On" : "Off", action: .toggleHaptics),
            MenuRow(title: "Haptic strength", hint: settings.hapticStrength.title, action: .cycleHapticStrength),
        ]
    case .settingsGroup(.look, _):
        return [
            MenuRow(title: "Shell", hint: settings.shell.title(in: settings.material), action: .cycleShell),
            MenuRow(title: "Shell material", hint: settings.material.title, action: .cycleMaterial),
            MenuRow(title: "LCD accent", hint: settings.lcd.title, action: .cycleLCD),
            MenuRow(title: "Wheel tint", hint: settings.wheel.title, action: .cycleWheel),
            MenuRow(title: "Night dim", hint: settings.dim.title, action: .cycleDim),
            MenuRow(title: "Position", hint: settings.lowered ? "Lower" : "Centered", action: .togglePosition),
            MenuRow(title: "App icon", hint: "›", action: .openIcons),
        ]
    case .settingsGroup(.spoken, _):
        return [
            MenuRow(title: "Podcast speed", hint: settings.podcastSpeed.title, action: .cyclePodcastSpeed),
            MenuRow(title: "Audiobook speed", hint: settings.audiobookSpeed.title, action: .cycleAudiobookSpeed),
            MenuRow(title: "Smart rewind", hint: settings.smartRewind ? "On" : "Off", action: .toggleSmartRewind),
            MenuRow(title: "Auto-download", hint: settings.autoDownload.title, action: .cycleAutoDownload),
            MenuRow(title: "Remove when heard", hint: settings.removeHeard ? "On" : "Off", action: .toggleRemoveHeard),
        ]
    case .importMusic:
        let toggle = collection == .owned ? "Open demo collection" : "Open my collection"
        let mediaHint = settings.mediaLibrary ? (settings.appleMusicCloud ? "Cloud" : "On") : "›"
        return [
            MenuRow(title: "Add audio files", hint: "›", action: .addFiles),
            MenuRow(title: "Add folder", hint: "›", action: .addFolder),
            MenuRow(title: "Add from a link", hint: "›", action: .addLink),
            MenuRow(title: "Free audiobooks", hint: "›", action: .openArchive(.books)),
            MenuRow(title: "Live & free music", hint: "›", action: .openArchive(.music)),
            MenuRow(title: "iTunes library", hint: mediaHint, action: .openMediaLibrary),
            MenuRow(title: "Accounts", hint: "›", action: .openAccounts),
            MenuRow(title: toggle, hint: "›", action: .toggleCollection),
        ]
    case .equalizer:
        return EqualizerPreset.allCases.map { MenuRow(title: $0.title, hint: $0 == settings.equalizer ? "✓" : "", action: .setEqualizer($0)) }
    case .extras:
        return ExtraApp.allCases.map { MenuRow(title: $0.title, hint: "›", action: .openExtra($0)) }
    case .songMenu, .albumMenu, .onTheGo, .userPlaylist, .addToPlaylist, .confirmDelete:
        return []
    case .shelf, .nowPlaying, .extra, .audiobooks, .audiobook, .podcasts, .podcastSearch, .podcastShow, .search, .playlists, .playlist, .artistInfo, .about, .cloud, .server, .serverSearch, .icons, .advanced, .watch, .mediaLibrary, .mediaPlaylist:
        return []
    case .genreMixes, .moodMixes, .mix, .latestEpisodes, .podcastMenu, .episodeMenu:
        return []
    case .accounts, .storage, .storagePart, .radio, .radioGenres, .radioList, .radioSearch, .archive, .archiveSearch, .archiveItem, .bookServer:
        return []
    }
}

public func reduce(_ state: NavigationState, _ command: NavCommand, tracks: [Track]) -> NavStep {
    var state = state
    switch command {
    case .showLibrary:
        state.surface = .library
        return NavStep(state: state, effect: .none)
    case .showPlayer:
        state.surface = .player
        return NavStep(state: state, effect: .none)
    case .menu:
        return menuBack(&state, tracks: tracks)
    case .select:
        return select(&state, tracks: tracks)
    case .wheel(let steps):
        return wheel(&state, steps: steps, tracks: tracks)
    case .playPause:
        return NavStep(state: state, effect: NavEffect(feedback: cue(.selection, state.settings), transport: .toggle, present: nil))
    case .previous:
        return side(&state, delta: -1, tracks: tracks)
    case .next:
        return side(&state, delta: 1, tracks: tracks)
    case .openImport:
        push(&state, .importMusic(index: 0))
        state.surface = .player
        return NavStep(state: state, effect: .none)
    case .openMediaLibrary:
        push(&state, .mediaLibrary(index: 0))
        state.surface = .player
        return NavStep(state: state, effect: .none)
    case .openSettings:
        state.surface = .player
        if case .settings = state.page {
            return NavStep(state: state, effect: .none)
        }
        push(&state, .settings(index: 0))
        return NavStep(state: state, effect: .none)
    case .openAlbum(let key):
        push(&state, .album(key, index: 0))
        state.surface = .player
        return NavStep(state: state, effect: .none)
    case .play(let id):
        // A track that is not in the list cannot be played. Selecting it would leave
        // Now Playing pointing at nothing.
        guard tracks.contains(where: { $0.id == id }) else {
            return NavStep(state: state, effect: .none)
        }
        state.selectedTrackID = id
        state.surface = .player
        if case .nowPlaying = state.page {
            return NavStep(
                state: state,
                effect: NavEffect(feedback: cue(.centerPress, state.settings), transport: .play(id), present: nil)
            )
        }
        return perform(&state, .play(id), tracks: tracks, feedback: cue(.centerPress, state.settings))
    case .hold:
        return hold(&state, tracks: tracks)
    case .toggleCollection:
        state.collection = state.collection == .owned ? .demo : .owned
        state.selectedTrackID = nil
        if state.surface == .player {
            state.page = .home(index: 0)
            state.backStack = []
        }
        return NavStep(state: state, effect: NavEffect(feedback: cue(.centerPress, state.settings), transport: nil, present: nil))
    case .importFinished(let added, let loaded):
        if added > 0 {
            state.collection = .owned
            let music = menuRows(page: .music(index: 0), tracks: tracks, collection: .owned, settings: state.settings)
            state.backStack = [.home(index: 1), .music(index: music.firstIndex { $0.action == .openSongs } ?? 0)]
            state.page = .songs(index: 0)
            state.surface = .player
            // What is loaded stays on Now Playing, so Play goes on with it. With nothing loaded,
            // the first song is the one Play starts.
            state.selectedTrackID = loaded ?? tracks.first?.id
        }
        return NavStep(state: state, effect: .none)
    }
}

/// The center held on a song, an album, or Now Playing opens what can be done with it. Held
/// anywhere else it does nothing.
private func hold(_ state: inout NavigationState, tracks: [Track]) -> NavStep {
    let feedback = cue(.centerPress, state.settings)
    let opened: Page?
    switch state.page {
    case .nowPlaying:
        opened = state.selectedTrackID.map { .songMenu($0, index: 0) }
    case .shelf(let index):
        let albums = groupAlbums(tracks)
        opened = albums.indices.contains(index) ? .albumMenu(albums[index].key, index: 0) : nil
    default:
        let rows = menuRows(page: state.page, tracks: tracks, collection: state.collection, settings: state.settings)
        guard rows.indices.contains(state.page.index) else { opened = nil; break }
        switch rows[state.page.index].action {
        case .play(let id): opened = .songMenu(id, index: 0)
        case .openAlbum(let key): opened = .albumMenu(key, index: 0)
        default: opened = nil
        }
    }
    guard let opened, state.collection == .owned else { return NavStep(state: state, effect: .none) }
    push(&state, opened)
    return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
}

private func cue(_ kind: HapticCue, _ settings: PlayerSettings) -> FeedbackEvent {
    FeedbackEvent(haptic: settings.haptics ? kind : nil, click: settings.clicks)
}

/// Whether two pages are the same screen, whatever row is highlighted on each.
private func sameScreen(_ a: Page, _ b: Page) -> Bool {
    if case .nowPlaying = a, case .nowPlaying = b { return true }
    return a.replacingIndex(0) == b.replacingIndex(0)
}

/// Goes to a page, remembering the way back. A screen is only ever in the trail once:
/// opening the one that is already up changes nothing, and opening one further back
/// returns to it. Otherwise shortcuts that jump straight to a page could stack the same
/// screens on each other without end, and MENU would have to be pressed through all of them.
private func push(_ state: inout NavigationState, _ page: Page) {
    if sameScreen(state.page, page) {
        if case .nowPlaying = page { state.page = page }
        return
    }
    if let earlier = state.backStack.firstIndex(where: { sameScreen($0, page) }) {
        state.backStack.removeSubrange(earlier...)
        state.page = page
        return
    }
    state.backStack.append(state.page)
    state.page = page
}

private func menuBack(_ state: inout NavigationState, tracks: [Track]) -> NavStep {
    let feedback = cue(.selection, state.settings)
    if let previous = state.backStack.popLast() {
        state.page = previous
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    }
    if case .home = state.page, state.selectedTrackID != nil {
        state.page = .nowPlaying(seekMode: false)
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    }
    state.page = .home(index: 0)
    return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
}

/// Whether a page has nothing to show when there are no songs.
private func saysEmpty(_ state: NavigationState) -> Bool {
    switch state.page {
    case .songs, .artists, .albums, .folders, .genres: return true
    case .nowPlaying: return state.selectedTrackID == nil
    case .music(let index):
        let rows = menuRows(page: state.page, tracks: [], collection: state.collection, settings: state.settings)
        return rows.indices.contains(index) && rows[index].action == .shuffleSongs
    default: return false
    }
}

private func select(_ state: inout NavigationState, tracks: [Track]) -> NavStep {
    let feedback = cue(.centerPress, state.settings)
    // A page that says the collection is empty leads on to filling it.
    if tracks.isEmpty, saysEmpty(state) {
        push(&state, .importMusic(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    }
    switch state.page {
    case .nowPlaying(let seek):
        state.page = .nowPlaying(seekMode: !seek)
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .shelf(let index):
        let albums = groupAlbums(tracks)
        guard albums.indices.contains(index) else {
            push(&state, .importMusic(index: 0))
            return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
        }
        push(&state, .album(albums[index].key, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    default:
        let rows = menuRows(page: state.page, tracks: tracks, collection: state.collection, settings: state.settings)
        guard rows.indices.contains(state.page.index) else {
            return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
        }
        return perform(&state, rows[state.page.index].action, tracks: tracks, feedback: feedback)
    }
}

private func perform(_ state: inout NavigationState, _ action: MenuAction, tracks: [Track], feedback: FeedbackEvent) -> NavStep {
    switch action {
    case .openNowPlaying:
        push(&state, .nowPlaying(seekMode: false))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openMusic:
        push(&state, .music(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openAudiobooks:
        push(&state, .audiobooks(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openShelf:
        push(&state, .shelf(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArtists:
        push(&state, .artists(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArtistSongs(let name):
        push(&state, .artistSongs(name, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSongs:
        push(&state, .songs(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openFolders:
        push(&state, .folders(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openAlbums:
        push(&state, .albums(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openCompilations:
        push(&state, .compilations(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openGenres:
        push(&state, .genres(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openGenre(let name):
        push(&state, .genre(name, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openGenreSongs(let name):
        push(&state, .genreSongs(name, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openImport:
        push(&state, .importMusic(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSettings:
        push(&state, .settings(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openPodcasts:
        push(&state, .podcasts(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSearch:
        push(&state, .search(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openPlaylists:
        push(&state, .playlists(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArtistInfo(let name):
        push(&state, .artistInfo(name))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleMaterial:
        let all = ShellMaterial.allCases
        let current = all.firstIndex(of: state.settings.material) ?? 0
        state.settings.material = all[(current + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleDim:
        let all = DimMode.allCases
        let current = all.firstIndex(of: state.settings.dim) ?? 0
        state.settings.dim = all[(current + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .togglePosition:
        state.settings.lowered.toggle()
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openAbout:
        push(&state, .about)
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openServer:
        push(&state, .server(.root, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openMediaLibrary:
        push(&state, .mediaLibrary(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openIcons:
        push(&state, .icons(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openEqualizer:
        push(&state, .equalizer(index: EqualizerPreset.allCases.firstIndex(of: state.settings.equalizer) ?? 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .setEqualizer(let preset):
        state.settings.equalizer = preset
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .toggleSoundCheck:
        state.settings.soundCheck.toggle()
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSettingsGroup(let group):
        push(&state, .settingsGroup(group, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openAccounts:
        push(&state, .accounts(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openStorage:
        push(&state, .storage(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openAdvanced:
        push(&state, .advanced(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openRadio:
        push(&state, .radio(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArchive(let shelf):
        push(&state, .archive(shelf, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cyclePodcastSpeed:
        state.settings.podcastSpeed = state.settings.podcastSpeed.next
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleAudiobookSpeed:
        state.settings.audiobookSpeed = state.settings.audiobookSpeed.next
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleAutoDownload:
        let all = AutoDownload.allCases
        state.settings.autoDownload = all[((all.firstIndex(of: state.settings.autoDownload) ?? 0) + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .toggleRemoveHeard:
        state.settings.removeHeard.toggle()
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .toggleSmartRewind:
        state.settings.smartRewind.toggle()
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleHapticStrength:
        let all = HapticStrength.allCases
        let current = all.firstIndex(of: state.settings.hapticStrength) ?? 0
        state.settings.hapticStrength = all[(current + 1) % all.count]
        // The press that changes it is felt at the new strength, even with haptics switched off, so the choice can be judged.
        return NavStep(state: state, effect: NavEffect(feedback: FeedbackEvent(haptic: .centerPress, click: state.settings.clicks), transport: nil, present: nil))
    case .openExtras:
        push(&state, .extras(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openExtra(let app):
        push(&state, .extra(app))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .play(let id):
        state.selectedTrackID = id
        push(&state, .nowPlaying(seekMode: false))
        state.surface = .player
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: .play(id), present: nil))
    case .openAlbum(let key):
        push(&state, .album(key, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArtist(let name):
        push(&state, .artist(name, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openFolder(let name):
        push(&state, .folder(name, index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .addFiles:
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: .files))
    case .addFolder:
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: .folder))
    case .addLink:
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: .link))
    case .toggleCollection:
        state.collection = state.collection == .owned ? .demo : .owned
        state.page = .home(index: 0)
        state.backStack = []
        state.selectedTrackID = nil
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleShell:
        let all = ShellFinish.allCases
        let current = all.firstIndex(of: state.settings.shell) ?? 0
        state.settings.shell = all[(current + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleWheel:
        let all = WheelTint.allCases
        let current = all.firstIndex(of: state.settings.wheel) ?? 0
        state.settings.wheel = all[(current + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleLCD:
        let all = LCDAccent.allCases
        let current = all.firstIndex(of: state.settings.lcd) ?? 0
        state.settings.lcd = all[(current + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .toggleHaptics:
        state.settings.haptics.toggle()
        let silenced = FeedbackEvent(haptic: state.settings.haptics ? .centerPress : nil, click: state.settings.clicks)
        return NavStep(state: state, effect: NavEffect(feedback: silenced, transport: nil, present: nil))
    case .toggleClicks:
        state.settings.clicks.toggle()
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleShuffle:
        let all = ShuffleMode.allCases
        state.settings.shuffle = all[((all.firstIndex(of: state.settings.shuffle) ?? 0) + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .cycleRepeat:
        let all = RepeatMode.allCases
        state.settings.repeatMode = all[((all.firstIndex(of: state.settings.repeatMode) ?? 0) + 1) % all.count]
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .shuffleSongs:
        guard !tracks.isEmpty else { return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil)) }
        push(&state, .nowPlaying(seekMode: false))
        state.surface = .player
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: .shuffleAll, present: nil))
    }
}

/// The songs a page lists, in the order it lists them. A song chosen there plays on through
/// these, and no further. Pages that list no songs give none.
public func listedTracks(on page: Page, tracks: [Track]) -> [Track] {
    switch page {
    case .songs:
        return LibraryIndex.of(tracks).songs
    case .genreSongs(let name, _):
        return LibraryIndex.of(tracks).songs(inGenre: name)
    case .album(let key, _):
        return groupAlbums(tracks).first { $0.key == key }?.tracks ?? []
    case .artist(let name, _):
        let songs = tracks.filter { $0.artist == name }
        return groupAlbums(songs).count > 1 ? [] : songs
    case .artistSongs(let name, _):
        return tracks.filter { $0.artist == name }
    case .folder(let name, _):
        return LibraryIndex.of(tracks).songs(inFolder: name)
    default:
        return []
    }
}

private func wheel(_ state: inout NavigationState, steps: Int, tracks: [Track]) -> NavStep {
    guard steps != 0 else { return NavStep(state: state, effect: .none) }
    switch state.page {
    case .nowPlaying:
        if tracks.isEmpty, saysEmpty(state) { return NavStep(state: state, effect: .none) }
        state.page = .nowPlaying(seekMode: true)
        return NavStep(
            state: state,
            effect: NavEffect(feedback: cue(.selection, state.settings), transport: .seek(by: Double(steps) * 2), present: nil)
        )
    case .shelf(let index):
        let count = groupAlbums(tracks).count
        guard count > 0 else { return NavStep(state: state, effect: .none) }
        let next = ((index + steps) % count + count) % count
        let moved = next != index
        state.page = .shelf(index: next)
        return NavStep(
            state: state,
            effect: NavEffect(feedback: moved ? cue(.selection, state.settings) : .silent, transport: nil, present: nil)
        )
    default:
        let rows = menuRows(page: state.page, tracks: tracks, collection: state.collection, settings: state.settings)
        guard !rows.isEmpty else { return NavStep(state: state, effect: .none) }
        let proposed = state.page.index + steps
        let next = min(max(proposed, 0), rows.count - 1)
        let moved = next != state.page.index
        state.page = state.page.replacingIndex(next)
        return NavStep(
            state: state,
            effect: NavEffect(feedback: moved ? cue(.selection, state.settings) : .silent, transport: nil, present: nil)
        )
    }
}

private func side(_ state: inout NavigationState, delta: Int, tracks: [Track]) -> NavStep {
    if case .nowPlaying = state.page {
        return NavStep(
            state: state,
            effect: NavEffect(feedback: cue(.selection, state.settings), transport: .skip(delta), present: nil)
        )
    }
    return wheel(&state, steps: delta, tracks: tracks)
}
