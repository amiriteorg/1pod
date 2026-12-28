import Foundation
import XCTest
@testable import OnePodCore

/// Links, lists from other players, LibriVox, the Internet Archive and the radio directory; then
/// what goes by itself: mixes from one song, the newest episodes, rewinding, and storage.
final class MoreContentTests: XCTestCase {

    // MARK: Links

    func testAnAddressIsReadTheWayPeoplePasteOne() {
        XCTAssertEqual(typedLink("example.org/feed.xml")?.url.absoluteString, "https://example.org/feed.xml")
        XCTAssertEqual(typedLink(" http://example.org/feed ")?.url.absoluteString, "https://example.org/feed")
        XCTAssertEqual(typedLink("feed://example.org/a")?.url.absoluteString, "https://example.org/a")
        XCTAssertEqual(typedLink("feed:https://example.org/a")?.url.absoluteString, "https://example.org/a")
        let secret = typedLink("https://sam:pa%20ss@example.org/private?x=1#top")
        XCTAssertEqual(secret?.url.absoluteString, "https://example.org/private?x=1")
        XCTAssertEqual(secret?.login?.user, "sam")
        XCTAssertEqual(FeedLogin(user: "sam", password: "pw").authorization, "Basic c2FtOnB3")
        for nonsense in ["", "hello", "two words.org", "ftp://example.org/a", "file:///etc/passwd", "javascript:alert(1)", "https://.org"] {
            XCTAssertNil(typedLink(nonsense), nonsense)
        }
    }

    func testALinkIsToldByWhatItAnswers() {
        func kind(_ url: String, _ type: String?, _ length: Int64?, radio: Bool = false, _ head: String = "") -> LinkKind {
            linkKind(url: URL(string: url)!, contentType: type, byteLength: length, isRadio: radio, head: Data(head.utf8))
        }
        XCTAssertEqual(kind("https://a.org/feed", "text/xml; charset=utf-8", 900, "<?xml version=\"1.0\"?><rss version=\"2.0\">"), .feed)
        XCTAssertEqual(kind("https://a.org/list.opml", "application/octet-stream", 900, "<?xml?><opml version=\"2.0\">"), .showList)
        XCTAssertEqual(kind("https://a.org/song.mp3", "audio/mpeg", 4_000_000, "ID3"), .audio)
        XCTAssertEqual(kind("https://a.org/download?id=3", "audio/mpeg", 4_000_000), .audio)
        XCTAssertEqual(kind("https://a.org/live", "audio/mpeg", nil), .station)
        XCTAssertEqual(kind("https://a.org/live.mp3", "audio/mpeg", nil, radio: true), .station)
        XCTAssertEqual(kind("https://a.org/live.pls", "audio/x-scpls", 90, "[playlist]"), .station)
        XCTAssertEqual(kind("https://a.org/", "text/html", 4000, "<!doctype html><html>"), .other)
        XCTAssertEqual(kind("https://a.org/a.pdf", "application/pdf", 4000), .other)
        XCTAssertEqual(linkFileName(url: URL(string: "https://a.org/My%20Song.MP3?x=1")!, contentType: nil), "My Song.mp3")
        XCTAssertEqual(linkFileName(url: URL(string: "https://a.org/get/")!, contentType: "audio/flac"), "get.flac")
        XCTAssertEqual(linkFileName(url: URL(string: "https://a.org")!, contentType: "audio/mpeg"), "a.org.mp3")
    }

    func testAStationListNamesItsStation() {
        func name(_ text: String) -> String? { stationListName(Data(text.utf8)) }
        XCTAssertEqual(name("[playlist]\r\nnumberofentries=2\r\nFile1=https://a.org/s\r\nTitle1=SomaFM: Groove Salad (#1): Chilled beats.\r\nLength1=-1"), "SomaFM: Groove Salad")
        XCTAssertEqual(name("[playlist]\nTitle1=(#1 - 100/2000) Night Jazz\n"), "Night Jazz")
        XCTAssertEqual(name("#EXTM3U\n#EXTINF:-1 tvg-id=\"x\",Radio Nord\nhttps://a.org/s"), "Radio Nord")
        // The parts of a broadcast have lengths, and are no names.
        XCTAssertNil(name("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,part\n1.ts"))
        XCTAssertNil(name("[playlist]\nTitle1= \n"))
    }

    func testAShowIsFoundFromItsPage() {
        let page = Data("<!doctype html><html><head><LINK rel='stylesheet' href='a.css'><link title=\"Show\" type=\"application/rss+xml\" rel=\"alternate\" href=\"/feed?a=1&amp;b=2\"/></head>".utf8)
        XCTAssertEqual(feedLink(inPage: page, at: URL(string: "https://show.org/about/")!)?.absoluteString, "https://show.org/feed?a=1&b=2")
        XCTAssertNil(feedLink(inPage: Data("<html><link rel=icon href=a>".utf8), at: URL(string: "https://show.org")!))
        XCTAssertNil(feedLink(inPage: Data("<link type='application/rss+xml' href='javascript:x'><link".utf8), at: URL(string: "https://show.org")!))
        XCTAssertEqual(sharedShowURL(URL(string: "https://podcasts.apple.com/us/podcast/a-show/id1200361736?i=1000")!)?.absoluteString, "https://itunes.apple.com/lookup?id=1200361736&entity=podcast")
        for other in ["https://podcasts.apple.com/us/browse", "https://example.org/podcast/id12", "https://podcasts.apple.com/us/podcast/idx1"] {
            XCTAssertNil(sharedShowURL(URL(string: other)!), other)
        }
    }

    func testPodcastListsGoOutAndComeBack() {
        let shows = [PodcastShow(feed: "https://a.org/f?x=1&y=2", title: "Salt & \"Sea\"", author: ""), PodcastShow(feed: "https://b.org/f", title: "B", author: "")]
        XCTAssertEqual(parseShowList(showList(shows)).map(\.feed), shows.map(\.feed))
        XCTAssertEqual(parseShowList(showList(shows)).map(\.title), shows.map(\.title))
        let nested = Data(#"""
        <?xml version="1.0"?><opml version="1.0"><body><outline text="feeds">
        <outline type="rss" text="One" xmlUrl="http://one.org/rss"/><outline type="rss" text="Again" xmlUrl="https://one.org/rss"/>
        <outline type="rss" xmlUrl="https://two.org/rss"/><outline type="rss" text="Mine" xmlUrl="https://me:pw@three.org/rss"/><outline text="No feed"/>
        </outline></body></opml>
        """#.utf8)
        XCTAssertEqual(parseShowList(nested).map(\.title), ["One", "two.org"])
        XCTAssertEqual(parseShowList(nested).first?.feed, "https://one.org/rss")
        XCTAssertTrue(parseShowList(Data("not xml".utf8)).isEmpty)
    }

    func testAPlaylistFileFindsItsSongsInTheLibrary() {
        let file = Data("\u{FEFF}#EXTM3U\r\n#EXTINF:123,Ada - One\r\nC:\\Music\\Ada\\Tides\\One.flac\r\nMusic/Ben/Tides/One.mp3\r\nhttps://a.org/live\r\nMissing.mp3\r\nfile:///Users/x/Ada/Tides/Two%20.mp3\r\n".utf8)
        let paths = parsePlaylistFile(file)
        XCTAssertEqual(paths.count, 4)
        XCTAssertEqual(paths[0], "C:/Music/Ada/Tides/One.flac")
        XCTAssertTrue(parsePlaylistFile(Data("#EXTM3U\n#EXT-X-VERSION:3\nseg0.ts\n".utf8)).isEmpty)
        func song(_ id: String, _ path: String) -> Track {
            var track = sampleTrack(id: id)
            track.relativePath = path
            return track
        }
        let library = [song("b", "Ben/Tides/One.mp3"), song("a", "Ada/Tides/One.m4a"), song("t", "Ada/Tides/Two .mp3")]
        XCTAssertEqual(playlistSongs(paths, in: library).map(\.rawValue), ["a", "b", "t"])
    }

    // MARK: Internet Archive

    func testTheArchiveIsAskedForItsTwoShelvesOnly() throws {
        let books = try XCTUnwrap(archiveListURL(.books, term: "Moby-Dick: \"whale\" OR (x)"))
        XCTAssertEqual(books.host, "archive.org")
        let query = URLComponents(url: books, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "q" }?.value ?? ""
        XCTAssertTrue(query.hasPrefix("collection:librivoxaudio"))
        XCTAssertTrue(query.contains("AND (title:(moby) OR creator:(moby) OR subject:(moby)) AND (title:(dick)"), query)
        XCTAssertTrue(query.hasSuffix("(title:(or) OR creator:(or) OR subject:(or)) AND (title:(x) OR creator:(x) OR subject:(x))"), query)
        func words(_ term: String) -> String { archiveListURL(.books, term: term)?.query(percentEncoded: false) ?? "" }
        XCTAssertTrue(words("gullivers trav").contains(#"title:(gullivers OR "gulliver's")"#))
        XCTAssertTrue(words("gullivers trav").contains("title:(trav OR trav*)"), "the word still being typed")
        XCTAssertTrue(words("O\u{2019}Brien").contains(#"creator:(obrien OR "o'brien" OR obrien*)"#))
        XCTAssertNil(archiveListURL(.books, term: "' '"))
        XCTAssertNil(archiveListURL(.books, term: "\"()"))
        XCTAssertTrue(archiveListURL(.music)?.absoluteString.contains("stream_only") ?? false)

        let list = parseArchiveList(Data(#"{"response":{"numFound":2,"docs":[{"identifier":"moby_dick_librivox","title":"Moby Dick","creator":["Herman Melville","Other"]},{"identifier":"bad/../id","title":"x"},{"identifier":"gd77","title":"Live &amp; Loud","creator":"Band"}]}}"#.utf8))
        XCTAssertEqual(list?.map(\.id), ["moby_dick_librivox", "gd77"])
        XCTAssertEqual(list?.first?.creator, "Herman Melville")
        XCTAssertEqual(list?.last?.title, "Live & Loud")
        XCTAssertNil(parseArchiveList(Data("<html>".utf8)))
    }

    func testABookIsOneFormatInOrderAndIsFiledAsABook() throws {
        let reply = Data(#"""
        {"files":[
         {"name":"tide_10_64kb.mp3","format":"64Kbps MP3","title":"Chapter 10","length":"60.5","size":"10"},
         {"name":"tide_02_64kb.mp3","format":"64Kbps MP3","title":"Chapter 2","length":"27:50","size":"9"},
         {"name":"tide_02.mp3","format":"128Kbps MP3","length":"1670.63","size":"20"},
         {"name":"secret.mp3","format":"64Kbps MP3","private":"true"},
         {"name":"cover.jpg","format":"JPEG"}]}
        """#.utf8)
        let files = try XCTUnwrap(parseArchiveFiles(reply, shelf: .books))
        XCTAssertEqual(files.map(\.title), ["Chapter 2", "Chapter 10"])
        XCTAssertEqual(files.map(\.number), [1, 2])
        XCTAssertEqual(files[0].seconds, 1670)
        XCTAssertEqual(try XCTUnwrap(parseArchiveFiles(reply, shelf: .music)).map(\.name), ["tide_02.mp3"], "music is taken in the better format")
        XCTAssertEqual(parseArchiveFiles(Data(#"{"files":[]}"#.utf8), shelf: .music), [])
        XCTAssertEqual(archivePictureURL("tide", reply)?.absoluteString, "https://archive.org/download/tide/cover.jpg")
        let pictures = Data(#"{"files":[{"name":"wave.png","format":"PNG","size":"9"},{"name":"big.jpg","format":"JPEG","size":"99"},{"name":"own.jpg","format":"Item Image","size":"5"}]}"#.utf8)
        XCTAssertEqual(archivePictureURL("tide", pictures)?.lastPathComponent, "own.jpg")
        XCTAssertNil(archivePictureURL("tide", Data(#"{"files":[{"name":"wave.png","format":"PNG"}]}"#.utf8)))
        XCTAssertFalse(isArchiveCover(width: 180, height: 45), "a drawing of the sound")
        XCTAssertTrue(isArchiveCover(width: 180, height: 130) && isArchiveCover(width: 180, height: 257))
        XCTAssertFalse(isArchiveCover(width: 0, height: 0))
        let item = ArchiveItem(id: "tide_librivox", title: "The Tide", creator: "Ada Reef")
        XCTAssertEqual(archiveFileURL(item.id, files[0])?.absoluteString, "https://archive.org/download/tide_librivox/tide_02_64kb.mp3")
        XCTAssertNil(archiveFileURL(item.id, ArchiveFile(name: "../x.mp3", title: "", number: 1, seconds: 0, byteLength: 0)))
        XCTAssertTrue(archiveLibraryPath(item, files[0], shelf: .books).hasPrefix("Audiobooks/Ada Reef/The Tide/"))
        XCTAssertFalse(archiveLibraryPath(item, files[0], shelf: .music).hasPrefix("Audiobooks/"))
        XCTAssertEqual(archiveTags(item, files[1], shelf: .books).album, "The Tide")
    }

    // MARK: Radio

    func testTheRadioDirectoryAndTheStationsKept() throws {
        XCTAssertTrue(radioListURL(.genre("Hip Hop"))?.absoluteString.contains("tag=hip%20hop") ?? false)
        XCTAssertTrue(radioListURL(.country("ch"))?.absoluteString.contains("countrycode=CH") ?? false)
        XCTAssertEqual(RadioList.country("CH").title, "Switzerland")
        XCTAssertEqual(radioSearchURLs(term: " jazz ").count, 2)
        XCTAssertTrue(radioSearchURLs(term: "  ").isEmpty)
        let stations = try XCTUnwrap(parseRadioStations(Data(#"""
        [{"stationuuid":"u1","name":" Night \n Jazz ","url":"http://n.org/s","url_resolved":"https://n.org/s","countrycode":"no","bitrate":128},
         {"stationuuid":"u2","name":"Night Jazz","url_resolved":"https://n.org/other"},
         {"stationuuid":"u3","name":"Plain","url":"http://p.org/s"},{"stationuuid":"u4","name":"","url":"https://q.org/s"}]
        """#.utf8)))
        XCTAssertEqual(stations.map(\.name), ["Night Jazz"])
        XCTAssertEqual(stations[0].country, "NO")
        XCTAssertNil(parseRadioStations(Data("{}".utf8)))
        var kept = SavedStations()
        kept.save(ServerStation(id: "z", name: "Zebra", address: "https://z.org/s", cover: "c"))
        kept.save(stations[0])
        kept.save(stations[0])
        XCTAssertEqual(kept.stations.map(\.name), ["Night Jazz", "Zebra"])
        XCTAssertNil(kept.stations[1].cover)
        XCTAssertTrue(kept.holds(stations[0]))
        XCTAssertEqual(try JSONDecoder().decode(SavedStations.self, from: JSONEncoder().encode(kept)), kept)
        kept.remove(stations[0])
        XCTAssertFalse(kept.holds(stations[0]))
    }

    // MARK: What goes by itself

    func testAMixFromOneSong() {
        func song(_ id: String, _ artist: String, _ genre: String?) -> Track {
            var track = sampleTrack(id: id, title: id, album: artist, artist: artist)
            track.genre = genre ?? ""
            return track
        }
        var library = (0..<40).map { song("jazz\($0)", "J\($0 % 8)", "Jazz") } + (0..<40).map { song("metal\($0)", "M\($0 % 8)", "Metal") }
        let seed = library[0]
        let mix = similarSongs(to: seed, in: library, history: [:], day: 20_000)
        XCTAssertEqual(mix.first?.id, seed.id)
        XCTAssertEqual(mix.count, 25)
        XCTAssertEqual(Set(mix.map(\.id)).count, 25)
        XCTAssertTrue(mix.allSatisfy { $0.genre == "Jazz" })
        XCTAssertTrue(zip(mix, mix.dropFirst()).allSatisfy { $0.artist != $1.artist }, "no artist twice in a row")
        XCTAssertEqual(mix.map(\.id), similarSongs(to: seed, in: library, history: [:], day: 20_000).map(\.id))
        XCTAssertNotEqual(mix.map(\.id), similarSongs(to: seed, in: library, history: [:], day: 20_000, turn: 1).map(\.id))
        // A song with no genre goes with its artist's others and what they are filed under.
        library.append(song("bare", "J3", nil))
        XCTAssertGreaterThan(similarSongs(to: library.last!, in: library, history: [:], day: 1).count, 10)
        XCTAssertTrue(similarSongs(to: song("alone", "Nobody", "Polka"), in: library, history: [:], day: 1).isEmpty)
        // One artist's library still makes a mix.
        let one = (0..<12).map { song("s\($0)", "Solo", "Folk") }
        XCTAssertEqual(similarSongs(to: one[0], in: one, history: [:], day: 1).count, 12)
    }

    func testTheNewestEpisodesOfEveryShow() {
        let now = Date(timeIntervalSince1970: 1_790_000_000)
        func episode(_ id: String, daysAgo: Double) -> PodcastEpisode {
            PodcastEpisode(id: id, title: id, published: now.addingTimeInterval(-daysAgo * 86_400), duration: nil, audio: URL(string: "https://a.org/\(id).mp3")!, byteLength: 0)
        }
        let a = PodcastRef(feed: "a", title: "A"), b = PodcastRef(feed: "b", title: "B")
        let list = latestEpisodes([(a, [episode("a1", daysAgo: 1), episode("a2", daysAgo: 8), episode("a3", daysAgo: 90)]), (b, [episode("b1", daysAgo: 0.5), episode("b2", daysAgo: 60), episode("b3", daysAgo: 70)])], now: now) { episode in
            switch episode.id {
            case "a2": return (.played, 1)
            case "b2": return (.inProgress(left: 60), 5)
            case "a3": return (.inProgress(left: 60), 9)
            case "b3": return (.unplayed, 0)
            default: return nil
            }
        }
        XCTAssertEqual(list.map(\.episode.id), ["a3", "b2", "b1", "a1", "b3"])
        XCTAssertEqual(list.first?.show, a)
        XCTAssertTrue(latestEpisodes([], now: now) { _ in nil }.isEmpty)

        let feed = [episode("n1", daysAgo: 0), episode("n2", daysAgo: 1), episode("n3", daysAgo: 2), episode("n4", daysAgo: 3)]
        XCTAssertEqual(episodesToFetch(feed, keep: .newestThree, onPhone: ["n3"], letGo: []).map(\.id), ["n1", "n2"])
        XCTAssertEqual(episodesToFetch(feed, keep: .newestThree, onPhone: [], letGo: []).map(\.id), ["n1"], "a show nothing was fetched from starts with one")
        XCTAssertEqual(episodesToFetch(feed, keep: .newest, onPhone: ["n4"], letGo: ["n1"]).map(\.id), [])
        XCTAssertEqual(episodesToFetch(feed, keep: .off, onPhone: [], letGo: []), [])
    }

    func testRewindingGrowsWithThePause() {
        XCTAssertEqual([5, 60, 1200, 7200, 200_000].map { smartRewind(after: $0) }, [0, 3, 10, 20, 30])
    }

    func testAPlaceThatDidNotMoveKeepsItsTime() {
        let book = TrackID(rawValue: "book")!
        let left = bookmarkNoting(nil, track: book, position: 40, duration: 0, atMillis: 1000)
        let again = bookmarkNoting(left, track: book, position: 40.2, duration: 600, atMillis: 9000)
        XCTAssertEqual(again.updatedAtMillis, 1000)
        XCTAssertEqual(again.duration, 600)
        XCTAssertEqual(bookmarkNoting(left, track: book, position: 41, duration: 600, atMillis: 9000).updatedAtMillis, 9000)
        XCTAssertEqual(bookmarkNoting(left, track: TrackID(rawValue: "next")!, position: 40, duration: 600, atMillis: 9000).updatedAtMillis, 9000)
        var points = ResumePoints()
        points.note(book, position: 0, duration: 600, atMillis: 1000)
        points.note(book, position: 0.1, duration: 600, atMillis: 9000)
        XCTAssertEqual(points.points["book"]?.updatedMillis, 1000)
        points.note(book, position: 30, duration: 600, atMillis: 9000)
        XCTAssertEqual(points.points["book"]?.updatedMillis, 9000)
    }

    func testTheCopyThatStaysTakesOverPlaysAndStars() {
        let spare = TrackID(rawValue: "x")!, kept = TrackID(rawValue: "y")!
        var history: PlayHistory = ["x": PlayRecord(plays: 3, lastPlayedMillis: 50, rating: 4), "y": PlayRecord(plays: 2, lastPlayedMillis: 90, rating: 1)]
        handOver(&history, from: spare, to: kept)
        XCTAssertEqual(history, ["y": PlayRecord(plays: 5, lastPlayedMillis: 90, rating: 4)])
        handOver(&history, from: spare, to: kept)
        XCTAssertEqual(history["y"]?.plays, 5)
    }

    func testAFolderHasItsPlaylistsToo() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root.appendingPathComponent("In"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        for name in ["a.M3U", "In/b.m3u8", "c.mp3", "d.txt"] { try Data("x".utf8).write(to: root.appendingPathComponent(name)) }
        XCTAssertEqual(playlistFiles(in: root).map(\.lastPathComponent).sorted(), ["a.M3U", "b.m3u8"])
        XCTAssertEqual(audioFiles(in: root).map(\.lastPathComponent), ["c.mp3"])
    }

    func testStorageIsListedLargestFirst() {
        func file(_ id: String, _ album: String, _ bytes: Int64, folder: String = "Music") -> Track {
            var track = sampleTrack(id: id, title: id, album: album)
            track.byteLength = bytes
            track.relativePath = "\(folder)/\(album)/\(id).mp3"
            return track
        }
        let tracks = [file("s1", "Small", 10), file("b1", "Big", 500), file("b2", "Big", 600), file("e1", "Show", 5), file("k1", "Book", 7, folder: "Audiobooks")]
        let show: (Track) -> PodcastRef? = { $0.id.rawValue == "e1" ? PodcastRef(feed: "https://a.org/f", title: "My Show") : nil }
        XCTAssertEqual(storageShares(.music, tracks: tracks, show: show).map(\.title), ["Big", "Small"])
        XCTAssertEqual(storageShares(.music, tracks: tracks, show: show).first?.bytes, 1100)
        XCTAssertEqual(storageShares(.podcasts, tracks: tracks, show: show).map(\.title), ["My Show"])
        XCTAssertEqual(storageShares(.books, tracks: tracks, show: show).flatMap(\.tracks).map(\.id.rawValue), ["k1"])
        XCTAssertEqual([0, 400, 999_000, 12_400_000, 1_240_000_000, 128_000_000_000].map { sizeText($0) }, ["0 KB", "1 KB", "999 KB", "12 MB", "1.2 GB", "128 GB"])
        // Two files of one song: the spare is the one the menus do not list.
        let twice = [sampleTrack(id: "x", title: "Same"), sampleTrack(id: "y", title: "Same"), sampleTrack(id: "z", title: "Other")]
        XCTAssertEqual(spareCopies(twice, seconds: { _ in 0 }).count, 1)
        XCTAssertNotNil(SongCopies(twice).listedAs[spareCopies(twice, seconds: { _ in 0 })[0].id])
        var lists = UserPlaylists(onTheGo: ["y", "z"], lists: [UserPlaylist(id: "p", name: "P", items: ["z", "y", "y"])])
        lists.replace(SongCopies(twice).listedAs)
        XCTAssertEqual(lists.onTheGo, ["x", "z"])
        XCTAssertEqual(lists.lists[0].items, ["z", "x", "x"])
    }

    func testTwoShowsOfOneNameAreTwoRowsInStorage() {
        let tracks = [sampleTrack(id: "a1"), sampleTrack(id: "b1"), sampleTrack(id: "a2")]
        let shares = storageShares(.podcasts, tracks: tracks) { PodcastRef(feed: "https://\($0.id.rawValue.prefix(1)).org/f", title: "News") }
        XCTAssertEqual(shares.map(\.title), ["News", "News"])
        XCTAssertEqual(shares.map { $0.tracks.map(\.id.rawValue) }, [["a1", "a2"], ["b1"]])
    }

    /// A live take can have the names of the song, and files without tags all share theirs, "Track 01"
    /// of an unknown album. Only a copy that plays as long as the one listed can go.
    func testRecordingsThatOnlyShareTheirNamesAreNotSpare() {
        func file(_ id: String, _ bytes: Int64, by artist: String = "Ada", _ format: AudioFormat = .mp3) -> Track {
            var track = sampleTrack(id: id, title: "Track 01", album: "One", artist: artist)
            track.byteLength = bytes
            track.format = format
            return track
        }
        let lengths = ["flac": 200.1, "mp3": 201, "live": 251]
        func spares(_ tracks: [Track]) -> [String] { spareCopies(tracks) { lengths[$0.id.rawValue] ?? 0 }.map(\.id.rawValue) }
        XCTAssertEqual(spares([file("mp3", 4000), file("live", 5000), file("flac", 30_000, .flac)]), ["mp3"])
        XCTAssertEqual(spares([file("mp3", 4000), file("other", 5000)]), [], "its length is not known")
        XCTAssertEqual(spares([file("a", 4000), file("b", 4000)]), ["b"])
        XCTAssertEqual(spares([file("mp3", 4000, by: "Unknown artist"), file("flac", 30_000, by: "Unknown artist", .flac)]), [])
    }
}
