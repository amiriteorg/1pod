import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

// A music server of the listener's own: Navidrome, or anything else that speaks the Subsonic
// API. This file only builds addresses and reads replies. The app's `MusicServer.swift` is the
// one place that sends a request, and it sends them to that one server.

/// An account on the server. The password is not kept. What is kept is what the API asks for
/// in its place: for Subsonic a salt, and the MD5 of the password followed by the salt; for
/// Jellyfin and Plex the key the server gave at sign-in.
public struct ServerAccount: Equatable, Codable, Sendable {
    public var kind: ServerKind
    public var server: URL
    public var user: String
    public var token: String
    public var salt: String
    /// The account's id on Jellyfin, or the server's own id on Plex.
    public var userID: String?
    /// The made-up id this app goes by on a Jellyfin or Plex server.
    public var device: String?
    /// Every address a Plex server can be reached at. `server` is the one in use.
    public var addresses: [URL]?

    public init(kind: ServerKind = .subsonic, server: URL, user: String, token: String, salt: String, userID: String? = nil, device: String? = nil, addresses: [URL]? = nil) {
        self.kind = kind
        self.server = server
        self.user = user
        self.token = token
        self.salt = salt
        self.userID = userID
        self.device = device
        self.addresses = addresses
    }

    private enum CodingKeys: String, CodingKey { case kind, server, user, token, salt, userID, device, addresses }

    /// An account kept before there were other kinds is a Subsonic one.
    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        kind = try box.decodeIfPresent(ServerKind.self, forKey: .kind) ?? .subsonic
        server = try box.decode(URL.self, forKey: .server)
        user = try box.decode(String.self, forKey: .user)
        token = try box.decode(String.self, forKey: .token)
        salt = try box.decode(String.self, forKey: .salt)
        userID = try box.decodeIfPresent(String.self, forKey: .userID)
        device = try box.decodeIfPresent(String.self, forKey: .device)
        addresses = try box.decodeIfPresent([URL].self, forKey: .addresses)
    }

    /// Works out the token from a password, which is then let go.
    public init?(server: URL, user: String, password: String, salt: String) {
        let name = user.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !password.isEmpty, salt.count >= 6, salt.allSatisfy({ $0.isLetter || $0.isNumber }) else { return nil }
        guard let token = md5Hex(password + salt) else { return nil }
        self.init(server: server, user: name, token: token, salt: salt)
    }
}

func md5Hex(_ text: String) -> String? {
    #if canImport(CryptoKit)
    return Insecure.MD5.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    #else
    return nil
    #endif
}

/// Reads a server address the way people type one. Plain HTTP is refused: the token goes out
/// with every request, and anyone on the network who read it could use the account.
public func musicServerURL(_ typed: String) -> URL? {
    var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !text.isEmpty else { return nil }
    if !text.contains("://") { text = "https://" + text }
    guard var parts = URLComponents(string: text), parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty else { return nil }
    parts.user = nil
    parts.password = nil
    parts.query = nil
    parts.fragment = nil
    var path = parts.path
    while path.hasSuffix("/") { path.removeLast() }
    // The address bar of the server's own web player ends in one of these.
    for tail in ["/web/index.html", "/web", "/app", "/rest", "/login"] where path.lowercased().hasSuffix(tail) {
        path = String(path.dropLast(tail.count))
    }
    while path.hasSuffix("/") { path.removeLast() }
    parts.path = path
    return parts.url
}

/// The address of one API call. `view` is its name, such as "getAlbum". The account's name,
/// token and salt ride along, with the API version and the name this client goes by.
public func serverRequestURL(_ account: ServerAccount, _ view: String, _ items: [(String, String)] = [], json: Bool = true) -> URL? {
    guard !view.isEmpty, view.allSatisfy({ $0.isLetter || $0.isNumber }) else { return nil }
    guard var parts = URLComponents(url: account.server.appendingPathComponent("rest").appendingPathComponent(view + ".view"), resolvingAgainstBaseURL: false) else { return nil }
    var query = [
        URLQueryItem(name: "u", value: account.user),
        URLQueryItem(name: "t", value: account.token),
        URLQueryItem(name: "s", value: account.salt),
        URLQueryItem(name: "v", value: "1.16.1"),
        URLQueryItem(name: "c", value: "1Pod"),
    ]
    if json { query.append(URLQueryItem(name: "f", value: "json")) }
    query += items.map { URLQueryItem(name: $0.0, value: $0.1) }
    parts.queryItems = query
    // A plus sign in a query means a space to these servers, so it is spelled out.
    parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
    return parts.url
}

/// The song's own file, as it sits on the server, not a re-encoded copy.
public func serverSongURL(_ account: ServerAccount, song: ServerSong) -> URL? {
    switch account.kind {
    case .subsonic: break
    case .jellyfin: return jellyfinSongURL(account, song: song)
    case .plex: return plexSongURL(account, song: song)
    }
    return serverRequestURL(account, "stream", [("id", song.id), ("format", "raw")], json: false)
}

public func serverCoverURL(_ account: ServerAccount, cover: String, size: Int = 600) -> URL? {
    guard !cover.isEmpty else { return nil }
    switch account.kind {
    case .subsonic: break
    case .jellyfin: return jellyfinCoverURL(account, cover: cover, size: max(64, min(size, 1500)))
    case .plex: return plexCoverURL(account, cover: cover, size: max(64, min(size, 1500)))
    }
    return serverRequestURL(account, "getCoverArt", [("id", cover), ("size", String(max(64, min(size, 1500))))], json: false)
}

// MARK: What the server holds

public struct ServerArtist: Equatable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var albumCount: Int
}

public struct ServerAlbum: Equatable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var artist: String
    public var year: Int?
    public var songCount: Int
    public var cover: String?
}

public struct ServerSong: Equatable, Sendable, Identifiable {
    public var id: String
    public var title: String
    public var artist: String
    public var album: String
    public var albumArtist: String
    public var track: Int
    public var disc: Int
    public var seconds: Int
    /// The file's extension, as the server reports it.
    public var suffix: String
    public var byteLength: Int64
    public var cover: String?
    public var genre: String? = nil
    /// Where the song's file is on a Plex server, which is not worked out from its id.
    public var file: String? = nil

    public var format: AudioFormat { AudioFormat.from(extension: suffix) ?? .mp3 }
}

public struct ServerPlaylist: Equatable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var songCount: Int
}

/// Where the listener is on the server. It carries its own title, so a page can name itself.
public struct ServerPlace: Equatable, Hashable, Codable, Sendable {
    public enum Kind: String, Codable, Sendable {
        case root, artists, artist, albums, album, playlists, playlist, radio
    }

    public var kind: Kind
    /// The artist, album or playlist, or for `albums` which list: newest, recent, frequent, random.
    public var id: String
    public var title: String

    public init(kind: Kind, id: String = "", title: String) {
        self.kind = kind
        self.id = id
        self.title = title
    }

    public static let root = ServerPlace(kind: .root, title: "Music server")

    /// Names the listing this place shows.
    public var key: String { kind.rawValue + "/" + id }
}

public enum ServerFailure: Error, Equatable, Sendable {
    /// The name or the password is wrong.
    case wrongPassword
    /// The account is not allowed to do this, or the server wants a kind of sign-in this app does not do.
    case notAllowed(String)
    case notFound
    /// The server answered, but not in a way that could be read as this API.
    case notThisKindOfServer
    case other(String)
}

/// The call the server wraps every answer in.
private struct Envelope<Body: Decodable>: Decodable {
    struct Failure: Decodable {
        var code: Int?
        var message: String?
    }

    struct Inner: Decodable {
        var status: String
        var error: Failure?
        var body: Body?

        private struct AnyKey: CodingKey {
            var stringValue: String
            var intValue: Int? { nil }
            init?(stringValue: String) { self.stringValue = stringValue }
            init?(intValue: Int) { nil }
        }

        init(from decoder: Decoder) throws {
            let box = try decoder.container(keyedBy: AnyKey.self)
            status = try box.decode(String.self, forKey: AnyKey(stringValue: "status")!)
            error = try box.decodeIfPresent(Failure.self, forKey: AnyKey(stringValue: "error")!)
            body = try? Body(from: decoder)
        }
    }

    var response: Inner
    enum CodingKeys: String, CodingKey { case response = "subsonic-response" }
}

private func open<Body: Decodable>(_ data: Data, as: Body.Type) -> Result<Body, ServerFailure> {
    guard let envelope = try? JSONDecoder().decode(Envelope<Body>.self, from: data) else { return .failure(.notThisKindOfServer) }
    let reply = envelope.response
    guard reply.status == "ok" else {
        let message = reply.error?.message ?? ""
        switch reply.error?.code {
        case 40: return .failure(.wrongPassword)
        case 41, 50: return .failure(.notAllowed(message))
        case 70: return .failure(.notFound)
        default: return .failure(.other(message))
        }
    }
    guard let body = reply.body else { return .failure(.notThisKindOfServer) }
    return .success(body)
}

/// Some servers send ids and counts as numbers and some as text. Either is read.
private struct Loose: Decodable {
    var text: String

    init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer()
        if let string = try? value.decode(String.self) {
            text = string
        } else if let number = try? value.decode(Int64.self) {
            text = String(number)
        } else if let number = try? value.decode(Double.self) {
            // One past what a count can hold is no count.
            text = Int64(exactly: number.rounded(.towardZero)).map(String.init) ?? ""
        } else {
            text = ""
        }
    }

    var int: Int { Int(text) ?? 0 }
}

private struct ArtistBody: Decodable {
    var id: Loose
    var name: String?
    var albumCount: Loose?
    var album: [AlbumBody]?

    var value: ServerArtist? {
        guard !id.text.isEmpty else { return nil }
        return ServerArtist(id: id.text, name: clean(name, or: "Unknown artist"), albumCount: albumCount?.int ?? 0)
    }
}

private struct AlbumBody: Decodable {
    var id: Loose
    var name: String?
    var title: String?
    var artist: String?
    var year: Loose?
    var songCount: Loose?
    var coverArt: Loose?
    var song: [SongBody]?

    var value: ServerAlbum? {
        guard !id.text.isEmpty else { return nil }
        let when = year?.int ?? 0
        return ServerAlbum(
            id: id.text,
            name: clean(name ?? title, or: "Untitled"),
            artist: clean(artist, or: "Unknown artist"),
            year: when > 0 ? when : nil,
            songCount: songCount?.int ?? song?.count ?? 0,
            cover: coverArt.flatMap { $0.text.isEmpty ? nil : $0.text }
        )
    }
}

private struct SongBody: Decodable {
    var id: Loose
    var title: String?
    var artist: String?
    var album: String?
    var genre: String?
    var displayAlbumArtist: String?
    var track: Loose?
    var discNumber: Loose?
    var duration: Loose?
    var suffix: String?
    var size: Loose?
    var coverArt: Loose?
    var isDir: Bool?

    var value: ServerSong? {
        guard !id.text.isEmpty, isDir != true else { return nil }
        return ServerSong(
            id: id.text,
            title: clean(title, or: "Untitled"),
            artist: clean(artist, or: "Unknown artist"),
            album: clean(album, or: "Untitled"),
            albumArtist: clean(displayAlbumArtist, or: ""),
            track: max(0, track?.int ?? 0),
            disc: max(1, discNumber?.int ?? 1),
            seconds: max(0, duration?.int ?? 0),
            suffix: (suffix ?? "").lowercased(),
            byteLength: Int64(size?.text ?? "") ?? 0,
            cover: coverArt.flatMap { $0.text.isEmpty ? nil : $0.text },
            genre: genre.flatMap(cleanGenre)
        )
    }
}

private func clean(_ text: String?, or fallback: String) -> String {
    let trimmed = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    return trimmed.isEmpty ? fallback : trimmed
}

/// Whether the account is good. Nil means it is.
public func parseServerPing(_ data: Data) -> ServerFailure? {
    struct Body: Decodable {}
    if case .failure(let failure) = open(data, as: Body.self) { return failure }
    return nil
}

public func parseServerArtists(_ data: Data) -> Result<[ServerArtist], ServerFailure> {
    struct Body: Decodable {
        struct Index: Decodable { var artist: [ArtistBody]? }
        struct Artists: Decodable { var index: [Index]? }
        var artists: Artists
    }
    return open(data, as: Body.self).map { body in
        (body.artists.index ?? []).flatMap { $0.artist ?? [] }.compactMap(\.value)
    }
}

/// An artist's albums, oldest first where the server knows the year.
public func parseServerArtist(_ data: Data) -> Result<[ServerAlbum], ServerFailure> {
    struct Body: Decodable { var artist: ArtistBody }
    return open(data, as: Body.self).map { body in
        (body.artist.album ?? []).compactMap(\.value).enumerated().sorted { lhs, rhs in
            let a = lhs.element.year ?? Int.max, b = rhs.element.year ?? Int.max
            return a != b ? a < b : lhs.offset < rhs.offset
        }.map(\.element)
    }
}

/// One of the server's album lists: newest, recently played and so on.
public func parseServerAlbums(_ data: Data) -> Result<[ServerAlbum], ServerFailure> {
    struct Body: Decodable {
        struct List: Decodable { var album: [AlbumBody]? }
        var albumList2: List
    }
    return open(data, as: Body.self).map { ($0.albumList2.album ?? []).compactMap(\.value) }
}

/// An album's songs, in disc and track order, each song once.
public func parseServerAlbum(_ data: Data) -> Result<[ServerSong], ServerFailure> {
    struct Body: Decodable { var album: AlbumBody }
    return open(data, as: Body.self).map { body in
        distinctAlbumSongs((body.album.song ?? []).compactMap(\.value)).enumerated().sorted { lhs, rhs in
            if lhs.element.disc != rhs.element.disc { return lhs.element.disc < rhs.element.disc }
            if lhs.element.track != rhs.element.track { return lhs.element.track < rhs.element.track }
            return lhs.offset < rhs.offset
        }.map(\.element)
    }
}

/// An album's songs with each song listed once. Navidrome makes one album of every copy of it it
/// finds, so an album kept in two folders, or as MP3 and as FLAC, lists each song once a copy.
/// Two entries are copies of one song when their disc, number, title and artist are the same,
/// leaving aside case and spaces at either end, and their lengths are within two seconds of each
/// other. The copy the server lists first is the one kept. A playlist does not go through this:
/// a song that is in one twice was put there twice.
public func distinctAlbumSongs(_ songs: [ServerSong]) -> [ServerSong] {
    struct Song: Hashable {
        var disc: Int
        var track: Int
        var title: String
        var artist: String
    }
    func plain(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
    var lengths: [Song: [Int]] = [:]
    var kept: [ServerSong] = []
    for song in songs {
        let key = Song(disc: song.disc, track: song.track, title: plain(song.title), artist: plain(song.artist))
        if lengths[key]?.contains(where: { abs($0 - song.seconds) <= 2 }) == true { continue }
        lengths[key, default: []].append(song.seconds)
        kept.append(song)
    }
    return kept
}

/// What a search on the server found, the best first in each.
public struct ServerFinds: Equatable, Sendable {
    public var artists: [ServerArtist]
    public var albums: [ServerAlbum]
    public var songs: [ServerSong]

    public init(artists: [ServerArtist] = [], albums: [ServerAlbum] = [], songs: [ServerSong] = []) {
        self.artists = artists
        self.albums = albums
        self.songs = songs
    }
}

public func parseServerSearch(_ data: Data) -> Result<ServerFinds, ServerFailure> {
    struct Body: Decodable {
        struct Found: Decodable {
            var artist: [ArtistBody]?
            var album: [AlbumBody]?
            var song: [SongBody]?
        }
        var searchResult3: Found
    }
    return open(data, as: Body.self).map { body in
        let found = body.searchResult3
        // A song kept in two folders is found twice, and is listed once, as in its album.
        return ServerFinds(
            artists: (found.artist ?? []).compactMap(\.value),
            albums: (found.album ?? []).compactMap(\.value),
            songs: distinctAlbumSongs((found.song ?? []).compactMap(\.value))
        )
    }
}

public func parseServerPlaylists(_ data: Data) -> Result<[ServerPlaylist], ServerFailure> {
    struct Body: Decodable {
        struct Entry: Decodable {
            var id: Loose
            var name: String?
            var songCount: Loose?
        }
        struct List: Decodable { var playlist: [Entry]? }
        var playlists: List
    }
    return open(data, as: Body.self).map { body in
        (body.playlists.playlist ?? []).compactMap { entry in
            entry.id.text.isEmpty ? nil : ServerPlaylist(id: entry.id.text, name: clean(entry.name, or: "Untitled"), songCount: entry.songCount?.int ?? 0)
        }
    }
}

/// A playlist's songs, in the order the playlist keeps them.
public func parseServerPlaylist(_ data: Data) -> Result<[ServerSong], ServerFailure> {
    struct Body: Decodable {
        struct List: Decodable { var entry: [SongBody]? }
        var playlist: List
    }
    return open(data, as: Body.self).map { ($0.playlist.entry ?? []).compactMap(\.value) }
}

// MARK: Radio stations

/// An internet radio station on the server's list. It plays from the station's own address, not
/// from the server, so nothing about the account goes with the request.
public struct ServerStation: Equatable, Codable, Sendable, Identifiable {
    public var id: String
    public var name: String
    /// The address as the server has it, which can be anything.
    public var address: String
    public var cover: String?
    /// Two letters, where the directory says it.
    public var country: String?

    public init(id: String, name: String, address: String, cover: String? = nil, country: String? = nil) {
        self.id = id
        self.name = name
        self.address = address
        self.cover = cover
        self.country = country
    }

    public var host: String { URL(string: address)?.host ?? "" }
    /// True when the station is listed with a plain address, which is never asked as it stands.
    public var isPlain: Bool { address.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("http:") }
}

public func parseServerStations(_ data: Data) -> Result<[ServerStation], ServerFailure> {
    struct Body: Decodable {
        struct Entry: Decodable {
            var id: Loose?
            var name: String?
            var streamUrl: String?
            var coverArt: Loose?
        }
        struct List: Decodable { var internetRadioStation: [Entry]? }
        var internetRadioStations: List
    }
    return open(data, as: Body.self).map { body in
        (body.internetRadioStations.internetRadioStation ?? []).compactMap { entry in
            let address = (entry.streamUrl ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !address.isEmpty else { return nil }
            let id = entry.id?.text ?? ""
            return ServerStation(
                id: id.isEmpty ? address : id,
                name: clean(entry.name, or: URL(string: address)?.host ?? "Station"),
                address: address,
                cover: entry.coverArt.flatMap { $0.text.isEmpty ? nil : $0.text }
            )
        }
    }
}

/// The addresses to try for a stream, all of them HTTPS. A station listed over plain HTTP is
/// very often there over HTTPS as well: on the same port, or on the usual one.
public func stationAddresses(_ text: String) -> [URL] {
    guard var parts = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
          let scheme = parts.scheme?.lowercased(), let host = parts.host, !host.isEmpty
    else { return [] }
    parts.fragment = nil
    // Written as "https" whatever case it was typed in: the app reads a station's list only at an https address.
    if scheme == "https" {
        parts.scheme = "https"
        return parts.url.map { [$0] } ?? []
    }
    guard scheme == "http" || scheme == "icy" else { return [] }
    parts.scheme = "https"
    var found: [URL] = []
    if let port = parts.port, port != 80 {
        if let url = parts.url { found.append(url) }
    }
    parts.port = nil
    if let url = parts.url { found.append(url) }
    return found
}

/// Whether an address, or what it answers with, is a list that names the stream and not the stream.
public func isStationList(_ url: URL, contentType: String? = nil) -> Bool {
    if ["pls", "m3u", "xspf", "asx"].contains(url.pathExtension.lowercased()) { return true }
    let type = (contentType ?? "").lowercased()
    if type.contains("apple.mpegurl") { return false }
    return ["scpls", "mpegurl", "pls+xml", "xspf", "x-ms-asf", "x-ms-asx"].contains { type.contains($0) }
}

/// The stream addresses in a list, in order. An HLS list is a stream itself and gives none.
public func parseStationList(_ data: Data) -> [String] {
    let text = String(data: data.prefix(65_536), encoding: .utf8) ?? String(data: data.prefix(65_536), encoding: .isoLatin1) ?? ""
    if text.contains("#EXT-X-") { return [] }
    var found: [String] = []
    func add(_ address: Substring) {
        let trimmed = address.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "&amp;", with: "&")
        let lower = trimmed.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("icy://"), !found.contains(trimmed) else { return }
        found.append(trimmed)
    }
    for line in text.split(whereSeparator: \.isNewline) {
        let row = line.trimmingCharacters(in: .whitespaces)
        if row.lowercased().hasPrefix("file"), let equals = row.firstIndex(of: "=") {
            add(row[row.index(after: equals)...])
        } else if !row.hasPrefix("#") {
            add(Substring(row))
        }
    }
    if found.isEmpty {
        // XSPF and ASX: the address is in a tag or an attribute.
        for pattern in [#"<location>\s*([^<]+)</location>"#, #"(?i)<ref\s+href\s*=\s*"([^"]+)""#] {
            guard let search = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { continue }
            for match in search.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
                if let range = Range(match.range(at: 1), in: text) { add(text[range]) }
            }
        }
    }
    return Array(found.prefix(8))
}

/// The station as Now Playing shows it.
public func stationTrack(_ station: ServerStation) -> Track? {
    guard let id = TrackID(rawValue: "radio-" + stableName(station.id)) else { return nil }
    return Track(
        id: id,
        collection: .owned,
        relativePath: "Radio/" + stableName(station.id),
        byteLength: 0,
        modifiedAtMillis: 0,
        title: station.name,
        artist: "Live radio",
        album: station.host,
        albumArtist: "",
        disc: 1,
        trackNumber: 0,
        format: .mp3,
        folder: "Radio",
        available: true
    )
}

// MARK: A song as a track

/// A name that depends only on what it is given, with nothing in it but hex. Used for ids and
/// for file names, so nothing the server sends becomes part of a path.
public func stableName(_ text: String) -> String {
    var hash: UInt64 = 0xCBF2_9CE4_8422_2325
    for byte in text.utf8 {
        hash ^= UInt64(byte)
        hash = hash &* 0x0000_0100_0000_01B3
    }
    return String(hash, radix: 16)
}

/// The id a song from the server plays under while it is not part of the library.
public func serverTrackID(_ song: ServerSong) -> TrackID? {
    TrackID(rawValue: "server-" + stableName(song.id))
}

/// Where a song is filed when it is added to the library: artist, album, then its number and
/// title. Slashes and dots that could climb out of a folder are taken out of every part.
public func serverLibraryPath(_ song: ServerSong) -> String {
    func part(_ text: String, or fallback: String) -> String {
        var name = text.replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: "\\", with: "-").replacingOccurrences(of: ":", with: "-")
        name = name.trimmingCharacters(in: CharacterSet(charactersIn: ". ").union(.whitespacesAndNewlines).union(.controlCharacters))
        name = String(name.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) })
        return name.isEmpty ? fallback : String(name.prefix(120))
    }
    let by = part(song.albumArtist.isEmpty ? song.artist : song.albumArtist, or: "Unknown artist")
    let album = part(song.album, or: "Untitled")
    let number = song.track > 0 ? String(format: "%02d ", song.track) : ""
    let disc = song.disc > 1 ? "\(song.disc)-" : ""
    let suffix = part(song.suffix, or: "mp3").lowercased().filter { $0.isLetter || $0.isNumber }
    return "\(by)/\(album)/\(disc)\(number)\(part(song.title, or: "Untitled")).\(suffix.isEmpty ? "mp3" : suffix)"
}

/// The song as the menus and Now Playing show it. Its names come from the server's catalog.
public func serverTrack(_ song: ServerSong) -> Track? {
    guard let id = serverTrackID(song) else { return nil }
    let path = serverLibraryPath(song)
    return Track(
        id: id,
        collection: .owned,
        relativePath: path,
        byteLength: song.byteLength,
        modifiedAtMillis: 0,
        title: song.title,
        artist: song.artist,
        album: song.album,
        albumArtist: song.albumArtist,
        disc: song.disc,
        trackNumber: song.track,
        format: song.format,
        folder: (path as NSString).deletingLastPathComponent,
        available: true,
        genre: song.genre ?? "",
        compilation: ["various artists", "various"].contains(song.albumArtist.lowercased())
    )
}

/// The song's names as tags, for when it is added to the library.
public func serverTags(_ song: ServerSong) -> AudioTags {
    AudioTags(
        title: song.title,
        artist: song.artist,
        album: song.album,
        albumArtist: song.albumArtist.isEmpty ? nil : song.albumArtist,
        disc: song.disc,
        trackNumber: song.track > 0 ? song.track : nil,
        genre: song.genre
    )
}
