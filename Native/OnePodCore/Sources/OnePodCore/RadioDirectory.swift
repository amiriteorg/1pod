import Foundation

// Internet radio from Radio Browser, an open directory anyone can add a station to. A search
// sends what was typed and nothing else. This file builds addresses, reads replies and keeps the
// listener's own stations; the app's `RadioDirectory.swift` sends the requests.

/// What the Radio pages list.
public enum RadioList: Equatable, Hashable, Codable, Sendable {
    case popular
    /// The stations of one country, by its two letters.
    case country(String)
    case genre(String)

    public var title: String {
        switch self {
        case .popular: return "Popular"
        case .country(let code): return Locale(identifier: "en_US").localizedString(forRegionCode: code) ?? code
        case .genre(let name): return name
        }
    }

    /// Kinds of station to pick with the wheel, so nothing has to be typed.
    public static let genres = ["Ambient", "Blues", "Classical", "Country", "Dance", "Electronic", "Folk", "Hip Hop", "Indie", "Jazz", "Latin", "Lounge", "Metal", "News", "Oldies", "Pop", "Reggae", "Rock", "Soul", "Sports", "Talk", "World"]
}

private let radioDirectory = URL(string: "https://all.api.radio-browser.info/json")!

/// Only stations that answered when last checked, over HTTPS, the most listened to first.
private func radioAddress(_ items: [(String, String)], limit: Int) -> URL? {
    serverAddress(radioDirectory, "stations/search", items + [
        ("is_https", "true"), ("hidebroken", "true"), ("order", "clickcount"), ("reverse", "true"), ("limit", String(limit)),
    ])
}

public func radioListURL(_ list: RadioList, limit: Int = 60) -> URL? {
    switch list {
    case .popular: return radioAddress([], limit: limit)
    case .country(let code): return radioAddress([("countrycode", code.uppercased())], limit: limit)
    case .genre(let name): return radioAddress([("tag", name.lowercased())], limit: limit)
    }
}

/// A search looks at the stations' names, and then at the kinds they say they are.
public func radioSearchURLs(term: String, limit: Int = 40) -> [URL] {
    let words = term.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !words.isEmpty else { return [] }
    return [[("name", words)], [("tag", words.lowercased())]].compactMap { radioAddress($0, limit: limit) }
}

/// Nil when the answer cannot be read. A station listed twice, or without an HTTPS address, is left out.
public func parseRadioStations(_ data: Data) -> [ServerStation]? {
    struct Entry: Decodable {
        var stationuuid: String?
        var name: String?
        var url: String?
        var url_resolved: String?
        var countrycode: String?
        var bitrate: Int?
    }
    guard let entries = try? JSONDecoder().decode([Entry].self, from: data) else { return nil }
    var seen: Set<String> = []
    return entries.compactMap { entry in
        let address = [entry.url_resolved, entry.url].compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.first { $0.lowercased().hasPrefix("https://") }
        guard let address, URL(string: address)?.host?.isEmpty == false, let id = entry.stationuuid, !id.isEmpty else { return nil }
        let name = (entry.name ?? "").split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !name.isEmpty, seen.insert(name.lowercased()).inserted else { return nil }
        return ServerStation(id: id, name: name, address: address, country: (entry.countrycode ?? "").uppercased())
    }
}

/// The stations the listener saved, by name. Kept on the phone.
public struct SavedStations: Codable, Equatable, Sendable {
    public private(set) var stations: [ServerStation]

    public init(stations: [ServerStation] = []) { self.stations = stations }

    public func holds(_ station: ServerStation) -> Bool { stations.contains { $0.id == station.id || $0.address == station.address } }

    public mutating func save(_ station: ServerStation) {
        guard !holds(station) else { return }
        // A cover is on the server the station came from, not on every one.
        stations.append(ServerStation(id: station.id, name: station.name, address: station.address, country: station.country))
        stations.sort { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    public mutating func remove(_ station: ServerStation) {
        stations.removeAll { $0.id == station.id || $0.address == station.address }
    }
}
