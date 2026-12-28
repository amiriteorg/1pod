import Foundation

// Music servers that do not speak the Subsonic API: Jellyfin, and Plex. This file only builds
// requests and reads replies, and turns both into the artists, albums and songs of
// `Subsonic.swift`, so every page, the player and Keep on this iPhone work the same with all
// three. The app's `MusicServer.swift` is the one place that sends anything.

/// Which kind of music server an account is on.
public enum ServerKind: String, Codable, Equatable, Sendable, CaseIterable {
    case subsonic
    case jellyfin
    case plex

    public var title: String {
        switch self {
        case .subsonic: return "Music server"
        case .jellyfin: return "Jellyfin"
        case .plex: return "Plex"
        }
    }
}

/// One request, as the app sends it.
public struct ServerRequest: Equatable, Sendable {
    public var url: URL
    public var method: String
    public var headers: [String: String]
    public var body: Data?

    public init(url: URL, method: String = "GET", headers: [String: String] = [:], body: Data? = nil) {
        self.url = url
        self.method = method
        self.headers = headers
        self.body = body
    }
}

/// What the app asks a music server for, whatever kind it is.
public enum ServerCall: Equatable, Sendable {
    case artists
    case artist(String)
    /// One of the album lists: alphabeticalByName, newest, recent, frequent or random.
    case albums(String, size: Int, offset: Int)
    case album(String)
    case playlists
    case playlist(String)
    case stations
    case search(String)
    /// The song was heard.
    case played(String)
    /// The key the server gave is handed back, where the server can take it.
    case signOut
}

/// An address on a server with its query, a plus sign spelled out: some servers read it as a space.
func serverAddress(_ server: URL, _ path: String, _ items: [(String, String)] = []) -> URL? {
    guard var parts = URLComponents(url: server, resolvingAgainstBaseURL: false) else { return nil }
    var base = parts.path
    while base.hasSuffix("/") { base.removeLast() }
    parts.path = base + "/" + path
    if !items.isEmpty {
        parts.queryItems = items.map { URLQueryItem(name: $0.0, value: $0.1) }
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
    }
    return parts.url
}

/// An id that is safe as a part of a path: letters, digits and dashes. Ids come from the server.
func plainID(_ id: String) -> Bool {
    !id.isEmpty && id.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }
}

/// The request for a call, or nil when that kind of server has no such thing.
public func serverRequest(_ account: ServerAccount, _ call: ServerCall) -> ServerRequest? {
    switch account.kind {
    case .subsonic: return subsonicRequest(account, call)
    case .jellyfin: return jellyfinRequest(account, call)
    case .plex: return plexRequest(account, call)
    }
}

private func subsonicRequest(_ account: ServerAccount, _ call: ServerCall) -> ServerRequest? {
    let url: URL?
    switch call {
    case .artists: url = serverRequestURL(account, "getArtists")
    case .artist(let id): url = serverRequestURL(account, "getArtist", [("id", id)])
    case .albums(let list, let size, let offset): url = serverRequestURL(account, "getAlbumList2", [("type", list), ("size", String(size)), ("offset", String(offset))])
    case .album(let id): url = serverRequestURL(account, "getAlbum", [("id", id)])
    case .playlists: url = serverRequestURL(account, "getPlaylists")
    case .playlist(let id): url = serverRequestURL(account, "getPlaylist", [("id", id)])
    case .stations: url = serverRequestURL(account, "getInternetRadioStations")
    case .search(let term): url = serverRequestURL(account, "search3", [("query", term), ("artistCount", "5"), ("albumCount", "10"), ("songCount", "40")])
    case .played(let id): url = serverRequestURL(account, "scrobble", [("id", id), ("submission", "true")])
    // The token is worked out from the password on this device. There is nothing to hand back.
    case .signOut: url = nil
    }
    return url.map { ServerRequest(url: $0) }
}

/// Reading a reply: what kind of server it came from, and the answer's status.
public func readServerArtists(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerArtist], ServerFailure> {
    switch kind {
    case .subsonic: return parseServerArtists(data)
    case .jellyfin: return jellyfinItems(data, status).map { $0.compactMap(\.artist) }
    case .plex: return plexItems(data, status).map { $0.compactMap(\.artist) }
    }
}

/// An artist's albums, oldest first where the server knows the year.
public func readServerArtist(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerAlbum], ServerFailure> {
    if kind == .subsonic { return parseServerArtist(data) }
    return readServerAlbums(kind, data, status: status).map { albums in
        albums.enumerated().sorted { lhs, rhs in
            let a = lhs.element.year ?? Int.max, b = rhs.element.year ?? Int.max
            return a != b ? a < b : lhs.offset < rhs.offset
        }.map(\.element)
    }
}

public func readServerAlbums(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerAlbum], ServerFailure> {
    switch kind {
    case .subsonic: return parseServerAlbums(data)
    case .jellyfin: return jellyfinItems(data, status).map { distinctAlbums($0.compactMap(\.album)) }
    case .plex: return plexItems(data, status).map { distinctAlbums($0.compactMap(\.album)) }
    }
}

/// An album's songs in disc and track order, each once.
public func readServerAlbum(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerSong], ServerFailure> {
    if kind == .subsonic { return parseServerAlbum(data) }
    return readServerPlaylist(kind, data, status: status).map { songs in
        distinctAlbumSongs(songs).enumerated().sorted { lhs, rhs in
            if lhs.element.disc != rhs.element.disc { return lhs.element.disc < rhs.element.disc }
            if lhs.element.track != rhs.element.track { return lhs.element.track < rhs.element.track }
            return lhs.offset < rhs.offset
        }.map(\.element)
    }
}

public func readServerPlaylists(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerPlaylist], ServerFailure> {
    switch kind {
    case .subsonic: return parseServerPlaylists(data)
    case .jellyfin: return jellyfinItems(data, status).map { $0.compactMap(\.playlist) }
    case .plex: return plexItems(data, status).map { $0.compactMap(\.playlist) }
    }
}

/// A playlist's songs, in the order the playlist keeps them.
public func readServerPlaylist(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<[ServerSong], ServerFailure> {
    switch kind {
    case .subsonic: return parseServerPlaylist(data)
    case .jellyfin: return jellyfinItems(data, status).map { $0.compactMap(\.song) }
    case .plex: return plexItems(data, status).map { $0.compactMap(\.song) }
    }
}

public func readServerSearch(_ kind: ServerKind, _ data: Data, status: Int = 200) -> Result<ServerFinds, ServerFailure> {
    switch kind {
    case .subsonic: return parseServerSearch(data)
    case .jellyfin:
        return jellyfinItems(data, status).map { found in
            ServerFinds(
                artists: Array(found.compactMap(\.artist).prefix(5)),
                albums: Array(found.filter { $0.Type == "MusicAlbum" }.compactMap(\.album).prefix(10)),
                songs: distinctAlbumSongs(Array(found.compactMap(\.song).prefix(40)))
            )
        }
    case .plex:
        return plexItems(data, status).map { found in
            ServerFinds(
                artists: Array(found.compactMap(\.artist).prefix(5)),
                albums: Array(found.filter { $0.type == "album" }.compactMap(\.album).prefix(10)),
                songs: distinctAlbumSongs(Array(found.compactMap(\.song).prefix(40)))
            )
        }
    }
}

private func distinctAlbums(_ albums: [ServerAlbum]) -> [ServerAlbum] {
    var seen: Set<String> = []
    return albums.filter { seen.insert($0.id).inserted }
}

/// What an answer's status says went wrong, for the servers that say it that way.
private func statusFailure(_ status: Int) -> ServerFailure? {
    switch status {
    case 200..<300: return nil
    case 401: return .notAllowed("Sign in again.")
    case 403: return .notAllowed("")
    case 404: return .notFound
    default: return .other("The server answered with \(status).")
    }
}

private func trimmed(_ text: String?, or fallback: String) -> String {
    let text = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? fallback : text
}

// MARK: Jellyfin

/// The header Jellyfin wants with every request: which app and device is asking, and the key it
/// gave at sign-in. The device's id is made up for this account, and says nothing about the phone.
public func jellyfinAuthorization(device: String, token: String? = nil) -> String {
    var text = "MediaBrowser Client=\"1Pod\", Device=\"1Pod\", DeviceId=\"\(device)\", Version=\"1\""
    if let token { text += ", Token=\"\(token)\"" }
    return text
}

/// Asks an address whether it is a Jellyfin server. It answers without being signed in to.
public func jellyfinCheckURL(server: URL) -> URL? {
    serverAddress(server, "System/Info/Public")
}

public func isJellyfin(_ data: Data, status: Int) -> Bool {
    struct Reply: Decodable { var ProductName: String?; var Id: String? }
    guard status == 200, let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return false }
    return reply.Id?.isEmpty == false && reply.ProductName?.lowercased().contains("jellyfin") == true
}

public func jellyfinSignInRequest(server: URL, user: String, password: String, device: String) -> ServerRequest? {
    let name = user.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !name.isEmpty, let url = serverAddress(server, "Users/AuthenticateByName"),
          let body = try? JSONSerialization.data(withJSONObject: ["Username": name, "Pw": password], options: [.sortedKeys]) else { return nil }
    return ServerRequest(
        url: url, method: "POST",
        headers: ["Authorization": jellyfinAuthorization(device: device), "Content-Type": "application/json", "Accept": "application/json"],
        body: body
    )
}

/// The account from Jellyfin's answer. The password was sent to it once and is not in it.
public func parseJellyfinSignIn(_ data: Data, status: Int, server: URL, device: String) -> Result<ServerAccount, ServerFailure> {
    struct Reply: Decodable {
        struct User: Decodable { var Id: String; var Name: String? }
        var User: User
        var AccessToken: String
    }
    if status == 401 || status == 400 { return .failure(.wrongPassword) }
    if let failure = statusFailure(status) { return .failure(failure) }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data), plainID(reply.User.Id), plainID(reply.AccessToken) else {
        return .failure(.notThisKindOfServer)
    }
    return .success(ServerAccount(
        kind: .jellyfin, server: server, user: reply.User.Name ?? "", token: reply.AccessToken, salt: "",
        userID: reply.User.Id, device: device
    ))
}

private func jellyfinRequest(_ account: ServerAccount, _ call: ServerCall) -> ServerRequest? {
    guard let user = account.userID else { return nil }
    let headers = ["Authorization": jellyfinAuthorization(device: account.device ?? "1pod", token: account.token), "Accept": "application/json"]
    func get(_ path: String, _ items: [(String, String)], method: String = "GET") -> ServerRequest? {
        serverAddress(account.server, path, items).map { ServerRequest(url: $0, method: method, headers: headers) }
    }
    let songs = [("fields", "MediaSources,Genres"), ("enableTotalRecordCount", "false")]
    switch call {
    case .artists:
        return get("Artists/AlbumArtists", [("userId", user), ("sortBy", "SortName"), ("limit", "5000"), ("enableTotalRecordCount", "false")])
    case .artist(let id):
        guard plainID(id) else { return nil }
        return get("Items", [("userId", user), ("includeItemTypes", "MusicAlbum"), ("recursive", "true"), ("albumArtistIds", id), ("sortBy", "ProductionYear,SortName"), ("limit", "500")])
    case .albums(let list, let size, let offset):
        let page = [("startIndex", String(offset)), ("limit", String(size))]
        switch list {
        case "recent", "frequent":
            // Jellyfin notes plays by song, so the albums are those of the songs heard last or most.
            return get("Items", [("userId", user), ("includeItemTypes", "Audio"), ("recursive", "true"), ("filters", "IsPlayed"),
                                 ("sortBy", list == "recent" ? "DatePlayed" : "PlayCount"), ("sortOrder", "Descending"), ("limit", "300")])
        default:
            let sort = list == "newest" ? [("sortBy", "DateCreated"), ("sortOrder", "Descending")] : [("sortBy", list == "random" ? "Random" : "SortName")]
            return get("Items", [("userId", user), ("includeItemTypes", "MusicAlbum"), ("recursive", "true")] + sort + page)
        }
    case .album(let id):
        guard plainID(id) else { return nil }
        return get("Items", [("userId", user), ("parentId", id), ("includeItemTypes", "Audio"), ("recursive", "true"), ("sortBy", "ParentIndexNumber,IndexNumber,SortName")] + songs)
    case .playlists:
        return get("Items", [("userId", user), ("includeItemTypes", "Playlist"), ("recursive", "true"), ("sortBy", "SortName"), ("fields", "ChildCount"), ("limit", "500")])
    case .playlist(let id):
        guard plainID(id) else { return nil }
        return get("Playlists/\(id)/Items", [("userId", user)] + songs)
    case .stations:
        return nil
    case .search(let term):
        return get("Items", [("userId", user), ("searchTerm", term), ("includeItemTypes", "MusicArtist,MusicAlbum,Audio"), ("recursive", "true"), ("limit", "60")] + songs)
    case .played(let id):
        guard plainID(id) else { return nil }
        return get("UserPlayedItems/\(id)", [("userId", user)], method: "POST")
    case .signOut:
        return get("Sessions/Logout", [], method: "POST")
    }
}

private struct JellyfinItem: Decodable {
    struct Source: Decodable { var Container: String?; var Size: Int64? }
    struct Images: Decodable { var Primary: String? }

    var Id: String?
    var Name: String?
    var `Type`: String?
    var MediaType: String?
    var ProductionYear: Int?
    var AlbumArtist: String?
    var Artists: [String]?
    var Album: String?
    var AlbumId: String?
    var AlbumPrimaryImageTag: String?
    var ImageTags: Images?
    var IndexNumber: Int?
    var ParentIndexNumber: Int?
    var RunTimeTicks: Int64?
    var Container: String?
    var MediaSources: [Source]?
    var Genres: [String]?
    var ChildCount: Int?

    private var ownCover: String? { ImageTags?.Primary == nil ? nil : Id }

    var artist: ServerArtist? {
        guard `Type` == "MusicArtist", let id = Id, plainID(id) else { return nil }
        return ServerArtist(id: id, name: trimmed(Name, or: "Unknown artist"), albumCount: 0)
    }

    /// The album itself, or the album a song is on, for the lists made from songs.
    var album: ServerAlbum? {
        if `Type` == "MusicAlbum", let id = Id, plainID(id) {
            return ServerAlbum(id: id, name: trimmed(Name, or: "Untitled"), artist: trimmed(AlbumArtist ?? Artists?.first, or: "Unknown artist"),
                               year: ProductionYear.flatMap { $0 > 0 ? $0 : nil }, songCount: ChildCount ?? 0, cover: ownCover)
        }
        if `Type` == "Audio", let id = AlbumId, plainID(id) {
            return ServerAlbum(id: id, name: trimmed(Album, or: "Untitled"), artist: trimmed(AlbumArtist ?? Artists?.first, or: "Unknown artist"),
                               year: nil, songCount: 0, cover: AlbumPrimaryImageTag == nil ? nil : id)
        }
        return nil
    }

    var playlist: ServerPlaylist? {
        // One of films is not for here.
        guard `Type` == "Playlist", MediaType != "Video", let id = Id, plainID(id) else { return nil }
        return ServerPlaylist(id: id, name: trimmed(Name, or: "Untitled"), songCount: ChildCount ?? 0)
    }

    var song: ServerSong? {
        guard `Type` == "Audio" || `Type` == "AudioBook", let id = Id, plainID(id) else { return nil }
        let source = MediaSources?.first
        // Some containers are listed by all their names: "mov,mp4,m4a".
        let names = (source?.Container ?? Container ?? "").lowercased().split(separator: ",").map(String.init)
        let suffix = names.first { AudioFormat.from(extension: $0) != nil } ?? (names.contains("mp4") ? "m4a" : names.first ?? "")
        return ServerSong(
            id: id,
            title: trimmed(Name, or: "Untitled"),
            artist: trimmed(Artists?.first ?? AlbumArtist, or: "Unknown artist"),
            album: trimmed(Album, or: "Untitled"),
            albumArtist: trimmed(AlbumArtist, or: ""),
            track: max(0, IndexNumber ?? 0),
            disc: max(1, ParentIndexNumber ?? 1),
            seconds: Int(max(0, min(RunTimeTicks ?? 0, 36_000_000_000_000)) / 10_000_000),
            suffix: suffix,
            byteLength: max(0, source?.Size ?? 0),
            cover: AlbumPrimaryImageTag != nil ? AlbumId : ownCover,
            genre: Genres?.first.flatMap(cleanGenre)
        )
    }
}

private func jellyfinItems(_ data: Data, _ status: Int) -> Result<[JellyfinItem], ServerFailure> {
    struct Reply: Decodable { var Items: [JellyfinItem] }
    if let failure = statusFailure(status) { return .failure(failure) }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return .failure(.notThisKindOfServer) }
    return .success(reply.Items)
}

/// The song's own file. The player opens it by its address alone, so the key is in it.
func jellyfinSongURL(_ account: ServerAccount, song: ServerSong) -> URL? {
    guard plainID(song.id) else { return nil }
    return serverAddress(account.server, "Audio/\(song.id)/stream", [("static", "true"), ("ApiKey", account.token)])
}

func jellyfinCoverURL(_ account: ServerAccount, cover: String, size: Int) -> URL? {
    guard plainID(cover) else { return nil }
    return serverAddress(account.server, "Items/\(cover)/Images/Primary", [("maxWidth", String(size)), ("quality", "90")])
}

// MARK: Plex

/// Plex's own website and account service. Signing in goes through them, as Plex offers no other
/// way: the listener signs in on Plex's page, and the app is handed a key. After that the music
/// comes from the listener's own server.
public enum PlexService {
    static let api = URL(string: "https://plex.tv/api/v2")!

    static func headers(device: String, token: String? = nil) -> [String: String] {
        var headers = ["Accept": "application/json", "X-Plex-Client-Identifier": device, "X-Plex-Product": "1Pod", "X-Plex-Device-Name": "1Pod"]
        if let token { headers["X-Plex-Token"] = token }
        return headers
    }

    /// Starts a sign-in. The answer names it.
    public static func start(device: String) -> ServerRequest? {
        serverAddress(api, "pins", [("strong", "true")]).map { ServerRequest(url: $0, method: "POST", headers: headers(device: device)) }
    }

    /// The page to sign in on, in the browser.
    public static func page(code: String, device: String) -> URL? {
        guard plainID(code) else { return nil }
        return URL(string: "https://app.plex.tv/auth#?clientID=\(device)&code=\(code)&context%5Bdevice%5D%5Bproduct%5D=1Pod")
    }

    /// Whether the listener has signed in yet.
    public static func check(pin: Int64, device: String) -> ServerRequest? {
        serverAddress(api, "pins/\(pin)").map { ServerRequest(url: $0, headers: headers(device: device)) }
    }

    /// The servers the account can use.
    public static func servers(token: String, device: String) -> ServerRequest? {
        serverAddress(api, "resources", [("includeHttps", "1"), ("includeRelay", "1")]).map { ServerRequest(url: $0, headers: headers(device: device, token: token)) }
    }

    /// Hands the key back.
    public static func signOut(token: String, device: String) -> ServerRequest? {
        serverAddress(api, "users/signout").map { ServerRequest(url: $0, method: "DELETE", headers: headers(device: device, token: token)) }
    }
}

public struct PlexPin: Equatable, Sendable {
    public var id: Int64
    public var code: String
    /// Set once the listener has signed in.
    public var token: String?
}

public func parsePlexPin(_ data: Data) -> PlexPin? {
    struct Reply: Decodable { var id: Int64; var code: String; var authToken: String? }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    return PlexPin(id: reply.id, code: reply.code, token: reply.authToken.flatMap { $0.isEmpty ? nil : $0 })
}

/// A Plex server the account can use, and the addresses it can be reached at.
public struct PlexServer: Equatable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var token: String
    /// All of them HTTPS: at home first, then from outside, then through Plex's relay.
    public var addresses: [URL]

    public func account(device: String) -> ServerAccount? {
        guard let first = addresses.first else { return nil }
        return ServerAccount(kind: .plex, server: first, user: name, token: token, salt: "", userID: id, device: device, addresses: addresses)
    }
}

public func parsePlexServers(_ data: Data) -> [PlexServer] {
    struct Reply: Decodable {
        struct Connection: Decodable { var uri: String?; var local: Bool?; var relay: Bool?; var `protocol`: String? }
        var name: String?
        var provides: String?
        var clientIdentifier: String?
        var accessToken: String?
        var owned: Bool?
        var connections: [Connection]?
    }
    guard let replies = try? JSONDecoder().decode([Reply].self, from: data) else { return [] }
    let servers = replies.compactMap { reply -> (owned: Bool, server: PlexServer)? in
        guard (reply.provides ?? "").split(separator: ",").contains("server"),
              let id = reply.clientIdentifier, let token = reply.accessToken, !token.isEmpty else { return nil }
        func rank(_ connection: Reply.Connection) -> Int { connection.relay == true ? 2 : connection.local == true ? 0 : 1 }
        let sorted = (reply.connections ?? []).enumerated().sorted { rank($0.element) != rank($1.element) ? rank($0.element) < rank($1.element) : $0.offset < $1.offset }
        let addresses = sorted.compactMap { $0.element.uri.flatMap(URL.init(string:)) }.filter { $0.scheme?.lowercased() == "https" && $0.host?.isEmpty == false }
        return (reply.owned ?? false, PlexServer(id: id, name: trimmed(reply.name, or: "Plex"), token: token, addresses: addresses))
    }
    // The listener's own before those shared with them.
    return servers.filter(\.owned).map(\.server) + servers.filter { !$0.owned }.map(\.server)
}

/// Asks an address whether the server that should be there answers. Plex answers this to anyone.
public func plexIdentityURL(_ address: URL) -> URL? { serverAddress(address, "identity") }

public func isPlexServer(_ data: Data, status: Int, id: String) -> Bool {
    struct Reply: Decodable {
        struct Box: Decodable { var machineIdentifier: String? }
        var MediaContainer: Box
    }
    guard status == 200, let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return false }
    return reply.MediaContainer.machineIdentifier == id
}

private func plexRequest(_ account: ServerAccount, _ call: ServerCall) -> ServerRequest? {
    let headers = PlexService.headers(device: account.device ?? "1pod", token: account.token)
    func get(_ path: String, _ items: [(String, String)] = []) -> ServerRequest? {
        serverAddress(account.server, path, items).map { ServerRequest(url: $0, headers: headers) }
    }
    // Every music library on the server is read as one.
    switch call {
    case .artists:
        return get("library/all", [("type", "8"), ("sort", "titleSort:asc")])
    case .artist(let id):
        return plainID(id) ? get("library/metadata/\(id)/children") : nil
    case .albums(let list, let size, let offset):
        let page = [("X-Plex-Container-Start", String(offset)), ("X-Plex-Container-Size", String(size))]
        switch list {
        case "newest": return get("library/all", [("type", "9"), ("sort", "addedAt:desc")] + page)
        case "recent": return get("library/all", [("type", "9"), ("sort", "lastViewedAt:desc"), ("viewCount>", "1")] + page)
        case "frequent": return get("library/all", [("type", "9"), ("sort", "viewCount:desc"), ("viewCount>", "1")] + page)
        case "random": return get("library/all", [("type", "9"), ("sort", "random")] + page)
        default: return get("library/all", [("type", "9"), ("sort", "titleSort:asc")] + page)
        }
    case .album(let id):
        return plainID(id) ? get("library/metadata/\(id)/children") : nil
    case .playlists:
        return get("playlists", [("playlistType", "audio")])
    case .playlist(let id):
        return plainID(id) ? get("playlists/\(id)/items") : nil
    case .stations:
        return nil
    case .search(let term):
        return get("hubs/search", [("query", term), ("limit", "40"), ("includeCollections", "0")])
    case .played(let id):
        return plainID(id) ? get(":/scrobble", [("identifier", "com.plexapp.plugins.library"), ("key", id)]) : nil
    case .signOut:
        // The key belongs to the server's owner list and is taken back on plex.tv.
        return nil
    }
}

private struct PlexItem: Decodable {
    struct Version: Decodable {
        struct File: Decodable { var key: String?; var size: Int64?; var container: String? }
        var container: String?
        var Part: [File]?
    }
    struct Tag: Decodable { var tag: String? }

    var ratingKey: String?
    var type: String?
    var title: String?
    var parentTitle: String?
    var grandparentTitle: String?
    /// The artist of one song on an album of several.
    var originalTitle: String?
    var year: Int?
    var leafCount: Int?
    var index: Int?
    var parentIndex: Int?
    var duration: Int64?
    var thumb: String?
    var parentThumb: String?
    var composite: String?
    var playlistType: String?
    var Media: [Version]?
    var Genre: [Tag]?

    var artist: ServerArtist? {
        guard type == "artist", let id = ratingKey, plainID(id) else { return nil }
        return ServerArtist(id: id, name: trimmed(title, or: "Unknown artist"), albumCount: 0)
    }

    var album: ServerAlbum? {
        guard type == "album", let id = ratingKey, plainID(id) else { return nil }
        return ServerAlbum(id: id, name: trimmed(title, or: "Untitled"), artist: trimmed(parentTitle, or: "Unknown artist"),
                           year: year.flatMap { $0 > 0 ? $0 : nil }, songCount: leafCount ?? 0, cover: plexPath(thumb))
    }

    var playlist: ServerPlaylist? {
        guard type == "playlist", playlistType == "audio", let id = ratingKey, plainID(id) else { return nil }
        return ServerPlaylist(id: id, name: trimmed(title, or: "Untitled"), songCount: leafCount ?? 0)
    }

    var song: ServerSong? {
        guard type == "track", let id = ratingKey, plainID(id), let media = Media?.first, let part = media.Part?.first, let file = plexPath(part.key) else { return nil }
        let ending = (file as NSString).pathExtension.lowercased()
        let container = (part.container ?? media.container ?? "").lowercased()
        let albumArtist = trimmed(grandparentTitle, or: "")
        return ServerSong(
            id: id,
            title: trimmed(title, or: "Untitled"),
            artist: trimmed(originalTitle, or: albumArtist.isEmpty ? "Unknown artist" : albumArtist),
            album: trimmed(parentTitle, or: "Untitled"),
            albumArtist: albumArtist,
            track: max(0, index ?? 0),
            disc: max(1, parentIndex ?? 1),
            seconds: Int(max(0, min(duration ?? 0, 3_600_000_000)) / 1000),
            suffix: AudioFormat.from(extension: ending) != nil ? ending : container == "mp4" ? "m4a" : container,
            byteLength: max(0, part.size ?? 0),
            cover: plexPath(parentThumb) ?? plexPath(thumb),
            genre: Genre?.first?.tag.flatMap(cleanGenre),
            file: file
        )
    }
}

/// A path on the server as Plex gives it. Anything that could name another host is refused: the
/// key goes with the request.
private func plexPath(_ text: String?) -> String? {
    guard let text, text.hasPrefix("/"), !text.hasPrefix("//"), !text.contains(".."), !text.contains("\\"), !text.contains("?"), !text.contains("#") else { return nil }
    return text
}

private func plexItems(_ data: Data, _ status: Int) -> Result<[PlexItem], ServerFailure> {
    struct Reply: Decodable {
        struct Results: Decodable { var Metadata: [PlexItem]? }
        struct Box: Decodable { var Metadata: [PlexItem]?; var Hub: [Results]? }
        var MediaContainer: Box
    }
    if let failure = statusFailure(status) { return .failure(failure) }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return .failure(.notThisKindOfServer) }
    return .success((reply.MediaContainer.Metadata ?? []) + (reply.MediaContainer.Hub ?? []).flatMap { $0.Metadata ?? [] })
}

func plexSongURL(_ account: ServerAccount, song: ServerSong) -> URL? {
    guard let file = plexPath(song.file) else { return nil }
    return serverAddress(account.server, String(file.dropFirst()), [("X-Plex-Token", account.token)])
}

func plexCoverURL(_ account: ServerAccount, cover: String, size: Int) -> URL? {
    guard let path = plexPath(cover) else { return nil }
    return serverAddress(account.server, "photo/:/transcode", [("width", String(size)), ("height", String(size)), ("minSize", "1"), ("url", path), ("X-Plex-Token", account.token)])
}
