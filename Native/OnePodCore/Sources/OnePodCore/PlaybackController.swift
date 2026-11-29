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
