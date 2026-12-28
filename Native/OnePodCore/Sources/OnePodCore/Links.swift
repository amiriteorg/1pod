import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

// Adding something by its address, and the two kinds of list files other players write: OPML for
// podcasts and M3U for playlists. Nothing here sends anything.

/// A name and password a feed asks for. Kept in the keychain, by the app.
public struct FeedLogin: Equatable, Codable, Sendable {
    public var user: String
    public var password: String

    public init(user: String, password: String) {
        self.user = user
        self.password = password
    }

    public var authorization: String { "Basic " + Data("\(user):\(password)".utf8).base64EncodedString() }
}

/// An address as it was typed or pasted. Plain HTTP is read as HTTPS, the schemes podcast apps
/// give their links are read as the web's, and a name and password written into it are taken out,
/// so they are never kept with the address.
public struct TypedLink: Equatable, Sendable {
    public var url: URL
    public var login: FeedLogin?
}

public func typedLink(_ typed: String) -> TypedLink? {
    var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    // "feed:https://…" holds a whole address; "feed://…" stands in for the scheme.
    for scheme in ["feed", "podcast", "pcast", "itpc", "itms-podcast"] where text.lowercased().hasPrefix(scheme + ":") {
        text = String(text.dropFirst(scheme.count + 1))
        if text.hasPrefix("//") { text = "https:" + text }
        break
    }
    guard !text.isEmpty, !text.contains(where: \.isWhitespace) else { return nil }
    if !text.contains("://") { text = "https://" + text }
    guard var parts = URLComponents(string: text), let scheme = parts.scheme?.lowercased(), scheme == "https" || scheme == "http",
          let host = parts.host, host.contains("."), !host.hasPrefix("."), !host.hasSuffix(".") else { return nil }
    var login: FeedLogin?
    if let user = parts.user, !user.isEmpty { login = FeedLogin(user: user, password: parts.password ?? "") }
    parts.user = nil
    parts.password = nil
    parts.fragment = nil
    guard let plain = parts.url else { return nil }
    return TypedLink(url: secureURL(plain), login: login)
}

/// What an address turned out to be.
public enum LinkKind: Equatable, Sendable {
    /// A podcast's feed.
    case feed
    /// One audio file.
    case audio
    /// Sound that does not end: a radio station.
    case station
    /// A list of podcasts.
    case showList
    /// A page or a file 1Pod has no use for.
    case other
}

/// Tells an address by what it answered with: its type, whether it says how long it is, the
/// headers radio stations send, and the first of its bytes.
public func linkKind(url: URL, contentType: String?, byteLength: Int64?, isRadio: Bool, head: Data) -> LinkKind {
    let type = (contentType ?? "").lowercased().split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
    let text = String(decoding: head.prefix(4096), as: UTF8.self).lowercased()
    if text.contains("<opml") { return .showList }
    if text.contains("<rss") || text.contains("<rdf:rdf") { return .feed }
    if isRadio || isStationList(url, contentType: contentType) || type.contains("apple.mpegurl") || url.pathExtension.lowercased() == "m3u8" { return .station }
    if text.hasPrefix("#extm3u") || text.hasPrefix("[playlist]") { return .station }
    let named = AudioFormat.from(extension: url.pathExtension) != nil
    if type.hasPrefix("audio/") { return byteLength == nil && !named ? .station : .audio }
    if type.hasPrefix("text/html") || text.contains("<!doctype html") || text.contains("<html") { return .other }
    return named ? .audio : .other
}

/// What a station list, a .pls or .m3u file, calls its first station. Nil when it does not say.
/// Lists that name several servers for one station number them, "Name (#1): about", and only the
/// name is kept.
public func stationListName(_ data: Data) -> String? {
    for line in String(decoding: data.prefix(4096), as: UTF8.self).split(whereSeparator: \.isNewline) {
        let said: Substring
        if line.lowercased().hasPrefix("title1=") {
            said = line.dropFirst(7)
        } else if line.lowercased().hasPrefix("#extinf:-1"), let comma = line.firstIndex(of: ",") {
            said = line[line.index(after: comma)...]
        } else {
            continue
        }
        var name = said
        if let mark = said.range(of: "(#") {
            let before = said[..<mark.lowerBound]
            name = before.allSatisfy(\.isWhitespace) ? said[mark.upperBound...].drop { $0 != ")" }.dropFirst() : before
        }
        let kept = name.trimmingCharacters(in: .whitespaces)
        return kept.isEmpty ? nil : kept
    }
    return nil
}

/// The feed a web page says it has, as podcasts' own sites do, for an address copied from the
/// address bar. Nil when the page names none.
public func feedLink(inPage page: Data, at url: URL) -> URL? {
    let text = String(decoding: page, as: UTF8.self)
    var rest = text[...]
    while let start = rest.range(of: "<link", options: .caseInsensitive) {
        rest = rest[start.upperBound...]
        guard let end = rest.firstIndex(of: ">") else { return nil }
        let tag = String(rest[..<end])
        rest = rest[end...]
        guard tag.range(of: "application/rss+xml", options: .caseInsensitive) != nil,
              let name = tag.range(of: "href", options: .caseInsensitive) else { continue }
        let after = tag[name.upperBound...].drop { $0 == "=" || $0.isWhitespace }
        guard let quote = after.first, quote == "\"" || quote == "'" else { continue }
        let address = decodedEntities(String(after.dropFirst().prefix { $0 != quote }))
        guard let found = URL(string: address, relativeTo: url)?.absoluteURL, let scheme = found.scheme?.lowercased(), scheme == "https" || scheme == "http" else { continue }
        return secureURL(found)
    }
    return nil
}

/// Where the directory tells the feed of a show, for a link shared from Apple Podcasts. Its answer
/// is read like a search's. Nil for any other address.
public func sharedShowURL(_ url: URL) -> URL? {
    guard let host = url.host?.lowercased(), host == "podcasts.apple.com" || host == "itunes.apple.com",
          let part = url.pathComponents.last(where: { $0.hasPrefix("id") }) else { return nil }
    let number = part.dropFirst(2)
    guard !number.isEmpty, number.count <= 20, number.allSatisfy({ $0.isASCII && $0.isNumber }) else { return nil }
    return URL(string: "https://itunes.apple.com/lookup?id=\(number)&entity=podcast")
}

/// What a file fetched from an address is called: the last part of the address, with an ending
/// its type stands for when it has none of its own.
public func linkFileName(url: URL, contentType: String?) -> String {
    let last = (url.lastPathComponent.removingPercentEncoding ?? url.lastPathComponent)
        .replacingOccurrences(of: "/", with: "-").replacingOccurrences(of: ":", with: "-")
    var stem = (last as NSString).deletingPathExtension.trimmingCharacters(in: CharacterSet(charactersIn: ". ").union(.controlCharacters))
    if stem.isEmpty { stem = url.host ?? "Audio" }
    if AudioFormat.from(extension: (last as NSString).pathExtension) != nil { return String(stem.prefix(120)) + "." + (last as NSString).pathExtension.lowercased() }
    let type = (contentType ?? "").lowercased()
    let endings: [(String, String)] = [("mp4", "m4a"), ("m4a", "m4a"), ("aac", "aac"), ("flac", "flac"), ("wav", "wav"), ("aiff", "aiff"), ("opus", "opus"), ("ogg", "ogg")]
    return String(stem.prefix(120)) + "." + (endings.first { type.contains($0.0) }?.1 ?? "mp3")
}

// MARK: Lists of podcasts

/// The shows in an OPML file, as podcast apps export them, each once and in order.
public func parseShowList(_ data: Data) -> [PodcastShow] {
    let reader = OutlineReader()
    let parser = XMLParser(data: data)
    parser.delegate = reader
    if !parser.parse() {
        let second = OutlineReader()
        let again = XMLParser(data: mendedFeed(data))
        again.delegate = second
        again.parse()
        if second.shows.count > reader.shows.count { return second.shows }
    }
    return reader.shows
}

private final class OutlineReader: NSObject, XMLParserDelegate {
    var shows: [PodcastShow] = []
    private var seen: Set<String> = []

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        guard name.lowercased() == "outline" else { return }
        let named = Dictionary(attributes.map { ($0.key.lowercased(), $0.value) }, uniquingKeysWith: { first, _ in first })
        // A feed with a name and password in its address is left out: they are not kept with it.
        guard let address = named["xmlurl"], let link = typedLink(address), link.login == nil, seen.insert(link.url.absoluteString).inserted else { return }
        let title = decodedEntities((named["title"] ?? named["text"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
        shows.append(PodcastShow(feed: link.url.absoluteString, title: title.isEmpty ? link.url.host ?? address : title, author: ""))
    }
}

/// An OPML file of the listener's shows, for another podcast app.
public func showList(_ shows: [PodcastShow]) -> Data {
    func plain(_ text: String) -> String {
        text.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
    }
    let rows = shows.map { "    <outline type=\"rss\" text=\"\(plain($0.title))\" title=\"\(plain($0.title))\" xmlUrl=\"\(plain($0.feed))\"/>\n" }.joined()
    return Data("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n  <head><title>1Pod podcasts</title></head>\n  <body>\n\(rows)  </body>\n</opml>\n".utf8)
}

// MARK: Playlists

/// The songs an M3U file lists, in order, as the paths it gives them.
public func parsePlaylistFile(_ data: Data) -> [String] {
    var bytes = data
    if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { bytes = bytes.dropFirst(3) }
    let text = String(data: bytes, encoding: .utf8) ?? String(data: bytes, encoding: .isoLatin1) ?? ""
    // A stream's own list of pieces is no playlist.
    guard !text.contains("#EXT-X-") else { return [] }
    return text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        .filter { !$0.isEmpty && !$0.hasPrefix("#") && !$0.lowercased().hasPrefix("http") }
        .map { path in
            let bare = path.lowercased().hasPrefix("file://") ? String(path.dropFirst(7)) : path
            return (bare.removingPercentEncoding ?? bare).replacingOccurrences(of: "\\", with: "/")
        }
}

/// The library's songs a playlist file means, in its order. Its paths are from another computer,
/// so a song is told by as much of the end of its path as agrees: the file's name must, without
/// its ending, and of several with that name the one whose folders agree the furthest is meant.
public func playlistSongs(_ paths: [String], in tracks: [Track]) -> [TrackID] {
    func folded(_ text: String) -> String { text.precomposedStringWithCanonicalMapping.lowercased() }
    func parts(_ path: String) -> [String] {
        var parts = path.split(separator: "/").map { folded(String($0)) }
        if let last = parts.popLast() { parts.append((last as NSString).deletingPathExtension) }
        return parts.reversed()
    }
    var named: [String: [(parts: [String], id: TrackID)]] = [:]
    for track in tracks {
        let all = parts(track.relativePath)
        if let name = all.first { named[name, default: []].append((all, track.id)) }
    }
    return paths.compactMap { path in
        let wanted = parts(path)
        guard let name = wanted.first, let found = named[name] else { return nil }
        func agreeing(_ parts: [String]) -> Int { zip(wanted, parts).prefix { $0 == $1 }.count }
        var best = found[0]
        for next in found.dropFirst() where agreeing(next.parts) > agreeing(best.parts) { best = next }
        return best.id
    }
}
