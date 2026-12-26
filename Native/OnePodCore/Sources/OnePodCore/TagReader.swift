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

    private static let allowed: Set<String> = ["image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp", "image/tiff", "image/heic", "image/avif"]

    static func kind(of bytes: Data) -> String? {
        let head = [UInt8](bytes.prefix(12))
        if head.starts(with: [0xFF, 0xD8, 0xFF]) { return "image/jpeg" }
        if head.starts(with: [0x89, 0x50, 0x4E, 0x47]) { return "image/png" }
        if head.starts(with: [0x47, 0x49, 0x46, 0x38]) { return "image/gif" }
        if head.count >= 12, head[0..<4].elementsEqual([0x52, 0x49, 0x46, 0x46]), head[8..<12].elementsEqual([0x57, 0x45, 0x42, 0x50]) {
            return "image/webp"
        }
        if head.count >= 12, head[4..<8].elementsEqual(Array("ftyp".utf8)) {
            let brand = String(decoding: head[8..<12], as: UTF8.self)
            if brand.hasPrefix("avi") { return "image/avif" }
            if ["heic", "heix", "mif1", "msf1", "hevc"].contains(brand) { return "image/heic" }
        }
        if head.starts(with: [0x49, 0x49, 0x2A, 0x00]) || head.starts(with: [0x4D, 0x4D, 0x00, 0x2A]) { return "image/tiff" }
        if head.count >= 10, head.starts(with: [0x42, 0x4D]), head[6..<10].allSatisfy({ $0 == 0 }) { return "image/bmp" }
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
    let plain = artwork.mime == "image/jpeg" || artwork.mime == "image/png"
    if plain, max(width, height) <= maxPixel, artwork.bytes.count <= 200_000 { return artwork }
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
          !plain || small.bytes.count < artwork.bytes.count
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
    public var genre: String?
    /// The tagger marked the song as part of a compilation of several artists.
    public var compilation: Bool?

    public init(
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        albumArtist: String? = nil,
        disc: Int? = nil,
        trackNumber: Int? = nil,
        artwork: EmbeddedArtwork? = nil,
        genre: String? = nil,
        compilation: Bool? = nil
    ) {
        self.title = title
        self.artist = artist
        self.album = album
        self.albumArtist = albumArtist
        self.disc = disc
        self.trackNumber = trackNumber
        self.artwork = artwork
        self.genre = genre
        self.compilation = compilation
    }
}

public func sniffFormat(header: Data, filename: String) -> AudioFormat? {
    if header.count >= 4 {
        if header.starts(with: Data("fLaC".utf8)) { return .flac }
        if header.starts(with: Data("ID3".utf8)) {
            // Some programs glue an ID3 tag onto files that are not MP3. The name says which those are.
            let named = AudioFormat.from(extension: (filename as NSString).pathExtension)
            return named == .flac || named == .aac ? named : .mp3
        }
        if header.starts(with: Data("OggS".utf8)) { return .ogg }
        if header.starts(with: Data("RIFF".utf8)), header.count >= 12, header[8..<12].elementsEqual(Data("WAVE".utf8)) {
            return .wav
        }
        if header.starts(with: Data("FORM".utf8)), header.count >= 12 {
            let kind = header[8..<12]
            if kind.elementsEqual(Data("AIFF".utf8)) || kind.elementsEqual(Data("AIFC".utf8)) { return .aiff }
        }
        if header.count >= 8, header[4..<8].elementsEqual(Data("ftyp".utf8)) {
            let named = AudioFormat.from(extension: (filename as NSString).pathExtension)
            if named == .m4b { return .m4b }
            if header.count >= 12, header[8..<12].elementsEqual(Data("M4B ".utf8)) { return .m4b }
            return .m4a
        }
        if header.count >= 2, header[0] == 0xFF, (header[1] & 0xE0) == 0xE0 {
            // Raw AAC (ADTS) shares the frame sync. Its layer bits are zero, which no MP3 frame has.
            return (header[1] & 0x06) == 0 ? .aac : .mp3
        }
    }
    return AudioFormat.from(extension: (filename as NSString).pathExtension)
}

public func readTags(prefix: Data) -> AudioTags {
    parseTags(MemoryBytes(Array(prefix.prefix(4 * 1024 * 1024))))
}

/// Reads a file's tags wherever in it they are, and nothing else. Only the parts that hold tags
/// are read, so a file of any size costs the same.
public func readTags(file: URL) -> AudioTags {
    guard let bytes = FileBytes(file) else { return AudioTags() }
    defer { bytes.close() }
    return parseTags(bytes)
}

/// The most that is read for any one tag. A cover larger than this is not a cover.
private let tagReadLimit = 24 * 1024 * 1024

/// A file or a piece of one, read by position.
private protocol ByteSource {
    var size: Int { get }
    /// Up to `count` bytes from `position`. Fewer at the end, none past it.
    func read(_ position: Int, _ count: Int) -> [UInt8]
}

private struct MemoryBytes: ByteSource {
    let bytes: [UInt8]
    init(_ bytes: [UInt8]) { self.bytes = bytes }
    var size: Int { bytes.count }
    func read(_ position: Int, _ count: Int) -> [UInt8] {
        guard position >= 0, count > 0, position < bytes.count else { return [] }
        return Array(bytes[position..<min(bytes.count, position + count)])
    }
}

private final class FileBytes: ByteSource {
    private let handle: FileHandle
    let size: Int

    init?(_ url: URL) {
        guard let handle = try? FileHandle(forReadingFrom: url), let end = try? handle.seekToEnd() else { return nil }
        self.handle = handle
        size = Int(clamping: end)
    }

    func close() { try? handle.close() }

    func read(_ position: Int, _ count: Int) -> [UInt8] {
        guard position >= 0, count > 0, position < size, (try? handle.seek(toOffset: UInt64(position))) != nil,
              let data = try? handle.read(upToCount: min(count, size - position))
        else { return [] }
        return [UInt8](data)
    }
}

/// What has been found so far. The first tag to name a thing wins, except that a front cover
/// replaces a picture of something else.
private struct Found {
    var tags = AudioTags()
    var pictureKind: UInt8?

    mutating func take(_ picture: (kind: UInt8, art: EmbeddedArtwork)?) {
        if let picture { keep(picture, &tags, &pictureKind) }
    }

    /// Fills what is still missing from another tag in the same file.
    mutating func fill(from other: Found) {
        let have = tags
        tags.title = nonEmpty(have.title) ?? other.tags.title
        tags.artist = nonEmpty(have.artist) ?? other.tags.artist
        tags.album = nonEmpty(have.album) ?? other.tags.album
        tags.albumArtist = nonEmpty(have.albumArtist) ?? other.tags.albumArtist
        tags.trackNumber = have.trackNumber ?? other.tags.trackNumber
        tags.disc = have.disc ?? other.tags.disc
        tags.genre = nonEmpty(have.genre) ?? other.tags.genre
        tags.compilation = have.compilation ?? other.tags.compilation
        if let art = other.tags.artwork { take((other.pictureKind ?? 0, art)) }
    }
}

private func parseTags(_ source: ByteSource) -> AudioTags {
    let head = source.read(0, 16)
    guard head.count >= 4 else { return AudioTags() }
    var found = Found()
    if ascii(head, 0, 3) == "ID3", head.count >= 10 {
        let end = id3Length(head)
        found = readID3(source.read(0, min(end, tagReadLimit)))
        if ascii(source.read(end, 4), 0, 4) == "fLaC" {
            var flac = readFLAC(source, from: end)
            flac.fill(from: found)
            return flac.tags
        }
        found.fill(from: readTail(source))
    } else if ascii(head, 0, 4) == "fLaC" {
        found = readFLAC(source, from: 0)
    } else if head.count >= 12, ascii(head, 4, 8) == "ftyp" {
        found = readMP4(source)
    } else if head.count >= 12, ["RIFF", "RF64"].contains(ascii(head, 0, 4)), ascii(head, 8, 12) == "WAVE" {
        found = readChunks(source, littleEndian: true)
    } else if head.count >= 12, ascii(head, 0, 4) == "FORM", ascii(head, 8, 11) == "AIF" {
        found = readChunks(source, littleEndian: false)
    } else if ascii(head, 0, 4) == "OggS" {
        found = readOgg(source)
    } else {
        found = readTail(source)
    }
    return found.tags
}

/// How long a file plays, in seconds, read from its header. Exact for everything but an MP3 with
/// no length in it, which is worked out from its bit rate. Nil when the file does not say.
/// It is quick enough to ask before a page that shows it is drawn.
public func audioDuration(file: URL) -> Double? {
    guard let bytes = FileBytes(file) else { return nil }
    defer { bytes.close() }
    return duration(bytes).flatMap { $0.isFinite && $0 > 0 && $0 < 1_000_000 ? $0 : nil }
}

func audioDuration(data: Data) -> Double? {
    duration(MemoryBytes(Array(data))).flatMap { $0.isFinite && $0 > 0 && $0 < 1_000_000 ? $0 : nil }
}

private func duration(_ source: ByteSource) -> Double? {
    let head = source.read(0, 16)
    guard head.count >= 12 else { return nil }
    var start = 0
    if ascii(head, 0, 3) == "ID3" { start = id3Length(head) }
    if ascii(source.read(start, 4), 0, 4) == "fLaC" {
        let info = source.read(start + 8, 34)
        guard info.count >= 18 else { return nil }
        let rate = (Int(info[10]) << 12) | (Int(info[11]) << 4) | (Int(info[12]) >> 4)
        let samples = (Int(info[13] & 0x0F) << 32) | uint32(info, 14)
        return rate > 0 && samples > 0 ? Double(samples) / Double(rate) : nil
    }
    if ascii(head, 4, 8) == "ftyp" {
        var position = 0
        var seen = 0
        while position + 8 <= source.size, seen < 400 {
            seen += 1
            let box = source.read(position, 16)
            guard box.count >= 8 else { return nil }
            var size = uint32(box, 0)
            if size == 1, box.count == 16 { size = Int(clamping: box[8..<16].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }) }
            if size == 0 { size = source.size - position }
            guard size >= 8, size <= source.size - position else { return nil }
            if ascii(box, 4, 8) == "moov" {
                // The movie header is the first box inside.
                let movie = source.read(position + 8, 48)
                guard ascii(movie, 4, 8) == "mvhd", movie.count == 48 else { return nil }
                let long = movie[8] == 1
                let scale = uint32(movie, long ? 28 : 20)
                let length = long ? Int(clamping: movie[32..<40].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }) : uint32(movie, 24)
                return scale > 0 ? Double(length) / Double(scale) : nil
            }
            position += size
        }
        return nil
    }
    let wav = ["RIFF", "RF64"].contains(ascii(head, 0, 4)) && ascii(head, 8, 12) == "WAVE"
    if wav || (ascii(head, 0, 4) == "FORM" && ascii(head, 8, 11) == "AIF") {
        var position = 12
        var seen = 0
        var byteRate = 0
        while position + 8 <= source.size, seen < 400 {
            seen += 1
            let chunk = source.read(position, 8 + 18)
            guard chunk.count >= 8 else { return nil }
            let length = wav ? int32LE(chunk, 4) : uint32(chunk, 4)
            let id = ascii(chunk, 0, 4)
            if wav, id == "fmt ", chunk.count >= 20 { byteRate = int32LE(chunk, 16) }
            if wav, id == "data" { return byteRate > 0 ? Double(min(length, source.size - position - 8)) / Double(byteRate) : nil }
            if !wav, id == "COMM", chunk.count >= 26 {
                let frames = uint32(chunk, 10)
                // The sample rate is an eighty-bit float. Only whole rates are in use.
                let exponent = ((Int(chunk[16] & 0x7F) << 8) | Int(chunk[17])) - 16383
                let mantissa = chunk[18..<26].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
                guard (0..<63).contains(exponent) else { return nil }
                let rate = Double(mantissa >> UInt64(63 - exponent))
                return rate > 0 ? Double(frames) / rate : nil
            }
            guard length < source.size else { return nil }
            position += 8 + length + length % 2
        }
        return nil
    }
    if ascii(head, 0, 4) == "OggS" {
        let first = source.read(0, 27 + 255 + 64)
        guard first.count > 28 else { return nil }
        let body = 27 + Int(first[26])
        var rate = 48_000
        var skip = 0
        if ascii(first, body, body + 8) == "OpusHead", first.count >= body + 12 {
            skip = Int(first[body + 10]) | (Int(first[body + 11]) << 8)
        } else if ascii(first, body + 1, body + 7) == "vorbis" {
            rate = int32LE(first, body + 12)
        } else {
            return nil
        }
        // The last page says how many samples there were.
        let length = min(source.size, 70_000)
        let tail = source.read(source.size - length, length)
        var at = tail.count - 27
        while at >= 0 {
            if tail[at] == 0x4F, ascii(tail, at, at + 4) == "OggS" {
                let samples = tail[(at + 6)..<(at + 14)].reversed().reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
                return rate > 0 && samples < 1 << 50 ? Double(Int(samples) - skip) / Double(rate) : nil
            }
            at -= 1
        }
        return nil
    }
    return mp3Duration(source, from: start)
}

private func mp3Duration(_ source: ByteSource, from start: Int) -> Double? {
    let bytes = source.read(start, 16 * 1024)
    var at = 0
    while at + 4 < bytes.count {
        guard bytes[at] == 0xFF, bytes[at + 1] & 0xE0 == 0xE0 else { at += 1; continue }
        let version = (bytes[at + 1] >> 3) & 3
        let layer = (bytes[at + 1] >> 1) & 3
        let rateIndex = Int(bytes[at + 2] >> 4)
        let sampleIndex = Int((bytes[at + 2] >> 2) & 3)
        guard version != 1, layer == 1, rateIndex > 0, rateIndex < 15, sampleIndex < 3 else { at += 1; continue }
        let first = version == 3
        let rates = first ? [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320] : [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160]
        let sampleRate = [44_100, 48_000, 32_000][sampleIndex] / (first ? 1 : version == 2 ? 2 : 4)
        let mono = bytes[at + 3] >> 6 == 3
        let perFrame = first ? 1152 : 576
        let xing = at + 4 + (first ? (mono ? 17 : 32) : (mono ? 9 : 17))
        if ["Xing", "Info"].contains(ascii(bytes, xing, xing + 4)), xing + 12 <= bytes.count, bytes[xing + 7] & 1 != 0 {
            return Double(uint32(bytes, xing + 8)) * Double(perFrame) / Double(sampleRate)
        }
        if ascii(bytes, at + 36, at + 40) == "VBRI", at + 54 <= bytes.count {
            return Double(uint32(bytes, at + 50)) * Double(perFrame) / Double(sampleRate)
        }
        // A chance pair of bytes looks like a frame. A real one is followed by another.
        let length = (first ? 144 : 72) * rates[rateIndex] * 1000 / sampleRate + Int((bytes[at + 2] >> 1) & 1)
        if at + length + 1 < bytes.count, bytes[at + length] != 0xFF || bytes[at + length + 1] & 0xE0 != 0xE0 { at += 1; continue }
        return Double(source.size - start - at) * 8 / Double(rates[rateIndex] * 1000)
    }
    return nil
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
    public var genre: String = ""
    public var compilation: Bool = false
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
        folder: folder,
        genre: nonEmpty(tags.genre) ?? "",
        compilation: tags.compilation ?? false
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

/// A genre as taggers write it, made readable: the old numbered list ("(17)", "17", "(17)Rock"),
/// "RX" and "CR", and several genres in one field, of which the first is kept.
public func cleanGenre(_ raw: String) -> String? {
    let first = raw.split(whereSeparator: { $0 == "\0" || $0 == ";" }).lazy
        .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty }
    guard var text = first else { return nil }
    // "(17)Rock": the name after the number is the one meant.
    if text.hasPrefix("("), let close = text.firstIndex(of: ")") {
        let inside = String(text[text.index(after: text.startIndex)..<close])
        let rest = String(text[text.index(after: close)...]).trimmingCharacters(in: .whitespaces)
        if !rest.isEmpty, !rest.hasPrefix("(") { return rest }
        text = inside
    }
    switch text.uppercased() {
    case "RX": return "Remix"
    case "CR": return "Cover"
    default: break
    }
    if let number = Int(text) { return id3v1Genre(number) }
    return text
}

/// The genres of the old ID3v1 list, by their number. Spelled as people would write them now.
func id3v1Genre(_ number: Int) -> String? {
    let names = [
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
        "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
        "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz-Funk",
        "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
        "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic",
        "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
        "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes",
        "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
        "Folk", "Folk-Rock", "National Folk", "Swing", "Fast Fusion", "Bebop", "Latin", "Revival", "Celtic", "Bluegrass",
        "Avant-garde", "Gothic Rock", "Progressive Rock", "Psychedelic Rock", "Symphonic Rock", "Slow Rock", "Big Band", "Chorus", "Easy Listening", "Acoustic",
        "Humour", "Speech", "Chanson", "Opera", "Chamber Music", "Sonata", "Symphony", "Booty Bass", "Primus", "Porn Groove",
        "Satire", "Slow Jam", "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul", "Freestyle",
        "Duet", "Punk Rock", "Drum Solo", "A Cappella", "Euro-House", "Dance Hall", "Goa", "Drum & Bass", "Club-House", "Hardcore Techno",
        "Terror", "Indie", "BritPop", "Afro-Punk", "Polsk Punk", "Beat", "Christian Gangsta Rap", "Heavy Metal", "Black Metal", "Crossover",
        "Contemporary Christian", "Christian Rock", "Merengue", "Salsa", "Thrash Metal", "Anime", "J-Pop", "Synthpop", "Abstract", "Art Rock",
        "Baroque", "Bhangra", "Big Beat", "Breakbeat", "Chillout", "Downtempo", "Dub", "EBM", "Eclectic", "Electro",
        "Electroclash", "Emo", "Experimental", "Garage", "Global", "IDM", "Illbient", "Industro-Goth", "Jam Band", "Krautrock",
        "Leftfield", "Lounge", "Math Rock", "New Romantic", "Nu-Breakz", "Post-Punk", "Post-Rock", "Psytrance", "Shoegaze", "Space Rock",
        "Trop Rock", "World Music", "Neoclassical", "Audiobook", "Audio Theatre", "Neue Deutsche Welle", "Podcast", "Indie Rock", "G-Funk", "Dubstep",
        "Garage Rock", "Psybient",
    ]
    return names.indices.contains(number) ? names[number] : nil
}

private func isTrue(_ text: String) -> Bool {
    ["1", "true", "yes"].contains(text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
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

/// Where an ID3v2 tag ends, counted from its start.
private func id3Length(_ head: [UInt8]) -> Int {
    10 + synchsafe(head, 6) + (head[3] == 4 && head[5] & 0x10 != 0 ? 10 : 0)
}

/// Undoes "unsynchronisation", which puts a zero after every FF so that old players do not take
/// a tag for audio. Some programs set the flag and do not do it. Bytes that were treated cannot
/// hold an FF with E0 or more after it, so finding one means they were not.
private func resynchronised(_ bytes: ArraySlice<UInt8>) -> [UInt8] {
    let plain = Array(bytes)
    var index = 0
    while index + 1 < plain.count {
        if plain[index] == 0xFF, plain[index + 1] >= 0xE0 { return plain }
        index += 1
    }
    var out: [UInt8] = []
    out.reserveCapacity(plain.count)
    index = 0
    while index < plain.count {
        out.append(plain[index])
        if plain[index] == 0xFF, index + 1 < plain.count, plain[index + 1] == 0 { index += 1 }
        index += 1
    }
    return out
}

private func readID3(_ raw: [UInt8]) -> Found {
    var found = Found()
    guard raw.count >= 10, ascii(raw, 0, 3) == "ID3" else { return found }
    let version = raw[3]
    let flags = raw[5]
    guard (2...4).contains(version), !(version == 2 && flags & 0x40 != 0) else { return found }
    let tagEnd = min(raw.count, 10 + synchsafe(raw, 6))
    let unsynchronised = flags & 0x80 != 0
    // In 2.2 and 2.3 the whole tag is treated. In 2.4 each frame is, and its size is the treated size.
    let bytes = unsynchronised && version < 4 ? resynchronised(raw[10..<tagEnd]) : Array(raw[10..<tagEnd])
    var position = 0
    if flags & 0x40 != 0, version == 3 { position = 4 + uint32(bytes, 0) }
    if flags & 0x40 != 0, version == 4 { position = max(6, synchsafe(bytes, 0)) }
    guard position >= 0, position <= bytes.count else { return found }

    let idLength = version == 2 ? 3 : 4
    let headerLength = version == 2 ? 6 : 10
    func isFrame(_ at: Int) -> Bool {
        let id = ascii(bytes, at, at + idLength)
        return id.count == idLength && id.allSatisfy { ($0.isLetter && $0.isUppercase) || $0.isNumber }
    }
    let texts: [String: WritableKeyPath<AudioTags, String?>] = [
        "TIT2": \.title, "TT2": \.title,
        "TPE1": \.artist, "TP1": \.artist,
        "TALB": \.album, "TAL": \.album,
        "TPE2": \.albumArtist, "TP2": \.albumArtist,
    ]
    while position + headerLength <= bytes.count, isFrame(position) {
        let id = ascii(bytes, position, position + idLength)
        let start = position + headerLength
        var length: Int
        switch version {
        case 2: length = (Int(bytes[position + 3]) << 16) | (Int(bytes[position + 4]) << 8) | Int(bytes[position + 5])
        case 3: length = uint32(bytes, position + 4)
        default:
            length = synchsafe(bytes, position + 4)
            // iTunes wrote 2.4 sizes the 2.3 way for years. Where only that reading lands on
            // another frame, or on the end, it is the right one.
            let other = uint32(bytes, position + 4)
            func lands(_ size: Int) -> Bool {
                let next = start + size
                return next == bytes.count || (next < bytes.count && (bytes[next] == 0 || isFrame(next)))
            }
            if other != length, other <= bytes.count - start, !lands(length), lands(other) { length = other }
        }
        guard length >= 0, length <= bytes.count - start else { break }
        var body = bytes[start..<(start + length)]
        position = start + length
        if version >= 3, length > 0 {
            let format = bytes[start - 1]
            // Compressed and encrypted frames are left alone.
            if version == 3 ? format & 0xC0 != 0 : format & 0x0C != 0 { continue }
            let extra = version == 3 ? (format & 0x20 != 0 ? 1 : 0) : (format & 0x40 != 0 ? 1 : 0) + (format & 0x01 != 0 ? 4 : 0)
            guard extra <= body.count else { continue }
            body = body.dropFirst(extra)
            if version == 4, unsynchronised || format & 0x02 != 0 { body = resynchronised(body)[...] }
        }
        let data = Array(body)
        guard !data.isEmpty else { continue }
        if let key = texts[id] {
            if nonEmpty(found.tags[keyPath: key]) == nil { found.tags[keyPath: key] = decodeID3Text(data, 0, data.count) }
        } else if id == "TRCK" || id == "TRK" {
            found.tags.trackNumber = found.tags.trackNumber ?? leadingInt(decodeID3Text(data, 0, data.count))
        } else if id == "TPOS" || id == "TPA" {
            found.tags.disc = found.tags.disc ?? leadingInt(decodeID3Text(data, 0, data.count))
        } else if id == "TCON" || id == "TCO" {
            found.tags.genre = found.tags.genre ?? cleanGenre(decodeID3Text(data, 0, data.count))
        } else if id == "TCMP" || id == "TCP" {
            found.tags.compilation = found.tags.compilation ?? isTrue(decodeID3Text(data, 0, data.count))
        } else if id == "APIC" {
            found.take(decodeAPIC(data, 0, data.count))
        } else if id == "PIC" {
            found.take(decodePIC(data, 0, data.count))
        }
    }
    return found
}

/// The tags some files carry at their end: APEv2, then the old fixed-size ID3v1.
private func readTail(_ source: ByteSource) -> Found {
    var found = Found()
    let last = source.read(source.size - 128, 128)
    let hasID3v1 = last.count == 128 && ascii(last, 0, 3) == "TAG"
    let apeEnd = source.size - (hasID3v1 ? 128 : 0)
    let footer = source.read(apeEnd - 32, 32)
    if footer.count == 32, ascii(footer, 0, 8) == "APETAGEX" {
        let length = int32LE(footer, 12)
        let count = int32LE(footer, 16)
        if length >= 32, length <= min(apeEnd, tagReadLimit) {
            found = readAPE(source.read(apeEnd - length, length - 32), count: count)
        }
    }
    if hasID3v1 {
        func field(_ from: Int, _ to: Int) -> String? {
            let bytes = last[from..<to].prefix { $0 != 0 }
            return nonEmpty(String(data: Data(bytes), encoding: .utf8) ?? String(data: Data(bytes), encoding: .isoLatin1))
        }
        var old = Found()
        old.tags.title = field(3, 33)
        old.tags.artist = field(33, 63)
        old.tags.album = field(63, 93)
        if last[125] == 0, last[126] != 0 { old.tags.trackNumber = Int(last[126]) }
        old.tags.genre = id3v1Genre(Int(last[127]))
        found.fill(from: old)
    }
    return found
}

private func readAPE(_ bytes: [UInt8], count: Int) -> Found {
    var found = Found()
    var position = 0
    var index = 0
    while index < min(count, 400), position + 8 < bytes.count {
        let length = int32LE(bytes, position)
        position += 8
        var end = position
        while end < bytes.count, bytes[end] != 0 { end += 1 }
        let key = ascii(bytes, position, end).lowercased()
        let start = end + 1
        guard length >= 0, start <= bytes.count, length <= bytes.count - start else { break }
        let value = bytes[start..<(start + length)]
        position = start + length
        index += 1
        func text() -> String? { nonEmpty(String(bytes: value, encoding: .utf8)?.replacingOccurrences(of: "\0", with: "; ")) }
        switch key {
        case "title": found.tags.title = text()
        case "artist": found.tags.artist = text()
        case "album": found.tags.album = text()
        case "album artist", "albumartist": found.tags.albumArtist = text()
        case "track": found.tags.trackNumber = text().flatMap(leadingInt)
        case "disc": found.tags.disc = text().flatMap(leadingInt)
        case "genre": found.tags.genre = text().flatMap(cleanGenre)
        case "compilation": found.tags.compilation = text().map(isTrue)
        case "cover art (front)", "cover art (back)", "cover art (other)":
            // A file name, a zero, then the picture.
            let picture = value.drop { $0 != 0 }.dropFirst()
            if let art = EmbeddedArtwork(mime: "", bytes: Data(picture)) { found.take((key.contains("front") ? 3 : 4, art)) }
        default: break
        }
    }
    return found
}

private func decodeID3Text(_ bytes: [UInt8], _ start: Int, _ end: Int) -> String {
    guard start < end else { return "" }
    let encoding = bytes[start]
    var payload = Data(bytes[(start + 1)..<end])
    let text: String
    switch encoding {
    case 0:
        // Said to be Latin-1. A good many programs wrote UTF-8 here all the same.
        let wide = payload.contains { $0 >= 0x80 }
        text = (wide ? String(data: payload, encoding: .utf8) : nil) ?? String(data: payload, encoding: .windowsCP1252) ?? String(data: payload, encoding: .isoLatin1) ?? ""
    case 1:
        if payload.count % 2 == 1 { payload.removeLast() }
        let marked = payload.starts(with: [0xFF, 0xFE]) || payload.starts(with: [0xFE, 0xFF])
        text = String(data: payload, encoding: marked ? .utf16 : .utf16LittleEndian) ?? ""
    case 2:
        if payload.count % 2 == 1 { payload.removeLast() }
        text = String(data: payload, encoding: .utf16BigEndian) ?? ""
    case 3:
        text = String(data: payload, encoding: .utf8) ?? ""
    default:
        text = ""
    }
    // Several values in one frame are parted by zeros.
    return text.split(separator: "\0").map { $0.trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{FEFF}"))) }
        .filter { !$0.isEmpty }.joined(separator: "; ")
}

private func readFLAC(_ source: ByteSource, from start: Int) -> Found {
    var found = Found()
    var position = start + 4
    while position - start < 4 * tagReadLimit {
        let header = source.read(position, 4)
        guard header.count == 4 else { break }
        let type = header[0] & 0x7F
        let length = (Int(header[1]) << 16) | (Int(header[2]) << 8) | Int(header[3])
        // A block that runs past the end is cut short, and what is after it is not there either.
        guard position + 4 + length <= source.size else { break }
        if type == 4 || type == 6, length <= tagReadLimit {
            let body = source.read(position + 4, length)
            if type == 4 { readVorbisComment(body, 0, &found) } else { found.take(decodeFLACPicture(body, 0, body.count)) }
        }
        position += 4 + length
        if header[0] & 0x80 != 0 { break }
    }
    return found
}

/// The comment block FLAC, Vorbis and Opus share: a vendor name, then NAME=value lines.
private func readVorbisComment(_ bytes: [UInt8], _ start: Int, _ found: inout Found) {
    guard start + 8 <= bytes.count else { return }
    let vendor = int32LE(bytes, start)
    guard vendor <= bytes.count - start - 8 else { return }
    var cursor = start + 4 + vendor
    let count = int32LE(bytes, cursor)
    cursor += 4
    var index = 0
    while index < min(count, 4000), cursor + 4 <= bytes.count {
        let length = int32LE(bytes, cursor)
        cursor += 4
        guard length <= bytes.count - cursor else { break }
        let row = bytes[cursor..<(cursor + length)]
        cursor += length
        index += 1
        guard let equals = row.firstIndex(of: UInt8(ascii: "=")) else { continue }
        let key = String(decoding: row[..<equals], as: UTF8.self).lowercased()
        let value = row[row.index(after: equals)...]
        if key == "metadata_block_picture" {
            if let data = Data(base64Encoded: Data(value), options: .ignoreUnknownCharacters) {
                let picture = [UInt8](data)
                found.take(decodeFLACPicture(picture, 0, picture.count))
            }
            continue
        }
        if key == "coverart" {
            if let data = Data(base64Encoded: Data(value), options: .ignoreUnknownCharacters), let art = EmbeddedArtwork(mime: "", bytes: data) {
                found.take((0, art))
            }
            continue
        }
        guard let text = nonEmpty(String(bytes: value, encoding: .utf8)) else { continue }
        // A name given more than once is a list. Titles and albums keep the first.
        switch key {
        case "title": found.tags.title = found.tags.title ?? text
        case "album": found.tags.album = found.tags.album ?? text
        case "artist": found.tags.artist = found.tags.artist.map { $0 + "; " + text } ?? text
        case "albumartist", "album artist", "album_artist": found.tags.albumArtist = found.tags.albumArtist ?? text
        case "discnumber", "disc": found.tags.disc = found.tags.disc ?? leadingInt(text)
        case "tracknumber", "track": found.tags.trackNumber = found.tags.trackNumber ?? leadingInt(text)
        case "genre": found.tags.genre = found.tags.genre ?? cleanGenre(text)
        case "compilation": found.tags.compilation = found.tags.compilation ?? isTrue(text)
        default: break
        }
    }
}

/// M4A: boxes inside boxes. The names and the cover are in moov › udta › meta › ilst, and moov
/// is as often after the audio as before it, so the top level is walked by its sizes.
private func readMP4(_ source: ByteSource) -> Found {
    func children(_ from: Int, _ to: Int) -> [(type: String, start: Int, end: Int)] {
        var boxes: [(String, Int, Int)] = []
        var position = from
        while position + 8 <= to, boxes.count < 4000 {
            let head = source.read(position, 16)
            guard head.count >= 8 else { break }
            var size = uint32(head, 0)
            var body = position + 8
            if size == 1, head.count == 16 {
                let long = head[8..<16].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
                size = Int(clamping: long)
                body = position + 16
            } else if size == 0 {
                size = to - position
            }
            guard size >= body - position, size <= to - position else { break }
            // The © in Apple's names is one byte, and not ASCII.
            boxes.append((String(data: Data(head[4..<8]), encoding: .isoLatin1) ?? "", body, position + size))
            position += size
        }
        return boxes
    }
    var found = Found()
    guard let moov = children(0, source.size).first(where: { $0.type == "moov" }) else { return found }
    let inside = children(moov.start, moov.end)
    var metas = inside.filter { $0.type == "meta" }
    for udta in inside where udta.type == "udta" { metas += children(udta.start, udta.end).filter { $0.type == "meta" } }
    for meta in metas {
        // Usually four bytes of version come before the boxes. QuickTime's own files have none.
        let peek = source.read(meta.start, 8)
        let first = ascii(peek, 4, 8) == "hdlr" ? meta.start : meta.start + 4
        for list in children(first, meta.end) where list.type == "ilst" {
            for item in children(list.start, list.end) {
                let values = children(item.start, item.end).filter { $0.type == "data" && $0.end - $0.start > 8 }
                guard let value = values.first else { continue }
                func bytes(_ box: (type: String, start: Int, end: Int)) -> [UInt8] {
                    let length = box.end - box.start - 8
                    return length <= tagReadLimit ? source.read(box.start + 8, length) : []
                }
                func text() -> String? { nonEmpty(String(bytes: bytes(value), encoding: .utf8)) }
                switch item.type {
                case "\u{A9}nam": found.tags.title = found.tags.title ?? text()
                case "\u{A9}ART": found.tags.artist = found.tags.artist ?? text()
                case "\u{A9}alb": found.tags.album = found.tags.album ?? text()
                case "aART": found.tags.albumArtist = found.tags.albumArtist ?? text()
                case "\u{A9}gen": found.tags.genre = found.tags.genre ?? text().flatMap(cleanGenre)
                case "gnre":
                    // The old genre list, counted from one.
                    let number = bytes(value)
                    if number.count >= 2 { found.tags.genre = found.tags.genre ?? id3v1Genre(((Int(number[0]) << 8) | Int(number[1])) - 1) }
                case "cpil":
                    if let flag = bytes(value).first { found.tags.compilation = found.tags.compilation ?? (flag != 0) }
                case "trkn":
                    let pair = bytes(value)
                    if pair.count >= 4 { found.tags.trackNumber = (Int(pair[2]) << 8) | Int(pair[3]) }
                case "disk":
                    let pair = bytes(value)
                    if pair.count >= 4 { found.tags.disc = (Int(pair[2]) << 8) | Int(pair[3]) }
                case "covr":
                    for picture in values {
                        if let art = EmbeddedArtwork(mime: "", bytes: Data(bytes(picture))) {
                            found.take((3, art))
                            break
                        }
                    }
                default: break
                }
            }
        }
    }
    if found.tags.trackNumber == 0 { found.tags.trackNumber = nil }
    if found.tags.disc == 0 { found.tags.disc = nil }
    return found
}

/// Reads Nero `chpl` chapters from an `.m4b` or `.m4a` file (`moov › udta › chpl`), returning
/// chapters sorted by start time. Empty when the file holds no `chpl` atom.
public func readMP4Chapters(file: URL) -> [AudioChapter] {
    guard let bytes = FileBytes(file) else { return [] }
    defer { bytes.close() }
    return parseMP4Chapters(bytes)
}

public func readMP4Chapters(data: Data) -> [AudioChapter] {
    parseMP4Chapters(MemoryBytes(Array(data)))
}

private func parseMP4Chapters(_ source: ByteSource) -> [AudioChapter] {
    func children(_ from: Int, _ to: Int) -> [(type: String, start: Int, end: Int)] {
        var boxes: [(String, Int, Int)] = []
        var position = from
        while position + 8 <= to, boxes.count < 4000 {
            let head = source.read(position, 16)
            guard head.count >= 8 else { break }
            var size = uint32(head, 0)
            var body = position + 8
            if size == 1, head.count == 16 {
                let long = head[8..<16].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
                size = Int(clamping: long)
                body = position + 16
            } else if size == 0 {
                size = to - position
            }
            guard size >= body - position, size <= to - position else { break }
            boxes.append((String(data: Data(head[4..<8]), encoding: .isoLatin1) ?? "", body, position + size))
            position += size
        }
        return boxes
    }
    guard let moov = children(0, source.size).first(where: { $0.type == "moov" }) else { return [] }
    let inside = children(moov.start, moov.end)
    for udta in inside where udta.type == "udta" {
        for chpl in children(udta.start, udta.end) where chpl.type == "chpl" {
            let length = min(chpl.end - chpl.start, 2 * 1024 * 1024)
            guard length >= 9 else { continue }
            let raw = source.read(chpl.start, length)
            // FullBox: 1 byte version, 3 bytes flags. Version 1 adds 4 reserved bytes before count.
            let version = raw[0]
            let countOffset = version == 1 ? 8 : 4
            guard countOffset < raw.count else { continue }
            let count = Int(raw[countOffset])
            var at = countOffset + 1
            var parsed: [AudioChapter] = []
            for index in 0..<count {
                guard at + 9 <= raw.count else { break }
                // Timestamp in 100-nanosecond ticks (10,000,000 ticks per second).
                let ticks = raw[at..<(at + 8)].reduce(UInt64(0)) { ($0 << 8) | UInt64($1) }
                let startSeconds = Double(ticks) / 10_000_000.0
                let nameLength = Int(raw[at + 8])
                at += 9
                guard at + nameLength <= raw.count else { break }
                let title = nonEmpty(String(bytes: raw[at..<(at + nameLength)], encoding: .utf8)) ?? "Chapter \(index + 1)"
                at += nameLength
                parsed.append(AudioChapter(title: title, start: startSeconds))
            }
            if !parsed.isEmpty {
                parsed.sort { $0.start < $1.start }
                for index in 0..<(parsed.count - 1) {
                    parsed[index].duration = max(0, parsed[index + 1].start - parsed[index].start)
                }
                return parsed
            }
        }
    }
    return []
}

/// WAV and AIFF: a row of chunks, one of which may be an ID3 tag. WAV also has its own INFO list.
private func readChunks(_ source: ByteSource, littleEndian: Bool) -> Found {
    var found = Found()
    var listed = Found()
    var position = 12
    var seen = 0
    func number(_ bytes: [UInt8], _ at: Int) -> Int { littleEndian ? int32LE(bytes, at) : uint32(bytes, at) }
    func plain(_ bytes: [UInt8]) -> String? {
        let text = bytes.prefix { $0 != 0 }
        return nonEmpty(String(bytes: text, encoding: .utf8) ?? String(bytes: text, encoding: .windowsCP1252))
    }
    while position + 8 <= source.size, seen < 4000 {
        let head = source.read(position, 8)
        guard head.count == 8 else { break }
        seen += 1
        let id = ascii(head, 0, 4)
        let length = number(head, 4)
        let start = position + 8
        // An ID3 chunk whose length runs past the end is read as far as the file goes.
        let there = min(length, source.size - start)
        switch id {
        case "ID3 ", "id3 ":
            found.fill(from: readID3(source.read(start, min(there, tagReadLimit))))
        case "LIST" where littleEndian && ascii(source.read(start, 4), 0, 4) == "INFO":
            let list = source.read(start, min(there, 1024 * 1024))
            var at = 4
            while at + 8 <= list.count {
                let size = int32LE(list, at + 4)
                guard size <= list.count - at - 8 else { break }
                let value = plain(Array(list[(at + 8)..<(at + 8 + size)]))
                switch ascii(list, at, at + 4) {
                case "INAM": listed.tags.title = value
                case "IART": listed.tags.artist = value
                case "IPRD": listed.tags.album = value
                case "IPRT", "ITRK": listed.tags.trackNumber = value.flatMap(leadingInt)
                case "IGNR": listed.tags.genre = value
                default: break
                }
                at += 8 + size + size % 2
            }
        case "NAME" where !littleEndian:
            listed.tags.title = plain(source.read(start, min(there, 4096)))
        case "AUTH" where !littleEndian:
            listed.tags.artist = plain(source.read(start, min(there, 4096)))
        default: break
        }
        guard length >= 0, length < source.size else { break }
        position = start + length + length % 2
    }
    found.fill(from: listed)
    return found
}

/// Ogg: pages of packets. The second packet of a Vorbis or Opus stream is its comments, which
/// run over many pages when they hold a cover.
private func readOgg(_ source: ByteSource) -> Found {
    var found = Found()
    var packets: [[UInt8]] = []
    var current: [UInt8] = []
    var position = 0
    var serial: [UInt8]?
    while packets.count < 2, position + 27 <= source.size, current.count < tagReadLimit, position < 2 * tagReadLimit {
        let head = source.read(position, 27)
        guard head.count == 27, ascii(head, 0, 4) == "OggS" else { break }
        let segments = source.read(position + 27, Int(head[26]))
        guard segments.count == Int(head[26]) else { break }
        let length = segments.reduce(0) { $0 + Int($1) }
        let stream = Array(head[14..<18])
        if serial == nil { serial = stream }
        if serial == stream {
            let body = source.read(position + 27 + segments.count, length)
            var at = 0
            for segment in segments where packets.count < 2 {
                guard at + Int(segment) <= body.count else { break }
                current += body[at..<(at + Int(segment))]
                at += Int(segment)
                if segment < 255 {
                    packets.append(current)
                    current = []
                }
            }
        }
        position += 27 + segments.count + length
    }
    guard packets.count == 2 else { return found }
    let comments = packets[1]
    if ascii(comments, 0, 8) == "OpusTags" {
        readVorbisComment(comments, 8, &found)
    } else if comments.first == 3, ascii(comments, 1, 7) == "vorbis" {
        readVorbisComment(comments, 7, &found)
    } else if ascii(packets[0], 1, 5) == "FLAC" {
        readVorbisComment(comments, 4, &found)
    }
    return found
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
    return picture(bytes, after: cursor, end: end, encoding: encoding, mime: mime).map { (kind, $0) }
}

/// Text encoding, a three-letter format, the picture type, a description, then the picture.
private func decodePIC(_ bytes: [UInt8], _ start: Int, _ end: Int) -> (kind: UInt8, art: EmbeddedArtwork)? {
    guard start + 5 < end else { return nil }
    return picture(bytes, after: start + 5, end: end, encoding: bytes[start], mime: "").map { (bytes[start + 4], $0) }
}

/// The picture after a description, which ends in one zero or two depending on the encoding.
/// Programs get that wrong, so if no picture starts there, the first that starts nearby is used.
private func picture(_ bytes: [UInt8], after start: Int, end: Int, encoding: UInt8, mime: String) -> EmbeddedArtwork? {
    var cursor = start
    if encoding == 1 || encoding == 2 {
        while cursor + 1 < end, bytes[cursor] != 0 || bytes[cursor + 1] != 0 { cursor += 2 }
        cursor += 2
    } else {
        while cursor < end, bytes[cursor] != 0 { cursor += 1 }
        cursor += 1
    }
    if cursor < end, EmbeddedArtwork.kind(of: Data(bytes[cursor..<min(end, cursor + 16)])) != nil {
        return EmbeddedArtwork(mime: mime, bytes: Data(bytes[cursor..<end]))
    }
    var nearby = start
    while nearby < min(end, start + 600) {
        if EmbeddedArtwork.kind(of: Data(bytes[nearby..<min(end, nearby + 16)])) != nil {
            return EmbeddedArtwork(mime: mime, bytes: Data(bytes[nearby..<end]))
        }
        nearby += 1
    }
    return cursor < end ? EmbeddedArtwork(mime: mime, bytes: Data(bytes[cursor..<end])) : nil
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
