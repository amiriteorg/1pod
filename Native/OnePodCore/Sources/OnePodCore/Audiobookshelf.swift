import Foundation

// The listener's own Audiobookshelf: a server for audiobooks and podcasts. A book is downloaded
// into the library and is from then on an audiobook like any other; its place is kept in step
// with the server's. This file builds requests and reads replies. The app's `BookServer.swift` is
// the one place that sends them, and it sends them to that one server.

/// An account on the server. The password is not kept. The server gives a key that works for a
/// while, and a second one that fetches the next.
public struct ShelfAccount: Equatable, Codable, Sendable {
    public var server: URL
    public var user: String
    public var token: String
    /// Nil on servers older than 2.26, whose one key does not run out.
    public var refresh: String?

    public init(server: URL, user: String, token: String, refresh: String? = nil) {
        self.server = server
        self.user = user
        self.token = token
        self.refresh = refresh
    }
}

/// Where the listener is on the server.
public struct ShelfPlace: Equatable, Hashable, Codable, Sendable {
    public enum Kind: String, Codable, Sendable { case root, books, shows, book }

    public var kind: Kind
    /// The library or the book.
    public var id: String
    public var title: String

    public init(kind: Kind, id: String = "", title: String) {
        self.kind = kind
        self.id = id
        self.title = title
    }

    public static let root = ShelfPlace(kind: .root, title: "Audiobookshelf")
    public var key: String { kind.rawValue + "/" + id }
}

/// A book or a podcast in a library.
public struct ShelfItem: Equatable, Sendable, Identifiable {
    public var id: String
    public var title: String
    public var author: String
    public var seconds: Int
    public var byteLength: Int64
    public var hasCover: Bool
    /// The podcast's own feed. 1Pod opens it like any other show.
    public var feed: String?
}

public struct ShelfFile: Equatable, Codable, Sendable, Identifiable {
    /// The file's number on the server.
    public var id: String
    public var name: String
    public var title: String
    public var number: Int
    public var seconds: TimeInterval
    public var byteLength: Int64
}

/// A book with its files, in order.
public struct ShelfBook: Equatable, Sendable {
    public var item: ShelfItem
    public var files: [ShelfFile]
}

/// Where the listener is in a book, counted over all of its files.
public struct ShelfProgress: Equatable, Sendable {
    public var position: TimeInterval
    public var finished: Bool
    public var updatedMillis: Int64

    public init(position: TimeInterval, finished: Bool, updatedMillis: Int64) {
        self.position = position
        self.finished = finished
        self.updatedMillis = updatedMillis
    }
}

/// Reads a server address the way people type one. HTTPS only, as with every other server.
public func shelfServerURL(_ typed: String) -> URL? {
    guard let url = musicServerURL(typed), var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
    // Pasted from the address bar of the server's own page.
    let pages: Set<String> = ["library", "item", "config", "account", "login"]
    let kept = parts.path.split(separator: "/").prefix { !pages.contains($0.lowercased()) }
    parts.path = kept.map { "/" + $0 }.joined()
    return parts.url
}

public enum ShelfCall: Equatable, Sendable {
    case libraries
    case items(library: String, page: Int)
    case book(String)
    case progress(String)
    case keep(String, ShelfProgress, duration: TimeInterval)
    case signOut
}

public let shelfPageSize = 200

private func shelfHeaders(_ account: ShelfAccount) -> [String: String] {
    ["Authorization": "Bearer " + account.token, "Accept": "application/json"]
}

public func shelfSignInRequest(server: URL, user: String, password: String) -> ServerRequest? {
    let name = user.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !name.isEmpty, let url = serverAddress(server, "login"),
          let body = try? JSONSerialization.data(withJSONObject: ["username": name, "password": password], options: [.sortedKeys]) else { return nil }
    return ServerRequest(url: url, method: "POST", headers: ["Content-Type": "application/json", "Accept": "application/json", "x-return-tokens": "true"], body: body)
}

/// Asks for the next key with the one kept for that.
public func shelfRefreshRequest(_ account: ShelfAccount) -> ServerRequest? {
    guard let refresh = account.refresh, let url = serverAddress(account.server, "auth/refresh") else { return nil }
    return ServerRequest(url: url, method: "POST", headers: ["Accept": "application/json", "x-refresh-token": refresh])
}

/// The account in the answer to a sign-in or to a request for the next key.
public func parseShelfSignIn(_ data: Data, status: Int, server: URL) -> Result<ShelfAccount, ServerFailure> {
    struct Reply: Decodable {
        struct User: Decodable { var username: String?; var token: String?; var accessToken: String?; var refreshToken: String? }
        var user: User
    }
    if status == 401 { return .failure(.wrongPassword) }
    if status == 429 { return .failure(.other("Too many tries. Wait some minutes and try again.")) }
    guard status == 200, let reply = try? JSONDecoder().decode(Reply.self, from: data),
          let token = reply.user.accessToken ?? reply.user.token, !token.isEmpty, token.allSatisfy(\.isASCII) else { return .failure(.notThisKindOfServer) }
    return .success(ShelfAccount(server: server, user: reply.user.username ?? "", token: token, refresh: reply.user.refreshToken))
}

public func shelfRequest(_ account: ShelfAccount, _ call: ShelfCall) -> ServerRequest? {
    var request: ServerRequest?
    switch call {
    case .libraries:
        request = serverAddress(account.server, "api/libraries").map { ServerRequest(url: $0) }
    case .items(let library, let page):
        guard plainID(library) else { return nil }
        request = serverAddress(account.server, "api/libraries/\(library)/items", [
            ("limit", String(shelfPageSize)), ("page", String(page)), ("sort", "media.metadata.title"), ("minified", "1"),
        ]).map { ServerRequest(url: $0) }
    case .book(let id):
        guard plainID(id) else { return nil }
        request = serverAddress(account.server, "api/items/\(id)", [("expanded", "1")]).map { ServerRequest(url: $0) }
    case .progress(let id):
        guard plainID(id) else { return nil }
        request = serverAddress(account.server, "api/me/progress/\(id)").map { ServerRequest(url: $0) }
    case .keep(let id, let progress, let duration):
        guard plainID(id), duration > 0, progress.position.isFinite else { return nil }
        let position = min(max(0, progress.position), duration)
        let body: [String: Any] = [
            "currentTime": position, "duration": duration, "progress": progress.finished ? 1 : position / duration, "isFinished": progress.finished,
        ]
        request = serverAddress(account.server, "api/me/progress/\(id)").map {
            ServerRequest(url: $0, method: "PATCH", headers: ["Content-Type": "application/json"], body: try? JSONSerialization.data(withJSONObject: body, options: [.sortedKeys]))
        }
    case .signOut:
        request = serverAddress(account.server, "logout").map { ServerRequest(url: $0, method: "POST", headers: account.refresh.map { ["x-refresh-token": $0] } ?? [:]) }
    }
    request?.headers.merge(shelfHeaders(account)) { own, _ in own }
    return request
}

public func shelfFileURL(_ account: ShelfAccount, book: String, file: ShelfFile) -> URL? {
    guard plainID(book), plainID(file.id) else { return nil }
    return serverAddress(account.server, "api/items/\(book)/file/\(file.id)/download")
}

public func shelfCoverURL(_ account: ShelfAccount, item: String, size: Int = 600) -> URL? {
    guard plainID(item) else { return nil }
    return serverAddress(account.server, "api/items/\(item)/cover", [("width", String(size)), ("format", "jpeg")])
}

private func shelfText(_ text: String?, or fallback: String) -> String {
    let text = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? fallback : text
}

/// The server's libraries, books before podcasts, each in the server's order.
public func parseShelfLibraries(_ data: Data) -> [ShelfPlace]? {
    struct Reply: Decodable {
        struct Library: Decodable { var id: String; var name: String?; var mediaType: String? }
        var libraries: [Library]
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    let places = reply.libraries.filter { plainID($0.id) }.map { library in
        ShelfPlace(kind: library.mediaType == "podcast" ? .shows : .books, id: library.id, title: shelfText(library.name, or: "Library"))
    }
    return places.filter { $0.kind == .books } + places.filter { $0.kind == .shows }
}

private struct ShelfEntry: Decodable {
    struct Media: Decodable {
        struct Metadata: Decodable { var title: String?; var authorName: String?; var author: String?; var feedUrl: String? }
        struct Chapter: Decodable { var title: String?; var start: Double? }
        struct Audio: Decodable {
            struct Metadata: Decodable { var filename: String?; var size: Int64? }
            struct Tags: Decodable { var tagTitle: String? }
            var index: Int?
            var ino: String?
            var metadata: Metadata?
            var duration: Double?
            var exclude: Bool?
            var metaTags: Tags?
        }
        var metadata: Metadata?
        var coverPath: String?
        var duration: Double?
        var size: Int64?
        var numAudioFiles: Int?
        var audioFiles: [Audio]?
        var chapters: [Chapter]?
    }
    var id: String
    var isMissing: Bool?
    var mediaType: String?
    var media: Media?

    var item: ShelfItem? {
        guard plainID(id), isMissing != true, let media else { return nil }
        // A book with nothing to listen to is one to read, and is not for here.
        if mediaType != "podcast", (media.numAudioFiles ?? media.audioFiles?.count ?? 0) == 0 { return nil }
        return ShelfItem(
            id: id,
            title: shelfText(media.metadata?.title, or: "Untitled"),
            author: shelfText(media.metadata?.authorName ?? media.metadata?.author, or: ""),
            seconds: Int(max(0, min(media.duration ?? 0, 36_000_000))),
            byteLength: max(0, media.size ?? 0),
            hasCover: media.coverPath?.isEmpty == false,
            feed: media.metadata?.feedUrl.flatMap { typedLink($0) }?.url.absoluteString
        )
    }
}

/// One page of a library, and how many it holds in all.
public func parseShelfItems(_ data: Data) -> (items: [ShelfItem], read: Int, total: Int)? {
    struct Reply: Decodable { var results: [ShelfEntry]; var total: Int? }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    return (reply.results.compactMap(\.item), reply.results.count, reply.total ?? reply.results.count)
}

public func parseShelfBook(_ data: Data) -> ShelfBook? {
    guard let entry = try? JSONDecoder().decode(ShelfEntry.self, from: data), let item = entry.item, let media = entry.media else { return nil }
    let audio = (media.audioFiles ?? []).filter { $0.exclude != true && plainID($0.ino ?? "") }
        .enumerated().sorted { ($0.element.index ?? 0, $0.offset) < ($1.element.index ?? 0, $1.offset) }.map(\.element)
    // With a chapter for each file, the chapters' names are the files'.
    let chapters = media.chapters ?? []
    let files = audio.enumerated().map { place, file in
        let name = file.metadata?.filename ?? ""
        let chapter = chapters.count == audio.count ? chapters[place].title : nil
        return ShelfFile(
            id: file.ino ?? "", name: name,
            title: shelfText(chapter ?? file.metaTags?.tagTitle, or: shelfText((name as NSString).deletingPathExtension, or: "Part \(place + 1)")),
            number: place + 1, seconds: max(0, min(file.duration ?? 0, 36_000_000)), byteLength: max(0, file.metadata?.size ?? 0)
        )
    }
    return ShelfBook(item: item, files: files)
}

public func parseShelfProgress(_ data: Data) -> ShelfProgress? {
    struct Reply: Decodable { var currentTime: Double?; var isFinished: Bool?; var lastUpdate: Int64? }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data), let at = reply.lastUpdate else { return nil }
    return ShelfProgress(position: max(0, reply.currentTime ?? 0), finished: reply.isFinished ?? false, updatedMillis: at)
}

/// Where a book's file is kept in the library.
public func shelfLibraryPath(_ item: ShelfItem, _ file: ShelfFile) -> String {
    let song = ServerSong(id: file.id, title: file.title, artist: item.author.isEmpty ? "Unknown artist" : item.author, album: item.title, albumArtist: "",
                          track: file.number, disc: 1, seconds: Int(file.seconds), suffix: (file.name as NSString).pathExtension.lowercased(), byteLength: file.byteLength)
    return "Audiobooks/" + serverLibraryPath(song)
}

/// The names come from the server's catalogue, so the parts of a book stay together.
public func shelfTags(_ item: ShelfItem, _ file: ShelfFile) -> AudioTags {
    let by = item.author.isEmpty ? "Unknown artist" : item.author
    return AudioTags(title: file.title, artist: by, album: item.title, albumArtist: by, disc: 1, trackNumber: file.number, genre: "Audiobook")
}

// MARK: Keeping the place in step

/// A book on the phone that came from the server, and its files there with how long each is.
public struct ShelfLink: Equatable, Codable, Sendable {
    public var book: String
    /// The library's id for each file, in order.
    public var tracks: [TrackID]
    public var seconds: [TimeInterval]
    /// When the place was last the same on both sides: the time of the one here.
    public var syncedMillis: Int64
    /// The time of the server's then, by its own clock.
    public var serverMillis: Int64?

    public init(book: String, tracks: [TrackID], seconds: [TimeInterval], syncedMillis: Int64 = 0, serverMillis: Int64? = nil) {
        self.book = book
        self.tracks = tracks
        self.seconds = seconds
        self.syncedMillis = syncedMillis
        self.serverMillis = serverMillis
    }

    public var duration: TimeInterval { seconds.reduce(0, +) }

    /// A bookmark as the server counts: from the start of the book.
    public func progress(_ bookmark: AudiobookBookmark) -> ShelfProgress? {
        if bookmark.finished { return ShelfProgress(position: duration, finished: true, updatedMillis: bookmark.updatedAtMillis) }
        guard let part = tracks.firstIndex(of: bookmark.trackID), part < seconds.count else { return nil }
        return ShelfProgress(position: seconds[..<part].reduce(0, +) + min(bookmark.position, seconds[part]), finished: false, updatedMillis: bookmark.updatedAtMillis)
    }

    /// The server's place as a bookmark: the file it falls in, and the time in that.
    public func bookmark(_ progress: ShelfProgress) -> AudiobookBookmark? {
        guard let first = tracks.first, tracks.count == seconds.count else { return nil }
        if progress.finished { return AudiobookBookmark(trackID: first, position: 0, duration: 0, updatedAtMillis: progress.updatedMillis, finished: true) }
        var left = progress.position
        for (part, length) in seconds.enumerated() {
            if left < length || part == seconds.count - 1 {
                return AudiobookBookmark(trackID: tracks[part], position: min(left, length), duration: length, updatedAtMillis: progress.updatedMillis)
            }
            left -= length
        }
        return nil
    }
}

/// The books on the phone that came from a server, by the key their bookmark is kept under. They
/// are kept through signing out, since the books are: when the same account signs in again, their
/// places are kept in step again. Another account has none of them.
public struct ShelfLinks: Equatable, Codable, Sendable {
    /// Whose they are: a mark made from the account, which does not name it.
    public var owner: String
    public var books: [String: ShelfLink]

    public init(of account: ShelfAccount, kept: ShelfLinks? = nil) {
        let named = account.server.absoluteString + "\n" + account.user
        owner = md5Hex(named) ?? named
        books = kept?.owner == owner ? kept?.books ?? [:] : [:]
    }
}

/// Which side's place in a book is the newer one.
public enum ShelfMove: Equatable, Sendable {
    case nothing
    case send(ShelfProgress)
    case take(AudiobookBookmark)
}

/// Listening goes on from wherever it was left last, here or on another player. Places within a
/// few seconds of each other are the same place. The two clocks may not agree, so each side
/// is first held against its own time when the places were last the same: one that has it still has
/// not moved. Only when both have moved, or it is not known, are their times compared.
public func shelfMove(_ link: ShelfLink, here: AudiobookBookmark?, there: ShelfProgress?) -> ShelfMove {
    let mine = here.flatMap(link.progress)
    guard let there else { return mine.map { .send($0) } ?? .nothing }
    guard let mine else { return link.bookmark(there).map { .take($0) } ?? .nothing }
    if mine.finished == there.finished, mine.finished || abs(mine.position - there.position) < 5 { return .nothing }
    if let known = link.serverMillis {
        if there.updatedMillis == known { return .send(mine) }
        if mine.updatedMillis == link.syncedMillis { return link.bookmark(there).map { .take($0) } ?? .nothing }
    }
    if mine.updatedMillis >= there.updatedMillis { return .send(mine) }
    return link.bookmark(there).map { .take($0) } ?? .nothing
}
