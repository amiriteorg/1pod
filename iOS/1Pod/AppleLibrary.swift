import AVFoundation
import Foundation
import MediaPlayer
import OnePodCore
import UIKit

/// Reads songs, audiobooks, and playlists from this iPhone's iTunes / Music library (`MPMediaLibrary`).
/// By default only owned, downloaded, DRM-free local files are included (played directly via `AVPlayer`
/// with zero network use). When the listener opts into `Cloud & Apple Music`, undownloaded iCloud
/// purchases and Apple Music library items are also included and played via `MPMusicPlayerController`.
@MainActor
@Observable
final class AppleLibrary {
    private(set) var authorization: MPMediaLibraryAuthorizationStatus = MPMediaLibrary.authorizationStatus()
    private(set) var tracks: [Track] = []
    private(set) var audiobooks: [Track] = []
    private(set) var playlists: [MediaLibraryPlaylist] = []
    private(set) var cloudIncluded = 0
    private(set) var undownloadedCount = 0
    private(set) var skippedCloud = 0
    private(set) var skippedProtected = 0
    private(set) var skippedUnavailable = 0
    private(set) var loading = false
    private(set) var loaded = false
    /// Goes up when a cover has been decoded, so whatever asked for it draws again.
    private(set) var coverArrivals = 0

    /// Called after a scan finishes. `userRequested` is true when triggered by Connect, Refresh, or Cloud toggle.
    @ObservationIgnored var onChange: ((MediaLibraryScan, Bool) -> Void)?
    /// Called when a cover has been decoded, for whoever shows covers outside the views.
    @ObservationIgnored var onArrival: (() -> Void)?

    @ObservationIgnored private var includeCloud = false
    @ObservationIgnored private var urls: [TrackID: URL] = [:]
    @ObservationIgnored private var durations: [TrackID: TimeInterval] = [:]
    @ObservationIgnored private var tracksByID: [TrackID: Track] = [:]
    @ObservationIgnored private var itemsByID: [TrackID: MPMediaItem] = [:]
    @ObservationIgnored private var itemsByPID: [UInt64: MPMediaItem] = [:]
    @ObservationIgnored private var albumKeys: [TrackID: String] = [:]
    @ObservationIgnored private let covers: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 48 * 1024 * 1024
        return cache
    }()
    @ObservationIgnored private var bareCovers: Set<String> = []
    @ObservationIgnored private var decodingCovers: Set<String> = []
    /// Songs the library holds a picture for, found during the scan so nothing here asks again.
    @ObservationIgnored private var withArtwork: Set<TrackID> = []
    @ObservationIgnored private var scanJob: Task<Void, Never>?
    @ObservationIgnored private var changeObserver: NSObjectProtocol?
    @ObservationIgnored private var changeDebounce: Task<Void, Never>?
    @ObservationIgnored private var observing = false

    private struct RawScan: @unchecked Sendable {
        var scan: MediaLibraryScan
        var items: [TrackID: MPMediaItem]
        var itemsByPID: [UInt64: MPMediaItem]
        var albumKeys: [TrackID: String]
        var withArtwork: Set<TrackID>
    }

    private final class ArtworkBox: @unchecked Sendable {
        let artwork: MPMediaItemArtwork
        init(_ artwork: MPMediaItemArtwork) { self.artwork = artwork }
    }

    var isAuthorized: Bool { authorization == .authorized }

    var skippedTotal: Int { skippedCloud + skippedProtected + skippedUnavailable }

    var currentScan: MediaLibraryScan {
        MediaLibraryScan(
            tracks: tracks,
            audiobooks: audiobooks,
            urls: urls,
            durations: durations,
            playlists: playlists,
            cloudIncluded: cloudIncluded,
            undownloadedCount: undownloadedCount,
            skippedCloud: skippedCloud,
            skippedProtected: skippedProtected,
            skippedUnavailable: skippedUnavailable
        )
    }

    func refreshAuthorization() {
        let current = MPMediaLibrary.authorizationStatus()
        if current != authorization { authorization = current }
    }

    /// Asks iOS for permission to read this iPhone's music library.
    func requestAccess() async -> Bool {
        let current = MPMediaLibrary.authorizationStatus()
        if current != .notDetermined {
            authorization = current
            return current == .authorized
        }
        let granted: MPMediaLibraryAuthorizationStatus = await withCheckedContinuation { continuation in
            MPMediaLibrary.requestAuthorization { status in
                continuation.resume(returning: status)
            }
        }
        authorization = granted
        return granted == .authorized
    }

    /// Loads one song or audiobook by its persistent ID for fast cold-launch checkpoint restoration.
    func loadSingle(trackID: TrackID, allowCloud: Bool) -> Track? {
        refreshAuthorization()
        guard authorization == .authorized, let pid = mediaLibraryPersistentID(for: trackID) else { return nil }
        let query = trackID.isMediaAudiobook ? MPMediaQuery.audiobooks() : MPMediaQuery.songs()
        query.addFilterPredicate(MPMediaPropertyPredicate(
            value: NSNumber(value: pid),
            forProperty: MPMediaItemPropertyPersistentID
        ))
        guard let item = query.items?.first else { return nil }
        let entry = Self.snapshot(item, audiobook: trackID.isMediaAudiobook)
        guard let resolved = mediaLibraryTrack(from: entry, allowCloud: allowCloud) else { return nil }
        let track = resolved.track
        urls[track.id] = resolved.url
        if entry.duration.isFinite, entry.duration > 0 { durations[track.id] = entry.duration }
        tracksByID[track.id] = track
        itemsByID[track.id] = item
        itemsByPID[item.persistentID] = item
        albumKeys[track.id] = Self.artworkKey(for: item)
        if item.artwork != nil { withArtwork.insert(track.id) }
        if track.isAudiobook {
            if !audiobooks.contains(where: { $0.id == track.id }) { audiobooks = [track] }
        } else {
            if !tracks.contains(where: { $0.id == track.id }) { tracks = [track] }
        }
        return track
    }

    /// Starts observing library changes and runs an initial background scan.
    func start(includeCloud: Bool, userRequested: Bool = false) {
        self.includeCloud = includeCloud
        refreshAuthorization()
        guard authorization == .authorized else { return }
        startObserving()
        refresh(includeCloud: includeCloud, userRequested: userRequested)
    }

    /// Scans the device's media library off the main thread and publishes the result once any
    /// LCD page transition has settled.
    func refresh(includeCloud: Bool? = nil, userRequested: Bool = false) {
        if let includeCloud { self.includeCloud = includeCloud }
        let wantCloud = self.includeCloud
        refreshAuthorization()
        guard authorization == .authorized else { return }
        scanJob?.cancel()
        loading = true
        scanJob = Task { [weak self] in
            let result = await Task.detached(priority: .userInitiated) {
                Self.performScan(includeCloud: wantCloud)
            }.value
            await PageClock.settled()
            guard let self, !Task.isCancelled else { return }
            self.apply(result, userRequested: userRequested)
        }
    }

    /// Stops using the iTunes library and releases cached references.
    func disconnect() {
        scanJob?.cancel()
        scanJob = nil
        changeDebounce?.cancel()
        changeDebounce = nil
        stopObserving()
        loading = false
        loaded = false
        tracks = []
        audiobooks = []
        playlists = []
        cloudIncluded = 0
        undownloadedCount = 0
        skippedCloud = 0
        skippedProtected = 0
        skippedUnavailable = 0
        urls = [:]
        durations = [:]
        tracksByID = [:]
        itemsByID = [:]
        itemsByPID = [:]
        albumKeys = [:]
        withArtwork = []
        covers.removeAllObjects()
        bareCovers = []
    }

    func track(for id: TrackID) -> Track? { tracksByID[id] }

    func track(forPersistentID pid: UInt64) -> Track? {
        for candidate in [
            mediaLibraryTrackID(persistentID: pid, cloud: true, audiobook: false),
            mediaLibraryTrackID(persistentID: pid, cloud: false, audiobook: false),
            mediaLibraryTrackID(persistentID: pid, cloud: true, audiobook: true),
            mediaLibraryTrackID(persistentID: pid, cloud: false, audiobook: true),
        ] {
            if let id = candidate, let found = tracksByID[id] { return found }
        }
        return nil
    }

    func mediaItem(forPersistentID pid: UInt64) -> MPMediaItem? { itemsByPID[pid] }

    func url(for id: TrackID) -> URL? { urls[id] }

    func duration(for id: TrackID) -> TimeInterval { durations[id] ?? 0 }

    func playlistTracks(id: String) -> [Track] {
        guard let playlist = playlists.first(where: { $0.ref.id == id }) else { return [] }
        return playlist.trackIDs.compactMap { tracksByID[$0] }
    }

    func hasArtwork(for id: TrackID) -> Bool {
        withArtwork.contains(id)
    }

    /// A song's cover, kept once per album. The library's own picture comes first. A song that
    /// has none there and lies on the phone is read for the picture inside its file. Both are
    /// decoded off the main thread, so the wheel never waits on them.
    func cover(for id: TrackID) -> CoverState {
        _ = coverArrivals
        guard let item = itemsByID[id] else { return .none }
        let key = albumKeys[id] ?? id.rawValue
        if let cached = covers.object(forKey: key as NSString) { return .ready(cached) }
        if bareCovers.contains(key) { return .none }
        guard decodingCovers.insert(key).inserted else { return .pending }
        let box = withArtwork.contains(id) ? item.artwork.map(ArtworkBox.init) : nil
        let file = id.isFromLocalMediaLibrary ? urls[id] : nil
        Task { [weak self] in
            let image = await Task.detached(priority: .userInitiated) { () -> UIImage? in
                if let image = box?.artwork.image(at: CGSize(width: 600, height: 600)) { return Self.small(image) }
                guard let file else { return nil }
                let items = (try? await AVURLAsset(url: file).load(.commonMetadata)) ?? []
                for entry in AVMetadataItem.metadataItems(from: items, filteredByIdentifier: .commonIdentifierArtwork) {
                    if let data = try? await entry.load(.dataValue), let image = Lookup.picture(data) { return image }
                }
                return nil
            }.value
            guard let self else { return }
            self.decodingCovers.remove(key)
            if let image {
                let cost = (image.cgImage?.bytesPerRow ?? 0) * (image.cgImage?.height ?? 0)
                self.covers.setObject(image, forKey: key as NSString, cost: cost)
            } else {
                self.bareCovers.insert(key)
            }
            self.coverArrivals += 1
            if image != nil { self.onArrival?() }
        }
        return .pending
    }

    /// The library can hand back a picture larger than asked. It is kept at the size the screen shows.
    nonisolated private static func small(_ image: UIImage) -> UIImage {
        guard max(image.size.width, image.size.height) * image.scale > 700, let data = image.jpegData(compressionQuality: 0.9) else { return image }
        return Lookup.picture(data) ?? image
    }

    /// Full-resolution artwork for the lock screen and Control Center, read off the main thread.
    func fullCover(for id: TrackID) async -> UIImage? {
        guard let artwork = itemsByID[id]?.artwork else { return nil }
        let box = ArtworkBox(artwork)
        return await Task.detached(priority: .userInitiated) {
            box.artwork.image(at: CGSize(width: 1400, height: 1400))
        }.value
    }

    private func apply(_ result: RawScan, userRequested: Bool) {
        let scan = result.scan
        urls = scan.urls
        durations = scan.durations
        let allTracks = scan.tracks + scan.audiobooks
        tracksByID = Dictionary(uniqueKeysWithValues: allTracks.map { ($0.id, $0) })
        itemsByID = result.items
        itemsByPID = result.itemsByPID
        albumKeys = result.albumKeys
        withArtwork = result.withArtwork
        covers.removeAllObjects()
        bareCovers = []
        tracks = scan.tracks
        audiobooks = scan.audiobooks
        playlists = scan.playlists
        cloudIncluded = scan.cloudIncluded
        undownloadedCount = scan.undownloadedCount
        skippedCloud = scan.skippedCloud
        skippedProtected = scan.skippedProtected
        skippedUnavailable = scan.skippedUnavailable
        loading = false
        loaded = true
        onChange?(scan, userRequested)
    }

    private func startObserving() {
        guard !observing else { return }
        observing = true
        MPMediaLibrary.default().beginGeneratingLibraryChangeNotifications()
        changeObserver = NotificationCenter.default.addObserver(
            forName: .MPMediaLibraryDidChange,
            object: MPMediaLibrary.default(),
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in self?.libraryChanged() }
        }
    }

    private func stopObserving() {
        guard observing else { return }
        observing = false
        if let changeObserver {
            NotificationCenter.default.removeObserver(changeObserver)
            self.changeObserver = nil
        }
        MPMediaLibrary.default().endGeneratingLibraryChangeNotifications()
    }

    private func libraryChanged() {
        changeDebounce?.cancel()
        changeDebounce = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            guard let self, !Task.isCancelled else { return }
            self.refresh(userRequested: false)
        }
    }

    nonisolated private static func performScan(includeCloud: Bool) -> RawScan {
        let songItems = MPMediaQuery.songs().items ?? []
        let bookItems = MPMediaQuery.audiobooks().items ?? []
        var snapshots: [MediaLibraryItem] = []
        snapshots.reserveCapacity(songItems.count + bookItems.count)
        var rawByPID: [UInt64: MPMediaItem] = [:]
        rawByPID.reserveCapacity(songItems.count + bookItems.count)

        for item in songItems {
            let entry = snapshot(item, audiobook: false)
            snapshots.append(entry)
            if entry.persistentID != 0, rawByPID[entry.persistentID] == nil {
                rawByPID[entry.persistentID] = item
            }
        }
        for item in bookItems {
            let entry = snapshot(item, audiobook: true)
            snapshots.append(entry)
            if entry.persistentID != 0, rawByPID[entry.persistentID] == nil {
                rawByPID[entry.persistentID] = item
            }
        }

        let playlistQuery = MPMediaQuery.playlists()
        let rawPlaylists: [MediaLibraryPlaylistInput] = (playlistQuery.collections ?? []).compactMap { collection in
            guard let playlist = collection as? MPMediaPlaylist else { return nil }
            return MediaLibraryPlaylistInput(
                persistentID: playlist.persistentID,
                name: playlist.name,
                itemPersistentIDs: playlist.items.map(\.persistentID)
            )
        }

        let scan = buildMediaLibraryCatalog(
            items: snapshots,
            playlists: rawPlaylists,
            includeCloudAndProtected: includeCloud
        )
        var acceptedItems: [TrackID: MPMediaItem] = [:]
        var acceptedPIDs: [UInt64: MPMediaItem] = [:]
        var keys: [TrackID: String] = [:]
        var pictured: Set<TrackID> = []
        let all = scan.tracks + scan.audiobooks
        acceptedItems.reserveCapacity(all.count)
        acceptedPIDs.reserveCapacity(all.count)
        keys.reserveCapacity(all.count)

        for track in all {
            guard let pid = mediaLibraryPersistentID(for: track.id), let item = rawByPID[pid] else { continue }
            acceptedItems[track.id] = item
            acceptedPIDs[pid] = item
            keys[track.id] = artworkKey(for: item)
            if item.artwork != nil { pictured.insert(track.id) }
        }

        return RawScan(scan: scan, items: acceptedItems, itemsByPID: acceptedPIDs, albumKeys: keys, withArtwork: pictured)
    }

    nonisolated private static func snapshot(_ item: MPMediaItem, audiobook: Bool) -> MediaLibraryItem {
        let addedMillis = Int64((item.dateAdded.timeIntervalSince1970 * 1000).rounded())
        return MediaLibraryItem(
            persistentID: item.persistentID,
            title: item.title,
            artist: item.artist,
            album: item.albumTitle,
            albumArtist: item.albumArtist,
            isCompilation: item.isCompilation,
            disc: item.discNumber,
            trackNumber: item.albumTrackNumber,
            duration: item.playbackDuration,
            assetURL: item.assetURL,
            isCloudItem: item.isCloudItem,
            hasProtectedAsset: item.hasProtectedAsset,
            isMusic: !audiobook && item.mediaType == .music,
            isAudiobook: audiobook || item.mediaType.contains(.audioBook),
            dateAddedMillis: addedMillis,
            genre: item.genre
        )
    }

    nonisolated private static func artworkKey(for item: MPMediaItem) -> String {
        if item.albumPersistentID != 0 { return "album-\(item.albumPersistentID)" }
        return "track-\(item.persistentID)"
    }
}
