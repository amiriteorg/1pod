import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/// A Nextcloud account as the server's own sign-in hands it over: an app password, not the
/// listener's real one, which can be revoked from the server at any time.
public struct CloudAccount: Equatable, Codable, Sendable {
    public var server: URL
    /// The name the listener signed in with. Every request is authorized with it.
    public var user: String
    public var appPassword: String
    /// The account's id on the server, which names its folder of files. It is not always the name
    /// signed in with: an email address or a directory's name signs in to an account with an id of
    /// its own. Nil until the server has been asked, and then the name signed in with stands in.
    public var userID: String?

    public init(server: URL, user: String, appPassword: String, userID: String? = nil) {
        self.server = server
        self.user = user
        self.appPassword = appPassword
        self.userID = userID
    }

    /// The header that goes with every request to the server.
    public var authorization: String {
        "Basic " + Data("\(user):\(appPassword)".utf8).base64EncodedString()
    }

    /// The name in the address of the account's files.
    public var filesUser: String { userID ?? user }
}

/// A folder or an audio file on the server. `path` is relative to the account's files, with no slash at either end.
public struct CloudItem: Equatable, Sendable, Identifiable {
    public var path: String
    public var isFolder: Bool
    public var byteLength: Int64?
    public var modifiedAtMillis: Int64

    public var id: String { path }
    public var name: String { (path as NSString).lastPathComponent }
    public var format: AudioFormat? { isFolder ? nil : AudioFormat.from(extension: (path as NSString).pathExtension) }

    public init(path: String, isFolder: Bool, byteLength: Int64? = nil, modifiedAtMillis: Int64 = 0) {
        self.path = path
        self.isFolder = isFolder
        self.byteLength = byteLength
        self.modifiedAtMillis = modifiedAtMillis
    }
}

/// Reads a server address the way people type one. Plain HTTP is refused: the app password
/// goes out with every request and would be readable on the network.
public func cloudServerURL(_ typed: String) -> URL? {
    var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !text.isEmpty else { return nil }
    if !text.contains("://") { text = "https://" + text }
    guard var parts = URLComponents(string: text), parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty else { return nil }
    parts.user = nil
    parts.password = nil
    parts.query = nil
    parts.fragment = nil
    // Everything from here on is a page of the server, as in an address copied from the browser.
    let pages: Set<String> = ["index.php", "remote.php", "apps", "login"]
    let folders = parts.path.split(separator: "/").prefix { !pages.contains($0.lowercased()) }
    parts.path = folders.map { "/" + $0 }.joined()
    return parts.url
}

/// Where the browser sign-in starts. POST to it.
public func cloudLoginStartURL(server: URL) -> URL {
    server.appendingPathComponent("index.php/login/v2")
}

public struct CloudLoginStart: Equatable, Sendable {
    /// The page the listener signs in on, in their browser.
    public var login: URL
    /// Where the app asks whether they have finished.
    public var poll: URL
    public var token: String
}

public func parseCloudLoginStart(_ data: Data, server: URL) -> CloudLoginStart? {
    struct Reply: Decodable {
        struct Poll: Decodable {
            var token: String
            var endpoint: String
        }
        var poll: Poll
        var login: String
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data),
          let login = URL(string: reply.login), let poll = URL(string: reply.poll.endpoint),
          sameServer(login, server), sameServer(poll, server), !reply.poll.token.isEmpty
    else { return nil }
    return CloudLoginStart(login: login, poll: poll, token: reply.poll.token)
}

/// The account, once the listener has finished signing in. The server names itself in the
/// reply. That address is used only when it is the same host that was asked.
public func parseCloudLoginResult(_ data: Data, server: URL) -> CloudAccount? {
    struct Reply: Decodable {
        var server: String
        var loginName: String
        var appPassword: String
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data), !reply.loginName.isEmpty, !reply.appPassword.isEmpty else { return nil }
    let named = cloudServerURL(reply.server)
    let home = named.flatMap { sameServer($0, server) ? $0 : nil } ?? server
    return CloudAccount(server: home, user: reply.loginName, appPassword: reply.appPassword)
}

/// Where the server says which account is signed in. Asked once after signing in, with the header
/// `OCS-APIRequest: true`, which the server wants on every request to this interface.
public func cloudUserURL(server: URL) -> URL {
    let base = server.appendingPathComponent("ocs/v1.php/cloud/user")
    guard var parts = URLComponents(url: base, resolvingAgainstBaseURL: false) else { return base }
    parts.queryItems = [URLQueryItem(name: "format", value: "json")]
    return parts.url ?? base
}

/// The account's id, from the server's answer about the signed-in account. Nil when the answer is
/// not that, or names no id that can stand in an address: empty, "." or "..", or with a slash.
public func parseCloudUserID(_ data: Data) -> String? {
    struct Reply: Decodable {
        struct OCS: Decodable {
            struct Meta: Decodable {
                var status: String?
            }
            struct User: Decodable {
                var id: String
            }
            var meta: Meta?
            var data: User
        }
        var ocs: OCS
    }
    guard let reply = try? JSONDecoder().decode(Reply.self, from: data) else { return nil }
    if let status = reply.ocs.meta?.status, status.lowercased() != "ok" { return nil }
    let id = reply.ocs.data.id
    guard !id.isEmpty, id != ".", id != "..", !id.contains("/") else { return nil }
    return id
}

/// True when `url` is HTTPS on the host `server` names. A request to the listener's Nextcloud or
/// music server follows a redirect only when this holds, so the password or token it carries
/// goes to that server and nowhere else.
public func sameServer(_ url: URL, _ server: URL) -> Bool {
    url.scheme?.lowercased() == "https" && url.host?.lowercased() == server.host?.lowercased()
}

/// The WebDAV address of a folder or file in the account. The folder is named by the account's id,
/// and by the name signed in with until the id is known.
public func cloudFilesURL(account: CloudAccount, path: String) -> URL {
    var url = account.server.appendingPathComponent("remote.php/dav/files").appendingPathComponent(account.filesUser)
    for part in path.split(separator: "/") where part != "." && part != ".." {
        url.appendPathComponent(String(part))
    }
    return url
}

/// What a listing asks the server for.
public let cloudListingBody = Data("""
    <?xml version="1.0" encoding="UTF-8"?>
    <d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>
    """.utf8)

/// Reads a WebDAV listing of `path`: the folders in it, then the audio files, each in name order.
/// The folder itself, other kinds of file, and anything the server names outside `path` are left out.
public func parseCloudListing(_ data: Data, account: CloudAccount, path: String) -> [CloudItem] {
    parseCloudFolder(data, account: account, path: path).items
}

/// What one folder on the server holds: the folders and audio files a listener can open, and
/// apart from those the pictures, which only ever serve as an album's cover.
public struct CloudFolder: Equatable, Sendable {
    public var items: [CloudItem]
    public var pictures: [CloudItem]

    public init(items: [CloudItem], pictures: [CloudItem]) {
        self.items = items
        self.pictures = pictures
    }
}

public func parseCloudFolder(_ data: Data, account: CloudAccount, path: String) -> CloudFolder {
    let reader = ListingReader()
    let parser = XMLParser(data: data)
    parser.shouldProcessNamespaces = true
    parser.delegate = reader
    parser.parse()
    let root = "/remote.php/dav/files/"
    let folder = path.split(separator: "/").joined(separator: "/")
    var items: [CloudItem] = []
    var pictures: [CloudItem] = []
    var seen = Set<String>()
    for entry in reader.entries {
        guard let decoded = entry.href.removingPercentEncoding, let range = decoded.range(of: root) else { continue }
        var parts = decoded[range.upperBound...].split(separator: "/").map(String.init)
        guard !parts.isEmpty else { continue }
        parts.removeFirst()
        guard !parts.contains(".."), !parts.contains(".") else { continue }
        let itemPath = parts.joined(separator: "/")
        // Direct children only.
        let parent = parts.dropLast().joined(separator: "/")
        guard !itemPath.isEmpty, itemPath != folder, parent == folder, seen.insert(itemPath).inserted else { continue }
        let item = CloudItem(path: itemPath, isFolder: entry.isFolder, byteLength: entry.length, modifiedAtMillis: entry.modified)
        if item.isFolder || item.format != nil {
            items.append(item)
        } else if pictureEndings.contains((item.name as NSString).pathExtension.lowercased()) {
            pictures.append(item)
        }
    }
    let sorted = items.sorted { lhs, rhs in
        if lhs.isFolder != rhs.isFolder { return lhs.isFolder }
        return lhs.name.localizedStandardCompare(rhs.name) == .orderedAscending
    }
    return CloudFolder(items: sorted, pictures: pictures)
}

private final class ListingReader: NSObject, XMLParserDelegate {
    struct Entry {
        var href = ""
        var isFolder = false
        var length: Int64?
        var modified: Int64 = 0
    }

    var entries: [Entry] = []
    private var current: Entry?
    private var text = ""

    private static let dates: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return formatter
    }()

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        text = ""
        if name == "response" { current = Entry() }
        if name == "collection" { current?.isFolder = true }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        text += string
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch name {
        case "href": if current?.href.isEmpty == true { current?.href = value }
        case "getcontentlength": current?.length = Int64(value)
        case "getlastmodified": current?.modified = Self.dates.date(from: value).map { Int64($0.timeIntervalSince1970 * 1000) } ?? 0
        case "response":
            if let current, !current.href.isEmpty { entries.append(current) }
            current = nil
        default: break
        }
        text = ""
    }
}
