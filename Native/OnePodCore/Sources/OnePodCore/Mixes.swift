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

// MARK: Moods

/// A mood a mix can be drawn for. It is read from the genre names alone, through a fixed table:
/// nothing is sent anywhere, and nothing more is read from the files.
public enum Mood: String, Codable, Equatable, Hashable, Sendable, CaseIterable {
    case chill
    case energy
    case feelGood
    case focus

    public var title: String {
        switch self {
        case .chill: return "Chill"
        case .energy: return "Energy"
        case .feelGood: return "Feel Good"
        case .focus: return "Focus"
        }
    }
}

/// Genre words and the moods they stand for.
///
/// A genre's name is read as words, in any case and without accents; anything that is not a
/// letter or a digit stands between words, so "Hip-Hop", "R&B" and "Lo-Fi" read as "hip hop",
/// "r b" and "lo fi". Only whole words match: "Classic Rock" is not "classical", and "Popcorn" is
/// not "pop". Where several words make one entry, the longest entry that fits is taken, so
/// post-rock is Focus and not also Energy, and lo-fi hip hop is not Energy. A genre whose words
/// name nothing here is in no mood; one that names several is in each of them.
private let moodTable: [(words: String, moods: [Mood])] = [
    // Chill: slow, soft, in the background.
    ("ambient", [.chill, .focus]), ("chill", [.chill]), ("chillout", [.chill]), ("chill out", [.chill]),
    ("chillwave", [.chill]), ("chillhop", [.chill, .focus]), ("lo fi", [.chill, .focus]), ("lofi", [.chill, .focus]),
    ("lo fi hip hop", [.chill, .focus]), ("lofi hip hop", [.chill, .focus]), ("downtempo", [.chill]),
    ("trip hop", [.chill]), ("lounge", [.chill]), ("new age", [.chill]), ("easy listening", [.chill]),
    ("acoustic", [.chill]), ("bossa nova", [.chill]), ("jazz", [.chill]), ("folk", [.chill]), ("sleep", [.chill]),
    ("meditation", [.chill]), ("relaxation", [.chill]), ("soft rock", [.chill, .feelGood]),
    ("dream pop", [.chill, .feelGood]), ("deep house", [.chill, .energy]),
    // Energy: loud, fast, made to move to.
    ("rock", [.energy]), ("metal", [.energy]), ("metalcore", [.energy]), ("punk", [.energy]), ("hardcore", [.energy]),
    ("grunge", [.energy]), ("edm", [.energy]), ("dance", [.energy]), ("techno", [.energy]), ("house", [.energy]),
    ("trance", [.energy]), ("drum and bass", [.energy]), ("drum n bass", [.energy]), ("drum bass", [.energy]),
    ("dnb", [.energy]), ("dubstep", [.energy]), ("jungle", [.energy]), ("breakbeat", [.energy]), ("big beat", [.energy]),
    ("hip hop", [.energy]), ("hiphop", [.energy]), ("rap", [.energy]), ("trap", [.energy]), ("grime", [.energy]),
    ("drill", [.energy]), ("electro", [.energy]), ("hardstyle", [.energy]), ("industrial", [.energy]), ("workout", [.energy]),
    // Feel Good: bright, warm, to sing along to.
    ("pop", [.feelGood]), ("synthpop", [.feelGood]), ("electropop", [.feelGood]), ("kpop", [.feelGood]), ("jpop", [.feelGood]),
    ("disco", [.feelGood]), ("funk", [.feelGood]), ("soul", [.feelGood]), ("motown", [.feelGood]), ("gospel", [.feelGood]),
    ("r b", [.feelGood]), ("rnb", [.feelGood]), ("rhythm and blues", [.feelGood]), ("rhythm blues", [.feelGood]),
    ("reggae", [.feelGood]), ("ska", [.feelGood]), ("dancehall", [.feelGood]), ("reggaeton", [.feelGood]),
    ("latin", [.feelGood]), ("latina", [.feelGood]), ("latino", [.feelGood]), ("salsa", [.feelGood]), ("samba", [.feelGood]),
    ("afrobeat", [.feelGood]), ("afrobeats", [.feelGood]), ("swing", [.feelGood]), ("country", [.feelGood]),
    // Focus: few or no words, steady.
    ("classical", [.focus]), ("neoclassical", [.focus]), ("baroque", [.focus]), ("orchestral", [.focus]),
    ("chamber music", [.focus]), ("instrumental", [.focus]), ("piano", [.focus]), ("soundtrack", [.focus]),
    ("score", [.focus]), ("post rock", [.focus]), ("postrock", [.focus]), ("study", [.focus]),
]

private let moodsByWords: [String: [Mood]] = Dictionary(moodTable.map { ($0.words, $0.moods) }, uniquingKeysWith: { first, _ in first })
private let longestMoodEntry = moodTable.map { $0.words.split(separator: " ").count }.max() ?? 1

/// The words of a genre's name, folded: lower case, without accents, split at anything that is
/// not a letter or a digit.
func genreWords(_ genre: String) -> [String] {
    genre.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
        .split { !($0.isLetter || $0.isNumber) }
        .map(String.init)
}

/// The moods a genre belongs to, in the order of `Mood`. See `moodTable`.
public func moods(ofGenre genre: String) -> [Mood] {
    let words = genreWords(genre)
    var found: Set<Mood> = []
    var at = 0
    while at < words.count {
        var taken = 1
        for length in stride(from: min(longestMoodEntry, words.count - at), through: 1, by: -1) {
            if let moods = moodsByWords[words[at..<(at + length)].joined(separator: " ")] {
                found.formUnion(moods)
                taken = length
                break
            }
        }
        at += taken
    }
    return Mood.allCases.filter { found.contains($0) }
}

// MARK: Genre and mood mixes

/// A mix 1Pod draws by itself each day, from the songs of one genre or of one mood. It leans
/// toward songs not heard lately and keeps one artist from playing twice in a row, as Today's
/// Mix does, and it is kept for the day as Today's Mix is.
public enum DailyMix: Hashable, Codable, Sendable {
    /// The genre as the Genres page spells it.
    case byGenre(String)
    case byMood(Mood)

    /// A mix is made from at least this many playable songs, and holds at most this many.
    public static let least = 10
    public static let length = 25
    /// Only the genres with the most songs get a mix.
    public static let mostGenres = 8

    /// "Rock Mix", "Feel Good Mix".
    public var title: String {
        switch self {
        case .byGenre(let name): return "\(name) Mix"
        case .byMood(let mood): return "\(mood.title) Mix"
        }
    }

    /// What its list is kept under for the day. A genre is the same genre in any case, as on the
    /// Genres page.
    public var key: String {
        switch self {
        case .byGenre(let name): return "genre/\(name.lowercased())"
        case .byMood(let mood): return "mood/\(mood.rawValue)"
        }
    }
}

/// A mix and its songs.
public struct MixList: Equatable, Sendable {
    public var mix: DailyMix
    public var tracks: [Track]

    public init(mix: DailyMix, tracks: [Track]) {
        self.mix = mix
        self.tracks = tracks
    }
}

/// A number of its own for each mix, so mixes drawn on the same day differ, and the same on every
/// phone: FNV-1a over the key's UTF-8 bytes.
func mixSalt(_ key: String) -> UInt64 {
    var hash: UInt64 = 0xCBF2_9CE4_8422_2325
    for byte in key.utf8 { hash = (hash ^ UInt64(byte)) &* 0x0000_0100_0000_01B3 }
    return hash
}

/// The songs each mix is drawn from. They change only when the library does, so they are kept
/// apart from what the history changes.
struct MixPools: Sendable {
    /// The tracks that can play, in the order they were added, and each by its id.
    var playable: [Track]
    var library: [String: Track]
    /// The genres with at least ten playable songs, the eight with the most, A to Z.
    var genres: [MixList]
    /// Each mood with at least ten playable songs, in the order of `Mood`.
    var moods: [MixList]

    init(_ tracks: [Track]) {
        playable = tracks.filter(\.available)
        var library: [String: Track] = [:]
        library.reserveCapacity(playable.count)
        for track in playable where library[track.id.rawValue] == nil { library[track.id.rawValue] = track }
        self.library = library

        // The index the Genres page uses, so genres are spelled and grouped as it shows them.
        let index = LibraryIndex.of(tracks)
        var counted: [(place: Int, name: String, songs: [Track])] = []
        for (place, name) in index.genres.enumerated() {
            let songs = index.songs(inGenre: name).filter(\.available)
            if songs.count >= DailyMix.least { counted.append((place, name, songs)) }
        }
        let biggest = counted.sorted { lhs, rhs in
            lhs.songs.count != rhs.songs.count ? lhs.songs.count > rhs.songs.count : lhs.place < rhs.place
        }.prefix(DailyMix.mostGenres)
        genres = biggest.sorted { $0.place < $1.place }.map { MixList(mix: .byGenre($0.name), tracks: $0.songs) }

        var moodsOfGenre: [String: [Mood]] = [:]
        var pools: [Mood: [Track]] = [:]
        for track in playable where !track.genre.isEmpty {
            let found: [Mood]
            if let known = moodsOfGenre[track.genre] {
                found = known
            } else {
                found = OnePodCore.moods(ofGenre: track.genre)
                moodsOfGenre[track.genre] = found
            }
            for mood in found { pools[mood, default: []].append(track) }
        }
        moods = Mood.allCases.compactMap { mood in
            guard let songs = pools[mood], songs.count >= DailyMix.least else { return nil }
            return MixList(mix: .byMood(mood), tracks: songs)
        }
    }
}

// MARK: The playlists 1Pod makes

/// The lists the Playlists page shows that 1Pod makes by itself.
public struct MadePlaylists: Equatable, Sendable {
    /// Every smart playlist's songs. Today's Mix is the one kept for the day.
    public var smart: [SmartPlaylist: [Track]]
    /// The genre mixes, A to Z by genre, and the mood mixes. Mixes with nothing in them are left off.
    public var genreMixes: [MixList]
    public var moodMixes: [MixList]

    public init(smart: [SmartPlaylist: [Track]] = [:], genreMixes: [MixList] = [], moodMixes: [MixList] = []) {
        self.smart = smart
        self.genreMixes = genreMixes
        self.moodMixes = moodMixes
    }

    public func tracks(_ kind: SmartPlaylist) -> [Track] { smart[kind] ?? [] }

    /// A mix's songs, or none when it is not made today.
    public func tracks(_ mix: DailyMix) -> [Track] {
        (genreMixes.first { $0.mix == mix } ?? moodMixes.first { $0.mix == mix })?.tracks ?? []
    }
}

/// Today's Mix and the genre and mood mixes as kept for the day, and the other smart playlists as
/// the history has them now.
///
/// `scope` keeps the lists of one collection apart from another's, so a mix drawn from the demo
/// songs does not stand in for the listener's own.
public func madePlaylists(tracks: [Track], history: PlayHistory, day: Int, scope: String = "", kept: inout DailyMixes) -> MadePlaylists {
    madePlaylists(tracks: tracks, pools: MixPools(tracks), history: history, day: day, scope: scope, kept: &kept)
}

func madePlaylists(tracks: [Track], pools: MixPools, history: PlayHistory, day: Int, scope: String, kept: inout DailyMixes) -> MadePlaylists {
    let playable = pools.playable
    let library = pools.library
    let records = playable.map { history[$0.id.rawValue] ?? PlayRecord() }
    var smart: [SmartPlaylist: [Track]] = [:]
    for kind in SmartPlaylist.allCases where kind != .todaysMix {
        smart[kind] = smartPlaylist(kind, playable: playable, records: records, day: day)
    }
    smart[.todaysMix] = kept.list(keptKey(SmartPlaylist.todaysMix.rawValue, scope: scope), day: day, library: library) {
        weightedDraw(playable, history: history, day: day, limit: SmartPlaylist.todaysMix.cap)
    }
    var genreMixes: [MixList] = []
    var moodMixes: [MixList] = []
    for pool in pools.genres + pools.moods {
        let key = pool.mix.key
        let songs = kept.list(keptKey(key, scope: scope), day: day, library: library) {
            weightedDraw(pool.tracks, history: history, day: day, salt: mixSalt(key), limit: DailyMix.length)
        }
        guard !songs.isEmpty else { continue }
        if case .byGenre = pool.mix {
            genreMixes.append(MixList(mix: pool.mix, tracks: songs))
        } else {
            moodMixes.append(MixList(mix: pool.mix, tracks: songs))
        }
    }
    return MadePlaylists(smart: smart, genreMixes: genreMixes, moodMixes: moodMixes)
}

private func keptKey(_ key: String, scope: String) -> String {
    scope.isEmpty ? key : "\(scope)/\(key)"
}

/// The made playlists, built once and kept while the day, the library and the history stay the
/// same. The Playlists page is drawn again at every turn of the wheel, and building them sorts
/// and draws from the whole library. The songs each mix is drawn from are kept apart, while the
/// library stays the same, so a play builds only what the history changes. Comparing lists and
/// histories that share their storage costs nothing, so the app's own are recognised at once.
public final class MadePlaylistsCache: @unchecked Sendable {
    private let lock = NSLock()
    private var pools: (tracks: [Track], value: MixPools)?
    private var built: (tracks: [Track], history: PlayHistory, copies: [TrackID: TrackID], day: Int, scope: String, value: MadePlaylists)?

    public init() {}

    /// `copies` is `SongCopies.listedAs` for the list the tracks were made from: what was played
    /// and rated on a copy the menus leave out counts for the copy in `tracks`. The history is kept
    /// as it is given, so a play on a copy makes the lists again.
    public func playlists(tracks: [Track], history: PlayHistory, copies: [TrackID: TrackID] = [:], day: Int, scope: String = "", kept: inout DailyMixes) -> MadePlaylists {
        lock.lock()
        defer { lock.unlock() }
        if let built, built.day == day, built.scope == scope, built.tracks == tracks, built.history == history, built.copies == copies {
            return built.value
        }
        let pools: MixPools
        if let known = self.pools, known.tracks == tracks {
            pools = known.value
        } else {
            pools = MixPools(tracks)
            self.pools = (tracks, pools)
        }
        let counted = copies.isEmpty ? history : countingCopies(history, listedAs: copies)
        let value = madePlaylists(tracks: tracks, pools: pools, history: counted, day: day, scope: scope, kept: &kept)
        built = (tracks, history, copies, day, scope, value)
        return value
    }
}

// MARK: The Playlists page

/// A row of the Playlists page. The app turns each into a line and the page it opens.
public enum PlaylistsRow: Equatable, Sendable {
    case onTheGo
    /// The listener's playlist at this place in their list.
    case own(Int)
    case smart(SmartPlaylist)
    case genreMixes
    case moodMixes
    /// The phone library's playlist at this place in its list.
    case media(Int)
}

/// The Playlists page, top to bottom: On-The-Go, the listener's own playlists, Today's Mix, Genre
/// Mixes, Mood Mixes, the other smart playlists, then the phone library's playlists. Smart
/// playlists and mixes with nothing in them are left off.
public func playlistsRows(own: Int, made: MadePlaylists, media: Int) -> [PlaylistsRow] {
    var rows: [PlaylistsRow] = [.onTheGo]
    rows += (0..<max(0, own)).map { .own($0) }
    if !made.tracks(.todaysMix).isEmpty { rows.append(.smart(.todaysMix)) }
    if !made.genreMixes.isEmpty { rows.append(.genreMixes) }
    if !made.moodMixes.isEmpty { rows.append(.moodMixes) }
    for kind in SmartPlaylist.allCases where kind != .todaysMix && !made.tracks(kind).isEmpty {
        rows.append(.smart(kind))
    }
    rows += (0..<max(0, media)).map { .media($0) }
    return rows
}
