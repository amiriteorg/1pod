import Foundation

// Settings › Storage: what takes up the phone, the largest first, and what could go.

public enum StoragePart: String, Codable, Equatable, Hashable, Sendable, CaseIterable {
    case music
    case books
    case podcasts

    public var title: String {
        switch self {
        case .music: return "Music"
        case .books: return "Audiobooks"
        case .podcasts: return "Podcasts"
        }
    }
}

/// Something that can be taken off the phone in one go: an album, a book or a show's episodes.
public struct StorageShare: Equatable, Sendable {
    public var title: String
    public var tracks: [Track]
    public var bytes: Int64

    public init(title: String, tracks: [Track]) {
        self.title = title
        self.tracks = tracks
        bytes = storedBytes(tracks)
    }
}

public func storedBytes(_ tracks: [Track]) -> Int64 {
    tracks.reduce(0) { sum, track in
        let (next, over) = sum.addingReportingOverflow(max(0, track.byteLength))
        return over ? .max : next
    }
}

/// The app's own files of one part, grouped as they are listed, the largest first. Songs of the
/// phone's own library are not the app's to remove. `show` is the show an episode is from.
public func storageShares(_ part: StoragePart, tracks: [Track], show: (Track) -> PodcastRef?) -> [StorageShare] {
    let own = tracks.filter { $0.collection == .owned && !$0.id.isFromMediaLibrary }
    let shares: [StorageShare]
    switch part {
    case .music:
        shares = groupAlbums(own.filter { !$0.isAudiobook && show($0) == nil }).map { StorageShare(title: $0.title, tracks: $0.tracks) }
    case .books:
        shares = groupAudiobooks(own.filter { $0.isAudiobook && show($0) == nil }).map { StorageShare(title: $0.title, tracks: $0.tracks) }
    case .podcasts:
        // By its feed: two shows can have one name.
        var order: [PodcastRef] = []
        var byShow: [String: [Track]] = [:]
        for track in own {
            guard let show = show(track) else { continue }
            if byShow[show.feed] == nil { order.append(show) }
            byShow[show.feed, default: []].append(track)
        }
        shares = order.map { StorageShare(title: $0.title, tracks: byShow[$0.feed] ?? []) }
    }
    return shares.enumerated().sorted { $0.element.bytes != $1.element.bytes ? $0.element.bytes > $1.element.bytes : $0.offset < $1.offset }.map(\.element)
}

/// The spare copies of songs held more than once. The one the menus list is kept. Two recordings can
/// share their names, so a spare is one of the same size, or one that plays as long: the same song in
/// another format. Without an artist the names say too little for that. `seconds` is how long a song
/// plays, 0 when it is not known.
public func spareCopies(_ tracks: [Track], seconds: (Track) -> TimeInterval) -> [Track] {
    let own = tracks.filter { $0.collection == .owned && !$0.id.isFromMediaLibrary && $0.available && !$0.isAudiobook }
    let copies = SongCopies(own)
    return own.filter { track in
        guard copies.listedAs[track.id] != nil, let listed = copies.copies(of: track).first else { return false }
        if listed.byteLength == track.byteLength { return true }
        guard track.groupingArtist != "Unknown artist" else { return false }
        let (length, other) = (seconds(track), seconds(listed))
        return length > 0 && other > 0 && abs(length - other) <= 2
    }
}

/// "1.2 GB", "340 MB", "12 KB": short, for the end of a row.
public func sizeText(_ bytes: Int64) -> String {
    let units = ["KB", "MB", "GB", "TB"]
    var value = Double(max(0, bytes)) / 1000
    var unit = 0
    while value >= 999.5, unit < units.count - 1 {
        value /= 1000
        unit += 1
    }
    let shown = unit >= 2 && value < 99.95 ? String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), value) : String(Int(value.rounded()))
    return "\(bytes > 0 && shown == "0" ? "1" : shown) \(units[unit])"
}
