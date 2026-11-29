import Foundation

protocol FileStaging {
    func writePartial(from source: URL, name: String) throws -> Int64
    func promotePartial(name: String, to finalName: String) throws
    func remove(_ relative: String) throws
    func exists(_ relative: String) -> Bool
    func byteCount(_ relative: String) -> Int64?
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

func streamCopy(from source: URL, to destination: URL) throws -> Int64 {
    let input = try FileHandle(forReadingFrom: source)
    defer { try? input.close() }
    _ = FileManager.default.createFile(atPath: destination.path, contents: nil)
    let output = try FileHandle(forWritingTo: destination)
    defer { try? output.close() }
    var total: Int64 = 0
    while true {
        let chunk = try input.read(upToCount: 1024 * 1024)
        guard let chunk, !chunk.isEmpty else { break }
        try output.write(contentsOf: chunk)
        total += Int64(chunk.count)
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
        if values?.isSymbolicLink == true {
            enumerator.skipDescendants()
            continue
        }
        if values?.isRegularFile == true, AudioFormat.from(extension: url.pathExtension) != nil {
            files.append(url)
        }
    }
    return files.sorted { $0.path < $1.path }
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
