import Foundation

/// How a name sorts: without "The", "A" or "An" in front, ignoring case and accents. Numbers in
/// it sort by their value, so "Track 2" comes before "Track 10".
public func sortName(_ name: String) -> String {
    var folded = name.trimmingCharacters(in: .whitespacesAndNewlines)
        .folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    for article in ["the ", "a ", "an "] where folded.hasPrefix(article) && folded.count > article.count {
        folded = String(folded.dropFirst(article.count))
        break
    }
    // Every run of digits is padded to the same width, so plain comparison puts 2 before 10.
    var key = ""
    var digits = ""
    for character in folded {
        if character.isASCII, character.isNumber {
            digits.append(character)
            continue
        }
        if !digits.isEmpty {
            key += String(repeating: "0", count: max(0, 12 - digits.count)) + digits
            digits = ""
        }
        key.append(character)
    }
    if !digits.isEmpty { key += String(repeating: "0", count: max(0, 12 - digits.count)) + digits }
    return key
}

/// Items in A to Z order by a name. Items with the same name keep the order they came in. The
/// keys are made once, and compared plainly: a locale-aware comparison for every pair took
/// seconds for a library of thousands.
func sortedByName<T>(_ items: [T], _ name: (T) -> String) -> [T] {
    var keyed: [(key: String, place: Int)] = []
    keyed.reserveCapacity(items.count)
    for (place, item) in items.enumerated() { keyed.append((sortName(name(item)), place)) }
    keyed.sort { (lhs: (key: String, place: Int), rhs: (key: String, place: Int)) -> Bool in
        lhs.key == rhs.key ? lhs.place < rhs.place : lhs.key < rhs.key
    }
    return keyed.map { items[$0.place] }
}

/// Album artists that mean "several artists".
private let variousArtists: Set<String> = ["various artists", "various", "va", "verschiedene interpreten", "artistes divers", "varios artistas"]

/// The library as the browsing pages show it, sorted once. Building it sorts every song, so it
/// is kept for as long as the same list of tracks is asked about: the wheel turns many times a
/// second, and each turn draws the page again.
public struct LibraryIndex: Sendable {
    /// Every song, A to Z by title.
    public let songs: [Track]
    /// Every artist once, A to Z.
    public let artists: [String]
    /// Every album, A to Z by title.
    public let albums: [Album]
    /// Albums marked as a compilation, or by several artists.
    public let compilations: [Album]
    /// Every genre once, A to Z. Spellings that differ only in case are one genre.
    public let genres: [String]
    /// Every folder once, A to Z.
    public let folders: [String]

    private let songsByGenre: [String: [Track]]
    private let albumsByGenre: [String: [Album]]
    private let songsByFolder: [String: [Track]]

    public init(_ tracks: [Track]) {
        songs = sortedByName(tracks) { $0.title }
        var seenArtists: Set<String> = []
        artists = sortedByName(tracks.map(\.artist).filter { seenArtists.insert($0).inserted }) { $0 }
        let grouped = groupAlbums(tracks)
        albums = sortedByName(grouped) { $0.title }
        compilations = albums.filter { album in
            variousArtists.contains(album.artist.lowercased()) || album.tracks.contains { $0.compilation }
        }

        var spellings: [String: [String: Int]] = [:]
        var byGenre: [String: [Track]] = [:]
        for track in songs where !track.genre.isEmpty {
            let key = track.genre.lowercased()
            spellings[key, default: [:]][track.genre, default: 0] += 1
            byGenre[key, default: []].append(track)
        }
        // A genre goes by the spelling most of its songs use; on a tie, the one with a capital.
        let names = spellings.values.compactMap { counts in
            counts.max { lhs, rhs in
                lhs.value != rhs.value ? lhs.value < rhs.value : (lhs.key.first?.isUppercase == true ? 1 : 0) < (rhs.key.first?.isUppercase == true ? 1 : 0)
            }?.key
        }
        genres = sortedByName(names) { $0 }
        songsByGenre = byGenre
        var albumsByGenre: [String: [Album]] = [:]
        for album in albums {
            var keys: [String] = []
            for track in album.tracks where !track.genre.isEmpty && !keys.contains(track.genre.lowercased()) {
                keys.append(track.genre.lowercased())
            }
            for key in keys { albumsByGenre[key, default: []].append(album) }
        }
        self.albumsByGenre = albumsByGenre

        var byFolder: [String: [Track]] = [:]
        for track in tracks { byFolder[track.folder, default: []].append(track) }
        // Within a folder, in the order of the files' names, with numbers by their value: 1, 2, 10.
        songsByFolder = byFolder.mapValues { list in sortedByName(list) { $0.relativePath } }
        folders = sortedByName(Array(byFolder.keys)) { $0 }
    }

    public func songs(inGenre genre: String) -> [Track] { songsByGenre[genre.lowercased()] ?? [] }
    public func albums(inGenre genre: String) -> [Album] { albumsByGenre[genre.lowercased()] ?? [] }
    public func songs(inFolder folder: String) -> [Track] { songsByFolder[folder] ?? [] }

    /// The index for a list of tracks, built once and kept while the same list is asked about.
    /// Comparing two arrays that share their storage costs nothing, so the app's own list is
    /// recognised at once.
    public static func of(_ tracks: [Track]) -> LibraryIndex {
        cache.index(for: tracks)
    }

    private static let cache = Cache()

    private final class Cache: @unchecked Sendable {
        private let lock = NSLock()
        private var tracks: [Track]?
        private var built: LibraryIndex?

        func index(for tracks: [Track]) -> LibraryIndex {
            lock.lock()
            defer { lock.unlock() }
            if let built, self.tracks == tracks { return built }
            let index = LibraryIndex(tracks)
            self.tracks = tracks
            built = index
            return index
        }
    }
}

// MARK: Songs held more than once

/// Formats that keep the whole recording. Of two copies of a song, the lossless one is listed.
private let losslessFormats: Set<AudioFormat> = [.flac, .wav, .aiff, .aif, .alac]

/// The music menus without the songs a library holds more than once. A song comes in twice when
/// a folder is added and later the folder above it, when it comes from Nextcloud and is also kept
/// from the music server, or when it is both a file of the app's own and in the iPhone's library.
/// Everything else keeps its place, and so does the copy that is listed. The copies left out are
/// not deleted: they are still in the library, and a playlist, the history or the place to resume
/// that names one still finds it.
public func withoutCopies(_ tracks: [Track]) -> [Track] {
    let hidden = copyPlaces(tracks)
    guard !hidden.isEmpty else { return tracks }
    return tracks.enumerated().compactMap { hidden.contains($0.offset) ? nil : $0.element }
}

/// The songs `withoutCopies` leaves out, in the order they come in.
public func songCopies(_ tracks: [Track]) -> [Track] {
    let hidden = copyPlaces(tracks)
    return tracks.enumerated().compactMap { hidden.contains($0.offset) ? $0.element : nil }
}

/// Where the copies are in a list. Two tracks are one song when their artist (the album artist,
/// where there is one), album, disc, number and title are the same, leaving case aside. A song
/// with no number has to be the same size as well. Of the copies, the one listed is one that can
/// play, then a file of the app's own before one from the iPhone's library, then lossless before
/// lossy, then the one that came first, which in the library is the one added first. Audiobooks
/// are left as they are, as parts of a book can share a title.
private func copyPlaces(_ tracks: [Track]) -> Set<Int> {
    struct Song: Hashable {
        var artist: String
        var album: String
        var title: String
        var disc: Int
        var number: Int
        var size: Int64
    }
    func rank(_ track: Track) -> Int {
        (track.available ? 0 : 4) + (track.id.isFromMediaLibrary ? 2 : 0) + (losslessFormats.contains(track.format) ? 0 : 1)
    }
    var listed: [Song: Int] = [:]
    var hidden: Set<Int> = []
    for (place, track) in tracks.enumerated() where !track.isAudiobook {
        let song = Song(
            artist: track.groupingArtist.lowercased(),
            album: track.album.lowercased(),
            title: track.title.lowercased(),
            disc: track.disc,
            number: track.trackNumber,
            size: track.trackNumber == 0 ? track.byteLength : 0
        )
        guard let held = listed[song] else {
            listed[song] = place
            continue
        }
        if rank(track) < rank(tracks[held]) {
            hidden.insert(held)
            listed[song] = place
        } else {
            hidden.insert(place)
        }
    }
    return hidden
}
