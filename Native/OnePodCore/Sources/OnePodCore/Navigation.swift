import Foundation

public enum Surface: String, Codable, Equatable, Sendable {
    case library
    case player
}

public enum Page: Equatable, Codable, Sendable {
    case home(index: Int)
    case shelf(index: Int)
    case album(AlbumKey, index: Int)
    case songs(index: Int)
    case artists(index: Int)
    case artist(String, index: Int)
    case folders(index: Int)
    case folder(String, index: Int)
    case settings(index: Int)
    case importMusic(index: Int)
    case nowPlaying(seekMode: Bool)

    public var index: Int {
        switch self {
        case .home(let index), .shelf(let index), .songs(let index), .artists(let index), .folders(let index), .settings(let index), .importMusic(let index):
            return index
        case .album(_, let index), .artist(_, let index), .folder(_, let index):
            return index
        case .nowPlaying:
            return 0
        }
    }

    public func replacingIndex(_ index: Int) -> Page {
        switch self {
        case .home: return .home(index: index)
        case .shelf: return .shelf(index: index)
        case .album(let key, _): return .album(key, index: index)
        case .songs: return .songs(index: index)
        case .artists: return .artists(index: index)
        case .artist(let name, _): return .artist(name, index: index)
        case .folders: return .folders(index: index)
        case .folder(let name, _): return .folder(name, index: index)
        case .settings: return .settings(index: index)
        case .importMusic: return .importMusic(index: index)
        case .nowPlaying(let seek): return .nowPlaying(seekMode: seek)
        }
    }

    public var title: String {
        switch self {
        case .home: return "1Pod"
        case .shelf: return "Album Shelf"
        case .album(let key, _): return key.title
        case .songs: return "Songs"
        case .artists: return "Artists"
        case .artist(let name, _): return name
        case .folders: return "Folders"
        case .folder(let name, _): return name
        case .settings: return "Settings"
        case .importMusic: return "Import"
        case .nowPlaying(let seek): return seek ? "Seek" : "Now Playing"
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

    public static func launch(demo: [Track], owned: [Track], savedCollection: CollectionKind?, checkpoint: PlaybackCheckpoint?, settings: PlayerSettings) -> NavigationState {
        let collection = savedCollection ?? (owned.isEmpty ? .demo : .owned)
        let tracks = collection == .owned ? owned : demo
        let selected = checkpoint.flatMap { saved in
            (collection == saved.collection ? tracks.first { $0.id == saved.trackID }?.id : nil)
        } ?? tracks.first?.id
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
}

public enum ImportPresentation: Equatable, Sendable {
    case files
    case folder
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
    case openSettings
    case openAlbum(AlbumKey)
    case play(TrackID)
    case importFinished(added: Int)
    case toggleCollection
}

public enum MenuAction: Equatable, Sendable {
    case openNowPlaying
    case openShelf
    case openArtists
    case openSongs
    case openFolders
    case openImport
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
            MenuRow(title: "Album Shelf", hint: "›", action: .openShelf),
            MenuRow(title: "Artists", hint: "›", action: .openArtists),
            MenuRow(title: "Songs", hint: "›", action: .openSongs),
            MenuRow(title: "Folders", hint: "›", action: .openFolders),
            MenuRow(title: "Import music", hint: "›", action: .openImport),
            MenuRow(title: "Settings", hint: "›", action: .openSettings),
        ]
    case .songs:
        return tracks.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .album(let key, _):
        let songs = groupAlbums(tracks).first { $0.key == key }?.tracks ?? []
        return songs.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .artists:
        return unique(tracks.map(\.artist)).map { MenuRow(title: $0, hint: "›", action: .openArtist($0)) }
    case .artist(let name, _):
        return tracks.filter { $0.artist == name }.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .folders:
        return unique(tracks.map(\.folder)).map { MenuRow(title: $0, hint: "›", action: .openFolder($0)) }
    case .folder(let name, _):
        return tracks.filter { $0.folder == name }.map { MenuRow(title: $0.title, hint: $0.format.label, action: .play($0.id)) }
    case .settings:
        return [
            MenuRow(title: "Shell", hint: settings.shell.title, action: .cycleShell),
            MenuRow(title: "LCD accent", hint: settings.lcd.title, action: .cycleLCD),
            MenuRow(title: "Wheel tint", hint: settings.wheel.title, action: .cycleWheel),
            MenuRow(title: "Click sound", hint: settings.clicks ? "On" : "Off", action: .toggleClicks),
            MenuRow(title: "Haptics", hint: settings.haptics ? "On" : "Off", action: .toggleHaptics),
        ]
    case .importMusic:
        let toggle = collection == .owned ? "Open demo collection" : "Open my collection"
        return [
            MenuRow(title: "Add audio files", hint: "›", action: .addFiles),
            MenuRow(title: "Add folder", hint: "›", action: .addFolder),
            MenuRow(title: toggle, hint: "›", action: .toggleCollection),
        ]
    case .shelf, .nowPlaying:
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
        state.selectedTrackID = id
        state.surface = .player
        if case .nowPlaying = state.page {
            return NavStep(
                state: state,
                effect: NavEffect(feedback: cue(.centerPress, state.settings), transport: .play(id), present: nil)
            )
        }
        return perform(&state, .play(id), tracks: tracks, feedback: cue(.centerPress, state.settings))
    case .toggleCollection:
        state.collection = state.collection == .owned ? .demo : .owned
        state.selectedTrackID = nil
        if state.surface == .player {
            state.page = .home(index: 0)
            state.backStack = []
        }
        return NavStep(state: state, effect: NavEffect(feedback: cue(.centerPress, state.settings), transport: nil, present: nil))
    case .importFinished(let added):
        if added > 0 {
            state.collection = .owned
            state.backStack = [.home(index: 3)]
            state.page = .songs(index: 0)
            state.surface = .player
            state.selectedTrackID = tracks.first?.id
        }
        return NavStep(state: state, effect: .none)
    }
}

private func unique(_ values: [String]) -> [String] {
    var seen: [String] = []
    for value in values where !seen.contains(value) { seen.append(value) }
    return seen.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
}

private func cue(_ kind: HapticCue, _ settings: PlayerSettings) -> FeedbackEvent {
    FeedbackEvent(haptic: settings.haptics ? kind : nil, click: settings.clicks)
}

private func push(_ state: inout NavigationState, _ page: Page) {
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

private func select(_ state: inout NavigationState, tracks: [Track]) -> NavStep {
    let feedback = cue(.centerPress, state.settings)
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
    case .openShelf:
        push(&state, .shelf(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openArtists:
        push(&state, .artists(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSongs:
        push(&state, .songs(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openFolders:
        push(&state, .folders(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openImport:
        push(&state, .importMusic(index: 0))
        return NavStep(state: state, effect: NavEffect(feedback: feedback, transport: nil, present: nil))
    case .openSettings:
        push(&state, .settings(index: 0))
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
    }
}

private func wheel(_ state: inout NavigationState, steps: Int, tracks: [Track]) -> NavStep {
    guard steps != 0 else { return NavStep(state: state, effect: .none) }
    switch state.page {
    case .nowPlaying:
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
