import Foundation

/// Songs that go with one song, the song itself first: a mix made on the spot from what the
/// library knows by itself. Nothing is sent anywhere.
///
/// Songs of the same genre go best, then those that share its mood, then the artist's own; stars
/// and plays count a little. Songs heard lately are held back, no artist takes over, and one
/// artist does not play twice in a row where that can be avoided. `turn` gives another mix each time.
/// Empty when too few songs go with it to make one.
public func similarSongs(to seed: Track, in tracks: [Track], history: PlayHistory, day: Int, turn: Int = 0, limit: Int = 25) -> [Track] {
    let words = Set(genreWords(seed.genre))
    let mood = Set(moods(ofGenre: seed.genre))
    let artist = seed.groupingArtist.lowercased()
    let artistGenres = Set(tracks.filter { $0.groupingArtist.lowercased() == artist }.map { genreWords($0.genre) }.filter { !$0.isEmpty })
    var scored: [(score: Double, track: Track)] = []
    for track in tracks where track.available && track.id != seed.id && !track.isAudiobook {
        let its = genreWords(track.genre)
        var score = 0.0
        if !words.isEmpty, Set(its) == words {
            score = 6
        } else if !words.isEmpty, !words.isDisjoint(with: its) {
            score = 4
        } else if words.isEmpty, !its.isEmpty, artistGenres.contains(its) {
            score = 4
        } else if !mood.isEmpty, !mood.isDisjoint(with: moods(ofGenre: track.genre)) {
            score = 2
        }
        if track.groupingArtist.lowercased() == artist { score = max(score, 3) + 1 }
        guard score > 0 else { continue }
        let record = history[track.id.rawValue] ?? PlayRecord()
        score += Double(record.rating) * 0.4 + min(2, log2(1 + Double(max(0, record.plays))) * 0.4)
        // One or two stars were given to be heard less.
        if record.rating == 1 || record.rating == 2 { score *= 0.4 }
        scored.append((score, track))
    }
    guard scored.count >= 4 else { return [] }
    // The best three for each one wanted, then a draw among them, so the mix is not always the same.
    let pool = scored.enumerated().sorted { $0.element.score != $1.element.score ? $0.element.score > $1.element.score : $0.offset < $1.offset }
        .prefix(limit * 3).map(\.element.track)
    let salt = seed.id.rawValue.utf8.reduce(UInt64(0xCBF2_9CE4_8422_2325)) { ($0 ^ UInt64($1)) &* 0x0000_0100_0000_01B3 } &+ UInt64(truncatingIfNeeded: turn) &* 0x9E37_79B9
    var each: [String: Int] = [artist: 1]
    var drawn: [Track] = []
    var spare: [Track] = []
    for track in weightedDraw(pool, history: history, day: day, salt: salt, limit: pool.count) {
        let by = track.groupingArtist.lowercased()
        if each[by, default: 0] < 4 {
            each[by, default: 0] += 1
            drawn.append(track)
        } else {
            spare.append(track)
        }
    }
    // A library of few artists still fills the mix.
    var left = Array((drawn + spare).prefix(max(0, limit - 1)))
    var mix = [seed]
    while !left.isEmpty {
        let last = mix.last?.groupingArtist.lowercased()
        mix.append(left.remove(at: left.firstIndex { $0.groupingArtist.lowercased() != last } ?? 0))
    }
    return mix
}
