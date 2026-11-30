import Foundation
#if canImport(ImageIO)
import ImageIO
#endif

public struct EmbeddedArtwork: Equatable, Sendable {
    /// The largest picture read out of a file. What is kept for the menus is far smaller: see `shrunkCover`.
    public static let maxBytes = 20_000_000
    public var mime: String
    public var bytes: Data

    public init?(mime: String, bytes: Data) {
        guard bytes.count < Self.maxBytes else { return nil }
        // Taggers write "image/jpg", "JPG", or nothing at all. The picture's own first bytes say what it is.
        let declared = mime.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard let kind = Self.kind(of: bytes) ?? (Self.allowed.contains(declared) ? declared : nil) else { return nil }
        self.mime = kind
        self.bytes = bytes
    }

    private static let allowed: Set<String> = ["image/jpeg", "image/png", "image/webp", "image/gif"]

    static func kind(of bytes: Data) -> String? {
        let head = [UInt8](bytes.prefix(12))
        if head.starts(with: [0xFF, 0xD8, 0xFF]) { return "image/jpeg" }
        if head.starts(with: [0x89, 0x50, 0x4E, 0x47]) { return "image/png" }
        if head.starts(with: [0x47, 0x49, 0x46, 0x38]) { return "image/gif" }
        if head.count >= 12, head[0..<4].elementsEqual([0x52, 0x49, 0x46, 0x46]), head[8..<12].elementsEqual([0x57, 0x45, 0x42, 0x50]) {
            return "image/webp"
        }
        return nil
    }
}

/// A cover made small enough to keep one for every song: scaled to fit `maxPixel` and saved as
/// a JPEG. A picture that is small already is handed back untouched, and so is anything that
/// cannot be read as a picture.
public func shrunkCover(_ artwork: EmbeddedArtwork, maxPixel: Int = 600) -> EmbeddedArtwork {
    #if canImport(ImageIO)
    guard let source = CGImageSourceCreateWithData(artwork.bytes as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
          let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
          let width = properties[kCGImagePropertyPixelWidth] as? Int,
          let height = properties[kCGImagePropertyPixelHeight] as? Int
    else { return artwork }
    if max(width, height) <= maxPixel, artwork.bytes.count <= 200_000 { return artwork }
    let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceThumbnailMaxPixelSize: maxPixel,
        kCGImageSourceShouldCacheImmediately: true,
    ]
    let out = NSMutableData()
    guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
          let destination = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)
    else { return artwork }
    CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
    guard CGImageDestinationFinalize(destination),
          let small = EmbeddedArtwork(mime: "image/jpeg", bytes: out as Data),
          small.bytes.count < artwork.bytes.count
    else { return artwork }
    return small
    #else
    return artwork
    #endif
}

public struct AudioTags: Equatable, Sendable {
    public var title: String?
    public var artist: String?
    public var album: String?
    public var albumArtist: String?
    public var disc: Int?
    public var trackNumber: Int?
    public var artwork: EmbeddedArtwork?

    public init(
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        albumArtist: String? = nil,
        disc: Int? = nil,
        trackNumber: Int? = nil,
        artwork: EmbeddedArtwork? = nil
    ) {
        self.title = title
        self.artist = artist
        self.album = album
        self.albumArtist = albumArtist
        self.disc = disc
        self.trackNumber = trackNumber
        self.artwork = artwork
    }
}

public func sniffFormat(header: Data, filename: String) -> AudioFormat? {
    if header.count >= 4 {
        if header.starts(with: Data("fLaC".utf8)) { return .flac }
        if header.starts(with: Data("ID3".utf8)) { return .mp3 }
        if header.starts(with: Data("OggS".utf8)) { return .ogg }
        if header.starts(with: Data("RIFF".utf8)), header.count >= 12, header[8..<12].elementsEqual(Data("WAVE".utf8)) {
            return .wav
        }
        if header.starts(with: Data("FORM".utf8)), header.count >= 12 {
            let kind = header[8..<12]
            if kind.elementsEqual(Data("AIFF".utf8)) || kind.elementsEqual(Data("AIFC".utf8)) { return .aiff }
        }
        if header.count >= 8, header[4..<8].elementsEqual(Data("ftyp".utf8)) { return .m4a }
        if header.count >= 2, header[0] == 0xFF, (header[1] & 0xE0) == 0xE0 { return .mp3 }
    }
    return AudioFormat.from(extension: (filename as NSString).pathExtension)
}

public func readTags(prefix: Data) -> AudioTags {
    parseTags([UInt8](prefix.prefix(4 * 1024 * 1024)))
}

/// The most of a file that is read to find its tags.
private let tagReadLimit = 24 * 1024 * 1024

/// Reads a file's tags however far into it they reach, and nothing past them. A prefix of
/// fixed length loses a large cover, and with it anything written after the cover.
public func readTags(file: URL) -> AudioTags {
    guard let handle = try? FileHandle(forReadingFrom: file) else { return AudioTags() }
    defer { try? handle.close() }
    guard let head = try? handle.read(upToCount: 16) else { return AudioTags() }
    let start = [UInt8](head)
    var length = 0
    if start.count >= 10, ascii(start, 0, 3) == "ID3" {
        length = 10 + synchsafe(start, 6)
    } else if start.count >= 4, ascii(start, 0, 4) == "fLaC" {
        length = flacMetadataLength(handle)
    }
    guard length > 0, (try? handle.seek(toOffset: 0)) != nil,
          let data = try? handle.read(upToCount: min(length, tagReadLimit))
    else { return AudioTags() }
    return parseTags([UInt8](data))
}

/// Where a FLAC file's metadata ends, found by walking its block headers.
private func flacMetadataLength(_ handle: FileHandle) -> Int {
    var position: UInt64 = 4
    while position < UInt64(tagReadLimit) {
        guard (try? handle.seek(toOffset: position)) != nil,
              let header = try? handle.read(upToCount: 4), header.count == 4
        else { break }
        let bytes = [UInt8](header)
        position += 4 + UInt64((Int(bytes[1]) << 16) | (Int(bytes[2]) << 8) | Int(bytes[3]))
        if bytes[0] & 0x80 != 0 { break }
    }
    return Int(min(position, UInt64(tagReadLimit)))
}

private func parseTags(_ bytes: [UInt8]) -> AudioTags {
    if bytes.count >= 8, ascii(bytes, 4, 8) == "ftyp" { return AudioTags() }
    if bytes.count >= 4, ascii(bytes, 0, 4) == "fLaC" { return readFLAC(bytes) }
    if bytes.count >= 10, ascii(bytes, 0, 3) == "ID3", (bytes[5] & 0xC0) == 0 {
        if bytes[3] == 3 || bytes[3] == 4 { return readID3(bytes) }
        if bytes[3] == 2 { return readID3v22(bytes) }
    }
    return AudioTags()
}

/// The front cover wins. Without one, the first picture in the file is used.
private func keep(_ found: (kind: UInt8, art: EmbeddedArtwork), _ tags: inout AudioTags, _ held: inout UInt8?) {
    if held == nil || (found.kind == 3 && held != 3) {
        tags.artwork = found.art
        held = found.kind
    }
}

public struct DescribedTrack: Equatable, Sendable {
    public var title: String
    public var artist: String
    public var album: String
    public var albumArtist: String
    public var disc: Int
    public var trackNumber: Int
    public var folder: String
}

public func describeTrack(relativePath: String, tags: AudioTags) -> DescribedTrack {
    let filename = (relativePath as NSString).lastPathComponent
    let stem = (filename as NSString).deletingPathExtension
    let folder: String
    if relativePath.contains("/") {
        folder = (relativePath as NSString).deletingLastPathComponent
    } else {
        folder = "Loose files"
    }
    let album: String
    if let tagged = tags.album, !tagged.isEmpty {
        album = tagged
    } else if folder == "Loose files" {
        album = "Loose files"
    } else {
        album = (folder as NSString).lastPathComponent
    }
    return DescribedTrack(
        title: nonEmpty(tags.title) ?? stem,
        artist: nonEmpty(tags.artist) ?? "Unknown artist",
        album: album,
        albumArtist: nonEmpty(tags.albumArtist) ?? "",
        disc: tags.disc ?? 1,
        trackNumber: tags.trackNumber ?? 0,
        folder: folder
    )
}

public func groupAlbums(_ tracks: [Track]) -> [Album] {
    var buckets: [AlbumKey: [Track]] = [:]
    var order: [AlbumKey] = []
    for track in tracks {
        let key = AlbumKey(artist: track.groupingArtist, title: track.album)
        if buckets[key] == nil {
            order.append(key)
            buckets[key] = []
        }
        buckets[key, default: []].append(track)
    }
    let albums = order.map { key -> Album in
        let songs = (buckets[key] ?? []).sorted { lhs, rhs in
            if lhs.disc != rhs.disc { return lhs.disc < rhs.disc }
            if lhs.trackNumber != rhs.trackNumber { return lhs.trackNumber < rhs.trackNumber }
            return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
        }
        return Album(key: key, title: key.title, artist: key.artist, tracks: songs)
    }
    return albums.sorted { lhs, rhs in
        if lhs.artist != rhs.artist {
            return lhs.artist.localizedStandardCompare(rhs.artist) == .orderedAscending
        }
        return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
    }
}

private func nonEmpty(_ value: String?) -> String? {
    guard let value else { return nil }
    let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? nil : trimmed
}

private func ascii(_ bytes: [UInt8], _ start: Int, _ end: Int) -> String {
    guard start >= 0, end <= bytes.count, start < end else { return "" }
    return String(bytes: bytes[start..<end], encoding: .ascii) ?? ""
}

private func leadingInt(_ value: String) -> Int? {
    let digits = value.prefix { $0.isNumber }
    return Int(digits)
}

private func readID3(_ bytes: [UInt8]) -> AudioTags {
    var tags = AudioTags()
    var pictureKind: UInt8?
    let version = bytes[3]
    let tagEnd = min(bytes.count, 10 + synchsafe(bytes, 6))
    let names: [String: WritableKeyPath<AudioTags, String?>] = [
        "TIT2": \.title,
        "TPE1": \.artist,
        "TALB": \.album,
        "TPE2": \.albumArtist,
    ]
    var position = 10
    while position + 10 <= tagEnd {
        let id = ascii(bytes, position, position + 4)
        let length = version == 4 ? synchsafe(bytes, position + 4) : uint32(bytes, position + 4)
        let start = position + 10
        let end = start + length
        if id.count != 4 || !id.allSatisfy({ $0.isLetter || $0.isNumber }) || length < 1 || end > tagEnd {
            break
        }
        if let key = names[id] {
            tags[keyPath: key] = decodeID3Text(bytes, start, end)
        } else if id == "TRCK" {
            tags.trackNumber = leadingInt(decodeID3Text(bytes, start, end))
        } else if id == "TPOS" {
            tags.disc = leadingInt(decodeID3Text(bytes, start, end))
        } else if id == "APIC", let picture = decodeAPIC(bytes, start, end) {
            keep(picture, &tags, &pictureKind)
        }
        position = end
    }
    return tags
}

/// The older layout: three-letter frame names and three-byte lengths. iTunes wrote it for years.
private func readID3v22(_ bytes: [UInt8]) -> AudioTags {
    var tags = AudioTags()
    var pictureKind: UInt8?
    let tagEnd = min(bytes.count, 10 + synchsafe(bytes, 6))
    let names: [String: WritableKeyPath<AudioTags, String?>] = [
        "TT2": \.title,
        "TP1": \.artist,
        "TAL": \.album,
        "TP2": \.albumArtist,
    ]
    var position = 10
    while position + 6 <= tagEnd {
        let id = ascii(bytes, position, position + 3)
        let length = (Int(bytes[position + 3]) << 16) | (Int(bytes[position + 4]) << 8) | Int(bytes[position + 5])
        let start = position + 6
        let end = start + length
        if id.count != 3 || !id.allSatisfy({ $0.isLetter || $0.isNumber }) || length < 1 || end > tagEnd {
            break
        }
        if let key = names[id] {
            tags[keyPath: key] = decodeID3Text(bytes, start, end)
        } else if id == "TRK" {
            tags.trackNumber = leadingInt(decodeID3Text(bytes, start, end))
        } else if id == "TPA" {
            tags.disc = leadingInt(decodeID3Text(bytes, start, end))
        } else if id == "PIC", let picture = decodePIC(bytes, start, end) {
            keep(picture, &tags, &pictureKind)
        }
        position = end
    }
    return tags
}

/// Text encoding, a three-letter format, the picture type, a description, then the picture.
private func decodePIC(_ bytes: [UInt8], _ start: Int, _ end: Int) -> (kind: UInt8, art: EmbeddedArtwork)? {
    guard start + 5 < end else { return nil }
    let encoding = bytes[start]
    let kind = bytes[start + 4]
    var cursor = start + 5
    if encoding == 1 || encoding == 2 {
        while cursor + 1 < end, bytes[cursor] != 0 || bytes[cursor + 1] != 0 { cursor += 2 }
        cursor += 2
    } else {
        while cursor < end, bytes[cursor] != 0 { cursor += 1 }
        cursor += 1
    }
    guard cursor < end, let art = EmbeddedArtwork(mime: "", bytes: Data(bytes[cursor..<end])) else { return nil }
    return (kind, art)
}

private func decodeID3Text(_ bytes: [UInt8], _ start: Int, _ end: Int) -> String {
    guard start < end else { return "" }
    let encoding = bytes[start]
    let payload = Data(bytes[(start + 1)..<end])
    let text: String
    switch encoding {
    case 0:
        text = String(data: payload, encoding: .isoLatin1) ?? ""
    case 1:
        text = String(data: payload, encoding: .utf16) ?? ""
    case 2:
        text = String(data: payload, encoding: .utf16BigEndian) ?? ""
    case 3:
        text = String(data: payload, encoding: .utf8) ?? ""
    default:
        text = ""
    }
    return text.replacingOccurrences(of: "\0", with: " ").trimmingCharacters(in: .whitespacesAndNewlines)
}

private func readFLAC(_ bytes: [UInt8]) -> AudioTags {
    var tags = AudioTags()
    var pictureKind: UInt8?
    var position = 4
    while position + 4 <= bytes.count {
        let header = bytes[position]
        let type = header & 0x7F
        let size = (Int(bytes[position + 1]) << 16) | (Int(bytes[position + 2]) << 8) | Int(bytes[position + 3])
        let start = position + 4
        let end = start + size
        if end > bytes.count { break }
        if type == 6, let picture = decodeFLACPicture(bytes, start, end) {
            keep(picture, &tags, &pictureKind)
        }
        if type == 4, size >= 8 {
            let vendorLength = int32LE(bytes, start)
            var cursor = start + 4 + vendorLength
            if cursor + 4 <= end {
                let count = int32LE(bytes, cursor)
                cursor += 4
                var index = 0
                while index < count, cursor + 4 <= end {
                    let length = int32LE(bytes, cursor)
                    cursor += 4
                    if cursor + length > end { break }
                    let row = String(bytes: bytes[cursor..<(cursor + length)], encoding: .utf8) ?? ""
                    cursor += length
                    if let eq = row.firstIndex(of: "=") {
                        let key = row[..<eq].lowercased()
                        let value = String(row[row.index(after: eq)...])
                        switch key {
                        case "title": tags.title = value
                        case "artist": tags.artist = value
                        case "album": tags.album = value
                        case "albumartist": tags.albumArtist = value
                        case "discnumber": tags.disc = leadingInt(value)
                        case "tracknumber": tags.trackNumber = leadingInt(value)
                        default: break
                        }
                    }
                    index += 1
                }
            }
        }
        position = end
        if header & 0x80 != 0 { break }
    }
    return tags
}

private func decodeAPIC(_ bytes: [UInt8], _ start: Int, _ end: Int) -> (kind: UInt8, art: EmbeddedArtwork)? {
    guard start < end else { return nil }
    let encoding = bytes[start]
    var cursor = start + 1
    while cursor < end, bytes[cursor] != 0 { cursor += 1 }
    let mime = ascii(bytes, start + 1, cursor)
    // The byte after the type label says what the picture is of. 3 is the front cover.
    let kind = cursor + 1 < end ? bytes[cursor + 1] : 0
    cursor += 2
    guard cursor <= end else { return nil }
    if encoding == 1 || encoding == 2 {
        while cursor + 1 < end, bytes[cursor] != 0 || bytes[cursor + 1] != 0 {
            cursor += 2
        }
        let imageStart = cursor + 2
        guard imageStart <= end else { return nil }
        return EmbeddedArtwork(mime: mime, bytes: Data(bytes[imageStart..<end])).map { (kind, $0) }
    }
    while cursor < end, bytes[cursor] != 0 { cursor += 1 }
    let imageStart = cursor + 1
    guard imageStart <= end else { return nil }
    return EmbeddedArtwork(mime: mime, bytes: Data(bytes[imageStart..<end])).map { (kind, $0) }
}

private func decodeFLACPicture(_ bytes: [UInt8], _ start: Int, _ end: Int) -> (kind: UInt8, art: EmbeddedArtwork)? {
    guard start + 8 <= end else { return nil }
    let kind = UInt8(clamping: uint32(bytes, start))
    let mimeLength = uint32(bytes, start + 4)
    guard mimeLength <= end - (start + 8) else { return nil }
    let mime = ascii(bytes, start + 8, start + 8 + mimeLength)
    var cursor = start + 8 + mimeLength
    guard cursor + 4 <= end else { return nil }
    let descriptionLength = uint32(bytes, cursor)
    guard descriptionLength <= end - (cursor + 4) else { return nil }
    cursor += 4 + descriptionLength
    guard cursor + 20 <= end else { return nil }
    cursor += 16
    let length = uint32(bytes, cursor)
    let imageStart = cursor + 4
    guard length <= end - imageStart else { return nil }
    return EmbeddedArtwork(mime: mime, bytes: Data(bytes[imageStart..<(imageStart + length)])).map { (kind, $0) }
}

private func synchsafe(_ bytes: [UInt8], _ index: Int) -> Int {
    guard index + 4 <= bytes.count else { return 0 }
    return bytes[index..<index + 4].reduce(0) { ($0 << 7) | Int($1 & 0x7F) }
}

private func uint32(_ bytes: [UInt8], _ index: Int) -> Int {
    guard index + 4 <= bytes.count else { return 0 }
    return (Int(bytes[index]) << 24) | (Int(bytes[index + 1]) << 16) | (Int(bytes[index + 2]) << 8) | Int(bytes[index + 3])
}

private func int32LE(_ bytes: [UInt8], _ index: Int) -> Int {
    guard index + 4 <= bytes.count else { return 0 }
    return Int(bytes[index]) | (Int(bytes[index + 1]) << 8) | (Int(bytes[index + 2]) << 16) | (Int(bytes[index + 3]) << 24)
}
