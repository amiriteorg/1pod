import Foundation

/// Covers fetched from a server, kept on the phone so they are not fetched again each time the app
/// opens. Each is kept under a name, such as the folder it was found for, with a mark that says
/// which picture on the server it came from: when the mark no longer matches, it is fetched again.
public struct KeptCovers: Sendable {
    public let directory: URL

    public init(directory: URL) {
        self.directory = directory
    }

    /// The cover kept under a name, or nil when there is none or it is not a picture.
    public func picture(_ name: String) -> EmbeddedArtwork? {
        guard let bytes = try? Data(contentsOf: file(name, "cover")) else { return nil }
        return EmbeddedArtwork(mime: "", bytes: bytes)
    }

    /// The mark the cover under a name was kept with.
    public func mark(_ name: String) -> String? {
        (try? Data(contentsOf: file(name, "mark"))).map { String(decoding: $0, as: UTF8.self) }
    }

    /// Keeps a cover. The mark is written last, so a cover written halfway is never taken as current.
    public func keep(_ art: EmbeddedArtwork, mark: String, as name: String) {
        try? FileManager.default.removeItem(at: file(name, "mark"))
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        guard (try? art.bytes.write(to: file(name, "cover"), options: .atomic)) != nil else { return }
        try? Data(mark.utf8).write(to: file(name, "mark"), options: .atomic)
    }

    public func forget(_ name: String) {
        try? FileManager.default.removeItem(at: file(name, "mark"))
        try? FileManager.default.removeItem(at: file(name, "cover"))
    }

    /// Only hex from the name reaches the file system.
    private func file(_ name: String, _ kind: String) -> URL {
        directory.appendingPathComponent(stableName(name) + "." + kind)
    }
}
