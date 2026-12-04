import Foundation
import OnePodCore
import Security
import SwiftUI
import UIKit

/// The listener's own Nextcloud. Signing in happens in the browser, on their server, and hands
/// back an app password that they can revoke there. The app never sees their real password.
/// Everything here talks to that one server over HTTPS and to nothing else.
@MainActor
@Observable
final class CloudLibrary {
    private(set) var account: CloudAccount?
    private(set) var listings: [String: [CloudItem]] = [:]
    private(set) var loading: Set<String> = []
    private(set) var failed: Set<String> = []
    private(set) var signingIn = false
    /// What the sign-in sheet says under its button.
    private(set) var note = ""

    @ObservationIgnored private var signIn: Task<Void, Never>?
    /// The pictures each listed folder holds, which only serve as covers.
    @ObservationIgnored private var pictures: [String: [CloudItem]] = [:]
    /// The cover found for a folder, or nil inside when it has none. Asked for once per folder
    /// while the app is open.
    @ObservationIgnored private var folderCovers: [String: EmbeddedArtwork?] = [:]
    /// Covers found for folders before, kept on the phone, so the app opening again does not
    /// fetch them again.
    @ObservationIgnored private let kept: KeptCovers
    /// What has been read back of those, or nil inside when nothing is kept for the folder.
    @ObservationIgnored private var keptRead: [String: EmbeddedArtwork?] = [:]
    /// Files being fetched now, by their path on the server.
    @ObservationIgnored private var fetching: [String: Task<URL, Error>] = [:]
    /// The server being asked for the account's id, for an account kept before the id was asked for.
    @ObservationIgnored private var identifying: Task<(id: String?, answered: Bool), Never>?
    /// Set once the server has answered that question while the app is open, so it is asked once.
    @ObservationIgnored private var identityAnswered = false
    @ObservationIgnored private let cache: URL

    init() {
        cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("1Pod-nextcloud", isDirectory: true)
        try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
        kept = KeptCovers(directory: cache.appendingPathComponent("covers", isDirectory: true))
        account = CloudKeychain.load()
    }

    var host: String { account?.server.host ?? "" }

    // MARK: Sign in

    /// Starts Nextcloud's browser sign-in for the server the listener typed.
    func connect(_ typed: String) {
        guard let server = cloudServerURL(typed) else {
            note = typed.lowercased().hasPrefix("http://") ? "The address has to start with https." : "That does not look like a server address."
            return
        }
        signIn?.cancel()
        signingIn = true
        note = "Contacting \(server.host ?? "the server")…"
        signIn = Task {
            defer { signingIn = false }
            var begin = URLRequest(url: cloudLoginStartURL(server: server), timeoutInterval: 20)
            begin.httpMethod = "POST"
            // Nextcloud lists this under Devices & sessions, so the listener can recognise and revoke it.
            begin.setValue("1Pod (\(UIDevice.current.model))", forHTTPHeaderField: "User-Agent")
            guard let (data, _) = try? await URLSession.shared.data(for: begin), let flow = parseCloudLoginStart(data, server: server) else {
                note = "Could not reach a Nextcloud server at that address."
                return
            }
            note = "Finish signing in in your browser, then come back here."
            await UIApplication.shared.open(flow.login)
            var poll = URLRequest(url: flow.poll, timeoutInterval: 20)
            poll.httpMethod = "POST"
            poll.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            poll.httpBody = Data("token=\(flow.token)".utf8)
            // The server keeps the sign-in open for twenty minutes.
            for _ in 0..<600 {
                try? await Task.sleep(for: .seconds(2))
                if Task.isCancelled { return }
                guard let (reply, response) = try? await URLSession.shared.data(for: poll),
                      (response as? HTTPURLResponse)?.statusCode == 200,
                      var found = parseCloudLoginResult(reply, server: server)
                else { continue }
                // The folder of files is named by the account's id, which the name signed in with
                // may not be. When the server does not say, it is asked again at the next listing.
                let named = await Self.userID(of: found)
                if Task.isCancelled { return }
                found.userID = named.id
                identityAnswered = named.answered
                CloudKeychain.save(found)
                account = found
                note = ""
                listings = [:]
                list("")
                return
            }
            note = "The sign-in timed out. Try again."
        }
    }

    func cancelSignIn() {
        signIn?.cancel()
        signingIn = false
        note = ""
    }

    func disconnect() {
        signIn?.cancel()
        identifying?.cancel()
        identifying = nil
        identityAnswered = false
        CloudKeychain.delete()
        account = nil
        listings = [:]
        pictures = [:]
        folderCovers = [:]
        keptRead = [:]
        failed = []
        try? FileManager.default.removeItem(at: cache)
        try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
    }

    // MARK: Browsing

    func list(_ path: String, force: Bool = false) {
        guard account != nil, !loading.contains(path), force || listings[path] == nil else { return }
        loading.insert(path)
        failed.remove(path)
        Task {
            defer { loading.remove(path) }
            let answer = await fetchListing(path)
            await PageClock.settled()
            if let items = answer {
                listings[path] = items
            } else {
                failed.insert(path)
            }
        }
    }

    /// The account's id, from the server it is signed in to. Nothing else is asked or sent.
    nonisolated private static func userID(of account: CloudAccount) async -> (id: String?, answered: Bool) {
        var request = URLRequest(url: cloudUserURL(server: account.server), timeoutInterval: 20)
        request.setValue(account.authorization, forHTTPHeaderField: "Authorization")
        request.setValue("true", forHTTPHeaderField: "OCS-APIRequest")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        guard let (data, response) = try? await URLSession.shared.data(for: request) else { return (nil, false) }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { return (nil, true) }
        return (parseCloudUserID(data), true)
    }

    /// The account to ask with. One kept from before the id was asked for asks the server for it
    /// once; until it is known, the name signed in with stands in.
    private func identified() async -> CloudAccount? {
        guard let account else { return nil }
        guard account.userID == nil, !identityAnswered else { return account }
        let asking: Task<(id: String?, answered: Bool), Never>
        if let identifying {
            asking = identifying
        } else {
            asking = Task { await Self.userID(of: account) }
            identifying = asking
        }
        let named = await asking.value
        if identifying == asking { identifying = nil }
        // Signed out, or in again, while the server was asked: that answer is not about this account.
        guard let current = self.account, current.server == account.server, current.user == account.user,
              current.appPassword == account.appPassword
        else { return nil }
        if named.answered { identityAnswered = true }
        if current.userID == nil, let id = named.id {
            var known = current
            known.userID = id
            CloudKeychain.save(known)
            self.account = known
        }
        return self.account
    }

    private func fetchListing(_ path: String) async -> [CloudItem]? {
        guard let account = await identified() else { return nil }
        var request = URLRequest(url: cloudFilesURL(account: account, path: path), timeoutInterval: 30)
        request.httpMethod = "PROPFIND"
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml", forHTTPHeaderField: "Content-Type")
        request.setValue(account.authorization, forHTTPHeaderField: "Authorization")
        request.httpBody = cloudListingBody
        guard let (data, response) = try? await URLSession.shared.data(for: request), (response as? HTTPURLResponse)?.statusCode == 207 else { return nil }
        let folder = await Task.detached { parseCloudFolder(data, account: account, path: path) }.value
        pictures[path] = folder.pictures
        return folder.items
    }

    // MARK: Covers

    /// The cover lying beside a song on the server, for a song with none inside it: cover.jpg,
    /// folder.jpg and the rest, chosen as on the phone. For one disc of an album it is looked for
    /// in the album's folder too, never above `root`. Each folder is asked about once while the app
    /// is open, and its picture is fetched only when it is not the one kept on the phone.
    func folderCover(for item: CloudItem, within root: String) async -> EmbeddedArtwork? {
        for folder in coverFolders(forFile: item.path, within: root) {
            if let known = folderCovers[folder] {
                if let known { return known }
                continue
            }
            let found = await fetchCover(in: folder)
            // When the server could not answer, the cover kept from before stands in, and the
            // folder is asked about again the next time.
            if found.answered { folderCovers[folder] = .some(found.art) }
            if let art = found.art { return art }
        }
        return nil
    }

    /// A folder's cover found earlier, without asking the server: this time the app is open, or
    /// before and kept on the phone.
    func knownFolderCover(for item: CloudItem) -> EmbeddedArtwork? {
        for folder in coverFolders(forFile: item.path, within: "") {
            switch folderCovers[folder] {
            case .some(.some(let art)): return art
            case .some(.none): continue
            case .none: if let art = keptCover(folder) { return art }
            }
        }
        return nil
    }

    /// The cover kept on the phone for a folder. Read from the phone once, then from memory.
    private func keptCover(_ folder: String) -> EmbeddedArtwork? {
        if let read = keptRead[folder] { return read }
        let art = kept.picture(folder)
        keptRead[folder] = .some(art)
        return art
    }

    /// The cover in a folder, or in a folder of scans inside it, and whether the server answered.
    /// A picture is fetched only when it is not the one kept: a different file, size or date.
    private func fetchCover(in folder: String) async -> (art: EmbeddedArtwork?, answered: Bool) {
        if pictures[folder] == nil, let items = await fetchListing(folder) { listings[folder] = items }
        guard pictures[folder] != nil else { return (keptCover(folder), false) }
        var unsure = false
        var candidates: [(folder: String, pictures: [CloudItem])] = [(folder, pictures[folder] ?? [])]
        // A folder of scans inside the album's folder.
        for sub in listings[folder] ?? [] where sub.isFolder && scanFolderNames.contains(sub.name.lowercased()) {
            if pictures[sub.path] == nil, let items = await fetchListing(sub.path) { listings[sub.path] = items }
            if pictures[sub.path] == nil { unsure = true }
            candidates.append((sub.path, pictures[sub.path] ?? []))
        }
        for (place, found) in candidates {
            guard let chosen = folderCoverName(among: found.map(\.name), folder: (place as NSString).lastPathComponent),
                  let picture = found.first(where: { $0.name == chosen }),
                  (picture.byteLength ?? 0) < Int64(EmbeddedArtwork.maxBytes)
            else { continue }
            let mark = "\(picture.path)\n\(picture.byteLength ?? -1)\n\(picture.modifiedAtMillis)"
            if kept.mark(folder) == mark, let art = keptCover(folder) { return (art, true) }
            guard let bytes = await download(picture) else {
                unsure = true
                continue
            }
            let store = kept
            let shrunk = await Task.detached { () -> EmbeddedArtwork? in
                guard let art = EmbeddedArtwork(mime: "", bytes: bytes).map({ shrunkCover($0) }) else { return nil }
                store.keep(art, mark: mark, as: folder)
                return art
            }.value
            if let shrunk {
                keptRead[folder] = .some(shrunk)
                return (shrunk, true)
            }
        }
        if unsure { return (keptCover(folder), false) }
        // The folder has no cover now, so one kept from before is not shown any more.
        kept.forget(folder)
        keptRead[folder] = .some(nil)
        return (nil, true)
    }

    /// A picture from the server. Nil for anything that is not a picture.
    private func download(_ picture: CloudItem) async -> Data? {
        guard let account = await identified() else { return nil }
        var request = URLRequest(url: cloudFilesURL(account: account, path: picture.path), timeoutInterval: 30)
        request.setValue(account.authorization, forHTTPHeaderField: "Authorization")
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              data.count < EmbeddedArtwork.maxBytes
        else { return nil }
        return data
    }

    /// Every audio file under a folder, including the folders inside it, in the order they are listed.
    func everything(under path: String, limit: Int = 2000) async -> [CloudItem] {
        var files: [CloudItem] = []
        var waiting = [path]
        while !waiting.isEmpty, files.count < limit {
            let folder = waiting.removeFirst()
            guard let items = await fetchListing(folder) else { continue }
            listings[folder] = items
            files += items.filter { !$0.isFolder }
            waiting += items.filter(\.isFolder).map(\.path)
        }
        return Array(files.prefix(limit))
    }

    // MARK: Files

    /// Where a file from the server is kept on the phone while it is being played.
    func local(_ item: CloudItem) -> URL {
        cache.appendingPathComponent(stableName(item.path) + "." + (item.path as NSString).pathExtension.lowercased())
    }

    func isLocal(_ item: CloudItem) -> Bool {
        FileManager.default.fileExists(atPath: local(item).path)
    }

    /// Fetches a file from the server unless it is already on the phone, and returns where it is.
    /// A file asked for again while it is on its way is fetched once: playing a song asks for the
    /// next one, and so does the song starting.
    func file(for item: CloudItem) async throws -> URL {
        let destination = local(item)
        if FileManager.default.fileExists(atPath: destination.path) { return destination }
        if let running = fetching[item.path] { return try await running.value }
        guard let account = await identified() else { throw URLError(.userAuthenticationRequired) }
        // Asked for again while the account's id was being asked for.
        if FileManager.default.fileExists(atPath: destination.path) { return destination }
        if let running = fetching[item.path] { return try await running.value }
        let fetch = Task { () throws -> URL in
            var request = URLRequest(url: cloudFilesURL(account: account, path: item.path), timeoutInterval: 60)
            request.setValue(account.authorization, forHTTPHeaderField: "Authorization")
            let (temporary, response) = try await URLSession.shared.download(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 200 else {
                try? FileManager.default.removeItem(at: temporary)
                throw URLError(.badServerResponse)
            }
            try? FileManager.default.removeItem(at: destination)
            try FileManager.default.moveItem(at: temporary, to: destination)
            return destination
        }
        fetching[item.path] = fetch
        defer { fetching[item.path] = nil }
        return try await fetch.value
    }

    func forget(_ item: CloudItem) {
        try? FileManager.default.removeItem(at: local(item))
    }

    /// A file name that depends only on the path, with nothing from the server in it but hex.
    func stableName(_ path: String) -> String {
        var hash: UInt64 = 0xCBF2_9CE4_8422_2325
        for byte in path.utf8 {
            hash ^= UInt64(byte)
            hash = hash &* 0x0000_0100_0000_01B3
        }
        return String(hash, radix: 16)
    }
}

/// The account lives in the keychain, on this device only, and is not part of any backup that leaves it.
private enum CloudKeychain {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.1pod.player.nextcloud",
        kSecAttrAccount as String: "account",
    ]

    static func save(_ account: CloudAccount) {
        guard let data = try? JSONEncoder().encode(account) else { return }
        SecItemDelete(query as CFDictionary)
        var item = query
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }

    static func load() -> CloudAccount? {
        var find = query
        find[kSecReturnData as String] = true
        find[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(find as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(CloudAccount.self, from: data)
    }

    static func delete() {
        SecItemDelete(query as CFDictionary)
    }
}

/// The one screen that is not on the LCD: typing a server address with a click wheel would be unkind.
struct CloudSetupSheet: View {
    @Bindable var model: AppModel
    @State private var address = ""
    @FocusState private var typing: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("cloud.example.org", text: $address)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($typing)
                        .submitLabel(.go)
                        .onSubmit { model.cloud.connect(address) }
                } header: {
                    Text("Your Nextcloud address")
                } footer: {
                    Text("You sign in on your own server, in your browser. 1Pod gets an app password for your files that you can revoke there at any time. It never sees your real password, and it talks to no other server.")
                }
                Section {
                    Button(model.cloud.signingIn ? "Waiting for you to sign in…" : "Continue in browser") {
                        model.cloud.connect(address)
                    }
                    .disabled(model.cloud.signingIn || address.trimmingCharacters(in: .whitespaces).isEmpty)
                } footer: {
                    Text(model.cloud.note)
                }
            }
            .navigationTitle("Nextcloud")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        model.cloud.cancelSignIn()
                        model.showCloudSetup = false
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .onAppear { typing = true }
        .onChange(of: model.cloud.account) { _, account in
            if account != nil { model.showCloudSetup = false }
        }
    }
}
