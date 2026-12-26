import XCTest
@testable import OnePodCore

/// The same numbers every run, so a shuffled order can be checked.
private struct SeededNumbers: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

final class QueueTests: XCTestCase {
    private func url(_ track: Track) -> URL? { URL(fileURLWithPath: "/tmp/\(track.id.rawValue).mp3") }

    func testShuffleAndRepeatAreKeptAndOldSettingsStillOpen() throws {
        let old = try JSONDecoder().decode(PlayerSettings.self, from: Data("{}".utf8))
        XCTAssertEqual(old.shuffle, .off)
        XCTAssertEqual(old.repeatMode, .off)
        let chosen = PlayerSettings(shuffle: .albums, repeatMode: .one)
        let saved = try JSONEncoder().encode(chosen)
        XCTAssertTrue(String(decoding: saved, as: UTF8.self).contains("\"repeat\":\"one\""))
        XCTAssertEqual(try JSONDecoder().decode(PlayerSettings.self, from: saved), chosen)
    }

    func testAListPlaysInItsOrderOrShuffledFromTheChosenSong() {
        let list = (1...6).map { sampleTrack(id: "t\($0)", title: "T\($0)", album: $0 <= 3 ? "One" : "Two", number: $0) }
        var rng = SeededNumbers(state: 7)

        let plain = playOrder(list, from: 2, shuffle: .off, using: &rng)
        XCTAssertEqual(plain.tracks.map(\.id.rawValue), list.map(\.id.rawValue))
        XCTAssertEqual(plain.index, 2)

        let songs = playOrder(list, from: 4, shuffle: .songs, using: &rng)
        XCTAssertEqual(songs.index, 0)
        XCTAssertEqual(songs.tracks.first?.id.rawValue, "t5", "the chosen song plays first")
        XCTAssertEqual(Set(songs.tracks.map(\.id.rawValue)), Set(list.map(\.id.rawValue)), "every song once")
        XCTAssertEqual(songs.tracks.count, list.count)
        XCTAssertNotEqual(songs.tracks.map(\.id.rawValue), ["t5", "t1", "t2", "t3", "t4", "t6"], "the rest is shuffled")

        let albums = (1...4).flatMap { album in
            (1...3).map { sampleTrack(id: "a\(album)-\($0)", title: "S\($0)", album: "Album \(album)", number: $0) }
        }
        let byAlbum = playOrder(albums, from: 4, shuffle: .albums, using: &rng)
        let ids = byAlbum.tracks.map(\.id.rawValue)
        XCTAssertEqual(Array(ids.prefix(2)), ["a2-2", "a2-3"], "the chosen album plays from the chosen song")
        XCTAssertEqual(ids.last, "a2-1", "and its songs before that one come last")
        XCTAssertEqual(ids.count, 12)
        // Each other album plays whole and in order.
        for album in [1, 3, 4] {
            let start = ids.firstIndex(of: "a\(album)-1")!
            XCTAssertEqual(Array(ids[start..<start + 3]), ["a\(album)-1", "a\(album)-2", "a\(album)-3"])
        }

        XCTAssertEqual(playOrder([], from: 0, shuffle: .songs, using: &rng).tracks, [])
    }

    func testAListStopsGoesRoundOrRepeatsTheSongAtItsEnd() throws {
        let list = ["a", "b", "c"].map { sampleTrack(id: $0, title: $0.uppercased()) }
        let engine = ManualEngine()
        let player = PlaybackController(engine: engine)

        try player.play(list[2], url: url(list[2])!, collection: .owned, at: 2)
        try player.advanceAfterEnd(tracks: list, url: url, repeatMode: .off)
        XCTAssertEqual(player.track?.id.rawValue, "c")
        XCTAssertFalse(engine.isPlaying, "with repeat off the list stops at its end")

        try player.play(list[2], url: url(list[2])!, collection: .owned, at: 2)
        try player.advanceAfterEnd(tracks: list, url: url, repeatMode: .all)
        XCTAssertEqual(player.track?.id.rawValue, "a", "repeat all goes round to the start")
        XCTAssertEqual(player.listIndex, 0)
        XCTAssertTrue(engine.isPlaying)

        engine.position = 29
        try player.advanceAfterEnd(tracks: list, url: url, repeatMode: .one)
        XCTAssertEqual(player.track?.id.rawValue, "a", "repeat one plays the same song again")
        XCTAssertEqual(engine.position, 0)
        XCTAssertTrue(engine.isPlaying)
    }

    func testASongListedTwiceIsPlayedTwiceAndTheListGoesOn() throws {
        // A B A C: after the second A comes C. Finding the song by its id went back to the first A.
        let a = sampleTrack(id: "a", title: "A"), b = sampleTrack(id: "b", title: "B"), c = sampleTrack(id: "c", title: "C")
        let list = [a, b, a, c]
        let engine = ManualEngine()
        let player = PlaybackController(engine: engine)
        try player.play(a, url: url(a)!, collection: .owned, at: 0)
        var heard = ["a"]
        for _ in 0..<3 {
            try player.advanceAfterEnd(tracks: list, url: url)
            heard.append(player.track!.id.rawValue)
        }
        XCTAssertEqual(heard, ["a", "b", "a", "c"])
        XCTAssertEqual(player.listIndex, 3)

        try player.skip(delta: -1, tracks: list, url: url)
        XCTAssertEqual(player.listIndex, 2, "previous goes back to the second A, not the first")
        try player.skip(delta: 1, tracks: list, url: url)
        XCTAssertEqual(player.track?.id.rawValue, "c")
    }

    func testAPageListsTheSongsItPlaysThrough() {
        let first = sampleTrack(id: "1", title: "First", album: "Low Tide", artist: "Mira", number: 2)
        let opener = sampleTrack(id: "2", title: "Opener", album: "Low Tide", artist: "Mira", number: 1)
        let other = sampleTrack(id: "3", title: "Else", album: "High Tide", artist: "Mira", number: 1, folder: "High")
        let tracks = [first, other, opener]
        let album = groupAlbums(tracks).first { $0.title == "Low Tide" }!
        XCTAssertEqual(listedTracks(on: .album(album.key, index: 0), tracks: tracks).map(\.title), ["Opener", "First"], "in the album's own order")
        XCTAssertEqual(listedTracks(on: .artistSongs("Mira", index: 0), tracks: tracks).count, 3)
        XCTAssertEqual(listedTracks(on: .artist("Mira", index: 0), tracks: tracks), [], "an artist with albums lists albums")
        XCTAssertEqual(listedTracks(on: .folder("High", index: 0), tracks: tracks).map(\.title), ["Else"])
        XCTAssertEqual(listedTracks(on: .home(index: 0), tracks: tracks), [])
    }

    func testShuffleAndRepeatAreSetInSettingsAndSongsCanBeShuffled() {
        let tracks = [sampleTrack(id: "a"), sampleTrack(id: "b")]
        var state = NavigationState(surface: .player, page: .settings(index: 0), collection: .owned, selectedTrackID: tracks[0].id)
        let rows = menuRows(page: .settings(index: 0), tracks: tracks, collection: .owned, settings: state.settings)
        XCTAssertEqual(rows.prefix(2).map(\.title), ["Shuffle", "Repeat"])
        XCTAssertEqual(rows.prefix(2).map(\.hint), ["Off", "Off"])
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.settings.shuffle, .songs)
        state = reduce(state, .select, tracks: tracks).state
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.settings.shuffle, .off, "Off, Songs, Albums, then Off again")
        state.page = .settings(index: 1)
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.settings.repeatMode, .one)

        let music = menuRows(page: .music(index: 0), tracks: tracks, collection: .owned, settings: state.settings)
        XCTAssertEqual(music.last?.title, "Shuffle Songs")
        var onMusic = state
        onMusic.page = .music(index: music.count - 1)
        let step = reduce(onMusic, .select, tracks: tracks)
        XCTAssertEqual(step.effect.transport, .shuffleAll)
        XCTAssertEqual(step.state.page, .nowPlaying(seekMode: false))
        XCTAssertNil(reduce(onMusic, .select, tracks: []).effect.transport, "nothing to shuffle, nothing plays")
    }

    func testWhatIsMadeReadyIsWhatPlaysNext() throws {
        var list = (1...5).map { sampleTrack(id: "t\($0)", title: "T\($0)", number: $0) }
        list[2].available = false
        list.append(list[0])
        // The file of the fourth cannot be found.
        let files: (Track) -> URL? = { $0.id.rawValue == "t4" ? nil : self.url($0) }
        for mode in [RepeatMode.off, .all, .one] {
            for start in [0, 1, 4, 5] {
                let engine = ManualEngine()
                let player = PlaybackController(engine: engine)
                try player.play(list[start], url: XCTUnwrap(url(list[start])), collection: .owned, at: start)
                let ready = player.following(tracks: list, url: files, repeatMode: mode)
                try player.advanceAfterEnd(tracks: list, url: files, repeatMode: mode)
                if let ready {
                    XCTAssertEqual(engine.loadedURL, ready, "\(mode) from \(start)")
                    XCTAssertTrue(engine.isPlaying)
                } else {
                    XCTAssertEqual(engine.loadedURL, url(list[start]), "nothing else was to follow, \(mode) from \(start)")
                }
            }
        }
        // From the first: the second. From the second, past two that cannot play: the fifth.
        let player = PlaybackController(engine: ManualEngine())
        XCTAssertNil(player.following(tracks: list, url: files), "nothing plays")
        try player.play(list[1], url: XCTUnwrap(url(list[1])), collection: .owned, at: 1)
        XCTAssertEqual(player.following(tracks: list, url: files), url(list[4]))
        XCTAssertNil(player.following(tracks: list, url: files, repeatMode: .one))
        XCTAssertNil(player.following(tracks: [list[1]], url: files, repeatMode: .all), "one song going round")
        XCTAssertNil(player.following(tracks: [], url: files, repeatMode: .all))
    }

    func testTheListComesBackAfterTheAppWasClosed() throws {
        let songs = (1...5).map { sampleTrack(id: "t\($0)", title: "T\($0)", album: "One", number: $0) }
        let library = Dictionary(uniqueKeysWithValues: songs.map { ($0.id, $0) })
        let ids = songs.map(\.id)
        // Shuffled, and saved to a file and back.
        let playing = SavedQueue(tracks: [ids[3], ids[0], ids[4]], source: [ids[0], ids[3], ids[4]], index: 1)
        let saved = try JSONDecoder().decode(SavedQueue.self, from: JSONEncoder().encode(playing))
        let back = try XCTUnwrap(saved.restored(playing: ids[0], from: library))
        XCTAssertEqual(back.tracks.map(\.id), [ids[3], ids[0], ids[4]])
        XCTAssertEqual(back.index, 1)
        XCTAssertEqual(back.source?.map(\.id), [ids[0], ids[3], ids[4]])

        // A song that is gone is left out, and the place moves with the one playing.
        var fewer = library
        fewer[ids[3]] = nil
        let left = try XCTUnwrap(saved.restored(playing: ids[0], from: fewer))
        XCTAssertEqual(left.tracks.map(\.id), [ids[0], ids[4]])
        XCTAssertEqual(left.index, 0)
        XCTAssertEqual(left.source?.map(\.id), [ids[0], ids[4]])

        // The place was saved before the last skips: the song says where it is.
        XCTAssertEqual(saved.restored(playing: ids[4], from: library)?.index, 2)
        // Something else was playing, or the song itself is gone.
        XCTAssertNil(saved.restored(playing: ids[1], from: library))
        XCTAssertNil(saved.restored(playing: ids[3], from: fewer))
    }

    func testASongListedTwiceComesBackAtItsPlace() throws {
        let songs = (1...3).map { sampleTrack(id: "t\($0)", title: "T\($0)", album: "One", number: $0) }
        let library = Dictionary(uniqueKeysWithValues: songs.map { ($0.id, $0) })
        let ids = songs.map(\.id)
        let saved = SavedQueue(tracks: [ids[0], ids[1], ids[0], ids[2]], index: 2)
        XCTAssertEqual(saved.restored(playing: ids[0], from: library)?.index, 2)
        var fewer = library
        fewer[ids[1]] = nil
        XCTAssertEqual(saved.restored(playing: ids[0], from: fewer)?.index, 1)
        XCTAssertNil(saved.restored(playing: ids[0], from: library)?.source)
    }
}
