import Foundation

// MARK: Days

/// Days since 1970, counted from midnight where the listener is. A daily mix changes at local
/// midnight: at 23:59 it is still today's, at 00:00 it is the next day's. The offset is the one
/// in force at that moment, so a change to or from summer time moves midnight with the clock.
public func localDay(at date: Date, in zone: TimeZone) -> Int {
    let seconds = date.timeIntervalSince1970 + Double(zone.secondsFromGMT(for: date))
    guard seconds.isFinite, abs(seconds) < 1e15 else { return 0 }
    return Int((seconds / 86_400).rounded(.down))
}

// MARK: Kept daily mixes

/// The daily mixes as they were first drawn today, so that each one is the same list all day,
/// whatever is played. The draw leans away from what was heard lately, so drawing again after a
/// play would give another list.
///
/// The app keeps this in a small JSON file. A file that is missing or cannot be read keeps
/// nothing, and the mixes are drawn again.
public struct DailyMixes: Codable, Equatable, Sendable {
    /// The day the lists are for, as `localDay` counts it.
    public var day: Int
    /// Song ids in the order they play, by the key of the mix.
    public var lists: [String: [String]]

    public init(day: Int = .min, lists: [String: [String]] = [:]) {
        self.day = day
        self.lists = lists
    }

    /// What a saved file holds. Missing or damaged, it holds nothing.
    public static func read(_ data: Data?) -> DailyMixes {
        guard let data, let kept = try? JSONDecoder().decode(DailyMixes.self, from: data) else { return DailyMixes() }
        return kept
    }

    public func encoded() -> Data? {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return try? encoder.encode(self)
    }

    /// The list kept under `key` for `day`, without the songs that are no longer in `library`.
    /// The first time a key is asked about on a day, `draw` makes the list and it is kept. An
    /// empty draw is not kept, so a library that gains its first songs gets its mix the same day,
    /// and a kept list none of whose songs are left is drawn again. A new day forgets every list.
    public mutating func list(_ key: String, day: Int, library: [String: Track], draw: () -> [Track]) -> [Track] {
        if self.day != day {
            self.day = day
            lists = [:]
        }
        if let ids = lists[key] {
            let left = ids.compactMap { library[$0] }
            if !left.isEmpty { return left }
        }
        let drawn = draw()
        lists[key] = drawn.isEmpty ? nil : drawn.map(\.id.rawValue)
        return drawn
    }
}

// MARK: The playlists 1Pod makes

/// The lists the Playlists page shows that 1Pod makes by itself.
public struct MadePlaylists: Equatable, Sendable {
    /// Every smart playlist's songs. Today's Mix is the one kept for the day.
    public var smart: [SmartPlaylist: [Track]]

    public init(smart: [SmartPlaylist: [Track]] = [:]) {
        self.smart = smart
    }

    public func tracks(_ kind: SmartPlaylist) -> [Track] { smart[kind] ?? [] }
}

/// Today's Mix kept for the day, and the other smart playlists as the history has them now.
///
/// `scope` keeps the lists of one collection apart from another's, so a mix drawn from the demo
/// songs does not stand in for the listener's own.
public func madePlaylists(tracks: [Track], history: PlayHistory, day: Int, scope: String = "", kept: inout DailyMixes) -> MadePlaylists {
    let playable = tracks.filter(\.available)
    var library: [String: Track] = [:]
    library.reserveCapacity(playable.count)
    for track in playable where library[track.id.rawValue] == nil { library[track.id.rawValue] = track }
    var smart: [SmartPlaylist: [Track]] = [:]
    for kind in SmartPlaylist.allCases where kind != .todaysMix {
        smart[kind] = smartPlaylist(kind, tracks: playable, history: history, day: day)
    }
    smart[.todaysMix] = kept.list(keptKey(SmartPlaylist.todaysMix.rawValue, scope: scope), day: day, library: library) {
        smartPlaylist(.todaysMix, tracks: playable, history: history, day: day)
    }
    return MadePlaylists(smart: smart)
}

private func keptKey(_ key: String, scope: String) -> String {
    scope.isEmpty ? key : "\(scope)/\(key)"
}

/// The made playlists, built once and kept while the day, the library and the history stay the
/// same. The Playlists page is drawn again at every turn of the wheel, and building them sorts
/// and draws from the whole library. Comparing lists and histories that share their storage
/// costs nothing, so the app's own are recognised at once.
public final class MadePlaylistsCache: @unchecked Sendable {
    private let lock = NSLock()
    private var built: (tracks: [Track], history: PlayHistory, day: Int, scope: String, value: MadePlaylists)?

    public init() {}

    public func playlists(tracks: [Track], history: PlayHistory, day: Int, scope: String = "", kept: inout DailyMixes) -> MadePlaylists {
        lock.lock()
        defer { lock.unlock() }
        if let built, built.day == day, built.scope == scope, built.tracks == tracks, built.history == history {
            return built.value
        }
        let value = madePlaylists(tracks: tracks, history: history, day: day, scope: scope, kept: &kept)
        built = (tracks, history, day, scope, value)
        return value
    }
}
