import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

/// A show as the directory or a feed names it. `feed` is the RSS address and doubles as its id.
public struct PodcastRef: Equatable, Hashable, Codable, Sendable {
    public var feed: String
    public var title: String

    public init(feed: String, title: String) {
        self.feed = feed
        self.title = title
    }
}

public struct PodcastShow: Equatable, Codable, Sendable, Identifiable {
    public var feed: String
    public var title: String
    public var author: String
    /// Where the show's cover can be fetched, when the directory or the feed gives one.
    public var artwork: String?

    public var id: String { feed }
    public var ref: PodcastRef { PodcastRef(feed: feed, title: title) }

    public init(feed: String, title: String, author: String, artwork: String? = nil) {
        self.feed = feed
        self.title = title
        self.author = author
        self.artwork = artwork
    }
}

public struct PodcastEpisode: Equatable, Codable, Sendable, Identifiable {
    public var id: String
    public var title: String
    public var published: Date?
    public var duration: TimeInterval?
    public var audio: URL
    public var byteLength: Int64?

    public init(id: String, title: String, published: Date?, duration: TimeInterval?, audio: URL, byteLength: Int64?) {
        self.id = id
        self.title = title
        self.published = published
        self.duration = duration
        self.audio = audio
        self.byteLength = byteLength
    }
}

/// The directory lookup. The term is the only thing sent.
public func podcastSearchURL(term: String) -> URL? {
    let trimmed = term.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    var parts = URLComponents(string: "https://itunes.apple.com/search")
    parts?.queryItems = [
        URLQueryItem(name: "media", value: "podcast"),
        URLQueryItem(name: "entity", value: "podcast"),
        URLQueryItem(name: "limit", value: "25"),
        URLQueryItem(name: "term", value: trimmed),
    ]
    return parts?.url
}

/// Reads the directory's JSON. Shows without a feed address cannot be opened, so they are left out.
public func parsePodcastSearch(_ data: Data) throws -> [PodcastShow] {
    struct Reply: Decodable {
        struct Item: Decodable {
            var collectionName: String?
            var trackName: String?
            var artistName: String?
            var feedUrl: String?
            var artworkUrl600: String?
            var artworkUrl100: String?
        }
        var results: [Item]
    }
    let reply = try JSONDecoder().decode(Reply.self, from: data)
    var seen = Set<String>()
    return reply.results.compactMap { item in
        guard let feed = item.feedUrl, let url = URL(string: feed), url.scheme?.hasPrefix("http") == true else { return nil }
        guard seen.insert(feed).inserted else { return nil }
        let title = (item.collectionName ?? item.trackName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let artwork = (item.artworkUrl600 ?? item.artworkUrl100).flatMap { URL(string: $0)?.scheme?.hasPrefix("http") == true ? $0 : nil }
        return PodcastShow(feed: feed, title: title.isEmpty ? feed : title, author: item.artistName ?? "", artwork: artwork)
    }
}

/// Plain HTTP is upgraded. Hosts that only speak HTTP will fail the download instead of loading in the clear.
public func secureURL(_ url: URL) -> URL {
    guard url.scheme?.lowercased() == "http", var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
    parts.scheme = "https"
    return parts.url ?? url
}

/// A file name for a downloaded episode: the episode title, cut down to what a file system takes.
public func episodeFileName(title: String, audio: URL) -> String {
    let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: " -_"))
    var stem = String(title.unicodeScalars.map { allowed.contains($0) ? Character($0) : " " })
    stem = stem.split(separator: " ").joined(separator: " ")
    if stem.count > 80 { stem = String(stem.prefix(80)).trimmingCharacters(in: .whitespaces) }
    if stem.isEmpty { stem = "Episode" }
    let ext = audio.pathExtension.lowercased()
    return stem + "." + (AudioFormat.from(extension: ext) == nil ? "mp3" : ext)
}

public struct PodcastFeed: Equatable, Sendable {
    public var title: String
    public var author: String
    public var artwork: String?
    public var episodes: [PodcastEpisode]
}

/// Reads an RSS feed. Items without an audio enclosure are skipped. Newest first, capped at `limit`.
public func parsePodcastFeed(_ data: Data, limit: Int = 60) -> PodcastFeed {
    let reader = FeedReader()
    let parser = XMLParser(data: data)
    parser.delegate = reader
    parser.parse()
    let sorted = reader.episodes.enumerated().sorted { lhs, rhs in
        switch (lhs.element.published, rhs.element.published) {
        case let (a?, b?) where a != b: return a > b
        default: return lhs.offset < rhs.offset
        }
    }.map(\.element)
    return PodcastFeed(title: reader.title, author: reader.author, artwork: reader.artwork, episodes: Array(sorted.prefix(max(0, limit))))
}

/// `1:02:03`, `62:03`, or a bare count of seconds.
public func podcastDuration(_ text: String) -> TimeInterval? {
    let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ":").map { Double($0) }
    guard !parts.isEmpty, parts.count <= 3, !parts.contains(where: { $0 == nil }) else { return nil }
    let total = parts.compactMap { $0 }.reduce(0) { $0 * 60 + $1 }
    return total > 0 ? total : nil
}

private final class FeedReader: NSObject, XMLParserDelegate {
    var title = ""
    var author = ""
    var artwork: String?
    var episodes: [PodcastEpisode] = []

    private var path: [String] = []
    private var text = ""
    private var item: Draft?

    private struct Draft {
        var title = ""
        var guid = ""
        var date = ""
        var duration = ""
        var audio: URL?
        var length: Int64?
    }

    private static let dates: [DateFormatter] = ["EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "dd MMM yyyy HH:mm:ss Z"].map {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = $0
        return formatter
    }

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String] = [:]) {
        path.append(name)
        text = ""
        if name == "item" { item = Draft() }
        // The show's cover: the iTunes image on the channel, three levels down.
        if name == "itunes:image", item == nil, path.count == 3, let address = attributes["href"], URL(string: address)?.scheme?.hasPrefix("http") == true {
            artwork = address
        }
        // Only web addresses. A feed must not be able to name a file on the phone, or anything else, as its audio.
        if name == "enclosure", item != nil, let address = attributes["url"],
           let url = URL(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
           let scheme = url.scheme?.lowercased(), scheme == "https" || scheme == "http", url.host?.isEmpty == false {
            let type = attributes["type"]?.lowercased() ?? ""
            let known = AudioFormat.from(extension: url.pathExtension) != nil
            if type.hasPrefix("audio") || (type.isEmpty && known) || (known && !type.hasPrefix("video")) {
                item?.audio = url
                item?.length = attributes["length"].flatMap { Int64($0) }.flatMap { $0 > 0 ? $0 : nil }
            }
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        text += string
    }

    func parser(_ parser: XMLParser, foundCDATA block: Data) {
        text += String(decoding: block, as: UTF8.self)
    }

    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        defer {
            if path.last == name { path.removeLast() }
            text = ""
        }
        if item != nil {
            switch name {
            case "title": if item?.title.isEmpty == true { item?.title = value }
            case "guid": item?.guid = value
            case "pubDate": item?.date = value
            case "itunes:duration": item?.duration = value
            case "item": finishItem()
            default: break
            }
            return
        }
        // A plain RSS image block is the fallback when there is no iTunes image.
        if name == "url", path.count == 4, path[2] == "image", artwork == nil, URL(string: value)?.scheme?.hasPrefix("http") == true {
            artwork = value
        }
        // Channel fields sit two levels down: rss, channel, field. An image block has its own title.
        guard path.count == 3 else { return }
        if name == "title", title.isEmpty { title = value }
        if name == "itunes:author", author.isEmpty { author = value }
    }

    private func finishItem() {
        defer { item = nil }
        guard let draft = item, let audio = draft.audio else { return }
        let published = Self.dates.lazy.compactMap { $0.date(from: draft.date) }.first
        episodes.append(PodcastEpisode(
            id: draft.guid.isEmpty ? audio.absoluteString : draft.guid,
            title: draft.title.isEmpty ? "Untitled episode" : draft.title,
            published: published,
            duration: podcastDuration(draft.duration),
            audio: audio,
            byteLength: draft.length
        ))
    }
}

/// A downloaded episode as it is listed and shown on Now Playing. Podcast files rarely carry
/// tags, so the title comes from the feed, the artist is the show's author and the album is the
/// show. With no author the show's own name stands in, and with nothing known the track is left alone.
public func episodeTrack(_ track: Track, title: String?, show: PodcastShow?) -> Track {
    func clean(_ text: String?) -> String { (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines) }
    var named = track
    let episode = clean(title)
    let album = clean(show?.title)
    let author = clean(show?.author)
    let artist = author.isEmpty ? album : author
    if !episode.isEmpty { named.title = episode }
    if !album.isEmpty { named.album = album }
    if !artist.isEmpty {
        named.artist = artist
        named.albumArtist = artist
    }
    return named
}
