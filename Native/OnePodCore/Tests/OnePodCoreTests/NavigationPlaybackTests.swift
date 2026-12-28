import XCTest
@testable import OnePodCore

final class NavigationPlaybackTests: XCTestCase {
    func testLibraryImportAlbumNowPlaying() throws {
        let demo = DemoCatalog.tracks(audioDirectory: Fixture.audio)
        var state = NavigationState.launch(demo: demo, owned: [], savedCollection: nil, checkpoint: nil, settings: PlayerSettings())
        XCTAssertEqual(state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(state.selectedTrackID?.rawValue, "orbit")
        state = reduce(state, .showLibrary, tracks: demo).state
        XCTAssertEqual(state.surface, .library)
        state = reduce(state, .openImport, tracks: demo).state
        XCTAssertEqual(state.page, .importMusic(index: 0))
        let present = reduce(state, .select, tracks: demo)
        XCTAssertEqual(present.effect.present, .files)
        XCTAssertEqual(present.effect.feedback.haptic, .centerPress)

        let owned = sampleTrack(id: "owned-1", title: "glass", album: "Rips", folder: "Rips")
        state = reduce(present.state, .importFinished(added: 1, loaded: nil), tracks: [owned]).state
        XCTAssertEqual(state.collection, .owned)
        XCTAssertEqual(state.page, .songs(index: 0))
        state = reduce(state, .showLibrary, tracks: [owned]).state
        state = reduce(state, .openAlbum(AlbumKey(artist: "Artist", title: "Rips")), tracks: [owned]).state
        guard case .album(let key, let index) = state.page else {
            return XCTFail("expected the album")
        }
        XCTAssertEqual(key.title, "Rips")
        XCTAssertEqual(index, 0)
        let playing = reduce(state, .select, tracks: [owned])
        XCTAssertEqual(playing.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(playing.effect.transport, .play(owned.id))
        XCTAssertEqual(playing.state.surface, .player)
    }

    func testAnImportLeavesNowPlayingOnWhatIsLoaded() {
        let older = sampleTrack(id: "older", title: "Aardvark")
        let playing = sampleTrack(id: "playing", title: "Shout")
        let tracks = [older, playing]
        let state = NavigationState(surface: .player, page: .nowPlaying(seekMode: false), collection: .owned, selectedTrackID: playing.id)
        // A song plays while an import finishes: the display stays on it, so Play goes on with it.
        let kept = reduce(state, .importFinished(added: 1, loaded: playing.id), tracks: tracks).state
        XCTAssertEqual(kept.page, .songs(index: 0))
        XCTAssertEqual(kept.selectedTrackID, playing.id)
        // A demo song stays named too, though the collection is now the owned one.
        let demo = NavigationState(surface: .player, page: .home(index: 0), collection: .demo, selectedTrackID: TrackID(rawValue: "orbit"))
        let fromDemo = reduce(demo, .importFinished(added: 2, loaded: TrackID(rawValue: "orbit")), tracks: tracks).state
        XCTAssertEqual(fromDemo.collection, .owned)
        XCTAssertEqual(fromDemo.selectedTrackID?.rawValue, "orbit")
        // With nothing loaded, the first song is the one Play starts.
        let idle = NavigationState(surface: .player, page: .home(index: 0), collection: .demo, selectedTrackID: TrackID(rawValue: "orbit"))
        XCTAssertEqual(reduce(idle, .importFinished(added: 2, loaded: nil), tracks: tracks).state.selectedTrackID, older.id)
    }

    func testWheelBoundaryDoesNotTickAndDisabledHapticsStayQuiet() {
        let track = sampleTrack(id: "a")
        var state = NavigationState(
            surface: .player,
            page: .home(index: 0),
            collection: .demo,
            selectedTrackID: track.id,
            settings: PlayerSettings(haptics: false, clicks: false)
        )
        let stuck = reduce(state, .wheel(-1), tracks: [track])
        XCTAssertEqual(stuck.state.page, .home(index: 0))
        XCTAssertNil(stuck.effect.feedback.haptic)
        XCTAssertFalse(stuck.effect.feedback.click)
        state.settings.haptics = true
        let moved = reduce(state, .wheel(1), tracks: [track])
        XCTAssertEqual(moved.state.page, .home(index: 1))
        XCTAssertEqual(moved.effect.feedback.haptic, .selection)
        let seek = reduce(
            NavigationState(surface: .player, page: .nowPlaying(seekMode: false), collection: .demo, selectedTrackID: track.id),
            .wheel(2),
            tracks: [track]
        )
        XCTAssertEqual(seek.state.page, .nowPlaying(seekMode: true))
        XCTAssertEqual(seek.effect.transport, .seek(by: 4))
    }

    /// Every page that says the collection is empty leads on to Import with the center, as its
    /// words do when touched.
    func testTheCenterOnAnEmptyCollectionOpensImport() {
        func press(_ page: Page, _ command: NavCommand = .select, playing: TrackID? = nil) -> NavigationState {
            reduce(NavigationState(surface: .player, page: page, collection: .owned, selectedTrackID: playing), command, tracks: []).state
        }
        for page: Page in [.songs(index: 0), .artists(index: 0), .albums(index: 0), .folders(index: 0), .genres(index: 0), .shelf(index: 0), .nowPlaying(seekMode: false)] {
            XCTAssertEqual(press(page).page, .importMusic(index: 0), "\(page)")
            XCTAssertEqual(press(page).backStack, [page])
            XCTAssertEqual(press(page, .wheel(3)).page, page, "nothing to turn through")
        }
        let music = menuRows(page: .music(index: 0), tracks: [], collection: .owned, settings: PlayerSettings())
        XCTAssertEqual(press(.music(index: music.firstIndex { $0.action == .shuffleSongs }!)).page, .importMusic(index: 0))
        // A station playing with no songs on the phone still has a Now Playing of its own.
        XCTAssertEqual(press(.nowPlaying(seekMode: false), playing: TrackID(rawValue: "radio-1")).page, .nowPlaying(seekMode: true))
    }

    func testLibraryToggleKeepsTheLibrarySurface() {
        let demo = [sampleTrack(id: "demo", title: "Low Orbit")]
        let state = NavigationState(surface: .library, page: .home(index: 0), collection: .demo, selectedTrackID: demo[0].id)
        let step = reduce(state, .toggleCollection, tracks: demo)
        XCTAssertEqual(step.state.collection, .owned)
        XCTAssertEqual(step.state.surface, .library)
        XCTAssertNil(step.state.selectedTrackID)
    }

    func testMenuOrderReachesImport() {
        let track = sampleTrack(id: "a")
        var state = NavigationState(surface: .player, page: .home(index: 5), collection: .demo, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .importMusic(index: 0))
        let folder = reduce(state, .wheel(1), tracks: [track])
        XCTAssertEqual(folder.state.page, .importMusic(index: 1))
        XCTAssertEqual(reduce(folder.state, .select, tracks: [track]).effect.present, .folder)
        let link = reduce(folder.state, .wheel(1), tracks: [track])
        XCTAssertEqual(link.state.page, .importMusic(index: 2))
        XCTAssertEqual(reduce(link.state, .select, tracks: [track]).effect.present, .link)
        let books = reduce(reduce(link.state, .wheel(1), tracks: [track]).state, .select, tracks: [track]).state
        XCTAssertEqual(books.page, .archive(.books, index: 0))
        XCTAssertEqual(reduce(books, .menu, tracks: [track]).state.page, .importMusic(index: 3))
        let music = reduce(reduce(link.state, .wheel(2), tracks: [track]).state, .select, tracks: [track]).state
        XCTAssertEqual(music.page, .archive(.music, index: 0))
    }

    func testExtrasOpenFromHomeAndMenuBacksOutOfAnApp() {
        let track = sampleTrack(id: "a")
        let home = menuRows(page: .home(index: 0), tracks: [track], collection: .demo, settings: PlayerSettings())
        let extrasRow = try! XCTUnwrap(home.firstIndex { $0.action == .openExtras })
        XCTAssertEqual(home[5].action, .openImport)
        XCTAssertEqual(home.last?.action, .openSettings)

        var state = NavigationState(surface: .player, page: .home(index: extrasRow), collection: .demo, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .extras(index: 0))
        let rows = menuRows(page: state.page, tracks: [track], collection: .demo, settings: PlayerSettings())
        XCTAssertEqual(rows.map(\.title), ["Camera", "Photos", "Clock", "Snake", "Brick", "Music Quiz"])

        state = reduce(state, .wheel(3), tracks: [track]).state
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .extra(.snake))
        XCTAssertEqual(state.page.title, "Snake")

        // An app owns the wheel. The reducer leaves the page alone and asks for no transport.
        let turned = reduce(state, .wheel(2), tracks: [track])
        XCTAssertEqual(turned.state.page, .extra(.snake))
        XCTAssertNil(turned.effect.transport)
        XCTAssertNil(reduce(state, .next, tracks: [track]).effect.transport)

        state = reduce(state, .menu, tracks: [track]).state
        XCTAssertEqual(state.page, .extras(index: 3))
        state = reduce(state, .menu, tracks: [track]).state
        XCTAssertEqual(state.page, .home(index: extrasRow))
    }

    func testPodcastsOpenFromHomeAndTheReducerLeavesTheirRowsToTheApp() throws {
        let track = sampleTrack(id: "a")
        let home = menuRows(page: .home(index: 0), tracks: [track], collection: .demo, settings: PlayerSettings())
        let row = try XCTUnwrap(home.firstIndex { $0.action == .openPodcasts })
        XCTAssertEqual(home.map(\.title), ["Now Playing", "Music", "Audiobooks", "Podcasts", "Radio", "Import", "Extras", "Settings"])

        let music = menuRows(page: .music(index: 0), tracks: [track], collection: .demo, settings: PlayerSettings())
        XCTAssertEqual(music.map(\.title), ["Album Shelf", "Playlists", "Artists", "Albums", "Songs", "Folders", "Search", "Shuffle Songs"])

        var state = NavigationState(surface: .player, page: .home(index: row), collection: .demo, selectedTrackID: track.id)
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .podcasts(index: 0))
        XCTAssertTrue(menuRows(page: state.page, tracks: [track], collection: .demo, settings: PlayerSettings()).isEmpty)
        XCTAssertEqual(reduce(state, .wheel(1), tracks: [track]).state.page, .podcasts(index: 0))

        let show = PodcastRef(feed: "https://example.org/feed.xml", title: "Night Signals")
        state.backStack.append(state.page)
        state.page = .podcastShow(show, index: 4)
        XCTAssertEqual(state.page.title, "Night Signals")
        XCTAssertEqual(state.page.index, 4)
        XCTAssertEqual(state.page.replacingIndex(2), .podcastShow(show, index: 2))
        state = reduce(state, .menu, tracks: [track]).state
        XCTAssertEqual(state.page, .podcasts(index: 0))
        state = reduce(state, .menu, tracks: [track]).state
        XCTAssertEqual(state.page, .home(index: row))
    }

    func testPodcastFeedAndDirectoryParsing() throws {
        let feed = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">
          <channel>
            <title>Night Signals</title>
            <itunes:author>Relay Desk</itunes:author>
            <image><title>Cover art title</title><url>https://example.org/a.png</url></image>
            <item>
              <title>Older one</title>
              <guid>ep-1</guid>
              <pubDate>Mon, 02 Nov 2026 08:00:00 +0000</pubDate>
              <itunes:duration>1:02:03</itunes:duration>
              <enclosure url="http://cdn.example.org/ep1.mp3?x=1" length="1234" type="audio/mpeg"/>
            </item>
            <item>
              <title><![CDATA[Newer & louder]]></title>
              <pubDate>Mon, 09 Nov 2026 08:00:00 GMT</pubDate>
              <itunes:duration>754</itunes:duration>
              <enclosure url="https://cdn.example.org/ep2.m4a" length="0" type="audio/x-m4a"/>
            </item>
            <item>
              <title>Video only</title>
              <guid>ep-3</guid>
              <enclosure url="https://cdn.example.org/ep3.mp4" length="9" type="video/mp4"/>
            </item>
            <item><title>No enclosure</title><guid>ep-4</guid></item>
          </channel>
        </rss>
        """
        let parsed = parsePodcastFeed(Data(feed.utf8))
        XCTAssertEqual(parsed.title, "Night Signals")
        XCTAssertEqual(parsed.author, "Relay Desk")
        XCTAssertEqual(parsed.artwork, "https://example.org/a.png", "falls back to the RSS image when there is no iTunes image")
        let withCover = feed.replacingOccurrences(of: "<itunes:author>", with: "<itunes:image href=\"https://example.org/cover.jpg\"/><itunes:author>")
        XCTAssertEqual(parsePodcastFeed(Data(withCover.utf8)).artwork, "https://example.org/cover.jpg")
        XCTAssertEqual(parsed.episodes.map(\.title), ["Newer & louder", "Older one"])
        XCTAssertEqual(parsed.episodes[0].id, "https://cdn.example.org/ep2.m4a")
        XCTAssertEqual(parsed.episodes[0].duration, 754)
        XCTAssertNil(parsed.episodes[0].byteLength)
        XCTAssertEqual(parsed.episodes[1].id, "ep-1")
        XCTAssertEqual(parsed.episodes[1].duration, 3723)
        XCTAssertEqual(parsed.episodes[1].byteLength, 1234)
        XCTAssertEqual(parsePodcastFeed(Data(feed.utf8), limit: 1).episodes.count, 1)
        XCTAssertTrue(parsePodcastFeed(Data("not xml".utf8)).episodes.isEmpty)

        XCTAssertEqual(secureURL(parsed.episodes[1].audio).absoluteString, "https://cdn.example.org/ep1.mp3?x=1")
        XCTAssertEqual(episodeFileName(title: "Newer & louder: part 2/3", audio: parsed.episodes[0].audio), "Newer louder part 2 3.m4a")
        XCTAssertEqual(episodeFileName(title: "///", audio: URL(string: "https://x.example/stream")!), "Episode.mp3")
        XCTAssertNil(podcastDuration("soon"))

        let directory = """
        {"resultCount":3,"results":[
          {"collectionName":"Night Signals","artistName":"Relay Desk","feedUrl":"https://example.org/feed.xml","artworkUrl100":"https://example.org/100.jpg","artworkUrl600":"https://example.org/600.jpg"},
          {"collectionName":"No feed here","artistName":"Nobody"},
          {"collectionName":"Night Signals again","artistName":"Relay Desk","feedUrl":"https://example.org/feed.xml"}
        ]}
        """
        let shows = try parsePodcastSearch(Data(directory.utf8))
        XCTAssertEqual(shows, [PodcastShow(feed: "https://example.org/feed.xml", title: "Night Signals", author: "Relay Desk", artwork: "https://example.org/600.jpg")])
        XCTAssertThrowsError(try parsePodcastSearch(Data("{}".utf8)))

        let query = try XCTUnwrap(podcastSearchURL(term: "  wave form & co "))
        XCTAssertEqual(query.host, "itunes.apple.com")
        XCTAssertTrue(query.absoluteString.contains("term=wave%20form%20%26%20co"))
        XCTAssertNil(podcastSearchURL(term: "   "))
    }

    func testSongIndexRanksTitleFirstAndForgivesOneWrongLetter() {
        func track(_ id: String, _ title: String, _ artist: String, _ album: String, available: Bool = true) -> Track {
            Track(
                id: TrackID(rawValue: id)!, collection: .owned, relativePath: "Rips/\(album)/\(title).flac", byteLength: 1,
                modifiedAtMillis: 0, title: title, artist: artist, album: album, albumArtist: "", disc: 1, trackNumber: 1,
                format: .flac, folder: "Rips", available: available
            )
        }
        let index = SongIndex(tracks: [
            track("a", "Harbour Lights", "Señor Ámbar", "Low Tide"),
            track("b", "Night Harbour", "Relay Desk", "Signals"),
            track("c", "Signal Fire", "The Harbour Band", "Embers"),
            track("d", "Tide Tables", "Relay Desk", "Harbour Lights Live"),
            track("e", "Gone", "Nobody", "Missing", available: false),
        ])
        XCTAssertEqual(index.count, 4)
        XCTAssertEqual(index.search("harbour").map(\.id.rawValue), ["a", "b", "c", "d"])
        XCTAssertEqual(index.search("harb li").map(\.id.rawValue), ["a", "d"])
        XCTAssertEqual(index.search("SENOR ambar").map(\.id.rawValue), ["a"])
        XCTAssertEqual(index.search("relay signals").map(\.id.rawValue), ["b"])
        XCTAssertEqual(index.search("harbor").map(\.id.rawValue), ["a", "b", "c", "d"], "one letter off still finds harbour")
        XCTAssertEqual(index.search("rips").count, 4)
        XCTAssertTrue(index.search("gone").isEmpty)
        XCTAssertTrue(index.search("   ").isEmpty)
        XCTAssertTrue(index.search("zebra").isEmpty)
        XCTAssertEqual(index.search("harbour", limit: 2).count, 2)
        XCTAssertTrue(SongIndex.oneEditApart("tide", "tied") == false)
        XCTAssertTrue(SongIndex.oneEditApart("tide", "tides"))
        XCTAssertTrue(SongIndex.oneEditApart("tide", "tile"))
    }

    func testSmartPlaylistsFollowHistoryAndTheMixHoldsForADay() {
        func track(_ id: String, artist: String, format: AudioFormat = .mp3, available: Bool = true) -> Track {
            Track(
                id: TrackID(rawValue: id)!, collection: .owned, relativePath: "\(id).\(format.rawValue)", byteLength: 1,
                modifiedAtMillis: 0, title: id, artist: artist, album: "", albumArtist: "", disc: 1, trackNumber: 1,
                format: format, folder: "", available: available
            )
        }
        let tracks = [
            track("one", artist: "A"), track("two", artist: "A", format: .flac), track("three", artist: "B"),
            track("four", artist: "B", format: .wav), track("five", artist: "C"), track("lost", artist: "C", available: false),
        ]
        var history: PlayHistory = [:]
        recordPlay(&history, track: tracks[2].id, atMillis: 1_000)
        recordPlay(&history, track: tracks[0].id, atMillis: 2_000)
        recordPlay(&history, track: tracks[0].id, atMillis: 3_000)
        recordPlay(&history, track: tracks[5].id, atMillis: 9_000)
        func ids(_ kind: SmartPlaylist, day: Int = 20_000, limit: Int = 50) -> [String] {
            smartPlaylist(kind, tracks: tracks, history: history, day: day, limit: limit).map(\.id.rawValue)
        }
        XCTAssertEqual(ids(.recentlyAdded), ["five", "four", "three", "two", "one"])
        XCTAssertEqual(ids(.recentlyAdded, limit: 2), ["five", "four"])
        XCTAssertEqual(ids(.mostPlayed), ["one", "three"])
        XCTAssertEqual(ids(.recentlyPlayed), ["one", "three"])
        XCTAssertEqual(ids(.unplayed), ["two", "four", "five"])
        XCTAssertEqual(ids(.lossless), ["two", "four"])

        XCTAssertTrue(ids(.topRated).isEmpty)
        XCTAssertEqual(setRating(&history, track: tracks[3].id, stars: 4), 4)
        XCTAssertEqual(setRating(&history, track: tracks[0].id, stars: 9), 5, "stars stop at five")
        XCTAssertEqual(setRating(&history, track: tracks[1].id, stars: 3), 3)
        XCTAssertEqual(ids(.topRated), ["one", "four"])
        XCTAssertEqual(history["one"]?.plays, 2, "rating a track leaves its play count alone")
        XCTAssertEqual(setRating(&history, track: tracks[3].id, stars: -2), 0)
        XCTAssertEqual(ids(.topRated), ["one"])
        let legacy = try? JSONDecoder().decode(PlayHistory.self, from: Data(#"{"one":{"plays":3,"lastPlayedMillis":7}}"#.utf8))
        XCTAssertEqual(legacy?["one"], PlayRecord(plays: 3, lastPlayedMillis: 7, rating: 0))

        let mix = ids(.todaysMix)
        XCTAssertEqual(Set(mix), ["one", "two", "three", "four", "five"])
        XCTAssertEqual(mix, ids(.todaysMix), "the mix does not reshuffle during the day")
        XCTAssertTrue((20_001...20_012).contains { ids(.todaysMix, day: $0) != mix }, "and it changes on other days")
        let artists = smartPlaylist(.todaysMix, tracks: tracks, history: history, day: 20_000).map(\.artist)
        XCTAssertFalse(zip(artists, artists.dropFirst()).contains { $0 == $1 }, "no artist twice in a row: \(artists)")
        XCTAssertTrue(smartPlaylist(.todaysMix, tracks: [], history: [:], day: 1).isEmpty)
        XCTAssertEqual(SmartPlaylist.allCases.map(\.title), ["Today's Mix", "Recently Added", "Most Played", "Recently Played", "Unplayed", "Lossless", "Top Rated", "Forgotten Favorites"])
    }

    func testCoverAndArtistLookupUseOnlyConfidentMatches() throws {
        let cover = try XCTUnwrap(coverLookupURL(artist: "Relay \"Desk\"", album: "Low Tide"))
        XCTAssertEqual(cover.host, "musicbrainz.org")
        XCTAssertEqual(cover.path, "/ws/2/release-group")
        let query = try XCTUnwrap(URLComponents(url: cover, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "query" }?.value)
        XCTAssertEqual(query, "releasegroup:\"Low Tide\" AND artist:\"Relay  Desk \"")
        XCTAssertNil(coverLookupURL(artist: "Anyone", album: "  "))
        XCTAssertNil(artistLookupURL(name: ""))

        let groups = Data(#"{"release-groups":[{"id":"0d1f9d2c-aaaa-4bbb-8ccc-1234567890ab","score":71},{"id":"11111111-2222-4333-8444-555555555555","score":100}]}"#.utf8)
        let id = try XCTUnwrap(parseReleaseGroupID(groups))
        XCTAssertEqual(id, "11111111-2222-4333-8444-555555555555")
        XCTAssertEqual(coverImageURL(releaseGroup: id)?.absoluteString, "https://coverartarchive.org/release-group/11111111-2222-4333-8444-555555555555/front-500")
        XCTAssertNil(coverImageURL(releaseGroup: "../etc"))
        XCTAssertNil(parseReleaseGroupID(Data(#"{"release-groups":[{"id":"x","score":60}]}"#.utf8)))
        XCTAssertNil(parseReleaseGroupID(Data("oops".utf8)))

        let artists = Data(#"""
        {"artists":[{"name":"Relay Desk","score":100,"type":"Group","area":{"name":"Norway"},"disambiguation":"ambient duo",
          "life-span":{"begin":"2009-04-01","end":null},
          "tags":[{"name":"ambient","count":7},{"name":"seen live","count":0},{"name":"drone","count":3}]}]}
        """#.utf8)
        XCTAssertEqual(parseArtistInfo(artists), ArtistInfo(name: "Relay Desk", kind: "Group", area: "Norway", began: "2009", ended: "", note: "ambient duo", tags: ["ambient", "drone"]))
        XCTAssertNil(parseArtistInfo(Data(#"{"artists":[{"name":"Someone Else","score":40}]}"#.utf8)))

        XCTAssertEqual(coverCacheKey(artist: "Señor Ámbar", album: "Low  Tide!"), coverCacheKey(artist: "senor ambar", album: "low tide"))
        XCTAssertNotEqual(coverCacheKey(artist: "a b", album: "c"), coverCacheKey(artist: "a", album: "b c"))
    }

    func testNextcloudFilesAreNamedByTheAccountsIDNotTheNameSignedInWith() throws {
        let server = try XCTUnwrap(cloudServerURL("example.org/nextcloud"))
        XCTAssertEqual(cloudUserURL(server: server).absoluteString, "https://example.org/nextcloud/ocs/v1.php/cloud/user?format=json")

        // Signed in with an email address, the account's id is something else.
        let reply = Data(#"{"ocs":{"meta":{"status":"ok","statuscode":100,"message":"OK"},"data":{"id":"mira","display-name":"Mira","email":"mira@example.org"}}}"#.utf8)
        XCTAssertEqual(parseCloudUserID(reply), "mira")
        var account = CloudAccount(server: server, user: "mira@example.org", appPassword: "abc-def")
        XCTAssertEqual(cloudFilesURL(account: account, path: "Music").absoluteString,
                       "https://example.org/nextcloud/remote.php/dav/files/mira@example.org/Music", "the name signed in with stands in until the id is known")
        account.userID = parseCloudUserID(reply)
        XCTAssertEqual(cloudFilesURL(account: account, path: "Music").absoluteString, "https://example.org/nextcloud/remote.php/dav/files/mira/Music")
        XCTAssertEqual(account.authorization, "Basic " + Data("mira@example.org:abc-def".utf8).base64EncodedString(), "requests still sign in with the name the listener used")

        // An id with a space is encoded in the address like any other part.
        let spaced = CloudAccount(server: server, user: "cn=Mira Lund", appPassword: "x", userID: "Mira Lund")
        XCTAssertEqual(cloudFilesURL(account: spaced, path: "").absoluteString, "https://example.org/nextcloud/remote.php/dav/files/Mira%20Lund")

        // Answers that are not an account, or an id that could leave the folder, are not used.
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"meta":{"status":"failure","statuscode":997},"data":[]}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"meta":{"status":"failure"},"data":{"id":"mira"}}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"data":{"id":""}}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"data":{"id":"../admin"}}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"data":{"id":".."}}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data(#"{"ocs":{"data":{"id":7}}}"#.utf8)))
        XCTAssertNil(parseCloudUserID(Data("<html>sign in</html>".utf8)))
        XCTAssertEqual(parseCloudUserID(Data(#"{"ocs":{"data":{"id":"mira"}}}"#.utf8)), "mira", "an answer without its status still names the account")

        // An account kept before the id was asked for still opens, with no id.
        let kept = Data(#"{"server":"https://example.org/nextcloud","user":"mira@example.org","appPassword":"abc-def"}"#.utf8)
        let opened = try JSONDecoder().decode(CloudAccount.self, from: kept)
        XCTAssertNil(opened.userID)
        XCTAssertEqual(opened.filesUser, "mira@example.org")
        let again = try JSONDecoder().decode(CloudAccount.self, from: JSONEncoder().encode(account))
        XCTAssertEqual(again, account)
    }

    func testNextcloudAddressesSignInAndListing() throws {
        XCTAssertEqual(cloudServerURL(" cloud.example.org/ ")?.absoluteString, "https://cloud.example.org")
        XCTAssertEqual(cloudServerURL("https://example.org/nextcloud/index.php/login")?.absoluteString, "https://example.org/nextcloud")
        XCTAssertEqual(cloudServerURL("https://someone:secret@example.org/?x=1")?.absoluteString, "https://example.org")
        XCTAssertNil(cloudServerURL("http://cloud.example.org"), "the app password must not travel over plain HTTP")
        XCTAssertNil(cloudServerURL("   "))

        let server = try XCTUnwrap(cloudServerURL("example.org/nextcloud"))
        XCTAssertEqual(cloudLoginStartURL(server: server).absoluteString, "https://example.org/nextcloud/index.php/login/v2")
        let start = Data(#"{"poll":{"token":"tok123","endpoint":"https://example.org/nextcloud/index.php/login/v2/poll"},"login":"https://example.org/nextcloud/index.php/login/v2/flow/abc"}"#.utf8)
        let begun = try XCTUnwrap(parseCloudLoginStart(start, server: server))
        XCTAssertEqual(begun.token, "tok123")
        XCTAssertEqual(begun.login.path, "/nextcloud/index.php/login/v2/flow/abc")
        let elsewhere = Data(#"{"poll":{"token":"t","endpoint":"https://evil.example/poll"},"login":"https://example.org/x"}"#.utf8)
        XCTAssertNil(parseCloudLoginStart(elsewhere, server: server), "a reply that points at another host is refused")

        let done = Data(#"{"server":"https://example.org/nextcloud","loginName":"mira","appPassword":"abc-def"}"#.utf8)
        let account = try XCTUnwrap(parseCloudLoginResult(done, server: server))
        XCTAssertEqual(account, CloudAccount(server: server, user: "mira", appPassword: "abc-def"))
        XCTAssertEqual(account.authorization, "Basic " + Data("mira:abc-def".utf8).base64EncodedString())
        let moved = Data(#"{"server":"https://other.example","loginName":"mira","appPassword":"abc-def"}"#.utf8)
        XCTAssertEqual(parseCloudLoginResult(moved, server: server)?.server, server, "credentials stay with the host that was asked")
        XCTAssertNil(parseCloudLoginResult(Data(#"{"server":"https://example.org","loginName":"","appPassword":""}"#.utf8), server: server))

        XCTAssertEqual(
            cloudFilesURL(account: account, path: "Music/Low Tide/../01 Harbour #1.flac").absoluteString,
            "https://example.org/nextcloud/remote.php/dav/files/mira/Music/Low%20Tide/01%20Harbour%20%231.flac"
        )
        XCTAssertEqual(cloudFilesURL(account: account, path: "").absoluteString, "https://example.org/nextcloud/remote.php/dav/files/mira")

        let listing = """
        <?xml version="1.0"?>
        <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/02%20Second.mp3</d:href>
            <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>2048</d:getcontentlength>
              <d:getlastmodified>Mon, 09 Nov 2026 08:00:00 GMT</d:getlastmodified></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/Low%20Tide/</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/01%20First.flac</d:href>
            <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>4096</d:getcontentlength></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/cover.jpg</d:href>
            <d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Private/secret.mp3</d:href>
            <d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>
          <d:response><d:href>/nextcloud/remote.php/dav/files/mira/Music/Low%20Tide/deep.mp3</d:href>
            <d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>
        </d:multistatus>
        """
        let items = parseCloudListing(Data(listing.utf8), account: account, path: "Music")
        XCTAssertEqual(items.map(\.path), ["Music/Low Tide", "Music/01 First.flac", "Music/02 Second.mp3"])
        XCTAssertEqual(items.map(\.isFolder), [true, false, false])
        XCTAssertEqual(items[1].format, .flac)
        XCTAssertEqual(items[2].byteLength, 2048)
        XCTAssertEqual(items[2].modifiedAtMillis, 1_794_211_200_000)
        XCTAssertEqual(items[0].name, "Low Tide")
        XCTAssertTrue(parseCloudListing(Data("nope".utf8), account: account, path: "Music").isEmpty)

        // The page for a folder, and the way back out of it.
        let track = sampleTrack(id: "a")
        var state = NavigationState(surface: .player, page: .importMusic(index: 6), collection: .demo, selectedTrackID: track.id)
        XCTAssertEqual(menuRows(page: state.page, tracks: [track], collection: .demo, settings: PlayerSettings()).map(\.title), ["Add audio files", "Add folder", "Add from a link", "Free audiobooks", "Live & free music", "iTunes library", "Accounts", "Open my collection"])
        state = reduce(state, .select, tracks: [track]).state
        XCTAssertEqual(state.page, .accounts(index: 0))
        XCTAssertEqual(Page.cloud("", index: 0).title, "Nextcloud")
        XCTAssertEqual(Page.cloud("Music/Low Tide", index: 3).title, "Low Tide")
        XCTAssertEqual(Page.cloud("Music", index: 3).replacingIndex(1), .cloud("Music", index: 1))
        XCTAssertEqual(reduce(state, .menu, tracks: [track]).state.page, .importMusic(index: 6))
    }

    func testPlaybackOfOwnedFilesPauseSeekSkipAndRestore() throws {
        let engine = ManualEngine()
        let controller = PlaybackController(engine: engine)
        let mp3 = Fixture.audio.appendingPathComponent("glass.mp3")
        let flac = Fixture.audio.appendingPathComponent("orbit.flac")
        let glass = sampleTrack(id: "g", title: "glass")
        var orbit = sampleTrack(id: "o", title: "orbit", album: "Soft Relay")
        orbit.format = .flac
        try controller.play(glass, url: mp3, collection: .owned)
        XCTAssertEqual(engine.loadedURL, mp3)
        XCTAssertTrue(engine.isPlaying)
        XCTAssertEqual(try Data(contentsOf: engine.loadedURL!), try Data(contentsOf: mp3))
        controller.pause()
        XCTAssertFalse(engine.isPlaying)
        XCTAssertEqual(controller.checkpoint?.wasPlaying, false)
        try controller.toggle()
        XCTAssertTrue(engine.isPlaying)
        controller.seek(by: 4)
        XCTAssertEqual(engine.position, 4)
        try controller.skip(delta: -1, tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertEqual(engine.position, 0)
        XCTAssertEqual(engine.loadedURL, mp3)
        engine.position = 1
        try controller.skip(delta: 1, tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertEqual(engine.loadedURL, flac)
        XCTAssertEqual(try Data(contentsOf: flac), try Data(contentsOf: engine.loadedURL!))
        XCTAssertTrue(engine.isPlaying)
        try controller.advanceAfterEnd(tracks: [glass, orbit], url: { $0.id == glass.id ? mp3 : flac })
        XCTAssertFalse(engine.isPlaying)
        let saved = try XCTUnwrap(controller.checkpoint)
        let restoredEngine = ManualEngine()
        let restored = PlaybackController(engine: restoredEngine)
        try restored.restore(
            PlaybackCheckpoint(collection: .owned, trackID: orbit.id, position: 9, wasPlaying: true),
            track: orbit,
            url: flac
        )
        XCTAssertFalse(restoredEngine.isPlaying)
        XCTAssertEqual(restoredEngine.position, 9)
        XCTAssertEqual(restored.checkpoint?.wasPlaying, true)
        XCTAssertEqual(restored.track?.id, orbit.id)
        let info = nowPlayingInfo(track: orbit, position: 9, duration: 20.43, playing: false)
        XCTAssertEqual(info.title, "orbit")
        XCTAssertEqual(info.rate, 0)
        XCTAssertEqual(saved.trackID, orbit.id)
    }

    func testLibrarySongPlaysAndSettingsCyclesTheShellControls() {
        let first = sampleTrack(id: "owned-1", title: "Glass Hours")
        let second = sampleTrack(id: "owned-2", title: "Cold Inlet")
        let library = NavigationState(
            surface: .library,
            page: .home(index: 0),
            collection: .owned,
            selectedTrackID: nil
        )
        let played = reduce(library, .play(first.id), tracks: [first, second])
        XCTAssertEqual(played.state.surface, .player)
        XCTAssertEqual(played.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(played.state.selectedTrackID, first.id)
        XCTAssertEqual(played.effect.transport, .play(first.id))
        XCTAssertEqual(played.state.backStack, [.home(index: 0)])

        let again = reduce(played.state, .play(second.id), tracks: [first, second])
        XCTAssertEqual(again.state.page, .nowPlaying(seekMode: false))
        XCTAssertEqual(again.state.backStack, played.state.backStack)
        XCTAssertEqual(again.state.selectedTrackID, second.id)
        XCTAssertEqual(again.effect.transport, .play(second.id))

        let opened = reduce(again.state, .openSettings, tracks: [first, second])
        XCTAssertEqual(opened.state.surface, .player)
        XCTAssertEqual(opened.state.page, .settings(index: 0))
        let rows = menuRows(
            page: opened.state.page,
            tracks: [first, second],
            collection: .owned,
            settings: opened.state.settings
        )
        XCTAssertEqual(rows.map(\.title), ["Shuffle", "Repeat", "Sound", "Look", "Podcasts & Books", "Accounts", "Storage", "Advanced", "About"])
        XCTAssertEqual(rows.map(\.hint), ["Off", "Off", "›", "›", "›", "›", "›", "›", "›"])

        // Settings › Look, by way of its row, and back out of it.
        var lookPage = opened.state
        lookPage.page = .settings(index: 3)
        lookPage = reduce(lookPage, .select, tracks: [first, second]).state
        XCTAssertEqual(lookPage.page, .settingsGroup(.look, index: 0))
        XCTAssertEqual(lookPage.page.title, "Look")
        XCTAssertEqual(reduce(lookPage, .menu, tracks: [first, second]).state.page, .settings(index: 3))
        let looks = menuRows(page: lookPage.page, tracks: [], collection: .owned, settings: lookPage.settings)
        XCTAssertEqual(looks.map(\.title), ["Shell", "Shell material", "LCD accent", "Wheel tint", "Night dim", "Position", "App icon"])
        XCTAssertEqual(looks.map(\.hint), ["Atomic violet", "Transparent", "Blue", "Original black", "Off", "Centered", "›"])
        let sounds = menuRows(page: .settingsGroup(.sound, index: 0), tracks: [], collection: .owned, settings: lookPage.settings)
        XCTAssertEqual(sounds.map(\.title), ["EQ", "Sound Check", "Click sound", "Haptics", "Haptic strength"])
        XCTAssertEqual(sounds.map(\.hint), ["Off", "Off", "Off", "On", "Medium"])

        var wheelRow = lookPage
        wheelRow.page = .settingsGroup(.look, index: 3)
        let carbon = reduce(wheelRow, .select, tracks: [first, second])
        XCTAssertEqual(carbon.state.settings.wheel, .carbon)
        XCTAssertEqual(carbon.state.page, .settingsGroup(.look, index: 3))

        var materialRow = carbon.state
        materialRow.page = .settingsGroup(.look, index: 1)
        let metal = reduce(materialRow, .select, tracks: [first, second])
        XCTAssertEqual(metal.state.settings.material, .metal)
        let metalRows = menuRows(page: metal.state.page, tracks: [first, second], collection: .owned, settings: metal.state.settings)
        XCTAssertEqual(Array(metalRows.map(\.hint)[0..<2]), ["Violet", "Metal"])
        XCTAssertEqual(ShellFinish.allCases.map { $0.title(in: .metal) }, ["Violet", "Black", "Green", "Blue", "Orange", "Pink", "Silver"])
        XCTAssertEqual(ShellFinish.allCases.map { $0.title(in: .clear) }, ["Atomic violet", "Clear smoke", "Glacier", "Cobalt", "Ember", "Rose", "Bone"])
        XCTAssertEqual(reduce(metal.state, .select, tracks: [first, second]).state.settings.material, .clear)

        var shellRow = carbon.state
        shellRow.page = .settingsGroup(.look, index: 0)
        var finishes: [ShellFinish] = []
        for _ in ShellFinish.allCases {
            shellRow = reduce(shellRow, .select, tracks: [first, second]).state
            finishes.append(shellRow.settings.shell)
        }
        XCTAssertEqual(finishes, [.smoke, .glacier, .cobalt, .ember, .rose, .bone, .violet])

        var accentRow = carbon.state
        accentRow.page = .settingsGroup(.look, index: 2)
        var accents: [LCDAccent] = []
        for _ in LCDAccent.allCases {
            accentRow = reduce(accentRow, .select, tracks: [first, second]).state
            accents.append(accentRow.settings.lcd)
        }
        XCTAssertEqual(accents, [.violet, .green, .pink, .blue])
        XCTAssertEqual(LCDAccent.allCases.map(\.title), ["Blue", "Violet", "Green", "Pink"])

        var dimRow = carbon.state
        dimRow.page = .settingsGroup(.look, index: 4)
        var modes: [DimMode] = []
        for _ in DimMode.allCases {
            dimRow = reduce(dimRow, .select, tracks: [first, second]).state
            modes.append(dimRow.settings.dim)
        }
        XCTAssertEqual(modes, [.on, .auto, .off])

        var positionRow = carbon.state
        positionRow.page = .settingsGroup(.look, index: 5)
        XCTAssertTrue(reduce(positionRow, .select, tracks: [first, second]).state.settings.lowered)

        var aboutRow = carbon.state
        aboutRow.page = .settings(index: 8)
        let about = reduce(aboutRow, .select, tracks: [first, second]).state
        XCTAssertEqual(about.page, .about)
        XCTAssertEqual(reduce(about, .menu, tracks: [first, second]).state.page, .settings(index: 8))

        var iconRow = carbon.state
        iconRow.page = .settingsGroup(.look, index: 6)
        let icons = reduce(iconRow, .select, tracks: [first, second]).state
        XCTAssertEqual(icons.page, .icons(index: 0))
        XCTAssertEqual(icons.page.title, "App icon")
        XCTAssertEqual(Page.icons(index: 0).replacingIndex(4), .icons(index: 4))
        XCTAssertEqual(reduce(icons, .menu, tracks: [first, second]).state.page, .settingsGroup(.look, index: 6))

        var advancedRow = carbon.state
        advancedRow.page = .settings(index: 7)
        let advanced = reduce(advancedRow, .select, tracks: [first, second]).state
        XCTAssertEqual(advanced.page, .advanced(index: 0))
        XCTAssertEqual(advanced.page.title, "Advanced")
        XCTAssertEqual(Page.advanced(index: 0).replacingIndex(2), .advanced(index: 2))
        XCTAssertEqual(Page.advanced(index: 2).index, 2)
        XCTAssertEqual(reduce(advanced, .menu, tracks: [first, second]).state.page, .settings(index: 7))

        var strengthRow = carbon.state
        strengthRow.page = .settingsGroup(.sound, index: 4)
        strengthRow.settings.haptics = false
        var strengths: [HapticStrength] = []
        for _ in HapticStrength.allCases {
            let step = reduce(strengthRow, .select, tracks: [first, second])
            XCTAssertEqual(step.effect.feedback.haptic, .centerPress, "the new strength is felt even with haptics off")
            strengthRow = step.state
            strengths.append(strengthRow.settings.hapticStrength)
        }
        XCTAssertEqual(strengths, [.strong, .light, .medium])
        XCTAssertEqual(HapticStrength.allCases.map(\.scale), [0.5, 0.78, 1.0])
        XCTAssertLessThan(HapticStrength.light.scale, HapticStrength.medium.scale)

        let old = Data(#"{"shell":"smoke","haptics":false}"#.utf8)
        let decoded = try? JSONDecoder().decode(PlayerSettings.self, from: old)
        XCTAssertEqual(decoded?.dim, .off)
        XCTAssertEqual(decoded?.hapticStrength, .medium)
        XCTAssertEqual(decoded?.lowered, false)
        XCTAssertEqual(decoded?.material, .clear)
        XCTAssertEqual(decoded?.lookup, false)
        XCTAssertEqual(decoded?.podcastSpeed, .x1_0)
        XCTAssertEqual(decoded?.smartRewind, true)
        XCTAssertEqual(decoded?.autoDownload, .off)
        XCTAssertEqual(decoded?.removeHeard, false)

        var lcdRow = carbon.state
        lcdRow.page = .settingsGroup(.look, index: 2)
        let violet = reduce(lcdRow, .select, tracks: [first, second])
        XCTAssertEqual(violet.state.settings.lcd, .violet)
        XCTAssertEqual(violet.state.settings.wheel, .carbon)

        let seek = reduce(
            NavigationState(
                surface: .player,
                page: .nowPlaying(seekMode: false),
                collection: .owned,
                selectedTrackID: second.id,
                settings: violet.state.settings
            ),
            .wheel(1),
            tracks: [first, second]
        )
        XCTAssertEqual(seek.effect.transport, .seek(by: 2))
    }
}
