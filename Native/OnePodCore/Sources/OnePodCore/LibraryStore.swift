import Foundation

public final class LibraryStore {
    public let root: URL
    private let sql: SQL
    private let files: FileStaging
    private let mintID: () -> TrackID

    public convenience init(root: URL) throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("incoming", isDirectory: true), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("owned", isDirectory: true), withIntermediateDirectories: true)
        let staging = POSIXFileStaging(root: root)
        try self.init(root: root, files: staging, mintID: LibraryStore.defaultMint)
    }

    init(root: URL, files: FileStaging, mintID: @escaping () -> TrackID) throws {
        self.root = root
        self.files = files
        self.mintID = mintID
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        self.sql = try SQL(path: root.appendingPathComponent("index.sqlite").path)
        try migrate()
        try recover()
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
            } catch let reason as ImportFailureReason {
                results.append(.failed(filename: filename, reason: reason))
            } catch let error as POSIXError where error.code == .ENOSPC {
                results.append(.failed(filename: filename, reason: .noSpace))
            } catch {
                results.append(.failed(filename: filename, reason: .unreadable))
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
                   disc, track_number, format, stored_name, pending_partial
            FROM tracks
            ORDER BY added_at, relative_path
            """)
        return try rows.compactMap { row in
            guard row.count == 13, let id = TrackID(rawValue: row[0].string), let format = AudioFormat(rawValue: row[10].string) else {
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
                available: available
            )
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
        try sql.execute("""
            CREATE TABLE IF NOT EXISTS meta (
              key TEXT PRIMARY KEY NOT NULL,
              value TEXT NOT NULL
            );
            """)
        let rows = try sql.query("SELECT value FROM meta WHERE key = 'schema'")
        if rows.isEmpty {
            try sql.run("INSERT INTO meta(key, value) VALUES('schema', '1')")
        } else if rows[0][0].string != "1" {
            throw LibraryError.corruptIndex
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
                return .duplicate(id)
            }
        }
        let id = mintID()
        let partialName = "incoming/\(id.rawValue).partial"
        let finalName = "owned/\(id.rawValue).\(format.rawValue)"
        let byteLength: Int64
        do {
            byteLength = try files.writePartial(from: source.fileURL, name: partialName)
        } catch let error as POSIXError where error.code == .ENOSPC {
            throw ImportFailureReason.noSpace
        }
        if byteLength != counted {
            try? files.remove(partialName)
            throw ImportFailureReason.unreadable
        }
        if crashAt == .afterPartial { throw LibraryError.interrupted }
        let prefix = try readPrefix(source.fileURL)
        let tags = readTags(prefix: prefix)
        let described = describeTrack(relativePath: source.relativePath, tags: tags)
        let addedAt = Int64(Date().timeIntervalSince1970 * 1000)
        try sql.run(
            """
            INSERT INTO tracks(
              id, relative_path, byte_length, modified_millis, title, artist, album, album_artist,
              disc, track_number, format, stored_name, pending_partial, added_at
            ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            [
                .text(id.rawValue), .text(source.relativePath), .integer(byteLength), .integer(source.modifiedAtMillis),
                .text(described.title), .text(described.artist), .text(described.album), .text(described.albumArtist),
                .integer(Int64(described.disc)), .integer(Int64(described.trackNumber)), .text(format.rawValue),
                .text(finalName), .text(partialName), .integer(addedAt),
            ]
        )
        if crashAt == .afterInsert { throw LibraryError.interrupted }
        try files.promotePartial(name: partialName, to: finalName)
        if crashAt == .afterPromote { throw LibraryError.interrupted }
        try sql.run("UPDATE tracks SET pending_partial = NULL WHERE id = ?", [.text(id.rawValue)])
        return .added(id)
    }

    private static func defaultMint() -> TrackID {
        TrackID(rawValue: UUID().uuidString.lowercased())!
    }

    private func readHeader(_ url: URL) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        return try handle.read(upToCount: 16) ?? Data()
    }

    private func readPrefix(_ url: URL) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        return try handle.read(upToCount: 4 * 1024 * 1024) ?? Data()
    }

    private func fileByteCount(_ url: URL) throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.fileSizeKey])
        guard let size = values.fileSize else { throw ImportFailureReason.unreadable }
        return Int64(size)
    }
}
