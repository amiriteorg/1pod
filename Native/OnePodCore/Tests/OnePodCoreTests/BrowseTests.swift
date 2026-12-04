import XCTest
@testable import OnePodCore

final class BrowseTests: XCTestCase {
    // MARK: Genre and compilation in tags

    func testGenresAreReadTheWayTaggersWriteThem() {
        XCTAssertEqual(cleanGenre("Rock"), "Rock")
        XCTAssertEqual(cleanGenre("(17)"), "Rock")
        XCTAssertEqual(cleanGenre("17"), "Rock")
        XCTAssertEqual(cleanGenre("(17)Classic"), "Classic", "the name after the number is the one meant")
        XCTAssertEqual(cleanGenre("(13)(17)"), "Pop")
        XCTAssertEqual(cleanGenre("Indie\0Folk"), "Indie", "several genres: the first")
        XCTAssertEqual(cleanGenre(" Jazz ; Soul"), "Jazz")
        XCTAssertEqual(cleanGenre("RX"), "Remix")
        XCTAssertEqual(cleanGenre("(CR)"), "Cover")
        XCTAssertEqual(cleanGenre("R&B/Soul"), "R&B/Soul", "a slash is part of a genre's name")
        XCTAssertNil(cleanGenre("  "))
        XCTAssertNil(cleanGenre("(255)"), "a number past the list is no genre")
    }

    private func frame(_ id: String, _ text: String) -> Data {
        var body = Data([3]) + Data(text.utf8)
        body.append(0)
        var out = Data(id.utf8)
        let size = UInt32(body.count)
        out += Data([UInt8(size >> 24), UInt8((size >> 16) & 0xFF), UInt8((size >> 8) & 0xFF), UInt8(size & 0xFF), 0, 0])
        return out + body
    }

    private func id3(_ frames: Data, version: UInt8 = 3) -> Data {
        let size = frames.count
        let synchsafe = [UInt8((size >> 21) & 0x7F), UInt8((size >> 14) & 0x7F), UInt8((size >> 7) & 0x7F), UInt8(size & 0x7F)]
        return Data("ID3".utf8) + Data([version, 0, 0]) + Data(synchsafe) + frames
    }

    func testGenreAndCompilationComeFromID3VorbisAndTheOldTag() {
        let tagged = readTags(prefix: id3(frame("TIT2", "Song") + frame("TCON", "(17)") + frame("TCMP", "1")))
        XCTAssertEqual(tagged.genre, "Rock")
        XCTAssertEqual(tagged.compilation, true)

        let plain = readTags(prefix: id3(frame("TIT2", "Song") + frame("TCON", "Trip-Hop")))
        XCTAssertEqual(plain.genre, "Trip-Hop")
        XCTAssertNil(plain.compilation)

        // ID3v1 at the end of a file: the genre is its last byte.
        var old = Data(count: 4096)
        var tail = Data("TAG".utf8) + Data("Old Song".utf8) + Data(count: 22)
        tail += Data(count: 30) + Data(count: 30) + Data(count: 4) + Data(count: 30)
        tail.append(13)
        XCTAssertEqual(tail.count, 128)
        old += tail
        XCTAssertEqual(readTags(prefix: old).genre, "Pop")

        // FLAC with a Vorbis comment.
        func le32(_ value: Int) -> Data { Data([UInt8(value & 0xFF), UInt8((value >> 8) & 0xFF), UInt8((value >> 16) & 0xFF), UInt8((value >> 24) & 0xFF)]) }
        let comments = ["TITLE=Flac Song", "GENRE=Jazz", "COMPILATION=1"]
        var vorbis = le32(6) + Data("vendor".utf8) + le32(comments.count)
        for comment in comments { vorbis += le32(comment.utf8.count) + Data(comment.utf8) }
        var flac = Data("fLaC".utf8)
        flac += Data([0, 0, 0, 34]) + Data(count: 34)
        flac += Data([0x84, UInt8((vorbis.count >> 16) & 0xFF), UInt8((vorbis.count >> 8) & 0xFF), UInt8(vorbis.count & 0xFF)]) + vorbis
        let read = readTags(prefix: flac)
        XCTAssertEqual(read.title, "Flac Song")
        XCTAssertEqual(read.genre, "Jazz")
        XCTAssertEqual(read.compilation, true)

        let described = describeTrack(relativePath: "A/b.flac", tags: read)
        XCTAssertEqual(described.genre, "Jazz")
        XCTAssertTrue(described.compilation)
    }

    // MARK: A library from before genres were kept

    func testALibraryFromBeforeGenresOpensAndReadsThemOnce() throws {
        let root = try Fixture.makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        try FileManager.default.createDirectory(at: root.appendingPathComponent("owned"), withIntermediateDirectories: true)
        try Data("audio".utf8).write(to: root.appendingPathComponent("owned/old.mp3"))
        // The tables as version 1.2.1 left them.
        let old = try SQL(path: root.appendingPathComponent("index.sqlite").path)
        try old.execute("""
            CREATE TABLE tracks (
              id TEXT PRIMARY KEY NOT NULL, relative_path TEXT NOT NULL, byte_length INTEGER NOT NULL,
              modified_millis INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL,
              album_artist TEXT NOT NULL, disc INTEGER NOT NULL, track_number INTEGER NOT NULL, format TEXT NOT NULL,
              stored_name TEXT NOT NULL, pending_partial TEXT, added_at INTEGER NOT NULL
            );
            CREATE TABLE meta (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL);
            INSERT INTO meta(key, value) VALUES('schema', '1'), ('art_reader', '3');
            INSERT INTO tracks VALUES('old-1', 'Rips/old.mp3', 5, 1, 'Old Song', 'Old Band', 'Old Album', '', 1, 1, 'mp3', 'owned/old.mp3', NULL, 1);
            """)
        old.close()

        let store = try LibraryStore(root: root)
        let before = try store.ownedTracks()
        XCTAssertEqual(before.map(\.title), ["Old Song"], "the library opens with its songs")
        XCTAssertEqual(before.first?.genre, "")
        XCTAssertEqual(try store.detailsBacklog().map(\.id.rawValue), ["old-1"], "its songs are read once for genre")

        XCTAssertTrue(try store.settle(AudioTags(genre: "(17)", compilation: true), for: TrackID(rawValue: "old-1")!))
        let after = try store.ownedTracks()
        XCTAssertEqual(after.first?.genre, "Rock")
        XCTAssertEqual(after.first?.compilation, true)
        XCTAssertEqual(after.first?.title, "Old Song", "a name the tags gave is kept")
        XCTAssertTrue(try store.detailsBacklog().isEmpty)
        // Read again later, a genre already found is not changed.
        XCTAssertFalse(try store.settle(AudioTags(genre: "Pop"), for: TrackID(rawValue: "old-1")!))
        store.close()

        let reopened = try LibraryStore(root: root)
        XCTAssertEqual(try reopened.ownedTracks().first?.genre, "Rock")
        XCTAssertTrue(try reopened.detailsBacklog().isEmpty)
        reopened.close()
    }

    // MARK: Browsing

    private func song(_ id: String, _ title: String, album: String = "Album", artist: String = "Artist", albumArtist: String? = nil, genre: String = "", compilation: Bool = false, path: String? = nil, folder: String = "Album") -> Track {
        var track = sampleTrack(id: id, title: title, album: album, artist: artist, folder: folder)
        track.albumArtist = albumArtist ?? artist
        track.genre = genre
        track.compilation = compilation
        if let path { track.relativePath = path }
        return track
    }

    func testSongsArtistsAndAlbumsReadAToZ() {
        let tracks = [
            song("1", "Track 10", album: "Zebra", artist: "The Zombies"),
            song("2", "Track 2", album: "apple", artist: "Abba"),
            song("3", "The Ocean", album: "The Beach", artist: "Étienne"),
            song("4", "an Angel", album: "Middle", artist: "Abba"),
        ]
        let index = LibraryIndex(tracks)
        XCTAssertEqual(index.songs.map(\.title), ["an Angel", "The Ocean", "Track 2", "Track 10"], "without The or An, numbers by value")
        XCTAssertEqual(index.artists, ["Abba", "Étienne", "The Zombies"], "each once; The is passed over, accents too")
        XCTAssertEqual(index.albums.map(\.title), ["apple", "The Beach", "Middle", "Zebra"])

        let rows = menuRows(page: .songs(index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(rows.map(\.title), index.songs.map(\.title))
        XCTAssertEqual(listedTracks(on: .songs(index: 0), tracks: tracks).map(\.title), index.songs.map(\.title), "a song chosen there plays on A to Z")
        XCTAssertEqual(menuRows(page: .albums(index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings()).first?.hint, "Abba")
    }

    func testGenresCompilationsAndFoldersHaveTheirOwnPages() {
        let tracks = [
            song("1", "Shout", album: "Big Chair", artist: "Tears for Fears", genre: "Rock"),
            song("2", "Mad World", album: "The Hurting", artist: "Tears for Fears", genre: "rock"),
            song("3", "So What", album: "Kind of Blue", artist: "Miles Davis", genre: "Jazz"),
            song("4", "Hits One", album: "Now 50", artist: "Someone", albumArtist: "Various Artists"),
            song("5", "Marked", album: "Mixed", artist: "Another", compilation: true),
            song("6", "Ten", path: "Rips/10 Ten.mp3", folder: "Rips"),
            song("7", "Two", path: "Rips/2 Two.mp3", folder: "Rips"),
        ]
        let index = LibraryIndex(tracks)
        XCTAssertEqual(index.genres, ["Jazz", "Rock"], "Rock and rock are one genre")
        XCTAssertEqual(index.songs(inGenre: "ROCK").map(\.title), ["Mad World", "Shout"])
        XCTAssertEqual(index.albums(inGenre: "Rock").map(\.title), ["Big Chair", "The Hurting"])
        XCTAssertEqual(index.compilations.map(\.title), ["Mixed", "Now 50"])
        XCTAssertEqual(index.songs(inFolder: "Rips").map(\.title), ["Two", "Ten"], "2 before 10")

        let music = menuRows(page: .music(index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(music.map(\.title), ["Album Shelf", "Playlists", "Artists", "Albums", "Compilations", "Songs", "Genres", "Folders", "Search", "Shuffle Songs"])
        let bare = menuRows(page: .music(index: 0), tracks: [song("8", "Plain")], collection: .owned, settings: PlayerSettings())
        XCTAssertFalse(bare.contains { $0.title == "Genres" || $0.title == "Compilations" }, "no empty pages")

        var state = NavigationState(surface: .player, page: .music(index: 6), collection: .owned, selectedTrackID: tracks[0].id)
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .genres(index: 0))
        state = reduce(state, .wheel(1), tracks: tracks).state
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .genre("Rock", index: 0))
        XCTAssertEqual(menuRows(page: state.page, tracks: tracks, collection: .owned, settings: PlayerSettings()).map(\.title), ["All songs", "Big Chair", "The Hurting"])
        state = reduce(state, .select, tracks: tracks).state
        XCTAssertEqual(state.page, .genreSongs("Rock", index: 0))
        let played = reduce(state, .select, tracks: tracks)
        XCTAssertEqual(played.effect.transport, .play(TrackID(rawValue: "2")!))
        XCTAssertEqual(listedTracks(on: state.page, tracks: tracks).map(\.title), ["Mad World", "Shout"])

        // After an import, MENU goes back to Music with Songs highlighted, wherever Songs now is.
        let imported = reduce(NavigationState(surface: .player, page: .importMusic(index: 0), collection: .demo, selectedTrackID: nil), .importFinished(added: 3, loaded: nil), tracks: tracks)
        XCTAssertEqual(imported.state.backStack.last, .music(index: 5))
    }

    func testANameInAnotherUnicodeFormIsTheSameName() {
        // "é" as one scalar, and as "e" followed by a combining accent: the same text to Swift.
        let artist = "Beyonc\u{E9}", decomposed = "Beyonce\u{301}"
        let album = "D\u{E9}j\u{E0} Vu", albumDecomposed = "De\u{301}ja\u{300} Vu"
        let genre = "\u{C9}lectro", genreDecomposed = "E\u{301}lectro"
        let folder = "\u{C9}t\u{E9}", folderDecomposed = "E\u{301}te\u{301}"
        let tracks = [
            song("1", "Halo", album: album, artist: artist, genre: genre, folder: folder),
            song("2", "Irreplaceable", album: albumDecomposed, artist: decomposed, genre: genreDecomposed, folder: folderDecomposed),
            song("3", "Single Ladies", album: "Other", artist: decomposed, genre: genre, folder: folder),
        ]
        let albums = groupAlbums(tracks)
        XCTAssertEqual(albums.map(\.title), [album, "Other"], "one album, under the first spelling")
        XCTAssertEqual(albums.first?.tracks.map(\.title), ["Halo", "Irreplaceable"])
        let index = LibraryIndex(tracks)
        XCTAssertEqual(index.artists, [artist])
        XCTAssertEqual(index.genres, [genre])
        XCTAssertEqual(index.songs(inGenre: genreDecomposed).count, 3)
        XCTAssertEqual(index.albums(inGenre: genreDecomposed).count, 2)
        XCTAssertEqual(index.folders, [folder])
        XCTAssertEqual(index.songs(inFolder: folderDecomposed).count, 3)
        for name in [artist, decomposed] {
            let rows = menuRows(page: .artist(name, index: 0), tracks: tracks, collection: .owned, settings: PlayerSettings())
            XCTAssertEqual(rows.map(\.title), [album, "Other", "All songs", "About this artist"])
            XCTAssertEqual(listedTracks(on: .artistSongs(name, index: 0), tracks: tracks).count, 3)
        }
        XCTAssertEqual(listedTracks(on: .album(AlbumKey(artist: decomposed, title: albumDecomposed), index: 0), tracks: tracks).count, 2)
        // Shuffled by album, the album's songs stay together.
        let order = playOrder(tracks, from: 0, shuffle: .albums).tracks.map(\.title)
        XCTAssertEqual(abs((order.firstIndex(of: "Halo") ?? 0) - (order.firstIndex(of: "Irreplaceable") ?? 9)), 1)
    }

    func testNamesInOtherScriptsSortAsFoundationFoldsThem() {
        // Accents come off Latin letters, but a voiced kana keeps its mark and a Hangul syllable
        // stays whole. Case folds fully.
        XCTAssertEqual(sortName("The \u{D6}lfarben"), "olfarben")
        XCTAssertEqual(sortName("\u{D6}"), "o")
        XCTAssertEqual(sortName("Stra\u{DF}e"), "strasse")
        XCTAssertEqual(sortName("\u{304C}\u{3063}\u{3053}\u{3046}"), "\u{304C}\u{3063}\u{3053}\u{3046}", "がっこう")
        XCTAssertEqual(sortName("\u{30D1}\u{30F3}"), "\u{30D1}\u{30F3}", "パン")
        XCTAssertEqual(sortName("\u{D55C}\u{AD6D}"), "\u{D55C}\u{AD6D}", "한국")
        XCTAssertEqual(sortName("\u{1F600} Smile"), "\u{1F600} smile")
        // Keys compare by Unicode scalar: past U+FFFF, an emoji comes after a fullwidth letter.
        let names = ["\u{1F600} Smile", "\u{FF3A}", "\u{304C}\u{3063}\u{3053}\u{3046}", "\u{304B}\u{3063}\u{3053}\u{3046}", "\u{3071}\u{3093}",
                     "\u{306F}\u{306A}", "\u{3070}\u{3089}", "\u{D55C}\u{AE00}", "\u{AC00}\u{BC29}", "\u{D55C}\u{AD6D}", "Oslo", "\u{D6}lfarben", "Zebra", "\u{D6}"]
        XCTAssertEqual(sortedByName(names) { $0 }, ["\u{D6}", "\u{D6}lfarben", "Oslo", "Zebra", "\u{304B}\u{3063}\u{3053}\u{3046}", "\u{304C}\u{3063}\u{3053}\u{3046}",
                                                     "\u{306F}\u{306A}", "\u{3070}\u{3089}", "\u{3071}\u{3093}", "\u{AC00}\u{BC29}", "\u{D55C}\u{AD6D}", "\u{D55C}\u{AE00}", "\u{FF3A}", "\u{1F600} Smile"])
    }

    func testTheIndexIsKeptWhileTheSameListIsAskedAbout() {
        let tracks = (0..<2000).map { song("s\($0)", "Song \($0)") }
        let first = LibraryIndex.of(tracks)
        let started = Date()
        for _ in 0..<200 { _ = LibraryIndex.of(tracks) }
        XCTAssertLessThan(Date().timeIntervalSince(started), 0.05, "asked again about the same list, nothing is sorted again")
        XCTAssertEqual(LibraryIndex.of(tracks).songs.count, first.songs.count)
        var changed = tracks
        changed[0].title = "Aardvark"
        XCTAssertEqual(LibraryIndex.of(changed).songs.first?.title, "Aardvark", "a changed list is sorted afresh")
    }
}

final class RecentItemsTests: XCTestCase {
    func testTheLastUsedAreKeptAndTheLeastRecentlyUsedGoFirst() {
        var recent = RecentItems<Int>(capacity: 3)
        recent.set(1, for: "a")
        recent.set(2, for: "b")
        recent.set(3, for: "c")
        XCTAssertEqual(recent.value(for: "a"), 1, "using one makes it the newest")
        recent.set(4, for: "d")
        XCTAssertNil(recent.value(for: "b"), "the least recently used went")
        XCTAssertEqual([recent.value(for: "a"), recent.value(for: "c"), recent.value(for: "d")], [1, 3, 4])
        recent.set(5, for: "c")
        XCTAssertEqual(recent.count, 3, "setting one again does not add a second")
        XCTAssertEqual(recent.value(for: "c"), 5)
        recent.remove("c")
        XCTAssertNil(recent.value(for: "c"), "one taken out is gone")
        recent.set(6, for: "e")
        XCTAssertEqual([recent.value(for: "a"), recent.value(for: "d"), recent.value(for: "e")], [1, 4, 6], "and leaves its place to another")
        recent.removeAll()
        XCTAssertEqual(recent.count, 0)
        XCTAssertEqual(RecentItems<Int>(capacity: 0).capacity, 1)
    }
}

final class SongCopiesTests: XCTestCase {
    private func copy(_ id: String, _ title: String = "Shout", number: Int = 1, format: AudioFormat = .mp3, bytes: Int64 = 10,
                      available: Bool = true, album: String = "Big Chair", artist: String = "Tears for Fears", albumArtist: String = "") -> Track {
        Track(
            id: TrackID(rawValue: id)!, collection: .owned, relativePath: "\(album)/\(id).\(format.rawValue)", byteLength: bytes,
            modifiedAtMillis: 1, title: title, artist: artist, album: album, albumArtist: albumArtist, disc: 1,
            trackNumber: number, format: format, folder: album, available: available
        )
    }

    func testASongHeldMoreThanOnceIsListedOnce() {
        // In the order the library added them, then the iPhone's own library.
        let tracks = [
            copy("mp3"),
            copy("mad", "Mad World", number: 2),
            copy("flac", "SHOUT", format: .flac),
            copy("mp3-again", "shout"),
            copy("itunes-1", "Shout", format: .m4a, bytes: 0),
        ]
        XCTAssertEqual(withoutCopies(tracks).map(\.id.rawValue), ["mad", "flac"], "the lossless file stays, where it was")
        XCTAssertEqual(songCopies(tracks).map(\.id.rawValue), ["mp3", "mp3-again", "itunes-1"])

        // The app's own file before the iPhone's library; of two alike, the one added first.
        XCTAssertEqual(withoutCopies([copy("itunes-2", bytes: 0), copy("a"), copy("b")]).map(\.id.rawValue), ["a"])
        XCTAssertEqual(withoutCopies([copy("itunes-3", bytes: 0), copy("itunes-4", "shout", bytes: 0)]).map(\.id.rawValue), ["itunes-3"])
        // A copy that can play before one whose file is gone.
        XCTAssertEqual(withoutCopies([copy("gone", format: .flac, available: false), copy("here")]).map(\.id.rawValue), ["here"])
        for lossless in [AudioFormat.wav, .aiff, .aif, .alac] {
            XCTAssertEqual(withoutCopies([copy("lossy", format: .m4a), copy("whole", format: lossless)]).map(\.id.rawValue), ["whole"], lossless.rawValue)
        }
    }

    func testOnlyTheSameSongOnTheSameAlbumIsACopy() {
        let tracks = [
            copy("1"),
            copy("2", number: 2),
            copy("3", album: "Live"),
            copy("4", "Shout (Live)"),
            copy("5", albumArtist: "Various Artists"),
            copy("6", artist: "Someone else"),
        ]
        XCTAssertEqual(withoutCopies(tracks), tracks)
        XCTAssertTrue(songCopies(tracks).isEmpty)
        // With no number, the size has to match too.
        let unnumbered = [copy("x", number: 0, bytes: 10), copy("y", number: 0, bytes: 11), copy("z", number: 0, bytes: 10)]
        XCTAssertEqual(withoutCopies(unnumbered).map(\.id.rawValue), ["x", "y"])
        // The album artist, where there is one, is the artist songs are grouped by.
        XCTAssertEqual(withoutCopies([copy("p", albumArtist: "Tears for Fears"), copy("q", artist: "TFF feat. Someone", albumArtist: "tears for fears")]).map(\.id.rawValue), ["p"])
        // Parts of an audiobook can share a title, so books are left as they are.
        let book = [copy("part-1", "Chapter", format: .m4b), copy("part-2", "Chapter", format: .m4b)]
        XCTAssertEqual(withoutCopies(book), book)
    }

    func testEveryCopyOfASongIsKnownWhicheverIsListed() {
        let tracks = [
            copy("mp3"),
            copy("mad", "Mad World", number: 2),
            copy("flac", "SHOUT", format: .flac),
            copy("gone", available: false),
            copy("m4a", format: .m4a),
            copy("part-1", "Chapter", format: .m4b),
            copy("part-2", "Chapter", format: .m4b),
        ]
        let copies = SongCopies(tracks)
        XCTAssertEqual(copies.listed, withoutCopies(tracks))
        XCTAssertEqual(copies.listed.map(\.id.rawValue), ["mad", "flac", "part-1", "part-2"])
        // Whichever copy is held, all of them are the song, the listed one first.
        for held in [tracks[0], tracks[2], tracks[3], tracks[4]] {
            XCTAssertEqual(copies.copies(of: held).map(\.id.rawValue), ["flac", "mp3", "gone", "m4a"], held.id.rawValue)
        }
        XCTAssertEqual(copies.copies(of: tracks[1]), [tracks[1]], "a song held once is itself alone")
        XCTAssertEqual(copies.copies(of: tracks[5]), [tracks[5]], "parts of a book are not copies")
        let flac = tracks[2].id
        XCTAssertEqual(copies.listedAs, [tracks[0].id: flac, tracks[3].id: flac, tracks[4].id: flac])
        XCTAssertEqual(SongCopies.none.copies(of: tracks[0]), [tracks[0]])
        XCTAssertTrue(SongCopies([tracks[1]]).listedAs.isEmpty)
    }

    func testCopiesAreFoundQuicklyInALargeLibrary() {
        var tracks: [Track] = []
        for album in 0..<1000 {
            for number in 1...10 { tracks.append(copy("a\(album)-\(number)", "Song \(number)", number: number, album: "Album \(album)")) }
        }
        for album in 0..<100 {
            for number in 1...10 { tracks.append(copy("b\(album)-\(number)", "Song \(number)", number: number, format: .flac, album: "Album \(album)")) }
        }
        let started = Date()
        let listed = withoutCopies(tracks)
        let took = Date().timeIntervalSince(started)
        XCTAssertEqual(listed.count, 10_000)
        XCTAssertEqual(songCopies(tracks).count, 1_000)
        XCTAssertLessThan(took, 0.5, "11,000 tracks took \(took) seconds")
        print("withoutCopies: 11,000 tracks in \(String(format: "%.1f", took * 1000)) ms")
        let grouped = Date()
        let copies = SongCopies(tracks)
        let groupedTook = Date().timeIntervalSince(grouped)
        XCTAssertEqual(copies.listed, listed)
        XCTAssertEqual(copies.listedAs.count, 1_000)
        XCTAssertLessThan(groupedTook, 0.5, "SongCopies of 11,000 tracks took \(groupedTook) seconds")
        print("SongCopies: 11,000 tracks in \(String(format: "%.1f", groupedTook * 1000)) ms")
    }
}
