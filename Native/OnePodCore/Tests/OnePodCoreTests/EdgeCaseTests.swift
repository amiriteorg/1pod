import XCTest
@testable import OnePodCore

/// Cases chosen to break things: random walks through the menus, hostile feeds and
/// server replies, odd names, empty libraries, and sensor garbage.
final class EdgeCaseTests: XCTestCase {
    private struct Dice {
        var seed: UInt64
        mutating func roll(_ sides: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((seed >> 33) % UInt64(max(1, sides)))
        }
    }

    private func library(_ count: Int) -> [Track] {
        let artists = ["", "Señor Ámbar", "Relay Desk", "Relay Desk", "A/B", "日本語"]
        let albums = ["", "Low Tide", "Low Tide", "Signals", "…", "Low Tide"]
        return (0..<count).map { index in
            Track(
                id: TrackID(rawValue: "t\(index)")!, collection: .owned, relativePath: "Rips/\(index).mp3", byteLength: 1,
                modifiedAtMillis: 0, title: index % 5 == 0 ? "" : "Song \(index)", artist: artists[index % artists.count],
                album: albums[index % albums.count], albumArtist: index % 4 == 0 ? "Various" : "", disc: 1, trackNumber: index,
                format: index % 3 == 0 ? .flac : .mp3, folder: index % 2 == 0 ? "Rips" : "", available: index % 7 != 6
            )
        }
    }

    /// Two pages are the same screen when only the highlighted row differs.
    private func sameScreen(_ a: Page, _ b: Page) -> Bool {
        a.replacingIndex(0) == b.replacingIndex(0)
    }

    func testAnyRunOfCommandsLeavesTheMenusInAValidState() {
        // One broken step says enough. Thousands more of the same would bury it.
        continueAfterFailure = false
        for (size, seed) in [(0, UInt64(1)), (1, 2), (3, 3), (12, 4), (40, 5)] {
            let tracks = library(size)
            var dice = Dice(seed: seed &* 0x9E37_79B9)
            var state = NavigationState.launch(demo: [], owned: tracks, savedCollection: .owned, checkpoint: nil, settings: PlayerSettings())
            let known = Set(tracks.map(\.id))
            for step in 0..<4000 {
                let command: NavCommand
                switch dice.roll(16) {
                case 0, 1, 2: command = .wheel(dice.roll(61) - 30)
                case 3, 4, 5: command = .select
                case 6, 7: command = .menu
                case 8: command = .playPause
                case 9: command = .previous
                case 10: command = .next
                case 11: command = [.openImport, .openSettings, .showLibrary, .showPlayer][dice.roll(4)]
                case 12: command = .openAlbum(AlbumKey(artist: ["Relay Desk", "Nobody", ""][dice.roll(3)], title: ["Low Tide", "Gone", ""][dice.roll(3)]))
                case 13: command = .play(TrackID(rawValue: "t\(dice.roll(size + 3))")!)
                case 14: command = .importFinished(added: dice.roll(3), loaded: nil)
                default: command = .toggleCollection
                }
                // The collection toggles, so the tracks on screen do too. The demo collection is empty here.
                let onScreen = state.collection == .owned ? tracks : []
                let result = reduce(state, command, tracks: onScreen)
                let after = result.state
                let context = "library \(size), step \(step), \(command), page \(after.page)"
                let rows = menuRows(page: after.page, tracks: after.collection == .owned ? tracks : [], collection: after.collection, settings: after.settings)

                XCTAssertGreaterThanOrEqual(after.page.index, 0, context)
                if !rows.isEmpty {
                    XCTAssertLessThan(after.page.index, rows.count, "the highlight is past the last row: \(context)")
                }
                if case .shelf(let index) = after.page {
                    XCTAssertLessThan(index, max(1, groupAlbums(after.collection == .owned ? tracks : []).count), context)
                }
                if let selected = after.selectedTrackID, after.collection == .owned {
                    XCTAssertTrue(known.contains(selected), "a track that does not exist is selected: \(context)")
                }
                if case .play(let id) = result.effect.transport {
                    XCTAssertTrue(known.contains(id), "asked to play a track that does not exist: \(context)")
                }
                if let previous = after.backStack.last {
                    XCTAssertFalse(sameScreen(previous, after.page), "the same screen was pushed on top of itself: \(context)")
                }
                XCTAssertLessThan(after.backStack.count, 12, "the back stack keeps growing: \(context)")
                state = after
            }
        }
    }

    func testMenuAlwaysFindsItsWayHome() {
        let tracks = library(12)
        var dice = Dice(seed: 77)
        for _ in 0..<200 {
            var state = NavigationState.launch(demo: [], owned: tracks, savedCollection: .owned, checkpoint: nil, settings: PlayerSettings())
            for _ in 0..<dice.roll(30) {
                state = reduce(state, [.select, .wheel(dice.roll(9) - 4), .next, .openSettings, .openImport][dice.roll(5)], tracks: tracks).state
            }
            var presses = 0
            while presses < 20 {
                if case .home = state.page, state.backStack.isEmpty { break }
                state = reduce(state, .menu, tracks: tracks).state
                presses += 1
            }
            XCTAssertLessThan(presses, 20, "MENU did not get back to the main menu from \(state.page)")
        }
    }

    func testHostileAndBrokenPodcastFeeds() {
        func episodes(_ items: String) -> [PodcastEpisode] {
            parsePodcastFeed(Data("<rss><channel><title>T</title>\(items)</channel></rss>".utf8)).episodes
        }
        // Only web addresses are audio. A feed must not be able to point the downloader at a file on the phone.
        for address in ["file:///etc/passwd", "ftp://example.org/a.mp3", "javascript:alert(1)", "data:audio/mpeg;base64,AAAA", "/relative/a.mp3", ""] {
            XCTAssertTrue(episodes("<item><title>x</title><enclosure url=\"\(address)\" type=\"audio/mpeg\"/></item>").isEmpty, address)
        }
        XCTAssertEqual(episodes("<item><enclosure url=\"https://a.example/x.mp3\" type=\"audio/mpeg\"/></item>").first?.title, "Untitled episode")
        XCTAssertEqual(episodes("<item><title>  </title><guid> </guid><enclosure url=\"https://a.example/x.mp3\"/></item>").first?.id, "https://a.example/x.mp3")
        XCTAssertNil(episodes("<item><itunes:duration>-5</itunes:duration><enclosure url=\"https://a.example/x.mp3\"/></item>").first?.duration)
        XCTAssertNil(podcastDuration("1:2:3:4"))
        XCTAssertNil(podcastDuration(""))
        XCTAssertEqual(podcastDuration(" 01:00 "), 60)
        // Cut off mid-document, and not a feed at all: whatever was whole is kept, nothing crashes.
        XCTAssertEqual(parsePodcastFeed(Data("<rss><channel><item><title>A</title><enclosure url=\"https://a.example/a.mp3\"/></item><item><title>B".utf8)).episodes.map(\.title), ["A"])
        XCTAssertTrue(parsePodcastFeed(Data()).episodes.isEmpty)
        XCTAssertTrue(parsePodcastFeed(Data([0xFF, 0xFE, 0x00, 0x01])).episodes.isEmpty)
        XCTAssertEqual(parsePodcastFeed(Data("<rss><channel><item><enclosure url=\"https://a.example/a.mp3\"/></item></channel></rss>".utf8), limit: -3).episodes.count, 0)

        for junk in ["", "{", "[]", "{\"results\":5}", "{\"results\":[{\"feedUrl\":\"file:///x\"},{\"feedUrl\":\"notaurl\"},{\"feedUrl\":7}]}"] {
            XCTAssertTrue(((try? parsePodcastSearch(Data(junk.utf8))) ?? []).isEmpty, junk)
        }

        for title in ["../../etc/passwd", ".hidden", "a/b\\c:d*e?f\"g<h>i|j", String(repeating: "long ", count: 80), "\u{0}\u{1F}", "日本語のタイトル"] {
            let name = episodeFileName(title: title, audio: URL(string: "https://a.example/a.MP3?token=1")!)
            XCTAssertFalse(name.contains("/"), name)
            XCTAssertFalse(name.contains("\\"), name)
            XCTAssertFalse(name.hasPrefix("."), name)
            XCTAssertTrue(name.hasSuffix(".mp3"), name)
            XCTAssertLessThanOrEqual(name.count, 90, name)
        }
    }

    func testNextcloudRepliesThatTryToLeaveTheFolder() {
        let account = CloudAccount(server: URL(string: "https://example.org")!, user: "mira@example.org", appPassword: "p")
        func listing(_ hrefs: [String]) -> Data {
            Data(("<d:multistatus xmlns:d=\"DAV:\">" + hrefs.map { "<d:response><d:href>\($0)</d:href><d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>" }.joined() + "</d:multistatus>").utf8)
        }
        let base = "/remote.php/dav/files/mira%40example.org"
        let items = parseCloudListing(listing([
            "\(base)/Music/ok.mp3",
            "https://example.org\(base)/Music/absolute.flac",
            "\(base)/Music/../../../etc/passwd.mp3",
            "\(base)/Music/%2e%2e/%2e%2e/secret.mp3",
            "\(base)/Music/./dot.mp3",
            "\(base)/Other/elsewhere.mp3",
            "\(base)/Music/deep/er.mp3",
            "/somewhere/else/entirely.mp3",
            "\(base)/Music/ok.mp3",
            "\(base)/Music/",
            "",
        ]), account: account, path: "/Music/")
        XCTAssertEqual(items.map(\.path), ["Music/absolute.flac", "Music/ok.mp3"])

        XCTAssertEqual(cloudFilesURL(account: account, path: "a b/ü?.mp3").absoluteString, "https://example.org/remote.php/dav/files/mira@example.org/a%20b/%C3%BC%3F.mp3")
        for typed in ["http://x.example", "ftp://x.example", "https://", "://", "javascript:alert(1)", "\n"] {
            XCTAssertNil(cloudServerURL(typed), typed)
        }
        XCTAssertEqual(cloudServerURL("HTTPS://Cloud.Example.org:8443/nc/")?.absoluteString, "HTTPS://Cloud.Example.org:8443/nc")
        let server = URL(string: "https://example.org")!
        for junk in ["", "{}", "{\"poll\":{}}", "{\"poll\":{\"token\":\"\",\"endpoint\":\"https://example.org/p\"},\"login\":\"https://example.org/l\"}", "{\"poll\":{\"token\":\"t\",\"endpoint\":\"http://example.org/p\"},\"login\":\"https://example.org/l\"}"] {
            XCTAssertNil(parseCloudLoginStart(Data(junk.utf8), server: server), junk)
        }
    }

    func testSearchAndPlaylistsOnOddLibraries() {
        XCTAssertTrue(SongIndex(tracks: []).search("anything").isEmpty)
        let index = SongIndex(tracks: library(40))
        for query in ["", " ", "!!!", "…", "/", "song", "SONG 1", "日本語", "señor", String(repeating: "x", count: 500), "a b c d e f g h", "\u{0}"] {
            let found = index.search(query, limit: 7)
            XCTAssertLessThanOrEqual(found.count, 7, query)
            XCTAssertTrue(found.allSatisfy(\.available), "an unavailable track was offered for \(query)")
            XCTAssertEqual(Set(found.map(\.id)).count, found.count, "a track is listed twice for \(query)")
        }
        XCTAssertFalse(index.search("日本語").isEmpty)
        XCTAssertTrue(index.search("song", limit: 0).isEmpty)
        XCTAssertTrue(index.search("song", limit: -1).isEmpty)

        var history: PlayHistory = ["ghost": PlayRecord(plays: 9, lastPlayedMillis: 5, rating: 5)]
        let tracks = library(40)
        recordPlay(&history, track: tracks[1].id, atMillis: Int64.max)
        recordPlay(&history, track: tracks[1].id, atMillis: -5)
        XCTAssertEqual(history[tracks[1].id.rawValue]?.lastPlayedMillis, Int64.max)
        for kind in SmartPlaylist.allCases {
            for limit in [-1, 0, 1, 1000] {
                let list = smartPlaylist(kind, tracks: tracks, history: history, day: 20_000, limit: limit)
                XCTAssertLessThanOrEqual(list.count, max(0, limit), "\(kind) limit \(limit)")
                XCTAssertTrue(list.allSatisfy(\.available), "\(kind)")
                XCTAssertEqual(Set(list.map(\.id)).count, list.count, "\(kind) repeats a track")
            }
            XCTAssertTrue(smartPlaylist(kind, tracks: [], history: history, day: 1).isEmpty)
            XCTAssertTrue(smartPlaylist(kind, tracks: tracks.map { var t = $0; t.available = false; return t }, history: history, day: 1).isEmpty)
        }
        for day in [Int.min / 4, -1, 0, Int.max / 4] {
            XCTAssertFalse(smartPlaylist(.todaysMix, tracks: tracks, history: history, day: day).isEmpty, "day \(day)")
        }
    }

    func testTiltSurvivesBadSensorReadings() {
        var filter = TiltFilter()
        filter.feed(gravityX: 0, gravityY: -1)
        for (x, y) in [(Double.nan, 0.0), (0.0, Double.infinity), (-Double.infinity, Double.nan), (1e308, -1e308), (0.2, -0.9)] {
            let tilt = filter.feed(gravityX: x, gravityY: y)
            XCTAssertTrue(tilt.x.isFinite && tilt.y.isFinite, "\(x), \(y) gave \(tilt)")
            XCTAssertLessThanOrEqual(abs(tilt.x), 1)
            XCTAssertLessThanOrEqual(abs(tilt.y), 1)
        }
        // And it still works afterwards.
        var peak = 0.0
        for _ in 0..<60 { peak = max(peak, abs(filter.feed(gravityX: 0.6, gravityY: -0.9).x)) }
        XCTAssertGreaterThan(peak, 0.2)
        XCTAssertTrue(filter.x.isFinite)
    }

    func testWheelNeverInventsStepsOnARandomWalk() {
        var dice = Dice(seed: 99)
        for _ in 0..<50 {
            var angle = Double(dice.roll(628)) / 100 - .pi
            var gesture = WheelGesture(angle: angle)
            var turned = 0.0
            var steps = 0
            for _ in 0..<400 {
                let delta = (Double(dice.roll(41)) - 20) / 100
                turned += delta
                angle += delta
                while angle > .pi { angle -= 2 * .pi }
                while angle < -.pi { angle += 2 * .pi }
                steps += gesture.rotate(to: angle)
                XCTAssertLessThan(abs(gesture.remainder), WheelGesture.step + 1e-9)
            }
            XCTAssertEqual(Double(steps) * WheelGesture.step + gesture.remainder, turned, accuracy: 1e-6, "steps and what is left over must add up to how far the wheel turned")
        }
        for diameter in [0.0, -10, 1, 44, 1e9] {
            var session = WheelSession()
            _ = session.send(.down(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: diameter)
            let effect = session.send(.up(WheelPoint(angle: 0, unitRadius: 0.4)), diameter: diameter)
            XCTAssertEqual(effect.steps, 0)
            XCTAssertNil(control(at: WheelPoint(angle: .nan, unitRadius: .nan), diameter: diameter).flatMap { $0 == .select ? nil : $0 })
        }
    }

    func testPlaybackAtTheEdgesOfAList() throws {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        let file = URL(fileURLWithPath: "/tmp/a.mp3")
        XCTAssertNoThrow(try controller.skip(delta: 1, tracks: [], url: { _ in file }))
        XCTAssertNoThrow(try controller.advanceAfterEnd(tracks: [], url: { _ in file }))
        XCTAssertNil(controller.track)
        controller.seek(by: -99)
        controller.pause()
        XCTAssertNoThrow(try controller.toggle())
        XCTAssertFalse(engine.isPlaying, "nothing is loaded, so nothing should start")

        let one = sampleTrack(id: "one")
        try controller.play(one, url: file, collection: .owned)
        try controller.skip(delta: 1, tracks: [one], url: { _ in file })
        XCTAssertEqual(controller.track?.id, one.id, "a list of one wraps onto itself")
        try controller.skip(delta: -5, tracks: [one], url: { _ in file })
        XCTAssertEqual(controller.track?.id, one.id)
        try controller.skip(delta: 1, tracks: [one], url: { _ in nil })
        XCTAssertEqual(controller.track?.id, one.id, "a track with no file is not skipped to")
        try controller.advanceAfterEnd(tracks: [one], url: { _ in file })
        XCTAssertFalse(engine.isPlaying, "the last track ends the list")

        var missing = sampleTrack(id: "missing")
        missing.available = false
        try controller.play(missing, url: file, collection: .owned)
        XCTAssertEqual(controller.track?.id, one.id, "a missing file does not replace what was loaded")
        XCTAssertThrowsError(try controller.play(sampleTrack(id: "web"), url: URL(string: "https://example.org/a.mp3")!, collection: .owned))

        engine.duration = .nan
        controller.seek(to: 1e12)
        XCTAssertTrue(engine.position.isFinite)
        engine.duration = 30
        controller.seek(to: -4)
        XCTAssertEqual(engine.position, 0)
        controller.seek(to: 999)
        XCTAssertEqual(engine.position, 30)
    }

    func testImportKeepsEveryFileInsideTheLibrary() throws {
        let root = try Fixture.makeRoot()
        let store = try LibraryStore(root: root)
        let audio = Fixture.audio.appendingPathComponent("glass.mp3")
        let names = ["../../escape.mp3", "/abs/olute.mp3", "a/../../b.mp3", ".hidden.mp3", "日本語/曲.mp3", String(repeating: "n", count: 300) + ".mp3", "trailing/slash/.mp3", "con\u{0}trol.mp3"]
        let report = try store.import(names.enumerated().map { ImportSource(relativePath: $1, modifiedAtMillis: Int64($0), fileURL: audio) })
        XCTAssertEqual(report.added.count, names.count, "\(report.failures)")
        for id in report.added {
            let stored = try store.fileURL(for: id).standardizedFileURL.path
            XCTAssertTrue(stored.hasPrefix(root.standardizedFileURL.path + "/"), "\(stored) is outside the library")
        }
        let above = root.deletingLastPathComponent()
        XCTAssertFalse(FileManager.default.fileExists(atPath: above.appendingPathComponent("escape.mp3").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: above.deletingLastPathComponent().appendingPathComponent("escape.mp3").path))

        // Nothing, a folder, and a file that vanishes are each reported, not thrown.
        XCTAssertTrue(try store.import([]).results.isEmpty)
        let folder = try store.import([ImportSource(relativePath: "dir.mp3", modifiedAtMillis: 1, fileURL: root)])
        XCTAssertEqual(folder.added.count, 0)
        let gone = try store.import([ImportSource(relativePath: "gone.mp3", modifiedAtMillis: 1, fileURL: root.appendingPathComponent("nope.mp3"))])
        XCTAssertEqual(gone.failures.map(\.reason), [.unreadable])
        let empty = root.appendingPathComponent("empty.mp3")
        try Data().write(to: empty)
        XCTAssertEqual(try store.import([ImportSource(relativePath: "empty.mp3", modifiedAtMillis: 1, fileURL: empty)]).added.count, 0)
        XCTAssertEqual(try store.ownedTracks().count, names.count)
        XCTAssertEqual(try LibraryStore(root: root).ownedTracks().count, names.count, "the index reads back the same after reopening")
    }

    // MARK: - Episode names

    /// A downloaded episode has no tags, so the reader calls it "Unknown artist". It is listed
    /// under its show and the show's author instead.
    func testEpisodesTakeTheirNamesFromTheShow() throws {
        let file = Track(
            id: TrackID(rawValue: "e1")!, collection: .owned, relativePath: "Podcasts/Waveform/waveform-ep-241.mp3", byteLength: 1,
            modifiedAtMillis: 0, title: "waveform-ep-241", artist: "Unknown artist", album: "Unknown album",
            albumArtist: "Unknown artist", disc: 1, trackNumber: 0, format: .mp3, folder: "Podcasts/Waveform", available: true
        )
        let show = PodcastShow(feed: "https://example.com/feed", title: "Waveform", author: "Vox Media Podcast Network")

        let named = episodeTrack(file, title: "  The Folding Phone Episode ", show: show)
        XCTAssertEqual(named.title, "The Folding Phone Episode")
        XCTAssertEqual(named.artist, "Vox Media Podcast Network")
        XCTAssertEqual(named.albumArtist, "Vox Media Podcast Network")
        XCTAssertEqual(named.album, "Waveform")
        XCTAssertEqual(named.id, file.id)
        XCTAssertEqual(named.relativePath, file.relativePath)

        // No author in the directory or the feed: the show's own name is the artist.
        let anonymous = episodeTrack(file, title: nil, show: PodcastShow(feed: "f", title: "Waveform", author: "  "))
        XCTAssertEqual(anonymous.artist, "Waveform")
        XCTAssertEqual(anonymous.title, file.title, "with no feed title the file's own name stays")

        // Nothing known about the show: the track is left exactly as it was read.
        XCTAssertEqual(episodeTrack(file, title: "", show: nil), file)
        XCTAssertEqual(episodeTrack(file, title: nil, show: PodcastShow(feed: "f", title: "", author: "")), file)

        // A feed's author reaches the show, so a show opened by address is labelled too.
        let feed = try parsePodcastFeed(Data("""
        <rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
        <title>Waveform</title><itunes:author>Vox Media Podcast Network</itunes:author>
        <item><title>One</title><enclosure url="https://example.com/1.mp3" type="audio/mpeg"/></item>
        </channel></rss>
        """.utf8))
        XCTAssertEqual(feed.author, "Vox Media Podcast Network")
        XCTAssertEqual(episodeTrack(file, title: feed.episodes.first?.title, show: PodcastShow(feed: "f", title: feed.title, author: feed.author)).artist, "Vox Media Podcast Network")
    }
}
