import Foundation

protocol FileStaging {
    func writePartial(from source: URL, name: String) throws -> Int64
    /// Takes a file that was copied for this import already, instead of copying it again.
    func adoptPartial(from source: URL, name: String) throws -> Int64
    func promotePartial(name: String, to finalName: String) throws
    func remove(_ relative: String) throws
    func exists(_ relative: String) -> Bool
    func byteCount(_ relative: String) -> Int64?
}

extension FileStaging {
    func adoptPartial(from source: URL, name: String) throws -> Int64 {
        let count = try writePartial(from: source, name: name)
        try? FileManager.default.removeItem(at: source)
        return count
    }
}

struct POSIXFileStaging: FileStaging {
    let root: URL

    func writePartial(from source: URL, name: String) throws -> Int64 {
        let destination = url(name)
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        if FileManager.default.fileExists(atPath: destination.path) {
            try FileManager.default.removeItem(at: destination)
        }
        let count = try streamCopy(from: source, to: destination)
        let handle = try FileHandle(forWritingTo: destination)
        try handle.synchronize()
        try handle.close()
        return count
    }

    /// A rename when the copy is on the same volume, which it is for the app's own scratch folder.
    func adoptPartial(from source: URL, name: String) throws -> Int64 {
        let destination = url(name)
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        if FileManager.default.fileExists(atPath: destination.path) {
            try FileManager.default.removeItem(at: destination)
        }
        try FileManager.default.moveItem(at: source, to: destination)
        guard let count = byteCount(name) else { throw ImportFailureReason.unreadable }
        return count
    }

    func promotePartial(name: String, to finalName: String) throws {
        let source = url(name)
        let destination = url(finalName)
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        if FileManager.default.fileExists(atPath: destination.path) {
            try FileManager.default.removeItem(at: destination)
        }
        try FileManager.default.moveItem(at: source, to: destination)
    }

    func remove(_ relative: String) throws {
        let target = url(relative)
        if FileManager.default.fileExists(atPath: target.path) {
            try FileManager.default.removeItem(at: target)
        }
    }

    func exists(_ relative: String) -> Bool {
        FileManager.default.fileExists(atPath: url(relative).path)
    }

    func byteCount(_ relative: String) -> Int64? {
        let values = try? url(relative).resourceValues(forKeys: [.fileSizeKey])
        if let size = values?.fileSize { return Int64(size) }
        return nil
    }

    private func url(_ relative: String) -> URL {
        root.appendingPathComponent(relative)
    }
}

/// Runs `body` with a pool of its own, so what it leaves behind is freed when it returns
/// and not when the caller's run loop next turns.
func drained<T>(_ body: () throws -> T) rethrows -> T {
    #if canImport(ObjectiveC)
    return try autoreleasepool(invoking: body)
    #else
    return try body()
    #endif
}

/// Copies a file a piece at a time. A copy that fails takes away what it had written, which on a
/// full phone is room the next song may need.
func streamCopy(from source: URL, to destination: URL) throws -> Int64 {
    do {
        return try copyBytes(from: source, to: destination)
    } catch {
        try? FileManager.default.removeItem(at: destination)
        throw error
    }
}

private func copyBytes(from source: URL, to destination: URL) throws -> Int64 {
    let input = try FileHandle(forReadingFrom: source)
    defer { try? input.close() }
    _ = FileManager.default.createFile(atPath: destination.path, contents: nil)
    let output = try FileHandle(forWritingTo: destination)
    defer { try? output.close() }
    var total: Int64 = 0
    var more = true
    while more {
        // One megabyte is alive at a time. Without the pool every chunk of every file stayed
        // until the caller was done, and a selection of large files ran the app out of memory.
        try drained {
            guard let chunk = try input.read(upToCount: 1024 * 1024), !chunk.isEmpty else {
                more = false
                return
            }
            try output.write(contentsOf: chunk)
            total += Int64(chunk.count)
        }
    }
    return total
}

/// Where one import, album kept or folder added puts its copies: a folder of its own inside the
/// app's scratch folder, made when the first copy is written. Each removes only its own when it is
/// done. They used to share one, and a Files import ending removed the song an album being kept
/// had just downloaded. The whole scratch folder is emptied at launch, when nothing is at work.
public func newScratchFolder(within root: URL) -> URL {
    root.appendingPathComponent(UUID().uuidString, isDirectory: true)
}

public func stageCopy(of fileURL: URL, into directory: URL) throws -> URL {
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    let destination = directory.appendingPathComponent(UUID().uuidString + ".partial")
    _ = try streamCopy(from: fileURL, to: destination)
    let handle = try FileHandle(forWritingTo: destination)
    try handle.synchronize()
    try handle.close()
    return destination
}

public func audioFiles(in directory: URL) -> [URL] {
    regularFiles(in: directory) { AudioFormat.from(extension: $0) != nil }
}

/// The M3U playlists in a folder and the folders inside it.
public func playlistFiles(in directory: URL) -> [URL] {
    regularFiles(in: directory, where: isPlaylistFile)
}

/// Whether a file's ending is a playlist's.
public func isPlaylistFile(_ ending: String) -> Bool {
    ["m3u", "m3u8"].contains(ending.lowercased())
}

private func regularFiles(in directory: URL, where wanted: (String) -> Bool) -> [URL] {
    let keys: Set<URLResourceKey> = [.isRegularFileKey, .isSymbolicLinkKey]
    guard let enumerator = FileManager.default.enumerator(
        at: directory,
        includingPropertiesForKeys: Array(keys),
        options: [.skipsHiddenFiles, .skipsPackageDescendants]
    ) else { return [] }
    var files: [URL] = []
    for case let url as URL in enumerator {
        let values = try? url.resourceValues(forKeys: keys)
        if values?.isSymbolicLink == true { continue }
        if values?.isRegularFile == true, wanted(url.pathExtension) { files.append(url) }
    }
    return files.sorted { $0.path < $1.path }
}

/// One audio file inside something the listener picked.
public struct PickedFile: Equatable, Sendable {
    public var fileURL: URL
    public var relativePath: String
    public var modifiedAtMillis: Int64
    public var byteLength: Int64

    public init(fileURL: URL, relativePath: String, modifiedAtMillis: Int64, byteLength: Int64) {
        self.fileURL = fileURL
        self.relativePath = relativePath
        self.modifiedAtMillis = modifiedAtMillis
        self.byteLength = byteLength
    }
}

public struct PickedSelection: Equatable, Sendable {
    public var isFolder: Bool
    public var files: [PickedFile]
}

/// What a picked file or folder holds, in the order it is imported. Nil when nothing is there.
public func pickedFiles(at url: URL) -> PickedSelection? {
    var isDirectory: ObjCBool = false
    guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDirectory) else { return nil }
    let folder = isDirectory.boolValue
    let files = (folder ? audioFiles(in: url) : [url]).map { file -> PickedFile in
        let values = try? file.resourceValues(forKeys: [.contentModificationDateKey, .fileSizeKey])
        let modified = (values?.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000
        return PickedFile(
            fileURL: file,
            relativePath: folder ? libraryRelativePath(root: url, file: file) : file.lastPathComponent,
            modifiedAtMillis: Int64(modified),
            byteLength: Int64(values?.fileSize ?? 0)
        )
    }
    return PickedSelection(isFolder: folder, files: files)
}

let pictureEndings: Set<String> = ["jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "avif"]

/// The folders inside an album folder that may hold its scans.
public let scanFolderNames: Set<String> = ["artwork", "art", "cover", "covers", "scans", "scan", "images", "album art", "folder art"]

/// The picture an album folder carries beside its songs: cover.jpg, folder.jpg and the many
/// ways those are spelled. A folder holding exactly one picture is taken to mean that one.
public func folderCover(in directory: URL) -> URL? {
    let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
    return folderCoverName(among: names, folder: directory.lastPathComponent).map { directory.appendingPathComponent($0) }
}

/// The same choice as `folderCover(in:)`, made from the names in a folder wherever it is: on
/// the phone, or on a server that lists them.
public func folderCoverName(among names: [String], folder: String) -> String? {
    let pictures = names.filter { name in
        !name.hasPrefix(".") && pictureEndings.contains((name as NSString).pathExtension.lowercased())
    }.sorted()
    func stem(_ name: String) -> String { (name as NSString).deletingPathExtension.lowercased() }
    for wanted in ["cover", "folder", "front", "album", "albumart", "artwork"] {
        if let match = pictures.first(where: { stem($0) == wanted }) { return match }
    }
    let album = SongIndex.words(folder)
    let others: Set<String> = ["back", "rear", "inside", "inlay", "inner", "booklet", "disc", "disk", "cd", "label", "spine", "tray", "matrix", "small", "thumb"]
    let clean = pictures.filter { name in !SongIndex.words(stem(name)).contains { others.contains($0) } }
    // "Artist - Album (Front)", "cover_large", "AlbumArt_{...}_Large", or the album's own name.
    for part in ["front", "cover", "folder", "albumart", "album art", "artwork"] {
        if let match = clean.first(where: { stem($0).contains(part) }) { return match }
    }
    if !album.isEmpty, let match = clean.first(where: { SongIndex.words(stem($0)) == album }) {
        return match
    }
    return pictures.count == 1 ? pictures[0] : nil
}

/// The folders to look in for a song's cover, nearest first: its own, and for one disc of an
/// album the album's folder above it, never above `root`. Paths are the server's, split by "/".
public func coverFolders(forFile path: String, within root: String) -> [String] {
    var parts = path.split(separator: "/").map(String.init)
    let top = root.split(separator: "/").map(String.init)
    guard !parts.isEmpty else { return [] }
    parts.removeLast()
    var folders: [String] = []
    while true {
        folders.append(parts.joined(separator: "/"))
        guard let name = parts.last, isDiscFolder(name), parts.count > top.count, Array(parts.prefix(top.count)) == top else { break }
        parts.removeLast()
    }
    return folders
}

/// True for a folder that is one disc of an album: "CD1", "Disc 2", "Disk 01", "Side A".
func isDiscFolder(_ name: String) -> Bool {
    name.range(of: #"^(cd|disc|disk|dvd|lp|vinyl|side)[ ._-]*([0-9]{1,2}|[a-h])$"#, options: [.regularExpression, .caseInsensitive]) != nil
}

/// The cover lying nearest a song, inside the folder that was picked: beside the song, in a
/// folder of scans there, or, for one disc of an album, beside and in the album's folder.
public func folderArtwork(for file: URL, within root: URL) -> EmbeddedArtwork? {
    var directory = file.deletingLastPathComponent().standardizedFileURL
    let top = root.standardizedFileURL.path
    while true {
        if let found = folderArtwork(in: directory) { return found }
        guard isDiscFolder(directory.lastPathComponent), directory.path != top, directory.path.hasPrefix(top + "/") else { return nil }
        directory.deleteLastPathComponent()
    }
}

/// The cover an album folder carries, as a picture, from the folder itself or a folder of scans
/// in it. Nil when there is none, or when a file with a cover's name is not a picture.
public func folderArtwork(in directory: URL) -> EmbeddedArtwork? {
    func read(_ file: URL?) -> EmbeddedArtwork? {
        guard let file, let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size > 0, size < EmbeddedArtwork.maxBytes,
              let bytes = try? Data(contentsOf: file), EmbeddedArtwork.kind(of: bytes) != nil
        else { return nil }
        return EmbeddedArtwork(mime: "", bytes: bytes)
    }
    if let found = read(folderCover(in: directory)) { return found }
    let names = ((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []).sorted()
    for name in names where scanFolderNames.contains(name.lowercased()) {
        if let found = read(folderCover(in: directory.appendingPathComponent(name, isDirectory: true))) { return found }
    }
    return nil
}

public func libraryRelativePath(root: URL, file: URL) -> String {
    let rootParts = root.standardizedFileURL.resolvingSymlinksInPath().pathComponents
    let fileParts = file.standardizedFileURL.resolvingSymlinksInPath().pathComponents
    let suffix: [String]
    if fileParts.starts(with: rootParts) {
        suffix = Array(fileParts.dropFirst(rootParts.count))
    } else {
        suffix = [file.lastPathComponent]
    }
    let pieces = [root.lastPathComponent] + suffix
    return pieces.joined(separator: "/")
}

public func importFailure(for error: Error) -> ImportFailureReason {
    if let reason = error as? ImportFailureReason { return reason }
    if let posix = error as? POSIXError, posix.code == .ENOSPC { return .noSpace }
    let nsError = error as NSError
    if nsError.domain == NSPOSIXErrorDomain, nsError.code == Int(POSIXError.ENOSPC.rawValue) { return .noSpace }
    // Foundation says it in its own words, with the system's error underneath.
    if nsError.domain == NSCocoaErrorDomain, nsError.code == CocoaError.fileWriteOutOfSpace.rawValue { return .noSpace }
    if let cause = nsError.userInfo[NSUnderlyingErrorKey] as? NSError, cause != nsError { return importFailure(for: cause) }
    return .unreadable
}

public func stagingFailure(filename: String, error: Error) -> ImportItemResult {
    .failed(filename: filename, reason: importFailure(for: error))
}

@discardableResult
public func withScopedAccess<T>(
    start: () -> Bool,
    stop: () -> Void,
    body: () throws -> T
) rethrows -> T? {
    guard start() else { return nil }
    defer { stop() }
    return try body()
}

struct ThrowingStaging: FileStaging {
    let base: POSIXFileStaging
    var failWrites: Bool

    func writePartial(from source: URL, name: String) throws -> Int64 {
        if failWrites { throw POSIXError(.ENOSPC) }
        return try base.writePartial(from: source, name: name)
    }

    func promotePartial(name: String, to finalName: String) throws {
        try base.promotePartial(name: name, to: finalName)
    }

    func remove(_ relative: String) throws { try base.remove(relative) }
    func exists(_ relative: String) -> Bool { base.exists(relative) }
    func byteCount(_ relative: String) -> Int64? { base.byteCount(relative) }
}
