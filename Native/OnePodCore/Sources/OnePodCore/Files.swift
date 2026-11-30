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

func streamCopy(from source: URL, to destination: URL) throws -> Int64 {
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
        if values?.isRegularFile == true, AudioFormat.from(extension: url.pathExtension) != nil {
            files.append(url)
        }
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

/// The picture an album folder carries beside its songs: cover.jpg, folder.jpg and the like.
/// A folder holding exactly one picture is taken to mean that one.
public func folderCover(in directory: URL) -> URL? {
    let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
    let pictures = names.filter { name in
        !name.hasPrefix(".") && ["jpg", "jpeg", "png", "webp"].contains((name as NSString).pathExtension.lowercased())
    }.sorted()
    let wanted = ["cover", "folder", "front", "album", "albumart", "albumartsmall", "artwork"]
    for stem in wanted {
        if let match = pictures.first(where: { ($0 as NSString).deletingPathExtension.lowercased() == stem }) {
            return directory.appendingPathComponent(match)
        }
    }
    return pictures.count == 1 ? directory.appendingPathComponent(pictures[0]) : nil
}

/// The cover an album folder carries, as a picture. Nil when there is none, or when the file
/// with a cover's name is not a picture or is too large to be one.
public func folderArtwork(in directory: URL) -> EmbeddedArtwork? {
    guard let file = folderCover(in: directory),
          let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize,
          size > 0, size < EmbeddedArtwork.maxBytes,
          let bytes = try? Data(contentsOf: file), EmbeddedArtwork.kind(of: bytes) != nil
    else { return nil }
    return EmbeddedArtwork(mime: "", bytes: bytes)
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
