import Foundation
import OnePodCore
import SwiftUI

@MainActor
@Observable
final class AppModel {
    let store: LibraryStore
    let playback: PlaybackController
    private let engine: AVPlayerEngine
    private let haptics = UIKitHaptics()
    private let system = SystemAudio()
    private let audioDirectory: URL
    private var resumeAfterInterruption = false

    var navigation: NavigationState
    var owned: [Track]
    var demo: [Track]
    var notice = ""
    var showFileImporter = false
    var showFolderImporter = false

    var tracks: [Track] { navigation.collection == .owned ? owned : demo }

    init() {
        let support = (try? FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )) ?? FileManager.default.temporaryDirectory
        let root = support.appendingPathComponent("1Pod", isDirectory: true)
        let store = (try? LibraryStore(root: root)) ?? (try! LibraryStore(root: FileManager.default.temporaryDirectory.appendingPathComponent("1Pod", isDirectory: true)))
        let engine = AVPlayerEngine()
        self.store = store
        self.engine = engine
        self.playback = PlaybackController(engine: engine)
        let directory = Bundle.main.url(forResource: "orbit", withExtension: "flac")?.deletingLastPathComponent()
            ?? Bundle.main.bundleURL
        let demoTracks = DemoCatalog.tracks(audioDirectory: directory)
        let ownedTracks = (try? store.ownedTracks()) ?? []
        self.audioDirectory = directory
        self.demo = demoTracks
        self.owned = ownedTracks
        let settings = (try? store.loadSettings()) ?? PlayerSettings()
        let checkpoint = try? store.loadCheckpoint()
        self.navigation = NavigationState.launch(
            demo: demoTracks,
            owned: ownedTracks,
            savedCollection: try? store.loadCollection(),
            checkpoint: checkpoint,
            settings: settings
        )
        if let checkpoint, let track = track(checkpoint.trackID, in: checkpoint.collection), let url = fileURL(track) {
            try? playback.restore(checkpoint, track: track, url: url)
        }
        engine.onEnded = { [weak self] in
            Task { @MainActor in self?.trackEnded() }
        }
        system.install(
            onPlay: { [weak self] in Task { @MainActor in self?.remotePlay() } },
            onPause: { [weak self] in Task { @MainActor in self?.remotePause() } },
            onToggle: { [weak self] in Task { @MainActor in self?.send(.playPause) } },
            onNext: { [weak self] in Task { @MainActor in self?.apply(.skip(1)) } },
            onPrevious: { [weak self] in Task { @MainActor in self?.apply(.skip(-1)) } },
            onSeek: { [weak self] time in Task { @MainActor in self?.seekAbsolute(time) } },
            onInterruptBegan: { [weak self] in Task { @MainActor in self?.interruptBegan() } },
            onInterruptEnded: { [weak self] shouldResume in
                Task { @MainActor in self?.interruptEnded(shouldResume: shouldResume) }
            },
            onRouteLost: { [weak self] in Task { @MainActor in self?.remotePause() } }
        )
        publishNowPlaying()
        refreshLinks()
    }

    func send(_ command: NavCommand) {
        let step = reduce(navigation, command, tracks: tracks)
        navigation = step.state
        if let cue = step.effect.feedback.haptic { haptics.perform(cue) }
        if step.effect.feedback.click { haptics.click() }
        switch step.effect.present {
        case .files: showFileImporter = true
        case .folder: showFolderImporter = true
        case nil: break
        }
        if let transport = step.effect.transport { apply(transport) }
        try? store.saveSettings(navigation.settings)
        try? store.saveCollection(navigation.collection)
        if navigation.collection == .owned, navigation.selectedTrackID == nil {
            navigation.selectedTrackID = owned.first?.id
        }
        if navigation.collection == .demo, navigation.selectedTrackID == nil {
            navigation.selectedTrackID = demo.first?.id
        }
        publishNowPlaying()
    }

    func wheelSteps(_ steps: Int) { send(.wheel(steps)) }

    func importPicked(_ result: Result<[URL], Error>) {
        let urls: [URL]
        switch result {
        case .success(let picked): urls = picked
        case .failure:
            notice = "Could not read this selection."
            return
        }
        let scratch = FileManager.default.temporaryDirectory.appendingPathComponent("1Pod-import", isDirectory: true)
        var staged: [ImportSource] = []
        var temps: [URL] = []
        var stagingFailures: [ImportItemResult] = []
        for url in urls {
            let batch = withScopedAccess(
                start: { url.startAccessingSecurityScopedResource() },
                stop: { url.stopAccessingSecurityScopedResource() }
            ) {
                self.stage(url, scratch: scratch)
            }
            if let batch {
                staged.append(contentsOf: batch.sources)
                temps.append(contentsOf: batch.temps)
                stagingFailures.append(contentsOf: batch.failures)
            } else {
                stagingFailures.append(.failed(filename: url.lastPathComponent, reason: .unreadable))
                _ = try? store.markNeedsReconnect(displayPath: url.path)
            }
        }
        let imported = (try? store.import(staged)) ?? ImportReport(results: [])
        temps.forEach { try? FileManager.default.removeItem(at: $0) }
        owned = (try? store.ownedTracks()) ?? owned
        notice = importSummary(stagingFailures: stagingFailures, imported: imported)
        send(.importFinished(added: imported.added.count))
    }

    private func stage(_ url: URL, scratch: URL) -> (sources: [ImportSource], temps: [URL], failures: [ImportItemResult]) {
        var isDirectory: ObjCBool = false
        guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDirectory) else {
            return ([], [], [.failed(filename: url.lastPathComponent, reason: .unreadable)])
        }
        if isDirectory.boolValue, let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
            _ = try? store.linkFolder(displayPath: url.path, bookmark: bookmark)
        }
        let files = isDirectory.boolValue ? audioFiles(in: url) : [url]
        var sources: [ImportSource] = []
        var copies: [URL] = []
        var failures: [ImportItemResult] = []
        for file in files {
            let modified = ((try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000
            let relative = isDirectory.boolValue ? libraryRelativePath(root: url, file: file) : file.lastPathComponent
            do {
                let copy = try stageCopy(of: file, into: scratch)
                copies.append(copy)
                sources.append(ImportSource(relativePath: relative, modifiedAtMillis: Int64(modified), fileURL: copy))
            } catch {
                failures.append(stagingFailure(filename: file.lastPathComponent, error: error))
            }
        }
        return (sources, copies, failures)
    }

    private func importSummary(stagingFailures: [ImportItemResult], imported: ImportReport) -> String {
        var text = importNotice(ImportReport(results: stagingFailures + imported.results))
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

    func fileURL(_ track: Track) -> URL? {
        if track.collection == .demo {
            return DemoCatalog.fileURL(id: track.id, audioDirectory: audioDirectory)
        }
        return try? store.fileURL(for: track.id)
    }

    private func apply(_ request: TransportRequest) {
        switch request {
        case .toggle:
            if playback.engine.isPlaying {
                playback.pause()
            } else {
                remotePlay()
                return
            }
        case .play(let id):
            guard let track = tracks.first(where: { $0.id == id }), let url = fileURL(track) else { return }
            try? playback.play(track, url: url, collection: track.collection)
            navigation.selectedTrackID = id
            navigation.surface = .player
        case .skip(let delta):
            try? playback.skip(delta: delta, tracks: tracks, url: { self.fileURL($0) })
            navigation.selectedTrackID = playback.track?.id ?? navigation.selectedTrackID
        case .seek(let by):
            playback.seek(by: by)
        }
        persistPlayback()
    }

    private func remotePlay() {
        if playback.engine.isPlaying { return }
        if let track = playback.track ?? currentTrack, let url = fileURL(track) {
            try? playback.play(track, url: url, collection: track.collection)
            navigation.selectedTrackID = track.id
        }
        persistPlayback()
        publishNowPlaying()
    }

    private func remotePause() {
        playback.pause()
        persistPlayback()
        publishNowPlaying()
    }

    private func seekAbsolute(_ time: TimeInterval) {
        playback.seek(to: time)
        persistPlayback()
        publishNowPlaying()
    }

    private func interruptBegan() {
        resumeAfterInterruption = playback.engine.isPlaying
        playback.pause()
        persistPlayback()
        publishNowPlaying()
    }

    private func interruptEnded(shouldResume: Bool) {
        if shouldResume, resumeAfterInterruption { remotePlay() }
        resumeAfterInterruption = false
    }

    private func trackEnded() {
        try? playback.advanceAfterEnd(tracks: tracks, url: { self.fileURL($0) })
        navigation.selectedTrackID = playback.track?.id ?? navigation.selectedTrackID
        persistPlayback()
        publishNowPlaying()
    }

    private func persistPlayback() {
        try? store.saveCheckpoint(playback.checkpoint)
    }

    private func publishNowPlaying() {
        guard let track = playback.track ?? currentTrack else { return }
        system.update(nowPlayingInfo(
            track: track,
            position: playback.engine.position,
            duration: playback.engine.duration,
            playing: playback.engine.isPlaying
        ))
    }

    private var currentTrack: Track? {
        if let id = navigation.selectedTrackID, let track = tracks.first(where: { $0.id == id }) { return track }
        return tracks.first
    }

    private func track(_ id: TrackID, in collection: CollectionKind) -> Track? {
        let list = collection == .owned ? owned : demo
        return list.first { $0.id == id }
    }

    var elapsed: TimeInterval { playback.engine.position }
    var duration: TimeInterval { playback.engine.duration }
    var isPlaying: Bool { playback.engine.isPlaying }
}
