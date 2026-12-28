import Foundation
import OnePodCore
import Security
import SwiftUI
import UIKit

/// One row on a music server page: a place to open, a song to play, or a radio station to tune to.
enum ServerEntry: Equatable {
    case place(ServerPlace, hint: String, cover: String?)
    case song(ServerSong)
    case station(ServerStation)
}

/// The listener's own music server: Navidrome or anything else that speaks the Subsonic API,
/// Jellyfin, or Plex. The password is turned into the token the API asks for, or handed to the
/// server for a key, and then let go. The token is kept in the keychain, on this device only.
/// Every request goes to that one server over HTTPS, but two: a radio station on its list is asked
/// for directly, when the listener tunes to it, and nothing about the account goes with that; and
/// signing in to Plex goes through plex.tv, as Plex has no other way.
@MainActor
@Observable
final class MusicServer {
    private(set) var account: ServerAccount?
    private(set) var listings: [String: [ServerEntry]] = [:]
    private(set) var loading: Set<String> = []
    /// What went wrong for a place that could not be listed, by its key.
    private(set) var failed: [String: String] = [:]
    private(set) var signingIn = false
    /// What the sign-in sheet says under its button.
    private(set) var note = ""
    /// The Plex servers to choose from, when the account signed in with has several.
    private(set) var plexChoices: [PlexServer] = []
    /// Goes up when a cover arrives, so whatever asked for it draws again.
    private(set) var arrivals = 0
    /// Called when a cover has arrived, for whoever shows covers outside the views.
    @ObservationIgnored var onArrival: (() -> Void)?
    /// Called when the listener signs in or out.
    @ObservationIgnored var onAccountChange: (() -> Void)?

    /// When each place was read from the server.
    @ObservationIgnored private var listed: [String: Date] = [:]
    /// Long lists the server stopped answering for part way through.
    @ObservationIgnored private var cutShort: Set<String> = []
    @ObservationIgnored private let cache: URL
    @ObservationIgnored private let session: URLSession
    /// For a station's own address, which is not the server's: its redirects lead where they lead.
    /// Nothing about the account goes with it.
    @ObservationIgnored private let stations: URLSession
    @ObservationIgnored private let covers = CoverCache(megabytes: 48)
    @ObservationIgnored private var coverAsked: Set<String> = []
    /// Covers waiting for the server, the newest last. The newest is what is on screen now, so it goes first.
    @ObservationIgnored private var coverQueue: [String] = []
    @ObservationIgnored private var coverFetching = 0
    /// Covers being fetched now. Signing out stops them.
    @ObservationIgnored private var coverJobs: [String: Task<Void, Never>] = [:]
    /// Goes up at every sign-out, so a cover asked for before it is let go when it comes.
    @ObservationIgnored private var signedOut = 0
    /// Covers the server did not give: how many times, and when last. Asked again later, each time later.
    @ObservationIgnored private var coverFailures: [String: (count: Int, at: Date)] = [:]
    /// How many covers are asked of the server at once. More would only wait in line there.
    private static let coverLanes = 4
    @ObservationIgnored private var signIn: Task<Void, Never>?
    /// When a Plex server's addresses were last tried one after another.
    @ObservationIgnored private var lastSearch = Date.distantPast

    /// What the listener is looking for on the server, and what it found: the artists, then the
    /// albums, then the songs.
    var query = "" {
        didSet { if query != oldValue { searchSoon() } }
    }
    var keyIndex = SearchKeys.start
    private(set) var results: [ServerEntry] = []
    private(set) var searching = false
    private(set) var searchNote = ""
    @ObservationIgnored private var searchTask: Task<Void, Never>?

    init() {
        cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("1Pod-server", isDirectory: true)
        try? FileManager.default.createDirectory(at: cache.appendingPathComponent("covers", isDirectory: true), withIntermediateDirectories: true)
        // Every address carries the token, so nothing is written to a shared cache or a cookie jar.
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.httpAdditionalHeaders = ["User-Agent": "1Pod (\(UIDevice.current.model))"]
        // A redirect is followed only on the same server: every address carries the token.
        session = URLSession(configuration: configuration, delegate: SameServerRedirects(), delegateQueue: nil)
        stations = URLSession(configuration: configuration)
        account = ServerKeychain.load()
    }

    var host: String { account?.server.host ?? "" }

    // MARK: Signing in

    func connect(address: String, user: String, password: String) {
        guard let server = musicServerURL(address) else {
            note = address.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("http://")
                ? "The address has to start with https."
                : "That does not look like a server address."
            return
        }
        signIn?.cancel()
        plexChoices = []
        signingIn = true
        let name = server.host ?? "the server"
        note = "Contacting \(name)…"
        signIn = Task {
            defer { if !Task.isCancelled { signingIn = false } }
            // A Jellyfin server says what it is to anyone who asks. Anything else is asked as Navidrome is.
            if let check = jellyfinCheckURL(server: server), let (data, response) = try? await session.data(from: check),
               isJellyfin(data, status: (response as? HTTPURLResponse)?.statusCode ?? 0) {
                await signInToJellyfin(server, user: user, password: password)
                return
            }
            if Task.isCancelled { return }
            guard let made = ServerAccount(server: server, user: user, password: password, salt: Self.salt()) else {
                note = "Enter your name and password."
                return
            }
            guard let url = serverRequestURL(made, "ping") else {
                note = "Could not reach \(name)."
                return
            }
            let answer = try? await session.data(from: url)
            // Cancelled, or tried again with another address: that attempt says nothing more.
            if Task.isCancelled { return }
            guard let (data, response) = answer else {
                note = "Could not reach \(name)."
                return
            }
            if let failure = parseServerPing(data) {
                let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                note = Self.explain(failure, status: status)
                return
            }
            take(made)
        }
    }

    private func signInToJellyfin(_ server: URL, user: String, password: String) async {
        let device = UUID().uuidString.lowercased()
        guard let request = jellyfinSignInRequest(server: server, user: user, password: password, device: device) else {
            note = "Enter your name and password."
            return
        }
        let answer = await send(request)
        if Task.isCancelled { return }
        guard let answer else {
            note = "Could not reach \(server.host ?? "the server")."
            return
        }
        switch parseJellyfinSignIn(answer.data, status: answer.status, server: server, device: device) {
        case .success(let made): take(made)
        case .failure(let failure): note = Self.explain(failure, status: answer.status)
        }
    }

    /// Signs in on Plex's own page, in the browser. The app is handed a key when that is done.
    func connectPlex() {
        signIn?.cancel()
        plexChoices = []
        signingIn = true
        note = "Contacting Plex…"
        let device = UUID().uuidString.lowercased()
        signIn = Task {
            defer { if !Task.isCancelled { signingIn = false } }
            guard let start = PlexService.start(device: device), let answer = await send(start),
                  let pin = parsePlexPin(answer.data), let page = PlexService.page(code: pin.code, device: device),
                  let check = PlexService.check(pin: pin.id, device: device)
            else {
                if !Task.isCancelled { note = "Could not reach Plex." }
                return
            }
            if Task.isCancelled { return }
            note = "Finish signing in in your browser, then come back here."
            await UIApplication.shared.open(page)
            // Plex keeps the sign-in open for half an hour.
            for _ in 0..<800 {
                try? await Task.sleep(for: .seconds(2))
                if Task.isCancelled { return }
                guard let reply = await send(check), let token = parsePlexPin(reply.data)?.token else { continue }
                await choosePlexServer(token: token, device: device)
                return
            }
            note = "The sign-in timed out. Try again."
        }
    }

    private func choosePlexServer(token: String, device: String) async {
        note = "Looking for your server…"
        plexDevice = device
        guard let request = PlexService.servers(token: token, device: device) else { return }
        let found = await send(request)
        if Task.isCancelled { return }
        let servers = found.map { parsePlexServers($0.data) } ?? []
        switch servers.count {
        case 0: note = found == nil ? "Could not reach Plex." : "That account has no Plex server."
        case 1: await usePlex(servers[0])
        default:
            plexChoices = servers
            note = "Choose a server."
        }
    }

    @ObservationIgnored private var plexDevice = ""

    /// One of several servers was picked in the sheet.
    func choosePlex(_ server: PlexServer) {
        signIn?.cancel()
        signingIn = true
        signIn = Task {
            defer { if !Task.isCancelled { signingIn = false } }
            await usePlex(server)
        }
    }

    private func usePlex(_ server: PlexServer) async {
        note = "Contacting \(server.name)…"
        guard var made = server.account(device: plexDevice) else {
            note = "\(server.name) offers no secure address."
            return
        }
        guard let address = await answering(server.addresses, id: server.id) else {
            if !Task.isCancelled { note = "Could not reach \(server.name). Is it on, and open to this network?" }
            return
        }
        if Task.isCancelled { return }
        made.server = address
        take(made)
    }

    /// The first of a Plex server's addresses that answers as that server. All are asked at once.
    private func answering(_ addresses: [URL], id: String) async -> URL? {
        let session = session
        let asked = addresses.map { address in
            Task { () -> Bool in
                guard let url = plexIdentityURL(address) else { return false }
                var request = URLRequest(url: url, timeoutInterval: 8)
                request.setValue("application/json", forHTTPHeaderField: "Accept")
                guard let (data, response) = try? await session.data(for: request) else { return false }
                return isPlexServer(data, status: (response as? HTTPURLResponse)?.statusCode ?? 0, id: id)
            }
        }
        defer { asked.forEach { $0.cancel() } }
        for (address, job) in zip(addresses, asked) where await job.value { return address }
        return nil
    }

    private func take(_ made: ServerAccount) {
        ServerKeychain.save(made)
        account = made
        listings = [:]
        listed = [:]
        cutShort = []
        failed = [:]
        plexChoices = []
        note = ""
        onAccountChange?()
    }

    // MARK: Requests

    private func send(_ request: ServerRequest) async -> (data: Data, status: Int)? {
        var made = URLRequest(url: request.url)
        made.httpMethod = request.method
        made.httpBody = request.body
        for (name, value) in request.headers { made.setValue(value, forHTTPHeaderField: name) }
        guard let (data, response) = try? await session.data(for: made) else { return nil }
        return (data, (response as? HTTPURLResponse)?.statusCode ?? 0)
    }

    /// Asks the server for something. A Plex server that does not answer is looked for at its other
    /// addresses once: at home and away it is reached at different ones.
    private func ask(_ call: ServerCall) async -> (data: Data, status: Int)? {
        guard let asked = account, let request = serverRequest(asked, call) else { return nil }
        if let answer = await send(request) { return answer }
        guard !Task.isCancelled, asked.kind == .plex, let id = asked.userID, let addresses = asked.addresses,
              Date.now.timeIntervalSince(lastSearch) > 20 else { return nil }
        lastSearch = .now
        guard let address = await answering(addresses, id: id), account == asked else { return nil }
        var moved = asked
        moved.server = address
        ServerKeychain.save(moved)
        account = moved
        guard let again = serverRequest(moved, call) else { return nil }
        return await send(again)
    }

    func cancelSignIn() {
        signIn?.cancel()
        signingIn = false
        plexChoices = []
        note = ""
    }

    func disconnect() {
        signIn?.cancel()
        // The key is handed back, where the server takes it. Whether it answers or not, it is gone from here.
        if let account, let back = serverRequest(account, .signOut) { Task { _ = await send(back) } }
        ServerKeychain.delete()
        account = nil
        listings = [:]
        listed = [:]
        cutShort = []
        failed = [:]
        query = ""
        covers.removeAll()
        coverAsked = []
        coverQueue = []
        coverFailures = [:]
        // What is on its way stops, and whatever still arrives is not kept: it was the old account's,
        // and the folder it would be written to is the one made afresh below.
        signedOut += 1
        for job in coverJobs.values { job.cancel() }
        coverJobs = [:]
        coverFetching = 0
        try? FileManager.default.removeItem(at: cache)
        try? FileManager.default.createDirectory(at: cache.appendingPathComponent("covers", isDirectory: true), withIntermediateDirectories: true)
        onAccountChange?()
    }

    private static func salt() -> String {
        let letters = Array("abcdefghijklmnopqrstuvwxyz0123456789")
        var generator = SystemRandomNumberGenerator()
        return String((0..<16).map { _ in letters[Int(generator.next() % UInt64(letters.count))] })
    }

    private static func explain(_ failure: ServerFailure, status: Int) -> String {
        switch failure {
        case .wrongPassword: return "The name or the password is wrong."
        case .notAllowed(let message):
            return message.isEmpty ? "The server refused this sign-in." : "The server refused this sign-in: \(message)"
        case .notFound: return "The server did not find that."
        case .notThisKindOfServer:
            return status == 404 || status == 0
                ? "That address answered, but it is not a Jellyfin, Navidrome or Subsonic server."
                : "That address answered with \(status), not as a Jellyfin, Navidrome or Subsonic server."
        case .other(let message): return message.isEmpty ? "The server could not do that." : message
        }
    }

    // MARK: Browsing

    /// The rows of the top page. They are always the same and need nothing from the server.
    static let rootEntries: [ServerEntry] = [
        .place(ServerPlace(kind: .artists, title: "Artists"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .albums, id: "alphabeticalByName", title: "Albums"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .albums, id: "newest", title: "Recently Added"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .albums, id: "recent", title: "Recently Played"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .albums, id: "frequent", title: "Most Played"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .albums, id: "random", title: "Random Albums"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .playlists, title: "Playlists"), hint: "›", cover: nil),
        .place(ServerPlace(kind: .radio, title: "Radio"), hint: "›", cover: nil),
    ]

    func entries(_ place: ServerPlace) -> [ServerEntry]? {
        guard place.kind == .root else { return listings[place.key] }
        // Only a Subsonic server keeps a list of stations.
        guard account?.kind != .subsonic else { return Self.rootEntries }
        return Self.rootEntries.filter { if case .place(let next, _, _) = $0 { return next.kind != .radio } else { return true } }
    }

    /// The songs on an album or playlist page, in its order.
    func songs(_ place: ServerPlace) -> [ServerSong] {
        (listings[place.key] ?? []).compactMap { if case .song(let song) = $0 { return song } else { return nil } }
    }

    /// The stations on the radio page, in its order.
    func stations(_ place: ServerPlace) -> [ServerStation] {
        (listings[place.key] ?? []).compactMap { if case .station(let station) = $0 { return station } else { return nil } }
    }

    /// Asks for a place's rows unless they are here. `fresh` is for a place being opened: rows read
    /// some minutes ago are asked for again, and shown until the new ones come. Coming back to a
    /// place leaves it as it was.
    func list(_ place: ServerPlace, force: Bool = false, fresh: Bool = false) {
        guard account != nil, place.kind != .root, !loading.contains(place.key) else { return }
        let random = place.kind == .albums && place.id == "random"
        if fresh, random { listings[place.key] = nil }
        let old = fresh && Date.now.timeIntervalSince(listed[place.key] ?? .distantPast) > 300
        guard force || old || listings[place.key] == nil else { return }
        loading.insert(place.key)
        failed[place.key] = nil
        Task {
            defer { loading.remove(place.key) }
            let asked = account
            let answer = await fetch(place)
            await PageClock.settled()
            // Signed out, or in to another server, in the meantime.
            guard account?.token == asked?.token else { return }
            switch answer {
            case .success(let found):
                if listings[place.key] != found { listings[place.key] = found }
                // The start of a long list is shown, with a row to ask for the rest.
                let cut = cutShort.contains(place.key)
                listed[place.key] = cut ? nil : .now
                if cut { failed[place.key] = "Could not load the rest." }
            case .failure(let failure):
                // Rows read before stay, unless they were not all of them.
                if listings[place.key] == nil || cutShort.contains(place.key) { failed[place.key] = Self.explain(failure, status: 200) }
            }
        }
    }

    private func fetch(_ place: ServerPlace) async -> Result<[ServerEntry], ServerFailure> {
        guard let kind = account?.kind else { return .failure(.wrongPassword) }
        let unreachable = ServerFailure.other("Could not reach \(host).")
        func albums(_ found: [ServerAlbum], hint: (ServerAlbum) -> String) -> [ServerEntry] {
            found.map { .place(ServerPlace(kind: .album, id: $0.id, title: $0.name), hint: hint($0), cover: $0.cover) }
        }
        switch place.kind {
        case .root:
            return .success(entries(.root) ?? [])
        case .artists:
            guard let answer = await ask(.artists) else { return .failure(unreachable) }
            return readServerArtists(kind, answer.data, status: answer.status).map { found in
                found.map { .place(ServerPlace(kind: .artist, id: $0.id, title: $0.name), hint: "›", cover: nil) }
            }
        case .artist:
            guard let answer = await ask(.artist(place.id)) else { return .failure(unreachable) }
            return readServerArtist(kind, answer.data, status: answer.status).map { albums($0) { $0.year.map(String.init) ?? "›" } }
        case .albums:
            // A–Z is read a page at a time, up to five thousand albums. The other lists are short.
            let pages = place.id == "alphabeticalByName" ? 10 : 1
            let size = place.id == "alphabeticalByName" ? 500 : 100
            var found: [ServerAlbum] = []
            cutShort.remove(place.key)
            for page in 0..<pages {
                guard let answer = await ask(.albums(place.id, size: size, offset: page * size)) else {
                    if found.isEmpty { return .failure(unreachable) }
                    cutShort.insert(place.key)
                    return .success(albums(found) { $0.artist })
                }
                switch readServerAlbums(kind, answer.data, status: answer.status) {
                case .success(let more):
                    found += more
                    if more.count < size { return .success(albums(found) { $0.artist }) }
                case .failure(let failure):
                    if found.isEmpty { return .failure(failure) }
                    cutShort.insert(place.key)
                    return .success(albums(found) { $0.artist })
                }
            }
            return .success(albums(found) { $0.artist })
        case .album:
            guard let answer = await ask(.album(place.id)) else { return .failure(unreachable) }
            return readServerAlbum(kind, answer.data, status: answer.status).map { $0.map { .song($0) } }
        case .playlists:
            guard let answer = await ask(.playlists) else { return .failure(unreachable) }
            return readServerPlaylists(kind, answer.data, status: answer.status).map { found in
                found.map { .place(ServerPlace(kind: .playlist, id: $0.id, title: $0.name), hint: "\($0.songCount)", cover: nil) }
            }
        case .radio:
            guard let answer = await ask(.stations) else { return .failure(unreachable) }
            return parseServerStations(answer.data).map { $0.map { .station($0) } }
        case .playlist:
            guard let answer = await ask(.playlist(place.id)) else { return .failure(unreachable) }
            return readServerPlaylist(kind, answer.data, status: answer.status).map { $0.map { .song($0) } }
        }
    }

    // MARK: Search

    /// Waits for typing to settle, then asks the server.
    private func searchSoon() {
        searchTask?.cancel()
        let term = query.trimmingCharacters(in: .whitespaces)
        guard term.count >= 2, let asked = account else {
            results = []
            searching = false
            searchNote = ""
            return
        }
        searching = true
        searchTask = Task {
            try? await Task.sleep(for: .milliseconds(650))
            guard !Task.isCancelled else { return }
            let answer = await ask(.search(term))
            // Typed on, or signed out, in the meantime. A Plex server may have been found at another address.
            guard !Task.isCancelled, account?.token == asked.token else { return }
            switch answer.map({ readServerSearch(asked.kind, $0.data, status: $0.status) }) ?? .failure(.other("Could not reach \(host).")) {
            case .success(let found):
                results = found.artists.map { .place(ServerPlace(kind: .artist, id: $0.id, title: $0.name), hint: "Artist", cover: nil) }
                    + found.albums.map { .place(ServerPlace(kind: .album, id: $0.id, title: $0.name), hint: "Album", cover: $0.cover) }
                    + found.songs.map { .song($0) }
                searchNote = results.isEmpty ? "Nothing on the server matches." : ""
            case .failure(let failure):
                results = []
                searchNote = Self.explain(failure, status: answer?.status ?? 0)
            }
            searching = false
        }
    }

    // MARK: Radio

    /// The addresses in a list a station points at, such as a .pls or .m3u file, or nothing when
    /// it is not one. The station is asked, not the server, and only the start of the answer is read.
    func addresses(inListAt url: URL) async -> [URL] {
        guard url.scheme == "https", let (bytes, response) = try? await stations.bytes(from: url) else { return [] }
        // A station that answers with sound instead would go on for ever.
        defer { bytes.task.cancel() }
        guard let reply = response as? HTTPURLResponse, reply.statusCode == 200,
              isStationList(reply.url ?? url, contentType: reply.value(forHTTPHeaderField: "Content-Type")) || isStationList(url)
        else { return [] }
        var data = Data()
        do {
            for try await byte in bytes {
                data.append(byte)
                if data.count >= 65_536 { break }
            }
        } catch {}
        return parseStationList(data).flatMap(stationAddresses)
    }

    // MARK: Songs and covers

    /// Where the song plays from. AVPlayer streams it, asking the server for pieces as it goes.
    func streamURL(_ song: ServerSong) -> URL? {
        account.flatMap { serverSongURL($0, song: song) }
    }

    /// Tells the server a song was heard, so its Recently Played and Most Played lists stay true.
    func scrobble(_ song: ServerSong) {
        Task { _ = await ask(.played(song.id)) }
    }

    /// A cover from the server: ready, on its way, or not there. Once fetched it is kept on the
    /// phone. Reading it back and decoding it happen off the main thread, so the wheel never waits.
    /// Only what is drawn asks: a list of albums asks for the rows on screen, not for all of them.
    func cover(_ id: String?) -> CoverState {
        _ = arrivals
        guard let id, !id.isEmpty, account != nil else { return .none }
        if let image = covers.image(id) { return .ready(image) }
        if let failed = coverFailures[id], failed.count >= 4 || Date.now < failed.at.addingTimeInterval(Self.retryDelay(failed.count)) {
            return .none
        }
        if coverAsked.contains(id) {
            // Asked again while it waits for the server: it is on screen now, so it goes first.
            if let at = coverQueue.firstIndex(of: id), at != coverQueue.count - 1 { coverQueue.append(coverQueue.remove(at: at)) }
            return .pending
        }
        coverAsked.insert(id)
        let file = coverFile(id)
        let started = signedOut
        Task {
            // One kept on the phone is read at once, without waiting for the server's turn.
            let kept = await Task.detached(priority: .userInitiated) { () -> UIImage? in
                (try? Data(contentsOf: file)).flatMap { Lookup.picture($0) }
            }.value
            guard signedOut == started else { return }
            if let kept {
                finishCover(id, kept)
            } else {
                coverQueue.append(id)
                pumpCovers()
            }
        }
        return .pending
    }

    private func coverFile(_ id: String) -> URL {
        cache.appendingPathComponent("covers", isDirectory: true).appendingPathComponent(stableName(id) + ".jpg")
    }

    /// Asked again after 15 seconds, then a minute, then four; after that not until the app is opened again.
    private static func retryDelay(_ failures: Int) -> TimeInterval {
        [0, 15, 60, 240][min(max(failures, 0), 3)]
    }

    /// Starts the newest waiting covers, a few at a time.
    private func pumpCovers() {
        while coverFetching < Self.coverLanes, let id = coverQueue.popLast() {
            coverFetching += 1
            let account = account
            let file = coverFile(id)
            let session = session
            let started = signedOut
            coverJobs[id] = Task {
                var answer: (data: Data, image: UIImage)?
                if let account, let url = serverCoverURL(account, cover: id, size: 600),
                   let (data, response) = try? await session.data(from: url),
                   (response as? HTTPURLResponse)?.statusCode == 200 {
                    answer = await Task.detached(priority: .userInitiated) { () -> (data: Data, image: UIImage)? in
                        Lookup.picture(data).map { (data, $0) }
                    }.value
                }
                // Signed out while it came: it belongs to the old account and is not kept.
                guard signedOut == started else { return }
                coverJobs[id] = nil
                coverFetching -= 1
                if let answer { try? answer.data.write(to: file, options: .atomic) }
                if answer != nil { await PageClock.settled() }
                guard signedOut == started else { return }
                finishCover(id, answer?.image)
                pumpCovers()
            }
        }
    }

    private func finishCover(_ id: String, _ image: UIImage?) {
        coverAsked.remove(id)
        if let image {
            coverFailures[id] = nil
            covers.hold(image, id)
            arrivals += 1
            onArrival?()
            return
        }
        // Not on the server, or not reachable now. Asked for again by itself after a while, if it is
        // still on screen: the screen is drawn again then, which asks.
        let failures = (coverFailures[id]?.count ?? 0) + 1
        coverFailures[id] = (failures, .now)
        guard failures < 4 else { return }
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(Self.retryDelay(failures) + 0.5))
            self?.arrivals += 1
        }
    }

    /// The cover's bytes as the server sends them, for a song being kept on the phone.
    func coverBytes(_ id: String?) async -> Data? {
        guard let id, !id.isEmpty, let account, let url = serverCoverURL(account, cover: id, size: 1200),
              let (data, response) = try? await session.data(from: url), (response as? HTTPURLResponse)?.statusCode == 200
        else { return nil }
        return data
    }

    /// Downloads a song's file, as it is on the server, to a file of the app's own. The download
    /// goes straight to disk, however large the file.
    func download(_ song: ServerSong, into directory: URL) async throws -> URL {
        guard let account, let url = serverSongURL(account, song: song) else { throw URLError(.userAuthenticationRequired) }
        let (temporary, response) = try await session.download(from: url)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            try? FileManager.default.removeItem(at: temporary)
            throw URLError(.badServerResponse)
        }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let suffix = song.suffix.filter { $0.isLetter || $0.isNumber }
        let destination = directory.appendingPathComponent(UUID().uuidString + "." + (suffix.isEmpty ? "mp3" : suffix))
        try FileManager.default.moveItem(at: temporary, to: destination)
        return destination
    }
}

/// The account lives in the keychain, on this device only, and is not part of any backup that leaves it.
private enum ServerKeychain {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.1pod.player.musicserver",
        kSecAttrAccount as String: "account",
    ]

    static func save(_ account: ServerAccount) {
        guard let data = try? JSONEncoder().encode(account) else { return }
        SecItemDelete(query as CFDictionary)
        var item = query
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }

    static func load() -> ServerAccount? {
        EarlierInstallation.forgotten
        var find = query
        find[kSecReturnData as String] = true
        find[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(find as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(ServerAccount.self, from: data)
    }

    static func delete() {
        SecItemDelete(query as CFDictionary)
    }
}

/// Typing an address and a password with a click wheel would be unkind, so this one screen is not on the LCD.
struct ServerSetupSheet: View {
    @Bindable var model: AppModel
    @State private var address = ""
    @State private var user = ""
    @State private var password = ""
    @FocusState private var field: Field?

    private enum Field { case address, user, password }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("music.example.org", text: $address)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($field, equals: .address)
                        .submitLabel(.next)
                        .onSubmit { field = .user }
                } header: {
                    Text("Server address")
                } footer: {
                    Text("Jellyfin, Navidrome, or any server that speaks the Subsonic API. The address has to start with https.")
                }
                Section {
                    TextField("Name", text: $user)
                        .textContentType(.username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($field, equals: .user)
                        .submitLabel(.next)
                        .onSubmit { field = .password }
                    SecureField("Password", text: $password)
                        .textContentType(.password)
                        .focused($field, equals: .password)
                        .submitLabel(.go)
                        .onSubmit(connect)
                } header: {
                    Text("Your account on it")
                } footer: {
                    Text("1Pod does not keep your password. It keeps the key the server asks for in its place, on this iPhone only, and talks to this server and no other.")
                }
                Section {
                    Button(model.server.signingIn ? "Signing in…" : "Sign in", action: connect)
                        .disabled(model.server.signingIn || address.trimmingCharacters(in: .whitespaces).isEmpty || user.isEmpty)
                } footer: {
                    Text(model.server.note)
                }
                if model.server.plexChoices.isEmpty {
                    Section {
                        Button("Sign in with Plex") { model.server.connectPlex() }
                            .disabled(model.server.signingIn)
                    } header: {
                        Text("Or")
                    } footer: {
                        Text("Your browser opens Plex's own page. 1Pod then plays from your Plex server.")
                    }
                } else {
                    Section("Your Plex servers") {
                        ForEach(model.server.plexChoices) { choice in
                            Button(choice.name) { model.server.choosePlex(choice) }
                                .disabled(model.server.signingIn)
                        }
                    }
                }
            }
            .navigationTitle("Music server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.server.cancelSignIn()
                        model.showServerSetup = false
                    }
                }
            }
        }
        .presentationDetents([.large])
        .onChange(of: model.server.account) { _, account in
            if account != nil {
                password = ""
                model.showServerSetup = false
            }
        }
    }

    private func connect() {
        model.server.connect(address: address, user: user, password: password)
    }
}

// MARK: Lyrics

/// Lyrics from a Lyrica server the listener runs: Settings › Advanced › Lyrics. A song's artist and
/// title go to that one server over HTTPS, and nothing else does: only when the listener opens
/// the song's lyrics, and for the song after it in the list, so a change of song finds its words
/// ready. Answers are kept in the app's caches by track id; "none" is believed for a day.
@MainActor
@Observable
final class LyricsServer {
    /// What the LCD shows for a song.
    enum State: Equatable {
        case loading
        case found(Lyrics)
        case notFound
        case failed
    }

    private(set) var checking = false
    /// What the sheet says under its button.
    private(set) var note = ""
    /// Answers for this session, by track and the names it was asked with.
    private(set) var states: [String: Remembered] = [:]
    /// Called with the address once it has answered as a Lyrica server.
    @ObservationIgnored var onConnect: ((URL) -> Void)?

    struct Remembered: Equatable {
        var state: State
        /// The kept answer behind a found or none, to know when a none has run out.
        var entry: LyricsCacheEntry?
    }

    @ObservationIgnored private let cache: URL
    @ObservationIgnored private let session: URLSession
    @ObservationIgnored private var check: Task<Void, Never>?
    @ObservationIgnored private var asking: [String: Task<Void, Never>] = [:]

    init() {
        cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("1Pod-lyrics", isDirectory: true)
        try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
        // The answers are kept here, by track. Nothing is left in a shared cache or a cookie jar.
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        // The server asks its sources one after another, and gives up on them after a minute.
        configuration.timeoutIntervalForRequest = 65
        configuration.httpAdditionalHeaders = ["User-Agent": "1Pod"]
        // Lyrics go to the listener's own server and nowhere else, redirects included.
        session = URLSession(configuration: configuration, delegate: SameServerRedirects(), delegateQueue: nil)
    }

    // MARK: Turning it on

    func connect(_ typed: String) {
        guard let server = lyricaServerURL(typed) else {
            note = typed.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("http://")
                ? "The address has to start with https."
                : "That does not look like a server address."
            return
        }
        check?.cancel()
        checking = true
        let name = server.host ?? "the server"
        note = "Contacting \(name)…"
        check = Task {
            defer { checking = false }
            guard let url = lyricaHealthURL(server: server),
                  let (data, response) = try? await session.data(from: url)
            else {
                if !Task.isCancelled { note = "Could not reach \(name)." }
                return
            }
            guard !Task.isCancelled else { return }
            guard isLyricaHealthy(data, status: (response as? HTTPURLResponse)?.statusCode ?? 0) else {
                note = "That address answered, but not as a Lyrica server."
                return
            }
            note = ""
            onConnect?(server)
        }
    }

    func cancelCheck() {
        check?.cancel()
        checking = false
        note = ""
    }

    /// Lyrics was turned off: every answer is let go, and nothing more is asked.
    func forget() {
        cancelCheck()
        for task in asking.values { task.cancel() }
        asking = [:]
        states = [:]
        try? FileManager.default.removeItem(at: cache)
        try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
    }

    // MARK: Asking

    private func key(_ track: Track) -> String? {
        lyricsQuery(for: track).map { "\(track.id.rawValue)\n\($0.artist)\n\($0.title)" }
    }

    /// What is known about a song's lyrics, or nil when nothing has been asked yet.
    func state(for track: Track) -> State? {
        guard let key = key(track), let known = states[key] else { return nil }
        if let entry = known.entry, !lyricsCacheEntryIsFresh(entry, for: track, nowMillis: Self.now) { return nil }
        return known.state
    }

    /// Finds a song's lyrics: in memory, then in the caches, then on the server. A failure is asked
    /// again only when `again` is set, which is when the listener opens the lyrics.
    func load(_ track: Track, from server: URL, again: Bool = false) {
        guard let key = key(track), let query = lyricsQuery(for: track), asking[key] == nil else { return }
        switch state(for: track) {
        case .found, .notFound, .loading: return
        case .failed: if !again { return }
        case nil: break
        }
        states[key] = Remembered(state: .loading)
        let file = cache.appendingPathComponent(lyricsCacheFileName(for: track.id))
        let session = session
        asking[key] = Task {
            defer { asking[key] = nil }
            let kept = await Task.detached(priority: .userInitiated) { () -> LyricsCacheEntry? in
                guard let data = try? Data(contentsOf: file) else { return nil }
                return try? JSONDecoder().decode(LyricsCacheEntry.self, from: data)
            }.value
            // Lyrics may have been turned off while the file was read.
            guard !Task.isCancelled else { return }
            if let kept, lyricsCacheEntryIsFresh(kept, for: track, nowMillis: Self.now) {
                states[key] = Remembered(state: kept.lyrics.map { .found($0) } ?? .notFound, entry: kept)
                return
            }
            guard let url = lyricaRequestURL(server: server, artist: query.artist, title: query.title),
                  let (data, _) = try? await session.data(from: url)
            else {
                if !Task.isCancelled { states[key] = Remembered(state: .failed) }
                return
            }
            guard !Task.isCancelled else { return }
            let entry: LyricsCacheEntry
            switch parseLyricaReply(data) {
            case .found(let lyrics):
                entry = LyricsCacheEntry(track: track.id.rawValue, artist: query.artist, title: query.title, savedAt: Self.now, lyrics: lyrics)
            case .notFound:
                entry = LyricsCacheEntry(track: track.id.rawValue, artist: query.artist, title: query.title, savedAt: Self.now, lyrics: nil)
            case .failed:
                states[key] = Remembered(state: .failed)
                return
            }
            states[key] = Remembered(state: entry.lyrics.map { .found($0) } ?? .notFound, entry: entry)
            if let encoded = try? JSONEncoder().encode(entry), !Task.isCancelled {
                await Task.detached(priority: .utility) { try? encoded.write(to: file, options: .atomic) }.value
            }
        }
    }

    private static var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

/// Typing an address with a click wheel would be unkind, so turning Lyrics on is not on the LCD.
struct LyricsSetupSheet: View {
    @Bindable var model: AppModel
    @State private var address = ""
    @FocusState private var typing: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("lyrics.example.org", text: $address)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($typing)
                        .submitLabel(.go)
                        .onSubmit { model.lyrics.connect(address) }
                } header: {
                    Text("Your Lyrica server")
                } footer: {
                    Text("Lyrica is a lyrics server you run yourself. When you open the lyrics for a song, 1Pod sends this server the song's artist and title, and nothing else. The address has to start with https.")
                }
                Section {
                    Button(model.lyrics.checking ? "Checking…" : "Turn on Lyrics") {
                        model.lyrics.connect(address)
                    }
                    .disabled(model.lyrics.checking || address.trimmingCharacters(in: .whitespaces).isEmpty)
                } footer: {
                    Text(model.lyrics.note)
                }
            }
            .navigationTitle("Lyrics")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.lyrics.cancelCheck()
                        model.showLyricsSetup = false
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear { typing = true }
    }
}
