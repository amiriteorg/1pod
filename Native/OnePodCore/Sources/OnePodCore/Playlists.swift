import Foundation

/// A playlist the listener made. Its songs are kept by id, in the listener's order, and a song can
/// be in it more than once.
public struct UserPlaylist: Codable, Equatable, Sendable, Identifiable {
    public var id: String
    public var name: String
    public var items: [String]

    public init(id: String, name: String, items: [String] = []) {
        self.id = id
        self.name = name
        self.items = items
    }

    public var trackIDs: [TrackID] { items.compactMap { TrackID(rawValue: $0) } }
}

/// The listener's own playlists and On-The-Go, the one that is made on the way by holding the
/// center on songs. Kept as a file of its own on the phone.
public struct UserPlaylists: Codable, Equatable, Sendable {
    public var onTheGo: [String]
    public var lists: [UserPlaylist]

    public init(onTheGo: [String] = [], lists: [UserPlaylist] = []) {
        self.onTheGo = onTheGo
        self.lists = lists
    }

    private enum CodingKeys: String, CodingKey { case onTheGo, lists }

    public init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        onTheGo = try box.decodeIfPresent([String].self, forKey: .onTheGo) ?? []
        lists = try box.decodeIfPresent([UserPlaylist].self, forKey: .lists) ?? []
    }

    /// The playlists, A to Z.
    public var sorted: [UserPlaylist] { sortedByName(lists) { $0.name } }

    public var onTheGoIDs: [TrackID] { onTheGo.compactMap { TrackID(rawValue: $0) } }

    public func list(_ id: String) -> UserPlaylist? { lists.first { $0.id == id } }

    public mutating func addToOnTheGo(_ ids: [TrackID]) {
        onTheGo += ids.map(\.rawValue)
    }

    /// A new, empty playlist called "Playlist" and the first number no other one has.
    @discardableResult
    public mutating func create(id: String = UUID().uuidString, named name: String? = nil) -> UserPlaylist {
        let playlist = UserPlaylist(id: id, name: name ?? freeName("Playlist"))
        lists.append(playlist)
        return playlist
    }

    public mutating func add(_ ids: [TrackID], to playlist: String) {
        guard let at = lists.firstIndex(where: { $0.id == playlist }) else { return }
        lists[at].items += ids.map(\.rawValue)
    }

    /// Takes out the song at a place in a playlist, or in On-The-Go when `playlist` is nil.
    public mutating func remove(at place: Int, from playlist: String?) {
        guard let playlist else {
            if onTheGo.indices.contains(place) { onTheGo.remove(at: place) }
            return
        }
        guard let at = lists.firstIndex(where: { $0.id == playlist }), lists[at].items.indices.contains(place) else { return }
        lists[at].items.remove(at: place)
    }

    public mutating func rename(_ playlist: String, to name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let at = lists.firstIndex(where: { $0.id == playlist }) else { return }
        lists[at].name = String(trimmed.prefix(80))
    }

    public mutating func delete(_ playlist: String) {
        lists.removeAll { $0.id == playlist }
    }

    /// Keeps On-The-Go as a playlist of its own, "On-The-Go 1", "On-The-Go 2" and on, and empties it.
    @discardableResult
    public mutating func saveOnTheGo(id: String = UUID().uuidString) -> UserPlaylist? {
        guard !onTheGo.isEmpty else { return nil }
        let playlist = UserPlaylist(id: id, name: freeName("On-The-Go"), items: onTheGo)
        lists.append(playlist)
        onTheGo = []
        return playlist
    }

    /// Songs that are gone from the phone are taken out of every playlist.
    public mutating func forget(_ ids: Set<TrackID>) {
        let gone = Set(ids.map(\.rawValue))
        onTheGo.removeAll { gone.contains($0) }
        for at in lists.indices { lists[at].items.removeAll { gone.contains($0) } }
    }

    /// Puts one copy of a song in the place of another, for when the other is deleted.
    public mutating func replace(_ copies: [TrackID: TrackID]) {
        let names = Dictionary(copies.map { ($0.key.rawValue, $0.value.rawValue) }, uniquingKeysWith: { first, _ in first })
        onTheGo = onTheGo.map { names[$0] ?? $0 }
        for at in lists.indices { lists[at].items = lists[at].items.map { names[$0] ?? $0 } }
    }

    private func freeName(_ stem: String) -> String {
        let taken = Set(lists.map(\.name))
        var number = 1
        while taken.contains("\(stem) \(number)") { number += 1 }
        return "\(stem) \(number)"
    }
}
