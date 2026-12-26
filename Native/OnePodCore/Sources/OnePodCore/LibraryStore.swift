import Foundation

public struct FolderLinkID: Hashable, Equatable, Sendable {
    public let rawValue: String

    public init?(rawValue: String) {
        let trimmed = rawValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200, !trimmed.contains("/") else { return nil }
        self.rawValue = trimmed
    }
}

public enum FolderLinkStatus: String, Equatable, Sendable {
    case connected
    case needsReconnect
}

public struct LinkedFolder: Equatable, Sendable {
    public var id: FolderLinkID
    public var displayPath: String
    public var bookmark: Data
    public var status: FolderLinkStatus
}

public struct LinkProbe: Equatable, Sendable {
    public var readable: Bool
    public var stale: Bool

    public init(readable: Bool, stale: Bool) {
        self.readable = readable
        self.stale = stale
    }
}

public struct LinkAssessment: Equatable, Sendable {
    public var folder: LinkedFolder
    public var refreshBookmark: Bool
}

public enum LinkError: Error, Equatable {
    case empty
    case missing
}

public struct ArtworkBudget: Equatable, Sendable {
    public var totalBytes: Int64
    public var maxImageBytes: Int

    public init(totalBytes: Int64, maxImageBytes: Int = EmbeddedArtwork.maxBytes) {
        self.totalBytes = totalBytes
        self.maxImageBytes = maxImageBytes
    }

    /// Covers are kept small, about fifty kilobytes each, so this is room for several thousand.
    /// It was eight megabytes of full-size pictures, and a library of any size lost most of its covers.
    public static let standard = ArtworkBudget(totalBytes: 512 * 1024 * 1024)
}

public final class LibraryStore {
    public let root: URL
    private let sql: SQL
    private let files: FileStaging
    private let mintID: () -> TrackID
    private let artworkBudget: ArtworkBudget
    private var artworkClock: Int64 = 0

    public convenience init(root: URL) throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("incoming", isDirectory: true), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("owned", isDirectory: true), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("art", isDirectory: true), withIntermediateDirectories: true)
        let staging = POSIXFileStaging(root: root)
        try self.init(root: root, files: staging, mintID: LibraryStore.defaultMint)
    }

    init(root: URL, files: FileStaging, mintID: @escaping () -> TrackID, artworkBudget: ArtworkBudget = .standard) throws {
        self.root = root
        self.files = files
        self.mintID = mintID
        self.artworkBudget = artworkBudget
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("art", isDirectory: true), withIntermediateDirectories: true)
        self.sql = try SQL(path: root.appendingPathComponent("index.sqlite").path)
        try migrate()
        try recover()
    }

    /// An empty library held in memory, for when the one on disk cannot be opened. The app can
    /// start with it, but nothing added to it would be kept, so nothing should be added. Making it
    /// touches no disk, so it cannot fail as the library on disk did.
    public static func inMemory() -> LibraryStore {
        LibraryStore(memory: FileManager.default.temporaryDirectory.appendingPathComponent("1Pod-unopened", isDirectory: true))
    }

    private init(memory root: URL) {
        self.root = root
        files = POSIXFileStaging(root: root)
        mintID = LibraryStore.defaultMint
        artworkBudget = .standard
        sql = SQL(memory: ())
        try? migrate()
    }

    public func close() { sql.close() }

    public func `import`(_ sources: [ImportSource]) throws -> ImportReport {
        try importSources(sources, crashAt: nil)
    }

    func importSources(_ sources: [ImportSource], crashAt: CrashPoint?) throws -> ImportReport {
        var results: [ImportItemResult] = []
        for source in sources {
            let filename = (source.relativePath as NSString).lastPathComponent
            do {
                let item = try importOne(source, crashAt: crashAt)
                results.append(item)
                if crashAt != nil { throw LibraryError.interrupted }
            } catch LibraryError.interrupted {
                throw LibraryError.interrupted
            } catch {
                results.append(stagingFailure(filename: filename, error: error))
            }
        }
        if results.contains(where: { if case .added = $0 { return true }; return false }) {
            try saveCollection(.owned)
        }
        return ImportReport(results: results)
    }

    public func ownedTracks() throws -> [Track] {
        let rows = try sql.query("""
            SELECT id, relative_path, byte_length, modified_millis, title, artist, album, album_artist,
                   disc, track_number, format, stored_name, pending_partial, genre, compilation
            FROM tracks
            ORDER BY added_at, relative_path
            """)
        return try rows.compactMap { row in
            guard row.count == 15, let id = TrackID(rawValue: row[0].string), let format = AudioFormat(rawValue: row[10].string) else {
                throw LibraryError.corruptIndex
            }
            if row[12].optionalString != nil { return nil }
            let stored = row[11].string
            let available = files.exists(stored)
            let described = describeTrack(relativePath: row[1].string, tags: AudioTags(
                title: row[4].string,
                artist: row[5].string,
                album: row[6].string,
                albumArtist: row[7].string,
                disc: Int(row[8].int),
                trackNumber: Int(row[9].int)
            ))
            return Track(
                id: id,
                collection: .owned,
                relativePath: row[1].string,
                byteLength: row[2].int,
                modifiedAtMillis: row[3].int,
                title: row[4].string,
                artist: row[5].string,
                album: row[6].string,
                albumArtist: row[7].string,
                disc: Int(row[8].int),
                trackNumber: Int(row[9].int),
                format: format,
                folder: described.folder,
                available: available,
                genre: row[13].optionalString ?? "",
                compilation: row[14].optionalInt.map { $0 != 0 } ?? false
            )
        }
    }

    /// Takes songs off the phone: their file, their row, and their cover. The row goes first, so a
    /// stop halfway leaves at most a file nothing refers to, which `recover` clears. Returns the
    /// ids that were in the library.
    @discardableResult
    public func delete(_ ids: [TrackID]) throws -> [TrackID] {
        var gone: [TrackID] = []
        for id in ids {
            let rows = try sql.query("SELECT stored_name FROM tracks WHERE id = ? AND pending_partial IS NULL", [.text(id.rawValue)])
            guard let stored = rows.first?[0].string else { continue }
            try sql.run("DELETE FROM tracks WHERE id = ?", [.text(id.rawValue)])
            try deleteArtwork(id: id.rawValue)
            try? files.remove(stored)
            gone.append(id)
        }
        return gone
    }

    /// Records the genre and compilation mark a reading of the file found, for a track that never
    /// had them read. Nothing else about the track, its cover included, is touched. True when
    /// either says something.
    @discardableResult
    public func settleDetails(_ tags: AudioTags, for id: TrackID) throws -> Bool {
        let pending = try sql.query("SELECT id FROM tracks WHERE id = ? AND genre IS NULL AND pending_partial IS NULL", [.text(id.rawValue)])
        guard !pending.isEmpty else { return false }
        let genre = tags.genre.flatMap(cleanGenre) ?? ""
        try sql.run("UPDATE tracks SET genre = ?, compilation = ? WHERE id = ?",
                    [.text(genre), .integer(tags.compilation == true ? 1 : 0), .text(id.rawValue)])
        return !genre.isEmpty || tags.compilation == true
    }

    /// Tracks whose genre and compilation mark have not been read from their file yet: those
    /// added before the library kept them. The app reads these once, in the background.
    public func detailsBacklog() throws -> [(id: TrackID, file: URL)] {
        let rows = try sql.query("SELECT id, stored_name FROM tracks WHERE pending_partial IS NULL AND genre IS NULL ORDER BY added_at DESC")
        return rows.compactMap { row in
            guard let id = TrackID(rawValue: row[0].string), files.exists(row[1].string) else { return nil }
            return (id, root.appendingPathComponent(row[1].string))
        }
    }

    public func fileURL(for id: TrackID) throws -> URL {
        let rows = try sql.query("SELECT stored_name, pending_partial FROM tracks WHERE id = ?", [.text(id.rawValue)])
        guard let row = rows.first, row[1].optionalString == nil else { throw LibraryError.missingFile(id) }
        let relative = row[0].string
        guard files.exists(relative) else { throw LibraryError.missingFile(id) }
        return root.appendingPathComponent(relative)
    }

    public func saveCheckpoint(_ checkpoint: PlaybackCheckpoint?) throws {
        if let checkpoint {
            let data = try JSONEncoder().encode(checkpoint)
            try sql.run(
                "INSERT INTO meta(key, value) VALUES('checkpoint', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                [.text(String(decoding: data, as: UTF8.self))]
            )
        } else {
            try sql.run("DELETE FROM meta WHERE key = 'checkpoint'")
        }
    }

    public func loadCheckpoint() throws -> PlaybackCheckpoint? {
        let rows = try sql.query("SELECT value FROM meta WHERE key = 'checkpoint'")
        guard let text = rows.first?.first?.string, let data = text.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(PlaybackCheckpoint.self, from: data)
    }

    public func saveSettings(_ settings: PlayerSettings) throws {
        let data = try JSONEncoder().encode(settings)
        try sql.run(
            "INSERT INTO meta(key, value) VALUES('settings', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            [.text(String(decoding: data, as: UTF8.self))]
        )
    }

    public func loadSettings() throws -> PlayerSettings {
        let rows = try sql.query("SELECT value FROM meta WHERE key = 'settings'")
        guard let text = rows.first?.first?.string, let data = text.data(using: .utf8) else { return PlayerSettings() }
        return (try? JSONDecoder().decode(PlayerSettings.self, from: data)) ?? PlayerSettings()
    }

    public func saveCollection(_ collection: CollectionKind) throws {
        try sql.run(
            "INSERT INTO meta(key, value) VALUES('collection', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            [.text(collection.rawValue)]
        )
    }

    public func loadCollection() throws -> CollectionKind? {
        let rows = try sql.query("SELECT value FROM meta WHERE key = 'collection'")
        guard let text = rows.first?.first?.string else { return nil }
        return CollectionKind(rawValue: text)
    }

    @discardableResult
    public func storeArtwork(_ artwork: EmbeddedArtwork, for id: TrackID, addedAtMillis: Int64) throws -> Bool {
        if addedAtMillis > artworkClock { artworkClock = addedAtMillis }
        let size = Int64(artwork.bytes.count)
        guard size > 0, size <= artworkBudget.totalBytes, artwork.bytes.count < artworkBudget.maxImageBytes else {
            return false
        }
        var used = try artworkBytes(excluding: id.rawValue)
        while used + size > artworkBudget.totalBytes {
            guard let oldest = try oldestArtwork(excluding: id.rawValue) else { return false }
            try letGoOfArtwork(id: oldest.id)
            used -= oldest.bytes
        }
        try writeArtFile(artwork.bytes, id: id.rawValue)
        try sql.run(
            """
            INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, ?, ?, ?)
            ON CONFLICT(track_id) DO UPDATE SET
              byte_length = excluded.byte_length,
              mime = excluded.mime,
              added_at = excluded.added_at
            """,
            [.text(id.rawValue), .integer(size), .text(artwork.mime), .integer(addedAtMillis)]
        )
        return true
    }

    public func linkFolder(displayPath: String, bookmark: Data) throws -> LinkedFolder {
        let path = displayPath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !path.isEmpty, !bookmark.isEmpty else { throw LinkError.empty }
        let existing = try sql.query("SELECT id FROM links WHERE display_path = ?", [.text(path)])
        let id: FolderLinkID
        if let found = existing.first.flatMap({ FolderLinkID(rawValue: $0[0].string) }) {
            id = found
        } else if let minted = FolderLinkID(rawValue: UUID().uuidString.lowercased()) {
            id = minted
        } else {
            throw LibraryError.corruptIndex
        }
        try sql.run(
            """
            INSERT INTO links(id, display_path, bookmark, status) VALUES(?, ?, ?, 'connected')
            ON CONFLICT(display_path) DO UPDATE SET bookmark = excluded.bookmark, status = 'connected'
            """,
            [.text(id.rawValue), .text(path), .blob(bookmark)]
        )
        return LinkedFolder(id: id, displayPath: path, bookmark: bookmark, status: .connected)
    }

    public func linkedFolders() throws -> [LinkedFolder] {
        let rows = try sql.query("SELECT id, display_path, bookmark, status FROM links ORDER BY display_path")
        return try rows.map { row in
            guard let id = FolderLinkID(rawValue: row[0].string) else { throw LibraryError.corruptIndex }
            return LinkedFolder(
                id: id,
                displayPath: row[1].string,
                bookmark: row[2].blob,
                status: FolderLinkStatus(rawValue: row[3].string) ?? .needsReconnect
            )
        }
    }

    public func applyProbe(id: FolderLinkID, probe: LinkProbe?) throws -> LinkAssessment {
        let rows = try sql.query("SELECT display_path, bookmark FROM links WHERE id = ?", [.text(id.rawValue)])
        guard let row = rows.first else { throw LinkError.missing }
        let readable = probe?.readable == true
        let status: FolderLinkStatus = readable ? .connected : .needsReconnect
        try sql.run("UPDATE links SET status = ? WHERE id = ?", [.text(status.rawValue), .text(id.rawValue)])
        return LinkAssessment(
            folder: LinkedFolder(id: id, displayPath: row[0].string, bookmark: row[1].blob, status: status),
            refreshBookmark: readable && probe?.stale == true
        )
    }

    @discardableResult
    public func markNeedsReconnect(displayPath: String) throws -> LinkedFolder? {
        let rows = try sql.query("SELECT id FROM links WHERE display_path = ?", [.text(displayPath)])
        guard let id = rows.first.flatMap({ FolderLinkID(rawValue: $0[0].string) }) else { return nil }
        return try applyProbe(id: id, probe: nil).folder
    }

    public func reconnectNotice() throws -> String? {
        let names = try linkedFolders()
            .filter { $0.status == .needsReconnect }
            .map { ($0.displayPath as NSString).lastPathComponent }
        guard !names.isEmpty else { return nil }
        return "Reconnect " + names.joined(separator: ", ")
    }

    /// The track this file became, if it was imported before. Asked before a file is copied,
    /// so picking a folder a second time does not copy what is already here.
    public func imported(relativePath: String, byteLength: Int64, modifiedAtMillis: Int64) throws -> TrackID? {
        let rows = try sql.query(
            """
            SELECT id, stored_name FROM tracks
            WHERE relative_path = ? AND byte_length = ? AND modified_millis = ? AND pending_partial IS NULL
            """,
            [.text(relativePath), .integer(byteLength), .integer(modifiedAtMillis)]
        )
        // One whose own file is gone is copied again.
        return rows.first.flatMap { files.exists($0[1].string) ? TrackID(rawValue: $0[0].string) : nil }
    }

    /// Tracks nothing is known about yet: no cover kept and none ruled out. Newest first.
    /// Reading a cover out of a file is slow, so it is not done while the library opens. The
    /// app reads these in the background and reports each with `settleArtwork`.
    public func artworkBacklog() throws -> [(id: TrackID, file: URL)] {
        let rows = try sql.query("""
            SELECT t.id, t.stored_name FROM tracks t
            LEFT JOIN artwork a ON a.track_id = t.id
            WHERE t.pending_partial IS NULL AND a.track_id IS NULL
            ORDER BY t.added_at DESC, t.relative_path
            """)
        return rows.compactMap { row in
            guard let id = TrackID(rawValue: row[0].string), files.exists(row[1].string) else { return nil }
            return (id, root.appendingPathComponent(row[1].string))
        }
    }

    /// Records what was found for a track: its cover, or that it has none.
    public func settleArtwork(_ artwork: EmbeddedArtwork?, for id: TrackID) throws {
        let known = try sql.query("SELECT id FROM tracks WHERE id = ? AND pending_partial IS NULL", [.text(id.rawValue)])
        guard !known.isEmpty else { return }
        rememberArtwork(artwork, id: id)
    }

    /// Records what a second reading of a track's file found: its cover, and its names where the
    /// track has been going by its file name. A name the tags gave before is never changed.
    /// Returns true when a name changed.
    @discardableResult
    public func settle(_ tags: AudioTags, for id: TrackID) throws -> Bool {
        let rows = try sql.query(
            """
            SELECT relative_path, title, artist, album, album_artist, disc, track_number
            FROM tracks WHERE id = ? AND pending_partial IS NULL
            """,
            [.text(id.rawValue)]
        )
        guard let row = rows.first else { return false }
        rememberArtwork(tags.artwork, id: id)
        // Genre and the compilation mark are only ever filled in where they were never read.
        let detailed = try settleDetails(tags, for: id)
        let path = row[0].string
        let unnamed = describeTrack(relativePath: path, tags: AudioTags())
        let named = describeTrack(relativePath: path, tags: tags)
        let title = row[1].string == unnamed.title ? named.title : row[1].string
        let artist = row[2].string == unnamed.artist ? named.artist : row[2].string
        let album = row[3].string == unnamed.album ? named.album : row[3].string
        let albumArtist = row[4].string.isEmpty ? named.albumArtist : row[4].string
        let disc = row[5].int == Int64(unnamed.disc) ? Int64(named.disc) : row[5].int
        let number = row[6].int == Int64(unnamed.trackNumber) ? Int64(named.trackNumber) : row[6].int
        guard title != row[1].string || artist != row[2].string || album != row[3].string
            || albumArtist != row[4].string || disc != row[5].int || number != row[6].int
        else { return detailed }
        try sql.run(
            "UPDATE tracks SET title = ?, artist = ?, album = ?, album_artist = ?, disc = ?, track_number = ? WHERE id = ?",
            [.text(title), .text(artist), .text(album), .text(albumArtist), .integer(disc), .integer(number), .text(id.rawValue)]
        )
        return true
    }

    /// The tracks a cover is kept for.
    public func tracksWithArtwork() throws -> Set<TrackID> {
        Set(try sql.query("SELECT track_id FROM artwork WHERE byte_length > 0").compactMap { TrackID(rawValue: $0[0].string) })
    }

    /// Whether a cover is kept for a track. Nil when its file has not been read for one yet.
    public func hasArtwork(_ id: TrackID) throws -> Bool? {
        let rows = try sql.query("SELECT byte_length FROM artwork WHERE track_id = ?", [.text(id.rawValue)])
        return rows.first.map { $0[0].int > 0 }
    }

    public func artwork(for id: TrackID) throws -> EmbeddedArtwork? {
        let rows = try sql.query("SELECT mime, byte_length FROM artwork WHERE track_id = ?", [.text(id.rawValue)])
        guard let row = rows.first, row[0].string != "none", row[1].int > 0 else { return nil }
        let url = artURL(rowID: id.rawValue)
        guard let data = try? Data(contentsOf: url), Int64(data.count) == row[1].int else { return nil }
        return EmbeddedArtwork(mime: row[0].string, bytes: data)
    }

    func recover() throws {
        let pending = try sql.query("SELECT id, stored_name, pending_partial FROM tracks WHERE pending_partial IS NOT NULL")
        var referenced: Set<String> = []
        for row in pending {
            let id = row[0].string
            let finalName = row[1].string
            let partial = row[2].string
            referenced.insert(partial)
            if files.exists(partial), !files.exists(finalName) {
                try files.promotePartial(name: partial, to: finalName)
                try sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", [.text(id)])
            } else if files.exists(finalName) {
                try files.remove(partial)
                try sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", [.text(id)])
            } else {
                try sql.run("DELETE FROM tracks WHERE id = ?", [.text(id)])
            }
        }
        if files.exists("incoming") {
            let incoming = root.appendingPathComponent("incoming", isDirectory: true)
            let names = (try? FileManager.default.contentsOfDirectory(atPath: incoming.path)) ?? []
            for name in names where !referenced.contains("incoming/\(name)") {
                try files.remove("incoming/\(name)")
            }
        }
        try removeUnreferencedFiles()
        try reconcileArtworkFiles()
        try trimArtwork()
    }

    /// A song's file that no row refers to is left from a delete that stopped halfway. It is not
    /// part of the library any more, so it is removed. Only the library's own folder is looked at.
    private func removeUnreferencedFiles() throws {
        let folder = root.appendingPathComponent("owned", isDirectory: true)
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: folder.path), !names.isEmpty else { return }
        let referenced = Set(try sql.query("SELECT stored_name FROM tracks").map { $0[0].string })
        for name in names where !name.hasPrefix(".") && !referenced.contains("owned/\(name)") {
            try files.remove("owned/\(name)")
        }
    }

    private func migrate() throws {
        try sql.execute("""
            CREATE TABLE IF NOT EXISTS tracks (
              id TEXT PRIMARY KEY NOT NULL,
              relative_path TEXT NOT NULL,
              byte_length INTEGER NOT NULL,
              modified_millis INTEGER NOT NULL,
              title TEXT NOT NULL,
              artist TEXT NOT NULL,
              album TEXT NOT NULL,
              album_artist TEXT NOT NULL,
              disc INTEGER NOT NULL,
              track_number INTEGER NOT NULL,
              format TEXT NOT NULL,
              stored_name TEXT NOT NULL,
              pending_partial TEXT,
              added_at INTEGER NOT NULL
            );
            """)
        try sql.execute("""
            CREATE UNIQUE INDEX IF NOT EXISTS tracks_fingerprint
            ON tracks(relative_path, byte_length, modified_millis);
            """)
        // Finds a file the library has under another path. Without it every import read every row.
        try sql.execute("CREATE INDEX IF NOT EXISTS tracks_size ON tracks(byte_length);")
        try sql.execute("""
            CREATE TABLE IF NOT EXISTS artwork (
              track_id TEXT PRIMARY KEY NOT NULL,
              byte_length INTEGER NOT NULL,
              mime TEXT NOT NULL,
              added_at INTEGER NOT NULL
            );
            """)
        try sql.execute("""
            CREATE TABLE IF NOT EXISTS links (
              id TEXT PRIMARY KEY NOT NULL,
              display_path TEXT NOT NULL UNIQUE,
              bookmark BLOB NOT NULL,
              status TEXT NOT NULL
            );
            """)
        try sql.execute("""
            CREATE TABLE IF NOT EXISTS meta (
              key TEXT PRIMARY KEY NOT NULL,
              value TEXT NOT NULL
            );
            """)
        // Added after the first release: NULL until the file has been read for them.
        let columns = Set(try sql.query("PRAGMA table_info(tracks)").map { $0[1].string })
        if !columns.contains("genre") { try sql.execute("ALTER TABLE tracks ADD COLUMN genre TEXT") }
        if !columns.contains("compilation") { try sql.execute("ALTER TABLE tracks ADD COLUMN compilation INTEGER") }
        let rows = try sql.query("SELECT value FROM meta WHERE key = 'schema'")
        if rows.isEmpty {
            try sql.run("INSERT INTO meta(key, value) VALUES('schema', '1')")
        } else if rows[0][0].string != "1" {
            throw LibraryError.corruptIndex
        }
        // Each time the reader learns to read more, the files it found no cover in are looked at
        // once more. 2: large covers and misnamed types. 3: M4A, WAV, AIFF, Ogg, and MP3 tags of
        // every kind, names included.
        let reader = try sql.query("SELECT value FROM meta WHERE key = 'art_reader'")
        if reader.first?.first?.string != "3" {
            try sql.run("DELETE FROM artwork WHERE mime = 'none'")
            try sql.run("INSERT INTO meta(key, value) VALUES('art_reader', '3') ON CONFLICT(key) DO UPDATE SET value = excluded.value")
        }
    }

    private func importOne(_ source: ImportSource, crashAt: CrashPoint?) throws -> ImportItemResult {
        let filename = (source.relativePath as NSString).lastPathComponent
        guard FileManager.default.isReadableFile(atPath: source.fileURL.path) else {
            throw ImportFailureReason.unreadable
        }
        let header = try readHeader(source.fileURL)
        guard let format = sniffFormat(header: header, filename: filename) else {
            throw ImportFailureReason.unsupportedType
        }
        let counted = try fileByteCount(source.fileURL)
        // An empty file with an audio name is not audio. Left in, it would be a track that can never play.
        guard counted > 0 else { throw ImportFailureReason.unreadable }
        let existing = try sql.query(
            "SELECT id, pending_partial, stored_name FROM tracks WHERE relative_path = ? AND byte_length = ? AND modified_millis = ?",
            [.text(source.relativePath), .integer(counted), .integer(source.modifiedAtMillis)]
        )
        if let row = existing.first {
            guard let id = TrackID(rawValue: row[0].string) else { throw LibraryError.corruptIndex }
            if row[1].optionalString != nil {
                try recover()
            }
            let settled = try sql.query("SELECT id, pending_partial FROM tracks WHERE id = ?", [.text(id.rawValue)])
            if let settledRow = settled.first, settledRow[1].optionalString == nil {
                let stored = row[2].string
                if files.exists(stored) { return .duplicate(id) }
                // Its file is gone. The new one takes its place, so playlists still find the song.
                let partialName = "incoming/\(id.rawValue).partial"
                guard try takeFile(source, as: partialName) == counted else {
                    try? files.remove(partialName)
                    throw ImportFailureReason.unreadable
                }
                try files.promotePartial(name: partialName, to: stored)
                return .added(id)
            }
        }
        // Read before the file moves: a staged copy is gone from where it was once it is taken.
        let tags = source.tags ?? readTags(file: source.fileURL)
        let described = describeTrack(relativePath: source.relativePath, tags: tags)
        // The same file under another path: a folder added again from the folder above it, or a
        // song that came in another way before. A cover it brings goes to a track that has none.
        if let id = try sameFile(byteLength: counted, described: described) {
            if tags.artwork != nil, try hasArtwork(id) != true { rememberArtwork(tags.artwork, id: id) }
            return .duplicate(id)
        }
        let id = mintID()
        let partialName = "incoming/\(id.rawValue).partial"
        let finalName = "owned/\(id.rawValue).\(format.rawValue)"
        let byteLength = try takeFile(source, as: partialName)
        if byteLength != counted {
            try? files.remove(partialName)
            throw ImportFailureReason.unreadable
        }
        if crashAt == .afterPartial { throw LibraryError.interrupted }
        let addedAt = Int64(Date().timeIntervalSince1970 * 1000)
        try sql.run(
            """
            INSERT INTO tracks(
              id, relative_path, byte_length, modified_millis, title, artist, album, album_artist,
              disc, track_number, format, stored_name, pending_partial, added_at, genre, compilation
            ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            [
                .text(id.rawValue), .text(source.relativePath), .integer(byteLength), .integer(source.modifiedAtMillis),
                .text(described.title), .text(described.artist), .text(described.album), .text(described.albumArtist),
                .integer(Int64(described.disc)), .integer(Int64(described.trackNumber)), .text(format.rawValue),
                .text(finalName), .text(partialName), .integer(addedAt),
                .text(described.genre), .integer(described.compilation ? 1 : 0),
            ]
        )
        if crashAt == .afterInsert { throw LibraryError.interrupted }
        try files.promotePartial(name: partialName, to: finalName)
        if crashAt == .afterPromote { throw LibraryError.interrupted }
        try sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", [.text(id.rawValue)])
        rememberArtwork(tags.artwork, id: id)
        return .added(id)
    }

    private func takeFile(_ source: ImportSource, as partialName: String) throws -> Int64 {
        source.staged
            ? try files.adoptPartial(from: source.fileURL, name: partialName)
            : try files.writePartial(from: source.fileURL, name: partialName)
    }

    /// The track the library already holds for a file at another path: one of the same size, with
    /// the same title, artist, album, disc and number as the file's tags describe. A track whose
    /// own file is gone does not count, so the new file can take its place.
    private func sameFile(byteLength: Int64, described: DescribedTrack) throws -> TrackID? {
        let rows = try sql.query(
            """
            SELECT id, stored_name FROM tracks
            WHERE byte_length = ? AND title = ? AND artist = ? AND album = ? AND disc = ? AND track_number = ?
              AND pending_partial IS NULL
            ORDER BY added_at
            """,
            [
                .integer(byteLength), .text(described.title), .text(described.artist), .text(described.album),
                .integer(Int64(described.disc)), .integer(Int64(described.trackNumber)),
            ]
        )
        for row in rows where files.exists(row[1].string) {
            if let id = TrackID(rawValue: row[0].string) { return id }
        }
        return nil
    }

    private func rememberArtwork(_ found: EmbeddedArtwork?, id: TrackID) {
        guard let found else {
            try? markNoArtwork(id)
            return
        }
        // Kept at the size the screen shows it. The file still holds the original.
        let artwork = shrunkCover(found)
        do {
            if try storeArtwork(artwork, for: id, addedAtMillis: nextArtworkTime()) == false {
                try markNoArtwork(id)
            }
        } catch {
            return
        }
    }

    private func nextArtworkTime() -> Int64 {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        artworkClock = max(artworkClock + 1, now)
        return artworkClock
    }

    private struct ArtRow {
        var id: String
        var bytes: Int64
    }

    private func artworkBytes(excluding id: String) throws -> Int64 {
        let rows = try sql.query(
            "SELECT COALESCE(SUM(byte_length), 0) FROM artwork WHERE track_id != ?",
            [.text(id)]
        )
        return rows.first?.first?.int ?? 0
    }

    private func oldestArtwork(excluding id: String) throws -> ArtRow? {
        let rows = try sql.query(
            """
            SELECT track_id, byte_length FROM artwork
            WHERE track_id != ? AND byte_length > 0
            ORDER BY added_at, track_id LIMIT 1
            """,
            [.text(id)]
        )
        return rows.first.map { ArtRow(id: $0[0].string, bytes: $0[1].int) }
    }

    private func markNoArtwork(_ id: TrackID) throws {
        let existing = try sql.query("SELECT track_id FROM artwork WHERE track_id = ?", [.text(id.rawValue)])
        if !existing.isEmpty { return }
        try sql.run(
            "INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, 0, 'none', ?)",
            [.text(id.rawValue), .integer(nextArtworkTime())]
        )
    }

    private func writeArtFile(_ data: Data, id: String) throws {
        let directory = root.appendingPathComponent("art", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let partial = directory.appendingPathComponent(id + ".partial")
        try data.write(to: partial, options: .atomic)
        let final = artURL(rowID: id)
        if FileManager.default.fileExists(atPath: final.path) {
            try FileManager.default.removeItem(at: final)
        }
        try FileManager.default.moveItem(at: partial, to: final)
    }

    private func artURL(rowID: String) -> URL {
        root.appendingPathComponent("art", isDirectory: true).appendingPathComponent(rowID)
    }

    private func deleteArtwork(id: String) throws {
        try sql.run("DELETE FROM artwork WHERE track_id = ?", [.text(id)])
        let file = artURL(rowID: id)
        if FileManager.default.fileExists(atPath: file.path) {
            try FileManager.default.removeItem(at: file)
        }
    }

    /// Makes room by dropping a cover. That it was let go is remembered: a track nothing is known
    /// about is read again at the next launch, and past the budget that would push out another
    /// cover, at every launch, without end.
    private func letGoOfArtwork(id: String) throws {
        try deleteArtwork(id: id)
        try sql.run("INSERT INTO artwork(track_id, byte_length, mime, added_at) VALUES(?, 0, 'let go', 0)", [.text(id)])
    }

    private func reconcileArtworkFiles() throws {
        let directory = root.appendingPathComponent("art", isDirectory: true)
        let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        let liveRows = try sql.query("SELECT id FROM tracks WHERE pending_partial IS NULL")
        let live = Set(liveRows.map { $0[0].string })
        for name in names where name.hasSuffix(".partial") {
            try? FileManager.default.removeItem(at: directory.appendingPathComponent(name))
        }
        for name in names where !name.hasSuffix(".partial") && !live.contains(name) {
            try deleteArtwork(id: name)
        }
        let artRows = try sql.query("SELECT track_id, byte_length FROM artwork")
        for row in artRows {
            let id = row[0].string
            if !live.contains(id) {
                try deleteArtwork(id: id)
                continue
            }
            if row[1].int > 0, !FileManager.default.fileExists(atPath: artURL(rowID: id).path) {
                try sql.run("DELETE FROM artwork WHERE track_id = ?", [.text(id)])
            }
        }
    }

    private func trimArtwork() throws {
        var used = try artworkBytes(excluding: "")
        while used > artworkBudget.totalBytes, let oldest = try oldestArtwork(excluding: "") {
            try letGoOfArtwork(id: oldest.id)
            used -= oldest.bytes
        }
    }

    private static func defaultMint() -> TrackID {
        TrackID(rawValue: UUID().uuidString.lowercased())!
    }

    private func readHeader(_ url: URL) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        return try handle.read(upToCount: 16) ?? Data()
    }

    private func fileByteCount(_ url: URL) throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.fileSizeKey])
        guard let size = values.fileSize else { throw ImportFailureReason.unreadable }
        return Int64(size)
    }
}
