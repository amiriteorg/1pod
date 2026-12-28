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
    case forgottenFavorites

    /// How long the list may get. A "latest" or a "most" is a short list. The others are every
    /// track that fits, or the count beside them would stop meaning anything.
    public var cap: Int {
        switch self {
        case .todaysMix: return 25
        case .recentlyAdded, .mostPlayed, .recentlyPlayed, .forgottenFavorites: return 50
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
        case .forgottenFavorites: return "Forgotten Favorites"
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

/// One copy of a song is about to go. What was played and rated on it goes to the copy that stays.
public func handOver(_ history: inout PlayHistory, from gone: TrackID, to kept: TrackID) {
    guard gone != kept, let past = history.removeValue(forKey: gone.rawValue) else { return }
    var record = history[kept.rawValue] ?? PlayRecord()
    let (plays, over) = record.plays.addingReportingOverflow(past.plays)
    record.plays = over ? .max : plays
    record.lastPlayedMillis = max(record.lastPlayedMillis, past.lastPlayedMillis)
    record.rating = max(record.rating, past.rating)
    history[kept.rawValue] = record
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

/// The history as the lists count it: what was played and rated on a copy the music menus leave
/// out counts for the copy they list (`SongCopies.listedAs`). Plays are added, the latest play is
/// kept, and the most stars. The copies' own records stay as they are. When no copy has a record,
/// the history comes back as it was.
public func countingCopies(_ history: PlayHistory, listedAs: [TrackID: TrackID]) -> PlayHistory {
    var counted = history
    for (copy, listed) in listedAs {
        guard let record = history[copy.rawValue] else { continue }
        var into = counted[listed.rawValue] ?? PlayRecord()
        let (plays, over) = into.plays.addingReportingOverflow(record.plays)
        into.plays = over ? Int.max : plays
        into.lastPlayedMillis = max(into.lastPlayedMillis, record.lastPlayedMillis)
        into.rating = max(into.rating, record.rating)
        counted[listed.rawValue] = into
    }
    return counted
}

/// Counts one listen. A track counts once it has been heard to the end or for half its length.
public func recordPlay(_ history: inout PlayHistory, track: TrackID, atMillis: Int64) {
    var record = history[track.rawValue] ?? PlayRecord()
    record.plays += 1
    record.lastPlayedMillis = max(record.lastPlayedMillis, atMillis)
    history[track.rawValue] = record
}

/// The tracks in a smart playlist. `tracks` is in the order it was added, oldest first.
/// `day` is days since 1970, counted from local midnight: see `localDay`. Today's Mix drawn
/// here follows the history, so it changes after a play. The Playlists page shows it as
/// `madePlaylists` keeps it, the same all day and different tomorrow.
public func smartPlaylist(
    _ kind: SmartPlaylist,
    tracks: [Track],
    history: PlayHistory,
    day: Int,
    limit: Int? = nil
) -> [Track] {
    let playable = tracks.filter(\.available)
    if kind == .todaysMix {
        return weightedDraw(playable, history: history, day: day, limit: min(limit ?? kind.cap, 25))
    }
    return smartPlaylist(kind, playable: playable, records: playable.map { history[$0.id.rawValue] ?? PlayRecord() }, day: day, limit: limit)
}

/// A smart playlist from the tracks that can play and each one's record, in the same order. The
/// records are looked up once, so the Playlists page makes every list from one pass over the
/// history. Today's Mix is a draw from the history and is not made here.
func smartPlaylist(_ kind: SmartPlaylist, playable: [Track], records: [PlayRecord], day: Int, limit: Int? = nil) -> [Track] {
    let limit = limit ?? kind.cap
    let result: [Track]
    switch kind {
    case .recentlyAdded:
        result = playable.reversed()
    case .mostPlayed:
        result = playable.indices.filter { records[$0].plays > 0 }.sorted { lhs, rhs in
            let a = records[lhs], b = records[rhs]
            if a.plays != b.plays { return a.plays > b.plays }
            if a.lastPlayedMillis != b.lastPlayedMillis { return a.lastPlayedMillis > b.lastPlayedMillis }
            return lhs < rhs
        }.map { playable[$0] }
    case .recentlyPlayed:
        result = playable.indices.filter { records[$0].lastPlayedMillis > 0 }.sorted { lhs, rhs in
            let a = records[lhs].lastPlayedMillis, b = records[rhs].lastPlayedMillis
            return a != b ? a > b : lhs < rhs
        }.map { playable[$0] }
    case .unplayed:
        result = playable.indices.filter { records[$0].plays == 0 }.map { playable[$0] }
    case .lossless:
        let lossless: Set<AudioFormat> = [.flac, .wav, .aiff, .aif, .alac]
        result = playable.filter { lossless.contains($0.format) }
    case .topRated:
        result = playable.indices.filter { records[$0].rating >= 4 }.sorted { lhs, rhs in
            let a = records[lhs], b = records[rhs]
            if a.rating != b.rating { return a.rating > b.rating }
            if a.plays != b.plays { return a.plays > b.plays }
            return lhs < rhs
        }.map { playable[$0] }
    case .forgottenFavorites:
        // Played three times or more, or given four stars or more, and not heard in the sixty days
        // before today began. Most played first, then more stars, then the one heard longest ago.
        let cutoff = (Double(day) - 60) * 86_400_000
        result = playable.indices.filter {
            let played = records[$0]
            return (played.plays >= 3 || played.rating >= 4) && Double(played.lastPlayedMillis) < cutoff
        }.sorted { lhs, rhs in
            let a = records[lhs], b = records[rhs]
            if a.plays != b.plays { return a.plays > b.plays }
            if a.rating != b.rating { return a.rating > b.rating }
            if a.lastPlayedMillis != b.lastPlayedMillis { return a.lastPlayedMillis < b.lastPlayedMillis }
            return lhs < rhs
        }.map { playable[$0] }
    case .todaysMix:
        return []
    }
    return Array(result.prefix(max(0, limit)))
}

/// A weighted draw that leans toward what has not been heard lately, then spaced so one
/// artist does not play twice in a row where that can be avoided.
///
/// The draw follows the history, so it is a different list after a play. A mix that must hold
/// for the day is drawn once and kept: see `DailyMixes`. `salt` gives each mix a draw of its
/// own on the same day; Today's Mix uses none.
func weightedDraw(_ tracks: [Track], history: PlayHistory, day: Int, salt: UInt64 = 0, limit: Int) -> [Track] {
    guard !tracks.isEmpty, limit > 0 else { return [] }
    // In floating point throughout: a damaged history file can hold any number, and whole-number
    // arithmetic on it would overflow and stop the app.
    let nowMillis = Double(day) * 86_400_000
    var seed = ((UInt64(truncatingIfNeeded: day) &* 0x9E37_79B9_7F4A_7C15) ^ salt) | 1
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
        URLQueryItem(name: "limit", value: "10"),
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
        "legacy", "platinum", "international", "edited", "digital", "flac", "mp3", "aac", "alac", "lossless", "vinyl",
        "web", "hdtracks", "sacd", "hires", "bit", "khz", "kbps", "rip", "import", "japan", "2cd", "3cd",
    ]
    func isEditionNote(_ note: String) -> Bool {
        // A year, a catalogue of bit depths, and the like: "(1985)", "[24-96]", "[320]".
        let parts = SongIndex.words(note)
        if !parts.isEmpty, parts.allSatisfy({ $0.allSatisfy(\.isNumber) }) { return true }
        return parts.contains { word in
            marks.contains { mark in
                if word == mark { return true }
                if mark.count >= 5, word.hasPrefix(mark) { return true }
                // "cd2", "disc1"
                return word.hasPrefix(mark) && word.count > mark.count && word.dropFirst(mark.count).allSatisfy(\.isNumber)
            }
        }
    }
    var title = whole
    // "1985 - Songs From The Big Chair", "(1985) Songs From The Big Chair"
    if let year = title.range(of: #"^([\(\[](19|20)[0-9]{2}[\)\]]\s*[-.]?\s*|(19|20)[0-9]{2}\s*[-.]\s+)"#, options: .regularExpression),
       year.upperBound != title.endIndex {
        title = String(title[year.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
    }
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

/// The artist and album to look a cover up by: the tags, or where a file has none, the folders
/// it is in. Nil when there is no knowing, which is better than asking for the wrong thing.
public func coverNames(_ track: Track) -> (artist: String, album: String)? {
    let unknown = track.groupingArtist.isEmpty || track.groupingArtist == "Unknown artist"
    var folders = track.relativePath.split(separator: "/").dropLast().map(String.init)
    while let last = folders.last, isDiscFolder(last), folders.count > 1 { folders.removeLast() }
    let fromFolder = folders.last ?? ""
    // With no album tag, an album goes by its folder's name. A disc's folder is not the album's.
    let tagged = !track.album.isEmpty && !["Loose files", "Untitled"].contains(track.album) && !isDiscFolder(track.album)
    var album = tagged ? track.album : (isDiscFolder(track.album) ? fromFolder : "")
    guard !album.isEmpty else { return nil }
    guard unknown else { return (track.groupingArtist, album) }

    // "Tears for Fears - The Hurting"
    if album == fromFolder, let dash = album.range(of: " - ") {
        let artist = album[..<dash.lowerBound].trimmingCharacters(in: .whitespaces)
        let rest = album[dash.upperBound...].trimmingCharacters(in: .whitespaces)
        if !artist.isEmpty, !rest.isEmpty, !artist.allSatisfy(\.isNumber) { return (artist, rest) }
    }
    album = plainAlbumTitle(album)
    // "Tears for Fears/The Hurting/01 The Hurting.flac"
    let plain: Set<String> = [
        "music", "my music", "songs", "audio", "flac", "mp3", "aac", "alac", "lossless", "downloads", "download",
        "albums", "artists", "library", "collection", "itunes", "media", "files", "compilations", "various", "various artists",
        "unsorted", "new", "podcasts",
    ]
    if folders.count >= 2 {
        let artist = folders[folders.count - 2]
        if !plain.contains(artist.lowercased()) { return (artist, album) }
    }
    // "01 - Tears for Fears - Mad World.mp3"
    let stem = ((track.relativePath as NSString).lastPathComponent as NSString).deletingPathExtension
    let parts = stem.components(separatedBy: " - ").map { $0.trimmingCharacters(in: .whitespaces) }
        .filter { !$0.isEmpty && !$0.allSatisfy { $0.isNumber || $0 == "." || $0 == "-" } }
    if parts.count >= 2 { return (parts[0], album) }
    return nil
}

/// Songs of one album, which can lend each other a cover. An album is told by its artist and
/// title, and also by its folder and title, so a compilation by many artists holds together.
public struct AlbumMates: Sendable {
    private var groups: [String: [TrackID]] = [:]

    public init(_ tracks: [Track]) {
        for track in tracks {
            for key in Self.keys(track) { groups[key, default: []].append(track.id) }
        }
    }

    private static func keys(_ track: Track) -> [String] {
        let album = SongIndex.words(plainAlbumTitle(track.album)).joined(separator: " ")
        guard !album.isEmpty, !["Loose files", "Untitled"].contains(track.album) else { return [] }
        var keys: [String] = []
        let artist = SongIndex.words(track.groupingArtist).joined(separator: " ")
        if !artist.isEmpty, track.groupingArtist != "Unknown artist" { keys.append("a/" + artist + "/" + album) }
        if track.folder != "Loose files", !track.folder.isEmpty { keys.append("f/" + track.folder.lowercased() + "/" + album) }
        return keys
    }

    /// The other songs of this song's album.
    public func others(of track: Track, limit: Int = 30) -> [TrackID] {
        var seen: Set<TrackID> = [track.id]
        var found: [TrackID] = []
        for key in Self.keys(track) {
            for id in groups[key] ?? [] where found.count < limit && seen.insert(id).inserted { found.append(id) }
        }
        return found
    }
}

/// The searches to try for a cover, the most exact first: the title as it is tagged, then the
/// title without its edition, each with the artist as tagged and then with the first artist
/// named. Then a search among single releases, the title as loose words, which finds an album
/// the database punctuates differently, and the title as a collection by various artists.
/// Nothing but artist and album names is in any of them.
public func coverLookupURLs(artist: String, album: String) -> [URL] {
    var seen: Set<URL> = []
    var urls: [URL] = []
    func add(_ url: URL?) {
        if let url, seen.insert(url).inserted { urls.append(url) }
    }
    let plain = plainAlbumTitle(album)
    let lead = leadArtist(artist)
    for title in [album, plain] {
        for by in [artist, lead] {
            add(coverLookupURL(artist: by, album: title))
        }
    }
    let name = lead.trimmingCharacters(in: .whitespacesAndNewlines)
    if !plain.isEmpty, !name.isEmpty {
        add(musicBrainz("release", query: "release:" + quoted(plain) + " AND artist:" + quoted(name)))
    }
    add(looseCoverLookupURL(artist: lead, album: plain))
    if SongIndex.words(plain).count >= 2 { add(coverLookupURL(artist: "Various Artists", album: plain)) }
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

/// The addresses to try for a release group's front cover, the best size first. The archive makes
/// its smaller sizes later, so a cover can be there in full and not yet at the size asked for.
public func coverImageURLs(releaseGroup id: String) -> [URL] {
    guard let first = coverImageURL(releaseGroup: id) else { return [] }
    let base = first.deletingLastPathComponent()
    return [first] + ["front", "front-1200", "front-250"].map { base.appendingPathComponent($0) }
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

/// Tells whether a title and a credit are the album and the artist that are wanted.
private struct CoverMatcher {
    enum Likeness { case same, near, other }
    let wanted: [String]
    let by: [String]

    init(artist: String, album: String) {
        wanted = Self.words(plainAlbumTitle(album))
        by = Self.words(leadArtist(artist))
    }

    private static func words(_ text: String) -> [String] {
        let small: Set<String> = ["the", "a", "an", "and"]
        let all = SongIndex.words(text)
        let kept = all.filter { !small.contains($0) }
        return kept.isEmpty ? all : kept
    }

    private static func same(_ a: String, _ b: String) -> Bool { a == b || (a.count >= 5 && SongIndex.oneEditApart(a, b)) }
    private static func inside(_ few: [String], _ many: [String]) -> Bool { few.allSatisfy { one in many.contains { same(one, $0) } } }

    func title(_ text: String) -> Likeness? {
        let title = Self.words(plainAlbumTitle(text))
        guard !title.isEmpty else { return nil }
        if title.count == wanted.count, zip(title, wanted).allSatisfy({ Self.same($0, $1) }) { return .same }
        // Numbers are often left out of one of the two: "Greatest Hits 82-92", "Vol. 2".
        let extra = title.count - wanted.count
        let near = wanted.count >= 2 && title.count >= 2
            && ((Self.inside(wanted, title) && extra <= 2) || (Self.inside(title, wanted) && extra >= -2 && title.count >= 3))
        return near ? .near : .other
    }

    func isBy(_ name: String) -> Bool {
        let credit = Self.words(name)
        if credit.isEmpty || by.isEmpty { return false }
        let joined = credit.joined(), asked = by.joined()
        return Self.inside(by, credit) || Self.inside(credit, by) || joined == asked || (asked.count >= 4 && SongIndex.oneEditApart(joined, asked))
    }

    /// Whether a sentence such as "2012 studio album by Alicia Keys" names the artist.
    func isNamed(in sentence: String) -> Bool {
        let said = SongIndex.words(sentence)
        guard !by.isEmpty, !said.isEmpty else { return false }
        return by.allSatisfy { said.contains($0) } || said.joined().contains(by.joined())
    }
}

/// The search that stands in for the database: Wikidata, which is open data, knows the database's
/// id for most albums. Only the words of the artist and the album are in it, so nothing in a name
/// can turn into a search instruction.
public func catalogueSearchURL(artist: String, album: String) -> URL? {
    let title = SongIndex.words(plainAlbumTitle(album))
    let by = SongIndex.words(leadArtist(artist))
    guard !title.isEmpty, !by.isEmpty else { return nil }
    var parts = URLComponents(string: "https://www.wikidata.org/w/api.php")
    parts?.queryItems = [
        URLQueryItem(name: "action", value: "query"),
        URLQueryItem(name: "list", value: "search"),
        // P436 is the property that holds the database's id of an album.
        URLQueryItem(name: "srsearch", value: "haswbstatement:P436 " + (title + by).joined(separator: " ")),
        URLQueryItem(name: "srlimit", value: "8"),
        URLQueryItem(name: "format", value: "json"),
    ]
    return parts?.url
}

/// The entries a catalogue search found. Nothing but entry ids comes out of it.
public func parseCatalogueSearch(_ data: Data) -> [String]? {
    struct Reply: Decodable {
        struct Query: Decodable {
            struct Row: Decodable { var title: String }
            var search: [Row]
        }
        var query: Query
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    return reply.query.search.map(\.title).filter { $0.first == "Q" && $0.count > 1 && $0.dropFirst().allSatisfy { $0.isASCII && $0.isNumber } }
}

public func catalogueEntriesURL(_ ids: [String]) -> URL? {
    guard !ids.isEmpty else { return nil }
    var parts = URLComponents(string: "https://www.wikidata.org/w/api.php")
    parts?.queryItems = [
        URLQueryItem(name: "action", value: "wbgetentities"),
        URLQueryItem(name: "ids", value: ids.prefix(8).joined(separator: "|")),
        URLQueryItem(name: "props", value: "claims|labels|aliases|descriptions"),
        URLQueryItem(name: "languages", value: "en|mul"),
        URLQueryItem(name: "format", value: "json"),
    ]
    return parts?.url
}

/// The release group ids of the entries that are the album asked for, in the order they were
/// found, albums before songs. An entry has to have the title, and its description the artist.
public func rankCatalogueMatches(_ data: Data, order ids: [String], artist: String, album: String) -> [String] {
    struct Text: Decodable { var value: String }
    struct Claim: Decodable {
        struct Snak: Decodable {
            struct Value: Decodable {
                var text: String?
                init(from decoder: Decoder) throws {
                    struct Keyed: Decodable { var value: String }
                    text = (try? Keyed(from: decoder))?.value
                }
            }
            var datavalue: Value?
        }
        var mainsnak: Snak
    }
    struct Claims: Decodable {
        var groups: [Claim]?
        enum CodingKeys: String, CodingKey { case groups = "P436" }
    }
    /// The service sends an empty list where it has no names, and a table where it does.
    struct Table<Value: Decodable>: Decodable {
        var values: [String: Value]
        init(from decoder: Decoder) throws { values = (try? [String: Value](from: decoder)) ?? [:] }
    }
    struct Entry: Decodable {
        var labels: Table<Text>?
        var aliases: Table<[Text]>?
        var descriptions: Table<Text>?
        var claims: Claims?
    }
    struct Reply: Decodable { var entities: [String: Entry] }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return [] }
    let names = CoverMatcher(artist: artist, album: album)
    guard !names.wanted.isEmpty else { return [] }
    var found: [(song: Bool, id: String)] = []
    for id in ids {
        guard let entry = reply.entities[id] else { continue }
        let titles = (entry.labels?.values.values.map(\.value) ?? []) + (entry.aliases?.values.values.flatMap { $0.map(\.value) } ?? [])
        let about = (entry.descriptions?.values.values.map(\.value) ?? []).joined(separator: " ")
        guard titles.contains(where: { names.title($0) == .same }), names.isNamed(in: about) else { continue }
        let words = Set(SongIndex.words(about))
        let song = !words.isDisjoint(with: ["song", "single"]) && words.isDisjoint(with: ["album", "ep", "soundtrack"])
        for claim in entry.claims?.groups ?? [] {
            guard let group = claim.mainsnak.datavalue?.text, coverImageURL(releaseGroup: group) != nil else { continue }
            found.append((song, group))
        }
    }
    var seen: Set<String> = []
    return (found.filter { !$0.song } + found.filter(\.song)).map(\.id).filter { seen.insert($0).inserted }
}

/// The albums in a search reply that are the one asked for, the surest first, as release group
/// ids. A reply is ranked by the database, but what it ranks first can still be another album,
/// and a wrong cover is worse than none. So the title and the artist are compared here too.
public func rankCoverMatches(_ data: Data, artist: String, album: String) -> [String] {
    struct Reply: Decodable {
        struct Credit: Decodable {
            struct Person: Decodable { var name: String? }
            var name: String?
            var artist: Person?
        }
        struct Group: Decodable {
            var id: String
            var kind: String?
            var others: [String]?
            enum CodingKeys: String, CodingKey {
                case id
                case kind = "primary-type"
                case others = "secondary-types"
            }
        }
        struct Match: Decodable {
            var id: String
            var score: Int?
            var title: String?
            var credits: [Credit]?
            var kind: String?
            var others: [String]?
            var group: Group?
            enum CodingKeys: String, CodingKey {
                case id, score, title
                case credits = "artist-credit"
                case kind = "primary-type"
                case others = "secondary-types"
                case group = "release-group"
            }
        }
        var groups: [Match]?
        var releases: [Match]?
        enum CodingKeys: String, CodingKey {
            case groups = "release-groups"
            case releases
        }
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return [] }
    let names = CoverMatcher(artist: artist, album: album)
    guard !names.wanted.isEmpty else { return [] }

    var ranked: [(rank: Int, order: Int, id: String)] = []
    for (order, match) in ((reply.groups ?? []) + (reply.releases ?? [])).enumerated() {
        let score = match.score ?? 0
        guard let title = names.title(match.title ?? "") else { continue }
        let exact = title == .same
        let close = title != .other
        let credits = (match.credits ?? []).flatMap { [$0.name, $0.artist?.name] }.compactMap { $0 }
        let byThem = credits.contains { names.isBy($0) }
        let collection = credits.contains { SongIndex.words($0) == ["various", "artists"] }
        let rank: Int
        if exact, byThem { rank = 0 } else if exact, collection, names.wanted.count >= 2 { rank = 2 }
        // The artist is in another script or under another name, and the database knew them.
        else if exact, score >= 95, !byThem, !names.by.isEmpty, credits.contains(where: { $0.unicodeScalars.contains { $0.value > 0x24F } }) { rank = 2 }
        else if close, byThem, score >= 70 { rank = 1 } else { continue }
        let kind = match.kind ?? match.group?.kind
        let others = match.others ?? match.group?.others ?? []
        let lesser = (kind == "Album" ? 0 : kind == "EP" ? 1 : 2) + (others.isEmpty ? 0 : 1)
        ranked.append((rank * 10 + lesser, order, match.group?.id ?? match.id))
    }
    var seen: Set<String> = []
    return ranked.sorted { $0.rank != $1.rank ? $0.rank < $1.rank : $0.order < $1.order }
        .map(\.id).filter { seen.insert($0).inserted }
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
