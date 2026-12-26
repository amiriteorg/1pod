import Foundation

/// The order a list plays in, when a song of it is chosen, and where in that order the song is.
///
/// With shuffle off it is the list as shown, so next and previous walk it as it reads. With songs
/// shuffled the chosen song comes first and the rest follow in any order. With albums shuffled the
/// chosen song's album comes first, from that song, and the other albums follow in any order, each
/// one's songs in order. The songs of the chosen album before the chosen one go last. Places in the
/// list are used, not ids, so a song listed twice is played twice.
public func playOrder<G: RandomNumberGenerator>(_ list: [Track], from index: Int, shuffle: ShuffleMode, using rng: inout G) -> (tracks: [Track], index: Int) {
    guard list.indices.contains(index) else { return (list, max(0, min(index, list.count - 1))) }
    switch shuffle {
    case .off:
        return (list, index)
    case .songs:
        var rest = Array(list.indices.filter { $0 != index })
        rest.shuffle(using: &rng)
        return ([list[index]] + rest.map { list[$0] }, 0)
    case .albums:
        var groups: [[Int]] = []
        var groupOf: [AlbumKey: Int] = [:]
        for position in list.indices {
            let key = AlbumKey(artist: list[position].groupingArtist, title: list[position].album)
            if let group = groupOf[key] {
                groups[group].append(position)
            } else {
                groupOf[key] = groups.count
                groups.append([position])
            }
        }
        let chosen = groupOf[AlbumKey(artist: list[index].groupingArtist, title: list[index].album)] ?? 0
        let own = groups[chosen]
        let split = own.firstIndex(of: index) ?? 0
        var others = groups.indices.filter { $0 != chosen }.map { groups[$0] }
        others.shuffle(using: &rng)
        let order = Array(own[split...]) + others.flatMap { $0 } + Array(own[..<split])
        return (order.map { list[$0] }, 0)
    }
}

public func playOrder(_ list: [Track], from index: Int, shuffle: ShuffleMode) -> (tracks: [Track], index: Int) {
    var rng = SystemRandomNumberGenerator()
    return playOrder(list, from: index, shuffle: shuffle, using: &rng)
}

/// The list being played, as it is kept for the next start. iOS closes apps that are not in use, and
/// without this the song came back alone: next went on through the whole library.
public struct SavedQueue: Codable, Equatable, Sendable {
    /// In the order they play.
    public var tracks: [TrackID]
    /// The same songs in the order they were shown, so switching Shuffle off still puts them back.
    public var source: [TrackID]?
    /// Where in the list it was. A song listed twice needs it.
    public var index: Int?

    public init(tracks: [TrackID], source: [TrackID]? = nil, index: Int? = nil) {
        self.tracks = tracks
        self.source = source
        self.index = index
    }

    /// The list again, as far as its songs are still here. Nothing when the song that comes back is
    /// not in it: then it is not the list that song was playing from.
    public func restored(playing current: TrackID, from library: [TrackID: Track]) -> (tracks: [Track], index: Int, source: [Track]?)? {
        let kept = tracks.indices.filter { library[tracks[$0]] != nil }
        let place = index.flatMap { index in kept.firstIndex { $0 == index && tracks[$0] == current } }
            ?? kept.firstIndex { tracks[$0] == current }
        guard let place else { return nil }
        return (kept.compactMap { library[tracks[$0]] }, place, source.map { $0.compactMap { library[$0] } })
    }
}
