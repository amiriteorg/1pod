import Foundation

// The Internet Archive's free recordings: LibriVox audiobooks, read by volunteers from books in
// the public domain, and music its artists and labels put there to be shared: live concerts and
// net labels. This file builds addresses and reads replies. The app's `Archive.swift` sends them.

/// The two shelves 1Pod opens. Nothing else on the Archive is searched.
public enum ArchiveShelf: String, Codable, Equatable, Hashable, Sendable, CaseIterable {
    case books
    case music

    public var title: String {
        switch self {
        case .books: return "LibriVox"
        case .music: return "Live & Free Music"
        }
    }

    /// What may be downloaded and kept. Concerts that may only be listened to on the site are left
    /// out, as is anything that can only be borrowed.
    var filter: String {
        switch self {
        case .books: return "collection:librivoxaudio AND mediatype:audio"
        case .music: return "(collection:etree OR collection:netlabels) AND (mediatype:etree OR mediatype:audio) AND NOT collection:stream_only AND NOT access-restricted-item:true"
        }
    }
}

/// A book or an album, as a list names it.
public struct ArchiveItem: Equatable, Hashable, Codable, Sendable, Identifiable {
    public var id: String
    public var title: String
    public var creator: String

    public init(id: String, title: String, creator: String) {
        self.id = id
        self.title = title
        self.creator = creator
    }
}

public struct ArchiveFile: Equatable, Sendable, Identifiable {
    public var name: String
    public var title: String
    /// From 1, in the order they are heard.
    public var number: Int
    public var seconds: Int
    public var byteLength: Int64

    public var id: String { name }
}

/// A search as the Archive reads one: every word has to be in the title, the author's name or the
/// subjects, whichever it is. Nothing typed can be read as a command. "gullivers" also finds
/// "Gulliver's", and the word still being typed finds those it begins.
private func archiveWords(_ term: String) -> String {
    let words = term.folding(options: .diacriticInsensitive, locale: nil).lowercased().replacingOccurrences(of: "\u{2019}", with: "'")
        .split { !($0.isLetter || $0.isNumber || $0 == "'") }
        .map { (typed: $0, plain: $0.filter { $0 != "'" }) }.filter { !$0.plain.isEmpty }
    return words.enumerated().map { place, word in
        var forms = [word.plain]
        if word.typed != word.plain {
            forms.append("\"\(word.typed)\"")
        } else if word.plain.hasSuffix("s"), word.plain.count > 3 {
            forms.append("\"\(word.plain.dropLast())'s\"")
        }
        if place == words.count - 1, word.plain.count > 2 { forms.append(word.plain + "*") }
        let any = "(" + forms.joined(separator: " OR ") + ")"
        return "(title:\(any) OR creator:\(any) OR subject:\(any))"
    }.joined(separator: " AND ")
}

/// The most downloaded on a shelf, or those a search finds by title, name or subject.
public func archiveListURL(_ shelf: ArchiveShelf, term: String = "", limit: Int = 50) -> URL? {
    var query = shelf.filter
    if !term.isEmpty {
        let words = archiveWords(term)
        guard !words.isEmpty else { return nil }
        query += " AND " + words
    }
    return serverAddress(URL(string: "https://archive.org")!, "advancedsearch.php", [
        ("q", query), ("fl[]", "identifier"), ("fl[]", "title"), ("fl[]", "creator"),
        ("sort[]", "downloads desc"), ("rows", String(limit)), ("page", "1"), ("output", "json"),
    ])
}

/// The Archive writes a field with one value as text and one with several as a list.
private struct OneOrMore: Decodable {
    var first: String

    init(from decoder: Decoder) throws {
        let box = try decoder.singleValueContainer()
        if let text = try? box.decode(String.self) {
            first = text
        } else if let list = try? box.decode([String].self) {
            first = list.first ?? ""
        } else if let number = try? box.decode(Int64.self) {
            first = String(number)
        } else {
            first = ""
        }
    }
}

private func plainArchiveID(_ id: String) -> Bool {
    !id.isEmpty && !id.hasPrefix(".") && id.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || "-_.".contains($0)) }
}

/// Nil when the answer cannot be read.
public func parseArchiveList(_ data: Data) -> [ArchiveItem]? {
    struct Reply: Decodable {
        struct Entry: Decodable { var identifier: String?; var title: OneOrMore?; var creator: OneOrMore? }
        struct Box: Decodable { var docs: [Entry] }
        var response: Box
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    return reply.response.docs.compactMap { entry in
        guard let id = entry.identifier, plainArchiveID(id) else { return nil }
        let title = decodedEntities((entry.title?.first ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
        return ArchiveItem(id: id, title: title.isEmpty ? id : title, creator: decodedEntities(entry.creator?.first.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""))
    }
}

public func archiveItemURL(_ id: String) -> URL? {
    plainArchiveID(id) ? URL(string: "https://archive.org/metadata/\(id)") : nil
}

public func archiveCoverURL(_ id: String) -> URL? {
    plainArchiveID(id) ? URL(string: "https://archive.org/services/img/\(id)") : nil
}

public func archiveFileURL(_ id: String, _ file: ArchiveFile) -> URL? {
    guard plainArchiveID(id), !file.name.hasPrefix("/"), !file.name.split(separator: "/").contains("..") else { return nil }
    return serverAddress(URL(string: "https://archive.org")!, "download/\(id)/\(file.name)")
}

/// "1670.63" or "27:50" or "1:02:03", in seconds.
private func archiveSeconds(_ text: String) -> Int { Int(podcastDuration(text) ?? 0) }

/// A book's or an album's recordings, in one format: the smaller MP3 for a book, which is speech,
/// and the better one for music. In the order of the file names, which is the order they are heard.
public func parseArchiveFiles(_ data: Data, shelf: ArchiveShelf) -> [ArchiveFile]? {
    struct Reply: Decodable {
        struct Entry: Decodable {
            var name: String?
            var format: OneOrMore?
            var title: OneOrMore?
            var length: OneOrMore?
            var size: OneOrMore?
            var `private`: OneOrMore?
        }
        var files: [Entry]
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    let wanted = shelf == .books ? ["64Kbps MP3", "128Kbps MP3", "VBR MP3", "MP3"] : ["VBR MP3", "320Kbps MP3", "256Kbps MP3", "192Kbps MP3", "128Kbps MP3", "MP3", "64Kbps MP3"]
    let open = reply.files.filter { $0.private?.first != "true" && $0.name?.isEmpty == false }
    for format in wanted {
        let found = open.filter { $0.format?.first == format }
        guard !found.isEmpty else { continue }
        return found.sorted { ($0.name ?? "").localizedStandardCompare($1.name ?? "") == .orderedAscending }.enumerated().map { place, entry in
            let name = entry.name ?? ""
            let title = decodedEntities((entry.title?.first ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
            return ArchiveFile(
                name: name,
                title: title.isEmpty ? ((name as NSString).lastPathComponent as NSString).deletingPathExtension : title,
                number: place + 1,
                seconds: archiveSeconds(entry.length?.first ?? ""),
                byteLength: max(0, Int64(entry.size?.first ?? "") ?? 0)
            )
        }
    }
    return []
}

/// The small picture of an item without one of its own is a drawing of its sound, four times as
/// wide as it is high. It says nothing in a list, so it is not taken for a cover.
public func isArchiveCover(width: Int, height: Int) -> Bool { width > 0 && width < height * 3 }

/// The picture an item was given: the one marked as its own, or its largest photograph. The PNG
/// files beside the recordings are drawings of their sound, and are passed over.
public func archivePictureURL(_ id: String, _ data: Data) -> URL? {
    struct Reply: Decodable {
        struct Entry: Decodable { var name: String?; var format: OneOrMore?; var size: OneOrMore? }
        var files: [Entry]
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    func largest(_ format: String) -> String? {
        reply.files.filter { $0.format?.first == format && $0.name?.contains("~") == false }
            .map { (name: $0.name ?? "", size: Int64($0.size?.first ?? "") ?? 0) }.filter { $0.size < 12_000_000 }
            .max { $0.size < $1.size }?.name
    }
    guard let name = largest("Item Image") ?? largest("JPEG") else { return nil }
    return archiveFileURL(id, ArchiveFile(name: name, title: "", number: 0, seconds: 0, byteLength: 0))
}

/// A recording as a song that streams, so it can be heard before it is kept.
public func archiveSong(_ item: ArchiveItem, _ file: ArchiveFile, shelf: ArchiveShelf) -> ServerSong {
    ServerSong(id: "archive/\(item.id)/\(file.name)", title: file.title, artist: item.creator.isEmpty ? shelf.title : item.creator, album: item.title, albumArtist: "",
               track: file.number, disc: 1, seconds: file.seconds, suffix: "mp3", byteLength: file.byteLength)
}

/// Where a recording is filed in the library. A book goes under Audiobooks, which makes it one.
public func archiveLibraryPath(_ item: ArchiveItem, _ file: ArchiveFile, shelf: ArchiveShelf) -> String {
    (shelf == .books ? "Audiobooks/" : "") + serverLibraryPath(archiveSong(item, file, shelf: shelf))
}

/// The names a recording is kept under. They come from the item, not from the file, so that every
/// part of a book or an album has the same ones and they stay together.
public func archiveTags(_ item: ArchiveItem, _ file: ArchiveFile, shelf: ArchiveShelf) -> AudioTags {
    let by = item.creator.isEmpty ? shelf.title : item.creator
    return AudioTags(title: file.title, artist: by, album: item.title, albumArtist: by, disc: 1, trackNumber: file.number, genre: shelf == .books ? "Audiobook" : nil)
}
