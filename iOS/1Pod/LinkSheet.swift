import Foundation
import OnePodCore
import SwiftUI

/// Adding something by its web address: a podcast, a private one with its name and password, an
/// audio file, a radio station, or a list of podcasts. The address is asked once, and what it
/// answers with says which it is.
@MainActor
@Observable
final class LinkAdder {
    enum Kind { case any, podcast, privatePodcast }

    /// The sheet that is up, and what it opened with.
    struct Request: Identifiable {
        let id = UUID()
        var kind: Kind
        var address: String
    }

    enum Found {
        case feed(URL, PodcastFeed, FeedLogin?)
        case shows([PodcastShow])
        case audio(URLRequest, name: String, byteLength: Int64)
        case station(ServerStation)
    }

    var asked: Request?
    private(set) var working = false
    /// The sheet has a name and a password to fill in: for a private podcast, or as the address
    /// asked for them.
    private(set) var needsLogin = false
    private(set) var askedForLogin = false
    /// What the sheet says about the address.
    private(set) var note = ""

    @ObservationIgnored let session = URLSession(configuration: .ephemeral, delegate: LoginStaysHome(), delegateQueue: nil)
    @ObservationIgnored private var task: Task<Void, Never>?

    func open(_ kind: Kind, address: String) {
        cancel()
        needsLogin = kind == .privatePodcast
        asked = Request(kind: kind, address: address)
    }

    func cancel() {
        task?.cancel()
        working = false
        note = ""
        needsLogin = false
        askedForLogin = false
    }

    func resolve(_ typed: String, user: String, password: String, then use: @escaping @MainActor (Found) -> Void) {
        guard let link = typedLink(typed) else {
            note = "That does not look like a web address."
            return
        }
        let name = user.trimmingCharacters(in: .whitespaces)
        let login = name.isEmpty ? link.login : FeedLogin(user: name, password: password)
        task?.cancel()
        working = true
        note = ""
        task = Task {
            let found = await look(at: link.url, login: login, hops: 2)
            guard !Task.isCancelled else { return }
            working = false
            guard let found else { return }
            note = ""
            asked = nil
            use(found)
        }
    }

    /// Asks an address and reads as much of the answer as it takes to know what it is. Nil says
    /// why in `note`.
    private func look(at url: URL, login: FeedLogin?, hops: Int) async -> Found? {
        // A link shared from Apple Podcasts: the directory the search uses knows the show's feed.
        if let shared = sharedShowURL(url), hops > 0 {
            guard let (data, _) = try? await session.data(from: shared), let show = try? parsePodcastSearch(data).first, let feed = URL(string: show.feed) else {
                return say("Could not find that show's feed.")
            }
            return await look(at: secureURL(feed), login: login, hops: 0)
        }
        var request = URLRequest(url: url, timeoutInterval: 30)
        request.setValue("1Pod", forHTTPHeaderField: "User-Agent")
        if let login { request.setValue(login.authorization, forHTTPHeaderField: "Authorization") }
        guard let (bytes, response) = try? await session.bytes(for: request), let reply = response as? HTTPURLResponse else {
            return say("Could not reach \(url.host ?? "that address").")
        }
        // A station would go on for ever.
        defer { bytes.task.cancel() }
        if reply.statusCode == 401 {
            needsLogin = true
            askedForLogin = true
            return say(login == nil ? "This podcast asks for a name and a password." : "The name or the password is wrong.")
        }
        guard reply.statusCode == 200 else { return say("\(url.host ?? "The address") answered with an error (\(reply.statusCode)).") }
        let type = reply.value(forHTTPHeaderField: "Content-Type")
        let length = reply.expectedContentLength > 0 ? reply.expectedContentLength : nil
        let isRadio = reply.allHeaderFields.keys.contains { "\($0)".lowercased().hasPrefix("icy-") }
        let at = reply.url ?? url

        var head = Data()
        var reader = bytes.makeAsyncIterator()
        while head.count < 4096, let byte = try? await reader.next() { head.append(byte) }
        if Task.isCancelled { return nil }
        // All of it is asked for afresh: read on byte by byte, a long feed took many seconds.
        func whole() async -> Data {
            bytes.task.cancel()
            guard (length ?? 0) < 40_000_000 else { return Data() }
            return (try? await session.data(for: request))?.0 ?? Data()
        }
        switch linkKind(url: at, contentType: type, byteLength: length, isRadio: isRadio, head: head) {
        case .feed:
            let data = await whole()
            let feed = await Task.detached { parsePodcastFeed(data) }.value
            guard !feed.episodes.isEmpty else { return say("That feed has no episodes to play.") }
            return .feed(url, feed, login)
        case .showList:
            let shows = parseShowList(await whole())
            return shows.isEmpty ? say("That list has no podcasts in it.") : .shows(shows)
        case .audio:
            return .audio(request, name: linkFileName(url: at, contentType: type), byteLength: length ?? 0)
        case .station:
            let said = (reply.value(forHTTPHeaderField: "icy-name") ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let name = said.isEmpty ? stationListName(head) ?? url.host ?? "Station" : said
            return .station(ServerStation(id: url.absoluteString, name: name, address: url.absoluteString))
        case .other:
            // A page a podcast has of its own says where its feed is.
            if hops > 0, let feed = feedLink(inPage: await whole(), at: at) { return await look(at: feed, login: nil, hops: 0) }
            return say("1Pod found no podcast, audio file or station there.")
        }
    }

    private func say(_ text: String) -> Found? {
        if !Task.isCancelled { note = text }
        return nil
    }
}

extension AppModel {
    func askForLink(_ kind: LinkAdder.Kind, address: String = "") {
        guard canAddToLibrary() else { return }
        links.open(kind, address: address)
    }

    /// Takes what an address turned out to be, and goes to it.
    func take(_ found: LinkAdder.Found) {
        switch found {
        case .feed(let url, let feed, let login):
            let show = podcasts.add(url, feed, login: login)
            notice = "Subscribed to \(show.title)"
            if case .podcastShow(let open, _) = navigation.page, open.feed == show.feed { return }
            open(.podcastShow(show, index: 0))
        case .shows(let shows):
            subscribed(to: shows)
        case .audio(let request, let name, let byteLength):
            let title = (name as NSString).deletingPathExtension
            // Kept by its host as well, so two files both called "download.mp3" are two songs.
            let path = "Links/\(request.url?.host ?? "web")/\(name)"
            fetch("link/" + (request.url?.absoluteString ?? name), Fetch(
                title: title,
                parts: [Fetch.Part(name: title, path: path, byteLength: byteLength, tags: nil, request: { request })],
                session: links.session,
                cover: { nil }
            ))
        case .station(let station):
            if !radio.saved.holds(station) { _ = keepOrLetGo(station) }
            tune(station, among: radio.saved.stations)
        }
    }

    /// Subscribes to a list of shows, from an address or a file, and says so after `before`, which
    /// is what else came in with it. Podcasts opens unless `stay` is set.
    func subscribed(to shows: [PodcastShow], after before: String = "", stay: Bool = false) {
        let new = podcasts.subscribe(shows)
        let said = shows.isEmpty ? "That list has no podcasts in it."
            : new == 0 ? "You are subscribed to all of these already."
            : new == 1 ? "Subscribed to 1 podcast" : "Subscribed to \(new) podcasts"
        notice = before.isEmpty ? said : "\(before) · \(said)"
        guard new > 0 else { return }
        podcasts.refreshAll()
        if stay { return }
        if case .podcasts = navigation.page { return }
        open(.podcasts(index: 0))
    }

    /// Something opened with 1Pod from another app: a file, or a link to a podcast.
    func opened(_ url: URL) {
        guard url.isFileURL else {
            askForLink(.podcast, address: url.absoluteString)
            return
        }
        importSoon([url])
    }
}

struct LinkSheet: View {
    @Bindable var model: AppModel
    var request: LinkAdder.Request
    @State private var address = ""
    @State private var user = ""
    @State private var password = ""
    @FocusState private var field: Field?

    private enum Field { case address, user, password }

    private var help: String {
        switch request.kind {
        case .any: return "A podcast’s feed or page, a link from Apple Podcasts, an audio file, a radio station, or a list of podcasts (OPML)."
        case .podcast: return "The podcast’s feed, its web page, or a link from Apple Podcasts."
        case .privatePodcast: return "The address you were given. Many are secret and need no password."
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("https://", text: $address, axis: .vertical)
                        .lineLimit(1...4)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($field, equals: .address)
                        .submitLabel(.go)
                        // A field that grows takes Return as a new line. An address has none.
                        .onChange(of: address) { _, new in
                            guard new.contains("\n") else { return }
                            address = new.replacingOccurrences(of: "\n", with: "")
                            add()
                        }
                    PasteButton(payloadType: String.self) { pasted in
                        Task { @MainActor in if let text = pasted.first { address = text.trimmingCharacters(in: .whitespacesAndNewlines) } }
                    }
                    .labelStyle(.titleAndIcon)
                } header: {
                    Text("Web address")
                } footer: {
                    Text(model.links.note.isEmpty ? help : model.links.note)
                }
                if model.links.needsLogin {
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
                            .onSubmit(add)
                    } header: {
                        Text(model.links.askedForLogin ? "Your account" : "If it asks for one")
                    } footer: {
                        Text("Kept on this iPhone only, and sent to that podcast’s server alone.")
                    }
                }
                Section {
                    Button(model.links.working ? "Looking…" : "Add", action: add)
                        .disabled(model.links.working || address.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .navigationTitle(request.kind == .privatePodcast ? "Private podcast" : request.kind == .podcast ? "Add a podcast" : "Add from a link")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.links.cancel()
                        model.links.asked = nil
                    }
                }
            }
        }
        .presentationDetents([.large])
        .onAppear {
            address = request.address
            if request.address.isEmpty { field = .address }
        }
        .onChange(of: model.links.askedForLogin) { _, asked in
            if asked { field = .user }
        }
    }

    private func add() {
        model.links.resolve(address, user: user, password: password) { model.take($0) }
    }
}
