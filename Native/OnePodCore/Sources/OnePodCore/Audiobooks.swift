import Foundation

// Audiobooks: .m4b files (with embedded chapters), multi-file audiobook folders, and
// audiobooks from the iPhone's iTunes / Music library. Kept separate from Music menus,
// with per-book resume bookmarks and adjustable playback speed.

/// Playback speed options for audiobooks.
public enum AudiobookSpeed: String, Codable, Equatable, Sendable, CaseIterable {
    case x1_0
    case x1_25
    case x1_5
    case x1_75
    case x2_0

    public var rate: Float {
        switch self {
        case .x1_0: return 1.0
        case .x1_25: return 1.25
        case .x1_5: return 1.5
        case .x1_75: return 1.75
        case .x2_0: return 2.0
        }
    }

    public var title: String {
        switch self {
        case .x1_0: return "1.0×"
        case .x1_25: return "1.25×"
        case .x1_5: return "1.5×"
        case .x1_75: return "1.75×"
        case .x2_0: return "2.0×"
        }
    }

    public var next: AudiobookSpeed {
        let all = Self.allCases
        let index = all.firstIndex(of: self) ?? 0
        return all[(index + 1) % all.count]
    }
}

/// One chapter marker inside a single-file audiobook such as an `.m4b`.
public struct AudioChapter: Equatable, Codable, Sendable {
    public var title: String
    public var start: TimeInterval
    public var duration: TimeInterval

    public init(title: String, start: TimeInterval, duration: TimeInterval = 0) {
        self.title = title
        self.start = max(0, start)
        self.duration = max(0, duration)
    }
}

/// Stable identifier for one audiobook on the navigation stack and in bookmarks.
public struct BookKey: Hashable, Codable, Sendable {
    public var author: String
    public var title: String

    public init(author: String, title: String) {
        self.author = author
        self.title = title
    }

    /// Stable dictionary key for storing resume bookmarks on disk.
    public var storageKey: String {
        author.lowercased() + "\u{1F}" + title.lowercased()
    }
}

/// One audiobook: either a single `.m4b` file or a multi-part folder of audio chapters.
public struct Audiobook: Equatable, Sendable {
    public var key: BookKey
    public var title: String
    public var author: String
    public var tracks: [Track]

    public init(key: BookKey, title: String, author: String, tracks: [Track]) {
        self.key = key
        self.title = title
        self.author = author
        self.tracks = tracks
    }
}

/// Where the listener stopped in an audiobook, so returning to it picks up at the same spot.
public struct AudiobookBookmark: Equatable, Codable, Sendable {
    public var trackID: TrackID
    public var position: TimeInterval
    public var duration: TimeInterval
    public var updatedAtMillis: Int64
    /// The book was heard to its end, or marked so. Starting it again clears this.
    public var finished: Bool

    public init(trackID: TrackID, position: TimeInterval, duration: TimeInterval, updatedAtMillis: Int64, finished: Bool = false) {
        self.trackID = trackID
        self.position = max(0, position)
        self.duration = max(0, duration)
        self.updatedAtMillis = max(0, updatedAtMillis)
        self.finished = finished
    }

    private enum CodingKeys: String, CodingKey { case trackID, position, duration, updatedAtMillis, finished }

    /// Bookmarks saved before books could be finished have no such mark, and still open.
    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        trackID = try box.decode(TrackID.self, forKey: .trackID)
        position = max(0, try box.decodeIfPresent(TimeInterval.self, forKey: .position) ?? 0)
        duration = max(0, try box.decodeIfPresent(TimeInterval.self, forKey: .duration) ?? 0)
        updatedAtMillis = max(0, try box.decodeIfPresent(Int64.self, forKey: .updatedAtMillis) ?? 0)
        finished = try box.decodeIfPresent(Bool.self, forKey: .finished) ?? false
    }

    /// True when the listener is part way through the book rather than at the very start or end.
    public var isResumable: Bool {
        guard !finished, position >= 3 else { return false }
        if duration > 15, position >= duration - 5 { return false }
        return true
    }
}

public typealias AudiobookBookmarks = [String: AudiobookBookmark]

/// The bookmark for a book playing at a place. A finished book whose last part stays loaded at its
/// end is still finished; one that is playing anywhere else has been started again.
public func bookmarkNoting(_ old: AudiobookBookmark?, track: TrackID, position: TimeInterval, duration: TimeInterval, atMillis: Int64) -> AudiobookBookmark {
    if let old, old.finished, duration > 0, position >= duration - 5 { return old }
    // One that has not moved was heard when it was heard, however late it is noted again.
    if var old, !old.finished, old.trackID == track, abs(old.position - position) < 0.5 {
        if duration > 0 { old.duration = duration }
        return old
    }
    return AudiobookBookmark(trackID: track, position: position, duration: duration, updatedAtMillis: atMillis)
}

/// Where a book goes on: a part, by its place in the book, and the time in it.
public struct BookPlace: Equatable, Sendable {
    public var part: Int
    public var position: TimeInterval

    public init(part: Int, position: TimeInterval) {
        self.part = part
        self.position = position
    }
}

/// Where a book goes on from its bookmark, or nil when it starts from the beginning. Left in the
/// first seconds of a later part, it goes on there; left in the last seconds of a part, at the next.
public func resumePlace(in book: Audiobook, bookmark: AudiobookBookmark?) -> BookPlace? {
    guard let bookmark, !bookmark.finished,
          let part = book.tracks.firstIndex(where: { $0.id == bookmark.trackID }) else { return nil }
    if bookmark.isResumable { return BookPlace(part: part, position: bookmark.position) }
    if bookmark.position < 3 { return part > 0 ? BookPlace(part: part, position: bookmark.position) : nil }
    return book.tracks.indices.contains(part + 1) ? BookPlace(part: part + 1, position: 0) : nil
}

/// The books as the Audiobooks page lists them: those being read first, the one read last on top,
/// then those not begun, then the finished ones, each in the order given.
public func booksByUse(_ books: [Audiobook], bookmarks: AudiobookBookmarks) -> [Audiobook] {
    func going(_ book: Audiobook) -> Int64? {
        guard let mark = bookmarks[book.key.storageKey], resumePlace(in: book, bookmark: mark) != nil else { return nil }
        return mark.updatedAtMillis
    }
    func done(_ book: Audiobook) -> Bool { bookmarks[book.key.storageKey]?.finished == true }
    let begun = books.enumerated().compactMap { place, book in going(book).map { (at: $0, place: place, book: book) } }
        .sorted { $0.at != $1.at ? $0.at > $1.at : $0.place < $1.place }.map(\.book)
    let rest = books.filter { going($0) == nil }
    return begun + rest.filter { !done($0) } + rest.filter(done)
}

/// Groups audiobook tracks into books. Single-file `.m4b` tracks with generic album names
/// use their own title as the book title; multi-file folders stay together under their album
/// or folder name, ordered by disc, track number, and path.
public func groupAudiobooks(_ tracks: [Track]) -> [Audiobook] {
    var buckets: [BookKey: [Track]] = [:]
    var order: [BookKey] = []

    for track in tracks where track.isAudiobook && track.available {
        let key = audiobookKey(for: track)
        if buckets[key] == nil {
            order.append(key)
            buckets[key] = []
        }
        buckets[key, default: []].append(track)
    }

    let books = order.map { key -> Audiobook in
        let parts = (buckets[key] ?? []).sorted { lhs, rhs in
            if lhs.disc != rhs.disc { return lhs.disc < rhs.disc }
            if lhs.trackNumber != rhs.trackNumber { return lhs.trackNumber < rhs.trackNumber }
            let pathOrder = lhs.relativePath.localizedStandardCompare(rhs.relativePath)
            if pathOrder != .orderedSame { return pathOrder == .orderedAscending }
            return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
        }
        return Audiobook(key: key, title: key.title, author: key.author, tracks: parts)
    }

    return books.sorted { lhs, rhs in
        let titleOrder = lhs.title.localizedStandardCompare(rhs.title)
        if titleOrder != .orderedSame { return titleOrder == .orderedAscending }
        return lhs.author.localizedStandardCompare(rhs.author) == .orderedAscending
    }
}

/// Computes the `BookKey` that identifies which audiobook a track belongs to.
public func audiobookKey(for track: Track) -> BookKey {
    let author = track.groupingArtist.isEmpty ? "Unknown artist" : track.groupingArtist
    let genericAlbums: Set<String> = ["", "Loose files", "Untitled", "Unknown album", "Audiobooks", "iTunes audiobooks"]
    let title: String
    if !genericAlbums.contains(track.album) {
        title = track.album
    } else {
        let parts = track.relativePath.split(separator: "/").map(String.init)
        if parts.count >= 3, parts[0] == "Audiobooks" {
            title = parts[1]
        } else {
            title = track.title.isEmpty ? "Untitled" : track.title
        }
    }
    return BookKey(author: author, title: title)
}

/// Relative path for a file imported through Add audiobook or Add audiobook folder.
/// Ensures it stays under `Audiobooks/` so MP3/M4A/FLAC audiobooks stay separate from Music.
public func audiobookRelativePath(from pickedPath: String) -> String {
    let trimmed = pickedPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    if trimmed.lowercased().hasPrefix("audiobooks/") {
        return "Audiobooks/" + trimmed.dropFirst("audiobooks/".count)
    }
    return "Audiobooks/" + (trimmed.isEmpty ? "Untitled" : trimmed)
}

/// Index of the active chapter at `position`, assuming chapters are sorted by start time.
public func chapterIndex(at position: TimeInterval, in chapters: [AudioChapter]) -> Int? {
    guard !chapters.isEmpty else { return nil }
    var active = 0
    for (index, chapter) in chapters.enumerated() {
        if chapter.start <= position + 0.05 {
            active = index
        } else {
            break
        }
    }
    return active
}

/// Target timestamp for chapter skip (`delta > 0` next chapter, `delta < 0` restart chapter or previous).
/// Returns nil when past the last chapter.
public func chapterSkipTarget(from position: TimeInterval, delta: Int, chapters: [AudioChapter]) -> TimeInterval? {
    guard !chapters.isEmpty, delta != 0, let current = chapterIndex(at: position, in: chapters) else { return nil }
    if delta < 0 {
        // Past 3 seconds into the chapter, Previous restarts the current chapter.
        if position - chapters[current].start > 3 {
            return chapters[current].start
        }
        return chapters[max(0, current - 1)].start
    }
    let next = current + 1
    guard chapters.indices.contains(next) else { return nil }
    return chapters[next].start
}

/// Whether playing on from one place to another went over the start of the next chapter. A jump there
/// is not playing on.
public func playedIntoNextChapter(from: TimeInterval, to: TimeInterval, chapters: [AudioChapter]) -> Bool {
    guard to > from, to - from < 2, let before = chapterIndex(at: from, in: chapters), let after = chapterIndex(at: to, in: chapters) else { return false }
    return after == before + 1
}

/// Short right-hand hint for one audiobook row on the Audiobooks menu.
public func audiobookRowHint(_ book: Audiobook, bookmark: AudiobookBookmark?) -> String {
    if bookmark?.finished == true { return "Finished" }
    if book.tracks.count > 1, let place = resumePlace(in: book, bookmark: bookmark) {
        return "Part \(place.part + 1)/\(book.tracks.count)"
    }
    if book.tracks.count <= 1, let bookmark, bookmark.isResumable {
        if bookmark.duration > 0 {
            let pct = Int(((bookmark.position / bookmark.duration) * 100).rounded())
            if pct > 0 && pct < 100 { return "\(pct)%" }
        }
        return formatBookClock(bookmark.position)
    }
    if book.tracks.count > 1 { return "\(book.tracks.count) parts" }
    return book.tracks.first?.format.label ?? "›"
}

/// Formats `H:MM:SS` for long audiobooks and `M:SS` for shorter ones.
public func formatBookClock(_ seconds: TimeInterval) -> String {
    guard seconds.isFinite, seconds >= 0 else { return "0:00" }
    let total = Int(seconds.rounded(.down))
    let hours = total / 3600
    let minutes = (total % 3600) / 60
    let secs = total % 60
    if hours > 0 {
        return String(format: "%d:%02d:%02d", hours, minutes, secs)
    }
    return String(format: "%d:%02d", minutes, secs)
}
