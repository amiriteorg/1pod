import Foundation
import XCTest
@testable import OnePodCore

enum Fixture {
    static var root: URL {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { url.deleteLastPathComponent() }
        return url
    }

    static var audio: URL { root.appendingPathComponent("Assets/Audio") }

    static func makeRoot() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("1pod-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
}

final class ManualEngine: PlaybackEngine {
    var isPlaying = false
    var position: TimeInterval = 0
    var duration: TimeInterval = 30
    var loadedURL: URL?

    func load(_ url: URL) throws {
        loadedURL = url
        position = 0
        isPlaying = false
    }

    func play() { isPlaying = true }
    func pause() { isPlaying = false }
    func seek(to time: TimeInterval) { position = time }
}

func sampleTrack(id: String, title: String = "Song", album: String = "Album", artist: String = "Artist", disc: Int = 1, number: Int = 1, folder: String = "Album") -> Track {
    Track(
        id: TrackID(rawValue: id)!,
        collection: .owned,
        relativePath: "\(folder)/\(title).mp3",
        byteLength: 10,
        modifiedAtMillis: 1,
        title: title,
        artist: artist,
        album: album,
        albumArtist: artist,
        disc: disc,
        trackNumber: number,
        format: .mp3,
        folder: folder,
        available: true
    )
}
