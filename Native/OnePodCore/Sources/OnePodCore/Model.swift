import Foundation

public struct TrackID: Hashable, Codable, Sendable {
    public let rawValue: String

    public init?(rawValue: String) {
        let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200, !trimmed.contains("/") else { return nil }
        self.rawValue = trimmed
    }

    /// A song on the listener's own music server, played from there and not kept in the library.
    public var isFromServer: Bool { rawValue.hasPrefix("server-") }

    /// An internet radio station from the listener's music server's list. It plays from the station.
    public var isRadio: Bool { rawValue.hasPrefix("radio-") }

    /// An owned, downloaded, DRM-free item in the iPhone's iTunes / Music library (`ipod-library://`).
    public var isFromLocalMediaLibrary: Bool { rawValue.hasPrefix("itunes-") }

    /// A cloud or DRM item in the listener's iTunes / Apple Music library, played via system Music player when opted in.
    public var isFromAppleMusic: Bool { rawValue.hasPrefix("apple-") }

    /// Any song or audiobook from the iPhone's iTunes / Music library (local or opted-in cloud).
    public var isFromMediaLibrary: Bool { isFromLocalMediaLibrary || isFromAppleMusic }

    /// An audiobook entry read from the iPhone's iTunes / Music library.
    public var isMediaAudiobook: Bool {
        rawValue.hasPrefix("itunes-book-") || rawValue.hasPrefix("apple-book-")
    }
}

public enum CollectionKind: String, Codable, Sendable, CaseIterable {
    case demo
    case owned
}

public enum AudioFormat: String, Codable, Sendable, CaseIterable {
    case mp3, flac, m4a, m4b, mp4a, wav, aiff, aif, aac, ogg, opus, alac

    public var label: String { rawValue.uppercased() }

    public static func from(extension ext: String) -> AudioFormat? {
        AudioFormat(rawValue: ext.lowercased())
    }
}

public enum ShellFinish: String, Codable, Sendable, CaseIterable {
    case violet
    case smoke
    case glacier
    case cobalt
    case ember
    case rose
    case bone

    public var title: String {
        switch self {
        case .violet: return "Atomic violet"
        case .smoke: return "Clear smoke"
        case .glacier: return "Glacier"
        case .cobalt: return "Cobalt"
        case .ember: return "Ember"
        case .rose: return "Rose"
        case .bone: return "Bone"
        }
    }
}

/// What the housing is made of: clear dyed plastic that shows the parts inside,
/// or an anodized aluminum face on a polished steel back.
public enum ShellMaterial: String, Codable, Sendable, CaseIterable {
    case clear
    case metal

    public var title: String {
        switch self {
        case .clear: return "Transparent"
        case .metal: return "Metal"
        }
    }
}

extension ShellFinish {
    /// The same finishes read as dyes in plastic and as anodized colors in metal.
    public func title(in material: ShellMaterial) -> String {
        guard material == .metal else { return title }
        switch self {
        case .violet: return "Violet"
        case .smoke: return "Black"
        case .glacier: return "Green"
        case .cobalt: return "Blue"
        case .ember: return "Orange"
        case .rose: return "Pink"
        case .bone: return "Silver"
        }
    }
}

/// Dimming of the case and the screen for dark rooms.
public enum DimMode: String, Codable, Sendable, CaseIterable {
    case off
    case on
    /// Follows the phone: dim when its own screen brightness is turned low.
    case auto

    public var title: String {
        switch self {
        case .off: return "Off"
        case .on: return "On"
        case .auto: return "Auto"
        }
    }
}

/// How hard the wheel's detents and presses land.
public enum HapticStrength: String, Codable, Sendable, CaseIterable {
    case light
    case medium
    case strong

    public var title: String {
        switch self {
        case .light: return "Light"
        case .medium: return "Medium"
        case .strong: return "Strong"
        }
    }

    /// What every haptic's intensity is multiplied by.
    public var scale: Double {
        switch self {
        case .light: return 0.5
        case .medium: return 0.78
        case .strong: return 1.0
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
    case pink

    public var title: String {
        switch self {
        case .blue: return "Blue"
        case .violet: return "Violet"
        case .green: return "Green"
        case .pink: return "Pink"
        }
    }
}

/// How a list plays. Songs: in any order. Albums: the albums in any order, each album's songs in order.
public enum ShuffleMode: String, Codable, Sendable, CaseIterable {
    case off
    case songs
    case albums

    public var title: String {
        switch self {
        case .off: return "Off"
        case .songs: return "Songs"
        case .albums: return "Albums"
        }
    }
}

/// What happens when a song ends: the next one, until the list ends; the same one again; or the list from its start.
public enum RepeatMode: String, Codable, Sendable, CaseIterable {
    case off
    case one
    case all

    public var title: String {
        switch self {
        case .off: return "Off"
        case .one: return "One"
        case .all: return "All"
        }
    }
}

public struct PlayerSettings: Equatable, Codable, Sendable {
    public var shell: ShellFinish
    public var wheel: WheelTint
    public var lcd: LCDAccent
    public var haptics: Bool
    public var clicks: Bool
    public var material: ShellMaterial
    /// Off until the listener turns it on. When on, album and artist names are sent to an
    /// open music database to find missing covers and artist details.
    public var lookup: Bool
    public var dim: DimMode
    public var hapticStrength: HapticStrength
    /// Sits the player at the bottom of the screen instead of the middle, to bring the wheel under the thumb.
    public var lowered: Bool
    /// True while the listener is signed in to a music server of their own. The home menu then has a row for it.
    public var server: Bool
    /// True while the listener has connected their iPhone's iTunes / Music library of owned, DRM-free songs.
    public var mediaLibrary: Bool
    /// Off until the listener opts in. When on, undownloaded iCloud purchases and Apple Music library items
    /// also appear and play directly via the system Music player without needing to be downloaded first.
    public var appleMusicCloud: Bool
    /// Playback speed for audiobooks. Music always plays at 1.0×.
    public var audiobookSpeed: AudiobookSpeed
    public var shuffle: ShuffleMode
    public var repeatMode: RepeatMode
    /// Advanced › Lyrics. Nil, and off, until the listener turns it on and gives the address of a
    /// Lyrica server they run. Turning it off forgets the address.
    public var lyricsServer: URL?
    /// How the sound is shaped. It is for sound 1Pod plays itself, which Apple Music is not.
    public var equalizer: EqualizerPreset
    /// Plays loud songs quieter, so all sound about as loud as each other.
    public var soundCheck: Bool
    /// Playback speed for podcast episodes.
    public var podcastSpeed: AudiobookSpeed
    /// A book or an episode goes on a few seconds before where it was left, more after a longer pause.
    public var smartRewind: Bool
    /// How many of each subscribed show's newest episodes are fetched by themselves.
    public var autoDownload: AutoDownload
    /// Takes an episode off the phone once it has been heard to its end.
    public var removeHeard: Bool

    public init(
        shell: ShellFinish = .violet,
        wheel: WheelTint = .original,
        lcd: LCDAccent = .blue,
        haptics: Bool = true,
        clicks: Bool = false,
        material: ShellMaterial = .clear,
        lookup: Bool = false,
        dim: DimMode = .off,
        lowered: Bool = false,
        hapticStrength: HapticStrength = .medium,
        server: Bool = false,
        mediaLibrary: Bool = false,
        appleMusicCloud: Bool = false,
        audiobookSpeed: AudiobookSpeed = .x1_0,
        shuffle: ShuffleMode = .off,
        repeatMode: RepeatMode = .off,
        lyricsServer: URL? = nil,
        equalizer: EqualizerPreset = .off,
        soundCheck: Bool = false,
        podcastSpeed: AudiobookSpeed = .x1_0,
        smartRewind: Bool = true,
        autoDownload: AutoDownload = .off,
        removeHeard: Bool = false
    ) {
        self.shell = shell
        self.wheel = wheel
        self.lcd = lcd
        self.haptics = haptics
        self.clicks = clicks
        self.material = material
        self.lookup = lookup
        self.dim = dim
        self.lowered = lowered
        self.hapticStrength = hapticStrength
        self.server = server
        self.mediaLibrary = mediaLibrary
        self.appleMusicCloud = appleMusicCloud
        self.audiobookSpeed = audiobookSpeed
        self.shuffle = shuffle
        self.repeatMode = repeatMode
        self.lyricsServer = lyricsServer
        self.equalizer = equalizer
        self.soundCheck = soundCheck
        self.podcastSpeed = podcastSpeed
        self.smartRewind = smartRewind
        self.autoDownload = autoDownload
        self.removeHeard = removeHeard
    }

    private enum CodingKeys: String, CodingKey {
        case shell, wheel, lcd, haptics, clicks, material, lookup, dim, lowered, hapticStrength, server, mediaLibrary, appleMusicCloud, audiobookSpeed, shuffle, lyricsServer, equalizer, soundCheck, podcastSpeed, smartRewind, autoDownload, removeHeard
        case repeatMode = "repeat"
    }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        /// A setting that is missing or cannot be read, such as a choice a later version added, falls
        /// back to its default. The others are kept.
        func read<T: Decodable>(_ key: CodingKeys, _ fallback: T) -> T {
            ((try? box.decodeIfPresent(T.self, forKey: key)) ?? nil) ?? fallback
        }
        shell = read(.shell, .violet)
        wheel = read(.wheel, .original)
        lcd = read(.lcd, .blue)
        haptics = read(.haptics, true)
        clicks = read(.clicks, false)
        material = read(.material, .clear)
        lookup = read(.lookup, false)
        dim = read(.dim, .off)
        lowered = read(.lowered, false)
        hapticStrength = read(.hapticStrength, .medium)
        server = read(.server, false)
        mediaLibrary = read(.mediaLibrary, false)
        appleMusicCloud = read(.appleMusicCloud, false)
        audiobookSpeed = read(.audiobookSpeed, .x1_0)
        shuffle = read(.shuffle, .off)
        repeatMode = read(.repeatMode, .off)
        lyricsServer = read(.lyricsServer, nil)
        equalizer = read(.equalizer, .off)
        soundCheck = read(.soundCheck, false)
        podcastSpeed = read(.podcastSpeed, .x1_0)
        smartRewind = read(.smartRewind, true)
        autoDownload = read(.autoDownload, .off)
        removeHeard = read(.removeHeard, false)
    }

    public func encode(to encoder: Encoder) throws {
        var box = encoder.container(keyedBy: CodingKeys.self)
        try box.encode(shell, forKey: .shell)
        try box.encode(wheel, forKey: .wheel)
        try box.encode(lcd, forKey: .lcd)
        try box.encode(haptics, forKey: .haptics)
        try box.encode(clicks, forKey: .clicks)
        try box.encode(material, forKey: .material)
        try box.encode(lookup, forKey: .lookup)
        try box.encode(dim, forKey: .dim)
        try box.encode(lowered, forKey: .lowered)
        try box.encode(hapticStrength, forKey: .hapticStrength)
        try box.encode(server, forKey: .server)
        try box.encode(equalizer, forKey: .equalizer)
        try box.encode(soundCheck, forKey: .soundCheck)
        try box.encode(podcastSpeed, forKey: .podcastSpeed)
        try box.encode(smartRewind, forKey: .smartRewind)
        try box.encode(autoDownload, forKey: .autoDownload)
        try box.encode(removeHeard, forKey: .removeHeard)
        try box.encode(mediaLibrary, forKey: .mediaLibrary)
        try box.encode(appleMusicCloud, forKey: .appleMusicCloud)
        try box.encode(audiobookSpeed, forKey: .audiobookSpeed)
        try box.encode(shuffle, forKey: .shuffle)
        try box.encode(repeatMode, forKey: .repeatMode)
        try box.encodeIfPresent(lyricsServer, forKey: .lyricsServer)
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
    /// Empty when the file names none.
    public var genre: String
    /// Marked as part of a compilation of several artists.
    public var compilation: Bool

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
        available: Bool,
        genre: String = "",
        compilation: Bool = false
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
        self.genre = genre
        self.compilation = compilation
    }

    public var groupingArtist: String {
        albumArtist.isEmpty ? artist : albumArtist
    }

    /// True when this track belongs in Audiobooks rather than Music: `.m4b` files, tracks
    /// imported under `Audiobooks/`, or audiobooks from the iPhone's iTunes / Music library.
    public var isAudiobook: Bool {
        format == .m4b
            || id.isMediaAudiobook
            || relativePath.hasPrefix("Audiobooks/")
            || folder == "Audiobooks"
            || folder.hasPrefix("Audiobooks/")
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
    /// How fast the playhead moves now: 0 while paused.
    public var rate: Double
    /// How fast it moves while the track plays: an audiobook's chosen speed, 1 otherwise.
    public var defaultRate: Double

    public init(title: String, artist: String, album: String, duration: TimeInterval, elapsed: TimeInterval, rate: Double, defaultRate: Double = 1) {
        self.title = title
        self.artist = artist
        self.album = album
        self.duration = duration
        self.elapsed = elapsed
        self.rate = rate
        self.defaultRate = defaultRate
    }
}

/// Decides when the lock screen has to be told again. Between two tellings the system moves the
/// playhead by itself, so it is told when something changed, or when the playhead it must be
/// showing is no longer where the sound is.
public struct NowPlayingGate: Equatable, Sendable {
    private var last: NowPlayingInfo?
    private var also = ""
    private var at: TimeInterval = 0

    public init() {}

    /// What the system shows as the playhead at a moment, from what it was told last.
    public func shown(at now: TimeInterval) -> TimeInterval? {
        last.map { $0.elapsed + max(0, now - at) * $0.rate }
    }

    /// True when the names, the length, the rate or the playhead are not what was told.
    public func isStale(_ info: NowPlayingInfo, now: TimeInterval) -> Bool {
        guard let last, let shown = shown(at: now) else { return true }
        return info.title != last.title || info.artist != last.artist || info.album != last.album
            || info.rate != last.rate || info.defaultRate != last.defaultRate
            || abs(info.duration - last.duration) > 0.5 || abs(info.elapsed - shown) > 1
    }

    /// Records a telling and says whether it has to be made. `extra` is whatever else is shown:
    /// which cover, and where the track is in its list.
    public mutating func pass(_ info: NowPlayingInfo, extra: String, now: TimeInterval) -> Bool {
        guard extra != also || isStale(info, now: now) else { return false }
        last = info
        also = extra
        at = now
        return true
    }

    /// The next telling is made whatever it says.
    public mutating func reset() { last = nil }
}

/// `speed` is the rate the track plays at: an audiobook's chosen speed, 1 otherwise.
public func nowPlayingInfo(track: Track, position: TimeInterval, duration: TimeInterval, playing: Bool, speed: Double = 1) -> NowPlayingInfo {
    NowPlayingInfo(
        title: track.title,
        artist: track.artist,
        album: track.album,
        duration: duration,
        elapsed: position,
        rate: playing ? speed : 0,
        defaultRate: speed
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
    /// True when `fileURL` is a copy made for this import. The library then takes the file
    /// itself, where it would otherwise copy it a second time.
    public var staged: Bool
    /// Tags that were read from the file already, so the library does not read them again.
    public var tags: AudioTags?

    public init(relativePath: String, modifiedAtMillis: Int64, fileURL: URL, staged: Bool = false, tags: AudioTags? = nil) {
        self.relativePath = relativePath
        self.modifiedAtMillis = modifiedAtMillis
        self.fileURL = fileURL
        self.staged = staged
        self.tags = tags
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
