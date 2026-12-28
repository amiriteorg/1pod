import Foundation

// Lyrics, an Advanced setting that is off until the listener turns it on. They come from a Lyrica
// server the listener runs (https://github.com/Wilooper/Lyrica), and from nowhere else: 1Pod
// ships no lyrics and knows no server of its own. This file only builds addresses and reads
// replies. The app's `LyricsServer` is the one place that sends a request, to that one server.
//
// What goes out is a song's artist and title, nothing else, and only for a song whose lyrics
// the listener opens, or the one after it in the list.

/// One line of a song's words. `start` is when it is sung, in milliseconds from the start of the
/// song, for lyrics that follow the song. It is nil for plain lyrics.
public struct LyricLine: Equatable, Codable, Sendable {
    public var text: String
    public var start: Int?

    public init(text: String, start: Int? = nil) {
        self.text = text
        self.start = start
    }
}

/// A song's words as the server gave them: timed lines in the order they are sung, or plain
/// lines in which an empty line parts two verses.
public struct Lyrics: Equatable, Codable, Sendable {
    public var lines: [LyricLine]

    public init(lines: [LyricLine]) {
        self.lines = lines
    }

    /// True when every line knows when it is sung.
    public var isTimed: Bool { !lines.isEmpty && lines.allSatisfy { $0.start != nil } }
}

/// What the server said about one song.
public enum LyricsAnswer: Equatable, Sendable {
    case found(Lyrics)
    /// The server looked and has none. Kept for a day.
    case notFound
    /// The server could not answer, or the answer could not be read. Not kept, so the next look asks again.
    case failed
}

// MARK: The server's address

/// Reads a Lyrica address the way people type one: a host, a port if it has one, and a path if
/// it sits behind a proxy. Plain HTTP is refused. The song being played goes out with every
/// request, and over plain HTTP anyone on the way could read it.
public func lyricaServerURL(_ typed: String) -> URL? {
    var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !text.isEmpty else { return nil }
    if !text.contains("://") { text = "https://" + text }
    guard var parts = URLComponents(string: text), parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty else { return nil }
    parts.scheme = "https"
    parts.user = nil
    parts.password = nil
    parts.query = nil
    parts.fragment = nil
    var path = parts.path
    while path.hasSuffix("/") { path.removeLast() }
    // An address copied from the server's own examples ends in one of these.
    for tail in ["/lyrics", "/health"] where path.lowercased().hasSuffix(tail) {
        path = String(path.dropLast(tail.count))
    }
    while path.hasSuffix("/") { path.removeLast() }
    parts.path = path
    return parts.url
}

/// The address of one of the server's own paths, below wherever it sits. Nil for an address that is not HTTPS.
private func lyricaURL(_ server: URL, path tail: String, query: [URLQueryItem]) -> URL? {
    guard server.scheme?.lowercased() == "https", let host = server.host, !host.isEmpty,
          var parts = URLComponents(url: server, resolvingAgainstBaseURL: false) else { return nil }
    parts.user = nil
    parts.password = nil
    parts.fragment = nil
    var path = parts.path
    while path.hasSuffix("/") { path.removeLast() }
    parts.path = path + tail
    parts.queryItems = query.isEmpty ? nil : query
    // A plus sign in a query means a space to the server, so it is spelled out.
    parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
    return parts.url
}

/// The question for one song: its artist and its title, and that lines with times are wanted
/// where the server has them. Nil when either name is empty, or when the server is not HTTPS.
public func lyricaRequestURL(server: URL, artist: String, title: String) -> URL? {
    let artist = artist.trimmingCharacters(in: .whitespacesAndNewlines)
    let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !artist.isEmpty, !title.isEmpty else { return nil }
    return lyricaURL(server, path: "/lyrics/", query: [
        URLQueryItem(name: "artist", value: artist),
        URLQueryItem(name: "song", value: title),
        URLQueryItem(name: "timestamps", value: "true"),
    ])
}

/// The server's health check, asked once when Lyrics is turned on, to see that the address is a
/// Lyrica server. Nothing about the listener's music goes with it.
public func lyricaHealthURL(server: URL) -> URL? {
    lyricaURL(server, path: "/health", query: [])
}

/// Whether a health check's answer came from a Lyrica server that is up.
public func isLyricaHealthy(_ data: Data, status: Int) -> Bool {
    guard status == 200, let reply = try? JSONDecoder().decode(LyricaHealth.self, from: data) else { return false }
    return reply.status == "healthy" || reply.service == "Lyrica"
}

private struct LyricaHealth: Decodable {
    var status: String?
    var service: String?

    private enum CodingKeys: String, CodingKey { case status, service }

    init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        status = try? box.decodeIfPresent(String.self, forKey: .status)
        service = try? box.decodeIfPresent(String.self, forKey: .service)
    }
}

// MARK: Which songs are asked about

/// The artist and title to ask about, or nil when there is nothing worth asking: a name is
/// missing, or the artist is the one given to a file with no tags. A file with no tags is never
/// asked about. A file with an artist tag but no title tag is: its title is its file name.
public func lyricsQuery(for track: Track) -> (artist: String, title: String)? {
    let artist = track.artist.trimmingCharacters(in: .whitespacesAndNewlines)
    let title = track.title.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !artist.isEmpty, !title.isEmpty, artist.lowercased() != "unknown artist" else { return nil }
    return (artist, title)
}

/// Whether a track can have lyrics. A radio station, a podcast episode, an audiobook and the
/// demo collection have none, so nothing is asked for them.
public func lyricsCanBeAsked(for track: Track, isEpisode: Bool) -> Bool {
    guard track.collection == .owned, !track.id.isRadio, !track.isAudiobook, !isEpisode else { return false }
    return lyricsQuery(for: track) != nil
}

// MARK: Reading the answer

/// Reads what the server answered for one song. Lines with times win over plain lyrics. An error
/// that says there are no lyrics is `notFound`, whatever the HTTP status: the server's code
/// answers it with 200 and its documentation says 404. Any other error, and an answer that is not
/// the server's JSON, is `failed`.
public func parseLyricaReply(_ data: Data) -> LyricsAnswer {
    guard let reply = try? JSONDecoder().decode(LyricaEnvelope.self, from: data) else { return .failed }
    switch reply.status {
    case "success":
        guard let found = reply.data else { return .failed }
        if !found.timed.isEmpty { return .found(Lyrics(lines: found.timed)) }
        let plain = plainLyricLines(found.lyrics ?? "")
        return plain.isEmpty ? .notFound : .found(Lyrics(lines: plain.map { LyricLine(text: $0) }))
    case "error":
        let message = (reply.message ?? "").lowercased()
        return message.contains("no lyrics") ? .notFound : .failed
    default:
        return .failed
    }
}

/// `{"status": …, "data": {…}}` or `{"status": "error", "error": {"message": …}}`. A field of
/// the wrong type is read as missing.
private struct LyricaEnvelope: Decodable {
    var status: String?
    var data: LyricaData?
    var message: String?

    private enum CodingKeys: String, CodingKey { case status, data, error }
    private enum ErrorKeys: String, CodingKey { case message }

    init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        status = try? box.decodeIfPresent(String.self, forKey: .status)
        data = try? box.decodeIfPresent(LyricaData.self, forKey: .data)
        if let error = try? box.nestedContainer(keyedBy: ErrorKeys.self, forKey: .error) {
            message = try? error.decodeIfPresent(String.self, forKey: .message)
        }
    }
}

/// The song's `data`: plain `lyrics`, and `timed_lyrics` items with `text` and `start_time` in
/// milliseconds. Items with no words or no start are left out, and the rest are put in the order
/// they are sung.
private struct LyricaData: Decodable {
    var lyrics: String?
    var timed: [LyricLine] = []

    private enum CodingKeys: String, CodingKey {
        case lyrics
        case timed = "timed_lyrics"
    }

    init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        lyrics = try? box.decodeIfPresent(String.self, forKey: .lyrics)
        guard var list = try? box.nestedUnkeyedContainer(forKey: .timed) else { return }
        var items: [(line: LyricLine, order: Int)] = []
        while !list.isAtEnd {
            if (try? list.decodeNil()) == true { continue }
            // An item never fails, so the list always moves on.
            guard let item = try? list.decode(LyricaTimedItem.self) else { break }
            guard let text = item.text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty,
                  let start = item.start, start.isFinite, start < Double(Int32.max) else { continue }
            items.append((LyricLine(text: text, start: Int(max(0, start))), items.count))
        }
        timed = items.sorted { ($0.line.start ?? 0, $0.order) < ($1.line.start ?? 0, $1.order) }.map(\.line)
    }
}

private struct LyricaTimedItem: Decodable {
    var text: String?
    var start: Double?

    private enum CodingKeys: String, CodingKey {
        case text
        case start = "start_time"
    }

    init(from decoder: Decoder) {
        let box = try? decoder.container(keyedBy: CodingKeys.self)
        text = try? box?.decodeIfPresent(String.self, forKey: .text)
        start = try? box?.decodeIfPresent(Double.self, forKey: .start)
    }
}

/// Plain lyrics as lines: spaces trimmed, one empty line kept between verses, none at either
/// end. LRC time tags at the start of a line, "[01:02.34]", are taken off, for a server that sent
/// timed lyrics as text.
public func plainLyricLines(_ text: String) -> [String] {
    let unified = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
    var lines: [String] = []
    for raw in unified.components(separatedBy: "\n") {
        if isHeaderTag(raw) { continue }
        let line = withoutTimeTags(raw).trimmingCharacters(in: .whitespacesAndNewlines)
        if !line.isEmpty {
            lines.append(line)
        } else if let last = lines.last, !last.isEmpty {
            lines.append("")
        }
    }
    while lines.last == "" { lines.removeLast() }
    return lines
}

/// The line without the LRC time tags it starts with.
private func withoutTimeTags(_ line: String) -> String {
    var rest = Substring(line).drop { $0.isWhitespace }
    while rest.first == "[", let close = rest.firstIndex(of: "]"), isTimeTag(rest[rest.index(after: rest.startIndex)..<close]) {
        rest = rest[rest.index(after: close)...].drop { $0.isWhitespace }
    }
    return String(rest)
}

/// A line that says something about the lyrics and is not sung: "[ar:Queen]", "[offset:+500]".
private func isHeaderTag(_ line: String) -> Bool {
    let text = line.trimmingCharacters(in: .whitespacesAndNewlines)
    guard text.hasPrefix("["), text.hasSuffix("]"), let colon = text.firstIndex(of: ":") else { return false }
    let name = text[text.index(after: text.startIndex)..<colon].lowercased()
    return ["ar", "ti", "al", "au", "by", "re", "ve", "la", "offset", "length", "tool"].contains(name)
}

/// "mm:ss", "mm:ss.xx" or "mm:ss:xx", in ASCII digits.
private func isTimeTag(_ inner: Substring) -> Bool {
    let parts = inner.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
    guard parts.count == 2, isDigits(parts[0]) else { return false }
    let seconds = parts[1].split(maxSplits: 1, omittingEmptySubsequences: false) { $0 == "." || $0 == ":" }
    return seconds.allSatisfy(isDigits)
}

private func isDigits(_ text: Substring) -> Bool {
    !text.isEmpty && text.unicodeScalars.allSatisfy { $0.value >= 48 && $0.value <= 57 }
}

// MARK: Following the song

/// The line being sung at a moment of the song: the last line that has started by then. Nil
/// before the first line, and for lyrics with no times.
public func currentLyricLine(_ lyrics: Lyrics, atMillis millis: Int) -> Int? {
    guard lyrics.isTimed else { return nil }
    var low = 0
    var high = lyrics.lines.count
    // The first line that starts later than now.
    while low < high {
        let middle = (low + high) / 2
        if (lyrics.lines[middle].start ?? 0) <= millis { low = middle + 1 } else { high = middle }
    }
    return low == 0 ? nil : low - 1
}

// MARK: Keeping answers

/// One answer kept in the app's caches, for one track. `lyrics` is nil when the server had none.
/// The artist and title it was asked with are kept too, so a song whose tags change is asked again.
public struct LyricsCacheEntry: Equatable, Codable, Sendable {
    public var track: String
    public var artist: String
    public var title: String
    /// When it was kept, in milliseconds since 1970.
    public var savedAt: Int64
    public var lyrics: Lyrics?

    public init(track: String, artist: String, title: String, savedAt: Int64, lyrics: Lyrics?) {
        self.track = track
        self.artist = artist
        self.title = title
        self.savedAt = savedAt
        self.lyrics = lyrics
    }
}

/// How long the server's "none" is believed: a day.
public let lyricsNotFoundMillis: Int64 = 86_400_000

/// Whether a kept answer still stands for a track. Lyrics stand until the caches are cleared or
/// Lyrics is turned off. A "none" stands for a day.
public func lyricsCacheEntryIsFresh(_ entry: LyricsCacheEntry, for track: Track, nowMillis: Int64) -> Bool {
    guard entry.track == track.id.rawValue, let query = lyricsQuery(for: track),
          entry.artist == query.artist, entry.title == query.title else { return false }
    if entry.lyrics != nil { return true }
    let age = nowMillis - entry.savedAt
    return age >= 0 && age < lyricsNotFoundMillis
}

/// The file a track's answer is kept in: the `stableName` of its id, so any id makes a short, safe
/// file name. The entry names its track, so two ids that met in one name would not be mixed up.
public func lyricsCacheFileName(for id: TrackID) -> String {
    let hex = stableName(id.rawValue)
    return String(repeating: "0", count: max(0, 16 - hex.count)) + hex + ".json"
}
