import Foundation

public struct TrackID: Hashable, Codable, Sendable {
    public let rawValue: String

    public init?(rawValue: String) {
        let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200, !trimmed.contains("/") else { return nil }
        self.rawValue = trimmed
    }
}

public enum CollectionKind: String, Codable, Sendable, CaseIterable {
    case demo
    case owned
}

public enum AudioFormat: String, Codable, Sendable, CaseIterable {
    case mp3, flac, m4a, mp4a, wav, aiff, aif, aac, ogg, opus, alac

    public var label: String { rawValue.uppercased() }

    public static func from(extension ext: String) -> AudioFormat? {
        AudioFormat(rawValue: ext.lowercased())
    }
}

public enum ShellFinish: String, Codable, Sendable, CaseIterable {
    case violet
    case smoke
    case glacier

    public var title: String {
        switch self {
        case .violet: return "Atomic violet"
        case .smoke: return "Clear smoke"
        case .glacier: return "Glacier"
        }
    }
}

public enum WheelTint: String, Codable, Sendable, CaseIterable {
    case original
    case carbon
    case plum

    public var title: String {
        switch self {
        case .original: return "Original black"
        case .carbon: return "Carbon"
        case .plum: return "Plum"
        }
    }
}

public enum LCDAccent: String, Codable, Sendable, CaseIterable {
    case blue
    case violet
    case green

    public var title: String {
        switch self {
        case .blue: return "Blue"
        case .violet: return "Violet"
        case .green: return "Green"
        }
    }
}

public struct PlayerSettings: Equatable, Codable, Sendable {
    public var shell: ShellFinish
    public var wheel: WheelTint
    public var lcd: LCDAccent
    public var haptics: Bool
    public var clicks: Bool

    public init(
        shell: ShellFinish = .violet,
        wheel: WheelTint = .original,
        lcd: LCDAccent = .blue,
        haptics: Bool = true,
        clicks: Bool = false
    ) {
        self.shell = shell
        self.wheel = wheel
        self.lcd = lcd
        self.haptics = haptics
        self.clicks = clicks
    }

    private enum CodingKeys: String, CodingKey {
        case shell, wheel, lcd, haptics, clicks
    }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        shell = try box.decodeIfPresent(ShellFinish.self, forKey: .shell) ?? .violet
        wheel = try box.decodeIfPresent(WheelTint.self, forKey: .wheel) ?? .original
        lcd = try box.decodeIfPresent(LCDAccent.self, forKey: .lcd) ?? .blue
        haptics = try box.decodeIfPresent(Bool.self, forKey: .haptics) ?? true
        clicks = try box.decodeIfPresent(Bool.self, forKey: .clicks) ?? false
    }

    public func encode(to encoder: Encoder) throws {
        var box = encoder.container(keyedBy: CodingKeys.self)
        try box.encode(shell, forKey: .shell)
        try box.encode(wheel, forKey: .wheel)
        try box.encode(lcd, forKey: .lcd)
        try box.encode(haptics, forKey: .haptics)
        try box.encode(clicks, forKey: .clicks)
    }
}

public struct Track: Equatable, Codable, Sendable, Identifiable {
    public var id: TrackID
    public var collection: CollectionKind
    public var relativePath: String
    public var byteLength: Int64
    public var modifiedAtMillis: Int64
    public var title: String
    public var artist: String
    public var album: String
    public var albumArtist: String
    public var disc: Int
    public var trackNumber: Int
    public var format: AudioFormat
    public var folder: String
    public var available: Bool

    public init(
        id: TrackID,
        collection: CollectionKind,
        relativePath: String,
        byteLength: Int64,
        modifiedAtMillis: Int64,
        title: String,
        artist: String,
        album: String,
        albumArtist: String,
        disc: Int,
        trackNumber: Int,
        format: AudioFormat,
        folder: String,
        available: Bool
    ) {
        self.id = id
        self.collection = collection
        self.relativePath = relativePath
        self.byteLength = byteLength
        self.modifiedAtMillis = modifiedAtMillis
        self.title = title
        self.artist = artist
        self.album = album
        self.albumArtist = albumArtist
        self.disc = disc
        self.trackNumber = trackNumber
        self.format = format
        self.folder = folder
        self.available = available
    }

    public var groupingArtist: String {
        albumArtist.isEmpty ? artist : albumArtist
    }
}

public struct AlbumKey: Hashable, Codable, Sendable {
    public var artist: String
    public var title: String

    public init(artist: String, title: String) {
        self.artist = artist
        self.title = title
    }
}

public struct Album: Equatable, Sendable {
    public var key: AlbumKey
    public var title: String
    public var artist: String
    public var tracks: [Track]

    public init(key: AlbumKey, title: String, artist: String, tracks: [Track]) {
        self.key = key
        self.title = title
        self.artist = artist
        self.tracks = tracks
    }
}

public struct PlaybackCheckpoint: Equatable, Codable, Sendable {
    public var collection: CollectionKind
    public var trackID: TrackID
    public var position: TimeInterval
    public var wasPlaying: Bool

    public init(collection: CollectionKind, trackID: TrackID, position: TimeInterval, wasPlaying: Bool) {
        self.collection = collection
        self.trackID = trackID
        self.position = position
        self.wasPlaying = wasPlaying
    }
}

public struct NowPlayingInfo: Equatable, Sendable {
    public var title: String
    public var artist: String
    public var album: String
    public var duration: TimeInterval
    public var elapsed: TimeInterval
    public var rate: Double

    public init(title: String, artist: String, album: String, duration: TimeInterval, elapsed: TimeInterval, rate: Double) {
        self.title = title
        self.artist = artist
        self.album = album
        self.duration = duration
        self.elapsed = elapsed
        self.rate = rate
    }
}

public func nowPlayingInfo(track: Track, position: TimeInterval, duration: TimeInterval, playing: Bool) -> NowPlayingInfo {
    NowPlayingInfo(
        title: track.title,
        artist: track.artist,
        album: track.album,
        duration: duration,
        elapsed: position,
        rate: playing ? 1 : 0
    )
}

public enum LibraryError: Error, Equatable {
    case corruptIndex
    case missingFile(TrackID)
    case interrupted
}

public struct ImportSource: Equatable, Sendable {
    public var relativePath: String
    public var modifiedAtMillis: Int64
    public var fileURL: URL

    public init(relativePath: String, modifiedAtMillis: Int64, fileURL: URL) {
        self.relativePath = relativePath
        self.modifiedAtMillis = modifiedAtMillis
        self.fileURL = fileURL
    }
}

public enum ImportItemResult: Equatable, Sendable {
    case added(TrackID)
    case duplicate(TrackID)
    case failed(filename: String, reason: ImportFailureReason)
}

public enum ImportFailureReason: Error, Equatable, Sendable {
    case unreadable
    case unsupportedType
    case noSpace
}

public struct ImportReport: Equatable, Sendable {
    public var results: [ImportItemResult]

    public init(results: [ImportItemResult]) {
        self.results = results
    }

    public var added: [TrackID] {
        results.compactMap { if case .added(let id) = $0 { return id }; return nil }
    }

    public var duplicates: [TrackID] {
        results.compactMap { if case .duplicate(let id) = $0 { return id }; return nil }
    }

    public var failures: [(filename: String, reason: ImportFailureReason)] {
        results.compactMap {
            if case .failed(let name, let reason) = $0 { return (name, reason) }
            return nil
        }
    }
}

public func importNotice(_ report: ImportReport) -> String {
    var parts: [String] = []
    if !report.added.isEmpty { parts.append("\(report.added.count) added") }
    if !report.duplicates.isEmpty { parts.append("\(report.duplicates.count) already in your collection") }
    let unreadable = report.failures.filter { $0.reason == .unreadable || $0.reason == .unsupportedType }
    let full = report.failures.filter { $0.reason == .noSpace }
    if !unreadable.isEmpty { parts.append("\(unreadable.count) unreadable") }
    if !full.isEmpty {
        let names = full.map(\.filename).joined(separator: ", ")
        parts.append("storage full for \(names)")
    }
    return parts.isEmpty ? "No audio files selected." : parts.joined(separator: " · ")
}

enum CrashPoint: Equatable {
    case afterPartial
    case afterInsert
    case afterPromote
}
