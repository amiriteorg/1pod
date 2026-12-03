import Foundation

// Owned, downloaded, DRM-free music and audiobooks from the iPhone's iTunes / Music library
// (MPMediaLibrary), plus optional opt-in playback of undownloaded iCloud purchases and Apple
// Music library items through the system Music player. This file holds only pure data shapes,
// filtering, sorting and formatting. The app's `AppleLibrary.swift` is the only place that
// talks to MediaPlayer.

/// A snapshot of one entry from the device's media library.
public struct MediaLibraryItem: Equatable, Sendable {
    public var persistentID: UInt64
    public var title: String?
    public var artist: String?
    public var album: String?
    public var albumArtist: String?
    public var isCompilation: Bool
    public var disc: Int
    public var trackNumber: Int
    public var duration: TimeInterval
    public var assetURL: URL?
    public var isCloudItem: Bool
    public var hasProtectedAsset: Bool
    public var isMusic: Bool
    public var isAudiobook: Bool
    public var dateAddedMillis: Int64
    public var genre: String?

    public init(
        persistentID: UInt64,
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        albumArtist: String? = nil,
        isCompilation: Bool = false,
        disc: Int = 1,
        trackNumber: Int = 0,
        duration: TimeInterval = 0,
        assetURL: URL? = nil,
        isCloudItem: Bool = false,
        hasProtectedAsset: Bool = false,
        isMusic: Bool = true,
        isAudiobook: Bool = false,
        dateAddedMillis: Int64 = 0,
        genre: String? = nil
    ) {
        self.genre = genre
        self.persistentID = persistentID
        self.title = title
        self.artist = artist
        self.album = album
        self.albumArtist = albumArtist
        self.isCompilation = isCompilation
        self.disc = disc
        self.trackNumber = trackNumber
        self.duration = duration
        self.assetURL = assetURL
        self.isCloudItem = isCloudItem
        self.hasProtectedAsset = hasProtectedAsset
        self.isMusic = isMusic
        self.isAudiobook = isAudiobook
        self.dateAddedMillis = dateAddedMillis
    }
}

/// Identifies a playlist from the iPhone's iTunes / Music library on the navigation stack.
public struct MediaLibraryPlaylistRef: Equatable, Hashable, Codable, Sendable {
    public var id: String
    public var title: String

    public init(id: String, title: String) {
        self.id = id
        self.title = title
    }
}

/// Raw playlist metadata and ordered item persistent IDs read from the media library.
public struct MediaLibraryPlaylistInput: Equatable, Sendable {
    public var persistentID: UInt64
    public var name: String?
    public var itemPersistentIDs: [UInt64]

    public init(persistentID: UInt64, name: String?, itemPersistentIDs: [UInt64]) {
        self.persistentID = persistentID
        self.name = name
        self.itemPersistentIDs = itemPersistentIDs
    }
}

/// A playlist whose entries have been filtered to playable songs in the scan.
public struct MediaLibraryPlaylist: Equatable, Sendable {
    public var ref: MediaLibraryPlaylistRef
    public var trackIDs: [TrackID]

    public init(ref: MediaLibraryPlaylistRef, trackIDs: [TrackID]) {
        self.ref = ref
        self.trackIDs = trackIDs
    }
}

/// Result of scanning the iPhone's iTunes / Music library.
public struct MediaLibraryScan: Equatable, Sendable {
    public var tracks: [Track]
    public var audiobooks: [Track]
    public var urls: [TrackID: URL]
    public var durations: [TrackID: TimeInterval]
    public var playlists: [MediaLibraryPlaylist]
    /// Number of included tracks that play via the system Music player (cloud or DRM).
    public var cloudIncluded: Int
    /// Number of undownloaded cloud items in the library (whether included or skipped).
    public var undownloadedCount: Int
    public var skippedCloud: Int
    public var skippedProtected: Int
    public var skippedUnavailable: Int

    public init(
        tracks: [Track] = [],
        audiobooks: [Track] = [],
        urls: [TrackID: URL] = [:],
        durations: [TrackID: TimeInterval] = [:],
        playlists: [MediaLibraryPlaylist] = [],
        cloudIncluded: Int = 0,
        undownloadedCount: Int = 0,
        skippedCloud: Int = 0,
        skippedProtected: Int = 0,
        skippedUnavailable: Int = 0
    ) {
        self.tracks = tracks
        self.audiobooks = audiobooks
        self.urls = urls
        self.durations = durations
        self.playlists = playlists
        self.cloudIncluded = cloudIncluded
        self.undownloadedCount = undownloadedCount
        self.skippedCloud = skippedCloud
        self.skippedProtected = skippedProtected
        self.skippedUnavailable = skippedUnavailable
    }

    public static let empty = MediaLibraryScan()

    public var skippedTotal: Int {
        skippedCloud + skippedProtected + skippedUnavailable
    }
}

/// Stable track identifier for an item in the iPhone's iTunes / Music library.
public func mediaLibraryTrackID(
    persistentID: UInt64,
    cloud: Bool = false,
    audiobook: Bool = false
) -> TrackID? {
    guard persistentID != 0 else { return nil }
    let prefix: String
    switch (cloud, audiobook) {
    case (false, false): prefix = "itunes-"
    case (false, true): prefix = "itunes-book-"
    case (true, false): prefix = "apple-"
    case (true, true): prefix = "apple-book-"
    }
    return TrackID(rawValue: prefix + String(persistentID, radix: 16))
}

/// Extracts the media library persistent ID from any `itunes-` or `apple-` track identifier.
public func mediaLibraryPersistentID(for id: TrackID) -> UInt64? {
    for prefix in ["itunes-book-", "apple-book-", "itunes-", "apple-"] {
        if id.rawValue.hasPrefix(prefix) {
            return UInt64(id.rawValue.dropFirst(prefix.count), radix: 16)
        }
    }
    return nil
}

/// Internal playback URL representing a cloud or DRM media item played through `MPMusicPlayerController`.
public func appleMusicURL(persistentID: UInt64) -> URL? {
    guard persistentID != 0 else { return nil }
    return URL(string: "apple-music://item/" + String(persistentID, radix: 16))
}

/// Extracts the persistent ID from an `apple-music://item/<hex>` URL.
public func appleMusicPersistentID(from url: URL) -> UInt64? {
    guard url.scheme?.lowercased() == "apple-music",
          url.host?.lowercased() == "item"
    else { return nil }
    let hex = url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    guard !hex.isEmpty else { return nil }
    return UInt64(hex, radix: 16)
}

/// Whether a media library asset address refers to local audio on this iPhone, never the network.
public func mediaLibraryURLIsPlayable(_ url: URL?) -> Bool {
    guard let url else { return false }
    return url.isFileURL || url.scheme?.lowercased() == "ipod-library"
}

/// Infers the audio format label from a local `ipod-library://` or file URL.
public func mediaLibraryFormat(assetURL: URL, audiobook: Bool = false) -> AudioFormat {
    if let parsed = AudioFormat.from(extension: assetURL.pathExtension) { return parsed }
    return audiobook ? .m4b : .m4a
}

/// Converts one media library item into a 1Pod track.
/// - When `allowCloud` is false, only downloaded, DRM-free local assets (`ipod-library://` / file) are accepted.
/// - When `allowCloud` is true, undownloaded iCloud purchases and DRM/Apple Music items are also accepted
///   under an `apple-` track ID for playback through the system Music player.
public func mediaLibraryTrack(
    from item: MediaLibraryItem,
    allowCloud: Bool = false
) -> (track: Track, url: URL, usesAppleMusicPlayer: Bool)? {
    guard item.isMusic || item.isAudiobook, item.persistentID != 0 else { return nil }
    let audiobook = item.isAudiobook && !item.isMusic

    let localPlayable = !item.isCloudItem && !item.hasProtectedAsset && mediaLibraryURLIsPlayable(item.assetURL)
    let url: URL
    let usesApplePlayer: Bool
    if localPlayable, let local = item.assetURL {
        url = local
        usesApplePlayer = false
    } else if allowCloud, item.isCloudItem || item.hasProtectedAsset, let cloudURL = appleMusicURL(persistentID: item.persistentID) {
        url = cloudURL
        usesApplePlayer = true
    } else {
        return nil
    }

    guard let id = mediaLibraryTrackID(persistentID: item.persistentID, cloud: usesApplePlayer, audiobook: audiobook) else {
        return nil
    }

    let title = trimmedText(item.title) ?? "Untitled"
    let rawArtist = trimmedText(item.artist)
    let rawAlbumArtist = trimmedText(item.albumArtist)
    let artist = rawArtist ?? rawAlbumArtist ?? "Unknown artist"
    let album = trimmedText(item.album) ?? (audiobook ? title : "Untitled")
    let albumArtist = rawAlbumArtist ?? (item.isCompilation ? "Various Artists" : "")
    let disc = max(1, item.disc)
    let trackNumber = max(0, item.trackNumber)
    let format: AudioFormat = usesApplePlayer
        ? (audiobook ? .m4b : .m4a)
        : mediaLibraryFormat(assetURL: url, audiobook: audiobook)
    let grouping = albumArtist.isEmpty ? artist : albumArtist
    let rootFolder = audiobook ? "Audiobooks" : "iTunes"
    let displayFolder = audiobook ? "iTunes audiobooks" : "iTunes library"
    let path = "\(rootFolder)/\(safePathPart(grouping, or: "Unknown artist"))/\(safePathPart(album, or: "Untitled"))/\(safePathPart(title, or: "Untitled")).\(format.rawValue)"

    let track = Track(
        id: id,
        collection: .owned,
        relativePath: path,
        byteLength: 0,
        modifiedAtMillis: item.dateAddedMillis,
        title: title,
        artist: artist,
        album: album,
        albumArtist: albumArtist,
        disc: disc,
        trackNumber: trackNumber,
        format: format,
        folder: displayFolder,
        available: true,
        genre: item.genre.flatMap(cleanGenre) ?? "",
        compilation: item.isCompilation
    )
    return (track, url, usesApplePlayer)
}

/// Backward-compatible convenience returning the local DRM-free `Track` for a media item.
public func mediaLibraryTrack(from item: MediaLibraryItem) -> Track? {
    mediaLibraryTrack(from: item, allowCloud: false)?.track
}

/// Filters a device's iTunes / Music library into songs, audiobooks, and playlists.
/// Tracks are sorted oldest-first by date added so smart playlists such as Recently Added
/// list newest additions at the top.
public func buildMediaLibraryCatalog(
    items: [MediaLibraryItem],
    playlists: [MediaLibraryPlaylistInput] = [],
    includeCloudAndProtected: Bool = false
) -> MediaLibraryScan {
    var acceptedMusic: [(item: MediaLibraryItem, track: Track, url: URL)] = []
    var acceptedBooks: [(item: MediaLibraryItem, track: Track, url: URL)] = []
    var musicByPID: [UInt64: TrackID] = [:]
    var seenTracks: Set<TrackID> = []
    var cloudIncluded = 0
    var undownloadedCount = 0
    var skippedCloud = 0
    var skippedProtected = 0
    var skippedUnavailable = 0

    for item in items where item.isMusic || item.isAudiobook {
        if item.isCloudItem { undownloadedCount += 1 }
        if let resolved = mediaLibraryTrack(from: item, allowCloud: includeCloudAndProtected) {
            guard seenTracks.insert(resolved.track.id).inserted else { continue }
            if resolved.usesAppleMusicPlayer { cloudIncluded += 1 }
            if resolved.track.isAudiobook {
                acceptedBooks.append((item, resolved.track, resolved.url))
            } else {
                acceptedMusic.append((item, resolved.track, resolved.url))
                musicByPID[item.persistentID] = resolved.track.id
            }
            continue
        }
        // Skipped item: record why.
        if item.hasProtectedAsset {
            skippedProtected += 1
        } else if item.isCloudItem {
            skippedCloud += 1
        } else {
            skippedUnavailable += 1
        }
    }

    func sortEntries(_ list: inout [(item: MediaLibraryItem, track: Track, url: URL)]) {
        list.sort { lhs, rhs in
            if lhs.item.dateAddedMillis != rhs.item.dateAddedMillis {
                return lhs.item.dateAddedMillis < rhs.item.dateAddedMillis
            }
            let albumOrder = lhs.track.album.localizedStandardCompare(rhs.track.album)
            if albumOrder != .orderedSame { return albumOrder == .orderedAscending }
            if lhs.track.disc != rhs.track.disc { return lhs.track.disc < rhs.track.disc }
            if lhs.track.trackNumber != rhs.track.trackNumber { return lhs.track.trackNumber < rhs.track.trackNumber }
            let titleOrder = lhs.track.title.localizedStandardCompare(rhs.track.title)
            if titleOrder != .orderedSame { return titleOrder == .orderedAscending }
            return lhs.item.persistentID < rhs.item.persistentID
        }
    }

    sortEntries(&acceptedMusic)
    sortEntries(&acceptedBooks)

    var tracks: [Track] = []
    var audiobooks: [Track] = []
    var urls: [TrackID: URL] = [:]
    var durations: [TrackID: TimeInterval] = [:]

    for entry in acceptedMusic {
        tracks.append(entry.track)
        urls[entry.track.id] = entry.url
        if entry.item.duration.isFinite, entry.item.duration > 0 {
            durations[entry.track.id] = entry.item.duration
        }
    }
    for entry in acceptedBooks {
        audiobooks.append(entry.track)
        urls[entry.track.id] = entry.url
        if entry.item.duration.isFinite, entry.item.duration > 0 {
            durations[entry.track.id] = entry.item.duration
        }
    }

    var seenPlaylists: Set<String> = []
    var resolvedPlaylists: [MediaLibraryPlaylist] = []
    for input in playlists {
        guard input.persistentID != 0, let name = trimmedText(input.name) else { continue }
        let playlistID = String(input.persistentID, radix: 16)
        guard seenPlaylists.insert(playlistID).inserted else { continue }
        var seenInPlaylist: Set<TrackID> = []
        let trackIDs = input.itemPersistentIDs.compactMap { pid -> TrackID? in
            guard let id = musicByPID[pid], seenInPlaylist.insert(id).inserted else { return nil }
            return id
        }
        guard !trackIDs.isEmpty else { continue }
        resolvedPlaylists.append(MediaLibraryPlaylist(
            ref: MediaLibraryPlaylistRef(id: playlistID, title: name),
            trackIDs: trackIDs
        ))
    }

    return MediaLibraryScan(
        tracks: tracks,
        audiobooks: audiobooks,
        urls: urls,
        durations: durations,
        playlists: resolvedPlaylists,
        cloudIncluded: cloudIncluded,
        undownloadedCount: undownloadedCount,
        skippedCloud: skippedCloud,
        skippedProtected: skippedProtected,
        skippedUnavailable: skippedUnavailable
    )
}

/// Short status banner describing what a scan of the iTunes / Music library found.
public func mediaLibraryNotice(_ scan: MediaLibraryScan, cloudEnabled: Bool = false) -> String {
    let found = scan.tracks.count
    let books = scan.audiobooks.count
    if found > 0 || books > 0 {
        var headParts: [String] = []
        if found > 0 { headParts.append("\(found) \(found == 1 ? "song" : "songs")") }
        if books > 0 { headParts.append("\(books) \(books == 1 ? "audiobook" : "audiobooks")") }
        let head = headParts.joined(separator: ", ") + " from iTunes library"
        if cloudEnabled {
            return scan.cloudIncluded > 0 ? "\(head) · \(scan.cloudIncluded) cloud/Apple Music" : head
        }
        let skipped = scan.skippedTotal
        guard skipped > 0 else { return head }
        if scan.skippedCloud > 0 && scan.skippedProtected == 0 && scan.skippedUnavailable == 0 {
            return "\(head) · \(scan.skippedCloud) not downloaded"
        }
        if scan.skippedProtected > 0 && scan.skippedCloud == 0 && scan.skippedUnavailable == 0 {
            return "\(head) · \(scan.skippedProtected) copy-protected skipped"
        }
        return "\(head) · \(skipped) cloud or protected skipped"
    }
    if scan.skippedCloud > 0 && scan.skippedProtected == 0 {
        return "No downloaded iTunes songs found. Turn on Cloud & Apple Music, or download purchases in Music."
    }
    if scan.skippedProtected > 0 && scan.skippedCloud == 0 {
        return "Only Apple Music or DRM tracks found. Turn on Cloud & Apple Music to play them here."
    }
    if scan.skippedTotal > 0 {
        return "No local DRM-free songs found. Turn on Cloud & Apple Music to stream your library here."
    }
    return "No songs in this iPhone's iTunes library."
}

private func trimmedText(_ text: String?) -> String? {
    guard let text else { return nil }
    let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines)
    return cleaned.isEmpty ? nil : cleaned
}

private func safePathPart(_ text: String, or fallback: String) -> String {
    var name = text
        .replacingOccurrences(of: "/", with: "-")
        .replacingOccurrences(of: "\\", with: "-")
        .replacingOccurrences(of: ":", with: "-")
    name = name.trimmingCharacters(in: CharacterSet(charactersIn: ". ").union(.whitespacesAndNewlines).union(.controlCharacters))
    name = String(name.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) })
    return name.isEmpty ? fallback : String(name.prefix(120))
}
