import Foundation
import OnePodCore
import SwiftUI
import UIKit

/// The listener's own Audiobookshelf. Every request goes to that one server over HTTPS. The
/// password is sent to it once and let go; the keys it gives are kept in the keychain, on this
/// device only. A book is downloaded and is then an audiobook like any other, and the place in it
/// is kept the same here and there.
@MainActor
@Observable
final class BookServer {
    private(set) var account: ShelfAccount?
    /// What each place lists: the libraries, by the top's key, and a library's books or shows.
    private(set) var libraries: [ShelfPlace]?
    private(set) var items: [String: [ShelfItem]] = [:]
    private(set) var details: [String: ShelfBook] = [:]
    private(set) var loading: Set<String> = []
    private(set) var failed: Set<String> = []
    private(set) var signingIn = false
    /// What the sign-in sheet says under its button.
    private(set) var note = ""
    private(set) var arrivals = 0
    /// The books on the phone that came from the server, while an account is signed in.
    private var kept: ShelfLinks?
    var links: [String: ShelfLink] { kept?.books ?? [:] }

    @ObservationIgnored private let keychain = KeychainItem<ShelfAccount>(service: "app.1pod.player.audiobookshelf")
    @ObservationIgnored private let file: URL
    @ObservationIgnored let session: URLSession
    @ObservationIgnored private let covers = CoverCache(megabytes: 24)
    @ObservationIgnored private var coverAsked: Set<String> = []
    @ObservationIgnored private var signIn: Task<Void, Never>?
    /// The next key being asked for, so two requests that find the old one spent ask once.
    @ObservationIgnored private var renewing: Task<Bool, Never>?
    /// Counts up when an account signs out, so an answer meant for it is not shown to the next.
    @ObservationIgnored private var visit = 0

    init(root: URL) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.httpAdditionalHeaders = ["User-Agent": "1Pod"]
        // Its cookies hold the same keys. They are not needed, so none are kept.
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        session = URLSession(configuration: configuration, delegate: SameServerRedirects(), delegateQueue: nil)
        file = root.appendingPathComponent("shelf.json")
        account = keychain.load()
        if let account { kept = savedLinks(of: account) }
    }

    private func savedLinks(of account: ShelfAccount) -> ShelfLinks {
        ShelfLinks(of: account, kept: (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode(ShelfLinks.self, from: $0) })
    }

    var host: String { account?.server.host ?? "" }

    // MARK: Signing in

    func connect(address: String, user: String, password: String) {
        guard let server = shelfServerURL(address) else {
            note = address.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("http://") ? "The address has to start with https." : "That does not look like a server address."
            return
        }
        guard let request = shelfSignInRequest(server: server, user: user, password: password) else {
            note = "Enter your name and password."
            return
        }
        signIn?.cancel()
        signingIn = true
        let name = server.host ?? "the server"
        note = "Contacting \(name)…"
        signIn = Task {
            defer { if !Task.isCancelled { signingIn = false } }
            let answer = await send(request)
            if Task.isCancelled { return }
            guard let answer else {
                note = "Could not reach \(name)."
                return
            }
            switch parseShelfSignIn(answer.data, status: answer.status, server: server) {
            case .success(let made):
                keychain.save(made)
                kept = savedLinks(of: made)
                account = made
                note = ""
                load(.root)
            case .failure(.wrongPassword): note = "The name or the password is wrong."
            case .failure(.other(let message)): note = message
            case .failure: note = "That address answered, but it is not an Audiobookshelf server."
            }
        }
    }

    func cancelSignIn() {
        signIn?.cancel()
        signingIn = false
        note = ""
    }

    /// Signs out. Books that were downloaded stay; their places are not kept in step until the same
    /// account signs in again.
    func disconnect() {
        signIn?.cancel()
        if let account, let request = shelfRequest(account, .signOut) { Task { _ = await send(request) } }
        keychain.delete()
        account = nil
        visit += 1
        kept = nil
        loading = []
        libraries = nil
        items = [:]
        details = [:]
        failed = []
        covers.removeAll()
        coverAsked = []
    }

    // MARK: Requests

    private func send(_ request: ServerRequest) async -> (data: Data, status: Int)? {
        guard let (data, response) = try? await session.data(for: Self.made(request)) else { return nil }
        return (data, (response as? HTTPURLResponse)?.statusCode ?? 0)
    }

    private static func made(_ request: ServerRequest) -> URLRequest {
        var made = URLRequest(url: request.url)
        made.httpMethod = request.method
        made.httpBody = request.body
        for (name, value) in request.headers { made.setValue(value, forHTTPHeaderField: name) }
        return made
    }

    /// Asks the server for something. Its key works for an hour, so one that is spent is renewed and
    /// the question asked again. Nil when it could not be asked, or its account signed out meanwhile.
    private func ask(_ call: ShelfCall) async -> (data: Data, status: Int)? {
        guard let account, let request = shelfRequest(account, call) else { return nil }
        let asked = visit
        guard var answer = await send(request), visit == asked else { return nil }
        if answer.status == 401, await renew(after: account) {
            guard visit == asked, let account = self.account, let again = shelfRequest(account, call), let second = await send(again) else { return nil }
            answer = second
        }
        return visit == asked ? answer : nil
    }

    private func renew(after spent: ShelfAccount) async -> Bool {
        // Renewed already, while the request that found it spent was under way.
        guard account == spent else { return account != nil }
        if let renewing { return await renewing.value }
        guard let request = shelfRefreshRequest(spent) else { return false }
        let job = Task { () -> Bool in
            guard let answer = await send(request), case .success(var next) = parseShelfSignIn(answer.data, status: answer.status, server: spent.server), account == spent else { return false }
            next.user = spent.user
            next.refresh = next.refresh ?? spent.refresh
            keychain.save(next)
            account = next
            return true
        }
        renewing = job
        defer { renewing = nil }
        return await job.value
    }

    /// Asks for a file of a book, with a key that works: a book can take longer to come than a key
    /// lasts. Nil when the server cannot be reached.
    func fileRequest(_ file: ShelfFile, of book: String) async -> URLRequest? {
        guard await ask(.progress(book)) != nil, let account, let url = shelfFileURL(account, book: book, file: file) else { return nil }
        var request = URLRequest(url: url)
        request.setValue("Bearer " + account.token, forHTTPHeaderField: "Authorization")
        return request
    }

    // MARK: Browsing

    func load(_ place: ShelfPlace, force: Bool = false) {
        let key = place.key
        guard account != nil, !loading.contains(key) else { return }
        switch place.kind {
        case .root: guard force || libraries == nil else { return }
        case .books, .shows: guard force || items[key] == nil else { return }
        case .book: guard force || details[place.id] == nil else { return }
        }
        loading.insert(key)
        failed.remove(key)
        let asked = visit
        Task {
            defer { if visit == asked { loading.remove(key) } }
            let worked: Bool
            switch place.kind {
            case .root:
                let found = await ask(.libraries).flatMap { parseShelfLibraries($0.data) }
                await PageClock.settled()
                if let found, visit == asked { libraries = found }
                worked = found != nil
            case .books, .shows:
                let found = await everything(in: place.id)
                await PageClock.settled()
                if let found, visit == asked { items[key] = found }
                worked = found != nil
            case .book:
                let found = await ask(.book(place.id)).flatMap { parseShelfBook($0.data) }
                await PageClock.settled()
                if let found, visit == asked { details[place.id] = found }
                worked = found != nil
            }
            if !worked, visit == asked { failed.insert(key) }
        }
    }

    /// A library, a page at a time, up to five thousand.
    private func everything(in library: String) async -> [ShelfItem]? {
        var found: [ShelfItem] = []
        var read = 0
        for page in 0..<25 {
            guard let more = await ask(.items(library: library, page: page)).flatMap({ parseShelfItems($0.data) }) else { return found.isEmpty ? nil : found }
            found += more.items
            read += more.read
            if more.read == 0 || read >= more.total { break }
        }
        return found
    }

    func cover(_ id: String) -> UIImage? {
        _ = arrivals
        if let image = covers.image(id) { return image }
        guard let account, coverAsked.insert(id).inserted, let url = shelfCoverURL(account, item: id, size: 200) else { return nil }
        Task {
            guard let data = await bytes(url), let image = await Task.detached(operation: { Lookup.picture(data) }).value else { return }
            await PageClock.settled()
            covers.hold(image, id)
            coverAsked.remove(id)
            arrivals += 1
        }
        return nil
    }

    func picture(_ item: ShelfItem) async -> EmbeddedArtwork? {
        guard item.hasCover, let account, let url = shelfCoverURL(account, item: item.id, size: 800), let data = await bytes(url),
              let art = EmbeddedArtwork(mime: "", bytes: data) else { return nil }
        return await Task.detached { shrunkCover(art) }.value
    }

    private func bytes(_ url: URL) async -> Data? {
        guard let account else { return nil }
        var request = URLRequest(url: url)
        request.setValue("Bearer " + account.token, forHTTPHeaderField: "Authorization")
        guard let (data, response) = try? await session.data(for: request), (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return data
    }

    // MARK: Places in books

    func link(_ key: String, _ link: ShelfLink) {
        guard kept != nil, links[key] != link else { return }
        kept?.books[key] = link
        if let data = try? JSONEncoder().encode(kept) { try? data.write(to: file, options: .atomic) }
    }

    /// Where the server has the listener in a book: nil when it could not be asked, and nil inside
    /// when the book has not been begun.
    func progress(_ book: String) async -> ShelfProgress?? {
        guard let answer = await ask(.progress(book)) else { return nil }
        if answer.status == 404 { return .some(nil) }
        guard answer.status == 200, let place = parseShelfProgress(answer.data) else { return nil }
        return place
    }

    func keep(_ progress: ShelfProgress, in link: ShelfLink) async -> Bool {
        await ask(.keep(link.book, progress, duration: link.duration)).map { (200..<300).contains($0.status) } ?? false
    }
}

extension AppModel {
    func openBookPlace(_ place: ShelfPlace) {
        books.load(place)
        openWhenReady(.bookServer(place, index: 0)) { !self.books.loading.contains(place.key) }
    }

    func bookServerRows(_ place: ShelfPlace) -> [PageRow] {
        guard books.account != nil else { return [PageRow("Sign in to Audiobookshelf", "›") { [weak self] in self?.showBookSetup = true }] }
        let waiting = PageRow(books.failed.contains(place.key) ? "Could not load. Press to retry." : "Loading…") { [weak self] in self?.books.load(place, force: true) }
        switch place.kind {
        case .root:
            var rows = books.libraries.map { found in
                found.isEmpty ? [PageRow("No libraries for this account")] : found.map { next in PageRow(next.title, "›") { [weak self] in self?.openBookPlace(next) } }
            } ?? [waiting]
            rows.append(PageRow("Sign Out", books.host) { [weak self] in
                guard let self else { return }
                for entry in fetchLine.waiting + fetchLine.running where entry.key.hasPrefix("shelf/") { stopFetch(entry.key) }
                books.disconnect()
                notice = "Signed out. Your books stay on this iPhone."
                navigation.page = .bookServer(.root, index: 0)
            })
            return rows
        case .books:
            guard let found = books.items[place.key] else { return [waiting] }
            guard !found.isEmpty else { return [PageRow("No audiobooks here")] }
            return found.map { item in
                let row = LCDRow(title: item.title, hint: item.author.isEmpty ? "›" : item.author, thumb: .cover(.shelf(item.id)), wholeThumb: true)
                return PageRow(row, press: { [weak self] in self?.openBookPlace(ShelfPlace(kind: .book, id: item.id, title: item.title)) })
            }
        case .shows:
            guard let found = books.items[place.key] else { return [waiting] }
            guard !found.isEmpty else { return [PageRow("No podcasts here")] }
            return found.map { item in
                PageRow(LCDRow(title: item.title, hint: item.feed == nil ? "No feed" : "›", thumb: .cover(.shelf(item.id))), press: item.feed.map { feed in
                    { [weak self] in self?.openShow(PodcastRef(feed: feed, title: item.title)) }
                })
            }
        case .book:
            guard let book = books.details[place.id] else { return [waiting] }
            return bookRows(book)
        }
    }

    private func bookRows(_ book: ShelfBook) -> [PageRow] {
        let key = "shelf/" + book.item.id
        let paths = book.files.map { shelfLibraryPath(book.item, $0) }
        let here = countOnPhone(paths)
        var rows: [PageRow] = []
        if let row = fetchRow(key) {
            rows = [row]
        } else if here >= paths.count, !paths.isEmpty {
            rows = [PageRow("On this iPhone", "›") { [weak self] in self?.openKept(paths[0]) }]
        } else {
            rows = [PageRow(here > 0 ? "Download the Rest" : "Download", here > 0 ? "\(here) of \(paths.count)" : sizeText(book.files.reduce(0) { $0 + $1.byteLength })) { [weak self] in self?.keep(book) }]
        }
        if !book.item.author.isEmpty { rows.append(PageRow("By", book.item.author)) }
        if book.item.seconds > 0 { rows.append(PageRow("Length", formatBookClock(TimeInterval(book.item.seconds)))) }
        return rows
    }

    private func keep(_ book: ShelfBook) {
        guard canAddToLibrary() else { return }
        Task { [self] in
            guard let first = book.files.first, await books.fileRequest(first, of: book.item.id) != nil else {
                notice = "Could not reach \(books.host)."
                return
            }
            let parts = book.files.map { file in
                Fetch.Part(name: file.title, path: shelfLibraryPath(book.item, file), byteLength: file.byteLength, tags: shelfTags(book.item, file), request: { [weak self] in
                    await self?.books.fileRequest(file, of: book.item.id)
                })
            }
            fetch("shelf/" + book.item.id, Fetch(title: book.item.title, parts: parts, session: books.session, sameServer: true, cover: { [weak self] in
                await self?.books.picture(book.item)
            }, done: { [weak self] ids in
                guard let self, let first = ids.first.flatMap({ $0 }), ids.allSatisfy({ $0 != nil }), let track = self.owned.first(where: { $0.id == first }) else { return }
                let key = audiobookKey(for: track).storageKey
                self.books.link(key, ShelfLink(book: book.item.id, tracks: ids.compactMap { $0 }, seconds: book.files.map(\.seconds)))
                self.keepInStep(key)
            }))
        }
    }

    // MARK: Places in step

    /// Makes the place in a book the same here and on the server: whichever is the later one wins.
    /// The book being heard is only ever sent, never moved.
    func keepInStep(_ key: String) {
        guard let book = books.links[key]?.book else { return }
        // Asked for as the app goes away as well, which is when the place was left.
        let hold = UIApplication.shared.beginBackgroundTask(withName: "place in a book")
        Task {
            defer { UIApplication.shared.endBackgroundTask(hold) }
            guard let there = await books.progress(book), var link = books.links[key], link.book == book else { return }
            var here = bookmarks[key]?.updatedAtMillis ?? 0
            var said = there?.updatedMillis
            switch shelfMove(link, here: bookmarks[key], there: there) {
            case .nothing: break
            case .send(let place):
                guard await books.keep(place, in: link) else { return }
                // Audiobookshelf lets go of the place that comes with taking a book off the finished
                // ones, and keeps the next.
                if there?.finished == true, !place.finished { _ = await books.keep(place, in: link) }
                // The time it was given there. Another place by now is another player's, and is new.
                if let now = await books.progress(book) ?? nil, now.finished == place.finished, abs(now.position - place.position) < 5 { said = now.updatedMillis }
            case .take(let mark):
                if playback.engine.isPlaying, let track = playback.track, track.isAudiobook, audiobookKey(for: track).storageKey == key { return }
                bookmarks[key] = mark
                saveBookmarks()
                moveLoadedBook(key, to: mark)
                here = mark.updatedAtMillis
            }
            link.syncedMillis = here
            link.serverMillis = said
            books.link(key, link)
        }
    }

    /// A book that is loaded and paused goes to its new place, so Play goes on from there and the old
    /// place is not noted again: to another part of it when it is in that, and out of the player when
    /// it was finished elsewhere.
    private func moveLoadedBook(_ key: String, to mark: AudiobookBookmark) {
        guard let track = playback.track, track.isAudiobook, audiobookKey(for: track).storageKey == key else { return }
        if mark.finished {
            letGo { $0.id == track.id }
        } else if track.id == mark.trackID {
            playback.seek(to: mark.position)
        } else if let part = owned.first(where: { $0.id == mark.trackID }), let url = fileURL(part) {
            try? playback.restore(PlaybackCheckpoint(collection: part.collection, trackID: part.id, position: mark.position, wasPlaying: false), track: part, url: url)
            navigation.selectedTrackID = part.id
            loadChapters(for: part)
            persistPlayback()
            publishNowPlaying()
        }
        refreshPlayback()
    }

    /// The books from the server read lately, when the app comes to the front.
    func keepBooksInStep() {
        let recent = books.links.keys.sorted { bookmarks[$0]?.updatedAtMillis ?? 0 > bookmarks[$1]?.updatedAtMillis ?? 0 }.prefix(8)
        for key in recent { keepInStep(key) }
    }
}

/// Typing an address and a password with a click wheel would be unkind, so this is not on the LCD.
struct BookSetupSheet: View {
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
                    TextField("books.example.org", text: $address)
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
                    Text("Your own Audiobookshelf. The address has to start with https.")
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
                    Text("1Pod does not keep your password. It keeps the key the server gives in its place, on this iPhone only.")
                }
                Section {
                    Button(model.books.signingIn ? "Signing in…" : "Sign in", action: connect)
                        .disabled(model.books.signingIn || address.trimmingCharacters(in: .whitespaces).isEmpty || user.isEmpty)
                } footer: {
                    Text(model.books.note)
                }
            }
            .navigationTitle("Audiobookshelf")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.books.cancelSignIn()
                        model.showBookSetup = false
                    }
                }
            }
        }
        .presentationDetents([.large])
        .onAppear { field = .address }
        .onChange(of: model.books.account == nil) { _, out in
            if !out {
                password = ""
                model.showBookSetup = false
                model.openBookPlace(.root)
                model.keepBooksInStep()
            }
        }
    }

    private func connect() {
        model.books.connect(address: address, user: user, password: password)
    }
}
