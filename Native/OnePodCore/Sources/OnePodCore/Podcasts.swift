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
    // A plus sign means a space in a query, so a real one is written out.
    let query = parts?.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
    parts?.percentEncodedQuery = query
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
    // Port 80 is plain HTTP's own. Nothing answers HTTPS there.
    if parts.port == 80 { parts.port = nil }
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
    var reader = FeedReader()
    // The parser stops at the first mistake, and many feeds have one. They are read again, mended.
    if !reader.read(data) {
        let second = FeedReader()
        second.read(mendedFeed(data))
        if second.episodes.count >= reader.episodes.count { reader = second }
    }
    // An episode with no date goes where it stands in the feed: with the one before it.
    var date = reader.episodes.lazy.compactMap(\.published).first ?? .distantPast
    let sorted = reader.episodes.enumerated().map { place, episode -> (date: Date, place: Int, episode: PodcastEpisode) in
        date = episode.published ?? date
        return (date, place, episode)
    }.sorted { lhs, rhs in
        lhs.date != rhs.date ? lhs.date > rhs.date : lhs.place < rhs.place
    }.map(\.episode)
    return PodcastFeed(title: reader.title, author: reader.author, artwork: reader.artwork, episodes: Array(sorted.prefix(max(0, limit))))
}

/// A feed's episodes just read, with the downloaded ones it has dropped since still among them, each
/// where its date puts it. A feed often lists only its latest, and an episode on the phone that no
/// list shows can be neither played nor deleted.
public func episodesKeepingDownloads(_ fresh: [PodcastEpisode], before: [PodcastEpisode], downloaded: Set<String>) -> [PodcastEpisode] {
    let listed = Set(fresh.map(\.id))
    var episodes = fresh
    for episode in before where downloaded.contains(episode.id) && !listed.contains(episode.id) {
        let date = episode.published ?? .distantPast
        let place = episodes.firstIndex { ($0.published ?? .distantFuture) < date } ?? episodes.count
        episodes.insert(episode, at: place)
    }
    return episodes
}

/// `1:02:03`, `62:03`, or a bare count of seconds. Nil for anything longer than some months.
public func podcastDuration(_ text: String) -> TimeInterval? {
    let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ":").map { part in
        // Digits and a point only: Double also reads "inf", "nan" and "0x10".
        part.allSatisfy { ("0"..."9").contains($0) || $0 == "." } ? Double(part) : nil
    }
    guard !parts.isEmpty, parts.count <= 3, !parts.contains(where: { $0 == nil }) else { return nil }
    let total = parts.compactMap { $0 }.reduce(0) { $0 * 60 + $1 }
    return total > 0 && total < 10_000_000 ? total : nil
}

/// A date as feeds write it: "Mon, 05 Jan 2026 08:00:00 GMT", with or without the day of the week
/// and the seconds, with a year of two digits, with a zone by name or by hours, or "2026-01-05T08:00:00Z".
/// No zone means UTC. Read by hand, as a date formatter takes one exact shape at a time.
public func podcastDate(_ text: String) -> Date? {
    let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
    if clean.first?.isNumber == true, let dash = clean.firstIndex(of: "-"), clean.distance(from: clean.startIndex, to: dash) == 4 {
        return isoDate(clean)
    }
    // Past the day of the week.
    let rest = clean.firstIndex(of: ",").map { clean[clean.index(after: $0)...] } ?? clean[...]
    let words = rest.split(whereSeparator: \.isWhitespace).map(String.init)
    let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
    guard words.count >= 3, let day = Int(words[0]), let month = months.firstIndex(of: String(words[1].lowercased().prefix(3))),
          var year = Int(words[2]), year >= 0 else { return nil }
    if words[2].count == 2 { year += year < 70 ? 2000 : 1900 }
    let clock = words.count > 3 ? clockSeconds(words[3]) : 0
    let zone = words.count > 4 ? zoneSeconds(words[4]) : 0
    guard let clock, let zone else { return nil }
    return date(year: year, month: month + 1, day: day, seconds: clock - zone)
}

/// "2026-01-05", alone or with "T08:00:00", a fraction and a zone.
private func isoDate(_ text: String) -> Date? {
    let halves = text.split(maxSplits: 1, whereSeparator: { $0 == "T" || $0 == "t" || $0 == " " }).map(String.init)
    let days = halves[0].split(separator: "-").map { Int($0) }
    guard days.count == 3, let year = days[0], let month = days[1], let day = days[2] else { return nil }
    guard halves.count > 1 else { return date(year: year, month: month, day: day, seconds: 0) }
    let time = halves[1].trimmingCharacters(in: .whitespaces)
    let mark = time.firstIndex { !$0.isNumber && $0 != ":" && $0 != "." } ?? time.endIndex
    guard let clock = clockSeconds(String(time[..<mark])),
          let zone = mark == time.endIndex ? 0 : zoneSeconds(time[mark...].trimmingCharacters(in: .whitespaces)) else { return nil }
    return date(year: year, month: month, day: day, seconds: clock - zone)
}

/// "08:00" or "08:00:30", the fraction of a second left off.
private func clockSeconds(_ text: String) -> Int? {
    let parts = text.split(separator: ":").map { Int($0.prefix { $0 != "." }) }
    guard (2...3).contains(parts.count), let hour = parts[0], let minute = parts[1], let second = parts.count == 3 ? parts[2] : 0,
          (0..<24).contains(hour), (0..<60).contains(minute), (0...60).contains(second) else { return nil }
    return hour * 3600 + minute * 60 + second
}

/// How far a zone is ahead of UTC. One that is not known counts as UTC: the day matters more than the hour.
private func zoneSeconds(_ text: String) -> Int? {
    if let sign = text.first, sign == "+" || sign == "-" {
        let digits = text.dropFirst().filter { $0 != ":" }
        guard digits.count == 4 || digits.count == 2, let value = Int(digits) else { return nil }
        let seconds = digits.count == 2 ? value * 3600 : (value / 100) * 3600 + (value % 100) * 60
        return sign == "-" ? -seconds : seconds
    }
    let hours = ["EST": -5, "EDT": -4, "CST": -6, "CDT": -5, "MST": -7, "MDT": -6, "PST": -8, "PDT": -7, "BST": 1, "CET": 1, "CEST": 2, "EET": 2, "EEST": 3, "JST": 9, "AEST": 10, "AEDT": 11]
    return (hours[text.uppercased()] ?? 0) * 3600
}

private func date(year: Int, month: Int, day: Int, seconds: Int) -> Date? {
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    let lengths = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
    guard (1900...9999).contains(year), (1...12).contains(month), (1...lengths[month - 1]).contains(day) else { return nil }
    // Days since 1970, counting years from March so the leap day comes last.
    let shifted = month <= 2 ? year - 1 : year
    let era = shifted / 400
    let ofEra = shifted - era * 400
    let ofYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
    let days = era * 146_097 + ofEra * 365 + ofEra / 4 - ofEra / 100 + ofYear - 719_468
    return Date(timeIntervalSince1970: TimeInterval(days * 86_400 + seconds))
}

/// The names web pages use for signs, and XML does not know.
private let entityNames: [String: UInt32] = [
    "amp": 38, "lt": 60, "gt": 62, "quot": 34, "apos": 39, "nbsp": 160, "iexcl": 161, "cent": 162, "pound": 163, "yen": 165, "sect": 167,
    "copy": 169, "laquo": 171, "reg": 174, "deg": 176, "plusmn": 177, "middot": 183, "raquo": 187, "frac12": 189, "iquest": 191,
    "Agrave": 192, "Aacute": 193, "Acirc": 194, "Atilde": 195, "Auml": 196, "Aring": 197, "AElig": 198, "Ccedil": 199, "Egrave": 200,
    "Eacute": 201, "Ecirc": 202, "Euml": 203, "Iacute": 205, "Icirc": 206, "Iuml": 207, "Ntilde": 209, "Oacute": 211, "Ocirc": 212,
    "Otilde": 213, "Ouml": 214, "times": 215, "Oslash": 216, "Uacute": 218, "Ucirc": 219, "Uuml": 220, "szlig": 223, "agrave": 224,
    "aacute": 225, "acirc": 226, "atilde": 227, "auml": 228, "aring": 229, "aelig": 230, "ccedil": 231, "egrave": 232, "eacute": 233,
    "ecirc": 234, "euml": 235, "igrave": 236, "iacute": 237, "icirc": 238, "iuml": 239, "ntilde": 241, "ograve": 242, "oacute": 243,
    "ocirc": 244, "otilde": 245, "ouml": 246, "oslash": 248, "ugrave": 249, "uacute": 250, "ucirc": 251, "uuml": 252, "yacute": 253,
    "ndash": 8211, "mdash": 8212, "lsquo": 8216, "rsquo": 8217, "sbquo": 8218, "ldquo": 8220, "rdquo": 8221, "bdquo": 8222,
    "bull": 8226, "hellip": 8230, "euro": 8364, "trade": 8482,
]

/// The sign an entity stands for, given what is between "&" and ";". Nil when it stands for none,
/// or for one that text cannot hold.
private func entityScalar(_ name: String) -> Unicode.Scalar? {
    if name.hasPrefix("#") {
        let digits = name.dropFirst()
        let value = digits.first == "x" || digits.first == "X" ? UInt32(digits.dropFirst(), radix: 16) : UInt32(digits)
        guard let value, value >= 32 || value == 9 || value == 10 || value == 13 else { return nil }
        return Unicode.Scalar(value)
    }
    return entityNames[name].flatMap(Unicode.Scalar.init)
}

/// Text with its entities read. Titles often carry them a second time, or inside CDATA, where XML
/// leaves them as they are.
func decodedEntities(_ text: String) -> String {
    guard text.contains("&") else { return text }
    var result = ""
    var rest = text[...]
    while let start = rest.firstIndex(of: "&") {
        result += rest[..<start]
        let after = rest[rest.index(after: start)...]
        if let end = after.prefix(10).firstIndex(of: ";"), let scalar = entityScalar(String(after[..<end])) {
            result.unicodeScalars.append(scalar)
            rest = after[after.index(after: end)...]
        } else {
            result += "&"
            rest = after
        }
    }
    return result + rest
}

/// A feed with the mistakes that stop an XML parser put right: anything before the first tag,
/// control characters, an "&" on its own, and entities XML has no name for. What stands in CDATA
/// is left as it is. The bytes are worked on, so any encoding that keeps ASCII as ASCII is fine.
func mendedFeed(_ data: Data) -> Data {
    let bytes = [UInt8](data)
    guard let first = bytes.firstIndex(of: UInt8(ascii: "<")) else { return data }
    let open = [UInt8]("<![CDATA[".utf8)
    let close = [UInt8]("]]>".utf8)
    var mended: [UInt8] = []
    mended.reserveCapacity(bytes.count + 256)
    var at = first
    var quoted = false
    while at < bytes.count {
        let byte = bytes[at]
        if byte < 32, byte != 9, byte != 10, byte != 13 {
            at += 1
            continue
        }
        if !quoted, byte == UInt8(ascii: "<"), bytes[at...].starts(with: open) { quoted = true }
        if quoted, byte == UInt8(ascii: "]"), bytes[at...].starts(with: close) { quoted = false }
        if !quoted, byte == UInt8(ascii: "&") {
            let name = bytes[(at + 1)...].prefix(10).prefix { $0 != UInt8(ascii: ";") }
            let end = at + 1 + name.count
            if end < bytes.count, bytes[end] == UInt8(ascii: ";"), let scalar = entityScalar(String(decoding: name, as: UTF8.self)) {
                mended += Array("&#\(scalar.value);".utf8)
                at = end + 1
            } else {
                mended += Array("&amp;".utf8)
                at += 1
            }
            continue
        }
        mended.append(byte)
        at += 1
    }
    return Data(mended)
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

    /// False when the parser met something it could not read, and stopped there.
    @discardableResult
    func read(_ data: Data) -> Bool {
        let parser = XMLParser(data: data)
        parser.delegate = self
        return parser.parse()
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
            case "title": if item?.title.isEmpty == true { item?.title = decodedEntities(value) }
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
        if name == "title", title.isEmpty { title = decodedEntities(value) }
        if name == "itunes:author", author.isEmpty { author = decodedEntities(value) }
    }

    private func finishItem() {
        defer { item = nil }
        guard let draft = item, let audio = draft.audio else { return }
        episodes.append(PodcastEpisode(
            id: draft.guid.isEmpty ? audio.absoluteString : draft.guid,
            title: draft.title.isEmpty ? "Untitled episode" : draft.title,
            published: podcastDate(draft.date),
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
