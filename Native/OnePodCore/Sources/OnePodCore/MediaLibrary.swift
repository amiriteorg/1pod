import Foundation

// Owned, DRM-free music from the iPhone's own iTunes / Music library (MPMediaLibrary).
// This file holds only pure data shapes, filtering, sorting and formatting. The app's
// `AppleLibrary.swift` is the only place that talks to MediaPlayer.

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
    public var dateAddedMillis: Int64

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
        dateAddedMillis: Int64 = 0
    ) {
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

/// A playlist whose entries have been filtered to owned, playable songs on the device.
public struct MediaLibraryPlaylist: Equatable, Sendable {
    public var ref: MediaLibraryPlaylistRef
    public var trackIDs: [TrackID]

    public init(ref: MediaLibraryPlaylistRef, trackIDs: [TrackID]) {
        self.ref = ref
        self.trackIDs = trackIDs
    }
}

/// The owned, on-device, DRM-free portion of the iPhone's iTunes / Music library.
public struct MediaLibraryScan: Equatable, Sendable {
    public var tracks: [Track]
    public var urls: [TrackID: URL]
    public var durations: [TrackID: TimeInterval]
    public var playlists: [MediaLibraryPlaylist]
    public var skippedCloud: Int
    public var skippedProtected: Int
    public var skippedUnavailable: Int

    public init(
        tracks: [Track] = [],
        urls: [TrackID: URL] = [:],
        durations: [TrackID: TimeInterval] = [:],
        playlists: [MediaLibraryPlaylist] = [],
        skippedCloud: Int = 0,
        skippedProtected: Int = 0,
        skippedUnavailable: Int = 0
    ) {
        self.tracks = tracks
        self.urls = urls
        self.durations = durations
        self.playlists = playlists
        self.skippedCloud = skippedCloud
        self.skippedProtected = skippedProtected
        self.skippedUnavailable = skippedUnavailable
    }

    public static let empty = MediaLibraryScan()

    public var skippedTotal: Int {
        skippedCloud + skippedProtected + skippedUnavailable
    }
}

/// Stable track identifier for an owned item in the iPhone's iTunes / Music library.
public func mediaLibraryTrackID(persistentID: UInt64) -> TrackID? {
    guard persistentID != 0 else { return nil }
    return TrackID(rawValue: "itunes-" + String(persistentID, radix: 16))
}

/// Extracts the media library persistent ID from an `itunes-` track identifier.
public func mediaLibraryPersistentID(for id: TrackID) -> UInt64? {
    guard id.isFromMediaLibrary else { return nil }
    return UInt64(id.rawValue.dropFirst("itunes-".count), radix: 16)
}

/// Whether a media library asset address refers to local audio on this iPhone, never the network.
public func mediaLibraryURLIsPlayable(_ url: URL?) -> Bool {
    guard let url else { return false }
    return url.isFileURL || url.scheme?.lowercased() == "ipod-library"
}

/// Infers the audio format label from a local `ipod-library://` or file URL.
public func mediaLibraryFormat(assetURL: URL) -> AudioFormat {
    AudioFormat.from(extension: assetURL.pathExtension) ?? .m4a
}

/// Converts one local, DRM-free music item into a 1Pod track. Cloud-only, copy-protected,
/// non-music, or missing-asset entries return nil.
public func mediaLibraryTrack(from item: MediaLibraryItem) -> Track? {
    guard item.isMusic,
          !item.isCloudItem,
          !item.hasProtectedAsset,
          let url = item.assetURL,
          mediaLibraryURLIsPlayable(url),
          let id = mediaLibraryTrackID(persistentID: item.persistentID)
    else { return nil }

    let title = trimmedText(item.title) ?? "Untitled"
    let rawArtist = trimmedText(item.artist)
    let rawAlbumArtist = trimmedText(item.albumArtist)
    let artist = rawArtist ?? rawAlbumArtist ?? "Unknown artist"
    let album = trimmedText(item.album) ?? "Untitled"
    let albumArtist = rawAlbumArtist ?? (item.isCompilation ? "Various Artists" : "")
    let disc = max(1, item.disc)
    let trackNumber = max(0, item.trackNumber)
    let format = mediaLibraryFormat(assetURL: url)
    let grouping = albumArtist.isEmpty ? artist : albumArtist
    let path = "iTunes/\(safePathPart(grouping, or: "Unknown artist"))/\(safePathPart(album, or: "Untitled"))/\(safePathPart(title, or: "Untitled")).\(format.rawValue)"

    return Track(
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
        folder: "iTunes library",
        available: true
    )
}

/// Filters a device's iTunes / Music library down to owned, downloaded, DRM-free songs and
/// playlists that contain them. Tracks are sorted oldest-first by date added so smart
/// playlists such as Recently Added list newest additions at the top.
public func buildMediaLibraryCatalog(
    items: [MediaLibraryItem],
    playlists: [MediaLibraryPlaylistInput] = []
) -> MediaLibraryScan {
    var accepted: [(item: MediaLibraryItem, track: Track, url: URL)] = []
    var seenTracks: Set<TrackID> = []
    var skippedCloud = 0
    var skippedProtected = 0
    var skippedUnavailable = 0

    for item in items where item.isMusic {
        if item.hasProtectedAsset {
            skippedProtected += 1
            continue
        }
        if item.isCloudItem {
            skippedCloud += 1
            continue
        }
        guard let url = item.assetURL, mediaLibraryURLIsPlayable(url), let track = mediaLibraryTrack(from: item) else {
            skippedUnavailable += 1
            continue
        }
        guard seenTracks.insert(track.id).inserted else { continue }
        accepted.append((item, track, url))
    }

    accepted.sort { lhs, rhs in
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

    var tracks: [Track] = []
    var urls: [TrackID: URL] = [:]
    var durations: [TrackID: TimeInterval] = [:]
    tracks.reserveCapacity(accepted.count)
    urls.reserveCapacity(accepted.count)
    durations.reserveCapacity(accepted.count)

    for entry in accepted {
        tracks.append(entry.track)
        urls[entry.track.id] = entry.url
        let seconds = entry.item.duration
        if seconds.isFinite, seconds > 0 {
            durations[entry.track.id] = seconds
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
            guard let id = mediaLibraryTrackID(persistentID: pid),
                  seenTracks.contains(id),
                  seenInPlaylist.insert(id).inserted
            else { return nil }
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
        urls: urls,
        durations: durations,
        playlists: resolvedPlaylists,
        skippedCloud: skippedCloud,
        skippedProtected: skippedProtected,
        skippedUnavailable: skippedUnavailable
    )
}

/// Short status banner describing what a scan of the iTunes / Music library found.
public func mediaLibraryNotice(_ scan: MediaLibraryScan) -> String {
    let found = scan.tracks.count
    if found > 0 {
        let songs = "\(found) \(found == 1 ? "song" : "songs") from iTunes library"
        let skipped = scan.skippedTotal
        guard skipped > 0 else { return songs }
        if scan.skippedCloud > 0 && scan.skippedProtected == 0 && scan.skippedUnavailable == 0 {
            return "\(songs) · \(scan.skippedCloud) not downloaded"
        }
        if scan.skippedProtected > 0 && scan.skippedCloud == 0 && scan.skippedUnavailable == 0 {
            return "\(songs) · \(scan.skippedProtected) copy-protected skipped"
        }
        return "\(songs) · \(skipped) cloud or protected skipped"
    }
    if scan.skippedCloud > 0 && scan.skippedProtected == 0 {
        return "No downloaded iTunes songs found. Download purchases in Music first."
    }
    if scan.skippedProtected > 0 && scan.skippedCloud == 0 {
        return "Only copy-protected or Apple Music tracks found. 1Pod plays owned, DRM-free music."
    }
    if scan.skippedTotal > 0 {
        return "No owned, downloaded songs found. Download iTunes purchases in Music; Apple Music streams are not included."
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
