import Foundation

public enum DemoCatalog {
    public static let records: [(id: String, title: String, artist: String, album: String, file: String, format: AudioFormat, duration: TimeInterval)] = [
        ("orbit", "Low Orbit", "Phase Index", "Soft Relay", "orbit.flac", .flac, 20.43),
        ("glass", "Glass Hours", "Sora Vale", "Crosslight", "glass.mp3", .mp3, 17.30),
        ("drift", "Cold Inlet", "North Array", "Tidal Forms", "drift.m4a", .m4a, 22.59),
    ]

    public static func tracks(audioDirectory: URL) -> [Track] {
        records.compactMap { record in
            guard let id = TrackID(rawValue: record.id) else { return nil }
            let url = audioDirectory.appendingPathComponent(record.file)
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize
            let exists = FileManager.default.fileExists(atPath: url.path)
            return Track(
                id: id,
                collection: .demo,
                relativePath: "Audio/\(record.file)",
                byteLength: Int64(size ?? 0),
                modifiedAtMillis: 0,
                title: record.title,
                artist: record.artist,
                album: record.album,
                albumArtist: record.artist,
                disc: 1,
                trackNumber: 0,
                format: record.format,
                folder: record.album,
                available: exists
            )
        }
    }

    public static func fileURL(id: TrackID, audioDirectory: URL) -> URL? {
        guard let record = records.first(where: { $0.id == id.rawValue }) else { return nil }
        let url = audioDirectory.appendingPathComponent(record.file)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }
}
