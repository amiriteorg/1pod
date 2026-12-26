import XCTest
@testable import OnePodCore

/// Things that went wrong with real files, feeds, servers and full phones, each kept from coming back.
final class HardeningTests: XCTestCase {
    // MARK: Heard to the end

    func testNotingThePlaceOfAFinishedEpisodeAtItsEndLeavesItPlayed() {
        let id = TrackID(rawValue: "ep")!
        var points = ResumePoints()
        points.note(id, position: 3500, duration: 3600, atMillis: 1)
        points.finished(id, atMillis: 2)
        // The last episode of a list stays loaded at its end. Leaving the app notes the place again.
        points.note(id, position: 3600, duration: 3600, atMillis: 3)
        XCTAssertEqual(points.state(id), .played)
        points.note(id, position: 3590, duration: 3600, atMillis: 4)
        XCTAssertEqual(points.state(id), .played)
        points.note(id, position: 60, duration: 3600, atMillis: 5)
        XCTAssertEqual(points.state(id), .inProgress(left: 3540), "heard again from near its start")
    }

    func testAFinishedBookStaysFinishedWhileItSitsAtItsEnd() {
        let last = TrackID(rawValue: "p2")!
        let first = TrackID(rawValue: "p1")!
        let done = AudiobookBookmark(trackID: first, position: 0, duration: 0, updatedAtMillis: 5, finished: true)
        XCTAssertEqual(bookmarkNoting(done, track: last, position: 600, duration: 600, atMillis: 9), done)
        let again = bookmarkNoting(done, track: first, position: 40, duration: 600, atMillis: 10)
        XCTAssertFalse(again.finished)
        XCTAssertEqual(again.position, 40)
        XCTAssertFalse(bookmarkNoting(nil, track: last, position: 600, duration: 600, atMillis: 9).finished)
    }

    func testABookLeftAtTheEdgeOfAPartIsStillStarted() {
        let parts = (1...20).map { sampleTrack(id: "p\($0)", title: "Part \($0)", number: $0) }
        let book = Audiobook(key: BookKey(author: "A", title: "B"), title: "B", author: "A", tracks: parts)
        func mark(_ part: Int, _ position: TimeInterval) -> AudiobookBookmark {
            AudiobookBookmark(trackID: parts[part - 1].id, position: position, duration: 600, updatedAtMillis: 1)
        }
        // A second into part seven: the book goes on there.
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(7, 1)), BookPlace(part: 6, position: 1))
        XCTAssertEqual(audiobookRowHint(book, bookmark: mark(7, 1)), "Part 7/20")
        // Three seconds before the end of part six: part seven is next.
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(6, 597)), BookPlace(part: 6, position: 0))
        XCTAssertEqual(audiobookRowHint(book, bookmark: mark(6, 597)), "Part 7/20")
        XCTAssertEqual(resumePlace(in: book, bookmark: mark(6, 300)), BookPlace(part: 5, position: 300))
        // Not begun, at the very end, finished, or a part that is gone.
        XCTAssertNil(resumePlace(in: book, bookmark: mark(1, 1)))
        XCTAssertNil(resumePlace(in: book, bookmark: mark(20, 598)))
        XCTAssertNil(resumePlace(in: book, bookmark: nil))
        XCTAssertNil(resumePlace(in: book, bookmark: AudiobookBookmark(trackID: parts[6].id, position: 90, duration: 600, updatedAtMillis: 1, finished: true)))
        XCTAssertNil(resumePlace(in: book, bookmark: AudiobookBookmark(trackID: TrackID(rawValue: "gone")!, position: 90, duration: 600, updatedAtMillis: 1)))
        let single = Audiobook(key: book.key, title: "B", author: "A", tracks: [parts[0]])
        XCTAssertNil(resumePlace(in: single, bookmark: mark(1, 597)))
        XCTAssertEqual(resumePlace(in: single, bookmark: mark(1, 300)), BookPlace(part: 0, position: 300))
    }

    // MARK: Lists with a missing file

    private func playing(_ tracks: [Track], at index: Int) throws -> (PlaybackController, ManualEngine) {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        try controller.play(tracks[index], url: Self.file(tracks[index])!, collection: .owned, at: index)
        return (controller, engine)
    }

    private static func file(_ track: Track) -> URL? {
        track.available ? URL(fileURLWithPath: "/music/\(track.id.rawValue).mp3") : nil
    }

    func testASongWhoseFileIsGoneIsPassedOver() throws {
        var list = (1...4).map { sampleTrack(id: "s\($0)", title: "Song \($0)", number: $0) }
        list[1].available = false
        let (controller, engine) = try playing(list, at: 0)
        try controller.advanceAfterEnd(tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s3", "the list goes on past the missing song")
        XCTAssertTrue(engine.isPlaying)
        XCTAssertEqual(controller.listIndex, 2)
        engine.position = 1
        try controller.skip(delta: -1, tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s1")
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(controller.track?.id.rawValue, "s3")
    }

    func testAListWhoseRestIsGoneStopsAndRepeatAllComesRound() throws {
        var list = (1...3).map { sampleTrack(id: "s\($0)", title: "Song \($0)", number: $0) }
        list[1].available = false
        list[2].available = false
        let (controller, engine) = try playing(list, at: 0)
        engine.position = 30
        try controller.advanceAfterEnd(tracks: list, url: Self.file)
        XCTAssertFalse(engine.isPlaying)
        XCTAssertEqual(controller.track?.id.rawValue, "s1")
        engine.play()
        try controller.advanceAfterEnd(tracks: list, url: Self.file, repeatMode: .all)
        XCTAssertTrue(engine.isPlaying, "repeat all plays the one song there is, again")
        XCTAssertEqual(engine.position, 0)
    }

    func testNextInAListOfOneSongStartsItAgain() throws {
        let list = [sampleTrack(id: "only")]
        let (controller, engine) = try playing(list, at: 0)
        engine.position = 20
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(engine.position, 0)
        XCTAssertTrue(engine.isPlaying)
        engine.position = 20
        controller.pause()
        try controller.skip(delta: 1, tracks: list, url: Self.file)
        XCTAssertEqual(engine.position, 0)
        XCTAssertFalse(engine.isPlaying, "paused, it stays paused")
    }

    func testAFileThatCannotBeOpenedIsPassedOver() throws {
        /// Opens every file but one, as an audio player meeting a damaged file does.
        final class Picky: PlaybackEngine {
            var bad: URL?
            var isPlaying = false
            var position: TimeInterval = 0
            var duration: TimeInterval = 100
            var loadedURL: URL?
            func load(_ url: URL) throws {
                if url == bad { throw CocoaError(.fileReadCorruptFile) }
                loadedURL = url
                position = 0
            }
            func play() { isPlaying = true }
            func pause() { isPlaying = false }
            func seek(to time: TimeInterval) { position = time }
        }
        let tracks = (1...3).map { sampleTrack(id: "p\($0)", number: $0) }
        let engine = Picky()
        engine.bad = Self.file(tracks[1])
        let controller = PlaybackController(engine: engine)
        try controller.play(tracks[0], url: Self.file(tracks[0])!, collection: .owned, at: 0)
        try controller.skip(delta: 1, tracks: tracks, url: Self.file)
        XCTAssertEqual(controller.track?.id, tracks[2].id)
        try controller.skip(delta: -1, tracks: tracks, url: Self.file)
        XCTAssertEqual(controller.track?.id, tracks[0].id)
        try controller.advanceAfterEnd(tracks: tracks, url: Self.file)
        XCTAssertEqual(controller.track?.id, tracks[2].id)
        // With nothing else in the list, the reason is told.
        engine.bad = Self.file(tracks[0])
        engine.loadedURL = nil
        XCTAssertThrowsError(try controller.skip(delta: 1, tracks: [tracks[0]], url: Self.file))
    }

    // MARK: A full phone, and files that went missing

    func testAFullPhoneIsCalledFullHoweverTheSystemSaysIt() {
        let posix = NSError(domain: NSPOSIXErrorDomain, code: 28)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 640, userInfo: [NSUnderlyingErrorKey: posix])), .noSpace)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 512, userInfo: [NSUnderlyingErrorKey: posix])), .noSpace)
        XCTAssertEqual(importFailure(for: NSError(domain: NSCocoaErrorDomain, code: 260)), .unreadable)
    }

    func testACopyThatFailsLeavesNothingBehind() throws {
        let root = try Fixture.makeRoot()
        // A folder opens and cannot be read as a file, so the copy fails after its destination was made.
        let folder = root.appendingPathComponent("album.mp3", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let scratch = root.appendingPathComponent("scratch")
        XCTAssertThrowsError(try stageCopy(of: folder, into: scratch))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: scratch.path), [])
    }

    func testASongWhoseFileIsGoneCanBeAddedAgainAndKeepsItsPlaceInPlaylists() throws {
        let store = try LibraryStore(root: try Fixture.makeRoot())
        let file = Fixture.audio.appendingPathComponent("glass.mp3")
        let source = ImportSource(relativePath: "Album/glass.mp3", modifiedAtMillis: 5, fileURL: file)
        let id = try XCTUnwrap(store.import([source]).added.first)
        let size = try XCTUnwrap(store.ownedTracks().first?.byteLength)
        XCTAssertEqual(try store.imported(relativePath: "Album/glass.mp3", byteLength: size, modifiedAtMillis: 5), id)
        try FileManager.default.removeItem(at: store.fileURL(for: id))
        XCTAssertEqual(try store.ownedTracks().map(\.available), [false])
        XCTAssertNil(try store.imported(relativePath: "Album/glass.mp3", byteLength: size, modifiedAtMillis: 5), "it has to be copied again")
        XCTAssertEqual(try store.import([source]).added, [id], "the same song, under the id playlists know it by")
        XCTAssertEqual(try store.ownedTracks().map(\.available), [true])
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: id)), try Data(contentsOf: file))
        XCTAssertEqual(try store.import([source]).duplicates, [id])
    }

    func testCoversPushedOutByNewerOnesAreNotReadAgainAtEveryLaunch() throws {
        let root = try Fixture.makeRoot()
        var minted = 0
        let store = try LibraryStore(
            root: root, files: POSIXFileStaging(root: root),
            mintID: { minted += 1; return TrackID(rawValue: "t\(minted)")! },
            artworkBudget: ArtworkBudget(totalBytes: 3000)
        )
        func cover(_ byte: UInt8) throws -> EmbeddedArtwork {
            try XCTUnwrap(EmbeddedArtwork(mime: "image/jpeg", bytes: Data([0xFF, 0xD8, 0xFF, 0xE0]) + Data(repeating: byte, count: 996)))
        }
        for number in 1...4 {
            let file = root.appendingPathComponent("s\(number).mp3")
            try Data(repeating: UInt8(number), count: 100 + number).write(to: file)
            _ = try store.import([ImportSource(relativePath: "A/s\(number).mp3", modifiedAtMillis: 1, fileURL: file, tags: AudioTags(title: "s\(number)", artwork: try cover(UInt8(number))))])
        }
        XCTAssertEqual(try store.tracksWithArtwork().count, 3)
        XCTAssertEqual(try store.artworkBacklog().map(\.id.rawValue), [])
        XCTAssertNil(try store.artwork(for: TrackID(rawValue: "t1")!))
        // Given again, it is kept again.
        XCTAssertTrue(try store.storeArtwork(try cover(9), for: TrackID(rawValue: "t1")!, addedAtMillis: 1))
        XCTAssertNotNil(try store.artwork(for: TrackID(rawValue: "t1")!))
    }

    // MARK: Feeds as they are found

    private func feed(_ channel: String, prefix: String = "<?xml version=\"1.0\"?>") -> PodcastFeed {
        parsePodcastFeed(Data("\(prefix)<rss><channel><title>Show</title>\(channel)</channel></rss>".utf8))
    }

    private func item(_ title: String, date: String = "", extra: String = "") -> String {
        "<item><title>\(title)</title><guid>\(title)</guid><pubDate>\(date)</pubDate>\(extra)<enclosure url=\"https://a.example/\(abs(title.hashValue)).mp3\" type=\"audio/mpeg\"/></item>"
    }

    func testOneMistakeInAFeedDoesNotCutItOff() {
        XCTAssertEqual(feed(item("A"), prefix: "\n<?xml version=\"1.0\"?>").episodes.map(\.title), ["A"])
        XCTAssertEqual(feed("<description>Q & A</description>" + item("A")).episodes.map(\.title), ["A"])
        XCTAssertEqual(feed(item("A") + item("B", extra: "<description>a&nbsp;b &c; \u{0B}d</description>") + item("C")).episodes.map(\.title), ["A", "B", "C"])
        // What stands in CDATA is not touched, and an address keeps its ampersands.
        let odd = feed("<description>R&B</description><item><title><![CDATA[Q & A]]></title><enclosure url=\"https://a.example/a.mp3?x=1&amp;y=2\" type=\"audio/mpeg\"/></item>")
        XCTAssertEqual(odd.episodes.map(\.title), ["Q & A"])
        XCTAssertEqual(odd.episodes.first?.audio.absoluteString, "https://a.example/a.mp3?x=1&y=2")
        XCTAssertEqual(parsePodcastFeed(Data("not a feed".utf8)).episodes, [])
        XCTAssertEqual(parsePodcastFeed(Data()).episodes, [])
    }

    func testTitlesDoNotShowTheirCodes() {
        XCTAssertEqual(feed(item("<![CDATA[Don&#8217;t]]>") + item("Tom &amp;amp; Jerry") + item("AT&amp;T &amp;#x2014; caf&amp;eacute;")).episodes.map(\.title), ["Don\u{2019}t", "Tom & Jerry", "AT&T \u{2014} café"])
        XCTAssertEqual(decodedEntities("a &bogus; b & c &#0; &#99999999;"), "a &bogus; b & c &#0; &#99999999;")
    }

    func testDatesAsFeedsWriteThem() throws {
        let eight = try XCTUnwrap(podcastDate("Mon, 05 Jan 2026 08:00:00 GMT"))
        XCTAssertEqual(eight.timeIntervalSince1970, 1_767_600_000)
        for same in [
            "Mon, 05 Jan 2026 08:00 GMT", "Mon, 05 Jan 26 08:00:00 GMT", "5 Jan 2026 08:00:00 +0000", "Mon, 5 January 2026 09:00:00 CET",
            "Mon, 05 Jan 2026 03:00:00 EST", "Thurs, 05 Jan 2026 08:00:00 UT", "2026-01-05T08:00:00Z", "2026-01-05T09:00:00+01:00", "2026-01-05T08:00:00.250Z",
            "Mon, 05 Jan 2026 13:30:00 +0530", "  Mon,05  Jan 2026 08:00:00 Z ", "Mon, 05 Jan 2026 08:00:00",
        ] {
            XCTAssertEqual(podcastDate(same)?.timeIntervalSince1970.rounded(.down), 1_767_600_000, same)
        }
        XCTAssertEqual(podcastDate("2026-01-05")?.timeIntervalSince1970, 1_767_571_200)
        XCTAssertEqual(podcastDate("Tue, 29 Feb 2028 00:00:00 GMT")?.timeIntervalSince1970, 1_835_395_200)
        for bad in ["", "yesterday", "Mon, 32 Jan 2026 08:00:00 GMT", "Mon, 05 Foo 2026 08:00:00 GMT", "Mon, 05 Jan 2026 25:00:00 GMT", "2026-13-05T08:00:00Z"] {
            XCTAssertNil(podcastDate(bad), bad)
        }
    }

    func testTheNewestEpisodeComesFirstAndUndatedOnesKeepTheirPlace() {
        XCTAssertEqual(feed(item("Old", date: "Mon, 05 Jan 2026 08:00 GMT") + item("New", date: "Mon, 12 Jan 2026 08:00 GMT")).episodes.map(\.title), ["New", "Old"])
        XCTAssertEqual(feed(item("C", date: "Mon, 19 Jan 2026 08:00 GMT") + item("?") + item("B", date: "Mon, 12 Jan 2026 08:00 GMT") + item("A", date: "Mon, 05 Jan 2026 08:00 GMT")).episodes.map(\.title), ["C", "?", "B", "A"])
        XCTAssertEqual(feed(item("one") + item("two") + item("three")).episodes.map(\.title), ["one", "two", "three"])
    }

    func testADurationIsANumberOfSecondsAnEpisodeCouldHave() {
        for bad in ["inf", "nan", "1e400", "0x10", "-5", "", "1:2:3:4", "99999999999999999999", "::"] { XCTAssertNil(podcastDuration(bad), bad) }
        XCTAssertEqual(podcastDuration("1:02:03"), 3723)
        XCTAssertEqual(podcastDuration("90.5"), 90.5)
    }

    func testAddressesKeepTheirMeaning() {
        XCTAssertEqual(podcastSearchURL(term: "C++")?.absoluteString.hasSuffix("term=C%2B%2B"), true)
        XCTAssertEqual(secureURL(URL(string: "http://feeds.example.org:80/rss")!).absoluteString, "https://feeds.example.org/rss")
        XCTAssertEqual(secureURL(URL(string: "http://feeds.example.org:8080/rss")!).absoluteString, "https://feeds.example.org:8080/rss")
    }

    func testDownloadedEpisodesStayListedWhenTheFeedDropsThem() {
        func episode(_ id: String, _ day: Double?) -> PodcastEpisode {
            PodcastEpisode(id: id, title: id, published: day.map { Date(timeIntervalSince1970: $0 * 86_400) }, duration: nil, audio: URL(string: "https://a.example/\(id).mp3")!, byteLength: nil)
        }
        let before = [episode("e", 5), episode("d", 4), episode("c", 3), episode("b", 2), episode("a", nil)]
        let fresh = [episode("f", 6), episode("e", 5), episode("c", 3)]
        XCTAssertEqual(episodesKeepingDownloads(fresh, before: before, downloaded: ["a", "b", "d", "e"]).map(\.id), ["f", "e", "d", "c", "b", "a"])
        XCTAssertEqual(episodesKeepingDownloads(fresh, before: before, downloaded: []).map(\.id), ["f", "e", "c"])
        XCTAssertEqual(episodesKeepingDownloads([], before: before, downloaded: ["b"]).map(\.id), ["b"])
    }

    // MARK: Servers

    func testAnAddressPastedFromTheBrowserFindsTheServer() {
        for pasted in ["https://c.example/login/", "https://c.example/index.php/", "https://c.example/remote.php/dav/files/mira/", "https://c.example/apps/files/files?dir=/", "c.example/index.php/apps/dashboard/", "https://c.example/"] {
            XCTAssertEqual(cloudServerURL(pasted)?.absoluteString, "https://c.example", pasted)
        }
        XCTAssertEqual(cloudServerURL("https://home.example/nextcloud/index.php/login")?.absoluteString, "https://home.example/nextcloud")
        for pasted in ["https://m.example/rest/", "https://m.example/login/", "https://m.example/app/", "https://m.example/app/#/login", "m.example"] {
            XCTAssertEqual(musicServerURL(pasted)?.absoluteString, "https://m.example", pasted)
        }
        XCTAssertEqual(musicServerURL("https://home.example/music/app/")?.absoluteString, "https://home.example/music")
    }

    func testANumberTooLargeForACountDoesNotStopTheApp() {
        let reply = Data(#"{"subsonic-response":{"status":"ok","album":{"id":"1","name":"x","song":[{"id":"1","title":"x","size":1e30,"duration":-1e40}]}}}"#.utf8)
        guard case .success(let songs) = parseServerAlbum(reply) else { return XCTFail("not read") }
        XCTAssertEqual(songs.map(\.title), ["x"])
    }

    // MARK: Lyrics, genres and settings

    func testLyricsSentAsTextShowOnlyTheirWords() {
        XCTAssertEqual(plainLyricLines("[ar:Queen]\n[ti: Song]\n[offset:+500]\n[00:01.00] [00:20.00] Words\n[Chorus]\n[00:30.00]More"), ["Words", "[Chorus]", "More"])
    }

    func testGenresPastTheFirstListAreNamed() {
        XCTAssertEqual(cleanGenre("(131)"), "Indie")
        XCTAssertEqual(cleanGenre("189"), "Dubstep")
        XCTAssertEqual(cleanGenre("(125)"), "Dance Hall")
        XCTAssertEqual(cleanGenre("191"), "Psybient")
        XCTAssertNil(cleanGenre("192"))
    }

    func testAChoiceThisVersionDoesNotKnowLosesOnlyItself() throws {
        let saved = Data(#"{"shell":"chrome","lcd":"green","haptics":"yes","shuffle":"songs","repeat":"all","lowered":true}"#.utf8)
        let settings = try JSONDecoder().decode(PlayerSettings.self, from: saved)
        XCTAssertEqual(settings.shell, .violet)
        XCTAssertEqual(settings.lcd, .green)
        XCTAssertTrue(settings.haptics)
        XCTAssertEqual(settings.shuffle, .songs)
        XCTAssertEqual(settings.repeatMode, .all)
        XCTAssertTrue(settings.lowered)
    }
}
