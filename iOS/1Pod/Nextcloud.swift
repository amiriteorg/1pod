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
    /// Progress of a folder being added, for the row that started it.
    var work = ""

    @ObservationIgnored private var signIn: Task<Void, Never>?
    /// The pictures each listed folder holds, which only serve as covers.
    @ObservationIgnored private var pictures: [String: [CloudItem]] = [:]
    /// The cover found for a folder, or nil inside when it has none. Asked for once per folder.
    @ObservationIgnored private var folderCovers: [String: EmbeddedArtwork?] = [:]
    @ObservationIgnored private let cache: URL

    init() {
        cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("1Pod-nextcloud", isDirectory: true)
        try? FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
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
                      let found = parseCloudLoginResult(reply, server: server)
                else { continue }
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
        CloudKeychain.delete()
        account = nil
        listings = [:]
        pictures = [:]
        folderCovers = [:]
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

    private func fetchListing(_ path: String) async -> [CloudItem]? {
        guard let account else { return nil }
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
    /// in the album's folder too, never above `root`. Each folder is asked about once.
    func folderCover(for item: CloudItem, within root: String) async -> EmbeddedArtwork? {
        for folder in coverFolders(forFile: item.path, within: root) {
            if let known = folderCovers[folder] {
                if let known { return known }
                continue
            }
            let found = await fetchCover(in: folder)
            folderCovers[folder] = .some(found)
            if let found { return found }
        }
        return nil
    }

    /// A folder's cover found earlier, without asking the server.
    func knownFolderCover(for item: CloudItem) -> EmbeddedArtwork? {
        for folder in coverFolders(forFile: item.path, within: "") {
            if case .some(.some(let art)) = folderCovers[folder] { return art }
        }
        return nil
    }

    private func fetchCover(in folder: String) async -> EmbeddedArtwork? {
        if pictures[folder] == nil, let items = await fetchListing(folder) { listings[folder] = items }
        var candidates: [(folder: String, pictures: [CloudItem])] = [(folder, pictures[folder] ?? [])]
        // A folder of scans inside the album's folder.
        for sub in listings[folder] ?? [] where sub.isFolder && scanFolderNames.contains(sub.name.lowercased()) {
            if pictures[sub.path] == nil, let items = await fetchListing(sub.path) { listings[sub.path] = items }
            candidates.append((sub.path, pictures[sub.path] ?? []))
        }
        for (place, found) in candidates {
            guard let chosen = folderCoverName(among: found.map(\.name), folder: (place as NSString).lastPathComponent),
                  let picture = found.first(where: { $0.name == chosen }),
                  (picture.byteLength ?? 0) < Int64(EmbeddedArtwork.maxBytes),
                  let bytes = await download(picture)
            else { continue }
            if let art = await Task.detached(operation: { EmbeddedArtwork(mime: "", bytes: bytes).map { shrunkCover($0) } }).value { return art }
        }
        return nil
    }

    /// A picture from the server, kept in memory only. Nil for anything that is not a picture.
    private func download(_ picture: CloudItem) async -> Data? {
        guard let account else { return nil }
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
    func file(for item: CloudItem) async throws -> URL {
        let destination = local(item)
        if FileManager.default.fileExists(atPath: destination.path) { return destination }
        guard let account else { throw URLError(.userAuthenticationRequired) }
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
