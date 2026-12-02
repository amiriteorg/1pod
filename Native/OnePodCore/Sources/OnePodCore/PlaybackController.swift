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

    public init(engine: PlaybackEngine) {
        self.engine = engine
    }

    public func play(_ track: Track, url: URL, collection: CollectionKind) throws {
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
        engine.play()
        storeCheckpoint(position: engine.position, wasPlaying: true)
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
        let count = tracks.count
        let current = tracks.firstIndex { $0.id == track?.id } ?? 0
        let nextIndex = ((current + delta) % count + count) % count
        let next = tracks[nextIndex]
        guard next.available, let file = url(next) else { return }
        try play(next, url: file, collection: next.collection)
        if !wasPlaying { pause() }
    }

    public func advanceAfterEnd(tracks: [Track], url: (Track) -> URL?) throws {
        guard let track, let index = tracks.firstIndex(where: { $0.id == track.id }) else {
            pause()
            return
        }
        guard index + 1 < tracks.count else {
            pause()
            return
        }
        let next = tracks[index + 1]
        guard next.available, let file = url(next) else {
            pause()
            return
        }
        try play(next, url: file, collection: next.collection)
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
        self.checkpoint = PlaybackCheckpoint(
            collection: checkpoint.collection,
            trackID: checkpoint.trackID,
            position: engine.position,
            wasPlaying: checkpoint.wasPlaying
        )
    }

    /// Updates the tracked item when the underlying system player advances to the next track on its own.
    public func syncExternalTrack(_ track: Track, collection: CollectionKind) {
        self.track = track
        self.collection = collection
        storeCheckpoint(position: engine.position, wasPlaying: engine.isPlaying)
    }

    /// Pauses and forgets the loaded track, e.g. after disconnecting the source it came from.
    public func clear() {
        engine.pause()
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
