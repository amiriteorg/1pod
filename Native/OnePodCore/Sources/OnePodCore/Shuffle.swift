import Foundation

// 1Pod on the Apple Watch: a small clip-on player with a round control pad, a three-way switch
// and a button that says what is playing. It holds the albums, songs, playlists, mixes, books
// and podcasts the listener puts on it from the iPhone, each as a list, and plays them. With
// nothing on it, its pad works the iPhone instead. These are its rules. The app files draw it,
// copy the files and play them.

/// The parts of the round pad. The center plays and pauses, the top and bottom change the
/// volume, and the left and right go back and on.
public enum ShuffleControl: String, Equatable, Sendable, CaseIterable {
    case playPause
    case volumeUp
    case volumeDown
    case previous
    case next
}

/// What a touch on the front of the player presses. `x` and `y` are measured from the center of
/// the pad in units of the pad's radius, with `y` growing downward, and `centerRadius` is the
/// center button's radius in the same units. Outside the center, a touch counts as the part of
/// the ring it lies toward, even past the ring's edge: on a face this small a thumb that misses
/// the ring still means it. The diagonals divide the parts, and a touch on one counts as volume.
public func shuffleControl(x: Double, y: Double, centerRadius: Double) -> ShuffleControl {
    if x * x + y * y <= centerRadius * centerRadius { return .playPause }
    if abs(x) > abs(y) { return x > 0 ? .next : .previous }
    return y < 0 ? .volumeUp : .volumeDown
}

/// The three-way switch on the top edge: off, the songs in order, or shuffled.
public enum ShuffleSwitch: String, Codable, Equatable, Sendable, CaseIterable {
    case off
    case inOrder
    case shuffle

    /// A tap moves it one place along, from shuffle back to off.
    public var next: ShuffleSwitch {
        switch self {
        case .off: return .inOrder
        case .inOrder: return .shuffle
        case .shuffle: return .off
        }
    }

    /// How the songs play, or nil when the switch is off and nothing plays.
    public var order: ShuffleMode? {
        switch self {
        case .off: return nil
        case .inOrder: return .off
        case .shuffle: return .songs
        }
    }

    /// What is said when the switch moves, for anyone who cannot see it.
    public var title: String {
        switch self {
        case .off: return "Off"
        case .inOrder: return "Play in order"
        case .shuffle: return "Shuffle"
        }
    }
}

/// Steps the volume, kept in sixteenths, by `steps` and holds it between silent and full.
public func shuffleVolume(_ volume: Double, steps: Int) -> Double {
    let sixteenths = (volume * 16).rounded() + Double(steps)
    return min(16, max(0, sixteenths)) / 16
}

/// One thing put on the watch, as the listener chose it on the phone: an album, a song, a
/// playlist or a mix, On-The-Go, a book, or a podcast's downloaded episodes. Each goes to the
/// watch as one list, named for what it is, and follows it: an album that gains a song, or
/// today's mix after midnight, is sent again as it now is.
public enum WatchPick: Hashable, Codable, Sendable {
    case smart(SmartPlaylist)
    case mix(DailyMix)
    case onTheGo
    case playlist(String)
    case album(AlbumKey)
    case song(TrackID)
    case audiobook(BookKey)
    case podcast(String)
}

/// Adds the pick at the end, or takes it off when it is already on.
public func toggled(_ pick: WatchPick, in picks: [WatchPick]) -> [WatchPick] {
    picks.contains(pick) ? picks.filter { $0 != pick } : picks + [pick]
}

/// How much goes on the watch: as much as the player it looks like held.
public let watchSongLimit = 500
public let watchByteBudget: Int64 = 2_000_000_000

/// One list on the watch: its name, and its songs, episodes or book parts in order.
public struct WatchList: Equatable, Sendable {
    public var title: String
    public var tracks: [Track]

    public init(title: String, tracks: [Track]) {
        self.title = title
        self.tracks = tracks
    }
}

/// What of the chosen lists goes to the watch: each list in the order it was put on, its tracks
/// in their order and each once, only tracks that are files on the phone (`bytes` gives a
/// track's size, or nil when it is not a file there, such as a stream). A file in two lists is
/// sent and counted once. A track that would take the watch past `budget` bytes or `limit`
/// files is passed over and the smaller ones after it still go, as iTunes' Autofill did. A list
/// left with nothing is not sent.
public func watchLists(_ lists: [WatchList], bytes: (Track) -> Int64?, budget: Int64 = watchByteBudget, limit: Int = watchSongLimit) -> [WatchList] {
    var sent: Set<TrackID> = []
    var used: Int64 = 0
    var result: [WatchList] = []
    for list in lists {
        var kept: [Track] = []
        var inList: Set<TrackID> = []
        for track in list.tracks where track.available && !inList.contains(track.id) {
            guard let size = bytes(track), size >= 0 else { continue }
            if !sent.contains(track.id) {
                guard sent.count < limit, used + size <= budget else { continue }
                sent.insert(track.id)
                used += size
            }
            inList.insert(track.id)
            kept.append(track)
        }
        if !kept.isEmpty { result.append(WatchList(title: list.title, tracks: kept)) }
    }
    return result
}

/// Where a long track on the watch starts again: a book's part or an episode goes on from where
/// it was left, unless it was left in its last half minute, which counts as heard. Songs, under
/// ten minutes, always start from the beginning.
public func watchResume(at saved: TimeInterval?, duration: TimeInterval) -> TimeInterval {
    guard let saved, duration >= 600, saved > 0, saved < duration - 30 else { return 0 }
    return saved
}

/// What brings the watch to the songs wanted: the ones to send, in the order wanted, that it
/// has not got and that are not already on their way, and the ones it has that are no longer
/// wanted, in a fixed order.
public struct WatchSyncPlan: Equatable, Sendable {
    public var send: [String]
    public var remove: [String]

    public init(send: [String], remove: [String]) {
        self.send = send
        self.remove = remove
    }
}

public func watchSyncPlan(wanted: [String], onWatch: Set<String>, sending: Set<String>) -> WatchSyncPlan {
    var send: [String] = []
    var listed: Set<String> = []
    for id in wanted where listed.insert(id).inserted && !onWatch.contains(id) && !sending.contains(id) {
        send.append(id)
    }
    let remove = onWatch.subtracting(listed).sorted()
    return WatchSyncPlan(send: send, remove: remove)
}

/// What the button on the top edge says: the song and who it is by, as the player it looks like
/// did. A song with no artist is said by its title alone. With nothing to play, it says how to
/// put songs on.
public func spokenTitle(of track: Track?) -> String {
    guard let track else { return "No songs. On your iPhone, choose them in Settings, Advanced, Apple Watch." }
    let artist = track.artist.trimmingCharacters(in: .whitespacesAndNewlines)
    if artist.isEmpty || artist == "Unknown artist" { return track.title }
    return "\(track.title), by \(artist)"
}
