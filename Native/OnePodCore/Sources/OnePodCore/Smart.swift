import Foundation

// MARK: Song index

/// Every track's words, folded once, so a query can be answered while the wheel is still turning.
///
/// A query matches a track when each of its words is found somewhere in the track. Where it is
/// found decides the order: the start of the title first, then a word in the title, the artist,
/// the album, the folder. A word of four letters or more may be one letter off.
public struct SongIndex: Sendable {
    private struct Entry: Sendable {
        var track: Track
        var title: String
        var titleWords: [String]
        var artistWords: [String]
        var albumWords: [String]
        var folderWords: [String]
    }

    private let entries: [Entry]

    public init(tracks: [Track]) {
        entries = tracks.filter(\.available).map { track in
            Entry(
                track: track,
                title: Self.words(track.title).joined(separator: " "),
                titleWords: Self.words(track.title),
                artistWords: Self.words(track.artist) + Self.words(track.albumArtist),
                albumWords: Self.words(track.album),
                folderWords: Self.words(track.folder)
            )
        }
    }

    public var count: Int { entries.count }

    public func search(_ query: String, limit: Int = 60) -> [Track] {
        let wanted = Self.words(query)
        guard !wanted.isEmpty else { return [] }
        let whole = wanted.joined(separator: " ")
        var scored: [(score: Int, order: Int, track: Track)] = []
        for (order, entry) in entries.enumerated() {
            var total = entry.title.hasPrefix(whole) ? 60 : 0
            var missed = false
            for word in wanted {
                let score = Self.score(word, in: entry)
                if score == 0 {
                    missed = true
                    break
                }
                total += score
            }
            if !missed { scored.append((total, order, entry.track)) }
        }
        scored.sort { $0.score != $1.score ? $0.score > $1.score : $0.order < $1.order }
        return scored.prefix(max(0, limit)).map(\.track)
    }

    private static func score(_ word: String, in entry: Entry) -> Int {
        var best = 0
        best = max(best, match(word, entry.titleWords, prefix: 80, inside: 50, near: 24))
        best = max(best, match(word, entry.artistWords, prefix: 60, inside: 35, near: 20))
        best = max(best, match(word, entry.albumWords, prefix: 45, inside: 25, near: 16))
        best = max(best, match(word, entry.folderWords, prefix: 15, inside: 10, near: 0))
        return best
    }

    private static func match(_ word: String, _ words: [String], prefix: Int, inside: Int, near: Int) -> Int {
        var best = 0
        for candidate in words {
            if candidate.hasPrefix(word) {
                return candidate.count == word.count ? prefix + 10 : prefix
            }
            if candidate.contains(word) {
                best = max(best, inside)
            } else if near > 0, word.count >= 4, oneEditApart(word, String(candidate.prefix(word.count + 1))) {
                best = max(best, near)
            }
        }
        return best
    }

    /// Lowercased, accents removed, split on anything that is not a letter or a digit.
    static func words(_ text: String) -> [String] {
        let folded = text.folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: nil)
        return folded.split { !($0.isLetter || $0.isNumber) }.map(String.init)
    }

    /// True when one insertion, deletion or substitution turns `a` into `b`.
    static func oneEditApart(_ a: String, _ b: String) -> Bool {
        let x = Array(a), y = Array(b)
        if abs(x.count - y.count) > 1 { return false }
        var i = 0, j = 0, edits = 0
        while i < x.count, j < y.count {
            if x[i] == y[j] {
                i += 1
                j += 1
                continue
            }
            edits += 1
            if edits > 1 { return false }
            if x.count > y.count { i += 1 } else if x.count < y.count { j += 1 } else {
                i += 1
                j += 1
            }
        }
        return edits + (x.count - i) + (y.count - j) <= 1
    }
}

// MARK: Smart playlists

public enum SmartPlaylist: String, Codable, Equatable, Sendable, CaseIterable {
    case todaysMix
    case recentlyAdded
    case mostPlayed
    case recentlyPlayed
    case unplayed
    case lossless
    case topRated

    /// How long the list may get. A "latest" or a "most" is a short list. The others are every
    /// track that fits, or the count beside them would stop meaning anything.
    public var cap: Int {
        switch self {
        case .todaysMix: return 25
        case .recentlyAdded, .mostPlayed, .recentlyPlayed: return 50
        case .unplayed, .lossless, .topRated: return .max
        }
    }

    public var title: String {
        switch self {
        case .todaysMix: return "Today's Mix"
        case .recentlyAdded: return "Recently Added"
        case .mostPlayed: return "Most Played"
        case .recentlyPlayed: return "Recently Played"
        case .unplayed: return "Unplayed"
        case .lossless: return "Lossless"
        case .topRated: return "Top Rated"
        }
    }
}

public struct PlayRecord: Equatable, Codable, Sendable {
    public var plays: Int
    public var lastPlayedMillis: Int64
    /// Stars, 0 to 5. Zero is unrated.
    public var rating: Int

    public init(plays: Int = 0, lastPlayedMillis: Int64 = 0, rating: Int = 0) {
        self.plays = plays
        self.lastPlayedMillis = lastPlayedMillis
        self.rating = rating
    }

    private enum CodingKeys: String, CodingKey {
        case plays, lastPlayedMillis, rating
    }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        plays = try box.decodeIfPresent(Int.self, forKey: .plays) ?? 0
        lastPlayedMillis = try box.decodeIfPresent(Int64.self, forKey: .lastPlayedMillis) ?? 0
        rating = min(5, max(0, try box.decodeIfPresent(Int.self, forKey: .rating) ?? 0))
    }
}

/// Sets a track's stars, clamped to 0 through 5. Returns what was stored.
@discardableResult
public func setRating(_ history: inout PlayHistory, track: TrackID, stars: Int) -> Int {
    let clamped = min(5, max(0, stars))
    var record = history[track.rawValue] ?? PlayRecord()
    record.rating = clamped
    history[track.rawValue] = record
    return clamped
}

/// Listening history, keyed by track id.
public typealias PlayHistory = [String: PlayRecord]

/// Counts one listen. A track counts once it has been heard to the end or for half its length.
public func recordPlay(_ history: inout PlayHistory, track: TrackID, atMillis: Int64) {
    var record = history[track.rawValue] ?? PlayRecord()
    record.plays += 1
    record.lastPlayedMillis = max(record.lastPlayedMillis, atMillis)
    history[track.rawValue] = record
}

/// The tracks in a smart playlist. `tracks` is in the order it was added, oldest first.
/// `day` is days since 1970. Today's Mix is the same all day and different tomorrow.
public func smartPlaylist(
    _ kind: SmartPlaylist,
    tracks: [Track],
    history: PlayHistory,
    day: Int,
    limit: Int? = nil
) -> [Track] {
    let limit = limit ?? kind.cap
    let playable = tracks.filter(\.available)
    func record(_ track: Track) -> PlayRecord { history[track.id.rawValue] ?? PlayRecord() }
    let result: [Track]
    switch kind {
    case .recentlyAdded:
        result = playable.reversed()
    case .mostPlayed:
        result = playable.enumerated().filter { record($0.element).plays > 0 }.sorted { lhs, rhs in
            let a = record(lhs.element), b = record(rhs.element)
            if a.plays != b.plays { return a.plays > b.plays }
            if a.lastPlayedMillis != b.lastPlayedMillis { return a.lastPlayedMillis > b.lastPlayedMillis }
            return lhs.offset < rhs.offset
        }.map(\.element)
    case .recentlyPlayed:
        result = playable.enumerated().filter { record($0.element).lastPlayedMillis > 0 }.sorted { lhs, rhs in
            let a = record(lhs.element).lastPlayedMillis, b = record(rhs.element).lastPlayedMillis
            return a != b ? a > b : lhs.offset < rhs.offset
        }.map(\.element)
    case .unplayed:
        result = playable.filter { record($0).plays == 0 }
    case .lossless:
        let lossless: Set<AudioFormat> = [.flac, .wav, .aiff, .aif, .alac]
        result = playable.filter { lossless.contains($0.format) }
    case .topRated:
        result = playable.enumerated().filter { record($0.element).rating >= 4 }.sorted { lhs, rhs in
            let a = record(lhs.element), b = record(rhs.element)
            if a.rating != b.rating { return a.rating > b.rating }
            if a.plays != b.plays { return a.plays > b.plays }
            return lhs.offset < rhs.offset
        }.map(\.element)
    case .todaysMix:
        return todaysMix(playable, history: history, day: day, limit: min(limit, 25))
    }
    return Array(result.prefix(max(0, limit)))
}

/// A weighted draw that leans toward what has not been heard lately, then spaced so one
/// artist does not play twice in a row where that can be avoided.
private func todaysMix(_ tracks: [Track], history: PlayHistory, day: Int, limit: Int) -> [Track] {
    guard !tracks.isEmpty, limit > 0 else { return [] }
    // In floating point throughout: a damaged history file can hold any number, and whole-number
    // arithmetic on it would overflow and stop the app.
    let nowMillis = Double(day) * 86_400_000
    var seed = UInt64(truncatingIfNeeded: day) &* 0x9E37_79B9_7F4A_7C15 | 1
    func next() -> Double {
        seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
        return (Double(seed >> 11) + 1) / Double(1 << 53)
    }
    let keyed = tracks.enumerated().map { offset, track -> (key: Double, offset: Int, track: Track) in
        let last = history[track.id.rawValue]?.lastPlayedMillis ?? 0
        let idle = last == 0 ? 30.0 : min(30, max(0, (nowMillis - Double(last)) / 86_400_000))
        let weight = 1 + idle
        return (pow(next(), 1 / weight), offset, track)
    }
    var pool = keyed.sorted { $0.key != $1.key ? $0.key > $1.key : $0.offset < $1.offset }.prefix(limit).map(\.track)
    var mix: [Track] = []
    while !pool.isEmpty {
        let previous = mix.last?.groupingArtist
        let pick = pool.firstIndex { $0.groupingArtist != previous } ?? 0
        mix.append(pool.remove(at: pick))
    }
    return mix
}

// MARK: Cover and artist lookup

/// What the open music database says about an artist.
public struct ArtistInfo: Equatable, Codable, Sendable {
    public var name: String
    public var kind: String
    public var area: String
    public var began: String
    public var ended: String
    public var note: String
    public var tags: [String]

    public init(name: String, kind: String, area: String, began: String, ended: String, note: String, tags: [String]) {
        self.name = name
        self.kind = kind
        self.area = area
        self.began = began
        self.ended = ended
        self.note = note
        self.tags = tags
    }
}

private func musicBrainz(_ path: String, query: String) -> URL? {
    var parts = URLComponents(string: "https://musicbrainz.org/ws/2/" + path)
    parts?.queryItems = [
        URLQueryItem(name: "query", value: query),
        URLQueryItem(name: "fmt", value: "json"),
        URLQueryItem(name: "limit", value: "5"),
    ]
    return parts?.url
}

private func quoted(_ text: String) -> String {
    "\"" + text.replacingOccurrences(of: "\\", with: " ").replacingOccurrences(of: "\"", with: " ") + "\""
}

/// The artist's name is the only thing sent.
public func artistLookupURL(name: String) -> URL? {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    return musicBrainz("artist", query: "artist:" + quoted(trimmed))
}

/// The artist and album names are the only things sent.
public func coverLookupURL(artist: String, album: String) -> URL? {
    let title = album.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !title.isEmpty else { return nil }
    let by = artist.trimmingCharacters(in: .whitespacesAndNewlines)
    let query = "releasegroup:" + quoted(title) + (by.isEmpty ? "" : " AND artist:" + quoted(by))
    return musicBrainz("release-group", query: query)
}

/// An album title without what an edition adds to it: "(Deluxe Edition)", "[2014 Remaster]",
/// " - Single", "(Disc 2)". The database files every edition under the plain title.
public func plainAlbumTitle(_ album: String) -> String {
    let whole = album.trimmingCharacters(in: .whitespacesAndNewlines)
    let marks = [
        "deluxe", "remaster", "edition", "version", "expanded", "anniversary", "bonus", "reissue", "special",
        "collector", "explicit", "clean", "disc", "disk", "cd", "mono", "stereo", "single", "ep", "limited",
        "legacy", "platinum", "international", "edited", "digital",
    ]
    func isEditionNote(_ note: String) -> Bool {
        SongIndex.words(note).contains { word in
            marks.contains { mark in
                if word == mark { return true }
                if mark.count >= 5, word.hasPrefix(mark) { return true }
                // "cd2", "disc1"
                return word.hasPrefix(mark) && word.count > mark.count && word.dropFirst(mark.count).allSatisfy(\.isNumber)
            }
        }
    }
    var title = whole
    var changed = true
    while changed {
        changed = false
        if let last = title.last, last == ")" || last == "]",
           let open = title.lastIndex(of: last == ")" ? "(" : "["), open != title.startIndex {
            let note = String(title[title.index(after: open)..<title.index(before: title.endIndex)])
            if isEditionNote(note) {
                title = String(title[..<open]).trimmingCharacters(in: .whitespacesAndNewlines)
                changed = true
                continue
            }
        }
        if let dash = title.range(of: " - ", options: .backwards), dash.lowerBound != title.startIndex {
            let note = String(title[dash.upperBound...])
            if isEditionNote(note), SongIndex.words(note).count <= 4 {
                title = String(title[..<dash.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
                changed = true
            }
        }
    }
    return title.isEmpty ? whole : title
}

/// The first artist named. A track credited to "Alicia Keys feat. Jay-Z" belongs to an Alicia Keys album.
public func leadArtist(_ artist: String) -> String {
    let name = artist.trimmingCharacters(in: .whitespacesAndNewlines)
    var cut = name.endIndex
    for mark in [" feat. ", " feat ", " ft. ", " ft ", " featuring ", " (feat", " [feat", " (with ", ";", " / "] {
        if let found = name.range(of: mark, options: .caseInsensitive), found.lowerBound < cut { cut = found.lowerBound }
    }
    let lead = name[..<cut].trimmingCharacters(in: .whitespacesAndNewlines)
    return lead.isEmpty ? name : lead
}

/// The searches to try for a cover, the most exact first: the title as it is tagged, then the
/// title without its edition, each with the artist as tagged and then with the first artist named.
/// Last comes the title as loose words, which finds an album the database punctuates differently.
/// Nothing but artist and album names is in any of them.
public func coverLookupURLs(artist: String, album: String) -> [URL] {
    var seen: Set<URL> = []
    var urls: [URL] = []
    func add(_ url: URL?) {
        if let url, seen.insert(url).inserted { urls.append(url) }
    }
    for title in [album, plainAlbumTitle(album)] {
        for by in [artist, leadArtist(artist)] {
            add(coverLookupURL(artist: by, album: title))
        }
    }
    add(looseCoverLookupURL(artist: leadArtist(artist), album: plainAlbumTitle(album)))
    return urls
}

/// Every word of the title, in any order and with any punctuation between them. A span of
/// years such as "82-92" is left out: the database writes it with a different dash and files
/// it as one word. One word alone is too little to go on, so that is not asked.
private func looseCoverLookupURL(artist: String, album: String) -> URL? {
    var title = album
    while let span = title.range(of: #"[0-9]+\s*[-\u{2013}\u{2014}]\s*[0-9]+"#, options: .regularExpression) {
        title.replaceSubrange(span, with: " ")
    }
    let words = SongIndex.words(title)
    let by = artist.trimmingCharacters(in: .whitespacesAndNewlines)
    guard words.count >= 2, !by.isEmpty else { return nil }
    return musicBrainz("release-group", query: "releasegroup:(" + words.joined(separator: " AND ") + ") AND artist:" + quoted(by))
}

public func coverImageURL(releaseGroup id: String) -> URL? {
    guard !id.isEmpty, id.allSatisfy({ $0.isHexDigit || $0 == "-" }) else { return nil }
    return URL(string: "https://coverartarchive.org/release-group/\(id)/front-500")
}

/// A stable file name for a fetched cover.
public func coverCacheKey(artist: String, album: String) -> String {
    let text = SongIndex.words(artist).joined(separator: " ") + "\u{1F}" + SongIndex.words(album).joined(separator: " ")
    var hash: UInt64 = 0xCBF2_9CE4_8422_2325
    for byte in text.utf8 {
        hash ^= UInt64(byte)
        hash = hash &* 0x0000_0100_0000_01B3
    }
    return String(hash, radix: 16)
}

/// Only a confident match is used. A wrong cover is worse than the fallback sleeve.
private let confidentScore = 90

public func parseReleaseGroupID(_ data: Data) -> String? {
    struct Reply: Decodable {
        struct Group: Decodable {
            var id: String
            var score: Int?
        }
        var groups: [Group]
        enum CodingKeys: String, CodingKey { case groups = "release-groups" }
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    return reply.groups.first { ($0.score ?? 0) >= confidentScore }?.id
}

/// Every confident match, albums before singles and the rest, in the order the database ranked
/// them. The first has no picture in the archive often enough that the others are worth asking for.
public func parseReleaseGroupIDs(_ data: Data) -> [String] {
    struct Reply: Decodable {
        struct Group: Decodable {
            var id: String
            var score: Int?
            var kind: String?
            enum CodingKeys: String, CodingKey {
                case id, score
                case kind = "primary-type"
            }
        }
        var groups: [Group]
        enum CodingKeys: String, CodingKey { case groups = "release-groups" }
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return [] }
    let sure = reply.groups.filter { ($0.score ?? 0) >= confidentScore }
    return (sure.filter { $0.kind == "Album" } + sure.filter { $0.kind != "Album" }).map(\.id)
}

public func parseArtistInfo(_ data: Data) -> ArtistInfo? {
    struct Reply: Decodable {
        struct Span: Decodable {
            var begin: String?
            var end: String?
        }
        struct Named: Decodable {
            var name: String?
        }
        struct Tag: Decodable {
            var name: String
            var count: Int?
        }
        struct Artist: Decodable {
            var name: String
            var score: Int?
            var type: String?
            var area: Named?
            var disambiguation: String?
            var span: Span?
            var tags: [Tag]?
            enum CodingKeys: String, CodingKey {
                case name, score, type, area, disambiguation, tags
                case span = "life-span"
            }
        }
        var artists: [Artist]
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data),
          let artist = reply.artists.first(where: { ($0.score ?? 0) >= confidentScore })
    else { return nil }
    let tags = (artist.tags ?? []).filter { ($0.count ?? 0) > 0 }.sorted { ($0.count ?? 0) > ($1.count ?? 0) }.prefix(4).map(\.name)
    return ArtistInfo(
        name: artist.name,
        kind: artist.type ?? "",
        area: artist.area?.name ?? "",
        began: String((artist.span?.begin ?? "").prefix(4)),
        ended: String((artist.span?.end ?? "").prefix(4)),
        note: artist.disambiguation ?? "",
        tags: Array(tags)
    )
}
