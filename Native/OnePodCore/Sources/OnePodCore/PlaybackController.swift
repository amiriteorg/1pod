import Foundation

public protocol PlaybackEngine: AnyObject {
    func load(_ url: URL) throws
    func play()
    func pause()
    var isPlaying: Bool { get }
    var position: TimeInterval { get }
    func seek(to time: TimeInterval)
    var duration: TimeInterval { get }
    var loadedURL: URL? { get }
}

public final class PlaybackController {
    public let engine: PlaybackEngine
    public private(set) var track: Track?
    public private(set) var collection: CollectionKind?
    public private(set) var checkpoint: PlaybackCheckpoint?
    /// Where the track is in the list it plays from. A song can be in a list twice, so its id
    /// alone does not say which time it is playing.
    public private(set) var listIndex: Int?

    public init(engine: PlaybackEngine) {
        self.engine = engine
    }

    public func play(_ track: Track, url: URL, collection: CollectionKind) throws {
        try play(track, url: url, collection: collection, at: nil)
    }

    /// Plays a track and remembers its place in the list it plays from.
    public func play(_ track: Track, url: URL, collection: CollectionKind, at index: Int?) throws {
        guard track.available else { return }
        // Files on the phone play. So do local DRM-free iTunes items (ipod-library://),
        // opted-in cloud/Apple Music items routed through the system Music player (apple-music://),
        // and songs or radio stations from the listener's own music server streamed over HTTPS.
        // Nothing else plays from the network.
        let onDeviceLibrary = track.id.isFromLocalMediaLibrary && url.scheme?.lowercased() == "ipod-library"
        let appleMusic = track.id.isFromAppleMusic && url.scheme?.lowercased() == "apple-music"
        let streamed = (track.id.isFromServer || track.id.isRadio) && url.scheme?.lowercased() == "https"
        guard url.isFileURL || onDeviceLibrary || appleMusic || streamed else { throw PlaybackRefusal.notLocal }
        if self.track?.id != track.id || engine.loadedURL != url {
            try engine.load(url)
        }
        self.track = track
        self.collection = collection
        listIndex = index
        engine.play()
        storeCheckpoint(position: engine.position, wasPlaying: true)
    }

    /// The list was put in another order around the track that plays, which is now at `index`.
    public func moved(to index: Int?) {
        listIndex = index
    }

    /// The place of the track in a list: the one remembered when it matches, or its first.
    public func place(in tracks: [Track]) -> Int? {
        guard let track else { return nil }
        if let listIndex, tracks.indices.contains(listIndex), tracks[listIndex].id == track.id { return listIndex }
        return tracks.firstIndex { $0.id == track.id }
    }

    /// Notes where playback is now, so the place is kept if the app is closed while it plays.
    public func remember() {
        guard track != nil else { return }
        storeCheckpoint(position: engine.position, wasPlaying: engine.isPlaying)
    }

    public func pause() {
        engine.pause()
        storeCheckpoint(position: engine.position, wasPlaying: false)
    }

    public func toggle() throws {
        if engine.isPlaying {
            pause()
            return
        }
        guard track != nil else { return }
        engine.play()
        storeCheckpoint(position: engine.position, wasPlaying: true)
    }

    public func seek(by delta: TimeInterval) {
        seek(to: engine.position + delta)
    }

    public func seek(to time: TimeInterval) {
        let upper = engine.duration
        let clamped: TimeInterval
        if upper.isFinite, upper > 0 {
            clamped = min(max(0, time), upper)
        } else {
            clamped = max(0, time)
        }
        engine.seek(to: clamped)
        storeCheckpoint(position: engine.position, wasPlaying: engine.isPlaying)
    }

    public func skip(delta: Int, tracks: [Track], url: (Track) -> URL?) throws {
        guard !tracks.isEmpty else { return }
        let wasPlaying = engine.isPlaying
        if delta < 0, engine.position > 3 {
            seek(to: 0)
            return
        }
        guard delta != 0, try playNearest(from: place(in: tracks) ?? 0, by: delta, in: tracks, wraps: true, url: url) else { return }
        if !wasPlaying { pause() }
    }

    /// Plays the song `delta` places on from one in a list, or the nearest past it that can play: a
    /// song whose file is gone or cannot be opened is passed over. Going round, the song it started
    /// from comes last, and plays from its start. False when there is none, unless one could not be
    /// opened: then that is thrown.
    private func playNearest(from index: Int, by delta: Int, in tracks: [Track], wraps: Bool, url: (Track) -> URL?) throws -> Bool {
        let count = tracks.count
        var place = index + delta
        var refusal: Error?
        for _ in 0..<count {
            if !wraps, !tracks.indices.contains(place) { break }
            let at = (place % count + count) % count
            place += delta < 0 ? -1 : 1
            guard tracks[at].available, let file = url(tracks[at]) else { continue }
            if tracks[at].id == track?.id, engine.loadedURL == file { engine.seek(to: 0) }
            do {
                try play(tracks[at], url: file, collection: tracks[at].collection, at: at)
                return true
            } catch {
                refusal = error
            }
        }
        if let refusal { throw refusal }
        return false
    }

    /// A track has played to its end. Repeat one plays it again, repeat all goes round to the
    /// start of the list, and otherwise the list stops at its end. Songs whose files are gone or
    /// cannot be opened are passed over.
    public func advanceAfterEnd(tracks: [Track], url: (Track) -> URL?, repeatMode: RepeatMode = .off) throws {
        guard track != nil, let index = place(in: tracks) else {
            pause()
            return
        }
        if repeatMode == .one {
            engine.seek(to: 0)
            engine.play()
            storeCheckpoint(position: engine.position, wasPlaying: true)
            return
        }
        do {
            if try !playNearest(from: index, by: 1, in: tracks, wraps: repeatMode == .all, url: url) { pause() }
        } catch {
            pause()
            throw error
        }
    }

    /// The file that will follow when the song playing has ended, as `advanceAfterEnd` chooses it, so
    /// it can be made ready and start without a gap. Nil when nothing follows, and when the same
    /// song does: that one is only started over.
    public func following(tracks: [Track], url: (Track) -> URL?, repeatMode: RepeatMode = .off) -> URL? {
        guard repeatMode != .one, let track, let index = place(in: tracks) else { return nil }
        for step in 1...max(1, tracks.count) {
            if repeatMode == .off, index + step >= tracks.count { return nil }
            let next = tracks[(index + step) % tracks.count]
            guard next.available, let file = url(next) else { continue }
            return next.id == track.id ? nil : file
        }
        return nil
    }

    public func restore(_ checkpoint: PlaybackCheckpoint, track: Track, url: URL) throws {
        guard track.id == checkpoint.trackID, track.available else { return }
        let onDeviceLibrary = track.id.isFromLocalMediaLibrary && url.scheme?.lowercased() == "ipod-library"
        let appleMusic = track.id.isFromAppleMusic && url.scheme?.lowercased() == "apple-music"
        guard url.isFileURL || onDeviceLibrary || appleMusic else { throw PlaybackRefusal.notLocal }
        try engine.load(url)
        engine.seek(to: checkpoint.position)
        engine.pause()
        self.track = track
        self.collection = checkpoint.collection
        listIndex = nil
        self.checkpoint = PlaybackCheckpoint(
            collection: checkpoint.collection,
            trackID: checkpoint.trackID,
            position: engine.position,
            wasPlaying: checkpoint.wasPlaying
        )
    }

    /// Updates the tracked item when the underlying system player advances to the next track on its own.
    public func syncExternalTrack(_ track: Track, collection: CollectionKind) {
        listIndex = nil
        self.track = track
        self.collection = collection
        storeCheckpoint(position: engine.position, wasPlaying: engine.isPlaying)
    }

    /// Pauses and forgets the loaded track, e.g. after disconnecting the source it came from.
    public func clear() {
        engine.pause()
        listIndex = nil
        track = nil
        collection = nil
        checkpoint = nil
    }

    private func storeCheckpoint(position: TimeInterval, wasPlaying: Bool) {
        guard let track, let collection else { return }
        checkpoint = PlaybackCheckpoint(
            collection: collection,
            trackID: track.id,
            position: position,
            wasPlaying: wasPlaying
        )
    }
}

public enum PlaybackRefusal: Error, Equatable {
    case notLocal
}

public enum OutputRoute: String, Equatable, Sendable {
    case speaker
    case receiver
    case wired
    case bluetooth
    case other
}

public func outputRoute(portType: String) -> OutputRoute {
    switch portType {
    case "Speaker":
        return .speaker
    case "Receiver":
        return .receiver
    case "Headphones", "LineOut", "USBAudio", "HDMI", "CarAudio":
        return .wired
    case "BluetoothA2DPOutput", "BluetoothHFP", "BluetoothLE":
        return .bluetooth
    default:
        return .other
    }
}

public enum RouteChangeReason: Equatable, Sendable {
    case oldDeviceUnavailable
    case other
}

public func routeCommand(reason: RouteChangeReason, previousPort: String?, currentPort: String?) -> SessionCommand {
    if reason == .oldDeviceUnavailable {
        let previous = previousPort.map(outputRoute(portType:)) ?? .other
        return .routeDeviceRemoved(previous)
    }
    let current = currentPort.map(outputRoute(portType:)) ?? .other
    return .routeChanged(current)
}

public enum SessionCommand: Equatable, Sendable {
    case remotePlay
    case remotePause
    case remoteToggle
    case remoteNext
    case remotePrevious
    case remoteSeek(TimeInterval)
    case interruptionBegan
    case interruptionEnded(shouldResume: Bool)
    case routeChanged(OutputRoute)
    case routeDeviceRemoved(OutputRoute)
}

public enum SessionAction: Equatable, Sendable {
    case play
    case pause
    case toggle
    case next
    case previous
    case seek(TimeInterval)
    case none
}

public struct PlaybackSession: Equatable, Sendable {
    public var route: OutputRoute
    public private(set) var playing: Bool
    public private(set) var resumeAfterInterruption: Bool

    public init(route: OutputRoute = .speaker, playing: Bool = false) {
        self.route = route
        self.playing = playing
        self.resumeAfterInterruption = false
    }

    public mutating func notePlayback(isPlaying: Bool) {
        playing = isPlaying
    }

    public mutating func handle(_ command: SessionCommand) -> SessionAction {
        switch command {
        case .remotePlay:
            playing = true
            return .play
        case .remotePause:
            playing = false
            return .pause
        case .remoteToggle:
            playing.toggle()
            return .toggle
        case .remoteNext:
            return .next
        case .remotePrevious:
            return .previous
        case .remoteSeek(let time):
            return .seek(time)
        case .interruptionBegan:
            resumeAfterInterruption = playing
            playing = false
            return .pause
        case .interruptionEnded(let shouldResume):
            let resume = shouldResume && resumeAfterInterruption
            resumeAfterInterruption = false
            if resume {
                playing = true
                return .play
            }
            return .none
        case .routeChanged(let route):
            self.route = route
            return .none
        case .routeDeviceRemoved:
            route = .speaker
            playing = false
            return .pause
        }
    }
}
